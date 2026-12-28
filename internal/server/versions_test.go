package server

import (
	"testing"
	"time"

	"meta/internal/store"
)

func TestParseVersionTags(t *testing.T) {
	res, format, disc, audio, tags, score := parseVersionTags("Movie.2024.2160p.BluRay.REMUX.HEVC.DTS-HD.MA.TrueHD.Atmos.mkv", "4K 原盘 中字 杜比视界")
	if res != "4K" || format != "MKV" || disc != "原盘" {
		t.Fatalf("unexpected tags: res=%s fmt=%s disc=%s", res, format, disc)
	}
	if audio == "" || len(tags) == 0 || score < 60 {
		t.Fatalf("unexpected audio/tags/score: audio=%s tags=%v score=%d", audio, tags, score)
	}
	res2, format2, _, _, _, score2 := parseVersionTags("Movie.2024.1080p.WEB-DL.x264.AAC.mp4", "")
	if res2 != "1080P" || format2 != "MP4" || score2 >= score {
		t.Fatalf("4K remux should outrank 1080p web: %d vs %d", score, score2)
	}
}

func TestBuildLibraryCardsMergesMovieVersions(t *testing.T) {
	now := time.Now()
	lib := []store.LibItem{
		{ID: "1", Title: "沙丘2", MediaType: "movie", TMDBID: 693134, Year: 2024, FileName: "Dune.Part.Two.2024.1080p.WEB-DL.AAC.mp4", Size: 4_000_000_000, AddedAt: now},
		{ID: "2", Title: "沙丘2", MediaType: "movie", TMDBID: 693134, Year: 2024, FileName: "Dune.Part.Two.2024.2160p.BluRay.TrueHD.Atmos.mkv", Size: 60_000_000_000, Poster: "/p.jpg", AddedAt: now},
		{ID: "3", Title: "沙丘2", MediaType: "movie", TMDBID: 693134, Year: 2024, FileName: "Dune.Part.Two.2024.BluRay.ISO.iso", Size: 90_000_000_000, AddedAt: now},
		{ID: "4", Title: "另一部", MediaType: "movie", TMDBID: 999, Year: 2023, FileName: "Other.2023.1080p.mkv", Size: 2_000_000_000, AddedAt: now},
	}
	cards := buildLibraryCards(lib)
	if len(cards) != 2 {
		t.Fatalf("expected 2 cards (merged movie + other), got %d", len(cards))
	}
	var merged *libCard
	for i := range cards {
		if cards[i].VersionCount == 3 {
			merged = &cards[i]
		}
	}
	if merged == nil {
		t.Fatalf("expected a card with 3 versions, got %+v", cards)
	}
	if merged.ID != "2" && merged.ID != "3" {
		t.Fatalf("expected best version as representative, got %s", merged.ID)
	}
	if merged.Poster != "/p.jpg" || len(merged.VersionIDs) != 3 || len(merged.Versions) != 3 {
		t.Fatalf("metadata/versions not aggregated: %+v", merged)
	}
}
