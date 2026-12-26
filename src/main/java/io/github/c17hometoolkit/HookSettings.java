package io.github.c17hometoolkit;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import de.robv.android.xposed.XposedBridge;

final class HookSettings {
    private static volatile Bundle snapshot = defaults();
    private static volatile Context context;
    private static final AtomicBoolean observerRegistered = new AtomicBoolean();
    private static final AtomicBoolean globalLogsRegistered = new AtomicBoolean();
    private static final AtomicBoolean systemRelayRegistered = new AtomicBoolean();
    private static final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();

    private static Bundle defaults() {
        Bundle result = new Bundle();
        result.putBoolean(ModuleSettings.TRIGGER_PANEL, true);
        result.putBoolean(ModuleSettings.FIX_LANDSCAPE, true);
        result.putBoolean(ModuleSettings.NIAGARA_A11Y_KEEP_ALIVE, true);
        result.putBoolean(ModuleSettings.LOGS, ModuleSettings.DEFAULT_LOGS);
        result.putBoolean(ModuleSettings.BUTTONS, true);
        result.putBoolean(ModuleSettings.GESTURES, true);
        result.putBoolean(ModuleSettings.KEEP_DEFAULT_HOME, true);
        result.putBoolean(ModuleSettings.DEFER_HOME_SURFACE, true);
        return result;
    }

    static void initialize(Context appContext) {
        if (appContext == null) return;
        context = appContext;
        HealthTracker.attachContext(appContext, "launcher");
        registerGlobalLogsObserver(appContext);
        readLogsFromGlobal(appContext);
        registerObserver(new Handler(Looper.getMainLooper()), false);
        // ContentProvider reload kept as best-effort fallback for non-ColorOS-enforced contexts.
        reload(true);
    }

    static void initializeForSystemServer(Context sysContext, Handler bgHandler, Runnable onChange) {
        if (sysContext == null) return;
        context = sysContext;
        HealthTracker.attachContext(sysContext, "system_server");
        registerSystemLogsRelay(sysContext);
        registerGlobalLogsObserver(sysContext);
        readLogsFromGlobal(sysContext);
        if (onChange != null && !listeners.contains(onChange)) {
            listeners.add(onChange);
        }
        final Handler handler = bgHandler;
        final int[] retries = {0};
        final Runnable[] taskRef = new Runnable[1];
        taskRef[0] = () -> {
            registerObserver(handler, true);
            boolean ok = reload(true);
            if (!ok && handler != null && retries[0] < 3) {
                retries[0]++;
                handler.postDelayed(taskRef[0], 1500L);
            }
        };
        if (handler != null) {
            handler.post(taskRef[0]);
        } else {
            taskRef[0].run();
        }
    }

    /** Reads Settings.Global in-process: no cross-package provider resolution, works even if module is dead. */
    private static void readLogsFromGlobal(Context ctx) {
        try {
            int v = Settings.Global.getInt(ctx.getContentResolver(), ModuleSettings.LOGS_GLOBAL_KEY, -1);
            if (v != -1) {
                Bundle updated = new Bundle(snapshot);
                updated.putBoolean(ModuleSettings.LOGS, v != 0);
                snapshot = updated;
            }
        } catch (Throwable ignored) {
        }
    }

    private static void registerGlobalLogsObserver(Context ctx) {
        if (!globalLogsRegistered.compareAndSet(false, true)) return;
        try {
            ctx.getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor(ModuleSettings.LOGS_GLOBAL_KEY),
                    false,
                    new ContentObserver(new Handler(Looper.getMainLooper())) {
                        @Override
                        public void onChange(boolean selfChange) {
                            Context c = context != null ? context : ctx;
                            readLogsFromGlobal(c);
                            notifyListeners();
                        }
                    });
        } catch (Throwable error) {
            globalLogsRegistered.set(false);
            logError("C17HomeToolkit[settings] failed to observe Settings.Global logs switch", error);
        }
    }

    /**
     * Runs inside system_server (always alive, uid 1000 holds WRITE_SECURE_SETTINGS).
     * Receives explicit package-targeted broadcast from module UI and writes Settings.Global.
     */
    private static void registerSystemLogsRelay(final Context sysContext) {
        if (!systemRelayRegistered.compareAndSet(false, true)) return;
        try {
            IntentFilter filter = new IntentFilter(ModuleSettings.ACTION_LOGS_SYNC);
            BroadcastReceiver relay = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent intent) {
                    if (intent == null || !ModuleSettings.ACTION_LOGS_SYNC.equals(intent.getAction())) return;
                    if (!intent.hasExtra(ModuleSettings.LOGS)) return;
                    boolean enabled = intent.getBooleanExtra(ModuleSettings.LOGS, ModuleSettings.DEFAULT_LOGS);
                    long token = Binder.clearCallingIdentity();
                    try {
                        Settings.Global.putInt(sysContext.getContentResolver(), ModuleSettings.LOGS_GLOBAL_KEY, enabled ? 1 : 0);
                    } catch (Throwable error) {
                        logError("C17HomeToolkit[settings] system relay failed writing Settings.Global logs", error);
                    } finally {
                        Binder.restoreCallingIdentity(token);
                    }
                    readLogsFromGlobal(sysContext);
                    notifyListeners();
                }
            };
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                sysContext.registerReceiver(relay, filter, Context.RECEIVER_EXPORTED);
            } else {
                sysContext.registerReceiver(relay, filter);
            }
        } catch (Throwable error) {
            systemRelayRegistered.set(false);
            logError("C17HomeToolkit[settings] failed to register system logs relay", error);
        }
    }

    private static void registerObserver(Handler handler, boolean quiet) {
        Context ctx = context;
        if (ctx == null || !observerRegistered.compareAndSet(false, true)) return;
        long token = Binder.clearCallingIdentity();
        try {
            ctx.getContentResolver().registerContentObserver(
                    ModuleSettings.URI,
                    false,
                    new ContentObserver(handler) {
                        @Override
                        public void onChange(boolean selfChange) {
                            reload(quiet);
                        }
                    });
        } catch (RuntimeException error) {
            observerRegistered.set(false);
            if (!quiet) {
                log(error);
            }
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    static boolean reload() {
        return reload(false);
    }

    static boolean reload(boolean quiet) {
        Context ctx = context;
        if (ctx == null) return false;
        long token = Binder.clearCallingIdentity();
        try {
            Bundle values = ctx.getContentResolver().call(ModuleSettings.URI, "read", null, null);
            if (values != null) {
                snapshot = values;
                readLogsFromGlobal(ctx);
                notifyListeners();
                return true;
            }
        } catch (RuntimeException error) {
            if (!quiet) {
                log(error);
            }
        } finally {
            Binder.restoreCallingIdentity(token);
        }
        return false;
    }

    private static void notifyListeners() {
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (Throwable error) {
                log(error);
            }
        }
    }

    /*
     * Every fix is permanently on. The module is meant to be install-and-forget,
     * so the settings screen exposes no toggles for fixes; a half-applied state
     * only produces black or missing home surfaces.
     */
    static boolean enableTriggerPanel() {
        return true;
    }

    static boolean fixLandscape() {
        return true;
    }

    static boolean niagaraA11yKeepAlive() {
        return true;
    }

    static boolean skipButtons() {
        return true;
    }

    static boolean skipGestures() {
        return true;
    }

    static boolean deferHomeSurface() {
        return true;
    }

    private static Boolean debugDeferOverride;

    private static boolean debugDeferOverride() {
        if (debugDeferOverride == null) {
            boolean value = true;
            Context ctx = context;
            if (ctx != null) {
                try {
                    value = Settings.Global.getInt(
                            ctx.getContentResolver(), "c17_debug_defer_home", 1) != 0;
                } catch (Throwable ignored) {
                    value = true;
                }
            }
            debugDeferOverride = value;
        }
        return debugDeferOverride;
    }

    static boolean deferHomeSurfaceForDebug() {
        return debugDeferOverride();
    }

    static boolean keepDefaultHome() {
        return true;
    }

    /** Only the log switch is live; every other fix is intentionally hard-wired on. */
    static boolean logsEnabled() {
        return snapshot.getBoolean(ModuleSettings.LOGS, ModuleSettings.DEFAULT_LOGS);
    }

    static void log(String message) {
        if (!logsEnabled()) return;
        XposedBridge.log(message);
    }

    static void log(Throwable error) {
        if (!logsEnabled()) return;
        XposedBridge.log(error);
    }

    /** Errors are always written to the Xposed log even when the user turned debug logs off. */
    static void logError(String message) {
        XposedBridge.log("C17HomeToolkit[ERR] " + message);
    }

    static void logError(String message, Throwable error) {
        logError(message);
        if (error != null) XposedBridge.log(error);
    }

    static void logError(Throwable error) {
        XposedBridge.log("C17HomeToolkit[ERR] " + String.valueOf(error));
        if (error != null) XposedBridge.log(error);
    }
}
