package server

import (
	"net/http"
	"time"

	"meta/internal/pan115"
)

const pan115LoginRequiredMsg = "115 网盘登录已失效，请管理员在「系统设置 → 115 网盘」重新扫码登录后再试"

// markPan115AuthError records that 115 rejected the stored cookie. Non-auth
// errors (network timeouts, rate limits, bad pickcode...) are ignored.
func (s *Server) markPan115AuthError(err error) {
	if !pan115.IsAuthError(err) {
		return
	}
	s.authMu.Lock()
	was := !s.pan115AuthExpiredAt.IsZero()
	s.pan115AuthExpiredAt = time.Now()
	s.authMu.Unlock()
	if !was {
		s.log().Warn("pan115", "115 网盘登录已失效", map[string]any{"error": err.Error()})
		s.notify("pan115.expired", "115 网盘登录已失效", pan115LoginRequiredMsg)
	}
}

// clearPan115AuthError is called after a successful 115 call or when the admin
// saves / scans a fresh cookie.
func (s *Server) clearPan115AuthError() {
	s.authMu.Lock()
	s.pan115AuthExpiredAt = time.Time{}
	s.authMu.Unlock()
}

func (s *Server) pan115AuthExpired() bool {
	s.authMu.Lock()
	defer s.authMu.Unlock()
	return !s.pan115AuthExpiredAt.IsZero()
}

// writePan115AuthRequired returns a structured 401 that the web player checks
// before starting 302 playback. It deliberately does NOT set authRequired, so
// api() won't mistake it for an expired MetaStream session.
func (s *Server) writePan115AuthRequired(w http.ResponseWriter) {
	writeJSON(w, http.StatusUnauthorized, map[string]any{
		"error": pan115LoginRequiredMsg,
		"code":  "pan115_login_required",
	})
}
