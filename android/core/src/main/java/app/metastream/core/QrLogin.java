package app.metastream.core;

/**
 * Payload format of the TV login QR code. The TV renders {@code metastream://tv-login?t=<token>};
 * the phone app scans it, extracts the token and authorizes the TV login on the server.
 */
public final class QrLogin {
    public static final String PREFIX = "metastream://tv-login?t=";

    private QrLogin() {
    }

    public static String payload(String token) {
        return PREFIX + (token == null ? "" : token.trim());
    }

    /** Extracts the login token from a scanned QR string, or "" when it is not a TV login QR. */
    public static String tokenFrom(String scanned) {
        if (scanned == null) return "";
        String s = scanned.trim();
        if (!s.startsWith(PREFIX)) return "";
        String rest = s.substring(PREFIX.length());
        int cut = rest.indexOf('&');
        if (cut >= 0) rest = rest.substring(0, cut);
        rest = rest.trim();
        if (rest.isEmpty() || rest.length() > 128) return "";
        for (int i = 0; i < rest.length(); i++) {
            char c = rest.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '-' || c == '_';
            if (!ok) return "";
        }
        return rest;
    }
}
