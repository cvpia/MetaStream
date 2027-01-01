package app.metastream.core;

import com.google.gson.JsonObject;
import java.io.File;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Typed wrapper around every MetaStream server API used by the native clients. */
public class MetaApi {
    public final ApiClient api;

    public MetaApi(ApiClient api) {
        this.api = api;
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            return s == null ? "" : s;
        }
    }

    public static String idPath(String id) {
        return enc(id);
    }

    // ---------------- auth ----------------
    public Models.AuthStatus authStatus() throws ApiException {
        return api.get("/api/auth/status", Models.AuthStatus.class);
    }

    public Models.LoginResponse setup(String username, String password) throws ApiException {
        return api.post("/api/auth/setup", new Models.LoginRequest(username, password), Models.LoginResponse.class);
    }

    public Models.LoginResponse login(String username, String password) throws ApiException {
        return api.post("/api/auth/login", new Models.LoginRequest(username, password), Models.LoginResponse.class);
    }

    public void logout() throws ApiException {
        api.postJson("/api/auth/logout", new JsonObject());
        api.clearCookies();
    }

    // ---------------- TV QR code login ----------------
    /** Creates a pending TV login QR session (no login required). */
    public Models.QRLoginStart qrLoginStart() throws ApiException {
        return api.post("/api/auth/qr/start", new JsonObject(), Models.QRLoginStart.class);
    }

    /** Polls the QR session state; returns status "pending" / "approved" / "expired". */
    public Models.QRLoginStatus qrLoginStatus(String token) throws ApiException {
        return api.get("/api/auth/qr/status", ApiClient.map("token", token), Models.QRLoginStatus.class);
    }

    /** Phone side: approves the scanned TV login token for the signed-in account. */
    public Models.QRLoginApprove qrLoginApprove(String token) throws ApiException {
        JsonObject b = new JsonObject();
        b.addProperty("token", token);
        return api.post("/api/auth/qr/approve", b, Models.QRLoginApprove.class);
    }

    /** TV side: exchanges an approved token for the normal session cookie. */
    public Models.LoginResponse qrLoginClaim(String token) throws ApiException {
        JsonObject b = new JsonObject();
        b.addProperty("token", token);
        return api.post("/api/auth/qr/claim", b, Models.LoginResponse.class);
    }

    public void changePassword(String oldPassword, String newPassword) throws ApiException {
        api.postJson("/api/auth/password", new Models.PasswordRequest(oldPassword, newPassword));
    }

    public Models.UserView setPlayMode(String playMode) throws ApiException {
        JsonObject o = api.postJson("/api/auth/prefs", new Models.PlayModeRequest(playMode));
        Models.UserView u = api.gson.fromJson(o.get("user"), Models.UserView.class);
        return u;
    }

    // ---------------- accounts ----------------
    public Models.AccountList accounts() throws ApiException {
        return api.get("/api/accounts", Models.AccountList.class);
    }

    public JsonObject createAccount(Map<String, Object> body) throws ApiException {
        return api.postJson("/api/accounts", body);
    }

    public JsonObject patchAccount(String id, Map<String, Object> patch) throws ApiException {
        String text = api.call("PATCH", "/api/accounts/" + enc(id), patch, null);
        try {
            JsonObject o = api.gson.fromJson(text, JsonObject.class);
            return o == null ? new JsonObject() : o;
        } catch (RuntimeException e) {
            throw new ApiException("服务器返回格式错误", 500, false, false, false);
        }
    }

    public void deleteAccount(String id) throws ApiException {
        api.call("DELETE", "/api/accounts/" + enc(id), null, null);
    }

    // ---------------- config / settings ----------------
    public Models.Bootstrap bootstrap() throws ApiException {
        return api.get("/api/bootstrap", Models.Bootstrap.class);
    }

    public Models.MetaData meta() throws ApiException {
        return api.get("/api/meta", Models.MetaData.class);
    }

    public static class UiSaveResponse {
        public boolean ok;
        public Models.UIState ui;
    }

    public Models.UIState saveUi(String theme, String accent, String bgColor, String bgImage) throws ApiException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("theme", theme);
        body.put("accent", accent);
        if (bgColor != null) body.put("bgColor", bgColor);
        if (bgImage != null) body.put("bgImage", bgImage);
        UiSaveResponse r = api.post("/api/settings/ui", body, UiSaveResponse.class);
        return r == null ? null : r.ui;
    }

    public Models.UIState uploadBackground(File file) throws ApiException {
        Models.BackgroundUploadResponse r = api.uploadBackground(file);
        return r.ui;
    }

    public Models.UIState deleteBackground() throws ApiException {
        String text = api.call("DELETE", "/api/settings/ui/background", null, null);
        try {
            JsonObject o = api.gson.fromJson(text, JsonObject.class);
            if (o != null && o.has("ui")) return api.gson.fromJson(o.get("ui"), Models.UIState.class);
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    public Models.TMDBConfig saveTmdb(Models.TMDBConfig cfg) throws ApiException {
        String text = api.call("POST", "/api/settings/tmdb", cfg, null);
        try {
            JsonObject o = api.gson.fromJson(text, JsonObject.class);
            if (o != null && o.has("tmdb")) return api.gson.fromJson(o.get("tmdb"), Models.TMDBConfig.class);
        } catch (RuntimeException ignored) {
        }
        return cfg;
    }

    public JsonObject saveCue(String baseUrl, String token) throws ApiException {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("baseUrl", baseUrl);
        b.put("token", token);
        return api.postJson("/api/settings/cue", b);
    }

    /** Saves PanSou search settings (server mode stores on server, local mode stores on device). */
    public JsonObject savePansou(String baseUrl, String token, boolean disabled) throws ApiException {
        return savePansou(baseUrl, token, disabled, false);
    }

    /** clearToken explicitly removes the saved token; a blank token otherwise keeps the existing one. */
    public JsonObject savePansou(String baseUrl, String token, boolean disabled, boolean clearToken) throws ApiException {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("baseUrl", baseUrl == null ? "" : baseUrl);
        b.put("token", token == null ? "" : token);
        b.put("disabled", disabled);
        b.put("clearToken", clearToken);
        return api.postJson("/api/settings/pansou", b);
    }

    public JsonObject testPansou(String baseUrl, String token, boolean disabled) throws ApiException {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("baseUrl", baseUrl == null ? "" : baseUrl);
        b.put("token", token == null ? "" : token);
        b.put("disabled", disabled);
        return api.postJson("/api/settings/pansou/test", b);
    }

    // ---------------- local-only mode (Android / TV) ----------------
    public JsonObject localStatus() throws ApiException {
        return api.getJson("/api/local/status", null);
    }

    public JsonObject localConfigure(Map<String, Object> body) throws ApiException {
        return api.postJson("/api/local/configure", body);
    }

    public JsonObject localQrStart(String app) throws ApiException {
        JsonObject b = new JsonObject();
        b.addProperty("app", app == null ? "" : app);
        return api.postJson("/api/local/115/qr/start", b);
    }

    public JsonObject localQrPoll() throws ApiException {
        return api.postJson("/api/local/115/qr/poll", new JsonObject());
    }

    public JsonObject local115Login(String cookie) throws ApiException {
        JsonObject b = new JsonObject();
        b.addProperty("cookie", cookie == null ? "" : cookie);
        return api.postJson("/api/local/115/login", b);
    }

    public JsonObject local115Logout() throws ApiException {
        return api.postJson("/api/local/115/logout", new JsonObject());
    }

    public JsonObject localFind(String title) throws ApiException {
        JsonObject b = new JsonObject();
        b.addProperty("title", title == null ? "" : title);
        return api.postJson("/api/resources/find", b);
    }

    public JsonObject localResolve(String ref) throws ApiException {
        JsonObject b = new JsonObject();
        b.addProperty("ref", ref == null ? "" : ref);
        return api.postJson("/api/resources/link", b);
    }

    public JsonObject localPush(String title, String magnet, String mediaType) throws ApiException {
        JsonObject b = new JsonObject();
        b.addProperty("title", title == null ? "" : title);
        b.addProperty("magnet", magnet == null ? "" : magnet);
        b.addProperty("mediaType", mediaType == null ? "movie" : mediaType);
        return api.postJson("/api/offline/push", b);
    }

    public JsonObject localSync() throws ApiException {
        return api.postJson("/api/local/sync", new JsonObject());
    }

    public JsonObject localStrm() throws ApiException {
        return api.postJson("/api/local/strm", new JsonObject());
    }

    public JsonObject localLibrary() throws ApiException {
        return api.getJson("/api/local/library", null);
    }

    public Models.PlayConfig savePlay(Map<String, Object> body) throws ApiException {
        String text = api.call("POST", "/api/settings/play", body, null);
        try {
            JsonObject o = api.gson.fromJson(text, JsonObject.class);
            if (o != null && o.has("play")) return api.gson.fromJson(o.get("play"), Models.PlayConfig.class);
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    public void saveSubtitleKey(String key) throws ApiException {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("apiKey", key);
        api.postJson("/api/subtitle/config", b);
    }

    public JsonObject saveLibraryConfig(String mount, String categoryMode, String strmDir) throws ApiException {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("mount", mount);
        b.put("categoryMode", categoryMode);
        if (strmDir != null) b.put("strmDir", strmDir);
        return api.postJson("/api/settings/library", b);
    }

    public JsonObject savePanCookie(String cookie) throws ApiException {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("cookie", cookie);
        return api.postJson("/api/settings/pan115", b);
    }

    public Models.TMDBCheck tmdbPing() throws ApiException {
        return api.post("/api/tmdb/ping", new JsonObject(), Models.TMDBCheck.class);
    }

    public Models.HWCache hwaccel() throws ApiException {
        return api.get("/api/hwaccel", Models.HWCache.class);
    }

    public Models.HWCache hwaccelRefresh() throws ApiException {
        return api.post("/api/hwaccel/refresh", new JsonObject(), Models.HWCache.class);
    }

    public Models.OrganizeResult organizeStrm() throws ApiException {
        return api.post("/api/library/organize-strm", new JsonObject(), Models.OrganizeResult.class);
    }

    // ---------------- 115 ----------------
    public Models.QRChannels qrChannels() throws ApiException {
        return api.get("/api/115/qrcode/channels", Models.QRChannels.class);
    }

    public Models.QRStart qrStart(String app) throws ApiException {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("app", app == null ? "" : app);
        return api.post("/api/115/qrcode/start", b, Models.QRStart.class);
    }

    public Models.QRStatus qrStatus(String uid) throws ApiException {
        return api.get("/api/115/qrcode/status", ApiClient.map("uid", uid), Models.QRStatus.class);
    }

    public Models.AccountResponse account115() throws ApiException {
        return api.get("/api/115/account", Models.AccountResponse.class);
    }

    public void logout115() throws ApiException {
        api.postJson("/api/115/logout", new JsonObject());
    }

    // ---------------- discover / search ----------------
    public Models.DiscoverResponse discover(Map<String, String> query) throws ApiException {
        return api.get("/api/discover", query, Models.DiscoverResponse.class);
    }

    public Models.Detail detail(String source, String type, String id) throws ApiException {
        return api.get("/api/detail", ApiClient.map("source", source, "type", type, "id", id), Models.Detail.class);
    }

    public Models.SearchResponse search(String q) throws ApiException {
        return api.get("/api/search", ApiClient.map("q", q), Models.SearchResponse.class);
    }

    // ---------------- resources ----------------
    public Models.FindResult findResources(Models.FindResourcesRequest req) throws ApiException {
        return api.post("/api/resources/find", req, Models.FindResult.class);
    }

    public Models.LinkResponse resourceLink(int resourceId) throws ApiException {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("resourceId", resourceId);
        return api.post("/api/resources/link", b, Models.LinkResponse.class);
    }

    public Models.TransferResponse transfer(Models.TransferRequest req) throws ApiException {
        return api.post("/api/transfer", req, Models.TransferResponse.class);
    }

    public Models.TransferResponse offlinePush(Models.TransferRequest req) throws ApiException {
        return api.post("/api/offline/push", req, Models.TransferResponse.class);
    }

    // ---------------- subtitles ----------------
    public Models.SubSearchResponse subSearch(String id, String mode, String lang, String q) throws ApiException {
        Map<String, String> params = new LinkedHashMap<>();
        if (mode != null && !mode.isEmpty()) params.put("mode", mode);
        if (lang != null && !lang.isEmpty()) params.put("lang", lang);
        if (q != null && !q.isEmpty()) params.put("q", q);
        return api.get("/api/play/" + enc(id) + "/subtitles/search", params, Models.SubSearchResponse.class);
    }

    public Models.SubtitleData subDownload(long fileId) throws ApiException {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("fileId", fileId);
        return api.post("/api/subtitles/download", b, Models.SubtitleData.class);
    }

    public Models.SubTrackList subTracks(String id) throws ApiException {
        return api.get("/api/play/" + enc(id) + "/subtitles", null, Models.SubTrackList.class);
    }

    // subExtractVtt polls the extraction endpoint until the WebVTT is ready
    // (202 running → wait → retry), reporting progress through the callback.
    public String subExtractVtt(String id, int idx, java.util.function.Consumer<String> progress) throws ApiException {
        String path = "/api/play/" + enc(id) + "/subtitles/" + idx + "/vtt";
        while (true) {
            String body = api.call("GET", path, null, null);
            String trimmed = body == null ? "" : body.trim();
            if (trimmed.startsWith("{")) {
                com.google.gson.JsonObject o;
                try {
                    o = api.gson.fromJson(trimmed, com.google.gson.JsonObject.class);
                } catch (RuntimeException je) {
                    return body; // not status JSON — serve as text
                }
                if (o != null && o.has("status") && "running".equals(o.get("status").getAsString())) {
                    if (progress != null) {
                        progress.accept(o.has("message") && !o.get("message").isJsonNull()
                                ? o.get("message").getAsString() : "字幕提取中…");
                    }
                    try {
                        Thread.sleep(3000);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new ApiException("字幕提取已取消", 499, false, false, false);
                    }
                    continue;
                }
                return body;
            }
            return body;
        }
    }

    public Models.SubtitleData subFetchUrl(String url) throws ApiException {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("url", url);
        return api.post("/api/subtitles/fetch-url", b, Models.SubtitleData.class);
    }

    // ---------------- library ----------------
    public Models.LibraryResponse library(Map<String, String> query) throws ApiException {
        return api.get("/api/library", query, Models.LibraryResponse.class);
    }

    public Models.LibStatus libraryStatus() throws ApiException {
        return api.get("/api/library/status", Models.LibStatus.class);
    }

    public JsonObject deleteLibraryBatch(List<String> ids, boolean deletePan) throws ApiException {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("ids", ids);
        b.put("deletePan", deletePan);
        return api.postJson("/api/library/delete", b);
    }

    public void saveProgress(String id, double pos, double duration) throws ApiException {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("pos", pos);
        b.put("duration", duration);
        api.postJson("/api/library/" + enc(id) + "/progress", b);
    }

    public JsonObject makeStrm(String id) throws ApiException {
        return api.postJson("/api/library/" + enc(id) + "/strm", new JsonObject());
    }

    public JsonObject mergeVersions() throws ApiException {
        return api.postJson("/api/library/merge-versions", new JsonObject());
    }

    public static class VersionsResponse {
        public String itemId;
        public String title;
        public List<Models.LibVersion> versions = new ArrayList<>();
        public int count;
    }

    public List<Models.LibVersion> versions(String id) throws ApiException {
        VersionsResponse r = api.get("/api/library/" + enc(id) + "/versions", VersionsResponse.class);
        return r == null || r.versions == null ? new ArrayList<>() : r.versions;
    }

    // ---------------- playback ----------------
    public Models.PlayInfo playInfo(String id) throws ApiException {
        return api.get("/api/play/" + enc(id) + "/info", Models.PlayInfo.class);
    }

    public Models.ISOClientPlan isoPlan(String id, boolean fresh) throws ApiException {
        String path = "/api/play/" + enc(id) + "/iso/plan";
        return api.get(path, fresh ? ApiClient.map("fresh", "1") : null, Models.ISOClientPlan.class);
    }

    public void isoCancel(String id) throws ApiException {
        api.postJson("/api/play/" + enc(id) + "/iso/cancel", new JsonObject());
    }

    public String streamUrl(String id, int t, String quality, String mode, int audioIndex, String encOverride) {
        StringBuilder sb = new StringBuilder(api.resolve("/api/play/" + enc(id) + "/stream"));
        sb.append("?t=").append(Math.max(0, t)).append("&q=").append(enc(quality)).append("&mode=").append(enc(mode));
        if (encOverride != null && !encOverride.isEmpty()) sb.append("&enc=").append(enc(encOverride));
        sb.append("&aidx=").append(Math.max(0, audioIndex));
        return sb.toString();
    }

    public String directUrl(String id, boolean fresh) {
        return api.resolve("/api/play/" + enc(id) + "/direct") + (fresh ? "?fresh=1" : "");
    }

    /** Local-mode only: resolves a fresh 115 CDN direct URL from the local engine. */
    public String localPlayDirect(String id, boolean fresh) throws ApiException {
        String text = api.call("GET", "/api/play/" + enc(id) + "/direct", null,
                fresh ? ApiClient.map("fresh", "1") : null);
        try {
            JsonObject o = com.google.gson.JsonParser.parseString(text).getAsJsonObject();
            return o.has("url") && !o.get("url").isJsonNull() ? o.get("url").getAsString() : "";
        } catch (RuntimeException e) {
            throw new ApiException("本地直链解析失败", 500, false, false, false);
        }
    }

    public String proxyUrl(String id) {
        return api.resolve("/api/play/" + enc(id) + "/proxy");
    }

    public String frameUrl(String id, int t) {
        return api.resolve("/api/play/" + enc(id) + "/frame") + "?t=" + Math.max(0, t) + "&k=" + System.currentTimeMillis();
    }

    // ---------------- auto plan ----------------
    public Models.AutoPlanGet autoPlan() throws ApiException {
        return api.get("/api/autoplan", Models.AutoPlanGet.class);
    }

    public Models.AutoPlanStatus autoPlanProgress() throws ApiException {
        return api.get("/api/autoplan/progress", Models.AutoPlanStatus.class);
    }

    public JsonObject saveAutoPlan(Map<String, Object> body) throws ApiException {
        return api.postJson("/api/autoplan", body);
    }

    public JsonObject addAutoPlanRule(Models.AutoPlanRule rule) throws ApiException {
        return api.postJson("/api/autoplan/rules", rule);
    }

    public JsonObject runAutoPlan() throws ApiException {
        return api.postJson("/api/autoplan/run", new JsonObject());
    }

    public JsonObject stopAutoPlan() throws ApiException {
        return api.postJson("/api/autoplan/stop", new JsonObject());
    }

    public JsonObject clearAutoPlanSeen() throws ApiException {
        return api.postJson("/api/autoplan/seen/clear", new JsonObject());
    }

    // ---------------- logs ----------------
    public Models.LogsResponse logs(Map<String, String> query) throws ApiException {
        return api.get("/api/logs", query, Models.LogsResponse.class);
    }

    public JsonObject saveLogsConfig(Models.LogConfig cfg) throws ApiException {
        return api.postJson("/api/logs/config", cfg);
    }

    public void deleteLogs() throws ApiException {
        api.call("DELETE", "/api/logs", null, null);
    }

    public JsonObject rotateLogs() throws ApiException {
        return api.postJson("/api/logs/rotate", new JsonObject());
    }

    public String logsExportUrl(String file) {
        String u = api.resolve("/api/logs/export");
        return file == null || file.isEmpty() ? u : u + "?file=" + enc(file);
    }

    // ---------------- about / update ----------------
    public Models.About about() throws ApiException {
        return api.get("/api/about", Models.About.class);
    }

    public Models.UpdateInfo updateInfo() throws ApiException {
        return api.get("/api/update", Models.UpdateInfo.class);
    }

    public Models.UpdateInfo checkUpdate() throws ApiException {
        return api.post("/api/update/check", new JsonObject(), Models.UpdateInfo.class);
    }

    public void saveUpdateCheck(boolean enabled) throws ApiException {
        JsonObject body = new JsonObject();
        body.addProperty("enabled", enabled);
        api.post("/api/settings/update", body, JsonObject.class);
    }

    public static class TransfersResponse {
        public List<Models.TransferRecord> items = new ArrayList<>();
        public int count;
    }

    public List<Models.TransferRecord> transfers(int limit) throws ApiException {
        TransfersResponse r = api.get("/api/transfers", ApiClient.map("limit", String.valueOf(limit)), TransfersResponse.class);
        return r == null || r.items == null ? new ArrayList<>() : r.items;
    }
}
