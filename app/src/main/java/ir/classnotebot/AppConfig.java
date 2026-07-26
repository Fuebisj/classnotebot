package ir.classnotebot;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * Loads config.json.
 *
 * On first run the bundled asset is copied to:
 *     Android/data/ir.classnotebot/files/config.json
 * After that the external copy wins, so the schedule, URLs and button texts can
 * be edited without rebuilding the APK.
 */
public class AppConfig {

    public JSONObject root;
    public File externalFile;

    public static AppConfig load(Context ctx) {
        AppConfig c = new AppConfig();
        try {
            File dir = ctx.getExternalFilesDir(null);
            c.externalFile = new File(dir, "config.json");

            if (!c.externalFile.exists()) {
                byte[] asset = readAll(ctx.getAssets().open("config.json"));
                FileOutputStream fos = new FileOutputStream(c.externalFile);
                fos.write(asset);
                fos.close();
            }

            byte[] data = readAll(new FileInputStream(c.externalFile));
            c.root = new JSONObject(new String(data, "UTF-8"));
        } catch (Throwable t) {
            ErrorLog.get(ctx).log("config", "failed to load config.json", t);
            try {
                c.root = new JSONObject(new String(readAll(ctx.getAssets().open("config.json")), "UTF-8"));
            } catch (Throwable ignored) {
                c.root = new JSONObject();
            }
        }
        return c;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return bos.toByteArray();
    }

    public String str(String path, String fallback) {
        Object o = dig(path);
        return o == null ? fallback : String.valueOf(o);
    }

    public int integer(String path, int fallback) {
        Object o = dig(path);
        if (o instanceof Number) return ((Number) o).intValue();
        try { return Integer.parseInt(String.valueOf(o)); } catch (Throwable t) { return fallback; }
    }

    public double dbl(String path, double fallback) {
        Object o = dig(path);
        if (o instanceof Number) return ((Number) o).doubleValue();
        try { return Double.parseDouble(String.valueOf(o)); } catch (Throwable t) { return fallback; }
    }

    public boolean bool(String path, boolean fallback) {
        Object o = dig(path);
        if (o instanceof Boolean) return (Boolean) o;
        return fallback;
    }

    public JSONArray array(String path) {
        Object o = dig(path);
        return (o instanceof JSONArray) ? (JSONArray) o : new JSONArray();
    }

    /** Dotted lookup, e.g. "recording.bitrate". */
    private Object dig(String path) {
        try {
            String[] parts = path.split("\\.");
            Object cur = root;
            for (String p : parts) {
                if (!(cur instanceof JSONObject)) return null;
                cur = ((JSONObject) cur).opt(p);
            }
            return cur;
        } catch (Throwable t) {
            return null;
        }
    }
}
