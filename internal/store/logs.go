package store

import (
	"database/sql"
	"encoding/json"
	"fmt"
	"strings"
	"time"

	"meta/internal/logx"
)

// LogConfig holds runtime-tunable logging settings persisted in SQLite.
type LogConfig struct {
	Level      string `json:"level"`      // debug | info | warn | error
	Console    bool   `json:"console"`    // mirror to stdout
	File       bool   `json:"file"`       // write rotated JSONL files
	RetainDays int    `json:"retainDays"` // file retention in days
	MaxFileMB  int    `json:"maxFileMB"`  // rotate after this many MB
	MaxRecords int    `json:"maxRecords"` // max rows kept in SQLite
}

func defaultLogConfig() LogConfig {
	return LogConfig{
		Level: "info", Console: true, File: true,
		RetainDays: 30, MaxFileMB: 20, MaxRecords: 20000,
	}
}

// LogQuery filters persisted log rows.
type LogQuery struct {
	Level    string
	Category string
	Query    string
	RequestID string
	Since    time.Time
	Limit    int
	Offset   int
}

// LogRow is one persisted structured log entry.
type LogRow struct {
	ID         int64          `json:"id"`
	Time       time.Time      `json:"time"`
	Level      string         `json:"level"`
	Category   string         `json:"category"`
	Message    string         `json:"message"`
	RequestID  string         `json:"requestId,omitempty"`
	Method     string         `json:"method,omitempty"`
	Path       string         `json:"path,omitempty"`
	Status     int            `json:"status,omitempty"`
	DurationMs int64          `json:"durationMs,omitempty"`
	IP         string         `json:"ip,omitempty"`
	Fields     map[string]any `json:"fields,omitempty"`
	Error      string         `json:"error,omitempty"`
	Trace      string         `json:"trace,omitempty"`
}

func (r LogRow) toEntry() logx.Entry {
	return logx.Entry{
		Time: r.Time, Level: r.Level, Category: r.Category, Message: r.Message,
		RequestID: r.RequestID, Method: r.Method, Path: r.Path, Status: r.Status,
		DurationMs: r.DurationMs, IP: r.IP, Fields: r.Fields, Error: r.Error, Trace: r.Trace,
	}
}

// LogDBStats summarizes persisted log rows for the UI.
type LogDBStats struct {
	Total      int            `json:"total"`
	ByLevel    map[string]int `json:"byLevel"`
	ByCategory map[string]int `json:"byCategory"`
	Error24h   int            `json:"error24h"`
	Requests24h int           `json:"requests24h"`
	AvgMs24h   int64          `json:"avgMs24h"`
}

// LogConfig loads the persisted logging configuration.
func (s *Store) LogConfig() LogConfig {
	s.mu.RLock()
	defer s.mu.RUnlock()
	cfg := defaultLogConfig()
	var raw string
	if err := s.db.QueryRow(`SELECT value FROM meta WHERE key = 'log_config'`).Scan(&raw); err == nil {
		var in LogConfig
		if json.Unmarshal([]byte(raw), &in) == nil {
			if in.Level != "" {
				cfg.Level = in.Level
			}
			cfg.Console = in.Console
			cfg.File = in.File
			if in.RetainDays > 0 {
				cfg.RetainDays = in.RetainDays
			}
			if in.MaxFileMB > 0 {
				cfg.MaxFileMB = in.MaxFileMB
			}
			if in.MaxRecords > 0 {
				cfg.MaxRecords = in.MaxRecords
			}
		}
	}
	return cfg
}

// SaveLogConfig persists and validates the logging configuration.
func (s *Store) SaveLogConfig(in LogConfig) (LogConfig, error) {
	cfg := defaultLogConfig()
	switch strings.ToLower(in.Level) {
	case "debug", "info", "warn", "error":
		cfg.Level = strings.ToLower(in.Level)
	}
	cfg.Console = in.Console
	cfg.File = in.File
	if in.RetainDays >= 1 && in.RetainDays <= 365 {
		cfg.RetainDays = in.RetainDays
	}
	if in.MaxFileMB >= 1 && in.MaxFileMB <= 500 {
		cfg.MaxFileMB = in.MaxFileMB
	}
	if in.MaxRecords >= 100 && in.MaxRecords <= 500000 {
		cfg.MaxRecords = in.MaxRecords
	}
	b, _ := json.Marshal(cfg)
	s.mu.Lock()
	defer s.mu.Unlock()
	_, err := s.db.Exec(`INSERT INTO meta(key, value) VALUES('log_config', ?) ON CONFLICT(key) DO UPDATE SET value=excluded.value`, string(b))
	return cfg, err
}

// InsertLog appends one structured entry into the SQLite log store.
func (s *Store) InsertLog(e logx.Entry) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	var fields string
	if len(e.Fields) > 0 {
		if b, err := json.Marshal(e.Fields); err == nil {
			fields = string(b)
		}
	}
	ts := e.Time
	if ts.IsZero() {
		ts = time.Now()
	}
	_, err := s.db.Exec(`INSERT INTO logs(time, level, category, message, request_id, method, path, status, duration_ms, ip, fields, error, trace)
VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		ts.UnixNano(), e.Level, e.Category, e.Message, e.RequestID, e.Method, e.Path, e.Status, e.DurationMs, e.IP, fields, e.Error, e.Trace)
	return err
}

// PruneLogs keeps the newest MaxRecords rows and rows no older than RetainDays.
func (s *Store) PruneLogs() error {
	cfg := s.LogConfig()
	cutoff := time.Now().Add(-time.Duration(cfg.RetainDays) * 24 * time.Hour).UnixNano()
	s.mu.Lock()
	defer s.mu.Unlock()
	if _, err := s.db.Exec(`DELETE FROM logs WHERE time < ?`, cutoff); err != nil {
		return err
	}
	_, err := s.db.Exec(`DELETE FROM logs WHERE id NOT IN (SELECT id FROM logs ORDER BY id DESC LIMIT ?)`, cfg.MaxRecords)
	return err
}

// DeleteLogs clears all persisted log rows.
func (s *Store) DeleteLogs() error {
	s.mu.Lock()
	defer s.mu.Unlock()
	_, err := s.db.Exec(`DELETE FROM logs`)
	return err
}

// QueryLogs performs filtered pagination over persisted log rows (newest first).
func (s *Store) QueryLogs(q LogQuery) ([]LogRow, int, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	where := []string{"1=1"}
	args := []any{}
	if q.Level != "" {
		where = append(where, "level = ?")
		args = append(args, strings.ToUpper(q.Level))
	}
	if q.Category != "" {
		where = append(where, "category = ?")
		args = append(args, q.Category)
	}
	if q.RequestID != "" {
		where = append(where, "request_id = ?")
		args = append(args, q.RequestID)
	}
	if !q.Since.IsZero() {
		where = append(where, "time >= ?")
		args = append(args, q.Since.UnixNano())
	}
	if strings.TrimSpace(q.Query) != "" {
		like := "%" + strings.TrimSpace(q.Query) + "%"
		where = append(where, "(message LIKE ? OR path LIKE ? OR fields LIKE ? OR error LIKE ? OR category LIKE ?)")
		args = append(args, like, like, like, like, like)
	}
	cond := strings.Join(where, " AND ")
	var total int
	if err := s.db.QueryRow(`SELECT COUNT(*) FROM logs WHERE `+cond, args...).Scan(&total); err != nil {
		return nil, 0, err
	}
	if q.Limit <= 0 || q.Limit > 500 {
		q.Limit = 100
	}
	if q.Offset < 0 {
		q.Offset = 0
	}
	rows, err := s.db.Query(`SELECT id, time, level, category, message, request_id, method, path, status, duration_ms, ip, fields, error, trace
FROM logs WHERE `+cond+` ORDER BY id DESC LIMIT ? OFFSET ?`, append(append([]any{}, args...), q.Limit, q.Offset)...)
	if err != nil {
		return nil, 0, err
	}
	defer rows.Close()
	out := []LogRow{}
	for rows.Next() {
		var r LogRow
		var ts int64
		var fields sql.NullString
		if err := rows.Scan(&r.ID, &ts, &r.Level, &r.Category, &r.Message, &r.RequestID, &r.Method, &r.Path,
			&r.Status, &r.DurationMs, &r.IP, &fields, &r.Error, &r.Trace); err != nil {
			return nil, 0, err
		}
		r.Time = time.Unix(0, ts)
		if fields.Valid && fields.String != "" {
			_ = json.Unmarshal([]byte(fields.String), &r.Fields)
		}
		out = append(out, r)
	}
	return out, total, rows.Err()
}

// LogStats summarizes severity, categories and recent health metrics.
func (s *Store) LogStats() (LogDBStats, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	st := LogDBStats{ByLevel: map[string]int{}, ByCategory: map[string]int{}}
	_ = s.db.QueryRow(`SELECT COUNT(*) FROM logs`).Scan(&st.Total)
	rows, err := s.db.Query(`SELECT level, COUNT(*) FROM logs GROUP BY level`)
	if err == nil {
		for rows.Next() {
			var lv string
			var n int
			if rows.Scan(&lv, &n) == nil {
				st.ByLevel[lv] = n
			}
		}
		rows.Close()
	}
	rows, err = s.db.Query(`SELECT category, COUNT(*) FROM logs GROUP BY category ORDER BY COUNT(*) DESC LIMIT 30`)
	if err == nil {
		for rows.Next() {
			var cat string
			var n int
			if rows.Scan(&cat, &n) == nil {
				st.ByCategory[cat] = n
			}
		}
		rows.Close()
	}
	cutoff := time.Now().Add(-24 * time.Hour).UnixNano()
	_ = s.db.QueryRow(`SELECT COUNT(*) FROM logs WHERE time >= ? AND level IN ('ERROR','FATAL')`, cutoff).Scan(&st.Error24h)
	var sum, cnt int64
	_ = s.db.QueryRow(`SELECT COALESCE(SUM(duration_ms),0), COUNT(*) FROM logs WHERE time >= ? AND category = 'http'`, cutoff).Scan(&sum, &cnt)
	st.Requests24h = int(cnt)
	if cnt > 0 {
		st.AvgMs24h = sum / cnt
	}
	return st, nil
}

// LogEntry is an alias for logx.Entry for callers persisting raw entries.
type LogEntry = logx.Entry

var _ = fmt.Sprint
