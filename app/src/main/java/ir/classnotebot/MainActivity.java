package ir.classnotebot;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.ViewGroup;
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
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;

/**
 * Main UI.
 *
 * Critical BlueStacks fact from crash logs:
 *   MissingWebViewPackageException: Failed to load WebView provider: No WebView installed
 *
 * If WebView sits in XML, setContentView crashes before any UI is shown.
 * WebView is therefore created in code inside webHost. If the system provider
 * is missing, the toolbar still opens and the user sees a clear repair message.
 */
public class MainActivity extends Activity implements AutoRunner.Callback {

    public static final String ACTION_AUTORUN = "ir.classnotebot.AUTORUN";

    private static final int REQ_PROJECTION = 7001;
    private static final int REQ_PERMS = 7002;
    private static final int REQ_EDIT = 7003;

    private static final int MAX_LOGIN_TRIES = 3;
    private static final long LOGIN_COOLDOWN_MS = 20000;
    private static final long BATCH_POLL_MS = 15000;
    private static final long BATCH_FIRST_POLL_MS = 45000;

    /** Length of a manual session when the schedule cannot say anything. */
    private static final int MANUAL_FALLBACK_MINUTES = 120;

    private static final String JS_COURSE_TITLES =
            "(function(){try{var out=[],seen={};"
            + "var as=document.querySelectorAll(\"a[href*='course/view.php']\");"
            + "for(var i=0;i<as.length;i++){"
            + "var t=(as[i].innerText||as[i].textContent||'').replace(/\\s+/g,' ').trim();"
            + "if(t.length>3&&!seen[t]){seen[t]=1;out.push(t);}}"
            + "return JSON.stringify(out);}catch(e){return '[]';}})()";

    private static MainActivity live;

    private FrameLayout webHost;
    private WebView web;
    private TextView status;
    private AppConfig cfg;
    private ErrorLog log;
    private AutoRunner runner;
    private String webViewError;

    private String uaMobile = "";
    private String uaDesktop = "";
    private JSONArray desktopHosts = new JSONArray();

    private String lastLoadedHost = "";
    private String currentCourseId = "";

    private int loginTries = 0;
    private long lastLoginAt = 0L;
    private boolean savePromptOpen = false;

    private final Handler batch = new Handler(Looper.getMainLooper());
    private boolean batchRunning;
    private boolean batchAll;
    private String batchCourseId = "";
    private String batchCourseTitle = "";
    private int batchRow;
    private int batchRowCount;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            // Layout has NO WebView tag. Missing system WebView used to crash here.
            setContentView(R.layout.activity_main);
            status = findViewById(R.id.txtStatus);
            webHost = findViewById(R.id.webHost);

            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

            cfg = AppConfig.load(this);
            log = ErrorLog.get(this);
            log.header(this);
            log.log("ui", "onCreate begin");
            setStatus("در حال باز شدن…");

            if (!createWebViewSafely()) {
                // App still opens so the user can read the repair steps.
                showWebViewMissingUi();
            } else {
                try {
                    setupWebView();
                    runner = new AutoRunner(web, cfg, log, this);
                } catch (Throwable t) {
                    log.log("ui", "WebView setup failed", t);
                    webViewError = String.valueOf(t);
                    showWebViewMissingUi();
                }
            }

            try {
                wireButtons();
            } catch (Throwable t) {
                log.log("ui", "wireButtons failed", t);
            }

            requestRuntimePermissions();

            CaptureService.setStatusListener(text -> runOnUiThread(() -> {
                if (status != null) status.setText(text);
            }));

            live = this;

            if (web == null) {
                setStatus("Android System WebView نصب/فعال نیست — برنامه باز شد ولی صفحه وب ندارد");
            } else {
                String crash = readCrashFile();
                if (crash != null && !crash.isEmpty()) {
                    setStatus("آخرین کرش ذخیره شد — دکمه گزارش خطا را بزنید");
                } else {
                    setStatus("آماده | v" + appVersion() + " | API " + Build.VERSION.SDK_INT
                            + " | ضبط: "
                            + (Diagnostics.playbackCaptureSupported() ? "بله" : "خیر")
                            + (Credentials.has(this) ? " | رمز" : ""));
                }
                handleAutoIntent(getIntent());
            }
            log.log("ui", "onCreate ok web=" + (web != null));
        } catch (Throwable t) {
            try {
                if (log != null) log.log("ui", "onCreate fatal", t);
            } catch (Throwable ignored) {
            }
            try {
                Toast.makeText(this, "خطا در باز شدن: " + t.getMessage(), Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
            }
        }
    }

    /** Real version name from the manifest, so the UI can never drift. */
    private String appVersion() {
        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return v == null ? "?" : v;
        } catch (Throwable t) {
            return "?";
        }
    }

    /**
     * Builds the WebView in code. Returns false when the system provider is
     * missing (the exact BlueStacks failure from the crash log).
     */
    private boolean createWebViewSafely() {
        try {
            web = new WebView(getApplicationContext());
            web.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            if (webHost != null) {
                webHost.removeAllViews();
                webHost.addView(web);
            }
            log.log("ui", "WebView created");
            return true;
        } catch (Throwable t) {
            web = null;
            webViewError = String.valueOf(t);
            try {
                if (log != null) log.log("ui", "WebView create failed", t);
            } catch (Throwable ignored) {
            }
            return false;
        }
    }

    private void showWebViewMissingUi() {
        if (webHost == null) return;
        webHost.removeAllViews();
        TextView msg = new TextView(this);
        msg.setTextColor(Color.parseColor("#B71C1C"));
        msg.setTextSize(14f);
        msg.setPadding(24, 24, 24, 24);
        msg.setGravity(Gravity.CENTER);
        msg.setText(
                "Android System WebView روی این BlueStacks خراب/حذف شده است.\n\n"
                        + "خطا:\n" + (webViewError == null ? "No WebView installed" : webViewError)
                        + "\n\nChrome ممکن است کار کند، ولی برنامه‌های دیگر به WebView سیستم نیاز دارند.\n\n"
                        + "راه‌حل:\n"
                        + "1) Settings → Apps → Android System WebView → Enable\n"
                        + "2) یا از Play Store همان را Update/Install کن\n"
                        + "3) بعد برنامه را دوباره باز کن\n\n"
                        + "دکمه «تشخیص محیط» جزئیات بیشتری دارد.");
        webHost.addView(msg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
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
        try {
            stopBatch(false);
            if (runner != null) runner.cancel();
        } catch (Throwable ignored) {
        }
        try {
            CaptureService.setStatusListener(null);
        } catch (Throwable ignored) {
        }
        try {
            if (web != null) {
                web.stopLoading();
                web.loadUrl("about:blank");
                ViewGroup parent = (ViewGroup) web.getParent();
                if (parent != null) parent.removeView(web);
                web.removeAllViews();
                web.destroy();
                web = null;
            }
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    public static boolean deliverAuto(Intent intent) {
        final MainActivity m = live;
        if (m == null) return false;
        m.runOnUiThread(() -> m.handleAutoIntent(intent));
        return true;
    }

    private String readCrashFile() {
        try {
            File f = new File(getExternalFilesDir(null), "crash-last.txt");
            if (!f.exists()) return null;
            StringBuilder sb = new StringBuilder();
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            br.close();
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private void handleAutoIntent(Intent intent) {
        if (intent == null || !ACTION_AUTORUN.equals(intent.getAction())) return;
        if (runner == null || web == null) {
            setStatus("WebView آماده نیست — اول Android System WebView را فعال کن");
            return;
        }

        String id = intent.getStringExtra(Scheduler.EXTRA_COURSE_ID);
        String title = intent.getStringExtra(Scheduler.EXTRA_COURSE_TITLE);
        long end = intent.getLongExtra(Scheduler.EXTRA_END_MILLIS, 0L);

        log.log("auto", "autorun requested for " + id);

        if (batchRunning) {
            log.log("archive", "batch abandoned, a scheduled class is starting");
            stopBatch(false);
        }

        loginTries = 0;

        if (!CaptureService.hasProjection()) {
            setStatus("وقت کلاس رسید ولی اجازهٔ ضبط فعال نیست — دکمهٔ فعال‌سازی ضبط را بزنید");
            log.log("auto", "no projection consent at class time");
        }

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
        if (batchRunning) {
            log.log("archive", "skipping row " + batchRow + ": " + reason);
            batch.postDelayed(this::advanceBatch, 4000);
        }
    }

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

    private String batchPrefix() {
        String which = batchRow < 0 ? "آخر" : String.valueOf(batchRow);
        return "[جلسه " + which
                + (batchRowCount > 0 && batchRow > 0 ? ("/" + batchRowCount) : "")
                + "] ";
    }

    private void archiveDialog() {
        if (web == null) {
            setStatus("بدون WebView آرشیو کار نمی‌کند");
            return;
        }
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
                .setMessage("ردیف ۱ بالاترین جلسهٔ جدول است.")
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
        if (!batchRunning || runner == null || web == null) return;
        batch.removeCallbacksAndMessages(null);
        String label = batchCourseTitle + "-جلسه" + (batchRow < 0 ? "آخر" : batchRow);
        runner.cancel();
        runner = new AutoRunner(web, cfg, log, this);
        runner.start(batchCourseId, label, 0L, true, batchRow);
    }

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

    private void stopBatch(boolean announce) {
        boolean was = batchRunning;
        batchRunning = false;
        batch.removeCallbacksAndMessages(null);
        if (was && announce) {
            log.log("archive", "batch cancelled by user at row " + batchRow);
            setStatus("ضبط پشت‌سرهم جلسات آرشیو لغو شد");
        }
    }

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
        web.addJavascriptInterface(new AuthBridge(), "cnbAuth");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String url = r.getUrl() == null ? "" : r.getUrl().toString();
                String want = uaFor(url);
                String have = web.getSettings().getUserAgentString();
                if (!want.isEmpty() && !want.equals(have)) {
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
                setStatus("خطای گواهی SSL (کد " + error.getPrimaryError() + ").");
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(PermissionRequest request) {
                runOnUiThread(() -> request.grant(request.getResources()));
            }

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

    private void loadWithUa(String url) {
        if (web == null) {
            setStatus("بدون WebView نمی‌توان صفحه باز کرد");
            return;
        }
        String want = uaFor(url);
        if (!want.isEmpty() && !want.equals(web.getSettings().getUserAgentString())) {
            web.getSettings().setUserAgentString(want);
        }
        web.loadUrl(url);
    }

    private boolean isAuthHost(String url) {
        String host = Uri.parse(url == null ? "" : url).getHost();
        if (host == null) return false;
        String auth = cfg.str("urls.authHost", "auth.cfu.ac.ir");
        String sso = Uri.parse(cfg.str("urls.sso", "https://sso.cfu.ac.ir/")).getHost();
        return (!auth.isEmpty() && host.contains(auth))
                || (sso != null && !sso.isEmpty() && host.contains(sso));
    }

    private class AuthBridge {
        @JavascriptInterface
        public void captured(final String user, final String pass) {
            runOnUiThread(() -> onCapturedCredentials(user, pass));
        }
    }

    private void onCapturedCredentials(String user, String pass) {
        if (pass == null || pass.isEmpty() || web == null) return;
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
                        + "\n\nرمز فقط روی همین دستگاه نگه داشته می‌شود.")
                .setPositiveButton("ذخیره کن", (d, w) -> {
                    Credentials.save(this, u, pass);
                    Credentials.setAutoLogin(this, true);
                    setStatus("رمز ذخیره شد");
                })
                .setNegativeButton("نه", null)
                .setOnDismissListener(d -> savePromptOpen = false)
                .show();
    }

    private void autoLogin() {
        if (web == null) return;
        loginTries++;
        lastLoginAt = System.currentTimeMillis();
        setStatus("ورود خودکار (تلاش " + loginTries + ")");
        log.log("login", "auto sign in attempt " + loginTries);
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

    private void wireButtons() {
        Button btnSchedule = findViewById(R.id.btnSchedule);
        Button btnEditSchedule = findViewById(R.id.btnEditSchedule);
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
                    .setMessage(summary)
                    .setPositiveButton("باشد", null)
                    .show();
            setStatus("برنامهٔ هفتگی فعال است");
        });

        btnEditSchedule.setOnClickListener(v ->
                startActivityForResult(new Intent(this, ScheduleEditorActivity.class), REQ_EDIT));

        btnAutoNow.setOnClickListener(v -> startAuto(false));
        btnAutoNow.setOnLongClickListener(v -> {
            pickClassDialog();
            return true;
        });
        btnAutoArchive.setOnClickListener(v -> archiveDialog());

        btnCancelAuto.setOnClickListener(v -> {
            boolean was = (runner != null && runner.isRunning()) || batchRunning;
            stopBatch(false);
            if (runner != null) runner.cancel();
            setStatus(was ? "اجرای خودکار متوقف شد" : "اجرای خودکاری در جریان نبود");
        });

        btnLogin.setOnClickListener(v -> {
            loginTries = 0;
            loadWithUa(cfg.str("urls.sso", "https://sso.cfu.ac.ir/servicedesk"));
        });

        btnCreds.setOnClickListener(v -> credentialsDialog());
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
            if (web != null) {
                web.evaluateJavascript(Automation.forcePlay(), r -> log.log("media", "forcePlay -> " + r));
            }
            startService(new Intent(this, CaptureService.class)
                    .setAction(CaptureService.ACTION_START)
                    .putExtra(CaptureService.EXTRA_LABEL, "دستی"));
        });

        btnRestart.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("ضبط از این لحظه")
                .setMessage("فایل قبلی حذف و ضبط تازه شروع می‌شود.")
                .setPositiveButton("انجام بده", (d, w) -> {
                    if (web != null) {
                        web.evaluateJavascript(Automation.forcePlay(),
                                r -> log.log("media", "forcePlay -> " + r));
                    }
                    startService(new Intent(this, CaptureService.class)
                            .setAction(CaptureService.ACTION_RESTART));
                })
                .setNegativeButton("بی‌خیال", null)
                .show());

        btnStop.setOnClickListener(v -> {
            stopBatch(true);
            if (runner != null) runner.cancel();
            startService(new Intent(this, CaptureService.class)
                    .setAction(CaptureService.ACTION_STOP));
        });

        btnStopDrop.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("توقف بدون ذخیره")
                .setMessage("فایل حذف می‌شود.")
                .setPositiveButton("حذف کن", (d, w) -> {
                    stopBatch(true);
                    if (runner != null) runner.cancel();
                    startService(new Intent(this, CaptureService.class)
                            .setAction(CaptureService.ACTION_STOP_DISCARD));
                })
                .setNegativeButton("بی‌خیال", null)
                .show());

        btnFiles.setOnClickListener(v -> showFiles());
        btnLog.setOnClickListener(v -> shareLog());

        btnDiag.setOnLongClickListener(v -> {
            probeCurrentPage();
            return true;
        });
        btnAutoArchive.setOnLongClickListener(v -> {
            probeArchiveTable();
            return true;
        });
        btnCourses.setOnLongClickListener(v -> {
            scrapeCourseTitles();
            return true;
        });
    }

    /**
     * Opens the class that the calendar points at.
     *
     * Until v2.4 this fell back to the first course in config.json whenever no
     * class was running, so it always opened the same one. The target is now
     * the running class, otherwise the nearest class still ahead.
     */
    private void startAuto(boolean archiveMode) {
        if (runner == null || web == null) {
            setStatus("WebView آماده نیست — Android System WebView را فعال کن");
            return;
        }

        Object[] slot = Scheduler.pickTarget(cfg, MANUAL_FALLBACK_MINUTES);
        if (slot == null) {
            setStatus("هیچ درسی تعریف نشده — دکمهٔ ویرایش درس‌ها را بزنید");
            return;
        }

        String id = (String) slot[0];
        String title = (String) slot[1];
        long end = (Long) slot[2];
        String kind = String.valueOf(slot[3]);
        String when = String.valueOf(slot[4]);

        if (Scheduler.KIND_NOW.equals(kind)) {
            setStatus("کلاس در جریان: " + title);
        } else if (Scheduler.KIND_NEXT.equals(kind)) {
            setStatus("الآن کلاسی نیست — کلاس بعدی: " + title + " (" + when + ")");
        } else {
            setStatus("برنامهٔ هفتگی خوانده نشد — " + title + " امتحان می‌شود");
        }
        log.log("auto", "manual run target=" + id + " kind=" + kind);

        stopBatch(false);
        loginTries = 0;
        currentCourseId = id == null ? "" : id;
        runner.cancel();
        runner = new AutoRunner(web, cfg, log, this);
        runner.start(id, title, end, archiveMode);
    }

    /** Long press on the run button: open a class by hand, ignoring the clock. */
    private void pickClassDialog() {
        if (runner == null || web == null) {
            setStatus("WebView آماده نیست — Android System WebView را فعال کن");
            return;
        }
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
                .setTitle("کدام کلاس باز شود؟")
                .setItems(titles, (d, which) -> {
                    stopBatch(false);
                    loginTries = 0;
                    currentCourseId = ids[which];
                    log.log("auto", "manual run forced course=" + ids[which]);
                    setStatus("باز کردن دستی: " + titles[which]);
                    runner.cancel();
                    runner = new AutoRunner(web, cfg, log, this);
                    runner.start(ids[which], titles[which],
                            System.currentTimeMillis()
                                    + MANUAL_FALLBACK_MINUTES * 60000L, false);
                })
                .setNegativeButton("بی‌خیال", null)
                .show();
    }

    private void scrapeCourseTitles() {
        if (web == null) return;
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
                    message = "نام درسی پیدا نشد.";
                } else {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < n; i++) sb.append("• ").append(arr.optString(i, "")).append('\n');
                    message = sb.toString();
                }
            } catch (Throwable t) {
                message = "خواندن ناموفق:\n" + r;
            }
            log.log("courses", "scraped " + n + " titles");
            showCopyable("نام درس‌ها از سایت", message);
        });
    }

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
            cfg = AppConfig.load(this);
            uaMobile = cfg.str("userAgent", uaMobile);
            uaDesktop = cfg.str("desktopUserAgent", uaDesktop);
            desktopHosts = cfg.array("desktopUaHosts");
            stopBatch(false);
            if (runner != null) runner.cancel();
            if (web != null) runner = new AutoRunner(web, cfg, log, this);
            if (res == RESULT_OK) setStatus("برنامهٔ درس‌ها به‌روز شد");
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
                setStatus("اجازهٔ ضبط گرفته شد");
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

    private void checkSession() {
        if (web == null) return;
        web.evaluateJavascript(Automation.probeSession(), raw -> {
            String r = unwrap(raw);
            log.log("session", "probe " + r);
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
                setStatus("ورود خودکار ناموفق بود — دستی وارد شوید");
            } else if (!Credentials.has(this)) {
                setStatus("نشست معتبر نیست — یک‌بار دستی وارد شوید");
            }
        });
    }

    private void probeCurrentPage() {
        if (web == null) {
            setStatus("بدون WebView چیزی برای probe نیست");
            return;
        }
        JSONArray clickable = cfg.array("selectors.clickable");
        JSONArray forbidden = cfg.array("selectors.forbiddenTexts");
        web.evaluateJavascript(Automation.probeMedia(), media -> {
            String m = unwrap(media);
            web.evaluateJavascript(
                    Automation.clickByText(clickable, new JSONArray(), forbidden),
                    seen -> showCopyable("آنچه روی صفحه دیده می‌شود",
                            "URL:\n" + (web.getUrl() == null ? "—" : web.getUrl())
                                    + "\n\nMEDIA:\n" + m + "\n\nLABELS:\n" + unwrap(seen)));
        });
    }

    private void probeArchiveTable() {
        if (web == null) return;
        web.evaluateJavascript(ArchiveJs.probeArchive(), raw ->
                showCopyable("جدول آرشیو", unwrap(raw)));
    }

    private void showDiagnostics() {
        String crash = readCrashFile();
        String wv = Diagnostics.webViewVersion(this);
        Object[] target = Scheduler.pickTarget(cfg, MANUAL_FALLBACK_MINUTES);
        String nextLine = "—";
        if (target != null) {
            String kind = String.valueOf(target[3]);
            nextLine = target[1]
                    + (Scheduler.KIND_NOW.equals(kind)
                        ? " (در جریان)"
                        : (Scheduler.KIND_NEXT.equals(kind)
                            ? (" (" + target[4] + ")")
                            : " (خارج از برنامه)"));
        }
        String extra = "\n\nنسخه: " + appVersion()
                + "\nWebView package: " + wv
                + "\nWebView ready: " + (web != null ? "بله" : "خیر")
                + (webViewError == null ? "" : ("\nWebView error:\n" + webViewError))
                + "\nهدف اجرای خودکار: " + nextLine
                + "\nفایل تنظیمات:\n" + cfg.externalFile
                + "\nسرویس: " + (CaptureService.hasProjection() ? "اجازه فعال" : "بدون اجازه")
                + "\nضبط: " + (CaptureService.isRecording() ? "بله" : "خیر")
                + "\n" + Diagnostics.report(this)
                + (crash == null || crash.isEmpty() ? "" : ("\n\n--- آخرین کرش ---\n" + crash));
        showCopyable("تشخیص محیط", extra);
    }

    private void showFiles() {
        File dir = new File(getExternalFilesDir(android.os.Environment.DIRECTORY_MUSIC),
                "ClassNoteBot");
        StringBuilder sb = new StringBuilder(dir.getAbsolutePath()).append("\n\n");
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) sb.append("(هنوز فایلی نیست)");
        else for (File f : files) sb.append(f.getName()).append(" — ").append(f.length() / 1024).append(" KB\n");
        showCopyable("فایل‌ها", sb.toString());
    }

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
                        Toast.makeText(this, "کپی نشد", Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    private void shareLog() {
        String crash = readCrashFile();
        File f = log.getFile();
        StringBuilder tail = new StringBuilder();
        if (webViewError != null) {
            tail.append("=== webview error ===\n").append(webViewError).append("\n\n");
        }
        if (crash != null && !crash.isEmpty()) {
            tail.append("=== crash-last.txt ===\n").append(crash).append("\n");
        }
        if (f.exists()) {
            try {
                java.util.List<String> lines = new java.util.ArrayList<>();
                BufferedReader br = new BufferedReader(
                        new InputStreamReader(new FileInputStream(f), "UTF-8"));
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
        }
        if (tail.length() == 0) {
            Toast.makeText(this, "گزارشی نیست", Toast.LENGTH_SHORT).show();
            return;
        }
        final String text = tail.toString();
        new AlertDialog.Builder(this)
                .setTitle("گزارش خطا")
                .setMessage("آخرین کرش + لاگ آماده است.")
                .setPositiveButton("اشتراک", (d, w) -> {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("text/plain");
                    send.putExtra(Intent.EXTRA_SUBJECT, "ClassNoteBot log");
                    send.putExtra(Intent.EXTRA_TEXT, text);
                    startActivity(Intent.createChooser(send, "اشتراک گزارش"));
                })
                .setNeutralButton("کپی", (d, w) -> {
                    ClipboardManager cb =
                            (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cb.setPrimaryClip(ClipData.newPlainText("ClassNoteBot log", text));
                    Toast.makeText(this, "کپی شد", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("بی‌خیال", null)
                .show();
    }

    private void setStatus(String t) {
        runOnUiThread(() -> {
            if (status != null) status.setText(t);
        });
    }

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
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }
}
