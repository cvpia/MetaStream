package server

import (
	"context"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"meta/internal/douban"
	"meta/internal/tmdb"
)

type option struct {
	Key   string `json:"key"`
	Label string `json:"label"`
}

type tmdbCategory struct {
	Key   string `json:"key"`
	Label string `json:"label"`
}

type doubanCategory struct {
	Key   string `json:"key"`
	Label string `json:"label"`
	Tag   string `json:"tag"`
	Sort  string `json:"sort"`
}

type metaResp struct {
	TMDB    map[string][]tmdbCategory   `json:"tmdb"`
	Douban  map[string][]doubanCategory `json:"douban"`
	Genres  map[string][]option         `json:"genres"`
	Years   []option                    `json:"years"`
	Sorts   map[string][]option         `json:"sorts"`
	Ratings []option                    `json:"ratings"`
	Regions []option                    `json:"regions"`
}

var tmdbCategories = map[string][]tmdbCategory{
	"movie": {
		{"all", "全部"},
		{"trending", "热门"},
		{"top_rated", "高分"},
		{"now_playing", "正在热映"},
		{"chinese", "华语"},
		{"western", "欧美"},
		{"jpkr", "日韩"},
		{"animation", "动画"},
		{"documentary", "纪录"},
	},
	"tv": {
		{"all", "全部"},
		{"trending", "热门"},
		{"top_rated", "高分"},
		{"on_the_air", "正在播出"},
		{"cn", "国产剧"},
		{"hktw", "港台剧"},
		{"jpkr", "日韩剧"},
		{"western", "欧美剧"},
		{"anime", "动画剧集"},
		{"variety", "综艺"},
		{"documentary", "纪录片"},
	},
}

var doubanCategories = map[string][]doubanCategory{
	"movie": {
		{"hot", "热门", "热门", "recommend"},
		{"new", "最新", "最新", "time"},
		{"high", "豆瓣高分", "豆瓣高分", "rank"},
		{"under", "冷门佳片", "冷门佳片", "rank"},
		{"chinese", "华语", "华语", "recommend"},
		{"western", "欧美", "欧美", "recommend"},
		{"korean", "韩国", "韩国", "recommend"},
		{"japanese", "日本", "日本", "recommend"},
		{"animation", "动画", "动画", "recommend"},
		{"comedy", "喜剧", "喜剧", "recommend"},
		{"action", "动作", "动作", "recommend"},
		{"romance", "爱情", "爱情", "recommend"},
		{"scifi", "科幻", "科幻", "recommend"},
		{"suspense", "悬疑", "悬疑", "recommend"},
		{"crime", "犯罪", "犯罪", "recommend"},
		{"horror", "恐怖", "恐怖", "recommend"},
		{"drama", "剧情", "剧情", "recommend"},
		{"documentary", "纪录片", "纪录片", "recommend"},
		{"short", "短片", "短片", "recommend"},
	},
	"tv": {
		{"hot", "热门", "热门", "recommend"},
		{"new", "最新", "最新", "time"},
		{"high", "豆瓣高分", "豆瓣高分", "rank"},
		{"cn", "国产剧", "国产剧", "recommend"},
		{"hktw", "港剧", "港剧", "recommend"},
		{"us", "美剧", "美剧", "recommend"},
		{"uk", "英剧", "英剧", "recommend"},
		{"kr", "韩剧", "韩剧", "recommend"},
		{"jp", "日剧", "日剧", "recommend"},
		{"anime", "日本动画", "日本动画", "recommend"},
		{"variety", "综艺", "综艺", "recommend"},
		{"documentary", "纪录片", "纪录片", "recommend"},
	},
}

var tmdbGenres = map[string][]option{
	"movie": {
		{"28", "动作"}, {"12", "冒险"}, {"16", "动画"}, {"35", "喜剧"}, {"80", "犯罪"}, {"99", "纪录"},
		{"18", "剧情"}, {"10751", "家庭"}, {"14", "奇幻"}, {"36", "历史"}, {"27", "恐怖"}, {"10402", "音乐"},
		{"9648", "悬疑"}, {"10749", "爱情"}, {"878", "科幻"}, {"53", "惊悚"}, {"10752", "战争"}, {"37", "西部"},
	},
	"tv": {
		{"10759", "动作冒险"}, {"16", "动画"}, {"35", "喜剧"}, {"80", "犯罪"}, {"99", "纪录"}, {"18", "剧情"},
		{"10751", "家庭"}, {"10762", "儿童"}, {"9648", "悬疑"}, {"10763", "新闻"}, {"10764", "真人秀"},
		{"10765", "科幻奇幻"}, {"10766", "肥皂剧"}, {"10767", "脱口秀"}, {"10768", "战争政治"}, {"37", "西部"},
	},
}

func (s *Server) handleMeta(w http.ResponseWriter, r *http.Request) {
	years := []option{{"", "全部年度"}}
	cur := time.Now().Year()
	for y := cur; y >= cur-10; y-- {
		ys := strconv.Itoa(y)
		years = append(years, option{ys, ys + " 年"})
	}
	years = append(years, option{"older", fmt.Sprintf("%d 年以前", cur-11)})
	writeJSON(w, 200, metaResp{
		TMDB:   tmdbCategories,
		Douban: doubanCategories,
		Genres: tmdbGenres,
		Years:  years,
		Sorts: map[string][]option{
			"movie": {
				{"popularity.desc", "热度降序"},
				{"vote_average.desc", "评分降序"},
				{"primary_release_date.desc", "最新上映"},
				{"vote_count.desc", "评价人数"},
			},
			"tv": {
				{"popularity.desc", "热度降序"},
				{"vote_average.desc", "评分降序"},
				{"first_air_date.desc", "最新首播"},
				{"vote_count.desc", "评价人数"},
			},
		},
		Ratings: []option{{"", "不限评分"}, {"9", "9 分以上"}, {"8", "8 分以上"}, {"7", "7 分以上"}, {"6", "6 分以上"}},
		Regions: []option{
			{"", "全部地区"}, {"CN", "中国大陆"}, {"HK", "中国香港"}, {"TW", "中国台湾"}, {"US", "美国"},
			{"GB", "英国"}, {"JP", "日本"}, {"KR", "韩国"}, {"FR", "法国"}, {"DE", "德国"}, {"IN", "印度"},
			{"TH", "泰国"}, {"ES", "西班牙"}, {"IT", "意大利"}, {"CA", "加拿大"}, {"AU", "澳大利亚"},
		},
	})
}

type unifiedItem struct {
	ID        int     `json:"id"`
	Source    string  `json:"source"`
	MediaType string  `json:"mediaType"`
	Title     string  `json:"title"`
	Original  string  `json:"originalTitle,omitempty"`
	Overview  string  `json:"overview"`
	Poster    string  `json:"poster,omitempty"`
	Backdrop  string  `json:"backdrop,omitempty"`
	Date      string  `json:"date,omitempty"`
	Year      string  `json:"year,omitempty"`
	Vote      float64 `json:"vote"`
	VoteCount int     `json:"voteCount,omitempty"`
	Episodes  string  `json:"episodes,omitempty"`
	GenreIDs  []int   `json:"genreIds,omitempty"`
	InLibrary bool    `json:"inLibrary,omitempty"`
}

func (s *Server) proxyImg(u string) string {
	if u == "" {
		return ""
	}
	if strings.HasPrefix(u, "/") {
		return u
	}
	return "/api/img?u=" + url.QueryEscape(u)
}

func (s *Server) mapTMDBItems(items []tmdb.Item) []unifiedItem {
	out := make([]unifiedItem, 0, len(items))
	for _, it := range items {
		out = append(out, unifiedItem{
			ID: it.ID, Source: "tmdb", MediaType: it.MediaType, Title: it.Title, Original: it.Original,
			Overview: it.Overview, Poster: s.proxyImg(it.Poster), Backdrop: s.proxyImg(it.Backdrop),
			Date: it.Date, Year: it.Year, Vote: it.Vote, VoteCount: it.VoteCount, GenreIDs: it.GenreIDs,
		})
	}
	return out
}

func buildTMDBQuery(mediaType, category string, q url.Values) url.Values {
	p := url.Values{}
	// category presets
	switch mediaType {
	case "movie":
		switch category {
		case "chinese":
			p.Set("with_original_language", "zh")
			p.Set("with_origin_country", "CN|HK|TW")
		case "western":
			p.Set("with_original_language", "en")
			p.Set("with_origin_country", "US|GB|CA|AU|FR|DE|ES|IT")
		case "jpkr":
			p.Set("with_origin_country", "JP|KR")
		case "animation":
			p.Set("with_genres", "16")
		case "documentary":
			p.Set("with_genres", "99")
		}
	case "tv":
		switch category {
		case "cn":
			p.Set("with_origin_country", "CN")
			p.Set("with_original_language", "zh")
		case "hktw":
			p.Set("with_origin_country", "HK|TW")
		case "jpkr":
			p.Set("with_origin_country", "JP|KR")
		case "western":
			p.Set("with_origin_country", "US|GB|CA|AU|FR|DE|ES|IT")
		case "anime":
			p.Set("with_genres", "16")
			p.Set("with_origin_country", "JP")
		case "variety":
			p.Set("with_genres", "10764")
		case "documentary":
			p.Set("with_genres", "99")
		}
	}
	for _, k := range []string{"page", "source", "type", "category"} {
		if v := q.Get(k); v != "" {
			p.Set(k, v)
		}
	}
	sortBy := q.Get("sort")
	if sortBy == "" {
		sortBy = "popularity.desc"
	}
	p.Set("sort_by", sortBy)
	if y := q.Get("year"); y != "" {
		if y == "older" {
			cutoff := strconv.Itoa(time.Now().Year()-12) + "-12-31"
			if mediaType == "movie" {
				p.Set("primary_release_date.lte", cutoff)
			} else {
				p.Set("first_air_date.lte", cutoff)
			}
		} else if _, err := strconv.Atoi(y); err == nil {
			if mediaType == "movie" {
				p.Set("primary_release_year", y)
			} else {
				p.Set("first_air_date_year", y)
			}
		}
	}
	if g := q.Get("genre"); g != "" {
		if cur := p.Get("with_genres"); cur != "" {
			p.Set("with_genres", cur+","+g)
		} else {
			p.Set("with_genres", g)
		}
	}
	if reg := q.Get("region"); reg != "" {
		p.Set("with_origin_country", reg)
	}
	if rt := q.Get("rating"); rt != "" {
		p.Set("vote_average.gte", rt)
		if p.Get("vote_count.gte") == "" {
			p.Set("vote_count.gte", "80")
		}
	}
	if sortBy == "vote_average.desc" && p.Get("vote_count.gte") == "" {
		p.Set("vote_count.gte", "200")
	}
	if df := q.Get("dateFrom"); df != "" {
		if mediaType == "movie" {
			p.Set("primary_release_date.gte", df)
		} else {
			p.Set("first_air_date.gte", df)
		}
	}
	if dt := q.Get("dateTo"); dt != "" {
		if mediaType == "movie" {
			p.Set("primary_release_date.lte", dt)
		} else {
			p.Set("first_air_date.lte", dt)
		}
	}
	return p
}

// fetchDiscover returns one page of unified discover items for either source.
// Shared by /api/discover and the auto-plan scheduler.
func (s *Server) fetchDiscover(ctx context.Context, q url.Values) (items []unifiedItem, page, totalPages, total int, err error) {
	source := q.Get("source")
	if source == "" {
		source = "tmdb"
	}
	mediaType := q.Get("type")
	if mediaType != "tv" {
		mediaType = "movie"
	}
	page, _ = strconv.Atoi(q.Get("page"))
	if page <= 0 {
		page = 1
	}
	if source == "douban" {
		catKey := q.Get("category")
		if catKey == "" {
			catKey = "all"
		}
		plan := planDoubanDiscover(mediaType, catKey, q.Get("year"), q.Get("genre"), q.Get("region"), q.Get("rating"), q.Get("sort"))
		dc := douban.New()
		var pitems []douban.Item
		var totalPages, total int
		if plan.advanced {
			adv, aerr := dc.SearchAdvanced(ctx, douban.AdvancedQuery{
				MediaType: mediaType, Tags: plan.tags, Sort: plan.sortCode,
				MinRating: plan.minRating, Limit: 20,
			})
			if aerr == nil {
				pitems, totalPages, total = adv, 1, len(adv)
			} else if plan.legacyTag != "" && !strings.Contains(aerr.Error(), "限流") {
				// Advanced endpoint failed for a non rate-limit reason: fall back
				// to the legacy category list so the rule still returns data.
				lp, lerr := dc.List(ctx, mediaType, plan.legacyTag, plan.legacySrt, page, 20)
				if lerr != nil {
					return nil, 0, 0, 0, aerr
				}
				pitems, totalPages, total = lp.Items, lp.TotalPages, lp.Total
			} else {
				return nil, 0, 0, 0, aerr
			}
		} else {
			lp, lerr := dc.List(ctx, mediaType, plan.legacyTag, plan.legacySrt, page, 20)
			if lerr != nil {
				return nil, 0, 0, 0, lerr
			}
			pitems, totalPages, total = lp.Items, lp.TotalPages, lp.Total
		}
		items = make([]unifiedItem, 0, len(pitems))
		for _, it := range pitems {
			items = append(items, unifiedItem{
				ID: atoiSafe(it.ID), Source: "douban", MediaType: it.MediaType, Title: it.Title,
				Poster: s.proxyImg(it.Poster), Vote: it.Vote, Episodes: it.Episodes, Overview: it.Overview, Year: it.Year,
			})
		}
		items = filterUnifiedByRule(items, mediaType, map[string]string{
			"year": q.Get("year"), "genre": q.Get("genre"), "region": q.Get("region"),
			"rating": q.Get("rating"), "sort": q.Get("sort"),
		})
		s.fillMissingDoubanPosters(ctx, items)
		s.annotateUnifiedInLibrary(items)
		return items, page, totalPages, total, nil
	}
	c, err := s.tmdbClient()
	if err != nil {
		return nil, 0, 0, 0, err
	}
	category := q.Get("category")
	if category == "" {
		category = "all"
	}
	qmap := map[string]string{}
	for _, k := range []string{"year", "genre", "region", "rating", "sort"} {
		if v := q.Get(k); v != "" {
			qmap[k] = v
		}
	}
	effectiveCategory := category
	qUse := q
	if tmdbCategoryIsPreset(category) && tmdbQueryHasFilters(qmap) {
		// 热门 / 高分 / 正在热映 等专用端点会忽略筛选参数，改走 /discover 等价查询。
		effectiveCategory = "all"
		qUse = url.Values{}
		for k, vs := range q {
			qUse[k] = append([]string(nil), vs...)
		}
		merged := applyTMDBPresetFilters(mediaType, category, qmap)
		for k, v := range merged {
			if v != "" {
				qUse.Set(k, v)
			}
		}
	}
	params := buildTMDBQuery(mediaType, effectiveCategory, qUse)
	params.Set("page", strconv.Itoa(page))
	p, err := c.Discover(ctx, mediaType, effectiveCategory, params)
	if err != nil {
		return nil, 0, 0, 0, err
	}
	items = s.mapTMDBItems(p.Items)
	items = filterUnifiedByRule(items, mediaType, qmap)
	s.annotateUnifiedInLibrary(items)
	return items, p.Page, p.TotalPages, p.Total, nil
}

// filterUnifiedByRule applies year / rating / genre filters locally as a
// safety net, so a rule can never return titles outside the selected filters
// even if the upstream endpoint silently ignores a parameter.
func filterUnifiedByRule(items []unifiedItem, mediaType string, q map[string]string) []unifiedItem {
	if len(items) == 0 {
		return items
	}
	year := strings.TrimSpace(q["year"])
	rating := strings.TrimSpace(q["rating"])
	genre := strings.TrimSpace(q["genre"])
	minVote := 0.0
	if rating != "" {
		if f, err := strconv.ParseFloat(rating, 64); err == nil {
			minVote = f
		}
	}
	out := items[:0]
	for _, it := range items {
		if year != "" {
			if year == "older" {
				cutoff := strconv.Itoa(time.Now().Year() - 11)
				if it.Year != "" && it.Year >= cutoff {
					continue
				}
			} else if it.Year != "" && it.Year != year {
				continue
			}
		}
		if minVote > 0 && it.Source == "tmdb" && it.Vote < minVote {
			continue
		}
		if genre != "" && it.Source == "tmdb" && len(it.GenreIDs) > 0 {
			want, _ := strconv.Atoi(genre)
			ok := false
			for _, g := range it.GenreIDs {
				if g == want {
					ok = true
					break
				}
			}
			if !ok {
				continue
			}
		}
		out = append(out, it)
	}
	return out
}

func (s *Server) handleDiscover(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	source := q.Get("source")
	if source == "" {
		source = "tmdb"
	}
	mediaType := q.Get("type")
	if mediaType != "tv" {
		mediaType = "movie"
	}
	category := q.Get("category")
	if category == "" {
		category = "all"
	}
	ctx, cancel := context.WithTimeout(r.Context(), 25*time.Second)
	defer cancel()
	items, page, totalPages, total, err := s.fetchDiscover(ctx, q)
	if err != nil {
		status := 502
		if strings.Contains(err.Error(), "TMDB API Key") || strings.Contains(err.Error(), "访问令牌") {
			status = 400
		}
		writeErr(w, status, err.Error())
		return
	}
	if page < 1 {
		page = firstPositiveInt(q.Get("page"))
	}
	if totalPages < 1 {
		totalPages = 1
	}
	writeJSON(w, 200, map[string]any{
		"source": source, "type": mediaType, "category": category,
		"page": page, "totalPages": totalPages, "total": total, "items": items,
	})
}

func firstPositiveInt(s string) int {
	n, _ := strconv.Atoi(s)
	if n < 1 {
		return 1
	}
	return n
}

func atoiSafe(s string) int {
	n, _ := strconv.Atoi(s)
	return n
}

// lookupTMDBArtwork finds a poster / promotional backdrop by title as a fallback
// when a Douban subject has no usable cover.
func (s *Server) lookupTMDBArtwork(ctx context.Context, title, mediaType string) (poster, backdrop string) {
	if strings.TrimSpace(title) == "" {
		return "", ""
	}
	c, err := s.tmdbClient()
	if err != nil {
		return "", ""
	}
	p, err := c.Search(ctx, mediaType, title, 1)
	if err != nil {
		return "", ""
	}
	for _, it := range p.Items {
		if it.Poster == "" && it.Backdrop == "" {
			continue
		}
		return s.proxyImg(it.Poster), s.proxyImg(it.Backdrop)
	}
	return "", ""
}

func (s *Server) fillDoubanDetailArtwork(ctx context.Context, out *detailResp) {
	if out.Poster != "" && out.Backdrop != "" {
		return
	}
	dc := douban.New()
	if out.Poster == "" {
		if matches, err := dc.Search(ctx, out.Title); err == nil {
			for _, it := range matches {
				if it.ID == out.ID && it.Poster != "" {
					out.Poster = s.proxyImg(it.Poster)
					break
				}
			}
			if out.Poster == "" && len(matches) > 0 && matches[0].Poster != "" {
				out.Poster = s.proxyImg(matches[0].Poster)
			}
		}
	}
	poster, backdrop := s.lookupTMDBArtwork(ctx, out.Title, out.MediaType)
	if out.Poster == "" {
		out.Poster = poster
	}
	if out.Backdrop == "" {
		out.Backdrop = backdrop
	}
}

func (s *Server) fillMissingDoubanPosters(ctx context.Context, items []unifiedItem) {
	sem := make(chan struct{}, 4)
	var wg sync.WaitGroup
	for i := range items {
		if items[i].Poster != "" {
			continue
		}
		wg.Add(1)
		sem <- struct{}{}
		go func(idx int) {
			defer wg.Done()
			defer func() { <-sem }()
			poster, backdrop := s.lookupTMDBArtwork(ctx, items[idx].Title, items[idx].MediaType)
			items[idx].Poster = poster
			if items[idx].Backdrop == "" {
				items[idx].Backdrop = backdrop
			}
		}(i)
	}
	wg.Wait()
}

type detailResp struct {
	ID               string        `json:"id"`
	Source           string        `json:"source"`
	MediaType        string        `json:"mediaType"`
	Title            string        `json:"title"`
	Original         string        `json:"originalTitle,omitempty"`
	Overview         string        `json:"overview"`
	Poster           string        `json:"poster,omitempty"`
	Backdrop         string        `json:"backdrop,omitempty"`
	Date             string        `json:"date,omitempty"`
	Year             string        `json:"year,omitempty"`
	Vote             float64       `json:"vote"`
	VoteCount        int           `json:"voteCount,omitempty"`
	Popularity       float64       `json:"popularity,omitempty"`
	Tagline          string        `json:"tagline,omitempty"`
	Runtime          int           `json:"runtime,omitempty"`
	Status           string        `json:"status,omitempty"`
	Genres           []string      `json:"genres,omitempty"`
	Countries        []string      `json:"countries,omitempty"`
	GenreIDs         []int         `json:"genreIds,omitempty"`
	OriginalLanguage string        `json:"originalLanguage,omitempty"`
	OriginCountry    []string      `json:"originCountry,omitempty"`
	Directors        []string      `json:"directors,omitempty"`
	Cast             []tmdb.Cast   `json:"cast,omitempty"`
	Seasons          []tmdb.Season `json:"seasons,omitempty"`
	Episodes         int           `json:"episodes,omitempty"`
	IMDBID           string        `json:"imdbId,omitempty"`
	Similar          []unifiedItem `json:"similar,omitempty"`
}

func (s *Server) handleDetail(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	source := q.Get("source")
	if source == "" {
		source = "tmdb"
	}
	mediaType := q.Get("type")
	if mediaType != "tv" {
		mediaType = "movie"
	}
	id := q.Get("id")
	if id == "" {
		writeErr(w, 400, "缺少 id")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 25*time.Second)
	defer cancel()
	out := detailResp{ID: id, Source: source, MediaType: mediaType}
	if source == "douban" {
		d, err := douban.New().Detail(ctx, mediaType, id)
		if err != nil {
			writeErr(w, 502, err.Error())
			return
		}
		out.Title = d.Title
		out.Overview = d.Overview
		out.Poster = s.proxyImg(d.Poster)
		out.Backdrop = s.proxyImg(d.Backdrop)
		out.Date = d.Date
		out.Year = d.Year
		out.Vote = d.Vote
		out.Genres = d.Genres
		out.Countries = d.Countries
		if d.Runtime != "" {
			out.Runtime = atoiSafe(regexp.MustCompile(`\d+`).FindString(d.Runtime))
		}
		if d.Episodes != "" {
			out.Episodes = atoiSafe(regexp.MustCompile(`\d+`).FindString(d.Episodes))
		}
		out.Episodes = 0
		s.fillDoubanDetailArtwork(ctx, &out)
		writeJSON(w, 200, out)
		return
	}
	c, err := s.tmdbClient()
	if err != nil {
		writeErr(w, 400, err.Error())
		return
	}
	d, err := c.Detail(ctx, mediaType, atoiSafe(id))
	if err != nil {
		writeErr(w, 502, err.Error())
		return
	}
	out.Title = d.Title
	out.Original = d.Original
	out.Overview = d.Overview
	out.GenreIDs = d.GenreIDs
	out.OriginalLanguage = d.OriginalLan
	out.OriginCountry = append([]string{}, d.OriginCodes...)
	if len(out.OriginCountry) == 0 {
		out.OriginCountry = append([]string{}, d.CountryCodes...)
	}
	out.Poster = s.proxyImg(d.Poster)
	out.Backdrop = s.proxyImg(d.Backdrop)
	out.Date = d.Date
	out.Year = d.Year
	out.Vote = d.Vote
	out.VoteCount = d.VoteCount
	out.Popularity = d.Popularity
	out.Tagline = d.Tagline
	out.Runtime = d.Runtime
	out.Status = d.Status
	out.Directors = d.Directors
	out.Episodes = d.Episodes
	out.IMDBID = d.IMDBID
	for _, g := range d.Genres {
		out.Genres = append(out.Genres, g.Name)
	}
	for _, cn := range d.Countries {
		out.Countries = append(out.Countries, cn.Name)
	}
	for _, cs := range d.Cast {
		cs.Profile = s.proxyImg(cs.Profile)
		out.Cast = append(out.Cast, cs)
	}
	for _, sea := range d.Seasons {
		if sea.Number == 0 {
			continue
		}
		sea.Poster = s.proxyImg(sea.Poster)
		out.Seasons = append(out.Seasons, sea)
	}
	out.Similar = s.mapTMDBItems(d.Similar)
	writeJSON(w, 200, out)
}

func (s *Server) handleSearch(w http.ResponseWriter, r *http.Request) {
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if q == "" {
		writeJSON(w, 200, map[string]any{"tmdb": map[string]any{"items": []any{}}, "douban": map[string]any{"items": []any{}}})
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 25*time.Second)
	defer cancel()
	var (
		wg      sync.WaitGroup
		tmdbRes struct {
			Items []unifiedItem `json:"items"`
			Total int           `json:"total,omitempty"`
			Error string        `json:"error,omitempty"`
		}
		dbRes struct {
			Items []unifiedItem `json:"items"`
			Error string        `json:"error,omitempty"`
		}
	)
	wg.Add(2)
	go func() {
		defer wg.Done()
		c, err := s.tmdbClient()
		if err != nil {
			tmdbRes.Error = err.Error()
			tmdbRes.Items = []unifiedItem{}
			return
		}
		p, err := c.Search(ctx, "multi", q, 1)
		if err != nil {
			tmdbRes.Error = err.Error()
			tmdbRes.Items = []unifiedItem{}
			return
		}
		tmdbRes.Items = s.mapTMDBItems(p.Items)
		tmdbRes.Total = p.Total
	}()
	go func() {
		defer wg.Done()
		items, err := douban.New().Search(ctx, q)
		if err != nil {
			dbRes.Error = err.Error()
			dbRes.Items = []unifiedItem{}
			return
		}
		dbRes.Items = []unifiedItem{}
		for _, it := range items {
			dbRes.Items = append(dbRes.Items, unifiedItem{
				ID: atoiSafe(it.ID), Source: "douban", MediaType: it.MediaType, Title: it.Title,
				Poster: s.proxyImg(it.Poster), Year: it.Year, Overview: it.Overview, Episodes: it.Episodes,
			})
		}
		s.fillMissingDoubanPosters(ctx, dbRes.Items)
	}()
	wg.Wait()
	s.annotateUnifiedInLibrary(tmdbRes.Items)
	s.annotateUnifiedInLibrary(dbRes.Items)
	writeJSON(w, 200, map[string]any{"q": q, "tmdb": tmdbRes, "douban": dbRes})
}

func hostAllowed(host string, extraBases ...string) bool {
	host = strings.ToLower(host)
	// strip port
	if i := strings.LastIndex(host, ":"); i > 0 && !strings.Contains(host, "]") {
		host = host[:i]
	}
	allowed := []string{"tmdb.org", "doubanio.com", "nyork.cn", "mukicheung.com", "115.com", "115cdn.com", "douban.com", "doubancdn.com"}
	for _, base := range extraBases {
		if base != "" {
			if u, err := url.Parse(base); err == nil && u.Hostname() != "" {
				bh := strings.ToLower(u.Hostname())
				if host == bh || strings.HasSuffix(host, "."+bh) {
					return true
				}
			}
		}
	}
	for _, a := range allowed {
		if host == a || strings.HasSuffix(host, "."+a) {
			return true
		}
	}
	return false
}

var (
	imgCacheMu sync.Mutex
	imgCache   = map[string]struct {
		ct   string
		body []byte
	}{}
)

func doubanImageCandidates(raw string) []string {
	out := []string{}
	u, err := url.Parse(raw)
	if err != nil {
		return []string{raw}
	}
	host := strings.ToLower(u.Hostname())
	if strings.Contains(host, "doubanio.com") {
		// Prefer large Douban renditions so posters/backdrops are not blurry
		// when used on the player background wall.
		big := *u
		bp := strings.Replace(u.Path, "/s_ratio_poster/", "/l_ratio_poster/", 1)
		bp = strings.Replace(bp, "/m_ratio_poster/", "/l_ratio_poster/", 1)
		bp = strings.Replace(bp, "/view/photo/s/public/", "/view/photo/l/public/", 1)
		bp = strings.Replace(bp, "/view/photo/m/public/", "/view/photo/l/public/", 1)
		if bp != u.Path {
			big.Path = bp
			out = append(out, big.String())
		}
		// Expired or hotlink-blocked signed mobile URLs can be replaced by the
		// canonical public poster URL derived from the photo id.
		if m := regexp.MustCompile(`/public/(p\d+)\.(?:jpg|jpeg|png|webp)`).FindStringSubmatch(u.Path); len(m) > 1 {
			for _, h := range []string{"img3", "img9", "img2"} {
				cand := "https://" + h + ".doubanio.com/view/photo/l_ratio_poster/public/" + m[1] + ".jpg"
				if cand != raw {
					out = append(out, cand)
				}
			}
		}
		// Rotate CDN shard hosts on 403/418 rate limiting.
		if mm := regexp.MustCompile(`^img(\d)\.doubanio\.com$`).FindStringSubmatch(host); len(mm) > 1 {
			for _, h := range []string{"img2", "img3", "img9"} {
				if h+".doubanio.com" == host {
					continue
				}
				cu := *u
				cu.Host = h + ".doubanio.com"
				out = append(out, cu.String())
			}
		}
	}
	out = append(out, raw)
	return out
}

var (
	imageDirectOnce sync.Once
	imageDirectHC   *http.Client
)

// imageDirectClient reuses one direct proxy-free transport for image fetches.
func imageDirectClient() *http.Client {
	imageDirectOnce.Do(func() {
		imageDirectHC = &http.Client{
			Timeout: 15 * time.Second,
			Transport: &http.Transport{
				Proxy:                 nil,
				TLSHandshakeTimeout:   10 * time.Second,
				ResponseHeaderTimeout: 12 * time.Second,
			},
		}
	})
	return imageDirectHC
}

func (s *Server) handleImage(w http.ResponseWriter, r *http.Request) {
	raw := r.URL.Query().Get("u")
	if raw == "" {
		http.Error(w, "missing url", 400)
		return
	}
	u, err := url.Parse(raw)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" {
		http.Error(w, "bad url", 400)
		return
	}
	cfg := s.cfg()
	if !hostAllowed(u.Hostname(), cfg.TMDB.ImageBase, cfg.TMDB.APIBase, cfg.Cue.BaseURL) {
		http.Error(w, "host not allowed", 403)
		return
	}
	imgCacheMu.Lock()
	cached, hit := imgCache[raw]
	imgCacheMu.Unlock()
	if hit {
		w.Header().Set("Content-Type", cached.ct)
		w.Header().Set("Cache-Control", "public, max-age=86400")
		_, _ = w.Write(cached.body)
		return
	}

	var clients []*http.Client
	var candidates []string
	host := strings.ToLower(u.Hostname())
	uaDesktop := "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
	uaMobile := "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"
	if strings.Contains(host, "douban") {
		candidates = doubanImageCandidates(raw)
		clients = []*http.Client{{Timeout: 12 * time.Second}}
	} else {
		candidates = []string{u.String()}
		if strings.Contains(host, "tmdb.org") {
			// Prefer the configured proxy, but image CDNs are often reachable
			// directly: when the proxy is down, fall back instead of showing
			// blank posters everywhere.
			if strings.TrimSpace(cfg.TMDB.Proxy) != "" {
				if c, err := tmdb.New(cfg.TMDB.APIBase, cfg.TMDB.ImageBase, cfg.TMDB.APIKey, cfg.TMDB.AccessToken, cfg.TMDB.Language, cfg.TMDB.Proxy); err == nil {
					pc := *c.HTTPClient()
					pc.Timeout = 8 * time.Second
					clients = append(clients, &pc)
				}
			}
		}
		clients = append(clients, imageDirectClient())
	}

	var lastStatus int
	for _, hc := range clients {
		for i, cand := range candidates {
			req, err := http.NewRequestWithContext(r.Context(), http.MethodGet, cand, nil)
			if err != nil {
				continue
			}
			req.Header.Set("User-Agent", uaDesktop)
			if strings.Contains(host, "douban") {
				ref := "https://movie.douban.com/"
				if i >= len(candidates)-1 || strings.Contains(cand, "-sign.doubanio.com") {
					ref = "https://m.douban.com/"
					req.Header.Set("User-Agent", uaMobile)
				}
				req.Header.Set("Referer", ref)
			}
			resp, err := hc.Do(req)
			if err != nil {
				continue
			}
			body, readErr := io.ReadAll(io.LimitReader(resp.Body, 20<<20))
			resp.Body.Close()
			lastStatus = resp.StatusCode
			ct := resp.Header.Get("Content-Type")
			if resp.StatusCode == 200 && readErr == nil && len(body) > 64 && strings.HasPrefix(ct, "image/") {
				imgCacheMu.Lock()
				if len(imgCache) > 300 {
					imgCache = map[string]struct {
						ct   string
						body []byte
					}{}
				}
				imgCache[raw] = struct {
					ct   string
					body []byte
				}{ct: ct, body: body}
				imgCacheMu.Unlock()
				w.Header().Set("Content-Type", ct)
				w.Header().Set("Cache-Control", "public, max-age=86400")
				_, _ = w.Write(body)
				return
			}
		}
	}
	http.Error(w, "upstream "+strconv.Itoa(lastStatus), 502)
}
