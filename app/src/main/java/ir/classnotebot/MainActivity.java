package ir.classnotebot;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.PermissionRequest;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.net.http.SslError;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;

import java.io.File;

/**
 * Phase 1 test harness.
 *
 * Purpose is to prove five things before any scheduling code is written:
 *   1. the site loads inside a mobile WebView
 *   2. login and cookies survive
 *   3. an archived session plays inside the WebView
 *   4. AudioPlaybackCapture receives that audio
 *   5. the resulting M4A is valid and audible
 */
public class MainActivity extends Activity {

    private static final int REQ_PROJECTION = 7001;
    private static final int REQ_PERMS = 7002;

    private WebView web;
    private TextView status;
    private AppConfig cfg;
    private ErrorLog log;

    private String lastLoadedHost = "";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);

        cfg = AppConfig.load(this);
        log = ErrorLog.get(this);
        log.header(this);

        web = findViewById(R.id.web);
        status = findViewById(R.id.txtStatus);

        setupWebView();
        wireButtons();
        requestRuntimePermissions();

        CaptureService.setStatusListener(text -> runOnUiThread(() -> status.setText(text)));

        // CRITICAL FIX #1 - fail loudly instead of silently.
        if (!Diagnostics.playbackCaptureSupported()) {
            new AlertDialog.Builder(this)
                    .setTitle("این نسخهٔ Android مناسب نیست")
                    .setMessage(Diagnostics.report(this))
                    .setPositiveButton("متوجه شدم", null)
                    .show();
        }

        setStatus("آماده | Android API " + Build.VERSION.SDK_INT
                + " | ضبط داخلی: "
                + (Diagnostics.playbackCaptureSupported() ? "پشتیبانی می‌شود" : "پشتیبانی نمی‌شود"));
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

        String ua = cfg.str("userAgent", "");
        if (!ua.isEmpty()) s.setUserAgentString(ua);

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);

        WebView.setWebContentsDebuggingEnabled(true);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                // Keep everything inside this WebView. Never hand off to Chrome,
                // otherwise the session and the audio would leave the app.
                return false;
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                CookieManager.getInstance().flush();
                lastLoadedHost = Uri.parse(url).getHost() == null ? "" : Uri.parse(url).getHost();
                log.log("nav", "loaded " + ErrorLog.safeUrl(url));
                checkSession();
            }

            @Override
            public void onReceivedSslError(WebView v, SslErrorHandler handler, SslError error) {
                // CRITICAL FIX #2 - report instead of silently blanking.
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
                // The site may ask for mic/camera. Granting keeps Adobe Connect happy.
                runOnUiThread(() -> request.grant(request.getResources()));
            }

            @Override
            public boolean onConsoleMessage(android.webkit.ConsoleMessage cm) {
                Log.d("ClassNoteBot-JS", cm.message());
                return true;
            }
        });
    }

    // ------------------------------------------------------------------
    // Buttons
    // ------------------------------------------------------------------

    private void wireButtons() {
        Button btnLogin = findViewById(R.id.btnLogin);
        Button btnCourses = findViewById(R.id.btnCourses);
        Button btnDiag = findViewById(R.id.btnDiag);
        Button btnGrant = findViewById(R.id.btnGrant);
        Button btnStart = findViewById(R.id.btnStart);
        Button btnStop = findViewById(R.id.btnStop);
        Button btnFiles = findViewById(R.id.btnFiles);
        Button btnLog = findViewById(R.id.btnLog);

        btnLogin.setOnClickListener(v ->
                web.loadUrl(cfg.str("urls.sso", "https://sso.cfu.ac.ir/servicedesk")));

        btnCourses.setOnClickListener(v ->
                web.loadUrl(cfg.str("urls.lms", "https://lms3.cfu.ac.ir/my/courses.php")));

        btnDiag.setOnClickListener(v -> showDiagnostics());

        btnGrant.setOnClickListener(v -> requestProjection());

        btnStart.setOnClickListener(v -> {
            // Nudge any media element first, then start capturing.
            web.evaluateJavascript(Automation.forcePlay(), r -> log.log("media", "forcePlay -> " + r));
            Intent i = new Intent(this, CaptureService.class)
                    .setAction(CaptureService.ACTION_START)
                    .putExtra(CaptureService.EXTRA_LABEL, "تست");
            startService(i);
        });

        btnStop.setOnClickListener(v -> startService(new Intent(this, CaptureService.class)
                .setAction(CaptureService.ACTION_STOP)));

        btnFiles.setOnClickListener(v -> showFiles());

        btnLog.setOnClickListener(v -> shareLog());

        // Long-press the diagnostics button to dump what the automation can see
        // on the current page. This is the fastest way to fix a failed match.
        btnDiag.setOnLongClickListener(v -> {
            probeCurrentPage();
            return true;
        });
    }

    // ------------------------------------------------------------------
    // MediaProjection
    // ------------------------------------------------------------------

    private void requestProjection() {
        if (!Diagnostics.playbackCaptureSupported()) {
            new AlertDialog.Builder(this)
                    .setTitle("پشتیبانی نمی‌شود")
                    .setMessage(Diagnostics.report(this))
                    .setPositiveButton("باشد", null)
                    .show();
            return;
        }
        MediaProjectionManager mgr =
                (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mgr.createScreenCaptureIntent(), REQ_PROJECTION);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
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
            log.log("session", "probe " + unwrap(raw));
            String r = unwrap(raw);
            String authHost = cfg.str("urls.authHost", "auth.cfu.ac.ir");
            boolean expired = r.contains("\"loginForm\":true")
                    || lastLoadedHost.contains("sso.cfu.ac.ir")
                    || lastLoadedHost.contains(authHost);
            if (expired) {
                setStatus("نشست ورود معتبر نیست — لطفاً دستی وارد شوید");
            }
        });
    }

    private void probeCurrentPage() {
        JSONArray clickable = cfg.array("selectors.clickable");
        JSONArray forbidden = cfg.array("selectors.forbiddenTexts");
        // Dry run: report what the matcher can see, without clicking anything.
        web.evaluateJavascript(Automation.probeMedia(), media -> {
            String m = unwrap(media);
            log.log("probe/media", m);
            web.evaluateJavascript(
                    Automation.clickByText(clickable, new JSONArray(), forbidden),
                    seen -> {
                        String s = unwrap(seen);
                        log.log("probe/labels", s);
                        new AlertDialog.Builder(this)
                                .setTitle("آنچه روی صفحه دیده می‌شود")
                                .setMessage("MEDIA:\n" + m + "\n\nLABELS:\n" + s)
                                .setPositiveButton("باشد", null)
                                .show();
                    });
        });
    }

    private void showDiagnostics() {
        String extra = "\n\nفایل تنطیمات:\n" + cfg.externalFile
                + "\n\nوضعیت سرویس: "
                + (CaptureService.hasProjection() ? "اجازهٔ ضبط فعال" : "اجازهٔ ضبط ندارد")
                + "\nضبط در جریان: " + (CaptureService.isRecording() ? "بله" : "خیر");
        new AlertDialog.Builder(this)
                .setTitle("تشخیص محیط")
                .setMessage(Diagnostics.report(this) + extra)
                .setPositiveButton("باشد", null)
                .show();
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
        new AlertDialog.Builder(this)
                .setTitle("فایل‌های ضبط‌شده")
                .setMessage(sb.toString())
                .setPositiveButton("باشد", null)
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

        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, "ClassNoteBot log");
        send.putExtra(Intent.EXTRA_TEXT, tail.toString());
        startActivity(Intent.createChooser(send, "اشتراک گزارش"));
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
