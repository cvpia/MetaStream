//go:build windows

package media

import (
	"compress/gzip"
	"embed"
	"io"
	"os"
	"path/filepath"
	"strings"
)

// The gzipped binaries live in internal/media/bundled/ and are fetched by
// scripts/fetch-ffmpeg.sh (they are not committed to git). Compressing before
// embedding keeps meta.exe roughly half its former size; InitBundled extracts
// byte-identical executables into <dataDir>/bin.
//
//go:embed bundled/ffmpeg.exe.gz bundled/ffprobe.exe.gz
var bundledFS embed.FS

func samePath(a, b string) bool {
	return strings.EqualFold(filepath.Clean(a), filepath.Clean(b))
}

func extractBundled(dir string) (ffmpeg, ffprobe string) {
	return writeBundled(dir, "ffmpeg.exe", "bundled/ffmpeg.exe.gz"),
		writeBundled(dir, "ffprobe.exe", "bundled/ffprobe.exe.gz")
}

// writeBundled decompresses an embedded binary under dir, skipping the write
// when an identical-size copy is already there (fast restarts, no file locks).
func writeBundled(dir, name, asset string) string {
	target := filepath.Join(dir, name)
	if st, err := os.Stat(target); err == nil && st.Size() > 0 {
		if src, err := bundledFS.Open(asset); err == nil {
			if gz, gerr := gzip.NewReader(src); gerr == nil {
				n, cerr := io.Copy(io.Discard, gz)
				_ = gz.Close()
				_ = src.Close()
				if cerr == nil && n == st.Size() {
					return target
				}
			} else {
				_ = src.Close()
			}
		}
	}
	src, err := bundledFS.Open(asset)
	if err != nil {
		return ""
	}
	defer src.Close()
	gz, err := gzip.NewReader(src)
	if err != nil {
		return ""
	}
	defer gz.Close()
	tmp := target + ".tmp"
	f, err := os.OpenFile(tmp, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o755)
	if err != nil {
		return ""
	}
	n, cerr := io.Copy(f, gz)
	_ = f.Close()
	if cerr != nil || n == 0 {
		_ = os.Remove(tmp)
		return ""
	}
	_ = os.Remove(target)
	if err := os.Rename(tmp, target); err != nil {
		_ = os.Remove(tmp)
		return ""
	}
	return target
}
