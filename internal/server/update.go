package server

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"

	"meta/internal/store"
)

// GitHub release update check: the server polls the public releases endpoint
// (falling back to the no-quota releases/latest redirect when the API is rate
// limited), caches the result in memory, and exposes it to the Web UI and the
// native Android / TV / iOS clients. A newly discovered release is also pushed
// once through the configured notification channels (event update.available).
const (
	updateRepo         = "cvpia/MetaStream"
	updateCheckEvery   = 6 * time.Hour
	updateFreshFor     = 10 * time.Minute
	updateRequestLimit = 12 * time.Second
)

var (
	// Overridden in tests.
	updateAPIURL       = "https://api.github.com/repos/" + updateRepo + "/releases/latest"
	updateWebLatestURL = "https://github.com/" + updateRepo + "/releases/latest"
	updateHTTPClient   = &http.Client{Timeout: 10 * time.Second}
	updateRepoURL      = "https://github.com/" + updateRepo
)

// UpdateInfo is the response of GET /api/update.
type UpdateInfo struct {
	Current       string `json:"current"`
	Latest        string `json:"latest,omitempty"`
	HasUpdate     bool   `json:"hasUpdate"`
	PublishedAt   string `json:"publishedAt,omitempty"`
	ReleaseName   string `json:"releaseName,omitempty"`
	Notes         string `json:"notes,omitempty"`
	HTMLURL       string `json:"htmlUrl,omitempty"`
	CheckedAt     string `json:"checkedAt,omitempty"`
	Error         string `json:"error,omitempty"`
	CheckEnabled  bool   `json:"checkEnabled"`
	Repo          string `json:"repo"`
}

type updateRelease struct {
	Tag         string
	Name        string
	Notes       string
	HTMLURL     string
	PublishedAt string
}

// compareSemver compares two version strings like "v0.9.0" / "0.10.1".
// Returns >0 when a is newer than b, <0 when older, 0 when equal/unparsable.
func compareSemver(a, b string) int {
	pa, oka := parseSemver(a)
	pb, okb := parseSemver(b)
	if !oka || !okb {
		return 0
	}
	for i := 0; i < 3; i++ {
		if pa[i] != pb[i] {
			if pa[i] > pb[i] {
				return 1
			}
			return -1
		}
	}
	return 0
}

func parseSemver(v string) ([3]int, bool) {
	var out [3]int
	s := strings.TrimSpace(v)
	s = strings.TrimPrefix(strings.TrimPrefix(s, "v"), "V")
	if i := strings.IndexAny(s, "-+ "); i >= 0 {
		s = s[:i]
	}
	if s == "" {
		return out, false
	}
	parts := strings.Split(s, ".")
	if len(parts) > 3 {
		parts = parts[:3]
	}
	for i, p := range parts {
		if p == "" {
			return out, false
		}
		n := 0
		for _, c := range p {
			if c < '0' || c > '9' {
				return out, false
			}
			n = n*10 + int(c-'0')
			if n > 1000000 {
				return out, false
			}
		}
		out[i] = n
	}
	return out, true
}

// fetchLatestRelease queries the GitHub API first and falls back to the
// releases/latest redirect (which is not subject to the anonymous API quota).
func fetchLatestRelease(ctx context.Context) (updateRelease, error) {
	var apiErr error
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, updateAPIURL, nil)
	if err == nil {
		req.Header.Set("Accept", "application/vnd.github+json")
		req.Header.Set("User-Agent", "MetaStream-Updater/"+Version)
		resp, e := updateHTTPClient.Do(req)
		if e != nil {
			apiErr = e
		} else {
			body, _ := io.ReadAll(io.LimitReader(resp.Body, 512*1024))
			resp.Body.Close()
			if resp.StatusCode == 200 {
				var out struct {
					TagName     string `json:"tag_name"`
					Name        string `json:"name"`
					Body        string `json:"body"`
					HTMLURL     string `json:"html_url"`
					PublishedAt string `json:"published_at"`
				}
				if e := json.Unmarshal(body, &out); e != nil {
					return updateRelease{}, fmt.Errorf("解析 GitHub 版本信息失败：%v", e)
				}
				if strings.TrimSpace(out.TagName) == "" {
					return updateRelease{}, errors.New("GitHub 未返回版本号")
				}
				return updateRelease{
					Tag: strings.TrimSpace(out.TagName), Name: out.Name, Notes: out.Body,
					HTMLURL: out.HTMLURL, PublishedAt: out.PublishedAt,
				}, nil
			}
			apiErr = fmt.Errorf("GitHub API 返回 HTTP %d", resp.StatusCode)
		}
	}
	// Fallback: follow the release page redirect manually to read the tag.
	req, err = http.NewRequestWithContext(ctx, http.MethodGet, updateWebLatestURL, nil)
	if err != nil {
		return updateRelease{}, apiErr
	}
	req.Header.Set("User-Agent", "MetaStream-Updater/"+Version)
	client := &http.Client{
		Timeout: 10 * time.Second,
		CheckRedirect: func(*http.Request, []*http.Request) error {
			return http.ErrUseLastResponse
		},
	}
	resp, err := client.Do(req)
	if err != nil {
		if apiErr != nil {
			return updateRelease{}, apiErr
		}
		return updateRelease{}, err
	}
	resp.Body.Close()
	loc := resp.Header.Get("Location")
	if resp.StatusCode < 300 || resp.StatusCode >= 400 || loc == "" {
		if apiErr != nil {
			return updateRelease{}, apiErr
		}
		return updateRelease{}, fmt.Errorf("获取 GitHub 最新版本失败（HTTP %d）", resp.StatusCode)
	}
	idx := strings.LastIndex(loc, "/tag/")
	if idx < 0 {
		if apiErr != nil {
			return updateRelease{}, apiErr
		}
		return updateRelease{}, errors.New("无法从 GitHub 重定向地址解析版本号")
	}
	tag := strings.Trim(loc[idx+len("/tag/"):], "/")
	if tag == "" {
		return updateRelease{}, errors.New("GitHub 未返回版本号")
	}
	return updateRelease{Tag: tag, HTMLURL: updateRepoURL + "/releases/tag/" + tag}, nil
}

// updateLoop checks for a new release shortly after startup and every 6 hours.
func (s *Server) updateLoop() {
	timer := time.NewTimer(20 * time.Second)
	select {
	case <-timer.C:
	}
	for {
		if !s.cfg().Update.Disabled {
			ctx, cancel := context.WithTimeout(context.Background(), updateRequestLimit)
			s.refreshUpdate(ctx)
			cancel()
		}
		time.Sleep(updateCheckEvery)
	}
}

// refreshUpdate runs one GitHub check (deduplicated) and updates the cache.
func (s *Server) refreshUpdate(ctx context.Context) UpdateInfo {
	s.updMu.Lock()
	if s.updRunning {
		info := s.updInfo
		s.updMu.Unlock()
		return info
	}
	s.updRunning = true
	prev := s.updInfo
	s.updMu.Unlock()

	rel, err := fetchLatestRelease(ctx)
	now := time.Now()
	cfg := s.cfg()
	info := UpdateInfo{
		Current:      Version,
		CheckEnabled: !cfg.Update.Disabled,
		Repo:         updateRepoURL,
		CheckedAt:    now.UTC().Format(time.RFC3339),
	}
	if err != nil {
		// Keep the last good result but report the failure.
		info.Latest = prev.Latest
		info.ReleaseName = prev.ReleaseName
		info.Notes = prev.Notes
		info.HTMLURL = prev.HTMLURL
		info.PublishedAt = prev.PublishedAt
		info.HasUpdate = compareSemver(prev.Latest, Version) > 0
		info.Error = err.Error()
	} else {
		info.Latest = rel.Tag
		info.ReleaseName = rel.Name
		info.Notes = truncateRunes(strings.TrimSpace(rel.Notes), 4000)
		info.HTMLURL = rel.HTMLURL
		info.PublishedAt = rel.PublishedAt
		info.HasUpdate = compareSemver(rel.Tag, Version) > 0
	}

	s.updMu.Lock()
	s.updInfo = info
	s.updRunning = false
	s.updChecked = now
	s.updMu.Unlock()

	if info.HasUpdate && info.Error == "" && cfg.Update.LastNotified != info.Latest {
		_ = s.st.Update(func(d *store.Data) { d.Config.Update.LastNotified = info.Latest })
		s.notifyEvent("update.available", map[string]string{
			"current": info.Current,
			"latest":  info.Latest,
			"url":     info.HTMLURL,
			"name":    info.ReleaseName,
			"notes":   truncateRunes(strings.ReplaceAll(info.Notes, "\n", " "), 300),
		})
	}
	return info
}

func (s *Server) cachedUpdate(staleAfter time.Duration) (UpdateInfo, bool) {
	s.updMu.Lock()
	defer s.updMu.Unlock()
	info := s.updInfo
	info.Current = Version
	info.Repo = updateRepoURL
	info.CheckEnabled = !s.cfg().Update.Disabled
	fresh := !s.updChecked.IsZero() && time.Since(s.updChecked) < staleAfter
	return info, fresh
}

// GET /api/update — cached status; performs one synchronous check when the
// cache is cold so the first UI load already has a result.
func (s *Server) handleUpdateInfo(w http.ResponseWriter, r *http.Request) {
	info, fresh := s.cachedUpdate(updateFreshFor)
	if !fresh {
		ctx, cancel := context.WithTimeout(r.Context(), updateRequestLimit)
		info = s.refreshUpdate(ctx)
		cancel()
	}
	writeJSON(w, 200, info)
}

// POST /api/update/check — force a fresh GitHub check.
func (s *Server) handleUpdateCheck(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), updateRequestLimit)
	info := s.refreshUpdate(ctx)
	cancel()
	writeJSON(w, 200, info)
}

// POST /api/settings/update — enable / disable the background check.
func (s *Server) handleSaveUpdateSettings(w http.ResponseWriter, r *http.Request) {
	if s.requireAdmin(w, r) == nil {
		return
	}
	var in struct {
		Enabled bool `json:"enabled"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	_ = s.st.Update(func(d *store.Data) { d.Config.Update.Disabled = !in.Enabled })
	s.log().Info("update", "更新检查设置已保存", map[string]any{"enabled": in.Enabled})
	info, _ := s.cachedUpdate(0)
	if in.Enabled {
		go func() {
			ctx, cancel := context.WithTimeout(context.Background(), updateRequestLimit)
			s.refreshUpdate(ctx)
			cancel()
		}()
	}
	writeJSON(w, 200, map[string]any{"ok": true, "enabled": in.Enabled, "info": info})
}

func truncateRunes(s string, max int) string {
	if max <= 0 {
		return ""
	}
	r := []rune(s)
	if len(r) <= max {
		return s
	}
	return string(r[:max]) + "…"
}
