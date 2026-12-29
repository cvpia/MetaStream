//go:build windows

package media

import (
	"bytes"
	"compress/gzip"
	"crypto/sha256"
	"encoding/hex"
	"io"
	"os"
	"path/filepath"
	"testing"
)

func TestExtractBundledExtractsIdenticalBytes(t *testing.T) {
	dir := t.TempDir()
	ff, fp := extractBundled(dir)
	if ff != filepath.Join(dir, "ffmpeg.exe") || fp != filepath.Join(dir, "ffprobe.exe") {
		t.Fatalf("extractBundled returned %q, %q", ff, fp)
	}
	for _, tc := range []struct{ name, asset string }{
		{"ffmpeg.exe", "bundled/ffmpeg.exe.gz"},
		{"ffprobe.exe", "bundled/ffprobe.exe.gz"},
	} {
		gzData, err := bundledFS.ReadFile(tc.asset)
		if err != nil {
			t.Fatalf("read %s: %v", tc.asset, err)
		}
		gz, err := gzip.NewReader(bytes.NewReader(gzData))
		if err != nil {
			t.Fatalf("gzip %s: %v", tc.asset, err)
		}
		h := sha256.New()
		if _, err := io.Copy(h, gz); err != nil {
			t.Fatalf("expand %s: %v", tc.asset, err)
		}
		_ = gz.Close()
		want := hex.EncodeToString(h.Sum(nil))

		gotPath := writeBundled(dir, tc.name, tc.asset)
		if gotPath != filepath.Join(dir, tc.name) {
			t.Fatalf("writeBundled(%s) = %q", tc.name, gotPath)
		}
		f, err := os.Open(gotPath)
		if err != nil {
			t.Fatalf("open %s: %v", gotPath, err)
		}
		h.Reset()
		_, err = io.Copy(h, f)
		_ = f.Close()
		if err != nil {
			t.Fatalf("hash %s: %v", gotPath, err)
		}
		if got := hex.EncodeToString(h.Sum(nil)); got != want {
			t.Fatalf("%s extracted bytes differ: got %s, want %s", tc.name, got, want)
		}
	}
	// Second call must keep the installed files (fast restart path).
	if ff2, fp2 := extractBundled(dir); ff2 != ff || fp2 != fp {
		t.Fatalf("fast path extractBundled returned %q, %q", ff2, fp2)
	}
}
