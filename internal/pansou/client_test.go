package pansou

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
)

func TestSearch115AndHealth(t *testing.T) {
	var gotAuth, gotBody string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		gotAuth = r.Header.Get("Authorization")
		switch r.URL.Path {
		case "/api/health":
			_, _ = w.Write([]byte(`{"status":"ok","auth_enabled":true}`))
		case "/api/search":
			var b map[string]any
			_ = json.NewDecoder(r.Body).Decode(&b)
			raw, _ := json.Marshal(b)
			gotBody = string(raw)
			_, _ = w.Write([]byte(`{
				"total": 5,
				"merged_by_type": {
					"115": [
						{"url":"https://115.com/s/abc123?password=8888","password":"","note":"蜘蛛侠 2002 2160p MKV","source":"plugin:gying"},
						{"url":"https://115cdn.com/s/def456","password":"1234","note":"蜘蛛侠 2002 1080p","source":"tg:Channel_Shares_115"},
						{"url":"https://115.com/s/abc123?password=8888","note":"重复链接"},
						{"url":"https://pan.quark.cn/s/xyz","note":"非 115"}
					],
					"quark": [{"url":"https://pan.quark.cn/s/other"}]
				}
			}`))
		default:
			w.WriteHeader(404)
		}
	}))
	defer srv.Close()

	c := New(srv.URL, "my-token")
	if err := c.Health(context.Background()); err != nil {
		t.Fatalf("health failed: %v", err)
	}
	items, err := c.Search115(context.Background(), "蜘蛛侠")
	if err != nil {
		t.Fatalf("search failed: %v", err)
	}
	if gotAuth != "Bearer my-token" {
		t.Fatalf("auth header = %q", gotAuth)
	}
	if !strings.Contains(gotBody, `"cloud_types":["115"]`) || !strings.Contains(gotBody, `"res":"merge"`) {
		t.Fatalf("unexpected request body: %s", gotBody)
	}
	if len(items) != 2 {
		t.Fatalf("expected 2 unique 115 items, got %d: %+v", len(items), items)
	}
	if items[0].Password != "8888" || items[1].Password != "1234" {
		t.Fatalf("password extraction failed: %+v", items)
	}
	if !strings.Contains(items[0].Note, "2160p") {
		t.Fatalf("note lost: %+v", items[0])
	}
	if c.Stats() != 1 {
		t.Fatalf("stats = %d", c.Stats())
	}
}

func TestSearch115FallbackToResults(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write([]byte(`{
			"total": 1,
			"results": [{
				"channel": "Lsp115",
				"title": "蜘蛛侠 2002",
				"links": [
					{"type":"115","url":"https://anxia.com/s/abc?password=1234"},
					{"type":"quark","url":"https://pan.quark.cn/s/x"}
				]
			}]
		}`))
	}))
	defer srv.Close()

	c := New(srv.URL, "")
	items, err := c.Search115(context.Background(), "蜘蛛侠")
	if err != nil {
		t.Fatalf("search failed: %v", err)
	}
	if len(items) != 1 || items[0].Password != "1234" {
		t.Fatalf("unexpected items: %+v", items)
	}
}

func TestDisabledAndAuthError(t *testing.T) {
	c := New("", "")
	if c.Enabled() {
		t.Fatal("empty base URL should disable client")
	}
	items, err := c.Search115(context.Background(), "蜘蛛侠")
	if err != nil || len(items) != 0 {
		t.Fatalf("disabled search = %+v, %v", items, err)
	}

	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(401)
	}))
	defer srv.Close()
	c = New(srv.URL, "bad")
	if err := c.Health(context.Background()); err == nil || !strings.Contains(err.Error(), "授权") {
		t.Fatalf("expected auth error, got %v", err)
	}
}

func TestEffectiveBase(t *testing.T) {
	if got := EffectiveBase("", false); got != DefaultBaseURL {
		t.Fatalf("empty config should use built-in %q, got %q", DefaultBaseURL, got)
	}
	if got := EffectiveBase("https://pansou.example.com/", false); got != "https://pansou.example.com" {
		t.Fatalf("custom base = %q", got)
	}
	if got := EffectiveBase("", true); got != "" {
		t.Fatalf("disabled base = %q", got)
	}
	if got := EffectiveBase("https://pansou.example.com", true); got != "" {
		t.Fatalf("disabled should win over explicit base, got %q", got)
	}
}

func TestHealthFallsBackToSearchWhenHealthMissing(t *testing.T) {
	var searched atomic.Bool
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/api/health":
			// Static SPA fallback: 200 with HTML, not JSON.
			w.Header().Set("Content-Type", "text/html")
			_, _ = w.Write([]byte("<html>index</html>"))
		case "/api/search":
			searched.Store(true)
			_, _ = w.Write([]byte(`{"code":0,"message":"success","data":{"total":0,"merged_by_type":{}}}`))
		default:
			w.WriteHeader(404)
		}
	}))
	defer srv.Close()

	c := New(srv.URL, "")
	if err := c.Health(context.Background()); err != nil {
		t.Fatalf("health fallback failed: %v", err)
	}
	if !searched.Load() {
		t.Fatal("expected /api/search fallback probe")
	}
}
