package com.cherryyux.yuruyus;

import android.Manifest;
import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;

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

    @Override
    public void onSensorChanged(SensorEvent event) {
        float raw = event.values[0];
        long today = StepStore.record(getContext(), raw);
        JSObject d = new JSObject();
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
