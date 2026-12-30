package app.metastream.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Collections;
import org.junit.Test;

/** Gson mapping tests for the JSON contract with the Go server. */
public class ModelsTest {
    private final Gson gson = new Gson();

    @Test
    public void unifiedItemKey_combinesSourceTypeAndId() {
        Models.UnifiedItem it = new Models.UnifiedItem();
        assertEquals("tmdb|movie|0", it.key());
        it.source = "douban";
        it.mediaType = "tv";
        it.id = 42;
        assertEquals("douban|tv|42", it.key());
    }

    @Test
    public void resourceKind_detectsMagnetEd2kAnd115() {
        Models.Resource r = new Models.Resource();
        assertEquals("115", r.kind());
        assertFalse(r.isMagnet());
        assertFalse(r.isEd2k());

        r.shareLink = "magnet:?xt=urn:btih:abc";
        assertTrue(r.isMagnet());
        assertFalse(r.isEd2k());
        assertEquals("magnet", r.kind());

        r.shareLink = "  MAGNET:?xt=urn:btih:def";
        assertEquals("magnet", r.kind());

        r.shareLink = "ED2K://|file|movie.mkv|123|ABC|/";
        assertTrue(r.isEd2k());
        assertFalse(r.isMagnet());
        assertEquals("ed2k", r.kind());

        // Type metadata is used when the link itself is not exposed yet.
        Models.Resource byType = new Models.Resource();
        byType.resourceType = "magnet";
        assertTrue(byType.isMagnet());
        assertEquals("magnet", byType.kind());

        Models.Resource byDisplay = new Models.Resource();
        byDisplay.resourceTypeDisplay = "115 分享磁力链接";
        assertTrue(byDisplay.isMagnet());

        Models.Resource ed2kType = new Models.Resource();
        ed2kType.resourceType = "ed2k";
        assertEquals("ed2k", ed2kType.kind());

        Models.Resource ed2kDisplay = new Models.Resource();
        ed2kDisplay.resourceTypeDisplay = "电驴链接";
        assertEquals("ed2k", ed2kDisplay.kind());

        Models.Resource emule = new Models.Resource();
        emule.resourceType = "eMule";
        assertEquals("ed2k", emule.kind());

        Models.Resource share = new Models.Resource();
        share.resourceType = "115";
        share.resourceTypeDisplay = "115网盘";
        share.shareLink = "https://115.com/s/abc";
        assertEquals("115", share.kind());

        Models.Resource nulls = new Models.Resource();
        nulls.shareLink = null;
        nulls.resourceType = null;
        nulls.resourceTypeDisplay = null;
        assertEquals("115", nulls.kind());
        assertFalse(nulls.isMagnet());
        assertFalse(nulls.isEd2k());
    }

    @Test
    public void requestStats_sumsAllBuckets() {
        Models.RequestStats s = new Models.RequestStats();
        assertEquals(0, s.total());
        s.search = 1;
        s.resources = 2;
        s.access = 3;
        s.login = 4;
        assertEquals(10, s.total());
    }

    @Test
    public void resource_deserializesSnakeCaseFields() {
        String json = "{"
                + "\"id\":7,"
                + "\"resource_type\":\"115\","
                + "\"resource_type_display\":\"115网盘\","
                + "\"share_link\":\"https://115.com/s/abc\","
                + "\"extraction_code\":\"xy\","
                + "\"description\":\"4K 原盘\","
                + "\"file_size\":\"4.2 GB\","
                + "\"resolution\":\"2160p\","
                + "\"link_exposed\":true,"
                + "\"added_by\":\"admin\","
                + "\"added_at\":\"2024-01-01T00:00:00Z\","
                + "\"in_library\":true,"
                + "\"in_library_exact\":false,"
                + "\"in_library_note\":\"该影片已在影视库中\","
                + "\"priority\":{\"resolution\":\"2160p\",\"format\":\"mkv\",\"disc\":\"remux\",\"audio\":\"truehd\",\"tags\":[\"HDR\",\"DV\"],\"score\":88}"
                + "}";
        Models.Resource r = gson.fromJson(json, Models.Resource.class);
        assertEquals(7, r.id);
        assertEquals("115", r.resourceType);
        assertEquals("115网盘", r.resourceTypeDisplay);
        assertEquals("https://115.com/s/abc", r.shareLink);
        assertEquals("xy", r.extractionCode);
        assertEquals("4K 原盘", r.description);
        assertEquals("4.2 GB", r.fileSize);
        assertEquals("2160p", r.resolution);
        assertTrue(r.linkExposed);
        assertEquals("admin", r.addedBy);
        assertTrue(r.inLibrary);
        assertFalse(r.inLibraryExact);
        assertEquals("该影片已在影视库中", r.inLibraryNote);
        assertNotNull(r.priority);
        assertEquals(88, r.priority.score);
        assertEquals("truehd", r.priority.audio);
        assertEquals(2, r.priority.tags.size());
        assertEquals("HDR", r.priority.tags.get(0));
        assertEquals("115", r.kind());
    }

    @Test
    public void cueMovie_deserializesSnakeCaseFields() {
        String json = "{\"id\":10,\"title\":\"沙丘2\",\"cover\":\"/c.jpg\",\"backdrop_url\":\"/b.jpg\","
                + "\"movie_type\":\"movie\",\"movie_type_display\":\"电影\",\"tmdb_id\":\"693134\","
                + "\"release_year\":2024,\"year\":2024,\"region\":\"美国\"}";
        Models.CueMovie m = gson.fromJson(json, Models.CueMovie.class);
        assertEquals(10, m.id);
        assertEquals("沙丘2", m.title);
        assertEquals("/b.jpg", m.backdropUrl);
        assertEquals("movie", m.movieType);
        assertEquals("电影", m.movieTypeDisplay);
        assertEquals("693134", m.tmdbId);
        assertEquals(2024, m.releaseYear);
        assertEquals("美国", m.region);
    }

    @Test
    public void findResult_deserializesCandidatesAndResources() {
        String json = "{"
                + "\"title\":\"沙丘2\",\"query\":\"Dune Part Two\",\"firstResourceId\":88,\"cached\":false,"
                + "\"requests\":{\"search\":1,\"resources\":2,\"access\":1,\"login\":1},"
                + "\"candidates\":[{"
                + "\"score\":0.95,\"allCount\":5,\"total115\":1,\"totalMagnet\":2,\"totalEd2k\":2,\"checked\":true,"
                + "\"movie\":{\"id\":10,\"title\":\"沙丘2\",\"movie_type\":\"movie\",\"movie_type_display\":\"电影\",\"tmdb_id\":\"693134\",\"release_year\":2024,\"region\":\"美国\"},"
                + "\"resources\":[{\"id\":88,\"resource_type\":\"115\",\"share_link\":\"https://115.com/s/x\",\"in_library\":true,\"priority\":{\"score\":95,\"resolution\":\"2160p\",\"tags\":[\"HDR\"]}}]"
                + "}]}";
        Models.FindResult res = gson.fromJson(json, Models.FindResult.class);
        assertEquals("沙丘2", res.title);
        assertEquals(88, res.firstResourceId);
        assertFalse(res.cached);
        assertEquals(5, res.requests.total());
        assertEquals(1, res.candidates.size());
        Models.Candidate c = res.candidates.get(0);
        assertEquals(0.95, c.score, 1e-9);
        assertEquals(5, c.allCount);
        assertEquals(1, c.total115);
        assertEquals(2, c.totalMagnet);
        assertEquals(2, c.totalEd2k);
        assertTrue(c.checked);
        assertEquals("电影", c.movie.movieTypeDisplay);
        assertEquals(1, c.resources.size());
        Models.Resource r = c.resources.get(0);
        assertEquals(88, r.id);
        assertTrue(r.inLibrary);
        assertEquals("115", r.kind());
        assertEquals(95, r.priority.score);
    }

    @Test
    public void playInfo_defaultsAndProbeDeserialization() {
        Models.PlayInfo empty = gson.fromJson("{}", Models.PlayInfo.class);
        assertEquals("direct", empty.mode);
        assertEquals("302", empty.playMode);
        assertEquals("movie", empty.mediaType);
        assertEquals(-1, empty.episodeIndex);
        assertFalse(empty.iso);
        assertFalse(empty.toneMap);

        String json = "{\"id\":\"m1\",\"title\":\"沙丘2\",\"mode\":\"direct\",\"playMode\":\"302\",\"duration\":9360,\"position\":120.5,"
                + "\"directUrl\":\"/api/play/m1/direct\",\"canDirect\":true,\"canRelay\":true,\"iso\":false,\"toneMap\":true,\"hdr\":\"HDR10\","
                + "\"preferredAudioIndex\":1,\"nextId\":\"m2\",\"prevId\":\"\",\"episodes\":[{\"id\":\"m2\",\"season\":0,\"episode\":0,\"fileName\":\"b.mkv\",\"label\":\"第二部\"}],"
                + "\"probe\":{\"format\":\"mkv\",\"duration\":9360,"
                + "\"video\":{\"index\":0,\"codecName\":\"hevc\",\"width\":3840,\"height\":2160,\"hdrType\":\"HDR10\",\"bitDepth\":10,\"fps\":23.976},"
                + "\"audios\":[{\"index\":1,\"codecName\":\"truehd\",\"channels\":8,\"language\":\"eng\"},{\"index\":2,\"codecName\":\"aac\",\"channels\":2,\"language\":\"chi\"}]}}";
        Models.PlayInfo p = gson.fromJson(json, Models.PlayInfo.class);
        assertEquals("m1", p.id);
        assertEquals(9360.0, p.duration, 1e-9);
        assertEquals(120.5, p.position, 1e-9);
        assertTrue(p.canDirect);
        assertTrue(p.toneMap);
        assertEquals("HDR10", p.hdr);
        assertEquals(1, p.preferredAudioIndex);
        assertEquals("m2", p.nextId);
        assertNotNull(p.episodes);
        assertEquals("第二部", p.episodes.get(0).label);
        assertNotNull(p.probe);
        assertEquals("mkv", p.probe.format);
        assertEquals("hevc", p.probe.video.codecName);
        assertEquals(3840, p.probe.video.width);
        assertEquals(2, p.probe.audios.size());
        assertEquals("truehd", p.probe.audios.get(0).codecName);
        assertEquals(8, p.probe.audios.get(0).channels);
        assertEquals("chi", p.probe.audios.get(1).language);
    }

    @Test
    public void transferRequest_defaultsAndJsonShape() {
        Models.TransferRequest req = new Models.TransferRequest();
        assertEquals("", req.shareLink);
        assertEquals("", req.receiveCode);
        assertEquals("movie", req.mediaType);
        assertNotNull(req.genres);
        assertNotNull(req.countries);
        assertNotNull(req.genreIds);
        assertNotNull(req.originCountry);
        assertNull(req.magnet);
        assertNull(req.link);

        String json = gson.toJson(req);
        assertTrue(json.contains("\"mediaType\":\"movie\""));
        assertFalse("null optional fields must be omitted", json.contains("\"magnet\""));
        assertFalse(json.contains("\"link\""));

        Models.TransferRequest filled = new Models.TransferRequest();
        filled.shareLink = "https://115.com/s/x";
        filled.receiveCode = "ab";
        filled.magnet = "magnet:?xt=urn:btih:abc";
        String filledJson = gson.toJson(filled);
        JsonObject o = JsonParser.parseString(filledJson).getAsJsonObject();
        assertEquals("https://115.com/s/x", o.get("shareLink").getAsString());
        assertEquals("ab", o.get("receiveCode").getAsString());
        assertEquals("magnet:?xt=urn:btih:abc", o.get("magnet").getAsString());
    }

    @Test
    public void transferResponse_deserializesResultItems() {
        String json = "{\"ok\":true,\"folder\":\"沙丘2 (2024)\",\"panPath\":\"/MetaStream/电影/沙丘2\",\"category\":\"电影\",\"mount\":\"MetaStream\","
                + "\"completed\":true,\"watching\":false,\"count\":1,\"updated\":1,\"mergedGroups\":0,\"versionFiles\":0,"
                + "\"items\":[{\"id\":\"lib-1\",\"fileName\":\"Dune.Part.Two.2024.2160p.mkv\",\"size\":22000000000,\"season\":0,\"episode\":0,"
                + "\"strmPath\":\"/data/strm/电影/沙丘2.strm\",\"title\":\"沙丘2\"}]}";
        Models.TransferResponse r = gson.fromJson(json, Models.TransferResponse.class);
        assertTrue(r.ok);
        assertEquals("沙丘2 (2024)", r.folder);
        assertEquals("/MetaStream/电影/沙丘2", r.panPath);
        assertEquals("电影", r.category);
        assertEquals("MetaStream", r.mount);
        assertTrue(r.completed);
        assertFalse(r.watching);
        assertEquals(1, r.count);
        assertEquals(1, r.items.size());
        assertEquals("lib-1", r.items.get(0).id);
        assertEquals(22000000000L, r.items.get(0).size);
        assertEquals("/data/strm/电影/沙丘2.strm", r.items.get(0).strmPath);

        Models.TransferResponse empty = gson.fromJson("{}", Models.TransferResponse.class);
        assertEquals("MetaStream", empty.mount);
        assertNotNull(empty.items);
        assertTrue(empty.items.isEmpty());
    }

    @Test
    public void libraryResponse_andLibCard() {
        String json = "{\"items\":[{\"id\":\"m1\",\"title\":\"沙丘2\",\"mediaType\":\"movie\",\"year\":2024,\"size\":100,"
                + "\"episodeCount\":0,\"watchedCount\":0,\"seriesPct\":0,\"versionCount\":2,"
                + "\"versions\":[{\"id\":\"v2\",\"fileName\":\"2160p.mkv\",\"resolution\":\"2160p\",\"size\":99,\"score\":90,\"tags\":[\"HDR\"]}]}],"
                + "\"total\":1,\"page\":1,\"pageSize\":24,\"totalPages\":1,\"counts\":{\"movie\":1,\"tv\":0},\"strmDir\":\"/data/strm\",\"metaPending\":false}";
        Models.LibraryResponse resp = gson.fromJson(json, Models.LibraryResponse.class);
        assertEquals(1, resp.total);
        assertEquals(1, resp.totalPages);
        assertEquals(Integer.valueOf(1), resp.counts.get("movie"));
        assertEquals("/data/strm", resp.strmDir);
        assertFalse(resp.metaPending);
        Models.LibCard card = resp.items.get(0);
        assertEquals("m1", card.id);
        assertEquals(2, card.versionCount);
        assertEquals(1, card.versions.size());
        assertEquals("2160p", card.versions.get(0).resolution);
        assertEquals(90, card.versions.get(0).score);
    }

    @Test
    public void requestPayloadHelpers_useServerFieldNames() {
        JsonObject login = JsonParser.parseString(gson.toJson(new Models.LoginRequest("admin", "pw"))).getAsJsonObject();
        assertEquals("admin", login.get("username").getAsString());
        assertEquals("pw", login.get("password").getAsString());

        JsonObject pwd = JsonParser.parseString(gson.toJson(new Models.PasswordRequest("old", "new"))).getAsJsonObject();
        assertEquals("old", pwd.get("oldPassword").getAsString());
        assertEquals("new", pwd.get("newPassword").getAsString());

        JsonObject pm = JsonParser.parseString(gson.toJson(new Models.PlayModeRequest("relay"))).getAsJsonObject();
        assertEquals("relay", pm.get("playMode").getAsString());
        assertEquals(1, pm.size());

        Models.FindResourcesRequest fr = new Models.FindResourcesRequest("沙丘2", null, 2024, 693134, "movie");
        assertEquals("", fr.originalTitle);
        assertEquals("沙丘2", fr.title);
        assertEquals(2024, fr.year);
        assertEquals(693134, fr.tmdbId);
        assertEquals("movie", fr.mediaType);
        JsonObject frJson = JsonParser.parseString(gson.toJson(fr)).getAsJsonObject();
        assertEquals("沙丘2", frJson.get("title").getAsString());
        assertEquals("", frJson.get("originalTitle").getAsString());
        assertEquals(2024, frJson.get("year").getAsInt());
        assertEquals(693134, frJson.get("tmdbId").getAsInt());
        assertEquals("movie", frJson.get("mediaType").getAsString());
    }

    @Test
    public void logConfig_serializesExpectedKeysAndDefaults() {
        Models.LogConfig cfg = new Models.LogConfig();
        assertEquals("info", cfg.level);
        assertTrue(cfg.console);
        assertTrue(cfg.file);
        assertEquals(30, cfg.retainDays);
        assertEquals(20, cfg.maxFileMB);
        assertEquals(20000, cfg.maxRecords);

        cfg.level = "debug";
        cfg.console = false;
        cfg.retainDays = 7;
        JsonObject o = JsonParser.parseString(gson.toJson(cfg)).getAsJsonObject();
        assertEquals("debug", o.get("level").getAsString());
        assertFalse(o.get("console").getAsBoolean());
        assertTrue(o.get("file").getAsBoolean());
        assertEquals(7, o.get("retainDays").getAsInt());
        assertEquals(20, o.get("maxFileMB").getAsInt());
        assertEquals(20000, o.get("maxRecords").getAsInt());
    }

    @Test
    public void logsResponse_andAbout() {
        String logs = "{\"items\":[{\"id\":1,\"time\":\"2024-01-01T00:00:00Z\",\"level\":\"error\",\"category\":\"http\",\"message\":\"boom\",\"status\":500,\"durationMs\":12,\"path\":\"/api/x\"}],"
                + "\"total\":1,\"limit\":50,\"offset\":0,\"stats\":{\"total\":1,\"error24h\":1,\"requests24h\":10,\"avgMs24h\":3},"
                + "\"files\":{\"enabled\":true,\"dir\":\"/logs\",\"totalBytes\":100,\"fileCount\":1,\"files\":[{\"name\":\"app.log\",\"size\":100}]},"
                + "\"config\":{\"level\":\"debug\",\"console\":false,\"file\":true,\"retainDays\":7,\"maxFileMB\":10,\"maxRecords\":500}}";
        Models.LogsResponse lr = gson.fromJson(logs, Models.LogsResponse.class);
        assertEquals(1, lr.items.size());
        assertEquals("error", lr.items.get(0).level);
        assertEquals(500, lr.items.get(0).status);
        assertEquals(1, lr.stats.error24h);
        assertEquals(10, lr.stats.requests24h);
        assertEquals("app.log", lr.files.files.get(0).name);
        assertEquals(7, lr.config.retainDays);

        String about = "{\"version\":\"0.4.5\",\"goVersion\":\"go1.23\",\"platform\":\"linux/amd64\",\"repo\":\"https://github.com/cvpia/MetaStream\","
                + "\"database\":{\"engine\":\"SQLite\",\"sizeBytes\":1024,\"libraryCount\":5,\"transferCount\":9,\"schemaVersion\":3,\"journalMode\":\"WAL\"},"
                + "\"libraryCount\":5,\"recentTransfers\":[{\"id\":1,\"kind\":\"transfer\",\"title\":\"沙丘2\",\"status\":\"done\",\"itemCount\":1}]}";
        Models.About ab = gson.fromJson(about, Models.About.class);
        assertEquals("0.4.5", ab.version);
        assertEquals("SQLite", ab.database.engine);
        assertEquals(5, ab.database.libraryCount);
        assertEquals(9, ab.database.transferCount);
        assertEquals("沙丘2", ab.recentTransfers.get(0).title);
        assertEquals("MetaStream", ab.mount);

        Models.About defaults = gson.fromJson("{}", Models.About.class);
        assertEquals("https://github.com/cvpia/MetaStream", defaults.repo);
        assertNotNull(defaults.database);
        assertNotNull(defaults.recentTransfers);
    }

    @Test
    public void bootstrapAndAutoPlan_defaultsMergeWithPayload() {
        Models.Bootstrap b = gson.fromJson("{}", Models.Bootstrap.class);
        assertEquals("MetaStream", b.mount);
        assertEquals("moviepilot", b.categoryMode);
        assertNotNull(b.ui);
        assertEquals("dark", b.ui.theme);
        assertNotNull(b.play);
        assertEquals("auto", b.play.encoder);
        assertNotNull(b.autoPlan);
        assertNotNull(b.autoPlan.priority);
        assertEquals(60, b.autoPlan.intervalSec);
        assertNotNull(b.autoPlan.rules);

        String json = "{\"version\":\"0.4.5\",\"libraryCount\":12,\"ui\":{\"theme\":\"light\",\"accent\":\"#ff0000\"},"
                + "\"play\":{\"encoder\":\"nvenc\",\"directFallback\":true,\"hwCache\":{\"recommended\":\"nvenc\",\"ffmpegOk\":true}},"
                + "\"pan115\":{\"hasCookie\":true},\"autoPlan\":{\"enabled\":true,\"intervalSec\":120,"
                + "\"rules\":[{\"id\":\"r1\",\"name\":\"高分新片\",\"maxItems\":3}],\"priority\":{\"resolution\":\"2160p\",\"prefer115\":false}}}";
        Models.Bootstrap full = gson.fromJson(json, Models.Bootstrap.class);
        assertEquals("0.4.5", full.version);
        assertEquals(12, full.libraryCount);
        assertEquals("light", full.ui.theme);
        assertEquals("nvenc", full.play.encoder);
        assertTrue(full.play.directFallback);
        assertEquals("nvenc", full.play.hwCache.recommended);
        assertTrue(full.pan115.hasCookie);
        assertTrue(full.autoPlan.enabled);
        assertEquals(120, full.autoPlan.intervalSec);
        assertEquals(600, full.autoPlan.scanIntervalSec);
        assertEquals(1, full.autoPlan.rules.size());
        Models.AutoPlanRule rule = full.autoPlan.rules.get(0);
        assertEquals("高分新片", rule.name);
        assertEquals(3, rule.maxItems);
        assertEquals("tmdb", rule.source);
        assertEquals("movie", rule.mediaType);
        assertEquals("all", rule.category);
        assertEquals("any", rule.kind);
        assertTrue(rule.enabled);
        assertEquals("2160p", full.autoPlan.priority.resolution);
        assertFalse(full.autoPlan.priority.prefer115);
    }

    @Test
    public void qrAndAccountAnd115_models() {
        Models.QRStatus st = gson.fromJson("{\"status\":2,\"msg\":\"登录成功\",\"done\":true,\"cookieSaved\":true,\"retry\":false,"
                + "\"account\":{\"userId\":\"100\",\"userName\":\"nick\",\"forever\":true,\"spaceTotal\":1000}}", Models.QRStatus.class);
        assertEquals(2, st.status);
        assertEquals("登录成功", st.msg);
        assertTrue(st.done);
        assertTrue(st.cookieSaved);
        assertFalse(st.retry);
        assertEquals("100", st.account.userId);
        assertEquals("nick", st.account.userName);
        assertTrue(st.account.forever);
        assertEquals(1000L, st.account.spaceTotal);

        Models.AccountResponse ar = gson.fromJson("{\"account\":{\"userId\":\"100\"},\"stale\":true,\"warning\":\"Cookie 已过期\"}", Models.AccountResponse.class);
        assertTrue(ar.stale);
        assertEquals("Cookie 已过期", ar.warning);
        assertEquals("100", ar.account.userId);

        Models.AccountList list = gson.fromJson("{\"users\":[{\"id\":\"u1\",\"username\":\"admin\",\"role\":\"admin\",\"isAdmin\":true},{\"id\":\"u2\",\"username\":\"bob\",\"role\":\"member\"}],\"selfId\":\"u1\"}", Models.AccountList.class);
        assertEquals(2, list.users.size());
        assertEquals("u1", list.selfId);
        assertTrue(list.users.get(0).isAdmin);
        assertEquals("302", list.users.get(1).playMode);

        Models.BackgroundUploadResponse up = gson.fromJson("{\"ok\":true,\"bgImage\":\"/api/settings/ui/background?v=1\","
                + "\"ui\":{\"theme\":\"dark\",\"accent\":\"#00c8a0\",\"bgColor\":\"#112233\",\"bgImage\":\"/api/settings/ui/background?v=1\"}}", Models.BackgroundUploadResponse.class);
        assertTrue(up.ok);
        assertEquals("/api/settings/ui/background?v=1", up.bgImage);
        assertEquals("#112233", up.ui.bgColor);
    }

    @Test
    public void hwCache_andMetaData() {
        Models.HWCache hw = gson.fromJson("{\"recommended\":\"nvenc\",\"ffmpegOk\":true,\"encoders\":{\"h264_nvenc\":true,\"libx264\":true},"
                + "\"encodersHevc\":{\"hevc_nvenc\":true},\"hwaccels\":[\"cuda\",\"qsv\"],\"gpus\":[{\"name\":\"RTX 4090\",\"vendor\":\"nvidia\"}]}", Models.HWCache.class);
        assertEquals("nvenc", hw.recommended);
        assertTrue(hw.ffmpegOk);
        assertEquals(Boolean.TRUE, hw.encoders.get("h264_nvenc"));
        assertEquals(Boolean.TRUE, hw.encodersHevc.get("hevc_nvenc"));
        assertEquals(2, hw.hwaccels.size());
        assertEquals("RTX 4090", hw.gpus.get(0).name);

        Models.MetaData md = gson.fromJson("{\"years\":[{\"key\":\"2024\",\"label\":\"2024\"}],\"regions\":[{\"key\":\"chinese\",\"label\":\"华语\"}],"
                + "\"tmdb\":{\"movie\":[{\"key\":\"popular\",\"label\":\"热门\"}]},\"ratings\":[{\"key\":\"8\",\"label\":\"8 分以上\"}]}", Models.MetaData.class);
        assertEquals("2024", md.years.get(0).key);
        assertEquals("华语", md.regions.get(0).label);
        assertEquals("热门", md.tmdb.get("movie").get(0).label);
        assertEquals("8 分以上", md.ratings.get(0).label);

        Models.DiscoverResponse dr = gson.fromJson("{\"source\":\"tmdb\",\"type\":\"tv\",\"page\":2,\"totalPages\":5,\"total\":100,"
                + "\"items\":[{\"id\":1399,\"source\":\"tmdb\",\"mediaType\":\"tv\",\"title\":\"权力的游戏\",\"year\":\"2011\",\"vote\":8.4}]}", Models.DiscoverResponse.class);
        assertEquals("tv", dr.type);
        assertEquals(2, dr.page);
        assertEquals(5, dr.totalPages);
        assertEquals("权力的游戏", dr.items.get(0).title);
        assertEquals(8.4, dr.items.get(0).vote, 1e-9);

        Models.SearchResponse sr = gson.fromJson("{\"q\":\"沙丘\",\"tmdb\":{\"items\":[{\"id\":1,\"title\":\"沙丘\"}],\"total\":1},"
                + "\"douban\":{\"items\":[],\"total\":0,\"error\":\"\"}}", Models.SearchResponse.class);
        assertEquals("沙丘", sr.q);
        assertEquals(1, sr.tmdb.items.size());
        assertEquals(0, sr.douban.items.size());

        Models.LibStatus ls = gson.fromJson("{\"tmdb\":[\"movie:550\"],\"titles\":[\"沙丘2\"],\"titleYears\":[\"沙丘2|2024\"]}", Models.LibStatus.class);
        assertTrue(ls.tmdb.contains("movie:550"));
        assertTrue(ls.titleYears.contains("沙丘2|2024"));
        assertEquals(Collections.singletonList("沙丘2"), ls.titles);
    }
}
