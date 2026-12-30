package server

import (
	"context"
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"

	"meta/internal/pan115"
	"meta/internal/store"
)

func TestShareTitleVersionAlignment(t *testing.T) {
	target := sharePickTarget{Title: "蜘蛛侠", OriginalTitle: "Spider-Man", Year: 2002, MediaType: "movie"}

	cases := []struct {
		name string
		ok   bool
	}{
		{"Spider-Man.2002.2160p.UHD.BluRay.REMUX.DV.HDR.HEVC.Atmos.mkv", true},
		{"蜘蛛侠.2002.1080p.BluRay.x264.mkv", true},
		{"蜘蛛侠.2017.2160p.4K.mkv", false},
		{"蜘蛛侠.2023.2160p.mkv", false},
		{"蜘蛛侠：英雄归来.2017.1080p.mkv", false},
		{"Spider-Man.Homecoming.2017.1080p.mkv", false},
		{"蜘蛛侠.2002.预告片.mkv", false},
		{"蜘蛛侠.2002.花絮.mkv", false},
		{"4K电影合集", false},
		{"漫威电影合集", false},
	}
	for _, tc := range cases {
		_, _, ok := shareEntryMatches(tc.name, "", target)
		if ok != tc.ok {
			t.Errorf("match(%q) = %v, want %v", tc.name, ok, tc.ok)
		}
	}

	// Parent folder of a specific work constrains the year.
	if _, _, ok := shareEntryMatches("Spider-Man.2160p.mkv", "蜘蛛侠 (2002)", target); !ok {
		t.Error("expected match inside exact work folder")
	}
	if _, _, ok := shareEntryMatches("Spider-Man.2160p.mkv", "蜘蛛侠 (2017)", target); ok {
		t.Error("year mismatch in exact work folder must be rejected")
	}
	// Generic collection folder must not kill an exact child file.
	if _, _, ok := shareEntryMatches("Spider-Man.2002.2160p.mkv", "4K电影合集", target); !ok {
		t.Error("generic collection folder must not reject exact child")
	}
}

func TestShareVersionPreferenceMKV4K2K(t *testing.T) {
	a := "蜘蛛侠.2002.2160p.4K.BluRay.REMUX.HDR.mkv"
	b := "蜘蛛侠.2002.1440p.2K.WEB-DL.mkv"
	c := "蜘蛛侠.2002.1080p.BluRay.mp4"
	d := "蜘蛛侠.2002.2160p.4K.mp4"
	if !(shareVersionScore(a, 0) > shareVersionScore(b, 0)) {
		t.Fatal("4K MKV should beat 2K MKV")
	}
	if !(shareVersionScore(b, 0) > shareVersionScore(c, 0)) {
		t.Fatal("2K MKV should beat 1080p MP4")
	}
	if !(shareVersionScore(d, 0) > shareVersionScore(c, 0)) {
		t.Fatal("4K MP4 should beat 1080p MP4")
	}
	// MKV priority outweighs resolution: 1080p MKV beats 4K MP4.
	mkv1080 := "蜘蛛侠.2002.1080p.mkv"
	if !(shareVersionScore(mkv1080, 0) > shareVersionScore(d, 0)) {
		t.Fatal("MKV should take priority over MP4")
	}
}

func TestShareEpisodeNonContiguousAndBackfill(t *testing.T) {
	target := sharePickTarget{
		Title: "测试剧集", Year: 2024, MediaType: "tv", Season: 1,
		TotalEpisodes: 50, Covered: map[int]bool{3: true},
	}
	names := []string{
		"测试剧集.S01E01.2160p.mkv",
		"测试剧集.S01E02.1080p.mkv",
		"测试剧集.S01E03.2160p.mkv", // already saved
		"测试剧集.S01E05.1440p.mkv", // gap
		"测试剧集.S01E07.2160p.mkv", // gap
		"测试剧集.S01E05.1080p.mp4", // lower-priority duplicate ep
		"测试剧集.S02E01.2160p.mkv", // wrong season
		"测试剧集.S01E08.预告.mkv",  // excluded
	}
	for _, n := range names {
		_, _, ok := shareEntryMatches(n, "", target)
		if n == "测试剧集.S01E01.2160p.mkv" || n == "测试剧集.S01E02.1080p.mkv" ||
			n == "测试剧集.S01E05.1440p.mkv" || n == "测试剧集.S01E07.2160p.mkv" ||
			n == "测试剧集.S01E05.1080p.mp4" {
			if !ok {
				t.Errorf("expected episode to match: %s", n)
			}
		} else if ok {
			t.Errorf("expected episode to be rejected: %s", n)
		}
	}
}

// mock115Share simulates 115 /share/snap with cid-keyed folder listings.
func mock115Share(t *testing.T, folders map[string][]map[string]any) *pan115.Client {
	t.Helper()
	srv := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/share/snap" {
			w.WriteHeader(404)
			return
		}
		cid := r.URL.Query().Get("cid")
		items := folders[cid]
		if items == nil {
			items = []map[string]any{}
		}
		_ = json.NewEncoder(w).Encode(map[string]any{
			"state": true,
			"data": map[string]any{
				"shareinfo": map[string]any{"share_title": "合集", "share_state": 1, "file_size": 1024},
				"list":      items,
			},
		})
	}))
	t.Cleanup(srv.Close)
	hc := srv.Client()
	tr := hc.Transport.(*http.Transport)
	tr.DialContext = func(ctx context.Context, network, addr string) (net.Conn, error) {
		return (&net.Dialer{}).DialContext(ctx, "tcp", srv.Listener.Addr().String())
	}
	tr.TLSClientConfig.InsecureSkipVerify = true
	c := pan115.New("UID=1; CID=2; SEID=3")
	c.SetHTTPClient(hc)
	return c
}

func TestPickFromShareMovieMultipleVersions(t *testing.T) {
	client := mock115Share(t, map[string][]map[string]any{
		"0": {
			{"fid": "0", "cid": "100", "n": "4K电影合集", "fc": 0},
			{"fid": "0", "cid": "101", "n": "蜘蛛侠 (2002)", "fc": 0},
			{"fid": "0", "cid": "102", "n": "蜘蛛侠 (2017)", "fc": 0},
			{"fid": "f1", "cid": "0", "n": "蜘蛛侠.2002.1080p.mp4", "fc": 1, "s": 2000000000},
		},
		"100": {
			{"fid": "f2", "cid": "0", "n": "Spider-Man.2002.2160p.UHD.BluRay.REMUX.mkv", "fc": 1, "s": 60000000000},
			{"fid": "f3", "cid": "0", "n": "Spider-Man.2002.预告.mkv", "fc": 1, "s": 100000000},
		},
		"102": {
			{"fid": "f4", "cid": "0", "n": "Spider-Man.2017.2160p.mkv", "fc": 1, "s": 50000000000},
		},
	})
	pick, err := pickFromShare(context.Background(), client, "code", "pwd", sharePickTarget{
		Title: "蜘蛛侠", OriginalTitle: "Spider-Man", Year: 2002, MediaType: "movie",
	})
	if err != nil {
		t.Fatal(err)
	}
	if !pick.Matched || len(pick.Items) != 1 || pick.Items[0].FID != "f2" {
		t.Fatalf("expected exact 2002 MKV 4K file f2, got %+v", pick)
	}
}

func TestPickFromShareTVNonContiguousBackfill(t *testing.T) {
	client := mock115Share(t, map[string][]map[string]any{
		"0": {
			{"fid": "0", "cid": "200", "n": "测试剧集 第1季", "fc": 0},
		},
		"200": {
			{"fid": "e1", "cid": "0", "n": "测试剧集.S01E01.2160p.mkv", "fc": 1},
			{"fid": "e2", "cid": "0", "n": "测试剧集.S01E02.1080p.mkv", "fc": 1},
			{"fid": "e3", "cid": "0", "n": "测试剧集.S01E03.2160p.mkv", "fc": 1},
			{"fid": "e5", "cid": "0", "n": "测试剧集.S01E05.2160p.mkv", "fc": 1},
			{"fid": "e5b", "cid": "0", "n": "测试剧集.S01E05.1080p.mp4", "fc": 1},
			{"fid": "e7", "cid": "0", "n": "测试剧集.S01E07.2160p.mkv", "fc": 1},
			{"fid": "e8", "cid": "0", "n": "测试剧集.S01E08.花絮.mkv", "fc": 1},
		},
	})
	target := sharePickTarget{
		Title: "测试剧集", Year: 2024, MediaType: "tv", Season: 1,
		TotalEpisodes: 50, Covered: map[int]bool{1: true, 2: true},
	}
	pick, err := pickFromShare(context.Background(), client, "code", "pwd", target)
	if err != nil {
		t.Fatal(err)
	}
	if !pick.Matched {
		t.Fatalf("expected match: %+v", pick)
	}
	// Only missing episodes 3, 5 (best version), 7 are picked.
	want := []string{"e3", "e5", "e7"}
	if len(pick.Items) != len(want) {
		t.Fatalf("items = %+v, want %v", pick.Items, want)
	}
	for i, id := range want {
		if pick.Items[i].FID != id {
			t.Fatalf("item %d = %s, want %s", i, pick.Items[i].FID, id)
		}
	}
	if strings.Join(intsToStrings(pick.Episodes), ",") != "3,5,7" {
		t.Fatalf("episodes = %v", pick.Episodes)
	}

	prog := (&store.SeriesProgress{TMDBID: 42, Season: 1, Total: 50, Covered: []int{1, 2, 3, 5, 7}})
	miss := prog.Missing()
	if len(miss) != 45 || miss[0] != 4 || miss[1] != 6 {
		t.Fatalf("missing = %v", miss[:minInt(5, len(miss))])
	}
}

func intsToStrings(in []int) []string {
	out := make([]string, len(in))
	for i, v := range in {
		out[i] = strconv.Itoa(v)
	}
	return out
}

func TestPickFromShareNoExactMatchSkips(t *testing.T) {
	client := mock115Share(t, map[string][]map[string]any{
		"0": {
			{"fid": "f1", "cid": "0", "n": "蜘蛛侠.2017.2160p.mkv", "fc": 1},
			{"fid": "f2", "cid": "0", "n": "蜘蛛侠：英雄归来.2017.1080p.mkv", "fc": 1},
		},
	})
	pick, err := pickFromShare(context.Background(), client, "code", "pwd", sharePickTarget{
		Title: "蜘蛛侠", OriginalTitle: "Spider-Man", Year: 2002, MediaType: "movie",
	})
	if err != nil {
		t.Fatal(err)
	}
	if pick.Matched || len(pick.Items) != 0 || pick.Reason == "" {
		t.Fatalf("expected skipped result, got %+v", pick)
	}
}
