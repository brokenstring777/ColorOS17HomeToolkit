package io.github.c17hometoolkit;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.RemoteException;
import android.os.SystemClock;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runtime adapter for the GNC (gesture_nav_contract_v1) spring-retarget bridge on OplusLauncher 17.6.4.
 *
 * <p>Verified root cause: on portrait HOME gestures to a third-party desktop, D0 runs with unpressed
 * stock duration (250ms), and SwipeToHomeAnimCreator's rect spring (ck2) starts toward the bottom
 * virtual slot because ip3.w is empty when the spring is built. Niagara's reply arrives ~25-35ms later
 * with the real icon rect, but when S3=false ip3.accept only updates w without retargeting ck2 (factory
 * B is null) and never reaches ip3.G's finish_callback sender (y stays false). The leash therefore
 * drifts toward the bottom slot with a long exponential tail until native D0 cleanup removes it.
 *
 * <p>Bridge interventions:
 * <ol>
 *   <li>Keep D0 unpressed at stock duration (250ms) and keep the home leash surface shown during the
 *       active bridge session (900ms window since latest D0) so the desktop background never flashes.</li>
 *   <li>On ip3.accept with a non-empty icon position, retarget the running ck2 spring once via official
 *       ck2.G(pos, -1f), update $targetRect, and boost centerX/rectY/width/ratio stiffness by
 *       {@link GncBridgePolicy#STIFFNESS_BOOST} (stock damping ratio kept, no overshoot).</li>
 *   <li>In the 13-arg static leash-write method ($7.a, before h99 writes the leash), scale per-frame
 *       output leash alpha (g99.b) by GncBridgePolicy.alphaScaleAt(elapsed) once an icon target has
 *       been accepted, so it reaches exact 0 by {@link GncBridgePolicy#FADE_END_MS} right on the icon.
 *       Output-only: internal spring alpha state is untouched.</li>
 *   <li>Send the real finish_callback (z) exactly once at finishSendDelayMs (238ms for 250ms D0), flush
 *       a previous unsent factory once on chained gestures, and on timeout never fabricate callbacks
 *       (only run the home-surface show backstop).</li>
 * </ol>
 */
final class GncFinishBridge {
    private static final String TAG = "C17HomeToolkit: ";
    private static final String GROUP_ID = "l_gnc_finish_bridge";
    private static final long HOME_SHOW_WINDOW_MS = 900L;

    private static final Object LOCK = new Object();
    private static final GncBridgePolicy POLICY = new GncBridgePolicy();
    private static final AtomicBoolean runtimeFailed = new AtomicBoolean(false);

    private static volatile boolean installed = false;
    private static volatile boolean runtimeReady = false;
    private static volatile boolean cachedThirdPartyHome = true;
    private static volatile long homeRoleCheckedAtMs = Long.MIN_VALUE;

    private static Context appContext;
    private static Handler mainHandler;
    private static Field fallbackPendingHomeFactoryField;
    private static Method isOtherDeskMethod;
    private static Field factoryTargetField;
    private static Field factoryMsgField;
    private static Field factorySentField;

    private static Field cbSpringRefField;
    private static Field cbTargetRectField;
    private static Field cbHomeFactoryField;
    private static Class<?> cbClass;
    private static Field objectRefElementField;
    private static Method springRetargetMethod;
    private static Method springUpdateParamMethod;

    private static Field ckStiffXField;
    private static Field ckStiffYField;
    private static Field ckStiffWField;
    private static Field ckStiffRatioField;
    private static Field g99AlphaField;

    private static WeakReference<Object> currentHandlerRef = new WeakReference<>(null);
    private static WeakReference<Object> currentFactoryRef = new WeakReference<>(null);
    private static WeakReference<Object> lastBoundFactoryRef = new WeakReference<>(null);
    private static RectF acceptedTarget = null;
    private static RectF appliedTarget = null;
    private static long gestureStartMs = 0L;
    private static volatile long sessionShowUntilMs = 0L;
    private static Runnable timeoutRunnable;
    private static Runnable finishSendRunnable;

    private static final class LeashShow {
        final WeakReference<Object> propsRef;
        final Method showMethod;

        LeashShow(Object props, Method showMethod) {
            this.propsRef = new WeakReference<>(props);
            this.showMethod = showMethod;
        }
    }

    private static final WeakHashMap<Object, LeashShow> homeLeashes = new WeakHashMap<>();

    private GncFinishBridge() {}

    static void setInstalled(boolean value) {
        installed = value;
    }

    static void install(Context app, ClassLoader loader, LauncherSymbols symbols, long versionCode) throws Throwable {
        String issue = GncBridgeSymbols.checkShape(versionCode, loader, symbols);
        if (issue != null) {
            HookInstall.inactive(issue);
            return;
        }

        Class<?> factoryCls = XposedHelpers.findClass(symbols.homeFactoryClass, loader);
        Class<?> fallbackCls = XposedHelpers.findClass(symbols.fallbackSwipeClass, loader);
        Field pendingFactoryField = fallbackCls.getDeclaredField(symbols.fallbackPendingHomeFactoryField);
        pendingFactoryField.setAccessible(true);
        Method otherDeskM = null;
        try {
            if (LauncherSymbols.isNonEmpty(symbols.homeObserverClass)
                    && LauncherSymbols.isNonEmpty(symbols.homeObserverIsOtherDeskMethod)) {
                Class<?> observerCls = XposedHelpers.findClass(symbols.homeObserverClass, loader);
                Method m = XposedHelpers.findMethodExact(observerCls, symbols.homeObserverIsOtherDeskMethod);
                if (Modifier.isStatic(m.getModifiers())) otherDeskM = m;
            }
        } catch (Throwable ignored) {
            // Optional zero-IPC fast path; falls back to cached PackageManager check.
        }
        Field targetField = factoryCls.getDeclaredField(GncBridgeSymbols.TARGET_RECT_FIELD);
        Field msgField = factoryCls.getDeclaredField(GncBridgeSymbols.CALLBACK_MSG_FIELD);
        Field sentField = factoryCls.getDeclaredField(GncBridgeSymbols.SENT_FLAG_FIELD);
        targetField.setAccessible(true);
        msgField.setAccessible(true);
        sentField.setAccessible(true);

        Class<?> cbCls = XposedHelpers.findClass(GncBridgeSymbols.SPRING_CALLBACK_CLASS, loader);
        Method onUpdateMethod = cbCls.getDeclaredMethod(
                GncBridgeSymbols.SPRING_UPDATE_METHOD,
                RectF.class, float.class, float.class, float.class, float.class, float.class);
        Field springRefField = cbCls.getDeclaredField(GncBridgeSymbols.CB_SPRING_REF_FIELD);
        Field targetRectField = cbCls.getDeclaredField(GncBridgeSymbols.CB_TARGET_RECT_FIELD);
        Field homeFactoryField = cbCls.getDeclaredField(GncBridgeSymbols.CB_HOME_FACTORY_FIELD);
        springRefField.setAccessible(true);
        targetRectField.setAccessible(true);
        homeFactoryField.setAccessible(true);

        Method leashWriteMethod = null;
        int g99ArgIdx = -1;
        int cbThisArgIdx = -1;
        Class<?> g99Cls = XposedHelpers.findClass(GncBridgeSymbols.SURFACE_PARAMS_CLASS, loader);
        for (Method m : cbCls.getDeclaredMethods()) {
            if (GncBridgeSymbols.CB_LEASH_WRITE_METHOD.equals(m.getName())
                    && Modifier.isStatic(m.getModifiers())) {
                Class<?>[] pt = m.getParameterTypes();
                int foundG99 = -1;
                int foundCb = -1;
                int g99Count = 0;
                for (int i = 0; i < pt.length; i++) {
                    if (pt[i] == g99Cls) {
                        foundG99 = i;
                        g99Count++;
                    }
                    if (pt[i] == cbCls) foundCb = i;
                }
                if (g99Count == 1) {
                    leashWriteMethod = m;
                    g99ArgIdx = foundG99;
                    cbThisArgIdx = foundCb;
                }
            }
        }
        if (leashWriteMethod == null || g99ArgIdx < 0) {
            HookInstall.inactive("cb leash-write method not found");
            return;
        }
        leashWriteMethod.setAccessible(true);
        final int g99Index = g99ArgIdx;
        final int cbIndex = cbThisArgIdx;
        final Class<?> g99Type = g99Cls;

        Field g99Alpha = g99Cls.getDeclaredField(GncBridgeSymbols.SURFACE_ALPHA_FIELD);
        g99Alpha.setAccessible(true);

        Class<?> objectRefCls = XposedHelpers.findClass("kotlin.jvm.internal.Ref$ObjectRef", loader);
        Field elementField = objectRefCls.getField("element");
        Class<?> ck2Cls = XposedHelpers.findClass(GncBridgeSymbols.SPRING_ANIM_CLASS, loader);
        Method retargetM = ck2Cls.getDeclaredMethod(GncBridgeSymbols.SPRING_RETARGET_METHOD, RectF.class, float.class);
        Method updateParamM = ck2Cls.getDeclaredMethod(GncBridgeSymbols.SPRING_UPDATE_PARAMS_METHOD);
        Field sxF = ck2Cls.getDeclaredField(GncBridgeSymbols.CK_STIFF_X_FIELD);
        Field syF = ck2Cls.getDeclaredField(GncBridgeSymbols.CK_STIFF_Y_FIELD);
        Field swF = ck2Cls.getDeclaredField(GncBridgeSymbols.CK_STIFF_W_FIELD);
        Field srF = ck2Cls.getDeclaredField(GncBridgeSymbols.CK_STIFF_RATIO_FIELD);
        sxF.setAccessible(true);
        syF.setAccessible(true);
        swF.setAccessible(true);
        srF.setAccessible(true);

        HookInstall.track(XposedBridge.hookMethod(factoryCls.getDeclaredMethod(GncBridgeSymbols.ACCEPT_METHOD, Object.class), new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    handleAccept(param.thisObject, param.args);
                } catch (Throwable error) {
                    HookInstall.noteRuntimeError(GROUP_ID, runtimeFailed, error);
                }
            }
        }));

        HookInstall.track(XposedBridge.hookMethod(onUpdateMethod, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    applyRetargetIfNeeded(param.thisObject);
                } catch (Throwable error) {
                    HookInstall.noteRuntimeError(GROUP_ID, runtimeFailed, error);
                }
            }
        }));

        HookInstall.track(XposedBridge.hookMethod(leashWriteMethod, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    applyAlphaEnvelope(param.args, g99Index, cbIndex, g99Type);
                } catch (Throwable error) {
                    HookInstall.noteRuntimeError(GROUP_ID, runtimeFailed, error);
                }
            }
        }));

        appContext = app.getApplicationContext();
        mainHandler = new Handler(Looper.getMainLooper());
        fallbackPendingHomeFactoryField = pendingFactoryField;
        isOtherDeskMethod = otherDeskM;
        factoryTargetField = targetField;
        factoryMsgField = msgField;
        factorySentField = sentField;
        cbSpringRefField = springRefField;
        cbTargetRectField = targetRectField;
        cbHomeFactoryField = homeFactoryField;
        cbClass = cbCls;
        objectRefElementField = elementField;
        springRetargetMethod = retargetM;
        springUpdateParamMethod = updateParamM;
        ckStiffXField = sxF;
        ckStiffYField = syF;
        ckStiffWField = swF;
        ckStiffRatioField = srF;
        g99AlphaField = g99Alpha;
        runtimeReady = true;
        HookSettings.log(TAG + "GNC spring bridge installed on " + symbols.homeFactoryClass
                + " (g99Idx=" + g99Index + ", cbIdx=" + cbIndex + ")");
    }

    static boolean shouldBridge(boolean isFallback, boolean isHomeTarget, boolean inSelectedBefore,
                                int triggerSelectedType, boolean inSelectedFlag, boolean isFullyGestural) {
        return bridgeInstalled() && POLICY.shouldBridge(true, isFallback, isHomeTarget, false,
                triggerSelectedType, inSelectedBefore || inSelectedFlag, isFullyGestural, isThirdPartyHome(), true);
    }

    static boolean bridgeInstalled() {
        return installed && runtimeReady && !runtimeFailed.get();
    }

    /** Called in Hook 6 D0 before when bridging a portrait HOME exit. Keeps param.args[2] unchanged. */
    static void onBeforeD0(Object handler, long durationMs) {
        Object previousFactory = null;
        boolean flushPrev;
        final long finishDelay = GncBridgePolicy.finishSendDelayMs(durationMs);
        synchronized (LOCK) {
            long now = SystemClock.uptimeMillis();
            GncBridgePolicy.Decision d = POLICY.beginGesture(now, durationMs);
            long taskSeq = POLICY.currentSeq();
            flushPrev = d.flushPrevious;
            previousFactory = currentFactoryRef.get();
            gestureStartMs = now;
            sessionShowUntilMs = now + HOME_SHOW_WINDOW_MS;
            currentHandlerRef = new WeakReference<>(handler);
            currentFactoryRef = new WeakReference<>(null);
            acceptedTarget = null;
            appliedTarget = null;

            if (mainHandler != null) {
                if (timeoutRunnable != null) mainHandler.removeCallbacks(timeoutRunnable);
                if (finishSendRunnable != null) mainHandler.removeCallbacks(finishSendRunnable);

                timeoutRunnable = new Runnable() {
                    @Override
                    public void run() {
                        runTimeout(taskSeq);
                    }
                };
                mainHandler.postDelayed(timeoutRunnable, durationMs + GncBridgePolicy.TIMEOUT_MARGIN_MS);

                finishSendRunnable = new Runnable() {
                    @Override
                    public void run() {
                        runFinishSend(taskSeq);
                    }
                };
                mainHandler.postDelayed(finishSendRunnable, finishDelay);
            }
        }
        if (flushPrev && previousFactory != null) {
            sendCallbackTo(previousFactory, true, "prev_unsent");
        }
    }

    /** Called in Hook 6 D0 after: binds this gesture's exact ip3 from lp3.R3, or aborts on error. */
    static void onAfterD0(Object handler, boolean hasThrowable) {
        if (!bridgeInstalled()) return;
        if (hasThrowable) {
            abortCurrentGesture();
            return;
        }
        if (handler == null || fallbackPendingHomeFactoryField == null) return;
        try {
            Object pendingFactory = fallbackPendingHomeFactoryField.get(handler);
            if (pendingFactory == null) return;
            synchronized (LOCK) {
                if (currentHandlerRef.get() != handler) return;
                if (currentFactoryRef.get() == null && POLICY.bindFactory(true)) {
                    currentFactoryRef = new WeakReference<>(pendingFactory);
                    lastBoundFactoryRef = new WeakReference<>(pendingFactory);
                }
            }
        } catch (Throwable error) {
            HookInstall.noteRuntimeError(GROUP_ID, runtimeFailed, error);
        }
    }

    private static void abortCurrentGesture() {
        synchronized (LOCK) {
            POLICY.abortGesture();
            sessionShowUntilMs = 0L;
            acceptedTarget = null;
            appliedTarget = null;
            if (mainHandler != null) {
                if (timeoutRunnable != null) mainHandler.removeCallbacks(timeoutRunnable);
                if (finishSendRunnable != null) mainHandler.removeCallbacks(finishSendRunnable);
            }
        }
    }

    static boolean isGncSessionActiveFor(Object handler) {
        if (!bridgeInstalled() || handler == null) return false;
        synchronized (LOCK) {
            return SystemClock.uptimeMillis() < sessionShowUntilMs
                    && currentHandlerRef.get() == handler;
        }
    }

    static void noteHomeLeash(Object handler, Object props, Method showMethod) {
        if (handler == null || props == null || showMethod == null) return;
        synchronized (LOCK) {
            homeLeashes.put(handler, new LeashShow(props, showMethod));
        }
    }

    private static void handleAccept(Object acceptThis, Object[] args) {
        if (!bridgeInstalled() || acceptThis == null || args == null || args.length == 0) return;
        if (!(args[0] instanceof Message)) return;
        try {
            handleAcceptInner(acceptThis, args);
        } catch (Throwable error) {
            HookInstall.noteRuntimeError(GROUP_ID, runtimeFailed, error);
        }
    }

    private static void handleAcceptInner(Object acceptThis, Object[] args) throws IllegalAccessException {
        RectF posFromBundle = null;
        Message msg = (Message) args[0];
        Bundle data = msg.getData();
        if (data != null) {
            Object p = data.getParcelable(GncBridgeSymbols.ICON_POSITION_EXTRA);
            if (p instanceof RectF) posFromBundle = (RectF) p;
        }
        synchronized (LOCK) {
            long now = SystemClock.uptimeMillis();
            if (!POLICY.isSessionActive(now)) return;
            Object targetFactory = currentFactoryRef.get();
            if (targetFactory == null) {
                // Fallback if accept arrives synchronously before D0 returns: verify via handler's R3 first.
                Object r3Factory = readPendingFactoryQuiet(currentHandlerRef.get());
                if (r3Factory != null) {
                    if (acceptThis != r3Factory || !POLICY.bindFactory(true)) return;
                } else {
                    if (acceptThis == lastBoundFactoryRef.get() || !POLICY.bindFactory(true)) return;
                }
                targetFactory = acceptThis;
                currentFactoryRef = new WeakReference<>(acceptThis);
                lastBoundFactoryRef = new WeakReference<>(acceptThis);
            }
            if (acceptThis != targetFactory) return;

            Object zObj = factoryMsgField.get(acceptThis);
            boolean valid = zObj instanceof Message && ((Message) zObj).replyTo != null;
            POLICY.noteReply(valid);

            // Trust only the launcher-supplied Bundle extra; do NOT fall back to ip3.w because
            // ip3.m() pre-populates ip3.w with the bottom virtual slot before Niagara replies.
            if (posFromBundle != null && isValidScreenIconRect(posFromBundle)) {
                acceptedTarget = new RectF(posFromBundle);
                HookSettings.log(TAG + "gnc_reply pos=" + posFromBundle.toShortString() + " t=" + (now - gestureStartMs));
            }
        }
    }

    private static Object readPendingFactoryQuiet(Object handler) {
        Field f = fallbackPendingHomeFactoryField;
        if (handler == null || f == null) return null;
        try {
            return f.get(handler);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isValidScreenIconRect(RectF r) {
        int sw = 0;
        int sh = 0;
        Context ctx = appContext;
        if (ctx != null && ctx.getResources() != null && ctx.getResources().getDisplayMetrics() != null) {
            android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            sw = dm.widthPixels;
            sh = dm.heightPixels;
        }
        return GncBridgePolicy.isValidIconRect(r.left, r.top, r.right, r.bottom, sw, sh);
    }

    /** Before each rect-spring update: apply one-time spring retarget + stiffness boost to icon pos. */
    private static void applyRetargetIfNeeded(Object cbThis) throws Exception {
        if (cbSpringRefField == null || springRetargetMethod == null) return;
        RectF pos;
        Object expectedFactory;
        synchronized (LOCK) {
            pos = acceptedTarget;
            expectedFactory = currentFactoryRef.get();
            if (pos == null || pos.isEmpty() || expectedFactory == null) return;
            if (!POLICY.isSessionActive(SystemClock.uptimeMillis())) return;
        }

        Object factoryInCb = cbHomeFactoryField.get(cbThis);
        if (factoryInCb != expectedFactory) return;

        synchronized (LOCK) {
            if (appliedTarget != null && appliedTarget.equals(pos)) return;
            Object refObj = cbSpringRefField.get(cbThis);
            Object springObj = refObj != null ? objectRefElementField.get(refObj) : null;
            if (springObj == null) return;

            springRetargetMethod.invoke(springObj, new RectF(pos), -1.0f);
            Object targetRectObj = cbTargetRectField.get(cbThis);
            if (targetRectObj instanceof RectF) {
                ((RectF) targetRectObj).set(pos);
            }
            if (appliedTarget == null) {
                // First retarget of this gesture: boost position/size stiffness, keep stock damping ratio.
                boostStiffnessField(ckStiffXField, springObj);
                boostStiffnessField(ckStiffYField, springObj);
                boostStiffnessField(ckStiffWField, springObj);
                boostStiffnessField(ckStiffRatioField, springObj);
                springUpdateParamMethod.invoke(springObj);
            }
            appliedTarget = new RectF(pos);
            HookSettings.log(TAG + "gnc_retarget pos=" + pos.toShortString()
                    + " elapsed=" + (SystemClock.uptimeMillis() - gestureStartMs));
        }
    }

    private static void boostStiffnessField(Field f, Object target) throws IllegalAccessException {
        float cur = f.getFloat(target);
        float next = GncBridgePolicy.boostedStiffness(cur);
        if (next != cur) f.setFloat(target, next);
    }

    /** Before $7.a writes leash via h99: envelope output alpha (g99.b) smoothly to exact 0. */
    private static void applyAlphaEnvelope(Object[] args, int g99Index, int cbIndex, Class<?> g99Type)
            throws IllegalAccessException {
        if (g99AlphaField == null || args == null || g99Index >= args.length || args[g99Index] == null) {
            return;
        }
        if (!g99Type.isInstance(args[g99Index])) return;
        long elapsed;
        Object expectedFactory;
        synchronized (LOCK) {
            expectedFactory = currentFactoryRef.get();
            if (expectedFactory == null) return;
            elapsed = SystemClock.uptimeMillis() - gestureStartMs;
            if (!GncBridgePolicy.shouldApplyAlphaEnvelope(acceptedTarget != null, elapsed)) return;
        }
        // Match this leash-write call to the bridged factory (cbClass instance among args).
        Object cbObj = null;
        if (cbIndex >= 0 && cbIndex < args.length && cbClass.isInstance(args[cbIndex])) {
            cbObj = args[cbIndex];
        } else {
            for (Object a : args) {
                if (cbClass.isInstance(a)) {
                    cbObj = a;
                    break;
                }
            }
        }
        if (cbObj == null || cbHomeFactoryField.get(cbObj) != expectedFactory) return;

        Object g99 = args[g99Index];
        float origAlpha = g99AlphaField.getFloat(g99);
        if (origAlpha <= 0f) return;
        float factor = GncBridgePolicy.alphaScaleAt(elapsed);
        if (factor >= 1f) return;
        float next = origAlpha * factor;
        if (next < 0f) next = 0f;
        g99AlphaField.setFloat(g99, next);
    }

    private static void runFinishSend(long taskSeq) {
        try {
            Object factory = null;
            boolean shouldSend = false;
            synchronized (LOCK) {
                if (!POLICY.isTimerCurrent(taskSeq)) return;
                if (POLICY.isCallbackSent()) return;
                factory = currentFactoryRef.get();
                if (factory != null && POLICY.isSessionActive(SystemClock.uptimeMillis())) {
                    try {
                        Object z = factoryMsgField.get(factory);
                        if (z instanceof Message && ((Message) z).replyTo != null) {
                            POLICY.markCallbackSent();
                            shouldSend = true;
                        }
                    } catch (IllegalAccessException ignored) {}
                }
            }
            if (shouldSend && factory != null) {
                sendCallbackTo(factory, false, "finish_window");
            }
        } catch (Throwable error) {
            HookInstall.noteRuntimeError(GROUP_ID, runtimeFailed, error);
        }
    }

    private static void runTimeout(long taskSeq) {
        try {
            Object handler;
            GncBridgePolicy.Decision decision;
            synchronized (LOCK) {
                if (!POLICY.isTimerCurrent(taskSeq)) return;
                long now = SystemClock.uptimeMillis();
                decision = POLICY.onTimeout(now);
                handler = currentHandlerRef.get();
            }
            // Never fabricate a late finish_callback; only ensure home leash is visible when needed.
            if (decision.showHomeFallback) {
                showHomeLeash(handler);
                HookSettings.log(TAG + "GNC bridge timeout; home show backstop only");
            }
        } catch (Throwable error) {
            HookInstall.noteRuntimeError(GROUP_ID, runtimeFailed, error);
        }
    }

    private static void showHomeLeash(Object handler) {
        LeashShow leash;
        Object props;
        synchronized (LOCK) {
            if (handler == null) return;
            leash = homeLeashes.get(handler);
            props = leash != null ? leash.propsRef.get() : null;
        }
        if (leash != null && props != null) {
            try {
                leash.showMethod.invoke(props);
            } catch (Throwable ignored) {
                // Best-effort backstop only; Hook 2 already shows each L2 frame immediately.
            }
        }
    }

    private static boolean sendCallbackTo(Object factory, boolean isPrev, String reason) {
        if (factory == null || factorySentField == null || factoryMsgField == null) return false;
        Message src;
        try {
            if (factorySentField.getBoolean(factory)) {
                return true;
            }
            Object zObj = factoryMsgField.get(factory);
            src = (zObj instanceof Message && ((Message) zObj).replyTo != null) ? (Message) zObj : null;
        } catch (Throwable error) {
            HookInstall.noteRuntimeError(GROUP_ID, runtimeFailed, error);
            return false;
        }
        if (src == null || src.replyTo == null) return false;

        try {
            // ip3.sendCallbackTo checks y before sending and sets y=true; setting y=true ourselves
            // guarantees stock paths never double-send after our bridge callback.
            factorySentField.setBoolean(factory, true);
            Message send = Message.obtain(src);
            src.replyTo.send(send);
            HookSettings.log(TAG + "gnc_cb_sent what=" + send.what + " prev=" + isPrev + " reason=" + reason);
            return true;
        } catch (RemoteException remoteDead) {
            HookSettings.log(TAG + "gnc_cb_skip reason=remote_dead");
            return false;
        } catch (Throwable error) {
            HookInstall.noteRuntimeError(GROUP_ID, runtimeFailed, error);
            return false;
        }
    }

    /** Third-party default Home check: prefers zero-IPC in-process homeObserver, falls back to 3s PM cache. */
    private static boolean isThirdPartyHome() {
        Method otherDesk = isOtherDeskMethod;
        if (otherDesk != null) {
            try {
                Object val = otherDesk.invoke(null);
                if (val instanceof Boolean) return (Boolean) val;
            } catch (Throwable ignored) {
                // Fall through to PackageManager check.
            }
        }
        long now = SystemClock.uptimeMillis();
        if (homeRoleCheckedAtMs != Long.MIN_VALUE && now - homeRoleCheckedAtMs < 3000L) {
            return cachedThirdPartyHome;
        }
        boolean result = cachedThirdPartyHome;
        Context ctx = appContext;
        if (ctx != null) {
            try {
                Intent homeIntent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
                android.content.pm.ResolveInfo ri = ctx.getPackageManager()
                        .resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY);
                if (ri != null && ri.activityInfo != null && ri.activityInfo.packageName != null) {
                    result = !DefaultHomePolicy.isStock(ri.activityInfo.packageName);
                }
            } catch (Throwable ignored) {
                // Keep previous cached value on transient service errors.
            }
        }
        cachedThirdPartyHome = result;
        homeRoleCheckedAtMs = now;
        return result;
    }
}
