package com.cherryyux.yuruyus;

import android.Manifest;
import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;

@CapacitorPlugin(
    name = "Steps",
    permissions = {
        @Permission(alias = "activity", strings = { Manifest.permission.ACTIVITY_RECOGNITION }),
        @Permission(alias = "notifications", strings = { Manifest.permission.POST_NOTIFICATIONS }),
        @Permission(alias = "location", strings = { Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION }),
        @Permission(alias = "background", strings = { Manifest.permission.ACCESS_BACKGROUND_LOCATION })
    }
)
public class StepsPlugin extends Plugin implements SensorEventListener {
    private SensorManager sensorManager;
    private Sensor sensor;
    private boolean listening = false;

    @Override
    public void load() {
        sensorManager = (SensorManager) getContext().getSystemService(Context.SENSOR_SERVICE);
        sensor = StepStore.sensor(getContext());
        if (AutoWalk.enabled(getContext()) || Places.enabled(getContext())) AutoWalk.register(getContext());
        Places.check(getContext());
    }

    private boolean activityGranted() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || getPermissionState("activity") == PermissionState.GRANTED;
    }

    private JSObject state() {
        JSObject r = new JSObject();
        r.put("available", sensor != null);
        r.put("granted", activityGranted());
        r.put("today", StepStore.today(getContext()));
        r.put("day", StepStore.dayKey(System.currentTimeMillis()));
        r.put("raw", (double) StepStore.lastRaw(getContext()));
        try {
            r.put("days", new JSObject(StepStore.daysJson(getContext())));
        } catch (Exception e) {
            r.put("days", new JSObject());
        }
        return r;
    }

    private void listen() {
        if (!listening && sensor != null && sensorManager != null) {
            listening = sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI);
        }
    }

    /** Starts background saving (WorkManager) and live updates while the app runs. */
    @PluginMethod
    public void start(PluginCall call) {
        if (sensor != null && activityGranted()) {
            StepWorker.schedule(getContext());
            listen();
        }
        call.resolve(state());
    }

    @PluginMethod
    public void getState(PluginCall call) {
        call.resolve(state());
    }

    /** Reads the sensor right now and returns the fresh cumulative value. */
    @PluginMethod
    public void read(PluginCall call) {
        final Context ctx = getContext();
        if (sensor == null || !activityGranted()) {
            call.resolve(state());
            return;
        }
        new Thread(() -> {
            float raw = StepStore.readBlocking(ctx, 3000);
            if (raw >= 0) StepStore.record(ctx, raw);
            JSObject r = state();
            if (raw >= 0) r.put("raw", (double) raw);
            call.resolve(r);
        }).start();
    }

    /* ---------- automatic walk recording ---------- */

    private JSObject autoState() {
        Context c = getContext();
        JSObject r = new JSObject();
        r.put("enabled", AutoWalk.enabled(c));
        r.put("canRun", AutoWalk.canRun(c));
        r.put("background", AutoWalk.backgroundGranted(c));
        r.put("active", AutoWalkService.running);
        r.put("start", AutoWalkService.sStart);
        r.put("dist", AutoWalkService.sDist);
        r.put("type", AutoWalkService.sType);
        return r;
    }

    /* ---------- self-update ---------- */

    /** Downloads the APK from this app's GitHub releases and opens Android's install screen. */
    @PluginMethod
    public void installUpdate(PluginCall call) {
        final String url = call.getString("url");
        if (url == null || !url.startsWith("https://github.com/cherryyux/yuruyus/releases/download/")) {
            call.reject("Geçersiz adres");
            return;
        }
        final Context c = getContext();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !c.getPackageManager().canRequestPackageInstalls()) {
            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            JSObject r = new JSObject();
            r.put("needPermission", true);
            call.resolve(r);
            return;
        }
        new Thread(() -> {
            HttpURLConnection con = null;
            try {
                File dir = new File(c.getCacheDir(), "update");
                if (!dir.exists() && !dir.mkdirs()) throw new Exception("no cache dir");
                File f = new File(dir, "yuruyus.apk");
                con = (HttpURLConnection) new URL(url).openConnection();
                con.setConnectTimeout(15000);
                con.setReadTimeout(30000);
                int code = con.getResponseCode();
                int hops = 0;
                while ((code == 301 || code == 302 || code == 303 || code == 307 || code == 308) && hops++ < 5) {
                    String loc = con.getHeaderField("Location");
                    con.disconnect();
                    con = (HttpURLConnection) new URL(new URL(url), loc).openConnection();
                    con.setConnectTimeout(15000);
                    con.setReadTimeout(30000);
                    code = con.getResponseCode();
                }
                if (code != 200) throw new Exception("HTTP " + code);
                long total = con.getContentLengthLong();
                try (InputStream in = con.getInputStream(); FileOutputStream out = new FileOutputStream(f)) {
                    byte[] buf = new byte[64 * 1024];
                    long done = 0;
                    int n, lastPct = -1;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        done += n;
                        if (total > 0) {
                            int pct = (int) (done * 100 / total);
                            if (pct != lastPct && pct % 5 == 0) {
                                lastPct = pct;
                                JSObject d = new JSObject();
                                d.put("pct", pct);
                                notifyListeners("updateProgress", d);
                            }
                        }
                    }
                }
                Uri uri = FileProvider.getUriForFile(c, c.getPackageName() + ".fileprovider", f);
                Intent i = new Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                if (getActivity() != null) getActivity().runOnUiThread(() -> c.startActivity(i));
                else c.startActivity(i);
                JSObject r = new JSObject();
                r.put("started", true);
                call.resolve(r);
            } catch (Exception e) {
                call.reject("İndirilemedi: " + e.getMessage());
            } finally {
                if (con != null) con.disconnect();
            }
        }).start();
    }

    /* ---------- places ---------- */

    /** {enabled, minMinutes, places:[{id,name,lat,lon}]} from the app. */
    @PluginMethod
    public void setPlaces(PluginCall call) {
        Context c = getContext();
        boolean on = Boolean.TRUE.equals(call.getBoolean("enabled", false));
        Integer min = call.getInt("minMinutes", 15);
        com.getcapacitor.JSArray list = call.getArray("places", new com.getcapacitor.JSArray());
        Places.configure(c, on, min == null ? 15 : min, list.toString());
        if (on || AutoWalk.enabled(c)) AutoWalk.register(c); else AutoWalk.unregister(c);
        JSObject r = new JSObject();
        r.put("enabled", on);
        r.put("canRun", AutoWalk.canRun(c));
        call.resolve(r);
    }

    @PluginMethod
    public void getPlaceCandidate(PluginCall call) {
        try {
            call.resolve(new JSObject(Places.current(getContext()).toString()));
        } catch (Exception e) {
            call.resolve(new JSObject());
        }
    }

    @PluginMethod
    public void dismissCandidate(PluginCall call) {
        Places.ignoreCurrent(getContext());
        call.resolve();
    }

    @PluginMethod
    public void takeStays(PluginCall call) {
        JSObject r = new JSObject();
        try {
            r.put("stays", new JSArray(Places.takeStays(getContext())));
        } catch (Exception e) {
            r.put("stays", new JSArray());
        }
        call.resolve(r);
    }

    @PluginMethod
    public void setAuto(PluginCall call) {
        boolean on = Boolean.TRUE.equals(call.getBoolean("enabled", false));
        AutoWalk.setEnabled(getContext(), on);
        if (on) {
            AutoWalk.register(getContext());
        } else {
            if (!Places.enabled(getContext())) AutoWalk.unregister(getContext());
            AutoWalk.command(getContext(), AutoWalkService.ACTION_STOP);
        }
        call.resolve(autoState());
    }

    @PluginMethod
    public void getAuto(PluginCall call) {
        call.resolve(autoState());
    }

    @PluginMethod
    public void stopAuto(PluginCall call) {
        AutoWalk.command(getContext(), AutoWalkService.ACTION_STOP);
        call.resolve(autoState());
    }

    /** A manual walk is running: automatic recording stays out of the way. */
    @PluginMethod
    public void setManual(PluginCall call) {
        boolean on = Boolean.TRUE.equals(call.getBoolean("active", false));
        AutoWalk.setManual(getContext(), on);
        if (on) AutoWalk.command(getContext(), AutoWalkService.ACTION_STOP);
        call.resolve(autoState());
    }

    /** Returns walks recorded automatically since the last call, and forgets them. */
    @PluginMethod
    public void takeAutoWalks(PluginCall call) {
        JSObject r = new JSObject();
        try {
            r.put("walks", new JSArray(AutoWalk.takePending(getContext())));
        } catch (Exception e) {
            r.put("walks", new JSArray());
        }
        call.resolve(r);
    }

    /* ---------- metronome ---------- */

    /** {on: true, bpm: 110} starts or retunes the click; {on: false} stops it. */
    @PluginMethod
    public void metronome(PluginCall call) {
        boolean on = Boolean.TRUE.equals(call.getBoolean("on", false));
        Integer bpm = call.getInt("bpm", 110);
        if (on) Metronome.start(getContext(), bpm == null ? 110 : bpm); else Metronome.stop(getContext());
        JSObject r = new JSObject();
        r.put("on", on);
        r.put("bpm", bpm == null ? 110 : bpm);
        call.resolve(r);
    }

    /** {on: true, title} keeps the app awake during an activity without GPS; {on: false} ends it. */
    @PluginMethod
    public void keepAlive(PluginCall call) {
        boolean on = Boolean.TRUE.equals(call.getBoolean("on", false));
        if (on) KeepAliveService.start(getContext(), call.getString("title", "Aktivite kaydediliyor"));
        else KeepAliveService.stop(getContext());
        JSObject r = new JSObject();
        r.put("on", on);
        call.resolve(r);
    }

    /* ---------- battery ---------- */

    /** Is the app exempt from battery optimisation (so Android won't pause it in the background)? */
    @PluginMethod
    public void batteryStatus(PluginCall call) {
        JSObject r = new JSObject();
        android.os.PowerManager pm = (android.os.PowerManager) getContext().getSystemService(Context.POWER_SERVICE);
        r.put("ignoring", pm != null && pm.isIgnoringBatteryOptimizations(getContext().getPackageName()));
        call.resolve(r);
    }

    /** Opens Android's "let this app run in the background without limits" question. */
    @PluginMethod
    public void requestBattery(PluginCall call) {
        Context c = getContext();
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + c.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (Exception e) {
            Intent i = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        }
        call.resolve();
    }

    /** Is the click really playing right now? The app uses this to keep its button honest. */
    @PluginMethod
    public void getMetronome(PluginCall call) {
        JSObject r = new JSObject();
        r.put("on", Metronome.isRunning());
        r.put("bpm", Metronome.bpm());
        call.resolve(r);
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        float raw = event.values[0];
        long today = StepStore.record(getContext(), raw);
        JSObject d = new JSObject();
        // When the step really happened (events can arrive late in batches)
        long when = System.currentTimeMillis() - (android.os.SystemClock.elapsedRealtimeNanos() - event.timestamp) / 1_000_000L;
        d.put("t", when);
        d.put("raw", (double) raw);
        d.put("today", today);
        d.put("day", StepStore.dayKey(System.currentTimeMillis()));
        notifyListeners("steps", d);
    }

    @Override
    public void onAccuracyChanged(Sensor s, int accuracy) {}

    @Override
    protected void handleOnDestroy() {
        if (listening && sensorManager != null) {
            sensorManager.unregisterListener(this);
            listening = false;
        }
    }
}
