package app.metastream.core;

import android.content.Context;
import android.content.SharedPreferences;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.util.concurrent.TimeUnit;
import okhttp3.Cookie;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Synchronous HTTP client for the MetaStream server. All calls are expected to
 * run on a background thread. Session cookies (ms_session) are persisted per
 * server host so restarting the app keeps the login.
 */
public class ApiClient {
    public static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final String PREFS = "metastream_prefs";
    private static final String K_SERVER = "server_url";
    private static final String K_LOCAL_MODE = "local_mode";
    private static final String K_TLS_INSECURE = "tls_insecure";
    private static final String K_COOKIES = "cookies_";

    public final Gson gson = new GsonBuilder().create();
    private final SharedPreferences prefs;
    private OkHttpClient http;
    private OkHttpClient imageHttp;
    private final PrefCookieJar cookieJar = new PrefCookieJar();
    private final Map<String, List<Cookie>> cookieCache = new HashMap<>();
    private String server;
    private Runnable onUnauthorized;
    private boolean localMode;
    private boolean insecureTls;
    private LocalEngine localEngine;

    public ApiClient(Context ctx, String defaultServer) {
        Context app = ctx.getApplicationContext();
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String saved = prefs.getString(K_SERVER, null);
        server = normalizeServer(saved == null || saved.trim().isEmpty() ? defaultServer : saved);
        localMode = prefs.getBoolean(K_LOCAL_MODE, false);
        insecureTls = prefs.getBoolean(K_TLS_INSECURE, false);
        buildClients();
        if (localMode) initLocalEngine(app);
    }

    /**
     * Builds the HTTP clients. When the user enables "trust self-signed HTTPS"
     * (自建服务器常用自签证书 / 私有 CA), both the API client and the image
     * client accept any certificate and hostname; otherwise the platform trust
     * store is used unchanged.
     */
    private void buildClients() {
        OkHttpClient.Builder b = new OkHttpClient.Builder()
                .cookieJar(cookieJar)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(150, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .callTimeout(0, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .followRedirects(true)
                .followSslRedirects(true);
        if (insecureTls) {
            try {
                final X509TrustManager trustAll = new X509TrustManager() {
                    @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
                    @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
                    @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                };
                SSLContext sc = SSLContext.getInstance("TLS");
                sc.init(null, new TrustManager[]{trustAll}, new SecureRandom());
                b.sslSocketFactory(sc.getSocketFactory(), trustAll);
                b.hostnameVerifier((hostname, session) -> true);
            } catch (Exception ignored) {
            }
        }
        http = b.build();
        // Coil image loads use the same cookie-aware client with short timeouts.
        imageHttp = http.newBuilder()
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .build();
    }

    /** True when HTTPS certificate / hostname verification is relaxed (self-signed servers). */
    public boolean isInsecureTls() {
        return insecureTls;
    }

    public void setInsecureTls(boolean enabled) {
        if (insecureTls == enabled) return;
        insecureTls = enabled;
        prefs.edit().putBoolean(K_TLS_INSECURE, enabled).apply();
        buildClients();
    }

    private void initLocalEngine(Context ctx) {
        if (localEngine == null && ctx != null) {
            localEngine = new LocalEngine(ctx, new CueGateway(), new Local115(ctx), new LocalStore(ctx));
            // Only seed the STRM server on first run; keep user's saved settings afterwards.
            if (localEngine.getStrmServer().isEmpty()) localEngine.configure(server, null, null, null, null, null);
            else localEngine.configure(null, null, null, null, null, null);
        }
    }

    public void setOnUnauthorized(Runnable r) {
        this.onUnauthorized = r;
    }

    public void setLocalMode(boolean enabled, Context ctx) {
        this.localMode = enabled;
        prefs.edit().putBoolean(K_LOCAL_MODE, enabled).apply();
        if (enabled) initLocalEngine(ctx);
    }

    public boolean isLocalMode() { return localMode; }

    /** True once the user has chosen server mode or local mode on first install. */
    public boolean hasModeChoice() { return prefs.contains(K_LOCAL_MODE); }

    /** True when the user has explicitly saved a server address (not just the build-time default). */
    public boolean hasSavedServer() {
        String s = prefs.getString(K_SERVER, null);
        return s != null && !s.trim().isEmpty();
    }

    public LocalEngine localEngine() { return localEngine; }

    public String getServer() {
        return server;
    }

    public String getServerHost() {
        HttpUrl u = HttpUrl.parse(server);
        return u == null ? "" : u.host();
    }

    public void setServer(String raw) {
        server = normalizeServer(raw);
        prefs.edit().putString(K_SERVER, server).apply();
        if (localMode && localEngine != null) localEngine.configure(server, null, null, null, null, null);
    }

    public static String normalizeServer(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) throw new IllegalArgumentException("请输入服务器地址");
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://" + s;
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        HttpUrl u = HttpUrl.parse(s);
        if (u == null || u.host().isEmpty()) throw new IllegalArgumentException("服务器地址格式不正确，例如 http://192.168.1.10:8080");
        return s;
    }

    public OkHttpClient okHttpClient() {
        return http;
    }

    public OkHttpClient imageHttpClient() {
        return imageHttp;
    }

    public CookieJar cookieJar() {
        return cookieJar;
    }

    /** Resolves a server-relative path into an absolute URL. */
    public String resolve(String pathOrUrl) {
        if (pathOrUrl == null) return "";
        String p = pathOrUrl.trim();
        if (p.isEmpty()) return "";
        if (p.startsWith("http://") || p.startsWith("https://")) return p;
        if (!p.startsWith("/")) p = "/" + p;
        return server + p;
    }

    public Map<String, String> cookieHeaders() {
        Map<String, String> out = new LinkedHashMap<>();
        String cookie = cookieJar.headerFor(server);
        if (!cookie.isEmpty()) out.put("Cookie", cookie);
        return out;
    }

    public static Map<String, String> map(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (kv[i] != null && kv[i + 1] != null) m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    public String call(String method, String path, Object bodyObj, Map<String, String> query) throws ApiException {
        if (localMode && localEngine != null) {
            return localEngine.handle(method, path, bodyObj, query);
        }
        HttpUrl base = HttpUrl.parse(resolve(path));
        if (base == null) throw new ApiException("服务器地址无效：" + server, 0, false, false, false);
        HttpUrl.Builder ub = base.newBuilder();
        if (query != null) {
            for (Map.Entry<String, String> e : query.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) ub.addQueryParameter(e.getKey(), e.getValue());
            }
        }
        HttpUrl url = ub.build();
        Request.Builder rb = new Request.Builder().url(url).header("Accept", "application/json").header("User-Agent", Core.USER_AGENT);
        RequestBody requestBody = null;
        if (bodyObj != null) {
            String json = bodyObj instanceof String ? (String) bodyObj : gson.toJson(bodyObj);
            requestBody = RequestBody.create(json, JSON);
        } else if ("POST".equals(method) || "PATCH".equals(method) || "PUT".equals(method)) {
            requestBody = RequestBody.create("{}", JSON);
        }
        rb.method(method, requestBody);
        try (Response resp = http.newCall(rb.build()).execute()) {
            String text = resp.body() == null ? "" : resp.body().string();
            if (resp.isSuccessful()) return text;
            throw toError(resp.code(), text);
        } catch (IOException e) {
            throw new ApiException("无法连接服务器：" + connectionError(e), 0, false, false, false);
        }
    }

    public <T> T parse(String json, Type type) throws ApiException {
        try {
            return gson.fromJson(json, type);
        } catch (RuntimeException e) {
            throw new ApiException("服务器返回格式错误：" + safeMessage(e), 500, false, false, false);
        }
    }

    public <T> T get(String path, Map<String, String> query, Type type) throws ApiException {
        return parse(call("GET", path, null, query), type);
    }

    public <T> T get(String path, Type type) throws ApiException {
        return get(path, null, type);
    }

    public <T> T post(String path, Object body, Type type) throws ApiException {
        return parse(call("POST", path, body, null), type);
    }

    public JsonObject postJson(String path, Object body) throws ApiException {
        String text = call("POST", path, body, null);
        try {
            JsonObject o = JsonParser.parseString(text).getAsJsonObject();
            return o == null ? new JsonObject() : o;
        } catch (RuntimeException e) {
            throw new ApiException("服务器返回格式错误", 500, false, false, false);
        }
    }

    public JsonObject getJson(String path, Map<String, String> query) throws ApiException {
        String text = call("GET", path, null, query);
        try {
            JsonObject o = JsonParser.parseString(text).getAsJsonObject();
            return o == null ? new JsonObject() : o;
        } catch (RuntimeException e) {
            throw new ApiException("服务器返回格式错误", 500, false, false, false);
        }
    }

    public byte[] getBytes(String pathOrUrl) throws ApiException {
        Request req = new Request.Builder().url(resolve(pathOrUrl)).header("User-Agent", Core.USER_AGENT).build();
        try (Response resp = http.newCall(req).execute()) {
            ResponseBody b = resp.body();
            if (!resp.isSuccessful()) {
                String text = b == null ? "" : b.string();
                throw toError(resp.code(), text);
            }
            return b == null ? new byte[0] : b.bytes();
        } catch (IOException e) {
            throw new ApiException("下载失败：" + connectionError(e), 0, false, false, false);
        }
    }

    public void downloadTo(String pathOrUrl, File dest) throws ApiException {
        Request req = new Request.Builder().url(resolve(pathOrUrl)).header("User-Agent", Core.USER_AGENT).build();
        try (Response resp = http.newCall(req).execute()) {
            if (!resp.isSuccessful() || resp.body() == null) {
                String text = resp.body() == null ? "" : resp.body().string();
                throw toError(resp.code(), text);
            }
            File parent = dest.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (InputStream in = resp.body().byteStream(); FileOutputStream out = new FileOutputStream(dest)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
        } catch (IOException e) {
            throw new ApiException("下载失败：" + connectionError(e), 0, false, false, false);
        }
    }

    public Models.BackgroundUploadResponse uploadBackground(File file) throws ApiException {
        if (localMode) {
            try {
                byte[] data = java.nio.file.Files.readAllBytes(file.toPath());
                if (data.length > 12 * 1024 * 1024) throw new ApiException("图片超过 12MB 限制", 400, false, false, false);
                JsonObject payload = new JsonObject();
                payload.addProperty("image", android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP));
                String text = call("POST", "/api/settings/ui/background", payload, null);
                Models.BackgroundUploadResponse out = parse(text, Models.BackgroundUploadResponse.class);
                if (out == null) throw new ApiException("上传响应为空");
                return out;
            } catch (IOException e) {
                throw new ApiException("上传失败：" + connectionError(e), 0, false, false, false);
            }
        }
        MediaType mt;
        String lower = file.getName().toLowerCase();
        if (lower.endsWith(".png")) mt = MediaType.parse("image/png");
        else if (lower.endsWith(".webp")) mt = MediaType.parse("image/webp");
        else if (lower.endsWith(".gif")) mt = MediaType.parse("image/gif");
        else mt = MediaType.parse("image/jpeg");
        MultipartBody body = new MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("file", file.getName(), RequestBody.create(file, mt)).build();
        Request req = new Request.Builder().url(resolve("/api/settings/ui/background")).header("User-Agent", Core.USER_AGENT).post(body).build();
        try (Response resp = http.newCall(req).execute()) {
            String text = resp.body() == null ? "" : resp.body().string();
            if (!resp.isSuccessful()) throw toError(resp.code(), text);
            Models.BackgroundUploadResponse out = parse(text, Models.BackgroundUploadResponse.class);
            if (out == null) throw new ApiException("上传响应为空");
            return out;
        } catch (IOException e) {
            throw new ApiException("上传失败：" + connectionError(e), 0, false, false, false);
        }
    }

    private ApiException toError(int code, String text) {
        String message = "";
        boolean authRequired = false, setupRequired = false, forbidden = false;
        try {
            if (text != null && text.trim().startsWith("{")) {
                JsonObject o = JsonParser.parseString(text).getAsJsonObject();
                if (o.has("error") && !o.get("error").isJsonNull()) message = o.get("error").getAsString();
                if (o.has("message") && !o.get("message").isJsonNull() && message.isEmpty()) message = o.get("message").getAsString();
                authRequired = o.has("authRequired") && o.get("authRequired").getAsBoolean();
                setupRequired = o.has("setupRequired") && o.get("setupRequired").getAsBoolean();
                forbidden = o.has("forbidden") && o.get("forbidden").getAsBoolean();
            }
        } catch (RuntimeException ignored) {
        }
        if (message == null || message.isEmpty()) {
            if (code == 401) message = "需要登录才能访问";
            else if (code == 403) message = "当前账号无权执行该操作";
            else if (code == 404) message = "请求的内容不存在";
            else message = "请求失败 (HTTP " + code + ")";
        }
        if (code == 401) authRequired = true;
        if (code == 403) forbidden = true;
        if (code == 401 && onUnauthorized != null) {
            try {
                onUnauthorized.run();
            } catch (RuntimeException ignored) {
            }
        }
        return new ApiException(message, code, authRequired, setupRequired, forbidden);
    }

    public static String safeMessage(Throwable t) {
        String m = t.getMessage();
        return m == null || m.isEmpty() ? t.getClass().getSimpleName() : m;
    }

    /** True when the exception chain is a TLS certificate / hostname failure. */
    public static boolean isTlsError(Throwable t) {
        int depth = 0;
        for (Throwable c = t; c != null && depth < 12; c = c.getCause() == c ? null : c.getCause(), depth++) {
            if (c instanceof SSLException || c instanceof CertificateException) return true;
            String m = c.getMessage();
            if (m == null) continue;
            String l = m.toLowerCase(java.util.Locale.ROOT);
            if (l.contains("trust anchor") || l.contains("certificate") || l.contains("hostname")
                    || l.contains("sslhandshake") || l.contains("handshake failed") || l.contains("certpath")) {
                return true;
            }
        }
        return false;
    }

    /** Human message for a network failure, with an actionable hint for self-signed HTTPS. */
    public static String connectionError(Throwable t) {
        if (isTlsError(t)) {
            return "HTTPS 证书校验失败（服务器可能使用自签名或私有 CA 证书）。请回到服务器地址页开启「信任自签名 HTTPS 证书」后重试，或为服务器配置受信任的证书。";
        }
        return safeMessage(t);
    }

    /** Cookie jar that persists cookies as plain lines in SharedPreferences. */
    private class PrefCookieJar implements CookieJar {
        @Override
        public void saveFromResponse(HttpUrl url, List<Cookie> cookies) {
            if (cookies == null || cookies.isEmpty()) return;
            synchronized (PrefCookieJar.class) {
                List<Cookie> all = new ArrayList<>(load(hostKey(url)));
                for (Cookie c : cookies) {
                    all.removeIf(old -> old.name().equals(c.name()) && old.domain().equals(c.domain()) && old.path().equals(c.path()));
                    all.add(c);
                }
                save(hostKey(url), all);
            }
        }

        @Override
        public List<Cookie> loadForRequest(HttpUrl url) {
            List<Cookie> out = new ArrayList<>();
            long now = System.currentTimeMillis();
            for (Cookie c : load(hostKey(url))) {
                if (!c.persistent() || c.expiresAt() > now) out.add(c);
            }
            return out;
        }

        private String hostKey(HttpUrl url) {
            return url.host() + "_" + url.port();
        }

        private List<Cookie> load(String host) {
            synchronized (PrefCookieJar.class) {
                List<Cookie> cached = cookieCache.get(host);
                if (cached != null) return cached;
            }
            String raw = prefs.getString(K_COOKIES + host, "");
            if (raw == null || raw.isEmpty()) return Collections.emptyList();
            List<Cookie> out = new ArrayList<>();
            for (String line : raw.split("\n")) {
                if (line.trim().isEmpty()) continue;
                String[] p = line.split("\t", -1);
                if (p.length < 6) continue;
                try {
                    Cookie.Builder b = new Cookie.Builder().name(p[0]).value(p[1]).domain(p[2]).path(p[3]);
                    long exp = Long.parseLong(p[4]);
                    if (exp > 0) b.expiresAt(exp); else b.expiresAt(Long.MAX_VALUE);
                    if ("1".equals(p[5])) b.secure();
                    if (p.length > 6 && "1".equals(p[6])) b.httpOnly();
                    out.add(b.build());
                } catch (RuntimeException ignored) {
                }
            }
            List<Cookie> snapshot = Collections.unmodifiableList(out);
            synchronized (PrefCookieJar.class) {
                cookieCache.put(host, snapshot);
            }
            return snapshot;
        }

        private void save(String host, List<Cookie> cookies) {
            StringBuilder sb = new StringBuilder();
            for (Cookie c : cookies) {
                sb.append(c.name()).append('\t').append(c.value()).append('\t').append(c.domain()).append('\t')
                        .append(c.path()).append('\t').append(c.persistent() ? c.expiresAt() : 0).append('\t')
                        .append(c.secure() ? "1" : "0").append('\t').append(c.httpOnly() ? "1" : "0").append('\n');
            }
            prefs.edit().putString(K_COOKIES + host, sb.toString()).apply();
            synchronized (PrefCookieJar.class) {
                cookieCache.put(host, Collections.unmodifiableList(new ArrayList<>(cookies)));
            }
        }

        String headerFor(String serverUrl) {
            HttpUrl u = HttpUrl.parse(serverUrl);
            if (u == null) return "";
            List<Cookie> list = loadForRequest(u);
            if (list.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            for (Cookie c : list) {
                if (sb.length() > 0) sb.append("; ");
                sb.append(c.name()).append('=').append(c.value());
            }
            return sb.toString();
        }
    }

    /** Clears all stored session cookies (used on logout). */
    public void clearCookies() {
        HttpUrl u = HttpUrl.parse(server);
        if (u == null) return;
        String hk = cookieJar.hostKey(u);
        synchronized (PrefCookieJar.class) { cookieCache.remove(hk); }
        prefs.edit().remove(K_COOKIES + hk).apply();
    }

    public void clearAllCookies() {
        synchronized (PrefCookieJar.class) { cookieCache.clear(); }
        Map<String, ?> all = prefs.getAll();
        SharedPreferences.Editor ed = prefs.edit();
        for (String k : all.keySet()) {
            if (k.startsWith(K_COOKIES)) ed.remove(k);
        }
        ed.apply();
    }

    public static Type typeOf(Class<?> cls) {
        return TypeToken.get(cls).getType();
    }
}
