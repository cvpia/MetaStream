package server

import (
	"archive/zip"
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"meta/internal/store"
)

const (
	osAPIBase     = "https://api.opensubtitles.com/api/v1"
	osUserAgent   = "MetaStream v1.0"
	subCacheLimit = 64
	subCacheTTL   = 6 * time.Hour
)

type subCacheEntry struct {
	Name string
	Data []byte
	At   time.Time
}

// subHTTPClient routes subtitle API/CDN requests through the configured proxy
// (reusing the TMDB proxy if set, otherwise environment / direct).
func (s *Server) subHTTPClient() *http.Client {
	tr := http.DefaultTransport.(*http.Transport).Clone()
	if p := strings.TrimSpace(s.cfg().TMDB.Proxy); p != "" {
		if pu, err := url.Parse(p); err == nil {
			tr.Proxy = http.ProxyURL(pu)
		}
	}
	return &http.Client{Transport: tr, Timeout: 30 * time.Second}
}

func (s *Server) subCacheGet(key string) (*subCacheEntry, bool) {
	s.subMu.Lock()
	defer s.subMu.Unlock()
	for k, e := range s.subCache {
		if time.Since(e.At) > subCacheTTL {
			delete(s.subCache, k)
		}
	}
	e := s.subCache[key]
	if e == nil {
		return nil, false
	}
	cp := *e
	return &cp, true
}

func (s *Server) subCachePut(key, name string, data []byte) {
	s.subMu.Lock()
	defer s.subMu.Unlock()
	// Evict oldest entries beyond capacity (cap ~30MB memory).
	var sum int64
	for k, e := range s.subCache {
		if time.Since(e.At) > subCacheTTL {
			delete(s.subCache, k)
			continue
		}
		sum += int64(len(e.Data))
	}
	for len(s.subCache) >= subCacheLimit || sum > 30<<20 {
		var oldestKey string
		var oldest time.Time
		for k, e := range s.subCache {
			if oldestKey == "" || e.At.Before(oldest) {
				oldestKey, oldest = k, e.At
			}
		}
		if oldestKey == "" {
			break
		}
		sum -= int64(len(s.subCache[oldestKey].Data))
		delete(s.subCache, oldestKey)
	}
	s.subCache[key] = &subCacheEntry{Name: name, Data: data, At: time.Now()}
}

func (s *Server) handleSaveSubConfig(w http.ResponseWriter, r *http.Request) {
	var in struct {
		APIKey string `json:"apiKey"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	key := strings.TrimSpace(in.APIKey)
	_ = s.st.Update(func(d *store.Data) { d.Config.Play.SubKey = key })
	writeJSON(w, 200, map[string]any{"ok": true, "keyConfigured": key != ""})
}

type subResult struct {
	FileID    int64   `json:"fileId"`
	FileName  string  `json:"fileName"`
	Release   string  `json:"release"`
	Lang      string  `json:"lang"`
	LangLabel string  `json:"langLabel"`
	Downloads int     `json:"downloads"`
	Ratings   float64 `json:"ratings"`
	Fps       float64 `json:"fps"`
	HD        bool    `json:"hd"`
	Title     string  `json:"title"`
	Year      int     `json:"year"`
}

func subLangLabel(code string) string {
	switch strings.ToLower(code) {
	case "zh-cn", "zh_cn":
		return "简体中文"
	case "zh-tw", "zh_tw":
		return "繁體中文"
	case "zh", "chi", "zho", "zh-hans":
		return "中文"
	case "zh-hant":
		return "繁體中文"
	case "en", "eng":
		return "English"
	case "ja", "jpn":
		return "日本語"
	case "ko", "kor":
		return "한국어"
	}
	return strings.ToUpper(code)
}

func subFileAllowed(name string) bool {
	ext := strings.ToLower(filepath.Ext(name))
	switch ext {
	case ".srt", ".ass", ".ssa", ".vtt", ".txt":
		return true
	case ".sub", ".idx", ".sup":
		return false
	}
	return ext == ""
}

func (s *Server) osSearch(ctx context.Context, params url.Values) ([]subResult, int, string, error) {
	key := strings.TrimSpace(s.cfg().Play.SubKey)
	q := params.Encode()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, osAPIBase+"/subtitles?"+q, nil)
	if err != nil {
		return nil, 0, "", err
	}
	req.Header.Set("Api-Key", key)
	req.Header.Set("User-Agent", osUserAgent)
	req.Header.Set("Accept", "application/json")
	resp, err := s.subHTTPClient().Do(req)
	if err != nil {
		return nil, 0, "", fmt.Errorf("访问 OpenSubtitles 失败（可在「设置 → 播放与硬件加速」配置代理）: %w", err)
	}
	defer resp.Body.Close()
	raw, _ := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if resp.StatusCode == http.StatusUnauthorized || resp.StatusCode == http.StatusForbidden {
		return nil, 0, "", errors.New("OpenSubtitles API Key 无效或未授权（HTTP 401/403），请检查 Key 是否正确")
	}
	if resp.StatusCode == http.StatusTooManyRequests {
		return nil, 0, "", errors.New("OpenSubtitles 请求频率超限，请稍后再试")
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		var em struct {
			Message string `json:"message"`
		}
		_ = json.Unmarshal(raw, &em)
		msg := em.Message
		if msg == "" {
			msg = strings.TrimSpace(string(raw[:minInt(len(raw), 160)]))
		}
		return nil, 0, "", fmt.Errorf("OpenSubtitles 返回错误 (HTTP %d): %s", resp.StatusCode, msg)
	}
	var out struct {
		TotalCount int `json:"total_count"`
		Data       []struct {
			Attributes struct {
				Language        string  `json:"language"`
				Release         string  `json:"release"`
				DownloadCount   int     `json:"download_count"`
				Ratings         float64 `json:"ratings"`
				Fps             float64 `json:"fps"`
				HD              bool    `json:"hd"`
				HearingImpaired bool    `json:"hearing_impaired"`
				Files           []struct {
					FileID   int64  `json:"file_id"`
					FileName string `json:"file_name"`
				} `json:"files"`
				FeatureDetails struct {
					Title string `json:"title"`
					Year  int    `json:"year"`
				} `json:"feature_details"`
			} `json:"attributes"`
		} `json:"data"`
	}
	if err := json.Unmarshal(raw, &out); err != nil {
		return nil, 0, "", fmt.Errorf("解析字幕搜索结果失败: %w", err)
	}
	list := make([]subResult, 0, len(out.Data))
	for _, d := range out.Data {
		a := d.Attributes
		for _, f := range a.Files {
			if f.FileID == 0 || !subFileAllowed(f.FileName) {
				continue
			}
			fn := f.FileName
			if fn == "" {
				fn = a.Release
			}
			list = append(list, subResult{
				FileID: f.FileID, FileName: fn, Release: a.Release,
				Lang: a.Language, LangLabel: subLangLabel(a.Language),
				Downloads: a.DownloadCount, Ratings: a.Ratings, Fps: a.Fps, HD: a.HD,
				Title: a.FeatureDetails.Title, Year: a.FeatureDetails.Year,
			})
			break // one file per subtitle entry
		}
	}
	return list, out.TotalCount, "", nil
}

func (s *Server) handleSubSearch(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	item, _ := s.findItem(id)
	if item == nil {
		writeErr(w, 404, "影视库中不存在该文件")
		return
	}
	if strings.TrimSpace(s.cfg().Play.SubKey) == "" {
		writeJSON(w, 200, map[string]any{
			"keyConfigured": false, "results": []subResult{}, "total": 0,
			"message": "尚未配置 OpenSubtitles API Key：可在下方粘贴免费的 API Key（opensubtitles.com 免费注册即可获取），或直接使用「本地上传 / 字幕链接」导入字幕。",
		})
		return
	}
	q := r.URL.Query()
	keyword := strings.TrimSpace(q.Get("q"))
	mode := q.Get("mode") // auto | file | title
	if mode == "" {
		mode = "auto"
	}
	lang := q.Get("lang")
	if lang == "" {
		lang = "zh-CN,zh-TW,en"
	}
	ctx, cancel := context.WithTimeout(r.Context(), 40*time.Second)
	defer cancel()

	langs := lang
	if strings.EqualFold(lang, "all") {
		langs = ""
	}
	setCommon := func(v url.Values) {
		if langs != "" {
			v.Set("languages", langs)
		}
		v.Set("page", "1")
	}

	var list []subResult
	var total int
	var lastErr error

	if mode == "auto" && keyword == "" {
		if item.TMDBID > 0 {
			v := url.Values{"tmdb_id": {strconv.Itoa(item.TMDBID)}}
			if strings.EqualFold(item.MediaType, "tv") {
				v.Set("type", "episode")
				if item.Season > 0 {
					v.Set("season_number", strconv.Itoa(item.Season))
				}
				if item.Episode > 0 {
					v.Set("episode_number", strconv.Itoa(item.Episode))
				}
			} else {
				v.Set("type", "movie")
			}
			setCommon(v)
			list, total, _, lastErr = s.osSearch(ctx, v)
		}
		if item.TMDBID <= 0 || len(list) == 0 {
			v := url.Values{"query": {subDefaultQuery(item, mode)}}
			setCommon(v)
			list, total, _, lastErr = s.osSearch(ctx, v)
		}
	} else {
		kw := keyword
		if kw == "" {
			kw = subDefaultQuery(item, mode)
		}
		v := url.Values{"query": {kw}}
		setCommon(v)
		list, total, _, lastErr = s.osSearch(ctx, v)
	}
	if lastErr != nil {
		writeErr(w, 502, lastErr.Error())
		return
	}
	writeJSON(w, 200, map[string]any{
		"keyConfigured": true, "results": list, "total": total,
	})
}

func subDefaultQuery(item *store.LibItem, mode string) string {
	switch mode {
	case "file":
		fn := item.FileName
		return strings.TrimSuffix(fn, filepath.Ext(fn))
	case "title":
		return item.Title
	}
	if fn := strings.TrimSpace(item.FileName); fn != "" {
		return strings.TrimSuffix(fn, filepath.Ext(fn))
	}
	return item.Title
}

func (s *Server) handleSubDownload(w http.ResponseWriter, r *http.Request) {
	var in struct {
		FileID int64 `json:"fileId"`
	}
	if err := decodeBody(r, &in); err != nil || in.FileID == 0 {
		writeErr(w, 400, "缺少字幕文件 ID")
		return
	}
	cacheKey := "os:" + strconv.FormatInt(in.FileID, 10)
	if e, ok := s.subCacheGet(cacheKey); ok {
		writeJSON(w, 200, map[string]any{"fileName": e.Name, "data": e.Data, "cached": true})
		return
	}
	cfg := s.cfg()
	if strings.TrimSpace(cfg.Play.SubKey) == "" {
		writeErr(w, 400, "尚未配置 OpenSubtitles API Key")
		return
	}

	// Serialize downloads and keep >=2s spacing to stay friendly to API limits.
	s.subMu.Lock()
	wait := 2*time.Second - time.Since(s.lastSub)
	if !s.lastSub.IsZero() && wait > 0 {
		time.Sleep(wait)
	}
	s.lastSub = time.Now()
	s.subMu.Unlock()

	ctx, cancel := context.WithTimeout(r.Context(), 45*time.Second)
	defer cancel()
	reqBody, _ := json.Marshal(map[string]any{"file_id": in.FileID})
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, osAPIBase+"/download", bytes.NewReader(reqBody))
	if err != nil {
		writeErr(w, 500, err.Error())
		return
	}
	req.Header.Set("Api-Key", cfg.Play.SubKey)
	req.Header.Set("User-Agent", osUserAgent)
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "application/json")
	resp, err := s.subHTTPClient().Do(req)
	if err != nil {
		writeErr(w, 502, "请求 OpenSubtitles 下载接口失败："+err.Error())
		return
	}
	raw, _ := io.ReadAll(io.LimitReader(resp.Body, 2<<20))
	resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		var em struct {
			Message string `json:"message"`
		}
		_ = json.Unmarshal(raw, &em)
		msg := em.Message
		if msg == "" {
			msg = fmt.Sprintf("HTTP %d", resp.StatusCode)
		}
		if resp.StatusCode == 429 || strings.Contains(strings.ToLower(msg), "quota") {
			msg = "OpenSubtitles 当日下载额度已用完（免费账号每天有限额），或请换用本地上传 / 字幕链接：" + msg
		}
		writeErr(w, 502, "获取字幕下载地址失败："+msg)
		return
	}
	var dl struct {
		Link      string `json:"link"`
		FileName  string `json:"file_name"`
		Remaining int    `json:"remaining"`
	}
	if err := json.Unmarshal(raw, &dl); err != nil || dl.Link == "" {
		writeErr(w, 502, "OpenSubtitles 未返回下载链接")
		return
	}
	data, err := s.fetchSubBytes(ctx, dl.Link)
	if err != nil {
		writeErr(w, 502, "下载字幕文件失败："+err.Error())
		return
	}
	name := dl.FileName
	if name == "" {
		name = "subtitle.srt"
	}
	s.subCachePut(cacheKey, name, data)
	writeJSON(w, 200, map[string]any{"fileName": name, "data": data, "remaining": dl.Remaining})
}

func (s *Server) handleSubFetchURL(w http.ResponseWriter, r *http.Request) {
	var in struct {
		URL string `json:"url"`
	}
	if err := decodeBody(r, &in); err != nil || strings.TrimSpace(in.URL) == "" {
		writeErr(w, 400, "请输入字幕链接")
		return
	}
	rawURL := strings.TrimSpace(in.URL)
	u, err := url.Parse(rawURL)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") {
		writeErr(w, 400, "链接需以 http:// 或 https:// 开头")
		return
	}
	sum := sha256.Sum256([]byte(rawURL))
	cacheKey := "url:" + hex.EncodeToString(sum[:])
	if e, ok := s.subCacheGet(cacheKey); ok {
		writeJSON(w, 200, map[string]any{"fileName": e.Name, "data": e.Data, "cached": true})
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 40*time.Second)
	defer cancel()
	b, err := s.fetchSubBytes(ctx, rawURL)
	if err != nil {
		writeErr(w, 502, "下载字幕失败："+err.Error())
		return
	}
	name := filepath.Base(u.Path)
	name, _ = url.PathUnescape(name)
	if name == "" || name == "/" || name == "." {
		name = "subtitle.srt"
	}
	// ZIP archives: pick the best text subtitle inside.
	if len(b) > 4 && bytes.Equal(b[:4], []byte{'P', 'K', 0x03, 0x04}) || strings.HasSuffix(strings.ToLower(name), ".zip") {
		fn, inner, zerr := pickFromZip(b)
		if zerr != nil {
			writeErr(w, 422, zerr.Error())
			return
		}
		name, b = fn, inner
	} else if len(b) >= 4 && string(b[:4]) == "Rar!" {
		writeErr(w, 422, "暂不支持 RAR 压缩包，请改用 ZIP 压缩包或直接下载 SRT / ASS 文件")
		return
	} else {
		trim := bytes.TrimSpace(b)
		if bytes.HasPrefix(bytes.ToLower(trim[:minInt(len(trim), 32)]), []byte("<!doctype html")) || bytes.HasPrefix(bytes.ToLower(trim[:minInt(len(trim), 32)]), []byte("<html")) {
			writeErr(w, 422, "该链接打开的是网页而不是字幕文件，请右键复制字幕文件的直接下载地址")
			return
		}
	}
	s.subCachePut(cacheKey, name, b)
	writeJSON(w, 200, map[string]any{"fileName": name, "data": b})
}

func (s *Server) fetchSubBytes(ctx context.Context, rawURL string) ([]byte, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")
	resp, err := s.subHTTPClient().Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("HTTP %d", resp.StatusCode)
	}
	b, err := io.ReadAll(io.LimitReader(resp.Body, 24<<20))
	if err != nil {
		return nil, err
	}
	if len(b) == 0 {
		return nil, errors.New("文件为空")
	}
	return b, nil
}

func pickFromZip(b []byte) (string, []byte, error) {
	zr, err := zip.NewReader(bytes.NewReader(b), int64(len(b)))
	if err != nil {
		return "", nil, fmt.Errorf("解压 ZIP 失败：%w", err)
	}
	type cand struct {
		name  string
		f     *zip.File
		score int
	}
	cands := []cand{}
	for _, f := range zr.File {
		if f.FileInfo().IsDir() {
			continue
		}
		low := strings.ToLower(f.Name)
		ext := filepath.Ext(low)
		base := 0
		switch ext {
		case ".srt":
			base = 300
		case ".ass", ".ssa":
			base = 260
		case ".vtt":
			base = 220
		default:
			continue
		}
		// Prefer simplified / bilingual Chinese subtitle tracks when present.
		if strings.Contains(low, "chs") || strings.Contains(low, "简") || strings.Contains(low, "sc") || strings.Contains(low, "zh-cn") {
			base += 40
		}
		if strings.Contains(low, "cht") || strings.Contains(low, "繁") || strings.Contains(low, "tc") {
			base -= 10
		}
		if f.UncompressedSize64 > 5<<20 {
			continue
		}
		cands = append(cands, cand{f.Name, f, base})
	}
	if len(cands) == 0 {
		return "", nil, errors.New("压缩包内没有找到 SRT / ASS / VTT 字幕文件")
	}
	// Highest score, then largest file size.
	best := cands[0]
	for _, c := range cands[1:] {
		if c.score > best.score || (c.score == best.score && c.f.UncompressedSize64 > best.f.UncompressedSize64) {
			best = c
		}
	}
	rc, err := best.f.Open()
	if err != nil {
		return "", nil, err
	}
	defer rc.Close()
	data, err := io.ReadAll(io.LimitReader(rc, 6<<20))
	if err != nil {
		return "", nil, err
	}
	return best.name, data, nil
}

func minInt(a, b int) int {
	if a < b {
		return a
	}
	return b
}
