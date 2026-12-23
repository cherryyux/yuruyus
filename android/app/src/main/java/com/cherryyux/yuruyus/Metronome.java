package com.cherryyux.yuruyus;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.util.Log;

/**
 * A simple metronome: plays a short click at the chosen beats per minute.
 * Runs on its own thread with AudioTrack so it keeps going when the screen is off,
 * and does not take audio focus, so it plays on top of music.
 */
final class Metronome {
    private static final String TAG = "YuruyusMetro";
    private static final int RATE = 44100;
    private static volatile int bpm = 110;
    private static Thread thread;
    private static volatile boolean running = false;

    private Metronome() {}

    static synchronized void start(int newBpm) {
        bpm = Math.max(40, Math.min(220, newBpm));
        if (running) return; // tempo change is picked up on the next beat
        running = true;
        thread = new Thread(Metronome::loop, "yuruyus-metronome");
        thread.start();
    }

    static synchronized void stop() {
        running = false;
        if (thread != null) thread.interrupt();
        thread = null;
    }

    static boolean isRunning() { return running; }

    private static short[] click() {
        int n = RATE * 30 / 1000; // 30 ms
        short[] s = new short[n];
        for (int i = 0; i < n; i++) {
            double env = Math.exp(-i / (RATE * 0.006));
            s[i] = (short) (Math.sin(2 * Math.PI * 1600 * i / RATE) * env * 0.5 * Short.MAX_VALUE);
        }
        return s;
    }

    private static void loop() {
        AudioTrack track = null;
        try {
            int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            track = new AudioTrack.Builder()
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
            track.play();
            short[] tick = click();
            short[] silence = new short[RATE / 10];
            while (running) {
                int beat = RATE * 60 / bpm; // samples per beat
                track.write(tick, 0, Math.min(tick.length, beat));
                int rest = beat - tick.length;
                while (rest > 0 && running) {
                    int k = Math.min(rest, silence.length);
                    track.write(silence, 0, k);
                    rest -= k;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "metronome stopped", e);
        } finally {
            running = false;
            if (track != null) {
                try { track.stop(); } catch (Exception ignored) {}
                track.release();
            }
        }
    }
}
