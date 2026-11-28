package com.cherryyux.yuruyus;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;

import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationCallback;
import com.google.android.gms.location.LocationRequest;
import com.google.android.gms.location.LocationResult;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Records a walk with GPS while the app is closed. Started when Android detects walking,
 * finished after a few minutes without walking. Finished walks wait in AutoWalk's pending
 * list until the app imports them.
 */
public class AutoWalkService extends Service {
    static final String ACTION_ACTIVE = "com.cherryyux.yuruyus.AUTO_ACTIVE";
    static final String ACTION_IDLE = "com.cherryyux.yuruyus.AUTO_IDLE";
    static final String ACTION_STOP = "com.cherryyux.yuruyus.AUTO_STOP";
    private static final String TAG = "YuruyusAuto";
    private static final String CHANNEL = "auto_walk";
    private static final int NOTIF_ID = 4711;
    private static final long IDLE_MS = 3 * 60 * 1000L;     // stopped walking for 3 min -> finish
    private static final long NO_MOVE_MS = 4 * 60 * 1000L;  // no GPS movement for 4 min -> finish
    private static final double MIN_DIST_M = 250;
    private static final long MIN_TIME_MS = 3 * 60 * 1000L;

    static volatile boolean running = false;
    static volatile long sStart = 0;
    static volatile double sDist = 0;
    static volatile long sLastMove = 0;

    private FusedLocationProviderClient fused;
    private LocationCallback callback;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<double[]> points = new ArrayList<>(); // lat, lon, time ms
    private double[] last;
    private double dist;
    private long start, lastMove, idleSince;
    private volatile float rawStart = -1f;
    private boolean finishing = false;

    private final Runnable check = new Runnable() {
        @Override
        public void run() {
            if (!running || finishing) return;
            long now = System.currentTimeMillis();
            if ((idleSince > 0 && now - idleSince > IDLE_MS) || now - lastMove > NO_MOVE_MS) {
                finish();
                return;
            }
            persist();
            notifyProgress();
            handler.postDelayed(this, 30_000);
        }
    };

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_ACTIVE : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            if (running) finish(); else stopSelf();
            return START_NOT_STICKY;
        }
        if (!running) {
            if (ACTION_IDLE.equals(action)) { stopSelf(); return START_NOT_STICKY; }
            begin();
        } else if (ACTION_IDLE.equals(action)) {
            if (idleSince == 0) idleSince = System.currentTimeMillis();
        } else {
            idleSince = 0;
        }
        return START_STICKY;
    }

    private void begin() {
        createChannel();
        try {
            int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ? ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION : 0;
            ServiceCompat.startForeground(this, NOTIF_ID, buildNotification("Yürüyüş algılandı, kayıt başladı"), type);
        } catch (Exception e) {
            Log.w(TAG, "startForeground not allowed", e);
            stopSelf();
            return;
        }
        running = true;
        finishing = false;
        long now = System.currentTimeMillis();
        if (!restore(now)) {
            start = now;
            lastMove = now;
            dist = 0;
            points.clear();
            last = null;
            final Context ctx = getApplicationContext();
            new Thread(() -> {
                float r = StepStore.readBlocking(ctx, 8000);
                if (r >= 0) {
                    StepStore.record(ctx, r);
                    rawStart = r;
                }
            }).start();
        }
        idleSince = 0;
        sStart = start;
        sDist = dist;
        sLastMove = lastMove;
        startLocation();
        handler.removeCallbacks(check);
        handler.postDelayed(check, 30_000);
    }

    @SuppressLint("MissingPermission")
    private void startLocation() {
        fused = LocationServices.getFusedLocationProviderClient(this);
        LocationRequest req = new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 2000)
                .setMinUpdateIntervalMillis(1000)
                .build();
        callback = new LocationCallback() {
            @Override
            public void onLocationResult(@NonNull LocationResult result) {
                for (Location l : result.getLocations()) onLocation(l);
            }
        };
        try {
            fused.requestLocationUpdates(req, callback, Looper.getMainLooper());
        } catch (SecurityException e) {
            Log.w(TAG, "no location permission", e);
            finish();
        }
    }

    private static double haversine(double[] a, double[] b) {
        double dLat = Math.toRadians(b[0] - a[0]), dLon = Math.toRadians(b[1] - a[1]);
        double s = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(a[0])) * Math.cos(Math.toRadians(b[0])) * Math.pow(Math.sin(dLon / 2), 2);
        return 2 * 6371000 * Math.asin(Math.min(1, Math.sqrt(s)));
    }

    private void onLocation(Location l) {
        if (finishing) return;
        float acc = l.hasAccuracy() ? l.getAccuracy() : 50f;
        if (acc > 35) return;
        double[] p = {l.getLatitude(), l.getLongitude(), (double) l.getTime()};
        if (last == null) {
            points.add(p);
            last = p;
            return;
        }
        double d = haversine(last, p);
        double dt = Math.max(1, (p[2] - last[2]) / 1000.0);
        if (d < Math.max(4, acc * 0.4)) return;
        if (d / dt > 4.5) return; // GPS jump or vehicle
        dist += d;
        points.add(p);
        last = p;
        lastMove = System.currentTimeMillis();
        sDist = dist;
        sLastMove = lastMove;
    }

    private void finish() {
        if (finishing) return;
        finishing = true;
        handler.removeCallbacks(check);
        if (fused != null && callback != null) fused.removeLocationUpdates(callback);
        final Context ctx = getApplicationContext();
        final long end = lastMove;
        final double d = dist;
        final long st = start;
        final float r0 = rawStart;
        final List<double[]> pts = new ArrayList<>(points);
        new Thread(() -> {
            try {
                if (d >= MIN_DIST_M && end - st >= MIN_TIME_MS && pts.size() > 1) {
                    float r1 = StepStore.readBlocking(ctx, 3000);
                    if (r1 >= 0) StepStore.record(ctx, r1);
                    long steps = (r0 >= 0 && r1 >= r0) ? Math.round(r1 - r0) : Math.round(d / 0.7);
                    JSONArray seg = new JSONArray();
                    for (double[] p : pts) {
                        JSONArray q = new JSONArray();
                        q.put(Math.round(p[0] * 1e6) / 1e6);
                        q.put(Math.round(p[1] * 1e6) / 1e6);
                        q.put(Math.max(0, Math.round((p[2] - st) / 1000.0)));
                        seg.put(q);
                    }
                    JSONArray segs = new JSONArray();
                    segs.put(seg);
                    JSONObject w = new JSONObject();
                    w.put("id", Long.toString(st, 36));
                    w.put("start", st);
                    w.put("end", end);
                    w.put("dist", Math.round(d));
                    w.put("sec", Math.round((end - st) / 1000.0));
                    w.put("steps", steps);
                    w.put("src", "sensor");
                    w.put("segs", segs);
                    w.put("fav", false);
                    w.put("auto", true);
                    AutoWalk.addPending(ctx, w);
                }
            } catch (Exception e) {
                Log.w(TAG, "could not save walk", e);
            }
            clearPersisted();
            handler.post(() -> {
                running = false;
                sStart = 0;
                sDist = 0;
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
                stopSelf();
            });
        }).start();
    }

    /* Keep progress on disk so a restart of the service does not lose the walk. */
    private SharedPreferences store() {
        return getApplicationContext().getSharedPreferences("yuruyus_auto_current", Context.MODE_PRIVATE);
    }

    private void persist() {
        try {
            JSONArray a = new JSONArray();
            for (double[] p : points) {
                JSONArray q = new JSONArray();
                q.put(p[0]);
                q.put(p[1]);
                q.put(p[2]);
                a.put(q);
            }
            store().edit().putLong("start", start).putLong("lastMove", lastMove).putFloat("dist", (float) dist)
                    .putFloat("rawStart", rawStart).putString("points", a.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    private boolean restore(long now) {
        SharedPreferences s = store();
        long st = s.getLong("start", 0);
        long lm = s.getLong("lastMove", 0);
        if (st == 0 || now - lm > NO_MOVE_MS * 2) {
            clearPersisted();
            return false;
        }
        try {
            JSONArray a = new JSONArray(s.getString("points", "[]"));
            points.clear();
            for (int i = 0; i < a.length(); i++) {
                JSONArray q = a.getJSONArray(i);
                points.add(new double[]{q.getDouble(0), q.getDouble(1), q.getDouble(2)});
            }
        } catch (Exception e) {
            return false;
        }
        start = st;
        lastMove = lm;
        dist = s.getFloat("dist", 0f);
        rawStart = s.getFloat("rawStart", -1f);
        last = points.isEmpty() ? null : points.get(points.size() - 1);
        return true;
    }

    private void clearPersisted() {
        store().edit().clear().apply();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "Otomatik yürüyüş kaydı", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private Notification buildNotification(String text) {
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 1, open, piFlags);
        Intent stop = new Intent(this, AutoWalkService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 2, stop, piFlags);
        return new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_walk)
                .setColor(0xFFC8201A)
                .setContentTitle("Yürüyüş otomatik kaydediliyor")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPi)
                .addAction(0, "Bitir", stopPi)
                .build();
    }

    private void notifyProgress() {
        long min = (System.currentTimeMillis() - start) / 60000L;
        String text = String.format(Locale.forLanguageTag("tr-TR"), "%.2f km · %d dk", dist / 1000.0, min);
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIF_ID, buildNotification(text));
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(check);
        if (fused != null && callback != null && !finishing) {
            fused.removeLocationUpdates(callback);
            persist();
        }
        running = false;
        super.onDestroy();
    }
}
