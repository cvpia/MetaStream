package app.metastream.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.TimeZone;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Pure JVM tests for formatting helpers (no Android framework needed). */
public class FmtTest {
    private TimeZone origTz;

    @Before
    public void fixTimeZone() {
        origTz = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
    }

    @After
    public void restoreTimeZone() {
        TimeZone.setDefault(origTz);
    }

    @Test
    public void fmtTime_formatsHoursMinutesSeconds() {
        assertEquals("00:00", Fmt.fmtTime(0));
        assertEquals("00:59", Fmt.fmtTime(59.9));
        assertEquals("01:00", Fmt.fmtTime(60));
        assertEquals("59:59", Fmt.fmtTime(3599));
        assertEquals("1:00:00", Fmt.fmtTime(3600));
        assertEquals("1:01:01", Fmt.fmtTime(3661.7));
        assertEquals("10:00:00", Fmt.fmtTime(36000));
        assertEquals("00:00", Fmt.fmtTime(-5));
    }

    @Test
    public void fmtSize_picksUnitAndPrecision() {
        assertEquals("0 B", Fmt.fmtSize(0));
        assertEquals("0 B", Fmt.fmtSize(-1));
        assertEquals("512 B", Fmt.fmtSize(512));
        assertEquals("1023 B", Fmt.fmtSize(1023));
        assertEquals("1.0 KB", Fmt.fmtSize(1024));
        assertEquals("1.5 KB", Fmt.fmtSize(1536));
        assertEquals("100 KB", Fmt.fmtSize(100L * 1024));
        assertEquals("99.5 KB", Fmt.fmtSize((long) (99.5 * 1024)));
        assertEquals("1.0 MB", Fmt.fmtSize(1024L * 1024));
        assertEquals("100 MB", Fmt.fmtSize(100L * 1024 * 1024));
        assertEquals("4.2 GB", Fmt.fmtSize((long) (4.2 * 1024 * 1024 * 1024)));
        assertEquals("50.0 GB", Fmt.fmtSize(50L * 1024 * 1024 * 1024));
        assertEquals("2.0 TB", Fmt.fmtSize(2L * 1024 * 1024 * 1024 * 1024));
        assertEquals("100 TB", Fmt.fmtSize(100L * 1024 * 1024 * 1024 * 1024));
    }

    @Test
    public void fmtDate_handlesCommonServerFormats() {
        assertEquals("2024-03-05", Fmt.fmtDate("2024-03-05T10:20:30Z"));
        assertEquals("2024-03-05", Fmt.fmtDate("2024-03-05T10:20:30.123Z"));
        assertEquals("2024-03-05", Fmt.fmtDate("2024-03-05T10:20:30+08:00"));
        assertEquals("2024-03-06", Fmt.fmtDate("2024-03-05T23:30:00-05:00"));
        assertEquals("2024-03-05", Fmt.fmtDate("2024-03-05 10:20:30"));
        assertEquals("2024-03-05", Fmt.fmtDate("2024-03-05"));
        assertEquals("2024-03-05", Fmt.fmtDate("  2024-03-05T10:20:30Z  "));
    }

    @Test
    public void fmtDate_returnsRawWhenUnparseable() {
        assertEquals("not-a-date", Fmt.fmtDate("not-a-date"));
        assertEquals("2024-13-45", Fmt.fmtDate("2024-13-45"));
        assertEquals("", Fmt.fmtDate(null));
        assertEquals("", Fmt.fmtDate(""));
    }

    @Test
    public void fmtDateTime_formatsMinutes() {
        assertEquals("2024-03-05 10:20", Fmt.fmtDateTime("2024-03-05T10:20:30Z"));
        assertEquals("2024-03-05 10:20", Fmt.fmtDateTime("2024-03-05T10:20:30.456Z"));
        assertEquals("2024-03-06 04:30", Fmt.fmtDateTime("2024-03-05T23:30:00-05:00"));
        assertEquals("2024-03-05 10:20", Fmt.fmtDateTime("2024-03-05 10:20:30"));
        assertEquals("weird", Fmt.fmtDateTime("weird"));
        assertEquals("", Fmt.fmtDateTime(null));
    }

    @Test
    public void expireText_userView() {
        assertEquals("—", Fmt.expireText((Models.UserView) null));

        Models.UserView admin = new Models.UserView();
        admin.neverExpires = true;
        admin.expireAt = "2025-01-01T00:00:00Z";
        assertEquals("永不过期（管理员）", Fmt.expireText(admin));

        Models.UserView noExpire = new Models.UserView();
        assertEquals("—", Fmt.expireText(noExpire));
        noExpire.expireAt = "  ";
        assertEquals("—", Fmt.expireText(noExpire));

        Models.UserView member = new Models.UserView();
        member.expireAt = "2025-06-30T00:00:00Z";
        assertEquals("2025-06-30", Fmt.expireText(member));
        member.expired = true;
        assertEquals("2025-06-30（已过期）", Fmt.expireText(member));
    }

    @Test
    public void expireText_account115() {
        assertEquals("未知", Fmt.expireText((Models.Account115) null));

        Models.Account115 acc = new Models.Account115();
        assertEquals("未知（接口未返回）", Fmt.expireText(acc));

        acc.forever = true;
        assertEquals("永久有效", Fmt.expireText(acc));

        Models.Account115 seconds = new Models.Account115();
        seconds.expire = 1700000000L; // 2023-11-14T22:13:20Z
        assertEquals("2023-11-14", Fmt.expireText(seconds));

        Models.Account115 millis = new Models.Account115();
        millis.expire = 1700000000000L;
        assertEquals("2023-11-14", Fmt.expireText(millis));
    }

    @Test
    public void labelMappers() {
        assertEquals("管理员", Fmt.roleLabel("admin"));
        assertEquals("成员", Fmt.roleLabel("member"));
        assertEquals("访客", Fmt.roleLabel("guest"));
        assertEquals("自定义", Fmt.roleLabel("自定义"));
        assertEquals("", Fmt.roleLabel(null));

        assertEquals("原画", Fmt.qualityLabel("original"));
        assertEquals("1080P", Fmt.qualityLabel("1080"));
        assertEquals("720P", Fmt.qualityLabel("720"));
        assertEquals("480P", Fmt.qualityLabel("480"));
        assertEquals("360", Fmt.qualityLabel("360"));
        assertEquals("", Fmt.qualityLabel(null));

        assertEquals("NAS 转发", Fmt.playModeLabel("relay"));
        assertEquals("302 直连", Fmt.playModeLabel("302"));
        assertEquals("302 直连", Fmt.playModeLabel(null));

        assertEquals("NVIDIA NVENC", Fmt.encoderLabel("nvenc"));
        assertEquals("Intel QSV", Fmt.encoderLabel("qsv"));
        assertEquals("AMD AMF", Fmt.encoderLabel("amf"));
        assertEquals("VideoToolbox", Fmt.encoderLabel("videotoolbox"));
        assertEquals("软件编码 x264", Fmt.encoderLabel("software"));
        assertEquals("libx265", Fmt.encoderLabel("libx265"));
        assertEquals("", Fmt.encoderLabel(null));

        assertEquals("科幻", Fmt.genreLabel("scifi"));
        assertEquals("纪录片", Fmt.genreLabel("documentary"));
        assertEquals("未知分类", Fmt.genreLabel("未知分类"));
        assertEquals("", Fmt.genreLabel(null));
    }

    @Test
    public void normTitle_keepsAsciiAlphanumericsAndCjkOnly() {
        assertEquals("thematrixreloaded2003", Fmt.normTitle("  The Matrix: Reloaded! (2003) "));
        assertEquals("流浪地球2", Fmt.normTitle("流浪地球 2"));
        assertEquals("duneparttwo2", Fmt.normTitle("Dune：Part Two 2"));
        assertEquals("", Fmt.normTitle(null));
        assertEquals("", Fmt.normTitle("!!! ---"));
    }

    @Test
    public void joinNonEmpty_skipsBlanks() {
        List<String> items = Arrays.asList("动作", "", null, "科幻", "冒险");
        assertEquals("动作,科幻,冒险", Fmt.joinNonEmpty(",", items));
        assertEquals("", Fmt.joinNonEmpty(",", null));
        assertEquals("", Fmt.joinNonEmpty(",", new ArrayList<>()));
        assertEquals("only", Fmt.joinNonEmpty("-", Collections.singletonList("only")));
    }

    @Test
    public void canPlay_requiresUserAndPermission() {
        assertFalse(Fmt.canPlay(null));
        Models.UserView u = new Models.UserView();
        assertFalse(Fmt.canPlay(u));
        u.canPlay = true;
        assertTrue(Fmt.canPlay(u));
    }

    @Test
    public void audioLabel_prefersLanguageAndTitleThenCodec() {
        assertEquals("音轨 2", Fmt.audioLabel(null, 1));

        Models.StreamInfo a = new Models.StreamInfo();
        a.language = "eng";
        a.title = "Commentary";
        a.codecName = "ac3";
        a.channels = 6;
        assertEquals("eng · Commentary #1", Fmt.audioLabel(a, 0));

        Models.StreamInfo titleOnly = new Models.StreamInfo();
        titleOnly.title = "Director";
        titleOnly.codecName = "aac";
        titleOnly.channels = 2;
        assertEquals("Director #2", Fmt.audioLabel(titleOnly, 1));

        Models.StreamInfo langOnly = new Models.StreamInfo();
        langOnly.language = "chi";
        assertEquals("chi #1", Fmt.audioLabel(langOnly, 0));

        Models.StreamInfo codecOnly = new Models.StreamInfo();
        codecOnly.codecName = "ac3";
        codecOnly.channels = 6;
        assertEquals("AC3 6声道 #3", Fmt.audioLabel(codecOnly, 2));

        Models.StreamInfo bare = new Models.StreamInfo();
        bare.codecName = "";
        assertEquals("音轨 #1", Fmt.audioLabel(bare, 0));
    }

    @Test
    public void probeDescriptions() {
        assertEquals("—", Fmt.probeVideoDesc(null));
        assertEquals("—", Fmt.probeAudioDesc(null));

        Models.ProbeInfo p = new Models.ProbeInfo();
        assertEquals("—", Fmt.probeVideoDesc(p));
        assertEquals("—", Fmt.probeAudioDesc(p));

        Models.StreamInfo v = new Models.StreamInfo();
        v.width = 1920;
        v.height = 1080;
        v.codecName = "hevc";
        v.hdrType = "HDR10";
        v.bitDepth = 10;
        p.video = v;
        p.format = "mkv";
        assertEquals("1920×1080 · HEVC · HDR10 · 10bit · mkv", Fmt.probeVideoDesc(p));

        Models.StreamInfo v2 = new Models.StreamInfo();
        v2.codecName = "h264";
        p.video = v2;
        p.format = "";
        assertEquals("H264", Fmt.probeVideoDesc(p));

        Models.StreamInfo emptyV = new Models.StreamInfo();
        p.video = emptyV;
        assertEquals("—", Fmt.probeVideoDesc(p));

        Models.StreamInfo a1 = new Models.StreamInfo();
        a1.language = "eng";
        a1.codecName = "truehd";
        a1.channels = 8;
        Models.StreamInfo a2 = new Models.StreamInfo();
        a2.codecName = "aac";
        a2.channels = 2;
        Models.StreamInfo a3 = new Models.StreamInfo();
        a3.language = "jpn";
        p.audios = Arrays.asList(a1, a2, a3);
        assertEquals("eng TRUEHD 8声道 / AAC 2声道 / jpn 未知编码", Fmt.probeAudioDesc(p));
    }

    @Test
    public void fmtBitrate_picksUnitAndPrecision() {
        assertEquals("—", Fmt.fmtBitrate(0));
        assertEquals("—", Fmt.fmtBitrate(-1));
        assertEquals("512 bps", Fmt.fmtBitrate(512));
        assertEquals("128 kbps", Fmt.fmtBitrate(128_000));
        assertEquals("1.28 Mbps", Fmt.fmtBitrate(1_280_000));
        assertEquals("12.50 Mbps", Fmt.fmtBitrate(12_500_000));
        assertEquals("120 Mbps", Fmt.fmtBitrate(120_000_000));
    }

    @Test
    public void fmtFps_trimsTrailingZeros() {
        assertEquals("—", Fmt.fmtFps(0));
        assertEquals("25 fps", Fmt.fmtFps(25.0));
        assertEquals("23.98 fps", Fmt.fmtFps(23.976));
        assertEquals("59.94 fps", Fmt.fmtFps(59.94));
        assertEquals("29.97 fps", Fmt.fmtFps(29.9701));
    }
}
