package server

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"

	"meta/internal/media"
	"meta/internal/store"
)

func TestPlayInfoDefaultsTo302ForMKV(t *testing.T) {
	st, err := store.Open(t.TempDir() + "/config.json")
	if err != nil {
		t.Fatalf("open store: %v", err)
	}
	t.Cleanup(func() { _ = st.Close() })
	item := store.LibItem{
		ID: "mkv1", PickCode: "pc-mkv-1", Title: "测试 MKV",
		FileName: "Movie.2026.2160p.HEVC.DTS.mkv",
	}
	_ = st.Update(func(d *store.Data) {
		d.Config.Auth.Secret = "test-secret-32"
		d.Library = []store.LibItem{item}
	})
	s := New(st)
	// Seed a cached probe whose legacy DecideMode would choose remux: /info must
	// still report direct (302) so the player tries 115 CDN before server remux.
	s.probes[item.ID] = &probeEntry{
		at: time.Now(), itemKey: item.PickCode, mode: media.ModeRemux,
		probe: &media.ProbeInfo{
			Format: "matroska,webm", Duration: 5400,
			Video:  &media.StreamInfo{CodecName: "hevc", CodecType: "video"},
			Audios: []media.StreamInfo{{CodecName: "dts", CodecType: "audio"}},
		},
	}

	req := httptest.NewRequest(http.MethodGet, "http://nas.local/api/play/mkv1/info", nil)
	req.SetPathValue("id", item.ID)
	rec := httptest.NewRecorder()
	s.handlePlayInfo(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("info status = %d, body=%s", rec.Code, rec.Body.String())
	}
	var body map[string]any
	if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil {
		t.Fatal(err)
	}
	if body["mode"] != media.ModeDirect {
		t.Fatalf("expected mode=direct (302 first) for MKV, got %v", body["mode"])
	}
	if body["autoFallback"] != false {
		t.Fatalf("expected autoFallback=false by default, got %v", body["autoFallback"])
	}
	ext, _ := body["externalDirectUrl"].(string)
	if !strings.Contains(ext, "/api/play/mkv1/direct?key=test-secret-32") {
		t.Fatalf("externalDirectUrl missing direct path/key: %q", ext)
	}
}

func TestPlayDirectISOForwardsSTRMKeyToRawStream(t *testing.T) {
	st, err := store.Open(t.TempDir() + "/config.json")
	if err != nil {
		t.Fatalf("open store: %v", err)
	}
	t.Cleanup(func() { _ = st.Close() })
	item := store.LibItem{ID: "iso1", PickCode: "pc-iso-1", FileName: "Movie.2026.iso"}
	_ = st.Update(func(d *store.Data) {
		d.Library = []store.LibItem{item}
	})
	s := New(st)
	req := httptest.NewRequest(http.MethodGet, "http://nas.local/api/play/iso1/direct?key=test%2Bsecret", nil)
	req.SetPathValue("id", item.ID)
	rec := httptest.NewRecorder()
	s.handlePlayDirect(rec, req)
	if rec.Code != http.StatusFound {
		t.Fatalf("expected 302, got %d body=%s", rec.Code, rec.Body.String())
	}
	if got, want := rec.Header().Get("Location"), "http://nas.local/api/play/iso1/iso/raw?key=test%2Bsecret"; got != want {
		t.Fatalf("ISO redirect dropped STRM key: got %q want %q", got, want)
	}
	if got := rec.Header().Get("Cache-Control"); got != "no-store" {
		t.Fatalf("Cache-Control = %q, want no-store", got)
	}
	if got := rec.Header().Get("Referrer-Policy"); got != "no-referrer" {
		t.Fatalf("Referrer-Policy = %q, want no-referrer", got)
	}
}

func TestPlayDirectFallsBackToProxyForBadPlayerUA(t *testing.T) {
	st, err := store.Open(t.TempDir() + "/config.json")
	if err != nil {
		t.Fatalf("open store: %v", err)
	}
	t.Cleanup(func() { _ = st.Close() })
	// Empty pickcode makes downURLForUA fail immediately without touching 115.
	item := store.LibItem{ID: "mp2", FileName: "a.mkv"}
	_ = st.Update(func(d *store.Data) {
		d.Config.Auth.Secret = "test-secret"
		d.Library = []store.LibItem{item}
	})
	s := New(st)
	req := httptest.NewRequest(http.MethodGet, "http://nas.local/api/play/mp2/direct?key=test%2Bsecret", nil)
	req.SetPathValue("id", item.ID)
	req.Header.Set("User-Agent", "PotPlayer/1.7.22000")
	rec := httptest.NewRecorder()
	s.handlePlayDirect(rec, req)
	if rec.Code != http.StatusFound {
		t.Fatalf("expected 302 fallback to proxy, got %d body=%s", rec.Code, rec.Body.String())
	}
	if got, want := rec.Header().Get("Location"), "http://nas.local/api/play/mp2/proxy?key=test%2Bsecret"; got != want {
		t.Fatalf("proxy fallback dropped key: got %q want %q", got, want)
	}
	if got := rec.Header().Get("Cache-Control"); got != "no-store" {
		t.Fatalf("Cache-Control = %q, want no-store", got)
	}
}

func TestPlayDirectNoUserAgentUsesProxy(t *testing.T) {
	st, err := store.Open(t.TempDir() + "/config.json")
	if err != nil {
		t.Fatalf("open store: %v", err)
	}
	t.Cleanup(func() { _ = st.Close() })
	item := store.LibItem{ID: "mp3", PickCode: "pc-mp-3", FileName: "a.mkv"}
	_ = st.Update(func(d *store.Data) {
		d.Library = []store.LibItem{item}
	})
	s := New(st)
	req := httptest.NewRequest(http.MethodGet, "http://nas.local/api/play/mp3/direct?key=k1", nil)
	req.SetPathValue("id", item.ID)
	req.Header.Del("User-Agent")
	rec := httptest.NewRecorder()
	s.handlePlayDirect(rec, req)
	if rec.Code != http.StatusFound {
		t.Fatalf("expected 302 to proxy, got %d body=%s", rec.Code, rec.Body.String())
	}
	if got, want := rec.Header().Get("Location"), "http://nas.local/api/play/mp3/proxy?key=k1"; got != want {
		t.Fatalf("Location = %q want %q", got, want)
	}
}

func TestPlayDirectCacheIsolatedByUserAgent(t *testing.T) {
	st, err := store.Open(t.TempDir() + "/config.json")
	if err != nil {
		t.Fatalf("open store: %v", err)
	}
	t.Cleanup(func() { _ = st.Close() })
	item := store.LibItem{ID: "mp1", PickCode: "pc-mp-1", FileName: "a.mp4"}
	_ = st.Update(func(d *store.Data) {
		d.Config.Pan115.Cookie = "UID=u; CID=c; SEID=s"
		d.Library = []store.LibItem{item}
	})
	s := New(st)
	uaA := "Mozilla/5.0 (Windows NT 10.0) Chrome/131.0.0.0"
	uaB := "Mozilla/5.0 (Linux; Android 14) Chrome/131.0.0.0 Mobile"
	s.downs[item.ID] = map[string]*downEntry{
		uaA: {url: "https://cdn-a.115cdn.net/fileA", expiresAt: time.Now().Add(time.Minute)},
		uaB: {url: "https://cdn-b.115cdn.net/fileB", expiresAt: time.Now().Add(time.Minute)},
	}
	for _, tc := range []struct{ ua, want string }{{uaA, "https://cdn-a.115cdn.net/fileA"}, {uaB, "https://cdn-b.115cdn.net/fileB"}} {
		req := httptest.NewRequest(http.MethodGet, "http://nas.local/api/play/mp1/direct", nil)
		req.SetPathValue("id", item.ID)
		req.Header.Set("User-Agent", tc.ua)
		rec := httptest.NewRecorder()
		s.handlePlayDirect(rec, req)
		if rec.Code != http.StatusFound {
			t.Fatalf("expected 302, got %d body=%s", rec.Code, rec.Body.String())
		}
		if got := rec.Header().Get("Location"); got != tc.want {
			t.Fatalf("UA %q redirected to %q, want %q", tc.ua, got, tc.want)
		}
		if got := rec.Header().Get("Referrer-Policy"); got != "no-referrer" {
			t.Fatalf("Referrer-Policy = %q, want no-referrer", got)
		}
	}
}

func TestPlayProxySupportsRangeAndHead(t *testing.T) {
	payload := bytes.Repeat([]byte("0123456789abcdef"), 1024) // 16 KiB
	cdn := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.ServeContent(w, r, "a.mp4", time.Time{}, bytes.NewReader(payload))
	}))
	t.Cleanup(cdn.Close)

	st, err := store.Open(t.TempDir() + "/config.json")
	if err != nil {
		t.Fatalf("open store: %v", err)
	}
	t.Cleanup(func() { _ = st.Close() })
	item := store.LibItem{ID: "p1", PickCode: "pc-p-1", FileName: "a.mp4"}
	_ = st.Update(func(d *store.Data) {
		d.Library = []store.LibItem{item}
	})
	s := New(st)
	s.downs[item.ID] = map[string]*downEntry{
		playUA: {url: cdn.URL, expiresAt: time.Now().Add(time.Minute)},
	}

	// Range GET must be forwarded with 206 and Accept-Ranges exposed.
	req := httptest.NewRequest(http.MethodGet, "http://nas.local/api/play/p1/proxy?key=k", nil)
	req.SetPathValue("id", item.ID)
	req.Header.Set("Range", "bytes=100-199")
	rec := httptest.NewRecorder()
	s.handlePlayProxy(rec, req)
	if rec.Code != http.StatusPartialContent {
		t.Fatalf("range status=%d body=%s", rec.Code, rec.Body.String())
	}
	if !bytes.Equal(rec.Body.Bytes(), payload[100:200]) {
		t.Fatalf("range body mismatch")
	}
	if got := rec.Header().Get("Accept-Ranges"); got != "bytes" {
		t.Fatalf("Accept-Ranges = %q, want bytes", got)
	}
	if got, want := rec.Header().Get("Content-Range"), "bytes 100-199/16384"; got != want {
		t.Fatalf("Content-Range = %q, want %q", got, want)
	}

	// HEAD must return headers only.
	req = httptest.NewRequest(http.MethodHead, "http://nas.local/api/play/p1/proxy?key=k", nil)
	req.SetPathValue("id", item.ID)
	rec = httptest.NewRecorder()
	s.handlePlayProxy(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("HEAD status=%d", rec.Code)
	}
	if rec.Body.Len() != 0 {
		t.Fatalf("HEAD returned %d body bytes", rec.Body.Len())
	}
	if got, want := rec.Header().Get("Content-Length"), strconv.Itoa(len(payload)); got != want {
		t.Fatalf("HEAD Content-Length = %q, want %q", got, want)
	}
}

func TestPlayStreamHeadDoesNotStartFFmpeg(t *testing.T) {
	st, err := store.Open(t.TempDir() + "/config.json")
	if err != nil {
		t.Fatalf("open store: %v", err)
	}
	t.Cleanup(func() { _ = st.Close() })
	item := store.LibItem{ID: "v1", PickCode: "pc-v-1", FileName: "a.mkv"}
	_ = st.Update(func(d *store.Data) {
		d.Library = []store.LibItem{item}
	})
	s := New(st)
	req := httptest.NewRequest(http.MethodHead, "http://nas.local/api/play/v1/stream?key=k", nil)
	req.SetPathValue("id", item.ID)
	rec := httptest.NewRecorder()
	s.handlePlayStream(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("HEAD status=%d body=%s", rec.Code, rec.Body.String())
	}
	if got := rec.Header().Get("Content-Type"); got != "video/mp4" {
		t.Fatalf("Content-Type = %q, want video/mp4", got)
	}
	if rec.Body.Len() != 0 {
		t.Fatalf("HEAD returned %d body bytes", rec.Body.Len())
	}
}
