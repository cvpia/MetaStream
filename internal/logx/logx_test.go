package logx

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestRedactionAndRing(t *testing.T) {
	dir := t.TempDir()
	var captured []Entry
	l := New(Options{
		Dir: dir, Level: LevelDebug, Console: false, File: true,
		RingSize: 10, MaxFileMB: 1, RetainDays: 7,
		Hooks: []Hook{func(e Entry) { captured = append(captured, e) }},
	})
	l.Info("auth", "login with cookie", map[string]any{
		"cookie": "UID=123; CID=456", "password": "s3cr3t",
		"url": "https://example.com/api?key=abc&page=1",
		"nested": map[string]any{"accessToken": "tok", "title": "测试"},
	})
	if len(captured) != 1 {
		t.Fatalf("expected 1 hooked entry, got %d", len(captured))
	}
	e := captured[0]
	if e.Fields["cookie"] != Masked || e.Fields["password"] != Masked {
		t.Fatalf("sensitive fields were not masked: %+v", e.Fields)
	}
	urlStr := e.Fields["url"].(string)
	if strings.Contains(urlStr, "abc") || !strings.Contains(urlStr, "page=1") {
		t.Fatalf("sensitive query param not redacted: %q", urlStr)
	}
	nested := e.Fields["nested"].(map[string]any)
	if nested["accessToken"] != Masked || nested["title"] != "测试" {
		t.Fatalf("nested redaction failed: %+v", nested)
	}
	ring := l.Ring(5)
	if len(ring) != 1 || ring[0].Category != "auth" {
		t.Fatalf("unexpected ring: %+v", ring)
	}
	path := filepath.Join(dir, "meta.log")
	b, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("log file missing: %v", err)
	}
	if !strings.Contains(string(b), `"level":"INFO"`) || strings.Contains(string(b), "s3cr3t") {
		t.Fatalf("unexpected JSONL content: %s", string(b))
	}
}

func TestRotateAndRetention(t *testing.T) {
	dir := t.TempDir()
	l := New(Options{Dir: dir, File: true, Console: false, MaxFileMB: 1, RetainDays: 1, MaxFiles: 3})
	l.Info("system", "first line")
	if err := l.Rotate(); err != nil {
		t.Fatalf("rotate failed: %v", err)
	}
	entries, err := os.ReadDir(dir)
	if err != nil {
		t.Fatal(err)
	}
	found := false
	for _, e := range entries {
		if strings.HasSuffix(e.Name(), ".log.gz") {
			found = true
		}
	}
	if !found {
		t.Fatalf("expected gzip archive after rotation, got %v", entries)
	}
	st := l.FileStats()
	if st["enabled"] != true || st["fileCount"].(int) < 1 {
		t.Fatalf("unexpected stats: %+v", st)
	}
	_ = time.Now()
}
