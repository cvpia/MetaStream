package server

import (
	"bytes"
	"context"
	"io"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"golift.io/udf"

	"meta/internal/store"
)

func rangeTestServer(t *testing.T, data []byte) *httptest.Server {
	t.Helper()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.ServeContent(w, r, "movie.iso", time.Time{}, bytes.NewReader(data))
	}))
	t.Cleanup(srv.Close)
	return srv
}

func newTestRangeReader(s *Server, url string, size int64) *isoRangeReader {
	item := store.LibItem{ID: "iso1", PickCode: "pc-iso", FileName: "movie.iso", Size: size}
	rr := newISORangeReader(context.Background(), s, store.Config{}, &item)
	rr.url = url
	rr.size = size
	return rr
}

func TestISORangeReaderReadsAcrossBlocksAndRangeBoundaries(t *testing.T) {
	data := make([]byte, 5*1024*1024+12345)
	for i := range data {
		data[i] = byte(i*31 + i/251)
	}
	srv := rangeTestServer(t, data)
	st := newAuthStore(t)
	s := New(st)

	// Known size: read across multiple 2 MiB blocks and odd offsets.
	for _, size := range []int64{int64(len(data)), 0} {
		rr := newTestRangeReader(s, srv.URL, size)
		if size == 0 {
			rr.size = 0 // force Content-Range / Content-Length discovery
		}
		chunks := []struct{ off, n int }{
			{0, 16},
			{isoRangeBlockSize - 7, 64},
			{isoRangeBlockSize*2 - 1, isoRangeBlockSize + 99},
			{len(data) - 10, 10},
		}
		for _, c := range chunks {
			buf := make([]byte, c.n)
			n, err := rr.ReadAt(buf, int64(c.off))
			if err != nil && err != io.EOF {
				t.Fatalf("ReadAt(%d,%d) size=%d err=%v", c.off, c.n, size, err)
			}
			wantN := c.n
			if c.off+wantN > len(data) {
				wantN = len(data) - c.off
				if err != io.EOF {
					t.Fatalf("ReadAt(%d,%d) truncated read should return EOF, got %v", c.off, c.n, err)
				}
			}
			if n != wantN {
				t.Fatalf("ReadAt(%d,%d) size=%d n=%d want %d", c.off, c.n, size, n, wantN)
			}
			if !bytes.Equal(buf[:n], data[c.off:c.off+n]) {
				t.Fatalf("ReadAt(%d,%d) size=%d content mismatch", c.off, c.n, size)
			}
		}
		if _, err := rr.ReadAt(make([]byte, 8), int64(len(data))); err != io.EOF {
			t.Fatalf("read past end should return EOF, got %v", err)
		}
	}
}

type fakeSegment struct {
	data []byte
}

func (f fakeSegment) ReadAt(p []byte, off int64) (int, error) {
	if off >= int64(len(f.data)) {
		return 0, io.EOF
	}
	n := copy(p, f.data[off:])
	if n < len(p) {
		return n, io.EOF
	}
	return n, nil
}

func TestISOStreamConcatenatesSegments(t *testing.T) {
	a := []byte("first-segment-data")
	b := []byte("second-segment-data-longer")
	st := newISOStream("test", []isoStreamSegment{
		{r: fakeSegment{data: a}, size: int64(len(a))},
		{r: fakeSegment{data: b}, size: int64(len(b))},
	})
	if st.total != int64(len(a)+len(b)) {
		t.Fatalf("total=%d", st.total)
	}
	for _, c := range []struct{ off, n int }{
		{0, 5}, {5, len(a) - 3}, {len(a) - 2, 9}, {len(a) + len(b) - 4, 4},
	} {
		buf := make([]byte, c.n)
		n, err := st.ReadAt(buf, int64(c.off))
		if err != nil && err != io.EOF {
			t.Fatalf("stream ReadAt(%d,%d): %v", c.off, c.n, err)
		}
		want := append(append([]byte{}, a...), b...)[c.off : c.off+c.n]
		if n != c.n || !bytes.Equal(buf, want) {
			t.Fatalf("stream ReadAt(%d,%d) n=%d got %q want %q", c.off, c.n, n, buf, want)
		}
	}
	if _, err := st.ReadAt(make([]byte, 4), st.total); err != io.EOF {
		t.Fatalf("read past end should return EOF, got %v", err)
	}
}

func TestISOStreamBuildsClientRangeMap(t *testing.T) {
	a := []byte("first-segment-data")
	b := []byte("second-segment-data-longer")
	st := newISOStream("VIDEO_TS/VTS_01", []isoStreamSegment{
		{r: fakeSegment{data: a}, size: int64(len(a)), extents: []udf.PhysicalExtent{
			{Offset: 4096, Length: 6}, {Offset: 12288, Length: int64(len(a) - 6)},
		}},
		{r: fakeSegment{data: b}, size: int64(len(b)), extents: []udf.PhysicalExtent{
			{Offset: 65536, Length: int64(len(b))},
		}},
	})
	if len(st.ranges) != 3 {
		t.Fatalf("ranges=%d, want 3", len(st.ranges))
	}
	if got := st.ranges[1]; got.VirtualOffset != 6 || got.ISOOffset != 12288 || got.Length != int64(len(a)-6) {
		t.Fatalf("fragment map mismatch: %+v", got)
	}
	if got := st.ranges[2]; got.VirtualOffset != int64(len(a)) || got.ISOOffset != 65536 || got.Length != int64(len(b)) {
		t.Fatalf("next VOB map mismatch: %+v", got)
	}
	var total int64
	for _, r := range st.ranges {
		total += r.Length
	}
	if total != st.total {
		t.Fatalf("mapped bytes=%d total=%d", total, st.total)
	}
}

func TestISOVirtualHandlerSupportsRange(t *testing.T) {
	st := newAuthStore(t)
	s := New(st)
	payload := bytes.Repeat([]byte("0123456789abcdef"), 4096) // 64 KiB
	stream := newISOStream("BDMV/STREAM/00000.m2ts", []isoStreamSegment{{r: fakeSegment{data: payload}, size: int64(len(payload))}})
	cancelled := false
	token := s.registerISOMount(stream, func() { cancelled = true })
	defer s.unregisterISOMount(token)

	// Full request.
	req := httptest.NewRequest(http.MethodGet, "/iso-virtual/"+token, nil)
	req.SetPathValue("token", token)
	rec := httptest.NewRecorder()
	s.handleISOVirtual(rec, req)
	if rec.Code != http.StatusOK || !bytes.Equal(rec.Body.Bytes(), payload) {
		t.Fatalf("full request: code=%d len=%d", rec.Code, rec.Body.Len())
	}
	if rec.Header().Get("Accept-Ranges") != "bytes" {
		t.Fatalf("Accept-Ranges header missing: %v", rec.Header())
	}

	// Partial request (ffmpeg seek style).
	req = httptest.NewRequest(http.MethodGet, "/iso-virtual/"+token, nil)
	req.SetPathValue("token", token)
	req.Header.Set("Range", "bytes=1000-1999")
	rec = httptest.NewRecorder()
	s.handleISOVirtual(rec, req)
	if rec.Code != http.StatusPartialContent {
		t.Fatalf("range request status=%d", rec.Code)
	}
	if !bytes.Equal(rec.Body.Bytes(), payload[1000:2000]) {
		t.Fatalf("range request body mismatch")
	}
	if cr := rec.Header().Get("Content-Range"); cr != "bytes 1000-1999/65536" {
		t.Fatalf("Content-Range=%q", cr)
	}

	// Unknown token → 404.
	req = httptest.NewRequest(http.MethodGet, "/iso-virtual/nope", nil)
	req.SetPathValue("token", "nope")
	rec = httptest.NewRecorder()
	s.handleISOVirtual(rec, req)
	if rec.Code != http.StatusNotFound {
		t.Fatalf("unknown token status=%d", rec.Code)
	}

	s.unregisterISOMount(token)
	if !cancelled {
		t.Fatalf("unregister should cancel the mount context")
	}
}

func TestServeISORawStreamSupportsRangeAndHead(t *testing.T) {
	payload := bytes.Repeat([]byte("0123456789abcdef"), 4096) // 64 KiB
	st := newISOStream("BDMV/STREAM/00000.m2ts", []isoStreamSegment{{r: fakeSegment{data: payload}, size: int64(len(payload))}})

	// Full GET.
	req := httptest.NewRequest(http.MethodGet, "http://nas.local/api/play/iso1/iso/raw?key=k", nil)
	rec := httptest.NewRecorder()
	serveISORawStream(rec, req, st)
	if rec.Code != http.StatusOK || !bytes.Equal(rec.Body.Bytes(), payload) {
		t.Fatalf("full request: code=%d len=%d", rec.Code, rec.Body.Len())
	}
	if got := rec.Header().Get("Content-Type"); got != "video/mp2t" {
		t.Fatalf("Content-Type = %q, want video/mp2t", got)
	}
	if got := rec.Header().Get("Accept-Ranges"); got != "bytes" {
		t.Fatalf("Accept-Ranges = %q, want bytes", got)
	}

	// HEAD probe (third-party players send HEAD before playback).
	req = httptest.NewRequest(http.MethodHead, "http://nas.local/api/play/iso1/iso/raw?key=k", nil)
	rec = httptest.NewRecorder()
	serveISORawStream(rec, req, st)
	if rec.Code != http.StatusOK {
		t.Fatalf("HEAD status=%d", rec.Code)
	}
	if rec.Body.Len() != 0 {
		t.Fatalf("HEAD returned %d body bytes", rec.Body.Len())
	}
	if got := rec.Header().Get("Content-Length"); got != "65536" {
		t.Fatalf("HEAD Content-Length = %q, want 65536", got)
	}

	// Range GET (seek).
	req = httptest.NewRequest(http.MethodGet, "http://nas.local/api/play/iso1/iso/raw?key=k", nil)
	req.Header.Set("Range", "bytes=1000-1999")
	rec = httptest.NewRecorder()
	serveISORawStream(rec, req, st)
	if rec.Code != http.StatusPartialContent {
		t.Fatalf("range status=%d", rec.Code)
	}
	if !bytes.Equal(rec.Body.Bytes(), payload[1000:2000]) {
		t.Fatalf("range body mismatch")
	}
	if got := rec.Header().Get("Content-Range"); got != "bytes 1000-1999/65536" {
		t.Fatalf("Content-Range = %q", got)
	}

	// DVD stream uses MPEG content type.
	dvd := newISOStream("VIDEO_TS/VTS_01", []isoStreamSegment{{r: fakeSegment{data: payload[:128]}, size: 128}})
	req = httptest.NewRequest(http.MethodHead, "http://nas.local/api/play/iso2/iso/raw?key=k", nil)
	rec = httptest.NewRecorder()
	serveISORawStream(rec, req, dvd)
	if got := rec.Header().Get("Content-Type"); got != "video/mpeg" {
		t.Fatalf("DVD Content-Type = %q, want video/mpeg", got)
	}
}

func TestISORawHandlerValidatesItem(t *testing.T) {
	st := newAuthStore(t)
	_ = st.Update(func(d *store.Data) {
		d.Library = []store.LibItem{
			{ID: "mkv1", PickCode: "pc1", FileName: "a.mkv"},
			{ID: "iso1", PickCode: "pc2", FileName: "a.iso"},
		}
	})
	s := New(st)

	req := httptest.NewRequest(http.MethodGet, "http://nas.local/api/play/missing/iso/raw?key=k", nil)
	req.SetPathValue("id", "missing")
	rec := httptest.NewRecorder()
	s.handleISORawStream(rec, req)
	if rec.Code != http.StatusNotFound {
		t.Fatalf("missing item status=%d", rec.Code)
	}

	req = httptest.NewRequest(http.MethodGet, "http://nas.local/api/play/mkv1/iso/raw?key=k", nil)
	req.SetPathValue("id", "mkv1")
	rec = httptest.NewRecorder()
	s.handleISORawStream(rec, req)
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("non-ISO status=%d", rec.Code)
	}
}
