package com.cherryyux.yuruyus;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;

/**
 * Plays the metronome click as a foreground service, so Android does not freeze it
 * when the app is in the background or the screen is off. If the audio output breaks
 * (headphones or Bluetooth reconnect), it builds a new one and keeps going.
 */
public class MetronomeService extends Service {
    static final String ACTION_START = "com.cherryyux.yuruyus.METRO_START";
    static final String ACTION_STOP = "com.cherryyux.yuruyus.METRO_STOP";
    static final String EXTRA_BPM = "bpm";
    private static final String TAG = "YuruyusMetro";
    private static final String CHANNEL = "metronome";
    private static final int NOTIF_ID = 4713;
    private static final int RATE = 44100;

    static volatile boolean running = false;
    static volatile int bpm = 110;

    private Thread thread;
    private PowerManager.WakeLock wake;

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            stopAll();
            return START_NOT_STICKY;
        }
        bpm = Math.max(40, Math.min(220, intent.getIntExtra(EXTRA_BPM, bpm)));
        try {
            int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK : 0;
            ServiceCompat.startForeground(this, NOTIF_ID, notification(), type);
        } catch (Exception e) {
            Log.w(TAG, "startForeground not allowed", e);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (thread == null || !thread.isAlive()) {
            running = true;
            if (wake == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "yuruyus:metronome");
            }
            if (wake != null && !wake.isHeld()) wake.acquire(4 * 60 * 60 * 1000L); // at most 4 hours
            thread = new Thread(this::loop, "yuruyus-metronome");
            thread.start();
        }
        return START_NOT_STICKY;
    }

    private void stopAll() {
        running = false;
        if (thread != null) thread.interrupt();
        thread = null;
        if (wake != null && wake.isHeld()) wake.release();
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        running = false;
        if (thread != null) thread.interrupt();
        if (wake != null && wake.isHeld()) wake.release();
        super.onDestroy();
    }

    private Notification notification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "Metronom", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
        int f = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open = PendingIntent.getActivity(this, 5,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), f);
        PendingIntent stop = PendingIntent.getService(this, 6,
                new Intent(this, MetronomeService.class).setAction(ACTION_STOP), f);
        return new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_walk)
                .setColor(0xFFC026D3)
                .setContentTitle("Metronom açık")
                .setContentText(bpm + " vuruş/dk")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .addAction(0, "Durdur", stop)
                .build();
    }

    private static short[] click() {
        int n = RATE * 30 / 1000; // 30 ms
        short[] s = new short[n];
        for (int i = 0; i < n; i++) {
            double env = Math.exp(-i / (RATE * 0.006));
            s[i] = (short) (Math.sin(2 * Math.PI * 1600 * i / RATE) * env * 0.5 * Short.MAX_VALUE);
        }
        return s;
    }

    private static AudioTrack newTrack() {
        int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack t = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setSampleRate(RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build())
                .setBufferSizeInBytes(Math.max(min, RATE / 5 * 2))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        t.play();
        return t;
    }

    private static void release(AudioTrack t) {
        if (t == null) return;
        try { t.stop(); } catch (Exception ignored) {}
        try { t.release(); } catch (Exception ignored) {}
    }

    /** Writes the whole buffer; false means the audio output broke and must be rebuilt. */
    private static boolean write(AudioTrack t, short[] buf, int len) {
        int off = 0;
        while (off < len) {
            int w = t.write(buf, off, len - off);
            if (w < 0) return false;
            if (w == 0 && t.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) return false;
            off += w;
        }
        return true;
    }

    private void loop() {
        short[] tick = click();
        short[] silence = new short[RATE / 10];
        AudioTrack track = null;
        int failures = 0;
        while (running) {
            try {
                if (track == null || track.getState() != AudioTrack.STATE_INITIALIZED) {
                    release(track);
                    track = newTrack();
                }
                if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) track.play();
                int beat = RATE * 60 / bpm; // samples per beat
                boolean ok = write(track, tick, Math.min(tick.length, beat));
                int rest = beat - tick.length;
                while (ok && rest > 0 && running) {
                    int k = Math.min(rest, silence.length);
                    ok = write(track, silence, k);
                    rest -= k;
                }
                if (!ok) throw new IllegalStateException("audio output lost");
                failures = 0;
            } catch (Exception e) {
                Log.w(TAG, "rebuilding audio output", e);
                release(track);
                track = null;
                if (++failures > 20) break; // keeps failing: give up instead of spinning
                try { Thread.sleep(250); } catch (InterruptedException ie) { break; }
            }
        }
        release(track);
        running = false;
    }
}
