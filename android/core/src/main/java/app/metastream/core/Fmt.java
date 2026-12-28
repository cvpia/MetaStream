package app.metastream.core;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** Pure formatting helpers shared by both native clients (unit-testable on the JVM). */
public final class Fmt {
    private Fmt() {}

    public static String fmtTime(double seconds) {
        long s = Math.max(0, (long) Math.floor(seconds));
        long h = s / 3600, m = (s % 3600) / 60, ss = s % 60;
        return (h > 0 ? h + ":" : "") + String.format(Locale.US, "%02d:%02d", m, ss);
    }

    public static String fmtSize(long bytes) {
        if (bytes <= 0) return "0 B";
        double b = bytes;
        String[] units = {"B", "KB", "MB", "GB", "TB"};
        int i = 0;
        while (b >= 1024 && i < units.length - 1) {
            b /= 1024;
            i++;
        }
        if (i == 0) return String.format(Locale.US, "%.0f %s", b, units[i]);
        if (b >= 100) return String.format(Locale.US, "%.0f %s", b, units[i]);
        return String.format(Locale.US, "%.1f %s", b, units[i]);
    }

    /** Formats a bitrate in bits per second (e.g. 1280000 → "1.28 Mbps"). */
    public static String fmtBitrate(long bps) {
        if (bps <= 0) return "—";
        if (bps >= 100_000_000L) return String.format(Locale.US, "%.0f Mbps", bps / 1_000_000.0);
        if (bps >= 1_000_000L) return String.format(Locale.US, "%.2f Mbps", bps / 1_000_000.0);
        if (bps >= 1_000L) return String.format(Locale.US, "%.0f kbps", bps / 1_000.0);
        return bps + " bps";
    }

    /** Formats a frame rate without trailing zeros (23.976 → "23.98 fps", 25 → "25 fps"). */
    public static String fmtFps(double fps) {
        if (fps <= 0) return "—";
        if (Math.abs(fps - Math.round(fps)) < 0.01) return Math.round(fps) + " fps";
        String s = String.format(Locale.US, "%.2f", fps);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s + " fps";
    }

    private static Date parseDate(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        String s = raw.trim();
        String[] patterns = {"yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd"};
        for (String p : patterns) {
            try {
                SimpleDateFormat f = new SimpleDateFormat(p, Locale.US);
                if (p.endsWith("'Z'")) f.setTimeZone(TimeZone.getTimeZone("UTC"));
                f.setLenient(false);
                return f.parse(s);
            } catch (ParseException ignored) {
            }
        }
        return null;
    }

    public static String fmtDate(String raw) {
        Date d = parseDate(raw);
        if (d == null) return raw == null ? "" : raw;
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(d);
    }

    public static String fmtDateTime(String raw) {
        Date d = parseDate(raw);
        if (d == null) return raw == null ? "" : raw;
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(d);
    }

    public static String expireText(Models.UserView u) {
        if (u == null) return "—";
        if (u.neverExpires) return "永不过期（管理员）";
        if (u.expireAt == null || u.expireAt.trim().isEmpty()) return "—";
        return fmtDate(u.expireAt) + (u.expired ? "（已过期）" : "");
    }

    /** 115 账号 VIP 到期时间：forever 为永久，expire 为秒（或毫秒）级时间戳。 */
    public static String expireText(Models.Account115 acc) {
        if (acc == null) return "未知";
        if (acc.forever) return "永久有效";
        if (acc.expire > 0) {
            long ms = acc.expire > 1_000_000_000_000L ? acc.expire : acc.expire * 1000L;
            return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(ms));
        }
        return "未知（接口未返回）";
    }

    public static String roleLabel(String role) {
        if ("admin".equals(role)) return "管理员";
        if ("member".equals(role)) return "成员";
        if ("guest".equals(role)) return "访客";
        return role == null ? "" : role;
    }

    public static String qualityLabel(String q) {
        if ("original".equals(q)) return "原画";
        if ("1080".equals(q)) return "1080P";
        if ("720".equals(q)) return "720P";
        if ("480".equals(q)) return "480P";
        return q == null ? "" : q;
    }

    public static String playModeLabel(String m) {
        return "relay".equals(m) ? "NAS 转发" : "302 直连";
    }

    public static String encoderLabel(String enc) {
        if (enc == null) return "";
        switch (enc) {
            case "nvenc": return "NVIDIA NVENC";
            case "qsv": return "Intel QSV";
            case "amf": return "AMD AMF";
            case "videotoolbox": return "VideoToolbox";
            case "software": return "软件编码 x264";
            default: return enc;
        }
    }

    public static String normTitle(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        String lower = s.toLowerCase(Locale.ROOT);
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || (c >= 0x4e00 && c <= 0x9fa5)) sb.append(c);
        }
        return sb.toString();
    }

    public static String genreLabel(String key) {
        if (key == null) return "";
        switch (key) {
            case "action": return "动作";
            case "adventure": return "冒险";
            case "animation": return "动画";
            case "comedy": return "喜剧";
            case "crime": return "犯罪";
            case "documentary": return "纪录片";
            case "drama": return "剧情";
            case "family": return "家庭";
            case "fantasy": return "奇幻";
            case "history": return "历史";
            case "horror": return "恐怖";
            case "music": return "音乐";
            case "mystery": return "悬疑";
            case "romance": return "爱情";
            case "scifi": return "科幻";
            case "thriller": return "惊悚";
            case "war": return "战争";
            case "western": return "西部";
            case "short": return "短片";
            default: return key;
        }
    }

    public static String audioLabel(Models.StreamInfo a, int i) {
        if (a == null) return "音轨 " + (i + 1);
        String lang = a.language == null ? "" : a.language.trim();
        String title = a.title == null ? "" : a.title.trim();
        if (!lang.isEmpty() || !title.isEmpty()) {
            String l = lang.isEmpty() ? title : (title.isEmpty() ? lang : lang + " · " + title);
            return l + " #" + (i + 1);
        }
        String codec = a.codecName == null || a.codecName.isEmpty() ? "音轨" : a.codecName.toUpperCase(Locale.ROOT);
        return codec + (a.channels > 0 ? " " + a.channels + "声道" : "") + " #" + (i + 1);
    }

    public static String probeVideoDesc(Models.ProbeInfo p) {
        if (p == null || p.video == null) return "—";
        Models.StreamInfo v = p.video;
        StringBuilder sb = new StringBuilder();
        if (v.width > 0 && v.height > 0) sb.append(v.width).append("×").append(v.height).append(" · ");
        if (v.codecName != null) sb.append(v.codecName.toUpperCase(Locale.ROOT));
        if (v.hdrType != null && !v.hdrType.isEmpty()) sb.append(" · ").append(v.hdrType);
        if (v.bitDepth > 8) sb.append(" · ").append(v.bitDepth).append("bit");
        if (p.format != null && !p.format.isEmpty()) sb.append(" · ").append(p.format);
        return sb.length() == 0 ? "—" : sb.toString();
    }

    public static String probeAudioDesc(Models.ProbeInfo p) {
        if (p == null || p.audios == null || p.audios.isEmpty()) return "—";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < p.audios.size(); i++) {
            Models.StreamInfo a = p.audios.get(i);
            if (i > 0) sb.append(" / ");
            if (a.language != null && !a.language.isEmpty()) sb.append(a.language).append(' ');
            if (a.codecName != null && !a.codecName.isEmpty()) sb.append(a.codecName.toUpperCase(Locale.ROOT));
            else sb.append("未知编码");
            if (a.channels > 0) sb.append(' ').append(a.channels).append("声道");
        }
        return sb.toString();
    }

    public static boolean canPlay(Models.UserView u) {
        return u != null && u.canPlay;
    }

    public static String joinNonEmpty(String sep, List<String> items) {
        if (items == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String s : items) {
            if (s == null || s.isEmpty()) continue;
            if (sb.length() > 0) sb.append(sep);
            sb.append(s);
        }
        return sb.toString();
    }
}
