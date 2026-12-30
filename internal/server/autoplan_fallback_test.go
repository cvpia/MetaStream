package server

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strconv"
	"strings"
	"testing"
	"time"

	"meta/internal/cuegateway"
	"meta/internal/pan115"
	"meta/internal/store"
)

func TestAutoScanQueueStopsAtMaxPerRun(t *testing.T) {
	if !autoScanQueueFull(3, 3) || autoScanQueueFull(2, 3) {
		t.Fatal("autoScanQueueFull must trigger exactly when queue reaches maxPerRun")
	}
	s := newTestServer(t, "")
	emptyIdx := func() *libraryIndex {
		return &libraryIndex{tmdb: map[string]string{}, titles: map[string]string{}, titleYr: map[string]bool{}}
	}
	cfg := store.AutoPlan{Rules: []store.AutoPlanRule{
		{Name: "r1", Enabled: true, Source: "tmdb", MediaType: "movie", Category: "c1", MaxItems: 1},
		{Name: "r2", Enabled: true, Source: "tmdb", MediaType: "movie", Category: "c2", MaxItems: 1},
	}}

	// Page size 1: stop on page 3 of rule 1, never touch rule 2 or page 4.
	calls := 0
	fake := func(ctx context.Context, q url.Values) ([]unifiedItem, int, int, int, error) {
		calls++
		p, _ := strconv.Atoi(q.Get("page"))
		return []unifiedItem{{Source: "tmdb", ID: 1000 * calls, MediaType: "movie", Title: fmt.Sprintf("片%d", calls), Year: "2025"}},
			p, 500, 50000, nil
	}
	q := s.autoScanQueue(context.Background(), cfg, 3, emptyIdx(), nil, fake)
	if len(q.items) != 3 || calls != 3 || q.items[0].rule.Category != "c1" {
		t.Fatalf("expected exactly 3 items from rule c1 in 3 page fetches, got items=%d calls=%d", len(q.items), calls)
	}

	// Legacy rule MaxItems=1 must NOT limit queue collection (no per-rule Cue 网关 cap).
	calls = 0
	q2 := s.autoScanQueue(context.Background(), cfg, 6, emptyIdx(), nil, fake)
	if len(q2.items) != 6 {
		t.Fatalf("per-rule MaxItems must not cap queue size: got %d want 6", len(q2.items))
	}

	// Already-existing library films are skipped so only new titles count toward maxPerRun.
	idx := &libraryIndex{tmdb: map[string]string{"movie:1000": "片1"}, titles: map[string]string{}, titleYr: map[string]bool{}}
	calls = 0
	q3 := s.autoScanQueue(context.Background(), cfg, 2, idx, nil, fake)
	if len(q3.items) != 2 || q3.skippedExisting == 0 {
		t.Fatalf("existing film should not occupy target count: items=%d skippedExisting=%d", len(q3.items), q3.skippedExisting)
	}
}

func TestRankAutoCandidatesFlattensAllCheckedCandidates(t *testing.T) {
	found := &cuegateway.FindResult{Candidates: []cuegateway.Candidate{
		{Checked: false, Resources: []cuegateway.Resource{{ID: 99, Description: "2160p REMUX"}}},
		{Checked: true, Resources: []cuegateway.Resource{
			{ID: 3, Description: "Movie.2025.2160p.WEB-DL", ShareLink: "https://115.com/s/a"},
			{ID: 4, Description: "Movie.2025.720p.WEB-DL", ShareLink: "https://115.com/s/b"},
		}},
		{Checked: true, Resources: []cuegateway.Resource{
			{ID: 1, Description: "Movie.2025.2160p.BluRay.REMUX", ShareLink: "https://115.com/s/c"},
		}},
	}}
	pref := store.AutoPriority{Enabled: true, MinResolution: "1080p"}
	got := rankAutoCandidates(found, pref, "any")
	if len(got) != 2 {
		t.Fatalf("expected 2 resources passing 1080p min (720p excluded, unchecked skipped), got %d", len(got))
	}
	if got[0].ID != 1 || got[1].ID != 3 {
		t.Fatalf("expected ranked order [1,3], got [%d,%d]", got[0].ID, got[1].ID)
	}
}

func TestRankAutoCandidatesFallbackRelaxesHardPriorityFilters(t *testing.T) {
	found := &cuegateway.FindResult{Candidates: []cuegateway.Candidate{{
		Checked: true,
		Resources: []cuegateway.Resource{
			{ID: 10, Description: "Movie.2025.720p.WEB-DL", ShareLink: "https://115.com/s/a"},
			{ID: 11, Description: "Movie.2025.1080p.WEB-DL", ShareLink: "https://115.com/s/b"},
		},
	}}}

	// 硬性条件设为 4K + 仅磁力：两条 115 资源都不满足，旧逻辑会整部跳过；
	// 现在应放宽硬性条件，从其余资源里按偏好（1080p 优先）继续转存。
	strictPref := store.AutoPriority{Enabled: true, Resolution: "1080p", MinResolution: "2160p", Kind: "magnet"}
	if strict := rankAutoCandidates(found, strictPref, "magnet"); len(strict) != 0 {
		t.Fatalf("expected no resource to satisfy 4K+magnet, got %d", len(strict))
	}
	got, relaxed := rankAutoCandidatesWithFallback(found, strictPref, "magnet")
	if !relaxed || len(got) != 2 {
		t.Fatalf("expected relaxed fallback with 2 resources, relaxed=%v len=%d", relaxed, len(got))
	}
	if got[0].ID != 11 {
		t.Fatalf("relaxed ranking should still prefer 1080p first, got ID %d", got[0].ID)
	}

	// 硬性条件能命中时不得放宽，保持原有排序语义。
	okPref := store.AutoPriority{Enabled: true, MinResolution: "1080p"}
	got2, relaxed2 := rankAutoCandidatesWithFallback(found, okPref, "any")
	if relaxed2 || len(got2) != 1 || got2[0].ID != 11 {
		t.Fatalf("strict match should be used without relaxation: relaxed=%v got=%+v", relaxed2, got2)
	}

	// 没有任何资源时仍然返回空（真正找不到资源才跳过）。
	empty := &cuegateway.FindResult{Candidates: []cuegateway.Candidate{{Checked: true, Resources: nil}}}
	if got3, relaxed3 := rankAutoCandidatesWithFallback(empty, strictPref, "magnet"); len(got3) != 0 || relaxed3 {
		t.Fatalf("empty candidates must stay empty, got=%d relaxed=%v", len(got3), relaxed3)
	}
}

func TestRankResourcesRelaxedKeepsPreferenceOrder(t *testing.T) {
	pref := store.AutoPriority{Enabled: true, Resolution: "2160p", MinResolution: "2160p"}
	rs := []cuegateway.Resource{
		{ID: 1, Description: "Movie.2025.720p.WEB-DL.mp4", ShareLink: "https://115.com/s/a"},
		{ID: 2, Description: "Movie.2025.1080p.WEB-DL.mkv", ShareLink: "https://115.com/s/b"},
	}
	if strict := rankResources(rs, pref, ""); len(strict) != 0 {
		t.Fatalf("expected strict min 2160p to drop both, got %d", len(strict))
	}
	got := rankResourcesRelaxed(rs, pref, "")
	if len(got) != 2 || got[0].ID != 2 {
		t.Fatalf("relaxed ranking should keep both with 1080p mkv first, got %+v", got)
	}
}

func TestAutoPlanAddRuleKeepsCustomNameAndSeparatesKind(t *testing.T) {
	s := newTestServer(t, "")
	post := func(body string) (int, map[string]any) {
		rec := httptest.NewRecorder()
		req := httptest.NewRequest(http.MethodPost, "/api/autoplan/rules", strings.NewReader(body))
		req.Header.Set("Content-Type", "application/json")
		s.mux.ServeHTTP(rec, req)
		var out map[string]any
		_ = json.Unmarshal(rec.Body.Bytes(), &out)
		return rec.Code, out
	}

	// 1) 用户自定义命名的规则
	code, out := post(`{"name":"我的悬疑片单","source":"tmdb","mediaType":"movie","category":"all","year":"2025","genre":"9648","sort":"popularity.desc","kind":"115","enabled":true}`)
	if code != 200 || out["replaced"] == true {
		t.Fatalf("first add should create a new rule, code=%d out=%v", code, out)
	}
	first := s.cfg().AutoPlan.Rules[0]
	if first.Name != "我的悬疑片单" || first.Kind != "115" {
		t.Fatalf("custom name/kind not saved: %+v", first)
	}

	// 2) 从发现页用同一筛选再次「加入自动转存」：自动生成的名称不得覆盖自定义名称，且复用原规则
	_, out = post(`{"name":"TMDB / 电影 / 全部 / 2025 年","autoName":true,"source":"tmdb","mediaType":"movie","category":"all","year":"2025","genre":"9648","sort":"popularity.desc","enabled":true}`)
	if out["replaced"] != true {
		t.Fatalf("same filters should replace existing rule, got %v", out)
	}
	rules := s.cfg().AutoPlan.Rules
	if len(rules) != 1 || rules[0].Name != "我的悬疑片单" || rules[0].ID != first.ID {
		t.Fatalf("auto-generated name must not overwrite custom name: %+v", rules)
	}

	// 3) 链接类型不同视为不同规则，不应互相覆盖
	_, out = post(`{"name":"我的悬疑片单-磁力","source":"tmdb","mediaType":"movie","category":"all","year":"2025","genre":"9648","sort":"popularity.desc","kind":"magnet","enabled":true}`)
	if out["replaced"] == true {
		t.Fatalf("different kind must not replace existing rule: %v", out)
	}
	if n := len(s.cfg().AutoPlan.Rules); n != 2 {
		t.Fatalf("expected 2 rules with different kind, got %d", n)
	}

	// 4) 用户在设置里显式改名仍然生效
	_, out = post(`{"id":"` + first.ID + `","name":"我的新名字","source":"tmdb","mediaType":"movie","category":"all","year":"2025","genre":"9648","sort":"popularity.desc","kind":"115","enabled":true}`)
	if out["replaced"] != true {
		t.Fatalf("explicit edit should replace rule: %v", out)
	}
	if got := s.cfg().AutoPlan.Rules[0]; got.Name != "我的新名字" {
		t.Fatalf("explicit rename lost: %+v", got)
	}
}

func TestPurgeLegacyNoPrioritySeenReason(t *testing.T) {
	s := newTestServer(t, "")
	now := time.Now()
	if err := s.st.MarkAutoPlanSeen("movie|旧跳过|", "旧跳过", "规则", "skipped", autoLegacyNoPrioReason, now.Add(7*24*time.Hour)); err != nil {
		t.Fatal(err)
	}
	if err := s.st.MarkAutoPlanSeen("movie|真无资源|", "真无资源", "规则", "skipped", autoNoResReason, now.Add(7*24*time.Hour)); err != nil {
		t.Fatal(err)
	}
	n, err := s.st.PurgeAutoPlanSeenByReason(autoLegacyNoPrioReason)
	if err != nil || n != 1 {
		t.Fatalf("expected 1 legacy entry purged, n=%d err=%v", n, err)
	}
	memo := s.st.AutoPlanSeenMap()
	if _, ok := memo["movie|旧跳过|"]; ok {
		t.Fatal("legacy skip entry should be gone")
	}
	if _, ok := memo["movie|真无资源|"]; !ok {
		t.Fatal("other skip reasons must be kept")
	}
}

func TestAutoTryTitleFallsBackFromDeadSharesAndRemembersBadSources(t *testing.T) {
	s := newTestServer(t, "")
	it := unifiedItem{ID: 1, MediaType: "movie", Title: "测试片", Year: "2026"}
	ranked := []cuegateway.Resource{
		{ID: 11, Description: "2160p remux A"},
		{ID: 12, Description: "2160p web B"},
		{ID: 13, Description: "1080p C"},
	}
	cfg := store.AutoPlan{IntervalSec: 0}
	resolveCalls := []int{}
	var triedShares []string
	deps := autoTryDeps{
		resolveLink: func(ctx context.Context, id int) (string, string, error) {
			resolveCalls = append(resolveCalls, id)
			return fmt.Sprintf("https://115.com/s/code%d?password=abcd", id), "abcd", nil
		},
		transfer115: func(ctx context.Context, in transferReq) error {
			triedShares = append(triedShares, in.ShareLink)
			switch in.ResourceID {
			case 11:
				return errors.New("读取分享失败：115: 超出接收次数限制，分享链接已失效 (code=4100068)")
			case 12:
				return errors.New("读取分享失败：115: 分享已取消 (code=4100010)")
			default:
				return nil
			}
		},
		pushOffline: func(ctx context.Context, in transferReq, link string) error { return errors.New("unexpected offline") },
		pace:        func(ctx context.Context) {},
		markAction:  func() {},
	}
	got := s.autoTryTitleWith(context.Background(), cfg, "r", it, ranked, deps)
	if got.action != "transferred" || got.resourceID != 13 {
		t.Fatalf("expected candidate 13 to succeed after two dead shares, got %+v", got)
	}
	if len(resolveCalls) != 3 || resolveCalls[0] != 11 || resolveCalls[1] != 12 {
		t.Fatalf("expected three candidates tried in order, got %v", resolveCalls)
	}
	// Dead sources must now be skipped without another transfer attempt.
	got2 := s.autoTryTitleWith(context.Background(), cfg, "r", it, ranked, deps)
	if got2.action != "transferred" || got2.resourceID != 13 || len(triedShares) != 4 {
		// 3 attempts in round 1 + only candidate 13 retried in round 2
		t.Fatalf("expected known-bad sources skipped on next round, got res=%+v transfers=%v", got2, triedShares)
	}
	// Share code itself must also be remembered by code, not only resource id.
	sc, _ := pan115.ParseShareLink("https://115.com/s/code11?password=abcd", "")
	if !s.autoIsBadShare(sc) || !s.autoIsBadRes(11) || !s.autoIsBadRes(12) {
		t.Fatal("dead resource IDs and share codes should be remembered")
	}
}

func TestAutoTryTitleSkipsKnownBadAndBoundsAttempts(t *testing.T) {
	s := newTestServer(t, "")
	// Mark all three resources as bad → should return skipped, no transfers.
	s.autoMarkBadResource(1, "https://115.com/s/aaa")
	s.autoMarkBadResource(2, "https://115.com/s/bbb")
	ranked := []cuegateway.Resource{{ID: 1}, {ID: 2}}
	attempts := 0
	deps := autoTryDeps{
		resolveLink: func(ctx context.Context, id int) (string, string, error) {
			attempts++
			return "https://115.com/s/ccc", "", nil
		},
		transfer115: func(ctx context.Context, in transferReq) error { return errors.New("4100018 链接已过期") },
		pushOffline: func(ctx context.Context, in transferReq, link string) error { return nil },
		pace:        func(ctx context.Context) {},
		markAction:  func() {},
	}
	it := unifiedItem{Title: "全坏源"}
	got := s.autoTryTitleWith(context.Background(), store.AutoPlan{}, "r", it, ranked, deps)
	if got.action != "skipped" || attempts != 0 {
		t.Fatalf("expected skip when every source is known-bad, got %+v attempts=%d", got, attempts)
	}

	// A film with many candidates only tries autoMaxTryPerTitle of them.
	many := make([]cuegateway.Resource, 20)
	for i := range many {
		many[i] = cuegateway.Resource{ID: 100 + i}
	}
	attempts = 0
	deps.resolveLink = func(ctx context.Context, id int) (string, string, error) {
		attempts++
		return "https://115.com/s/unique", "", nil
	}
	deps.transfer115 = func(ctx context.Context, in transferReq) error { return errors.New("临时网络错误") }
	got = s.autoTryTitleWith(context.Background(), store.AutoPlan{}, "r", it, many, deps)
	if got.action != "failed" || attempts != autoMaxTryPerTitle {
		t.Fatalf("expected bounded %d attempts then failed, got %+v attempts=%d", autoMaxTryPerTitle, got, attempts)
	}
}
