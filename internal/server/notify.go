package server

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
	"time"

	"meta/internal/store"
)

var notifyHTTP = &http.Client{Timeout: 10 * time.Second}

// notifyChannelConfigured reports whether at least one push channel is set up
// and enabled.
func notifyChannelConfigured(n store.Notify) bool {
	if !n.Enabled {
		return false
	}
	return strings.TrimSpace(n.WebhookURL) != "" ||
		(strings.TrimSpace(n.TelegramToken) != "" && strings.TrimSpace(n.TelegramChat) != "") ||
		strings.TrimSpace(n.ServerChanKey) != ""
}

// notify dispatches an event to the configured push channels: a generic JSON
// Webhook (all events), a Telegram bot and Server酱. Delivery is best-effort
// and asynchronous so it never blocks playback or transfers.
func (s *Server) notify(event, title, text string) {
	cfg := s.cfg().Notify
	if !cfg.Enabled {
		return
	}
	webhook := strings.TrimSpace(cfg.WebhookURL)
	tgToken, tgChat := strings.TrimSpace(cfg.TelegramToken), strings.TrimSpace(cfg.TelegramChat)
	scKey := strings.TrimSpace(cfg.ServerChanKey)
	if webhook == "" && (tgToken == "" || tgChat == "") && scKey == "" {
		return
	}
	msg := title
	if text != "" {
		msg += "\n" + text
	}
	go func() {
		ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cancel()
		if webhook != "" {
			payload, _ := json.Marshal(map[string]any{
				"event": event, "title": title, "text": text, "message": msg,
				"source": "MetaStream", "version": Version, "time": time.Now().Format(time.RFC3339),
			})
			req, err := http.NewRequestWithContext(ctx, http.MethodPost, webhook, bytes.NewReader(payload))
			if err == nil {
				req.Header.Set("Content-Type", "application/json")
				req.Header.Set("User-Agent", "MetaStream/"+Version)
				if resp, derr := notifyHTTP.Do(req); derr != nil {
					s.log().Warn("notify", "Webhook 推送失败", map[string]any{"event": event, "error": derr.Error()})
				} else {
					body, _ := io.ReadAll(io.LimitReader(resp.Body, 512))
					resp.Body.Close()
					if resp.StatusCode >= 300 {
						s.log().Warn("notify", "Webhook 返回非 2xx", map[string]any{"event": event, "status": resp.StatusCode, "body": string(body)})
					}
				}
			}
		}
		if tgToken != "" && tgChat != "" {
			form := url.Values{"chat_id": {tgChat}, "text": {msg}, "disable_web_page_preview": {"true"}}
			req, err := http.NewRequestWithContext(ctx, http.MethodPost, "https://api.telegram.org/bot"+tgToken+"/sendMessage", strings.NewReader(form.Encode()))
			if err == nil {
				req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
				if resp, derr := notifyHTTP.Do(req); derr != nil {
					s.log().Warn("notify", "Telegram 推送失败", map[string]any{"event": event, "error": derr.Error()})
				} else {
					resp.Body.Close()
					if resp.StatusCode >= 300 {
						s.log().Warn("notify", "Telegram 返回非 2xx", map[string]any{"event": event, "status": resp.StatusCode})
					} else {
						s.log().Info("notify", "Telegram 已推送", map[string]any{"event": event, "status": resp.StatusCode})
					}
				}
			}
		}
		if scKey != "" {
			form := url.Values{"title": {title}, "desp": {text}}
			req, err := http.NewRequestWithContext(ctx, http.MethodPost, "https://sctapi.ftqq.com/"+scKey+".send", strings.NewReader(form.Encode()))
			if err == nil {
				req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
				if resp, derr := notifyHTTP.Do(req); derr != nil {
					s.log().Warn("notify", "Server酱推送失败", map[string]any{"event": event, "error": derr.Error()})
				} else {
					body, _ := io.ReadAll(io.LimitReader(resp.Body, 512))
					resp.Body.Close()
					if resp.StatusCode >= 300 {
						s.log().Warn("notify", "Server酱 返回非 2xx", map[string]any{"event": event, "status": resp.StatusCode, "body": string(body)})
					} else {
						s.log().Info("notify", "Server酱 已推送", map[string]any{"event": event, "status": resp.StatusCode})
					}
				}
			}
		}
	}()
}

type notifyView struct {
	Enabled       bool   `json:"enabled"`
	WebhookURL    string `json:"webhookUrl"`
	HasTelegram   bool   `json:"hasTelegram"`
	TelegramToken string `json:"telegramToken,omitempty"` // kept off the wire: only presence is sent
	TelegramChat  string `json:"telegramChat"`
	HasServerChan bool   `json:"hasServerChan"`
}

func notifyViewOf(n store.Notify) notifyView {
	return notifyView{
		Enabled: n.Enabled, WebhookURL: n.WebhookURL,
		HasTelegram: strings.TrimSpace(n.TelegramToken) != "" && strings.TrimSpace(n.TelegramChat) != "",
		TelegramChat: n.TelegramChat,
		HasServerChan: strings.TrimSpace(n.ServerChanKey) != "",
	}
}

func (s *Server) handleSaveNotify(w http.ResponseWriter, r *http.Request) {
	if s.requireAdmin(w, r) == nil {
		return
	}
	var in struct {
		Enabled       bool   `json:"enabled"`
		WebhookURL    string `json:"webhookUrl"`
		TelegramToken string `json:"telegramToken"`
		TelegramChat  string `json:"telegramChat"`
		ServerChanKey string `json:"serverChanKey"`
		ClearTelegram bool   `json:"clearTelegram"`
		ClearServerCh bool   `json:"clearServerChan"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	webhook := strings.TrimSpace(in.WebhookURL)
	if webhook != "" && !strings.HasPrefix(strings.ToLower(webhook), "http://") && !strings.HasPrefix(strings.ToLower(webhook), "https://") {
		writeErr(w, 400, "Webhook 地址需以 http:// 或 https:// 开头")
		return
	}
	_ = s.st.Update(func(d *store.Data) {
		n := &d.Config.Notify
		n.Enabled = in.Enabled
		n.WebhookURL = webhook
		n.TelegramChat = strings.TrimSpace(in.TelegramChat)
		if in.ClearTelegram {
			n.TelegramToken = ""
		} else if t := strings.TrimSpace(in.TelegramToken); t != "" {
			n.TelegramToken = t
		}
		if in.ClearServerCh {
			n.ServerChanKey = ""
		} else if k := strings.TrimSpace(in.ServerChanKey); k != "" {
			n.ServerChanKey = k
		}
	})
	s.log().Info("notify", "通知设置已更新", map[string]any{"enabled": in.Enabled})
	writeJSON(w, 200, map[string]any{"ok": true, "notify": notifyViewOf(s.cfg().Notify)})
}

func (s *Server) handleNotifyTest(w http.ResponseWriter, r *http.Request) {
	if s.requireAdmin(w, r) == nil {
		return
	}
	cfg := s.cfg().Notify
	if !notifyChannelConfigured(cfg) {
		writeJSON(w, 200, map[string]any{"ok": false, "error": "尚未配置任何推送渠道"})
		return
	}
	s.notify("test", "MetaStream 测试通知", "如果你收到这条消息，说明推送配置成功。事件类型：115 登录失效、转存完成/失败、自动计划、求片与订阅、账号即将到期。")
	writeJSON(w, 200, map[string]any{"ok": true, "message": "测试通知已发送，请查看手机/群聊是否收到"})
}

// notifyExpiringAccounts warns once a day about accounts expiring within 3 days.
func (s *Server) notifyExpiringAccounts() {
	users, err := s.st.ListUsers()
	if err != nil {
		return
	}
	now := time.Now()
	today := now.Format("2006-01-02")
	s.libCardsMu.Lock()
	if s.expiryNotified == nil {
		s.expiryNotified = map[string]string{}
	}
	s.libCardsMu.Unlock()
	for i := range users {
		u := &users[i]
		if u.Role == store.RoleAdmin || u.ExpireAt.IsZero() {
			continue
		}
		if u.ExpireAt.Before(now) || u.ExpireAt.After(now.Add(72*time.Hour)) {
			continue
		}
		s.libCardsMu.Lock()
		last := s.expiryNotified[u.ID]
		s.expiryNotified[u.ID] = today
		s.libCardsMu.Unlock()
		if last == today {
			continue
		}
		s.notify("account.expiring", fmt.Sprintf("账号「%s」即将到期", u.Username),
			fmt.Sprintf("到期时间：%s，请及时在「系统设置 → 账号管理」续期。", u.ExpireAt.Format("2006-01-02 15:04")))
	}
}
