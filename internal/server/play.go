package server

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"

	"meta/internal/media"
	"meta/internal/pan115"
	"meta/internal/store"
)

// CDN requests must use the same browser-like UA as API calls.
const playUA = pan115.UserAgent

type isoJob struct {
	mu          sync.Mutex
	downloading bool
	done        bool
	err         string
	downloaded  int64
	total       int64
	path        string
	startedAt   time.Time
}

type isoState struct {
	Cached     bool   `json:"cached"`
	Downloading bool  `json:"downloading"`
	Downloaded int64  `json:"downloaded"`
	Total      int64  `json:"total"`
	Error      string `json:"error,omitempty"`
	Path       string `json:"-"`
}

func (s *Server) findItem(id string) (*store.LibItem, store.Config) {
	snap := s.st.Snapshot()
	for i := range snap.Library {
		if snap.Library[i].ID == id {
			cp := snap.Library[i]
			return &cp, snap.Config
		}
	}
	return nil, snap.Config
}

// downURL resolves (and caches) the 115 CDN URL for an item.
func (s *Server) downURL(ctx context.Context, cfg store.Config, item *store.LibItem) (string, error) {
	if item.PickCode == "" {
		return "", errors.New("该文件缺少 pickcode，无法获取 115 下载地址")
	}
	now := time.Now()
	s.downMu.Lock()
	if e, ok := s.downs[item.ID]; ok && now.Before(e.expiresAt) && e.url != "" {
		s.downMu.Unlock()
		return e.url, nil
	}
	s.downMu.Unlock()
	client := pan115.New(cfg.Pan115.Cookie)
	info, err := client.DownURL(ctx, item.PickCode)
	if err != nil {
		return "", err
	}
	if info.URL == "" {
		return "", errors.New("115 未返回下载地址")
	}
	s.downMu.Lock()
	s.downs[item.ID] = &downEntry{url: info.URL, expiresAt: now.Add(6 * time.Minute)}
	s.downMu.Unlock()
	return info.URL, nil
}

func (s *Server) probeEntry(ctx context.Context, cfg store.Config, item *store.LibItem, force bool) *probeEntry {
	ffprobe := strings.TrimSpace(cfg.Play.FFprobe)
	if ffprobe == "" {
		_, ffprobe = media.FindFFmpeg(cfg.Play.FFmpeg, cfg.Play.FFprobe)
	}
	key := item.ID
	if !force {
		s.probeMu.Lock()
		e := s.probes[key]
		s.probeMu.Unlock()
		if e != nil && e.itemKey == item.PickCode && time.Since(e.at) < 2*time.Hour {
			return e
		}
	}
	entry := &probeEntry{at: time.Now(), itemKey: item.PickCode}
	if media.IsISO(item.FileName) {
		job := s.isoState(item, cfg)
		if !job.Cached {
			entry.mode = media.ModeTranscode
			entry.reason = "ISO 光盘镜像：需先缓存到本地，再由 ffmpeg 读取并硬件转码"
			return entry
		}
		p, err := media.ProbeURL(ctx, ffprobe, job.Path, "", 30*time.Second)
		if err != nil {
			entry.mode = media.ModeTranscode
			entry.reason = "ISO 镜像探测失败，将尝试直接硬件转码：" + err.Error()
			return entry
		}
		entry.probe = p
		entry.mode, entry.reason = media.ModeTranscode, "ISO 光盘镜像：已缓存到本地，由 ffmpeg 读取并硬件转码"
		s.probeMu.Lock()
		s.probes[key] = entry
		s.probeMu.Unlock()
		return entry
	}
	if strings.TrimSpace(cfg.Pan115.Cookie) == "" {
		entry.mode = media.ModeTranscode
		entry.reason = "未登录 115，无法探测文件信息"
		return entry
	}
	url, err := s.downURL(ctx, cfg, item)
	if err != nil {
		entry.mode = media.ModeTranscode
		entry.reason = "获取 115 下载地址失败：" + err.Error()
		return entry
	}
	p, err := media.ProbeURL(ctx, ffprobe, url, playUA, 25*time.Second)
	if err != nil {
		entry.mode = media.ModeTranscode
		entry.reason = "媒体探测失败，将直接硬件转码：" + err.Error()
	} else {
		entry.probe = p
		entry.mode, entry.reason = media.DecideMode(p, item.FileName)
	}
	s.probeMu.Lock()
	s.probes[key] = entry
	s.probeMu.Unlock()
	return entry
}

func (s *Server) handlePlayInfo(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	item, cfg := s.findItem(id)
	if item == nil {
		writeErr(w, 404, "影视库中不存在该文件")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 34*time.Second)
	defer cancel()
	entry := s.probeEntry(ctx, cfg, item, false)
	enc := media.ResolveEncoder(cfg.Play.HWCache, cfg.Play.Encoder)
	iso := media.IsISO(item.FileName)
	resp := map[string]any{
		"id": id, "title": item.Title, "fileName": item.FileName, "mediaType": item.MediaType,
		"season": item.Season, "episode": item.Episode, "size": item.Size,
		"mode": entry.mode, "reason": entry.reason,
		"encoder": enc, "encoderLabel": media.EncoderLabel(enc), "quality": cfg.Play.Quality,
		"iso": iso, "probe": entry.probe, "duration": 0.0, "position": item.PlayPos,
		"directUrl": "/api/play/" + id + "/direct", "streamUrl": "/api/play/" + id + "/stream",
		"proxyUrl": "/api/play/" + id + "/proxy", "strm": item.STRMPath,
	}
	if entry.probe != nil {
		resp["duration"] = entry.probe.Duration
	}
	if iso {
		st := s.isoState(item, cfg)
		resp["isoState"] = st
	}
	writeJSON(w, 200, resp)
}

func (s *Server) handlePlayDirect(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	item, cfg := s.findItem(id)
	if item == nil {
		writeErr(w, 404, "影视库中不存在该文件")
		return
	}
	if media.IsISO(item.FileName) {
		// ISO cannot be played natively by browsers: fall back to the stream endpoint.
		http.Redirect(w, r, "/api/play/"+id+"/stream", http.StatusFound)
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()
	u, err := s.downURL(ctx, cfg, item)
	if err != nil {
		writeErr(w, 502, "获取 115 直链失败："+err.Error())
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	http.Redirect(w, r, u, http.StatusFound)
}

// handlePlayProxy proxies the 115 file through the server (Range supported),
// used as fallback when the browser cannot follow the 302 (e.g. header checks).
func (s *Server) handlePlayProxy(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	item, cfg := s.findItem(id)
	if item == nil {
		writeErr(w, 404, "影视库中不存在该文件")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	u, err := s.downURL(ctx, cfg, item)
	if err != nil {
		writeErr(w, 502, "获取 115 直链失败："+err.Error())
		return
	}
	req, _ := http.NewRequestWithContext(r.Context(), http.MethodGet, u, nil)
	req.Header.Set("User-Agent", playUA)
	req.Header.Set("Accept-Encoding", "identity")
	if rg := r.Header.Get("Range"); rg != "" {
		req.Header.Set("Range", rg)
	}
	resp, err := (&http.Client{Timeout: 0}).Do(req)
	if err != nil {
		writeErr(w, 502, "代理请求失败："+err.Error())
		return
	}
	defer resp.Body.Close()
	for _, h := range []string{"Content-Type", "Content-Length", "Content-Range", "Accept-Ranges", "Last-Modified", "ETag"} {
		if v := resp.Header.Get(h); v != "" {
			w.Header().Set(h, v)
		}
	}
	w.WriteHeader(resp.StatusCode)
	_, _ = io.Copy(w, resp.Body)
}

// ---------- ISO cache ----------

func isoFilePath(cfg store.Config, id string) string {
	dir := strings.TrimSpace(cfg.Play.CacheDir)
	if dir == "" {
		dir = "./data/cache"
	}
	if abs, err := filepath.Abs(dir); err == nil {
		dir = abs
	}
	return filepath.Join(dir, "iso", id+".iso")
}

func (s *Server) getISOJob(id, path string) *isoJob {
	s.isoMu.Lock()
	defer s.isoMu.Unlock()
	j, ok := s.isos[id]
	if !ok {
		j = &isoJob{path: path}
		s.isos[id] = j
	}
	return j
}

func (s *Server) isoState(item *store.LibItem, cfg store.Config) isoState {
	path := isoFilePath(cfg, item.ID)
	j := s.getISOJob(item.ID, path)
	st := isoState{Path: path}
	if fi, err := os.Stat(path); err == nil && fi.Size() > 0 && (item.Size <= 0 || fi.Size() == item.Size) {
		st.Cached = true
		return st
	}
	j.mu.Lock()
	st.Downloading = j.downloading
	st.Downloaded = j.downloaded
	st.Total = j.total
	st.Error = j.err
	j.mu.Unlock()
	if st.Total == 0 {
		st.Total = item.Size
	}
	return st
}

// startISODownload begins downloading the ISO to the cache dir (idempotent).
func (s *Server) startISODownload(item *store.LibItem, cfg store.Config) {
	path := isoFilePath(cfg, item.ID)
	j := s.getISOJob(item.ID, path)
	j.mu.Lock()
	if j.downloading {
		j.mu.Unlock()
		return
	}
	j.downloading = true
	j.done = false
	j.err = ""
	j.downloaded = 0
	j.total = item.Size
	j.startedAt = time.Now()
	j.mu.Unlock()

	go func(it store.LibItem, c store.Config, target string) {
		fail := func(err error) {
			j.mu.Lock()
			j.downloading = false
			j.err = err.Error()
			j.mu.Unlock()
			log.Printf("iso cache %s failed: %v", it.ID, err)
		}
		bg, cancel := context.WithTimeout(context.Background(), 8*time.Hour)
		defer cancel()
		u, err := s.downURL(bg, c, &it)
		if err != nil {
			fail(err)
			return
		}
		req, _ := http.NewRequestWithContext(bg, http.MethodGet, u, nil)
		req.Header.Set("User-Agent", playUA)
		resp, err := (&http.Client{}).Do(req)
		if err != nil {
			fail(err)
			return
		}
		defer resp.Body.Close()
		if resp.StatusCode >= 400 {
			fail(fmt.Errorf("CDN HTTP %d", resp.StatusCode))
			return
		}
		if err := os.MkdirAll(filepath.Dir(target), 0o755); err != nil {
			fail(err)
			return
		}
		part := target + ".part"
		f, err := os.Create(part)
		if err != nil {
			fail(err)
			return
		}
		if resp.ContentLength > 0 {
			j.mu.Lock()
			j.total = resp.ContentLength
			j.mu.Unlock()
		}
		buf := make([]byte, 1<<20)
		var written int64
		for {
			n, er := resp.Body.Read(buf)
			if n > 0 {
				if _, ew := f.Write(buf[:n]); ew != nil {
					f.Close()
					os.Remove(part)
					fail(ew)
					return
				}
				written += int64(n)
				j.mu.Lock()
				j.downloaded = written
				j.mu.Unlock()
			}
			if er != nil {
				if er == io.EOF {
					break
				}
				f.Close()
				os.Remove(part)
				fail(er)
				return
			}
		}
		f.Close()
		if it.Size > 0 && written != it.Size {
			// Size mismatch is not always fatal (CDN may compress), keep the file.
			log.Printf("iso cache %s size mismatch: got %d want %d", it.ID, written, it.Size)
		}
		if err := os.Rename(part, target); err != nil {
			os.Remove(part)
			fail(err)
			return
		}
		j.mu.Lock()
		j.downloading = false
		j.done = true
		j.downloaded = written
		j.mu.Unlock()
		log.Printf("iso cache %s ready: %s", it.ID, target)
	}(*item, cfg, path)
}

// ---------- Stream ----------

func setStreamHeaders(w http.ResponseWriter) {
	h := w.Header()
	h.Set("Content-Type", "video/mp4")
	h.Set("Cache-Control", "no-store, no-transform")
	h.Set("X-Accel-Buffering", "no")
	h.Set("Access-Control-Allow-Origin", "*")
}

func (s *Server) handlePlayStream(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	item, cfg := s.findItem(id)
	if item == nil {
		writeErr(w, 404, "影视库中不存在该文件")
		return
	}
	ffmpeg := strings.TrimSpace(cfg.Play.FFmpeg)
	if ffmpeg == "" {
		ffmpeg, _ = media.FindFFmpeg(cfg.Play.FFmpeg, cfg.Play.FFprobe)
	}
	if ffmpeg == "" {
		writeErr(w, 500, "未找到 ffmpeg，请在「系统设置 → 播放与硬件加速」中配置 ffmpeg 路径")
		return
	}
	q := r.URL.Query()
	start, _ := strconv.ParseFloat(q.Get("t"), 64)
	if start < 0 {
		start = 0
	}
	quality := cfg.Play.Quality
	if v := q.Get("q"); v == "original" || v == "1080" || v == "720" || v == "480" {
		quality = v
	}
	iso := media.IsISO(item.FileName)

	// Probe (best effort, short timeout so playback starts quickly).
	probeCtx, pcancel := context.WithTimeout(r.Context(), 15*time.Second)
	entry := s.probeEntry(probeCtx, cfg, item, false)
	pcancel()
	mode := entry.mode
	if v := q.Get("mode"); v == media.ModeRemux || v == media.ModeTranscode {
		mode = v
	}
	if mode == media.ModeDirect {
		mode = media.ModeRemux
	}

	var input string
	if iso {
		st := s.isoState(item, cfg)
		if !st.Downloading {
			st = s.isoState(item, cfg)
		}
		if !st.Cached {
			s.startISODownload(item, cfg)
			st = s.isoState(item, cfg)
			writeJSON(w, http.StatusAccepted, map[string]any{"status": "caching", "iso": st, "message": "ISO 镜像首次播放需要缓存到本地"})
			return
		}
		input = st.Path
	} else {
		if strings.TrimSpace(cfg.Pan115.Cookie) == "" {
			writeErr(w, 400, "请先在系统设置中登录 115 网盘")
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
		u, err := s.downURL(ctx, cfg, item)
		cancel()
		if err != nil {
			writeErr(w, 502, "获取 115 下载地址失败："+err.Error())
			return
		}
		input = u
	}

	enc := media.ResolveEncoder(cfg.Play.HWCache, cfg.Play.Encoder)
	if v := q.Get("enc"); v == "auto" || v == "nvenc" || v == "qsv" || v == "amf" || v == "videotoolbox" || v == "software" {
		enc = media.ResolveEncoder(cfg.Play.HWCache, v)
	}
	base := media.StreamOptions{
		Mode: mode, Input: input, Start: start, Remote: !iso, UserAgent: playUA,
		Probe: entry.probe, Encoder: enc, Quality: quality, ISO: iso, HwDecode: true,
	}
	attempts := []media.StreamOptions{}
	if mode == media.ModeTranscode {
		attempts = append(attempts, base)
		if enc != "software" {
			sw := base
			sw.Encoder = "software"
			sw.HwDecode = false
			attempts = append(attempts, sw)
		}
	} else {
		attempts = append(attempts, base)
	}
	if iso {
		// dvdvideo demuxer and libbluray give better results for disc images.
		extra := []media.StreamOptions{}
		for _, a := range attempts {
			dd := a
			dd.PreInput = []string{"-f", "dvdvideo"}
			extra = append(extra, dd)
		}
		br := base
		br.Input = "bluray:" + input
		br.ISO = false
		extra = append(extra, br)
		if enc != "software" {
			brsw := br
			brsw.Encoder = "software"
			brsw.HwDecode = false
			extra = append(extra, brsw)
		}
		attempts = append(attempts, extra...)
	}

	var lastErr error
	for i, att := range attempts {
		if r.Context().Err() != nil {
			return
		}
		args := media.BuildStreamArgs(att)
		n, err := runFFmpegAttempt(r.Context(), w, ffmpeg, args)
		if n > 0 {
			if err != nil {
				log.Printf("play stream %s ended: %v (mode=%s enc=%s attempt=%d bytes=%d)", id, err, mode, att.Encoder, i, n)
			}
			return
		}
		lastErr = err
		log.Printf("play stream %s attempt %d failed (mode=%s enc=%s): %v", id, i, mode, att.Encoder, err)
	}
	if lastErr == nil {
		lastErr = errors.New("ffmpeg 未输出任何数据")
	}
	writeErr(w, 502, "转码失败："+lastErr.Error())
}

type limitedBuffer struct {
	buf *bytes.Buffer
	max int
}

func (l *limitedBuffer) Write(p []byte) (int, error) {
	if l.buf.Len() < l.max {
		remain := l.max - l.buf.Len()
		if len(p) > remain {
			l.buf.Write(p[:remain])
		} else {
			l.buf.Write(p)
		}
	}
	return len(p), nil
}

// runFFmpegAttempt starts ffmpeg and pipes its stdout to the client. Headers
// are only written once the first byte of output arrives, so that a failing
// attempt can still fall back to another encoder.
func runFFmpegAttempt(ctx context.Context, w http.ResponseWriter, ffmpeg string, args []string) (int64, error) {
	cmd := exec.CommandContext(ctx, ffmpeg, args...)
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return 0, err
	}
	errBuf := &bytes.Buffer{}
	cmd.Stderr = &limitedBuffer{buf: errBuf, max: 8192}
	if err := cmd.Start(); err != nil {
		return 0, err
	}
	flusher, _ := w.(http.Flusher)
	buf := make([]byte, 128*1024)
	var total int64
	headerSet := false
	var writeErr error
	for {
		nr, er := stdout.Read(buf)
		if nr > 0 {
			if !headerSet {
				setStreamHeaders(w)
				w.WriteHeader(200)
				headerSet = true
			}
			if _, ew := w.Write(buf[:nr]); ew != nil {
				writeErr = ew
				_ = cmd.Process.Kill()
				break
			}
			if flusher != nil {
				flusher.Flush()
			}
			total += int64(nr)
		}
		if er != nil {
			break
		}
	}
	waitErr := cmd.Wait()
	if total > 0 {
		if writeErr != nil {
			return total, nil // client disconnected; not an error
		}
		return total, nil
	}
	msg := strings.TrimSpace(errBuf.String())
	if msg == "" {
		msg = fmt.Sprint(waitErr)
	}
	return 0, errors.New(msg)
}
