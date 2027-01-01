// Package logx provides structured, leveled, redacted logging with rotating
// JSONL files, an in-memory ring buffer and pluggable persistence hooks.
package logx

import (
	"encoding/json"
	"fmt"
	"net/url"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
)

// Level is a numeric severity; higher is more severe.
type Level int

const (
	LevelDebug Level = 10
	LevelInfo  Level = 20
	LevelWarn  Level = 30
	LevelError Level = 40
	LevelFatal Level = 50
)

func (l Level) String() string {
	switch l {
	case LevelDebug:
		return "DEBUG"
	case LevelInfo:
		return "INFO"
	case LevelWarn:
		return "WARN"
	case LevelError:
		return "ERROR"
	case LevelFatal:
		return "FATAL"
	default:
		return "INFO"
	}
}

// ParseLevel accepts case-insensitive level names and numeric strings.
func ParseLevel(s string) Level {
	switch strings.ToUpper(strings.TrimSpace(s)) {
	case "DEBUG", "TRACE", "10":
		return LevelDebug
	case "WARN", "WARNING", "30":
		return LevelWarn
	case "ERROR", "ERR", "40":
		return LevelError
	case "FATAL", "50":
		return LevelFatal
	default:
		return LevelInfo
	}
}

// Entry is one structured log record.
type Entry struct {
	Time       time.Time      `json:"time"`
	Level      string         `json:"level"`
	Category   string         `json:"category"`
	Message    string         `json:"message"`
	RequestID  string         `json:"requestId,omitempty"`
	Method     string         `json:"method,omitempty"`
	Path       string         `json:"path,omitempty"`
	Status     int            `json:"status,omitempty"`
	DurationMs int64          `json:"durationMs,omitempty"`
	IP         string         `json:"ip,omitempty"`
	Fields     map[string]any `json:"fields,omitempty"`
	Error      string         `json:"error,omitempty"`
	Trace      string         `json:"trace,omitempty"`
}

// Hook receives every emitted entry (used to persist records into SQLite).
type Hook func(Entry)

// Options configures a Logger.
type Options struct {
	Dir         string // directory for rotated JSONL files
	Level       Level
	Console     bool
	File        bool
	RingSize    int
	MaxFileMB   int
	RetainDays  int
	MaxFiles    int
	BaseFields  map[string]any
	Hooks       []Hook
}

// Logger is safe for concurrent use.
type Logger struct {
	mu         sync.Mutex
	wmu        *sync.Mutex // serializes file writes separately from ring/state
	level      Level
	console    bool
	file       bool
	rot        *rotator
	ring       []Entry
	ringSize   int
	baseFields map[string]any
	hooks      []Hook
}

var sensitiveKeys = map[string]bool{
	"password": true, "passwd": true, "pwd": true, "cookie": true, "secret": true,
	"token": true, "accesstoken": true, "access_token": true, "csrf": true, "csrftoken": true,
	"apikey": true, "api_key": true, "subkey": true, "sub_key": true, "authorization": true,
	"set-cookie": true, "access_ticket": true, "accessticket": true, "salt": true,
	"passwordhash": true, "password_hash": true, "privatekey": true,
}

// Masked is the replacement shown for sensitive values.
const Masked = "***"

// sanitizeQuery removes credentials from URLs embedded in messages/fields.
var sensitiveQueryKeys = map[string]bool{
	"key": true, "token": true, "access_ticket": true, "password": true, "secret": true, "cookie": true,
}

func sanitizeString(s string) string {
	if !strings.Contains(s, "://") && !strings.Contains(s, "?") {
		return s
	}
	// Redact sensitive query parameters while leaving the URL readable.
	var b strings.Builder
	pos := 0
	for {
		i := strings.Index(s[pos:], "?")
		if i < 0 {
			b.WriteString(s[pos:])
			break
		}
		i += pos
		b.WriteString(s[pos : i+1])
		j := i + 1
		for j < len(s) && s[j] != ' ' && s[j] != '"' && s[j] != '\'' && s[j] != '\n' {
			end := j
			for end < len(s) && s[end] != '&' && s[end] != ' ' && s[end] != '"' && s[end] != '\'' && s[end] != '\n' {
				end++
			}
			seg := s[j:end]
			if k, _, ok := strings.Cut(seg, "="); ok {
				if sensitiveQueryKeys[strings.ToLower(k)] {
					seg = k + "=" + Masked
				}
			}
			b.WriteString(seg)
			j = end
			if j < len(s) && s[j] == '&' {
				b.WriteByte('&')
				j++
			} else {
				break
			}
		}
		pos = j
	}
	return b.String()
}

func redact(v any, depth int) any {
	if depth > 4 {
		return "[truncated]"
	}
	switch x := v.(type) {
	case map[string]any:
		out := make(map[string]any, len(x))
		for k, val := range x {
			if sensitiveKeys[strings.ToLower(strings.ReplaceAll(k, "-", ""))] {
				out[k] = Masked
			} else {
				out[k] = redact(val, depth+1)
			}
		}
		return out
	case []any:
		out := make([]any, len(x))
		for i, val := range x {
			out[i] = redact(val, depth+1)
		}
		return out
	case string:
		return sanitizeString(x)
	case error:
		if x == nil {
			return nil
		}
		return sanitizeString(x.Error())
	default:
		return v
	}
}

func redactFields(fields map[string]any) map[string]any {
	if len(fields) == 0 {
		return nil
	}
	out := make(map[string]any, len(fields))
	for k, v := range fields {
		if sensitiveKeys[strings.ToLower(strings.ReplaceAll(k, "-", ""))] {
			out[k] = Masked
		} else {
			out[k] = redact(v, 0)
		}
	}
	return out
}

// New builds a Logger. Options with zero values get safe defaults.
func New(opt Options) *Logger {
	if opt.Level == 0 {
		opt.Level = LevelInfo
	}
	if opt.RingSize <= 0 {
		opt.RingSize = 400
	}
	if opt.MaxFileMB <= 0 {
		opt.MaxFileMB = 20
	}
	if opt.RetainDays <= 0 {
		opt.RetainDays = 30
	}
	if opt.MaxFiles <= 0 {
		opt.MaxFiles = 30
	}
	l := &Logger{
		wmu:        &sync.Mutex{},
		level:      opt.Level,
		console:    opt.Console,
		file:       opt.File && opt.Dir != "",
		ringSize:   opt.RingSize,
		baseFields: redactFields(opt.BaseFields),
		hooks:      append([]Hook(nil), opt.Hooks...),
	}
	if l.file {
		r, err := newRotator(opt.Dir, opt.MaxFileMB, opt.RetainDays, opt.MaxFiles)
		if err != nil {
			l.file = false
		} else {
			l.rot = r
		}
	}
	return l
}

// SetLevel changes the minimum emitted level at runtime.
func (l *Logger) SetLevel(level Level) {
	l.mu.Lock()
	l.level = level
	l.mu.Unlock()
}

// SetOutput toggles console / file sinks at runtime.
func (l *Logger) SetOutput(console, file bool) {
	l.mu.Lock()
	l.console = console
	if file && l.rot == nil {
		l.file = true
	}
	l.file = file && l.rot != nil
	l.mu.Unlock()
}

// SetHooks replaces the persistence hooks.
func (l *Logger) SetHooks(hooks ...Hook) {
	l.mu.Lock()
	l.hooks = append([]Hook(nil), hooks...)
	l.mu.Unlock()
}

// With returns a child logger carrying extra structured fields.
func (l *Logger) With(fields map[string]any) *Logger {
	base := map[string]any{}
	l.mu.Lock()
	for k, v := range l.baseFields {
		base[k] = v
	}
	for k, v := range fields {
		base[k] = v
	}
	l.mu.Unlock()
	return &Logger{
		wmu:        l.wmu,
		level:      l.level,
		console:    l.console,
		file:       l.file,
		rot:        l.rot,
		ringSize:   l.ringSize,
		ring:       l.Ring(50),
		baseFields: redactFields(base),
		hooks:      l.hooks,
	}
}

// Log emits one structured entry.
func (l *Logger) Log(level Level, category, message string, fields ...map[string]any) {
	if level < l.level {
		return
	}
	e := Entry{
		Time:     time.Now(),
		Level:    level.String(),
		Category: category,
		Message:  sanitizeString(message),
	}
	for _, f := range fields {
		for k, v := range f {
			if e.Fields == nil {
				e.Fields = map[string]any{}
			}
			e.Fields[k] = v
		}
	}
	if len(l.baseFields) > 0 {
		if e.Fields == nil {
			e.Fields = map[string]any{}
		}
		for k, v := range l.baseFields {
			if _, exists := e.Fields[k]; !exists {
				e.Fields[k] = v
			}
		}
	}
	e.Fields = redactFields(e.Fields)
	// Serialize outside the state lock so ring readers / other goroutines are
	// not stalled by JSON encoding.
	b, _ := json.Marshal(e)

	l.mu.Lock()
	if level < l.level {
		l.mu.Unlock()
		return
	}
	l.ring = append(l.ring, e)
	if len(l.ring) > l.ringSize {
		l.ring = append([]Entry(nil), l.ring[len(l.ring)-l.ringSize:]...)
	}
	rot := l.rot
	writeFile := l.file && rot != nil
	console := l.console
	hooks := append([]Hook(nil), l.hooks...)
	l.mu.Unlock()

	if writeFile {
		// File I/O runs outside l.mu; a shared write mutex keeps JSONL lines
		// from interleaving across goroutines.
		if l.wmu != nil {
			l.wmu.Lock()
		}
		_ = rot.Write(append(b, '\n'))
		if l.wmu != nil {
			l.wmu.Unlock()
		}
	}
	if console {
		fmt.Print(formatConsole(e))
	}
	for _, h := range hooks {
		h(e)
	}
}

func (l *Logger) Debug(cat, msg string, fields ...map[string]any) { l.Log(LevelDebug, cat, msg, fields...) }
func (l *Logger) Info(cat, msg string, fields ...map[string]any)  { l.Log(LevelInfo, cat, msg, fields...) }
func (l *Logger) Warn(cat, msg string, fields ...map[string]any)  { l.Log(LevelWarn, cat, msg, fields...) }
func (l *Logger) Error(cat, msg string, err error, fields ...map[string]any) {
	f := append([]map[string]any(nil), fields...)
	if err != nil {
		f = append(f, map[string]any{"error": err.Error()})
	}
	l.Log(LevelError, cat, msg, f...)
}
func (l *Logger) Fatal(cat, msg string, err error, fields ...map[string]any) {
	f := append([]map[string]any(nil), fields...)
	if err != nil {
		f = append(f, map[string]any{"error": err.Error()})
	}
	l.Log(LevelFatal, cat, msg, f...)
}

// Ring returns the most recent n entries, newest first.
func (l *Logger) Ring(n int) []Entry {
	l.mu.Lock()
	defer l.mu.Unlock()
	if n <= 0 || n > len(l.ring) {
		n = len(l.ring)
	}
	out := make([]Entry, 0, n)
	for i := len(l.ring) - 1; i >= len(l.ring)-n; i-- {
		out = append(out, l.ring[i])
	}
	return out
}

// FileStats summarizes log files on disk.
func (l *Logger) FileStats() map[string]any {
	l.mu.Lock()
	rot := l.rot
	l.mu.Unlock()
	if rot == nil {
		return map[string]any{"enabled": false, "files": []string{}, "totalBytes": int64(0)}
	}
	return rot.Stats()
}

// Rotate forces a log file rotation (used by settings / maintenance).
func (l *Logger) Rotate() error {
	l.mu.Lock()
	rot := l.rot
	l.mu.Unlock()
	if rot == nil {
		return nil
	}
	if l.wmu != nil {
		l.wmu.Lock()
		defer l.wmu.Unlock()
	}
	return rot.Rotate()
}

func formatConsole(e Entry) string {
	var b strings.Builder
	b.WriteString(e.Time.Format("2006-01-02 15:04:05.000"))
	b.WriteByte(' ')
	b.WriteString(fmt.Sprintf("%-5s", e.Level))
	b.WriteString(" [")
	b.WriteString(e.Category)
	b.WriteString("] ")
	b.WriteString(e.Message)
	var extra []string
	if e.RequestID != "" {
		extra = append(extra, "req="+e.RequestID)
	}
	if e.Method != "" || e.Path != "" {
		extra = append(extra, e.Method+" "+e.Path)
	}
	if e.Status > 0 {
		extra = append(extra, fmt.Sprintf("status=%d", e.Status))
	}
	if e.DurationMs > 0 {
		extra = append(extra, fmt.Sprintf("ms=%d", e.DurationMs))
	}
	if e.Error != "" {
		extra = append(extra, "err="+e.Error)
	}
	if len(e.Fields) > 0 {
		keys := make([]string, 0, len(e.Fields))
		for k := range e.Fields {
			keys = append(keys, k)
		}
		sort.Strings(keys)
		for _, k := range keys {
			v := e.Fields[k]
			if s, ok := v.(string); ok && s == "" {
				continue
			}
			if raw, err := json.Marshal(v); err == nil {
				extra = append(extra, k+"="+string(raw))
			}
		}
	}
	if len(extra) > 0 {
		b.WriteString(" | ")
		b.WriteString(strings.Join(extra, " "))
	}
	b.WriteByte('\n')
	return b.String()
}

// NormalizePath strips query strings from recorded paths to keep logs tidy.
func NormalizePath(p string) string {
	if u, err := url.Parse(p); err == nil {
		return u.Path
	}
	return filepath.Clean(p)
}
