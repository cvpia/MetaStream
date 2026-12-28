package app.metastream.mobile;

/** Navigation callbacks provided by {@link MainActivity} to its fragments. */
public interface Host {
    void openDetail(String source, String type, String id);

    void openSearch();

    void closeSearch();

    boolean isAdmin();
}
