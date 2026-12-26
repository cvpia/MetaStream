//go:build windows

package media

import (
	"embed"
	"os"
	"path/filepath"
	"strings"
)

// The binaries live in internal/media/bundled/ and are fetched by
// scripts/fetch-ffmpeg.sh (they are not committed to git).
//
//go:embed bundled/ffmpeg.exe bundled/ffprobe.exe
var bundledFS embed.FS

func samePath(a, b string) bool {
	return strings.EqualFold(filepath.Clean(a), filepath.Clean(b))
}

func extractBundled(dir string) (ffmpeg, ffprobe string) {
	return writeBundled(dir, "ffmpeg.exe", "bundled/ffmpeg.exe"),
		writeBundled(dir, "ffprobe.exe", "bundled/ffprobe.exe")
}

// writeBundled materialises an embedded binary under dir, skipping the write
// when an identical-size copy is already there (fast restarts, no file locks).
func writeBundled(dir, name, asset string) string {
	data, err := bundledFS.ReadFile(asset)
	if err != nil || len(data) == 0 {
		return ""
	}
	target := filepath.Join(dir, name)
	if st, err := os.Stat(target); err == nil && st.Size() == int64(len(data)) {
		return target
	}
	tmp := target + ".tmp"
	if err := os.WriteFile(tmp, data, 0o755); err != nil {
		return ""
	}
	_ = os.Remove(target)
	if err := os.Rename(tmp, target); err != nil {
		_ = os.Remove(tmp)
		return ""
	}
	return target
}
