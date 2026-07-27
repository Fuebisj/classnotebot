package ir.classnotebot;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Alarms are cleared on reboot, so rebuild them. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        try {
            Scheduler.schedule(ctx, AppConfig.load(ctx));
            ErrorLog.get(ctx).log("boot", "alarms rebuilt after boot");
        } catch (Throwable t) {
            ErrorLog.get(ctx).log("boot", "reschedule failed", t);
        }
    }
}
