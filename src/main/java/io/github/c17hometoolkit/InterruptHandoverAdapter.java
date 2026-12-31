package io.github.c17hometoolkit;

import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.c17hometoolkit.XC_MethodHook.MethodHookParam;

/**
 * M4 runtime handover adapter bridging interrupted M3 {@code OPENING} launches (rc9 yield on
 * {@code type=1021} Recents merge) into {@code FallbackSwipeHandler}'s drag / close pipeline
 * ({@code h99.a}). Suppresses frame-1 full-screen square-corner jumps by smoothly blending the
 * captured {@code ck2.g} rect, scale, and corner radius into the incoming transform.
 */
final class InterruptHandoverAdapter {
    static final String GROUP_ID = "l_interrupt_handover";
    static final String GROUP_LABEL = "M4 双向打断无缝交接适配器";
    private static final String LOG_TAG = "C17M4";

    private static final InterruptHandoverPolicy.HandoverStore STORE =
            new InterruptHandoverPolicy.HandoverStore(InterruptHandoverPolicy.MAX_CONCURRENT_SESSIONS);
    private static final ConcurrentHashMap<String, Long> BLEND_START_MS = new ConcurrentHashMap<>();
    private static final Set<String> LOGGED_FIRST_BLEND = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean runtimeFailed = new AtomicBoolean(false);

    private static volatile boolean installed = false;
    private static volatile GestureBridgeSymbols.InterruptHandoverRefs refs;
    private static volatile Handler mainHandler;

    private InterruptHandoverAdapter() {}

    static boolean isInstalled() {
        return installed && !runtimeFailed.get();
    }

    static GestureBridgeSymbols.InterruptHandoverRefs refs() {
        return refs;
    }

    static void install(ClassLoader loader, LauncherSymbols symbols, long versionCode) {
        if (installed) return;
        StringBuilder err = new StringBuilder();
        final GestureBridgeSymbols.InterruptHandoverRefs resolved =
                GestureBridgeSymbols.resolveInterruptHandover(versionCode, loader, symbols, err);
        if (resolved == null) {
            Log.i(LOG_TAG, "L_HANDOVER_INACTIVE reason=" + err);
            HookInstall.inactive(err.toString());
            return;
        }
        refs = resolved;
        mainHandler = new Handler(Looper.getMainLooper());

        HookInstall.track(XposedBridge.hookMethod(resolved.rectTransformApplyMethod, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    handleRectTransformApplyBefore(resolved, param);
                } catch (Throwable error) {
                    HookInstall.noteRuntimeError(GROUP_ID, runtimeFailed, error);
                }
            }
        }));
        boolean tvsHooked = false;
        if (resolved.tvsApplyMethod != null) {
            HookInstall.track(XposedBridge.hookMethod(resolved.tvsApplyMethod, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        handleTvsApplyAfter(resolved, param);
                    } catch (Throwable error) {
                        HookInstall.noteRuntimeError(GROUP_ID, runtimeFailed, error);
                    }
                }
            }));
            tvsHooked = true;
        }
        installed = true;
        Log.i(LOG_TAG, "L_HANDOVER_INSTALLED ttlMs=" + InterruptHandoverPolicy.HANDOVER_TTL_MS
                + " blendMs=" + InterruptHandoverPolicy.HANDOVER_BLEND_DURATION_MS
                + " maxSlots=" + InterruptHandoverPolicy.MAX_CONCURRENT_SESSIONS
                + " tvsHook=" + tvsHooked);
    }

    /** Records or upgrades a mid-flight handover snapshot captured on rc9 Recents yield. */
    static void recordSnapshot(final InterruptHandoverPolicy.HandoverSnapshot snap) {
        if (snap == null || snap.taskId <= 0) return;
        final long nowMs = SystemClock.uptimeMillis();
        STORE.put(snap, nowMs);
        if (HookSettings.logsEnabled()) {
            Log.i(LOG_TAG, "HANDOVER_RECORDED taskId=" + snap.taskId + " gen=" + snap.gen
                    + " comp=" + snap.componentKey
                    + " fromCk2=" + snap.fromCk2Predict
                    + " rect=[" + round1(snap.left) + "," + round1(snap.top) + "]["
                    + round1(snap.right) + "," + round1(snap.bottom) + "]"
                    + " cornerR=" + round1(snap.cornerR)
                    + " vel=(" + round1(snap.vxPxPerSec) + "," + round1(snap.vyPxPerSec)
                    + "," + round1(snap.vwPxPerSec) + "," + round1(snap.vrPerSec) + ")"
                    + " ttlMs=" + snap.ttlMs);
        }
        Handler h = mainHandler;
        if (h != null) {
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    expireIfStillPresent(snap.taskId, snap.gen);
                }
            }, snap.ttlMs + 40L);
        }
    }

    static InterruptHandoverPolicy.HandoverSnapshot peekValid(int taskId) {
        if (STORE.size() == 0 || taskId <= 0) return null;
        return STORE.peekValid(taskId, SystemClock.uptimeMillis());
    }

    static void clearForTask(int taskId, long gen) {
        if (taskId <= 0) return;
        if (STORE.removeIfMatch(taskId, gen)) {
            String key = taskId + "@" + gen;
            BLEND_START_MS.remove(key);
            LOGGED_FIRST_BLEND.remove(key);
            releaseDirectorDraggingSlotIfMatch(taskId, gen);
        }
    }

    static void onClosingD0ForAnyHandover(long nowMs) {
        if (STORE.size() == 0) return;
        STORE.pruneExpired(nowMs);
    }

    private static void expireIfStillPresent(int taskId, long gen) {
        if (STORE.removeIfMatch(taskId, gen)) {
            String key = taskId + "@" + gen;
            BLEND_START_MS.remove(key);
            LOGGED_FIRST_BLEND.remove(key);
            releaseDirectorDraggingSlotIfMatch(taskId, gen);
            if (HookSettings.logsEnabled()) {
                Log.i(LOG_TAG, "HANDOVER_EXPIRED taskId=" + taskId + " gen=" + gen);
            }
        }
    }

    private static long getOrInitBlendStart(String key, long nowMs) {
        Long prev = BLEND_START_MS.putIfAbsent(key, nowMs);
        return prev != null ? prev.longValue() : nowMs;
    }

    private static void releaseDirectorDraggingSlotIfMatch(int taskId, long gen) {
        try {
            TransitionDirectorPolicy dir = GestureDirectorBridge.director();
            if (dir.stateOf(taskId) == TransitionDirectorPolicy.State.DRAGGING
                    && (gen <= 0L || dir.genOf(taskId) == gen)) {
                dir.dispatch(TransitionDirectorPolicy.Event.FORCE_RESET, taskId, SystemClock.uptimeMillis());
            }
        } catch (Throwable ignored) {
        }
    }

    private static void handleTvsApplyAfter(GestureBridgeSymbols.InterruptHandoverRefs r,
                                            MethodHookParam param) throws Exception {
        if (runtimeFailed.get() || STORE.size() == 0) return;
        if (GestureDirectorBridge.isBreakerTrippedCachedAsyncRefresh()) {
            STORE.clear();
            BLEND_START_MS.clear();
            LOGGED_FIRST_BLEND.clear();
            return;
        }
        if (param == null || param.thisObject == null || param.args == null || param.args.length < 2) return;
        Object uoa = param.args[0];
        Object target = param.args[1];
        if (uoa == null || target == null) return;
        if (r.vc9ActivityTypeField.getInt(target) == 2) return; // skip HOME target
        int taskId = r.vc9TaskIdField.getInt(target);
        long nowMs = SystemClock.uptimeMillis();
        InterruptHandoverPolicy.HandoverSnapshot snap = STORE.peekValid(taskId, nowMs);
        if (snap == null) return;

        Object curRectObj = r.tvsCurRectField.get(param.thisObject);
        if (!(curRectObj instanceof RectF)) return;
        RectF inCur = (RectF) curRectObj;
        if (!InterruptHandoverPolicy.isValidRect(inCur.left, inCur.top, inCur.right, inCur.bottom)) return;
        float inScale = Math.max(0.01f, inCur.width() / snap.fullW);
        float inBufR = 0f;
        if (r.tvsCornerMethod != null) {
            Object rv = r.tvsCornerMethod.invoke(param.thisObject);
            if (rv instanceof Float && Float.isFinite((Float) rv)) inBufR = (Float) rv;
        }
        float inScreenR = Math.max(0f, inBufR * inScale);
        String key = snap.taskId + "@" + snap.gen;
        long blendStartMs = getOrInitBlendStart(key, nowMs);
        long elapsedMs = nowMs - snap.capturedAtMs;

        if (!InterruptHandoverPolicy.shouldSuppressFullScreenJumpFromStart(
                snap, blendStartMs, inCur.left, inCur.top, inCur.right, inCur.bottom, inScreenR,
                nowMs, InterruptHandoverPolicy.HANDOVER_BLEND_DURATION_MS)) {
            STORE.removeIfMatch(snap.taskId, snap.gen);
            BLEND_START_MS.remove(key);
            LOGGED_FIRST_BLEND.remove(key);
            releaseDirectorDraggingSlotIfMatch(snap.taskId, snap.gen);
            if (HookSettings.logsEnabled()) {
                Log.i(LOG_TAG, "HANDOVER_CONVERGED src=tvs taskId=" + snap.taskId + " gen=" + snap.gen
                        + " elapsedMs=" + elapsedMs + " blendEl=" + (nowMs - blendStartMs)
                        + " inRect=" + inCur.toShortString()
                        + " inScreenR=" + round1(inScreenR));
            }
            return;
        }

        float[] b = InterruptHandoverPolicy.blendRectFromStart(
                snap, blendStartMs, inCur.left, inCur.top, inCur.right, inCur.bottom,
                nowMs, InterruptHandoverPolicy.HANDOVER_BLEND_DURATION_MS);
        float bw = Math.max(1f, b[2] - b[0]);
        float bh = Math.max(1f, b[3] - b[1]);
        float effScale = Math.max(0.01f, bw / snap.fullW);
        int cropW = Math.max(1, Math.round(snap.fullW));
        int cropH = Math.max(1, Math.min(Math.round(snap.fullH), Math.round(bh / effScale)));
        float bScreenR = InterruptHandoverPolicy.blendCornerRadiusFromStart(
                snap, blendStartMs, inScreenR, nowMs, InterruptHandoverPolicy.HANDOVER_BLEND_DURATION_MS);
        float bBufR = LaunchBridgePolicy.clampedBufferCornerRadius(bScreenR, effScale, cropW, cropH);

        Matrix m = new Matrix();
        m.setScale(effScale, effScale);
        m.postTranslate(b[0], b[1]);
        r.uoaSetMatrixMethod.invoke(uoa, m);
        r.uoaSetCropMethod.invoke(uoa, new Rect(0, 0, cropW, cropH));
        if (r.uoaSetSmoothCornerMethod != null) {
            r.uoaSetSmoothCornerMethod.invoke(uoa, bBufR, 2.7f);
        } else if (r.uoaSetCornerMethod != null) {
            r.uoaSetCornerMethod.invoke(uoa, bBufR);
        }

        if (LOGGED_FIRST_BLEND.add(key) && HookSettings.logsEnabled()) {
            Log.i(LOG_TAG, "HANDOVER_BLEND_START src=tvs taskId=" + snap.taskId + " gen=" + snap.gen
                    + " elapsedMs=" + elapsedMs + " blendEl=" + (nowMs - blendStartMs)
                    + " snapRect=[" + round1(snap.left) + "," + round1(snap.top) + "]["
                    + round1(snap.right) + "," + round1(snap.bottom) + "]"
                    + " inRect=" + inCur.toShortString()
                    + " outRect=[" + round1(b[0]) + "," + round1(b[1]) + "]["
                    + round1(b[2]) + "," + round1(b[3]) + "]"
                    + " snapR=" + round1(snap.cornerR) + " inR=" + round1(inScreenR)
                    + " outBufR=" + round1(bBufR));
        }
    }

    private static void handleRectTransformApplyBefore(GestureBridgeSymbols.InterruptHandoverRefs r,
                                                       MethodHookParam param) throws Exception {
        if (runtimeFailed.get() || STORE.size() == 0) return;
        if (GestureDirectorBridge.isBreakerTrippedCachedAsyncRefresh()) {
            STORE.clear();
            BLEND_START_MS.clear();
            LOGGED_FIRST_BLEND.clear();
            return;
        }
        if (param == null || param.args == null || param.args.length < 8) return;
        Object g99 = param.args[0];
        Object targetsObj = param.args[1];
        Object curRectObj = param.args[5];
        if (g99 == null || !(targetsObj instanceof Object[]) || !(curRectObj instanceof RectF)) return;

        Object[] targets = (Object[]) targetsObj;
        int matchedTaskId = -1;
        for (Object target : targets) {
            if (target == null) continue;
            int actType = r.vc9ActivityTypeField.getInt(target);
            if (actType == 2) continue; // skip HOME target
            int tid = r.vc9TaskIdField.getInt(target);
            if (tid > 0 && STORE.peekValid(tid, SystemClock.uptimeMillis()) != null) {
                matchedTaskId = tid;
                break;
            }
        }
        if (matchedTaskId <= 0) return;

        long nowMs = SystemClock.uptimeMillis();
        InterruptHandoverPolicy.HandoverSnapshot snap = STORE.peekValid(matchedTaskId, nowMs);
        if (snap == null) return;

        RectF inCur = (RectF) curRectObj;
        if (!InterruptHandoverPolicy.isValidRect(inCur.left, inCur.top, inCur.right, inCur.bottom)) {
            return;
        }
        float inScale = Math.max(0.01f, inCur.width() / snap.fullW);
        float inBufR = r.g99RadiusField.getFloat(g99);
        float inScreenR = Math.max(0f, inBufR * inScale);
        String key = snap.taskId + "@" + snap.gen;
        long blendStartMs = getOrInitBlendStart(key, nowMs);
        long elapsedMs = nowMs - snap.capturedAtMs;

        if (!InterruptHandoverPolicy.shouldSuppressFullScreenJumpFromStart(
                snap, blendStartMs, inCur.left, inCur.top, inCur.right, inCur.bottom, inScreenR,
                nowMs, InterruptHandoverPolicy.HANDOVER_BLEND_DURATION_MS)) {
            STORE.removeIfMatch(snap.taskId, snap.gen);
            BLEND_START_MS.remove(key);
            LOGGED_FIRST_BLEND.remove(key);
            releaseDirectorDraggingSlotIfMatch(snap.taskId, snap.gen);
            if (HookSettings.logsEnabled()) {
                Log.i(LOG_TAG, "HANDOVER_CONVERGED taskId=" + snap.taskId + " gen=" + snap.gen
                        + " elapsedMs=" + elapsedMs + " blendEl=" + (nowMs - blendStartMs)
                        + " inRect=" + inCur.toShortString()
                        + " inScreenR=" + round1(inScreenR));
            }
            return;
        }

        float[] b = InterruptHandoverPolicy.blendRectFromStart(
                snap, blendStartMs, inCur.left, inCur.top, inCur.right, inCur.bottom,
                nowMs, InterruptHandoverPolicy.HANDOVER_BLEND_DURATION_MS);
        RectF blended = new RectF(b[0], b[1], b[2], b[3]);
        param.args[5] = blended;

        float effScale = Math.max(0.01f, blended.width() / snap.fullW);
        float bScreenR = InterruptHandoverPolicy.blendCornerRadiusFromStart(
                snap, blendStartMs, inScreenR, nowMs, InterruptHandoverPolicy.HANDOVER_BLEND_DURATION_MS);
        float cropW = snap.fullW;
        float cropH = Math.max(1f, Math.min(snap.fullH, blended.height() / effScale));
        float bBufR = LaunchBridgePolicy.clampedBufferCornerRadius(bScreenR, effScale, cropW, cropH);

        r.g99RadiusField.setFloat(g99, bBufR);
        r.g99ScaleField.setFloat(g99, effScale);

        if (LOGGED_FIRST_BLEND.add(key) && HookSettings.logsEnabled()) {
            Log.i(LOG_TAG, "HANDOVER_BLEND_START taskId=" + snap.taskId + " gen=" + snap.gen
                    + " elapsedMs=" + elapsedMs + " blendEl=" + (nowMs - blendStartMs)
                    + " snapRect=[" + round1(snap.left) + "," + round1(snap.top) + "]["
                    + round1(snap.right) + "," + round1(snap.bottom) + "]"
                    + " inRect=" + inCur.toShortString()
                    + " outRect=" + blended.toShortString()
                    + " snapR=" + round1(snap.cornerR) + " inR=" + round1(inScreenR)
                    + " outBufR=" + round1(bBufR));
        }
    }

    /** Utility to read predicted next rect & velocities from ck2.g(...) safely (read-only). */
    static InterruptHandoverPolicy.HandoverSnapshot captureFromCk2(
            Object ck2Obj, int taskId, long gen, String componentKey, long nowMs,
            float fallbackLeft, float fallbackTop, float fallbackRight, float fallbackBottom,
            float fallbackCornerR, float fallbackWinAlpha,
            float fullW, float fullH, float displayCornerR) {
        float l = fallbackLeft, t = fallbackTop, rt = fallbackRight, b = fallbackBottom;
        float vx = 0f, vy = 0f, vw = 0f, vr = 0f;
        boolean fromCk2 = false;
        GestureBridgeSymbols.InterruptHandoverRefs r = refs;
        if (ck2Obj != null && r != null && r.ck2CopyNextMethod != null && r.rotationNoneEnum != null) {
            try {
                RectF targetRect = new RectF(0f, 0f, fullW, fullH);
                Object nextCk2 = r.ck2CopyNextMethod.invoke(ck2Obj,
                        targetRect, 0f, 0f, r.rotationNoneEnum,
                        Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, Boolean.TRUE);
                if (nextCk2 != null) {
                    if (r.ck2StartRectField != null) {
                        Object rectObj = r.ck2StartRectField.get(nextCk2);
                        if (rectObj instanceof RectF) {
                            RectF nr = (RectF) rectObj;
                            if (InterruptHandoverPolicy.isValidRect(nr.left, nr.top, nr.right, nr.bottom)) {
                                // Only adopt predicted rect when valid and finite; prefer latest rendered
                                // fallback rect if closer to avoid any 1-frame forward leap on interrupt.
                                if (!InterruptHandoverPolicy.isValidRect(l, t, rt, b)) {
                                    l = nr.left; t = nr.top; rt = nr.right; b = nr.bottom;
                                }
                                fromCk2 = true;
                            }
                        }
                    }
                    vx = readFloatQuiet(r.ck2VelXField, nextCk2);
                    vy = readFloatQuiet(r.ck2VelYField, nextCk2);
                    vw = readFloatQuiet(r.ck2VelWField, nextCk2);
                    vr = readFloatQuiet(r.ck2VelRField, nextCk2);
                    fromCk2 = true;
                }
            } catch (Throwable ignored) {
            }
        }
        return new InterruptHandoverPolicy.HandoverSnapshot(
                taskId, gen, componentKey, nowMs, InterruptHandoverPolicy.HANDOVER_TTL_MS,
                l, t, rt, b, fallbackCornerR, fallbackWinAlpha,
                vx, vy, vw, vr, fullW, fullH, displayCornerR, fromCk2);
    }

    private static float readFloatQuiet(java.lang.reflect.Field f, Object obj) {
        if (f == null || obj == null) return 0f;
        try {
            float v = f.getFloat(obj);
            return Float.isFinite(v) ? v : 0f;
        } catch (Throwable ignored) {
            return 0f;
        }
    }

    private static String round1(float v) {
        return String.format(java.util.Locale.US, "%.1f", v);
    }
}
