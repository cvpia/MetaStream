package app.metastream.core;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.util.LruCache;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Full-screen liquid-glass page background: the uploaded custom photo (center-crop, 32% anchor)
 * plus the same top/bottom scrim and accent glow used by the web skin. Drawables with the same
 * image key share one decoded bitmap.
 */
public class GlassBackground extends Drawable {
    private static final LruCache<String, Bitmap> CACHE = new LruCache<>(3);

    private final Context ctx;
    private final String key;
    private final boolean light;
    private final int baseColor;
    private final int accent;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private volatile Bitmap bitmap;

    public GlassBackground(Context ctx, String bgImage, boolean light, int baseColor, int accent) {
        this.ctx = ctx.getApplicationContext();
        this.key = bgImage == null ? "" : bgImage.trim();
        this.light = light;
        this.baseColor = baseColor;
        this.accent = accent;
        if (!key.isEmpty()) {
            String url = url();
            synchronized (CACHE) {
                bitmap = CACHE.get(url);
            }
            if (bitmap == null) load(url);
        }
    }

    private String url() {
        return Core.get().api.resolve("/api/ui/background?v=" + key);
    }

    private void load(final String url) {
        final Core core = Core.get();
        core.io(() -> {
            try {
                byte[] data;
                if (core.isLocalMode()) {
                    LocalEngine eng = core.api.localEngine();
                    data = eng == null ? null : eng.backgroundBytes();
                    if (data == null || data.length == 0) return;
                } else {
                    Request req = new Request.Builder().url(url).header("User-Agent", Core.USER_AGENT).build();
                    try (Response resp = core.api.okHttpClient().newCall(req).execute()) {
                        if (!resp.isSuccessful() || resp.body() == null) return;
                        data = resp.body().bytes();
                    }
                    if (data.length == 0) return;
                }
                    BitmapFactory.Options bounds = new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
                    int max = Math.max(bounds.outWidth, bounds.outHeight);
                    int sample = 1;
                    while (max / (sample * 2) >= 1920) sample *= 2;
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = sample;
                    opts.inPreferredConfig = Bitmap.Config.RGB_565;
                    final Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
                    if (bmp == null) return;
                    synchronized (CACHE) {
                        CACHE.put(url, bmp);
                    }
                    core.main(() -> {
                        bitmap = bmp;
                        invalidateSelf();
                    });
                } catch (Throwable ignored) {
            }
        });
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        Rect b = getBounds();
        if (b.isEmpty()) return;
        canvas.drawColor(baseColor);
        Bitmap img = bitmap;
        if (img != null && !img.isRecycled()) {
            float scale = Math.max(b.width() / (float) img.getWidth(), b.height() / (float) img.getHeight());
            float dw = img.getWidth() * scale;
            float dh = img.getHeight() * scale;
            float left = b.left + (b.width() - dw) / 2f;
            float top = dh > b.height()
                    ? b.top - (dh - b.height()) * 0.32f
                    : b.top + (b.height() - dh) / 2f;
            canvas.drawBitmap(img, null, new RectF(left, top, left + dw, top + dh), paint);
        }
        // vertical scrim, same stops as the web glass body gradient
        int topC = light ? 0x29FAFCFF : 0x2E05080E;
        int midC = light ? 0x4AF8FAFE : 0x5205080E;
        int botC = light ? 0x70F4F8FE : 0x8005080E;
        paint.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                new int[]{topC, midC, botC}, new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(b, paint);
        // soft accent glow at the top right
        float radius = Math.max(b.width(), b.height()) * 0.75f;
        paint.setShader(new RadialGradient(b.right - b.width() * 0.18f, b.top - b.height() * 0.08f, radius,
                new int[]{Ui.alpha(accent, light ? 0.08f : 0.10f), 0x00000000},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(b, paint);
        paint.setShader(null);
    }

    @Override
    public void setAlpha(int alpha) {
    }

    @Override
    public void setColorFilter(@Nullable ColorFilter colorFilter) {
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
