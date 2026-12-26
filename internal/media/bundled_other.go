//go:build !windows

package media

import (
	"path/filepath"
)

func samePath(a, b string) bool {
	return filepath.Clean(a) == filepath.Clean(b)
}

// Non-Windows builds rely on system ffmpeg (installed in the Docker image or on
// the host), so nothing is embedded.
func extractBundled(dir string) (ffmpeg, ffprobe string) {
	return "", ""
}
