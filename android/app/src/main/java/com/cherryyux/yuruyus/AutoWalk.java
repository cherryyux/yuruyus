package com.cherryyux.yuruyus;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import androidx.core.content.ContextCompat;

import com.google.android.gms.location.ActivityRecognition;
import com.google.android.gms.location.ActivityTransition;
import com.google.android.gms.location.ActivityTransitionRequest;
import com.google.android.gms.location.DetectedActivity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Shared settings and helpers for automatic walk recording. */
final class AutoWalk {
    private static final String TAG = "YuruyusAuto";
    private static final String PREFS = "yuruyus_auto";

    private AutoWalk() {}

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean enabled(Context c) { return prefs(c).getBoolean("enabled", false); }

    static void setEnabled(Context c, boolean on) { prefs(c).edit().putBoolean("enabled", on).apply(); }

    static boolean manualActive(Context c) { return prefs(c).getBoolean("manual", false); }

    static void setManual(Context c, boolean on) { prefs(c).edit().putBoolean("manual", on).apply(); }

    static boolean granted(Context c, String perm) {
        return ContextCompat.checkSelfPermission(c, perm) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean activityGranted(Context c) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || granted(c, Manifest.permission.ACTIVITY_RECOGNITION);
    }

    static boolean locationGranted(Context c) {
        return granted(c, Manifest.permission.ACCESS_FINE_LOCATION);
    }

    static boolean backgroundGranted(Context c) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || granted(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION);
    }

    static boolean canRun(Context c) {
        return activityGranted(c) && locationGranted(c) && backgroundGranted(c);
    }

    private static PendingIntent transitionIntent(Context c) {
        Intent i = new Intent(c.getApplicationContext(), TransitionReceiver.class);
        i.setAction(TransitionReceiver.ACTION);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) flags |= PendingIntent.FLAG_MUTABLE;
        return PendingIntent.getBroadcast(c.getApplicationContext(), 7, i, flags);
    }

    /** Asks Google Play services to tell us when walking starts and stops. */
    @SuppressLint("MissingPermission")
    static void register(Context c) {
        if (!(enabled(c) || Places.enabled(c)) || !activityGranted(c)) return;
        List<ActivityTransition> t = new ArrayList<>();
        int[] onFoot = {DetectedActivity.WALKING, DetectedActivity.RUNNING, DetectedActivity.ON_BICYCLE};
        for (int type : onFoot) {
            t.add(new ActivityTransition.Builder().setActivityType(type)
                    .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build());
            t.add(new ActivityTransition.Builder().setActivityType(type)
                    .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_EXIT).build());
        }
        int[] stop = {DetectedActivity.STILL, DetectedActivity.IN_VEHICLE};
        for (int type : stop) {
            t.add(new ActivityTransition.Builder().setActivityType(type)
                    .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build());
        }
        try {
            ActivityRecognition.getClient(c.getApplicationContext())
                    .requestActivityTransitionUpdates(new ActivityTransitionRequest(t), transitionIntent(c))
                    .addOnFailureListener(e -> Log.w(TAG, "register failed", e));
        } catch (SecurityException e) {
            Log.w(TAG, "no permission", e);
        }
    }

    @SuppressLint("MissingPermission")
    static void unregister(Context c) {
        try {
            ActivityRecognition.getClient(c.getApplicationContext())
                    .removeActivityTransitionUpdates(transitionIntent(c));
        } catch (SecurityException e) {
            Log.w(TAG, "no permission", e);
        }
    }

    /** Sends a command to the recording service. Starting it needs foreground-service rules to allow it. */
    static void command(Context c, String action) {
        command(c, action, null);
    }

    static void command(Context c, String action, String type) {
        Intent i = new Intent(c.getApplicationContext(), AutoWalkService.class);
        i.setAction(action);
        if (type != null) i.putExtra(AutoWalkService.EXTRA_TYPE, type);
        try {
            if (AutoWalkService.running) {
                c.getApplicationContext().startService(i);
            } else if (AutoWalkService.ACTION_ACTIVE.equals(action) && canRun(c)) {
                ContextCompat.startForegroundService(c.getApplicationContext(), i);
            }
        } catch (Exception e) {
            Log.w(TAG, "could not start service", e);
        }
    }

    static synchronized void addPending(Context c, JSONObject walk) {
        SharedPreferences p = prefs(c);
        JSONArray a;
        try {
            a = new JSONArray(p.getString("pending", "[]"));
        } catch (Exception e) {
            a = new JSONArray();
        }
        a.put(walk);
        p.edit().putString("pending", a.toString()).apply();
    }

    static synchronized String takePending(Context c) {
        SharedPreferences p = prefs(c);
        String s = p.getString("pending", "[]");
        p.edit().putString("pending", "[]").apply();
        return s;
    }
}
