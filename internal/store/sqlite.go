package store

import (
	"database/sql"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"time"

	_ "modernc.org/sqlite"
)

const sqliteSchemaVersion = 6

// TransferRecord records a 115 share transfer or magnet offline download.
type TransferRecord struct {
	ID         int64     `json:"id"`
	Kind       string    `json:"kind"` // share | offline
	Title      string    `json:"title"`
	MediaType  string    `json:"mediaType"`
	TMDBID     int       `json:"tmdbId,omitempty"`
	Category   string    `json:"category,omitempty"`
	PanPath    string    `json:"panPath,omitempty"`
	StrmDir    string    `json:"strmDir,omitempty"`
	Source     string    `json:"source,omitempty"` // share link or magnet info-hash (no trackers)
	ResourceID int       `json:"resourceId,omitempty"`
	Status     string    `json:"status"` // downloading | completed | failed
	ItemCount  int       `json:"itemCount"`
	Message    string    `json:"message,omitempty"`
	CreatedAt  time.Time `json:"createdAt"`
	UpdatedAt  time.Time `json:"updatedAt"`
}

// DBStats summarizes the SQLite database for the About page.
type DBStats struct {
	Engine        string `json:"engine"`
	Path          string `json:"path"`
	SizeBytes     int64  `json:"sizeBytes"`
	LibraryCount  int    `json:"libraryCount"`
	TransferCount int    `json:"transferCount"`
	SchemaVersion int    `json:"schemaVersion"`
	JournalMode   string `json:"journalMode"`
}

const sqliteSchema = `
CREATE TABLE IF NOT EXISTS meta (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS kv_config (
  id INTEGER PRIMARY KEY CHECK (id = 1),
  data TEXT NOT NULL,
  updated_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS library_items (
  id TEXT PRIMARY KEY,
  media_type TEXT NOT NULL,
  title TEXT NOT NULL,
  tmdb_id INTEGER NOT NULL DEFAULT 0,
  year INTEGER NOT NULL DEFAULT 0,
  category TEXT NOT NULL DEFAULT '',
  added_at INTEGER NOT NULL,
  last_played INTEGER NOT NULL DEFAULT 0,
  payload TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_library_media ON library_items(media_type, title);
CREATE INDEX IF NOT EXISTS idx_library_added ON library_items(added_at DESC);
CREATE TABLE IF NOT EXISTS transfer_records (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  kind TEXT NOT NULL,
  title TEXT NOT NULL,
  media_type TEXT NOT NULL DEFAULT '',
  tmdb_id INTEGER NOT NULL DEFAULT 0,
  category TEXT NOT NULL DEFAULT '',
  pan_path TEXT NOT NULL DEFAULT '',
  strm_dir TEXT NOT NULL DEFAULT '',
  source TEXT NOT NULL DEFAULT '',
  resource_id INTEGER NOT NULL DEFAULT 0,
  status TEXT NOT NULL,
  item_count INTEGER NOT NULL DEFAULT 0,
  message TEXT NOT NULL DEFAULT '',
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_transfer_created ON transfer_records(id DESC);
CREATE TABLE IF NOT EXISTS logs (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  time INTEGER NOT NULL,
  level TEXT NOT NULL,
  category TEXT NOT NULL DEFAULT '',
  message TEXT NOT NULL DEFAULT '',
  request_id TEXT NOT NULL DEFAULT '',
  method TEXT NOT NULL DEFAULT '',
  path TEXT NOT NULL DEFAULT '',
  status INTEGER NOT NULL DEFAULT 0,
  duration_ms INTEGER NOT NULL DEFAULT 0,
  ip TEXT NOT NULL DEFAULT '',
  fields TEXT NOT NULL DEFAULT '',
  error TEXT NOT NULL DEFAULT '',
  trace TEXT NOT NULL DEFAULT ''
);
CREATE INDEX IF NOT EXISTS idx_logs_time ON logs(time DESC);
CREATE INDEX IF NOT EXISTS idx_logs_level ON logs(level, time DESC);
CREATE INDEX IF NOT EXISTS idx_logs_category ON logs(category, time DESC);
CREATE INDEX IF NOT EXISTS idx_logs_req ON logs(request_id);
CREATE TABLE IF NOT EXISTS users (
  id TEXT PRIMARY KEY,
  username TEXT NOT NULL COLLATE NOCASE UNIQUE,
  password_hash TEXT NOT NULL,
  salt TEXT NOT NULL DEFAULT '',
  role TEXT NOT NULL DEFAULT 'member',
  can_add INTEGER NOT NULL DEFAULT 0,
  allow302 INTEGER NOT NULL DEFAULT 0,
  allow_relay INTEGER NOT NULL DEFAULT 0,
  play_mode TEXT NOT NULL DEFAULT '302',
  expire_at INTEGER NOT NULL DEFAULT 0,
  disabled INTEGER NOT NULL DEFAULT 0,
  token_version INTEGER NOT NULL DEFAULT 1,
  created_at INTEGER NOT NULL,
  last_login_at INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS user_media (
  user_id TEXT NOT NULL,
  lib_id TEXT NOT NULL,
  play_pos REAL NOT NULL DEFAULT 0,
  duration REAL NOT NULL DEFAULT 0,
  last_played INTEGER NOT NULL DEFAULT 0,
  favorite INTEGER NOT NULL DEFAULT 0,
  watchlist INTEGER NOT NULL DEFAULT 0,
  updated_at INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (user_id, lib_id)
);
CREATE INDEX IF NOT EXISTS idx_user_media_lib ON user_media(lib_id);
CREATE TABLE IF NOT EXISTS watch_history (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id TEXT NOT NULL,
  lib_id TEXT NOT NULL,
  title TEXT NOT NULL DEFAULT '',
  media_type TEXT NOT NULL DEFAULT '',
  poster TEXT NOT NULL DEFAULT '',
  seconds REAL NOT NULL DEFAULT 0,
  position REAL NOT NULL DEFAULT 0,
  duration REAL NOT NULL DEFAULT 0,
  at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_watch_user_at ON watch_history(user_id, at DESC);
CREATE TABLE IF NOT EXISTS media_requests (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id TEXT NOT NULL DEFAULT '',
  username TEXT NOT NULL DEFAULT '',
  title TEXT NOT NULL,
  media_type TEXT NOT NULL DEFAULT 'movie',
  year INTEGER NOT NULL DEFAULT 0,
  tmdb_id INTEGER NOT NULL DEFAULT 0,
  note TEXT NOT NULL DEFAULT '',
  status TEXT NOT NULL DEFAULT 'pending',
  message TEXT NOT NULL DEFAULT '',
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_requests_status ON media_requests(status, id);
CREATE TABLE IF NOT EXISTS subscriptions (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id TEXT NOT NULL DEFAULT '',
  username TEXT NOT NULL DEFAULT '',
  title TEXT NOT NULL,
  original_title TEXT NOT NULL DEFAULT '',
  media_type TEXT NOT NULL DEFAULT 'movie',
  year INTEGER NOT NULL DEFAULT 0,
  tmdb_id INTEGER NOT NULL DEFAULT 0,
  status TEXT NOT NULL DEFAULT 'active',
  message TEXT NOT NULL DEFAULT '',
  attempts INTEGER NOT NULL DEFAULT 0,
  last_check_at INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_subs_status ON subscriptions(status, last_check_at);
CREATE TABLE IF NOT EXISTS autoplan_seen (
  key TEXT PRIMARY KEY,
  title TEXT NOT NULL DEFAULT '',
  rule_name TEXT NOT NULL DEFAULT '',
  status TEXT NOT NULL DEFAULT '',
  reason TEXT NOT NULL DEFAULT '',
  attempts INTEGER NOT NULL DEFAULT 0,
  first_at INTEGER NOT NULL DEFAULT 0,
  last_at INTEGER NOT NULL DEFAULT 0,
  next_try_at INTEGER NOT NULL DEFAULT 0
);
`

// migrateUsers upgrades pre-existing users tables to carry the playback
// permissions (allow302) and expiry (expire_at). Existing accounts receive the
// default one-year expiry so nobody is locked out by the upgrade.
func migrateUsers(db *sql.DB) error {
	rows, err := db.Query(`PRAGMA table_info(users)`)
	if err != nil {
		return fmt.Errorf("读取 users 表结构失败: %w", err)
	}
	cols := map[string]bool{}
	for rows.Next() {
		var (
			cid, notnull, pk int
			name, ctype      string
			dflt             sql.NullString
		)
		if err := rows.Scan(&cid, &name, &ctype, &notnull, &dflt, &pk); err != nil {
			rows.Close()
			return err
		}
		cols[name] = true
	}
	if err := rows.Err(); err != nil {
		rows.Close()
		return err
	}
	rows.Close()
	if !cols["allow302"] {
		if _, err := db.Exec(`ALTER TABLE users ADD COLUMN allow302 INTEGER NOT NULL DEFAULT 0`); err != nil {
			return fmt.Errorf("为 users 增加 allow302 列失败: %w", err)
		}
	}
	if !cols["expire_at"] {
		if _, err := db.Exec(`ALTER TABLE users ADD COLUMN expire_at INTEGER NOT NULL DEFAULT 0`); err != nil {
			return fmt.Errorf("为 users 增加 expire_at 列失败: %w", err)
		}
	}
	var zero int
	if err := db.QueryRow(`SELECT COUNT(*) FROM users WHERE expire_at = 0`).Scan(&zero); err != nil {
		return err
	}
	if zero > 0 {
		if _, err := db.Exec(`UPDATE users SET expire_at = ? WHERE expire_at = 0`, time.Now().Add(DefaultAccountTTL).UnixNano()); err != nil {
			return fmt.Errorf("初始化账号到期时间失败: %w", err)
		}
	}
	return nil
}

// Open opens (creating if necessary) the SQLite database next to the legacy
// config.json path, and migrates an existing config.json into SQLite once.
// For backwards compatibility with callers/tests, path may either be the old
// JSON path (config.json) or a .db path directly.
func Open(path string) (*Store, error) {
	absPath, err := filepath.Abs(path)
	if err != nil {
		absPath = path
	}
	dir := filepath.Dir(absPath)
	legacyJSON := absPath
	dbPath := filepath.Join(dir, "meta.db")
	if strings.HasSuffix(strings.ToLower(absPath), ".db") {
		dbPath = absPath
		legacyJSON = filepath.Join(dir, "config.json")
	}
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return nil, err
	}

	dsn := "file:" + filepath.ToSlash(dbPath) + "?_pragma=busy_timeout(10000)&_pragma=journal_mode(WAL)&_pragma=synchronous(NORMAL)&_pragma=foreign_keys(1)"
	db, err := sql.Open("sqlite", dsn)
	if err != nil {
		return nil, fmt.Errorf("打开 SQLite 失败: %w", err)
	}
	// WAL allows concurrent readers; Store.mu already serializes in-process
	// writers, so a few connections avoid queueing every read behind one conn.
	db.SetMaxOpenConns(4)
	for _, stmt := range strings.Split(sqliteSchema, ";") {
		if strings.TrimSpace(stmt) == "" {
			continue
		}
		if _, err := db.Exec(stmt); err != nil {
			db.Close()
			return nil, fmt.Errorf("初始化 SQLite 表失败: %w", err)
		}
	}
	if err := migrateUsers(db); err != nil {
		db.Close()
		return nil, err
	}

	s := &Store{
		path:    legacyJSON,
		dbPath:  dbPath,
		db:      db,
		data:    Data{Config: defaultConfig(), Library: []LibItem{}},
		rowHash: map[string]string{},
	}
	if err := s.initData(); err != nil {
		db.Close()
		return nil, err
	}
	return s, nil
}

func (s *Store) initData() error {
	var migrated string
	_ = s.db.QueryRow(`SELECT value FROM meta WHERE key = 'json_migrated'`).Scan(&migrated)

	var cfgJSON string
	cfgErr := s.db.QueryRow(`SELECT data FROM kv_config WHERE id = 1`).Scan(&cfgJSON)
	hasDBConfig := cfgErr == nil && cfgJSON != ""

	if migrated != "1" && !hasDBConfig {
		if b, err := os.ReadFile(s.path); err == nil && len(b) > 0 {
			var imported Data
			if jerr := json.Unmarshal(b, &imported); jerr != nil {
				return fmt.Errorf("解析旧 config.json 失败（未改动原文件）: %w", jerr)
			}
			s.data = imported
		}
		s.fillDefaults()
		if err := s.saveLocked(); err != nil {
			return fmt.Errorf("写入初始 SQLite 数据失败: %w", err)
		}
		if _, err := s.db.Exec(`INSERT INTO meta(key, value) VALUES('json_migrated', '1') ON CONFLICT(key) DO UPDATE SET value='1'`); err != nil {
			return err
		}
		// Keep the old JSON as a backup rather than leaving a stale config.json
		// that an older binary could accidentally overwrite.
		if b, err := os.ReadFile(s.path); err == nil && len(b) > 0 {
			bak := s.path + ".bak"
			if _, serr := os.Stat(bak); serr == nil {
				bak = fmt.Sprintf("%s.bak-%s", s.path, time.Now().Format("20060102-150405"))
			}
			_ = os.Rename(s.path, bak)
		}
	} else {
		if hasDBConfig {
			if err := json.Unmarshal([]byte(cfgJSON), &s.data.Config); err != nil {
				return fmt.Errorf("解析数据库配置失败: %w", err)
			}
		}
		s.fillDefaults()
		rows, err := s.db.Query(`SELECT payload FROM library_items ORDER BY added_at DESC, rowid DESC`)
		if err != nil {
			return err
		}
		defer rows.Close()
		s.data.Library = []LibItem{}
		for rows.Next() {
			var payload string
			if err := rows.Scan(&payload); err != nil {
				return err
			}
			var it LibItem
			if err := json.Unmarshal([]byte(payload), &it); err != nil {
				continue
			}
			s.data.Library = append(s.data.Library, it)
			s.rowHash[it.ID] = payload
		}
		if err := rows.Err(); err != nil {
			return err
		}
		if !hasDBConfig {
			return s.saveLocked()
		}
	}
	return nil
}

// saveLocked persists Config and any changed/removed library rows in one tx.
// Caller must hold s.mu (write lock).
func (s *Store) saveLocked() error {
	cfgBytes, err := json.Marshal(s.data.Config)
	if err != nil {
		return err
	}
	nextHash := make(map[string]string, len(s.data.Library))
	type rowChange struct {
		it      LibItem
		payload string
	}
	var upserts []rowChange
	now := time.Now().UnixNano()
	fullCheck := s.dirty == nil
	for _, it := range s.data.Library {
		if it.ID == "" {
			continue
		}
		// rowHash holds the last persisted JSON; reuse it for untouched rows.
		p := s.rowHash[it.ID]
		_, isDirty := s.dirty[it.ID]
		if fullCheck || p == "" || isDirty {
			b, err := json.Marshal(it)
			if err != nil {
				continue
			}
			p = string(b)
		}
		nextHash[it.ID] = p
		if s.rowHash[it.ID] != p {
			upserts = append(upserts, rowChange{it: it, payload: p})
		}
	}
	var deleted []string
	for id := range s.rowHash {
		if _, ok := nextHash[id]; !ok {
			deleted = append(deleted, id)
		}
	}

	tx, err := s.db.Begin()
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	if _, err := tx.Exec(`INSERT INTO kv_config(id, data, updated_at) VALUES(1, ?, ?) ON CONFLICT(id) DO UPDATE SET data=excluded.data, updated_at=excluded.updated_at`, string(cfgBytes), now); err != nil {
		return err
	}
	stmt, err := tx.Prepare(`INSERT INTO library_items(id, media_type, title, tmdb_id, year, category, added_at, last_played, payload)
VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)
ON CONFLICT(id) DO UPDATE SET media_type=excluded.media_type, title=excluded.title, tmdb_id=excluded.tmdb_id, year=excluded.year,
  category=excluded.category, added_at=excluded.added_at, last_played=excluded.last_played, payload=excluded.payload`)
	if err != nil {
		return err
	}
	for _, ch := range upserts {
		lastPlayed := int64(0)
		if !ch.it.LastPlayed.IsZero() {
			lastPlayed = ch.it.LastPlayed.UnixNano()
		}
		if _, err := stmt.Exec(ch.it.ID, ch.it.MediaType, ch.it.Title, ch.it.TMDBID, ch.it.Year, ch.it.Category, ch.it.AddedAt.UnixNano(), lastPlayed, ch.payload); err != nil {
			stmt.Close()
			return err
		}
	}
	stmt.Close()
	for _, id := range deleted {
		if _, err := tx.Exec(`DELETE FROM library_items WHERE id = ?`, id); err != nil {
			return err
		}
	}
	if _, err := tx.Exec(`INSERT INTO meta(key, value) VALUES('schema_version', ?) ON CONFLICT(key) DO UPDATE SET value=excluded.value`, fmt.Sprint(sqliteSchemaVersion)); err != nil {
		return err
	}
	if err := tx.Commit(); err != nil {
		return err
	}
	s.rowHash = nextHash
	s.dirty = nil
	return nil
}

// RecordTransfer inserts a new transfer record (ID == 0) or updates an existing
// one (ID != 0). It is independent of s.data and safe for concurrent goroutines.
func (s *Store) RecordTransfer(rec *TransferRecord) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	now := time.Now()
	if rec.CreatedAt.IsZero() {
		rec.CreatedAt = now
	}
	rec.UpdatedAt = now
	if rec.Status == "" {
		rec.Status = "completed"
	}
	if rec.ID == 0 {
		res, err := s.db.Exec(`INSERT INTO transfer_records(kind, title, media_type, tmdb_id, category, pan_path, strm_dir, source, resource_id, status, item_count, message, created_at, updated_at)
VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
			rec.Kind, rec.Title, rec.MediaType, rec.TMDBID, rec.Category, rec.PanPath, rec.StrmDir, rec.Source, rec.ResourceID, rec.Status, rec.ItemCount, rec.Message,
			rec.CreatedAt.UnixNano(), rec.UpdatedAt.UnixNano())
		if err != nil {
			return err
		}
		rec.ID, _ = res.LastInsertId()
		return nil
	}
	_, err := s.db.Exec(`UPDATE transfer_records SET kind=?, title=?, media_type=?, tmdb_id=?, category=?, pan_path=?, strm_dir=?, source=?, resource_id=?, status=?, item_count=?, message=?, updated_at=? WHERE id=?`,
		rec.Kind, rec.Title, rec.MediaType, rec.TMDBID, rec.Category, rec.PanPath, rec.StrmDir, rec.Source, rec.ResourceID, rec.Status, rec.ItemCount, rec.Message, rec.UpdatedAt.UnixNano(), rec.ID)
	return err
}

// ListTransfers returns recent transfer records, newest first.
func (s *Store) ListTransfers(limit int) ([]TransferRecord, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	if limit <= 0 || limit > 500 {
		limit = 50
	}
	rows, err := s.db.Query(`SELECT id, kind, title, media_type, tmdb_id, category, pan_path, strm_dir, source, resource_id, status, item_count, message, created_at, updated_at
FROM transfer_records ORDER BY id DESC LIMIT ?`, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []TransferRecord{}
	for rows.Next() {
		var r TransferRecord
		var created, updated int64
		if err := rows.Scan(&r.ID, &r.Kind, &r.Title, &r.MediaType, &r.TMDBID, &r.Category, &r.PanPath, &r.StrmDir, &r.Source, &r.ResourceID, &r.Status, &r.ItemCount, &r.Message, &created, &updated); err != nil {
			return nil, err
		}
		r.CreatedAt = time.Unix(0, created)
		r.UpdatedAt = time.Unix(0, updated)
		out = append(out, r)
	}
	return out, rows.Err()
}

// Stats returns database file metrics and row counts.
func (s *Store) Stats() DBStats {
	s.mu.RLock()
	defer s.mu.RUnlock()
	st := DBStats{Engine: "SQLite (pure-Go)", Path: strings.ToUpper(s.dbPath[:1]) + s.dbPath[1:], SchemaVersion: sqliteSchemaVersion, JournalMode: "WAL"}
	var jm string
	_ = s.db.QueryRow(`PRAGMA journal_mode`).Scan(&jm)
	if jm != "" {
		st.JournalMode = strings.ToUpper(jm)
	}
	_ = s.db.QueryRow(`SELECT COUNT(*) FROM transfer_records`).Scan(&st.TransferCount)
	st.LibraryCount = len(s.data.Library)
	if fi, err := os.Stat(s.dbPath); err == nil {
		st.SizeBytes = fi.Size()
	}
	if fi, err := os.Stat(s.dbPath + "-wal"); err == nil {
		st.SizeBytes += fi.Size()
	}
	return st
}

const seriesProgressKey = "series_progress"

// GetSeriesProgress returns persisted episode coverage for TV seasons.
func (s *Store) GetSeriesProgress() []SeriesProgress {
	s.mu.RLock()
	defer s.mu.RUnlock()
	var raw string
	if err := s.db.QueryRow(`SELECT value FROM meta WHERE key = ?`, seriesProgressKey).Scan(&raw); err != nil {
		return nil
	}
	var out []SeriesProgress
	if err := json.Unmarshal([]byte(raw), &out); err != nil {
		return nil
	}
	return out
}

// SaveSeriesProgress persists episode coverage for TV seasons.
func (s *Store) SaveSeriesProgress(list []SeriesProgress) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	b, err := json.Marshal(list)
	if err != nil {
		return err
	}
	_, err = s.db.Exec(`INSERT INTO meta(key, value) VALUES(?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value`, seriesProgressKey, string(b))
	return err
}
