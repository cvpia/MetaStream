package server

import (
	"path/filepath"
	"testing"

	"meta/internal/cuegateway"
	"meta/internal/store"
)

func TestLibraryIndexMatchingAndFindAnnotate(t *testing.T) {
	st, err := store.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()

	err = st.UpsertLibrary(store.LibItem{
		ID: "f1", Title: "泥面人", MediaType: "movie", TMDBID: 1400940, Year: 2026,
		ResourceID: 101, ShareLink: "https://115.com/s/swtestcode1-pwd",
	})
	if err != nil {
		t.Fatal(err)
	}
	if err := st.UpsertLibrary(store.LibItem{
		ID: "f2", Title: "重生2", MediaType: "movie", Year: 2026,
		ResourceID: 1, ShareLink: "magnet:?xt=urn:btih:3c39d5747ad45b0a78159264362f0c3239cb03a5",
	}); err != nil {
		t.Fatal(err)
	}
	hash := "0123456789abcdef0123456789abcdef01234567"
	if err := st.RecordTransfer(&store.TransferRecord{
		Kind: "offline", Title: "磁力下载中片", Status: "downloading", Source: hash, ResourceID: 202,
	}); err != nil {
		t.Fatal(err)
	}

	s := &Server{st: st}
	idx := buildLibraryIndex(st)

	if !idx.matchUnified(unifiedItem{Source: "tmdb", MediaType: "movie", ID: 1400940, Title: "泥面人", Year: "2026"}) {
		t.Fatal("expected tmdb match")
	}
	if idx.matchUnified(unifiedItem{Source: "tmdb", MediaType: "tv", ID: 1400940}) {
		t.Fatal("tv should not match movie tmdb key")
	}
	if !idx.matchUnified(unifiedItem{Source: "douban", MediaType: "movie", Title: "泥面人", Year: "2026"}) {
		t.Fatal("expected title+year match")
	}
	if idx.matchUnified(unifiedItem{Source: "douban", MediaType: "movie", Title: "泥面人", Year: "1994"}) {
		t.Fatal("same title with different year should not match when year differs")
	}

	res := &cuegateway.FindResult{
		Candidates: []cuegateway.Candidate{
			{
				Movie: cuegateway.Movie{Title: "泥面人", TMDBID: "1400940", ReleaseYear: 2026},
				Resources: []cuegateway.Resource{
					{ID: 101},
					{ID: 999, ShareLink: "https://115cdn.com/s/swtestcode1?password=pwd"},
					{ID: 998, ShareLink: "magnet:?xt=urn:btih:" + hash},
					{ID: 997, ShareLink: "https://115.com/s/swanother99"},
				},
			},
			{
				Movie: cuegateway.Movie{Title: "完全无关影片", TMDBID: "777"},
				Resources: []cuegateway.Resource{
					{ID: 996, ShareLink: "https://115.com/s/swunrelated1"},
				},
			},
			{
				// 资源 ID 复用 1（与影视库里「重生2」的旧 ResourceID 相同），
				// 但分享链接不同：绝不能因为序号碰撞误判为已入库。
				Movie: cuegateway.Movie{Title: "有翡", TMDBID: "555"},
				Resources: []cuegateway.Resource{
					{ID: 1, ShareLink: "https://115cdn.com/s/sww4j5m3wrb?password=z970", ExtractionCode: "z970"},
				},
			},
		},
	}
	s.annotateFindResultInLibrary(res, 1400940, "movie", "泥面人")
	got := res.Candidates[0].Resources
	if !got[0].InLibrary || got[0].InLibraryExact {
		t.Fatalf("resource without link should only be movie-level match: %+v", got[0])
	}
	if !got[1].InLibrary || !got[1].InLibraryExact {
		t.Fatalf("same share code should be exact match: %+v", got[1])
	}
	if !got[2].InLibrary || !got[2].InLibraryExact {
		t.Fatalf("downloading magnet hash should be flagged: %+v", got[2])
	}
	if !got[3].InLibrary || got[3].InLibraryExact {
		t.Fatalf("same movie different link should be movie-level match: %+v", got[3])
	}
	if res.Candidates[1].Resources[0].InLibrary {
		t.Fatalf("unrelated resource must not be marked: %+v", res.Candidates[1].Resources[0])
	}
	if r := res.Candidates[2].Resources[0]; r.InLibrary || r.InLibraryExact || r.InLibraryNote != "" {
		t.Fatalf("renumbered resource id collision must not mark in-library: %+v", r)
	}
}

func TestNormLibTitle(t *testing.T) {
	if normLibTitle("云初令（2026）") != "云初令2026" {
		t.Fatalf("unexpected norm: %s", normLibTitle("云初令（2026）"))
	}
	if normLibTitle("Possible Love!") != "possiblelove" {
		t.Fatalf("unexpected norm en: %s", normLibTitle("Possible Love!"))
	}
}
