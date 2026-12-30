package app.metastream.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * PanSou 115 share search client (mirrors internal/pansou). Used by local-only
 * mode on Android / TV; the Go server has its own implementation.
 */
public class PansouClient {
    public static final String DEFAULT_BASE_URL = "https://so.252035.xyz";
    public static final int MAX_ITEMS = 300;
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    public static class Item {
        public String url = "";
        public String password = "";
        public String note = "";
        public String source = "";
    }

    private final String base;
    private final String token;
    private final OkHttpClient http;

    public PansouClient(String baseUrl, String token) {
        this(baseUrl, token, null);
    }

    public PansouClient(String baseUrl, String token, OkHttpClient http) {
        this.base = normalizeBase(baseUrl);
        this.token = token == null ? "" : token.trim();
        this.http = http != null ? http : new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .build();
    }

    public static String normalizeBase(String raw) {
        String s = raw == null ? "" : raw.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        if (!s.isEmpty() && !s.startsWith("http://") && !s.startsWith("https://")) return "";
        return s;
    }

    /** Explicit disable wins; user address overrides; empty falls back to the built-in instance. */
    public static String effectiveBase(String configured, boolean disabled) {
        if (disabled) return "";
        String b = normalizeBase(configured);
        return b.isEmpty() ? DEFAULT_BASE_URL : b;
    }

    public boolean enabled() { return !base.isEmpty(); }
    public String baseUrl() { return base; }

    private Request.Builder req(String path) {
        Request.Builder rb = new Request.Builder().url(base + path)
                .header("Accept", "application/json")
                .header("User-Agent", Core.USER_AGENT);
        if (!token.isEmpty()) rb.header("Authorization", "Bearer " + token);
        return rb;
    }

    private String read(Response resp, long limit) throws IOException {
        ResponseBody body = resp.body();
        if (body == null) return "";
        byte[] bytes = body.bytes();
        if (bytes.length > limit) throw new IOException("PanSou 响应超过大小限制");
        if (resp.code() == 401 || resp.code() == 403) throw new IOException("PanSou 授权失败，请检查访问令牌");
        if (resp.code() == 429) throw new IOException("PanSou 请求过于频繁，请稍后再试");
        if (!resp.isSuccessful()) throw new IOException("PanSou 暂不可用（HTTP " + resp.code() + "）");
        return new String(bytes, "UTF-8");
    }

    /** Health check; falls back to a tiny /api/search probe when /api/health is unavailable. */
    public void health() throws IOException {
        if (!enabled()) throw new IOException("PanSou 已禁用或未配置服务地址");
        boolean unsupported = false;
        try (Response resp = http.newCall(req("/api/health").get().build()).execute()) {
            if (resp.code() == 404) {
                unsupported = true;
            } else {
                String text = read(resp, 1 << 20);
                try {
                    JsonObject o = JsonParser.parseString(text).getAsJsonObject();
                    String st = str(o, "status");
                    if (!st.isEmpty() && !"ok".equals(st)) throw new IOException("PanSou 健康检查未通过");
                    return;
                } catch (RuntimeException e) {
                    unsupported = true;
                }
            }
        }
        if (!unsupported) return;
        JsonObject body = new JsonObject();
        body.addProperty("kw", "测试");
        body.addProperty("res", "merge");
        JsonArray types = new JsonArray();
        types.add("115");
        body.add("cloud_types", types);
        try (Response resp = http.newCall(req("/api/search").post(RequestBody.create(body.toString(), JSON)).build()).execute()) {
            String text = read(resp, 16 << 20);
            JsonObject o;
            try {
                o = JsonParser.parseString(text).getAsJsonObject();
            } catch (RuntimeException e) {
                throw new IOException("PanSou 响应格式异常");
            }
            int code = intVal(o, "code");
            if (code != 0) {
                String msg = str(o, "message").trim();
                throw new IOException(msg.isEmpty() ? "PanSou 健康检查未通过" : "PanSou 健康检查未通过：" + msg);
            }
        }
    }

    /** Queries PanSou for 115 share links only. Disabled client returns an empty list. */
    public List<Item> search115(String keyword) throws IOException {
        if (!enabled()) return new ArrayList<>();
        String kw = keyword == null ? "" : keyword.trim();
        if (kw.isEmpty()) throw new IOException("缺少搜索关键词");
        JsonObject body = new JsonObject();
        body.addProperty("kw", kw);
        body.addProperty("res", "merge");
        JsonArray types = new JsonArray();
        types.add("115");
        body.add("cloud_types", types);
        String text;
        try (Response resp = http.newCall(req("/api/search").post(RequestBody.create(body.toString(), JSON)).build()).execute()) {
            text = read(resp, 16 << 20);
        }
        JsonObject root;
        try {
            root = JsonParser.parseString(text).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("PanSou 响应格式异常");
        }
        JsonObject out = root;
        if (root.has("data") && root.get("data").isJsonObject()) out = root.getAsJsonObject("data");

        Map<String, Item> seen = new LinkedHashMap<>();
        JsonObject merged = obj(out, "merged_by_type");
        JsonArray arr115 = merged != null && merged.has("115") && merged.get("115").isJsonArray()
                ? merged.getAsJsonArray("115") : null;
        if (arr115 != null) {
            for (JsonElement el : arr115) {
                if (!el.isJsonObject()) continue;
                JsonObject lk = el.getAsJsonObject();
                addItem(seen, str(lk, "url"), str(lk, "password"), str(lk, "note"), str(lk, "source"));
            }
        }
        if (seen.isEmpty() && out.has("results") && out.get("results").isJsonArray()) {
            for (JsonElement rEl : out.getAsJsonArray("results")) {
                if (!rEl.isJsonObject()) continue;
                JsonObject r = rEl.getAsJsonObject();
                JsonArray links = r.has("links") && r.get("links").isJsonArray() ? r.getAsJsonArray("links") : null;
                if (links == null) continue;
                for (JsonElement lEl : links) {
                    if (!lEl.isJsonObject()) continue;
                    JsonObject lk = lEl.getAsJsonObject();
                    if (!"115".equalsIgnoreCase(str(lk, "type").trim())) continue;
                    String note = str(lk, "work_title");
                    if (note.isEmpty()) note = str(r, "title");
                    if (note.isEmpty()) note = str(r, "content");
                    addItem(seen, str(lk, "url"), str(lk, "password"), note, "tg:" + str(r, "channel"));
                }
            }
        }
        List<Item> items = new ArrayList<>(seen.values());
        if (items.size() > MAX_ITEMS) return new ArrayList<>(items.subList(0, MAX_ITEMS));
        return items;
    }

    private static void addItem(Map<String, Item> seen, String url, String pwd, String note, String source) {
        String u = url == null ? "" : url.trim();
        if (!is115Link(u) || seen.containsKey(u)) return;
        String p = pwd == null ? "" : pwd.trim();
        if (p.isEmpty()) p = passwordFromUrl(u);
        Item it = new Item();
        it.url = u;
        it.password = p;
        it.note = note == null ? "" : note.trim();
        it.source = source == null ? "" : source.trim();
        seen.put(u, it);
    }

    public static boolean is115Link(String raw) {
        if (raw == null || raw.isEmpty()) return false;
        try {
            URI u = URI.create(raw.trim());
            String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) return false;
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
            boolean okHost = "115.com".equals(host) || "www.115.com".equals(host) || "115cdn.com".equals(host)
                    || host.endsWith(".115cdn.com") || "anxia.com".equals(host);
            if (!okHost) return false;
            String path = u.getPath() == null ? "" : u.getPath();
            return path.contains("/s/");
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static String passwordFromUrl(String raw) {
        try {
            URI u = URI.create(raw.trim());
            String q = u.getRawQuery();
            if (q == null || q.isEmpty()) return "";
            for (String part : q.split("&")) {
                int i = part.indexOf('=');
                if (i <= 0) continue;
                String k = part.substring(0, i).toLowerCase(Locale.ROOT);
                if ("password".equals(k) || "pwd".equals(k) || "pass".equals(k) || "code".equals(k)) {
                    String v = part.substring(i + 1);
                    try {
                        v = URLDecoder.decode(v, "UTF-8");
                    } catch (UnsupportedEncodingException ignored) {
                    }
                    v = v.trim();
                    if (!v.isEmpty()) return v;
                }
            }
        } catch (RuntimeException ignored) {
        }
        return "";
    }

    /** Extracts share_code + receive_code from a 115 share link (mirrors pan115.ParseShareLink). */
    public static String[] parseShareLink(String link, String code) {
        String l = link == null ? "" : link.trim();
        String pwd = code == null ? "" : code.trim();
        String shareCode = "";
        int i = l.indexOf("/s/");
        if (i >= 0) {
            String rest = l.substring(i + 3);
            int end = rest.length();
            for (int j = 0; j < rest.length(); j++) {
                char ch = rest.charAt(j);
                boolean alnum = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9');
                if (!alnum) { end = j; break; }
            }
            shareCode = rest.substring(0, end);
        }
        if (shareCode.isEmpty()) {
            String trimmed = l.trim();
            if (!trimmed.isEmpty()) shareCode = trimmed.split("\\s+")[0];
        }
        if (pwd.isEmpty()) {
            pwd = passwordFromUrl(l);
            if (pwd.isEmpty()) {
                int pi = l.indexOf("密码");
                if (pi >= 0) {
                    String s = l.substring(pi + 2).trim();
                    if (s.length() > 4) s = s.substring(0, 4);
                    pwd = s;
                }
            }
        }
        int dash = shareCode.indexOf('-');
        if (dash > 0 && dash < shareCode.length() - 1 && pwd.isEmpty()) {
            pwd = shareCode.substring(dash + 1);
            shareCode = shareCode.substring(0, dash);
        }
        return new String[]{shareCode, pwd};
    }

    public static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return s == null ? "" : s;
        }
    }

    private static JsonObject obj(JsonObject o, String key) {
        return o != null && o.has(key) && o.get(key).isJsonObject() ? o.getAsJsonObject(key) : null;
    }

    private static String str(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return "";
        try { return o.get(key).getAsString(); } catch (RuntimeException e) { return ""; }
    }

    private static int intVal(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return 0;
        try { return o.get(key).getAsInt(); } catch (RuntimeException e) { return 0; }
    }
}
