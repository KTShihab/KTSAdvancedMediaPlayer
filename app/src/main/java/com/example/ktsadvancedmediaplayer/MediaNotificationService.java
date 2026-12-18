package com.example.ktsadvancedmediaplayer;

import android.app.Notification;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.session.MediaSession;
import android.os.Build;
import android.os.IBinder;
import androidx.annotation.Nullable;

public class MediaNotificationService extends Service {
    public static final String ACTION_UPDATE = "com.example.ktsadvancedmediaplayer.action.UPDATE_NOTIF";
    public static final String ACTION_STOP = "com.example.ktsadvancedmediaplayer.action.STOP_NOTIF";
    public static final String EXTRA_TITLE = "extra_title";
    public static final String EXTRA_SUBTITLE = "extra_subtitle";
    public static final String EXTRA_IS_PLAYING = "extra_is_playing";
    public static final String EXTRA_TOKEN = "extra_token";

    private static volatile boolean foregroundActive = false;
    private MediaNotificationManager notificationManager;

    public static boolean isForegroundActive() {
        return foregroundActive;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        notificationManager = new MediaNotificationManager(this);
    }

    private void startForegroundCompat(Notification notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                    MediaNotificationManager.NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            );
        } else {
            startForeground(MediaNotificationManager.NOTIFICATION_ID, notification);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (notificationManager == null) {
            notificationManager = new MediaNotificationManager(this);
        }

        if (intent == null) {
            try {
                Notification fallback = notificationManager.buildNotification(null, "KTS Advanced Media Player", "", false);
                startForegroundCompat(fallback);
            } catch (Throwable ignored) {}
            stopSelfSafely();
            return START_NOT_STICKY;
        }

        String action = intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopSelfSafely();
            return START_NOT_STICKY;
        }

        String title = intent.getStringExtra(EXTRA_TITLE);
        String subtitle = intent.getStringExtra(EXTRA_SUBTITLE);
        boolean isPlaying = intent.getBooleanExtra(EXTRA_IS_PLAYING, false);
        MediaSession.Token token = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                ? intent.getParcelableExtra(EXTRA_TOKEN, MediaSession.Token.class)
                : intent.getParcelableExtra(EXTRA_TOKEN);

        Notification notification = notificationManager.buildNotification(token, title, subtitle, isPlaying);

        try {
            startForegroundCompat(notification);
            foregroundActive = true;
        } catch (Throwable t) {
            foregroundActive = false;
            try {
                notificationManager.showNotificationDirectly(notification);
            } catch (Throwable ignored) {}
            // Never leave an un-foregrounded service started via startForegroundService alive past the FGS timeout.
            try {
                stopSelf();
            } catch (Throwable ignored) {}
            return START_NOT_STICKY;
        }

        try {
            if (AudioRoutingManager.getInstance().isAudioSeparationEnabled(this)) {
                AudioRoutingManager.getInstance().ensureAudioSeparationStable();
            }
        } catch (Throwable ignored) {}

        return START_NOT_STICKY;
    }

    private void stopSelfSafely() {
        foregroundActive = false;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Throwable ignored) {}
        if (notificationManager != null) {
            notificationManager.cancelNotification();
        }
        try {
            stopSelf();
        } catch (Throwable ignored) {}
    }

    @Override
    public void onTimeout(int startId) {
        stopSelfSafely();
    }

    @Override
    public void onTimeout(int startId, int fgsType) {
        stopSelfSafely();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        foregroundActive = false;
        if (notificationManager != null) {
            notificationManager.cancelNotification();
        }
        super.onDestroy();
    }
}
