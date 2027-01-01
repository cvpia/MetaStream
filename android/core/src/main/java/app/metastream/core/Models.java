package app.metastream.core;

import com.google.gson.annotations.SerializedName;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** All JSON models exchanged with the MetaStream Go server. */
public final class Models {
    private Models() {}

    public static class UIState {
        public String theme = "dark";
        public String accent = "#00c8a0";
        public String bgColor = "";
        public String bgImage = "";
    }

    public static class UserView {
        public String id = "";
        public String username = "";
        public String role = "";
        public boolean isAdmin;
        public boolean canPlay;
        public boolean canDirect;
        public boolean canAdd;
        public boolean canRelay;
        public String playMode = "302";
        public String expireAt;
        public boolean neverExpires;
        public boolean expired;
        public boolean disabled;
        public boolean isSelf;
        public String createdAt;
        public String lastLoginAt;
    }

    public static class AuthStatus {
        public boolean configured;
        public boolean authenticated;
        public boolean setupRequired;
        public UIState ui;
        public UserView user;
    }

    public static class LoginResponse {
        public boolean ok;
        public boolean authenticated;
        public UserView user;
    }

    /** Response of POST /api/auth/qr/start: the TV login QR session. */
    public static class QRLoginStart {
        public String token = "";
        public String payload = "";
        public int expiresIn;
    }

    /** Response of GET /api/auth/qr/status: pending / approved / expired. */
    public static class QRLoginStatus {
        public String status = "";
        public int expiresIn;
        public String username = "";
        public String role = "";
    }

    /** Response of POST /api/auth/qr/approve: phone authorized the TV login. */
    public static class QRLoginApprove {
        public boolean ok;
        public String username = "";
        public String role = "";
    }

    public static class TMDBConfig {
        public String apiKey = "";
        public String accessToken = "";
        public String proxy = "";
        public String apiBase = "";
        public String imageBase = "";
        public String language = "zh-CN";
    }

    public static class CueConfig {
        public String baseUrl = "";
        public boolean hasToken;
        public String primary = CueGateway.PRIMARY;
        public String fallback = CueGateway.FALLBACK;
    }

    public static class Account115 {
        public String userId = "";
        public String userName = "";
        public String face = "";
        public int vip;
        public boolean forever;
        public long expire;
        public long spaceTotal;
        public long spaceUse;
        public long spaceRemain;
        public String updatedAt;
    }

    /** PanSou 115 share search configuration as returned by /api/bootstrap. */
    public static class PanSouConfig {
        public String baseUrl = "";
        public String effectiveBaseUrl = "";
        public String defaultBaseUrl = "";
        public boolean hasToken;
        public boolean disabled;
    }

    public static class Pan115Info {
        public boolean hasCookie;
        public Account115 account;
        public String cookie;
    }

    public static class GPU {
        public String name = "";
        public String vendor = "";
        public String kind = "";
        public long vram;
        public String driver;
    }

    public static class HWCache {
        public String checkedAt;
        public String ffmpegPath;
        public String ffmpegVersion;
        public boolean ffmpegOk;
        public List<GPU> gpus;
        public Map<String, Boolean> encoders;
        public Map<String, Boolean> encodersHevc;
        public List<String> hwaccels;
        public String recommended;
        public String message;
        public String platform;
        public String qsvDevice;
    }

    public static class PlayConfig {
        public String ffmpeg = "";
        public String ffprobe = "";
        public String encoder = "auto";
        public String quality = "1080";
        public String strmDir = "./data/strm";
        public String cacheDir = "./data/cache";
        public String publicUrl = "";
        public boolean directFallback;
        public String subKey = "";
        public HWCache hwCache;
    }

    public static class AutoPriority {
        public boolean enabled = true;
        public String resolution = "2160p";
        public String minResolution = "any";
        public String format = "any";
        public String disc = "any";
        public String audio = "any";
        public String kind = "any";
        public boolean prefer115 = true;
    }

    public static class AutoPlanRule {
        public String id = "";
        public String name = "";
        public boolean enabled = true;
        public String source = "tmdb";
        public String mediaType = "movie";
        public String category = "all";
        public String year = "";
        public String genre = "";
        public String region = "";
        public String rating = "";
        public String sort = "";
        public int maxItems = 5;
        public String kind = "any";
    }

    public static class AutoPlanConfig {
        public boolean enabled;
        public int intervalSec = 60;
        public int scanIntervalSec = 600;
        public int maxPerRun = 3;
        public boolean onlyMissing = true;
        public boolean dryRun;
        public List<AutoPlanRule> rules = new ArrayList<>();
        public AutoPriority priority = new AutoPriority();
    }

    public static class Bootstrap {
        public String version = "";
        public UIState ui = new UIState();
        public TMDBConfig tmdb = new TMDBConfig();
        public CueConfig cue = new CueConfig();
        public PanSouConfig pansou = new PanSouConfig();
        public Pan115Info pan115 = new Pan115Info();
        public PlayConfig play = new PlayConfig();
        public String mount = "MetaStream";
        public String categoryMode = "moviepilot";
        public HWCache hw;
        public int libraryCount;
        public AutoPlanConfig autoPlan = new AutoPlanConfig();
    }

    public static class Option {
        public String key = "";
        public String label = "";
        public Option() {}
        public Option(String k, String l) { key = k; label = l; }
    }

    public static class DoubanCategory {
        public String key = "";
        public String label = "";
        public String tag = "";
        public String sort = "";
    }

    public static class MetaData {
        public Map<String, List<Option>> tmdb;
        public Map<String, List<DoubanCategory>> douban;
        public Map<String, List<Option>> genres;
        public List<Option> years;
        public Map<String, List<Option>> sorts;
        public List<Option> ratings;
        public List<Option> regions;
    }

    public static class UnifiedItem {
        public int id;
        public String source = "tmdb";
        public String mediaType = "movie";
        public String title = "";
        public String originalTitle;
        public String overview = "";
        public String poster;
        public String backdrop;
        public String date;
        public String year;
        public double vote;
        public int voteCount;
        public String episodes;
        public List<Integer> genreIds;
        public boolean inLibrary;

        public String key() { return source + "|" + mediaType + "|" + id; }
    }

    public static class Cast {
        public int id;
        public String name = "";
        public String character = "";
        public String profile;
    }

    public static class Season {
        public int number;
        public String name = "";
        public int episodes;
        public String airDate;
        public String poster;
        public String overview;
    }

    public static class Detail {
        public String id = "";
        public String source = "tmdb";
        public String mediaType = "movie";
        public String title = "";
        public String originalTitle;
        public String overview = "";
        public String poster;
        public String backdrop;
        public String date;
        public String year;
        public double vote;
        public int voteCount;
        public double popularity;
        public String tagline;
        public int runtime;
        public String status;
        public List<String> genres;
        public List<String> countries;
        public List<Integer> genreIds;
        public String originalLanguage;
        public List<String> originCountry;
        public List<String> directors;
        public List<Cast> cast;
        public List<Season> seasons;
        public int episodes;
        public String imdbId;
        public List<UnifiedItem> similar;
    }

    public static class DiscoverResponse {
        public String source;
        public String type;
        public String category;
        public int page;
        public int totalPages;
        public int total;
        public List<UnifiedItem> items = new ArrayList<>();
    }

    public static class SearchSection {
        public List<UnifiedItem> items = new ArrayList<>();
        public int total;
        public String error;
    }

    public static class SearchResponse {
        public String q;
        public SearchSection tmdb = new SearchSection();
        public SearchSection douban = new SearchSection();
    }

    public static class PriorityInfo {
        public String resolution;
        public String format;
        public String disc;
        public String audio;
        public List<String> tags;
        public int score;
    }

    public static class Resource {
        public int id;
        @SerializedName("resource_type") public String resourceType = "";
        @SerializedName("resource_type_display") public String resourceTypeDisplay = "";
        @SerializedName("share_link") public String shareLink = "";
        @SerializedName("extraction_code") public String extractionCode = "";
        public String description = "";
        @SerializedName("file_size") public String fileSize = "";
        public String resolution = "";
        @SerializedName("link_exposed") public boolean linkExposed;
        @SerializedName("added_by") public String addedBy;
        @SerializedName("added_at") public String addedAt;
        @SerializedName("in_library") public boolean inLibrary;
        @SerializedName("in_library_exact") public boolean inLibraryExact;
        @SerializedName("in_library_note") public String inLibraryNote;
        public PriorityInfo priority;

        public boolean isMagnet() {
            String sl = shareLink == null ? "" : shareLink.trim().toLowerCase();
            if (sl.startsWith("magnet:")) return true;
            String t = ((resourceType == null ? "" : resourceType) + " " + (resourceTypeDisplay == null ? "" : resourceTypeDisplay)).toLowerCase();
            return t.contains("magnet") || t.contains("磁力");
        }
        public boolean isEd2k() {
            String sl = shareLink == null ? "" : shareLink.trim().toLowerCase();
            if (sl.startsWith("ed2k://")) return true;
            String t = ((resourceType == null ? "" : resourceType) + " " + (resourceTypeDisplay == null ? "" : resourceTypeDisplay)).toLowerCase();
            return t.contains("ed2k") || t.contains("电驴") || t.contains("emule");
        }
        public String kind() { return isMagnet() ? "magnet" : isEd2k() ? "ed2k" : "115"; }
    }

    public static class CueMovie {
        public int id;
        public String title = "";
        public String description = "";
        public String cover = "";
        @SerializedName("backdrop_url") public String backdropUrl = "";
        @SerializedName("movie_type") public String movieType = "";
        @SerializedName("movie_type_display") public String movieTypeDisplay = "";
        @SerializedName("tmdb_id") public String tmdbId = "";
        @SerializedName("release_year") public int releaseYear;
        public int year;
        public String region;
    }

    public static class Candidate {
        public CueMovie movie = new CueMovie();
        public double score;
        public List<Resource> resources = new ArrayList<>();
        public int allCount;
        public int total115;
        public int totalMagnet;
        public int totalEd2k;
        public boolean checked;
    }

    public static class RequestStats {
        public int search, resources, access, login;
        public int total() { return search + resources + access + login; }
    }

    public static class FindResult {
        public String title;
        public String query;
        public List<Candidate> candidates = new ArrayList<>();
        public int firstResourceId;
        public RequestStats requests = new RequestStats();
        public boolean cached;
    }

    public static class LinkResponse {
        public boolean ok;
        public String link = "";
        public String extractionCode = "";
        public int access;
    }

    public static class TransferRequest {
        public String shareLink = "";
        public String receiveCode = "";
        public String title = "";
        public String poster = "";
        public String backdrop = "";
        public String mediaType = "movie";
        public int tmdbId;
        public int season;
        public int episode;
        public int resourceId;
        public String resourceDesc = "";
        public String originalTitle = "";
        public String overview = "";
        public int year;
        public String releaseDate = "";
        public int runtime;
        public List<String> genres = new ArrayList<>();
        public List<String> countries = new ArrayList<>();
        public double vote;
        public int voteCount;
        public double popularity;
        public List<Integer> genreIds = new ArrayList<>();
        public List<String> originCountry = new ArrayList<>();
        public String originalLanguage = "";
        public int totalEpisodes;
        public String sourceName = "";
        public String magnet;
        public String link;
    }

    public static class TransferItem {
        public String id = "";
        public String fileName = "";
        public long size;
        public int season;
        public int episode;
        public String strmPath;
        public String title;
    }

    public static class TransferResponse {
        public boolean ok;
        public String folder = "";
        public String panPath = "";
        public String category = "";
        public String mount = "MetaStream";
        public String message;
        public boolean completed;
        public boolean watching;
        public boolean skipped;
        public String reason;
        public List<TransferItem> items = new ArrayList<>();
        public int count;
        public int updated;
        public int mergedGroups;
        public int versionFiles;
        // series backfill progress returned by local PanSou 115 share matching
        public int seriesTotal;
        public List<Integer> seriesCovered = new ArrayList<>();
        public List<Integer> missing = new ArrayList<>();
        public List<String> picked = new ArrayList<>();
    }

    public static class LibItem {
        public String id = "";
        public String pickCode;
        public String fileName = "";
        public long size;
        public String title = "";
        public String mediaType = "movie";
        public int tmdbId;
        public int season;
        public int episode;
        public String poster;
        public String backdrop;
        public String shareLink;
        public int resourceId;
        public String sourceName;
        public String cid;
        public String strmPath;
        public String category;
        public String panDir;
        public String addedAt;
        public String lastPlayed;
        public double playPos;
        public double duration;
        public String originalTitle;
        public String overview;
        public String releaseDate;
        public int year;
        public int runtime;
        public List<String> genres;
        public List<String> countries;
        public double vote;
        public int voteCount;
        public double popularity;
    }

    public static class LibVersion {
        public String id = "";
        public String fileName = "";
        public long size;
        public String resolution;
        public String format;
        public String disc;
        public String audio;
        public List<String> tags;
        public String sourceName;
        public String addedAt;
        public double playPos;
        public double duration;
        public String lastPlayed;
        public String strmPath;
        public int score;
    }

    public static class LibCard extends LibItem {
        public int episodeCount;
        public List<String> episodeIds;
        public int watchedCount;
        public int seriesPct;
        public int versionCount;
        public List<String> versionIds;
        public List<LibVersion> versions;
    }

    public static class LibraryResponse {
        public List<LibCard> items = new ArrayList<>();
        public int total;
        public int page;
        public int pageSize;
        public int totalPages;
        public Map<String, Integer> counts;
        public String strmDir;
        public boolean metaPending;
    }

    public static class LibStatus {
        public List<String> tmdb = new ArrayList<>();
        public List<String> titles = new ArrayList<>();
        public List<String> titleYears = new ArrayList<>();
    }

    public static class StreamInfo {
        public int index;
        public String codecType;
        public String codecName;
        public String codecTag;
        public String profile;
        public int width;
        public int height;
        public String pixFmt;
        public int bitDepth;
        public double fps;
        public int channels;
        public String channelLayout;
        public String language;
        public String title;
        public String hdrType;
        public int dvProfile;
        public int dvBlCompatId;
        public String colorPrimaries;
        public String colorTransfer;
        public String colorSpace;
        public String colorRange;
    }

    public static class ProbeInfo {
        public double duration;
        public String format;
        public String formatLong;
        public long size;
        public long bitRate;
        public StreamInfo video;
        public List<StreamInfo> audios = new ArrayList<>();
        public List<StreamInfo> subtitles = new ArrayList<>();
    }

    public static class Episode {
        public String id = "";
        public int season;
        public int episode;
        public String fileName = "";
        public String title;
        public long size;
        public double duration;
        public double playPos;
        public String label = "";
    }

    public static class IsoState {
        public String path;
        public boolean cached;
        public boolean downloading;
        public long downloaded;
        public long total;
        public String error;
    }

    public static class ISOPlanRange {
        public long virtualOffset;
        public long isoOffset;
        public long length;
        public boolean hole;
    }

    public static class ISOClientPlan {
        public int version;
        public String itemId = "";
        public String title = "";
        public String mimeType = "video/mp2t";
        public long size;
        public long isoSize;
        public String url = "";
        public String userAgent = Core.USER_AGENT;
        public String refreshUrl = "";
        public List<ISOPlanRange> ranges = new ArrayList<>();
    }

    public static class PlayInfo {
        public String id = "";
        public String title = "";
        public String fileName = "";
        public String mediaType = "movie";
        public int season;
        public int episode;
        public long size;
        public String poster;
        public String backdrop;
        public String mode = "direct";
        public String reason;
        public String fallbackMode;
        public String compatMode;
        public boolean autoFallback;
        public String encoder;
        public String encoderLabel;
        public String quality;
        public boolean iso;
        public boolean isoDirect;
        public String isoTitle;
        public String isoPlanUrl;
        public IsoState isoState;
        public double duration;
        public double position;
        public String directUrl;
        public String externalDirectUrl;
        public String streamUrl;
        public String proxyUrl;
        public String strm;
        public boolean canRelay;
        public boolean canDirect;
        public String playMode = "302";
        public List<LibVersion> versions;
        public int versionCount;
        public List<Episode> episodes;
        public String prevId;
        public String nextId;
        public int episodeIndex = -1;
        public int episodeCount;
        public ProbeInfo probe;
        public int preferredAudioIndex;
        public boolean probePending;
        public boolean durationPending;
        public String hdr;
        public boolean toneMap;
        public boolean audioDirect;
    }

    public static class SubSearchResponse {
        public boolean keyConfigured;
        public List<SubResult> results = new ArrayList<>();
        public int total;
        public String message;
    }

    public static class SubResult {
        public long fileId;
        public String fileName = "";
        public String release = "";
        public String lang = "";
        public String langLabel = "";
        public int downloads;
        public double ratings;
        public double fps;
        public boolean hd;
        public String title;
        public int year;
    }

    public static class SubtitleData {
        public String fileName = "";
        public String data = "";
        public int remaining;
        public boolean cached;
    }

    public static class SubTrackList {
        public List<SubTrack> tracks = new ArrayList<>();
        public boolean probing;
    }

    public static class SubTrack {
        public int index;
        public String codec = "";
        public String lang = "";
        public String title = "";
        public boolean usable = true;
    }

    public static class AutoPlanHistoryItem {
        public String title = "";
        public String ruleName = "";
        public String action = "";
        public String reason = "";
        public int resourceId;
        public String kind;
        public String priority;
        public String at;
    }

    public static class AutoPlanStatus {
        public boolean running;
        public String stage;
        public String current;
        public int scanRules;
        public int scanRuleTotal;
        public int queueLen;
        public int total;
        public int processed;
        public String lastRunAt;
        public String nextRunAt;
        public String lastResult;
        public int scanned;
        public int transferred;
        public int skipped;
        public int failed;
        public int cachedSkip;
        public List<AutoPlanHistoryItem> history = new ArrayList<>();
    }

    public static class AutoPlanGet {
        public AutoPlanConfig config = new AutoPlanConfig();
        public AutoPlanStatus status = new AutoPlanStatus();
        public int seenCount;
    }

    public static class LogRow {
        public long id;
        public String time;
        public String level;
        public String category;
        public String message;
        public String requestId;
        public String method;
        public String path;
        public int status;
        public long durationMs;
        public String ip;
        public Map<String, Object> fields;
        public String error;
        public String trace;
    }

    public static class LogStats {
        public int total;
        public Map<String, Integer> byLevel;
        public Map<String, Integer> byCategory;
        public int error24h;
        public int requests24h;
        public long avgMs24h;
    }

    public static class LogFileInfo {
        public String name = "";
        public long size;
        public String modifiedAt;
    }

    public static class LogFiles {
        public boolean enabled;
        public String dir = "";
        public long totalBytes;
        public int fileCount;
        public List<LogFileInfo> files = new ArrayList<>();
    }

    public static class LogConfig {
        public String level = "info";
        public boolean console = true;
        public boolean file = true;
        public int retainDays = 30;
        public int maxFileMB = 20;
        public int maxRecords = 20000;
    }

    public static class LogsResponse {
        public List<LogRow> items = new ArrayList<>();
        public int total;
        public int limit;
        public int offset;
        public LogStats stats = new LogStats();
        public LogFiles files = new LogFiles();
        public LogConfig config = new LogConfig();
    }

    public static class AccountList {
        public List<UserView> users = new ArrayList<>();
        public String selfId = "";
    }

    public static class DatabaseStats {
        public String engine = "SQLite";
        public String path = "";
        public long sizeBytes;
        public int libraryCount;
        public int transferCount;
        public int schemaVersion;
        public String journalMode = "WAL";
    }

    public static class TransferRecord {
        public long id;
        public String kind;
        public String title;
        public String mediaType;
        public String category;
        public String panPath;
        public String status;
        public int itemCount;
        public String message;
        public String createdAt;
    }

    public static class About {
        public String version = "";
        public String goVersion = "";
        public String platform = "";
        public String repo = "https://github.com/cvpia/MetaStream";
        public DatabaseStats database = new DatabaseStats();
        public String mount = "MetaStream";
        public String categoryMode = "moviepilot";
        public String strmDir = "";
        public int libraryCount;
        public List<TransferRecord> recentTransfers = new ArrayList<>();
    }

    /** GET /api/update — GitHub release check result. */
    public static class UpdateInfo {
        public String current = "";
        public String latest = "";
        public boolean hasUpdate;
        public String publishedAt = "";
        public String releaseName = "";
        public String notes = "";
        public String htmlUrl = "";
        public String checkedAt = "";
        public String error = "";
        public boolean checkEnabled;
        public String repo = "https://github.com/cvpia/MetaStream";
    }

    public static class QRChannel {
        public String key = "";
        public String label = "";
    }

    public static class QRChannels {
        public List<QRChannel> channels = new ArrayList<>();
    }

    public static class QRStart {
        public String uid = "";
        public String app = "";
        public String image = "";
        public String qrcode = "";
        public List<QRChannel> channels = new ArrayList<>();
    }

    public static class QRStatus {
        public int status;
        public String msg;
        public boolean done;
        public boolean cookieSaved;
        public boolean retry;
        public Account115 account;
    }

    public static class AccountResponse {
        public Account115 account;
        public boolean stale;
        public String warning;
    }

    public static class TMDBCheck {
        public boolean ok;
        public long latencyMs;
        public String message;
        public String error;
    }

    public static class OrganizeResult {
        public boolean ok;
        public int updated;
        public String root;
    }

    // ---- request payload helpers ----
    public static class LoginRequest {
        public String username, password;
        public LoginRequest(String u, String p) { username = u; password = p; }
    }

    public static class PasswordRequest {
        public String oldPassword, newPassword;
        public PasswordRequest(String o, String n) { oldPassword = o; newPassword = n; }
    }

    public static class PlayModeRequest {
        public String playMode;
        public PlayModeRequest(String m) { playMode = m; }
    }

    public static class FindResourcesRequest {
        public String title, originalTitle = "";
        public int year, tmdbId;
        public String mediaType = "movie";
        public int season;
        public String sourceName = "";
        public FindResourcesRequest(String title, String originalTitle, int year, int tmdbId, String mediaType) {
            this.title = title; this.originalTitle = originalTitle == null ? "" : originalTitle;
            this.year = year; this.tmdbId = tmdbId; this.mediaType = mediaType;
        }
    }

    public static class BackgroundUploadResponse {
        public boolean ok;
        public String bgImage;
        public UIState ui;
    }
}
