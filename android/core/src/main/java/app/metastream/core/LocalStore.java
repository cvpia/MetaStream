package app.metastream.core;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Local SQLite database for independent Android / TV mode (no server needed). */
public class LocalStore extends SQLiteOpenHelper {
    private static final String DB_NAME = "metastream_local.db";
    private static final int DB_VERSION = 2;
    private static final String LIST_SEP = "\u001F";

    public static class Item {
        public String id = "";
        public String title = "";
        public String fileName = "";
        public String panPath = "";
        public String pickCode = "";
        public long size;
        public String mediaType = "movie";
        public String strmPath = "";
        public String magnet = "";
        public long addedAt;
        public String status = "downloading";

        // ---- library metadata (posters / classification / versions) ----
        public int tmdbId;
        public int season;
        public int episode;
        public String poster = "";
        public String backdrop = "";
        public String sourceName = "";
        public String originalTitle = "";
        public String overview = "";
        public String releaseDate = "";
        public int year;
        public int runtime;
        public List<String> genres = new ArrayList<>();
        public List<String> countries = new ArrayList<>();
        public double vote;
        public int voteCount;
        public double popularity;
        public String category = "";
        public double playPos;
        public double duration;
        public long lastPlayed;
        public long metaAt;

        public double percentDone() {
            if (duration > 0 && playPos > 0) return Math.min(1.0, playPos / duration);
            return 0;
        }
    }

    public LocalStore(Context ctx) {
        super(ctx.getApplicationContext(), DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS local_library ("
                + "id TEXT PRIMARY KEY, title TEXT, file_name TEXT, pan_path TEXT, pick_code TEXT, "
                + "size INTEGER, media_type TEXT, strm_path TEXT, magnet TEXT, added_at INTEGER, status TEXT, "
                + "tmdb_id INTEGER DEFAULT 0, season INTEGER DEFAULT 0, episode INTEGER DEFAULT 0, "
                + "poster TEXT, backdrop TEXT, source_name TEXT, original_title TEXT, overview TEXT, "
                + "release_date TEXT, year INTEGER DEFAULT 0, runtime INTEGER DEFAULT 0, "
                + "genres TEXT, countries TEXT, vote REAL DEFAULT 0, vote_count INTEGER DEFAULT 0, "
                + "popularity REAL DEFAULT 0, category TEXT, play_pos REAL DEFAULT 0, duration REAL DEFAULT 0, "
                + "last_played INTEGER DEFAULT 0, meta_at INTEGER DEFAULT 0)");
        db.execSQL("CREATE TABLE IF NOT EXISTS kv (key TEXT PRIMARY KEY, value TEXT)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        onCreate(db);
        if (oldVersion < 2) {
            String[][] cols = {
                    {"tmdb_id", "INTEGER DEFAULT 0"}, {"season", "INTEGER DEFAULT 0"}, {"episode", "INTEGER DEFAULT 0"},
                    {"poster", "TEXT"}, {"backdrop", "TEXT"}, {"source_name", "TEXT"}, {"original_title", "TEXT"},
                    {"overview", "TEXT"}, {"release_date", "TEXT"}, {"year", "INTEGER DEFAULT 0"},
                    {"runtime", "INTEGER DEFAULT 0"}, {"genres", "TEXT"}, {"countries", "TEXT"},
                    {"vote", "REAL DEFAULT 0"}, {"vote_count", "INTEGER DEFAULT 0"}, {"popularity", "REAL DEFAULT 0"},
                    {"category", "TEXT"}, {"play_pos", "REAL DEFAULT 0"}, {"duration", "REAL DEFAULT 0"},
                    {"last_played", "INTEGER DEFAULT 0"}, {"meta_at", "INTEGER DEFAULT 0"},
            };
            for (String[] c : cols) {
                try {
                    db.execSQL("ALTER TABLE local_library ADD COLUMN " + c[0] + " " + c[1]);
                } catch (RuntimeException ignored) {
                    // Column already exists (fresh install path) - keep going.
                }
            }
        }
    }

    public void upsert(Item item) {
        ContentValues cv = new ContentValues();
        cv.put("id", item.id);
        cv.put("title", item.title);
        cv.put("file_name", item.fileName);
        cv.put("pan_path", item.panPath);
        cv.put("pick_code", item.pickCode);
        cv.put("size", item.size);
        cv.put("media_type", item.mediaType);
        cv.put("strm_path", item.strmPath);
        cv.put("magnet", item.magnet);
        cv.put("added_at", item.addedAt);
        cv.put("status", item.status);
        cv.put("tmdb_id", item.tmdbId);
        cv.put("season", item.season);
        cv.put("episode", item.episode);
        cv.put("poster", item.poster == null ? "" : item.poster);
        cv.put("backdrop", item.backdrop == null ? "" : item.backdrop);
        cv.put("source_name", item.sourceName == null ? "" : item.sourceName);
        cv.put("original_title", item.originalTitle == null ? "" : item.originalTitle);
        cv.put("overview", item.overview == null ? "" : item.overview);
        cv.put("release_date", item.releaseDate == null ? "" : item.releaseDate);
        cv.put("year", item.year);
        cv.put("runtime", item.runtime);
        cv.put("genres", joinList(item.genres));
        cv.put("countries", joinList(item.countries));
        cv.put("vote", item.vote);
        cv.put("vote_count", item.voteCount);
        cv.put("popularity", item.popularity);
        cv.put("category", item.category == null ? "" : item.category);
        cv.put("play_pos", item.playPos);
        cv.put("duration", item.duration);
        cv.put("last_played", item.lastPlayed);
        cv.put("meta_at", item.metaAt);
        SQLiteDatabase db = getWritableDatabase();
        db.insertWithOnConflict("local_library", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public Item get(String id) {
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery("SELECT * FROM local_library WHERE id=?", new String[]{id})) {
            return c.moveToFirst() ? read(c) : null;
        }
    }

    public List<Item> listAll() {
        List<Item> out = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery("SELECT * FROM local_library ORDER BY added_at DESC", null)) {
            while (c.moveToNext()) out.add(read(c));
        }
        return out;
    }

    public void delete(String id) {
        getWritableDatabase().delete("local_library", "id=?", new String[]{id});
    }

    public void clear() {
        getWritableDatabase().delete("local_library", null, null);
    }

    private static Item read(Cursor c) {
        Item it = new Item();
        it.id = str(c, "id");
        it.title = str(c, "title");
        it.fileName = str(c, "file_name");
        it.panPath = str(c, "pan_path");
        it.pickCode = str(c, "pick_code");
        it.size = num(c, "size");
        it.mediaType = str(c, "media_type");
        it.strmPath = str(c, "strm_path");
        it.magnet = str(c, "magnet");
        it.addedAt = num(c, "added_at");
        it.status = str(c, "status");
        it.tmdbId = (int) num(c, "tmdb_id");
        it.season = (int) num(c, "season");
        it.episode = (int) num(c, "episode");
        it.poster = str(c, "poster");
        it.backdrop = str(c, "backdrop");
        it.sourceName = str(c, "source_name");
        it.originalTitle = str(c, "original_title");
        it.overview = str(c, "overview");
        it.releaseDate = str(c, "release_date");
        it.year = (int) num(c, "year");
        it.runtime = (int) num(c, "runtime");
        it.genres = splitList(str(c, "genres"));
        it.countries = splitList(str(c, "countries"));
        it.vote = dbl(c, "vote");
        it.voteCount = (int) num(c, "vote_count");
        it.popularity = dbl(c, "popularity");
        it.category = str(c, "category");
        it.playPos = dbl(c, "play_pos");
        it.duration = dbl(c, "duration");
        it.lastPlayed = num(c, "last_played");
        it.metaAt = num(c, "meta_at");
        return it;
    }

    private static long num(Cursor c, String col) {
        int i = c.getColumnIndex(col);
        return i < 0 || c.isNull(i) ? 0L : c.getLong(i);
    }

    private static double dbl(Cursor c, String col) {
        int i = c.getColumnIndex(col);
        return i < 0 || c.isNull(i) ? 0d : c.getDouble(i);
    }

    private static String str(Cursor c, String col) {
        int i = c.getColumnIndex(col);
        return i < 0 || c.isNull(i) ? "" : c.getString(i);
    }

    private static String joinList(List<String> list) {
        if (list == null || list.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            String v = s == null ? "" : s.trim();
            if (v.isEmpty()) continue;
            if (sb.length() > 0) sb.append(LIST_SEP);
            sb.append(v);
        }
        return sb.toString();
    }

    private static List<String> splitList(String s) {
        List<String> out = new ArrayList<>();
        if (s == null || s.isEmpty()) return out;
        for (String p : Arrays.asList(s.split(LIST_SEP))) {
            if (p != null && !p.trim().isEmpty()) out.add(p.trim());
        }
        return out;
    }

    public String kvGet(String key, String def) {
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery("SELECT value FROM kv WHERE key=?", new String[]{key})) {
            return c.moveToFirst() ? c.getString(0) : def;
        }
    }

    public void kvSet(String key, String value) {
        ContentValues cv = new ContentValues();
        cv.put("key", key);
        cv.put("value", value == null ? "" : value);
        getWritableDatabase().insertWithOnConflict("kv", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }
}
