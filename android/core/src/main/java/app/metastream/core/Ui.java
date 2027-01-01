package app.metastream.core;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.Toast;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import coil.Coil;
import coil.request.ImageRequest;

/** Small UI helpers shared by the mobile and TV clients. */
public final class Ui {
    private Ui() {}

    public static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    public static float dpF(Context ctx, float v) {
        return v * ctx.getResources().getDisplayMetrics().density;
    }

    public static int parseColor(String hex, int fallback) {
        try {
            return Color.parseColor(hex);
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    public static int alpha(int color, float a) {
        return Color.argb(Math.round(255 * Math.max(0, Math.min(1, a))), Color.red(color), Color.green(color), Color.blue(color));
    }

    public static GradientDrawable roundRect(Context ctx, int fill, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dpF(ctx, radiusDp));
        return d;
    }

    public static GradientDrawable roundRectStroke(Context ctx, int fill, int strokeColor, float radiusDp, float strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dpF(ctx, radiusDp));
        d.setStroke(Math.max(1, dp(ctx, strokeDp)), strokeColor);
        return d;
    }

    public static GradientDrawable circle(int fill) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(fill);
        return d;
    }

    private static final android.util.LruCache<String, android.graphics.Bitmap> LOCAL_IMG_CACHE =
            new android.util.LruCache<String, android.graphics.Bitmap>(
                    (int) Math.max(16L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 8)) {
                @Override
                protected int sizeOf(String key, android.graphics.Bitmap value) {
                    return value == null ? 0 : value.getByteCount();
                }
            };

    // Tracks the URL each ImageView most recently requested so a slow, stale
    // download cannot overwrite the reused view with the wrong poster.
    private static final java.util.WeakHashMap<ImageView, String> PENDING_IMG = new java.util.WeakHashMap<>();

    private static void markPending(ImageView iv, String key) {
        synchronized (PENDING_IMG) { PENDING_IMG.put(iv, key); }
    }

    private static boolean isPending(ImageView iv, String key) {
        synchronized (PENDING_IMG) {
            String cur = PENDING_IMG.get(iv);
            return cur == null || cur.equals(key);
        }
    }

    public static void loadImage(ImageView iv, String pathOrUrl) {
        loadImage(iv, pathOrUrl, 0, null);
    }

    public static void loadImage(ImageView iv, String pathOrUrl, int placeholderRes) {
        loadImage(iv, pathOrUrl, placeholderRes, null);
    }

    /**
     * Loads an image. {@code fallbackUrl} is tried when the primary URL fails to download (e.g.
     * poster unavailable -> backdrop), which keeps local-mode poster walls from staying blank.
     */
    public static void loadImage(ImageView iv, String pathOrUrl, int placeholderRes, String fallbackUrl) {
        if (iv == null) return;
        if (pathOrUrl == null || pathOrUrl.trim().isEmpty()) {
            if (fallbackUrl != null && !fallbackUrl.trim().isEmpty()) {
                loadImage(iv, fallbackUrl, placeholderRes, null);
                return;
            }
            if (placeholderRes != 0) iv.setImageResource(placeholderRes);
            else iv.setImageDrawable(null);
            return;
        }
        // Local mode has no HTTP server for QR images: read the PNG straight from the 115 client.
        try {
            Core c = Core.get();
            if (c.isLocalMode() && pathOrUrl.startsWith("/api/115/qrcode/image")) {
                final LocalEngine eng = c.api.localEngine();
                final String uid = queryParam(pathOrUrl, "uid");
                final String app = queryParam(pathOrUrl, "app");
                if (eng != null && !uid.isEmpty()) {
                    final ImageView view = iv;
                    c.io(() -> {
                        byte[] png = eng.qrImagePng(uid, app);
                        if (png == null || png.length == 0) return;
                        final android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(png, 0, png.length);
                        if (bmp == null) return;
                        c.main(() -> {
                            try { view.setImageBitmap(bmp); } catch (RuntimeException ignored) {}
                        });
                    });
                    return;
                }
            }
            if (c.isLocalMode() && pathOrUrl.startsWith("/api/img")) {
                final LocalEngine eng = c.api.localEngine();
                final String u = queryParam(pathOrUrl, "u");
                if (eng != null && !u.isEmpty()) {
                    final ImageView view = iv;
                    markPending(view, u);
                    final android.graphics.Bitmap hit = LOCAL_IMG_CACHE.get(u);
                    if (hit != null && !hit.isRecycled()) {
                        view.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        view.setImageBitmap(hit);
                        return;
                    }
                    final String fbU = fallbackUrl != null && fallbackUrl.startsWith("/api/img")
                            ? queryParam(fallbackUrl, "u") : "";
                    final int reqW = Math.max(160, view.getWidth() > 0 ? view.getWidth() : 360);
                    final int reqH = Math.max(220, view.getHeight() > 0 ? view.getHeight() : 540);
                    c.io(() -> {
                        android.graphics.Bitmap bmp = fetchLocalBitmap(eng, u, reqW, reqH);
                        if (bmp != null) {
                            LOCAL_IMG_CACHE.put(u, bmp);
                        } else {
                            try { eng.addLog("WARN", "image", "海报加载失败：" + u); } catch (RuntimeException ignored) {}
                            if (!fbU.isEmpty() && !fbU.equals(u)) {
                                bmp = fetchLocalBitmap(eng, fbU, reqW, reqH);
                                if (bmp != null) LOCAL_IMG_CACHE.put(fbU, bmp);
                            }
                        }
                        if (bmp == null) return;
                        final android.graphics.Bitmap out = bmp;
                        c.main(() -> {
                            if (!isPending(view, u)) return;
                            try {
                                view.setScaleType(ImageView.ScaleType.CENTER_CROP);
                                view.setImageBitmap(out);
                            } catch (RuntimeException ignored) {
                            }
                        });
                    });
                    return;
                }
            }
            if (c.isLocalMode() && pathOrUrl.startsWith("/api/ui/background")) {
                final LocalEngine eng = c.api.localEngine();
                if (eng != null) {
                    final ImageView view = iv;
                    c.io(() -> {
                        byte[] data = eng.backgroundBytes();
                        if (data == null || data.length == 0) return;
                        final android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(data, 0, data.length);
                        if (bmp == null) return;
                        c.main(() -> {
                            try {
                                view.setScaleType(ImageView.ScaleType.CENTER_CROP);
                                view.setImageBitmap(bmp);
                            } catch (RuntimeException ignored) {
                            }
                        });
                    });
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
        String url = Core.get().api.resolve(pathOrUrl);
        try {
            ImageRequest.Builder b = new ImageRequest.Builder(iv.getContext()).data(url).target(iv).crossfade(true);
            if (placeholderRes != 0) b.placeholder(placeholderRes).error(placeholderRes);
            Coil.imageLoader(iv.getContext()).enqueue(b.build());
        } catch (Throwable ignored) {
        }
    }

    private static android.graphics.Bitmap fetchLocalBitmap(LocalEngine eng, String url, int reqW, int reqH) {
        try {
            byte[] data = eng.imageBytes(url);
            if (data == null || data.length == 0) return null;
            android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            android.graphics.BitmapFactory.Options opts = new android.graphics.BitmapFactory.Options();
            opts.inSampleSize = imageSampleSize(bounds.outWidth, bounds.outHeight, reqW, reqH);
            opts.inPreferredConfig = android.graphics.Bitmap.Config.RGB_565;
            return android.graphics.BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    private static int imageSampleSize(int w, int h, int reqW, int reqH) {
        if (w <= 0 || h <= 0 || reqW <= 0 || reqH <= 0) return 1;
        int sample = 1;
        while (w / (sample * 2) >= reqW && h / (sample * 2) >= reqH) sample *= 2;
        return sample;
    }

    private static String queryParam(String path, String key) {
        try {
            int qi = path.indexOf('?');
            if (qi < 0) return "";
            String q = path.substring(qi + 1);
            int hi = q.indexOf('#');
            if (hi >= 0) q = q.substring(0, hi);
            for (String part : q.split("&")) {
                int i = part.indexOf('=');
                if (i <= 0) continue;
                if (key.equals(part.substring(0, i))) return java.net.URLDecoder.decode(part.substring(i + 1), "UTF-8");
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    public static String str(EditText et) {
        return et == null || et.getText() == null ? "" : et.getText().toString().trim();
    }

    public static String raw(EditText et) {
        return et == null || et.getText() == null ? "" : et.getText().toString();
    }

    public static void visible(View v, boolean show) {
        if (v != null) v.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    public static void toast(Context ctx, String msg) {
        if (ctx == null || msg == null) return;
        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show();
    }

    public static void keepScreenOn(Activity a, boolean on) {
        if (a == null) return;
        if (on) a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    /** Hides system bars + extends behind cutouts (immersive playback). */
    public static void enterImmersive(Activity a) {
        if (a == null) return;
        Window w = a.getWindow();
        WindowCompat.setDecorFitsSystemWindows(w, false);
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(w, w.getDecorView());
        c.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        c.hide(WindowInsetsCompat.Type.systemBars());
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            w.setAttributes(lp);
        }
    }

    /**
     * Android 15+（targetSdk 35/36）强制 edge-to-edge，根布局会画进状态栏与手势导航栏。
     * 给根视图按 systemBars + displayCutout 补内边距，避免标题栏被状态栏遮挡、底部导航被手势条压住。
     */
    public static void applyInsets(View root) {
        if (root == null) return;
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets b = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(b.left, b.top, b.right, b.bottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(root);
    }

    public static void exitImmersive(Activity a) {
        if (a == null) return;
        Window w = a.getWindow();
        WindowCompat.setDecorFitsSystemWindows(w, true);
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(w, w.getDecorView());
        c.show(WindowInsetsCompat.Type.systemBars());
    }

    public static String errText(ApiException e) {
        if (e == null) return "操作失败";
        String m = e.getMessage();
        return m == null || m.isEmpty() ? "操作失败" : m;
    }
}
