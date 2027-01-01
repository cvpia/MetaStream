package server

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"sync"
	"testing"
	"time"

	"meta/internal/cuegateway"
	"meta/internal/pan115"
	"meta/internal/store"
	"meta/internal/torznab"
)

func TestNotifyWebhookDelivery(t *testing.T) {
	type payload struct {
		Event string `json:"event"`
		Title string `json:"title"`
		Text  string `json:"text"`
	}
	var mu sync.Mutex
	var got []payload
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var p payload
		_ = json.NewDecoder(r.Body).Decode(&p)
		mu.Lock()
		got = append(got, p)
		mu.Unlock()
		w.WriteHeader(200)
	}))
	defer srv.Close()

	st, err := store.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	_ = st.Update(func(d *store.Data) {
		d.Config.Notify = store.Notify{Enabled: true, WebhookURL: srv.URL}
	})
	s := &Server{st: st}
	s.notify("test.event", "标题", "正文")
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		mu.Lock()
		n := len(got)
		mu.Unlock()
		if n > 0 {
			break
		}
		time.Sleep(30 * time.Millisecond)
	}
	mu.Lock()
	if len(got) != 1 || got[0].Event != "test.event" || got[0].Title != "标题" {
		mu.Unlock()
		t.Fatalf("webhook payloads = %+v", got)
	}
	mu.Unlock()

	// Disabled config delivers nothing.
	_ = st.Update(func(d *store.Data) { d.Config.Notify.Enabled = false })
	s.notify("test.disabled", "x", "y")
	time.Sleep(150 * time.Millisecond)
	mu.Lock()
	defer mu.Unlock()
	if len(got) != 1 {
		t.Fatalf("disabled notify still delivered: %+v", got)
	}
}

func TestPan115ExpiryNotifyRepeats(t *testing.T) {
	type payload struct {
		Event string `json:"event"`
	}
	var mu sync.Mutex
	var got []payload
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var p payload
		_ = json.NewDecoder(r.Body).Decode(&p)
		mu.Lock()
		got = append(got, p)
		mu.Unlock()
		w.WriteHeader(200)
	}))
	defer srv.Close()

	st, err := store.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	authErr := &pan115.CodeError{Code: 99, Msg: "请重新登录"}

	// No channel configured: the failure must NOT consume the notify slot.
	_ = st.Update(func(d *store.Data) { d.Config.Notify = store.Notify{Enabled: true} })
	s := New(st)
	s.markPan115AuthError(authErr)
	mu.Lock()
	if len(got) != 0 {
		mu.Unlock()
		t.Fatalf("unexpected delivery without channel: %+v", got)
	}
	mu.Unlock()

	// A channel is configured later: the next detected failure must notify.
	_ = st.Update(func(d *store.Data) { d.Config.Notify = store.Notify{Enabled: true, WebhookURL: srv.URL} })
	s.markPan115AuthError(authErr)
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		mu.Lock()
		n := len(got)
		mu.Unlock()
		if n == 1 {
			break
		}
		time.Sleep(30 * time.Millisecond)
	}
	mu.Lock()
	if len(got) != 1 || got[0].Event != "pan115.expired" {
		mu.Unlock()
		t.Fatalf("after channel setup deliveries = %+v, want one pan115.expired", got)
	}
	mu.Unlock()

	// Within 24h: repeated detections must not spam.
	s.markPan115AuthError(authErr)
	time.Sleep(150 * time.Millisecond)
	mu.Lock()
	if len(got) != 1 {
		mu.Unlock()
		t.Fatalf("repeated detection delivered again: %+v", got)
	}
	mu.Unlock()

	// More than 24h since the last notice: it must re-fire.
	s.authMu.Lock()
	s.pan115AuthNotifiedAt = time.Now().Add(-25 * time.Hour)
	s.authMu.Unlock()
	s.markPan115AuthError(authErr)
	deadline = time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		mu.Lock()
		n := len(got)
		mu.Unlock()
		if n == 2 {
			break
		}
		time.Sleep(30 * time.Millisecond)
	}
	mu.Lock()
	defer mu.Unlock()
	if len(got) != 2 {
		t.Fatalf("deliveries = %+v, want a second one after 24h", got)
	}
}

func TestSearchIndexersAndMerge(t *testing.T) {
	rss := `<?xml version="1.0"?><rss version="2.0" xmlns:torznab="http://torznab.com/schemas/2015/feed"><channel>
<item><title>某电影 2026 2160p</title><torznab:attr name="magneturl" value="magnet:?xt=urn:btih:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"/><torznab:attr name="seeders" value="5"/></item>
<item><title>某电影 预告片</title><torznab:attr name="magneturl" value="magnet:?xt=urn:btih:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"/><torznab:attr name="seeders" value="99"/></item>
</channel></rss>`
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Query().Get("apikey") != "k" {
			http.Error(w, "unauthorized", 401)
			return
		}
		_, _ = w.Write([]byte(rss))
	}))
	defer srv.Close()

	st, err := store.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	_ = st.Update(func(d *store.Data) {
		d.Config.Indexers = []store.Indexer{{ID: "ix1", Name: "Prowlarr", BaseURL: srv.URL, APIKey: "k", Enabled: true}}
	})
	s := New(st)

	items := s.searchIndexers(context.Background(), "某电影", "", "movie")
	if len(items) != 2 {
		t.Fatalf("indexer items = %d, want 2", len(items))
	}
	if items[0].ResourceType != "bt" || items[0].Priority == nil {
		t.Fatalf("item0 = %+v", items[0])
	}
	res := &cuegateway.FindResult{}
	mergeTorznabResources(res, items, "某电影", "", 2026, 0, "movie")
	if len(res.Candidates) != 1 || len(res.Candidates[0].Resources) != 2 {
		t.Fatalf("merged = %+v", res.Candidates)
	}
	// L1 sieve removes the trailer while keeping the feature film.
	n := s.filterFindResultBySieve(res, "movie", store.Sieve{Enabled: true, Mode: "block", MovieMinMB: 300, EpisodeMinMB: 60})
	if n != 1 || len(res.Candidates[0].Resources) != 1 {
		t.Fatalf("sieve dropped=%d remaining=%d", n, len(res.Candidates[0].Resources))
	}
}

func TestTorznabSieveIntegrationComplement(t *testing.T) {
	// The block reason for a tiny BT candidate is attributed to its size.
	if r := sieveBlockReason("Movie.2026.480p", "BT · Prowlarr", 50*1024*1024, "movie", store.Sieve{Enabled: true, Mode: "block", MovieMinMB: 300}); r == "" {
		t.Fatal("tiny BT candidate should be blocked")
	}
	_ = torznab.Item{}
}
