package com.syaepuddin.leicam.camera;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import com.syaepuddin.leicam.R;

public final class RecordingForegroundService extends Service {
    private static final String CHANNEL_ID = "rangefinder_recording_channel";
    private static final int NOTIFICATION_ID = 1101;
    private static final String ACTION_START = "com.syaepuddin.leicam.action.START_REC_FGS";
    private static final String ACTION_STOP = "com.syaepuddin.leicam.action.STOP_REC_FGS";

    public static void start(@NonNull Context context) {
        Intent intent = new Intent(context, RecordingForegroundService.class);
        intent.setAction(ACTION_START);
        ContextCompat.startForegroundService(context, intent);
    }

    public static void stop(@NonNull Context context) {
        Intent intent = new Intent(context, RecordingForegroundService.class);
        intent.setAction(ACTION_STOP);
        context.stopService(intent);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel();
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }

        Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setContentTitle(getString(R.string.notif_recording_title))
                .setContentText(getString(R.string.notif_recording_text))
                .setOngoing(true)
                .setSilent(true)
                .build();

        ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA | ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        );
        return START_NOT_STICKY;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void ensureChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notif_channel_recording),
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setSound(null, null);
            nm.createNotificationChannel(channel);
        }
    }
}
