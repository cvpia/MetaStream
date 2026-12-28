package app.metastream.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import android.util.Base64;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Android-dependent decoding helpers (Base64 / UTF-16 BOM / GB18030 fallback). */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SubtitleDecodeTest {

    @Test
    public void decodeBytes_utf8AndUtf16Bom() {
        byte[] utf8 = "你好 ABC".getBytes(StandardCharsets.UTF_8);
        assertEquals("你好 ABC", SubtitleParser.decodeBytes(utf8));

        byte[] le = "Hi字幕".getBytes(StandardCharsets.UTF_16LE);
        byte[] leBom = new byte[le.length + 2];
        leBom[0] = (byte) 0xFF;
        leBom[1] = (byte) 0xFE;
        System.arraycopy(le, 0, leBom, 2, le.length);
        assertEquals("Hi字幕", SubtitleParser.decodeBytes(leBom));

        byte[] be = "Hi字幕".getBytes(StandardCharsets.UTF_16BE);
        byte[] beBom = new byte[be.length + 2];
        beBom[0] = (byte) 0xFE;
        beBom[1] = (byte) 0xFF;
        System.arraycopy(be, 0, beBom, 2, be.length);
        assertEquals("Hi字幕", SubtitleParser.decodeBytes(beBom));
    }

    @Test
    public void decodeBytes_fallsBackToGb18030ForInvalidUtf8() {
        // "测试" in GBK/GB18030 is B2 E2 CA D4: invalid as UTF-8, valid GB18030.
        byte[] gbk = "测试".getBytes(Charset.forName("GB18030"));
        assertEquals("测试", SubtitleParser.decodeBytes(gbk));
    }

    @Test
    public void decodeBytes_handlesNullAndEmpty() {
        assertEquals("", SubtitleParser.decodeBytes(null));
        assertEquals("", SubtitleParser.decodeBytes(new byte[0]));
    }

    @Test
    public void decodeBase64_plainAndDataUri() {
        String plain = Base64.encodeToString("hello subtitle".getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        assertArrayEquals("hello subtitle".getBytes(StandardCharsets.UTF_8), SubtitleParser.decodeBase64(plain));
        assertArrayEquals("abc".getBytes(StandardCharsets.UTF_8),
                SubtitleParser.decodeBase64("data:application/x-subrip;base64," + Base64.encodeToString("abc".getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP)));
        assertArrayEquals("轮".getBytes(StandardCharsets.UTF_8),
                SubtitleParser.decodeBase64("  " + Base64.encodeToString("轮".getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP) + "  "));
    }

    @Test
    public void decodeBase64_returnsEmptyForInvalidOrNull() {
        assertEquals(0, SubtitleParser.decodeBase64(null).length);
        assertEquals(0, SubtitleParser.decodeBase64("").length);
        assertEquals(0, SubtitleParser.decodeBase64("!!! not base64 !!!").length);
    }
}
