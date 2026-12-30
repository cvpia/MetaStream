package app.metastream.core;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Client for the Cue cloud search/resolve protocol. Built-in primary and
 * fallback mirrors are always available; a custom HTTPS base is preferred first.
 */
public class CueGateway {
    public static final String PRIMARY = "https://cue-api.nyork.cn";
    public static final String FALLBACK = "https://cue.mukicheung.com";
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final Gson GSON = new Gson();

    public static class Item {
        public String title;
        public String name;
        public int year;
        public int resolution;
        public long size;
        public long torrent_bytes;
        public String ref;
        public String magnet;
    }

    private final OkHttpClient http;
    private volatile String customBase = "";
    private volatile String token = "";
    private volatile String[] mirrors = {PRIMARY, FALLBACK};
    private volatile int preferred = 0;

    public CueGateway() {
        this(new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .build());
    }

    public CueGateway(OkHttpClient http) {
        this.http = http;
    }

    public void configure(String baseUrl, String accessToken) {
        this.customBase = baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
        this.token = accessToken == null ? "" : accessToken.trim();
        this.preferred = 0;
    }

    public String getCustomBase() { return customBase; }
    public String getToken() { return token; }

    /** Overrides the built-in mirror list (used by offline tests); empty restores defaults. */
    public void setMirrors(String... list) {
        mirrors = list == null || list.length == 0 ? new String[]{PRIMARY, FALLBACK} : list.clone();
    }

    private List<String> bases() {
        List<String> out = new ArrayList<>();
        if (!customBase.isEmpty()) out.add(customBase);
        for (String b : mirrors) {
            if (b != null && !b.isEmpty() && !out.contains(b)) out.add(b);
        }
        return out;
    }

    private JsonObject post(String path, Map<String, String> body) throws IOException {
        List<String> bases = bases();
        int start = Math.min(Math.max(preferred, 0), bases.size() - 1);
        String payload = GSON.toJson(body);
        IOException last = null;
        for (int i = 0; i < bases.size(); i++) {
            int idx = (start + i) % bases.size();
            Request.Builder rb = new Request.Builder()
                    .url(bases.get(idx) + path)
                    .header("Accept", "application/json")
                    .header("User-Agent", Core.USER_AGENT)
                    .post(RequestBody.create(payload, JSON));
            if (!token.isEmpty()) rb.header("Authorization", "Bearer " + token);
            try (Response resp = http.newCall(rb.build()).execute()) {
                int code = resp.code();
                String text = resp.body() == null ? "" : resp.body().string();
                if (code == 200) {
                    JsonObject o = JsonParser.parseString(text).getAsJsonObject();
                    preferred = idx;
                    return o;
                }
                String msg = errorMessage(code, text);
                if (code == 400 || code == 401 || code == 410 || code == 422) {
                    throw new IOException(msg);
                }
                last = new IOException(msg);
            } catch (IOException e) {
                if (e.getMessage() != null && e.getMessage().startsWith("网关")) throw e;
                last = e;
            }
        }
        throw last == null ? new IOException("云端网关暂不可用") : last;
    }

    private static String errorMessage(int code, String text) {
        switch (code) {
            case 400: return "网关搜索关键词包含不支持的字符，请换个词试试";
            case 401: return "网关授权已失效，请更新访问令牌";
            case 410: return "资源已过期，请重新搜索后再试";
            case 422: return "结果过多，请缩小搜索关键词";
            case 429: return "请求过于频繁，请稍后再试";
            default: return "云端网关暂不可用（HTTP " + code + "）";
        }
    }

    public List<Item> search(String query) throws IOException {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) throw new IOException("缺少搜索关键词");
        Map<String, String> body = new LinkedHashMap<>();
        body.put("query", q);
        JsonObject obj = post("/v1/search", body);
        JsonArray items = obj.has("items") && obj.get("items").isJsonArray() ? obj.getAsJsonArray("items") : null;
        List<Item> out = new ArrayList<>();
        if (items == null) return out;
        for (int i = 0; i < items.size() && out.size() < 5000; i++) {
            JsonObject e = items.get(i).getAsJsonObject();
            Item item = GSON.fromJson(e, Item.class);
            if (item != null && item.title != null) out.add(item);
        }
        return out;
    }

    public String resolve(String ref) throws IOException {
        String r = ref == null ? "" : ref.trim();
        if (r.isEmpty() || r.length() > 8192) throw new IOException("网关资源标识无效");
        Map<String, String> body = new LinkedHashMap<>();
        body.put("ref", r);
        JsonObject obj = post("/v1/resolve", body);
        String mag = obj.has("magnet") && !obj.get("magnet").isJsonNull() ? obj.get("magnet").getAsString() : "";
        String lower = mag.trim().toLowerCase();
        if (!lower.startsWith("magnet:?") || !lower.contains("xt=urn:btih:")) {
            throw new IOException("网关未返回有效的磁力链接");
        }
        return mag.trim();
    }
}
