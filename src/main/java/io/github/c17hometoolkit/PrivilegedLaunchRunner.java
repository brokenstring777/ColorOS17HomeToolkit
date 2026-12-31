package io.github.c17hometoolkit;

import android.app.ActivityOptions;
import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.PixelFormat;
import android.graphics.PointF;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Parcelable;
import android.os.Process;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.RoundedCorner;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.c17hometoolkit.XC_MethodHook.MethodHookParam;

/**
 * Route A privileged launch runner inside {@code com.android.launcher}.
 *
 * <p>Intercepts ONLY private methods ({@link LaunchBridgePolicy#PRIVATE_IPC_METHOD} and
 * {@link LaunchBridgePolicy#PRIVATE_PING_METHOD}) on {@code GridCustomizationsProvider.call},
 * passing all native grid_control calls through untouched. Performs dynamic HOME-role UID auth,
 * circuit-breaker gating, {@code <=38ms} server TTL + component dedupe, immediate async ACK
 * ({@code <2ms}), high-priority {@code HandlerThread} privileged {@code RemoteTransition} launch,
 * {@code ck2} ({@code W0=true}, iOS 27 overdamped open), clamped rounded corners, rounded-clipped
 * temporary {@code C17M3Icon} cross-fade, while keeping Niagara Home at 1.0 scale to avoid Scrim seams.
 *
 * <p>Retains active {@code ck2}/Leash/finishCb handles keyed by {@code taskId} in
 * {@link #ACTIVE_SESSIONS} so M4 bidirectional interrupts can reuse them directly.
 */
final class PrivilegedLaunchRunner {
    static final String GROUP_ID = "l_privileged_launch_runner";
    static final String GROUP_LABEL = "特权应用启动动画桥(路线A)";
    private static final String LOG_TAG = "C17M3";
    private static final String IREMOTE_DESC = "android.window.IRemoteTransition";
    private static final int MODE_OPEN = 1;
    private static final int MODE_CLOSE = 2;
    private static final int MODE_TO_FRONT = 3;
    private static final int MODE_TO_BACK = 4;
    private static final int ACTIVITY_TYPE_HOME = 2;
    private static final long HOME_UID_CACHE_MS = 30_000L;

    private static final LaunchBridgePolicy.ServerAdmissionTracker ADMISSION =
            new LaunchBridgePolicy.ServerAdmissionTracker();
    private static final AtomicBoolean runtimeFailed = new AtomicBoolean(false);
    private static final Map<Integer, ActiveLaunchSession> ACTIVE_SESSIONS = new ConcurrentHashMap<>();

    private static volatile boolean installed = false;
    private static volatile Context appContext;
    private static volatile GestureBridgeSymbols.LaunchBridgeRefs refs;
    private static volatile Handler runnerHandler;
    private static volatile Handler mainHandler;
    private static volatile Object cachedRemoteTransition;
    private static volatile Object cachedAppThread;
    private static volatile float cachedDisplayCornerR = LaunchBridgePolicy.DEFAULT_DISPLAY_CORNER_FALLBACK_PX;
    private static volatile int cachedHomeUid = -1;
    private static volatile long homeUidCheckedAtMs = Long.MIN_VALUE;

    /** Bounded store of admitted launches awaiting their RemoteTransition.startAnimation callback. */
    private static final LaunchBridgePolicy.PendingLaunchStore<PendingLaunch> PENDING_LAUNCHES =
            new LaunchBridgePolicy.PendingLaunchStore<>(
                    LaunchBridgePolicy.MAX_PENDING_LAUNCHES,
                    LaunchBridgePolicy.PENDING_LAUNCH_TTL_NS);

    private static final class PendingLaunch {
        final String pkg;
        final String cls;
        final long clickElapsedNs;
        final long admittedElapsedNs;
        final RectF iconRect;
        final float iconCornerR;
        final Bitmap iconBitmap;
        final boolean isIntent;

        PendingLaunch(String pkg, String cls, long clickElapsedNs, long admittedElapsedNs,
                      RectF iconRect, float iconCornerR, Bitmap iconBitmap, boolean isIntent) {
            this.pkg = pkg;
            this.cls = cls;
            this.clickElapsedNs = clickElapsedNs;
            this.admittedElapsedNs = admittedElapsedNs;
            this.iconRect = iconRect;
            this.iconCornerR = iconCornerR;
            this.iconBitmap = iconBitmap;
            this.isIntent = isIntent;
        }
    }

    /** Active session handle retained for deterministic cleanup and M4 interrupt reuse. */
    static final class ActiveLaunchSession {
        final int taskId;
        final long gen;
        final ComponentName component;
        final Object ck2;
        final SurfaceControl openLeash;
        final SurfaceControl homeLeash;
        final SurfaceControl iconSc;
        final Object finishCb;
        final Object transitionInfo;
        final float fullW;
        final float fullH;
        final float displayCornerR;
        final RectF iconRect;
        final long animStartNs;
        final Object txLock = new Object();
        final AtomicBoolean frozen = new AtomicBoolean(false);
        final AtomicBoolean finished = new AtomicBoolean(false);
        final InterruptHandoverPolicy.FinishOnceGuard finishGuard =
                new InterruptHandoverPolicy.FinishOnceGuard();
        volatile boolean hasDrawSnapshot = false;
        volatile float lastDrawLeft;
        volatile float lastDrawTop;
        volatile float lastDrawRight;
        volatile float lastDrawBottom;
        volatile float lastCornerR;
        volatile float lastWinAlpha = 1f;
        Runnable watchdogRunnable;
        Runnable safetySettleRunnable;
        boolean iconRemoved = false;
        boolean firstFrameApplied = false;
        int frameCount = 0;

        ActiveLaunchSession(int taskId, long gen, ComponentName component, Object ck2,
                            SurfaceControl openLeash, SurfaceControl homeLeash, SurfaceControl iconSc,
                            Object finishCb, Object transitionInfo, float fullW, float fullH,
                            float displayCornerR, RectF iconRect, long animStartNs) {
            this.taskId = taskId;
            this.gen = gen;
            this.component = component;
            this.ck2 = ck2;
            this.openLeash = openLeash;
            this.homeLeash = homeLeash;
            this.iconSc = iconSc;
            this.finishCb = finishCb;
            this.transitionInfo = transitionInfo;
            this.fullW = fullW;
            this.fullH = fullH;
            this.displayCornerR = displayCornerR;
            this.iconRect = iconRect;
            this.animStartNs = animStartNs;
        }
    }

    private PrivilegedLaunchRunner() {}

    static ActiveLaunchSession getActiveSession(int taskId) {
        return ACTIVE_SESSIONS.get(taskId);
    }

    /** True while at least one M3 launch session is actively driving OPENING (not frozen/finished). */
    static boolean hasActiveOpeningSession() {
        if (ACTIVE_SESSIONS.isEmpty()) return false;
        for (ActiveLaunchSession s : ACTIVE_SESSIONS.values()) {
            if (s != null && !s.frozen.get() && !s.finished.get()) return true;
        }
        return false;
    }

    private static boolean hasOtherActiveOpeningSession(ActiveLaunchSession self) {
        for (ActiveLaunchSession s : ACTIVE_SESSIONS.values()) {
            if (s != null && s != self && !s.frozen.get() && !s.finished.get()) return true;
        }
        return false;
    }

    static boolean isInstalled() {
        return installed && !runtimeFailed.get();
    }

    static void install(Context app, ClassLoader loader, LauncherSymbols symbols, long versionCode) {
        if (installed) return;
        StringBuilder err = new StringBuilder();
        final GestureBridgeSymbols.LaunchBridgeRefs resolved =
                GestureBridgeSymbols.resolveLaunchBridge(versionCode, loader, symbols, err);
        if (resolved == null) {
            Log.i(LOG_TAG, "L_LAUNCH_BRIDGE_INACTIVE reason=" + err);
            HookInstall.inactive(err.toString());
            return;
        }
        Context ctx = GestureDirectorBridge.resolveContext(app);
        appContext = ctx;
        refs = resolved;
        mainHandler = new Handler(Looper.getMainLooper());
        HandlerThread ht = new HandlerThread("C17LaunchRunner", Process.THREAD_PRIORITY_DISPLAY);
        ht.start();
        runnerHandler = new Handler(ht.getLooper());
        cachedDisplayCornerR = queryDisplayCornerRadius(ctx);
        initRemoteTransitionCache(resolved);

        HookInstall.track(XposedBridge.hookMethod(resolved.gridCallMethod, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (runtimeFailed.get() || param == null || param.args == null || param.args.length < 1) {
                    return;
                }
                if (!(param.args[0] instanceof String)) return;
                String method = (String) param.args[0];
                if (LaunchBridgePolicy.PRIVATE_PING_METHOD.equals(method)) {
                    param.setResult(handlePing());
                    return;
                }
                if (!LaunchBridgePolicy.PRIVATE_IPC_METHOD.equals(method)) {
                    // 100% passthrough for every native grid_control call.
                    return;
                }
                try {
                    Bundle extras = (param.args.length >= 3 && param.args[2] instanceof Bundle)
                            ? (Bundle) param.args[2] : null;
                    param.setResult(handleLaunchCall(extras));
                } catch (Throwable error) {
                    HookInstall.noteRuntimeError(GROUP_ID, runtimeFailed, error);
                    param.setResult(replyBundle(false, LaunchBridgePolicy.STATUS_REMOTE_ERROR));
                }
            }
        }));
        installed = true;
        Log.i(LOG_TAG, "L_LAUNCH_BRIDGE_INSTALLED displayCornerR=" + cachedDisplayCornerR
                + " remoteCached=" + (cachedRemoteTransition != null));
    }

    private static void initRemoteTransitionCache(final GestureBridgeSymbols.LaunchBridgeRefs r) {
        try {
            Object at = r.currentActivityThreadMethod.invoke(null);
            cachedAppThread = at != null ? r.getApplicationThreadMethod.invoke(at) : null;
            Binder remoteBinder = new Binder() {
                @Override
                protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                    if (code == INTERFACE_TRANSACTION) {
                        reply.writeString(IREMOTE_DESC);
                        return true;
                    }
                    if (code == r.txStartAnimation) {
                        data.enforceInterface(IREMOTE_DESC);
                        IBinder token = data.readStrongBinder();
                        Object info = readTypedObject(data, r.transitionInfoCreator);
                        SurfaceControl.Transaction startT = readTypedObject(data, SurfaceControl.Transaction.CREATOR);
                        IBinder cbBinder = data.readStrongBinder();
                        Object cb = cbBinder != null ? invokeQuiet(r.finishedCbAsInterface, null, cbBinder) : null;
                        onRemoteStartAnimation(token, info, startT, cb);
                        return true;
                    }
                    if (code == r.txMergeAnimation) {
                        data.enforceInterface(IREMOTE_DESC);
                        data.readStrongBinder();
                        Object info = readTypedObject(data, r.transitionInfoCreator);
                        SurfaceControl.Transaction mergeT = readTypedObject(data, SurfaceControl.Transaction.CREATOR);
                        data.readStrongBinder();
                        IBinder cbBinder = data.readStrongBinder();
                        Object cb = cbBinder != null ? invokeQuiet(r.finishedCbAsInterface, null, cbBinder) : null;
                        onRemoteMergeOrTakeover(InterruptHandoverPolicy.MergeKind.MERGE, info, mergeT, cb);
                        return true;
                    }
                    if (code == r.txTakeOverAnimation) {
                        data.enforceInterface(IREMOTE_DESC);
                        data.readStrongBinder();
                        Object info = readTypedObject(data, r.transitionInfoCreator);
                        SurfaceControl.Transaction takeT = readTypedObject(data, SurfaceControl.Transaction.CREATOR);
                        IBinder cbBinder = data.readStrongBinder();
                        Object cb = cbBinder != null ? invokeQuiet(r.finishedCbAsInterface, null, cbBinder) : null;
                        onRemoteMergeOrTakeover(InterruptHandoverPolicy.MergeKind.TAKEOVER, info, takeT, cb);
                        return true;
                    }
                    if (code == r.txOnTransitionConsumed) {
                        data.enforceInterface(IREMOTE_DESC);
                        data.readStrongBinder();
                        data.readInt();
                        onRemoteMergeOrTakeover(InterruptHandoverPolicy.MergeKind.CONSUMED, null, null, null);
                        return true;
                    }
                    if (code == r.txOnTransitionAbort) {
                        data.enforceInterface(IREMOTE_DESC);
                        onRemoteMergeOrTakeover(InterruptHandoverPolicy.MergeKind.ABORT, null, null, null);
                        return true;
                    }
                    try {
                        return super.onTransact(code, data, reply, flags);
                    } catch (Throwable t) {
                        return false;
                    }
                }
            };
            remoteBinder.attachInterface(null, IREMOTE_DESC);
            Object iRemote = r.iRemoteAsInterface.invoke(null, remoteBinder);
            if (r.remoteTransitionCtorWithThread != null && cachedAppThread != null) {
                cachedRemoteTransition = r.remoteTransitionCtorWithThread.newInstance(
                        iRemote, cachedAppThread, "C17M3LaunchBridge");
            } else if (r.remoteTransitionCtorSimple != null) {
                cachedRemoteTransition = r.remoteTransitionCtorSimple.newInstance(iRemote, "C17M3LaunchBridge");
            }
        } catch (Throwable t) {
            Log.w(LOG_TAG, "L_REMOTE_CACHE_ERR " + t);
            cachedRemoteTransition = null;
        }
    }

    private static Bundle handlePing() {
        int callingUid = Binder.getCallingUid();
        int homeUid = resolveHomeRoleUid(callingUid);
        if (homeUid <= 0 || callingUid != homeUid) {
            return replyBundle(false, LaunchBridgePolicy.STATUS_UNAUTH_UID + ":" + callingUid + "!=" + homeUid);
        }
        boolean breaker = GestureDirectorBridge.isBreakerTrippedForLaunch();
        Bundle b = replyBundle(!breaker, breaker ? LaunchBridgePolicy.STATUS_BREAKER_TRIPPED : LaunchBridgePolicy.STATUS_OK);
        b.putInt("homeUid", homeUid);
        return b;
    }

    private static Bundle handleLaunchCall(final Bundle extras) {
        final long recvNs = SystemClock.elapsedRealtimeNanos();
        int callingUid = Binder.getCallingUid();
        int homeUid = resolveHomeRoleUid(callingUid);
        boolean breaker = GestureDirectorBridge.isBreakerTrippedCachedAsyncRefresh();
        // Reject unauthorized UID / tripped breaker before any cache initialization or payload work.
        String precheckStatus = ADMISSION.precheck(callingUid, homeUid, breaker);
        if (precheckStatus != null) {
            if (HookSettings.logsEnabled()) {
                boolean preIsIntent = extras != null && extras.getBoolean("isIntent", false);
                Log.i(LOG_TAG, "L_LAUNCH_REJECT status=" + precheckStatus
                        + " isIntent=" + preIsIntent
                        + " callerUid=" + callingUid + " homeUid=" + homeUid);
            }
            return replyBundle(false, precheckStatus);
        }
        if (extras == null) {
            return replyBundle(false, LaunchBridgePolicy.STATUS_INVALID_TARGET);
        }
        final String pkg = extras.getString("pkg");
        final String cls = extras.getString("cls");
        final long clickElapsedNs = extras.getLong("clickElapsedNs", 0L);
        final boolean isIntent = extras.getBoolean("isIntent", false);

        if (!LaunchBridgePolicy.isSafeServerTarget(pkg, cls)) {
            if (HookSettings.logsEnabled()) {
                Log.i(LOG_TAG, "L_LAUNCH_REJECT status=" + LaunchBridgePolicy.STATUS_INVALID_TARGET
                        + " pkg=" + pkg + " isIntent=" + isIntent
                        + " callerUid=" + callingUid + " homeUid=" + homeUid);
            }
            return replyBundle(false, LaunchBridgePolicy.STATUS_INVALID_TARGET);
        }
        if (clickElapsedNs <= 0L || recvNs < clickElapsedNs) {
            if (HookSettings.logsEnabled()) {
                Log.i(LOG_TAG, "L_LAUNCH_REJECT status=" + LaunchBridgePolicy.STATUS_INVALID_TS
                        + " pkg=" + pkg + " isIntent=" + isIntent
                        + " callerUid=" + callingUid + " homeUid=" + homeUid);
            }
            return replyBundle(false, LaunchBridgePolicy.STATUS_INVALID_TS);
        }

        // Snapshot minimal data before returning ACK immediately (<2ms).
        final RectF iconRect = extras.getParcelable("iconRect");
        final float iconCornerR = extras.getFloat("cornerR", 38f);
        final Bitmap iconBitmap = extras.getParcelable("iconBitmap");
        final Intent incomingIntent = extras.containsKey("intent") ? (Intent) extras.getParcelable("intent") : null;
        final int flags = extras.getInt("flags", 0);

        // Never pollute the 150ms dedupe table when the runner is unavailable.
        if (runnerHandler == null || iconRect == null || iconRect.isEmpty()) {
            return replyBundle(false, LaunchBridgePolicy.STATUS_SERVICE_UNAVAILABLE);
        }
        if (cachedRemoteTransition == null) {
            initRemoteTransitionCache(refs);
        }
        if (cachedRemoteTransition == null) {
            return replyBundle(false, LaunchBridgePolicy.STATUS_SERVICE_UNAVAILABLE);
        }

        final long admitNowNs = SystemClock.elapsedRealtimeNanos();
        LaunchBridgePolicy.AdmissionResult adm = ADMISSION.admit(
                callingUid, homeUid, breaker, clickElapsedNs, admitNowNs, pkg, cls);
        if (!adm.admitted) {
            if (HookSettings.logsEnabled()) {
                Log.i(LOG_TAG, "L_LAUNCH_REJECT status=" + adm.status
                        + " pkg=" + pkg + " isIntent=" + isIntent
                        + " callerUid=" + callingUid + " homeUid=" + homeUid
                        + " ageMs=" + String.format(java.util.Locale.US, "%.3f", adm.ageNs / 1e6));
            }
            return replyBundle(false, adm.status);
        }

        final PendingLaunch pl = new PendingLaunch(
                pkg, cls, clickElapsedNs, admitNowNs,
                new RectF(iconRect), iconCornerR, iconBitmap, isIntent);
        PENDING_LAUNCHES.put(pkg, cls, admitNowNs, pl);

        if (!runnerHandler.postAtFrontOfQueue(new Runnable() {
            @Override
            public void run() {
                issuePrivilegedStart(pl, incomingIntent, flags);
            }
        })) {
            PENDING_LAUNCHES.removeIfSame(pkg, cls, pl);
            ADMISSION.forgetIfSame(pkg, cls, clickElapsedNs);
            return replyBundle(false, LaunchBridgePolicy.STATUS_SERVICE_UNAVAILABLE);
        }

        if (HookSettings.logsEnabled()) {
            long ackNs = SystemClock.elapsedRealtimeNanos();
            Log.i(LOG_TAG, "L_LAUNCH_ACK pkg=" + pkg + " isIntent=" + isIntent
                    + " ageMs=" + String.format(java.util.Locale.US, "%.3f", adm.ageNs / 1e6)
                    + " srvMs=" + String.format(java.util.Locale.US, "%.3f", (ackNs - recvNs) / 1e6));
        }
        // Return ACK immediately BEFORE startActivity executes so Niagara main thread never blocks.
        return replyBundle(true, LaunchBridgePolicy.STATUS_OK);
    }

    private static void discardPending(PendingLaunch pl) {
        if (pl != null) {
            PENDING_LAUNCHES.removeIfSame(pl.pkg, pl.cls, pl);
        }
    }

    private static void issuePrivilegedStart(PendingLaunch pl, Intent incomingIntent, int flags) {
        Context ctx = appContext;
        GestureBridgeSymbols.LaunchBridgeRefs r = refs;
        Object rt = cachedRemoteTransition;
        if (ctx == null || r == null || rt == null) {
            discardPending(pl);
            return;
        }

        // Explicit server-side safety assertion: NEVER launch com.android.launcher/.Launcher or Niagara.
        if (!LaunchBridgePolicy.isSafeServerTarget(pl.pkg, pl.cls)) {
            Log.w(LOG_TAG, "L_ABORT_UNSAFE_TARGET pkg=" + pl.pkg + " cls=" + pl.cls
                    + " isIntent=" + pl.isIntent);
            discardPending(pl);
            return;
        }
        try {
            Intent launch;
            if (pl.isIntent && incomingIntent != null) {
                launch = new Intent(incomingIntent);
                if (launch.getComponent() == null) {
                    launch.setComponent(new ComponentName(pl.pkg, pl.cls));
                }
            } else {
                launch = new Intent(Intent.ACTION_MAIN);
                launch.addCategory(Intent.CATEGORY_LAUNCHER);
                launch.setComponent(new ComponentName(pl.pkg, pl.cls));
            }
            launch.setSourceBounds(null);
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            if ((flags & LaunchBridgePolicy.FLAG_ACTIVITY_LAUNCH_ADJACENT) != 0) {
                discardPending(pl);
                return;
            }
            // Defensive in-flight same-taskId CLOSING -> OPENING in-place retarget branch.
            if (GestureDirectorBridge.tryRetargetClosingToOpening(
                    pl.pkg, pl.cls, pl.iconRect, pl.iconCornerR, cachedDisplayCornerR)) {
                discardPending(pl);
                return;
            }
            ActivityOptions opts = (ActivityOptions) r.makeRemoteTransitionMethod.invoke(null, rt);
            long beforeStartNs = SystemClock.elapsedRealtimeNanos();
            ctx.startActivity(launch, opts.toBundle());
            long afterStartNs = SystemClock.elapsedRealtimeNanos();
            if (HookSettings.logsEnabled()) {
                Log.i(LOG_TAG, "L_LAUNCH_ISSUED pkg=" + pl.pkg + " isIntent=" + pl.isIntent
                        + " clickToStartMs=" + String.format(java.util.Locale.US, "%.3f",
                        (beforeStartNs - pl.clickElapsedNs) / 1e6)
                        + " startCallMs=" + String.format(java.util.Locale.US, "%.3f",
                        (afterStartNs - beforeStartNs) / 1e6));
            }
        } catch (Throwable t) {
            Log.w(LOG_TAG, "L_LAUNCH_START_ERR pkg=" + pl.pkg + " isIntent=" + pl.isIntent + " err=" + t);
            discardPending(pl);
        }
    }

    private static void onRemoteStartAnimation(IBinder token, final Object info,
                                               final SurfaceControl.Transaction startT,
                                               final Object finishCb) {
        final GestureBridgeSymbols.LaunchBridgeRefs r = refs;

        if (r == null || info == null || startT == null || finishCb == null || mainHandler == null) {
            safeFinishRaw(startT, finishCb);
            return;
        }

        // ck2 (H0=false) registers AnimationHandler callbacks on main looper (Lxj3.b);
        // keep W0=true frame 0, updates, and D() cleanup strictly on mainHandler.
        mainHandler.postAtFrontOfQueue(new Runnable() {
            @Override
            public void run() {
                startCk2AnimationOnRunner(r, info, startT, finishCb);
            }
        });
    }

    private static void startCk2AnimationOnRunner(GestureBridgeSymbols.LaunchBridgeRefs r,
                                                  Object info,
                                                  SurfaceControl.Transaction startT,
                                                  final Object finishCb) {
        final long startEntryNs = SystemClock.elapsedRealtimeNanos();
        try {
            @SuppressWarnings("unchecked")
            List<Object> changes = (List<Object>) r.getChangesMethod.invoke(info);
            SurfaceControl rootLeash = extractRootLeash(r, info);
            if (changes == null || changes.isEmpty() || rootLeash == null || !rootLeash.isValid()) {
                safeFinishRaw(startT, finishCb);
                releaseInfoSurfacesQuiet(r, info);
                return;
            }

            SurfaceControl openLeash = null;
            SurfaceControl homeLeash = null;
            int taskId = -1;
            ComponentName topComp = null;
            Rect endBounds = null;
            int openLayer = 10;

            for (Object ch : changes) {
                int mode = (Integer) r.changeGetModeMethod.invoke(ch);
                SurfaceControl sc = (SurfaceControl) r.changeGetLeashMethod.invoke(ch);
                if (sc == null || !sc.isValid()) continue;
                Object ti = r.changeGetTaskInfoMethod.invoke(ch);
                int actType = 0;
                int chTaskId = -1;
                ComponentName chComp = null;
                if (ti != null) {
                    actType = readIntFieldQuiet(ti, "getActivityType", "topActivityType");
                    chTaskId = readTaskIdQuiet(ti);
                    chComp = readComponentQuiet(ti);
                }
                if ((mode == MODE_OPEN || mode == MODE_TO_FRONT) && actType != ACTIVITY_TYPE_HOME) {
                    if (openLeash == null) {
                        openLeash = sc;
                        taskId = chTaskId;
                        topComp = chComp;
                        endBounds = (Rect) r.changeGetEndAbsBoundsMethod.invoke(ch);
                    }
                } else if ((mode == MODE_CLOSE || mode == MODE_TO_BACK) && actType == ACTIVITY_TYPE_HOME) {
                    homeLeash = sc;
                }
            }

            if (openLeash == null || !openLeash.isValid()) {
                safeFinishRaw(startT, finishCb);
                releaseInfoSurfacesQuiet(r, info);
                return;
            }
            // Reject accidentally catching OplusLauncher itself.
            if (topComp != null && LaunchBridgePolicy.isLauncherOrSelf(topComp.getPackageName())) {
                Log.w(LOG_TAG, "L_ANIM_SKIP_LAUNCHER comp=" + topComp);
                safeFinishRaw(startT, finishCb);
                releaseInfoSurfacesQuiet(r, info);
                return;
            }

            // Finish any stale open session on the same taskId cleanly before taking over,
            // and enforce hard bounded concurrency cap (MAX_CONCURRENT_SESSIONS = 4).
            ActiveLaunchSession existing = taskId > 0 ? ACTIVE_SESSIONS.get(taskId) : null;
            if (existing != null) {
                existing.frozen.set(true);
                finishSessionOnce(existing, "superseded", true);
            }
            evictOldestIfAtCapacity();

            // Consume the best pending payload only after confirming a valid non-HOME openLeash.
            String actualPkg = topComp != null ? topComp.getPackageName() : null;
            String actualCls = topComp != null ? topComp.getClassName() : null;
            LaunchBridgePolicy.PendingMatch<PendingLaunch> match =
                    PENDING_LAUNCHES.consumeBestMatch(actualPkg, actualCls, startEntryNs);
            String matchMode = match.mode;
            PendingLaunch pl = match.payload;

            DisplayMetrics dm = appContext != null ? appContext.getResources().getDisplayMetrics() : null;
            final float fullW = (endBounds != null && endBounds.width() > 0)
                    ? endBounds.width() : (dm != null ? dm.widthPixels : 1440f);
            final float fullH = (endBounds != null && endBounds.height() > 0)
                    ? endBounds.height() : (dm != null ? dm.heightPixels : 3168f);
            final RectF startRect = (pl != null && pl.iconRect != null && !pl.iconRect.isEmpty())
                    ? new RectF(pl.iconRect)
                    : new RectF(fullW * 0.4f, fullH * 0.45f, fullW * 0.6f, fullH * 0.45f + fullW * 0.2f);
            final RectF targetRect = new RectF(0f, 0f, fullW, fullH);
            final float startCornerR = pl != null ? pl.iconCornerR : startRect.width() * LaunchBridgePolicy.DEFAULT_ICON_CORNER_RATIO;
            final float displayCornerR = cachedDisplayCornerR > 0f
                    ? cachedDisplayCornerR : LaunchBridgePolicy.DEFAULT_DISPLAY_CORNER_FALLBACK_PX;

            // Create sibling temporary rounded icon layer above openLeash under rootLeash.
            SurfaceControl iconSc = null;
            final int iconBufW;
            final int iconBufH;
            if (pl != null && pl.iconBitmap != null && !pl.iconBitmap.isRecycled()) {
                iconBufW = pl.iconBitmap.getWidth();
                iconBufH = pl.iconBitmap.getHeight();
                iconSc = createIconSurface(rootLeash, pl.iconBitmap, openLayer + 10, startT);
            } else {
                iconBufW = 0;
                iconBufH = 0;
            }
            startT.setLayer(openLeash, openLayer);

            // Register OPENING slot in shared TransitionDirectorPolicy (ready for M4 interrupts).
            final int slotTaskId = taskId > 0 ? taskId : (int) (SystemClock.uptimeMillis() & 0x7fffffff);
            TransitionDirectorPolicy.Decision dirDec = GestureDirectorBridge.director().dispatch(
                    TransitionDirectorPolicy.Event.OPEN_REQUEST, slotTaskId, SystemClock.uptimeMillis());
            final long gen = dirDec.gen();

            final Object ck2 = r.ck2Ctor.newInstance(startRect, targetRect, new PointF(0f, 1f), true);
            r.ck2V0Field.set(ck2, r.ck2AnimTypeLaunchEnum);
            r.ck2W0Field.setBoolean(ck2, true);
            r.ck2H0Field.setBoolean(ck2, false);
            r.ck2StartRadiusMethod.invoke(ck2, startCornerR);
            r.ck2EndRadiusMethod.invoke(ck2, displayCornerR);

            // Direct field writes for iOS 27 overdamped open (NEVER call ck2.z()).
            float kPos = (float) Ios27SpringSpec.OPEN_POS_K_DEFAULT;
            float kScale = (float) Ios27SpringSpec.OPEN_SCALE_K_DEFAULT;
            float zOpen = (float) Ios27SpringSpec.OPEN_ZETA;
            float kRad = (float) Ios27SpringSpec.OPEN_CORNER_K;
            float zRad = (float) Ios27SpringSpec.OPEN_CORNER_ZETA;
            r.stiffX.setFloat(ck2, kPos); r.dampX.setFloat(ck2, zOpen);
            r.stiffY.setFloat(ck2, kPos); r.dampY.setFloat(ck2, zOpen);
            r.stiffW.setFloat(ck2, kScale); r.dampW.setFloat(ck2, zOpen);
            r.stiffRatio.setFloat(ck2, kScale); r.dampRatio.setFloat(ck2, zOpen);
            r.stiffRadius.setFloat(ck2, kRad); r.dampRadius.setFloat(ck2, zRad);
            r.stiffAlpha.setFloat(ck2, 2000f); r.dampAlpha.setFloat(ck2, 1.0f);
            r.stiffRotate.setFloat(ck2, 400f); r.dampRotate.setFloat(ck2, 1.0f);

            final long animStartNs = startEntryNs;
            final ActiveLaunchSession session = new ActiveLaunchSession(
                    slotTaskId, gen, topComp, ck2, openLeash, homeLeash, iconSc, finishCb, info,
                    fullW, fullH, displayCornerR, startRect, animStartNs);
            ACTIVE_SESSIONS.put(slotTaskId, session);

            final float startRatio = startRect.width() > 0f ? startRect.height() / startRect.width() : 1.0f;
            final float targetRatio = fullW > 0f ? fullH / fullW : 2.2f;
            final Rect tmpCrop = new Rect();
            final Rect tmpIconCrop = new Rect();
            final SurfaceControl.Transaction[] pendingStartT = {startT};

            Object listenerProxy = Proxy.newProxyInstance(
                    r.uj2Interface.getClassLoader(),
                    new Class<?>[]{r.uj2Interface},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            if ("onUpdate".equals(method.getName()) && args != null && args.length >= 6) {
                                onLaunchFrame(session, (RectF) args[0], (Float) args[2], (Float) args[3],
                                        startRatio, targetRatio, iconBufW, iconBufH,
                                        tmpCrop, tmpIconCrop, pendingStartT);
                            }
                            return null;
                        }
                    });
            r.ck2AddListenerMethod.invoke(ck2, listenerProxy);

            // Arm 4s orphan watchdog + 350ms safety settle.
            session.watchdogRunnable = new Runnable() {
                @Override
                public void run() {
                    finishSessionOnce(session, "watchdog_4s", true);
                }
            };
            session.safetySettleRunnable = new Runnable() {
                @Override
                public void run() {
                    finishSessionOnce(session, "safety_max", true);
                }
            };
            mainHandler.postDelayed(session.watchdogRunnable, LaunchBridgePolicy.WATCHDOG_TIMEOUT_MS);
            mainHandler.postDelayed(session.safetySettleRunnable, LaunchBridgePolicy.LAUNCH_SETTLE_MAX_MS);

            if (HookSettings.logsEnabled()) {
                long clickToAnimNs = pl != null ? (startEntryNs - pl.clickElapsedNs) : -1L;
                Log.i(LOG_TAG, "L_ANIM_START taskId=" + slotTaskId + " gen=" + gen
                        + " comp=" + (topComp != null ? topComp.flattenToShortString() : "null")
                        + " matchMode=" + matchMode
                        + " isIntent=" + (pl != null ? pl.isIntent : "none")
                        + " iconRect=" + startRect.toShortString()
                        + " startR=" + String.format(java.util.Locale.US, "%.1f", startCornerR)
                        + " dispR=" + String.format(java.util.Locale.US, "%.1f", displayCornerR)
                        + " homeLeash=" + (homeLeash != null && homeLeash.isValid())
                        + " iconSc=" + (iconSc != null && iconSc.isValid())
                        + " clickToAnimMs=" + String.format(java.util.Locale.US, "%.3f", clickToAnimNs / 1e6));
            }

            // Start ck2 with W0=true (runs frame 0 synchronously on mainHandler).
            r.ck2InitMethod.invoke(ck2);
            // Guarantee frame 0 transaction was applied only if not already frozen/yielded.
            if (pendingStartT[0] != null) {
                SurfaceControl.Transaction leftover = pendingStartT[0];
                pendingStartT[0] = null;
                boolean applyLeftover;
                synchronized (session.txLock) {
                    applyLeftover = !session.frozen.get() && !session.finished.get();
                    if (applyLeftover) leftover.apply();
                }
                leftover.close();
            }
        } catch (Throwable t) {
            Log.w(LOG_TAG, "L_ANIM_SETUP_ERR " + t);
            safeFinishRaw(startT, finishCb);
            releaseInfoSurfacesQuiet(r, info);
        }
    }

    private static void onLaunchFrame(ActiveLaunchSession s, RectF rawRect, float rawRatio, float rawRadius,
                                      float startRatio, float targetRatio, int iconBufW, int iconBufH,
                                      Rect tmpCrop, Rect tmpIconCrop,
                                      SurfaceControl.Transaction[] pendingStartT) {
        if (s.frozen.get() || s.finished.get() || rawRect == null || !s.openLeash.isValid()) return;
        SurfaceControl.Transaction t;
        boolean isFirst = pendingStartT[0] != null;
        if (isFirst) {
            t = pendingStartT[0];
            pendingStartT[0] = null;
        } else {
            t = new SurfaceControl.Transaction();
        }
        try {
            double elapsedMs = Math.max(0.0, (SystemClock.elapsedRealtimeNanos() - s.animStartNs) / 1e6);
            float drawW = Math.max(s.iconRect.width(), rawRect.width());
            double widthProg = LaunchBridgePolicy.openingWidthProgress(s.iconRect.width(), drawW, s.fullW);
            float effRatio = LaunchBridgePolicy.smoothOpeningRatio(
                    rawRatio, startRatio, targetRatio, elapsedMs, widthProg);
            float drawH = Math.max(s.iconRect.height(), drawW * effRatio);
            float cx = rawRect.centerX();
            float cy = rawRect.centerY();
            float left = cx - drawW * 0.5f;
            float top = cy - drawH * 0.5f;

            float scale = Math.max(0.01f, drawW / s.fullW);
            int cropW = Math.max(1, Math.round(s.fullW));
            int cropH = Math.max(1, Math.min(Math.round(s.fullH), Math.round(drawH / scale)));
            tmpCrop.set(0, 0, cropW, cropH);

            float screenCornerR = Math.max(0f, rawRadius);
            float bufCornerR = LaunchBridgePolicy.clampedBufferCornerRadius(
                    screenCornerR, scale, cropW, cropH);
            float winAlpha = LaunchBridgePolicy.windowAlphaAt(elapsedMs);

            GestureBridgeSymbols.LaunchBridgeRefs r = refs;
            t.setPosition(s.openLeash, left, top);
            r.txSetMatrixMethod.invoke(t, s.openLeash, scale, 0f, 0f, scale);
            r.txSetWindowCropMethod.invoke(t, s.openLeash, tmpCrop);
            r.txSetCornerRadiusMethod.invoke(t, s.openLeash, bufCornerR);
            t.setAlpha(s.openLeash, winAlpha);
            r.txShowMethod.invoke(t, s.openLeash);

            if (s.iconSc != null && s.iconSc.isValid() && !s.iconRemoved && iconBufW > 0 && iconBufH > 0) {
                float iconAlpha = LaunchBridgePolicy.iconAlphaAt(elapsedMs);
                if (iconAlpha > 0.004f) {
                    float iconScale = Math.max(0.01f, Math.max(drawW / iconBufW, drawH / iconBufH));
                    int icW = Math.max(1, Math.min(iconBufW, Math.round(drawW / iconScale)));
                    int icH = Math.max(1, Math.min(iconBufH, Math.round(drawH / iconScale)));
                    int icL = Math.max(0, (iconBufW - icW) / 2);
                    int icT = Math.max(0, (iconBufH - icH) / 2);
                    tmpIconCrop.set(icL, icT, icL + icW, icT + icH);
                    float iconBufR = LaunchBridgePolicy.clampedBufferCornerRadius(
                            screenCornerR, iconScale, icW, icH);
                    t.setPosition(s.iconSc, left - icL * iconScale, top - icT * iconScale);
                    r.txSetMatrixMethod.invoke(t, s.iconSc, iconScale, 0f, 0f, iconScale);
                    r.txSetWindowCropMethod.invoke(t, s.iconSc, tmpIconCrop);
                    r.txSetCornerRadiusMethod.invoke(t, s.iconSc, iconBufR);
                    t.setAlpha(s.iconSc, iconAlpha);
                    r.txShowMethod.invoke(t, s.iconSc);
                } else {
                    t.setAlpha(s.iconSc, 0f);
                    r.txHideMethod.invoke(t, s.iconSc);
                    r.txRemoveMethod.invoke(t, s.iconSc);
                    s.iconRemoved = true;
                }
            }

            if (s.homeLeash != null && s.homeLeash.isValid()) {
                float homeScale = LaunchBridgePolicy.openingHomeScaleAt(elapsedMs);
                if (homeScale < 0.999f) {
                    float hx = (s.fullW * (1f - homeScale)) * 0.5f;
                    float hy = (s.fullH * (1f - homeScale)) * 0.5f;
                    r.txSetMatrixMethod.invoke(t, s.homeLeash, homeScale, 0f, 0f, homeScale);
                    t.setPosition(s.homeLeash, hx, hy);
                }
            }

            boolean applied;
            synchronized (s.txLock) {
                if (s.frozen.get() || s.finished.get()) {
                    applied = false;
                } else {
                    t.apply();
                    s.lastDrawLeft = left;
                    s.lastDrawTop = top;
                    s.lastDrawRight = left + drawW;
                    s.lastDrawBottom = top + drawH;
                    s.lastCornerR = screenCornerR;
                    s.lastWinAlpha = winAlpha;
                    s.hasDrawSnapshot = true;
                    s.frameCount++;
                    applied = true;
                }
            }
            if (!applied) return;
            if (!s.firstFrameApplied) {
                s.firstFrameApplied = true;
                if (HookSettings.logsEnabled()) {
                    Log.i(LOG_TAG, "L_CK2_FRAME1 taskId=" + s.taskId
                            + " animToF0Ms=" + String.format(java.util.Locale.US, "%.3f", elapsedMs)
                            + " effRatio=" + String.format(java.util.Locale.US, "%.3f", effRatio)
                            + " bufR=" + String.format(java.util.Locale.US, "%.1f", bufCornerR)
                            + " winAlpha=" + String.format(java.util.Locale.US, "%.3f", winAlpha));
                }
            }
            if (LaunchBridgePolicy.isLaunchSettled(elapsedMs, drawW, drawH, s.fullW, s.fullH)) {
                finishSessionOnce(s, "settled", true);
            }
        } catch (Throwable err) {
            Log.w(LOG_TAG, "L_FRAME_ERR " + err);
            finishSessionOnce(s, "frame_err", true);
        } finally {
            t.close();
        }
    }

    private static void evictOldestIfAtCapacity() {
        int capBeforeInsert = InterruptHandoverPolicy.MAX_CONCURRENT_SESSIONS - 1;
        if (ACTIVE_SESSIONS.size() <= capBeforeInsert) return;
        List<InterruptHandoverPolicy.SessionMeta> metas = new ArrayList<>(ACTIVE_SESSIONS.size());
        for (ActiveLaunchSession s : ACTIVE_SESSIONS.values()) {
            if (s != null && !s.finished.get()) {
                metas.add(new InterruptHandoverPolicy.SessionMeta(s.taskId, s.gen, s.animStartNs));
            }
        }
        List<InterruptHandoverPolicy.SessionMeta> evictions =
                InterruptHandoverPolicy.selectEvictions(metas, capBeforeInsert);
        for (InterruptHandoverPolicy.SessionMeta m : evictions) {
            ActiveLaunchSession old = ACTIVE_SESSIONS.get(m.taskId);
            if (old != null && old.gen == m.gen) {
                old.frozen.set(true);
                finishSessionOnce(old, "capacity_evict", true);
            }
        }
    }

    private static void finishSessionOnce(final ActiveLaunchSession s, final String reason,
                                          final boolean resetOpenLeash) {
        if (s == null || !s.finishGuard.tryFinish(reason)) return;
        s.frozen.set(true);
        s.finished.set(true);
        if (mainHandler != null && s.watchdogRunnable != null) {
            mainHandler.removeCallbacks(s.watchdogRunnable);
        }
        if (mainHandler != null && s.safetySettleRunnable != null) {
            mainHandler.removeCallbacks(s.safetySettleRunnable);
        }
        ACTIVE_SESSIONS.remove(s.taskId, s);

        Runnable cleanup = new Runnable() {
            @Override
            public void run() {
                GestureBridgeSymbols.LaunchBridgeRefs r = refs;
                SurfaceControl.Transaction t = new SurfaceControl.Transaction();
                try {
                    synchronized (s.txLock) {
                        if (r != null && s.openLeash != null && s.openLeash.isValid()) {
                            if (resetOpenLeash) {
                                r.txSetMatrixMethod.invoke(t, s.openLeash, 1f, 0f, 0f, 1f);
                                t.setPosition(s.openLeash, 0f, 0f);
                                r.txSetWindowCropMethod.invoke(t, s.openLeash, (Rect) null);
                                r.txSetCornerRadiusMethod.invoke(t, s.openLeash, 0f);
                                t.setAlpha(s.openLeash, 1f);
                                r.txShowMethod.invoke(t, s.openLeash);
                            } else if (s.lastWinAlpha < 0.99f) {
                                // Keep mid-flight geometry and corner radius untouched; only ensure
                                // opacity when removing a still cross-fading icon layer.
                                t.setAlpha(s.openLeash, 1f);
                            }
                        }
                        if (r != null && s.homeLeash != null && s.homeLeash.isValid()
                                && !hasOtherActiveOpeningSession(s)) {
                            r.txSetMatrixMethod.invoke(t, s.homeLeash, 1f, 0f, 0f, 1f);
                            t.setPosition(s.homeLeash, 0f, 0f);
                            t.setAlpha(s.homeLeash, 1f);
                        }
                        if (r != null && s.iconSc != null && !s.iconRemoved) {
                            if (s.iconSc.isValid()) {
                                t.setAlpha(s.iconSc, 0f);
                                r.txHideMethod.invoke(t, s.iconSc);
                                r.txRemoveMethod.invoke(t, s.iconSc);
                            }
                            s.iconRemoved = true;
                        }
                        t.apply();
                    }
                } catch (Throwable ignored) {
                } finally {
                    t.close();
                }
                if (s.iconSc != null) {
                    try { s.iconSc.release(); } catch (Throwable ignored) {}
                }
                if (r != null && s.ck2 != null) {
                    try { r.ck2EndMethod.invoke(s.ck2); } catch (Throwable ignored) {}
                }
                if (r != null && s.finishCb != null) {
                    try { r.onTransitionFinishedMethod.invoke(s.finishCb, null, null); } catch (Throwable ignored) {}
                }
                releaseInfoSurfacesQuiet(r, s.transitionInfo);
                try {
                    GestureDirectorBridge.director().finish(s.taskId, s.gen, SystemClock.uptimeMillis());
                } catch (Throwable ignored) {}
                if (HookSettings.logsEnabled()) {
                    double durMs = (SystemClock.elapsedRealtimeNanos() - s.animStartNs) / 1e6;
                    Log.i(LOG_TAG, "L_ANIM_FINISH taskId=" + s.taskId + " gen=" + s.gen
                            + " reason=" + reason + " frames=" + s.frameCount
                            + " openReset=" + resetOpenLeash
                            + " durMs=" + String.format(java.util.Locale.US, "%.2f", durMs));
                }
            }
        };
        if (mainHandler != null && Looper.myLooper() != mainHandler.getLooper()) {
            mainHandler.postAtFrontOfQueue(cleanup);
        } else {
            cleanup.run();
        }
    }

    /**
     * Strictly implements rc9.txt RemoteAnimationRunnerCompat.wrap mergeAnimation protocol:
     * NEVER apply mergeT, NEVER invoke mergeCb.onTransitionFinished(). Close mergeT and release
     * info surfaces immediately, then freeze/yield our own launch transition so WMShell dispatches
     * type=1021 Recents transition natively to FallbackSwipeHandler.
     */
    private static void onRemoteMergeOrTakeover(InterruptHandoverPolicy.MergeKind kind,
                                                Object info,
                                                SurfaceControl.Transaction mergeT,
                                                Object mergeCb) {
        GestureBridgeSymbols.LaunchBridgeRefs r = refs;
        int type = 0;
        int flags = 0;
        if (info != null && r != null) {
            try {
                if (r.getTypeMethod != null) type = (Integer) r.getTypeMethod.invoke(info);
            } catch (Throwable ignored) {}
            try {
                if (r.getFlagsMethod != null) flags = (Integer) r.getFlagsMethod.invoke(info);
            } catch (Throwable ignored) {}
        }
        InterruptHandoverPolicy.MergeDecision dec =
                InterruptHandoverPolicy.decideMerge(kind, type, flags);

        // rc9.txt: close mergeT (NO apply!) and releaseAllSurfaces() immediately on Binder thread.
        if (dec.closeMergeTx && mergeT != null) {
            try { mergeT.close(); } catch (Throwable ignored) {}
        }
        if (dec.releaseInfoSurfaces && info != null && r != null && r.releaseAllSurfacesMethod != null) {
            try { r.releaseAllSurfacesMethod.invoke(info); } catch (Throwable ignored) {}
        }
        // Explicitly NEVER call mergeCb.onTransitionFinished() (would kill incoming type=1021!).

        final int txType = type;
        final int txFlags = flags;
        for (ActiveLaunchSession s : ACTIVE_SESSIONS.values()) {
            if (s == null) continue;
            // Atomic barrier BEFORE any main-thread post so no stale onLaunchFrame can overwrite.
            s.frozen.set(true);
            if (dec.action == InterruptHandoverPolicy.MergeAction.REJECT_YIELD_RECENTS) {
                yieldSessionForRecents(s, dec, txType, txFlags);
            } else {
                finishSessionOnce(s, dec.reason, dec.resetOpenLeash);
            }
        }
    }

    private static void yieldSessionForRecents(final ActiveLaunchSession s,
                                               final InterruptHandoverPolicy.MergeDecision dec,
                                               final int txType,
                                               final int txFlags) {
        if (s == null || !s.finishGuard.tryFinish(dec.reason)) return;
        s.frozen.set(true);
        s.finished.set(true);
        if (mainHandler != null && s.watchdogRunnable != null) {
            mainHandler.removeCallbacks(s.watchdogRunnable);
        }
        if (mainHandler != null && s.safetySettleRunnable != null) {
            mainHandler.removeCallbacks(s.safetySettleRunnable);
        }
        ACTIVE_SESSIONS.remove(s.taskId, s);

        // Fast volatile snapshot immediately on Binder thread so even an ultra-early h99.a sees it.
        final long yieldAtMs = SystemClock.uptimeMillis();
        final String compKey = s.component != null ? s.component.flattenToShortString() : "";
        if (s.hasDrawSnapshot) {
            InterruptHandoverAdapter.recordSnapshot(new InterruptHandoverPolicy.HandoverSnapshot(
                    s.taskId, s.gen, compKey, yieldAtMs, InterruptHandoverPolicy.HANDOVER_TTL_MS,
                    s.lastDrawLeft, s.lastDrawTop, s.lastDrawRight, s.lastDrawBottom,
                    s.lastCornerR, s.lastWinAlpha, 0f, 0f, 0f, 0f,
                    s.fullW, s.fullH, s.displayCornerR, false));
        }

        Runnable yieldRun = new Runnable() {
            @Override
            public void run() {
                GestureBridgeSymbols.LaunchBridgeRefs r = refs;
                long nowMs = SystemClock.uptimeMillis();
                long dragGen = s.gen;
                try {
                    TransitionDirectorPolicy.Decision dragDec = GestureDirectorBridge.director().dispatch(
                            TransitionDirectorPolicy.Event.GESTURE_START_DRAG, s.taskId, nowMs);
                    if (dragDec.accepted()) dragGen = dragDec.gen();
                } catch (Throwable ignored) {}

                float fl = s.hasDrawSnapshot ? s.lastDrawLeft : s.iconRect.left;
                float ft = s.hasDrawSnapshot ? s.lastDrawTop : s.iconRect.top;
                float fr = s.hasDrawSnapshot ? s.lastDrawRight : s.iconRect.right;
                float fb = s.hasDrawSnapshot ? s.lastDrawBottom : s.iconRect.bottom;
                float fcr = s.hasDrawSnapshot ? s.lastCornerR : 0f;
                float fwa = s.hasDrawSnapshot ? s.lastWinAlpha : 1f;
                // Read-only ck2.g(...) snapshot while ck2 is still live (before ck2.D()).
                InterruptHandoverPolicy.HandoverSnapshot upgraded = InterruptHandoverAdapter.captureFromCk2(
                        s.ck2, s.taskId, dragGen, compKey, nowMs,
                        fl, ft, fr, fb, fcr, fwa, s.fullW, s.fullH, s.displayCornerR);
                if (dragGen != s.gen) {
                    InterruptHandoverAdapter.clearForTask(s.taskId, s.gen);
                }
                InterruptHandoverAdapter.recordSnapshot(upgraded);

                // Clean up ONLY C17M3Icon & homeLeash. NEVER reset openLeash to full-screen square!
                SurfaceControl.Transaction t = new SurfaceControl.Transaction();
                try {
                    synchronized (s.txLock) {
                        if (r != null && s.openLeash != null && s.openLeash.isValid() && s.lastWinAlpha < 0.99f) {
                            t.setAlpha(s.openLeash, 1f);
                        }
                        if (r != null && s.homeLeash != null && s.homeLeash.isValid()
                                && !hasOtherActiveOpeningSession(s)) {
                            r.txSetMatrixMethod.invoke(t, s.homeLeash, 1f, 0f, 0f, 1f);
                            t.setPosition(s.homeLeash, 0f, 0f);
                            t.setAlpha(s.homeLeash, 1f);
                        }
                        if (r != null && s.iconSc != null && !s.iconRemoved) {
                            if (s.iconSc.isValid()) {
                                t.setAlpha(s.iconSc, 0f);
                                r.txHideMethod.invoke(t, s.iconSc);
                                r.txRemoveMethod.invoke(t, s.iconSc);
                            }
                            s.iconRemoved = true;
                        }
                        t.apply();
                    }
                } catch (Throwable ignored) {
                } finally {
                    t.close();
                }
                if (s.iconSc != null) {
                    try { s.iconSc.release(); } catch (Throwable ignored) {}
                }
                if (r != null && s.ck2 != null) {
                    try { r.ck2EndMethod.invoke(s.ck2); } catch (Throwable ignored) {}
                }
                // Finish ONLY our own launch transition callback, passing freezeTx so WMShell's
                // finishTransaction does not snap openLeash to full-screen square corners before
                // type=1021 RecentsAnimation starts.
                if (r != null && s.finishCb != null) {
                    SurfaceControl.Transaction freezeTx = null;
                    try {
                        if (s.openLeash != null && s.openLeash.isValid() && s.hasDrawSnapshot) {
                            float fw = Math.max(1f, fr - fl);
                            float fh = Math.max(1f, fb - ft);
                            float fScale = Math.max(0.01f, fw / s.fullW);
                            int fCropW = Math.max(1, Math.round(s.fullW));
                            int fCropH = Math.max(1, Math.min(Math.round(s.fullH), Math.round(fh / fScale)));
                            float fBufR = LaunchBridgePolicy.clampedBufferCornerRadius(
                                    fcr, fScale, fCropW, fCropH);
                            freezeTx = new SurfaceControl.Transaction();
                            freezeTx.setPosition(s.openLeash, fl, ft);
                            r.txSetMatrixMethod.invoke(freezeTx, s.openLeash, fScale, 0f, 0f, fScale);
                            r.txSetWindowCropMethod.invoke(freezeTx, s.openLeash, new Rect(0, 0, fCropW, fCropH));
                            r.txSetCornerRadiusMethod.invoke(freezeTx, s.openLeash, fBufR);
                            freezeTx.setAlpha(s.openLeash, 1f);
                            r.txShowMethod.invoke(freezeTx, s.openLeash);
                        }
                        r.onTransitionFinishedMethod.invoke(s.finishCb, null, freezeTx);
                    } catch (Throwable ignored) {
                    } finally {
                        if (freezeTx != null) {
                            try { freezeTx.close(); } catch (Throwable ignored) {}
                        }
                    }
                }
                releaseInfoSurfacesQuiet(r, s.transitionInfo);
                if (HookSettings.logsEnabled()) {
                    double durMs = (SystemClock.elapsedRealtimeNanos() - s.animStartNs) / 1e6;
                    Log.i(LOG_TAG, "L_RC9_YIELD_RECENTS taskId=" + s.taskId + " gen=" + dragGen
                            + " type=" + txType + " flags=" + txFlags
                            + " frames=" + s.frameCount
                            + " durMs=" + String.format(java.util.Locale.US, "%.2f", durMs)
                            + " fromCk2=" + upgraded.fromCk2Predict
                            + " rect=[" + String.format(java.util.Locale.US, "%.1f", upgraded.left) + ","
                            + String.format(java.util.Locale.US, "%.1f", upgraded.top) + "]["
                            + String.format(java.util.Locale.US, "%.1f", upgraded.right) + ","
                            + String.format(java.util.Locale.US, "%.1f", upgraded.bottom) + "]"
                            + " cornerR=" + String.format(java.util.Locale.US, "%.1f", upgraded.cornerR)
                            + " gVel=(" + String.format(java.util.Locale.US, "%.1f", upgraded.vxPxPerSec) + ","
                            + String.format(java.util.Locale.US, "%.1f", upgraded.vyPxPerSec) + ","
                            + String.format(java.util.Locale.US, "%.1f", upgraded.vwPxPerSec) + ","
                            + String.format(java.util.Locale.US, "%.2f", upgraded.vrPerSec) + ")"
                            + " openLeashReset=false mergeCbCalled=false mergeTxApplied=false");
                }
            }
        };
        if (mainHandler != null && Looper.myLooper() != mainHandler.getLooper()) {
            mainHandler.postAtFrontOfQueue(yieldRun);
        } else {
            yieldRun.run();
        }
    }

    private static SurfaceControl createIconSurface(SurfaceControl parent, Bitmap bmp, int layer,
                                                    SurfaceControl.Transaction startT) {
        try {
            int bw = bmp.getWidth();
            int bh = bmp.getHeight();
            SurfaceControl sc = new SurfaceControl.Builder()
                    .setName("C17M3Icon")
                    .setBufferSize(bw, bh)
                    .setFormat(PixelFormat.TRANSLUCENT)
                    .setParent(parent)
                    .build();
            Surface surf = new Surface(sc);
            try {
                Canvas canvas = surf.lockCanvas(null);
                canvas.drawColor(0, PorterDuff.Mode.CLEAR);
                canvas.drawBitmap(bmp, 0f, 0f, null);
                surf.unlockCanvasAndPost(canvas);
            } finally {
                surf.release();
            }
            startT.setLayer(sc, layer);
            startT.setAlpha(sc, 1f);
            GestureBridgeSymbols.LaunchBridgeRefs r = refs;
            if (r != null) r.txShowMethod.invoke(startT, sc);
            return sc;
        } catch (Throwable t) {
            Log.w(LOG_TAG, "L_ICON_SC_ERR " + t);
            return null;
        }
    }

    private static SurfaceControl extractRootLeash(GestureBridgeSymbols.LaunchBridgeRefs r, Object info) {
        try {
            if (r.getRootLeashMethod != null) {
                Object sc = r.getRootLeashMethod.invoke(info);
                if (sc instanceof SurfaceControl) return (SurfaceControl) sc;
            }
            if (r.getRootMethod != null) {
                Object root = r.getRootMethod.invoke(info, 0);
                if (root != null) {
                    Method gl = root.getClass().getMethod("getLeash");
                    Object sc = gl.invoke(root);
                    if (sc instanceof SurfaceControl) return (SurfaceControl) sc;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static int readIntFieldQuiet(Object taskInfo, String methodName, String fieldName) {
        try {
            Method m = taskInfo.getClass().getMethod(methodName);
            Object v = m.invoke(taskInfo);
            if (v instanceof Integer) return (Integer) v;
        } catch (Throwable ignored) {
        }
        try {
            Object v = taskInfo.getClass().getField(fieldName).get(taskInfo);
            if (v instanceof Integer) return (Integer) v;
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static int readTaskIdQuiet(Object taskInfo) {
        try {
            Object v = taskInfo.getClass().getField("taskId").get(taskInfo);
            if (v instanceof Integer) return (Integer) v;
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static ComponentName readComponentQuiet(Object taskInfo) {
        try {
            Object v = taskInfo.getClass().getField("topActivity").get(taskInfo);
            if (v instanceof ComponentName) return (ComponentName) v;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static int resolveHomeRoleUid(int callingUid) {
        long now = SystemClock.uptimeMillis();
        if (cachedHomeUid > 0 && homeUidCheckedAtMs != Long.MIN_VALUE
                && now - homeUidCheckedAtMs >= 0L && now - homeUidCheckedAtMs < HOME_UID_CACHE_MS
                && callingUid == cachedHomeUid) {
            return cachedHomeUid;
        }
        Context ctx = appContext;
        if (ctx == null) return -1;
        try {
            RoleManager rm = ctx.getSystemService(RoleManager.class);
            GestureBridgeSymbols.LaunchBridgeRefs r = refs;
            if (rm == null || r == null || r.roleGetHoldersMethod == null) return -1;
            @SuppressWarnings("unchecked")
            List<String> holders = (List<String>) r.roleGetHoldersMethod.invoke(rm, RoleManager.ROLE_HOME);
            if (holders == null || holders.isEmpty()) return -1;
            String homePkg = holders.get(0);
            if (!LaunchBridgePolicy.NIAGARA_PKG.equals(homePkg)) {
                cachedHomeUid = -1;
                homeUidCheckedAtMs = now;
                return -1;
            }
            PackageManager pm = ctx.getPackageManager();
            int uid = pm.getPackageUid(homePkg, 0);
            cachedHomeUid = uid;
            homeUidCheckedAtMs = now;
            return uid;
        } catch (Throwable t) {
            return -1;
        }
    }

    private static float queryDisplayCornerRadius(Context ctx) {
        if (ctx == null) return LaunchBridgePolicy.DEFAULT_DISPLAY_CORNER_FALLBACK_PX;
        try {
            WindowManager wm = ctx.getSystemService(WindowManager.class);
            if (wm != null) {
                WindowMetrics metrics = wm.getMaximumWindowMetrics();
                WindowInsets insets = metrics != null ? metrics.getWindowInsets() : null;
                RoundedCorner rc = insets != null ? insets.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT) : null;
                if (rc != null && rc.getRadius() > 0) {
                    return rc.getRadius();
                }
            }
        } catch (Throwable ignored) {
        }
        return LaunchBridgePolicy.DEFAULT_DISPLAY_CORNER_FALLBACK_PX;
    }

    private static Bundle replyBundle(boolean ok, String status) {
        Bundle b = new Bundle();
        b.putBoolean("ok", ok);
        b.putString("status", status);
        return b;
    }

    private static void releaseInfoSurfacesQuiet(GestureBridgeSymbols.LaunchBridgeRefs r, Object info) {
        if (r == null || info == null || r.releaseAllSurfacesMethod == null) return;
        try {
            r.releaseAllSurfacesMethod.invoke(info);
        } catch (Throwable ignored) {
        }
    }

    private static void safeFinishRaw(SurfaceControl.Transaction t, Object finishCb) {
        if (t != null) {
            try { t.apply(); } catch (Throwable ignored) {}
            try { t.close(); } catch (Throwable ignored) {}
        }
        GestureBridgeSymbols.LaunchBridgeRefs r = refs;
        if (r != null && finishCb != null) {
            try { r.onTransitionFinishedMethod.invoke(finishCb, null, null); } catch (Throwable ignored) {}
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T readTypedObject(Parcel data, Parcelable.Creator<?> creator) {
        if (data == null || creator == null) return null;
        if (data.readInt() == 0) return null;
        return (T) creator.createFromParcel(data);
    }

    private static Object invokeQuiet(Method m, Object target, Object... args) {
        try {
            return m.invoke(target, args);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
