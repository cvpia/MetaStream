package server

import (
	"testing"

	"meta/internal/cuegateway"
	"meta/internal/pan115"
	"meta/internal/store"
)

func testSieve() store.Sieve {
	return store.Sieve{Enabled: true, Mode: "block", MovieMinMB: 300, EpisodeMinMB: 60, MinDurationSec: 60}
}

func TestSieveKeywordMatching(t *testing.T) {
	sv := testSieve()
	cases := []struct {
		text string
		want bool
	}{
		{"[预告] 某电影 2026", true},
		{"某电影 官方预告片", true},
		{"Movie.Name.2026.Sample.mkv", true},
		{"Movie.Name.2026.1080p.WEB-DL", false},
		{"Samples.Of.Life.2020.1080p", false}, // "samples" only matches as a whole word
		{"今晚直播间不见不散", true},
		{"Trailer Park Boys S01", true},
		{"某电影 导演访谈", false},
	}
	for _, c := range cases {
		got := sieveKeyword(c.text, sv) != ""
		if got != c.want {
			t.Errorf("sieveKeyword(%q) = %v, want %v", c.text, got, c.want)
		}
	}
	// Custom keyword from settings is honoured too.
	sv.Keywords = []string{"某UP主"}
	if sieveKeyword("某UP主 剪辑版", sv) == "" {
		t.Error("custom keyword not matched")
	}
}

func TestSieveBlockReasonThresholds(t *testing.T) {
	sv := testSieve()
	const mb = int64(1024 * 1024)
	if r := sieveBlockReason("movie.2026.mkv", "", 20*mb, "movie", sv); r == "" {
		t.Error("20MB movie should be blocked")
	}
	if r := sieveBlockReason("movie.2026.mkv", "", 3*1024*mb, "movie", sv); r != "" {
		t.Errorf("3GB movie should pass, got %s", r)
	}
	if r := sieveBlockReason("show.S01E01.mkv", "", 30*mb, "tv", sv); r == "" {
		t.Error("30MB episode should be blocked")
	}
	if r := sieveBlockReason("show.S01E01.mkv", "", 300*mb, "tv", sv); r != "" {
		t.Errorf("300MB episode should pass, got %s", r)
	}
	// Unknown size (0) is never blocked by size alone.
	if r := sieveBlockReason("movie.mkv", "", 0, "movie", sv); r != "" {
		t.Errorf("unknown size should pass, got %s", r)
	}
	// Disabled or mark mode passes everything.
	sv.Enabled = false
	if r := sieveBlockReason("sample.mkv", "", mb, "movie", sv); r != "" {
		t.Errorf("disabled sieve should pass, got %s", r)
	}
	sv = testSieve()
	sv.Mode = "mark"
	if r := sieveBlockReason("sample.mkv", "", mb, "movie", sv); r != "" {
		t.Errorf("mark mode should pass, got %s", r)
	}
}

func TestSieveEntriesAndBlockedSummary(t *testing.T) {
	sv := testSieve()
	const mb = int64(1024 * 1024)
	entries := []pan115.FileEntry{
		{FID: "1", Name: "Movie.2026.1080p.mkv", Size: 4000 * mb},
		{FID: "2", Name: "Movie.2026.广告.mkv", Size: 5 * mb},
		{FID: "3", Name: "x.mkv", Size: 8 * mb},
	}
	kept, dropped := sieveEntries(entries, "movie", sv)
	if len(kept) != 1 || kept[0].FID != "1" {
		t.Fatalf("kept = %+v", kept)
	}
	if len(dropped) != 2 {
		t.Fatalf("dropped = %+v", dropped)
	}
	if summarizeSieveDrops(dropped) == "" {
		t.Fatal("summary empty")
	}
}

func TestFilterFindResultBySieve(t *testing.T) {
	sv := testSieve()
	res := &cuegateway.FindResult{Candidates: []cuegateway.Candidate{{
		Resources: []cuegateway.Resource{
			{ID: 1, Description: "某电影 2026 4K REMUX", FileSize: "60 GB", ShareLink: "https://115.com/s/aaa"},
			{ID: 2, Description: "某电影 预告片", FileSize: "12 MB", ShareLink: "https://115.com/s/bbb"},
			{ID: 3, Description: "某电影 2026 WEB-DL", FileSize: "80 MB", ShareLink: "https://115.com/s/ccc"},
			{ID: 4, Description: "某电影 2026 1080p", FileSize: "4.2 GB", ShareLink: "https://115.com/s/ddd"},
		},
	}}}
	n := (&Server{}).filterFindResultBySieve(res, "movie", sv)
	if n != 2 {
		t.Fatalf("dropped = %d, want 2", n)
	}
	rs := res.Candidates[0].Resources
	if len(rs) != 2 || rs[0].ShareLink != "https://115.com/s/aaa" || rs[1].ShareLink != "https://115.com/s/ddd" {
		t.Fatalf("remaining = %+v", rs)
	}
	// IDs are renumbered densely after filtering.
	if rs[0].ID != 1 || rs[1].ID != 2 {
		t.Fatalf("ids = %d,%d", rs[0].ID, rs[1].ID)
	}
}
