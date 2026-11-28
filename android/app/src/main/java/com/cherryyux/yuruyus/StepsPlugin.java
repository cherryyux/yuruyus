package com.cherryyux.yuruyus;

import android.Manifest;
import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;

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
        @Permission(alias = "notifications", strings = { Manifest.permission.POST_NOTIFICATIONS })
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
