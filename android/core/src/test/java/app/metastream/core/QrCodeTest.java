package app.metastream.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.graphics.Bitmap;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** QR payload parsing, encoding (TV) and luminance decoding (phone camera). */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class QrCodeTest {

    @Test
    public void tokenFrom_roundTripsTvPayloadAndRejectsForeignCodes() {
        String token = "9f2c4b7a1e0d4c3b8a6f5e4d3c2b1a09";
        String payload = QrLogin.payload(token);
        assertEquals(QrLogin.PREFIX + token, payload);
        assertEquals(token, QrLogin.tokenFrom(payload));
        assertEquals(token, QrLogin.tokenFrom("  " + payload + "  "));
        assertEquals(token, QrLogin.tokenFrom(payload + "&from=tv"));
        assertEquals("", QrLogin.tokenFrom(null));
        assertEquals("", QrLogin.tokenFrom(""));
        assertEquals("", QrLogin.tokenFrom("https://example.com/"));
        assertEquals("", QrLogin.tokenFrom(QrLogin.PREFIX));
        assertEquals("", QrLogin.tokenFrom(QrLogin.PREFIX + "bad token!"));
        assertEquals("", QrLogin.tokenFrom(QrLogin.PREFIX + new String(new char[200]).replace('\0', 'a')));
    }

    @Test
    public void encode_producesSquareBitmapForPayload() {
        Bitmap bmp = QrCode.encode(QrLogin.payload("0123456789abcdef0123456789abcdef"), 320, 2);
        assertNotNull(bmp);
        assertTrue(bmp.getWidth() >= 64 && bmp.getWidth() == bmp.getHeight());
    }

    @Test
    public void decodeLuma_readsQrFromRawLuminanceFrame() throws Exception {
        String payload = QrLogin.payload("0123456789abcdef0123456789abcdef");
        BitMatrix m = new QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 240, 240);
        int w = m.getWidth(), h = m.getHeight();
        // Place the code inside a larger dark-framed "camera frame" to mimic a real capture.
        int fw = 320, fh = 240;
        byte[] luma = new byte[fw * fh];
        java.util.Arrays.fill(luma, (byte) 40);
        int ox = (fw - w) / 2, oy = (fh - h) / 2;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                luma[(oy + y) * fw + (ox + x)] = m.get(x, y) ? (byte) 16 : (byte) 235;
            }
        }
        assertEquals(payload, QrDecoder.decodeLuma(luma, fw, fh));

        byte[] blank = new byte[fw * fh];
        java.util.Arrays.fill(blank, (byte) 128);
        assertNull(QrDecoder.decodeLuma(blank, fw, fh));
        assertNull(QrDecoder.decodeLuma(null, fw, fh));
        assertNull(QrDecoder.decodeLuma(new byte[10], fw, fh));
    }
}
