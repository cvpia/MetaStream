package store

import "time"

// AutoPlanSeen remembers auto-plan decisions (transferred / skipped / failed)
// across scan rounds so the same title is not sent to Cue 网关 again and again.
type AutoPlanSeen struct {
	Key       string    `json:"key"`
	Title     string    `json:"title,omitempty"`
	RuleName  string    `json:"ruleName,omitempty"`
	Status    string    `json:"status"` // transferred | skipped | existing | failed
	Reason    string    `json:"reason,omitempty"`
	Attempts  int       `json:"attempts"`
	FirstAt   time.Time `json:"firstAt"`
	LastAt    time.Time `json:"lastAt"`
	NextTryAt time.Time `json:"nextTryAt"`
}

// Active reports whether the entry should still suppress processing at now.
func (e AutoPlanSeen) Active(now time.Time) bool {
	if e.Status == "transferred" {
		// Transferred titles are suppressed indefinitely unless the user
		// clears the skip memory manually.
		return true
	}
	if e.NextTryAt.IsZero() {
		return false
	}
	return now.Before(e.NextTryAt)
}

// AutoPlanSeenMap loads all remembered auto-plan decisions keyed by candidate key.
func (s *Store) AutoPlanSeenMap() map[string]AutoPlanSeen {
	out := map[string]AutoPlanSeen{}
	rows, err := s.db.Query(`SELECT key, title, rule_name, status, reason, attempts, first_at, last_at, next_try_at FROM autoplan_seen`)
	if err != nil {
		return out
	}
	defer rows.Close()
	for rows.Next() {
		var (
			e                 AutoPlanSeen
			first, last, next int64
		)
		if err := rows.Scan(&e.Key, &e.Title, &e.RuleName, &e.Status, &e.Reason, &e.Attempts, &first, &last, &next); err != nil {
			continue
		}
		if first > 0 {
			e.FirstAt = time.Unix(0, first)
		}
		if last > 0 {
			e.LastAt = time.Unix(0, last)
		}
		if next > 0 {
			e.NextTryAt = time.Unix(0, next)
		}
		out[e.Key] = e
	}
	return out
}

// MarkAutoPlanSeen upserts a decision for a candidate key.
func (s *Store) MarkAutoPlanSeen(key, title, ruleName, status, reason string, nextTry time.Time) error {
	if key == "" {
		return nil
	}
	now := time.Now().UnixNano()
	var next int64
	if !nextTry.IsZero() {
		next = nextTry.UnixNano()
	}
	_, err := s.db.Exec(`INSERT INTO autoplan_seen(key, title, rule_name, status, reason, attempts, first_at, last_at, next_try_at)
VALUES(?, ?, ?, ?, ?, 1, ?, ?, ?)
ON CONFLICT(key) DO UPDATE SET title=excluded.title, rule_name=excluded.rule_name, status=excluded.status,
  reason=excluded.reason, attempts=autoplan_seen.attempts+1, last_at=excluded.last_at, next_try_at=excluded.next_try_at`,
		key, title, ruleName, status, reason, now, now, next)
	return err
}

// ClearAutoPlanSeen wipes all remembered decisions (used by the settings UI).
func (s *Store) ClearAutoPlanSeen() error {
	_, err := s.db.Exec(`DELETE FROM autoplan_seen`)
	return err
}

// PurgeAutoPlanSeenByReason deletes remembered decisions that carry the given
// reason. Used on startup to drop entries written by an older skip rule so
// those titles get another chance immediately after the rule changes.
func (s *Store) PurgeAutoPlanSeenByReason(reason string) (int64, error) {
	if reason == "" {
		return 0, nil
	}
	res, err := s.db.Exec(`DELETE FROM autoplan_seen WHERE reason = ?`, reason)
	if err != nil {
		return 0, err
	}
	n, _ := res.RowsAffected()
	return n, nil
}
