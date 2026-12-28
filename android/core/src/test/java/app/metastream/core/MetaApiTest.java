package app.metastream.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Verifies every server endpoint used by the native clients (method, path, query, body, response parsing). */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MetaApiTest {
    private Context ctx;
    private MockWebServer server;
    private ApiClient client;
    private MetaApi api;
    private String base;

    @Before
    public void setUp() throws Exception {
        ctx = ApplicationProvider.getApplicationContext();
        ctx.getSharedPreferences("metastream_prefs", Context.MODE_PRIVATE).edit().clear().commit();
        server = new MockWebServer();
        server.start();
        client = new ApiClient(ctx, server.url("/").toString());
        api = new MetaApi(client);
        base = client.getServer();
    }

    @After
    public void tearDown() throws Exception {
        server.shutdown();
    }

    private void enqueue(int code, String json) {
        server.enqueue(new MockResponse().setResponseCode(code)
                .setHeader("Content-Type", "application/json; charset=utf-8").setBody(json));
    }

    private void ok(String json) {
        enqueue(200, json);
    }

    private RecordedRequest take() throws Exception {
        RecordedRequest r = server.takeRequest(5, TimeUnit.SECONDS);
        assertNotNull("server did not receive a request", r);
        return r;
    }

    private static JsonObject body(RecordedRequest r) {
        String raw = r.getBody().readUtf8();
        assertFalse("expected a JSON body but was empty", raw.isEmpty());
        return JsonParser.parseString(raw).getAsJsonObject();
    }

    private static void assertQuery(RecordedRequest r, String key, String expected) {
        assertEquals(expected, r.getRequestUrl().queryParameter(key));
    }

    // ---------------- auth ----------------

    @Test
    public void authStatus_setupLoginPasswordPrefsLogout() throws Exception {
        ok("{\"configured\":true,\"authenticated\":true,\"setupRequired\":false,"
                + "\"user\":{\"username\":\"admin\",\"role\":\"admin\",\"isAdmin\":true,\"canPlay\":true,\"canAdd\":true},"
                + "\"ui\":{\"theme\":\"light\",\"accent\":\"#ff0000\"}}");
        Models.AuthStatus st = api.authStatus();
        RecordedRequest statusReq = take();
        assertEquals("GET", statusReq.getMethod());
        assertEquals("/api/auth/status", statusReq.getRequestUrl().encodedPath());
        assertTrue(st.authenticated);
        assertTrue(st.user.isAdmin);
        assertEquals("admin", st.user.username);
        assertEquals("light", st.ui.theme);

        // login returns session cookie that logout clears
        server.enqueue(new MockResponse().setResponseCode(200).addHeader("Set-Cookie", "ms_session=s1; Path=/")
                .setHeader("Content-Type", "application/json").setBody("{\"ok\":true,\"authenticated\":true,\"user\":{\"username\":\"bob\",\"role\":\"member\"}}"));
        Models.LoginResponse login = api.login("bob", "secret");
        RecordedRequest loginReq = take();
        assertEquals("POST", loginReq.getMethod());
        assertEquals("/api/auth/login", loginReq.getRequestUrl().encodedPath());
        JsonObject lb = body(loginReq);
        assertEquals("bob", lb.get("username").getAsString());
        assertEquals("secret", lb.get("password").getAsString());
        assertTrue(login.ok);
        assertEquals("bob", login.user.username);
        assertTrue(client.cookieHeaders().containsKey("Cookie"));

        ok("{}");
        api.logout();
        RecordedRequest logoutReq = take();
        assertEquals("POST", logoutReq.getMethod());
        assertEquals("/api/auth/logout", logoutReq.getRequestUrl().encodedPath());
        assertFalse("logout must clear cookies", client.cookieHeaders().containsKey("Cookie"));

        ok("{\"ok\":true,\"authenticated\":true}");
        Models.LoginResponse setup = api.setup("admin", "pw123456");
        RecordedRequest setupReq = take();
        assertEquals("/api/auth/setup", setupReq.getRequestUrl().encodedPath());
        JsonObject sb = body(setupReq);
        assertEquals("admin", sb.get("username").getAsString());
        assertEquals("pw123456", sb.get("password").getAsString());
        assertTrue(setup.ok);

        ok("{\"ok\":true}");
        api.changePassword("old-pass", "new-pass");
        RecordedRequest pwdReq = take();
        assertEquals("/api/auth/password", pwdReq.getRequestUrl().encodedPath());
        JsonObject pb = body(pwdReq);
        assertEquals("old-pass", pb.get("oldPassword").getAsString());
        assertEquals("new-pass", pb.get("newPassword").getAsString());

        ok("{\"ok\":true,\"user\":{\"username\":\"bob\",\"playMode\":\"relay\",\"canDirect\":false}}");
        Models.UserView u = api.setPlayMode("relay");
        RecordedRequest prefsReq = take();
        assertEquals("/api/auth/prefs", prefsReq.getRequestUrl().encodedPath());
        assertEquals("relay", body(prefsReq).get("playMode").getAsString());
        assertEquals("relay", u.playMode);
        assertFalse(u.canDirect);
    }

    // ---------------- accounts ----------------

    @Test
    public void accountsCrud() throws Exception {
        ok("{\"users\":[{\"id\":\"u1\",\"username\":\"admin\",\"role\":\"admin\",\"isAdmin\":true},{\"id\":\"u2\",\"username\":\"bob\",\"role\":\"member\"}],\"selfId\":\"u1\"}");
        Models.AccountList list = api.accounts();
        RecordedRequest listReq = take();
        assertEquals("GET", listReq.getMethod());
        assertEquals("/api/accounts", listReq.getRequestUrl().encodedPath());
        assertEquals(2, list.users.size());
        assertEquals("u1", list.selfId);
        assertEquals("bob", list.users.get(1).username);

        ok("{\"ok\":true,\"user\":{\"id\":\"u3\",\"username\":\"carol\",\"role\":\"guest\"}}");
        Map<String, Object> create = new LinkedHashMap<>();
        create.put("username", "carol");
        create.put("password", "p1");
        create.put("role", "guest");
        create.put("playMode", "relay");
        create.put("expireDays", 30);
        JsonObject created = api.createAccount(create);
        RecordedRequest createReq = take();
        assertEquals("POST", createReq.getMethod());
        assertEquals("/api/accounts", createReq.getRequestUrl().encodedPath());
        JsonObject cb = body(createReq);
        assertEquals("carol", cb.get("username").getAsString());
        assertEquals("guest", cb.get("role").getAsString());
        assertEquals(30, cb.get("expireDays").getAsInt());
        assertEquals("u3", created.getAsJsonObject("user").get("id").getAsString());

        ok("{\"ok\":true}");
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("role", "member");
        patch.put("disabled", true);
        JsonObject patched = api.patchAccount("u 3", patch);
        RecordedRequest patchReq = take();
        assertEquals("PATCH", patchReq.getMethod());
        assertEquals("/api/accounts/u%203", patchReq.getRequestUrl().encodedPath());
        assertEquals("u 3", patchReq.getRequestUrl().pathSegments().get(2));
        JsonObject pt = body(patchReq);
        assertEquals("member", pt.get("role").getAsString());
        assertTrue(pt.get("disabled").getAsBoolean());
        assertTrue(patched.get("ok").getAsBoolean());

        ok("{\"ok\":true}");
        api.deleteAccount("u3");
        RecordedRequest delReq = take();
        assertEquals("DELETE", delReq.getMethod());
        assertEquals("/api/accounts/u3", delReq.getRequestUrl().encodedPath());
        assertEquals(0, delReq.getBody().size());

        enqueue(200, "oops");
        try {
            api.patchAccount("u3", Collections.singletonMap("role", "guest"));
            fail("expected ApiException");
        } catch (ApiException e) {
            assertEquals("服务器返回格式错误", e.getMessage());
        }
        take();
    }

    // ---------------- config / settings ----------------

    @Test
    public void bootstrapAndMeta() throws Exception {
        ok("{\"version\":\"0.4.5\",\"ui\":{\"theme\":\"dark\",\"accent\":\"#00c8a0\"},\"mount\":\"MetaStream\",\"categoryMode\":\"moviepilot\","
                + "\"libraryCount\":12,\"play\":{\"encoder\":\"auto\",\"directFallback\":true,\"hwCache\":{\"recommended\":\"nvenc\"}},"
                + "\"pan115\":{\"hasCookie\":true},\"autoPlan\":{\"enabled\":false,\"intervalSec\":120}}");
        Models.Bootstrap b = api.bootstrap();
        RecordedRequest bootReq = take();
        assertEquals("GET", bootReq.getMethod());
        assertEquals("/api/bootstrap", bootReq.getRequestUrl().encodedPath());
        assertEquals("0.4.5", b.version);
        assertEquals(12, b.libraryCount);
        assertEquals("dark", b.ui.theme);
        assertTrue(b.play.directFallback);
        assertEquals("nvenc", b.play.hwCache.recommended);
        assertTrue(b.pan115.hasCookie);
        assertFalse(b.autoPlan.enabled);
        assertEquals(120, b.autoPlan.intervalSec);

        ok("{\"years\":[{\"key\":\"2024\",\"label\":\"2024\"}],\"regions\":[{\"key\":\"chinese\",\"label\":\"华语\"}],"
                + "\"tmdb\":{\"movie\":[{\"key\":\"popular\",\"label\":\"热门\"}]},\"ratings\":[{\"key\":\"8\",\"label\":\"8 分以上\"}]}");
        Models.MetaData md = api.meta();
        RecordedRequest metaReq = take();
        assertEquals("GET", metaReq.getMethod());
        assertEquals("/api/meta", metaReq.getRequestUrl().encodedPath());
        assertEquals("2024", md.years.get(0).key);
        assertEquals("华语", md.regions.get(0).label);
        assertEquals("热门", md.tmdb.get("movie").get(0).label);
        assertEquals("8 分以上", md.ratings.get(0).label);
    }

    @Test
    public void uiSettingsBackgroundUploadAndDelete() throws Exception {
        ok("{\"ok\":true,\"ui\":{\"theme\":\"dark\",\"accent\":\"#112233\",\"bgColor\":\"#000000\",\"bgImage\":\"bg.png\"}}");
        Models.UIState ui = api.saveUi("dark", "#112233", "#000000", "bg.png");
        RecordedRequest r1 = take();
        assertEquals("POST", r1.getMethod());
        assertEquals("/api/settings/ui", r1.getRequestUrl().encodedPath());
        JsonObject b1 = body(r1);
        assertEquals("dark", b1.get("theme").getAsString());
        assertEquals("#112233", b1.get("accent").getAsString());
        assertEquals("#000000", b1.get("bgColor").getAsString());
        assertEquals("bg.png", b1.get("bgImage").getAsString());
        assertEquals("dark", ui.theme);
        assertEquals("#000000", ui.bgColor);

        ok("{\"ok\":true,\"ui\":{\"theme\":\"light\",\"accent\":\"#445566\"}}");
        api.saveUi("light", "#445566", null, null);
        RecordedRequest r2 = take();
        JsonObject b2 = body(r2);
        assertEquals("light", b2.get("theme").getAsString());
        assertEquals("#445566", b2.get("accent").getAsString());
        assertFalse(b2.has("bgColor"));
        assertFalse(b2.has("bgImage"));

        File bg = new File(ctx.getCacheDir(), "wall.jpg");
        Files.write(bg.toPath(), new byte[]{5, 6, 7});
        ok("{\"ok\":true,\"bgImage\":\"/api/settings/ui/background?v=2\",\"ui\":{\"theme\":\"dark\",\"accent\":\"#00c8a0\",\"bgColor\":\"\",\"bgImage\":\"/api/settings/ui/background?v=2\"}}");
        Models.UIState uploaded = api.uploadBackground(bg);
        RecordedRequest r3 = take();
        assertEquals("POST", r3.getMethod());
        assertEquals("/api/settings/ui/background", r3.getRequestUrl().encodedPath());
        assertTrue(r3.getHeader("Content-Type").startsWith("multipart/form-data"));
        assertTrue(r3.getBody().readUtf8().contains("filename=\"wall.jpg\""));
        assertEquals("/api/settings/ui/background?v=2", uploaded.bgImage);

        ok("{\"ui\":{\"theme\":\"dark\",\"accent\":\"#00c8a0\",\"bgColor\":\"\",\"bgImage\":\"\"}}");
        Models.UIState deleted = api.deleteBackground();
        RecordedRequest r4 = take();
        assertEquals("DELETE", r4.getMethod());
        assertEquals("/api/settings/ui/background", r4.getRequestUrl().encodedPath());
        assertNotNull(deleted);
        assertEquals("", deleted.bgImage);

        ok("{}");
        assertNull(api.deleteBackground());
        take();
    }

    @Test
    public void tmdbJyingPlaySubtitleLibraryPanSettings() throws Exception {
        Models.TMDBConfig cfg = new Models.TMDBConfig();
        cfg.apiKey = "tmdb-key";
        cfg.proxy = "http://127.0.0.1:7890";
        ok("{\"tmdb\":{\"apiKey\":\"tmdb-key\",\"proxy\":\"http://127.0.0.1:7890\",\"language\":\"zh-CN\"}}");
        Models.TMDBConfig saved = api.saveTmdb(cfg);
        RecordedRequest r1 = take();
        assertEquals("POST", r1.getMethod());
        assertEquals("/api/settings/tmdb", r1.getRequestUrl().encodedPath());
        JsonObject b1 = body(r1);
        assertEquals("tmdb-key", b1.get("apiKey").getAsString());
        assertEquals("http://127.0.0.1:7890", b1.get("proxy").getAsString());
        assertEquals("zh-CN", b1.get("language").getAsString());
        assertEquals("http://127.0.0.1:7890", saved.proxy);

        // When the server omits "tmdb", the submitted config is returned as-is.
        ok("{\"ok\":true}");
        Models.TMDBConfig fallback = api.saveTmdb(cfg);
        assertEquals("tmdb-key", fallback.apiKey);
        take();

        ok("{\"ok\":true}");
        api.saveJying("https://j.example", "user1", "pass1");
        RecordedRequest r2 = take();
        assertEquals("/api/settings/jying", r2.getRequestUrl().encodedPath());
        JsonObject b2 = body(r2);
        assertEquals("https://j.example", b2.get("baseUrl").getAsString());
        assertEquals("user1", b2.get("username").getAsString());
        assertEquals("pass1", b2.get("password").getAsString());

        Map<String, Object> playBody = new LinkedHashMap<>();
        playBody.put("encoder", "nvenc");
        playBody.put("quality", "1080");
        playBody.put("directFallback", true);
        ok("{\"play\":{\"encoder\":\"nvenc\",\"quality\":\"1080\",\"directFallback\":true,\"strmDir\":\"./data/strm\"}}");
        Models.PlayConfig play = api.savePlay(playBody);
        RecordedRequest r3 = take();
        assertEquals("/api/settings/play", r3.getRequestUrl().encodedPath());
        assertEquals("nvenc", body(r3).get("encoder").getAsString());
        assertEquals("nvenc", play.encoder);
        assertTrue(play.directFallback);
        assertEquals("./data/strm", play.strmDir);

        ok("{\"ok\":true}");
        assertNull(api.savePlay(playBody));
        take();

        ok("{\"ok\":true}");
        api.saveSubtitleKey("os-key");
        RecordedRequest r4 = take();
        assertEquals("/api/subtitle/config", r4.getRequestUrl().encodedPath());
        assertEquals("os-key", body(r4).get("apiKey").getAsString());

        ok("{\"ok\":true}");
        api.saveLibraryConfig("MetaStream", "moviepilot", null);
        RecordedRequest r5 = take();
        assertEquals("POST", r5.getMethod());
        assertEquals("/api/settings/library", r5.getRequestUrl().encodedPath());
        JsonObject b5 = body(r5);
        assertEquals("MetaStream", b5.get("mount").getAsString());
        assertEquals("moviepilot", b5.get("categoryMode").getAsString());
        assertFalse(b5.has("strmDir"));

        ok("{\"ok\":true}");
        api.saveLibraryConfig("Media", "genre", "/data/strm");
        RecordedRequest r6 = take();
        JsonObject b6 = body(r6);
        assertEquals("Media", b6.get("mount").getAsString());
        assertEquals("genre", b6.get("categoryMode").getAsString());
        assertEquals("/data/strm", b6.get("strmDir").getAsString());

        ok("{\"ok\":true}");
        api.savePanCookie("UID=1; CID=2; SEID=3");
        RecordedRequest r7 = take();
        assertEquals("/api/settings/pan115", r7.getRequestUrl().encodedPath());
        assertEquals("UID=1; CID=2; SEID=3", body(r7).get("cookie").getAsString());
    }

    @Test
    public void tmdbPingHwaccelAndOrganizeStrm() throws Exception {
        ok("{\"ok\":true,\"latencyMs\":123,\"message\":\"连接正常\"}");
        Models.TMDBCheck ping = api.tmdbPing();
        RecordedRequest r1 = take();
        assertEquals("POST", r1.getMethod());
        assertEquals("/api/tmdb/ping", r1.getRequestUrl().encodedPath());
        assertEquals("{}", r1.getBody().readUtf8());
        assertTrue(ping.ok);
        assertEquals(123L, ping.latencyMs);
        assertEquals("连接正常", ping.message);

        ok("{\"recommended\":\"nvenc\",\"ffmpegOk\":true,\"encoders\":{\"h264_nvenc\":true,\"libx264\":true},"
                + "\"encodersHevc\":{\"hevc_nvenc\":true},\"hwaccels\":[\"cuda\",\"qsv\"],\"gpus\":[{\"name\":\"RTX 4090\",\"vendor\":\"nvidia\"}]}");
        Models.HWCache hw = api.hwaccel();
        RecordedRequest r2 = take();
        assertEquals("GET", r2.getMethod());
        assertEquals("/api/hwaccel", r2.getRequestUrl().encodedPath());
        assertEquals("nvenc", hw.recommended);
        assertTrue(hw.ffmpegOk);
        assertEquals(Boolean.TRUE, hw.encoders.get("h264_nvenc"));
        assertEquals(2, hw.hwaccels.size());
        assertEquals("RTX 4090", hw.gpus.get(0).name);

        ok("{\"recommended\":\"qsv\"}");
        Models.HWCache refreshed = api.hwaccelRefresh();
        RecordedRequest r3 = take();
        assertEquals("POST", r3.getMethod());
        assertEquals("/api/hwaccel/refresh", r3.getRequestUrl().encodedPath());
        assertEquals("{}", r3.getBody().readUtf8());
        assertEquals("qsv", refreshed.recommended);

        ok("{\"ok\":true,\"updated\":3,\"root\":\"/data/strm\"}");
        Models.OrganizeResult org = api.organizeStrm();
        RecordedRequest r4 = take();
        assertEquals("POST", r4.getMethod());
        assertEquals("/api/library/organize-strm", r4.getRequestUrl().encodedPath());
        assertEquals("{}", r4.getBody().readUtf8());
        assertTrue(org.ok);
        assertEquals(3, org.updated);
        assertEquals("/data/strm", org.root);
    }

    // ---------------- 115 ----------------

    @Test
    public void pan115QrAccountLogout() throws Exception {
        ok("{\"channels\":[{\"key\":\"wechatmini\",\"label\":\"微信小程序\"},{\"key\":\"tv\",\"label\":\"TV 端\"}]}");
        Models.QRChannels ch = api.qrChannels();
        RecordedRequest r1 = take();
        assertEquals("GET", r1.getMethod());
        assertEquals("/api/115/qrcode/channels", r1.getRequestUrl().encodedPath());
        assertEquals(2, ch.channels.size());
        assertEquals("wechatmini", ch.channels.get(0).key);
        assertEquals("TV 端", ch.channels.get(1).label);

        ok("{\"uid\":\"uid-1\",\"app\":\"wechatmini\",\"image\":\"/api/115/qrcode/image?uid=uid-1\",\"qrcode\":\"https://q.example/1\","
                + "\"channels\":[{\"key\":\"wechatmini\",\"label\":\"微信小程序\"}]}");
        Models.QRStart start = api.qrStart("wechatmini");
        RecordedRequest r2 = take();
        assertEquals("POST", r2.getMethod());
        assertEquals("/api/115/qrcode/start", r2.getRequestUrl().encodedPath());
        assertEquals("wechatmini", body(r2).get("app").getAsString());
        assertEquals("uid-1", start.uid);
        assertEquals("/api/115/qrcode/image?uid=uid-1", start.image);
        assertEquals("https://q.example/1", start.qrcode);

        ok("{\"uid\":\"uid-2\",\"app\":\"tv\"}");
        api.qrStart(null);
        RecordedRequest r3 = take();
        assertEquals("", body(r3).get("app").getAsString());

        ok("{\"status\":2,\"msg\":\"登录成功\",\"done\":true,\"cookieSaved\":true,\"retry\":false,"
                + "\"account\":{\"userId\":\"100\",\"userName\":\"nick\",\"forever\":true}}");
        Models.QRStatus status = api.qrStatus("uid 1");
        RecordedRequest r4 = take();
        assertEquals("GET", r4.getMethod());
        assertEquals("/api/115/qrcode/status", r4.getRequestUrl().encodedPath());
        assertQuery(r4, "uid", "uid 1");
        assertTrue(status.done);
        assertTrue(status.cookieSaved);
        assertEquals(2, status.status);
        assertEquals("nick", status.account.userName);

        ok("{\"account\":{\"userId\":\"100\",\"userName\":\"nick\",\"vip\":1,\"forever\":false,\"expire\":1893456000,"
                + "\"spaceTotal\":1000,\"spaceUse\":400,\"spaceRemain\":600},\"stale\":false,\"warning\":\"\"}");
        Models.AccountResponse acc = api.account115();
        RecordedRequest r5 = take();
        assertEquals("/api/115/account", r5.getRequestUrl().encodedPath());
        assertEquals("nick", acc.account.userName);
        assertEquals(1, acc.account.vip);
        assertEquals(600L, acc.account.spaceRemain);
        assertFalse(acc.stale);

        ok("{}");
        api.logout115();
        RecordedRequest r6 = take();
        assertEquals("POST", r6.getMethod());
        assertEquals("/api/115/logout", r6.getRequestUrl().encodedPath());
        assertEquals("{}", r6.getBody().readUtf8());
    }

    // ---------------- discover / search / detail ----------------

    @Test
    public void discoverSearchAndDetail() throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("source", "tmdb");
        q.put("type", "tv");
        q.put("category", "popular");
        q.put("page", "2");
        ok("{\"source\":\"tmdb\",\"type\":\"tv\",\"category\":\"popular\",\"page\":2,\"totalPages\":5,\"total\":100,"
                + "\"items\":[{\"id\":1399,\"source\":\"tmdb\",\"mediaType\":\"tv\",\"title\":\"权力的游戏\",\"year\":\"2011\",\"vote\":8.4}]}");
        Models.DiscoverResponse dr = api.discover(q);
        RecordedRequest r1 = take();
        assertEquals("GET", r1.getMethod());
        assertEquals("/api/discover", r1.getRequestUrl().encodedPath());
        assertQuery(r1, "source", "tmdb");
        assertQuery(r1, "type", "tv");
        assertQuery(r1, "category", "popular");
        assertQuery(r1, "page", "2");
        assertEquals(2, dr.page);
        assertEquals(5, dr.totalPages);
        assertEquals(1, dr.items.size());
        assertEquals("权力的游戏", dr.items.get(0).title);

        ok("{\"q\":\"星际 穿越\",\"tmdb\":{\"items\":[{\"id\":157336,\"title\":\"星际穿越\"}],\"total\":1},\"douban\":{\"items\":[],\"total\":0,\"error\":\"\"}}");
        Models.SearchResponse sr = api.search("星际 穿越");
        RecordedRequest r2 = take();
        assertEquals("/api/search", r2.getRequestUrl().encodedPath());
        assertQuery(r2, "q", "星际 穿越");
        assertEquals(1, sr.tmdb.items.size());
        assertEquals("星际穿越", sr.tmdb.items.get(0).title);
        assertEquals(0, sr.douban.total);

        ok("{\"id\":\"a b/c\",\"source\":\"tmdb\",\"mediaType\":\"movie\",\"title\":\"沙丘2\",\"year\":\"2024\",\"runtime\":166,\"vote\":8.1,"
                + "\"genres\":[\"科幻\",\"冒险\"],\"cast\":[{\"id\":1,\"name\":\"提莫西\",\"character\":\"保罗\"}],\"similar\":[{\"id\":2,\"title\":\"沙丘\"}]}");
        Models.Detail d = api.detail("tmdb", "movie", "a b/c");
        RecordedRequest r3 = take();
        assertEquals("GET", r3.getMethod());
        assertEquals("/api/detail", r3.getRequestUrl().encodedPath());
        assertQuery(r3, "source", "tmdb");
        assertQuery(r3, "type", "movie");
        assertQuery(r3, "id", "a b/c");
        assertEquals("沙丘2", d.title);
        assertEquals(166, d.runtime);
        assertEquals(2, d.genres.size());
        assertEquals("提莫西", d.cast.get(0).name);
        assertEquals("沙丘", d.similar.get(0).title);
    }

    // ---------------- resources / transfer ----------------

    @Test
    public void resourcesFindLinkTransferAndOffline() throws Exception {
        Models.FindResourcesRequest fr = new Models.FindResourcesRequest("沙丘2", "Dune: Part Two", 2024, 693134, "movie");
        ok("{\"title\":\"沙丘2\",\"query\":\"Dune Part Two\",\"firstResourceId\":88,\"cached\":false,"
                + "\"requests\":{\"search\":1,\"resources\":2,\"access\":1,\"login\":1},"
                + "\"candidates\":[{\"score\":0.95,\"allCount\":5,\"total115\":1,\"totalMagnet\":2,\"totalEd2k\":2,\"checked\":true,"
                + "\"movie\":{\"id\":10,\"title\":\"沙丘2\",\"movie_type\":\"movie\",\"movie_type_display\":\"电影\",\"tmdb_id\":\"693134\",\"release_year\":2024,\"region\":\"美国\"},"
                + "\"resources\":[{\"id\":88,\"resource_type\":\"115\",\"resource_type_display\":\"115网盘\",\"share_link\":\"https://115.com/s/x\",\"extraction_code\":\"ab\",\"file_size\":\"20.5 GB\",\"in_library\":true,\"in_library_exact\":false,\"in_library_note\":\"已入库\",\"priority\":{\"score\":95,\"resolution\":\"2160p\",\"tags\":[\"HDR\"]}}]}]}");
        Models.FindResult res = api.findResources(fr);
        RecordedRequest r1 = take();
        assertEquals("POST", r1.getMethod());
        assertEquals("/api/resources/find", r1.getRequestUrl().encodedPath());
        JsonObject b1 = body(r1);
        assertEquals("沙丘2", b1.get("title").getAsString());
        assertEquals("Dune: Part Two", b1.get("originalTitle").getAsString());
        assertEquals(2024, b1.get("year").getAsInt());
        assertEquals(693134, b1.get("tmdbId").getAsInt());
        assertEquals("movie", b1.get("mediaType").getAsString());
        assertEquals(88, res.firstResourceId);
        assertFalse(res.cached);
        assertEquals(5, res.requests.total());
        Models.Resource r = res.candidates.get(0).resources.get(0);
        assertEquals("115", r.kind());
        assertTrue(r.inLibrary);
        assertEquals("已入库", r.inLibraryNote);
        assertEquals("ab", r.extractionCode);
        assertEquals(95, r.priority.score);
        assertEquals("电影", res.candidates.get(0).movie.movieTypeDisplay);

        ok("{\"ok\":true,\"link\":\"https://115.com/s/x\",\"extractionCode\":\"ab\",\"access\":3}");
        Models.LinkResponse link = api.resourceLink(88);
        RecordedRequest r2 = take();
        assertEquals("POST", r2.getMethod());
        assertEquals("/api/resources/link", r2.getRequestUrl().encodedPath());
        assertEquals(88, body(r2).get("resourceId").getAsInt());
        assertTrue(link.ok);
        assertEquals("https://115.com/s/x", link.link);
        assertEquals("ab", link.extractionCode);
        assertEquals(3, link.access);

        Models.TransferRequest req = new Models.TransferRequest();
        req.shareLink = "https://115.com/s/x";
        req.receiveCode = "ab";
        req.title = "沙丘2";
        req.mediaType = "movie";
        req.tmdbId = 693134;
        req.resourceId = 88;
        req.year = 2024;
        ok("{\"ok\":true,\"folder\":\"沙丘2 (2024)\",\"panPath\":\"/MetaStream/电影/沙丘2\",\"category\":\"电影\",\"mount\":\"MetaStream\","
                + "\"completed\":true,\"watching\":false,\"count\":1,\"updated\":1,\"mergedGroups\":0,\"versionFiles\":0,"
                + "\"items\":[{\"id\":\"lib-1\",\"fileName\":\"Dune.Part.Two.2024.2160p.mkv\",\"size\":22000000000,\"strmPath\":\"/data/strm/电影/沙丘2.strm\",\"title\":\"沙丘2\"}]}");
        Models.TransferResponse tr = api.transfer(req);
        RecordedRequest r3 = take();
        assertEquals("POST", r3.getMethod());
        assertEquals("/api/transfer", r3.getRequestUrl().encodedPath());
        JsonObject b3 = body(r3);
        assertEquals("https://115.com/s/x", b3.get("shareLink").getAsString());
        assertEquals("ab", b3.get("receiveCode").getAsString());
        assertEquals(88, b3.get("resourceId").getAsInt());
        assertEquals(693134, b3.get("tmdbId").getAsInt());
        assertEquals("movie", b3.get("mediaType").getAsString());
        assertFalse(b3.has("magnet"));
        assertTrue(tr.ok);
        assertTrue(tr.completed);
        assertEquals("沙丘2 (2024)", tr.folder);
        assertEquals(1, tr.items.size());
        assertEquals("lib-1", tr.items.get(0).id);
        assertEquals(22000000000L, tr.items.get(0).size);
        assertEquals("/data/strm/电影/沙丘2.strm", tr.items.get(0).strmPath);

        Models.TransferRequest cloud = new Models.TransferRequest();
        cloud.title = "沙丘2";
        cloud.magnet = "magnet:?xt=urn:btih:abc";
        ok("{\"ok\":true,\"completed\":false,\"watching\":true,\"message\":\"已加入云下载\"}");
        Models.TransferResponse pushed = api.offlinePush(cloud);
        RecordedRequest r4 = take();
        assertEquals("POST", r4.getMethod());
        assertEquals("/api/offline/push", r4.getRequestUrl().encodedPath());
        JsonObject b4 = body(r4);
        assertEquals("magnet:?xt=urn:btih:abc", b4.get("magnet").getAsString());
        assertFalse("empty shareLink is still serialized as empty string", b4.get("shareLink").getAsString().contains("magnet"));
        assertFalse(pushed.completed);
        assertTrue(pushed.watching);
    }

    // ---------------- subtitles ----------------

    @Test
    public void subtitlesSearchDownloadAndFetchUrl() throws Exception {
        ok("{\"keyConfigured\":true,\"total\":1,\"results\":[{\"fileId\":99,\"fileName\":\"Dune.2024.srt\",\"lang\":\"zh-CN\",\"langLabel\":\"简体中文\","
                + "\"downloads\":1200,\"ratings\":8.5,\"fps\":23.976,\"hd\":true,\"year\":2024,\"release\":\"Dune.2024.2160p.WEB-DL\"}]}");
        Models.SubSearchResponse sr = api.subSearch("id 1", "auto", "zh-CN,en", " Dune ");
        RecordedRequest r1 = take();
        assertEquals("GET", r1.getMethod());
        assertEquals("/api/play/id%201/subtitles/search", r1.getRequestUrl().encodedPath());
        assertQuery(r1, "mode", "auto");
        assertQuery(r1, "lang", "zh-CN,en");
        assertQuery(r1, "q", " Dune ");
        assertTrue(sr.keyConfigured);
        assertEquals(1, sr.total);
        assertEquals(99L, sr.results.get(0).fileId);
        assertEquals("简体中文", sr.results.get(0).langLabel);
        assertEquals(1200, sr.results.get(0).downloads);
        assertEquals(23.976, sr.results.get(0).fps, 1e-9);
        assertTrue(sr.results.get(0).hd);
        assertEquals(2024, sr.results.get(0).year);

        ok("{\"keyConfigured\":true,\"total\":0,\"results\":[]}");
        api.subSearch("id1", "", "", null);
        RecordedRequest r2 = take();
        assertEquals("/api/play/id1/subtitles/search", r2.getRequestUrl().encodedPath());
        assertEquals(0, r2.getRequestUrl().querySize());

        ok("{\"fileName\":\"Dune.srt\",\"data\":\"eA==\",\"remaining\":4}");
        Models.SubtitleData dl = api.subDownload(99L);
        RecordedRequest r3 = take();
        assertEquals("POST", r3.getMethod());
        assertEquals("/api/subtitles/download", r3.getRequestUrl().encodedPath());
        assertEquals(99L, body(r3).get("fileId").getAsLong());
        assertEquals("Dune.srt", dl.fileName);
        assertEquals("eA==", dl.data);

        ok("{\"fileName\":\"web.srt\",\"data\":\"eQ==\"}");
        Models.SubtitleData fu = api.subFetchUrl("https://sub.example/a.zip");
        RecordedRequest r4 = take();
        assertEquals("POST", r4.getMethod());
        assertEquals("/api/subtitles/fetch-url", r4.getRequestUrl().encodedPath());
        assertEquals("https://sub.example/a.zip", body(r4).get("url").getAsString());
        assertEquals("web.srt", fu.fileName);
    }

    // ---------------- library ----------------

    @Test
    public void libraryListStatusDeleteProgressStrmMergeVersions() throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("type", "all");
        q.put("sort", "added");
        q.put("page", "1");
        q.put("pageSize", "24");
        q.put("q", "沙丘");
        ok("{\"items\":[{\"id\":\"m1\",\"title\":\"沙丘2\",\"mediaType\":\"movie\",\"year\":2024,\"size\":100,\"episodeCount\":0,\"versionCount\":2,"
                + "\"versions\":[{\"id\":\"v2\",\"fileName\":\"2160p.mkv\",\"resolution\":\"2160p\",\"score\":90}]}],"
                + "\"total\":1,\"page\":1,\"pageSize\":24,\"totalPages\":1,\"counts\":{\"movie\":1,\"tv\":0},\"strmDir\":\"/data/strm\",\"metaPending\":false}");
        Models.LibraryResponse lib = api.library(q);
        RecordedRequest r1 = take();
        assertEquals("GET", r1.getMethod());
        assertEquals("/api/library", r1.getRequestUrl().encodedPath());
        assertQuery(r1, "type", "all");
        assertQuery(r1, "sort", "added");
        assertQuery(r1, "page", "1");
        assertQuery(r1, "pageSize", "24");
        assertQuery(r1, "q", "沙丘");
        assertEquals(1, lib.total);
        assertEquals(Integer.valueOf(1), lib.counts.get("movie"));
        assertEquals("/data/strm", lib.strmDir);
        assertEquals(2, lib.items.get(0).versionCount);
        assertEquals("2160p", lib.items.get(0).versions.get(0).resolution);

        ok("{\"tmdb\":[\"movie:550\"],\"titles\":[\"沙丘2\"],\"titleYears\":[\"沙丘2|2024\"]}");
        Models.LibStatus ls = api.libraryStatus();
        RecordedRequest r2 = take();
        assertEquals("GET", r2.getMethod());
        assertEquals("/api/library/status", r2.getRequestUrl().encodedPath());
        assertTrue(ls.tmdb.contains("movie:550"));
        assertTrue(ls.titles.contains("沙丘2"));

        ok("{\"ok\":true,\"deleted\":2}");
        JsonObject del = api.deleteLibraryBatch(Arrays.asList("m1", "m2"), true);
        RecordedRequest r3 = take();
        assertEquals("POST", r3.getMethod());
        assertEquals("/api/library/delete", r3.getRequestUrl().encodedPath());
        JsonObject b3 = body(r3);
        assertEquals(2, b3.getAsJsonArray("ids").size());
        assertEquals("m2", b3.getAsJsonArray("ids").get(1).getAsString());
        assertTrue(b3.get("deletePan").getAsBoolean());
        assertTrue(del.get("ok").getAsBoolean());

        ok("{}");
        api.saveProgress("id 1", 12.5, 100.0);
        RecordedRequest r4 = take();
        assertEquals("POST", r4.getMethod());
        assertEquals("/api/library/id%201/progress", r4.getRequestUrl().encodedPath());
        JsonObject b4 = body(r4);
        assertEquals(12.5, b4.get("pos").getAsDouble(), 1e-9);
        assertEquals(100.0, b4.get("duration").getAsDouble(), 1e-9);

        ok("{\"ok\":true,\"path\":\"/data/strm/m1.strm\"}");
        JsonObject strm = api.makeStrm("m1");
        RecordedRequest r5 = take();
        assertEquals("POST", r5.getMethod());
        assertEquals("/api/library/m1/strm", r5.getRequestUrl().encodedPath());
        assertEquals("{}", r5.getBody().readUtf8());
        assertTrue(strm.get("ok").getAsBoolean());

        ok("{\"ok\":true,\"merged\":2}");
        api.mergeVersions();
        RecordedRequest r6 = take();
        assertEquals("POST", r6.getMethod());
        assertEquals("/api/library/merge-versions", r6.getRequestUrl().encodedPath());
        assertEquals("{}", r6.getBody().readUtf8());

        ok("{\"itemId\":\"m1\",\"title\":\"沙丘2\",\"count\":2,\"versions\":[{\"id\":\"a\",\"fileName\":\"a.mkv\"},{\"id\":\"b\",\"fileName\":\"b.mkv\"}]}");
        List<Models.LibVersion> versions = api.versions("m1");
        RecordedRequest r7 = take();
        assertEquals("GET", r7.getMethod());
        assertEquals("/api/library/m1/versions", r7.getRequestUrl().encodedPath());
        assertEquals(2, versions.size());
        assertEquals("b", versions.get(1).id);

        ok("{}");
        assertTrue(api.versions("m1").isEmpty());
        take();
    }

    // ---------------- playback ----------------

    @Test
    public void playbackInfoIsoCancelAndUrls() throws Exception {
        ok("{\"id\":\"m1\",\"title\":\"沙丘2\",\"mode\":\"direct\",\"playMode\":\"302\",\"duration\":9360,\"position\":120.5,"
                + "\"directUrl\":\"/api/play/m1/direct\",\"canDirect\":true,\"canRelay\":true,\"toneMap\":true,\"hdr\":\"HDR10\","
                + "\"preferredAudioIndex\":1,\"nextId\":\"m2\",\"probe\":{\"format\":\"mkv\",\"video\":{\"codecName\":\"hevc\"},"
                + "\"audios\":[{\"index\":1,\"codecName\":\"truehd\",\"channels\":8},{\"index\":2,\"codecName\":\"aac\",\"channels\":2}]}}");
        Models.PlayInfo info = api.playInfo("m 1");
        RecordedRequest r1 = take();
        assertEquals("GET", r1.getMethod());
        assertEquals("/api/play/m%201/info", r1.getRequestUrl().encodedPath());
        assertEquals("m1", info.id);
        assertEquals(9360.0, info.duration, 1e-9);
        assertEquals(120.5, info.position, 1e-9);
        assertEquals(1, info.preferredAudioIndex);
        assertEquals("m2", info.nextId);
        assertEquals(2, info.probe.audios.size());
        assertTrue(info.toneMap);

        ok("{}");
        api.isoCancel("m1");
        RecordedRequest r2 = take();
        assertEquals("POST", r2.getMethod());
        assertEquals("/api/play/m1/iso/cancel", r2.getRequestUrl().encodedPath());
        assertEquals("{}", r2.getBody().readUtf8());

        assertEquals(base + "/api/play/m1/stream?t=120&q=1080&mode=transcode&enc=nvenc&aidx=1",
                api.streamUrl("m1", 120, "1080", "transcode", 1, "nvenc"));
        assertEquals(base + "/api/play/m%201/stream?t=0&q=720&mode=relay&aidx=0",
                api.streamUrl("m 1", -5, "720", "relay", -1, ""));
        assertEquals(base + "/api/play/m1/stream?t=0&q=original&mode=remux&aidx=0",
                api.streamUrl("m1", 0, "original", "remux", 0, null));

        assertEquals(base + "/api/play/m1/direct?fresh=1", api.directUrl("m1", true));
        assertEquals(base + "/api/play/m1/direct", api.directUrl("m1", false));
        assertEquals(base + "/api/play/m1/proxy", api.proxyUrl("m1"));

        String frame = api.frameUrl("m1", 65);
        assertTrue(frame.startsWith(base + "/api/play/m1/frame?t=65&k="));
        String k = frame.substring(frame.indexOf("&k=") + 3);
        assertTrue(Long.parseLong(k) > 0);
        String frameNeg = api.frameUrl("m 1", -5);
        assertTrue(frameNeg.startsWith(base + "/api/play/m%201/frame?t=0&k="));
    }

    // ---------------- auto plan ----------------

    @Test
    public void autoPlanEndpoints() throws Exception {
        ok("{\"config\":{\"enabled\":true,\"intervalSec\":120,\"maxPerRun\":4,\"onlyMissing\":false,\"dryRun\":true,"
                + "\"rules\":[{\"id\":\"r1\",\"name\":\"高分新片\",\"source\":\"tmdb\",\"mediaType\":\"movie\",\"maxItems\":3}],"
                + "\"priority\":{\"enabled\":true,\"resolution\":\"2160p\",\"prefer115\":true}},"
                + "\"status\":{\"running\":false,\"total\":10,\"processed\":2,\"transferred\":1,\"skipped\":1,\"failed\":0},\"seenCount\":7}");
        Models.AutoPlanGet gp = api.autoPlan();
        RecordedRequest r1 = take();
        assertEquals("GET", r1.getMethod());
        assertEquals("/api/autoplan", r1.getRequestUrl().encodedPath());
        assertTrue(gp.config.enabled);
        assertEquals(120, gp.config.intervalSec);
        assertEquals(4, gp.config.maxPerRun);
        assertFalse(gp.config.onlyMissing);
        assertTrue(gp.config.dryRun);
        assertEquals(600, gp.config.scanIntervalSec);
        assertEquals(1, gp.config.rules.size());
        Models.AutoPlanRule rule = gp.config.rules.get(0);
        assertEquals("高分新片", rule.name);
        assertEquals(3, rule.maxItems);
        assertEquals("all", rule.category);
        assertEquals("any", rule.kind);
        assertTrue(rule.enabled);
        assertEquals("2160p", gp.config.priority.resolution);
        assertEquals(10, gp.status.total);
        assertEquals(1, gp.status.transferred);
        assertEquals(7, gp.seenCount);

        ok("{\"running\":true,\"stage\":\"transfer\",\"current\":\"沙丘2\",\"queueLen\":3,\"total\":10,\"processed\":4}");
        Models.AutoPlanStatus prog = api.autoPlanProgress();
        RecordedRequest r2 = take();
        assertEquals("GET", r2.getMethod());
        assertEquals("/api/autoplan/progress", r2.getRequestUrl().encodedPath());
        assertTrue(prog.running);
        assertEquals("transfer", prog.stage);
        assertEquals("沙丘2", prog.current);
        assertEquals(3, prog.queueLen);
        assertEquals(4, prog.processed);

        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("enabled", true);
        cfg.put("intervalSec", 90);
        cfg.put("maxPerRun", 2);
        ok("{\"ok\":true}");
        api.saveAutoPlan(cfg);
        RecordedRequest r3 = take();
        assertEquals("POST", r3.getMethod());
        assertEquals("/api/autoplan", r3.getRequestUrl().encodedPath());
        JsonObject b3 = body(r3);
        assertTrue(b3.get("enabled").getAsBoolean());
        assertEquals(90, b3.get("intervalSec").getAsInt());
        assertEquals(2, b3.get("maxPerRun").getAsInt());

        Models.AutoPlanRule newRule = new Models.AutoPlanRule();
        newRule.name = "新剧";
        newRule.mediaType = "tv";
        newRule.year = "2024";
        ok("{\"ok\":true,\"id\":\"r9\"}");
        api.addAutoPlanRule(newRule);
        RecordedRequest r4 = take();
        assertEquals("POST", r4.getMethod());
        assertEquals("/api/autoplan/rules", r4.getRequestUrl().encodedPath());
        JsonObject b4 = body(r4);
        assertEquals("新剧", b4.get("name").getAsString());
        assertEquals("tv", b4.get("mediaType").getAsString());
        assertEquals("2024", b4.get("year").getAsString());
        assertEquals(5, b4.get("maxItems").getAsInt());
        assertEquals("any", b4.get("kind").getAsString());
        assertTrue(b4.get("enabled").getAsBoolean());
        assertEquals("tmdb", b4.get("source").getAsString());

        ok("{\"ok\":true,\"started\":true}");
        api.runAutoPlan();
        RecordedRequest r5 = take();
        assertEquals("POST", r5.getMethod());
        assertEquals("/api/autoplan/run", r5.getRequestUrl().encodedPath());
        assertEquals("{}", r5.getBody().readUtf8());

        ok("{\"ok\":true}");
        api.stopAutoPlan();
        RecordedRequest r6 = take();
        assertEquals("/api/autoplan/stop", r6.getRequestUrl().encodedPath());
        assertEquals("{}", r6.getBody().readUtf8());

        ok("{\"ok\":true}");
        api.clearAutoPlanSeen();
        RecordedRequest r7 = take();
        assertEquals("/api/autoplan/seen/clear", r7.getRequestUrl().encodedPath());
        assertEquals("{}", r7.getBody().readUtf8());
    }

    // ---------------- logs ----------------

    @Test
    public void logsEndpoints() throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("level", "error");
        q.put("category", "http");
        q.put("limit", "50");
        q.put("offset", "0");
        ok("{\"items\":[{\"id\":1,\"time\":\"2024-01-01T00:00:00Z\",\"level\":\"error\",\"category\":\"http\",\"message\":\"boom\",\"status\":500,\"durationMs\":12,\"path\":\"/api/x\"}],"
                + "\"total\":1,\"limit\":50,\"offset\":0,\"stats\":{\"total\":1,\"error24h\":1,\"requests24h\":10},"
                + "\"files\":{\"enabled\":true,\"dir\":\"/logs\",\"totalBytes\":100,\"fileCount\":1,\"files\":[{\"name\":\"app.log\",\"size\":100}]},"
                + "\"config\":{\"level\":\"debug\",\"console\":false,\"file\":true,\"retainDays\":7,\"maxFileMB\":10,\"maxRecords\":500}}");
        Models.LogsResponse lr = api.logs(q);
        RecordedRequest r1 = take();
        assertEquals("GET", r1.getMethod());
        assertEquals("/api/logs", r1.getRequestUrl().encodedPath());
        assertQuery(r1, "level", "error");
        assertQuery(r1, "category", "http");
        assertQuery(r1, "limit", "50");
        assertEquals(1, lr.items.size());
        assertEquals("error", lr.items.get(0).level);
        assertEquals(500, lr.items.get(0).status);
        assertEquals(1, lr.stats.error24h);
        assertEquals("app.log", lr.files.files.get(0).name);
        assertEquals(7, lr.config.retainDays);

        Models.LogConfig cfg = new Models.LogConfig();
        cfg.level = "debug";
        cfg.console = false;
        cfg.retainDays = 7;
        cfg.maxFileMB = 10;
        cfg.maxRecords = 500;
        ok("{\"ok\":true}");
        api.saveLogsConfig(cfg);
        RecordedRequest r2 = take();
        assertEquals("POST", r2.getMethod());
        assertEquals("/api/logs/config", r2.getRequestUrl().encodedPath());
        JsonObject b2 = body(r2);
        assertEquals("debug", b2.get("level").getAsString());
        assertFalse(b2.get("console").getAsBoolean());
        assertTrue(b2.get("file").getAsBoolean());
        assertEquals(7, b2.get("retainDays").getAsInt());
        assertEquals(10, b2.get("maxFileMB").getAsInt());
        assertEquals(500, b2.get("maxRecords").getAsInt());

        ok("{\"ok\":true}");
        api.deleteLogs();
        RecordedRequest r3 = take();
        assertEquals("DELETE", r3.getMethod());
        assertEquals("/api/logs", r3.getRequestUrl().encodedPath());
        assertEquals(0, r3.getBody().size());

        ok("{\"ok\":true}");
        api.rotateLogs();
        RecordedRequest r4 = take();
        assertEquals("POST", r4.getMethod());
        assertEquals("/api/logs/rotate", r4.getRequestUrl().encodedPath());
        assertEquals("{}", r4.getBody().readUtf8());

        assertEquals(base + "/api/logs/export", api.logsExportUrl(null));
        assertEquals(base + "/api/logs/export", api.logsExportUrl(""));
        assertEquals(base + "/api/logs/export?file=a%20b.log", api.logsExportUrl("a b.log"));
    }

    // ---------------- about / transfers ----------------

    @Test
    public void aboutAndTransfers() throws Exception {
        ok("{\"version\":\"0.4.5\",\"goVersion\":\"go1.23\",\"platform\":\"linux/amd64\",\"repo\":\"https://github.com/cvpia/MetaStream\","
                + "\"database\":{\"engine\":\"SQLite\",\"sizeBytes\":1024,\"libraryCount\":5,\"transferCount\":9,\"schemaVersion\":3,\"journalMode\":\"WAL\"},"
                + "\"libraryCount\":5,\"recentTransfers\":[{\"id\":1,\"kind\":\"transfer\",\"title\":\"沙丘2\",\"status\":\"done\",\"itemCount\":1}]}");
        Models.About ab = api.about();
        RecordedRequest r1 = take();
        assertEquals("GET", r1.getMethod());
        assertEquals("/api/about", r1.getRequestUrl().encodedPath());
        assertEquals("0.4.5", ab.version);
        assertEquals("SQLite", ab.database.engine);
        assertEquals(5, ab.database.libraryCount);
        assertEquals(9, ab.database.transferCount);
        assertEquals("沙丘2", ab.recentTransfers.get(0).title);

        ok("{\"items\":[{\"id\":2,\"kind\":\"offline\",\"title\":\"x\",\"status\":\"running\",\"itemCount\":0}],\"count\":1}");
        List<Models.TransferRecord> records = api.transfers(20);
        RecordedRequest r2 = take();
        assertEquals("GET", r2.getMethod());
        assertEquals("/api/transfers", r2.getRequestUrl().encodedPath());
        assertQuery(r2, "limit", "20");
        assertEquals(1, records.size());
        assertEquals("offline", records.get(0).kind);

        ok("{}");
        assertTrue(api.transfers(20).isEmpty());
        take();

        enqueue(500, "{\"error\":\"播放信息不存在\"}");
        try {
            api.playInfo("missing");
            fail("expected ApiException");
        } catch (ApiException e) {
            assertEquals(500, e.status);
            assertEquals("播放信息不存在", e.getMessage());
        }
        take();
    }
}
