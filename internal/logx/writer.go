package logx

import (
	"bytes"
	"strings"
	"sync"
)

// Writer adapts standard library log.Printf output into structured entries.
// It lets legacy subsystems participate in rotation, retention and SQLite
// search without rewriting every call site at once.
type Writer struct {
	mu     sync.Mutex
	log    *Logger
	cat    string
	buf    bytes.Buffer
}

func NewWriter(l *Logger, category string) *Writer {
	return &Writer{log: l, cat: category}
}

func (w *Writer) Write(p []byte) (int, error) {
	w.mu.Lock()
	defer w.mu.Unlock()
	n := len(p)
	w.buf.Write(p)
	for {
		s := w.buf.String()
		i := strings.IndexByte(s, '\n')
		if i < 0 {
			break
		}
		line := strings.TrimSpace(s[:i])
		w.buf.Reset()
		w.buf.WriteString(s[i+1:])
		if line == "" {
			continue
		}
		level := LevelInfo
		if strings.Contains(line, "failed") || strings.Contains(line, "error") || strings.Contains(line, "失败") {
			level = LevelWarn
		}
		w.log.Log(level, w.cat, line)
	}
	return n, nil
}
