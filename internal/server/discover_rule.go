package server

import (
	"strconv"
	"strings"
	"time"
)

// TMDB genre id -> Douban Chinese tag label.
func dbGenreTag(mediaType, genreID string) string {
	genreID = strings.TrimSpace(genreID)
	if genreID == "" {
		return ""
	}
	if mt := mediaType; mt == "tv" {
		for _, g := range tmdbGenres["tv"] {
			if g.Key == genreID {
				return g.Label
			}
		}
	}
	for _, g := range tmdbGenres["movie"] {
		if g.Key == genreID {
			return g.Label
		}
	}
	return ""
}

// Region code -> Douban tag label.
var doubanRegionTags = map[string]string{
	"CN": "中国大陆", "HK": "香港", "TW": "台湾", "US": "美国", "GB": "英国",
	"JP": "日本", "KR": "韩国", "FR": "法国", "DE": "德国", "IN": "印度",
	"TH": "泰国", "ES": "西班牙", "IT": "意大利", "CA": "加拿大", "AU": "澳大利亚",
}

// Douban category preset tags (the ones /j/new_search_subjects accepts).
var doubanMovieCatTags = map[string]string{
	"chinese": "华语", "western": "欧美", "korean": "韩国", "japanese": "日本",
	"animation": "动画", "comedy": "喜剧", "action": "动作", "romance": "爱情",
	"scifi": "科幻", "suspense": "悬疑", "crime": "犯罪", "horror": "恐怖",
	"drama": "剧情", "documentary": "纪录片", "short": "短片",
}
var doubanTVCatTags = map[string]string{
	"cn": "国产剧", "hktw": "香港", "us": "美国", "uk": "英国", "kr": "韩国",
	"jp": "日本", "anime": "日本动画", "variety": "综艺", "documentary": "纪录片",
}

// Douban sort code: U 综合, S 评分最高, R 最新上映.
func doubanSortCode(sort string) string {
	switch strings.TrimSpace(sort) {
	case "vote_average.desc":
		return "S"
	case "primary_release_date.desc", "first_air_date.desc":
		return "R"
	default:
		return "U"
	}
}

func doubanCatPresetSort(category string) string {
	switch category {
	case "new":
		return "R"
	case "high":
		return "S"
	default:
		return "U"
	}
}

type doubanDiscoverPlan struct {
	advanced  bool
	tags      []string
	sortCode  string
	minRating float64
	legacyTag string
	legacySrt string
}

// planDoubanDiscover converts a rule/discover query (source=douban) into
// either the advanced /j/new_search_subjects call (which supports Chinese
// tags for genre/region/year/rating/sort) or the legacy search_subjects call
// used for the plain 热门/最新/豆瓣高分/冷门佳片 lists.
func planDoubanDiscover(mediaType, category, year, genre, region, rating, sortBy string) doubanDiscoverPlan {
	plan := doubanDiscoverPlan{sortCode: "U"}
	if mediaType != "tv" {
		mediaType = "movie"
	}
	// Legacy list mapping (in case advanced path is unavailable).
	catTag := "热门"
	legacySort := "recommend"
	for i := range doubanCategories[mediaType] {
		if doubanCategories[mediaType][i].Key == category {
			catTag = doubanCategories[mediaType][i].Tag
			legacySort = doubanCategories[mediaType][i].Sort
			break
		}
	}
	if mediaType == "tv" && (catTag == "最新" || catTag == "豆瓣高分") {
		catTag = "热门"
		if category == "new" {
			legacySort = "time"
		} else {
			legacySort = "rank"
		}
	}
	plan.legacyTag, plan.legacySrt = catTag, legacySort

	extra := strings.TrimSpace(year) != "" || strings.TrimSpace(genre) != "" ||
		strings.TrimSpace(region) != "" || strings.TrimSpace(rating) != "" ||
		(strings.TrimSpace(sortBy) != "" && strings.TrimSpace(sortBy) != "popularity.desc")

	isPresetList := category == "" || category == "all" || category == "hot" || category == "new" || category == "high" || category == "under"
	if isPresetList {
		if !extra {
			return plan
		}
		plan.advanced = true
		plan.sortCode = doubanSortCode(sortBy)
		if strings.TrimSpace(sortBy) == "" || strings.TrimSpace(sortBy) == "popularity.desc" {
			plan.sortCode = doubanCatPresetSort(category)
		}
	} else {
		plan.advanced = true
		tag := ""
		if mediaType == "tv" {
			tag = doubanTVCatTags[category]
		} else {
			tag = doubanMovieCatTags[category]
		}
		if tag == "" && catTag != "热门" {
			tag = catTag
		}
		if tag != "" {
			plan.tags = append(plan.tags, tag)
		}
		plan.sortCode = doubanSortCode(sortBy)
		if strings.TrimSpace(sortBy) == "" || strings.TrimSpace(sortBy) == "popularity.desc" {
			plan.sortCode = doubanCatPresetSort(category)
		}
	}
	if gt := dbGenreTag(mediaType, genre); gt != "" {
		plan.tags = append(plan.tags, gt)
	}
	if rt := doubanRegionTags[strings.ToUpper(strings.TrimSpace(region))]; rt != "" {
		plan.tags = append(plan.tags, rt)
	}
	if y := strings.TrimSpace(year); y != "" {
		if _, err := strconv.Atoi(y); err == nil {
			plan.tags = append(plan.tags, y)
		}
	}
	if r, err := strconv.ParseFloat(strings.TrimSpace(rating), 64); err == nil && r > 0 {
		plan.minRating = r
	}
	return plan
}

// tmdbCategoryIsPreset reports whether a TMDB category uses a special
// endpoint (/trending, /top_rated, /now_playing...) that ignores discover
// filters instead of /discover/{type}.
func tmdbCategoryIsPreset(category string) bool {
	switch category {
	case "trending", "popular", "top_rated", "now_playing", "on_the_air":
		return true
	}
	return false
}

// tmdbQueryHasFilters reports whether the query carries discover-only filters
// that the special TMDB endpoints would silently ignore.
func tmdbQueryHasFilters(q map[string]string) bool {
	for _, k := range []string{"year", "genre", "region", "rating", "sort"} {
		if strings.TrimSpace(q[k]) != "" {
			return true
		}
	}
	return false
}

// applyTMDBPresetFilters rewrites a filtered preset category (trending /
// top_rated / now_playing...) into an equivalent /discover query so that the
// user's year / genre / region / rating / sort selections actually apply.
func applyTMDBPresetFilters(mediaType, category string, q map[string]string) map[string]string {
	out := map[string]string{}
	for k, v := range q {
		out[k] = v
	}
	if _, ok := out["sort"]; !ok || strings.TrimSpace(out["sort"]) == "" {
		switch category {
		case "top_rated":
			out["sort"] = "vote_average.desc"
		default:
			out["sort"] = "popularity.desc"
		}
	}
	if category == "now_playing" || category == "on_the_air" {
		if strings.TrimSpace(out["year"]) == "" && strings.TrimSpace(out["dateFrom"]) == "" {
			now := time.Now()
			out["dateFrom"] = now.AddDate(0, 0, -45).Format("2006-01-02")
			out["dateTo"] = now.AddDate(0, 0, 30).Format("2006-01-02")
		}
	}
	return out
}
