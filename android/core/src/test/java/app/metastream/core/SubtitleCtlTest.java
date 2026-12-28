package app.metastream.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.util.Base64;
import androidx.test.core.app.ApplicationProvider;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Subtitle controller: local import, offset lookup, embedded mode, persistence and server downloads. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SubtitleCtlTest {
    private static final String SRT = "1\n00:00:01,000 --> 00:00:03,000\nHello\n\n2\n00:00:05,000 --> 00:00:07,000\nWorld\n";

    private Context ctx;
    private Core core;

    @Before
    public void setUp() {
        ctx = ApplicationProvider.getApplicationContext();
        ctx.getSharedPreferences("ms_sub_prefs", Context.MODE_PRIVATE).edit().clear().commit();
        ctx.getSharedPreferences("metastream_prefs", Context.MODE_PRIVATE).edit().clear().commit();
        core = TestSupport.freshCore(ctx, "http://127.0.0.1:1");
    }

    @Test
    public void applyRaw_srtLoadsCuesAndNotifies() throws Exception {
        SubtitleCtl c = new SubtitleCtl(core, "item-1");
        final int[] changed = {0};
        c.setListener(() -> changed[0]++);

        c.applyRaw(SRT, "movie.srt", "中文");

        assertEquals(SubtitleCtl.MODE_FILE, c.mode);
        assertTrue(c.active());
        assertTrue(changed[0] >= 1);
        assertFalse(c.useEmbeddedTrack());
        assertEquals("中文", c.stateLabel());
        assertEquals("movie.srt", c.fileName);
        assertEquals("中文", c.label);
        assertEquals(0.0, c.offset, 1e-9);
        assertEquals("+0.0s", c.offsetText());
        assertEquals(2, c.cues.size());
        assertEquals("Hello", c.textAt(1.0));
        assertEquals("Hello", c.textAt(2.5));
        assertNull(c.textAt(4.0));
        assertEquals("World", c.textAt(6.9));
        assertEquals(1, changed[0]);
    }

    @Test
    public void applyRaw_defaultsLabelAndFileName() throws Exception {
        SubtitleCtl c = new SubtitleCtl(core, "item-defaults");
        c.applyRaw(SRT, "", "");
        assertEquals("subtitle.srt", c.fileName);
        assertEquals("subtitle.srt", c.label);
        assertEquals("subtitle.srt", c.stateLabel());

        c.applyRaw(SRT, null, null);
        assertEquals("subtitle.srt", c.fileName);

        c.applyRaw(SRT, "a.vtt", null);
        assertEquals("a.vtt", c.label);
    }

    @Test
    public void applyRaw_acceptsUtf16BytesAndBase64DataUri() throws Exception {
        byte[] le = SRT.getBytes(StandardCharsets.UTF_16LE);
        byte[] bom = new byte[le.length + 2];
        bom[0] = (byte) 0xFF;
        bom[1] = (byte) 0xFE;
        System.arraycopy(le, 0, bom, 2, le.length);

        SubtitleCtl c = new SubtitleCtl(core, "item-bytes");
        c.applyRaw(bom, "bom.srt", "UTF-16 字幕");
        assertEquals(SubtitleCtl.MODE_FILE, c.mode);
        assertEquals("UTF-16 字幕", c.label);
        assertEquals(2, c.cues.size());
        assertEquals("World", c.textAt(6.0));

        String b64 = Base64.encodeToString(SRT.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        c.applyBase64("data:application/x-subrip;base64," + b64, "b64.srt", "下载字幕");
        assertEquals("下载字幕", c.stateLabel());
        assertEquals("b64.srt", c.fileName);
        assertEquals("Hello", c.textAt(2.0));
    }

    @Test
    public void applyRaw_rejectsUnparseableContent() {
        SubtitleCtl c = new SubtitleCtl(core, "item-bad");
        try {
            c.applyRaw("this is not a subtitle file", "bad.srt", "坏字幕");
            fail("expected ApiException");
        } catch (ApiException e) {
            assertTrue(e.getMessage().contains("未能解析字幕内容"));
            assertEquals(422, e.status);
        }
        assertFalse(c.active());
        assertNull(c.textAt(1.0));
    }

    @Test
    public void offset_roundsResetsAndShiftsLookup() throws Exception {
        SubtitleCtl c = new SubtitleCtl(core, "item-offset");
        c.applyRaw(SRT, "movie.srt", "中文");

        c.addOffset(0.5);
        assertEquals(0.5, c.offset, 1e-9);
        assertEquals("+0.5s", c.offsetText());
        assertNull(c.textAt(0.4));             // 0.4 + 0.5 = 0.9, before first cue
        assertEquals("Hello", c.textAt(0.6));  // 1.1
        assertEquals("World", c.textAt(4.6));  // 5.1

        c.setOffset(0.26);
        assertEquals(0.3, c.offset, 1e-9);
        assertEquals("+0.3s", c.offsetText());

        c.setOffset(-1.04);
        assertEquals(-1.0, c.offset, 1e-9);
        assertEquals("-1.0s", c.offsetText());
        assertEquals("Hello", c.textAt(2.0));  // 2.0 - 1.0 = 1.0

        c.addOffset(0);
        assertEquals(0.0, c.offset, 1e-9);
        assertEquals("+0.0s", c.offsetText());
    }

    @Test
    public void disableAndEmbeddedModes() throws Exception {
        SubtitleCtl c = new SubtitleCtl(core, "item-modes");
        c.applyRaw(SRT, "movie.srt", "中文");

        c.useEmbedded(2);
        assertEquals(SubtitleCtl.MODE_EMBEDDED, c.mode);
        assertEquals(2, c.embeddedIndex);
        assertTrue(c.useEmbeddedTrack());
        assertTrue(c.active());
        assertEquals("内嵌字幕", c.stateLabel());
        assertNull(c.textAt(1.5));

        c.setEmbeddedListSize(1);
        assertEquals(0, c.embeddedIndex);
        c.setEmbeddedListSize(3);
        assertEquals(0, c.embeddedIndex);

        c.useEmbedded(-5);
        assertEquals(0, c.embeddedIndex);

        c.disable();
        assertEquals(SubtitleCtl.MODE_OFF, c.mode);
        assertFalse(c.active());
        assertEquals("关闭", c.stateLabel());
        assertEquals(-1, c.embeddedIndex);
        assertNull(c.textAt(1.5));

        SubtitleCtl fresh = new SubtitleCtl(core, "item-never-embedded");
        fresh.setEmbeddedListSize(0);
        assertEquals(-1, fresh.embeddedIndex);
    }

    @Test
    public void persistence_restoresFileLabelAndOffset() throws Exception {
        SubtitleCtl c = new SubtitleCtl(core, "item-persist");
        c.applyRaw(SRT, "persist.srt", "中文字幕");
        c.setOffset(0.5);

        SubtitleCtl restored = new SubtitleCtl(core, "item-persist");
        assertTrue(restored.restore());
        assertEquals(SubtitleCtl.MODE_FILE, restored.mode);
        assertTrue(restored.active());
        assertEquals("persist.srt", restored.fileName);
        assertEquals("中文字幕", restored.label);
        assertEquals("中文字幕", restored.stateLabel());
        assertEquals(0.5, restored.offset, 1e-9);
        assertEquals(2, restored.cues.size());
        assertEquals("Hello", restored.textAt(0.6));

        c.disable();
        SubtitleCtl afterDisable = new SubtitleCtl(core, "item-persist");
        assertFalse(afterDisable.restore());
        assertEquals(SubtitleCtl.MODE_OFF, afterDisable.mode);
        assertFalse(afterDisable.active());

        SubtitleCtl unknown = new SubtitleCtl(core, "item-no-such-sub");
        assertFalse(unknown.restore());
        assertNull(unknown.cues);
    }

    @Test
    public void download_searchAndFetchUrl_useServerApi() throws Exception {
        MockWebServer server = new MockWebServer();
        server.start();
        try {
            core.api.setServer(server.url("/").toString());
            String b64 = Base64.encodeToString(SRT.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);

            // search
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "application/json; charset=utf-8")
                    .setBody("{\"keyConfigured\":true,\"total\":1,\"results\":[{\"fileId\":99,\"fileName\":\"Dune.srt\",\"langLabel\":\"简体中文\"}]}"));
            SubtitleCtl c = new SubtitleCtl(core, "net-item");
            Models.SubSearchResponse sr = c.search("Dune", "zh-CN,en", "auto");
            RecordedRequest searchReq = server.takeRequest(5, TimeUnit.SECONDS);
            assertNotNull(searchReq);
            assertEquals("GET", searchReq.getMethod());
            assertEquals("/api/play/net-item/subtitles/search", searchReq.getRequestUrl().encodedPath());
            assertEquals("auto", searchReq.getRequestUrl().queryParameter("mode"));
            assertEquals("zh-CN,en", searchReq.getRequestUrl().queryParameter("lang"));
            assertEquals("Dune", searchReq.getRequestUrl().queryParameter("q"));
            assertTrue(sr.keyConfigured);
            assertEquals(1, sr.results.size());
            assertEquals(99L, sr.results.get(0).fileId);

            // download
            JsonObject dl = new JsonObject();
            dl.addProperty("fileName", "Dune.2024.zh.srt");
            dl.addProperty("data", b64);
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "application/json; charset=utf-8")
                    .setBody(dl.toString()));
            c.download(99L, "OpenSubtitles 中文");
            RecordedRequest dlReq = server.takeRequest(5, TimeUnit.SECONDS);
            assertEquals("POST", dlReq.getMethod());
            assertEquals("/api/subtitles/download", dlReq.getRequestUrl().encodedPath());
            JsonObject dlBody = JsonParser.parseString(dlReq.getBody().readUtf8()).getAsJsonObject();
            assertEquals(99L, dlBody.get("fileId").getAsLong());
            assertEquals(SubtitleCtl.MODE_FILE, c.mode);
            assertEquals("OpenSubtitles 中文", c.label);
            assertEquals("Dune.2024.zh.srt", c.fileName);
            assertEquals("Hello", c.textAt(1.5));

            // fetch-url
            JsonObject fu = new JsonObject();
            fu.addProperty("fileName", "web.srt");
            fu.addProperty("data", b64);
            server.enqueue(new MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "application/json; charset=utf-8")
                    .setBody(fu.toString()));
            c.fetchUrl("https://sub.example/a.srt");
            RecordedRequest fuReq = server.takeRequest(5, TimeUnit.SECONDS);
            assertEquals("/api/subtitles/fetch-url", fuReq.getRequestUrl().encodedPath());
            JsonObject fuBody = JsonParser.parseString(fuReq.getBody().readUtf8()).getAsJsonObject();
            assertEquals("https://sub.example/a.srt", fuBody.get("url").getAsString());
            assertEquals("web.srt", c.label);
            assertEquals("web.srt", c.stateLabel());
            assertEquals("World", c.textAt(6.0));
        } finally {
            server.shutdown();
        }
    }
}
