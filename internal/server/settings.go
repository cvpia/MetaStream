package server

import (
	"context"
	"errors"
	"net/http"
	"regexp"
	"strings"
	"time"

	"meta/internal/jying"
	"meta/internal/media"
	"meta/internal/pan115"
	"meta/internal/store"
	"meta/internal/tmdb"
)

var accentRe = regexp.MustCompile(`^#[0-9a-fA-F]{6}$`)

type bootstrapResp struct {
	Version  string      `json:"version"`
	UI       store.UI    `json:"ui"`
	TMDB     store.TMDB  `json:"tmdb"`
	JYing    store.JYing `json:"jying"`
	Pan115   struct {
		HasCookie bool               `json:"hasCookie"`
		Account   *store.Account115  `json:"account"`
		Cookie    string             `json:"cookie"`
	} `json:"pan115"`
	Play         store.Play `json:"play"`
	HW           *store.HWCache `json:"hw"`
	LibraryCount int        `json:"libraryCount"`
}

func (s *Server) handleBootstrap(w http.ResponseWriter, r *http.Request) {
	snap := s.st.Snapshot()
	cfg := snap.Config
	resp := bootstrapResp{
		Version: Version, UI: cfg.UI, TMDB: cfg.TMDB, JYing: cfg.JYing, Play: cfg.Play, HW: cfg.Play.HWCache,
		LibraryCount: len(snap.Library),
	}
	resp.Pan115.HasCookie = strings.TrimSpace(cfg.Pan115.Cookie) != ""
	resp.Pan115.Account = cfg.Pan115.Account
	resp.Pan115.Cookie = cfg.Pan115.Cookie
	writeJSON(w, 200, resp)
}

func (s *Server) handleSaveUI(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Theme  string `json:"theme"`
		Accent string `json:"accent"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	if in.Theme != "dark" && in.Theme != "light" && in.Theme != "system" {
		writeErr(w, 400, "主题只能是 dark / light / system")
		return
	}
	if !accentRe.MatchString(in.Accent) {
		writeErr(w, 400, "主题色格式应为 #RRGGBB")
		return
	}
	_ = s.st.Update(func(d *store.Data) {
		d.Config.UI.Theme = in.Theme
		d.Config.UI.Accent = strings.ToLower(in.Accent)
	})
	writeJSON(w, 200, map[string]any{"ok": true, "ui": s.cfg().UI})
}

func (s *Server) handleSaveTMDB(w http.ResponseWriter, r *http.Request) {
	var in struct {
		APIKey      string `json:"apiKey"`
		AccessToken string `json:"accessToken"`
		Proxy       string `json:"proxy"`
		APIBase     string `json:"apiBase"`
		ImageBase   string `json:"imageBase"`
		Language    string `json:"language"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	proxy := strings.TrimSpace(in.Proxy)
	if proxy != "" {
		if !strings.HasPrefix(proxy, "http://") && !strings.HasPrefix(proxy, "https://") && !strings.HasPrefix(proxy, "socks5://") {
			writeErr(w, 400, "代理地址需以 http:// 或 https:// 开头，例如 http://127.0.0.1:7890")
			return
		}
	}
	_, err := tmdb.New(in.APIBase, in.ImageBase, in.APIKey, in.AccessToken, in.Language, proxy)
	if err != nil {
		writeErr(w, 400, err.Error())
		return
	}
	_ = s.st.Update(func(d *store.Data) {
		c := &d.Config.TMDB
		c.APIKey = strings.TrimSpace(in.APIKey)
		c.AccessToken = strings.TrimSpace(in.AccessToken)
		c.Proxy = proxy
		if v := strings.TrimSpace(in.APIBase); v != "" {
			c.APIBase = v
		} else {
			c.APIBase = "https://api.themoviedb.org/3"
		}
		if v := strings.TrimSpace(in.ImageBase); v != "" {
			c.ImageBase = v
		} else {
			c.ImageBase = "https://image.tmdb.org/t/p"
		}
		if v := strings.TrimSpace(in.Language); v != "" {
			c.Language = v
		} else {
			c.Language = "zh-CN"
		}
	})
	writeJSON(w, 200, map[string]any{"ok": true, "tmdb": s.cfg().TMDB})
}

func (s *Server) handleSaveJYing(w http.ResponseWriter, r *http.Request) {
	var in struct {
		BaseURL string `json:"baseUrl"`
		APIKey  string `json:"apiKey"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	_ = s.st.Update(func(d *store.Data) {
		d.Config.JYing.APIKey = strings.TrimSpace(in.APIKey)
		if v := strings.TrimRight(strings.TrimSpace(in.BaseURL), "/"); v != "" {
			d.Config.JYing.BaseURL = v
		} else {
			d.Config.JYing.BaseURL = "https://www.jying.top"
		}
	})
	writeJSON(w, 200, map[string]any{"ok": true, "jying": s.cfg().JYing})
}

func (s *Server) handleSavePlay(w http.ResponseWriter, r *http.Request) {
	var in struct {
		FFmpeg    string `json:"ffmpeg"`
		FFprobe   string `json:"ffprobe"`
		Encoder   string `json:"encoder"`
		Quality   string `json:"quality"`
		STRMDir   string `json:"strmDir"`
		CacheDir  string `json:"cacheDir"`
		PublicURL string `json:"publicUrl"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	switch in.Encoder {
	case "auto", "nvenc", "qsv", "amf", "videotoolbox", "software":
	default:
		writeErr(w, 400, "不支持的编码器选项")
		return
	}
	switch in.Quality {
	case "original", "1080", "720", "480":
	default:
		writeErr(w, 400, "不支持的画质选项")
		return
	}
	_ = s.st.Update(func(d *store.Data) {
		p := &d.Config.Play
		p.FFmpeg = strings.TrimSpace(in.FFmpeg)
		p.FFprobe = strings.TrimSpace(in.FFprobe)
		p.Encoder = in.Encoder
		p.Quality = in.Quality
		if v := strings.TrimSpace(in.STRMDir); v != "" {
			p.STRMDir = v
		}
		if v := strings.TrimSpace(in.CacheDir); v != "" {
			p.CacheDir = v
		}
		p.PublicURL = strings.TrimRight(strings.TrimSpace(in.PublicURL), "/")
		// force re-detection on next request
		p.HWCache = nil
	})
	s.clearProbeCache()
	go s.ensureHW(true)
	writeJSON(w, 200, map[string]any{"ok": true, "play": s.cfg().Play})
}

func (s *Server) handleSavePanCookie(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Cookie string `json:"cookie"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	cookie := strings.TrimSpace(in.Cookie)
	if cookie == "" {
		_ = s.st.Update(func(d *store.Data) {
			d.Config.Pan115.Cookie = ""
			d.Config.Pan115.Account = nil
			d.Config.MountCID = ""
		})
		writeJSON(w, 200, map[string]any{"ok": true, "account": nil})
		return
	}
	// Normalize cookie: strip "Cookie:" prefix and newlines.
	cookie = strings.TrimPrefix(cookie, "Cookie:")
	cookie = strings.ReplaceAll(cookie, "\n", "")
	client := pan115.New(cookie)
	if !client.HasCredential() {
		writeErr(w, 400, "Cookie 需包含 UID、CID、SEID（KID 可选）")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	info, err := client.Account(ctx)
	if err != nil {
		writeErr(w, 400, "Cookie 校验失败："+err.Error())
		return
	}
	acc := toAccount115(info)
	_ = s.st.Update(func(d *store.Data) {
		d.Config.Pan115.Cookie = cookie
		d.Config.Pan115.Account = acc
		d.Config.MountCID = ""
	})
	writeJSON(w, 200, map[string]any{"ok": true, "account": acc})
}

func toAccount115(a *pan115.AccountInfo) *store.Account115 {
	if a == nil {
		return nil
	}
	return &store.Account115{
		UserID: a.UserID, UserName: a.UserName, Face: a.Face, VIP: a.VIP, Forever: a.Forever,
		Expire: a.Expire, SpaceTotal: a.SpaceTotal, SpaceUse: a.SpaceUse, SpaceRemain: a.SpaceRemain,
		UpdatedAt: time.Now(),
	}
}

func (s *Server) handleTMDBPing(w http.ResponseWriter, r *http.Request) {
	c, err := s.tmdbClient()
	if err != nil {
		writeJSON(w, 200, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 25*time.Second)
	defer cancel()
	d, err := c.Ping(ctx)
	if err != nil {
		writeJSON(w, 200, map[string]any{"ok": false, "latencyMs": d.Milliseconds(), "error": err.Error()})
		return
	}
	writeJSON(w, 200, map[string]any{"ok": true, "latencyMs": d.Milliseconds(), "message": "TMDB 连接正常"})
}

func (s *Server) handleJYingPing(w http.ResponseWriter, r *http.Request) {
	cfg := s.cfg().JYing
	client := jying.New(cfg.BaseURL, cfg.APIKey)
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	d, err := client.Ping(ctx)
	if err != nil {
		writeJSON(w, 200, map[string]any{"ok": false, "latencyMs": d.Milliseconds(), "error": err.Error()})
		return
	}
	writeJSON(w, 200, map[string]any{"ok": true, "latencyMs": d.Milliseconds(), "message": "聚影 API 认证成功"})
}

func (s *Server) clearProbeCache() {
	s.probeMu.Lock()
	s.probes = map[string]*probeEntry{}
	s.probeMu.Unlock()
}

func (s *Server) ensureHW(force bool) *store.HWCache {
	s.hwMu.Lock()
	defer s.hwMu.Unlock()
	cfg := s.cfg()
	ff, fp := media.FindFFmpeg(cfg.Play.FFmpeg, cfg.Play.FFprobe)
	if !force && cfg.Play.HWCache != nil && cfg.Play.HWCache.FFmpegPath == ff && time.Since(cfg.Play.HWCache.CheckedAt) < 12*time.Hour {
		return cfg.Play.HWCache
	}
	hw := media.Detect(context.Background(), ff)
	_ = s.st.Update(func(d *store.Data) {
		d.Config.Play.HWCache = hw
		if ff != "" && d.Config.Play.FFmpeg == "" {
			d.Config.Play.FFmpeg = ff
		}
		if fp != "" && d.Config.Play.FFprobe == "" {
			d.Config.Play.FFprobe = fp
		}
	})
	s.clearProbeCache()
	return hw
}

func (s *Server) handleHW(w http.ResponseWriter, r *http.Request) {
	cfg := s.cfg()
	if cfg.Play.HWCache != nil && cfg.Play.HWCache.FFmpegPath == resolveFFmpegCfg(cfg) {
		writeJSON(w, 200, cfg.Play.HWCache)
		return
	}
	writeJSON(w, 200, s.ensureHW(false))
}

func resolveFFmpegCfg(cfg store.Config) string {
	ff, _ := media.FindFFmpeg(cfg.Play.FFmpeg, cfg.Play.FFprobe)
	return ff
}

func (s *Server) handleHWRefresh(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, 200, s.ensureHW(true))
}

// ---------- 115 ----------

func (s *Server) client115() *pan115.Client {
	return pan115.New(s.cfg().Pan115.Cookie)
}

func (s *Server) handleQRStart(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	sess, err := pan115.QRStart(ctx)
	if err != nil {
		writeErr(w, 502, "获取 115 登录二维码失败："+err.Error())
		return
	}
	s.qrMu.Lock()
	s.qr[sess.UID] = sess
	// GC old sessions
	for k, v := range s.qr {
		if time.Since(time.Unix(v.Time, 0)) > 10*time.Minute {
			delete(s.qr, k)
		}
	}
	s.qrMu.Unlock()
	writeJSON(w, 200, map[string]any{
		"uid":    sess.UID,
		"image":  "/api/115/qrcode/image?uid=" + sess.UID,
		"qrcode": sess.QRCode,
	})
}

func (s *Server) handleQRImage(w http.ResponseWriter, r *http.Request) {
	uid := r.URL.Query().Get("uid")
	if uid == "" {
		http.Error(w, "missing uid", 400)
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	img, err := pan115.QRImage(ctx, uid)
	if err != nil || len(img) == 0 {
		http.Error(w, "fetch qrcode failed", 502)
		return
	}
	w.Header().Set("Content-Type", "image/png")
	w.Header().Set("Cache-Control", "no-store")
	_, _ = w.Write(img)
}

func (s *Server) handleQRStatus(w http.ResponseWriter, r *http.Request) {
	uid := r.URL.Query().Get("uid")
	s.qrMu.Lock()
	sess := s.qr[uid]
	s.qrMu.Unlock()
	if sess == nil {
		writeJSON(w, 200, map[string]any{"status": -1, "msg": "二维码已过期，请重新获取"})
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 48*time.Second)
	defer cancel()
	st, err := pan115.QRStatus(ctx, sess)
	if err != nil {
		writeJSON(w, 200, map[string]any{"status": 0, "msg": err.Error(), "retry": true})
		return
	}
	if st.Status != 2 {
		if st.Status == -1 || st.Status == -2 {
			s.qrMu.Lock()
			delete(s.qr, uid)
			s.qrMu.Unlock()
		}
		writeJSON(w, 200, map[string]any{"status": st.Status, "msg": st.Msg})
		return
	}
	cookie, err := pan115.QRLogin(ctx, sess)
	if err != nil {
		writeJSON(w, 200, map[string]any{"status": 0, "msg": "登录失败：" + err.Error(), "retry": true})
		return
	}
	client := pan115.New(cookie)
	var acc *store.Account115
	if info, err := client.Account(ctx); err == nil {
		acc = toAccount115(info)
	}
	_ = s.st.Update(func(d *store.Data) {
		d.Config.Pan115.Cookie = cookie
		d.Config.Pan115.Account = acc
		d.Config.MountCID = ""
	})
	s.qrMu.Lock()
	delete(s.qr, uid)
	s.qrMu.Unlock()
	writeJSON(w, 200, map[string]any{"status": 2, "done": true, "account": acc})
}

func (s *Server) handleAccount(w http.ResponseWriter, r *http.Request) {
	cfg := s.cfg()
	if strings.TrimSpace(cfg.Pan115.Cookie) == "" {
		writeErr(w, 400, "尚未登录 115 账号")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	info, err := s.client115().Account(ctx)
	if err != nil {
		writeJSON(w, 200, map[string]any{"account": cfg.Pan115.Account, "stale": true, "warning": err.Error()})
		return
	}
	acc := toAccount115(info)
	_ = s.st.Update(func(d *store.Data) {
		d.Config.Pan115.Account = acc
	})
	writeJSON(w, 200, map[string]any{"account": acc, "stale": false})
}

func (s *Server) handleLogout(w http.ResponseWriter, r *http.Request) {
	_ = s.st.Update(func(d *store.Data) {
		d.Config.Pan115.Cookie = ""
		d.Config.Pan115.Account = nil
		d.Config.MountCID = ""
	})
	writeJSON(w, 200, map[string]any{"ok": true})
}

func (s *Server) tmdbClient() (*tmdb.Client, error) {
	cfg := s.cfg().TMDB
	if cfg.APIKey == "" && cfg.AccessToken == "" {
		return nil, errors.New("尚未配置 TMDB API Key 或访问令牌")
	}
	return tmdb.New(cfg.APIBase, cfg.ImageBase, cfg.APIKey, cfg.AccessToken, cfg.Language, cfg.Proxy)
}
