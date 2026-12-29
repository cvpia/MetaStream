package server

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"runtime/debug"
	"strconv"
	"strings"
	"time"

	"meta/internal/logx"
	"meta/internal/store"
)

// initLogger wires the structured logger to rotating files and SQLite.
func (s *Server) initLogger() {
	lcfg := s.st.LogConfig()
	dir := filepath.Join(filepath.Dir(s.st.DBPath()), "logs")
	s.logger = logx.New(logx.Options{
		Dir:        dir,
		Level:      logx.ParseLevel(lcfg.Level),
		Console:    lcfg.Console,
		File:       lcfg.File,
		RingSize:   400,
		MaxFileMB:  lcfg.MaxFileMB,
		RetainDays: lcfg.RetainDays,
		MaxFiles:   60,
		BaseFields: map[string]any{"service": "metastream", "version": Version},
		Hooks:      []logx.Hook{func(e logx.Entry) { _ = s.st.InsertLog(e) }},
	})
	// Legacy log.Printf calls flow into the structured pipeline too.
	log.SetOutput(logx.NewWriter(s.logger, "legacy"))
	log.SetFlags(0)
	go s.logPruneLoop()
	s.logger.Info("system", "日志系统已初始化", map[string]any{
		"level": lcfg.Level, "file": lcfg.File, "dir": dir,
		"retainDays": lcfg.RetainDays, "maxFileMB": lcfg.MaxFileMB,
	})
}

func (s *Server) logPruneLoop() {
	ticker := time.NewTicker(6 * time.Hour)
	defer ticker.Stop()
	for range ticker.C {
		if err := s.st.PruneLogs(); err != nil {
			s.logger.Warn("logs", "清理过期日志失败", map[string]any{"error": err.Error()})
		}
	}
}

func (s *Server) log() *logx.Logger {
	if s.logger == nil {
		return logx.New(logx.Options{Level: logx.LevelInfo, Console: true})
	}
	return s.logger
}

type statusRecorder struct {
	http.ResponseWriter
	status int
	bytes  int64
}

func (r *statusRecorder) WriteHeader(code int) {
	if r.status == 0 {
		r.status = code
	}
	r.ResponseWriter.WriteHeader(code)
}

func (r *statusRecorder) Write(p []byte) (int, error) {
	if r.status == 0 {
		r.status = http.StatusOK
	}
	n, err := r.ResponseWriter.Write(p)
	r.bytes += int64(n)
	return n, err
}

func (r *statusRecorder) Unwrap() http.ResponseWriter { return r.ResponseWriter }

// Flush forwards streaming flushes (fMP4 playback) to the underlying writer.
func (r *statusRecorder) Flush() {
	if f, ok := r.ResponseWriter.(http.Flusher); ok {
		f.Flush()
	}
}

// requestLogger wraps auth middleware with request IDs, structured access logs
// and panic recovery with stack traces.
func (s *Server) requestLogger(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		reqID := strings.TrimSpace(r.Header.Get("X-Request-ID"))
		if reqID == "" {
			reqID = store.RandomHex(6)
		}
		w.Header().Set("X-Request-ID", reqID)
		rec := &statusRecorder{ResponseWriter: w}
		defer func() {
			if p := recover(); p != nil {
				stack := string(debug.Stack())
				status := http.StatusInternalServerError
				if rec.status == 0 {
					rec.status = status
				}
				s.log().Log(logx.LevelError, "panic", fmt.Sprintf("HTTP 请求异常: %v", p), map[string]any{
					"requestId": reqID, "method": r.Method, "path": logx.NormalizePath(r.URL.Path),
					"status": rec.status, "durationMs": time.Since(start).Milliseconds(),
					"trace": stack,
				})
				if rec.status < 500 {
					writeErr(rec, status, "服务内部错误，请查看日志中心")
				}
			}
			path := logx.NormalizePath(r.URL.Path)
			quiet := path == "/api/bootstrap" || strings.HasPrefix(path, "/api/img") ||
				strings.HasPrefix(path, "/api/logs") || path == "/api/library/status"
			level := logx.LevelInfo
			if quiet {
				level = logx.LevelDebug
			}
			if rec.status >= 500 {
				level = logx.LevelError
			} else if rec.status >= 400 {
				level = logx.LevelWarn
			}
			s.log().Log(level, "http", "HTTP 请求完成", map[string]any{
				"requestId": reqID, "method": r.Method, "path": path,
				"status": rec.status, "durationMs": time.Since(start).Milliseconds(),
				"ip": clientIP(r), "bytes": rec.bytes,
			})
		}()
		r = r.WithContext(context.WithValue(r.Context(), ctxKeyRequestID{}, reqID))
		next.ServeHTTP(rec, r)
	})
}

type ctxKeyRequestID struct{}

func requestIDFrom(r *http.Request) string {
	if r == nil {
		return ""
	}
	if v, ok := r.Context().Value(ctxKeyRequestID{}).(string); ok {
		return v
	}
	return ""
}

// ---------- Log API ----------

func (s *Server) handleLogsQuery(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	limit, _ := strconv.Atoi(q.Get("limit"))
	offset, _ := strconv.Atoi(q.Get("offset"))
	var since time.Time
	if v := strings.TrimSpace(q.Get("since")); v != "" {
		if d, err := time.ParseDuration(v); err == nil && d > 0 {
			since = time.Now().Add(-d)
		} else if t, err := time.Parse(time.RFC3339, v); err == nil {
			since = t
		}
	}
	rows, total, err := s.st.QueryLogs(store.LogQuery{
		Level: q.Get("level"), Category: q.Get("category"), Query: q.Get("q"),
		RequestID: q.Get("requestId"), Since: since, Limit: limit, Offset: offset,
	})
	if err != nil {
		writeErr(w, 500, "查询日志失败："+err.Error())
		return
	}
	stats, _ := s.st.LogStats()
	writeJSON(w, 200, map[string]any{
		"items": rows, "total": total, "limit": limit, "offset": offset,
		"stats": stats, "files": s.log().FileStats(), "config": s.st.LogConfig(),
		"ring": s.log().Ring(20),
	})
}

func (s *Server) handleLogsStats(w http.ResponseWriter, r *http.Request) {
	stats, err := s.st.LogStats()
	if err != nil {
		writeErr(w, 500, err.Error())
		return
	}
	writeJSON(w, 200, map[string]any{
		"stats": stats, "files": s.log().FileStats(), "config": s.st.LogConfig(),
	})
}

func (s *Server) handleLogsConfig(w http.ResponseWriter, r *http.Request) {
	if r.Method == http.MethodGet {
		writeJSON(w, 200, map[string]any{"config": s.st.LogConfig(), "files": s.log().FileStats()})
		return
	}
	var in store.LogConfig
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	cfg, err := s.st.SaveLogConfig(in)
	if err != nil {
		writeErr(w, 500, err.Error())
		return
	}
	s.logger.SetLevel(logx.ParseLevel(cfg.Level))
	s.logger.SetOutput(cfg.Console, cfg.File)
	s.log().Info("logs", "日志配置已更新", map[string]any{
		"level": cfg.Level, "console": cfg.Console, "file": cfg.File,
		"retainDays": cfg.RetainDays, "maxFileMB": cfg.MaxFileMB,
	})
	writeJSON(w, 200, map[string]any{"ok": true, "config": cfg})
}

func (s *Server) handleLogsDelete(w http.ResponseWriter, r *http.Request) {
	if err := s.st.DeleteLogs(); err != nil {
		writeErr(w, 500, err.Error())
		return
	}
	s.log().Warn("logs", "已清空 SQLite 日志索引", map[string]any{"ip": clientIP(r)})
	writeJSON(w, 200, map[string]any{"ok": true})
}

func (s *Server) handleLogsExport(w http.ResponseWriter, r *http.Request) {
	name := strings.TrimSpace(r.URL.Query().Get("file"))
	dir := filepath.Join(filepath.Dir(s.st.DBPath()), "logs")
	if name == "" || strings.ContainsAny(name, `/\`) || !strings.HasPrefix(name, "meta") {
		// Default: export current structured log rows as JSONL.
		rows, _, err := s.st.QueryLogs(store.LogQuery{Limit: 5000})
		if err != nil {
			writeErr(w, 500, err.Error())
			return
		}
		w.Header().Set("Content-Type", "application/x-ndjson; charset=utf-8")
		w.Header().Set("Content-Disposition", `attachment; filename="metastream-logs.jsonl"`)
		for _, row := range rows {
			b, _ := json.Marshal(row)
			_, _ = w.Write(append(b, '\n'))
		}
		return
	}
	full := filepath.Join(dir, name)
	if _, err := os.Stat(full); err != nil {
		writeErr(w, 404, "日志文件不存在")
		return
	}
	f, err := os.Open(full)
	if err != nil {
		writeErr(w, 500, err.Error())
		return
	}
	defer f.Close()
	if strings.HasSuffix(name, ".gz") {
		w.Header().Set("Content-Type", "application/gzip")
	} else {
		w.Header().Set("Content-Type", "application/x-ndjson; charset=utf-8")
	}
	w.Header().Set("Content-Disposition", fmt.Sprintf(`attachment; filename="%s"`, name))
	_, _ = io.Copy(w, f)
}

func (s *Server) handleLogsRotate(w http.ResponseWriter, r *http.Request) {
	if err := s.log().Rotate(); err != nil && !errors.Is(err, os.ErrNotExist) {
		writeErr(w, 500, err.Error())
		return
	}
	s.log().Info("logs", "已手动触发日志文件轮转")
	writeJSON(w, 200, map[string]any{"ok": true, "files": s.log().FileStats()})
}
