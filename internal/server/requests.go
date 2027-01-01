package server

import (
	"context"
	"fmt"
	"net/http"
	"strings"
	"time"

	"meta/internal/store"
)

// grabTitle searches public resources for one title, applies the content sieve
// and preference ranking, then transfers the best candidate. Shared by 求片
// (requests) and 追更订阅 (subscriptions).
func (s *Server) grabTitle(ctx context.Context, it unifiedItem) autoTryResult {
	cfg := s.cfg().AutoPlan
	found, err := s.autoFind115(ctx, it)
	if err != nil {
		return autoTryResult{action: "failed", reason: err.Error()}
	}
	ranked, _ := rankAutoCandidatesWithFallback(found, cfg.Priority, cfg.Priority.Kind)
	if len(ranked) == 0 {
		return autoTryResult{action: "failed", reason: "没有可用候选资源（已排除广告/小体积视频）"}
	}
	return s.autoTryTitle(ctx, cfg, "求片/订阅", it, ranked)
}

// libraryTitleState counts imported library items matching a title.
func (s *Server) libraryTitleState(title, mediaType string) int {
	t := strings.TrimSpace(title)
	if t == "" {
		return 0
	}
	n := 0
	for _, it := range s.st.LibraryShallow() {
		if (mediaType == "" || it.MediaType == mediaType) && strings.EqualFold(strings.TrimSpace(it.Title), t) {
			n++
		}
	}
	return n
}

// tvCoverage reports episode coverage from the persisted series progress.
func (s *Server) tvCoverage(title string, tmdbID int) (covered, total int) {
	for _, p := range s.st.GetSeriesProgress() {
		match := (tmdbID > 0 && p.TMDBID == tmdbID) || (p.Title != "" && strings.EqualFold(strings.TrimSpace(p.Title), strings.TrimSpace(title)))
		if match && p.Total > total {
			covered, total = len(p.Covered), p.Total
		}
	}
	return
}

func normalizeMediaType(v string) string {
	switch strings.ToLower(strings.TrimSpace(v)) {
	case "tv", "series", "show", "剧", "剧集", "电视剧":
		return "tv"
	default:
		return "movie"
	}
}

func requestItemFrom(r store.MediaRequest) unifiedItem {
	it := unifiedItem{Title: strings.TrimSpace(r.Title), MediaType: normalizeMediaType(r.MediaType)}
	if r.Year > 0 {
		it.Year = fmt.Sprint(r.Year)
	}
	if r.TMDBID > 0 {
		it.ID, it.Source = r.TMDBID, "tmdb"
	}
	return it
}

/* ------------------------------ 求片 requests ------------------------------ */

func (s *Server) handleRequestsList(w http.ResponseWriter, r *http.Request) {
	list, err := s.st.ListRequests(80)
	if err != nil {
		writeErr(w, 500, "读取求片列表失败："+err.Error())
		return
	}
	id := s.currentIdentity(r)
	out := make([]store.MediaRequest, 0, len(list))
	for _, it := range list {
		if id.IsAdmin() || (id.User != nil && it.UserID == id.User.ID) {
			out = append(out, it)
		}
	}
	writeJSON(w, 200, map[string]any{"requests": out, "isAdmin": id.IsAdmin()})
}

// handleRequestCreate lets any signed-in account submit a 求片. Members need
// CanAdd (they are asking the server to write to the 115 pan).
func (s *Server) handleRequestCreate(w http.ResponseWriter, r *http.Request) {
	id := s.currentIdentity(r)
	if id == nil || id.System || id.User == nil {
		writeErr(w, 403, "当前会话不能提交求片")
		return
	}
	if !id.IsAdmin() && !id.CanAdd() {
		writeErr(w, 403, "当前账号没有添加/转存资源的权限，请联系管理员开启后再求片")
		return
	}
	var in struct {
		Title     string `json:"title"`
		MediaType string `json:"mediaType"`
		Year      int    `json:"year"`
		TMDBID    int    `json:"tmdbId"`
		Note      string `json:"note"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	title := strings.Join(strings.Fields(in.Title), " ")
	if title == "" || len([]rune(title)) > 80 {
		writeErr(w, 400, "片名不能为空，且不超过 80 个字")
		return
	}
	existing, _ := s.st.ListRequests(200)
	active := 0
	for _, it := range existing {
		if it.UserID == id.User.ID && (it.Status == "pending" || it.Status == "running") {
			active++
		}
		if (it.Status == "pending" || it.Status == "running") && strings.EqualFold(strings.TrimSpace(it.Title), title) {
			writeErr(w, 409, "《"+title+"》已在求片队列中，请等待处理完成")
			return
		}
	}
	if active >= 5 {
		writeErr(w, 429, "你已有 5 条求片在处理中，请等待完成后再提交")
		return
	}
	req := &store.MediaRequest{
		UserID: id.User.ID, Username: id.User.Username, Title: title,
		MediaType: normalizeMediaType(in.MediaType), Year: in.Year, TMDBID: in.TMDBID, Note: strings.TrimSpace(in.Note),
	}
	if err := s.st.CreateRequest(req); err != nil {
		writeErr(w, 500, "保存求片失败："+err.Error())
		return
	}
	s.log().Info("request", "收到求片", map[string]any{"title": title, "mediaType": req.MediaType, "user": req.Username, "id": req.ID})
	writeJSON(w, 200, map[string]any{"ok": true, "request": req})
}

func (s *Server) handleRequestDelete(w http.ResponseWriter, r *http.Request) {
	id := s.currentIdentity(r)
	if id == nil || id.User == nil {
		writeErr(w, 403, "无权操作")
		return
	}
	var target string
	for _, pub := range r.URL.Query()["id"] {
		target = pub
	}
	if target == "" {
		target = r.PathValue("id")
	}
	if target == "" {
		writeErr(w, 400, "缺少 id")
		return
	}
	list, _ := s.st.ListRequests(200)
	var rowID int64
	for _, it := range list {
		if fmt.Sprint(it.ID) == target && (id.IsAdmin() || it.UserID == id.User.ID) {
			rowID = it.ID
		}
	}
	if rowID == 0 {
		writeErr(w, 404, "求片不存在或无权删除")
		return
	}
	if err := s.st.DeleteRequest(rowID); err != nil {
		writeErr(w, 500, "删除失败："+err.Error())
		return
	}
	writeJSON(w, 200, map[string]any{"ok": true})
}

func (s *Server) requestLoop() {
	timer := time.NewTimer(6 * time.Second)
	defer timer.Stop()
	<-timer.C
	s.processPendingRequests()
	ticker := time.NewTicker(12 * time.Second)
	defer ticker.Stop()
	for range ticker.C {
		s.processPendingRequests()
	}
}

// processPendingRequests handles at most one pending request per tick so the
// 115 account keeps the same pacing discipline as auto-plan.
func (s *Server) processPendingRequests() {
	list, err := s.st.ListRequests(60)
	if err != nil {
		return
	}
	var next *store.MediaRequest
	for i := range list {
		if list[i].Status == "pending" {
			next = &list[i]
		}
	}
	if next == nil {
		return
	}
	next.Status = "running"
	next.Message = "正在检索资源…"
	_ = s.st.UpdateRequest(next)

	ctx, cancel := context.WithTimeout(context.Background(), 6*time.Minute)
	defer cancel()
	it := requestItemFrom(*next)
	if n := s.libraryTitleState(it.Title, it.MediaType); n > 0 && it.MediaType == "movie" {
		next.Status, next.Message = "done", "影视库中已存在该影片，无需重复转存"
		_ = s.st.UpdateRequest(next)
		return
	}
	res := s.grabTitle(ctx, it)
	if res.action == "transferred" {
		next.Status, next.Message = "done", "已完成转存并入库："+res.reason
	} else {
		reason := res.reason
		if reason == "" {
			reason = "检索或转存失败"
		}
		next.Status, next.Message = "failed", reason
	}
	if err := s.st.UpdateRequest(next); err != nil {
		return
	}
	s.log().Info("request", "求片处理完成", map[string]any{"id": next.ID, "title": next.Title, "status": next.Status, "message": next.Message})
	if next.Status == "done" {
		s.notifyEvent("request.done", map[string]string{"title": next.Title, "message": next.Message})
	} else {
		s.notifyEvent("request.failed", map[string]string{"title": next.Title, "message": next.Message})
	}
}

/* --------------------------- 追更订阅 subscriptions -------------------------- */

// subCheckInterval is how often each active subscription is re-checked.
func (s *Server) subCheckInterval() time.Duration {
	m := s.cfg().SubCheckMinutes
	if m <= 0 {
		m = 360
	}
	if m < 15 {
		m = 15
	}
	if m > 10080 {
		m = 10080
	}
	return time.Duration(m) * time.Minute
}

// subView decorates a subscription with its next scheduled patrol time so the
// UI can visualize the patrol queue.
type subView struct {
	store.Subscription
	NextCheckAt time.Time `json:"nextCheckAt,omitempty"`
}

func (s *Server) handleSubscriptionsList(w http.ResponseWriter, r *http.Request) {
	list, err := s.st.ListSubscriptions()
	if err != nil {
		writeErr(w, 500, "读取订阅失败："+err.Error())
		return
	}
	interval := s.subCheckInterval()
	out := make([]subView, 0, len(list))
	for _, x := range list {
		v := subView{Subscription: x}
		if x.Status == "active" {
			base := x.LastCheckAt
			if base.IsZero() {
				base = x.CreatedAt
			}
			if !base.IsZero() {
				v.NextCheckAt = base.Add(interval)
			}
		}
		out = append(out, v)
	}
	writeJSON(w, 200, map[string]any{
		"subscriptions": out, "intervalMinutes": int(interval.Minutes()), "isAdmin": s.currentIdentity(r).IsAdmin(),
	})
}

// handleSubscriptionCheck triggers an immediate patrol: one subscription when
// id is given (must be owned by the caller or caller is admin), or every
// active subscription for admins when id is 0.
func (s *Server) handleSubscriptionCheck(w http.ResponseWriter, r *http.Request) {
	id := s.currentIdentity(r)
	if id == nil || id.User == nil {
		writeErr(w, 403, "无权操作")
		return
	}
	var in struct {
		ID int64 `json:"id"`
	}
	_ = decodeBody(r, &in)
	list, _ := s.st.ListSubscriptions()
	if in.ID > 0 {
		var target *store.Subscription
		for i := range list {
			if list[i].ID == in.ID {
				target = &list[i]
				break
			}
		}
		if target == nil {
			writeErr(w, 404, "订阅不存在")
			return
		}
		if !id.IsAdmin() && target.UserID != id.User.ID {
			writeErr(w, 403, "只能检查自己的订阅")
			return
		}
		go s.processSubscription(target.ID)
		writeJSON(w, 200, map[string]any{"ok": true, "message": "已开始巡检，稍后刷新查看结果"})
		return
	}
	if !id.IsAdmin() {
		writeErr(w, 403, "只有管理员可以一键巡检全部订阅")
		return
	}
	go func() {
		for _, x := range list {
			if x.Status == "active" {
				s.processSubscription(x.ID)
			}
		}
	}()
	writeJSON(w, 200, map[string]any{"ok": true, "message": "已开始巡检全部订阅"})
}

// handleSubscriptionInterval saves how often the patrol re-checks each
// subscription.
func (s *Server) handleSubscriptionInterval(w http.ResponseWriter, r *http.Request) {
	if s.requireAdmin(w, r) == nil {
		return
	}
	var in struct {
		IntervalMinutes int `json:"intervalMinutes"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	if in.IntervalMinutes < 15 || in.IntervalMinutes > 10080 {
		writeErr(w, 400, "巡检间隔需在 15 分钟到 7 天之间")
		return
	}
	_ = s.st.Update(func(d *store.Data) { d.Config.SubCheckMinutes = in.IntervalMinutes })
	writeJSON(w, 200, map[string]any{"ok": true, "intervalMinutes": in.IntervalMinutes})
}

func (s *Server) handleSubscriptionCreate(w http.ResponseWriter, r *http.Request) {
	id := s.currentIdentity(r)
	if id == nil || id.System || id.User == nil {
		writeErr(w, 403, "当前会话不能创建订阅")
		return
	}
	if !id.IsAdmin() && !id.CanAdd() {
		writeErr(w, 403, "当前账号没有添加/转存资源的权限，请联系管理员开启后再订阅")
		return
	}
	var in struct {
		Title         string `json:"title"`
		OriginalTitle string `json:"originalTitle"`
		MediaType     string `json:"mediaType"`
		Year          int    `json:"year"`
		TMDBID        int    `json:"tmdbId"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	title := strings.Join(strings.Fields(in.Title), " ")
	if title == "" || len([]rune(title)) > 80 {
		writeErr(w, 400, "片名不能为空，且不超过 80 个字")
		return
	}
	mt := normalizeMediaType(in.MediaType)
	list, _ := s.st.ListSubscriptions()
	for _, sub := range list {
		if sub.MediaType == mt && strings.EqualFold(strings.TrimSpace(sub.Title), title) && sub.Status == "active" {
			writeErr(w, 409, "《"+title+"》已在订阅中")
			return
		}
	}
	sub := &store.Subscription{
		UserID: id.User.ID, Username: id.User.Username, Title: title,
		OriginalTitle: strings.TrimSpace(in.OriginalTitle), MediaType: mt, Year: in.Year, TMDBID: in.TMDBID,
	}
	if err := s.st.CreateSubscription(sub); err != nil {
		writeErr(w, 500, "创建订阅失败："+err.Error())
		return
	}
	s.log().Info("subscription", "新增追更订阅", map[string]any{"title": title, "mediaType": mt, "user": sub.Username})
	writeJSON(w, 200, map[string]any{"ok": true, "subscription": sub})
}

func (s *Server) handleSubscriptionDelete(w http.ResponseWriter, r *http.Request) {
	id := s.currentIdentity(r)
	if id == nil || id.User == nil {
		writeErr(w, 403, "无权操作")
		return
	}
	target := r.PathValue("id")
	if target == "" {
		writeErr(w, 400, "缺少 id")
		return
	}
	list, _ := s.st.ListSubscriptions()
	for _, sub := range list {
		if fmt.Sprint(sub.ID) == target {
			if !id.IsAdmin() && sub.UserID != id.User.ID {
				writeErr(w, 403, "只能删除自己的订阅")
				return
			}
			if err := s.st.DeleteSubscription(sub.ID); err != nil {
				writeErr(w, 500, "删除失败："+err.Error())
				return
			}
			writeJSON(w, 200, map[string]any{"ok": true})
			return
		}
	}
	writeErr(w, 404, "订阅不存在")
}

func (s *Server) subscriptionLoop() {
	timer := time.NewTimer(45 * time.Second)
	defer timer.Stop()
	<-timer.C
	ticker := time.NewTicker(time.Minute)
	defer ticker.Stop()
	for range ticker.C {
		s.processOneSubscription()
	}
}

// processOneSubscription checks the least recently checked active subscription
// whose patrol interval has elapsed.
func (s *Server) processOneSubscription() {
	s.processSubscription(0)
}

// processSubscription runs one patrol pass: forceID > 0 ignores the interval
// and checks exactly that subscription; otherwise the first due active
// subscription is picked.
func (s *Server) processSubscription(forceID int64) {
	list, err := s.st.ListSubscriptions()
	if err != nil {
		return
	}
	interval := s.subCheckInterval()
	var next *store.Subscription
	for i := range list {
		if forceID > 0 {
			if list[i].ID == forceID {
				next = &list[i]
				break
			}
			continue
		}
		if list[i].Status != "active" {
			continue
		}
		if !list[i].LastCheckAt.IsZero() && time.Since(list[i].LastCheckAt) < interval {
			continue
		}
		next = &list[i]
		break
	}
	if next == nil {
		return
	}
	prevCheck := next.LastCheckAt
	next.LastCheckAt = time.Now()
	it := unifiedItem{Title: next.Title, Original: next.OriginalTitle, MediaType: next.MediaType}
	if next.Year > 0 {
		it.Year = fmt.Sprint(next.Year)
	}
	if next.TMDBID > 0 {
		it.ID, it.Source = next.TMDBID, "tmdb"
	}
	ctx, cancel := context.WithTimeout(context.Background(), 6*time.Minute)
	defer cancel()

	if next.MediaType == "tv" {
		eps := s.libraryTitleState(next.Title, "tv")
		covered, total := s.tvCoverage(next.Title, next.TMDBID)
		if total > 0 && covered >= total {
			next.Status = "done"
			next.Message = fmt.Sprintf("已完结，共 %d 集已全部入库", total)
			_ = s.st.UpdateSubscription(next)
			return
		}
		res := s.grabTitle(ctx, it)
		if res.action == "transferred" {
			next.Attempts = 0
			if n := s.libraryTitleState(next.Title, "tv"); n > 0 {
				next.Message = fmt.Sprintf("已入库 %d 集，持续追更中", n)
			} else {
				next.Message = "已完成转存，等待入库"
			}
		} else {
			next.Attempts++
			next.Message = res.reason
			if eps == 0 && next.Attempts >= 5 {
				next.Status, next.Message = "failed", res.reason
			} else if eps > 0 && next.Attempts >= 3 {
				next.Status, next.Message = "done", "已是最新，暂无新增剧集"
			}
		}
		_ = s.st.UpdateSubscription(next)
		s.log().Info("subscription", "剧集追更检查", map[string]any{"title": next.Title, "episodes": eps, "covered": covered, "total": total, "message": next.Message})
		return
	}

	// Movie (Radarr-style): stop as soon as the film is in the library.
	if s.libraryTitleState(next.Title, "movie") > 0 {
		next.Status, next.Message = "done", "影视库中已存在该影片"
		_ = s.st.UpdateSubscription(next)
		return
	}
	res := s.grabTitle(ctx, it)
	if res.action == "transferred" {
		next.Status, next.Message = "done", "已自动转存入库："+res.reason
	} else {
		next.Attempts++
		next.Message = res.reason
		if next.Attempts >= 5 {
			next.Status = "failed"
		}
	}
	if err := s.st.UpdateSubscription(next); err != nil {
		_ = prevCheck
		return
	}
	s.log().Info("subscription", "电影订阅检查", map[string]any{"title": next.Title, "status": next.Status, "message": next.Message})
	if next.Status == "done" {
		s.notifyEvent("subscription.done", map[string]string{"title": next.Title, "message": next.Message})
	}
}
