package server

import (
	"regexp"
	"sort"
	"strconv"
	"strings"
	"unicode"

	"meta/internal/cuegateway"
)

// TMDB-based relevance calibration: the gateways search by plain text and
// happily return unrelated movies that merely share a word with the query.
// Using the TMDB metadata the client already sends (官方原名 + 年份), every
// result is scored here before the resource list is shown:
//
//   - completely unrelated (no title keyword at all) AND a parsed release
//     year that disagrees with TMDB by more than one year → dropped;
//   - matched results with a mismatched year → sunk to the bottom;
//   - matched results are ordered by match strength (full original title /
//     中文片名 beats a single word).
//
// Everything keeps its relative order within the same score, so the existing
// priority ranking inside each bucket is preserved.

var (
	// RE2 has no lookahead: match an optional non-digit boundary instead.
	reYearInTitle = regexp.MustCompile(`(?:^|[^0-9])((?:19|20)\d{2})(?:[^0-9]|$)`)
	reTitleSuffix = regexp.MustCompile(`(?i)\s*(?:第[一二三四五六七八九十\d]+[部季]|part\s+[ivx\d]+|\(?[ivx]{1,5}\)?|\d+)$`)
)

// parseResourceYear extracts the first plausible release year from a title.
func parseResourceYear(text string) int {
	for _, m := range reYearInTitle.FindAllStringSubmatch(text, 5) {
		y, err := strconv.Atoi(m[1])
		if err == nil && y >= 1910 && y <= 2100 {
			return y
		}
	}
	return 0
}

// normalizeForMatch lowercases and turns separators into single spaces so
// "Dune.Part.Two.2024" and "dune part two" compare equal.
func normalizeForMatch(s string) string {
	var b strings.Builder
	b.Grow(len(s))
	for _, r := range s {
		switch {
		case unicode.IsLetter(r) || unicode.IsDigit(r):
			b.WriteRune(unicode.ToLower(r))
		default:
			b.WriteRune(' ')
		}
	}
	return strings.Join(strings.Fields(b.String()), " ")
}

// stripTitleSuffix removes a trailing season/part marker ("沙丘2" → "沙丘",
// "Dune: Part Two" → "dune"), keeping titles that are only a number ("2012").
func stripTitleSuffix(title string) string {
	t := strings.TrimSpace(title)
	if t == "" {
		return ""
	}
	base := strings.TrimSpace(reTitleSuffix.ReplaceAllString(t, ""))
	if base == "" || len([]rune(base)) < 2 {
		return strings.ToLower(t)
	}
	return strings.ToLower(base)
}

type kwMatch struct {
	kw      string // already normalized
	strength int   // 2 = full 片名/原名, 1 = single original-title word (>=3 chars)
}

// matchKeywords builds the calibration keywords from the TMDB metadata.
func matchKeywords(title, altTitle string) []kwMatch {
	var out []kwMatch
	add := func(kw string, strength int) {
		kw = normalizeForMatch(kw)
		if kw == "" {
			return
		}
		for _, k := range out {
			if k.kw == kw {
				return
			}
		}
		out = append(out, kwMatch{kw: kw, strength: strength})
	}
	add(stripTitleSuffix(title), 2)
	add(title, 1)
	norm := normalizeForMatch(altTitle)
	add(norm, 2)
	for _, w := range strings.Fields(norm) {
		if len([]rune(w)) >= 3 && !strings.ContainsAny(w, "0123456789") {
			add(w, 1)
		}
	}
	return out
}

// calibrateResource scores one resource: strength (0/1/2), whether any keyword
// matched, and whether the release year disagrees with TMDB.
func calibrateResource(r *cuegateway.Resource, kws []kwMatch, year int) (strength int, matched, yearMismatch bool) {
	text := normalizeForMatch(r.Description + " " + r.ResourceDesc + " " + r.AddedBy)
	for _, k := range kws {
		if k.kw != "" && strings.Contains(text, k.kw) && k.strength > strength {
			strength = k.strength
		}
	}
	matched = strength > 0
	ry := r.Year
	if ry == 0 {
		ry = parseResourceYear(r.Description + " " + r.ResourceDesc)
	}
	yearMismatch = ry > 0 && year > 0 && absInt(ry-year) > 1
	return
}

// calibrateResources filters and reorders one candidate's resources. It
// returns the number of dropped entries. Resources keep their relative order
// inside the same relevance bucket.
func calibrateResources(rs []cuegateway.Resource, title, altTitle string, year int) ([]cuegateway.Resource, int) {
	if len(rs) == 0 {
		return rs, 0
	}
	kws := matchKeywords(title, altTitle)
	if len(kws) == 0 {
		return rs, 0
	}
	type scored struct {
		r     cuegateway.Resource
		score int
	}
	kept := make([]scored, 0, len(rs))
	dropped := 0
	for _, r := range rs {
		strength, matched, mismatch := calibrateResource(&r, kws, year)
		switch {
		case matched:
			// Strong match on top; mismatched year sinks within matched.
			kept = append(kept, scored{r, strength*10 - boolToInt(mismatch)})
		case mismatch:
			// No keyword at all AND wrong year: unrelated → drop.
			dropped++
		default:
			// No keyword but no contradicting year either: keep at the bottom.
			kept = append(kept, scored{r, 0})
		}
	}
	sort.SliceStable(kept, func(i, j int) bool { return kept[i].score > kept[j].score })
	out := make([]cuegateway.Resource, 0, len(kept))
	for _, k := range kept {
		out = append(out, k.r)
	}
	return out, dropped
}

func absInt(n int) int {
	if n < 0 {
		return -n
	}
	return n
}

func boolToInt(b bool) int {
	if b {
		return 1
	}
	return 0
}
