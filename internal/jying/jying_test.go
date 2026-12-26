package jying

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
)

// fakeJying mimics the jying.top endpoints MetaStream relies on and records
// every request it receives.
type fakeJying struct {
	mu     sync.Mutex
	hits   []string
	srv    *httptest.Server
	token  string
	fail11 bool // simulate access endpoint rate-limiting
}

func newFakeJying(t *testing.T) *fakeJying {
	t.Helper()
	f := &fakeJying{}
	mux := http.NewServeMux()
	mux.HandleFunc("/api/csrf/", func(w http.ResponseWriter, r *http.Request) {
		f.record(r.URL.Path)
		http.SetCookie(w, &http.Cookie{Name: "csrftoken", Value: "csrf123"})
		_, _ = w.Write([]byte(`{"status":"success"}`))
	})
	mux.HandleFunc("/api/app/login/", func(w http.ResponseWriter, r *http.Request) {
		f.record(r.URL.Path)
		_, _ = w.Write([]byte(`{"status":"success","token":"tok-1"}`))
	})
	mux.HandleFunc("/api/app/movies/", func(w http.ResponseWriter, r *http.Request) {
		f.record(r.URL.Path + "?" + r.URL.RawQuery)
		_, _ = w.Write([]byte(`{"status":"success","data":{"page":1,"has_more":true,"results":[
			{"id":11,"title":"哥本哈根测试","tmdb_id":"246412","movie_type":"movie","release_year":2025,"netdisk_count":2,"resource_count":3},
			{"id":12,"title":"哥本哈根测试 其他版本","tmdb_id":"999","movie_type":"movie","release_year":2024,"netdisk_count":0}
		]}}`))
	})
	mux.HandleFunc("/api/app/movie/11/resources/", func(w http.ResponseWriter, r *http.Request) {
		f.record(r.URL.Path)
		_, _ = w.Write([]byte(`{"status":"success","data":{"movie_id":11,"resources":[
			{"id":101,"resource_type":"115","share_link":"","access_ticket":"t1","extraction_code":"","description":"4K 115 分享"},
			{"id":102,"resource_type":"115","share_link":"","access_ticket":"t2","description":"1080P 115 分享"},
			{"id":103,"resource_type":"115","share_link":"","access_ticket":"t3","description":"第三条 115 分享"},
			{"id":105,"resource_type":"magnet","resource_type_display":"磁力","share_link":"","access_ticket":"t4","description":"磁力 4K 中字"},
			{"id":106,"resource_type":"bt","resource_type_display":"磁力链接","share_link":"","access_ticket":"t5","description":"磁力 1080p"},
			{"id":104,"resource_type":"quark","share_link":"https://pan.quark.cn/s/abc","description":"夸克"}
		]}}`))
	})
	mux.HandleFunc("/api/app/resource/101/access/", func(w http.ResponseWriter, r *http.Request) {
		f.record(r.URL.Path)
		if f.fail11 {
			_, _ = w.Write([]byte(`{"status":"error","message":"资源链接访问较频繁，请稍后再试"}`))
			return
		}
		_, _ = w.Write([]byte(`{"status":"success","target":"https://115.com/s/sw123?password=abcd"}`))
	})
	mux.HandleFunc("/api/app/resource/105/access/", func(w http.ResponseWriter, r *http.Request) {
		f.record(r.URL.Path)
		_, _ = w.Write([]byte(`{"status":"success","target":"magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"}`))
	})
	f.srv = httptest.NewServer(mux)
	t.Cleanup(f.srv.Close)
	return f
}

func (f *fakeJying) record(p string) {
	f.mu.Lock()
	f.hits = append(f.hits, p)
	f.mu.Unlock()
}

func (f *fakeJying) count() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return len(f.hits)
}

func (f *fakeJying) snapshot() []string {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]string(nil), f.hits...)
}

func TestFind115BudgetWithCachedSession(t *testing.T) {
	f := newFakeJying(t)
	c := New(f.srv.URL, "u", "p", "tok-existing", "csrf-existing", nil)

	res, err := c.Find115(context.Background(), "哥本哈根测试", "", 2025, 246412, "movie")
	if err != nil {
		t.Fatalf("Find115: %v", err)
	}
	hits := f.snapshot()
	// Hard budget: exactly one search + one resource list; ZERO access calls.
	if len(hits) != 2 {
		t.Fatalf("expected 2 upstream requests, got %d: %v", len(hits), hits)
	}
	if !strings.HasPrefix(hits[0], "/api/app/movies/") {
		t.Fatalf("first request must be the search, got %v", hits)
	}
	if hits[1] != "/api/app/movie/11/resources/" {
		t.Fatalf("second request must be the resource list, got %v", hits)
	}
	if res.Requests.Search != 1 || res.Requests.Resources != 1 || res.Requests.Access != 0 || res.Requests.Login != 0 {
		t.Fatalf("unexpected stats: %+v", res.Requests)
	}
	if len(res.Candidates) == 0 || !res.Candidates[0].Checked {
		t.Fatalf("top candidate should be checked: %+v", res.Candidates)
	}
	top := res.Candidates[0]
	// All 3 x 115 and both magnets listed, nothing resolved eagerly.
	if top.Total115 != 3 || top.TotalMagnet != 2 || top.More115 != 0 || len(top.Resources) != 5 {
		t.Fatalf("expected 3x115 + 2 magnet listed: %+v (len=%d)", top, len(top.Resources))
	}
	for _, r := range top.Resources {
		if r.ShareLink != "" {
			t.Fatalf("lookup must not resolve real links: %+v", r)
		}
	}
	for i := 1; i < len(res.Candidates); i++ {
		if res.Candidates[i].Checked || len(res.Candidates[i].Resources) != 0 {
			t.Fatalf("non-target candidate must not be fetched: %+v", res.Candidates[i])
		}
	}

	// Explicit user action (copy / transfer / cloud download) costs exactly 1 Access.
	before := f.count()
	link, err := c.Access(context.Background(), 101, "t1")
	if err != nil || link != "https://115.com/s/sw123?password=abcd" {
		t.Fatalf("Access 101 failed: %v %s", err, link)
	}
	if f.count()-before != 1 {
		t.Fatalf("expected exactly 1 access request on click, got %d", f.count()-before)
	}
	mag, err := c.Access(context.Background(), 105, "t4")
	if err != nil || !strings.HasPrefix(mag, "magnet:") {
		t.Fatalf("Access 105 magnet failed: %v %s", err, mag)
	}
}

func TestIs115ExcludesMagnetMentioning115(t *testing.T) {
	r := Resource{ResourceType: "magnet", Description: "4K", ShareLink: "magnet:?xt=urn:btih:abc&dn=115"}
	if r.Is115() || !r.IsMagnet() {
		t.Fatalf("magnet classification wrong: %+v", r)
	}
}

func TestFind115BudgetWithLogin(t *testing.T) {
	f := newFakeJying(t)
	c := New(f.srv.URL, "u", "p", "", "", nil)

	res, err := c.Find115(context.Background(), "哥本哈根测试", "", 0, 0, "movie")
	if err != nil {
		t.Fatalf("Find115: %v", err)
	}
	// csrf + login + search + resources = 4, no access during lookup.
	if got := f.count(); got != 4 {
		t.Fatalf("expected 4 upstream requests (incl. login), got %d: %v", got, f.snapshot())
	}
	if res.Requests.Login != 2 || res.Requests.Total() != 4 {
		t.Fatalf("unexpected stats: %+v", res.Requests)
	}
}

func TestFind115UnaffectedByAccessRateLimit(t *testing.T) {
	f := newFakeJying(t)
	f.fail11 = true
	c := New(f.srv.URL, "u", "p", "tok-existing", "csrf-existing", nil)

	res, err := c.Find115(context.Background(), "哥本哈根测试", "", 0, 0, "movie")
	if err != nil {
		t.Fatalf("Find115: %v", err)
	}
	// Lookup never calls access, so even when access is rate-limited all entries list fine.
	if got := f.count(); got != 2 {
		t.Fatalf("expected 2 upstream requests, got %d: %v", got, f.snapshot())
	}
	if res.Candidates[0].Total115 != 3 || res.Candidates[0].TotalMagnet != 2 {
		t.Fatalf("expected 3x115 + 2 magnet listed, got %+v", res.Candidates[0])
	}
}

func TestFind115EmptyResult(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/api/app/movies/":
			_ = json.NewEncoder(w).Encode(map[string]any{"status": "success", "data": map[string]any{"results": []any{}}})
		default:
			http.Error(w, fmt.Sprintf("unexpected %s", r.URL.Path), 500)
		}
	}))
	defer srv.Close()
	c := New(srv.URL, "u", "p", "tok", "csrf", nil)
	res, err := c.Find115(context.Background(), "不存在的片子", "", 0, 0, "movie")
	if err != nil {
		t.Fatalf("Find115: %v", err)
	}
	if len(res.Candidates) != 0 {
		t.Fatalf("expected no candidates, got %d", len(res.Candidates))
	}
}
