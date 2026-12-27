package server

import (
	"net/http"
	"path/filepath"
	"runtime"
	"strconv"

	"meta/internal/category"
	"meta/internal/store"
)

func (s *Server) handleAbout(w http.ResponseWriter, r *http.Request) {
	snap := s.st.Snapshot()
	cfg := snap.Config
	root, _ := filepath.Abs(cfg.Play.STRMDir)
	transfers, _ := s.st.ListTransfers(8)
	if transfers == nil {
		transfers = []store.TransferRecord{}
	}
	writeJSON(w, 200, map[string]any{
		"version":      Version,
		"goVersion":    runtime.Version(),
		"platform":     runtime.GOOS + "/" + runtime.GOARCH,
		"repo":         "https://github.com/cvpia/MetaStream",
		"moviePilot":   "https://github.com/jxxghp/MoviePilot",
		"database":     s.st.Stats(),
		"mount":        cfg.Mount,
		"categoryMode": cfg.CategoryMode,
		"strmDir":      root,
		"libraryCount": len(snap.Library),
		"categories": map[string]any{
			"movie": map[string]any{"root": category.TopMovie, "rules": category.MovieRules},
			"tv":    map[string]any{"root": category.TopTV, "rules": category.TVRules},
		},
		"recentTransfers": transfers,
	})
}

func (s *Server) handleTransfersList(w http.ResponseWriter, r *http.Request) {
	limit, _ := strconv.Atoi(r.URL.Query().Get("limit"))
	if limit <= 0 {
		limit = 50
	}
	list, err := s.st.ListTransfers(limit)
	if err != nil {
		writeErr(w, 500, err.Error())
		return
	}
	writeJSON(w, 200, map[string]any{"items": list, "count": len(list)})
}
