package server

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"meta/internal/jying"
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
	rs := []jying.Resource{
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
