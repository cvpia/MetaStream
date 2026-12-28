package server

import (
	"fmt"
	"net/http"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"

	"meta/internal/store"
)

// libVersion describes one physical file of a merged movie card.
type libVersion struct {
	ID         string    `json:"id"`
	FileName   string    `json:"fileName"`
	Size       int64     `json:"size"`
	Resolution string    `json:"resolution,omitempty"`
	Format     string    `json:"format,omitempty"`
	Disc       string    `json:"disc,omitempty"`
	Audio      string    `json:"audio,omitempty"`
	Tags       []string  `json:"tags,omitempty"`
	SourceName string    `json:"sourceName,omitempty"`
	AddedAt    time.Time `json:"addedAt"`
	PlayPos    float64   `json:"playPos,omitempty"`
	Duration   float64   `json:"duration,omitempty"`
	LastPlayed time.Time `json:"lastPlayed,omitempty"`
	STRMPath   string    `json:"strmPath,omitempty"`
	Score      int       `json:"score"`
}

var (
	reRes4K   = regexp.MustCompile(`(?i)(4k|2160p?|uhd)`)
	reRes1080 = regexp.MustCompile(`(?i)(1080p?|1080i|fhd)`)
	reRes720  = regexp.MustCompile(`(?i)(720p?|hd)`)
	reAudio   = regexp.MustCompile(`(?i)(dts[\s-]?hd\s*ma|dts[\s-]?hd|truehd|atmos|dts[\s-]?x|eac3|dd[\s+]?|dolby\s*digital|ac3|flac|lpcm|dts|aac|国语|粤语|中字|双语)`)
	reDisc    = regexp.MustCompile(`(?i)(原盘|bdmv|bluray|blu-ray|蓝光|remux|web-dl|webdl|hdtv|bdrip|dvdrip)`)
	reTags    = regexp.MustCompile(`(?i)(杜比视界|dolby\s*vision|\bdv\b|hdr10\+|hdr|中字|国粤|双语|全景声|imax|3d)`)
)

// parseVersionTags auto-detects resolution, container, disc type, audio and
// extra labels from a filename and resource description, and returns a quality
// score used to sort versions (best version first).
func parseVersionTags(name, desc string) (resolution, format, disc, audio string, tags []string, score int) {
	src := name + " " + desc
	switch {
	case reRes4K.MatchString(src):
		resolution, score = "4K", 40
	case reRes1080.MatchString(src):
		resolution, score = "1080P", 30
	case reRes720.MatchString(src):
		resolution, score = "720P", 20
	default:
		resolution, score = "未知", 5
	}
	ext := strings.ToLower(strings.TrimPrefix(filepath.Ext(strings.TrimSuffix(name, " ")), "."))
	if ext != "" {
		format = strings.ToUpper(ext)
	}
	if reDisc.MatchString(src) {
		d := strings.ToLower(reDisc.FindString(src))
		switch {
		case strings.Contains(d, "原盘") || strings.Contains(d, "bdmv") || strings.Contains(d, "bluray") || strings.Contains(d, "blu-ray") || strings.Contains(d, "蓝光"):
			disc = "原盘"
			score += 18
		case strings.Contains(d, "remux"):
			disc = "REMUX"
			score += 14
		case strings.Contains(d, "web"):
			disc = "WEB"
			score += 6
		case strings.Contains(d, "hdtv"):
			disc = "HDTV"
			score += 3
		default:
			disc = "压制"
		}
	}
	if ext == "iso" {
		disc = "原盘"
		format = "ISO"
		score += 18
	}
	if m := reAudio.FindAllString(src, -1); len(m) > 0 {
		seen := map[string]bool{}
		var auds []string
		for _, a := range m {
			key := strings.ToLower(strings.Join(strings.Fields(a), ""))
			if seen[key] {
				continue
			}
			seen[key] = true
			auds = append(auds, strings.ToUpper(strings.TrimSpace(a)))
		}
		audio = strings.Join(auds[:minInt(2, len(auds))], " / ")
		switch {
		case strings.Contains(strings.ToLower(audio), "atmos") || strings.Contains(strings.ToLower(audio), "truehd") || strings.Contains(strings.ToLower(audio), "dts-hd"):
			score += 12
		case strings.Contains(strings.ToLower(audio), "dts") || strings.Contains(strings.ToLower(audio), "eac3") || strings.Contains(strings.ToLower(audio), "dd"):
			score += 8
		case strings.Contains(strings.ToLower(audio), "flac") || strings.Contains(strings.ToLower(audio), "lpcm"):
			score += 6
		}
	}
	if m := reTags.FindAllString(src, -1); len(m) > 0 {
		seen := map[string]bool{}
		for _, t := range m {
			key := strings.ToLower(strings.TrimSpace(t))
			if seen[key] {
				continue
			}
			seen[key] = true
			tags = append(tags, strings.TrimSpace(t))
			if strings.Contains(key, "杜比视界") || strings.Contains(key, "dolby") || strings.Contains(key, "hdr") {
				score += 4
			}
		}
	}
	if format == "MKV" || format == "MP4" {
		score += 2
	}
	return
}

func versionOf(it store.LibItem) libVersion {
	res, fmtName, disc, audio, tags, score := parseVersionTags(it.FileName, it.SourceName)
	return libVersion{
		ID: it.ID, FileName: it.FileName, Size: it.Size,
		Resolution: res, Format: fmtName, Disc: disc, Audio: audio, Tags: tags,
		SourceName: it.SourceName, AddedAt: it.AddedAt, PlayPos: it.PlayPos,
		Duration: it.Duration, LastPlayed: it.LastPlayed, STRMPath: it.STRMPath,
		Score: score,
	}
}

func findLibByID(items []store.LibItem, id string) *store.LibItem {
	for i := range items {
		if items[i].ID == id {
			return &items[i]
		}
	}
	return nil
}

func versionScoreCmp(a, b libVersion) bool {
	if a.Score != b.Score {
		return a.Score > b.Score
	}
	if a.Size != b.Size {
		return a.Size > b.Size
	}
	return a.AddedAt.After(b.AddedAt)
}

// movieGroupKey identifies all versions of the same movie. TMDB ID is the
// strongest signal; otherwise normalized title + year is used.
func movieGroupKey(it store.LibItem) string {
	if it.MediaType == "tv" {
		return "tv:" + strings.TrimSpace(it.Title)
	}
	if it.TMDBID > 0 {
		return fmt.Sprintf("movie:tmdb:%d", it.TMDBID)
	}
	nt := normLibTitle(it.Title)
	if nt == "" {
		nt = normLibTitle(strings.TrimSuffix(it.FileName, filepath.Ext(it.FileName)))
	}
	if nt == "" {
		return "movie:file:" + it.ID
	}
	if it.Year > 0 {
		return "movie:title:" + nt + "|" + strconv.Itoa(it.Year)
	}
	return "movie:title:" + nt
}

// versionsFor returns all versions of the movie that contains item, sorted by
// quality score. For TV items it returns just the current episode file.
func (s *Server) versionsFor(item *store.LibItem) []libVersion {
	if item == nil {
		return nil
	}
	if item.MediaType == "tv" {
		return []libVersion{versionOf(*item)}
	}
	key := movieGroupKey(*item)
	var out []libVersion
	for _, it := range s.st.Snapshot().Library {
		if it.MediaType != "tv" && movieGroupKey(it) == key {
			out = append(out, versionOf(it))
		}
	}
	sort.SliceStable(out, func(i, j int) bool { return versionScoreCmp(out[i], out[j]) })
	return out
}

func (s *Server) handleLibraryVersions(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	item, _ := s.findItem(id)
	if item == nil {
		writeErr(w, 404, "影视库中不存在该文件")
		return
	}
	versions := s.versionsFor(item)
	writeJSON(w, 200, map[string]any{
		"itemId": id, "groupKey": movieGroupKey(*item), "title": item.Title,
		"versions": versions, "count": len(versions),
	})
}

// mergeExistingMovieVersions enriches metadata across existing version siblings
// so that the logical merge (one card, many versions) shows consistent posters,
// ratings and classifications. It never deletes files or STRM records.
func (s *Server) mergeExistingMovieVersions() (groups, versions, enriched int) {
	snap := s.st.Snapshot()
	byKey := map[string][]int{}
	for i := range snap.Library {
		it := &snap.Library[i]
		if it.MediaType == "tv" {
			continue
		}
		key := movieGroupKey(*it)
		byKey[key] = append(byKey[key], i)
	}
	updates := map[string]func(*store.LibItem){}
	for _, idxs := range byKey {
		if len(idxs) > 1 {
			groups++
			versions += len(idxs)
		}
		var best store.LibItem
		bestIdx, bestRich := -1, -1
		for _, i := range idxs {
			it := snap.Library[i]
			rich := 0
			if it.TMDBID > 0 { rich += 4 }
			if it.Poster != "" { rich += 3 }
			if it.Backdrop != "" { rich += 2 }
			if it.Overview != "" { rich += 2 }
			if it.Year > 0 { rich += 2 }
			if len(it.GenreIDs) > 0 || len(it.Genres) > 0 { rich += 2 }
			if it.Vote > 0 { rich += 1 }
			if rich > bestRich {
				best, bestIdx, bestRich = it, i, rich
			}
		}
		if bestIdx < 0 {
			continue
		}
		for _, i := range idxs {
			it := snap.Library[i]
			if it.ID == snap.Library[bestIdx].ID {
				continue
			}
			changed := false
			fill := func(dst *string, src string) {
				if *dst == "" && src != "" { *dst = src; changed = true }
			}
			fillInt := func(dst *int, src int) {
				if *dst == 0 && src != 0 { *dst = src; changed = true }
			}
			fillFloat := func(dst *float64, src float64) {
				if *dst == 0 && src != 0 { *dst = src; changed = true }
			}
			fillSliceInt := func(dst *[]int, src []int) {
				if len(*dst) == 0 && len(src) > 0 { *dst = append([]int(nil), src...); changed = true }
			}
			fillSliceStr := func(dst *[]string, src []string) {
				if len(*dst) == 0 && len(src) > 0 { *dst = append([]string(nil), src...); changed = true }
			}
			fill(&it.Title, best.Title)
			fill(&it.Poster, best.Poster)
			fill(&it.Backdrop, best.Backdrop)
			fill(&it.OriginalTitle, best.OriginalTitle)
			fill(&it.Overview, best.Overview)
			fill(&it.ReleaseDate, best.ReleaseDate)
			fill(&it.Category, best.Category)
			fill(&it.PanDir, best.PanDir)
			fill(&it.OriginalLanguage, best.OriginalLanguage)
			fillInt(&it.TMDBID, best.TMDBID)
			fillInt(&it.Year, best.Year)
			fillInt(&it.Runtime, best.Runtime)
			fillInt(&it.VoteCount, best.VoteCount)
			fillFloat(&it.Vote, best.Vote)
			fillFloat(&it.Popularity, best.Popularity)
			fillSliceInt(&it.GenreIDs, best.GenreIDs)
			fillSliceStr(&it.Genres, best.Genres)
			fillSliceStr(&it.Countries, best.Countries)
			fillSliceStr(&it.OriginCountry, best.OriginCountry)
			if changed {
				cp := it
				updates[cp.ID] = func(dst *store.LibItem) { *dst = cp }
				enriched++
			}
		}
	}
	if len(updates) > 0 {
		_ = s.st.Update(func(d *store.Data) {
			for i := range d.Library {
				if fn, ok := updates[d.Library[i].ID]; ok {
					old := d.Library[i]
					fn(&d.Library[i])
					// preserve playback progress
					d.Library[i].LastPlayed = old.LastPlayed
					d.Library[i].PlayPos = old.PlayPos
					d.Library[i].Duration = old.Duration
				}
			}
		})
	}
	return
}

func (s *Server) handleMergeVersions(w http.ResponseWriter, r *http.Request) {
	groups, versions, enriched := s.mergeExistingMovieVersions()
	s.log().Info("library", "已合并电影多版本元数据", map[string]any{
		"groups": groups, "versions": versions, "enriched": enriched, "requestId": requestIDFrom(r),
	})
	writeJSON(w, 200, map[string]any{
		"ok": true, "mergedGroups": groups, "versionFiles": versions, "enriched": enriched,
		"message": fmt.Sprintf("已将 %d 个版本归入 %d 部电影，补全 %d 条元数据；影视库展示为单卡片，播放页可切换版本", versions, groups, enriched),
	})
}
