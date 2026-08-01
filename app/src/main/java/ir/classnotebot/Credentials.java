package ir.classnotebot;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * The university login, kept the way Chrome keeps a saved password: on this
 * device only, never in the cloud, never in the error report.
 *
 * The value is encrypted with an AES key that lives inside the Android
 * Keystore, so the key itself never appears in the app's files. Emulators do
 * not always provide a working keystore, so a clearly marked plain fallback
 * exists; without it the whole feature would simply fail on BlueStacks.
 *
 * Stored form:  "1:<base64 iv>:<base64 ciphertext>"  encrypted
 *               "0:<base64 utf8>"                    fallback
 */
public class Credentials {

    private static final String PREFS = ScheduleEditorActivity.PREFS;
    private static final String KEY_USER = "loginUser";
    private static final String KEY_PASS = "loginPass";
    private static final String KEY_AUTO = "loginAuto";

    private static final String ALIAS = "cnb-login-key";
    private static final String TRANSFORM = "AES/GCM/NoPadding";
    private static final int TAG_BITS = 128;

    private Credentials() {
    }

    public static boolean has(Context ctx) {
        String p = pass(ctx);
        return p != null && !p.isEmpty();
    }

    public static String user(Context ctx) {
        return decode(ctx, prefs(ctx).getString(KEY_USER, ""));
    }

    public static String pass(Context ctx) {
        return decode(ctx, prefs(ctx).getString(KEY_PASS, ""));
    }

    public static boolean autoLogin(Context ctx) {
        return prefs(ctx).getBoolean(KEY_AUTO, true);
    }

    public static void setAutoLogin(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_AUTO, on).apply();
    }

    public static void save(Context ctx, String user, String pass) {
        prefs(ctx).edit()
                .putString(KEY_USER, encode(ctx, user == null ? "" : user))
                .putString(KEY_PASS, encode(ctx, pass == null ? "" : pass))
                .apply();
        ErrorLog.get(ctx).log("login", "credentials saved");
    }

    public static void clear(Context ctx) {
        prefs(ctx).edit().remove(KEY_USER).remove(KEY_PASS).apply();
        ErrorLog.get(ctx).log("login", "credentials cleared");
    }

    /** True when the value on disk is really protected by the keystore. */
    public static boolean encrypted(Context ctx) {
        return prefs(ctx).getString(KEY_PASS, "").startsWith("1:");
    }

    // ------------------------------------------------------------------

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String encode(Context ctx, String plain) {
        if (plain.isEmpty()) return "";
        try {
            Cipher c = Cipher.getInstance(TRANSFORM);
            c.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = c.getIV();
            byte[] ct = c.doFinal(plain.getBytes("UTF-8"));
            return "1:" + Base64.encodeToString(iv, Base64.NO_WRAP)
                    + ":" + Base64.encodeToString(ct, Base64.NO_WRAP);
        } catch (Throwable t) {
            ErrorLog.get(ctx).log("login", "keystore unavailable, storing without encryption");
            try {
                return "0:" + Base64.encodeToString(plain.getBytes("UTF-8"), Base64.NO_WRAP);
            } catch (Throwable t2) {
                return "";
            }
        }
    }

    private static String decode(Context ctx, String stored) {
        if (stored == null || stored.isEmpty()) return "";
        try {
            if (stored.startsWith("0:")) {
                return new String(Base64.decode(stored.substring(2), Base64.NO_WRAP), "UTF-8");
            }
            if (!stored.startsWith("1:")) return "";
            String[] parts = stored.split(":");
            if (parts.length != 3) return "";
            byte[] iv = Base64.decode(parts[1], Base64.NO_WRAP);
            byte[] ct = Base64.decode(parts[2], Base64.NO_WRAP);
            Cipher c = Cipher.getInstance(TRANSFORM);
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(TAG_BITS, iv));
            return new String(c.doFinal(ct), "UTF-8");
        } catch (Throwable t) {
            // A wiped keystore makes the old value unreadable for good.
            ErrorLog.get(ctx).log("login", "could not read stored credentials", t);
            return "";
        }
    }

    private static SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        KeyStore.Entry e = ks.getEntry(ALIAS, null);
        if (e instanceof KeyStore.SecretKeyEntry) {
            return ((KeyStore.SecretKeyEntry) e).getSecretKey();
        }
        KeyGenerator kg = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(false)
                .build());
        return kg.generateKey();
    }
}
