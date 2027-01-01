package server

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"meta/internal/store"
)

// Image proxy cache: bounded in-memory LRU + persistent disk cache +
// singleflight so concurrent viewers requesting the same poster trigger a
// single upstream fetch.
const (
	imgMemMaxEntries = 512
	imgMemMaxBytes   = 64 << 20
	imgMemTTL        = 7 * 24 * time.Hour
	imgDiskMaxFiles  = 4000
	imgDiskKeepFiles = 3000
)

type imgMemEntry struct {
	ct   string
	body []byte
	at   time.Time
}

type imgFlightCall struct {
	done   chan struct{}
	ct     string
	body   []byte
	errMsg string
}

func (s *Server) imgCacheDir() string {
	dir := strings.TrimSpace(s.cfg().Play.CacheDir)
	if dir == "" {
		dir = "./data/cache"
	}
	if abs, err := filepath.Abs(dir); err == nil {
		dir = abs
	}
	return filepath.Join(dir, "img")
}

func (s *Server) imgDiskPath(raw string) string {
	sum := sha256.Sum256([]byte(raw))
	return filepath.Join(s.imgCacheDir(), hex.EncodeToString(sum[:16])+".img")
}

// imgLookup checks memory first, then the on-disk cache.
func (s *Server) imgLookup(raw string) (string, []byte, bool) {
	now := time.Now()
	s.imgMu.Lock()
	if e, ok := s.imgMem[raw]; ok {
		if now.Sub(e.at) < imgMemTTL {
			e.at = now
			ct, body := e.ct, e.body
			s.imgMu.Unlock()
			return ct, body, true
		}
		delete(s.imgMem, raw)
		s.imgBytes -= int64(len(e.body))
	}
	s.imgMu.Unlock()

	p := s.imgDiskPath(raw)
	b, err := os.ReadFile(p)
	if err != nil || len(b) <= 64 {
		return "", nil, false
	}
	ct := http.DetectContentType(b)
	if !strings.HasPrefix(ct, "image/") {
		return "", nil, false
	}
	_ = os.Chtimes(p, now, now) // LRU touch for disk pruning
	s.imgPutMem(raw, ct, b, now)
	return ct, b, true
}

func (s *Server) imgPutMem(raw, ct string, body []byte, at time.Time) {
	s.imgMu.Lock()
	defer s.imgMu.Unlock()
	if s.imgMem == nil {
		s.imgMem = map[string]*imgMemEntry{}
	}
	if old, ok := s.imgMem[raw]; ok {
		s.imgBytes -= int64(len(old.body))
	}
	s.imgMem[raw] = &imgMemEntry{ct: ct, body: body, at: at}
	s.imgBytes += int64(len(body))
	for k, e := range s.imgMem {
		if at.Sub(e.at) >= imgMemTTL {
			delete(s.imgMem, k)
			s.imgBytes -= int64(len(e.body))
		}
	}
	for len(s.imgMem) > imgMemMaxEntries || s.imgBytes > imgMemMaxBytes {
		oldestKey := ""
		var oldest time.Time
		for k, e := range s.imgMem {
			if oldestKey == "" || e.at.Before(oldest) {
				oldestKey, oldest = k, e.at
			}
		}
		if oldestKey == "" {
			break
		}
		s.imgBytes -= int64(len(s.imgMem[oldestKey].body))
		delete(s.imgMem, oldestKey)
	}
}

func (s *Server) imgStore(raw, ct string, body []byte) {
	s.imgPutMem(raw, ct, body, time.Now())
	dir := s.imgCacheDir()
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return
	}
	tmp := filepath.Join(dir, fmt.Sprintf(".tmp-%d", time.Now().UnixNano()))
	if err := os.WriteFile(tmp, body, 0o644); err != nil {
		return
	}
	if err := os.Rename(tmp, s.imgDiskPath(raw)); err != nil {
		_ = os.Remove(tmp)
	}
}

// pruneImageDisk caps the number of cached poster files, deleting the least
// recently used ones.
func (s *Server) pruneImageDisk() {
	dir := s.imgCacheDir()
	entries, err := os.ReadDir(dir)
	if err != nil {
		return
	}
	type fileInfo struct {
		name string
		mod  time.Time
	}
	files := make([]fileInfo, 0, len(entries))
	for _, e := range entries {
		if e.IsDir() || !strings.HasSuffix(e.Name(), ".img") {
			continue
		}
		if info, err := e.Info(); err == nil {
			files = append(files, fileInfo{name: e.Name(), mod: info.ModTime()})
		}
	}
	if len(files) <= imgDiskMaxFiles {
		return
	}
	sort.Slice(files, func(i, j int) bool { return files[i].mod.Before(files[j].mod) })
	for _, f := range files[:len(files)-imgDiskKeepFiles] {
		_ = os.Remove(filepath.Join(dir, f.name))
	}
}

func serveImage(w http.ResponseWriter, r *http.Request, ct string, body []byte) {
	if ct == "" {
		ct = http.DetectContentType(body)
	}
	w.Header().Set("Content-Type", ct)
	w.Header().Set("Cache-Control", "public, max-age=86400")
	w.Header().Set("Content-Length", strconv.Itoa(len(body)))
	if r.Method == http.MethodHead {
		return
	}
	_, _ = w.Write(body)
}

var (
	imgProxyMu    sync.Mutex
	imgProxyCache = map[string]*http.Client{}
)

// imageProxyClient reuses one proxied client per proxy URL instead of
// building a fresh transport for every poster request.
func imageProxyClient(proxy string) *http.Client {
	proxy = strings.TrimSpace(proxy)
	imgProxyMu.Lock()
	defer imgProxyMu.Unlock()
	if c, ok := imgProxyCache[proxy]; ok {
		return c
	}
	c := &http.Client{Timeout: 10 * time.Second}
	if proxy != "" {
		if pu, err := url.Parse(proxy); err == nil && pu.Host != "" {
			tr := http.DefaultTransport.(*http.Transport).Clone()
			tr.Proxy = http.ProxyURL(pu)
			c.Transport = tr
		}
	}
	imgProxyCache[proxy] = c
	return c
}

// fetchImage tries every candidate URL / client and returns the first valid
// image response.
func (s *Server) fetchImage(ctx context.Context, cfg store.Config, raw string) (string, []byte, int, error) {
	u, err := url.Parse(raw)
	if err != nil {
		return "", nil, 0, err
	}
	var clients []*http.Client
	var candidates []string
	host := strings.ToLower(u.Hostname())
	uaDesktop := "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
	uaMobile := "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"
	if strings.Contains(host, "douban") {
		candidates = doubanImageCandidates(raw)
		clients = []*http.Client{imageDirectClient()}
	} else {
		candidates = []string{u.String()}
		if strings.Contains(host, "tmdb.org") && strings.TrimSpace(cfg.TMDB.Proxy) != "" {
			// Prefer the configured proxy, but image CDNs are often reachable
			// directly: fall back instead of showing blank posters everywhere.
			clients = append(clients, imageProxyClient(cfg.TMDB.Proxy))
		}
		clients = append(clients, imageDirectClient())
	}

	var lastStatus int
	for _, hc := range clients {
		for i, cand := range candidates {
			req, err := http.NewRequestWithContext(ctx, http.MethodGet, cand, nil)
			if err != nil {
				continue
			}
			req.Header.Set("User-Agent", uaDesktop)
			if strings.Contains(host, "douban") {
				ref := "https://movie.douban.com/"
				if i >= len(candidates)-1 || strings.Contains(cand, "-sign.doubanio.com") {
					ref = "https://m.douban.com/"
					req.Header.Set("User-Agent", uaMobile)
				}
				req.Header.Set("Referer", ref)
			}
			resp, err := hc.Do(req)
			if err != nil {
				continue
			}
			body, readErr := io.ReadAll(io.LimitReader(resp.Body, 20<<20))
			resp.Body.Close()
			lastStatus = resp.StatusCode
			ct := resp.Header.Get("Content-Type")
			if resp.StatusCode == 200 && readErr == nil && len(body) > 64 && strings.HasPrefix(ct, "image/") {
				return ct, body, resp.StatusCode, nil
			}
		}
	}
	if lastStatus > 0 {
		return "", nil, lastStatus, errors.New("upstream " + strconv.Itoa(lastStatus))
	}
	return "", nil, 0, errors.New("upstream unreachable")
}

func (s *Server) handleImage(w http.ResponseWriter, r *http.Request) {
	raw := r.URL.Query().Get("u")
	if raw == "" {
		http.Error(w, "missing url", 400)
		return
	}
	u, err := url.Parse(raw)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" {
		http.Error(w, "bad url", 400)
		return
	}
	cfg := s.cfg()
	if !hostAllowed(u.Hostname(), cfg.TMDB.ImageBase, cfg.TMDB.APIBase, cfg.Cue.BaseURL) {
		http.Error(w, "host not allowed", 403)
		return
	}
	if ct, body, ok := s.imgLookup(raw); ok {
		serveImage(w, r, ct, body)
		return
	}

	s.imgMu.Lock()
	if s.imgFlight == nil {
		s.imgFlight = map[string]*imgFlightCall{}
	}
	if call, ok := s.imgFlight[raw]; ok {
		s.imgMu.Unlock()
		select {
		case <-call.done:
		case <-r.Context().Done():
			return
		}
		if call.errMsg == "" && len(call.body) > 0 {
			serveImage(w, r, call.ct, call.body)
			return
		}
		http.Error(w, call.errMsg, 502)
		return
	}
	call := &imgFlightCall{done: make(chan struct{})}
	s.imgFlight[raw] = call
	s.imgMu.Unlock()

	// Decouple the shared upstream fetch from the first caller's connection so
	// one client cancelling does not fail every waiter.
	fctx, cancel := context.WithTimeout(context.Background(), 25*time.Second)
	ct, body, status, ferr := s.fetchImage(fctx, cfg, raw)
	cancel()
	if ferr == nil && len(body) > 0 {
		call.ct, call.body = ct, body
		s.imgStore(raw, ct, body)
	} else {
		if ferr == nil {
			ferr = errors.New("upstream " + strconv.Itoa(status))
		}
		call.errMsg = ferr.Error()
	}
	s.imgMu.Lock()
	delete(s.imgFlight, raw)
	close(call.done)
	s.imgMu.Unlock()

	if call.errMsg != "" {
		http.Error(w, call.errMsg, 502)
		return
	}
	serveImage(w, r, call.ct, call.body)
}
