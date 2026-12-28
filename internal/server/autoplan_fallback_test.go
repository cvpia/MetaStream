package server

import (
	"context"
	"errors"
	"fmt"
	"testing"

	"meta/internal/jying"
	"meta/internal/pan115"
	"meta/internal/store"
)

func TestAutoRuleScanLimitRemovesThirtyCap(t *testing.T) {
	if got := autoRuleScanLimit(100); got != 100 {
		t.Fatalf("maxItems=100 must be honored, got %d (old cap was 30)", got)
	}
	if got := autoRuleScanLimit(0); got != 5 {
		t.Fatalf("maxItems=0 default = %d, want 5", got)
	}
	if got := autoRuleScanLimit(99999); got != autoRuleScanMax {
		t.Fatalf("oversized maxItems should clamp to %d, got %d", autoRuleScanMax, got)
	}
}

func TestRankAutoCandidatesFlattensAllCheckedCandidates(t *testing.T) {
	found := &jying.FindResult{Candidates: []jying.Candidate{
		{Checked: false, Resources: []jying.Resource{{ID: 99, Description: "2160p REMUX"}}},
		{Checked: true, Resources: []jying.Resource{
			{ID: 3, Description: "Movie.2025.2160p.WEB-DL", ShareLink: "https://115.com/s/a"},
			{ID: 4, Description: "Movie.2025.720p.WEB-DL", ShareLink: "https://115.com/s/b"},
		}},
		{Checked: true, Resources: []jying.Resource{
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

func TestAutoTryTitleFallsBackFromDeadSharesAndRemembersBadSources(t *testing.T) {
	s := newTestServer(t, "")
	it := unifiedItem{ID: 1, MediaType: "movie", Title: "测试片", Year: "2026"}
	ranked := []jying.Resource{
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
	ranked := []jying.Resource{{ID: 1}, {ID: 2}}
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
	many := make([]jying.Resource, 20)
	for i := range many {
		many[i] = jying.Resource{ID: 100 + i}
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
