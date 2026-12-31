package io.github.c17hometoolkit;

import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import android.view.SurfaceControl;
import android.view.animation.AnimationUtils;
import android.view.animation.Interpolator;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.c17hometoolkit.XC_MethodHook.MethodHookParam;

/**
 * Runtime adapter for M2 full-gesture tuning and Gate 2 G-A (240ms) integration inside
 * {@code com.android.launcher}. Shares existing D0/y1 hooks via single-entry dispatch (no
 * duplicate conflicting hooks) and owns one read-only {@code er7.g1()} completion observer hook.
 */
final class FullGestureTuningHook {
    private static final String GROUP_ID = "l_full_gesture_tuning";
    private static final String LOG_TAG = "C17M2";

    private static final AtomicBoolean runtimeFailed = new AtomicBoolean(false);
    private static final AtomicBoolean gaPendingLog = new AtomicBoolean(false);

    private static final Interpolator LANDSCAPE_EXIT_INTERPOLATOR =
            new Interpolator() {
                @Override
                public float getInterpolation(float input) {
                    return FullGestureTuningPolicy.landscapeExitInterpolation(input);
                }
            };

    private static final Interpolator QUICK_SWITCH_INTERPOLATOR =
            new Interpolator() {
                @Override
                public float getInterpolation(float input) {
                    return FullGestureTuningPolicy.quickSwitchInterpolation(input);
                }
            };

    private static volatile boolean installed = false;
    private static volatile boolean runtimeReady = false;
    private static GestureBridgeSymbols.Gate2Refs gate2Refs;

    private static volatile WeakReference<Object> lastGaRecentsViewRef = new WeakReference<>(null);
    private static volatile long lastGaSeq = -1L;
    private static volatile long lastGaAtUptimeMs = 0L;

    private FullGestureTuningHook() {}

    static void setInstalled(boolean value) {
        installed = value;
    }

    static boolean isActive() {
        return installed && runtimeReady && !runtimeFailed.get();
    }

    static void install(ClassLoader loader, LauncherSymbols symbols, long versionCode) {
        StringBuilder err = new StringBuilder();
        final GestureBridgeSymbols.Gate2Refs refs =
                GestureBridgeSymbols.resolveGate2(versionCode, loader, symbols, err);
        if (refs == null) {
            runtimeReady = false;
            HookInstall.inactive("gate2 shape: " + err);
            return;
        }
        // Single non-conflicting read-only observer verifying G-A converges naturally via er7.g1().
        HookInstall.track(XposedBridge.hookMethod(refs.gate2EndMethod, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    if (!gaPendingLog.get() || param.thisObject == null) return;
                    if (lastGaRecentsViewRef.get() != param.thisObject) return;
                    if (!gaPendingLog.compareAndSet(true, false)) return;
                    if (HookSettings.logsEnabled()) {
                        long elapsed = SystemClock.uptimeMillis() - lastGaAtUptimeMs;
                        Log.i(LOG_TAG, "GATE2_NATURAL_COMPLETE seq=" + lastGaSeq
                                + " elapsedMs=" + elapsed);
                    }
                } catch (Throwable error) {
                    HookInstall.noteRuntimeError(GROUP_ID, runtimeFailed, error);
                }
            }
        }));
        gate2Refs = refs;
        runtimeReady = true;
        HookSettings.log("C17HomeToolkit: M2 full-gesture tuning installed (G-A=240ms, landscape VSync, M2-R1 recents, quick-switch curve+interrupt)");
    }

    /**
     * Sub-item 0: Gate 2 G-A (240ms) called from GestureDirectorBridge.onBeforeD0 strictly on
     * portrait normal HOME bridge sessions (already excluded triggerSelectedType != 0, inSelected,
     * and landscape upstream). Gated by {@code enhancedAllowed} (sessionEnhanced && !breakerTripped).
     */
    static void onPortraitHomeD0Before(Object handler, boolean enhancedAllowed, long seq) {
        if (!isActive() || !enhancedAllowed || handler == null) return;
        GestureBridgeSymbols.Gate2Refs r = gate2Refs;
        if (r == null) return;
        try {
            Object recentsView = r.swipeRecentsField.get(handler);
            if (recentsView == null) return;
            Object overScroller = r.recentsScrollerField.get(recentsView);
            if (overScroller == null) return;
            Object spline = r.overScrollerInnerField.get(overScroller);
            if (spline == null) return;

            int state = r.splineStateField.getInt(spline);
            boolean finished = r.splineFinishedField.getBoolean(spline);
            int oldDur = r.splineDurationField.getInt(spline);
            int oldSplineDur = r.splineSplineDurField.getInt(spline);
            long oldStart = r.splineStartTimeField.getLong(spline);
            long nowAnim = AnimationUtils.currentAnimationTimeMillis();

            FullGestureTuningPolicy.Gate2Plan plan = FullGestureTuningPolicy.planGate2Scroll(
                    enhancedAllowed, true, false, false, state, finished, oldDur, oldStart, nowAnim);
            if (!plan.apply) {
                if (HookSettings.logsEnabled()) {
                    Log.i(LOG_TAG, "GA_SKIP seq=" + seq + " st=" + state
                            + " fin=" + finished + " oldDur=" + oldDur
                            + " oldSDur=" + oldSplineDur + " reason=" + plan.reason);
                }
                return;
            }

            r.splineDurationField.setInt(spline, plan.targetDurationMs);
            r.splineSplineDurField.setInt(spline, plan.targetDurationMs);
            r.splineStartTimeField.setLong(spline, plan.newStartTimeMs);

            lastGaRecentsViewRef = new WeakReference<>(recentsView);
            lastGaSeq = seq;
            lastGaAtUptimeMs = SystemClock.uptimeMillis();
            gaPendingLog.set(true);

            if (HookSettings.logsEnabled()) {
                Log.i(LOG_TAG, "GA_APPLIED seq=" + seq + " st=" + state
                        + " oldDur=" + oldDur + " oldSDur=" + oldSplineDur
                        + " newDur=" + plan.targetDurationMs
                        + " oldStart=" + oldStart + " newStart=" + plan.newStartTimeMs
                        + " nowAnim=" + nowAnim);
            }
        } catch (Throwable error) {
            HookInstall.noteRuntimeError(GROUP_ID, runtimeFailed, error);
        }
    }

    /**
     * Sub-items 2 & 3: Single-entry dispatch from D0.beforeHookedMethod BEFORE the HOME-only filter.
     * Interrupts any active M1 CLOSING session immediately on RECENTS / NEW_TASK / LAST_TASK,
     * preserves native OSpringInterpolator + 700/340ms for RECENTS (M2-R1), and upgrades the
     * 480ms DecelerateInterpolator quick-switch main VA/VOBJ curve without reordering tasks.
     */
    static void onBeforeD0Dispatch(Object handler, Object[] args, boolean isFallback,
                                   int triggerSelectedType, boolean inSelected,
                                   boolean isFullyGestural) {
        if (!isFallback || handler == null || args == null || args.length < 5) return;
        try {
            String target = String.valueOf(args[4]);
            boolean closingActive = GestureDirectorBridge.isClosingSessionActive();

            if (FullGestureTuningPolicy.TARGET_RECENTS.equals(target)) {
                if (triggerSelectedType == 0 && !inSelected) {
                    TriggerFocusHook.notifyRecentsSettling(handler);
                }
                if (FullGestureTuningPolicy.shouldInterruptClosingForRecents(true, target, closingActive)) {
                    GestureDirectorBridge.interruptClosingSession(target, false, handler);
                }
                if (isActive() && FullGestureTuningPolicy.shouldCoordinateRecents(
                        true, target, triggerSelectedType, inSelected, isFullyGestural)) {
                    long dur = args[2] instanceof Long ? (Long) args[2] : -1L;
                    String interpCls = args[3] != null ? args[3].getClass().getName() : "null";
                    boolean keep = FullGestureTuningPolicy.shouldKeepNativeRecentsCurve(interpCls, dur);
                    if (HookSettings.logsEnabled()) {
                        Log.i(LOG_TAG, "RECENTS_M2R1 dur=" + dur + " interp=" + interpCls
                                + " keptNative=" + keep + " interruptedClose=" + closingActive);
                    }
                }
                return;
            }

            if (FullGestureTuningPolicy.isQuickSwitchTarget(target)) {
                TriggerFocusHook.notifyGestureLeavingRecents(handler);
                if (FullGestureTuningPolicy.shouldInterruptClosingForQuickSwitch(true, target, closingActive)) {
                    GestureDirectorBridge.interruptClosingSession(target, true, handler);
                }
                if (!isActive() || !(args[2] instanceof Long) || args[3] == null) return;
                long dur = (Long) args[2];
                String interpCls = args[3].getClass().getName();
                boolean enhancedAllowed = GestureDirectorBridge.refreshAndCheckEnhancedAllowed();
                if (FullGestureTuningPolicy.shouldApplyQuickSwitchCurve(
                        enhancedAllowed, true, target, triggerSelectedType, inSelected,
                        isFullyGestural, dur, interpCls)) {
                    args[3] = QUICK_SWITCH_INTERPOLATOR;
                    if (HookSettings.logsEnabled()) {
                        Log.i(LOG_TAG, "QS_CURVE_APPLIED target=" + target
                                + " dur=" + dur + " origInterp=" + interpCls
                                + " interruptedClose=" + closingActive);
                    }
                }
            }
        } catch (Throwable error) {
            HookInstall.noteRuntimeError(GROUP_ID, runtimeFailed, error);
        }
    }

    /**
     * Sub-item 1 (curve): Safe critically-damped exit curve (k=420, zeta=1.0 normalized over 160ms)
     * on landscape ordinary HOME D0 while keeping args[2] == 160L untouched.
     */
    static void maybeTuneLandscapeExitD0(Object[] args, boolean isFallback, boolean isLandscape,
                                         int triggerSelectedType, boolean inSelected,
                                         boolean isFullyGestural) {
        if (!isActive() || args == null || args.length < 5 || !(args[2] instanceof Long)) return;
        try {
            String target = String.valueOf(args[4]);
            long dur = (Long) args[2];
            boolean enhancedAllowed = GestureDirectorBridge.refreshAndCheckEnhancedAllowed();
            if (!FullGestureTuningPolicy.shouldTuneLandscapeExitCurve(
                    enhancedAllowed, isFallback, target, isLandscape,
                    triggerSelectedType, inSelected, isFullyGestural, dur)) {
                return;
            }
            if (args[3] == null || !(args[3] instanceof Interpolator)) return;
            String origInterp = args[3].getClass().getName();
            args[3] = LANDSCAPE_EXIT_INTERPOLATOR;
            if (HookSettings.logsEnabled()) {
                Log.i(LOG_TAG, "LANDSCAPE_CURVE_APPLIED dur=" + dur + " origInterp=" + origInterp);
            }
        } catch (Throwable error) {
            HookInstall.noteRuntimeError(GROUP_ID, runtimeFailed, error);
        }
    }

    /**
     * Sub-item 1 (black-frame fix): After Home leash arrives in lp3.y1 (already shown/submitted
     * via zhb.a -> ViewRootImpl RT frame callback), wait >=1 VSync (>=8.3ms on 120Hz, capped at
     * 2 Choreographer frame callbacks) before invoking the single-shot finish action.
     */
    static void scheduleLandscapeVsyncFinish(Handler mainHandler, Runnable finishOnce,
                                             Object firstTarget, int triggerSelectedType,
                                             boolean inSelected) {
        if (finishOnce == null) return;
        if (!FullGestureTuningPolicy.shouldWaitVsyncAfterHomeAppeared(
                2, true, triggerSelectedType, inSelected)) {
            finishOnce.run();
            return;
        }
        final boolean leashValid = isHomeLeashValid(firstTarget);
        final long arrivalNs = System.nanoTime();
        final int[] frames = {0};
        final Choreographer choreographer;
        try {
            choreographer = Choreographer.getInstance();
        } catch (Throwable ignored) {
            if (mainHandler != null) mainHandler.postDelayed(finishOnce, 16L);
            else finishOnce.run();
            return;
        }

        final Choreographer.FrameCallback[] cbHolder = new Choreographer.FrameCallback[1];
        cbHolder[0] = new Choreographer.FrameCallback() {
            @Override
            public void doFrame(long frameTimeNanos) {
                frames[0]++;
                long elapsedNs = System.nanoTime() - arrivalNs;
                if (FullGestureTuningPolicy.shouldFinishAfterVsync(frames[0], elapsedNs)) {
                    if (HookSettings.logsEnabled()) {
                        Log.i(LOG_TAG, "LANDSCAPE_Y1_VSYNC_FINISH frames=" + frames[0]
                                + " elapsedMs=" + String.format(java.util.Locale.US, "%.2f", elapsedNs / 1e6)
                                + " leashValid=" + leashValid);
                    }
                    finishOnce.run();
                } else {
                    choreographer.postFrameCallback(cbHolder[0]);
                }
            }
        };
        choreographer.postFrameCallback(cbHolder[0]);
    }

    private static boolean isHomeLeashValid(Object targetObj) {
        GestureBridgeSymbols.Gate2Refs r = gate2Refs;
        if (targetObj == null || r == null || r.vc9LeashField == null) return false;
        try {
            Object sc = r.vc9LeashField.get(targetObj);
            return sc instanceof SurfaceControl && ((SurfaceControl) sc).isValid();
        } catch (Throwable ignored) {
            return false;
        }
    }
}
