package server

import (
	"context"
	"log"
	"net/http"
	"regexp"
	"strings"
	"time"

	"meta/internal/pan115"
	"meta/internal/store"
)

var reMagnetHash = regexp.MustCompile(`(?i)btih:([a-z0-9]{32,40})`)

func magnetInfoHash(link string) string {
	m := reMagnetHash.FindStringSubmatch(link)
	if len(m) == 2 {
		return strings.ToLower(m[1])
	}
	return ""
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
	return nil
}

// handleOfflinePush pushes a magnet (from resourceId via lazy Access, or an
// explicit magnet string) into 115 cloud download (115云下载). Instant-cache
// magnets complete within seconds and are imported into the library right
// away; still-downloading tasks are watched in the background and imported
// automatically once 115 finishes.
func (s *Server) handleOfflinePush(w http.ResponseWriter, r *http.Request) {
	var in struct {
		transferReq
		Magnet string `json:"magnet"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	cfg := s.cfg()
	if strings.TrimSpace(cfg.Pan115.Cookie) == "" {
		writeErr(w, 400, "请先在「系统设置 → 115 网盘」登录账号")
		return
	}
	magnet := strings.TrimSpace(in.Magnet)
	if magnet == "" && in.ResourceID != 0 {
		ctx0, cancel0 := context.WithTimeout(r.Context(), 30*time.Second)
		link, _, _, err := s.resolveResourceLink(ctx0, in.ResourceID)
		cancel0()
		if err != nil {
			writeErr(w, 502, "获取磁力链接失败："+err.Error())
			return
		}
		magnet = strings.TrimSpace(link)
	}
	if !strings.HasPrefix(strings.ToLower(magnet), "magnet:") {
		writeErr(w, 400, "不是有效的磁力链接（magnet:?xt=…）")
		return
	}
	infoHash := magnetInfoHash(magnet)
	if in.Poster == "" || in.Backdrop == "" {
		pctx, pcancel := context.WithTimeout(r.Context(), 15*time.Second)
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
	ctx, cancel := context.WithTimeout(r.Context(), 45*time.Second)
	defer cancel()

	s.enrichTransferForCategory(ctx, &in.transferReq)
	tf, err := s.prepareTargetFolder(ctx, client, cfg, in.transferReq, "")
	if err != nil {
		writeErr(w, 502, err.Error())
		return
	}
	targetCID, title := tf.TargetCID, tf.Title
	retHash, err := client.AddOfflineURL(ctx, magnet, targetCID)
	if err != nil {
		writeErr(w, 502, err.Error())
		return
	}
	if infoHash == "" {
		infoHash = strings.ToLower(retHash)
	}

	rec := &store.TransferRecord{
		Kind: "offline", Title: title, MediaType: in.MediaType, TMDBID: in.TMDBID,
		Category: tf.Category, PanPath: tf.PanPath, StrmDir: cfg.Play.STRMDir,
		Source: infoHash, ResourceID: in.ResourceID, Status: "downloading",
	}
	_ = s.st.RecordTransfer(rec)

	// Poll briefly for popular magnets that 115 caches instantly ("秒下").
	// Never import while the cloud-download task is still transferring.
	deadline := time.Now().Add(16 * time.Second)
	taskDone := false
	for {
		if tasks, terr := client.ListOfflineTasks(ctx); terr == nil {
			if t := findOfflineTask(tasks, infoHash); t != nil {
				if t.Failed() {
					writeErr(w, 502, "115 云下载任务失败：该磁力可能被屏蔽或无效")
					return
				}
				if t.Done() {
					taskDone = true
				}
			}
		}
		videos, verr := s.recursiveVideos(ctx, client, targetCID, 4)
		if taskDone && verr == nil && len(videos) > 0 {
			items, ierr := s.importTargetFolder(ctx, client, r, tf, in.transferReq)
			if ierr == nil {
				rec.Status, rec.ItemCount = "completed", len(items)
				_ = s.st.RecordTransfer(rec)
				writeJSON(w, 200, map[string]any{
					"ok": true, "completed": true, "folder": tf.RelDir, "panPath": tf.PanPath, "category": tf.Category,
					"mount": mountDirName(cfg.Mount), "targetCid": targetCID, "items": items, "count": len(items),
				})
				return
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

	// Still downloading on 115: watch in the background (deduplicated per
	// target folder) and import automatically when it finishes.
	r2 := r.Clone(context.Background())
	s.offlineMu.Lock()
	startedAt, running := s.offlineJobs[targetCID]
	if !running {
		s.offlineJobs[targetCID] = time.Now()
	}
	s.offlineMu.Unlock()
	if !running {
		go s.watchOfflineDownload(tf, title, infoHash, in.transferReq, r2, rec)
	}

	writeJSON(w, 200, map[string]any{
		"ok": true, "completed": false, "folder": tf.RelDir, "panPath": tf.PanPath, "category": tf.Category,
		"mount": mountDirName(cfg.Mount), "targetCid": targetCID,
		"infoHash": infoHash, "watching": true,
		"message": "已推送到 115 云下载，正在离线下载；下载完成后会自动同步到影视库（可在 115 云下载查看进度）",
		"startedAt": func() time.Time {
			if running {
				return startedAt
			}
			return time.Now()
		}(),
	})
}

func (s *Server) watchOfflineDownload(tf *targetFolderResult, title, infoHash string, in transferReq, r *http.Request, rec *store.TransferRecord) {
	targetCID := tf.TargetCID
	defer func() {
		s.offlineMu.Lock()
		delete(s.offlineJobs, targetCID)
		s.offlineMu.Unlock()
	}()
	deadline := time.Now().Add(20 * time.Minute)
	for time.Now().Before(deadline) {
		time.Sleep(15 * time.Second)
		ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
		cfg := s.cfg()
		if strings.TrimSpace(cfg.Pan115.Cookie) == "" {
			cancel()
			return
		}
		client := pan115.New(cfg.Pan115.Cookie)
		taskDone := false
		if infoHash != "" {
			if tasks, err := client.ListOfflineTasks(ctx); err == nil {
				if t := findOfflineTask(tasks, infoHash); t != nil {
					if t.Failed() {
						cancel()
						rec.Status, rec.Message = "failed", "115 云下载任务失败（可能被屏蔽或无效）"
						_ = s.st.RecordTransfer(rec)
						log.Printf("[offline] task failed for %s (hash %s)", title, infoHash)
						return
					}
					taskDone = t.Done()
				}
			}
		}
		videos, err := s.recursiveVideos(ctx, client, targetCID, 4)
		cancel()
		if taskDone && err == nil && len(videos) > 0 {
			ictx, icancel := context.WithTimeout(context.Background(), 120*time.Second)
			items, ierr := s.importTargetFolder(ictx, client, r, tf, in)
			icancel()
			if ierr == nil {
				rec.Status, rec.ItemCount = "completed", len(items)
				rec.Message = ""
				_ = s.st.RecordTransfer(rec)
				log.Printf("[offline] imported %d videos from cloud download into library: %s", len(items), title)
				return
			}
		}
	}
	rec.Message = "已超过 20 分钟后台监听窗口，任务仍在下载；完成后可在影视库「补生成 STRM」"
	_ = s.st.RecordTransfer(rec)
}
