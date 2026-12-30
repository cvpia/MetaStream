package app.metastream.tv;

/** Host callbacks exposed by {@link TvMainActivity} to the TV panes. */
public interface TvHost {
    void openDetail(String source, String type, String id);

    void play(String id);

    void toast(String msg);

    void refreshChrome();

    boolean isAdmin();

    void openSettings(String pane);

    void logout();

    void reconnect();

    /** Locks the app immediately and shows the launch lock screen. */
    void lockNow();
}
