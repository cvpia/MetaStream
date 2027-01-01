package server

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strings"
	"time"

	"meta/internal/store"
)

var notifyHTTP = &http.Client{Timeout: 10 * time.Second}

// reUnknownVar strips leftover {{...}} placeholders that no variable filled.
var reUnknownVar = regexp.MustCompile(`\{\{[^{}]*\}\}`)

// notifyChannelConfigured reports whether at least one push channel is set up
// and enabled.
func notifyChannelConfigured(n store.Notify) bool {
	if !n.Enabled {
		return false
	}
	return strings.TrimSpace(n.WebhookURL) != "" ||
		(strings.TrimSpace(n.TelegramToken) != "" && strings.TrimSpace(n.TelegramChat) != "") ||
		strings.TrimSpace(n.ServerChanKey) != "" ||
		strings.TrimSpace(n.BarkKey) != ""
}

// NotifyEventDesc describes one pushable event for the settings UI.
type NotifyEventDesc struct {
	Event string `json:"event"`
	Label string `json:"label"`
	Vars  string `json:"vars"` // human-readable variable list for the hint line
}

// notifyEventDescs is the ordered event catalogue shown in settings.
var notifyEventDescs = []NotifyEventDesc{
	{"transfer.completed", "入库完成（转存 / 云下载成功）", "title count category path"},
	{"transfer.failed", "转存 / 云下载失败", "title error"},
	{"pan115.expired", "115 登录失效", "（无变量）"},
	{"request.done", "求片完成", "title message"},
	{"request.failed", "求片失败", "title message"},
	{"subscription.done", "订阅已入库", "title message"},
	{"account.expiring", "账号即将到期", "username expireAt"},
	{"update.available", "发现新版本", "current latest url name notes"},
	{"test", "测试通知", "（无变量）"},
}

// notifyTemplateDefaults are the built-in MoviePilot-style templates. The
// first line is the push title, the remainder is the body (Server酱 desp /
// Telegram text / webhook "text").
var notifyTemplateDefaults = map[string]string{
	"transfer.completed": "✅ 入库完成：《{{title}}》\n📦 已入库 {{count}} 个文件\n📁 目录：{{path}}",
	"transfer.failed":    "❌ 转存失败：《{{title}}》\n💬 原因：{{error}}",
	"pan115.expired":     "⚠️ 115 网盘登录已失效\n请管理员到「系统设置 → 115 网盘」重新扫码登录，否则入库 / 播放会持续失败。",
	"request.done":       "✅ 求片已完成：《{{title}}》\n{{message}}",
	"request.failed":     "❌ 求片失败：《{{title}}》\n{{message}}",
	"subscription.done":  "📮 订阅已入库：《{{title}}》\n{{message}}",
	"account.expiring":   "⏰ 账号「{{username}}」即将到期\n到期时间：{{expireAt}}，请及时在「账号管理」续期。",
	"update.available":   "🚀 MetaStream 新版本 {{latest}} 已发布\n当前版本：{{current}}\n更新说明：{{notes}}\n查看与下载：{{url}}",
	"test":               "MetaStream 测试通知\n如果你收到这条消息，说明推送配置成功。覆盖事件：入库 / 转存失败 / 115 失效 / 求片 / 订阅 / 账号到期 / 新版本发布。",
}

// renderNotifyTemplate fills a template for one event: the first line becomes
// the push title, the rest the body. Unknown vars render as empty strings.
func renderNotifyTemplate(event string, custom map[string]string, vars map[string]string) (string, string) {
	tpl := strings.TrimSpace(custom[event])
	if tpl == "" {
		tpl = strings.TrimSpace(notifyTemplateDefaults[event])
	}
	if tpl == "" {
		return "", ""
	}
	lines := strings.SplitN(tpl, "\n", 2)
	title := strings.TrimSpace(lines[0])
	body := ""
	if len(lines) == 2 {
		body = strings.TrimSpace(lines[1])
	}
	pairs := make([]string, 0, len(vars)*2)
	for k, v := range vars {
		pairs = append(pairs, "{{"+k+"}}", v)
	}
	repl := strings.NewReplacer(pairs...)
	title = repl.Replace(title)
	body = repl.Replace(body)
	// Unknown placeholders render as empty, matching the settings hint.
	title = reUnknownVar.ReplaceAllString(title, "")
	body = reUnknownVar.ReplaceAllString(body, "")
	return strings.TrimSpace(title), strings.TrimSpace(body)
}

// notifyEvent renders the configured (or default) template for the event and
// dispatches it to every configured push channel. Delivery is best-effort and
// asynchronous so it never blocks playback or transfers.
func (s *Server) notifyEvent(event string, vars map[string]string) {
	cfg := s.cfg().Notify
	if !cfg.Enabled {
		return
	}
	if !notifyChannelConfigured(cfg) {
		return
	}
	title, desp := renderNotifyTemplate(event, cfg.Templates, vars)
	if title == "" {
		return
	}
	s.notifyRaw(event, title, desp)
}

// notifyRaw dispatches an already-rendered message to every configured push
// channel: a generic JSON Webhook, a Telegram bot and Server酱. Best-effort
// and asynchronous so it never blocks playback or transfers.
func (s *Server) notifyRaw(event, title, desp string) {
	cfg := s.cfg().Notify
	if !cfg.Enabled || !notifyChannelConfigured(cfg) {
		return
	}
	webhook := strings.TrimSpace(cfg.WebhookURL)
	tgToken, tgChat := strings.TrimSpace(cfg.TelegramToken), strings.TrimSpace(cfg.TelegramChat)
	scKey := strings.TrimSpace(cfg.ServerChanKey)
	barkKey := strings.TrimSpace(cfg.BarkKey)
	barkServer := strings.TrimSpace(cfg.BarkServer)
	if barkServer == "" {
		barkServer = "https://api.day.app"
	}
	msg := title
	if desp != "" {
		msg += "\n" + desp
	}
	go func() {
		ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cancel()
		if webhook != "" {
			payload, _ := json.Marshal(map[string]any{
				"event": event, "title": title, "text": desp, "message": msg,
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
			form := url.Values{"title": {title}, "desp": {desp}}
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
		if barkKey != "" {
			// Bark: POST {server}/push with device_key (default server api.day.app).
			payload, _ := json.Marshal(map[string]any{
				"device_key": barkKey, "title": title, "body": desp, "group": "MetaStream",
			})
			endpoint := strings.TrimRight(barkServer, "/") + "/push"
			req, err := http.NewRequestWithContext(ctx, http.MethodPost, endpoint, bytes.NewReader(payload))
			if err == nil {
				req.Header.Set("Content-Type", "application/json; charset=utf-8")
				if resp, derr := notifyHTTP.Do(req); derr != nil {
					s.log().Warn("notify", "Bark 推送失败", map[string]any{"event": event, "error": derr.Error()})
				} else {
					body, _ := io.ReadAll(io.LimitReader(resp.Body, 512))
					resp.Body.Close()
					if resp.StatusCode >= 300 {
						s.log().Warn("notify", "Bark 返回非 2xx", map[string]any{"event": event, "status": resp.StatusCode, "body": string(body)})
					} else {
						s.log().Info("notify", "Bark 已推送", map[string]any{"event": event, "status": resp.StatusCode})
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
	HasBark       bool   `json:"hasBark"`
	BarkServer    string `json:"barkServer"`
	// Templates is the effective (configured or default) template per event;
	// TemplateDefaults exposes the built-ins for the "恢复默认" button.
	Templates        map[string]string `json:"templates"`
	TemplateDefaults map[string]string `json:"templateDefaults"`
	Events           []NotifyEventDesc `json:"events"`
}

func notifyViewOf(n store.Notify) notifyView {
	effective := map[string]string{}
	for _, d := range notifyEventDescs {
		effective[d.Event] = notifyTemplateDefaults[d.Event]
	}
	for k, v := range n.Templates {
		if strings.TrimSpace(v) != "" {
			effective[k] = v
		}
	}
	return notifyView{
		Enabled: n.Enabled, WebhookURL: n.WebhookURL,
		HasTelegram: strings.TrimSpace(n.TelegramToken) != "" && strings.TrimSpace(n.TelegramChat) != "",
		TelegramChat: n.TelegramChat,
		HasServerChan: strings.TrimSpace(n.ServerChanKey) != "",
		HasBark:       strings.TrimSpace(n.BarkKey) != "",
		BarkServer:    n.BarkServer,
		Templates:        effective,
		TemplateDefaults: notifyTemplateDefaults,
		Events:           notifyEventDescs,
	}
}

func (s *Server) handleSaveNotify(w http.ResponseWriter, r *http.Request) {
	if s.requireAdmin(w, r) == nil {
		return
	}
	var in struct {
		Enabled       bool              `json:"enabled"`
		WebhookURL    string            `json:"webhookUrl"`
		TelegramToken string            `json:"telegramToken"`
		TelegramChat  string            `json:"telegramChat"`
		ServerChanKey string            `json:"serverChanKey"`
		BarkKey       string            `json:"barkKey"`
		BarkServer    string            `json:"barkServer"`
		ClearTelegram bool              `json:"clearTelegram"`
		ClearServerCh bool              `json:"clearServerChan"`
		ClearBark     bool              `json:"clearBark"`
		Templates     map[string]string `json:"templates"`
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
	barkSrv := strings.TrimRight(strings.TrimSpace(in.BarkServer), "/")
	if barkSrv != "" && !strings.HasPrefix(strings.ToLower(barkSrv), "http://") && !strings.HasPrefix(strings.ToLower(barkSrv), "https://") {
		writeErr(w, 400, "Bark 服务器地址需以 http:// 或 https:// 开头")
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
		if in.ClearBark {
			n.BarkKey = ""
		} else if k := strings.TrimSpace(in.BarkKey); k != "" {
			n.BarkKey = k
		}
		n.BarkServer = barkSrv
		// Templates: non-empty values are stored, empty values (or values that
		// equal the default) fall back to the built-in default.
		merged := map[string]string{}
		for k, v := range n.Templates {
			if strings.TrimSpace(v) != "" {
				merged[k] = v
			}
		}
		for k, v := range in.Templates {
			v = strings.TrimSpace(v)
			if v == "" || v == notifyTemplateDefaults[k] {
				delete(merged, k)
			} else {
				merged[k] = v
			}
		}
		if len(merged) == 0 {
			merged = nil
		}
		n.Templates = merged
	})
	s.log().Info("notify", "通知设置已更新", map[string]any{"enabled": in.Enabled, "templates": len(s.cfg().Notify.Templates)})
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
	s.notifyEvent("test", nil)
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
		s.notifyEvent("account.expiring", map[string]string{
			"username": u.Username,
			"expireAt": u.ExpireAt.Format("2006-01-02 15:04"),
		})
	}
}

