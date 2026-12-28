package app.metastream.core;

import static org.junit.Assert.assertArrayEquals;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okio.Buffer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** HTTP client contract: serialization, error mapping, cookies, downloads and uploads. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ApiClientTest {
    private Context ctx;
    private MockWebServer server;
    private ApiClient client;
    private String base;

    @Before
    public void setUp() throws Exception {
        ctx = ApplicationProvider.getApplicationContext();
        ctx.getSharedPreferences("metastream_prefs", Context.MODE_PRIVATE).edit().clear().commit();
        server = new MockWebServer();
        server.start();
        client = new ApiClient(ctx, server.url("/").toString());
        base = client.getServer();
    }

    @After
    public void tearDown() throws Exception {
        server.shutdown();
    }

    private interface Call {
        Object run() throws ApiException;
    }

    private static ApiException error(Call c) {
        try {
            Object o = c.run();
            fail("expected ApiException but got: " + o);
            return null;
        } catch (ApiException e) {
            return e;
        }
    }

    private static MockResponse json(int code, String body) {
        return new MockResponse().setResponseCode(code)
                .setHeader("Content-Type", "application/json; charset=utf-8").setBody(body);
    }

    private RecordedRequest take() throws Exception {
        RecordedRequest r = server.takeRequest(5, TimeUnit.SECONDS);
        assertNotNull("server did not receive a request", r);
        return r;
    }

    // ---------------- URL handling ----------------

    @Test
    public void normalizeServer_addsSchemeAndTrims() {
        assertEquals("http://192.168.1.10:8080", ApiClient.normalizeServer("192.168.1.10:8080"));
        assertEquals("http://example.com:8080", ApiClient.normalizeServer("  http://example.com:8080///  "));
        assertEquals("https://example.com", ApiClient.normalizeServer("https://example.com/"));
        assertEquals("http://host", ApiClient.normalizeServer(" http://host "));

        for (String bad : new String[]{null, "", "   ", "http://", "http://bad host"}) {
            try {
                ApiClient.normalizeServer(bad);
                fail("expected IllegalArgumentException for: " + bad);
            } catch (IllegalArgumentException e) {
                assertNotNull(e.getMessage());
            }
        }
        try {
            ApiClient.normalizeServer("  ");
        } catch (IllegalArgumentException e) {
            assertEquals("请输入服务器地址", e.getMessage());
        }
    }

    @Test
    public void resolve_joinsRelativePathsAndKeepsAbsolute() {
        assertEquals(base + "/api/x", client.resolve("/api/x"));
        assertEquals(base + "/api/x", client.resolve("api/x"));
        assertEquals(base + "/api/x", client.resolve("  /api/x  "));
        assertEquals("https://other.example/x", client.resolve("https://other.example/x"));
        assertEquals("http://other.example/x", client.resolve("http://other.example/x"));
        assertEquals("", client.resolve(""));
        assertEquals("", client.resolve("   "));
        assertEquals("", client.resolve(null));
    }

    @Test
    public void setServer_persistsAcrossInstances() {
        client.setServer("example.com:9000/");
        assertEquals("http://example.com:9000", client.getServer());
        assertEquals("example.com", client.getServerHost());

        ApiClient next = new ApiClient(ctx, "http://127.0.0.1:1");
        assertEquals("http://example.com:9000", next.getServer());
        assertEquals("example.com", next.getServerHost());
    }

    // ---------------- request building ----------------

    @Test
    public void get_encodesQueryAndSetsHeaders() throws Exception {
        server.enqueue(json(200, "{\"ok\":true}"));
        String text = client.call("GET", "/api/search", null, ApiClient.map("q", "星际 穿越", "page", "2"));
        assertEquals("{\"ok\":true}", text);

        RecordedRequest req = take();
        assertEquals("GET", req.getMethod());
        assertEquals("/api/search", req.getRequestUrl().encodedPath());
        assertEquals("星际 穿越", req.getRequestUrl().queryParameter("q"));
        assertEquals("2", req.getRequestUrl().queryParameter("page"));
        assertEquals("q=%E6%98%9F%E9%99%85%20%E7%A9%BF%E8%B6%8A&page=2", req.getRequestUrl().encodedQuery());
        assertEquals("application/json", req.getHeader("Accept"));
        assertTrue(req.getHeader("User-Agent").contains("MetaStream/2.0"));
        assertNull(req.getHeader("Content-Type"));
        assertEquals(0, req.getBody().size());
    }

    @Test
    public void map_skipsNullEntries() {
        Map<String, String> m = ApiClient.map("a", "1", "b", null, null, "x", "c", "3");
        assertEquals(2, m.size());
        assertEquals("1", m.get("a"));
        assertEquals("3", m.get("c"));
    }

    @Test
    public void postPatchDelete_serializeBodiesCorrectly() throws Exception {
        server.enqueue(json(200, "{}"));
        client.call("POST", "/api/transfer", ApiClient.map("resourceId", "88"), null);
        RecordedRequest post = take();
        assertEquals("POST", post.getMethod());
        assertEquals("/api/transfer", post.getRequestUrl().encodedPath());
        assertEquals("application/json; charset=utf-8", post.getHeader("Content-Type"));
        JsonObject body = JsonParser.parseString(post.getBody().readUtf8()).getAsJsonObject();
        assertEquals("88", body.get("resourceId").getAsString());

        server.enqueue(json(200, "{}"));
        client.call("POST", "/api/tmdb/ping", null, null);
        RecordedRequest emptyPost = take();
        assertEquals("POST", emptyPost.getMethod());
        assertEquals("{}", emptyPost.getBody().readUtf8());

        server.enqueue(json(200, "{}"));
        client.call("PATCH", "/api/accounts/u1", ApiClient.map("role", "member"), null);
        RecordedRequest patch = take();
        assertEquals("PATCH", patch.getMethod());
        assertEquals("/api/accounts/u1", patch.getRequestUrl().encodedPath());
        JsonObject patchBody = JsonParser.parseString(patch.getBody().readUtf8()).getAsJsonObject();
        assertEquals("member", patchBody.get("role").getAsString());

        server.enqueue(json(200, "{}"));
        client.call("DELETE", "/api/accounts/u1", null, null);
        RecordedRequest del = take();
        assertEquals("DELETE", del.getMethod());
        assertEquals("/api/accounts/u1", del.getRequestUrl().encodedPath());
        assertEquals(0, del.getBody().size());

        server.enqueue(json(200, "{}"));
        client.call("POST", "/api/raw", "{\"x\":1}", null);
        RecordedRequest raw = take();
        assertEquals("{\"x\":1}", raw.getBody().readUtf8());
    }

    @Test
    public void postJsonAndGetJson_parseObjectsAndWrapBadJson() throws Exception {
        server.enqueue(json(200, "{\"ok\":true,\"count\":3}"));
        JsonObject o = client.postJson("/api/logs/rotate", new JsonObject());
        assertTrue(o.get("ok").getAsBoolean());
        assertEquals(3, o.get("count").getAsInt());
        assertEquals("{}", take().getBody().readUtf8());

        server.enqueue(json(200, "{\"a\":1}"));
        Map<String, String> q = new LinkedHashMap<>();
        q.put("k", "v");
        JsonObject g = client.getJson("/api/thing", q);
        assertEquals(1, g.get("a").getAsInt());
        RecordedRequest gReq = take();
        assertEquals("GET", gReq.getMethod());
        assertEquals("v", gReq.getRequestUrl().queryParameter("k"));

        server.enqueue(new MockResponse().setResponseCode(200).setBody("not-json"));
        ApiException e1 = error(() -> client.postJson("/api/x", new JsonObject()).toString());
        assertEquals("服务器返回格式错误", e1.getMessage());
        assertEquals(500, e1.status);

        server.enqueue(new MockResponse().setResponseCode(200).setBody("[1,2]"));
        ApiException e2 = error(() -> client.getJson("/api/x", null).toString());
        assertEquals("服务器返回格式错误", e2.getMessage());
    }

    @Test
    public void parse_wrapsMalformedPayload() {
        ApiException e = error(() -> client.parse("{bad", Models.UIState.class));
        assertTrue(e.getMessage().startsWith("服务器返回格式错误："));
        assertEquals(500, e.status);
        assertFalse(e.isNetwork());

        Models.UIState ok = client.gson.fromJson("{\"theme\":\"light\"}", Models.UIState.class);
        assertEquals("light", ok.theme);
    }

    // ---------------- error mapping ----------------

    @Test
    public void errorMapping_readsServerMessagesAndFlags() throws Exception {
        AtomicInteger unauthorized = new AtomicInteger();
        client.setOnUnauthorized(unauthorized::incrementAndGet);

        server.enqueue(json(401, "{\"error\":\"请先登录\",\"authRequired\":true}"));
        ApiException e401 = error(() -> client.call("GET", "/api/library", null, null));
        assertEquals(401, e401.status);
        assertEquals("请先登录", e401.getMessage());
        assertTrue(e401.authRequired);
        assertTrue(e401.isAuth());
        assertFalse(e401.isForbidden());
        assertEquals(1, unauthorized.get());
        take();

        server.enqueue(json(401, "{}"));
        ApiException e401b = error(() -> client.call("GET", "/api/library", null, null));
        assertEquals("需要登录才能访问", e401b.getMessage());
        assertTrue(e401b.isAuth());
        assertEquals(2, unauthorized.get());
        take();

        server.enqueue(json(403, "{\"error\":\"仅管理员可操作\",\"forbidden\":true}"));
        ApiException e403 = error(() -> client.call("POST", "/api/accounts", new JsonObject(), null));
        assertEquals(403, e403.status);
        assertEquals("仅管理员可操作", e403.getMessage());
        assertTrue(e403.forbidden);
        assertTrue(e403.isForbidden());
        assertFalse(e403.isAuth());
        assertEquals(2, unauthorized.get());
        take();

        server.enqueue(json(403, "{}"));
        ApiException e403b = error(() -> client.call("POST", "/api/accounts", new JsonObject(), null));
        assertEquals("当前账号无权执行该操作", e403b.getMessage());
        assertTrue(e403b.isForbidden());
        take();

        server.enqueue(new MockResponse().setResponseCode(404).setBody("not here"));
        ApiException e404 = error(() -> client.call("GET", "/api/nope", null, null));
        assertEquals(404, e404.status);
        assertEquals("请求的内容不存在", e404.getMessage());
        take();

        server.enqueue(json(500, "{\"message\":\"内部错误\"}"));
        ApiException e500 = error(() -> client.call("GET", "/api/boom", null, null));
        assertEquals(500, e500.status);
        assertEquals("内部错误", e500.getMessage());
        take();

        server.enqueue(json(500, "{\"error\":\"\",\"message\":\"兜底消息\"}"));
        ApiException e500b = error(() -> client.call("GET", "/api/boom", null, null));
        assertEquals("兜底消息", e500b.getMessage());
        take();

        server.enqueue(new MockResponse().setResponseCode(502).setBody("bad gateway"));
        ApiException e502 = error(() -> client.call("GET", "/api/boom", null, null));
        assertEquals(502, e502.status);
        assertEquals("请求失败 (HTTP 502)", e502.getMessage());
        take();

        server.enqueue(json(401, "{\"error\":\"尚未初始化\",\"setupRequired\":true}"));
        ApiException setup = error(() -> client.call("GET", "/api/bootstrap", null, null));
        assertTrue(setup.setupRequired);
        assertTrue(setup.isAuth());
        assertEquals(3, unauthorized.get());
        take();
    }

    @Test
    public void networkFailure_reportsStatusZero() {
        // Grab a free port, close it, then point the client at it to force a connection refusal.
        int deadPort;
        try (java.net.ServerSocket s = new java.net.ServerSocket(0)) {
            deadPort = s.getLocalPort();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        client.setServer("http://127.0.0.1:" + deadPort);
        ApiException e = error(() -> client.call("GET", "/api/auth/status", null, null));
        assertEquals(0, e.status);
        assertTrue(e.isNetwork());
        assertTrue("message was: " + e.getMessage(), e.getMessage().startsWith("无法连接服务器："));
        assertFalse(e.isAuth());
        assertFalse(e.isForbidden());
    }

    // ---------------- bytes / download / upload ----------------

    @Test
    public void getBytesAndDownloadTo_streamDataAndMapErrors() throws Exception {
        byte[] payload = new byte[128 * 1024];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) (i * 31);

        server.enqueue(new MockResponse().setResponseCode(200).setBody(new Buffer().write(payload)));
        byte[] got = client.getBytes("/api/play/m1/frame?t=5");
        assertArrayEquals(payload, got);
        RecordedRequest frameReq = take();
        assertEquals("GET", frameReq.getMethod());
        assertEquals("/api/play/m1/frame", frameReq.getRequestUrl().encodedPath());
        assertEquals("5", frameReq.getRequestUrl().queryParameter("t"));

        server.enqueue(json(404, "{\"error\":\"无截图\"}"));
        ApiException e = error(() -> {
            client.getBytes("/api/play/m1/frame?t=9");
            return "unexpected";
        });
        assertEquals(404, e.status);
        assertEquals("无截图", e.getMessage());
        take();

        File dest = new File(new File(ctx.getCacheDir(), "dl/nested"), "data.bin");
        server.enqueue(new MockResponse().setResponseCode(200).setBody(new Buffer().write(payload)));
        client.downloadTo("/api/download/file", dest);
        assertTrue(dest.exists());
        assertArrayEquals(payload, Files.readAllBytes(dest.toPath()));
        take();

        File missing = new File(ctx.getCacheDir(), "dl/nested/missing.bin");
        server.enqueue(json(500, "{\"error\":\"磁盘已满\"}"));
        ApiException de = error(() -> {
            client.downloadTo("/api/download/file", missing);
            return "unexpected";
        });
        assertEquals(500, de.status);
        assertEquals("磁盘已满", de.getMessage());
        assertFalse(missing.exists());
    }

    @Test
    public void uploadBackground_sendsMultipartWithDetectedMimeType() throws Exception {
        String[] names = {"bg.png", "bg.jpg", "bg.webp", "bg.gif"};
        String[] mimes = {"image/png", "image/jpeg", "image/webp", "image/gif"};
        for (int i = 0; i < names.length; i++) {
            File f = new File(ctx.getCacheDir(), names[i]);
            Files.write(f.toPath(), new byte[]{1, 2, 3, 4});
            server.enqueue(json(200, "{\"ok\":true,\"bgImage\":\"/api/settings/ui/background?v=" + i + "\","
                    + "\"ui\":{\"theme\":\"dark\",\"accent\":\"#00c8a0\",\"bgColor\":\"\",\"bgImage\":\"/api/settings/ui/background?v=" + i + "\"}}"));
            Models.BackgroundUploadResponse resp = client.uploadBackground(f);
            assertTrue(resp.ok);
            assertEquals("/api/settings/ui/background?v=" + i, resp.bgImage);
            assertNotNull(resp.ui);
            assertEquals(resp.bgImage, resp.ui.bgImage);

            RecordedRequest req = take();
            assertEquals("POST", req.getMethod());
            assertEquals("/api/settings/ui/background", req.getRequestUrl().encodedPath());
            assertTrue(req.getHeader("Content-Type").startsWith("multipart/form-data; boundary="));
            String body = req.getBody().readUtf8();
            assertTrue(body.contains("Content-Disposition: form-data; name=\"file\"; filename=\"" + names[i] + "\""));
            assertTrue(body.contains("Content-Type: " + mimes[i]));
        }

        File bad = new File(ctx.getCacheDir(), "big.png");
        Files.write(bad.toPath(), new byte[]{9});
        server.enqueue(json(413, "{\"error\":\"文件过大\"}"));
        ApiException e = error(() -> client.uploadBackground(bad));
        assertEquals(413, e.status);
        assertEquals("文件过大", e.getMessage());
        take();

        server.enqueue(new MockResponse().setResponseCode(200).setBody(""));
        ApiException empty = error(() -> client.uploadBackground(bad));
        assertTrue(empty.getMessage().startsWith("服务器返回格式错误") || empty.getMessage().contains("上传响应为空"));
    }

    // ---------------- cookies ----------------

    @Test
    public void cookiePersistence_reusesSessionAcrossClients() throws Exception {
        server.enqueue(json(200, "{\"ok\":true}").addHeader("Set-Cookie", "ms_session=sess-1; Path=/; HttpOnly"));
        client.call("POST", "/api/auth/login", ApiClient.map("username", "admin"), null);
        take();
        String cookie = client.cookieHeaders().get("Cookie");
        assertNotNull(cookie);
        assertTrue(cookie.contains("ms_session=sess-1"));

        ApiClient second = new ApiClient(ctx, server.url("/").toString());
        String restored = second.cookieHeaders().get("Cookie");
        assertNotNull("cookie should survive client restart", restored);
        assertTrue(restored.contains("ms_session=sess-1"));

        server.enqueue(json(200, "{}"));
        second.call("GET", "/api/auth/status", null, null);
        RecordedRequest withCookie = take();
        assertTrue(withCookie.getHeader("Cookie").contains("ms_session=sess-1"));

        second.clearCookies();
        assertFalse(second.cookieHeaders().containsKey("Cookie"));
        server.enqueue(json(200, "{}"));
        second.call("GET", "/api/auth/status", null, null);
        RecordedRequest noCookie = take();
        assertNull(noCookie.getHeader("Cookie"));
    }

    @Test
    public void clearAllCookies_wipesEveryStoredHost() throws Exception {
        server.enqueue(json(200, "{}").addHeader("Set-Cookie", "ms_session=abc; Path=/"));
        client.call("POST", "/api/auth/login", new JsonObject(), null);
        take();
        assertTrue(client.cookieHeaders().get("Cookie").contains("ms_session=abc"));

        client.clearAllCookies();
        assertFalse(client.cookieHeaders().containsKey("Cookie"));
        Map<String, ?> all = ctx.getSharedPreferences("metastream_prefs", Context.MODE_PRIVATE).getAll();
        for (String k : all.keySet()) {
            assertFalse("cookie key still present: " + k, k.startsWith("cookies_"));
        }
    }

    @Test
    public void safeMessage_fallsBackToClassName() {
        assertEquals("boom", ApiClient.safeMessage(new RuntimeException("boom")));
        assertEquals("NullPointerException", ApiClient.safeMessage(new NullPointerException()));
    }
}
