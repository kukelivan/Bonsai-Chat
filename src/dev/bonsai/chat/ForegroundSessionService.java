package dev.bonsai.chat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Only elevated while the user has a model or API session open. Lives with the API gateway. */
public final class ForegroundSessionService extends Service {
    private static final String PREFS = "engine_settings";
    private static final String KEY = "keep_running_in_background";
    private static final String CHANNEL = "active_bonsai_session";
    private static final String DISABLE = "dev.bonsai.chat.DISABLE_BACKGROUND_SESSION";
    private static final int NOTICE = 4875;
    // Accessed from the main looper by both the Activity and this service.
    private static boolean requested;

    static boolean supported() {
        return Build.VERSION.SDK_INT >= 35;
    }

    static boolean enabled(Context context) {
        return supported() && context.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY, false);
    }

    static void setEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY, enabled).apply();
    }

    static void startIfNeeded(Context context) {
        if (requested || !enabled(context)) return;
        context.startForegroundService(new Intent(context, ForegroundSessionService.class));
        requested = true;
    }

    static void stopIfNeeded(Context context) {
        if (!requested) return;
        requested = false;
        context.stopService(new Intent(context, ForegroundSessionService.class));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && DISABLE.equals(intent.getAction())) {
            setEnabled(this, false);
            requested = false;
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!supported()) {
            requested = false;
            stopSelf();
            return START_NOT_STICKY;
        }
        NotificationManager manager = getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Активная сессия Bonsai", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Работа модели и локального API в фоне");
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);

        Intent launch = new Intent(this, ChatActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open = PendingIntent.getActivity(this, 1, launch, pendingFlags);
        PendingIntent disable = PendingIntent.getService(this, 2,
                new Intent(this, ForegroundSessionService.class).setAction(DISABLE), pendingFlags);
        Notification notification = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
                .setContentTitle("Bonsai Chat работает в фоне")
                .setContentText("Активная модель или локальный API")
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(new Notification.Action.Builder(null, "Отключить фон", disable).build())
                .build();
        startForeground(NOTICE, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        requested = true;
        if (!enabled(this)) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            requested = false;
        }
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public void onDestroy() {
        requested = false;
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
