package server

import (
	"context"
	"errors"
	"net/http"
	"net/url"
	"regexp"
	"strings"
	"time"

	"meta/internal/cuegateway"
	"meta/internal/media"
	"meta/internal/pan115"
	"meta/internal/pansou"
	"meta/internal/store"
	"meta/internal/tmdb"
)

var accentRe = regexp.MustCompile(`^#[0-9a-fA-F]{6}$`)

type bootstrapResp struct {
	Version string     `json:"version"`
	UI      store.UI   `json:"ui"`
	TMDB    store.TMDB `json:"tmdb"`
	Cue     struct {
		BaseURL  string `json:"baseUrl"`
		HasToken bool   `json:"hasToken"`
		Primary  string `json:"primary"`
		Fallback string `json:"fallback"`
	} `json:"cue"`
	PanSou struct {
		BaseURL       string `json:"baseUrl"`
		EffectiveBase string `json:"effectiveBaseUrl"`
		DefaultBase   string `json:"defaultBaseUrl"`
		HasToken      bool   `json:"hasToken"`
		Disabled      bool   `json:"disabled"`
	} `json:"pansou"`
	Pan115 struct {
		HasCookie   bool              `json:"hasCookie"`
		Account     *store.Account115 `json:"account"`
		Cookie      string            `json:"cookie"`
		AuthExpired bool              `json:"authExpired"`
	} `json:"pan115"`
	Play         store.Play     `json:"play"`
	Mount        string         `json:"mount"`
	CategoryMode string         `json:"categoryMode"`
	HW           *store.HWCache `json:"hw"`
	LibraryCount int            `json:"libraryCount"`
	AutoPlan     store.AutoPlan `json:"autoPlan"`
	Sieve        store.Sieve    `json:"sieve"`
	Notify       notifyView     `json:"notify"`
}

func (s *Server) handleBootstrap(w http.ResponseWriter, r *http.Request) {
	snap := s.st.Snapshot()
	cfg := snap.Config
	resp := bootstrapResp{
		Version: Version, UI: cfg.UI, TMDB: cfg.TMDB, Play: cfg.Play, HW: cfg.Play.HWCache,
		Mount: cfg.Mount, CategoryMode: cfg.CategoryMode,
		LibraryCount: len(snap.Library), AutoPlan: cfg.AutoPlan, Sieve: cfg.Sieve,
		Notify: notifyViewOf(cfg.Notify),
	}
	resp.Cue.BaseURL = cfg.Cue.BaseURL
	resp.Cue.HasToken = cfg.Cue.Token != ""
	resp.Cue.Primary = cuegateway.PrimaryGateway
	resp.Cue.Fallback = cuegateway.FallbackGateway
	resp.PanSou.BaseURL = cfg.PanSou.BaseURL
	resp.PanSou.EffectiveBase = pansou.EffectiveBase(cfg.PanSou.BaseURL, cfg.PanSou.Disabled)
	resp.PanSou.DefaultBase = pansou.DefaultBaseURL
	resp.PanSou.HasToken = cfg.PanSou.Token != ""
	resp.PanSou.Disabled = cfg.PanSou.Disabled
	resp.Pan115.HasCookie = strings.TrimSpace(cfg.Pan115.Cookie) != ""
	resp.Pan115.Account = cfg.Pan115.Account
	resp.Pan115.Cookie = cfg.Pan115.Cookie
	resp.Pan115.AuthExpired = s.pan115AuthExpired()
	if !s.currentIdentity(r).IsAdmin() {
		// Non-admin accounts never receive backend credentials, cookies or
		// auto-plan rules; they only need UI and playback defaults.
		resp.TMDB = store.TMDB{}
		resp.Cue.BaseURL = ""
		resp.Cue.HasToken = false
		resp.PanSou.BaseURL = ""
		resp.PanSou.EffectiveBase = ""
		resp.PanSou.HasToken = false
		resp.PanSou.Disabled = false
		resp.Pan115.HasCookie = false
		resp.Pan115.Account = nil
		resp.Pan115.Cookie = ""
		resp.AutoPlan = store.AutoPlan{}
		resp.Sieve = store.Sieve{}
		resp.Notify = notifyView{}
		resp.Play.SubKey = ""
	}
	writeJSON(w, 200, resp)
}

func (s *Server) handleSaveUI(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Theme   string  `json:"theme"`
		Accent  string  `json:"accent"`
		BgColor *string `json:"bgColor"`
		BgImage *string `json:"bgImage"`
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
	bgColor := ""
	hasBgColor := in.BgColor != nil
	if hasBgColor {
		bgColor = strings.TrimSpace(*in.BgColor)
		if bgColor != "" && !accentRe.MatchString(bgColor) {
			writeErr(w, 400, "背景色格式应为 #RRGGBB，留空表示使用默认背景")
			return
		}
		bgColor = strings.ToLower(bgColor)
	}
	clearBg := in.BgImage != nil && strings.TrimSpace(*in.BgImage) == ""
	_ = s.st.Update(func(d *store.Data) {
		d.Config.UI.Theme = in.Theme
		d.Config.UI.Accent = strings.ToLower(in.Accent)
		if hasBgColor {
			d.Config.UI.BgColor = bgColor
		}
		if clearBg {
			d.Config.UI.BgImage = ""
		}
	})
	if clearBg {
		s.removeBgFiles()
		s.log().Info("audit", "已移除自定义背景图（随外观设置保存）", nil)
	}
	cur := s.cfg().UI
	s.log().Info("audit", "外观设置已保存", map[string]any{
		"theme": cur.Theme, "accent": cur.Accent, "bgColor": cur.BgColor, "glass": cur.BgImage != "",
	})
	writeJSON(w, 200, map[string]any{"ok": true, "ui": cur})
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
	s.log().Info("audit", "TMDB 配置已保存", map[string]any{"hasKey": s.cfg().TMDB.APIKey != "", "hasToken": s.cfg().TMDB.AccessToken != "", "hasProxy": s.cfg().TMDB.Proxy != "", "ip": clientIP(r), "requestId": requestIDFrom(r)})
	writeJSON(w, 200, map[string]any{"ok": true, "tmdb": s.cfg().TMDB})
}

func (s *Server) handleSaveCue(w http.ResponseWriter, r *http.Request) {
	var in struct {
		BaseURL string `json:"baseUrl"`
		Token   string `json:"token"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	base := strings.TrimRight(strings.TrimSpace(in.BaseURL), "/")
	if base != "" && !strings.HasPrefix(base, "https://") {
		writeErr(w, 400, "自定义网关地址须使用 https://")
		return
	}
	// Saving gateway settings never contacts the gateway; changes take effect
	// on the next explicit resource lookup.
	_ = s.st.Update(func(d *store.Data) {
		d.Config.Cue.BaseURL = base
		d.Config.Cue.Token = strings.TrimSpace(in.Token)
	})
	s.clearFindCache()
	s.log().Info("audit", "Cue 网关配置已保存", map[string]any{"baseUrl": base, "hasToken": in.Token != "", "ip": clientIP(r), "requestId": requestIDFrom(r)})
	writeJSON(w, 200, map[string]any{"ok": true, "saved": true, "message": "Cue 网关配置已保存（内置主备镜像自动故障切换）"})
}

func (s *Server) handleSavePanSou(w http.ResponseWriter, r *http.Request) {
	var in struct {
		BaseURL    string `json:"baseUrl"`
		Token      string `json:"token"`
		ClearToken bool   `json:"clearToken"`
		Disabled   bool   `json:"disabled"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	base := strings.TrimRight(strings.TrimSpace(in.BaseURL), "/")
	if base != "" && !strings.HasPrefix(base, "http://") && !strings.HasPrefix(base, "https://") {
		writeErr(w, 400, "PanSou 地址须以 http:// 或 https:// 开头")
		return
	}
	token := strings.TrimSpace(in.Token)
	// 禁用开关优先；留空地址且未禁用时回落到内置公共盘搜。
	// 令牌留空表示保持已保存的令牌，只有显式 clearToken 才清除，避免改地址/开关时误清空授权。
	_ = s.st.Update(func(d *store.Data) {
		d.Config.PanSou.BaseURL = base
		if in.ClearToken {
			d.Config.PanSou.Token = ""
		} else if token != "" {
			d.Config.PanSou.Token = token
		}
		d.Config.PanSou.Disabled = in.Disabled
	})
	s.clearFindCache()
	effective := pansou.EffectiveBase(base, in.Disabled)
	msg := "PanSou 配置已保存"
	if effective == "" {
		msg = "PanSou 已禁用"
	} else if base == "" {
		msg = "PanSou 配置已保存，使用内置地址 " + effective
	}
	hasToken := s.cfg().PanSou.Token != ""
	s.log().Info("audit", "PanSou 配置已保存", map[string]any{
		"baseUrl": base, "effectiveBase": effective, "disabled": in.Disabled,
		"hasToken": hasToken, "ip": clientIP(r), "requestId": requestIDFrom(r),
	})
	writeJSON(w, 200, map[string]any{"ok": true, "saved": true, "message": msg, "effectiveBaseUrl": effective})
}

func (s *Server) handleTestPanSou(w http.ResponseWriter, r *http.Request) {
	cfg := s.cfg().PanSou
	var in struct {
		BaseURL  string `json:"baseUrl"`
		Token    string `json:"token"`
		Disabled *bool  `json:"disabled"`
	}
	if err := decodeBody(r, &in); err == nil {
		if v := strings.TrimSpace(in.BaseURL); v != "" {
			cfg.BaseURL = v
			cfg.Disabled = false
		}
		if v := strings.TrimSpace(in.Token); v != "" {
			cfg.Token = v
		}
		if in.Disabled != nil {
			cfg.Disabled = *in.Disabled
		}
	}
	cl := pansou.New(pansou.EffectiveBase(cfg.BaseURL, cfg.Disabled), cfg.Token)
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	if err := cl.Health(ctx); err != nil {
		writeErr(w, 502, err.Error())
		return
	}
	writeJSON(w, 200, map[string]any{"ok": true, "message": "PanSou 连接正常"})
}

func (s *Server) handleSavePlay(w http.ResponseWriter, r *http.Request) {
	var in struct {
		FFmpeg         string `json:"ffmpeg"`
		FFprobe        string `json:"ffprobe"`
		Encoder        string `json:"encoder"`
		Quality        string `json:"quality"`
		STRMDir        string `json:"strmDir"`
		CacheDir       string `json:"cacheDir"`
		PublicURL      string `json:"publicUrl"`
		DirectFallback bool   `json:"directFallback"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	switch in.Encoder {
	case "auto", "nvenc", "qsv", "vaapi", "amf", "videotoolbox", "software":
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
		// The built-in ffmpeg is always used; path fields are kept only for
		// backwards compatibility, so an omitted/empty value must not wipe them.
		if v := strings.TrimSpace(in.FFmpeg); v != "" {
			p.FFmpeg = v
		}
		if v := strings.TrimSpace(in.FFprobe); v != "" {
			p.FFprobe = v
		}
		p.Encoder = in.Encoder
		p.Quality = in.Quality
		if v := strings.TrimSpace(in.STRMDir); v != "" {
			p.STRMDir = v
		}
		if v := strings.TrimSpace(in.CacheDir); v != "" {
			p.CacheDir = v
		}
		p.PublicURL = strings.TrimRight(strings.TrimSpace(in.PublicURL), "/")
		p.DirectFallback = in.DirectFallback
		// force re-detection on next request
		p.HWCache = nil
	})
	s.clearProbeCache()
	go s.ensureHW(true)
	s.log().Info("audit", "播放设置已保存", map[string]any{"encoder": in.Encoder, "quality": in.Quality, "directFallback": in.DirectFallback, "ip": clientIP(r), "requestId": requestIDFrom(r)})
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
		s.clearPan115AuthError()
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
	s.clearPan115AuthError()
	s.log().Info("audit", "115 Cookie 已保存并验证", map[string]any{"userId": acc.UserID, "ip": clientIP(r), "requestId": requestIDFrom(r)})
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
	ttl := 12 * time.Hour
	if cfg.Play.HWCache != nil && !cfg.Play.HWCache.FFmpegOK {
		// A failed probe (e.g. transient environment issue) must not stick for 12h.
		ttl = 30 * time.Second
	}
	if !force && cfg.Play.HWCache != nil && cfg.Play.HWCache.Platform != "" && cfg.Play.HWCache.FFmpegPath == ff && time.Since(cfg.Play.HWCache.CheckedAt) < ttl {
		return cfg.Play.HWCache
	}
	hw := media.Detect(context.Background(), ff)
	_ = s.st.Update(func(d *store.Data) {
		d.Config.Play.HWCache = hw
		// Built-in binaries are resolved automatically on every start, so never
		// persist their extracted path into the config file.
		if ff != "" && !media.IsBundled(ff) && d.Config.Play.FFmpeg == "" {
			d.Config.Play.FFmpeg = ff
		}
		if fp != "" && !media.IsBundled(fp) && d.Config.Play.FFprobe == "" {
			d.Config.Play.FFprobe = fp
		}
	})
	s.clearProbeCache()
	return hw
}

func (s *Server) handleHW(w http.ResponseWriter, r *http.Request) {
	cfg := s.cfg()
	if cfg.Play.HWCache != nil && cfg.Play.HWCache.Platform != "" && cfg.Play.HWCache.FFmpegPath == resolveFFmpegCfg(cfg) {
		if cfg.Play.HWCache.FFmpegOK || time.Since(cfg.Play.HWCache.CheckedAt) < 30*time.Second {
			writeJSON(w, 200, cfg.Play.HWCache)
			return
		}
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

func (s *Server) handleQRChannels(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, 200, map[string]any{"channels": pan115.QRChannels})
}

func (s *Server) handleQRStart(w http.ResponseWriter, r *http.Request) {
	var in struct {
		App string `json:"app"`
	}
	_ = decodeBody(r, &in)
	app := strings.TrimSpace(in.App)
	if app == "" {
		app = r.URL.Query().Get("app")
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	sess, err := pan115.QRStart(ctx, app)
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
		"uid":      sess.UID,
		"app":      sess.App,
		"image":    "/api/115/qrcode/image?uid=" + url.QueryEscape(sess.UID) + "&app=" + url.QueryEscape(sess.App),
		"qrcode":   sess.QRCode,
		"channels": pan115.QRChannels,
	})
}

func (s *Server) handleQRImage(w http.ResponseWriter, r *http.Request) {
	uid := r.URL.Query().Get("uid")
	if uid == "" {
		http.Error(w, "missing uid", 400)
		return
	}
	app := r.URL.Query().Get("app")
	if app == "" {
		s.qrMu.Lock()
		if sess := s.qr[uid]; sess != nil {
			app = sess.App
		}
		s.qrMu.Unlock()
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	img, err := pan115.QRImage(ctx, uid, app)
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
	s.clearPan115AuthError()
	s.qrMu.Lock()
	delete(s.qr, uid)
	s.qrMu.Unlock()
	writeJSON(w, 200, map[string]any{"status": 2, "done": true, "cookieSaved": strings.TrimSpace(cookie) != "", "account": acc})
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
		s.markPan115AuthError(err)
		msg := err.Error()
		authErr := pan115.IsAuthError(err)
		if authErr {
			msg = pan115LoginRequiredMsg
		}
		writeJSON(w, 200, map[string]any{"account": cfg.Pan115.Account, "stale": true, "warning": msg, "authExpired": authErr})
		return
	}
	s.clearPan115AuthError()
	acc := toAccount115(info)
	_ = s.st.Update(func(d *store.Data) {
		d.Config.Pan115.Account = acc
	})
	writeJSON(w, 200, map[string]any{"account": acc, "stale": false, "authExpired": false})
}

func (s *Server) handleLogout(w http.ResponseWriter, r *http.Request) {
	_ = s.st.Update(func(d *store.Data) {
		d.Config.Pan115.Cookie = ""
		d.Config.Pan115.Account = nil
		d.Config.MountCID = ""
	})
	s.clearPan115AuthError()
	writeJSON(w, 200, map[string]any{"ok": true})
}

func (s *Server) tmdbClient() (*tmdb.Client, error) {
	cfg := s.cfg().TMDB
	if cfg.APIKey == "" && cfg.AccessToken == "" {
		return nil, errors.New("尚未配置 TMDB API Key 或访问令牌")
	}
	return tmdb.New(cfg.APIBase, cfg.ImageBase, cfg.APIKey, cfg.AccessToken, cfg.Language, cfg.Proxy)
}

// handleSaveSieve stores the content-sieve configuration (ads / tiny video
// filtering thresholds and custom keywords).
func (s *Server) handleSaveSieve(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Enabled        bool     `json:"enabled"`
		Mode           string   `json:"mode"`
		MovieMinMB     int      `json:"movieMinMB"`
		EpisodeMinMB   int      `json:"episodeMinMB"`
		MinDurationSec int      `json:"minDurationSec"`
		Keywords       []string `json:"keywords"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	mode := strings.ToLower(strings.TrimSpace(in.Mode))
	if mode != "mark" && mode != "block" {
		mode = "block"
	}
	clamp := func(v, lo, hi int) int {
		if v < lo {
			return lo
		}
		if v > hi {
			return hi
		}
		return v
	}
	movieMB := clamp(in.MovieMinMB, 10, 100*1024)
	epMB := clamp(in.EpisodeMinMB, 5, 100*1024)
	durSec := clamp(in.MinDurationSec, 5, 3600)
	seen := map[string]bool{}
	keywords := make([]string, 0, len(in.Keywords))
	for _, kw := range in.Keywords {
		kw = strings.TrimSpace(kw)
		if kw == "" || len([]rune(kw)) > 40 {
			continue
		}
		key := strings.ToLower(kw)
		if seen[key] {
			continue
		}
		seen[key] = true
		if len(keywords) >= 100 {
			break
		}
		keywords = append(keywords, kw)
	}
	_ = s.st.Update(func(d *store.Data) {
		d.Config.Sieve = store.Sieve{
			Configured:     true,
			Enabled:        in.Enabled,
			Mode:           mode,
			MovieMinMB:     movieMB,
			EpisodeMinMB:   epMB,
			MinDurationSec: durSec,
			Keywords:       keywords,
		}
	})
	s.log().Info("sieve", "内容筛选设置已更新", map[string]any{
		"enabled": in.Enabled, "mode": mode, "movieMinMB": movieMB, "episodeMinMB": epMB, "minDurationSec": durSec, "keywords": len(keywords),
	})
	writeJSON(w, 200, map[string]any{"ok": true, "sieve": s.cfg().Sieve})
}
