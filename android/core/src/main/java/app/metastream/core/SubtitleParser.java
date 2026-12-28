package app.metastream.core;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** SRT / ASS / SSA / VTT subtitle decoding and parsing, aligned with web/subtitles.js. */
public final class SubtitleParser {
    private SubtitleParser() {}

    public static class Cue {
        public final double s;
        public final double e;
        public final String text;

        public Cue(double s, double e, String text) {
            this.s = s;
            this.e = e;
            this.text = text;
        }
    }

    private static final Pattern TIME_RE = Pattern.compile("(?:(\\d+):)?(\\d{1,2}):(\\d{1,2})(?:\\.(\\d{1,3}))?");
    private static final Pattern VTT_LINE_RE = Pattern.compile("([0-9:.,\\s]+?)\\s*-->\\s*([0-9:.,]+)");

    public static byte[] decodeBase64(String b64) {
        if (b64 == null) return new byte[0];
        String s = b64.trim();
        int comma = s.indexOf(',');
        if (s.startsWith("data:") && comma > 0) s = s.substring(comma + 1);
        try {
            return android.util.Base64.decode(s, android.util.Base64.DEFAULT);
        } catch (RuntimeException e) {
            return new byte[0];
        }
    }

    public static String decodeBytes(byte[] u8) {
        if (u8 == null) return "";
        if (u8.length >= 2 && (u8[0] & 0xFF) == 0xFF && (u8[1] & 0xFF) == 0xFE) {
            return new String(u8, 2, u8.length - 2, StandardCharsets.UTF_16LE);
        }
        if (u8.length >= 2 && (u8[0] & 0xFF) == 0xFE && (u8[1] & 0xFF) == 0xFF) {
            return new String(u8, 2, u8.length - 2, StandardCharsets.UTF_16BE);
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(u8)).toString();
        } catch (CharacterCodingException ignored) {
        }
        try {
            return new String(u8, Charset.forName("GB18030"));
        } catch (RuntimeException ignored) {
        }
        return new String(u8, StandardCharsets.UTF_8);
    }

    public static double toSec(String str) {
        if (str == null || str.trim().isEmpty()) return 0;
        Matcher m = TIME_RE.matcher(str.trim().replace(',', '.'));
        if (!m.find()) return 0;
        double h = m.group(1) != null ? Double.parseDouble(m.group(1)) : 0;
        double mm = Double.parseDouble(m.group(2));
        double ss = Double.parseDouble(m.group(3));
        String ms = m.group(4) == null ? "0" : m.group(4);
        if (ms.length() == 1) ms = ms + "00";
        else if (ms.length() == 2) ms = ms + "0";
        ms = (ms + "000").substring(0, 3);
        return h * 3600 + mm * 60 + ss + Double.parseDouble(ms) / 1000.0;
    }

    public static String stripAssTags(String t) {
        if (t == null) return "";
        String s = t.replaceAll("\\{[^}]*\\}", "")
                .replace("\\N", "\n")
                .replace("\\n", "\n")
                .replace("\\h", " ")
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
        s = s.replaceAll("[ \\t]+\\n", "\n");
        return s.trim();
    }

    private static String escapeHtml(String t) {
        return t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    public static List<Cue> parseCues(String rawIn, String name) {
        List<Cue> out = new ArrayList<>();
        if (rawIn == null) return out;
        String raw = rawIn.replace("\r\n", "\n").replace("\r", "\n");
        if (raw.startsWith("\uFEFF")) raw = raw.substring(1);
        String lowerName = name == null ? "" : name.toLowerCase(Locale.ROOT);
        String ext = lowerName.contains(".") ? lowerName.substring(lowerName.lastIndexOf('.') + 1) : "";
        boolean isAss = ext.equals("ass") || ext.equals("ssa") || (Pattern.compile("\\[Events]", Pattern.CASE_INSENSITIVE).matcher(raw).find() && raw.contains("Dialogue:"));
        if (isAss) {
            String[] lines = raw.split("\n", -1);
            boolean inEvents = false;
            int cStart = 1, cEnd = 2, cText = 9;
            for (String line : lines) {
                String t = line.trim();
                if (t.startsWith("[")) {
                    inEvents = t.equalsIgnoreCase("[Events]");
                    continue;
                }
                if (!inEvents) continue;
                if (t.toLowerCase(Locale.ROOT).startsWith("format") && t.contains(":")) {
                    String[] cols = t.substring(t.indexOf(':') + 1).split(",", -1);
                    for (int i = 0; i < cols.length; i++) {
                        String c = cols[i].trim().toLowerCase(Locale.ROOT);
                        if (c.equals("start")) cStart = i;
                        else if (c.equals("end")) cEnd = i;
                        else if (c.equals("text")) cText = i;
                    }
                    continue;
                }
                if (!t.toLowerCase(Locale.ROOT).startsWith("dialogue")) continue;
                int colon = t.indexOf(':');
                if (colon < 0) continue;
                String body = t.substring(colon + 1);
                List<String> parts = new ArrayList<>();
                Collections.addAll(parts, body.split(",", -1));
                int maxIdx = Math.max(cStart, Math.max(cEnd, cText));
                while (parts.size() <= maxIdx) parts.add("");
                if (cText < parts.size() - 1) {
                    StringBuilder tail = new StringBuilder();
                    for (int i = cText; i < parts.size(); i++) {
                        if (i > cText) tail.append(',');
                        tail.append(parts.get(i));
                    }
                    while (parts.size() > cText + 1) parts.remove(parts.size() - 1);
                    parts.set(cText, tail.toString());
                }
                double s = cStart < parts.size() ? toSec(parts.get(cStart)) : 0;
                double e = cEnd < parts.size() ? toSec(parts.get(cEnd)) : 0;
                String text = stripAssTags(cText < parts.size() ? parts.get(cText) : "");
                if (e > s && !text.isEmpty()) out.add(new Cue(s, e, text));
            }
        } else {
            String clean = raw.replaceFirst("(?i)^WEBVTT[^\\n]*\\n", "");
            String[] blocks = clean.split("\\n\\s*\\n");
            for (String b : blocks) {
                String[] lines = b.split("\n", -1);
                int li = -1;
                for (int i = 0; i < lines.length; i++) {
                    if (lines[i].contains("-->")) {
                        li = i;
                        break;
                    }
                }
                if (li < 0) continue;
                Matcher m = VTT_LINE_RE.matcher(lines[li]);
                if (!m.find()) continue;
                double s = toSec(m.group(1));
                double e = toSec(m.group(2));
                StringBuilder tb = new StringBuilder();
                for (int i = li + 1; i < lines.length; i++) {
                    if (tb.length() > 0) tb.append('\n');
                    tb.append(lines[i].replaceAll("\\s+$", ""));
                }
                String text = escapeHtml(tb.toString());
                text = text.replaceAll("&lt;(/?(?:i|b|u))&gt;", "<$1>").trim();
                if (e > s && !text.trim().isEmpty()) out.add(new Cue(s, e, text));
            }
        }
        out.sort(Comparator.comparingDouble(c -> c.s));
        return out;
    }

    /** Returns the active cue text (plain) at the given playback time, or null. */
    public static String activeText(List<Cue> cues, double t) {
        if (cues == null) return null;
        for (Cue c : cues) {
            if (t >= c.s && t <= c.e) return c.text;
            if (c.s > t) break;
        }
        return null;
    }
}
