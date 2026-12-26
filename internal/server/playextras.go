package server

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os/exec"
	"strconv"
	"strings"
	"time"

	"meta/internal/media"
	"meta/internal/store"
)

func (s *Server) playFFmpeg(cfg store.Config) string {
	ffmpeg := strings.TrimSpace(cfg.Play.FFmpeg)
	if ffmpeg == "" {
		ffmpeg, _ = media.FindFFmpeg(cfg.Play.FFmpeg, cfg.Play.FFprobe)
	}
	return ffmpeg
}

// playInput resolves the ffmpeg input for an item: cached ISO path or 115 URL.
func (s *Server) playInput(ctx context.Context, cfg store.Config, item *store.LibItem) (string, bool, error) {
	if media.IsISO(item.FileName) {
		st := s.isoState(item, cfg)
		if !st.Cached {
			return "", true, errors.New("ISO 镜像尚未缓存到本地")
		}
		return st.Path, true, nil
	}
	u, err := s.downURL(ctx, cfg, item)
	if err != nil {
		return "", false, err
	}
	return u, false, nil
}

// handlePlayFrame grabs a single video frame as JPEG for the screenshot button.
func (s *Server) handlePlayFrame(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	item, cfg := s.findItem(id)
	if item == nil {
		writeErr(w, 404, "影视库中不存在该文件")
		return
	}
	ffmpeg := s.playFFmpeg(cfg)
	if ffmpeg == "" {
		writeErr(w, 500, "未找到 ffmpeg")
		return
	}
	q := r.URL.Query()
	t, _ := strconv.ParseFloat(q.Get("t"), 64)
	if t < 0 || t != t {
		t = 0
	}
	ctx, cancel := context.WithTimeout(r.Context(), 40*time.Second)
	defer cancel()
	input, iso, err := s.playInput(ctx, cfg, item)
	if err != nil {
		writeErr(w, 502, "获取播放源失败："+err.Error())
		return
	}
	args := []string{"-hide_banner", "-loglevel", "error", "-nostdin"}
	if t > 0.05 {
		args = append(args, "-ss", fmt.Sprintf("%.3f", t))
	}
	if !iso {
		args = append(args, "-probesize", "512K", "-analyzeduration", "512K", "-user_agent", playUA)
	}
	args = append(args, "-i", input, "-an", "-sn", "-dn", "-frames:v", "1", "-q:v", "2", "-f", "image2pipe", "-vcodec", "mjpeg", "pipe:1")

	cmd := exec.CommandContext(ctx, ffmpeg, args...)
	cmd.Env = media.CleanEnv()
	var stderr bytes.Buffer
	cmd.Stderr = &limitedBuffer{buf: &stderr, max: 4096}
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		writeErr(w, 500, "ffmpeg 启动失败："+err.Error())
		return
	}
	if err := cmd.Start(); err != nil {
		writeErr(w, 500, "ffmpeg 启动失败："+err.Error())
		return
	}
	img, _ := io.ReadAll(io.LimitReader(stdout, 16<<20))
	waitErr := cmd.Wait()
	if len(img) == 0 {
		msg := strings.TrimSpace(stderr.String())
		if msg == "" {
			msg = fmt.Sprint(waitErr)
		}
		writeErr(w, 502, "截图失败："+msg)
		return
	}
	w.Header().Set("Content-Type", "image/jpeg")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(200)
	_, _ = w.Write(img)
}
