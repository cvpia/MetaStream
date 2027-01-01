package app.metastream.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Local-mode discover / search / detail backend: talks to TMDB (user's own
 * API key / token / proxy) and Douban directly from the device, so the app can
 * browse and search without any MetaStream server.
 */
class LocalMedia {
    private static final String UA_DESKTOP = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final String UA_MOBILE = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1";

    private final LocalStore store;

    LocalMedia(LocalStore store) {
        this.store = store;
    }

    // ---- config (kv) ----

    private String kv(String key, String def) {
        String v = store.kvGet(key, def);
        return v == null ? def : v;
    }

    String apiKey() { return kv("tmdb_api_key", ""); }
    String accessToken() { return kv("tmdb_access_token", ""); }
    String proxyStr() { return kv("tmdb_proxy", ""); }
    String apiBase() {
        String b = kv("tmdb_api_base", "").trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        return b.isEmpty() ? "https://api.themoviedb.org/3" : b;
    }
    String imageBase() {
        String b = kv("tmdb_image_base", "").trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        return b.isEmpty() ? "https://image.tmdb.org/t/p" : b;
    }
    String language() {
        String l = kv("tmdb_language", "zh-CN").trim();
        return l.isEmpty() ? "zh-CN" : l;
    }

    JsonObject tmdbConfigJson() {
        JsonObject o = new JsonObject();
        o.addProperty("apiKey", apiKey());
        o.addProperty("accessToken", accessToken());
        o.addProperty("proxy", proxyStr());
        o.addProperty("apiBase", kv("tmdb_api_base", ""));
        o.addProperty("imageBase", kv("tmdb_image_base", ""));
        o.addProperty("language", language());
        return o;
    }

    String saveTmdb(JsonObject body) throws IOException {
        String key = str(body, "apiKey").trim();
        String token = str(body, "accessToken").trim();
        String proxy = str(body, "proxy").trim();
        String api = str(body, "apiBase").trim();
        String img = str(body, "imageBase").trim();
        String lang = str(body, "language").trim();
        if (!proxy.isEmpty()) {
            HttpUrl pu = HttpUrl.parse(proxy);
            if (pu == null || pu.host().isEmpty()) throw new IOException("代理地址格式错误（示例 http://127.0.0.1:7890）");
        }
        store.kvSet("tmdb_api_key", key);
        store.kvSet("tmdb_access_token", token);
        store.kvSet("tmdb_proxy", proxy);
        store.kvSet("tmdb_api_base", api);
        store.kvSet("tmdb_image_base", img);
        store.kvSet("tmdb_language", lang.isEmpty() ? "zh-CN" : lang);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.add("tmdb", tmdbConfigJson());
        return out.toString();
    }

    private static String str(JsonObject o, String k) {
        if (o == null || !o.has(k) || o.get(k).isJsonNull()) return "";
        try {
            return o.get(k).getAsString();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static int intOf(JsonElement e, int def) {
        if (e == null || e.isJsonNull()) return def;
        try {
            return e.getAsInt();
        } catch (RuntimeException ex) {
            return def;
        }
    }

    private static String sOf(JsonElement e) {
        if (e == null || e.isJsonNull()) return "";
        try {
            return e.getAsString();
        } catch (RuntimeException ex) {
            return "";
        }
    }

    // ---- http clients ----

    private volatile String clientCacheKey;
    private volatile OkHttpClient tmdbHttpClient;
    private volatile OkHttpClient doubanHttpClient;
    private volatile OkHttpClient plainHttpClient;

    /** Builds (and caches) the HTTP clients for the current proxy setting once. */
    private synchronized void refreshClients(boolean strict) throws IOException {
        String p = proxyStr().trim();
        if (p.equals(clientCacheKey) && tmdbHttpClient != null && doubanHttpClient != null) return;
        Proxy proxy = null;
        if (!p.isEmpty()) {
            HttpUrl pu = HttpUrl.parse(p);
            if (pu == null || pu.host().isEmpty()) {
                if (strict) throw new IOException("TMDB 代理地址格式错误");
            } else {
                int port = pu.port() > 0 ? pu.port() : ("https".equals(pu.scheme()) ? 443 : 80);
                proxy = new Proxy(Proxy.Type.HTTP, new InetSocketAddress(pu.host(), port));
            }
        }
        OkHttpClient.Builder tb = new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).writeTimeout(15, TimeUnit.SECONDS);
        OkHttpClient.Builder db = new OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS);
        if (proxy != null) {
            tb.proxy(proxy);
            db.proxy(proxy);
        }
        tmdbHttpClient = tb.build();
        doubanHttpClient = db.build();
        clientCacheKey = p;
    }

    private OkHttpClient tmdbHttp() throws IOException {
        refreshClients(true);
        return tmdbHttpClient;
    }

    private OkHttpClient doubanHttp() {
        try {
            refreshClients(false);
            if (doubanHttpClient != null) return doubanHttpClient;
        } catch (IOException ignored) {
        }
        return plainHttp();
    }

    private synchronized OkHttpClient plainHttp() {
        if (plainHttpClient == null) {
            plainHttpClient = new OkHttpClient.Builder()
                    .connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build();
        }
        return plainHttpClient;
    }

    /** Fetches remote image bytes for /api/img in local mode (adds Douban Referer, uses TMDB proxy). */
    byte[] imageBytes(String rawUrl) throws IOException {
        String u = rawUrl == null ? "" : rawUrl.trim();
        if (!u.startsWith("http://") && !u.startsWith("https://")) throw new IOException("无效的图片地址");
        OkHttpClient cl;
        try {
            cl = u.contains("doubanio.com") ? doubanHttp() : tmdbHttp();
        } catch (IOException e) {
            cl = plainHttp();
        }
        Request.Builder rb = new Request.Builder().url(u).header("User-Agent", UA_DESKTOP);
        if (u.contains("doubanio.com") || u.contains("douban.com")) rb.header("Referer", "https://movie.douban.com/");
        try (Response resp = cl.newCall(rb.build()).execute()) {
            if (!resp.isSuccessful()) throw new IOException("图片加载失败（HTTP " + resp.code() + "）");
            ResponseBody body = resp.body();
            if (body == null) return new byte[0];
            long len = body.contentLength();
            if (len > 12 * 1024 * 1024) throw new IOException("图片过大");
            return body.bytes();
        }
    }

    private static String imgProxy(String u) {
        if (u == null || u.isEmpty()) return "";
        try {
            return "/api/img?u=" + URLEncoder.encode(u, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    // ---- TMDB ----

    private JsonObject tmdbGet(String path, String query) throws IOException {
        if (apiKey().isEmpty() && accessToken().isEmpty()) throw new IOException("尚未配置 TMDB API Key 或访问令牌");
        String base = apiBase();
        String url = base + path;
        StringBuilder qs = new StringBuilder();
        if (query != null && !query.isEmpty()) qs.append(query);
        if (!language().isEmpty()) {
            if (qs.length() > 0) qs.append("&");
            qs.append("language=").append(URLEncoder.encode(language(), "UTF-8"));
        }
        if (accessToken().isEmpty()) {
            if (qs.length() > 0) qs.append("&");
            qs.append("api_key=").append(URLEncoder.encode(apiKey(), "UTF-8"));
        }
        if (qs.length() > 0) url += (url.contains("?") ? "&" : "?") + qs;
        Request.Builder rb = new Request.Builder().url(url).header("Accept", "application/json");
        if (!accessToken().isEmpty()) rb.header("Authorization", "Bearer " + accessToken());
        try (Response resp = tmdbHttp().newCall(rb.build()).execute()) {
            String text = resp.body() == null ? "" : resp.body().string();
            if (!resp.isSuccessful()) {
                String msg = "HTTP " + resp.code();
                try {
                    JsonObject e = JsonParser.parseString(text).getAsJsonObject();
                    if (e.has("status_message")) msg = e.get("status_message").getAsString();
                } catch (RuntimeException ignored) {
                }
                if (resp.code() == 401) msg = "TMDB 认证失败：API Key 或访问令牌无效";
                throw new IOException("TMDB: " + msg);
            }
            try {
                return JsonParser.parseString(text).getAsJsonObject();
            } catch (RuntimeException e) {
                throw new IOException("TMDB 响应解析失败");
            }
        } catch (IOException e) {
            if (e.getMessage() != null && e.getMessage().startsWith("TMDB")) throw e;
            if (!proxyStr().isEmpty()) throw new IOException("连接 TMDB 失败（代理 " + proxyStr() + "）：" + e.getMessage());
            throw new IOException("连接 TMDB 失败：" + e.getMessage() + "（国内网络需在设置中配置代理）");
        }
    }

    String tmdbPing() {
        long t0 = System.currentTimeMillis();
        JsonObject o = new JsonObject();
        try {
            tmdbGet("/configuration", null);
            o.addProperty("ok", true);
            o.addProperty("latencyMs", System.currentTimeMillis() - t0);
            o.addProperty("message", "TMDB 连接正常");
        } catch (IOException e) {
            o.addProperty("ok", false);
            o.addProperty("latencyMs", System.currentTimeMillis() - t0);
            o.addProperty("error", e.getMessage() == null ? "连接失败" : e.getMessage());
        }
        return o.toString();
    }

    // ---- library metadata (poster / backdrop / year / genres / rating) ----

    static class LibMeta {
        boolean found;
        String error = "";
        int tmdbId;
        String title = "";
        String originalTitle = "";
        String overview = "";
        String releaseDate = "";
        String poster = "";
        String backdrop = "";
        int year;
        int runtime;
        List<String> genres = new ArrayList<>();
        List<String> countries = new ArrayList<>();
        double vote;
        int voteCount;
        double popularity;
    }

    /**
     * Looks up artwork + classification metadata for a library item. TMDB (user's
     * own key / token / proxy) is preferred; Douban is used as a fallback so the
     * library still shows posters when TMDB is not configured or unreachable.
     */
    LibMeta lookupLibMeta(String title, String mediaType, int year, int tmdbId) {
        String type = "tv".equals(mediaType) ? "tv" : "movie";
        String q = title == null ? "" : title.trim();
        LibMeta m = null;
        String err = "";
        if (q.isEmpty() && tmdbId <= 0) {
            LibMeta none = new LibMeta();
            none.error = "缺少片名";
            return none;
        }
        if (!apiKey().isEmpty() || !accessToken().isEmpty()) {
            try {
                JsonObject d = null;
                if (tmdbId > 0) {
                    try {
                        d = tmdbGet("/" + type + "/" + tmdbId, null);
                    } catch (IOException e) {
                        err = e.getMessage() == null ? "" : e.getMessage();
                    }
                }
                if (d == null && !q.isEmpty()) {
                    JsonObject sr = tmdbGet("/search/" + type, "query=" + enc(q) + "&page=1");
                    JsonObject pick = pickTmdbResult(sr, q, year);
                    if (pick != null) {
                        int pid = intOf(pick.get("id"), 0);
                        JsonObject detail = null;
                        if (pid > 0) {
                            try {
                                detail = tmdbGet("/" + type + "/" + pid, null);
                            } catch (IOException e) {
                                detail = pick;
                            }
                        }
                        d = detail != null ? detail : pick;
                    }
                }
                if (d != null) m = libMetaFromTmdb(d);
            } catch (IOException | RuntimeException e) {
                err = e.getMessage() == null ? "" : e.getMessage();
            }
        } else {
            err = "未配置 TMDB";
        }
        if (m == null && !q.isEmpty()) {
            try {
                m = doubanLibMeta(q, type, year);
            } catch (IOException | RuntimeException e) {
                if (err.isEmpty()) err = e.getMessage() == null ? "" : e.getMessage();
            }
        }
        if (m == null) {
            LibMeta none = new LibMeta();
            none.error = err.isEmpty() ? "未找到匹配的元数据" : err;
            return none;
        }
        m.found = true;
        return m;
    }

    private JsonObject pickTmdbResult(JsonObject sr, String title, int year) {
        if (sr == null || !sr.has("results") || !sr.get("results").isJsonArray()) return null;
        String want = LocalSharePick.normTitle(title);
        JsonObject best = null, first = null;
        int bestScore = -1;
        for (JsonElement el : sr.getAsJsonArray("results")) {
            if (!el.isJsonObject()) continue;
            JsonObject r = el.getAsJsonObject();
            if (first == null) first = r;
            String t = sOf(r.get("title"));
            if (t.isEmpty()) t = sOf(r.get("name"));
            String ot = sOf(r.get("original_title"));
            if (ot.isEmpty()) ot = sOf(r.get("original_name"));
            int score = 0;
            if (!want.isEmpty() && want.equals(LocalSharePick.normTitle(t))) score += 100;
            if (!want.isEmpty() && !ot.isEmpty() && want.equals(LocalSharePick.normTitle(ot))) score += 90;
            String date = sOf(r.get("release_date"));
            if (date.isEmpty()) date = sOf(r.get("first_air_date"));
            int y = date.length() >= 4 ? parseIntSafe(date.substring(0, 4)) : 0;
            if (year > 0 && y > 0) {
                if (y == year) score += 20;
                else if (Math.abs(y - year) <= 1) score += 5;
            }
            if (score > bestScore) {
                bestScore = score;
                best = r;
            }
        }
        if (bestScore <= 0) return first;
        return best;
    }

    private static int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static void addUnique(List<String> list, String value) {
        String v = value == null ? "" : value.trim();
        if (v.isEmpty()) return;
        for (String x : list) if (x.equalsIgnoreCase(v)) return;
        list.add(v);
    }

    private LibMeta libMetaFromTmdb(JsonObject d) {
        LibMeta m = new LibMeta();
        m.tmdbId = intOf(d.get("id"), 0);
        String title = sOf(d.get("title"));
        if (title.isEmpty()) title = sOf(d.get("name"));
        m.title = title;
        String orig = sOf(d.get("original_title"));
        if (orig.isEmpty()) orig = sOf(d.get("original_name"));
        m.originalTitle = orig;
        m.overview = sOf(d.get("overview"));
        String pp = sOf(d.get("poster_path"));
        String bp = sOf(d.get("backdrop_path"));
        if (!pp.isEmpty()) m.poster = imgProxy(imageBase() + "/w500" + pp);
        if (!bp.isEmpty()) m.backdrop = imgProxy(imageBase() + "/w780" + bp);
        String date = sOf(d.get("release_date"));
        if (date.isEmpty()) date = sOf(d.get("first_air_date"));
        m.releaseDate = date;
        if (date.length() >= 4) m.year = parseIntSafe(date.substring(0, 4));
        if (m.year == 0 && d.has("year")) m.year = intOf(d.get("year"), 0);
        int rt = intOf(d.get("runtime"), 0);
        if (rt <= 0 && d.has("episode_run_time") && d.get("episode_run_time").isJsonArray()
                && d.getAsJsonArray("episode_run_time").size() > 0) {
            rt = intOf(d.getAsJsonArray("episode_run_time").get(0), 0);
        }
        m.runtime = rt;
        if (d.has("vote_average") && !d.get("vote_average").isJsonNull()) {
            try { m.vote = d.get("vote_average").getAsDouble(); } catch (RuntimeException ignored) {}
        }
        m.voteCount = intOf(d.get("vote_count"), 0);
        if (d.has("popularity") && !d.get("popularity").isJsonNull()) {
            try { m.popularity = d.get("popularity").getAsDouble(); } catch (RuntimeException ignored) {}
        }
        if (d.has("genres") && d.get("genres").isJsonArray()) {
            for (JsonElement ge : d.getAsJsonArray("genres")) {
                if (!ge.isJsonObject()) continue;
                addUnique(m.genres, sOf(ge.getAsJsonObject().get("name")));
            }
        }
        if (d.has("production_countries") && d.get("production_countries").isJsonArray()) {
            for (JsonElement ce : d.getAsJsonArray("production_countries")) {
                if (ce.isJsonObject()) addUnique(m.countries, sOf(ce.getAsJsonObject().get("name")));
            }
        }
        if (m.countries.isEmpty() && d.has("origin_country") && d.get("origin_country").isJsonArray()) {
            for (JsonElement ce : d.getAsJsonArray("origin_country")) addUnique(m.countries, sOf(ce));
        }
        return m;
    }

    private LibMeta doubanLibMeta(String title, String mediaType, int year) throws IOException {
        String url = "https://movie.douban.com/j/subject_suggest?q=" + enc(title);
        String text = doubanGetRaw(url, UA_MOBILE);
        JsonElement el = JsonParser.parseString(text);
        if (!el.isJsonArray()) return null;
        String want = LocalSharePick.normTitle(title);
        String bestId = "";
        int bestScore = -1;
        for (JsonElement e : el.getAsJsonArray()) {
            if (!e.isJsonObject()) continue;
            JsonObject s = e.getAsJsonObject();
            String id = sOf(s.get("id")).trim();
            if (id.isEmpty()) continue;
            String type = sOf(s.get("type"));
            String t = sOf(s.get("title"));
            String sub = sOf(s.get("sub_title"));
            String y = sOf(s.get("year"));
            int score = 0;
            if (!type.isEmpty() && type.equals(mediaType)) score += 20;
            if (!want.isEmpty() && want.equals(LocalSharePick.normTitle(t))) score += 100;
            if (!want.isEmpty() && !sub.isEmpty() && want.equals(LocalSharePick.normTitle(sub))) score += 80;
            int yy = parseIntSafe(y);
            if (year > 0 && yy > 0) {
                if (yy == year) score += 20;
                else if (Math.abs(yy - year) <= 1) score += 5;
            }
            if (score > bestScore) {
                bestScore = score;
                bestId = id;
            }
        }
        if (bestId.isEmpty()) return null;
        java.util.Map<String, String> q = new java.util.HashMap<>();
        q.put("source", "douban");
        q.put("type", mediaType);
        q.put("id", bestId);
        String detailJson = detail(q);
        JsonObject d = JsonParser.parseString(detailJson).getAsJsonObject();
        LibMeta m = new LibMeta();
        m.title = sOf(d.get("title"));
        m.originalTitle = sOf(d.get("originalTitle"));
        m.overview = sOf(d.get("overview"));
        m.poster = sOf(d.get("poster"));
        m.backdrop = sOf(d.get("backdrop"));
        m.releaseDate = sOf(d.get("date"));
        m.year = parseIntSafe(sOf(d.get("year")));
        m.runtime = intOf(d.get("runtime"), 0);
        if (d.has("vote") && !d.get("vote").isJsonNull()) {
            try { m.vote = d.get("vote").getAsDouble(); } catch (RuntimeException ignored) {}
        }
        m.voteCount = intOf(d.get("voteCount"), 0);
        m.popularity = m.vote * 10;
        if (d.has("genres") && d.get("genres").isJsonArray()) {
            for (JsonElement ge : d.getAsJsonArray("genres")) addUnique(m.genres, sOf(ge));
        }
        if (d.has("countries") && d.get("countries").isJsonArray()) {
            for (JsonElement ce : d.getAsJsonArray("countries")) addUnique(m.countries, sOf(ce));
        }
        if (m.poster.isEmpty() && m.backdrop.isEmpty() && m.overview.isEmpty() && m.genres.isEmpty()) return null;
        return m;
    }

    private UnifiedJson tmdbItem(JsonObject r, String fallbackType) {
        UnifiedJson u = new UnifiedJson();
        u.id = intOf(r.get("id"), 0);
        String mt = sOf(r.get("media_type"));
        if (mt.isEmpty() || "all".equals(mt)) mt = fallbackType;
        if (!"tv".equals(mt)) mt = "movie";
        u.mediaType = mt;
        u.source = "tmdb";
        String title = sOf(r.get("title"));
        if (title.isEmpty()) title = sOf(r.get("name"));
        String original = sOf(r.get("original_title"));
        if (original.isEmpty()) original = sOf(r.get("original_name"));
        String date = sOf(r.get("release_date"));
        if (date.isEmpty()) date = sOf(r.get("first_air_date"));
        u.title = title;
        u.originalTitle = original;
        u.overview = sOf(r.get("overview"));
        String pp = sOf(r.get("poster_path"));
        String bp = sOf(r.get("backdrop_path"));
        u.poster = pp.isEmpty() ? "" : imgProxy(imageBase() + "/w500" + pp);
        u.backdrop = bp.isEmpty() ? "" : imgProxy(imageBase() + "/w780" + bp);
        u.date = date;
        u.year = date.length() >= 4 ? date.substring(0, 4) : "";
        u.vote = r.has("vote_average") && !r.get("vote_average").isJsonNull() ? r.get("vote_average").getAsDouble() : 0;
        u.voteCount = intOf(r.get("vote_count"), 0);
        if (r.has("genre_ids") && r.get("genre_ids").isJsonArray()) {
            for (JsonElement g : r.getAsJsonArray("genre_ids")) u.genreIds.add(intOf(g, 0));
        }
        return u;
    }

    private static class UnifiedJson {
        int id;
        String source = "tmdb", mediaType = "movie", title = "", originalTitle = "", overview = "";
        String poster = "", backdrop = "", date = "", year = "", episodes = "";
        double vote;
        int voteCount;
        List<Integer> genreIds = new ArrayList<>();
        boolean inLibrary;

        JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("id", id);
            o.addProperty("source", source);
            o.addProperty("mediaType", mediaType);
            o.addProperty("title", title);
            if (!originalTitle.isEmpty()) o.addProperty("originalTitle", originalTitle);
            o.addProperty("overview", overview);
            if (!poster.isEmpty()) o.addProperty("poster", poster);
            if (!backdrop.isEmpty()) o.addProperty("backdrop", backdrop);
            if (!date.isEmpty()) o.addProperty("date", date);
            if (!year.isEmpty()) o.addProperty("year", year);
            o.addProperty("vote", vote);
            if (voteCount > 0) o.addProperty("voteCount", voteCount);
            if (!episodes.isEmpty()) o.addProperty("episodes", episodes);
            if (!genreIds.isEmpty()) {
                JsonArray ga = new JsonArray();
                for (Integer g : genreIds) ga.add(g);
                o.add("genreIds", ga);
            }
            if (inLibrary) o.addProperty("inLibrary", true);
            return o;
        }
    }

    private void annotateInLibrary(List<UnifiedJson> items) {
        if (items == null || items.isEmpty()) return;
        List<LocalStore.Item> lib = store.listAll();
        if (lib.isEmpty()) return;
        for (UnifiedJson it : items) {
            String n = LocalSharePick.normTitle(it.title);
            for (LocalStore.Item li : lib) {
                if (n.isEmpty()) continue;
                if (n.equals(LocalSharePick.normTitle(li.title))) {
                    it.inLibrary = true;
                    break;
                }
            }
        }
    }

    // ---- categories / meta ----

    String metaJson() {
        String[][] cats = {
                {"movie", "all", "全部"}, {"movie", "trending", "热门"}, {"movie", "top_rated", "高分"},
                {"movie", "now_playing", "正在热映"}, {"movie", "chinese", "华语"}, {"movie", "western", "欧美"},
                {"movie", "jpkr", "日韩"}, {"movie", "animation", "动画"}, {"movie", "documentary", "纪录"},
                {"tv", "all", "全部"}, {"tv", "trending", "热门"}, {"tv", "top_rated", "高分"},
                {"tv", "on_the_air", "正在播出"}, {"tv", "cn", "国产剧"}, {"tv", "hktw", "港台剧"},
                {"tv", "jpkr", "日韩剧"}, {"tv", "western", "欧美剧"}, {"tv", "anime", "动画剧集"},
                {"tv", "variety", "综艺"}, {"tv", "documentary", "纪录片"},
        };
        String[][] dbCats = {
                {"movie", "hot", "热门", "热门", "recommend"}, {"movie", "new", "最新", "最新", "time"},
                {"movie", "high", "豆瓣高分", "豆瓣高分", "rank"}, {"movie", "under", "冷门佳片", "冷门佳片", "rank"},
                {"movie", "chinese", "华语", "华语", "recommend"}, {"movie", "western", "欧美", "欧美", "recommend"},
                {"movie", "korean", "韩国", "韩国", "recommend"}, {"movie", "japanese", "日本", "日本", "recommend"},
                {"movie", "animation", "动画", "动画", "recommend"}, {"movie", "comedy", "喜剧", "喜剧", "recommend"},
                {"movie", "action", "动作", "动作", "recommend"}, {"movie", "romance", "爱情", "爱情", "recommend"},
                {"movie", "scifi", "科幻", "科幻", "recommend"}, {"movie", "suspense", "悬疑", "悬疑", "recommend"},
                {"movie", "crime", "犯罪", "犯罪", "recommend"}, {"movie", "horror", "恐怖", "恐怖", "recommend"},
                {"movie", "drama", "剧情", "剧情", "recommend"}, {"movie", "documentary", "纪录片", "纪录片", "recommend"},
                {"movie", "short", "短片", "短片", "recommend"},
                {"tv", "hot", "热门", "热门", "recommend"}, {"tv", "new", "最新", "最新", "time"},
                {"tv", "high", "豆瓣高分", "豆瓣高分", "rank"}, {"tv", "cn", "国产剧", "国产剧", "recommend"},
                {"tv", "hktw", "港剧", "港剧", "recommend"}, {"tv", "us", "美剧", "美剧", "recommend"},
                {"tv", "uk", "英剧", "英剧", "recommend"}, {"tv", "kr", "韩剧", "韩剧", "recommend"},
                {"tv", "jp", "日剧", "日剧", "recommend"}, {"tv", "anime", "日本动画", "日本动画", "recommend"},
                {"tv", "variety", "综艺", "综艺", "recommend"}, {"tv", "documentary", "纪录片", "纪录片", "recommend"},
        };
        JsonObject out = new JsonObject();
        JsonObject tmdb = new JsonObject();
        for (String[] c : cats) {
            if (!tmdb.has(c[0])) tmdb.add(c[0], new JsonArray());
            JsonObject o = new JsonObject();
            o.addProperty("key", c[1]);
            o.addProperty("label", c[2]);
            tmdb.getAsJsonArray(c[0]).add(o);
        }
        out.add("tmdb", tmdb);
        JsonObject douban = new JsonObject();
        for (String[] c : dbCats) {
            if (!douban.has(c[0])) douban.add(c[0], new JsonArray());
            JsonObject o = new JsonObject();
            o.addProperty("key", c[1]);
            o.addProperty("label", c[2]);
            o.addProperty("tag", c[3]);
            o.addProperty("sort", c[4]);
            douban.getAsJsonArray(c[0]).add(o);
        }
        out.add("douban", douban);
        JsonObject genres = new JsonObject();
        genres.add("movie", options(new String[][]{{"28", "动作"}, {"12", "冒险"}, {"16", "动画"}, {"35", "喜剧"}, {"80", "犯罪"}, {"99", "纪录"}, {"18", "剧情"}, {"10751", "家庭"}, {"14", "奇幻"}, {"36", "历史"}, {"27", "恐怖"}, {"10402", "音乐"}, {"9648", "悬疑"}, {"10749", "爱情"}, {"878", "科幻"}, {"53", "惊悚"}, {"10752", "战争"}, {"37", "西部"}}));
        genres.add("tv", options(new String[][]{{"10759", "动作冒险"}, {"16", "动画"}, {"35", "喜剧"}, {"80", "犯罪"}, {"99", "纪录"}, {"18", "剧情"}, {"10751", "家庭"}, {"10762", "儿童"}, {"9648", "悬疑"}, {"10763", "新闻"}, {"10764", "真人秀"}, {"10765", "科幻奇幻"}, {"10766", "肥皂剧"}, {"10767", "脱口秀"}, {"10768", "战争政治"}, {"37", "西部"}}));
        out.add("genres", genres);
        JsonArray years = new JsonArray();
        years.add(option("", "全部年度"));
        int cur = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
        for (int y = cur; y >= cur - 10; y--) years.add(option(String.valueOf(y), y + " 年"));
        years.add(option("older", (cur - 11) + " 年以前"));
        out.add("years", years);
        JsonObject sorts = new JsonObject();
        String[][] sortDef = {{"popularity.desc", "热度降序"}, {"vote_average.desc", "评分降序"}, {"primary_release_date.desc", "最新上映"}};
        sorts.add("movie", options(sortDef));
        sorts.add("tv", options(new String[][]{{"popularity.desc", "热度降序"}, {"vote_average.desc", "评分降序"}, {"first_air_date.desc", "最新播出"}}));
        out.add("sorts", sorts);
        out.add("ratings", options(new String[][]{{"", "不限评分"}, {"9", "9 分以上"}, {"8", "8 分以上"}, {"7", "7 分以上"}, {"6", "6 分以上"}}));
        out.add("regions", options(new String[][]{{"", "全部地区"}, {"CN", "中国大陆"}, {"HK", "中国香港"}, {"TW", "中国台湾"}, {"US", "美国"}, {"GB", "英国"}, {"JP", "日本"}, {"KR", "韩国"}, {"FR", "法国"}, {"DE", "德国"}, {"IN", "印度"}, {"TH", "泰国"}, {"ES", "西班牙"}, {"IT", "意大利"}, {"CA", "加拿大"}, {"AU", "澳大利亚"}}));
        return out.toString();
    }

    private static JsonObject option(String k, String l) {
        JsonObject o = new JsonObject();
        o.addProperty("key", k);
        o.addProperty("label", l);
        return o;
    }

    private static JsonArray options(String[][] kv) {
        JsonArray a = new JsonArray();
        for (String[] e : kv) a.add(option(e[0], e[1]));
        return a;
    }

    // ---- discover ----

    String discover(java.util.Map<String, String> q) throws IOException {
        String source = q.getOrDefault("source", "tmdb");
        if (source == null || source.isEmpty()) source = "tmdb";
        String mediaType = "tv".equals(q.get("type")) ? "tv" : "movie";
        int page = 1;
        try {
            page = Math.max(1, Integer.parseInt(q.getOrDefault("page", "1")));
            if (page < 1) page = 1;
        } catch (RuntimeException ignored) {
            page = 1;
        }
        String category = q.get("category");
        if (category == null || category.isEmpty()) category = "all";

        JsonObject out = new JsonObject();
        out.addProperty("source", source);
        out.addProperty("type", mediaType);
        out.addProperty("category", category);
        out.addProperty("page", page);
        if ("douban".equals(source)) {
            String[][] dbList = {
                    {"movie|hot", "热门", "recommend"}, {"movie|new", "最新", "time"}, {"movie|high", "豆瓣高分", "rank"},
                    {"movie|under", "冷门佳片", "rank"}, {"movie|chinese", "华语", "recommend"}, {"movie|western", "欧美", "recommend"},
                    {"movie|korean", "韩国", "recommend"}, {"movie|japanese", "日本", "recommend"}, {"movie|animation", "动画", "recommend"},
                    {"movie|comedy", "喜剧", "recommend"}, {"movie|action", "动作", "recommend"}, {"movie|romance", "爱情", "recommend"},
                    {"movie|scifi", "科幻", "recommend"}, {"movie|suspense", "悬疑", "recommend"}, {"movie|couldnot", "犯罪", "recommend"},
                    {"movie|crime", "犯罪", "recommend"}, {"movie|horror", "恐怖", "recommend"}, {"movie|drama", "剧情", "recommend"},
                    {"movie|documentary", "纪录片", "recommend"}, {"movie|short", "短片", "recommend"},
                    {"tv|hot", "热门", "recommend"}, {"tv|new", "最新", "time"}, {"tv|high", "豆瓣高分", "rank"},
                    {"tv|cn", "国产剧", "recommend"}, {"tv|hktw", "港剧", "recommend"}, {"tv|us", "美剧", "recommend"},
                    {"tv|uk", "英剧", "recommend"}, {"tv|kr", "韩剧", "recommend"}, {"tv|jp", "日剧", "recommend"},
                    {"tv|anime", "日本动画", "recommend"}, {"tv|variety", "综艺", "recommend"}, {"tv|documentary", "纪录片", "recommend"},
            };
            String tag = "热门", sort = "recommend";
            String key = mediaType + "|" + category;
            for (String[] e : dbList) {
                if (e[0].equals(key)) {
                    tag = e[1];
                    sort = e[2];
                    break;
                }
            }
            if ("all".equals(category)) {
                tag = "热门";
                sort = "recommend";
            }
            return doubanList(mediaType, tag, sort, page, out);
        }
        // TMDB
        StringBuilder query = new StringBuilder();
        String path;
        String[] filters = {"year", "genre", "region", "rating", "sort"};
        boolean hasFilter = false;
        for (String k : filters) if (q.get(k) != null && !q.get(k).isEmpty()) hasFilter = true;
        boolean preset = ("trending".equals(category) || "top_rated".equals(category) || "now_playing".equals(category) || "on_the_air".equals(category));
        if (preset && !hasFilter) {
            path = "trending".equals(category) ? ("/trending/" + mediaType + "/week")
                    : ("top_rated".equals(category) ? "/" + mediaType + "/top_rated" : ("now_playing".equals(category) ? "/movie/now_playing" : "/tv/on_the_air"));
            query.append("page=").append(page);
        } else {
            path = "/discover/" + mediaType;
            // category presets
            if ("movie".equals(mediaType)) {
                if ("chinese".equals(category)) { query.append("with_original_language=zh&with_origin_country=CN%7CHK%7CTW&"); }
                else if ("western".equals(category)) { query.append("with_original_language=en&with_origin_country=US%7CGB%7CCA%7CAU%7CFR%7CDE%7CES%7CIT&"); }
                else if ("jpkr".equals(category)) { query.append("with_origin_country=JP%7CKR&"); }
                else if ("animation".equals(category)) { query.append("with_genres=16&"); }
                else if ("documentary".equals(category)) { query.append("with_genres=99&"); }
            } else {
                if ("cn".equals(category)) { query.append("with_origin_country=CN&with_original_language=zh&"); }
                else if ("hktw".equals(category)) { query.append("with_origin_country=HK%7CTW&"); }
                else if ("jpkr".equals(category)) { query.append("with_origin_country=JP%7CKR&"); }
                else if ("western".equals(category)) { query.append("with_origin_country=US%7CGB%7CCA%7CAU%7CFR%7CDE%7CES%7CIT&"); }
                else if ("anime".equals(category)) { query.append("with_genres=16&with_origin_country=JP&"); }
                else if ("variety".equals(category)) { query.append("with_genres=10764&"); }
                else if ("documentary".equals(category)) { query.append("with_genres=99&"); }
            }
            String sortBy = q.get("sort");
            if (sortBy == null || sortBy.isEmpty()) sortBy = "popularity.desc";
            query.append("sort_by=").append(enc(sortBy)).append("&page=").append(page);
            String year = q.get("year");
            if (year != null && !year.isEmpty()) {
                if ("older".equals(year)) {
                    int cutoff = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) - 12;
                    query.append("&").append("movie".equals(mediaType) ? "primary_release_date.lte" : "first_air_date.lte").append("=").append(cutoff).append("-12-31");
                } else {
                    query.append("&").append("movie".equals(mediaType) ? "primary_release_year" : "first_air_date_year").append("=").append(enc(year));
                }
            }
            String genre = q.get("genre");
            if (genre != null && !genre.isEmpty()) query.append("&with_genres=").append(enc(genre));
            String region = q.get("region");
            if (region != null && !region.isEmpty()) query.append("&with_origin_country=").append(enc(region));
            String rating = q.get("rating");
            if (rating != null && !rating.isEmpty()) query.append("&vote_average.gte=").append(enc(rating)).append("&vote_count.gte=80");
            if ("vote_average.desc".equals(sortBy)) query.append("&vote_count.gte=200");
        }
        JsonObject resp = tmdbGet(path, query.toString());
        int outPage = resp.has("page") ? intOf(resp.get("page"), page) : page;
        int totalPages = resp.has("total_pages") ? intOf(resp.get("total_pages"), 1) : 1;
        int total = resp.has("total_results") ? intOf(resp.get("total_results"), 0) : 0;
        if (totalPages < 1) totalPages = 1;
        List<UnifiedJson> items = new ArrayList<>();
        if (resp.has("results") && resp.get("results").isJsonArray()) {
            for (JsonElement el : resp.getAsJsonArray("results")) {
                if (!el.isJsonObject()) continue;
                items.add(tmdbItem(el.getAsJsonObject(), mediaType));
            }
        }
        annotateInLibrary(items);
        out.addProperty("page", outPage);
        out.addProperty("totalPages", totalPages);
        out.addProperty("total", total);
        JsonArray arr = new JsonArray();
        for (UnifiedJson it : items) arr.add(it.toJson());
        out.add("items", arr);
        return out.toString();
    }

    private String doubanList(String mediaType, String tag, String sort, int page, JsonObject out) throws IOException {
        int start = (page - 1) * 20;
        String url = "https://movie.douban.com/j/search_subjects?type=" + enc(mediaType) + "&tag=" + enc(tag)
                + "&sort=" + enc(sort) + "&page_limit=20&page_start=" + start;
        JsonObject resp = doubanGet(url, UA_MOBILE);
        List<UnifiedJson> items = new ArrayList<>();
        if (resp.has("subjects") && resp.get("subjects").isJsonArray()) {
            for (JsonElement el : resp.getAsJsonArray("subjects")) {
                if (!el.isJsonObject()) continue;
                JsonObject s = el.getAsJsonObject();
                UnifiedJson u = new UnifiedJson();
                try {
                    u.id = Integer.parseInt(sOf(s.get("id")));
                } catch (RuntimeException ex) {
                    u.id = sOf(s.get("id")).hashCode();
                }
                u.source = "douban";
                u.mediaType = mediaType;
                u.title = sOf(s.get("title"));
                u.overview = "";
                String cover = sOf(s.get("cover"));
                u.poster = cover.isEmpty() ? "" : imgProxy(cover);
                String rate = sOf(s.get("rate"));
                try {
                    u.vote = rate.isEmpty() ? 0 : Double.parseDouble(rate);
                } catch (RuntimeException ignored) {
                }
                items.add(u);
            }
        }
        annotateInLibrary(items);
        int count = items.size();
        out.addProperty("page", page);
        out.addProperty("totalPages", count >= 20 ? page + 1 : page);
        out.addProperty("total", (page - 1) * 20 + count);
        JsonArray arr = new JsonArray();
        for (UnifiedJson it : items) arr.add(it.toJson());
        out.add("items", arr);
        return out.toString();
    }

    private JsonObject doubanGet(String url, String ua) throws IOException {
        Request req = new Request.Builder().url(url).header("User-Agent", ua)
                .header("Referer", "https://movie.douban.com/")
                .header("Accept", "application/json, text/plain, */*").build();
        try (Response resp = doubanHttp().newCall(req).execute()) {
            String text = resp.body() == null ? "" : resp.body().string();
            if (!resp.isSuccessful()) throw new IOException("豆瓣请求失败（HTTP " + resp.code() + "）");
            try {
                return JsonParser.parseString(text).getAsJsonObject();
            } catch (RuntimeException e) {
                throw new IOException("豆瓣返回格式异常（可能触发风控），请稍后重试");
            }
        } catch (IOException e) {
            if (e.getMessage() != null && e.getMessage().startsWith("豆瓣")) throw e;
            throw new IOException("豆瓣无法访问：" + e.getMessage());
        }
    }

    // ---- search ----

    String search(String query) {
        JsonObject out = new JsonObject();
        out.addProperty("q", query == null ? "" : query);
        JsonObject tmdb = new JsonObject();
        JsonObject douban = new JsonObject();
        if (query == null || query.trim().isEmpty()) {
            tmdb.add("items", new JsonArray());
            tmdb.addProperty("total", 0);
            tmdb.addProperty("error", "");
            douban.add("items", new JsonArray());
            douban.addProperty("total", 0);
            douban.addProperty("error", "");
            out.add("tmdb", tmdb);
            out.add("douban", douban);
            return out.toString();
        }
        // TMDB search
        try {
            String qs = "query=" + enc(query.trim()) + "&page=1";
            JsonObject resp = tmdbGet("/search/multi", qs);
            List<UnifiedJson> items = new ArrayList<>();
            if (resp.has("results") && resp.get("results").isJsonArray()) {
                for (JsonElement el : resp.getAsJsonArray("results")) {
                    if (!el.isJsonObject()) continue;
                    JsonObject r = el.getAsJsonObject();
                    String mt = sOf(r.get("media_type"));
                    if (!"movie".equals(mt) && !"tv".equals(mt)) continue;
                    items.add(tmdbItem(r, mt));
                }
            }
            annotateInLibrary(items);
            JsonArray arr = new JsonArray();
            for (UnifiedJson it : items) arr.add(it.toJson());
            tmdb.add("items", arr);
            tmdb.addProperty("total", resp.has("total_results") ? intOf(resp.get("total_results"), items.size()) : items.size());
            tmdb.addProperty("error", "");
        } catch (IOException e) {
            tmdb.add("items", new JsonArray());
            tmdb.addProperty("total", 0);
            tmdb.addProperty("error", e.getMessage() == null ? "TMDB 搜索失败" : e.getMessage());
        }
        // Douban suggest
        try {
            String url = "https://movie.douban.com/j/subject_suggest?q=" + enc(query.trim());
            String text = doubanGetRaw(url, UA_MOBILE);
            JsonElement el = JsonParser.parseString(text);
            List<UnifiedJson> items = new ArrayList<>();
            if (el.isJsonArray()) {
                for (JsonElement e : el.getAsJsonArray()) {
                    if (!e.isJsonObject()) continue;
                    JsonObject s = e.getAsJsonObject();
                    UnifiedJson u = new UnifiedJson();
                    String id = sOf(s.get("id"));
                    try {
                        u.id = Integer.parseInt(id);
                    } catch (RuntimeException ex) {
                        u.id = id.hashCode();
                    }
                    u.source = "douban";
                    u.mediaType = "tv".equals(sOf(s.get("type"))) ? "tv" : "movie";
                    u.title = sOf(s.get("title"));
                    u.originalTitle = sOf(s.get("sub_title"));
                    String img = sOf(s.get("img"));
                    u.poster = img.isEmpty() ? "" : imgProxy(img);
                    u.year = sOf(s.get("year"));
                    u.episodes = sOf(s.get("episode"));
                    items.add(u);
                }
            }
            annotateInLibrary(items);
            JsonArray arr = new JsonArray();
            for (UnifiedJson it : items) arr.add(it.toJson());
            douban.add("items", arr);
            douban.addProperty("total", items.size());
            douban.addProperty("error", "");
        } catch (Exception e) {
            douban.add("items", new JsonArray());
            douban.addProperty("total", 0);
            douban.addProperty("error", e.getMessage() == null ? "豆瓣搜索失败" : e.getMessage());
        }
        out.add("tmdb", tmdb);
        out.add("douban", douban);
        return out.toString();
    }

    private String doubanGetRaw(String url, String ua) throws IOException {
        Request req = new Request.Builder().url(url).header("User-Agent", ua)
                .header("Referer", "https://movie.douban.com/")
                .header("Accept", "application/json, text/plain, */*").build();
        try (Response resp = doubanHttp().newCall(req).execute()) {
            String text = resp.body() == null ? "" : resp.body().string();
            if (!resp.isSuccessful()) throw new IOException("豆瓣请求失败（HTTP " + resp.code() + "）");
            return text;
        }
    }

    // ---- detail ----

    String detail(java.util.Map<String, String> q) throws IOException {
        String source = q.getOrDefault("source", "tmdb");
        String mediaType = "tv".equals(q.get("type")) ? "tv" : "movie";
        String id = q.getOrDefault("id", "");
        if (id == null) id = "";
        if (id.trim().isEmpty()) throw new IOException("缺少 id");
        if ("douban".equals(source)) return doubanDetail(mediaType, id.trim());
        if (apiKey().isEmpty() && accessToken().isEmpty()) throw new IOException("尚未配置 TMDB API Key 或访问令牌");
        JsonObject d = tmdbGet("/" + mediaType + "/" + enc(id.trim()), "append_to_response=credits,similar");
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("source", "tmdb");
        o.addProperty("mediaType", mediaType);
        String title = sOf(d.get("title"));
        if (title.isEmpty()) title = sOf(d.get("name"));
        String orig = sOf(d.get("original_title"));
        if (orig.isEmpty()) orig = sOf(d.get("original_name"));
        o.addProperty("title", title);
        if (!orig.isEmpty()) o.addProperty("originalTitle", orig);
        o.addProperty("overview", sOf(d.get("overview")));
        String pp = sOf(d.get("poster_path"));
        String bp = sOf(d.get("backdrop_path"));
        if (!pp.isEmpty()) o.addProperty("poster", imgProxy(imageBase() + "/w500" + pp));
        if (!bp.isEmpty()) o.addProperty("backdrop", imgProxy(imageBase() + "/w780" + bp));
        String date = sOf(d.get("release_date"));
        if (date.isEmpty()) date = sOf(d.get("first_air_date"));
        if (!date.isEmpty()) o.addProperty("date", date);
        if (date.length() >= 4) o.addProperty("year", date.substring(0, 4));
        o.addProperty("vote", d.has("vote_average") && !d.get("vote_average").isJsonNull() ? d.get("vote_average").getAsDouble() : 0);
        if (d.has("vote_count")) o.addProperty("voteCount", intOf(d.get("vote_count"), 0));
        if (d.has("popularity") && !d.get("popularity").isJsonNull()) o.addProperty("popularity", d.get("popularity").getAsDouble());
        String tagline = sOf(d.get("tagline"));
        if (!tagline.isEmpty()) o.addProperty("tagline", tagline);
        if (d.has("runtime") && !d.get("runtime").isJsonNull()) o.addProperty("runtime", intOf(d.get("runtime"), 0));
        String status = sOf(d.get("status"));
        if (!status.isEmpty()) o.addProperty("status", status);
        if (d.has("genres") && d.get("genres").isJsonArray()) {
            JsonArray ga = new JsonArray();
            JsonArray gid = new JsonArray();
            for (JsonElement ge : d.getAsJsonArray("genres")) {
                if (!ge.isJsonObject()) continue;
                ga.add(sOf(ge.getAsJsonObject().get("name")));
                gid.add(intOf(ge.getAsJsonObject().get("id"), 0));
            }
            o.add("genres", ga);
            o.add("genreIds", gid);
        }
        if (d.has("production_countries") && d.get("production_countries").isJsonArray()) {
            JsonArray ca = new JsonArray();
            for (JsonElement ce : d.getAsJsonArray("production_countries")) {
                if (ce.isJsonObject()) ca.add(sOf(ce.getAsJsonObject().get("name")));
            }
            o.add("countries", ca);
        }
        String ol = sOf(d.get("original_language"));
        if (!ol.isEmpty()) o.addProperty("originalLanguage", ol);
        if (d.has("origin_country") && d.get("origin_country").isJsonArray()) {
            o.add("originCountry", d.getAsJsonArray("origin_country").deepCopy());
        }
        if (d.has("number_of_episodes") && intOf(d.get("number_of_episodes"), 0) > 0) {
            o.addProperty("episodes", intOf(d.get("number_of_episodes"), 0));
        }
        String imdb = sOf(d.get("imdb_id"));
        if (!imdb.isEmpty()) o.addProperty("imdbId", imdb);
        if (d.has("seasons") && d.get("seasons").isJsonArray()) {
            JsonArray sa = new JsonArray();
            for (JsonElement se : d.getAsJsonArray("seasons")) {
                if (!se.isJsonObject()) continue;
                JsonObject s = se.getAsJsonObject();
                int num = intOf(s.get("season_number"), 0);
                if (num == 0) continue;
                JsonObject so = new JsonObject();
                so.addProperty("number", num);
                so.addProperty("name", sOf(s.get("name")));
                so.addProperty("episodes", intOf(s.get("episode_count"), 0));
                so.addProperty("airDate", sOf(s.get("air_date")));
                String sp = sOf(s.get("poster_path"));
                if (!sp.isEmpty()) so.addProperty("poster", imgProxy(imageBase() + "/w342" + sp));
                so.addProperty("overview", sOf(s.get("overview")));
                sa.add(so);
            }
            o.add("seasons", sa);
        }
        JsonArray directors = new JsonArray();
        JsonArray cast = new JsonArray();
        if (d.has("credits") && d.get("credits").isJsonObject()) {
            JsonObject cr = d.getAsJsonObject("credits");
            if (cr.has("cast") && cr.get("cast").isJsonArray()) {
                int n = 0;
                for (JsonElement ce : cr.getAsJsonArray("cast")) {
                    if (n >= 20) break;
                    if (!ce.isJsonObject()) continue;
                    JsonObject c = ce.getAsJsonObject();
                    JsonObject co = new JsonObject();
                    co.addProperty("id", intOf(c.get("id"), 0));
                    co.addProperty("name", sOf(c.get("name")));
                    co.addProperty("character", sOf(c.get("character")));
                    String cp = sOf(c.get("profile_path"));
                    if (!cp.isEmpty()) co.addProperty("profile", imgProxy(imageBase() + "/w185" + cp));
                    cast.add(co);
                    n++;
                }
            }
            if (cr.has("crew") && cr.get("crew").isJsonArray()) {
                for (JsonElement ce : cr.getAsJsonArray("crew")) {
                    if (!ce.isJsonObject()) continue;
                    JsonObject c = ce.getAsJsonObject();
                    if ("Director".equalsIgnoreCase(sOf(c.get("job")))) directors.add(sOf(c.get("name")));
                }
            }
        }
        if (directors.size() > 0) o.add("directors", directors);
        if (cast.size() > 0) o.add("cast", cast);
        if (d.has("similar") && d.get("similar").isJsonObject() && d.getAsJsonObject("similar").has("results")) {
            List<UnifiedJson> sim = new ArrayList<>();
            for (JsonElement se : d.getAsJsonObject("similar").getAsJsonArray("results")) {
                if (!se.isJsonObject()) continue;
                sim.add(tmdbItem(se.getAsJsonObject(), mediaType));
            }
            annotateInLibrary(sim);
            JsonArray arr = new JsonArray();
            for (UnifiedJson it : sim) arr.add(it.toJson());
            o.add("similar", arr);
        }
        return o.toString();
    }

    private String doubanDetail(String mediaType, String id) throws IOException {
        String apiUrl = "https://m.douban.com/rexxar/api/v2/" + mediaType + "/" + enc(id);
        Request req = new Request.Builder().url(apiUrl).header("User-Agent", UA_MOBILE)
                .header("Referer", "https://m.douban.com/")
                .header("Accept", "application/json, text/plain, */*").build();
        JsonObject d;
        try (Response resp = doubanHttp().newCall(req).execute()) {
            String text = resp.body() == null ? "" : resp.body().string();
            if (!resp.isSuccessful()) throw new IOException("豆瓣详情加载失败（HTTP " + resp.code() + "）");
            try {
                d = JsonParser.parseString(text).getAsJsonObject();
            } catch (RuntimeException e) {
                throw new IOException("豆瓣详情返回格式异常");
            }
        } catch (IOException e) {
            if (e.getMessage() != null && e.getMessage().startsWith("豆瓣")) throw e;
            throw new IOException("豆瓣详情无法访问：" + e.getMessage());
        }
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("source", "douban");
        o.addProperty("mediaType", mediaType);
        o.addProperty("title", sOf(d.get("title")));
        String orig = sOf(d.get("original_title"));
        if (!orig.isEmpty()) o.addProperty("originalTitle", orig);
        o.addProperty("overview", sOf(d.get("intro")));
        if (d.has("pic") && d.get("pic").isJsonObject()) {
            JsonObject pic = d.getAsJsonObject("pic");
            String large = sOf(pic.get("large"));
            if (large.isEmpty()) large = sOf(pic.get("normal"));
            if (!large.isEmpty()) o.addProperty("poster", imgProxy(large));
        }
        if (d.has("cover_url") && d.get("cover_url").isJsonObject()) {
            String cu = sOf(d.getAsJsonObject("cover_url").get("large"));
            if (cu.isEmpty()) cu = sOf(d.getAsJsonObject("cover_url").get("url"));
            if (!cu.isEmpty()) o.addProperty("backdrop", imgProxy(cu));
        }
        String pub = "";
        if (d.has("pubdate") && d.get("pubdate").isJsonArray() && d.getAsJsonArray("pubdate").size() > 0) {
            pub = sOf(d.getAsJsonArray("pubdate").get(0));
        }
        if (!pub.isEmpty()) o.addProperty("date", pub);
        String year = sOf(d.get("year"));
        if (!year.isEmpty()) o.addProperty("year", year);
        if (d.has("rating") && d.get("rating").isJsonObject()) {
            JsonObject r = d.getAsJsonObject("rating");
            o.addProperty("vote", r.has("value") && !r.get("value").isJsonNull() ? r.get("value").getAsDouble() : 0);
            o.addProperty("voteCount", intOf(r.get("count"), 0));
        }
        if (d.has("genres") && d.get("genres").isJsonArray()) o.add("genres", d.getAsJsonArray("genres").deepCopy());
        if (d.has("countries") && d.get("countries").isJsonArray()) o.add("countries", d.getAsJsonArray("countries").deepCopy());
        if (d.has("directors") && d.get("directors").isJsonArray()) {
            JsonArray da = new JsonArray();
            for (JsonElement e : d.getAsJsonArray("directors")) {
                if (e.isJsonObject()) da.add(sOf(e.getAsJsonObject().get("name")));
            }
            o.add("directors", da);
        }
        if (d.has("actors") && d.get("actors").isJsonArray()) {
            JsonArray ca = new JsonArray();
            int n = 0;
            for (JsonElement e : d.getAsJsonArray("actors")) {
                if (n >= 20) break;
                if (!e.isJsonObject()) continue;
                JsonObject c = new JsonObject();
                c.addProperty("id", intOf(e.getAsJsonObject().get("id"), 0));
                c.addProperty("name", sOf(e.getAsJsonObject().get("name")));
                c.addProperty("character", "");
                ca.add(c);
                n++;
            }
            o.add("cast", ca);
        }
        if (d.has("durations") && d.get("durations").isJsonArray() && d.getAsJsonArray("durations").size() > 0) {
            String dur = sOf(d.getAsJsonArray("durations").get(0));
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\d+").matcher(dur);
            if (m.find()) {
                try {
                    o.addProperty("runtime", Integer.parseInt(m.group()));
                } catch (RuntimeException ignored) {
                }
            }
        }
        int eps = intOf(d.get("episodes_count"), 0);
        if (eps > 0) o.addProperty("episodes", eps);
        return o.toString();
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return s == null ? "" : s;
        }
    }
}
