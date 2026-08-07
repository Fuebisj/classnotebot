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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Holds the MediaProjection session and owns the recorder.
 *
 * Why this file is so defensive (BlueStacks, v2.4):
 *
 * A 30 minute class died at minute ~20 and afterwards the whole app refused to
 * start. Two user actions caused it:
 *   1. The recording consent was granted twice. The second consent replaced the
 *      live MediaProjection while the recorder was still bound to the old one,
 *      so the capture pipeline was writing into a dead session.
 *   2. The class times were edited, which rebuilt every weekly alarm. One of
 *      the rebuilt alarms fired in the middle of the running recording and
 *      asked for a brand new capture, killing the one in progress and leaving
 *      an unfinalised .m4a behind.
 *
 * The rules now are:
 *   - Only one capture session may exist. A second consent is ignored while a
 *     session is alive.
 *   - Only one recording may exist. A duplicate start is ignored; a start for a
 *     genuinely different class waits for the current file to be closed first.
 *   - stop() can only run once (finishing flag) and always finalises the file.
 *   - A watchdog checks every minute that the file is still growing and that
 *     there is free space, and closes the file safely instead of crashing.
 *   - A state file records that a session is open, so the next launch can clean
 *     up whatever a hard kill left behind.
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

    /** Hard ceiling for the graceful shutdown of a recorder. */
    private static final long FINISH_TIMEOUT_MS = 20000;

    /** Small pause between closing one file and opening the next one. */
    private static final long ROLL_GAP_MS = 1500;

    private static CaptureService instance;

    private MediaProjection projection;
    private MediaProjection.Callback projectionCallback;
    private AacRecorder recorder;
    private PowerManager.WakeLock wakeLock;
    private AppConfig cfg;
    private ErrorLog log;

    private final Handler main = new Handler(Looper.getMainLooper());

    private volatile String statusLine = "\u0633\u0631\u0648\u06cc\u0633 \u0641\u0639\u0627\u0644 \u0627\u0633\u062a";
    private volatile long lastLoudMs = 0;
    private volatile long startedAtMs = 0;
    private volatile long endAtMs = 0;
    private volatile long firstLoudMs = 0;
    private volatile boolean autoStopping = false;

    private volatile boolean discardOnFinish = false;
    private volatile boolean restartAfterFinish = false;
    private volatile boolean finishing = false;
    private volatile String lastLabel = "\u06a9\u0644\u0627\u0633";

    private volatile String pendingLabel = null;
    private volatile long pendingEndMs = 0;

    private volatile File activeFile;
    private long lastSizeSeen = -1;
    private int stalledChecks = 0;
    private long watchdogMs = 60000;
    private int watchdogStallLimit = 3;
    private long lowSpaceStopBytes = 300L * 1024 * 1024;
    private long lowSpaceWarnBytes = 1024L * 1024 * 1024;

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

    /**
     * True while a recording is running OR while its file is still being
     * closed. Nothing may touch the pipeline in that window.
     */
    public static boolean isBusy() {
        return instance != null
                && ((instance.recorder != null && instance.recorder.isRunning())
                || instance.finishing);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        try {
            cfg = AppConfig.load(this);
            log = ErrorLog.get(this);
            createChannel();
            readTuning();
            log.log("service", "onCreate");
            recoverAfterCrash();
            cleanupBrokenFiles();
        } catch (Throwable t) {
            LogFallback(t);
        }
    }

    private void readTuning() {
        try {
            watchdogMs = Math.max(20, cfg.integer("recording.watchdogSeconds", 60)) * 1000L;
            watchdogStallLimit = Math.max(2, cfg.integer("recording.watchdogStallChecks", 3));
            lowSpaceStopBytes = Math.max(50, cfg.integer("recording.minFreeSpaceStopMb", 300)) * 1024L * 1024L;
            lowSpaceWarnBytes = Math.max(100, cfg.integer("recording.minFreeSpaceWarnMb", 1024)) * 1024L * 1024L;
        } catch (Throwable ignored) {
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
            push("\u0633\u0631\u0648\u06cc\u0633 \u0628\u0639\u062f \u0627\u0632 \u0642\u0637\u0639 \u0634\u062f\u0646 \u0628\u0627\u0644\u0627 \u0622\u0645\u062f \u2014 \u0628\u0631\u0646\u0627\u0645\u0647 \u0631\u0627 \u0628\u0627\u0632 \u06a9\u0646\u06cc\u062f \u0648 \u0641\u0639\u0627\u0644\u200c\u0633\u0627\u0632\u06cc \u0636\u0628\u0637 \u0631\u0627 \u0628\u0632\u0646\u06cc\u062f");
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
                if (isBusy()) {
                    discardOnFinish = true;
                    if (log != null) log.log("recorder", "user asked to discard the current recording");
                    stopRecording();
                } else {
                    push("\u0636\u0628\u0637\u06cc \u062f\u0631 \u062c\u0631\u06cc\u0627\u0646 \u0646\u06cc\u0633\u062a");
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
            push("\u062e\u0637\u0627: " + t.getMessage());
            return START_NOT_STICKY;
        }

        // Keep sticky only while we actually hold a live projection/recording.
        return (projection != null || isBusy()) ? START_STICKY : START_NOT_STICKY;
    }

    private void rollOver(String label, long endMillis, boolean drop) throws Exception {
        String wanted = (label != null && !label.isEmpty()) ? label : lastLabel;

        if (isBusy()) {
            pendingLabel = wanted;
            pendingEndMs = endMillis;
            discardOnFinish = drop;
            restartAfterFinish = true;
            if (log != null) log.log("recorder", "rolling over, dropOld=" + drop + " newLabel=" + wanted);
            push(drop
                    ? "\u0628\u062e\u0634 \u0642\u0628\u0644\u06cc \u062d\u0630\u0641 \u0634\u062f \u2014 \u0636\u0628\u0637 \u062a\u0627\u0632\u0647 \u0627\u0632 \u0627\u06cc\u0646 \u0644\u062d\u0638\u0647"
                    : "\u062c\u0644\u0633\u0647\u0654 \u0642\u0628\u0644\u06cc \u0630\u062e\u06cc\u0631\u0647 \u0634\u062f \u2014 \u0636\u0628\u0637 \u062c\u0644\u0633\u0647\u0654 \u0628\u0639\u062f\u06cc \u0634\u0631\u0648\u0639 \u0645\u06cc\u200c\u0634\u0648\u062f");
            stopRecording();
        } else {
            startRecording(wanted, endMillis > 0 ? endMillis : endAtMs);
        }
    }

    private void initProjection(int resultCode, Intent data) {
        // Consent lock: one live session at a time. Granting the permission a
        // second time used to swap the projection under a running recorder and
        // take the whole process down with it.
        if (projection != null) {
            if (log != null) log.log("projection",
                    "consent granted again while a live session exists, keeping the old one");
            push(isBusy()
                    ? "\u0636\u0628\u0637 \u062f\u0631 \u062c\u0631\u06cc\u0627\u0646 \u0627\u0633\u062a \u2014 \u0627\u062c\u0627\u0632\u0647\u0654 \u0642\u0628\u0644\u06cc \u0647\u0645\u0686\u0646\u0627\u0646 \u0645\u0639\u062a\u0628\u0631 \u0627\u0633\u062a"
                    : "\u0627\u062c\u0627\u0632\u0647\u0654 \u0636\u0628\u0637 \u0627\u0632 \u0642\u0628\u0644 \u0641\u0639\u0627\u0644 \u0627\u0633\u062a \u2014 \u0646\u06cc\u0627\u0632\u06cc \u0628\u0647 \u062a\u0623\u06cc\u06cc\u062f \u062f\u0648\u0628\u0627\u0631\u0647 \u0646\u06cc\u0633\u062a");
            return;
        }

        if (data == null) {
            push("\u0627\u062c\u0627\u0632\u0647\u0654 \u0636\u0628\u0637 \u06af\u0631\u0641\u062a\u0647 \u0646\u0634\u062f");
            if (log != null) log.log("projection", "result data was null");
            return;
        }

        MediaProjectionManager mgr =
                (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        final MediaProjection p;
        try {
            p = mgr.getMediaProjection(resultCode, data);
        } catch (Throwable t) {
            push("\u0627\u062c\u0627\u0632\u0647\u0654 \u0636\u0628\u0637 \u06af\u0631\u0641\u062a\u0647 \u0646\u0634\u062f");
            if (log != null) log.log("projection", "getMediaProjection threw", t);
            return;
        }
        if (p == null) {
            push("\u0627\u062c\u0627\u0632\u0647\u0654 \u0636\u0628\u0637 \u06af\u0631\u0641\u062a\u0647 \u0646\u0634\u062f");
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
                push("\u0628\u0631\u0627\u06cc \u0627\u062f\u0627\u0645\u0647\u0654 \u0636\u0628\u0637 \u062e\u0648\u062f\u06a9\u0627\u0631\u060c \u0627\u062c\u0627\u0632\u0647\u0654 \u0636\u0628\u0637 \u0635\u062f\u0627 \u0631\u0627 \u062f\u0648\u0628\u0627\u0631\u0647 \u062a\u0623\u06cc\u06cc\u062f \u06a9\u0646\u06cc\u062f.");
            }
        };
        try {
            p.registerCallback(projectionCallback, main);
        } catch (Throwable t) {
            if (log != null) log.log("projection", "registerCallback failed", t);
        }

        if (log != null) log.log("projection", "MediaProjection acquired");
        push("\u0627\u062c\u0627\u0632\u0647\u0654 \u0636\u0628\u0637 \u0641\u0639\u0627\u0644 \u0627\u0633\u062a \u2014 \u0622\u0645\u0627\u062f\u0647\u0654 \u0636\u0628\u0637");
    }

    private void startRecording(String label, long endMillis) throws Exception {
        if (projection == null) {
            push("\u0627\u0628\u062a\u062f\u0627 \u062f\u06a9\u0645\u0647\u0654 \u0641\u0639\u0627\u0644\u200c\u0633\u0627\u0632\u06cc \u0636\u0628\u0637 \u0631\u0627 \u0628\u0632\u0646\u06cc\u062f");
            return;
        }

        // Single recording lock.
        if (isBusy()) {
            boolean sameClass = (label == null || label.isEmpty() || label.equals(lastLabel));
            boolean currentIsOver = endAtMs > 0 && System.currentTimeMillis() > endAtMs;
            if (sameClass && !currentIsOver) {
                if (log != null) log.log("recorder", "duplicate start ignored, recording already running");
                push("\u0636\u0628\u0637 \u0627\u0632 \u0642\u0628\u0644 \u062f\u0631 \u062c\u0631\u06cc\u0627\u0646 \u0627\u0633\u062a");
                return;
            }
            // A genuinely different class: close the current file first and let
            // onFinished start the next one. Never kill a live session.
            if (log != null) log.log("recorder",
                    "start requested for a different class while busy, queued after a safe finish");
            pendingLabel = (label == null || label.isEmpty()) ? lastLabel : label;
            pendingEndMs = endMillis;
            discardOnFinish = false;
            restartAfterFinish = true;
            push("\u062c\u0644\u0633\u0647\u0654 \u0642\u0628\u0644\u06cc \u062f\u0631 \u062d\u0627\u0644 \u0628\u0633\u062a\u0647 \u0634\u062f\u0646 \u0627\u0633\u062a \u2014 \u0636\u0628\u0637 \u0628\u0639\u062f\u06cc \u062e\u0648\u062f\u06a9\u0627\u0631 \u0634\u0631\u0648\u0639 \u0645\u06cc\u200c\u0634\u0648\u062f");
            stopRecording();
            return;
        }

        acquireWakeLock();

        if (label != null && !label.isEmpty()) lastLabel = label;
        String safeLabel = TextNormalizer.slug(lastLabel);
        String stamp = new SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(new Date());
        File dir = recordingDir();
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, safeLabel + "_" + stamp + ".m4a");

        long free = 0;
        try {
            free = dir.getUsableSpace();
        } catch (Throwable ignored) {
        }
        if (free > 0 && free < lowSpaceStopBytes) {
            releaseWakeLock();
            if (log != null) log.log("recorder", "refusing to start, free space " + (free / 1048576) + "MB");
            push("\u0641\u0636\u0627\u06cc \u062e\u0627\u0644\u06cc \u06a9\u0627\u0641\u06cc \u0646\u06cc\u0633\u062a (" + (free / 1048576)
                    + " MB) \u2014 \u0636\u0628\u0637 \u0634\u0631\u0648\u0639 \u0646\u0634\u062f");
            return;
        }
        if (free > 0 && free < lowSpaceWarnBytes && log != null) {
            log.log("recorder", "low free space at start: " + (free / 1048576) + "MB");
        }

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
        finishing = false;
        activeFile = out;

        markSessionOpen(out);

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
                                    "\u062f\u0631 \u0627\u0646\u062a\u0638\u0627\u0631 \u0635\u062f\u0627 %02d:%02d | RMS %.0f | %d KB",
                                    sec / 60, sec % 60, rms, bytes / 1024));
                        } else {
                            push(String.format(Locale.US,
                                    "\u0636\u0628\u0637 %02d:%02d | RMS %.0f | \u0633\u06a9\u0648\u062a %ds | %d KB",
                                    sec / 60, sec % 60, rms, silentMs / 1000, bytes / 1024));
                        }

                        if (autoStopping) return;

                        String why = null;
                        if (endAtMs > 0 && now > endAtMs + tolMs) {
                            why = "\u067e\u0627\u06cc\u0627\u0646 \u0632\u0645\u0627\u0646 \u06a9\u0644\u0627\u0633";
                        } else if (elapsedMs >= hardMs) {
                            why = "\u0633\u0642\u0641 \u0645\u062f\u062a \u0636\u0628\u0637";
                        } else if (firstLoudMs == 0 && elapsedMs >= waitHostMs) {
                            why = "\u0647\u06cc\u0686 \u0635\u062f\u0627\u06cc\u06cc \u0634\u0646\u06cc\u062f\u0647 \u0646\u0634\u062f";
                        } else if (firstLoudMs > 0
                                && elapsedMs >= silAfterMs && silentMs >= silStopMs) {
                            why = "\u0633\u06a9\u0648\u062a \u0637\u0648\u0644\u0627\u0646\u06cc";
                        }

                        if (why != null) {
                            autoStopping = true;
                            final String reason = why;
                            if (log != null) log.log("autostop", "stopping because " + reason);
                            main.post(() -> {
                                push("\u062a\u0648\u0642\u0641 \u062e\u0648\u062f\u06a9\u0627\u0631: " + reason);
                                stopRecording();
                            });
                        }
                    }

                    @Override
                    public void onError(String stage, Throwable t) {
                        if (log != null) log.log("recorder/" + stage, "recording error", t);
                        push("\u062e\u0637\u0627\u06cc \u0636\u0628\u0637: " + (t == null ? stage : t.getMessage()));
                    }

                    @Override
                    public void onFinished(File file, long durationMs) {
                        // From here on the pipeline is free again.
                        recorder = null;
                        activeFile = null;
                        finishing = false;
                        stopWatchdog();
                        markSessionClosed();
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
                            push("\u0636\u0628\u0637 \u062a\u0645\u0627\u0645 \u0634\u062f \u0648\u0644\u06cc \u0641\u0627\u06cc\u0644 \u0633\u0627\u062e\u062a\u0647 \u0646\u0634\u062f");
                        } else if (askedToDrop || (neverHeardAudio && discardIfNoAudio)) {
                            boolean deleted = file.delete();
                            if (log != null) log.log("recorder", "dropped file, deleted=" + deleted);
                            push(askedToDrop
                                    ? "\u0636\u0628\u0637 \u062d\u0630\u0641 \u0634\u062f (" + kb + " KB \u0646\u06af\u0647 \u062f\u0627\u0634\u062a\u0647 \u0646\u0634\u062f)"
                                    : "\u0647\u06cc\u0686 \u0635\u062f\u0627\u06cc\u06cc \u0634\u0646\u06cc\u062f\u0647 \u0646\u0634\u062f \u2014 \u0641\u0627\u06cc\u0644 \u062e\u0627\u0644\u06cc \u0646\u06af\u0647 \u062f\u0627\u0634\u062a\u0647 \u0646\u0634\u062f");
                        } else {
                            Uri published = publishToMusic(file);
                            if (published != null) {
                                boolean removed = file.delete();
                                if (log != null) log.log("recorder", "published and removed local copy=" + removed);
                                push("\u0630\u062e\u06cc\u0631\u0647 \u0634\u062f: " + file.getName() + "  (" + kb + " KB)"
                                        + "  \u2190 " + cfg.str("recording.outputFolder",
                                        "Music/ClassNoteBot"));
                            } else {
                                if (log != null) log.log("recorder", "publish failed, keeping the local copy");
                                push("\u0630\u062e\u06cc\u0631\u0647 \u0634\u062f \u0648\u0644\u06cc \u0641\u0642\u0637 \u062f\u0631 \u067e\u0648\u0634\u0647\u0654 \u062f\u0627\u062e\u0644\u06cc: "
                                        + file.getName() + "  (" + kb + " KB)");
                            }
                        }

                        if (restartAfterFinish) {
                            restartAfterFinish = false;
                            final String nextLabel = pendingLabel != null ? pendingLabel : lastLabel;
                            final long nextEnd = pendingEndMs > 0 ? pendingEndMs : endAtMs;
                            pendingLabel = null;
                            pendingEndMs = 0;
                            main.postDelayed(() -> {
                                try {
                                    startRecording(nextLabel, nextEnd);
                                } catch (Throwable t) {
                                    if (log != null) log.log("recorder", "restart failed", t);
                                    push("\u0634\u0631\u0648\u0639 \u0645\u062c\u062f\u062f \u0636\u0628\u0637 \u0646\u0627\u0645\u0648\u0641\u0642 \u0628\u0648\u062f: " + t.getMessage());
                                }
                            }, ROLL_GAP_MS);
                        } else {
                            // Any schedule change that arrived during the class
                            // is applied now, not in the middle of a recording.
                            main.post(() -> {
                                try {
                                    Scheduler.flushPending(CaptureService.this);
                                } catch (Throwable ignored) {
                                }
                            });
                        }
                    }
                });

        recorder.start();
        startWatchdog();
        if (log != null) log.log("recorder", "started " + out.getName()
                + " rate=" + sampleRate + " ch=" + channels + " br=" + bitrate
                + " ownUidOnly=" + ownUid + " endAt=" + endAtMs
                + " waitForHostMs=" + waitHostMs
                + " freeMb=" + (free / 1048576));
        push("\u0636\u0628\u0637 \u0634\u0631\u0648\u0639 \u0634\u062f\u2026");
    }

    /**
     * Asks the recorder to finish. Safe to call from anywhere and safe to call
     * twice: only the first call does anything, so an alarm and the user can
     * never race each other into a double stop().
     */
    private void stopRecording() {
        AacRecorder r = recorder;
        if (r == null) {
            finishing = false;
            stopWatchdog();
            releaseWakeLock();
            return;
        }
        if (finishing) {
            if (log != null) log.log("recorder", "stop ignored, the file is already being closed");
            return;
        }
        finishing = true;
        stopWatchdog();
        try {
            r.stop();
        } catch (Throwable t) {
            if (log != null) log.log("recorder", "stop failed", t);
            recorder = null;
            activeFile = null;
            finishing = false;
            markSessionClosed();
            releaseWakeLock();
            return;
        }
        // If the worker thread ever hangs, do not leave the app locked forever.
        main.postDelayed(() -> {
            if (finishing) {
                if (log != null) log.log("recorder", "finish timed out, releasing the pipeline");
                recorder = null;
                activeFile = null;
                finishing = false;
                markSessionClosed();
                releaseWakeLock();
            }
        }, FINISH_TIMEOUT_MS);
    }

    // ---------------- watchdog ----------------

    private final Runnable watchdogTask = new Runnable() {
        @Override
        public void run() {
            try {
                if (!isRecording() || finishing) return;

                File f = activeFile;
                long size = (f != null && f.exists()) ? f.length() : -1;

                long free = 0;
                try {
                    free = recordingDir().getUsableSpace();
                } catch (Throwable ignored) {
                }
                if (free > 0 && free < lowSpaceStopBytes) {
                    if (log != null) log.log("watchdog", "low space " + (free / 1048576) + "MB, closing safely");
                    push("\u0641\u0636\u0627\u06cc \u0630\u062e\u06cc\u0631\u0647\u200c\u0633\u0627\u0632\u06cc \u06a9\u0645 \u0634\u062f \u2014 \u0641\u0627\u06cc\u0644 \u0628\u0627 \u0627\u06cc\u0645\u0646\u06cc \u0628\u0633\u062a\u0647 \u0634\u062f");
                    stopRecording();
                    return;
                }

                if (size >= 0 && size == lastSizeSeen) {
                    stalledChecks++;
                    if (log != null) log.log("watchdog",
                            "file is not growing (" + stalledChecks + "/" + watchdogStallLimit + ")");
                    if (stalledChecks >= watchdogStallLimit) {
                        push("\u0636\u0628\u0637 \u067e\u0627\u0633\u062e \u0646\u0645\u06cc\u200c\u062f\u0647\u062f \u2014 \u0641\u0627\u06cc\u0644 \u0628\u0627 \u0627\u06cc\u0645\u0646\u06cc \u0628\u0633\u062a\u0647 \u0634\u062f");
                        stopRecording();
                        return;
                    }
                } else {
                    stalledChecks = 0;
                    lastSizeSeen = size;
                }

                main.postDelayed(this, watchdogMs);
            } catch (Throwable t) {
                if (log != null) log.log("watchdog", "check failed", t);
            }
        }
    };

    private void startWatchdog() {
        lastSizeSeen = -1;
        stalledChecks = 0;
        main.removeCallbacks(watchdogTask);
        main.postDelayed(watchdogTask, watchdogMs);
    }

    private void stopWatchdog() {
        main.removeCallbacks(watchdogTask);
    }

    // ---------------- crash recovery ----------------

    private File recordingDir() {
        return new File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "ClassNoteBot");
    }

    private File stateFile() {
        return new File(getExternalFilesDir(null), "recording-state.txt");
    }

    private void markSessionOpen(File out) {
        try {
            FileOutputStream fos = new FileOutputStream(stateFile());
            fos.write(out.getAbsolutePath().getBytes("UTF-8"));
            fos.close();
        } catch (Throwable ignored) {
        }
    }

    private void markSessionClosed() {
        try {
            File f = stateFile();
            if (f.exists()) f.delete();
        } catch (Throwable ignored) {
        }
    }

    /**
     * If the previous run died mid-recording, the state file is still there.
     * The half written .m4a has no moov atom and will not play, so it is kept
     * under a clearly marked name instead of silently sitting in the archive.
     */
    private void recoverAfterCrash() {
        try {
            File state = stateFile();
            if (!state.exists()) return;

            String path = readText(state).trim();
            state.delete();
            if (log != null) log.log("recovery", "previous session did not close cleanly: " + path);

            if (path.isEmpty()) return;
            File f = new File(path);
            if (!f.exists()) return;

            if (f.length() < 8192) {
                boolean deleted = f.delete();
                if (log != null) log.log("recovery", "empty leftover removed=" + deleted);
                return;
            }
            String name = f.getName();
            if (name.endsWith(".m4a")) name = name.substring(0, name.length() - 4);
            File broken = new File(f.getParentFile(), name + "_\u0646\u0627\u0642\u0635.m4a");
            boolean renamed = f.renameTo(broken);
            if (log != null) log.log("recovery", "leftover marked as incomplete=" + renamed);
            push("\u0636\u0628\u0637 \u0642\u0628\u0644\u06cc \u0646\u0627\u062a\u0645\u0627\u0645 \u0645\u0627\u0646\u062f \u2014 \u0641\u0627\u06cc\u0644 \u0646\u0627\u0642\u0635 \u0639\u0644\u0627\u0645\u062a\u200c\u06af\u0630\u0627\u0631\u06cc \u0634\u062f");
        } catch (Throwable t) {
            if (log != null) log.log("recovery", "could not recover the previous session", t);
        }
    }

    /** Removes zero byte files that a previous kill left in the archive. */
    private void cleanupBrokenFiles() {
        try {
            File dir = recordingDir();
            File[] files = dir.listFiles();
            if (files == null) return;
            int removed = 0;
            for (File f : files) {
                if (f.isFile() && f.getName().endsWith(".m4a") && f.length() == 0) {
                    if (f.delete()) removed++;
                }
            }
            if (removed > 0 && log != null) log.log("recovery", "removed " + removed + " empty files");
        } catch (Throwable ignored) {
        }
    }

    private String readText(File f) {
        try {
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    // ---------------- misc ----------------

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
                .setContentTitle("\u0631\u0628\u0627\u062a \u062c\u0632\u0648\u0647\u200c\u0646\u0648\u06cc\u0633")
                .setContentText(text == null ? "" : text)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .setContentIntent(pi)
                .build();
    }

    @Override
    public void onDestroy() {
        try {
            stopWatchdog();
        } catch (Throwable ignored) {
        }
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
