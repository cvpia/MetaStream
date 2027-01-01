package store

import (
	"database/sql"
	"strings"
	"time"
)

// Account roles. Admin has every permission; member can browse and only
// play/relay when the corresponding switches are granted by an admin; guest
// can only browse listings.
const (
	RoleAdmin  = "admin"
	RoleMember = "member"
	RoleGuest  = "guest"
)

// DefaultAccountTTL is applied to non-admin accounts created without an
// explicit expiry (e.g. legacy migrations / tests). Admin accounts never
// expire and do not use this value.
const DefaultAccountTTL = 365 * 24 * time.Hour

// User is a MetaStream account stored in SQLite.
type User struct {
	ID           string    `json:"id"`
	Username     string    `json:"username"`
	PasswordHash string    `json:"-"`
	Salt         string    `json:"-"`
	Role         string    `json:"role"`       // admin | member | guest
	CanAdd       bool      `json:"canAdd"`     // member: may add / transfer resources
	Allow302     bool      `json:"allow302"`   // member: may play via 115 CDN 302 direct
	AllowRelay   bool      `json:"allowRelay"` // member: may use NAS pure relay playback
	PlayMode     string    `json:"playMode"`   // 302 | relay (personal playback preference)
	ExpireAt     time.Time `json:"expireAt"`   // account expiry; login/playback stop after this
	Disabled     bool      `json:"disabled"`
	TokenVersion int       `json:"-"` // bumped to revoke all sessions of this user
	CreatedAt    time.Time `json:"createdAt"`
	LastLoginAt  time.Time `json:"lastLoginAt,omitempty"`
}

// Expired reports whether the account has passed its expiry time. Admin
// accounts never expire; an empty expiry on other roles also means no expiry
// (legacy data, guarded at the API layer).
func (u *User) Expired(now time.Time) bool {
	if u == nil || u.Role == RoleAdmin || u.ExpireAt.IsZero() {
		return false
	}
	return !now.Before(u.ExpireAt)
}

const userCols = `id, username, password_hash, salt, role, can_add, allow302, allow_relay, play_mode, expire_at, disabled, token_version, created_at, last_login_at`

func scanUser(sc interface{ Scan(...any) error }) (*User, error) {
	var (
		u                         User
		add, direct, relay, dis   int
		expire, created, lastSeen int64
	)
	if err := sc.Scan(&u.ID, &u.Username, &u.PasswordHash, &u.Salt, &u.Role, &add, &direct, &relay, &u.PlayMode, &expire, &dis, &u.TokenVersion, &created, &lastSeen); err != nil {
		return nil, err
	}
	u.CanAdd = add != 0
	u.Allow302 = direct != 0
	u.AllowRelay = relay != 0
	u.Disabled = dis != 0
	if expire > 0 {
		u.ExpireAt = time.Unix(0, expire)
	}
	if created > 0 {
		u.CreatedAt = time.Unix(0, created)
	}
	if lastSeen > 0 {
		u.LastLoginAt = time.Unix(0, lastSeen)
	}
	if u.PlayMode != "relay" {
		u.PlayMode = "302"
	}
	return &u, nil
}

// ListUsers returns all accounts ordered by creation time.
func (s *Store) ListUsers() ([]User, error) {
	rows, err := s.db.Query(`SELECT ` + userCols + ` FROM users ORDER BY created_at ASC, rowid ASC`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []User{}
	for rows.Next() {
		u, err := scanUser(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, *u)
	}
	return out, rows.Err()
}

// CountUsers returns how many accounts exist.
func (s *Store) CountUsers() (int, error) {
	var n int
	err := s.db.QueryRow(`SELECT COUNT(*) FROM users`).Scan(&n)
	return n, err
}

// GetUser loads an account by ID. Returns (nil, nil) when it does not exist.
func (s *Store) GetUser(id string) (*User, error) {
	if strings.TrimSpace(id) == "" {
		return nil, nil
	}
	u, err := scanUser(s.db.QueryRow(`SELECT `+userCols+` FROM users WHERE id = ?`, id))
	if err == sql.ErrNoRows {
		return nil, nil
	}
	return u, err
}

// GetUserByName loads an account by username (case-insensitive).
func (s *Store) GetUserByName(name string) (*User, error) {
	name = strings.TrimSpace(name)
	if name == "" {
		return nil, nil
	}
	u, err := scanUser(s.db.QueryRow(`SELECT `+userCols+` FROM users WHERE username = ? COLLATE NOCASE`, name))
	if err == sql.ErrNoRows {
		return nil, nil
	}
	return u, err
}

// GetAdminUser returns the earliest enabled admin, used for legacy session
// cookies that predate the multi-account system. Admins never expire.
func (s *Store) GetAdminUser() (*User, error) {
	u, err := scanUser(s.db.QueryRow(`SELECT `+userCols+` FROM users WHERE role = 'admin' AND disabled = 0 ORDER BY created_at ASC, rowid ASC LIMIT 1`))
	if err == sql.ErrNoRows {
		return nil, nil
	}
	return u, err
}

// CountActiveAdmins counts enabled admin accounts. Admins never expire.
func (s *Store) CountActiveAdmins(now time.Time) (int, error) {
	var n int
	_ = now // kept for call-site compatibility
	err := s.db.QueryRow(`SELECT COUNT(*) FROM users WHERE role = 'admin' AND disabled = 0`).Scan(&n)
	return n, err
}

// CreateUser inserts a new account, filling ID/timestamps when empty.
func (s *Store) CreateUser(u *User) error {
	if u.ID == "" {
		u.ID = RandomHex(8)
	}
	if u.Role == "" {
		u.Role = RoleMember
	}
	if u.PlayMode != "relay" {
		u.PlayMode = "302"
	}
	if u.TokenVersion <= 0 {
		u.TokenVersion = 1
	}
	now := time.Now()
	if u.CreatedAt.IsZero() {
		u.CreatedAt = now
	}
	if u.Role == RoleAdmin {
		u.ExpireAt = time.Time{}
	} else if u.ExpireAt.IsZero() {
		// Non-admin accounts must carry an expiry time; admins never expire.
		u.ExpireAt = now.Add(DefaultAccountTTL)
	}
	var last, expire int64
	if !u.LastLoginAt.IsZero() {
		last = u.LastLoginAt.UnixNano()
	}
	if !u.ExpireAt.IsZero() && u.Role != RoleAdmin {
		expire = u.ExpireAt.UnixNano()
	}
	_, err := s.db.Exec(`INSERT INTO users(id, username, password_hash, salt, role, can_add, allow302, allow_relay, play_mode, expire_at, disabled, token_version, created_at, last_login_at)
VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		u.ID, u.Username, u.PasswordHash, u.Salt, u.Role, boolInt(u.CanAdd), boolInt(u.Allow302), boolInt(u.AllowRelay), u.PlayMode, expire, boolInt(u.Disabled), u.TokenVersion, u.CreatedAt.UnixNano(), last)
	return err
}

// UpdateUser persists all mutable fields of an account.
func (s *Store) UpdateUser(u *User) error {
	var last int64
	if !u.LastLoginAt.IsZero() {
		last = u.LastLoginAt.UnixNano()
	}
	expire := int64(0)
	if !u.ExpireAt.IsZero() && u.Role != RoleAdmin {
		expire = u.ExpireAt.UnixNano()
	}
	if u.Role == RoleAdmin {
		u.ExpireAt = time.Time{}
	}
	if u.PlayMode != "relay" {
		u.PlayMode = "302"
	}
	_, err := s.db.Exec(`UPDATE users SET username=?, password_hash=?, salt=?, role=?, can_add=?, allow302=?, allow_relay=?, play_mode=?, expire_at=?, disabled=?, token_version=?, last_login_at=? WHERE id=?`,
		u.Username, u.PasswordHash, u.Salt, u.Role, boolInt(u.CanAdd), boolInt(u.Allow302), boolInt(u.AllowRelay), u.PlayMode, expire, boolInt(u.Disabled), u.TokenVersion, last, u.ID)
	return err
}

// DeleteUser removes an account.
func (s *Store) DeleteUser(id string) error {
	_, err := s.db.Exec(`DELETE FROM users WHERE id = ?`, id)
	if err == nil && id != "" {
		_, _ = s.db.Exec(`DELETE FROM user_media WHERE user_id = ?`, id)
	}
	return err
}

func boolInt(b bool) int {
	if b {
		return 1
	}
	return 0
}
