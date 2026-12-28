package app.metastream.core;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/** Decodes a QR code from a tightly packed luminance (Y) frame, e.g. a camera YUV_420_888 Y plane. */
public final class QrDecoder {
    private QrDecoder() {
    }

    /**
     * @param luma   luminance bytes, row-major, length >= width * height
     * @param width  frame width
     * @param height frame height
     * @return decoded text, or null when no QR code is visible in this frame
     */
    public static String decodeLuma(byte[] luma, int width, int height) {
        if (luma == null || width <= 0 || height <= 0 || luma.length < width * height) return null;
        try {
            PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false);
            BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(source));
            Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
            hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
            hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
            Result r = new QRCodeReader().decode(bitmap, hints);
            return r == null ? null : r.getText();
        } catch (Exception e) {
            return null;
        }
    }
}
