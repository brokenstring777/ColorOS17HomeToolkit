package io.github.c17hometoolkit;

import io.github.c17hometoolkit.XC_MethodHook.MethodHookParam;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;

import java.lang.ref.WeakReference;
import java.util.List;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runtime adapter evolved from GncFinishBridge: base GNC spring-retarget bridge plus M1 iOS 27 portrait enhancements (velocity release/shaping, direct 6-channel params, alpha envelope -> non-cancel D(), desktop breath and circuit breaker).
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
final class GestureDirectorBridge {
    private static final String TAG = "C17HomeToolkit: ";
    private static final String GROUP_ID = "l_gnc_finish_bridge";
    private static final String ENHANCE_GROUP_ID = "l_gesture_director_enhance";
    private static final String ENHANCE_GROUP_LABEL = "iOS27 竖屏回桌弹簧与桌面呼吸增强";
    private static final String M1_TAG = "C17M1";
    private static final long DIRECTOR_WATCHDOG_MS = 4000L;
    private static final long BREAKER_CACHE_MS = 500L;
    private static final long ENHANCED_SESSION_MAX_MS = 1500L;
    private static final long HOME_SHOW_WINDOW_MS = 900L;

    private static final Object LOCK = new Object();
    private static final GncBridgePolicy POLICY = new GncBridgePolicy();
    private static final AtomicBoolean runtimeFailed = new AtomicBoolean(false);
    private static final AtomicBoolean enhanceRuntimeFailed = new AtomicBoolean(false);
    private static final TransitionDirectorPolicy DIRECTOR = new TransitionDirectorPolicy();

    private static volatile boolean installed = false;
    private static volatile boolean runtimeReady = false;
    private static volatile boolean cachedThirdPartyHome = true;
    private static volatile long homeRoleCheckedAtMs = Long.MIN_VALUE;

    private static volatile Context appContext;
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

    // ---- M1 enhancement state (isolated from base GncBridgePolicy path) ----
    private static volatile boolean enhanceGroupInstalled = false;
    private static volatile boolean enhancedSymbolsReady = false;
    private static volatile boolean breakerTripped = false;
    private static GestureCircuitBreakerStore breakerStore;
    private static GestureBridgeSymbols.Refs m1Refs;
    private static volatile boolean crashHandlerInstalled = false;
    private static volatile RecordingCrashHandler ourCrashHandler;
    private static boolean crashRelinkScheduled = false;
    private static long lastCrashHandlerCheckUptimeMs = Long.MIN_VALUE;
    private static long lastBreakerCheckMs = Long.MIN_VALUE;

    // Per-session M1 state, guarded by LOCK.
    private static boolean sessionEnhanced = false;
    private static boolean sessionAborted = false;
    private static boolean velocityShaped = false;
    private static double sessionSpeedBoostMult = 1.0;
    private static long lraAllowSeq = -1L;
    private static long lraAllowAtMs = 0L;
    private static WeakReference<Object> sessionSpringRef = new WeakReference<>(null);
    private static long sessionSpringSeq = -1L;
    private static boolean targetParamsApplied = false;
    private static float lastCurCardWidth = -1f;
    private static float lastEnvelopeFactor = 1.0f;
    private static int zeroAlphaStreak = 0;
    private static boolean dFinishInvoked = false;
    private static double lastWidthP = -1.0;
    private static long lastUpdateFrameElapsedMs = -1L;
    private static long lastAlphaFrameElapsedMs = -1L;
    private static long lastDInvokeElapsedMs = -1L;

    private static int nextDirectorTaskId = 1;
    private static int sessionDirectorTaskId = 0;
    private static long sessionDirectorGen = 0L;
    private static boolean directorSlotOpen = false;
    private static String sessionClosingComponentKey = "";
    private static Runnable watchdog4sRunnable;

    private static volatile long lastDownEventMs = -1L;
    private static volatile long lastMoveEventMs = -1L;
    private static volatile long lastUpEventMs = -1L;

    // Passive touch track ring (synchronized on trkT); observes MotionEvent only, never alters events.
    private static final int TRK_CAP = 12;
    private static final long[] trkT = new long[TRK_CAP];
    private static final float[] trkX = new float[TRK_CAP];
    private static final float[] trkY = new float[TRK_CAP];
    private static int trkCount = 0;
    private static int trkHead = 0;
    private static volatile int touchHookCalls = 0;
    private static volatile int touchMotionEvents = 0;
    private static boolean lraPassiveLogged = false;
    private static volatile double nativeParamsVxMs = 0.0;
    private static volatile double nativeParamsVyMs = 0.0;
    private static volatile long nativeParamsVelAtUptimeMs = Long.MIN_VALUE;

    private static boolean breathStarted = false;
    private static double breathStartSec = 0.0;
    private static float breathMinScale = 1.0f;
    private static float breathLastScale = 1.0f;
    private static volatile boolean homeScaleResetPending = false;
    private static boolean homeOpaqueLogged = false;
    private static WeakReference<Object> breathHandlerRef = new WeakReference<>(null);

    private GestureDirectorBridge() {}

    static void setInstalled(boolean value) {
        installed = value;
    }

    static void setEnhancedGroupInstalled(boolean value) {
        enhanceGroupInstalled = value;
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
                    if (param.args != null && param.args.length > 0 && param.args[0] instanceof RectF) {
                        noteFrameRect(param.thisObject, (RectF) param.args[0]);
                    }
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

        appContext = resolveContext(app);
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
        ensureBreakerStore(app);
        installCrashRecorderOnce();
        initBreakerTrippedFromStore();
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
            boolean allowByBreaker = refreshBreakerState(false);
            sessionEnhanced = enhancedAvailable() && allowByBreaker;
            sessionAborted = false;
            velocityShaped = false;
            sessionSpeedBoostMult = 1.0;
            lraAllowSeq = -1L;
            lraAllowAtMs = 0L;
            lraPassiveLogged = false;
            nativeParamsVxMs = 0.0;
            nativeParamsVyMs = 0.0;
            nativeParamsVelAtUptimeMs = Long.MIN_VALUE;
            sessionSpringRef = new WeakReference<>(null);
            sessionSpringSeq = -1L;
            targetParamsApplied = false;
            lastCurCardWidth = -1f;
            lastEnvelopeFactor = 1.0f;
            zeroAlphaStreak = 0;
            dFinishInvoked = false;
            lastWidthP = -1.0;
            lastUpdateFrameElapsedMs = -1L;
            lastAlphaFrameElapsedMs = -1L;
            lastDInvokeElapsedMs = -1L;
            breathStarted = false;
            homeOpaqueLogged = false;
            breathMinScale = (float) Ios27SpringSpec.BREATH_FROM_SCALE;
            breathLastScale = (float) Ios27SpringSpec.BREATH_FROM_SCALE;

            int dirTask = nextDirectorTaskId;
            nextDirectorTaskId = dirTask == Integer.MAX_VALUE ? 1 : dirTask + 1;
            sessionDirectorTaskId = dirTask;
            DIRECTOR.dispatch(TransitionDirectorPolicy.Event.GESTURE_START_DRAG, dirTask, now);
            TransitionDirectorPolicy.Decision closeDec = DIRECTOR.dispatch(
                    TransitionDirectorPolicy.Event.CLOSE_RELEASE, dirTask, now);
            sessionDirectorGen = closeDec.gen();
            directorSlotOpen = true;
            sessionClosingComponentKey = extractClosingComponentKeyQuiet(handler);
            breathHandlerRef = new WeakReference<>(handler);

            if (mainHandler != null) {
                if (timeoutRunnable != null) mainHandler.removeCallbacks(timeoutRunnable);
                if (finishSendRunnable != null) mainHandler.removeCallbacks(finishSendRunnable);
                if (watchdog4sRunnable != null) mainHandler.removeCallbacks(watchdog4sRunnable);
                watchdog4sRunnable = new Runnable() {
                    @Override
                    public void run() {
                        runDirectorWatchdog4s(taskSeq);
                    }
                };
                mainHandler.postDelayed(watchdog4sRunnable, DIRECTOR_WATCHDOG_MS);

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
        boolean allowGate2;
        long gate2Seq;
        synchronized (LOCK) {
            allowGate2 = sessionEnhanced && !sessionAborted && !breakerTripped;
            gate2Seq = POLICY.currentSeq();
        }
        FullGestureTuningHook.onPortraitHomeD0Before(handler, allowGate2, gate2Seq);
        InterruptHandoverAdapter.onClosingD0ForAnyHandover(SystemClock.uptimeMillis());
        ensureCrashRecorderLinked(false);
        if (allowGate2 && HookSettings.logsEnabled()) {
            Log.i(M1_TAG, "M1_SESSION_BEGIN seq=" + gate2Seq + " d0Ms=" + durationMs
                    + " breakerTripped=" + breakerTripped);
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
        Object handler;
        synchronized (LOCK) {
            POLICY.abortGesture();
            sessionShowUntilMs = 0L;
            acceptedTarget = null;
            appliedTarget = null;
            sessionAborted = true;
            sessionEnhanced = false;
            closeDirectorSlotLocked(SystemClock.uptimeMillis());
            sessionClosingComponentKey = "";
            boolean hasOpening = PrivilegedLaunchRunner.hasActiveOpeningSession()
                    || DIRECTOR.homeLeashOwner() == InterruptHandoverPolicy.HomeLeashOwner.M3_OPENING;
            if (!hasOpening) homeScaleResetPending = true;
            handler = currentHandlerRef.get();
            if (mainHandler != null) {
                if (timeoutRunnable != null) mainHandler.removeCallbacks(timeoutRunnable);
                if (finishSendRunnable != null) mainHandler.removeCallbacks(finishSendRunnable);
                if (watchdog4sRunnable != null) mainHandler.removeCallbacks(watchdog4sRunnable);
            }
        }
        resetDesktopScaleSafe(handler, "abort");
    }

    private static void closeDirectorSlotLocked(long now) {
        if (directorSlotOpen && sessionDirectorTaskId != 0) {
            try {
                DIRECTOR.finish(sessionDirectorTaskId, sessionDirectorGen, now);
            } catch (Throwable ignored) {
            }
            directorSlotOpen = false;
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
        Object factoryToRelease = null;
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
            if (POLICY.shouldReleaseOnReply(valid, acceptedTarget != null)) {
                POLICY.markCallbackSent();
                factoryToRelease = acceptThis;
            }
        }
        if (factoryToRelease != null) {
            sendCallbackTo(factoryToRelease, false, "accept_early");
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
    private static void noteFrameRect(Object cbThis, RectF frameRect) {
        if (cbThis == null || frameRect == null) return;
        synchronized (LOCK) {
            if (cbHomeFactoryField == null) return;
            try {
                if (cbHomeFactoryField.get(cbThis) == currentFactoryRef.get() && currentFactoryRef.get() != null) {
                    lastCurCardWidth = frameRect.width();
                    lastUpdateFrameElapsedMs = SystemClock.uptimeMillis() - gestureStartMs;
                    if (sessionSpringRef.get() == null && cbSpringRefField != null) {
                        Object refObj = cbSpringRefField.get(cbThis);
                        Object sp = refObj != null ? objectRefElementField.get(refObj) : null;
                        if (sp != null) {
                            sessionSpringRef = new WeakReference<>(sp);
                            sessionSpringSeq = POLICY.currentSeq();
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void applyRetargetIfNeeded(Object cbThis) throws Exception {
        if (cbSpringRefField == null || springRetargetMethod == null) return;
        RectF pos;
        Object expectedFactory;
        boolean useEnhanced;
        double boostMult;
        synchronized (LOCK) {
            pos = acceptedTarget;
            expectedFactory = currentFactoryRef.get();
            if (pos == null || pos.isEmpty() || expectedFactory == null) return;
            long elapsedNow = SystemClock.uptimeMillis() - gestureStartMs;
            useEnhanced = sessionEnhanced && !sessionAborted && enhancedSessionAvailable()
                    && elapsedNow >= 0L && elapsedNow < ENHANCED_SESSION_MAX_MS;
            if (!useEnhanced && !POLICY.isSessionActive(SystemClock.uptimeMillis())) return;
            boostMult = sessionSpeedBoostMult;
        }

        Object factoryInCb = cbHomeFactoryField.get(cbThis);
        if (factoryInCb != expectedFactory) return;

        synchronized (LOCK) {
            if (appliedTarget != null && appliedTarget.equals(pos)) return;
            Object refObj = cbSpringRefField.get(cbThis);
            Object springObj = refObj != null ? objectRefElementField.get(refObj) : null;
            if (springObj == null) return;
            if (sessionSpringRef.get() == null || sessionSpringSeq != POLICY.currentSeq()) {
                sessionSpringRef = new WeakReference<>(springObj);
                sessionSpringSeq = POLICY.currentSeq();
            }

            springRetargetMethod.invoke(springObj, new RectF(pos), -1.0f);
            Object targetRectObj = cbTargetRectField.get(cbThis);
            if (targetRectObj instanceof RectF) {
                ((RectF) targetRectObj).set(pos);
            }
            if (appliedTarget == null || !targetParamsApplied) {
                if (useEnhanced && m1Refs != null) {
                    applyIos27ChannelsLocked(springObj, pos, boostMult);
                    targetParamsApplied = true;
                } else {
                    boostStiffnessField(ckStiffXField, springObj);
                    boostStiffnessField(ckStiffYField, springObj);
                    boostStiffnessField(ckStiffWField, springObj);
                    boostStiffnessField(ckStiffRatioField, springObj);
                    springUpdateParamMethod.invoke(springObj);
                }
            }
            appliedTarget = new RectF(pos);
            long elapsed = SystemClock.uptimeMillis() - gestureStartMs;
            HookSettings.log(TAG + "gnc_retarget pos=" + pos.toShortString() + " elapsed=" + elapsed);
            if (useEnhanced && HookSettings.logsEnabled()) {
                Log.i(M1_TAG, "IOS27_RETARGET seq=" + POLICY.currentSeq()
                        + " pos=" + pos.toShortString()
                        + " mode=" + (targetParamsApplied ? "ios27_direct" : "m0_fallback")
                        + " elapsedMs=" + elapsed);
            }
        }
    }

    /** Writes l/t/B/L, m/u/C/M, T/U, b0/c0 directly then calls H() once (never z(), never E()). */
    private static void applyIos27ChannelsLocked(Object springObj, RectF pos, double boostMult) throws Exception {
        GestureBridgeSymbols.Refs r = m1Refs;
        if (r == null || springObj == null) return;
        double screenH = 3168.0;
        try {
            if (appContext != null) {
                screenH = appContext.getResources().getDisplayMetrics().heightPixels;
            }
        } catch (Throwable ignored) {}
        double ycNorm = GestureDirectorPolicy.normYCForScreen(pos.centerY(), screenH);
        Ios27SpringSpec.Params yp = Ios27SpringSpec.homeYForNormYC(ycNorm);
        Ios27SpringSpec.Params wp = Ios27SpringSpec.homeWidthScale();
        float kPos = (float) (yp.k() * boostMult);
        float kSize = (float) (wp.k() * boostMult);
        float zPos = (float) yp.zeta();
        float zSize = (float) wp.zeta();

        r.stiffX.setFloat(springObj, kPos);
        r.stiffY.setFloat(springObj, kPos);
        r.stiffW.setFloat(springObj, kSize);
        r.stiffRatio.setFloat(springObj, kSize);
        r.dampX.setFloat(springObj, zPos);
        r.dampY.setFloat(springObj, zPos);
        r.dampW.setFloat(springObj, zSize);
        r.dampRatio.setFloat(springObj, zSize);
        r.stiffRadius.setFloat(springObj, 900.0f);
        r.dampRadius.setFloat(springObj, 1.0f);
        r.stiffAlpha.setFloat(springObj, 900.0f);
        r.dampAlpha.setFloat(springObj, 1.0f);
        springUpdateParamMethod.invoke(springObj);

        if (HookSettings.logsEnabled()) {
            Log.i(M1_TAG, "IOS27_PARAMS_WRITTEN seq=" + POLICY.currentSeq()
                    + " ycNorm=" + String.format(java.util.Locale.US, "%.4f", ycNorm)
                    + " kPos=" + kPos + " kSize=" + kSize + " zPos=" + zPos + " zSize=" + zSize
                    + " kRadius=900.0 zRadius=1.0 kAlpha=900.0 zAlpha=1.0 boostMult=" + boostMult
                    + " HCalls=1 elapsedMs=" + (SystemClock.uptimeMillis() - gestureStartMs));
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
        if (cbObj == null) return;

        Object springToFinish = null;
        float dP = -1f;
        int dStreak = 0;
        long dLastUpdate = -1L;
        long dLastAlpha = -1L;
        long dElapsed = -1L;
        boolean shouldFinish = false;
        long elapsed;
        boolean didEnhanced = false;
        synchronized (LOCK) {
            Object expectedFactory = currentFactoryRef.get();
            if (expectedFactory == null) return;
            try {
                if (cbHomeFactoryField.get(cbObj) != expectedFactory) return;
            } catch (Throwable e) {
                return;
            }
            long now = SystemClock.uptimeMillis();
            elapsed = now - gestureStartMs;
            boolean useEnhanced = sessionEnhanced && !sessionAborted && !dFinishInvoked
                    && enhancedSessionAvailable() && elapsed >= 0L && elapsed < ENHANCED_SESSION_MAX_MS;
            if (useEnhanced) {
                boolean hasTarget = acceptedTarget != null;
                double factor;
                if (hasTarget) {
                    float wFull = -1f, wTarget = -1f;
                    try {
                        if (m1Refs != null && m1Refs.cbFullRectField != null) {
                            RectF rf = (RectF) m1Refs.cbFullRectField.get(cbObj);
                            if (rf != null) wFull = rf.width();
                        }
                        RectF tr = (RectF) cbTargetRectField.get(cbObj);
                        if (tr != null) wTarget = tr.width();
                    } catch (Throwable ignored) {}
                    float wCur = lastCurCardWidth;
                    if (wCur <= 0f && m1Refs != null && m1Refs.cbCurDisplayRectField != null) {
                        try {
                            RectF rc = (RectF) m1Refs.cbCurDisplayRectField.get(cbObj);
                            if (rc != null) wCur = rc.width();
                        } catch (Throwable ignored) {}
                    }
                    if (wFull > 0f && wTarget >= 0f && wCur > 0f) {
                        lastWidthP = Ios27SpringSpec.widthProgress(wFull, wCur, wTarget);
                        factor = GestureDirectorPolicy.widthAlphaFactor(wFull, wCur, wTarget, elapsed, lastEnvelopeFactor);
                    } else {
                        factor = GestureDirectorPolicy.timeSafetyAlphaAt(elapsed);
                    }
                } else {
                    factor = GestureDirectorPolicy.noReplyAlphaFactor(elapsed, lastEnvelopeFactor);
                }
                lastEnvelopeFactor = (float) factor;
                lastAlphaFrameElapsedMs = elapsed;
                float next = factor <= 0.0 ? 0.0f
                        : origAlphaForField(g99AlphaField.getFloat(args[g99Index])) * (float) factor;
                if (factor <= 0.0) next = 0.0f;
                if (next < 0f) next = 0f;
                argsWriteAlpha(g99AlphaField, args[g99Index], next);

                zeroAlphaStreak = GestureDirectorPolicy.nextZeroAlphaStreak(factor <= 0.0, next, zeroAlphaStreak);
                if (GestureDirectorPolicy.shouldFinishOnAlphaZero(true, zeroAlphaStreak, dFinishInvoked)) {
                    Object sp = sessionSpringRef.get();
                    if (sp == null) {
                        Object refObj = cbSpringRefField.get(cbObj);
                        sp = refObj != null ? objectRefElementField.get(refObj) : null;
                    }
                    if (sp != null) {
                        dFinishInvoked = true;
                        lastDInvokeElapsedMs = elapsed;
                        springToFinish = sp;
                        dP = (float) lastWidthP;
                        dStreak = zeroAlphaStreak;
                        dLastUpdate = lastUpdateFrameElapsedMs;
                        dLastAlpha = lastAlphaFrameElapsedMs;
                        dElapsed = elapsed;
                        shouldFinish = true;
                    }
                }
                didEnhanced = true;
            }
        }
        if (shouldFinish && springToFinish != null) {
            performNonCancelFinish(springToFinish, dElapsed, dP, dStreak, dLastUpdate, dLastAlpha);
            return;
        }
        if (didEnhanced) return;

        // M0 fallback alpha logic (identical to original M0 branch).
        synchronized (LOCK) {
            Object expectedFactory = currentFactoryRef.get();
            if (expectedFactory == null || !GncBridgePolicy.shouldApplyAlphaEnvelope(acceptedTarget != null, elapsed)) return;
        }
        float origAlpha = g99AlphaField.getFloat(args[g99Index]);
        if (origAlpha <= 0f) return;
        float factor = GncBridgePolicy.alphaScaleAt(elapsed);
        if (factor >= 1f) return;
        float next = origAlpha * factor;
        if (next < 0f) next = 0f;
        g99AlphaField.setFloat(args[g99Index], next);
    }

    private static float origAlphaForField(float v) {
        return v < 0f || Float.isNaN(v) ? 0f : v;
    }

    private static void argsWriteAlpha(Field f, Object g99, float v) {
        try {
            f.setFloat(g99, v);
        } catch (Throwable ignored) {
        }
    }

    /** Invokes official non-cancel ck2.D() once for this session and records non-cancel proof. */
    private static void performNonCancelFinish(Object springObj, long elapsedAtDecision,
                                               float p, int zeroStreak, long lastUpdateMs, long lastAlphaMs) {
        if (springObj == null || m1Refs == null || m1Refs.ck2DMethod == null) return;
        boolean cancelledFlagBefore = readCancelFlag(springObj);
        try {
            m1Refs.ck2DMethod.invoke(springObj);
        } catch (Throwable e) {
            Log.i(M1_TAG, "CK2_D_NONCANCEL_ERR seq=" + POLICY.currentSeq() + " err=" + e.getClass().getSimpleName());
            return;
        }
        boolean cancelledFlagAfter = readCancelFlag(springObj);
        long now = SystemClock.uptimeMillis();
        long sinceD = now - gestureStartMs;
        synchronized (LOCK) {
            closeDirectorSlotLocked(now);
            homeScaleResetPending = true;
        }
        if (!HookSettings.logsEnabled()) return;
        Log.i(M1_TAG, "CK2_D_NONCANCEL_OK seq=" + POLICY.currentSeq()
                + " invokeElapsedMs=" + elapsedAtDecision + " returnedAtMs=" + sinceD
                + " p=" + String.format(java.util.Locale.US, "%.4f", p)
                + " zeroAlphaFrames=" + zeroStreak
                + " lastUpdateFrameMs=" + lastUpdateMs + " lastAlphaFrameMs=" + lastAlphaMs
                + " cancelFlagBefore=" + cancelledFlagBefore + " cancelFlagAfter=" + cancelledFlagAfter
                + " nonCancelApi=D()");
    }

    private static boolean readCancelFlag(Object springObj) {
        try {
            if (m1Refs != null && m1Refs.ckCancelFlagField != null) {
                return m1Refs.ckCancelFlagField.getBoolean(springObj);
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static void runDirectorWatchdog4s(long taskSeq) {
        try {
            Object handler = null;
            boolean fireReset = false;
            synchronized (LOCK) {
                long now = SystemClock.uptimeMillis();
                if (!POLICY.isTimerCurrent(taskSeq)) return;
                boolean hasOpening = PrivilegedLaunchRunner.hasActiveOpeningSession()
                        || DIRECTOR.homeLeashOwner() == InterruptHandoverPolicy.HomeLeashOwner.M3_OPENING;
                if (hasOpening) {
                    if (HookSettings.logsEnabled()) {
                        Log.i(M1_TAG, "BREATH_RESET_SKIP_OPENING reason=watchdog_4s seq=" + taskSeq);
                    }
                    return;
                }
                List<TransitionDirectorPolicy.Decision> wds = DIRECTOR.tick(now);
                for (TransitionDirectorPolicy.Decision d : wds) {
                    if (d.watchdog() && d.taskId() == sessionDirectorTaskId) {
                        fireReset = true;
                    }
                }
                if (!fireReset && directorSlotOpen && sessionDirectorTaskId != 0) {
                    TransitionDirectorPolicy.Decision td = DIRECTOR.timeout(
                            sessionDirectorTaskId, sessionDirectorGen, now);
                    if (td.state() == TransitionDirectorPolicy.State.IDLE) fireReset = true;
                }
                if (fireReset) {
                    directorSlotOpen = false;
                    sessionAborted = true;
                    sessionEnhanced = false;
                    POLICY.abortGesture();
                    sessionShowUntilMs = 0L;
                    acceptedTarget = null;
                    appliedTarget = null;
                    homeScaleResetPending = true;
                    handler = currentHandlerRef.get();
                    if (mainHandler != null && watchdog4sRunnable != null) {
                        mainHandler.removeCallbacks(watchdog4sRunnable);
                    }
                }
            }
            if (fireReset) {
                resetDesktopScaleSafe(handler, "watchdog_4s");
                Log.i(M1_TAG, "DIRECTOR_WATCHDOG_4S_RESET taskSeq=" + taskSeq + " homeScale=1.0 show=1");
            }
        } catch (Throwable error) {
            HookInstall.noteRuntimeError(ENHANCE_GROUP_ID, enhanceRuntimeFailed, error);
        }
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
            boolean skipResetForOpening;
            long currentSeqAfter;
            synchronized (LOCK) {
                if (!POLICY.isTimerCurrent(taskSeq)) return;
                long now = SystemClock.uptimeMillis();
                decision = POLICY.onTimeout(now);
                handler = currentHandlerRef.get();
                closeDirectorSlotLocked(now);
                sessionClosingComponentKey = "";
                boolean hasOpening = PrivilegedLaunchRunner.hasActiveOpeningSession()
                        || DIRECTOR.homeLeashOwner() == InterruptHandoverPolicy.HomeLeashOwner.M3_OPENING;
                currentSeqAfter = POLICY.currentSeq();
                skipResetForOpening = !InterruptHandoverPolicy.canM1ResetHomeLeash(
                        hasOpening, currentSeqAfter, taskSeq);
                if (!skipResetForOpening) {
                    homeScaleResetPending = true;
                }
            }
            // Never fabricate a late finish_callback; only ensure home leash is visible when needed.
            if (decision.showHomeFallback && !skipResetForOpening) {
                showHomeLeash(handler);
                HookSettings.log(TAG + "GNC bridge timeout; home show backstop only");
            }
            if (skipResetForOpening) {
                if (HookSettings.logsEnabled()) {
                    Log.i(M1_TAG, "BREATH_RESET_SKIP_OPENING reason=timeout_400ms seq=" + taskSeq
                            + " curSeq=" + currentSeqAfter);
                }
                return;
            }
            // Never send finish_callback here; restore exact scale=1.0 on home leash (spring already settled).
            resetDesktopScaleSafe(handler, "timeout_400ms");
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
    static void installEnhanced(Context app, ClassLoader loader, LauncherSymbols symbols, long versionCode) {
        ensureBreakerStore(app);
        installCrashRecorderOnce();
        try {
            long nowWall = System.currentTimeMillis();
            if (breakerStore != null && !breakerStore.shouldAllowEnhanced(nowWall)) {
                breakerTripped = true;
                enhancedSymbolsReady = false;
                Log.i(M1_TAG, "ENHANCE_GROUP_INACTIVE reason=circuit_breaker_tripped");
                HookInstall.inactive("circuit_breaker_tripped");
                return;
            }
            breakerTripped = false;
            StringBuilder sb = new StringBuilder();
            final GestureBridgeSymbols.Refs refs = GestureBridgeSymbols.resolve(versionCode, loader, symbols, sb);
            if (refs == null) {
                enhancedSymbolsReady = false;
                HookInstall.inactive("shape: " + sb);
                return;
            }

            HookInstall.track(XposedBridge.hookMethod(refs.lraEMethod, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        handleLraEBefore(param);
                    } catch (Throwable error) {
                        HookInstall.noteRuntimeError(ENHANCE_GROUP_ID, enhanceRuntimeFailed, error);
                    }
                }
            }));

            HookInstall.track(XposedBridge.hookMethod(refs.ck2CMethod, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        handleSpringCBefore(param);
                    } catch (Throwable error) {
                        HookInstall.noteRuntimeError(ENHANCE_GROUP_ID, enhanceRuntimeFailed, error);
                    }
                }
            }));

            HookInstall.track(XposedBridge.hookMethod(refs.touchInputMethod, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        handleTouchInputBefore(param);
                    } catch (Throwable error) {
                        HookInstall.noteRuntimeError(ENHANCE_GROUP_ID, enhanceRuntimeFailed, error);
                    }
                }
            }));

            HookInstall.track(XposedBridge.hookMethod(refs.paramsVelocityMethod, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object res = param.getResult();
                        if (res instanceof android.graphics.PointF) {
                            android.graphics.PointF pf = (android.graphics.PointF) res;
                            nativeParamsVxMs = pf.x;
                            nativeParamsVyMs = pf.y;
                            nativeParamsVelAtUptimeMs = SystemClock.uptimeMillis();
                        }
                    } catch (Throwable error) {
                        HookInstall.noteRuntimeError(ENHANCE_GROUP_ID, enhanceRuntimeFailed, error);
                    }
                }
            }));

            m1Refs = refs;
            enhancedSymbolsReady = true;
            Log.i(M1_TAG, "ENHANCE_GROUP_INSTALLED hooks=4 (lra.e, ck2.C, touch.R, params.getVelocityPxPerMs)");
        } catch (Throwable error) {
            enhancedSymbolsReady = false;
            HookInstall.inactive("enhance install error: " + error);
        }
    }

    private static boolean enhancedAvailable() {
        return installed && runtimeReady && enhanceGroupInstalled
                && enhancedSymbolsReady && !enhanceRuntimeFailed.get();
    }

    private static boolean enhancedSessionAvailable() {
        return enhancedAvailable() && !breakerTripped;
    }

    /** Refreshes the cached circuit-breaker state and reports whether M1/M2 enhancements may run. */
    static boolean refreshAndCheckEnhancedAllowed() {
        boolean allow = refreshBreakerState(false);
        return allow && enhancedAvailable();
    }

    /** Shared multi-task TransitionDirectorPolicy (reused by M3 launch bridge & M4 interrupts). */
    static TransitionDirectorPolicy director() {
        return DIRECTOR;
    }

    /** True if the persistent crash circuit breaker is currently tripped (500ms cached read). */
    static boolean isBreakerTrippedForLaunch() {
        return !refreshBreakerState(false);
    }

    /** Zero-I/O cached breaker read for the M3 IPC hot path; refreshes async if stale >500ms. */
    static boolean isBreakerTrippedCachedAsyncRefresh() {
        boolean stale;
        boolean tripped;
        long nowWall = System.currentTimeMillis();
        synchronized (LOCK) {
            tripped = breakerTripped;
            stale = breakerStore != null
                    && (lastBreakerCheckMs == Long.MIN_VALUE || nowWall - lastBreakerCheckMs >= BREAKER_CACHE_MS);
        }
        if (stale && mainHandler != null) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    refreshBreakerState(false);
                }
            });
        }
        return tripped;
    }

    /** True while an M1 portrait HOME close session is actively driving CLOSING. */
    static boolean isClosingSessionActive() {
        synchronized (LOCK) {
            return directorSlotOpen
                    && sessionDirectorTaskId != 0
                    && !sessionAborted
                    && SystemClock.uptimeMillis() < sessionShowUntilMs
                    && DIRECTOR.stateOf(sessionDirectorTaskId) == TransitionDirectorPolicy.State.CLOSING;
        }
    }

    /**
     * Immediately aborts an active M1 CLOSING session when user pivots into quick switch
     * (NEW_TASK/LAST_TASK -> Event.QUICK_SWITCH) or RECENTS (Event.FORCE_RESET):
     * cancels pending timers, stops alpha envelope / retargeting, and restores lp3 scale to 1.0f.
     */
    static void interruptClosingSession(String targetName, boolean isQuickSwitch, Object triggerHandler) {
        Object prevHandler;
        long seq;
        int tid;
        TransitionDirectorPolicy.Event ev;
        synchronized (LOCK) {
            if (!directorSlotOpen || sessionDirectorTaskId == 0 || sessionAborted) return;
            if (DIRECTOR.stateOf(sessionDirectorTaskId) != TransitionDirectorPolicy.State.CLOSING) return;
            long now = SystemClock.uptimeMillis();
            ev = isQuickSwitch
                    ? TransitionDirectorPolicy.Event.QUICK_SWITCH
                    : TransitionDirectorPolicy.Event.FORCE_RESET;
            TransitionDirectorPolicy.Decision dec = DIRECTOR.dispatch(ev, sessionDirectorTaskId, now);
            if (!dec.accepted()) return;
            seq = POLICY.currentSeq();
            tid = sessionDirectorTaskId;
            POLICY.abortGesture();
            sessionShowUntilMs = 0L;
            acceptedTarget = null;
            appliedTarget = null;
            currentFactoryRef = new WeakReference<>(null);
            sessionEnhanced = false;
            sessionAborted = true;
            directorSlotOpen = false;
            sessionClosingComponentKey = "";
            boolean hasOpening = PrivilegedLaunchRunner.hasActiveOpeningSession()
                    || DIRECTOR.homeLeashOwner() == InterruptHandoverPolicy.HomeLeashOwner.M3_OPENING;
            if (!hasOpening) homeScaleResetPending = true;
            prevHandler = currentHandlerRef.get();
            if (mainHandler != null) {
                if (timeoutRunnable != null) mainHandler.removeCallbacks(timeoutRunnable);
                if (finishSendRunnable != null) mainHandler.removeCallbacks(finishSendRunnable);
                if (watchdog4sRunnable != null) mainHandler.removeCallbacks(watchdog4sRunnable);
            }
        }
        resetDesktopScaleSafe(prevHandler != null ? prevHandler : triggerHandler,
                isQuickSwitch ? "interrupt_quick_switch" : "interrupt_recents");
        if (HookSettings.logsEnabled()) {
            Log.i(M1_TAG, "CLOSING_INTERRUPTED seq=" + seq + " taskId=" + tid
                    + " target=" + targetName + " event=" + ev + " resetHomeScale=1.0");
        }
    }

    /**
     * Defensive in-flight same-taskId/component CLOSING -> OPENING in-place retarget branch.
     * Fires only when an active, not-yet-ended CLOSING ck2 spring matches the requested component.
     */
    static boolean tryRetargetClosingToOpening(String pkg, String cls, RectF iconRect,
                                               float iconCornerR, float displayCornerR) {
        if (pkg == null || cls == null) return false;
        String reqKey = pkg + "/" + cls;
        Object springObj;
        int tid;
        long prevGen;
        synchronized (LOCK) {
            boolean activeClosing = directorSlotOpen
                    && sessionDirectorTaskId != 0
                    && !sessionAborted
                    && !dFinishInvoked
                    && DIRECTOR.stateOf(sessionDirectorTaskId) == TransitionDirectorPolicy.State.CLOSING;
            if (!InterruptHandoverPolicy.shouldRetargetClosingToOpening(
                    activeClosing, sessionClosingComponentKey, reqKey, breakerTripped, false)) {
                return false;
            }
            springObj = sessionSpringRef.get();
            if (springObj == null) return false;
            tid = sessionDirectorTaskId;
            prevGen = sessionDirectorGen;
        }
        GestureBridgeSymbols.InterruptHandoverRefs ihr = InterruptHandoverAdapter.refs();
        GestureBridgeSymbols.Refs r = m1Refs;
        if (ihr == null || r == null || ihr.ck2RetargetMethod == null || ihr.ck2UpdateParamsMethod == null) {
            return false;
        }
        final Object sp = springObj;
        final float fullW = appContext != null ? appContext.getResources().getDisplayMetrics().widthPixels : 1440f;
        final float fullH = appContext != null ? appContext.getResources().getDisplayMetrics().heightPixels : 3168f;
        final float dispR = displayCornerR > 0f ? displayCornerR : LaunchBridgePolicy.DEFAULT_DISPLAY_CORNER_FALLBACK_PX;
        Runnable retargetRun = new Runnable() {
            @Override
            public void run() {
                try {
                    synchronized (LOCK) {
                        if (!directorSlotOpen || sessionDirectorTaskId != tid || sessionDirectorGen != prevGen
                                || sessionAborted || dFinishInvoked) {
                            return;
                        }
                        long now = SystemClock.uptimeMillis();
                        TransitionDirectorPolicy.Decision dec = DIRECTOR.dispatch(
                                TransitionDirectorPolicy.Event.OPEN_REQUEST, tid, now);
                        if (!dec.accepted()) return;
                        sessionDirectorGen = dec.gen();
                        sessionAborted = true;
                        sessionEnhanced = false;
                        POLICY.abortGesture();
                        sessionShowUntilMs = 0L;
                        acceptedTarget = null;
                        appliedTarget = null;
                        if (mainHandler != null) {
                            if (timeoutRunnable != null) mainHandler.removeCallbacks(timeoutRunnable);
                            if (finishSendRunnable != null) mainHandler.removeCallbacks(finishSendRunnable);
                            if (watchdog4sRunnable != null) mainHandler.removeCallbacks(watchdog4sRunnable);
                        }
                        float kPos = (float) Ios27SpringSpec.OPEN_POS_K_DEFAULT;
                        float kScale = (float) Ios27SpringSpec.OPEN_SCALE_K_DEFAULT;
                        float zOpen = (float) Ios27SpringSpec.OPEN_ZETA;
                        float kRad = (float) Ios27SpringSpec.OPEN_CORNER_K;
                        float zRad = (float) Ios27SpringSpec.OPEN_CORNER_ZETA;
                        r.stiffX.setFloat(sp, kPos); r.dampX.setFloat(sp, zOpen);
                        r.stiffY.setFloat(sp, kPos); r.dampY.setFloat(sp, zOpen);
                        r.stiffW.setFloat(sp, kScale); r.dampW.setFloat(sp, zOpen);
                        r.stiffRatio.setFloat(sp, kScale); r.dampRatio.setFloat(sp, zOpen);
                        r.stiffRadius.setFloat(sp, kRad); r.dampRadius.setFloat(sp, zRad);
                        r.stiffAlpha.setFloat(sp, 2000f); r.dampAlpha.setFloat(sp, 1.0f);
                        ihr.ck2RetargetMethod.invoke(sp, new RectF(0f, 0f, fullW, fullH), dispR);
                        ihr.ck2UpdateParamsMethod.invoke(sp);
                        lastEnvelopeFactor = 1.0f;
                        zeroAlphaStreak = 0;
                        directorSlotOpen = false;
                        sessionClosingComponentKey = "";
                        final long openGen = dec.gen();
                        if (mainHandler != null) {
                            mainHandler.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    try {
                                        DIRECTOR.finish(tid, openGen, SystemClock.uptimeMillis());
                                    } catch (Throwable ignored) {}
                                }
                            }, LaunchBridgePolicy.LAUNCH_SETTLE_MAX_MS);
                        }
                    }
                    if (HookSettings.logsEnabled()) {
                        Log.i(M1_TAG, "CLOSE_TO_OPEN_RETARGET taskId=" + tid + " comp=" + reqKey);
                    }
                } catch (Throwable ignored) {
                }
            }
        };
        // Only claim retarget synchronously if already eligible; post to main thread for ck2.G/H.
        if (mainHandler != null) {
            if (Looper.myLooper() == mainHandler.getLooper()) {
                retargetRun.run();
            } else {
                mainHandler.postAtFrontOfQueue(retargetRun);
            }
            return true;
        }
        return false;
    }

    private static String extractClosingComponentKeyQuiet(Object handler) {
        if (handler == null) return "";
        try {
            Class<?> c = handler.getClass();
            Object gestureState = null;
            while (c != null && c != Object.class && gestureState == null) {
                try {
                    Field f = c.getDeclaredField("t");
                    f.setAccessible(true);
                    Object v = f.get(handler);
                    if (v != null && "j94".equals(v.getClass().getName())) {
                        gestureState = v;
                    }
                } catch (NoSuchFieldException ignored) {
                }
                c = c.getSuperclass();
            }
            if (gestureState == null) return "";
            Field uF = gestureState.getClass().getDeclaredField("u");
            uF.setAccessible(true);
            Object uObj = uF.get(gestureState);
            if (uObj == null) return "";
            Field aF = uObj.getClass().getDeclaredField("a");
            aF.setAccessible(true);
            Object rti = aF.get(uObj);
            if (rti == null) return "";
            Object top = rti.getClass().getField("topActivity").get(rti);
            if (top instanceof android.content.ComponentName) {
                android.content.ComponentName cn = (android.content.ComponentName) top;
                return cn.getPackageName() + "/" + cn.getClassName();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static void ensureBreakerStore(Context app) {
        if (appContext == null) appContext = resolveContext(app);
        if (breakerStore != null) return;
        final Context ctx = resolveContext(app);
        if (ctx == null) {
            Log.w(M1_TAG, "BREAKER_STORE_CTX_NULL appContext unavailable");
            return;
        }
        try {
            GestureCircuitBreakerStore created = new GestureCircuitBreakerStore(
                    new java.io.File(ctx.getFilesDir(), GestureCircuitBreakerStore.STORE_FILE_NAME),
                    new GestureCircuitBreakerStore.ErrorListener() {
                        @Override
                        public void onStoreError(String op, String summary, Throwable error) {
                            Log.w(M1_TAG, "BREAKER_STORE_ERR " + summary);
                        }
                    });
            breakerStore = created;
            android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            Log.i(M1_TAG, "BREAKER_STORE_READY path=" + created.file().getAbsolutePath());
            Log.i(M1_TAG, "APP_CONTEXT_READY screenW=" + dm.widthPixels + " screenH=" + dm.heightPixels
                    + " density=" + dm.density + " statusBarH=" + getStatusBarHeightPx(dm.density));
        } catch (Throwable t) {
            Log.w(M1_TAG, "BREAKER_STORE_INIT_ERR " + t);
        }
    }

    /** Unified non-null Context resolution: app.getApplicationContext() -> app itself -> appContext. */
    static Context resolveContext(Context app) {
        return ContextResolvePolicy.resolveOrSelf(app, appContext, new ContextResolvePolicy.AppContextProvider<Context>() {
            @Override
            public Context applicationContextOf(Context a) {
                return a.getApplicationContext();
            }
        });
    }

    /** Records uncaught JVM crashes to the persistent store, then forwards to previous handler. */
    private static void installCrashRecorderOnce() {
        ensureCrashRecorderLinked(true);
        boolean needSchedule = false;
        synchronized (GestureDirectorBridge.class) {
            if (!crashRelinkScheduled && mainHandler != null) {
                crashRelinkScheduled = true;
                needSchedule = true;
            }
        }
        if (needSchedule) {
            // ColorOS launcher rewrites the default handler in Logger / Statistics / bma AFTER attach;
            // re-check 2.5s and 8s after attach so our recorder stays linked at the head of the chain.
            final Runnable relink = new Runnable() {
                @Override
                public void run() {
                    ensureCrashRecorderLinked(true);
                }
            };
            mainHandler.postDelayed(relink, 2500L);
            mainHandler.postDelayed(relink, 8000L);
        }
    }

    private static synchronized void ensureCrashRecorderLinked(boolean force) {
        if (breakerStore == null) return;
        long nowU = SystemClock.uptimeMillis();
        if (!force && lastCrashHandlerCheckUptimeMs != Long.MIN_VALUE
                && nowU - lastCrashHandlerCheckUptimeMs >= 0L && nowU - lastCrashHandlerCheckUptimeMs < 5000L) {
            return;
        }
        lastCrashHandlerCheckUptimeMs = nowU;
        try {
            RecordingCrashHandler handler = ourCrashHandler;
            if (handler == null) {
                handler = new RecordingCrashHandler();
                handler.downstream = Thread.getDefaultUncaughtExceptionHandler();
                ourCrashHandler = handler;
            }
            Thread.UncaughtExceptionHandler cur = Thread.getDefaultUncaughtExceptionHandler();
            if (cur == handler) {
                crashHandlerInstalled = true;
                return;
            }
            // If a ColorOS wrapper installed after us already chains back to our handler, do NOT wrap
            // again (prevents a handler cycle); our recorder is already in its chain.
            if (chainReaches(cur, handler, 0, java.util.Collections.newSetFromMap(
                    new java.util.IdentityHashMap<Object, Boolean>()))) {
                crashHandlerInstalled = true;
                Log.i(M1_TAG, "CRASH_RECORDER_IN_CHAIN top=" + cur.getClass().getName());
                return;
            }
            boolean firstInstall = !crashHandlerInstalled;
            if (cur != null && cur != handler) {
                handler.downstream = cur;
            }
            Thread.setDefaultUncaughtExceptionHandler(handler);
            crashHandlerInstalled = true;
            Log.i(M1_TAG, (firstInstall ? "CRASH_RECORDER_INSTALLED prev=" : "CRASH_RECORDER_RELINKED prev=")
                    + (cur != null ? cur.getClass().getName() : "null"));
        } catch (Throwable t) {
            Log.w(M1_TAG, "CRASH_RECORDER_INSTALL_ERR " + t);
        }
    }

    /** Bounded reflective walk over UncaughtExceptionHandler chain fields (cycle-safe, never throws). */
    private static boolean chainReaches(Object node, Object target, int depth, java.util.Set<Object> seen) {
        if (node == null || depth > 6 || !seen.add(node)) return false;
        if (node == target) return true;
        Class<?> cls = node.getClass();
        while (cls != null && cls != Object.class) {
            java.lang.reflect.Field[] fs = cls.getDeclaredFields();
            for (java.lang.reflect.Field f : fs) {
                if (!Thread.UncaughtExceptionHandler.class.isAssignableFrom(f.getType())) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(node);
                    if (v == null) continue;
                    if (v == target) return true;
                    if (chainReaches(v, target, depth + 1, seen)) return true;
                } catch (Throwable ignored) {
                }
            }
            cls = cls.getSuperclass();
        }
        return false;
    }

    private static final class RecordingCrashHandler implements Thread.UncaughtExceptionHandler {
        volatile Thread.UncaughtExceptionHandler downstream;
        private final ThreadLocal<Boolean> recording = new ThreadLocal<>();

        @Override
        public void uncaughtException(Thread t, Throwable e) {
            boolean already = Boolean.TRUE.equals(recording.get());
            if (!already) {
                recording.set(Boolean.TRUE);
                try {
                    GestureCircuitBreakerStore st = breakerStore;
                    if (st != null) st.recordCrash(System.currentTimeMillis());
                } catch (Throwable recErr) {
                    Log.w(M1_TAG, "CRASH_RECORD_ERR " + recErr);
                } finally {
                    recording.set(Boolean.FALSE);
                }
            }
            Thread.UncaughtExceptionHandler next = downstream;
            if (next != null && next != this) {
                next.uncaughtException(t, e);
            } else {
                // Never swallow a fatal uncaught exception if chain has no terminal handler.
                android.os.Process.killProcess(android.os.Process.myPid());
                System.exit(10);
            }
        }
    }

    /**
     * Cold-start initial breaker read inside base bridge install: syncs breakerTripped cache only,
     * without emitting BREAKER_LATCHED or pre-writing enhance group's HealthTracker record.
     * Otherwise HookInstall.runGroup("l_gesture_director_enhance") right after base bridge would see
     * prevStatus=INACTIVE (non-retryable per InstallStatusPolicy.shouldAttempt) and skip installEnhanced,
     * losing the cold-start ENHANCE_GROUP_INACTIVE log, LSPosed INACTIVE row and attempts count.
     */
    private static void initBreakerTrippedFromStore() {
        if (breakerStore == null) return;
        long nowWall = System.currentTimeMillis();
        boolean allow = breakerStore.shouldAllowEnhanced(nowWall);
        synchronized (LOCK) {
            breakerTripped = !allow;
            lastBreakerCheckMs = nowWall;
        }
        HealthTracker.recordBreakerState(!allow);
    }

    /** Cached check (500ms) so D0 main thread does file I/O at most twice per second. */
    private static boolean refreshBreakerState(boolean force) {
        if (breakerStore == null) return true;
        long nowWall = System.currentTimeMillis();
        synchronized (LOCK) {
            if (!force && lastBreakerCheckMs != Long.MIN_VALUE && nowWall - lastBreakerCheckMs < BREAKER_CACHE_MS) {
                return !breakerTripped;
            }
            lastBreakerCheckMs = nowWall;
        }
        boolean allow = breakerStore.shouldAllowEnhanced(nowWall);
        boolean tripped = !allow;
        boolean becameTripped = false;
        synchronized (LOCK) {
            if (tripped && !breakerTripped) becameTripped = true;
            breakerTripped = tripped;
        }
        HealthTracker.recordBreakerState(tripped);
        if (becameTripped) {
            HealthTracker.recordGroup(ENHANCE_GROUP_ID, ENHANCE_GROUP_LABEL,
                    InstallStatusPolicy.INACTIVE, 0, HealthTracker.attemptsOf(ENHANCE_GROUP_ID),
                    "circuit_breaker_tripped", true);
            Log.i(M1_TAG, "BREAKER_LATCHED enhancer disabled, base bridge & guards unchanged");
        }
        return allow;
    }

    /**
     * Hook lra.e() before: passive factory prebind ONLY, never overrides return value.
     * Bytecode audit (17.6.4): lra.e() is constant false; forcing true also enters $7.onUpdate's
     * unguarded $toHomeAnimRecord.getIconSurfaceSession() floating-icon branch (NPE when record is null)
     * and alters c.Y0 PointF & connectFromPriorAnimIfNeeded flags. Velocity is injected in ck2.C instead.
     */
    private static void handleLraEBefore(MethodHookParam param) {
        if (param == null || param.thisObject == null || !enhancedSessionAvailable()) return;
        if (param.args == null || param.args.length != 0) return;
        Object factoryObj = param.thisObject;
        long seq;
        long now = SystemClock.uptimeMillis();
        boolean prebound = false;
        synchronized (LOCK) {
            if (!sessionEnhanced || sessionAborted || !POLICY.isSessionActive(now)) return;
            Object handler = currentHandlerRef.get();
            if (handler == null) return;
            Object cf = currentFactoryRef.get();
            if (cf != null) {
                if (cf != factoryObj) return;
            } else {
                Object pending = readPendingFactoryQuiet(handler);
                if (pending != factoryObj) return;
                if (!POLICY.bindFactory(true)) return;
                currentFactoryRef = new WeakReference<>(factoryObj);
                lastBoundFactoryRef = new WeakReference<>(factoryObj);
                prebound = true;
            }
            seq = POLICY.currentSeq();
            lraAllowSeq = seq;
            lraAllowAtMs = now;
            if (lraPassiveLogged) return;
            lraPassiveLogged = true;
        }
        if (HookSettings.logsEnabled()) {
            Log.i(M1_TAG, "LRA_E_PASSIVE seq=" + seq + " atMs=" + (now - gestureStartMs)
                    + " preboundInE=" + prebound + " factoryId=" + System.identityHashCode(factoryObj)
                    + " nativeReturnUnchanged=true");
        }
    }

    /** Hook ck2.C(vx,vy,vw,vr) before: match session ck2 + gen, shape once in px/ms from passive track. */
    private static void handleSpringCBefore(MethodHookParam param) {
        if (param == null || param.thisObject == null || param.args == null || param.args.length < 4) return;
        if (!enhancedSessionAvailable()) return;

        double vxMs, vyMs, boostMult, holdMsVal;
        double nativeVxMs, nativeVyMs;
        String velSrc;
        long seq;
        synchronized (LOCK) {
            if (!sessionEnhanced || sessionAborted || velocityShaped) return;
            long now = SystemClock.uptimeMillis();
            if (!POLICY.isSessionActive(now)) return;
            Object sp = param.thisObject;
            Object boundSp = sessionSpringRef.get();
            long curSeq = POLICY.currentSeq();
            if (boundSp != null) {
                if (sessionSpringSeq != curSeq || boundSp != sp) return;
            } else {
                if (lraAllowSeq != curSeq || lraAllowAtMs <= 0L || now - lraAllowAtMs > 120L) return;
                sessionSpringRef = new WeakReference<>(sp);
                sessionSpringSeq = curSeq;
            }
            if (!(param.args[0] instanceof Number) || !(param.args[1] instanceof Number)) return;
            double ckArgVx = ((Number) param.args[0]).doubleValue();
            double ckArgVy = ((Number) param.args[1]).doubleValue();
            long velAge = nativeParamsVelAtUptimeMs == Long.MIN_VALUE ? Long.MAX_VALUE
                    : (now - nativeParamsVelAtUptimeMs);
            boolean useNativeParams = velAge >= -20L && velAge <= 300L
                    && (Math.abs(nativeParamsVxMs) > 1e-4 || Math.abs(nativeParamsVyMs) > 1e-4);
            double[] trackV = readPassiveFingerVelocityMs();
            boolean useTrack = !useNativeParams && Math.hypot(trackV[0], trackV[1]) >= 0.05;
            velSrc = useNativeParams ? "native_params" : (useTrack ? "touch_track" : "ck2_args");
            vxMs = useNativeParams ? nativeParamsVxMs : (useTrack ? trackV[0] : ckArgVx);
            vyMs = useNativeParams ? nativeParamsVyMs : (useTrack ? trackV[1] : ckArgVy);
            nativeVxMs = vxMs;
            nativeVyMs = vyMs;
            velocityShaped = true;
            seq = curSeq;
            double vxPxS = vxMs * 1000.0;
            double vyPxS = vyMs * 1000.0;
            double density = 4.0;
            try {
                if (appContext != null) density = appContext.getResources().getDisplayMetrics().density;
            } catch (Throwable ignored) {}
            if (density <= 0.0) density = 4.0;
            double rawSpeedDpS = Math.hypot(vxPxS, vyPxS) / density;
            boostMult = Ios27SpringSpec.stiffnessMultiplierForSpeedDpPerSec(rawSpeedDpS);
            sessionSpeedBoostMult = boostMult;

            // touch.R (i3.R) does not deliver ACTION_UP before ck2.C runs; derive hold pause from
            // lastMoveEventMs at release time (uptimeMillis domain, matches ev.getEventTime()).
            holdMsVal = GestureDirectorPolicy.holdBeforeReleaseMs(
                    now, lastMoveEventMs, lastDownEventMs, lastUpEventMs);

            float minAllowedY = getStatusBarHeightPx((float) density);
            GestureBridgeSymbols.Refs r = m1Refs;
            double q0 = 0.0;
            if (r != null && r.ckAnchorQ0Field != null) {
                try { q0 = r.ckAnchorQ0Field.getFloat(sp); } catch (Throwable ignored) {}
            }
            Double yCurObj = readAnchorY(r != null ? r.ckInitRectField : null, sp, q0);
            Double targetObj = readAnchorY(r != null ? r.ckEndRectField : null, sp, q0);
            double yCurPx = yCurObj != null ? yCurObj : (minAllowedY + 600.0);
            double targetY = targetObj != null ? targetObj : yCurPx;
            double screenH = appContext != null ? appContext.getResources().getDisplayMetrics().heightPixels : 3168.0;
            double ycBaseK = Ios27SpringSpec.homeYForYC(Math.max(minAllowedY, yCurPx), screenH).k();

            double[] shaped = GestureDirectorPolicy.shapeHomeVelocityToPxPerMs(
                    vxMs, vyMs, (long) holdMsVal, yCurPx, minAllowedY, targetY, ycBaseK);
            param.args[0] = (float) shaped[0];
            param.args[1] = (float) shaped[1];

            if (!HookSettings.logsEnabled()) return;
            Log.i(M1_TAG, "CK2_C_SHAPED seq=" + seq
                    + " rawVxMs=" + String.format(java.util.Locale.US, "%.4f", vxMs)
                    + " rawVyMs=" + String.format(java.util.Locale.US, "%.4f", vyMs)
                    + " rawVxPxS=" + String.format(java.util.Locale.US, "%.2f", vxPxS)
                    + " rawVyPxS=" + String.format(java.util.Locale.US, "%.2f", vyPxS)
                    + " rawSpeedDpS=" + String.format(java.util.Locale.US, "%.1f", rawSpeedDpS)
                    + " boostMult=" + String.format(java.util.Locale.US, "%.4f", boostMult)
                    + " holdMs=" + (long) holdMsVal
                    + " touchCalls=" + touchHookCalls + " touchMoves=" + touchMotionEvents
                    + " lastMoveAgoMs=" + (lastMoveEventMs > 0L ? (now - lastMoveEventMs) : -99999L)
                    + " lastDownAgoMs=" + (lastDownEventMs > 0L ? (now - lastDownEventMs) : -99999L)
                    + " trkN=" + trkCount
                    + " outVxPxS=" + String.format(java.util.Locale.US, "%.2f", shaped[0] * 1000.0)
                    + " outVyPxS=" + String.format(java.util.Locale.US, "%.2f", shaped[1] * 1000.0)
                    + " outVxMs=" + String.format(java.util.Locale.US, "%.6f", shaped[0])
                    + " outVyMs=" + String.format(java.util.Locale.US, "%.6f", shaped[1])
                    + " nonZero=" + (shaped[0] != 0.0 || shaped[1] != 0.0)
                    + " minAllowedYPx=" + String.format(java.util.Locale.US, "%.1f", minAllowedY)
                    + " nativeVxMs=" + String.format(java.util.Locale.US, "%.4f", nativeVxMs)
                    + " nativeVyMs=" + String.format(java.util.Locale.US, "%.4f", nativeVyMs)
                    + " velSrc=" + velSrc
                    + " yCurPx=" + String.format(java.util.Locale.US, "%.1f", yCurPx)
                    + " targetY=" + String.format(java.util.Locale.US, "%.1f", targetY));
        }
    }

    private static float getStatusBarHeightPx(float density) {
        try {
            if (appContext != null) {
                int id = appContext.getResources().getIdentifier("status_bar_height", "dimen", "android");
                if (id != 0) {
                    int px = appContext.getResources().getDimensionPixelSize(id);
                    if (px > 0) return px;
                }
            }
        } catch (Throwable ignored) {}
        return Math.round(32f * (density > 0 ? density : 4f));
    }

    private static Double readAnchorY(java.lang.reflect.Field f, Object sp, double q0) {
        if (f == null || sp == null) return null;
        try {
            Object o = f.get(sp);
            if (o instanceof RectF) {
                RectF r = (RectF) o;
                return (double) (r.top + r.height() * (float) q0);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * Passive touch observer: records DOWN/MOVE times and track samples, never alters events.
     * Trigger boundary (measured on ColorOS 17.6.4 normal portrait Settings->Home swipe): i3.R is a
     * superclass touch-entry method that received 0 callbacks on this device's ordinary swipe path
     * (touchCalls=0, touchMoves=0, trkN=0 in CK2_C_SHAPED diagnostics). It is retained to preserve
     * the 4-hook group contract (expectedMinHooks unchanged) and only fires on launcher paths or
     * versions that dispatch through i3.R. When i3.R never fires, lastMoveEventMs stays -1 and
     * holdBeforeReleaseMs returns 0 so native Params velocity is preserved unclamped for the v2
     * passive velocity route. Never computes hold from ACTION_UP (not delivered before ck2.C).
     */
    private static void handleTouchInputBefore(MethodHookParam param) {
        touchHookCalls++;
        if (param == null || param.args == null || param.args.length < 2) return;
        Object evObj = param.args[1];
        if (!(evObj instanceof MotionEvent)) return;
        touchMotionEvents++;
        MotionEvent ev = (MotionEvent) evObj;
        int action = ev.getActionMasked();
        long t = ev.getEventTime();
        float x = ev.getPointerCount() > 0 ? ev.getX(0) : 0f;
        float y = ev.getPointerCount() > 0 ? ev.getY(0) : 0f;
        synchronized (trkT) {
            if (action == MotionEvent.ACTION_DOWN) {
                trkCount = 0;
                trkHead = 0;
                lastDownEventMs = t;
                lastMoveEventMs = t;
                lastUpEventMs = -1L;
                recordTouchSampleLocked(t, x, y);
            } else if (action == MotionEvent.ACTION_MOVE) {
                lastMoveEventMs = t;
                recordTouchSampleLocked(t, x, y);
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                lastUpEventMs = t;
            }
        }
    }

    private static void recordTouchSampleLocked(long t, float x, float y) {
        trkT[trkHead] = t;
        trkX[trkHead] = x;
        trkY[trkHead] = y;
        trkHead = (trkHead + 1) % TRK_CAP;
        if (trkCount < TRK_CAP) trkCount++;
    }

    /** Passive finger velocity (px/ms) over up to 64ms window ending at last MOVE event time. */
    private static double[] readPassiveFingerVelocityMs() {
        synchronized (trkT) {
            long endT = lastMoveEventMs;
            if (endT <= 0L || trkCount < 2) return new double[]{0.0, 0.0};
            int lastIdx = (trkHead - 1 + TRK_CAP) % TRK_CAP;
            long tEndSample = trkT[lastIdx];
            if (tEndSample < endT - 20L || tEndSample > endT + 5L) return new double[]{0.0, 0.0};
            int refIdx = lastIdx;
            for (int i = 1; i < trkCount; i++) {
                int idx = (trkHead - 1 - i + TRK_CAP * 2) % TRK_CAP;
                if (trkT[idx] >= tEndSample - 64L) {
                    refIdx = idx;
                } else {
                    break;
                }
            }
            return GestureDirectorPolicy.velocityFromTrackPxPerMs(
                    trkT[refIdx], trkX[refIdx], trkY[refIdx],
                    trkT[lastIdx], trkX[lastIdx], trkY[lastIdx]);
        }
    }

    /** Reset desktop matrix scale to 1.0 when a previous breath session left pending reset. */
    static void resetHomeScaleIfNeeded(Object handler, Object props, Object[] args) {
        if (!homeScaleResetPending) return;
        if (PrivilegedLaunchRunner.hasActiveOpeningSession()
                || DIRECTOR.homeLeashOwner() == InterruptHandoverPolicy.HomeLeashOwner.M3_OPENING) {
            return;
        }
        resetDesktopScaleSafe(handler, "idle_or_timeout_reset");
    }

    /** Called from the single existing L2 after-hook branch while GNC session is active. */
    static void onHomeL2After(Object handler, Object props, Object[] args) {
        if (handler == null || props == null || args == null) return;
        if (m1Refs == null || !enhancedSessionAvailable()) return;
        if (PrivilegedLaunchRunner.hasActiveOpeningSession()
                || DIRECTOR.homeLeashOwner() == InterruptHandoverPolicy.HomeLeashOwner.M3_OPENING) {
            return;
        }
        float scaleToApply = -1f;
        boolean forceOpaque;
        boolean logForceOpaque = false;
        long seqForLog = -1L;
        synchronized (LOCK) {
            long now = SystemClock.uptimeMillis();
            long elapsed = now - gestureStartMs;
            boolean activeOpaque = sessionEnhanced && !sessionAborted
                    && currentHandlerRef.get() == handler
                    && elapsed >= 0L && elapsed < ENHANCED_SESSION_MAX_MS
                    && now < sessionShowUntilMs;
            forceOpaque = GestureDirectorPolicy.shouldForceHomeLeashOpaque(
                    activeOpaque || (homeScaleResetPending && breathHandlerRef.get() == handler), false);
            if (forceOpaque && !homeOpaqueLogged) {
                homeOpaqueLogged = true;
                logForceOpaque = true;
                seqForLog = POLICY.currentSeq();
            }
            boolean activeBreath = GestureDirectorPolicy.HOME_LEASH_BREATH_SCALE_ENABLED
                    && sessionEnhanced && !sessionAborted && breathHandlerRef.get() == handler
                    && elapsed < 360L && now < sessionShowUntilMs;
            if (!activeBreath) {
                if (homeScaleResetPending && breathHandlerRef.get() == handler) {
                    scaleToApply = 1.0f;
                }
            } else {
                if (elapsed < 0L) return;
                if (!breathStarted) {
                    breathStarted = true;
                    breathStartSec = System.nanoTime() * 1e-9;
                    breathMinScale = (float) Ios27SpringSpec.BREATH_FROM_SCALE;
                    breathLastScale = breathMinScale;
                }
                float s = GestureDirectorPolicy.effectiveHomeBreathScaleAt(
                        System.nanoTime() * 1e-9, breathStartSec);
                breathLastScale = s;
                if (s < breathMinScale) breathMinScale = s;
                scaleToApply = s;
            }
            if (!forceOpaque && scaleToApply < 0f) return;
        }
        try {
            if (forceOpaque && m1Refs.uoaSetAlphaMethod != null) {
                float origAlpha = args.length > 3 && args[3] instanceof Float ? (Float) args[3] : -1f;
                float targetAlpha = GestureDirectorPolicy.effectiveHomeLeashAlpha(origAlpha, true, false);
                m1Refs.uoaSetAlphaMethod.invoke(props, targetAlpha);
                if (logForceOpaque && HookSettings.logsEnabled()) {
                    Log.i(M1_TAG, "HOME_ALPHA_FORCED_1 seq=" + seqForLog
                            + " origAlpha=" + String.format(java.util.Locale.US, "%.4f", origAlpha)
                            + " alpha=" + targetAlpha);
                }
            }
            if (scaleToApply >= 0f) {
                double[] piv = computeL2Pivot(args);
                float cx = (float) piv[0];
                float cy = (float) piv[1];
                Matrix m = (Matrix) m1Refs.lp3MatrixField.get(handler);
                if (m != null) {
                    m.setScale(scaleToApply, scaleToApply, cx, cy);
                    m1Refs.uoaSetMatrixMethod.invoke(props, m);
                    if (scaleToApply == 1.0f) {
                        synchronized (LOCK) { homeScaleResetPending = false; }
                    }
                }
            }
        } catch (Throwable e) {
            if (scaleToApply >= 0f) {
                homeScaleResetPending = true;
            }
        }
    }

    private static double[] computeL2Pivot(Object[] args) {
        double cx = 720.0, cy = 1584.0;
        try {
            if (appContext != null) {
                android.util.DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
                cx = dm.widthPixels * 0.5;
                cy = dm.heightPixels * 0.5;
            }
        } catch (Throwable ignored) {}
        try {
            if (args.length > 1 && args[1] != null && m1Refs != null && m1Refs.vc9RectField != null) {
                Rect r = (Rect) m1Refs.vc9RectField.get(args[1]);
                if (r != null) {
                    cx = r.exactCenterX();
                    cy = r.exactCenterY();
                }
            }
        } catch (Throwable ignored) {}
        return new double[]{cx, cy};
    }

    private static void resetDesktopScaleSafe(Object handler, String reason) {
        // Exclusive homeLeash write arbitration: never reset while M3 OPENING owns homeLeash.
        boolean hasOpening = PrivilegedLaunchRunner.hasActiveOpeningSession()
                || DIRECTOR.homeLeashOwner() == InterruptHandoverPolicy.HomeLeashOwner.M3_OPENING;
        if (!InterruptHandoverPolicy.canWriteHomeLeash(
                InterruptHandoverPolicy.HomeLeashOwner.M1_CLOSING, hasOpening, isClosingSessionActive())) {
            if (HookSettings.logsEnabled()) {
                Log.i(M1_TAG, "BREATH_RESET_SKIP_OPENING reason=" + reason);
            }
            return;
        }
        Object h = handler;
        if (h == null) {
            synchronized (LOCK) { h = breathHandlerRef.get(); }
            if (h == null) return;
        }
        if (m1Refs == null || m1Refs.lp3MatrixField == null || m1Refs.uoaSetMatrixMethod == null) return;
        try {
            LeashShow leash;
            Object props = null;
            Method showM = null;
            synchronized (LOCK) {
                leash = homeLeashes.get(h);
                if (leash != null) {
                    props = leash.propsRef.get();
                    showM = leash.showMethod;
                }
            }
            Matrix m = (Matrix) m1Refs.lp3MatrixField.get(h);
            boolean hadBreath;
            synchronized (LOCK) {
                hadBreath = breathStarted && breathMinScale < 0.999f;
            }
            if (m != null && props != null) {
                // Restore at same pivot family (screen center fallback) so wallpaper/icon box returns to 1.0.
                float w = appContext != null ? appContext.getResources().getDisplayMetrics().widthPixels : 1440f;
                float ht = appContext != null ? appContext.getResources().getDisplayMetrics().heightPixels : 3168f;
                m.setScale(1.0f, 1.0f, w * 0.5f, ht * 0.5f);
                m1Refs.uoaSetMatrixMethod.invoke(props, m);
                if (showM != null) showM.invoke(props);
            }
            synchronized (LOCK) {
                homeScaleResetPending = false;
                breathLastScale = 1.0f;
            }
            if (hadBreath && HookSettings.logsEnabled()) {
                Log.i(M1_TAG, "BREATH_RESET_TO_1 scale=1.0 minScale="
                        + String.format(java.util.Locale.US, "%.4f", breathMinScale) + " reason=" + reason);
            }
        } catch (Throwable ignored) {
        }
    }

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
