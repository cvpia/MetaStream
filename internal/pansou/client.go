package pansou

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"
)

const (
	MaxItems        = 300
	maxResponseSize = 16 << 20

	// DefaultBaseURL is the built-in public PanSou instance used when the user
	// leaves the PanSou address empty. Users may override it in settings.
	DefaultBaseURL = "https://so.252035.xyz"
)

// EffectiveBase resolves the PanSou base URL: an explicit disable turns
// PanSou off, an explicit user address overrides the built-in instance, and
// otherwise the built-in public instance is used so 115 share search works
// out of the box.
func EffectiveBase(configured string, disabled bool) string {
	if disabled {
		return ""
	}
	if b := normalizeBase(configured); b != "" {
		return b
	}
	return DefaultBaseURL
}

func normalizeBase(baseURL string) string {
	base := strings.TrimRight(strings.TrimSpace(baseURL), "/")
	if base != "" && !strings.HasPrefix(base, "http://") && !strings.HasPrefix(base, "https://") {
		return ""
	}
	return base
}

// Client reads 115 share links from a PanSou API instance (built-in or user
// configured). PanSou never receives 115 credentials; only the resulting
// share links are opened later by the user's own 115 account.
type Client struct {
	base  string
	token string
	hc    *http.Client

	mu    sync.Mutex
	stats int
}

func New(baseURL, token string) *Client {
	return &Client{
		base:  normalizeBase(baseURL),
		token: strings.TrimSpace(token),
		hc:    &http.Client{Timeout: 25 * time.Second},
	}
}

func (c *Client) Enabled() bool   { return c.base != "" }
func (c *Client) BaseURL() string { return c.base }

func (c *Client) SetHTTPClient(hc *http.Client) {
	if hc != nil {
		c.hc = hc
	}
}

func (c *Client) Stats() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.stats
}

func (c *Client) do(ctx context.Context, method, path string, body any, out any) error {
	raw, err := json.Marshal(body)
	if err != nil {
		return err
	}
	req, err := http.NewRequestWithContext(ctx, method, c.base+path, bytes.NewReader(raw))
	if err != nil {
		return err
	}
	req.Header.Set("Accept", "application/json")
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if c.token != "" {
		req.Header.Set("Authorization", "Bearer "+c.token)
	}
	resp, err := c.hc.Do(req)
	if err != nil {
		return err
	}
	payload, readErr := io.ReadAll(io.LimitReader(resp.Body, maxResponseSize+1))
	_ = resp.Body.Close()
	if readErr != nil {
		return readErr
	}
	if len(payload) > maxResponseSize {
		return errors.New("PanSou 响应超过大小限制")
	}
	if resp.StatusCode == http.StatusUnauthorized || resp.StatusCode == http.StatusForbidden {
		return errors.New("PanSou 授权失败，请检查访问令牌")
	}
	if resp.StatusCode == http.StatusTooManyRequests {
		return errors.New("PanSou 请求过于频繁，请稍后再试")
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return fmt.Errorf("PanSou 暂不可用（HTTP %d）", resp.StatusCode)
	}
	if out != nil {
		if err := json.Unmarshal(payload, out); err != nil {
			return errors.New("PanSou 响应格式异常")
		}
	}
	return nil
}

// errHealthUnsupported marks deployments without a JSON /api/health endpoint
// (for example a static frontend that answers unknown paths with index.html).
var errHealthUnsupported = errors.New("health endpoint unsupported")

// Health checks the configured PanSou instance. Some public instances do not
// expose /api/health (it falls through to the SPA HTML); in that case a tiny
// /api/search probe is used instead so "测试连接" works for the built-in host.
func (c *Client) Health(ctx context.Context) error {
	if !c.Enabled() {
		return errors.New("PanSou 已禁用或未配置服务地址")
	}
	err := c.healthOnce(ctx)
	if err == nil {
		return nil
	}
	if !errors.Is(err, errHealthUnsupported) {
		return err
	}
	return c.probeSearch(ctx)
}

func (c *Client) healthOnce(ctx context.Context) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, c.base+"/api/health", nil)
	if err != nil {
		return err
	}
	req.Header.Set("Accept", "application/json")
	if c.token != "" {
		req.Header.Set("Authorization", "Bearer "+c.token)
	}
	resp, err := c.hc.Do(req)
	if err != nil {
		return err
	}
	payload, readErr := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	_ = resp.Body.Close()
	if readErr != nil {
		return readErr
	}
	if resp.StatusCode == http.StatusUnauthorized || resp.StatusCode == http.StatusForbidden {
		return errors.New("PanSou 授权失败，请检查访问令牌")
	}
	if resp.StatusCode == http.StatusNotFound {
		return errHealthUnsupported
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return fmt.Errorf("PanSou 暂不可用（HTTP %d）", resp.StatusCode)
	}
	var out struct {
		Status        string `json:"status"`
		AuthEnabled   bool   `json:"auth_enabled"`
		PluginCount   int    `json:"plugin_count"`
		ChannelsCount int    `json:"channels_count"`
	}
	if err := json.Unmarshal(payload, &out); err != nil {
		return errHealthUnsupported
	}
	if out.Status != "" && out.Status != "ok" {
		return errors.New("PanSou 健康检查未通过")
	}
	return nil
}

func (c *Client) probeSearch(ctx context.Context) error {
	body := map[string]any{
		"kw":          "测试",
		"res":         "merge",
		"cloud_types": []string{"115"},
	}
	var out SearchResponse
	if err := c.do(ctx, http.MethodPost, "/api/search", body, &out); err != nil {
		return err
	}
	if out.Code != 0 {
		if msg := strings.TrimSpace(out.Message); msg != "" {
			return errors.New("PanSou 健康检查未通过：" + msg)
		}
		return errors.New("PanSou 健康检查未通过")
	}
	return nil
}

// Search115 queries PanSou for 115 share links only.
func (c *Client) Search115(ctx context.Context, keyword string) ([]Item, error) {
	if !c.Enabled() {
		return nil, nil
	}
	keyword = strings.TrimSpace(keyword)
	if keyword == "" {
		return nil, errors.New("缺少搜索关键词")
	}
	body := map[string]any{
		"kw":          keyword,
		"res":         "merge",
		"cloud_types": []string{"115"},
	}
	var out SearchResponse
	if err := c.do(ctx, http.MethodPost, "/api/search", body, &out); err != nil {
		return nil, err
	}
	if out.Data != nil {
		out = *out.Data
	}
	c.mu.Lock()
	c.stats++
	c.mu.Unlock()

	seen := map[string]bool{}
	items := make([]Item, 0, 64)
	add := func(u, pwd, note, source string, dt time.Time) {
		u = strings.TrimSpace(u)
		if !is115Link(u) || seen[u] {
			return
		}
		seen[u] = true
		if pwd == "" {
			pwd = passwordFromURL(u)
		}
		items = append(items, Item{
			URL: u, Password: strings.TrimSpace(pwd), Note: strings.TrimSpace(note),
			Source: strings.TrimSpace(source), Datetime: dt,
		})
	}
	for _, lk := range out.MergedByType["115"] {
		add(lk.URL, lk.Password, lk.Note, lk.Source, lk.Datetime)
	}
	// Fallback: some deployments ignore cloud_types and return res=all / results.
	if len(items) == 0 {
		for _, r := range out.Results {
			for _, lk := range r.Links {
				if !strings.EqualFold(strings.TrimSpace(lk.Type), "115") {
					continue
				}
				note := lk.WorkTitle
				if note == "" {
					note = r.Title
				}
				if note == "" {
					note = r.Content
				}
				add(lk.URL, lk.Password, note, "tg:"+r.Channel, r.Datetime)
			}
		}
	}
	if len(items) > MaxItems {
		items = items[:MaxItems]
	}
	return items, nil
}

func is115Link(raw string) bool {
	if raw == "" {
		return false
	}
	u, err := url.Parse(raw)
	if err != nil || u.Scheme != "http" && u.Scheme != "https" {
		return false
	}
	h := strings.ToLower(u.Hostname())
	if h != "115.com" && h != "www.115.com" && h != "115cdn.com" && !strings.HasSuffix(h, ".115cdn.com") && h != "anxia.com" {
		return false
	}
	return strings.Contains(u.Path, "/s/")
}

func passwordFromURL(raw string) string {
	u, err := url.Parse(raw)
	if err != nil {
		return ""
	}
	q := u.Query()
	for _, k := range []string{"password", "pwd", "pass", "code"} {
		if v := strings.TrimSpace(q.Get(k)); v != "" {
			return v
		}
	}
	return ""
}
