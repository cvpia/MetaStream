package douban

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"html"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	uaDesktop = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
	uaMobile  = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"
)

// Client talks to Douban directly (no proxy).
type Client struct {
	hc *http.Client
}

// New creates a douban client.
func New() *Client {
	return &Client{hc: &http.Client{Timeout: 15 * time.Second}}
}

// Douban's public list endpoints are rate limited: a rapid burst returns HTTP
// 200 with empty arrays, which used to silently empty auto-plan rules. All
// list requests therefore share one paced queue + in-memory cache.
var (
	doubanBaseURL     = "https://movie.douban.com"
	doubanReqMu       sync.Mutex
	doubanLastReqAt   time.Time
	doubanMinInterval = 3500 * time.Millisecond
	doubanCacheMu     sync.Mutex
	doubanCache       = map[string]doubanCacheEntry{}
	doubanCacheTTL    = 20 * time.Minute
	doubanStaleTTL    = 3 * time.Hour
)

type doubanCacheEntry struct {
	body []byte
	at   time.Time
}

func doubanPace(ctx context.Context) error {
	doubanReqMu.Lock()
	defer doubanReqMu.Unlock()
	if !doubanLastReqAt.IsZero() {
		wait := doubanMinInterval - time.Since(doubanLastReqAt)
		if wait > 0 {
			t := time.NewTimer(wait)
			select {
			case <-ctx.Done():
				t.Stop()
				return ctx.Err()
			case <-t.C:
			}
		}
	}
	doubanLastReqAt = time.Now()
	return nil
}

// fetchListBody GETs a Douban list URL with shared pacing and cache. It
// returns (fresh body, stale body or nil, error). Empty fresh results are
// detected by callers and fall back to stale cache when available.
func (c *Client) fetchListBody(ctx context.Context, rawURL, referer string) ([]byte, []byte, error) {
	now := time.Now()
	doubanCacheMu.Lock()
	var stale []byte
	if e, ok := doubanCache[rawURL]; ok {
		if now.Sub(e.at) < doubanCacheTTL {
			body := append([]byte(nil), e.body...)
			doubanCacheMu.Unlock()
			return body, body, nil
		}
		if now.Sub(e.at) < doubanStaleTTL {
			stale = append([]byte(nil), e.body...)
		}
	}
	doubanCacheMu.Unlock()

	if err := doubanPace(ctx); err != nil {
		return nil, stale, err
	}
	req, _ := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
	req.Header.Set("User-Agent", uaDesktop)
	req.Header.Set("Referer", referer)
	req.Header.Set("Accept", "application/json, text/plain, */*")
	resp, err := c.hc.Do(req)
	if err != nil {
		if stale != nil {
			return stale, stale, nil
		}
		return nil, nil, fmt.Errorf("请求豆瓣失败: %w", err)
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if err != nil {
		if stale != nil {
			return stale, stale, nil
		}
		return nil, nil, err
	}
	if resp.StatusCode != 200 {
		if stale != nil {
			return stale, stale, nil
		}
		return nil, nil, fmt.Errorf("豆瓣 HTTP %d", resp.StatusCode)
	}
	bodyCopy := append([]byte(nil), body...)
	doubanCacheMu.Lock()
	if len(doubanCache) > 200 {
		for k, e := range doubanCache {
			if time.Since(e.at) > doubanStaleTTL {
				delete(doubanCache, k)
			}
		}
	}
	doubanCache[rawURL] = doubanCacheEntry{body: bodyCopy, at: time.Now()}
	doubanCacheMu.Unlock()
	return body, stale, nil
}

// Item is a unified douban result.
type Item struct {
	ID        string  `json:"id"`
	MediaType string  `json:"mediaType"`
	Title     string  `json:"title"`
	Overview  string  `json:"overview"`
	Poster    string  `json:"poster,omitempty"`
	Year      string  `json:"year,omitempty"`
	Vote      float64 `json:"vote"`
	Source    string  `json:"source"`
	Episodes  string  `json:"episodes,omitempty"`
}

// Page is a list result.
type Page struct {
	Page       int    `json:"page"`
	TotalPages int    `json:"totalPages"`
	Total      int    `json:"total"`
	Items      []Item `json:"items"`
}

func parseSearchSubjects(body []byte, mediaType string) ([]Item, error) {
	var raw struct {
		Subjects []struct {
			ID           string `json:"id"`
			Title        string `json:"title"`
			Rate         string `json:"rate"`
			Cover        string `json:"cover"`
			EpisodesInfo string `json:"episodes_info"`
		} `json:"subjects"`
	}
	if err := json.Unmarshal(body, &raw); err != nil {
		return nil, fmt.Errorf("豆瓣响应解析失败: %w", err)
	}
	items := make([]Item, 0, len(raw.Subjects))
	for _, s := range raw.Subjects {
		it := Item{ID: s.ID, MediaType: mediaType, Title: s.Title, Poster: normalizeCover(s.Cover), Source: "douban", Episodes: s.EpisodesInfo}
		if f, err := strconv.ParseFloat(s.Rate, 64); err == nil {
			it.Vote = f
		}
		items = append(items, it)
	}
	return items, nil
}

// List fetches douban subjects by tag.
func (c *Client) List(ctx context.Context, mediaType, tag, sort string, page, pageSize int) (*Page, error) {
	if mediaType != "tv" {
		mediaType = "movie"
	}
	if tag == "" {
		tag = "热门"
	}
	if sort == "" {
		sort = "recommend"
	}
	if page <= 0 {
		page = 1
	}
	if pageSize <= 0 || pageSize > 50 {
		pageSize = 20
	}
	q := url.Values{}
	q.Set("type", mediaType)
	q.Set("tag", tag)
	q.Set("sort", sort)
	q.Set("page_limit", strconv.Itoa(pageSize))
	q.Set("page_start", strconv.Itoa((page-1)*pageSize))
	rawURL := doubanBaseURL + "/j/search_subjects?" + q.Encode()
	body, stale, err := c.fetchListBody(ctx, rawURL, "https://movie.douban.com/explore")
	if err != nil {
		return nil, err
	}
	items, perr := parseSearchSubjects(body, mediaType)
	if perr != nil {
		return nil, perr
	}
	if len(items) == 0 && stale != nil && string(stale) != string(body) {
		if old, oerr := parseSearchSubjects(stale, mediaType); oerr == nil && len(old) > 0 {
			items = old
		}
	}
	if len(items) == 0 {
		return nil, fmt.Errorf("豆瓣列表返回为空（可能触发限流，请稍后重试）")
	}
	out := &Page{Page: page, Items: items}
	total := page*pageSize + len(out.Items)
	if len(out.Items) < pageSize {
		total = (page-1)*pageSize + len(out.Items)
	}
	out.Total = total
	out.TotalPages = (total + pageSize - 1) / pageSize
	if len(out.Items) == pageSize {
		out.TotalPages = page + 1
	}
	return out, nil
}

// AdvancedQuery carries the structured filters Douban's new_search_subjects
// endpoint understands: tags (type / genre / region / category / year),
// rating range and sort code (U 综合, S 评分, R 最新上映).
type AdvancedQuery struct {
	MediaType string
	Tags      []string
	Sort      string
	MinRating float64
	MaxRating float64
	Limit     int
}

// SearchAdvanced queries /j/new_search_subjects with Chinese tags so year,
// genre, region and rating filters actually take effect. Results only come
// from the first page (Douban caps this endpoint at 20 items).
func (c *Client) SearchAdvanced(ctx context.Context, in AdvancedQuery) ([]Item, error) {
	mt := "movie"
	if in.MediaType == "tv" {
		mt = "tv"
	}
	tags := []string{"电影"}
	if mt == "tv" {
		tags = []string{"电视剧"}
	}
	seen := map[string]bool{tags[0]: true}
	for _, t := range in.Tags {
		t = strings.TrimSpace(t)
		if t == "" || seen[t] {
			continue
		}
		seen[t] = true
		tags = append(tags, t)
	}
	sortCode := strings.ToUpper(strings.TrimSpace(in.Sort))
	switch sortCode {
	case "U", "S", "R":
	default:
		sortCode = "U"
	}
	maxR := in.MaxRating
	if maxR <= 0 || maxR > 10 {
		maxR = 10
	}
	if in.MinRating < 0 {
		in.MinRating = 0
	}
	limit := in.Limit
	if limit <= 0 || limit > 20 {
		limit = 20
	}
	q := url.Values{}
	q.Set("sort", sortCode)
	q.Set("range", fmt.Sprintf("%.0f,%.0f", in.MinRating, maxR))
	q.Set("tags", strings.Join(tags, ","))
	q.Set("start", "0")
	q.Set("limit", strconv.Itoa(limit))
	rawURL := doubanBaseURL + "/j/new_search_subjects?" + q.Encode()
	body, stale, err := c.fetchListBody(ctx, rawURL, "https://movie.douban.com/explore")
	if err != nil {
		return nil, err
	}
	items, perr := parseNewSearchSubjects(body, mt)
	if perr != nil {
		return nil, perr
	}
	if len(items) == 0 && stale != nil && string(stale) != string(body) {
		if old, oerr := parseNewSearchSubjects(stale, mt); oerr == nil && len(old) > 0 {
			items = old
		}
	}
	if len(items) == 0 && len(tags) == 1 {
		// Only the base type tag was requested, so an empty list means the
		// endpoint is rate limiting rather than a filter with no matches.
		return nil, fmt.Errorf("豆瓣列表返回为空（可能触发限流，请稍后重试）")
	}
	return items, nil
}

func parseNewSearchSubjects(body []byte, mediaType string) ([]Item, error) {
	var raw struct {
		Data []struct {
			ID    string `json:"id"`
			Title string `json:"title"`
			Rate  string `json:"rate"`
			Cover string `json:"cover"`
		} `json:"data"`
	}
	if err := json.Unmarshal(body, &raw); err != nil {
		return nil, fmt.Errorf("豆瓣响应解析失败: %w", err)
	}
	items := make([]Item, 0, len(raw.Data))
	for _, s := range raw.Data {
		it := Item{ID: s.ID, MediaType: mediaType, Title: s.Title, Poster: normalizeCover(s.Cover), Source: "douban"}
		if f, err := strconv.ParseFloat(s.Rate, 64); err == nil {
			it.Vote = f
		}
		items = append(items, it)
	}
	return items, nil
}

// Search uses the suggest endpoint.
func (c *Client) Search(ctx context.Context, q string) ([]Item, error) {
	u := "https://movie.douban.com/j/subject_suggest?q=" + url.QueryEscape(q)
	req, _ := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	req.Header.Set("User-Agent", uaDesktop)
	req.Header.Set("Referer", "https://movie.douban.com/")
	resp, err := c.hc.Do(req)
	if err != nil {
		return nil, fmt.Errorf("豆瓣搜索失败: %w", err)
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if err != nil {
		return nil, err
	}
	var raw []struct {
		Title   string `json:"title"`
		Img     string `json:"img"`
		Year    string `json:"year"`
		ID      string `json:"id"`
		Type    string `json:"type"`
		Sub     string `json:"sub_title"`
		Episode string `json:"episode"`
	}
	if err := json.Unmarshal(body, &raw); err != nil {
		return nil, fmt.Errorf("豆瓣搜索解析失败")
	}
	out := make([]Item, 0, len(raw))
	for _, r := range raw {
		if r.Type != "movie" && r.Type != "tv" {
			continue
		}
		out = append(out, Item{
			ID: r.ID, MediaType: r.Type, Title: r.Title, Poster: normalizeCover(r.Img), Year: r.Year,
			Source: "douban", Overview: r.Sub, Episodes: r.Episode,
		})
	}
	return out, nil
}

var (
	reScript = regexp.MustCompile(`(?s)<script[^>]*>.*?</script>`)
	reTag    = regexp.MustCompile(`<[^>]+>`)
)

func stripTags(s string) string {
	s = reTag.ReplaceAllString(s, "")
	s = html.UnescapeString(s)
	return strings.TrimSpace(s)
}

// doubanGenres is Douban's fixed genre vocabulary, used to separate genres
// from countries in the unlabeled mobile meta line.
var doubanGenres = map[string]bool{
	"剧情": true, "喜剧": true, "动作": true, "爱情": true, "科幻": true, "动画": true,
	"悬疑": true, "惊悚": true, "恐怖": true, "犯罪": true, "同性": true, "音乐": true,
	"歌舞": true, "传记": true, "历史": true, "战争": true, "西部": true, "奇幻": true,
	"冒险": true, "灾难": true, "武侠": true, "古装": true, "运动": true, "黑色电影": true,
	"纪录片": true, "短片": true, "情色": true, "家庭": true, "儿童": true, "真人秀": true,
	"脱口秀": true, "访谈": true,
}

// Detail is the parsed detail of a douban subject.
type Detail struct {
	Item
	Backdrop  string   `json:"backdrop,omitempty"`
	Genres    []string `json:"genres,omitempty"`
	Countries []string `json:"countries,omitempty"`
	Runtime   string   `json:"runtime,omitempty"`
	Date      string   `json:"date,omitempty"`
}

var (
	reAttrSrc     = regexp.MustCompile(`(?:data-src|src)="([^"]+)"`)
	rePosterID    = regexp.MustCompile(`/public/(p\d+)\.(?:jpg|jpeg|png|webp)`)
	reStillURL    = regexp.MustCompile(`https?://img\d+\.doubanio\.com/view/photo/[ls]/public/[^"'<> ]+\.(?:jpg|jpeg|png|webp)`)
	reSignedPhoto = regexp.MustCompile(`https?://qnmob\d+-sign\.doubanio\.com/view/photo/[^"'<> ]+`)
)

// normalizeCover cleans a Douban image URL and upgrades it to a stable poster URL.
func normalizeCover(raw string) string {
	raw = strings.TrimSpace(html.UnescapeString(raw))
	if raw == "" {
		return ""
	}
	if strings.HasPrefix(raw, "//") {
		raw = "https:" + raw
	}
	if strings.HasPrefix(raw, "http://") {
		raw = "https://" + strings.TrimPrefix(raw, "http://")
	}
	if !strings.Contains(raw, "doubanio.com") && !strings.HasPrefix(raw, "https://image.tmdb.org") {
		return ""
	}
	// Signed mobile CDN URLs expire; rebuild the canonical unsigned poster URL.
	if strings.Contains(raw, "-sign.doubanio.com") {
		if m := rePosterID.FindStringSubmatch(raw); len(m) > 1 {
			return "https://img3.doubanio.com/view/photo/s_ratio_poster/public/" + m[1] + ".jpg"
		}
	}
	return raw
}

// canonicalPoster derives the standard portrait poster URL from any Douban photo URL.
func canonicalPoster(raw string) string {
	u := normalizeCover(raw)
	if u == "" {
		return ""
	}
	if m := rePosterID.FindStringSubmatch(u); len(m) > 1 {
		return "https://img3.doubanio.com/view/photo/s_ratio_poster/public/" + m[1] + ".jpg"
	}
	return u
}

// Detail fetches and parses the mobile subject page.
func (c *Client) Detail(ctx context.Context, mediaType, id string) (*Detail, error) {
	if mediaType != "tv" {
		mediaType = "movie"
	}
	u := "https://m.douban.com/movie/subject/" + url.PathEscape(id) + "/"
	req, _ := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	req.Header.Set("User-Agent", uaMobile)
	req.Header.Set("Accept", "text/html,application/xhtml+xml")
	req.Header.Set("Referer", "https://m.douban.com/")
	resp, err := c.hc.Do(req)
	if err != nil {
		return nil, fmt.Errorf("请求豆瓣详情失败: %w", err)
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if err != nil {
		return nil, err
	}
	if resp.StatusCode != 200 {
		return nil, fmt.Errorf("豆瓣详情 HTTP %d", resp.StatusCode)
	}
	s := string(body)
	d := &Detail{Item: Item{ID: id, MediaType: mediaType, Source: "douban"}}
	// title
	if m := regexp.MustCompile(`class="sub-title">([^<]*)<`).FindStringSubmatch(s); len(m) > 1 {
		d.Title = html.UnescapeString(strings.TrimSpace(m[1]))
	}
	if d.Title == "" {
		if m := regexp.MustCompile(`<meta property="og:title" content="([^"]+)"`).FindStringSubmatch(s); len(m) > 1 {
			t := html.UnescapeString(m[1])
			if i := strings.Index(t, " - "); i > 0 {
				t = t[:i]
			}
			d.Title = strings.TrimSpace(t)
		}
	}
	// original title / year
	if m := regexp.MustCompile(`class="sub-original-title">([^<]*)<`).FindStringSubmatch(s); len(m) > 1 {
		ot := html.UnescapeString(m[1])
		if ym := regexp.MustCompile(`[（(](\d{4})[)）]`).FindStringSubmatch(ot); len(ym) > 1 {
			d.Year = ym[1]
		}
	}
	// poster: try the mobile cover block first, then meta tags, then any
	// portrait poster URL embedded in the page (some subjects omit sub-cover).
	if m := regexp.MustCompile(`(?s)class="sub-cover"[^>]*>\s*<img[^>]+(?:data-src|src)="([^"]+)"`).FindStringSubmatch(s); len(m) > 1 {
		d.Poster = canonicalPoster(m[1])
	}
	if d.Poster == "" {
		for _, pat := range []string{
			`<meta[^>]+(?:property|name|itemprop)="(?:og:image|image|weixin:image)"[^>]+content="([^"]+)"`,
			`<meta[^>]+content="([^"]+)"[^>]+(?:property|name|itemprop)="(?:og:image|image|weixin:image)"`,
		} {
			if m := regexp.MustCompile(pat).FindStringSubmatch(s); len(m) > 1 {
				if u := canonicalPoster(m[1]); u != "" {
					d.Poster = u
					break
				}
			}
		}
	}
	if d.Poster == "" {
		for _, m := range reAttrSrc.FindAllStringSubmatch(s, -1) {
			if strings.Contains(m[1], "/view/photo/") && (strings.Contains(m[1], "s_ratio_poster") || strings.Contains(m[1], "m_ratio_poster") || strings.Contains(m[1], "large/public")) {
				if u := canonicalPoster(m[1]); u != "" {
					d.Poster = u
					break
				}
			}
		}
	}
	if d.Poster == "" {
		if m := rePosterID.FindStringSubmatch(s); len(m) > 1 {
			d.Poster = "https://img3.doubanio.com/view/photo/s_ratio_poster/public/" + m[1] + ".jpg"
		}
	}
	// still / promotional image from subject-pics (used as the player backdrop)
	if pics := strings.Index(s, `class="subject-pics"`); pics >= 0 {
		tail := s[pics:]
		if end := strings.Index(tail, `</section>`); end > 0 {
			tail = tail[:end]
		}
		for _, u := range reStillURL.FindAllString(tail, -1) {
			if strings.Contains(u, "/view/photo/s/public/") || strings.Contains(u, "/view/photo/l/public/") {
				d.Backdrop = normalizeCover(u)
				break
			}
		}
	}
	// meta: 国家 / 地区 / 剧情 / 惊悚 / 2026-05-18(电影节)上映 / 片长146分钟
	// Douban's mobile meta line is unlabeled, so classify tokens by a known
	// genre vocabulary; everything else (non-date) is a country/region.
	if m := regexp.MustCompile(`(?s)class="sub-meta">\s*([^<]+?)\s*</div>`).FindStringSubmatch(s); len(m) > 1 {
		meta := html.UnescapeString(m[1])
		parts := strings.Split(strings.ReplaceAll(meta, "\n", " "), "/")
		reDateOnly := regexp.MustCompile(`^\d{4}(?:-\d{2}(?:-\d{2})?)?$`)
		reParen := regexp.MustCompile(`[（(][^）)]*[）)]`)
		for _, p := range parts {
			p = strings.TrimSpace(p)
			if p == "" {
				continue
			}
			switch {
			case strings.HasSuffix(p, "上映") || strings.HasSuffix(p, "首播"):
				d.Date = strings.TrimSpace(reParen.ReplaceAllString(strings.TrimSuffix(strings.TrimSuffix(p, "上映"), "首播"), ""))
				if ym := regexp.MustCompile(`(\d{4})`).FindStringSubmatch(d.Date); len(ym) > 1 && d.Year == "" {
					d.Year = ym[1]
				}
			case strings.HasPrefix(p, "片长") || strings.HasPrefix(p, "单集片长"):
				d.Runtime = strings.TrimPrefix(strings.TrimPrefix(p, "单集片长"), "片长")
			case strings.HasPrefix(p, "集数"):
				d.Episodes = strings.TrimSpace(strings.TrimPrefix(p, "集数"))
			case reDateOnly.MatchString(p):
				if d.Date == "" {
					d.Date = p
				}
				if ym := regexp.MustCompile(`(\d{4})`).FindStringSubmatch(p); len(ym) > 1 && d.Year == "" {
					d.Year = ym[1]
				}
			default:
				tokens := strings.Fields(p)
				if len(tokens) > 0 {
					allGenre := true
					for _, tk := range tokens {
						if !doubanGenres[tk] {
							allGenre = false
							break
						}
					}
					if allGenre {
						d.Genres = append(d.Genres, tokens...)
						continue
					}
				}
				for _, c := range strings.FieldsFunc(p, func(r rune) bool {
					return r == ',' || r == '，' || r == '、' || r == ' ' || r == '\u3000'
				}) {
					if c = strings.TrimSpace(c); c != "" {
						d.Countries = append(d.Countries, c)
					}
				}
			}
		}
	}
	// rating + overview from meta description
	if m := regexp.MustCompile(`<meta name="description" content="([^"]*)"`).FindStringSubmatch(s); len(m) > 1 {
		desc := html.UnescapeString(m[1])
		if rm := regexp.MustCompile(`豆瓣评分：([\d.]+)`).FindStringSubmatch(desc); len(rm) > 1 {
			d.Vote, _ = strconv.ParseFloat(rm[1], 64)
		}
		if im := regexp.MustCompile(`简介：([\s\S]*)$`).FindStringSubmatch(desc); len(im) > 1 {
			d.Overview = strings.TrimSpace(im[1])
		}
	}
	// Prefer the full intro paragraph when present (meta description is truncated).
	if full := extractClamp(s); len([]rune(full)) > len([]rune(d.Overview)) {
		d.Overview = full
	}
	if d.Overview == "" {
		d.Overview = extractClamp(s)
	}
	if d.Overview == "" {
		return nil, errors.New("未能解析豆瓣条目")
	}
	return d, nil
}

func extractClamp(s string) string {
	m := regexp.MustCompile(`<p data-clamp="3">\s*([\s\S]*?)</p>`).FindStringSubmatch(s)
	if len(m) < 2 {
		return ""
	}
	p := strings.ReplaceAll(m[1], "<br/>", "\n")
	p = strings.ReplaceAll(p, "<br>", "\n")
	return stripTags(p)
}

func splitTrim(s, sep string) []string {
	out := []string{}
	for _, p := range strings.Split(s, sep) {
		if t := strings.TrimSpace(p); t != "" {
			out = append(out, t)
		}
	}
	return out
}
