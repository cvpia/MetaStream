package app.metastream.core;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/** Per-title subtitle controller: import, persistence, offset and online search (mirrors web MSSub). */
public class SubtitleCtl {
    public static final String MODE_OFF = "";
    public static final String MODE_FILE = "file";
    public static final String MODE_EMBEDDED = "embedded";

    private final Core core;
    private final Context ctx;
    private final String itemId;
    private final SharedPreferences prefs;
    private final String storeKey;

    public String mode = MODE_OFF;
    public List<SubtitleParser.Cue> cues;
    public String rawText = "";
    public String fileName = "";
    public String label = "";
    public double offset = 0;
    public int embeddedIndex = -1;
    private Runnable listener;

    public SubtitleCtl(Core core, String itemId) {
        this.core = core;
        this.ctx = core.app;
        this.itemId = itemId == null ? "" : itemId;
        this.prefs = ctx.getSharedPreferences("ms_sub_prefs", Context.MODE_PRIVATE);
        this.storeKey = "ms_sub_" + this.itemId;
    }

    public void setListener(Runnable r) {
        this.listener = r;
    }

    private void notifyChanged() {
        if (listener != null) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
            }
        }
    }

    public boolean active() {
        return !MODE_OFF.equals(mode);
    }

    public String stateLabel() {
        if (MODE_FILE.equals(mode)) return label.isEmpty() ? "已开启" : label;
        if (MODE_EMBEDDED.equals(mode)) return "内嵌字幕";
        return "关闭";
    }

    public boolean useEmbeddedTrack() {
        return MODE_EMBEDDED.equals(mode);
    }

    private File rawFile() {
        String hash = String.format(Locale.US, "%08x", itemId.hashCode());
        File dir = new File(ctx.getFilesDir(), "subs");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "sub_" + hash + ".txt");
    }

    private void save() {
        try {
            SharedPreferences.Editor ed = prefs.edit();
            if (MODE_FILE.equals(mode) && rawText != null && !rawText.isEmpty()) {
                String raw = rawText.length() > 900000 ? rawText.substring(0, 900000) : rawText;
                try (FileOutputStream out = new FileOutputStream(rawFile())) {
                    out.write(raw.getBytes(StandardCharsets.UTF_8));
                }
                ed.putString(storeKey, core.api.gson.toJson(new Saved(MODE_FILE, fileName, label, offset, rawFile().getName())));
            } else {
                ed.putString(storeKey, core.api.gson.toJson(new Saved(MODE_OFF.equals(mode) ? "off" : mode, "", "", offset, "")));
            }
            ed.apply();
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private static class Saved {
        String mode;
        String name;
        String label;
        double offset;
        String file;

        Saved() {}

        Saved(String mode, String name, String label, double offset, String file) {
            this.mode = mode;
            this.name = name;
            this.label = label;
            this.offset = offset;
            this.file = file;
        }
    }

    /** Restores the remembered subtitle for this title. */
    public boolean restore() {
        try {
            String json = prefs.getString(storeKey, null);
            if (json == null) return false;
            Saved s = core.api.gson.fromJson(json, Saved.class);
            if (s == null) return false;
            offset = s.offset;
            if ("off".equals(s.mode)) {
                mode = MODE_OFF;
                notifyChanged();
                return false;
            }
            if ("file".equals(s.mode) && s.file != null) {
                File f = new File(new File(ctx.getFilesDir(), "subs"), s.file);
                if (f.exists()) {
                    String raw = readFile(f);
                    List<SubtitleParser.Cue> list = SubtitleParser.parseCues(raw, s.name == null ? "" : s.name);
                    if (!list.isEmpty()) {
                        cues = list;
                        rawText = raw;
                        fileName = s.name == null ? "" : s.name;
                        label = s.label == null || s.label.isEmpty() ? (fileName.isEmpty() ? "字幕" : fileName) : s.label;
                        mode = MODE_FILE;
                        notifyChanged();
                        return true;
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
        return false;
    }

    private static String readFile(File f) throws IOException {
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(f.length(), 4 * 1024 * 1024)];
            int off = 0, n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
            return new String(buf, 0, off, StandardCharsets.UTF_8);
        }
    }

    public void applyRaw(String raw, String name, String labelText) throws ApiException {
        List<SubtitleParser.Cue> list = SubtitleParser.parseCues(raw, name);
        if (list.isEmpty()) throw new ApiException("未能解析字幕内容，请确认文件是 SRT / ASS / SSA / VTT 文本字幕", 422, false, false, false);
        cues = list;
        rawText = raw;
        fileName = name == null || name.isEmpty() ? "subtitle.srt" : name;
        label = labelText == null || labelText.isEmpty() ? fileName : labelText;
        offset = 0;
        mode = MODE_FILE;
        embeddedIndex = -1;
        save();
        notifyChanged();
    }

    public void applyRaw(byte[] bytes, String name, String labelText) throws ApiException {
        applyRaw(SubtitleParser.decodeBytes(bytes), name, labelText);
    }

    public void applyBase64(String b64, String name, String labelText) throws ApiException {
        applyRaw(SubtitleParser.decodeBase64(b64), name, labelText);
    }

    public Models.SubSearchResponse search(String q, String lang, String searchMode) throws ApiException {
        return core.meta.subSearch(itemId, searchMode, lang, q);
    }

    public void download(long fileId, String labelText) throws ApiException {
        Models.SubtitleData res = core.meta.subDownload(fileId);
        if (res == null) throw new ApiException("字幕下载失败");
        applyBase64(res.data, res.fileName, labelText == null || labelText.isEmpty() ? res.fileName : labelText);
    }

    public void fetchUrl(String url) throws ApiException {
        Models.SubtitleData res = core.meta.subFetchUrl(url);
        if (res == null) throw new ApiException("字幕加载失败");
        applyBase64(res.data, res.fileName, res.fileName);
    }

    public void useEmbedded(int idx) {
        mode = MODE_EMBEDDED;
        embeddedIndex = Math.max(0, idx);
        save();
        notifyChanged();
    }

    /** Progress callback while the server extracts an embedded subtitle track. */
    public interface TrackProgress { void onProgress(String msg); }

    public Models.SubTrackList serverTracks() throws ApiException {
        return core.meta.subTracks(itemId);
    }

    public void useServerTrack(int idx, String labelText, TrackProgress progress) throws ApiException {
        String vtt = core.meta.subExtractVtt(itemId, idx, progress == null ? null : progress::onProgress);
        String name = labelText == null || labelText.isEmpty() ? ("内封字幕轨 " + (idx + 1)) : labelText;
        applyRaw(vtt, name, labelText);
    }

    public void setEmbeddedListSize(int count) {
        if (MODE_EMBEDDED.equals(mode) && (embeddedIndex < 0 || embeddedIndex >= count)) {
            embeddedIndex = 0;
        }
    }

    public void setOffset(double v) {
        offset = Math.round((v * 10.0)) / 10.0;
        save();
        notifyChanged();
    }

    public void addOffset(double delta) {
        setOffset(delta == 0 ? 0 : offset + delta);
    }

    public void disable() {
        mode = MODE_OFF;
        embeddedIndex = -1;
        save();
        notifyChanged();
    }

    public String offsetText() {
        return (offset >= 0 ? "+" : "") + String.format(Locale.US, "%.1fs", offset);
    }

    /** Cue text active at the given presentation time (already offset-aware), or null. */
    public String textAt(double time) {
        if (!MODE_FILE.equals(mode) || cues == null) return null;
        double t = time + offset;
        List<SubtitleParser.Cue> list = cues;
        int lo = 0, hi = list.size() - 1, ans = -1;
        // binary search for the last cue whose start <= t
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (list.get(mid).s <= t) {
                ans = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        for (int i = ans; i >= 0 && i >= ans - 4; i--) {
            SubtitleParser.Cue c = list.get(i);
            if (t >= c.s && t <= c.e) return c.text;
        }
        return null;
    }
}
