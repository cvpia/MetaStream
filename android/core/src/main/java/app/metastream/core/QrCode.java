package app.metastream.core;

import android.graphics.Bitmap;
import android.graphics.Color;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.util.EnumMap;
import java.util.Map;

/** Renders QR codes as bitmaps with the pure-Java ZXing core encoder (used by the TV login page). */
public final class QrCode {
    private QrCode() {
    }

    /**
     * Encodes {@code text} into a square black-on-white QR bitmap.
     *
     * @param sizePx    target bitmap edge length in pixels (clamped to at least 64)
     * @param quietZone modules of white border around the code (>= 0)
     * @return the bitmap, or null when the content cannot be encoded
     */
    public static Bitmap encode(String text, int sizePx, int quietZone) {
        int size = Math.max(64, sizePx);
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
        hints.put(EncodeHintType.MARGIN, Math.max(0, quietZone));
        BitMatrix matrix;
        try {
            matrix = new QRCodeWriter().encode(text == null ? "" : text, BarcodeFormat.QR_CODE, size, size, hints);
        } catch (WriterException | IllegalArgumentException e) {
            return null;
        }
        int w = matrix.getWidth();
        int h = matrix.getHeight();
        if (w <= 0 || h <= 0) return null;
        int[] pixels = new int[w * h];
        for (int y = 0; y < h; y++) {
            int off = y * w;
            for (int x = 0; x < w; x++) {
                pixels[off + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
            }
        }
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bmp.setPixels(pixels, 0, w, 0, 0, w, h);
        return bmp;
    }
}
