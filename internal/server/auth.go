package server

import (
	"crypto/hmac"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"

	"meta/internal/store"
)

const (
	sessionCookieName = "ms_session"
	sessionTTL        = 30 * 24 * time.Hour
)

type loginFail struct {
	count int
	until time.Time
}

var (
	loginMu    sync.Mutex
	loginFails = map[string]*loginFail{}
	setupMu    sync.Mutex
)

func hashPassword(password, salt string) string {
	h := sha256.Sum256([]byte(salt + "\x00" + password))
	return hex.EncodeToString(h[:])
}

func signSession(secret, payload string) string {
	mac := hmac.New(sha256.New, []byte(secret))
	mac.Write([]byte(payload))
	return hex.EncodeToString(mac.Sum(nil))
}

func (s *Server) authConfigured() bool {
	a := s.cfg().Auth
	return a.PasswordHash != "" && a.Secret != ""
}

// validSession reports whether the request carries a valid session cookie.
// It never returns true for an unconfigured instance: before the first-run
// setup completes the only reachable API endpoints are /api/auth/*.
func (s *Server) validSession(r *http.Request) bool {
	a := s.cfg().Auth
	if a.PasswordHash == "" || a.Secret == "" {
		return false
	}
	c, err := r.Cookie(sessionCookieName)
	if err != nil || c.Value == "" {
		return false
	}
	parts := strings.Split(c.Value, ".")
	if len(parts) != 2 {
		return false
	}
	exp, err := strconv.ParseInt(parts[0], 10, 64)
	if err != nil || time.Now().Unix() > exp {
		return false
	}
	want := signSession(a.Secret, parts[0])
	return subtle.ConstantTimeCompare([]byte(parts[1]), []byte(want)) == 1
}

func (s *Server) setSessionCookie(w http.ResponseWriter, secret string) {
	exp := time.Now().Add(sessionTTL).Unix()
	payload := strconv.FormatInt(exp, 10)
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

func clientIP(r *http.Request) string {
	if v := r.Header.Get("X-Forwarded-For"); v != "" {
		return strings.TrimSpace(strings.Split(v, ",")[0])
	}
	host, _, ok := strings.Cut(r.RemoteAddr, ":")
	if !ok {
		return r.RemoteAddr
	}
	return host
}

func loginBlocked(ip string) int {
	loginMu.Lock()
	defer loginMu.Unlock()
	f := loginFails[ip]
	if f == nil {
		return 0
	}
	if time.Now().After(f.until) {
		delete(loginFails, ip)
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
	f := loginFails[ip]
	if f == nil || time.Now().After(f.until) {
		f = &loginFail{}
		loginFails[ip] = f
	}
	f.count++
	if f.count >= 5 {
		f.until = time.Now().Add(30 * time.Second)
		f.count = 0
	}
}

func clearLoginFails(ip string) {
	loginMu.Lock()
	delete(loginFails, ip)
	loginMu.Unlock()
}

func isPublicPath(p string) bool {
	switch p {
	case "/", "/index.html", "/style.css", "/app.js", "/favicon.ico":
		return true
	}
	return strings.HasPrefix(p, "/api/auth/")
}

// authMiddleware gates every API endpoint behind the access password.
// Before the first-run setup completes, only /api/auth/* is reachable, so an
// unconfigured instance can never be used without setting a password first.
func (s *Server) authMiddleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !strings.HasPrefix(r.URL.Path, "/api/") || isPublicPath(r.URL.Path) || r.Method == http.MethodOptions {
			next.ServeHTTP(w, r)
			return
		}
		if !s.authConfigured() {
			writeJSON(w, http.StatusUnauthorized, map[string]any{"error": "首次使用请先设置访问密码", "authRequired": true, "setupRequired": true})
			return
		}
		if s.validSession(r) {
			next.ServeHTTP(w, r)
			return
		}
		// STRM consumers (Emby/Jellyfin) cannot send a browser session cookie,
		// so allow a per-install secret key on playback endpoints only.
		if strings.HasPrefix(r.URL.Path, "/api/play/") {
			a := s.cfg().Auth
			key := r.URL.Query().Get("key")
			if a.Secret != "" && key != "" && subtle.ConstantTimeCompare([]byte(key), []byte(a.Secret)) == 1 {
				next.ServeHTTP(w, r)
				return
			}
		}
		writeJSON(w, http.StatusUnauthorized, map[string]any{"error": "需要登录才能访问", "authRequired": true})
	})
}

func (s *Server) handleAuthStatus(w http.ResponseWriter, r *http.Request) {
	configured := s.authConfigured()
	writeJSON(w, 200, map[string]any{
		"configured":    configured,
		"authenticated": configured && s.validSession(r),
		"setupRequired": !configured,
	})
}

func (s *Server) handleAuthSetup(w http.ResponseWriter, r *http.Request) {
	setupMu.Lock()
	defer setupMu.Unlock()
	if s.authConfigured() {
		writeErr(w, 403, "访问密码已设置，请直接登录")
		return
	}
	var in struct {
		Password string `json:"password"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	pw := strings.TrimSpace(in.Password)
	if len(pw) < 4 || len(pw) > 64 {
		writeErr(w, 400, "密码长度需为 4–64 位")
		return
	}
	salt := store.RandomHex(16)
	secret := store.RandomHex(32)
	hash := hashPassword(pw, salt)
	_ = s.st.Update(func(d *store.Data) {
		d.Config.Auth.Salt = salt
		d.Config.Auth.Secret = secret
		d.Config.Auth.PasswordHash = hash
	})
	s.setSessionCookie(w, secret)
	s.log().Info("audit", "首次设置访问密码", map[string]any{"ip": clientIP(r), "requestId": requestIDFrom(r)})
	writeJSON(w, 200, map[string]any{"ok": true, "authenticated": true})
}

func (s *Server) handleAuthLogin(w http.ResponseWriter, r *http.Request) {
	ip := clientIP(r)
	if secs := loginBlocked(ip); secs > 0 {
		s.log().Warn("audit", "登录被限流锁定", map[string]any{"ip": ip, "retryAfterSec": secs, "requestId": requestIDFrom(r)})
		writeErr(w, 429, "尝试次数过多，请 "+strconv.Itoa(secs)+" 秒后再试")
		return
	}
	var in struct {
		Password string `json:"password"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	a := s.cfg().Auth
	if a.PasswordHash == "" || subtle.ConstantTimeCompare([]byte(hashPassword(in.Password, a.Salt)), []byte(a.PasswordHash)) != 1 {
		recordLoginFail(ip)
		s.log().Warn("audit", "登录密码错误", map[string]any{"ip": ip, "requestId": requestIDFrom(r)})
		writeErr(w, 401, "密码错误")
		return
	}
	clearLoginFails(ip)
	s.setSessionCookie(w, a.Secret)
	s.log().Info("audit", "用户登录成功", map[string]any{"ip": ip, "requestId": requestIDFrom(r)})
	writeJSON(w, 200, map[string]any{"ok": true, "authenticated": true})
}

func (s *Server) handleAuthLogout(w http.ResponseWriter, r *http.Request) {
	clearSessionCookie(w)
	s.log().Info("audit", "用户退出登录", map[string]any{"ip": clientIP(r), "requestId": requestIDFrom(r)})
	writeJSON(w, 200, map[string]any{"ok": true})
}

func (s *Server) handleAuthPassword(w http.ResponseWriter, r *http.Request) {
	var in struct {
		OldPassword string `json:"oldPassword"`
		NewPassword string `json:"newPassword"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	a := s.cfg().Auth
	if subtle.ConstantTimeCompare([]byte(hashPassword(in.OldPassword, a.Salt)), []byte(a.PasswordHash)) != 1 {
		writeErr(w, 401, "原密码不正确")
		return
	}
	pw := strings.TrimSpace(in.NewPassword)
	if len(pw) < 4 || len(pw) > 64 {
		writeErr(w, 400, "新密码长度需为 4–64 位")
		return
	}
	salt := store.RandomHex(16)
	secret := store.RandomHex(32)
	hash := hashPassword(pw, salt)
	_ = s.st.Update(func(d *store.Data) {
		d.Config.Auth.Salt = salt
		d.Config.Auth.Secret = secret
		d.Config.Auth.PasswordHash = hash
	})
	s.setSessionCookie(w, secret)
	s.log().Info("audit", "访问密码已修改", map[string]any{"ip": clientIP(r), "requestId": requestIDFrom(r)})
	writeJSON(w, 200, map[string]any{"ok": true})
}
