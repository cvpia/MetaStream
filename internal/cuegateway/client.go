package cuegateway

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"hash/fnv"
	"io"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	PrimaryGateway  = "https://cue-api.nyork.cn"
	FallbackGateway = "https://cue.mukicheung.com"
	maxResponseSize = 8 << 20
)

// Client is a reader for the Cue cloud search/resolve protocol. It only sends
// title queries and opaque refs; media files are transferred by the user's own
// 115 account and never pass through the gateway.
type Client struct {
	bases []string
	token string
	hc    *http.Client

	mu        sync.Mutex
	stats     RequestStats
	preferred int
	refIDs    map[string]int
	nextID    int
}

// New builds a client with the built-in primary/fallback mirrors. A custom
// baseURL is preferred first while the built-in mirrors remain as fallbacks.
func New(baseURL, token string) *Client {
	bases := []string{PrimaryGateway, FallbackGateway}
	if custom := strings.TrimRight(strings.TrimSpace(baseURL), "/"); custom != "" {
		ordered := []string{custom}
		for _, b := range bases {
			if b != custom {
				ordered = append(ordered, b)
			}
		}
		bases = ordered
	}
	return &Client{
		bases:  bases,
		token:  strings.TrimSpace(token),
		hc:     &http.Client{Timeout: 25 * time.Second},
		refIDs: map[string]int{},
	}
}

// SetHTTPClient allows tests to inject a custom transport.
func (c *Client) SetHTTPClient(hc *http.Client) {
	if hc != nil {
		c.hc = hc
	}
}

func (c *Client) bump(kind string) {
	c.mu.Lock()
	switch kind {
	case "search":
		c.stats.Search++
	case "access":
		c.stats.Access++
	}
	c.mu.Unlock()
}

func (c *Client) Stats() RequestStats {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.stats
}

type gatewayItem struct {
	Title        string `json:"title"`
	Name         string `json:"name"`
	Year         int    `json:"year"`
	Resolution   int    `json:"resolution"`
	Size         int64  `json:"size"`
	TorrentBytes int64  `json:"torrent_bytes"`
	Ref          string `json:"ref"`
	Magnet       string `json:"magnet"`
}

// post tries the preferred gateway first, then the remaining mirrors on
// transport errors, 429 or 5xx. Business errors (400/401/410/422) are returned
// immediately because they are identical on every mirror.
func (c *Client) post(ctx context.Context, path string, body any, out any) error {
	raw, err := json.Marshal(body)
	if err != nil {
		return err
	}
	c.mu.Lock()
	start := c.preferred
	bases := append([]string(nil), c.bases...)
	c.mu.Unlock()

	var lastErr error
	for i := 0; i < len(bases); i++ {
		idx := (start + i) % len(bases)
		req, err := http.NewRequestWithContext(ctx, http.MethodPost, bases[idx]+path, bytes.NewReader(raw))
		if err != nil {
			return err
		}
		req.Header.Set("Content-Type", "application/json")
		req.Header.Set("Accept", "application/json")
		if c.token != "" {
			req.Header.Set("Authorization", "Bearer "+c.token)
		}
		resp, err := c.hc.Do(req)
		if err != nil {
			lastErr = err
			continue
		}
		payload, readErr := io.ReadAll(io.LimitReader(resp.Body, maxResponseSize+1))
		_ = resp.Body.Close()
		if readErr != nil {
			lastErr = readErr
			continue
		}
		if len(payload) > maxResponseSize {
			lastErr = errors.New("网关响应超过大小限制")
			continue
		}
		switch resp.StatusCode {
		case http.StatusOK:
			if err := json.Unmarshal(payload, out); err != nil {
				lastErr = errors.New("云端网关响应格式异常")
				continue
			}
			c.mu.Lock()
			c.preferred = idx
			c.mu.Unlock()
			return nil
		case http.StatusBadRequest:
			return errors.New("搜索关键词包含不支持的字符，请换个词试试")
		case http.StatusUnauthorized:
			return errors.New("网关授权已失效，请更新访问令牌")
		case http.StatusGone:
			return errors.New("资源已过期，请重新搜索后再试")
		case http.StatusUnprocessableEntity:
			return errors.New("结果过多，请缩小搜索关键词")
		case http.StatusTooManyRequests:
			lastErr = errors.New("请求过于频繁，请稍后再试")
			continue
		default:
			lastErr = fmt.Errorf("云端网关暂不可用（HTTP %d）", resp.StatusCode)
			continue
		}
	}
	if lastErr == nil {
		lastErr = errors.New("云端网关暂不可用")
	}
	return lastErr
}

// Search calls POST /v1/search and returns at most 5000 items.
func (c *Client) Search(ctx context.Context, query string) ([]gatewayItem, error) {
	query = strings.TrimSpace(query)
	if query == "" {
		return nil, errors.New("缺少搜索关键词")
	}
	var out struct {
		Items []gatewayItem `json:"items"`
	}
	if err := c.post(ctx, "/v1/search", map[string]string{"query": query}, &out); err != nil {
		return nil, err
	}
	c.bump("search")
	if len(out.Items) > 5000 {
		return nil, errors.New("网关资源列表格式错误")
	}
	return out.Items, nil
}

// Resolve calls POST /v1/resolve and validates the returned magnet.
func (c *Client) Resolve(ctx context.Context, ref string) (string, error) {
	ref = strings.TrimSpace(ref)
	if ref == "" || len(ref) > 8192 {
		return "", errors.New("网关资源标识无效")
	}
	var out struct {
		Magnet string `json:"magnet"`
	}
	if err := c.post(ctx, "/v1/resolve", map[string]string{"ref": ref}, &out); err != nil {
		return "", err
	}
	c.bump("access")
	mag := strings.TrimSpace(out.Magnet)
	if len(mag) > 16384 || !strings.HasPrefix(strings.ToLower(mag), "magnet:?") ||
		!strings.Contains(strings.ToLower(mag), "xt=urn:btih:") {
		return "", errors.New("网关未返回有效的磁力链接")
	}
	return mag, nil
}

func (c *Client) resourceID(ref string) int {
	c.mu.Lock()
	defer c.mu.Unlock()
	if id, ok := c.refIDs[ref]; ok {
		return id
	}
	h := fnv.New32a()
	_, _ = h.Write([]byte(ref))
	id := int(h.Sum32() & 0x7fffffff)
	if id == 0 {
		id = 1
	}
	for {
		conflict := false
		for k, v := range c.refIDs {
			if v == id && k != ref {
				conflict = true
				break
			}
		}
		if !conflict {
			break
		}
		c.nextID++
		id = c.nextID + 1<<28
	}
	c.refIDs[ref] = id
	return id
}

func formatSize(n int64) string {
	if n <= 0 {
		return ""
	}
	const unit = 1024
	if n < unit*unit {
		return fmt.Sprintf("%.1f KB", float64(n)/unit)
	}
	if n < unit*unit*unit {
		return fmt.Sprintf("%.1f MB", float64(n)/(unit*unit))
	}
	if n < unit*unit*unit*unit {
		return fmt.Sprintf("%.2f GB", float64(n)/(unit*unit*unit))
	}
	return fmt.Sprintf("%.2f TB", float64(n)/(unit*unit*unit*unit))
}

func resolutionLabel(res int) string {
	switch {
	case res >= 2160:
		return "2160p"
	case res >= 1080:
		return "1080p"
	case res >= 720:
		return "720p"
	default:
		return ""
	}
}

// Find115 searches the Cue gateway for a title and returns a single matched
// candidate with all magnet resources. Resolve is deliberately deferred until
// the user copies / cloud-downloads a specific resource.
func (c *Client) Find115(ctx context.Context, title, altTitle string, year, tmdbID int, mediaType string) (*FindResult, error) {
	query := strings.TrimSpace(title)
	if query == "" {
		query = strings.TrimSpace(altTitle)
	}
	if query == "" {
		return nil, errors.New("缺少标题")
	}
	items, err := c.Search(ctx, query)
	if err != nil {
		return nil, err
	}
	rs := make([]Resource, 0, len(items))
	seen := map[string]bool{}
	for _, it := range items {
		ref := strings.TrimSpace(it.Ref)
		name := strings.TrimSpace(it.Name)
		if name == "" {
			name = strings.TrimSpace(it.Title)
		}
		if name == "" {
			continue
		}
		if ref == "" && strings.HasPrefix(strings.ToLower(it.Magnet), "magnet:?") {
			ref = strings.TrimSpace(it.Magnet)
		}
		if ref == "" || seen[ref] {
			continue
		}
		seen[ref] = true
		// FileSize must always reflect the MEDIA size. Torrent-only items have
		// no media size (Size=0) and falling back to torrent_bytes (the size of
		// the .torrent file itself, a few hundred KB) made the content sieve
		// treat every torrent as sub-threshold and hide all gateway results.
		size := it.Size
		rs = append(rs, Resource{
			ID:               c.resourceID(ref),
			ResourceType:     "magnet",
			ResourceTypeDisp: "磁力",
			ShareLink:        strings.TrimSpace(it.Magnet),
			Description:      name,
			ResourceDesc:     name,
			FileSize:         formatSize(size),
			Resolution:       resolutionLabel(it.Resolution),
			LinkExposed:      strings.HasPrefix(strings.ToLower(it.Magnet), "magnet:?"),
			AccessTicket:     ref,
			AccessMode:       "gateway",
			AddedBy:          "Cue",
			Source:           "cue",
			Year:             it.Year,
		})
	}
	cand := Candidate{
		Movie: Movie{
			Title: title, TMDBID: strconv.Itoa(tmdbID), TMDBMediaType: mediaType,
			ReleaseYear: year, Year: year, MovieType: mediaType, ResourceCount: len(rs),
		},
		Score:       1,
		Resources:   rs,
		AllCount:    len(rs),
		TotalMagnet: len(rs),
		Checked:     true,
	}
	first := 0
	if len(rs) > 0 {
		first = rs[0].ID
	}
	return &FindResult{
		Title: title, Query: query,
		Candidates: []Candidate{cand},
		First115:   first,
		Requests:   c.Stats(),
	}, nil
}
