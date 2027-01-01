package server

import (
	"context"
	"fmt"
	"strings"

	"meta/internal/cuegateway"
	"meta/internal/pan115"
	"meta/internal/store"
)

// Content sieve (内容筛选): keeps ads, trailers and tiny sample videos out of
// the user's 115 pan and library. It works at four layers:
//
//	L1 candidates  – dropped before transfer (keyword + size in resource list)
//	L2 files       – dropped after the 115 listing, before import / after receive
//	L3 package     – everything rejected ⇒ report failure, clean up, never import
//	L4 post-probe  – a fresh import whose probed duration is ad-length is removed
//
// All thresholds live in Config.Sieve and are editable in Settings.

// sieveBuiltinKeywords match titles, share descriptions and file names.
// Chinese keywords use substring match; ASCII keywords require word
// boundaries so "sample" does not fire inside unrelated words.
var sieveBuiltinKeywords = []string{
	"预告", "预告片", "花絮", "广告", "彩蛋", "混剪", "解说", "抖音", "快手", "短视频",
	"宣传片", "采访", "幕后", "抢先看", "直播回放", "直播间", "试看", "样片", "推广",
	"sample", "trailer", "teaser", "promo",
	"interview", "featurette", "bloopers", "making of", "behind the scenes", "preview",
}

// sieveDrop is a rejected file together with the reason recorded in logs.
type sieveDrop struct {
	pan115.FileEntry
	Reason string
}

// sieveBlockedError marks a whole package (share / torrent) as ads so the
// caller fails the transfer instead of importing an empty library item.
type sieveBlockedError struct {
	Total  int
	Reason string
}

func (e *sieveBlockedError) Error() string {
	return "内容筛选拦截：" + e.Reason
}

func sieveTypeLabel(mediaType string) string {
	if mediaType == "tv" {
		return "剧集"
	}
	return "电影"
}

func sieveMinMB(sv store.Sieve, mediaType string) int64 {
	if mediaType == "tv" {
		return int64(sv.EpisodeMinMB)
	}
	return int64(sv.MovieMinMB)
}

func asciiAlnum(c byte) bool {
	return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
}

func isASCIIWord(s string) bool {
	if s == "" {
		return false
	}
	for i := 0; i < len(s); i++ {
		if !asciiAlnum(s[i]) && s[i] != ' ' {
			return false
		}
	}
	return true
}

// keywordHit reports whether kw occurs in the lower-cased text. ASCII keywords
// must sit on word boundaries (spaces/punctuation allowed inside phrases).
func keywordHit(textLower, kwLower string) bool {
	if kwLower == "" {
		return false
	}
	if !isASCIIWord(kwLower) {
		return strings.Contains(textLower, kwLower)
	}
	from := 0
	for {
		i := strings.Index(textLower[from:], kwLower)
		if i < 0 {
			return false
		}
		start := from + i
		end := start + len(kwLower)
		okL := start == 0 || !asciiAlnum(textLower[start-1])
		okR := end >= len(textLower) || !asciiAlnum(textLower[end])
		if okL && okR {
			return true
		}
		from = start + 1
	}
}

// sieveKeyword returns the first blacklisted keyword found in text, or "".
func sieveKeyword(text string, sv store.Sieve) string {
	lower := strings.ToLower(text)
	for _, kw := range sieveBuiltinKeywords {
		if keywordHit(lower, strings.ToLower(strings.TrimSpace(kw))) {
			return strings.TrimSpace(kw)
		}
	}
	for _, kw := range sv.Keywords {
		kw = strings.TrimSpace(kw)
		if kw != "" && keywordHit(lower, strings.ToLower(kw)) {
			return kw
		}
	}
	return ""
}

// sieveBlockReason decides whether one candidate (name/desc/size) looks like an
// ad, trailer or sample that must not reach the user's 115 pan.
func sieveBlockReason(name, desc string, size int64, mediaType string, sv store.Sieve) string {
	if !sv.Enabled || sv.Mode == "mark" {
		return ""
	}
	text := strings.TrimSpace(name + " " + desc)
	if kw := sieveKeyword(text, sv); kw != "" {
		return fmt.Sprintf("名称含广告/预告关键词「%s」", kw)
	}
	minMB := sieveMinMB(sv, mediaType)
	if size > 0 && minMB > 0 && size < minMB*1024*1024 {
		return fmt.Sprintf("体积仅 %.1f MB，低于%s阈值 %d MB", float64(size)/(1024*1024), sieveTypeLabel(mediaType), minMB)
	}
	return ""
}

// sieveResourceBlocked classifies one search candidate before it is shown to
// the user, so ads never even appear in the resource list.
func sieveResourceBlocked(r cuegateway.Resource, mediaType string, sv store.Sieve) string {
	text := strings.TrimSpace(r.Description + " " + r.ResourceDesc)
	return sieveBlockReason(text, "", cuegateway.ParseFileSize(r.FileSize), mediaType, sv)
}

// filterFindResultBySieve drops blocked candidates from every candidate group
// and renumbers the remaining resources. Returns the number of dropped items.
func (s *Server) filterFindResultBySieve(res *cuegateway.FindResult, mediaType string, sv store.Sieve) int {
	if res == nil || !sv.Enabled || sv.Mode == "mark" {
		return 0
	}
	dropped := 0
	for ci := range res.Candidates {
		c := &res.Candidates[ci]
		mt := mediaType
		if mt == "" {
			mt = c.Movie.TMDBMediaType
		}
		kept := make([]cuegateway.Resource, 0, len(c.Resources))
		for _, r := range c.Resources {
			if sieveResourceBlocked(r, mt, sv) != "" {
				dropped++
				continue
			}
			kept = append(kept, r)
		}
		c.Resources = kept
	}
	if dropped > 0 {
		renumberResources(res)
	}
	return dropped
}

// sieveEntries splits listed files into kept and dropped (ad / tiny) groups.
func sieveEntries(entries []pan115.FileEntry, mediaType string, sv store.Sieve) (kept []pan115.FileEntry, dropped []sieveDrop) {
	kept = make([]pan115.FileEntry, 0, len(entries))
	for _, e := range entries {
		if reason := sieveBlockReason(e.Name, "", e.Size, mediaType, sv); reason != "" {
			dropped = append(dropped, sieveDrop{FileEntry: e, Reason: reason})
			continue
		}
		kept = append(kept, e)
	}
	return kept, dropped
}

// summarizeSieveDrops builds a concise reason for logs / user-facing errors.
func summarizeSieveDrops(dropped []sieveDrop) string {
	if len(dropped) == 0 {
		return ""
	}
	first := dropped[0]
	if len(dropped) == 1 {
		return fmt.Sprintf("《%s》%s", first.Name, first.Reason)
	}
	return fmt.Sprintf("共 %d 个文件均为广告/小体积视频，例如《%s》%s", len(dropped), first.Name, first.Reason)
}

// deleteSieveDropped removes rejected files from the user's 115 pan (to the
// 115 recycle bin, recoverable). Failures are logged but never fatal.
func (s *Server) deleteSieveDropped(ctx context.Context, client *pan115.Client, fallbackCID string, dropped []sieveDrop) {
	byCID := map[string][]string{}
	for _, d := range dropped {
		cid := firstNonEmpty(d.CID, fallbackCID)
		if cid == "" || d.FID == "" {
			continue
		}
		byCID[cid] = append(byCID[cid], d.FID)
	}
	for cid, fids := range byCID {
		if err := client.DeleteFiles(ctx, cid, fids); err != nil {
			s.log().Warn("sieve", "清理 115 中的广告文件失败（可在网盘手动删除）", map[string]any{
				"cid": cid, "count": len(fids), "error": err.Error(),
			})
			continue
		}
		s.log().Info("sieve", "已把拦截的广告/小视频移入 115 回收站", map[string]any{"count": len(fids)})
	}
}

// sieveLibrarySweep implements L4: library items whose probed duration is
// ad-length and whose size is below the threshold are removed from the library
// (the file in 115 is left alone). Runs from the periodic janitor.
func (s *Server) sieveLibrarySweep() {
	sv := s.cfg().Sieve
	if !sv.Enabled || sv.Mode == "mark" || sv.MinDurationSec <= 0 {
		return
	}
	for _, it := range s.st.LibraryShallow() {
		if it.Duration <= 0 || it.Duration > float64(sv.MinDurationSec) {
			continue
		}
		minMB := sieveMinMB(sv, it.MediaType)
		if minMB <= 0 || it.Size >= minMB*1024*1024 {
			continue
		}
		if err := s.st.RemoveItem(it.ID); err != nil {
			continue
		}
		s.purgeItemCaches(it.ID)
		s.log().Info("sieve", "已从影视库清理疑似广告的短视频", map[string]any{
			"title": it.Title, "file": it.FileName, "durationSec": it.Duration, "sizeMB": float64(it.Size) / (1024 * 1024),
		})
	}
}
