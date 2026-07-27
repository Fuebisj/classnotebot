package ir.classnotebot;

import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Walks the LMS with no human help:
 *
 *   courses page -> course -> کلاس مجازی -> ورود به کلاس
 *                -> [archive mode] play icon of one جلسات برگزار شده row
 *                -> force media play -> tell the caller to start recording
 *
 * Observed on the real site: the archive table is already printed on the same
 * page as ورود به کلاس, its heading is not a link, and the play control is an
 * icon with no text. So in archive mode the runner clicks a table row by
 * position (ArchiveJs) and only falls back to text matching if that fails.
 * The site warns that an archive answers "Not Authorized" unless ورود به کلاس
 * was clicked first, which is exactly the order used here.
 *
 * Every step retries, can be cancelled at any moment, and a failed step logs
 * the labels it actually saw so a wrong text can be fixed in config.json.
 */
public class AutoRunner {

    public interface Callback {
        void onStatus(String text);
        void onLoadUrl(String url);
        void onReadyToRecord(String label, long endMillis);
        void onFailed(String reason);
    }

    private static final int MAX_TRIES = 12;
    private static final int ROW_TRIES = 6;
    private static final long RETRY_DELAY = 2500;
    private static final long STEP_DELAY = 3500;
    private static final long FIRST_LOAD_DELAY = 7000;

    private final WebView web;
    private final AppConfig cfg;
    private final ErrorLog log;
    private final Callback cb;
    private final Handler h = new Handler(Looper.getMainLooper());

    private boolean archiveMode;
    private boolean cancelled = true;
    private boolean rowClickFailed;
    private String label = "";
    private long endMillis;
    private JSONArray aliases = new JSONArray();
    private int step;
    private int tries;

    public AutoRunner(WebView web, AppConfig cfg, ErrorLog log, Callback cb) {
        this.web = web;
        this.cfg = cfg;
        this.log = log;
        this.cb = cb;
    }

    public boolean isRunning() {
        return !cancelled && step >= 0 && step < 6;
    }

    /** Stops the automation immediately. Recording, if any, is untouched. */
    public void cancel() {
        boolean was = isRunning();
        cancelled = true;
        h.removeCallbacksAndMessages(null);
        if (was) {
            log.log("auto", "cancelled by user at step " + step);
            cb.onStatus("اجرای خودکار متوقف شد");
        }
    }

    public void start(String courseId, String courseTitle, long endMillis, boolean archiveMode) {
        cancel();
        this.archiveMode = archiveMode;
        this.endMillis = endMillis;
        this.label = courseTitle == null ? "کلاس" : courseTitle;
        this.aliases = aliasesOf(courseId, courseTitle);
        this.cancelled = false;
        this.rowClickFailed = false;
        this.step = 0;
        this.tries = 0;

        log.log("auto", "start course=" + courseId + " archive=" + archiveMode);
        cb.onStatus("اجرای خودکار: باز کردن صفحهٔ درس‌ها");
        cb.onLoadUrl(cfg.str("urls.lms", "https://lms3.cfu.ac.ir/my/courses.php"));
        h.postDelayed(this::runStep, FIRST_LOAD_DELAY);
    }

    private void runStep() {
        if (cancelled) return;
        switch (step) {
            case 0:
                click(aliases, "انتخاب درس", true);
                break;
            case 1:
                click(cfg.array("selectors.virtualClassTexts"), "کلاس مجازی", true);
                break;
            case 2:
                // The site itself says to click this once before opening an
                // archive, otherwise the archive replies Not Authorized.
                click(cfg.array("selectors.joinTexts"), "ورود به کلاس", !archiveMode);
                break;
            case 3:
                if (!archiveMode) {
                    step = 5;
                    h.post(this::runStep);
                } else if (rowClickFailed) {
                    // Last resort: a textual play link.
                    click(cfg.array("selectors.playTexts"), "پخش آرشیو", true);
                } else {
                    clickArchiveRow();
                }
                break;
            default:
                finish();
                break;
        }
    }

    /** Clicks the play icon of one archive row, chosen by position. */
    private void clickArchiveRow() {
        int rowIndex = cfg.integer("archive.rowIndex", -1);
        cb.onStatus("اجرای خودکار: باز کردن جلسهٔ آرشیوی‌شده… (تلاش "
                + (tries + 1) + ")");

        web.evaluateJavascript(ArchiveJs.clickArchiveRow(rowIndex), raw -> {
            if (cancelled) return;
            String r = raw == null ? "" : raw;
            boolean ok = r.contains("ok\\\":true") || r.contains("\"ok\":true");
            log.log("auto/archive-row", (ok ? "clicked " : "failed ") + r);

            if (ok) {
                step = 4;
                tries = 0;
                h.postDelayed(this::runStep, STEP_DELAY);
                return;
            }

            tries++;
            if (tries < ROW_TRIES) {
                h.postDelayed(this::runStep, RETRY_DELAY);
            } else {
                rowClickFailed = true;
                tries = 0;
                log.log("auto/archive-row", "giving up on the table, trying play texts");
                h.postDelayed(this::runStep, RETRY_DELAY);
            }
        });
    }

    private void click(JSONArray wanted, final String what, final boolean required) {
        cb.onStatus("اجرای خودکار: " + what + "… (تلاش " + (tries + 1) + ")");
        String js = Automation.clickByText(
                cfg.array("selectors.clickable"), wanted, cfg.array("selectors.forbiddenTexts"));

        web.evaluateJavascript(js, raw -> {
            if (cancelled) return;
            String r = raw == null ? "" : raw;
            boolean ok = r.contains("\\\"ok\\\":true") || r.contains("\"ok\":true");
            log.log("auto/" + what, ok ? "clicked" : "not found (try " + (tries + 1) + ")");

            if (ok) {
                step++;
                tries = 0;
                h.postDelayed(this::runStep, STEP_DELAY);
                return;
            }

            tries++;
            if (tries < MAX_TRIES) {
                h.postDelayed(this::runStep, RETRY_DELAY);
            } else if (required) {
                log.log("auto/" + what, "labels seen: " + r);
                cancelled = true;
                cb.onFailed("پیدا نشد: " + what
                        + " — متن دکمه را در config.json اصلاح کنید");
            } else {
                log.log("auto/" + what, "optional step skipped");
                step++;
                tries = 0;
                h.postDelayed(this::runStep, STEP_DELAY);
            }
        });
    }

    private void finish() {
        if (cancelled) return;
        step = 6;
        web.evaluateJavascript(Automation.forcePlay(), r -> log.log("auto", "forcePlay -> " + r));
        h.postDelayed(() -> {
            if (cancelled) return;
            cb.onStatus("اجرای خودکار: ورود انجام شد — شروع ضبط");
            cb.onReadyToRecord(label, endMillis);
        }, 4000);
    }

    private JSONArray aliasesOf(String courseId, String courseTitle) {
        JSONArray courses = cfg.array("courses");
        for (int i = 0; i < courses.length(); i++) {
            JSONObject c = courses.optJSONObject(i);
            if (c == null) continue;
            if (courseId != null && courseId.equals(c.optString("id"))) {
                JSONArray a = c.optJSONArray("aliases");
                if (a != null && a.length() > 0) return a;
                JSONArray one = new JSONArray();
                one.put(c.optString("title"));
                return one;
            }
        }
        JSONArray fallback = new JSONArray();
        if (courseTitle != null) fallback.put(courseTitle);
        return fallback;
    }
}
