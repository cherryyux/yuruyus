package com.cherryyux.yuruyus;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

import com.google.android.gms.location.ActivityTransition;
import com.google.android.gms.location.ActivityTransitionEvent;
import com.google.android.gms.location.ActivityTransitionResult;
import com.google.android.gms.location.DetectedActivity;

/** Receives "started walking" / "stopped walking" events from Google Play services. */
public class TransitionReceiver extends BroadcastReceiver {
    static final String ACTION = "com.cherryyux.yuruyus.ACTIVITY_TRANSITION";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!ActivityTransitionResult.hasResult(intent)) return;
        ActivityTransitionResult result = ActivityTransitionResult.extractResult(intent);
        if (result == null) return;
        if (!AutoWalk.enabled(context) || AutoWalk.manualActive(context)) return;
        long nowNanos = SystemClock.elapsedRealtimeNanos();
        for (ActivityTransitionEvent e : result.getTransitionEvents()) {
            long ageMs = (nowNanos - e.getElapsedRealTimeNanos()) / 1_000_000L;
            if (ageMs > 3 * 60 * 1000L) continue; // ignore stale events
            int type = e.getActivityType();
            boolean enter = e.getTransitionType() == ActivityTransition.ACTIVITY_TRANSITION_ENTER;
            boolean onFoot = type == DetectedActivity.WALKING || type == DetectedActivity.RUNNING;
            if (onFoot && enter) {
                AutoWalk.command(context, AutoWalkService.ACTION_ACTIVE);
            } else if (AutoWalkService.running) {
                AutoWalk.command(context, AutoWalkService.ACTION_IDLE);
            }
        }
    }
}
