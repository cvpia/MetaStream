package media

import (
	"os"
	"path/filepath"
	"strings"
	"sync"
)

// Bundled ffmpeg/ffprobe support. The Windows build embeds the two binaries
// (see bundled_windows.go) and extracts them into <dataDir>/bin on startup so
// playback works out of the box without asking the user for paths.
var (
	bundledMu  sync.RWMutex
	bundledFF  string
	bundledFP  string
	bundledDir string
)

// InitBundled extracts the built-in ffmpeg/ffprobe into dataDir/bin (when the
// platform build carries them) and makes FindFFmpeg prefer those binaries.
func InitBundled(dataDir string) {
	if strings.TrimSpace(dataDir) == "" {
		return
	}
	dir := filepath.Join(dataDir, "bin")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return
	}
	ff, fp := extractBundled(dir)
	bundledMu.Lock()
	bundledDir = dir
	bundledFF = ff
	bundledFP = fp
	bundledMu.Unlock()
}

// BundledPaths returns the extracted built-in binary paths (empty on platforms
// or builds without embedded binaries).
func BundledPaths() (ffmpeg, ffprobe string) {
	bundledMu.RLock()
	defer bundledMu.RUnlock()
	return bundledFF, bundledFP
}

// BundledDir returns the directory the built-in binaries are extracted to.
func BundledDir() string {
	bundledMu.RLock()
	defer bundledMu.RUnlock()
	return bundledDir
}

// IsBundled reports whether p points at one of the built-in binaries.
func IsBundled(p string) bool {
	if strings.TrimSpace(p) == "" {
		return false
	}
	ff, fp := BundledPaths()
	if ff != "" && samePath(p, ff) {
		return true
	}
	if fp != "" && samePath(p, fp) {
		return true
	}
	return false
}
