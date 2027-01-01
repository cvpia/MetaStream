package store

import (
	"strings"
	"time"
)

// MediaRequest is a "求片" submitted by a member: the server searches public
// resources, transfers the best candidate and reports the outcome back.
type MediaRequest struct {
	ID        int64     `json:"id"`
	UserID    string    `json:"userId,omitempty"`
	Username  string    `json:"username,omitempty"`
	Title     string    `json:"title"`
	MediaType string    `json:"mediaType"` // movie | tv
	Year      int       `json:"year,omitempty"`
	TMDBID    int       `json:"tmdbId,omitempty"`
	Note      string    `json:"note,omitempty"`
	Status    string    `json:"status"` // pending | running | done | failed
	Message   string    `json:"message,omitempty"`
	CreatedAt time.Time `json:"createdAt"`
	UpdatedAt time.Time `json:"updatedAt"`
}

// Subscription tracks one title for automatic (re)acquisition: Radarr-style
// movies and Sonarr-style series that keep backfilling missing episodes.
type Subscription struct {
	ID            int64     `json:"id"`
	UserID        string    `json:"userId,omitempty"`
	Username      string    `json:"username,omitempty"`
	Title         string    `json:"title"`
	OriginalTitle string    `json:"originalTitle,omitempty"`
	MediaType     string    `json:"mediaType"` // movie | tv
	Year          int       `json:"year,omitempty"`
	TMDBID        int       `json:"tmdbId,omitempty"`
	Status        string    `json:"status"` // active | done | failed
	Message       string    `json:"message,omitempty"`
	Attempts      int       `json:"attempts,omitempty"`
	LastCheckAt   time.Time `json:"lastCheckAt,omitempty"`
	CreatedAt     time.Time `json:"createdAt"`
	UpdatedAt     time.Time `json:"updatedAt"`
}

// CreateRequest inserts a new request in pending state.
func (s *Store) CreateRequest(r *MediaRequest) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	now := time.Now()
	if r.Status == "" {
		r.Status = "pending"
	}
	r.CreatedAt, r.UpdatedAt = now, now
	res, err := s.db.Exec(`INSERT INTO media_requests(user_id, username, title, media_type, year, tmdb_id, note, status, message, created_at, updated_at)
VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		r.UserID, r.Username, r.Title, r.MediaType, r.Year, r.TMDBID, r.Note, r.Status, r.Message, now.UnixNano(), now.UnixNano())
	if err != nil {
		return err
	}
	r.ID, _ = res.LastInsertId()
	return nil
}

// ListRequests returns the newest requests first.
func (s *Store) ListRequests(limit int) ([]MediaRequest, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	if limit <= 0 || limit > 200 {
		limit = 50
	}
	rows, err := s.db.Query(`SELECT id, user_id, username, title, media_type, year, tmdb_id, note, status, message, created_at, updated_at FROM media_requests ORDER BY id DESC LIMIT ?`, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []MediaRequest{}
	for rows.Next() {
		var r MediaRequest
		var ca, ua int64
		if err := rows.Scan(&r.ID, &r.UserID, &r.Username, &r.Title, &r.MediaType, &r.Year, &r.TMDBID, &r.Note, &r.Status, &r.Message, &ca, &ua); err != nil {
			return nil, err
		}
		r.CreatedAt, r.UpdatedAt = time.Unix(0, ca), time.Unix(0, ua)
		out = append(out, r)
	}
	return out, rows.Err()
}

// UpdateRequest persists status / message / tmdb id of a request.
func (s *Store) UpdateRequest(r *MediaRequest) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	r.UpdatedAt = time.Now()
	_, err := s.db.Exec(`UPDATE media_requests SET status=?, message=?, tmdb_id=?, updated_at=? WHERE id=?`,
		r.Status, r.Message, r.TMDBID, r.UpdatedAt.UnixNano(), r.ID)
	return err
}

// DeleteRequest removes one request.
func (s *Store) DeleteRequest(id int64) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	_, err := s.db.Exec(`DELETE FROM media_requests WHERE id=?`, id)
	return err
}

// CreateSubscription inserts a new subscription.
func (s *Store) CreateSubscription(sub *Subscription) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	now := time.Now()
	if sub.Status == "" {
		sub.Status = "active"
	}
	sub.CreatedAt, sub.UpdatedAt = now, now
	res, err := s.db.Exec(`INSERT INTO subscriptions(user_id, username, title, original_title, media_type, year, tmdb_id, status, message, attempts, last_check_at, created_at, updated_at)
VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		sub.UserID, sub.Username, sub.Title, sub.OriginalTitle, sub.MediaType, sub.Year, sub.TMDBID, sub.Status, sub.Message, sub.Attempts, 0, now.UnixNano(), now.UnixNano())
	if err != nil {
		return err
	}
	sub.ID, _ = res.LastInsertId()
	return nil
}

// ListSubscriptions returns all subscriptions, active ones first.
func (s *Store) ListSubscriptions() ([]Subscription, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	rows, err := s.db.Query(`SELECT id, user_id, username, title, original_title, media_type, year, tmdb_id, status, message, attempts, last_check_at, created_at, updated_at FROM subscriptions ORDER BY CASE status WHEN 'active' THEN 0 ELSE 1 END, last_check_at ASC, id DESC`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []Subscription{}
	for rows.Next() {
		var x Subscription
		var lc, ca, ua int64
		if err := rows.Scan(&x.ID, &x.UserID, &x.Username, &x.Title, &x.OriginalTitle, &x.MediaType, &x.Year, &x.TMDBID, &x.Status, &x.Message, &x.Attempts, &lc, &ca, &ua); err != nil {
			return nil, err
		}
		if lc > 0 {
			x.LastCheckAt = time.Unix(0, lc)
		}
		x.CreatedAt, x.UpdatedAt = time.Unix(0, ca), time.Unix(0, ua)
		out = append(out, x)
	}
	return out, rows.Err()
}

// UpdateSubscription persists the mutable fields of a subscription.
func (s *Store) UpdateSubscription(sub *Subscription) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	sub.UpdatedAt = time.Now()
	var lc int64
	if !sub.LastCheckAt.IsZero() {
		lc = sub.LastCheckAt.UnixNano()
	}
	_, err := s.db.Exec(`UPDATE subscriptions SET status=?, message=?, attempts=?, tmdb_id=?, last_check_at=?, updated_at=? WHERE id=?`,
		sub.Status, sub.Message, sub.Attempts, sub.TMDBID, lc, sub.UpdatedAt.UnixNano(), sub.ID)
	return err
}

// DeleteSubscription removes a subscription.
func (s *Store) DeleteSubscription(id int64) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	_, err := s.db.Exec(`DELETE FROM subscriptions WHERE id=?`, id)
	return err
}

// ReplaceSubscriptions wipes the subscription table and re-inserts the given
// rows. Used by backup import; ids are reassigned so old AUTOINCREMENT gaps do
// not matter.
func (s *Store) ReplaceSubscriptions(list []Subscription) error {
	if s.db == nil {
		return nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	tx, err := s.db.Begin()
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	if _, err := tx.Exec(`DELETE FROM subscriptions`); err != nil {
		return err
	}
	now := time.Now().UnixNano()
	for _, x := range list {
		if strings.TrimSpace(x.Title) == "" {
			continue
		}
		status := x.Status
		if status == "" {
			status = "active"
		}
		lc := int64(0)
		if !x.LastCheckAt.IsZero() {
			lc = x.LastCheckAt.UnixNano()
		}
		ca, ua := x.CreatedAt.UnixNano(), x.UpdatedAt.UnixNano()
		if ca <= 0 {
			ca = now
		}
		if ua <= 0 {
			ua = ca
		}
		if _, err := tx.Exec(`INSERT INTO subscriptions(user_id, username, title, original_title, media_type, year, tmdb_id, status, message, attempts, last_check_at, created_at, updated_at)
VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
			x.UserID, x.Username, x.Title, x.OriginalTitle, x.MediaType, x.Year, x.TMDBID, status, x.Message, x.Attempts, lc, ca, ua); err != nil {
			return err
		}
	}
	return tx.Commit()
}
