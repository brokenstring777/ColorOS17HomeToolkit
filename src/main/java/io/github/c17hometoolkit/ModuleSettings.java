package io.github.c17hometoolkit;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;

public final class ModuleSettings {
    public static final Uri URI = Uri.parse("content://io.github.c17hometoolkit.settings");
    public static final String TRIGGER_PANEL = "enable_trigger_panel";
    public static final String FIX_LANDSCAPE = "fix_landscape";
    public static final String NIAGARA_A11Y_KEEP_ALIVE = "niagara_a11y_keep_alive";
    public static final String LOGS = "logs";
    public static final String BUTTONS = "skip_buttons";
    public static final String GESTURES = "skip_gestures";
    public static final String KEEP_DEFAULT_HOME = "keep_default_home";
    public static final String DEFER_HOME_SURFACE = "defer_home_surface";

    public static final String ACTION_LOGS_SYNC = "io.github.c17hometoolkit.action.LOGS_SYNC";
    public static final String LOGS_GLOBAL_KEY = "c17_logs_enabled";

    /**
     * Logging is the only user-configurable item: every other fix stays permanently on so the
     * module cannot end up half-applied. Defaults to on, matching previous behaviour.
     */
    public static final boolean DEFAULT_LOGS = true;

    private ModuleSettings() {}

    public static SharedPreferences preferences(Context context) {
        return context.createDeviceProtectedStorageContext()
                .getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    public static boolean logsEnabled(Context context) {
        return preferences(context).getBoolean(LOGS, DEFAULT_LOGS);
    }

    /** Persists the log switch and wakes the hooked processes so the change applies without reboot. */
    public static void setLogsEnabled(Context context, boolean enabled) {
        preferences(context).edit().putBoolean(LOGS, enabled).commit();
        context.getContentResolver().notifyChange(URI, null);
        pushLogsBroadcast(context, enabled);
    }

    /**
     * Relays the log switch to the already-running system_server process via explicit package
     * broadcast (no cold process launch needed, so OplusAppStartupManager does not block it).
     * system_server persists it into Settings.Global, which launcher observes natively.
     */
    public static void pushLogsBroadcast(Context context, boolean enabled) {
        try {
            android.content.Intent intent = new android.content.Intent(ACTION_LOGS_SYNC);
            intent.setPackage("android");
            intent.putExtra(LOGS, enabled);
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                Bundle opts = android.app.BroadcastOptions.makeBasic()
                        .setShareIdentityEnabled(true).toBundle();
                context.sendBroadcast(intent, null, opts);
            } else {
                context.sendBroadcast(intent);
            }
        } catch (Throwable ignored) {
        }
    }

    public static Bundle read(Context context) {
        Bundle result = new Bundle();
        result.putBoolean(TRIGGER_PANEL, true);
        result.putBoolean(FIX_LANDSCAPE, true);
        result.putBoolean(NIAGARA_A11Y_KEEP_ALIVE, true);
        result.putBoolean(LOGS, logsEnabled(context));
        result.putBoolean(BUTTONS, true);
        result.putBoolean(GESTURES, true);
        result.putBoolean(KEEP_DEFAULT_HOME, true);
        result.putBoolean(DEFER_HOME_SURFACE, true);
        return result;
    }
}
