package com.syaepuddin.leicam.util;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public final class RangefinderLogger {
    private static final String TAG = "RangefinderCam";
    private static final long MAX_LOG_BYTES = 512 * 1024;
    private final File logFile;
    private final Object lock = new Object();
    private final SimpleDateFormat timeFormat =
            new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US);

    public RangefinderLogger(@NonNull Context context) {
        File dir = new File(context.getFilesDir(), "logs");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        this.logFile = new File(dir, "rangefinder_cam.log");
    }

    public void i(@NonNull String component, @NonNull String message) {
        Log.i(TAG, "[" + component + "] " + message);
        append("I", component, message);
    }

    public void w(@NonNull String component, @NonNull String message) {
        Log.w(TAG, "[" + component + "] " + message);
        append("W", component, message);
    }

    public void e(@NonNull String component, @NonNull String message, @Nullable Throwable error) {
        if (error != null) {
            Log.e(TAG, "[" + component + "] " + message, error);
            append("E", component, message + " | " + error.getClass().getSimpleName() + ": " + error.getMessage());
        } else {
            Log.e(TAG, "[" + component + "] " + message);
            append("E", component, message);
        }
    }

    private void append(@NonNull String level, @NonNull String component, @NonNull String message) {
        synchronized (lock) {
            rotateIfNeeded();
            String line = timeFormat.format(new Date())
                    + " " + level + "/" + component + ": " + message + "\n";
            try (FileOutputStream fos = new FileOutputStream(logFile, true)) {
                fos.write(line.getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // Keep camera operations resilient even if log write fails
            }
        }
    }

    private void rotateIfNeeded() {
        if (logFile.exists() && logFile.length() > MAX_LOG_BYTES) {
            File backup = new File(logFile.getParentFile(), "rangefinder_cam.prev.log");
            if (backup.exists()) {
                //noinspection ResultOfMethodCallIgnored
                backup.delete();
            }
            //noinspection ResultOfMethodCallIgnored
            logFile.renameTo(backup);
        }
    }

    @NonNull
    public File getLogFile() {
        return logFile;
    }

    @NonNull
    public String readRecentLines(int maxLines) {
        synchronized (lock) {
            if (!logFile.exists()) {
                return "(log empty)";
            }
            List<String> lines = new ArrayList<>();
            try (BufferedReader reader = new BufferedReader(new FileReader(logFile, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    lines.add(line);
                }
            } catch (IOException e) {
                return "Failed to read log: " + e.getMessage();
            }
            int start = Math.max(0, lines.size() - maxLines);
            StringBuilder sb = new StringBuilder();
            for (int i = start; i < lines.size(); i++) {
                sb.append(lines.get(i)).append('\n');
            }
            return sb.toString();
        }
    }
}
