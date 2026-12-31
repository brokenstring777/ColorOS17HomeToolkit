package io.github.c17hometoolkit;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.Application;
import android.content.ComponentName;
import android.content.ContentProviderClient;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.c17hometoolkit.XC_MethodHook.MethodHookParam;

/**
 * Optional Niagara Launcher ({@code bitpit.launcher}) launch-delegation hook.
 *
 * <p>Installed strictly inside {@code bitpit.launcher} (never loads any {@code com.android.launcher}
 * hook group). Captures exact icon screen RectF, adaptive/wireframe-safe corner radius, and a
 * {@code <=210x210} Bitmap, then delegates via UID-authenticated private {@code grid_control}
 * IPC with a hard 40ms timeout and single-shot execution gate guaranteeing native fallback on any
 * error, timeout, breaker trip, or stale rejection.
 */
final class NiagaraLaunchBridgeHook {
    static final String GROUP_ID = "n_launch_bridge";
    static final String GROUP_LABEL = "Niagara 应用启动图标委托桥";
    private static final String LOG_TAG = "C17M3";
    private static final String NIAGARA_HOME_ACTIVITY = "bitpit.launcher.ui.HomeActivity";
    private static final Uri GRID_CONTROL_URI =
            Uri.parse("content://" + LaunchBridgePolicy.GRID_CONTROL_AUTHORITY);
    private static final AtomicBoolean runtimeFailed = new AtomicBoolean(false);
    private static final AtomicInteger WORKER_SEQ = new AtomicInteger(1);

    // Keep 1 hot high-priority thread (+ up to 3 overflow) so normal clicks never pay spawn
    // or nice-0 scheduling latency, and a hung Binder call never starves subsequent clicks.
    private static final ThreadPoolExecutor IPC_POOL = new ThreadPoolExecutor(
            1, 4, 30L, TimeUnit.SECONDS, new SynchronousQueue<Runnable>(),
            new ThreadFactory() {
                @Override
                public Thread newThread(final Runnable r) {
                    Thread t = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            try { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Throwable ignored) {}
                            r.run();
                        }
                    }, "C17NiaIpc-" + WORKER_SEQ.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                }
            });
    private static final Object CLIENT_LOCK = new Object();
    private static volatile ContentProviderClient cachedClient;

    private static volatile boolean installed = false;
    private static volatile Context appContext;
    private static volatile NiagaraLaunchSymbols.Refs refs;
    private static volatile Field cachedArg0CtxField;
    private static volatile boolean logsCached = false;
    private static volatile long logsCheckedAtMs = Long.MIN_VALUE;
    private static final List<XC_MethodHook.Unhook> SCRIM_UNHOOKS = new ArrayList<>();
    private static final AtomicBoolean scrimGuardInstalled = new AtomicBoolean(false);
    private static final AtomicBoolean scrimSuppressedLogged = new AtomicBoolean(false);
    private static final AtomicBoolean scrimErrorLogged = new AtomicBoolean(false);
    private static volatile int scrimTopResId = 0;

    private NiagaraLaunchBridgeHook() {}

    static void install(Application app, ClassLoader loader) {
        if (installed || app == null) return;
        appContext = app.getApplicationContext() != null ? app.getApplicationContext() : app;
        long vc;
        String vn;
        try {
            PackageInfo pi = appContext.getPackageManager().getPackageInfo(LaunchBridgePolicy.NIAGARA_PKG, 0);
            vc = pi.getLongVersionCode();
            vn = String.valueOf(pi.versionName);
        } catch (Throwable err) {
            HookInstall.inactive("unreadable bitpit.launcher PackageInfo: " + err);
            return;
        }
        StringBuilder sb = new StringBuilder();
        final NiagaraLaunchSymbols.Refs resolved = NiagaraLaunchSymbols.resolve(vc, loader, sb);
        if (resolved == null) {
            Log.i(LOG_TAG, "NIA_BRIDGE_INACTIVE versionCode=" + vc + " versionName=" + vn
                    + " reason=" + sb);
            HookInstall.inactive(sb.toString());
            return;
        }
        refs = resolved;
        IPC_POOL.prestartCoreThread();
        HookInstall.track(XposedBridge.hookMethod(resolved.launchMethod, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    handleLaunchBefore(param, resolved);
                } catch (Throwable error) {
                    HookInstall.noteRuntimeError(GROUP_ID, runtimeFailed, error);
                }
            }
        }));
        installed = true;
        Log.i(LOG_TAG, "NIA_BRIDGE_INSTALLED versionCode=" + vc + " versionName=" + vn
                + " exact=" + resolved.exactVersion
                + " target=" + resolved.table.appItemClass + "." + resolved.launchMethod.getName()
                + " launcherGroupsInstalled=0");
        installTopScrimGuard(appContext);
    }

    /**
     * Suppresses {@code bitpit.launcher:id/scrim_view_top} (alpha=0f, INVISIBLE) strictly inside
     * {@code bitpit.launcher} using dynamic resource lookup so cross-version updates stay safe.
     * Failures are isolated and never affect {@code n_launch_bridge}.
     */
    private static void installTopScrimGuard(Context ctx) {
        if (ctx == null || !LaunchBridgePolicy.HIDE_NIAGARA_TOP_SCRIM_ENABLED) return;
        final String pkg = ctx.getPackageName();
        final int resId;
        try {
            resId = ctx.getResources().getIdentifier(
                    LaunchBridgePolicy.NIAGARA_TOP_SCRIM_RES_NAME,
                    LaunchBridgePolicy.NIAGARA_TOP_SCRIM_RES_TYPE,
                    LaunchBridgePolicy.NIAGARA_PKG);
        } catch (Throwable err) {
            Log.w(LOG_TAG, "NIA_TOP_SCRIM_GUARD_SKIP reason=res_lookup_error err=" + err);
            return;
        }
        if (!LaunchBridgePolicy.shouldSuppressNiagaraTopScrim(pkg, resId)) {
            Log.i(LOG_TAG, "NIA_TOP_SCRIM_GUARD_SKIP pkg=" + pkg + " resId=0x" + Integer.toHexString(resId));
            return;
        }
        if (!scrimGuardInstalled.compareAndSet(false, true)) return;
        scrimTopResId = resId;
        try {
            Method onResume = Activity.class.getDeclaredMethod("onResume");
            Method setAlpha = View.class.getDeclaredMethod("setAlpha", float.class);
            Method setVisibility = View.class.getDeclaredMethod("setVisibility", int.class);
            XC_MethodHook.Unhook u1 = XposedBridge.hookMethod(onResume, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!(param.thisObject instanceof Activity)) return;
                        Activity act = (Activity) param.thisObject;
                        if (!NIAGARA_HOME_ACTIVITY.equals(act.getClass().getName())) return;
                        View scrim = act.findViewById(resId);
                        if (scrim != null) suppressTopScrimView(scrim);
                    } catch (Throwable err) {
                        logScrimErrorOnce(err);
                    }
                }
            });
            XC_MethodHook.Unhook u2 = XposedBridge.hookMethod(setAlpha, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.thisObject instanceof View
                                && param.args != null && param.args.length > 0
                                && LaunchBridgePolicy.shouldSuppressNiagaraTopScrimView(
                                        pkg, resId, ((View) param.thisObject).getId())) {
                            param.args[0] = 0f;
                        }
                    } catch (Throwable err) {
                        logScrimErrorOnce(err);
                    }
                }
            });
            XC_MethodHook.Unhook u3 = XposedBridge.hookMethod(setVisibility, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.thisObject instanceof View
                                && param.args != null && param.args.length > 0
                                && LaunchBridgePolicy.shouldSuppressNiagaraTopScrimView(
                                        pkg, resId, ((View) param.thisObject).getId())) {
                            param.args[0] = View.INVISIBLE;
                        }
                    } catch (Throwable err) {
                        logScrimErrorOnce(err);
                    }
                }
            });
            synchronized (SCRIM_UNHOOKS) {
                if (u1 != null) SCRIM_UNHOOKS.add(u1);
                if (u2 != null) SCRIM_UNHOOKS.add(u2);
                if (u3 != null) SCRIM_UNHOOKS.add(u3);
            }
            Log.i(LOG_TAG, "NIA_TOP_SCRIM_GUARD_INSTALLED id=0x" + Integer.toHexString(resId)
                    + " hooks=" + SCRIM_UNHOOKS.size());
        } catch (Throwable err) {
            Log.w(LOG_TAG, "NIA_TOP_SCRIM_GUARD_SKIP reason=hook_error err=" + err);
        }
    }

    private static void suppressTopScrimView(View scrim) {
        if (scrim.getAlpha() != 0f) {
            scrim.setAlpha(0f);
        }
        if (scrim.getVisibility() != View.INVISIBLE) {
            scrim.setVisibility(View.INVISIBLE);
        }
        if (scrimSuppressedLogged.compareAndSet(false, true)) {
            Log.i(LOG_TAG, "NIA_TOP_SCRIM_SUPPRESSED id=0x"
                    + Integer.toHexString(scrimTopResId) + " alpha=0.0 vis=INVISIBLE");
        }
    }

    private static void logScrimErrorOnce(Throwable err) {
        if (scrimErrorLogged.compareAndSet(false, true)) {
            Log.w(LOG_TAG, "NIA_TOP_SCRIM_GUARD_ERR " + err);
        }
    }

    private static void handleLaunchBefore(MethodHookParam param, NiagaraLaunchSymbols.Refs r) {
        if (runtimeFailed.get() || param == null || param.thisObject == null || param.args == null
                || param.args.length < 4) {
            return;
        }
        boolean isMain = Looper.myLooper() == Looper.getMainLooper();
        Object arg0 = param.args[0];
        View clickedView = (param.args[1] instanceof View) ? (View) param.args[1] : null;
        Bundle rawOpts = (param.args[3] instanceof Bundle) ? (Bundle) param.args[3] : null;

        Context launchCtx = resolveArg0Context(arg0, r);
        if (launchCtx == null) launchCtx = appContext;
        if (launchCtx == null || clickedView == null) return;

        // Retained name `isIntent` for log/contract compatibility; on bitpit.launcher 1.16.44(1651)
        // bytecode shows QgwtZzVovWNWr3OAZ7b means isPrimaryUser (true on PRIMARY ->
        // Context.startActivity(Intent); false on WORK/PRIVATE_SPACE/clone ->
        // LauncherApps.startMainActivity, with non-0 users bypassed as secondary_user upstream).
        boolean isIntent;
        String targetPkg = null;
        String targetCls = null;
        String intentAction = null;
        int intentFlags = 0;
        UserHandle userHandle = null;
        Intent sanitizedIntent = null;
        try {
            isIntent = r.isIntentField.getBoolean(param.thisObject);
            if (isIntent) {
                Object lazy = r.intentLazyField.get(param.thisObject);
                Object intentObj = lazy != null ? r.lazyGetValueMethod.invoke(lazy) : null;
                if (!(intentObj instanceof Intent)) return;
                Intent orig = (Intent) intentObj;
                ComponentName cn = orig.getComponent();
                if (cn != null) {
                    targetPkg = cn.getPackageName();
                    targetCls = cn.getClassName();
                } else if (orig.getPackage() != null) {
                    targetPkg = orig.getPackage();
                }
                intentAction = orig.getAction();
                intentFlags = orig.getFlags();
                sanitizedIntent = new Intent(orig);
                sanitizedIntent.setSourceBounds(null);
            } else {
                Object keyObj = r.componentKeyField.get(param.thisObject);
                if (keyObj == null) return;
                ComponentName cn = (ComponentName) r.componentNameField.get(keyObj);
                if (cn == null) return;
                targetPkg = cn.getPackageName();
                targetCls = cn.getClassName();
                Object uh = r.userHandleField.get(keyObj);
                if (uh instanceof UserHandle) userHandle = (UserHandle) uh;
            }
        } catch (Throwable err) {
            if (logsEnabled(launchCtx)) {
                Log.w(LOG_TAG, "NIA_EXTRACT_ERR " + err);
            }
            return;
        }

        // Only handle primary user 0 for now; work-profile apps fall back cleanly to native.
        if (userHandle != null && !userHandle.equals(android.os.Process.myUserHandle())) {
            if (logsEnabled(launchCtx)) {
                Log.i(LOG_TAG, "NIA_FILTER_PASS_NATIVE pkg=" + targetPkg
                        + " isIntent=" + isIntent + " reason=secondary_user");
            }
            return;
        }

        boolean hasLaunchBounds = hasNonEmptyLaunchBounds(rawOpts);
        int windowingMode = extractWindowingMode(rawOpts);
        boolean specialOpts = hasSpecialOptions(rawOpts);

        long extractStartNs = SystemClock.elapsedRealtimeNanos();
        IconSnapshot snap = captureIcon(clickedView);
        long extractEndNs = SystemClock.elapsedRealtimeNanos();

        DisplayMetrics dm = launchCtx.getResources().getDisplayMetrics();
        boolean validRect = snap != null && LaunchBridgePolicy.isValidIconRect(
                snap.rect.left, snap.rect.top, snap.rect.right, snap.rect.bottom,
                dm.widthPixels, dm.heightPixels);

        LaunchBridgePolicy.FilterResult filter = LaunchBridgePolicy.evaluateLaunchFilter(
                isMain, isIntent, false, intentAction, intentFlags,
                targetPkg, targetCls, hasLaunchBounds, windowingMode, specialOpts, validRect);
        if (!filter.allowed) {
            if (logsEnabled(launchCtx)) {
                Log.i(LOG_TAG, "NIA_FILTER_PASS_NATIVE pkg=" + targetPkg
                        + " isIntent=" + isIntent + " reason=" + filter.reason);
            }
            return;
        }

        final long clickElapsedNs = SystemClock.elapsedRealtimeNanos();
        final Bundle req = new Bundle();
        req.putString("pkg", targetPkg);
        req.putString("cls", targetCls);
        req.putBoolean("isIntent", isIntent);
        req.putLong("clickElapsedNs", clickElapsedNs);
        req.putParcelable("iconRect", new RectF(snap.rect));
        req.putFloat("cornerR", snap.cornerR);
        req.putParcelable("iconBitmap", snap.bitmap);
        if (intentAction != null) req.putString("action", intentAction);
        req.putInt("flags", intentFlags);
        if (sanitizedIntent != null && needsFullIntentExtra(sanitizedIntent)) {
            req.putParcelable("intent", sanitizedIntent);
        }

        final Context resolverCtx = appContext != null ? appContext : launchCtx;
        final LaunchBridgePolicy.SingleShotGate gate = new LaunchBridgePolicy.SingleShotGate();
        Future<Bundle> future;
        try {
            future = IPC_POOL.submit(new Callable<Bundle>() {
                @Override
                public Bundle call() throws Exception {
                    return callGridControlFast(resolverCtx, req);
                }
            });
        } catch (RejectedExecutionException busy) {
            if (gate.tryAcquireLocal() && logsEnabled(launchCtx)) {
                Log.i(LOG_TAG, "NIA_FALLBACK_LOCAL pkg=" + targetPkg + " reason=" + LaunchBridgePolicy.STATUS_EXECUTOR_BUSY);
            }
            return;
        }

        boolean timedOut = false;
        boolean hadException = false;
        Bundle resp = null;
        long ipcStartNs = SystemClock.elapsedRealtimeNanos();
        try {
            resp = future.get(LaunchBridgePolicy.CLIENT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException te) {
            timedOut = true;
            future.cancel(true);
        } catch (Throwable ex) {
            hadException = true;
            future.cancel(true);
        }
        long ipcEndNs = SystemClock.elapsedRealtimeNanos();
        double extractMs = (extractEndNs - extractStartNs) / 1e6;
        double ipcMs = (ipcEndNs - ipcStartNs) / 1e6;

        String status = (resp != null) ? resp.getString("status", LaunchBridgePolicy.STATUS_REMOTE_ERROR)
                : (timedOut ? LaunchBridgePolicy.STATUS_TIMEOUT
                : (hadException ? LaunchBridgePolicy.STATUS_REMOTE_ERROR : LaunchBridgePolicy.STATUS_SERVICE_UNAVAILABLE));
        boolean ok = resp != null && resp.getBoolean("ok", false) && LaunchBridgePolicy.STATUS_OK.equals(status);

        if (ok && !timedOut && !hadException) {
            if (gate.tryAcquireRemote()) {
                param.setResult(null);
                if (logsEnabled(launchCtx)) {
                    Log.i(LOG_TAG, "NIA_DELEGATED pkg=" + targetPkg
                            + " isIntent=" + isIntent
                            + " rect=" + snap.rect.toShortString()
                            + " cornerR=" + String.format(java.util.Locale.US, "%.1f", snap.cornerR)
                            + " bmp=" + snap.bitmap.getWidth() + "x" + snap.bitmap.getHeight()
                            + " extractMs=" + String.format(java.util.Locale.US, "%.3f", extractMs)
                            + " ipcMs=" + String.format(java.util.Locale.US, "%.3f", ipcMs));
                }
            }
            return;
        }

        if (!LaunchBridgePolicy.shouldFallbackToLocal(status, timedOut, hadException)) {
            // e.g. duplicate_launch already accepted within 150ms: suppress duplicate local launch.
            if (gate.tryAcquireRemote()) {
                param.setResult(null);
                if (logsEnabled(launchCtx)) {
                    Log.i(LOG_TAG, "NIA_SUPPRESSED_DUP pkg=" + targetPkg
                            + " isIntent=" + isIntent + " status=" + status);
                }
            }
            return;
        }

        if (gate.tryAcquireLocal() && logsEnabled(launchCtx)) {
            Log.i(LOG_TAG, "NIA_FALLBACK_LOCAL pkg=" + targetPkg
                    + " isIntent=" + isIntent
                    + " reason=" + status
                    + " ipcMs=" + String.format(java.util.Locale.US, "%.3f", ipcMs));
        }
        // Leave param untouched so Niagara executes its original native start path.
    }

    private static Bundle callGridControlFast(Context ctx, Bundle req) throws Exception {
        ContentProviderClient client;
        synchronized (CLIENT_LOCK) {
            client = cachedClient;
            if (client == null) {
                client = ctx.getContentResolver().acquireUnstableContentProviderClient(
                        LaunchBridgePolicy.GRID_CONTROL_AUTHORITY);
                cachedClient = client;
            }
        }
        if (client == null) {
            return null;
        }
        try {
            return client.call(LaunchBridgePolicy.PRIVATE_IPC_METHOD, null, req);
        } catch (Exception ex) {
            synchronized (CLIENT_LOCK) {
                if (cachedClient == client) {
                    cachedClient = null;
                }
            }
            try { client.close(); } catch (Throwable ignored) {}
            throw ex;
        }
    }

    private static Context resolveArg0Context(Object arg0, NiagaraLaunchSymbols.Refs r) {
        if (arg0 == null) return null;
        try {
            Field f = cachedArg0CtxField;
            if (f == null || !f.getDeclaringClass().isInstance(arg0)) {
                f = NiagaraLaunchSymbols.resolveContextField(arg0, r);
                cachedArg0CtxField = f;
            }
            if (f != null) {
                Object v = f.get(arg0);
                if (v instanceof Context) return (Context) v;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean hasNonEmptyLaunchBounds(Bundle opts) {
        if (opts == null) return false;
        try {
            Object b = opts.getParcelable("android:activity.launchBounds");
            if (b instanceof Rect && !((Rect) b).isEmpty()) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static int extractWindowingMode(Bundle opts) {
        if (opts == null) return 0;
        try {
            return opts.getInt("android:activity.windowingMode", 0);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static boolean hasSpecialOptions(Bundle opts) {
        if (opts == null) return false;
        try {
            if (opts.getInt("android:activity.launchDisplayId", 0) > 0) return true;
            if (opts.containsKey("android:activity.pendingIntentBackgroundActivityStartMode")) return true;
            if (opts.getBoolean("android:activity.transientLaunch", false)) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static final class IconSnapshot {
        final RectF rect;
        final Bitmap bitmap;
        final float cornerR;

        IconSnapshot(RectF rect, Bitmap bitmap, float cornerR) {
            this.rect = rect;
            this.bitmap = bitmap;
            this.cornerR = cornerR;
        }
    }

    private static IconSnapshot captureIcon(View root) {
        if (root == null) return null;
        ImageView iconView = findBestIconImageView(root, 0);
        if (iconView == null) return null;
        int w = iconView.getWidth();
        int h = iconView.getHeight();
        if (w <= 0 || h <= 0) return null;

        int[] loc = new int[2];
        iconView.getLocationOnScreen(loc);
        float drawW = w * iconView.getScaleX();
        float drawH = h * iconView.getScaleY();
        RectF rect = new RectF(loc[0], loc[1], loc[0] + drawW, loc[1] + drawH);

        Drawable drawable = iconView.getDrawable();
        if (drawable == null) return null;
        int[] dst = LaunchBridgePolicy.computeIconScaleDim(w, h);
        if (dst[0] <= 0 || dst[1] <= 0) return null;

        Bitmap bmp = Bitmap.createBitmap(dst[0], dst[1], Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Rect savedBounds = drawable.copyBounds();
        drawable.setBounds(0, 0, dst[0], dst[1]);
        drawable.draw(canvas);
        drawable.setBounds(savedBounds);

        float cornerR = estimateCornerRadiusFromIcon(drawable, bmp, drawW, drawH);
        Bitmap wireBmp = toSharedIfSupported(bmp);
        return new IconSnapshot(rect, wireBmp, cornerR);
    }

    private static boolean needsFullIntentExtra(Intent intent) {
        if (intent.getData() != null || intent.getType() != null) return true;
        Bundle ex = intent.getExtras();
        return ex != null && !ex.isEmpty();
    }

    private static Bitmap toSharedIfSupported(Bitmap src) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                Bitmap shared = (Bitmap) Bitmap.class.getMethod("asShared").invoke(src);
                if (shared != null) return shared;
            }
        } catch (Throwable ignored) {
        }
        return src;
    }

    private static ImageView findBestIconImageView(View v, int depth) {
        if (v == null || depth > 5 || v.getVisibility() != View.VISIBLE) return null;
        if (v instanceof ImageView) {
            ImageView iv = (ImageView) v;
            int w = iv.getWidth();
            int h = iv.getHeight();
            if (iv.getDrawable() != null && w >= 64 && h >= 64 && w <= 360 && h <= 360) {
                float aspect = Math.max((float) w / h, (float) h / w);
                if (aspect <= 1.35f) return iv;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            ImageView best = null;
            int bestArea = 0;
            for (int i = 0; i < vg.getChildCount(); i++) {
                ImageView cand = findBestIconImageView(vg.getChildAt(i), depth + 1);
                if (cand != null) {
                    int area = cand.getWidth() * cand.getHeight();
                    if (area > bestArea) {
                        bestArea = area;
                        best = cand;
                    }
                }
            }
            return best;
        }
        return null;
    }

    private static float estimateCornerRadiusFromIcon(Drawable d, Bitmap bmp, float iconW, float iconH) {
        Drawable unwrapped = unwrapDrawable(d);
        boolean isAdaptive = unwrapped instanceof AdaptiveIconDrawable;
        if (isAdaptive) {
            return LaunchBridgePolicy.estimateIconCornerRadius(true, -1f, iconW, iconH, 0f, 0f);
        }
        int bw = bmp.getWidth();
        int bh = bmp.getHeight();
        if (bw < 16 || bh < 16) {
            return LaunchBridgePolicy.estimateIconCornerRadius(false, -1f, iconW, iconH, 0f, -1f);
        }
        // Sample border edge opacity (inset by 1px to skip anti-alias fringe).
        int samples = 0;
        int opaque = 0;
        int step = Math.max(1, Math.min(bw, bh) / 16);
        int midY = bh / 2;
        int midX = bw / 2;
        for (int x = bw / 4; x < (bw * 3) / 4; x += step) {
            samples += 2;
            if (Color.alpha(bmp.getPixel(x, 2)) > 200) opaque++;
            if (Color.alpha(bmp.getPixel(x, bh - 3)) > 200) opaque++;
        }
        for (int y = bh / 4; y < (bh * 3) / 4; y += step) {
            samples += 2;
            if (Color.alpha(bmp.getPixel(2, y)) > 200) opaque++;
            if (Color.alpha(bmp.getPixel(bw - 3, y)) > 200) opaque++;
        }
        if (Color.alpha(bmp.getPixel(midX, 2)) > 200) opaque++;
        if (Color.alpha(bmp.getPixel(midX, bh - 3)) > 200) opaque++;
        if (Color.alpha(bmp.getPixel(2, midY)) > 200) opaque++;
        if (Color.alpha(bmp.getPixel(bw - 3, midY)) > 200) opaque++;
        samples += 4;

        float edgeOpaqueRatio = samples > 0 ? (float) opaque / (float) samples : 0f;
        int diagLimit = Math.min(bw, bh) / 2;
        float diagDistPx = -1f;
        if (edgeOpaqueRatio >= LaunchBridgePolicy.MIN_EDGE_OPAQUE_RATIO) {
            for (int k = 0; k < diagLimit; k++) {
                if (Color.alpha(bmp.getPixel(k, k)) > 160) {
                    diagDistPx = (float) (k * Math.sqrt(2.0) * (iconW / bw));
                    break;
                }
            }
        }
        return LaunchBridgePolicy.estimateIconCornerRadius(
                false, -1f, iconW, iconH, edgeOpaqueRatio, diagDistPx);
    }

    private static Drawable unwrapDrawable(Drawable d) {
        Drawable cur = d;
        for (int i = 0; i < 4 && cur != null; i++) {
            if (cur instanceof InsetDrawable) {
                cur = ((InsetDrawable) cur).getDrawable();
            } else if (cur instanceof LayerDrawable && ((LayerDrawable) cur).getNumberOfLayers() == 1) {
                cur = ((LayerDrawable) cur).getDrawable(0);
            } else {
                break;
            }
        }
        return cur;
    }

    private static boolean logsEnabled(Context ctx) {
        long now = SystemClock.uptimeMillis();
        if (logsCheckedAtMs != Long.MIN_VALUE && now - logsCheckedAtMs >= 0L && now - logsCheckedAtMs < 2000L) {
            return logsCached;
        }
        logsCheckedAtMs = now;
        try {
            logsCached = Settings.Global.getInt(ctx.getContentResolver(), ModuleSettings.LOGS_GLOBAL_KEY, 0) != 0;
        } catch (Throwable ignored) {
            logsCached = false;
        }
        return logsCached;
    }
}
