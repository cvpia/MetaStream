package app.metastream.core;

import android.content.Context;
import android.content.SharedPreferences;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import okhttp3.FormBody;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Direct 115 cloud adapter used in local-only mode (no MetaStream server). */
public class Local115 {
    private static final String PREFS = "metastream_local115";
    private static final String K_COOKIE = "cookie";
    private static final String K_ACCOUNT = "account";
    private static final String K_UID = "uid";
    private static final String UA = Core.USER_AGENT;
    /** 115 的扫码 token / 状态 / 换票接口对 UA 敏感：与 Go 服务端保持一致（桌面 Chrome），下载直链仍用 UA。 */
    private static final String QR_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final Gson GSON = new Gson();
    private static final String[] QR_APPS = {"alipaymini", "wechatmini", "tv", "qandroid", "web", "115ios", "115android"};

    public static class QrSession {
        public String uid;
        public int time;
        public String sign;
        public String app;
        /** 连续的状态查询失败次数：手机网络/风控导致一直“等待扫码”时，用它把真实原因暴露出来。 */
        public int failCount;
    }

    /** 诊断日志出口（LocalEngine 接到日志中心）；只写状态与错误码，绝不写 Cookie 值。 */
    public interface LogSink {
        void log(String level, String message);
    }

    public static class FileEntry {
        public String name;
        public String cid;
        public String fid;
        public String pickCode;
        public long size;
        public boolean isDir;
    }

    public static class OfflineTask {
        public String infoHash = "";
        public String name = "";
        public int status;
        public double percentDone;
        public long size;
        public String statusText = "";
        public String displayStatus = "";
        public String fileId = "";
        /** wp_path_id：任务保存目录的 cid。 */
        public String cid = "";

        /** 与 Go 服务端 Done() 判定保持一致。 */
        public boolean done() {
            if ("finished".equalsIgnoreCase(displayStatus) || "下载成功".equals(statusText)) return true;
            if (status == 2) return true;
            if (status >= 10 && status <= 11) return true;
            return status != -1 && percentDone >= 100;
        }

        public boolean failed() {
            return status == -1 || "failed".equalsIgnoreCase(displayStatus);
        }
    }

    /** A video file found under a folder, with its path relative to that folder. */
    public static class Located {
        public FileEntry entry;
        public String relPath = "";
    }

    private final SharedPreferences prefs;
    private final OkHttpClient http;
    private final Map<String, String> cidCache = new LinkedHashMap<>();
    private String signCache = "";
    private int signTs;
    private long signAt;
    private String webapiBase = "https://webapi.115.com";
    private String navBase = "https://my.115.com";
    private String vipBase = "https://vip.115.com";
    private String qrApiBase = "https://qrcodeapi.115.com";
    private String passportApiBase = "https://passportapi.115.com";
    private volatile LogSink logSink;

    public void setLogSink(LogSink sink) {
        this.logSink = sink;
    }

    private void dbg(String message) {
        LogSink s = logSink;
        if (s == null) return;
        try {
            s.log("INFO", message);
        } catch (RuntimeException ignored) {
        }
    }

    private void warn(String message) {
        LogSink s = logSink;
        if (s == null) return;
        try {
            s.log("ERROR", message);
        } catch (RuntimeException ignored) {
        }
    }

    /** Test seam: redirect 115 QR login calls to a local mock server. */
    public void setQrBase(String qrBase, String passportBase) {
        String q = qrBase == null ? "" : qrBase.trim();
        String p = passportBase == null ? "" : passportBase.trim();
        while (q.endsWith("/")) q = q.substring(0, q.length() - 1);
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        if (!q.isEmpty()) qrApiBase = q;
        if (!p.isEmpty()) passportApiBase = p;
    }

    /** Test seam: redirect 115 file/share webapi calls to a local mock server. */
    public void setWebapiBase(String base) {
        String b = base == null ? "" : base.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        if (!b.isEmpty()) webapiBase = b;
    }

    /** Test seam: redirect the account profile / VIP endpoints to a local mock server. */
    public void setAccountBase(String nav, String vip) {
        String n = nav == null ? "" : nav.trim();
        String v = vip == null ? "" : vip.trim();
        while (n.endsWith("/")) n = n.substring(0, n.length() - 1);
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        if (!n.isEmpty()) navBase = n;
        if (!v.isEmpty()) vipBase = v;
    }

    public Local115(Context ctx) {
        this(ctx.getApplicationContext(), new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .build());
    }

    public Local115(Context ctx, OkHttpClient http) {
        this.prefs = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.http = http;
        cidCache.put("/", "0");
    }

    public boolean isLoggedIn() {
        return !getCookie().isEmpty();
    }

    public String getCookie() {
        String c = prefs.getString(K_COOKIE, "");
        return c == null ? "" : c.trim();
    }

    public String getAccount() {
        String a = prefs.getString(K_ACCOUNT, "");
        return a == null || a.isEmpty() ? "我的 115" : a;
    }

    /** Stores the display name only (never the cookie) so the UI can show it without a network call. */
    public void rememberAccount(String name) {
        String a = name == null ? "" : name.trim();
        if (a.isEmpty()) return;
        prefs.edit().putString(K_ACCOUNT, a).apply();
    }

    private String getUid() {
        String u = prefs.getString(K_UID, "");
        if (u != null && !u.isEmpty()) return u;
        String cookie = getCookie();
        int i = cookie.indexOf("UID=");
        if (i < 0) return "";
        String val = cookie.substring(i + 4).split(";", 2)[0].trim();
        return val.split("_", 2)[0];
    }

    public void logout() {
        prefs.edit().remove(K_COOKIE).remove(K_ACCOUNT).remove(K_UID).apply();
        synchronized (cidCache) { cidCache.clear(); cidCache.put("/", "0"); }
        signCache = "";
    }

    /** Stores a manually pasted 115 Cookie (UID=... style). */
    public void setCookie(String cookie) {
        String c = cookie == null ? "" : cookie.trim();
        if (c.isEmpty()) {
            logout();
            return;
        }
        prefs.edit().putString(K_COOKIE, c).apply();
        synchronized (cidCache) { cidCache.clear(); cidCache.put("/", "0"); }
        signCache = "";
        String uid = "";
        int i = c.indexOf("UID=");
        if (i >= 0) uid = c.substring(i + 4).split(";", 2)[0].trim().split("_", 2)[0];
        if (!uid.isEmpty()) prefs.edit().putString(K_UID, uid).apply();
    }

    private Request.Builder req(String url) {
        Request.Builder rb = new Request.Builder().url(url)
                .header("User-Agent", UA)
                .header("Accept", "application/json, text/plain, */*")
                .header("Referer", "https://115.com/");
        String cookie = getCookie();
        if (!cookie.isEmpty()) rb.header("Cookie", cookie);
        return rb;
    }

    private JsonObject json(Request request) throws IOException {
        try (Response resp = http.newCall(request).execute()) {
            ResponseBody b = resp.body();
            String text = b == null ? "" : b.string();
            if (!resp.isSuccessful()) throw new IOException("115 请求失败（HTTP " + resp.code() + "）");
            if (!text.trim().startsWith("{")) {
                if (text.contains("passport.115.com") || text.contains("登录")) throw new IOException("115 登录态已过期，请重新扫码");
                throw new IOException("115 返回格式异常");
            }
            JsonObject o = JsonParser.parseString(text).getAsJsonObject();
            if (o.has("state") && o.get("state").isJsonPrimitive() && !o.get("state").getAsBoolean()) {
                int code = errCode(o);
                if (code == 99 || code == 990001 || code == 990002 || code == 990009) {
                    throw new IOException("115 登录态已过期，请重新扫码");
                }
            }
            return o;
        }
    }

    private static int errCode(JsonObject o) {
        for (String k : new String[]{"errcode", "errno", "errNo", "code"}) {
            if (o.has(k) && !o.get(k).isJsonNull()) {
                try { return Integer.parseInt(o.get(k).getAsString()); } catch (RuntimeException ignored) {}
            }
        }
        return 0;
    }

    // ---- QR login ----

    private Request.Builder qrReq(String url) {
        return new Request.Builder().url(url)
                .header("User-Agent", QR_UA)
                .header("Accept", "application/json, text/plain, */*")
                .header("Referer", "https://115.com/");
    }

    public QrSession qrStart(String app) throws IOException {
        String a = normalizeApp(app);
        // 115 的二维码 token 必须走 web 渠道（通用扫码码），所选渠道只用于扫码确认后的换票。
        // 用 wechatmini / alipaymini 拿 token 时，115 App 扫码会提示「参数错误」。
        JsonObject o = json(qrReq(qrApiBase + "/api/1.0/web/1.0/token/").get().build());
        JsonObject data = o.has("data") && o.get("data").isJsonObject() ? o.getAsJsonObject("data") : new JsonObject();
        String uid = strField(data, "uid");
        if (uid.isEmpty()) throw new IOException("无法获取 115 登录二维码，请稍后重试");
        QrSession s = new QrSession();
        s.uid = uid;
        s.time = data.has("time") ? data.get("time").getAsInt() : (int) (System.currentTimeMillis() / 1000);
        s.sign = strField(data, "sign");
        s.app = a;
        return s;
    }

    public byte[] qrImage(QrSession s) throws IOException {
        try (Response resp = http.newCall(
                qrReq(qrApiBase + "/api/1.0/web/1.0/qrcode?uid=" + s.uid).get().build()).execute()) {
            ResponseBody b = resp.body();
            if (!resp.isSuccessful()) throw new IOException("二维码图片加载失败（HTTP " + resp.code() + "）");
            byte[] png = b == null ? new byte[0] : b.bytes();
            if (png.length < 4 || png[0] != (byte) 0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G') {
                throw new IOException("二维码图片加载失败");
            }
            return png;
        }
    }

    /** Returns waiting | scanned | confirmed | expired | cancelled. */
    public String qrPoll(QrSession s) throws IOException {
        String url = qrApiBase + "/get/status/?uid=" + s.uid
                + "&time=" + s.time + "&sign=" + s.sign + "&_=" + System.currentTimeMillis();
        JsonObject o = null;
        String directCookie = "";
        String directAccount = "";
        String bad = "";
        // /get/status/ 是长轮询（约 30 秒才返回），读取超时必须大于 30 秒，否则每次都超时重连。
        OkHttpClient pollHttp = http.newBuilder().readTimeout(45, TimeUnit.SECONDS).build();
        try (Response resp = pollHttp.newCall(qrReq(url).build()).execute()) {
            ResponseBody b = resp.body();
            String text = b == null ? "" : b.string();
            if (!resp.isSuccessful()) {
                bad = "HTTP " + resp.code();
            } else {
                String t = text.trim();
                if (!t.startsWith("{")) {
                    bad = "返回非 JSON（可能被风控或网络被劫持）";
                } else {
                    o = JsonParser.parseString(t).getAsJsonObject();
                    // 有些返回会直接在状态响应里携带凭证（data.cookie / Set-Cookie）；有就立刻保存。
                    JsonObject creds = new JsonObject();
                    JsonObject d0 = o.has("data") && o.get("data").isJsonObject()
                            ? o.getAsJsonObject("data") : new JsonObject();
                    addCreds(creds, d0);
                    addCreds(creds, o);
                    mergeSetCookies(creds, resp);
                    directCookie = cookieString(creds);
                    if (!directCookie.isEmpty()) {
                        directAccount = firstStr(d0, "user_name", "userName", "nickname", "nick_name", "uname");
                        if (directAccount.isEmpty()) directAccount = firstStr(o, "user_name", "userName");
                    }
                }
            }
        } catch (IOException e) {
            bad = e.getMessage() == null || e.getMessage().isEmpty() ? "网络异常" : e.getMessage();
        } catch (RuntimeException e) {
            bad = "返回内容解析失败";
        }
        if (o == null) {
            // 之前这里一律静默返回“等待扫码”，手机上若被风控/劫持会永远停在等待且看不出原因。
            s.failCount++;
            warn("115 状态查询失败（第 " + s.failCount + " 次）：" + bad);
            if (s.failCount >= 3) {
                s.failCount = 0;
                throw new IOException("115 状态查询失败：" + bad + "（请检查网络后重新获取二维码）");
            }
            return "waiting";
        }
        s.failCount = 0;
        if (!directCookie.isEmpty()) {
            persistCookie(directCookie, directAccount.isEmpty() ? getAccount() : directAccount);
            dbg("115 状态接口直接返回凭证，已保存 Cookie（长度 " + getCookie().length() + "）");
            return "confirmed";
        }
        JsonObject data = o.has("data") && o.get("data").isJsonObject() ? o.getAsJsonObject("data") : new JsonObject();
        // 115 有时把 status 放在顶层，有时放在 data 里；数字/字符串两种都可能出现。
        int status = intField(o, "status");
        if (status == 0) status = intField(data, "status");
        if (status == 0) {
            // state=false 且带错误码（如风控/会话失效）时直接报错，不要一直显示等待扫码。
            if (o.has("state") && !o.get("state").isJsonNull() && !truthy(o.get("state"))) {
                String em = firstStr(o, "error", "message", "msg", "error_msg");
                int code = errCode(o);
                if (code != 0 || !em.isEmpty()) {
                    throw new IOException("115 二维码状态查询失败" + (code != 0 ? "（错误码 " + code + "）" : "")
                            + (em.isEmpty() ? "" : "：" + em));
                }
            }
            return "waiting";
        }
        if (status == 1) {
            dbg("115 二维码已扫码，等待手机确认");
            return "scanned";
        }
        if (status == -1) return "expired";
        if (status == -2) return "cancelled";
        if (status != 2) return "waiting";
        // 已确认：优先按用户所选渠道换票，失败再回退 web（与 Go 服务端顺序一致）。
        dbg("115 二维码已确认，开始换票（渠道 " + (s.app == null || s.app.trim().isEmpty() ? "wechatmini" : s.app) + "）");
        String first = (s.app == null || s.app.trim().isEmpty()) ? "wechatmini" : s.app.trim();
        String[] apps = "web".equals(first) ? new String[]{"web"} : new String[]{first, "web"};
        String lastMsg = "";
        for (String a : apps) {
            try {
                String[] r = loginQr(a, s.uid);
                String cookie = r[0];
                String account = r[1] == null || r[1].isEmpty() ? getAccount() : r[1];
                persistCookie(cookie, account);
                dbg("115 换票成功并已保存 Cookie（渠道 " + a + "，长度 " + getCookie().length() + "）");
                return "confirmed";
            } catch (IOException e) {
                lastMsg = e.getMessage() == null ? "" : e.getMessage();
                warn("115 换票失败（渠道 " + a + "）：" + lastMsg);
            }
        }
        throw new IOException(lastMsg.isEmpty() ? "115 登录确认未通过，请刷新二维码重试" : lastMsg);
    }

    /** Saves UID/CID/SEID/KID cookie synchronously so it survives an immediate process kill. */
    private void persistCookie(String cookie, String account) throws IOException {
        String uid = "";
        int ui = cookie.indexOf("UID=");
        if (ui >= 0) uid = cookie.substring(ui + 4).split(";", 2)[0].trim().split("_", 2)[0];
        String acc = account == null || account.trim().isEmpty() ? "我的 115" : account.trim();
        boolean saved = prefs.edit().putString(K_COOKIE, cookie).putString(K_ACCOUNT, acc)
                .putString(K_UID, uid).commit();
        if (!saved || getCookie().isEmpty()) throw new IOException("115 Cookie 保存失败，请重试");
    }

    /** Exchanges a scanned uid for a cookie bound to the given app channel. */
    private String[] loginQr(String app, String uid) throws IOException {
        java.util.List<String> apps = new java.util.ArrayList<>();
        if (app != null && !app.trim().isEmpty()) apps.add(app.trim());
        // 注意：调用方 qrPoll 已经负责「所选渠道 → web」的回退，这里不再追加 web，
        // 否则一次确认会连发 6 次换票请求，而 115 的换票 token 是一次性的，多余请求只会触发风控。
        IOException last = null;
        for (String a : apps) {
            // 与 Go 服务端一致：先 qrcodeapi（form 只有 account），再 passportapi（form 带 app）。
            String[] urls = {
                    qrApiBase + "/app/1.0/" + a + "/1.0/login/qrcode/",
                    passportApiBase + "/app/1.0/" + a + "/1.0/login/qrcode/"
            };
            for (int i = 0; i < urls.length; i++) {
                String ep = i == 0 ? "qrcodeapi" : "passportapi";
                FormBody.Builder fb = new FormBody.Builder().add("account", uid);
                if (i == 1) fb.add("app", a);
                Request lr = qrReq(urls[i]).header("Origin", "https://115.com").post(fb.build()).build();
                try (Response resp = http.newCall(lr).execute()) {
                    ResponseBody body = resp.body();
                    String text = body == null ? "" : body.string();
                    String trimmed = text.trim();
                    if (!resp.isSuccessful()) {
                        warn("115 换票 " + a + " / " + ep + " → HTTP " + resp.code());
                        last = new IOException("115 登录确认失败（" + a + "，HTTP " + resp.code() + "）");
                        continue;
                    }
                    if (!trimmed.startsWith("{")) {
                        warn("115 换票 " + a + " / " + ep + " → 返回非 JSON（可能触发风控）");
                        last = new IOException("115 登录确认返回异常（" + a + "，可能触发风控）");
                        continue;
                    }
                    JsonObject o = JsonParser.parseString(trimmed).getAsJsonObject();
                    // state 可能是 true/false，也可能是 1/0 或 "1"/"0"（Gson 的 getAsBoolean 对数字 1 会返回 false）。
                    boolean stateOk = !o.has("state") || o.get("state").isJsonNull() || truthy(o.get("state"));
                    if (!stateOk) {
                        int code = errCode(o);
                        String em = firstStr(o, "message", "msg", "error", "error_msg");
                        warn("115 换票 " + a + " / " + ep + " → 未通过（错误码 " + code + "）：" + em);
                        last = new IOException("115 登录确认未通过（" + a + "）"
                                + (code != 0 ? "（错误码 " + code + "）" : "")
                                + (em.isEmpty() ? "" : "：" + em));
                        continue;
                    }
                    JsonObject d = o.has("data") && o.get("data").isJsonObject()
                            ? o.getAsJsonObject("data") : new JsonObject();
                    JsonObject creds = new JsonObject();
                    addCreds(creds, d);
                    addCreds(creds, o);
                    mergeSetCookies(creds, resp);
                    String cookie = cookieString(creds);
                    if (cookie.isEmpty()) {
                        warn("115 换票 " + a + " / " + ep + " → 成功但未返回完整凭证（缺少 UID/CID/SEID）");
                        last = new IOException("115 登录成功但未返回完整凭证（" + a + "，缺少 UID/CID/SEID）");
                        continue;
                    }
                    String account = firstStr(d, "user_name", "userName", "nickname", "nick_name", "uname");
                    if (account.isEmpty()) account = firstStr(o, "user_name", "userName");
                    dbg("115 换票 " + a + " / " + ep + " → 成功，凭证长度 " + cookie.length());
                    return new String[]{cookie, account};
                } catch (IOException e) {
                    warn("115 换票 " + a + " / " + ep + " → 网络异常：" + (e.getMessage() == null ? "" : e.getMessage()));
                    last = e;
                } catch (RuntimeException e) {
                    warn("115 换票 " + a + " / " + ep + " → 返回解析失败");
                    last = new IOException("115 登录确认返回异常（" + a + "）");
                }
            }
        }
        throw last == null ? new IOException("115 登录确认未通过，请刷新二维码重试") : last;
    }

    /** Merges credential fields stored directly on a JSON object (data or top level). */
    private static void addCreds(JsonObject creds, JsonObject src) {
        if (src == null) return;
        JsonElement ce = src.has("cookie") ? src.get("cookie")
                : (src.has("cookies") ? src.get("cookies") : null);
        if (ce != null && !ce.isJsonNull()) {
            if (ce.isJsonObject()) mergeCookies(creds, ce.getAsJsonObject());
            else if (ce.isJsonPrimitive()) mergeCookieText(creds, ce.getAsString());
        }
        mergeCredFields(creds, src);
    }

    /** Builds the "UID=..; CID=..; SEID=..[; KID=..]" cookie, or "" when incomplete. */
    private static String cookieString(JsonObject creds) {
        String cu = cookieVal(creds, "UID");
        String cc = cookieVal(creds, "CID");
        String cs = cookieVal(creds, "SEID");
        String ck = cookieVal(creds, "KID");
        if (cu.isEmpty() || cc.isEmpty() || cs.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        sb.append("UID=").append(cu).append("; CID=").append(cc).append("; SEID=").append(cs);
        if (!ck.isEmpty()) sb.append("; KID=").append(ck);
        return sb.toString();
    }

    private static void mergeCookies(JsonObject dst, JsonObject src) {
        if (src == null) return;
        for (Map.Entry<String, JsonElement> e : src.entrySet()) {
            String name = e.getKey();
            if (!isCredKey(name)) continue;
            JsonElement v = e.getValue();
            if (v == null || v.isJsonNull() || !v.isJsonPrimitive()) continue;
            try {
                String val = v.getAsString().trim();
                if (!val.isEmpty() && cookieVal(dst, name).isEmpty()) dst.addProperty(name.toUpperCase(java.util.Locale.ROOT), val);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static void mergeCookieText(JsonObject dst, String raw) {
        if (raw == null) return;
        String s = raw.trim();
        if (s.isEmpty()) return;
        if (s.startsWith("{")) {
            try {
                JsonElement el = JsonParser.parseString(s);
                if (el.isJsonObject()) mergeCookies(dst, el.getAsJsonObject());
            } catch (RuntimeException ignored) {
            }
            return;
        }
        // "UID=...; CID=...; SEID=..." or urlencoded form "UID=...&CID=..."
        for (String part : s.split("[;&]")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String name = part.substring(0, eq).trim();
            if (!isCredKey(name)) continue;
            String val = part.substring(eq + 1).trim();
            if (val.length() >= 2 && val.startsWith("\"") && val.endsWith("\"")) val = val.substring(1, val.length() - 1);
            if (!val.isEmpty() && cookieVal(dst, name).isEmpty()) dst.addProperty(name.toUpperCase(java.util.Locale.ROOT), val);
        }
    }

    private static void mergeSetCookies(JsonObject dst, Response resp) {
        if (resp == null) return;
        for (String header : resp.headers("Set-Cookie")) {
            if (header == null) continue;
            int semi = header.indexOf(';');
            String pair = semi >= 0 ? header.substring(0, semi) : header;
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String name = pair.substring(0, eq).trim();
            if (!isCredKey(name)) continue;
            String val = pair.substring(eq + 1).trim();
            if (!val.isEmpty() && cookieVal(dst, name).isEmpty()) dst.addProperty(name.toUpperCase(java.util.Locale.ROOT), val);
        }
    }

    private static void mergeCredFields(JsonObject dst, JsonObject src) {
        if (src == null) return;
        for (String k : new String[]{"UID", "CID", "SEID", "KID"}) {
            if (!cookieVal(dst, k).isEmpty()) continue;
            for (String key : new String[]{k, k.toLowerCase(java.util.Locale.ROOT)}) {
                String v = strField(src, key);
                if (!v.isEmpty()) {
                    dst.addProperty(k, v);
                    break;
                }
            }
        }
    }

    private static boolean isCredKey(String name) {
        return "UID".equalsIgnoreCase(name) || "CID".equalsIgnoreCase(name)
                || "SEID".equalsIgnoreCase(name) || "KID".equalsIgnoreCase(name);
    }

    static boolean truthy(JsonElement el) {
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return false;
        try {
            if (el.getAsJsonPrimitive().isBoolean()) return el.getAsBoolean();
            if (el.getAsJsonPrimitive().isNumber()) return el.getAsDouble() != 0;
            String s = el.getAsString().trim().toLowerCase(java.util.Locale.ROOT);
            return "1".equals(s) || "true".equals(s) || "yes".equals(s);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static int intField(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return 0;
        try {
            return (int) Double.parseDouble(o.get(key).getAsString().trim());
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static String strField(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return "";
        try {
            return o.get(key).getAsString().trim();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String cookieVal(JsonObject cookies, String key) {
        if (cookies == null || key == null) return "";
        for (Map.Entry<String, JsonElement> e : cookies.entrySet()) {
            if (!e.getKey().equalsIgnoreCase(key)) continue;
            JsonElement v = e.getValue();
            if (v == null || v.isJsonNull() || !v.isJsonPrimitive()) return "";
            try {
                return v.getAsString().trim();
            } catch (RuntimeException ex) {
                return "";
            }
        }
        return "";
    }

    private static String normalizeApp(String app) {
        for (String a : QR_APPS) if (a.equals(app)) return a;
        return "alipaymini";
    }

    private byte[] getBytes(String url) throws IOException {
        try (Response resp = http.newCall(req(url).get().build()).execute()) {
            ResponseBody b = resp.body();
            if (!resp.isSuccessful()) throw new IOException("115 请求失败（HTTP " + resp.code() + "）");
            return b == null ? new byte[0] : b.bytes();
        }
    }

    // ---- Files & folders ----

    /** Display-safe account summary (no phone numbers), ported from the Go server's pan115.Account. */
    public static class AccountInfo {
        public String userId = "";
        public String userName = "";
        public String face = "";
        public int vip;
        public boolean forever;
        public long expire;
        public long spaceTotal;
        public long spaceUse;
        public long spaceRemain;
    }

    public String accountInfo() throws IOException {
        JsonObject o = json(req(navBase + "/?ct=ajax&ac=nav").get().build());
        JsonObject d = o.has("data") && o.get("data").isJsonObject() ? o.getAsJsonObject("data") : new JsonObject();
        String name = firstStr(d, "user_name", "username");
        return name.isEmpty() ? getAccount() : name;
    }

    /** Fetches profile + space usage: nav (name/face/vip) → index_info (space) → vip userinfo (expiry fallback). */
    public AccountInfo account() throws IOException {
        if (!isLoggedIn()) throw new IOException("请先在「115 网盘」扫码登录");
        AccountInfo info = new AccountInfo();
        JsonObject nav = json(req(navBase + "/?ct=ajax&ac=nav").get().build());
        if (!nav.has("data") || !nav.get("data").isJsonObject()) {
            throw new IOException("获取 115 用户信息失败，Cookie 可能已失效");
        }
        JsonObject d = nav.getAsJsonObject("data");
        info.userId = numStr(d, "user_id", "userid");
        info.userName = firstStr(d, "user_name", "username");
        info.face = faceStr(d);
        info.vip = (int) firstNum(d, "vip", "vip_level");
        info.forever = firstNum(d, "forever", "is_forever_vip") != 0;
        info.expire = firstNum(d, "expire", "vip_expire", "vip_end");
        if (d.has("vip_info") && d.get("vip_info").isJsonObject()) {
            JsonObject v = d.getAsJsonObject("vip_info");
            if (info.vip == 0) info.vip = (int) firstNum(v, "level", "vip");
            if (info.expire == 0) info.expire = firstNum(v, "expire", "end");
            if (firstNum(v, "forever") != 0) info.forever = true;
        }
        if (d.has("space_info") && d.get("space_info").isJsonObject()) {
            parseSpace(info, d.getAsJsonObject("space_info"));
        }
        // 空间信息以这个接口为准
        try {
            JsonObject idx = json(req(webapiBase + "/files/index_info").get().build());
            if (idx.has("data") && idx.get("data").isJsonObject()) {
                JsonObject id = idx.getAsJsonObject("data");
                if (id.has("space_info") && id.get("space_info").isJsonObject()) {
                    parseSpace(info, id.getAsJsonObject("space_info"));
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
        // 到期时间兜底
        if (info.expire == 0 && !info.forever) {
            try {
                JsonObject vu = json(req(vipBase + "/?ct=userinfo&ac=get_userinfo").get().build());
                if (vu.has("data") && vu.get("data").isJsonObject()) {
                    JsonObject dd = vu.getAsJsonObject("data");
                    if (info.vip == 0) info.vip = (int) firstNum(dd, "level", "vip");
                    info.expire = firstNum(dd, "expire", "end", "vip_end");
                    if (firstNum(dd, "forever", "is_forever") != 0) info.forever = true;
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }
        if (info.userName.isEmpty()) info.userName = getAccount();
        return info;
    }

    private static void parseSpace(AccountInfo info, JsonObject sp) {
        long total = spaceVal(sp, "all_total");
        long use = spaceVal(sp, "all_use");
        long remain = spaceVal(sp, "all_remain");
        if (total > 0 || use > 0 || remain > 0) {
            info.spaceTotal = total;
            info.spaceUse = use;
            info.spaceRemain = remain > 0 ? remain : Math.max(0, total - use);
        }
    }

    private static long spaceVal(JsonObject sp, String key) {
        if (sp == null || !sp.has(key) || sp.get(key).isJsonNull()) return 0;
        JsonElement e = sp.get(key);
        if (e.isJsonObject()) return numField(e.getAsJsonObject(), "size");
        return toLong(e);
    }

    private static String faceStr(JsonObject d) {
        if (d == null || !d.has("face") || d.get("face").isJsonNull()) return "";
        JsonElement f = d.get("face");
        if (f.isJsonObject()) {
            JsonObject fo = f.getAsJsonObject();
            for (String k : new String[]{"face_l", "face_m", "face_s", "url"}) {
                String v = strField(fo, k);
                if (!v.isEmpty()) return v;
            }
            return "";
        }
        try {
            return f.getAsString().trim();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String numStr(JsonObject o, String... keys) {
        for (String k : keys) {
            if (o != null && o.has(k) && !o.get(k).isJsonNull()) {
                long v = toLong(o.get(k));
                if (v != 0) return String.valueOf(v);
            }
        }
        return "";
    }

    private static long firstNum(JsonObject o, String... keys) {
        for (String k : keys) {
            if (o != null && o.has(k) && !o.get(k).isJsonNull()) {
                long v = toLong(o.get(k));
                if (v != 0) return v;
            }
        }
        return 0;
    }

    private static long toLong(JsonElement e) {
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return 0;
        try {
            return (long) Double.parseDouble(e.getAsString().trim());
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    private static long numField(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return 0;
        return toLong(o.get(key));
    }

    public List<FileEntry> listDir(String cid) throws IOException {
        List<FileEntry> out = new ArrayList<>();
        String parent = cid == null || cid.trim().isEmpty() ? "0" : cid.trim();
        int offset = 0;
        for (int page = 0; page < 20; page++) {
            // 与 Go 服务端 ListDir 保持一致的查询参数（file_name 排序 + 完整过滤条件），
            // 否则 115 会漏掉刚转存进来的文件或把目录当成文件。
            String url = webapiBase + "/files?aid=1&cid=" + parent
                    + "&o=file_name&asc=1&offset=" + offset
                    + "&show_dir=1&limit=100&snap=0&natsort=0&record_open_time=1"
                    + "&format=json&type=0&star=0&source=0&isshare=0";
            JsonObject o = json(req(url).get().build());
            checkState(o, "读取 115 目录");
            JsonArray arr = o.has("data") && o.get("data").isJsonArray() ? o.getAsJsonArray("data") : null;
            if (arr == null || arr.size() == 0) break;
            for (JsonElement el : arr) {
                FileEntry f = parseEntry(el, parent);
                if (f != null) out.add(f);
            }
            offset += arr.size();
            if (arr.size() < 100) break;
        }
        return out;
    }

    /** Throws a readable error when 115 answers state=false (风控 / 参数被拒)，避免把失败当成“目录为空”。 */
    private static void checkState(JsonObject o, String what) throws IOException {
        if (o == null || !o.has("state") || o.get("state").isJsonNull()) return;
        JsonElement st = o.get("state");
        if (st.isJsonPrimitive() && truthy(st)) return;
        int code = errCode(o);
        String msg = firstStr(o, "error", "message", "msg", "error_msg").trim();
        throw new IOException(what + "失败" + (code != 0 ? "（错误码 " + code + "）" : "")
                + (msg.isEmpty() ? "" : "：" + msg));
    }

    /** Maps one entry of /files or /files/search into FileEntry (folders have fid "0" or no fid). */
    private static FileEntry parseEntry(JsonElement el, String parent) {
        if (el == null || !el.isJsonObject()) return null;
        JsonObject e = el.getAsJsonObject();
        FileEntry f = new FileEntry();
        f.name = firstStr(e, "n", "name").trim();
        f.fid = firstStr(e, "fid").trim();
        f.cid = firstStr(e, "cid").trim();
        if (f.cid.isEmpty()) f.cid = parent;
        f.pickCode = firstStr(e, "pc", "pick_code").trim();
        f.size = numField(e, "s");
        String ico = firstStr(e, "ico").trim();
        // 目录：没有 fid / fid 为 "0"，或图标是文件夹且没有 pickCode（与服务端判定一致）。
        f.isDir = f.fid.isEmpty() || "0".equals(f.fid)
                || (ico.startsWith("folder") && f.pickCode.isEmpty());
        return f.name.isEmpty() ? null : f;
    }

    /**
     * Searches the whole 115 drive by file name. Playback uses this as a fallback when a
     * library record points at a stale / made-up path: the real file can be anywhere.
     */
    public List<FileEntry> searchFiles(String keyword) throws IOException {
        List<FileEntry> out = new ArrayList<>();
        String kw = keyword == null ? "" : keyword.trim();
        if (kw.isEmpty()) return out;
        String url = webapiBase + "/files/search?aid=1&cid=0&format=json&search_value=" + q(kw)
                + "&limit=100&offset=0&show_dir=1&type=0&star=0&source=0&isshare=0";
        JsonObject o = json(req(url).get().build());
        checkState(o, "搜索 115 文件");
        JsonArray arr = o.has("data") && o.get("data").isJsonArray() ? o.getAsJsonArray("data") : null;
        if (arr == null) return out;
        for (JsonElement el : arr) {
            FileEntry f = parseEntry(el, "0");
            if (f != null) out.add(f);
        }
        return out;
    }

    public synchronized String resolveCid(String path, boolean create) throws IOException {
        String norm = normalizePath(path);
        String cached = cidCache.get(norm);
        if (cached != null) return cached;
        String cid = "0";
        String cur = "";
        for (String part : norm.split("/")) {
            if (part.isEmpty()) continue;
            cur = cur + "/" + part;
            String hit = cidCache.get(cur);
            if (hit != null) { cid = hit; continue; }
            String found = "";
            for (FileEntry e : listDir(cid)) {
                if (e.isDir && part.equals(e.name)) { found = e.cid; break; }
            }
            if (found.isEmpty()) {
                if (!create) throw new IOException("115 中找不到目录：" + cur);
                FormBody form = new FormBody.Builder().add("pid", cid).add("cname", part).build();
                JsonObject o = json(req(webapiBase + "/files/add").post(form).build());
                if (o.has("cid") && !o.get("cid").isJsonNull()) found = o.get("cid").getAsString();
                else {
                    for (FileEntry e : listDir(cid)) if (e.isDir && part.equals(e.name)) { found = e.cid; break; }
                }
                if (found.isEmpty()) throw new IOException("无法在 115 创建目录：" + cur);
            }
            cid = found;
            cidCache.put(cur, cid);
        }
        return cid;
    }

    public static String normalizePath(String path) {
        String p = path == null ? "/" : path.trim().replace('\\', '/');
        if (!p.startsWith("/")) p = "/" + p;
        p = p.replaceAll("/+", "/");
        while (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p;
    }

    // ---- 115 direct play URL (local 302) ----

    public static class DownInfo {
        public String fileName = "";
        public long size;
        public String url = "";
    }

    /** Resolves a 115 file (pickCode) into a UA-bound CDN URL via the m115 encrypted endpoint. */
    public DownInfo downURL(String pickCode) throws IOException {
        String pc = pickCode == null ? "" : pickCode.trim();
        if (pc.isEmpty()) throw new IOException("缺少 115 pickCode");
        if (!isLoggedIn()) throw new IOException("请先在「115 网盘」扫码登录");
        byte[] key = M115Crypto.generateKey();
        JsonObject payload = new JsonObject();
        payload.addProperty("pickcode", pc);
        String data = M115Crypto.m115Encode(payload.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8), key);
        FormBody form = new FormBody.Builder().add("data", data).build();
        String url = "https://proapi.115.com/app/chrome/downurl?t=" + System.currentTimeMillis();
        String text;
        int code;
        try (Response resp = http.newCall(req(url).header("Origin", "https://115.com").post(form).build()).execute()) {
            code = resp.code();
            ResponseBody b = resp.body();
            text = b == null ? "" : b.string();
        }
        if (code < 200 || code >= 300) throw new IOException("获取 115 播放直链失败（HTTP " + code + "）");
        if (!text.trim().startsWith("{")) throw new IOException("115 播放直链返回异常（可能登录态已过期）");
        JsonObject o = JsonParser.parseString(text).getAsJsonObject();
        if (o.has("state") && !o.get("state").isJsonNull() && !truthy(o.get("state"))) {
            String msg = strField(o, "message");
            if (msg.isEmpty()) msg = strField(o, "msg");
            if (msg.isEmpty()) msg = strField(o, "error");
            if (msg.contains("登录")) throw new IOException("115 登录态已过期，请重新扫码");
            throw new IOException("115 播放直链获取失败：" + (msg.isEmpty() ? "请稍后重试" : msg));
        }
        String encoded = "";
        if (o.has("data") && !o.get("data").isJsonNull()) {
            if (o.get("data").isJsonPrimitive()) encoded = o.get("data").getAsString();
            else if (o.get("data").isJsonObject() && o.getAsJsonObject("data").has("url")) {
                encoded = o.getAsJsonObject("data").get("url").getAsString();
            }
        }
        if (encoded.isEmpty()) throw new IOException("115 未返回播放直链");
        byte[] plainBytes;
        try {
            plainBytes = M115Crypto.m115Decode(encoded, key);
        } catch (RuntimeException e) {
            throw new IOException("115 播放直链解密失败");
        }
        String plain = M115Crypto.utf8(plainBytes).trim();
        if (!plain.startsWith("{")) throw new IOException("115 播放直链数据异常");
        DownInfo info = new DownInfo();
        JsonObject m;
        try {
            m = JsonParser.parseString(plain).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("115 播放直链数据异常");
        }
        for (Map.Entry<String, JsonElement> e : m.entrySet()) {
            if (!e.getValue().isJsonObject()) continue;
            JsonObject v = e.getValue().getAsJsonObject();
            String link = "";
            if (v.has("url")) {
                JsonElement u = v.get("url");
                if (u.isJsonPrimitive()) link = u.getAsString();
                else if (u.isJsonObject() && u.getAsJsonObject().has("url")) link = u.getAsJsonObject().get("url").getAsString();
            }
            if (link.startsWith("{")) {
                try {
                    JsonObject inner = JsonParser.parseString(link).getAsJsonObject();
                    if (inner.has("url")) link = inner.get("url").getAsString();
                } catch (RuntimeException ignored) {
                }
            }
            if (link.isEmpty()) continue;
            info.url = link;
            info.fileName = strField(v, "file_name");
            info.size = (long) Double.parseDouble(strField(v, "file_size").isEmpty() ? "0" : strField(v, "file_size"));
            return info;
        }
        throw new IOException("115 未解析到播放直链");
    }

    /** Drops cached path→cid mappings (use after a transfer or when a lookup looks stale). */
    public void clearCidCache() {
        synchronized (cidCache) { cidCache.clear(); cidCache.put("/", "0"); }
    }

    /** Finds a file's pickCode by its absolute 115 path (e.g. /MetaStream/电影/x.mkv). */
    public String pickCodeForPath(String panPath) throws IOException {
        String p = normalizePath(panPath);
        int i = p.lastIndexOf('/');
        if (i <= 0) throw new IOException("115 网盘路径无效");
        String dir = p.substring(0, i);
        String name = p.substring(i + 1);
        String cid;
        try {
            cid = resolveCid(dir, false);
        } catch (IOException e) {
            // 缓存的目录 cid 可能已失效（例如目录被重建），清缓存后重试一次。
            clearCidCache();
            cid = resolveCid(dir, false);
        }
        String pc = findPickCode(cid, name, 3);
        if (!pc.isEmpty()) return pc;
        // 目录缓存过期时再整体重查一次。
        clearCidCache();
        cid = resolveCid(dir, false);
        pc = findPickCode(cid, name, 3);
        if (!pc.isEmpty()) return pc;
        throw new IOException("115 网盘中找不到文件：" + name);
    }

    /** Looks for a file name inside cid, descending up to depth levels into sub folders. */
    private String findPickCode(String cid, String name, int depth) throws IOException {
        if (depth < 0) return "";
        List<FileEntry> entries = listDir(cid);
        String want = name == null ? "" : name.trim();
        for (FileEntry e : entries) {
            if (e.isDir) continue;
            if (want.equals(e.name) && e.pickCode != null && !e.pickCode.trim().isEmpty()) {
                return e.pickCode.trim();
            }
        }
        for (FileEntry e : entries) {
            if (e.isDir) continue;
            if (want.equalsIgnoreCase(e.name == null ? "" : e.name.trim())
                    && e.pickCode != null && !e.pickCode.trim().isEmpty()) {
                return e.pickCode.trim();
            }
        }
        if (depth == 0) return "";
        for (FileEntry e : entries) {
            if (!e.isDir || e.cid == null || e.cid.trim().isEmpty()) continue;
            String sub = findPickCode(e.cid, name, depth - 1);
            if (!sub.isEmpty()) return sub;
        }
        return "";
    }

    // ---- 115 share (snap / receive) ----

    public static class ShareItem {
        public String fid = "";
        public String cid = "";
        public String name = "";
        public long size;
        public boolean isDir;
        public String itemId() {
            if (isDir) return cid == null ? "" : cid.trim();
            String id = fid == null ? "" : fid.trim();
            if (id.isEmpty() || "0".equals(id)) id = cid == null ? "" : cid.trim();
            return id;
        }
    }

    public static class ShareSnap {
        public String shareTitle = "";
        public String receiveCode = "";
        public List<ShareItem> items = new ArrayList<>();
    }

    private static String q(String s) {
        try {
            return java.net.URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            return s == null ? "" : s;
        }
    }

    private static String firstStr(JsonObject o, String... keys) {
        if (o == null) return "";
        for (String k : keys) {
            if (o.has(k) && !o.get(k).isJsonNull()) {
                try { return o.get(k).getAsString(); } catch (RuntimeException ignored) {}
            }
        }
        return "";
    }

    private static IOException shareError(JsonObject o, String def) {
        String msg = firstStr(o, "error", "msg", "message", "error_msg").trim();
        int code = errCode(o);
        if (!msg.isEmpty()) return new IOException(def + "：" + msg);
        if (code == 990001 || code == 99) return new IOException("115 登录态已过期，请重新扫码");
        if (code == 4100008 || code == 4100010) return new IOException("115 分享不存在或已失效");
        if (code == 4100020 || code == 4100030) return new IOException("115 转存失败：可能已接收过该分享或超出接收限制");
        return new IOException(code > 0 ? def + "（错误码 " + code + "）" : def);
    }

    /** Lists one directory inside a 115 share (dirCid empty = share root). */
    public ShareSnap shareSnap(String shareCode, String receiveCode, String dirCid) throws IOException {
        if (shareCode == null || shareCode.trim().isEmpty()) throw new IOException("分享码为空");
        String pwd = receiveCode == null ? "" : receiveCode.trim();
        String cid = dirCid == null || dirCid.trim().isEmpty() ? "0" : dirCid.trim();
        String url = webapiBase + "/share/snap?share_code=" + q(shareCode) + "&receive_code=" + q(pwd)
                + "&cid=" + q(cid) + "&offset=0&limit=200&asc=0&format=json";
        Request r = req(url)
                .header("Origin", "https://115cdn.com")
                .header("Referer", "https://115cdn.com/s/" + shareCode + "?password=" + pwd + "&")
                .get().build();
        JsonObject o = json(r);
        if (o.has("state") && o.get("state").isJsonPrimitive() && !o.get("state").getAsBoolean()) {
            throw shareError(o, "读取 115 分享失败");
        }
        ShareSnap snap = new ShareSnap();
        JsonObject data = o.has("data") && o.get("data").isJsonObject() ? o.getAsJsonObject("data") : new JsonObject();
        JsonObject info = data.has("shareinfo") && data.get("shareinfo").isJsonObject()
                ? data.getAsJsonObject("shareinfo") : new JsonObject();
        snap.shareTitle = firstStr(info, "share_title");
        String rc = firstStr(info, "receive_code");
        snap.receiveCode = rc.isEmpty() ? pwd : rc;
        JsonArray list = data.has("list") && data.get("list").isJsonArray() ? data.getAsJsonArray("list") : null;
        if (list != null) {
            for (JsonElement el : list) {
                if (!el.isJsonObject()) continue;
                JsonObject e = el.getAsJsonObject();
                ShareItem it = new ShareItem();
                it.fid = firstStr(e, "fid");
                it.cid = firstStr(e, "cid");
                it.name = firstStr(e, "n", "name");
                if (e.has("s") && !e.get("s").isJsonNull()) {
                    try { it.size = e.get("s").getAsLong(); } catch (RuntimeException ignored) {}
                }
                // In 115 share snapshots directories carry fid "0" (or omit fid) and a cid.
                it.isDir = it.fid.isEmpty() || "0".equals(it.fid);
                if (!it.name.isEmpty()) snap.items.add(it);
            }
        }
        return snap;
    }

    /** Saves the given share items (file IDs / folder CIDs) into the user's folder cid. */
    public void shareReceive(String shareCode, String receiveCode, List<String> fileIds, String targetCid) throws IOException {
        if (fileIds == null || fileIds.isEmpty()) throw new IOException("没有可转存的分享条目");
        String cid = targetCid == null || targetCid.trim().isEmpty() ? "0" : targetCid.trim();
        String pwd = receiveCode == null ? "" : receiveCode.trim();
        for (int start = 0; start < fileIds.size(); start += 100) {
            int end = Math.min(fileIds.size(), start + 100);
            StringBuilder ids = new StringBuilder();
            for (int i = start; i < end; i++) {
                if (ids.length() > 0) ids.append(',');
                ids.append(fileIds.get(i));
            }
            FormBody form = new FormBody.Builder()
                    .add("share_code", shareCode)
                    .add("receive_code", pwd)
                    .add("file_id", ids.toString())
                    .add("cid", cid)
                    .build();
            Request r = req(webapiBase + "/share/receive")
                    .header("Origin", "https://115cdn.com")
                    .header("Referer", "https://115cdn.com/")
                    .header("X-Requested-With", "XMLHttpRequest")
                    .post(form).build();
            JsonObject o = json(r);
            if (o.has("state") && o.get("state").isJsonPrimitive() && !o.get("state").getAsBoolean()) {
                throw shareError(o, "115 转存失败");
            }
        }
    }

    // ---- Offline cloud download ----

    private String cloudBase = "https://clouddownload.115.com";
    private String lixianBase = "https://lixian.115.com";

    /** Test seam: redirect cloud-download endpoints to a local mock server. */
    public void setOfflineBase(String cloud, String lixian) {
        String c = cloud == null ? "" : cloud.trim();
        while (c.endsWith("/")) c = c.substring(0, c.length() - 1);
        if (!c.isEmpty()) cloudBase = c;
        String l = lixian == null ? "" : lixian.trim();
        while (l.endsWith("/")) l = l.substring(0, l.length() - 1);
        if (!l.isEmpty()) lixianBase = l;
    }

    private static boolean stateOk(JsonObject o) {
        if (o == null) return false;
        if (o.has("state") && !o.get("state").isJsonNull()) return truthy(o.get("state"));
        if (o.has("errno") && !o.get("errno").isJsonNull()) {
            try { return (int) Double.parseDouble(o.get("errno").getAsString().trim()) == 0; } catch (RuntimeException ignored) {}
        }
        return false;
    }

    private static String errMsgOf(JsonObject o) {
        String m = firstStr(o, "error_msg", "message", "msg", "error").trim();
        if (!m.isEmpty()) return m;
        int code = errCode(o);
        return code > 0 ? "错误码 " + code : "请求失败";
    }

    private static String extractInfoHash(JsonObject o) {
        if (o == null) return "";
        String h = firstStr(o, "info_hash").trim();
        if (!h.isEmpty()) return h;
        if (o.has("data") && !o.get("data").isJsonNull()) {
            JsonElement d = o.get("data");
            if (d.isJsonObject()) {
                String dh = firstStr(d.getAsJsonObject(), "info_hash").trim();
                if (!dh.isEmpty()) return dh;
            } else if (d.isJsonArray()) {
                for (JsonElement el : d.getAsJsonArray()) {
                    if (!el.isJsonObject()) continue;
                    String dh = firstStr(el.getAsJsonObject(), "info_hash").trim();
                    if (!dh.isEmpty()) return dh;
                }
            }
        }
        return "";
    }

    /**
     * Pushes a magnet / ed2k link to 115 cloud download into targetCid and returns the
     * task info hash (may be empty when 115 does not echo it). Mirrors the Go server:
     * plaintext clouddownload endpoint first, legacy lixian endpoint as fallback.
     */
    public String addOfflineUrl(String rawUrl, String targetCid) throws IOException {
        String url = rawUrl == null ? "" : rawUrl.trim();
        if (url.isEmpty()) throw new IOException("链接为空");
        String cid = targetCid == null || targetCid.trim().isEmpty() ? "0" : targetCid.trim();
        IOException err1 = null;
        try {
            FormBody form = new FormBody.Builder()
                    .add("url", url).add("wp_path_id", cid).add("ac", "add_task_url").build();
            Request r = req(cloudBase + "/web/?ac=add_task_url")
                    .header("Origin", cloudBase)
                    .header("Referer", cloudBase + "/")
                    .post(form).build();
            JsonObject o = json(r);
            if (stateOk(o)) return extractInfoHash(o);
            err1 = new IOException(errMsgOf(o));
        } catch (IOException e) {
            err1 = e;
        } catch (RuntimeException e) {
            err1 = new IOException("115 云下载响应解析失败");
        }
        try {
            FormBody form = new FormBody.Builder()
                    .add("url", url).add("wp_path_id", cid).add("ac", "add_task_url").build();
            Request r = req(lixianBase + "/lixian/?ct=task_add_url&ac=task_add_url")
                    .header("Origin", lixianBase)
                    .header("Referer", lixianBase + "/")
                    .post(form).build();
            JsonObject o = json(r);
            if (stateOk(o)) return extractInfoHash(o);
            throw new IOException(errMsgOf(o));
        } catch (IOException e2) {
            String a = err1 == null || err1.getMessage() == null ? "" : err1.getMessage();
            String b = e2.getMessage() == null ? "" : e2.getMessage();
            throw new IOException("推送 115 云下载失败：" + (a.isEmpty() ? b : a + "；" + b));
        }
    }

    /** Lists the first page of cloud-download tasks (same endpoint and fields as the Go server). */
    public List<OfflineTask> offlineTasks() throws IOException {
        Request r = req(cloudBase + "/web/?ac=task_lists&page=1&page_size=50&stat=0")
                .header("Referer", cloudBase + "/")
                .get().build();
        JsonObject o = json(r);
        if (o.has("state") && !o.get("state").isJsonNull() && !stateOk(o)) {
            throw new IOException("115 云下载列表返回异常：" + errMsgOf(o));
        }
        JsonArray arr = null;
        if (o.has("tasks") && o.get("tasks").isJsonArray()) arr = o.getAsJsonArray("tasks");
        else if (o.has("data") && o.get("data").isJsonObject()
                && o.getAsJsonObject("data").has("tasks")
                && o.getAsJsonObject("data").get("tasks").isJsonArray()) {
            arr = o.getAsJsonObject("data").getAsJsonArray("tasks");
        }
        List<OfflineTask> out = new ArrayList<>();
        if (arr == null) return out;
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            JsonObject t = el.getAsJsonObject();
            OfflineTask task = new OfflineTask();
            task.infoHash = firstStr(t, "info_hash").trim().toLowerCase(java.util.Locale.ROOT);
            task.name = firstStr(t, "name");
            task.status = intField(t, "status");
            task.statusText = firstStr(t, "status_text");
            task.displayStatus = firstStr(t, "display_status");
            task.percentDone = dblField(t, "percentDone");
            if (task.percentDone == 0) task.percentDone = dblField(t, "percent");
            task.size = numField(t, "size");
            task.fileId = firstStr(t, "file_id", "fileId").trim();
            if (task.fileId.isEmpty() || "0".equals(task.fileId)) task.fileId = firstStr(t, "fileId").trim();
            task.cid = firstStr(t, "wp_path_id", "cid").trim();
            out.add(task);
        }
        return out;
    }

    private static double dblField(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return 0;
        try {
            return Double.parseDouble(o.get(key).getAsString().trim());
        } catch (RuntimeException e) {
            return 0;
        }
    }

    // ---- Video lookup helpers ----

    private static boolean isVideoExt(String name) {
        String low = name == null ? "" : name.trim().toLowerCase(java.util.Locale.ROOT);
        for (String ext : new String[]{".mkv", ".mp4", ".m2ts", ".ts", ".iso", ".avi", ".rmvb", ".wmv", ".mov", ".flv"}) {
            if (low.endsWith(ext)) return true;
        }
        return false;
    }

    /** All video files (with a pickCode) under cid, recursively, with paths relative to cid. */
    public List<Located> videosUnderCid(String cid, int depth) throws IOException {
        List<Located> out = new ArrayList<>();
        collectVideos(cid, "", depth, out);
        return out;
    }

    /** Same as videosUnderCid but resolved from a 115 folder path; retries once with a clean cache. */
    public List<Located> videosUnderPath(String dirPath, int depth) throws IOException {
        String cid;
        try {
            cid = resolveCid(dirPath, false);
        } catch (IOException e) {
            clearCidCache();
            cid = resolveCid(dirPath, false);
        }
        return videosUnderCid(cid, depth);
    }

    private void collectVideos(String cid, String prefix, int depth, List<Located> out) throws IOException {
        if (depth < 0 || cid == null || cid.trim().isEmpty()) return;
        List<FileEntry> entries;
        try {
            entries = listDir(cid);
        } catch (IOException e) {
            // 单个子目录读取失败（例如被限制访问）不应该让整棵目录树的结果作废。
            return;
        }
        for (FileEntry e : entries) {
            if (e == null || e.name == null || e.name.isEmpty()) continue;
            String rel = prefix.isEmpty() ? e.name : prefix + "/" + e.name;
            if (e.isDir) {
                collectVideos(e.cid, rel, depth - 1, out);
                continue;
            }
            if (!isVideoExt(e.name)) continue;
            if (e.pickCode == null || e.pickCode.trim().isEmpty()) continue;
            Located l = new Located();
            l.entry = e;
            l.relPath = rel;
            out.add(l);
        }
    }
}
