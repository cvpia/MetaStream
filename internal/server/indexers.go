package server

import (
	"context"
	"fmt"
	"net/http"
	"sort"
	"strings"
	"sync"
	"time"

	"meta/internal/cuegateway"
	"meta/internal/store"
	"meta/internal/torznab"
)

func indexerViewOf(ix store.Indexer) indexerView {
	return indexerView{ID: ix.ID, Name: ix.Name, BaseURL: ix.BaseURL, HasKey: strings.TrimSpace(ix.APIKey) != "", Enabled: ix.Enabled}
}

type indexerView struct {
	ID      string `json:"id"`
	Name    string `json:"name"`
	BaseURL string `json:"baseUrl"`
	HasKey  bool   `json:"hasKey"`
	Enabled bool   `json:"enabled"`
}

func humanBytes(n int64) string {
	if n <= 0 {
		return ""
	}
	const k = 1024.0
	switch {
	case n >= 1<<30:
		return fmt.Sprintf("%.2f GB", float64(n)/(k*k*k))
	case n >= 1<<20:
		return fmt.Sprintf("%.1f MB", float64(n)/(k*k))
	default:
		return fmt.Sprintf("%.0f KB", float64(n)/k)
	}
}

// searchIndexers queries every enabled Torznab indexer (Prowlarr / Jackett /
// standalone) concurrently and converts the hits into BT resource candidates.
func (s *Server) searchIndexers(ctx context.Context, title, altTitle, mediaType string) []cuegateway.Resource {
	cfg := s.cfg()
	var enabled []store.Indexer
	for _, ix := range cfg.Indexers {
		if ix.Enabled && strings.TrimSpace(ix.BaseURL) != "" {
			enabled = append(enabled, ix)
		}
	}
	if len(enabled) == 0 {
		return nil
	}
	type outcome struct {
		ix    store.Indexer
		items []torznab.Item
	}
	ch := make(chan outcome, len(enabled))
	var wg sync.WaitGroup
	for _, ix := range enabled {
		wg.Add(1)
		go func(ix store.Indexer) {
			defer wg.Done()
			c := torznab.New(ix.BaseURL, ix.APIKey)
			qctx, cancel := context.WithTimeout(ctx, 12*time.Second)
			defer cancel()
			items, err := c.Search(qctx, title, 60)
			if err == nil && len(items) == 0 && strings.TrimSpace(altTitle) != "" && !strings.EqualFold(strings.TrimSpace(altTitle), strings.TrimSpace(title)) {
				items, err = c.Search(qctx, altTitle, 60)
			}
			if err != nil {
				s.log().Warn("torznab", "BT 索引器检索失败", map[string]any{"indexer": ix.Name, "error": err.Error()})
				items = nil
			}
			ch <- outcome{ix: ix, items: items}
		}(ix)
	}
	wg.Wait()
	close(ch)

	seen := map[string]bool{}
	type ranked struct {
		res     cuegateway.Resource
		seeders int
	}
	all := make([]ranked, 0, 32)
	for o := range ch {
		for _, it := range o.items {
			key := it.Hash()
			if key == "" {
				key = strings.ToLower(it.Magnet)
			}
			if seen[key] {
				continue
			}
			seen[key] = true
			all = append(all, ranked{
				res: cuegateway.Resource{
					ResourceType: "bt", ResourceTypeDisp: "BT 种子",
					ShareLink:   it.Magnet,
					Description: it.Title, ResourceDesc: "BT · " + o.ix.Name,
					FileSize:  humanBytes(it.Size),
					LinkExposed: true, AccessMode: "torznab",
					AddedBy:  "BT·" + o.ix.Name,
					Source:   "bt",
					Priority: cuegateway.DetectPriority(it.Title),
				},
				seeders: it.Seeders,
			})
		}
	}
	// More seeders first: they turn into 115 cache hits ("秒下") far more often.
	sort.SliceStable(all, func(i, j int) bool { return all[i].seeders > all[j].seeders })
	out := make([]cuegateway.Resource, 0, len(all))
	for _, a := range all {
		out = append(out, a.res)
	}
	return out
}

// mergeTorznabResources appends BT candidates to the first candidate group.
func mergeTorznabResources(res *cuegateway.FindResult, items []cuegateway.Resource, title, altTitle string, year, tmdbID int, mediaType string) {
	if res == nil || len(items) == 0 {
		return
	}
	if len(res.Candidates) == 0 {
		res.Candidates = []cuegateway.Candidate{{
			Movie: cuegateway.Movie{
				Title: title, TMDBID: fmt.Sprint(tmdbID), TMDBMediaType: mediaType,
				ReleaseYear: year, Year: year, MovieType: mediaType,
			},
			Score: 1, Checked: true,
		}}
	}
	c := &res.Candidates[0]
	seen := map[string]bool{}
	for _, r := range c.Resources {
		if u := strings.ToLower(strings.TrimSpace(r.ShareLink)); u != "" {
			seen[u] = true
		}
	}
	for _, r := range items {
		u := strings.ToLower(strings.TrimSpace(r.ShareLink))
		if u == "" || seen[u] {
			continue
		}
		seen[u] = true
		c.Resources = append(c.Resources, r)
	}
}

func (s *Server) handleIndexersList(w http.ResponseWriter, r *http.Request) {
	if s.requireAdmin(w, r) == nil {
		return
	}
	cfg := s.cfg()
	list := make([]indexerView, 0, len(cfg.Indexers))
	for _, ix := range cfg.Indexers {
		list = append(list, indexerViewOf(ix))
	}
	writeJSON(w, 200, map[string]any{"indexers": list})
}

func (s *Server) handleIndexerSave(w http.ResponseWriter, r *http.Request) {
	if s.requireAdmin(w, r) == nil {
		return
	}
	var in struct {
		ID      string `json:"id"`
		Name    string `json:"name"`
		BaseURL string `json:"baseUrl"`
		APIKey  string `json:"apiKey"`
		Enabled *bool  `json:"enabled"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	base := strings.TrimSpace(in.BaseURL)
	if !strings.HasPrefix(strings.ToLower(base), "http://") && !strings.HasPrefix(strings.ToLower(base), "https://") {
		writeErr(w, 400, "索引器地址需以 http:// 或 https:// 开头（Torznab 的完整 API 地址）")
		return
	}
	name := strings.TrimSpace(in.Name)
	if name == "" {
		name = "BT 索引器"
	}
	enabled := true
	if in.Enabled != nil {
		enabled = *in.Enabled
	}
	var saved store.Indexer
	_ = s.st.Update(func(d *store.Data) {
		idx := -1
		for i := range d.Config.Indexers {
			if in.ID != "" && d.Config.Indexers[i].ID == in.ID {
				idx = i
				break
			}
		}
		if idx >= 0 {
			cur := d.Config.Indexers[idx]
			cur.Name, cur.BaseURL, cur.Enabled = name, base, enabled
			if key := strings.TrimSpace(in.APIKey); key != "" {
				cur.APIKey = key
			}
			d.Config.Indexers[idx] = cur
			saved = cur
			return
		}
		ix := store.Indexer{ID: store.RandomHex(6), Name: name, BaseURL: base, APIKey: strings.TrimSpace(in.APIKey), Enabled: enabled}
		d.Config.Indexers = append(d.Config.Indexers, ix)
		saved = ix
	})
	s.log().Info("torznab", "BT 索引器已保存", map[string]any{"name": saved.Name, "baseUrl": saved.BaseURL, "enabled": saved.Enabled})
	writeJSON(w, 200, map[string]any{"ok": true, "indexer": indexerViewOf(saved)})
}

func (s *Server) handleIndexerDelete(w http.ResponseWriter, r *http.Request) {
	if s.requireAdmin(w, r) == nil {
		return
	}
	id := r.PathValue("id")
	_ = s.st.Update(func(d *store.Data) {
		out := d.Config.Indexers[:0]
		for _, ix := range d.Config.Indexers {
			if ix.ID != id {
				out = append(out, ix)
			}
		}
		d.Config.Indexers = out
	})
	writeJSON(w, 200, map[string]any{"ok": true})
}

func (s *Server) handleIndexerTest(w http.ResponseWriter, r *http.Request) {
	if s.requireAdmin(w, r) == nil {
		return
	}
	var in struct {
		ID      string `json:"id"`
		Name    string `json:"name"`
		BaseURL string `json:"baseUrl"`
		APIKey  string `json:"apiKey"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	base, key := strings.TrimSpace(in.BaseURL), strings.TrimSpace(in.APIKey)
	// Testing a saved indexer with an empty key field keeps the stored key.
	if in.ID != "" && key == "" {
		for _, ix := range s.cfg().Indexers {
			if ix.ID == in.ID {
				base, key = ix.BaseURL, ix.APIKey
			}
		}
	}
	if base == "" {
		writeErr(w, 400, "缺少索引器地址")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	items, err := torznab.New(base, key).Search(ctx, "1080p", 5)
	if err != nil {
		writeJSON(w, 200, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	writeJSON(w, 200, map[string]any{"ok": true, "count": len(items), "message": fmt.Sprintf("连接成功，测试查询返回 %d 条结果", len(items))})
}
