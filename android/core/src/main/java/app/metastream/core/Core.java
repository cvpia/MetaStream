package app.metastream.core;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatDelegate;
import coil.Coil;
import coil.ImageLoader;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Process-wide session state, server connection and background helpers. */
public final class Core {
    public static final String USER_AGENT = "Mozilla/5.0 (Linux; Android 13; MetaStream) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Mobile Safari/537.36 MetaStream/2.0";
    public static final String[] ACCENTS = {"#00c8a0", "#22b8cf", "#4c6ef5", "#7c5cff", "#e64980", "#ff7a45", "#f5b800", "#40c057"};
    public static final String[] QUALITIES = {"original", "1080", "720", "480"};
    public static final double[] RATES = {0.5, 0.75, 1.0, 1.25, 1.5, 2.0, 3.0};

    private static Core instance;

    public final Context app;
    public final ApiClient api;
    public final MetaApi meta;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final Handler main = new Handler(Looper.getMainLooper());

    public volatile Models.AuthStatus auth;
    public volatile Models.Bootstrap boot;
    public volatile Models.MetaData metaData;
    public volatile Models.LibStatus libStatus;
    private volatile LibIndex libIndex;
    private final CopyOnWriteArrayList<Runnable> uiListeners = new CopyOnWriteArrayList<>();

    private static final class LibIndex {
        final Models.LibStatus src;
        final Set<String> tmdb, titles, titleYears;

        LibIndex(Models.LibStatus s) {
            src = s;
            tmdb = s.tmdb == null ? Collections.emptySet() : new HashSet<>(s.tmdb);
            titles = s.titles == null ? Collections.emptySet() : new HashSet<>(s.titles);
            titleYears = s.titleYears == null ? Collections.emptySet() : new HashSet<>(s.titleYears);
        }
    }

    private Core(Context ctx, String defaultServer) {
        app = ctx.getApplicationContext();
        api = new ApiClient(app, defaultServer);
        meta = new MetaApi(api);
        try {
            ImageLoader loader = new ImageLoader.Builder(app)
                    .callFactory(request -> api.imageHttpClient().newCall(request))
                    .crossfade(true).build();
            Coil.setImageLoader(loader);
        } catch (Throwable ignored) {
        }
    }

    public static synchronized Core init(Context ctx, String defaultServer) {
        if (instance == null) instance = new Core(ctx, defaultServer);
        return instance;
    }

    public static Core get() {
        if (instance == null) throw new IllegalStateException("Core not initialized");
        return instance;
    }

    public static boolean ready() {
        return instance != null;
    }

    // ---------- thread helpers ----------
    public interface Cb<T> {
        void ok(T value);
        void fail(ApiException e);
    }

    public <T> void async(Callable<T> work, Cb<T> cb) {
        pool.execute(() -> {
            try {
                T v = work.call();
                main.post(() -> cb.ok(v));
            } catch (ApiException e) {
                main.post(() -> cb.fail(e));
            } catch (Exception e) {
                ApiException ae = new ApiException(ApiClient.safeMessage(e));
                main.post(() -> cb.fail(ae));
            }
        });
    }

    public void io(Runnable r) {
        pool.execute(r);
    }

    public void main(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else main.post(r);
    }

    public void toast(String msg) {
        if (msg == null) return;
        main.post(() -> Toast.makeText(app, msg, Toast.LENGTH_SHORT).show());
    }

    // ---------- session ----------
    public Models.UserView user() {
        Models.AuthStatus a = auth;
        return a == null ? null : a.user;
    }

    public boolean isAdmin() {
        Models.UserView u = user();
        return u != null && u.isAdmin;
    }

    public boolean canAdd() {
        Models.UserView u = user();
        return u != null && u.canAdd;
    }

    public boolean canPlay() {
        Models.UserView u = user();
        return u != null && u.canPlay;
    }

    public void setServer(String raw) {
        api.setServer(raw);
        resetSession();
    }

    public boolean isLocalMode() {
        return api.isLocalMode();
    }

    /** Switches between server mode and local-only mode; callers re-run bootFlow afterwards. */
    public void setLocalMode(boolean enabled) {
        api.setLocalMode(enabled, app);
        if (enabled) applyThemeMode();
        resetSession();
    }

    public void resetSession() {
        auth = null;
        boot = null;
        metaData = null;
        libStatus = null;
        libIndex = null;
        notifyUi();
    }

    /** Refreshes /api/auth/status. Updates local theme settings as a side effect. */
    public Models.AuthStatus refreshAuth() throws ApiException {
        Models.AuthStatus a = meta.authStatus();
        auth = a;
        applyThemeMode();
        return a;
    }

    public Models.Bootstrap refreshBoot() throws ApiException {
        Models.Bootstrap b = meta.bootstrap();
        boot = b;
        if (b != null && b.ui != null) {
            Models.AuthStatus a = auth;
            if (a != null) a.ui = b.ui;
        }
        applyThemeMode();
        notifyUi();
        return b;
    }

    public Models.Bootstrap ensureBoot() throws ApiException {
        Models.Bootstrap b = boot;
        if (b == null) b = refreshBoot();
        return b;
    }

    public Models.MetaData ensureMeta() throws ApiException {
        Models.MetaData m = metaData;
        if (m == null) {
            m = meta.meta();
            metaData = m;
        }
        return m;
    }

    public Models.LibStatus ensureLibStatus(boolean force) throws ApiException {
        Models.LibStatus s = libStatus;
        if (s == null || force) {
            s = meta.libraryStatus();
            libStatus = s;
        }
        return s;
    }

    public Models.UIState ui() {
        Models.Bootstrap b = boot;
        if (b != null && b.ui != null) return b.ui;
        Models.AuthStatus a = auth;
        if (a != null && a.ui != null) return a.ui;
        return new Models.UIState();
    }

    public int accentColor() {
        try {
            return android.graphics.Color.parseColor(ui().accent);
        } catch (RuntimeException e) {
            return android.graphics.Color.parseColor("#00c8a0");
        }
    }

    public boolean isLightTheme() {
        String t = ui().theme;
        if ("light".equals(t)) return true;
        if ("dark".equals(t)) return false;
        int mode = app.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return mode != android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    public void applyThemeMode() {
        String t = ui().theme;
        int mode = AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        if ("light".equals(t)) mode = AppCompatDelegate.MODE_NIGHT_NO;
        else if ("dark".equals(t)) mode = AppCompatDelegate.MODE_NIGHT_YES;
        try {
            if (AppCompatDelegate.getDefaultNightMode() != mode) AppCompatDelegate.setDefaultNightMode(mode);
        } catch (Throwable ignored) {
        }
    }

    /** Applies the server configured UI theme (used before login too). */
    public void applyPublicUi(Models.UIState ui) {
        Models.AuthStatus a = auth;
        if (a == null) {
            a = new Models.AuthStatus();
            auth = a;
        }
        a.ui = ui;
        applyThemeMode();
    }

    public void addUiListener(Runnable r) {
        if (r != null) uiListeners.addIfAbsent(r);
    }

    public void removeUiListener(Runnable r) {
        uiListeners.remove(r);
    }

    public void notifyUi() {
        main.post(() -> {
            for (Runnable r : uiListeners) {
                try {
                    r.run();
                } catch (RuntimeException ignored) {
                }
            }
        });
    }

    // ---------- login flow ----------
    public Models.LoginResponse login(String username, String password) throws ApiException {
        Models.LoginResponse r = meta.login(username, password);
        refreshAuth();
        refreshBoot();
        return r;
    }

    public Models.LoginResponse setup(String username, String password) throws ApiException {
        Models.LoginResponse r = meta.setup(username, password);
        refreshAuth();
        refreshBoot();
        return r;
    }

    /** TV QR login: claims an approved token, storing the session cookie and refreshing state. */
    public Models.LoginResponse claimQrLogin(String token) throws ApiException {
        Models.LoginResponse r = meta.qrLoginClaim(token);
        if (r != null && r.authenticated) {
            refreshAuth();
            refreshBoot();
        }
        return r;
    }

    public void logout() throws ApiException {
        try {
            meta.logout();
        } finally {
            resetSession();
        }
    }

    /** Applies "已入库" flags on discover/search items using the cached library status. */
    public void markInLibrary(List<Models.UnifiedItem> items) {
        Models.LibStatus st = libStatus;
        if (st == null || items == null) return;
        for (Models.UnifiedItem it : items) {
            if (it == null) continue;
            if (isInLibrary(st, it)) it.inLibrary = true;
        }
    }

    public boolean isInLibrary(Models.LibStatus st, Models.UnifiedItem it) {
        if (st == null || it == null) return false;
        LibIndex idx = libIndex;
        if (idx == null || idx.src != st) {
            idx = new LibIndex(st);
            if (st == libStatus) libIndex = idx;
        }
        String mt = "tv".equals(it.mediaType) ? "tv" : "movie";
        if ("tmdb".equals(it.source) && it.id > 0 && idx.tmdb.contains(mt + ":" + it.id)) return true;
        String nt = Fmt.normTitle(it.title);
        if (nt.isEmpty() || !idx.titles.contains(nt)) return false;
        String year = it.year != null && !it.year.isEmpty() ? it.year : (it.date != null && it.date.length() >= 4 ? it.date.substring(0, 4) : "");
        return year.isEmpty() || idx.titleYears.contains(nt + "|" + year);
    }

    // ---------- per-device player preferences ----------
    public SharedPreferences playerPrefs(String device) {
        return app.getSharedPreferences("ms-player-" + device, Context.MODE_PRIVATE);
    }
}
