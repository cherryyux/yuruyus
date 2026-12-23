package com.cherryyux.yuruyus;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

import androidx.core.content.ContextCompat;

/** Starts and stops MetronomeService. */
final class Metronome {
    private Metronome() {}

    static void start(Context c, int bpm) {
        Intent i = new Intent(c.getApplicationContext(), MetronomeService.class)
                .setAction(MetronomeService.ACTION_START)
                .putExtra(MetronomeService.EXTRA_BPM, bpm);
        try {
            ContextCompat.startForegroundService(c.getApplicationContext(), i);
            MetronomeService.bpm = Math.max(40, Math.min(220, bpm));
        } catch (Exception e) {
            Log.w("YuruyusMetro", "could not start metronome", e);
        }
    }

    static void stop(Context c) {
        if (!MetronomeService.running) return;
        Intent i = new Intent(c.getApplicationContext(), MetronomeService.class).setAction(MetronomeService.ACTION_STOP);
        try {
            c.getApplicationContext().startService(i);
        } catch (Exception e) {
            c.getApplicationContext().stopService(new Intent(c.getApplicationContext(), MetronomeService.class));
        }
    }

    static boolean isRunning() { return MetronomeService.running; }

    static int bpm() { return MetronomeService.bpm; }
}
