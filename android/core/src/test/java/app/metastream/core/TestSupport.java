package app.metastream.core;

import android.content.Context;
import java.lang.reflect.Field;

/** Shared helpers for Robolectric tests. */
final class TestSupport {
    private TestSupport() {}

    /** Re-creates the process singleton so every test gets a Core bound to its own Application. */
    static Core freshCore(Context ctx, String defaultServer) {
        try {
            Field f = Core.class.getDeclaredField("instance");
            f.setAccessible(true);
            f.set(null, null);
        } catch (Exception e) {
            throw new IllegalStateException("cannot reset Core singleton", e);
        }
        return Core.init(ctx, defaultServer);
    }
}
