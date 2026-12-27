package server

import (
	"archive/zip"
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"meta/internal/store"
)

func newTestServer(t *testing.T, jyURL string) *Server {
	t.Helper()
	st, err := store.Open(t.TempDir() + "/config.json")
	if err != nil {
		t.Fatalf("open store: %v", err)
	}
	t.Cleanup(func() { _ = st.Close() })
	_ = st.Update(func(d *store.Data) {
		d.Config.JYing.BaseURL = jyURL
		d.Config.JYing.Token = "tok-test"
		d.Config.JYing.CSRF = "csrf-test"
	})
	return New(st)
}

func TestLazyResourceResolutionAntiFengKong(t *testing.T) {
	var searchHits, resHits, accessHits atomic.Int32
	mux := http.NewServeMux()
	mux.HandleFunc("/api/app/movies/", func(w http.ResponseWriter, r *http.Request) {
		searchHits.Add(1)
		_, _ = w.Write([]byte(`{"status":"success","data":{"page":1,"has_more":false,"results":[
			{"id":11,"title":"测试影片","tmdb_id":"246412","movie_type":"movie","release_year":2025,"netdisk_count":2}
		]}}`))
	})
	mux.HandleFunc("/api/app/movie/11/resources/", func(w http.ResponseWriter, r *http.Request) {
		resHits.Add(1)
		_, _ = w.Write([]byte(`{"status":"success","data":{"movie_id":11,"resources":[
			{"id":101,"resource_type":"115","share_link":"","access_ticket":"t1","description":"115 分享一"},
			{"id":102,"resource_type":"115","share_link":"https://115.com/s/preexposed","access_ticket":"t2","description":"预公开 115"},
			{"id":105,"resource_type":"magnet","resource_type_display":"磁力","share_link":"","access_ticket":"t4","description":"磁力 4K"},
			{"id":106,"resource_type":"magnet","resource_type_display":"磁力","share_link":"magnet:?xt=urn:btih:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","access_ticket":"t5","description":"公开磁力"},
			{"id":104,"resource_type":"quark","share_link":"https://pan.quark.cn/s/abc","description":"夸克"}
		]}}`))
	})
	mux.HandleFunc("/api/app/resource/101/access/", func(w http.ResponseWriter, r *http.Request) {
		accessHits.Add(1)
		timeSleep(60) // slow response: concurrent callers must join single-flight
		_, _ = w.Write([]byte(`{"status":"success","target":"https://115.com/s/sw123?password=abcd"}`))
	})
	mux.HandleFunc("/api/app/resource/105/access/", func(w http.ResponseWriter, r *http.Request) {
		accessHits.Add(1)
		_, _ = w.Write([]byte(`{"status":"success","target":"magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"}`))
	})
	jysrv := httptest.NewServer(mux)
	defer jysrv.Close()

	s := newTestServer(t, jysrv.URL)

	// 1) Find lists 115 + magnet, and makes ZERO Access requests.
	body := strings.NewReader(`{"title":"测试影片","year":2025,"tmdbId":246412,"mediaType":"movie"}`)
	rr := httptest.NewRecorder()
	s.handleFindResources(rr, httptest.NewRequest(http.MethodPost, "/api/resources/find", body))
	if rr.Code != 200 {
		t.Fatalf("find status=%d body=%s", rr.Code, rr.Body.String())
	}
	if accessHits.Load() != 0 || searchHits.Load() != 1 || resHits.Load() != 1 {
		t.Fatalf("find budget wrong: search=%d res=%d access=%d", searchHits.Load(), resHits.Load(), accessHits.Load())
	}
	var found struct {
		Candidates []struct {
			Total115    int `json:"total115"`
			TotalMagnet int `json:"totalMagnet"`
			Resources   []struct {
				ID int `json:"id"`
			} `json:"resources"`
		} `json:"candidates"`
	}
	if err := json.Unmarshal(rr.Body.Bytes(), &found); err != nil {
		t.Fatalf("decode find: %v", err)
	}
	if len(found.Candidates) == 0 || found.Candidates[0].Total115 != 2 || found.Candidates[0].TotalMagnet != 2 || len(found.Candidates[0].Resources) != 4 {
		t.Fatalf("expected 2x115 + 2 magnet listed (quark filtered), got %+v", found.Candidates)
	}

	// 2) 8 concurrent clicks on the SAME resource must only cost ONE Access call.
	const N = 8
	var wg sync.WaitGroup
	links := make([]string, N)
	useds := make([]int, N)
	for i := 0; i < N; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			l, _, u, err := s.resolveResourceLink(context.Background(), 101)
			if err != nil {
				t.Errorf("resolve %d: %v", i, err)
			}
			links[i], useds[i] = l, u
		}(i)
	}
	wg.Wait()
	if accessHits.Load() != 1 {
		t.Fatalf("concurrent resolve cost %d Access calls, want 1", accessHits.Load())
	}
	for i := 0; i < N; i++ {
		if links[i] != "https://115.com/s/sw123?password=abcd" {
			t.Fatalf("goroutine %d got link %q", i, links[i])
		}
	}
	// 3) Subsequent copy/transfer for same resource: 0 Access.
	_, _, used, err := s.resolveResourceLink(context.Background(), 101)
	if err != nil || used != 0 || accessHits.Load() != 1 {
		t.Fatalf("repeat resolve used=%d err=%v totalAccess=%d", used, err, accessHits.Load())
	}
	// 4) Pre-exposed 115 link and direct magnet URI never call Access.
	_, _, used, _ = s.resolveResourceLink(context.Background(), 102)
	if used != 0 {
		t.Fatalf("pre-exposed link used Access: %d", used)
	}
	_, _, used, _ = s.resolveResourceLink(context.Background(), 106)
	if used != 0 {
		t.Fatalf("direct magnet URI used Access: %d", used)
	}
	// 5) Another magnet resource: 1 Access via /api/resources/link handler, then cached.
	for k := 0; k < 2; k++ {
		rr = httptest.NewRecorder()
		s.handleResourceLink(rr, httptest.NewRequest(http.MethodPost, "/api/resources/link", strings.NewReader(`{"resourceId":105}`)))
		if rr.Code != 200 || !strings.Contains(rr.Body.String(), "magnet:?xt=") {
			t.Fatalf("magnet link handler status=%d body=%s", rr.Code, rr.Body.String())
		}
	}
	if accessHits.Load() != 2 {
		t.Fatalf("expected 2 total Access calls so far, got %d", accessHits.Load())
	}
	// 6) Transfer without 115 login refuses BEFORE touching 聚影 Access.
	rr = httptest.NewRecorder()
	s.handleTransfer(rr, httptest.NewRequest(http.MethodPost, "/api/transfer", strings.NewReader(`{"resourceId":101}`)))
	if rr.Code != 400 || accessHits.Load() != 2 {
		t.Fatalf("unauthenticated transfer should cost 0 Access (status=%d access=%d)", rr.Code, accessHits.Load())
	}
	fmt.Println("verified upstream Access count =", accessHits.Load())
}

func TestPickFromZipAndMagnetHash(t *testing.T) {
	var buf bytes.Buffer
	zw := zip.NewWriter(&buf)
	for _, f := range []struct{ name, body string }{
		{"readme.txt", "ignore me"},
		{"Movie.2025.cht.srt", "1\n00:00:01,000 --> 00:00:02,000\n繁体\n"},
		{"Movie.2025.chs.srt", "1\n00:00:01,000 --> 00:00:02,000\n简体\n"},
	} {
		w, err := zw.Create(f.name)
		if err != nil {
			t.Fatal(err)
		}
		_, _ = w.Write([]byte(f.body))
	}
	if err := zw.Close(); err != nil {
		t.Fatal(err)
	}
	name, data, err := pickFromZip(buf.Bytes())
	if err != nil {
		t.Fatalf("pickFromZip: %v", err)
	}
	if !strings.Contains(name, "chs") || !strings.Contains(string(data), "简体") {
		t.Fatalf("expected chs subtitle, got %s: %s", name, data)
	}
	if got := magnetInfoHash("magnet:?xt=urn:btih:ABCDEF0123456789abcdef0123456789ABCDEF01&dn=x"); got != "abcdef0123456789abcdef0123456789abcdef01" {
		t.Fatalf("magnetInfoHash = %q", got)
	}
}

func timeSleep(ms int) { time.Sleep(time.Duration(ms) * time.Millisecond) }
