package ir.classnotebot;

import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Append-only diagnostics log with redaction.
 *
 * Never writes: passwords, cookies, tokens, form bodies, query strings.
 * URLs are reduced to scheme + host + path before being written.
 */
public class ErrorLog {

    private static ErrorLog instance;
    private final File file;
    private final Object lock = new Object();

    private ErrorLog(Context ctx) {
        File dir = ctx.getExternalFilesDir(null);
        file = new File(dir, "classnotebot-log.txt");
    }

    public static synchronized ErrorLog get(Context ctx) {
        if (instance == null) instance = new ErrorLog(ctx.getApplicationContext());
        return instance;
    }

    public File getFile() {
        return file;
    }

    /** Strips query string, fragment and credentials. Keeps scheme://host/path only. */
    public static String safeUrl(String url) {
        if (url == null) return "null";
        try {
            Uri u = Uri.parse(url);
            String scheme = u.getScheme() == null ? "" : u.getScheme();
            String host = u.getHost() == null ? "" : u.getHost();
            String path = u.getPath() == null ? "" : u.getPath();
            return scheme + "://" + host + path;
        } catch (Throwable t) {
            return "<unparseable-url>";
        }
    }

    public void log(String stage, String message) {
        log(stage, message, null);
    }

    public void log(String stage, String message, Throwable t) {
        String line = ts() + " [" + stage + "] " + message;
        if (t != null) {
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            line += "\n" + sw;
        }
        Log.i("ClassNoteBot", line);
        synchronized (lock) {
            try {
                FileOutputStream fos = new FileOutputStream(file, true);
                fos.write((line + "\n").getBytes("UTF-8"));
                fos.close();
            } catch (Throwable ignored) {
            }
        }
    }

    public void header(Context ctx) {
        log("env", "---- session start ----");
        log("env", "Android SDK = " + Build.VERSION.SDK_INT + " (" + Build.VERSION.RELEASE + ")");
        log("env", "device = " + Build.MANUFACTURER + " / " + Build.MODEL + " / " + Build.PRODUCT);
        log("env", "abi = " + java.util.Arrays.toString(Build.SUPPORTED_ABIS));
        log("env", "webview = " + Diagnostics.webViewVersion(ctx));
    }

    private String ts() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
    }
}
