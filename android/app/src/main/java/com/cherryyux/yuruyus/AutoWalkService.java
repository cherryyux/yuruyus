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
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.SystemClock;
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
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/**
 * Records a walk, run or bike ride with GPS while the app is closed. Started when Android
 * detects the activity, finished after a few minutes without it. Finished activities wait
 * in AutoWalk's pending list until the app imports them.
 */
public class AutoWalkService extends Service implements SensorEventListener {
    static final String ACTION_ACTIVE = "com.cherryyux.yuruyus.AUTO_ACTIVE";
    static final String ACTION_IDLE = "com.cherryyux.yuruyus.AUTO_IDLE";
    static final String ACTION_STOP = "com.cherryyux.yuruyus.AUTO_STOP";
    static final String EXTRA_TYPE = "type";
    private static final String TAG = "YuruyusAuto";
    private static final String CHANNEL = "auto_walk";
    private static final int NOTIF_ID = 4711;
    private static final long IDLE_MS = 3 * 60 * 1000L;     // activity stopped for 3 min -> finish
    private static final long NO_MOVE_MS = 4 * 60 * 1000L;  // no GPS movement for 4 min -> finish
    private static final long MIN_TIME_MS = 3 * 60 * 1000L;
    static final int CARDIO_SPM = 100; // steps per minute counted as cardio (moderate intensity)

    static volatile boolean running = false;
    static volatile long sStart = 0;
    static volatile double sDist = 0;
    static volatile long sLastMove = 0;
    static volatile String sType = "walk";

    private FusedLocationProviderClient fused;
    private LocationCallback callback;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<double[]> points = new ArrayList<>(); // lat, lon, time ms
    private double[] last;
    private double dist;
    private long start, lastMove, idleSince;
    private volatile float rawStart = -1f;
    private String type = "walk";
    private boolean finishing = false;
    // Steps per minute of the activity, to count the minutes spent at cardio pace
    private final HashMap<Long, Double> minuteSteps = new HashMap<>();
    private float lastStepRaw = -1f;
    private SensorManager sensors;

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

    static boolean isBike(String t) { return "bike".equals(t); }

    private static String label(String t) {
        if (isBike(t)) return "Bisiklet sürüşü";
        if ("run".equals(t)) return "Koşu";
        return "Yürüyüş";
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_ACTIVE : intent.getAction();
        String t = intent == null ? null : intent.getStringExtra(EXTRA_TYPE);
        if (ACTION_STOP.equals(action)) {
            if (running) finish(); else stopSelf();
            return START_NOT_STICKY;
        }
        if (!running) {
            if (ACTION_IDLE.equals(action)) { stopSelf(); return START_NOT_STICKY; }
            begin(t == null ? "walk" : t);
        } else if (ACTION_IDLE.equals(action)) {
            if (idleSince == 0) idleSince = System.currentTimeMillis();
        } else {
            idleSince = 0;
            // Switching between being on foot and riding a bike starts a new activity
            if (t != null && isBike(t) != isBike(type) && !finishing) split(t);
        }
        return START_STICKY;
    }

    private void begin(String t) {
        createChannel();
        type = t;
        try {
            int fgType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ? ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION : 0;
            ServiceCompat.startForeground(this, NOTIF_ID, buildNotification("Algılandı, kayıt başladı"), fgType);
        } catch (Exception e) {
            Log.w(TAG, "startForeground not allowed", e);
            stopSelf();
            return;
        }
        running = true;
        finishing = false;
        long now = System.currentTimeMillis();
        if (!restore(now)) {
            resetFor(t, now);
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
        publish();
        startLocation();
        startSteps();
        handler.removeCallbacks(check);
        handler.postDelayed(check, 30_000);
    }

    private void startSteps() {
        sensors = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        Sensor s = sensors == null ? null : sensors.getDefaultSensor(Sensor.TYPE_STEP_COUNTER);
        if (s != null) sensors.registerListener(this, s, SensorManager.SENSOR_DELAY_NORMAL);
    }

    private void stopSteps() {
        if (sensors != null) sensors.unregisterListener(this);
        sensors = null;
    }

    @Override
    public void onSensorChanged(SensorEvent e) {
        float raw = e.values[0];
        long when = System.currentTimeMillis() - (SystemClock.elapsedRealtimeNanos() - e.timestamp) / 1_000_000L;
        if (lastStepRaw >= 0 && raw >= lastStepRaw && when >= start) {
            long minute = (when - start) / 60000L;
            Double prev = minuteSteps.get(minute);
            minuteSteps.put(minute, (prev == null ? 0 : prev) + (raw - lastStepRaw));
        }
        lastStepRaw = raw;
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    private int cardioMinutes() {
        int n = 0;
        for (Double v : minuteSteps.values()) if (v != null && v >= CARDIO_SPM) n++;
        return n;
    }

    private void resetFor(String t, long now) {
        type = t;
        minuteSteps.clear();
        start = now;
        lastMove = now;
        dist = 0;
        points.clear();
        last = null;
    }

    private void publish() {
        sStart = start;
        sDist = dist;
        sLastMove = lastMove;
        sType = type;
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

    static double haversine(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1), dLon = Math.toRadians(lon2 - lon1);
        double s = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.pow(Math.sin(dLon / 2), 2);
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
        double d = haversine(last[0], last[1], p[0], p[1]);
        double dt = Math.max(1, (p[2] - last[2]) / 1000.0);
        if (d < Math.max(4, acc * 0.4)) return;
        double maxSpeed = isBike(type) ? 20 : 7; // m/s; faster means a GPS jump or a vehicle
        if (d / dt > maxSpeed) return;
        dist += d;
        points.add(p);
        last = p;
        lastMove = System.currentTimeMillis();
        publish();
    }

    /** Snapshot of one finished activity, saved on a background thread. */
    private static final class Snap {
        String type;
        long start, end;
        double dist;
        float rawStart;
        int cardio;
        List<double[]> pts;
    }

    private Snap snapshot() {
        Snap s = new Snap();
        s.type = type;
        s.start = start;
        s.end = lastMove;
        s.dist = dist;
        s.rawStart = rawStart;
        s.cardio = isBike(type) ? 0 : cardioMinutes();
        s.pts = new ArrayList<>(points);
        return s;
    }

    /** Saves the snapshot if it was long enough. Returns the step-counter value it read (or -1). */
    private static float save(Context ctx, Snap s) {
        float r1 = StepStore.readBlocking(ctx, 3000);
        if (r1 >= 0) StepStore.record(ctx, r1);
        double minDist = isBike(s.type) ? 1000 : 250;
        try {
            if (s.dist >= minDist && s.end - s.start >= MIN_TIME_MS && s.pts.size() > 1) {
                long steps = isBike(s.type) ? 0
                        : (s.rawStart >= 0 && r1 >= s.rawStart) ? Math.round(r1 - s.rawStart) : Math.round(s.dist / 0.7);
                JSONArray seg = new JSONArray();
                for (double[] p : s.pts) {
                    JSONArray q = new JSONArray();
                    q.put(Math.round(p[0] * 1e6) / 1e6);
                    q.put(Math.round(p[1] * 1e6) / 1e6);
                    q.put(Math.max(0, Math.round((p[2] - s.start) / 1000.0)));
                    seg.put(q);
                }
                JSONArray segs = new JSONArray();
                segs.put(seg);
                JSONObject w = new JSONObject();
                w.put("id", Long.toString(s.start, 36));
                w.put("type", s.type);
                w.put("start", s.start);
                w.put("end", s.end);
                w.put("dist", Math.round(s.dist));
                w.put("sec", Math.round((s.end - s.start) / 1000.0));
                w.put("steps", steps);
                w.put("src", "sensor");
                w.put("segs", segs);
                w.put("fav", false);
                w.put("auto", true);
                if (!isBike(s.type)) w.put("cardio", s.cardio);
                AutoWalk.addPending(ctx, w);
            }
        } catch (Exception e) {
            Log.w(TAG, "could not save activity", e);
        }
        return r1;
    }

    /** Ends the current activity and immediately starts recording a new one of another type. */
    private void split(String newType) {
        final Snap s = snapshot();
        final Context ctx = getApplicationContext();
        resetFor(newType, System.currentTimeMillis());
        rawStart = -1f;
        publish();
        notifyProgress();
        new Thread(() -> {
            float r1 = save(ctx, s);
            if (r1 >= 0) rawStart = r1;
        }).start();
    }

    private void finish() {
        if (finishing) return;
        finishing = true;
        handler.removeCallbacks(check);
        if (fused != null && callback != null) fused.removeLocationUpdates(callback);
        stopSteps();
        final Context ctx = getApplicationContext();
        final Snap s = snapshot();
        new Thread(() -> {
            save(ctx, s);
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

    /* Keep progress on disk so a restart of the service does not lose the activity. */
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
                    .putFloat("rawStart", rawStart).putString("type", type).putString("points", a.toString()).apply();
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
        type = s.getString("type", type);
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
                NotificationChannel ch = new NotificationChannel(CHANNEL, "Otomatik aktivite kaydı", NotificationManager.IMPORTANCE_LOW);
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
                .setColor(0xFFC026D3)
                .setContentTitle(label(type) + " otomatik kaydediliyor")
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
        stopSteps();
        if (fused != null && callback != null && !finishing) {
            fused.removeLocationUpdates(callback);
            persist();
        }
        running = false;
        super.onDestroy();
    }
}
