package app.metastream.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class LocalModeTest {
    private Context ctx;
    private MockWebServer cue;
    private CueGateway gateway;
    private LocalEngine engine;
    private File strmDir;

    @Before
    public void setUp() throws Exception {
        ctx = ApplicationProvider.getApplicationContext();
        ctx.getSharedPreferences("metastream_prefs", Context.MODE_PRIVATE).edit().clear().commit();
        ctx.getSharedPreferences("metastream_local115", Context.MODE_PRIVATE).edit().clear().commit();
        cue = new MockWebServer();
        cue.start();
        strmDir = new File(ctx.getCacheDir(), "local-strm");
        gateway = new CueGateway();
        gateway.setMirrors(cue.url("/").toString());
        engine = new LocalEngine(ctx, gateway, new Local115(ctx), new LocalStore(ctx));
        engine.configure("http://192.168.31.178:8080", "strm-key", strmDir.getAbsolutePath(), cue.url("/").toString(), "", "MetaStream");
        // Keep unit tests offline: the built-in PanSou host must not be contacted unless a test opts in.
        engine.store().kvSet("pansou_disabled", "1");
    }

    @After
    public void tearDown() throws Exception {
        cue.shutdown();
    }

    @Test
    public void cueGatewaySearchAndResolve() throws Exception {
        cue.enqueue(new MockResponse().setBody("{\"items\":[{\"title\":\"沙丘\",\"name\":\"沙丘 2021 2160p\",\"year\":2021,\"resolution\":2160,\"size\":1000,\"ref\":\"ref-1\"}]}"));
        cue.enqueue(new MockResponse().setBody("{\"magnet\":\"magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567\"}"));
        java.util.List<CueGateway.Item> items = gateway.search("沙丘");
        assertEquals(1, items.size());
        assertEquals("ref-1", items.get(0).ref);
        RecordedRequest req = cue.takeRequest(2, TimeUnit.SECONDS);
        assertEquals("/v1/search", req.getPath());
        assertEquals("沙丘", JsonParser.parseString(req.getBody().readUtf8()).getAsJsonObject().get("query").getAsString());
        String mag = gateway.resolve("ref-1");
        assertTrue(mag.startsWith("magnet:?xt=urn:btih:"));
        assertEquals("/v1/resolve", cue.takeRequest(2, TimeUnit.SECONDS).getPath());
    }

    @Test
    public void cueGatewayFallbackMirror() throws Exception {
        MockWebServer primary = new MockWebServer();
        MockWebServer backup = new MockWebServer();
        primary.start();
        backup.start();
        primary.enqueue(new MockResponse().setResponseCode(503));
        backup.enqueue(new MockResponse().setBody("{\"items\":[{\"title\":\"备用\",\"ref\":\"r2\"}]}"));
        CueGateway gw = new CueGateway();
        gw.configure(primary.url("/").toString(), "");
        gw.setMirrors(backup.url("/").toString().replaceAll("/+$", ""));
        java.util.List<CueGateway.Item> items = gw.search("备用");
        assertEquals(1, items.size());
        assertEquals("r2", items.get(0).ref);
        assertEquals("/v1/search", backup.takeRequest(2, TimeUnit.SECONDS).getPath());
        primary.shutdown();
        backup.shutdown();
    }

    @Test
    public void localEngineFindAndLink() throws Exception {
        cue.enqueue(new MockResponse().setBody("{\"items\":[{\"title\":\"沙丘\",\"name\":\"沙丘 2160p REMUX\",\"year\":2021,\"resolution\":2160,\"size\":50000000000,\"ref\":\"opaque\"}]}"));
        cue.enqueue(new MockResponse().setBody("{\"magnet\":\"magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567\"}"));
        JsonObject body = new JsonObject();
        body.addProperty("title", "沙丘");
        String findJson = engine.handle("POST", "/api/resources/find", body.toString(), null);
        JsonObject find = JsonParser.parseString(findJson).getAsJsonObject();
        JsonArray resources = find.getAsJsonArray("candidates").get(0).getAsJsonObject().getAsJsonArray("resources");
        assertEquals(1, resources.size());
        assertEquals("opaque", resources.get(0).getAsJsonObject().get("access_ticket").getAsString());
        assertEquals("/v1/search", cue.takeRequest(2, TimeUnit.SECONDS).getPath());

        JsonObject linkBody = new JsonObject();
        linkBody.addProperty("resourceId", 1);
        linkBody.addProperty("shareLink", "");
        // Engine resolves by accessTicket when explicit link is empty and ref is provided.
        JsonObject resolveBody = new JsonObject();
        resolveBody.addProperty("ref", "opaque");
        JsonObject link = JsonParser.parseString(engine.handle("POST", "/api/resources/link", resolveBody, null)).getAsJsonObject();
        assertTrue(link.get("link").getAsString().startsWith("magnet:?xt=urn:btih:"));

        // Android detail screens call /api/resources/link with resourceId only.
        cue.enqueue(new MockResponse().setBody("{\"magnet\":\"magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567\"}"));
        JsonObject byId = new JsonObject();
        byId.addProperty("resourceId", 1);
        JsonObject link2 = JsonParser.parseString(engine.handle("POST", "/api/resources/link", byId, null)).getAsJsonObject();
        assertTrue(link2.get("link").getAsString().startsWith("magnet:?xt=urn:btih:"));
        assertEquals("/v1/resolve", cue.takeRequest(2, TimeUnit.SECONDS).getPath());
    }

    @Test
    public void localEngineLibraryContract() throws Exception {
        LocalStore store = new LocalStore(ctx);
        store.clear();
        LocalStore.Item a = new LocalStore.Item();
        a.id = "a1"; a.title = "沙丘"; a.fileName = "Dune.mkv"; a.mediaType = "movie"; a.addedAt = 2000; a.status = "finished";
        LocalStore.Item b = new LocalStore.Item();
        b.id = "b1"; b.title = "星际穿越"; b.fileName = "Interstellar.mkv"; b.mediaType = "movie"; b.addedAt = 1000; b.status = "downloading";
        LocalStore.Item c = new LocalStore.Item();
        c.id = "c1"; c.title = "黑镜"; c.fileName = "BlackMirror.mkv"; c.mediaType = "tv"; c.addedAt = 3000; c.status = "finished";
        store.upsert(a); store.upsert(b); store.upsert(c);

        JsonObject all = JsonParser.parseString(engine.handle("GET", "/api/library", null,
                ApiClient.map("type", "all", "q", "", "page", "1", "pageSize", "24", "sort", "added"))).getAsJsonObject();
        assertEquals(3, all.get("total").getAsInt());
        assertEquals(3, all.getAsJsonObject("counts").get("all").getAsInt());
        assertEquals(1, all.getAsJsonObject("counts").get("tv").getAsInt());
        assertEquals("c1", all.getAsJsonArray("items").get(0).getAsJsonObject().get("id").getAsString());

        JsonObject filtered = JsonParser.parseString(engine.handle("GET", "/api/library", null,
                ApiClient.map("type", "movie", "q", "沙丘"))).getAsJsonObject();
        assertEquals(1, filtered.get("total").getAsInt());
        assertEquals("沙丘", filtered.getAsJsonArray("items").get(0).getAsJsonObject().get("title").getAsString());

        JsonObject status = JsonParser.parseString(engine.handle("GET", "/api/library/status", null, null)).getAsJsonObject();
        assertEquals(3, status.getAsJsonArray("titles").size());

        JsonObject delBody = new JsonObject();
        delBody.add("ids", new JsonArray());
        delBody.getAsJsonArray("ids").add("b1");
        JsonObject del = JsonParser.parseString(engine.handle("POST", "/api/library/delete", delBody, null)).getAsJsonObject();
        assertEquals(1, del.get("removed").getAsInt());
        assertEquals(2, store.listAll().size());
    }

    @Test
    public void localEngineWritesStrmWithServer302Url() throws Exception {
        LocalStore.Item item = new LocalStore.Item();
        item.id = "0123456789abcdef0123456789abcdef01234567";
        item.title = "沙丘 (2021)";
        item.fileName = "Dune.2021.2160p.mkv";
        item.panPath = "/MetaStream/电影/外语电影/沙丘 (2021)/Dune.2021.2160p.mkv";
        item.status = "finished";
        engine.writeStrm(item);
        assertTrue(item.strmPath.endsWith(".strm"));
        String content = new String(Files.readAllBytes(new File(item.strmPath).toPath()), StandardCharsets.UTF_8).trim();
        assertTrue(content.startsWith("http://192.168.31.178:8080/api/play/raw/direct?path="));
        assertTrue(content.contains("&key=strm-key"));
        assertTrue(content.contains("%E6%B2%99%E4%B8%98"));
    }

    @Test
    public void apiClientRoutesToLocalEngine() throws Exception {
        ApiClient client = new ApiClient(ctx, "http://192.168.31.178:8080");
        client.setLocalMode(true, ctx);
        assertTrue(client.isLocalMode());
        JsonObject status = client.getJson("/api/auth/status", null);
        assertTrue(status.get("authenticated").getAsBoolean());
        JsonObject boot = client.getJson("/api/bootstrap", null);
        assertEquals(CueGateway.PRIMARY, boot.getAsJsonObject("cue").get("primary").getAsString());
        assertEquals(CueGateway.FALLBACK, boot.getAsJsonObject("cue").get("fallback").getAsString());
        client.setLocalMode(false, ctx);
        assertFalse(client.isLocalMode());
    }

    @Test
    public void helpers() {
        assertEquals("abcdef0123456789abcdef0123456789abcdef01",
                LocalEngine.infoHash("magnet:?xt=urn:btih:ABCDEF0123456789abcdef0123456789ABCDEF01"));
        assertEquals("沙丘 2021", LocalEngine.safeName("沙丘:2021?"));
    }

    // ---- PanSou ----

    @Test
    public void pansouClientSearchAndHealth() throws Exception {
        MockWebServer ps = new MockWebServer();
        ps.start();
        ps.enqueue(new MockResponse().setBody("{\"status\":\"ok\",\"plugin_count\":3}"));
        ps.enqueue(new MockResponse().setBody("{\"code\":0,\"message\":\"success\",\"data\":{\"total\":2,\"merged_by_type\":{\"115\":["
                + "{\"url\":\"https://115.com/s/swabc?password=xy12\",\"note\":\"沙丘 2021 4K\",\"source\":\"tg:chan\"},"
                + "{\"url\":\"https://pan.quark.cn/s/zzz\",\"note\":\"other\"}]}}}"));
        PansouClient c = new PansouClient(ps.url("/").toString(), "tok");
        c.health();
        RecordedRequest h = ps.takeRequest(2, TimeUnit.SECONDS);
        assertEquals("/api/health", h.getPath());
        assertEquals("Bearer tok", h.getHeader("Authorization"));
        java.util.List<PansouClient.Item> items = c.search115("沙丘");
        assertEquals(1, items.size());
        assertEquals("https://115.com/s/swabc?password=xy12", items.get(0).url);
        assertEquals("xy12", items.get(0).password);
        assertEquals("沙丘 2021 4K", items.get(0).note);
        RecordedRequest sr = ps.takeRequest(2, TimeUnit.SECONDS);
        assertEquals("/api/search", sr.getPath());
        JsonObject body = JsonParser.parseString(sr.getBody().readUtf8()).getAsJsonObject();
        assertEquals("沙丘", body.get("kw").getAsString());
        assertEquals("merge", body.get("res").getAsString());
        assertEquals("115", body.getAsJsonArray("cloud_types").get(0).getAsString());
        ps.shutdown();
    }

    @Test
    public void pansouHealthFallsBackToSearch() throws Exception {
        MockWebServer ps = new MockWebServer();
        ps.start();
        ps.enqueue(new MockResponse().setResponseCode(404));
        ps.enqueue(new MockResponse().setBody("{\"code\":0,\"message\":\"success\",\"data\":{\"total\":0,\"merged_by_type\":{}}}"));
        PansouClient c = new PansouClient(ps.url("/").toString(), "");
        c.health();
        assertEquals("/api/health", ps.takeRequest(2, TimeUnit.SECONDS).getPath());
        assertEquals("/api/search", ps.takeRequest(2, TimeUnit.SECONDS).getPath());
        ps.shutdown();

        // A static SPA answers /api/health with HTML: must also fall back to /api/search.
        MockWebServer spa = new MockWebServer();
        spa.start();
        spa.enqueue(new MockResponse().setBody("<html>index</html>"));
        spa.enqueue(new MockResponse().setBody("{\"code\":0,\"data\":{\"merged_by_type\":{}}}"));
        new PansouClient(spa.url("/").toString(), "").health();
        assertEquals("/api/health", spa.takeRequest(2, TimeUnit.SECONDS).getPath());
        assertEquals("/api/search", spa.takeRequest(2, TimeUnit.SECONDS).getPath());
        spa.shutdown();
    }

    @Test
    public void pansouBaseAndShareLinkParsing() {
        assertEquals("https://so.252035.xyz", PansouClient.effectiveBase("", false));
        assertEquals("https://pansou.example.com", PansouClient.effectiveBase("https://pansou.example.com/", false));
        assertEquals("", PansouClient.effectiveBase("https://pansou.example.com", true));
        assertEquals("", PansouClient.effectiveBase("not-a-url", false).replace(PansouClient.DEFAULT_BASE_URL, ""));

        assertTrue(PansouClient.is115Link("https://115.com/s/swabc?password=xy12"));
        assertTrue(PansouClient.is115Link("https://115cdn.com/s/swabc"));
        assertFalse(PansouClient.is115Link("https://pan.quark.cn/s/abc"));
        assertEquals("xy12", PansouClient.passwordFromUrl("https://115.com/s/swabc?password=xy12"));

        String[] a = PansouClient.parseShareLink("https://115.com/s/sw8k3x?password=ab12", "");
        assertEquals("sw8k3x", a[0]);
        assertEquals("ab12", a[1]);
        String[] b = PansouClient.parseShareLink("https://115.com/s/sw8k3x-ab12", "");
        assertEquals("sw8k3x", b[0]);
        assertEquals("", b[1]);
        String[] raw = PansouClient.parseShareLink("sw8k3x-ab12", "");
        assertEquals("sw8k3x", raw[0]);
        assertEquals("ab12", raw[1]);
        String[] c = PansouClient.parseShareLink("https://115.com/s/sw8k3x", "cd34");
        assertEquals("cd34", c[1]);
    }

    @Test
    public void localEngineMergesCueAndPansou() throws Exception {
        MockWebServer ps = new MockWebServer();
        ps.start();
        ps.enqueue(new MockResponse().setBody("{\"code\":0,\"data\":{\"merged_by_type\":{\"115\":["
                + "{\"url\":\"https://115.com/s/sw9?password=abcd\",\"note\":\"沙丘 2021 4K 原盘\",\"source\":\"tg:chan\"}]}}}"));
        engine.setPansou(new PansouClient(ps.url("/").toString(), ""));
        cue.enqueue(new MockResponse().setBody("{\"items\":[{\"title\":\"沙丘\",\"name\":\"沙丘 2160p REMUX\",\"year\":2021,\"resolution\":2160,\"size\":50000000000,\"ref\":\"opaque\"}]}"));
        JsonObject body = new JsonObject();
        body.addProperty("title", "沙丘");
        JsonObject find = JsonParser.parseString(engine.handle("POST", "/api/resources/find", body.toString(), null)).getAsJsonObject();
        JsonArray resources = find.getAsJsonArray("candidates").get(0).getAsJsonObject().getAsJsonArray("resources");
        assertEquals(2, resources.size());
        assertEquals("magnet", resources.get(0).getAsJsonObject().get("resource_type").getAsString());
        JsonObject pr = resources.get(1).getAsJsonObject();
        assertEquals("115", pr.get("resource_type").getAsString());
        assertEquals("https://115.com/s/sw9?password=abcd", pr.get("share_link").getAsString());
        assertEquals("abcd", pr.get("extraction_code").getAsString());
        assertEquals("PanSou", pr.get("added_by").getAsString());
        assertEquals(2, pr.get("id").getAsInt());
        ps.shutdown();
    }

    @Test
    public void localLibraryMergesMovieVersionsAndFoldsSeriesEpisodes() throws Exception {
        engine.store().clear();
        long now = System.currentTimeMillis();

        LocalStore.Item v1 = new LocalStore.Item();
        v1.id = "v1"; v1.title = "搏击俱乐部"; v1.fileName = "搏击俱乐部.1999.2160p.BluRay.REMUX.HDR.mkv";
        v1.mediaType = "movie"; v1.year = 1999; v1.size = 50_000_000_000L; v1.addedAt = 1000; v1.status = "finished";
        v1.poster = "/api/img?u=poster"; v1.backdrop = "/api/img?u=backdrop"; v1.genres.add("剧情"); v1.metaAt = now;
        LocalStore.Item v2 = new LocalStore.Item();
        v2.id = "v2"; v2.title = "搏击俱乐部"; v2.fileName = "搏击俱乐部.1999.1080p.WEB-DL.mkv";
        v2.mediaType = "movie"; v2.year = 1999; v2.size = 8_000_000_000L; v2.addedAt = 2000; v2.status = "finished";
        v2.metaAt = now;
        engine.store().upsert(v1);
        engine.store().upsert(v2);

        JsonObject lib = JsonParser.parseString(engine.handle("GET", "/api/library", null,
                ApiClient.map("type", "all", "page", "1", "pageSize", "24", "sort", "added"))).getAsJsonObject();
        assertEquals(1, lib.get("total").getAsInt());
        JsonObject card = lib.getAsJsonArray("items").get(0).getAsJsonObject();
        assertEquals("v1", card.get("id").getAsString());
        assertEquals(2, card.get("versionCount").getAsInt());
        assertEquals(2, card.getAsJsonArray("versions").size());
        assertEquals(2, card.getAsJsonArray("versionIds").size());
        JsonObject best = card.getAsJsonArray("versions").get(0).getAsJsonObject();
        JsonObject second = card.getAsJsonArray("versions").get(1).getAsJsonObject();
        assertEquals("v1", best.get("id").getAsString());
        assertEquals("4K", best.get("resolution").getAsString());
        assertEquals("原盘", best.get("disc").getAsString());
        assertEquals("v2", second.get("id").getAsString());
        assertEquals("1080P", second.get("resolution").getAsString());
        assertEquals("WEB", second.get("disc").getAsString());
        assertTrue(card.get("poster").getAsString().contains("poster"));
        assertFalse(lib.get("metaPending").getAsBoolean());

        // Versions endpoint exposes every physical file of the merged card.
        JsonObject vers = JsonParser.parseString(engine.handle("GET", "/api/library/v2/versions", null, null)).getAsJsonObject();
        assertEquals(2, vers.get("count").getAsInt());
        assertEquals("v1", vers.getAsJsonArray("versions").get(0).getAsJsonObject().get("id").getAsString());

        // Filters/search use metadata + every version's filename.
        JsonObject byQ = JsonParser.parseString(engine.handle("GET", "/api/library", null,
                ApiClient.map("q", "1080p"))).getAsJsonObject();
        assertEquals(1, byQ.get("total").getAsInt());
        JsonObject byGenre = JsonParser.parseString(engine.handle("GET", "/api/library", null,
                ApiClient.map("genre", "drama"))).getAsJsonObject();
        assertEquals(1, byGenre.get("total").getAsInt());
        JsonObject byYear = JsonParser.parseString(engine.handle("GET", "/api/library", null,
                ApiClient.map("year", "1999"))).getAsJsonObject();
        assertEquals(1, byYear.get("total").getAsInt());
        JsonObject wrongYear = JsonParser.parseString(engine.handle("GET", "/api/library", null,
                ApiClient.map("year", "2024"))).getAsJsonObject();
        assertEquals(0, wrongYear.get("total").getAsInt());

        // merge-versions copies artwork from the richest sibling and reports the merged group.
        engine.store().clear();
        LocalStore.Item rich = new LocalStore.Item();
        rich.id = "r1"; rich.title = "沙丘"; rich.fileName = "沙丘.2021.2160p.mkv"; rich.mediaType = "movie";
        rich.year = 2021; rich.tmdbId = 438631; rich.status = "finished"; rich.addedAt = 1000; rich.metaAt = now;
        rich.poster = "/api/img?u=dune"; rich.backdrop = "/api/img?u=dune-b"; rich.genres.add("科幻"); rich.vote = 8.0;
        LocalStore.Item bare = new LocalStore.Item();
        bare.id = "b1"; bare.title = "沙丘"; bare.fileName = "沙丘.2021.1080p.mkv"; bare.mediaType = "movie";
        bare.year = 2021; bare.status = "finished"; bare.addedAt = 2000; bare.metaAt = now;
        engine.store().upsert(rich);
        engine.store().upsert(bare);
        JsonObject merged = JsonParser.parseString(engine.handle("POST", "/api/library/merge-versions", new JsonObject(), null)).getAsJsonObject();
        assertTrue(merged.get("ok").getAsBoolean());
        assertEquals(1, merged.get("mergedGroups").getAsInt());
        assertEquals(2, merged.get("versionFiles").getAsInt());
        assertTrue(merged.get("message").getAsString().contains("2 个版本"));
        assertEquals("/api/img?u=dune", engine.store().get("b1").poster);
        assertEquals(438631, engine.store().get("b1").tmdbId);
        assertFalse(engine.store().get("b1").genres.isEmpty());

        // TV episodes of the same show fold into one card; resume from the last watched episode.
        engine.store().clear();
        LocalStore.Item e1 = new LocalStore.Item();
        e1.id = "e1"; e1.title = "黑镜"; e1.fileName = "黑镜.S01E01.mkv"; e1.mediaType = "tv"; e1.status = "finished";
        e1.addedAt = 1000; e1.year = 2011; e1.poster = "/api/img?u=bm"; e1.backdrop = "/api/img?u=bm-b"; e1.genres.add("剧情"); e1.metaAt = now;
        LocalStore.Item e2 = new LocalStore.Item();
        e2.id = "e2"; e2.title = "黑镜"; e2.fileName = "黑镜.S01E02.mkv"; e2.mediaType = "tv"; e2.status = "finished";
        e2.addedAt = 2000; e2.year = 2011; e2.poster = "/api/img?u=bm"; e2.backdrop = "/api/img?u=bm-b"; e2.genres.add("剧情"); e2.metaAt = now;
        e2.lastPlayed = 5000; e2.playPos = 100; e2.duration = 1000;
        engine.store().upsert(e1);
        engine.store().upsert(e2);
        JsonObject tvLib = JsonParser.parseString(engine.handle("GET", "/api/library", null,
                ApiClient.map("type", "tv", "page", "1", "pageSize", "24"))).getAsJsonObject();
        assertEquals(1, tvLib.get("total").getAsInt());
        JsonObject show = tvLib.getAsJsonArray("items").get(0).getAsJsonObject();
        assertEquals("e2", show.get("id").getAsString());
        assertEquals(2, show.get("episodeCount").getAsInt());
        assertEquals(2, show.getAsJsonArray("episodeIds").size());
        assertEquals(1, show.get("season").getAsInt());
        assertEquals(2, show.get("episode").getAsInt());
        assertEquals(5, show.get("seriesPct").getAsInt());
        assertEquals(1, show.get("versionCount").getAsInt());
        assertFalse(show.has("versions"));
    }

    @Test
    public void localLibraryEnrichesPostersFromTmdbAndSharesWithVersions() throws Exception {
        engine.store().clear();
        engine.store().kvSet("tmdb_api_key", "test-key");
        engine.store().kvSet("tmdb_api_base", cue.url("/3").toString().replaceAll("/+$", ""));
        engine.store().kvSet("tmdb_image_base", "https://img.test/t/p");

        cue.enqueue(new MockResponse().setBody("{\"results\":[{\"id\":550,\"title\":\"搏击俱乐部\",\"original_title\":\"Fight Club\","
                + "\"release_date\":\"1999-10-15\",\"poster_path\":\"/fight.jpg\",\"backdrop_path\":\"/fight-b.jpg\"}]}"));
        cue.enqueue(new MockResponse().setBody("{\"id\":550,\"title\":\"搏击俱乐部\",\"original_title\":\"Fight Club\","
                + "\"overview\":\"测试简介\",\"poster_path\":\"/fight.jpg\",\"backdrop_path\":\"/fight-b.jpg\","
                + "\"release_date\":\"1999-10-15\",\"runtime\":139,\"vote_average\":8.4,\"vote_count\":1234,\"popularity\":55.5,"
                + "\"genres\":[{\"id\":18,\"name\":\"剧情\"}],\"production_countries\":[{\"name\":\"United States of America\"}]}"));

        LocalStore.Item a = new LocalStore.Item();
        a.id = "m1"; a.title = "搏击俱乐部"; a.fileName = "搏击俱乐部.1999.2160p.mkv"; a.mediaType = "movie";
        a.year = 1999; a.status = "finished"; a.addedAt = 1000;
        LocalStore.Item b = new LocalStore.Item();
        b.id = "m2"; b.title = "搏击俱乐部"; b.fileName = "搏击俱乐部.1999.1080p.mkv"; b.mediaType = "movie";
        b.year = 1999; b.status = "finished"; b.addedAt = 2000;
        engine.store().upsert(a);
        engine.store().upsert(b);

        // Card has no artwork yet: the engine reports metaPending and triggers a background lookup.
        JsonObject first = JsonParser.parseString(engine.handle("GET", "/api/library", null,
                ApiClient.map("type", "all", "page", "1", "pageSize", "24", "sort", "added"))).getAsJsonObject();
        assertEquals(1, first.get("total").getAsInt());
        assertTrue(first.get("metaPending").getAsBoolean());
        assertEquals(2, first.getAsJsonArray("items").get(0).getAsJsonObject().get("versionCount").getAsInt());

        JsonObject card = null;
        JsonObject last = null;
        for (int i = 0; i < 100; i++) {
            Thread.sleep(150);
            last = JsonParser.parseString(engine.handle("GET", "/api/library", null,
                    ApiClient.map("type", "all", "page", "1", "pageSize", "24", "sort", "added"))).getAsJsonObject();
            JsonObject c = last.getAsJsonArray("items").get(0).getAsJsonObject();
            if (c.has("poster") && !c.get("poster").getAsString().isEmpty()
                    && !last.get("metaPending").getAsBoolean()) {
                card = c;
                break;
            }
        }
        assertTrue("library card should receive TMDB poster", card != null);
        String poster = java.net.URLDecoder.decode(card.get("poster").getAsString(), "UTF-8");
        assertTrue(poster.contains("https://img.test/t/p/w500/fight.jpg"));
        String backdrop = java.net.URLDecoder.decode(card.get("backdrop").getAsString(), "UTF-8");
        assertTrue(backdrop.contains("https://img.test/t/p/w780/fight-b.jpg"));
        assertEquals(1999, card.get("year").getAsInt());
        assertEquals(8.4, card.get("vote").getAsDouble(), 0.01);
        assertEquals(139, card.get("runtime").getAsInt());
        assertEquals("剧情", card.getAsJsonArray("genres").get(0).getAsString());
        assertEquals("测试简介", card.get("overview").getAsString());
        assertEquals("Fight Club", card.get("originalTitle").getAsString());
        assertEquals(550, card.get("tmdbId").getAsInt());

        // The sibling version received the same artwork so grouping / play page stay consistent.
        LocalStore.Item sibling = engine.store().get("m2");
        assertTrue(sibling != null && sibling.poster.contains("/api/img?u="));
        assertEquals(550, sibling.tmdbId);
        assertEquals("剧情", sibling.genres.get(0));
    }

    private static MockResponse jsonResp(String body) {
        return new MockResponse().setHeader("Content-Type", "application/json").setBody(body);
    }

    private static String formValue(String form, String key) {
        for (String part : form.split("&")) {
            int i = part.indexOf('=');
            if (i > 0 && key.equals(part.substring(0, i))) {
                try {
                    return java.net.URLDecoder.decode(part.substring(i + 1), "UTF-8");
                } catch (Exception e) {
                    return part.substring(i + 1);
                }
            }
        }
        return "";
    }

    private static MockWebServer mock115Share(final boolean matched, final java.util.List<String> receivedIds) throws Exception {
        final MockWebServer srv = new MockWebServer();
        srv.setDispatcher(new okhttp3.mockwebserver.Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest req) {
                String path = req.getPath() == null ? "" : req.getPath();
                if (path.startsWith("/share/snap")) {
                    String cid = formValue(path.replaceFirst("^[^?]*\\??", ""), "cid");
                    if (matched) {
                        if ("0".equals(cid)) {
                            return jsonResp("{\"state\":true,\"data\":{\"shareinfo\":{\"share_title\":\"沙丘\"},\"list\":["
                                    + "{\"fid\":\"0\",\"cid\":\"10\",\"n\":\"沙丘 (2021)\"},"
                                    + "{\"fid\":\"0\",\"cid\":\"11\",\"n\":\"蜘蛛侠 (2002)\"}]}}");
                        }
                        if ("10".equals(cid)) {
                            return jsonResp("{\"state\":true,\"data\":{\"list\":["
                                    + "{\"fid\":\"1001\",\"n\":\"沙丘.2021.1080p.mp4\",\"s\":100},"
                                    + "{\"fid\":\"1002\",\"n\":\"沙丘.2021.2160p.4K.mkv\",\"s\":50000000000},"
                                    + "{\"fid\":\"1003\",\"n\":\"沙丘 预告.mp4\",\"s\":10},"
                                    + "{\"fid\":\"1004\",\"n\":\"沙丘2.2024.mkv\",\"s\":10}]}}");
                        }
                        if ("11".equals(cid)) {
                            return jsonResp("{\"state\":true,\"data\":{\"list\":[{\"fid\":\"2001\",\"n\":\"蜘蛛侠.2002.1080p.mkv\",\"s\":10}]}}");
                        }
                    } else if ("0".equals(cid)) {
                        return jsonResp("{\"state\":true,\"data\":{\"list\":[{\"fid\":\"0\",\"cid\":\"11\",\"n\":\"蜘蛛侠 (2002)\"}]}}");
                    } else {
                        return jsonResp("{\"state\":true,\"data\":{\"list\":[{\"fid\":\"2001\",\"n\":\"蜘蛛侠.2002.1080p.mkv\",\"s\":10}]}}");
                    }
                    return jsonResp("{\"state\":true,\"data\":{\"list\":[]}}");
                }
                if (path.startsWith("/share/receive")) {
                    receivedIds.add(formValue(req.getBody().readUtf8(), "file_id"));
                    return jsonResp("{\"state\":true}");
                }
                if (path.startsWith("/files/add")) {
                    return jsonResp("{\"state\":true,\"cid\":\"600\"}");
                }
                if (path.startsWith("/files")) {
                    String cid = formValue(path.replaceFirst("^[^?]*\\??", ""), "cid");
                    if ("0".equals(cid)) return jsonResp("{\"state\":true,\"data\":[{\"cid\":\"500\",\"n\":\"MetaStream\"}],\"count\":1}");
                    if ("500".equals(cid)) return jsonResp("{\"state\":true,\"data\":[{\"cid\":\"501\",\"n\":\"电影\"}],\"count\":1}");
                    if ("501".equals(cid)) return jsonResp("{\"state\":true,\"data\":[],\"count\":0}");
                    if ("600".equals(cid)) return jsonResp("{\"state\":true,\"data\":[{\"fid\":\"9001\",\"n\":\"沙丘.2021.2160p.4K.mkv\",\"s\":50000000000,\"pc\":\"pc9001\"}],\"count\":1}");
                    return jsonResp("{\"state\":true,\"data\":[],\"count\":0}");
                }
                return new MockResponse().setResponseCode(404);
            }
        });
        srv.start();
        return srv;
    }

    @Test
    public void localEngineTransferPansuSharePrecisely() throws Exception {
        java.util.List<String> received = new java.util.ArrayList<>();
        MockWebServer s115 = mock115Share(true, received);
        Local115 pan = new Local115(ctx);
        pan.setWebapiBase(s115.url("/").toString());
        pan.setCookie("UID=123_A1_abc; CID=c; SEID=s");
        LocalEngine eng = new LocalEngine(ctx, gateway, pan, new LocalStore(ctx));
        eng.configure("http://192.168.31.178:8080", "strm-key", strmDir.getAbsolutePath(), cue.url("/").toString(), "", "MetaStream");
        pan.setWebapiBase(s115.url("/").toString());

        JsonObject body = new JsonObject();
        body.addProperty("shareLink", "https://115.com/s/sw8k3x?password=ab12");
        body.addProperty("title", "沙丘");
        body.addProperty("year", 2021);
        body.addProperty("mediaType", "movie");
        JsonObject res = JsonParser.parseString(eng.handle("POST", "/api/transfer", body.toString(), null)).getAsJsonObject();
        assertTrue(res.get("ok").getAsBoolean());
        assertFalse(res.has("skipped") && res.get("skipped").getAsBoolean());
        assertEquals(1, res.get("count").getAsInt());
        assertEquals("沙丘.2021.2160p.4K.mkv", res.getAsJsonArray("items").get(0).getAsJsonObject().get("fileName").getAsString());
        // Only the precisely matched file (not the trailer, other year or lower quality) is received.
        assertEquals(1, received.size());
        assertEquals("1002", received.get(0));
        LocalStore.Item stored = eng.store().get("9001");
        assertTrue(stored != null && stored.panPath.startsWith("/MetaStream/电影/沙丘/"));
        assertTrue(stored.strmPath != null && stored.strmPath.endsWith(".strm"));
        s115.shutdown();
    }

    @Test
    public void localEngineTransferPansuShareSkipsWhenNoExactMatch() throws Exception {
        java.util.List<String> received = new java.util.ArrayList<>();
        MockWebServer s115 = mock115Share(false, received);
        Local115 pan = new Local115(ctx);
        pan.setCookie("UID=123_A1_abc; CID=c; SEID=s");
        LocalEngine eng = new LocalEngine(ctx, gateway, pan, new LocalStore(ctx));
        pan.setWebapiBase(s115.url("/").toString());

        JsonObject body = new JsonObject();
        body.addProperty("shareLink", "https://115.com/s/sw8k3x?password=ab12");
        body.addProperty("title", "沙丘");
        body.addProperty("year", 2021);
        body.addProperty("mediaType", "movie");
        JsonObject res = JsonParser.parseString(eng.handle("POST", "/api/transfer", body.toString(), null)).getAsJsonObject();
        assertTrue(res.get("skipped").getAsBoolean());
        assertEquals(0, res.get("count").getAsInt());
        assertTrue(res.get("reason").getAsString().contains("跳过"));
        assertEquals(0, received.size());
        s115.shutdown();
    }

    @Test
    public void pansuSharePickEpisodesAndIncrementalBackfill() throws Exception {
        final MockWebServer s115 = new MockWebServer();
        s115.setDispatcher(new okhttp3.mockwebserver.Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest req) {
                String path = req.getPath() == null ? "" : req.getPath();
                if (path.startsWith("/share/snap")) {
                    String cid = formValue(path.replaceFirst("^[^?]*\\??", ""), "cid");
                    if ("0".equals(cid)) {
                        return jsonResp("{\"state\":true,\"data\":{\"list\":[{\"fid\":\"0\",\"cid\":\"20\",\"n\":\"黑镜\"}]}}");
                    }
                    if ("20".equals(cid)) {
                        return jsonResp("{\"state\":true,\"data\":{\"list\":["
                                + "{\"fid\":\"3001\",\"n\":\"黑镜.S01E01.1080p.mp4\",\"s\":10},"
                                + "{\"fid\":\"3002\",\"n\":\"黑镜.S01E01.2160p.mkv\",\"s\":10},"
                                + "{\"fid\":\"3003\",\"n\":\"黑镜.S01E02.1080p.mkv\",\"s\":10},"
                                + "{\"fid\":\"3004\",\"n\":\"黑镜.S01E03.1080p.mp4\",\"s\":10},"
                                + "{\"fid\":\"3005\",\"n\":\"黑镜.S02E01.1080p.mkv\",\"s\":10},"
                                + "{\"fid\":\"3006\",\"n\":\"黑镜.花絮.mkv\",\"s\":10}]}}");
                    }
                    return jsonResp("{\"state\":true,\"data\":{\"list\":[]}}");
                }
                return new MockResponse().setResponseCode(404);
            }
        });
        s115.start();
        Local115 pan = new Local115(ctx);
        pan.setWebapiBase(s115.url("/").toString());

        LocalSharePick.Target t = new LocalSharePick.Target();
        t.title = "黑镜";
        t.year = 2021;
        t.mediaType = "tv";
        t.season = 1;
        LocalSharePick.Pick first = LocalSharePick.pickFromShare(pan, "swabc", "", t);
        assertTrue(first.matched);
        assertEquals(3, first.items.size());
        assertEquals("3002", first.items.get(0).fid);
        assertEquals("3003", first.items.get(1).fid);
        assertEquals("3004", first.items.get(2).fid);
        assertEquals("[1, 2, 3]", first.episodes.toString());

        t.covered = new java.util.HashSet<>(java.util.Arrays.asList(1, 2));
        LocalSharePick.Pick second = LocalSharePick.pickFromShare(pan, "swabc", "", t);
        assertTrue(second.matched);
        assertEquals(1, second.items.size());
        assertEquals("3004", second.items.get(0).fid);
        assertEquals("[3]", second.episodes.toString());
        s115.shutdown();
    }

    @Test
    public void localEnginePansouAndUiSettings() throws Exception {
        JsonObject save = new JsonObject();
        save.addProperty("baseUrl", "https://ps.example.com/");
        save.addProperty("token", "tk");
        save.addProperty("disabled", false);
        JsonObject r = JsonParser.parseString(engine.handle("POST", "/api/settings/pansou", save.toString(), null)).getAsJsonObject();
        assertTrue(r.get("ok").getAsBoolean());
        assertEquals("https://ps.example.com", r.get("effectiveBaseUrl").getAsString());
        JsonObject boot = JsonParser.parseString(engine.handle("GET", "/api/bootstrap", null, null)).getAsJsonObject();
        JsonObject ps = boot.getAsJsonObject("pansou");
        assertEquals("https://ps.example.com", ps.get("effectiveBaseUrl").getAsString());
        assertEquals(PansouClient.DEFAULT_BASE_URL, ps.get("defaultBaseUrl").getAsString());
        assertTrue(ps.get("hasToken").getAsBoolean());

        // Saving without a token must keep the stored token; only clearToken removes it.
        JsonObject keep = new JsonObject();
        keep.addProperty("baseUrl", "https://ps.example.com");
        keep.addProperty("disabled", false);
        engine.handle("POST", "/api/settings/pansou", keep.toString(), null);
        JsonObject bootKeep = JsonParser.parseString(engine.handle("GET", "/api/bootstrap", null, null)).getAsJsonObject();
        assertTrue(bootKeep.getAsJsonObject("pansou").get("hasToken").getAsBoolean());
        JsonObject clear = new JsonObject();
        clear.addProperty("baseUrl", "https://ps.example.com");
        clear.addProperty("clearToken", true);
        engine.handle("POST", "/api/settings/pansou", clear.toString(), null);
        JsonObject bootClear = JsonParser.parseString(engine.handle("GET", "/api/bootstrap", null, null)).getAsJsonObject();
        assertTrue(!bootClear.getAsJsonObject("pansou").get("hasToken").getAsBoolean());

        JsonObject dis = new JsonObject();
        dis.addProperty("baseUrl", "");
        dis.addProperty("disabled", true);
        JsonObject r2 = JsonParser.parseString(engine.handle("POST", "/api/settings/pansou", dis.toString(), null)).getAsJsonObject();
        assertEquals("", r2.get("effectiveBaseUrl").getAsString());
        assertTrue(r2.get("message").getAsString().contains("已禁用"));

        JsonObject en = new JsonObject();
        en.addProperty("baseUrl", "");
        en.addProperty("disabled", false);
        JsonObject r3 = JsonParser.parseString(engine.handle("POST", "/api/settings/pansou", en.toString(), null)).getAsJsonObject();
        assertEquals("https://so.252035.xyz", r3.get("effectiveBaseUrl").getAsString());

        MockWebServer psSrv = new MockWebServer();
        psSrv.start();
        psSrv.enqueue(new MockResponse().setBody("{\"status\":\"ok\"}"));
        JsonObject tb = new JsonObject();
        tb.addProperty("baseUrl", psSrv.url("/").toString());
        tb.addProperty("disabled", false);
        JsonObject tr = JsonParser.parseString(engine.handle("POST", "/api/settings/pansou/test", tb.toString(), null)).getAsJsonObject();
        assertTrue(tr.get("ok").getAsBoolean());
        psSrv.shutdown();

        JsonObject ui = new JsonObject();
        ui.addProperty("theme", "light");
        ui.addProperty("accent", "#e64980");
        engine.handle("POST", "/api/settings/ui", ui.toString(), null);
        JsonObject boot2 = JsonParser.parseString(engine.handle("GET", "/api/bootstrap", null, null)).getAsJsonObject();
        assertEquals("light", boot2.getAsJsonObject("ui").get("theme").getAsString());
        assertEquals("#e64980", boot2.getAsJsonObject("ui").get("accent").getAsString());
    }

    @Test
    public void qrPollSavesCookieWithNumericStateAndCaseInsensitiveKeys() throws Exception {
        MockWebServer api = new MockWebServer();
        api.start();
        try {
            Local115 pan = new Local115(ctx);
            pan.setQrBase(api.url("/").toString(), api.url("/").toString());
            api.enqueue(new MockResponse().setBody("{\"status\":2}"));
            api.enqueue(new MockResponse().setBody("{\"state\":1,\"data\":{\"cookie\":{\"uid\":\"123_A1_abc\",\"cid\":\"c1\",\"seid\":\"s1\",\"KID\":\"k1\"},\"user_name\":\"tester\"}}"));
            Local115.QrSession s = new Local115.QrSession();
            s.uid = "u1";
            s.time = 1;
            s.sign = "sig";
            s.app = "tv";
            assertEquals("confirmed", pan.qrPoll(s));
            assertTrue(pan.isLoggedIn());
            assertTrue(pan.getCookie().contains("UID=123_A1_abc"));
            assertTrue(pan.getCookie().contains("CID=c1"));
            assertTrue(pan.getCookie().contains("SEID=s1"));
            // A brand new instance reads the same SharedPreferences: cookie really hit disk.
            Local115 fresh = new Local115(ctx);
            assertTrue(fresh.getCookie().contains("UID=123_A1_abc"));
        } finally {
            api.shutdown();
        }
    }

    @Test
    public void qrPollAcceptsStringCookieAndSetCookieFallback() throws Exception {
        MockWebServer api = new MockWebServer();
        api.start();
        try {
            Local115 pan = new Local115(ctx);
            pan.setQrBase(api.url("/").toString(), api.url("/").toString());
            api.enqueue(new MockResponse().setBody("{\"status\":2}"));
            api.enqueue(new MockResponse().setBody("{\"state\":1,\"data\":{\"cookie\":\"UID=789_B2_xyz; CID=c2; SEID=s2\",\"user_name\":\"string-user\"}}"));
            Local115.QrSession s = new Local115.QrSession();
            s.uid = "u2";
            s.time = 2;
            s.sign = "sig2";
            s.app = "wechatmini";
            assertEquals("confirmed", pan.qrPoll(s));
            assertTrue(pan.getCookie().contains("UID=789_B2_xyz"));
            assertTrue(pan.getCookie().contains("CID=c2"));
            assertTrue(pan.getCookie().contains("SEID=s2"));

            Local115 pan2 = new Local115(ctx);
            pan2.logout();
            pan2.setQrBase(api.url("/").toString(), api.url("/").toString());
            api.enqueue(new MockResponse().setBody("{\"status\":2}"));
            api.enqueue(new MockResponse().setBody("{\"state\":true,\"data\":{\"user_name\":\"header-user\"}}")
                    .addHeader("Set-Cookie", "UID=321_C3_abc; Path=/; Domain=.115.com")
                    .addHeader("Set-Cookie", "CID=c3; Path=/")
                    .addHeader("Set-Cookie", "SEID=s3; Path=/"));
            Local115.QrSession s2 = new Local115.QrSession();
            s2.uid = "u3";
            s2.time = 3;
            s2.sign = "sig3";
            s2.app = "web";
            assertEquals("confirmed", pan2.qrPoll(s2));
            assertTrue(pan2.getCookie().contains("UID=321_C3_abc"));
            assertTrue(pan2.getCookie().contains("SEID=s3"));
        } finally {
            api.shutdown();
        }
    }

    @Test
    public void accountParsesProfileSpaceAndVip() throws Exception {
        MockWebServer srv = new MockWebServer();
        srv.start();
        try {
            Local115 pan = new Local115(ctx);
            pan.setCookie("UID=80008349_A_1; CID=c; SEID=s");
            pan.setWebapiBase(srv.url("/").toString());
            pan.setAccountBase(srv.url("/").toString(), srv.url("/").toString());
            // nav：昵称 / 头像 / UID
            srv.enqueue(new MockResponse().setBody("{\"state\":1,\"data\":{\"user_id\":80008349,\"user_name\":\"潇清风\","
                    + "\"face\":{\"face_l\":\"https://avatars.115.com/01/x_l.jpg\"},\"vip\":0,"
                    + "\"space_info\":{\"all_total\":{\"size\":100},\"all_use\":{\"size\":40},\"all_remain\":{\"size\":60}}}}"));
            // index_info：空间以它为准
            srv.enqueue(new MockResponse().setBody("{\"state\":1,\"data\":{\"space_info\":{"
                    + "\"all_total\":{\"size\":2000},\"all_use\":{\"size\":500},\"all_remain\":{\"size\":1500}}}}"));
            // vip userinfo：到期时间兜底
            srv.enqueue(new MockResponse().setBody("{\"state\":1,\"data\":{\"level\":8,\"expire\":1798624200,\"forever\":0}}"));
            Local115.AccountInfo info = pan.account();
            assertEquals("80008349", info.userId);
            assertEquals("潇清风", info.userName);
            assertEquals("https://avatars.115.com/01/x_l.jpg", info.face);
            assertEquals(2000L, info.spaceTotal);
            assertEquals(500L, info.spaceUse);
            assertEquals(1500L, info.spaceRemain);
            assertEquals(8, info.vip);
            assertEquals(1798624200L, info.expire);
            assertFalse(info.forever);
        } finally {
            srv.shutdown();
        }
    }

    @Test
    public void qrPollSurfacesRepeatedStatusFailures() throws Exception {
        MockWebServer api = new MockWebServer();
        api.start();
        try {
            Local115 pan = new Local115(ctx);
            pan.setQrBase(api.url("/").toString(), api.url("/").toString());
            for (int i = 0; i < 3; i++) {
                api.enqueue(new MockResponse().setResponseCode(403).setBody("<html>risk control</html>"));
            }
            Local115.QrSession s = new Local115.QrSession();
            s.uid = "u-fail";
            s.time = 9;
            s.sign = "sg";
            s.app = "wechatmini";
            // 前两次仍显示等待（容忍偶发网络抖动），第三次必须把真实原因抛出来，不能永远停在“等待扫码”。
            assertEquals("waiting", pan.qrPoll(s));
            assertEquals("waiting", pan.qrPoll(s));
            try {
                pan.qrPoll(s);
                org.junit.Assert.fail("第三次状态查询失败应抛出异常");
            } catch (java.io.IOException e) {
                assertTrue(e.getMessage().contains("状态查询失败"));
                assertTrue(e.getMessage().contains("403"));
            }
        } finally {
            api.shutdown();
        }
    }

    @Test
    public void localEngineQrFlowSavesCookieAndBootstrapSeesIt() throws Exception {
        MockWebServer qr = new MockWebServer();
        qr.start();
        try {
            engine.pan115().setQrBase(qr.url("/").toString(), qr.url("/").toString());
            // 1) 取二维码 token
            qr.enqueue(new MockResponse().setBody("{\"state\":1,\"data\":{\"uid\":\"uid-e2e\",\"time\":1798624200,\"sign\":\"sg\"}}"));
            JsonObject sb = new JsonObject();
            sb.addProperty("app", "wechatmini");
            JsonObject start = JsonParser.parseString(engine.handle("POST", "/api/115/qrcode/start", sb.toString(), null)).getAsJsonObject();
            assertEquals("uid-e2e", start.get("uid").getAsString());
            assertEquals("wechatmini", start.get("app").getAsString());
            JsonObject b0 = JsonParser.parseString(engine.handle("GET", "/api/bootstrap", null, null)).getAsJsonObject();
            assertFalse(b0.getAsJsonObject("pan115").get("hasCookie").getAsBoolean());

            // 2) 用户扫码确认：状态 2（无 cookie）→ 换票接口返回 data.cookie
            qr.enqueue(new MockResponse().setBody("{\"state\":1,\"data\":{\"msg\":\"\",\"status\":2}}"));
            qr.enqueue(new MockResponse().setBody("{\"state\":1,\"data\":{\"user_name\":\"扫码用户\",\"cookie\":{\"UID\":\"80008349_R1_1798624201\",\"CID\":\"c1\",\"SEID\":\"s1\",\"KID\":\"k1\"}}}"));
            JsonObject st = JsonParser.parseString(engine.handle("GET", "/api/115/qrcode/status", null,
                    ApiClient.map("uid", "uid-e2e"))).getAsJsonObject();
            assertEquals(2, st.get("status").getAsInt());
            assertTrue(st.get("done").getAsBoolean());
            assertTrue(st.get("cookieSaved").getAsBoolean());
            assertEquals("扫码用户", st.getAsJsonObject("account").get("userName").getAsString());

            // 3) 界面刷新 /api/bootstrap 必须直接看到已登录（手机设置页“尚未登录”卡片消失）
            JsonObject b1 = JsonParser.parseString(engine.handle("GET", "/api/bootstrap", null, null)).getAsJsonObject();
            JsonObject pan = b1.getAsJsonObject("pan115");
            assertTrue(pan.get("hasCookie").getAsBoolean());
            assertEquals("扫码用户", pan.getAsJsonObject("account").get("userName").getAsString());
            // 4) Cookie 真的落盘：全新实例可读到
            assertTrue(new Local115(ctx).getCookie().contains("UID=80008349_R1_1798624201"));
            // 换票只应请求一次：qrcodeapi wechatmini 成功即返回
            assertEquals(3, qr.getRequestCount());
        } finally {
            qr.shutdown();
        }
    }

    @Test
    public void qrPollSavesCookieReturnedDirectlyByStatus() throws Exception {
        MockWebServer api = new MockWebServer();
        api.start();
        try {
            Local115 pan = new Local115(ctx);
            pan.setQrBase(api.url("/").toString(), api.url("/").toString());
            api.enqueue(new MockResponse().setBody("{\"state\":1,\"status\":2,\"data\":{\"cookie\":{\"UID\":\"555_D1_dir\",\"CID\":\"cd\",\"SEID\":\"sd\"},\"user_name\":\"direct-user\"}}"));
            Local115.QrSession s = new Local115.QrSession();
            s.uid = "ud";
            s.time = 4;
            s.sign = "sig4";
            s.app = "wechatmini";
            assertEquals("confirmed", pan.qrPoll(s));
            assertTrue(pan.getCookie().contains("UID=555_D1_dir"));
            assertTrue(pan.getCookie().contains("CID=cd"));
            assertTrue(pan.getCookie().contains("SEID=sd"));
            assertEquals(1, api.getRequestCount());
            Local115 fresh = new Local115(ctx);
            assertTrue(fresh.getCookie().contains("UID=555_D1_dir"));
        } finally {
            api.shutdown();
        }
    }

    @Test
    public void pickCodeForPathResolvesWhenFoldersCarryZeroFid() throws Exception {
        MockWebServer s115 = new MockWebServer();
        s115.setDispatcher(new okhttp3.mockwebserver.Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest req) {
                String path = req.getPath() == null ? "" : req.getPath();
                if (!path.startsWith("/files")) return new MockResponse().setResponseCode(404);
                String cid = formValue(path.replaceFirst("^[^?]*\\??", ""), "cid");
                // 115 目录条目也带 fid（值为 "0"），旧判定会把目录当成文件而找不到路径。
                if ("0".equals(cid)) return jsonResp("{\"state\":true,\"data\":[{\"fid\":\"0\",\"cid\":\"500\",\"n\":\"MetaStream\"}]}");
                if ("500".equals(cid)) return jsonResp("{\"state\":true,\"data\":[{\"fid\":\"0\",\"cid\":\"501\",\"n\":\"电影\"}]}");
                if ("501".equals(cid)) return jsonResp("{\"state\":true,\"data\":[{\"fid\":\"0\",\"cid\":\"600\",\"n\":\"沙丘\"}]}");
                if ("600".equals(cid)) return jsonResp("{\"state\":true,\"data\":[{\"fid\":\"9001\",\"n\":\"沙丘.mkv\",\"s\":10,\"pc\":\"pc9001\"}]}");
                return jsonResp("{\"state\":true,\"data\":[]}");
            }
        });
        s115.start();
        Local115 pan = new Local115(ctx);
        pan.setCookie("UID=1_A_1; CID=c; SEID=s");
        pan.setWebapiBase(s115.url("/").toString());
        assertEquals("pc9001", pan.pickCodeForPath("/MetaStream/电影/沙丘/沙丘.mkv"));
        s115.shutdown();
    }

    @Test
    public void localEngineTransferDoesNotWriteItemsWhenFolderStaysEmpty() throws Exception {
        final MockWebServer s115 = new MockWebServer();
        s115.setDispatcher(new okhttp3.mockwebserver.Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest req) {
                String path = req.getPath() == null ? "" : req.getPath();
                if (path.startsWith("/share/snap")) {
                    String cid = formValue(path.replaceFirst("^[^?]*\\??", ""), "cid");
                    if ("0".equals(cid)) {
                        return jsonResp("{\"state\":true,\"data\":{\"shareinfo\":{\"share_title\":\"沙丘\"},\"list\":[{\"fid\":\"1002\",\"n\":\"沙丘.2021.2160p.mkv\",\"s\":100}]}}");
                    }
                    return jsonResp("{\"state\":true,\"data\":{\"list\":[]}}");
                }
                if (path.startsWith("/share/receive")) return jsonResp("{\"state\":true}");
                if (path.startsWith("/files/add")) return jsonResp("{\"state\":true,\"cid\":\"600\"}");
                if (path.startsWith("/files")) {
                    String cid = formValue(path.replaceFirst("^[^?]*\\??", ""), "cid");
                    if ("0".equals(cid)) return jsonResp("{\"state\":true,\"data\":[{\"fid\":\"0\",\"cid\":\"500\",\"n\":\"MetaStream\"}]}");
                    if ("500".equals(cid)) return jsonResp("{\"state\":true,\"data\":[{\"fid\":\"0\",\"cid\":\"501\",\"n\":\"电影\"}]}");
                    // 目标目录始终为空：模拟 115 接收后文件迟迟没有落地。
                    return jsonResp("{\"state\":true,\"data\":[]}");
                }
                return new MockResponse().setResponseCode(404);
            }
        });
        s115.start();
        Local115 pan = new Local115(ctx);
        pan.setCookie("UID=1_A_1; CID=c; SEID=s");
        LocalEngine eng = new LocalEngine(ctx, gateway, pan, new LocalStore(ctx));
        pan.setWebapiBase(s115.url("/").toString());

        JsonObject body = new JsonObject();
        body.addProperty("shareLink", "https://115.com/s/sw8k3x?password=ab12");
        body.addProperty("title", "沙丘");
        body.addProperty("year", 2021);
        body.addProperty("mediaType", "movie");
        boolean failed = false;
        try {
            eng.handle("POST", "/api/transfer", body.toString(), null);
        } catch (ApiException e) {
            failed = true;
            assertTrue(e.getMessage() == null || e.getMessage().contains("未发现视频文件"));
        }
        assertTrue("转存后目录为空时必须报错而不是写入假条目", failed);
        // 关键：不能再出现「库里有条目、115 里没有文件」的幽灵条目。
        assertEquals(0, eng.store().listAll().size());
        s115.shutdown();
    }

    @Test
    public void localEngineSearchDetailAnd115Endpoints() throws Exception {
        MockWebServer tmdb = new MockWebServer();
        tmdb.start();
        JsonObject cfg = new JsonObject();
        cfg.addProperty("apiKey", "test-key");
        cfg.addProperty("apiBase", tmdb.url("/3").toString());
        engine.handle("POST", "/api/settings/tmdb", cfg.toString(), null);
        tmdb.enqueue(new MockResponse().setBody("{\"page\":1,\"total_pages\":1,\"total_results\":2,\"results\":[{\"id\":101,\"media_type\":\"movie\",\"title\":\"沙丘\",\"poster_path\":\"/p.jpg\",\"release_date\":\"2021-09-15\",\"vote_average\":8.0,\"genre_ids\":[878]},{\"id\":202,\"media_type\":\"movie\",\"title\":\"沙丘2\",\"release_date\":\"2024-02-27\",\"vote_average\":8.2}]}"));
        JsonObject dr = JsonParser.parseString(engine.handle("GET", "/api/discover", null,
                ApiClient.map("source", "tmdb", "type", "movie", "category", "all"))).getAsJsonObject();
        JsonArray items = dr.getAsJsonArray("items");
        assertEquals(2, items.size());
        int id = items.get(0).getAsJsonObject().get("id").getAsInt();
        assertEquals(101, id);
        tmdb.enqueue(new MockResponse().setBody("{\"id\":101,\"title\":\"沙丘\",\"original_title\":\"Dune\",\"overview\":\"test\",\"release_date\":\"2021-09-15\",\"vote_average\":8.0,\"runtime\":155,\"genres\":[{\"id\":878,\"name\":\"科幻\"}],\"credits\":{\"cast\":[],\"crew\":[]}}"));
        JsonObject dt = JsonParser.parseString(engine.handle("GET", "/api/detail", null,
                ApiClient.map("source", "tmdb", "type", "movie", "id", String.valueOf(id)))).getAsJsonObject();
        assertEquals("沙丘", dt.get("title").getAsString());
        assertEquals("101", dt.get("id").getAsString());
        assertEquals("movie", dt.get("mediaType").getAsString());
        tmdb.shutdown();

        JsonObject ch = JsonParser.parseString(engine.handle("GET", "/api/115/qrcode/channels", null, null)).getAsJsonObject();
        assertTrue(ch.getAsJsonArray("channels").size() >= 3);

        JsonObject login = new JsonObject();
        login.addProperty("cookie", "UID=123_A1_abc; CID=c; SEID=s");
        engine.handle("POST", "/api/settings/pan115", login.toString(), null);
        JsonObject boot = JsonParser.parseString(engine.handle("GET", "/api/bootstrap", null, null)).getAsJsonObject();
        assertTrue(boot.getAsJsonObject("pan115").get("hasCookie").getAsBoolean());
        engine.handle("POST", "/api/115/logout", new JsonObject().toString(), null);
        JsonObject boot2 = JsonParser.parseString(engine.handle("GET", "/api/bootstrap", null, null)).getAsJsonObject();
        assertFalse(boot2.getAsJsonObject("pan115").get("hasCookie").getAsBoolean());
    }

    /** 115 mock: /MetaStream/电影/给阿嬷的情书/{realName} plus the cloud-download endpoints. */
    private static MockWebServer mock115Tree(final String realName, final String pickCode, final String fid,
                                             final String taskHash, final boolean taskDone) throws Exception {
        final MockWebServer srv = new MockWebServer();
        srv.setDispatcher(new okhttp3.mockwebserver.Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest req) {
                String path = req.getPath() == null ? "" : req.getPath();
                if (path.contains("ac=add_task_url")) {
                    return jsonResp("{\"state\":true,\"info_hash\":\"" + taskHash + "\"}");
                }
                if (path.contains("ac=task_lists")) {
                    return jsonResp("{\"state\":true,\"tasks\":[{\"info_hash\":\"" + taskHash + "\",\"name\":\"task\","
                            + "\"status\":" + (taskDone ? 2 : 1) + ",\"status_text\":\"" + (taskDone ? "下载成功" : "下载中") + "\","
                            + "\"display_status\":\"" + (taskDone ? "finished" : "downloading") + "\","
                            + "\"percentDone\":\"" + (taskDone ? "100" : "12.5") + "\",\"wp_path_id\":\"300\"}]}");
                }
                if (path.startsWith("/files/add")) return jsonResp("{\"state\":true,\"cid\":\"300\"}");
                if (path.startsWith("/files")) {
                    String cid = formValue(path.replaceFirst("^[^?]*\\??", ""), "cid");
                    if ("0".equals(cid)) return jsonResp("{\"state\":true,\"data\":[{\"fid\":\"0\",\"cid\":\"100\",\"n\":\"MetaStream\",\"ico\":\"folder\"}],\"count\":1}");
                    if ("100".equals(cid)) return jsonResp("{\"state\":true,\"data\":[{\"fid\":\"0\",\"cid\":\"200\",\"n\":\"电影\",\"ico\":\"folder\"}],\"count\":1}");
                    if ("200".equals(cid)) return jsonResp("{\"state\":true,\"data\":[{\"fid\":\"0\",\"cid\":\"300\",\"n\":\"给阿嬷的情书\",\"ico\":\"folder\"}],\"count\":1}");
                    if ("300".equals(cid)) {
                        return jsonResp("{\"state\":true,\"data\":[{\"fid\":\"" + fid + "\",\"cid\":\"300\",\"n\":\"" + realName
                                + "\",\"s\":123456,\"pc\":\"" + pickCode + "\"}],\"count\":1}");
                    }
                    return jsonResp("{\"state\":true,\"data\":[],\"count\":0}");
                }
                return new MockResponse().setResponseCode(404);
            }
        });
        srv.start();
        return srv;
    }

    private LocalEngine treeEngine(MockWebServer s115) {
        Local115 pan = new Local115(ctx);
        pan.setWebapiBase(s115.url("/").toString());
        pan.setOfflineBase(s115.url("/").toString(), s115.url("/").toString());
        pan.setCookie("UID=123_A1_abc; CID=c; SEID=s");
        LocalEngine eng = new LocalEngine(ctx, gateway, pan, new LocalStore(ctx));
        eng.configure("http://192.168.31.178:8080", "strm-key", strmDir.getAbsolutePath(), cue.url("/").toString(), "", "MetaStream");
        return eng;
    }

    @Test
    public void playbackRepairsStaleLibraryEntryWithFakeFileName() throws Exception {
        MockWebServer s115 = mock115Tree("给阿嬷的情书.2025.1080p.mkv", "pc9001", "9001", "0123456789abcdef0123456789abcdef01234567", true);
        LocalEngine eng = treeEngine(s115);

        LocalStore.Item stale = new LocalStore.Item();
        stale.id = "legacy1";
        stale.title = "给阿嬷的情书";
        stale.fileName = "给阿嬷的情书.mkv"; // 旧版本写入的假文件名，115 里并不存在
        stale.panPath = "/MetaStream/电影/给阿嬷的情书/给阿嬷的情书.mkv";
        stale.mediaType = "movie";
        stale.status = "finished";
        eng.store().upsert(stale);

        String pc = eng.resolvePickCode(eng.store().get("legacy1"));
        assertEquals("pc9001", pc);
        LocalStore.Item fixed = eng.store().get("legacy1");
        assertEquals("给阿嬷的情书.2025.1080p.mkv", fixed.fileName);
        assertEquals("/MetaStream/电影/给阿嬷的情书/给阿嬷的情书.2025.1080p.mkv", fixed.panPath);
        assertEquals("pc9001", fixed.pickCode);
        s115.shutdown();
    }

    @Test
    public void offlinePushImportsRealFilesAndDropsPlaceholder() throws Exception {
        final String hash = "0123456789abcdef0123456789abcdef01234567";
        MockWebServer s115 = mock115Tree("给阿嬷的情书.2025.1080p.mkv", "pc9001", "9001", hash, true);
        LocalEngine eng = treeEngine(s115);

        JsonObject body = new JsonObject();
        body.addProperty("magnet", "magnet:?xt=urn:btih:" + hash);
        body.addProperty("title", "给阿嬷的情书");
        body.addProperty("mediaType", "movie");
        JsonObject res = JsonParser.parseString(eng.handle("POST", "/api/offline/push", body.toString(), null)).getAsJsonObject();
        assertTrue(res.get("ok").getAsBoolean());
        assertTrue(res.get("completed").getAsBoolean());
        assertEquals(1, res.get("count").getAsInt());
        // 占位条目（云下载任务）已被真实文件替换，库里不再有「标题.mkv」这种假条目。
        assertTrue(eng.store().get(hash) == null);
        LocalStore.Item real = eng.store().get("9001");
        assertTrue(real != null);
        assertEquals("pc9001", real.pickCode);
        assertEquals("给阿嬷的情书.2025.1080p.mkv", real.fileName);
        assertEquals("finished", real.status);
        s115.shutdown();
    }

    @Test
    public void reconcileImportsRealFilesForFinishedOfflineTask() throws Exception {
        final String hash = "0123456789abcdef0123456789abcdef01234567";
        MockWebServer s115 = mock115Tree("给阿嬷的情书.2025.1080p.mkv", "pc9001", "9001", hash, true);
        LocalEngine eng = treeEngine(s115);

        LocalStore.Item pending = new LocalStore.Item();
        pending.id = hash;
        pending.title = "给阿嬷的情书";
        pending.fileName = "";
        pending.panPath = "/MetaStream/电影/给阿嬷的情书";
        pending.mediaType = "movie";
        pending.magnet = "magnet:?xt=urn:btih:" + hash;
        pending.status = "downloading";
        eng.store().upsert(pending);

        int done = eng.reconcileTasks();
        assertEquals(1, done);
        assertTrue(eng.store().get(hash) == null);
        LocalStore.Item real = eng.store().get("9001");
        assertTrue(real != null);
        assertEquals("pc9001", real.pickCode);
        s115.shutdown();
    }

    @Test
    public void resolvePickCodeFallsBackToGlobalSearch() throws Exception {
        MockWebServer s115 = mock115SearchOnly("给阿嬷的情书.2025.1080p.mkv", "pc9002", "9002");
        LocalEngine eng = treeEngine(s115);

        LocalStore.Item stale = new LocalStore.Item();
        stale.id = "legacyS";
        stale.title = "给阿嬷的情书";
        stale.fileName = "给阿嬷的情书.mkv";
        stale.panPath = "/MetaStream/电影/给阿嬷的情书/给阿嬷的情书.mkv";
        stale.mediaType = "movie";
        stale.status = "finished";
        eng.store().upsert(stale);

        // 目标目录为空（旧版本把文件转存到了别处），必须靠全盘搜索找回真实文件。
        String pc = eng.resolvePickCode(eng.store().get("legacyS"));
        assertEquals("pc9002", pc);
        LocalStore.Item fixed = eng.store().get("legacyS");
        assertEquals("pc9002", fixed.pickCode);
        assertEquals("给阿嬷的情书.2025.1080p.mkv", fixed.fileName);
        assertTrue(fixed.panPath.endsWith("/给阿嬷的情书.2025.1080p.mkv"));
        s115.shutdown();
    }

    @Test
    public void playbackErrorIsPrefixedAndExplainsSearch() throws Exception {
        MockWebServer s115 = mock115Empty();
        LocalEngine eng = treeEngine(s115);

        LocalStore.Item stale = new LocalStore.Item();
        stale.id = "legacyE";
        stale.title = "给阿嬷的情书";
        stale.fileName = "给阿嬷的情书.mkv";
        stale.panPath = "/MetaStream/电影/给阿嬷的情书/给阿嬷的情书.mkv";
        stale.mediaType = "movie";
        stale.status = "finished";
        eng.store().upsert(stale);

        boolean threw = false;
        try {
            eng.handle("GET", "/api/play/legacyE/info", null, null);
        } catch (ApiException e) {
            assertTrue(e.getMessage().startsWith("本机："));
            assertTrue(e.getMessage().contains("115 网盘中找不到文件：给阿嬷的情书.mkv"));
            assertTrue(e.getMessage().contains("全盘搜索"));
            threw = true;
        }
        assertTrue(threw);
        s115.shutdown();
    }

    @Test
    public void pendingPlaceholderPromotedWhenTaskNoLongerListed() throws Exception {
        final String hash = "0123456789abcdef0123456789abcdef01234567";
        MockWebServer s115 = mock115TreeNoTasks("给阿嬷的情书.2025.1080p.mkv", "pc9001", "9001");
        LocalEngine eng = treeEngine(s115);

        LocalStore.Item pending = new LocalStore.Item();
        pending.id = hash;
        pending.title = "给阿嬷的情书";
        pending.fileName = "";
        pending.panPath = "/MetaStream/电影/给阿嬷的情书";
        pending.mediaType = "movie";
        pending.magnet = "magnet:?xt=urn:btih:" + hash;
        pending.status = "downloading";
        eng.store().upsert(pending);

        try {
            eng.handle("GET", "/api/play/" + hash + "/info", null, null);
        } catch (ApiException ignored) {
            // 直链接口在单测环境不可达无所谓，重点是条目已经被提升为真实文件。
        }
        assertTrue(eng.store().get(hash) == null);
        LocalStore.Item real = eng.store().get("9001");
        assertTrue(real != null);
        assertEquals("pc9001", real.pickCode);
        assertEquals("给阿嬷的情书.2025.1080p.mkv", real.fileName);
        assertEquals("finished", real.status);
        s115.shutdown();
    }

    /** 115 mock: folder tree exists but is empty; only /files/search returns the real file. */
    private static MockWebServer mock115SearchOnly(final String realName, final String pickCode, final String fid) throws Exception {
        final MockWebServer srv = new MockWebServer();
        srv.setDispatcher(new okhttp3.mockwebserver.Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest req) {
                String path = req.getPath() == null ? "" : req.getPath();
                if (path.startsWith("/files/search")) {
                    String kw = formValue(path.replaceFirst("^[^?]*\\??", ""), "search_value");
                    if (!kw.isEmpty() && realName.contains(kw)) {
                        return jsonResp("{\"state\":true,\"data\":[{\"fid\":\"" + fid + "\",\"cid\":\"300\",\"n\":\"" + realName
                                + "\",\"s\":654321,\"pc\":\"" + pickCode + "\"}],\"count\":1}");
                    }
                    return jsonResp("{\"state\":true,\"data\":[],\"count\":0}");
                }
                if (path.startsWith("/files/add")) return jsonResp("{\"state\":true,\"cid\":\"300\"}");
                if (path.startsWith("/files")) return jsonResp("{\"state\":true,\"data\":[],\"count\":0}");
                return new MockResponse().setResponseCode(404);
            }
        });
        srv.start();
        return srv;
    }

    /** 115 mock: nothing exists anywhere (neither folders, files nor search hits). */
    private static MockWebServer mock115Empty() throws Exception {
        final MockWebServer srv = new MockWebServer();
        srv.setDispatcher(new okhttp3.mockwebserver.Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest req) {
                String path = req.getPath() == null ? "" : req.getPath();
                if (path.startsWith("/files")) return jsonResp("{\"state\":true,\"data\":[],\"count\":0}");
                return new MockResponse().setResponseCode(404);
            }
        });
        srv.start();
        return srv;
    }

    /** 115 mock: real file sits in the target folder, but the cloud-download task list is already empty. */
    private static MockWebServer mock115TreeNoTasks(final String realName, final String pickCode, final String fid) throws Exception {
        final MockWebServer srv = new MockWebServer();
        srv.setDispatcher(new okhttp3.mockwebserver.Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest req) {
                String path = req.getPath() == null ? "" : req.getPath();
                if (path.contains("ac=task_lists")) return jsonResp("{\"state\":true,\"tasks\":[]}");
                if (path.startsWith("/files/search")) return jsonResp("{\"state\":true,\"data\":[],\"count\":0}");
                if (path.startsWith("/files/add")) return jsonResp("{\"state\":true,\"cid\":\"300\"}");
                if (path.startsWith("/files")) {
                    String cid = formValue(path.replaceFirst("^[^?]*\\??", ""), "cid");
                    if ("0".equals(cid)) return jsonResp("{\"state\":true,\"data\":[{\"fid\":\"0\",\"cid\":\"100\",\"n\":\"MetaStream\",\"ico\":\"folder\"}],\"count\":1}");
                    if ("100".equals(cid)) return jsonResp("{\"state\":true,\"data\":[{\"fid\":\"0\",\"cid\":\"200\",\"n\":\"电影\",\"ico\":\"folder\"}],\"count\":1}");
                    if ("200".equals(cid)) return jsonResp("{\"state\":true,\"data\":[{\"fid\":\"0\",\"cid\":\"300\",\"n\":\"给阿嬷的情书\",\"ico\":\"folder\"}],\"count\":1}");
                    if ("300".equals(cid)) {
                        return jsonResp("{\"state\":true,\"data\":[{\"fid\":\"" + fid + "\",\"cid\":\"300\",\"n\":\"" + realName
                                + "\",\"s\":123456,\"pc\":\"" + pickCode + "\"}],\"count\":1}");
                    }
                    return jsonResp("{\"state\":true,\"data\":[],\"count\":0}");
                }
                return new MockResponse().setResponseCode(404);
            }
        });
        srv.start();
        return srv;
    }
}
