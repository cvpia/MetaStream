package server

import (
	"context"
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"meta/internal/category"
	"meta/internal/pan115"
	"meta/internal/store"
)

func mountDirName(mount string) string {
	raw := strings.TrimSpace(mount)
	if raw == "" {
		return "MetaStream"
	}
	return sanitizeName(raw)
}

func topCategoryDir(mediaType string) string {
	if mediaType == "tv" {
		return category.TopTV
	}
	return category.TopMovie
}

func itemCategory(item store.LibItem) string {
	mt := item.MediaType
	if mt != "tv" {
		mt = "movie"
	}
	return category.Classify(category.Input{
		MediaType:        mt,
		GenreIDs:         item.GenreIDs,
		Genres:           item.Genres,
		OriginalLanguage: item.OriginalLanguage,
		CountryCodes:     item.OriginCountry,
		Countries:        item.Countries,
	})
}

// enrichTransferForCategory fills TMDB numeric genre IDs, origin country codes
// and original_language before deciding directories, so MoviePilot's rules
// match accurately even when the UI only supplied Chinese names.
func (s *Server) enrichTransferForCategory(ctx context.Context, in *transferReq) {
	if in.MediaType != "tv" {
		in.MediaType = "movie"
	}
	if in.Year == 0 && len(in.ReleaseDate) >= 4 {
		in.Year, _ = strconv.Atoi(in.ReleaseDate[:4])
	}
	needDetail := in.OriginalLanguage == "" || len(in.GenreIDs) == 0 || (in.MediaType == "tv" && len(in.OriginCountry) == 0) || in.Year == 0
	if !needDetail || in.TMDBID <= 0 {
		return
	}
	c, err := s.tmdbClient()
	if err != nil {
		return
	}
	tctx, cancel := context.WithTimeout(ctx, 8*time.Second)
	defer cancel()
	d, derr := c.Detail(tctx, in.MediaType, in.TMDBID)
	if derr != nil || d == nil {
		return
	}
	if len(in.GenreIDs) == 0 && len(d.GenreIDs) > 0 {
		in.GenreIDs = append([]int(nil), d.GenreIDs...)
	}
	if in.OriginalLanguage == "" {
		in.OriginalLanguage = d.OriginalLan
	}
	if len(in.OriginCountry) == 0 {
		codes := d.OriginCodes
		if len(codes) == 0 {
			codes = d.CountryCodes
		}
		in.OriginCountry = append([]string(nil), codes...)
	}
	if in.Year == 0 {
		if y, yerr := strconv.Atoi(d.Year); yerr == nil {
			in.Year = y
		}
	}
}

type targetFolderResult struct {
	MountCID  string
	RelDir    string // relative to mount, e.g. 电视剧/国产剧/片名 (2024)
	PanPath   string // /MetaStream/电视剧/国产剧/片名 (2024)
	TargetCID string
	Title     string
	Category  string
}

func (s *Server) mountRelDir(cfg store.Config, mt, categoryName, title string, year int) (relDir, categoryOut string) {
	relDir = sanitizeName(title)
	if cfg.CategoryMode == "flat" {
		return relDir, ""
	}
	if categoryName == "" {
		categoryName = "未分类"
	}
	return strings.Join([]string{topCategoryDir(mt), categoryName, category.TitleFolder(sanitizeName(title), year)}, "/"), categoryName
}

// prepareTargetFolder creates/reuses <Mount>/<一级分类>/<二级分类>/<片名 (年份)>
// (or just <Mount>/<片名> when categoryMode == "flat").
func (s *Server) prepareTargetFolder(ctx context.Context, client *pan115.Client, cfg store.Config, in transferReq, fallbackTitle string) (*targetFolderResult, error) {
	title := strings.TrimSpace(in.Title)
	if title == "" {
		title = strings.TrimSpace(fallbackTitle)
	}
	mt := in.MediaType
	if mt != "tv" {
		mt = "movie"
	}
	catName := ""
	if cfg.CategoryMode != "flat" {
		catName = category.Classify(category.Input{
			MediaType:        mt,
			GenreIDs:         in.GenreIDs,
			Genres:           in.Genres,
			OriginalLanguage: in.OriginalLanguage,
			CountryCodes:     in.OriginCountry,
			Countries:        in.Countries,
		})
	}
	relDir, categoryOut := s.mountRelDir(cfg, mt, catName, title, in.Year)
	mountName := mountDirName(cfg.Mount)

	rootCID, targetCID, err := s.createTargetTree(ctx, client, cfg.MountCID, mountName, relDir)
	if err != nil {
		// Cached mount CID may point to a deleted/renamed folder: retry from root once.
		rootCID, targetCID, err = s.createTargetTree(ctx, client, "", mountName, relDir)
	}
	if err != nil {
		return nil, fmt.Errorf("创建 115 分类目录失败：%w", err)
	}
	if cfg.MountCID != rootCID {
		_ = s.st.Update(func(d *store.Data) { d.Config.MountCID = rootCID })
	}
	return &targetFolderResult{
		MountCID: rootCID, RelDir: relDir, PanPath: "/" + mountName + "/" + relDir,
		TargetCID: targetCID, Title: title, Category: categoryOut,
	}, nil
}

func (s *Server) createTargetTree(ctx context.Context, client *pan115.Client, cachedRootCID, mountName, relDir string) (string, string, error) {
	rootCID := cachedRootCID
	var err error
	if rootCID == "" {
		rootCID, err = client.EnsureFolder(ctx, "0", mountName)
		if err != nil {
			return "", "", err
		}
	}
	cid := rootCID
	for _, seg := range strings.Split(relDir, "/") {
		seg = strings.TrimSpace(seg)
		if seg == "" {
			continue
		}
		cid, err = client.EnsureFolder(ctx, cid, seg)
		if err != nil {
			return "", "", err
		}
	}
	return rootCID, cid, nil
}

// writeSTRM writes a classified .strm file pointing at the 302 redirect
// endpoint and removes any previous .strm file that lived at another path.
func (s *Server) writeSTRM(r *http.Request, cfg store.Config, it *store.LibItem) string {
	dir := strings.TrimSpace(cfg.Play.STRMDir)
	if dir == "" {
		return ""
	}
	root, err := filepath.Abs(dir)
	if err != nil {
		root = dir
	}
	parts := []string{}
	if cfg.CategoryMode == "flat" {
		parts = append(parts, sanitizeName(it.Title))
	} else {
		catName := it.Category
		if catName == "" {
			catName = itemCategory(*it)
		}
		mt := it.MediaType
		if mt != "tv" {
			mt = "movie"
		}
		parts = append(parts, topCategoryDir(mt), catName, category.TitleFolder(sanitizeName(it.Title), it.Year))
		if mt == "tv" && it.Season > 0 {
			parts = append(parts, fmt.Sprintf("Season %02d", it.Season))
		}
	}
	base := sanitizeName(strings.TrimSuffix(it.FileName, filepath.Ext(it.FileName)))
	full := filepath.Join(append([]string{root}, append(parts, base+".strm")...)...)
	if err := os.MkdirAll(filepath.Dir(full), 0o755); err != nil {
		return ""
	}
	content := strings.TrimRight(strmBaseURL(r, cfg), "/") + "/api/play/" + it.ID + "/direct"
	if cfg.Auth.Secret != "" {
		content += "?key=" + cfg.Auth.Secret
	}
	content += "\n"
	if err := os.WriteFile(full, []byte(content), 0o644); err != nil {
		return ""
	}
	old := strings.TrimSpace(it.STRMPath)
	if old != "" && !strings.EqualFold(filepath.Clean(old), filepath.Clean(full)) {
		_ = os.Remove(old)
		pruneEmptySTRMDirs(root, filepath.Dir(old))
	}
	return full
}

// pruneEmptySTRMDirs removes empty directories from dir upward, never removing
// root itself or touching anything outside root.
func pruneEmptySTRMDirs(root, dir string) {
	absRoot, err1 := filepath.Abs(root)
	absDir, err2 := filepath.Abs(dir)
	if err1 != nil || err2 != nil {
		return
	}
	rel, err := filepath.Rel(absRoot, absDir)
	if err != nil || rel == "." || strings.HasPrefix(rel, "..") {
		return
	}
	for cur := absDir; cur != absRoot && strings.HasPrefix(strings.ToLower(cur), strings.ToLower(absRoot)+string(filepath.Separator)); cur = filepath.Dir(cur) {
		entries, err := os.ReadDir(cur)
		if err != nil || len(entries) > 0 {
			break
		}
		if err := os.Remove(cur); err != nil {
			break
		}
	}
}

// handleOrganizeSTRM regenerates STRM files for every library item into the
// current (MoviePilot-classified) directory layout and removes old locations.
func (s *Server) handleOrganizeSTRM(w http.ResponseWriter, r *http.Request) {
	snap := s.st.Snapshot()
	paths := map[string]string{}
	cats := map[string]string{}
	written := 0
	for _, item := range snap.Library {
		cp := item
		p := s.writeSTRM(r, snap.Config, &cp)
		if p == "" {
			continue
		}
		written++
		paths[item.ID] = p
		cats[item.ID] = itemCategory(cp)
	}
	err := s.st.Update(func(d *store.Data) {
		for i := range d.Library {
			it := &d.Library[i]
			if p, ok := paths[it.ID]; ok {
				it.STRMPath = p
			}
			it.Category = cats[it.ID]
		}
	})
	if err != nil {
		writeErr(w, 500, "更新影视库 STRM 路径失败："+err.Error())
		return
	}
	root, _ := filepath.Abs(snap.Config.Play.STRMDir)
	writeJSON(w, 200, map[string]any{"ok": true, "updated": written, "root": root, "categoryMode": snap.Config.CategoryMode})
}

func (s *Server) handleSaveLibraryConfig(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Mount        string `json:"mount"`
		CategoryMode string `json:"categoryMode"`
		STRMDir      string `json:"strmDir"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	mode := strings.TrimSpace(in.CategoryMode)
	if mode != "moviepilot" && mode != "flat" {
		writeErr(w, 400, "分类模式只能是 moviepilot 或 flat")
		return
	}
	mount := mountDirName(in.Mount)
	_ = s.st.Update(func(d *store.Data) {
		c := &d.Config
		if strings.TrimSpace(c.Mount) != mount {
			c.Mount = mount
			c.MountCID = ""
		}
		c.CategoryMode = mode
		if v := strings.TrimSpace(in.STRMDir); v != "" {
			c.Play.STRMDir = v
		}
	})
	snap := s.st.Snapshot()
	writeJSON(w, 200, map[string]any{"ok": true, "mount": snap.Config.Mount, "categoryMode": snap.Config.CategoryMode, "play": snap.Config.Play})
}
