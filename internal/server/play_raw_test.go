package server

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"meta/internal/store"
)

func TestNormalizePanPath(t *testing.T) {
	got, err := normalizePanPath(`\MetaStream\电影\华语电影\沙丘 (2021)\Dune.mkv`)
	if err != nil || got != "/MetaStream/电影/华语电影/沙丘 (2021)/Dune.mkv" {
		t.Fatalf("normalize got %q err=%v", got, err)
	}
	for _, bad := range []string{"", "/", "../x", "/a/../../b", "/a/b/c/d/e/f/g/h/i"} {
		if _, err := normalizePanPath(bad); err == nil {
			t.Fatalf("expected error for %q", bad)
		}
	}
}

func TestPlayRawDirectRouteAndAuth(t *testing.T) {
	st, err := store.Open(t.TempDir() + "/config.json")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = st.Close() })
	_ = st.Update(func(d *store.Data) {
		d.Config.Auth.Secret = "strm-secret"
	})
	if err := st.CreateUser(newTestUser("root", store.RoleAdmin, true, true, true, "302")); err != nil {
		t.Fatal(err)
	}
	s := New(st)
	h := s.Handler()

	// Wrong key must be rejected by auth middleware.
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/api/play/raw/direct?path=/MetaStream/a.mkv&key=wrong", nil))
	if rec.Code != http.StatusUnauthorized {
		t.Fatalf("wrong key status=%d body=%s", rec.Code, rec.Body.String())
	}

	rawReq := func(url string) *http.Request {
		req := httptest.NewRequest(http.MethodGet, url, nil)
		req.Header.Set("User-Agent", "VidHub/1.0")
		return req
	}
	// Valid key reaches the raw-direct handler (not the /api/play/{id}/direct one).
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, rawReq("/api/play/raw/direct?key=strm-secret"))
	if rec.Code != http.StatusBadRequest || !strings.Contains(rec.Body.String(), "path") {
		t.Fatalf("expected missing path 400, got %d %s", rec.Code, rec.Body.String())
	}

	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, rawReq("/api/play/raw/direct?path=/MetaStream/a.mkv&key=strm-secret"))
	if rec.Code != http.StatusBadRequest || !strings.Contains(rec.Body.String(), "115") {
		t.Fatalf("expected no-115-cookie 400, got %d %s", rec.Code, rec.Body.String())
	}
}
