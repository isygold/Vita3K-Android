package org.vita3k.emulator;

import android.content.Context;
import android.os.Environment;
import android.os.SystemClock;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Small persistent log used to diagnose Android lifecycle/teardown issues without logcat.
 *
 * The file is written to the public Download directory when possible so it can be read
 * with a normal file manager or Termux, with the app-specific external directory as a
 * fallback.
 */
public final class LifecycleLog {
    private static final String FILE_NAME = "vita3k_lifecycle.log";
    private static final long PROCESS_START = SystemClock.elapsedRealtime();
    private static final Object LOCK = new Object();

    private static volatile File logFile;

    private LifecycleLog() {
    }

    private static File chooseLogFile(Context context) {
        try {
            File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (downloads != null) {
                if (!downloads.exists()) {
                    downloads.mkdirs();
                }
                File candidate = new File(downloads, FILE_NAME);
                // Probe writability once so we fall back cleanly on scoped-storage devices.
                try (FileWriter writer = new FileWriter(candidate, true)) {
                    writer.write("");
                }
                return candidate;
            }
        } catch (Exception ignored) {
        }

        try {
            File dir = context.getExternalFilesDir(null);
            if (dir == null) {
                dir = context.getFilesDir();
            }
            if (dir != null) {
                if (!dir.exists()) {
                    dir.mkdirs();
                }
                return new File(dir, FILE_NAME);
            }
        } catch (Exception ignored) {
        }

        return null;
    }

    public static void init(Context context) {
        if (logFile != null || context == null) {
            return;
        }
        synchronized (LOCK) {
            if (logFile == null) {
                logFile = chooseLogFile(context.getApplicationContext());
            }
        }
    }

    public static void log(Context context, String event) {
        if (logFile == null) {
            init(context);
        }
        File file = logFile;
        if (file == null) {
            return;
        }

        String line = String.format(Locale.US, "%s +%dms %s\n",
                new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(new Date()),
                SystemClock.elapsedRealtime() - PROCESS_START,
                event);

        synchronized (LOCK) {
            try (FileWriter writer = new FileWriter(file, true)) {
                writer.write(line);
            } catch (IOException ignored) {
            }
        }
    }

    public static void log(String event) {
        log(null, event);
    }
}
