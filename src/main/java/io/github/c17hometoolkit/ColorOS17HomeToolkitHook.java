package io.github.c17hometoolkit;

import android.animation.Animator;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.Application;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.graphics.PointF;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.Interpolator;

import io.github.libxposed.api.XposedModule;

import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;


/**
 * ColorOS 17 (OplusLauncher 17.5.5 / versionCode 170050005) third-party launcher fix:
 * 1) Inject & bind OEM MultiTriggerPanelView in RecentsActivity for floating-window / split-screen gestures.
 * 2) Restore fallback-home surface visibility (setShow) in FallbackSwipeHandler.setHomeScaleAndAlpha.
 * 3) Defensively exclude HOME target from closing-app RectTransformHelper animation.
 * 4) Preserve FallbackSwipeHandler across RecentsActivity configuration recreation.
 * 5) Fix three-button Home-to-Home simulated exit animation (+ optional skip button animation).
 * 6) Optional skip gesture Home completion animation (strictly guarded against active trigger-panel selection).
 */
public final class ColorOS17HomeToolkitHook extends XposedModule {
    private static final String TAG = "C17HomeToolkit: ";
    /** Bumped whenever the hook set changes; appears in every install log line. */
    private static final String API_TAG = "v1.9.0 ";
    /** Stock OplusLauncher package names across ColorOS builds. */
    private static final String[] TARGET_PACKAGES = {DefaultHomePolicy.STOCK, DefaultHomePolicy.STOCK_ALT};
    private static final String PANEL_TAG = "c17_injected_multi_trigger_panel";
    /** Launcher package of the process being hooked; a single desktop process at a time. */
    private static volatile String activePackage = TARGET_PACKAGES[0];
    /** versionCode of the hooked launcher, used to pick the obfuscation symbol table. */
    private static volatile long activeVersionCode = LauncherSymbols.V17_6_4;
    private static volatile String activeVersionName = "unknown";
    private static volatile boolean launcherAllSettled = false;
    private static final AtomicBoolean VERSION_LOGGED = new AtomicBoolean();
    private static RuntimeSymbolResolver.Resolution processSymbolResolution;

    private static final Object LAUNCHER_INSTALL_LOCK = new Object();
    private static final java.util.concurrent.atomic.AtomicInteger LAUNCHER_RETRY_PASSES =
            new java.util.concurrent.atomic.AtomicInteger();

    static boolean isTargetPackage(String name) {
        for (String target : TARGET_PACKAGES) {
            if (target.equals(name)) return true;
        }
        return false;
    }

    /** First stock launcher package actually installed on this device, or null. */
    static String resolveInstalledStockPackage(Context context) {
        for (String target : TARGET_PACKAGES) {
            try {
                context.getPackageManager().getPackageInfo(target, 0);
                return target;
            } catch (Throwable ignored) {
                // Not this build's launcher package; try the next one.
            }
        }
        return null;
    }

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        XposedBridge.init(this);
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        XposedBridge.init(this);
        SystemServerHook.install(param.getClassLoader());
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        XposedBridge.init(this);
        String packageName = param.getPackageName();
        if ("android".equals(packageName)) return;
        String processName = param.getApplicationInfo() != null ? param.getApplicationInfo().processName : null;
        if (LaunchBridgePolicy.NIAGARA_PKG.equals(packageName)) {
            if (!packageName.equals(processName)) return;
            final ClassLoader niagaraLoader = param.getClassLoader();
            final AtomicBoolean niagaraInstalled = new AtomicBoolean(false);
            XposedHelpers.findAndHookMethod(Application.class, "attach", Context.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam attachParam) {
                    if (!niagaraInstalled.compareAndSet(false, true)) return;
                    Application app = (Application) attachParam.thisObject;
                    HealthTracker.attachContext(app, "niagara");
                    HookInstall.runGroup(NiagaraLaunchBridgeHook.GROUP_ID,
                            NiagaraLaunchBridgeHook.GROUP_LABEL, 1,
                            () -> NiagaraLaunchBridgeHook.install(app, niagaraLoader));
                }
            });
            return;
        }
        if (!isTargetPackage(packageName) || !packageName.equals(processName)) {
            return;
        }
        activePackage = packageName;
        final ClassLoader loader = param.getClassLoader();
        int entryHooks = 0;

        /*
         * onPackageReady runs once AppComponentFactory has instantiated the classloader and before
         * Application instantiation; Application.attach, callApplicationOnCreate and the launcher's
         * own Application.onCreate triggers all remain valid entry points with this classloader.
         */
        XposedHelpers.findAndHookMethod(Application.class, "attach", Context.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                installLauncherHooks((Application) param.thisObject, loader);
            }
        });
        entryHooks++;
        try {
            Class<?> instrumentation = XposedHelpers.findClass("android.app.Instrumentation", loader);
            XposedHelpers.findAndHookMethod(instrumentation, "callApplicationOnCreate",
                    Application.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Object app = param.args[0];
                            if (app instanceof Application) {
                                installLauncherHooks((Application) app, loader);
                            }
                        }
                    });
            entryHooks++;
        } catch (Throwable error) {
            HookSettings.logError(TAG + "callApplicationOnCreate hook unavailable; relying on attach", error);
        }
        try {
            Class<?> launcherApplication = XposedHelpers.findClass(
                    "com.android.common.LauncherApplication", loader);
            XposedHelpers.findAndHookMethod(launcherApplication, "onCreate", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Object app = param.thisObject;
                    if (app instanceof Application) {
                        installLauncherHooks((Application) app, loader);
                    }
                }
            });
            entryHooks++;
        } catch (Throwable error) {
            HookSettings.logError(TAG + "launcher Application hook unavailable", error);
        }
        HealthTracker.attachContext(null, "launcher");
        String entryStatus = entryHooks >= 2 ? InstallStatusPolicy.INSTALLED
                : (entryHooks == 1 ? InstallStatusPolicy.DEGRADED : InstallStatusPolicy.FAILED);
        HealthTracker.recordGroup("l_entry_triggers", "桌面进程入口触发器", entryStatus,
                entryHooks, 1, "registered " + entryHooks + "/3 entry hooks", true);
    }

    /**
     * Installs launcher patches group by group. Each group is atomic and idempotent:
     * settled groups are skipped on subsequent entry triggers; unsettled groups (DEFERRED /
     * FAILED / ROLLED_BACK) are retried up to InstallStatusPolicy.MAX_GROUP_ATTEMPTS.
     */
    private static void installLauncherHooks(Application app, ClassLoader loader) {
        if (app == null) return;
        synchronized (LAUNCHER_INSTALL_LOCK) {
            if (launcherAllSettled) return;
            HookSettings.initialize(app);
            HealthTracker.attachContext(app, "launcher");
            if (!verifyLauncherVersion(app)) {
                HookSettings.logError(TAG + "launcher PackageInfo unreadable; scheduling retry");
                scheduleLauncherInstallRetry(app, loader);
                return;
            }
            RuntimeSymbolResolver.Resolution resolved = resolveSymbolsOnce(app, loader);
            final LauncherSymbols symbols = resolved.symbols;
            HealthTracker.configureLauncher(app, activeVersionCode, activeVersionName, symbols);
            if (LauncherSymbols.forVersion(activeVersionCode) == null) {
                HookSettings.log(TAG + "no exact symbol table for versionCode=" + activeVersionCode
                        + "; using prior-candidate table " + symbols.versionLabel
                        + " (unverified; per-group checks apply)");
            } else {
                HookSettings.log(TAG + "using exact launcher symbol table: " + symbols.versionLabel);
            }

            HookInstall.runGroup("l_recents_stack", "上滑卡片栈能力判定", 1,
                    () -> RecentsStackHook.install(app, loader, symbols));
            HookInstall.runGroup("l_layout_preset", "上滑面板布局预设", 3,
                    () -> RecentsLayoutPresetHook.install(app, loader, symbols));
            HookInstall.runGroup("l_panorama", "全景概览返回桌面保持", 2,
                    () -> PanoramaHomeHook.install(loader, symbols));
            HookInstall.runGroup("l_home_card", "上滑手势桌面卡片目标判定", 3,
                    () -> RecentsHomeCardHook.install(app, loader, symbols));
            HookInstall.runGroup("l_thumbnail", "浮窗最近任务缩略图适配", 2,
                    () -> RecentsThumbnailHook.install(app, loader, symbols, activeVersionCode));
            HookInstall.runGroup("l_task_scale", "任务窗口缩放比例修正", 4,
                    () -> RecentsTaskScaleHook.install(app, loader, symbols));
            HookInstall.runGroup("l_landscape_fix", "横屏手势闪烁与方向锁定修正", 4,
                    () -> installLandscapeFixHook(loader, symbols));
            HookInstall.runGroup("l_landscape_defer_home", "横屏浮窗/分屏回桌面延迟", 4,
                    () -> {
                        if (!symbols.hasDeferredHomeLaunch()) {
                            HookInstall.inactive("symbol table has no deferred-home launch methods");
                            return;
                        }
                        installLandscapeFloatingHomeDeferHook(loader, symbols);
                    });
            HookInstall.runGroup("l_autopip_float_home", "自动画中画切小窗补拉桌面", 1,
                    () -> installAutoPipFloatingHomeHook(loader, symbols));
            HookInstall.runGroup("l_trigger_panel", "触发器面板绑定与注入", 1,
                    () -> installTriggerPanelHook(loader, symbols));
            HookInstall.runGroup("l_surface", "回桌面底层 Surface 可见性", 3,
                    () -> installSurfaceHook(loader, symbols));
            HookInstall.runGroup("l_home_target", "回桌面动画排除 HOME 目标", 1,
                    () -> installHomeTargetHook(loader, symbols));
            HookInstall.runGroup("l_configuration", "横竖屏切换触发器保持", 1,
                    () -> installConfigurationHook(loader, symbols));
            HookInstall.runGroup("l_home_key", "按键返回桌面动画抑制", 1,
                    () -> installHomeKeyHook(loader, symbols));
            HookInstall.runGroup("l_gesture_anim", "手势回桌面动画补齐与防闪", 2,
                    () -> installGestureAnimationHook(loader, symbols));
            boolean gncBridgeInstalled = HookInstall.runGroup("l_gnc_finish_bridge", "GNC 回桌面弹簧重定向与收尾", 3,
                    () -> GestureDirectorBridge.install(app, loader, symbols, activeVersionCode));
            GestureDirectorBridge.setInstalled(gncBridgeInstalled);
            boolean gestureEnhanceInstalled = HookInstall.runGroup("l_gesture_director_enhance",
                    "iOS27 竖屏回桌弹簧与桌面呼吸增强", 4,
                    () -> GestureDirectorBridge.installEnhanced(app, loader, symbols, activeVersionCode));
            GestureDirectorBridge.setEnhancedGroupInstalled(gestureEnhanceInstalled);
            boolean fullTuningInstalled = HookInstall.runGroup("l_full_gesture_tuning",
                    "全面屏全手势协同与 Gate 2 优化", 1,
                    () -> FullGestureTuningHook.install(loader, symbols, activeVersionCode));
            FullGestureTuningHook.setInstalled(fullTuningInstalled);
            HookInstall.runGroup(PrivilegedLaunchRunner.GROUP_ID,
                    PrivilegedLaunchRunner.GROUP_LABEL, 1,
                    () -> PrivilegedLaunchRunner.install(app, loader, symbols, activeVersionCode));
            HookInstall.runGroup(InterruptHandoverAdapter.GROUP_ID,
                    InterruptHandoverAdapter.GROUP_LABEL, 1,
                    () -> InterruptHandoverAdapter.install(loader, symbols, activeVersionCode));
            HookInstall.runGroup(DualFlexibleSpreadHook.GROUP_ID,
                    DualFlexibleSpreadHook.GROUP_LABEL, 1,
                    () -> DualFlexibleSpreadHook.install(app, loader, symbols));

            if (!HealthTracker.hasUnsettledGroups()) {
                launcherAllSettled = true;
            } else {
                scheduleLauncherInstallRetry(app, loader);
            }
        }
    }

    private static RuntimeSymbolResolver.Resolution resolveSymbolsOnce(Application app, ClassLoader loader) {
        RuntimeSymbolResolver.Resolution cached = processSymbolResolution;
        if (cached != null) return cached;
        LauncherSymbols exactSymbols = LauncherSymbols.forVersion(activeVersionCode);
        LauncherSymbols initialSymbols = exactSymbols != null ? exactSymbols
                : LauncherSymbols.priorCandidateFor(activeVersionCode);
        RuntimeSymbolResolver.Resolution resolved = RuntimeSymbolResolver.resolve(
                initialSymbols, app, activeVersionCode, loader);
        processSymbolResolution = resolved;
        HealthTracker.recordSymbolShape(resolved.shapeSummary, resolved.failedCount,
                resolved.shapeMs, resolved.shapeFailedKeys);
        HealthTracker.recordSymbolResolution(resolved.sourceSummary, resolved.sourceCounts);
        HookSettings.log(TAG + "symbol resolve: " + resolved.sourceSummary
                + " | " + resolved.sourceCounts
                + (resolved.failedCount > 0 ? " failed=" + resolved.shapeFailedKeys : ""));
        return resolved;
    }

    private static void scheduleLauncherInstallRetry(final Application app, final ClassLoader loader) {
        if (LAUNCHER_RETRY_PASSES.getAndIncrement() >= 3) return;
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            if (HealthTracker.hasUnsettledGroups()) {
                HookSettings.log(TAG + "retrying unsettled launcher hook groups");
                installLauncherHooks(app, loader);
            }
        }, 2500L);
    }

    /**
     * Reports the launcher build. An unknown version no longer disables every hook: each hook validates
     * its own structure (field/method types) and disables only itself when the API moved, so a minor
     * OplusLauncher update keeps the patches whose symbols did not change.
     */
    static boolean verifyLauncherVersion(Context app) {
        String pkg = resolveInstalledStockPackage(app);
        if (pkg == null) pkg = activePackage;
        try {
            PackageInfo pi = app.getPackageManager().getPackageInfo(pkg, 0);
            long code = pi.getLongVersionCode();
            boolean known = LauncherSymbols.isKnownVersion(code);
            activeVersionCode = code;
            activeVersionName = String.valueOf(pi.versionName);
            if (VERSION_LOGGED.compareAndSet(false, true)) {
                HookSettings.log(TAG + "loaded in " + pkg + " versionName=" + pi.versionName
                        + " versionCode=" + code
                        + (known ? " (verified build)" : " (unverified build: explicit prior-candidate table + per-group defensive checks)"));
            }
            return true;
        } catch (Throwable error) {
            HookSettings.logError(TAG + "failed to read launcher PackageInfo", error);
            return false;
        }
    }

    /**
     * Hook 1: ColorOS 17 R8-obfuscated onActivityInit Predicate (g0.test, case 0).
     * In stock ColorOS 17, MultiTriggerPanelView is only inflated in Launcher (oplus_overview_panel.xml),
     * omitted from oplus_fallback_recents_activity.xml, and only bound inside `if (k instanceof Launcher)`.
     * We inflate OEM rapid_multi_trigger_panel_stub into RecentsActivity's RecentsDragLayer right before
     * FallbackRecentsView and bind c.a2 (triggerPanel), c.X1 (isSplitAndFloatTriggerPanel),
     * panel.setSwipeUpHandler(c), and io7.setSwipeUpHandler(WeakReference(c)).
     */
    private static void installTriggerPanelHook(ClassLoader loader, LauncherSymbols symbols) {
        try {
            if (!symbols.isComplete()) throw new IllegalStateException("launcher symbol table incomplete");
            Class<?> g0Class = XposedHelpers.findClass(symbols.predicateClass, loader);
            Class<?> swipeBase = XposedHelpers.findClass(symbols.swipeHandlerClass, loader);
            Class<?> absSwipe = swipeBase.getSuperclass();
            Class<?> recentsActivityClass = XposedHelpers.findClass("com.android.quickstep.RecentsActivity", loader);
            Class<?> multiTriggerClass = XposedHelpers.findClass(
                    "com.oplus.quickstep.rapidreaction.widget.MultiTriggerPanelView", loader);
            Class<?> triggerBaseClass = multiTriggerClass.getSuperclass(); // t97
            Class<?> fallbackRecentsViewClass = XposedHelpers.findClass(
                    "com.android.quickstep.fallback.FallbackRecentsView", loader);
            Class<?> io7Class = fallbackRecentsViewClass.getSuperclass(); // io7
            Class<?> insetLpClass = XposedHelpers.findClass(
                    "com.android.launcher3.InsettableFrameLayout$LayoutParams", loader);

            // R8 renaming is positional: an unknown launcher build can keep our expected shape while the
            // tokens now point at different classes. Compare the table's parent tokens with reality.
            if (!symbols.swipeBaseClass.equals(absSwipe.getName())) {
                throw new IllegalStateException("swipe base mismatch: table=" + symbols.swipeBaseClass
                        + " actual=" + absSwipe.getName());
            }
            if (!symbols.recentsViewBaseClass.equals(io7Class.getName())) {
                throw new IllegalStateException("recents view base mismatch: table=" + symbols.recentsViewBaseClass
                        + " actual=" + io7Class.getName());
            }

            Field g0CaseField = symbols.predicateCaseField == null ? null
                    : XposedHelpers.findField(g0Class, symbols.predicateCaseField);
            Field g0TargetField = XposedHelpers.findField(g0Class, symbols.predicateTargetField);
            Field activityInterfaceField = XposedHelpers.findField(absSwipe, symbols.swipeActivityInterfaceField);
            Field mActivityField = XposedHelpers.findField(absSwipe, symbols.swipeActivityField);
            Field triggerPanelField = XposedHelpers.findField(swipeBase, symbols.triggerPanelField);
            Field isMultiPanelField = XposedHelpers.findField(swipeBase, symbols.multiPanelFlagField);
            if ((g0CaseField != null && g0CaseField.getType() != int.class)
                    || triggerPanelField.getType() != triggerBaseClass
                    || isMultiPanelField.getType() != boolean.class) {
                throw new IllegalStateException("trigger panel field types mismatch");
            }
            // Instance fields, never static: a static hit means the token now names something else.
            if (Modifier.isStatic(triggerPanelField.getModifiers())
                    || Modifier.isStatic(isMultiPanelField.getModifiers())
                    || (g0CaseField != null && Modifier.isStatic(g0CaseField.getModifiers()))
                    || Modifier.isStatic(mActivityField.getModifiers())) {
                throw new IllegalStateException("trigger panel fields are unexpectedly static");
            }

            Method getCreatedActivity = XposedHelpers.findMethodExact(activityInterfaceField.getType(), "k");
            Method getDragLayer = XposedHelpers.findMethodExact(recentsActivityClass, "getDragLayer");
            Method getOverviewPanel = XposedHelpers.findMethodExact(recentsActivityClass, "getOverviewPanel");
            Method panelSetHandler = XposedHelpers.findMethodExact(triggerBaseClass, "setSwipeUpHandler", swipeBase);
            Method recentsSetHandler = XposedHelpers.findMethodExact(io7Class, "setSwipeUpHandler", WeakReference.class);
            Constructor<?> insetLpCtor = insetLpClass.getConstructor(int.class, int.class);
            Field ignoreInsetsField = XposedHelpers.findField(insetLpClass, "ignoreInsets");

            AtomicBoolean loggedInject = new AtomicBoolean();
            AtomicBoolean loggedBind = new AtomicBoolean();
            AtomicBoolean failed = new AtomicBoolean();

            Runnable[] noop = null; // unused
            HookInstall.track(XposedHelpers.findAndHookMethod(g0Class, "test", Object.class, new XC_MethodHook() {
                private void bindIfFallback(Object g0Obj, boolean fromAfter) {
                    if (failed.get()) return;
                    try {
                        if (g0CaseField != null && g0CaseField.getInt(g0Obj) != 0) return;
                        Object handler = g0TargetField.get(g0Obj);
                        if (!swipeBase.isInstance(handler)) return;

                        Object activityObj = fromAfter ? mActivityField.get(handler) : null;
                        if (activityObj == null) {
                            Object iface = activityInterfaceField.get(handler);
                            if (iface != null) {
                                activityObj = getCreatedActivity.invoke(iface);
                            }
                        }
                        if (!recentsActivityClass.isInstance(activityObj)) return;
                        Activity activity = (Activity) activityObj;

                        if (!HookSettings.enableTriggerPanel()) {
                            return;
                        }
                        if (triggerPanelField.get(handler) != null) {
                            return;
                        }
                        if (Looper.myLooper() != Looper.getMainLooper()) {
                            return;
                        }

                        View dragLayerView = (View) getDragLayer.invoke(activity);
                        View overviewPanel = (View) getOverviewPanel.invoke(activity);
                        if (!(dragLayerView instanceof ViewGroup)) return;
                        ViewGroup dragLayer = (ViewGroup) dragLayerView;

                        if (overviewPanel != null && io7Class.isInstance(overviewPanel)) {
                            recentsSetHandler.invoke(overviewPanel, new WeakReference<>(handler));
                        }

                        View panel = dragLayer.findViewWithTag(PANEL_TAG);
                        if (panel == null || !multiTriggerClass.isInstance(panel)) {
                            int layoutId = activity.getResources().getIdentifier(
                                    "rapid_multi_trigger_panel_stub", "layout", activePackage);
                            if (layoutId != 0) {
                                panel = LayoutInflater.from(activity).inflate(layoutId, dragLayer, false);
                            } else {
                                panel = (View) multiTriggerClass.getConstructor(Context.class).newInstance(activity);
                            }
                            if (!multiTriggerClass.isInstance(panel)) {
                                HookSettings.log(TAG + "inflated panel is not MultiTriggerPanelView: " + panel);
                                return;
                            }
                            ViewGroup.LayoutParams lp = (ViewGroup.LayoutParams) insetLpCtor.newInstance(
                                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                            ignoreInsetsField.setBoolean(lp, true);
                            panel.setTag(PANEL_TAG);
                            panel.setVisibility(View.INVISIBLE);
                            panel.setAlpha(0.0f);
                            int insertIndex = overviewPanel != null ? dragLayer.indexOfChild(overviewPanel) : -1;
                            if (insertIndex < 0) insertIndex = 0;
                            dragLayer.addView(panel, insertIndex, lp);
                            if (loggedInject.compareAndSet(false, true)) {
                                HookSettings.log(TAG + "injected OEM MultiTriggerPanelView into RecentsDragLayer at index="
                                        + insertIndex + " (layoutId=0x" + Integer.toHexString(layoutId) + ")");
                            }
                        }

                        triggerPanelField.set(handler, panel);
                        isMultiPanelField.setBoolean(handler, true);
                        panelSetHandler.invoke(panel, handler);
                        if (loggedBind.compareAndSet(false, true)) {
                            HookSettings.log(TAG + "bound MultiTriggerPanelView to FallbackSwipeHandler ("
                                    + (fromAfter ? "after" : "before") + ")");
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "trigger panel", error);
                    }
                }

                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    bindIfFallback(param.thisObject, false);
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    bindIfFallback(param.thisObject, true);
                }
            }));
            HookInstall.runGroup("l_trigger_focus", "触发器焦点窗口过滤", 3, () -> {
                if (!symbols.hasTriggerFocus()) {
                    HookInstall.inactive("symbol table reports trigger focus API absent");
                    return;
                }
                TriggerFocusHook.install(loader, multiTriggerClass, symbols);
            });
            HookSettings.log(TAG + API_TAG + "installed trigger panel hook (" + symbols.predicateClass
                    + ".test -> MultiTriggerPanelView)");
        } catch (Throwable error) {
            HookInstall.fail(error);
        }
    }

    /**
     * Hook 2: FallbackSwipeHandler (io3) setHomeScaleAndAlpha (K2) -> SurfaceProperties (wka) setShow (m).
     *
     * Showing the fallback home surface on every frame exposes the transparent third-party Home
     * window while ColorOS still keeps the wallpaper layer off-screen (its recents transition hides
     * WallpaperWindowToken and only re-enables it when the Home activity becomes visible to WMS).
     * With DEFER_HOME_SURFACE the extra show is limited to the settled state (alpha/scale == 1) and
     * re-issued once when the gesture finishes, so the surface is never left hidden.
     */
    private static void installSurfaceHook(ClassLoader loader, LauncherSymbols symbols) {
        try {
            Class<?> fallback = XposedHelpers.findClass(symbols.fallbackSwipeClass, loader);
            Class<?> swipeBase = XposedHelpers.findClass(symbols.swipeHandlerClass, loader);
            if (!swipeBase.isAssignableFrom(fallback)) {
                throw new IllegalStateException(symbols.fallbackSwipeClass + " superclass mismatch");
            }
            Class<?> properties = XposedHelpers.findClass(symbols.surfacePropertiesClass, loader);
            Class<?> target = XposedHelpers.findClass(symbols.remoteTargetClass, loader);
            Method show = XposedHelpers.findMethodExact(properties, symbols.surfaceShowMethod);
            Method transform = XposedHelpers.findMethodExact(fallback, symbols.homeTransformMethod,
                    properties, target, float.class, float.class);
            Method endRunningAnim = XposedHelpers.findMethodExact(swipeBase, symbols.endRunningAnimMethod, boolean.class);
            Method finishToHome = XposedHelpers.findMethodExact(swipeBase, symbols.finishToHomeMethod);

            Handler mainHandler = new Handler(Looper.getMainLooper());
            WeakHashMap<Object, Object> lastProperties = new WeakHashMap<>();
            WeakHashMap<Object, Runnable> pendingShow = new WeakHashMap<>();
            AtomicBoolean reported = new AtomicBoolean();
            AtomicBoolean failed = new AtomicBoolean();

            HookInstall.track(XposedBridge.hookMethod(transform, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable() || failed.get()) return;
                    try {
                        Object props = param.args[0];
                        GestureDirectorBridge.resetHomeScaleIfNeeded(param.thisObject, props, param.args);
                        if (GestureDirectorBridge.isGncSessionActiveFor(param.thisObject)) {
                            Runnable stale;
                            synchronized (pendingShow) {
                                stale = pendingShow.remove(param.thisObject);
                            }
                            if (stale != null) mainHandler.removeCallbacks(stale);
                            GestureDirectorBridge.noteHomeLeash(param.thisObject, props, show);
                            GestureDirectorBridge.onHomeL2After(param.thisObject, props, param.args);
                            show.invoke(props);
                            return;
                        }
                        if (!HookSettings.deferHomeSurfaceForDebug()) {
                            show.invoke(props);
                            return;
                        }
                        float scale = (Float) param.args[2];
                        float alpha = (Float) param.args[3];
                        synchronized (lastProperties) {
                            lastProperties.put(param.thisObject, props);
                        }
                        if (alpha >= 0.999f && scale >= 0.999f) {
                            show.invoke(props);
                            return;
                        }
                        // Still mid-gesture: keep the home leash hidden and arm a fallback so a
                        // missed completion callback can never leave the home surface invisible.
                        Object handler = param.thisObject;
                        synchronized (pendingShow) {
                            if (pendingShow.containsKey(handler)) return;
                            Runnable fallbackShow = () -> {
                                Object pending;
                                synchronized (pendingShow) {
                                    pendingShow.remove(handler);
                                }
                                synchronized (lastProperties) {
                                    pending = lastProperties.get(handler);
                                }
                                if (pending == null) return;
                                try {
                                    show.invoke(pending);
                                } catch (Throwable ignored) {
                                }
                            };
                            pendingShow.put(handler, fallbackShow);
                            mainHandler.postDelayed(fallbackShow, 900L);
                        }
                        if (reported.compareAndSet(false, true)) {
                            HookSettings.log(TAG + "deferring fallback home surface until gesture settles");
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "surface", error);
                    }
                }
            }));

            XC_MethodHook finishShow = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failed.get() || !HookSettings.deferHomeSurfaceForDebug()) return;
                    Object handler = param.thisObject;
                    Object props;
                    synchronized (lastProperties) {
                        props = lastProperties.get(handler);
                    }
                    if (props == null) return;
                    Runnable pending;
                    synchronized (pendingShow) {
                        pending = pendingShow.remove(handler);
                    }
                    if (pending != null) mainHandler.removeCallbacks(pending);
                    mainHandler.post(() -> {
                        try {
                            show.invoke(props);
                        } catch (Throwable error) {
                            reportFailure(failed, "surface", error);
                        }
                    });
                }
            };
            HookInstall.track(XposedBridge.hookMethod(endRunningAnim, finishShow));
            HookInstall.track(XposedBridge.hookMethod(finishToHome, finishShow));

            HookSettings.log(TAG + API_TAG + "installed surface hook ("
                    + symbols.fallbackSwipeClass + "." + symbols.homeTransformMethod + " -> "
                    + symbols.surfacePropertiesClass + "." + symbols.surfaceShowMethod + ", defer="
                    + HookSettings.deferHomeSurfaceForDebug() + ")");
        } catch (Throwable error) {
            HookInstall.fail(error);
        }
    }

    /**
     * Hook 3: Defensive exclusion of HOME target from RectTransformHelper isAppTarget.
     */
    private static void installHomeTargetHook(ClassLoader loader, LauncherSymbols symbols) {
        try {
            Class<?> helper = XposedHelpers.findClass(symbols.rectTransformHelperClass, loader);
            Class<?> target = XposedHelpers.findClass(symbols.remoteTargetClass, loader);
            Class<?> observer = XposedHelpers.findClass(symbols.homeObserverClass, loader);
            Method isOtherDesk = XposedHelpers.findMethodExact(observer, symbols.homeObserverIsOtherDeskMethod);
            Field animType = XposedHelpers.findField(helper, symbols.rectTransformAnimTypeField);
            Field activityType = XposedHelpers.findField(target, symbols.remoteTargetActivityTypeField);
            if (activityType.getType() != int.class) {
                throw new IllegalStateException(symbols.remoteTargetClass + "." + symbols.remoteTargetActivityTypeField + " type mismatch");
            }
            Object swipeToHome = null;
            boolean useEnumRef = LauncherSymbols.isNonEmpty(symbols.swipeToHomeEnumClass)
                    && LauncherSymbols.isNonEmpty(symbols.swipeToHomeEnumField);
            if (useEnumRef) {
                Class<?> animTypeClass = XposedHelpers.findClass(symbols.swipeToHomeEnumClass, loader);
                if (animType.getType() != animTypeClass) {
                    throw new IllegalStateException(symbols.rectTransformHelperClass + "." + symbols.rectTransformAnimTypeField + " type mismatch");
                }
                swipeToHome = XposedHelpers.getStaticObjectField(animTypeClass, symbols.swipeToHomeEnumField);
                if (swipeToHome == null) throw new IllegalStateException("SWIPE_TO_HOME missing");
            }
            final Object expectedAnim = swipeToHome;
            AtomicBoolean reported = new AtomicBoolean();
            AtomicBoolean failed = new AtomicBoolean();
            HookInstall.track(XposedHelpers.findAndHookMethod(helper, symbols.rectTransformIsAppTargetMethod, int.class, target, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failed.get() || param.hasThrowable() || !Boolean.TRUE.equals(param.getResult())) return;
                    try {
                        boolean isSwipeToHome = useEnumRef
                                ? animType.get(param.thisObject) == expectedAnim
                                : "SWIPE_TO_HOME".equals(String.valueOf(animType.get(param.thisObject)));
                        if (activityType.getInt(param.args[1]) == 2
                                && isSwipeToHome
                                && Boolean.TRUE.equals(isOtherDesk.invoke(null))) {
                            param.setResult(false);
                            if (reported.compareAndSet(false, true)) {
                                HookSettings.log(TAG + "excluded underlying Home from closing-app animation");
                            }
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "home target", error);
                    }
                }
            }));
            HookSettings.log(TAG + API_TAG + "installed home target hook ("
                    + symbols.rectTransformHelperClass + "." + symbols.rectTransformIsAppTargetMethod + ")");
        } catch (Throwable error) {
            HookInstall.fail(error);
        }
    }

    /**
     * Hook 4: Preserve FallbackSwipeHandler across RecentsActivity configuration recreation.
     */
    private static void installConfigurationHook(ClassLoader loader, LauncherSymbols symbols) {
        try {
            Class<?> lifecycle = XposedHelpers.findClass("com.android.quickstep.AbsSwipeUpHandler$1", loader);
            Class<?> swipeBase = XposedHelpers.findClass(symbols.swipeHandlerClass, loader);
            Class<?> absSwipe = swipeBase.getSuperclass();
            Class<?> fallback = XposedHelpers.findClass(symbols.fallbackSwipeClass, loader);
            Class<?> states = XposedHelpers.findClass(symbols.stateCallbackClass, loader);

            Field owner = XposedHelpers.findField(lifecycle, symbols.lifecycleOwnerField); // this$0
            Field activityField = XposedHelpers.findField(absSwipe, symbols.swipeActivityField); // mActivity
            Field recentsField = XposedHelpers.findField(absSwipe, symbols.fallbackRecentsFieldOnSwipe); // mRecentsView
            Field stateField = XposedHelpers.findField(absSwipe, symbols.swipeStateCallbackField); // mStateCallback
            Field controllerField = XposedHelpers.findField(absSwipe, symbols.swipeRecentsControllerField); // mRecentsAnimationController
            Field initField = XposedHelpers.findField(absSwipe, symbols.swipeActivityInitField); // mActivityInitListener
            Field registered = XposedHelpers.findField(initField.getType(), "mIsRegistered");
            Field triggerPanelField = XposedHelpers.findField(swipeBase, symbols.triggerPanelField);
            Field uiStatesField = XposedHelpers.findField(absSwipe, symbols.swipeUiStatesField); // LAUNCHER_UI_STATES
            Field invalidatedField = XposedHelpers.findField(absSwipe, symbols.swipeInvalidatedField); // STATE_HANDLER_INVALIDATED
            Field rawStateField = XposedHelpers.findField(states, symbols.stateCallbackRawField); // mState
            Method setState = XposedHelpers.findMethodExact(states, symbols.stateCallbackSetMethod, int.class); // setStateOnUiThread
            Method resetListeners = XposedHelpers.findMethodExact(absSwipe, symbols.swipeResetListenersMethod); // resetLauncherListeners
            Method initStates = XposedHelpers.findMethodExact(absSwipe, symbols.swipeInitStatesMethod); // initStateCallbacks

            AtomicBoolean reported = new AtomicBoolean();
            AtomicBoolean failed = new AtomicBoolean();
            HookInstall.track(XposedHelpers.findAndHookMethod(lifecycle, "onActivityDestroyed", Activity.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (failed.get()) return;
                    Object handler = null, oldState = null, oldRecents = null, oldPanel = null;
                    Activity activity = (Activity) param.args[0];
                    boolean detached = false;
                    try {
                        if (!activity.isChangingConfigurations()) return;
                        handler = owner.get(param.thisObject);
                        if (!fallback.isInstance(handler) || activityField.get(handler) != activity
                                || controllerField.get(handler) != null) return;
                        Object init = initField.get(handler);
                        if (init == null || !registered.getBoolean(init)) return;
                        oldState = stateField.get(handler);
                        int state = rawStateField.getInt(oldState);
                        int uiStates = uiStatesField.getInt(null);
                        int invalidated = invalidatedField.getInt(null);
                        if ((state & invalidated) != 0) return;

                        oldRecents = recentsField.get(handler);
                        oldPanel = triggerPanelField.get(handler);
                        resetListeners.invoke(handler);
                        detached = true;
                        activityField.set(handler, null);
                        recentsField.set(handler, null);
                        triggerPanelField.set(handler, null);
                        initStates.invoke(handler);
                        setState.invoke(stateField.get(handler), state & ~uiStates);
                        activity.unregisterActivityLifecycleCallbacks(
                                (Application.ActivityLifecycleCallbacks) param.thisObject);
                        param.setResult(null);
                        if (reported.compareAndSet(false, true)) {
                            HookSettings.log(TAG + "preserved fallback gesture across configuration recreation");
                        }
                    } catch (Throwable error) {
                        if (detached && handler != null) {
                            try {
                                activityField.set(handler, activity);
                                recentsField.set(handler, oldRecents);
                                stateField.set(handler, oldState);
                                triggerPanelField.set(handler, oldPanel);
                            } catch (Throwable ignored) {
                            }
                        }
                        reportFailure(failed, "configuration", error);
                    }
                }
            }));
            HookSettings.log(TAG + API_TAG + "installed configuration hook (AbsSwipeUpHandler$1.onActivityDestroyed)");
        } catch (Throwable error) {
            HookInstall.fail(error);
        }
    }

    /**
     * Hook 5: OplusBaseTouchInteractionService (q97) simulateUpSlide (H).
     */
    private static void installHomeKeyHook(ClassLoader loader, LauncherSymbols symbols) {
        try {
            Class<?> tisClass = XposedHelpers.findClass("com.android.quickstep.TouchInteractionService", loader);
            Class<?> service = tisClass.getSuperclass();
            Class<?> observerClass = XposedHelpers.findClass(symbols.homeObserverClass, loader);
            Class<?> deviceClass = XposedHelpers.findClass(symbols.deviceStateClass, loader);
            Class<?> animMgrClass = XposedHelpers.findClass(symbols.taskAnimManagerClass, loader);
            Class<?> amwClass = XposedHelpers.findClass(symbols.amwClass, loader);

            Field observerField = XposedHelpers.findField(service, symbols.tisObserverField);
            Field sameField = XposedHelpers.findField(observerClass, symbols.homeObserverSameField); // mIsHomeAndOverviewSame
            Field homeIntentField = XposedHelpers.findField(observerClass, symbols.homeObserverIntentField); // mHomeIntent
            Method getDeviceState = XposedHelpers.findMethodExact(service, symbols.tisGetDeviceStateMethod);
            Method isButtonNavMode = XposedHelpers.findMethodExact(deviceClass, symbols.deviceIsButtonNavMethod); // -> boolean
            Method getTaskAnimMgr = XposedHelpers.findMethodExact(service, symbols.tisGetTaskAnimMgrMethod);
            Method isRecentsRunning = XposedHelpers.findMethodExact(animMgrClass, symbols.taskAnimRunningMethod); // -> boolean
            Field amwInstanceField = XposedHelpers.findField(amwClass, symbols.amwInstanceField);
            Method getRunningTask = XposedHelpers.findMethodExact(amwClass, symbols.amwGetRunningTaskMethod, boolean.class);

            AtomicBoolean reported = new AtomicBoolean();
            AtomicBoolean failed = new AtomicBoolean();
            HookInstall.track(XposedHelpers.findAndHookMethod(service, symbols.tisSimulateUpSlideMethod, boolean.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!Boolean.TRUE.equals(param.args[0])) return;
                    try {
                        Context context = (Context) param.thisObject;
                        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
                        if (keyguard == null || keyguard.isKeyguardLocked()) return;
                        Object observer = observerField.get(param.thisObject);
                        if (observer == null) return;
                        if (sameField.getBoolean(observer)) return;
                        Object device = getDeviceState.invoke(param.thisObject);
                        if (device == null || !Boolean.TRUE.equals(isButtonNavMode.invoke(device))) return;
                        Object animMgr = getTaskAnimMgr.invoke(param.thisObject);
                        if (animMgr != null && Boolean.TRUE.equals(isRecentsRunning.invoke(animMgr))) return;

                        Intent home = (Intent) homeIntentField.get(observer);
                        if (home == null) return;
                        ComponentName component = home.getComponent();
                        if (component == null || DefaultHomePolicy.isStock(component.getPackageName())) return;

                        Object amw = amwInstanceField.get(null);
                        ActivityManager.RunningTaskInfo task = amw != null
                                ? (ActivityManager.RunningTaskInfo) getRunningTask.invoke(amw, false)
                                : null;
                        boolean skipAnimation = HookSettings.skipButtons();
                        if (!skipAnimation && (task == null || !component.equals(task.topActivity))) return;

                        Intent intent = new Intent(home);
                        if (skipAnimation) {
                            intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
                            context.startActivity(intent,
                                    ActivityOptions.makeCustomAnimation(context, 0, 0).toBundle());
                        } else {
                            context.startActivity(intent);
                        }
                        param.setResult(null);
                        if (reported.compareAndSet(false, true)) {
                            HookSettings.log(TAG + "dispatched Home without simulated exit animation");
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "home key", error);
                    }
                }
            }));
            HookSettings.log(TAG + API_TAG + "installed home key hook (" + service.getSimpleName() + ".simulateUpSlide)");
        } catch (Throwable error) {
            HookInstall.fail(error);
        }
    }

    /**
     * Hook 6: Optional skip gesture Home completion animation.
     * Strictly guarded so active trigger-panel selections (floating window / split screen / capsule)
     * are NEVER skipped.
     */
    private static void installGestureAnimationHook(ClassLoader loader, LauncherSymbols symbols) {
        try {
            Class<?> swipeBase = XposedHelpers.findClass(symbols.swipeHandlerClass, loader);
            Class<?> absSwipe = swipeBase.getSuperclass();
            Class<?> logicBase = absSwipe.getSuperclass();
            Class<?> fallback = XposedHelpers.findClass(symbols.fallbackSwipeClass, loader);
            Class<?> deviceClass = XposedHelpers.findClass(symbols.deviceStateClass, loader);
            Class<?> rotHelperClass = XposedHelpers.findClass(symbols.rotHelperClass, loader);
            Class<?> targetClass = XposedHelpers.findClass(symbols.remoteTargetClass, loader);
            Class<?> targetArrayClass = Array.newInstance(targetClass, 0).getClass();
            Class<?> endTarget = XposedHelpers.findClass(
                    "com.android.quickstep.GestureState$GestureEndTarget", loader);

            Method animate = XposedHelpers.findMethodExact(
                    swipeBase, symbols.swipeAnimateMethod,
                    float.class, float.class, long.class, Interpolator.class,
                    endTarget, PointF.class, boolean.class, boolean.class);
            Method finish = XposedHelpers.findMethodExact(swipeBase, symbols.endRunningAnimMethod, boolean.class); // endRunningWindowAnim
            Method handleTaskAppeared = XposedHelpers.findMethodExact(fallback, symbols.fallbackTaskAppearedMethod, targetArrayClass);
            Field deviceField = XposedHelpers.findField(logicBase, symbols.logicDeviceField);
            Method isFullyGestural = XposedHelpers.findMethodExact(deviceClass, symbols.deviceIsGesturalMethod); // isFullyGesturalNavMode
            Field rotHelperField = XposedHelpers.findField(deviceClass, symbols.deviceRotHelperField);
            Method getActiveRotation = XposedHelpers.findMethodExact(rotHelperClass, symbols.rotHelperActiveRotMethod); // int
            Field displayRotationField = XposedHelpers.findField(rotHelperClass, symbols.rotHelperDisplayRotField); // int
            Field isLandscapeField = LauncherSymbols.isNonEmpty(symbols.swipeIsLandscapeField)
                    ? XposedHelpers.findField(swipeBase, symbols.swipeIsLandscapeField) : null;
            Field pendingHomeFactoryField = XposedHelpers.findField(fallback, symbols.fallbackPendingHomeFactoryField);
            Field targetActivityTypeField = XposedHelpers.findField(targetClass, symbols.remoteTargetActivityTypeField); // int
            Field parallelField = XposedHelpers.findField(absSwipe, symbols.swipeParallelAnimField); // Animator mParallelRunningAnim
            Field triggerSelectedTypeField = XposedHelpers.findField(swipeBase, symbols.triggerSelectedTypeField); // int (0 = none)
            final Field isInSelectedField = (LauncherSymbols.isNonEmpty(symbols.selectedFlagClass)
                    && LauncherSymbols.isNonEmpty(symbols.selectedFlagField))
                    ? findStaticBooleanField(XposedHelpers.findClass(symbols.selectedFlagClass, loader), symbols.selectedFlagField)
                    : null;
            Class<?> factory = null;
            Field factoryOwner = null, factoryAlpha = null, factoryShift = null;
            Method updateValue = null;
            if (symbols.hasHomeFactoryOverride()) {
                factory = XposedHelpers.findClass(symbols.homeFactoryClass, loader);
                Class<?> animatedFloat = XposedHelpers.findClass(symbols.animatedFloatClass, loader);
                factoryOwner = XposedHelpers.findField(factory, symbols.homeFactoryOwnerField);
                factoryAlpha = XposedHelpers.findField(factory, symbols.homeFactoryAlphaField); // mHomeAlpha
                factoryShift = XposedHelpers.findField(factory, symbols.homeFactoryShiftField); // mVerticalShiftForScale
                updateValue = XposedHelpers.findMethodExact(animatedFloat, symbols.animatedFloatUpdateMethod, float.class);
            }

            Handler mainHandler = new Handler(Looper.getMainLooper());
            WeakHashMap<Object, Runnable> pendingLandscapeFinishes = new WeakHashMap<>();
            WeakHashMap<Object, Runnable> pendingLandscapeTimeouts = new WeakHashMap<>();

            AtomicBoolean failed = new AtomicBoolean();
            HookInstall.track(XposedBridge.hookMethod(animate, new XC_MethodHook() {
                private boolean isLandscapeSwipe(Object handler, Object device) {
                    try {
                        if (isLandscapeField != null && isLandscapeField.getBoolean(handler)) return true;
                        Object rotHelper = rotHelperField.get(device);
                        if (rotHelper != null) {
                            int activeRot = (Integer) getActiveRotation.invoke(rotHelper);
                            int dispRot = displayRotationField.getInt(rotHelper);
                            if (activeRot == 1 || activeRot == 3 || dispRot == 1 || dispRot == 3) {
                                return true;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return false;
                }

                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (failed.get() || !fallback.isInstance(param.thisObject)) return;
                    try {
                        int triggerType = triggerSelectedTypeField.getInt(param.thisObject);
                        boolean inSelected = isInSelectedField != null && isInSelectedField.getBoolean(null);
                        Object deviceForDispatch = deviceField.get(param.thisObject);
                        boolean gestural = deviceForDispatch != null
                                && Boolean.TRUE.equals(isFullyGestural.invoke(deviceForDispatch));
                        FullGestureTuningHook.onBeforeD0Dispatch(
                                param.thisObject, param.args, true, triggerType, inSelected, gestural);

                        if (!HookSettings.skipGestures() || !"HOME".equals(String.valueOf(param.args[4]))) return;
                        // NEVER skip when user selected floating window / split screen / capsule!
                        if (triggerType != 0 || inSelected) return;
                        if (!gestural) return;
                        boolean landscape = HookSettings.fixLandscape() && isLandscapeSwipe(param.thisObject, deviceForDispatch);
                        param.setObjectExtra("skipHome", true);
                        param.setObjectExtra("landscapeHome", landscape);
                        // In landscape, keep a brief hold (160ms) until Niagara's Home leash arrives in io3.y1,
                        // preventing a snap-back flicker to the landscape app before rotation completes.
                        boolean gncBridge = !landscape && GestureDirectorBridge.shouldBridge(
                                fallback.isInstance(param.thisObject), true, false,
                                triggerType, inSelected, true);
                        if (gncBridge) {
                            // Unpress D0: keep stock duration (250ms) and stock endRunningWindowAnim finish.
                            // GestureDirectorBridge retargets the running rect spring to Niagara's icon rect and sends
                            // finish_callback once; clearing skipHome keeps afterHookedMethod from finishing early.
                            param.setObjectExtra("skipHome", false);
                            param.setObjectExtra("gncBridgeHome", Boolean.TRUE);
                            GestureDirectorBridge.onBeforeD0(param.thisObject, (Long) param.args[2]);
                            return;
                        }
                        param.args[2] = landscape ? FullGestureTuningPolicy.LANDSCAPE_D0_DURATION_MS : 0L;
                        if (landscape) {
                            FullGestureTuningHook.maybeTuneLandscapeExitD0(
                                    param.args, true, true, triggerType, inSelected, true);
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "gesture animation", error);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(param.getObjectExtra("gncBridgeHome"))) {
                        GestureDirectorBridge.onAfterD0(param.thisObject, param.hasThrowable());
                        return;
                    }
                    if (param.hasThrowable() || !Boolean.TRUE.equals(param.getObjectExtra("skipHome"))) return;
                    try {
                        Object handler = param.thisObject;
                        boolean landscape = Boolean.TRUE.equals(param.getObjectExtra("landscapeHome"));
                        if (landscape && pendingHomeFactoryField.get(handler) != null) {
                            final AtomicBoolean finishOnceFlag = new AtomicBoolean(false);
                            final Runnable[] timeoutHolder = new Runnable[1];
                            final Runnable finishOnce = () -> {
                                if (!finishOnceFlag.compareAndSet(false, true)) return;
                                synchronized (pendingLandscapeFinishes) {
                                    pendingLandscapeFinishes.remove(handler);
                                    pendingLandscapeTimeouts.remove(handler);
                                }
                                if (timeoutHolder[0] != null) mainHandler.removeCallbacks(timeoutHolder[0]);
                                try {
                                    Animator parallel = (Animator) parallelField.get(handler);
                                    finish.invoke(handler, false);
                                    if (parallel != null && parallel.isStarted()) {
                                        parallel.end();
                                    }
                                    HookSettings.log(TAG + "completed landscape gesture Home animation");
                                } catch (Throwable error) {
                                    reportFailure(failed, "gesture animation", error);
                                }
                            };
                            timeoutHolder[0] = () -> {
                                if (finishOnceFlag.get()) return;
                                HookSettings.log(TAG + "completed landscape gesture Home animation (timeout)");
                                finishOnce.run();
                            };
                            synchronized (pendingLandscapeFinishes) {
                                pendingLandscapeFinishes.put(handler, finishOnce);
                                Runnable prevTimeout = pendingLandscapeTimeouts.put(handler, timeoutHolder[0]);
                                if (prevTimeout != null) mainHandler.removeCallbacks(prevTimeout);
                            }
                            mainHandler.postDelayed(timeoutHolder[0],
                                    FullGestureTuningPolicy.LANDSCAPE_EXIT_FALLBACK_TIMEOUT_MS);
                            return;
                        }
                        Animator parallel = (Animator) parallelField.get(handler);
                        finish.invoke(handler, false);
                        if (parallel != null && parallel.isStarted()) {
                            parallel.end();
                        }
                        HookSettings.log(TAG + "completed gesture Home animation immediately");
                    } catch (Throwable error) {
                        reportFailure(failed, "gesture animation", error);
                    }
                }
            }));

            HookInstall.track(XposedBridge.hookMethod(handleTaskAppeared, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failed.get() || param.hasThrowable()) return;
                    Object handler = param.thisObject;
                    Runnable pending;
                    synchronized (pendingLandscapeFinishes) {
                        pending = pendingLandscapeFinishes.get(handler);
                    }
                    if (pending == null) return;
                    try {
                        Object arr = param.args[0];
                        if (arr == null || Array.getLength(arr) == 0) return;
                        Object first = Array.get(arr, 0);
                        if (first == null || targetActivityTypeField.getInt(first) != 2) return;
                        synchronized (pendingLandscapeFinishes) {
                            pending = pendingLandscapeFinishes.remove(handler);
                        }
                        if (pending == null) return;
                        int triggerType = triggerSelectedTypeField.getInt(handler);
                        boolean inSelected = isInSelectedField != null && isInSelectedField.getBoolean(null);
                        FullGestureTuningHook.scheduleLandscapeVsyncFinish(
                                mainHandler, pending, first, triggerType, inSelected);
                        HookSettings.log(TAG + "scheduled landscape gesture Home finish after Home appeared");
                    } catch (Throwable error) {
                        reportFailure(failed, "gesture animation", error);
                    }
                }
            }));

            if (symbols.hasHomeFactoryOverride() && factory != null) {
                final Field ownerF = factoryOwner, alphaF = factoryAlpha, shiftF = factoryShift;
                final Method updateF = updateValue;
                HookInstall.track(XposedHelpers.findAndHookMethod(factory, symbols.homeFactoryUpdateMethod, float.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (failed.get() || !HookSettings.skipGestures()) return;
                        try {
                            Object handler = ownerF.get(param.thisObject);
                            if (handler == null) return;
                            if (triggerSelectedTypeField.getInt(handler) != 0) return;
                            if (isInSelectedField != null && isInSelectedField.getBoolean(null)) return;
                            Object device = deviceField.get(handler);
                            if (device == null || !Boolean.TRUE.equals(isFullyGestural.invoke(device))) return;
                            updateF.invoke(alphaF.get(param.thisObject), 1.0f);
                            updateF.invoke(shiftF.get(param.thisObject), 0.0f);
                            param.setResult(null);
                        } catch (Throwable error) {
                            reportFailure(failed, "gesture animation", error);
                        }
                    }
                }));
            }
            HookSettings.log(TAG + API_TAG + "installed gesture animation hook ("
                    + symbols.swipeAnimateMethod + " + " + symbols.fallbackTaskAppearedMethod
                    + (symbols.hasHomeFactoryOverride()
                            ? " + " + symbols.homeFactoryClass + "." + symbols.homeFactoryUpdateMethod : "") + ")");
        } catch (Throwable error) {
            HookInstall.fail(error);
        }
    }

    /**
     * Hook 7: Fix landscape-to-portrait gesture flicker, slow start (onConfigurationChanged),
     * and landscape MultiTriggerPanelView double-rotation offset on bar phones.
     *
     * Root cause in ColorOS 17 OplusLauncher 17.5.5:
     * - Stock Launcher uses SCREEN_ORIENTATION_NOSENSOR (5, always portrait) and mi5.a = true, so
     *   RecentsOrientedState (cn7) keeps mRecentsActivityRotation = 0 and virtually rotates OplusRecentsView
     *   and MultiTriggerPanelView inside a 1440x3168 portrait window via FixedRotationTransform.
     * - RecentsActivity instead sets SCREEN_ORIENTATION_LOCKED (14) in onResume() and un3.m.a = false,
     *   so swiping up from a landscape app rotates RecentsActivity to landscape (triggering onConfigurationChanged
     *   + reapplyUi + recreateControllers), breaks FixedRotation handoff to portrait Niagara, and causes
     *   MultiTriggerPanelView/SplitFloatParams (g6a) to double-rotate by 90/270 deg on an already-landscape canvas.
     * - Also io7.K2() (OplusRecentsView.reset) only resets MultiTriggerPanelView when s1 instanceof Launcher.
     */
    private static void installLandscapeFixHook(ClassLoader loader, LauncherSymbols symbols) {
        try {
            Class<?> recentsActivityClass = XposedHelpers.findClass("com.android.quickstep.RecentsActivity", loader);
            Class<?> recentsInterfaceClass = XposedHelpers.findClass(symbols.recentsActivityInterfaceClass, loader);
            Class<?> activityInterfaceClass = XposedHelpers.findClass(symbols.baseActivityInterfaceClass, loader);
            Class<?> orientedStateClass = XposedHelpers.findClass(symbols.orientedStateClass, loader);

            Field interfaceInstanceField = XposedHelpers.findField(
                    recentsInterfaceClass, symbols.recentsInterfaceInstanceField);
            Field virtualRotationField = XposedHelpers.findField(
                    activityInterfaceClass, symbols.virtualRotationField);
            if (virtualRotationField.getType() != boolean.class) {
                throw new IllegalStateException("landscape hook field type mismatch");
            }

            final Method isFoldOrTablet = symbols.hasFoldHelper()
                    ? XposedHelpers.findMethodExact(
                            XposedHelpers.findClass(symbols.foldHelperClass, loader), symbols.foldHelperCheckMethod)
                    : null;

            // Patch RecentsActivityInterface singleton immediately for future RecentsOrientedState / TaskViewSimulator.
            Object recentsInterface = interfaceInstanceField.get(null);
            boolean isLargeScreen = isFoldOrTablet != null && Boolean.TRUE.equals(isFoldOrTablet.invoke(null));
            if (recentsInterface != null && !isLargeScreen && HookSettings.fixLandscape()) {
                virtualRotationField.setBoolean(recentsInterface, true);
            }

            AtomicBoolean loggedOrientation = new AtomicBoolean();
            AtomicBoolean failed = new AtomicBoolean();

            HookInstall.track(XposedHelpers.findAndHookConstructor(
                    orientedStateClass, Context.class, activityInterfaceClass, boolean.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (failed.get() || !HookSettings.fixLandscape()) return;
                            if (!recentsInterfaceClass.isInstance(param.args[1])) return;
                            try {
                                if (isFoldOrTablet != null && Boolean.TRUE.equals(isFoldOrTablet.invoke(null))) return;
                                virtualRotationField.setBoolean(param.args[1], true);
                            } catch (Throwable error) {
                                reportFailure(failed, "landscape oriented-state", error);
                            }
                        }
                    }));

            HookInstall.track(XposedHelpers.findAndHookMethod(
                    recentsActivityClass, "onCreate", Bundle.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (failed.get() || !HookSettings.fixLandscape()) return;
                            try {
                                if (isFoldOrTablet != null && Boolean.TRUE.equals(isFoldOrTablet.invoke(null))) return;
                                ((Activity) param.thisObject).setRequestedOrientation(
                                        ActivityInfo.SCREEN_ORIENTATION_NOSENSOR);
                                if (loggedOrientation.compareAndSet(false, true)) {
                                    HookSettings.log(TAG + "locked RecentsActivity to portrait (NOSENSOR) + virtual rotation");
                                }
                            } catch (Throwable error) {
                                reportFailure(failed, "landscape onCreate", error);
                            }
                        }
                    }));

            HookInstall.track(XposedHelpers.findAndHookMethod(
                    Activity.class, "setRequestedOrientation", int.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (failed.get() || !recentsActivityClass.isInstance(param.thisObject)
                                    || !HookSettings.fixLandscape()) return;
                            try {
                                if (isFoldOrTablet != null && Boolean.TRUE.equals(isFoldOrTablet.invoke(null))) return;
                                int req = (Integer) param.args[0];
                                if (req == ActivityInfo.SCREEN_ORIENTATION_LOCKED
                                        || req == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) {
                                    param.args[0] = ActivityInfo.SCREEN_ORIENTATION_NOSENSOR;
                                }
                            } catch (Throwable error) {
                                reportFailure(failed, "landscape setRequestedOrientation", error);
                            }
                        }
                    }));

            if (symbols.hasPanelReset()) {
                Class<?> recentsViewBase = XposedHelpers.findClass(symbols.recentsViewBaseClass, loader);
                Class<?> recentsOwnerClass = XposedHelpers.findClass(symbols.recentsViewActivityOwnerClass, loader);
                Class<?> multiTriggerClass = XposedHelpers.findClass(
                        "com.oplus.quickstep.rapidreaction.widget.MultiTriggerPanelView", loader);
                Field recentsActivityField = XposedHelpers.findField(recentsOwnerClass, symbols.recentsViewActivityField);
                Method getDragLayer = XposedHelpers.findMethodExact(recentsActivityClass, "getDragLayer");
                Field panelAlreadyResetField = XposedHelpers.findField(multiTriggerClass, symbols.panelAlreadyResetField);
                Method panelResetMethod = XposedHelpers.findMethodExact(multiTriggerClass, symbols.panelResetMethod);
                if (panelAlreadyResetField.getType() != boolean.class) {
                    throw new IllegalStateException("panel reset field type mismatch");
                }
                AtomicBoolean loggedPanelReset = new AtomicBoolean();
                HookInstall.track(XposedHelpers.findAndHookMethod(recentsViewBase, symbols.recentsViewResetMethod, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (failed.get() || param.hasThrowable()) return;
                        try {
                            Object activity = recentsActivityField.get(param.thisObject);
                            if (!recentsActivityClass.isInstance(activity)) return;
                            View dragLayer = (View) getDragLayer.invoke(activity);
                            if (!(dragLayer instanceof ViewGroup)) return;
                            View panel = dragLayer.findViewWithTag(PANEL_TAG);
                            if (panel != null && multiTriggerClass.isInstance(panel)
                                    && !panelAlreadyResetField.getBoolean(panel)) {
                                panelResetMethod.invoke(panel);
                                if (loggedPanelReset.compareAndSet(false, true)) {
                                    HookSettings.log(TAG + "reset injected MultiTriggerPanelView on RecentsView.reset ("
                                            + symbols.recentsViewBaseClass + "." + symbols.recentsViewResetMethod + ")");
                                }
                            }
                        } catch (Throwable error) {
                            reportFailure(failed, "landscape panel reset", error);
                        }
                    }
                }));
            }

            HookSettings.log(TAG + API_TAG + "installed landscape fix hook ("
                    + symbols.recentsActivityInterfaceClass + "." + symbols.recentsInterfaceInstanceField + "."
                    + symbols.virtualRotationField + " + " + symbols.orientedStateClass
                    + " + RecentsActivity NOSENSOR"
                    + (symbols.hasPanelReset() ? " + " + symbols.recentsViewBaseClass + "." + symbols.recentsViewResetMethod + " reset" : "")
                    + ")");
        } catch (Throwable error) {
            HookInstall.fail(error);
        }
    }

    private static final class DeferredHomeLaunch {
        final Context context;
        final Intent homeIntent;
        final WeakReference<View> recentsViewRef;
        final int selectedType;

        DeferredHomeLaunch(Context context, Intent homeIntent, View recentsView, int selectedType) {
            this.context = context;
            this.homeIntent = homeIntent;
            this.recentsViewRef = new WeakReference<>(recentsView);
            this.selectedType = selectedType;
        }
    }

    /**
     * Hook 7b: Defer FallbackSwipeHandler.startHomeActivity when releasing a landscape swipe-up
     * into floating window or split screen.
     */
    private static void installLandscapeFloatingHomeDeferHook(ClassLoader loader, LauncherSymbols symbols) {
        try {
            Class<?> fallback = XposedHelpers.findClass(symbols.fallbackSwipeClass, loader);
            Class<?> swipeBase = XposedHelpers.findClass(symbols.swipeHandlerClass, loader);
            Class<?> absSwipe = swipeBase.getSuperclass();
            Class<?> logicBase = absSwipe.getSuperclass();
            Class<?> factoryClass = XposedHelpers.findClass(symbols.homeFactoryClass, loader);
            Class<?> targetClass = XposedHelpers.findClass(symbols.remoteTargetClass, loader);
            Class<?> deviceClass = XposedHelpers.findClass(symbols.deviceStateClass, loader);
            Class<?> rotHelperClass = XposedHelpers.findClass(symbols.rotHelperClass, loader);
            Class<?> gestureStateClass = XposedHelpers.findClass(symbols.gestureStateClass, loader);
            Class<?> zoomInfoClass = XposedHelpers.findClass(symbols.zoomInfoClass, loader);
            Class<?> animListenerClass = XposedHelpers.findClass(symbols.animListenerClass, loader);

            Field contextField = XposedHelpers.findField(logicBase, symbols.logicContextField); // Context
            Field deviceField = XposedHelpers.findField(logicBase, symbols.logicDeviceField);
            Field gestureStateField = XposedHelpers.findField(logicBase, symbols.logicGestureStateField);
            Field homeIntentField = XposedHelpers.findField(gestureStateClass, symbols.gestureStateHomeIntentField); // Intent
            Field recentsField = XposedHelpers.findField(absSwipe, symbols.fallbackRecentsFieldOnSwipe);
            Field isLandscapeField = LauncherSymbols.isNonEmpty(symbols.swipeIsLandscapeField)
                    ? XposedHelpers.findField(swipeBase, symbols.swipeIsLandscapeField) : null;
            Field triggerSelectedTypeField = XposedHelpers.findField(swipeBase, symbols.triggerSelectedTypeField); // int
            Field rotHelperField = XposedHelpers.findField(deviceClass, symbols.deviceRotHelperField);
            Method getActiveRotation = XposedHelpers.findMethodExact(rotHelperClass, symbols.rotHelperActiveRotMethod); // int
            Field displayRotationField = XposedHelpers.findField(rotHelperClass, symbols.rotHelperDisplayRotField); // int
            Field isInSelectedField = (LauncherSymbols.isNonEmpty(symbols.selectedFlagClass)
                    && LauncherSymbols.isNonEmpty(symbols.selectedFlagField))
                    ? findStaticBooleanField(XposedHelpers.findClass(symbols.selectedFlagClass, loader), symbols.selectedFlagField)
                    : null;
            Field animListenerHandlerField = XposedHelpers.findField(animListenerClass, symbols.animListenerHandlerField);

            if (contextField.getType() != Context.class
                    || homeIntentField.getType() != Intent.class
                    || (isLandscapeField != null && isLandscapeField.getType() != boolean.class)
                    || triggerSelectedTypeField.getType() != int.class) {
                throw new IllegalStateException("landscape deferred-home field type mismatch");
            }

            Method startHomeMethod = XposedHelpers.findMethodExact(fallback, symbols.fallbackStartHomeMethod, factoryClass, targetClass);
            Method finishZoomMethod = XposedHelpers.findMethodExact(swipeBase, symbols.swipeFinishZoomMethod, zoomInfoClass, Runnable.class);
            Method finishToHomeMethod = XposedHelpers.findMethodExact(swipeBase, symbols.finishToHomeMethod);
            Method onAnimCancelMethod = XposedHelpers.findMethodExact(animListenerClass, "onAnimationCancel", Animator.class);

            Handler mainHandler = new Handler(Looper.getMainLooper());
            WeakHashMap<Object, DeferredHomeLaunch> deferredHomeMap = new WeakHashMap<>();
            AtomicBoolean failed = new AtomicBoolean();

            HookInstall.track(XposedBridge.hookMethod(startHomeMethod, new XC_MethodHook() {
                private boolean isLandscapeSwipe(Object handler) {
                    try {
                        if (isLandscapeField != null && isLandscapeField.getBoolean(handler)) return true;
                        Object device = deviceField.get(handler);
                        Object rotHelper = device != null ? rotHelperField.get(device) : null;
                        if (rotHelper != null) {
                            int activeRot = (Integer) getActiveRotation.invoke(rotHelper);
                            int dispRot = displayRotationField.getInt(rotHelper);
                            if (activeRot == 1 || activeRot == 3 || dispRot == 1 || dispRot == 3) {
                                return true;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return false;
                }

                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (failed.get() || !HookSettings.fixLandscape()) return;
                    try {
                        Object handler = param.thisObject;
                        if (!isLandscapeSwipe(handler)) return;
                        int selectedType = triggerSelectedTypeField.getInt(handler);
                        boolean inSelected = isInSelectedField != null && isInSelectedField.getBoolean(null);
                        if (selectedType == 0 && !inSelected) return;

                        Context ctx = (Context) contextField.get(handler);
                        Object gestureState = gestureStateField.get(handler);
                        Intent homeIntent = gestureState != null ? (Intent) homeIntentField.get(gestureState) : null;
                        if (ctx == null || homeIntent == null) return;

                        Context appCtx = ctx.getApplicationContext();
                        View recentsView = (View) recentsField.get(handler);
                        DeferredHomeLaunch pending = new DeferredHomeLaunch(
                                appCtx != null ? appCtx : ctx,
                                new Intent(homeIntent),
                                recentsView,
                                selectedType);
                        synchronized (deferredHomeMap) {
                            deferredHomeMap.put(handler, pending);
                        }
                        param.setResult(null);
                        HookSettings.log(TAG + "deferred Home launch for landscape trigger animation (q2="
                                + selectedType + ", inSelected=" + inSelected + ")");
                        DualFlexibleSpreadHook.noteLandscapeTriggerDeferred();
                    } catch (Throwable error) {
                        reportFailure(failed, "landscape deferred-home L2", error);
                    }
                }
            }));

            HookInstall.track(XposedBridge.hookMethod(finishZoomMethod, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (failed.get()) return;
                    DeferredHomeLaunch pending;
                    synchronized (deferredHomeMap) {
                        pending = deferredHomeMap.remove(param.thisObject);
                    }
                    if (pending == null) return;
                    try {
                        Runnable original = (Runnable) param.args[1];
                        param.args[1] = (Runnable) () -> {
                            if (original != null) {
                                original.run();
                            }
                            dispatchDeferredHome(mainHandler, pending, 260L, "zoom-finish");
                        };
                    } catch (Throwable error) {
                        reportFailure(failed, "landscape deferred-home g1", error);
                        dispatchDeferredHome(mainHandler, pending, 0L, "zoom-finish-fallback");
                    }
                }
            }));

            HookInstall.track(XposedBridge.hookMethod(finishToHomeMethod, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failed.get()) return;
                    DeferredHomeLaunch pending;
                    synchronized (deferredHomeMap) {
                        pending = deferredHomeMap.remove(param.thisObject);
                    }
                    if (pending == null) return;
                    long delayMs = pending.selectedType == 3 ? 200L : 0L;
                    dispatchDeferredHome(mainHandler, pending, delayMs,
                            "transition-finish(q2=" + pending.selectedType + ")");
                }
            }));

            HookInstall.track(XposedBridge.hookMethod(onAnimCancelMethod, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failed.get()) return;
                    try {
                        Object handler = animListenerHandlerField.get(param.thisObject);
                        if (handler == null) return;
                        DeferredHomeLaunch cancelled;
                        synchronized (deferredHomeMap) {
                            cancelled = deferredHomeMap.remove(handler);
                        }
                        if (cancelled != null) {
                            View rv = cancelled.recentsViewRef.get();
                            if (rv != null && rv.getAlpha() == 0.0f) {
                                rv.setAlpha(1.0f);
                            }
                            HookSettings.log(TAG + "dropped deferred Home launch on animation cancel");
                            DualFlexibleSpreadHook.clearLandscapeTriggerDeferred();
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "landscape deferred-home cancel", error);
                    }
                }
            }));

            HookSettings.log(TAG + API_TAG + "installed landscape floating-window deferred-Home hook ("
                    + symbols.fallbackSwipeClass + "." + symbols.fallbackStartHomeMethod + " + "
                    + "c." + symbols.swipeFinishZoomMethod + " + "
                    + "c." + symbols.finishToHomeMethod + " + "
                    + symbols.animListenerClass + ".onAnimationCancel)");
        } catch (Throwable error) {
            HookInstall.fail(error);
        }
    }

    private static void dispatchDeferredHome(
            Handler mainHandler, DeferredHomeLaunch pending, long delayMs, String reason) {
        Runnable launchTask = () -> {
            try {
                Intent launch = new Intent(pending.homeIntent);
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                Bundle opts = ActivityOptions.makeCustomAnimation(pending.context, 0, 0).toBundle();
                pending.context.startActivity(launch, opts);
                HookSettings.log(TAG + "launched deferred Home after " + reason + " (delay=" + delayMs + "ms)");
            } catch (Throwable error) {
                HookSettings.log(TAG + "failed to launch deferred Home after " + reason);
                HookSettings.log(error);
            } finally {
                mainHandler.postDelayed(() -> {
                    View rv = pending.recentsViewRef.get();
                    if (rv != null && rv.getAlpha() == 0.0f) {
                        rv.setAlpha(1.0f);
                    }
                }, 150L);
            }
        };
        if (delayMs > 0L) {
            mainHandler.postDelayed(launchTask, delayMs);
        } else {
            mainHandler.post(launchTask);
        }
    }

    /**
     * Hook 7c: Force third-party Home launch in FallbackSwipeHandler.q when an auto-PiP app
     * (PictureInPictureParams.isAutoEnterEnabled() == true, e.g. playing YouTube video) enters
     * a floating window or split-screen trigger target.
     */
    private static void installAutoPipFloatingHomeHook(ClassLoader loader, LauncherSymbols symbols) {
        try {
            Class<?> fallback = XposedHelpers.findClass(symbols.fallbackSwipeClass, loader);
            Class<?> swipeBase = XposedHelpers.findClass(symbols.swipeHandlerClass, loader);
            Class<?> targetClass = XposedHelpers.findClass(symbols.remoteTargetClass, loader);
            Field triggerSelectedTypeField = XposedHelpers.findField(swipeBase, symbols.triggerSelectedTypeField);
            if (triggerSelectedTypeField.getType() != int.class || Modifier.isStatic(triggerSelectedTypeField.getModifiers())) {
                throw new IllegalStateException("autopip hook selectedType field mismatch");
            }
            Field isInSelectedField = (LauncherSymbols.isNonEmpty(symbols.selectedFlagClass)
                    && LauncherSymbols.isNonEmpty(symbols.selectedFlagField))
                    ? findStaticBooleanField(XposedHelpers.findClass(symbols.selectedFlagClass, loader), symbols.selectedFlagField)
                    : null;
            Method createHomeFactory;
            try {
                createHomeFactory = fallback.getDeclaredMethod(
                        "q", ArrayList.class, long.class, boolean.class, boolean.class, targetClass, int.class);
            } catch (NoSuchMethodException missing) {
                HookInstall.inactive("fallback createHomeAnimationFactory(q) unavailable");
                return;
            }
            Class<?> returnType = createHomeFactory.getReturnType();
            if (Modifier.isStatic(createHomeFactory.getModifiers()) || returnType == void.class || returnType.isPrimitive()) {
                HookInstall.inactive("fallback createHomeAnimationFactory(q) signature mismatch");
                return;
            }
            if (LauncherSymbols.isNonEmpty(symbols.homeFactoryClass)) {
                Class<?> factoryClass = XposedHelpers.findClass(symbols.homeFactoryClass, loader);
                if (!returnType.isAssignableFrom(factoryClass)) {
                    HookInstall.inactive("fallback createHomeAnimationFactory(q) return type mismatch");
                    return;
                }
            }
            createHomeFactory.setAccessible(true);
            AtomicBoolean failed = new AtomicBoolean();
            HookInstall.track(XposedBridge.hookMethod(createHomeFactory, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (failed.get() || !fallback.isInstance(param.thisObject)
                            || param.args == null || param.args.length < 4
                            || !Boolean.TRUE.equals(param.args[3])) {
                        return;
                    }
                    try {
                        int selectedType = triggerSelectedTypeField.getInt(param.thisObject);
                        boolean inSelected = isInSelectedField != null && isInSelectedField.getBoolean(null);
                        if (!AutoPipHomePolicy.shouldForceHomeLaunch(true, true, selectedType, inSelected)) {
                            return;
                        }
                        param.args[3] = Boolean.FALSE;
                        HookSettings.log(TAG + "forced Home launch for auto-PiP app entering trigger target (selectedType="
                                + selectedType + ", inSelected=" + inSelected + ")");
                    } catch (Throwable error) {
                        reportFailure(failed, "autopip float home", error);
                    }
                }
            }));
            HookSettings.log(TAG + API_TAG + "installed auto-PiP floating-window Home launch hook ("
                    + symbols.fallbackSwipeClass + ".q)");
        } catch (Throwable error) {
            HookInstall.fail(error);
        }
    }

    private static Field findStaticBooleanField(Class<?> cls, String name) {
        for (Field f : cls.getDeclaredFields()) {
            if (name.equals(f.getName()) && Modifier.isStatic(f.getModifiers()) && f.getType() == boolean.class) {
                f.setAccessible(true);
                return f;
            }
        }
        return null;
    }

    private static void reportFailure(AtomicBoolean failed, String hook, Throwable error) {
        HookInstall.noteRuntimeError(groupForHook(hook), failed, error);
    }

    private static String groupForHook(String hook) {
        if ("trigger panel".equals(hook)) return "l_trigger_panel";
        if ("surface".equals(hook)) return "l_surface";
        if ("home target".equals(hook)) return "l_home_target";
        if ("configuration".equals(hook)) return "l_configuration";
        if ("home key".equals(hook)) return "l_home_key";
        if ("gesture animation".equals(hook)) return "l_gesture_anim";
        if ("autopip float home".equals(hook)) return "l_autopip_float_home";
        if (hook != null && hook.startsWith("landscape deferred-home")) return "l_landscape_defer_home";
        if (hook != null && hook.startsWith("landscape")) return "l_landscape_fix";
        return "l_trigger_panel";
    }
}
