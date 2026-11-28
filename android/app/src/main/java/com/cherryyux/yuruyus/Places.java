package com.cherryyux.yuruyus;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.location.Location;
import android.os.Build;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import com.google.android.gms.location.CurrentLocationRequest;
import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Notices places where the person stays a while. When the phone goes still we take one
 * location fix and remember it as a "candidate". Moving away and going still somewhere else
 * closes the candidate; if it lasted long enough it becomes a "stay" the app imports.
 * While still at an unknown place past the threshold, a notification asks to save it.
 */
final class Places {
    private static final String TAG = "YuruyusPlaces";
    private static final String PREFS = "yuruyus_places";
    private static final String CHANNEL = "places";
    private static final int NOTIF_ID = 4712;
    static final double SAME_PLACE_M = 150;

    private Places() {}

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean enabled(Context c) { return prefs(c).getBoolean("enabled", false); }

    static int minMinutes(Context c) { return prefs(c).getInt("minMinutes", 15); }

    static void configure(Context c, boolean enabled, int minMinutes, String placesJson) {
        prefs(c).edit().putBoolean("enabled", enabled).putInt("minMinutes", Math.max(5, minMinutes))
                .putString("places", placesJson == null ? "[]" : placesJson).apply();
    }

    private static JSONObject candidate(SharedPreferences p) {
        try {
            String s = p.getString("cand", null);
            return s == null ? null : new JSONObject(s);
        } catch (Exception e) {
            return null;
        }
    }

    /** Saved place id within SAME_PLACE_M of the point, or null. */
    static String nearest(Context c, double lat, double lon) {
        try {
            JSONArray a = new JSONArray(prefs(c).getString("places", "[]"));
            String best = null;
            double bestD = SAME_PLACE_M;
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                double d = AutoWalkService.haversine(lat, lon, o.getDouble("lat"), o.getDouble("lon"));
                if (d <= bestD) {
                    bestD = d;
                    best = o.getString("id");
                }
            }
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    /** Phone started moving (walking, riding, in a vehicle). */
    static synchronized void onMove(Context c) {
        SharedPreferences p = prefs(c);
        JSONObject cand = candidate(p);
        if (cand == null || cand.optLong("movedAt", 0) > 0) return;
        try {
            cand.put("movedAt", System.currentTimeMillis());
            p.edit().putString("cand", cand.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** Phone went still: take one location fix, then update the candidate. Finishes the broadcast. */
    @SuppressLint("MissingPermission")
    static void onStill(Context c, BroadcastReceiver.PendingResult pending) {
        final Context ctx = c.getApplicationContext();
        if (!AutoWalk.locationGranted(ctx) || !AutoWalk.backgroundGranted(ctx)) {
            pending.finish();
            return;
        }
        try {
            FusedLocationProviderClient f = LocationServices.getFusedLocationProviderClient(ctx);
            CurrentLocationRequest req = new CurrentLocationRequest.Builder()
                    .setPriority(Priority.PRIORITY_BALANCED_POWER_ACCURACY)
                    .setMaxUpdateAgeMillis(2 * 60 * 1000L)
                    .setDurationMillis(8000)
                    .build();
            f.getCurrentLocation(req, null).addOnCompleteListener(task -> {
                try {
                    Location l = task.isSuccessful() ? task.getResult() : null;
                    if (l != null) stillAt(ctx, l.getLatitude(), l.getLongitude(), l.getAccuracy());
                } catch (Exception e) {
                    Log.w(TAG, "still fix failed", e);
                } finally {
                    pending.finish();
                }
            });
        } catch (Exception e) {
            Log.w(TAG, "no location", e);
            pending.finish();
        }
    }

    static synchronized void stillAt(Context c, double lat, double lon, float acc) {
        SharedPreferences p = prefs(c);
        long now = System.currentTimeMillis();
        JSONObject cand = candidate(p);
        try {
            if (cand != null) {
                double d = AutoWalkService.haversine(lat, lon, cand.getDouble("lat"), cand.getDouble("lon"));
                if (d < SAME_PLACE_M) {
                    cand.put("movedAt", 0); // only stepped away briefly
                    p.edit().putString("cand", cand.toString()).apply();
                    return;
                }
                close(c, p, cand, now);
            }
            JSONObject n = new JSONObject();
            n.put("lat", lat);
            n.put("lon", lon);
            n.put("acc", acc);
            n.put("start", now);
            n.put("movedAt", 0);
            n.put("notified", false);
            n.put("ignored", false);
            p.edit().putString("cand", n.toString()).apply();
        } catch (Exception e) {
            Log.w(TAG, "candidate update failed", e);
        }
    }

    private static void close(Context c, SharedPreferences p, JSONObject cand, long now) throws Exception {
        long start = cand.getLong("start");
        long moved = cand.optLong("movedAt", 0);
        long end = moved > 0 ? moved : now;
        if (end - start >= minMinutes(c) * 60000L && !cand.optBoolean("ignored", false)) {
            double lat = cand.getDouble("lat"), lon = cand.getDouble("lon");
            JSONObject stay = new JSONObject();
            stay.put("lat", lat);
            stay.put("lon", lon);
            stay.put("start", start);
            stay.put("end", end);
            String id = nearest(c, lat, lon);
            if (id != null) stay.put("placeId", id);
            JSONArray stays;
            try {
                stays = new JSONArray(p.getString("stays", "[]"));
            } catch (Exception e) {
                stays = new JSONArray();
            }
            stays.put(stay);
            p.edit().putString("stays", stays.toString()).apply();
        }
        p.edit().remove("cand").apply();
        NotificationManagerCompat.from(c).cancel(NOTIF_ID);
    }

    /** Called every ~15 minutes: ask about an unknown place once the stay passes the threshold. */
    static synchronized void check(Context c) {
        if (!enabled(c)) return;
        SharedPreferences p = prefs(c);
        JSONObject cand = candidate(p);
        if (cand == null) return;
        try {
            if (cand.optLong("movedAt", 0) > 0 || cand.optBoolean("notified", false) || cand.optBoolean("ignored", false)) return;
            long minutes = (System.currentTimeMillis() - cand.getLong("start")) / 60000L;
            if (minutes < minMinutes(c)) return;
            if (nearest(c, cand.getDouble("lat"), cand.getDouble("lon")) != null) return;
            notifyAsk(c, minutes);
            cand.put("notified", true);
            p.edit().putString("cand", cand.toString()).apply();
        } catch (Exception e) {
            Log.w(TAG, "check failed", e);
        }
    }

    /** Current stay for the app: {active, lat, lon, start, minutes, placeId}. */
    static synchronized JSONObject current(Context c) {
        JSONObject r = new JSONObject();
        try {
            JSONObject cand = candidate(prefs(c));
            boolean active = cand != null && cand.optLong("movedAt", 0) == 0 && !cand.optBoolean("ignored", false);
            r.put("active", active);
            if (active) {
                double lat = cand.getDouble("lat"), lon = cand.getDouble("lon");
                r.put("lat", lat);
                r.put("lon", lon);
                r.put("start", cand.getLong("start"));
                r.put("minutes", (System.currentTimeMillis() - cand.getLong("start")) / 60000L);
                String id = nearest(c, lat, lon);
                if (id != null) r.put("placeId", id);
            }
        } catch (Exception ignored) {
        }
        return r;
    }

    /** "Don't ask about this place now". */
    static synchronized void ignoreCurrent(Context c) {
        SharedPreferences p = prefs(c);
        JSONObject cand = candidate(p);
        if (cand == null) return;
        try {
            cand.put("ignored", true);
            p.edit().putString("cand", cand.toString()).apply();
        } catch (Exception ignored) {
        }
        NotificationManagerCompat.from(c).cancel(NOTIF_ID);
    }

    static synchronized String takeStays(Context c) {
        SharedPreferences p = prefs(c);
        String s = p.getString("stays", "[]");
        p.edit().putString("stays", "[]").apply();
        return s;
    }

    @SuppressLint("MissingPermission")
    private static void notifyAsk(Context c, long minutes) {
        if (Build.VERSION.SDK_INT >= 33 && !AutoWalk.granted(c, Manifest.permission.POST_NOTIFICATIONS)) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Yer önerileri", NotificationManager.IMPORTANCE_DEFAULT));
            }
        }
        Intent open = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(c, 3, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        try {
            NotificationManagerCompat.from(c).notify(NOTIF_ID, new NotificationCompat.Builder(c, CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat_walk)
                    .setColor(0xFFC026D3)
                    .setContentTitle(minutes + " dakikadır buradasın")
                    .setContentText("Bu yeri kaydetmek ister misin? Dokun, bir ad ver.")
                    .setAutoCancel(true)
                    .setContentIntent(pi)
                    .build());
        } catch (SecurityException e) {
            Log.w(TAG, "no notification permission", e);
        }
    }
}
