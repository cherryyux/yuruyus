package com.cherryyux.yuruyus;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

import com.google.android.gms.location.ActivityTransition;
import com.google.android.gms.location.ActivityTransitionEvent;
import com.google.android.gms.location.ActivityTransitionResult;
import com.google.android.gms.location.DetectedActivity;

/** Receives "started / stopped walking, riding, ..." events from Google Play services. */
public class TransitionReceiver extends BroadcastReceiver {
    static final String ACTION = "com.cherryyux.yuruyus.ACTIVITY_TRANSITION";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!ActivityTransitionResult.hasResult(intent)) return;
        ActivityTransitionResult result = ActivityTransitionResult.extractResult(intent);
        if (result == null) return;
        boolean auto = AutoWalk.enabled(context) && !AutoWalk.manualActive(context);
        boolean places = Places.enabled(context);
        boolean wentStill = false;
        long nowNanos = SystemClock.elapsedRealtimeNanos();
        for (ActivityTransitionEvent e : result.getTransitionEvents()) {
            long ageMs = (nowNanos - e.getElapsedRealTimeNanos()) / 1_000_000L;
            if (ageMs > 3 * 60 * 1000L) continue; // ignore stale events
            int type = e.getActivityType();
            boolean enter = e.getTransitionType() == ActivityTransition.ACTIVITY_TRANSITION_ENTER;
            String moving = type == DetectedActivity.WALKING ? "walk"
                    : type == DetectedActivity.RUNNING ? "run"
                    : type == DetectedActivity.ON_BICYCLE ? "bike" : null;
            if (enter && moving != null) {
                if (auto) AutoWalk.command(context, AutoWalkService.ACTION_ACTIVE, moving);
                if (places) Places.onMove(context);
            } else if (enter && type == DetectedActivity.IN_VEHICLE) {
                if (auto && AutoWalkService.running) AutoWalk.command(context, AutoWalkService.ACTION_IDLE);
                if (places) Places.onMove(context);
            } else if (enter && type == DetectedActivity.STILL) {
                if (auto && AutoWalkService.running) AutoWalk.command(context, AutoWalkService.ACTION_IDLE);
                wentStill = true;
            } else if (!enter && moving != null) {
                if (auto && AutoWalkService.running) AutoWalk.command(context, AutoWalkService.ACTION_IDLE);
            }
        }
        if (wentStill && places) Places.onStill(context, goAsync());
    }
}
