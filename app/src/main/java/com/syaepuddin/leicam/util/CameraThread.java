package com.syaepuddin.leicam.util;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;

import androidx.annotation.NonNull;

import java.util.concurrent.Executor;

public final class CameraThread {
    private final HandlerThread thread;
    private final Handler handler;
    private final Executor executor;
    private volatile boolean released = false;

    public CameraThread(@NonNull String name) {
        this.thread = new HandlerThread(name);
        this.thread.start();
        Looper looper = this.thread.getLooper();
        this.handler = new Handler(looper);
        this.executor = command -> {
            if (!released) {
                handler.post(command);
            }
        };
    }

    @NonNull
    public Handler getHandler() {
        return handler;
    }

    @NonNull
    public Executor getExecutor() {
        return executor;
    }

    public boolean isCurrentThread() {
        return Thread.currentThread() == thread;
    }

    public void post(@NonNull Runnable task) {
        if (!released) {
            handler.post(task);
        }
    }

    public void postDelayed(@NonNull Runnable task, long delayMs) {
        if (!released) {
            handler.postDelayed(task, delayMs);
        }
    }

    public void removeCallbacks(@NonNull Runnable task) {
        handler.removeCallbacks(task);
    }

    public void quitSafely() {
        released = true;
        handler.removeCallbacksAndMessages(null);
        thread.quitSafely();
    }
}
