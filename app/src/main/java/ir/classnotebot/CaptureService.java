package ir.classnotebot;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Holds the MediaProjection session and owns the recorder.
 *
 * IMPORTANT for BlueStacks stability:
 * After a hard crash during capture, Android used to restart this service with
 * START_STICKY and a null intent. That recreated a broken capture session and
 * could kill the whole process the moment the user opened the app again.
 * Now a null/unknown restart only posts a quiet notification and stops; it does
 * not try to rebuild MediaProjection or the recorder by itself.
 */
public class CaptureService extends Service {

    public static final String ACTION_INIT = "init";
    public static final String ACTION_START = "start";
    public static final String ACTION_STOP = "stop";
    public static final String ACTION_STOP_DISCARD = "stopDiscard";
    public static final String ACTION_RESTART = "restart";
    public static final String ACTION_ROLL = "roll";

    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_RESULT_DATA = "resultData";
    public static final String EXTRA_LABEL = "label";
    public static final String EXTRA_END_MILLIS = "endMillis";

    private static final String CHANNEL_ID = "classnotebot";
    private static final int NOTIF_ID = 1001;

    private static CaptureService instance;

    private MediaProjection projection;
    private MediaProjection.Callback projectionCallback;
    private AacRecorder recorder;
    private PowerManager.WakeLock wakeLock;
    private AppConfig cfg;
    private ErrorLog log;

    private final Handler main = new Handler(Looper.getMainLooper());

    private volatile String statusLine = "سرویس فعال است";
    private volatile long lastLoudMs = 0;
    private volatile long startedAtMs = 0;
    private volatile long endAtMs = 0;
    private volatile long firstLoudMs = 0;
    private volatile boolean autoStopping = false;

    private volatile boolean discardOnFinish = false;
    private volatile boolean restartAfterFinish = false;
    private volatile String lastLabel = "کلاس";

    public interface StatusListener {
        void onStatus(String text);
    }

    private static StatusListener statusListener;

    public static void setStatusListener(StatusListener l) {
        statusListener = l;
    }

    public static CaptureService getInstance() {
        return instance;
    }

    public static boolean hasProjection() {
        return instance != null && instance.projection != null;
    }

    public static boolean isRecording() {
        return instance != null && instance.recorder != null && instance.recorder.isRunning();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        try {
            cfg = AppConfig.load(this);
            log = ErrorLog.get(this);
            createChannel();
            log.log("service", "onCreate");
        } catch (Throwable t) {
            LogFallback(t);
        }
    }

    private void LogFallback(Throwable t) {
        try {
            if (log != null) log.log("service", "onCreate failed", t);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            startForeground(NOTIF_ID, buildNotification(statusLine));
        } catch (Throwable t) {
            // Without a notification the process may be killed, but crashing
            // here is worse: it restarts the sticky death loop on BlueStacks.
            try {
                if (log != null) log.log("service", "startForeground failed", t);
            } catch (Throwable ignored) {
            }
            stopSelf();
            return START_NOT_STICKY;
        }

        // System restart after a kill: do NOT rebuild capture. Ask the user to
        // open the app and grant projection again.
        if (intent == null) {
            try {
                if (log != null) log.log("service", "restarted with null intent, staying idle");
            } catch (Throwable ignored) {
            }
            push("سرویس بعد از قطع شدن بالا آمد — برنامه را باز کنید و فعال‌سازی ضبط را بزنید");
            return START_NOT_STICKY;
        }

        String action = String.valueOf(intent.getAction());
        try {
            if (ACTION_INIT.equals(action)) {
                int code = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
                Intent data = intent.getParcelableExtra(EXTRA_RESULT_DATA);
                initProjection(code, data);
            } else if (ACTION_START.equals(action)) {
                startRecording(intent.getStringExtra(EXTRA_LABEL),
                        intent.getLongExtra(EXTRA_END_MILLIS, 0L));
            } else if (ACTION_STOP.equals(action)) {
                stopRecording();
            } else if (ACTION_STOP_DISCARD.equals(action)) {
                if (isRecording()) {
                    discardOnFinish = true;
                    if (log != null) log.log("recorder", "user asked to discard the current recording");
                    stopRecording();
                } else {
                    push("ضبطی در جریان نیست");
                }
            } else if (ACTION_RESTART.equals(action)) {
                rollOver(intent.getStringExtra(EXTRA_LABEL),
                        intent.getLongExtra(EXTRA_END_MILLIS, 0L), true);
            } else if (ACTION_ROLL.equals(action)) {
                rollOver(intent.getStringExtra(EXTRA_LABEL),
                        intent.getLongExtra(EXTRA_END_MILLIS, 0L), false);
            } else {
                // Unknown / sticky leftover action.
                if (log != null) log.log("service", "ignored action=" + action);
                return START_NOT_STICKY;
            }
        } catch (Throwable t) {
            try {
                if (log != null) log.log("service", "onStartCommand failed: " + action, t);
            } catch (Throwable ignored) {
            }
            push("خطا: " + t.getMessage());
            return START_NOT_STICKY;
        }

        // Keep sticky only while we actually hold a live projection/recording.
        return (projection != null || isRecording()) ? START_STICKY : START_NOT_STICKY;
    }

    private void rollOver(String label, long endMillis, boolean drop) throws Exception {
        if (label != null && !label.isEmpty()) lastLabel = label;
        if (endMillis > 0) endAtMs = endMillis;

        if (isRecording()) {
            discardOnFinish = drop;
            restartAfterFinish = true;
            if (log != null) log.log("recorder", "rolling over, dropOld=" + drop + " newLabel=" + lastLabel);
            push(drop
                    ? "بخش قبلی حذف شد — ضبط تازه از این لحظه"
                    : "جلسهٔ قبلی ذخیره شد — ضبط جلسهٔ بعدی شروع شد");
            stopRecording();
        } else {
            startRecording(lastLabel, endAtMs);
        }
    }

    private void initProjection(int resultCode, Intent data) {
        if (projection != null && isRecording()) {
            if (log != null) log.log("projection", "consent granted again while recording, keeping the live session");
            push("ضبط در جریان است — اجازهٔ قبلی همچنان معتبر است");
            return;
        }

        if (projection != null) {
            try {
                if (projectionCallback != null) projection.unregisterCallback(projectionCallback);
            } catch (Throwable ignored) {
            }
            try {
                projection.stop();
            } catch (Throwable ignored) {
            }
            projection = null;
            projectionCallback = null;
            if (log != null) log.log("projection", "previous projection released before the new one");
        }

        if (data == null) {
            push("اجازهٔ ضبط گرفته نشد");
            if (log != null) log.log("projection", "result data was null");
            return;
        }

        MediaProjectionManager mgr =
                (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        final MediaProjection p;
        try {
            p = mgr.getMediaProjection(resultCode, data);
        } catch (Throwable t) {
            push("اجازهٔ ضبط گرفته نشد");
            if (log != null) log.log("projection", "getMediaProjection threw", t);
            return;
        }
        if (p == null) {
            push("اجازهٔ ضبط گرفته نشد");
            if (log != null) log.log("projection", "getMediaProjection returned null");
            return;
        }

        projection = p;

        projectionCallback = new MediaProjection.Callback() {
            @Override
            public void onStop() {
                if (projection != p) {
                    if (log != null) log.log("projection", "an old projection reported its stop, ignored");
                    return;
                }
                if (log != null) log.log("projection", "MediaProjection stopped by system");
                projection = null;
                projectionCallback = null;
                stopRecording();
                push("برای ادامهٔ ضبط خودکار، اجازهٔ ضبط صدا را دوباره تأیید کنید.");
            }
        };
        try {
            p.registerCallback(projectionCallback, main);
        } catch (Throwable t) {
            if (log != null) log.log("projection", "registerCallback failed", t);
        }

        if (log != null) log.log("projection", "MediaProjection acquired");
        push("اجازهٔ ضبط فعال است — آمادهٔ ضبط");
    }

    private void startRecording(String label, long endMillis) throws Exception {
        if (projection == null) {
            push("ابتدا دکمهٔ فعال‌سازی ضبط را بزنید");
            return;
        }
        if (recorder != null && recorder.isRunning()) {
            push("ضبط از قبل در جریان است");
            return;
        }

        acquireWakeLock();

        if (label != null && !label.isEmpty()) lastLabel = label;
        String safeLabel = TextNormalizer.slug(lastLabel);
        String stamp = new SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(new Date());
        File dir = new File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "ClassNoteBot");
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, safeLabel + "_" + stamp + ".m4a");

        int sampleRate = cfg.integer("recording.sampleRate", 48000);
        int channels = cfg.integer("recording.channels", 1);
        int bitrate = cfg.integer("recording.bitrate", 64000);
        boolean ownUid = cfg.bool("captureOwnUidOnly", false);
        final double silenceThreshold = cfg.dbl("recording.silenceRmsThreshold", 15.0);

        final long tolMs = cfg.integer("recording.endToleranceMinutes", 20) * 60000L;
        final long silStopMs = cfg.integer("recording.silenceStopMinutes", 5) * 60000L;
        final long silAfterMs =
                cfg.integer("recording.silenceDetectionStartAfterMinutes", 15) * 60000L;
        final long hardMs = cfg.integer("recording.hardLimitMinutes", 200) * 60000L;
        final long waitHostMs = cfg.integer("recording.waitForHostMinutes", 45) * 60000L;
        final boolean discardIfNoAudio = cfg.bool("recording.discardIfNoAudio", true);

        startedAtMs = System.currentTimeMillis();
        lastLoudMs = startedAtMs;
        endAtMs = endMillis;
        firstLoudMs = 0;
        autoStopping = false;
        discardOnFinish = false;

        recorder = new AacRecorder(projection, out, sampleRate, channels, bitrate, ownUid,
                new AacRecorder.Listener() {
                    @Override
                    public void onLevel(double rms, long elapsedMs, long bytes) {
                        long now = System.currentTimeMillis();
                        if (rms > silenceThreshold) {
                            if (firstLoudMs == 0) {
                                firstLoudMs = now;
                                if (log != null) log.log("autostop", "first real audio after "
                                        + (elapsedMs / 1000) + "s");
                            }
                            lastLoudMs = now;
                        }

                        long sec = elapsedMs / 1000;
                        long silentMs = now - lastLoudMs;

                        if (firstLoudMs == 0) {
                            push(String.format(Locale.US,
                                    "در انتظار صدا %02d:%02d | RMS %.0f | %d KB",
                                    sec / 60, sec % 60, rms, bytes / 1024));
                        } else {
                            push(String.format(Locale.US,
                                    "ضبط %02d:%02d | RMS %.0f | سکوت %ds | %d KB",
                                    sec / 60, sec % 60, rms, silentMs / 1000, bytes / 1024));
                        }

                        if (autoStopping) return;

                        String why = null;
                        if (endAtMs > 0 && now > endAtMs + tolMs) {
                            why = "پایان زمان کلاس";
                        } else if (elapsedMs >= hardMs) {
                            why = "سقف مدت ضبط";
                        } else if (firstLoudMs == 0 && elapsedMs >= waitHostMs) {
                            why = "هیچ صدایی شنیده نشد";
                        } else if (firstLoudMs > 0
                                && elapsedMs >= silAfterMs && silentMs >= silStopMs) {
                            why = "سکوت طولانی";
                        }

                        if (why != null) {
                            autoStopping = true;
                            final String reason = why;
                            if (log != null) log.log("autostop", "stopping because " + reason);
                            main.post(() -> {
                                push("توقف خودکار: " + reason);
                                stopRecording();
                            });
                        }
                    }

                    @Override
                    public void onError(String stage, Throwable t) {
                        if (log != null) log.log("recorder/" + stage, "recording error", t);
                        push("خطای ضبط: " + (t == null ? stage : t.getMessage()));
                    }

                    @Override
                    public void onFinished(File file, long durationMs) {
                        releaseWakeLock();
                        long kb = file != null && file.exists() ? file.length() / 1024 : 0;
                        boolean askedToDrop = discardOnFinish;
                        boolean neverHeardAudio = firstLoudMs == 0;
                        discardOnFinish = false;

                        if (log != null) log.log("recorder", "finished "
                                + (file == null ? "?" : file.getName())
                                + " duration=" + durationMs + "ms size=" + kb + "KB"
                                + " hadAudio=" + (!neverHeardAudio)
                                + " dropRequested=" + askedToDrop);

                        if (file == null) {
                            push("ضبط تمام شد ولی فایل ساخته نشد");
                        } else if (askedToDrop || (neverHeardAudio && discardIfNoAudio)) {
                            boolean deleted = file.delete();
                            if (log != null) log.log("recorder", "dropped file, deleted=" + deleted);
                            push(askedToDrop
                                    ? "ضبط حذف شد (" + kb + " KB نگه داشته نشد)"
                                    : "هیچ صدایی شنیده نشد — فایل خالی نگه داشته نشد");
                        } else {
                            Uri published = publishToMusic(file);
                            if (published != null) {
                                boolean removed = file.delete();
                                if (log != null) log.log("recorder", "published and removed local copy=" + removed);
                                push("ذخیره شد: " + file.getName() + "  (" + kb + " KB)"
                                        + "  ← " + cfg.str("recording.outputFolder",
                                        "Music/ClassNoteBot"));
                            } else {
                                if (log != null) log.log("recorder", "publish failed, keeping the local copy");
                                push("ذخیره شد ولی فقط در پوشهٔ داخلی: "
                                        + file.getName() + "  (" + kb + " KB)");
                            }
                        }

                        if (restartAfterFinish) {
                            restartAfterFinish = false;
                            main.post(() -> {
                                try {
                                    startRecording(lastLabel, endAtMs);
                                } catch (Throwable t) {
                                    if (log != null) log.log("recorder", "restart failed", t);
                                    push("شروع مجدد ضبط ناموفق بود: " + t.getMessage());
                                }
                            });
                        }
                    }
                });

        recorder.start();
        if (log != null) log.log("recorder", "started " + out.getName()
                + " rate=" + sampleRate + " ch=" + channels + " br=" + bitrate
                + " ownUidOnly=" + ownUid + " endAt=" + endAtMs
                + " waitForHostMs=" + waitHostMs);
        push("ضبط شروع شد…");
    }

    private void stopRecording() {
        try {
            if (recorder != null) {
                recorder.stop();
                recorder = null;
            }
        } catch (Throwable t) {
            if (log != null) log.log("recorder", "stop failed", t);
            recorder = null;
        }
        releaseWakeLock();
    }

    private Uri publishToMusic(File file) {
        if (file == null || !file.exists() || file.length() == 0) return null;
        try {
            String rel = cfg.str("recording.outputFolder", "Music/ClassNoteBot");
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Audio.Media.DISPLAY_NAME, file.getName());
            cv.put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4");
            cv.put(MediaStore.Audio.Media.RELATIVE_PATH, rel);
            cv.put(MediaStore.Audio.Media.IS_PENDING, 1);

            Uri uri = getContentResolver()
                    .insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) return null;

            OutputStream os = getContentResolver().openOutputStream(uri);
            FileInputStream is = new FileInputStream(file);
            byte[] buf = new byte[65536];
            int n;
            while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
            is.close();
            os.close();

            cv.clear();
            cv.put(MediaStore.Audio.Media.IS_PENDING, 0);
            getContentResolver().update(uri, cv, null, null);
            return uri;
        } catch (Throwable t) {
            if (log != null) log.log("publish", "could not copy to Music/ClassNoteBot", t);
            return null;
        }
    }

    private void acquireWakeLock() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "classnotebot:rec");
            }
            if (!wakeLock.isHeld()) wakeLock.acquire(6 * 60 * 60 * 1000L);
        } catch (Throwable ignored) {
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Throwable ignored) {
        }
    }

    private void push(String text) {
        statusLine = text;
        main.post(() -> {
            try {
                NotificationManager nm =
                        (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                nm.notify(NOTIF_ID, buildNotification(text));
            } catch (Throwable ignored) {
            }
            StatusListener l = statusListener;
            if (l != null) {
                try {
                    l.onStatus(text);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private void createChannel() {
        NotificationManager nm =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "ClassNoteBot", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        return new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("ربات جزوه‌نویس")
                .setContentText(text == null ? "" : text)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .setContentIntent(pi)
                .build();
    }

    @Override
    public void onDestroy() {
        try {
            stopRecording();
        } catch (Throwable ignored) {
        }
        try {
            if (projection != null && projectionCallback != null) {
                projection.unregisterCallback(projectionCallback);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (projection != null) projection.stop();
        } catch (Throwable ignored) {
        }
        projection = null;
        projectionCallback = null;
        instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
