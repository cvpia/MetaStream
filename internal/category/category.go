// Package category implements MoviePilot-style media categorization based on
// the default rules in MoviePilot's config/category.yaml (v3):
// https://github.com/jxxghp/MoviePilot/blob/v3/config/category.yaml
//
// Rules are evaluated in declaration order; the first matching rule wins and
// its name becomes the category directory name. Multiple fields on a rule are
// ANDed together; comma-separated values inside a field are ORed, and a `!`
// prefix excludes a value.
package category

import (
	"fmt"
	"strings"
)

// Top-level directory names under <Mount> (115 pan) and <STRMDir>.
const (
	TopMovie = "电影"
	TopTV    = "电视剧"
)

// Rule describes one secondary category rule.
type Rule struct {
	Name             string   `json:"name"`
	GenreIDs         []int    `json:"genreIds,omitempty"`
	OriginalLanguage []string `json:"originalLanguage,omitempty"`
	Countries        []string `json:"countries,omitempty"`
}

// Input holds the TMDB / Douban metadata used for classification.
type Input struct {
	MediaType        string   // movie | tv
	GenreIDs         []int    `json:"genreIds,omitempty"`
	Genres           []string `json:"genres,omitempty"`           // fallback genre names
	OriginalLanguage string   `json:"originalLanguage,omitempty"` // e.g. zh, ja, en
	CountryCodes     []string `json:"countryCodes,omitempty"`     // ISO codes: origin_country (tv) or production_countries (movie)
	Countries        []string `json:"countries,omitempty"`        // fallback country names (中文/英文)
}

// MovieRules mirrors MoviePilot's movie section in order.
var MovieRules = []Rule{
	{Name: "动画电影", GenreIDs: []int{16}},
	{Name: "华语电影", OriginalLanguage: []string{"zh", "cn", "bo", "za"}},
	{Name: "外语电影"},
}

// TVRules mirrors MoviePilot's tv section in order.
var TVRules = []Rule{
	{Name: "国漫", GenreIDs: []int{16}, Countries: []string{"CN", "TW", "HK"}},
	{Name: "日番", GenreIDs: []int{16}, Countries: []string{"JP"}},
	{Name: "纪录片", GenreIDs: []int{99}},
	{Name: "儿童", GenreIDs: []int{10762}},
	{Name: "综艺", GenreIDs: []int{10764, 10767}},
	{Name: "国产剧", Countries: []string{"CN", "TW", "HK"}},
	{Name: "欧美剧", Countries: []string{"US", "FR", "GB", "DE", "ES", "IT", "NL", "PT", "RU", "UK"}},
	{Name: "日韩剧", Countries: []string{"JP", "KP", "KR", "TH", "IN", "SG"}},
	{Name: "未分类"},
}

// Rules returns the ordered rules for mediaType ("tv" or "movie").
func Rules(mediaType string) []Rule {
	if mediaType == "tv" {
		return TVRules
	}
	return MovieRules
}

// Classify returns the secondary category name for the given input.
func Classify(in Input) string {
	ids := in.GenreIDs
	if len(ids) == 0 && len(in.Genres) > 0 {
		ids = genreNameIDs(in.Genres)
	}
	langs := []string{}
	if v := strings.ToLower(strings.TrimSpace(in.OriginalLanguage)); v != "" {
		langs = append(langs, v)
	}
	codes := countryCodes(in)
	// Fallback when original_language is missing: a mainland/hongkong/taiwan
	// production treated as Chinese avoids dumping华语作品 into 外语电影.
	if len(langs) == 0 && intersects(codes, []string{"CN", "HK", "TW"}) {
		langs = append(langs, "zh")
	}
	for _, r := range Rules(in.MediaType) {
		if matchInts(ids, r.GenreIDs) && matchStrings(langs, r.OriginalLanguage) && matchStrings(codes, r.Countries) {
			return r.Name
		}
	}
	if in.MediaType == "tv" {
		return "未分类"
	}
	return "外语电影"
}

func matchInts(vals, cond []int) bool {
	if len(cond) == 0 {
		return true
	}
	allow := map[int]bool{}
	hasAllow := false
	for _, c := range cond {
		if c < 0 {
			if valsContainInt(vals, -c) {
				return false
			}
		} else {
			allow[c] = true
			hasAllow = true
		}
	}
	if !hasAllow {
		return true
	}
	for _, v := range vals {
		if allow[v] {
			return true
		}
	}
	return false
}

func valsContainInt(vals []int, v int) bool {
	for _, x := range vals {
		if x == v {
			return true
		}
	}
	return false
}

func matchStrings(vals, cond []string) bool {
	if len(cond) == 0 {
		return true
	}
	allow := map[string]bool{}
	hasAllow := false
	for _, c := range cond {
		c = strings.ToLower(strings.TrimSpace(c))
		if c == "" {
			continue
		}
		if strings.HasPrefix(c, "!") {
			v := strings.TrimPrefix(c, "!")
			for _, x := range vals {
				if x == v {
					return false
				}
			}
		} else {
			allow[c] = true
			hasAllow = true
		}
	}
	if !hasAllow {
		return true
	}
	for _, v := range vals {
		if allow[strings.ToLower(v)] {
			return true
		}
	}
	return false
}

func intersects(vals, want []string) bool {
	m := map[string]bool{}
	for _, v := range vals {
		m[strings.ToUpper(v)] = true
	}
	for _, w := range want {
		if m[strings.ToUpper(w)] {
			return true
		}
	}
	return false
}

func countryCodes(in Input) []string {
	out := []string{}
	seen := map[string]bool{}
	add := func(c string) {
		c = strings.ToUpper(strings.TrimSpace(c))
		if c != "" && !seen[c] {
			seen[c] = true
			out = append(out, c)
		}
	}
	for _, c := range in.CountryCodes {
		if v, ok := countryNameMap[strings.TrimSpace(c)]; ok {
			add(v)
		} else {
			add(c)
		}
	}
	for _, n := range in.Countries {
		if v, ok := countryNameMap[strings.ToLower(strings.TrimSpace(n))]; ok {
			add(v)
			continue
		}
		add(n)
	}
	return out
}

var countryNameMap = map[string]string{
	"中国": "CN", "中国大陆": "CN", "中国内地": "CN", "内地": "CN", "大陆": "CN", "china": "CN", "cn": "CN",
	"中国香港": "HK", "香港": "HK", "hong kong": "HK", "hk": "HK",
	"中国台湾": "TW", "台湾": "TW", "taiwan": "TW", "tw": "TW",
	"中国澳门": "MO", "澳门": "MO", "macao": "MO", "macau": "MO", "mo": "MO",
	"日本": "JP", "japan": "JP", "jp": "JP",
	"韩国": "KR", "南韩": "KR", "korea": "KR", "south korea": "KR", "kr": "KR",
	"朝鲜": "KP", "北朝鲜": "KP", "north korea": "KP", "kp": "KP",
	"美国": "US", "美利坚": "US", "united states": "US", "usa": "US", "us": "US",
	"英国": "GB", "uk": "GB", "gb": "GB", "united kingdom": "GB",
	"法国": "FR", "france": "FR", "fr": "FR", "德国": "DE", "germany": "DE", "de": "DE",
	"西班牙": "ES", "spain": "ES", "es": "ES", "意大利": "IT", "italy": "IT", "it": "IT",
	"荷兰": "NL", "netherlands": "NL", "nl": "NL", "葡萄牙": "PT", "portugal": "PT", "pt": "PT",
	"俄罗斯": "RU", "俄国": "RU", "russia": "RU", "ru": "RU",
	"泰国": "TH", "thailand": "TH", "th": "TH", "印度": "IN", "india": "IN", "in": "IN",
	"新加坡": "SG", "singapore": "SG", "sg": "SG", "马来西亚": "MY", "malaysia": "MY", "my": "MY",
	"加拿大": "CA", "canada": "CA", "ca": "CA", "澳大利亚": "AU", "australia": "AU", "au": "AU",
	"爱尔兰": "IE", "ireland": "IE", "瑞典": "SE", "sweden": "SE", "瑞士": "CH", "switzerland": "CH",
	"丹麦": "DK", "denmark": "DK", "挪威": "NO", "norway": "NO", "芬兰": "FI", "finland": "FI",
	"波兰": "PL", "poland": "PL", "比利时": "BE", "belgium": "BE", "奥地利": "AT", "austria": "AT",
	"新西兰": "NZ", "new zealand": "NZ", "墨西哥": "MX", "mexico": "MX", "巴西": "BR", "brazil": "BR",
}

var genreNameIDsMap = map[string]int{
	"动画": 16, "动漫": 16, "animation": 16,
	"纪录": 99, "纪录片": 99, "documentary": 99,
	"儿童": 10762, "家庭儿童": 10762, "kids": 10762,
	"综艺": 10764, "真人秀": 10764, "脱口秀": 10767, "综艺娱乐": 10764,
	"剧情": 18, "drama": 18, "动作": 28, "action": 28, "冒险": 12, "adventure": 12,
	"喜剧": 35, "comedy": 35, "犯罪": 80, "crime": 80, "家庭": 10751, "family": 10751,
	"奇幻": 14, "fantasy": 14, "历史": 36, "history": 36, "恐怖": 27, "horror": 27,
	"音乐": 10402, "music": 10402, "悬疑": 9648, "mystery": 9648,
	"爱情": 10749, "romance": 10749, "科幻": 878, "科幻奇幻": 878, "science fiction": 878,
	"惊悚": 53, "thriller": 53, "战争": 10752, "war": 10752, "西部": 37, "western": 37,
	"电视电影": 10770, "tv movie": 10770,
}

func genreNameIDs(names []string) []int {
	out := []int{}
	seen := map[int]bool{}
	for _, n := range names {
		id, ok := genreNameIDsMap[strings.ToLower(strings.TrimSpace(n))]
		if ok && !seen[id] {
			seen[id] = true
			out = append(out, id)
		}
	}
	return out
}

// TitleFolder formats the per-title folder name, e.g. "流浪地球 (2019)".
func TitleFolder(sanitizedTitle string, year int) string {
	if year > 0 {
		return fmt.Sprintf("%s (%d)", sanitizedTitle, year)
	}
	return sanitizedTitle
}
