package io.github.c17hometoolkit;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Receives explicit per-process health reports bypassing Android package visibility queries. */
public final class HealthReportReceiver extends BroadcastReceiver {
    public static final String ACTION_REPORT = "io.github.c17hometoolkit.action.HEALTH_REPORT";
    private static final ExecutorService RX_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "C17HealthRx");
        t.setDaemon(true);
        return t;
    });

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION_REPORT.equals(intent.getAction())) return;
        if (Build.VERSION.SDK_INT >= 34
                && !HealthProvider.isAllowedBroadcastSender(context, getSentFromUid())) {
            return;
        }
        final Bundle extras = intent.getExtras();
        if (extras == null) return;
        PendingResult pending = goAsync();
        RX_EXECUTOR.execute(() -> {
            try {
                HealthProvider.handleBroadcast(context, extras);
            } catch (Throwable ignored) {
            } finally {
                pending.finish();
            }
        });
    }
}
