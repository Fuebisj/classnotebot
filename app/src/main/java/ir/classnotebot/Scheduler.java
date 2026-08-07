package ir.classnotebot;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Weekly exact alarms built from config.json.
 *
 * Every slot gets its own alarm that fires LEAD_MINUTES before the class starts
 * so the navigation has time to reach the room. After an alarm fires, the whole
 * table is rebuilt, which naturally moves the fired slot to next week.
 *
 * That rebuild is exactly where a nasty loop used to live. The alarm fires two
 * minutes before the class, so at rebuild time the class start is still in the
 * future and the same slot was scheduled again for a moment that had already
 * passed. AlarmManager delivers a past alarm immediately, so the class kept
 * restarting itself. Every alarm time is therefore now forced into the future
 * before it is registered.
 *
 * v2.4: the table is never rebuilt while a recording is running. Editing the
 * class times mid-class used to re-register alarms that fired into the live
 * capture session and killed it. Such a request is now remembered and applied
 * as soon as the file has been closed.
 */
public class Scheduler {

    public static final String EXTRA_COURSE_ID = "courseId";
    public static final String EXTRA_COURSE_TITLE = "courseTitle";
    public static final String EXTRA_END_MILLIS = "endMillis";

    /** Fire the alarm this many minutes before the official start time. */
    private static final int LEAD_MINUTES = 2;

    private static final long WEEK_MS = 7L * 24 * 60 * 60 * 1000;

    /** An alarm must be at least this far ahead to be worth registering. */
    private static final long MIN_AHEAD_MS = 30000;

    /** Set when a rebuild was asked for while a recording was in progress. */
    private static volatile boolean pendingRebuild = false;

    /** Rebuilds every weekly alarm. Returns a human readable summary. */
    public static String schedule(Context ctx, AppConfig cfg) {
        if (CaptureService.isBusy()) {
            pendingRebuild = true;
            try {
                ErrorLog.get(ctx).log("scheduler",
                        "recording in progress, alarm rebuild deferred");
            } catch (Throwable ignored) {
            }
            return "\u0636\u0628\u0637 \u062f\u0631 \u062c\u0631\u06cc\u0627\u0646 \u0627\u0633\u062a \u2014 \u0632\u0645\u0627\u0646\u200c\u0628\u0646\u062f\u06cc \u062c\u062f\u06cc\u062f \u0628\u0639\u062f \u0627\u0632 \u067e\u0627\u06cc\u0627\u0646 \u0636\u0628\u0637 \u0627\u0639\u0645\u0627\u0644 \u0645\u06cc\u200c\u0634\u0648\u062f";
        }
        return build(ctx, cfg);
    }

    /** Applies a rebuild that was postponed because a class was being recorded. */
    public static void flushPending(Context ctx) {
        if (!pendingRebuild) return;
        pendingRebuild = false;
        try {
            build(ctx, AppConfig.load(ctx));
            ErrorLog.get(ctx).log("scheduler", "deferred alarm rebuild applied");
        } catch (Throwable t) {
            try {
                ErrorLog.get(ctx).log("scheduler", "deferred alarm rebuild failed", t);
            } catch (Throwable ignored) {
            }
        }
    }

    public static boolean hasPendingRebuild() {
        return pendingRebuild;
    }

    private static String build(Context ctx, AppConfig cfg) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        TimeZone tz = TimeZone.getTimeZone(cfg.str("timezone", "Asia/Tehran"));
        JSONArray courses = cfg.array("courses");
        ErrorLog log = ErrorLog.get(ctx);

        StringBuilder sb = new StringBuilder();
        int req = 1000;
        int count = 0;

        for (int i = 0; i < courses.length(); i++) {
            JSONObject c = courses.optJSONObject(i);
            if (c == null) continue;
            String id = c.optString("id");
            String title = c.optString("title");
            JSONArray slots = c.optJSONArray("schedule");
            if (slots == null) continue;

            for (int j = 0; j < slots.length(); j++) {
                JSONObject s = slots.optJSONObject(j);
                if (s == null) continue;

                int dow = dayOfWeek(s.optString("day"));
                if (dow < 0) continue;

                int startMin = minutesOf(s.optString("start"));
                int endMin = minutesOf(s.optString("end"));
                if (endMin <= startMin) {
                    log.log("scheduler", "skipping bad slot " + title + " "
                            + s.optString("start") + "-" + s.optString("end"));
                    continue;
                }
                long durationMs = (endMin - startMin) * 60000L;

                long start = nextOccurrence(tz, dow, startMin);
                long fireAt = start - LEAD_MINUTES * 60000L;

                // Never register a moment that has already passed: AlarmManager
                // would deliver it at once and the class would restart in a loop.
                long now = System.currentTimeMillis();
                int hop = 0;
                while (fireAt <= now + MIN_AHEAD_MS && hop < 4) {
                    start += WEEK_MS;
                    fireAt = start - LEAD_MINUTES * 60000L;
                    hop++;
                }
                if (fireAt <= now + MIN_AHEAD_MS) continue;

                long end = start + durationMs;

                Intent it = new Intent(ctx, AlarmReceiver.class)
                        .setAction(MainActivity.ACTION_AUTORUN)
                        .putExtra(EXTRA_COURSE_ID, id)
                        .putExtra(EXTRA_COURSE_TITLE, title)
                        .putExtra(EXTRA_END_MILLIS, end);

                PendingIntent pi = PendingIntent.getBroadcast(ctx, req++, it,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

                setExact(am, fireAt, pi);
                count++;

                sb.append(fmt(tz, start)).append("  \u2014  ").append(title).append('\n');
            }
        }

        log.log("scheduler", "scheduled " + count + " weekly alarms");
        return count == 0
                ? "\u0647\u06cc\u0686 \u0628\u0631\u0646\u0627\u0645\u0647\u200c\u0627\u06cc \u062f\u0631 config.json \u067e\u06cc\u062f\u0627 \u0646\u0634\u062f"
                : ("\u062a\u0639\u062f\u0627\u062f \u06a9\u0644\u0627\u0633\u200c\u0647\u0627\u06cc \u0632\u0645\u0627\u0646\u200c\u0628\u0646\u062f\u06cc\u200c\u0634\u062f\u0647: " + count + "\n\n" + sb);
    }

    /**
     * If a class is in progress right now, returns {id, title, endMillis}.
     * Otherwise null.
     */
    public static Object[] currentSlot(AppConfig cfg) {
        TimeZone tz = TimeZone.getTimeZone(cfg.str("timezone", "Asia/Tehran"));
        Calendar now = Calendar.getInstance(tz);
        int today = now.get(Calendar.DAY_OF_WEEK);
        int nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);

        JSONArray courses = cfg.array("courses");
        for (int i = 0; i < courses.length(); i++) {
            JSONObject c = courses.optJSONObject(i);
            if (c == null) continue;
            JSONArray slots = c.optJSONArray("schedule");
            if (slots == null) continue;
            for (int j = 0; j < slots.length(); j++) {
                JSONObject s = slots.optJSONObject(j);
                if (s == null) continue;
                if (dayOfWeek(s.optString("day")) != today) continue;
                int a = minutesOf(s.optString("start"));
                int b = minutesOf(s.optString("end"));
                if (b <= a) continue;
                if (nowMin >= a && nowMin < b) {
                    Calendar endCal = Calendar.getInstance(tz);
                    endCal.set(Calendar.HOUR_OF_DAY, b / 60);
                    endCal.set(Calendar.MINUTE, b % 60);
                    endCal.set(Calendar.SECOND, 0);
                    endCal.set(Calendar.MILLISECOND, 0);
                    return new Object[]{c.optString("id"), c.optString("title"),
                            endCal.getTimeInMillis()};
                }
            }
        }
        return null;
    }

    /** First course in config, used when nothing is scheduled right now. */
    public static Object[] firstCourse(AppConfig cfg, int defaultMinutes) {
        JSONArray courses = cfg.array("courses");
        JSONObject c = courses.optJSONObject(0);
        if (c == null) return null;
        return new Object[]{c.optString("id"), c.optString("title"),
                System.currentTimeMillis() + defaultMinutes * 60000L};
    }

    // ------------------------------------------------------------------

    private static void setExact(AlarmManager am, long when, PendingIntent pi) {
        try {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.set(AlarmManager.RTC_WAKEUP, when, pi);
                return;
            }
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, pi);
        } catch (Throwable t) {
            am.set(AlarmManager.RTC_WAKEUP, when, pi);
        }
    }

    private static long nextOccurrence(TimeZone tz, int dayOfWeek, int startMin) {
        Calendar cal = Calendar.getInstance(tz);
        cal.set(Calendar.HOUR_OF_DAY, startMin / 60);
        cal.set(Calendar.MINUTE, startMin % 60);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);

        int guard = 0;
        while ((cal.get(Calendar.DAY_OF_WEEK) != dayOfWeek
                || cal.getTimeInMillis() <= System.currentTimeMillis()) && guard < 15) {
            cal.add(Calendar.DAY_OF_MONTH, 1);
            guard++;
        }
        return cal.getTimeInMillis();
    }

    private static int minutesOf(String hhmm) {
        try {
            String[] p = hhmm.split(":");
            return Integer.parseInt(p[0].trim()) * 60 + Integer.parseInt(p[1].trim());
        } catch (Throwable t) {
            return 0;
        }
    }

    private static int dayOfWeek(String name) {
        String n = name == null ? "" : name.trim().toUpperCase(Locale.US);
        if (n.startsWith("SAT")) return Calendar.SATURDAY;
        if (n.startsWith("SUN")) return Calendar.SUNDAY;
        if (n.startsWith("MON")) return Calendar.MONDAY;
        if (n.startsWith("TUE")) return Calendar.TUESDAY;
        if (n.startsWith("WED")) return Calendar.WEDNESDAY;
        if (n.startsWith("THU")) return Calendar.THURSDAY;
        if (n.startsWith("FRI")) return Calendar.FRIDAY;
        return -1;
    }

    private static String fmt(TimeZone tz, long ms) {
        SimpleDateFormat f = new SimpleDateFormat("EEE HH:mm", Locale.US);
        f.setTimeZone(tz);
        return f.format(new Date(ms));
    }
}
