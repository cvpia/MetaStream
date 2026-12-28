package app.metastream.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.os.Looper;
import androidx.test.core.app.ApplicationProvider;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

/** Session helpers, library matching rules and per-device player preferences. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class CoreLogicTest {
    private Context ctx;
    private Core core;

    @Before
    public void setUp() {
        ctx = ApplicationProvider.getApplicationContext();
        ctx.getSharedPreferences("metastream_prefs", Context.MODE_PRIVATE).edit().clear().commit();
        for (String name : new String[]{"ms-player-tv", "ms-player-mobile"}) {
            ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit();
        }
        core = TestSupport.freshCore(ctx, "http://127.0.0.1:1");
    }

    private static Models.LibStatus status() {
        Models.LibStatus st = new Models.LibStatus();
        st.tmdb = new ArrayList<>(Arrays.asList("movie:550", "tv:1399"));
        st.titles = new ArrayList<>(Arrays.asList("沙丘2", "dune"));
        st.titleYears = new ArrayList<>(Arrays.asList("沙丘2|2024", "dune|2021"));
        return st;
    }

    private static Models.UnifiedItem item(String source, String type, int id, String title, String year, String date) {
        Models.UnifiedItem it = new Models.UnifiedItem();
        it.source = source;
        it.mediaType = type;
        it.id = id;
        it.title = title;
        it.year = year;
        it.date = date;
        return it;
    }

    @Test
    public void isInLibrary_matchesTmdbIdsAndNormalizedTitlesWithYears() {
        Models.LibStatus st = status();

        assertTrue(core.isInLibrary(st, item("tmdb", "movie", 550, "搏击俱乐部", "1999", null)));
        assertFalse(core.isInLibrary(st, item("tmdb", "tv", 550, "搏击俱乐部", "1999", null)));
        assertTrue(core.isInLibrary(st, item("tmdb", "tv", 1399, "权力的游戏", "2011", null)));
        // tmdb id unknown, but title matches
        assertTrue(core.isInLibrary(st, item("tmdb", "movie", 0, "沙丘 2", "2024", null)));
        // douban entries fall back to title matching
        assertTrue(core.isInLibrary(st, item("douban", "movie", 999, "沙丘2", "2024", null)));
        assertFalse(core.isInLibrary(st, item("douban", "movie", 999, "沙丘2", "2023", null)));
        // date is used when year is missing
        assertTrue(core.isInLibrary(st, item("douban", "movie", 0, "Dune", null, "2021-10-22")));
        assertFalse(core.isInLibrary(st, item("douban", "movie", 0, "Dune", null, "2024-10-22")));
        // neither year nor usable date -> title alone decides
        assertTrue(core.isInLibrary(st, item("douban", "movie", 0, "沙丘2", "", null)));
        assertTrue(core.isInLibrary(st, item("douban", "movie", 0, "沙丘2", null, "bad")));
        // unknown title
        assertFalse(core.isInLibrary(st, item("douban", "movie", 0, "无名电影", "2024", null)));
        assertFalse(core.isInLibrary(st, item("douban", "movie", 0, "", "2024", null)));
        // non-tmdb source with matching numeric id but different title must not match via tmdb ids
        assertFalse(core.isInLibrary(st, item("douban", "movie", 550, "别的片", "2024", null)));
        // null safety
        assertFalse(core.isInLibrary(null, item("tmdb", "movie", 550, "x", "2024", null)));
        assertFalse(core.isInLibrary(st, null));
    }

    @Test
    public void isInLibrary_withoutKnownYearRequiresMatchingTitleOnly() {
        Models.LibStatus st = new Models.LibStatus();
        st.titles = new ArrayList<>(Arrays.asList("流浪地球"));
        assertTrue(core.isInLibrary(st, item("douban", "movie", 0, "流浪地球", "", null)));
        assertFalse(core.isInLibrary(st, item("douban", "movie", 0, "流浪地球", "2019", null)));
        assertFalse(core.isInLibrary(st, item("douban", "movie", 0, "流浪地球2", "2023", null)));

        Models.LibStatus onlyYears = new Models.LibStatus();
        onlyYears.titles = new ArrayList<>(Arrays.asList("沙丘2"));
        onlyYears.titleYears = new ArrayList<>(Arrays.asList("沙丘2|2024"));
        assertFalse(core.isInLibrary(onlyYears, item("douban", "movie", 0, "沙丘2", "2023", null)));
        assertTrue(core.isInLibrary(onlyYears, item("douban", "movie", 0, "沙丘2", "2024", null)));
    }

    @Test
    public void markInLibrary_onlyMarksWhenStatusIsLoaded() {
        List<Models.UnifiedItem> items = new ArrayList<>(Arrays.asList(
                item("tmdb", "movie", 550, "搏击俱乐部", "1999", null),
                item("douban", "movie", 0, "沙丘2", "2024", null),
                item("douban", "movie", 0, "无名电影", "2024", null),
                null));

        core.libStatus = null;
        core.markInLibrary(items);
        assertFalse(items.get(0).inLibrary);

        core.libStatus = status();
        core.markInLibrary(items);
        assertTrue(items.get(0).inLibrary);
        assertTrue(items.get(1).inLibrary);
        assertFalse(items.get(2).inLibrary);

        core.markInLibrary(null); // must not throw
    }

    @Test
    public void sessionFlags_followCurrentUser() {
        assertNull(core.user());
        assertFalse(core.isAdmin());
        assertFalse(core.canAdd());
        assertFalse(core.canPlay());

        Models.AuthStatus a = new Models.AuthStatus();
        core.auth = a;
        assertNull(core.user());
        assertFalse(core.isAdmin());

        Models.UserView u = new Models.UserView();
        u.username = "admin";
        u.role = "admin";
        u.isAdmin = true;
        u.canAdd = false;
        u.canPlay = true;
        a.user = u;
        assertEquals("admin", core.user().username);
        assertTrue(core.isAdmin());
        assertFalse(core.canAdd());
        assertTrue(core.canPlay());
    }

    @Test
    public void setServer_normalizesAndResetsSession() {
        core.auth = new Models.AuthStatus();
        core.boot = new Models.Bootstrap();
        core.metaData = new Models.MetaData();
        core.libStatus = status();

        core.setServer("example.com:8080/");
        assertEquals("http://example.com:8080", core.api.getServer());
        assertNull(core.auth);
        assertNull(core.boot);
        assertNull(core.metaData);
        assertNull(core.libStatus);
    }

    @Test
    public void ui_accentAndThemeHelpers() {
        // defaults before any bootstrap
        assertEquals(0xFF00C8A0, core.accentColor());
        assertFalse(core.isLightTheme());

        Models.UIState ui = new Models.UIState();
        ui.theme = "light";
        ui.accent = "#FF0000";
        core.applyPublicUi(ui);
        assertNotNull(core.auth);
        assertSame(ui, core.ui());
        assertEquals(0xFFFF0000, core.accentColor());
        assertTrue(core.isLightTheme());

        ui.theme = "dark";
        ui.accent = "#zzz";
        assertEquals(0xFF00C8A0, core.accentColor());
        assertFalse(core.isLightTheme());

        // bootstrap UI takes precedence over auth UI
        Models.Bootstrap b = new Models.Bootstrap();
        b.ui = new Models.UIState();
        b.ui.theme = "light";
        b.ui.accent = "#00ff00";
        core.boot = b;
        assertSame(b.ui, core.ui());
        assertEquals(0xFF00FF00, core.accentColor());
        assertTrue(core.isLightTheme());
    }

    @Test
    public void uiListeners_areNotifiedOnResetAndCanBeRemoved() {
        AtomicInteger hits = new AtomicInteger();
        Runnable l = hits::incrementAndGet;
        core.addUiListener(l);
        core.addUiListener(l); // addIfAbsent keeps one registration
        core.resetSession();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, hits.get());

        core.removeUiListener(l);
        core.resetSession();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, hits.get());
    }

    @Test
    public void asyncAndMain_dispatchCallbacks() throws Exception {
        AtomicReference<String> okVal = new AtomicReference<>();
        AtomicReference<ApiException> failErr = new AtomicReference<>();
        CountDownLatch okLatch = new CountDownLatch(1);
        CountDownLatch failLatch = new CountDownLatch(1);

        core.async(() -> "done", new Core.Cb<String>() {
            @Override public void ok(String value) { okVal.set(value); okLatch.countDown(); }
            @Override public void fail(ApiException e) { failLatch.countDown(); }
        });
        core.async(() -> { throw new ApiException("被拒绝", 403, false, false, true); }, new Core.Cb<String>() {
            @Override public void ok(String value) { failLatch.countDown(); }
            @Override public void fail(ApiException e) { failErr.set(e); failLatch.countDown(); }
        });
        awaitMain(okLatch);
        awaitMain(failLatch);
        assertTrue(okLatch.getCount() == 0);
        assertTrue(failLatch.getCount() == 0);
        assertEquals("done", okVal.get());
        assertNotNull(failErr.get());
        assertEquals(403, failErr.get().status);
        assertEquals("被拒绝", failErr.get().getMessage());
        assertTrue(failErr.get().isForbidden());

        // unexpected exceptions are wrapped as ApiException
        AtomicReference<String> generic = new AtomicReference<>();
        CountDownLatch genericLatch = new CountDownLatch(1);
        core.async(() -> { throw new IllegalStateException("kaput"); }, new Core.Cb<String>() {
            @Override public void ok(String value) { genericLatch.countDown(); }
            @Override public void fail(ApiException e) { generic.set(e.getMessage()); genericLatch.countDown(); }
        });
        awaitMain(genericLatch);
        assertEquals("kaput", generic.get());

        // main() runs inline when already on the main thread
        AtomicInteger inline = new AtomicInteger();
        core.main(inline::incrementAndGet);
        assertEquals(1, inline.get());
    }

    private static void awaitMain(CountDownLatch latch) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (latch.getCount() > 0 && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(5);
        }
    }

    @Test
    public void playerPrefs_defaultsAndClamping() {
        PlayerPrefs tv = new PlayerPrefs(core, "tv");
        PlayerPrefs tvSameDevice = new PlayerPrefs(core, "tv");
        PlayerPrefs mobile = new PlayerPrefs(core, "mobile");
        assertEquals("tv", tv.device);
        assertEquals(30, tv.seekStep());
        assertEquals(15, mobile.seekStep());

        // quality
        assertEquals("1080", tv.quality());
        tv.setQuality("720");
        assertEquals("720", tv.quality());
        tv.setQuality("weird");
        assertEquals("1080", tv.quality());

        // rate clamped to 0.25 .. 4.0
        assertEquals(1.0, mobile.rate(), 1e-6);
        mobile.setRate(1.5);
        assertEquals(1.5, mobile.rate(), 1e-6);
        mobile.setRate(99);
        assertEquals(4.0, mobile.rate(), 1e-6);
        mobile.setRate(0.01);
        assertEquals(0.25, mobile.rate(), 1e-6);

        // booleans
        assertTrue(tv.autoNext());
        tv.setAutoNext(false);
        assertFalse(tv.autoNext());
        assertFalse(tv.colorFix());
        tv.setColorFix(true);
        assertTrue(tv.colorFix());
        assertFalse(tv.dolbyPassthrough());
        tv.setDolbyPassthrough(true);
        assertTrue(tv.dolbyPassthrough());

        // volume / brightness / zoom
        assertEquals(1.0f, tv.volume(), 1e-6);
        tv.setVolume(2f);
        assertEquals(1.0f, tv.volume(), 1e-6);
        tv.setVolume(-1f);
        assertEquals(0.0f, tv.volume(), 1e-6);
        assertEquals(-1.0f, tv.brightness(), 1e-6);
        tv.setBrightness(0.5f);
        assertEquals(0.5f, tv.brightness(), 1e-6);
        tv.setBrightness(5f);
        assertEquals(1.0f, tv.brightness(), 1e-6);
        assertEquals(1.0f, tv.zoom(), 1e-6);
        tv.setZoom(2.5f);
        assertEquals(2.5f, tv.zoom(), 1e-6);
        tv.setZoom(9f);
        assertEquals(3.0f, tv.zoom(), 1e-6);
        tv.setZoom(0.1f);
        assertEquals(1.0f, tv.zoom(), 1e-6);

        // seek step
        tv.setSeekStep(60);
        assertEquals(60, tv.seekStep());
        assertEquals("two PlayerPrefs for the same device share storage", 60, tvSameDevice.seekStep());
        tv.setSeekStep(2);
        assertEquals(5, tv.seekStep());
        core.playerPrefs("tv").edit().putInt("seekStep", 3).commit();
        assertEquals("stored values below 5 fall back to the device default", 15, tv.seekStep());

        // next countdown clamped 0..30
        assertEquals(5, tv.nextCountdown());
        tv.setNextCountdown(10);
        assertEquals(10, tv.nextCountdown());
        tv.setNextCountdown(99);
        assertEquals(30, tv.nextCountdown());
        tv.setNextCountdown(-5);
        assertEquals(0, tv.nextCountdown());

        // subtitle prefs
        assertEquals("zh-CN,zh-TW,en", tv.subLang());
        tv.setSubLang("");
        assertEquals("zh-CN,zh-TW,en", tv.subLang());
        tv.setSubLang("en");
        assertEquals("en", tv.subLang());
        assertEquals("auto", tv.subMode());
        tv.setSubMode("");
        assertEquals("auto", tv.subMode());
        tv.setSubMode("title");
        assertEquals("title", tv.subMode());
    }

    @Test
    public void skipMarks_roundTripPerTitle() {
        PlayerPrefs prefs = new PlayerPrefs(core, "tv");
        PlayerPrefs.Skip empty = prefs.loadSkip("m1");
        assertEquals(0, empty.intro);
        assertEquals(0, empty.outro);

        PlayerPrefs.Skip s = new PlayerPrefs.Skip();
        s.intro = 42;
        s.outro = 95;
        prefs.saveSkip("m1", s);

        PlayerPrefs.Skip loaded = prefs.loadSkip("m1");
        assertEquals(42, loaded.intro);
        assertEquals(95, loaded.outro);
        assertEquals(0, prefs.loadSkip("m2").intro);

        s.intro = -10;
        s.outro = -3;
        prefs.saveSkip("m3", s);
        PlayerPrefs.Skip clamped = prefs.loadSkip("m3");
        assertEquals(0, clamped.intro);
        assertEquals(0, clamped.outro);

        core.playerPrefs("tv").edit().putString("skip_broken", "abc,def").commit();
        assertEquals(0, prefs.loadSkip("broken").intro);
        core.playerPrefs("tv").edit().putString("skip_partial", "12,30,extra").commit();
        PlayerPrefs.Skip partial = prefs.loadSkip("partial");
        assertEquals(12, partial.intro);
        assertEquals(30, partial.outro);
    }
}
