package server

import (
	"reflect"
	"strings"
	"testing"
	"time"

	"meta/internal/store"
)

func TestDBGenreTag(t *testing.T) {
	cases := []struct {
		mt, id, want string
	}{
		{"movie", "27", "恐怖"},
		{"movie", " 878 ", "科幻"},
		{"tv", "35", "喜剧"},
		{"movie", "10759", ""}, // tv-only genre id must not leak into movie tags
		{"", "27", "恐怖"},
		{"movie", "", ""},
		{"movie", "99999", ""},
	}
	for _, c := range cases {
		if got := dbGenreTag(c.mt, c.id); got != c.want {
			t.Fatalf("dbGenreTag(%q,%q) = %q, want %q", c.mt, c.id, got, c.want)
		}
	}
}

func TestPlanDoubanDiscover(t *testing.T) {
	// Preset lists without extra filters stay on the legacy endpoint.
	for _, c := range []struct {
		cat, sort string
	}{
		{"hot", "recommend"},
		{"new", "time"},
		{"high", "rank"},
		{"under", "rank"},
		{"", "recommend"},
		{"all", "recommend"},
	} {
		p := planDoubanDiscover("movie", c.cat, "", "", "", "", "")
		if p.advanced || p.legacySrt != c.sort {
			t.Fatalf("preset %q: advanced=%v sort=%q, want legacy sort %q", c.cat, p.advanced, p.legacySrt, c.sort)
		}
	}

	// Preset list + filters goes advanced and translates year/genre/region/rating.
	p := planDoubanDiscover("movie", "all", "2025", "27", "US", "8", "vote_average.desc")
	if !p.advanced {
		t.Fatal("filtered preset must use advanced endpoint")
	}
	if p.sortCode != "S" || p.minRating != 8 {
		t.Fatalf("sort/rating not mapped: %+v", p)
	}
	if want := []string{"恐怖", "美国", "2025"}; !reflect.DeepEqual(p.tags, want) {
		t.Fatalf("tags = %v, want %v", p.tags, want)
	}

	// Popularity.desc falls back to the category preset sort.
	if got := planDoubanDiscover("movie", "all", "", "27", "", "", "popularity.desc").sortCode; got != "U" {
		t.Fatalf("all+popularity should use U, got %q", got)
	}
	if got := planDoubanDiscover("movie", "new", "", "", "", "", "").sortCode; got != "" && got != "U" {
		t.Fatalf("unexpected sort for legacy new: %q", got)
	}
	if got := planDoubanDiscover("movie", "new", "2024", "", "", "", "popularity.desc").sortCode; got != "R" {
		t.Fatalf("new + filters should sort by newest (R), got %q", got)
	}
	if got := planDoubanDiscover("movie", "high", "2024", "", "", "", "").sortCode; got != "S" {
		t.Fatalf("high + filters should sort by rating (S), got %q", got)
	}

	// Category tags for movies and tv.
	if p := planDoubanDiscover("movie", "comedy", "", "", "", "", ""); !p.advanced || !reflect.DeepEqual(p.tags, []string{"喜剧"}) {
		t.Fatalf("comedy tags = %+v", p)
	}
	if p := planDoubanDiscover("tv", "anime", "", "", "", "", ""); !p.advanced || !reflect.DeepEqual(p.tags, []string{"日本动画"}) {
		t.Fatalf("tv anime tags = %+v", p)
	}
	if p := planDoubanDiscover("tv", "cn", "", "", "", "", ""); !p.advanced || !reflect.DeepEqual(p.tags, []string{"国产剧"}) {
		t.Fatalf("tv cn tags = %+v", p)
	}

	// Unmapped genre / lowercase region / invalid rating / non-numeric year are ignored safely.
	p = planDoubanDiscover("movie", "all", "去年", "99999", "us", "abc", "")
	if !p.advanced || !reflect.DeepEqual(p.tags, []string{"美国"}) || p.minRating != 0 {
		t.Fatalf("unexpected plan for junk filters: %+v", p)
	}
}

func TestTMDBPresetFilters(t *testing.T) {
	for _, c := range []string{"trending", "popular", "top_rated", "now_playing", "on_the_air"} {
		if !tmdbCategoryIsPreset(c) {
			t.Fatalf("%q should be a TMDB preset endpoint", c)
		}
	}
	for _, c := range []string{"all", "chinese", "animation", ""} {
		if tmdbCategoryIsPreset(c) {
			t.Fatalf("%q should use /discover", c)
		}
	}
	if !tmdbQueryHasFilters(map[string]string{"genre": "27"}) || tmdbQueryHasFilters(map[string]string{"genre": " "}) {
		t.Fatal("tmdbQueryHasFilters detection wrong")
	}

	q := applyTMDBPresetFilters("movie", "trending", map[string]string{"genre": "27"})
	if q["sort"] != "popularity.desc" || q["genre"] != "27" {
		t.Fatalf("trending rewrite wrong: %v", q)
	}
	q = applyTMDBPresetFilters("movie", "top_rated", map[string]string{"genre": "27"})
	if q["sort"] != "vote_average.desc" {
		t.Fatalf("top_rated should default to vote_average.desc: %v", q)
	}
	q = applyTMDBPresetFilters("movie", "top_rated", map[string]string{"genre": "27", "sort": "primary_release_date.desc"})
	if q["sort"] != "primary_release_date.desc" {
		t.Fatalf("explicit sort must be kept: %v", q)
	}

	// now_playing without year gets an around-now release window.
	q = applyTMDBPresetFilters("movie", "now_playing", map[string]string{"genre": "27"})
	from, err1 := time.Parse("2006-01-02", q["dateFrom"])
	to, err2 := time.Parse("2006-01-02", q["dateTo"])
	if err1 != nil || err2 != nil || !to.After(from) || time.Since(from) > 60*24*time.Hour {
		t.Fatalf("now_playing window wrong: %v", q)
	}
	// With an explicit year no release window is injected.
	q = applyTMDBPresetFilters("movie", "now_playing", map[string]string{"year": "2025"})
	if q["dateFrom"] != "" || q["dateTo"] != "" {
		t.Fatalf("explicit year must not add release window: %v", q)
	}
	// on_the_air uses a window too; tv first_air_date param is built by buildTMDBQuery.
	q = applyTMDBPresetFilters("tv", "on_the_air", map[string]string{})
	if q["dateFrom"] == "" {
		t.Fatal("on_the_air should get a window when no year is set")
	}
}

func TestFilterUnifiedByRule(t *testing.T) {
	items := []unifiedItem{
		{Source: "tmdb", Title: "A", Year: "2025", Vote: 8.1, GenreIDs: []int{27, 53}},
		{Source: "tmdb", Title: "B", Year: "2024", Vote: 8.5, GenreIDs: []int{27}},
		{Source: "tmdb", Title: "C", Year: "2025", Vote: 6.0, GenreIDs: []int{27}},
		{Source: "tmdb", Title: "D", Year: "2025", Vote: 9.0, GenreIDs: []int{35}},
		{Source: "douban", Title: "E", Vote: 7.0},
	}
	got := filterUnifiedByRule(items, "movie", map[string]string{"year": "2025", "rating": "7", "genre": "27"})
	if len(got) != 2 {
		t.Fatalf("expected A (year+vote+genre ok) and E (douban yearless kept), got %+v", got)
	}
	for _, it := range got {
		if it.Source == "tmdb" && (it.Year != "2025" || it.Vote < 7) {
			t.Fatalf("tmdb item violates filters: %+v", it)
		}
		if it.Source == "tmdb" && it.Title == "D" {
			t.Fatal("genre mismatch must be filtered out")
		}
	}
	// No filters => untouched.
	if out := filterUnifiedByRule(items, "movie", map[string]string{}); len(out) != len(items) {
		t.Fatalf("no filters should keep all items, got %d", len(out))
	}
	// "older" keeps only items older than now-11.
	old := []unifiedItem{{Source: "tmdb", Title: "旧", Year: "2000"}, {Source: "tmdb", Title: "新", Year: "2025"}}
	if out := filterUnifiedByRule(old, "movie", map[string]string{"year": "older"}); len(out) != 1 || out[0].Title != "旧" {
		t.Fatalf("older filter wrong: %+v", out)
	}
}

func TestRuleQueryDoubanAndReadableRuleName(t *testing.T) {
	s := &Server{}
	r := store.AutoPlanRule{
		Source: "douban", MediaType: "movie", Category: "all",
		Year: "2025", Genre: "27", Region: "US", Rating: "8", Sort: "popularity.desc",
	}
	q := s.ruleQuery(r)
	for k, want := range map[string]string{
		"source": "douban", "type": "movie", "category": "all",
		"year": "2025", "genre": "27", "region": "US", "rating": "8", "sort": "popularity.desc",
	} {
		if got := q.Get(k); got != want {
			t.Fatalf("douban rule query[%s] = %q, want %q", k, got, want)
		}
	}
	// Douban without explicit sort must not force popularity.desc (legacy lists use their own sort).
	if got := s.ruleQuery(store.AutoPlanRule{Source: "douban", Category: "hot"}).Get("sort"); got != "" {
		t.Fatalf("douban rule should not default sort, got %q", got)
	}

	if got := ruleName(store.AutoPlanRule{Source: "douban", Genre: "27"}); got != "豆瓣 恐怖" {
		t.Fatalf("ruleName = %q", got)
	}
	if got := ruleName(store.AutoPlanRule{Source: "tmdb", Category: "top_rated", Genre: "878", Region: "US", Rating: "8"}); got != "高分 / 科幻 / 美国 / 8分以上" {
		t.Fatalf("ruleName = %q", got)
	}
	if got := ruleName(store.AutoPlanRule{Name: "27", Source: "douban", Genre: "27"}); got != "27" {
		t.Fatalf("explicit rule name must be preserved, got %q", got)
	}
	if got := ruleName(store.AutoPlanRule{}); got != "默认规则" {
		t.Fatalf("empty rule name = %q", got)
	}
	if strings.Contains(ruleName(store.AutoPlanRule{Source: "douban", Category: "comedy"}), "all") {
		t.Fatal("category all must not leak raw key into rule name")
	}
}
