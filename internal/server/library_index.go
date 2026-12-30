package server

import (
	"fmt"
	"net/http"
	"strconv"
	"strings"
	"unicode"

	"meta/internal/cuegateway"
	"meta/internal/pan115"
	"meta/internal/store"
)

// normLibTitle normalizes a title for library matching: keeps only letters
// and digits, lowercased (so "云初令（2026）" and "云初令" normalize cleanly
// when year is matched separately).
func normLibTitle(s string) string {
	return strings.ToLower(strings.Map(func(r rune) rune {
		if unicode.IsLetter(r) || unicode.IsDigit(r) {
			return r
		}
		return -1
	}, s))
}

type libraryIndex struct {
	tmdb    map[string]string // "movie:123" -> label
	titles  map[string]string // norm title -> label
	titleYr map[string]bool   // "norm|year" -> exists
	resIDs  map[int]string    // Cue gateway resource id -> note
	shares  map[string]string // 115 share code -> note
	hashes  map[string]string // magnet hex info hash -> note
}

func libItemLabel(it store.LibItem) string {
	if it.Title != "" {
		return it.Title
	}
	return it.FileName
}

func buildLibraryIndex(st *store.Store) *libraryIndex {
	idx := &libraryIndex{
		tmdb:    map[string]string{},
		titles:  map[string]string{},
		titleYr: map[string]bool{},
		resIDs:  map[int]string{},
		shares:  map[string]string{},
		hashes:  map[string]string{},
	}
	snap := st.Snapshot()
	for _, it := range snap.Library {
		mt := it.MediaType
		if mt != "tv" {
			mt = "movie"
		}
		label := libItemLabel(it)
		if label == "" {
			continue
		}
		if it.TMDBID > 0 {
			idx.tmdb[fmt.Sprintf("%s:%d", mt, it.TMDBID)] = label
		}
		for _, t := range []string{it.Title, it.OriginalTitle} {
			nt := normLibTitle(t)
			if nt == "" {
				continue
			}
			if _, ok := idx.titles[nt]; !ok {
				idx.titles[nt] = label
			}
			if it.Year > 0 {
				idx.titleYr[nt+"|"+strconv.Itoa(it.Year)] = true
			}
		}
		if it.ResourceID > 0 {
			if _, ok := idx.resIDs[it.ResourceID]; !ok {
				idx.resIDs[it.ResourceID] = "已入库：" + label
			}
		}
		if strings.Contains(strings.ToLower(it.ShareLink), "/s/") {
			if code, _ := pan115.ParseShareLink(it.ShareLink, ""); code != "" {
				idx.shares[strings.ToLower(code)] = "已入库：" + label
			}
		}
		if h := magnetInfoHash(it.ShareLink); h != "" {
			idx.hashes[h] = "已入库：" + label
		}
		if h := ed2kHash(it.ShareLink); h != "" {
			idx.hashes["ed2k:"+h] = "已入库：" + label
		}
	}
	// Also flag magnets pushed into 115 cloud download that are still
	// downloading, so the user does not push the exact same magnet twice.
	if recs, err := st.ListTransfers(500); err == nil {
		for _, r := range recs {
			if r.Kind != "offline" || (r.Status != "completed" && r.Status != "downloading") {
				continue
			}
			tag := "已入库：" + r.Title
			if r.Status == "downloading" {
				tag = "云下载任务进行中：" + r.Title
			}
			if h := strings.ToLower(strings.TrimSpace(r.Source)); h != "" {
				if _, ok := idx.hashes[h]; !ok {
					idx.hashes[h] = tag
				}
			}
			if r.ResourceID > 0 {
				if _, ok := idx.resIDs[r.ResourceID]; !ok {
					idx.resIDs[r.ResourceID] = tag
				}
			}
		}
	}
	return idx
}

// matchUnified reports whether a discover/search card corresponds to an item
// already in the library.
func (idx *libraryIndex) matchUnified(it unifiedItem) bool {
	if it.Source == "tmdb" && it.ID > 0 {
		mt := it.MediaType
		if mt != "tv" {
			mt = "movie"
		}
		if idx.tmdb[fmt.Sprintf("%s:%d", mt, it.ID)] != "" {
			return true
		}
	}
	nt := normLibTitle(it.Title)
	if nt == "" || idx.titles[nt] == "" {
		return false
	}
	if it.Year != "" {
		return idx.titleYr[nt+"|"+it.Year]
	}
	return true
}

func (s *Server) annotateUnifiedInLibrary(items []unifiedItem) {
	if len(items) == 0 {
		return
	}
	idx := buildLibraryIndex(s.st)
	for i := range items {
		items[i].InLibrary = idx.matchUnified(items[i])
	}
}

func (s *Server) handleLibraryStatus(w http.ResponseWriter, r *http.Request) {
	idx := buildLibraryIndex(s.st)
	tmdbKeys := make([]string, 0, len(idx.tmdb))
	for k := range idx.tmdb {
		tmdbKeys = append(tmdbKeys, k)
	}
	titles := make([]string, 0, len(idx.titles))
	for k := range idx.titles {
		titles = append(titles, k)
	}
	yrKeys := make([]string, 0, len(idx.titleYr))
	for k := range idx.titleYr {
		yrKeys = append(yrKeys, k)
	}
	writeJSON(w, 200, map[string]any{
		"tmdb": tmdbKeys, "titles": titles, "titleYears": yrKeys,
	})
}

func (s *Server) annotateFindResultInLibrary(res *cuegateway.FindResult, reqTMDBID int, reqMediaType, reqTitle string) {
	if res == nil {
		return
	}
	idx := buildLibraryIndex(s.st)
	mt := reqMediaType
	if mt != "tv" {
		mt = "movie"
	}
	// Resolved share/magnet links cached in resMeta also help exact matching.
	s.resMu.Lock()
	cachedLinks := make(map[int]string, len(s.resMeta))
	for id, m := range s.resMeta {
		if m.Link != "" {
			cachedLinks[id] = m.Link
		}
	}
	s.resMu.Unlock()

	for ci := range res.Candidates {
		c := &res.Candidates[ci]
		m := c.Movie
		candHitLabel := ""
		candMt := m.TMDBMediaType
		if candMt != "tv" {
			candMt = mt
		}
		if tid, err := strconv.Atoi(strings.TrimSpace(m.TMDBID)); err == nil && tid > 0 {
			if lbl := idx.tmdb[fmt.Sprintf("%s:%d", candMt, tid)]; lbl != "" {
				candHitLabel = lbl
			}
		}
		if candHitLabel == "" && reqTMDBID > 0 && strings.TrimSpace(m.TMDBID) == "" &&
			normLibTitle(m.Title) != "" && normLibTitle(m.Title) == normLibTitle(reqTitle) {
			candHitLabel = idx.tmdb[fmt.Sprintf("%s:%d", mt, reqTMDBID)]
		}
		if candHitLabel == "" {
			nt := normLibTitle(m.Title)
			if nt != "" {
				if lbl := idx.titles[nt]; lbl != "" {
					yr := m.Year
					if yr == 0 {
						yr = m.ReleaseYear
					}
					if yr == 0 || idx.titleYr[nt+"|"+strconv.Itoa(yr)] {
						candHitLabel = lbl
					}
				}
			}
		}

		for ri := range c.Resources {
			r := &c.Resources[ri]
			r.InLibrary = false
			r.InLibraryExact = false
			r.InLibraryNote = ""

			note := ""
			if r.ID > 0 {
				if n, ok := idx.resIDs[r.ID]; ok {
					note = n
				}
			}
			links := []string{r.ShareLink}
			if cl := cachedLinks[r.ID]; cl != "" {
				links = append(links, cl)
			}
			if note == "" {
				for _, lk := range links {
					lk = strings.TrimSpace(lk)
					if lk == "" {
						continue
					}
					if strings.Contains(strings.ToLower(lk), "/s/") {
						if code, _ := pan115.ParseShareLink(lk, ""); code != "" {
							if n, ok := idx.shares[strings.ToLower(code)]; ok {
								note = n
								break
							}
						}
					}
					if h := magnetInfoHash(lk); h != "" {
						if n, ok := idx.hashes[h]; ok {
							note = n
							break
						}
					}
					if h := ed2kHash(lk); h != "" {
						if n, ok := idx.hashes["ed2k:"+h]; ok {
							note = n
							break
						}
					}
				}
			}
			if note != "" {
				r.InLibrary = true
				r.InLibraryExact = true
				r.InLibraryNote = note + "。无需重复转存该资源。"
			} else if candHitLabel != "" {
				r.InLibrary = true
				r.InLibraryExact = false
				r.InLibraryNote = "本片已有版本在影视库（" + candHitLabel + "）。多版本会自动合并为一张卡片，转存后可在播放页切换版本。"
			}
		}
	}
}
