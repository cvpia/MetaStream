package server

import (
	"context"
	"encoding/base32"
	"encoding/hex"
	"errors"
	"fmt"
	"log"
	"net"
	"net/http"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"

	"meta/internal/pan115"
	"meta/internal/store"
)

var (
	reMagnetHash = regexp.MustCompile(`(?i)btih:([a-z0-9]{32,40})`)
	reHex40      = regexp.MustCompile(`^[0-9a-f]{40}$`)
)

// magnetInfoHash extracts the info-hash from a magnet URI. Base32 btih values
// (32 chars) are normalized to the 40-char hex form 115 task lists use.
func magnetInfoHash(link string) string {
	m := reMagnetHash.FindStringSubmatch(link)
	if len(m) != 2 {
		return ""
	}
	raw := strings.ToLower(m[1])
	if reHex40.MatchString(raw) {
		return raw
	}
	if len(raw) == 32 {
		if b, err := base32.StdEncoding.WithPadding(base32.NoPadding).DecodeString(strings.ToUpper(raw)); err == nil && len(b) == 20 {
			return hex.EncodeToString(b)
		}
	}
	return raw
}

func findOfflineTask(tasks []pan115.OfflineTask, infoHash string) *pan115.OfflineTask {
	infoHash = strings.ToLower(strings.TrimSpace(infoHash))
	if infoHash == "" {
		return nil
	}
	for i := range tasks {
		if strings.EqualFold(tasks[i].InfoHash, infoHash) {
			return &tasks[i]
		}
	}
	for i := range tasks {
		if strings.Contains(strings.ToLower(tasks[i].URL), infoHash) {
			return &tasks[i]
		}
	}
	return nil
}

type offlineStability struct {
	sig   string
	count int
}

// listRecentOfflineTasks fetches up to 3 pages (150 most recent tasks) so a
// newly pushed magnet is not missed when older failed/deleted tasks crowd page 1.
func listRecentOfflineTasks(ctx context.Context, client *pan115.Client) ([]pan115.OfflineTask, error) {
	var all []pan115.OfflineTask
	seen := map[string]bool{}
	for page := 1; page <= 3; page++ {
		pctx, cancel := context.WithTimeout(ctx, 25*time.Second)
		tasks, err := client.ListOfflineTasksPage(pctx, page, 50)
		cancel()
		if err != nil {
			return nil, err
		}
		for _, t := range tasks {
			key := strings.ToLower(t.InfoHash) + "|" + t.FileID + "|" + strconv.Itoa(t.Status)
			if !seen[key] {
				seen[key] = true
				all = append(all, t)
			}
		}
		if len(tasks) < 50 {
			break
		}
	}
	return all, nil
}

// handleOfflinePush pushes a magnet (from resourceId via lazy Access, or an
// explicit magnet string) into 115 cloud download (115云下载). Instant-cache
// magnets complete within seconds and are imported into the library right
// away; still-downloading tasks are tracked in SQLite and reconciled by a
// background ticker until completed (survives server restarts and runs >20m).
func (s *Server) handleOfflinePush(w http.ResponseWriter, r *http.Request) {
	var in struct {
		transferReq
		Magnet string `json:"magnet"`
		Link   string `json:"link"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	res, err := s.offlinePushCore(r.Context(), r, in.transferReq, firstNonEmpty(in.Magnet, in.Link))
	if err != nil {
		writeErr(w, 502, err.Error())
		return
	}
	writeJSON(w, 200, res)
}

// offlinePushCore pushes a magnet or eD2k (电驴) link to 115 cloud download.
// Returns a result map usable by both HTTP handlers and the auto-plan engine.
func (s *Server) offlinePushCore(baseCtx context.Context, r *http.Request, in transferReq, rawLink string) (map[string]any, error) {
	cfg := s.cfg()
	if strings.TrimSpace(cfg.Pan115.Cookie) == "" {
		return nil, errors.New("请先在「系统设置 → 115 网盘」登录账号")
	}
	link := strings.TrimSpace(rawLink)
	if link == "" && in.ResourceID != 0 {
		ctx0, cancel0 := context.WithTimeout(baseCtx, 30*time.Second)
		resolved, _, _, err := s.resolveResourceLink(ctx0, in.ResourceID)
		cancel0()
		if err != nil {
			return nil, fmt.Errorf("获取云下载链接失败：%w", err)
		}
		link = strings.TrimSpace(resolved)
	}
	lowerLink := strings.ToLower(link)
	isMagnet := strings.HasPrefix(lowerLink, "magnet:")
	isED2K := strings.HasPrefix(lowerLink, "ed2k://")
	if !isMagnet && !isED2K {
		return nil, errors.New("不是有效的磁力或电驴链接（magnet:?xt=… / ed2k://…）")
	}
	infoHash := ""
	if isMagnet {
		infoHash = magnetInfoHash(link)
	} else {
		infoHash = ed2kHash(link)
	}
	if in.Poster == "" || in.Backdrop == "" {
		pctx, pcancel := context.WithTimeout(baseCtx, 15*time.Second)
		poster, backdrop := s.lookupTMDBArtwork(pctx, in.Title, in.MediaType)
		pcancel()
		if in.Poster == "" {
			in.Poster = poster
		}
		if in.Backdrop == "" {
			in.Backdrop = backdrop
		}
	}
	if in.Original == "" {
		// keep lib metadata tidy when not supplied by caller
		in.Original = in.Title
	}

	client := pan115.New(cfg.Pan115.Cookie)
	ctx, cancel := context.WithTimeout(baseCtx, 50*time.Second)
	defer cancel()

	s.enrichTransferForCategory(ctx, &in)
	tf, err := s.prepareTargetFolder(ctx, client, cfg, in, "")
	if err != nil {
		return nil, err
	}
	targetCID, title := tf.TargetCID, tf.Title
	retHash, err := client.AddOfflineURL(ctx, link, targetCID)
	if err != nil {
		s.log().Error("offline", "推送 115 云下载失败", err, map[string]any{"title": title, "kind": linkKind(link)})
		return nil, err
	}
	if h := strings.ToLower(strings.TrimSpace(retHash)); reHex40.MatchString(h) {
		infoHash = h
	} else if infoHash == "" {
		infoHash = h
	}

	sourceKey := infoHash
	if isED2K {
		sourceKey = "ed2k:" + firstNonEmpty(ed2kHash(link), infoHash)
	}
	rec := &store.TransferRecord{
		Kind: "offline", Title: title, MediaType: in.MediaType, TMDBID: in.TMDBID,
		Category: tf.Category, PanPath: tf.PanPath, StrmDir: cfg.Play.STRMDir,
		Source: sourceKey, ResourceID: in.ResourceID, Status: "downloading",
	}
	_ = s.st.RecordTransfer(rec)
	s.log().Info("offline", "已推送 115 云下载", map[string]any{
		"title": title, "kind": linkKind(link), "panPath": tf.PanPath, "resourceId": in.ResourceID,
	})

	// Poll briefly for popular magnets that 115 caches instantly ("秒下").
	// Never import while the cloud-download task is still transferring.
	deadline := time.Now().Add(15 * time.Second)
	for {
		var taskDone bool
		var taskFailed bool
		if tasks, terr := client.ListOfflineTasksPage(ctx, 1, 50); terr == nil {
			if t := findOfflineTask(tasks, infoHash); t != nil {
				if t.Failed() {
					taskFailed = true
				} else if t.Done() {
					taskDone = true
				}
			}
		}
		if taskFailed {
			rec.Status, rec.Message = "failed", "115 云下载任务失败（下载失败/链接被屏蔽或失效）"
			_ = s.st.RecordTransfer(rec)
			s.log().Warn("offline", "115 云下载任务失败", map[string]any{"title": title, "hash": infoHash})
			return nil, errors.New(rec.Message)
		}
		videos, verr := s.recursiveVideos(ctx, client, targetCID, 4)
		if taskDone && verr == nil && len(videos) > 0 {
			items, ierr := s.importTargetFolder(ctx, client, r, tf, in)
			if ierr == nil {
				rec.Status, rec.ItemCount, rec.Message = "completed", len(items), ""
				_ = s.st.RecordTransfer(rec)
				s.log().Info("offline", "115 云下载秒下入库完成", map[string]any{"title": title, "items": len(items), "panPath": tf.PanPath})
				s.notifyEvent("transfer.completed", map[string]string{
					"title": title, "count": strconv.Itoa(len(items)), "path": tf.PanPath,
				})
				return map[string]any{
					"ok": true, "completed": true, "folder": tf.RelDir, "panPath": tf.PanPath, "category": tf.Category,
					"mount": mountDirName(cfg.Mount), "targetCid": targetCID, "items": items, "count": len(items),
				}, nil
			}
			var sb *sieveBlockedError
			if errors.As(ierr, &sb) {
				rec.Status, rec.Message = "failed", sb.Error()
				_ = s.st.RecordTransfer(rec)
				s.log().Warn("offline", "115 云下载内容被内容筛选中止", map[string]any{"title": title, "reason": sb.Reason})
				return nil, ierr
			}
		}
		if !time.Now().Before(deadline) {
			break
		}
		select {
		case <-ctx.Done():
		case <-time.After(3 * time.Second):
		}
	}

	return map[string]any{
		"ok": true, "completed": false, "folder": tf.RelDir, "panPath": tf.PanPath, "category": tf.Category,
		"mount": mountDirName(cfg.Mount), "targetCid": targetCID,
		"infoHash": infoHash, "watching": true,
		"message":   "已推送到 115 云下载，正在离线下载；下载完成后会自动同步到影视库（可在 115 云下载查看进度）",
		"startedAt": time.Now(),
	}, nil
}

// offlineReconcilerLoop reconciles all pending offline downloads from SQLite
// every 20s. Because state lives in transfer_records rather than goroutines,
// unfinished cloud downloads resume automatically after server/container restarts.
func (s *Server) offlineReconcilerLoop() {
	timer := time.NewTimer(8 * time.Second)
	defer timer.Stop()
	<-timer.C
	s.reconcileOfflineTransfers()
	ticker := time.NewTicker(20 * time.Second)
	defer ticker.Stop()
	for range ticker.C {
		s.reconcileOfflineTransfers()
	}
}

func (s *Server) reconcileOfflineTransfers() {
	if !s.offlineRunMu.TryLock() {
		return
	}
	defer s.offlineRunMu.Unlock()

	cfg := s.cfg()
	if strings.TrimSpace(cfg.Pan115.Cookie) == "" {
		return
	}
	recs, err := s.st.ListTransfers(500)
	if err != nil {
		return
	}
	var active []*store.TransferRecord
	for i := range recs {
		r := &recs[i]
		if r.Kind == "offline" && r.Status == "downloading" {
			active = append(active, r)
		}
	}
	if len(active) == 0 {
		return
	}
	// Oldest first for fair processing.
	sort.Slice(active, func(i, j int) bool { return active[i].ID < active[j].ID })

	client := pan115.New(cfg.Pan115.Cookie)
	ctx, cancel := context.WithTimeout(context.Background(), 120*time.Second)
	defer cancel()

	tasks, terr := listRecentOfflineTasks(ctx, client)
	if terr != nil {
		s.markPan115AuthError(terr)
		// Never guess task disappearance when the API itself failed: importing
		// from folder contents while the task is still running risks partial files.
		log.Printf("[offline] list cloud-download tasks failed, skip tick: %v", terr)
		return
	}
	for _, rec := range active {
		s.reconcileOneOffline(ctx, client, cfg, tasks, rec)
	}
}

func (s *Server) reconcileOneOffline(ctx context.Context, client *pan115.Client, cfg store.Config, tasks []pan115.OfflineTask, rec *store.TransferRecord) {
	infoHash := strings.ToLower(strings.TrimSpace(rec.Source))
	t := findOfflineTask(tasks, infoHash)

	if t != nil && t.Failed() {
		s.offlineMu.Lock()
		s.offlineFailSeen[rec.ID]++
		n := s.offlineFailSeen[rec.ID]
		s.offlineMu.Unlock()
		if n < 2 {
			// Two consecutive failed observations (~40s apart) avoid killing a
			// task that the user just clicked retry on inside the 115 app.
			return
		}
		rec.Status = "failed"
		rec.Message = "115 云下载失败（" + t.FailReason() + "）"
		_ = s.st.RecordTransfer(rec)
		s.clearOfflineTrackers(rec.ID)
		log.Printf("[offline] task failed for %s: %s", rec.Title, t.FailReason())
		s.notifyEvent("transfer.failed", map[string]string{"title": rec.Title, "error": rec.Message})
		return
	}

	// Clear previous transient fail counter once task is progressing.
	s.offlineMu.Lock()
	delete(s.offlineFailSeen, rec.ID)
	s.offlineMu.Unlock()

	targetCID, err := s.resolveOfflineTargetCID(ctx, client, rec)
	if err != nil {
		log.Printf("[offline] resolve target folder for %s failed: %v", rec.Title, err)
		return
	}
	tf := &targetFolderResult{
		TargetCID: targetCID, Title: rec.Title, PanPath: rec.PanPath, Category: rec.Category,
	}
	parts := strings.Split(strings.Trim(rec.PanPath, "/"), "/")
	if len(parts) > 1 {
		tf.RelDir = strings.Join(parts[1:], "/")
	}
	in := transferReq{
		Title: rec.Title, MediaType: rec.MediaType, TMDBID: rec.TMDBID, ResourceID: rec.ResourceID,
	}

	shouldImport := false
	if t != nil && t.Done() {
		s.resetOfflineStable(rec.ID)
		shouldImport = true
	} else if t != nil {
		s.resetOfflineStable(rec.ID)
		// Task explicitly exists and is still downloading: never guess from folder.
		msg := fmt.Sprintf("115 云下载中 %.1f%%", t.Percent)
		if rec.Message != msg {
			rec.Message = msg
			_ = s.st.RecordTransfer(rec)
		}
		return
	} else {
		// Task not found in the recent task list (user cleared finished tasks in
		// 115, or older than the fetched pages): fall back to a folder content
		// stability check after a grace period.
		if time.Since(rec.CreatedAt) < 90*time.Second {
			return
		}
		videos, verr := s.recursiveVideos(ctx, client, targetCID, 4)
		if verr != nil || len(videos) == 0 {
			s.resetOfflineStable(rec.ID)
			return
		}
		sig := videosSignature(videos)
		s.offlineMu.Lock()
		st := s.offlineStable[rec.ID]
		if st.sig == sig {
			st.count++
		} else {
			st = offlineStability{sig: sig, count: 1}
		}
		s.offlineStable[rec.ID] = st
		n := st.count
		s.offlineMu.Unlock()
		shouldImport = n >= 3
	}

	if !shouldImport {
		return
	}
	ictx, icancel := context.WithTimeout(context.Background(), 120*time.Second)
	defer icancel()
	req := offlineImportRequest(cfg)
	items, ierr := s.importTargetFolder(ictx, client, req, tf, in)
	if ierr != nil && t != nil && t.CID != "" && t.CID != targetCID && t.FileID != "" && t.FileID != t.CID {
		// 115 saved the task outside the requested folder: import the task's
		// own root folder (t.FileID) instead of giving up.
		tfAlt := *tf
		tfAlt.TargetCID = t.FileID
		items, ierr = s.importTargetFolder(ictx, client, req, &tfAlt, in)
	}
	if ierr != nil {
		var sb *sieveBlockedError
		if errors.As(ierr, &sb) {
			rec.Status, rec.Message = "failed", sb.Error()
			_ = s.st.RecordTransfer(rec)
			s.clearOfflineTrackers(rec.ID)
			log.Printf("[sieve] offline download rejected for %s: %s", rec.Title, sb.Reason)
			return
		}
		log.Printf("[offline] import %s not ready/failed: %v", rec.Title, ierr)
		return
	}
	rec.Status, rec.ItemCount, rec.Message = "completed", len(items), ""
	_ = s.st.RecordTransfer(rec)
	s.clearOfflineTrackers(rec.ID)
	log.Printf("[offline] imported %d videos from cloud download into library: %s", len(items), rec.Title)
	s.notifyEvent("transfer.completed", map[string]string{
		"title": rec.Title, "count": strconv.Itoa(len(items)), "path": rec.PanPath,
	})
}

func (s *Server) resetOfflineStable(recID int64) {
	s.offlineMu.Lock()
	delete(s.offlineStable, recID)
	s.offlineMu.Unlock()
}

func (s *Server) clearOfflineTrackers(recID int64) {
	s.offlineMu.Lock()
	delete(s.offlineFailSeen, recID)
	delete(s.offlineCIDs, recID)
	delete(s.offlineStable, recID)
	s.offlineMu.Unlock()
}

// resolveOfflineTargetCID locates the target folder CID from the stored
// /Mount/... PanPath (cached per transfer record).
func (s *Server) resolveOfflineTargetCID(ctx context.Context, client *pan115.Client, rec *store.TransferRecord) (string, error) {
	s.offlineMu.Lock()
	cid := s.offlineCIDs[rec.ID]
	s.offlineMu.Unlock()
	if cid != "" {
		return cid, nil
	}
	cid, err := resolvePanPathCID(ctx, client, rec.PanPath)
	if err != nil {
		return "", err
	}
	s.offlineMu.Lock()
	s.offlineCIDs[rec.ID] = cid
	s.offlineMu.Unlock()
	return cid, nil
}

func resolvePanPathCID(ctx context.Context, client *pan115.Client, panPath string) (string, error) {
	segs := strings.Split(strings.Trim(strings.TrimSpace(panPath), "/"), "/")
	cid := "0"
	for _, seg := range segs {
		seg = strings.TrimSpace(seg)
		if seg == "" {
			continue
		}
		next, err := client.FindChildFolder(ctx, cid, seg)
		if err != nil {
			return "", err
		}
		if next == "" {
			return "", fmt.Errorf("115 目录不存在：%s", seg)
		}
		cid = next
	}
	if cid == "0" {
		return "", fmt.Errorf("目标目录路径为空")
	}
	return cid, nil
}

func videosSignature(videos []pan115.FileEntry) string {
	var b strings.Builder
	for _, v := range videos {
		b.WriteString(v.FID)
		b.WriteByte(':')
		b.WriteString(strconv.FormatInt(v.Size, 10))
		b.WriteByte(';')
	}
	return b.String()
}

// offlineImportRequest builds a request for baseURL() when imports run from
// background ticks (no browser Host header available).
func offlineImportRequest(cfg store.Config) *http.Request {
	r := &http.Request{Header: http.Header{}}
	if strings.TrimSpace(cfg.Play.PublicURL) != "" {
		return r // baseURL() uses cfg.Play.PublicURL directly
	}
	host := strings.TrimSpace(cfg.Listen)
	if host == "" {
		host = "127.0.0.1:8080"
	} else if strings.HasPrefix(host, ":") {
		host = "127.0.0.1" + host
	} else if h, p, err := net.SplitHostPort(host); err == nil && (h == "0.0.0.0" || h == "::" || h == "") {
		host = "127.0.0.1:" + p
	}
	r.Host = host
	return r
}
