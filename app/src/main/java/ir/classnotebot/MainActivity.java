package ir.classnotebot;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.net.http.SslError;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;

/**
 * Rahyab build.
 *
 * Same recorder as the normal app, with one difference: the route it takes
 * through the university site is no longer fixed in the source. تنظیمات
 * مسیریابی opens PathEditorActivity, where the addresses, the button texts and
 * the marks that identify a live room can be changed on the device. It installs
 * beside the normal app and keeps its own settings file.
 *
 * One hard-won detail: Adobe Connect refuses to run a live room for a mobile
 * user agent and shows "Use the mobile app to join a room" instead. Turning on
 * Chrome's Desktop site fixes it, so this WebView switches to a desktop user
 * agent for the Adobe Connect host only, and keeps the mobile one everywhere
 * else because the LMS renders better that way.
 *
 * Nothing on screen may ever block the run, so the page's own JavaScript
 * dialogs are answered here. Adobe Connect raises "Confirm Navigation" when a
 * room is left, and an unanswered prompt would freeze an unattended recording.
 *
 * Live and archived classes are two different jobs, and only the live one has a
 * timetable. A past session has to be chosen, there are usually several of
 * them, and catching up on a whole course means recording each one in turn. So
 * the archive button asks which course and which sessions, and then works
 * through the جلسات برگزار شده table row by row, producing one file per
 * session. The next row is only opened once the previous recording has closed,
 * because a single WebView cannot play two sessions at once.
 *
 * Recording always starts by itself, so the decision to keep it is made later:
 *   توقف و ذخیره        stop and keep the file
 *   توقف بدون ذخیره   stop and throw it away, I am attending myself
 *   ضبط از این لحظه    drop what exists and record from now on
 *   توقف اجرای خودکار  abort the navigation, leave the recording alone
 *
 * Back to back classes (14-16 then 16-18) are handled without leaving the room:
 * the alarm for the second slot closes the first file, keeps it, and opens a new
 * one, so each class still becomes its own recording.
 *
 * The saved login works like the browser's password manager: the first manual
 * sign in is captured and offered for saving, and from then on an expired
 * session is repaired without anyone being present. It is limited to the
 * university's own login host and gives up after a few failures, so a changed
 * password can never turn into a lockout loop.
 */
public class MainActivity extends Activity implements AutoRunner.Callback {

    public static final String ACTION_AUTORUN = "ir.classnotebot.AUTORUN";

    private static final int REQ_PROJECTION = 7001;
    private static final int REQ_PERMS = 7002;
    private static final int REQ_EDIT = 7003;

    /** Give up after this many automatic sign in attempts per app run. */
    private static final int MAX_LOGIN_TRIES = 3;

    /** Never retry a sign in faster than this. */
    private static final long LOGIN_COOLDOWN_MS = 20000;

    /** How often the batch asks whether the current session has finished. */
    private static final long BATCH_POLL_MS = 15000;

    /** Grace period before the batch starts watching a fresh recording. */
    private static final long BATCH_FIRST_POLL_MS = 45000;

    /** Collects the course titles the LMS page actually shows. */
    private static final String JS_COURSE_TITLES =
            "(function(){try{var out=[],seen={};"
            + "var as=document.querySelectorAll(\"a[href*='course/view.php']\");"
            + "for(var i=0;i<as.length;i++){"
            + "var t=(as[i].innerText||as[i].textContent||'').replace(/\\s+/g,' ').trim();"
            + "if(t.length>3&&!seen[t]){seen[t]=1;out.push(t);}}"
            + "return JSON.stringify(out);}catch(e){return '[]';}})()";

    /** Set while the activity is alive so an alarm can be handled in place. */
    private static MainActivity live;

    private WebView web;
    private TextView status;
    private AppConfig cfg;
    private ErrorLog log;
    private AutoRunner runner;

    private String uaMobile = "";
    private String uaDesktop = "";
    private JSONArray desktopHosts = new JSONArray();

    private String lastLoadedHost = "";

    /** Course whose room we are currently sitting in, if any. */
    private String currentCourseId = "";

    private int loginTries = 0;
    private long lastLoginAt = 0L;
    private boolean savePromptOpen = false;

    // Archive batch state.
    private final Handler batch = new Handler(Looper.getMainLooper());
    private boolean batchRunning;
    /** True when every remaining row should be recorded, not just one. */
    private boolean batchAll;
    private String batchCourseId = "";
    private String batchCourseTitle = "";
    /** 1-based row being recorded, or -1 for the last row in the table. */
    private int batchRow;
    /** Rows the page reported, 0 until the table has been read once. */
    private int batchRowCount;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);

        cfg = AppConfig.load(this);
        log = ErrorLog.get(this);
        log.header(this);

        web = findViewById(R.id.web);
        status = findViewById(R.id.txtStatus);

        // Keep the screen on so BlueStacks never idles out mid class.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        setupWebView();
        runner = new AutoRunner(web, cfg, log, this);
        wireButtons();
        requestRuntimePermissions();

        CaptureService.setStatusListener(text -> runOnUiThread(() -> status.setText(text)));

        if (!Diagnostics.playbackCaptureSupported()) {
            new AlertDialog.Builder(this)
                    .setTitle("این نسخهٔ Android مناسب نیست")
                    .setMessage(Diagnostics.report(this))
                    .setPositiveButton("متوجه شدم", null)
                    .show();
        }

        live = this;

        setStatus("رهیاب | Android API " + Build.VERSION.SDK_INT
                + " | ضبط داخلی: "
                + (Diagnostics.playbackCaptureSupported() ? "پشتیبانی می‌شود" : "پشتیبانی نمی‌شود")
                + (Credentials.has(this) ? " | رمز ذخیره شده" : ""));

        handleAutoIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleAutoIntent(intent);
    }

    @Override
    protected void onDestroy() {
        if (live == this) live = null;
        super.onDestroy();
    }

    /** Called by AlarmReceiver. Returns false when the app is not running. */
    public static boolean deliverAuto(Intent intent) {
        final MainActivity m = live;
        if (m == null) return false;
        m.runOnUiThread(() -> m.handleAutoIntent(intent));
        return true;
    }

    private void handleAutoIntent(Intent intent) {
        if (intent == null || !ACTION_AUTORUN.equals(intent.getAction())) return;

        String id = intent.getStringExtra(Scheduler.EXTRA_COURSE_ID);
        String title = intent.getStringExtra(Scheduler.EXTRA_COURSE_TITLE);
        long end = intent.getLongExtra(Scheduler.EXTRA_END_MILLIS, 0L);

        log.log("auto", "autorun requested for " + id);

        // A real class always wins over catching up on old sessions.
        if (batchRunning) {
            log.log("archive", "batch abandoned, a scheduled class is starting");
            stopBatch(false);
        }

        // A fresh class deserves a fresh budget of sign in attempts.
        loginTries = 0;

        if (!CaptureService.hasProjection()) {
            setStatus("وقت کلاس رسید ولی اجازهٔ ضبط فعال نیست — دکمهٔ فعال‌سازی ضبط را بزنید");
            log.log("auto", "no projection consent at class time");
        }

        // Two classes in a row for the same course, and we are still inside the
        // room: walking back through the LMS would only lose audio, so the file
        // is simply rolled over and the room is left untouched.
        String url = web.getUrl() == null ? "" : web.getUrl();
        boolean sameRoom = CaptureService.isRecording()
                && id != null && id.equals(currentCourseId)
                && url.contains(cfg.str("urls.adobeHost", "vc3.cfu.ac.ir"));

        if (sameRoom) {
            log.log("auto", "next slot of the same course, rolling the file over");
            startService(new Intent(this, CaptureService.class)
                    .setAction(CaptureService.ACTION_ROLL)
                    .putExtra(CaptureService.EXTRA_LABEL, title)
                    .putExtra(CaptureService.EXTRA_END_MILLIS, end));
            return;
        }

        // A different course, or we are no longer in a room: close the previous
        // file so it is not merged into the next class, then navigate again.
        if (CaptureService.isRecording()) {
            log.log("auto", "closing the previous recording before the new class");
            startService(new Intent(this, CaptureService.class)
                    .setAction(CaptureService.ACTION_STOP));
        }

        currentCourseId = id == null ? "" : id;
        runner.cancel();
        runner = new AutoRunner(web, cfg, log, this);
        runner.start(id, title, end, false);
    }

    // ------------------------------------------------------------------
    // AutoRunner callbacks
    // ------------------------------------------------------------------

    @Override
    public void onStatus(String text) {
        setStatus(batchRunning ? (batchPrefix() + text) : text);
    }

    @Override
    public void onLoadUrl(String url) {
        loadWithUa(url);
    }

    @Override
    public void onReadyToRecord(String label, long endMillis) {
        Intent i = new Intent(this, CaptureService.class)
                .setAction(CaptureService.ACTION_START)
                .putExtra(CaptureService.EXTRA_LABEL, label)
                .putExtra(CaptureService.EXTRA_END_MILLIS, endMillis);
        startService(i);
        if (batchRunning) watchBatchRecording();
    }

    @Override
    public void onFailed(String reason) {
        setStatus("اجرای خودکار متوقف شد — " + reason);
        log.log("auto", "failed: " + reason);
        // One unreachable session must not end the whole catch-up run.
        if (batchRunning) {
            log.log("archive", "skipping row " + batchRow + ": " + reason);
            batch.postDelayed(this::advanceBatch, 4000);
        }
    }

    /**
     * The page has told us how many past sessions exist.
     *
     * Only the site knows that number, so the queue is sized here rather than
     * guessed. A row asked for beyond the end of the table is clamped, which is
     * what happens when a course has fewer sessions than expected.
     */
    @Override
    public void onArchiveRows(int count) {
        if (count <= 0) return;
        batchRowCount = count;
        log.log("archive", "the table holds " + count + " sessions");
        if (batchRunning && batchAll) {
            setStatus("آرشیو " + batchCourseTitle + ": " + count
                    + " جلسه پیدا شد — از جلسهٔ " + batchRow + " شروع می‌شود");
        }
    }

    // ------------------------------------------------------------------
    // Archive batch
    // ------------------------------------------------------------------

    private String batchPrefix() {
        String which = batchRow < 0 ? "آخر" : String.valueOf(batchRow);
        return "[جلسه " + which
                + (batchRowCount > 0 && batchRow > 0 ? ("/" + batchRowCount) : "")
                + "] ";
    }

    /** Which course do the past sessions belong to? */
    private void archiveDialog() {
        final JSONArray courses = cfg.array("courses");
        if (courses.length() == 0) {
            setStatus("هیچ درسی تعریف نشده — دکمهٔ ویرایش درس‌ها را بزنید");
            return;
        }
        final String[] ids = new String[courses.length()];
        final String[] titles = new String[courses.length()];
        for (int i = 0; i < courses.length(); i++) {
            JSONObject c = courses.optJSONObject(i);
            ids[i] = c == null ? "" : c.optString("id");
            titles[i] = c == null ? "?" : c.optString("title");
        }
        new AlertDialog.Builder(this)
                .setTitle("آرشیو کدام درس؟")
                .setItems(titles, (d, which) -> archiveScopeDialog(ids[which], titles[which]))
                .setNegativeButton("بی‌خیال", null)
                .show();
    }

    /** All of them, only the newest, or one particular row? */
    private void archiveScopeDialog(final String id, final String title) {
        final String[] scopes = {
                "همهٔ جلسات — یکی یکی از اول",
                "فقط آخرین جلسه",
                "انتخاب شمارهٔ جلسه"
        };
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(scopes, (d, w) -> {
                    if (w == 0) startBatch(id, title, true, 1);
                    else if (w == 1) startBatch(id, title, false, -1);
                    else askRowNumber(id, title);
                })
                .setNegativeButton("بی‌خیال", null)
                .show();
    }

    private void askRowNumber(final String id, final String title) {
        final EditText box = new EditText(this);
        box.setInputType(InputType.TYPE_CLASS_NUMBER);
        box.setHint("شمارهٔ ردیف در جدول جلسات برگزار شده");
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage("ردیف ۱ بالاترین جلسهٔ جدول است. اگر جدول را ندیده‌اید، "
                        + "دکمهٔ «اجرای آرشیو» را نگه دارید تا فهرست ردیف‌ها نشان داده شود.")
                .setView(box)
                .setPositiveButton("شروع", (d, w) -> {
                    int n;
                    try {
                        n = Integer.parseInt(box.getText().toString().trim());
                    } catch (Throwable t) {
                        n = 1;
                    }
                    startBatch(id, title, false, Math.max(n, 1));
                })
                .setNegativeButton("بی‌خیال", null)
                .show();
    }

    private void startBatch(String id, String title, boolean all, int row) {
        stopBatch(false);
        batchRunning = true;
        batchAll = all;
        batchCourseId = id == null ? "" : id;
        batchCourseTitle = title == null ? "کلاس" : title;
        batchRow = row;
        batchRowCount = 0;
        loginTries = 0;
        currentCourseId = batchCourseId;
        log.log("archive", "batch start course=" + batchCourseId
                + " all=" + all + " row=" + row);
        runBatchRow();
    }

    private void runBatchRow() {
        if (!batchRunning) return;
        batch.removeCallbacksAndMessages(null);
        // The file name has to say which session it is, otherwise a course with
        // ten past sessions turns into ten files nobody can tell apart.
        String label = batchCourseTitle + "-جلسه" + (batchRow < 0 ? "آخر" : batchRow);
        runner.cancel();
        runner = new AutoRunner(web, cfg, log, this);
        runner.start(batchCourseId, label, 0L, true, batchRow);
    }

    /**
     * Waits for the running session to close before opening the next one.
     *
     * The recorder stops itself: either the length read off the player has been
     * reached, or the silence rule fires. Watching that instead of guessing a
     * duration is what keeps one file per session.
     */
    private void watchBatchRecording() {
        batch.removeCallbacksAndMessages(null);
        batch.postDelayed(new Runnable() {
            private int idle = 0;

            @Override
            public void run() {
                if (!batchRunning) return;
                if (CaptureService.isRecording()) {
                    idle = 0;
                    batch.postDelayed(this, BATCH_POLL_MS);
                    return;
                }
                // Two quiet checks in a row, so a momentary gap between
                // stopping and starting is not read as the end of a session.
                idle++;
                if (idle < 2) {
                    batch.postDelayed(this, BATCH_POLL_MS);
                    return;
                }
                advanceBatch();
            }
        }, BATCH_FIRST_POLL_MS);
    }

    private void advanceBatch() {
        if (!batchRunning) return;
        batch.removeCallbacksAndMessages(null);

        if (CaptureService.isRecording()) {
            startService(new Intent(this, CaptureService.class)
                    .setAction(CaptureService.ACTION_STOP));
        }

        boolean more = batchAll && batchRow > 0
                && (batchRowCount == 0 || batchRow < batchRowCount);
        if (!more) {
            log.log("archive", "batch finished after row " + batchRow);
            batchRunning = false;
            setStatus("ضبط جلسات آرشیو تمام شد — " + batchCourseTitle);
            return;
        }

        batchRow++;
        log.log("archive", "moving on to row " + batchRow);
        setStatus("جلسهٔ بعدی آرشیو: " + batchRow
                + (batchRowCount > 0 ? (" از " + batchRowCount) : ""));
        runBatchRow();
    }

    /** Ends the catch-up run. Any file being written is closed and kept. */
    private void stopBatch(boolean announce) {
        boolean was = batchRunning;
        batchRunning = false;
        batch.removeCallbacksAndMessages(null);
        if (was && announce) {
            log.log("archive", "batch cancelled by user at row " + batchRow);
            setStatus("ضبط پشت‌سرهم جلسات آرشیو لغو شد");
        }
    }

    // ------------------------------------------------------------------
    // WebView
    // ------------------------------------------------------------------

    private void setupWebView() {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setSupportMultipleWindows(false);

        uaMobile = cfg.str("userAgent", "");
        uaDesktop = cfg.str("desktopUserAgent", "");
        desktopHosts = cfg.array("desktopUaHosts");
        if (!uaMobile.isEmpty()) s.setUserAgentString(uaMobile);

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);

        WebView.setWebContentsDebuggingEnabled(true);

        // The bridge only accepts anything while the university login page is
        // open; see onCapturedCredentials.
        web.addJavascriptInterface(new AuthBridge(), "cnbAuth");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String url = r.getUrl() == null ? "" : r.getUrl().toString();
                String want = uaFor(url);
                String have = web.getSettings().getUserAgentString();
                if (!want.isEmpty() && !want.equals(have)) {
                    // Adobe Connect decides mobile vs desktop from this header,
                    // so the swap must happen before the request goes out.
                    web.getSettings().setUserAgentString(want);
                    log.log("ua", "switched for " + Uri.parse(url).getHost());
                    web.loadUrl(url);
                    return true;
                }
                return false;
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                CookieManager.getInstance().flush();
                lastLoadedHost = Uri.parse(url).getHost() == null ? "" : Uri.parse(url).getHost();
                log.log("nav", "loaded " + ErrorLog.safeUrl(url));
                if (isAuthHost(url)) {
                    web.evaluateJavascript(LoginJs.watchSubmit(),
                            r -> log.log("login", "capture hook " + r));
                }
                checkSession();
            }

            @Override
            public void onReceivedSslError(WebView v, SslErrorHandler handler, SslError error) {
                String host = error.getUrl() == null ? "?" : ErrorLog.safeUrl(error.getUrl());
                log.log("ssl", "SSL error " + error.getPrimaryError() + " on " + host);
                handler.cancel();
                setStatus("خطای گواهی SSL (کد " + error.getPrimaryError() + "). "
                        + "گواهی ریشهٔ دانشگاه را در BlueStacks نصب کنید.");
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(PermissionRequest request) {
                runOnUiThread(() -> request.grant(request.getResources()));
            }

            // A page dialog left on screen stops the automation dead, and there
            // is nobody there to tap it. Adobe Connect raises Confirm Navigation
            // whenever a room is left, so every prompt is accepted here.
            @Override
            public boolean onJsAlert(WebView v, String url, String message, JsResult result) {
                log.log("js/alert", message);
                result.confirm();
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView v, String url, String message, JsResult result) {
                log.log("js/confirm", message);
                result.confirm();
                return true;
            }

            @Override
            public boolean onJsBeforeUnload(WebView v, String url, String message, JsResult result) {
                log.log("js/leave", "leaving the page");
                result.confirm();
                return true;
            }

            @Override
            public boolean onConsoleMessage(android.webkit.ConsoleMessage cm) {
                Log.d("ClassNoteBot-JS", cm.message());
                return true;
            }
        });
    }

    /** Desktop user agent for the Adobe Connect host, mobile everywhere else. */
    private String uaFor(String url) {
        String host = Uri.parse(url).getHost();
        if (host == null) return uaMobile;
        for (int i = 0; i < desktopHosts.length(); i++) {
            String h = desktopHosts.optString(i, "");
            if (!h.isEmpty() && host.contains(h)) {
                return uaDesktop.isEmpty() ? uaMobile : uaDesktop;
            }
        }
        return uaMobile;
    }

    /** loadUrl does not pass through shouldOverrideUrlLoading, so set UA here. */
    private void loadWithUa(String url) {
        String want = uaFor(url);
        if (!want.isEmpty() && !want.equals(web.getSettings().getUserAgentString())) {
            web.getSettings().setUserAgentString(want);
        }
        web.loadUrl(url);
    }

    // ------------------------------------------------------------------
    // Saved login
    // ------------------------------------------------------------------

    /** True only for the university's own sign in hosts. */
    private boolean isAuthHost(String url) {
        String host = Uri.parse(url == null ? "" : url).getHost();
        if (host == null) return false;
        String auth = cfg.str("urls.authHost", "auth.cfu.ac.ir");
        String sso = Uri.parse(cfg.str("urls.sso", "https://sso.cfu.ac.ir/")).getHost();
        return (!auth.isEmpty() && host.contains(auth))
                || (sso != null && !sso.isEmpty() && host.contains(sso));
    }

    /** Receives what was typed into the login form. */
    private class AuthBridge {
        @JavascriptInterface
        public void captured(final String user, final String pass) {
            runOnUiThread(() -> onCapturedCredentials(user, pass));
        }
    }

    private void onCapturedCredentials(String user, String pass) {
        if (pass == null || pass.isEmpty()) return;

        // Any page could call into the bridge, so the offer is only made while
        // the real login page is the one on screen.
        if (!isAuthHost(web.getUrl())) {
            log.log("login", "ignored a capture from an unexpected host");
            return;
        }
        if (savePromptOpen) return;

        final String u = user == null ? "" : user;
        if (pass.equals(Credentials.pass(this)) && u.equals(Credentials.user(this))) return;

        savePromptOpen = true;
        boolean replacing = Credentials.has(this);
        new AlertDialog.Builder(this)
                .setTitle(replacing ? "رمز تازه جایگزین شود؟" : "نام کاربری و رمز ذخیره شود؟")
                .setMessage("نام کاربری: " + (u.isEmpty() ? "—" : u)
                        + "\n\nرمز فقط روی همین دستگاه و به‌صورت رمزنگاری‌شده نگه داشته می‌شود، "
                        + "در گزارش خطا نوشته نمی‌شود و جایی ارسال نمی‌شود.\n\n"
                        + "بعد از این، هر وقت نشست منقضی شود برنامه خودش وارد می‌شود.")
                .setPositiveButton("ذخیره کن", (d, w) -> {
                    Credentials.save(this, u, pass);
                    Credentials.setAutoLogin(this, true);
                    setStatus("رمز ذخیره شد — از این پس ورود خودکار انجام می‌شود");
                })
                .setNegativeButton("نه", null)
                .setOnDismissListener(d -> savePromptOpen = false)
                .show();
    }

    /** Fills the saved login into the form on screen and submits it. */
    private void autoLogin() {
        loginTries++;
        lastLoginAt = System.currentTimeMillis();
        setStatus("صفحهٔ ورود باز شد — ورود خودکار با رمز ذخیره‌شده (تلاش " + loginTries + ")");
        log.log("login", "auto sign in attempt " + loginTries);
        // Only the outcome word is logged, never the values themselves.
        web.evaluateJavascript(LoginJs.fillAndSubmit(Credentials.user(this), Credentials.pass(this)),
                r -> log.log("login", "fill result " + r));
    }

    private void credentialsDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = (int) (12 * getResources().getDisplayMetrics().density);
        box.setPadding(p, p, p, p);

        final EditText user = new EditText(this);
        user.setHint("نام کاربری");
        user.setSingleLine(true);
        user.setText(Credentials.user(this));
        box.addView(user);

        final EditText pass = new EditText(this);
        pass.setHint("رمز عبور");
        pass.setSingleLine(true);
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        pass.setText(Credentials.pass(this));
        box.addView(pass);

        final CheckBox show = new CheckBox(this);
        show.setText("نمایش رمز");
        show.setOnCheckedChangeListener((v, on) -> pass.setInputType(on
                ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                : (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD)));
        box.addView(show);

        final CheckBox auto = new CheckBox(this);
        auto.setText("ورود خودکار هنگام منقضی شدن نشست");
        auto.setChecked(Credentials.autoLogin(this));
        box.addView(auto);

        TextView note = new TextView(this);
        note.setTextSize(11f);
        note.setText(Credentials.has(this)
                ? (Credentials.encrypted(this)
                    ? "وضعیت: ذخیره‌شده و رمزنگاری‌شده با کلید امن اندروید"
                    : "وضعیت: ذخیره‌شده، ولی این دستگاه کلید امن ندارد و فقط کدگذاری شده است")
                : "وضعیت: چیزی ذخیره نشده");
        box.addView(note);

        new AlertDialog.Builder(this)
                .setTitle("رمز ذخیره‌شده")
                .setView(box)
                .setPositiveButton("ذخیره", (d, w) -> {
                    Credentials.save(this, user.getText().toString().trim(),
                            pass.getText().toString());
                    Credentials.setAutoLogin(this, auto.isChecked());
                    loginTries = 0;
                    setStatus("رمز ذخیره شد");
                })
                .setNeutralButton("حذف", (d, w) -> {
                    Credentials.clear(this);
                    setStatus("رمز ذخیره‌شده پاک شد");
                })
                .setNegativeButton("بی‌خیال", null)
                .show();
    }

    // ------------------------------------------------------------------
    // Buttons
    // ------------------------------------------------------------------

    private void wireButtons() {
        Button btnSchedule = findViewById(R.id.btnSchedule);
        Button btnEditSchedule = findViewById(R.id.btnEditSchedule);
        Button btnPaths = findViewById(R.id.btnPaths);
        Button btnAutoNow = findViewById(R.id.btnAutoNow);
        Button btnAutoArchive = findViewById(R.id.btnAutoArchive);
        Button btnCancelAuto = findViewById(R.id.btnCancelAuto);
        Button btnLogin = findViewById(R.id.btnLogin);
        Button btnCreds = findViewById(R.id.btnCreds);
        Button btnCourses = findViewById(R.id.btnCourses);
        Button btnDiag = findViewById(R.id.btnDiag);
        Button btnGrant = findViewById(R.id.btnGrant);
        Button btnStart = findViewById(R.id.btnStart);
        Button btnRestart = findViewById(R.id.btnRestart);
        Button btnStop = findViewById(R.id.btnStop);
        Button btnStopDrop = findViewById(R.id.btnStopDrop);
        Button btnFiles = findViewById(R.id.btnFiles);
        Button btnLog = findViewById(R.id.btnLog);

        btnSchedule.setOnClickListener(v -> {
            String summary = Scheduler.schedule(this, cfg);
            new AlertDialog.Builder(this)
                    .setTitle("برنامهٔ هفتگی فعال شد")
                    .setMessage(summary
                            + "\nبرنامه باید باز بماند و اجازهٔ ضبط فعال باشد.")
                    .setPositiveButton("باشد", null)
                    .show();
            setStatus("برنامهٔ هفتگی فعال است");
        });

        // Add, rename or retime courses without touching config.json by hand.
        btnEditSchedule.setOnClickListener(v ->
                startActivityForResult(new Intent(this, ScheduleEditorActivity.class), REQ_EDIT));

        // The route through the site: addresses, button texts, room markers.
        // Shares REQ_EDIT so the config and the runner are rebuilt on return.
        btnPaths.setOnClickListener(v ->
                startActivityForResult(new Intent(this, PathEditorActivity.class), REQ_EDIT));

        btnAutoNow.setOnClickListener(v -> startAuto(false));

        // Past sessions are chosen, never guessed: which course, and which of
        // its recordings.
        btnAutoArchive.setOnClickListener(v -> archiveDialog());

        // Panic button: stop the navigation, leave any recording alone.
        btnCancelAuto.setOnClickListener(v -> {
            boolean was = runner.isRunning() || batchRunning;
            stopBatch(false);
            runner.cancel();
            setStatus(was
                    ? "اجرای خودکار متوقف شد — ضبط دست نخورد"
                    : "اجرای خودکاری در جریان نبود");
        });

        btnLogin.setOnClickListener(v -> {
            loginTries = 0;
            loadWithUa(cfg.str("urls.sso", "https://sso.cfu.ac.ir/servicedesk"));
        });

        btnCreds.setOnClickListener(v -> credentialsDialog());

        // Long-press: sign in right now with the saved login.
        btnCreds.setOnLongClickListener(v -> {
            if (!Credentials.has(this)) {
                Toast.makeText(this, "رمزی ذخیره نشده", Toast.LENGTH_SHORT).show();
                return true;
            }
            loginTries = 0;
            autoLogin();
            return true;
        });

        btnCourses.setOnClickListener(v ->
                loadWithUa(cfg.str("urls.lms", "https://lms3.cfu.ac.ir/my/courses.php")));

        btnDiag.setOnClickListener(v -> showDiagnostics());

        btnGrant.setOnClickListener(v -> requestProjection());

        btnStart.setOnClickListener(v -> {
            web.evaluateJavascript(Automation.forcePlay(), r -> log.log("media", "forcePlay -> " + r));
            Intent i = new Intent(this, CaptureService.class)
                    .setAction(CaptureService.ACTION_START)
                    .putExtra(CaptureService.EXTRA_LABEL, "دستی");
            startService(i);
        });

        // I sat down late and only want the class from this minute onwards.
        btnRestart.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("ضبط از این لحظه")
                .setMessage("آنچه تا الآن ضبط شده حذف می‌شود و یک فایل تازه از همین لحظه شروع می‌شود.")
                .setPositiveButton("انجام بده", (d, w) -> {
                    web.evaluateJavascript(Automation.forcePlay(),
                            r -> log.log("media", "forcePlay -> " + r));
                    startService(new Intent(this, CaptureService.class)
                            .setAction(CaptureService.ACTION_RESTART));
                })
                .setNegativeButton("بی‌خیال", null)
                .show());

        btnStop.setOnClickListener(v -> {
            stopBatch(true);
            runner.cancel();
            startService(new Intent(this, CaptureService.class)
                    .setAction(CaptureService.ACTION_STOP));
        });

        // I am attending this class myself, so the file is not wanted at all.
        btnStopDrop.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("توقف بدون ذخیره")
                .setMessage("ضبط جاری متوقف و فایل آن حذف می‌شود. این کار قابل بازگرداندن نیست.")
                .setPositiveButton("حذف کن", (d, w) -> {
                    stopBatch(true);
                    runner.cancel();
                    startService(new Intent(this, CaptureService.class)
                            .setAction(CaptureService.ACTION_STOP_DISCARD));
                })
                .setNegativeButton("بی‌خیال", null)
                .show());

        btnFiles.setOnClickListener(v -> showFiles());

        btnLog.setOnClickListener(v -> shareLog());

        // Long-press the diagnostics button to dump what the automation can see
        // on the current page. This is the fastest way to fix a failed match.
        btnDiag.setOnLongClickListener(v -> {
            probeCurrentPage();
            return true;
        });

        // Long-press the archive button to list the archive rows and every
        // control inside them, without clicking anything.
        btnAutoArchive.setOnLongClickListener(v -> {
            probeArchiveTable();
            return true;
        });

        // Long-press the LMS button to memorise the exact course titles the site
        // prints, so the editor can offer them instead of relying on my typing.
        btnCourses.setOnLongClickListener(v -> {
            scrapeCourseTitles();
            return true;
        });
    }

    /** Runs the whole navigation now, using the class that is in progress. */
    private void startAuto(boolean archiveMode) {
        Object[] slot = Scheduler.currentSlot(cfg);
        boolean scheduled = slot != null;
        if (slot == null) slot = Scheduler.firstCourse(cfg, 120);
        if (slot == null) {
            setStatus("هیچ درسی تعریف نشده — دکمهٔ ویرایش درس‌ها را بزنید");
            return;
        }
        if (!scheduled) {
            setStatus("الآن کلاسی در برنامه نیست — اولین درس امتحان می‌شود");
        }
        stopBatch(false);
        loginTries = 0;
        currentCourseId = (String) slot[0];
        runner.cancel();
        runner = new AutoRunner(web, cfg, log, this);
        runner.start((String) slot[0], (String) slot[1], (Long) slot[2], archiveMode);
    }

    // ------------------------------------------------------------------
    // Course titles
    // ------------------------------------------------------------------

    /**
     * Reads the course names off the LMS page and stores them, so the editor can
     * offer the exact strings the site uses. Typing them by hand is what breaks
     * matching: the site writes Arabic yeh and kaf plus a group suffix.
     */
    private void scrapeCourseTitles() {
        web.evaluateJavascript(JS_COURSE_TITLES, raw -> {
            String r = unwrap(raw);
            String message;
            int n = 0;
            try {
                JSONArray arr = new JSONArray(r);
                n = arr.length();
                getSharedPreferences(ScheduleEditorActivity.PREFS, MODE_PRIVATE)
                        .edit()
                        .putString(ScheduleEditorActivity.KEY_SITE_TITLES, arr.toString())
                        .apply();
                if (n == 0) {
                    message = "در این صفحه نام درسی پیدا نشد. اول دکمهٔ «صفحهٔ درس‌ها» را بزنید.";
                } else {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < n; i++) {
                        sb.append("• ").append(arr.optString(i, "")).append('\n');
                    }
                    sb.append("\nاین نام‌ها ذخیره شد. در «ویرایش درس‌ها» می‌توانید از فهرست انتخابشان کنید.");
                    message = sb.toString();
                }
            } catch (Throwable t) {
                message = "خواندن فهرست ناموفق بود:\n" + r;
            }
            log.log("courses", "scraped " + n + " titles");
            showCopyable("نام درس‌ها از سایت", message);
        });
    }

    // ------------------------------------------------------------------
    // MediaProjection
    // ------------------------------------------------------------------

    private void requestProjection() {
        if (!Diagnostics.playbackCaptureSupported()) {
            showCopyable("پشتیبانی نمی‌شود", Diagnostics.report(this));
            return;
        }
        MediaProjectionManager mgr =
                (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mgr.createScreenCaptureIntent(), REQ_PROJECTION);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);

        if (req == REQ_EDIT) {
            // An editor rewrote config.json, so everything derived from it has
            // to be rebuilt or the automation would keep using the old values.
            cfg = AppConfig.load(this);
            uaMobile = cfg.str("userAgent", uaMobile);
            uaDesktop = cfg.str("desktopUserAgent", uaDesktop);
            desktopHosts = cfg.array("desktopUaHosts");
            if (!uaMobile.isEmpty()) web.getSettings().setUserAgentString(uaFor(
                    web.getUrl() == null ? "" : web.getUrl()));
            stopBatch(false);
            runner.cancel();
            runner = new AutoRunner(web, cfg, log, this);
            if (res == RESULT_OK) setStatus("تنظیمات به‌روز شد و دوباره خوانده شد");
            return;
        }

        if (req == REQ_PROJECTION) {
            if (res == RESULT_OK && data != null) {
                Intent i = new Intent(this, CaptureService.class)
                        .setAction(CaptureService.ACTION_INIT)
                        .putExtra(CaptureService.EXTRA_RESULT_CODE, res)
                        .putExtra(CaptureService.EXTRA_RESULT_DATA, data);
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
                else startService(i);
                setStatus("اجازهٔ ضبط گرفته شد. تا زمانی که برنامه باز بماند، دیگر پرسیده نمی‌شود.");
            } else {
                setStatus("اجازهٔ ضبط رد شد");
                log.log("projection", "user denied capture consent");
            }
        }
    }

    private void requestRuntimePermissions() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{
                        Manifest.permission.POST_NOTIFICATIONS,
                        Manifest.permission.RECORD_AUDIO}, REQ_PERMS);
                return;
            }
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_PERMS);
        }
    }

    // ------------------------------------------------------------------
    // Probes
    // ------------------------------------------------------------------

    private void checkSession() {
        web.evaluateJavascript(Automation.probeSession(), raw -> {
            String r = unwrap(raw);
            log.log("session", "probe " + r);
            // Only a real password field means the session is gone. Being on the
            // SSO host is normal, because the portal itself lives there.
            boolean expired = r.contains("\"loginForm\":true");
            if (!expired) {
                loginTries = 0;
                return;
            }

            boolean canRetry = System.currentTimeMillis() - lastLoginAt > LOGIN_COOLDOWN_MS;
            if (Credentials.has(this) && Credentials.autoLogin(this)
                    && loginTries < MAX_LOGIN_TRIES && canRetry) {
                autoLogin();
            } else if (Credentials.has(this) && loginTries >= MAX_LOGIN_TRIES) {
                // Hammering a wrong password is how accounts get locked.
                setStatus("ورود خودکار چند بار ناموفق بود — احتمالاً رمز عوض شده، دستی وارد شوید");
                log.log("login", "giving up after " + loginTries + " attempts");
            } else if (!Credentials.has(this)) {
                setStatus("نشست ورود معتبر نیست — یک‌بار دستی وارد شوید تا رمز ذخیره شود");
            }
        });
    }

    private void probeCurrentPage() {
        JSONArray clickable = cfg.array("selectors.clickable");
        JSONArray forbidden = cfg.array("selectors.forbiddenTexts");
        web.evaluateJavascript(Automation.probeMedia(), media -> {
            String m = unwrap(media);
            log.log("probe/media", m);
            web.evaluateJavascript(
                    Automation.clickByText(clickable, new JSONArray(), forbidden),
                    seen -> {
                        String s = unwrap(seen);
                        log.log("probe/labels", s);
                        showCopyable("آنچه روی صفحه دیده می‌شود",
                                "URL:\n" + (web.getUrl() == null ? "—" : web.getUrl())
                                + "\n\nUA:\n" + web.getSettings().getUserAgentString()
                                + "\n\nMEDIA:\n" + m + "\n\nLABELS:\n" + s);
                    });
        });
    }

    /** Shows the archive rows the automation can see, and their controls. */
    private void probeArchiveTable() {
        web.evaluateJavascript(ArchiveJs.probeArchive(), raw -> {
            String r = unwrap(raw);
            log.log("probe/archive", r);
            showCopyable("جدول جلسات برگزار شده",
                    "URL:\n" + (web.getUrl() == null ? "—" : web.getUrl()) + "\n\n" + r);
        });
    }

    private void showDiagnostics() {
        String extra = "\n\nنسخه: رهیاب"
                + "\nفایل تنظیمات:\n" + cfg.externalFile
                + "\n\nوضعیت سرویس: "
                + (CaptureService.hasProjection() ? "اجازهٔ ضبط فعال" : "اجازهٔ ضبط ندارد")
                + "\nضبط در جریان: " + (CaptureService.isRecording() ? "بله" : "خیر")
                + "\nاجرای خودکار: " + (runner.isRunning() ? "در جریان" : "متوقف")
                + "\nضبط پشت‌سرهم آرشیو: "
                + (batchRunning
                    ? (batchCourseTitle + " — جلسهٔ " + batchRow
                        + (batchRowCount > 0 ? (" از " + batchRowCount) : ""))
                    : "خیر")
                + "\nدرس جاری: " + (currentCourseId.isEmpty() ? "—" : currentCourseId)
                + "\nتعداد درس‌ها: " + cfg.array("courses").length()
                + "\nرمز ذخیره‌شده: "
                + (Credentials.has(this)
                    ? (Credentials.encrypted(this) ? "بله (رمزنگاری‌شده)" : "بله (بدون کلید امن)")
                    : "خیر")
                + "\nآدرس صفحهٔ جاری:\n" + (web.getUrl() == null ? "—" : web.getUrl())
                + "\n\nUser-Agent جاری:\n" + web.getSettings().getUserAgentString();
        showCopyable("تشخیص محیط", Diagnostics.report(this) + extra);
    }

    private void showFiles() {
        File dir = new File(getExternalFilesDir(android.os.Environment.DIRECTORY_MUSIC),
                "ClassNoteBot");
        StringBuilder sb = new StringBuilder(dir.getAbsolutePath()).append("\n\n");
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) {
            sb.append("(هنوز فایلی ضبط نشده)");
        } else {
            for (File f : files) {
                sb.append(f.getName()).append("  —  ")
                  .append(f.length() / 1024).append(" KB\n");
            }
        }
        sb.append("\nنسخهٔ قابل‌دسترس در Media Manager:\n")
          .append(cfg.str("recording.outputFolder", "Music/ClassNoteBot"));
        showCopyable("فایل‌های ضبط‌شده", sb.toString());
    }

    /**
     * Shows a report that can be taken out of the app.
     *
     * Reading a long diagnostic dump off a BlueStacks screen and retyping it is
     * miserable, so every report offers a copy action instead.
     */
    private void showCopyable(String title, final String text) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(text)
                .setPositiveButton("باشد", null)
                .setNeutralButton("کپی", (d, w) -> {
                    try {
                        ClipboardManager cb =
                                (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        cb.setPrimaryClip(ClipData.newPlainText("ClassNoteBot", text));
                        Toast.makeText(this, "کپی شد", Toast.LENGTH_SHORT).show();
                    } catch (Throwable t) {
                        Toast.makeText(this, "کپی نشد: " + t, Toast.LENGTH_LONG).show();
                    }
                })
                .show();
    }

    private void shareLog() {
        File f = log.getFile();
        if (!f.exists()) {
            Toast.makeText(this, "گزارشی ثبت نشده", Toast.LENGTH_SHORT).show();
            return;
        }
        StringBuilder tail = new StringBuilder();
        try {
            java.util.List<String> lines = new java.util.ArrayList<>();
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(f), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                lines.add(line);
                if (lines.size() > 400) lines.remove(0);
            }
            br.close();
            for (String l : lines) tail.append(l).append('\n');
        } catch (Throwable t) {
            tail.append("could not read log: ").append(t);
        }

        final String text = tail.toString();
        new AlertDialog.Builder(this)
                .setTitle("گزارش خطا")
                .setMessage("۴۰۰ خط آخر آماده است.")
                .setPositiveButton("اشتراک", (d, w) -> {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("text/plain");
                    send.putExtra(Intent.EXTRA_SUBJECT, "Rahyab log");
                    send.putExtra(Intent.EXTRA_TEXT, text);
                    startActivity(Intent.createChooser(send, "اشتراک گزارش"));
                })
                .setNeutralButton("کپی", (d, w) -> {
                    try {
                        ClipboardManager cb =
                                (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        cb.setPrimaryClip(ClipData.newPlainText("Rahyab log", text));
                        Toast.makeText(this, "کپی شد", Toast.LENGTH_SHORT).show();
                    } catch (Throwable t) {
                        Toast.makeText(this, "کپی نشد: " + t, Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("بی‌خیال", null)
                .show();
    }

    // ------------------------------------------------------------------

    private void setStatus(String t) {
        runOnUiThread(() -> status.setText(t));
    }

    /** evaluateJavascript returns a JSON-quoted string; unwrap it for logging. */
    private String unwrap(String raw) {
        if (raw == null) return "null";
        String s = raw;
        if (s.startsWith("\"") && s.endsWith("\"") && s.length() >= 2) {
            s = s.substring(1, s.length() - 1);
        }
        return s.replace("\\\"", "\"").replace("\\\\", "\\").replace("\\n", " ");
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }
}
