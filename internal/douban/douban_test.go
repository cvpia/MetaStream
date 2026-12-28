package douban

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// resetDoubanState isolates package-level pacing/cache/base URL between tests.
func resetDoubanState(t *testing.T) {
	t.Helper()
	origBase, origMin, origTTL, origStale := doubanBaseURL, doubanMinInterval, doubanCacheTTL, doubanStaleTTL
	doubanCacheMu.Lock()
	doubanCache = map[string]doubanCacheEntry{}
	doubanCacheMu.Unlock()
	doubanReqMu.Lock()
	doubanLastReqAt = time.Time{}
	doubanReqMu.Unlock()
	t.Cleanup(func() {
		doubanBaseURL, doubanMinInterval, doubanCacheTTL, doubanStaleTTL = origBase, origMin, origTTL, origStale
		doubanCacheMu.Lock()
		doubanCache = map[string]doubanCacheEntry{}
		doubanCacheMu.Unlock()
		doubanReqMu.Lock()
		doubanLastReqAt = time.Time{}
		doubanReqMu.Unlock()
	})
}

func TestParseSearchSubjects(t *testing.T) {
	body := []byte(`{"subjects":[
		{"id":"1292052","title":"肖申克的救赎","rate":"9.7","cover":"https://img2.doubanio.com/view/photo/s_ratio_poster/public/p480747492.jpg","episodes_info":""},
		{"id":"1291546","title":"霸王别姬","rate":"","cover":""}
	]}`)
	items, err := parseSearchSubjects(body, "movie")
	if err != nil {
		t.Fatal(err)
	}
	if len(items) != 2 || items[0].ID != "1292052" || items[0].Title != "肖申克的救赎" || items[0].Vote != 9.7 || items[0].Source != "douban" {
		t.Fatalf("unexpected parse result: %+v", items)
	}
	if !strings.Contains(items[0].Poster, "p480747492.jpg") {
		t.Fatalf("poster not normalized: %q", items[0].Poster)
	}
	if items[1].Vote != 0 || items[1].MediaType != "movie" {
		t.Fatalf("empty rate should parse as 0: %+v", items[1])
	}
	if _, err := parseSearchSubjects([]byte(`not json`), "movie"); err == nil {
		t.Fatal("invalid json should return error")
	}
}

func TestParseNewSearchSubjects(t *testing.T) {
	body := []byte(`{"data":[
		{"id":"37450627","title":"痴迷","rate":"7.6","cover":"https://img9.doubanio.com/view/photo/s_ratio_poster/public/p2934049524.jpg"},
		{"id":"36742579","title":"罪人","rate":"7.7","cover":""}
	]}`)
	items, err := parseNewSearchSubjects(body, "tv")
	if err != nil {
		t.Fatal(err)
	}
	if len(items) != 2 || items[0].ID != "37450627" || items[0].Vote != 7.6 || items[0].MediaType != "tv" || items[0].Source != "douban" {
		t.Fatalf("unexpected new_search parse: %+v", items)
	}
	if _, err := parseNewSearchSubjects([]byte(`[]`), "movie"); err == nil {
		t.Fatal("array instead of object should fail parsing")
	}
}

func TestSearchAdvancedQueryParamsAndCache(t *testing.T) {
	resetDoubanState(t)
	doubanMinInterval = 0
	var hits atomic.Int32
	var gotTags, gotRange, gotSort, gotLimit string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits.Add(1)
		if r.URL.Path != "/j/new_search_subjects" {
			t.Errorf("unexpected path %s", r.URL.Path)
		}
		q := r.URL.Query()
		gotTags, gotRange, gotSort, gotLimit = q.Get("tags"), q.Get("range"), q.Get("sort"), q.Get("limit")
		_, _ = w.Write([]byte(`{"data":[{"id":"1","title":"恐怖片","rate":"8.2","cover":""}]}`))
	}))
	defer srv.Close()
	doubanBaseURL = srv.URL

	c := New()
	in := AdvancedQuery{MediaType: "movie", Tags: []string{"恐怖", "2025", "恐怖", " "}, Sort: "s", MinRating: 8, Limit: 50}
	items, err := c.SearchAdvanced(context.Background(), in)
	if err != nil {
		t.Fatal(err)
	}
	if len(items) != 1 || items[0].Vote != 8.2 {
		t.Fatalf("unexpected items: %+v", items)
	}
	if gotTags != "电影,恐怖,2025" {
		t.Fatalf("tags = %q, want deduped 电影,恐怖,2025", gotTags)
	}
	if gotRange != "8,10" || gotSort != "S" || gotLimit != "20" {
		t.Fatalf("params wrong: range=%q sort=%q limit=%q", gotRange, gotSort, gotLimit)
	}

	// Second identical call must be served from cache (no extra Douban hit).
	if _, err := c.SearchAdvanced(context.Background(), in); err != nil {
		t.Fatal(err)
	}
	if n := hits.Load(); n != 1 {
		t.Fatalf("cache miss: %d upstream hits", n)
	}

	// TV uses the 电视剧 base tag; default sort/rating are normalized.
	_, _ = c.SearchAdvanced(context.Background(), AdvancedQuery{MediaType: "tv", Tags: []string{"国产剧"}})
	if gotTags != "电视剧,国产剧" || gotSort != "U" || gotRange != "0,10" {
		t.Fatalf("tv defaults wrong: tags=%q sort=%q range=%q", gotTags, gotSort, gotRange)
	}
}

func TestSearchAdvancedEmptyResultSemantics(t *testing.T) {
	resetDoubanState(t)
	doubanMinInterval = 0
	var hits atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits.Add(1)
		_, _ = w.Write([]byte(`{"data":[]}`))
	}))
	defer srv.Close()
	doubanBaseURL = srv.URL
	c := New()

	// Base type tag only + empty body => treat as rate limit error.
	if _, err := c.SearchAdvanced(context.Background(), AdvancedQuery{MediaType: "movie"}); err == nil || !strings.Contains(err.Error(), "限流") {
		t.Fatalf("base-only empty should report rate limit, got %v", err)
	}
	// With filter tags an empty list is a legitimate "no match".
	items, err := c.SearchAdvanced(context.Background(), AdvancedQuery{MediaType: "movie", Tags: []string{"恐怖", "2025"}, MinRating: 8})
	if err != nil {
		t.Fatalf("filtered empty should not error, got %v", err)
	}
	if len(items) != 0 {
		t.Fatalf("expected empty result, got %+v", items)
	}
}

func TestSearchAdvancedPacing(t *testing.T) {
	resetDoubanState(t)
	doubanMinInterval = 120 * time.Millisecond
	var hits atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits.Add(1)
		_, _ = w.Write([]byte(`{"data":[{"id":"1","title":"片","rate":"7.0"}]}`))
	}))
	defer srv.Close()
	doubanBaseURL = srv.URL
	c := New()

	start := time.Now()
	if _, err := c.SearchAdvanced(context.Background(), AdvancedQuery{Tags: []string{"喜剧"}}); err != nil {
		t.Fatal(err)
	}
	if _, err := c.SearchAdvanced(context.Background(), AdvancedQuery{Tags: []string{"动作"}}); err != nil {
		t.Fatal(err)
	}
	if elapsed := time.Since(start); elapsed < 100*time.Millisecond {
		t.Fatalf("second request was not paced: %v", elapsed)
	}
	if hits.Load() != 2 {
		t.Fatalf("expected 2 hits, got %d", hits.Load())
	}
	// A cancelled context must abort the pacing wait instead of blocking.
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Millisecond)
	defer cancel()
	if _, err := c.SearchAdvanced(ctx, AdvancedQuery{Tags: []string{"悬疑"}}); err == nil {
		t.Fatal("expected context error while waiting for pacing slot")
	}
}

func TestSearchAdvancedStaleCacheFallback(t *testing.T) {
	resetDoubanState(t)
	doubanMinInterval = 0
	doubanCacheTTL = 0 // force cache expiry between calls (Windows clock resolution is coarse)
	doubanStaleTTL = time.Hour
	var hits atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if hits.Add(1) == 1 {
			_, _ = w.Write([]byte(`{"data":[{"id":"1","title":"缓存款","rate":"8.8"}]}`))
			return
		}
		// Simulated rate-limit empty body on the second call.
		_, _ = w.Write([]byte(`{"data":[]}`))
	}))
	defer srv.Close()
	doubanBaseURL = srv.URL
	c := New()

	in := AdvancedQuery{MediaType: "movie", Tags: []string{"科幻"}}
	first, err := c.SearchAdvanced(context.Background(), in)
	if err != nil || len(first) != 1 {
		t.Fatalf("first call failed: %v %+v", err, first)
	}
	second, err := c.SearchAdvanced(context.Background(), in)
	if err != nil {
		t.Fatalf("stale fallback should hide rate limit, got %v", err)
	}
	if len(second) != 1 || second[0].ID != "1" {
		t.Fatalf("stale cache not used, got %+v", second)
	}
	if hits.Load() != 2 {
		t.Fatalf("expected 2 upstream hits, got %d", hits.Load())
	}
}

func TestListRateLimitAndLegacy(t *testing.T) {
	resetDoubanState(t)
	doubanMinInterval = 0
	var mode atomic.Int32 // 0 = data, 1 = empty
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/j/search_subjects" {
			t.Errorf("unexpected path %s", r.URL.Path)
		}
		if mode.Load() == 1 {
			_, _ = w.Write([]byte(`{"subjects":[]}`))
			return
		}
		_, _ = w.Write([]byte(`{"subjects":[{"id":"1","title":"热门片","rate":"7.9","cover":""}]}`))
	}))
	defer srv.Close()
	doubanBaseURL = srv.URL
	c := New()

	page, err := c.List(context.Background(), "movie", "热门", "recommend", 1, 20)
	if err != nil || len(page.Items) != 1 || page.Items[0].Title != "热门片" {
		t.Fatalf("legacy list failed: %v %+v", err, page)
	}
	// Same URL is cached, so switching upstream to empty still returns the cached list.
	mode.Store(1)
	if page2, err := c.List(context.Background(), "movie", "热门", "recommend", 1, 20); err != nil || len(page2.Items) != 1 {
		t.Fatalf("cached legacy list failed: %v %+v", err, page2)
	}
	// A different tag with an empty upstream body reports rate limiting.
	if _, err := c.List(context.Background(), "movie", "喜剧", "recommend", 1, 20); err == nil || !strings.Contains(err.Error(), "限流") {
		t.Fatalf("empty legacy list should report rate limit, got %v", err)
	}
}
