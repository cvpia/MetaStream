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

func newTestUser(name, role string, canAdd, allow302, relay bool, mode string) *store.User {
	salt := store.RandomHex(16)
	u := &store.User{
		ID: store.RandomHex(8), Username: name, Salt: salt,
		PasswordHash: hashPasswordStrong("pass1234", salt),
		Role:         role, PlayMode: mode, TokenVersion: 1, CreatedAt: time.Now(),
	}
	applyRolePerms(u, canAdd, relay, allow302)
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
	u := newTestUser("alice", store.RoleMember, true, true, false, "302")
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
	admin := &authIdentity{User: &store.User{Role: store.RoleAdmin, CanAdd: true, Allow302: true, AllowRelay: true}}
	memberBrowse := &authIdentity{User: &store.User{Role: store.RoleMember}}
	memberDirect := &authIdentity{User: &store.User{Role: store.RoleMember, Allow302: true}}
	memberAdd := &authIdentity{User: &store.User{Role: store.RoleMember, CanAdd: true, Allow302: true}}
	memberRelay := &authIdentity{User: &store.User{Role: store.RoleMember, AllowRelay: true, PlayMode: "relay"}}
	guest := &authIdentity{User: &store.User{Role: store.RoleGuest}}

	type tc struct {
		method  string
		path    string
		allowed []*authIdentity
		denied  []*authIdentity
	}
	all := []*authIdentity{admin, memberBrowse, memberDirect, memberAdd, memberRelay, guest}
	except := func(allow ...*authIdentity) ([]*authIdentity, []*authIdentity) {
		ok := map[*authIdentity]bool{}
		for _, a := range allow {
			ok[a] = true
		}
		var yes, no []*authIdentity
		for _, a := range all {
			if ok[a] {
				yes = append(yes, a)
			} else {
				no = append(no, a)
			}
		}
		return yes, no
	}
	browseOk, browseNo := except(admin, memberBrowse, memberDirect, memberAdd, memberRelay, guest)
	pwOk, pwNo := browseOk, browseNo
	directOk, directNo := except(admin, memberDirect, memberAdd)
	relayOk, relayNo := except(admin, memberRelay)
	playOk, playNo := except(admin, memberDirect, memberAdd, memberRelay)
	addOk, addNo := except(admin, memberAdd)
	adminOk, adminNo := except(admin)
	cases := []tc{
		{http.MethodGet, "/api/bootstrap", browseOk, browseNo},
		{http.MethodGet, "/api/library", browseOk, browseNo},
		{http.MethodGet, "/api/library/abc/versions", browseOk, browseNo},
		{http.MethodGet, "/api/discover", browseOk, browseNo},
		{http.MethodPost, "/api/auth/password", pwOk, pwNo},
		{http.MethodPost, "/api/auth/prefs", adminOk, adminNo},
		{http.MethodGet, "/api/accounts", adminOk, adminNo},
		{http.MethodPost, "/api/accounts", adminOk, adminNo},
		{http.MethodGet, "/api/settings", adminOk, adminNo},
		{http.MethodPost, "/api/settings/tmdb", adminOk, adminNo},
		{http.MethodGet, "/api/play/abc/info", playOk, playNo},
		{http.MethodGet, "/api/play/abc/direct", directOk, directNo},
		{http.MethodGet, "/api/play/abc/proxy", relayOk, relayNo},
		{http.MethodGet, "/api/play/abc/stream", relayOk, relayNo},
		{http.MethodGet, "/api/play/abc/subtitles/search", playOk, playNo},
		{http.MethodPost, "/api/subtitles/download", playOk, playNo},
		{http.MethodPost, "/api/library/abc/progress", playOk, playNo},
		{http.MethodPost, "/api/resources/find", addOk, addNo},
		{http.MethodPost, "/api/resources/link", addOk, addNo},
		{http.MethodPost, "/api/transfer", addOk, addNo},
		{http.MethodPost, "/api/offline/push", addOk, addNo},
		{http.MethodPost, "/api/library/delete", adminOk, adminNo},
		{http.MethodPost, "/api/autoplan/save", adminOk, adminNo},
	}
	names := map[*authIdentity]string{admin: "admin", memberBrowse: "member-browse", memberDirect: "member+302", memberAdd: "member+add", memberRelay: "member+relay", guest: "guest"}
	for _, c := range cases {
		for _, id := range all {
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
	guest := newTestUser("guest1", store.RoleGuest, false, false, false, "302")
	member := newTestUser("mem1", store.RoleMember, false, true, false, "302")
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
	admin := newTestUser("root", store.RoleAdmin, true, true, true, "302")
	if err := st.CreateUser(admin); err != nil {
		t.Fatal(err)
	}
	adminID := &authIdentity{User: admin}
	memID := &authIdentity{User: newTestUser("someone", store.RoleMember, false, false, true, "302")}

	// create member with add + relay + relay default mode
	body := `{"username":"bob","password":"pw-bob-1","role":"member","canAdd":true,"allowRelay":true,"playMode":"relay","expireAt":"2030-01-01"}`
	rec := httptest.NewRecorder()
	s.handleAccountCreate(rec, withIdentity(httptest.NewRequest(http.MethodPost, "/api/accounts", strings.NewReader(body)), adminID))
	if rec.Code != http.StatusOK {
		t.Fatalf("create status=%d body=%s", rec.Code, rec.Body.String())
	}
	bob, _ := st.GetUserByName("bob")
	if bob == nil || !bob.CanAdd || !bob.AllowRelay || bob.PlayMode != "relay" || bob.Role != store.RoleMember || bob.ExpireAt.IsZero() {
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
	if bob.Role != store.RoleGuest || bob.CanAdd || bob.AllowRelay || bob.Allow302 || bob.PlayMode != "302" {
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
	if n, _ := st.CountActiveAdmins(time.Now()); n != 1 {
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
	relayUser := newTestUser("relayman", store.RoleMember, false, false, true, "302")
	plain := newTestUser("plain", store.RoleMember, false, true, false, "302")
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

	// relay member cannot pick a personal playback mode (admin assigns it)
	req = httptest.NewRequest(http.MethodPost, "/api/auth/prefs", strings.NewReader(`{"playMode":"relay"}`))
	req.AddCookie(cookieFor(t, s, relayUser))
	rec = httptest.NewRecorder()
	s.handleAuthPrefs(rec, req)
	if rec.Code != http.StatusForbidden {
		t.Fatalf("member prefs status=%d body=%s", rec.Code, rec.Body.String())
	}

	// admin can still switch their own default mode
	adminUser := newTestUser("root2", store.RoleAdmin, true, true, true, "302")
	if err := st.CreateUser(adminUser); err != nil {
		t.Fatal(err)
	}
	req = httptest.NewRequest(http.MethodPost, "/api/auth/prefs", strings.NewReader(`{"playMode":"relay"}`))
	req.AddCookie(cookieFor(t, s, adminUser))
	rec = httptest.NewRecorder()
	s.handleAuthPrefs(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("admin prefs status=%d body=%s", rec.Code, rec.Body.String())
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

func TestExpiredAccountBlockedFromLoginAndSessions(t *testing.T) {
	st := newAuthStore(t)
	_ = st.Update(func(d *store.Data) { d.Config.Auth.Secret = "test-secret-32" })
	s := New(st)
	u := newTestUser("expired", store.RoleMember, true, true, true, "302")
	u.ExpireAt = time.Now().Add(-time.Hour)
	if err := st.CreateUser(u); err != nil {
		t.Fatal(err)
	}
	// 到期后已有会话立即失效
	req := httptest.NewRequest(http.MethodGet, "/api/library", nil)
	req.AddCookie(cookieFor(t, s, u))
	if id := s.sessionIdentity(req); id != nil {
		t.Fatalf("expired account session should be rejected, got %+v", id)
	}
	// 到期后禁止登录（密码正确也不行）
	body := `{"username":"expired","password":"pass1234"}`
	lreq := httptest.NewRequest(http.MethodPost, "/api/auth/login", strings.NewReader(body))
	lreq.Header.Set("X-Forwarded-For", "10.0.0.99")
	rec := httptest.NewRecorder()
	s.handleAuthLogin(rec, lreq)
	if rec.Code != http.StatusForbidden || !strings.Contains(rec.Body.String(), "到期") {
		t.Fatalf("expired login status=%d body=%s", rec.Code, rec.Body.String())
	}
}

func TestMetaNeededRefetchesMissingPoster(t *testing.T) {
	complete := store.LibItem{
		Title: "狗阵", Year: 2024, Category: "电影", OriginalLanguage: "zh",
		Genres: []string{"剧情"}, Poster: "/api/img?p=x", Backdrop: "/api/img?p=y",
		MetaAt: time.Now(),
	}
	if metaNeeded(complete) {
		t.Fatal("complete item with poster should not need metadata")
	}
	noPoster := complete
	noPoster.Poster = ""
	noPoster.MetaAt = time.Time{}
	if !metaNeeded(noPoster) {
		t.Fatal("item missing poster should be refetched even when metadata is complete")
	}
	recentFail := noPoster
	recentFail.MetaAt = time.Now()
	if metaNeeded(recentFail) {
		t.Fatal("missing-poster retry should respect the 24h cooldown")
	}
	oldFail := noPoster
	oldFail.MetaAt = time.Now().Add(-25 * time.Hour)
	if !metaNeeded(oldFail) {
		t.Fatal("missing poster should be retried after the 24h cooldown")
	}
}

func TestAuthStatusExposesThemeAndAccountRequiresExpiry(t *testing.T) {
	st := newAuthStore(t)
	_ = st.Update(func(d *store.Data) {
		d.Config.UI.Theme = "light"
		d.Config.UI.Accent = "#4c6ef5"
		d.Config.Auth.Secret = "test-secret-32"
	})
	s := New(st)
	rec := httptest.NewRecorder()
	s.handleAuthStatus(rec, httptest.NewRequest(http.MethodGet, "/api/auth/status", nil))
	var stResp struct {
		UI store.UI `json:"ui"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &stResp); err != nil {
		t.Fatal(err)
	}
	if stResp.UI.Theme != "light" || stResp.UI.Accent != "#4c6ef5" {
		t.Fatalf("auth status should carry public theme for login screen: %+v", stResp.UI)
	}

	admin := newTestUser("root", store.RoleAdmin, true, true, true, "302")
	if err := st.CreateUser(admin); err != nil {
		t.Fatal(err)
	}
	adminID := &authIdentity{User: admin}
	for _, body := range []string{
		`{"username":"noexp","password":"pw-1234","role":"member","allow302":true}`,
		`{"username":"pasexp","password":"pw-1234","role":"member","allow302":true,"expireAt":"2020-01-01"}`,
	} {
		rec = httptest.NewRecorder()
		s.handleAccountCreate(rec, withIdentity(httptest.NewRequest(http.MethodPost, "/api/accounts", strings.NewReader(body)), adminID))
		if rec.Code != http.StatusBadRequest {
			t.Fatalf("create without valid expiry status=%d body=%s", rec.Code, rec.Body.String())
		}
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

func TestAdminAccountsNeverExpire(t *testing.T) {
	st := newAuthStore(t)
	_ = st.Update(func(d *store.Data) { d.Config.Auth.Secret = "test-secret-32" })
	s := New(st)
	admin := newTestUser("root", store.RoleAdmin, true, true, true, "302")
	admin.ExpireAt = time.Now().Add(-time.Hour) // 历史数据里的到期时间对管理员无效
	if err := st.CreateUser(admin); err != nil {
		t.Fatal(err)
	}
	if !admin.ExpireAt.IsZero() || admin.Expired(time.Now()) {
		t.Fatalf("admin must never expire, got expireAt=%v", admin.ExpireAt)
	}
	// 管理员会话永远有效
	req := httptest.NewRequest(http.MethodGet, "/api/library", nil)
	req.AddCookie(cookieFor(t, s, admin))
	if id := s.sessionIdentity(req); id == nil || !id.IsAdmin() {
		t.Fatalf("admin session should remain valid, got %+v", id)
	}
	// 过期时间在过去的成员仍然被拒绝
	mem := newTestUser("oldmem", store.RoleMember, true, true, true, "302")
	mem.ExpireAt = time.Now().Add(-time.Hour)
	if err := st.CreateUser(mem); err != nil {
		t.Fatal(err)
	}
	if id := s.sessionIdentity(reqWithCookie(t, s, mem)); id != nil {
		t.Fatalf("expired member session must be rejected")
	}

	adminID := &authIdentity{User: admin}
	// 创建管理员无需到期时间
	rec := httptest.NewRecorder()
	s.handleAccountCreate(rec, withIdentity(httptest.NewRequest(http.MethodPost, "/api/accounts", strings.NewReader(`{"username":"root2","password":"pw-1234","role":"admin"}`)), adminID))
	if rec.Code != http.StatusOK {
		t.Fatalf("create admin without expiry status=%d body=%s", rec.Code, rec.Body.String())
	}
	root2, _ := st.GetUserByName("root2")
	if root2 == nil || !root2.ExpireAt.IsZero() || root2.Role != store.RoleAdmin {
		t.Fatalf("admin should be created without expiry: %+v", root2)
	}
	// 创建管理员时即使传了到期时间也会被忽略
	rec = httptest.NewRecorder()
	s.handleAccountCreate(rec, withIdentity(httptest.NewRequest(http.MethodPost, "/api/accounts", strings.NewReader(`{"username":"root3","password":"pw-1234","role":"admin","expireAt":"2030-01-01"}`)), adminID))
	if rec.Code != http.StatusOK {
		t.Fatalf("create admin with expiry status=%d body=%s", rec.Code, rec.Body.String())
	}
	root3, _ := st.GetUserByName("root3")
	if root3 == nil || !root3.ExpireAt.IsZero() {
		t.Fatalf("admin expiry must be ignored: %+v", root3)
	}

	// 成员：必须设置到期时间（回归）
	rec = httptest.NewRecorder()
	s.handleAccountCreate(rec, withIdentity(httptest.NewRequest(http.MethodPost, "/api/accounts", strings.NewReader(`{"username":"mem2","password":"pw-1234","role":"member"}`)), adminID))
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("member without expiry must be rejected: %d", rec.Code)
	}
	// 创建成员并升级为管理员：到期时间被清空
	rec = httptest.NewRecorder()
	s.handleAccountCreate(rec, withIdentity(httptest.NewRequest(http.MethodPost, "/api/accounts", strings.NewReader(`{"username":"mem3","password":"pw-1234","role":"member","expireAt":"2030-01-01"}`)), adminID))
	if rec.Code != http.StatusOK {
		t.Fatalf("create member status=%d body=%s", rec.Code, rec.Body.String())
	}
	mem3, _ := st.GetUserByName("mem3")
	if mem3 == nil || mem3.ExpireAt.IsZero() {
		t.Fatalf("member should carry expiry: %+v", mem3)
	}
	rec = httptest.NewRecorder()
	r := httptest.NewRequest(http.MethodPatch, "/api/accounts/"+mem3.ID, strings.NewReader(`{"role":"admin"}`))
	r.SetPathValue("id", mem3.ID)
	s.handleAccountUpdate(rec, withIdentity(r, adminID))
	if rec.Code != http.StatusOK {
		t.Fatalf("promote member status=%d body=%s", rec.Code, rec.Body.String())
	}
	mem3, _ = st.GetUser(mem3.ID)
	if mem3.Role != store.RoleAdmin || !mem3.ExpireAt.IsZero() {
		t.Fatalf("promoted admin should have no expiry: %+v", mem3)
	}
	// 管理员降级为成员：必须补设到期时间，否则拒绝
	rec = httptest.NewRecorder()
	r = httptest.NewRequest(http.MethodPatch, "/api/accounts/"+mem3.ID, strings.NewReader(`{"role":"member"}`))
	r.SetPathValue("id", mem3.ID)
	s.handleAccountUpdate(rec, withIdentity(r, adminID))
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("demote admin without expiry should fail: %d %s", rec.Code, rec.Body.String())
	}
	rec = httptest.NewRecorder()
	r = httptest.NewRequest(http.MethodPatch, "/api/accounts/"+mem3.ID, strings.NewReader(`{"role":"member","expireAt":"2031-01-01"}`))
	r.SetPathValue("id", mem3.ID)
	s.handleAccountUpdate(rec, withIdentity(r, adminID))
	if rec.Code != http.StatusOK {
		t.Fatalf("demote admin with expiry status=%d body=%s", rec.Code, rec.Body.String())
	}
	mem3, _ = st.GetUser(mem3.ID)
	if mem3.Role != store.RoleMember || mem3.ExpireAt.IsZero() {
		t.Fatalf("demoted member should carry expiry: %+v", mem3)
	}
}

func reqWithCookie(t *testing.T, s *Server, u *store.User) *http.Request {
	t.Helper()
	req := httptest.NewRequest(http.MethodGet, "/api/library", nil)
	req.AddCookie(cookieFor(t, s, u))
	return req
}

func TestAuthorizePlayHeadAndISORaw(t *testing.T) {
	relay := &authIdentity{User: newTestUser("relayuser", store.RoleMember, false, false, true, "relay")}
	directOnly := &authIdentity{User: newTestUser("directuser", store.RoleMember, false, true, false, "302")}
	for _, tc := range []struct {
		method string
		path   string
		id     *authIdentity
		want   bool
	}{
		{http.MethodHead, "/api/play/x/proxy", relay, true},
		{http.MethodHead, "/api/play/x/stream", relay, true},
		{http.MethodGet, "/api/play/x/iso/raw", relay, true},
		{http.MethodHead, "/api/play/x/iso/raw", relay, true},
		{http.MethodGet, "/api/play/x/iso/raw", directOnly, false},
		{http.MethodPost, "/api/play/x/iso/cancel", relay, true},
	} {
		req := httptest.NewRequest(tc.method, tc.path, nil)
		ok, msg := authorizeAPI(req, tc.id)
		if ok != tc.want {
			t.Fatalf("%s %s: ok=%v want %v (%s)", tc.method, tc.path, ok, tc.want, msg)
		}
	}
}
