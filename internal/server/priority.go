package server

import (
	"regexp"
	"sort"
	"strconv"
	"strings"

	"meta/internal/cuegateway"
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

func resKind(r cuegateway.Resource) string {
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
func scoreResource(r cuegateway.Resource, pref store.AutoPriority, kind string) int {
	return scoreResourceMode(r, pref, kind, false)
}

// scoreResourceMode is scoreResource with an optional relax flag. When relax is
// true the hard filters (link kind / minimum resolution) are skipped so other
// available resources can still be chosen, while the soft preference bonuses
// keep working as ordering hints.
func scoreResourceMode(r cuegateway.Resource, pref store.AutoPriority, kind string, relax bool) int {
	wantKind := kind
	if wantKind == "" {
		wantKind = pref.Kind
	}
	actual := resKind(r)
	if !relax && wantKind != "" && wantKind != "any" {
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
		p = cuegateway.DetectPriority(r.Description + " " + r.ResourceDesc + " " + r.ShareLink)
	}
	score := p.Score
	if pref.Enabled {
		if !relax && pref.MinResolution != "" && pref.MinResolution != "any" && resolutionRank(p.Resolution) < resolutionRank(pref.MinResolution) {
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
	if b := cuegateway.ParseFileSize(r.FileSize); b > 0 {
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
func rankResources(rs []cuegateway.Resource, pref store.AutoPriority, kind string) []cuegateway.Resource {
	return rankResourcesMode(rs, pref, kind, false)
}

// rankResourcesRelaxed ignores the hard priority filters (link kind / minimum
// resolution) and ranks every resource by its preference score, so a title
// with only lower-priority resources is still saved instead of skipped.
func rankResourcesRelaxed(rs []cuegateway.Resource, pref store.AutoPriority, kind string) []cuegateway.Resource {
	return rankResourcesMode(rs, pref, kind, true)
}

func rankResourcesMode(rs []cuegateway.Resource, pref store.AutoPriority, kind string, relax bool) []cuegateway.Resource {
	out := append([]cuegateway.Resource(nil), rs...)
	type scored struct {
		r     cuegateway.Resource
		score int
	}
	list := make([]scored, 0, len(out))
	for _, r := range out {
		sc := scoreResourceMode(r, pref, kind, relax)
		if sc < 0 {
			continue
		}
		cp := r
		var pr cuegateway.PriorityInfo
		if r.Priority != nil {
			pr = *r.Priority
		} else {
			pr = *cuegateway.DetectPriority(r.Description + " " + r.ResourceDesc + " " + r.ShareLink)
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
	res := make([]cuegateway.Resource, 0, len(list))
	for _, it := range list {
		res = append(res, it.r)
	}
	return res
}

// sortedResourceLabel builds a concise label for logs.
func sortedResourceLabel(r cuegateway.Resource) string {
	p := r.Priority
	if p == nil {
		return strconv.Itoa(r.ID)
	}
	return strconv.Itoa(r.ID) + " [" + strings.Join([]string{p.Resolution, p.Disc, p.Format, p.Audio}, "/") + "]"
}
