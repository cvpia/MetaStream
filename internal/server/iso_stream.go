package server

import (
	"context"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"golift.io/udf"

	"meta/internal/media"
	"meta/internal/store"
)

// ISO 光盘镜像直通播放：
//
// 浏览器与 ffmpeg 都不能直接读取 115 上的 ISO 镜像（dvdvideo / bluray 只支持
// 本地文件），但 ISO 内的 UDF 文件系统可以通过 HTTP Range 请求按需读取。
// 这里用纯 Go 的 UDF 解析器在 115 直链上定位主视频流（Blu-ray 的
// BDMV/STREAM/*.m2ts 或 DVD 的 VIDEO_TS/VTS_xx_*.VOB 序列），再以本机虚拟
// 地址（/iso-virtual/{token}，支持 Range 与 Seek）提供给 ffmpeg 边读边转码，
// 不再需要先把整张光盘镜像缓存到本地。
const (
	isoRangeBlockSize = 2 << 20 // 每次 CDN Range 请求读取的块大小（2 MiB）
	isoRangeCacheMax  = 8       // 每个播放会话缓存的块数上限（16 MiB）
	isoPlanTTL        = time.Hour
	isoPlanFailTTL    = 2 * time.Minute
	isoRawTTL         = 2 * time.Hour
	isoMountTTL       = 6 * time.Hour
	isoCacheTTL       = 24 * time.Hour
	isoPartTTL        = 2 * time.Hour
)

type isoBlockFetch struct {
	done chan struct{}
	data []byte
	err  error
}

// isoRangeReader adapts a 115 CDN URL to io.ReaderAt using HTTP Range requests
// with a small block cache. It is safe for concurrent use (the UDF parser and
// ffmpeg's Range requests may read in parallel).
type isoRangeReader struct {
	s    *Server
	cfg  store.Config
	item store.LibItem

	ctx    context.Context
	ua     string
	client *http.Client

	mu             sync.Mutex
	url            string
	size           int64
	blocks         map[int64][]byte
	order          []int64
	inflight       map[int64]*isoBlockFetch
	prefetchActive bool
}

func newISORangeReader(ctx context.Context, s *Server, cfg store.Config, item *store.LibItem) *isoRangeReader {
	return &isoRangeReader{
		s:        s,
		cfg:      cfg,
		item:     *item,
		ctx:      ctx,
		ua:       playUA,
		client:   &http.Client{},
		size:     item.Size,
		blocks:   map[int64][]byte{},
		inflight: map[int64]*isoBlockFetch{},
	}
}

func (r *isoRangeReader) totalSize() int64 {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.size
}

func (r *isoRangeReader) currentURL() (string, error) {
	r.mu.Lock()
	u := r.url
	r.mu.Unlock()
	if u != "" {
		return u, nil
	}
	ctx, cancel := context.WithTimeout(r.ctx, 20*time.Second)
	defer cancel()
	u, err := r.s.downURLForUA(ctx, r.cfg, &r.item, r.ua, false)
	if err != nil {
		return "", err
	}
	r.mu.Lock()
	r.url = u
	r.mu.Unlock()
	return u, nil
}

func (r *isoRangeReader) refreshURL() error {
	ctx, cancel := context.WithTimeout(r.ctx, 20*time.Second)
	defer cancel()
	u, err := r.s.downURLForUA(ctx, r.cfg, &r.item, r.ua, true)
	if err != nil {
		return err
	}
	r.mu.Lock()
	r.url = u
	r.mu.Unlock()
	return nil
}

// fetchRange downloads [off, off+n) from the CDN. It retries once with a freshly
// signed URL when the CDN rejects the cached one (403/401/410).
func (r *isoRangeReader) fetchRange(off, n int64) ([]byte, error) {
	if err := r.ctx.Err(); err != nil {
		return nil, err
	}
	r.mu.Lock()
	size := r.size
	r.mu.Unlock()
	if size > 0 && off >= size {
		return nil, io.EOF
	}
	end := off + n - 1
	if size > 0 && end >= size {
		end = size - 1
	}
	var lastErr error
	for attempt := 0; attempt < 3; attempt++ {
		if err := r.ctx.Err(); err != nil {
			return nil, err
		}
		u, err := r.currentURL()
		if err != nil {
			lastErr = err
			continue
		}
		reqCtx, cancel := context.WithTimeout(r.ctx, 90*time.Second)
		req, err := http.NewRequestWithContext(reqCtx, http.MethodGet, u, nil)
		if err != nil {
			cancel()
			return nil, err
		}
		req.Header.Set("User-Agent", r.ua)
		req.Header.Set("Range", fmt.Sprintf("bytes=%d-%d", off, end))
		req.Header.Set("Accept-Encoding", "identity")
		resp, err := r.client.Do(req)
		if err != nil {
			cancel()
			lastErr = err
			continue
		}
		status := resp.StatusCode
		if status == http.StatusForbidden || status == http.StatusUnauthorized || status == http.StatusGone {
			resp.Body.Close()
			cancel()
			if rerr := r.refreshURL(); rerr != nil {
				lastErr = rerr
			} else {
				lastErr = fmt.Errorf("CDN HTTP %d", status)
			}
			continue
		}
		if status == http.StatusRequestedRangeNotSatisfiable {
			resp.Body.Close()
			cancel()
			return nil, io.EOF
		}
		if status != http.StatusPartialContent && status != http.StatusOK {
			resp.Body.Close()
			cancel()
			lastErr = fmt.Errorf("CDN HTTP %d", status)
			continue
		}
		var data []byte
		if status == http.StatusPartialContent {
			if cr := resp.Header.Get("Content-Range"); cr != "" {
				if i := strings.LastIndex(cr, "/"); i >= 0 {
					if total, perr := strconv.ParseInt(strings.TrimSpace(cr[i+1:]), 10, 64); perr == nil && total > 0 {
						r.mu.Lock()
						r.size = total
						r.mu.Unlock()
					}
				}
			}
			data, err = io.ReadAll(io.LimitReader(resp.Body, n))
		} else {
			// CDN 忽略了 Range：只有在从镜像开头读取时才能安全使用。
			if off > 0 {
				resp.Body.Close()
				cancel()
				return nil, errors.New("115 CDN 未按 Range 返回分段数据")
			}
			if cl := resp.ContentLength; cl > 0 {
				r.mu.Lock()
				r.size = cl
				r.mu.Unlock()
			}
			data, err = io.ReadAll(io.LimitReader(resp.Body, n))
		}
		resp.Body.Close()
		cancel()
		if err != nil {
			lastErr = err
			continue
		}
		if len(data) == 0 {
			return nil, io.EOF
		}
		return data, nil
	}
	if lastErr == nil {
		lastErr = errors.New("读取 115 分段数据失败")
	}
	return nil, lastErr
}

func (r *isoRangeReader) putBlockLocked(off int64, data []byte) {
	if _, ok := r.blocks[off]; ok {
		return
	}
	r.blocks[off] = data
	r.order = append(r.order, off)
	for len(r.order) > isoRangeCacheMax {
		old := r.order[0]
		r.order = r.order[1:]
		delete(r.blocks, old)
	}
}

func (r *isoRangeReader) getBlock(idx int64) ([]byte, error) {
	off := idx * isoRangeBlockSize
	r.mu.Lock()
	if b, ok := r.blocks[off]; ok {
		// 简单的 LRU：命中后挪到末尾
		for i, v := range r.order {
			if v == off {
				r.order = append(append(r.order[:i], r.order[i+1:]...), off)
				break
			}
		}
		r.mu.Unlock()
		return b, nil
	}
	if f := r.inflight[off]; f != nil {
		r.mu.Unlock()
		select {
		case <-f.done:
			return f.data, f.err
		case <-r.ctx.Done():
			return nil, r.ctx.Err()
		}
	}
	f := &isoBlockFetch{done: make(chan struct{})}
	r.inflight[off] = f
	r.mu.Unlock()

	data, err := r.fetchRange(off, isoRangeBlockSize)
	r.mu.Lock()
	delete(r.inflight, off)
	if err == nil && len(data) > 0 {
		r.putBlockLocked(off, data)
	}
	r.mu.Unlock()
	f.data, f.err = data, err
	close(f.done)
	return data, err
}

// prefetch reads the next block in the background so sequential streaming keeps
// the CDN pipeline busy while ffmpeg consumes the current block.
func (r *isoRangeReader) prefetch(idx int64) {
	off := idx * isoRangeBlockSize
	r.mu.Lock()
	if r.size > 0 && off >= r.size {
		r.mu.Unlock()
		return
	}
	if _, ok := r.blocks[off]; ok || r.inflight[off] != nil || r.prefetchActive {
		r.mu.Unlock()
		return
	}
	r.prefetchActive = true
	r.mu.Unlock()
	go func() {
		_, _ = r.getBlock(idx)
		r.mu.Lock()
		r.prefetchActive = false
		r.mu.Unlock()
	}()
}

// ReadAt implements io.ReaderAt over the remote ISO.
func (r *isoRangeReader) ReadAt(p []byte, off int64) (int, error) {
	if off < 0 {
		return 0, errors.New("negative offset")
	}
	if len(p) == 0 {
		return 0, nil
	}
	size := r.totalSize()
	if size > 0 && off >= size {
		return 0, io.EOF
	}
	want := len(p)
	if size > 0 && int64(want) > size-off {
		want = int(size - off)
	}
	filled := 0
	for filled < want {
		cur := off + int64(filled)
		idx := cur / isoRangeBlockSize
		blockOff := idx * isoRangeBlockSize
		b, err := r.getBlock(idx)
		if err != nil {
			if err == io.EOF {
				if filled > 0 {
					return filled, io.EOF
				}
				return 0, io.EOF
			}
			return filled, err
		}
		r.prefetch(idx + 1)
		start := cur - blockOff
		if start >= int64(len(b)) {
			if filled > 0 {
				return filled, io.EOF
			}
			return 0, io.EOF
		}
		n := copy(p[filled:want], b[start:])
		filled += n
		if n == 0 {
			break
		}
	}
	if filled < len(p) {
		return filled, io.EOF
	}
	return filled, nil
}

// ---------- virtual stream ----------

type isoStreamSegment struct {
	r       io.ReaderAt
	size    int64
	extents []udf.PhysicalExtent
}

// ISOPlanRange maps bytes in the contiguous virtual video stream to absolute
// byte offsets in the source ISO. Hole ranges are zero-filled by the client.
type ISOPlanRange struct {
	VirtualOffset int64 `json:"virtualOffset"`
	ISOOffset     int64 `json:"isoOffset"`
	Length        int64 `json:"length"`
	Hole          bool  `json:"hole,omitempty"`
}

// ISOClientPlan contains only playback metadata and a short-lived media URL.
// No MetaStream admin key or 115 account cookie is exposed to the client.
type ISOClientPlan struct {
	Version    int            `json:"version"`
	ItemID     string         `json:"itemId"`
	Title      string         `json:"title"`
	MimeType   string         `json:"mimeType"`
	Size       int64          `json:"size"`
	ISOSize    int64          `json:"isoSize"`
	URL        string         `json:"url"`
	UserAgent  string         `json:"userAgent"`
	RefreshURL string         `json:"refreshUrl"`
	Ranges     []ISOPlanRange `json:"ranges"`
}

// isoStream is a contiguous virtual byte stream made of one or more file
// extents inside the ISO (Blu-ray: one m2ts; DVD: concatenated VOBs).
type isoStream struct {
	name     string
	segments []isoStreamSegment
	ends     []int64
	total    int64
	ranges   []ISOPlanRange
}

func newISOStream(name string, segs []isoStreamSegment) *isoStream {
	st := &isoStream{name: name}
	for _, s := range segs {
		if s.r == nil || s.size <= 0 {
			continue
		}
		base := st.total
		left := s.size
		for _, ext := range s.extents {
			if left <= 0 {
				break
			}
			n := ext.Length
			if n > left {
				n = left
			}
			if n > 0 {
				st.ranges = append(st.ranges, ISOPlanRange{
					VirtualOffset: base + (s.size - left), ISOOffset: ext.Offset,
					Length: n, Hole: ext.Hole,
				})
				left -= n
			}
		}
		st.segments = append(st.segments, s)
		st.total += s.size
		st.ends = append(st.ends, st.total)
	}
	return st
}

// ReadAt implements io.ReaderAt across all segments.
func (st *isoStream) ReadAt(p []byte, off int64) (int, error) {
	if off < 0 {
		return 0, errors.New("negative offset")
	}
	if off >= st.total {
		return 0, io.EOF
	}
	if int64(len(p)) > st.total-off {
		p = p[:st.total-off]
	}
	filled := 0
	for filled < len(p) {
		cur := off + int64(filled)
		i := sort.Search(len(st.ends), func(i int) bool { return st.ends[i] > cur })
		if i >= len(st.segments) {
			break
		}
		segStart := int64(0)
		if i > 0 {
			segStart = st.ends[i-1]
		}
		seg := &st.segments[i]
		local := cur - segStart
		want := len(p) - filled
		if rem := seg.size - local; int64(want) > rem {
			want = int(rem)
		}
		n, err := seg.r.ReadAt(p[filled:filled+want], local)
		filled += n
		if err != nil && err != io.EOF {
			return filled, err
		}
		if n == 0 {
			break
		}
	}
	if filled < len(p) {
		return filled, io.EOF
	}
	return filled, nil
}

func findISODir(files []udf.File, name string) *udf.File {
	for i := range files {
		if strings.EqualFold(strings.TrimSpace(files[i].Name()), name) && files[i].IsDir() {
			f := files[i]
			return &f
		}
	}
	return nil
}

func isoSegmentFromFile(f *udf.File) (isoStreamSegment, error) {
	r, err := f.NewReader()
	if err != nil {
		return isoStreamSegment{}, err
	}
	extents, err := f.PhysicalExtents()
	if err != nil {
		return isoStreamSegment{}, err
	}
	return isoStreamSegment{r: r, size: f.Size(), extents: extents}, nil
}

func isoStreamFromBluray(bdmv *udf.File) (*isoStream, error) {
	sub, err := bdmv.ReadDir()
	if err != nil {
		return nil, err
	}
	streamDir := findISODir(sub, "STREAM")
	if streamDir == nil {
		return nil, errors.New("BDMV 中缺少 STREAM 目录")
	}
	files, err := streamDir.ReadDir()
	if err != nil {
		return nil, err
	}
	var best *udf.File
	var bestSize int64
	for i := range files {
		f := files[i]
		if f.IsDir() {
			continue
		}
		name := strings.ToLower(strings.TrimSpace(f.Name()))
		if strings.HasSuffix(name, ".ssif") {
			continue // 3D 附属交错流
		}
		if !strings.HasSuffix(name, ".m2ts") && !strings.HasSuffix(name, ".mts") {
			continue
		}
		if sz := f.Size(); sz > bestSize {
			cp := f
			best, bestSize = &cp, sz
		}
	}
	if best == nil || bestSize <= 0 {
		return nil, errors.New("BDMV/STREAM 中没有可播放的 m2ts 视频流")
	}
	seg, err := isoSegmentFromFile(best)
	if err != nil {
		return nil, err
	}
	return newISOStream("BDMV/STREAM/"+best.Name(), []isoStreamSegment{seg}), nil
}

func isoVOBNumber(name string) int {
	n := strings.ToUpper(strings.TrimSuffix(name, ".VOB"))
	if i := strings.LastIndex(n, "_"); i >= 0 {
		if v, err := strconv.Atoi(n[i+1:]); err == nil {
			return v
		}
	}
	return 0
}

func isoStreamFromDVD(vd *udf.File) (*isoStream, error) {
	files, err := vd.ReadDir()
	if err != nil {
		return nil, err
	}
	groups := map[string][]udf.File{}
	for _, f := range files {
		if f.IsDir() {
			continue
		}
		name := strings.ToUpper(strings.TrimSpace(f.Name()))
		if !strings.HasSuffix(name, ".VOB") || strings.HasPrefix(name, "VIDEO_TS") {
			continue // VIDEO_TS.VOB 是菜单 / 花絮
		}
		parts := strings.Split(strings.TrimSuffix(name, ".VOB"), "_")
		if len(parts) < 3 {
			continue
		}
		key := parts[0] + "_" + parts[1]
		groups[key] = append(groups[key], f)
	}
	keys := make([]string, 0, len(groups))
	for k := range groups {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	bestKey := ""
	var bestTotal int64
	for _, k := range keys {
		var total int64
		for _, f := range groups[k] {
			total += f.Size()
		}
		if total > bestTotal {
			bestTotal, bestKey = total, k
		}
	}
	if bestKey == "" || bestTotal <= 0 {
		return nil, errors.New("VIDEO_TS 中没有可播放的 VOB 视频流")
	}
	fs := groups[bestKey]
	sort.Slice(fs, func(i, j int) bool { return isoVOBNumber(fs[i].Name()) < isoVOBNumber(fs[j].Name()) })
	segs := make([]isoStreamSegment, 0, len(fs))
	for _, f := range fs {
		size := f.Size()
		if size <= 0 {
			continue
		}
		seg, err := isoSegmentFromFile(&f)
		if err != nil {
			return nil, err
		}
		segs = append(segs, seg)
	}
	if len(segs) == 0 {
		return nil, errors.New("VIDEO_TS 中没有可播放的 VOB 视频流")
	}
	return newISOStream("VIDEO_TS/"+bestKey, segs), nil
}

// openISOStream parses the UDF filesystem over HTTP Range and locates the main
// video stream inside the disc image.
func (s *Server) openISOStream(ctx context.Context, cfg store.Config, item *store.LibItem) (*isoStream, error) {
	if strings.TrimSpace(cfg.Pan115.Cookie) == "" {
		return nil, errors.New("请先在系统设置中登录 115 网盘")
	}
	rr := newISORangeReader(ctx, s, cfg, item)
	u, err := udf.NewUdfFromReader(rr)
	if err != nil {
		return nil, fmt.Errorf("解析 ISO 文件系统失败：%v", err)
	}
	entries, err := u.ReadDir(nil)
	if err != nil {
		return nil, fmt.Errorf("读取 ISO 根目录失败：%v", err)
	}
	var firstErr error
	if bdmv := findISODir(entries, "BDMV"); bdmv != nil {
		st, err := isoStreamFromBluray(bdmv)
		if err == nil {
			return st, nil
		}
		firstErr = err
	}
	if vd := findISODir(entries, "VIDEO_TS"); vd != nil {
		st, err := isoStreamFromDVD(vd)
		if err == nil {
			return st, nil
		}
		if firstErr == nil {
			firstErr = err
		}
	}
	if firstErr != nil {
		return nil, firstErr
	}
	return nil, errors.New("镜像内未找到 Blu-ray（BDMV）或 DVD（VIDEO_TS）视频目录")
}

// isoDirectPlan reports whether the ISO can be streamed on demand, caching the
// (positive or negative) probe result per item content.
func (s *Server) isoDirectPlan(ctx context.Context, cfg store.Config, item *store.LibItem) (string, error) {
	key := fmt.Sprintf("%s|%d", item.PickCode, item.Size)
	s.isoPlanMu.Lock()
	pc := s.isoPlans[item.ID]
	s.isoPlanMu.Unlock()
	if pc != nil && pc.key == key {
		if pc.err == "" && time.Since(pc.at) < isoPlanTTL {
			return pc.title, nil
		}
		if pc.err != "" && time.Since(pc.at) < isoPlanFailTTL {
			return "", errors.New(pc.err)
		}
	}
	pctx, cancel := context.WithTimeout(context.WithoutCancel(ctx), 30*time.Second)
	st, err := s.openISOStream(pctx, cfg, item)
	cancel()
	pc = &isoPlanCache{key: key, at: time.Now()}
	if err != nil {
		pc.err = err.Error()
	} else {
		pc.title = st.name
		// Cache metadata only. Readers and their CDN block caches belong to the
		// probing context and must not be retained for the plan TTL.
		pc.ranges = append([]ISOPlanRange(nil), st.ranges...)
		pc.total = st.total
	}
	s.isoPlanMu.Lock()
	if s.isoPlans == nil {
		s.isoPlans = map[string]*isoPlanCache{}
	}
	s.isoPlans[item.ID] = pc
	s.isoPlanMu.Unlock()
	if err != nil {
		return "", err
	}
	return pc.title, nil
}

type isoPlanCache struct {
	key    string
	at     time.Time
	title  string
	err    string
	ranges []ISOPlanRange
	total  int64
}

// isoRawEntry keeps an opened virtual M2TS/VOB stream so generic players that
// issue many Range requests (seek, probes) do not re-parse the UDF filesystem
// from the CDN on every request.
type isoRawEntry struct {
	key    string
	stream *isoStream
	at     time.Time
	cancel context.CancelFunc
}

// isoRawCall deduplicates concurrent first-time ISO opens triggered by a
// player's parallel HEAD / Range probe requests.
type isoRawCall struct {
	done chan struct{}
	st   *isoStream
	err  error
}

func (s *Server) openISORawStream(cfg store.Config, item *store.LibItem) (*isoStream, error) {
	key := fmt.Sprintf("%s|%d", item.PickCode, item.Size)
	now := time.Now()
	s.isoRawMu.Lock()
	if s.isoRaws == nil {
		s.isoRaws = map[string]*isoRawEntry{}
	}
	if s.isoRawOpen == nil {
		s.isoRawOpen = map[string]*isoRawCall{}
	}
	if e := s.isoRaws[item.ID]; e != nil && e.key == key && now.Sub(e.at) < isoRawTTL {
		e.at = now
		st := e.stream
		s.isoRawMu.Unlock()
		return st, nil
	}
	if call := s.isoRawOpen[item.ID]; call != nil {
		s.isoRawMu.Unlock()
		<-call.done
		return call.st, call.err
	}
	call := &isoRawCall{done: make(chan struct{})}
	s.isoRawOpen[item.ID] = call
	for id, e := range s.isoRaws {
		if now.Sub(e.at) > isoRawTTL {
			delete(s.isoRaws, id)
			if e.cancel != nil {
				e.cancel()
			}
		}
	}
	s.isoRawMu.Unlock()

	ctx, cancel := context.WithCancel(context.Background())
	timer := time.AfterFunc(60*time.Second, cancel)
	st, err := s.openISOStream(ctx, cfg, item)
	stopped := timer.Stop()
	if !stopped || err != nil {
		cancel()
	}
	if !stopped && err == nil {
		err = errors.New("解析 ISO 超时")
	}
	s.isoRawMu.Lock()
	delete(s.isoRawOpen, item.ID)
	call.st, call.err = st, err
	if err == nil {
		if old := s.isoRaws[item.ID]; old != nil && old.cancel != nil {
			old.cancel()
		}
		s.isoRaws[item.ID] = &isoRawEntry{key: key, stream: st, at: time.Now(), cancel: cancel}
	}
	close(call.done)
	s.isoRawMu.Unlock()
	return st, err
}

// handleISORawStream exposes the ISO's main M2TS/VOB stream as a regular
// seekable HTTP resource with Range/HEAD support for third-party players
// (Emby/Jellyfin/VLC/Infuse/PotPlayer). It does not start FFmpeg.
func (s *Server) handleISORawStream(w http.ResponseWriter, r *http.Request) {
	if idn := s.currentIdentity(r); !idn.CanRelay() {
		writeErr(w, http.StatusForbidden, "当前账号未开通 NAS 纯转发权限，请联系管理员在账号管理中开启")
		return
	}
	id := r.PathValue("id")
	item, cfg := s.findItem(id)
	if item == nil {
		writeErr(w, http.StatusNotFound, "影视库中不存在该文件")
		return
	}
	if !media.IsISO(item.FileName) {
		writeErr(w, http.StatusBadRequest, "该文件不是 ISO 光盘镜像")
		return
	}
	st, err := s.openISORawStream(cfg, item)
	if err != nil {
		log.Printf("play iso raw %s: open failed, fallback to stream: %v", id, err)
		target := strmBaseURL(r, cfg) + "/api/play/" + id + "/stream"
		if key := r.URL.Query().Get("key"); key != "" {
			target += "?key=" + url.QueryEscape(key)
		}
		w.Header().Set("Cache-Control", "no-store")
		http.Redirect(w, r, target, http.StatusFound)
		return
	}
	serveISORawStream(w, r, st)
}

func serveISORawStream(w http.ResponseWriter, r *http.Request, st *isoStream) {
	mime, name := "video/mp2t", "video.m2ts"
	if strings.HasPrefix(strings.ToUpper(st.name), "VIDEO_TS/") {
		mime, name = "video/mpeg", "video.mpg"
	}
	w.Header().Set("Content-Type", mime)
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Disposition", `inline; filename="`+name+`"`)
	sr := io.NewSectionReader(st, 0, st.total)
	http.ServeContent(w, r, name, time.Time{}, sr)
}

// handleISOClientPlan returns a signed CDN URL plus the physical extent map.
// Native clients use it to play the main M2TS/VOB stream directly from 115.
// This endpoint never starts ffmpeg and never relays media bytes.
func (s *Server) handleISOClientPlan(w http.ResponseWriter, r *http.Request) {
	if idn := s.currentIdentity(r); !idn.CanDirect() {
		writeErr(w, http.StatusForbidden, "当前账号未开通 302 直连播放权限，请联系管理员在账号管理中开启")
		return
	}
	id := r.PathValue("id")
	item, cfg := s.findItem(id)
	if item == nil {
		writeErr(w, http.StatusNotFound, "影视库中不存在该文件")
		return
	}
	if !strings.HasSuffix(strings.ToLower(item.FileName), ".iso") {
		writeErr(w, http.StatusBadRequest, "该文件不是 ISO 光盘镜像")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 35*time.Second)
	defer cancel()
	title, err := s.isoDirectPlan(ctx, cfg, item)
	if err != nil {
		writeErr(w, http.StatusBadGateway, "解析 ISO 播放计划失败："+err.Error())
		return
	}
	s.isoPlanMu.Lock()
	pc := s.isoPlans[item.ID]
	var ranges []ISOPlanRange
	var total int64
	if pc != nil {
		ranges = append(ranges, pc.ranges...)
		total = pc.total
	}
	s.isoPlanMu.Unlock()
	if total <= 0 || len(ranges) == 0 {
		writeErr(w, http.StatusBadGateway, "ISO 播放计划缺少物理分段映射")
		return
	}
	ua := strings.TrimSpace(r.UserAgent())
	if ua == "" {
		ua = playUA
	}
	u, err := s.downURLForUA(ctx, cfg, item, ua, r.URL.Query().Get("fresh") == "1")
	if err != nil {
		writeErr(w, http.StatusBadGateway, "获取 115 直链失败："+err.Error())
		return
	}
	mime := "video/mp2t"
	if strings.HasPrefix(strings.ToUpper(title), "VIDEO_TS/") {
		mime = "video/mpeg"
	}
	refresh := "/api/play/" + id + "/iso/plan?fresh=1"
	w.Header().Set("Cache-Control", "no-store")
	writeJSON(w, http.StatusOK, ISOClientPlan{
		Version: 1, ItemID: id, Title: title, MimeType: mime, Size: total, ISOSize: item.Size,
		URL: u, UserAgent: ua, RefreshURL: refresh, Ranges: ranges,
	})
}

// ---------- virtual HTTP mount for ffmpeg ----------

type isoMount struct {
	stream *isoStream
	cancel context.CancelFunc
	at     time.Time
}

func (s *Server) registerISOMount(st *isoStream, cancel context.CancelFunc) string {
	token := store.RandomHex(16)
	now := time.Now()
	s.isoMountMu.Lock()
	if s.isoMounts == nil {
		s.isoMounts = map[string]*isoMount{}
	}
	for k, m := range s.isoMounts {
		if now.Sub(m.at) > isoMountTTL {
			delete(s.isoMounts, k)
			m.cancel()
		}
	}
	s.isoMounts[token] = &isoMount{stream: st, cancel: cancel, at: now}
	s.isoMountMu.Unlock()
	return token
}

func (s *Server) unregisterISOMount(token string) {
	s.isoMountMu.Lock()
	m := s.isoMounts[token]
	delete(s.isoMounts, token)
	s.isoMountMu.Unlock()
	if m != nil {
		m.cancel()
	}
}

// handleISOVirtual exposes an ISO's main video stream as a seekable local HTTP
// resource so ffmpeg can read and seek it like a local file.
func (s *Server) handleISOVirtual(w http.ResponseWriter, r *http.Request) {
	token := r.PathValue("token")
	s.isoMountMu.Lock()
	m := s.isoMounts[token]
	s.isoMountMu.Unlock()
	if m == nil {
		http.Error(w, "iso stream not found", http.StatusNotFound)
		return
	}
	w.Header().Set("Content-Type", "application/octet-stream")
	w.Header().Set("Accept-Ranges", "bytes")
	// 每个请求独立的 SectionReader：并发 Range 请求互不影响（底层 ReadAt 线程安全）。
	sr := io.NewSectionReader(m.stream, 0, m.stream.total)
	http.ServeContent(w, r, m.stream.name, time.Time{}, sr)
}

// isoLocalBaseURL guesses the server's own loopback URL for ffmpeg to reach
// the virtual ISO stream endpoint.
func (s *Server) isoLocalBaseURL(r *http.Request) string {
	port := ""
	if la, ok := r.Context().Value(http.LocalAddrContextKey).(*net.TCPAddr); ok && la != nil && la.Port > 0 {
		port = strconv.Itoa(la.Port)
	}
	if port == "" {
		listen := strings.TrimSpace(s.cfg().Listen)
		if _, p, err := net.SplitHostPort(listen); err == nil && p != "" {
			port = p
		} else if strings.HasPrefix(listen, ":") && len(listen) > 1 {
			port = strings.TrimPrefix(listen, ":")
		}
	}
	if port == "" {
		if _, p, err := net.SplitHostPort(strings.TrimSpace(r.Host)); err == nil && p != "" {
			port = p
		}
	}
	if port == "" {
		port = "8080"
	}
	return "http://" + net.JoinHostPort("127.0.0.1", port)
}

// ---------- legacy cache cleanup ----------

// stopISODownload cancels an in-flight ISO cache download (fallback path) for
// the item and removes its partial file.
func (s *Server) stopISODownload(id string) {
	s.isoMu.Lock()
	j := s.isos[id]
	s.isoMu.Unlock()
	if j == nil {
		return
	}
	j.mu.Lock()
	cancel := j.cancel
	downloading := j.downloading
	part := j.part
	j.mu.Unlock()
	if !downloading || cancel == nil {
		return
	}
	cancel()
	if part != "" {
		// 下载协程退出时还会再删一次；Windows 上文件仍被占用时这里会失败。
		_ = os.Remove(part)
	}
	log.Printf("iso cache %s cancelled by client", id)
}

// isoCacheLoop periodically removes stale ISO cache files left by the fallback
// cache path (and any leftovers from older versions).
func (s *Server) isoCacheLoop() {
	for {
		s.cleanISOCache()
		time.Sleep(30 * time.Minute)
	}
}

func (s *Server) cleanISOCache() {
	cfg := s.cfg()
	dir := filepath.Dir(isoFilePath(cfg, "x"))
	entries, err := os.ReadDir(dir)
	if err != nil {
		return
	}
	now := time.Now()
	for _, e := range entries {
		if e.IsDir() {
			continue
		}
		name := e.Name()
		isPart := strings.HasSuffix(name, ".part")
		if !isPart && !strings.HasSuffix(name, ".iso") {
			continue
		}
		info, err := e.Info()
		if err != nil {
			continue
		}
		ttl := isoCacheTTL
		if isPart {
			ttl = isoPartTTL
		}
		if now.Sub(info.ModTime()) < ttl {
			continue
		}
		id := strings.TrimSuffix(strings.TrimSuffix(name, ".part"), ".iso")
		s.isoMu.Lock()
		j := s.isos[id]
		s.isoMu.Unlock()
		if j != nil {
			j.mu.Lock()
			active := j.downloading
			j.mu.Unlock()
			if active {
				continue
			}
		}
		if err := os.Remove(filepath.Join(dir, name)); err == nil {
			log.Printf("iso cache: 已自动清理过期缓存 %s", name)
		}
	}
}
