package server

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode"

	"meta/internal/jying"
	"meta/internal/media"
	"meta/internal/pan115"
	"meta/internal/store"
)

func (s *Server) jy() *jying.Client {
	cfg := s.cfg().JYing
	return jying.New(cfg.BaseURL, cfg.APIKey)
}

func (s *Server) handleJYingMovies(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	page, _ := strconv.Atoi(q.Get("page"))
	year, _ := strconv.Atoi(q.Get("year"))
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	res, err := s.jy().Search(ctx, q.Get("q"), q.Get("type"), year, page, 20)
	if err != nil {
		writeErr(w, 502, err.Error())
		return
	}
	for i := range res.Results {
		res.Results[i].Cover = s.proxyImg(res.Results[i].Cover)
	}
	writeJSON(w, 200, res)
}

func (s *Server) handleJYingMovie(w http.ResponseWriter, r *http.Request) {
	id, err := strconv.Atoi(r.PathValue("id"))
	if err != nil {
		writeErr(w, 400, "无效的影片 ID")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	movie, err := s.jy().Detail(ctx, id)
	if err != nil {
		writeErr(w, 502, err.Error())
		return
	}
	movie.Cover = s.proxyImg(movie.Cover)
	resources, _ := s.jy().Resources(ctx, id)
	if resources == nil {
		resources = []jying.Resource{}
	}
	writeJSON(w, 200, map[string]any{"movie": movie, "resources": resources})
}

func (s *Server) handleFindResources(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Title         string `json:"title"`
		OriginalTitle string `json:"originalTitle"`
		Year          int    `json:"year"`
		TMDBID        int    `json:"tmdbId"`
		MediaType     string `json:"mediaType"`
	}
	if err := decodeBody(r, &in); err != nil || strings.TrimSpace(in.Title) == "" {
		writeErr(w, 400, "缺少标题")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 60*time.Second)
	defer cancel()
	res, err := s.jy().Find115(ctx, in.Title, in.OriginalTitle, in.Year, in.TMDBID, in.MediaType)
	if err != nil {
		writeErr(w, 502, err.Error())
		return
	}
	for i := range res.Candidates {
		res.Candidates[i].Movie.Cover = s.proxyImg(res.Candidates[i].Movie.Cover)
	}
	writeJSON(w, 200, res)
}

// ---------- Transfer ----------

type transferReq struct {
	ShareLink    string `json:"shareLink"`
	ReceiveCode  string `json:"receiveCode"`
	Title        string `json:"title"`
	Poster       string `json:"poster"`
	Backdrop     string `json:"backdrop"`
	MediaType    string `json:"mediaType"`
	TMDBID       int    `json:"tmdbId"`
	Season       int    `json:"season"`
	Episode      int    `json:"episode"`
	ResourceID   int    `json:"resourceId"`
	ResourceDesc string `json:"resourceDesc"`
}

var (
	reSE    = regexp.MustCompile(`(?i)[sS](\d{1,2})[\s._-]?[eE][pP]?(\d{1,3})`)
	reEP    = regexp.MustCompile(`(?i)(?:^|[^a-z])ep?(\d{1,3})(?:[^a-z0-9]|$)`)
	reCnEP  = regexp.MustCompile(`第\s*(\d{1,2})\s*[季部].*?第\s*(\d{1,3})\s*[集话話]`)
	reCnEP2 = regexp.MustCompile(`第\s*(\d{1,3})\s*[集话話]`)
	reCnS   = regexp.MustCompile(`第\s*(\d{1,2})\s*[季部]`)
)

func parseSeasonEpisode(name string) (season, episode int) {
	name = strings.TrimSuffix(name, filepath.Ext(name))
	if m := reSE.FindStringSubmatch(name); len(m) == 3 {
		season, _ = strconv.Atoi(m[1])
		episode, _ = strconv.Atoi(m[2])
		return
	}
	if m := reCnEP.FindStringSubmatch(name); len(m) == 3 {
		season, _ = strconv.Atoi(m[1])
		episode, _ = strconv.Atoi(m[2])
		return
	}
	if m := reCnS.FindStringSubmatch(name); len(m) == 2 {
		season, _ = strconv.Atoi(m[1])
	}
	if m := reCnEP2.FindStringSubmatch(name); len(m) == 2 {
		episode, _ = strconv.Atoi(m[1])
	}
	if episode == 0 {
		if m := reEP.FindStringSubmatch(name); len(m) == 2 {
			episode, _ = strconv.Atoi(m[1])
		}
	}
	return
}

var illegalNameChars = regexp.MustCompile(`[\\/:*?"<>|\x00-\x1f]+`)

func sanitizeName(s string) string {
	s = strings.TrimSpace(s)
	s = illegalNameChars.ReplaceAllString(s, " ")
	s = strings.Join(strings.Fields(s), " ")
	runes := []rune(s)
	if len(runes) > 80 {
		s = string(runes[:80])
	}
	s = strings.TrimRight(s, ". ")
	if s == "" {
		s = "未命名"
	}
	return s
}

func baseURL(r *http.Request, cfg store.Config) string {
	if v := strings.TrimRight(strings.TrimSpace(cfg.Play.PublicURL), "/"); v != "" {
		return v
	}
	scheme := "http"
	if r.TLS != nil || strings.EqualFold(r.Header.Get("X-Forwarded-Proto"), "https") {
		scheme = "https"
	}
	host := r.Host
	if h := r.Header.Get("X-Forwarded-Host"); h != "" {
		host = h
	}
	return scheme + "://" + host
}

// writeSTRM writes a .strm file pointing at the 302 redirect endpoint.
func (s *Server) writeSTRM(r *http.Request, cfg store.Config, it *store.LibItem) string {
	dir := strings.TrimSpace(cfg.Play.STRMDir)
	if dir == "" {
		return ""
	}
	root, err := filepath.Abs(dir)
	if err != nil {
		root = dir
	}
	folder := sanitizeName(it.Title)
	base := strings.TrimSuffix(it.FileName, filepath.Ext(it.FileName))
	ext := filepath.Ext(it.FileName)
	if ext != "" && it.MediaType == "tv" {
		// keep episode suffix for Emby/Jellyfin ordering
		_ = ext
	}
	full := filepath.Join(root, folder, sanitizeName(base)+".strm")
	if err := os.MkdirAll(filepath.Dir(full), 0o755); err != nil {
		return ""
	}
	content := strings.TrimRight(baseURL(r, cfg), "/") + "/api/play/" + it.ID + "/direct\n"
	if err := os.WriteFile(full, []byte(content), 0o644); err != nil {
		return ""
	}
	return full
}

func (s *Server) recursiveVideos(ctx context.Context, c *pan115.Client, cid string, depth int) ([]pan115.FileEntry, error) {
	if depth < 0 {
		return nil, nil
	}
	entries, err := c.ListDir(ctx, cid)
	if err != nil {
		return nil, err
	}
	out := []pan115.FileEntry{}
	for _, e := range entries {
		if e.IsDir {
			sub, err := s.recursiveVideos(ctx, c, e.CID, depth-1)
			if err == nil {
				out = append(out, sub...)
			}
			continue
		}
		if e.PickCode != "" && media.IsVideoFile(e.Name) {
			out = append(out, e)
		}
	}
	return out, nil
}

func (s *Server) handleTransfer(w http.ResponseWriter, r *http.Request) {
	var in transferReq
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	cfg := s.cfg()
	if strings.TrimSpace(cfg.Pan115.Cookie) == "" {
		writeErr(w, 400, "请先在「系统设置 → 115 网盘」登录账号")
		return
	}
	shareCode, pwd := pan115.ParseShareLink(in.ShareLink, in.ReceiveCode)
	if shareCode == "" {
		writeErr(w, 400, "无法识别 115 分享链接")
		return
	}
	client := pan115.New(cfg.Pan115.Cookie)
	ctx, cancel := context.WithTimeout(r.Context(), 90*time.Second)
	defer cancel()

	snap, err := client.ShareSnap(ctx, shareCode, pwd)
	if err != nil {
		writeErr(w, 502, "读取分享失败（链接失效或访问码错误）："+err.Error())
		return
	}
	fileIDs := []string{}
	for _, it := range snap.Items {
		id := it.FID
		if id == "" || id == "0" {
			id = it.CID
		}
		if id != "" && id != "0" {
			fileIDs = append(fileIDs, id)
		}
	}
	if len(fileIDs) == 0 {
		writeErr(w, 422, "分享内容为空或无权转存")
		return
	}

	// Ensure mount folder in the user's pan.
	mountCID := cfg.MountCID
	if mountCID == "" {
		mountCID, err = client.EnsureFolder(ctx, "0", cfg.Mount)
		if err != nil {
			writeErr(w, 502, "创建 115 转存目录失败："+err.Error())
			return
		}
		_ = s.st.Update(func(d *store.Data) { d.Config.MountCID = mountCID })
	}
	title := strings.TrimSpace(in.Title)
	if title == "" {
		title = snap.ShareTitle
	}
	folderName := sanitizeName(title)
	targetCID, err := client.EnsureFolder(ctx, mountCID, folderName)
	if err != nil {
		// mount folder may have been deleted on 115 side: recreate once
		mountCID, err2 := client.EnsureFolder(ctx, "0", cfg.Mount)
		if err2 == nil {
			_ = s.st.Update(func(d *store.Data) { d.Config.MountCID = mountCID })
			targetCID, err = client.EnsureFolder(ctx, mountCID, folderName)
		}
		if err != nil {
			writeErr(w, 502, "创建 115 目标目录失败："+err.Error())
			return
		}
	}

	if err := client.ShareReceive(ctx, shareCode, pwd, fileIDs, targetCID); err != nil {
		writeErr(w, 502, "115 转存失败："+err.Error())
		return
	}

	// Wait for the files to show up and stabilise: 115 receives large folders
	// incrementally, so stopping at the first non-empty listing misses episodes.
	var videos []pan115.FileEntry
	prevCount, stable := -1, 0
	for attempt := 0; attempt < 12; attempt++ {
		v, err := s.recursiveVideos(ctx, client, targetCID, 4)
		if err == nil {
			if len(v) > 0 && len(v) == prevCount {
				stable++
			} else {
				stable = 0
			}
			prevCount, videos = len(v), v
			if stable >= 2 {
				break
			}
		}
		select {
		case <-ctx.Done():
		case <-time.After(700 * time.Millisecond):
		}
	}
	if len(videos) == 0 {
		writeErr(w, 502, "转存成功但未在目标目录发现视频文件（可能转存延迟，或分享内没有视频）")
		return
	}

	mediaType := in.MediaType
	if mediaType != "tv" {
		mediaType = "movie"
	}
	now := time.Now()
	items := make([]store.LibItem, 0, len(videos))
	for _, v := range videos {
		it := store.LibItem{
			ID: v.FID, PickCode: v.PickCode, FileName: v.Name, Size: v.Size,
			Title: title, MediaType: mediaType, TMDBID: in.TMDBID,
			Season: in.Season, Episode: in.Episode, Poster: in.Poster, Backdrop: in.Backdrop,
			ShareLink: in.ShareLink, ResourceID: in.ResourceID, SourceName: in.ResourceDesc,
			CID: targetCID, AddedAt: now,
		}
		// force poster to the stable proxied form
		if strings.HasPrefix(it.Poster, "http") {
			it.Poster = s.proxyImg(it.Poster)
		}
		if strings.HasPrefix(it.Backdrop, "http") {
			it.Backdrop = s.proxyImg(it.Backdrop)
		}
		if mediaType == "tv" {
			se, ep := parseSeasonEpisode(v.Name)
			if se > 0 {
				it.Season = se
			}
			if ep > 0 {
				it.Episode = ep
			}
		}
		it.STRMPath = s.writeSTRM(r, cfg, &it)
		items = append(items, it)
	}
	if err := s.st.UpsertLibrary(items...); err != nil {
		writeErr(w, 500, "保存影视库失败："+err.Error())
		return
	}
	writeJSON(w, 200, map[string]any{
		"ok": true, "folder": folderName, "shareTitle": snap.ShareTitle,
		"targetCid": targetCID, "items": items, "count": len(items),
	})
}

// ---------- Library ----------

func (s *Server) handleLibrary(w http.ResponseWriter, r *http.Request) {
	snap := s.st.Snapshot()
	writeJSON(w, 200, map[string]any{"items": snap.Library, "strmDir": snap.Config.Play.STRMDir})
}

func (s *Server) handleLibraryDelete(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	snap := s.st.Snapshot()
	for _, it := range snap.Library {
		if it.ID == id && it.STRMPath != "" {
			_ = os.Remove(it.STRMPath)
		}
	}
	if err := s.st.RemoveItem(id); err != nil {
		writeErr(w, 500, err.Error())
		return
	}
	s.probeMu.Lock()
	delete(s.probes, id)
	s.probeMu.Unlock()
	s.downMu.Lock()
	delete(s.downs, id)
	s.downMu.Unlock()
	writeJSON(w, 200, map[string]any{"ok": true})
}

func (s *Server) handleProgress(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	var in struct {
		Pos      float64 `json:"pos"`
		Duration float64 `json:"duration"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	err := s.st.UpdateItem(id, func(it *store.LibItem) {
		it.LastPlayed = time.Now()
		if in.Duration > 0 {
			it.Duration = in.Duration
		}
		if in.Pos >= 0 {
			it.PlayPos = in.Pos
		}
	})
	if err != nil {
		writeErr(w, 500, err.Error())
		return
	}
	writeJSON(w, 200, map[string]any{"ok": true})
}

func (s *Server) handleMakeSTRM(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	snap := s.st.Snapshot()
	var item *store.LibItem
	for i := range snap.Library {
		if snap.Library[i].ID == id {
			cp := snap.Library[i]
			item = &cp
			break
		}
	}
	if item == nil {
		writeErr(w, 404, "影视库中不存在该条目")
		return
	}
	p := s.writeSTRM(r, snap.Config, item)
	if p == "" {
		writeErr(w, 500, "写入 STRM 失败，请检查 STRM 目录配置")
		return
	}
	_ = s.st.UpdateItem(id, func(it *store.LibItem) { it.STRMPath = p })
	content, _ := os.ReadFile(p)
	writeJSON(w, 200, map[string]any{"ok": true, "path": p, "content": strings.TrimSpace(string(content))})
}

// unused imports guard
var _ = errors.New
var _ = fmt.Sprintf
var _ = unicode.IsSpace
