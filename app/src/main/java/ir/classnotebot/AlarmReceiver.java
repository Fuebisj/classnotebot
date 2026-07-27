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
 */
public class AlarmReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context ctx, Intent intent) {
        ErrorLog log = ErrorLog.get(ctx);
        AppConfig cfg = AppConfig.load(ctx);

        String title = intent.getStringExtra(Scheduler.EXTRA_COURSE_TITLE);
        log.log("alarm", "fired for " + title);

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
            notify(ctx, "وقت کلاس " + title + " رسید — برنامه باز نبود");
        }

        // Rebuild the table so this slot moves to next week.
        Scheduler.schedule(ctx, cfg);
    }

    private void notify(Context ctx, String text) {
        try {
            NotificationManager nm =
                    (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            Notification n = new Notification.Builder(ctx, "classnotebot")
                    .setContentTitle("ربات جزوه‌نویس")
                    .setContentText(text)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .build();
            nm.notify(1002, n);
        } catch (Throwable ignored) {
        }
    }
}
