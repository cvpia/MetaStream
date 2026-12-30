package pan115

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

// UserAgent used for 115 web APIs. 115's WAF returns HTTP 405 for the old
// "115Browser" UA on /share/snap, so use a standard browser UA instead.
const UserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

// flexInt tolerates JSON numbers and numeric strings.
type flexInt int64

func (f *flexInt) UnmarshalJSON(b []byte) error {
	s := strings.Trim(string(b), `"`)
	if s == "" || s == "null" || s == "false" {
		*f = 0
		return nil
	}
	if v, err := strconv.ParseFloat(s, 64); err == nil {
		*f = flexInt(int64(v))
		return nil
	}
	*f = 0
	return nil
}

type flexStr string

func (f *flexStr) UnmarshalJSON(b []byte) error {
	raw := strings.TrimSpace(string(b))
	if raw == "" || raw == "null" {
		*f = ""
		return nil
	}
	if strings.HasPrefix(raw, `"`) {
		var s string
		if err := json.Unmarshal(b, &s); err == nil {
			*f = flexStr(s)
		} else {
			*f = flexStr(strings.Trim(raw, `"`))
		}
		return nil
	}
	if raw == "true" {
		*f = "1"
		return nil
	}
	if raw == "false" {
		*f = "0"
		return nil
	}
	// Numeric JSON value (cid / fid may arrive unquoted).
	*f = flexStr(raw)
	return nil
}

// flexBool tolerates 115's mixed boolean encodings (true/false, 1/0, "1"/"0").
type flexBool bool

func (f *flexBool) UnmarshalJSON(b []byte) error {
	s := strings.Trim(string(b), `"`)
	switch strings.ToLower(strings.TrimSpace(s)) {
	case "true", "1", "yes":
		*f = true
	default:
		*f = false
	}
	return nil
}

type basicResp struct {
	State   flexBool `json:"state"`
	Code    flexInt  `json:"code"`
	Errno   flexInt  `json:"errno"`
	ErrNo   flexInt  `json:"errNo"`
	Message string   `json:"message"`
	Msg     string   `json:"msg"`
	Error   string   `json:"error"`
}

// CodeError is an API-level failure returned by 115 with its numeric errno.
type CodeError struct {
	Code int64
	Msg  string
}

func (e *CodeError) Error() string {
	return fmt.Sprintf("115: %s (code=%d)", e.Msg, e.Code)
}

// IsAuthError reports whether err means the 115 cookie is missing, expired or
// rejected. Callers should stop treating this as a transient CDN/UA failure
// and prompt the administrator to log in again (QR / new cookie).
func IsAuthError(err error) bool {
	if err == nil {
		return false
	}
	var ce *CodeError
	if errors.As(err, &ce) {
		switch ce.Code {
		case 99, 401, 990001, 990002:
			return true
		}
		// 115 uses several "not logged in" messages across endpoints.
		if strings.Contains(ce.Msg, "重新登录") || strings.Contains(ce.Msg, "未登录") ||
			strings.Contains(ce.Msg, "请先登录") || strings.Contains(ce.Msg, "登录失效") ||
			strings.Contains(ce.Msg, "登录已过期") {
			return true
		}
	}
	msg := err.Error()
	for _, k := range []string{"请重新登录", "重新登录", "未登录", "请先登录", "登录已失效", "登录失效", "登录已过期"} {
		if strings.Contains(msg, k) {
			return true
		}
	}
	return false
}

func (r *basicResp) err() error {
	if bool(r.State) {
		return nil
	}
	if r.Code == 0 && r.Errno == 0 && r.ErrNo == 0 && r.Message == "" && r.Msg == "" && r.Error == "" {
		return nil
	}
	msg := r.Message
	if msg == "" {
		msg = r.Msg
	}
	if msg == "" {
		msg = r.Error
	}
	code := int64(r.Code)
	if code == 0 {
		code = int64(r.Errno)
	}
	if code == 0 {
		code = int64(r.ErrNo)
	}
	if msg == "" {
		msg = "请求失败"
	}
	return &CodeError{Code: code, Msg: msg}
}

// Client is a minimal 115 pan client.
type Client struct {
	mu     sync.RWMutex
	uid    string
	cid    string
	seid   string
	kid    string
	cookie string
	hc     *http.Client
}

// New creates a client from a cookie string (UID=..; CID=..; SEID=..; KID=..).
func New(cookie string) *Client {
	c := &Client{hc: &http.Client{Timeout: 30 * time.Second}}
	c.SetCookie(cookie)
	return c
}

// SetCookie parses and stores the credential.
// SetHTTPClient allows tests to inject a custom transport.
func (c *Client) SetHTTPClient(hc *http.Client) {
	if hc != nil {
		c.hc = hc
	}
}

func (c *Client) SetCookie(cookie string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.cookie = strings.TrimSpace(cookie)
	c.uid, c.cid, c.seid, c.kid = "", "", "", ""
	for _, part := range strings.Split(c.cookie, ";") {
		kv := strings.SplitN(strings.TrimSpace(part), "=", 2)
		if len(kv) != 2 {
			continue
		}
		switch strings.ToUpper(strings.TrimSpace(kv[0])) {
		case "UID":
			c.uid = kv[1]
		case "CID":
			c.cid = kv[1]
		case "SEID":
			c.seid = kv[1]
		case "KID":
			c.kid = kv[1]
		}
	}
}

// HasCredential reports whether the client has a plausibly usable cookie.
func (c *Client) HasCredential() bool {
	c.mu.RLock()
	defer c.mu.RUnlock()
	return c.uid != "" && c.cid != "" && c.seid != ""
}

func (c *Client) cookieHeader() string {
	c.mu.RLock()
	defer c.mu.RUnlock()
	parts := []string{}
	if c.uid != "" {
		parts = append(parts, "UID="+c.uid)
	}
	if c.cid != "" {
		parts = append(parts, "CID="+c.cid)
	}
	if c.seid != "" {
		parts = append(parts, "SEID="+c.seid)
	}
	if c.kid != "" {
		parts = append(parts, "KID="+c.kid)
	}
	return strings.Join(parts, "; ")
}

func (c *Client) do(ctx context.Context, method, rawurl string, query url.Values, form url.Values, headers map[string]string, withCookie bool) ([]byte, error) {
	if len(query) > 0 {
		if strings.Contains(rawurl, "?") {
			rawurl += "&" + query.Encode()
		} else {
			rawurl += "?" + query.Encode()
		}
	}
	var body io.Reader
	if form != nil {
		body = strings.NewReader(form.Encode())
	}
	req, err := http.NewRequestWithContext(ctx, method, rawurl, body)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", UserAgent)
	req.Header.Set("Accept", "application/json, text/plain, */*")
	if form != nil {
		req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	}
	if withCookie {
		req.Header.Set("Cookie", c.cookieHeader())
	}
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	resp, err := c.hc.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	b, err := io.ReadAll(io.LimitReader(resp.Body, 16<<20))
	if err != nil {
		return nil, err
	}
	if resp.StatusCode >= 400 {
		return b, fmt.Errorf("115 http %d", resp.StatusCode)
	}
	return b, nil
}

func (c *Client) call(ctx context.Context, method, rawurl string, query, form url.Values, headers map[string]string, withCookie bool, out any) error {
	b, err := c.do(ctx, method, rawurl, query, form, headers, withCookie)
	if err != nil {
		return err
	}
	if err := json.Unmarshal(b, out); err != nil {
		return fmt.Errorf("115 响应解析失败: %w", err)
	}
	return nil
}

// ---------- QR login ----------

// QRChannels lists supported 115 login channels (device bindings).
var QRChannels = []struct {
	Key   string `json:"key"`
	Label string `json:"label"`
}{
	{"wechatmini", "微信小程序"},
	{"alipaymini", "支付宝小程序"},
	{"web", "网页版"},
	{"android", "安卓 App"},
	{"qandroid", "安卓极速版"},
	{"ios", "iPhone App"},
	{"mac", "macOS 客户端"},
	{"linux", "Linux 客户端"},
	{"windows", "Windows 客户端"},
	{"tv", "电视端"},
}

func validQRApp(app string) bool {
	for _, c := range QRChannels {
		if c.Key == app {
			return true
		}
	}
	return false
}

// QRSession is a pending QR login session.
type QRSession struct {
	UID     string `json:"uid"`
	Time    int64  `json:"time"`
	Sign    string `json:"sign"`
	QRCode  string `json:"qrcode"`
	App     string `json:"app"`
	ImageID string `json:"imageId"`
}

// QRStart begins a QR login session for the chosen channel.
func QRStart(ctx context.Context, app string) (*QRSession, error) {
	if app == "" {
		app = "wechatmini"
	}
	if !validQRApp(app) {
		return nil, fmt.Errorf("不支持的登录渠道: %s", app)
	}
	hc := &http.Client{Timeout: 20 * time.Second}
	// 115 的二维码 token 必须走 web 渠道（通用扫码码），所选渠道只用于扫码确认后的换票。
	// 用 wechatmini / alipaymini 拿 token 时，115 App 扫码会提示「参数错误」。
	req, _ := http.NewRequestWithContext(ctx, http.MethodGet, "https://qrcodeapi.115.com/api/1.0/web/1.0/token/", nil)
	req.Header.Set("User-Agent", UserAgent)
	req.Header.Set("Accept", "application/json")
	resp, err := hc.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	var r struct {
		basicResp
		Data struct {
			UID    flexStr `json:"uid"`
			Time   flexInt `json:"time"`
			Sign   string  `json:"sign"`
			QRCode string  `json:"qrcode"`
		} `json:"data"`
	}
	if err := json.Unmarshal(b, &r); err != nil {
		return nil, fmt.Errorf("二维码接口异常: %w", err)
	}
	if err := r.err(); err != nil {
		return nil, err
	}
	if r.Data.UID == "" {
		return nil, errors.New("二维码接口未返回 uid")
	}
	return &QRSession{
		UID:    string(r.Data.UID),
		Time:   int64(r.Data.Time),
		Sign:   r.Data.Sign,
		QRCode: r.Data.QRCode,
		App:    app,
	}, nil
}

// QRImage fetches the QR image (PNG) rendered by 115 for the given uid and channel.
func QRImage(ctx context.Context, uid, app string) ([]byte, error) {
	hc := &http.Client{Timeout: 20 * time.Second}
	u := "https://qrcodeapi.115.com/api/1.0/web/1.0/qrcode?uid=" + url.QueryEscape(uid)
	req, _ := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	req.Header.Set("User-Agent", UserAgent)
	resp, err := hc.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	return io.ReadAll(io.LimitReader(resp.Body, 4<<20))
}

// QRStatusResult is the polled status of a QR session.
type QRStatusResult struct {
	Status int    `json:"status"` // 0 waiting, 1 scanned, 2 confirmed, -1 expired, -2 canceled
	Msg    string `json:"msg"`
}

// QRStatus polls the session status. 115 returns the status either at the
// top level or inside data; when still waiting it returns {"state":1,"data":{}}.
func QRStatus(ctx context.Context, s *QRSession) (*QRStatusResult, error) {
	q := url.Values{}
	q.Set("uid", s.UID)
	q.Set("time", strconv.FormatInt(s.Time, 10))
	q.Set("sign", s.Sign)
	q.Set("_", strconv.FormatInt(time.Now().UnixMilli(), 10))
	rawurl := "https://qrcodeapi.115.com/get/status/?" + q.Encode()
	// This endpoint is a long poll: it may hold the connection for ~30s until
	// the QR state changes, so use a generous timeout.
	hc := &http.Client{Timeout: 42 * time.Second}
	req, _ := http.NewRequestWithContext(ctx, http.MethodGet, rawurl, nil)
	req.Header.Set("User-Agent", UserAgent)
	resp, err := hc.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if json.Valid(b) == false {
		return nil, fmt.Errorf("115 状态接口返回异常内容")
	}
	var r struct {
		basicResp
		Status *flexInt       `json:"status"`
		Msg    string         `json:"msg"`
		Data   QRStatusResult `json:"data"`
	}
	if err := json.Unmarshal(b, &r); err != nil {
		return nil, err
	}
	if err := r.err(); err != nil {
		return nil, err
	}
	out := r.Data
	if r.Status != nil {
		out.Status = int(*r.Status)
	}
	if out.Msg == "" {
		out.Msg = r.Msg
	}
	return &out, nil
}

// QRLogin exchanges a confirmed QR session for a usable web cookie.
func QRLogin(ctx context.Context, s *QRSession) (string, error) {
	app := s.App
	if app == "" {
		app = "wechatmini"
	}
	apps := []string{app}
	if app != "web" {
		apps = append(apps, "web")
	}
	var lastErr error
	for _, a := range apps {
		cookie, err := qrLoginApp(ctx, s.UID, a)
		if err == nil && cookie != "" {
			return cookie, nil
		}
		lastErr = err
	}
	if lastErr == nil {
		lastErr = errors.New("登录成功但未返回完整凭证")
	}
	return "", lastErr
}

func qrLoginApp(ctx context.Context, uid, app string) (string, error) {
	hc := &http.Client{Timeout: 20 * time.Second}
	endpoints := []string{
		"https://qrcodeapi.115.com/app/1.0/" + app + "/1.0/login/qrcode/",
		"https://passportapi.115.com/app/1.0/" + app + "/1.0/login/qrcode/",
	}
	var lastErr error
	for i, endpoint := range endpoints {
		form := url.Values{"account": {uid}}
		if i == 1 {
			form.Set("app", app)
		}
		req, _ := http.NewRequestWithContext(ctx, http.MethodPost, endpoint, strings.NewReader(form.Encode()))
		req.Header.Set("User-Agent", UserAgent)
		req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		req.Header.Set("Accept", "application/json, text/plain, */*")
		req.Header.Set("Origin", "https://115.com")
		req.Header.Set("Referer", "https://115.com/")
		resp, err := hc.Do(req)
		if err != nil {
			lastErr = err
			continue
		}
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
		setCookies := resp.Header.Values("Set-Cookie")
		resp.Body.Close()
		if resp.StatusCode >= 400 {
			lastErr = fmt.Errorf("115 http %d", resp.StatusCode)
			continue
		}
		if !json.Valid(body) {
			lastErr = errors.New("换票接口返回非 JSON（可能触发风控）")
			continue
		}
		var r struct {
			basicResp
			Data struct {
				Cookie map[string]any `json:"cookie"`
				UserID any            `json:"user_id"`
			} `json:"data"`
		}
		if err := json.Unmarshal(body, &r); err != nil {
			lastErr = err
			continue
		}
		if err := r.err(); err != nil {
			lastErr = err
			continue
		}
		get := func(k string) string {
			for key, v := range r.Data.Cookie {
				if strings.EqualFold(key, k) {
					switch t := v.(type) {
					case string:
						return t
					case float64:
						return strconv.FormatInt(int64(t), 10)
					}
				}
			}
			return ""
		}
		cred := map[string]string{
			"UID":  get("UID"),
			"CID":  get("CID"),
			"SEID": get("SEID"),
			"KID":  get("KID"),
		}
		if cred["UID"] == "" || cred["CID"] == "" || cred["SEID"] == "" {
			lastErr = errors.New("登录成功但未返回完整凭证")
			continue
		}
		parts := []string{"UID=" + cred["UID"], "CID=" + cred["CID"], "SEID=" + cred["SEID"]}
		if cred["KID"] != "" {
			parts = append(parts, "KID="+cred["KID"])
		}
		_ = setCookies
		return strings.Join(parts, "; "), nil
	}
	return "", lastErr
}

// ---------- Account ----------

// AccountInfo is the display-safe account summary (no phone numbers).
type AccountInfo struct {
	UserID      int64  `json:"userId"`
	UserName    string `json:"userName"`
	Face        string `json:"face"`
	VIP         int    `json:"vip"`
	Forever     bool   `json:"forever"`
	Expire      int64  `json:"expire"`
	SpaceTotal  int64  `json:"spaceTotal"`
	SpaceUse    int64  `json:"spaceUse"`
	SpaceRemain int64  `json:"spaceRemain"`
}

func pickMap(m map[string]any, keys ...string) any {
	for _, k := range keys {
		if v, ok := m[k]; ok && v != nil {
			return v
		}
	}
	return nil
}

func anyInt64(v any) int64 {
	switch t := v.(type) {
	case float64:
		return int64(t)
	case json.Number:
		n, _ := t.Int64()
		return n
	case string:
		n, _ := strconv.ParseFloat(strings.TrimSpace(t), 64)
		return int64(n)
	}
	return 0
}

func anyString(v any) string {
	switch t := v.(type) {
	case string:
		return t
	case float64:
		return strconv.FormatInt(int64(t), 10)
	}
	return ""
}

// Account fetches user profile + space usage.
func (c *Client) Account(ctx context.Context) (*AccountInfo, error) {
	if !c.HasCredential() {
		return nil, errors.New("尚未配置 115 Cookie")
	}
	info := &AccountInfo{}
	// Profile
	body, err := c.do(ctx, http.MethodGet, "https://my.115.com/?ct=ajax&ac=nav", nil, nil, map[string]string{
		"Referer": "https://115.com/",
	}, true)
	if err != nil {
		return nil, err
	}
	var nav struct {
		basicResp
		Data map[string]any `json:"data"`
	}
	if err := json.Unmarshal(body, &nav); err != nil || nav.Data == nil {
		return nil, errors.New("获取 115 用户信息失败，Cookie 可能已失效")
	}
	if err := nav.err(); err != nil {
		return nil, fmt.Errorf("Cookie 可能已失效: %w", err)
	}
	d := nav.Data
	info.UserID = anyInt64(pickMap(d, "user_id", "userid"))
	info.UserName = anyString(pickMap(d, "user_name", "username"))
	info.Face = anyString(pickMap(d, "face", "avatar"))
	info.VIP = int(anyInt64(pickMap(d, "vip", "vip_level")))
	if f := anyInt64(pickMap(d, "forever", "is_forever_vip")); f != 0 {
		info.Forever = true
	}
	info.Expire = anyInt64(pickMap(d, "expire", "vip_expire", "vip_end"))
	// Some responses nest vip info.
	if v, ok := d["vip_info"].(map[string]any); ok {
		if info.VIP == 0 {
			info.VIP = int(anyInt64(pickMap(v, "level", "vip")))
		}
		if info.Expire == 0 {
			info.Expire = anyInt64(pickMap(v, "expire", "end"))
		}
		if f := anyInt64(pickMap(v, "forever")); f != 0 {
			info.Forever = true
		}
	}
	if sp, ok := d["space_info"].(map[string]any); ok {
		info.SpaceTotal, info.SpaceUse, info.SpaceRemain = parseSpace(sp)
	}
	// Space info (more reliable endpoint)
	if body, err := c.do(ctx, http.MethodGet, "https://webapi.115.com/files/index_info", nil, nil, nil, true); err == nil {
		var r struct {
			basicResp
			Data struct {
				SpaceInfo map[string]any `json:"space_info"`
			} `json:"data"`
		}
		if json.Unmarshal(body, &r) == nil && r.Data.SpaceInfo != nil {
			info.SpaceTotal, info.SpaceUse, info.SpaceRemain = parseSpace(r.Data.SpaceInfo)
		}
	}
	// VIP info (fallback for expiry)
	if info.Expire == 0 && !info.Forever {
		if body, err := c.do(ctx, http.MethodGet, "https://vip.115.com/?ct=userinfo&ac=get_userinfo", nil, nil, nil, true); err == nil {
			var r map[string]any
			if json.Unmarshal(body, &r) == nil {
				if dd, ok := r["data"].(map[string]any); ok {
					if info.VIP == 0 {
						info.VIP = int(anyInt64(pickMap(dd, "level", "vip")))
					}
					info.Expire = anyInt64(pickMap(dd, "expire", "end", "vip_end"))
					if anyInt64(pickMap(dd, "forever", "is_forever")) != 0 {
						info.Forever = true
					}
				}
			}
		}
	}
	return info, nil
}

func parseSpace(sp map[string]any) (total, use, remain int64) {
	parse := func(k string) int64 {
		if v, ok := sp[k].(map[string]any); ok {
			return anyInt64(pickMap(v, "size"))
		}
		return 0
	}
	total = parse("all_total")
	use = parse("all_use")
	remain = parse("all_remain")
	if total == 0 && use == 0 && remain == 0 {
		total = anyInt64(pickMap(sp, "all_total"))
		use = anyInt64(pickMap(sp, "all_use"))
		remain = anyInt64(pickMap(sp, "all_remain"))
	}
	return
}

// ---------- Files ----------

// FileEntry is one item from the 115 file list.
type FileEntry struct {
	FID      string `json:"fid"`
	CID      string `json:"cid"`
	Name     string `json:"n"`
	PickCode string `json:"pc"`
	Size     int64  `json:"s"`
	Ico      string `json:"ico"`
	IsDir    bool   `json:"-"`
}

// UnmarshalJSON tolerates 115 returning cid/fid/s as either numbers or strings.
func (e *FileEntry) UnmarshalJSON(b []byte) error {
	var raw struct {
		FID      flexStr `json:"fid"`
		CID      flexStr `json:"cid"`
		Name     string  `json:"n"`
		PickCode string  `json:"pc"`
		Size     flexInt `json:"s"`
		Ico      string  `json:"ico"`
	}
	if err := json.Unmarshal(b, &raw); err != nil {
		return err
	}
	e.FID = string(raw.FID)
	e.CID = string(raw.CID)
	e.Name = raw.Name
	e.PickCode = raw.PickCode
	e.Size = int64(raw.Size)
	e.Ico = raw.Ico
	return nil
}

// ListDir lists a folder in the user's pan.
func (c *Client) ListDir(ctx context.Context, cid string) ([]FileEntry, error) {
	if cid == "" {
		cid = "0"
	}
	var out []FileEntry
	for offset := 0; offset < 2000; offset += 100 {
		q := url.Values{}
		q.Set("aid", "1")
		q.Set("cid", cid)
		q.Set("o", "file_name")
		q.Set("asc", "1")
		q.Set("offset", strconv.Itoa(offset))
		q.Set("limit", "100")
		q.Set("show_dir", "1")
		q.Set("snap", "0")
		q.Set("natsort", "0")
		q.Set("record_open_time", "1")
		q.Set("format", "json")
		q.Set("type", "0")
		q.Set("star", "0")
		q.Set("source", "0")
		q.Set("isshare", "0")
		body, err := c.do(ctx, http.MethodGet, "https://webapi.115.com/files", q, nil, map[string]string{
			"Referer": "https://115.com/",
		}, true)
		if err != nil {
			return nil, err
		}
		var r struct {
			basicResp
			Data []FileEntry `json:"data"`
			Path []struct {
				CID  flexStr `json:"cid"`
				Name string  `json:"name"`
			} `json:"path"`
		}
		if err := json.Unmarshal(body, &r); err != nil {
			return nil, err
		}
		if err := r.err(); err != nil {
			return nil, err
		}
		for i := range r.Data {
			e := r.Data[i]
			// Files carry fid; folders only carry cid (or fid "0").
			e.IsDir = e.FID == "" || e.FID == "0" || (e.Ico != "" && strings.HasPrefix(e.Ico, "folder") && e.PickCode == "")
			if e.CID == "" {
				e.CID = cid
			}
			out = append(out, e)
		}
		if len(r.Data) < 100 {
			break
		}
	}
	return out, nil
}

// Mkdir creates a folder under parent and returns its cid.
func (c *Client) Mkdir(ctx context.Context, parentCID, name string) (string, error) {
	if parentCID == "" {
		parentCID = "0"
	}
	form := url.Values{"cname": {name}, "pid": {parentCID}}
	body, err := c.do(ctx, http.MethodPost, "https://webapi.115.com/files/add", nil, form, map[string]string{
		"Referer": "https://115.com/",
	}, true)
	if err != nil {
		return "", err
	}
	var r struct {
		basicResp
		CID  flexStr `json:"cid"`
		Data struct {
			CID flexStr `json:"cid"`
		} `json:"data"`
	}
	if err := json.Unmarshal(body, &r); err != nil {
		return "", err
	}
	if err := r.err(); err != nil {
		return "", err
	}
	cid := string(r.CID)
	if cid == "" {
		cid = string(r.Data.CID)
	}
	if cid == "" {
		return "", errors.New("创建文件夹失败: 未返回 cid")
	}
	return cid, nil
}

// FindChildFolder finds a direct child folder by name.
func (c *Client) FindChildFolder(ctx context.Context, parentCID, name string) (string, error) {
	entries, err := c.ListDir(ctx, parentCID)
	if err != nil {
		return "", err
	}
	for _, e := range entries {
		if e.IsDir && e.Name == name {
			return e.CID, nil
		}
	}
	return "", nil
}

// EnsureFolder returns cid of parent/name, creating it when missing.
func (c *Client) EnsureFolder(ctx context.Context, parentCID, name string) (string, error) {
	cid, err := c.FindChildFolder(ctx, parentCID, name)
	if err != nil {
		return "", err
	}
	if cid != "" {
		return cid, nil
	}
	return c.Mkdir(ctx, parentCID, name)
}

// ---------- Share ----------

// ShareItem is one entry in a share snapshot.
type ShareItem struct {
	FID     string  `json:"fid"`
	CID     string  `json:"cid"`
	Name    string  `json:"n"`
	Size    flexInt `json:"s"`
	Ico     string  `json:"ico"`
	IsFile  int     `json:"fc"` // 0 = folder, >0 = file
	IsDir   bool    `json:"-"`
	IsVideo bool    `json:"-"`
}

// UnmarshalJSON accepts numeric or string cid/fid (115 /share/snap mixes both
// depending on share endpoint and account) and numeric/string size/fc.
func (it *ShareItem) UnmarshalJSON(b []byte) error {
	var raw struct {
		FID    flexStr `json:"fid"`
		CID    flexStr `json:"cid"`
		Name   string  `json:"n"`
		Size   flexInt `json:"s"`
		Ico    string  `json:"ico"`
		IsFile flexInt `json:"fc"`
	}
	if err := json.Unmarshal(b, &raw); err != nil {
		return err
	}
	it.FID = string(raw.FID)
	it.CID = string(raw.CID)
	it.Name = raw.Name
	it.Size = raw.Size
	it.Ico = raw.Ico
	it.IsFile = int(raw.IsFile)
	return nil
}

// ShareSnap is the parsed share snapshot.
type ShareSnap struct {
	ShareTitle string
	ShareState int
	TotalSize  int64
	Items      []ShareItem
}

// ShareCodeFromURL extracts the share code and password from a 115 share link.
func ParseShareLink(link, code string) (shareCode, receiveCode string) {
	link = strings.TrimSpace(link)
	receiveCode = strings.TrimSpace(code)
	// Extract /s/<share_code>
	if i := strings.Index(link, "/s/"); i >= 0 {
		rest := link[i+3:]
		for j := 0; j < len(rest); j++ {
			ch := rest[j]
			if (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9') {
				continue
			}
			rest = rest[:j]
			break
		}
		// strip trailing chars not part of code
		shareCode = rest
	}
	if shareCode == "" {
		// Raw code like "sw8k3xxxx-abcde" or "sw8k3xxxx"
		parts := strings.Fields(link)
		if len(parts) > 0 {
			shareCode = strings.TrimSpace(parts[0])
		}
	}
	if receiveCode == "" {
		if u, err := url.Parse(link); err == nil {
			q := u.Query()
			for _, k := range []string{"password", "pwd", "receive_code"} {
				if v := q.Get(k); v != "" {
					receiveCode = v
					break
				}
			}
		}
		if receiveCode == "" {
			// inline pattern: /s/code-pwd or 分享码带短横线
			if i := strings.Index(link, "密码"); i >= 0 {
				s := strings.TrimSpace(link[i+len("密码"):])
				if len(s) > 4 {
					s = s[:4]
				}
				receiveCode = s
			}
		}
	}
	// 115 share codes sometimes embed the password after a dash: code-pwd
	if shareCode != "" && receiveCode == "" {
		if idx := strings.Index(shareCode, "-"); idx > 0 && idx < len(shareCode)-1 {
			receiveCode = shareCode[idx+1:]
			shareCode = shareCode[:idx]
		}
	}
	return shareCode, receiveCode
}

// ShareSnap fetches the root listing of a share.
func (c *Client) ShareSnap(ctx context.Context, shareCode, receiveCode string) (*ShareSnap, error) {
	return c.ShareSnapDir(ctx, shareCode, receiveCode, "")
}

// ShareSnapDir fetches a directory inside a share.
func (c *Client) ShareSnapDir(ctx context.Context, shareCode, receiveCode, dirCID string) (*ShareSnap, error) {
	if shareCode == "" {
		return nil, errors.New("分享码为空")
	}
	if dirCID == "" {
		dirCID = "0"
	}
	q := url.Values{}
	q.Set("share_code", shareCode)
	q.Set("receive_code", receiveCode)
	q.Set("cid", dirCID)
	q.Set("offset", "0")
	q.Set("limit", "200")
	q.Set("asc", "0")
	q.Set("format", "json")
	headers := map[string]string{
		"Origin":  "https://115cdn.com",
		"Referer": fmt.Sprintf("https://115cdn.com/s/%s?password=%s&", shareCode, receiveCode),
	}
	body, err := c.do(ctx, http.MethodGet, "https://webapi.115.com/share/snap", q, nil, headers, true)
	if err != nil {
		return nil, err
	}
	var r struct {
		basicResp
		Data struct {
			Shareinfo struct {
				ShareTitle  string  `json:"share_title"`
				ShareState  flexInt `json:"share_state"`
				FileSize    flexInt `json:"file_size"`
				ReceiveCode string  `json:"receive_code"`
			} `json:"shareinfo"`
			ShareState flexInt     `json:"share_state"`
			List       []ShareItem `json:"list"`
		} `json:"data"`
	}
	if err := json.Unmarshal(body, &r); err != nil {
		return nil, err
	}
	if err := r.err(); err != nil {
		return nil, err
	}
	snap := &ShareSnap{
		ShareTitle: r.Data.Shareinfo.ShareTitle,
		ShareState: int(r.Data.Shareinfo.ShareState),
		TotalSize:  int64(r.Data.Shareinfo.FileSize),
	}
	for i := range r.Data.List {
		it := r.Data.List[i]
		// In 115 share snapshots directories carry fid "0" (or omit fid) and a cid.
		it.IsDir = it.FID == "" || it.FID == "0"
		snap.Items = append(snap.Items, it)
	}
	return snap, nil
}

// ShareReceive saves the given share items into the user's folder cid.
func (c *Client) ShareReceive(ctx context.Context, shareCode, receiveCode string, fileIDs []string, cid string) error {
	if cid == "" {
		cid = "0"
	}
	// Split into batches of 100 ids to stay safe.
	for start := 0; start < len(fileIDs); start += 100 {
		end := start + 100
		if end > len(fileIDs) {
			end = len(fileIDs)
		}
		form := url.Values{}
		form.Set("share_code", shareCode)
		form.Set("receive_code", receiveCode)
		form.Set("file_id", strings.Join(fileIDs[start:end], ","))
		form.Set("cid", cid)
		body, err := c.do(ctx, http.MethodPost, "https://webapi.115.com/share/receive", nil, form, map[string]string{
			"Origin":           "https://115cdn.com",
			"Referer":          "https://115cdn.com/",
			"X-Requested-With": "XMLHttpRequest",
		}, true)
		if err != nil {
			return err
		}
		var r basicResp
		if err := json.Unmarshal(body, &r); err != nil {
			return fmt.Errorf("转存响应解析失败: %w", err)
		}
		if err := r.err(); err != nil {
			return err
		}
	}
	return nil
}

// deleteRetryBase is the delay before retrying a busy/failed delete batch.
// It is a variable so tests can shorten it.
var deleteRetryBase = 1200 * time.Millisecond

// DeleteFiles moves the given file IDs to 115's recycle bin.
func (c *Client) DeleteFiles(ctx context.Context, parentCID string, fileIDs []string) error {
	return c.deleteFilesAt(ctx, "https://webapi.115.com/rb/delete", parentCID, fileIDs)
}

// deleteFilesAt implements recycle-bin deletion against a configurable
// endpoint.
//
// 115 expects repeated fid[] fields: repeated plain "fid" only deletes the
// last id, and a comma-joined fid is rejected with errno 231011. Delete,
// restore and purge are mutually exclusive on 115, so requests sent right
// after another operation fail with busy errnos (990005/990009/990019/590075);
// those are retried with a growing delay. Already-deleted ids (231011) are
// treated as success so local records can still be cleaned up.
func (c *Client) deleteFilesAt(ctx context.Context, apiURL, parentCID string, fileIDs []string) error {
	if strings.TrimSpace(parentCID) == "" {
		parentCID = "0"
	}
	seen := map[string]bool{}
	ids := make([]string, 0, len(fileIDs))
	for _, fid := range fileIDs {
		fid = strings.TrimSpace(fid)
		if fid == "" || fid == "0" || seen[fid] {
			continue
		}
		seen[fid] = true
		ids = append(ids, fid)
	}
	if len(ids) == 0 {
		return nil
	}
	const batchSize = 100
	for start := 0; start < len(ids); start += batchSize {
		end := start + batchSize
		if end > len(ids) {
			end = len(ids)
		}
		if err := c.deleteBatchWithRetry(ctx, apiURL, parentCID, ids[start:end]); err != nil {
			return err
		}
		if end < len(ids) {
			select {
			case <-ctx.Done():
				return ctx.Err()
			case <-time.After(deleteRetryBase):
			}
		}
	}
	return nil
}

func (c *Client) deleteBatchWithRetry(ctx context.Context, apiURL, parentCID string, ids []string) error {
	const maxAttempts = 5
	var lastErr error
	for attempt := 0; attempt < maxAttempts; attempt++ {
		if attempt > 0 {
			wait := deleteRetryBase * time.Duration(attempt)
			if wait > 4*time.Second {
				wait = 4 * time.Second
			}
			select {
			case <-ctx.Done():
				return ctx.Err()
			case <-time.After(wait):
			}
		}
		form := url.Values{}
		form.Set("pid", parentCID)
		for _, fid := range ids {
			form.Add("fid[]", fid)
		}
		body, err := c.do(ctx, http.MethodPost, apiURL, nil, form, map[string]string{
			"Referer":          "https://115.com/",
			"Origin":           "https://115.com",
			"X-Requested-With": "XMLHttpRequest",
		}, true)
		if err != nil {
			return err
		}
		var r basicResp
		if err := json.Unmarshal(body, &r); err != nil {
			return fmt.Errorf("删除响应解析失败: %w", err)
		}
		err = r.err()
		if err == nil {
			return nil
		}
		var ce *CodeError
		if errors.As(err, &ce) {
			if ce.Code == 231011 {
				return nil
			}
			if isBusyErrno(ce.Code) {
				lastErr = err
				continue
			}
		}
		return err
	}
	return lastErr
}

func isBusyErrno(code int64) bool {
	switch code {
	case 990005, 990009, 990019, 590075:
		return true
	}
	return false
}

// ---------- Download ----------

// DownloadInfo is a resolved CDN URL for a file.
type DownloadInfo struct {
	FileName string
	FileSize int64
	URL      string
}

// DownURL resolves the CDN download URL of a file by pickcode using the
// encrypted app API and the default API User-Agent (server-side ffmpeg/probe).
func (c *Client) DownURL(ctx context.Context, pickCode string) (*DownloadInfo, error) {
	return c.DownURLWithUA(ctx, pickCode, "")
}

// DownURLWithUA resolves the CDN URL signed for the given User-Agent. 115 CDN
// validates that media requests carry the exact same User-Agent that obtained
// the URL (mismatch returns 403), so 302 clients must pass their own UA.
func (c *Client) DownURLWithUA(ctx context.Context, pickCode, userAgent string) (*DownloadInfo, error) {
	if pickCode == "" {
		return nil, errors.New("pickcode 为空")
	}
	userAgent = strings.TrimSpace(userAgent)
	if userAgent == "" {
		userAgent = UserAgent
	}
	key := GenerateKey()
	params, _ := json.Marshal(map[string]string{"pickcode": pickCode})
	form := url.Values{"data": {M115Encode(params, key)}}
	q := url.Values{"t": {strconv.FormatInt(time.Now().UnixMilli(), 10)}}
	body, err := c.do(ctx, http.MethodPost, "https://proapi.115.com/app/chrome/downurl", q, form, map[string]string{
		"User-Agent": userAgent,
		"Referer":    "https://115.com/",
	}, true)
	if err != nil {
		return nil, err
	}
	return parseDownURLBody(body, key)
}

func parseDownURLBody(body []byte, key Key) (*DownloadInfo, error) {
	var r struct {
		basicResp
		Data json.RawMessage `json:"data"`
	}
	if err := json.Unmarshal(body, &r); err != nil {
		return nil, fmt.Errorf("下载链接响应异常: %w", err)
	}
	// Check state/errno/error BEFORE decoding data: on errors 115 returns
	// "data":[] which previously failed string unmarshal and hid "请重新登录".
	if err := r.err(); err != nil {
		return nil, err
	}
	var encoded string
	rawData := bytes.TrimSpace(r.Data)
	if len(rawData) > 0 && rawData[0] == '"' {
		_ = json.Unmarshal(rawData, &encoded)
	}
	if encoded == "" {
		return nil, errors.New("下载链接为空")
	}
	plain, err := M115Decode(encoded, key)
	if err != nil {
		return nil, fmt.Errorf("下载链接解密失败: %w", err)
	}
	plain = bytes.TrimSpace(plain)
	var m map[string]struct {
		FileName string  `json:"file_name"`
		FileSize flexInt `json:"file_size"`
		PickCode string  `json:"pick_code"`
		URL      any     `json:"url"`
	}
	if err := json.Unmarshal(plain, &m); err != nil {
		return nil, fmt.Errorf("下载链接数据异常: %w", err)
	}
	for _, v := range m {
		var link string
		switch u := v.URL.(type) {
		case map[string]any:
			link = anyString(u["url"])
		case string:
			link = u
		}
		if link == "" {
			continue
		}
		// Old format returned a URL string; new format returns {url: ...}.
		if strings.HasPrefix(link, "{") {
			var inner struct {
				URL string `json:"url"`
			}
			if json.Unmarshal([]byte(link), &inner) == nil && inner.URL != "" {
				link = inner.URL
			}
		}
		return &DownloadInfo{FileName: v.FileName, FileSize: int64(v.FileSize), URL: link}, nil
	}
	return nil, errors.New("未解析到下载地址")
}
