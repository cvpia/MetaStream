package app.metastream.core;

import android.content.Context;
import android.util.Base64;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Local-only API engine for Android phone / TV. It speaks the same /api/* JSON
 * contract as the Go server, so the native UI works without a running server.
 * Media lookup reads Cue gateway magnets and PanSou 115 share links; 115 shares
 * are matched precisely against the current work before transfer; generated
 * .strm files point at the server's library-free 302 endpoint.
 */
public class LocalEngine {
    private static final Gson GSON = new Gson();
    private static final Pattern BTIH = Pattern.compile("(?i)xt=urn:btih:([a-f0-9]{40})");
    private static final Pattern ED2K = Pattern.compile("(?i)ed2k://\\|file\\|[^|]*\\|\\d+\\|([a-f0-9]{32})\\|");
    // Version tag parsing (kept in sync with internal/server/versions.go).
    private static final Pattern RE_RES4K = Pattern.compile("(?i)(4k|2160p?|uhd)");
    private static final Pattern RE_RES1080 = Pattern.compile("(?i)(1080p?|1080i|fhd)");
    private static final Pattern RE_RES720 = Pattern.compile("(?i)(720p?|hd)");
    private static final Pattern RE_AUDIO = Pattern.compile("(?i)(dts[\\s-]?hd\\s*ma|dts[\\s-]?hd|truehd|atmos|dts[\\s-]?x|eac3|dd[\\s+]?|dolby\\s*digital|ac3|flac|lpcm|dts|aac|国语|粤语|中字|双语)");
    private static final Pattern RE_DISC = Pattern.compile("(?i)(原盘|bdmv|bluray|blu-ray|蓝光|remux|web-dl|webdl|hdtv|bdrip|dvdrip)");
    private static final Pattern RE_TAGS = Pattern.compile("(?i)(杜比视界|dolby\\s*vision|\\bdv\\b|hdr10\\+|hdr|中字|国粤|双语|全景声|imax|3d)");
    private static final Pattern ILLEGAL = Pattern.compile("[\\\\/:*?\"<>|\\x00-\\x1f]+");
    private static final String[] VIDEO_EXT = {".mkv", ".mp4", ".m2ts", ".ts", ".iso", ".avi", ".rmvb", ".wmv", ".mov", ".flv"};
    private static final String DEFAULT_UI = "{\"theme\":\"dark\",\"accent\":\"#00c8a0\",\"bgColor\":\"\",\"bgImage\":\"\"}";

    private final Context ctx;
    private final LocalStore store;
    private final LocalMedia media;
    private final Local115 pan115;
    private final CueGateway gateway;
    private final String defaultStrmDir;
    private final Map<Integer, String> refById = new ConcurrentHashMap<>();
    private Local115.QrSession qrSession;
    private final Map<String, Local115.QrSession> qrSessions = new ConcurrentHashMap<>();
    /** 同一二维码同时只允许一个轮询/换票请求：115 的换票 token 一次性，并发换票会互相“老乡验证失败”。 */
    private final java.util.Set<String> qrPolling = java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private PansouClient pansouOverride;
    private final Map<Integer, LocalSearchItem> searchItems = new ConcurrentHashMap<>();
    private final AtomicInteger searchSeq = new AtomicInteger(1);
    private final AtomicBoolean libMetaRunning = new AtomicBoolean(false);

    private static class LocalSearchItem {
        String query;
        String mediaType;
    }

    public LocalEngine(Context ctx, CueGateway gateway, Local115 pan115, LocalStore store) {
        this.ctx = ctx.getApplicationContext();
        this.gateway = gateway;
        this.pan115 = pan115;
        this.store = store;
        this.media = new LocalMedia(store);
        this.defaultStrmDir = new File(this.ctx.getExternalFilesDir(null), "strm").getAbsolutePath();
        // 把 115 扫码/换票的每一步写进日志中心：手机上保存失败时可直接看到真实原因（不记录 Cookie 值）。
        if (pan115 != null) {
            pan115.setLogSink(new Local115.LogSink() {
                @Override
                public void log(String level, String message) {
                    addLog(level == null ? "INFO" : level, "system", message);
                }
            });
        }
    }

    public LocalStore store() { return store; }
    public Local115 pan115() { return pan115; }
    public CueGateway gateway() { return gateway; }

    /** Test seam: replace the PanSou client instead of reading saved settings. */
    public void setPansou(PansouClient client) { this.pansouOverride = client; }

    public String getStrmServer() { return store.kvGet("strm_server", "").replaceAll("/+$", ""); }
    public String getStrmKey() { return store.kvGet("strm_key", ""); }
    public String getStrmDir() {
        String d = store.kvGet("strm_dir", "");
        return d == null || d.isEmpty() ? defaultStrmDir : d;
    }
    public String getMount() { return store.kvGet("mount", "MetaStream"); }

    /** Decoded bytes of the locally stored custom background image, or null when unset. */
    /** Fetches a remote poster/backdrop image for local-mode /api/img (Douban Referer + TMDB proxy). */
    public byte[] imageBytes(String url) {
        try {
            return media.imageBytes(url);
        } catch (IOException e) {
            return null;
        }
    }

    public byte[] backgroundBytes() {
        String b64 = store.kvGet("ui_bg", "");
        if (b64 == null || b64.isEmpty()) return null;
        try {
            byte[] raw = Base64.decode(b64, Base64.DEFAULT);
            return raw.length == 0 ? null : raw;
        } catch (RuntimeException e) {
            return null;
        }
    }

    public String getPansouBase() { return store.kvGet("pansou_base", ""); }
    public String getPansouToken() { return store.kvGet("pansou_token", ""); }
    public boolean isPansouDisabled() { return "1".equals(store.kvGet("pansou_disabled", "")); }
    public String effectivePansouBase() { return PansouClient.effectiveBase(getPansouBase(), isPansouDisabled()); }

    public PansouClient pansouClient() {
        if (pansouOverride != null) return pansouOverride;
        return new PansouClient(effectivePansouBase(), getPansouToken());
    }

    public void configure(String strmServer, String strmKey, String strmDir,
                          String cueBase, String cueToken, String mount) {
        if (strmServer != null) store.kvSet("strm_server", strmServer.trim().replaceAll("/+$", ""));
        if (strmKey != null) store.kvSet("strm_key", strmKey.trim());
        if (strmDir != null) store.kvSet("strm_dir", strmDir.trim().isEmpty() ? defaultStrmDir : strmDir.trim());
        if (mount != null) store.kvSet("mount", mount.trim().isEmpty() ? "MetaStream" : mount.trim());
        if (cueBase != null) store.kvSet("cue_base", cueBase.trim());
        if (cueToken != null) store.kvSet("cue_token", cueToken.trim());
        gateway.configure(store.kvGet("cue_base", ""), store.kvGet("cue_token", ""));
    }

    public String strmUrl(String panPath) {
        String base = getStrmServer();
        if (base.isEmpty()) return "";
        try {
            String u = base + "/api/play/raw/direct?path=" + URLEncoder.encode(panPath, "UTF-8");
            String key = getStrmKey();
            if (!key.isEmpty()) u += "&key=" + URLEncoder.encode(key, "UTF-8");
            return u;
        } catch (UnsupportedEncodingException e) {
            return base;
        }
    }

    public static String infoHash(String magnet) {
        if (magnet == null) return "";
        Matcher m = BTIH.matcher(magnet);
        return m.find() ? m.group(1).toLowerCase() : "";
    }

    public static String safeName(String raw) {
        String s = ILLEGAL.matcher(raw == null ? "" : raw.trim()).replaceAll(" ");
        s = s.replaceAll("\\s+", " ");
        if (s.length() > 80) s = s.substring(0, 80);
        s = s.replaceAll("[. ]+$", "");
        return s.isEmpty() ? "未命名" : s;
    }

    public String writeStrm(LocalStore.Item item) throws IOException {
        String content = strmUrl(item.panPath);
        if (content.isEmpty()) throw new IOException("请先在「本地模式设置」填写服务端 302 地址，用于生成 STRM 播放链接");
        File dir = new File(getStrmDir(), safeName(item.title));
        File target = new File(dir, safeName(item.fileName) + ".strm");
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("无法创建 STRM 目录：" + parent);
        }
        try (FileOutputStream out = new FileOutputStream(target)) {
            out.write((content + "\n").getBytes("UTF-8"));
        }
        item.strmPath = target.getAbsolutePath();
        return item.strmPath;
    }

    /** Pushes a magnet / ed2k link to 115 cloud download and records a pending (not yet playable) item. */
    public LocalStore.Item pushMagnet(String title, String link, String mediaType, String panFolder) throws IOException {
        if (!pan115.isLoggedIn()) throw new IOException("请先在「115 网盘」扫码登录");
        String raw = link == null ? "" : link.trim();
        String low = raw.toLowerCase(Locale.ROOT);
        boolean isMagnet = low.startsWith("magnet:");
        boolean isEd2k = low.startsWith("ed2k://");
        if (!isMagnet && !isEd2k) throw new IOException("不是有效的磁力或电驴链接（magnet:?xt=… / ed2k://…）");
        String hash = isMagnet ? infoHash(raw) : ed2kHash(raw);
        String folder = (panFolder == null || panFolder.trim().isEmpty())
                ? "/" + getMount() + "/" + ("tv".equals(mediaType) ? "电视剧" : "电影") + "/" + safeName(title)
                : Local115.normalizePath(panFolder);
        String cid = pan115.resolveCid(folder, true);
        String ret = pan115.addOfflineUrl(raw, cid);
        if (ret != null && ret.matches("(?i)[a-f0-9]{40}")) hash = ret.toLowerCase(Locale.ROOT);
        if (hash.isEmpty()) hash = "off_" + Integer.toHexString((folder + raw).hashCode());
        LocalStore.Item item = new LocalStore.Item();
        item.id = hash;
        item.title = safeName(title);
        // 云下载完成前不知道真实文件名：只记录目标目录，绝不写「标题.mkv」这种 115 里并不存在的文件。
        item.fileName = "";
        item.panPath = folder;
        item.mediaType = "tv".equals(mediaType) ? "tv" : "movie";
        item.magnet = raw;
        item.addedAt = System.currentTimeMillis();
        item.status = "downloading";
        store.upsert(item);
        return item;
    }

    public static String ed2kHash(String link) {
        if (link == null) return "";
        Matcher m = ED2K.matcher(link);
        return m.find() ? m.group(1).toLowerCase(Locale.ROOT) : "";
    }

    /** Polls 115 cloud-download tasks and imports the real files once a task completes. */
    public int reconcileTasks() throws IOException {
        if (!pan115.isLoggedIn()) return 0;
        List<LocalStore.Item> pending = new ArrayList<>();
        for (LocalStore.Item it : store.listAll()) {
            if (!"finished".equals(it.status)) pending.add(it);
        }
        if (pending.isEmpty()) return 0;
        List<Local115.OfflineTask> tasks;
        try {
            tasks = pan115.offlineTasks();
        } catch (IOException e) {
            addLog("WARN", "offline", "读取 115 云下载任务失败：" + e.getMessage());
            return 0;
        }
        int done = 0;
        for (LocalStore.Item it : pending) {
            Local115.OfflineTask t = matchOfflineTask(tasks, it);
            if (t == null) continue;
            if (t.failed()) {
                it.status = "failed";
                store.upsert(it);
                addLog("ERROR", "offline", "115 云下载任务失败：" + it.title
                        + (t.statusText.isEmpty() ? "" : "（" + t.statusText + "）"));
                continue;
            }
            if (!t.done()) continue;
            String folder = folderOf(it.panPath);
            List<RecVideo> videos;
            String cid = null;
            try {
                cid = pan115.resolveCid(folder, false);
            } catch (IOException ignored) {
            }
            videos = cid == null ? new ArrayList<>() : waitForVideos(cid);
            if (videos.isEmpty()) {
                // 115 可能把云下载保存到了默认目录（如「云下载」）而不是我们指定的目录：
                // 这时按标题全盘搜索真实文件，同样能入库。
                videos = searchTaskVideos(it.title, it.fileName);
            }
            if (videos.isEmpty()) continue;
            List<LocalStore.Item> imported = importVideos(folder, videos, it.title, it.mediaType,
                    it.tmdbId, it.year, it.season, it);
            if (imported.isEmpty()) continue;
            // 占位条目不再需要：真实文件已经入库。
            if (it.strmPath != null && !it.strmPath.isEmpty()) {
                try { new File(it.strmPath).delete(); } catch (RuntimeException ignored) {}
            }
            store.delete(it.id);
            done += imported.size();
            addLog("INFO", "offline", "115 云下载完成并入库 " + imported.size() + " 个文件：" + it.title);
        }
        return done;
    }

    /** Global 115 search for videos whose name matches the title (used when a task landed elsewhere). */
    private List<RecVideo> searchTaskVideos(String title, String fileName) {
        List<RecVideo> out = new ArrayList<>();
        java.util.LinkedHashSet<String> keys = new java.util.LinkedHashSet<>();
        String tt = title == null ? "" : title.trim();
        if (!tt.isEmpty()) {
            keys.add(tt);
            keys.add(safeName(tt));
        }
        String fn = fileName == null ? "" : fileName.trim();
        if (!fn.isEmpty()) {
            keys.add(fn);
            String noExt = trimExt(fn);
            if (!noExt.isEmpty()) keys.add(noExt);
        }
        for (String kw : keys) {
            if (kw.isEmpty()) continue;
            Local115.Located hit;
            try {
                List<Local115.FileEntry> entries = pan115.searchFiles(kw);
                List<Local115.Located> vids = new ArrayList<>();
                for (Local115.FileEntry e : entries) {
                    if (e == null || e.isDir || !isVideoName(e.name)) continue;
                    if (e.pickCode == null || e.pickCode.trim().isEmpty()) continue;
                    Local115.Located l = new Local115.Located();
                    l.entry = e;
                    l.relPath = e.name;
                    vids.add(l);
                }
                if (vids.isEmpty()) continue;
                hit = vids.size() == 1 ? vids.get(0) : bestTitleMatch(vids, tt);
            } catch (IOException | RuntimeException e) {
                continue;
            }
            if (hit == null) continue;
            RecVideo v = new RecVideo();
            v.entry = hit.entry;
            v.relPath = hit.relPath;
            out.add(v);
        }
        return out;
    }

    private static Local115.Located bestTitleMatch(List<Local115.Located> vids, String title) {
        String nt = Fmt.normTitle(title == null ? "" : title);
        Local115.Located best = null;
        for (Local115.Located l : vids) {
            String nn = Fmt.normTitle(l.entry.name);
            if (nt.isEmpty() || !nn.contains(nt)) continue;
            if (best == null || l.entry.size > best.entry.size) best = l;
        }
        return best;
    }

    private Local115.OfflineTask matchOfflineTask(List<Local115.OfflineTask> tasks, LocalStore.Item it) {
        String id = it.id == null ? "" : it.id.trim();
        for (Local115.OfflineTask t : tasks) {
            if (!id.isEmpty() && id.equalsIgnoreCase(t.infoHash)) return t;
        }
        if (id.startsWith("off_")) {
            // 115 没有回显 info_hash 时按保存目录匹配（每个条目有独立目录）。
            try {
                String cid = pan115.resolveCid(folderOf(it.panPath), false);
                for (Local115.OfflineTask t : tasks) {
                    if (!t.cid.isEmpty() && t.cid.equals(cid)) return t;
                }
            } catch (IOException ignored) {
            }
        }
        return null;
    }

    /** panPath 可能是文件（转存条目）也可能是目录（云下载占位条目），这里统一返回所在目录。 */
    private static String folderOf(String panPath) {
        String p = Local115.normalizePath(panPath);
        int i = p.lastIndexOf('/');
        if (i <= 0) return p;
        String last = p.substring(i + 1).toLowerCase(Locale.ROOT);
        for (String ext : VIDEO_EXT) if (last.endsWith(ext)) return p.substring(0, i);
        return p;
    }

    /** Writes real 115 files (fid + pickCode) into the local library and generates STRM. */
    private List<LocalStore.Item> importVideos(String folder, List<RecVideo> videos, String title, String mediaType,
                                               int tmdbId, int year, int season) {
        return importVideos(folder, videos, title, mediaType, tmdbId, year, season, null);
    }

    /**
     * Same as above, but also carries over the artwork / classification metadata of the source
     * record (transfer request body or cloud-download placeholder), so the library card shows its
     * poster immediately instead of waiting for a background title lookup.
     */
    private List<LocalStore.Item> importVideos(String folder, List<RecVideo> videos, String title, String mediaType,
                                               int tmdbId, int year, int season, LocalStore.Item metaSrc) {
        List<LocalStore.Item> out = new ArrayList<>();
        List<LocalStore.Item> existing = store.listAll();
        for (RecVideo v : videos) {
            LocalStore.Item li = new LocalStore.Item();
            li.fileName = v.entry.name;
            li.title = safeName(title);
            li.panPath = Local115.normalizePath(folder + "/" + v.relPath);
            li.pickCode = v.entry.pickCode == null ? "" : v.entry.pickCode.trim();
            li.size = v.entry.size;
            li.mediaType = mediaType;
            li.tmdbId = tmdbId;
            li.year = year;
            li.season = season;
            int[] se = LocalSharePick.parseSeasonEpisode(v.entry.name);
            if (se[0] > 0) li.season = se[0];
            li.episode = se[1];
            li.addedAt = System.currentTimeMillis();
            li.status = "finished";
            String fid = v.entry.fid == null ? "" : v.entry.fid.trim();
            li.id = (!fid.isEmpty() && !"0".equals(fid)) ? fid : "sh_" + Integer.toHexString(li.panPath.hashCode());
            inheritMeta(li, existing);
            if (metaSrc != null) fillMetaFrom(li, metaSrc);
            try {
                writeStrm(li);
            } catch (IOException ignored) {
            }
            store.upsert(li);
            existing.add(li);
            out.add(li);
        }
        return out;
    }

    /** Fills any still-empty metadata field of {@code dst} from {@code src} (never overwrites). */
    private static void fillMetaFrom(LocalStore.Item dst, LocalStore.Item src) {
        if (dst == null || src == null) return;
        if (dst.tmdbId == 0 && src.tmdbId > 0) dst.tmdbId = src.tmdbId;
        if (empty(dst.poster) && !empty(src.poster)) dst.poster = src.poster;
        if (empty(dst.backdrop) && !empty(src.backdrop)) dst.backdrop = src.backdrop;
        if (empty(dst.originalTitle) && !empty(src.originalTitle)) dst.originalTitle = src.originalTitle;
        if (empty(dst.overview) && !empty(src.overview)) dst.overview = src.overview;
        if (empty(dst.releaseDate) && !empty(src.releaseDate)) dst.releaseDate = src.releaseDate;
        if (empty(dst.sourceName) && !empty(src.sourceName)) dst.sourceName = src.sourceName;
        if (empty(dst.category) && !empty(src.category)) dst.category = src.category;
        if (dst.year == 0 && src.year > 0) dst.year = src.year;
        if (dst.runtime == 0 && src.runtime > 0) dst.runtime = src.runtime;
        if (dst.vote == 0 && src.vote > 0) dst.vote = src.vote;
        if (dst.voteCount == 0 && src.voteCount > 0) dst.voteCount = src.voteCount;
        if (dst.popularity == 0 && src.popularity > 0) dst.popularity = src.popularity;
        if ((dst.genres == null || dst.genres.isEmpty()) && src.genres != null && !src.genres.isEmpty()) {
            dst.genres = new ArrayList<>(src.genres);
        }
        if ((dst.countries == null || dst.countries.isEmpty()) && src.countries != null && !src.countries.isEmpty()) {
            dst.countries = new ArrayList<>(src.countries);
        }
        if (dst.metaAt == 0 && src.metaAt > 0) dst.metaAt = src.metaAt;
    }

    /** Builds a metadata template from a transfer / cloud-download request body (same fields the Go server stores). */
    private static LocalStore.Item metaFromRequest(JsonObject body) {
        LocalStore.Item m = new LocalStore.Item();
        if (body == null) return m;
        m.poster = str(body, "poster").trim();
        m.backdrop = str(body, "backdrop").trim();
        m.originalTitle = str(body, "originalTitle").trim();
        m.overview = str(body, "overview").trim();
        m.releaseDate = str(body, "releaseDate").trim();
        m.sourceName = str(body, "sourceName").trim();
        m.category = str(body, "category").trim();
        m.runtime = intOf(body, "runtime");
        m.vote = dblOf(body, "vote");
        m.voteCount = intOf(body, "voteCount");
        m.popularity = dblOf(body, "popularity");
        m.genres = strList(body, "genres");
        m.countries = strList(body, "countries");
        return m;
    }

    private static List<String> strList(JsonObject o, String key) {
        List<String> out = new ArrayList<>();
        if (o == null || !o.has(key) || !o.get(key).isJsonArray()) return out;
        try {
            for (JsonElement el : o.getAsJsonArray(key)) {
                if (el == null || el.isJsonNull()) continue;
                String v = el.getAsString();
                if (v != null && !v.trim().isEmpty()) out.add(v.trim());
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    /** Copies artwork/classification metadata from an existing sibling (same TMDB id or normalized title). */
    private static void inheritMeta(LocalStore.Item dst, List<LocalStore.Item> existing) {
        if (dst == null || existing == null) return;
        String nt = LocalSharePick.normTitle(dst.title);
        for (LocalStore.Item src : existing) {
            if (src == null) continue;
            if (!dst.mediaType.equals(src.mediaType)) continue;
            boolean sameTmdb = dst.tmdbId > 0 && src.tmdbId == dst.tmdbId;
            boolean sameTitle = !nt.isEmpty() && nt.equals(LocalSharePick.normTitle(src.title));
            if (!sameTmdb && !sameTitle) continue;
            if (src.tmdbId > 0 && dst.tmdbId == 0) dst.tmdbId = src.tmdbId;
            if (dst.poster.isEmpty()) dst.poster = src.poster;
            if (dst.backdrop.isEmpty()) dst.backdrop = src.backdrop;
            if (dst.originalTitle.isEmpty()) dst.originalTitle = src.originalTitle;
            if (dst.overview.isEmpty()) dst.overview = src.overview;
            if (dst.releaseDate.isEmpty()) dst.releaseDate = src.releaseDate;
            if (dst.year == 0) dst.year = src.year;
            if (dst.runtime == 0) dst.runtime = src.runtime;
            if (dst.genres.isEmpty() && !src.genres.isEmpty()) dst.genres = new ArrayList<>(src.genres);
            if (dst.countries.isEmpty() && !src.countries.isEmpty()) dst.countries = new ArrayList<>(src.countries);
            if (dst.vote == 0) dst.vote = src.vote;
            if (dst.voteCount == 0) dst.voteCount = src.voteCount;
            if (dst.popularity == 0) dst.popularity = src.popularity;
            if (dst.category.isEmpty()) dst.category = src.category;
            if (dst.metaAt == 0) dst.metaAt = src.metaAt;
        }
    }

    private volatile long lastAutoReconcile;

    /** Cloud downloads finish asynchronously: reconcile in the background, at most once every 30s. */
    private void autoReconcile() {
        long now = System.currentTimeMillis();
        if (now - lastAutoReconcile < 30_000L) return;
        lastAutoReconcile = now;
        boolean pending = false;
        try {
            for (LocalStore.Item it : store.listAll()) {
                if (!"finished".equals(it.status)) { pending = true; break; }
            }
        } catch (RuntimeException ignored) {
        }
        if (!pending || !pan115.isLoggedIn()) return;
        Thread th = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    reconcileTasks();
                } catch (IOException | RuntimeException ignored) {
                }
            }
        }, "ms-offline-reconcile");
        th.setDaemon(true);
        th.start();
    }

    // ---- Local /api/* dispatch ----

    public String handle(String method, String path, Object bodyObj, Map<String, String> query) throws ApiException {
        JsonObject body = bodyObj instanceof JsonObject ? (JsonObject) bodyObj
                : bodyObj instanceof String ? parseOrEmpty((String) bodyObj) : toObj(bodyObj);
        try {
            if ("GET /api/auth/status".equals(method + " " + path)) {
                return "{\"authenticated\":true,\"setupRequired\":false,\"user\":{\"username\":\"local\",\"role\":\"admin\",\"isAdmin\":true,\"canAdd\":true,\"canDirect\":true,\"canRelay\":true,\"canPlay\":true,\"playMode\":\"302\"}}";
            }
            if ("GET /api/bootstrap".equals(method + " " + path)) return bootstrap();
            if ("POST /api/settings/cue".equals(method + " " + path)) {
                configure(null, null, null, str(body, "baseUrl"), str(body, "token"), null);
                return "{\"ok\":true,\"saved\":true,\"message\":\"Cue 网关配置已保存\"}";
            }
            if ("GET /api/settings/pansou".equals(method + " " + path)) return pansouSettingsJson().toString();
            if ("POST /api/settings/pansou".equals(method + " " + path)) return savePansou(body);
            if ("POST /api/settings/pansou/test".equals(method + " " + path)) return testPansou(body);
            if ("POST /api/settings/ui".equals(method + " " + path)) return saveUi(body);
            if ("POST /api/settings/ui/background".equals(method + " " + path)) {
                String b64 = str(body, "image");
                if (b64.isEmpty()) throw new ApiException("没有收到背景图数据", 400, false, false, false);
                try {
                    byte[] raw = Base64.decode(b64, Base64.DEFAULT);
                    if (raw.length == 0) throw new ApiException("背景图内容为空", 400, false, false, false);
                    if (raw.length > 12 * 1024 * 1024) throw new ApiException("图片超过 12MB 限制", 400, false, false, false);
                } catch (IllegalArgumentException e) {
                    throw new ApiException("背景图数据无效", 400, false, false, false);
                }
                String token = "local-" + System.currentTimeMillis();
                store.kvSet("ui_bg", b64);
                JsonObject ui = uiJson();
                ui.addProperty("bgImage", token);
                store.kvSet("ui_json", ui.toString());
                JsonObject out = new JsonObject();
                out.addProperty("ok", true);
                out.addProperty("bgImage", token);
                out.add("ui", ui);
                return out.toString();
            }
            if ("DELETE /api/settings/ui/background".equals(method + " " + path)) {
                store.kvSet("ui_bg", "");
                JsonObject ui = uiJson();
                ui.addProperty("bgImage", "");
                store.kvSet("ui_json", ui.toString());
                JsonObject out = new JsonObject();
                out.addProperty("ok", true);
                out.add("ui", ui);
                return out.toString();
            }
            if ("POST /api/settings/pan115".equals(method + " " + path)) {
                pan115.setCookie(str(body, "cookie"));
                return "{\"ok\":true}";
            }
            if ("GET /api/local/status".equals(method + " " + path)) return localStatus();
            if ("POST /api/local/configure".equals(method + " " + path)) {
                configure(fieldOrNull(body, "strmServer"), fieldOrNull(body, "strmKey"),
                        fieldOrNull(body, "strmDir"), fieldOrNull(body, "cueBase"),
                        fieldOrNull(body, "cueToken"), fieldOrNull(body, "mount"));
                return localStatus();
            }
            if ("POST /api/local/115/login".equals(method + " " + path)) {
                pan115.setCookie(str(body, "cookie"));
                return localStatus();
            }
            if ("POST /api/local/115/logout".equals(method + " " + path)) {
                pan115.logout();
                qrSession = null;
                qrSessions.clear();
                return localStatus();
            }
            if ("POST /api/local/115/qr/start".equals(method + " " + path)) {
                qrSession = pan115.qrStart(str(body, "app"));
                byte[] png = pan115.qrImage(qrSession);
                JsonObject o = new JsonObject();
                o.addProperty("status", "waiting");
                o.addProperty("image", Base64.encodeToString(png, Base64.NO_WRAP));
                return o.toString();
            }
            if ("POST /api/local/115/qr/poll".equals(method + " " + path)) {
                if (qrSession == null) throw new IOException("请先获取 115 登录二维码");
                String st = pan115.qrPoll(qrSession);
                if ("confirmed".equals(st) || "expired".equals(st) || "cancelled".equals(st)) qrSession = null;
                return "{\"status\":" + GSON.toJson(st) + ",\"loggedIn\":" + pan115.isLoggedIn() + "}";
            }
            if ("GET /api/115/qrcode/channels".equals(method + " " + path)) return qrChannelsJson().toString();
            if ("POST /api/115/qrcode/start".equals(method + " " + path)) return startServerQr(body);
            if ("GET /api/115/qrcode/status".equals(method + " " + path)) return qrStatus(query);
            if ("GET /api/115/qrcode/image".equals(method + " " + path)) {
                throw new ApiException("本地模式二维码图片通过引擎直接读取", 400, false, false, false);
            }
            if ("GET /api/115/account".equals(method + " " + path)) return account115();
            if ("POST /api/115/logout".equals(method + " " + path)) {
                pan115.logout();
                qrSessions.clear();
                qrSession = null;
                return "{\"ok\":true}";
            }
            if ("POST /api/local/sync".equals(method + " " + path)) {
                int done = reconcileTasks();
                return "{\"done\":" + done + ",\"items\":" + libraryItems() + "}";
            }
            if ("POST /api/local/strm".equals(method + " " + path)) {
                int done = 0;
                for (LocalStore.Item it : store.listAll()) {
                    if (!"finished".equals(it.status)) continue;
                    try {
                        writeStrm(it);
                        store.upsert(it);
                        done++;
                    } catch (IOException ignored) {
                    }
                }
                return "{\"done\":" + done + "}";
            }
            if ("GET /api/local/library".equals(method + " " + path)) return library();
            if ("POST /api/resources/find".equals(method + " " + path)) return findResources(body);
            if ("POST /api/resources/link".equals(method + " " + path)) return resolveLink(body);
            if ("POST /api/offline/push".equals(method + " " + path)) return pushOffline(body);
            if ("POST /api/transfer".equals(method + " " + path)) return transfer(body);
            if ("GET /api/library".equals(method + " " + path)) return library(query);
            if ("GET /api/library/status".equals(method + " " + path)) return libraryStatus();
            if ("POST /api/library/merge-versions".equals(method + " " + path)) return mergeVersions();
            if (path.startsWith("/api/library/") && path.endsWith("/versions") && "GET".equals(method)) {
                String id = path.substring("/api/library/".length(), path.length() - "/versions".length());
                return libraryVersions(id);
            }
            if ("POST /api/library/delete".equals(method + " " + path)) return deleteLibrary(body);
            if (path.startsWith("/api/library/") && path.endsWith("/strm") && "POST".equals(method)) {
                String id = path.substring("/api/library/".length(), path.length() - "/strm".length()).split("/")[0];
                LocalStore.Item it = store.get(id);
                if (it == null) throw new ApiException("本地库中不存在该条目", 404, false, false, false);
                writeStrm(it);
                store.upsert(it);
                return "{\"ok\":true,\"message\":\"STRM 已更新\"}";
            }
            if ("GET /api/transfers".equals(method + " " + path)) return "{\"items\":[],\"total\":0}";
            if ("GET /api/about".equals(method + " " + path)) {
                JsonObject o = new JsonObject();
                o.addProperty("version", "local");
                o.addProperty("goVersion", "");
                o.addProperty("platform", "android-local");
                o.addProperty("mount", getMount());
                o.addProperty("categoryMode", "moviepilot");
                o.addProperty("strmDir", getStrmDir());
                o.addProperty("libraryCount", store.listAll().size());
                JsonObject db = new JsonObject();
                db.addProperty("engine", "SQLite");
                db.addProperty("path", ctx.getDatabasePath("metastream_local.db").getAbsolutePath());
                o.add("database", db);
                o.add("recentTransfers", new JsonArray());
                return o.toString();
            }
            if ("GET /api/meta".equals(method + " " + path)) return media.metaJson();
            if ("GET /api/search".equals(method + " " + path)) return media.search(q(query, "q", ""));
            if ("GET /api/detail".equals(method + " " + path)) return media.detail(query);
            if ("GET /api/discover".equals(method + " " + path)) return media.discover(query);
            if ("POST /api/settings/tmdb".equals(method + " " + path)) {
                String res = media.saveTmdb(body);
                resetLibraryMetaFlags();
                ensureLibraryMeta();
                return res;
            }
            if ("POST /api/tmdb/ping".equals(method + " " + path)) return media.tmdbPing();
            if ("POST /api/settings/library".equals(method + " " + path)) return saveLibraryConfig(body);
            if ("POST /api/library/organize-strm".equals(method + " " + path)) return organizeStrm();
            if ("POST /api/settings/play".equals(method + " " + path)) return saveLocalPlay(body);
            if ("GET /api/local/logs".equals(method + " " + path)) return localLogs(query);
            if ("DELETE /api/local/logs".equals(method + " " + path)) { store.kvSet("local_logs", "[]"); return "{\"ok\":true}"; }
            if ("GET /api/autoplan".equals(method + " " + path)) return autoplanGet();
            if ("POST /api/autoplan".equals(method + " " + path)) return autoplanSave(body);
            if ("POST /api/autoplan/rules".equals(method + " " + path)) return autoplanAddRule(body);
            if ("GET /api/autoplan/progress".equals(method + " " + path)) return autoplanStatusJson();
            if ("POST /api/autoplan/run".equals(method + " " + path)) return autoplanRun();
            if ("POST /api/autoplan/stop".equals(method + " " + path)) { apStop = true; return "{\"ok\":true}"; }
            if ("POST /api/autoplan/seen/clear".equals(method + " " + path)) { store.kvSet("autoplan_seen", "[]"); return "{\"ok\":true}"; }
            if (path.startsWith("/api/library/") && "DELETE".equals(method)) {
                String id = path.substring("/api/library/".length()).split("/")[0];
                LocalStore.Item it = store.get(id);
                if (it != null && !it.strmPath.isEmpty()) {
                    File f = new File(it.strmPath);
                    if (f.exists()) f.delete();
                }
                store.delete(id);
                return "{\"ok\":true}";
            }
            if (path.startsWith("/api/play/") && path.endsWith("/info")) {
                String id = path.substring("/api/play/".length(), path.length() - "/info".length()).split("/")[0];
                return playInfo(id, query);
            }
            if (path.startsWith("/api/play/") && path.endsWith("/direct")) {
                String id = path.substring("/api/play/".length(), path.length() - "/direct".length()).split("/")[0];
                boolean fresh = "1".equals(q(query, "fresh", ""));
                String url = localDirectUrl(id, fresh);
                JsonObject o = new JsonObject();
                o.addProperty("url", url);
                return o.toString();
            }
            if (path.startsWith("/api/library/") && path.endsWith("/progress") && "POST".equals(method)) {
                String id = path.substring("/api/library/".length(), path.length() - "/progress".length()).split("/")[0];
                JsonObject pr = new JsonObject();
                double pos = dblOf(body, "pos");
                double dur = dblOf(body, "duration");
                pr.addProperty("pos", pos);
                pr.addProperty("duration", dur);
                store.kvSet("progress_" + id, pr.toString());
                LocalStore.Item pit = store.get(id);
                if (pit != null) {
                    pit.playPos = pos;
                    if (dur > 0) pit.duration = dur;
                    pit.lastPlayed = System.currentTimeMillis();
                    store.upsert(pit);
                }
                return "{\"ok\":true}";
            }
            if (path.startsWith("/api/play/") && path.endsWith("/subtitles/search")) {
                JsonObject o = new JsonObject();
                o.addProperty("keyConfigured", false);
                o.add("results", new JsonArray());
                o.addProperty("total", 0);
                o.addProperty("message", "本地独立模式未配置字幕服务，可在播放器中选择内嵌字幕");
                return o.toString();
            }
            if ("POST /api/subtitles/download".equals(method + " " + path) || "POST /api/subtitles/fetch-url".equals(method + " " + path)) {
                throw new ApiException("本地独立模式暂不支持在线字幕下载，请使用内嵌字幕", 400, false, false, false);
            }
            throw new ApiException("本地模式暂不支持该接口：" + method + " " + path, 404, false, false, false);
        } catch (ApiException e) {
            throw e;
        } catch (IOException e) {
            // 统一加「本机：」前缀，便于一眼区分是 App 本机独立模式还是服务端返回的错误。
            String m = e.getMessage() == null ? "本地模式请求失败" : e.getMessage();
            throw new ApiException("本机：" + m, 502, false, false, false);
        } catch (RuntimeException e) {
            throw new ApiException(ApiClient.safeMessage(e), 500, false, false, false);
        }
    }

    // ---- local logs (ring buffer in kv) ----

    private static final int MAX_LOCAL_LOGS = 400;

    public synchronized void addLog(String level, String category, String message) {
        try {
            JsonArray arr = new JsonArray();
            try {
                JsonElement el = JsonParser.parseString(store.kvGet("local_logs", "[]"));
                if (el.isJsonArray()) arr = el.getAsJsonArray();
            } catch (RuntimeException ignored) {
            }
            JsonObject o = new JsonObject();
            o.addProperty("time", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()));
            o.addProperty("level", level == null ? "INFO" : level.toUpperCase(Locale.ROOT));
            o.addProperty("category", category == null ? "system" : category);
            o.addProperty("message", message == null ? "" : message);
            arr.add(o);
            JsonArray keep = new JsonArray();
            int from = Math.max(0, arr.size() - MAX_LOCAL_LOGS);
            for (int i = from; i < arr.size(); i++) keep.add(arr.get(i));
            store.kvSet("local_logs", keep.toString());
        } catch (RuntimeException ignored) {
        }
    }

    private String localLogs(Map<String, String> query) {
        String level = q(query, "level", "").toUpperCase(Locale.ROOT);
        String cat = q(query, "category", "");
        String search = q(query, "q", "").toLowerCase(Locale.ROOT);
        int limit = 200, offset = 0;
        try { limit = Math.max(1, Integer.parseInt(q(query, "limit", "200"))); } catch (RuntimeException ignored) {}
        try { offset = Math.max(0, Integer.parseInt(q(query, "offset", "0"))); } catch (RuntimeException ignored) {}
        JsonArray all = new JsonArray();
        try {
            JsonElement el = JsonParser.parseString(store.kvGet("local_logs", "[]"));
            if (el.isJsonArray()) all = el.getAsJsonArray();
        } catch (RuntimeException ignored) {
        }
        JsonArray items = new JsonArray();
        int total = 0;
        for (int i = all.size() - 1; i >= 0; i--) {
            JsonObject o = all.get(i).getAsJsonObject();
            if (!level.isEmpty() && !level.equals(str(o, "level").toUpperCase(Locale.ROOT))) continue;
            if (!cat.isEmpty() && !cat.equals(str(o, "category"))) continue;
            if (!search.isEmpty() && !str(o, "message").toLowerCase(Locale.ROOT).contains(search)) continue;
            if (total >= offset && items.size() < limit) items.add(o);
            total++;
        }
        JsonObject out = new JsonObject();
        out.add("items", items);
        out.addProperty("total", total);
        out.addProperty("limit", limit);
        out.addProperty("offset", offset);
        return out.toString();
    }

    // ---- local dirs / library settings ----

    private String saveLibraryConfig(JsonObject body) {
        String mount = str(body, "mount").trim();
        if (!mount.isEmpty()) store.kvSet("mount", mount);
        if (body != null && body.has("categoryMode")) store.kvSet("category_mode", str(body, "categoryMode").trim());
        if (body != null && body.has("strmDir") && !body.get("strmDir").isJsonNull()) {
            String sd = str(body, "strmDir").trim();
            store.kvSet("strm_dir", sd.isEmpty() ? defaultStrmDir : sd);
        }
        addLog("INFO", "library", "目录配置已保存：挂载目录 " + getMount() + "，分类模式 " + getCategoryMode());
        return "{\"ok\":true,\"mount\":" + GSON.toJson(getMount()) + ",\"categoryMode\":" + GSON.toJson(getCategoryMode()) + "}";
    }

    public String getCategoryMode() {
        String m = store.kvGet("category_mode", "");
        return m == null || m.isEmpty() ? "moviepilot" : m;
    }

    private String organizeStrm() {
        int updated = 0;
        for (LocalStore.Item it : store.listAll()) {
            try {
                writeStrm(it);
                store.upsert(it);
                updated++;
            } catch (IOException ignored) {
            }
        }
        addLog("INFO", "library", "已整理 " + updated + " 个 STRM 文件");
        JsonObject o = new JsonObject();
        o.addProperty("ok", true);
        o.addProperty("updated", updated);
        o.addProperty("root", getStrmDir());
        return o.toString();
    }

    private String saveLocalPlay(JsonObject body) {
        if (body != null) {
            if (body.has("publicUrl")) store.kvSet("strm_server", str(body, "publicUrl").trim().replaceAll("/+$", ""));
            if (body.has("strmDir")) store.kvSet("strm_dir", str(body, "strmDir").trim().isEmpty() ? defaultStrmDir : str(body, "strmDir").trim());
            if (body.has("quality")) store.kvSet("local_play_quality", str(body, "quality"));
        }
        return "{\"ok\":true}";
    }

    // ---- local auto plan ----

    private static final String DEFAULT_AUTOPLAN = "{\"enabled\":false,\"intervalSec\":300,\"scanIntervalSec\":600,\"maxPerRun\":3,\"onlyMissing\":true,\"dryRun\":false,\"rules\":[],\"priority\":{}}";
    private volatile boolean apRunning = false;
    private volatile boolean apStop = false;
    private volatile String apStage = "", apCurrent = "", apLastRunAt = "", apNextRunAt = "", apLastResult = "";
    private volatile int apScanned = 0, apTransferred = 0, apSkipped = 0, apFailed = 0, apTotal = 0, apProcessed = 0;
    private final List<JsonObject> apHistory = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final ExecutorService apPool = Executors.newSingleThreadExecutor();

    private JsonObject autoplanConfig() {
        try {
            JsonElement el = JsonParser.parseString(store.kvGet("autoplan_config", DEFAULT_AUTOPLAN));
            if (el.isJsonObject()) return el.getAsJsonObject();
        } catch (RuntimeException ignored) {
        }
        return parseOrEmpty(DEFAULT_AUTOPLAN);
    }

    private String autoplanStatusJson() {
        JsonObject st = new JsonObject();
        st.addProperty("running", apRunning);
        st.addProperty("stage", apStage);
        st.addProperty("current", apCurrent);
        st.addProperty("total", apTotal);
        st.addProperty("processed", apProcessed);
        st.addProperty("scanned", apScanned);
        st.addProperty("transferred", apTransferred);
        st.addProperty("skipped", apSkipped);
        st.addProperty("failed", apFailed);
        st.addProperty("cachedSkip", 0);
        st.addProperty("queueLen", 0);
        st.addProperty("lastRunAt", apLastRunAt);
        st.addProperty("nextRunAt", apNextRunAt);
        st.addProperty("lastResult", apLastResult);
        JsonArray hist = new JsonArray();
        int n = 0;
        for (int i = apHistory.size() - 1; i >= 0 && n < 30; i--, n++) hist.add(apHistory.get(i));
        st.add("history", hist);
        return st.toString();
    }

    private String autoplanGet() {
        JsonObject out = new JsonObject();
        out.add("config", autoplanConfig());
        JsonObject st = parseOrEmpty(autoplanStatusJson());
        out.add("status", st);
        out.addProperty("seenCount", 0);
        return out.toString();
    }

    private String autoplanSave(JsonObject body) {
        JsonObject cfg = autoplanConfig();
        if (body != null) {
            for (Map.Entry<String, JsonElement> e : body.entrySet()) cfg.add(e.getKey(), e.getValue());
        }
        store.kvSet("autoplan_config", cfg.toString());
        return "{\"ok\":true,\"config\":" + cfg + "}";
    }

    private String autoplanAddRule(JsonObject body) {
        JsonObject cfg = autoplanConfig();
        JsonArray rules = cfg.has("rules") && cfg.get("rules").isJsonArray() ? cfg.getAsJsonArray("rules") : new JsonArray();
        JsonObject rule = body == null ? new JsonObject() : body.deepCopy();
        if (!rule.has("id") || str(rule, "id").isEmpty()) {
            rule.addProperty("id", "r" + System.currentTimeMillis());
        }
        if (rule.has("name") && str(rule, "name").isEmpty()) rule.addProperty("name", "自动规则 " + (rules.size() + 1));
        rules.add(rule);
        cfg.add("rules", rules);
        store.kvSet("autoplan_config", cfg.toString());
        return "{\"ok\":true}";
    }

    private void apHistoryAdd(String title, String ruleName, String action, String reason, String kind) {
        JsonObject h = new JsonObject();
        h.addProperty("title", title == null ? "" : title);
        h.addProperty("ruleName", ruleName == null ? "" : ruleName);
        h.addProperty("action", action == null ? "" : action);
        h.addProperty("reason", reason == null ? "" : reason);
        h.addProperty("kind", kind == null ? "" : kind);
        h.addProperty("at", new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(new Date()));
        apHistory.add(h);
        while (apHistory.size() > 60) apHistory.remove(0);
    }

    private String autoplanRun() {
        if (apRunning) return "{\"ok\":true,\"running\":true}";
        final JsonObject cfg = autoplanConfig();
        apStop = false;
        apRunning = true;
        apScanned = apTransferred = apSkipped = apFailed = 0;
        apTotal = apProcessed = 0;
        apStage = "准备中";
        apCurrent = "";
        apLastResult = "";
        apLastRunAt = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(new Date());
        final boolean dryRun = cfg.has("dryRun") && cfg.get("dryRun").isJsonPrimitive() && cfg.get("dryRun").getAsBoolean();
        final int maxPerRun = cfg.has("maxPerRun") && cfg.get("maxPerRun").isJsonPrimitive() ? Math.max(1, cfg.get("maxPerRun").getAsInt()) : 3;
        final boolean onlyMissing = !cfg.has("onlyMissing") || cfg.get("onlyMissing").getAsBoolean();
        final JsonArray rules = cfg.has("rules") && cfg.get("rules").isJsonArray() ? cfg.getAsJsonArray("rules") : new JsonArray();
        addLog("INFO", "autoplan", "本地自动转存开始执行，共 " + rules.size() + " 条规则");
        apPool.execute(() -> {
            try {
                int done = 0;
                for (int ri = 0; ri < rules.size() && !apStop; ri++) {
                    if (!rules.get(ri).isJsonObject()) continue;
                    JsonObject rule = rules.get(ri).getAsJsonObject();
                    if (rule.has("enabled") && rule.get("enabled").isJsonPrimitive() && !rule.get("enabled").getAsBoolean()) continue;
                    String ruleName = str(rule, "name");
                    String source = str(rule, "source").isEmpty() ? "tmdb" : str(rule, "source");
                    String mediaType = "tv".equals(str(rule, "mediaType")) ? "tv" : "movie";
                    apStage = "扫描规则：" + ruleName;
                    Map<String, String> qd = new LinkedHashMap<>();
                    qd.put("source", source);
                    qd.put("type", mediaType);
                    qd.put("category", str(rule, "category").isEmpty() ? "all" : str(rule, "category"));
                    qd.put("page", "1");
                    for (String k : new String[]{"year", "genre", "region", "rating", "sort"}) {
                        if (!str(rule, k).isEmpty()) qd.put(k, str(rule, k));
                    }
                    JsonArray candItems = new JsonArray();
                    try {
                        JsonObject dr = parseOrEmpty(media.discover(qd));
                        if (dr.has("items") && dr.get("items").isJsonArray()) candItems = dr.getAsJsonArray("items");
                    } catch (IOException e) {
                        apFailed++;
                        apHistoryAdd("", ruleName, "failed", "发现页扫描失败：" + e.getMessage(), "rule");
                        continue;
                    }
                    apTotal += candItems.size();
                    int maxItems = rule.has("maxItems") && rule.get("maxItems").isJsonPrimitive() ? Math.max(1, rule.get("maxItems").getAsInt()) : 5;
                    int accepted = 0;
                    for (int ii = 0; ii < candItems.size() && accepted < maxItems && done < maxPerRun && !apStop; ii++) {
                        if (!candItems.get(ii).isJsonObject()) continue;
                        JsonObject item = candItems.get(ii).getAsJsonObject();
                        apCurrent = str(item, "title");
                        apScanned++;
                        if (onlyMissing && inLibraryByTitle(apCurrent)) {
                            apSkipped++;
                            apProcessed++;
                            continue;
                        }
                        accepted++;
                        if (dryRun) {
                            apTransferred++;
                            apProcessed++;
                            done++;
                            apHistoryAdd(apCurrent, ruleName, "dry-run", "命中条件（试运行，不实际转存）", str(item, "mediaType"));
                            continue;
                        }
                        JsonObject fbody = new JsonObject();
                        fbody.addProperty("title", str(item, "title"));
                        fbody.addProperty("originalTitle", str(item, "originalTitle"));
                        fbody.addProperty("mediaType", mediaType);
                        fbody.addProperty("year", str(item, "year"));
                        fbody.addProperty("tmdbId", item.has("id") ? item.get("id").getAsInt() : 0);
                        fbody.addProperty("season", "tv".equals(mediaType) ? 1 : 0);
                        fbody.addProperty("sourceName", source);
                        JsonArray resources;
                        try {
                            JsonObject fr = parseOrEmpty(findResources(fbody));
                            resources = extractResources(fr);
                        } catch (Exception e) {
                            apFailed++;
                            apProcessed++;
                            apHistoryAdd(apCurrent, ruleName, "failed", "查找资源失败：" + e.getMessage(), mediaType);
                            continue;
                        }
                        boolean ok = false;
                        String lastReason = "没有找到 115 资源";
                        for (JsonElement re : resources) {
                            if (!re.isJsonObject()) continue;
                            JsonObject res = re.getAsJsonObject();
                            String link = str(res, "share_link");
                            if (link.isEmpty()) continue;
                            if (!link.toLowerCase(Locale.ROOT).startsWith("http")) continue;
                            JsonObject tb = fbody.deepCopy();
                            tb.addProperty("shareLink", link);
                            tb.addProperty("receiveCode", str(res, "extraction_code"));
                            tb.addProperty("title", apCurrent);
                            if ("tv".equals(mediaType)) {
                                try {
                                    int eps = Integer.parseInt(str(item, "episodes"));
                                    if (eps > 0) tb.addProperty("totalEpisodes", eps);
                                } catch (RuntimeException ignored) {
                                }
                            }
                            try {
                                JsonObject tr = parseOrEmpty(transfer(tb));
                                if (tr.has("skipped") && tr.get("skipped").isJsonPrimitive() && tr.get("skipped").getAsBoolean()) {
                                    lastReason = str(tr, "reason").isEmpty() ? "精确匹配未命中，已跳过" : str(tr, "reason");
                                    continue;
                                }
                                ok = true;
                                break;
                            } catch (Exception e) {
                                lastReason = e.getMessage() == null ? "转存失败" : e.getMessage();
                            }
                        }
                        apProcessed++;
                        if (ok) {
                            apTransferred++;
                            done++;
                            apHistoryAdd(apCurrent, ruleName, "transferred", "已自动转存并写入本地影视库", mediaType);
                        } else {
                            apSkipped++;
                            apHistoryAdd(apCurrent, ruleName, "skipped", lastReason, mediaType);
                        }
                    }
                }
                apLastResult = "扫描 " + apScanned + "，转存 " + apTransferred + "，跳过 " + apSkipped + "，失败 " + apFailed + (apStop ? "（已手动停止）" : "");
                apStage = "";
                apCurrent = "";
                addLog("INFO", "autoplan", "本地自动转存结束：" + apLastResult);
            } catch (Exception e) {
                apLastResult = "执行异常：" + (e.getMessage() == null ? "未知错误" : e.getMessage());
                addLog("ERROR", "autoplan", apLastResult);
            } finally {
                apRunning = false;
                apStage = "";
                apCurrent = "";
            }
        });
        return "{\"ok\":true,\"running\":true}";
    }

    private boolean inLibraryByTitle(String title) {
        String n = LocalSharePick.normTitle(title);
        if (n.isEmpty()) return false;
        for (LocalStore.Item it : store.listAll()) {
            if (n.equals(LocalSharePick.normTitle(it.title))) return true;
        }
        return false;
    }

    private static JsonArray extractResources(JsonObject findResult) {
        JsonArray out = new JsonArray();
        if (findResult == null) return out;
        if (findResult.has("candidates") && findResult.get("candidates").isJsonArray()) {
            for (JsonElement ce : findResult.getAsJsonArray("candidates")) {
                if (!ce.isJsonObject()) continue;
                JsonObject c = ce.getAsJsonObject();
                if (c.has("resources") && c.get("resources").isJsonArray()) {
                    for (JsonElement re : c.getAsJsonArray("resources")) out.add(re);
                }
            }
        }
        return out;
    }

    // ---- local playback (115 CDN direct, no server needed) ----

    private final Map<String, String[]> directCache = new ConcurrentHashMap<>();

    /**
     * A pending cloud-download placeholder whose task is no longer listed: look for the real
     * files in its target folder (or anywhere on the drive) and promote them into the library.
     * Returns the first imported item, or null when nothing is found yet.
     */
    private LocalStore.Item promotePending(LocalStore.Item it) {
        String folder = folderOf(it.panPath);
        List<RecVideo> videos = new ArrayList<>();
        try {
            String cid = pan115.resolveCid(folder, false);
            videos = waitForVideos(cid);
        } catch (IOException ignored) {
        }
        if (videos.isEmpty()) videos = searchTaskVideos(it.title, it.fileName);
        if (videos.isEmpty()) return null;
        List<LocalStore.Item> imported = importVideos(folder, videos, it.title, it.mediaType,
                it.tmdbId, it.year, it.season, it);
        if (imported.isEmpty()) return null;
        if (it.strmPath != null && !it.strmPath.isEmpty()) {
            try { new File(it.strmPath).delete(); } catch (RuntimeException ignored) {}
        }
        store.delete(it.id);
        addLog("INFO", "offline", "115 云下载已完成并入库 " + imported.size() + " 个文件：" + it.title);
        return imported.get(0);
    }

    private String localDirectUrl(String itemId, boolean fresh) throws IOException {
        LocalStore.Item it = store.get(itemId);
        if (it == null) throw new IOException("本地库中不存在该条目");
        if (!"finished".equals(it.status) && it.magnet != null && !it.magnet.isEmpty()) {
            // 云下载条目：先尝试同步一次，完成了就用真实文件替换占位条目。
            try {
                reconcileTasks();
            } catch (IOException ignored) {
            }
            LocalStore.Item again = store.get(itemId);
            if (again == null) throw new IOException("该条目已重新入库，请返回影视库刷新后播放");
            it = again;
            if (!"finished".equals(it.status)) {
                // 任务列表里可能已经查不到该任务（完成太久或被清理），但文件其实已经落地：
                // 直接看目标目录 / 全盘搜索，找到真实视频就用它播放。
                LocalStore.Item promoted = promotePending(it);
                if (promoted != null) {
                    it = promoted;
                }
            }
            if (!"finished".equals(it.status)) {
                throw new IOException("115 云下载尚未完成，暂时无法播放；下载完成后打开影视库会自动入库");
            }
        }
        String pc = resolvePickCode(it);
        if (!fresh) {
            String[] c = directCache.get(pc);
            if (c != null && Long.parseLong(c[1]) > System.currentTimeMillis()) return c[0];
        }
        Local115.DownInfo d;
        try {
            d = pan115.downURL(pc);
        } catch (IOException e) {
            // 取码可能已失效（例如文件被移动）：重新按目录查找一次再试。
            it.pickCode = "";
            store.upsert(it);
            pc = resolvePickCode(it);
            d = pan115.downURL(pc);
        }
        if (d == null || d.url == null || d.url.isEmpty()) throw new IOException("115 未返回播放直链");
        directCache.put(pc, new String[]{d.url, String.valueOf(System.currentTimeMillis() + 10 * 60 * 1000L)});
        return d.url;
    }

    /**
     * Resolves the 115 pickCode for a library item and repairs stale records on the way:
     * stored pickCode → exact path → loose match inside the item's folder / title folder.
     * Older builds wrote placeholder file names (e.g. "标题.mkv") that do not exist in 115,
     * so playback must be able to find the real file by itself.
     */
    String resolvePickCode(LocalStore.Item it) throws IOException {
        String pc = it.pickCode == null ? "" : it.pickCode.trim();
        if (!pc.isEmpty()) return pc;
        String want = it.fileName == null ? "" : it.fileName.trim();
        try {
            pc = pan115.pickCodeForPath(it.panPath);
            if (pc != null && !pc.isEmpty()) {
                it.pickCode = pc;
                store.upsert(it);
                return pc;
            }
        } catch (IOException ignored) {
        }
        for (String dir : candidateDirs(it)) {
            List<Local115.Located> videos;
            try {
                videos = pan115.videosUnderPath(dir, 4);
            } catch (IOException | RuntimeException e) {
                continue;
            }
            if (videos.isEmpty()) continue;
            Local115.Located hit = matchVideo(videos, it);
            if (hit == null) continue;
            it.fileName = hit.entry.name;
            it.panPath = Local115.normalizePath(dir + "/" + hit.relPath);
            it.pickCode = hit.entry.pickCode == null ? "" : hit.entry.pickCode.trim();
            if (hit.entry.size > 0) it.size = hit.entry.size;
            it.status = "finished";
            store.upsert(it);
            try {
                writeStrm(it);
            } catch (IOException ignored) {
            }
            addLog("INFO", "play", "已自动修正本地条目：" + it.title + " → " + it.fileName);
            return it.pickCode;
        }
        // 最后兜底：目录可能被改名/移动，或旧版本把文件转存到了别的目录。
        // 直接在整个 115 网盘里按文件名 / 标题搜索，找到带 pickCode 的视频就修正本地记录。
        Local115.Located searched = searchLibraryVideo(it);
        if (searched != null) {
            applyRepair(it, searched, folderOf(it.panPath));
            addLog("INFO", "play", "已通过 115 搜索修正本地条目：" + it.title + " → " + it.fileName);
            return it.pickCode;
        }
        throw new IOException("115 网盘中找不到文件：" + (want.isEmpty() ? it.title : want)
                + "（已按路径、目录和全盘搜索查找；可在影视库删除该条目后重新转存）");
    }

    /** Searches the whole 115 drive for the real video belonging to a stale library item. */
    private Local115.Located searchLibraryVideo(LocalStore.Item it) {
        java.util.LinkedHashSet<String> keys = new java.util.LinkedHashSet<>();
        String fn = it.fileName == null ? "" : it.fileName.trim();
        String title = it.title == null ? "" : it.title.trim();
        if (!fn.isEmpty()) {
            keys.add(fn);
            String noExt = trimExt(fn);
            if (!noExt.isEmpty()) keys.add(noExt);
        }
        if (!title.isEmpty()) {
            keys.add(title);
            keys.add(safeName(title));
        }
        for (String kw : keys) {
            if (kw.isEmpty()) continue;
            List<Local115.FileEntry> entries;
            try {
                entries = pan115.searchFiles(kw);
            } catch (IOException | RuntimeException e) {
                continue;
            }
            List<Local115.Located> videos = new ArrayList<>();
            for (Local115.FileEntry e : entries) {
                if (e == null || e.isDir || e.name == null || e.name.isEmpty()) continue;
                if (!isVideoName(e.name)) continue;
                if (e.pickCode == null || e.pickCode.trim().isEmpty()) continue;
                Local115.Located l = new Local115.Located();
                l.entry = e;
                l.relPath = e.name;
                videos.add(l);
            }
            if (videos.isEmpty()) continue;
            Local115.Located hit = matchVideo(videos, it);
            if (hit != null) return hit;
        }
        return null;
    }

    private void applyRepair(LocalStore.Item it, Local115.Located hit, String dir) {
        it.fileName = hit.entry.name;
        it.panPath = Local115.normalizePath(dir + "/" + hit.relPath);
        it.pickCode = hit.entry.pickCode == null ? "" : hit.entry.pickCode.trim();
        if (hit.entry.size > 0) it.size = hit.entry.size;
        it.status = "finished";
        store.upsert(it);
        try {
            writeStrm(it);
        } catch (IOException ignored) {
        }
    }

    private List<String> candidateDirs(LocalStore.Item it) {
        java.util.LinkedHashSet<String> dirs = new java.util.LinkedHashSet<>();
        String p = Local115.normalizePath(it.panPath);
        dirs.add(folderOf(p));
        String category = "tv".equals(it.mediaType) ? "电视剧" : "电影";
        String title = it.title == null ? "" : it.title.trim();
        if (!title.isEmpty()) {
            dirs.add("/" + getMount() + "/" + category + "/" + safeName(title));
            dirs.add("/" + getMount() + "/" + category + "/" + title);
        }
        dirs.remove("/");
        return new ArrayList<>(dirs);
    }

    private static Local115.Located matchVideo(List<Local115.Located> videos, LocalStore.Item it) {
        String want = it.fileName == null ? "" : it.fileName.trim();
        if (!want.isEmpty()) {
            for (Local115.Located l : videos) {
                if (want.equals(l.entry.name)) return l;
            }
            for (Local115.Located l : videos) {
                if (want.equalsIgnoreCase(l.entry.name == null ? "" : l.entry.name.trim())) return l;
            }
            String nw = Fmt.normTitle(trimExt(want));
            for (Local115.Located l : videos) {
                if (!nw.isEmpty() && nw.equals(Fmt.normTitle(trimExt(l.entry.name)))) return l;
            }
            int wantEp = LocalSharePick.parseSeasonEpisode(want)[1];
            if (wantEp > 0) {
                Local115.Located best = null;
                for (Local115.Located l : videos) {
                    if (LocalSharePick.parseSeasonEpisode(l.entry.name)[1] != wantEp) continue;
                    if (best == null || l.entry.size > best.entry.size) best = l;
                }
                if (best != null) return best;
            }
        }
        if (videos.size() == 1) return videos.get(0);
        String nt = Fmt.normTitle(it.title == null ? "" : it.title);
        if (!nt.isEmpty()) {
            Local115.Located best = null;
            int hits = 0;
            for (Local115.Located l : videos) {
                String nn = Fmt.normTitle(l.entry.name);
                if (nn.isEmpty() || !nn.contains(nt)) continue;
                hits++;
                if (best == null || l.entry.size > best.entry.size) best = l;
            }
            if (best != null && hits == 1) return best;
        }
        return null;
    }

    private static String trimExt(String name) {
        String s = name == null ? "" : name.trim();
        int i = s.lastIndexOf('.');
        return i > 0 ? s.substring(0, i) : s;
    }

    private String playInfo(String id, Map<String, String> query) throws IOException {
        LocalStore.Item it = store.get(id);
        if (it == null) throw new IOException("本地库中不存在该条目");
        boolean fresh = "1".equals(q(query, "fresh", ""));
        String directUrl = localDirectUrl(id, fresh);
        JsonObject o = new JsonObject();
        o.addProperty("id", it.id);
        o.addProperty("title", it.title);
        o.addProperty("fileName", it.fileName);
        o.addProperty("mediaType", it.mediaType);
        o.addProperty("size", it.size);
        o.addProperty("mode", "direct");
        o.addProperty("playMode", "302");
        o.addProperty("canDirect", true);
        o.addProperty("canRelay", false);
        o.addProperty("directUrl", directUrl);
        o.addProperty("externalDirectUrl", directUrl);
        String strm = it.strmPath == null ? "" : it.strmPath;
        o.addProperty("strm", strm);
        // Position from local progress store.
        double pos = it.playPos > 0 ? it.playPos : 0;
        try {
            String ps = store.kvGet("progress_" + id, "");
            if (!ps.isEmpty()) {
                JsonObject po = JsonParser.parseString(ps).getAsJsonObject();
                if (po.has("pos") && po.get("pos").getAsDouble() > 0) pos = po.get("pos").getAsDouble();
            }
        } catch (RuntimeException ignored) {
        }
        o.addProperty("position", pos);
        o.addProperty("poster", it.poster == null ? "" : it.poster);
        o.addProperty("backdrop", it.backdrop == null ? "" : it.backdrop);
        if (it.year > 0) o.addProperty("year", it.year);
        if (it.overview != null && !it.overview.isEmpty()) o.addProperty("overview", it.overview);
        // probe != null so the player does not poll /info forever waiting for a server ffprobe.
        o.add("probe", new JsonObject());
        o.addProperty("probePending", false);
        o.addProperty("durationPending", false);
        // Series episode list from local library items sharing the same title.
        if ("tv".equals(it.mediaType)) {
            List<LocalStore.Item> eps = new ArrayList<>();
            for (LocalStore.Item x : store.listAll()) {
                if (!"tv".equals(x.mediaType)) continue;
                if (x.title == null || !x.title.equals(it.title)) continue;
                eps.add(x);
            }
            final String me = it.id;
            eps.sort((a, b) -> Integer.compare(LocalSharePick.parseSeasonEpisode(a.fileName)[1], LocalSharePick.parseSeasonEpisode(b.fileName)[1]));
            JsonArray arr = new JsonArray();
            String prevId = null, nextId = null;
            int idx = -1;
            for (int i = 0; i < eps.size(); i++) {
                LocalStore.Item e = eps.get(i);
                int[] se = LocalSharePick.parseSeasonEpisode(e.fileName);
                JsonObject ej = new JsonObject();
                ej.addProperty("id", e.id);
                ej.addProperty("season", se[0]);
                ej.addProperty("episode", se[1]);
                ej.addProperty("fileName", e.fileName);
                ej.addProperty("title", e.title);
                ej.addProperty("size", e.size);
                arr.add(ej);
                if (me.equals(e.id)) idx = i;
            }
            if (idx > 0) prevId = eps.get(idx - 1).id;
            if (idx >= 0 && idx < eps.size() - 1) nextId = eps.get(idx + 1).id;
            o.add("episodes", arr);
            o.addProperty("episodeCount", eps.size());
            o.addProperty("episodeIndex", idx);
            if (prevId != null) o.addProperty("prevId", prevId);
            if (nextId != null) o.addProperty("nextId", nextId);
            if (idx >= 0) {
                int[] se = LocalSharePick.parseSeasonEpisode(it.fileName);
                o.addProperty("season", se[0]);
                o.addProperty("episode", se[1]);
            }
        }
        List<JsonObject> vers = versionsFor(it);
        JsonArray va = new JsonArray();
        for (JsonObject v : vers) va.add(v);
        o.add("versions", va);
        o.addProperty("versionCount", vers.size());
        return o.toString();
    }

    private static double dblOf(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return 0;
        try {
            return o.get(key).getAsDouble();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private String bootstrap() {
        JsonObject o = new JsonObject();
        o.addProperty("version", "local");
        o.addProperty("mount", getMount());
        o.addProperty("categoryMode", getCategoryMode());
        o.addProperty("libraryCount", store.listAll().size());
        o.add("ui", uiJson());
        JsonObject cue = new JsonObject();
        cue.addProperty("baseUrl", store.kvGet("cue_base", ""));
        cue.addProperty("hasToken", !store.kvGet("cue_token", "").isEmpty());
        cue.addProperty("primary", CueGateway.PRIMARY);
        cue.addProperty("fallback", CueGateway.FALLBACK);
        o.add("cue", cue);
        o.add("tmdb", media.tmdbConfigJson());
        o.add("pansou", pansouSettingsJson());
        JsonObject pan = new JsonObject();
        pan.addProperty("hasCookie", pan115.isLoggedIn());
        pan.addProperty("cookie", pan115.getCookie());
        if (pan115.isLoggedIn()) {
            JsonObject acc = new JsonObject();
            acc.addProperty("userName", pan115.getAccount());
            pan.add("account", acc);
        } else {
            pan.add("account", com.google.gson.JsonNull.INSTANCE);
        }
        o.add("pan115", pan);
        o.add("autoPlan", autoplanConfig());
        JsonObject play = new JsonObject();
        play.addProperty("strmDir", getStrmDir());
        play.addProperty("publicUrl", getStrmServer());
        o.add("play", play);
        return o.toString();
    }

    // ---- theme / UI ----

    private JsonObject uiJson() {
        try {
            JsonElement el = JsonParser.parseString(store.kvGet("ui_json", DEFAULT_UI));
            if (el.isJsonObject()) {
                JsonObject o = el.getAsJsonObject();
                if (!o.has("theme")) o.addProperty("theme", "dark");
                if (!o.has("accent")) o.addProperty("accent", "#00c8a0");
                if (!o.has("bgColor")) o.addProperty("bgColor", "");
                if (!o.has("bgImage")) o.addProperty("bgImage", "");
                return o;
            }
        } catch (RuntimeException ignored) {
        }
        return parseOrEmpty(DEFAULT_UI);
    }

    private String saveUi(JsonObject body) {
        JsonObject cur = uiJson();
        String theme = str(body, "theme");
        String accent = str(body, "accent").toLowerCase(Locale.ROOT);
        if (!theme.isEmpty() && ("dark".equals(theme) || "light".equals(theme) || "system".equals(theme))) {
            cur.addProperty("theme", theme);
        }
        if (accent.matches("^#[0-9a-f]{6}$")) cur.addProperty("accent", accent);
        if (body != null && body.has("bgColor") && !body.get("bgColor").isJsonNull()) {
            cur.addProperty("bgColor", str(body, "bgColor").toLowerCase(Locale.ROOT));
        }
        // Local mode keeps the theme colour / accent only; background image upload is a server feature.
        store.kvSet("ui_json", cur.toString());
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.add("ui", cur);
        return out.toString();
    }

    // ---- PanSou settings ----

    private JsonObject pansouSettingsJson() {
        JsonObject o = new JsonObject();
        o.addProperty("baseUrl", getPansouBase());
        o.addProperty("effectiveBaseUrl", effectivePansouBase());
        o.addProperty("defaultBaseUrl", PansouClient.DEFAULT_BASE_URL);
        o.addProperty("hasToken", !getPansouToken().isEmpty());
        o.addProperty("disabled", isPansouDisabled());
        return o;
    }

    private String savePansou(JsonObject body) throws IOException {
        String base = str(body, "baseUrl").trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        if (!base.isEmpty() && !base.startsWith("http://") && !base.startsWith("https://")) {
            throw new IOException("PanSou 地址须以 http:// 或 https:// 开头");
        }
        boolean disabled = body != null && body.has("disabled") && !body.get("disabled").isJsonNull()
                && body.get("disabled").getAsBoolean();
        boolean clearToken = body != null && body.has("clearToken") && !body.get("clearToken").isJsonNull()
                && body.get("clearToken").getAsBoolean();
        String token = str(body, "token").trim();
        store.kvSet("pansou_base", base);
        // Blank token means "keep the saved one" so re-saving other fields never wipes auth.
        if (clearToken) store.kvSet("pansou_token", "");
        else if (!token.isEmpty()) store.kvSet("pansou_token", token);
        store.kvSet("pansou_disabled", disabled ? "1" : "");
        String effective = PansouClient.effectiveBase(base, disabled);
        String msg;
        if (effective.isEmpty()) msg = "PanSou 已禁用";
        else if (base.isEmpty()) msg = "PanSou 配置已保存，使用内置地址 " + effective;
        else msg = "PanSou 配置已保存";
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("saved", true);
        out.addProperty("message", msg);
        out.addProperty("effectiveBaseUrl", effective);
        return out.toString();
    }

    private String testPansou(JsonObject body) throws IOException {
        String base = getPansouBase();
        String token = getPansouToken();
        boolean disabled = isPansouDisabled();
        if (body != null) {
            String b = str(body, "baseUrl").trim();
            String t = str(body, "token").trim();
            if (!b.isEmpty()) { base = b; disabled = false; }
            if (!t.isEmpty()) token = t;
            if (body.has("disabled") && !body.get("disabled").isJsonNull()) disabled = body.get("disabled").getAsBoolean();
        }
        PansouClient cl = pansouOverride != null ? pansouOverride
                : new PansouClient(PansouClient.effectiveBase(base, disabled), token);
        cl.health();
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("message", "PanSou 连接正常");
        return out.toString();
    }

    // ---- 115 QR (server-style endpoints reused by the unified settings UI) ----

    private static final String[][] QR_CHANNELS = {
            {"alipaymini", "支付宝小程序"},
            {"wechatmini", "微信小程序"},
            {"web", "网页"},
            {"tv", "TV 端"},
            {"qandroid", "安卓端"},
    };

    private JsonObject qrChannelsJson() {
        JsonArray arr = new JsonArray();
        for (String[] c : QR_CHANNELS) {
            JsonObject o = new JsonObject();
            o.addProperty("key", c[0]);
            o.addProperty("label", c[1]);
            arr.add(o);
        }
        JsonObject out = new JsonObject();
        out.add("channels", arr);
        return out;
    }

    private String startServerQr(JsonObject body) throws IOException {
        String app = str(body, "app");
        Local115.QrSession sess = pan115.qrStart(app);
        qrSessions.put(sess.uid, sess);
        JsonObject out = new JsonObject();
        out.addProperty("uid", sess.uid);
        out.addProperty("app", sess.app);
        out.addProperty("image", "/api/115/qrcode/image?uid=" + PansouClient.enc(sess.uid) + "&app=" + PansouClient.enc(sess.app));
        out.addProperty("qrcode", "");
        out.add("channels", qrChannelsJson().get("channels"));
        return out.toString();
    }

    private String qrStatus(Map<String, String> query) throws IOException {
        String uid = q(query, "uid", "");
        Local115.QrSession sess = qrSessions.get(uid);
        JsonObject out = new JsonObject();
        if (sess == null) {
            out.addProperty("status", -1);
            out.addProperty("msg", "二维码已过期，请重新获取");
            return out.toString();
        }
        if (!qrPolling.add(uid)) {
            // 已有轮询在途（界面重复刷新/多条轮询链），直接返回等待，避免并发换票烧掉一次性 token。
            out.addProperty("status", 0);
            out.addProperty("msg", "等待手机扫码…");
            return out.toString();
        }
        String st;
        try {
            st = pan115.qrPoll(sess);
        } catch (IOException e) {
            // 不抛异常：把具体原因显示在扫码状态上并继续等待，避免 UI 只闪一下报错又回到“等待扫码”。
            String msg = e.getMessage() == null ? "115 扫码登录失败" : e.getMessage();
            addLog("ERROR", "system", "115 扫码登录失败（渠道 " + sess.app + "）：" + msg);
            out.addProperty("status", 0);
            out.addProperty("msg", "115 登录失败：" + msg + "（请重新获取二维码再试）");
            out.addProperty("retry", true);
            return out.toString();
        } finally {
            qrPolling.remove(uid);
        }
        if ("scanned".equals(st)) {
            out.addProperty("status", 1);
            out.addProperty("msg", "已扫码，请在手机 115 上确认登录");
        } else if ("confirmed".equals(st)) {
            qrSessions.remove(uid);
            if (!pan115.isLoggedIn()) {
                addLog("ERROR", "system", "115 扫码后 Cookie 未保存");
                out.addProperty("status", 0);
                out.addProperty("msg", "115 登录成功但 Cookie 未保存，请重试");
                out.addProperty("retry", true);
                return out.toString();
            }
            out.addProperty("status", 2);
            out.addProperty("done", true);
            out.addProperty("cookieSaved", true);
            addLog("INFO", "system", "115 扫码登录成功，已保存 Cookie");
            JsonObject acc = new JsonObject();
            acc.addProperty("userName", pan115.getAccount());
            out.add("account", acc);
        } else if ("expired".equals(st) || "cancelled".equals(st)) {
            qrSessions.remove(uid);
            out.addProperty("status", "expired".equals(st) ? -1 : -2);
            out.addProperty("msg", "expired".equals(st) ? "二维码已失效，请重新获取" : "已取消登录");
        } else {
            out.addProperty("status", 0);
            out.addProperty("msg", "等待手机扫码…");
        }
        return out.toString();
    }

    /** Fetches the QR PNG bytes for the server-style /api/115/qrcode/image path in local mode. */
    public byte[] qrImagePng(String uid, String app) {
        if (uid == null || uid.trim().isEmpty()) return null;
        Local115.QrSession s = new Local115.QrSession();
        s.uid = uid.trim();
        Local115.QrSession known = qrSessions.get(s.uid);
        String a = (app == null || app.trim().isEmpty()) ? (known != null ? known.app : "alipaymini") : app.trim();
        s.app = a;
        try {
            return pan115.qrImage(s);
        } catch (IOException e) {
            return null;
        }
    }

    private String account115() throws IOException {
        if (!pan115.isLoggedIn()) throw new IOException("尚未登录 115 账号");
        JsonObject out = new JsonObject();
        JsonObject acc = new JsonObject();
        String now = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        Local115.AccountInfo info;
        try {
            info = pan115.account();
        } catch (IOException e) {
            out.addProperty("stale", true);
            out.addProperty("warning", e.getMessage());
            acc.addProperty("userName", pan115.getAccount());
            acc.addProperty("updatedAt", now);
            out.add("account", acc);
            return out.toString();
        }
        acc.addProperty("userId", info.userId);
        acc.addProperty("userName", info.userName);
        acc.addProperty("face", info.face);
        acc.addProperty("vip", info.vip);
        acc.addProperty("forever", info.forever);
        acc.addProperty("expire", info.expire);
        acc.addProperty("spaceTotal", info.spaceTotal);
        acc.addProperty("spaceUse", info.spaceUse);
        acc.addProperty("spaceRemain", info.spaceRemain);
        acc.addProperty("updatedAt", now);
        out.add("account", acc);
        out.addProperty("stale", false);
        // 顺便把账号名写回本机，扫码后不点「刷新账号信息」也能显示昵称。
        if (info.userName != null && !info.userName.trim().isEmpty()) {
            pan115.rememberAccount(info.userName);
        }
        return out.toString();
    }

    // ---- resources (Cue + PanSou) ----

    private String findResources(JsonObject body) throws IOException {
        String query = str(body, "title");
        if (query.isEmpty()) query = str(body, "query");
        if (query.isEmpty()) throw new IOException("缺少片名");
        final String q = query;

        final List<CueGateway.Item> cues = new ArrayList<>();
        final List<PansouClient.Item> shares = new ArrayList<>();
        final String[] cueErr = {""};
        final String[] panErr = {""};
        final boolean[] panEnabled = {false};
        PansouClient ps = pansouClient();
        final boolean panOn = ps.enabled();
        panEnabled[0] = panOn;
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> fCue = pool.submit(() -> {
                try {
                    cues.addAll(gateway.search(q));
                } catch (Exception e) {
                    cueErr[0] = ApiClient.safeMessage(e);
                }
            });
            Future<?> fPan = pool.submit(() -> {
                if (!panOn) return;
                try {
                    shares.addAll(ps.search115(q));
                } catch (Exception e) {
                    panErr[0] = ApiClient.safeMessage(e);
                }
            });
            fCue.get(40, TimeUnit.SECONDS);
            fPan.get(40, TimeUnit.SECONDS);
        } catch (Exception e) {
            if (cueErr[0].isEmpty() && panErr[0].isEmpty()) throw new IOException("资源检索失败：" + ApiClient.safeMessage(e));
        } finally {
            pool.shutdownNow();
        }
        if (cues.isEmpty() && shares.isEmpty()) {
            if (!cueErr[0].isEmpty() && !panErr[0].isEmpty()) {
                throw new IOException("资源检索失败：Cue " + cueErr[0] + "；PanSou " + panErr[0]);
            }
            if (!cueErr[0].isEmpty()) throw new IOException(cueErr[0]);
            if (!panErr[0].isEmpty()) throw new IOException(panErr[0]);
        }

        refById.clear();
        JsonArray resources = new JsonArray();
        int rid = 0;
        for (CueGateway.Item it : cues) {
            rid++;
            String name = it.name == null || it.name.isEmpty() ? it.title : it.name;
            String mag = it.magnet == null ? "" : it.magnet.trim();
            String ref = it.ref == null ? "" : it.ref.trim();
            boolean exposed = mag.toLowerCase(Locale.ROOT).startsWith("magnet:");
            if (ref.isEmpty() && exposed) ref = mag;
            refById.put(rid, ref);
            JsonObject r = new JsonObject();
            r.addProperty("id", rid);
            r.addProperty("resource_type", "magnet");
            r.addProperty("resource_type_display", "磁力");
            r.addProperty("share_link", exposed ? mag : "");
            r.addProperty("description", name);
            r.addProperty("resource_description", name);
            r.addProperty("file_size", formatSize(it.size > 0 ? it.size : it.torrent_bytes));
            r.addProperty("resolution", resolutionLabel(it.resolution));
            r.addProperty("link_exposed", exposed);
            r.addProperty("access_ticket", ref);
            r.addProperty("access_mode", "gateway");
            r.addProperty("added_by", "Cue");
            resources.add(r);
        }
        for (PansouClient.Item it : shares) {
            if (it.url == null || it.url.trim().isEmpty()) continue;
            rid++;
            String note = it.note == null || it.note.trim().isEmpty() ? query : it.note.trim();
            String desc = it.source != null && !it.source.trim().isEmpty() ? note + " · " + it.source.trim() : note;
            JsonObject r = new JsonObject();
            r.addProperty("id", rid);
            r.addProperty("resource_type", "115");
            r.addProperty("resource_type_display", "115 分享");
            r.addProperty("share_link", it.url.trim());
            r.addProperty("extraction_code", it.password == null ? "" : it.password);
            r.addProperty("description", desc);
            r.addProperty("resource_description", note);
            r.addProperty("file_size", "");
            r.addProperty("resolution", guessResolution(note));
            r.addProperty("link_exposed", true);
            r.addProperty("access_mode", "pansou");
            r.addProperty("added_by", "PanSou");
            r.addProperty("source_name", "PanSou");
            resources.add(r);
        }

        JsonObject movie = new JsonObject();
        movie.addProperty("id", 1);
        movie.addProperty("title", query);
        movie.addProperty("year", cues.isEmpty() ? 0 : cues.get(0).year);
        movie.addProperty("resource_count", resources.size());
        JsonObject cand = new JsonObject();
        cand.add("movie", movie);
        cand.addProperty("score", 1);
        cand.add("resources", resources);
        cand.addProperty("allCount", resources.size());
        cand.addProperty("totalMagnet", cues.size());
        cand.addProperty("total115", shares.size());
        cand.addProperty("checked", true);
        JsonArray cands = new JsonArray();
        cands.add(cand);
        JsonObject out = new JsonObject();
        out.addProperty("title", query);
        out.addProperty("query", query);
        out.add("candidates", cands);
        out.addProperty("firstResourceId", resources.size() > 0 ? 1 : 0);
        JsonObject req = new JsonObject();
        req.addProperty("search", 1);
        req.addProperty("access", 0);
        out.add("requests", req);
        return out.toString();
    }

    private static String guessResolution(String name) {
        if (name == null) return "";
        String low = name.toLowerCase(Locale.ROOT);
        if (low.contains("2160p") || low.contains("4k") || low.contains("uhd")) return "2160p";
        if (low.contains("1080p") || low.contains("1080")) return "1080p";
        if (low.contains("720p") || low.contains("720")) return "720p";
        return "";
    }

    private String resolveLink(JsonObject body) throws IOException {
        String ref = str(body, "ref");
        if (ref.isEmpty()) ref = str(body, "accessTicket");
        if (ref.isEmpty() && body != null && body.has("resourceId") && !body.get("resourceId").isJsonNull()) {
            try {
                ref = refById.getOrDefault(body.get("resourceId").getAsInt(), "");
            } catch (RuntimeException ignored) {
            }
        }
        if (!ref.isEmpty()) {
            String mag = gateway.resolve(ref);
            return "{\"ok\":true,\"link\":" + GSON.toJson(mag) + ",\"access\":1,\"requests\":{\"access\":1,\"total\":1}}";
        }
        String link = str(body, "shareLink");
        if (link.isEmpty()) link = str(body, "magnet");
        if (!link.isEmpty()) return "{\"ok\":true,\"link\":" + GSON.toJson(link) + ",\"access\":0}";
        throw new IOException("缺少资源引用，请重新查找资源");
    }

    private String pushOffline(JsonObject body) throws IOException {
        if (!pan115.isLoggedIn()) throw new IOException("请先在「115 网盘」扫码登录 115，才能使用云下载");
        String link = str(body, "magnet");
        if (link.isEmpty()) link = str(body, "link");
        if (link.isEmpty()) link = str(body, "shareLink");
        link = link.trim();
        if (link.isEmpty()) throw new IOException("缺少磁力或电驴链接");
        String title = str(body, "title").trim();
        if (title.isEmpty()) throw new IOException("缺少条目标题");
        String mediaType = "tv".equals(str(body, "mediaType")) ? "tv" : "movie";
        LocalStore.Item item = pushMagnet(title, link, mediaType, str(body, "panPath"));
        item.tmdbId = intOf(body, "tmdbId");
        item.year = intOf(body, "year");
        item.originalTitle = str(body, "originalTitle").trim();
        fillMetaFrom(item, metaFromRequest(body));
        store.upsert(item);
        String folder = item.panPath;
        String cid = "";
        try {
            cid = pan115.resolveCid(folder, false);
        } catch (IOException ignored) {
        }

        // 秒下：热门资源 115 会立刻完成，这里最多等 15 秒，完成后直接用真实文件入库。
        long deadline = System.currentTimeMillis() + 15_000L;
        while (true) {
            boolean failed = false, done = false;
            try {
                Local115.OfflineTask t = matchOfflineTask(pan115.offlineTasks(), item);
                if (t != null) {
                    failed = t.failed();
                    done = t.done();
                }
            } catch (IOException ignored) {
            }
            if (failed) {
                item.status = "failed";
                store.upsert(item);
                addLog("ERROR", "offline", "115 云下载任务失败：" + title);
                throw new IOException("115 云下载任务失败（下载失败 / 链接被屏蔽或失效）");
            }
            if (done && !cid.isEmpty()) {
                List<RecVideo> videos = waitForVideos(cid);
                if (!videos.isEmpty()) {
                    List<LocalStore.Item> imported = importVideos(folder, videos, title, mediaType,
                            item.tmdbId, item.year, 0, item);
                    store.delete(item.id);
                    addLog("INFO", "offline", "115 云下载秒下完成并入库 " + imported.size() + " 个文件：" + title);
                    JsonObject o = new JsonObject();
                    o.addProperty("ok", true);
                    o.addProperty("completed", true);
                    o.addProperty("folder", folder);
                    o.addProperty("panPath", folder);
                    o.addProperty("mount", getMount());
                    o.addProperty("targetCid", cid);
                    JsonArray items = new JsonArray();
                    for (LocalStore.Item it : imported) {
                        JsonObject oi = new JsonObject();
                        oi.addProperty("id", it.id);
                        oi.addProperty("title", it.title);
                        oi.addProperty("fileName", it.fileName);
                        oi.addProperty("size", it.size);
                        oi.addProperty("mediaType", it.mediaType);
                        oi.addProperty("strmPath", it.strmPath);
                        items.add(oi);
                    }
                    o.add("items", items);
                    o.addProperty("count", imported.size());
                    o.addProperty("message", "115 云下载已完成并入库 " + imported.size() + " 个文件");
                    return o.toString();
                }
            }
            if (System.currentTimeMillis() >= deadline) break;
            try {
                Thread.sleep(3000);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        JsonObject o = new JsonObject();
        o.addProperty("ok", true);
        o.addProperty("completed", false);
        o.addProperty("watching", true);
        o.addProperty("infoHash", item.id);
        o.addProperty("panPath", folder);
        o.addProperty("folder", folder);
        o.addProperty("mount", getMount());
        o.addProperty("message", "已推送到 115 云下载，正在离线下载；下载完成后会在打开影视库时自动入库（也可在「设置 → 本地影视库」手动同步）");
        JsonArray arr = new JsonArray();
        JsonObject one = new JsonObject();
        one.addProperty("title", item.title);
        one.addProperty("panPath", folder);
        one.addProperty("status", "downloading");
        arr.add(one);
        o.add("items", arr);
        o.addProperty("count", 1);
        return o.toString();
    }

    // ---- transfer (magnet offline push vs. PanSou 115 share precise transfer) ----

    private String transfer(JsonObject body) throws IOException {
        String link = str(body, "shareLink");
        if (link.isEmpty()) link = str(body, "magnet");
        if (link.isEmpty()) link = str(body, "link");
        link = link.trim();
        if (link.isEmpty()) throw new IOException("缺少资源链接");
        String low = link.toLowerCase(Locale.ROOT);
        if (low.startsWith("magnet:")) return pushOffline(body);
        if (low.startsWith("ed2k://")) return pushOffline(body);
        return transferShare(body, link);
    }

    private String transferShare(JsonObject body, String link) throws IOException {
        if (!pan115.isLoggedIn()) throw new IOException("请先在「115 网盘」扫码登录 115，才能转存分享");
        String[] parts = PansouClient.parseShareLink(link, str(body, "receiveCode"));
        String shareCode = parts[0];
        String pwd = parts[1];
        if (shareCode == null || shareCode.trim().isEmpty()) throw new IOException("无法识别 115 分享链接");
        String title = str(body, "title").trim();
        if (title.isEmpty()) throw new IOException("缺少条目标题");
        String original = str(body, "originalTitle");
        int year = intOf(body, "year");
        int tmdbId = intOf(body, "tmdbId");
        String mediaType = "tv".equals(str(body, "mediaType")) ? "tv" : "movie";
        int season = intOf(body, "season");
        if (season <= 0) season = 1;
        int totalEpisodes = intOf(body, "totalEpisodes");

        String progressKey = progressKey(mediaType, tmdbId, title, year, season);
        Set<Integer> covered = "tv".equals(mediaType) ? loadCovered(progressKey) : new HashSet<Integer>();

        LocalSharePick.Target target = new LocalSharePick.Target();
        target.title = title;
        target.originalTitle = original;
        target.year = year;
        target.tmdbId = tmdbId;
        target.mediaType = mediaType;
        target.season = season;
        target.totalEpisodes = totalEpisodes;
        target.covered = covered;

        LocalSharePick.Pick pick;
        try {
            pick = LocalSharePick.pickFromShare(pan115, shareCode, pwd, target);
        } catch (IOException e) {
            throw new IOException("读取分享失败：" + (e.getMessage() == null ? "请稍后重试" : e.getMessage()));
        }
        if (!pick.matched) {
            JsonObject o = new JsonObject();
            o.addProperty("ok", true);
            o.addProperty("skipped", true);
            o.addProperty("reason", pick.reason);
            o.addProperty("message", pick.reason);
            o.addProperty("count", 0);
            o.add("items", new JsonArray());
            return o.toString();
        }
        List<String> ids = new ArrayList<>();
        for (Local115.ShareItem it : pick.items) {
            String id = it.itemId();
            if (id != null && !id.trim().isEmpty()) ids.add(id.trim());
        }
        if (ids.isEmpty()) throw new IOException("分享条目缺少有效 ID");

        String category = "tv".equals(mediaType) ? "电视剧" : "电影";
        String folder = "/" + getMount() + "/" + category + "/" + safeName(title);
        String targetCid = pan115.resolveCid(folder, true);
        pan115.shareReceive(shareCode, pwd, ids, targetCid);
        // 115 接收是异步的：清掉目录缓存，然后等待目标目录里真正出现视频文件再入库。
        pan115.clearCidCache();

        List<RecVideo> videos = waitForVideos(targetCid);
        // 详情页已带来海报/简介/类型/评分等元数据：直接落库，影视库无需再等后台按片名补全。
        LocalStore.Item meta = metaFromRequest(body);
        meta.title = title;
        if (meta.originalTitle.isEmpty()) meta.originalTitle = original;
        meta.mediaType = mediaType;
        meta.tmdbId = tmdbId;
        meta.year = year;
        meta.season = season;
        List<LocalStore.Item> imported = importVideos(folder, videos, title, mediaType, tmdbId, year, season, meta);
        if (imported.isEmpty()) {
            addLog("ERROR", "transfer", "115 转存已提交，但目标目录中未发现视频文件：" + folder);
            throw new IOException("115 已接收分享，但目标目录中暂未发现视频文件（可能仍在转存中，或分享内容没有视频）。请稍后重试，或到 115 确认目录：" + folder);
        }

        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("folder", category + "/" + safeName(title));
        out.addProperty("panPath", folder);
        out.addProperty("category", category);
        out.addProperty("mount", getMount());
        out.addProperty("targetCid", targetCid);
        JsonArray items = new JsonArray();
        for (LocalStore.Item it : imported) {
            JsonObject oi = new JsonObject();
            oi.addProperty("id", it.id);
            oi.addProperty("fileName", it.fileName);
            oi.addProperty("size", it.size);
            oi.addProperty("mediaType", it.mediaType);
            oi.addProperty("strmPath", it.strmPath);
            items.add(oi);
        }
        out.add("items", items);
        out.addProperty("count", imported.size());
        out.add("picked", GSON.toJsonTree(pick.names));
        if (imported.isEmpty()) {
            out.addProperty("message", "115 转存已完成，但目标目录中未找到可入库的文件");
        } else {
            out.addProperty("message", "已转存 " + imported.size() + " 个文件到 115 并写入本地影视库");
            addLog("INFO", "transfer", "已转存 " + imported.size() + " 个文件：" + title + (pick.names.isEmpty() ? "" : "（" + pick.names.get(0) + "）"));
        }
        if ("tv".equals(mediaType)) {
            Set<Integer> merged = LocalSharePick.mergeCovered(covered, pick.episodes);
            saveCovered(progressKey, merged);
            out.addProperty("seriesTotal", totalEpisodes);
            JsonArray cov = new JsonArray();
            for (Integer ep : merged) cov.add(ep);
            out.add("seriesCovered", cov);
            if (totalEpisodes > 0) {
                JsonArray missing = new JsonArray();
                for (int ep = 1; ep <= totalEpisodes; ep++) if (!merged.contains(ep)) missing.add(ep);
                out.add("missing", missing);
            }
        }
        return out.toString();
    }

    private static class RecVideo {
        Local115.FileEntry entry;
        String relPath = "";
    }

    /** Recursively collects video files (with a pickCode) under cid, keeping their relative paths. */
    private List<RecVideo> recursiveVideos(String cid, String prefix, int depth) {
        List<RecVideo> out = new ArrayList<>();
        if (depth < 0 || cid == null || cid.trim().isEmpty()) return out;
        try {
            for (Local115.Located l : pan115.videosUnderCid(cid, depth)) {
                if (l == null || l.entry == null) continue;
                RecVideo v = new RecVideo();
                v.entry = l.entry;
                v.relPath = prefix.isEmpty() ? l.relPath : prefix + "/" + l.relPath;
                out.add(v);
            }
        } catch (IOException | RuntimeException ignored) {
        }
        return out;
    }

    /**
     * Waits until the videos 115 received into cid show up and their count stabilises.
     * 115 receives shares asynchronously, so importing immediately would write library
     * entries for files that are not in the folder yet (and playback would then fail).
     */
    private List<RecVideo> waitForVideos(String cid) {
        List<RecVideo> videos = new ArrayList<>();
        int prev = -1;
        int stable = 0;
        for (int attempt = 0; attempt < 15; attempt++) {
            List<RecVideo> cur = recursiveVideos(cid, "", 4);
            if (!cur.isEmpty() && cur.size() == prev) stable++; else stable = 0;
            prev = cur.size();
            videos = cur;
            if (stable >= 2) break;
            try {
                Thread.sleep(700);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return videos;
    }

    private static boolean isVideoName(String name) {
        String low = name == null ? "" : name.toLowerCase(Locale.ROOT);
        for (String ext : VIDEO_EXT) if (low.endsWith(ext)) return true;
        return false;
    }

    // ---- series progress (local kv, JSON map: key -> [episode...]) ----

    private static String progressKey(String mediaType, int tmdbId, String title, int year, int season) {
        String id = tmdbId > 0 ? "tmdb:" + tmdbId : "t:" + LocalSharePick.normTitle(title) + "|y" + year;
        return (mediaType == null ? "movie" : mediaType) + "|" + id + "|s" + season;
    }

    private synchronized Set<Integer> loadCovered(String key) {
        Set<Integer> out = new TreeSet<>();
        try {
            JsonElement el = JsonParser.parseString(store.kvGet("series_progress", "{}"));
            if (el.isJsonObject()) {
                JsonObject o = el.getAsJsonObject();
                if (o.has(key) && o.get(key).isJsonArray()) {
                    for (JsonElement e : o.getAsJsonArray(key)) {
                        try { out.add(e.getAsInt()); } catch (RuntimeException ignored) {}
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    private synchronized void saveCovered(String key, Set<Integer> covered) {
        JsonObject o = new JsonObject();
        try {
            JsonElement el = JsonParser.parseString(store.kvGet("series_progress", "{}"));
            if (el.isJsonObject()) o = el.getAsJsonObject();
        } catch (RuntimeException ignored) {
        }
        JsonArray arr = new JsonArray();
        for (Integer ep : covered) arr.add(ep);
        o.add(key, arr);
        store.kvSet("series_progress", o.toString());
    }

    // ---- local discover / search / detail (Cue + PanSou without TMDB) ----

    private String metaJson() {
        String[][] cats = {{"local", "本地查找"}};
        JsonObject out = new JsonObject();
        JsonObject tmdb = new JsonObject();
        JsonArray movie = new JsonArray();
        JsonObject c = new JsonObject();
        c.addProperty("key", "local");
        c.addProperty("label", "本地查找");
        movie.add(c);
        tmdb.add("movie", movie);
        JsonArray tv = new JsonArray();
        tv.add(c);
        tmdb.add("tv", tv);
        out.add("tmdb", tmdb);
        JsonObject douban = new JsonObject();
        douban.add("movie", new JsonArray());
        douban.add("tv", new JsonArray());
        out.add("douban", douban);
        JsonObject genres = new JsonObject();
        genres.add("movie", new JsonArray());
        genres.add("tv", new JsonArray());
        out.add("genres", genres);
        out.add("years", new JsonArray());
        JsonObject sorts = new JsonObject();
        sorts.add("movie", new JsonArray());
        sorts.add("tv", new JsonArray());
        out.add("sorts", sorts);
        out.add("ratings", new JsonArray());
        out.add("regions", new JsonArray());
        return out.toString();
    }

    private String localSearch(Map<String, String> query) {
        String q = q(query, "q", "").trim();
        JsonObject out = new JsonObject();
        out.addProperty("q", q);
        JsonArray items = new JsonArray();
        if (!q.isEmpty()) {
            for (String mt : new String[]{"movie", "tv"}) {
                int id = searchSeq.getAndIncrement();
                LocalSearchItem si = new LocalSearchItem();
                si.query = q;
                si.mediaType = mt;
                searchItems.put(id, si);
                JsonObject it = new JsonObject();
                it.addProperty("id", id);
                it.addProperty("source", "tmdb");
                it.addProperty("mediaType", mt);
                it.addProperty("title", q + ("tv".equals(mt) ? "（电视剧）" : "（电影）"));
                it.addProperty("originalTitle", q);
                it.addProperty("overview", "本地独立模式：进入后同时检索 Cue 网关磁力与 PanSou 的 115 分享");
                it.addProperty("year", "");
                it.addProperty("vote", 0);
                it.addProperty("inLibrary", false);
                items.add(it);
            }
        }
        JsonObject tmdb = new JsonObject();
        tmdb.add("items", items);
        tmdb.addProperty("total", items.size());
        tmdb.addProperty("error", "");
        out.add("tmdb", tmdb);
        JsonObject douban = new JsonObject();
        douban.add("items", new JsonArray());
        douban.addProperty("total", 0);
        douban.addProperty("error", "");
        out.add("douban", douban);
        return out.toString();
    }

    private String localDetail(Map<String, String> query) {
        String type = q(query, "type", "movie");
        String id = q(query, "id", "");
        String title = "";
        String mediaType = "tv".equals(type) ? "tv" : "movie";
        try {
            LocalSearchItem si = searchItems.get(Integer.parseInt(id.trim()));
            if (si != null) {
                title = si.query;
                mediaType = si.mediaType;
            }
        } catch (RuntimeException ignored) {
        }
        if (title.isEmpty()) {
            try {
                title = URLDecoder.decode(id, "UTF-8");
            } catch (Exception e) {
                title = id;
            }
        }
        JsonObject o = new JsonObject();
        o.addProperty("id", "");
        o.addProperty("source", "tmdb");
        o.addProperty("mediaType", mediaType);
        o.addProperty("title", title);
        o.addProperty("originalTitle", "");
        o.addProperty("overview", "本地独立模式：点击「查找 115 资源」会同时检索 Cue 网关磁力与 PanSou 的 115 分享；转存 115 分享时按片名与年份精准匹配版本（优先 MKV、4K / 2K），匹配不到会跳过不保存。");
        o.addProperty("poster", "");
        o.addProperty("backdrop", "");
        o.addProperty("date", "");
        o.addProperty("year", "");
        o.addProperty("vote", 0);
        o.addProperty("voteCount", 0);
        o.addProperty("episodes", 0);
        o.add("genres", new JsonArray());
        o.add("countries", new JsonArray());
        o.add("cast", new JsonArray());
        o.add("seasons", new JsonArray());
        o.add("similar", new JsonArray());
        return o.toString();
    }

    // ---- local status / library ----

    private String localStatus() {
        JsonObject o = new JsonObject();
        o.addProperty("mode", "local");
        o.addProperty("strmServer", getStrmServer());
        o.addProperty("strmKey", getStrmKey());
        o.addProperty("strmDir", getStrmDir());
        o.addProperty("mount", getMount());
        o.addProperty("cueBase", store.kvGet("cue_base", ""));
        o.addProperty("cueToken", store.kvGet("cue_token", ""));
        o.addProperty("cuePrimary", CueGateway.PRIMARY);
        o.addProperty("cueFallback", CueGateway.FALLBACK);
        o.addProperty("pan115LoggedIn", pan115.isLoggedIn());
        o.addProperty("pan115Account", pan115.getAccount());
        o.addProperty("libraryCount", store.listAll().size());
        o.addProperty("strmUrlSample", strmUrl("/" + getMount() + "/电影/示例/示例.mkv"));
        return o.toString();
    }

    private JsonArray libraryItems() {
        JsonArray arr = new JsonArray();
        for (LocalStore.Item it : store.listAll()) {
            JsonObject o = new JsonObject();
            o.addProperty("id", it.id);
            o.addProperty("title", it.title);
            o.addProperty("fileName", it.fileName);
            o.addProperty("mediaType", it.mediaType);
            o.addProperty("size", it.size);
            o.addProperty("panDir", it.panPath);
            o.addProperty("strmPath", it.strmPath);
            o.addProperty("addedAt", it.addedAt);
            o.addProperty("status", it.status);
            arr.add(o);
        }
        return arr;
    }

    private String libraryStatus() {
        java.util.LinkedHashSet<String> tmdb = new java.util.LinkedHashSet<>();
        java.util.LinkedHashSet<String> titles = new java.util.LinkedHashSet<>();
        java.util.LinkedHashSet<String> titleYears = new java.util.LinkedHashSet<>();
        for (LocalStore.Item it : store.listAll()) {
            String mt = "tv".equals(it.mediaType) ? "tv" : "movie";
            if (it.tmdbId > 0) tmdb.add(mt + ":" + it.tmdbId);
            for (String raw : new String[]{it.title == null ? "" : it.title, it.originalTitle == null ? "" : it.originalTitle}) {
                String nt = LocalSharePick.normTitle(raw);
                if (nt.isEmpty()) continue;
                titles.add(nt);
                if (it.year > 0) titleYears.add(nt + "|" + it.year);
            }
        }
        JsonObject out = new JsonObject();
        JsonArray ta = new JsonArray();
        for (String s : tmdb) ta.add(s);
        JsonArray na = new JsonArray();
        for (String s : titles) na.add(s);
        JsonArray ya = new JsonArray();
        for (String s : titleYears) ya.add(s);
        out.add("tmdb", ta);
        out.add("titles", na);
        out.add("titleYears", ya);
        return out.toString();
    }

    private String library() {
        autoReconcile();
        List<LocalCard> cards = buildLibraryCards(store.listAll());
        JsonArray arr = new JsonArray();
        boolean pending = false;
        for (LocalCard c : cards) {
            arr.add(c.toJson());
            if (c.metaPending) pending = true;
        }
        if (pending) ensureLibraryMeta();
        JsonObject out = new JsonObject();
        out.add("items", arr);
        out.addProperty("total", arr.size());
        out.addProperty("page", 1);
        out.addProperty("pageSize", 24);
        out.addProperty("totalPages", 1);
        out.addProperty("strmDir", getStrmDir());
        out.addProperty("metaPending", pending);
        return out.toString();
    }

    /** Same /api/library contract as the Go server, backed by the local SQLite store. */
    private String library(Map<String, String> query) {
        autoReconcile();
        List<LocalStore.Item> all = store.listAll();
        List<LocalCard> cards = buildLibraryCards(all);
        String type = q(query, "type", "all");
        String term = q(query, "q", "").trim().toLowerCase(Locale.ROOT);
        int page = 1, pageSize = 24;
        try { page = Math.max(1, Integer.parseInt(q(query, "page", "1"))); } catch (RuntimeException ignored) {}
        try { pageSize = Math.min(200, Math.max(1, Integer.parseInt(q(query, "pageSize", "24")))); } catch (RuntimeException ignored) {}

        int movie = 0, tv = 0;
        boolean metaPending = false;
        List<LocalCard> typed = new ArrayList<>();
        for (LocalCard c : cards) {
            if ("tv".equals(c.mediaType)) tv++; else movie++;
            if (c.metaPending) metaPending = true;
            if (!"all".equals(type) && !type.equals(c.mediaType)) continue;
            if (!term.isEmpty() && !c.searchBlob.contains(term)) continue;
            typed.add(c);
        }
        List<LocalCard> filtered = filterLibraryCards(typed, query);
        int total = filtered.size();
        int totalPages = Math.max(1, (total + pageSize - 1) / pageSize);
        if (page > totalPages) page = totalPages;
        int from = Math.min(total, (page - 1) * pageSize);
        int to = Math.min(total, from + pageSize);
        JsonArray arr = new JsonArray();
        for (LocalCard c : filtered.subList(from, to)) arr.add(c.toJson());
        if (metaPending) ensureLibraryMeta();
        JsonObject counts = new JsonObject();
        counts.addProperty("all", movie + tv);
        counts.addProperty("movie", movie);
        counts.addProperty("tv", tv);
        JsonObject out = new JsonObject();
        out.add("items", arr);
        out.addProperty("total", total);
        out.addProperty("page", page);
        out.addProperty("pageSize", pageSize);
        out.addProperty("totalPages", totalPages);
        out.add("counts", counts);
        out.addProperty("strmDir", getStrmDir());
        out.addProperty("metaPending", metaPending);
        return out.toString();
    }

    // ---- library cards: poster metadata + multi-version merging (mirrors the Go server) ----

    private static class LocalCard {
        String id = "", title = "", fileName = "", mediaType = "movie", poster = "", backdrop = "";
        String overview = "", originalTitle = "", releaseDate = "", strmPath = "", panDir = "", status = "";
        String lastPlayed = "", category = "", sourceName = "", searchBlob = "", groupKey = "";
        long size, addedAtMs, lastPlayedMs, metaAt;
        int tmdbId, season, episode, year, runtime, voteCount;
        int episodeCount, watchedCount, seriesPct, versionCount;
        double playPos, duration, vote, popularity;
        List<String> genres = new ArrayList<>();
        List<String> countries = new ArrayList<>();
        List<String> versionIds = new ArrayList<>();
        List<String> episodeIds = new ArrayList<>();
        List<JsonObject> versions = new ArrayList<>();
        List<LocalStore.Item> items = new ArrayList<>();
        boolean metaPending;

        JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("id", id);
            o.addProperty("title", title);
            o.addProperty("fileName", fileName);
            o.addProperty("mediaType", mediaType);
            o.addProperty("size", size);
            o.addProperty("panDir", panDir);
            o.addProperty("strmPath", strmPath);
            o.addProperty("addedAt", formatDate(addedAtMs));
            o.addProperty("status", status);
            o.addProperty("tmdbId", tmdbId);
            if (season > 0) o.addProperty("season", season);
            if (episode > 0) o.addProperty("episode", episode);
            if (year > 0) o.addProperty("year", year);
            if (runtime > 0) o.addProperty("runtime", runtime);
            if (vote > 0) o.addProperty("vote", vote);
            if (voteCount > 0) o.addProperty("voteCount", voteCount);
            if (popularity > 0) o.addProperty("popularity", popularity);
            if (!poster.isEmpty()) o.addProperty("poster", poster);
            if (!backdrop.isEmpty()) o.addProperty("backdrop", backdrop);
            if (!originalTitle.isEmpty()) o.addProperty("originalTitle", originalTitle);
            if (!overview.isEmpty()) o.addProperty("overview", overview);
            if (!releaseDate.isEmpty()) o.addProperty("releaseDate", releaseDate);
            if (!category.isEmpty()) o.addProperty("category", category);
            if (!sourceName.isEmpty()) o.addProperty("sourceName", sourceName);
            if (lastPlayedMs > 0) o.addProperty("lastPlayed", formatDate(lastPlayedMs));
            if (playPos > 0) o.addProperty("playPos", playPos);
            if (duration > 0) o.addProperty("duration", duration);
            if (!genres.isEmpty()) {
                JsonArray ga = new JsonArray();
                for (String g : genres) ga.add(g);
                o.add("genres", ga);
            }
            if (!countries.isEmpty()) {
                JsonArray ca = new JsonArray();
                for (String c : countries) ca.add(c);
                o.add("countries", ca);
            }
            if (episodeCount > 0) o.addProperty("episodeCount", episodeCount);
            if (!episodeIds.isEmpty()) {
                JsonArray ea = new JsonArray();
                for (String s : episodeIds) ea.add(s);
                o.add("episodeIds", ea);
            }
            if (watchedCount > 0) o.addProperty("watchedCount", watchedCount);
            if (seriesPct > 0) o.addProperty("seriesPct", seriesPct);
            o.addProperty("versionCount", versionCount <= 0 ? 1 : versionCount);
            if (!versionIds.isEmpty()) {
                JsonArray va = new JsonArray();
                for (String s : versionIds) va.add(s);
                o.add("versionIds", va);
            }
            if (!versions.isEmpty()) {
                JsonArray va = new JsonArray();
                for (JsonObject v : versions) va.add(v);
                o.add("versions", va);
            }
            return o;
        }
    }

    private static class VersionEntry {
        LocalStore.Item item;
        JsonObject json;
        int score;
        long addedAt;
        long size;
    }

    private static String movieGroupKey(LocalStore.Item it) {
        if ("tv".equals(it.mediaType)) return "tv:" + (it.title == null ? "" : it.title.trim());
        if (it.tmdbId > 0) return "movie:tmdb:" + it.tmdbId;
        String nt = LocalSharePick.normTitle(it.title == null ? "" : it.title);
        if (nt.isEmpty()) nt = LocalSharePick.normTitle(trimExt(it.fileName == null ? "" : it.fileName));
        if (nt.isEmpty()) return "movie:file:" + it.id;
        if (it.year > 0) return "movie:title:" + nt + "|" + it.year;
        return "movie:title:" + nt;
    }

    private static String metaLookupKey(LocalStore.Item it) {
        return (it.mediaType == null ? "movie" : it.mediaType) + "|"
                + LocalSharePick.normTitle(it.title == null ? "" : it.title) + "|" + it.tmdbId;
    }

    private static int[] seasonEpisodeOf(LocalStore.Item it) {
        int s = it.season, e = it.episode;
        if (s <= 0 || e <= 0) {
            int[] p = LocalSharePick.parseSeasonEpisode(it.fileName == null ? "" : it.fileName);
            if (s <= 0) s = p[0];
            if (e <= 0) e = p[1];
        }
        return new int[]{s, e};
    }

    private VersionEntry buildVersion(LocalStore.Item it) {
        String name = it.fileName == null ? "" : it.fileName;
        String desc = it.sourceName == null ? "" : it.sourceName;
        String src = name + " " + desc;
        String resolution;
        int score;
        if (RE_RES4K.matcher(src).find()) { resolution = "4K"; score = 40; }
        else if (RE_RES1080.matcher(src).find()) { resolution = "1080P"; score = 30; }
        else if (RE_RES720.matcher(src).find()) { resolution = "720P"; score = 20; }
        else { resolution = "未知"; score = 5; }
        String format = "";
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot < name.length() - 1) format = name.substring(dot + 1).trim().toUpperCase(Locale.ROOT);
        String disc = "";
        Matcher dm = RE_DISC.matcher(src);
        if (dm.find()) {
            String d = dm.group().toLowerCase(Locale.ROOT);
            if (d.contains("原盘") || d.contains("bdmv") || d.contains("bluray") || d.contains("blu-ray") || d.contains("蓝光")) {
                disc = "原盘"; score += 18;
            } else if (d.contains("remux")) {
                disc = "REMUX"; score += 14;
            } else if (d.contains("web")) {
                disc = "WEB"; score += 6;
            } else if (d.contains("hdtv")) {
                disc = "HDTV"; score += 3;
            } else {
                disc = "压制";
            }
        }
        if ("ISO".equals(format)) { disc = "原盘"; score += 18; }
        String audio = "";
        Matcher am = RE_AUDIO.matcher(src);
        List<String> auds = new ArrayList<>();
        List<String> audKeys = new ArrayList<>();
        while (am.find()) {
            String a = am.group().trim();
            String key = a.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
            if (a.isEmpty() || audKeys.contains(key)) continue;
            audKeys.add(key);
            auds.add(a.toUpperCase(Locale.ROOT));
        }
        if (!auds.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(2, auds.size()); i++) {
                if (sb.length() > 0) sb.append(" / ");
                sb.append(auds.get(i));
            }
            audio = sb.toString();
            String al = audio.toLowerCase(Locale.ROOT);
            if (al.contains("atmos") || al.contains("truehd") || al.contains("dts-hd")) score += 12;
            else if (al.contains("dts") || al.contains("eac3") || al.contains("dd")) score += 8;
            else if (al.contains("flac") || al.contains("lpcm")) score += 6;
        }
        List<String> tags = new ArrayList<>();
        List<String> tagKeys = new ArrayList<>();
        Matcher tm = RE_TAGS.matcher(src);
        while (tm.find()) {
            String t = tm.group().trim();
            String key = t.toLowerCase(Locale.ROOT);
            if (t.isEmpty() || tagKeys.contains(key)) continue;
            tagKeys.add(key);
            tags.add(t);
            if (key.contains("杜比视界") || key.contains("dolby") || key.contains("hdr")) score += 4;
        }
        if ("MKV".equals(format) || "MP4".equals(format)) score += 2;

        JsonObject v = new JsonObject();
        v.addProperty("id", it.id);
        v.addProperty("fileName", it.fileName == null ? "" : it.fileName);
        v.addProperty("size", it.size);
        v.addProperty("resolution", resolution);
        if (!format.isEmpty()) v.addProperty("format", format);
        if (!disc.isEmpty()) v.addProperty("disc", disc);
        if (!audio.isEmpty()) v.addProperty("audio", audio);
        if (!tags.isEmpty()) {
            JsonArray ta = new JsonArray();
            for (String t : tags) ta.add(t);
            v.add("tags", ta);
        }
        if (it.sourceName != null && !it.sourceName.isEmpty()) v.addProperty("sourceName", it.sourceName);
        v.addProperty("addedAt", formatDate(it.addedAt));
        if (it.playPos > 0) v.addProperty("playPos", it.playPos);
        if (it.duration > 0) v.addProperty("duration", it.duration);
        if (it.lastPlayed > 0) v.addProperty("lastPlayed", formatDate(it.lastPlayed));
        if (it.strmPath != null && !it.strmPath.isEmpty()) v.addProperty("strmPath", it.strmPath);
        v.addProperty("score", score);
        VersionEntry e = new VersionEntry();
        e.item = it;
        e.json = v;
        e.score = score;
        e.addedAt = it.addedAt;
        e.size = it.size;
        return e;
    }

    private static void sortVersions(List<VersionEntry> list) {
        list.sort((a, b) -> {
            if (a.score != b.score) return Integer.compare(b.score, a.score);
            if (a.size != b.size) return Long.compare(b.size, a.size);
            return Long.compare(b.addedAt, a.addedAt);
        });
    }

    /** All playable versions of a movie (sorted best first); TV items return just themselves. */
    private List<VersionEntry> versionEntries(LocalStore.Item it) {
        List<VersionEntry> out = new ArrayList<>();
        if ("tv".equals(it.mediaType)) {
            out.add(buildVersion(it));
            return out;
        }
        boolean found = false;
        for (List<LocalStore.Item> g : groupLibraryItems(store.listAll())) {
            boolean has = false;
            for (LocalStore.Item x : g) if (x.id.equals(it.id)) { has = true; break; }
            if (!has) continue;
            found = true;
            for (LocalStore.Item x : g) {
                if ("finished".equals(x.status)) out.add(buildVersion(x));
            }
            break;
        }
        if (!found || out.isEmpty()) {
            out.clear();
            out.add(buildVersion(it));
        }
        sortVersions(out);
        return out;
    }

    private List<JsonObject> versionsFor(LocalStore.Item it) {
        List<JsonObject> out = new ArrayList<>();
        for (VersionEntry e : versionEntries(it)) out.add(e.json);
        return out;
    }

    private static int dsuFind(int[] parent, int x) {
        int r = x;
        while (parent[r] != r) r = parent[r];
        while (parent[x] != r) { int n = parent[x]; parent[x] = r; x = n; }
        return r;
    }

    /**
     * Groups finished items into library cards: movie versions merge when they share a TMDB id
     * OR the same normalized title+year (so a legacy version without TMDB id still folds into
     * its metadata-rich sibling); TV episodes merge by show title. Pending placeholders stay alone.
     */
    private static List<List<LocalStore.Item>> groupLibraryItems(List<LocalStore.Item> all) {
        int n = all.size();
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) parent[i] = i;
        Map<String, Integer> firstByKey = new HashMap<>();
        for (int i = 0; i < n; i++) {
            LocalStore.Item it = all.get(i);
            if (!"finished".equals(it.status)) continue;
            List<String> keys = new ArrayList<>();
            if ("tv".equals(it.mediaType)) {
                String t = it.title == null ? "" : it.title.trim();
                keys.add(t.isEmpty() ? "tvfile:" + String.valueOf(it.fileName) : "tv:" + t);
            } else {
                if (it.tmdbId > 0) keys.add("mt:" + it.tmdbId);
                String nt = LocalSharePick.normTitle(it.title == null ? "" : it.title);
                if (nt.isEmpty()) nt = LocalSharePick.normTitle(trimExt(it.fileName == null ? "" : it.fileName));
                if (!nt.isEmpty()) keys.add(it.year > 0 ? "mty:" + nt + "|" + it.year : "mtn:" + nt);
            }
            for (String k : keys) {
                Integer prev = firstByKey.get(k);
                if (prev == null) {
                    firstByKey.put(k, i);
                } else {
                    int a = dsuFind(parent, i), b = dsuFind(parent, prev);
                    if (a != b) parent[a] = b;
                }
            }
        }
        Map<Integer, List<LocalStore.Item>> byRoot = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            int r = dsuFind(parent, i);
            List<LocalStore.Item> g = byRoot.get(r);
            if (g == null) { g = new ArrayList<>(); byRoot.put(r, g); }
            g.add(all.get(i));
        }
        return new ArrayList<>(byRoot.values());
    }

    private List<LocalCard> buildLibraryCards(List<LocalStore.Item> all) {
        List<LocalCard> cards = new ArrayList<>();
        for (List<LocalStore.Item> g : groupLibraryItems(all)) {
            cards.add(buildCard("", g));
        }
        return cards;
    }

    private LocalCard buildCard(String groupKey, List<LocalStore.Item> items) {
        LocalCard c = new LocalCard();
        c.groupKey = groupKey;
        c.items = new ArrayList<>(items);
        c.mediaType = "tv".equals(items.get(0).mediaType) ? "tv" : "movie";
        LocalStore.Item rep;
        if (!"tv".equals(c.mediaType)) {
            List<VersionEntry> vers = new ArrayList<>();
            for (LocalStore.Item it : items) vers.add(buildVersion(it));
            sortVersions(vers);
            int repIdx = 0;
            for (int i = 0; i < vers.size(); i++) {
                LocalStore.Item x = vers.get(i).item;
                if (x.lastPlayed > 0 && x.percentDone() < 0.95) { repIdx = i; break; }
            }
            rep = vers.get(repIdx).item;
            c.versionCount = vers.size();
            for (VersionEntry e : vers) {
                c.versions.add(e.json);
                if (vers.size() > 1) c.versionIds.add(e.item.id);
            }
            c.addedAtMs = 0;
            for (LocalStore.Item x : items) if (x.addedAt > c.addedAtMs) c.addedAtMs = x.addedAt;
        } else {
            List<LocalStore.Item> eps = new ArrayList<>(items);
            eps.sort((a, b) -> {
                int[] sa = seasonEpisodeOf(a), sb = seasonEpisodeOf(b);
                if (sa[0] != sb[0]) return Integer.compare(sa[0], sb[0]);
                if (sa[1] != sb[1]) return Integer.compare(sa[1], sb[1]);
                return String.valueOf(a.fileName).compareTo(String.valueOf(b.fileName));
            });
            c.versionCount = 1;
            if (eps.size() == 1) {
                rep = eps.get(0);
            } else {
                int lastPlayedIdx = -1;
                long maxPlayed = 0;
                long maxAdded = 0, totalSize = 0;
                int watched = 0;
                double pctSum = 0;
                boolean allStrm = true;
                String firstStrm = "";
                for (int i = 0; i < eps.size(); i++) {
                    LocalStore.Item x = eps.get(i);
                    c.episodeIds.add(x.id);
                    totalSize += x.size;
                    if (x.addedAt > maxAdded) maxAdded = x.addedAt;
                    if (x.lastPlayed > 0 && x.lastPlayed > maxPlayed) { maxPlayed = x.lastPlayed; lastPlayedIdx = i; }
                    double p = x.percentDone();
                    pctSum += p;
                    if (p >= 0.95) watched++;
                    if (x.strmPath == null || x.strmPath.isEmpty()) allStrm = false;
                    else if (firstStrm.isEmpty()) firstStrm = x.strmPath;
                }
                int repIdx = 0;
                if (lastPlayedIdx >= 0) {
                    if (eps.get(lastPlayedIdx).percentDone() < 0.95) repIdx = lastPlayedIdx;
                    else {
                        repIdx = -1;
                        for (int i = lastPlayedIdx + 1; i < eps.size(); i++) {
                            if (eps.get(i).percentDone() < 0.95) { repIdx = i; break; }
                        }
                        if (repIdx < 0) {
                            for (int i = 0; i < eps.size(); i++) {
                                if (eps.get(i).percentDone() < 0.95) { repIdx = i; break; }
                            }
                        }
                        if (repIdx < 0) repIdx = 0;
                    }
                }
                rep = eps.get(repIdx);
                c.episodeCount = eps.size();
                c.size = totalSize;
                c.addedAtMs = maxAdded;
                c.lastPlayedMs = maxPlayed;
                c.watchedCount = watched;
                c.seriesPct = (int) Math.round(pctSum / eps.size() * 100.0);
                c.strmPath = allStrm ? firstStrm : "";
            }
        }

        c.id = rep.id;
        c.title = rep.title == null ? "" : rep.title;
        c.fileName = rep.fileName == null ? "" : rep.fileName;
        c.panDir = rep.panPath == null ? "" : rep.panPath;
        c.status = rep.status == null ? "" : rep.status;
        c.size = c.size > 0 ? c.size : rep.size;
        if (c.addedAtMs == 0) c.addedAtMs = rep.addedAt;
        if (c.lastPlayedMs == 0) c.lastPlayedMs = rep.lastPlayed;
        if (c.strmPath == null || c.strmPath.isEmpty()) c.strmPath = rep.strmPath == null ? "" : rep.strmPath;
        c.playPos = rep.playPos;
        c.duration = rep.duration;
        c.sourceName = rep.sourceName == null ? "" : rep.sourceName;
        int[] se = seasonEpisodeOf(rep);
        c.season = se[0];
        c.episode = se[1];
        aggregateCardMeta(c, items, rep);
        return c;
    }

    private static void aggregateCardMeta(LocalCard c, List<LocalStore.Item> items, LocalStore.Item rep) {
        for (LocalStore.Item x : items) {
            if (c.poster.isEmpty() && x.poster != null && !x.poster.isEmpty()) c.poster = x.poster;
            if (c.backdrop.isEmpty() && x.backdrop != null && !x.backdrop.isEmpty()) c.backdrop = x.backdrop;
            if (c.tmdbId == 0 && x.tmdbId > 0) c.tmdbId = x.tmdbId;
            if (c.year == 0 && x.year > 0) c.year = x.year;
            if (c.runtime == 0 && x.runtime > 0) c.runtime = x.runtime;
            if (c.vote == 0 && x.vote > 0) c.vote = x.vote;
            if (c.voteCount == 0 && x.voteCount > 0) c.voteCount = x.voteCount;
            if (c.popularity == 0 && x.popularity > 0) c.popularity = x.popularity;
            if (c.originalTitle.isEmpty() && x.originalTitle != null && !x.originalTitle.isEmpty()) c.originalTitle = x.originalTitle;
            if (c.overview.isEmpty() && x.overview != null && !x.overview.isEmpty()) c.overview = x.overview;
            if (c.releaseDate.isEmpty() && x.releaseDate != null && !x.releaseDate.isEmpty()) c.releaseDate = x.releaseDate;
            if (c.category.isEmpty() && x.category != null && !x.category.isEmpty()) c.category = x.category;
            if (c.genres.isEmpty() && x.genres != null && !x.genres.isEmpty()) c.genres = new ArrayList<>(x.genres);
            if (c.countries.isEmpty() && x.countries != null && !x.countries.isEmpty()) c.countries = new ArrayList<>(x.countries);
            if (x.metaAt > c.metaAt) c.metaAt = x.metaAt;
        }
        if (c.title.isEmpty()) {
            for (LocalStore.Item x : items) if (x.title != null && !x.title.isEmpty()) { c.title = x.title; break; }
        }
        StringBuilder sb = new StringBuilder();
        if (rep.title != null) sb.append(rep.title.toLowerCase(Locale.ROOT)).append(' ');
        if (c.originalTitle != null) sb.append(c.originalTitle.toLowerCase(Locale.ROOT)).append(' ');
        if (c.title != null) sb.append(c.title.toLowerCase(Locale.ROOT)).append(' ');
        for (LocalStore.Item x : items) {
            if (x.fileName != null) sb.append(x.fileName.toLowerCase(Locale.ROOT)).append(' ');
        }
        c.searchBlob = sb.toString();
        // Only finished items need metadata; pending placeholders should not keep polling the UI.
        boolean anyFinished = false;
        for (LocalStore.Item x : items) if ("finished".equals(x.status)) { anyFinished = true; break; }
        c.metaPending = anyFinished && cardMetaNeeded(c, System.currentTimeMillis());
    }

    private static final long DAY_MS = 24L * 3600 * 1000;

    private static boolean cardMetaNeeded(LocalCard c, long now) {
        boolean artMissing = c.poster == null || c.poster.isEmpty() || c.backdrop == null || c.backdrop.isEmpty();
        if (artMissing) return c.metaAt == 0 || now - c.metaAt >= DAY_MS;
        if (c.year > 0 && c.genres != null && !c.genres.isEmpty()) return false;
        return c.metaAt == 0 || now - c.metaAt >= 7 * DAY_MS;
    }

    private boolean itemMetaNeeded(LocalStore.Item it, long now) {
        if (it == null || !"finished".equals(it.status)) return false;
        boolean artMissing = it.poster == null || it.poster.isEmpty() || it.backdrop == null || it.backdrop.isEmpty();
        if (artMissing) return it.metaAt == 0 || now - it.metaAt >= DAY_MS;
        if (it.year > 0 && it.genres != null && !it.genres.isEmpty()) return false;
        return it.metaAt == 0 || now - it.metaAt >= 7 * DAY_MS;
    }

    private void ensureLibraryMeta() {
        if (!libMetaRunning.compareAndSet(false, true)) return;
        Thread th = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    List<LocalStore.Item> snap = store.listAll();
                    Set<String> doneKeys = new HashSet<>();
                    int failLogged = 0;
                    long now = System.currentTimeMillis();
                    for (LocalStore.Item s : snap) {
                        LocalStore.Item it = store.get(s.id);
                        if (!itemMetaNeeded(it, now)) continue;
                        String key = metaLookupKey(it);
                        if (!doneKeys.add(key)) continue;
                        LocalMedia.LibMeta m = media.lookupLibMeta(it.title, it.mediaType, it.year, it.tmdbId);
                        if (m != null && m.found) {
                            applyMetaToGroup(it, m);
                        } else {
                            markMetaFailed(it);
                            if (failLogged < 3) {
                                failLogged++;
                                addLog("WARN", "library", "元数据补全失败：" + it.title + "（"
                                        + (m == null || m.error == null || m.error.isEmpty() ? "未找到匹配结果" : m.error) + "）");
                            }
                        }
                    }
                } catch (RuntimeException ignored) {
                } finally {
                    libMetaRunning.set(false);
                }
            }
        }, "ms-lib-meta");
        th.setDaemon(true);
        th.start();
    }

    private Set<String> groupIdsOf(String itemId) {
        Set<String> ids = new HashSet<>();
        for (List<LocalStore.Item> g : groupLibraryItems(store.listAll())) {
            boolean has = false;
            for (LocalStore.Item x : g) if (x.id.equals(itemId)) { has = true; break; }
            if (!has) continue;
            for (LocalStore.Item x : g) ids.add(x.id);
            break;
        }
        ids.add(itemId);
        return ids;
    }

    /** Copies looked-up metadata to every sibling (same movie group / same show title). */
    private void applyMetaToGroup(LocalStore.Item source, LocalMedia.LibMeta m) {
        Set<String> ids = groupIdsOf(source.id);
        long now = System.currentTimeMillis();
        for (LocalStore.Item x : store.listAll()) {
            if (!ids.contains(x.id)) continue;
            if (m.tmdbId > 0 && x.tmdbId == 0) x.tmdbId = m.tmdbId;
            if (x.originalTitle == null || x.originalTitle.isEmpty()) x.originalTitle = m.originalTitle == null ? "" : m.originalTitle;
            if (x.overview == null || x.overview.isEmpty()) x.overview = m.overview == null ? "" : m.overview;
            if (x.releaseDate == null || x.releaseDate.isEmpty()) x.releaseDate = m.releaseDate == null ? "" : m.releaseDate;
            if (x.year == 0) x.year = m.year;
            if (x.runtime == 0) x.runtime = m.runtime;
            if (x.genres == null || x.genres.isEmpty()) x.genres = m.genres == null ? new ArrayList<String>() : new ArrayList<>(m.genres);
            if (x.countries == null || x.countries.isEmpty()) x.countries = m.countries == null ? new ArrayList<String>() : new ArrayList<>(m.countries);
            if (x.vote == 0) x.vote = m.vote;
            if (x.voteCount == 0) x.voteCount = m.voteCount;
            if (x.popularity == 0) x.popularity = m.popularity;
            if (x.poster == null || x.poster.isEmpty()) x.poster = m.poster == null ? "" : m.poster;
            if (x.backdrop == null || x.backdrop.isEmpty()) x.backdrop = m.backdrop == null ? "" : m.backdrop;
            x.metaAt = now;
            store.upsert(x);
        }
    }

    /** Lets the next library load retry metadata (used after TMDB settings change / manual merge). */
    private void resetLibraryMetaFlags() {
        long now = System.currentTimeMillis();
        for (LocalStore.Item x : store.listAll()) {
            if (!"finished".equals(x.status)) continue;
            boolean artMissing = empty(x.poster) || empty(x.backdrop);
            boolean infoMissing = x.year == 0 || x.genres == null || x.genres.isEmpty();
            if (!artMissing && !infoMissing) continue;
            x.metaAt = 0;
            store.upsert(x);
        }
    }

    private void markMetaFailed(LocalStore.Item source) {
        Set<String> ids = groupIdsOf(source.id);
        long now = System.currentTimeMillis();
        for (LocalStore.Item x : store.listAll()) {
            if (!ids.contains(x.id)) continue;
            x.metaAt = now;
            store.upsert(x);
        }
    }

    private String libraryVersions(String id) throws ApiException {
        LocalStore.Item it = store.get(id);
        if (it == null) throw new ApiException("影视库中不存在该文件", 404, false, false, false);
        List<JsonObject> vers = versionsFor(it);
        JsonArray arr = new JsonArray();
        for (JsonObject v : vers) arr.add(v);
        JsonObject o = new JsonObject();
        o.addProperty("itemId", id);
        o.addProperty("groupKey", movieGroupKey(it));
        o.addProperty("title", it.title);
        o.add("versions", arr);
        o.addProperty("count", vers.size());
        return o.toString();
    }

    /** Enriches metadata across version siblings and reports how many cards fold multiple files. */
    private String mergeVersions() {
        List<LocalStore.Item> all = store.listAll();
        List<List<LocalStore.Item>> groups = groupLibraryItems(all);
        int mergedGroups = 0, versionFiles = 0;
        for (List<LocalStore.Item> g : groups) {
            if (g.size() <= 1) continue;
            boolean tv = "tv".equals(g.get(0).mediaType);
            if (!tv) {
                mergedGroups++;
                versionFiles += g.size();
            }
            // Enrich every sibling from the richest record so the merged card is consistent.
            LocalStore.Item best = null;
            int bestRich = -1;
            for (LocalStore.Item x : g) {
                int rich = 0;
                if (x.tmdbId > 0) rich += 4;
                if (x.poster != null && !x.poster.isEmpty()) rich += 3;
                if (x.backdrop != null && !x.backdrop.isEmpty()) rich += 2;
                if (x.overview != null && !x.overview.isEmpty()) rich += 2;
                if (x.year > 0) rich += 2;
                if (x.genres != null && !x.genres.isEmpty()) rich += 2;
                if (x.vote > 0) rich += 1;
                if (rich > bestRich) { best = x; bestRich = rich; }
            }
            if (best == null) continue;
            for (LocalStore.Item x : g) {
                if (x == best) continue;
                boolean changed = false;
                if (x.tmdbId == 0 && best.tmdbId > 0) { x.tmdbId = best.tmdbId; changed = true; }
                if (empty(x.poster) && !empty(best.poster)) { x.poster = best.poster; changed = true; }
                if (empty(x.backdrop) && !empty(best.backdrop)) { x.backdrop = best.backdrop; changed = true; }
                if (empty(x.originalTitle) && !empty(best.originalTitle)) { x.originalTitle = best.originalTitle; changed = true; }
                if (empty(x.overview) && !empty(best.overview)) { x.overview = best.overview; changed = true; }
                if (empty(x.releaseDate) && !empty(best.releaseDate)) { x.releaseDate = best.releaseDate; changed = true; }
                if (x.year == 0 && best.year > 0) { x.year = best.year; changed = true; }
                if (x.runtime == 0 && best.runtime > 0) { x.runtime = best.runtime; changed = true; }
                if (x.vote == 0 && best.vote > 0) { x.vote = best.vote; changed = true; }
                if (x.voteCount == 0 && best.voteCount > 0) { x.voteCount = best.voteCount; changed = true; }
                if (x.popularity == 0 && best.popularity > 0) { x.popularity = best.popularity; changed = true; }
                if (x.genres == null || x.genres.isEmpty()) { x.genres = new ArrayList<>(best.genres); changed = true; }
                if (x.countries == null || x.countries.isEmpty()) { x.countries = new ArrayList<>(best.countries); changed = true; }
                if (changed) store.upsert(x);
            }
        }
        // Reset backoff so pressing 「合并多版本」 also retries failed artwork lookups.
        resetLibraryMetaFlags();
        ensureLibraryMeta();
        addLog("INFO", "library", "多版本合并检查：电影 " + mergedGroups + " 部 / 版本 " + versionFiles + " 个");
        JsonObject o = new JsonObject();
        o.addProperty("ok", true);
        o.addProperty("mergedGroups", mergedGroups);
        o.addProperty("versionFiles", versionFiles);
        o.addProperty("message", mergedGroups > 0
                ? "已将 " + versionFiles + " 个版本归入 " + mergedGroups + " 部电影；影视库显示为单张卡片，播放页可切换版本"
                : "当前没有可合并的多版本电影；同片不同清晰度会自动合并为单张卡片，播放页可切换版本");
        return o.toString();
    }

    private static boolean empty(String s) { return s == null || s.isEmpty(); }

    private static String yearOfCard(LocalCard c) {
        if (c.year > 0) return String.valueOf(c.year);
        if (c.releaseDate != null && c.releaseDate.length() >= 4) return c.releaseDate.substring(0, 4);
        return "";
    }

    private static boolean cardMatchesYear(LocalCard c, String year) {
        String y = year == null ? "" : year.trim();
        if (y.isEmpty()) return true;
        int cy = 0;
        try { cy = Integer.parseInt(yearOfCard(c)); } catch (RuntimeException ignored) {}
        if ("older".equals(y)) return cy > 0 && cy < 2010;
        if (y.endsWith("s")) {
            try {
                int base = Integer.parseInt(y.substring(0, y.length() - 1));
                return cy >= base && cy < base + 10;
            } catch (RuntimeException e) { return true; }
        }
        try { return cy == Integer.parseInt(y); } catch (RuntimeException e) { return true; }
    }

    private static final Map<String, String[]> GENRE_ALIASES = new java.util.HashMap<>();
    private static final Map<String, String[]> REGION_TOKENS = new java.util.HashMap<>();

    static {
        GENRE_ALIASES.put("anime", new String[]{"动画", "animation"});
        GENRE_ALIASES.put("comedy", new String[]{"喜剧", "comedy"});
        GENRE_ALIASES.put("action", new String[]{"动作", "action", "冒险", "adventure"});
        GENRE_ALIASES.put("romance", new String[]{"爱情", "romance"});
        GENRE_ALIASES.put("scifi", new String[]{"科幻", "科幻奇幻", "sci-fi", "science fiction"});
        GENRE_ALIASES.put("mystery", new String[]{"悬疑", "mystery", "惊悚", "thriller"});
        GENRE_ALIASES.put("crime", new String[]{"犯罪", "crime"});
        GENRE_ALIASES.put("horror", new String[]{"恐怖", "horror"});
        GENRE_ALIASES.put("drama", new String[]{"剧情", "drama"});
        GENRE_ALIASES.put("documentary", new String[]{"纪录片", "纪录", "documentary"});
        GENRE_ALIASES.put("short", new String[]{"短片", "short"});
        GENRE_ALIASES.put("animation", new String[]{"动画", "animation"});
        GENRE_ALIASES.put("family", new String[]{"家庭", "family"});
        GENRE_ALIASES.put("fantasy", new String[]{"奇幻", "fantasy"});
        GENRE_ALIASES.put("war", new String[]{"战争", "war"});
        GENRE_ALIASES.put("history", new String[]{"历史", "history"});
        GENRE_ALIASES.put("music", new String[]{"音乐", "music"});
        GENRE_ALIASES.put("western", new String[]{"西部", "western"});
        REGION_TOKENS.put("chinese", new String[]{"china", "hong kong", "taiwan", "macao", "macau", "singapore", "malaysia",
                "中国", "香港", "台湾", "华语", "cn", "hk", "tw", "sg", "my"});
        REGION_TOKENS.put("western", new String[]{"united states", "usa", "united kingdom", "france", "germany", "italy", "spain",
                "canada", "australia", "russia", "new zealand", "ireland", "netherlands", "sweden", "norway", "denmark",
                "poland", "belgium", "austria", "switzerland", "portugal", "greece", "mexico", "brazil", "argentina",
                "美国", "英国", "法国", "德国", "意大利", "西班牙", "加拿大", "澳大利亚", "俄罗斯", "欧美",
                "us", "gb", "uk", "fr", "de", "it", "es", "ca", "au", "ru", "nz", "ie", "nl", "se", "no", "dk"});
        REGION_TOKENS.put("korean", new String[]{"south korea", "korea", "韩国", "南韩", "kr"});
        REGION_TOKENS.put("japanese", new String[]{"japan", "日本", "jp"});
    }

    private static boolean cardHasGenre(LocalCard c, String key) {
        String[] aliases = GENRE_ALIASES.get(key.toLowerCase(Locale.ROOT));
        if (aliases == null) aliases = new String[]{key};
        if (c.genres == null) return false;
        for (String g : c.genres) {
            String lg = g == null ? "" : g.trim().toLowerCase(Locale.ROOT);
            for (String a : aliases) {
                String la = a.toLowerCase(Locale.ROOT);
                if (lg.equals(la) || lg.contains(la)) return true;
            }
        }
        return false;
    }

    private static List<String> regionGroups(List<String> countries) {
        List<String> groups = new ArrayList<>();
        if (countries == null || countries.isEmpty()) return groups;
        for (String g : new String[]{"chinese", "korean", "japanese", "western"}) {
            String[] toks = REGION_TOKENS.get(g);
            if (toks == null) continue;
            for (String c : countries) {
                String lc = c == null ? "" : c.trim().toLowerCase(Locale.ROOT);
                for (String tok : toks) {
                    if (lc.equals(tok) || lc.contains(tok)) {
                        if (!groups.contains(g)) groups.add(g);
                        break;
                    }
                }
            }
        }
        if (groups.isEmpty()) groups.add("other");
        return groups;
    }

    private static boolean cardMatchesRegion(LocalCard c, String region) {
        String r = region == null ? "" : region.trim().toLowerCase(Locale.ROOT);
        if (r.isEmpty()) return true;
        if (c.countries == null || c.countries.isEmpty()) return false;
        if (regionGroups(c.countries).contains(r)) return true;
        for (String cn : c.countries) {
            if (cn != null && cn.trim().equalsIgnoreCase(r)) return true;
        }
        return false;
    }

    private List<LocalCard> filterLibraryCards(List<LocalCard> cards, Map<String, String> query) {
        String cat = q(query, "cat", "").trim().toLowerCase(Locale.ROOT);
        String year = q(query, "year", "");
        String genre = q(query, "genre", "").trim();
        String region = q(query, "region", "").trim();
        String ratingStr = q(query, "rating", "").trim();
        double minVote = 0;
        try { if (!ratingStr.isEmpty()) minVote = Double.parseDouble(ratingStr); } catch (RuntimeException ignored) {}
        String sortKey = q(query, "sort", "added");

        if (("chinese".equals(cat) || "western".equals(cat) || "korean".equals(cat) || "japanese".equals(cat)) && region.isEmpty()) {
            region = cat;
        }
        if (("anime".equals(cat) || "comedy".equals(cat) || "action".equals(cat) || "romance".equals(cat) || "scifi".equals(cat)
                || "mystery".equals(cat) || "crime".equals(cat) || "horror".equals(cat) || "drama".equals(cat)
                || "documentary".equals(cat) || "short".equals(cat) || "animation".equals(cat)) && genre.isEmpty()) {
            genre = cat;
        }
        List<LocalCard> out = new ArrayList<>();
        for (LocalCard c : cards) {
            if (!cardMatchesYear(c, year)) continue;
            if (!genre.isEmpty() && !cardHasGenre(c, genre)) continue;
            if (!cardMatchesRegion(c, region)) continue;
            if (minVote > 0 && c.vote < minVote) continue;
            if ("top".equals(cat)) {
                if (c.vote > 0 && c.vote < 7.5) continue;
            } else if ("niche".equals(cat)) {
                if (c.vote < 7.0) continue;
                if (c.voteCount > 2500) continue;
            }
            out.add(c);
        }
        String implicit = "";
        if ("hot".equals(cat)) implicit = "popularity";
        else if ("top".equals(cat) || "niche".equals(cat)) implicit = "rating";
        else if ("new".equals(cat)) implicit = "year";
        String key = (implicit != null && !implicit.isEmpty() && (sortKey == null || sortKey.isEmpty() || "added".equals(sortKey)))
                ? implicit : sortKey;
        if (key == null || key.isEmpty()) key = "added";
        final String sk = key;
        out.sort((a, b) -> {
            switch (sk) {
                case "title":
                    return String.valueOf(a.title).toLowerCase(Locale.ROOT).compareTo(String.valueOf(b.title).toLowerCase(Locale.ROOT));
                case "size":
                    return Long.compare(b.size, a.size);
                case "played":
                    return Long.compare(b.lastPlayedMs, a.lastPlayedMs);
                case "added_asc":
                    return Long.compare(a.addedAtMs, b.addedAtMs);
                case "popularity":
                    if (a.popularity != b.popularity) return Double.compare(b.popularity, a.popularity);
                    return Long.compare(b.addedAtMs, a.addedAtMs);
                case "rating":
                    if (a.vote != b.vote) return Double.compare(b.vote, a.vote);
                    return Integer.compare(b.voteCount, a.voteCount);
                case "year": {
                    String ay = yearOfCard(a), by = yearOfCard(b);
                    if (ay.isEmpty()) ay = "0";
                    if (by.isEmpty()) by = "0";
                    if (!ay.equals(by)) return by.compareTo(ay);
                    return Long.compare(b.addedAtMs, a.addedAtMs);
                }
                default:
                    return Long.compare(b.addedAtMs, a.addedAtMs);
            }
        });
        return out;
    }

    private String deleteLibrary(JsonObject body) throws IOException {
        JsonArray ids = body != null && body.has("ids") && body.get("ids").isJsonArray()
                ? body.getAsJsonArray("ids") : new JsonArray();
        int removed = 0;
        for (JsonElement el : ids) {
            String id = el == null || el.isJsonNull() ? "" : el.getAsString();
            LocalStore.Item it = store.get(id);
            if (it == null) continue;
            if (!it.strmPath.isEmpty()) {
                File f = new File(it.strmPath);
                if (f.exists()) f.delete();
            }
            store.delete(id);
            removed++;
        }
        return "{\"ok\":true,\"removed\":" + removed + ",\"message\":\"已从本地影视库移除 " + removed + " 项\"}";
    }

    private static String q(Map<String, String> query, String key, String def) {
        if (query == null) return def;
        String v = query.get(key);
        return v == null || v.isEmpty() ? def : v;
    }

    private static String formatDate(long ms) {
        if (ms <= 0) return "";
        try {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(ms));
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String str(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return "";
        try { return o.get(key).getAsString(); } catch (RuntimeException e) { return ""; }
    }

    private static int intOf(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return 0;
        try { return o.get(key).getAsInt(); } catch (RuntimeException e) { return 0; }
    }

    private static String fieldOrNull(JsonObject o, String key) {
        return o == null || !o.has(key) || o.get(key).isJsonNull() ? null : str(o, key);
    }

    private static JsonObject toObj(Object body) {
        return body == null ? new JsonObject() : GSON.toJsonTree(body).getAsJsonObject();
    }

    private static JsonObject parseOrEmpty(String text) {
        try {
            JsonElement el = JsonParser.parseString(text);
            return el.isJsonObject() ? el.getAsJsonObject() : new JsonObject();
        } catch (RuntimeException e) {
            return new JsonObject();
        }
    }

    private static String formatSize(long n) {
        if (n <= 0) return "";
        double v = n;
        String[] units = {"B", "KB", "MB", "GB", "TB"};
        int i = 0;
        while (v >= 1024 && i < units.length - 1) { v /= 1024; i++; }
        return String.format(java.util.Locale.US, "%.2f %s", v, units[i]);
    }

    private static String resolutionLabel(int res) {
        if (res >= 2160) return "2160p";
        if (res >= 1080) return "1080p";
        if (res >= 720) return "720p";
        return "";
    }
}
