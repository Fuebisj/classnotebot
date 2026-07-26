package ir.classnotebot;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.webkit.WebView;

/**
 * CRITICAL FIX #1 lives here.
 *
 * AudioPlaybackCapture (AudioPlaybackCaptureConfiguration) was introduced in
 * Android 10 / API 29. Most BlueStacks 5 instances ship as "Nougat 64-bit"
 * (Android 7, API 24) or "Pie 64-bit" (Android 9, API 28). On those instances
 * the API simply does not exist and internal audio capture can NEVER work,
 * no matter how the app is written.
 *
 * The app therefore refuses to pretend, and says so explicitly on screen.
 */
public class Diagnostics {

    public static boolean playbackCaptureSupported() {
        return Build.VERSION.SDK_INT >= 29;
    }

    public static String webViewVersion(Context ctx) {
        try {
            PackageInfo pi = WebView.getCurrentWebViewPackage();
            if (pi == null) return "unknown";
            return pi.packageName + " " + pi.versionName;
        } catch (Throwable t) {
            return "unavailable";
        }
    }

    public static String report(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("Android: ").append(Build.VERSION.RELEASE)
          .append("  (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("دستگاه: ").append(Build.MANUFACTURER).append(" / ").append(Build.MODEL).append("\n");
        sb.append("ABI: ").append(java.util.Arrays.toString(Build.SUPPORTED_ABIS)).append("\n");
        sb.append("WebView: ").append(webViewVersion(ctx)).append("\n\n");

        if (playbackCaptureSupported()) {
            sb.append("✅ ضبط صدای داخلی در این نسخهٔ Android پشتیبانی می‌شود.");
        } else {
            sb.append("⛔ این نسخهٔ Android از ضبط صدای داخلی پشتیبانی نمی‌کند.\n")
              .append("AudioPlaybackCapture از Android 10 (API 29) اضافه شده است.\n\n")
              .append("راه‌حل: در BlueStacks Multi-Instance Manager یک نمونهٔ \n")
              .append("Android 11 بسازید و برنامه را اونجا نصب کنید.");
        }
        return sb.toString();
    }
}
