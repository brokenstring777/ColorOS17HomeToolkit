package io.github.c17hometoolkit;

import android.content.ComponentName;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Hot-reloadable {@code com.android.launcher} fix for stacked dual mini windows under third-party
 * HOME (e.g. Niagara). Observes {@code OplusZoomTaskManagerInternal.recentAnimationFinished} and,
 * only when a non-stock HOME is active and another flexible task already exists, posts
 * {@code OplusZoomWindowManager.getInstance().hideZoomWindow(12)} after the transition completes.
 */
final class DualFlexibleSpreadHook {
    static final String GROUP_ID = "l_dual_flexible_spread";
    static final String GROUP_LABEL = "双小窗防重叠自动摊开";
    private static final String LOG_TAG = "C17M5F5";

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean FAILED = new AtomicBoolean(false);
    private static volatile Runnable pendingSpread;

    private DualFlexibleSpreadHook() {}

    static void install(ClassLoader loader, LauncherSymbols symbols) {
        if (!NiagaraCompatGate.matchesTargetRuntime()) {
            HookInstall.inactive(NiagaraCompatGate.gateMismatchReason());
            return;
        }
        try {
            Class<?> ztmClass = XposedHelpers.findClass(
                    "com.oplus.zoomwindow.OplusZoomTaskManagerInternal", loader);
            Method rafMethod = ztmClass.getDeclaredMethod("recentAnimationFinished",
                    int.class, int.class, Rect.class, int.class, Bundle.class,
                    boolean.class, boolean.class);
            if (rafMethod.getReturnType() != boolean.class) {
                HookInstall.fail("recentAnimationFinished return type mismatch: "
                        + rafMethod.getReturnType());
                return;
            }

            Class<?> zwmClass = XposedHelpers.findClass(
                    "com.oplus.zoomwindow.OplusZoomWindowManager", loader);
            Method getZwmInstance = zwmClass.getMethod("getInstance");
            Method hideZoomWindow = zwmClass.getMethod("hideZoomWindow", int.class);
            if (!Modifier.isStatic(getZwmInstance.getModifiers())
                    || hideZoomWindow.getReturnType() != void.class) {
                HookInstall.fail("OplusZoomWindowManager signature mismatch");
                return;
            }

            Class<?> homeObserver = XposedHelpers.findClass(symbols.homeObserverClass, loader);
            Method currentHome = homeObserver.getDeclaredMethod(symbols.homeObserverCurrentMethod);
            if (currentHome.getReturnType() != ComponentName.class
                    || !Modifier.isStatic(currentHome.getModifiers())) {
                HookInstall.fail("homeObserver currentHome signature mismatch");
                return;
            }
            currentHome.setAccessible(true);

            FAILED.set(false);
            HookInstall.track(XposedBridge.hookMethod(rafMethod, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (FAILED.get() || param.hasThrowable()) return;
                    try {
                        boolean ok = Boolean.TRUE.equals(param.getResult());
                        int taskId = param.args[0] instanceof Integer ? (Integer) param.args[0] : -1;
                        Bundle extra = param.args[4] instanceof Bundle ? (Bundle) param.args[4] : null;
                        boolean hasKey = false;
                        int otherCount = 0;
                        String keysInfo = "none";
                        if (extra != null && extra.containsKey(
                                DualFlexibleSpreadPolicy.EXTRA_FLEXIBLE_APPS_LIST)) {
                            hasKey = true;
                            Object raw = extra.getSerializable(
                                    DualFlexibleSpreadPolicy.EXTRA_FLEXIBLE_APPS_LIST);
                            if (raw instanceof Map<?, ?>) {
                                Map<?, ?> map = (Map<?, ?>) raw;
                                otherCount = DualFlexibleSpreadPolicy.countOtherTaskIds(
                                        map.keySet(), taskId);
                                keysInfo = String.valueOf(map.keySet());
                            } else {
                                keysInfo = raw == null ? "null" : raw.getClass().getSimpleName();
                            }
                        }

                        ComponentName home = (ComponentName) currentHome.invoke(null);
                        String homePkg = home == null ? null : home.getPackageName();
                        boolean spread = DualFlexibleSpreadPolicy.shouldSpread(
                                Build.MODEL, Build.VERSION.SDK_INT, homePkg,
                                ok, taskId, hasKey, otherCount);
                        if (HookSettings.logsEnabled()) {
                            Log.i(LOG_TAG, "RAF taskId=" + taskId + " ok=" + ok
                                    + " home=" + homePkg + " hasKey=" + hasKey
                                    + " others=" + otherCount + " keys=" + keysInfo
                                    + " spread=" + spread);
                        }
                        if (!spread) return;

                        long delayMs = DualFlexibleSpreadPolicy.delayMsForSpread(spread);
                        MAIN_HANDLER.post(() -> scheduleSpread(
                                getZwmInstance, hideZoomWindow, taskId, homePkg, delayMs));
                    } catch (Throwable error) {
                        HookInstall.noteRuntimeError(GROUP_ID, FAILED, error);
                    }
                }
            }));
            HookSettings.log("C17HomeToolkit[dual-spread]: installed (delayMs="
                    + DualFlexibleSpreadPolicy.SPREAD_DELAY_MS + ")");
        } catch (Throwable error) {
            HookInstall.fail(error);
        }
    }

    private static void scheduleSpread(Method getZwmInstance, Method hideZoomWindow,
            int taskId, String homePkg, long delayMs) {
        Runnable prev = pendingSpread;
        if (prev != null) {
            MAIN_HANDLER.removeCallbacks(prev);
        }
        Runnable task = new Runnable() {
            @Override
            public void run() {
                if (pendingSpread == this) pendingSpread = null;
                if (FAILED.get()) return;
                try {
                    Object zwm = getZwmInstance.invoke(null);
                    if (zwm == null) {
                        if (HookSettings.logsEnabled()) {
                            Log.w(LOG_TAG, "SPREAD_SKIP taskId=" + taskId + " zwm=null");
                        }
                        return;
                    }
                    hideZoomWindow.invoke(zwm, DualFlexibleSpreadPolicy.HIDE_ZOOM_FLAG_TO_MINI);
                    if (HookSettings.logsEnabled()) {
                        Log.i(LOG_TAG, "SPREAD_SENT taskId=" + taskId + " home=" + homePkg
                                + " flag=" + DualFlexibleSpreadPolicy.HIDE_ZOOM_FLAG_TO_MINI
                                + " delayMs=" + delayMs);
                    }
                } catch (Throwable error) {
                    HookInstall.noteRuntimeError(GROUP_ID, FAILED, error);
                }
            }
        };
        pendingSpread = task;
        MAIN_HANDLER.postDelayed(task, delayMs);
    }
}
