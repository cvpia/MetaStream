package media

import (
	"os"
	"strings"
)

// CleanEnv returns the current process environment with HTTP proxy variables
// removed. The machine-wide proxy is meant for GitHub/TMDB access, but 115 CDN
// rejects proxied requests with 403, so ffmpeg/ffprobe must talk to it directly.
func CleanEnv(extra ...string) []string {
	drop := map[string]bool{
		"HTTP_PROXY": true, "HTTPS_PROXY": true, "ALL_PROXY": true,
		"http_proxy": true, "https_proxy": true, "all_proxy": true,
		"NO_PROXY": true, "no_proxy": true,
	}
	base := os.Environ()
	out := make([]string, 0, len(base)+len(extra))
	for _, e := range base {
		k := e
		if i := strings.IndexByte(e, '='); i >= 0 {
			k = e[:i]
		}
		if drop[k] || drop[strings.ToUpper(k)] {
			continue
		}
		out = append(out, e)
	}
	out = append(out, extra...)
	return out
}
