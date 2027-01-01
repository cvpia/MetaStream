package server

import (
	"fmt"
	"net/http"
	"sort"
	"strconv"
	"time"
)

// watchHistItem is one row of the "观看历史" list: the latest session of a
// title merged with the total time the user spent on it.
type watchHistItem struct {
	LibID     string    `json:"libId"`
	Title     string    `json:"title"`
	MediaType string    `json:"mediaType"`
	Poster    string    `json:"poster"`
	Seconds   float64   `json:"seconds"`
	Position  float64   `json:"position"`
	Duration  float64   `json:"duration"`
	At        time.Time `json:"at"`
	Plays     int       `json:"plays"`
}

// recordWatch accumulates actually-watched seconds into the user's watch
// history whenever playback progress advances. Seeks and restarts are ignored
// so the statistics reflect time really spent watching.
func (s *Server) recordWatch(userID, libID string, pos, prev, dur float64) {
	if userID == "" || userID == systemUserKey {
		return
	}
	delta := pos - prev
	if delta < 2 || delta > 900 {
		return
	}
	item, ok := s.st.GetLibItem(libID)
	if !ok {
		return
	}
	title := item.Title
	if title == "" {
		title = item.FileName
	}
	if item.MediaType == "tv" && item.Season > 0 && item.Episode > 0 {
		title = fmt.Sprintf("%s S%02dE%02d", title, item.Season, item.Episode)
	}
	_ = s.st.RecordWatchSession(userID, libID, title, item.MediaType, item.Poster, delta, pos, dur)
}

// handleWatchHistory returns the current user's watch history, newest first,
// with sessions of the same title merged into one entry.
func (s *Server) handleWatchHistory(w http.ResponseWriter, r *http.Request) {
	userID := s.userKey(r)
	rows, err := s.st.ListWatchHistoryAll(userID)
	if err != nil {
		writeErr(w, 500, "读取观看历史失败："+err.Error())
		return
	}
	idx := map[string]int{}
	out := make([]watchHistItem, 0, len(rows))
	for _, e := range rows {
		if i, ok := idx[e.LibID]; ok {
			out[i].Seconds += e.Seconds
			out[i].Plays++
			continue
		}
		idx[e.LibID] = len(out)
		out = append(out, watchHistItem{
			LibID: e.LibID, Title: e.Title, MediaType: e.MediaType, Poster: e.Poster,
			Seconds: e.Seconds, Position: e.Position, Duration: e.Duration, At: e.At, Plays: 1,
		})
	}
	q := r.URL.Query()
	limit, _ := strconv.Atoi(q.Get("limit"))
	if limit <= 0 || limit > 200 {
		limit = 40
	}
	offset, _ := strconv.Atoi(q.Get("offset"))
	if offset < 0 {
		offset = 0
	}
	total := len(out)
	if offset >= total {
		out = []watchHistItem{}
	} else {
		end := offset + limit
		if end > total {
			end = total
		}
		out = out[offset:end]
	}
	writeJSON(w, 200, map[string]any{"items": out, "total": total})
}

// handleWatchDelete drops one title from the user's watch history.
func (s *Server) handleWatchDelete(w http.ResponseWriter, r *http.Request) {
	userID := s.userKey(r)
	if userID == systemUserKey {
		writeErr(w, 400, "当前会话不支持观看历史")
		return
	}
	id := r.PathValue("id")
	if id == "" {
		writeErr(w, 400, "缺少条目 id")
		return
	}
	if err := s.st.DeleteWatchByLib(userID, id); err != nil {
		writeErr(w, 500, "删除失败："+err.Error())
		return
	}
	writeJSON(w, 200, map[string]any{"ok": true})
}

// handleWatchClear clears the current user's whole watch history.
func (s *Server) handleWatchClear(w http.ResponseWriter, r *http.Request) {
	userID := s.userKey(r)
	if userID == systemUserKey {
		writeErr(w, 400, "当前会话不支持观看历史")
		return
	}
	if err := s.st.ClearWatchHistory(userID); err != nil {
		writeErr(w, 500, "清空失败："+err.Error())
		return
	}
	writeJSON(w, 200, map[string]any{"ok": true})
}

type watchDayStat struct {
	Day     string  `json:"day"`
	Seconds float64 `json:"seconds"`
}

type watchTopItem struct {
	LibID     string  `json:"libId"`
	Title     string  `json:"title"`
	MediaType string  `json:"mediaType"`
	Poster    string  `json:"poster"`
	Seconds   float64 `json:"seconds"`
	Plays     int     `json:"plays"`
}

// handleWatchStats aggregates the current user's watch history into totals,
// a 30-day activity series and the most-watched titles.
func (s *Server) handleWatchStats(w http.ResponseWriter, r *http.Request) {
	userID := s.userKey(r)
	rows, err := s.st.ListWatchHistoryAll(userID)
	if err != nil {
		writeErr(w, 500, "统计失败："+err.Error())
		return
	}
	now := time.Now()
	dayMap := map[string]float64{}
	byItem := map[string]*watchTopItem{}
	total := 0.0
	for _, e := range rows {
		total += e.Seconds
		dayMap[e.At.In(time.Local).Format("2006-01-02")] += e.Seconds
		t := byItem[e.LibID]
		if t == nil {
			t = &watchTopItem{LibID: e.LibID, Title: e.Title, MediaType: e.MediaType, Poster: e.Poster}
			byItem[e.LibID] = t
		}
		if e.Title != "" {
			t.Title = e.Title
		}
		if e.Poster != "" {
			t.Poster = e.Poster
		}
		t.Seconds += e.Seconds
		t.Plays++
	}
	days := make([]watchDayStat, 0, 30)
	for i := 29; i >= 0; i-- {
		d := now.AddDate(0, 0, -i).Format("2006-01-02")
		days = append(days, watchDayStat{Day: d, Seconds: dayMap[d]})
	}
	top := make([]watchTopItem, 0, len(byItem))
	movieCount, tvCount := 0, 0
	for _, t := range byItem {
		top = append(top, *t)
		if t.MediaType == "tv" {
			tvCount++
		} else {
			movieCount++
		}
	}
	sort.Slice(top, func(i, j int) bool { return top[i].Seconds > top[j].Seconds })
	if len(top) > 10 {
		top = top[:10]
	}
	today := dayMap[now.Format("2006-01-02")]
	week := 0.0
	for i := 0; i < 7; i++ {
		week += dayMap[now.AddDate(0, 0, -i).Format("2006-01-02")]
	}
	writeJSON(w, 200, map[string]any{
		"totalSeconds": total,
		"totalPlays":   len(rows),
		"itemCount":    len(byItem),
		"movieCount":   movieCount,
		"tvCount":      tvCount,
		"todaySeconds": today,
		"weekSeconds":  week,
		"days":         days,
		"top":          top,
	})
}
