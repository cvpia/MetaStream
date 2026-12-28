package server

import (
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"

	"meta/internal/store"
)

// maxBgImageBytes caps a custom background upload (12 MB).
const maxBgImageBytes = 12 << 20

var bgImageExts = map[string]string{
	"image/jpeg": ".jpg",
	"image/png":  ".png",
	"image/webp": ".webp",
	"image/gif":  ".gif",
}

// uiDir returns <data>/ui where user-uploaded appearance assets live.
func (s *Server) uiDir() string {
	return filepath.Join(filepath.Dir(s.st.DBPath()), "ui")
}

// bgFiles lists all stored background images (at most one is kept).
func (s *Server) bgFiles() []string {
	files, _ := filepath.Glob(filepath.Join(s.uiDir(), "bg-*.*"))
	return files
}

func (s *Server) removeBgFiles() {
	for _, f := range s.bgFiles() {
		_ = os.Remove(f)
	}
}

func (s *Server) currentBgFile() string {
	for _, f := range s.bgFiles() {
		if st, err := os.Stat(f); err == nil && !st.IsDir() && st.Size() > 0 {
			return f
		}
	}
	return ""
}

func bgContentType(ext string) string {
	switch strings.ToLower(ext) {
	case ".jpg", ".jpeg":
		return "image/jpeg"
	case ".png":
		return "image/png"
	case ".webp":
		return "image/webp"
	case ".gif":
		return "image/gif"
	}
	return "application/octet-stream"
}

// handleUIBackgroundUpload accepts a multipart "file" field (jpg/png/webp/gif,
// max 12MB), stores it under <data>/ui and enables the liquid-glass skin.
func (s *Server) handleUIBackgroundUpload(w http.ResponseWriter, r *http.Request) {
	r.Body = http.MaxBytesReader(w, r.Body, maxBgImageBytes+(1<<20))
	if err := r.ParseMultipartForm(maxBgImageBytes); err != nil {
		writeErr(w, http.StatusRequestEntityTooLarge, "上传内容过大或格式错误（背景图最大 12MB）")
		return
	}
	f, _, err := r.FormFile("file")
	if err != nil {
		writeErr(w, http.StatusBadRequest, "请选择要上传的背景图文件")
		return
	}
	defer f.Close()
	data, err := io.ReadAll(io.LimitReader(f, maxBgImageBytes+1))
	if err != nil || len(data) == 0 {
		writeErr(w, http.StatusBadRequest, "读取上传文件失败")
		return
	}
	if len(data) > maxBgImageBytes {
		writeErr(w, http.StatusRequestEntityTooLarge, "背景图不能超过 12MB")
		return
	}
	ct := http.DetectContentType(data)
	ext, ok := bgImageExts[ct]
	if !ok {
		writeErr(w, http.StatusBadRequest, "仅支持 JPG / PNG / WebP / GIF 图片")
		return
	}
	if err := os.MkdirAll(s.uiDir(), 0o755); err != nil {
		writeErr(w, http.StatusInternalServerError, "创建背景图目录失败")
		return
	}
	token := store.RandomHex(6)
	name := "bg-" + token + ext
	s.removeBgFiles()
	if err := os.WriteFile(filepath.Join(s.uiDir(), name), data, 0o644); err != nil {
		writeErr(w, http.StatusInternalServerError, "写入背景图失败")
		return
	}
	_ = s.st.Update(func(d *store.Data) { d.Config.UI.BgImage = token })
	s.log().Info("audit", "已上传自定义背景图并启用液态玻璃主题", map[string]any{
		"file": name, "bytes": len(data), "contentType": ct,
	})
	writeJSON(w, 200, map[string]any{"ok": true, "ui": s.cfg().UI})
}

// handleUIBackground serves the current background image. The URL embeds the
// config token (?v=...) so browsers may cache it aggressively.
func (s *Server) handleUIBackground(w http.ResponseWriter, r *http.Request) {
	fp := s.currentBgFile()
	if fp == "" {
		writeErr(w, http.StatusNotFound, "尚未设置背景图")
		return
	}
	f, err := os.Open(fp)
	if err != nil {
		writeErr(w, http.StatusNotFound, "背景图不存在")
		return
	}
	defer f.Close()
	st, err := f.Stat()
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "读取背景图失败")
		return
	}
	w.Header().Set("Content-Type", bgContentType(filepath.Ext(fp)))
	w.Header().Set("Cache-Control", "private, max-age=31536000, immutable")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	http.ServeContent(w, r, filepath.Base(fp), st.ModTime(), f)
}

// handleUIBackgroundDelete removes the custom background and returns to the
// normal skin.
func (s *Server) handleUIBackgroundDelete(w http.ResponseWriter, r *http.Request) {
	s.removeBgFiles()
	_ = s.st.Update(func(d *store.Data) { d.Config.UI.BgImage = "" })
	s.log().Info("audit", "已移除自定义背景图", nil)
	writeJSON(w, 200, map[string]any{"ok": true, "ui": s.cfg().UI})
}
