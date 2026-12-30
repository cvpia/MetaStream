package server

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"meta/internal/cuegateway"
	"meta/internal/store"
)

func TestRuleQueryIncludesAllDiscoverFilters(t *testing.T) {
	s := &Server{}
	r := store.AutoPlanRule{
		Source: "tmdb", MediaType: "movie", Category: "top_rated",
		Year: "2024", Genre: "878", Region: "US", Rating: "8", Sort: "popularity.desc",
	}
	q := s.ruleQuery(r)
	for k, want := range map[string]string{
		"source": "tmdb", "type": "movie", "category": "top_rated", "year": "2024",
		"genre": "878", "region": "US", "rating": "8", "sort": "popularity.desc", "page": "1",
	} {
		if got := q.Get(k); got != want {
			t.Fatalf("query[%s] = %q, want %q", k, got, want)
		}
	}
	def := s.ruleQuery(store.AutoPlanRule{})
	if def.Get("sort") != "popularity.desc" || def.Get("category") != "all" {
		t.Fatalf("default rule should be popularity.desc/all: %v", def)
	}
}

func TestRankResourcesWithPriorityAndKind(t *testing.T) {
	pref := store.AutoPriority{
		Enabled: true, Resolution: "2160p", MinResolution: "1080p",
		Format: "mkv", Disc: "原盘", Audio: "atmos", Prefer115: true,
	}
	rs := []cuegateway.Resource{
		{ID: 1, Description: "Movie.2024.1080p.WEB-DL.AAC.mp4", ShareLink: "https://115.com/s/low"},
		{ID: 2, Description: "Movie.2024.2160p.BluRay.REMUX.TrueHD.Atmos.mkv", ShareLink: "https://115.com/s/high"},
		{ID: 3, Description: "Movie.2024.720p.WEB.mp4", ShareLink: "ed2k://|file|Movie.720p.mp4|123|0123456789abcdef0123456789abcdef|/"},
	}
	got := rankResources(rs, pref, "")
	if len(got) != 2 {
		t.Fatalf("min resolution 1080p should drop 720p, got %d resources", len(got))
	}
	if got[0].ID != 2 {
		t.Fatalf("expected 4K REMUX Atmos first, got ID %d", got[0].ID)
	}
	if got[0].Priority == nil {
		t.Fatal("priority info should be attached")
	}
	ed2kOnly := rankResources(rs, pref, "ed2k")
	if len(ed2kOnly) != 0 {
		t.Fatalf("ed2k-only filter with min 1080p should reject 720p ed2k, got %d", len(ed2kOnly))
	}
	prefMin := pref
	prefMin.MinResolution = ""
	ed2kOnly = rankResources(rs, prefMin, "ed2k")
	if len(ed2kOnly) != 1 || ed2kOnly[0].ID != 3 {
		t.Fatalf("expected ed2k resource, got %+v", ed2kOnly)
	}
}

func TestAutoCandidateKeyDedupesAcrossSources(t *testing.T) {
	a := unifiedItem{Source: "douban", MediaType: "movie", Title: " 肖申克的救赎 ", Year: "1994"}
	b := unifiedItem{Source: "tmdb", MediaType: "movie", Title: "肖申克的救赎", Year: "1994"}
	if autoCandidateKey(a) != autoCandidateKey(b) {
		t.Fatalf("same film from douban/tmdb should share key: %q vs %q", autoCandidateKey(a), autoCandidateKey(b))
	}
	c := unifiedItem{Source: "tmdb", MediaType: "tv", Title: "肖申克的救赎", Year: "1994"}
	if autoCandidateKey(a) == autoCandidateKey(c) {
		t.Fatal("movie and tv should not share a dedupe key")
	}
	d := unifiedItem{Source: "tmdb", MediaType: "movie", Title: "肖申克的救赎", Year: "1995"}
	if autoCandidateKey(a) == autoCandidateKey(d) {
		t.Fatal("different years should not share a dedupe key")
	}
}

func TestAutoPlanQueueSkipsExistingAtScan(t *testing.T) {
	idx := &libraryIndex{
		tmdb:    map[string]string{"movie:100": "已入库片"},
		titles:  map[string]string{},
		titleYr: map[string]bool{},
	}
	rule := store.AutoPlanRule{Name: "热门"}
	q := &autoPlanQueue{seen: map[string]int{}}
	existing := unifiedItem{Source: "tmdb", ID: 100, MediaType: "movie", Title: "已入库片", Year: "2024"}
	q.add(existing, rule, 0, idx, true)
	q.add(existing, rule, 0, idx, true)
	if len(q.items) != 0 || q.skippedExisting != 1 {
		t.Fatalf("existing film must be dropped at scan time once, never queued: items=%d skipped=%d", len(q.items), q.skippedExisting)
	}
	q.add(unifiedItem{Source: "douban", ID: 9, MediaType: "movie", Title: "新片", Year: "2025"}, rule, 0, idx, true)
	q.add(unifiedItem{Source: "tmdb", ID: 200, MediaType: "movie", Title: "新片", Year: "2025"}, rule, 0, idx, true)
	if len(q.items) != 1 || q.items[0].item.Source != "tmdb" || q.skippedExisting != 1 {
		t.Fatalf("new film should queue once with TMDB metadata kept: %+v skipped=%d", q.items, q.skippedExisting)
	}
	q2 := &autoPlanQueue{seen: map[string]int{}}
	q2.add(existing, rule, 0, idx, false)
	if len(q2.items) != 1 || q2.skippedExisting != 0 {
		t.Fatalf("onlyMissing=false must keep existing film in queue: items=%d skipped=%d", len(q2.items), q2.skippedExisting)
	}
}

func TestAutoPlanAPIAndPacing(t *testing.T) {
	s := newTestServer(t, "")
	rec := httptest.NewRecorder()
	req := httptest.NewRequest(http.MethodGet, "/api/autoplan", nil)
	s.mux.ServeHTTP(rec, req)
	if rec.Code != 200 {
		t.Fatalf("GET /api/autoplan status %d: %s", rec.Code, rec.Body.String())
	}
	var got struct {
		Config store.AutoPlan `json:"config"`
		Status AutoPlanStatus `json:"status"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &got); err != nil {
		t.Fatal(err)
	}
	if got.Config.IntervalSec != 60 || got.Config.Priority.Resolution != "2160p" {
		t.Fatalf("unexpected defaults: %+v", got.Config)
	}

	body := []byte(`{"intervalSec":25,"scanIntervalSec":300,"maxPerRun":2,"onlyMissing":true,"rules":[{"Name":"热门4K","Enabled":true,"Source":"tmdb","MediaType":"movie","Category":"trending","Year":"2025","Rating":"8","Sort":"popularity.desc","MaxItems":5}]}`)
	rec = httptest.NewRecorder()
	req = httptest.NewRequest(http.MethodPost, "/api/autoplan", bytes.NewReader(body))
	s.mux.ServeHTTP(rec, req)
	if rec.Code != 200 {
		t.Fatalf("POST /api/autoplan status %d: %s", rec.Code, rec.Body.String())
	}
	cfg := s.cfg().AutoPlan
	if cfg.IntervalSec != 25 || len(cfg.Rules) != 1 || cfg.Rules[0].Category != "trending" {
		t.Fatalf("config not persisted: %+v", cfg)
	}

	rec = httptest.NewRecorder()
	req = httptest.NewRequest(http.MethodPost, "/api/autoplan/rules", bytes.NewReader([]byte(`{"Source":"tmdb","MediaType":"movie","Category":"top_rated","Year":"2024","Region":"CN","Rating":"7","Sort":"vote_average.desc"}`)))
	s.mux.ServeHTTP(rec, req)
	if rec.Code != 200 {
		t.Fatalf("POST /api/autoplan/rules status %d: %s", rec.Code, rec.Body.String())
	}
	if len(s.cfg().AutoPlan.Rules) != 2 {
		t.Fatalf("expected 2 rules, got %d", len(s.cfg().AutoPlan.Rules))
	}

	// Verify pacing respects the configured spacing (use a short interval to keep test fast).
	start := time.Now()
	s.autoPace(context.Background(), 1)
	s.autoPace(context.Background(), 1)
	if elapsed := time.Since(start); elapsed < 900*time.Millisecond {
		t.Fatalf("autoPace did not wait between actions: %v", elapsed)
	}
}

func TestAutoPlanSaveAllowsMaxPerRunAbove50(t *testing.T) {
	s := newTestServer(t, "")
	rec := httptest.NewRecorder()
	req := httptest.NewRequest(http.MethodPost, "/api/autoplan", bytes.NewReader([]byte(`{"maxPerRun":500,"onlyMissing":false}`)))
	s.mux.ServeHTTP(rec, req)
	if rec.Code != 200 {
		t.Fatalf("maxPerRun=500 status %d: %s", rec.Code, rec.Body.String())
	}
	cfg := s.cfg().AutoPlan
	if cfg.MaxPerRun != 500 {
		t.Fatalf("maxPerRun = %d, want 500", cfg.MaxPerRun)
	}
	if !cfg.OnlyMissing {
		t.Fatal("onlyMissing must stay forced on")
	}
	// 下限仍为 1
	rec = httptest.NewRecorder()
	req = httptest.NewRequest(http.MethodPost, "/api/autoplan", bytes.NewReader([]byte(`{"maxPerRun":0}`)))
	s.mux.ServeHTTP(rec, req)
	if rec.Code != 400 {
		t.Fatalf("maxPerRun=0 status %d, want 400", rec.Code)
	}
}

func TestAutoPlanSeenMemorySkipsAndExpires(t *testing.T) {
	now := time.Now()
	idx := &libraryIndex{tmdb: map[string]string{}, titles: map[string]string{}, titleYr: map[string]bool{}}
	memo := map[string]store.AutoPlanSeen{
		"movie|已转存片|2025": {Key: "movie|已转存片|2025", Status: "transferred"},
		"movie|跳过片|2025":  {Key: "movie|跳过片|2025", Status: "skipped", NextTryAt: now.Add(2 * time.Hour)},
		"movie|过期片|2025":  {Key: "movie|过期片|2025", Status: "skipped", NextTryAt: now.Add(-time.Hour)},
		"movie|豆瓣无年份片|":   {Key: "movie|豆瓣无年份片|", Status: "skipped", NextTryAt: now.Add(2 * time.Hour)},
	}
	rule := store.AutoPlanRule{Source: "tmdb"}
	q := newAutoPlanQueue(memo)
	q.add(unifiedItem{Source: "tmdb", ID: 1, MediaType: "movie", Title: "已转存片", Year: "2025"}, rule, 0, idx, true)
	q.add(unifiedItem{Source: "tmdb", ID: 2, MediaType: "movie", Title: "跳过片", Year: "2025"}, rule, 0, idx, true)
	q.add(unifiedItem{Source: "tmdb", ID: 3, MediaType: "movie", Title: "过期片", Year: "2025"}, rule, 0, idx, true)
	q.add(unifiedItem{Source: "tmdb", ID: 4, MediaType: "movie", Title: "豆瓣无年份片", Year: "2024"}, rule, 0, idx, true)
	q.add(unifiedItem{Source: "douban", ID: 5, MediaType: "movie", Title: "豆瓣无年份片"}, rule, 0, idx, true)
	if len(q.items) != 1 || q.items[0].item.Title != "过期片" {
		t.Fatalf("only the expired skip should be queued, got %+v", q.items)
	}
	if q.skippedCached != 4 {
		t.Fatalf("skippedCached = %d, want 4", q.skippedCached)
	}
	// Re-adding a filtered title within the same round is a no-op.
	q.add(unifiedItem{Source: "tmdb", ID: 2, MediaType: "movie", Title: "跳过片", Year: "2025"}, rule, 0, idx, true)
	if q.skippedCached != 4 || len(q.items) != 1 {
		t.Fatalf("duplicate filtered title changed counters: skipped=%d items=%d", q.skippedCached, len(q.items))
	}
}

func TestAutoPlanQueueMergesDoubanIntoTMDBWithSeenCache(t *testing.T) {
	idx := &libraryIndex{tmdb: map[string]string{}, titles: map[string]string{}, titleYr: map[string]bool{}}
	q := newAutoPlanQueue(map[string]store.AutoPlanSeen{})
	rule := store.AutoPlanRule{}
	q.add(unifiedItem{Source: "douban", ID: 9, MediaType: "movie", Title: "新片"}, rule, 0, idx, true)
	q.add(unifiedItem{Source: "tmdb", ID: 200, MediaType: "movie", Title: "新片", Year: "2025"}, rule, 0, idx, true)
	if len(q.items) != 1 || q.items[0].item.Source != "tmdb" || q.items[0].item.Year != "2025" {
		t.Fatalf("douban item should merge into TMDB metadata: %+v", q.items)
	}
	if _, ok := q.seen["movie|新片|2025"]; !ok {
		t.Fatalf("merged queue entry should be re-keyed to TMDB key: %v", q.seen)
	}
	if _, ok := q.seen["movie|新片|"]; ok {
		t.Fatalf("old douban key should be removed after merge: %v", q.seen)
	}
}

func TestAutoSeenCacheYearAwareMatching(t *testing.T) {
	now := time.Now()
	memo := map[string]store.AutoPlanSeen{
		"movie|同名|2024": {Key: "movie|同名|2024", Status: "skipped", NextTryAt: now.Add(time.Hour)},
		"movie|老片|":     {Key: "movie|老片|", Status: "transferred"},
	}
	c := newAutoSeenCache(memo, now)
	if _, ok := c.active(unifiedItem{MediaType: "movie", Title: "同名", Year: "2024"}); !ok {
		t.Fatal("exact year match should be suppressed")
	}
	if _, ok := c.active(unifiedItem{MediaType: "movie", Title: "同名", Year: "2025"}); ok {
		t.Fatal("different year must not be suppressed by an explicit-year record")
	}
	if _, ok := c.active(unifiedItem{MediaType: "movie", Title: "老片", Year: "2025"}); !ok {
		t.Fatal("year-less record should suppress same title from TMDB")
	}
	if _, ok := c.active(unifiedItem{MediaType: "movie", Title: "老片"}); !ok {
		t.Fatal("year-less record should suppress year-less douban item")
	}
	if _, ok := c.active(unifiedItem{MediaType: "tv", Title: "老片"}); ok {
		t.Fatal("movie record must not suppress tv")
	}
	var nilCache *autoSeenCache
	if _, ok := nilCache.active(unifiedItem{MediaType: "movie", Title: "x"}); ok {
		t.Fatal("nil cache must be inactive")
	}
}

func TestFailBackoff(t *testing.T) {
	want := map[int]time.Duration{0: time.Hour, 1: time.Hour, 2: 6 * time.Hour, 3: 24 * time.Hour, 4: 72 * time.Hour, 99: 72 * time.Hour}
	for attempts, d := range want {
		if got := failBackoff(attempts); got != d {
			t.Fatalf("failBackoff(%d) = %v, want %v", attempts, got, d)
		}
	}
}

func TestMarkAutoSeenBackoffAndClearAPI(t *testing.T) {
	s := newTestServer(t, "")
	it := unifiedItem{Source: "tmdb", ID: 42, MediaType: "movie", Title: "反复失败", Year: "2025"}
	key := autoCandidateKey(it)
	for i := 1; i <= 4; i++ {
		s.markAutoSeen(it, "热门", "failed", "Cue 网关查找失败", time.Time{})
		e := s.st.AutoPlanSeenMap()[key]
		if e.Attempts != i {
			t.Fatalf("attempts = %d, want %d", e.Attempts, i)
		}
		want := failBackoff(i)
		within := time.Until(e.NextTryAt)
		if within < want-2*time.Second || within > want+2*time.Second {
			t.Fatalf("attempt %d backoff = %v, want ~%v", i, within, want)
		}
		if !e.Active(time.Now()) {
			t.Fatalf("failed entry should be active right after marking (attempt %d)", i)
		}
	}

	okIt := unifiedItem{Source: "tmdb", ID: 43, MediaType: "movie", Title: "转存成功", Year: "2025"}
	s.markAutoSeen(okIt, "热门", "transferred", "已转存并生成 STRM", time.Time{})
	if e := s.st.AutoPlanSeenMap()[autoCandidateKey(okIt)]; !e.Active(time.Now().Add(10 * 365 * 24 * time.Hour)) {
		t.Fatal("transferred entry must be suppressed indefinitely")
	}

	rec := httptest.NewRecorder()
	s.mux.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/api/autoplan", nil))
	if rec.Code != 200 {
		t.Fatalf("GET /api/autoplan status %d", rec.Code)
	}
	var got struct {
		SeenCount int `json:"seenCount"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &got); err != nil {
		t.Fatal(err)
	}
	if got.SeenCount != 2 {
		t.Fatalf("seenCount = %d, want 2", got.SeenCount)
	}

	rec = httptest.NewRecorder()
	s.mux.ServeHTTP(rec, httptest.NewRequest(http.MethodPost, "/api/autoplan/seen/clear", nil))
	if rec.Code != 200 {
		t.Fatalf("POST /api/autoplan/seen/clear status %d: %s", rec.Code, rec.Body.String())
	}
	var cleared struct {
		OK      bool `json:"ok"`
		Cleared int  `json:"cleared"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &cleared); err != nil {
		t.Fatal(err)
	}
	if !cleared.OK || cleared.Cleared != 2 {
		t.Fatalf("clear response = %+v", cleared)
	}
	if n := len(s.st.AutoPlanSeenMap()); n != 0 {
		t.Fatalf("memo not cleared: %d left", n)
	}
	rec = httptest.NewRecorder()
	s.mux.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/api/autoplan", nil))
	_ = json.Unmarshal(rec.Body.Bytes(), &got)
	if got.SeenCount != 0 {
		t.Fatalf("seenCount after clear = %d, want 0", got.SeenCount)
	}
}

func TestDryRunNeverWritesSeenMemory(t *testing.T) {
	s := newTestServer(t, "")
	it := unifiedItem{Source: "tmdb", ID: 77, MediaType: "movie", Title: "试运行片", Year: "2025"}
	s.noteAutoSeen(true, it, "热门", "skipped", "无符合优先条件的资源", time.Now().Add(autoSkipTTL))
	s.noteAutoSeen(true, it, "热门", "transferred", "已转存并生成 STRM", time.Time{})
	s.noteAutoSeen(true, it, "热门", "failed", "Cue 网关查找失败", time.Time{})
	if n := len(s.st.AutoPlanSeenMap()); n != 0 {
		t.Fatalf("dry run must not write skip memory, got %d entries", n)
	}
	s.noteAutoSeen(false, it, "热门", "skipped", "无符合优先条件的资源", time.Now().Add(autoSkipTTL))
	if n := len(s.st.AutoPlanSeenMap()); n != 1 {
		t.Fatalf("real run should write skip memory, got %d entries", n)
	}
}
