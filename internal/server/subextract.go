package server

import (
	"context"
	"fmt"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"meta/internal/media"
	"meta/internal/store"
)

// ---------- embedded subtitle extraction ----------

// Embedded subtitle tracks are collected by ffprobe (ProbeInfo.Subtitles) but
// dropped during playback (remux/transcode both use -sn). This module extracts
// one text subtitle track into a WebVTT file on demand, cached on disk keyed by
// item + track. Remote extraction must demux the whole container from 115, so
// it runs in the background: the first request starts the job and returns 202,
// clients poll until the file is ready; finished files are served forever.

type subExtractState struct {
	Status string `json:"status"` // running | done | failed
	Error  string `json:"error,omitempty"`
}

var subExtractMu sync.Mutex
var subExtracts = map[string]*subExtractState{}

// textSubtitleCodec whitelists ffmpeg text-based subtitle codecs; image-based
// tracks (PGS / VOB / DVB) cannot be converted to WebVTT.
func textSubtitleCodec(c string) bool {
	switch strings.ToLower(strings.TrimSpace(c)) {
	case "subrip", "srt", "ass", "ssa", "webvtt", "mov_text", "text", "sami",
		"realtext", "stl", "pjs", "vplayer", "jacosub", "mpsub", "microdvd",
		"subviewer", "subviewer1", "libzvbi_teletext", "vtt":
		return true
	}
	return false
}

func (s *Server) subCacheDir() string {
	dir := strings.TrimSpace(s.cfg().Play.CacheDir)
	if dir == "" {
		dir = "./data/cache"
	}
	return filepath.Join(dir, "subs")
}

func (s *Server) subCachePath(itemID string, sidx int) string {
	id := strings.Map(func(r rune) rune {
		if r >= 'a' && r <= 'z' || r >= 'A' && r <= 'Z' || r >= '0' && r <= '9' || r == '-' || r == '_' {
			return r
		}
		return '_'
	}, itemID)
	return filepath.Join(s.subCacheDirSafe(), fmt.Sprintf("%s.s%d.vtt", id, sidx))
}

func (s *Server) subCacheDirSafe() string {
	dir := s.subCacheDir()
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return "./data/cache/subs"
	}
	return dir
}

// handleSubTracks lists the embedded subtitle streams of a library item.
func (s *Server) handleSubTracks(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	item, cfg := s.findItem(id)
	if item == nil {
		writeErr(w, 404, "影视库中不存在该文件")
		return
	}
	entry := s.cachedProbe(item)
	if entry == nil || entry.probe == nil {
		// Kick off background probing so the next call can list tracks.
		s.startBackgroundProbe(item, cfg)
		writeJSON(w, 200, map[string]any{"tracks": []any{}, "probing": true})
		return
	}
	type track struct {
		Index  int    `json:"index"` // position among subtitle streams (0-based)
		Codec  string `json:"codec,omitempty"`
		Lang   string `json:"lang,omitempty"`
		Title  string `json:"title,omitempty"`
		Usable bool   `json:"usable"` // false = image-based (PGS/VOB/DVB), cannot extract
	}
	out := []track{}
	for i, sub := range entry.probe.Subtitles {
		out = append(out, track{
			Index:  i,
			Codec:  sub.CodecName,
			Lang:   sub.Language,
			Title:  sub.Title,
			Usable: textSubtitleCodec(sub.CodecName),
		})
	}
	writeJSON(w, 200, map[string]any{"tracks": out})
}

// handleSubExtract serves an extracted WebVTT track, starting the extraction
// job on first use and reporting 202 while it runs.
func (s *Server) handleSubExtract(w http.ResponseWriter, r *http.Request) {
	if idn := s.currentIdentity(r); !idn.CanRelay() {
		writeErr(w, 403, "当前账号未开通 NAS 纯转发权限")
		return
	}
	id := r.PathValue("id")
	sidxStr := r.PathValue("sidx")
	var sidx int
	if _, err := fmt.Sscanf(sidxStr, "%d", &sidx); err != nil || sidx < 0 {
		writeErr(w, 400, "字幕轨序号无效")
		return
	}
	item, cfg := s.findItem(id)
	if item == nil {
		writeErr(w, 404, "影视库中不存在该文件")
		return
	}
	entry := s.cachedProbe(item)
	if entry == nil || entry.probe == nil || sidx >= len(entry.probe.Subtitles) {
		writeErr(w, 404, "媒体信息尚未就绪或字幕轨不存在")
		return
	}
	sub := entry.probe.Subtitles[sidx]
	if !textSubtitleCodec(sub.CodecName) {
		writeErr(w, 400, "该字幕轨是图形字幕（PGS/VOB/DVB），无法提取为文本字幕")
		return
	}
	outPath := s.subCachePath(id, sidx)
	if data, err := os.ReadFile(outPath); err == nil {
		w.Header().Set("Content-Type", "text/vtt; charset=utf-8")
		w.Header().Set("Cache-Control", "public, max-age=604800")
		w.Header().Set("Access-Control-Allow-Origin", "*")
		_, _ = w.Write(data)
		return
	}

	key := id + "\x00" + sidxStr
	subExtractMu.Lock()
	st := subExtracts[key]
	if st != nil && st.Status == "running" {
		subExtractMu.Unlock()
		writeJSON(w, http.StatusAccepted, map[string]any{"status": "running"})
		return
	}
	// Fresh attempt (also covers a previous failure).
	subExtracts[key] = &subExtractState{Status: "running"}
	subExtractMu.Unlock()

	go s.runSubExtract(id, sidx, sub, item, cfg, outPath, key)
	writeJSON(w, http.StatusAccepted, map[string]any{"status": "running", "message": "字幕提取已开始，首次需要读取整个文件，请稍候"})
}

// runSubExtract pulls the 115 download URL (or the cached ISO path), extracts
// one subtitle track as WebVTT and moves it into the cache atomically.
func (s *Server) runSubExtract(id string, sidx int, sub media.StreamInfo, item *store.LibItem, cfg store.Config, outPath, key string) {
	log := s.log()
	fail := func(err error) {
		subExtractMu.Lock()
		subExtracts[key] = &subExtractState{Status: "failed", Error: err.Error()}
		subExtractMu.Unlock()
		log.Warn("subtitle", "内封字幕提取失败", map[string]any{"item": id, "track": sidx, "error": err.Error()})
	}

	ffmpeg := strings.TrimSpace(cfg.Play.FFmpeg)
	if ffmpeg == "" {
		ffmpeg, _ = media.FindFFmpeg(cfg.Play.FFmpeg, cfg.Play.FFprobe)
	}
	if ffmpeg == "" {
		fail(fmt.Errorf("未找到 ffmpeg"))
		return
	}

	var input string
	remote := true
	if media.IsISO(item.FileName) {
		st := s.isoState(item, cfg)
		if !st.Cached || st.Path == "" {
			s.startISODownload(item, cfg)
			fail(fmt.Errorf("ISO 需先缓存完成后才能提取字幕"))
			return
		}
		input = st.Path
		remote = false
	} else {
		if strings.TrimSpace(cfg.Pan115.Cookie) == "" {
			fail(fmt.Errorf("未登录 115 网盘"))
			return
		}
		ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
		u, err := s.downURL(ctx, cfg, item)
		cancel()
		if err != nil {
			fail(fmt.Errorf("获取 115 下载地址失败: %w", err))
			return
		}
		input = u
	}

	tmp := outPath + ".part"
	_ = os.Remove(tmp)
	args := []string{"-hide_banner", "-loglevel", "error", "-nostdin", "-y"}
	if remote {
		args = append(args, "-user_agent", playUA)
	}
	args = append(args,
		"-probesize", "8M", "-analyzeduration", "8M",
		"-i", input,
		"-map", fmt.Sprintf("0:s:%d", sidx),
		"-c:s", "webvtt", tmp,
	)
	// Remote extraction demuxes the whole container; allow up to 30 minutes.
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Minute)
	defer cancel()
	cmd := exec.CommandContext(ctx, ffmpeg, args...)
	cmd.Env = media.CleanEnv()
	if err := cmd.Run(); err != nil {
		_ = os.Remove(tmp)
		fail(fmt.Errorf("ffmpeg 提取失败: %v", err))
		return
	}
	if err := os.Rename(tmp, outPath); err != nil {
		fail(err)
		return
	}
	subExtractMu.Lock()
	subExtracts[key] = &subExtractState{Status: "done"}
	// Keep the map small: successful extractions are cached files on disk, no
	// need to remember state beyond signaling the current pollers.
	time.AfterFunc(2*time.Minute, func() {
		subExtractMu.Lock()
		if cur := subExtracts[key]; cur != nil && cur.Status == "done" {
			delete(subExtracts, key)
		}
		subExtractMu.Unlock()
	})
	subExtractMu.Unlock()
	log.Info("subtitle", "内封字幕提取完成", map[string]any{
		"item": id, "track": sidx, "lang": sub.Language, "codec": sub.CodecName,
	})
}
