package ir.classnotebot;

import android.app.Application;
import android.os.Process;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Catches fatal crashes before the process dies so BlueStacks does not look
 * "broken" with a blank screen and no clue. The stack is written to:
 *   Android/data/ir.classnotebot/files/crash-last.txt
 */
public class App extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                writeCrash(error);
            } catch (Throwable ignored) {
            }
            if (previous != null) {
                previous.uncaughtException(thread, error);
            } else {
                Process.killProcess(Process.myPid());
                System.exit(10);
            }
        });
        try {
            ErrorLog.get(this).log("app", "process start pid=" + Process.myPid());
        } catch (Throwable ignored) {
        }
    }

    private void writeCrash(Throwable error) {
        StringWriter sw = new StringWriter();
        error.printStackTrace(new PrintWriter(sw));
        String body = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())
                + "\n" + sw;
        Log.e("ClassNoteBot", "FATAL\n" + body);
        try {
            File dir = getExternalFilesDir(null);
            if (dir == null) dir = getFilesDir();
            File out = new File(dir, "crash-last.txt");
            FileOutputStream fos = new FileOutputStream(out, false);
            fos.write(body.getBytes("UTF-8"));
            fos.close();
        } catch (Throwable ignored) {
        }
        try {
            ErrorLog.get(this).log("crash", body);
        } catch (Throwable ignored) {
        }
    }
}
