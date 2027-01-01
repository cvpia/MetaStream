package server

import (
	"bytes"
	"compress/gzip"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"io/fs"
	"mime"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"meta/internal/logx"
	"meta/internal/media"
	"meta/internal/pan115"
	"meta/internal/store"
	"meta/web"
)

// Server wires all HTTP handlers.
type Server struct {
	st  *store.Store
	mux *http.ServeMux
	// pan115Factory overrides 115 client construction in tests.
	pan115Factory func(cookie string) *pan115.Client
	qrMu          sync.Mutex
	qr            map[string]*pan115.QRSession

	qrLoginMu sync.Mutex
	qrLogins  map[string]*qrLoginSession

	probeMu       sync.Mutex
	probes        map[string]*probeEntry
	probing       map[string]chan struct{}
	downMu        sync.Mutex
	downs         map[string]map[string]*downEntry // item ID -> client User-Agent -> cached URL
	rawPathMu     sync.Mutex
	rawPaths      map[string]rawPathEntry // 115 pan path -> pickCode (for library-free STRM)
	downFetchMu   sync.Mutex              // serializes proapi downurl calls to avoid burst bad tokens
	lastDownFetch time.Time
	hwMu          sync.Mutex
	isoMu         sync.Mutex
	isos          map[string]*isoJob
	isoPlanMu     sync.Mutex
	isoPlans      map[string]*isoPlanCache
	isoRawMu      sync.Mutex
	isoRaws       map[string]*isoRawEntry
	isoRawOpen    map[string]*isoRawCall
	isoMountMu    sync.Mutex
	isoMounts     map[string]*isoMount
	hwRunning     bool

	metaMu      sync.Mutex
	metaRunning bool

	findMu       sync.Mutex
	finds        map[string]*findCacheEntry
	lastFind     time.Time
	resMu        sync.Mutex
	resMeta      map[int]*resCacheMeta
	lastAccess   time.Time
	accessFlight map[int]*resFlight

	offlineMu       sync.Mutex
	offlineJobs     map[string]time.Time
	offlineRunMu    sync.Mutex
	offlineFailSeen map[int64]int
	offlineCIDs     map[int64]string
	offlineStable   map[int64]offlineStability

	subMu    sync.Mutex
	subCache map[string]*subCacheEntry
	lastSub  time.Time

	logger *logx.Logger

	// authMu guards pan115AuthExpiredAt: set when 115 rejects the stored cookie
	// (errno 99 / 请重新登录) so bootstrap and playback can clearly prompt for a
	// fresh QR login instead of misreporting a 302 / codec failure. Cleared on
	// any successful downurl/account call or when a new cookie is saved.
	authMu               sync.Mutex
	pan115AuthExpiredAt  time.Time
	// pan115AuthNotifiedAt is the last time an expiry notification was sent;
	// guarded by authMu. Expiry notifications re-fire at most once a day.
	pan115AuthNotifiedAt time.Time
	// downURLFetch overrides the 115 downurl call in tests.
	downURLFetch func(ctx context.Context, cookie, pickCode, userAgent string) (*pan115.DownloadInfo, error)

	autoMu         sync.Mutex
	autoRunning    bool
	autoCancel     context.CancelFunc
	autoLastAction time.Time
	autoStatus     AutoPlanStatus
	// Dead resources / share codes remembered so auto-plan stops re-picking them.
	autoBadRes   map[int]time.Time
	autoBadShare map[string]time.Time

	// streamSem bounds concurrent ffmpeg processes so a few 4K transcodes
	// cannot saturate the NAS and starve every other API.
	streamSem chan struct{}

	// libCards caches buildLibraryCards keyed by store revision.
	libCardsMu  sync.Mutex
	libCardsRev uint64
	libCardsOK  bool
	libCardsVal []libCard
	// Per-account card cache (progress / favorites overlaid) and write counters.
	userCards   map[string]userCardsEntry
	userProgRev map[string]uint64
	// expiryNotified remembers the last day an account expiry alert was sent.
	expiryNotified map[string]string

	// image proxy cache (memory LRU + disk + singleflight).
	imgMu     sync.Mutex
	imgMem    map[string]*imgMemEntry
	imgFlight map[string]*imgFlightCall
	imgBytes  int64
	imgDir    string

	// GitHub release update check cache (see update.go).
	updMu      sync.Mutex
	updInfo    UpdateInfo
	updChecked time.Time
	updRunning bool
}

type probeEntry struct {
	probe   *media.ProbeInfo
	at      time.Time
	mode    string
	reason  string
	itemKey string
}

type downEntry struct {
	url       string
	expiresAt time.Time
}

// New builds the server.
func New(st *store.Store) *Server {
	s := &Server{
		st:              st,
		mux:             http.NewServeMux(),
		qr:              map[string]*pan115.QRSession{},
		qrLogins:        map[string]*qrLoginSession{},
		probes:          map[string]*probeEntry{},
		probing:         map[string]chan struct{}{},
		downs:           map[string]map[string]*downEntry{},
		rawPaths:        map[string]rawPathEntry{},
		isos:            map[string]*isoJob{},
		isoPlans:        map[string]*isoPlanCache{},
		isoMounts:       map[string]*isoMount{},
		finds:           map[string]*findCacheEntry{},
		resMeta:         map[int]*resCacheMeta{},
		accessFlight:    map[int]*resFlight{},
		offlineJobs:     map[string]time.Time{},
		offlineFailSeen: map[int64]int{},
		offlineCIDs:     map[int64]string{},
		offlineStable:   map[int64]offlineStability{},
		subCache:        map[string]*subCacheEntry{},
		streamSem:       make(chan struct{}, 2),
		imgMem:          map[string]*imgMemEntry{},
		imgFlight:       map[string]*imgFlightCall{},
		userCards:       map[string]userCardsEntry{},
		userProgRev:     map[string]uint64{},
		expiryNotified:  map[string]string{},
	}
	s.initLogger()
	s.ensureAdminAccount()
	s.migrateLegacyProgress()
	// 旧版本在没有资源满足硬性优先条件时会整部跳过（7 天冷却）；现在改为
	// 放宽硬性条件继续转存，启动时清掉这类旧记录让影片立即重新参与扫描。
	if n, err := st.PurgeAutoPlanSeenByReason(autoLegacyNoPrioReason); err == nil && n > 0 {
		s.log().Info("autoplan", "已清除旧的优先条件跳过记录，下次扫描将放宽条件重新尝试", map[string]any{"cleared": n})
	}
	s.routes()
	// Warm up hardware detection in the background.
	go func() {
		time.Sleep(300 * time.Millisecond)
		s.ensureHW(false)
	}()
	s.loadProbeCache()
	// Merge metadata of existing multi-version movie files on startup.
	if groups, versions, enriched := s.mergeExistingMovieVersions(); groups > 0 {
		s.log().Info("library", "存量电影多版本已合并", map[string]any{"groups": groups, "versions": versions, "enriched": enriched})
	}
	go s.offlineReconcilerLoop()
	go s.autoPlanLoop()
	go s.isoCacheLoop()
	go s.cacheJanitorLoop()
	go s.requestLoop()
	go s.subscriptionLoop()
	go s.updateLoop()
	return s
}

// Handler returns the root handler.
func (s *Server) Handler() http.Handler {
	return s.requestLogger(s.authMiddleware(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("X-Content-Type-Options", "nosniff")
		w.Header().Set("X-Frame-Options", "SAMEORIGIN")
		w.Header().Set("Referrer-Policy", "strict-origin-when-cross-origin")
		// CORS is restricted to the same host (plus an optional MS_CORS_ORIGINS
		// allowlist) instead of reflecting every origin for authenticated APIs.
		if origin := r.Header.Get("Origin"); origin != "" && corsAllowedOrigin(origin, r.Host) {
			w.Header().Set("Access-Control-Allow-Origin", origin)
			w.Header().Add("Vary", "Origin")
			w.Header().Set("Access-Control-Allow-Credentials", "true")
			w.Header().Set("Access-Control-Allow-Headers", "Content-Type,Range")
			w.Header().Set("Access-Control-Expose-Headers", "Content-Length,Content-Range,Accept-Ranges")
			w.Header().Set("Access-Control-Allow-Methods", "GET,POST,PUT,PATCH,DELETE,OPTIONS")
		}
		if r.Method == http.MethodOptions {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		s.mux.ServeHTTP(w, r)
	})))
}

func corsAllowedOrigin(origin, reqHost string) bool {
	u, err := url.Parse(origin)
	if err != nil || u.Host == "" || (u.Scheme != "http" && u.Scheme != "https") {
		return false
	}
	if strings.EqualFold(u.Host, reqHost) {
		return true
	}
	origin = strings.TrimRight(origin, "/")
	for _, item := range strings.Split(os.Getenv("MS_CORS_ORIGINS"), ",") {
		if item = strings.TrimRight(strings.TrimSpace(item), "/"); item != "" && strings.EqualFold(item, origin) {
			return true
		}
	}
	return false
}

// libraryCards returns the grouped library cards, rebuilding them only when
// the store revision changed (avoiding a full Snapshot + rebuild per page).
func (s *Server) libraryCards() []libCard {
	rev := s.st.Revision()
	s.libCardsMu.Lock()
	if s.libCardsOK && s.libCardsRev == rev {
		cards := s.libCardsVal
		s.libCardsMu.Unlock()
		return cards
	}
	s.libCardsMu.Unlock()
	snap := s.st.Snapshot()
	cards := buildLibraryCards(snap.Library)
	s.libCardsMu.Lock()
	s.libCardsVal = cards
	s.libCardsRev = rev
	s.libCardsOK = true
	s.libCardsMu.Unlock()
	return cards
}

func (s *Server) routes() {
	s.mux.HandleFunc("GET /api/auth/status", s.handleAuthStatus)
	s.mux.HandleFunc("POST /api/auth/setup", s.handleAuthSetup)
	s.mux.HandleFunc("POST /api/auth/login", s.handleAuthLogin)
	s.mux.HandleFunc("POST /api/auth/logout", s.handleAuthLogout)
	s.mux.HandleFunc("POST /api/auth/password", s.handleAuthPassword)
	s.mux.HandleFunc("POST /api/auth/prefs", s.handleAuthPrefs)
	s.mux.HandleFunc("POST /api/auth/qr/start", s.handleQRLoginStart)
	s.mux.HandleFunc("GET /api/auth/qr/status", s.handleQRLoginStatus)
	s.mux.HandleFunc("POST /api/auth/qr/approve", s.handleQRLoginApprove)
	s.mux.HandleFunc("POST /api/auth/qr/claim", s.handleQRLoginClaim)

	s.mux.HandleFunc("GET /api/accounts", s.handleAccountsList)
	s.mux.HandleFunc("POST /api/accounts", s.handleAccountCreate)
	s.mux.HandleFunc("PATCH /api/accounts/{id}", s.handleAccountUpdate)
	s.mux.HandleFunc("DELETE /api/accounts/{id}", s.handleAccountDelete)

	s.mux.HandleFunc("GET /api/bootstrap", s.handleBootstrap)
	s.mux.HandleFunc("GET /api/meta", s.handleMeta)
	s.mux.HandleFunc("POST /api/settings/ui", s.handleSaveUI)
	s.mux.HandleFunc("POST /api/settings/ui/background", s.handleUIBackgroundUpload)
	s.mux.HandleFunc("DELETE /api/settings/ui/background", s.handleUIBackgroundDelete)
	s.mux.HandleFunc("GET /api/ui/background", s.handleUIBackground)
	s.mux.HandleFunc("POST /api/settings/tmdb", s.handleSaveTMDB)
	s.mux.HandleFunc("POST /api/settings/cue", s.handleSaveCue)
	s.mux.HandleFunc("POST /api/settings/pansou", s.handleSavePanSou)
	s.mux.HandleFunc("POST /api/settings/pansou/test", s.handleTestPanSou)
	s.mux.HandleFunc("POST /api/settings/play", s.handleSavePlay)
	s.mux.HandleFunc("POST /api/settings/library", s.handleSaveLibraryConfig)
	s.mux.HandleFunc("POST /api/settings/sieve", s.handleSaveSieve)
	s.mux.HandleFunc("POST /api/settings/notify", s.handleSaveNotify)
	s.mux.HandleFunc("POST /api/settings/notify/test", s.handleNotifyTest)

	// Torznab indexers (Prowlarr / Jackett / standalone BT trackers).
	s.mux.HandleFunc("GET /api/indexers", s.handleIndexersList)
	s.mux.HandleFunc("POST /api/indexers", s.handleIndexerSave)
	s.mux.HandleFunc("POST /api/indexers/test", s.handleIndexerTest)
	s.mux.HandleFunc("DELETE /api/indexers/{id}", s.handleIndexerDelete)

	// 求片 (requests) and 追更订阅 (Sonarr/Radarr-style subscriptions).
	s.mux.HandleFunc("GET /api/requests", s.handleRequestsList)
	s.mux.HandleFunc("POST /api/requests", s.handleRequestCreate)
	s.mux.HandleFunc("DELETE /api/requests/{id}", s.handleRequestDelete)
	s.mux.HandleFunc("GET /api/subscriptions", s.handleSubscriptionsList)
	s.mux.HandleFunc("POST /api/subscriptions", s.handleSubscriptionCreate)
	s.mux.HandleFunc("DELETE /api/subscriptions/{id}", s.handleSubscriptionDelete)
	s.mux.HandleFunc("POST /api/subscriptions/check", s.handleSubscriptionCheck)
	s.mux.HandleFunc("POST /api/settings/subscription", s.handleSubscriptionInterval)

	// 观看历史与统计
	s.mux.HandleFunc("GET /api/history", s.handleWatchHistory)
	s.mux.HandleFunc("DELETE /api/history", s.handleWatchClear)
	s.mux.HandleFunc("DELETE /api/history/{id}", s.handleWatchDelete)
	s.mux.HandleFunc("GET /api/stats", s.handleWatchStats)

	// 一键备份 / 恢复
	s.mux.HandleFunc("GET /api/backup/export", s.handleBackupExport)
	s.mux.HandleFunc("POST /api/backup/import", s.handleBackupImport)

	// Trakt.tv 观看记录同步
	s.mux.HandleFunc("GET /api/trakt/status", s.handleTraktStatus)
	s.mux.HandleFunc("POST /api/trakt/config", s.handleTraktConfig)
	s.mux.HandleFunc("POST /api/trakt/device/start", s.handleTraktDeviceStart)
	s.mux.HandleFunc("POST /api/trakt/device/poll", s.handleTraktDevicePoll)
	s.mux.HandleFunc("POST /api/trakt/sync", s.handleTraktSync)
	s.mux.HandleFunc("POST /api/trakt/disconnect", s.handleTraktDisconnect)
	s.mux.HandleFunc("GET /api/about", s.handleAbout)
	s.mux.HandleFunc("GET /api/update", s.handleUpdateInfo)
	s.mux.HandleFunc("POST /api/update/check", s.handleUpdateCheck)
	s.mux.HandleFunc("POST /api/settings/update", s.handleSaveUpdateSettings)
	s.mux.HandleFunc("GET /api/transfers", s.handleTransfersList)
	s.mux.HandleFunc("GET /api/autoplan", s.handleAutoPlanGet)
	s.mux.HandleFunc("GET /api/autoplan/progress", s.handleAutoPlanProgress)
	s.mux.HandleFunc("POST /api/autoplan", s.handleAutoPlanSave)
	s.mux.HandleFunc("POST /api/autoplan/rules", s.handleAutoPlanAddRule)
	s.mux.HandleFunc("POST /api/autoplan/run", s.handleAutoPlanRun)
	s.mux.HandleFunc("POST /api/autoplan/stop", s.handleAutoPlanStop)
	s.mux.HandleFunc("POST /api/autoplan/seen/clear", s.handleAutoPlanClearSeen)
	s.mux.HandleFunc("GET /api/logs", s.handleLogsQuery)
	s.mux.HandleFunc("GET /api/logs/stats", s.handleLogsStats)
	s.mux.HandleFunc("GET /api/logs/config", s.handleLogsConfig)
	s.mux.HandleFunc("POST /api/logs/config", s.handleLogsConfig)
	s.mux.HandleFunc("DELETE /api/logs", s.handleLogsDelete)
	s.mux.HandleFunc("GET /api/logs/export", s.handleLogsExport)
	s.mux.HandleFunc("POST /api/logs/rotate", s.handleLogsRotate)
	s.mux.HandleFunc("POST /api/settings/pan115", s.handleSavePanCookie)
	s.mux.HandleFunc("POST /api/tmdb/ping", s.handleTMDBPing)
	s.mux.HandleFunc("GET /api/hwaccel", s.handleHW)
	s.mux.HandleFunc("POST /api/hwaccel/refresh", s.handleHWRefresh)

	s.mux.HandleFunc("GET /api/115/qrcode/channels", s.handleQRChannels)
	s.mux.HandleFunc("POST /api/115/qrcode/start", s.handleQRStart)
	s.mux.HandleFunc("GET /api/115/qrcode/image", s.handleQRImage)
	s.mux.HandleFunc("GET /api/115/qrcode/status", s.handleQRStatus)
	s.mux.HandleFunc("GET /api/115/account", s.handleAccount)
	s.mux.HandleFunc("POST /api/115/logout", s.handleLogout)

	s.mux.HandleFunc("GET /api/discover", s.handleDiscover)
	s.mux.HandleFunc("GET /api/detail", s.handleDetail)
	s.mux.HandleFunc("GET /api/search", s.handleSearch)
	s.mux.HandleFunc("GET /api/img", s.handleImage)

	s.mux.HandleFunc("POST /api/resources/find", s.handleFindResources)
	s.mux.HandleFunc("POST /api/resources/link", s.handleResourceLink)
	s.mux.HandleFunc("POST /api/transfer", s.handleTransfer)
	s.mux.HandleFunc("POST /api/offline/push", s.handleOfflinePush)

	s.mux.HandleFunc("GET /api/play/{id}/subtitles/search", s.handleSubSearch)
	s.mux.HandleFunc("GET /api/play/{id}/subtitles", s.handleSubTracks)
	s.mux.HandleFunc("GET /api/play/{id}/subtitles/{sidx}/vtt", s.handleSubExtract)
	s.mux.HandleFunc("POST /api/subtitles/download", s.handleSubDownload)
	s.mux.HandleFunc("POST /api/subtitles/fetch-url", s.handleSubFetchURL)
	s.mux.HandleFunc("POST /api/subtitle/config", s.handleSaveSubConfig)

	s.mux.HandleFunc("GET /api/library", s.handleLibrary)
	s.mux.HandleFunc("GET /api/library/status", s.handleLibraryStatus)
	s.mux.HandleFunc("POST /api/library/delete", s.handleLibraryDeleteBatch)
	s.mux.HandleFunc("DELETE /api/library/{id}", s.handleLibraryDelete)
	s.mux.HandleFunc("POST /api/library/{id}/progress", s.handleProgress)
	s.mux.HandleFunc("POST /api/library/{id}/favorite", s.handleFavorite)
	s.mux.HandleFunc("GET /api/library/continue", s.handleContinue)
	s.mux.HandleFunc("POST /api/library/{id}/strm", s.handleMakeSTRM)
	s.mux.HandleFunc("POST /api/library/organize-strm", s.handleOrganizeSTRM)
	s.mux.HandleFunc("POST /api/library/merge-versions", s.handleMergeVersions)
	s.mux.HandleFunc("GET /api/library/{id}/versions", s.handleLibraryVersions)

	s.mux.HandleFunc("GET /api/play/raw/direct", s.handlePlayRawDirect)
	s.mux.HandleFunc("GET /api/play/{id}/info", s.handlePlayInfo)
	s.mux.HandleFunc("GET /api/play/{id}/direct", s.handlePlayDirect)
	s.mux.HandleFunc("GET /api/play/{id}/iso/plan", s.handleISOClientPlan)
	s.mux.HandleFunc("GET /api/play/{id}/iso/raw", s.handleISORawStream)
	s.mux.HandleFunc("GET /api/play/{id}/proxy", s.handlePlayProxy)
	s.mux.HandleFunc("GET /api/play/{id}/stream", s.handlePlayStream)
	s.mux.HandleFunc("GET /api/play/{id}/frame", s.handlePlayFrame)
	s.mux.HandleFunc("POST /api/play/{id}/iso/cancel", s.handleISOCancel)
	// ffmpeg 读取 ISO 内主视频流的本机虚拟地址（一次性 token，不走登录态）
	s.mux.HandleFunc("GET /iso-virtual/{token}", s.handleISOVirtual)
	s.mux.HandleFunc("HEAD /iso-virtual/{token}", s.handleISOVirtual)

	// Static SPA
	sub, err := fs.Sub(web.Files, ".")
	if err != nil {
		panic(err)
	}
	fileServer := http.FileServer(http.FS(sub))
	s.mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		if strings.HasPrefix(r.URL.Path, "/api/") {
			writeErr(w, http.StatusNotFound, "接口不存在")
			return
		}
		p := strings.TrimPrefix(r.URL.Path, "/")
		if p == "" {
			p = "index.html"
		}
		if f, err := sub.Open(p); err == nil {
			_ = f.Close()
			switch strings.ToLower(filepath.Ext(p)) {
			case ".html", ".js", ".css", ".svg":
				serveStaticAsset(w, r, sub, p)
			default:
				fileServer.ServeHTTP(w, r)
			}
			return
		}
		// SPA fallback
		index, _ := fs.ReadFile(sub, "index.html")
		index = injectAssetVersion(index)
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Header().Set("Cache-Control", "no-cache")
		_, _ = w.Write(index)
	})
}

type staticAsset struct {
	etag string
	ct   string
	raw  []byte
	gz   []byte
}

var staticAssetCache sync.Map // path -> *staticAsset

var assetRefRe = regexp.MustCompile(`((?:src|href)=")/([A-Za-z0-9_.-]+\.(?:js|css))"`)

// injectAssetVersion appends ?v=<Version> to local script/stylesheet URLs in
// index.html so a new build is fetched immediately even if a browser cached
// the previous file under the same path.
func injectAssetVersion(b []byte) []byte {
	return assetRefRe.ReplaceAll(b, []byte("${1}/${2}?v="+Version+`"`))
}

// serveStaticAsset serves embedded text assets with a content ETag and
// precompressed gzip. Assets are revalidated on every load (ETag 304 keeps it
// cheap) so frontend fixes take effect on a normal refresh, not a hard reload.
func serveStaticAsset(w http.ResponseWriter, r *http.Request, sub fs.FS, p string) {
	v, ok := staticAssetCache.Load(p)
	if !ok {
		b, err := fs.ReadFile(sub, p)
		if err != nil {
			writeErr(w, http.StatusNotFound, "文件不存在")
			return
		}
		if p == "index.html" {
			b = injectAssetVersion(b)
		}
		sum := sha256.Sum256(b)
		a := &staticAsset{etag: `"` + hex.EncodeToString(sum[:8]) + `"`, ct: mime.TypeByExtension(filepath.Ext(p)), raw: b}
		if a.ct == "" {
			a.ct = "application/octet-stream"
		}
		var buf bytes.Buffer
		gz := gzip.NewWriter(&buf)
		_, _ = gz.Write(b)
		_ = gz.Close()
		a.gz = buf.Bytes()
		v, _ = staticAssetCache.LoadOrStore(p, a)
	}
	a := v.(*staticAsset)
	w.Header().Set("ETag", a.etag)
	w.Header().Add("Vary", "Accept-Encoding")
	w.Header().Set("Cache-Control", "no-cache")
	if r.Header.Get("If-None-Match") == a.etag {
		w.WriteHeader(http.StatusNotModified)
		return
	}
	body := a.raw
	if strings.Contains(r.Header.Get("Accept-Encoding"), "gzip") && len(a.gz) < len(a.raw) {
		body = a.gz
		w.Header().Set("Content-Encoding", "gzip")
	}
	w.Header().Set("Content-Type", a.ct)
	w.Header().Set("Content-Length", strconv.Itoa(len(body)))
	w.WriteHeader(http.StatusOK)
	if r.Method != http.MethodHead {
		_, _ = w.Write(body)
	}
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func writeErr(w http.ResponseWriter, status int, msg string) {
	writeJSON(w, status, map[string]any{"error": msg})
}

func decodeBody(r *http.Request, out any) error {
	defer r.Body.Close()
	dec := json.NewDecoder(http.MaxBytesReader(nil, r.Body, 1<<20))
	return dec.Decode(out)
}

func (s *Server) cfg() store.Config {
	return s.st.ConfigSnapshot()
}
