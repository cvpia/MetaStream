package store

import "time"

// WatchEntry is one configured watch session row of a user: a title they
// played, how long they actually watched within that session, and when.
type WatchEntry struct {
	ID        int64     `json:"id"`
	UserID    string    `json:"userId"`
	LibID     string    `json:"libId"`
	Title     string    `json:"title"`
	MediaType string    `json:"mediaType"`
	Poster    string    `json:"poster"`
	Seconds   float64   `json:"seconds"`
	Position  float64   `json:"position"`
	Duration  float64   `json:"duration"`
	At        time.Time `json:"at"`
}

// RecordWatchSession folds "watched N seconds of this item" into the user's
// latest session row for that item (one session = a contiguous stretch of
// playback within three hours) or starts a new row when the last one is old.
func (s *Store) RecordWatchSession(userID, libID, title, mediaType, poster string, seconds, position, duration float64) error {
	if userID == "" || libID == "" || s.db == nil || seconds <= 0 {
		return nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	now := time.Now()
	var id int64
	var at int64
	err := s.db.QueryRow(`SELECT id, at FROM watch_history WHERE user_id = ? AND lib_id = ? ORDER BY at DESC LIMIT 1`, userID, libID).Scan(&id, &at)
	if err == nil && now.Sub(time.Unix(0, at)) < 3*time.Hour {
		_, uerr := s.db.Exec(`UPDATE watch_history SET seconds = seconds + ?, position = ?, duration = ?, at = ?, title = ?, poster = ? WHERE id = ?`,
			seconds, position, duration, now.UnixNano(), title, poster, id)
		return uerr
	}
	_, ierr := s.db.Exec(`INSERT INTO watch_history(user_id, lib_id, title, media_type, poster, seconds, position, duration, at)
VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		userID, libID, title, mediaType, poster, seconds, position, duration, now.UnixNano())
	return ierr
}

// ListWatchHistoryAll returns every history row of a user, newest first.
func (s *Store) ListWatchHistoryAll(userID string) ([]WatchEntry, error) {
	if userID == "" || s.db == nil {
		return nil, nil
	}
	rows, err := s.db.Query(`SELECT id, user_id, lib_id, title, media_type, poster, seconds, position, duration, at FROM watch_history WHERE user_id = ? ORDER BY at DESC LIMIT 20000`, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []WatchEntry{}
	for rows.Next() {
		var e WatchEntry
		var at int64
		if err := rows.Scan(&e.ID, &e.UserID, &e.LibID, &e.Title, &e.MediaType, &e.Poster, &e.Seconds, &e.Position, &e.Duration, &at); err != nil {
			return nil, err
		}
		if at > 0 {
			e.At = time.Unix(0, at)
		}
		out = append(out, e)
	}
	return out, rows.Err()
}

// DeleteWatchByLib removes every history row of one item for a user.
func (s *Store) DeleteWatchByLib(userID, libID string) error {
	if userID == "" || libID == "" || s.db == nil {
		return nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	_, err := s.db.Exec(`DELETE FROM watch_history WHERE user_id = ? AND lib_id = ?`, userID, libID)
	return err
}

// ClearWatchHistory removes all watch history of one user.
func (s *Store) ClearWatchHistory(userID string) error {
	if userID == "" || s.db == nil {
		return nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	_, err := s.db.Exec(`DELETE FROM watch_history WHERE user_id = ?`, userID)
	return err
}
