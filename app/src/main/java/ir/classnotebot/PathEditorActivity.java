package ir.classnotebot;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Edits the routing settings: how the app finds its way from the login page to
 * the class it is supposed to record.
 *
 * Everything here used to be fixed inside the APK, which meant that a renamed
 * button on the university site turned into a broken build and a wait for a new
 * download. The site is not ours and it does change, so the addresses, the
 * words printed on its buttons and the marks that identify a live room belong
 * in a screen, not in the source.
 *
 * The values are written straight into the config.json the app already reads,
 * and the previous file is kept as config-backup.json, because a single typo in
 * a URL would otherwise leave no way back.
 *
 * A word about the lists: each line is one alternative and matching stops at
 * the first one found. That is why the same button appears several times over
 * (ورود به کلاس / ورود به جلسه / Join): whichever the page happens to print
 * that day, one of them will hit. Adding a line is safe, and it is the usual
 * repair when a step stops working.
 */
public class PathEditorActivity extends Activity {

    private static final int STR = 0;
    private static final int LINES = 1;
    private static final int INT = 2;

    private static class Field {
        String path;
        int kind;
        EditText box;
    }

    private final List<Field> fields = new ArrayList<>();
    private AppConfig cfg;
    private LinearLayout col;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        cfg = AppConfig.load(this);

        ScrollView sv = new ScrollView(this);
        sv.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int p = dp(12);
        col.setPadding(p, p, p, p);
        sv.addView(col);

        note("این صفحه مسیر حرکت برنامه را تعیین می‌کند: از صفحهٔ ورود تا داخل کلاس.\n"
                + "در کادرهای چندخطی، هر خط یک گزینه است و هرکدام زودتر پیدا شود همان کلیک می‌شود.\n"
                + "اگر مرحله‌ای کار نکرد، معمولاً کافی است متن دکمهٔ واقعی سایت را یک خط اضافه کنید.");

        header("۱. آدرس‌ها");
        field(STR, "urls.sso", "صفحهٔ ورود (دکمهٔ ورود اولیه)");
        field(STR, "urls.lms", "صفحهٔ درس‌ها");
        field(STR, "urls.authHost", "دامنهٔ صفحهٔ ورود (برای تشخیص منقضی شدن نشست)");
        field(STR, "urls.adobeActivityContains", "نشانهٔ صفحهٔ کلاس مجازی در آدرس");
        field(STR, "urls.adobeHost", "دامنهٔ اتاق کلاس");

        header("۲. متن دکمه‌های سایت (هر خط یک گزینه)");
        field(LINES, "selectors.virtualClassTexts", "رفتن به کلاس مجازی");
        field(LINES, "selectors.joinTexts", "ورود به کلاس");
        field(LINES, "selectors.archiveTexts", "جلسات برگزار شده");
        field(LINES, "selectors.playTexts", "پخش جلسهٔ ضبط‌شده");
        field(LINES, "selectors.forbiddenTexts", "دکمه‌های ممنوع — هرگز کلیک نمی‌شوند");
        field(LINES, "selectors.clickable", "چه عناصری قابل کلیک حساب شوند (CSS)");

        header("۳. تشخیص اتاق کلاس");
        field(LINES, "waitRoom.texts", "نشانهٔ «استاد هنوز نیامده»");
        field(LINES, "waitRoom.roomTexts", "نشانهٔ «داخل کلاس هستیم» (خالی = فهرست پیش‌فرض خود برنامه)");
        field(INT, "waitRoom.pollSeconds", "هر چند ثانیه صفحه وارسی شود");
        field(INT, "waitRoom.reloadEverySeconds", "هر چند ثانیه صفحه تازه شود");
        field(INT, "waitRoom.maxWaitMinutes", "حداکثر انتظار برای استاد (دقیقه)");

        header("۴. آرشیو");
        field(INT, "archive.rowIndex", "ردیف پیش‌فرض جدول جلسات (۱ = بالاترین، ۱− = آخرین)");

        header("۵. شناسهٔ مرورگر");
        note("ادوبی کانکت برای مرورگر موبایل پیغام «Use the mobile app» می‌دهد؛ به همین دلیل فقط "
                + "روی دامنه‌های زیر خودرا دسکتاپ معرفی می‌کند.");
        field(LINES, "desktopUaHosts", "دامنه‌هایی که حالت دسکتاپ می‌خواهند");
        field(STR, "userAgent", "شناسهٔ موبایل");
        field(STR, "desktopUserAgent", "شناسهٔ دسکتاپ");

        note("فایل تنظیمات:\n" + (cfg.externalFile == null ? "?" : cfg.externalFile.getAbsolutePath()));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);

        Button save = new Button(this);
        save.setText("ذخیره");
        save.setOnClickListener(v -> save());
        row.addView(save);

        Button reset = new Button(this);
        reset.setText("بازگرداندن پیش‌فرض");
        reset.setOnClickListener(v -> confirmReset());
        row.addView(reset);

        Button cancel = new Button(this);
        cancel.setText("بی‌خیال");
        cancel.setOnClickListener(v -> finish());
        row.addView(cancel);

        col.addView(row);

        setContentView(sv);
        load();
    }

    // ------------------------------------------------------------------
    // Building the form
    // ------------------------------------------------------------------

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private void header(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(15f);
        t.setTextColor(Color.parseColor("#0D47A1"));
        t.setPadding(0, dp(16), 0, dp(4));
        col.addView(t);
    }

    private void note(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(11f);
        t.setTextColor(Color.parseColor("#546E7A"));
        t.setPadding(0, dp(4), 0, dp(4));
        col.addView(t);
    }

    private void field(int kind, String path, String label) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(12f);
        t.setPadding(0, dp(8), 0, 0);
        col.addView(t);

        EditText e = new EditText(this);
        e.setTextSize(12f);
        if (kind == INT) {
            // Signed, because -1 means "the last row".
            e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
            e.setSingleLine(true);
        } else if (kind == LINES) {
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            e.setSingleLine(false);
            e.setMinLines(2);
        } else {
            e.setInputType(InputType.TYPE_CLASS_TEXT);
            e.setSingleLine(false);
        }
        col.addView(e);

        Field f = new Field();
        f.path = path;
        f.kind = kind;
        f.box = e;
        fields.add(f);
    }

    // ------------------------------------------------------------------
    // Reading and writing
    // ------------------------------------------------------------------

    private void load() {
        for (Field f : fields) {
            f.box.setText(show(cfg.root, f));
        }
    }

    private String show(JSONObject root, Field f) {
        Object o = dig(root, f.path);
        if (o == null) return "";
        if (f.kind == LINES) {
            if (!(o instanceof JSONArray)) return String.valueOf(o);
            JSONArray a = (JSONArray) o;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < a.length(); i++) {
                if (i > 0) sb.append('\n');
                sb.append(a.optString(i, ""));
            }
            return sb.toString();
        }
        return String.valueOf(o);
    }

    private void save() {
        JSONObject root = cfg.root;
        List<String> bad = new ArrayList<>();

        for (Field f : fields) {
            String raw = f.box.getText().toString().trim();
            try {
                if (f.kind == INT) {
                    if (raw.isEmpty()) continue;
                    put(root, f.path, Integer.valueOf(Integer.parseInt(raw)));
                } else if (f.kind == LINES) {
                    if (raw.isEmpty()) {
                        // An empty list is not the same as no list: removing the
                        // key lets the app fall back to its built-in defaults.
                        remove(root, f.path);
                        continue;
                    }
                    JSONArray a = new JSONArray();
                    for (String line : raw.split("\\r?\\n")) {
                        String s = line.trim();
                        if (!s.isEmpty()) a.put(s);
                    }
                    put(root, f.path, a);
                } else {
                    if (raw.isEmpty()) continue;
                    put(root, f.path, raw);
                }
            } catch (Throwable t) {
                bad.add(f.path);
            }
        }

        if (!bad.isEmpty()) {
            Toast.makeText(this, "این مقادیر خوانده نشد: " + bad, Toast.LENGTH_LONG).show();
            return;
        }

        try {
            writeConfig(root);
        } catch (Throwable t) {
            ErrorLog.get(this).log("paths", "could not write config.json", t);
            new AlertDialog.Builder(this)
                    .setTitle("ذخیره نشد")
                    .setMessage(String.valueOf(t))
                    .setPositiveButton("باشد", null)
                    .show();
            return;
        }

        ErrorLog.get(this).log("paths", "routing settings saved");
        setResult(RESULT_OK);
        Toast.makeText(this, "ذخیره شد", Toast.LENGTH_SHORT).show();
        finish();
    }

    /** Writes config.json, keeping the previous file as config-backup.json. */
    private void writeConfig(JSONObject root) throws Exception {
        File f = cfg.externalFile;
        if (f == null) throw new IllegalStateException("no config file");

        if (f.exists()) {
            byte[] old = readAll(new FileInputStream(f));
            FileOutputStream bak = new FileOutputStream(new File(f.getParentFile(), "config-backup.json"));
            bak.write(old);
            bak.close();
        }

        FileOutputStream fos = new FileOutputStream(f);
        fos.write(root.toString(2).getBytes("UTF-8"));
        fos.close();
    }

    private void confirmReset() {
        new AlertDialog.Builder(this)
                .setTitle("بازگرداندن پیش‌فرض")
                .setMessage("فقط همین تنظیمات مسیریابی به حالت اولیه برمی‌گردد. "
                        + "برنامهٔ درس‌ها، رمز ذخیره‌شده و فایل‌های ضبط‌شده دست نمی‌خورند.\n\n"
                        + "برای اعمال شدن باید دکمهٔ ذخیره را بزنید.")
                .setPositiveButton("برگردان", (d, w) -> resetToAsset())
                .setNegativeButton("بی‌خیال", null)
                .show();
    }

    /** Refills the boxes from the config.json bundled inside the APK. */
    private void resetToAsset() {
        try {
            InputStream in = getAssets().open("config.json");
            JSONObject asset = new JSONObject(new String(readAll(in), "UTF-8"));
            for (Field f : fields) {
                f.box.setText(show(asset, f));
            }
            Toast.makeText(this, "مقادیر اولیه برگشت — حالا ذخیره کنید", Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(this, "خواندن مقادیر اولیه ناموفق بود: " + t, Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------------
    // Dotted paths
    // ------------------------------------------------------------------

    private Object dig(JSONObject root, String path) {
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

    private void put(JSONObject root, String path, Object value) throws Exception {
        String[] parts = path.split("\\.");
        JSONObject cur = root;
        for (int i = 0; i < parts.length - 1; i++) {
            JSONObject next = cur.optJSONObject(parts[i]);
            if (next == null) {
                next = new JSONObject();
                cur.put(parts[i], next);
            }
            cur = next;
        }
        cur.put(parts[parts.length - 1], value);
    }

    private void remove(JSONObject root, String path) {
        String[] parts = path.split("\\.");
        JSONObject cur = root;
        for (int i = 0; i < parts.length - 1; i++) {
            cur = cur.optJSONObject(parts[i]);
            if (cur == null) return;
        }
        cur.remove(parts[parts.length - 1]);
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return bos.toByteArray();
    }
}
