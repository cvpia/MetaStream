package server

import (
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"meta/internal/store"
)

func TestClassifiedSTRMPathsAndCleanup(t *testing.T) {
	dir := t.TempDir()
	st, err := store.Open(filepath.Join(dir, "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	cfg := st.Snapshot().Config
	cfg.Play.STRMDir = filepath.Join(dir, "strm")
	cfg.Auth.Secret = "testsecret"
	r := newTestReq()

	s := &Server{st: st}
	it := store.LibItem{ID: "m1", Title: "流浪地球", MediaType: "movie", Year: 2019, GenreIDs: []int{878}, OriginalLanguage: "zh", FileName: "The.Wandering.Earth.2019.mkv", AddedAt: time.Now()}
	p1 := s.writeSTRM(r, cfg, &it)
	want1 := filepath.Join(cfg.Play.STRMDir, "电影", "华语电影", "流浪地球 (2019)", "The.Wandering.Earth.2019.strm")
	if p1 != want1 {
		t.Fatalf("movie strm path got %q want %q", p1, want1)
	}
	b, _ := os.ReadFile(p1)
	if !strings.Contains(string(b), "/api/play/m1/direct?key=testsecret") {
		t.Fatalf("bad strm content: %s", b)
	}

	// Move item from movie to animation category -> old file must be removed.
	oldDir := filepath.Dir(p1)
	it.STRMPath = p1
	it.GenreIDs = []int{16}
	p2 := s.writeSTRM(r, cfg, &it)
	want2 := filepath.Join(cfg.Play.STRMDir, "电影", "动画电影", "流浪地球 (2019)", "The.Wandering.Earth.2019.strm")
	if p2 != want2 {
		t.Fatalf("moved strm path got %q want %q", p2, want2)
	}
	if _, err := os.Stat(p1); !os.IsNotExist(err) {
		t.Fatalf("old strm not removed: %v", err)
	}
	if _, err := os.Stat(oldDir); !os.IsNotExist(err) {
		t.Fatalf("empty old folder not pruned: %v", err)
	}

	tv := store.LibItem{ID: "t1", Title: "测试番剧", MediaType: "tv", Year: 2023, Season: 2, Episode: 3, GenreIDs: []int{16}, OriginCountry: []string{"JP"}, FileName: "Show S02E03.mkv"}
	tp := s.writeSTRM(r, cfg, &tv)
	wantT := filepath.Join(cfg.Play.STRMDir, "电视剧", "日番", "测试番剧 (2023)", "Season 02", "Show S02E03.strm")
	if tp != wantT {
		t.Fatalf("tv strm path got %q want %q", tp, wantT)
	}

	cfg.CategoryMode = "flat"
	fp := s.writeSTRM(r, cfg, &it)
	wantF := filepath.Join(cfg.Play.STRMDir, "流浪地球", "The.Wandering.Earth.2019.strm")
	if fp != wantF {
		t.Fatalf("flat strm path got %q want %q", fp, wantF)
	}
}

func newTestReq() *http.Request { return httptest.NewRequest("GET", "http://nas.local:8080/", nil) }

func TestSTRMBaseURLRewritesLoopback(t *testing.T) {
	old := strmLANIPv4Lookup
	strmLANIPv4Lookup = func() string { return "192.168.1.50" }
	t.Cleanup(func() { strmLANIPv4Lookup = old })

	for _, tc := range []struct {
		raw  string
		want string
	}{
		{"http://127.0.0.1:8080/", "http://192.168.1.50:8080"},
		{"http://localhost:19999/", "http://192.168.1.50:19999"},
		{"http://localhost/", "http://192.168.1.50"},
		{"http://[::1]:8080/", "http://192.168.1.50:8080"},
		{"http://0.0.0.0:8080/", "http://192.168.1.50:8080"},
		{"http://nas.local:8080/", "http://nas.local:8080"},
	} {
		r := httptest.NewRequest("GET", tc.raw, nil)
		if got := strmBaseURL(r, store.Config{}); got != tc.want {
			t.Fatalf("strmBaseURL(%q) = %q, want %q", tc.raw, got, tc.want)
		}
	}

	// Configured PublicURL always wins, even for loopback requests.
	cfg := store.Config{}
	cfg.Play.PublicURL = "https://media.example.com/"
	r := httptest.NewRequest("GET", "http://127.0.0.1:8080/", nil)
	if got, want := strmBaseURL(r, cfg), "https://media.example.com"; got != want {
		t.Fatalf("PublicURL override = %q, want %q", got, want)
	}
}

func TestWriteSTRMUsesReachableLANAddress(t *testing.T) {
	old := strmLANIPv4Lookup
	strmLANIPv4Lookup = func() string { return "192.168.1.50" }
	t.Cleanup(func() { strmLANIPv4Lookup = old })

	dir := t.TempDir()
	st, err := store.Open(filepath.Join(dir, "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	cfg := st.Snapshot().Config
	cfg.Play.STRMDir = filepath.Join(dir, "strm")
	cfg.Auth.Secret = "secret1"
	s := &Server{st: st}
	it := store.LibItem{ID: "m1", Title: "测试", MediaType: "movie", FileName: "Test.2020.mkv", AddedAt: time.Now()}
	r := httptest.NewRequest("GET", "http://127.0.0.1:19999/", nil)
	p := s.writeSTRM(r, cfg, &it)
	if p == "" {
		t.Fatal("writeSTRM returned empty path")
	}
	b, _ := os.ReadFile(p)
	want := "http://192.168.1.50:19999/api/play/m1/direct?key=secret1"
	if strings.TrimSpace(string(b)) != want {
		t.Fatalf("strm content = %q, want %q", strings.TrimSpace(string(b)), want)
	}
}
