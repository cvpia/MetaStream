package server

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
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

func TestPlayDirectISOForwardsSTRMKeyToStream(t *testing.T) {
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
	if got, want := rec.Header().Get("Location"), "/api/play/iso1/stream?key=test%2Bsecret"; got != want {
		t.Fatalf("ISO redirect dropped STRM key: got %q want %q", got, want)
	}
	if got := rec.Header().Get("Cache-Control"); got != "no-store" {
		t.Fatalf("Cache-Control = %q, want no-store", got)
	}
	if got := rec.Header().Get("Referrer-Policy"); got != "no-referrer" {
		t.Fatalf("Referrer-Policy = %q, want no-referrer", got)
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
