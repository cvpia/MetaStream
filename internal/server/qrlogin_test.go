package server

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"meta/internal/store"
)

func newQRLoginServer(t *testing.T) (*Server, *store.User) {
	t.Helper()
	st := newAuthStore(t)
	_ = st.Update(func(d *store.Data) { d.Config.Auth.Secret = "qr-login-test-secret-0123456789abcdef" })
	admin := newTestUser("admin", store.RoleAdmin, true, true, true, "302")
	if err := st.CreateUser(admin); err != nil {
		t.Fatalf("create admin: %v", err)
	}
	member := newTestUser("member", store.RoleMember, false, true, true, "302")
	if err := st.CreateUser(member); err != nil {
		t.Fatalf("create member: %v", err)
	}
	return New(st), member
}

func doJSON(t *testing.T, s *Server, method, path, body string, cookie *http.Cookie) *httptest.ResponseRecorder {
	t.Helper()
	var r *http.Request
	if body == "" {
		r = httptest.NewRequest(method, path, nil)
	} else {
		r = httptest.NewRequest(method, path, strings.NewReader(body))
		r.Header.Set("Content-Type", "application/json")
	}
	if cookie != nil {
		r.AddCookie(cookie)
	}
	rec := httptest.NewRecorder()
	s.Handler().ServeHTTP(rec, r)
	return rec
}

func decodeMap(t *testing.T, rec *httptest.ResponseRecorder) map[string]any {
	t.Helper()
	out := map[string]any{}
	if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
		t.Fatalf("decode response %s: %v", rec.Body.String(), err)
	}
	return out
}

func TestQRLoginFullFlow(t *testing.T) {
	s, member := newQRLoginServer(t)

	// 1. TV starts a QR login session (public).
	rec := doJSON(t, s, http.MethodPost, "/api/auth/qr/start", "{}", nil)
	if rec.Code != http.StatusOK {
		t.Fatalf("start status=%d body=%s", rec.Code, rec.Body.String())
	}
	start := decodeMap(t, rec)
	token, _ := start["token"].(string)
	if len(token) < 16 {
		t.Fatalf("expected random token, got %q", token)
	}
	if got := start["payload"]; got != QRLoginPayloadPrefix+token {
		t.Fatalf("payload=%v want %s", got, QRLoginPayloadPrefix+token)
	}
	if exp, _ := start["expiresIn"].(float64); exp <= 0 {
		t.Fatalf("expiresIn should be positive, got %v", start["expiresIn"])
	}

	// 2. Status starts as pending.
	rec = doJSON(t, s, http.MethodGet, "/api/auth/qr/status?token="+token, "", nil)
	if rec.Code != http.StatusOK || decodeMap(t, rec)["status"] != qrLoginStatusPending {
		t.Fatalf("status pending: code=%d body=%s", rec.Code, rec.Body.String())
	}
	// Claiming a pending token does not log in and does not consume it.
	rec = doJSON(t, s, http.MethodPost, "/api/auth/qr/claim", `{"token":"`+token+`"}`, nil)
	if rec.Code != http.StatusOK {
		t.Fatalf("claim pending code=%d body=%s", rec.Code, rec.Body.String())
	}
	if m := decodeMap(t, rec); m["ok"] == true {
		t.Fatalf("claim pending must not authenticate: %s", rec.Body.String())
	}
	if len(rec.Result().Cookies()) != 0 {
		t.Fatalf("claim pending must not issue a session cookie")
	}

	// 3. Approve requires an authenticated account.
	rec = doJSON(t, s, http.MethodPost, "/api/auth/qr/approve", `{"token":"`+token+`"}`, nil)
	if rec.Code != http.StatusUnauthorized {
		t.Fatalf("anonymous approve code=%d body=%s", rec.Code, rec.Body.String())
	}

	// 4. A member account may approve its own TV login.
	memberCookie := cookieFor(t, s, member)
	rec = doJSON(t, s, http.MethodPost, "/api/auth/qr/approve", `{"token":"`+token+`"}`, memberCookie)
	if rec.Code != http.StatusOK {
		t.Fatalf("member approve code=%d body=%s", rec.Code, rec.Body.String())
	}
	if m := decodeMap(t, rec); m["username"] != "member" {
		t.Fatalf("approve response=%s", rec.Body.String())
	}

	// 5. A token can only be approved once.
	rec = doJSON(t, s, http.MethodPost, "/api/auth/qr/approve", `{"token":"`+token+`"}`, memberCookie)
	if rec.Code != http.StatusConflict {
		t.Fatalf("second approve code=%d body=%s", rec.Code, rec.Body.String())
	}

	// 6. Status now reports approved with the account name.
	rec = doJSON(t, s, http.MethodGet, "/api/auth/qr/status?token="+token, "", nil)
	m := decodeMap(t, rec)
	if m["status"] != qrLoginStatusApproved || m["username"] != "member" {
		t.Fatalf("status approved body=%s", rec.Body.String())
	}

	// 7. TV claims the token and receives a normal session cookie.
	rec = doJSON(t, s, http.MethodPost, "/api/auth/qr/claim", `{"token":"`+token+`"}`, nil)
	if rec.Code != http.StatusOK {
		t.Fatalf("claim code=%d body=%s", rec.Code, rec.Body.String())
	}
	var session *http.Cookie
	for _, c := range rec.Result().Cookies() {
		if c.Name == sessionCookieName {
			session = c
		}
	}
	if session == nil || session.Value == "" {
		t.Fatalf("claim did not issue %s cookie: %s", sessionCookieName, rec.Body.String())
	}
	auth := decodeMap(t, rec)
	if auth["authenticated"] != true {
		t.Fatalf("claim response=%s", rec.Body.String())
	}
	// The issued cookie really authenticates against the auth middleware.
	rec = doJSON(t, s, http.MethodGet, "/api/auth/status", "", session)
	m = decodeMap(t, rec)
	if m["authenticated"] != true {
		t.Fatalf("claimed cookie rejected: %s", rec.Body.String())
	}

	// 8. Tokens are single use.
	rec = doJSON(t, s, http.MethodPost, "/api/auth/qr/claim", `{"token":"`+token+`"}`, nil)
	if rec.Code != http.StatusNotFound {
		t.Fatalf("replayed claim code=%d body=%s", rec.Code, rec.Body.String())
	}
}

func TestQRLoginExpiresAndRejectsUnknownTokens(t *testing.T) {
	s, member := newQRLoginServer(t)
	memberCookie := cookieFor(t, s, member)

	rec := doJSON(t, s, http.MethodPost, "/api/auth/qr/start", "{}", nil)
	token, _ := decodeMap(t, rec)["token"].(string)

	s.qrLoginMu.Lock()
	s.qrLogins[token].ExpiresAt = time.Now().Add(-time.Second)
	s.qrLoginMu.Unlock()

	rec = doJSON(t, s, http.MethodGet, "/api/auth/qr/status?token="+token, "", nil)
	if decodeMap(t, rec)["status"] != qrLoginStatusExpired {
		t.Fatalf("expired status body=%s", rec.Body.String())
	}
	rec = doJSON(t, s, http.MethodPost, "/api/auth/qr/approve", `{"token":"`+token+`"}`, memberCookie)
	if rec.Code != http.StatusNotFound && rec.Code != http.StatusGone {
		t.Fatalf("expired approve code=%d body=%s", rec.Code, rec.Body.String())
	}
	rec = doJSON(t, s, http.MethodPost, "/api/auth/qr/claim", `{"token":"`+token+`"}`, nil)
	if rec.Code != http.StatusGone && rec.Code != http.StatusNotFound {
		t.Fatalf("expired claim code=%d body=%s", rec.Code, rec.Body.String())
	}

	// Unknown token: status reports expired, approve/claim report missing.
	rec = doJSON(t, s, http.MethodGet, "/api/auth/qr/status?token=deadbeef", "", nil)
	if rec.Code != http.StatusOK || decodeMap(t, rec)["status"] != qrLoginStatusExpired {
		t.Fatalf("unknown status body=%s", rec.Body.String())
	}
	rec = doJSON(t, s, http.MethodPost, "/api/auth/qr/approve", `{"token":"deadbeef"}`, memberCookie)
	if rec.Code != http.StatusNotFound {
		t.Fatalf("unknown approve code=%d body=%s", rec.Code, rec.Body.String())
	}
	rec = doJSON(t, s, http.MethodPost, "/api/auth/qr/claim", `{"token":"deadbeef"}`, nil)
	if rec.Code != http.StatusNotFound {
		t.Fatalf("unknown claim code=%d body=%s", rec.Code, rec.Body.String())
	}
	rec = doJSON(t, s, http.MethodGet, "/api/auth/qr/status", "", nil)
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("missing token status code=%d body=%s", rec.Code, rec.Body.String())
	}
}

func TestQRLoginUnavailableBeforeSetup(t *testing.T) {
	st := newAuthStore(t)
	s := New(st)
	rec := doJSON(t, s, http.MethodPost, "/api/auth/qr/start", "{}", nil)
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("start before setup code=%d body=%s", rec.Code, rec.Body.String())
	}
}
