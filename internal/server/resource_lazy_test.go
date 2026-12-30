package server

import (
	"archive/zip"
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"meta/internal/store"
)

func newTestServer(t *testing.T, gwURL string) *Server {
	t.Helper()
	st, err := store.Open(t.TempDir() + "/config.json")
	if err != nil {
		t.Fatalf("open store: %v", err)
	}
	t.Cleanup(func() { _ = st.Close() })
	_ = st.Update(func(d *store.Data) {
		d.Config.Cue.BaseURL = gwURL
		d.Config.Cue.Token = "tok-test"
		// Isolate tests from the built-in public PanSou instance; PanSou tests
		// point at their own httptest servers and re-enable it explicitly.
		d.Config.PanSou.Disabled = true
	})
	return New(st)
}

func TestLazyResourceResolutionGateway(t *testing.T) {
	var searchHits, resolveHits atomic.Int32
	mux := http.NewServeMux()
	mux.HandleFunc("/v1/search", func(w http.ResponseWriter, r *http.Request) {
		searchHits.Add(1)
		var in map[string]string
		_ = json.NewDecoder(r.Body).Decode(&in)
		if in["query"] != "测试影片" {
			t.Errorf("unexpected query %q", in["query"])
		}
		_, _ = w.Write([]byte(`{"items":[
			{"title":"测试影片","name":"测试影片 2025 2160p REMUX","year":2025,"resolution":2160,"size":50000000000,"ref":"ref-1"},
			{"title":"测试影片","name":"测试影片 2025 1080p","year":2025,"resolution":1080,"size":8000000000,"ref":"ref-2","magnet":"magnet:?xt=urn:btih:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"},
			{"title":"测试影片","name":"测试影片 2025 720p","year":2025,"resolution":720,"size":2000000000,"ref":"ref-3"}
		]}`))
	})
	mux.HandleFunc("/v1/resolve", func(w http.ResponseWriter, r *http.Request) {
		resolveHits.Add(1)
		var in map[string]string
		_ = json.NewDecoder(r.Body).Decode(&in)
		if in["ref"] == "ref-1" {
			timeSleep(60) // slow response: concurrent callers must join single-flight
		}
		_, _ = w.Write([]byte(`{"magnet":"magnet:?xt=urn:btih:` + strings.Repeat("a", 40) + `"}`))
	})
	gwsrv := httptest.NewServer(mux)
	defer gwsrv.Close()

	s := newTestServer(t, gwsrv.URL)

	// 1) Find calls /v1/search once and ZERO /v1/resolve.
	body := strings.NewReader(`{"title":"测试影片","year":2025,"tmdbId":246412,"mediaType":"movie"}`)
	rr := httptest.NewRecorder()
	s.handleFindResources(rr, httptest.NewRequest(http.MethodPost, "/api/resources/find", body))
	if rr.Code != 200 {
		t.Fatalf("find status=%d body=%s", rr.Code, rr.Body.String())
	}
	if searchHits.Load() != 1 || resolveHits.Load() != 0 {
		t.Fatalf("find budget wrong: search=%d resolve=%d", searchHits.Load(), resolveHits.Load())
	}
	var found struct {
		Candidates []struct {
			TotalMagnet int `json:"totalMagnet"`
			Resources   []struct {
				ID           int    `json:"id"`
				AccessTicket string `json:"access_ticket"`
				ShareLink    string `json:"share_link"`
			} `json:"resources"`
		} `json:"candidates"`
	}
	if err := json.Unmarshal(rr.Body.Bytes(), &found); err != nil {
		t.Fatalf("decode find: %v", err)
	}
	if len(found.Candidates) != 1 || found.Candidates[0].TotalMagnet != 3 || len(found.Candidates[0].Resources) != 3 {
		t.Fatalf("expected 3 magnet resources, got %+v", found.Candidates)
	}
	ids := map[string]int{}
	for _, res := range found.Candidates[0].Resources {
		ids[res.AccessTicket] = res.ID
	}

	// 2) 8 concurrent clicks on the SAME resource must only cost ONE Resolve.
	const N = 8
	var wg sync.WaitGroup
	links := make([]string, N)
	useds := make([]int, N)
	for i := 0; i < N; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			l, _, u, err := s.resolveResourceLink(context.Background(), ids["ref-1"])
			if err != nil {
				t.Errorf("resolve %d: %v", i, err)
			}
			links[i], useds[i] = l, u
		}(i)
	}
	wg.Wait()
	if resolveHits.Load() != 1 {
		t.Fatalf("concurrent resolve cost %d gateway calls, want 1", resolveHits.Load())
	}
	for i := 0; i < N; i++ {
		if !strings.HasPrefix(links[i], "magnet:?xt=urn:btih:") {
			t.Fatalf("goroutine %d got link %q", i, links[i])
		}
	}

	// 3) Subsequent copy/transfer for same resource: 0 Resolve.
	_, _, used, err := s.resolveResourceLink(context.Background(), ids["ref-1"])
	if err != nil || used != 0 || resolveHits.Load() != 1 {
		t.Fatalf("repeat resolve used=%d err=%v totalResolve=%d", used, err, resolveHits.Load())
	}
	// 4) Search already exposed a direct magnet URI: 0 Resolve.
	_, _, used, _ = s.resolveResourceLink(context.Background(), ids["ref-2"])
	if used != 0 || resolveHits.Load() != 1 {
		t.Fatalf("pre-exposed magnet used Resolve: %d", used)
	}
	// 5) Another magnet resource: 1 Resolve via /api/resources/link handler, then cached.
	for k := 0; k < 2; k++ {
		rr = httptest.NewRecorder()
		payload := fmt.Sprintf(`{"resourceId":%d}`, ids["ref-3"])
		s.handleResourceLink(rr, httptest.NewRequest(http.MethodPost, "/api/resources/link", strings.NewReader(payload)))
		if rr.Code != 200 || !strings.Contains(rr.Body.String(), "magnet:?xt=") {
			t.Fatalf("magnet link handler status=%d body=%s", rr.Code, rr.Body.String())
		}
	}
	if resolveHits.Load() != 2 {
		t.Fatalf("expected 2 total Resolve calls so far, got %d", resolveHits.Load())
	}
	// 6) Transfer without 115 login refuses BEFORE touching gateway Resolve.
	rr = httptest.NewRecorder()
	s.handleTransfer(rr, httptest.NewRequest(http.MethodPost, "/api/transfer", strings.NewReader(fmt.Sprintf(`{"resourceId":%d}`, ids["ref-1"]))))
	if rr.Code != 400 || resolveHits.Load() != 2 {
		t.Fatalf("unauthenticated transfer should cost 0 Resolve (status=%d resolve=%d)", rr.Code, resolveHits.Load())
	}
	fmt.Println("verified gateway Resolve count =", resolveHits.Load())
}

func TestPickFromZipAndMagnetHash(t *testing.T) {
	var buf bytes.Buffer
	zw := zip.NewWriter(&buf)
	for _, f := range []struct{ name, body string }{
		{"readme.txt", "ignore me"},
		{"Movie.2025.cht.srt", "1\n00:00:01,000 --> 00:00:02,000\n繁体\n"},
		{"Movie.2025.chs.srt", "1\n00:00:01,000 --> 00:00:02,000\n简体\n"},
	} {
		w, err := zw.Create(f.name)
		if err != nil {
			t.Fatal(err)
		}
		_, _ = w.Write([]byte(f.body))
	}
	if err := zw.Close(); err != nil {
		t.Fatal(err)
	}
	name, data, err := pickFromZip(buf.Bytes())
	if err != nil {
		t.Fatalf("pickFromZip: %v", err)
	}
	if !strings.Contains(name, "chs") || !strings.Contains(string(data), "简体") {
		t.Fatalf("expected chs subtitle, got %s: %s", name, data)
	}
	if got := magnetInfoHash("magnet:?xt=urn:btih:ABCDEF0123456789abcdef0123456789ABCDEF01&dn=x"); got != "abcdef0123456789abcdef0123456789abcdef01" {
		t.Fatalf("magnetInfoHash = %q", got)
	}
}

func timeSleep(ms int) { time.Sleep(time.Duration(ms) * time.Millisecond) }
