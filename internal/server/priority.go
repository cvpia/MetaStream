package server

import (
	"regexp"
	"sort"
	"strconv"
	"strings"

	"meta/internal/jying"
	"meta/internal/store"
)

var reED2KHash = regexp.MustCompile(`(?i)ed2k://\|file\|[^|]*\|\d+\|([0-9a-f]{32})\|`)

// ed2kHash extracts the 32-hex eD2k file hash for deduplication.
func ed2kHash(link string) string {
	if m := reED2KHash.FindStringSubmatch(link); len(m) == 2 {
		return strings.ToLower(m[1])
	}
	return ""
}

func firstNonEmpty(vals ...string) string {
	for _, v := range vals {
		if s := strings.TrimSpace(v); s != "" {
			return s
		}
	}
	return ""
}

func linkKind(link string) string {
	l := strings.ToLower(strings.TrimSpace(link))
	switch {
	case strings.HasPrefix(l, "magnet:"):
		return "magnet"
	case strings.HasPrefix(l, "ed2k://"):
		return "ed2k"
	default:
		return "115"
	}
}

func resKind(r jying.Resource) string {
	switch {
	case r.IsMagnet():
		return "magnet"
	case r.IsED2K():
		return "ed2k"
	default:
		return "115"
	}
}

func resolutionRank(s string) int {
	switch strings.ToUpper(strings.TrimSpace(s)) {
	case "4K", "2160P":
		return 4
	case "1080P":
		return 3
	case "720P":
		return 2
	default:
		return 1
	}
}

func matchesPref(val, pref string) bool {
	pref = strings.ToLower(strings.TrimSpace(pref))
	val = strings.ToLower(strings.TrimSpace(val))
	if pref == "" || pref == "any" {
		return true
	}
	switch pref {
	case "2160p", "4k":
		return val == "4k" || val == "2160p"
	case "1080p":
		return val == "1080p"
	case "720p":
		return val == "720p"
	case "原盘":
		return val == "原盘" || val == "iso"
	case "remux":
		return val == "remux" || val == "原盘"
	case "web":
		return val == "web"
	case "dd+":
		return strings.Contains(val, "dd+") || strings.Contains(val, "eac3") || strings.Contains(val, "ddp")
	default:
		return strings.Contains(val, pref)
	}
}

// scoreResource applies the user's priority preferences to a resource.
// A negative score means the resource does not satisfy hard constraints.
func scoreResource(r jying.Resource, pref store.AutoPriority, kind string) int {
	wantKind := kind
	if wantKind == "" {
		wantKind = pref.Kind
	}
	actual := resKind(r)
	if wantKind != "" && wantKind != "any" {
		if wantKind == "cloud" {
			if !r.IsCloudDownload() {
				return -1
			}
		} else if actual != wantKind {
			return -1
		}
	}
	p := r.Priority
	if p == nil {
		p = jying.DetectPriority(r.Description + " " + r.ResourceDesc + " " + r.ShareLink)
	}
	score := p.Score
	if pref.Enabled {
		if pref.MinResolution != "" && pref.MinResolution != "any" && resolutionRank(p.Resolution) < resolutionRank(pref.MinResolution) {
			return -1
		}
		if matchesPref(p.Resolution, pref.Resolution) {
			score += 45
		}
		if matchesPref(p.Format, pref.Format) {
			score += 20
		}
		if matchesPref(p.Disc, pref.Disc) {
			score += 30
		}
		if matchesPref(p.Audio, pref.Audio) {
			score += 25
		}
		if pref.Prefer115 && r.Is115() {
			score += 15
		}
	}
	if b := jying.ParseFileSize(r.FileSize); b > 0 {
		score += int(minInt64(b/(1024*1024*1024), 120) / 15) // subtle size tiebreak
	}
	return score
}

func minInt64(a, b int64) int64 {
	if a < b {
		return a
	}
	return b
}

// rankResources returns resources sorted by priority score descending.
func rankResources(rs []jying.Resource, pref store.AutoPriority, kind string) []jying.Resource {
	out := append([]jying.Resource(nil), rs...)
	type scored struct {
		r     jying.Resource
		score int
	}
	list := make([]scored, 0, len(out))
	for _, r := range out {
		sc := scoreResource(r, pref, kind)
		if sc < 0 {
			continue
		}
		cp := r
		var pr jying.PriorityInfo
		if r.Priority != nil {
			pr = *r.Priority
		} else {
			pr = *jying.DetectPriority(r.Description + " " + r.ResourceDesc + " " + r.ShareLink)
		}
		pr.Score = sc
		cp.Priority = &pr
		list = append(list, scored{cp, sc})
	}
	sort.SliceStable(list, func(i, j int) bool {
		if list[i].score != list[j].score {
			return list[i].score > list[j].score
		}
		return list[i].r.ID < list[j].r.ID
	})
	res := make([]jying.Resource, 0, len(list))
	for _, it := range list {
		res = append(res, it.r)
	}
	return res
}

// sortedResourceLabel builds a concise label for logs.
func sortedResourceLabel(r jying.Resource) string {
	p := r.Priority
	if p == nil {
		return strconv.Itoa(r.ID)
	}
	return strconv.Itoa(r.ID) + " [" + strings.Join([]string{p.Resolution, p.Disc, p.Format, p.Audio}, "/") + "]"
}
