package server

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"

	"meta/internal/store"
)

func newAuthStore(t *testing.T) *store.Store {
	t.Helper()
	st, err := store.Open(t.TempDir() + "/config.json")
	if err != nil {
		t.Fatalf("open store: %v", err)
	}
	t.Cleanup(func() { _ = st.Close() })
	return st
}

func newTestUser(name, role string, canAdd, relay bool, mode string) *store.User {
	salt := store.RandomHex(16)
	u := &store.User{
		ID: store.RandomHex(8), Username: name, Salt: salt,
		PasswordHash: hashPasswordStrong("pass1234", salt),
		Role: role, PlayMode: mode, TokenVersion: 1, CreatedAt: time.Now(),
	}
	applyRolePerms(u, canAdd, relay)
	return u
}

func cookieFor(t *testing.T, s *Server, u *store.User) *http.Cookie {
	t.Helper()
	rec := httptest.NewRecorder()
	s.issueSessionCookie(rec, u)
	for _, c := range rec.Result().Cookies() {
		if c.Name == sessionCookieName {
			return c
		}
	}
	t.Fatalf("no session cookie issued for %s", u.Username)
	return nil
}

func withIdentity(r *http.Request, id *authIdentity) *http.Request {
	return r.WithContext(context.WithValue(r.Context(), authCtxKey{}, id))
}

func TestLegacyPasswordMigratesToAdminAndUpgradesHash(t *testing.T) {
	st := newAuthStore(t)
	salt := "legacy-salt-1"
	_ = st.Update(func(d *store.Data) {
		d.Config.Auth.PasswordHash = hashPassword("oldpass", salt)
		d.Config.Auth.Salt = salt
		d.Config.Auth.Secret = "legacy-secret-32"
	})
	s := New(st)

	u, err := st.GetUserByName("admin")
	if err != nil || u == nil {
		t.Fatalf("expected admin migrated from legacy password, got %v err=%v", u, err)
	}
	if u.Role != store.RoleAdmin || !u.CanAdd || !u.AllowRelay {
		t.Fatalf("migrated admin flags wrong: %+v", u)
	}
	if !strings.HasPrefix(u.PasswordHash, "pbkdf2$") && !strings.HasPrefix(u.PasswordHash, "pbkdf2$") {
		// still legacy hash before first login
	}
	if strings.HasPrefix(u.PasswordHash, "pbkdf2$") {
		t.Fatalf("legacy hash should not be rewritten before a successful login")
	}
	if !s.authConfigured() {
		t.Fatalf("auth should be configured after migration")
	}

	// wrong password rejected (unique client IP so the global limiter is not hit)
	body := `{"username":"admin","password":"wrong"}`
	req := httptest.NewRequest(http.MethodPost, "/api/auth/login", strings.NewReader(body))
	req.Header.Set("X-Forwarded-For", "10.0.0.11")
	rec := httptest.NewRecorder()
	s.handleAuthLogin(rec, req)
	if rec.Code != http.StatusUnauthorized {
		t.Fatalf("wrong password status=%d body=%s", rec.Code, rec.Body.String())
	}

	// correct password logs in and upgrades the hash to PBKDF2
	body = `{"username":"admin","password":"oldpass"}`
	req = httptest.NewRequest(http.MethodPost, "/api/auth/login", strings.NewReader(body))
	req.Header.Set("X-Forwarded-For", "10.0.0.12")
	rec = httptest.NewRecorder()
	s.handleAuthLogin(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("login status=%d body=%s", rec.Code, rec.Body.String())
	}
	var resp struct {
		User authUserView `json:"user"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &resp); err != nil {
		t.Fatal(err)
	}
	if resp.User.Username != "admin" || !resp.User.IsAdmin || !resp.User.CanRelay || !resp.User.CanAdd || resp.User.Role != store.RoleAdmin {
		t.Fatalf("unexpected login user view: %+v", resp.User)
	}
	u2, _ := st.GetUserByName("admin")
	if !strings.HasPrefix(u2.PasswordHash, "pbkdf2$") {
		t.Fatalf("legacy hash was not upgraded to PBKDF2: %q", u2.PasswordHash)
	}
	if !verifyUserPasswordOK("oldpass", u2) || verifyUserPasswordOK("bad", u2) {
		t.Fatalf("password verification broken after upgrade")
	}
}

func verifyUserPasswordOK(pw string, u *store.User) bool {
	ok, _ := verifyUserPassword(pw, u)
	return ok
}

func TestLegacySessionCookieMapsToAdmin(t *testing.T) {
	st := newAuthStore(t)
	_ = st.Update(func(d *store.Data) {
		d.Config.Auth.PasswordHash = hashPassword("oldpass", "legacy-salt-1")
		d.Config.Auth.Salt = "legacy-salt-1"
		d.Config.Auth.Secret = "legacy-secret-32"
	})
	s := New(st)

	exp := strconv.FormatInt(time.Now().Add(time.Hour).Unix(), 10)
	legacy := exp + "." + signSession("legacy-secret-32", exp)
	req := httptest.NewRequest(http.MethodGet, "/api/bootstrap", nil)
	req.AddCookie(&http.Cookie{Name: sessionCookieName, Value: legacy})
	id := s.sessionIdentity(req)
	if id == nil || id.User == nil || !id.IsAdmin() || !id.ViaLegacy {
		t.Fatalf("legacy cookie should map to admin, got %+v", id)
	}
	// tampered signature is rejected
	req2 := httptest.NewRequest(http.MethodGet, "/api/bootstrap", nil)
	req2.AddCookie(&http.Cookie{Name: sessionCookieName, Value: exp + ".deadbeef"})
	if s.sessionIdentity(req2) != nil {
		t.Fatalf("tampered legacy cookie must be rejected")
	}
}

func TestSessionCookieRevokedByTokenVersion(t *testing.T) {
	st := newAuthStore(t)
	_ = st.Update(func(d *store.Data) { d.Config.Auth.Secret = "test-secret-32" })
	s := New(st)
	u := newTestUser("alice", store.RoleMember, true, false, "302")
	if err := st.CreateUser(u); err != nil {
		t.Fatal(err)
	}
	ck := cookieFor(t, s, u)
	req := httptest.NewRequest(http.MethodGet, "/api/library", nil)
	req.AddCookie(ck)
	if id := s.sessionIdentity(req); id == nil || id.User == nil || id.User.Username != "alice" {
		t.Fatalf("expected valid session for alice, got %+v", id)
	}
	u.TokenVersion++
	if err := st.UpdateUser(u); err != nil {
		t.Fatal(err)
	}
	if id := s.sessionIdentity(req); id != nil {
		t.Fatalf("session should be revoked after token version bump")
	}
}

func TestAuthorizeAPIMatrix(t *testing.T) {
	admin := &authIdentity{User: &store.User{Role: store.RoleAdmin, CanAdd: true, AllowRelay: true}}
	memberPlain := &authIdentity{User: &store.User{Role: store.RoleMember}}
	memberAdd := &authIdentity{User: &store.User{Role: store.RoleMember, CanAdd: true}}
	memberRelay := &authIdentity{User: &store.User{Role: store.RoleMember, AllowRelay: true, PlayMode: "relay"}}
	guest := &authIdentity{User: &store.User{Role: store.RoleGuest}}

	type tc struct {
		method string
		path   string
		allowed []*authIdentity
		denied  []*authIdentity
	}
	cases := []tc{
		{http.MethodGet, "/api/bootstrap", []*authIdentity{admin, memberPlain, guest}, nil},
		{http.MethodGet, "/api/library", []*authIdentity{admin, memberPlain, guest}, nil},
		{http.MethodGet, "/api/library/abc/versions", []*authIdentity{admin, memberPlain, guest}, nil},
		{http.MethodGet, "/api/discover", []*authIdentity{admin, memberPlain, guest}, nil},
		{http.MethodPost, "/api/auth/password", []*authIdentity{admin, memberPlain, guest}, nil},
		{http.MethodPost, "/api/auth/prefs", []*authIdentity{admin, memberPlain, guest}, nil},
		{http.MethodGet, "/api/accounts", []*authIdentity{admin}, []*authIdentity{memberPlain, memberRelay, guest}},
		{http.MethodPost, "/api/accounts", []*authIdentity{admin}, []*authIdentity{memberPlain, guest}},
		{http.MethodGet, "/api/settings", []*authIdentity{admin}, []*authIdentity{memberPlain, guest}},
		{http.MethodPost, "/api/settings/tmdb", []*authIdentity{admin}, []*authIdentity{memberPlain, guest}},
		{http.MethodGet, "/api/play/abc/info", []*authIdentity{admin, memberPlain, memberRelay}, []*authIdentity{guest}},
		{http.MethodGet, "/api/play/abc/direct", []*authIdentity{admin, memberPlain}, []*authIdentity{guest}},
		{http.MethodGet, "/api/play/abc/proxy", []*authIdentity{admin, memberRelay}, []*authIdentity{memberPlain, memberAdd, guest}},
		{http.MethodGet, "/api/play/abc/stream", []*authIdentity{admin, memberRelay}, []*authIdentity{memberPlain, guest}},
		{http.MethodGet, "/api/play/abc/subtitles/search", []*authIdentity{admin, memberPlain}, []*authIdentity{guest}},
		{http.MethodPost, "/api/subtitles/download", []*authIdentity{admin, memberPlain}, []*authIdentity{guest}},
		{http.MethodPost, "/api/library/abc/progress", []*authIdentity{admin, memberPlain}, []*authIdentity{guest}},
		{http.MethodPost, "/api/resources/find", []*authIdentity{admin, memberAdd}, []*authIdentity{memberPlain, memberRelay, guest}},
		{http.MethodPost, "/api/resources/link", []*authIdentity{admin, memberAdd}, []*authIdentity{memberPlain, guest}},
		{http.MethodPost, "/api/transfer", []*authIdentity{admin, memberAdd}, []*authIdentity{memberPlain, guest}},
		{http.MethodPost, "/api/offline/push", []*authIdentity{admin, memberAdd}, []*authIdentity{memberPlain, guest}},
		{http.MethodPost, "/api/library/delete", []*authIdentity{admin}, []*authIdentity{memberPlain, memberAdd, memberRelay, guest}},
		{http.MethodPost, "/api/autoplan/save", []*authIdentity{admin}, []*authIdentity{memberPlain, guest}},
	}
	ids := []*authIdentity{admin, memberPlain, memberAdd, memberRelay, guest}
	names := map[*authIdentity]string{admin: "admin", memberPlain: "member", memberAdd: "member+add", memberRelay: "member+relay", guest: "guest"}
	// member+add / member+relay are supersets of plain members: always allowed
	// wherever a plain member is allowed.
	for i := range cases {
		plainAllowed := false
		for _, a := range cases[i].allowed {
			if a == memberPlain {
				plainAllowed = true
			}
		}
		if plainAllowed {
			cases[i].allowed = append(cases[i].allowed, memberAdd, memberRelay)
		}
	}
	for _, c := range cases {
		for _, id := range ids {
			r := httptest.NewRequest(c.method, c.path, nil)
			ok, msg := authorizeAPI(r, id)
			want := false
			for _, a := range c.allowed {
				if a == id {
					want = true
				}
			}
			for _, d := range c.denied {
				if d == id && want {
					t.Fatalf("test case %s %s lists %s as both allowed and denied", c.method, c.path, names[id])
				}
			}
			if ok != want {
				t.Errorf("%s %s as %s: got allowed=%v (%s), want %v", c.method, c.path, names[id], ok, msg, want)
			}
			if !ok && msg == "" {
				t.Errorf("%s %s as %s: denied without message", c.method, c.path, names[id])
			}
		}
	}
}

func TestMiddlewareGuardsForbiddenAndPublicPaths(t *testing.T) {
	st := newAuthStore(t)
	_ = st.Update(func(d *store.Data) { d.Config.Auth.Secret = "test-secret-32" })
	s := New(st)
	guest := newTestUser("guest1", store.RoleGuest, false, false, "302")
	member := newTestUser("mem1", store.RoleMember, false, false, "302")
	if err := st.CreateUser(guest); err != nil {
		t.Fatal(err)
	}
	if err := st.CreateUser(member); err != nil {
		t.Fatal(err)
	}
	h := s.authMiddleware(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
	}))

	// guest: browsing allowed, playback forbidden
	req := httptest.NewRequest(http.MethodGet, "/api/library", nil)
	req.AddCookie(cookieFor(t, s, guest))
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("guest browse status=%d", rec.Code)
	}
	req = httptest.NewRequest(http.MethodGet, "/api/play/x/info", nil)
	req.AddCookie(cookieFor(t, s, guest))
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusForbidden {
		t.Fatalf("guest play info status=%d body=%s", rec.Code, rec.Body.String())
	}

	// member without relay: proxy forbidden
	req = httptest.NewRequest(http.MethodGet, "/api/play/x/proxy", nil)
	req.AddCookie(cookieFor(t, s, member))
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusForbidden {
		t.Fatalf("member proxy without relay status=%d", rec.Code)
	}
	if !strings.Contains(rec.Body.String(), "NAS 纯转发") {
		t.Fatalf("expected NAS relay hint, got %s", rec.Body.String())
	}

	// unauthenticated gets 401
	req = httptest.NewRequest(http.MethodGet, "/api/library", nil)
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusUnauthorized {
		t.Fatalf("anonymous status=%d", rec.Code)
	}

	// public paths pass through
	req = httptest.NewRequest(http.MethodGet, "/api/auth/status", nil)
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("public path status=%d", rec.Code)
	}

	// playback key on /api/play/ is treated as system identity
	req = httptest.NewRequest(http.MethodGet, "/api/play/x/stream?key=test-secret-32", nil)
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("key consumer status=%d body=%s", rec.Code, rec.Body.String())
	}
	// ... but the key does not unlock non-playback APIs
	req = httptest.NewRequest(http.MethodGet, "/api/accounts?key=test-secret-32", nil)
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusUnauthorized {
		t.Fatalf("key must not unlock accounts, status=%d", rec.Code)
	}
}

func TestAccountCRUDGuards(t *testing.T) {
	st := newAuthStore(t)
	_ = st.Update(func(d *store.Data) { d.Config.Auth.Secret = "test-secret-32" })
	s := New(st)
	admin := newTestUser("root", store.RoleAdmin, true, true, "302")
	if err := st.CreateUser(admin); err != nil {
		t.Fatal(err)
	}
	adminID := &authIdentity{User: admin}
	memID := &authIdentity{User: newTestUser("someone", store.RoleMember, false, false, "302")}

	// create member with add + relay + relay default mode
	body := `{"username":"bob","password":"pw-bob-1","role":"member","canAdd":true,"allowRelay":true,"playMode":"relay"}`
	rec := httptest.NewRecorder()
	s.handleAccountCreate(rec, withIdentity(httptest.NewRequest(http.MethodPost, "/api/accounts", strings.NewReader(body)), adminID))
	if rec.Code != http.StatusOK {
		t.Fatalf("create status=%d body=%s", rec.Code, rec.Body.String())
	}
	bob, _ := st.GetUserByName("bob")
	if bob == nil || !bob.CanAdd || !bob.AllowRelay || bob.PlayMode != "relay" || bob.Role != store.RoleMember {
		t.Fatalf("bob flags wrong: %+v", bob)
	}

	// duplicate username
	rec = httptest.NewRecorder()
	s.handleAccountCreate(rec, withIdentity(httptest.NewRequest(http.MethodPost, "/api/accounts", strings.NewReader(body)), adminID))
	if rec.Code != http.StatusConflict {
		t.Fatalf("duplicate username status=%d", rec.Code)
	}

	// non-admin cannot list or create
	rec = httptest.NewRecorder()
	s.handleAccountsList(rec, withIdentity(httptest.NewRequest(http.MethodGet, "/api/accounts", nil), memID))
	if rec.Code != http.StatusForbidden {
		t.Fatalf("member list accounts status=%d", rec.Code)
	}
	rec = httptest.NewRecorder()
	s.handleAccountCreate(rec, withIdentity(httptest.NewRequest(http.MethodPost, "/api/accounts", strings.NewReader(`{"username":"hack","password":"1234","role":"admin"}`)), memID))
	if rec.Code != http.StatusForbidden {
		t.Fatalf("member create account status=%d", rec.Code)
	}

	// demote bob to guest: perms must collapse, relay default reset to 302
	rec = httptest.NewRecorder()
	req := httptest.NewRequest(http.MethodPatch, "/api/accounts/"+bob.ID, strings.NewReader(`{"role":"guest"}`))
	req.SetPathValue("id", bob.ID)
	s.handleAccountUpdate(rec, withIdentity(req, adminID))
	if rec.Code != http.StatusOK {
		t.Fatalf("demote status=%d body=%s", rec.Code, rec.Body.String())
	}
	bob, _ = st.GetUser(bob.ID)
	if bob.Role != store.RoleGuest || bob.CanAdd || bob.AllowRelay || bob.PlayMode != "302" {
		t.Fatalf("guest perms not normalized: %+v", bob)
	}

	// password reset bumps token version and revokes existing cookie
	verBefore := bob.TokenVersion
	rec = httptest.NewRecorder()
	req = httptest.NewRequest(http.MethodPatch, "/api/accounts/"+bob.ID, strings.NewReader(`{"password":"newpw-bob"}`))
	req.SetPathValue("id", bob.ID)
	s.handleAccountUpdate(rec, withIdentity(req, adminID))
	if rec.Code != http.StatusOK {
		t.Fatalf("reset pw status=%d body=%s", rec.Code, rec.Body.String())
	}
	bob, _ = st.GetUser(bob.ID)
	if bob.TokenVersion != verBefore+1 {
		t.Fatalf("password reset should bump token version: %d -> %d", verBefore, bob.TokenVersion)
	}
	if !verifyUserPasswordOK("newpw-bob", bob) {
		t.Fatalf("new password does not verify")
	}

	// admin cannot disable / delete / demote itself when it is the last admin
	for _, tc := range []struct {
		name string
		run  func() *httptest.ResponseRecorder
	}{
		{"disable self", func() *httptest.ResponseRecorder {
			rec := httptest.NewRecorder()
			r := httptest.NewRequest(http.MethodPatch, "/api/accounts/"+admin.ID, strings.NewReader(`{"disabled":true}`))
			r.SetPathValue("id", admin.ID)
			s.handleAccountUpdate(rec, withIdentity(r, adminID))
			return rec
		}},
		{"delete self", func() *httptest.ResponseRecorder {
			rec := httptest.NewRecorder()
			r := httptest.NewRequest(http.MethodDelete, "/api/accounts/"+admin.ID, nil)
			r.SetPathValue("id", admin.ID)
			s.handleAccountDelete(rec, withIdentity(r, adminID))
			return rec
		}},
		{"demote last admin", func() *httptest.ResponseRecorder {
			rec := httptest.NewRecorder()
			r := httptest.NewRequest(http.MethodPatch, "/api/accounts/"+admin.ID, strings.NewReader(`{"role":"member"}`))
			r.SetPathValue("id", admin.ID)
			s.handleAccountUpdate(rec, withIdentity(r, adminID))
			return rec
		}},
	} {
		if rec := tc.run(); rec.Code != http.StatusBadRequest {
			t.Errorf("%s: status=%d body=%s", tc.name, rec.Code, rec.Body.String())
		}
	}
	// still one active admin
	if n, _ := st.CountActiveAdmins(); n != 1 {
		t.Fatalf("active admins = %d, want 1", n)
	}

	// delete bob works
	rec = httptest.NewRecorder()
	req = httptest.NewRequest(http.MethodDelete, "/api/accounts/"+bob.ID, nil)
	req.SetPathValue("id", bob.ID)
	s.handleAccountDelete(rec, withIdentity(req, adminID))
	if rec.Code != http.StatusOK {
		t.Fatalf("delete bob status=%d body=%s", rec.Code, rec.Body.String())
	}
	if u, _ := st.GetUser(bob.ID); u != nil {
		t.Fatalf("bob still exists after delete")
	}
}

func TestAuthPrefsAndPlayInfoRelay(t *testing.T) {
	st := newAuthStore(t)
	_ = st.Update(func(d *store.Data) { d.Config.Auth.Secret = "test-secret-32" })
	s := New(st)
	relayUser := newTestUser("relayman", store.RoleMember, false, true, "302")
	plain := newTestUser("plain", store.RoleMember, false, false, "302")
	if err := st.CreateUser(relayUser); err != nil {
		t.Fatal(err)
	}
	if err := st.CreateUser(plain); err != nil {
		t.Fatal(err)
	}

	// plain member cannot switch to relay
	req := httptest.NewRequest(http.MethodPost, "/api/auth/prefs", strings.NewReader(`{"playMode":"relay"}`))
	req.AddCookie(cookieFor(t, s, plain))
	rec := httptest.NewRecorder()
	s.handleAuthPrefs(rec, req)
	if rec.Code != http.StatusForbidden {
		t.Fatalf("plain member relay prefs status=%d body=%s", rec.Code, rec.Body.String())
	}

	// relay member can switch and gets relay playMode in view
	req = httptest.NewRequest(http.MethodPost, "/api/auth/prefs", strings.NewReader(`{"playMode":"relay"}`))
	req.AddCookie(cookieFor(t, s, relayUser))
	rec = httptest.NewRecorder()
	s.handleAuthPrefs(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("relay prefs status=%d body=%s", rec.Code, rec.Body.String())
	}
	var prefsResp struct {
		User authUserView `json:"user"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &prefsResp); err != nil {
		t.Fatal(err)
	}
	if prefsResp.User.PlayMode != "relay" || !prefsResp.User.CanRelay {
		t.Fatalf("prefs view wrong: %+v", prefsResp.User)
	}

	// play info: relay default mode yields proxy for relay member
	relayUser, _ = st.GetUser(relayUser.ID)
	plain, _ = st.GetUser(plain.ID)
	item := store.LibItem{ID: "m1", PickCode: "pc-1", Title: "测试", FileName: "a.mkv"}
	_ = st.Update(func(d *store.Data) { d.Library = []store.LibItem{item} })

	req = withIdentity(httptest.NewRequest(http.MethodGet, "http://nas.local/api/play/m1/info", nil), &authIdentity{User: relayUser})
	req.SetPathValue("id", "m1")
	rec = httptest.NewRecorder()
	s.handlePlayInfo(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("relay play info status=%d body=%s", rec.Code, rec.Body.String())
	}
	var infoResp map[string]any
	if err := json.Unmarshal(rec.Body.Bytes(), &infoResp); err != nil {
		t.Fatal(err)
	}
	if infoResp["canRelay"] != true || infoResp["playMode"] != "relay" || infoResp["mode"] != "proxy" {
		t.Fatalf("relay member should default to proxy: %v", infoResp)
	}
	if ext, _ := infoResp["externalDirectUrl"].(string); ext != "" {
		t.Fatalf("non-admin must not receive externalDirectUrl with key, got %q", ext)
	}

	// play info: plain member is 302 only, no auto fallback, no key url
	req = withIdentity(httptest.NewRequest(http.MethodGet, "http://nas.local/api/play/m1/info", nil), &authIdentity{User: plain})
	req.SetPathValue("id", "m1")
	rec = httptest.NewRecorder()
	s.handlePlayInfo(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("plain play info status=%d body=%s", rec.Code, rec.Body.String())
	}
	infoResp = nil
	if err := json.Unmarshal(rec.Body.Bytes(), &infoResp); err != nil {
		t.Fatal(err)
	}
	if infoResp["canRelay"] != false || infoResp["playMode"] != "302" {
		t.Fatalf("plain member flags wrong: %v", infoResp)
	}
	if infoResp["autoFallback"] != false {
		t.Fatalf("plain member must not auto fallback to relay: %v", infoResp)
	}
	if ext, _ := infoResp["externalDirectUrl"].(string); ext != "" {
		t.Fatalf("plain member must not receive externalDirectUrl, got %q", ext)
	}
}

func TestBootstrapRedactsCredentialsForNonAdmin(t *testing.T) {
	st := newAuthStore(t)
	_ = st.Update(func(d *store.Data) {
		d.Config.Auth.Secret = "test-secret-32"
		d.Config.TMDB.APIKey = "tmdb-key"
		d.Config.Pan115.Cookie = "UID=u; CID=c; SEID=s"
		d.Config.JYing.Username = "jy-user"
		d.Config.JYing.Password = "jy-pass"
		d.Config.AutoPlan.Enabled = true
	})
	s := New(st)

	adminReq := withIdentity(httptest.NewRequest(http.MethodGet, "/api/bootstrap", nil), &authIdentity{User: &store.User{Role: store.RoleAdmin}})
	rec := httptest.NewRecorder()
	s.handleBootstrap(rec, adminReq)
	var adminResp map[string]any
	_ = json.Unmarshal(rec.Body.Bytes(), &adminResp)
	if adminResp["tmdb"].(map[string]any)["apiKey"] != "tmdb-key" {
		t.Fatalf("admin bootstrap lost tmdb key")
	}

	guestReq := withIdentity(httptest.NewRequest(http.MethodGet, "/api/bootstrap", nil), &authIdentity{User: &store.User{Role: store.RoleGuest}})
	rec = httptest.NewRecorder()
	s.handleBootstrap(rec, guestReq)
	var guestResp map[string]any
	_ = json.Unmarshal(rec.Body.Bytes(), &guestResp)
	if guestResp["tmdb"].(map[string]any)["apiKey"] != "" {
		t.Fatalf("guest bootstrap leaked tmdb key")
	}
	if guestResp["pan115"].(map[string]any)["cookie"] != "" {
		t.Fatalf("guest bootstrap leaked 115 cookie")
	}
	if guestResp["jying"].(map[string]any)["username"] != "" {
		t.Fatalf("guest bootstrap leaked jying username")
	}
	if guestResp["autoPlan"].(map[string]any)["enabled"] == true {
		t.Fatalf("guest bootstrap leaked autoplan config")
	}
	raw := rec.Body.String()
	if strings.Contains(raw, "tmdb-key") || strings.Contains(raw, "UID=u") || strings.Contains(raw, "jy-pass") {
		t.Fatalf("guest bootstrap body contains secrets: %s", raw)
	}
}
