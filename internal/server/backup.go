package server

import (
	"encoding/json"
	"net/http"
	"strings"
	"time"

	"meta/internal/store"
)

// backupFile is the portable snapshot written by 备份导出 and accepted by
// 备份恢复: configuration, media library and watch subscriptions. Accounts
// and per-user playback history are deliberately left out.
type backupFile struct {
	App           string               `json:"app"`
	Version       string               `json:"version"`
	ExportedAt    time.Time            `json:"exportedAt"`
	Config        *store.Config        `json:"config,omitempty"`
	Library       []store.LibItem      `json:"library,omitempty"`
	Subscriptions []store.Subscription `json:"subscriptions,omitempty"`
}

// handleBackupExport streams the whole configuration + library + subscriptions
// as a downloadable JSON file (admin only).
func (s *Server) handleBackupExport(w http.ResponseWriter, r *http.Request) {
	if s.requireAdmin(w, r) == nil {
		return
	}
	snap := s.st.Snapshot()
	subs, _ := s.st.ListSubscriptions()
	out := backupFile{
		App: "MetaStream", Version: Version, ExportedAt: time.Now(),
		Config: &snap.Config, Library: snap.Library, Subscriptions: subs,
	}
	if out.Library == nil {
		out.Library = []store.LibItem{}
	}
	if out.Subscriptions == nil {
		out.Subscriptions = []store.Subscription{}
	}
	b, err := json.MarshalIndent(out, "", "  ")
	if err != nil {
		writeErr(w, 500, "生成备份失败："+err.Error())
		return
	}
	name := "metastream-backup-" + time.Now().Format("20060102-150405") + ".json"
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Content-Disposition", `attachment; filename="`+name+`"`)
	w.WriteHeader(200)
	_, _ = w.Write(b)
	s.log().Info("backup", "已导出备份", map[string]any{"library": len(out.Library), "subscriptions": len(out.Subscriptions)})
}

// handleBackupImport restores a backup produced by handleBackupExport. Config
// and library are replaced wholesale when present; subscriptions too. The
// request body may be large (a big library), so it is decoded with its own
// 64 MB cap instead of decodeBody's 1 MB default.
func (s *Server) handleBackupImport(w http.ResponseWriter, r *http.Request) {
	if s.requireAdmin(w, r) == nil {
		return
	}
	defer r.Body.Close()
	var in backupFile
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, 64<<20))
	if err := dec.Decode(&in); err != nil {
		writeErr(w, 400, "备份文件格式错误："+err.Error())
		return
	}
	if in.App != "" && !strings.EqualFold(in.App, "MetaStream") {
		writeErr(w, 400, "不是 MetaStream 的备份文件")
		return
	}
	if in.Config == nil && in.Library == nil && in.Subscriptions == nil {
		writeErr(w, 400, "备份文件为空，没有可恢复的内容")
		return
	}
	err := s.st.Update(func(d *store.Data) {
		if in.Config != nil {
			d.Config = *in.Config
		}
		if in.Library != nil {
			d.Library = in.Library
		}
	})
	if err != nil {
		writeErr(w, 500, "恢复失败："+err.Error())
		return
	}
	restoredSubs := 0
	if in.Subscriptions != nil {
		if serr := s.st.ReplaceSubscriptions(in.Subscriptions); serr != nil {
			writeErr(w, 500, "订阅恢复失败："+serr.Error())
			return
		}
		restoredSubs = len(in.Subscriptions)
	}
	s.log().Info("backup", "已恢复备份", map[string]any{"library": len(in.Library), "subscriptions": restoredSubs})
	writeJSON(w, 200, map[string]any{
		"ok": true, "library": len(in.Library), "subscriptions": restoredSubs,
		"message": "备份已恢复，配置与影视库已更新",
	})
}
