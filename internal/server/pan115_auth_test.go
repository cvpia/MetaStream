package server

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"meta/internal/pan115"
	"meta/internal/store"
)

func newAuthPlayServer(t *testing.T) (*Server, store.LibItem) {
	t.Helper()
	st, err := store.Open(t.TempDir() + "/config.json")
	if err != nil {
		t.Fatalf("open store: %v", err)
	}
	t.Cleanup(func() { _ = st.Close() })
	item := store.LibItem{ID: "auth1", PickCode: "pc-auth-1", FileName: "a.mp4"}
	_ = st.Update(func(d *store.Data) {
		d.Config.Pan115.Cookie = "UID=u; CID=c; SEID=s"
		d.Library = []store.LibItem{item}
	})
	return New(st), item
}

func TestPlayDirectAuthExpiredReturnsLoginRequired(t *testing.T) {
	s, item := newAuthPlayServer(t)
	s.downURLFetch = func(context.Context, string, string, string) (*pan115.DownloadInfo, error) {
		return nil, &pan115.CodeError{Code: 99, Msg: "请重新登录"}
	}
	for _, path := range []string{
		"/api/play/auth1/direct",
		"/api/play/auth1/direct?check=1",
		"/api/play/auth1/proxy",
	} {
		req := httptest.NewRequest(http.MethodGet, "http://nas.local"+path, nil)
		req.SetPathValue("id", item.ID)
		req.Header.Set("User-Agent", "Mozilla/5.0 Chrome/131")
		rec := httptest.NewRecorder()
		if strings.Contains(path, "/proxy") {
			s.handlePlayProxy(rec, req)
		} else {
			s.handlePlayDirect(rec, req)
		}
		if rec.Code != http.StatusUnauthorized {
			t.Fatalf("%s: status=%d body=%s", path, rec.Code, rec.Body.String())
		}
		var body map[string]any
		if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil {
			t.Fatalf("%s: decode body: %v", path, err)
		}
		if body["code"] != "pan115_login_required" {
			t.Fatalf("%s: code=%v body=%s", path, body["code"], rec.Body.String())
		}
		if _, ok := body["authRequired"]; ok {
			t.Fatalf("%s: must not set authRequired (would log the user out)", path)
		}
	}
	if !s.pan115AuthExpired() {
		t.Fatalf("expected pan115 auth expired flag to be set")
	}
}

func TestPlayDirectCheckOKClearsAuthFlag(t *testing.T) {
	s, item := newAuthPlayServer(t)
	s.markPan115AuthError(&pan115.CodeError{Code: 99, Msg: "请重新登录"})
	s.downURLFetch = func(context.Context, string, string, string) (*pan115.DownloadInfo, error) {
		return &pan115.DownloadInfo{URL: "https://cdn.115cdn.net/file.mp4"}, nil
	}
	req := httptest.NewRequest(http.MethodGet, "http://nas.local/api/play/auth1/direct?check=1", nil)
	req.SetPathValue("id", item.ID)
	req.Header.Set("User-Agent", "Mozilla/5.0 Chrome/131")
	rec := httptest.NewRecorder()
	s.handlePlayDirect(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("check status=%d body=%s", rec.Code, rec.Body.String())
	}
	if s.pan115AuthExpired() {
		t.Fatalf("successful downurl should clear auth expired flag")
	}
	// The preflight cached the CDN URL, so the real /direct request must 302 to it.
	req2 := httptest.NewRequest(http.MethodGet, "http://nas.local/api/play/auth1/direct", nil)
	req2.SetPathValue("id", item.ID)
	req2.Header.Set("User-Agent", "Mozilla/5.0 Chrome/131")
	rec2 := httptest.NewRecorder()
	s.handlePlayDirect(rec2, req2)
	if rec2.Code != http.StatusFound || rec2.Header().Get("Location") != "https://cdn.115cdn.net/file.mp4" {
		t.Fatalf("direct after check: status=%d location=%q body=%s", rec2.Code, rec2.Header().Get("Location"), rec2.Body.String())
	}
}

func TestBootstrapReportsPan115AuthExpired(t *testing.T) {
	s, _ := newAuthPlayServer(t)
	s.markPan115AuthError(&pan115.CodeError{Code: 99, Msg: "请重新登录"})
	req := withIdentity(httptest.NewRequest(http.MethodGet, "/api/bootstrap", nil), &authIdentity{User: &store.User{Role: store.RoleAdmin}})
	rec := httptest.NewRecorder()
	s.handleBootstrap(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("bootstrap status=%d", rec.Code)
	}
	var body struct {
		Pan115 struct {
			AuthExpired bool `json:"authExpired"`
		} `json:"pan115"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil {
		t.Fatal(err)
	}
	if !body.Pan115.AuthExpired {
		t.Fatalf("expected bootstrap pan115.authExpired=true, body=%s", rec.Body.String())
	}
}
