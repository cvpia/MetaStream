package app.metastream.core;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.fingerprint.FingerprintManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.security.keystore.KeyGenParameterSpec;
import android.text.TextUtils;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * Device-local App lock (启动锁). Stored purely on this device, independent from
 * server configuration and from the local-mode SQLite library.
 *
 * <p>When enabled the phone/TV asks for the system fingerprint prompt on launch;
 * devices without an enrolled fingerprint fall back to the password set here.
 */
public final class AppLock {
    private static final String PREFS = "metastream_app_lock";
    private static final String K_ENABLED = "enabled";
    private static final String K_SALT = "salt";
    private static final String K_HASH = "hash";
    private static final String K_BIO = "biometric";
    private static final int ITERATIONS = 4096;

    /** Unlock state for the current process (reset automatically when the process dies). */
    private static volatile boolean unlocked = false;

    private AppLock() {}

    private static SharedPreferences sp(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context ctx) {
        return sp(ctx).getBoolean(K_ENABLED, false) && hasPassword(ctx);
    }

    public static boolean hasPassword(Context ctx) {
        return !sp(ctx).getString(K_HASH, "").isEmpty();
    }

    public static boolean isBiometricEnabled(Context ctx) {
        return sp(ctx).getBoolean(K_BIO, true);
    }

    public static void setBiometricEnabled(Context ctx, boolean on) {
        sp(ctx).edit().putBoolean(K_BIO, on).apply();
    }

    /** Enables the lock and stores a salted hash of the unlock password (4–64 chars). */
    public static void setPassword(Context ctx, String password) {
        String pw = password == null ? "" : password;
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        String hash = hash(pw, salt);
        StringBuilder sb = new StringBuilder();
        for (byte b : salt) sb.append(String.format("%02x", b));
        sp(ctx).edit()
                .putBoolean(K_ENABLED, true)
                .putString(K_SALT, sb.toString())
                .putString(K_HASH, hash)
                .apply();
        unlocked = true;
    }

    /** Enables the lock only when a password has already been saved. */
    public static boolean setEnabled(Context ctx, boolean on) {
        if (!on) {
            disable(ctx);
            return true;
        }
        if (!hasPassword(ctx)) return false;
        sp(ctx).edit().putBoolean(K_ENABLED, true).apply();
        return true;
    }

    public static void disable(Context ctx) {
        sp(ctx).edit().putBoolean(K_ENABLED, false).remove(K_SALT).remove(K_HASH).apply();
        unlocked = true;
    }

    public static boolean verify(Context ctx, String password) {
        SharedPreferences p = sp(ctx);
        String saltHex = p.getString(K_SALT, "");
        String want = p.getString(K_HASH, "");
        if (saltHex.isEmpty() || want.isEmpty()) return false;
        byte[] salt = new byte[saltHex.length() / 2];
        for (int i = 0; i + 1 < saltHex.length(); i += 2) {
            try {
                salt[i / 2] = (byte) Integer.parseInt(saltHex.substring(i, i + 2), 16);
            } catch (NumberFormatException e) {
                return false;
            }
        }
        String got = hash(password == null ? "" : password, salt);
        return constantTimeEquals(want, got);
    }

    private static String hash(String pw, byte[] salt) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] cur = (pw + "\u0000").getBytes(StandardCharsets.UTF_8);
            // Iterated salted SHA-256 (sufficient for a local launch lock; not a network credential).
            md.update(salt);
            cur = md.digest(cur);
            for (int i = 1; i < ITERATIONS; i++) {
                md.reset();
                md.update(salt);
                cur = md.digest(cur);
            }
            StringBuilder sb = new StringBuilder();
            for (byte b : cur) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null || a.length() != b.length()) return false;
        int diff = 0;
        for (int i = 0; i < a.length(); i++) diff |= a.charAt(i) ^ b.charAt(i);
        return diff == 0;
    }

    public static boolean isUnlocked() {
        return unlocked;
    }

    public static void setUnlocked(boolean value) {
        unlocked = value;
    }

    /** True when the device has usable enrolled fingerprint/face biometrics. */
    public static boolean hasBiometric(Context ctx) {
        if (ctx == null) return false;
        Context app = ctx.getApplicationContext();
        try {
            FingerprintManager fm = (FingerprintManager) app.getSystemService(Context.FINGERPRINT_SERVICE);
            if (fm != null && fm.isHardwareDetected() && fm.hasEnrolledFingerprints()) return true;
        } catch (Throwable ignored) {
        }
        // Android 10+ 的生物识别服务：部分设备 FINGERPRINT_SERVICE 为空或旧 API 返回 false，
        // 这里用反射调用平台 BiometricManager.canAuthenticate（避免依赖编译期新 API）。
        try {
            Class<?> bmClass = Class.forName("android.hardware.biometrics.BiometricManager");
            Object bm = bmClass.getMethod("from", Context.class).invoke(null, app);
            if (bm != null) {
                if (Build.VERSION.SDK_INT >= 30) {
                    // Authenticators.BIOMETRIC_WEAK = 0x00FF
                    int r = (Integer) bmClass.getMethod("canAuthenticate", int.class).invoke(bm, 0x00FF);
                    if (r == 0) return true;
                } else if (Build.VERSION.SDK_INT >= 29) {
                    int r = (Integer) bmClass.getMethod("canAuthenticate").invoke(bm);
                    if (r == 0) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static volatile CancellationSignal currentSignal;

    /** Cancels an in-flight system biometric prompt (e.g. when the user starts typing a password). */
    public static void cancelBiometric() {
        CancellationSignal s = currentSignal;
        currentSignal = null;
        if (s != null) {
            try {
                s.cancel();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Shows the system biometric prompt. onSuccess / onFail always run on the main thread.
     * Callers fall back to the password input when hasBiometric() is false or onFail fires.
     */
    public static void authenticateBiometric(final Activity act, final Runnable onSuccess, final Runnable onFail) {
        if (act == null) {
            if (onFail != null) onFail.run();
            return;
        }
        if (!hasBiometric(act)) {
            if (onFail != null) onFail.run();
            return;
        }
        cancelBiometric();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                android.hardware.biometrics.BiometricPrompt.Builder pb =
                        new android.hardware.biometrics.BiometricPrompt.Builder(act)
                                .setTitle("解锁 MetaStream")
                                .setSubtitle("请使用系统指纹解锁")
                                .setConfirmationRequired(false);
                // setNegativeButton was added in Android 11 (API 30); on 28/29 the back key cancels.
                if (Build.VERSION.SDK_INT >= 30) {
                    pb.setNegativeButton("使用密码", act.getMainExecutor(), (dialog, which) -> {
                        currentSignal = null;
                        if (onFail != null) onFail.run();
                    });
                }
                final android.hardware.biometrics.BiometricPrompt prompt = pb.build();
                final CancellationSignal signal = new CancellationSignal();
                currentSignal = signal;
                prompt.authenticate(signal, act.getMainExecutor(),
                        new android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                            @Override
                            public void onAuthenticationSucceeded(android.hardware.biometrics.BiometricPrompt.AuthenticationResult result) {
                                currentSignal = null;
                                if (onSuccess != null) onSuccess.run();
                            }

                            @Override
                            public void onAuthenticationError(int errorCode, CharSequence errString) {
                                currentSignal = null;
                                if (onFail != null) onFail.run();
                            }

                            @Override
                            public void onAuthenticationFailed() {
                                // Keep the system prompt open so the user can retry.
                            }
                        });
                return;
            } catch (Throwable t) {
                // Fall through to the legacy FingerprintManager below.
            }
        }
        try {
            @SuppressWarnings("deprecation")
            FingerprintManager fm = (FingerprintManager) act.getSystemService(Context.FINGERPRINT_SERVICE);
            if (fm == null || !fm.isHardwareDetected() || !fm.hasEnrolledFingerprints()) {
                if (onFail != null) onFail.run();
                return;
            }
            final CancellationSignal signal = new CancellationSignal();
            currentSignal = signal;
            fm.authenticate(null, signal, 0, new FingerprintManager.AuthenticationCallback() {
                @Override
                public void onAuthenticationSucceeded(FingerprintManager.AuthenticationResult result) {
                    currentSignal = null;
                    act.runOnUiThread(() -> {
                        if (onSuccess != null) onSuccess.run();
                    });
                }

                @Override
                public void onAuthenticationError(int errorCode, CharSequence errString) {
                    currentSignal = null;
                    act.runOnUiThread(() -> {
                        if (onFail != null) onFail.run();
                    });
                }
            }, null);
        } catch (Throwable t) {
            currentSignal = null;
            if (onFail != null) onFail.run();
        }
    }

    public static boolean isBlank(String s) {
        return TextUtils.isEmpty(s);
    }
}
