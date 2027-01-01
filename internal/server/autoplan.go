package server

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"sort"
	"strconv"
	"strings"
	"time"

	"meta/internal/cuegateway"
	"meta/internal/pan115"
	"meta/internal/store"
)

// AutoPlanHistoryItem is one decision made during an auto-plan scan.
type AutoPlanHistoryItem struct {
	Title      string    `json:"title"`
	RuleName   string    `json:"ruleName"`
	Action     string    `json:"action"` // transferred | skipped | failed | dryRun
	Reason     string    `json:"reason,omitempty"`
	ResourceID int       `json:"resourceId,omitempty"`
	Kind       string    `json:"kind,omitempty"`
	Priority   string    `json:"priority,omitempty"`
	At         time.Time `json:"at"`
}

// AutoPlanStatus is a runtime snapshot shown in the settings UI.
type AutoPlanStatus struct {
	Running       bool                  `json:"running"`
	Stage         string                `json:"stage,omitempty"` // scanning | transferring
	Current       string                `json:"current,omitempty"`
	ScanRules     int                   `json:"scanRules,omitempty"`
	ScanRuleTotal int                   `json:"scanRuleTotal,omitempty"`
	QueueLen      int                   `json:"queueLen,omitempty"`
	Total         int                   `json:"total,omitempty"`
	Processed     int                   `json:"processed,omitempty"`
	LastRunAt     time.Time             `json:"lastRunAt,omitempty"`
	NextRunAt     time.Time             `json:"nextRunAt,omitempty"`
	LastResult    string                `json:"lastResult,omitempty"`
	Scanned       int                   `json:"scanned"`
	Transferred   int                   `json:"transferred"`
	Skipped       int                   `json:"skipped"`
	Failed        int                   `json:"failed"`
	CachedSkip    int                   `json:"cachedSkip,omitempty"`
	History       []AutoPlanHistoryItem `json:"history,omitempty"`
}

func (s *Server) resetAutoStatusLocked() {
	s.autoStatus.Stage = ""
	s.autoStatus.Current = ""
	s.autoStatus.ScanRules = 0
	s.autoStatus.ScanRuleTotal = 0
	s.autoStatus.QueueLen = 0
	s.autoStatus.Total = 0
	s.autoStatus.Processed = 0
	s.autoStatus.Scanned = 0
	s.autoStatus.Transferred = 0
	s.autoStatus.Skipped = 0
	s.autoStatus.Failed = 0
	s.autoStatus.CachedSkip = 0
	s.autoStatus.History = []AutoPlanHistoryItem{}
}

// autoProgress returns the lightweight progress fields polled by the Discover
// page progress bar.
func (s *Server) autoProgress() map[string]any {
	s.autoMu.Lock()
	defer s.autoMu.Unlock()
	st := s.autoStatus
	return map[string]any{
		"running":       st.Running,
		"stage":         st.Stage,
		"current":       st.Current,
		"scanRules":     st.ScanRules,
		"scanRuleTotal": st.ScanRuleTotal,
		"queueLen":      st.QueueLen,
		"total":         st.Total,
		"processed":     st.Processed,
		"scanned":       st.Scanned,
		"transferred":   st.Transferred,
		"skipped":       st.Skipped,
		"failed":        st.Failed,
		"lastResult":    st.LastResult,
	}
}

func (s *Server) autoStatusSnapshot() AutoPlanStatus {
	s.autoMu.Lock()
	defer s.autoMu.Unlock()
	cp := s.autoStatus
	cp.History = append([]AutoPlanHistoryItem(nil), s.autoStatus.History...)
	return cp
}

func (s *Server) pushAutoHistory(it AutoPlanHistoryItem) {
	s.autoMu.Lock()
	defer s.autoMu.Unlock()
	it.At = time.Now()
	s.autoStatus.History = append([]AutoPlanHistoryItem{it}, s.autoStatus.History...)
	if len(s.autoStatus.History) > 80 {
		s.autoStatus.History = s.autoStatus.History[:80]
	}
	switch it.Action {
	case "transferred":
		s.autoStatus.Transferred++
	case "skipped":
		s.autoStatus.Skipped++
	case "failed":
		s.autoStatus.Failed++
	}
}

// autoPlanLoop periodically checks whether a new scan is due.
func (s *Server) autoPlanLoop() {
	ticker := time.NewTicker(10 * time.Second)
	defer ticker.Stop()
	for range ticker.C {
		cfg := s.cfg().AutoPlan
		st := s.autoStatusSnapshot()
		if !cfg.Enabled || st.Running {
			continue
		}
		if !st.NextRunAt.IsZero() && time.Now().Before(st.NextRunAt) {
			continue
		}
		s.log().Info("autoplan", "定时自动转存扫描开始", map[string]any{"rules": len(cfg.Rules), "intervalSec": cfg.IntervalSec})
		_, _ = s.RunAutoPlan(context.Background(), false)
	}
}

// autoPace enforces the user-configurable interval (seconds) between two
// resource transfers / Access calls so Cue 网关 never sees crawler-like bursts.
func (s *Server) autoPace(ctx context.Context, intervalSec int) {
	if intervalSec < 1 {
		intervalSec = 1
	}
	s.autoMu.Lock()
	last := s.autoLastAction
	s.autoMu.Unlock()
	wait := time.Duration(intervalSec) * time.Second
	if !last.IsZero() {
		wait -= time.Since(last)
	}
	if wait > 0 {
		t := time.NewTimer(wait)
		defer t.Stop()
		select {
		case <-ctx.Done():
		case <-t.C:
		}
	}
	s.autoMu.Lock()
	s.autoLastAction = time.Now()
	s.autoMu.Unlock()
}

// autoFind115 reserves the shared find cooldown before querying Cue 网关.
// Results are reused from the shared 5-minute find cache so the same title
// (across 豆瓣 / TMDB lists or manual clicks) never touches Cue 网关 twice, and
// access tickets are stashed exactly like the manual find handler does.
func (s *Server) autoFind115(ctx context.Context, it unifiedItem) (*cuegateway.FindResult, error) {
	year := 0
	if it.Year != "" {
		year, _ = strconv.Atoi(it.Year)
	}
	tmdbID := 0
	if it.Source == "tmdb" {
		tmdbID = it.ID
	}
	key := fmt.Sprintf("%d|%d|%s", tmdbID, year, strings.ToLower(strings.TrimSpace(it.Title)))

	s.findMu.Lock()
	now := time.Now()
	for k, e := range s.finds {
		if now.Sub(e.at) >= findCacheTTL {
			delete(s.finds, k)
		}
	}
	if e := s.finds[key]; e != nil && e.res != nil {
		out := snapshotFindResult(e.res)
		s.findMu.Unlock()
		out.Cached = true
		return out, nil
	}
	if !s.lastFind.IsZero() && now.Sub(s.lastFind) < findCooldown {
		wait := findCooldown - now.Sub(s.lastFind)
		s.findMu.Unlock()
		select {
		case <-ctx.Done():
			return nil, ctx.Err()
		case <-time.After(wait):
		}
		s.findMu.Lock()
	}
	s.lastFind = time.Now()
	s.findMu.Unlock()

	res, _, err := s.findBoth(ctx, it.Title, it.Original, year, tmdbID, it.MediaType)
	if err != nil {
		return nil, err
	}
	if n := s.filterFindResultBySieve(res, it.MediaType, s.cfg().Sieve); n > 0 {
		res.SieveFiltered = n
	}
	// Stash access tickets server-side so resolveResourceLink can resolve the
	// chosen resource exactly like a manual transfer does.
	nowMeta := time.Now()
	s.resMu.Lock()
	for i := range res.Candidates {
		for j := range res.Candidates[i].Resources {
			r := res.Candidates[i].Resources[j]
			nm := &resCacheMeta{
				Ticket: r.AccessTicket, IsMagnet: r.IsMagnet() || r.IsED2K(),
				ShareLink: r.ShareLink, ExtractionCode: r.ExtractionCode,
				Desc: r.Description, AccessMode: r.AccessMode, CachedAt: nowMeta,
			}
			if old := s.resMeta[r.ID]; old != nil && old.Ticket == r.AccessTicket && old.Link != "" {
				nm.Link, nm.ResolvedAt = old.Link, old.ResolvedAt
				if nm.ShareLink == "" {
					nm.ShareLink = old.Link
				}
			}
			s.resMeta[r.ID] = nm
		}
	}
	s.resMu.Unlock()
	s.findMu.Lock()
	s.finds[key] = &findCacheEntry{res: res, at: time.Now()}
	s.findMu.Unlock()
	return snapshotFindResult(res), nil
}

type autoPlanCandidate struct {
	item      unifiedItem
	rule      store.AutoPlanRule
	ruleIndex int
}

// autoCandidateKey identifies the same title coming from different discovery
// sources (豆瓣 / TMDB) so Cue 网关 is queried only once per film.
func autoCandidateKey(it unifiedItem) string {
	nt := normLibTitle(it.Title)
	if nt == "" {
		nt = strings.ToLower(strings.TrimSpace(it.Title))
	}
	y := strings.TrimSpace(it.Year)
	if y == "" && len(it.Date) >= 4 {
		y = it.Date[:4]
	}
	return it.MediaType + "|" + nt + "|" + y
}

// autoPlanQueue builds the scan-stage candidate queue: duplicate titles across
// 豆瓣 / TMDB are merged (TMDB metadata wins), decisions remembered from earlier
// rounds (transferred / skipped / failed) are filtered before any Cue 网关 lookup,
// and when OnlyMissing is on, films already present in the library are dropped
// right at scan time.
type autoPlanQueue struct {
	items           []autoPlanCandidate
	seen            map[string]int // candidate key -> queue index; -1 means filtered out
	byTitle         map[string][]int
	skippedExisting int
	skippedCached   int
	seenCache       *autoSeenCache
}

func newAutoPlanQueue(memo map[string]store.AutoPlanSeen) *autoPlanQueue {
	return &autoPlanQueue{
		seen:      map[string]int{},
		byTitle:   map[string][]int{},
		seenCache: newAutoSeenCache(memo, time.Now()),
	}
}

func (q *autoPlanQueue) add(it unifiedItem, rule store.AutoPlanRule, ri int, idx *libraryIndex, onlyMissing bool) {
	key := autoCandidateKey(it)
	if pos, ok := q.seen[key]; ok {
		if pos < 0 {
			return
		}
		// 同一部片在豆瓣与 TMDB 列表都出现：只查一次Cue 网关，元数据用 TMDB 补全。
		if q.items[pos].item.Source != "tmdb" && it.Source == "tmdb" {
			q.items[pos].item = it
		}
		return
	}
	nt := normLibTitle(it.Title)
	base := it.MediaType + "|" + nt
	if nt != "" {
		for _, pos := range q.byTitle[base] {
			if pos < 0 || pos >= len(q.items) {
				continue
			}
			cur := q.items[pos].item
			// 豆瓣列表没有年份，用标题+类型把同一部片的 TMDB/豆瓣条目合并。
			if cur.Year != "" && it.Year != "" && cur.Year != it.Year {
				continue
			}
			oldKey := autoCandidateKey(cur)
			if cur.Source != "tmdb" && it.Source == "tmdb" {
				q.items[pos].item = it
				delete(q.seen, oldKey)
				q.seen[key] = pos
			} else {
				q.seen[key] = pos
			}
			return
		}
	}
	if q.seenCache != nil {
		if e, ok := q.seenCache.active(it); ok {
			q.seen[key] = -1
			q.posSeen(key, base, nt)
			q.skippedCached++
			_ = e
			return
		}
	}
	if onlyMissing && idx != nil && idx.matchUnified(it) {
		q.seen[key] = -1
		q.posSeen(key, base, nt)
		q.skippedExisting++
		return
	}
	pos := len(q.items)
	q.seen[key] = pos
	q.posSeen(key, base, nt)
	q.items = append(q.items, autoPlanCandidate{item: it, rule: rule, ruleIndex: ri})
}

func (q *autoPlanQueue) posSeen(key, base, nt string) {
	if nt != "" {
		if q.byTitle == nil {
			q.byTitle = map[string][]int{}
		}
		q.byTitle[base] = append(q.byTitle[base], q.seen[key])
	}
}

// autoSeenCache indexes remembered decisions for O(1) lookups during scans.
type autoSeenCache struct {
	byKey   map[string]store.AutoPlanSeen
	byTitle map[string][]store.AutoPlanSeen
	now     time.Time
}

func newAutoSeenCache(memo map[string]store.AutoPlanSeen, now time.Time) *autoSeenCache {
	c := &autoSeenCache{byKey: map[string]store.AutoPlanSeen{}, byTitle: map[string][]store.AutoPlanSeen{}, now: now}
	for k, e := range memo {
		c.byKey[k] = e
		if parts := strings.Split(k, "|"); len(parts) >= 2 && parts[1] != "" {
			base := parts[0] + "|" + parts[1]
			c.byTitle[base] = append(c.byTitle[base], e)
		}
	}
	return c
}

// active returns an active remembered decision that should suppress this title.
func (c *autoSeenCache) active(it unifiedItem) (store.AutoPlanSeen, bool) {
	if c == nil {
		return store.AutoPlanSeen{}, false
	}
	key := autoCandidateKey(it)
	if e, ok := c.byKey[key]; ok {
		if e.Active(c.now) {
			return e, true
		}
		// 同一标题下已有明确年份被跳过时，年份不同的新片不受影响。
		return store.AutoPlanSeen{}, false
	}
	nt := normLibTitle(it.Title)
	if nt == "" {
		return store.AutoPlanSeen{}, false
	}
	// 豆瓣条目 / 合并前的旧记录可能没有年份，按 类型+标题 兜底匹配。
	if strings.TrimSpace(it.Year) == "" {
		for _, e := range c.byTitle[it.MediaType+"|"+nt] {
			if e.Active(c.now) {
				return e, true
			}
		}
	} else {
		for _, e := range c.byTitle[it.MediaType+"|"+nt] {
			if strings.HasSuffix(e.Key, "|") && e.Active(c.now) {
				return e, true
			}
		}
	}
	return store.AutoPlanSeen{}, false
}

// failBackoff returns how long to wait before retrying a failed title:
// 1h -> 6h -> 24h -> 72h.
func failBackoff(attempts int) time.Duration {
	switch {
	case attempts <= 1:
		return time.Hour
	case attempts == 2:
		return 6 * time.Hour
	case attempts == 3:
		return 24 * time.Hour
	default:
		return 72 * time.Hour
	}
}

const (
	autoSkipTTL  = 7 * 24 * time.Hour
	autoExistTTL = 7 * 24 * time.Hour

	// autoNoResReason is recorded when Cue 网关 returned no usable resource at all.
	autoNoResReason = "未找到可用资源"
	// autoLegacyNoPrioReason is the old skip reason written when strict priority
	// filters dropped every resource; those entries are purged on startup so the
	// relaxed fallback can retry them immediately.
	autoLegacyNoPrioReason = "无符合优先条件的资源"

	// autoMaxTryPerTitle limits how many ranked alternative resources are tried
	// for one film before giving up (each link resolution may cost a Cue 网关 Access).
	autoMaxTryPerTitle = 5
	// autoBadTTL remembers dead share links / resources so future rounds skip them.
	autoBadTTL = 7 * 24 * time.Hour
)

// autoScanQueueFull reports whether the scan-stage candidate queue already has
// enough new titles for one round (maxPerRun) so scanning stops immediately and
// transferring starts. Per-rule Cue 网关 lookup limits are not applied: each queued
// film costs at most one Cue 网关 lookup and the queue is bounded by maxPerRun.
func autoScanQueueFull(queueLen, maxPerRun int) bool {
	if maxPerRun < 1 {
		maxPerRun = 3
	}
	return queueLen >= maxPerRun
}

// autoScanQueue fetches discovery pages (豆瓣 / TMDB only, no Cue 网关 calls yet) for
// all enabled rules into one deduplicated queue of titles missing from the
// library. It stops as soon as the queue reaches maxPerRun instead of paging
// every rule to its last page first. fetchPage is injectable for unit tests.
func (s *Server) autoScanQueue(ctx context.Context, cfg store.AutoPlan, maxPerRun int, idx *libraryIndex, seenMemo map[string]store.AutoPlanSeen, fetchPage func(context.Context, url.Values) ([]unifiedItem, int, int, int, error)) *autoPlanQueue {
	if fetchPage == nil {
		fetchPage = s.fetchDiscover
	}
	q := newAutoPlanQueue(seenMemo)
	scanDone := false
	rulesVisited := 0
	for ri, rule := range cfg.Rules {
		if scanDone || ctx.Err() != nil {
			break
		}
		rn := ruleName(rule)
		rulesVisited = ri + 1
		s.autoMu.Lock()
		s.autoStatus.ScanRules = ri
		s.autoStatus.Current = rn
		s.autoMu.Unlock()
		if !rule.Enabled {
			continue
		}
		page := 1
		for {
			if ctx.Err() != nil {
				scanDone = true
				break
			}
			dq := s.ruleQuery(rule)
			dq.Set("page", strconv.Itoa(page))
			dctx, dcancel := context.WithTimeout(ctx, 35*time.Second)
			items, curPage, totalPages, total, err := fetchPage(dctx, dq)
			dcancel()
			if err != nil {
				if ctx.Err() == nil {
					s.pushAutoHistory(AutoPlanHistoryItem{RuleName: rn, Action: "failed", Reason: err.Error()})
					s.log().Warn("autoplan", "发现页扫描失败", map[string]any{"rule": rn, "source": rule.Source, "page": page, "error": err.Error()})
				}
				break
			}
			if len(items) == 0 {
				break
			}
			for _, it := range items {
				q.add(it, rule, ri, idx, true)
				if autoScanQueueFull(len(q.items), maxPerRun) {
					s.autoMu.Lock()
					s.autoStatus.QueueLen = len(q.items)
					s.autoMu.Unlock()
					s.log().Info("autoplan", "候选队列已凑够每轮目标，停止扫描开始转存", map[string]any{
						"queueLen": len(q.items), "maxPerRun": maxPerRun, "rule": rn, "page": curPage,
					})
					scanDone = true
					break
				}
			}
			s.autoMu.Lock()
			s.autoStatus.QueueLen = len(q.items)
			s.autoMu.Unlock()
			s.log().Info("autoplan", "发现列表已获取", map[string]any{
				"rule": rn, "source": rule.Source, "mediaType": rule.MediaType,
				"page": curPage, "totalPages": totalPages, "total": total, "items": len(items),
			})
			if scanDone || (totalPages > 0 && page >= totalPages) || (totalPages <= 0 && page >= 500) {
				break
			}
			page++
		}
	}
	s.autoMu.Lock()
	s.autoStatus.ScanRules = rulesVisited
	s.autoMu.Unlock()
	return q
}

// rankAutoCandidates flattens all checked candidates' resources and orders them
// by priority score descending (tie-break by ID) so alternatives are available
// immediately when the top share link turns out to be dead.
func rankAutoCandidates(found *cuegateway.FindResult, pref store.AutoPriority, kind string) []cuegateway.Resource {
	return rankAutoCandidatesMode(found, pref, kind, false)
}

// rankAutoCandidatesWithFallback keeps the configured hard priority filters
// (link kind / minimum resolution) as the first choice; when no checked
// resource satisfies them it relaxes only those hard filters and ranks all
// other available resources by preference score, so a title is still saved
// with a lower-priority resource instead of being skipped. The second return
// value reports whether the relaxed fallback was used.
func rankAutoCandidatesWithFallback(found *cuegateway.FindResult, pref store.AutoPriority, kind string) ([]cuegateway.Resource, bool) {
	if ranked := rankAutoCandidates(found, pref, kind); len(ranked) > 0 {
		return ranked, false
	}
	ranked := rankAutoCandidatesMode(found, pref, kind, true)
	return ranked, len(ranked) > 0
}

func rankAutoCandidatesMode(found *cuegateway.FindResult, pref store.AutoPriority, kind string, relax bool) []cuegateway.Resource {
	if found == nil {
		return nil
	}
	type scoredRes struct {
		score int
		r     cuegateway.Resource
	}
	out := []scoredRes{}
	for ci := range found.Candidates {
		c := &found.Candidates[ci]
		if !c.Checked {
			continue
		}
		for _, r := range rankResourcesMode(c.Resources, pref, kind, relax) {
			sc := 0
			if r.Priority != nil {
				sc = r.Priority.Score
			}
			out = append(out, scoredRes{score: sc, r: r})
		}
	}
	sort.SliceStable(out, func(i, j int) bool {
		if out[i].score != out[j].score {
			return out[i].score > out[j].score
		}
		return out[i].r.ID < out[j].r.ID
	})
	res := make([]cuegateway.Resource, 0, len(out))
	for _, it := range out {
		res = append(res, it.r)
	}
	return res
}

func (s *Server) autoIsBadRes(id int) bool {
	if id <= 0 {
		return false
	}
	s.autoMu.Lock()
	defer s.autoMu.Unlock()
	until, ok := s.autoBadRes[id]
	if !ok {
		return false
	}
	if time.Now().After(until) {
		delete(s.autoBadRes, id)
		return false
	}
	return true
}

func (s *Server) autoIsBadShare(shareCode string) bool {
	if shareCode == "" {
		return false
	}
	s.autoMu.Lock()
	defer s.autoMu.Unlock()
	until, ok := s.autoBadShare[shareCode]
	if !ok {
		return false
	}
	if time.Now().After(until) {
		delete(s.autoBadShare, shareCode)
		return false
	}
	return true
}

func (s *Server) autoMarkBadResource(id int, link string) {
	s.autoMu.Lock()
	defer s.autoMu.Unlock()
	if s.autoBadRes == nil {
		s.autoBadRes = map[int]time.Time{}
	}
	if s.autoBadShare == nil {
		s.autoBadShare = map[string]time.Time{}
	}
	until := time.Now().Add(autoBadTTL)
	if id > 0 {
		s.autoBadRes[id] = until
	}
	if sc, _ := pan115.ParseShareLink(link, ""); sc != "" {
		s.autoBadShare[sc] = until
	}
}

type autoTryResult struct {
	action     string // transferred | failed | skipped | stopped
	reason     string
	resourceID int
	kind       string
	prio       string
}

type autoTryDeps struct {
	resolveLink func(ctx context.Context, id int) (string, string, error)
	transfer115 func(ctx context.Context, in transferReq) error
	pushOffline func(ctx context.Context, in transferReq, link string) error
	pace        func(ctx context.Context)
	markAction  func()
}

func prioLabel(r cuegateway.Resource) string {
	if r.Priority == nil {
		return ""
	}
	return strings.Join([]string{r.Priority.Resolution, r.Priority.Disc, r.Priority.Format, r.Priority.Audio}, "/")
}

func (s *Server) autoTryTitle(ctx context.Context, cfg store.AutoPlan, rn string, it unifiedItem, ranked []cuegateway.Resource) autoTryResult {
	deps := autoTryDeps{
		resolveLink: func(c context.Context, id int) (string, string, error) {
			l, code, _, err := s.resolveResourceLink(c, id)
			return l, code, err
		},
		transfer115: func(c context.Context, in transferReq) error {
			_, err := s.transferCore(c, nil, in)
			return err
		},
		pushOffline: func(c context.Context, in transferReq, link string) error {
			_, err := s.offlinePushCore(c, nil, in, link)
			return err
		},
		pace:       func(c context.Context) { s.autoPace(c, cfg.IntervalSec) },
		markAction: s.autoMarkAction,
	}
	return s.autoTryTitleWith(ctx, cfg, rn, it, ranked, deps)
}

// autoTryTitleWith walks ranked alternative resources for one film. A dead 115
// share (4100068 receiver cap, 4100010 cancelled, 4100018 expired, ...) moves on
// to the next resource instead of failing the whole film on the first share.
func (s *Server) autoTryTitleWith(ctx context.Context, cfg store.AutoPlan, rn string, it unifiedItem, ranked []cuegateway.Resource, deps autoTryDeps) autoTryResult {
	tried := 0
	skippedKnownBad := 0
	deadCount := 0
	lastErr := ""
	lastKind := "115"
	for i := range ranked {
		if ctx.Err() != nil {
			return autoTryResult{action: "stopped"}
		}
		if tried >= autoMaxTryPerTitle {
			break
		}
		r := ranked[i]
		if s.autoIsBadRes(r.ID) {
			skippedKnownBad++
			continue
		}
		deps.pace(ctx)
		if ctx.Err() != nil {
			return autoTryResult{action: "stopped"}
		}
		tried++
		lctx, lcancel := context.WithTimeout(ctx, 30*time.Second)
		link, code, lerr := deps.resolveLink(lctx, r.ID)
		lcancel()
		if lerr != nil {
			deps.markAction()
			lastErr = "取链接失败：" + lerr.Error()
			s.log().Warn("autoplan", "候选资源取链接失败，尝试下一条", map[string]any{
				"title": it.Title, "resourceId": r.ID, "attempt": tried, "error": lerr.Error(),
			})
			continue
		}
		if sc, _ := pan115.ParseShareLink(link, code); sc != "" && s.autoIsBadShare(sc) {
			deps.markAction()
			skippedKnownBad++
			continue
		}
		in := transferReq{
			ShareLink: link, ReceiveCode: code, Title: it.Title,
			Poster: it.Poster, Backdrop: it.Backdrop, MediaType: it.MediaType,
			TMDBID: it.ID, ResourceID: r.ID, ResourceDesc: r.Description,
			Original: it.Original, Overview: it.Overview,
			Year: atoiSafe(it.Year), ReleaseDate: it.Date,
			Vote: it.Vote, VoteCount: it.VoteCount, GenreIDs: it.GenreIDs,
		}
		kind := resKind(r)
		lastKind = kind
		var terr error
		if kind == "115" && linkKind(link) == "115" {
			terr = deps.transfer115(ctx, in)
		} else {
			terr = deps.pushOffline(ctx, in, link)
			if kind == "115" {
				kind = linkKind(link)
			}
		}
		deps.markAction()
		if terr != nil {
			lastErr = terr.Error()
			if kind == "115" && pan115.IsDeadShareErr(terr) {
				deadCount++
				s.autoMarkBadResource(r.ID, link)
				s.log().Warn("autoplan", "分享链接已失效，自动换备选资源", map[string]any{
					"title": it.Title, "resourceId": r.ID, "attempt": tried, "error": terr.Error(),
				})
			} else {
				s.log().Warn("autoplan", "候选资源转存失败，尝试下一条", map[string]any{
					"title": it.Title, "resourceId": r.ID, "attempt": tried, "error": terr.Error(),
				})
			}
			continue
		}
		reason := "已转存并生成 STRM"
		if tried > 1 {
			reason = fmt.Sprintf("已转存并生成 STRM（第 %d 条候选资源成功）", tried)
		}
		return autoTryResult{action: "transferred", reason: reason, resourceID: r.ID, kind: kind, prio: prioLabel(r)}
	}
	if tried == 0 && skippedKnownBad > 0 {
		return autoTryResult{action: "skipped", reason: fmt.Sprintf("候选分享资源均已失效（跳过 %d 个已知失效源）", skippedKnownBad)}
	}
	reason := lastErr
	if tried == 0 {
		reason = "没有可用候选资源"
	} else if tried > 1 {
		if deadCount > 0 {
			reason = fmt.Sprintf("已尝试 %d 条候选资源均失败（其中 %d 个分享失效），最后错误：%s", tried, deadCount, lastErr)
		} else {
			reason = fmt.Sprintf("已尝试 %d 条候选资源均失败，最后错误：%s", tried, lastErr)
		}
	}
	return autoTryResult{action: "failed", reason: reason, kind: lastKind}
}

// noteAutoSeen records a candidate outcome for the next scan round unless the
// run is a dry run: dry runs are probes and must never poison the skip memory.
func (s *Server) noteAutoSeen(dryRun bool, it unifiedItem, ruleName, status, reason string, next time.Time) {
	if dryRun {
		return
	}
	s.markAutoSeen(it, ruleName, status, reason, next)
}

// markAutoSeen persists the outcome of a candidate so later scan rounds do not
// put the same title back in front of Cue 网关 again.
func (s *Server) markAutoSeen(it unifiedItem, ruleName, status, reason string, next time.Time) {
	key := autoCandidateKey(it)
	if key == "" {
		return
	}
	var err error
	switch status {
	case "failed":
		attempts := s.seenAttempts(key, it)
		next = time.Now().Add(failBackoff(attempts))
		err = s.st.MarkAutoPlanSeen(key, it.Title, ruleName, status, reason, next)
	default:
		err = s.st.MarkAutoPlanSeen(key, it.Title, ruleName, status, reason, next)
	}
	if err != nil {
		s.log().Warn("autoplan", "记录自动计划状态失败", map[string]any{"title": it.Title, "error": err.Error()})
	}
}

func (s *Server) seenAttempts(key string, it unifiedItem) int {
	memo := s.st.AutoPlanSeenMap()
	if e, ok := memo[key]; ok {
		return e.Attempts + 1
	}
	// 豆瓣无年份条目可能和带年份记录共享标题，按标题兜底累计次数。
	nt := normLibTitle(it.Title)
	total := 0
	for k, e := range memo {
		if strings.HasPrefix(k, it.MediaType+"|"+nt+"|") {
			if e.Attempts > total {
				total = e.Attempts
			}
		}
	}
	return total + 1
}

// autoMarkAction records when the last Cue 网关 access completed. The next
// candidate must wait the full configured interval from this moment — even
// after a failure — so a failed attempt never immediately triggers the next.
func (s *Server) autoMarkAction() {
	s.autoMu.Lock()
	s.autoLastAction = time.Now()
	s.autoMu.Unlock()
}

func ruleName(r store.AutoPlanRule) string {
	if strings.TrimSpace(r.Name) != "" {
		return r.Name
	}
	mt := r.MediaType
	if mt != "tv" {
		mt = "movie"
	}
	catLabel := func() string {
		if r.Source == "douban" {
			for _, c := range doubanCategories[mt] {
				if c.Key == r.Category {
					return c.Label
				}
			}
			return r.Category
		}
		for _, c := range tmdbCategories[mt] {
			if c.Key == r.Category {
				return c.Label
			}
		}
		return r.Category
	}
	bits := []string{}
	if r.Category != "" && r.Category != "all" {
		bits = append(bits, catLabel())
	}
	if r.Year != "" {
		bits = append(bits, r.Year+" 年")
	}
	if r.Genre != "" {
		if l := dbGenreTag(mt, r.Genre); l != "" {
			bits = append(bits, l)
		} else {
			bits = append(bits, r.Genre)
		}
	}
	if r.Region != "" {
		if l := doubanRegionTags[strings.ToUpper(strings.TrimSpace(r.Region))]; l != "" {
			bits = append(bits, l)
		} else {
			bits = append(bits, r.Region)
		}
	}
	if r.Rating != "" {
		bits = append(bits, r.Rating+"分以上")
	}
	if len(bits) == 0 {
		return "默认规则"
	}
	if r.Source == "douban" {
		return "豆瓣 " + strings.Join(bits, " / ")
	}
	return strings.Join(bits, " / ")
}

func (s *Server) ruleQuery(r store.AutoPlanRule) url.Values {
	q := url.Values{}
	src := r.Source
	if src == "" {
		src = "tmdb"
	}
	mt := r.MediaType
	if mt == "" {
		mt = "movie"
	}
	cat := r.Category
	if cat == "" {
		cat = "all"
	}
	q.Set("source", src)
	q.Set("type", mt)
	q.Set("category", cat)
	q.Set("page", "1")
	// 年度/类型/地区/评分/排序对豆瓣与 TMDB 都要传入：TMDB 直接映射为
	// discover 参数；豆瓣会翻译成中文标签、评分区间与排序代码。
	for k, v := range map[string]string{"year": r.Year, "genre": r.Genre, "region": r.Region, "rating": r.Rating} {
		if strings.TrimSpace(v) != "" {
			q.Set(k, strings.TrimSpace(v))
		}
	}
	if strings.TrimSpace(r.Sort) != "" {
		q.Set("sort", strings.TrimSpace(r.Sort))
	} else if src == "tmdb" {
		q.Set("sort", "popularity.desc") // 热度降序
	}
	return q
}

// RunAutoPlan executes one discovery-to-transfer cycle. When manual=true it
// ignores the Enabled switch and the scan interval, but still honors the
// user-configured per-resource spacing.
func (s *Server) RunAutoPlan(parent context.Context, manual bool) (AutoPlanStatus, error) {
	s.autoMu.Lock()
	if s.autoStatus.Running {
		s.autoMu.Unlock()
		return s.autoStatusSnapshot(), errors.New("自动转存任务正在执行中")
	}
	s.autoStatus.Running = true
	s.resetAutoStatusLocked()
	s.autoStatus.Stage = "scanning"
	ctx, cancel := context.WithCancel(parent)
	s.autoCancel = cancel
	cfg := s.cfg().AutoPlan
	s.autoStatus.ScanRuleTotal = len(cfg.Rules)
	s.autoMu.Unlock()

	defer func() {
		s.autoMu.Lock()
		s.autoStatus.Running = false
		s.autoStatus.Stage = ""
		s.autoStatus.Current = ""
		s.autoStatus.LastRunAt = time.Now()
		scanSec := cfg.ScanIntervalSec
		if scanSec < 30 {
			scanSec = 600
		}
		s.autoStatus.NextRunAt = time.Now().Add(time.Duration(scanSec) * time.Second)
		s.autoStatus.LastResult = fmt.Sprintf("扫描 %d · 新转存 %d · 跳过 %d · 失败 %d",
			s.autoStatus.Scanned, s.autoStatus.Transferred, s.autoStatus.Skipped, s.autoStatus.Failed)
		s.autoCancel = nil
		s.autoMu.Unlock()
		s.log().Info("autoplan", "自动转存扫描结束", map[string]any{
			"result": s.autoStatusSnapshot().LastResult, "manual": manual,
		})
	}()

	if !manual && !cfg.Enabled {
		return s.autoStatusSnapshot(), errors.New("自动计划转存未启用")
	}
	if strings.TrimSpace(s.cfg().Pan115.Cookie) == "" {
		return s.autoStatusSnapshot(), errors.New("请先在「系统设置 → 115 网盘」登录账号")
	}
	if len(cfg.Rules) == 0 {
		return s.autoStatusSnapshot(), errors.New("还没有自动转存规则，请在发现页添加筛选或在设置中创建规则")
	}
	maxPerRun := cfg.MaxPerRun
	if maxPerRun < 1 {
		maxPerRun = 3
	}
	idx := buildLibraryIndex(s.st)
	seenMemo := s.st.AutoPlanSeenMap()

	// 1) 扫描阶段：按启用规则顺序翻豆瓣/TMDB 发现列表（不访问Cue 网关），合成去重
	//    且不在影视库 / 跳过缓存中的候选队列。队列一旦凑够 maxPerRun 就立即停止
	//    扫描，马上进入转存阶段，不再把所有规则几百页全部扫完才开始。
	ruleNames := make([]string, len(cfg.Rules))
	for ri, rule := range cfg.Rules {
		ruleNames[ri] = ruleName(rule)
	}
	q := s.autoScanQueue(ctx, cfg, maxPerRun, idx, seenMemo, nil)
	queue := q.items
	s.autoMu.Lock()
	s.autoStatus.Stage = "transferring"
	s.autoStatus.Current = ""
	s.autoStatus.QueueLen = len(queue)
	s.autoStatus.Total = len(queue)
	s.autoStatus.Processed = 0
	s.autoMu.Unlock()
	if q.skippedExisting > 0 {
		s.log().Info("autoplan", "扫描阶段跳过影视库已有影片", map[string]any{"count": q.skippedExisting})
	}
	if q.skippedCached > 0 {
		s.autoMu.Lock()
		s.autoStatus.CachedSkip = q.skippedCached
		s.autoMu.Unlock()
		s.log().Info("autoplan", "扫描阶段命中已跳过缓存", map[string]any{"count": q.skippedCached})
	}

	// 2) 访问阶段：严格按合并后的列表顺序访问Cue 网关。已被扫描阶段过滤掉的
	//    影视库已有影片不占任何配额；处理过程中因本轮新转存而变成已有的
	//    重复条目也会再次跳过。任何一次失败后都从失败时刻起重新等满间隔，
	//    不会失败后立刻访问下一部。
	acted := 0
	for qi, cand := range queue {
		if ctx.Err() != nil || acted >= maxPerRun {
			break
		}
		rule := cand.rule
		ri := cand.ruleIndex
		rn := ruleNames[ri]
		it := cand.item
		s.autoMu.Lock()
		s.autoStatus.Processed = qi + 1
		s.autoStatus.Current = it.Title
		s.autoMu.Unlock()
		// 已被扫描阶段过滤的已入库影片不会走到这里；这里只兜底处理本轮
		// 刚转存入库后剩余的重复条目——同样不消耗任何配额，也不访问Cue 网关，
		// 不写入执行记录（只入库影视库没有的影片）。
		if idx.matchUnified(it) {
			s.noteAutoSeen(cfg.DryRun, it, rn, "existing", "影视库已有该片", time.Now().Add(autoExistTTL))
			continue
		}

		s.autoPace(ctx, cfg.IntervalSec)
		if ctx.Err() != nil {
			break
		}
		s.autoMu.Lock()
		s.autoStatus.Scanned++
		s.autoMu.Unlock()

		fctx, fcancel := context.WithTimeout(ctx, 45*time.Second)
		found, ferr := s.autoFind115(fctx, it)
		fcancel()
		if ferr != nil {
			s.autoMarkAction()
			s.noteAutoSeen(cfg.DryRun, it, rn, "failed", "Cue 网关查找失败："+ferr.Error(), time.Time{})
			s.pushAutoHistory(AutoPlanHistoryItem{Title: it.Title, RuleName: rn, Action: "failed", Reason: "Cue 网关查找失败：" + ferr.Error()})
			s.log().Warn("autoplan", "Cue 网关查找失败", map[string]any{"title": it.Title, "rule": rn, "error": ferr.Error()})
			continue
		}

		// 在所有已检查候选的全部资源中按「优先转存设置」排序，首选最优一条；
		// 若首选分享已失效/取消/超出接收次数，再依次换后面的备选资源。
		// 优先条件（链接类型 / 最低分辨率）没有命中时放宽这些硬性条件，从
		// 其余可用资源里按偏好排序继续转存，而不是直接跳过整部影片。
		kind := firstNonEmpty(rule.Kind, cfg.Priority.Kind)
		ranked, relaxed := rankAutoCandidatesWithFallback(found, cfg.Priority, kind)
		if len(ranked) == 0 {
			s.autoMarkAction()
			s.noteAutoSeen(cfg.DryRun, it, rn, "skipped", autoNoResReason, time.Now().Add(autoSkipTTL))
			s.pushAutoHistory(AutoPlanHistoryItem{Title: it.Title, RuleName: rn, Action: "skipped", Reason: autoNoResReason})
			continue
		}
		best := ranked[0]
		prioDesc := prioLabel(best)
		relaxNote := ""
		if relaxed {
			relaxNote = "（优先条件无匹配，已放宽条件改用其他可用资源）"
			s.log().Info("autoplan", "优先条件无符合资源，放宽条件改用其他资源", map[string]any{
				"title": it.Title, "rule": rn, "resourceId": best.ID, "kind": resKind(best), "priority": prioDesc,
			})
		}
		// Dry-run must never consume a Cue 网关 Access (real-link resolution),
		// which is the most rate-limit-sensitive upstream call.
		if cfg.DryRun {
			s.autoMarkAction()
			acted++
			drReason := "试运行，未取链接也未转存" + relaxNote
			s.pushAutoHistory(AutoPlanHistoryItem{Title: it.Title, RuleName: rn, Action: "dryRun", Reason: drReason, ResourceID: best.ID, Kind: resKind(best), Priority: prioDesc})
			s.log().Info("autoplan", "试运行命中资源", map[string]any{"title": it.Title, "resourceId": best.ID, "priority": prioDesc, "relaxed": relaxed})
			continue
		}
		res := s.autoTryTitle(ctx, cfg, rn, it, ranked)
		if res.action == "stopped" || ctx.Err() != nil {
			return s.autoStatusSnapshot(), nil
		}
		switch res.action {
		case "transferred":
			acted++
			if relaxed {
				res.reason += relaxNote
			}
			s.noteAutoSeen(cfg.DryRun, it, rn, "transferred", res.reason, time.Time{})
			s.pushAutoHistory(AutoPlanHistoryItem{Title: it.Title, RuleName: rn, Action: "transferred", Reason: res.reason, ResourceID: res.resourceID, Kind: res.kind, Priority: res.prio})
			s.log().Info("autoplan", "自动转存成功", map[string]any{
				"title": it.Title, "rule": rn, "resourceId": res.resourceID,
				"kind": res.kind, "priority": res.prio, "relaxed": relaxed,
			})
			idx = buildLibraryIndex(s.st)
			s.ensureLibraryMeta()
		case "skipped":
			s.noteAutoSeen(cfg.DryRun, it, rn, "skipped", res.reason, time.Now().Add(autoSkipTTL))
			s.pushAutoHistory(AutoPlanHistoryItem{Title: it.Title, RuleName: rn, Action: "skipped", Reason: res.reason})
		default:
			s.noteAutoSeen(cfg.DryRun, it, rn, "failed", res.reason, time.Time{})
			s.pushAutoHistory(AutoPlanHistoryItem{Title: it.Title, RuleName: rn, Action: "failed", Reason: res.reason, Kind: res.kind})
			s.log().Warn("autoplan", "自动转存失败", map[string]any{"title": it.Title, "error": res.reason})
		}
	}
	return s.autoStatusSnapshot(), nil
}

// ---------- API ----------

func (s *Server) handleAutoPlanGet(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, 200, map[string]any{
		"config":    s.cfg().AutoPlan,
		"status":    s.autoStatusSnapshot(),
		"seenCount": len(s.st.AutoPlanSeenMap()),
	})
}

// handleAutoPlanProgress serves the lightweight progress snapshot polled by
// the Discover page progress bar.
func (s *Server) handleAutoPlanProgress(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, 200, s.autoProgress())
}

// handleAutoPlanClearSeen clears the persisted skip/failure memory so all
// previously skipped titles become eligible again on the next scan.
func (s *Server) handleAutoPlanClearSeen(w http.ResponseWriter, r *http.Request) {
	before := len(s.st.AutoPlanSeenMap())
	if err := s.st.ClearAutoPlanSeen(); err != nil {
		writeErr(w, 500, "清空跳过缓存失败："+err.Error())
		return
	}
	s.log().Info("audit", "已清空自动计划跳过缓存", map[string]any{"cleared": before})
	writeJSON(w, 200, map[string]any{"ok": true, "cleared": before})
}

func (s *Server) handleAutoPlanSave(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Enabled         *bool                 `json:"enabled"`
		IntervalSec     *int                  `json:"intervalSec"`
		ScanIntervalSec *int                  `json:"scanIntervalSec"`
		MaxPerRun       *int                  `json:"maxPerRun"`
		OnlyMissing     *bool                 `json:"onlyMissing"`
		DryRun          *bool                 `json:"dryRun"`
		Rules           *[]store.AutoPlanRule `json:"rules"`
		Priority        *store.AutoPriority   `json:"priority"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	cur := s.cfg().AutoPlan
	if in.Enabled != nil {
		cur.Enabled = *in.Enabled
	}
	if in.IntervalSec != nil {
		if *in.IntervalSec < 1 || *in.IntervalSec > 3600 {
			writeErr(w, 400, "转存间隔需在 1–3600 秒之间")
			return
		}
		cur.IntervalSec = *in.IntervalSec
	}
	if in.ScanIntervalSec != nil {
		if *in.ScanIntervalSec < 30 || *in.ScanIntervalSec > 86400 {
			writeErr(w, 400, "扫描间隔需在 30–86400 秒之间")
			return
		}
		cur.ScanIntervalSec = *in.ScanIntervalSec
	}
	if in.MaxPerRun != nil {
		if *in.MaxPerRun < 1 {
			writeErr(w, 400, "每轮最多转存数至少为 1")
			return
		}
		cur.MaxPerRun = *in.MaxPerRun
	}
	// 始终只入库影视库里没有的影片，不再允许关闭。
	cur.OnlyMissing = true
	if in.DryRun != nil {
		cur.DryRun = *in.DryRun
	}
	if in.Rules != nil {
		rules := *in.Rules
		if len(rules) > 100 {
			writeErr(w, 400, "规则数量最多 100 条")
			return
		}
		for i := range rules {
			if rules[i].ID == "" {
				rules[i].ID = store.RandomHex(6)
			}
			if rules[i].Name == "" {
				rules[i].Name = ruleName(rules[i])
			}
			if rules[i].Source == "" {
				rules[i].Source = "tmdb"
			}
			if rules[i].MediaType == "" {
				rules[i].MediaType = "movie"
			}
			if rules[i].Category == "" {
				rules[i].Category = "all"
			}
			if rules[i].MaxItems < 0 {
				rules[i].MaxItems = 0
			}
		}
		cur.Rules = rules
	}
	if in.Priority != nil {
		cur.Priority = *in.Priority
	}
	_ = s.st.Update(func(d *store.Data) { d.Config.AutoPlan = cur })
	s.autoMu.Lock()
	sec := cur.ScanIntervalSec
	if sec < 30 {
		sec = 600
	}
	s.autoStatus.NextRunAt = time.Now().Add(time.Duration(sec) * time.Second)
	s.autoMu.Unlock()
	s.log().Info("audit", "自动计划转存配置已保存", map[string]any{
		"enabled": cur.Enabled, "intervalSec": cur.IntervalSec, "scanIntervalSec": cur.ScanIntervalSec,
		"rules": len(cur.Rules), "priorityEnabled": cur.Priority.Enabled,
	})
	writeJSON(w, 200, map[string]any{"ok": true, "config": cur, "status": s.autoStatusSnapshot()})
}

// sameAutoRuleFilters reports whether two rules select the same discovery
// filters so adding the same filter again updates the existing rule instead of
// creating a duplicate. An empty / "any" link kind acts as a wildcard because
// the Discover shortcut never specifies a link kind.
func sameAutoRuleFilters(a, b store.AutoPlanRule) bool {
	if a.Source != b.Source || a.MediaType != b.MediaType || a.Category != b.Category ||
		a.Year != b.Year || a.Genre != b.Genre || a.Region != b.Region || a.Rating != b.Rating ||
		a.Sort != b.Sort {
		return false
	}
	ak, bk := strings.TrimSpace(a.Kind), strings.TrimSpace(b.Kind)
	if ak == "" {
		ak = "any"
	}
	if bk == "" {
		bk = "any"
	}
	return ak == bk || ak == "any" || bk == "any"
}

// handleAutoPlanAddRule adds or updates one rule submitted from the Discover page.
func (s *Server) handleAutoPlanAddRule(w http.ResponseWriter, r *http.Request) {
	var in struct {
		store.AutoPlanRule
		// AutoName marks a name generated by the Discover shortcut; it must
		// never overwrite a custom name the user gave the same rule earlier.
		AutoName bool `json:"autoName"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	rule := in.AutoPlanRule
	if rule.ID == "" {
		rule.ID = store.RandomHex(6)
	}
	submittedName := strings.TrimSpace(rule.Name)
	if rule.Name == "" {
		rule.Name = ruleName(rule)
	}
	if rule.Source == "" {
		rule.Source = "tmdb"
	}
	if rule.MediaType == "" {
		rule.MediaType = "movie"
	}
	if rule.Category == "" {
		rule.Category = "all"
	}
	if rule.MaxItems < 0 {
		rule.MaxItems = 0
	}
	if rule.Sort == "" && rule.Source == "tmdb" {
		rule.Sort = "popularity.desc"
	}
	cur := s.cfg().AutoPlan
	replaced := false
	for i := range cur.Rules {
		old := cur.Rules[i]
		if old.ID == rule.ID || sameAutoRuleFilters(old, rule) {
			// Keep the existing rule identity; an auto-generated name only fills
			// in when the existing rule has no name at all.
			if old.ID != "" {
				rule.ID = old.ID
			}
			if (in.AutoName || submittedName == "") && strings.TrimSpace(old.Name) != "" {
				rule.Name = old.Name
			}
			// 发现页快捷加入不带链接类型，不能把规则里已限定的类型重置掉。
			if in.AutoName && strings.TrimSpace(rule.Kind) == "" && strings.TrimSpace(old.Kind) != "" {
				rule.Kind = old.Kind
			}
			cur.Rules[i] = rule
			replaced = true
			break
		}
	}
	if !replaced {
		cur.Rules = append(cur.Rules, rule)
	}
	_ = s.st.Update(func(d *store.Data) { d.Config.AutoPlan = cur })
	s.log().Info("autoplan", "发现页筛选已加入自动转存", map[string]any{
		"rule": rule.Name, "category": rule.Category, "source": rule.Source, "mediaType": rule.MediaType,
	})
	writeJSON(w, 200, map[string]any{"ok": true, "rule": rule, "replaced": replaced, "config": cur})
}

func (s *Server) handleAutoPlanRun(w http.ResponseWriter, r *http.Request) {
	st := s.autoStatusSnapshot()
	if st.Running {
		writeErr(w, 409, "自动转存任务正在执行中")
		return
	}
	go func() {
		if _, err := s.RunAutoPlan(context.Background(), true); err != nil {
			s.log().Warn("autoplan", "手动自动转存未能启动", map[string]any{"error": err.Error()})
		}
	}()
	writeJSON(w, 200, map[string]any{"ok": true, "started": true, "message": "自动转存已开始，按设置的安全间隔逐个执行；可在下方实时查看进度"})
}

func (s *Server) handleAutoPlanStop(w http.ResponseWriter, r *http.Request) {
	s.autoMu.Lock()
	cancel := s.autoCancel
	s.autoMu.Unlock()
	if cancel != nil {
		cancel()
	}
	s.log().Warn("autoplan", "已手动中止自动转存任务")
	writeJSON(w, 200, map[string]any{"ok": true, "status": s.autoStatusSnapshot()})
}
