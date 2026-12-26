package server

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"sort"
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
	return jying.New(cfg.BaseURL, cfg.Username, cfg.Password, cfg.Token, cfg.CSRF, func(token, csrf string) {
		_ = s.st.Update(func(d *store.Data) {
			d.Config.JYing.Token = token
			d.Config.JYing.CSRF = csrf
			d.Config.JYing.LoginAt = time.Now()
		})
	})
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
	ShareLink    string   `json:"shareLink"`
	ReceiveCode  string   `json:"receiveCode"`
	Title        string   `json:"title"`
	Poster       string   `json:"poster"`
	Backdrop     string   `json:"backdrop"`
	MediaType    string   `json:"mediaType"`
	TMDBID       int      `json:"tmdbId"`
	Season       int      `json:"season"`
	Episode      int      `json:"episode"`
	ResourceID   int      `json:"resourceId"`
	ResourceDesc string   `json:"resourceDesc"`
	Original     string   `json:"originalTitle"`
	Overview     string   `json:"overview"`
	Year         int      `json:"year"`
	ReleaseDate  string   `json:"releaseDate"`
	Runtime      int      `json:"runtime"`
	Genres       []string `json:"genres"`
	Countries    []string `json:"countries"`
	Vote         float64  `json:"vote"`
	VoteCount    int      `json:"voteCount"`
	Popularity   float64  `json:"popularity"`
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
	content := strings.TrimRight(baseURL(r, cfg), "/") + "/api/play/" + it.ID + "/direct"
	if cfg.Auth.Secret != "" {
		content += "?key=" + cfg.Auth.Secret
	}
	content += "\n"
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
	if in.Poster == "" || in.Backdrop == "" {
		poster, backdrop := s.lookupTMDBArtwork(r.Context(), in.Title, in.MediaType)
		if in.Poster == "" {
			in.Poster = poster
		}
		if in.Backdrop == "" {
			in.Backdrop = backdrop
		}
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
			OriginalTitle: in.Original, Overview: in.Overview, ReleaseDate: in.ReleaseDate,
			Year: in.Year, Runtime: in.Runtime, Genres: uniqueStrings(in.Genres),
			Countries: uniqueStrings(in.Countries), Vote: in.Vote, VoteCount: in.VoteCount,
			Popularity: in.Popularity, MetaAt: now,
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

// libCard is one card in the library UI: a movie file, or a whole TV show
// with all of its episodes folded into a single entry.
type libCard struct {
	store.LibItem
	EpisodeCount int      `json:"episodeCount,omitempty"`
	EpisodeIDs   []string `json:"episodeIds,omitempty"`
	WatchedCount int      `json:"watchedCount,omitempty"`
	SeriesPct    int      `json:"seriesPct,omitempty"`
	fileNames    []string
}

func itemPct(it store.LibItem) float64 {
	if it.Duration > 0 && it.PlayPos > 0 {
		p := it.PlayPos / it.Duration
		if p > 1 {
			p = 1
		}
		return p
	}
	return 0
}

// buildLibraryCards folds episodes of the same TV show into one card. The
// representative episode (card.ID) is the one playback should resume from:
// the last watched unfinished episode, otherwise the next unwatched one,
// otherwise the first episode when the whole show has been watched.
func buildLibraryCards(lib []store.LibItem) []libCard {
	groups := map[string][]store.LibItem{}
	order := make([]string, 0, len(lib))
	for _, it := range lib {
		key := "file:" + it.ID
		if it.MediaType == "tv" && strings.TrimSpace(it.Title) != "" {
			key = "tv:" + strings.TrimSpace(it.Title)
		}
		if _, ok := groups[key]; !ok {
			order = append(order, key)
		}
		groups[key] = append(groups[key], it)
	}
	cards := make([]libCard, 0, len(order))
	for _, key := range order {
		eps := groups[key]
		if len(eps) == 1 {
			c := libCard{LibItem: eps[0]}
			c.fileNames = []string{eps[0].FileName}
			cards = append(cards, c)
			continue
		}
		sort.SliceStable(eps, func(i, j int) bool {
			if eps[i].Season != eps[j].Season {
				return eps[i].Season < eps[j].Season
			}
			if eps[i].Episode != eps[j].Episode {
				return eps[i].Episode < eps[j].Episode
			}
			return eps[i].FileName < eps[j].FileName
		})
		card := libCard{EpisodeCount: len(eps)}
		card.EpisodeIDs = make([]string, 0, len(eps))
		card.fileNames = make([]string, 0, len(eps))
		var totalSize int64
		var maxAdded, maxPlayed time.Time
		lastPlayedIdx := -1
		pctSum := 0.0
		watched := 0
		allStrm := true
		strmPath := ""
		poster, backdrop := "", ""
		for i, it := range eps {
			card.EpisodeIDs = append(card.EpisodeIDs, it.ID)
			card.fileNames = append(card.fileNames, it.FileName)
			totalSize += it.Size
			if it.AddedAt.After(maxAdded) {
				maxAdded = it.AddedAt
			}
			if !it.LastPlayed.IsZero() && it.LastPlayed.After(maxPlayed) {
				maxPlayed = it.LastPlayed
				lastPlayedIdx = i
			}
			p := itemPct(it)
			pctSum += p
			if p >= 0.95 {
				watched++
			}
			if it.STRMPath == "" {
				allStrm = false
			} else if strmPath == "" {
				strmPath = it.STRMPath
			}
			if poster == "" && it.Poster != "" {
				poster = it.Poster
			}
			if backdrop == "" && it.Backdrop != "" {
				backdrop = it.Backdrop
			}
		}
		repIdx := 0
		if lastPlayedIdx >= 0 {
			if itemPct(eps[lastPlayedIdx]) < 0.95 {
				repIdx = lastPlayedIdx
			} else {
				repIdx = -1
				for i := lastPlayedIdx + 1; i < len(eps); i++ {
					if itemPct(eps[i]) < 0.95 {
						repIdx = i
						break
					}
				}
				if repIdx < 0 {
					for i := 0; i < len(eps); i++ {
						if itemPct(eps[i]) < 0.95 {
							repIdx = i
							break
						}
					}
				}
				if repIdx < 0 {
					repIdx = 0 // whole show finished: replay from episode 1
				}
			}
		}
		card.LibItem = eps[repIdx]
		card.Size = totalSize
		card.AddedAt = maxAdded
		card.LastPlayed = maxPlayed
		if poster != "" {
			card.Poster = poster
		}
		if backdrop != "" {
			card.Backdrop = backdrop
		}
		card.STRMPath = ""
		if allStrm {
			card.STRMPath = strmPath
		}
		card.WatchedCount = watched
		card.SeriesPct = int(pctSum/float64(len(eps))*100 + 0.5)
		cards = append(cards, card)
	}
	return cards
}

func (s *Server) handleLibrary(w http.ResponseWriter, r *http.Request) {
	snap := s.st.Snapshot()
	q := r.URL.Query()
	typ := q.Get("type")
	search := strings.ToLower(strings.TrimSpace(q.Get("q")))
	page, _ := strconv.Atoi(q.Get("page"))
	if page < 1 {
		page = 1
	}
	pageSize, _ := strconv.Atoi(q.Get("pageSize"))
	if pageSize < 1 || pageSize > 200 {
		pageSize = 24
	}
	cards := buildLibraryCards(snap.Library)
	counts := map[string]int{"all": len(cards), "movie": 0, "tv": 0}
	typed := make([]libCard, 0, len(cards))
	metaPending := false
	for _, it := range cards {
		if it.MediaType == "tv" {
			counts["tv"]++
		} else {
			counts["movie"]++
		}
		if metaNeeded(it.LibItem) {
			metaPending = true
		}
		if typ == "movie" && it.MediaType == "tv" {
			continue
		}
		if typ == "tv" && it.MediaType != "tv" {
			continue
		}
		if search != "" {
			hit := strings.Contains(strings.ToLower(it.Title), search) || strings.Contains(strings.ToLower(it.FileName), search) ||
				strings.Contains(strings.ToLower(it.OriginalTitle), search)
			for _, fn := range it.fileNames {
				if hit {
					break
				}
				hit = strings.Contains(strings.ToLower(fn), search)
			}
			if !hit {
				continue
			}
		}
		typed = append(typed, it)
	}
	filtered := filterLibraryCards(typed, q)
	total := len(filtered)
	totalPages := (total + pageSize - 1) / pageSize
	if totalPages < 1 {
		totalPages = 1
	}
	if page > totalPages {
		page = totalPages
	}
	start := (page - 1) * pageSize
	end := start + pageSize
	if end > total {
		end = total
	}
	items := filtered[start:end]
	if items == nil {
		items = []libCard{}
	}
	if metaPending {
		s.ensureLibraryMeta()
	}
	writeJSON(w, 200, map[string]any{
		"items": items, "total": total, "page": page, "pageSize": pageSize,
		"totalPages": totalPages, "counts": counts, "strmDir": snap.Config.Play.STRMDir,
		"metaPending": metaPending,
	})
}

func (s *Server) purgeItemCaches(id string) {
	s.probeMu.Lock()
	delete(s.probes, id)
	s.probeMu.Unlock()
	s.downMu.Lock()
	delete(s.downs, id)
	s.downMu.Unlock()
}

// handleLibraryDeleteBatch deletes selected items from the local library, their
// .strm files, and optionally the actual files in the user's 115 drive.
func (s *Server) handleLibraryDeleteBatch(w http.ResponseWriter, r *http.Request) {
	var in struct {
		IDs       []string `json:"ids"`
		DeletePan bool     `json:"deletePan"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	ids := map[string]bool{}
	for _, id := range in.IDs {
		if id != "" {
			ids[id] = true
		}
	}
	if len(ids) == 0 {
		writeErr(w, 400, "未选择要删除的文件")
		return
	}
	snap := s.st.Snapshot()
	var targets []store.LibItem
	var fileIDs []string
	for _, it := range snap.Library {
		if !ids[it.ID] {
			continue
		}
		targets = append(targets, it)
		if it.ID != "" && it.ID != "0" {
			fileIDs = append(fileIDs, it.ID)
		}
	}
	if len(targets) == 0 {
		writeErr(w, 404, "未找到对应的影视库条目")
		return
	}
	if in.DeletePan {
		if strings.TrimSpace(snap.Config.Pan115.Cookie) == "" {
			writeErr(w, 400, "尚未登录 115 网盘，无法同步删除网盘文件（可关闭联动删除仅移除本地记录）")
			return
		}
		// Group by parent CID so 115 rb/delete receives the correct pid.
		byCID := map[string][]string{}
		for _, it := range targets {
			cid := it.CID
			if cid == "" {
				cid = "0"
			}
			byCID[cid] = append(byCID[cid], it.ID)
		}
		ctx, cancel := context.WithTimeout(r.Context(), 40*time.Second)
		defer cancel()
		client := pan115.New(snap.Config.Pan115.Cookie)
		for cid, fids := range byCID {
			if err := client.DeleteFiles(ctx, cid, fids); err != nil {
				writeErr(w, 502, "删除 115 网盘文件失败："+err.Error()+"（本地记录未删除，可重试或仅移除本地）")
				return
			}
		}
	}
	for _, it := range targets {
		if it.STRMPath != "" {
			_ = os.Remove(it.STRMPath)
		}
		_ = s.st.RemoveItem(it.ID)
		s.purgeItemCaches(it.ID)
	}
	writeJSON(w, 200, map[string]any{"ok": true, "deleted": len(targets), "panDeleted": in.DeletePan, "fileIds": fileIDs})
}

func (s *Server) handleLibraryDelete(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	deletePan := r.URL.Query().Get("pan") == "1" || r.URL.Query().Get("deletePan") == "true"
	if deletePan {
		s.handleLibraryDeleteBatch(w, r)
		return
	}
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
	s.purgeItemCaches(id)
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
	// A TV card stands for the whole show: generate STRM for every episode.
	targets := []store.LibItem{*item}
	if item.MediaType == "tv" && strings.TrimSpace(item.Title) != "" {
		targets = targets[:0]
		for _, it := range snap.Library {
			if it.MediaType == "tv" && strings.TrimSpace(it.Title) == strings.TrimSpace(item.Title) {
				targets = append(targets, it)
			}
		}
	}
	repPath := ""
	p := ""
	written := 0
	for i := range targets {
		it := &targets[i]
		path := s.writeSTRM(r, snap.Config, it)
		if path == "" {
			continue
		}
		written++
		_ = s.st.UpdateItem(it.ID, func(dst *store.LibItem) { dst.STRMPath = path })
		if it.ID == id {
			repPath = path
		}
		if p == "" {
			p = path
		}
	}
	if written == 0 {
		writeErr(w, 500, "写入 STRM 失败，请检查 STRM 目录配置")
		return
	}
	if repPath != "" {
		p = repPath
	}
	content, _ := os.ReadFile(p)
	writeJSON(w, 200, map[string]any{"ok": true, "path": p, "content": strings.TrimSpace(string(content)), "count": written})
}

// unused imports guard
var _ = errors.New
var _ = fmt.Sprintf
var _ = unicode.IsSpace
