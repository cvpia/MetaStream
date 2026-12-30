package server

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"path"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"

	"meta/internal/pan115"
	"meta/internal/store"
)

// sharePickTarget describes the exact TMDB/Douban entry we are looking for.
type sharePickTarget struct {
	Title         string
	OriginalTitle string
	Year          int
	TMDBID        int
	MediaType     string // movie | tv
	Season        int
	TotalEpisodes int
	Covered       map[int]bool // already saved episodes (for incremental backfill)
}

type shareCandidate struct {
	item    pan115.ShareItem
	path    string
	episode int
	score   int
	isDir   bool
}

type sharePickResult struct {
	Items    []pan115.ShareItem
	Names    []string
	Episodes []int
	Matched  bool
	Reason   string
}

const (
	maxShareDepth = 3
	maxShareNodes = 400
)

var (
	reYear = regexp.MustCompile(`(^|[^0-9])((?:19|20)\d{2})([^0-9]|$)`)
	reBracket = regexp.MustCompile(`\[[^\]]*\]|（[^）]*）|\([^)]*\)`)
	reReleaseTags = regexp.MustCompile(`(?i)(?:\b(?:2160p|4k|uhd|1440p|2k|1080p|720p|576p|480p|blu-?ray|bdrip|remux|web-?dl|webrip|hdtv|dvdrip|x264|x265|h\.?264|h\.?265|hevc|avc|hdr10\+?|hdr|dolby|vision|dv|atmos|truehd|dts-?hd|dts|dd\+|eac3|ac3|aac|flac|10bit|8bit|mkv|mp4|m2ts|ts|iso|avi|rmvb|wmv|mov|imax|uncut|extended|director'?s.?cut|theatrical)\b|中英|双语|国配|粤语|简繁|字幕组|原盘|国英|完整版|未删减|修复版|高清|超清|蓝光|全集)`)
	reEpisodeTags = regexp.MustCompile(`(?i)([sS]\d{1,2}[\s._-]?[eE][pP]?\d{1,3}|[sS]\d{1,2}(?:[\s._-]|$)|第\s*\d{1,2}\s*[季部]|第\s*\d{1,3}\s*[集话話]|全\s*\d{1,3}\s*集|\d{1,3}\s*集全|ep?\d{1,3}(?:[^a-z0-9]|$)|(?:^|[\s._-])e\d{1,3}(?:[\s._-]|$))`)
	reExclude = regexp.MustCompile(`(?i)(预告|花絮|样片|幕后|特辑|宣传片|片头|片尾|海报|封面|字幕|音轨|ost|原声|花絮|trailer|teaser|sample|extras?|bonus|behind.?the.?scenes|featurette|menu|thumbnail|preview|mv)`)
	re4K = regexp.MustCompile(`(?i)(2160p|4k|uhd|超4k)`)
	re2K = regexp.MustCompile(`(?i)(1440p|2k)`)
	reSeasonDir = regexp.MustCompile(`(?i)([sS](\d{1,2})|第\s*(\d{1,2})\s*季)`)
)

// stripReleaseTags removes technical tokens, years, episode markers and
// bracketed group names, leaving the core work title for strict comparison.
func stripReleaseTags(name string) string {
	s := strings.TrimSuffix(name, path.Ext(name))
	s = reBracket.ReplaceAllString(s, " ")
	s = reReleaseTags.ReplaceAllString(s, " ")
	s = reEpisodeTags.ReplaceAllString(s, " ")
	s = reYear.ReplaceAllString(s, " ")
	return normLibTitle(s)
}

func yearsIn(name string) []int {
	var out []int
	for _, m := range reYear.FindAllStringSubmatch(name, -1) {
		if y, err := strconv.Atoi(m[2]); err == nil {
			out = append(out, y)
		}
	}
	return out
}

func yearConflict(name string, want int) bool {
	if want <= 0 {
		return false
	}
	for _, y := range yearsIn(name) {
		if y > 0 && (y < want-1 || y > want+1) {
			return true
		}
	}
	return false
}

func coreTitleEquals(name, title string) bool {
	core := stripReleaseTags(name)
	nt := normLibTitle(title)
	return nt != "" && core == nt
}

// shareEntryMatches enforces strict TMDB/Douban alignment: exact core title,
// no conflicting year, no extras/trailers, and valid season/episode parsing.
func shareEntryMatches(name, parent string, t sharePickTarget) (episode int, score int, ok bool) {
	if reExclude.MatchString(name) {
		return 0, 0, false
	}
	if yearConflict(name, t.Year) {
		return 0, 0, false
	}
	// Parent years only bind when the parent itself is a single-work folder.
	if parent != "" && coreTitleEquals(parent, t.Title) && yearConflict(parent, t.Year) {
		return 0, 0, false
	}
	full := name
	if parent != "" {
		full = parent + "/" + name
	}
	core := stripReleaseTags(name)
	titles := []string{t.Title, t.OriginalTitle}
	matchedTitle := false
	for _, title := range titles {
		nt := normLibTitle(title)
		if nt == "" {
			continue
		}
		if core == nt {
			matchedTitle = true
			break
		}
		// Allow the core title followed only by pure episode numbers.
		if strings.HasPrefix(core, nt) {
			rest := strings.TrimLeft(strings.TrimPrefix(core, nt), "0123456789")
			if rest == "" {
				matchedTitle = true
				break
			}
		}
	}
	if !matchedTitle {
		return 0, 0, false
	}
	score = shareVersionScore(name, 0)
	if yearInRange(name, t.Year) {
		score += 80
	}
	if t.MediaType == "tv" {
		season, ep := parseSeasonEpisode(full)
		if season > 0 && t.Season > 0 && season != t.Season {
			return 0, 0, false
		}
		if ep <= 0 {
			return 0, score, true
		}
		if t.Covered[ep] {
			return 0, 0, false
		}
		return ep, score, true
	}
	return 0, score, true
}

func yearInRange(name string, want int) bool {
	if want <= 0 {
		return false
	}
	for _, y := range yearsIn(name) {
		if y >= want-1 && y <= want+1 {
			return true
		}
	}
	return false
}

// shareVersionScore implements the user's preference: MKV first, then 4K > 2K.
func shareVersionScore(name string, size int64) int {
	score := 0
	ext := strings.ToLower(strings.TrimPrefix(path.Ext(name), "."))
	switch ext {
	case "mkv":
		score += 1000
	case "iso":
		score += 400
	case "mp4", "m2ts", "ts":
		score += 50
	}
	low := strings.ToLower(name)
	switch {
	case re4K.MatchString(low):
		score += 400
	case re2K.MatchString(low):
		score += 300
	case strings.Contains(low, "1080"):
		score += 200
	case strings.Contains(low, "720"):
		score += 100
	}
	if strings.Contains(low, "remux") || strings.Contains(low, "原盘") {
		score += 60
	}
	if strings.Contains(low, "hdr") || strings.Contains(low, "dolby") || strings.Contains(low, "dv") || strings.Contains(low, "atmos") {
		score += 30
	}
	if size > 0 {
		score += int(minInt64(size/(1024*1024*1024), 100) / 10)
	}
	return score
}

// pickFromShare walks a 115 share (including nested folders) and returns only
// the entries that precisely match the requested TMDB/Douban work.
func pickFromShare(ctx context.Context, client *pan115.Client, shareCode, pwd string, t sharePickTarget) (*sharePickResult, error) {
	var list []shareCandidate
	visited := 0
	var walk func(cid, prefix, parent string, depth int) error
	walk = func(cid, prefix, parent string, depth int) error {
		if depth < 0 || visited >= maxShareNodes {
			return nil
		}
		var snap *pan115.ShareSnap
		var err error
		if prefix == "" {
			snap, err = client.ShareSnap(ctx, shareCode, pwd)
		} else {
			snap, err = client.ShareSnapDir(ctx, shareCode, pwd, cid)
		}
		if err != nil {
			return err
		}
		visited += len(snap.Items)
		for _, it := range snap.Items {
			if ctx.Err() != nil {
				return ctx.Err()
			}
			p := it.Name
			if prefix != "" {
				p = prefix + "/" + it.Name
			}
			ep, sc, ok := shareEntryMatches(it.Name, parent, t)
			if ok {
				list = append(list, shareCandidate{item: it, path: p, episode: ep, score: sc, isDir: it.IsDir})
			}
			if it.IsDir && depth > 0 {
				nextParent := it.Name
				if coreTitleEquals(it.Name, t.Title) {
					nextParent = it.Name
				} else if parent != "" {
					nextParent = parent
				} else {
					nextParent = ""
				}
				if err := walk(it.CID, p, nextParent, depth-1); err != nil {
					return err
				}
			}
		}
		return nil
	}
	if err := walk("", "", "", maxShareDepth); err != nil {
		return nil, err
	}

	var files, dirs []shareCandidate
	for _, c := range list {
		if c.isDir {
			dirs = append(dirs, c)
		} else {
			files = append(files, c)
		}
	}
	sort.SliceStable(files, func(i, j int) bool {
		if files[i].score != files[j].score {
			return files[i].score > files[j].score
		}
		return files[i].path < files[j].path
	})

	out := &sharePickResult{}
	if t.MediaType == "tv" {
		byEp := map[int]shareCandidate{}
		for _, c := range files {
			if c.episode <= 0 {
				continue
			}
			if old, ok := byEp[c.episode]; !ok || c.score > old.score {
				byEp[c.episode] = c
			}
		}
		var eps []int
		for ep := range byEp {
			eps = append(eps, ep)
		}
		sort.Ints(eps)
		for _, ep := range eps {
			c := byEp[ep]
			out.Items = append(out.Items, c.item)
			out.Names = append(out.Names, c.path)
			out.Episodes = append(out.Episodes, ep)
		}
		if len(out.Items) == 0 {
			// Only accept a whole-season folder when its name identifies the exact season.
			for _, c := range dirs {
				if m := reSeasonDir.FindStringSubmatch(c.item.Name); len(m) >= 2 {
					s, _ := strconv.Atoi(firstNonEmpty(m[2], m[3]))
					if t.Season <= 0 || s == t.Season {
						out.Items = append(out.Items, c.item)
						out.Names = append(out.Names, c.path)
						break
					}
				}
			}
		}
	} else {
		if len(files) > 0 {
			out.Items = append(out.Items, files[0].item)
			out.Names = append(out.Names, files[0].path)
		} else if len(dirs) > 0 {
			// A folder is accepted only when its own name is the exact work title.
			sort.SliceStable(dirs, func(i, j int) bool { return dirs[i].score > dirs[j].score })
			for _, c := range dirs {
				if coreTitleEquals(c.item.Name, t.Title) || coreTitleEquals(c.item.Name, t.OriginalTitle) {
					out.Items = append(out.Items, c.item)
					out.Names = append(out.Names, c.path)
					break
				}
			}
		}
	}
	out.Matched = len(out.Items) > 0
	if !out.Matched {
		out.Reason = "分享内未找到与 TMDB/豆瓣当前条目精确匹配的资源，已跳过不保存"
	}
	return out, nil
}

func shareItemID(it pan115.ShareItem) string {
	if it.IsDir {
		return strings.TrimSpace(it.CID)
	}
	id := strings.TrimSpace(it.FID)
	if id == "" || id == "0" {
		id = strings.TrimSpace(it.CID)
	}
	return id
}

func shareItemName(it pan115.ShareItem) string {
	s := strings.TrimSpace(it.Name)
	if i := strings.LastIndex(s, "/"); i >= 0 {
		return s[i+1:]
	}
	return s
}

// seasonTotalEpisodes resolves TMDB episode count for the requested season.
// It falls back to the caller-provided value or 0 when TMDB is unavailable.
func (s *Server) seasonTotalEpisodes(ctx context.Context, tmdbID, season int) int {
	if tmdbID <= 0 || season <= 0 {
		return 0
	}
	cl, err := s.tmdbClient()
	if err != nil {
		return 0
	}
	d, err := cl.Detail(ctx, "tv", tmdbID)
	if err != nil || d == nil {
		return 0
	}
	for _, se := range d.Seasons {
		if se.Number == season {
			return se.Episodes
		}
	}
	return 0
}

// updateSeriesProgress merges newly saved episodes and persists the coverage
// for incremental backfill on later searches.
func (s *Server) updateSeriesProgress(t sharePickTarget, picked []int, shareLink, pwd string) store.SeriesProgress {
	all := s.st.GetSeriesProgress()
	idx := -1
	for i := range all {
		if all[i].TMDBID == t.TMDBID && all[i].Season == t.Season {
			idx = i
			break
		}
	}
	var p store.SeriesProgress
	if idx >= 0 {
		p = all[idx]
	} else {
		p = store.SeriesProgress{TMDBID: t.TMDBID, Season: t.Season, Title: t.Title}
	}
	if t.TotalEpisodes > 0 {
		p.Total = t.TotalEpisodes
	}
	has := map[int]bool{}
	for _, n := range p.Covered {
		has[n] = true
	}
	for _, n := range picked {
		if n > 0 {
			has[n] = true
		}
	}
	p.Covered = make([]int, 0, len(has))
	for n := range has {
		p.Covered = append(p.Covered, n)
	}
	sort.Ints(p.Covered)
	if shareLink != "" {
		p.ShareLink = shareLink
		p.Password = pwd
	}
	p.UpdatedAt = time.Now()
	if idx >= 0 {
		all[idx] = p
	} else {
		all = append(all, p)
	}
	if err := s.st.SaveSeriesProgress(all); err != nil {
		s.log().Warn("library", "保存剧集进度失败", map[string]any{"error": err.Error()})
	}
	return p
}

func (s *Server) getSeriesProgress(tmdbID, season int) *store.SeriesProgress {
	if tmdbID <= 0 {
		return nil
	}
	for _, p := range s.st.GetSeriesProgress() {
		if p.TMDBID == tmdbID && p.Season == season {
			cp := p
			return &cp
		}
	}
	return nil
}

var errShareNoMatch = errors.New("分享内未找到精确匹配资源")

func (s *Server) isPanSouTransfer(in transferReq) bool {
	if strings.EqualFold(strings.TrimSpace(in.SourceName), "PanSou") {
		return true
	}
	if in.ResourceID > 0 {
		s.resMu.Lock()
		m := s.resMeta[in.ResourceID]
		mode := ""
		if m != nil {
			mode = m.AccessMode
		}
		s.resMu.Unlock()
		if mode == "pansou" {
			return true
		}
	}
	return false
}

// transferPanSouShare picks only the exact TMDB/Douban match from a PanSou
// 115 share, transfers those file IDs, and tracks episode coverage for backfill.
func (s *Server) transferPanSouShare(baseCtx context.Context, r *http.Request, in transferReq) (map[string]any, error) {
	cfg := s.cfg()
	shareCode, pwd := pan115.ParseShareLink(in.ShareLink, in.ReceiveCode)
	if shareCode == "" {
		return nil, errors.New("无法识别 115 分享链接")
	}
	ctx, cancel := context.WithTimeout(baseCtx, 120*time.Second)
	defer cancel()
	client := pan115.New(cfg.Pan115.Cookie)
	if s.pan115Factory != nil {
		client = s.pan115Factory(cfg.Pan115.Cookie)
	}

	season := in.Season
	if season <= 0 {
		season = 1
	}
	total := in.TotalEpisodes
	if in.MediaType == "tv" && total <= 0 {
		total = s.seasonTotalEpisodes(ctx, in.TMDBID, season)
	}
	covered := map[int]bool{}
	if in.MediaType == "tv" {
		if p := s.getSeriesProgress(in.TMDBID, season); p != nil {
			for _, n := range p.Covered {
				covered[n] = true
			}
		}
	}
	target := sharePickTarget{
		Title: in.Title, OriginalTitle: in.Original, Year: in.Year,
		TMDBID: in.TMDBID, MediaType: in.MediaType, Season: season,
		TotalEpisodes: total, Covered: covered,
	}
	pick, err := pickFromShare(ctx, client, shareCode, pwd, target)
	if err != nil {
		return nil, fmt.Errorf("读取分享失败：%w", pan115.FriendlyShareErr(err))
	}
	if !pick.Matched {
		s.log().Info("transfer", "PanSou 分享精准匹配未命中，跳过保存", map[string]any{
			"title": in.Title, "shareCode": shareCode, "season": season,
		})
		return map[string]any{"ok": true, "skipped": true, "reason": pick.Reason, "count": 0}, nil
	}
	fileIDs := make([]string, 0, len(pick.Items))
	for _, it := range pick.Items {
		if id := shareItemID(it); id != "" {
			fileIDs = append(fileIDs, id)
		}
	}
	if len(fileIDs) == 0 {
		return nil, errors.New("分享条目缺少有效 ID")
	}

	s.enrichTransferForCategory(ctx, &in)
	tf, err := s.prepareTargetFolder(ctx, client, cfg, in, in.Title)
	if err != nil {
		return nil, err
	}
	rec := &store.TransferRecord{
		Kind: "share", Title: tf.Title, MediaType: in.MediaType, TMDBID: in.TMDBID,
		Category: tf.Category, PanPath: tf.PanPath, StrmDir: cfg.Play.STRMDir,
		Source: in.ShareLink, ResourceID: in.ResourceID, Status: "downloading",
	}
	_ = s.st.RecordTransfer(rec)
	if err := client.ShareReceive(ctx, shareCode, pwd, fileIDs, tf.TargetCID); err != nil {
		rec.Status, rec.Message = "failed", err.Error()
		_ = s.st.RecordTransfer(rec)
		return nil, fmt.Errorf("115 转存失败：%w", pan115.FriendlyShareErr(err))
	}
	var prog *store.SeriesProgress
	if in.MediaType == "tv" {
		p := s.updateSeriesProgress(target, pick.Episodes, in.ShareLink, pwd)
		prog = &p
		in.SeriesTotal = p.Total
		in.SeriesCovered = p.Covered
	}
	items, err := s.importTargetFolder(ctx, client, r, tf, in)
	if err != nil {
		rec.Status, rec.Message = "failed", err.Error()
		_ = s.st.RecordTransfer(rec)
		return nil, err
	}
	rec.Status, rec.ItemCount = "completed", len(items)
	_ = s.st.RecordTransfer(rec)
	s.log().Info("transfer", "PanSou 115 精准转存完成", map[string]any{
		"title": tf.Title, "panPath": tf.PanPath, "items": len(items),
		"picked": pick.Names, "episodes": pick.Episodes, "resourceId": in.ResourceID,
	})
	out := map[string]any{
		"ok": true, "folder": tf.RelDir, "panPath": tf.PanPath, "category": tf.Category,
		"mount": mountDirName(cfg.Mount), "targetCid": tf.TargetCID,
		"items": items, "count": len(items), "picked": pick.Names,
	}
	if prog != nil {
		out["seriesTotal"] = prog.Total
		out["seriesCovered"] = prog.Covered
		out["missing"] = prog.Missing()
	}
	return out, nil
}
