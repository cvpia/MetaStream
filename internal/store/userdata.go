package store

import (
	"time"
)

// UserMediaState is per-account playback state and personal flags for one
// library item. Progress used to live on LibItem itself, which meant every
// account shared one position; it now lives here keyed by (user, item).
type UserMediaState struct {
	UserID     string    `json:"userId"`
	LibID      string    `json:"libId"`
	PlayPos    float64   `json:"playPos"`
	Duration   float64   `json:"duration"`
	LastPlayed time.Time `json:"lastPlayed,omitempty"`
	Favorite   bool      `json:"favorite,omitempty"`
	Watchlist  bool      `json:"watchlist,omitempty"`
	UpdatedAt  time.Time `json:"updatedAt,omitempty"`
}

// GetUserMediaStates returns every state row of a user keyed by library id.
func (s *Store) GetUserMediaStates(userID string) (map[string]UserMediaState, error) {
	out := map[string]UserMediaState{}
	if userID == "" || s.db == nil {
		return out, nil
	}
	rows, err := s.db.Query(`SELECT user_id, lib_id, play_pos, duration, last_played, favorite, watchlist, updated_at FROM user_media WHERE user_id = ?`, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	for rows.Next() {
		var st UserMediaState
		var lp, up int64
		var fav, wl int
		if err := rows.Scan(&st.UserID, &st.LibID, &st.PlayPos, &st.Duration, &lp, &fav, &wl, &up); err != nil {
			return nil, err
		}
		if lp > 0 {
			st.LastPlayed = time.Unix(0, lp)
		}
		if up > 0 {
			st.UpdatedAt = time.Unix(0, up)
		}
		st.Favorite, st.Watchlist = fav != 0, wl != 0
		out[st.LibID] = st
	}
	return out, rows.Err()
}

// GetUserMediaState returns one state row, if any.
func (s *Store) GetUserMediaState(userID, libID string) (UserMediaState, bool) {
	st := UserMediaState{}
	if userID == "" || s.db == nil {
		return st, false
	}
	row := s.db.QueryRow(`SELECT user_id, lib_id, play_pos, duration, last_played, favorite, watchlist, updated_at FROM user_media WHERE user_id = ? AND lib_id = ?`, userID, libID)
	var lp, up int64
	var fav, wl int
	if err := row.Scan(&st.UserID, &st.LibID, &st.PlayPos, &st.Duration, &lp, &fav, &wl, &up); err != nil {
		return st, false
	}
	if lp > 0 {
		st.LastPlayed = time.Unix(0, lp)
	}
	if up > 0 {
		st.UpdatedAt = time.Unix(0, up)
	}
	st.Favorite, st.Watchlist = fav != 0, wl != 0
	return st, true
}

// SetUserProgress upserts a user's playback position for a library item.
func (s *Store) SetUserProgress(userID, libID string, pos, dur float64, at time.Time) error {
	if userID == "" || libID == "" || s.db == nil {
		return nil
	}
	if at.IsZero() {
		at = time.Now()
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	_, err := s.db.Exec(`INSERT INTO user_media(user_id, lib_id, play_pos, duration, last_played, updated_at)
VALUES(?, ?, ?, ?, ?, ?)
ON CONFLICT(user_id, lib_id) DO UPDATE SET
  play_pos=excluded.play_pos,
  duration=CASE WHEN excluded.duration > 0 THEN excluded.duration ELSE user_media.duration END,
  last_played=excluded.last_played,
  updated_at=excluded.updated_at`,
		userID, libID, pos, dur, at.UnixNano(), at.UnixNano())
	return err
}

// SetUserFlag sets or clears the favorite / watchlist flag of a user for one
// item. Nil pointers leave the corresponding flag untouched.
func (s *Store) SetUserFlag(userID, libID string, favorite, watchlist *bool) error {
	if userID == "" || libID == "" || s.db == nil {
		return nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	now := time.Now().UnixNano()
	favInt, wlInt, setFav, setWL := 0, 0, 0, 0
	if favorite != nil {
		setFav = 1
		if *favorite {
			favInt = 1
		}
	}
	if watchlist != nil {
		setWL = 1
		if *watchlist {
			wlInt = 1
		}
	}
	_, err := s.db.Exec(`INSERT INTO user_media(user_id, lib_id, favorite, watchlist, updated_at)
VALUES(?, ?, ?, ?, ?)
ON CONFLICT(user_id, lib_id) DO UPDATE SET
  favorite=CASE WHEN ? = 1 THEN excluded.favorite ELSE user_media.favorite END,
  watchlist=CASE WHEN ? = 1 THEN excluded.watchlist ELSE user_media.watchlist END,
  updated_at=excluded.updated_at`,
		userID, libID, favInt, wlInt, now, setFav, setWL)
	return err
}

// DeleteUserMediaForLib drops every user's state for a removed library item.
func (s *Store) DeleteUserMediaForLib(libID string) error {
	if s.db == nil || libID == "" {
		return nil
	}
	_, err := s.db.Exec(`DELETE FROM user_media WHERE lib_id = ?`, libID)
	return err
}

// DeleteUserMediaForUser drops all state of a deleted account.
func (s *Store) DeleteUserMediaForUser(userID string) error {
	if s.db == nil || userID == "" {
		return nil
	}
	_, err := s.db.Exec(`DELETE FROM user_media WHERE user_id = ?`, userID)
	return err
}

// MigrateLegacyProgress copies progress stored on library items (the old
// shared model) into user_media for the given account once, so upgrading
// installs keep their resume points. The meta flag prevents repeat runs.
func (s *Store) MigrateLegacyProgress(userID string) error {
	if userID == "" || s.db == nil {
		return nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	var done string
	if err := s.db.QueryRow(`SELECT value FROM meta WHERE key='legacy_progress_owner'`).Scan(&done); err == nil && done != "" {
		return nil
	}
	tx, err := s.db.Begin()
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	for _, it := range s.data.Library {
		if it.PlayPos <= 0 {
			continue
		}
		lp := int64(0)
		if !it.LastPlayed.IsZero() {
			lp = it.LastPlayed.UnixNano()
		}
		if _, err := tx.Exec(`INSERT INTO user_media(user_id, lib_id, play_pos, duration, last_played, updated_at)
VALUES(?, ?, ?, ?, ?, ?)
ON CONFLICT(user_id, lib_id) DO NOTHING`, userID, it.ID, it.PlayPos, it.Duration, lp, lp); err != nil {
			return err
		}
	}
	if _, err := tx.Exec(`INSERT INTO meta(key, value) VALUES('legacy_progress_owner', ?) ON CONFLICT(key) DO UPDATE SET value=excluded.value`, userID); err != nil {
		return err
	}
	return tx.Commit()
}
