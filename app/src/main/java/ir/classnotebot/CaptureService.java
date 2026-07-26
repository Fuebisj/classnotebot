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
import android.os.Build;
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
 * Holds the MediaProjection session for the whole app lifetime and owns the
 * recorder.
 *
 * Why a long-lived service: the MediaProjection consent dialog cannot be
 * suppressed, but a single granted session can be reused for many recordings
 * as long as the process and the service stay alive. Granting once at app
 * start therefore gives unattended recording for every class that day.
 */
public class CaptureService extends Service {

    public static final String ACTION_INIT = "init";
    public static final String ACTION_START = "start";
    public static final String ACTION_STOP = "stop";

    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_RESULT_DATA = "resultData";
    public static final String EXTRA_LABEL = "label";

    private static final String CHANNEL_ID = "classnotebot";
    private static final int NOTIF_ID = 1001;

    private static CaptureService instance;

    private MediaProjection projection;
    private AacRecorder recorder;
    private PowerManager.WakeLock wakeLock;
    private AppConfig cfg;
    private ErrorLog log;

    private final Handler main = new Handler(Looper.getMainLooper());

    private volatile String statusLine = "سرویس فعال است";
    private volatile long lastLoudMs = 0;
    private volatile long startedAtMs = 0;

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
        cfg = AppConfig.load(this);
        log = ErrorLog.get(this);
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_INIT : String.valueOf(intent.getAction());

        // A foreground notification must exist before MediaProjection is used.
        startForeground(NOTIF_ID, buildNotification(statusLine));

        try {
            if (ACTION_INIT.equals(action)) {
                int code = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
                Intent data = intent.getParcelableExtra(EXTRA_RESULT_DATA);
                initProjection(code, data);
            } else if (ACTION_START.equals(action)) {
                startRecording(intent.getStringExtra(EXTRA_LABEL));
            } else if (ACTION_STOP.equals(action)) {
                stopRecording();
            }
        } catch (Throwable t) {
            log.log("service", "onStartCommand failed: " + action, t);
            push("خطا: " + t.getMessage());
        }
        return START_STICKY;
    }

    private void initProjection(int resultCode, Intent data) {
        MediaProjectionManager mgr =
                (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        projection = mgr.getMediaProjection(resultCode, data);
        if (projection == null) {
            push("اجازهٔ ضبط گرفته نشد");
            log.log("projection", "getMediaProjection returned null");
            return;
        }

        // Required on Android 14+, harmless before that.
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                log.log("projection", "MediaProjection stopped by system");
                projection = null;
                stopRecording();
                push("برای ادامهٔ ضبط خودکار، اجازهٔ ضبط صدا را دوباره تأیید کنید.");
            }
        }, main);

        log.log("projection", "MediaProjection acquired");
        push("اجازهٔ ضبط فعال است — آمادهٔ ضبط");
    }

    private void startRecording(String label) throws Exception {
        if (projection == null) {
            push("ابتدا دکمهٔ فعال‌سازی ضبط را بزنید");
            return;
        }
        if (recorder != null && recorder.isRunning()) {
            push("ضبط از قبل در جریان است");
            return;
        }

        acquireWakeLock();

        String safeLabel = TextNormalizer.slug(label == null ? "تست" : label);
        String stamp = new SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(new Date());
        File dir = new File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "ClassNoteBot");
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, safeLabel + "_" + stamp + ".m4a");

        int sampleRate = cfg.integer("recording.sampleRate", 48000);
        int channels = cfg.integer("recording.channels", 1);
        int bitrate = cfg.integer("recording.bitrate", 64000);
        boolean ownUid = cfg.bool("captureOwnUidOnly", false);
        final double silenceThreshold = cfg.dbl("recording.silenceRmsThreshold", 90.0);

        startedAtMs = System.currentTimeMillis();
        lastLoudMs = startedAtMs;

        recorder = new AacRecorder(projection, out, sampleRate, channels, bitrate, ownUid,
                new AacRecorder.Listener() {
                    @Override
                    public void onLevel(double rms, long elapsedMs, long bytes) {
                        if (rms > silenceThreshold) lastLoudMs = System.currentTimeMillis();
                        long sec = elapsedMs / 1000;
                        String silent = (System.currentTimeMillis() - lastLoudMs) / 1000 + "s";
                        push(String.format(Locale.US,
                                "ضبط %02d:%02d | RMS %.0f | سکوت %s | %d KB",
                                sec / 60, sec % 60, rms, silent, bytes / 1024));
                    }

                    @Override
                    public void onError(String stage, Throwable t) {
                        log.log("recorder/" + stage, "recording error", t);
                        push("خطای ضبط: " + t.getMessage());
                    }

                    @Override
                    public void onFinished(File file, long durationMs) {
                        releaseWakeLock();
                        long kb = file.exists() ? file.length() / 1024 : 0;
                        log.log("recorder", "finished " + file.getName()
                                + " duration=" + durationMs + "ms size=" + kb + "KB");
                        Uri published = publishToMusic(file);
                        push("ذخیره شد: " + file.getName() + "  (" + kb + " KB)"
                                + (published != null ? "  → Music/ClassNoteBot" : ""));
                    }
                });

        recorder.start();
        log.log("recorder", "started " + out.getName()
                + " rate=" + sampleRate + " ch=" + channels + " br=" + bitrate
                + " ownUidOnly=" + ownUid);
        push("ضبط شروع شد…");
    }

    private void stopRecording() {
        if (recorder != null) {
            recorder.stop();
            recorder = null;
        }
        releaseWakeLock();
    }

    /** Copies the finished file into the shared Music/ClassNoteBot folder. */
    private Uri publishToMusic(File file) {
        if (!file.exists() || file.length() == 0) return null;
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
            log.log("publish", "could not copy to Music/ClassNoteBot", t);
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
            NotificationManager nm =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(NOTIF_ID, buildNotification(text));
            StatusListener l = statusListener;
            if (l != null) l.onStatus(text);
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
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .setContentIntent(pi)
                .build();
    }

    @Override
    public void onDestroy() {
        stopRecording();
        try { if (projection != null) projection.stop(); } catch (Throwable ignored) {}
        projection = null;
        instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
