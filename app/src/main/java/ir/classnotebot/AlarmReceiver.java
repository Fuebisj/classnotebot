package ir.classnotebot;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Fires at class time.
 *
 * Since Android 10 a background app may not start an Activity, so the normal
 * path hands the work to the already-running MainActivity. If the app is not
 * running at all, a notification is posted instead of failing silently.
 *
 * v2.4 additions:
 *   - Duplicate alarms for the same course inside a short window are dropped.
 *     A rebuilt alarm table used to be able to deliver the same class twice and
 *     the second delivery landed in the middle of the live recording.
 *   - The alarm table is only rebuilt when nothing is being recorded; otherwise
 *     Scheduler remembers the request and applies it after the file is closed.
 */
public class AlarmReceiver extends BroadcastReceiver {

    /** The same course may not be launched twice inside this window. */
    private static final long DEBOUNCE_MS = 120000;

    private static String lastCourseId = "";
    private static long lastFiredAt = 0;

    @Override
    public void onReceive(Context ctx, Intent intent) {
        ErrorLog log = ErrorLog.get(ctx);
        AppConfig cfg = AppConfig.load(ctx);

        String title = intent.getStringExtra(Scheduler.EXTRA_COURSE_TITLE);
        String id = intent.getStringExtra(Scheduler.EXTRA_COURSE_ID);
        long now = System.currentTimeMillis();

        if (id != null && id.equals(lastCourseId) && now - lastFiredAt < DEBOUNCE_MS) {
            log.log("alarm", "duplicate alarm ignored for " + title);
            Scheduler.schedule(ctx, cfg);
            return;
        }
        lastCourseId = id == null ? "" : id;
        lastFiredAt = now;

        log.log("alarm", "fired for " + title + " (recording=" + CaptureService.isBusy() + ")");

        Intent auto = new Intent(ctx, MainActivity.class)
                .setAction(MainActivity.ACTION_AUTORUN)
                .putExtras(intent)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);

        boolean delivered = MainActivity.deliverAuto(auto);
        if (!delivered) {
            try {
                ctx.startActivity(auto);
                delivered = true;
            } catch (Throwable t) {
                log.log("alarm", "could not start activity", t);
            }
        }

        if (!delivered) {
            notify(ctx, "\u0648\u0642\u062a \u06a9\u0644\u0627\u0633 " + title + " \u0631\u0633\u06cc\u062f \u2014 \u0628\u0631\u0646\u0627\u0645\u0647 \u0628\u0627\u0632 \u0646\u0628\u0648\u062f");
        }

        // Rebuild the table so this slot moves to next week. While a class is
        // being recorded this only sets a flag; the real rebuild happens once
        // the recording has been closed safely.
        Scheduler.schedule(ctx, cfg);
    }

    private void notify(Context ctx, String text) {
        try {
            NotificationManager nm =
                    (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            Notification n = new Notification.Builder(ctx, "classnotebot")
                    .setContentTitle("\u0631\u0628\u0627\u062a \u062c\u0632\u0648\u0647\u200c\u0646\u0648\u06cc\u0633")
                    .setContentText(text)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .build();
            nm.notify(1002, n);
        } catch (Throwable ignored) {
        }
    }
}
