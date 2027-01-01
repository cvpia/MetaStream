package server

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"meta/internal/store"
)

func TestCompareSemver(t *testing.T) {
	cases := []struct {
		a, b string
		want int
	}{
		{"v0.9.0", "0.8.0", 1},
		{"0.10.0", "0.9.9", 1},
		{"v0.8.0", "0.8.0", 0},
		{"v0.8.0-beta.1", "0.8.0", 0},
		{"0.7.9", "0.8.0", -1},
		{"", "0.8.0", 0},
		{"v1.0", "1.0.0", 0},
	}
	for _, c := range cases {
		if got := compareSemver(c.a, c.b); got != c.want {
			t.Errorf("compareSemver(%q,%q)=%d want %d", c.a, c.b, got, c.want)
		}
	}
}

func TestFetchLatestReleaseAPIFallback(t *testing.T) {
	api := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusForbidden)
		_, _ = w.Write([]byte(`{"message":"API rate limit exceeded"}`))
	}))
	defer api.Close()
	web := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Location", "https://github.com/cvpia/MetaStream/releases/tag/v0.9.4")
		w.WriteHeader(http.StatusFound)
	}))
	defer web.Close()
	oldAPI, oldWeb := updateAPIURL, updateWebLatestURL
	updateAPIURL, updateWebLatestURL = api.URL, web.URL
	defer func() { updateAPIURL, updateWebLatestURL = oldAPI, oldWeb }()

	rel, err := fetchLatestRelease(context.Background())
	if err != nil {
		t.Fatalf("fallback failed: %v", err)
	}
	if rel.Tag != "v0.9.4" {
		t.Fatalf("tag = %q, want v0.9.4", rel.Tag)
	}
	if !strings.HasSuffix(rel.HTMLURL, "/releases/tag/v0.9.4") {
		t.Fatalf("html = %q", rel.HTMLURL)
	}
}

func TestRefreshUpdateNotifiesOnce(t *testing.T) {
	var mu sync.Mutex
	var events []string
	hook := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var p struct {
			Event string `json:"event"`
			Title string `json:"title"`
			Text  string `json:"text"`
		}
		_ = json.NewDecoder(r.Body).Decode(&p)
		mu.Lock()
		events = append(events, p.Event+"|"+p.Title)
		mu.Unlock()
		w.WriteHeader(200)
	}))
	defer hook.Close()
	gh := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"tag_name":"v9.9.9","name":"MetaStream 9.9.9","body":"- 新功能","html_url":"https://github.com/cvpia/MetaStream/releases/tag/v9.9.9","published_at":"2027-01-02T00:00:00Z"}`))
	}))
	defer gh.Close()
	oldAPI := updateAPIURL
	updateAPIURL = gh.URL
	defer func() { updateAPIURL = oldAPI }()

	st, err := store.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	_ = st.Update(func(d *store.Data) {
		d.Config.Notify = store.Notify{Enabled: true, WebhookURL: hook.URL}
	})
	s := &Server{st: st}

	info := s.refreshUpdate(context.Background())
	if !info.HasUpdate || info.Latest != "v9.9.9" || info.Current != Version {
		t.Fatalf("unexpected info: %+v", info)
	}
	deadline := time.Now().Add(3 * time.Second)
	for {
		mu.Lock()
		n := len(events)
		mu.Unlock()
		if n > 0 || time.Now().After(deadline) {
			break
		}
		time.Sleep(30 * time.Millisecond)
	}
	// Second refresh must not notify again for the same version.
	_ = s.refreshUpdate(context.Background())
	time.Sleep(200 * time.Millisecond)
	mu.Lock()
	defer mu.Unlock()
	if len(events) != 1 {
		t.Fatalf("events = %v, want exactly one update.available", events)
	}
	if !strings.HasPrefix(events[0], "update.available|") {
		t.Fatalf("unexpected event %q", events[0])
	}
	if s.st.Snapshot().Config.Update.LastNotified != "v9.9.9" {
		t.Fatalf("LastNotified not persisted: %q", s.st.Snapshot().Config.Update.LastNotified)
	}
}
