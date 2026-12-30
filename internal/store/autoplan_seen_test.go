package store

import (
	"path/filepath"
	"testing"
	"time"
)

func TestAutoPlanSeenUpsertActiveAndClear(t *testing.T) {
	st, err := Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()

	now := time.Now()
	if err := st.MarkAutoPlanSeen("movie|某片|", "某片", "豆瓣 恐怖", "skipped", "无符合优先条件的资源", now.Add(7*24*time.Hour)); err != nil {
		t.Fatal(err)
	}
	memo := st.AutoPlanSeenMap()
	e, ok := memo["movie|某片|"]
	if !ok || e.Status != "skipped" || e.Attempts != 1 || e.Title != "某片" || e.RuleName != "豆瓣 恐怖" || e.Reason == "" {
		t.Fatalf("unexpected memo entry: %+v", e)
	}
	if !e.Active(now) || !e.Active(now.Add(6*24*time.Hour)) {
		t.Fatal("skipped entry should stay active within TTL")
	}
	if e.Active(now.Add(8 * 24 * time.Hour)) {
		t.Fatal("skipped entry must expire after TTL")
	}

	// Upsert increments attempts and replaces status/next-try.
	if err := st.MarkAutoPlanSeen("movie|某片|", "某片", "豆瓣 恐怖", "failed", "Cue 网关查找失败", now.Add(time.Hour)); err != nil {
		t.Fatal(err)
	}
	e = st.AutoPlanSeenMap()["movie|某片|"]
	if e.Attempts != 2 || e.Status != "failed" || e.NextTryAt.Before(now.Add(50*time.Minute)) {
		t.Fatalf("upsert should bump attempts and update next try: %+v", e)
	}

	// Transferred entries are suppressed forever (zero NextTryAt).
	if err := st.MarkAutoPlanSeen("movie|已转存|2025", "已转存", "热门", "transferred", "已转存并生成 STRM", time.Time{}); err != nil {
		t.Fatal(err)
	}
	tr := st.AutoPlanSeenMap()["movie|已转存|2025"]
	if !tr.Active(now.Add(365 * 24 * time.Hour)) {
		t.Fatal("transferred entry must stay active indefinitely")
	}
	// A failed entry with no next-try time is inactive.
	if err := st.MarkAutoPlanSeen("movie|无下次|2025", "无下次", "", "failed", "", time.Time{}); err != nil {
		t.Fatal(err)
	}
	if st.AutoPlanSeenMap()["movie|无下次|2025"].Active(now) {
		t.Fatal("entry without next-try must not be active")
	}

	// Empty key is ignored.
	if err := st.MarkAutoPlanSeen("", "x", "", "skipped", "", now); err != nil {
		t.Fatal(err)
	}
	if len(st.AutoPlanSeenMap()) != 3 {
		t.Fatalf("expected 3 memo entries, got %d", len(st.AutoPlanSeenMap()))
	}

	if err := st.ClearAutoPlanSeen(); err != nil {
		t.Fatal(err)
	}
	if n := len(st.AutoPlanSeenMap()); n != 0 {
		t.Fatalf("clear should wipe memo, %d left", n)
	}
	_ = now
}
