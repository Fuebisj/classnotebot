package ir.classnotebot;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Walks the LMS with no human help:
 *
 *   courses page -> course -> کلاس مجازی -> ورود به کلاس
 *                -> [live] sit in the room until the professor starts it
 *                -> [archive] come back, count the جلسات برگزار شده rows,
 *                   open the requested one, press its play button
 *                -> tell the caller to start recording
 *
 * Real-site facts that shaped this:
 *
 *  1. A live room only opens after the professor starts it by hand. Until then
 *     the room shows a waiting screen and there is no audio at all, so the
 *     runner stays in the room, re-checks, and only asks for recording once the
 *     class is really running.
 *  2. An archive answers "Not Authorized" unless ورود به کلاس was clicked
 *     first, which the site itself says on the page.
 *  3. But that click leaves the LMS and lands in the live room, and the archive
 *     table only exists back on the course activity page. So in archive mode
 *     the runner remembers that page, clicks ورود به کلاس for the authorisation
 *     it buys, and then deliberately navigates back before touching the table.
 *  4. The archive table's heading is not a link and its play control is an icon
 *     with no text, so archive rows are clicked by position (ArchiveJs).
 *  5. An archive opens paused behind a Play Recording overlay. Recording at
 *     that moment produces a silent file, so the player is started and watched
 *     before recording is asked for.
 *  6. That overlay ignores scripted clicks and the keyboard alike: the grey
 *     triangle in the middle has to be physically pressed. So the runner sends
 *     the WebView genuine touch events, aimed at where the script reports the
 *     button to be.
 *  7. The archive player has no video element and never reports whether it is
 *     playing. The overlay is the only honest signal: while it is there the
 *     session is paused, and the instant it disappears the session is running.
 *     That moment is when recording starts, and it is also when touching must
 *     stop, since pressing play again would pause the session.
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
        /** How many rows the جلسات برگزار شده table turned out to have. */
        void onArchiveRows(int count);
    }

    /** Passed as the row number to mean "whatever config.json says". */
    public static final int ROW_FROM_CONFIG = Integer.MIN_VALUE;

    private static final int MAX_TRIES = 12;
    private static final int ROW_TRIES = 6;
    private static final long RETRY_DELAY = 2500;
    private static final long STEP_DELAY = 3500;
    private static final long FIRST_LOAD_DELAY = 7000;

    /** Time given to the course page to come back before reading its table. */
    private static final long RETURN_DELAY = 8000;

    /** How many times the archive player is looked at before giving up. */
    private static final int PLAY_TRIES = 8;
    private static final long PLAY_DELAY = 4000;

    /** Added to a session's known length so its last words are not clipped. */
    private static final long PLAY_TAIL_MS = 90000;

    /** Below this, the script is only guessing where the play button is. */
    private static final int TRUSTED_SCORE = 5;

    /**
     * Where to press when the script cannot say where the button is. The player
     * fills the page and its round play button sits in the middle, a little
     * above centre once the control bar is taken into account.
     */
    private static final float[][] BLIND_SPOTS = {
            {0.50f, 0.45f},
            {0.50f, 0.50f},
            {0.50f, 0.40f},
            {0.50f, 0.55f}
    };

    /**
     * Furniture that only exists inside a meeting that has actually started.
     * Used when config.json does not list its own, which is the normal case on
     * a device whose config file was written before this check existed.
     */
    private static final String[] DEFAULT_ROOM_TEXTS = {
            "Nothing is being shared",
            "Please wait for the presenter",
            "ATTENDEES", "Attendees",
            "Participants", "Presenters", "Hosts",
            "Start Sharing", "Share My Screen",
            "No video feed available",
            "Type here", "Everyone",
            "joined meeting",
            "حاضرین", "شرکت‌کنندگان", "میزبان", "گفتگو"
    };

    /**
     * If the room stays unreadable for this long, record anyway. A silent file
     * that gets discarded costs nothing; a missed lecture cannot be recovered.
     */
    private static final long ASSUME_LIVE_AFTER_MS = 4 * 60000L;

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

    /** The course activity page that carries the archive table. */
    private String activityUrl = "";
    private boolean returnedForArchive;
    private boolean rowsReported;

    /** 1-based archive row, -1 for the last one, ROW_FROM_CONFIG for config. */
    private int archiveRow = ROW_FROM_CONFIG;
    private int playTries;
    private int taps;

    /** True once the Play Recording overlay has been seen at least once. */
    private boolean sawOverlay;

    /** Length of the chosen archive session, read from the table, in seconds. */
    private int sessionSeconds;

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
        start(courseId, courseTitle, endMillis, archiveMode, ROW_FROM_CONFIG);
    }

    /**
     * @param rowIndex which archive row to open: 1-based, -1 for the last one,
     *                 ROW_FROM_CONFIG to obey archive.rowIndex in config.json.
     */
    public void start(String courseId, String courseTitle, long endMillis,
                      boolean archiveMode, int rowIndex) {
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
        this.activityUrl = "";
        this.returnedForArchive = false;
        this.rowsReported = false;
        this.archiveRow = rowIndex;
        this.playTries = 0;
        this.taps = 0;
        this.sawOverlay = false;
        this.sessionSeconds = 0;

        log.log("auto", "start course=" + courseId + " archive=" + archiveMode
                + " row=" + (rowIndex == ROW_FROM_CONFIG ? "config" : rowIndex));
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
                // This is the page that holds the archive table, so remember it
                // now: clicking ورود به کلاس is about to navigate away from it.
                rememberActivityPage();
                // The site itself says to click this once before opening an
                // archive, otherwise the archive replies Not Authorized.
                click(cfg.array("selectors.joinTexts"), "ورود به کلاس", true);
                break;
            case 3:
                if (!archiveMode) {
                    step = 5;
                    h.post(this::runStep);
                } else if (!returnedForArchive) {
                    returnToActivityPage();
                } else if (!rowsReported) {
                    countArchiveRows();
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
            case 6:
                // Archive: the player is on screen but paused.
                archivePlay();
                break;
            default:
                ready();
                break;
        }
    }

    // ------------------------------------------------------------------
    // Archive
    // ------------------------------------------------------------------

    private void rememberActivityPage() {
        String u = web.getUrl() == null ? "" : web.getUrl();
        String marker = cfg.str("urls.adobeActivityContains", "/mod/adobeconnect/view.php");
        if (!u.isEmpty() && u.contains(marker)) {
            activityUrl = u;
            log.log("auto/archive", "remembered the activity page for the archive table");
        }
    }

    /**
     * Goes back to the course activity page after ورود به کلاس.
     *
     * Clicking ورود به کلاس is only there to satisfy the site's own rule that an
     * archive opened without it answers Not Authorized. The click itself lands
     * in the live meeting, which is not what the archive button was asked for,
     * so the runner walks straight back out to the page that lists جلسات برگزار
     * شده.
     */
    private void returnToActivityPage() {
        returnedForArchive = true;
        if (activityUrl.isEmpty()) {
            log.log("auto/archive", "no activity page remembered, reading the table in place");
            h.post(this::runStep);
            return;
        }
        log.log("auto/archive", "leaving the live room and returning for the archive table");
        cb.onStatus("اجرای آرشیو: بازگشت به صفحهٔ جلسات برگزار شده");
        cb.onLoadUrl(activityUrl);
        h.postDelayed(this::runStep, RETURN_DELAY);
    }

    /**
     * Counts the archive rows, and notes how long the chosen one lasts.
     *
     * Recording every past session one after another only works if somebody
     * knows how many there are, and only the page knows that. The length matters
     * just as much: the player hides it, but the table prints it, and without it
     * a finished session would only be noticed after five minutes of silence.
     */
    private void countArchiveRows() {
        cb.onStatus("اجرای آرشیو: خواندن فهرست جلسات برگزار شده");
        web.evaluateJavascript(ArchiveJs.probeArchive(), raw -> {
            if (cancelled) return;
            rowsReported = true;
            String r = raw == null ? "" : raw;
            int count = intOf(r, "rowCount");
            log.log("auto/archive", "table rows = " + count);
            if (count > 0) cb.onArchiveRows(count);

            sessionSeconds = durationOf(r, wantedRow());
            if (sessionSeconds > 0) {
                log.log("auto/archive", "the table says this session lasts "
                        + (sessionSeconds / 60) + " min");
            }
            h.postDelayed(this::runStep, RETRY_DELAY);
        });
    }

    /** The row this run is after: explicit, or whatever config.json asks for. */
    private int wantedRow() {
        return (archiveRow == ROW_FROM_CONFIG)
                ? cfg.integer("archive.rowIndex", -1)
                : archiveRow;
    }

    /** Clicks the play icon of one archive row, chosen by position. */
    private void clickArchiveRow() {
        int rowIndex = wantedRow();
        cb.onStatus("اجرای خودکار: باز کردن جلسهٔ "
                + (rowIndex < 0 ? "آخر" : ("شمارهٔ " + rowIndex))
                + "… (تلاش " + (tries + 1) + ")");

        web.evaluateJavascript(ArchiveJs.clickArchiveRow(rowIndex), raw -> {
            if (cancelled) return;
            String r = raw == null ? "" : raw;
            boolean ok = has(r, "ok", "true");
            log.log("auto/archive-row", (ok ? "clicked " : "failed ") + r);

            if (ok) {
                step = 6;
                tries = 0;
                playTries = 0;
                taps = 0;
                sawOverlay = false;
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

    /**
     * Presses play on the archive player and waits until it is really running.
     *
     * The grey triangle under "Play Recording" is the only way to start the
     * session: the overlay refuses scripted events and the player has no
     * keyboard shortcut. So the script gets one polite attempt, and every
     * remaining attempt is a real touch delivered to the WebView, aimed at the
     * spot the script reports the button to be.
     *
     * Knowing when to stop matters as much as pressing. This player exposes no
     * media element and never says whether it is playing, so the overlay is the
     * signal: once it has been seen and is then gone, the session is running.
     * At that instant touching must stop, because another press would pause it,
     * and recording should begin immediately, otherwise the opening minute of
     * the lecture is lost while the runner keeps checking.
     *
     * A candidate the script does not really trust is never pressed on the
     * reported spot: that is how five touches once landed on the chat tab.
     */
    private void archivePlay() {
        // Only the very first attempt bothers with scripted events. They have
        // never once worked on this player, and a scripted click landing after
        // a successful touch would pause the session again.
        boolean pressNow = (playTries == 0);
        cb.onStatus(playTries == 0
                ? "آرشیو باز شد — زدن دکمهٔ پخش"
                : ("در انتظار شروع پخش آرشیو… (" + (playTries + 1) + ")"));

        web.evaluateJavascript(ArchivePlayJs.startPlayback(pressNow), raw -> {
            if (cancelled) return;
            String r = raw == null ? "" : raw;
            log.log("auto/archive-play", "try " + (playTries + 1) + " -> " + r);

            boolean playing = has(r, "playing", "true");
            boolean overlay = has(r, "dlg", "true");
            int cur = intOf(r, "cur");
            int dur = intOf(r, "dur");

            if (overlay) sawOverlay = true;

            // A player that does report itself is believed at once.
            if (playing || cur > 0) {
                if (dur > 0) sessionSeconds = dur;
                startedPlaying("player reports playback");
                return;
            }

            // The overlay was there and now it is not: the session started.
            if (sawOverlay && !overlay) {
                startedPlaying("the Play Recording overlay is gone");
                return;
            }

            playTries++;

            if (playTries < PLAY_TRIES) {
                cb.onStatus("دکمهٔ پخش با لمس واقعی زده می‌شود… (" + playTries + ")");
                int bs = intOf(r, "bs");
                if (bs >= TRUSTED_SCORE) {
                    tapPlayButton(intOf(r, "bx"), intOf(r, "by"),
                            intOf(r, "pw"), intOf(r, "ph"));
                } else {
                    // Whatever the script found is not a play control, so press
                    // where the button usually sits instead of trusting it.
                    tapPlayButton(-1, -1, 0, 0);
                }
                h.postDelayed(this::runStep, PLAY_DELAY);
            } else {
                // Nothing readable ever appeared. Recording a file that later
                // gets discarded for silence is cheaper than skipping a session.
                log.log("auto/archive-play", "player state unreadable, recording anyway");
                cb.onStatus("وضعیت پخش خوانده نشد — ضبط به هر حال شروع می‌شود");
                step = 7;
                h.post(this::ready);
            }
        });
    }

    /**
     * The archive is running: fix the end time and start recording at once.
     *
     * The length comes from the archive table rather than the player, which
     * never reveals it. With it the recording closes itself right after the
     * session ends and the next one can begin; without it the only way out is
     * five minutes of silence.
     */
    private void startedPlaying(String why) {
        if (sessionSeconds > 0) {
            endMillis = System.currentTimeMillis() + sessionSeconds * 1000L + PLAY_TAIL_MS;
            cb.onStatus("پخش آرشیو شروع شد — طول جلسه "
                    + (sessionSeconds / 60) + " دقیقه");
        }
        log.log("auto/archive-play", why + ", recording now (length "
                + (sessionSeconds > 0 ? (sessionSeconds + "s") : "unknown") + ")");
        step = 7;
        h.post(this::ready);
    }

    /**
     * Presses the play button by handing the WebView a real touch.
     *
     * A scripted event carries a flag saying it was made by a script, and this
     * player ignores anything with that flag. A MotionEvent does not: it enters
     * the same pipeline as a finger on the glass, so it reaches a control drawn
     * on a canvas or living in a frame this code cannot read.
     *
     * Two details decide whether it works at all. The event must claim to come
     * from a touchscreen, otherwise it can be discarded as coming from nowhere.
     * And it must land on the button: the script reports the button's centre in
     * page pixels, which is rescaled here onto the view. When the script has
     * nothing trustworthy to offer, successive attempts walk through a few
     * likely spots instead of pressing the same wrong place again.
     *
     * @param bx button centre X in CSS pixels, or -1 when unknown
     * @param by button centre Y in CSS pixels, or -1 when unknown
     * @param pw page viewport width in CSS pixels
     * @param ph page viewport height in CSS pixels
     */
    private void tapPlayButton(int bx, int by, int pw, int ph) {
        try {
            final int w = web.getWidth();
            final int hgt = web.getHeight();
            if (w <= 0 || hgt <= 0) {
                log.log("auto/tap", "WebView has no size yet, tap skipped");
                return;
            }

            float x, y;
            String aim;
            if (bx >= 0 && by >= 0 && pw > 0 && ph > 0) {
                // Page pixels and view pixels differ by the page scale, so the
                // point is mapped proportionally instead of assuming they match.
                x = (bx * (float) w) / pw;
                y = (by * (float) hgt) / ph;
                aim = "reported";
            } else {
                float[] spot = BLIND_SPOTS[taps % BLIND_SPOTS.length];
                x = w * spot[0];
                y = hgt * spot[1];
                aim = "blind";
            }

            // A point outside the view would be thrown away silently.
            if (x < 1) x = 1;
            if (y < 1) y = 1;
            if (x > w - 1) x = w - 1;
            if (y > hgt - 1) y = hgt - 1;

            final float fx = x;
            final float fy = y;
            final long down = SystemClock.uptimeMillis();

            MotionEvent e1 = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, fx, fy, 0);
            e1.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            web.dispatchTouchEvent(e1);
            e1.recycle();

            // A press that is over instantly can be read as a stray tap, so the
            // finger stays down about as long as a human one would.
            h.postDelayed(() -> {
                try {
                    long up = SystemClock.uptimeMillis();
                    MotionEvent e2 = MotionEvent.obtain(down, up, MotionEvent.ACTION_UP, fx, fy, 0);
                    e2.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                    web.dispatchTouchEvent(e2);
                    e2.recycle();
                } catch (Throwable t) {
                    log.log("auto/tap", "release failed", t);
                }
            }, 120);

            taps++;
            log.log("auto/tap", "real touch #" + taps + " (" + aim + ") at "
                    + (int) fx + "," + (int) fy + " of " + w + "x" + hgt
                    + "  page=" + bx + "," + by + " of " + pw + "x" + ph);
        } catch (Throwable t) {
            log.log("auto/tap", "touch failed", t);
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
     * What a real started class looks like decided the logic here. The room is
     * drawn inside frames and its audio comes over WebRTC, so the top document
     * can hold no text, no canvas and no playing media element while seventeen
     * people are in the meeting and the professor is speaking. Reading that as
     * "still waiting" is exactly the bug that let a live class go unrecorded.
     *
     * So the class counts as started when the room's own furniture is visible
     * anywhere in any frame, and that beats the waiting text if both appear.
     * When the page stays unreadable, recording begins anyway after a few
     * minutes rather than waiting out the timeout with nothing to show.
     *
     * The room is never reloaded once we are inside it. Adobe Connect answers a
     * reload with a "Confirm Navigation" prompt that stops everything until
     * someone taps it, which defeats the whole point of running unattended, and
     * a reload can drop us out of the meeting.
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

        web.evaluateJavascript(
                RoomWatch.probeRoom(cfg.array("waitRoom.texts"), roomTexts()), raw -> {
            if (cancelled) return;
            // evaluateJavascript may hand back escaped or plain JSON, so both
            // spellings are checked for every flag.
            String r = raw == null ? "" : raw;
            boolean waiting = has(r, "waiting", "true");
            boolean inRoom = has(r, "inRoom", "true");
            boolean playing = !has(r, "playing", "0");
            boolean noText = has(r, "len", "0");
            boolean noCanvas = has(r, "canvas", "0");
            boolean noMedia = has(r, "media", "0");
            boolean blank = noText && noCanvas && noMedia;

            long mins = (System.currentTimeMillis() - waitStartedMs) / 60000L;

            // The attendee list, the chat box and the sharing placeholder only
            // exist in a meeting that is already running, so they settle it.
            if (inRoom || playing) {
                log.log("auto/room", "class is live after " + mins + " min: " + r);
                step = 6;
                h.post(this::ready);
                return;
            }

            // No waiting screen and something readable on the page: also live.
            if (!waiting && !blank) {
                log.log("auto/room", "no waiting screen after " + mins + " min: " + r);
                step = 7;
                h.post(this::ready);
                return;
            }

            // Unreadable page for several minutes. Recording a silent file that
            // later gets discarded is far cheaper than missing the lecture.
            if (!waiting && waited >= ASSUME_LIVE_AFTER_MS) {
                log.log("auto/room", "room unreadable for " + mins
                        + " min, recording anyway: " + r);
                cb.onStatus("وضعیت اتاق خوانده نشد — برای احتیاط ضبط شروع می‌شود");
                step = 7;
                h.post(this::ready);
                return;
            }

            cb.onStatus(waiting
                    ? ("در اتاق کلاس هستیم — استاد هنوز کلاس را شروع نکرده ("
                        + mins + " دقیقه انتظار)")
                    : ("در اتاق کلاس هستیم — صفحه هنوز خوانده نمی‌شود ("
                        + mins + " دقیقه)"));

            long since = System.currentTimeMillis() - lastReloadMs;
            // Only a confirmed waiting screen is worth reloading; reloading a
            // room we are sitting in raises a Confirm Navigation prompt that
            // would block everything until someone taps it.
            if (waiting && since >= reloadMs) {
                lastReloadMs = System.currentTimeMillis();
                log.log("auto/room", "reloading the waiting room");
                web.reload();
                h.postDelayed(this::runStep, Math.max(pollMs, 8000));
            } else {
                h.postDelayed(this::runStep, pollMs);
            }
        });
    }

    /** Room markers from config.json, falling back to the built-in list. */
    private JSONArray roomTexts() {
        JSONArray a = cfg.array("waitRoom.roomTexts");
        if (a != null && a.length() > 0) return a;
        JSONArray out = new JSONArray();
        for (String s : DEFAULT_ROOM_TEXTS) out.put(s);
        return out;
    }

    /** True when the JSON result contains key:value, escaped or not. */
    private static boolean has(String json, String key, String value) {
        return json.contains("\"" + key + "\":" + value)
                || json.contains(key + "\\\":" + value);
    }

    /**
     * Reads a whole number out of a JSON result.
     *
     * evaluateJavascript hands the string back either plain or with every quote
     * escaped, so the pattern tolerates both spellings.
     */
    private static int intOf(String json, String key) {
        try {
            Matcher m = Pattern.compile("\\\\?\"" + key + "\\\\?\"\\s*:\\s*(-?\\d+)")
                    .matcher(json);
            if (m.find()) return Integer.parseInt(m.group(1));
        } catch (Throwable ignored) {
        }
        return -1;
    }

    /**
     * Pulls one archive row's length, in seconds, out of a probe result.
     *
     * The row text carries a start date, an end time and a length, and only the
     * length is written as hours:minutes:seconds, so the longest hh:mm:ss in the
     * row is the one wanted. A row still in progress has no length at all, which
     * simply yields zero.
     *
     * @param row the 1-based row, or -1 for the last one
     * @return the length in seconds, or 0 when the table does not say
     */
    private static int durationOf(String json, int row) {
        try {
            Matcher rows = Pattern.compile("\\\\?\"row\\\\?\"\\s*:\\s*(\\d+)").matcher(json);
            ArrayList<Integer> starts = new ArrayList<>();
            ArrayList<Integer> numbers = new ArrayList<>();
            while (rows.find()) {
                starts.add(rows.start());
                numbers.add(Integer.parseInt(rows.group(1)));
            }
            if (starts.isEmpty()) return 0;

            int idx = -1;
            if (row < 0) {
                idx = starts.size() - 1;
            } else {
                for (int i = 0; i < numbers.size(); i++) {
                    if (numbers.get(i) == row) {
                        idx = i;
                        break;
                    }
                }
            }
            if (idx < 0) return 0;

            int from = starts.get(idx);
            int to = (idx + 1 < starts.size()) ? starts.get(idx + 1) : json.length();
            Matcher t = Pattern.compile("(\\d{1,2}):(\\d{2}):(\\d{2})")
                    .matcher(json.substring(from, to));

            int best = 0;
            while (t.find()) {
                int secs = Integer.parseInt(t.group(1)) * 3600
                        + Integer.parseInt(t.group(2)) * 60
                        + Integer.parseInt(t.group(3));
                if (secs > best) best = secs;
            }
            // A wildly long reading is a misparse, not a lecture.
            return best > 6 * 3600 ? 0 : best;
        } catch (Throwable ignored) {
        }
        return 0;
    }

    // ------------------------------------------------------------------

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

    /**
     * The class is really running: unmute anything playable and record.
     *
     * An archive is already playing by the time this is reached and every second
     * spent here is a second of the session that never reaches the file, so the
     * pause before recording is kept short. A live class can afford the longer
     * settle, since it has usually only just been opened by the professor.
     */
    private void ready() {
        if (cancelled) return;
        step = 7;
        web.evaluateJavascript(Automation.forcePlay(), r -> log.log("auto", "forcePlay -> " + r));
        h.postDelayed(() -> {
            if (cancelled) return;
            done = true;
            cb.onStatus(archiveMode
                    ? "پخش آرشیو در جریان است — شروع ضبط"
                    : "کلاس در جریان است — شروع ضبط");
            cb.onReadyToRecord(label, endMillis);
        }, archiveMode ? 1200 : 4000);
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
