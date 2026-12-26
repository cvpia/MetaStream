package jying

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Client logs in to jying.top with a normal account (same flow as the
// website: /api/csrf/ -> POST /api/app/login/) and calls the website's own
// /api/app/... endpoints with the issued token + csrf cookie. It never uses the
// personal X-API-Key read API. When a request comes back unauthorized it logs
// in again automatically and retries once.
type Client struct {
	baseURL  string
	username string
	password string
	hc       *http.Client

	mu    sync.Mutex
	token string
	csrf  string
	// onAuth is called after every successful login so the caller can persist
	// the refreshed token / csrf cookie.
	onAuth func(token, csrf string)
}

const browserUA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

// New creates a jying client. token/csrf are the cached session from a previous
// login and may be empty; username/password are used for (re)login.
func New(baseURL, username, password, token, csrf string, onAuth func(token, csrf string)) *Client {
	baseURL = strings.TrimRight(strings.TrimSpace(baseURL), "/")
	if baseURL == "" {
		baseURL = "https://www.jying.top"
	}
	return &Client{
		baseURL:  baseURL,
		username: strings.TrimSpace(username),
		password: password,
		token:    strings.TrimSpace(token),
		csrf:     strings.TrimSpace(csrf),
		hc:       &http.Client{Timeout: 20 * time.Second},
		onAuth:   onAuth,
	}
}

// Movie is a jying movie entry.
type Movie struct {
	ID            int      `json:"id"`
	Title         string   `json:"title"`
	Description   string   `json:"description"`
	Cover         string   `json:"cover"`
	BackdropURL   string   `json:"backdrop_url"`
	MovieType     string   `json:"movie_type"`
	MovieTypeDisp string   `json:"movie_type_display"`
	TMDBID        string   `json:"tmdb_id"`
	TMDBMediaType string   `json:"tmdb_media_type"`
	ReleaseYear   int      `json:"release_year"`
	Year          int      `json:"year"`
	ResourceCount int      `json:"resource_count"`
	NetdiskCount  int      `json:"netdisk_count"`
	Director      string   `json:"director,omitempty"`
	Actors        string   `json:"actors,omitempty"`
	Region        string   `json:"region,omitempty"`
	Category      string   `json:"category,omitempty"`
	CategoryName  string   `json:"category_name,omitempty"`
	CategorySlug  string   `json:"category_slug,omitempty"`
	Tags          []string `json:"tags,omitempty"`
	TagNames      []string `json:"tag_names,omitempty"`
	Views         int      `json:"views,omitempty"`
	CreatedAt     string   `json:"created_at,omitempty"`
}

// Resource is a share link attached to a movie. The website list API does not
// include the real link: it exposes link_exposed + access_ticket and the link
// must be requested per resource via Access.
type Resource struct {
	ID               int    `json:"id"`
	ResourceType     string `json:"resource_type"`
	ResourceTypeDisp string `json:"resource_type_display"`
	ShareLink        string `json:"share_link"`
	ExtractionCode   string `json:"extraction_code"`
	AccessCode       string `json:"access_code,omitempty"`
	Description      string `json:"description"`
	ResourceDesc     string `json:"resource_description,omitempty"`
	FileSize         string `json:"file_size"`
	Resolution       string `json:"resolution"`
	LinkExposed      bool   `json:"link_exposed"`
	LinkHiddenReason string `json:"link_hidden_reason"`
	AccessTicket     string `json:"access_ticket,omitempty"`
	AccessMode       string `json:"access_mode,omitempty"`
	AccessEndpoint   string `json:"access_endpoint,omitempty"`
	AddedBy          string `json:"added_by"`
	AddedAt          string `json:"added_at"`
}

// Is115 reports whether the resource is a 115 share.
func (r Resource) Is115() bool {
	t := strings.ToLower(r.ResourceType + " " + r.ResourceTypeDisp + " " + r.ShareLink)
	if strings.Contains(t, "115") {
		return true
	}
	// Also recognise 115 share hosts without a "115" resource_type.
	u, err := url.Parse(r.ShareLink)
	if err == nil {
		h := strings.ToLower(u.Hostname())
		return h == "115.com" || strings.HasSuffix(h, ".115.com") || h == "115cdn.com" || strings.HasSuffix(h, ".115cdn.com")
	}
	return false
}

// SearchResult is a page of movies.
type SearchResult struct {
	Page       int     `json:"page"`
	PageSize   int     `json:"page_size"`
	TotalPages int     `json:"total_pages"`
	TotalCount int     `json:"total_count"`
	Count      int     `json:"count"`
	HasMore    bool    `json:"has_more"`
	NextCursor string  `json:"next_cursor"`
	Results    []Movie `json:"results"`
}

type apiEnvelope struct {
	Status  string          `json:"status"`
	Message string          `json:"message"`
	Token   string          `json:"token"`
	Target  string          `json:"target"`
	Data    json.RawMessage `json:"data"`
}

func (c *Client) headers(req *http.Request, withAuth bool) {
	req.Header.Set("Accept", "application/json, text/plain, */*")
	req.Header.Set("User-Agent", browserUA)
	req.Header.Set("Origin", c.baseURL)
	req.Header.Set("Referer", c.baseURL+"/")
	if withAuth {
		c.mu.Lock()
		token, csrf := c.token, c.csrf
		c.mu.Unlock()
		if token != "" {
			req.Header.Set("X-App-User-Token", token)
		}
		if csrf != "" {
			req.Header.Set("X-CSRFToken", csrf)
			req.AddCookie(&http.Cookie{Name: "csrftoken", Value: csrf})
		}
	}
}

// Login authenticates with username/password and stores the issued token.
func (c *Client) Login(ctx context.Context) error {
	if c.username == "" || c.password == "" {
		return errors.New("尚未配置聚影账号密码，请前往「系统设置 → 聚影」填写")
	}
	// 1) obtain csrftoken cookie
	csrf := ""
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, c.baseURL+"/api/csrf/", nil)
	if err != nil {
		return err
	}
	c.headers(req, false)
	req.Header.Set("X-Requested-With", "XMLHttpRequest")
	resp, err := c.hc.Do(req)
	if err != nil {
		return fmt.Errorf("请求聚影失败: %w", err)
	}
	for _, ck := range resp.Cookies() {
		if ck.Name == "csrftoken" && ck.Value != "" {
			csrf = ck.Value
		}
	}
	io.Copy(io.Discard, io.LimitReader(resp.Body, 1<<20))
	resp.Body.Close()

	// 2) POST /api/app/login/
	body, _ := json.Marshal(map[string]string{"username": c.username, "password": c.password})
	req, err = http.NewRequestWithContext(ctx, http.MethodPost, c.baseURL+"/api/app/login/", strings.NewReader(string(body)))
	if err != nil {
		return err
	}
	c.headers(req, false)
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("X-Requested-With", "XMLHttpRequest")
	if csrf != "" {
		req.Header.Set("X-CSRFToken", csrf)
		req.AddCookie(&http.Cookie{Name: "csrftoken", Value: csrf})
	}
	resp, err = c.hc.Do(req)
	if err != nil {
		return fmt.Errorf("登录聚影失败: %w", err)
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(io.LimitReader(resp.Body, 2<<20))
	if err != nil {
		return err
	}
	for _, ck := range resp.Cookies() {
		if ck.Name == "csrftoken" && ck.Value != "" {
			csrf = ck.Value
		}
	}
	var env apiEnvelope
	_ = json.Unmarshal(raw, &env)
	token := env.Token
	if token == "" && len(env.Data) > 0 {
		var inner struct {
			Token string `json:"token"`
		}
		if json.Unmarshal(env.Data, &inner) == nil {
			token = inner.Token
		}
	}
	if token == "" {
		msg := env.Message
		if msg == "" {
			msg = fmt.Sprintf("HTTP %d", resp.StatusCode)
		}
		return fmt.Errorf("聚影登录失败：%s", msg)
	}
	c.mu.Lock()
	c.token = token
	c.csrf = csrf
	c.mu.Unlock()
	if c.onAuth != nil {
		c.onAuth(token, csrf)
	}
	return nil
}

func (c *Client) ensureAuth(ctx context.Context) error {
	c.mu.Lock()
	has := c.token != ""
	c.mu.Unlock()
	if has {
		return nil
	}
	return c.Login(ctx)
}

// do performs an authenticated request. On 401/403 (expired token) it logs in
// again and retries once.
func (c *Client) do(ctx context.Context, method, path string, q url.Values, body any, out any) error {
	if err := c.ensureAuth(ctx); err != nil {
		return err
	}
	for attempt := 0; attempt < 2; attempt++ {
		env, raw, status, err := c.doOnce(ctx, method, path, q, body)
		if err != nil {
			return err
		}
		if status == http.StatusUnauthorized || status == http.StatusForbidden ||
			(env.Status == "error" && (strings.Contains(env.Message, "登录") || strings.Contains(env.Message, "凭证") || strings.Contains(env.Message, "权限"))) {
			if attempt == 0 {
				if lerr := c.Login(ctx); lerr != nil {
					return lerr
				}
				continue
			}
			msg := env.Message
			if msg == "" {
				msg = fmt.Sprintf("HTTP %d", status)
			}
			return fmt.Errorf("聚影：%s", msg)
		}
		if env.Status != "" && env.Status != "success" {
			msg := env.Message
			if msg == "" {
				msg = fmt.Sprintf("HTTP %d", status)
			}
			return fmt.Errorf("聚影：%s", msg)
		}
		if status < 200 || status >= 300 {
			return fmt.Errorf("聚影响应异常 (HTTP %d)", status)
		}
		if out == nil {
			return nil
		}
		payload := raw
		if len(env.Data) > 0 && string(env.Data) != "null" {
			payload = env.Data
		}
		if err := json.Unmarshal(payload, out); err != nil {
			return fmt.Errorf("聚影数据解析失败: %w", err)
		}
		return nil
	}
	return errors.New("聚影登录状态失效，请检查账号密码")
}

func (c *Client) doOnce(ctx context.Context, method, path string, q url.Values, body any) (apiEnvelope, []byte, int, error) {
	u := c.baseURL + path
	if len(q) > 0 {
		u += "?" + q.Encode()
	}
	var rd io.Reader
	if body != nil {
		b, err := json.Marshal(body)
		if err != nil {
			return apiEnvelope{}, nil, 0, err
		}
		rd = strings.NewReader(string(b))
	}
	req, err := http.NewRequestWithContext(ctx, method, u, rd)
	if err != nil {
		return apiEnvelope{}, nil, 0, err
	}
	c.headers(req, true)
	req.Header.Set("X-Requested-With", "XMLHttpRequest")
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	resp, err := c.hc.Do(req)
	if err != nil {
		return apiEnvelope{}, nil, 0, fmt.Errorf("请求聚影失败: %w", err)
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(io.LimitReader(resp.Body, 8<<20))
	if err != nil {
		return apiEnvelope{}, nil, resp.StatusCode, err
	}
	var env apiEnvelope
	if err := json.Unmarshal(raw, &env); err != nil {
		return apiEnvelope{}, raw, resp.StatusCode, fmt.Errorf("聚影响应异常 (HTTP %d)", resp.StatusCode)
	}
	return env, raw, resp.StatusCode, nil
}

// Search lists / searches movies. q may be empty for the latest list.
func (c *Client) Search(ctx context.Context, q, movieType string, year, page, pageSize int) (*SearchResult, error) {
	return c.search(ctx, q, movieType, year, page, pageSize, true)
}

func (c *Client) search(ctx context.Context, q, movieType string, year, page, pageSize int, fuzzy bool) (*SearchResult, error) {
	v := url.Values{}
	if strings.TrimSpace(q) != "" {
		v.Set("q", strings.TrimSpace(q))
		if fuzzy {
			v.Set("fuzzy", "true")
		}
	}
	if movieType != "" {
		v.Set("type", movieType)
	}
	if year > 0 {
		v.Set("year", strconv.Itoa(year))
	}
	if page <= 0 {
		page = 1
	}
	if pageSize <= 0 {
		pageSize = 20
	}
	if pageSize > 50 {
		pageSize = 50
	}
	v.Set("page", strconv.Itoa(page))
	v.Set("page_size", strconv.Itoa(pageSize))
	var out SearchResult
	if err := c.do(ctx, http.MethodGet, "/api/app/movies/", v, nil, &out); err != nil {
		return nil, err
	}
	if out.Results == nil {
		out.Results = []Movie{}
	}
	return &out, nil
}

// Detail fetches one movie.
func (c *Client) Detail(ctx context.Context, id int) (*Movie, error) {
	var out Movie
	if err := c.do(ctx, http.MethodGet, fmt.Sprintf("/api/app/movie/%d/detail/", id), nil, nil, &out); err != nil {
		return nil, err
	}
	return &out, nil
}

// Resources fetches resources of a movie (up to 3 pages). ShareLink is usually
// empty here; use Access to exchange the access_ticket for the real link.
func (c *Client) Resources(ctx context.Context, id int) ([]Resource, error) {
	all := []Resource{}
	for page := 1; page <= 3; page++ {
		v := url.Values{}
		v.Set("page", strconv.Itoa(page))
		v.Set("page_size", "20")
		var out struct {
			MovieID   int        `json:"movie_id"`
			Title     string     `json:"title"`
			PageSize  int        `json:"page_size"`
			HasMore   bool       `json:"has_more"`
			Total     int        `json:"total_count"`
			Resources []Resource `json:"resources"`
		}
		if err := c.do(ctx, http.MethodGet, fmt.Sprintf("/api/app/movie/%d/resources/", id), v, nil, &out); err != nil {
			return nil, err
		}
		all = append(all, out.Resources...)
		if !out.HasMore || len(out.Resources) == 0 {
			break
		}
	}
	return all, nil
}

// Access exchanges a resource's access_ticket for its real share link.
func (c *Client) Access(ctx context.Context, resourceID int, ticket string) (string, error) {
	if ticket == "" {
		return "", errors.New("资源缺少访问票据")
	}
	env, raw, status, err := c.doOnce(ctx, http.MethodPost, fmt.Sprintf("/api/app/resource/%d/access/", resourceID), nil, map[string]string{"access_ticket": ticket})
	if err != nil {
		return "", err
	}
	if status == http.StatusUnauthorized {
		if lerr := c.Login(ctx); lerr != nil {
			return "", lerr
		}
		env, raw, status, err = c.doOnce(ctx, http.MethodPost, fmt.Sprintf("/api/app/resource/%d/access/", resourceID), nil, map[string]string{"access_ticket": ticket})
		if err != nil {
			return "", err
		}
	}
	if env.Status == "error" {
		msg := env.Message
		if msg == "" {
			msg = fmt.Sprintf("HTTP %d", status)
		}
		return "", errors.New(msg)
	}
	target := strings.TrimSpace(env.Target)
	if target == "" && len(env.Data) > 0 {
		var inner struct {
			Target string `json:"target"`
			URL    string `json:"url"`
			Link   string `json:"share_link"`
		}
		if json.Unmarshal(env.Data, &inner) == nil {
			target = firstNonEmpty(inner.Target, inner.URL, inner.Link)
		}
	}
	if target == "" {
		var inner struct {
			Target string `json:"target"`
			URL    string `json:"url"`
			Link   string `json:"share_link"`
		}
		if json.Unmarshal(raw, &inner) == nil {
			target = firstNonEmpty(inner.Target, inner.URL, inner.Link)
		}
	}
	if target == "" {
		return "", errors.New("资源链接为空")
	}
	return target, nil
}

func firstNonEmpty(vals ...string) string {
	for _, v := range vals {
		if strings.TrimSpace(v) != "" {
			return strings.TrimSpace(v)
		}
	}
	return ""
}

// Ping logs in (if needed) and verifies the session with a lightweight search.
func (c *Client) Ping(ctx context.Context) (time.Duration, error) {
	start := time.Now()
	if err := c.Login(ctx); err != nil {
		return time.Since(start), err
	}
	if _, err := c.search(ctx, "测试", "", 0, 1, 1, true); err != nil {
		return time.Since(start), err
	}
	return time.Since(start), nil
}

// ---------- Matching ----------

// Candidate is a matched jying movie with its 115 resources.
type Candidate struct {
	Movie     Movie      `json:"movie"`
	Score     float64    `json:"score"`
	Resources []Resource `json:"resources"`
	AllCount  int        `json:"allCount"`
	Total115  int        `json:"total115"`
}

// FindResult is the result of resolving a title to 115 resources.
type FindResult struct {
	Title      string      `json:"title"`
	Query      string      `json:"query"`
	Candidates []Candidate `json:"candidates"`
	First115   int         `json:"firstResourceId"`
}

func normTitle(s string) string {
	s = strings.ToLower(strings.TrimSpace(s))
	repl := strings.NewReplacer(" ", "", "　", "", ":", "", "：", "", "·", "", "-", "", "_", "", "・", "", "•", "", "'", "", "’", "", "“", "", "”", "", "!", "", "！", "", "?", "", "？", "", "（", "(", "）", ")", "\t", "")
	s = repl.Replace(s)
	// strip common season suffixes
	for _, suf := range []string{"第一季", "第二季", "第三季", "第四季", "第1季", "第2季", "第3季", "第4季", "season1", "season2", "season3"} {
		s = strings.ReplaceAll(s, suf, "")
	}
	return s
}

func levenshtein(a, b []rune) int {
	la, lb := len(a), len(b)
	if la == 0 {
		return lb
	}
	if lb == 0 {
		return la
	}
	prev := make([]int, lb+1)
	cur := make([]int, lb+1)
	for j := 0; j <= lb; j++ {
		prev[j] = j
	}
	for i := 1; i <= la; i++ {
		cur[0] = i
		for j := 1; j <= lb; j++ {
			cost := 1
			if a[i-1] == b[j-1] {
				cost = 0
			}
			m := prev[j] + 1
			if cur[j-1]+1 < m {
				m = cur[j-1] + 1
			}
			if prev[j-1]+cost < m {
				m = prev[j-1] + cost
			}
			cur[j] = m
		}
		prev, cur = cur, prev
	}
	return prev[lb]
}

func titleScore(query, title string) float64 {
	q, t := normTitle(query), normTitle(title)
	if q == "" || t == "" {
		return 0
	}
	if q == t {
		return 100
	}
	if strings.Contains(t, q) || strings.Contains(q, t) {
		// prefer close length ratio
		longer := len([]rune(t))
		if len([]rune(q)) > longer {
			longer = len([]rune(q))
		}
		shorter := len([]rune(t)) + len([]rune(q)) - longer
		ratio := float64(shorter) / float64(longer)
		return 60 + 20*ratio
	}
	d := levenshtein([]rune(q), []rune(t))
	maxLen := len([]rune(q))
	if len([]rune(t)) > maxLen {
		maxLen = len([]rune(t))
	}
	sim := 1 - float64(d)/float64(maxLen)
	if sim < 0 {
		sim = 0
	}
	return sim * 75
}

func typeBonus(mediaType, movieType string) float64 {
	mt := strings.ToLower(movieType)
	switch mediaType {
	case "movie":
		if mt == "movie" {
			return 12
		}
		if mt == "anime" || mt == "doc" {
			return 4
		}
		return 0
	case "tv":
		if mt == "tv" || mt == "anime" || mt == "doc" {
			return 12
		}
		return 0
	}
	return 0
}

// Find115 searches jying for the title (and optionally TMDB ID) and returns candidates with 115 resources.
func (c *Client) Find115(ctx context.Context, title, altTitle string, year, tmdbID int, mediaType string) (*FindResult, error) {
	type querySpec struct {
		q      string
		fuzzy  bool
		tmdbID string // non-empty when q is an exact TMDB ID lookup
	}
	queries := []querySpec{}
	tmdbIDStr := ""
	if tmdbID > 0 {
		tmdbIDStr = strconv.Itoa(tmdbID)
		// jying's q parameter also matches tmdb_id; this is the most reliable lookup.
		queries = append(queries, querySpec{q: tmdbIDStr, fuzzy: false, tmdbID: tmdbIDStr})
	}
	if strings.TrimSpace(title) != "" {
		queries = append(queries, querySpec{q: strings.TrimSpace(title), fuzzy: true})
	}
	if a := strings.TrimSpace(altTitle); a != "" && normTitle(a) != normTitle(title) {
		queries = append(queries, querySpec{q: a, fuzzy: true})
	}
	if len(queries) == 0 {
		return nil, errors.New("标题为空")
	}
	res := &FindResult{Title: title, Candidates: []Candidate{}}
	seen := map[int]bool{}
	type scored struct {
		m Movie
		s float64
	}
	has115 := func() bool {
		for _, cd := range res.Candidates {
			if cd.Total115 > 0 {
				return true
			}
		}
		return false
	}
	for _, spec := range queries {
		for page := 1; page <= 2; page++ {
			sr, err := c.search(ctx, spec.q, "", 0, page, 50, spec.fuzzy)
			if err != nil {
				return nil, err
			}
			res.Query = spec.q
			list := []scored{}
			for _, m := range sr.Results {
				var score float64
				if spec.tmdbID != "" {
					// Exact TMDB ID match is authoritative; skip everything else.
					if m.TMDBID != spec.tmdbID {
						continue
					}
					score = 200
				} else {
					score = titleScore(spec.q, m.Title)
					if altTitle != "" {
						if alt := titleScore(altTitle, m.Title); alt > score {
							score = alt
						}
					}
					if tmdbIDStr != "" && m.TMDBID == tmdbIDStr {
						score += 100
					}
					if year > 0 && m.ReleaseYear > 0 {
						diff := m.ReleaseYear - year
						if diff < 0 {
							diff = -diff
						}
						switch {
						case diff == 0:
							score += 15
						case diff == 1:
							score += 5
						case diff >= 3:
							score -= 10
						}
					}
					score += typeBonus(mediaType, m.MovieType)
					if score < 40 && !(m.NetdiskCount > 0 && score >= 30) {
						continue
					}
				}
				list = append(list, scored{m, score})
			}
			sort.SliceStable(list, func(i, j int) bool { return list[i].s > list[j].s })
			for _, it := range list {
				if len(res.Candidates) >= 6 {
					break
				}
				if seen[it.m.ID] {
					continue
				}
				seen[it.m.ID] = true
				rs, err := c.Resources(ctx, it.m.ID)
				if err != nil {
					continue
				}
				cand := Candidate{Movie: it.m, Score: it.s, AllCount: len(rs), Resources: make([]Resource, 0, len(rs))}
				resolved := 0
				for _, r := range rs {
					if !r.Is115() {
						continue
					}
					if r.ExtractionCode == "" {
						r.ExtractionCode = r.AccessCode
					}
					if r.Description == "" {
						r.Description = r.ResourceDesc
					}
					if r.ShareLink == "" {
						// The website list API hides real links; exchange the
						// access_ticket for the link (a few at a time to avoid
						// tripping its access rate limit).
						if r.AccessTicket == "" || resolved >= 8 {
							continue
						}
						actx, acancel := context.WithTimeout(ctx, 10*time.Second)
						link, aerr := c.Access(actx, r.ID, r.AccessTicket)
						acancel()
						if aerr != nil {
							continue
						}
						resolved++
						r.ShareLink = link
					}
					cand.Resources = append(cand.Resources, r)
				}
				cand.Total115 = len(cand.Resources)
				res.Candidates = append(res.Candidates, cand)
			}
			if len(res.Candidates) >= 6 || !sr.HasMore || has115() {
				break
			}
		}
		if has115() {
			break
		}
	}
	// Candidates with 115 resources first, then by score.
	sort.SliceStable(res.Candidates, func(i, j int) bool {
		a, b := res.Candidates[i], res.Candidates[j]
		if (a.Total115 > 0) != (b.Total115 > 0) {
			return a.Total115 > 0
		}
		return a.Score > b.Score
	})
	for _, cd := range res.Candidates {
		if len(cd.Resources) > 0 {
			res.First115 = cd.Resources[0].ID
			break
		}
	}
	return res, nil
}
