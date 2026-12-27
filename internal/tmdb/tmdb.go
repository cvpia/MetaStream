package tmdb

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

// Client is a TMDB v3 client whose traffic can be routed through a proxy.
type Client struct {
	apiBase     string
	imageBase   string
	apiKey      string
	accessToken string
	language    string
	proxy       string
	hc          *http.Client
}

// New builds a client. proxy may be an http:// or https:// proxy URL.
func New(apiBase, imageBase, apiKey, accessToken, language, proxy string) (*Client, error) {
	apiBase = strings.TrimRight(strings.TrimSpace(apiBase), "/")
	if apiBase == "" {
		apiBase = "https://api.themoviedb.org/3"
	}
	imageBase = strings.TrimRight(strings.TrimSpace(imageBase), "/")
	if imageBase == "" {
		imageBase = "https://image.tmdb.org/t/p"
	}
	if language == "" {
		language = "zh-CN"
	}
	transport := &http.Transport{
		MaxIdleConns:        50,
		IdleConnTimeout:     60 * time.Second,
		TLSHandshakeTimeout: 12 * time.Second,
		Proxy:               http.ProxyFromEnvironment,
	}
	proxy = strings.TrimSpace(proxy)
	if proxy != "" {
		pu, err := url.Parse(proxy)
		if err != nil || pu.Host == "" {
			return nil, fmt.Errorf("代理地址格式错误: %s（示例 http://127.0.0.1:7890）", proxy)
		}
		transport.Proxy = http.ProxyURL(pu)
	}
	return &Client{
		apiBase:     apiBase,
		imageBase:   imageBase,
		apiKey:      strings.TrimSpace(apiKey),
		accessToken: strings.TrimSpace(accessToken),
		language:    language,
		proxy:       proxy,
		hc:          &http.Client{Timeout: 20 * time.Second, Transport: transport},
	}, nil
}

// ImageURL builds a full remote image URL.
func (c *Client) ImageURL(size, path string) string {
	if path == "" {
		return ""
	}
	if strings.HasPrefix(path, "http") {
		return path
	}
	return c.imageBase + "/" + size + "/" + strings.TrimLeft(path, "/")
}

func (c *Client) get(ctx context.Context, path string, q url.Values, out any) error {
	if c.apiKey == "" && c.accessToken == "" {
		return errors.New("尚未配置 TMDB API Key 或访问令牌")
	}
	if q == nil {
		q = url.Values{}
	}
	if c.language != "" {
		q.Set("language", c.language)
	}
	if c.accessToken == "" {
		q.Set("api_key", c.apiKey)
	}
	u := c.apiBase + path + "?" + q.Encode()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return err
	}
	req.Header.Set("Accept", "application/json")
	if c.accessToken != "" {
		req.Header.Set("Authorization", "Bearer "+c.accessToken)
	}
	resp, err := c.hc.Do(req)
	if err != nil {
		if c.proxy != "" {
			return fmt.Errorf("连接 TMDB 失败（代理 %s）: %v", c.proxy, err)
		}
		return fmt.Errorf("连接 TMDB 失败: %v（国内网络需在设置中配置代理）", err)
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 8<<20))
	if err != nil {
		return err
	}
	if resp.StatusCode != 200 {
		var e struct {
			StatusMessage string `json:"status_message"`
		}
		_ = json.Unmarshal(body, &e)
		msg := e.StatusMessage
		if msg == "" {
			msg = fmt.Sprintf("HTTP %d", resp.StatusCode)
		}
		if resp.StatusCode == 401 {
			msg = "TMDB 认证失败：API Key 或访问令牌无效"
		}
		return fmt.Errorf("TMDB: %s", msg)
	}
	if out != nil {
		if err := json.Unmarshal(body, out); err != nil {
			return fmt.Errorf("TMDB 响应解析失败: %w", err)
		}
	}
	return nil
}

// Ping checks connectivity + credentials via /configuration.
func (c *Client) Ping(ctx context.Context) (time.Duration, error) {
	start := time.Now()
	var cfg struct {
		Images struct {
			SecureBaseURL string `json:"secure_base_url"`
		} `json:"images"`
	}
	if err := c.get(ctx, "/configuration", nil, &cfg); err != nil {
		return time.Since(start), err
	}
	return time.Since(start), nil
}

// Item is a unified discover / search result.
type Item struct {
	ID          int     `json:"id"`
	MediaType   string  `json:"mediaType"`
	Title       string  `json:"title"`
	Original    string  `json:"originalTitle,omitempty"`
	Overview    string  `json:"overview"`
	Poster      string  `json:"poster,omitempty"`
	Backdrop    string  `json:"backdrop,omitempty"`
	Date        string  `json:"date,omitempty"`
	Year        string  `json:"year,omitempty"`
	Vote        float64 `json:"vote"`
	VoteCount   int     `json:"voteCount,omitempty"`
	Popularity  float64 `json:"popularity,omitempty"`
	GenreIDs    []int   `json:"genreIds,omitempty"`
	Source      string  `json:"source"`
	OriginalLan string  `json:"originalLanguage,omitempty"`
}

// Page is a paginated list result.
type Page struct {
	Page       int    `json:"page"`
	TotalPages int    `json:"totalPages"`
	Total      int    `json:"total"`
	Items      []Item `json:"items"`
}

type rawItem struct {
	ID           int     `json:"id"`
	MediaType    string  `json:"media_type"`
	Title        string  `json:"title"`
	Name         string  `json:"name"`
	OriginalT    string  `json:"original_title"`
	OriginalN    string  `json:"original_name"`
	Overview     string  `json:"overview"`
	PosterPath   string  `json:"poster_path"`
	BackdropPath string  `json:"backdrop_path"`
	ReleaseDate  string  `json:"release_date"`
	FirstAirDate string  `json:"first_air_date"`
	VoteAverage  float64 `json:"vote_average"`
	VoteCount    int     `json:"vote_count"`
	Popularity   float64 `json:"popularity"`
	GenreIDs     []int   `json:"genre_ids"`
	OriginalLang string  `json:"original_language"`
}

func (c *Client) toItem(r rawItem, fallbackType string) Item {
	mt := r.MediaType
	if mt == "" || mt == "all" && fallbackType != "" {
		mt = fallbackType
	}
	if mt == "" {
		mt = fallbackType
	}
	title := r.Title
	if title == "" {
		title = r.Name
	}
	orig := r.OriginalT
	if orig == "" {
		orig = r.OriginalN
	}
	date := r.ReleaseDate
	if date == "" {
		date = r.FirstAirDate
	}
	year := ""
	if len(date) >= 4 {
		year = date[:4]
	}
	it := Item{
		ID:          r.ID,
		MediaType:   mt,
		Title:       title,
		Original:    orig,
		Overview:    r.Overview,
		Date:        date,
		Year:        year,
		Vote:        r.VoteAverage,
		VoteCount:   r.VoteCount,
		Popularity:  r.Popularity,
		GenreIDs:    r.GenreIDs,
		Source:      "tmdb",
		OriginalLan: r.OriginalLang,
	}
	if r.PosterPath != "" {
		it.Poster = c.ImageURL("w500", r.PosterPath)
	}
	if r.BackdropPath != "" {
		it.Backdrop = c.ImageURL("w1280", r.BackdropPath)
	}
	return it
}

func (c *Client) list(ctx context.Context, path string, q url.Values, fallbackType string) (*Page, error) {
	var raw struct {
		Page         int       `json:"page"`
		TotalPages   int       `json:"total_pages"`
		TotalResults int       `json:"total_results"`
		Results      []rawItem `json:"results"`
	}
	if err := c.get(ctx, path, q, &raw); err != nil {
		return nil, err
	}
	out := &Page{Page: raw.Page, TotalPages: raw.TotalPages, Total: raw.TotalResults, Items: make([]Item, 0, len(raw.Results))}
	for _, r := range raw.Results {
		out.Items = append(out.Items, c.toItem(r, fallbackType))
	}
	return out, nil
}

// Discover runs /discover/{movie|tv} or a trending list when path is given directly.
func (c *Client) Discover(ctx context.Context, mediaType, category string, q url.Values) (*Page, error) {
	params := url.Values{}
	for k, vs := range q {
		for _, v := range vs {
			if v != "" && k != "page" && k != "source" && k != "type" && k != "category" {
				params.Set(k, v)
			}
		}
	}
	page := 1
	if p, err := strconv.Atoi(q.Get("page")); err == nil && p > 0 {
		page = p
	}
	params.Set("page", strconv.Itoa(page))
	params.Set("include_adult", "false")

	switch category {
	case "trending":
		return c.list(ctx, "/trending/"+mediaType+"/week", url.Values{"page": {strconv.Itoa(page)}}, mediaType)
	case "popular":
		return c.list(ctx, "/"+mediaType+"/popular", params, mediaType)
	case "top_rated":
		return c.list(ctx, "/"+mediaType+"/top_rated", params, mediaType)
	case "now_playing":
		if mediaType == "movie" {
			return c.list(ctx, "/movie/now_playing", params, mediaType)
		}
		return c.list(ctx, "/tv/on_the_air", params, mediaType)
	}
	return c.list(ctx, "/discover/"+mediaType, params, mediaType)
}

// Search searches movies or tv shows.
func (c *Client) Search(ctx context.Context, mediaType, query string, page int) (*Page, error) {
	if page <= 0 {
		page = 1
	}
	q := url.Values{"query": {query}, "page": {strconv.Itoa(page)}, "include_adult": {"false"}}
	if mediaType != "movie" && mediaType != "tv" {
		// multi search
		p, err := c.list(ctx, "/search/multi", q, "")
		if err != nil {
			return nil, err
		}
		filtered := p.Items[:0]
		for _, it := range p.Items {
			if it.MediaType == "movie" || it.MediaType == "tv" {
				filtered = append(filtered, it)
			}
		}
		p.Items = filtered
		return p, nil
	}
	return c.list(ctx, "/search/"+mediaType, q, mediaType)
}

// Name is an id/name pair.
type Name struct {
	ID   int    `json:"id,omitempty"`
	Name string `json:"name"`
}

// Cast is a credited person.
type Cast struct {
	ID        int    `json:"id"`
	Name      string `json:"name"`
	Character string `json:"character"`
	Profile   string `json:"profile,omitempty"`
}

// Season describes a TV season.
type Season struct {
	Number   int    `json:"number"`
	Name     string `json:"name"`
	Episodes int    `json:"episodes"`
	AirDate  string `json:"airDate,omitempty"`
	Poster   string `json:"poster,omitempty"`
	Overview string `json:"overview,omitempty"`
}

// Detail is the full detail payload.
type Detail struct {
	Item
	Backdrop     string   `json:"backdrop,omitempty"`
	Tagline      string   `json:"tagline,omitempty"`
	Runtime      int      `json:"runtime,omitempty"`
	Status       string   `json:"status,omitempty"`
	Genres       []Name   `json:"genres,omitempty"`
	Countries    []Name   `json:"countries,omitempty"`
	Cast         []Cast   `json:"cast,omitempty"`
	Directors    []string `json:"directors,omitempty"`
	Seasons      []Season `json:"seasons,omitempty"`
	Episodes     int      `json:"episodes,omitempty"`
	IMDBID       string   `json:"imdbId,omitempty"`
	Similar      []Item   `json:"similar,omitempty"`
	GenreIDs     []int    `json:"genreIds,omitempty"`
	OriginCodes  []string `json:"originCodes,omitempty"`  // TMDB origin_country ISO codes
	CountryCodes []string `json:"countryCodes,omitempty"` // production_countries ISO codes
}

// Detail fetches a movie or tv detail together with credits and similar titles.
func (c *Client) Detail(ctx context.Context, mediaType string, id int) (*Detail, error) {
	if mediaType != "movie" && mediaType != "tv" {
		return nil, errors.New("mediaType 必须为 movie 或 tv")
	}
	q := url.Values{"append_to_response": {"credits,external_ids,similar"}}
	var raw struct {
		rawItem
		Tagline             string `json:"tagline"`
		Runtime             int    `json:"runtime"`
		EpisodeRunTime      []int  `json:"episode_run_time"`
		NumberOfEpisodes    int    `json:"number_of_episodes"`
		Status              string `json:"status"`
		Genres              []Name `json:"genres"`
		ProductionCountries []struct {
			Name      string `json:"name"`
			ISO3166_1 string `json:"iso_3166_1"`
		} `json:"production_countries"`
		OriginCountry []string `json:"origin_country"`
		Credits       struct {
			Cast []struct {
				ID          int    `json:"id"`
				Name        string `json:"name"`
				Character   string `json:"character"`
				ProfilePath string `json:"profile_path"`
			} `json:"cast"`
			Crew []struct {
				Name string `json:"name"`
				Job  string `json:"job"`
			} `json:"crew"`
		} `json:"credits"`
		ExternalIDs struct {
			IMDBID string `json:"imdb_id"`
		} `json:"external_ids"`
		Seasons []struct {
			SeasonNumber int    `json:"season_number"`
			Name         string `json:"name"`
			EpisodeCount int    `json:"episode_count"`
			AirDate      string `json:"air_date"`
			PosterPath   string `json:"poster_path"`
			Overview     string `json:"overview"`
		} `json:"seasons"`
		Similar struct {
			Results []rawItem `json:"results"`
		} `json:"similar"`
	}
	if err := c.get(ctx, "/"+mediaType+"/"+strconv.Itoa(id), q, &raw); err != nil {
		return nil, err
	}
	if raw.MediaType == "" {
		raw.MediaType = mediaType
	}
	it := c.toItem(raw.rawItem, mediaType)
	d := &Detail{Item: it, Backdrop: it.Backdrop, Tagline: raw.Tagline, Status: raw.Status, Episodes: raw.NumberOfEpisodes}
	d.Runtime = raw.Runtime
	if d.Runtime == 0 && len(raw.EpisodeRunTime) > 0 {
		d.Runtime = raw.EpisodeRunTime[0]
	}
	d.Genres = raw.Genres
	for _, g := range raw.Genres {
		d.GenreIDs = append(d.GenreIDs, g.ID)
	}
	for _, pc := range raw.ProductionCountries {
		d.Countries = append(d.Countries, Name{Name: pc.Name})
		if pc.ISO3166_1 != "" {
			d.CountryCodes = append(d.CountryCodes, pc.ISO3166_1)
		}
	}
	d.OriginCodes = append(d.OriginCodes, raw.OriginCountry...)
	for _, oc := range raw.OriginCountry {
		d.Countries = append(d.Countries, Name{Name: oc})
	}
	for i, cs := range raw.Credits.Cast {
		if i >= 16 {
			break
		}
		cd := Cast{ID: cs.ID, Name: cs.Name, Character: cs.Character}
		if cs.ProfilePath != "" {
			cd.Profile = c.ImageURL("w185", cs.ProfilePath)
		}
		d.Cast = append(d.Cast, cd)
	}
	seenDir := map[string]bool{}
	for _, cr := range raw.Credits.Crew {
		if cr.Job == "Director" && !seenDir[cr.Name] {
			seenDir[cr.Name] = true
			d.Directors = append(d.Directors, cr.Name)
		}
	}
	for _, s := range raw.Seasons {
		sea := Season{Number: s.SeasonNumber, Name: s.Name, Episodes: s.EpisodeCount, AirDate: s.AirDate, Overview: s.Overview}
		if s.PosterPath != "" {
			sea.Poster = c.ImageURL("w342", s.PosterPath)
		}
		d.Seasons = append(d.Seasons, sea)
	}
	d.IMDBID = raw.ExternalIDs.IMDBID
	for _, r := range raw.Similar.Results {
		if len(d.Similar) >= 12 {
			break
		}
		d.Similar = append(d.Similar, c.toItem(r, mediaType))
	}
	return d, nil
}

// ImageBase returns the configured base for raw image downloads.
func (c *Client) ImageBase() string { return c.imageBase }

// ClientForImage returns a client capable of fetching remote images through the
// configured proxy (used by the image proxy endpoint).
func (c *Client) HTTPClient() *http.Client { return c.hc }
