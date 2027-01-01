package server

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"
	"unicode"

	"meta/internal/cuegateway"
	"meta/internal/media"
	"meta/internal/pan115"
	"meta/internal/pansou"
	"meta/internal/store"
)

func (s *Server) gw() *cuegateway.Client {
	cfg := s.cfg().Cue
	return cuegateway.New(cfg.BaseURL, cfg.Token)
}

func (s *Server) panSouClient() *pansou.Client {
	cfg := s.cfg().PanSou
	return pansou.New(pansou.EffectiveBase(cfg.BaseURL, cfg.Disabled), cfg.Token)
}

// findCacheTTL: repeat clicks on the same title are served from memory and
// never touch the Cue gateway again until the entry expires.
const (
	findCacheTTL = 5 * time.Minute
	findCooldown = 3 * time.Second
)

type findCacheEntry struct {
	res *cuegateway.FindResult
	at  time.Time
}

func (s *Server) clearFindCache() {
	s.findMu.Lock()
	s.finds = map[string]*findCacheEntry{}
	s.findMu.Unlock()
	s.resMu.Lock()
	s.resMeta = map[int]*resCacheMeta{}
	s.lastAccess = time.Time{}
	s.resMu.Unlock()
}

// handleFindResources is the ONLY endpoint that talks to the Cue gateway, and only when
// the user explicitly clicks "查找 115 资源". One click resolves to a bounded
// request budget inside Find115 (search → resource list → one link access);
// repeat clicks within findCacheTTL cost zero upstream requests.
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
	key := fmt.Sprintf("%d|%d|%s", in.TMDBID, in.Year, strings.ToLower(strings.TrimSpace(in.Title)))
	now := time.Now()

	s.findMu.Lock()
	for k, e := range s.finds {
		if now.Sub(e.at) >= findCacheTTL {
			delete(s.finds, k)
		}
	}
	if e := s.finds[key]; e != nil {
		out := snapshotFindResult(e.res)
		s.findMu.Unlock()
		out.Cached = true
		out.Requests = cuegateway.RequestStats{}
		s.annotateFindResultInLibrary(out, in.TMDBID, in.MediaType, in.Title)
		writeJSON(w, 200, out)
		return
	}
	if !s.lastFind.IsZero() && now.Sub(s.lastFind) < findCooldown {
		wait := int((findCooldown - now.Sub(s.lastFind) + time.Second - 1) / time.Second)
		if wait < 1 {
			wait = 1
		}
		s.findMu.Unlock()
		writeErr(w, http.StatusTooManyRequests, fmt.Sprintf("操作过于频繁，请 %d 秒后再试", wait))
		return
	}
	s.lastFind = now
	s.findMu.Unlock()

	ctx, cancel := context.WithTimeout(r.Context(), 60*time.Second)
	defer cancel()

	res, psItems, err := s.findBoth(ctx, in.Title, in.OriginalTitle, in.Year, in.TMDBID, in.MediaType)
	if err != nil {
		writeErr(w, 502, err.Error())
		return
	}
	// TMDB relevance calibration: the backends search by plain text, so drop
	// unrelated hits and sink year-mismatched ones before anything is shown.
	for ci := range res.Candidates {
		if !res.Candidates[ci].Checked {
			continue
		}
		kept, dropped := calibrateResources(res.Candidates[ci].Resources, in.Title, in.OriginalTitle, in.Year)
		if dropped > 0 {
			s.log().Info("cue", "相关性校准：剔除与 TMDB 元数据不符的结果", map[string]any{
				"title": in.Title, "dropped": dropped, "kept": len(kept), "requestId": requestIDFrom(r),
			})
		}
		res.Candidates[ci].Resources = kept
	}
	// L1 of the content sieve: hide ad / trailer / tiny candidates before the
	// resource list is shown, so they are never transferred by accident.
	if n := s.filterFindResultBySieve(res, in.MediaType, s.cfg().Sieve); n > 0 {
		res.SieveFiltered = n
	}
	nowMeta := time.Now()
	pref := s.cfg().AutoPlan.Priority
	for i := range res.Candidates {
		res.Candidates[i].Movie.Cover = s.proxyImg(res.Candidates[i].Movie.Cover)
		if rs := rankResources(res.Candidates[i].Resources, pref, ""); len(rs) > 0 {
			res.Candidates[i].Resources = rs
		} else if len(res.Candidates[i].Resources) > 0 {
			// 优先条件（链接类型 / 最低分辨率）没有命中时放宽条件，保留其他可用资源。
			res.Candidates[i].Resources = rankResourcesRelaxed(res.Candidates[i].Resources, pref, "")
		}
		// Stash access tickets / pre-exposed links server-side so later copy /
		// transfer / cloud-download actions resolve by resourceId without
		// sending tickets from the client.
		s.resMu.Lock()
		for j := range res.Candidates[i].Resources {
			r := res.Candidates[i].Resources[j]
			nm := &resCacheMeta{
				Ticket: r.AccessTicket, IsMagnet: r.IsMagnet() || r.IsED2K(),
				ShareLink: r.ShareLink, ExtractionCode: r.ExtractionCode,
				Desc: r.Description, AccessMode: r.AccessMode, CachedAt: nowMeta,
			}
			// Preserve an already-resolved link cache if the ticket is unchanged.
			if old := s.resMeta[r.ID]; old != nil && old.Ticket == r.AccessTicket && old.Link != "" {
				nm.Link, nm.ResolvedAt = old.Link, old.ResolvedAt
				if nm.ShareLink == "" {
					nm.ShareLink = old.Link
				}
			}
			s.resMeta[r.ID] = nm
		}
		s.resMu.Unlock()
	}
	s.findMu.Lock()
	s.finds[key] = &findCacheEntry{res: res, at: time.Now()}
	out := snapshotFindResult(res)
	s.findMu.Unlock()
	s.annotateFindResultInLibrary(out, in.TMDBID, in.MediaType, in.Title)
	s.log().Info("cue", "查找资源完成", map[string]any{
		"title": in.Title, "candidates": len(out.Candidates), "requests": out.Requests,
		"pansou": len(psItems), "requestId": requestIDFrom(r),
	})
	writeJSON(w, 200, out)
}

// findBoth queries Cue and PanSou concurrently and returns the merged result.
// Either source may fail without blocking the other; PanSou is skipped when
// explicitly disabled.
func (s *Server) findBoth(ctx context.Context, title, altTitle string, year, tmdbID int, mediaType string) (*cuegateway.FindResult, []pansou.Item, error) {
	ps := s.panSouClient()
	type psOutcome struct {
		items []pansou.Item
		err   error
	}
	psCh := make(chan psOutcome, 1)
	if ps.Enabled() {
		go func() {
			items, err := ps.Search115(ctx, title)
			if err == nil && len(items) == 0 && strings.TrimSpace(altTitle) != "" &&
				!strings.EqualFold(strings.TrimSpace(altTitle), strings.TrimSpace(title)) {
				items, err = ps.Search115(ctx, altTitle)
			}
			psCh <- psOutcome{items, err}
		}()
	} else {
		psCh <- psOutcome{}
	}

	res, cueErr := s.gw().Find115(ctx, title, altTitle, year, tmdbID, mediaType)
	psOut := <-psCh
	if cueErr != nil && len(psOut.items) == 0 {
		if psOut.err != nil {
			s.log().Warn("pansou", "PanSou 搜索失败", map[string]any{"error": psOut.err.Error()})
		}
		return nil, nil, cueErr
	}
	if res == nil {
		res = &cuegateway.FindResult{
			Title: title, Query: firstNonEmpty(title, altTitle),
			Candidates: []cuegateway.Candidate{{
				Movie: cuegateway.Movie{
					Title: title, TMDBID: strconv.Itoa(tmdbID), TMDBMediaType: mediaType,
					ReleaseYear: year, Year: year, MovieType: mediaType,
				},
				Score: 1, Checked: true,
			}},
		}
	}
	if cueErr != nil {
		s.log().Warn("cue", "Cue 网关搜索失败，仅使用 PanSou 结果", map[string]any{"error": cueErr.Error()})
	}
	if psOut.err != nil {
		s.log().Warn("pansou", "PanSou 搜索失败，仅使用 Cue 结果", map[string]any{"error": psOut.err.Error()})
	} else if len(psOut.items) > 0 {
		mergePanSouItems(res, psOut.items, title, altTitle, year, tmdbID, mediaType)
	}
	// BT indexers (Prowlarr / Jackett / Torznab) add magnet candidates.
	if bt := s.searchIndexers(ctx, title, altTitle, mediaType); len(bt) > 0 {
		mergeTorznabResources(res, bt, title, altTitle, year, tmdbID, mediaType)
	}
	renumberResources(res)
	return res, psOut.items, nil
}

// mergePanSouItems appends PanSou 115 share links to the first candidate.
// PanSou links are already exposed share URLs: resolveResourceLink returns
// them directly without spending a Cue Resolve call.
func mergePanSouItems(res *cuegateway.FindResult, items []pansou.Item, title, altTitle string, year, tmdbID int, mediaType string) {
	if len(res.Candidates) == 0 {
		res.Candidates = []cuegateway.Candidate{{
			Movie: cuegateway.Movie{
				Title: title, TMDBID: strconv.Itoa(tmdbID), TMDBMediaType: mediaType,
				ReleaseYear: year, Year: year, MovieType: mediaType,
			},
			Score: 1, Checked: true,
		}}
	}
	c := &res.Candidates[0]
	seen := map[string]bool{}
	for _, r := range c.Resources {
		if u := strings.TrimSpace(r.ShareLink); u != "" {
			seen[u] = true
		}
	}
	for _, it := range items {
		u := strings.TrimSpace(it.URL)
		if u == "" || seen[u] {
			continue
		}
		seen[u] = true
		note := strings.TrimSpace(it.Note)
		if note == "" {
			note = title
		}
		desc := note
		if it.Source != "" {
			desc += " · " + it.Source
		}
		c.Resources = append(c.Resources, cuegateway.Resource{
			ResourceType:     "115",
			ResourceTypeDisp: "115 分享",
			ShareLink:        u,
			ExtractionCode:   it.Password,
			Description:      desc,
			ResourceDesc:     note,
			LinkExposed:      true,
			AccessMode:       "pansou",
			AddedBy:          "PanSou",
			Source:           "pansou",
			Priority:         cuegateway.DetectPriority(note),
		})
	}
}

// renumberResources assigns collision-free 1..N IDs across Cue and PanSou
// results and refreshes aggregate counters.
func renumberResources(res *cuegateway.FindResult) {
	id := 0
	seen := map[string]bool{}
	for ci := range res.Candidates {
		c := &res.Candidates[ci]
		out := make([]cuegateway.Resource, 0, len(c.Resources))
		for _, r := range c.Resources {
			key := strings.TrimSpace(r.ShareLink) + "|" + r.AccessTicket
			if seen[key] {
				continue
			}
			seen[key] = true
			id++
			r.ID = id
			out = append(out, r)
		}
		c.Resources = out
		c.AllCount = len(out)
		c.Total115, c.TotalMagnet, c.TotalED2K, c.More115 = 0, 0, 0, 0
		for _, r := range out {
			switch {
			case r.IsMagnet():
				c.TotalMagnet++
			case r.IsED2K():
				c.TotalED2K++
			case r.Is115():
				c.Total115++
			}
		}
	}
	first := 0
	if len(res.Candidates) > 0 {
		for _, r := range res.Candidates[0].Resources {
			if r.Is115() {
				first = r.ID
				break
			}
		}
		if first == 0 && len(res.Candidates[0].Resources) > 0 {
			first = res.Candidates[0].Resources[0].ID
		}
	}
	res.First115 = first
}

// ---------- Transfer ----------

type transferReq struct {
	ShareLink        string   `json:"shareLink"`
	ReceiveCode      string   `json:"receiveCode"`
	Title            string   `json:"title"`
	Poster           string   `json:"poster"`
	Backdrop         string   `json:"backdrop"`
	MediaType        string   `json:"mediaType"`
	TMDBID           int      `json:"tmdbId"`
	Season           int      `json:"season"`
	Episode          int      `json:"episode"`
	ResourceID       int      `json:"resourceId"`
	ResourceDesc     string   `json:"resourceDesc"`
	SourceName       string   `json:"sourceName"`
	TotalEpisodes    int      `json:"totalEpisodes"`
	SeriesTotal      int      `json:"-"`
	SeriesCovered    []int    `json:"-"`
	Original         string   `json:"originalTitle"`
	Overview         string   `json:"overview"`
	Year             int      `json:"year"`
	ReleaseDate      string   `json:"releaseDate"`
	Runtime          int      `json:"runtime"`
	Genres           []string `json:"genres"`
	Countries        []string `json:"countries"`
	Vote             float64  `json:"vote"`
	VoteCount        int      `json:"voteCount"`
	Popularity       float64  `json:"popularity"`
	GenreIDs         []int    `json:"genreIds"`
	OriginCountry    []string `json:"originCountry"`
	OriginalLanguage string   `json:"originalLanguage"`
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
	if r == nil {
		return "http://127.0.0.1:8080"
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

// strmBaseURL returns the address written into .strm files. When the admin
// generates STRM while browsing through localhost/127.0.0.1, other devices
// (Emby/Jellyfin/Infuse/VLC/PotPlayer) cannot reach that loopback address, so
// use the server's LAN IPv4 while keeping the current port.
func strmBaseURL(r *http.Request, cfg store.Config) string {
	if v := strings.TrimRight(strings.TrimSpace(cfg.Play.PublicURL), "/"); v != "" {
		return v
	}
	raw := baseURL(r, cfg)
	u, err := url.Parse(raw)
	if err != nil {
		return raw
	}
	if !isLoopbackHostname(u.Hostname()) {
		return raw
	}
	ip := strmLANIPv4Lookup()
	if ip == "" {
		return raw
	}
	if port := u.Port(); port != "" {
		u.Host = net.JoinHostPort(ip, port)
	} else {
		u.Host = ip
	}
	return u.String()
}

var strmLANIPv4Lookup = detectLANIPv4

func isLoopbackHostname(host string) bool {
	host = strings.Trim(strings.TrimSpace(host), "[]")
	if strings.EqualFold(host, "localhost") || host == "0.0.0.0" || host == "::" {
		return true
	}
	ip := net.ParseIP(host)
	return ip != nil && (ip.IsLoopback() || ip.IsUnspecified())
}

// detectLANIPv4 picks a reachable non-loopback IPv4 address. Inside a Docker
// bridge network that address would be the container IP (unreachable from the
// LAN), so leave PublicURL configuration to the admin there.
func detectLANIPv4() string {
	if _, err := os.Stat("/.dockerenv"); err == nil {
		return ""
	}
	ifaces, err := net.Interfaces()
	if err != nil {
		return ""
	}
	best := ""
	bestRank := 99
	for _, iface := range ifaces {
		if iface.Flags&net.FlagUp == 0 || iface.Flags&net.FlagLoopback != 0 {
			continue
		}
		addrs, err := iface.Addrs()
		if err != nil {
			continue
		}
		for _, a := range addrs {
			var ip net.IP
			switch v := a.(type) {
			case *net.IPNet:
				ip = v.IP
			case *net.IPAddr:
				ip = v.IP
			}
			if ip == nil || ip.To4() == nil || !ip.IsGlobalUnicast() || ip.IsLoopback() || ip.IsLinkLocalUnicast() {
				continue
			}
			v4 := ip.To4()
			rank := 3
			switch {
			case v4[0] == 192 && v4[1] == 168:
				rank = 0
			case v4[0] == 10:
				rank = 1
			case v4[0] == 172 && v4[1] >= 16 && v4[1] <= 31:
				rank = 2
			}
			if rank < bestRank {
				best, bestRank = v4.String(), rank
			}
		}
	}
	return best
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
	// Check 115 login before spending a Cue 网关 Resolve request.
	if strings.TrimSpace(s.cfg().Pan115.Cookie) == "" {
		writeErr(w, 400, "请先在「系统设置 → 115 网盘」登录账号")
		return
	}
	// Lazy link resolution: if the user clicks 转存 directly without copying
	// first, resolve once via Cue 网关 Resolve (cached afterwards). If they already
	// copied, the link is in cache and costs ZERO extra Access requests.
	if strings.TrimSpace(in.ShareLink) == "" && in.ResourceID != 0 {
		ctx0, cancel0 := context.WithTimeout(r.Context(), 30*time.Second)
		link, _, _, err := s.resolveResourceLink(ctx0, in.ResourceID)
		cancel0()
		if err != nil {
			writeErr(w, 502, "获取分享链接失败："+err.Error())
			return
		}
		in.ShareLink = link
	}
	res, err := s.transferCore(r.Context(), r, in)
	if err != nil {
		writeErr(w, 502, err.Error())
		return
	}
	writeJSON(w, 200, res)
}

// transferCore performs one 115 share transfer without touching HTTP responses,
// so both manual clicks and the auto-plan scheduler share the exact same path.
func (s *Server) transferCore(baseCtx context.Context, r *http.Request, in transferReq) (map[string]any, error) {
	cfg := s.cfg()
	if strings.TrimSpace(cfg.Pan115.Cookie) == "" {
		return nil, errors.New("请先在「系统设置 → 115 网盘」登录账号")
	}
	if s.isPanSouTransfer(in) {
		return s.transferPanSouShare(baseCtx, r, in)
	}
	shareCode, pwd := pan115.ParseShareLink(in.ShareLink, in.ReceiveCode)
	if shareCode == "" {
		return nil, errors.New("无法识别 115 分享链接")
	}
	if in.Poster == "" || in.Backdrop == "" {
		poster, backdrop := s.lookupTMDBArtwork(baseCtx, in.Title, in.MediaType)
		if in.Poster == "" {
			in.Poster = poster
		}
		if in.Backdrop == "" {
			in.Backdrop = backdrop
		}
	}
	client := pan115.New(cfg.Pan115.Cookie)
	ctx, cancel := context.WithTimeout(baseCtx, 90*time.Second)
	defer cancel()

	snap, err := client.ShareSnap(ctx, shareCode, pwd)
	if err != nil {
		fe := pan115.FriendlyShareErr(err)
		if fe.Error() != err.Error() {
			return nil, fmt.Errorf("读取分享失败：%w", fe)
		}
		return nil, fmt.Errorf("读取分享失败（链接失效或访问码错误）：%w", err)
	}
	fileIDs := []string{}
	var sieveDropped []sieveDrop
	for _, it := range snap.Items {
		id := it.FID
		if id == "" || id == "0" {
			id = it.CID
		}
		if id == "" || id == "0" {
			continue
		}
		// L2 (pre-transfer): a root-level video file that is obviously an ad /
		// sample is skipped before ShareReceive, so it never enters the pan.
		if !it.IsDir && it.IsVideo {
			if reason := sieveBlockReason(it.Name, "", int64(it.Size), in.MediaType, cfg.Sieve); reason != "" {
				sieveDropped = append(sieveDropped, sieveDrop{
					FileEntry: pan115.FileEntry{FID: it.FID, CID: it.CID, Name: it.Name, Size: int64(it.Size)},
					Reason:    reason,
				})
				continue
			}
		}
		fileIDs = append(fileIDs, id)
	}
	if len(sieveDropped) > 0 {
		s.log().Info("sieve", "内容筛选已跳过分享中的广告/小体积视频", map[string]any{
			"share": snap.ShareTitle, "dropped": len(sieveDropped), "example": sieveDropped[0].Name, "reason": sieveDropped[0].Reason,
		})
	}
	if len(fileIDs) == 0 && len(sieveDropped) > 0 {
		return nil, &sieveBlockedError{Total: len(sieveDropped), Reason: summarizeSieveDrops(sieveDropped)}
	}
	if len(fileIDs) == 0 {
		return nil, errors.New("分享内容为空或无权转存")
	}

	s.enrichTransferForCategory(ctx, &in)
	tf, err := s.prepareTargetFolder(ctx, client, cfg, in, snap.ShareTitle)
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
		s.log().Error("transfer", "115 转存失败", err, map[string]any{"title": tf.Title, "shareCode": shareCode})
		s.notifyEvent("transfer.failed", map[string]string{"title": tf.Title, "error": pan115.FriendlyShareErr(err).Error()})
		return nil, fmt.Errorf("115 转存失败：%w", pan115.FriendlyShareErr(err))
	}

	items, err := s.importTargetFolder(ctx, client, r, tf, in)
	if err != nil {
		rec.Status, rec.Message = "failed", err.Error()
		_ = s.st.RecordTransfer(rec)
		s.log().Error("transfer", "转存后入库失败", err, map[string]any{"title": tf.Title, "panPath": tf.PanPath})
		s.notifyEvent("transfer.failed", map[string]string{"title": tf.Title, "error": err.Error()})
		return nil, err
	}
	rec.Status, rec.ItemCount = "completed", len(items)
	_ = s.st.RecordTransfer(rec)
	s.notifyEvent("transfer.completed", map[string]string{
		"title": tf.Title, "count": strconv.Itoa(len(items)), "category": tf.Category, "path": tf.PanPath,
	})
	s.log().Info("transfer", "115 分享转存完成", map[string]any{
		"title": tf.Title, "category": tf.Category, "panPath": tf.PanPath,
		"items": len(items), "resourceId": in.ResourceID,
	})
	return map[string]any{
		"ok": true, "folder": tf.RelDir, "panPath": tf.PanPath, "category": tf.Category,
		"mount": mountDirName(cfg.Mount), "shareTitle": snap.ShareTitle,
		"targetCid": tf.TargetCID, "items": items, "count": len(items),
	}, nil
}

// importTargetFolder waits for videos to appear in targetCID, builds library
// entries, writes .strm files and upserts them into the local library.
func (s *Server) importTargetFolder(ctx context.Context, client *pan115.Client, r *http.Request, tf *targetFolderResult, in transferReq) ([]store.LibItem, error) {
	targetCID, title := tf.TargetCID, tf.Title
	cfg := s.cfg()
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
		return nil, errors.New("已在目标目录检查但未发现视频文件（可能尚未下载完成，或内容没有视频）")
	}
	if strings.TrimSpace(in.ShareLink) == "" {
		// keep resource source info on items when resolved via offline push
		s.resMu.Lock()
		if m := s.resMeta[in.ResourceID]; m != nil && m.ShareLink != "" {
			in.ShareLink = m.ShareLink
		}
		s.resMu.Unlock()
	}

	mediaType := in.MediaType
	if mediaType != "tv" {
		mediaType = "movie"
	}
	// L2 / L3 of the content sieve: reject ad / tiny videos from the listing
	// and remove anything already received into the 115 folder.
	kept, sieveDropped := sieveEntries(videos, mediaType, cfg.Sieve)
	if len(sieveDropped) > 0 {
		s.deleteSieveDropped(ctx, client, targetCID, sieveDropped)
		s.log().Info("sieve", "内容筛选已剔除广告/小体积视频", map[string]any{
			"title": title, "kept": len(kept), "dropped": len(sieveDropped),
			"example": sieveDropped[0].Name, "reason": sieveDropped[0].Reason,
		})
	}
	if len(kept) == 0 {
		return nil, &sieveBlockedError{Total: len(sieveDropped), Reason: summarizeSieveDrops(sieveDropped)}
	}
	videos = kept
	now := time.Now()
	items := make([]store.LibItem, 0, len(videos))
	for _, v := range videos {
		it := store.LibItem{
			ID: v.FID, PickCode: v.PickCode, FileName: v.Name, Size: v.Size,
			Title: title, MediaType: mediaType, TMDBID: in.TMDBID,
			Season: in.Season, Episode: in.Episode,
			SeriesTotal: in.SeriesTotal, SeriesCovered: in.SeriesCovered,
			Poster: in.Poster, Backdrop: in.Backdrop,
			ShareLink: in.ShareLink, ResourceID: in.ResourceID, SourceName: in.ResourceDesc,
			CID: firstNonEmpty(v.CID, targetCID), AddedAt: now, PanDir: tf.PanPath,
			OriginalTitle: in.Original, Overview: in.Overview, ReleaseDate: in.ReleaseDate,
			Year: in.Year, Runtime: in.Runtime, Genres: uniqueStrings(in.Genres),
			Countries: uniqueStrings(in.Countries), Vote: in.Vote, VoteCount: in.VoteCount,
			Popularity: in.Popularity, MetaAt: now,
			GenreIDs: in.GenreIDs, OriginCountry: in.OriginCountry, OriginalLanguage: in.OriginalLanguage,
		}
		if it.Year == 0 && len(it.ReleaseDate) >= 4 {
			it.Year, _ = strconv.Atoi(it.ReleaseDate[:4])
		}
		it.Category = itemCategory(it)
		if len(in.GenreIDs) == 0 && len(in.Genres) == 0 && in.OriginalLanguage == "" && tf.Category != "" {
			// Resumed offline transfers may not carry full TMDB genre fields;
			// keep the classified category already chosen for their folder.
			it.Category = tf.Category
		}
		// force poster to the stable proxied form
		if strings.HasPrefix(it.Poster, "http") {
			it.Poster = s.proxyImg(it.Poster)
		}
		if strings.HasPrefix(it.Backdrop, "http") {
			it.Backdrop = s.proxyImg(it.Backdrop)
		}
		if it.Poster == "" || it.Backdrop == "" {
			// Let the next metadata pass fetch artwork right away instead of
			// waiting out the cooldown.
			it.MetaAt = time.Time{}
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
		return nil, fmt.Errorf("保存影视库失败：%w", err)
	}
	s.ensureLibraryMeta()
	return items, nil
}

// ---------- Lazy link resolution (Cue 网关 Resolve) ----------
// One user action = at most ONE Access API request; cached for 30 minutes so
// copy -> transfer -> retry never burns extra quota or triggers rate limits.

type resCacheMeta struct {
	Ticket         string
	IsMagnet       bool
	ShareLink      string
	ExtractionCode string
	Desc           string
	AccessMode     string
	Link           string
	ResolvedAt     time.Time
	CachedAt       time.Time
}

const (
	resLinkTTL        = 30 * time.Minute
	resAccessCooldown = 150 * time.Millisecond
)

type resFlight struct {
	done chan struct{}
	link string
	code string
	err  error
}

func snapshotFindResult(res *cuegateway.FindResult) *cuegateway.FindResult {
	if res == nil {
		return nil
	}
	out := *res
	out.Candidates = make([]cuegateway.Candidate, len(res.Candidates))
	copy(out.Candidates, res.Candidates)
	for i := range out.Candidates {
		rs := make([]cuegateway.Resource, len(res.Candidates[i].Resources))
		copy(rs, res.Candidates[i].Resources)
		out.Candidates[i].Resources = rs
	}
	return &out
}

func (s *Server) resolveResourceLink(ctx context.Context, resourceID int) (link, extractionCode string, usedAccess int, err error) {
	if resourceID <= 0 {
		return "", "", 0, errors.New("缺少资源 ID")
	}
	s.resMu.Lock()
	// expire stale metadata entries (>2h) to bound memory
	now := time.Now()
	for id, m := range s.resMeta {
		if now.Sub(m.CachedAt) > 2*time.Hour {
			delete(s.resMeta, id)
		}
	}
	m := s.resMeta[resourceID]
	if m != nil {
		if m.Link != "" && now.Sub(m.ResolvedAt) < resLinkTTL {
			l, c := m.Link, m.ExtractionCode
			s.resMu.Unlock()
			return l, c, 0, nil
		}
		lm := strings.ToLower(strings.TrimSpace(m.ShareLink))
		if m.ShareLink != "" && (!m.IsMagnet || strings.HasPrefix(lm, "magnet:")) {
			// List API already exposed the link (or magnet URI directly): no Access needed.
			m.Link = m.ShareLink
			m.ResolvedAt = now
			l, c := m.Link, m.ExtractionCode
			s.resMu.Unlock()
			return l, c, 0, nil
		}
	}
	// Single-flight per resource: concurrent copy/transfer clicks on the same
	// entry share ONE Access request instead of hammering Cue 网关.
	if s.accessFlight == nil {
		s.accessFlight = map[int]*resFlight{}
	}
	if f := s.accessFlight[resourceID]; f != nil {
		s.resMu.Unlock()
		select {
		case <-ctx.Done():
			return "", "", 0, ctx.Err()
		case <-f.done:
			return f.link, f.code, 0, f.err
		}
	}
	f := &resFlight{done: make(chan struct{})}
	s.accessFlight[resourceID] = f
	// Enforce gentle spacing between Access calls so rapid clicks never burst.
	last := s.lastAccess
	wait := time.Duration(0)
	if !last.IsZero() {
		wait = resAccessCooldown - now.Sub(last)
	}
	s.resMu.Unlock()

	if wait > 0 {
		t := time.NewTimer(wait)
		select {
		case <-ctx.Done():
			t.Stop()
			s.resMu.Lock()
			delete(s.accessFlight, resourceID)
			f.link, f.code, f.err = "", "", ctx.Err()
			close(f.done)
			s.resMu.Unlock()
			return "", "", 0, ctx.Err()
		case <-t.C:
		}
	}
	ticket := ""
	s.resMu.Lock()
	s.lastAccess = time.Now()
	if m := s.resMeta[resourceID]; m != nil {
		ticket = m.Ticket
	}
	s.resMu.Unlock()
	if ticket == "" {
		err := errors.New("该资源缺少网关引用，请重新点击「查找 115 资源」")
		s.resMu.Lock()
		delete(s.accessFlight, resourceID)
		f.err = err
		close(f.done)
		s.resMu.Unlock()
		return "", "", 0, err
	}

	actx, acancel := context.WithTimeout(ctx, 20*time.Second)
	target, aerr := s.gw().Resolve(actx, ticket)
	acancel()
	if aerr != nil {
		s.resMu.Lock()
		delete(s.accessFlight, resourceID)
		f.err = aerr
		close(f.done)
		s.resMu.Unlock()
		return "", "", 1, aerr
	}
	s.resMu.Lock()
	ec := ""
	if m := s.resMeta[resourceID]; m != nil {
		m.Link = target
		m.ResolvedAt = time.Now()
		ec = m.ExtractionCode
	}
	s.resMu.Unlock()
	s.updateCachedFindLink(resourceID, target)
	s.resMu.Lock()
	f.link, f.code = target, ec
	delete(s.accessFlight, resourceID)
	close(f.done)
	s.resMu.Unlock()
	s.log().Info("cue", "Cue 网关解析磁力链接", map[string]any{
		"resourceId": resourceID, "kind": linkKind(target), "shareLink": target,
	})
	return target, ec, 1, nil
}

func (s *Server) updateCachedFindLink(resourceID int, link string) {
	s.findMu.Lock()
	defer s.findMu.Unlock()
	for _, e := range s.finds {
		if e == nil || e.res == nil {
			continue
		}
		for ci := range e.res.Candidates {
			rs := e.res.Candidates[ci].Resources
			for ri := range rs {
				if rs[ri].ID == resourceID {
					rs[ri].ShareLink = link
				}
			}
		}
	}
}

func (s *Server) handleResourceLink(w http.ResponseWriter, r *http.Request) {
	var in struct {
		ResourceID int    `json:"resourceId"`
		ShareLink  string `json:"shareLink"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 30*time.Second)
	defer cancel()
	if strings.TrimSpace(in.ShareLink) != "" && in.ResourceID == 0 {
		writeJSON(w, 200, map[string]any{"ok": true, "link": strings.TrimSpace(in.ShareLink), "extractionCode": "", "access": 0})
		return
	}
	link, code, used, err := s.resolveResourceLink(ctx, in.ResourceID)
	if err != nil {
		writeErr(w, 502, err.Error())
		return
	}
	writeJSON(w, 200, map[string]any{
		"ok": true, "link": link, "extractionCode": code, "access": used,
		"requests": map[string]int{"access": used, "total": used},
	})
}

// ---------- Library ----------

// libCard is one card in the library UI: a movie (with all of its versions
// folded into a single entry), or a whole TV show with all episodes folded.
type libCard struct {
	store.LibItem
	EpisodeCount int          `json:"episodeCount,omitempty"`
	EpisodeIDs   []string     `json:"episodeIds,omitempty"`
	WatchedCount int          `json:"watchedCount,omitempty"`
	SeriesPct    int          `json:"seriesPct,omitempty"`
	VersionCount int          `json:"versionCount,omitempty"`
	VersionIDs   []string     `json:"versionIds,omitempty"`
	Versions     []libVersion `json:"versions,omitempty"`
	Favorite     bool         `json:"favorite,omitempty"`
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
		key := movieGroupKey(it)
		if _, ok := groups[key]; !ok {
			order = append(order, key)
		}
		groups[key] = append(groups[key], it)
	}
	cards := make([]libCard, 0, len(order))
	for _, key := range order {
		eps := groups[key]
		if len(eps) == 1 {
			c := libCard{LibItem: eps[0], VersionCount: 1}
			c.fileNames = []string{eps[0].FileName}
			if eps[0].MediaType != "tv" {
				c.Versions = []libVersion{versionOf(eps[0])}
			}
			cards = append(cards, c)
			continue
		}
		if !strings.HasPrefix(key, "tv:") {
			// Multiple versions of the same movie: one card, selectable versions.
			versions := make([]libVersion, 0, len(eps))
			for _, it := range eps {
				versions = append(versions, versionOf(it))
			}
			sort.SliceStable(versions, func(i, j int) bool { return versionScoreCmp(versions[i], versions[j]) })
			repIdx := -1
			for i, v := range versions {
				if !v.LastPlayed.IsZero() && itemPct(store.LibItem{Duration: v.Duration, PlayPos: v.PlayPos}) < 0.95 {
					repIdx = i
					break
				}
			}
			if repIdx < 0 {
				repIdx = 0
			}
			rep := versions[repIdx]
			card := libCard{
				LibItem: eps[0], VersionCount: len(versions), Versions: versions,
				VersionIDs: make([]string, 0, len(versions)),
			}
			for _, v := range versions {
				card.VersionIDs = append(card.VersionIDs, v.ID)
				it := findLibByID(eps, v.ID)
				if it == nil {
					continue
				}
				if card.Poster == "" && it.Poster != "" {
					card.Poster = it.Poster
				}
				if card.Backdrop == "" && it.Backdrop != "" {
					card.Backdrop = it.Backdrop
				}
				if card.Year == 0 && it.Year > 0 {
					card.Year = it.Year
				}
				if card.TMDBID == 0 && it.TMDBID > 0 {
					card.TMDBID = it.TMDBID
				}
				if card.Vote == 0 && it.Vote > 0 {
					card.Vote = it.Vote
				}
				if len(card.Genres) == 0 && len(it.Genres) > 0 {
					card.Genres = it.Genres
				}
				if len(card.Countries) == 0 && len(it.Countries) > 0 {
					card.Countries = it.Countries
				}
				if it.AddedAt.After(card.AddedAt) {
					card.AddedAt = it.AddedAt
				}
			}
			// Represent the card with the chosen version's playback state and file.
			card.ID = rep.ID
			card.FileName = rep.FileName
			card.Size = rep.Size
			card.PlayPos = rep.PlayPos
			card.Duration = rep.Duration
			card.LastPlayed = rep.LastPlayed
			card.STRMPath = rep.STRMPath
			card.fileNames = []string{rep.FileName}
			cards = append(cards, card)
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
		card := libCard{EpisodeCount: len(eps), VersionCount: 1}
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
	cards := s.libraryCardsFor(s.userKey(r))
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
		"totalPages": totalPages, "counts": counts, "strmDir": s.cfg().Play.STRMDir,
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
	s.deleteLibrary(w, r, in.IDs, in.DeletePan)
}

// deleteLibrary removes library records + STRM files and, when deletePan is
// true, moves the matching 115 files to the recycle bin first.
func (s *Server) deleteLibrary(w http.ResponseWriter, r *http.Request, rawIDs []string, deletePan bool) {
	ids := map[string]bool{}
	for _, id := range rawIDs {
		if id = strings.TrimSpace(id); id != "" {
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
	panFolders := 0
	panFiles := 0
	if deletePan {
		if strings.TrimSpace(snap.Config.Pan115.Cookie) == "" {
			writeErr(w, 400, "尚未登录 115 网盘，无法同步删除网盘文件（可关闭联动删除仅移除本地记录）")
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 180*time.Second)
		defer cancel()
		client := pan115.New(snap.Config.Pan115.Cookie)
		plan := s.planPanDeletion(ctx, snap.Config, snap.Library, targets, client)
		// Delete whole per-title folders first (grouped by parent CID), then
		// any individually selected files that keep their folder.
		folderParents := make([]string, 0, len(plan.FoldersByParent))
		for parent := range plan.FoldersByParent {
			folderParents = append(folderParents, parent)
		}
		sort.Strings(folderParents)
		for _, parent := range folderParents {
			ids := plan.FoldersByParent[parent]
			if err := client.DeleteFiles(ctx, parent, ids); err != nil {
				s.log().Error("library", "联动删除 115 网盘文件夹失败", err, map[string]any{
					"cid": parent, "count": len(ids), "requestId": requestIDFrom(r),
				})
				writeErr(w, 502, "删除 115 网盘文件夹失败："+err.Error()+"（本地记录未删除，可重试或仅移除本地）")
				return
			}
			panFolders += len(ids)
		}
		fileParents := make([]string, 0, len(plan.FilesByParent))
		for parent := range plan.FilesByParent {
			fileParents = append(fileParents, parent)
		}
		sort.Strings(fileParents)
		for _, parent := range fileParents {
			ids := plan.FilesByParent[parent]
			if err := client.DeleteFiles(ctx, parent, ids); err != nil {
				s.log().Error("library", "联动删除 115 网盘文件失败", err, map[string]any{
					"cid": parent, "count": len(ids), "requestId": requestIDFrom(r),
				})
				writeErr(w, 502, "删除 115 网盘文件失败："+err.Error()+"（本地记录未删除，可重试或仅移除本地）")
				return
			}
			panFiles += len(ids)
		}
	}
	for _, it := range targets {
		if it.STRMPath != "" {
			_ = os.Remove(it.STRMPath)
			pruneEmptySTRMDirs(snap.Config.Play.STRMDir, filepath.Dir(it.STRMPath))
		}
		_ = s.st.RemoveItem(it.ID)
		s.purgeItemCaches(it.ID)
	}
	if deletePan {
		s.log().Info("library", "影视库条目已删除（含联动删除 115 网盘文件夹/文件）", map[string]any{
			"count": len(targets), "panFolders": panFolders, "panFiles": panFiles, "requestId": requestIDFrom(r),
		})
	} else {
		s.log().Info("library", "影视库条目已删除", map[string]any{"count": len(targets), "requestId": requestIDFrom(r)})
	}
	writeJSON(w, 200, map[string]any{
		"ok": true, "deleted": len(targets), "panDeleted": deletePan,
		"panFolders": panFolders, "fileIds": fileIDs,
	})
}

func (s *Server) handleLibraryDelete(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	deletePan := r.URL.Query().Get("pan") == "1" || r.URL.Query().Get("deletePan") == "true"
	s.deleteLibrary(w, r, []string{id}, deletePan)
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
	userID := s.userKey(r)
	now := time.Now()
	pos := in.Pos
	if pos < 0 {
		pos = 0
	}
	// Per-account progress: one user's resume point never moves another's.
	prev := 0.0
	if st0, ok0 := s.st.GetUserMediaState(userID, id); ok0 {
		prev = st0.PlayPos
	}
	err := s.st.SetUserProgress(userID, id, pos, in.Duration, now)
	if err != nil {
		writeErr(w, 500, err.Error())
		return
	}
	s.bumpUserProgress(userID)
	s.recordWatch(userID, id, pos, prev, in.Duration)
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
