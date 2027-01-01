package server

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"

	"meta/internal/store"
)

const traktAPI = "https://api.trakt.tv"

var traktHTTP = &http.Client{Timeout: 20 * time.Second}

type traktDeviceCode struct {
	DeviceCode      string `json:"device_code"`
	UserCode        string `json:"user_code"`
	VerificationURL string `json:"verification_url"`
	ExpiresIn       int    `json:"expires_in"`
	Interval        int    `json:"interval"`
}

func traktPost(ctx context.Context, path string, payload any, clientID, token string) (*http.Response, []byte, error) {
	var rdr io.Reader
	if payload != nil {
		b, err := json.Marshal(payload)
		if err != nil {
			return nil, nil, err
		}
		rdr = bytes.NewReader(b)
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, traktAPI+path, rdr)
	if err != nil {
		return nil, nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("trakt-api-version", "2")
	if clientID != "" {
		req.Header.Set("trakt-api-key", clientID)
	}
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	resp, err := traktHTTP.Do(req)
	if err != nil {
		return nil, nil, err
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(io.LimitReader(resp.Body, 4096))
	return resp, body, nil
}

func traktGetSettings(ctx context.Context, clientID, token string) string {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, traktAPI+"/users/settings", nil)
	if err != nil {
		return ""
	}
	req.Header.Set("trakt-api-version", "2")
	req.Header.Set("trakt-api-key", clientID)
	req.Header.Set("Authorization", "Bearer "+token)
	resp, err := traktHTTP.Do(req)
	if err != nil {
		return ""
	}
	defer resp.Body.Close()
	if resp.StatusCode >= 300 {
		return ""
	}
	var out struct {
		User struct {
			Username string `json:"username"`
		} `json:"user"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 1<<16)).Decode(&out); err != nil {
		return ""
	}
	return out.User.Username
}

// handleTraktStatus reports whether the Trakt app credentials and the user
// token are configured.
func (s *Server) handleTraktStatus(w http.ResponseWriter, r *http.Request) {
	if s.requireAdmin(w, r) == nil {
		return
	}
	tc := s.cfg().Trakt
	writeJSON(w, 200, map[string]any{
		"configured": strings.TrimSpace(tc.ClientID) != "" && strings.TrimSpace(tc.ClientSecret) != "",
		"hasSecret":  strings.TrimSpace(tc.ClientSecret) != "",
		"clientId":   tc.ClientID,
		"connected":  strings.TrimSpace(tc.AccessToken) != "",
		"username":   tc.Username,
		"expiresAt":  tc.ExpiresAt,
	})
}

// handleTraktConfig saves the Trakt application credentials (created at
// trakt.tv/oauth/applications).
func (s *Server) handleTraktConfig(w http.ResponseWriter, r *http.Request) {
	if s.requireAdmin(w, r) == nil {
		return
	}
	var in struct {
		ClientID     string `json:"clientId"`
		ClientSecret string `json:"clientSecret"`
		Clear        bool   `json:"clear"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	_ = s.st.Update(func(d *store.Data) {
		if in.Clear {
			d.Config.Trakt = store.TraktCfg{}
			return
		}
		d.Config.Trakt.ClientID = strings.TrimSpace(in.ClientID)
		if v := strings.TrimSpace(in.ClientSecret); v != "" {
			d.Config.Trakt.ClientSecret = v
		}
	})
	writeJSON(w, 200, map[string]any{"ok": true})
}

// handleTraktDeviceStart asks Trakt for a device authorization code pair.
func (s *Server) handleTraktDeviceStart(w http.ResponseWriter, r *http.Request) {
	if s.requireAdmin(w, r) == nil {
		return
	}
	tc := s.cfg().Trakt
	if strings.TrimSpace(tc.ClientID) == "" || strings.TrimSpace(tc.ClientSecret) == "" {
		writeErr(w, 400, "请先填写 Trakt 应用的 Client ID 与 Client Secret")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	resp, body, err := traktPost(ctx, "/oauth/device/code", map[string]string{"client_id": tc.ClientID}, tc.ClientID, "")
	if err != nil {
		writeErr(w, 502, "连接 Trakt 失败："+err.Error())
		return
	}
	if resp.StatusCode >= 300 {
		writeErr(w, 502, "Trakt 返回错误："+strings.TrimSpace(string(body)))
		return
	}
	var dc traktDeviceCode
	if err := json.Unmarshal(body, &dc); err != nil || dc.DeviceCode == "" {
		writeErr(w, 502, "解析 Trakt 授权信息失败")
		return
	}
	writeJSON(w, 200, map[string]any{"ok": true, "device": dc})
}

// handleTraktDevicePoll polls Trakt for the device token after the user has
// approved the device on trakt.tv/activate.
func (s *Server) handleTraktDevicePoll(w http.ResponseWriter, r *http.Request) {
	if s.requireAdmin(w, r) == nil {
		return
	}
	var in struct {
		DeviceCode string `json:"deviceCode"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	tc := s.cfg().Trakt
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	resp, body, err := traktPost(ctx, "/oauth/device/token", map[string]string{
		"code": in.DeviceCode, "client_id": tc.ClientID, "client_secret": tc.ClientSecret,
	}, tc.ClientID, "")
	if err != nil {
		writeErr(w, 502, "连接 Trakt 失败："+err.Error())
		return
	}
	switch resp.StatusCode {
	case 200:
		// continue below
	case 400:
		writeJSON(w, 200, map[string]any{"ok": true, "pending": true, "message": "等待你在浏览器中确认授权…"})
		return
	case 404:
		writeErr(w, 400, "设备码无效")
		return
	case 409:
		writeErr(w, 400, "设备码已使用，请重新发起授权")
		return
	case 410:
		writeErr(w, 400, "设备码已过期，请重新发起授权")
		return
	case 418:
		writeErr(w, 403, "你拒绝了 Trakt 授权")
		return
	default:
		writeErr(w, 502, "Trakt 返回错误："+strings.TrimSpace(string(body)))
		return
	}
	var tok struct {
		AccessToken  string `json:"access_token"`
		RefreshToken string `json:"refresh_token"`
		ExpiresIn    int    `json:"expires_in"`
	}
	if err := json.Unmarshal(body, &tok); err != nil || tok.AccessToken == "" {
		writeErr(w, 502, "解析 Trakt 令牌失败")
		return
	}
	username := traktGetSettings(ctx, tc.ClientID, tok.AccessToken)
	exp := time.Now().Add(time.Duration(tok.ExpiresIn) * time.Second).Unix()
	_ = s.st.Update(func(d *store.Data) {
		d.Config.Trakt.AccessToken = tok.AccessToken
		d.Config.Trakt.RefreshToken = tok.RefreshToken
		d.Config.Trakt.ExpiresAt = exp
		d.Config.Trakt.Username = username
	})
	s.log().Info("trakt", "Trakt 账号已授权", map[string]any{"username": username})
	writeJSON(w, 200, map[string]any{"ok": true, "username": username})
}

// handleTraktDisconnect drops the stored Trakt token.
func (s *Server) handleTraktDisconnect(w http.ResponseWriter, r *http.Request) {
	if s.requireAdmin(w, r) == nil {
		return
	}
	_ = s.st.Update(func(d *store.Data) {
		d.Config.Trakt.AccessToken = ""
		d.Config.Trakt.RefreshToken = ""
		d.Config.Trakt.ExpiresAt = 0
		d.Config.Trakt.Username = ""
	})
	writeJSON(w, 200, map[string]any{"ok": true})
}

// traktToken returns a usable access token, refreshing it when it is close to
// expiry and a refresh token is available.
func (s *Server) traktToken(ctx context.Context, tc store.TraktCfg) (string, error) {
	if strings.TrimSpace(tc.AccessToken) == "" {
		return "", fmt.Errorf("尚未授权 Trakt 账号")
	}
	if tc.ExpiresAt == 0 || time.Now().Unix() < tc.ExpiresAt-3600 {
		return tc.AccessToken, nil
	}
	if strings.TrimSpace(tc.RefreshToken) == "" {
		return tc.AccessToken, nil
	}
	resp, body, err := traktPost(ctx, "/oauth/token", map[string]string{
		"refresh_token": tc.RefreshToken, "client_id": tc.ClientID, "client_secret": tc.ClientSecret,
		"grant_type": "refresh_token", "redirect_uri": "urn:ietf:wg:oauth:2.0:oob",
	}, tc.ClientID, "")
	if err != nil {
		return tc.AccessToken, nil
	}
	if resp.StatusCode >= 300 {
		return tc.AccessToken, nil
	}
	var tok struct {
		AccessToken  string `json:"access_token"`
		RefreshToken string `json:"refresh_token"`
		ExpiresIn    int    `json:"expires_in"`
	}
	if err := json.Unmarshal(body, &tok); err != nil || tok.AccessToken == "" {
		return tc.AccessToken, nil
	}
	exp := time.Now().Add(time.Duration(tok.ExpiresIn) * time.Second).Unix()
	_ = s.st.Update(func(d *store.Data) {
		if d.Config.Trakt.RefreshToken == tc.RefreshToken {
			d.Config.Trakt.AccessToken = tok.AccessToken
			d.Config.Trakt.RefreshToken = tok.RefreshToken
			d.Config.Trakt.ExpiresAt = exp
		}
	})
	return tok.AccessToken, nil
}

// handleTraktSync pushes the current user's finished titles (watch history at
// >= 90%) to the connected Trakt account's history.
func (s *Server) handleTraktSync(w http.ResponseWriter, r *http.Request) {
	if s.requireAdmin(w, r) == nil {
		return
	}
	tc := s.cfg().Trakt
	if strings.TrimSpace(tc.AccessToken) == "" {
		writeErr(w, 400, "尚未授权 Trakt 账号")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 30*time.Second)
	defer cancel()
	token, terr := s.traktToken(ctx, tc)
	if terr != nil {
		writeErr(w, 400, terr.Error())
		return
	}
	userID := s.userKey(r)
	rows, err := s.st.ListWatchHistoryAll(userID)
	if err != nil {
		writeErr(w, 500, "读取观看历史失败："+err.Error())
		return
	}
	seen := map[string]bool{}
	movies := []map[string]any{}
	episodes := []map[string]any{}
	for _, e := range rows {
		if seen[e.LibID] {
			continue
		}
		if e.Duration <= 0 || e.Position <= 0 || e.Position/e.Duration < 0.9 {
			continue
		}
		it, ok := s.st.GetLibItem(e.LibID)
		if !ok || it.TMDBID <= 0 {
			continue
		}
		seen[e.LibID] = true
		ids := map[string]any{"tmdb": it.TMDBID}
		if it.MediaType == "tv" && it.Season > 0 && it.Episode > 0 {
			episodes = append(episodes, map[string]any{"ids": ids, "season": it.Season, "episode": it.Episode})
		} else if it.MediaType != "tv" {
			movies = append(movies, map[string]any{"ids": ids})
		}
	}
	if len(movies) == 0 && len(episodes) == 0 {
		writeJSON(w, 200, map[string]any{"ok": true, "movies": 0, "episodes": 0, "message": "没有已看完且带 TMDB ID 的条目可同步"})
		return
	}
	resp, body, err := traktPost(ctx, "/sync/history", map[string]any{"movies": movies, "episodes": episodes}, tc.ClientID, token)
	if err != nil {
		writeErr(w, 502, "连接 Trakt 失败："+err.Error())
		return
	}
	if resp.StatusCode >= 300 {
		writeErr(w, 502, "Trakt 返回错误："+strings.TrimSpace(string(body)))
		return
	}
	s.log().Info("trakt", "已同步观看记录到 Trakt", map[string]any{"movies": len(movies), "episodes": len(episodes)})
	writeJSON(w, 200, map[string]any{
		"ok": true, "movies": len(movies), "episodes": len(episodes),
		"message": fmt.Sprintf("已同步 %d 部电影、%d 集剧集到 Trakt", len(movies), len(episodes)),
	})
}
