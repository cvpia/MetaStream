package logx

import (
	"compress/gzip"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
)

// rotator writes JSONL records to <dir>/meta.log and rotates by local calendar
// day or size cap. Rotated files are gzip-compressed and pruned by age/count.
// Files are opened per write so Windows never holds a lock on test/temp dirs.
type rotator struct {
	mu         sync.Mutex
	dir        string
	base       string
	maxBytes   int64
	retainDays int
	maxFiles   int
	day        string
	size       int64
	stop       chan struct{}
}

func newRotator(dir string, maxMB, retainDays, maxFiles int) (*rotator, error) {
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return nil, err
	}
	r := &rotator{
		dir:        dir,
		base:       "meta.log",
		maxBytes:   int64(maxMB) * 1024 * 1024,
		retainDays: retainDays,
		maxFiles:   maxFiles,
		day:        time.Now().Format("2006-01-02"),
		stop:       make(chan struct{}),
	}
	if info, err := os.Stat(filepath.Join(dir, r.base)); err == nil {
		r.size = info.Size()
	}
	go r.cleanupLoop()
	return r, nil
}

func (r *rotator) Write(p []byte) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	day := time.Now().Format("2006-01-02")
	if day != r.day {
		if err := r.rotateLocked(); err != nil {
			return err
		}
		r.day = day
	}
	src := filepath.Join(r.dir, r.base)
	if r.size > 0 && r.size+int64(len(p)) > r.maxBytes {
		if err := r.rotateLocked(); err != nil {
			return err
		}
	}
	f, err := os.OpenFile(src, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o644)
	if err != nil {
		return err
	}
	_, err = f.Write(p)
	_ = f.Close()
	if err == nil {
		r.size += int64(len(p))
	} else if info, serr := os.Stat(src); serr == nil {
		r.size = info.Size()
	}
	return err
}

// Rotate forces rotation of the current log file.
func (r *rotator) Rotate() error {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.size == 0 {
		return nil
	}
	return r.rotateLocked()
}

func (r *rotator) rotateLocked() error {
	src := filepath.Join(r.dir, r.base)
	info, err := os.Stat(src)
	if err != nil {
		r.size = 0
		return nil
	}
	if info.Size() == 0 {
		return nil
	}
	stamp := time.Now().Format("2006-01-02_150405")
	dst := filepath.Join(r.dir, fmt.Sprintf("meta-%s.log.gz", stamp))
	if _, err := os.Stat(dst); err == nil {
		dst = filepath.Join(r.dir, fmt.Sprintf("meta-%s-%d.log.gz", stamp, time.Now().Nanosecond()))
	}
	if err := gzipFile(src, dst); err != nil {
		return err
	}
	_ = os.Remove(src)
	r.size = 0
	r.pruneLocked()
	return nil
}

func gzipFile(src, dst string) error {
	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()
	out, err := os.OpenFile(dst, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o644)
	if err != nil {
		return err
	}
	gz := gzip.NewWriter(out)
	if _, err := io.Copy(gz, in); err != nil {
		gz.Close()
		out.Close()
		return err
	}
	if err := gz.Close(); err != nil {
		out.Close()
		return err
	}
	return out.Close()
}

func (r *rotator) pruneLocked() {
	entries, err := os.ReadDir(r.dir)
	if err != nil {
		return
	}
	cutoff := time.Now().Add(-time.Duration(r.retainDays) * 24 * time.Hour)
	var archives []string
	for _, e := range entries {
		if e.IsDir() || !strings.HasPrefix(e.Name(), "meta-") || !strings.HasSuffix(e.Name(), ".log.gz") {
			continue
		}
		archives = append(archives, e.Name())
		info, err := e.Info()
		if err == nil && info.ModTime().Before(cutoff) {
			_ = os.Remove(filepath.Join(r.dir, e.Name()))
		}
	}
	sort.Strings(archives)
	for len(archives) > r.maxFiles {
		old := archives[0]
		archives = archives[1:]
		_ = os.Remove(filepath.Join(r.dir, old))
	}
}

func (r *rotator) cleanupLoop() {
	ticker := time.NewTicker(6 * time.Hour)
	defer ticker.Stop()
	for {
		select {
		case <-ticker.C:
			r.mu.Lock()
			r.pruneLocked()
			r.mu.Unlock()
		case <-r.stop:
			return
		}
	}
}

// Close stops background cleanup. No file handle is held open.
func (r *rotator) Close() error {
	select {
	case <-r.stop:
	default:
		close(r.stop)
	}
	return nil
}

// Stats returns log file inventory and total on-disk size.
func (r *rotator) Stats() map[string]any {
	r.mu.Lock()
	defer r.mu.Unlock()
	entries, err := os.ReadDir(r.dir)
	files := []map[string]any{}
	var total int64
	if err == nil {
		for _, e := range entries {
			if e.IsDir() || !strings.HasPrefix(e.Name(), "meta") || (!strings.HasSuffix(e.Name(), ".log") && !strings.HasSuffix(e.Name(), ".log.gz")) {
				continue
			}
			info, err := e.Info()
			if err != nil {
				continue
			}
			total += info.Size()
			files = append(files, map[string]any{
				"name": e.Name(), "size": info.Size(), "modifiedAt": info.ModTime(),
			})
		}
	}
	sort.Slice(files, func(i, j int) bool {
		return files[i]["name"].(string) > files[j]["name"].(string)
	})
	return map[string]any{
		"enabled":    true,
		"dir":        r.dir,
		"totalBytes": total,
		"fileCount":  len(files),
		"files":      files,
	}
}
