package server

import (
	"net/http"
	"strings"
	"time"

	"meta/internal/store"
)

// TV QR login ("手机 App 扫码登录 TV 端"):
//
//  1. TV (unauthenticated) calls POST /api/auth/qr/start → receives token + payload string.
//  2. TV renders a QR code with the payload (metastream://tv-login?t=<token>) and polls
//     GET /api/auth/qr/status?token=...
//  3. A logged-in phone app scans the QR and calls POST /api/auth/qr/approve with its session
//     cookie, marking the token approved for that account.
//  4. TV sees "approved", calls POST /api/auth/qr/claim, receives the regular ms_session cookie
//     and enters the main shell. Tokens are single use and expire after qrLoginTTL.
const (
	qrLoginTTL      = 2 * time.Minute
	qrLoginMaxItems = 256

	qrLoginStatusPending  = "pending"
	qrLoginStatusApproved = "approved"
	qrLoginStatusExpired  = "expired"
)

// QRLoginModelPayloadPrefix is the URI scheme embedded in the TV login QR code.
const QRLoginPayloadPrefix = "metastream://tv-login?t="

type qrLoginSession struct {
	Token      string
	ExpiresAt  time.Time
	Status     string
	UserID     string
	Username   string
	Role       string
	StartIP    string
	ApproveIP  string
	ApprovedAt time.Time
}

func qrLoginPayload(token string) string {
	return QRLoginPayloadPrefix + token
}

// pruneQRLoginsLocked drops expired tokens; callers must hold qrLoginMu.
func (s *Server) pruneQRLoginsLocked(now time.Time) {
	for k, v := range s.qrLogins {
		if now.After(v.ExpiresAt) {
			delete(s.qrLogins, k)
		}
	}
}

func (s *Server) handleQRLoginStart(w http.ResponseWriter, r *http.Request) {
	if !s.authConfigured() {
		writeErr(w, 400, "首次使用请先在网页端创建管理员账号")
		return
	}
	now := time.Now()
	s.qrLoginMu.Lock()
	s.pruneQRLoginsLocked(now)
	if len(s.qrLogins) >= qrLoginMaxItems {
		s.qrLoginMu.Unlock()
		writeErr(w, 429, "登录二维码请求过于频繁，请稍后再试")
		return
	}
	token := store.RandomHex(16)
	s.qrLogins[token] = &qrLoginSession{
		Token:     token,
		ExpiresAt: now.Add(qrLoginTTL),
		Status:    qrLoginStatusPending,
		StartIP:   clientIP(r),
	}
	s.qrLoginMu.Unlock()
	writeJSON(w, http.StatusOK, map[string]any{
		"token":     token,
		"payload":   qrLoginPayload(token),
		"expiresIn": int(qrLoginTTL.Seconds()),
	})
}

func (s *Server) handleQRLoginStatus(w http.ResponseWriter, r *http.Request) {
	token := strings.TrimSpace(r.URL.Query().Get("token"))
	if token == "" {
		writeErr(w, 400, "缺少 token 参数")
		return
	}
	now := time.Now()
	s.qrLoginMu.Lock()
	defer s.qrLoginMu.Unlock()
	st := s.qrLogins[token]
	if st == nil {
		writeJSON(w, http.StatusOK, map[string]any{"status": qrLoginStatusExpired})
		return
	}
	if now.After(st.ExpiresAt) {
		delete(s.qrLogins, token)
		writeJSON(w, http.StatusOK, map[string]any{"status": qrLoginStatusExpired})
		return
	}
	out := map[string]any{
		"status":    st.Status,
		"expiresIn": int(time.Until(st.ExpiresAt).Seconds()),
	}
	if st.Status == qrLoginStatusApproved {
		out["username"] = st.Username
		out["role"] = st.Role
	}
	writeJSON(w, http.StatusOK, out)
}

// handleQRLoginApprove is called by the logged-in phone app after scanning the TV QR code.
func (s *Server) handleQRLoginApprove(w http.ResponseWriter, r *http.Request) {
	id := s.sessionIdentity(r)
	if id == nil || id.User == nil {
		writeErr(w, 401, "请先登录手机端账号")
		return
	}
	u := id.User
	if u.Disabled {
		writeErr(w, 403, "账号已停用，请联系管理员")
		return
	}
	if u.Expired(time.Now()) {
		writeErr(w, 403, "账号已到期，请联系管理员续期")
		return
	}
	var in struct {
		Token string `json:"token"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	token := strings.TrimSpace(in.Token)
	if token == "" {
		writeErr(w, 400, "缺少登录令牌")
		return
	}
	now := time.Now()
	s.qrLoginMu.Lock()
	defer s.qrLoginMu.Unlock()
	st := s.qrLogins[token]
	if st == nil {
		writeErr(w, 404, "二维码不存在或已失效，请在电视上刷新后重新扫码")
		return
	}
	if now.After(st.ExpiresAt) {
		delete(s.qrLogins, token)
		writeErr(w, 410, "二维码已过期，请在电视上刷新后重新扫码")
		return
	}
	if st.Status != qrLoginStatusPending {
		writeErr(w, 409, "该二维码已被使用，请在电视上刷新后重新扫码")
		return
	}
	st.Status = qrLoginStatusApproved
	st.UserID = u.ID
	st.Username = u.Username
	st.Role = u.Role
	st.ApproveIP = clientIP(r)
	st.ApprovedAt = now
	s.log().Info("audit", "已确认 TV 扫码登录", map[string]any{
		"username": u.Username, "role": u.Role, "ip": clientIP(r), "requestId": requestIDFrom(r),
	})
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "username": u.Username, "role": u.Role})
}

// handleQRLoginClaim exchanges an approved token for a normal ms_session cookie.
func (s *Server) handleQRLoginClaim(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Token string `json:"token"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	token := strings.TrimSpace(in.Token)
	if token == "" {
		writeErr(w, 400, "缺少登录令牌")
		return
	}
	now := time.Now()
	s.qrLoginMu.Lock()
	st := s.qrLogins[token]
	if st == nil {
		s.qrLoginMu.Unlock()
		writeErr(w, 404, "二维码不存在或已失效，请刷新后重试")
		return
	}
	if now.After(st.ExpiresAt) {
		delete(s.qrLogins, token)
		s.qrLoginMu.Unlock()
		writeErr(w, 410, "二维码已过期，请刷新后重试")
		return
	}
	if st.Status != qrLoginStatusApproved {
		s.qrLoginMu.Unlock()
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "status": st.Status})
		return
	}
	userID := st.UserID
	delete(s.qrLogins, token)
	s.qrLoginMu.Unlock()

	u, err := s.st.GetUser(userID)
	if err != nil || u == nil {
		writeErr(w, 404, "账号不存在或已被删除")
		return
	}
	if u.Disabled {
		writeErr(w, 403, "账号已停用，请联系管理员")
		return
	}
	if u.Expired(time.Now()) {
		writeErr(w, 403, "账号已到期，请联系管理员续期")
		return
	}
	u.LastLoginAt = time.Now()
	_ = s.st.UpdateUser(u)
	s.issueSessionCookie(w, u)
	s.log().Info("audit", "TV 扫码登录成功", map[string]any{
		"username": u.Username, "role": u.Role, "ip": clientIP(r), "requestId": requestIDFrom(r),
	})
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":            true,
		"authenticated": true,
		"user":          authUserViewOf(&authIdentity{User: u}),
	})
}
