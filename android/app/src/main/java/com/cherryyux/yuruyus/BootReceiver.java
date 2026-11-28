package com.cherryyux.yuruyus;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Activity-transition registration does not survive a reboot or app update, so redo it. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String a = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
            AutoWalk.register(context);
            StepWorker.schedule(context);
        }
    }
}
