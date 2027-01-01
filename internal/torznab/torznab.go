package torznab

import (
	"context"
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

// Client talks to a Torznab endpoint. The same protocol is served by
// Prowlarr (`/1/api`, `/2/api`, ... or `/api/v1/search`), Jackett
// (`/api/v2.0/indexers/all/results/torznab`) and most standalone indexers.
type Client struct {
	BaseURL string
	APIKey  string
	HTTP    *http.Client
}

// Item is one torrent result parsed from a Torznab RSS response.
type Item struct {
	Title       string
	Magnet      string
	InfoHash    string
	Size        int64
	Seeders     int
	Peers       int
	PublishDate string
	Indexer     string
}

// Hash returns the lower-case info hash of the item (attr or parsed magnet).
func (it Item) Hash() string {
	if it.InfoHash != "" {
		return it.InfoHash
	}
	return HashFromMagnet(it.Magnet)
}

func New(baseURL, apiKey string) *Client {
	return &Client{
		BaseURL: strings.TrimSpace(baseURL),
		APIKey:  strings.TrimSpace(apiKey),
		HTTP:    &http.Client{Timeout: 15 * time.Second},
	}
}

type rssDoc struct {
	Channel struct {
		Title string    `xml:"title"`
		Items []rssItem `xml:"item"`
	} `xml:"channel"`
}

type rssItem struct {
	Title     string `xml:"title"`
	Link      string `xml:"link"`
	GUID      string `xml:"guid"`
	PubDate   string `xml:"pubDate"`
	SizeTag   int64  `xml:"size"`
	Enclosure struct {
		URL    string `xml:"url,attr"`
		Length int64  `xml:"length,attr"`
		Type   string `xml:"type,attr"`
	} `xml:"enclosure"`
	Attrs []struct {
		Name  string `xml:"name,attr"`
		Value string `xml:"value,attr"`
	} `xml:"attr"`
}

func attrValue(it rssItem, names ...string) string {
	for _, n := range names {
		for _, a := range it.Attrs {
			if strings.EqualFold(a.Name, n) && strings.TrimSpace(a.Value) != "" {
				return strings.TrimSpace(a.Value)
			}
		}
	}
	return ""
}

func normalizeMagnet(raw string) (magnet, hash string) {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return "", ""
	}
	if strings.HasPrefix(strings.ToLower(raw), "magnet:") {
		return raw, HashFromMagnet(raw)
	}
	return raw, ""
}

// HashFromMagnet extracts the lower-case btih info hash from a magnet URI.
func HashFromMagnet(m string) string {
	l := strings.ToLower(m)
	i := strings.Index(l, "xt=urn:btih:")
	if i < 0 {
		return ""
	}
	rest := m[i+len("xt=urn:btih:"):]
	if j := strings.IndexAny(rest, "&"); j >= 0 {
		rest = rest[:j]
	}
	return strings.ToLower(strings.TrimSpace(rest))
}

// Search runs a Torznab `t=search` query and converts the results. Items
// without any usable magnet / info hash are skipped: 115 cloud download only
// accepts magnet/ed2k links.
func (c *Client) Search(ctx context.Context, q string, limit int) ([]Item, error) {
	if c.BaseURL == "" {
		return nil, errors.New("索引器地址为空")
	}
	if limit <= 0 || limit > 100 {
		limit = 50
	}
	u, err := url.Parse(c.BaseURL)
	if err != nil || u.Scheme == "" || u.Host == "" {
		return nil, errors.New("索引器地址格式错误")
	}
	qs := u.Query()
	// Jackett/Prowlarr both accept t=search; omit t= if the URL already has it.
	if qs.Get("t") == "" {
		qs.Set("t", "search")
	}
	qs.Set("q", q)
	qs.Set("limit", strconv.Itoa(limit))
	qs.Set("extended", "1")
	if c.APIKey != "" {
		qs.Set("apikey", c.APIKey)
	}
	u.RawQuery = qs.Encode()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u.String(), nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", "MetaStream/1.0")
	resp, err := c.HTTP.Do(req)
	if err != nil {
		return nil, fmt.Errorf("请求索引器失败：%w", err)
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 8<<20))
	if err != nil {
		return nil, err
	}
	if resp.StatusCode >= 400 {
		msg := strings.TrimSpace(string(body))
		if len(msg) > 180 {
			msg = msg[:180]
		}
		return nil, fmt.Errorf("索引器返回 %d：%s", resp.StatusCode, msg)
	}
	var doc rssDoc
	if err := xml.Unmarshal(body, &doc); err != nil {
		return nil, fmt.Errorf("解析索引器响应失败（返回的不是 Torznab RSS）: %w", err)
	}
	out := make([]Item, 0, len(doc.Channel.Items))
	for _, it := range doc.Channel.Items {
		title := strings.TrimSpace(it.Title)
		if title == "" {
			continue
		}
		magnet := attrValue(it, "magneturl")
		hash := strings.ToLower(attrValue(it, "infohash"))
		if magnet == "" {
			if strings.HasPrefix(strings.ToLower(strings.TrimSpace(it.Link)), "magnet:") {
				magnet = strings.TrimSpace(it.Link)
			} else if strings.HasPrefix(strings.ToLower(strings.TrimSpace(it.Enclosure.URL)), "magnet:") {
				magnet = strings.TrimSpace(it.Enclosure.URL)
			}
		}
		if magnet == "" && hash != "" {
			magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + url.QueryEscape(title)
		}
		magnet, mh := normalizeMagnet(magnet)
		if strings.HasPrefix(strings.ToLower(magnet), "magnet:") {
			if hash == "" {
				hash = mh
			}
		}
		if magnet == "" {
			continue
		}
		size, _ := strconv.ParseInt(attrValue(it, "size"), 10, 64)
		if size <= 0 {
			size = it.Enclosure.Length
		}
		if size <= 0 {
			size = it.SizeTag
		}
		seeders, _ := strconv.Atoi(attrValue(it, "seeders"))
		peers, _ := strconv.Atoi(attrValue(it, "peers"))
		out = append(out, Item{
			Title: title, Magnet: magnet, InfoHash: strings.ToLower(hash), Size: size,
			Seeders: seeders, Peers: peers, PublishDate: it.PubDate,
		})
	}
	return out, nil
}
