package server

import (
	"context"
	"log"
	"net/url"
	"sort"
	"strconv"
	"strings"
	"time"

	"meta/internal/douban"
	"meta/internal/store"
	"meta/internal/tmdb"
)

// ---------- TMDB metadata enrichment for library classification ----------

type libMeta struct {
	TMDBID           int
	Original         string
	Overview         string
	Date             string
	Year             int
	Runtime          int
	Genres           []string
	Countries        []string
	Vote             float64
	VoteCount        int
	Popularity       float64
	Poster           string
	Backdrop         string
	GenreIDs         []int
	OriginalLanguage string
	OriginCountry    []string
}

func metaNeeded(it store.LibItem) bool {
	// Missing artwork is always worth another lookup: an item can have full
	// year/genre/category metadata yet no poster (e.g. transferred before the
	// artwork lookup succeeded). Retry at most once per day instead of waiting
	// for the 7-day metadata cooldown, and never skip just because other fields
	// are complete.
	if it.Poster == "" || it.Backdrop == "" {
		return it.MetaAt.IsZero() || time.Since(it.MetaAt) >= 24*time.Hour
	}
	if it.Year > 0 && len(it.Genres) > 0 && it.Category != "" && it.OriginalLanguage != "" {
		return false
	}
	if !it.MetaAt.IsZero() && time.Since(it.MetaAt) < 7*24*time.Hour {
		return false
	}
	return true
}

func uniqueStrings(in []string) []string {
	seen := map[string]bool{}
	out := make([]string, 0, len(in))
	for _, v := range in {
		v = strings.TrimSpace(v)
		if v == "" {
			continue
		}
		k := strings.ToLower(v)
		if seen[k] {
			continue
		}
		seen[k] = true
		out = append(out, v)
	}
	return out
}

func (s *Server) lookupLibMeta(ctx context.Context, c *tmdb.Client, it store.LibItem) *libMeta {
	var d *tmdb.Detail
	if c != nil && it.TMDBID > 0 {
		if dd, derr := c.Detail(ctx, it.MediaType, it.TMDBID); derr == nil {
			d = dd
		}
	}
	if c != nil && d == nil {
		// Douban-sourced items (or missing TMDB id): search by title and take the
		// best title/year match.
		p, serr := c.Search(ctx, it.MediaType, it.Title, 1)
		if serr == nil && p != nil {
			want := strings.ToLower(strings.TrimSpace(it.Title))
			var pick *tmdb.Item
			for i := range p.Items {
				x := &p.Items[i]
				if strings.ToLower(strings.TrimSpace(x.Title)) == want ||
					(x.Original != "" && strings.ToLower(strings.TrimSpace(x.Original)) == want) {
					pick = x
					break
				}
			}
			if pick == nil && len(p.Items) > 0 {
				pick = &p.Items[0]
			}
			if pick != nil {
				if dd, derr := c.Detail(ctx, it.MediaType, pick.ID); derr == nil {
					d = dd
				}
			}
		}
	}
	if d == nil {
		// TMDB unavailable / no match: fall back to Douban so classification
		// still works without a working TMDB proxy.
		return s.lookupDoubanMeta(ctx, it)
	}
	m := &libMeta{
		TMDBID:     d.ID,
		Original:   d.Original,
		Overview:   d.Overview,
		Date:       d.Date,
		Runtime:    d.Runtime,
		Vote:       d.Vote,
		VoteCount:  d.VoteCount,
		Popularity: d.Popularity,
		Poster:     d.Poster,
		Backdrop:   d.Backdrop,
	}
	if y, err := strconv.Atoi(d.Year); err == nil {
		m.Year = y
	}
	for _, g := range d.Genres {
		m.Genres = append(m.Genres, g.Name)
	}
	for _, cn := range d.Countries {
		m.Countries = append(m.Countries, cn.Name)
	}
	m.GenreIDs = append([]int{}, d.GenreIDs...)
	m.OriginalLanguage = d.OriginalLan
	m.OriginCountry = append([]string{}, d.OriginCodes...)
	if len(m.OriginCountry) == 0 {
		m.OriginCountry = append([]string{}, d.CountryCodes...)
	}
	m.Genres = uniqueStrings(m.Genres)
	m.Countries = uniqueStrings(m.Countries)
	return m
}

// lookupDoubanMeta resolves year / genres / countries / rating from Douban.
// Search first (title match, preferring the same media type), then parse detail.
func (s *Server) lookupDoubanMeta(ctx context.Context, it store.LibItem) *libMeta {
	title := strings.TrimSpace(it.Title)
	if title == "" {
		return nil
	}
	dc := douban.New()
	items, err := dc.Search(ctx, title)
	if err != nil || len(items) == 0 {
		return nil
	}
	want := strings.ToLower(title)
	mt := it.MediaType
	if mt != "tv" {
		mt = "movie"
	}
	id, typ := "", ""
	for _, x := range items {
		if strings.ToLower(strings.TrimSpace(x.Title)) == want && x.MediaType == mt {
			id, typ = x.ID, x.MediaType
			break
		}
	}
	if id == "" {
		for _, x := range items {
			if strings.ToLower(strings.TrimSpace(x.Title)) == want {
				id, typ = x.ID, x.MediaType
				break
			}
		}
	}
	if id == "" {
		id, typ = items[0].ID, items[0].MediaType
	}
	d, derr := dc.Detail(ctx, typ, id)
	if derr != nil {
		return nil
	}
	m := &libMeta{
		Overview: d.Overview,
		Date:     d.Date,
		Vote:     d.Vote,
		Poster:   d.Poster,
		Backdrop: d.Backdrop,
	}
	if y, yerr := strconv.Atoi(d.Year); yerr == nil {
		m.Year = y
	} else if len(d.Date) >= 4 {
		m.Year, _ = strconv.Atoi(d.Date[:4])
	}
	for _, r := range d.Runtime {
		if r < '0' || r > '9' {
			break
		}
		m.Runtime = m.Runtime*10 + int(r-'0')
	}
	m.Genres = uniqueStrings(d.Genres)
	m.Countries = uniqueStrings(d.Countries)
	// Douban has no popularity / vote count; derive a stable ordering proxy.
	m.Popularity = d.Vote * 10
	return m
}

// ensureLibraryMeta launches one background pass that fills missing year /
// genres / countries / ratings from TMDB. It never blocks a request path.
func (s *Server) ensureLibraryMeta() {
	s.metaMu.Lock()
	if s.metaRunning {
		s.metaMu.Unlock()
		return
	}
	s.metaRunning = true
	s.metaMu.Unlock()
	go func() {
		defer func() {
			s.metaMu.Lock()
			s.metaRunning = false
			s.metaMu.Unlock()
		}()
		var c *tmdb.Client
		if s.cfg().TMDB.APIKey != "" || s.cfg().TMDB.AccessToken != "" {
			c, _ = s.tmdbClient()
		}
		snap := s.st.Snapshot()
		seen := map[string]bool{}
		type metaOK struct {
			title, mediaType string
			tmdbID           int
			m                *libMeta
			poster, backdrop string
			now              time.Time
		}
		type metaFail struct {
			title, mediaType string
			now              time.Time
		}
		var okPatches []metaOK
		var failPatches []metaFail
		// flushMeta applies all collected patches in one SQLite write instead of
		// one Update (which re-scans and re-persists the whole library) per item.
		flushMeta := func(force bool) {
			if len(okPatches) == 0 && len(failPatches) == 0 {
				return
			}
			if !force && len(okPatches)+len(failPatches) < 8 {
				return
			}
			oks, fails := okPatches, failPatches
			okPatches, failPatches = nil, nil
			_ = s.st.Update(func(d *store.Data) {
				for _, p := range fails {
					want := strings.ToLower(strings.TrimSpace(p.title))
					for i := range d.Library {
						x := &d.Library[i]
						if x.MediaType != p.mediaType || !strings.EqualFold(strings.TrimSpace(x.Title), want) {
							continue
						}
						if x.Category == "" {
							x.Category = itemCategory(*x)
						}
						// Remember the failed attempt (~1 day) so we don't hammer the
						// metadata sources on every library load. Items missing artwork
						// retry after 24h; others fall back to the 7-day cooldown.
						if x.Poster == "" || x.Backdrop == "" {
							if x.MetaAt.IsZero() || p.now.Sub(x.MetaAt) >= 24*time.Hour {
								x.MetaAt = p.now
							}
						} else if x.MetaAt.IsZero() {
							x.MetaAt = p.now.Add(-6 * 24 * time.Hour)
						}
					}
				}
				for _, p := range oks {
					want := strings.ToLower(strings.TrimSpace(p.title))
					m := p.m
					for i := range d.Library {
						x := &d.Library[i]
						same := x.MediaType == p.mediaType && strings.EqualFold(strings.TrimSpace(x.Title), want)
						if !same && (p.tmdbID == 0 || x.TMDBID != p.tmdbID) {
							continue
						}
						if x.TMDBID == 0 {
							x.TMDBID = m.TMDBID
						}
						if x.OriginalTitle == "" {
							x.OriginalTitle = m.Original
						}
						if x.Overview == "" {
							x.Overview = m.Overview
						}
						if x.ReleaseDate == "" {
							x.ReleaseDate = m.Date
						}
						if x.Year == 0 {
							x.Year = m.Year
						}
						if x.Runtime == 0 {
							x.Runtime = m.Runtime
						}
						if len(x.Genres) == 0 {
							x.Genres = m.Genres
						}
						if len(x.Countries) == 0 {
							x.Countries = m.Countries
						}
						if len(x.GenreIDs) == 0 {
							x.GenreIDs = m.GenreIDs
						}
						if x.OriginalLanguage == "" {
							x.OriginalLanguage = m.OriginalLanguage
						}
						if len(x.OriginCountry) == 0 {
							x.OriginCountry = m.OriginCountry
						}
						x.Category = itemCategory(*x)
						if x.Vote == 0 {
							x.Vote = m.Vote
						}
						if x.VoteCount == 0 {
							x.VoteCount = m.VoteCount
						}
						if x.Popularity == 0 {
							x.Popularity = m.Popularity
						}
						if x.Poster == "" && p.poster != "" {
							x.Poster = p.poster
						}
						if x.Backdrop == "" && p.backdrop != "" {
							x.Backdrop = p.backdrop
						}
						x.MetaAt = p.now
					}
				}
			})
		}
		for _, it := range snap.Library {
			if !metaNeeded(it) {
				continue
			}
			title := strings.TrimSpace(it.Title)
			key := it.MediaType + "|" + strings.ToLower(title) + "|" + strconv.Itoa(it.TMDBID)
			if seen[key] {
				continue
			}
			seen[key] = true
			ctx, cancel := context.WithTimeout(context.Background(), 18*time.Second)
			m := s.lookupLibMeta(ctx, c, it)
			cancel()
			now := time.Now()
			if m == nil {
				failPatches = append(failPatches, metaFail{title: title, mediaType: it.MediaType, now: now})
				flushMeta(false)
				continue
			}
			poster, backdrop := "", ""
			if m.Poster != "" {
				poster = s.proxyImg(m.Poster)
			}
			if m.Backdrop != "" {
				backdrop = s.proxyImg(m.Backdrop)
			}
			okPatches = append(okPatches, metaOK{title: title, mediaType: it.MediaType, tmdbID: it.TMDBID, m: m, poster: poster, backdrop: backdrop, now: now})
			flushMeta(false)
		}
		flushMeta(true)
		log.Printf("library metadata enrichment finished")
	}()
}

// ---------- classification / filtering helpers ----------

func hasAnyToken(hay []string, needles ...string) bool {
	for _, h := range hay {
		lh := strings.ToLower(strings.TrimSpace(h))
		for _, n := range needles {
			if lh == strings.ToLower(n) || strings.Contains(lh, strings.ToLower(n)) {
				return true
			}
		}
	}
	return false
}

var genreAliases = map[string][]string{
	"anime":       {"动画", "animation"},
	"comedy":      {"喜剧", "comedy"},
	"action":      {"动作", "action", "冒险", "adventure"},
	"romance":     {"爱情", "romance"},
	"scifi":       {"科幻", "科幻奇幻", "sci-fi", "science fiction"},
	"mystery":     {"悬疑", "mystery", "惊悚", "thriller"},
	"crime":       {"犯罪", "crime"},
	"horror":      {"恐怖", "horror"},
	"drama":       {"剧情", "drama"},
	"documentary": {"纪录片", "纪录", "documentary"},
	"short":       {"短片", "short"},
	"animation":   {"动画", "animation"},
	"family":      {"家庭", "family"},
	"fantasy":     {"奇幻", "fantasy"},
	"war":         {"战争", "war"},
	"history":     {"历史", "history"},
	"music":       {"音乐", "music"},
	"western":     {"西部", "western"},
}

func cardHasGenre(genres []string, key string) bool {
	key = strings.ToLower(strings.TrimSpace(key))
	aliases := genreAliases[key]
	if len(aliases) == 0 {
		aliases = []string{key}
	}
	return hasAnyToken(genres, aliases...)
}

var regionTokens = map[string][]string{
	"chinese": {"china", "hong kong", "taiwan", "macao", "macau", "singapore", "malaysia", "中国", "香港", "台湾", "华语", "cn", "hk", "tw", "sg", "my"},
	"western": {"united states", "usa", "united kingdom", "france", "germany", "italy", "spain", "canada", "australia",
		"russia", "new zealand", "ireland", "netherlands", "sweden", "norway", "denmark", "poland", "belgium",
		"austria", "switzerland", "portugal", "greece", "mexico", "brazil", "argentina", "美国", "英国", "法国", "德国",
		"意大利", "西班牙", "加拿大", "澳大利亚", "俄罗斯", "欧美", "us", "gb", "uk", "fr", "de", "it", "es", "ca", "au", "ru", "nz", "ie", "nl", "se", "no", "dk"},
	"korean":   {"south korea", "korea", "韩国", "南韩", "kr"},
	"japanese": {"japan", "日本", "jp"},
}

// regionGroup returns the first matching group for a country list, or "" when
// unknown / unmatched data.
func regionGroup(countries []string) []string {
	if len(countries) == 0 {
		return nil
	}
	lower := make([]string, 0, len(countries))
	for _, c := range countries {
		lower = append(lower, strings.ToLower(strings.TrimSpace(c)))
	}
	groups := map[string]bool{}
	for _, g := range []string{"chinese", "korean", "japanese", "western"} {
		for _, tok := range regionTokens[g] {
			for _, c := range lower {
				if c == tok || strings.Contains(c, tok) {
					groups[g] = true
				}
			}
		}
	}
	out := make([]string, 0, len(groups))
	for g := range groups {
		out = append(out, g)
	}
	if len(out) == 0 {
		out = append(out, "other")
	}
	return out
}

func cardMatchesRegion(c libCard, region string) bool {
	region = strings.ToLower(strings.TrimSpace(region))
	if region == "" {
		return true
	}
	if len(c.Countries) == 0 {
		return false
	}
	groups := regionGroup(c.Countries)
	for _, g := range groups {
		if g == region {
			return true
		}
	}
	// allow explicit ISO code / country name filtering
	for _, cn := range c.Countries {
		if strings.EqualFold(strings.TrimSpace(cn), region) {
			return true
		}
	}
	return false
}

func cardMatchesYear(c libCard, year string) bool {
	year = strings.TrimSpace(year)
	if year == "" {
		return true
	}
	y := c.Year
	if y == 0 && len(c.ReleaseDate) >= 4 {
		y, _ = strconv.Atoi(c.ReleaseDate[:4])
	}
	if year == "older" {
		return y > 0 && y < 2010
	}
	if strings.HasSuffix(year, "s") {
		base, err := strconv.Atoi(strings.TrimSuffix(year, "s"))
		if err == nil {
			return y >= base && y < base+10
		}
	}
	want, err := strconv.Atoi(year)
	if err != nil {
		return true
	}
	return y == want
}

func sortCards(cards []libCard, less func(a, b libCard) bool) {
	sort.SliceStable(cards, func(i, j int) bool { return less(cards[i], cards[j]) })
}

// filterLibraryCards applies category/filter/sort query params to cards.
func filterLibraryCards(cards []libCard, q url.Values) []libCard {
	cat := strings.ToLower(strings.TrimSpace(q.Get("cat")))
	year := q.Get("year")
	genre := strings.TrimSpace(q.Get("genre"))
	region := strings.TrimSpace(q.Get("region"))
	ratingStr := strings.TrimSpace(q.Get("rating"))
	minVote, _ := strconv.ParseFloat(ratingStr, 64)
	sortKey := q.Get("sort")
	onlyFav := q.Get("fav") == "1"

	// category presets
	switch cat {
	case "chinese", "western", "korean", "japanese":
		if region == "" {
			region = cat
		}
	case "anime", "comedy", "action", "romance", "scifi", "mystery", "crime", "horror", "drama", "documentary", "short", "animation":
		if genre == "" {
			genre = cat
		}
	}

	out := make([]libCard, 0, len(cards))
	for _, c := range cards {
		if onlyFav && !c.Favorite {
			continue
		}
		if !cardMatchesYear(c, year) {
			continue
		}
		if genre != "" && !cardHasGenre(c.Genres, genre) {
			continue
		}
		if !cardMatchesRegion(c, region) {
			continue
		}
		if minVote > 0 && c.Vote < minVote {
			continue
		}
		switch cat {
		case "top":
			if c.Vote > 0 && c.Vote < 7.5 {
				continue
			}
		case "niche":
			if c.Vote < 7.0 {
				continue
			}
			if c.VoteCount > 2500 {
				continue
			}
		}
		out = append(out, c)
	}

	// implicit sorting for special categories unless the user picked one
	implicit := ""
	switch cat {
	case "hot":
		implicit = "popularity"
	case "top", "niche":
		implicit = "rating"
	case "new":
		implicit = "year"
	}
	keyToUse := sortKey
	if implicit != "" && (sortKey == "" || sortKey == "added") {
		keyToUse = implicit
	}
	if keyToUse == "" {
		keyToUse = "added"
	}
	switch keyToUse {
	case "title":
		sortCards(out, func(a, b libCard) bool { return strings.ToLower(a.Title) < strings.ToLower(b.Title) })
	case "size":
		sortCards(out, func(a, b libCard) bool { return a.Size > b.Size })
	case "played":
		sortCards(out, func(a, b libCard) bool { return a.LastPlayed.After(b.LastPlayed) })
	case "added_asc":
		sortCards(out, func(a, b libCard) bool { return a.AddedAt.Before(b.AddedAt) })
	case "popularity":
		sortCards(out, func(a, b libCard) bool {
			if a.Popularity != b.Popularity {
				return a.Popularity > b.Popularity
			}
			return a.AddedAt.After(b.AddedAt)
		})
	case "rating":
		sortCards(out, func(a, b libCard) bool {
			if a.Vote != b.Vote {
				return a.Vote > b.Vote
			}
			return a.VoteCount > b.VoteCount
		})
	case "year":
		sortCards(out, func(a, b libCard) bool {
			ay, by := a.ReleaseDate, b.ReleaseDate
			if ay == "" {
				ay = strconv.Itoa(a.Year)
			}
			if by == "" {
				by = strconv.Itoa(b.Year)
			}
			if ay != by {
				return ay > by
			}
			return a.AddedAt.After(b.AddedAt)
		})
	default:
		sortCards(out, func(a, b libCard) bool { return a.AddedAt.After(b.AddedAt) })
	}
	return out
}
