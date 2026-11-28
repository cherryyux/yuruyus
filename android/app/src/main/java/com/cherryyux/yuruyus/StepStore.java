package com.cherryyux.yuruyus;

import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Keeps a per-day step history from the phone's hardware step counter.
 * TYPE_STEP_COUNTER is cumulative since boot, so we store the last reading
 * and add the difference to the current day each time we read it.
 */
public final class StepStore {
    private static final String PREFS = "yuruyus_steps";
    private static final long REBOOT_SLACK_MS = 10 * 60 * 1000L;

    private StepStore() {}

    public static Sensor sensor(Context c) {
        SensorManager sm = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
        return sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER);
    }

    public static String dayKey(long t) {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(t));
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static JSONObject readDays(SharedPreferences p) {
        try {
            return new JSONObject(p.getString("days", "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /** Records a cumulative reading and returns today's total. */
    public static synchronized long record(Context c, float raw) {
        SharedPreferences p = prefs(c);
        long now = System.currentTimeMillis();
        long boot = now - SystemClock.elapsedRealtime();
        float last = p.getFloat("lastRaw", -1f);
        long lastBoot = p.getLong("lastBoot", boot);
        boolean rebooted = raw < last || Math.abs(boot - lastBoot) > REBOOT_SLACK_MS;
        long delta;
        if (last < 0) {
            delta = 0; // first reading only sets the baseline
        } else if (rebooted) {
            delta = (long) raw; // counter restarted from zero at boot
        } else {
            delta = (long) (raw - last);
        }
        if (delta < 0) delta = 0;
        String today = dayKey(now);
        JSONObject days = readDays(p);
        long total = days.optLong(today, 0L) + delta;
        try {
            days.put(today, total);
        } catch (Exception ignored) {
        }
        p.edit()
                .putFloat("lastRaw", raw)
                .putLong("lastBoot", boot)
                .putLong("lastAt", now)
                .putString("days", days.toString())
                .apply();
        return total;
    }

    public static synchronized String daysJson(Context c) {
        return readDays(prefs(c)).toString();
    }

    public static synchronized long today(Context c) {
        return readDays(prefs(c)).optLong(dayKey(System.currentTimeMillis()), 0L);
    }

    public static synchronized float lastRaw(Context c) {
        return prefs(c).getFloat("lastRaw", -1f);
    }

    /** Reads the sensor once, waiting up to timeoutMs. Returns -1 if no value arrived. */
    public static float readBlocking(Context c, long timeoutMs) {
        SensorManager sm = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
        Sensor s = sensor(c);
        if (sm == null || s == null) return -1f;
        final float[] out = {-1f};
        final CountDownLatch latch = new CountDownLatch(1);
        HandlerThread thread = new HandlerThread("yuruyus-steps");
        thread.start();
        SensorEventListener listener = new SensorEventListener() {
            @Override
            public void onSensorChanged(SensorEvent event) {
                out[0] = event.values[0];
                latch.countDown();
            }

            @Override
            public void onAccuracyChanged(Sensor sensor, int accuracy) {}
        };
        sm.registerListener(listener, s, SensorManager.SENSOR_DELAY_NORMAL, new Handler(thread.getLooper()));
        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        sm.unregisterListener(listener);
        thread.quitSafely();
        return out[0];
    }
}
