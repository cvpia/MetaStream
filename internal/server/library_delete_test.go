package server

import (
	"testing"

	"meta/internal/store"
)

func TestTitleFolderNameMatches(t *testing.T) {
	cases := []struct {
		name string
		base string
		want bool
	}{
		{"泥面人", "泥面人", true},
		{"泥面人 (2026)", "泥面人", true},
		{"泥面人 (20261)", "泥面人", false},
		{"泥面人2 (2026)", "泥面人", false},
		{"泥面人 番外", "泥面人", false},
		{"", "泥面人", false},
	}
	for _, c := range cases {
		if got := titleFolderNameMatches(c.name, c.base); got != c.want {
			t.Errorf("titleFolderNameMatches(%q,%q)=%v want %v", c.name, c.base, got, c.want)
		}
	}
}

func TestClusterDeleteTargets(t *testing.T) {
	items := []store.LibItem{
		{ID: "e1", Title: "云初令", MediaType: "tv", Year: 2026, FileName: "S01E01.mkv"},
		{ID: "m1", Title: "泥面人", MediaType: "movie", Year: 2026, FileName: "a.mkv"},
		{ID: "e2", Title: "云初令", MediaType: "tv", Year: 2026, FileName: "S01E02.mkv"},
		{ID: "m2", Title: "泥面人", MediaType: "movie", Year: 2026, FileName: "b.mkv", PanDir: "/MetaStream/电影/外语电影/泥面人 (2026)"},
		{ID: "m3", Title: "泥面人", MediaType: "movie", Year: 2026, FileName: "c.mkv", PanDir: "/MetaStream/电影/外语电影/泥面人 (2026)/"},
	}
	groups := clusterDeleteTargets(items)
	if len(groups) != 2 {
		t.Fatalf("expected 2 groups, got %d: %v", len(groups), groups)
	}
	seen := map[string]int{}
	for _, g := range groups {
		for _, idx := range g {
			seen[items[idx].ID] = len(g)
		}
	}
	for _, id := range []string{"e1", "e2"} {
		if seen[id] != 2 {
			t.Errorf("expected %s in 2-item TV group, got group size %d", id, seen[id])
		}
	}
	for _, id := range []string{"m1", "m2", "m3"} {
		if seen[id] != 3 {
			t.Errorf("expected %s in 3-item movie group, got group size %d", id, seen[id])
		}
	}
	if !deleteTargetsOverlap(items[0], items[2]) {
		t.Error("same TV title should overlap")
	}
	if deleteTargetsOverlap(items[0], items[1]) {
		t.Error("different titles should not overlap")
	}
	if deleteTargetsOverlap(
		store.LibItem{Title: "A", MediaType: "movie", Year: 2020},
		store.LibItem{Title: "A", MediaType: "movie", Year: 2021},
	) {
		t.Error("different years should not overlap")
	}
}

func TestSplitPanPath(t *testing.T) {
	got := splitPanPath(" /MetaStream//电影/ 外语电影 /片名/ ")
	want := []string{"MetaStream", "电影", "外语电影", "片名"}
	if len(got) != len(want) {
		t.Fatalf("got %v want %v", got, want)
	}
	for i := range want {
		if got[i] != want[i] {
			t.Fatalf("got %v want %v", got, want)
		}
	}
}
