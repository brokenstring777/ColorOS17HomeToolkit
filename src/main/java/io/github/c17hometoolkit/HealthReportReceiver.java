package io.github.c17hometoolkit;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/** Receives explicit per-process health reports bypassing Android package visibility queries. */
public final class HealthReportReceiver extends BroadcastReceiver {
    public static final String ACTION_REPORT = "io.github.c17hometoolkit.action.HEALTH_REPORT";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION_REPORT.equals(intent.getAction())) return;
        final Bundle extras = intent.getExtras();
        if (extras == null) return;
        PendingResult pending = goAsync();
        new Thread(() -> {
            try {
                HealthProvider.handleBroadcast(context, extras);
            } catch (Throwable ignored) {
            } finally {
                pending.finish();
            }
        }, "C17HealthRx").start();
    }
}
