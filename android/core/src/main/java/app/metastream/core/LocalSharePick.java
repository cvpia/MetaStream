package app.metastream.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Picks only the entry that precisely matches the requested TMDB/Douban work
 * from a 115 share (port of internal/server/share_pick.go). Preference order:
 * MKV first, then 4K > 2K; episodes are collected by episode number with
 * already-saved episodes skipped for incremental backfill.
 */
public class LocalSharePick {
    public static class Target {
        public String title = "";
        public String originalTitle = "";
        public int year;
        public int tmdbId;
        public String mediaType = "movie";
        public int season = 1;
        public int totalEpisodes;
        public Set<Integer> covered = new HashSet<>();
    }

    public static class Candidate {
        public Local115.ShareItem item;
        public String path = "";
        public int episode;
        public int score;
        public boolean isDir;
    }

    public static class Pick {
        public List<Local115.ShareItem> items = new ArrayList<>();
        public List<String> names = new ArrayList<>();
        public List<Integer> episodes = new ArrayList<>();
        public boolean matched;
        public String reason = "";
    }

    private static final int MAX_DEPTH = 3;
    private static final int MAX_NODES = 400;

    private static final Pattern RE_YEAR = Pattern.compile("(^|[^0-9])((?:19|20)\\d{2})([^0-9]|$)");
    private static final Pattern RE_BRACKET = Pattern.compile("\\[[^\\]]*\\]|（[^）]*）|\\([^)]*\\)");
    private static final Pattern RE_RELEASE_TAGS = Pattern.compile(
            "(?i)(?:\\b(?:2160p|4k|uhd|1440p|2k|1080p|720p|576p|480p|blu-?ray|bdrip|remux|web-?dl|webrip|hdtv|dvdrip"
                    + "|x264|x265|h\\.?264|h\\.?265|hevc|avc|hdr10\\+?|hdr|dolby|vision|dv|atmos|truehd|dts-?hd|dts"
                    + "|dd\\+|eac3|ac3|aac|flac|10bit|8bit|mkv|mp4|m2ts|ts|iso|avi|rmvb|wmv|mov|imax|uncut|extended"
                    + "|director'?s.?cut|theatrical)\\b|中英|双语|国配|粤语|简繁|字幕组|原盘|国英|完整版|未删减|修复版|高清|超清|蓝光|全集)");
    private static final Pattern RE_EPISODE_TAGS = Pattern.compile(
            "(?i)([sS]\\d{1,2}[\\s._-]?[eE][pP]?\\d{1,3}|[sS]\\d{1,2}(?:[\\s._-]|$)|第\\s*\\d{1,2}\\s*[季部]|第\\s*\\d{1,3}\\s*[集话話]|全\\s*\\d{1,3}\\s*集|\\d{1,3}\\s*集全|ep?\\d{1,3}(?:[^a-z0-9]|$)|(?:^|[\\s._-])e\\d{1,3}(?:[\\s._-]|$))");
    private static final Pattern RE_EXCLUDE = Pattern.compile(
            "(?i)(预告|花絮|样片|幕后|特辑|宣传片|片头|片尾|海报|封面|字幕|音轨|ost|原声|花絮|trailer|teaser|sample|extras?|bonus|behind.?the.?scenes|featurette|menu|thumbnail|preview|mv)");
    private static final Pattern RE_4K = Pattern.compile("(?i)(2160p|4k|uhd|超4k)");
    private static final Pattern RE_2K = Pattern.compile("(?i)(1440p|2k)");
    private static final Pattern RE_SEASON_DIR = Pattern.compile("(?i)([sS](\\d{1,2})|第\\s*(\\d{1,2})\\s*季)");

    private static final Pattern RE_SE = Pattern.compile("(?i)[sS](\\d{1,2})[\\s._-]?[eE][pP]?(\\d{1,3})");
    private static final Pattern RE_EP = Pattern.compile("(?i)(?:^|[^a-z])ep?(\\d{1,3})(?:[^a-z0-9]|$)");
    private static final Pattern RE_CN_EP = Pattern.compile("第\\s*(\\d{1,2})\\s*[季部].*?第\\s*(\\d{1,3})\\s*[集话話]");
    private static final Pattern RE_CN_EP2 = Pattern.compile("第\\s*(\\d{1,3})\\s*[集话話]");
    private static final Pattern RE_CN_S = Pattern.compile("第\\s*(\\d{1,2})\\s*[季部]");

    public static String normTitle(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (Character.isLetterOrDigit(ch)) sb.append(Character.toLowerCase(ch));
        }
        return sb.toString();
    }

    public static String extLower(String name) {
        if (name == null) return "";
        String base = name;
        int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
        if (slash >= 0) base = base.substring(slash + 1);
        int dot = base.lastIndexOf('.');
        if (dot <= 0 || dot == base.length() - 1) return "";
        return base.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String trimExt(String name) {
        String base = name == null ? "" : name;
        int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
        int dot = base.lastIndexOf('.');
        if (dot > slash + 1 && dot < base.length() - 1) return base.substring(0, dot);
        return base;
    }

    public static String stripReleaseTags(String name) {
        String s = trimExt(name);
        s = RE_BRACKET.matcher(s).replaceAll(" ");
        s = RE_RELEASE_TAGS.matcher(s).replaceAll(" ");
        s = RE_EPISODE_TAGS.matcher(s).replaceAll(" ");
        s = RE_YEAR.matcher(s).replaceAll(" ");
        return normTitle(s);
    }

    public static List<Integer> yearsIn(String name) {
        List<Integer> out = new ArrayList<>();
        if (name == null) return out;
        Matcher m = RE_YEAR.matcher(name);
        while (m.find()) {
            try {
                out.add(Integer.parseInt(m.group(2)));
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    public static boolean yearConflict(String name, int want) {
        if (want <= 0) return false;
        for (int y : yearsIn(name)) {
            if (y > 0 && (y < want - 1 || y > want + 1)) return true;
        }
        return false;
    }

    public static boolean yearInRange(String name, int want) {
        if (want <= 0) return false;
        for (int y : yearsIn(name)) {
            if (y >= want - 1 && y <= want + 1) return true;
        }
        return false;
    }

    public static boolean coreTitleEquals(String name, String title) {
        String core = stripReleaseTags(name);
        String nt = normTitle(title);
        return !nt.isEmpty() && core.equals(nt);
    }

    /** Returns {season, episode}. */
    public static int[] parseSeasonEpisode(String name) {
        String s = trimExt(name == null ? "" : name);
        Matcher m = RE_SE.matcher(s);
        if (m.find()) return new int[]{parseInt(m.group(1)), parseInt(m.group(2))};
        m = RE_CN_EP.matcher(s);
        if (m.find()) return new int[]{parseInt(m.group(1)), parseInt(m.group(2))};
        int season = 0, episode = 0;
        m = RE_CN_S.matcher(s);
        if (m.find()) season = parseInt(m.group(1));
        m = RE_CN_EP2.matcher(s);
        if (m.find()) episode = parseInt(m.group(1));
        if (episode == 0) {
            m = RE_EP.matcher(s);
            if (m.find()) episode = parseInt(m.group(1));
        }
        return new int[]{season, episode};
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** MKV first, then 4K > 2K; remux / HDR add small bonuses. */
    public static int shareVersionScore(String name, long size) {
        int score = 0;
        String ext = extLower(name);
        switch (ext) {
            case "mkv": score += 1000; break;
            case "iso": score += 400; break;
            case "mp4": case "m2ts": case "ts": score += 50; break;
            default: break;
        }
        String low = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (RE_4K.matcher(low).find()) score += 400;
        else if (RE_2K.matcher(low).find()) score += 300;
        else if (low.contains("1080")) score += 200;
        else if (low.contains("720")) score += 100;
        if (low.contains("remux") || low.contains("原盘")) score += 60;
        if (low.contains("hdr") || low.contains("dolby") || low.contains("dv") || low.contains("atmos")) score += 30;
        if (size > 0) score += (int) (Math.min(size / (1024L * 1024L * 1024L), 100L) / 10);
        return score;
    }

    /** Returns {episode, score} when the entry matches, or null otherwise. */
    public static int[] shareEntryMatches(String name, String parent, Target t) {
        if (RE_EXCLUDE.matcher(name).find()) return null;
        if (yearConflict(name, t.year)) return null;
        if (parent != null && !parent.isEmpty() && coreTitleEquals(parent, t.title) && yearConflict(parent, t.year)) return null;
        String full = (parent != null && !parent.isEmpty()) ? parent + "/" + name : name;
        String core = stripReleaseTags(name);
        String[] titles = new String[]{t.title, t.originalTitle};
        boolean matchedTitle = false;
        for (String title : titles) {
            String nt = normTitle(title);
            if (nt.isEmpty()) continue;
            if (core.equals(nt)) { matchedTitle = true; break; }
            if (core.startsWith(nt)) {
                String rest = core.substring(nt.length());
                int i = 0;
                while (i < rest.length() && rest.charAt(i) >= '0' && rest.charAt(i) <= '9') i++;
                if (i == rest.length()) { matchedTitle = true; break; }
            }
        }
        if (!matchedTitle) return null;
        int score = shareVersionScore(name, 0);
        if (yearInRange(name, t.year)) score += 80;
        if ("tv".equals(t.mediaType)) {
            int[] se = parseSeasonEpisode(full);
            int season = se[0], ep = se[1];
            if (season > 0 && t.season > 0 && season != t.season) return null;
            if (ep <= 0) return new int[]{0, score};
            if (t.covered != null && t.covered.contains(ep)) return null;
            return new int[]{ep, score};
        }
        return new int[]{0, score};
    }

    public static Pick pickFromShare(Local115 pan, String shareCode, String pwd, Target t) throws IOException {
        final List<Candidate> list = new ArrayList<>();
        final int[] visited = {0};
        walk(pan, shareCode, pwd, "", "", "", MAX_DEPTH, t, list, visited);

        List<Candidate> files = new ArrayList<>();
        List<Candidate> dirs = new ArrayList<>();
        for (Candidate c : list) {
            if (c.isDir) dirs.add(c); else files.add(c);
        }
        Collections.sort(files, new Comparator<Candidate>() {
            @Override
            public int compare(Candidate a, Candidate b) {
                if (a.score != b.score) return Integer.compare(b.score, a.score);
                return a.path.compareTo(b.path);
            }
        });
        Pick out = new Pick();
        if ("tv".equals(t.mediaType)) {
            Map<Integer, Candidate> byEp = new TreeMap<>();
            for (Candidate c : files) {
                if (c.episode <= 0) continue;
                Candidate old = byEp.get(c.episode);
                if (old == null || c.score > old.score) byEp.put(c.episode, c);
            }
            for (Map.Entry<Integer, Candidate> e : byEp.entrySet()) {
                out.items.add(e.getValue().item);
                out.names.add(e.getValue().path);
                out.episodes.add(e.getKey());
            }
            if (out.items.isEmpty()) {
                for (Candidate c : dirs) {
                    Matcher m = RE_SEASON_DIR.matcher(c.item.name == null ? "" : c.item.name);
                    if (m.find()) {
                        String g = m.group(2) != null && !m.group(2).isEmpty() ? m.group(2) : m.group(3);
                        int s = parseInt(g);
                        if (t.season <= 0 || s == t.season) {
                            out.items.add(c.item);
                            out.names.add(c.path);
                            break;
                        }
                    }
                }
            }
        } else {
            if (!files.isEmpty()) {
                out.items.add(files.get(0).item);
                out.names.add(files.get(0).path);
            } else if (!dirs.isEmpty()) {
                Collections.sort(dirs, new Comparator<Candidate>() {
                    @Override
                    public int compare(Candidate a, Candidate b) {
                        return Integer.compare(b.score, a.score);
                    }
                });
                for (Candidate c : dirs) {
                    if (coreTitleEquals(c.item.name, t.title) || coreTitleEquals(c.item.name, t.originalTitle)) {
                        out.items.add(c.item);
                        out.names.add(c.path);
                        break;
                    }
                }
            }
        }
        out.matched = !out.items.isEmpty();
        if (!out.matched) out.reason = "分享内未找到与 TMDB/豆瓣当前条目精确匹配的资源，已跳过不保存";
        return out;
    }

    private static void walk(Local115 pan, String shareCode, String pwd, String cid, String prefix, String parent,
                             int depth, Target t, List<Candidate> out, int[] visited) throws IOException {
        if (depth < 0 || visited[0] >= MAX_NODES) return;
        Local115.ShareSnap snap = pan.shareSnap(shareCode, pwd, cid);
        if (snap == null || snap.items == null) return;
        visited[0] += snap.items.size();
        for (Local115.ShareItem it : snap.items) {
            String p = (prefix == null || prefix.isEmpty()) ? it.name : prefix + "/" + it.name;
            int[] m = shareEntryMatches(it.name, parent, t);
            if (m != null) {
                Candidate c = new Candidate();
                c.item = it;
                c.path = p;
                c.episode = m[0];
                c.score = m[1];
                c.isDir = it.isDir;
                out.add(c);
            }
            if (it.isDir && depth > 0) {
                String nextParent;
                if (coreTitleEquals(it.name, t.title)) nextParent = it.name;
                else if (parent != null && !parent.isEmpty()) nextParent = parent;
                else nextParent = "";
                walk(pan, shareCode, pwd, it.cid, p, nextParent, depth - 1, t, out, visited);
            }
        }
    }

    /** Merges newly saved episodes into the stored coverage and returns the sorted set. */
    public static Set<Integer> mergeCovered(Set<Integer> old, List<Integer> picked) {
        Set<Integer> all = new TreeSet<>();
        if (old != null) all.addAll(old);
        if (picked != null) {
            for (Integer n : picked) if (n != null && n > 0) all.add(n);
        }
        return all;
    }
}
