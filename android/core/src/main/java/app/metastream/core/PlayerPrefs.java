package app.metastream.core;

import android.content.SharedPreferences;

/** Per-device player preferences and per-title skip marks (mirrors localStorage ms-player-* / ms-skip-*). */
public class PlayerPrefs {
    public final String device;
    private final SharedPreferences sp;

    public PlayerPrefs(Core core, String device) {
        this.device = device;
        this.sp = core.playerPrefs(device);
    }

    public String quality() {
        String q = sp.getString("quality", "1080");
        for (String v : Core.QUALITIES) if (v.equals(q)) return q;
        return "1080";
    }

    public void setQuality(String q) {
        sp.edit().putString("quality", q).apply();
    }

    public double rate() {
        return clamp(sp.getFloat("rate", 1.0f), 0.25, 4.0);
    }

    public void setRate(double r) {
        sp.edit().putFloat("rate", (float) clamp(r, 0.25, 4.0)).apply();
    }

    public boolean autoNext() {
        return sp.getBoolean("autoNext", true);
    }

    public void setAutoNext(boolean v) {
        sp.edit().putBoolean("autoNext", v).apply();
    }

    public boolean colorFix() {
        return sp.getBoolean("colorFix", false);
    }

    public void setColorFix(boolean v) {
        sp.edit().putBoolean("colorFix", v).apply();
    }

    public float volume() {
        return clamp(sp.getFloat("volume", 1.0f), 0f, 1f);
    }

    public void setVolume(float v) {
        sp.edit().putFloat("volume", clamp(v, 0f, 1f)).apply();
    }

    /** -1 means "follow system brightness". */
    public float brightness() {
        return clamp(sp.getFloat("brightness", -1f), -1f, 1f);
    }

    public void setBrightness(float v) {
        sp.edit().putFloat("brightness", clamp(v, -1f, 1f)).apply();
    }

    public float zoom() {
        return clamp(sp.getFloat("zoom", 1f), 1f, 3f);
    }

    public void setZoom(float v) {
        sp.edit().putFloat("zoom", clamp(v, 1f, 3f)).apply();
    }

    public int seekStep() {
        int d = sp.getInt("seekStep", "tv".equals(device) ? 30 : 15);
        if (d < 5) d = 15;
        return d;
    }

    public void setSeekStep(int v) {
        sp.edit().putInt("seekStep", Math.max(5, v)).apply();
    }

    public int nextCountdown() {
        int v = sp.getInt("nextCountdown", 5);
        return Math.max(0, Math.min(30, v));
    }

    public void setNextCountdown(int v) {
        sp.edit().putInt("nextCountdown", Math.max(0, Math.min(30, v))).apply();
    }

    public String subLang() {
        String v = sp.getString("subLang", "zh-CN,zh-TW,en");
        return v == null || v.isEmpty() ? "zh-CN,zh-TW,en" : v;
    }

    public void setSubLang(String v) {
        sp.edit().putString("subLang", v).apply();
    }

    public String subMode() {
        String v = sp.getString("subMode", "auto");
        return v == null || v.isEmpty() ? "auto" : v;
    }

    public void setSubMode(String v) {
        sp.edit().putString("subMode", v).apply();
    }

    public boolean dolbyPassthrough() {
        return sp.getBoolean("dolbyPassthrough", false);
    }

    public void setDolbyPassthrough(boolean v) {
        sp.edit().putBoolean("dolbyPassthrough", v).apply();
    }

    // ---- skip marks ----
    public static class Skip {
        public int intro;
        public int outro;
    }

    public Skip loadSkip(String id) {
        Skip s = new Skip();
        String raw = sp.getString("skip_" + id, "");
        if (raw != null && raw.contains(",")) {
            try {
                String[] p = raw.split(",");
                s.intro = Math.max(0, Integer.parseInt(p[0].trim()));
                s.outro = Math.max(0, Integer.parseInt(p[1].trim()));
            } catch (RuntimeException ignored) {
            }
        }
        return s;
    }

    public void saveSkip(String id, Skip s) {
        sp.edit().putString("skip_" + id, Math.max(0, s.intro) + "," + Math.max(0, s.outro)).apply();
    }

    private static float clamp(float v, float a, float b) {
        return Math.max(a, Math.min(b, v));
    }

    private static double clamp(double v, double a, double b) {
        return Math.max(a, Math.min(b, v));
    }
}
