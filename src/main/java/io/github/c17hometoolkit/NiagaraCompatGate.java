package io.github.c17hometoolkit;

import android.content.ComponentName;
import android.content.Context;
import android.database.ContentObserver;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import java.util.concurrent.atomic.AtomicBoolean;

/** Android-side wrapper for PJZ110 + Niagara runtime gating and default HOME lookup. */
final class NiagaraCompatGate {
    private static final long FALLBACK_CACHE_TTL_MS = 2_000L;
    private static final AtomicBoolean OBSERVER_REGISTERED = new AtomicBoolean();
    private static volatile boolean observerActive = false;
    private static volatile String cachedDefaultHome = null;
    private static volatile long cachedAtMs = Long.MIN_VALUE;

    private NiagaraCompatGate() {}

    static boolean matchesTargetRuntime() {
        return NiagaraCompatPolicy.matchesTargetRuntime(Build.MODEL, Build.VERSION.SDK_INT);
    }

    /** Human-readable reason used when reporting an intentionally inactive group on health page. */
    static String gateMismatchReason() {
        return "runtime gate requires model=" + NiagaraCompatPolicy.TARGET_MODEL
                + " sdk=" + NiagaraCompatPolicy.TARGET_SDK + ", current model=" + Build.MODEL
                + " sdk=" + Build.VERSION.SDK_INT;
    }

    static String readDefaultHomePackage(Context app) {
        if (app == null) return null;
        ensureObserver(app);
        long now = SystemClock.uptimeMillis();
        if (cachedAtMs != Long.MIN_VALUE && (observerActive || now - cachedAtMs < FALLBACK_CACHE_TTL_MS)) {
            return cachedDefaultHome;
        }
        String pkg = readDefaultHomeUncached(app);
        cachedDefaultHome = pkg;
        cachedAtMs = now;
        return pkg;
    }

    private static String readDefaultHomeUncached(Context app) {
        String raw = Settings.Secure.getString(
                app.getContentResolver(), NiagaraCompatPolicy.DEFAULT_HOME_KEY);
        ComponentName home = raw == null ? null : ComponentName.unflattenFromString(raw);
        return home == null ? null : home.getPackageName();
    }

    private static void ensureObserver(Context app) {
        if (!OBSERVER_REGISTERED.compareAndSet(false, true)) return;
        Context ctx = app.getApplicationContext();
        final Context target = ctx != null ? ctx : app;
        try {
            target.getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(NiagaraCompatPolicy.DEFAULT_HOME_KEY),
                    false,
                    new ContentObserver(new Handler(Looper.getMainLooper())) {
                        @Override
                        public void onChange(boolean selfChange) {
                            cachedDefaultHome = readDefaultHomeUncached(target);
                            cachedAtMs = SystemClock.uptimeMillis();
                        }
                    });
            observerActive = true;
        } catch (Throwable ignored) {
            OBSERVER_REGISTERED.set(false);
            observerActive = false;
        }
    }

    static boolean isNiagaraDefaultHome(Context app) {
        return NiagaraCompatPolicy.isNiagaraPackage(readDefaultHomePackage(app));
    }
}
