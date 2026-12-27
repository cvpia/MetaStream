package server

import (
	"encoding/base32"
	"encoding/hex"
	"net/http"
	"testing"

	"meta/internal/pan115"
	"meta/internal/store"
)

func TestMagnetInfoHashHexAndBase32(t *testing.T) {
	want := "0123456789abcdef0123456789abcdef01234567"
	hexMagnet := "magnet:?xt=urn:btih:" + want + "&dn=abc"
	if got := magnetInfoHash(hexMagnet); got != want {
		t.Fatalf("hex hash got %q want %q", got, want)
	}
	raw, err := hex.DecodeString(want)
	if err != nil {
		t.Fatal(err)
	}
	b32 := base32.StdEncoding.WithPadding(base32.NoPadding).EncodeToString(raw)
	got := magnetInfoHash("magnet:?xt=urn:btih:" + b32 + "&tr=udp://x")
	if got != want {
		t.Fatalf("base32 hash got %q want %q", got, want)
	}
}

func TestFindOfflineTaskByHashAndURL(t *testing.T) {
	tasks := []pan115.OfflineTask{
		{InfoHash: "ABCDEF0123456789ABCDEF0123456789ABCDEF01", Name: "a"},
		{InfoHash: "", URL: "magnet:?xt=urn:btih:deadbeefdeadbeefdeadbeefdeadbeefdeadbeef", Name: "b"},
	}
	if got := findOfflineTask(tasks, "abcdef0123456789abcdef0123456789abcdef01"); got == nil || got.Name != "a" {
		t.Fatalf("case-insensitive hash match failed: %+v", got)
	}
	if got := findOfflineTask(tasks, "DEADBEEFDEADBEEFDEADBEEFDEADBEEFDEADBEEF"); got == nil || got.Name != "b" {
		t.Fatalf("url fallback match failed: %+v", got)
	}
	if got := findOfflineTask(tasks, "missing"); got != nil {
		t.Fatalf("expected nil for unknown hash, got %+v", got)
	}
}

func TestVideosSignatureChangesOnSize(t *testing.T) {
	v1 := []pan115.FileEntry{{FID: "1", Size: 100}, {FID: "2", Size: 200}}
	v2 := []pan115.FileEntry{{FID: "1", Size: 100}, {FID: "2", Size: 250}}
	if videosSignature(v1) == videosSignature(v2) {
		t.Fatal("signature should differ when file size changes")
	}
}

func TestOfflineImportRequestHost(t *testing.T) {
	cfg := store.Config{}
	cfg.Listen = ":8080"
	r := offlineImportRequest(cfg)
	if r.Host != "127.0.0.1:8080" || r.Header == nil {
		t.Fatalf("unexpected request: host=%q header=%v", r.Host, r.Header)
	}
	if baseURL(r, cfg) != "http://127.0.0.1:8080" {
		t.Fatalf("baseURL mismatch: %s", baseURL(r, cfg))
	}
	cfg.Listen = "0.0.0.0:9000"
	if got := offlineImportRequest(cfg).Host; got != "127.0.0.1:9000" {
		t.Fatalf("0.0.0.0 listen host got %q", got)
	}
	var _ *http.Request = r
}
