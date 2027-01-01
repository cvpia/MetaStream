package cuegateway

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
)

const testMagnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=test"

func TestFindAndResolve(t *testing.T) {
	var searchCalls, resolveCalls int
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			t.Errorf("expected POST, got %s", r.Method)
		}
		switch r.URL.Path {
		case "/v1/search":
			searchCalls++
			var in map[string]string
			_ = json.NewDecoder(r.Body).Decode(&in)
			if in["query"] != "沙丘" {
				t.Fatalf("unexpected query: %q", in["query"])
			}
			_, _ = w.Write([]byte(`{"items":[{"title":"沙丘","name":"沙丘 2021 2160p REMUX","year":2021,"resolution":2160,"size":52428800000,"ref":"opaque-ref-1"},{"title":"沙丘","name":"沙丘 2021 1080p","year":2021,"resolution":1080,"size":8000000000,"ref":"opaque-ref-2"},{"title":"沙丘","name":"沙丘 2021 2160p 原盘","year":2021,"resolution":2160,"size":0,"torrent_bytes":435019,"ref":"opaque-ref-3"}]}`))
		case "/v1/resolve":
			resolveCalls++
			var in map[string]string
			_ = json.NewDecoder(r.Body).Decode(&in)
			if in["ref"] != "opaque-ref-1" {
				t.Fatalf("unexpected ref: %q", in["ref"])
			}
			_, _ = w.Write([]byte(`{"magnet":"` + testMagnet + `"}`))
		default:
			http.NotFound(w, r)
		}
	}))
	defer srv.Close()

	c := New(srv.URL, "")
	c.bases = []string{srv.URL}
	res, err := c.Find115(context.Background(), "沙丘", "", 2021, 438631, "movie")
	if err != nil {
		t.Fatal(err)
	}
	if searchCalls != 1 || resolveCalls != 0 {
		t.Fatalf("expected lazy resolve: search=%d resolve=%d", searchCalls, resolveCalls)
	}
	if len(res.Candidates) != 1 || len(res.Candidates[0].Resources) != 3 {
		t.Fatalf("unexpected candidates: %+v", res)
	}
	r0 := res.Candidates[0].Resources[0]
	if r0.AccessTicket != "opaque-ref-1" || r0.FileSize == "" || !r0.IsMagnet() {
		t.Fatalf("bad resource: %+v", r0)
	}
	// Torrent-only item (no media size): FileSize must stay empty so the
	// content sieve never mistakes the .torrent file size for media size.
	r2 := res.Candidates[0].Resources[2]
	if r2.FileSize != "" {
		t.Fatalf("torrent-only item must have empty FileSize, got %q", r2.FileSize)
	}
	if res.Requests.Search != 1 || res.Requests.Access != 0 {
		t.Fatalf("bad stats: %+v", res.Requests)
	}
	mag, err := c.Resolve(context.Background(), r0.AccessTicket)
	if err != nil || mag != testMagnet {
		t.Fatalf("resolve failed: %q %v", mag, err)
	}
	if resolveCalls != 1 || c.Stats().Access != 1 {
		t.Fatalf("resolve stats: %+v", c.Stats())
	}
}

func TestFallbackMirror(t *testing.T) {
	primary := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusServiceUnavailable)
	}))
	defer primary.Close()
	fallback := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/v1/search" {
			_, _ = w.Write([]byte(`{"items":[{"title":"沙丘","name":"沙丘 2160p","ref":"ref-b"}]}`))
			return
		}
		w.WriteHeader(http.StatusNotFound)
	}))
	defer fallback.Close()

	c := New("", "")
	c.bases = []string{primary.URL, fallback.URL}
	items, err := c.Search(context.Background(), "沙丘")
	if err != nil || len(items) != 1 || items[0].Ref != "ref-b" {
		t.Fatalf("fallback failed: %+v %v", items, err)
	}
	if c.preferred != 1 {
		t.Fatalf("expected fallback preferred, got %d", c.preferred)
	}
}

func TestBusinessErrorDoesNotSwitchMirror(t *testing.T) {
	primary := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusUnauthorized)
	}))
	defer primary.Close()
	fallbackCalls := 0
	fallback := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fallbackCalls++
		_, _ = w.Write([]byte(`{"items":[]}`))
	}))
	defer fallback.Close()

	c := New("", "tok")
	c.bases = []string{primary.URL, fallback.URL}
	_, err := c.Search(context.Background(), "沙丘")
	if err == nil || fallbackCalls != 0 {
		t.Fatalf("expected 401 without fallback, err=%v fallbackCalls=%d", err, fallbackCalls)
	}
}

func TestPriorityHelpers(t *testing.T) {
	p := DetectPriority("Dune.2021.2160p.BluRay.REMUX.DV.Atmos.mkv")
	if p.Resolution != "4K" || (p.Disc != "原盘" && p.Disc != "REMUX") || p.Score <= 40 {
		t.Fatalf("unexpected priority: %+v", p)
	}
	if got := ParseFileSize("58.2 GB"); got != 62491774156 {
		t.Fatalf("unexpected size: %d", got)
	}
}
