package app.metastream.core;

/** Error thrown for any non-successful MetaStream API call. */
public class ApiException extends Exception {
    public final int status;
    public final boolean authRequired;
    public final boolean setupRequired;
    public final boolean forbidden;

    public ApiException(String message, int status, boolean authRequired, boolean setupRequired, boolean forbidden) {
        super(message);
        this.status = status;
        this.authRequired = authRequired;
        this.setupRequired = setupRequired;
        this.forbidden = forbidden;
    }

    public ApiException(String message) {
        this(message, 0, false, false, false);
    }

    public boolean isNetwork() {
        return status == 0;
    }

    public boolean isAuth() {
        return status == 401 || authRequired;
    }

    public boolean isForbidden() {
        return status == 403 || forbidden;
    }
}
