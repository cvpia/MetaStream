package server

import (
	"context"
	"crypto/hmac"
	"crypto/pbkdf2"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"fmt"
	"net"
	"net/http"
	"os"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"meta/internal/store"
)

const (
	sessionCookieName  = "ms_session"
	sessionTTL         = 30 * 24 * time.Hour
	passwordIterations = 120000
)

type loginFail struct {
	count     int
	level     int       // number of lockouts already served in this window
	until     time.Time // blocked until
	windowEnd time.Time // failure counting window
}

var (
	loginMu    sync.Mutex
	loginFails = map[string]*loginFail{}
	setupMu    sync.Mutex
	userNameRe = regexp.MustCompile(`^[\p{L}\p{N}_.\-]{2,32}$`)
)

type authCtxKey struct{}

// authIdentity is attached to every authenticated request.
type authIdentity struct {
	User      *store.User
	System    bool // STRM / Emby ?key= consumer: full internal access
	ViaLegacy bool // pre-multi-account cookie, treated as admin
}

func (a *authIdentity) IsAdmin() bool {
	if a == nil {
		return false
	}
	if a.System {
		return true
	}
	return a.User != nil && a.User.Role == store.RoleAdmin
}

// CanDirect reports whether the identity may use 115 CDN 302 direct playback.
// Members need the explicit allow302 grant from an admin.
func (a *authIdentity) CanDirect() bool {
	if a == nil {
		return false
	}
	if a.IsAdmin() {
		return true
	}
	return a.User != nil && a.User.Role == store.RoleMember && a.User.Allow302
}

// CanPlay reports whether the identity may play at all: a member needs at
// least one of the playback grants (302 direct or NAS relay).
func (a *authIdentity) CanPlay() bool {
	if a == nil {
		return false
	}
	return a.IsAdmin() || a.CanDirect() || a.CanRelay()
}

func (a *authIdentity) CanAdd() bool {
	if a == nil {
		return false
	}
	if a.IsAdmin() {
		return true
	}
	return a.User != nil && a.User.Role == store.RoleMember && a.User.CanAdd
}

func (a *authIdentity) CanRelay() bool {
	if a == nil {
		return false
	}
	if a.IsAdmin() {
		return true
	}
	return a.User != nil && a.User.Role == store.RoleMember && a.User.AllowRelay
}

func (a *authIdentity) PlayMode() string {
	if a == nil {
		return "302"
	}
	if a.System {
		return "302"
	}
	canDirect, canRelay := a.CanDirect(), a.CanRelay()
	if a.IsAdmin() && a.User != nil {
		// Admin may pick either mode freely.
		if a.User.PlayMode == "relay" {
			return "relay"
		}
		return "302"
	}
	if canRelay && !canDirect {
		return "relay"
	}
	if canDirect && !canRelay {
		return "302"
	}
	if canRelay && canDirect && a.User != nil && a.User.PlayMode == "relay" {
		return "relay"
	}
	return "302"
}

// Legacy hash kept for migrated single-password installs.
func hashPassword(password, salt string) string {
	h := sha256.Sum256([]byte(salt + "\x00" + password))
	return hex.EncodeToString(h[:])
}

// hashPasswordStrong derives a PBKDF2-HMAC-SHA256 hash for new passwords.
func hashPasswordStrong(password, salt string) string {
	key, err := pbkdf2.Key(sha256.New, password, []byte(salt), passwordIterations, 32)
	if err != nil {
		return ""
	}
	return "pbkdf2$" + hex.EncodeToString(key)
}

// verifyUserPassword checks a password against the stored hash, supporting
// both PBKDF2 and legacy salted SHA-256 hashes. It reports whether a legacy
// hash should be upgraded after a successful login.
func verifyUserPassword(password string, u *store.User) (ok bool, legacy bool) {
	if u == nil || u.PasswordHash == "" {
		return false, false
	}
	if strings.HasPrefix(u.PasswordHash, "pbkdf2$") {
		want := hashPasswordStrong(password, u.Salt)
		if want == "" {
			return false, false
		}
		return subtle.ConstantTimeCompare([]byte(want), []byte(u.PasswordHash)) == 1, false
	}
	got := hashPassword(password, u.Salt)
	return subtle.ConstantTimeCompare([]byte(got), []byte(u.PasswordHash)) == 1, true
}

func signSession(secret, payload string) string {
	mac := hmac.New(sha256.New, []byte(secret))
	mac.Write([]byte(payload))
	return hex.EncodeToString(mac.Sum(nil))
}

func (s *Server) authConfigured() bool {
	// Legacy installs are migrated to an admin account on startup; once any
	// account exists the instance is configured.
	n, err := s.st.CountUsers()
	if err == nil && n > 0 {
		return true
	}
	a := s.cfg().Auth
	return a.PasswordHash != "" && a.Secret != ""
}

// ensureAdminAccount migrates the pre-account-system access password into an
// "admin" account and makes sure a session signing secret exists.
func (s *Server) ensureAdminAccount() {
	snap := s.st.Snapshot()
	a := snap.Config.Auth
	n, err := s.st.CountUsers()
	if err != nil {
		return
	}
	if n == 0 && a.PasswordHash != "" {
		salt := a.Salt
		if salt == "" {
			salt = store.RandomHex(16)
		}
		secret := a.Secret
		if secret == "" {
			secret = store.RandomHex(32)
		}
		u := &store.User{
			ID:           store.RandomHex(8),
			Username:     "admin",
			PasswordHash: a.PasswordHash,
			Salt:         salt,
			Role:         store.RoleAdmin,
			CanAdd:       true,
			Allow302:     true,
			AllowRelay:   true,
			PlayMode:     "302",
			TokenVersion: 1,
			CreatedAt:    time.Now(),
		}
		if cerr := s.st.CreateUser(u); cerr == nil {
			if secret != a.Secret {
				_ = s.st.Update(func(d *store.Data) { d.Config.Auth.Secret = secret })
			}
			s.log().Info("audit", "已将旧访问密码迁移为管理员账号", map[string]any{"username": "admin"})
		}
		return
	}
	if n > 0 && a.Secret == "" {
		_ = s.st.Update(func(d *store.Data) { d.Config.Auth.Secret = store.RandomHex(32) })
	}
}

func (s *Server) issueSessionCookie(w http.ResponseWriter, u *store.User) {
	secret := s.cfg().Auth.Secret
	if u == nil || secret == "" {
		return
	}
	exp := time.Now().Add(sessionTTL).Unix()
	payload := fmt.Sprintf("v2.%s.%d.%d", u.ID, exp, u.TokenVersion)
	http.SetCookie(w, &http.Cookie{
		Name:     sessionCookieName,
		Value:    payload + "." + signSession(secret, payload),
		Path:     "/",
		HttpOnly: true,
		SameSite: http.SameSiteLaxMode,
		Expires:  time.Unix(exp, 0),
		MaxAge:   int(sessionTTL.Seconds()),
	})
}

func clearSessionCookie(w http.ResponseWriter) {
	http.SetCookie(w, &http.Cookie{
		Name:     sessionCookieName,
		Value:    "",
		Path:     "/",
		HttpOnly: true,
		SameSite: http.SameSiteLaxMode,
		MaxAge:   -1,
	})
}

// sessionIdentity validates the session cookie. New cookies embed user ID,
// expiry and token version; legacy cookies (only expiry + signature) map to
// the first enabled admin so already logged-in devices keep working.
func (s *Server) sessionIdentity(r *http.Request) *authIdentity {
	a := s.cfg().Auth
	if a.Secret == "" {
		return nil
	}
	c, err := r.Cookie(sessionCookieName)
	if err != nil || c.Value == "" {
		return nil
	}
	parts := strings.Split(c.Value, ".")
	now := time.Now().Unix()
	if len(parts) == 5 && parts[0] == "v2" {
		uid, expS, verS := parts[1], parts[2], parts[3]
		sig := parts[4]
		payload := strings.Join(parts[:4], ".")
		want := signSession(a.Secret, payload)
		if subtle.ConstantTimeCompare([]byte(sig), []byte(want)) != 1 {
			return nil
		}
		exp, err := strconv.ParseInt(expS, 10, 64)
		if err != nil || now > exp {
			return nil
		}
		ver, err := strconv.Atoi(verS)
		if err != nil {
			return nil
		}
		u, err := s.st.GetUser(uid)
		if err != nil || u == nil || u.Disabled || u.TokenVersion != ver || u.Expired(time.Now()) {
			return nil
		}
		return &authIdentity{User: u}
	}
	if len(parts) == 2 {
		exp, err := strconv.ParseInt(parts[0], 10, 64)
		if err != nil || now > exp {
			return nil
		}
		want := signSession(a.Secret, parts[0])
		if subtle.ConstantTimeCompare([]byte(parts[1]), []byte(want)) != 1 {
			return nil
		}
		u, err := s.st.GetAdminUser()
		if err != nil || u == nil || u.Expired(time.Now()) {
			return nil
		}
		return &authIdentity{User: u, ViaLegacy: true}
	}
	return nil
}

func (s *Server) validSession(r *http.Request) bool {
	return s.sessionIdentity(r) != nil
}

func (s *Server) srvAuthSecretKeyValid(r *http.Request) bool {
	a := s.cfg().Auth
	key := r.URL.Query().Get("key")
	return a.Secret != "" && key != "" && subtle.ConstantTimeCompare([]byte(key), []byte(a.Secret)) == 1
}

// currentIdentity returns the request identity, falling back to a full-access
// system identity when called outside the auth middleware (unit tests/public
// helpers). The middleware guarantees every protected route is authenticated.
func (s *Server) currentIdentity(r *http.Request) *authIdentity {
	if id, ok := r.Context().Value(authCtxKey{}).(*authIdentity); ok && id != nil {
		return id
	}
	return &authIdentity{System: true}
}

var (
	trustedProxyOnce sync.Once
	trustedProxyNets []*net.IPNet
)

// isTrustedProxyIP reports whether an address may supply X-Forwarded-For.
// Loopback is always trusted; extra proxies can be configured with
// MS_TRUSTED_PROXIES (comma-separated IPs or CIDRs).
func isTrustedProxyIP(s string) bool {
	ip := net.ParseIP(strings.TrimSpace(s))
	if ip == nil {
		return false
	}
	if ip.IsLoopback() {
		return true
	}
	trustedProxyOnce.Do(func() {
		for _, part := range strings.Split(os.Getenv("MS_TRUSTED_PROXIES"), ",") {
			part = strings.TrimSpace(part)
			if part == "" {
				continue
			}
			if !strings.Contains(part, "/") {
				if p := net.ParseIP(part); p != nil {
					bits := 128
					if p.To4() != nil {
						bits = 32
					}
					part = fmt.Sprintf("%s/%d", part, bits)
				}
			}
			if _, n, err := net.ParseCIDR(part); err == nil {
				trustedProxyNets = append(trustedProxyNets, n)
			}
		}
	})
	for _, n := range trustedProxyNets {
		if n.Contains(ip) {
			return true
		}
	}
	return false
}

func clientIP(r *http.Request) string {
	host := r.RemoteAddr
	if h, _, err := net.SplitHostPort(r.RemoteAddr); err == nil {
		host = h
	}
	// Only honour X-Forwarded-For when the direct peer is a trusted proxy;
	// otherwise any LAN client could spoof a fresh IP per request and bypass
	// the login limiter. Walk right-to-left to skip proxy hops.
	if xff := r.Header.Get("X-Forwarded-For"); xff != "" && isTrustedProxyIP(host) {
		parts := strings.Split(xff, ",")
		for i := len(parts) - 1; i >= 0; i-- {
			ip := strings.TrimSpace(parts[i])
			if ip == "" {
				continue
			}
			if i == 0 || !isTrustedProxyIP(ip) {
				return ip
			}
		}
	}
	return host
}

func loginBlocked(ip string) int {
	loginMu.Lock()
	defer loginMu.Unlock()
	f := loginFails[ip]
	if f == nil || !time.Now().Before(f.until) {
		return 0
	}
	secs := int(time.Until(f.until).Seconds())
	if secs < 1 {
		secs = 1
	}
	return secs
}

func recordLoginFail(ip string) {
	loginMu.Lock()
	defer loginMu.Unlock()
	now := time.Now()
	f := loginFails[ip]
	if f == nil || (!f.until.IsZero() && now.After(f.until)) || now.After(f.windowEnd) {
		level := 0
		if f != nil && now.Before(f.windowEnd) {
			// within the same window: keep the escalation level
			level = f.level
		}
		f = &loginFail{level: level, windowEnd: now.Add(10 * time.Minute)}
		loginFails[ip] = f
	}
	f.count++
	if f.count >= 5 {
		// Escalating lockout: 30s → 2min → 10min → 30min, capping at 30min.
		locks := []time.Duration{30 * time.Second, 2 * time.Minute, 10 * time.Minute, 30 * time.Minute}
		idx := f.level
		if idx >= len(locks) {
			idx = len(locks) - 1
		}
		f.until = now.Add(locks[idx])
		f.level++
		f.count = 0
		// Keep the escalation window alive while repeated lockouts happen.
		f.windowEnd = now.Add(10 * time.Minute)
	}
}

func clearLoginFails(ip string) {
	loginMu.Lock()
	delete(loginFails, ip)
	loginMu.Unlock()
}

// pruneLoginFails drops stale rate-limit entries so the map cannot grow without
// bound over long uptimes.
func pruneLoginFails(now time.Time) {
	loginMu.Lock()
	defer loginMu.Unlock()
	for ip, f := range loginFails {
		if now.After(f.until) && now.After(f.windowEnd) {
			delete(loginFails, ip)
		}
	}
}

func isPublicPath(p string) bool {
	switch p {
	case "/", "/index.html", "/style.css", "/app.js", "/favicon.ico",
		"/api/auth/status", "/api/auth/setup", "/api/auth/login", "/api/auth/logout",
		"/api/auth/qr/start", "/api/auth/qr/status", "/api/auth/qr/claim":
		return true
	}
	return false
}

// authorizeAPI enforces the role / permission matrix for every protected API
// request. Admin and internal key consumers pass; members get browsing,
// playback (302 direct; relay only with explicit grant), progress updates,
// subtitles and optional resource adding; guests may only browse.
func authorizeAPI(r *http.Request, id *authIdentity) (bool, string) {
	if id == nil {
		return true, ""
	}
	if id.System || id.IsAdmin() {
		return true, ""
	}
	p := r.URL.Path
	m := r.Method
	seg := strings.Split(strings.Trim(p, "/"), "/")

	if m == http.MethodPost && (p == "/api/auth/password" || p == "/api/auth/qr/approve") {
		return true, ""
	}
	if m == http.MethodGet {
		switch p {
		case "/api/bootstrap", "/api/meta", "/api/img", "/api/discover", "/api/detail", "/api/search",
			"/api/library", "/api/library/status", "/api/library/continue", "/api/ui/background", "/api/about",
			"/api/requests", "/api/subscriptions", "/api/history", "/api/stats":
			return true, ""
		}
		if len(seg) == 4 && seg[0] == "api" && seg[1] == "library" && seg[3] == "versions" {
			return true, ""
		}
	}
	if !id.CanPlay() {
		return false, "访客账号仅可浏览影视库与发现页，不能播放或执行其他操作"
	}
	// Member (or admin handled above).
	if len(seg) >= 4 && seg[0] == "api" && seg[1] == "play" {
		switch seg[3] {
		case "info", "frame":
			return true, ""
		case "direct":
			if id.CanDirect() {
				return true, ""
			}
			return false, "当前账号未开通 302 直连播放权限，请联系管理员在账号管理中开启"
		case "proxy", "stream":
			if id.CanRelay() {
				return true, ""
			}
			return false, "当前账号未开通 NAS 纯转发权限，请联系管理员在账号管理中开启"
		case "iso":
			// ISO 原始可寻址流（第三方播放器 STRM 兼容）按 NAS 转发权限放行；
			// 退出播放页时取消 ISO 回退缓存仍走 POST cancel。
			if len(seg) >= 5 && seg[4] == "raw" {
				if id.CanRelay() {
					return true, ""
				}
				return false, "当前账号未开通 NAS 纯转发权限，请联系管理员在账号管理中开启"
			}
			if m == http.MethodPost && len(seg) >= 5 && seg[4] == "cancel" && id.CanRelay() {
				return true, ""
			}
			return false, "当前账号未开通 NAS 纯转发权限，请联系管理员在账号管理中开启"
		case "subtitles":
			if m == http.MethodGet && len(seg) >= 5 && seg[4] == "search" {
				return true, ""
			}
		}
		return false, "当前账号无权执行该操作"
	}
	if m == http.MethodPost && len(seg) == 4 && seg[0] == "api" && seg[1] == "library" && seg[3] == "progress" {
		return true, ""
	}
	// Personal favorites / watchlist are a browsing-level action: allow every
	// signed-in account, guests included.
	if m == http.MethodPost && len(seg) == 4 && seg[0] == "api" && seg[1] == "library" && seg[3] == "favorite" {
		return true, ""
	}
	// 求片 and 追更订阅: members (permission checked in the handler); deletion
	// only of one's own rows.
	if (m == http.MethodPost || m == http.MethodDelete) && len(seg) >= 2 && seg[0] == "api" && (seg[1] == "requests" || seg[1] == "subscriptions") {
		return true, ""
	}
	if m == http.MethodPost && (p == "/api/subtitles/download" || p == "/api/subtitles/fetch-url") {
		return true, ""
	}
	// Watch history: every signed-in account manages only its own rows.
	if m == http.MethodDelete && len(seg) >= 2 && seg[0] == "api" && seg[1] == "history" {
		return true, ""
	}
	if m == http.MethodPost {
		switch p {
		case "/api/resources/find", "/api/resources/link", "/api/transfer", "/api/offline/push":
			if id.CanAdd() {
				return true, ""
			}
			return false, "当前账号没有添加/转存资源的权限，请联系管理员开启"
		}
	}
	return false, "当前账号无权执行该操作（仅管理员可操作）"
}

// authMiddleware gates every API endpoint behind an account session.
// Before the first-run setup completes, only /api/auth/* is reachable.
func (s *Server) authMiddleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !strings.HasPrefix(r.URL.Path, "/api/") || isPublicPath(r.URL.Path) || r.Method == http.MethodOptions {
			next.ServeHTTP(w, r)
			return
		}
		if !s.authConfigured() {
			writeJSON(w, http.StatusUnauthorized, map[string]any{"error": "首次使用请先创建管理员账号", "authRequired": true, "setupRequired": true})
			return
		}
		var id *authIdentity
		if sess := s.sessionIdentity(r); sess != nil {
			id = sess
		} else if strings.HasPrefix(r.URL.Path, "/api/play/") && s.srvAuthSecretKeyValid(r) {
			// STRM consumers (Emby/Jellyfin) cannot send a browser cookie, so
			// allow the per-install secret key on playback endpoints only.
			id = &authIdentity{System: true}
		}
		if id == nil {
			writeJSON(w, http.StatusUnauthorized, map[string]any{"error": "需要登录才能访问", "authRequired": true})
			return
		}
		if ok, msg := authorizeAPI(r, id); !ok {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": msg, "forbidden": true})
			return
		}
		next.ServeHTTP(w, r.WithContext(context.WithValue(r.Context(), authCtxKey{}, id)))
	})
}

// authUserView is the public description of the signed-in account used by the
// frontend for permission-aware rendering. Permission fields are effective
// values (already folded with the role).
type authUserView struct {
	ID           string    `json:"id"`
	Username     string    `json:"username"`
	Role         string    `json:"role"`
	IsAdmin      bool      `json:"isAdmin"`
	CanPlay      bool      `json:"canPlay"`
	CanDirect    bool      `json:"canDirect"`
	CanAdd       bool      `json:"canAdd"`
	CanRelay     bool      `json:"canRelay"`
	PlayMode     string    `json:"playMode"`
	ExpireAt     time.Time `json:"expireAt,omitempty"`
	NeverExpires bool      `json:"neverExpires,omitempty"`
}

func authUserViewOf(id *authIdentity) *authUserView {
	if id == nil || id.User == nil {
		return nil
	}
	u := id.User
	v := &authUserView{
		ID:        u.ID,
		Username:  u.Username,
		Role:      u.Role,
		IsAdmin:   id.IsAdmin(),
		CanPlay:   id.CanPlay(),
		CanDirect: id.CanDirect(),
		CanAdd:    id.CanAdd(),
		CanRelay:  id.CanRelay(),
		PlayMode:  id.PlayMode(),
		ExpireAt:  u.ExpireAt,
	}
	if u.Role == store.RoleAdmin {
		// 管理员账号永不过期。
		v.NeverExpires = true
		v.ExpireAt = time.Time{}
	}
	return v
}

func (s *Server) handleAuthStatus(w http.ResponseWriter, r *http.Request) {
	configured := s.authConfigured()
	id := s.sessionIdentity(r)
	out := map[string]any{
		"configured":    configured,
		"authenticated": configured && id != nil,
		"setupRequired": !configured,
		// Public appearance settings let the login screen follow the saved theme.
		"ui": s.cfg().UI,
	}
	if configured && id != nil {
		if uv := authUserViewOf(id); uv != nil {
			out["user"] = uv
		}
	}
	writeJSON(w, 200, out)
}

func validUsername(name string) bool {
	return userNameRe.MatchString(strings.TrimSpace(name))
}

func validatePassword(pw string) string {
	n := utf8.RuneCountInString(pw)
	if n < 4 || n > 64 {
		return "密码长度需为 4–64 位"
	}
	return ""
}

func (s *Server) handleAuthSetup(w http.ResponseWriter, r *http.Request) {
	setupMu.Lock()
	defer setupMu.Unlock()
	if s.authConfigured() {
		writeErr(w, 403, "系统已初始化，请直接登录")
		return
	}
	var in struct {
		Username string `json:"username"`
		Password string `json:"password"`
		ExpireAt string `json:"expireAt"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	name := strings.TrimSpace(in.Username)
	if name == "" {
		name = "admin"
	}
	if !validUsername(name) {
		writeErr(w, 400, "用户名需为 2–32 位字母、数字、下划线、短横线或点")
		return
	}
	pw := in.Password
	if msg := validatePassword(pw); msg != "" {
		writeErr(w, 400, msg)
		return
	}
	// 管理员账号永不过期：忽略请求里的 expireAt。
	salt := store.RandomHex(16)
	secret := store.RandomHex(32)
	u := &store.User{
		ID:           store.RandomHex(8),
		Username:     name,
		PasswordHash: hashPasswordStrong(pw, salt),
		Salt:         salt,
		Role:         store.RoleAdmin,
		CanAdd:       true,
		Allow302:     true,
		AllowRelay:   true,
		PlayMode:     "302",
		TokenVersion: 1,
		CreatedAt:    time.Now(),
	}
	if err := s.st.CreateUser(u); err != nil {
		writeErr(w, 500, "创建管理员账号失败："+err.Error())
		return
	}
	_ = s.st.Update(func(d *store.Data) { d.Config.Auth.Secret = secret })
	s.issueSessionCookie(w, u)
	s.log().Info("audit", "首次创建管理员账号", map[string]any{"username": u.Username, "ip": clientIP(r), "requestId": requestIDFrom(r)})
	writeJSON(w, 200, map[string]any{"ok": true, "authenticated": true, "user": authUserViewOf(&authIdentity{User: u})})
}

func (s *Server) handleAuthLogin(w http.ResponseWriter, r *http.Request) {
	ip := clientIP(r)
	if secs := loginBlocked(ip); secs > 0 {
		s.log().Warn("audit", "登录被限流锁定", map[string]any{"ip": ip, "retryAfterSec": secs, "requestId": requestIDFrom(r)})
		writeErr(w, 429, "尝试次数过多，请 "+strconv.Itoa(secs)+" 秒后再试")
		return
	}
	var in struct {
		Username string `json:"username"`
		Password string `json:"password"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	name := strings.TrimSpace(in.Username)
	if name == "" {
		name = "admin"
	}
	u, err := s.st.GetUserByName(name)
	if err != nil {
		writeErr(w, 500, "登录失败，请稍后再试")
		return
	}
	ok, legacy := verifyUserPassword(in.Password, u)
	if u == nil || !ok {
		recordLoginFail(ip)
		s.log().Warn("audit", "登录失败", map[string]any{"username": name, "ip": ip, "requestId": requestIDFrom(r)})
		writeErr(w, 401, "用户名或密码错误")
		return
	}
	if u.Disabled {
		recordLoginFail(ip)
		s.log().Warn("audit", "停用账号尝试登录", map[string]any{"username": u.Username, "ip": ip, "requestId": requestIDFrom(r)})
		writeErr(w, 403, "账号已停用，请联系管理员")
		return
	}
	if u.Expired(time.Now()) {
		recordLoginFail(ip)
		s.log().Warn("audit", "到期账号尝试登录", map[string]any{"username": u.Username, "ip": ip, "requestId": requestIDFrom(r)})
		writeErr(w, 403, "账号已到期，请联系管理员续期")
		return
	}
	if legacy {
		// Transparently upgrade migrated legacy hashes to PBKDF2.
		salt := store.RandomHex(16)
		if h := hashPasswordStrong(in.Password, salt); h != "" {
			u.Salt = salt
			u.PasswordHash = h
		}
	}
	u.LastLoginAt = time.Now()
	_ = s.st.UpdateUser(u)
	clearLoginFails(ip)
	s.issueSessionCookie(w, u)
	s.log().Info("audit", "用户登录成功", map[string]any{"username": u.Username, "role": u.Role, "ip": ip, "requestId": requestIDFrom(r)})
	writeJSON(w, 200, map[string]any{"ok": true, "authenticated": true, "user": authUserViewOf(&authIdentity{User: u})})
}

func (s *Server) handleAuthLogout(w http.ResponseWriter, r *http.Request) {
	fields := map[string]any{"ip": clientIP(r), "requestId": requestIDFrom(r)}
	if id := s.sessionIdentity(r); id != nil && id.User != nil {
		fields["username"] = id.User.Username
		// Revoke this user's sessions server-side: otherwise a copied cookie
		// stays valid until its 30-day expiry even after logout.
		u := id.User
		u.TokenVersion++
		if err := s.st.UpdateUser(u); err != nil {
			fields["revokeError"] = err.Error()
		} else {
			fields["sessionsRevoked"] = true
		}
	}
	clearSessionCookie(w)
	s.log().Info("audit", "用户退出登录", fields)
	writeJSON(w, 200, map[string]any{"ok": true})
}

func (s *Server) handleAuthPassword(w http.ResponseWriter, r *http.Request) {
	id := s.sessionIdentity(r)
	if id == nil || id.User == nil {
		writeErr(w, 401, "请先登录")
		return
	}
	var in struct {
		OldPassword string `json:"oldPassword"`
		NewPassword string `json:"newPassword"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	u := id.User
	ok, _ := verifyUserPassword(in.OldPassword, u)
	if !ok {
		writeErr(w, 401, "原密码不正确")
		return
	}
	if msg := validatePassword(in.NewPassword); msg != "" {
		writeErr(w, 400, msg)
		return
	}
	salt := store.RandomHex(16)
	u.Salt = salt
	u.PasswordHash = hashPasswordStrong(in.NewPassword, salt)
	u.TokenVersion++
	if err := s.st.UpdateUser(u); err != nil {
		writeErr(w, 500, "保存密码失败")
		return
	}
	if u.Role == store.RoleAdmin {
		// Rotate the signing secret to revoke every other session including
		// legacy single-password cookies and external STRM keys.
		newKey := store.RandomHex(32)
		_ = s.st.Update(func(d *store.Data) { d.Config.Auth.Secret = newKey })
		s.log().Info("audit", "管理员密码已修改，全部会话已失效", map[string]any{"username": u.Username, "ip": clientIP(r), "requestId": requestIDFrom(r)})
	} else {
		s.log().Info("audit", "账号密码已修改", map[string]any{"username": u.Username, "ip": clientIP(r), "requestId": requestIDFrom(r)})
	}
	s.issueSessionCookie(w, u)
	if uv := authUserViewOf(&authIdentity{User: u}); uv != nil {
		writeJSON(w, 200, map[string]any{"ok": true, "user": uv})
		return
	}
	writeJSON(w, 200, map[string]any{"ok": true})
}

// handleAuthPrefs updates the personal playback preference (302 direct vs NAS
// pure relay). Only admins may pick their own default mode; member defaults
// are assigned by an admin in the account manager.
func (s *Server) handleAuthPrefs(w http.ResponseWriter, r *http.Request) {
	id := s.sessionIdentity(r)
	if id == nil || id.User == nil {
		writeErr(w, 401, "请先登录")
		return
	}
	if !id.IsAdmin() {
		writeErr(w, 403, "默认播放方式由管理员在「账号管理」中设置")
		return
	}
	var in struct {
		PlayMode string `json:"playMode"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	mode := strings.TrimSpace(in.PlayMode)
	if mode != "302" && mode != "relay" {
		writeErr(w, 400, "播放方式只能是 302 或 relay")
		return
	}
	if mode == "relay" && !id.CanRelay() {
		writeErr(w, 403, "当前账号未开通 NAS 纯转发权限，请联系管理员开启")
		return
	}
	u := id.User
	u.PlayMode = mode
	if err := s.st.UpdateUser(u); err != nil {
		writeErr(w, 500, "保存失败")
		return
	}
	s.log().Info("audit", "修改个人播放方式", map[string]any{"username": u.Username, "playMode": mode, "requestId": requestIDFrom(r)})
	writeJSON(w, 200, map[string]any{"ok": true, "user": authUserViewOf(&authIdentity{User: u})})
}
