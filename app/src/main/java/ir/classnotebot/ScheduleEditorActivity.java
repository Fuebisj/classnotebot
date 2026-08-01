package ir.classnotebot;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Edits the course list and the weekly timetable inside the app.
 *
 * Everything is written back into the same config.json that already lives at
 * Android/data/ir.classnotebot/files/config.json, so nothing here needs a new
 * APK. Only the "courses" array is replaced; URLs, button texts and recording
 * settings in that file are left exactly as they are.
 *
 * The old file is copied to config-backup.json before every save, because one
 * bad edit should never cost the whole configuration.
 */
public class ScheduleEditorActivity extends Activity {

    public static final String PREFS = "classnotebot";

    /** Course titles scraped from the LMS page, so they can be picked here. */
    public static final String KEY_SITE_TITLES = "siteCourseTitles";

    private static final String[] DAY_KEYS = {
            "SATURDAY", "SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY"};

    private static final String[] DAY_FA = {
            "شنبه", "یک‌شنبه", "دوشنبه", "سه‌شنبه", "چهارشنبه", "پنجشنبه", "جمعه"};

    private AppConfig cfg;
    private LinearLayout box;
    private final List<CourseRow> rows = new ArrayList<>();

    private class SlotRow {
        Spinner day;
        Button start;
        Button end;
        View view;
    }

    private class CourseRow {
        String id;
        EditText title;
        EditText aliases;
        LinearLayout slotsBox;
        final List<SlotRow> slots = new ArrayList<>();
        View view;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        cfg = AppConfig.load(this);

        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setPadding(dp(10), dp(10), dp(10), dp(10));
        sv.addView(root);
        setContentView(sv);

        TextView help = new TextView(this);
        help.setText("نام درس باید با آنچه در سایت نوشته شده بخواند. "
                + "اگر مطمئن نیستید، از دکمهٔ «انتخاب از فهرست سایت» استفاده کنید.\n"
                + "بعد از ذخیره، زنگ‌های هفتگی خودکار دوباره چیده می‌شوند.");
        help.setTextSize(12f);
        help.setPadding(0, 0, 0, dp(8));
        root.addView(help);

        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        root.addView(box);

        Button add = new Button(this);
        add.setText("+ افزودن درس");
        add.setOnClickListener(v -> addCourse(null));
        root.addView(add);

        Button save = new Button(this);
        save.setText("ذخیره و به‌روزرسانی زنگ‌ها");
        save.setOnClickListener(v -> save());
        root.addView(save);

        Button cancel = new Button(this);
        cancel.setText("بی‌خیال");
        cancel.setOnClickListener(v -> finish());
        root.addView(cancel);

        JSONArray courses = cfg.array("courses");
        for (int i = 0; i < courses.length(); i++) addCourse(courses.optJSONObject(i));
        if (courses.length() == 0) addCourse(null);
    }

    // ------------------------------------------------------------------

    private void addCourse(JSONObject c) {
        final CourseRow cr = new CourseRow();
        String existing = c == null ? "" : c.optString("id", "");
        cr.id = existing.isEmpty()
                ? ("course-" + System.currentTimeMillis() + "-" + rows.size())
                : existing;

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(0xFFECEFF1);
        card.setPadding(dp(8), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(6), 0, dp(6));
        card.setLayoutParams(lp);

        card.addView(label("نام درس"));
        cr.title = new EditText(this);
        cr.title.setSingleLine(true);
        cr.title.setHint("مثلاً تفسیر موضوعی قرآن");
        if (c != null) cr.title.setText(c.optString("title", ""));
        card.addView(cr.title);

        Button pick = new Button(this);
        pick.setText("انتخاب از فهرست سایت");
        pick.setOnClickListener(v -> pickFromSite(cr));
        card.addView(pick);

        card.addView(label("نام‌های دیگر — هر کدام در یک خط (اختیاری)"));
        cr.aliases = new EditText(this);
        cr.aliases.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        cr.aliases.setHint("جامعه شناسی آموزش و پرورش");
        if (c != null) {
            JSONArray al = c.optJSONArray("aliases");
            String t = c.optString("title", "");
            StringBuilder sb = new StringBuilder();
            if (al != null) {
                for (int i = 0; i < al.length(); i++) {
                    String a = al.optString(i, "").trim();
                    if (a.isEmpty() || a.equals(t)) continue;
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(a);
                }
            }
            cr.aliases.setText(sb.toString());
        }
        card.addView(cr.aliases);

        card.addView(label("جلسه‌ها"));
        cr.slotsBox = new LinearLayout(this);
        cr.slotsBox.setOrientation(LinearLayout.VERTICAL);
        card.addView(cr.slotsBox);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);

        Button addSlot = new Button(this);
        addSlot.setText("+ جلسه");
        addSlot.setOnClickListener(v -> addSlot(cr, null));
        actions.addView(addSlot);

        Button del = new Button(this);
        del.setText("حذف درس");
        del.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage("این درس و همهٔ جلسه‌هایش حذف شود؟")
                .setPositiveButton("حذف", (d, w) -> {
                    box.removeView(cr.view);
                    rows.remove(cr);
                })
                .setNegativeButton("بی‌خیال", null)
                .show());
        actions.addView(del);

        card.addView(actions);

        cr.view = card;
        rows.add(cr);
        box.addView(card);

        JSONArray slots = c == null ? null : c.optJSONArray("schedule");
        if (slots != null) {
            for (int i = 0; i < slots.length(); i++) addSlot(cr, slots.optJSONObject(i));
        }
        if (slots == null || slots.length() == 0) addSlot(cr, null);
    }

    private void addSlot(final CourseRow cr, JSONObject s) {
        final SlotRow sr = new SlotRow();

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        sr.day = new Spinner(this);
        ArrayAdapter<String> ad = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, DAY_FA);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sr.day.setAdapter(ad);
        int sel = 0;
        if (s != null) {
            int k = indexOfDay(s.optString("day", ""));
            if (k >= 0) sel = k;
        }
        sr.day.setSelection(sel);
        row.addView(sr.day);

        sr.start = timeButton(s == null ? "10:00" : norm(s.optString("start", "10:00")));
        sr.end = timeButton(s == null ? "12:00" : norm(s.optString("end", "12:00")));

        row.addView(label(" از "));
        row.addView(sr.start);
        row.addView(label(" تا "));
        row.addView(sr.end);

        Button x = new Button(this);
        x.setText("×");
        x.setOnClickListener(v -> {
            cr.slotsBox.removeView(sr.view);
            cr.slots.remove(sr);
        });
        row.addView(x);

        sr.view = row;
        cr.slots.add(sr);
        cr.slotsBox.addView(row);
    }

    private Button timeButton(String initial) {
        final Button b = new Button(this);
        b.setText(initial);
        b.setOnClickListener(v -> {
            int[] hm = parse(b.getText().toString());
            new TimePickerDialog(this,
                    (view, h, m) -> b.setText(String.format(Locale.US, "%02d:%02d", h, m)),
                    hm[0], hm[1], true).show();
        });
        return b;
    }

    // ------------------------------------------------------------------

    private void pickFromSite(final CourseRow cr) {
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        JSONArray arr;
        try {
            arr = new JSONArray(sp.getString(KEY_SITE_TITLES, "[]"));
        } catch (Throwable t) {
            arr = new JSONArray();
        }
        if (arr.length() == 0) {
            new AlertDialog.Builder(this)
                    .setTitle("فهرستی ذخیره نشده")
                    .setMessage("در صفحهٔ اصلی دکمهٔ «صفحهٔ درس‌ها» را بزنید تا فهرست باز شود، "
                            + "سپس همان دکمه را چند لحظه نگه دارید تا نام درس‌ها از سایت خوانده "
                            + "و ذخیره شود. بعد به این صفحه برگردید.")
                    .setPositiveButton("باشد", null)
                    .show();
            return;
        }
        final String[] items = new String[arr.length()];
        for (int i = 0; i < arr.length(); i++) items[i] = arr.optString(i, "");
        new AlertDialog.Builder(this)
                .setTitle("نام درس را انتخاب کنید")
                .setItems(items, (d, w) -> cr.title.setText(items[w]))
                .show();
    }

    // ------------------------------------------------------------------

    private void save() {
        try {
            JSONArray out = new JSONArray();

            for (CourseRow cr : rows) {
                String title = cr.title.getText().toString().trim();
                if (title.isEmpty()) {
                    toast("نام یکی از درس‌ها خالی است");
                    return;
                }
                if (cr.slots.isEmpty()) {
                    toast("درس «" + title + "» هیچ جلسه‌ای ندارد");
                    return;
                }

                JSONArray aliases = new JSONArray();
                aliases.put(title);
                for (String line : cr.aliases.getText().toString().split("\n")) {
                    String a = line.trim();
                    if (!a.isEmpty() && !a.equals(title)) aliases.put(a);
                }

                JSONArray slots = new JSONArray();
                for (SlotRow sr : cr.slots) {
                    String st = sr.start.getText().toString();
                    String en = sr.end.getText().toString();
                    int[] a = parse(st);
                    int[] b = parse(en);
                    if (b[0] * 60 + b[1] <= a[0] * 60 + a[1]) {
                        toast("در درس «" + title + "» ساعت پایان باید بعد از ساعت شروع باشد");
                        return;
                    }
                    JSONObject o = new JSONObject();
                    o.put("day", DAY_KEYS[sr.day.getSelectedItemPosition()]);
                    o.put("start", st);
                    o.put("end", en);
                    slots.put(o);
                }

                JSONObject c = new JSONObject();
                c.put("id", cr.id);
                c.put("title", title);
                c.put("aliases", aliases);
                c.put("schedule", slots);
                out.put(c);
            }

            final JSONArray finalOut = out;
            String clash = overlapWarning(out);
            if (clash != null) {
                new AlertDialog.Builder(this)
                        .setTitle("تداخل زمانی")
                        .setMessage(clash + "\n\nدو کلاس هم‌زمان قابل ضبط نیستند و فقط یکی "
                                + "ضبط می‌شود. باز هم ذخیره شود؟")
                        .setPositiveButton("ذخیره کن", (d, w) -> writeAndSchedule(finalOut))
                        .setNegativeButton("برمی‌گردم", null)
                        .show();
                return;
            }

            writeAndSchedule(out);
        } catch (Throwable t) {
            ErrorLog.get(this).log("editor", "save failed", t);
            toast("ذخیره نشد: " + t);
        }
    }

    /** Returns a description of the first overlapping pair, or null. */
    private String overlapWarning(JSONArray courses) {
        List<String[]> all = new ArrayList<>();
        for (int i = 0; i < courses.length(); i++) {
            JSONObject c = courses.optJSONObject(i);
            if (c == null) continue;
            JSONArray slots = c.optJSONArray("schedule");
            if (slots == null) continue;
            for (int j = 0; j < slots.length(); j++) {
                JSONObject s = slots.optJSONObject(j);
                if (s == null) continue;
                all.add(new String[]{c.optString("title"), s.optString("day"),
                        s.optString("start"), s.optString("end")});
            }
        }
        for (int i = 0; i < all.size(); i++) {
            for (int j = i + 1; j < all.size(); j++) {
                String[] x = all.get(i);
                String[] y = all.get(j);
                if (!x[1].equals(y[1])) continue;
                int xs = parse(x[2])[0] * 60 + parse(x[2])[1];
                int xe = parse(x[3])[0] * 60 + parse(x[3])[1];
                int ys = parse(y[2])[0] * 60 + parse(y[2])[1];
                int ye = parse(y[3])[0] * 60 + parse(y[3])[1];
                if (xs < ye && ys < xe) {
                    return faDay(x[1]) + "\n" + x[0] + "  " + x[2] + "-" + x[3]
                            + "\n" + y[0] + "  " + y[2] + "-" + y[3];
                }
            }
        }
        return null;
    }

    private void writeAndSchedule(JSONArray courses) {
        try {
            backup();

            JSONObject root = cfg.root;
            root.put("courses", courses);

            FileOutputStream fos = new FileOutputStream(cfg.externalFile);
            fos.write(root.toString(2).getBytes("UTF-8"));
            fos.close();

            AppConfig fresh = AppConfig.load(this);
            String summary = Scheduler.schedule(this, fresh);
            ErrorLog.get(this).log("editor", "schedule saved, " + courses.length() + " courses");

            setResult(RESULT_OK);
            new AlertDialog.Builder(this)
                    .setTitle("ذخیره شد")
                    .setMessage(summary)
                    .setCancelable(false)
                    .setPositiveButton("باشد", (d, w) -> finish())
                    .show();
        } catch (Throwable t) {
            ErrorLog.get(this).log("editor", "write failed", t);
            toast("نوشتن فایل تنظیمات ناموفق بود: " + t);
        }
    }

    /** One bad edit should never cost the whole configuration. */
    private void backup() {
        try {
            if (cfg.externalFile == null || !cfg.externalFile.exists()) return;
            File bak = new File(cfg.externalFile.getParentFile(), "config-backup.json");
            FileInputStream in = new FileInputStream(cfg.externalFile);
            FileOutputStream out = new FileOutputStream(bak);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            out.close();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------

    private TextView label(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(12f);
        return t;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private void toast(String t) {
        Toast.makeText(this, t, Toast.LENGTH_LONG).show();
    }

    private static String norm(String hhmm) {
        int[] p = parse(hhmm);
        return String.format(Locale.US, "%02d:%02d", p[0], p[1]);
    }

    private static int[] parse(String hhmm) {
        try {
            String[] p = hhmm.trim().split(":");
            int h = Integer.parseInt(p[0].trim());
            int m = Integer.parseInt(p[1].trim());
            if (h < 0 || h > 23 || m < 0 || m > 59) return new int[]{0, 0};
            return new int[]{h, m};
        } catch (Throwable t) {
            return new int[]{0, 0};
        }
    }

    private static int indexOfDay(String name) {
        String n = name == null ? "" : name.trim().toUpperCase(Locale.US);
        if (n.length() < 3) return -1;
        String p = n.substring(0, 3);
        for (int i = 0; i < DAY_KEYS.length; i++) {
            if (DAY_KEYS[i].startsWith(p)) return i;
        }
        return -1;
    }

    private static String faDay(String key) {
        int i = indexOfDay(key);
        return i < 0 ? key : DAY_FA[i];
    }
}
