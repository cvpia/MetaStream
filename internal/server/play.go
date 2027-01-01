package server

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"meta/internal/media"
	"meta/internal/pan115"
	"meta/internal/store"
)

// CDN requests must use the same browser-like UA as API calls.
const playUA = pan115.UserAgent

type isoJob struct {
	mu          sync.Mutex
	downloading bool
	done        bool
	err         string
	downloaded  int64
	total       int64
	path        string
	part        string
	cancel      context.CancelFunc
	startedAt   time.Time
}

type isoState struct {
	Cached      bool   `json:"cached"`
	Downloading bool   `json:"downloading"`
	Downloaded  int64  `json:"downloaded"`
	Total       int64  `json:"total"`
	Error       string `json:"error,omitempty"`
	Path        string `json:"-"`
}

func (s *Server) findItem(id string) (*store.LibItem, store.Config) {
	cfg := s.cfg()
	if it, ok := s.st.GetLibItem(id); ok {
		return &it, cfg
	}
	return nil, cfg
}

// downURL resolves (and caches) a 115 CDN URL for server-side use (ffprobe /
// ffmpeg / proxy), signed with the fixed server-side playUA.
func (s *Server) downURL(ctx context.Context, cfg store.Config, item *store.LibItem) (string, error) {
	return s.downURLForUA(ctx, cfg, item, playUA, false)
}

// downURLForUA resolves a 115 CDN URL signed for the given client User-Agent.
// 115 CDN returns 403 when the media request's User-Agent differs from the UA
// used at downurl time, so each browser/player UA gets its own cache bucket.
func (s *Server) downURLForUA(ctx context.Context, cfg store.Config, item *store.LibItem, userAgent string, fresh bool) (string, error) {
	if item.PickCode == "" {
		return "", errors.New("该文件缺少 pickcode，无法获取 115 下载地址")
	}
	userAgent = strings.TrimSpace(userAgent)
	if userAgent == "" {
		userAgent = playUA
	}
	cached := func() string {
		s.downMu.Lock()
		defer s.downMu.Unlock()
		if byUA := s.downs[item.ID]; byUA != nil {
			if e, ok := byUA[userAgent]; ok && time.Now().Before(e.expiresAt) && e.url != "" {
				return e.url
			}
		}
		return ""
	}
	if !fresh {
		if u := cached(); u != "" {
			return u, nil
		}
	}

	// Serialize downurl requests with a small gap: concurrent downurl calls for
	// the same pickcode (e.g. browser /direct racing background ffprobe) can make
	// 115 issue an immediately-403 token on one branch.
	s.downFetchMu.Lock()
	defer s.downFetchMu.Unlock()
	if !fresh {
		if u := cached(); u != "" {
			return u, nil
		}
	}
	s.downMu.Lock()
	wait := 600*time.Millisecond - time.Since(s.lastDownFetch)
	s.downMu.Unlock()
	if wait > 0 {
		timer := time.NewTimer(wait)
		select {
		case <-timer.C:
		case <-ctx.Done():
			timer.Stop()
			return "", ctx.Err()
		}
	}
	var (
		info *pan115.DownloadInfo
		err  error
	)
	if s.downURLFetch != nil {
		info, err = s.downURLFetch(ctx, cfg.Pan115.Cookie, item.PickCode, userAgent)
	} else {
		client := pan115.New(cfg.Pan115.Cookie)
		info, err = client.DownURLWithUA(ctx, item.PickCode, userAgent)
	}
	s.downMu.Lock()
	s.lastDownFetch = time.Now()
	s.downMu.Unlock()
	if err != nil {
		s.markPan115AuthError(err)
		return "", err
	}
	if info.URL == "" {
		return "", errors.New("115 未返回下载地址")
	}
	s.clearPan115AuthError()
	s.downMu.Lock()
	if s.downs[item.ID] == nil {
		s.downs[item.ID] = map[string]*downEntry{}
	}
	s.downs[item.ID][userAgent] = &downEntry{url: info.URL, expiresAt: time.Now().Add(5 * time.Minute)}
	s.downMu.Unlock()
	return info.URL, nil
}

// cachedProbe returns a completed probe without touching the network.
func (s *Server) cachedProbe(item *store.LibItem) *probeEntry {
	if item == nil {
		return nil
	}
	s.probeMu.Lock()
	e := s.probes[item.ID]
	s.probeMu.Unlock()
	if e != nil && e.itemKey == item.PickCode && e.probe != nil && time.Since(e.at) < 2*time.Hour {
		return e
	}
	return nil
}

// probeEntry probes a file once per item, deduplicating concurrent callers.
func (s *Server) probeEntry(ctx context.Context, cfg store.Config, item *store.LibItem, force bool) *probeEntry {
	key := item.ID
	if !force {
		if e := s.cachedProbe(item); e != nil {
			return e
		}
		s.probeMu.Lock()
		wait := s.probing[key]
		if wait == nil {
			wait = make(chan struct{})
			s.probing[key] = wait
		} else {
			s.probeMu.Unlock()
			select {
			case <-wait:
			case <-ctx.Done():
			}
			if e := s.cachedProbe(item); e != nil {
				return e
			}
			return &probeEntry{at: time.Now(), itemKey: item.PickCode, mode: media.ModeTranscode, reason: "媒体探测超时，将尝试转码"}
		}
		s.probeMu.Unlock()
		defer func() {
			s.probeMu.Lock()
			delete(s.probing, key)
			close(wait)
			s.probeMu.Unlock()
		}()
	}

	ffprobe := strings.TrimSpace(cfg.Play.FFprobe)
	if ffprobe == "" {
		_, ffprobe = media.FindFFmpeg(cfg.Play.FFmpeg, cfg.Play.FFprobe)
	}
	entry := &probeEntry{at: time.Now(), itemKey: item.PickCode}
	if media.IsISO(item.FileName) {
		entry.mode = media.ModeTranscode
		entry.reason = "ISO 光盘镜像：直接按需读取镜像内主视频流并硬件转码"
		return entry
	}
	if strings.TrimSpace(cfg.Pan115.Cookie) == "" {
		entry.mode = media.ModeTranscode
		entry.reason = "未登录 115，无法探测文件信息"
		return entry
	}
	url, err := s.downURL(ctx, cfg, item)
	if err != nil {
		entry.mode = media.ModeTranscode
		entry.reason = "获取 115 下载地址失败：" + err.Error()
		log.Printf("probe %s: downURL failed: %v", item.ID, err)
		return entry
	}
	p, err := media.ProbeURL(ctx, ffprobe, url, playUA, 20*time.Second)
	if err != nil {
		entry.mode = media.ModeTranscode
		entry.reason = "媒体探测失败，将直接硬件转码：" + err.Error()
		log.Printf("probe %s (%s) failed in %s: %v", item.ID, item.FileName, ffprobe, err)
	} else {
		log.Printf("probe %s ok: dur=%.1f %s/%s", item.ID, p.Duration, p.Format, p.Video.CodecName)
		entry.probe = p
		entry.mode, entry.reason = media.DecideMode(p, item.FileName)
		s.storeProbe(key, entry)
	}
	return entry
}

// startBackgroundProbe probes a file asynchronously (deduplicated) so the
// cached duration and codec info become available without blocking playback.
func (s *Server) startBackgroundProbe(item *store.LibItem, cfg store.Config) {
	if item == nil || item.PickCode == "" || media.IsISO(item.FileName) || strings.TrimSpace(cfg.Pan115.Cookie) == "" {
		return
	}
	if s.cachedProbe(item) != nil {
		return
	}
	s.probeMu.Lock()
	_, busy := s.probing[item.ID]
	s.probeMu.Unlock()
	if busy {
		return
	}
	go func(it store.LibItem, c store.Config) {
		// Let the player's initial 302 /direct request win the first downurl slot;
		// background probing competes for neither CDN tokens nor downurl rate limits.
		time.Sleep(5 * time.Second)
		ctx, cancel := context.WithTimeout(context.Background(), 25*time.Second)
		defer cancel()
		// Backfill missing poster / promotional backdrop for older library items
		// so the player always has artwork for its ambient background.
		if it.Poster == "" || it.Backdrop == "" {
			ac, acancel := context.WithTimeout(context.Background(), 10*time.Second)
			poster, backdrop := s.lookupTMDBArtwork(ac, it.Title, it.MediaType)
			acancel()
			if poster != "" || backdrop != "" {
				_ = s.st.UpdateItem(it.ID, func(dst *store.LibItem) {
					if dst.Poster == "" && poster != "" {
						dst.Poster = poster
					}
					if dst.Backdrop == "" && backdrop != "" {
						dst.Backdrop = backdrop
					}
				})
			}
		}
		_ = s.probeEntry(ctx, c, &it, false)
	}(*item, cfg)
}

type seriesEpisode struct {
	ID       string  `json:"id"`
	Season   int     `json:"season"`
	Episode  int     `json:"episode"`
	FileName string  `json:"fileName"`
	Title    string  `json:"title"`
	Size     int64   `json:"size"`
	Duration float64 `json:"duration,omitempty"`
	PlayPos  float64 `json:"playPos,omitempty"`
	Label    string  `json:"label"`
}

// seriesFor groups library episodes of the same TV show and returns prev/next.
func (s *Server) seriesFor(item *store.LibItem, states map[string]store.UserMediaState) (episodes []seriesEpisode, prevID, nextID string, index int) {
	index = -1
	if item == nil || item.MediaType != "tv" {
		return nil, "", "", -1
	}
	snap := s.st.Snapshot()
	for _, it := range snap.Library {
		if it.MediaType == "tv" && it.Title == item.Title {
			// Progress shown in the episode list belongs to the asking account.
			pos, dur := it.PlayPos, it.Duration
			if states != nil {
				pos = 0
				if st, ok := states[it.ID]; ok {
					pos = st.PlayPos
					if st.Duration > 0 {
						dur = st.Duration
					}
				}
			}
			ep := seriesEpisode{
				ID: it.ID, Season: it.Season, Episode: it.Episode,
				FileName: it.FileName, Title: it.Title, Size: it.Size,
				Duration: dur, PlayPos: pos,
				Label: fmt.Sprintf("S%02dE%02d", it.Season, it.Episode),
			}
			episodes = append(episodes, ep)
		}
	}
	sort.Slice(episodes, func(i, j int) bool {
		if episodes[i].Season != episodes[j].Season {
			return episodes[i].Season < episodes[j].Season
		}
		if episodes[i].Episode != episodes[j].Episode {
			return episodes[i].Episode < episodes[j].Episode
		}
		return episodes[i].FileName < episodes[j].FileName
	})
	for i, ep := range episodes {
		if ep.ID == item.ID {
			index = i
			break
		}
	}
	if index >= 0 {
		if index > 0 {
			prevID = episodes[index-1].ID
		}
		if index+1 < len(episodes) {
			nextID = episodes[index+1].ID
		}
	}
	return episodes, prevID, nextID, index
}

func (s *Server) handlePlayInfo(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	item, cfg := s.findItem(id)
	if item == nil {
		writeErr(w, 404, "影视库中不存在该文件")
		return
	}
	userID := s.userKey(r)
	states := s.statesForUser(userID)
	s.applyUserState(item, userID)
	enc := media.ResolveEncoder(cfg.Play.HWCache, cfg.Play.Encoder)
	iso := media.IsISO(item.FileName)
	idn := s.currentIdentity(r)
	canRelay := idn.CanRelay()
	canDirect := idn.CanDirect()
	playMode := idn.PlayMode()
	directPath := "/api/play/" + id + "/direct"
	externalDirectURL := ""
	if idn.IsAdmin() {
		// The per-install secret key is an admin-level credential (also used by
		// STRM files), so only admins receive it inside play info.
		externalDirectURL = strmBaseURL(r, cfg) + directPath
		if cfg.Auth.Secret != "" {
			externalDirectURL += "?key=" + cfg.Auth.Secret
		}
	}
	resp := map[string]any{
		"id": id, "title": item.Title, "fileName": item.FileName, "mediaType": item.MediaType,
		"season": item.Season, "episode": item.Episode, "size": item.Size,
		"poster": s.proxyImg(item.Poster), "backdrop": s.proxyImg(item.Backdrop),
		"mode": media.ModeDirect, "reason": "优先 302 原画直连（视频流直接由 115 CDN 发给播放器，不经过服务器上传带宽）",
		"fallbackMode": media.ModeRemux, "compatMode": media.ModeRemux,
		"autoFallback": cfg.Play.DirectFallback && canRelay,
		"encoder":      enc, "encoderLabel": media.EncoderLabel(enc), "quality": cfg.Play.Quality,
		"iso": iso, "duration": item.Duration, "position": item.PlayPos,
		"directUrl": directPath, "externalDirectUrl": externalDirectURL, "streamUrl": "/api/play/" + id + "/stream",
		"proxyUrl": "/api/play/" + id + "/proxy", "strm": item.STRMPath,
		"canRelay": canRelay, "canDirect": canDirect, "playMode": playMode,
		"pan115AuthExpired": s.pan115AuthExpired(),
	}
	if playMode == "relay" && canRelay && !iso {
		resp["mode"] = "proxy"
		resp["reason"] = "NAS 纯转发（个人默认播放方式，不经 302 跳转；视频流由服务器转发）"
	}
	if item.MediaType != "tv" {
		if versions := s.versionsFor(item); len(versions) > 0 {
			applyStateToVersions(versions, states)
			resp["versions"] = versions
			resp["versionCount"] = len(versions)
		}
	}
	if eps, prevID, nextID, idx := s.seriesFor(item, states); len(eps) > 0 {
		resp["episodes"] = eps
		resp["prevId"] = prevID
		resp["nextId"] = nextID
		resp["episodeIndex"] = idx
		resp["episodeCount"] = len(eps)
	}
	if iso {
		resp["mode"] = media.ModeTranscode
		resp["fallbackMode"] = media.ModeTranscode
		ctx, cancel := context.WithTimeout(context.WithoutCancel(r.Context()), 20*time.Second)
		title, derr := s.isoDirectPlan(ctx, cfg, item)
		cancel()
		if derr == nil {
			resp["isoDirect"] = true
			resp["isoTitle"] = title
			if canDirect {
				resp["isoPlanUrl"] = "/api/play/" + id + "/iso/plan"
			}
			resp["reason"] = "ISO 光盘镜像：服务器直接按需读取镜像内主视频流（" + title + "）并硬件转码，无需整盘缓存"
		} else {
			resp["isoDirect"] = false
			resp["reason"] = "ISO 光盘镜像：" + derr.Error() + "；将回退为缓存到服务器本地后播放"
			resp["isoState"] = s.isoState(item, cfg)
		}
	} else {
		// 非 ISO 一律先尝试 302 原画直连：115 本身支持 302 播放，不能因为是
		// MKV 或 HEVC/TrueHD 就提前在服务端换成 remux/transcode 偷跑 NAS 上行带宽。
		// 探测结果只用于时长、音轨列表与兜底策略提示（compatMode），不阻止 302 起播。
		e := s.cachedProbe(item)
		if e != nil && e.probe != nil {
			compatMode, _ := media.DecideMode(e.probe, item.FileName)
			resp["compatMode"] = compatMode
			if compatMode != media.ModeDirect {
				resp["fallbackMode"] = media.ModeTranscode
			}
			if hdr := media.HDRDescription(e.probe); hdr != "" {
				resp["hdr"] = hdr
				resp["toneMap"] = true // 仅用于界面提示；仅在用户开启「转码正色」时跳过直通
				resp["reason"] = hdr + " 302 原画直连优先（不经过服务器流量）"
			}
			resp["probe"] = e.probe
			if e.probe.Duration > 0 {
				resp["duration"] = e.probe.Duration
			}
			if item.Duration <= 0 && e.probe.Duration > 0 {
				item.Duration = e.probe.Duration
				_ = s.st.UpdateItem(item.ID, func(dst *store.LibItem) { dst.Duration = e.probe.Duration })
			}
			resp["durationPending"] = item.Duration <= 0
			resp["probePending"] = false
			resp["preferredAudioIndex"] = media.DefaultAudioIndex(e.probe)
			resp["audioDirect"] = media.AudioDirectCompatible(e.probe)
		} else {
			// probePending tells clients to keep polling /info until audio tracks
			// arrive even when duration was already known (STRM scan).
			resp["probePending"] = strings.TrimSpace(cfg.Pan115.Cookie) != ""
			resp["durationPending"] = item.Duration <= 0 && strings.TrimSpace(cfg.Pan115.Cookie) != ""
		}
		s.startBackgroundProbe(item, cfg)
	}
	writeJSON(w, 200, resp)
}

func (s *Server) handlePlayDirect(w http.ResponseWriter, r *http.Request) {
	if idn := s.currentIdentity(r); !idn.CanDirect() {
		writeErr(w, 403, "当前账号未开通 302 直连播放权限，请联系管理员在账号管理中开启")
		return
	}
	id := r.PathValue("id")
	item, cfg := s.findItem(id)
	if item == nil {
		writeErr(w, 404, "影视库中不存在该文件")
		return
	}
	if media.IsISO(item.FileName) {
		if r.URL.Query().Get("check") == "1" {
			writeJSON(w, http.StatusOK, map[string]any{"ok": true, "iso": true})
			return
		}
		// ISO cannot be opened natively by browsers or generic STRM players:
		// redirect to the seekable main M2TS/VOB stream (Range + HEAD supported).
		// Keep the per-install STRM key; those players have no browser cookie.
		target := strmBaseURL(r, cfg) + "/api/play/" + id + "/iso/raw"
		if key := r.URL.Query().Get("key"); key != "" {
			target += "?key=" + url.QueryEscape(key)
		}
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("Referrer-Policy", "no-referrer")
		http.Redirect(w, r, target, http.StatusFound)
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()
	// 115 CDN 校验媒体请求 UA 必须与 downurl 取链 UA 完全一致：必须用当前
	// 请求 302 接口的客户端 UA 取链，不能统一用 Windows Chrome UA（否则手机/TV 403）。
	ua := strings.TrimSpace(r.UserAgent())
	if ua == "" {
		// 没有 UA 的客户端 302 到 CDN 必然 UA 不匹配，直接走可 Range 的服务端转发。
		s.redirectPlayProxy(w, r, cfg, id)
		return
	}
	// ?check=1 is a JSON preflight used by the web/mobile/TV players before they
	// set <video src>. A <video> element hides HTTP status codes and reports any
	// failed 302 (expired 115 cookie -> /proxy 502 JSON) as "codec unsupported";
	// this endpoint lets the UI surface "115 登录已失效" with a login shortcut.
	checkOnly := r.URL.Query().Get("check") == "1"
	u, err := s.downURLForUA(ctx, cfg, item, ua, r.URL.Query().Get("fresh") == "1")
	if err != nil {
		if pan115.IsAuthError(err) {
			s.writePan115AuthRequired(w)
			return
		}
		if checkOnly {
			writeErr(w, http.StatusBadGateway, "获取 115 直链失败："+err.Error())
			return
		}
		// Some third-party players use a UA that 115's downurl API/WAF rejects.
		// Fall back to the Range-capable server relay instead of returning 502.
		log.Printf("play direct %s: downurl failed for client UA, fallback to proxy: %v", id, err)
		s.redirectPlayProxy(w, r, cfg, id)
		return
	}
	if checkOnly {
		writeJSON(w, http.StatusOK, map[string]any{"ok": true})
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Referrer-Policy", "no-referrer")
	http.Redirect(w, r, u, http.StatusFound)
}

func (s *Server) redirectPlayProxy(w http.ResponseWriter, r *http.Request, cfg store.Config, id string) {
	target := strmBaseURL(r, cfg) + "/api/play/" + id + "/proxy"
	if key := r.URL.Query().Get("key"); key != "" {
		target += "?key=" + url.QueryEscape(key)
	}
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Referrer-Policy", "no-referrer")
	http.Redirect(w, r, target, http.StatusFound)
}

// handlePlayProxy proxies the 115 file through the server (Range supported),
// used as fallback when the browser cannot follow the 302 (e.g. header checks).
func (s *Server) handlePlayProxy(w http.ResponseWriter, r *http.Request) {
	if idn := s.currentIdentity(r); !idn.CanRelay() {
		writeErr(w, 403, "当前账号未开通 NAS 纯转发权限，请联系管理员在账号管理中开启")
		return
	}
	id := r.PathValue("id")
	item, cfg := s.findItem(id)
	if item == nil {
		writeErr(w, 404, "影视库中不存在该文件")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	u, err := s.downURL(ctx, cfg, item)
	if err != nil {
		if pan115.IsAuthError(err) {
			s.writePan115AuthRequired(w)
			return
		}
		writeErr(w, 502, "获取 115 直链失败："+err.Error())
		return
	}
	req, _ := http.NewRequestWithContext(r.Context(), http.MethodGet, u, nil)
	req.Header.Set("User-Agent", playUA)
	req.Header.Set("Accept-Encoding", "identity")
	if rg := r.Header.Get("Range"); rg != "" {
		req.Header.Set("Range", rg)
	}
	resp, err := (&http.Client{Timeout: 0}).Do(req)
	if err != nil {
		writeErr(w, 502, "代理请求失败："+err.Error())
		return
	}
	defer resp.Body.Close()
	for _, h := range []string{"Content-Type", "Content-Length", "Content-Range", "Accept-Ranges", "Last-Modified", "ETag"} {
		if v := resp.Header.Get(h); v != "" {
			w.Header().Set(h, v)
		}
	}
	if resp.Header.Get("Accept-Ranges") == "" {
		w.Header().Set("Accept-Ranges", "bytes")
	}
	w.WriteHeader(resp.StatusCode)
	if r.Method == http.MethodHead {
		return
	}
	_, _ = io.Copy(w, resp.Body)
}

// ---------- ISO cache ----------

func isoFilePath(cfg store.Config, id string) string {
	dir := strings.TrimSpace(cfg.Play.CacheDir)
	if dir == "" {
		dir = "./data/cache"
	}
	if abs, err := filepath.Abs(dir); err == nil {
		dir = abs
	}
	return filepath.Join(dir, "iso", id+".iso")
}

func (s *Server) getISOJob(id, path string) *isoJob {
	s.isoMu.Lock()
	defer s.isoMu.Unlock()
	j, ok := s.isos[id]
	if !ok {
		j = &isoJob{path: path}
		s.isos[id] = j
	}
	return j
}

func (s *Server) isoState(item *store.LibItem, cfg store.Config) isoState {
	path := isoFilePath(cfg, item.ID)
	j := s.getISOJob(item.ID, path)
	st := isoState{Path: path}
	if fi, err := os.Stat(path); err == nil && fi.Size() > 0 && (item.Size <= 0 || fi.Size() == item.Size) {
		st.Cached = true
		return st
	}
	j.mu.Lock()
	st.Downloading = j.downloading
	st.Downloaded = j.downloaded
	st.Total = j.total
	st.Error = j.err
	j.mu.Unlock()
	if st.Total == 0 {
		st.Total = item.Size
	}
	return st
}

// startISODownload begins downloading the ISO to the cache dir (idempotent).
// This is only the fallback path for disc images that cannot be streamed on
// demand; cancel it with stopISODownload when the client leaves the player.
func (s *Server) startISODownload(item *store.LibItem, cfg store.Config) {
	path := isoFilePath(cfg, item.ID)
	j := s.getISOJob(item.ID, path)
	j.mu.Lock()
	if j.downloading {
		j.mu.Unlock()
		return
	}
	bg, cancel := context.WithTimeout(context.Background(), 8*time.Hour)
	j.downloading = true
	j.done = false
	j.err = ""
	j.downloaded = 0
	j.total = item.Size
	j.startedAt = time.Now()
	j.part = path + ".part"
	j.cancel = cancel
	j.mu.Unlock()

	go func(it store.LibItem, c store.Config, target, part string, bg context.Context, cancel context.CancelFunc) {
		defer cancel()
		fail := func(err error) {
			cancelled := bg.Err() != nil
			if cancelled {
				err = errors.New("已取消缓存")
			}
			j.mu.Lock()
			j.downloading = false
			j.cancel = nil
			if cancelled {
				j.err = ""
				j.downloaded = 0
			} else {
				j.err = err.Error()
			}
			j.mu.Unlock()
			if !cancelled {
				log.Printf("iso cache %s failed: %v", it.ID, err)
			}
		}
		u, err := s.downURL(bg, c, &it)
		if err != nil {
			fail(err)
			return
		}
		req, _ := http.NewRequestWithContext(bg, http.MethodGet, u, nil)
		req.Header.Set("User-Agent", playUA)
		resp, err := (&http.Client{}).Do(req)
		if err != nil {
			fail(err)
			return
		}
		defer resp.Body.Close()
		if resp.StatusCode >= 400 {
			fail(fmt.Errorf("CDN HTTP %d", resp.StatusCode))
			return
		}
		if err := os.MkdirAll(filepath.Dir(target), 0o755); err != nil {
			fail(err)
			return
		}
		f, err := os.Create(part)
		if err != nil {
			fail(err)
			return
		}
		if resp.ContentLength > 0 {
			j.mu.Lock()
			j.total = resp.ContentLength
			j.mu.Unlock()
		}
		buf := make([]byte, 1<<20)
		var written int64
		for {
			n, er := resp.Body.Read(buf)
			if n > 0 {
				if _, ew := f.Write(buf[:n]); ew != nil {
					f.Close()
					os.Remove(part)
					fail(ew)
					return
				}
				written += int64(n)
				j.mu.Lock()
				j.downloaded = written
				j.mu.Unlock()
			}
			if er != nil {
				if er == io.EOF {
					break
				}
				f.Close()
				os.Remove(part)
				fail(er)
				return
			}
		}
		f.Close()
		if bg.Err() != nil {
			os.Remove(part)
			fail(bg.Err())
			return
		}
		if it.Size > 0 && written != it.Size {
			// Size mismatch is not always fatal (CDN may compress), keep the file.
			log.Printf("iso cache %s size mismatch: got %d want %d", it.ID, written, it.Size)
		}
		if err := os.Rename(part, target); err != nil {
			os.Remove(part)
			fail(err)
			return
		}
		j.mu.Lock()
		j.downloading = false
		j.done = true
		j.cancel = nil
		j.downloaded = written
		j.mu.Unlock()
		log.Printf("iso cache %s ready: %s", it.ID, target)
	}(*item, cfg, path, path+".part", bg, cancel)
}

// handleISOCancel stops an in-flight fallback ISO cache download and removes
// its partial file when the client leaves the player page.
func (s *Server) handleISOCancel(w http.ResponseWriter, r *http.Request) {
	if idn := s.currentIdentity(r); !idn.CanRelay() {
		writeErr(w, 403, "当前账号未开通 NAS 纯转发权限，请联系管理员在账号管理中开启")
		return
	}
	id := r.PathValue("id")
	item, cfg := s.findItem(id)
	if item == nil {
		writeErr(w, 404, "影视库中不存在该文件")
		return
	}
	s.stopISODownload(id)
	_ = os.Remove(isoFilePath(cfg, id) + ".part")
	writeJSON(w, 200, map[string]any{"ok": true})
}

// ---------- Stream ----------

func setStreamHeaders(w http.ResponseWriter) {
	h := w.Header()
	h.Set("Content-Type", "video/mp4")
	h.Set("Cache-Control", "no-store, no-transform")
	h.Set("X-Accel-Buffering", "no")
	h.Set("Access-Control-Allow-Origin", "*")
}

func (s *Server) handlePlayStream(w http.ResponseWriter, r *http.Request) {
	if idn := s.currentIdentity(r); !idn.CanRelay() {
		writeErr(w, 403, "当前账号未开通 NAS 纯转发权限，请联系管理员在账号管理中开启")
		return
	}
	id := r.PathValue("id")
	item, cfg := s.findItem(id)
	if item == nil {
		writeErr(w, 404, "影视库中不存在该文件")
		return
	}
	// Some STRM players probe with HEAD first. Do not start FFmpeg for a HEAD
	// request; return the streaming headers immediately.
	if r.Method == http.MethodHead {
		setStreamHeaders(w)
		w.WriteHeader(http.StatusOK)
		return
	}
	ffmpeg := strings.TrimSpace(cfg.Play.FFmpeg)
	if ffmpeg == "" {
		ffmpeg, _ = media.FindFFmpeg(cfg.Play.FFmpeg, cfg.Play.FFprobe)
	}
	if ffmpeg == "" {
		writeErr(w, 500, "未找到 ffmpeg，请在「系统设置 → 播放与硬件加速」中配置 ffmpeg 路径")
		return
	}
	q := r.URL.Query()
	start, _ := strconv.ParseFloat(q.Get("t"), 64)
	if start < 0 {
		start = 0
	}
	quality := cfg.Play.Quality
	if v := q.Get("q"); v == "original" || v == "1080" || v == "720" || v == "480" {
		quality = v
	}
	iso := media.IsISO(item.FileName)

	// Use cached probe info only: a remote ffprobe can add many seconds before
	// ffmpeg starts, and the browser fallback already handles incompatible codecs.
	entry := s.cachedProbe(item)
	var probe *media.ProbeInfo
	if entry != nil {
		probe = entry.probe
	}
	mode := q.Get("mode")
	if mode == "" {
		if entry != nil {
			mode, _ = media.DecideMode(probe, item.FileName)
			if mode == media.ModeDirect {
				mode = media.ModeRemux
			}
		} else {
			mode = media.ModeRemux
		}
	}
	if mode == media.ModeDirect || (mode != media.ModeRemux && mode != media.ModeTranscode) {
		mode = media.ModeRemux
	}
	if iso {
		mode = media.ModeTranscode // disc images need full decode
	}

	enc := media.ResolveEncoder(cfg.Play.HWCache, cfg.Play.Encoder)
	if v := q.Get("enc"); v == "auto" || v == "nvenc" || v == "qsv" || v == "vaapi" || v == "amf" || v == "videotoolbox" || v == "software" {
		enc = media.ResolveEncoder(cfg.Play.HWCache, v)
	}

	var input string
	// ISO 直通标记：input 是服务器本机的虚拟流地址（/iso-virtual/...），
	// ffmpeg 边读边转码；isoLocal 表示回退到整盘缓存后的本地 .iso 文件。
	isoDirect := false
	if iso {
		title, planErr := s.isoDirectPlan(r.Context(), cfg, item)
		if planErr == nil {
			sctx, scancel := context.WithCancel(r.Context())
			st, oerr := s.openISOStream(sctx, cfg, item)
			if oerr != nil {
				scancel()
				log.Printf("play stream %s: ISO direct open failed: %v", id, oerr)
				writeErr(w, 502, "读取 ISO 内视频流失败："+oerr.Error())
				return
			}
			token := s.registerISOMount(st, scancel)
			defer s.unregisterISOMount(token)
			input = s.isoLocalBaseURL(r) + "/iso-virtual/" + token
			isoDirect = true
			log.Printf("play stream %s: ISO 直通播放 %s（%d 字节，不整盘缓存）", id, title, st.total)
		} else {
			// 兜底：无法解析光盘结构时退回整盘缓存后播放。
			st := s.isoState(item, cfg)
			if !st.Cached {
				s.startISODownload(item, cfg)
				st = s.isoState(item, cfg)
				writeJSON(w, http.StatusAccepted, map[string]any{"status": "caching", "iso": st, "message": "该 ISO 无法按需直通读取，正在缓存到本地后播放"})
				return
			}
			input = st.Path
		}
	} else {
		if strings.TrimSpace(cfg.Pan115.Cookie) == "" {
			writeErr(w, 400, "请先在系统设置中登录 115 网盘")
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
		u, err := s.downURL(ctx, cfg, item)
		cancel()
		if err != nil {
			writeErr(w, 502, "获取 115 下载地址失败："+err.Error())
			return
		}
		input = u
	}
	isoLocal := iso && !isoDirect

	aidx := media.DefaultAudioIndex(probe)
	if q.Get("aidx") != "" {
		if v, err := strconv.Atoi(q.Get("aidx")); err == nil && v >= 0 {
			aidx = v
		}
	}
	if probe != nil && len(probe.Audios) > 0 && aidx >= len(probe.Audios) {
		aidx = media.DefaultAudioIndex(probe)
	}
	// AV3A and similar tracks have no ffmpeg decoder (codecName "", "none" or
	// "av3a"). Default to a decodable track (e.g. AAC) instead of failing or
	// silently producing an audio-less stream.
	if probe != nil && aidx < len(probe.Audios) && !media.AudioDecodableByFFmpeg(probe.Audios[aidx]) {
		alt := media.DefaultAudioIndex(probe)
		log.Printf("play stream %s audio track %d codec=%q has no decoder, using track %d", id, aidx, probe.Audios[aidx].CodecName, alt)
		aidx = alt
	}
	streamUA := playUA
	if isoDirect {
		streamUA = "" // 本机虚拟地址无需附带 115 UA
	}
	base := media.StreamOptions{
		Mode: mode, Input: input, Start: start, Remote: !iso || isoDirect, UserAgent: streamUA,
		Probe: probe, Encoder: enc, Quality: quality, ISO: isoLocal, HwDecode: true,
		AudioIndex: aidx,
	}
	if cfg.Play.HWCache != nil {
		base.QSVDevice = cfg.Play.HWCache.QSVDevice
		base.VAAPIDevice = cfg.Play.HWCache.VAAPIDevice
	}
	// attemptsForAudio builds an ordered fallback list for one audio track:
	// lossless remux first, then libplacebo GPU tone-map transcode, then CPU
	// zscale tone-map (for ffmpeg builds without libplacebo/Vulkan), then
	// software-encoded variants that do not repeat a known-bad filter chain.
	attemptsForAudio := func(ai int) []media.StreamOptions {
		b := base
		b.AudioIndex = ai
		hasToneMap := probe != nil && media.NeedsToneMap(probe)
		// Dedupe by the actual ffmpeg command line (not struct fields) while
		// preserving order: e.g. QSV disables hw decode under tone mapping, so
		// HwDecode=true/false can produce the exact same ffmpeg invocation.
		var out []media.StreamOptions
		seen := map[string]bool{}
		add := func(s media.StreamOptions) {
			k := strings.Join(media.BuildStreamArgs(s), "\x00")
			if !seen[k] {
				seen[k] = true
				out = append(out, s)
			}
		}
		if mode == media.ModeRemux {
			add(b)
			tr := b
			tr.Mode = media.ModeTranscode
			add(tr)
			if b.QSVDevice != "" {
				plain := tr
				plain.QSVDevice = ""
				add(plain)
			}
			if enc != "software" {
				// Keep hardware encoding (h264_qsv etc.) with CPU decode before
				// dropping all the way to libx264 software encoding.
				cpuDec := tr
				cpuDec.HwDecode = false
				add(cpuDec)
			}
			if hasToneMap {
				zt := tr
				zt.ToneMapEngine = "zscale"
				zt.HwDecode = false
				add(zt)
			}
			if enc != "software" {
				sw := tr
				sw.Encoder = "software"
				sw.HwDecode = false
				if hasToneMap {
					// Avoid retrying libplacebo on CPU when its filter chain already failed.
					sw.ToneMapEngine = "zscale"
				}
				add(sw)
			}
		} else {
			add(b)
			if b.QSVDevice != "" {
				plain := b
				plain.QSVDevice = ""
				add(plain)
			}
			if enc != "software" {
				// Fallback tier between pure-GPU QSV (scale_qsv) and libx264:
				// software decode + software scale + h264_qsv hardware encode.
				cpuDec := b
				cpuDec.HwDecode = false
				add(cpuDec)
			}
			if hasToneMap {
				legacy := b
				legacy.ToneMapEngine = "zscale"
				legacy.HwDecode = false
				add(legacy)
			}
			if enc != "software" {
				sw := b
				sw.Encoder = "software"
				sw.HwDecode = false
				add(sw)
			}
			if hasToneMap {
				// Last tone-mapped resort: software encode + CPU zscale chain.
				zsw := b
				zsw.ToneMapEngine = "zscale"
				zsw.HwDecode = false
				zsw.Encoder = "software"
				add(zsw)
			}
		}
		if isoLocal {
			// 整盘缓存到本地的回退路径：按 dvdvideo / bluray 尝试读取本地镜像。
			extra := []media.StreamOptions{}
			for _, a := range out {
				dd := a
				dd.PreInput = []string{"-f", "dvdvideo"}
				extra = append(extra, dd)
			}
			br := b
			br.Input = "bluray:" + input
			br.ISO = false
			extra = append(extra, br)
			if enc != "software" {
				brsw := br
				brsw.Encoder = "software"
				brsw.HwDecode = false
				extra = append(extra, brsw)
			}
			out = append(out, extra...)
		}
		// If tone-mapped transcode is unavailable, still deliver playback via
		// lossless remux rather than failing outright.
		if mode == media.ModeTranscode && hasToneMap {
			last := b
			last.Mode = media.ModeRemux
			last.ToneMapEngine = ""
			out = append(out, last)
		}
		return out
	}

	if probe == nil {
		// Probe cache was missing or stale (e.g. unknown audio codec from an
		// older ffprobe): refresh it in the background for subsequent plays.
		s.startBackgroundProbe(item, cfg)
	}
	// Bound concurrent ffmpeg processes: two simultaneous 4K transcodes are
	// enough to starve a low-power NAS.
	select {
	case s.streamSem <- struct{}{}:
		defer func() { <-s.streamSem }()
	default:
		writeErr(w, http.StatusTooManyRequests, "当前转码任务已满，请稍后再试；条件允许时请使用 302 直连播放")
		return
	}
	attempts := attemptsForAudio(aidx)
	switchedAudio := false

	var lastErr error
	for i := 0; i < len(attempts); i++ {
		if r.Context().Err() != nil {
			return
		}
		att := attempts[i]
		args := media.BuildStreamArgs(att)
		n, err := runFFmpegAttempt(r.Context(), w, ffmpeg, args)
		if n > 0 {
			if err != nil {
				log.Printf("play stream %s ended: %v (mode=%s enc=%s attempt=%d bytes=%d)", id, err, att.Mode, att.Encoder, i, n)
			}
			return
		}
		lastErr = err
		msg := ""
		if err != nil {
			msg = err.Error()
		}
		log.Printf("play stream %s attempt %d failed (reqMode=%s attMode=%s enc=%s tone=%s aidx=%d): %v", id, i, mode, att.Mode, att.Encoder, att.ToneMapEngine, att.AudioIndex, err)
		// If the audio stream itself cannot be decoded, retry remaining fallbacks
		// with a compatible audio track (e.g. AAC) instead of repeating failures.
		if !switchedAudio && media.IsAudioDecoderError(msg) {
			if altAudio := media.FallbackAudioIndex(probe, att.AudioIndex); altAudio >= 0 {
				switchedAudio = true
				log.Printf("play stream %s switching audio track %d -> %d after decoder failure", id, att.AudioIndex, altAudio)
				attempts = attemptsForAudio(altAudio)
				i = -1
			}
		}
	}
	if lastErr == nil {
		lastErr = errors.New("ffmpeg 未输出任何数据")
	}
	writeErr(w, 502, "转码失败："+lastErr.Error())
}

type limitedBuffer struct {
	buf *bytes.Buffer
	max int
}

func (l *limitedBuffer) Write(p []byte) (int, error) {
	if l.buf.Len() < l.max {
		remain := l.max - l.buf.Len()
		if len(p) > remain {
			l.buf.Write(p[:remain])
		} else {
			l.buf.Write(p)
		}
	}
	return len(p), nil
}

// runFFmpegAttempt starts ffmpeg and pipes its stdout to the client. Headers
// are only written once the first byte of output arrives, so that a failing
// attempt can still fall back to another encoder.
func runFFmpegAttempt(ctx context.Context, w http.ResponseWriter, ffmpeg string, args []string) (int64, error) {
	cmd := exec.CommandContext(ctx, ffmpeg, args...)
	cmd.Env = media.CleanEnv("VK_LOADER_LAYERS_DISABLE=~all~")
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return 0, err
	}
	errBuf := &bytes.Buffer{}
	cmd.Stderr = &limitedBuffer{buf: errBuf, max: 8192}
	if err := cmd.Start(); err != nil {
		return 0, err
	}
	flusher, _ := w.(http.Flusher)
	buf := make([]byte, 128*1024)
	moofTag := []byte("moof")
	var total int64
	headerSet := false
	moofSeen := false
	var carry [3]byte
	var writeErr error
	for {
		nr, er := stdout.Read(buf)
		if nr > 0 {
			if !moofSeen {
				// Check boundary-straddling occurrences without copying the chunk.
				if bytes.Contains(buf[:nr], moofTag) {
					moofSeen = true
				} else {
					var win [7]byte
					nw := copy(win[:3], carry[:])
					copy(win[3:3+nw], buf[:min(nr, 4)])
					if bytes.Contains(win[:3+min(nr, 4)], moofTag) {
						moofSeen = true
					}
				}
				if nr >= 3 {
					copy(carry[:], buf[nr-3:nr])
				}
			}
			if !headerSet {
				setStreamHeaders(w)
				w.WriteHeader(200)
				headerSet = true
			}
			if _, ew := w.Write(buf[:nr]); ew != nil {
				writeErr = ew
				_ = cmd.Process.Kill()
				break
			}
			if flusher != nil {
				flusher.Flush()
			}
			total += int64(nr)
		}
		if er != nil {
			break
		}
	}
	waitErr := cmd.Wait()
	if writeErr != nil {
		return total, nil // client disconnected; not an error
	}
	// An fMP4 header (ftyp+empty moov) alone is unplayable: if ffmpeg exited with
	// an error before emitting any media fragment, report failure so the caller
	// can try the next encoder or fallback audio track.
	if total > 0 && (moofSeen || waitErr == nil) {
		return total, nil
	}
	if waitErr != nil && total > 0 {
		log.Printf("play stream ffmpeg exited before first fragment (bytes=%d): %v", total, waitErr)
	}
	msg := strings.TrimSpace(errBuf.String())
	if msg == "" {
		msg = fmt.Sprint(waitErr)
	}
	return 0, errors.New(msg)
}
