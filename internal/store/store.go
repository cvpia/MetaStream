package store

import (
	"crypto/rand"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"sync"
	"time"
)

// RandomHex returns n random bytes encoded as hex.
func RandomHex(n int) string {
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		return hex.EncodeToString([]byte(time.Now().Format("20060102150405.000000000")))
	}
	return hex.EncodeToString(b)
}

// Auth holds the local access password and session signing secret.
type Auth struct {
	PasswordHash string `json:"passwordHash,omitempty"`
	Salt         string `json:"salt,omitempty"`
	Secret       string `json:"secret,omitempty"`
}

// UI holds appearance preferences.
type UI struct {
	Theme   string `json:"theme"`   // dark | light | system
	Accent  string `json:"accent"`  // #rrggbb
	BgColor string `json:"bgColor"` // #rrggbb custom page background (empty = theme default)
	BgImage string `json:"bgImage"` // token of uploaded background image; non-empty enables liquid glass skin
}

// TMDB holds TMDB API + proxy configuration. All TMDB traffic goes through Proxy.
type TMDB struct {
	APIKey      string `json:"apiKey"`
	AccessToken string `json:"accessToken"`
	Proxy       string `json:"proxy"`
	APIBase     string `json:"apiBase"`
	ImageBase   string `json:"imageBase"`
	Language    string `json:"language"`
}

// Cue holds the Cue cloud search gateway configuration. The built-in primary
// and fallback mirrors are used when BaseURL is empty; Token is optional.
type Cue struct {
	BaseURL string `json:"baseUrl,omitempty"`
	Token   string `json:"token,omitempty"`
}

// PanSou holds the PanSou search API configuration. When BaseURL is empty the
// built-in public instance is used; Disabled turns PanSou search off entirely.
// Token is optional and used only when auth is enabled.
type PanSou struct {
	BaseURL  string `json:"baseUrl,omitempty"`
	Token    string `json:"token,omitempty"`
	Disabled bool   `json:"disabled,omitempty"`
}

// SeriesProgress tracks which episodes of a TV season have been saved from
// PanSou 115 shares, including incomplete / non-contiguous runs.
type SeriesProgress struct {
	TMDBID    int       `json:"tmdbId"`
	Season    int       `json:"season"`
	Title     string    `json:"title"`
	Total     int       `json:"total"`               // TMDB total episodes for the season
	Covered   []int     `json:"covered"`             // saved episode numbers
	ShareLink string    `json:"shareLink,omitempty"` // last known share for incremental backfill
	Password  string    `json:"password,omitempty"`
	UpdatedAt time.Time `json:"updatedAt"`
}

func (p SeriesProgress) Missing() []int {
	if p.Total <= 0 {
		return nil
	}
	has := make(map[int]bool, len(p.Covered))
	for _, n := range p.Covered {
		has[n] = true
	}
	var miss []int
	for n := 1; n <= p.Total; n++ {
		if !has[n] {
			miss = append(miss, n)
		}
	}
	return miss
}

// Account115 is the 115 account snapshot shown in settings. Phone numbers are
// deliberately never stored or exposed.
type Account115 struct {
	UserID      int64     `json:"userId,string"`
	UserName    string    `json:"userName"`
	Face        string    `json:"face"`
	VIP         int       `json:"vip"`
	Forever     bool      `json:"forever"`
	Expire      int64     `json:"expire"` // unix seconds
	SpaceTotal  int64     `json:"spaceTotal"`
	SpaceUse    int64     `json:"spaceUse"`
	SpaceRemain int64     `json:"spaceRemain"`
	UpdatedAt   time.Time `json:"updatedAt"`
}

// Pan115 stores the login credential.
type Pan115 struct {
	Cookie  string      `json:"cookie"`
	Account *Account115 `json:"account,omitempty"`
}

// GPU describes a detected graphics adapter.
type GPU struct {
	Name   string `json:"name"`
	Vendor string `json:"vendor"`
	Kind   string `json:"kind"` // 核显 | 独显
	VRAM   int64  `json:"vram"`
	Driver string `json:"driver,omitempty"`
}

// HWCache is the cached result of hardware acceleration detection.
type HWCache struct {
	CheckedAt     time.Time       `json:"checkedAt"`
	FFmpegPath    string          `json:"ffmpegPath"`
	FFmpegVersion string          `json:"ffmpegVersion"`
	FFmpegOK      bool            `json:"ffmpegOk"`
	GPUs          []GPU           `json:"gpus"`
	Encoders      map[string]bool `json:"encoders"` // nvenc,qsv,amf,videotoolbox,software(hevc too)
	EncodersHEVC  map[string]bool `json:"encodersHevc"`
	HWAccels      []string        `json:"hwaccels"`
	Recommended   string          `json:"recommended"`
	Message       string          `json:"message,omitempty"`
	Platform      string          `json:"platform,omitempty"`
	DRINodes      []string        `json:"driNodes,omitempty"`  // Linux /dev/dri/renderD* render nodes visible to the process
	QSVDevice     string          `json:"qsvDevice,omitempty"` // render node when QSV requires explicit VAAPI->QSV upload pipeline
	VAAPIDevice   string          `json:"vaapiDevice,omitempty"` // render node when the pure VAAPI encoder (h264_vaapi) is available
}

// Play holds playback / transcoding configuration.
type Play struct {
	FFmpeg    string `json:"ffmpeg"`
	FFprobe   string `json:"ffprobe"`
	Encoder   string `json:"encoder"` // auto|nvenc|qsv|amf|videotoolbox|software
	Quality   string `json:"quality"` // original|1080|720|480
	STRMDir   string `json:"strmDir"`
	CacheDir  string `json:"cacheDir"`
	PublicURL string `json:"publicUrl"`
	// DirectFallback controls whether a failed 302 direct playback may
	// automatically fall back to server remux/transcode. Default false so a
	// 302 failure never silently turns the NAS into a high-upload relay.
	DirectFallback bool     `json:"directFallback"`
	SubKey         string   `json:"subKey,omitempty"` // OpenSubtitles API key for online subtitle search
	HWCache        *HWCache `json:"hwCache,omitempty"`
}

// AutoPriority defines resource preference rules used by both the auto-plan
// scheduler and the resource drawer's "优先" badge.
type AutoPriority struct {
	Enabled       bool   `json:"enabled"`
	Resolution    string `json:"resolution"`    // any | 2160p | 1080p | 720p
	MinResolution string `json:"minResolution"` // any | 2160p | 1080p | 720p
	Format        string `json:"format"`        // any | mkv | mp4 | iso | ts
	Disc          string `json:"disc"`          // any | 原盘 | remux | web
	Audio         string `json:"audio"`         // any | atmos | truehd | dts-hd | dts | dd+ | ac3 | aac
	Kind          string `json:"kind"`          // any | 115 | magnet | ed2k | cloud
	Prefer115     bool   `json:"prefer115"`
}

// AutoPlanRule is one discovery-filter rule for automatic transfers.
type AutoPlanRule struct {
	ID        string `json:"id"`
	Name      string `json:"name"`
	Enabled   bool   `json:"enabled"`
	Source    string `json:"source"`    // tmdb | douban
	MediaType string `json:"mediaType"` // movie | tv
	Category  string `json:"category"`  // 热门/高分/正在热映/华语/欧美/日韩/动画/纪录/...
	Year      string `json:"year"`
	Genre     string `json:"genre"`
	Region    string `json:"region"`
	Rating    string `json:"rating"`
	Sort      string `json:"sort"` // popularity.desc 热度降序 等
	MaxItems  int    `json:"maxItems"`
	Kind      string `json:"kind"` // any | 115 | magnet | ed2k | cloud
}

// AutoPlan holds the scheduler settings discovered from the Discover page.
type AutoPlan struct {
	Enabled         bool           `json:"enabled"`
	IntervalSec     int            `json:"intervalSec"`     // seconds between two resource transfers
	ScanIntervalSec int            `json:"scanIntervalSec"` // seconds between two discovery scans
	MaxPerRun       int            `json:"maxPerRun"`       // max transfers per scan round
	OnlyMissing     bool           `json:"onlyMissing"`     // skip titles already in library
	DryRun          bool           `json:"dryRun"`          // log decisions without transferring
	Rules           []AutoPlanRule `json:"rules"`
	Priority        AutoPriority   `json:"priority"`
}

// Config is the persisted application configuration.
type Config struct {
	Listen   string `json:"listen"`
	Auth     Auth   `json:"auth"`
	UI       UI     `json:"ui"`
	TMDB     TMDB   `json:"tmdb"`
	Cue      Cue    `json:"cue"`
	PanSou   PanSou `json:"pansou"`
	Pan115   Pan115 `json:"pan115"`
	Play     Play   `json:"play"`
	Mount    string `json:"mount"` // root folder created in the user's 115 pan
	MountCID string `json:"mountCid,omitempty"`
	// CategoryMode: "moviepilot" (default, <Mount>/<一级>/<二级>/<片名>) or "flat".
	CategoryMode string   `json:"categoryMode,omitempty"`
	AutoPlan     AutoPlan `json:"autoPlan,omitempty"`
	Sieve        Sieve    `json:"sieve,omitempty"`
	Indexers     []Indexer `json:"indexers,omitempty"`
	Notify       Notify    `json:"notify,omitempty"`
	// SubCheckMinutes is the watch-subscription patrol interval (default 360).
	SubCheckMinutes int       `json:"subCheckMinutes,omitempty"`
	Trakt           TraktCfg  `json:"trakt,omitempty"`
	Update          UpdateCfg `json:"update,omitempty"`
}

// UpdateCfg controls the server-side GitHub release update check. Zero value
// means "enabled", so existing configs keep checking without migration.
type UpdateCfg struct {
	Disabled     bool   `json:"disabled,omitempty"`
	LastNotified string `json:"lastNotified,omitempty"` // latest tag already pushed via notify channels
}

// TraktCfg holds the Trakt.tv integration: an application's client id/secret
// plus the OAuth device tokens issued after the user authorises the device.
type TraktCfg struct {
	ClientID     string `json:"clientId,omitempty"`
	ClientSecret string `json:"clientSecret,omitempty"`
	AccessToken  string `json:"accessToken,omitempty"`
	RefreshToken string `json:"refreshToken,omitempty"`
	ExpiresAt    int64  `json:"expiresAt,omitempty"`
	Username     string `json:"username,omitempty"`
}

// Indexer is a Torznab endpoint (Prowlarr / Jackett / standalone) used as a
// public BT resource source.
type Indexer struct {
	ID      string `json:"id"`
	Name    string `json:"name"`
	BaseURL string `json:"baseUrl"`
	APIKey  string `json:"apiKey,omitempty"`
	Enabled bool   `json:"enabled"`
}

// Notify pushes events (115 login expiry, transfer results, auto-plan runs,
// account expiry) to a generic Webhook, Telegram or Server酱.
type Notify struct {
	Enabled       bool   `json:"enabled"`
	WebhookURL    string `json:"webhookUrl,omitempty"`
	TelegramToken string `json:"telegramToken,omitempty"`
	TelegramChat  string `json:"telegramChat,omitempty"`
	ServerChanKey string `json:"serverChanKey,omitempty"`
	BarkServer    string `json:"barkServer,omitempty"` // custom Bark server, default https://api.day.app
	BarkKey       string `json:"barkKey,omitempty"`    // Bark device key
	// Templates maps event → custom message template (first line = title,
	// remainder = body, {{var}} placeholders). Events without an entry use the
	// built-in defaults.
	Templates map[string]string `json:"templates,omitempty"`
}

// Sieve configures the content filter that keeps ads / trailers / tiny sample
// videos out of the 115 pan and the library.
type Sieve struct {
	Configured     bool     `json:"configured,omitempty"` // set once saved explicitly
	Enabled        bool     `json:"enabled"`
	Mode           string   `json:"mode,omitempty"`           // block (default) | mark (observe only)
	MovieMinMB     int      `json:"movieMinMB,omitempty"`     // movies below this size count as ads
	EpisodeMinMB   int      `json:"episodeMinMB,omitempty"`   // single episodes below this size count as ads
	MinDurationSec int      `json:"minDurationSec,omitempty"` // probed duration at/below this is ad-length
	Keywords       []string `json:"keywords,omitempty"`       // extra user block keywords
}

// LibItem is a transferred video file available for playback.
type LibItem struct {
	ID            string `json:"id"` // 115 fid
	PickCode      string `json:"pickCode"`
	FileName      string `json:"fileName"`
	Size          int64  `json:"size"`
	Title         string `json:"title"`
	MediaType     string `json:"mediaType"`
	TMDBID        int    `json:"tmdbId,omitempty"`
	Season        int    `json:"season,omitempty"`
	Episode       int    `json:"episode,omitempty"`
	SeriesTotal   int    `json:"seriesTotal,omitempty"`
	SeriesCovered []int  `json:"seriesCovered,omitempty"`
	Poster        string `json:"poster,omitempty"`
	Backdrop      string `json:"backdrop,omitempty"`
	ShareLink     string `json:"shareLink,omitempty"`
	ResourceID    int    `json:"resourceId,omitempty"`
	SourceName    string `json:"sourceName,omitempty"`
	CID           string `json:"cid,omitempty"`
	STRMPath      string `json:"strmPath,omitempty"`
	// MoviePilot-style classification fields (TMDB numeric IDs / ISO codes).
	GenreIDs         []int     `json:"genreIds,omitempty"`
	OriginCountry    []string  `json:"originCountry,omitempty"`
	OriginalLanguage string    `json:"originalLanguage,omitempty"`
	Category         string    `json:"category,omitempty"` // 二级分类名，如 华语电影 / 国产剧
	PanDir           string    `json:"panDir,omitempty"`   // 网盘目录，如 /MetaStream/电影/华语电影/xx
	AddedAt          time.Time `json:"addedAt"`
	LastPlayed       time.Time `json:"lastPlayed,omitempty"`
	PlayPos          float64   `json:"playPos,omitempty"`
	Duration         float64   `json:"duration,omitempty"`

	// Enriched TMDB metadata used by library classification/filtering.
	OriginalTitle string    `json:"originalTitle,omitempty"`
	Overview      string    `json:"overview,omitempty"`
	ReleaseDate   string    `json:"releaseDate,omitempty"`
	Year          int       `json:"year,omitempty"`
	Runtime       int       `json:"runtime,omitempty"`
	Genres        []string  `json:"genres,omitempty"`
	Countries     []string  `json:"countries,omitempty"`
	Vote          float64   `json:"vote,omitempty"`
	VoteCount     int       `json:"voteCount,omitempty"`
	Popularity    float64   `json:"popularity,omitempty"`
	MetaAt        time.Time `json:"metaAt,omitempty"`
}

// Data is everything persisted to disk.
type Data struct {
	Config  Config    `json:"config"`
	Library []LibItem `json:"library"`
}

func defaultConfig() Config {
	return Config{
		Listen: ":8080",
		UI:     UI{Theme: "dark", Accent: "#00c8a0"},
		TMDB: TMDB{
			APIBase:   "https://api.themoviedb.org/3",
			ImageBase: "https://image.tmdb.org/t/p",
			Language:  "zh-CN",
		},
		Cue:    Cue{},
		PanSou: PanSou{},
		Play: Play{
			Encoder:  "auto",
			Quality:  "1080",
			STRMDir:  "./data/strm",
			CacheDir: "./data/cache",
		},
		Mount:        "MetaStream",
		CategoryMode: "moviepilot",
		SubCheckMinutes: 360,
		Sieve: Sieve{
			Enabled: true, Mode: "block", MovieMinMB: 300, EpisodeMinMB: 60, MinDurationSec: 60,
		},
		AutoPlan: AutoPlan{
			IntervalSec: 60, ScanIntervalSec: 600, MaxPerRun: 3, OnlyMissing: true,
			Priority: AutoPriority{
				Enabled: true, Resolution: "2160p", MinResolution: "any",
				Format: "any", Disc: "any", Audio: "any", Kind: "any", Prefer115: true,
			},
		},
	}
}

// Store is a SQLite-backed store safe for concurrent use. In-memory Data is
// kept as the read snapshot and flushed transactionally on each Update.
type Store struct {
	mu      sync.RWMutex
	path    string // legacy config.json path (used for one-time migration)
	dbPath  string
	db      *sql.DB
	data    Data
	rowHash map[string]string
	// dirty restricts rows that must be re-serialized on the next saveLocked;
	// nil means full verification (used by the generic Update path).
	dirty map[string]struct{}
	// revision increments on every library / config mutation so read-heavy
	// callers (library card cache, play lookup) can avoid deep-copying the
	// whole Data on every request.
	revision uint64
}

func (s *Store) fillDefaults() {
	d := defaultConfig()
	c := &s.data.Config
	if c.Listen == "" {
		c.Listen = d.Listen
	}
	if c.Auth.Secret == "" {
		c.Auth.Secret = RandomHex(32)
	}
	if c.Auth.Salt == "" {
		c.Auth.Salt = RandomHex(16)
	}
	if c.UI.Theme == "" {
		c.UI.Theme = d.UI.Theme
	}
	if c.UI.Accent == "" {
		c.UI.Accent = d.UI.Accent
	}
	if c.TMDB.APIBase == "" {
		c.TMDB.APIBase = d.TMDB.APIBase
	}
	if c.TMDB.ImageBase == "" {
		c.TMDB.ImageBase = d.TMDB.ImageBase
	}
	if c.TMDB.Language == "" {
		c.TMDB.Language = d.TMDB.Language
	}
	if c.Play.Encoder == "" {
		c.Play.Encoder = d.Play.Encoder
	}
	if c.Play.Quality == "" {
		c.Play.Quality = d.Play.Quality
	}
	if c.Play.STRMDir == "" {
		c.Play.STRMDir = d.Play.STRMDir
	}
	if c.Play.CacheDir == "" {
		c.Play.CacheDir = d.Play.CacheDir
	}
	if c.Mount == "" {
		c.Mount = d.Mount
	}
	if c.CategoryMode == "" {
		c.CategoryMode = d.CategoryMode
	}
	if c.AutoPlan.IntervalSec <= 0 {
		c.AutoPlan.IntervalSec = d.AutoPlan.IntervalSec
	}
	if c.AutoPlan.ScanIntervalSec <= 0 {
		c.AutoPlan.ScanIntervalSec = d.AutoPlan.ScanIntervalSec
	}
	if c.AutoPlan.MaxPerRun <= 0 {
		c.AutoPlan.MaxPerRun = d.AutoPlan.MaxPerRun
	}
	if c.AutoPlan.Rules == nil {
		c.AutoPlan.Rules = []AutoPlanRule{}
	}
	if !c.Sieve.Configured {
		// Legacy configs saved before the sieve existed start protected.
		c.Sieve.Enabled, c.Sieve.Mode = true, "block"
		c.Sieve.MovieMinMB, c.Sieve.EpisodeMinMB, c.Sieve.MinDurationSec = 300, 60, 60
	}
	if c.Sieve.Mode != "mark" && c.Sieve.Mode != "block" {
		c.Sieve.Mode = "block"
	}
	if c.Sieve.MovieMinMB <= 0 {
		c.Sieve.MovieMinMB = 300
	}
	if c.Sieve.EpisodeMinMB <= 0 {
		c.Sieve.EpisodeMinMB = 60
	}
	if c.Sieve.MinDurationSec <= 0 {
		c.Sieve.MinDurationSec = 60
	}
	if c.AutoPlan.Priority == (AutoPriority{}) && d.AutoPlan.Priority != (AutoPriority{}) {
		c.AutoPlan.Priority = d.AutoPlan.Priority
	}
	if s.data.Library == nil {
		s.data.Library = []LibItem{}
	}
}

// Snapshot returns a deep copy of the current data.
func (s *Store) Snapshot() Data {
	s.mu.RLock()
	defer s.mu.RUnlock()
	b, _ := json.Marshal(s.data)
	var out Data
	_ = json.Unmarshal(b, &out)
	if out.Library == nil {
		out.Library = []LibItem{}
	}
	return out
}

// ConfigSnapshot returns a deep copy of Config alone, avoiding a full library
// marshal/unmarshal for read-heavy configuration lookups.
func (s *Store) ConfigSnapshot() Config {
	s.mu.RLock()
	defer s.mu.RUnlock()
	b, _ := json.Marshal(s.data.Config)
	var out Config
	_ = json.Unmarshal(b, &out)
	return out
}

// Revision returns a monotonically increasing counter that changes whenever
// persisted data is mutated.
// LibraryShallow returns a shallow copy of the library slice. Callers may
// overwrite scalar fields on the copies; do not mutate nested slices.
func (s *Store) LibraryShallow() []LibItem {
	s.mu.RLock()
	defer s.mu.RUnlock()
	out := make([]LibItem, len(s.data.Library))
	copy(out, s.data.Library)
	return out
}

func (s *Store) Revision() uint64 {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.revision
}

// GetLibItem returns a copy of one library item without deep-copying the whole
// library. The second result is false when the item does not exist.
func (s *Store) GetLibItem(id string) (LibItem, bool) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	for i := range s.data.Library {
		if s.data.Library[i].ID == id {
			return cloneLibItem(s.data.Library[i]), true
		}
	}
	return LibItem{}, false
}

func cloneLibItem(it LibItem) LibItem {
	if len(it.SeriesCovered) > 0 {
		it.SeriesCovered = append([]int(nil), it.SeriesCovered...)
	}
	if len(it.GenreIDs) > 0 {
		it.GenreIDs = append([]int(nil), it.GenreIDs...)
	}
	if len(it.OriginCountry) > 0 {
		it.OriginCountry = append([]string(nil), it.OriginCountry...)
	}
	if len(it.Genres) > 0 {
		it.Genres = append([]string(nil), it.Genres...)
	}
	if len(it.Countries) > 0 {
		it.Countries = append([]string(nil), it.Countries...)
	}
	return it
}

// Update mutates data under a write lock and persists it.
func (s *Store) Update(fn func(d *Data)) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	fn(&s.data)
	s.revision++
	s.fillDefaultsLocked()
	s.dirty = nil
	return s.saveLocked()
}

func (s *Store) fillDefaultsLocked() {
	saved := s.data.Config
	tmp := &Store{data: Data{Config: saved}}
	tmp.fillDefaults()
	// fillDefaults on tmp normalizes defaults while preserving values.
	s.data.Config = tmp.data.Config
}

// UpsertLibrary inserts or updates items keyed by ID.
func (s *Store) UpsertLibrary(items ...LibItem) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	idx := make(map[string]int, len(s.data.Library))
	for i := range s.data.Library {
		idx[s.data.Library[i].ID] = i
	}
	dirty := make(map[string]struct{}, len(items))
	added := make([]LibItem, 0, len(items))
	addedIdx := map[string]int{}
	for _, it := range items {
		if it.ID == "" {
			continue
		}
		if i, ok := idx[it.ID]; ok {
			// preserve play history fields
			it.LastPlayed = s.data.Library[i].LastPlayed
			it.PlayPos = s.data.Library[i].PlayPos
			it.Duration = s.data.Library[i].Duration
			s.data.Library[i] = it
			dirty[it.ID] = struct{}{}
			continue
		}
		if i, ok := addedIdx[it.ID]; ok {
			added[i] = it
			dirty[it.ID] = struct{}{}
			continue
		}
		addedIdx[it.ID] = len(added)
		added = append(added, it)
		dirty[it.ID] = struct{}{}
	}
	if len(added) > 0 {
		// Match the original prepend-one-by-one ordering in reverse.
		for i, j := 0, len(added)-1; i < j; i, j = i+1, j-1 {
			added[i], added[j] = added[j], added[i]
		}
		s.data.Library = append(added, s.data.Library...)
	}
	s.revision++
	s.fillDefaultsLocked()
	s.dirty = dirty
	return s.saveLocked()
}

// UpdateItem mutates one library item.
func (s *Store) UpdateItem(id string, fn func(*LibItem)) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	for i := range s.data.Library {
		if s.data.Library[i].ID == id {
			fn(&s.data.Library[i])
			break
		}
	}
	s.revision++
	s.fillDefaultsLocked()
	s.dirty = map[string]struct{}{id: {}}
	return s.saveLocked()
}

// RemoveItem deletes a library item.
func (s *Store) RemoveItem(id string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := s.data.Library[:0]
	for _, it := range s.data.Library {
		if it.ID != id {
			out = append(out, it)
		}
	}
	s.data.Library = out
	s.revision++
	s.fillDefaultsLocked()
	s.dirty = map[string]struct{}{id: {}}
	if err := s.saveLocked(); err != nil {
		return err
	}
	// Drop per-user playback/favorite rows of the removed item.
	_, _ = s.db.Exec(`DELETE FROM user_media WHERE lib_id = ?`, id)
	return nil
}

// Save persists current data.
func (s *Store) Save() error {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.saveLocked()
}

// Close closes the underlying SQLite database.
func (s *Store) Close() error {
	if s == nil {
		return nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.db != nil {
		return s.db.Close()
	}
	return nil
}

// DBPath returns the SQLite database file path.
func (s *Store) DBPath() string { return s.dbPath }
