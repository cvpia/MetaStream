package server

import (
	"compress/gzip"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"testing/fstest"
)

func TestServeStaticAssetETagAndGzip(t *testing.T) {
	content := strings.Repeat("console.log('meta');\n", 50)
	sub := fstest.MapFS{"static-etag-test.js": &fstest.MapFile{Data: []byte(content)}}
	rec := httptest.NewRecorder()
	req := httptest.NewRequest(http.MethodGet, "/static-etag-test.js", nil)
	req.Header.Set("Accept-Encoding", "gzip")
	serveStaticAsset(rec, req, sub, "static-etag-test.js")
	if rec.Code != http.StatusOK || rec.Header().Get("Content-Encoding") != "gzip" || rec.Header().Get("ETag") == "" {
		t.Fatalf("unexpected response: code=%d headers=%v", rec.Code, rec.Header())
	}
	gz, err := gzip.NewReader(rec.Body)
	if err != nil {
		t.Fatal(err)
	}
	body, err := io.ReadAll(gz)
	_ = gz.Close()
	if err != nil || string(body) != content {
		t.Fatalf("gzip body mismatch: err=%v len=%d", err, len(body))
	}
	rec2 := httptest.NewRecorder()
	req2 := httptest.NewRequest(http.MethodGet, "/static-etag-test.js", nil)
	req2.Header.Set("If-None-Match", rec.Header().Get("ETag"))
	serveStaticAsset(rec2, req2, sub, "static-etag-test.js")
	if rec2.Code != http.StatusNotModified {
		t.Fatalf("expected 304, got %d", rec2.Code)
	}
}

type flushRecorder struct {
	*httptest.ResponseRecorder
	flushed bool
}

func (f *flushRecorder) Flush() {
	f.flushed = true
	f.ResponseRecorder.Flush()
}

func TestStatusRecorderFlushesStream(t *testing.T) {
	base := &flushRecorder{ResponseRecorder: httptest.NewRecorder()}
	var w http.ResponseWriter = &statusRecorder{ResponseWriter: base}
	flusher, ok := w.(http.Flusher)
	if !ok {
		t.Fatal("statusRecorder must implement http.Flusher")
	}
	flusher.Flush()
	if !base.flushed {
		t.Fatal("Flush was not forwarded")
	}
}
