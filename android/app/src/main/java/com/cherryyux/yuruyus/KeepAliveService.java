package com.cherryyux.yuruyus;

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
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

/**
 * Keeps the app awake during an activity when GPS is not running (no location permission,
 * location turned off, or an activity without GPS). Without it Android may freeze the app
 * in the background and the live step count, rhythm and cardio minutes would pause.
 * The step sensor itself never needs GPS.
 */
public class KeepAliveService extends Service {
    static final String ACTION_START = "com.cherryyux.yuruyus.KEEP_START";
    static final String ACTION_STOP = "com.cherryyux.yuruyus.KEEP_STOP";
    private static final String CHANNEL = "activity";
    private static final int NOTIF_ID = 4714;
    static volatile boolean running = false;

    static void start(Context c, String title) {
        Intent i = new Intent(c.getApplicationContext(), KeepAliveService.class).setAction(ACTION_START).putExtra("title", title);
        try {
            ContextCompat.startForegroundService(c.getApplicationContext(), i);
        } catch (Exception e) {
            Log.w("YuruyusKeep", "could not start", e);
        }
    }

    static void stop(Context c) {
        if (!running) return;
        try {
            c.getApplicationContext().startService(new Intent(c.getApplicationContext(), KeepAliveService.class).setAction(ACTION_STOP));
        } catch (Exception e) {
            c.getApplicationContext().stopService(new Intent(c.getApplicationContext(), KeepAliveService.class));
        }
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            running = false;
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        String title = intent.getStringExtra("title");
        try {
            int type = Build.VERSION.SDK_INT >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH : 0;
            ServiceCompat.startForeground(this, NOTIF_ID, notification(title == null ? "Aktivite kaydediliyor" : title), type);
            running = true;
        } catch (Exception e) {
            Log.w("YuruyusKeep", "startForeground not allowed", e);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        super.onDestroy();
    }

    private Notification notification(String title) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "Aktivite kaydı", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
        PendingIntent open = PendingIntent.getActivity(this, 7,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_walk)
                .setColor(0xFFC026D3)
                .setContentTitle(title)
                .setContentText("Süre, adım ve ritim kaydediliyor.")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .build();
    }
}
