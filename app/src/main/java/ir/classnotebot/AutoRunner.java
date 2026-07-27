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
 *                -> [live] sit in the room until the professor starts it
 *                -> [archive] play icon of one جلسات برگزار شده row
 *                -> force media play -> tell the caller to start recording
 *
 * Three real-site facts shaped this:
 *
 *  1. A live room only opens after the professor starts it by hand. Until then
 *     the room shows a waiting screen and there is no audio at all, so the
 *     runner stays in the room, re-checks, reloads now and then, and only asks
 *     for recording once the waiting screen is gone.
 *  2. The archive table is printed on the same page as ورود به کلاس, its
 *     heading is not a link, and its play control is an icon with no text, so
 *     archive rows are clicked by position (ArchiveJs).
 *  3. An archive answers "Not Authorized" unless ورود به کلاس was clicked
 *     first, which is exactly the order used here.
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
    private boolean done = true;
    private boolean rowClickFailed;
    private String label = "";
    private long endMillis;
    private JSONArray aliases = new JSONArray();
    private int step;
    private int tries;

    private long waitStartedMs;
    private long lastReloadMs;

    public AutoRunner(WebView web, AppConfig cfg, ErrorLog log, Callback cb) {
        this.web = web;
        this.cfg = cfg;
        this.log = log;
        this.cb = cb;
    }

    public boolean isRunning() {
        return !cancelled && !done;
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
        this.done = false;
        this.rowClickFailed = false;
        this.step = 0;
        this.tries = 0;
        this.waitStartedMs = 0;
        this.lastReloadMs = 0;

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
                click(cfg.array("selectors.joinTexts"), "ورود به کلاس", true);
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
            case 5:
                // Live class: the room is open but the professor may not have
                // pressed start yet.
                waitForHost();
                break;
            default:
                ready();
                break;
        }
    }

    // ------------------------------------------------------------------
    // Waiting for the professor to start the class
    // ------------------------------------------------------------------

    /**
     * Stays in the room while it still shows the waiting screen. Recording only
     * starts once the class is really running, so a class that begins half an
     * hour late is still captured from its first minute.
     *
     * The Adobe Connect HTML client draws most of the room into a canvas, so a
     * running class can legitimately contain almost no readable text. Treating
     * "no text" as "still waiting" would therefore hang the whole run until the
     * timeout and never record anything. A page is only considered blank when
     * it has no text and no canvas and no media element either.
     */
    private void waitForHost() {
        final long maxWaitMs = cfg.integer("waitRoom.maxWaitMinutes", 45) * 60000L;
        final long pollMs = cfg.integer("waitRoom.pollSeconds", 20) * 1000L;
        final long reloadMs = cfg.integer("waitRoom.reloadEverySeconds", 120) * 1000L;
        final String adobeHost = cfg.str("urls.adobeHost", "vc3.cfu.ac.ir");

        long now = System.currentTimeMillis();
        if (waitStartedMs == 0) {
            waitStartedMs = now;
            lastReloadMs = now;
            log.log("auto/room", "entered room, watching for class start");
        }

        final long waited = now - waitStartedMs;

        if (waited >= maxWaitMs) {
            log.log("auto/room", "host never started the class within " + maxWaitMs + "ms");
            cancelled = true;
            done = true;
            cb.onFailed("استاد تا "
                    + (maxWaitMs / 60000L) + " دقیقه کلاس را شروع نکرد");
            return;
        }

        // A dropped session or a Not Authorized page throws us out of the room.
        String current = web.getUrl() == null ? "" : web.getUrl();
        if (!current.isEmpty() && !current.contains(adobeHost)) {
            log.log("auto/room", "no longer in the room, clicking ورود به کلاس again");
            cb.onStatus("از اتاق خارج شدیم — دوباره ورود به کلاس");
            step = 2;
            tries = 0;
            h.postDelayed(this::runStep, RETRY_DELAY);
            return;
        }

        web.evaluateJavascript(RoomWatch.probeRoom(cfg.array("waitRoom.texts")), raw -> {
            if (cancelled) return;
            // evaluateJavascript may hand back escaped or plain JSON, so both
            // spellings are checked for every flag.
            String r = raw == null ? "" : raw;
            boolean waiting = has(r, "waiting", "true");
            boolean noText = has(r, "len", "0");
            boolean noCanvas = has(r, "canvas", "0");
            boolean noMedia = has(r, "media", "0");
            boolean blank = noText && noCanvas && noMedia;

            long mins = (System.currentTimeMillis() - waitStartedMs) / 60000L;

            if (!waiting && !blank) {
                log.log("auto/room", "class is live after " + mins + " min: " + r);
                step = 6;
                h.post(this::runStep);
                return;
            }

            cb.onStatus("در اتاق کلاس هستیم — استاد هنوز کلاس را شروع نکرده ("
                    + mins + " دقیقه انتظار)");

            long since = System.currentTimeMillis() - lastReloadMs;
            if (since >= reloadMs) {
                // Some waiting screens never refresh themselves.
                lastReloadMs = System.currentTimeMillis();
                log.log("auto/room", "reloading the waiting room");
                web.reload();
                h.postDelayed(this::runStep, Math.max(pollMs, 8000));
            } else {
                h.postDelayed(this::runStep, pollMs);
            }
        });
    }

    /** True when the JSON result contains key:value, escaped or not. */
    private static boolean has(String json, String key, String value) {
        return json.contains("\"" + key + "\":" + value)
                || json.contains(key + "\\\":" + value);
    }

    // ------------------------------------------------------------------

    /** Clicks the play icon of one archive row, chosen by position. */
    private void clickArchiveRow() {
        int rowIndex = cfg.integer("archive.rowIndex", -1);
        cb.onStatus("اجرای خودکار: باز کردن جلسهٔ آرشیوی‌شده… (تلاش "
                + (tries + 1) + ")");

        web.evaluateJavascript(ArchiveJs.clickArchiveRow(rowIndex), raw -> {
            if (cancelled) return;
            String r = raw == null ? "" : raw;
            boolean ok = has(r, "ok", "true");
            log.log("auto/archive-row", (ok ? "clicked " : "failed ") + r);

            if (ok) {
                step = 6;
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
            boolean ok = has(r, "ok", "true");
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
                done = true;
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

    /** The class is really running: unmute anything playable and record. */
    private void ready() {
        if (cancelled) return;
        step = 7;
        web.evaluateJavascript(Automation.forcePlay(), r -> log.log("auto", "forcePlay -> " + r));
        h.postDelayed(() -> {
            if (cancelled) return;
            done = true;
            cb.onStatus("کلاس در جریان است — شروع ضبط");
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
