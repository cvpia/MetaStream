package server

import (
	"context"
	"sort"
	"strconv"
	"strings"
	"sync"

	"meta/internal/pan115"
	"meta/internal/store"
)

// panDirTree caches 115 directory listings while resolving title folders for
// linked deletion, so a batch of episodes or versions only walks the shared
// category folders once.
type panDirTree struct {
	client *pan115.Client
	mu     sync.Mutex
	dirs   map[string][]pan115.FileEntry
}

func newPanDirTree(client *pan115.Client) *panDirTree {
	return &panDirTree{client: client, dirs: map[string][]pan115.FileEntry{}}
}

func (t *panDirTree) list(ctx context.Context, cid string) ([]pan115.FileEntry, error) {
	cid = strings.TrimSpace(cid)
	if cid == "" {
		cid = "0"
	}
	t.mu.Lock()
	if entries, ok := t.dirs[cid]; ok {
		t.mu.Unlock()
		return entries, nil
	}
	t.mu.Unlock()
	entries, err := t.client.ListDir(ctx, cid)
	if err != nil {
		return nil, err
	}
	t.mu.Lock()
	t.dirs[cid] = entries
	t.mu.Unlock()
	return entries, nil
}

func (t *panDirTree) childFolder(ctx context.Context, parentCID, name string) (string, bool, error) {
	entries, err := t.list(ctx, parentCID)
	if err != nil {
		return "", false, err
	}
	name = strings.TrimSpace(name)
	for _, e := range entries {
		if e.IsDir && strings.TrimSpace(e.Name) == name {
			return e.CID, true, nil
		}
	}
	return "", false, nil
}

// resolvePath walks a stored PanPath such as
// /MetaStream/电影/外语电影/片名 (2026) and returns the leaf folder CID and its
// parent CID. It returns ok=false when any segment is missing.
func (t *panDirTree) resolvePath(ctx context.Context, panPath string) (cid, parentCID string, ok bool, err error) {
	segs := splitPanPath(panPath)
	if len(segs) < 2 {
		return "", "", false, nil
	}
	parentCID = "0"
	cid = "0"
	for i, seg := range segs {
		next, found, e := t.childFolder(ctx, cid, seg)
		if e != nil {
			return "", "", false, e
		}
		if !found {
			return "", "", false, nil
		}
		if i == len(segs)-2 {
			parentCID = next
		}
		cid = next
	}
	return cid, parentCID, cid != "" && parentCID != "", nil
}

type panFileRef struct {
	FID       string
	ParentCID string
}

// findFiles recursively looks for wanted file names inside folderCID and
// returns their real fids + immediate parent CIDs. Depth is bounded to guard
// against unusually deep share folders.
func (t *panDirTree) findFiles(ctx context.Context, folderCID string, want map[string]bool, depth int) (map[string]panFileRef, error) {
	out := map[string]panFileRef{}
	if len(want) == 0 {
		return out, nil
	}
	entries, err := t.list(ctx, folderCID)
	if err != nil {
		return nil, err
	}
	for _, e := range entries {
		if e.IsDir {
			if depth <= 0 {
				continue
			}
			sub, subErr := t.findFiles(ctx, e.CID, want, depth-1)
			if subErr == nil {
				for k, v := range sub {
					if _, exists := out[k]; !exists {
						out[k] = v
					}
				}
			}
			continue
		}
		key := strings.ToLower(strings.TrimSpace(e.Name))
		if !want[key] {
			continue
		}
		if _, exists := out[key]; exists {
			continue
		}
		fid := strings.TrimSpace(e.FID)
		if fid == "" || fid == "0" {
			continue
		}
		out[key] = panFileRef{FID: fid, ParentCID: folderCID}
	}
	return out, nil
}

func splitPanPath(p string) []string {
	raw := strings.Split(strings.TrimSpace(p), "/")
	out := make([]string, 0, len(raw))
	for _, seg := range raw {
		if seg = strings.TrimSpace(seg); seg != "" {
			out = append(out, seg)
		}
	}
	return out
}

func titleFolderNameMatches(name, base string) bool {
	name = strings.TrimSpace(name)
	base = strings.TrimSpace(base)
	if name == "" || base == "" {
		return false
	}
	if name == base {
		return true
	}
	// "片名 (2026)" style folders when the stored year was absent.
	if strings.HasPrefix(name, base+" (") && strings.HasSuffix(name, ")") {
		mid := strings.TrimSuffix(strings.TrimPrefix(name, base+" ("), ")")
		if len(mid) == 4 {
			allDigits := true
			for _, r := range mid {
				if r < '0' || r > '9' {
					allDigits = false
					break
				}
			}
			if allDigits {
				return true
			}
		}
	}
	return false
}

type locatedTitleFolder struct {
	FolderCID string
	ParentCID string
	FileRefs  map[string]panFileRef
}

// locateTitleFolder resolves the per-title folder created by transfer for one
// library item. It trusts the stored PanDir first (fast path for new items),
// then scans the configured category tree and verifies the folder really
// contains one of the selected files (needed for older items whose cid was
// stale and for TV season subfolders).
func (s *Server) locateTitleFolder(ctx context.Context, tree *panDirTree, cfg store.Config, it store.LibItem, wantNames map[string]bool) (*locatedTitleFolder, error) {
	if pd := strings.TrimSpace(it.PanDir); pd != "" {
		cid, parent, ok, err := tree.resolvePath(ctx, pd)
		if err != nil {
			return nil, err
		}
		if ok {
			return &locatedTitleFolder{FolderCID: cid, ParentCID: parent}, nil
		}
	}
	if len(wantNames) == 0 {
		return nil, nil
	}
	if strings.TrimSpace(it.Title) == "" {
		return nil, nil
	}
	base := sanitizeName(it.Title)
	mountCID, found, err := tree.childFolder(ctx, "0", mountDirName(cfg.Mount))
	if err != nil {
		return nil, err
	}
	if !found {
		return nil, nil
	}
	type titleCandidate struct {
		cid    string
		parent string
		name   string
	}
	var candidates []titleCandidate
	searchInParent := func(parentCID string) (*locatedTitleFolder, error) {
		entries, err := tree.list(ctx, parentCID)
		if err != nil {
			return nil, err
		}
		for _, e := range entries {
			if !e.IsDir || !titleFolderNameMatches(e.Name, base) {
				continue
			}
			candidates = append(candidates, titleCandidate{cid: e.CID, parent: parentCID, name: strings.TrimSpace(e.Name)})
			refs, err := tree.findFiles(ctx, e.CID, wantNames, 3)
			if err != nil {
				return nil, err
			}
			if len(refs) > 0 {
				return &locatedTitleFolder{FolderCID: e.CID, ParentCID: parentCID, FileRefs: refs}, nil
			}
		}
		return nil, nil
	}
	tryMoviepilot := func() (*locatedTitleFolder, error) {
		topCID, found, err := tree.childFolder(ctx, mountCID, topCategoryDir(it.MediaType))
		if err != nil || !found {
			return nil, err
		}
		entries, err := tree.list(ctx, topCID)
		if err != nil {
			return nil, err
		}
		preferred := strings.TrimSpace(it.Category)
		if preferred == "" {
			preferred = itemCategory(it)
		}
		cats := make([]pan115.FileEntry, 0, len(entries))
		for _, e := range entries {
			if e.IsDir {
				cats = append(cats, e)
			}
		}
		sort.SliceStable(cats, func(i, j int) bool {
			return strings.TrimSpace(cats[i].Name) == preferred && strings.TrimSpace(cats[j].Name) != preferred
		})
		for _, catDir := range cats {
			loc, err := searchInParent(catDir.CID)
			if err != nil {
				return nil, err
			}
			if loc != nil {
				return loc, nil
			}
		}
		return nil, nil
	}
	tryFlat := func() (*locatedTitleFolder, error) {
		return searchInParent(mountCID)
	}
	if cfg.CategoryMode == "flat" {
		loc, err := tryFlat()
		if loc != nil || err != nil {
			return loc, err
		}
		if loc, err = tryMoviepilot(); loc != nil || err != nil {
			return loc, err
		}
	} else {
		loc, err := tryMoviepilot()
		if loc != nil || err != nil {
			return loc, err
		}
		if loc, err = tryFlat(); loc != nil || err != nil {
			return loc, err
		}
	}
	// Older library entries can carry stale file names/ids. If the only
	// folder with this title (or the exact "片名 (年份)" one) is unambiguous,
	// trust the directory layout instead of refusing to delete the folder.
	if len(candidates) == 1 {
		c := candidates[0]
		return &locatedTitleFolder{FolderCID: c.cid, ParentCID: c.parent}, nil
	}
	if it.Year > 0 {
		exact := base + " (" + strconv.Itoa(it.Year) + ")"
		var matched []titleCandidate
		for _, c := range candidates {
			if c.name == exact {
				matched = append(matched, c)
			}
		}
		if len(matched) == 1 {
			return &locatedTitleFolder{FolderCID: matched[0].cid, ParentCID: matched[0].parent}, nil
		}
	}
	return nil, nil
}

func deleteMetaKey(it store.LibItem) string {
	mt := strings.ToLower(strings.TrimSpace(it.MediaType))
	if mt != "tv" {
		mt = "movie"
	}
	title := strings.ToLower(strings.Join(strings.Fields(it.Title), " "))
	if title == "" {
		title = strings.ToLower(strings.TrimSpace(it.FileName))
	}
	year := it.Year
	return mt + "|" + title + "|" + strconv.Itoa(year)
}

func deletePanDirKey(it store.LibItem) string {
	d := strings.TrimSpace(it.PanDir)
	if d == "" {
		return ""
	}
	d = strings.ReplaceAll(d, "\\", "/")
	segs := splitPanPath(d)
	if len(segs) == 0 {
		return ""
	}
	return strings.ToLower(strings.Join(segs, "/"))
}

// deleteTargetsOverlap reports whether two items plausibly live in the same
// per-title 115 folder (same title/year or same recorded PanDir).
func deleteTargetsOverlap(a, b store.LibItem) bool {
	if deleteMetaKey(a) == deleteMetaKey(b) {
		return true
	}
	ka, kb := deletePanDirKey(a), deletePanDirKey(b)
	return ka != "" && ka == kb
}

// clusterDeleteTargets groups selected items that belong to the same title
// folder, so a "delete all episodes/versions" action removes the folder once.
func clusterDeleteTargets(items []store.LibItem) [][]int {
	n := len(items)
	if n == 0 {
		return nil
	}
	parent := make([]int, n)
	for i := range parent {
		parent[i] = i
	}
	var find func(int) int
	find = func(x int) int {
		for parent[x] != x {
			parent[x] = parent[parent[x]]
			x = parent[x]
		}
		return x
	}
	union := func(a, b int) {
		ra, rb := find(a), find(b)
		if ra == rb {
			return
		}
		if ra > rb {
			ra, rb = rb, ra
		}
		parent[rb] = ra
	}
	metaFirst := map[string]int{}
	dirFirst := map[string]int{}
	for i, it := range items {
		mk := deleteMetaKey(it)
		if first, ok := metaFirst[mk]; ok {
			union(first, i)
		} else {
			metaFirst[mk] = i
		}
		if dk := deletePanDirKey(it); dk != "" {
			if first, ok := dirFirst[dk]; ok {
				union(first, i)
			} else {
				dirFirst[dk] = i
			}
		}
	}
	order := []int{}
	groups := map[int][]int{}
	for i := range items {
		root := find(i)
		if _, exists := groups[root]; !exists {
			order = append(order, root)
		}
		groups[root] = append(groups[root], i)
	}
	out := make([][]int, 0, len(order))
	for _, root := range order {
		out = append(out, groups[root])
	}
	return out
}

type panDeletePlan struct {
	FoldersByParent map[string][]string
	FilesByParent   map[string][]string
	FolderIDs       []string
	FileIDs         []string
}

// planPanDeletion decides, per selected title group, whether the whole 115
// title folder can be removed (no remaining library items share it) or only
// the selected video files.
func (s *Server) planPanDeletion(ctx context.Context, cfg store.Config, all []store.LibItem, targets []store.LibItem, client *pan115.Client) *panDeletePlan {
	plan := &panDeletePlan{
		FoldersByParent: map[string][]string{},
		FilesByParent:   map[string][]string{},
	}
	selected := map[string]bool{}
	for _, it := range targets {
		selected[it.ID] = true
	}
	remainMeta := map[string]int{}
	remainDir := map[string]int{}
	for _, it := range all {
		if selected[it.ID] {
			continue
		}
		remainMeta[deleteMetaKey(it)]++
		if dk := deletePanDirKey(it); dk != "" {
			remainDir[dk]++
		}
	}
	tree := newPanDirTree(client)
	groups := clusterDeleteTargets(targets)
	for _, g := range groups {
		hasSibling := false
		wantNames := map[string]bool{}
		for _, idx := range g {
			it := targets[idx]
			if remainMeta[deleteMetaKey(it)] > 0 {
				hasSibling = true
			}
			if dk := deletePanDirKey(it); dk != "" && remainDir[dk] > 0 {
				hasSibling = true
			}
			if n := strings.ToLower(strings.TrimSpace(it.FileName)); n != "" {
				wantNames[n] = true
			}
		}
		var loc *locatedTitleFolder
		if len(wantNames) > 0 {
			if l, err := s.locateTitleFolder(ctx, tree, cfg, targets[g[0]], wantNames); err == nil {
				loc = l
			}
		}
		if loc != nil && !hasSibling {
			plan.FoldersByParent[loc.ParentCID] = append(plan.FoldersByParent[loc.ParentCID], loc.FolderCID)
			plan.FolderIDs = append(plan.FolderIDs, loc.FolderCID)
			continue
		}
		for _, idx := range g {
			it := targets[idx]
			fid := strings.TrimSpace(it.ID)
			parent := strings.TrimSpace(it.CID)
			if loc != nil && len(loc.FileRefs) > 0 {
				if ref, ok := loc.FileRefs[strings.ToLower(strings.TrimSpace(it.FileName))]; ok && ref.FID != "" {
					fid, parent = ref.FID, ref.ParentCID
				}
			}
			if fid == "" || fid == "0" {
				continue
			}
			if parent == "" {
				parent = "0"
			}
			plan.FilesByParent[parent] = append(plan.FilesByParent[parent], fid)
			plan.FileIDs = append(plan.FileIDs, fid)
		}
	}
	return plan
}
