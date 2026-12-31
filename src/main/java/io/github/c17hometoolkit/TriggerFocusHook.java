package io.github.c17hometoolkit;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewTreeObserver;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * OplusLauncher 17.6.4 only: keep the recents background clean while the floating / split trigger
 * panel is active on FallbackRecentsView (third-party home).
 *
 * <p>On third-party Home, RecentsActivity stays in BACKGROUND_APP (FallbackRecentsView scaleX/Y
 * ≈ 1.538x) during the swipe-up gesture even while MultiTriggerPanelView is already visible
 * (alpha=1.0, selectedType == 0). Leaving adjacent OplusStackTaskView cards visible magnifies
 * them behind the dragged running-task leash and covers the left trigger button. Hide non-running
 * task views whenever TriggerFocusPolicy says so, and restore them as soon as the panel hides,
 * resets, or Recents transitions to DEFAULT/HOME.
 */
final class TriggerFocusHook {
    private static volatile SettlingCallback settlingCallback;

    private TriggerFocusHook() {}

    static void notifyRecentsSettling(Object handler) {
        SettlingCallback cb = settlingCallback;
        if (cb != null && handler != null) {
            cb.onSettling(handler, true);
        }
    }

    static void notifyGestureLeavingRecents(Object handler) {
        SettlingCallback cb = settlingCallback;
        if (cb != null && handler != null) {
            cb.onSettling(handler, false);
        }
    }

    private interface SettlingCallback {
        void onSettling(Object handler, boolean settling);
    }

    static void install(ClassLoader loader, Class<?> multiTriggerClass, LauncherSymbols symbols) {
        try {
            Class<?> listenerClass = XposedHelpers.findClass(symbols.triggerListenerClass, loader);
            Class<?> handlerClass = XposedHelpers.findClass(symbols.swipeHandlerClass, loader);
            Class<?> recentsViewBase = XposedHelpers.findClass(symbols.triggerFocusRecentsBaseClass, loader);
            Class<?> fallbackRecentsClass = XposedHelpers.findClass("com.android.quickstep.fallback.FallbackRecentsView", loader);
            Class<?> baseStateClass = XposedHelpers.findClass("com.android.launcher3.statemanager.BaseState", loader);
            Class<?> recentsStateClass = XposedHelpers.findClass(symbols.recentsStateClass, loader);
            Field handlerField = listenerClass.getDeclaredField(symbols.triggerListenerHandlerField);
            Field selectedTypeField = listenerClass.getDeclaredField(symbols.triggerListenerTypeField);
            Field selectedTypeOnHandler = XposedHelpers.findField(handlerClass, symbols.triggerSelectedTypeField);
            Field triggerPanelOnHandler = XposedHelpers.findField(handlerClass, symbols.triggerPanelField);
            Field recentsField = XposedHelpers.findField(handlerClass, symbols.fallbackRecentsFieldOnSwipe);
            Field panelHandlerRefField = multiTriggerClass.getDeclaredField("T");
            Object stateDefault = XposedHelpers.getStaticObjectField(recentsStateClass, symbols.recentsStateDefaultField);
            Object stateHome = XposedHelpers.getStaticObjectField(recentsStateClass, symbols.recentsStateHomeField);
            Method getAllTaskViews = recentsViewBase.getDeclaredMethod("getAllTaskViews");
            Method getRunningTaskView = recentsViewBase.getDeclaredMethod("getRunningTaskView");
            Method getCurrentPageTaskView = recentsViewBase.getDeclaredMethod("getCurrentPageTaskView");
            Method panelReset = multiTriggerClass.getDeclaredMethod(symbols.panelResetMethod);
            Method resetTriggerPanel = handlerClass.getDeclaredMethod(symbols.resetTriggerPanelMethod);
            Method setVisibilityMethod = multiTriggerClass.getDeclaredMethod("setVisibility", int.class);
            Method setAlphaMethod = multiTriggerClass.getDeclaredMethod("setAlpha", float.class);
            Method onTransitionStart = fallbackRecentsClass.getDeclaredMethod("onStateTransitionStart", baseStateClass);
            Method onTransitionComplete = fallbackRecentsClass.getDeclaredMethod("onStateTransitionComplete", baseStateClass);
            if (selectedTypeField.getType() != int.class
                    || selectedTypeOnHandler.getType() != int.class
                    || recentsField.getType() != recentsViewBase
                    || panelHandlerRefField.getType() != WeakReference.class) {
                throw new IllegalStateException("trigger focus field type mismatch");
            }
            handlerField.setAccessible(true);
            selectedTypeField.setAccessible(true);
            selectedTypeOnHandler.setAccessible(true);
            triggerPanelOnHandler.setAccessible(true);
            recentsField.setAccessible(true);
            panelHandlerRefField.setAccessible(true);
            getAllTaskViews.setAccessible(true);
            getRunningTaskView.setAccessible(true);
            getCurrentPageTaskView.setAccessible(true);
            panelReset.setAccessible(true);
            resetTriggerPanel.setAccessible(true);
            setVisibilityMethod.setAccessible(true);
            setAlphaMethod.setAccessible(true);
            onTransitionStart.setAccessible(true);
            onTransitionComplete.setAccessible(true);

            final WeakHashMap<Object, IdentityHashMap<View, Integer>> hidden = new WeakHashMap<>();
            final WeakHashMap<Object, Long> hiddenAtMs = new WeakHashMap<>();
            final WeakHashMap<Object, View> panelsByRecents = new WeakHashMap<>();
            final WeakHashMap<Object, Object> handlersByRecents = new WeakHashMap<>();
            final WeakHashMap<Object, Boolean> exitingStates = new WeakHashMap<>();
            final WeakHashMap<Object, Boolean> recentsSettling = new WeakHashMap<>();
            final WeakHashMap<Object, ViewTreeObserver.OnPreDrawListener> preDrawListeners = new WeakHashMap<>();
            final WeakHashMap<View, FadeState> fadingStates = new WeakHashMap<>();
            final ThreadLocal<Boolean> applyingFadeAlpha = new ThreadLocal<>();
            final AtomicBoolean failed = new AtomicBoolean();
            final AtomicBoolean loggedZoomHide = new AtomicBoolean();

            // Intercept OplusTaskView.setAlpha(float) while a card is fading back in so native
            // stacked scroll-curve alpha writes (e.g. index>=2 card updated mid-RECENTS settle)
            // scale smoothly by fade progress instead of snapping straight to ~0.93-1.0 in 1 frame.
            try {
                Class<?> oplusTaskViewClass = XposedHelpers.findClass("com.android.quickstep.views.a", loader);
                Method tvSetAlpha = oplusTaskViewClass.getDeclaredMethod("setAlpha", float.class);
                HookInstall.track(XposedBridge.hookMethod(tvSetAlpha, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        if (Boolean.TRUE.equals(applyingFadeAlpha.get())) return;
                        if (!(p.thisObject instanceof View) || p.args == null || p.args.length < 1) return;
                        if (!(p.args[0] instanceof Float)) return;
                        FadeState fs = fadingStates.get(p.thisObject);
                        if (fs == null) return;
                        float incoming = (Float) p.args[0];
                        if (!Float.isFinite(incoming)) return;
                        fs.targetAlpha = incoming;
                        p.args[0] = incoming * fs.progress;
                    }
                }));
            } catch (Throwable ignored) {}

            final RestoreAction restoreAction = (Object recents, boolean allowFade) ->
                    restore(recents, hidden, hiddenAtMs, preDrawListeners, fadingStates, applyingFadeAlpha, allowFade);
            final RestoreAllAction restoreAllAction = (boolean allowFade) ->
                    restoreAll(hidden, hiddenAtMs, preDrawListeners, fadingStates, applyingFadeAlpha, allowFade);

            final SuppressAction suppressNonRunning = (Object recents, boolean logIfZoomHide,
                                                       String reason, float scaleX, float panelAlpha,
                                                       int selectedType) -> {
                Object listObj = getAllTaskViews.invoke(recents);
                if (!(listObj instanceof List)) return;
                Object running = getRunningTaskView.invoke(recents);
                if (running == null) running = getCurrentPageTaskView.invoke(recents);
                if (running == null) return;
                IdentityHashMap<View, Integer> saved = hidden.get(recents);
                if (saved != null && running instanceof View) {
                    Integer prev = saved.remove((View) running);
                    if (prev != null) {
                        cancelFadeIfNeeded((View) running, fadingStates, applyingFadeAlpha);
                        try { ((View) running).setVisibility(prev); } catch (Throwable ignored) {}
                    }
                }
                boolean hidAny = false;
                boolean resuppressedAny = false;
                for (Object item : (List<?>) listObj) {
                    if (!(item instanceof View) || item == running) continue;
                    View v = (View) item;
                    if (saved != null && saved.containsKey(v)) {
                        if (TriggerFocusPolicy.shouldResuppressTrackedView(v.getVisibility(), View.INVISIBLE)) {
                            cancelFadeIfNeeded(v, fadingStates, applyingFadeAlpha);
                            v.setVisibility(View.INVISIBLE);
                            resuppressedAny = true;
                        }
                        continue;
                    }
                    if (saved == null) {
                        saved = new IdentityHashMap<>();
                        hidden.put(recents, saved);
                        hiddenAtMs.put(recents, SystemClock.uptimeMillis());
                    }
                    cancelFadeIfNeeded(v, fadingStates, applyingFadeAlpha);
                    saved.put(v, v.getVisibility());
                    v.setVisibility(View.INVISIBLE);
                    hidAny = true;
                }
                if (hidAny && logIfZoomHide && selectedType == 0 && loggedZoomHide.compareAndSet(false, true)) {
                    HookSettings.log("C17HomeToolkit: trigger focus hid non-running task views ("
                            + reason + ", scaleX=" + scaleX + ", alpha=" + panelAlpha + ")");
                }
                if (resuppressedAny && HookSettings.logsEnabled()) {
                    HookSettings.log("C17HomeToolkit: trigger focus re-suppressed reverted card (" + reason + ")");
                }
            };

            final PreDrawAttachAction ensurePreDraw = (Object recents) -> {
                if (!(recents instanceof View) || preDrawListeners.containsKey(recents)) return;
                final View rv = (View) recents;
                ViewTreeObserver vto = rv.getViewTreeObserver();
                if (vto == null || !vto.isAlive()) return;
                final ViewTreeObserver.OnPreDrawListener listener = () -> {
                    if (failed.get() || !hidden.containsKey(recents)) {
                        detachPreDraw(recents, preDrawListeners);
                        return true;
                    }
                    try {
                        float sx = rv.getScaleX();
                        float sy = rv.getScaleY();
                        if (Boolean.TRUE.equals(exitingStates.get(recents))) {
                            if (TriggerFocusPolicy.shouldRestoreImmediatelyOnStateChange(true, sx, sy)) {
                                restoreAction.run(recents, true);
                            }
                            return true;
                        }
                        View panel = panelsByRecents.get(recents);
                        boolean panelVisible = panel != null && panel.getVisibility() == View.VISIBLE;
                        float panelAlpha = panel != null ? panel.getAlpha() : 0.0f;
                        int type = 0;
                        Object handler = handlersByRecents.get(recents);
                        if (handler != null) {
                            try { type = selectedTypeOnHandler.getInt(handler); } catch (Throwable ignored) {}
                        }
                        boolean settling = Boolean.TRUE.equals(recentsSettling.get(recents));
                        if (!TriggerFocusPolicy.shouldHideOtherTaskViews(
                                true, type, panelVisible, panelAlpha, sx, sy, true, settling)) {
                            restoreAction.run(recents, true);
                            return true;
                        }
                        suppressNonRunning.run(recents, false, "preDraw", sx, panelAlpha, type);
                    } catch (Throwable e) {
                        HookInstall.noteRuntimeError("l_trigger_focus", failed, e);
                        detachPreDraw(recents, preDrawListeners);
                    }
                    return true;
                };
                preDrawListeners.put(recents, listener);
                vto.addOnPreDrawListener(listener);
            };

            final SyncAction sync = (Object recents, View panel, Object handler, int selectedType, String reason) -> {
                if (recents == null || !fallbackRecentsClass.isInstance(recents)) return;
                if (panel != null) panelsByRecents.put(recents, panel);
                if (handler != null) handlersByRecents.put(recents, handler);
                boolean panelVisible = panel != null && panel.getVisibility() == View.VISIBLE;
                float panelAlpha = panel != null ? panel.getAlpha() : 0.0f;
                if (!panelVisible || !TriggerFocusPolicy.isAlphaAbove(
                        panelAlpha, TriggerFocusPolicy.PANEL_KEEP_HIDDEN_ALPHA)) {
                    exitingStates.remove(recents);
                }
                float scaleX = recents instanceof View ? ((View) recents).getScaleX() : 1.0f;
                float scaleY = recents instanceof View ? ((View) recents).getScaleY() : 1.0f;
                if (selectedType == 0 && Boolean.TRUE.equals(exitingStates.get(recents))) {
                    if (TriggerFocusPolicy.shouldRestoreImmediatelyOnStateChange(true, scaleX, scaleY)) {
                        restoreAction.run(recents, true);
                    } else if (hidden.containsKey(recents)) {
                        suppressNonRunning.run(recents, false, reason + ".exitDefer", scaleX, panelAlpha, selectedType);
                        ensurePreDraw.run(recents);
                    }
                    return;
                }
                boolean currentlyHidden = hidden.containsKey(recents);
                boolean settling = Boolean.TRUE.equals(recentsSettling.get(recents));
                if (!TriggerFocusPolicy.shouldHideOtherTaskViews(
                        true, selectedType, panelVisible, panelAlpha, scaleX, scaleY,
                        currentlyHidden, settling)) {
                    restoreAction.run(recents, true);
                    return;
                }
                suppressNonRunning.run(recents, true, reason, scaleX, panelAlpha, selectedType);
                if (hidden.containsKey(recents)) {
                    ensurePreDraw.run(recents);
                }
            };

            final PanelSyncAction syncFromPanel = (View panel, String reason) -> {
                Object refObj = panelHandlerRefField.get(panel);
                if (!(refObj instanceof WeakReference)) return;
                Object handler = ((WeakReference<?>) refObj).get();
                if (handler == null) return;
                Object recents = recentsField.get(handler);
                if (recents == null || !fallbackRecentsClass.isInstance(recents)) return;
                int type = selectedTypeOnHandler.getInt(handler);
                sync.run(recents, panel, handler, type, reason);
            };

            settlingCallback = (Object handler, boolean settling) -> {
                if (failed.get()) return;
                try {
                    Object recents = recentsField.get(handler);
                    if (recents == null || !fallbackRecentsClass.isInstance(recents)) return;
                    handlersByRecents.put(recents, handler);
                    if (!settling) {
                        recentsSettling.remove(recents);
                        return;
                    }
                    recentsSettling.put(recents, Boolean.TRUE);
                    if (!hidden.containsKey(recents)) return;
                    float sx = recents instanceof View ? ((View) recents).getScaleX() : 1.0f;
                    float sy = recents instanceof View ? ((View) recents).getScaleY() : 1.0f;
                    int type = selectedTypeOnHandler.getInt(handler);
                    View panel = panelsByRecents.get(recents);
                    boolean panelVisible = panel != null && panel.getVisibility() == View.VISIBLE;
                    float panelAlpha = panel != null ? panel.getAlpha() : 0.0f;
                    if (!TriggerFocusPolicy.shouldHideOtherTaskViews(
                            true, type, panelVisible, panelAlpha, sx, sy, true, true)) {
                        restoreAction.run(recents, true);
                    } else {
                        ensurePreDraw.run(recents);
                    }
                } catch (Throwable e) {
                    HookInstall.noteRuntimeError("l_trigger_focus", failed, e);
                }
            };

            HookInstall.track(XposedBridge.hookMethod(listenerClass.getDeclaredMethod("onAnimationStart", android.animation.Animator.class),
                    new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            if (failed.get()) return;
                            try {
                                int type = selectedTypeField.getInt(p.thisObject);
                                Object handler = handlerField.get(p.thisObject);
                                if (handler == null) return;
                                Object recents = recentsField.get(handler);
                                if (recents == null || !fallbackRecentsClass.isInstance(recents)) return;
                                View panel = panelsByRecents.get(recents);
                                if (panel == null) {
                                    Object rawPanel = triggerPanelOnHandler.get(handler);
                                    if (rawPanel instanceof View) panel = (View) rawPanel;
                                }
                                sync.run(recents, panel, handler, type, "t97.onAnimationStart");
                            } catch (Throwable e) {
                                HookInstall.noteRuntimeError("l_trigger_focus", failed, e);
                            }
                        }
                    }));

            HookInstall.track(XposedBridge.hookMethod(setVisibilityMethod, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (failed.get()) return;
                    try {
                        if (p.thisObject instanceof View) {
                            syncFromPanel.run((View) p.thisObject, "panel.setVisibility");
                        }
                    } catch (Throwable e) {
                        HookInstall.noteRuntimeError("l_trigger_focus", failed, e);
                    }
                }
            }));

            HookInstall.track(XposedBridge.hookMethod(setAlphaMethod, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (failed.get()) return;
                    try {
                        if (p.thisObject instanceof View) {
                            syncFromPanel.run((View) p.thisObject, "panel.setAlpha");
                        }
                    } catch (Throwable e) {
                        HookInstall.noteRuntimeError("l_trigger_focus", failed, e);
                    }
                }
            }));

            HookInstall.track(XposedBridge.hookMethod(panelReset, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    exitingStates.clear();
                    recentsSettling.clear();
                    restoreAllAction.run(false);
                }
            }));
            HookInstall.track(XposedBridge.hookMethod(resetTriggerPanel, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    exitingStates.clear();
                    recentsSettling.clear();
                    restoreAllAction.run(false);
                }
            }));

            HookInstall.track(XposedBridge.hookMethod(onTransitionStart, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (failed.get()) return;
                    try {
                        Object toState = p.args != null && p.args.length > 0 ? p.args[0] : null;
                        boolean isOverviewOrHome = toState == stateDefault || toState == stateHome;
                        if (TriggerFocusPolicy.shouldRestoreOnStateChange(isOverviewOrHome)) {
                            exitingStates.put(p.thisObject, Boolean.TRUE);
                            recentsSettling.remove(p.thisObject);
                            float sx = p.thisObject instanceof View ? ((View) p.thisObject).getScaleX() : 1.0f;
                            float sy = p.thisObject instanceof View ? ((View) p.thisObject).getScaleY() : 1.0f;
                            if (TriggerFocusPolicy.shouldRestoreImmediatelyOnStateChange(true, sx, sy)) {
                                restoreAction.run(p.thisObject, true);
                            } else if (hidden.containsKey(p.thisObject)) {
                                ensurePreDraw.run(p.thisObject);
                            }
                        } else {
                            exitingStates.remove(p.thisObject);
                            recentsSettling.remove(p.thisObject);
                        }
                    } catch (Throwable e) {
                        HookInstall.noteRuntimeError("l_trigger_focus", failed, e);
                    }
                }
            }));

            HookInstall.track(XposedBridge.hookMethod(onTransitionComplete, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (failed.get()) return;
                    try {
                        exitingStates.remove(p.thisObject);
                        Object finalState = p.args != null && p.args.length > 0 ? p.args[0] : null;
                        boolean isOverviewOrHome = finalState == stateDefault || finalState == stateHome;
                        if (TriggerFocusPolicy.shouldRestoreOnStateChange(isOverviewOrHome)) {
                            recentsSettling.remove(p.thisObject);
                            restoreAction.run(p.thisObject, true);
                        } else {
                            View panel = panelsByRecents.get(p.thisObject);
                            if (panel != null) {
                                syncFromPanel.run(panel, "onStateTransitionComplete");
                            }
                        }
                    } catch (Throwable e) {
                        HookInstall.noteRuntimeError("l_trigger_focus", failed, e);
                    }
                }
            }));

            HookSettings.log("C17HomeToolkit: trigger focus hook installed (hysteretic hide, re-suppress, fade restore)");
        } catch (Throwable e) {
            HookInstall.fail(e);
        }
    }

    private interface SyncAction {
        void run(Object recents, View panel, Object handler, int selectedType, String reason) throws Throwable;
    }

    private interface SuppressAction {
        void run(Object recents, boolean logIfZoomHide, String reason,
                 float scaleX, float panelAlpha, int selectedType) throws Throwable;
    }

    private interface PreDrawAttachAction {
        void run(Object recents);
    }

    private interface RestoreAction {
        void run(Object recents, boolean allowFade);
    }

    private interface RestoreAllAction {
        void run(boolean allowFade);
    }

    private interface PanelSyncAction {
        void run(View panel, String reason) throws Throwable;
    }

    private static void detachPreDraw(Object recents,
                                      WeakHashMap<Object, ViewTreeObserver.OnPreDrawListener> preDrawListeners) {
        ViewTreeObserver.OnPreDrawListener listener = preDrawListeners.remove(recents);
        if (listener == null || !(recents instanceof View)) return;
        try {
            ViewTreeObserver vto = ((View) recents).getViewTreeObserver();
            if (vto != null && vto.isAlive()) {
                vto.removeOnPreDrawListener(listener);
            }
        } catch (Throwable ignored) {}
    }

    private static final class FadeState {
        float targetAlpha;
        float progress;
        ValueAnimator animator;

        FadeState(float targetAlpha) {
            this.targetAlpha = targetAlpha;
            this.progress = 0.0f;
        }
    }

    private static void setAlphaDirect(View v, float alpha, ThreadLocal<Boolean> applyingFadeAlpha) {
        Boolean prev = applyingFadeAlpha.get();
        applyingFadeAlpha.set(Boolean.TRUE);
        try {
            v.setAlpha(alpha);
        } catch (Throwable ignored) {
        } finally {
            applyingFadeAlpha.set(prev);
        }
    }

    private static void cancelFadeIfNeeded(View v,
                                           WeakHashMap<View, FadeState> fadingStates,
                                           ThreadLocal<Boolean> applyingFadeAlpha) {
        FadeState fs = fadingStates.remove(v);
        if (fs == null) return;
        if (fs.animator != null) {
            try { fs.animator.cancel(); } catch (Throwable ignored) {}
        }
        setAlphaDirect(v, fs.targetAlpha, applyingFadeAlpha);
    }

    private static void restore(Object recents,
                                WeakHashMap<Object, IdentityHashMap<View, Integer>> hidden,
                                WeakHashMap<Object, Long> hiddenAtMs,
                                WeakHashMap<Object, ViewTreeObserver.OnPreDrawListener> preDrawListeners,
                                WeakHashMap<View, FadeState> fadingStates,
                                ThreadLocal<Boolean> applyingFadeAlpha,
                                boolean allowFade) {
        detachPreDraw(recents, preDrawListeners);
        Long startMs = hiddenAtMs.remove(recents);
        IdentityHashMap<View, Integer> saved = hidden.remove(recents);
        if (saved == null) return;
        long hiddenDurationMs = startMs != null ? Math.max(0L, SystemClock.uptimeMillis() - startMs) : 0L;
        final java.util.ArrayList<Map.Entry<View, FadeState>> toFade = new java.util.ArrayList<>();
        for (Map.Entry<View, Integer> e : saved.entrySet()) {
            final View v = e.getKey();
            final int prevVis = e.getValue();
            try {
                float curAlpha = v.getAlpha();
                if (allowFade && TriggerFocusPolicy.shouldUseRestoreFade(hiddenDurationMs, prevVis, curAlpha)) {
                    cancelFadeIfNeeded(v, fadingStates, applyingFadeAlpha);
                    FadeState fs = new FadeState(curAlpha);
                    fadingStates.put(v, fs);
                    setAlphaDirect(v, 0.0f, applyingFadeAlpha);
                    v.setVisibility(prevVis);
                    toFade.add(new java.util.AbstractMap.SimpleEntry<>(v, fs));
                } else {
                    cancelFadeIfNeeded(v, fadingStates, applyingFadeAlpha);
                    v.setVisibility(prevVis);
                }
            } catch (Throwable ignored) {}
        }
        if (toFade.isEmpty()) return;
        final ValueAnimator anim = ValueAnimator.ofFloat(0.0f, 1.0f);
        anim.setDuration(TriggerFocusPolicy.RESTORE_FADE_DURATION_MS);
        for (Map.Entry<View, FadeState> entry : toFade) {
            entry.getValue().animator = anim;
        }
        anim.addUpdateListener(a -> {
            float p = (Float) a.getAnimatedValue();
            for (Map.Entry<View, FadeState> entry : toFade) {
                View v = entry.getKey();
                FadeState fs = entry.getValue();
                if (fadingStates.get(v) != fs) continue;
                fs.progress = p;
                setAlphaDirect(v, fs.targetAlpha * p, applyingFadeAlpha);
            }
        });
        anim.addListener(new AnimatorListenerAdapter() {
            private void finish() {
                for (Map.Entry<View, FadeState> entry : toFade) {
                    View v = entry.getKey();
                    FadeState fs = entry.getValue();
                    if (fadingStates.get(v) == fs) {
                        fadingStates.remove(v);
                        setAlphaDirect(v, fs.targetAlpha, applyingFadeAlpha);
                    }
                }
            }

            @Override public void onAnimationEnd(Animator animation) { finish(); }
            @Override public void onAnimationCancel(Animator animation) { finish(); }
        });
        anim.start();
    }

    private static void restoreAll(WeakHashMap<Object, IdentityHashMap<View, Integer>> hidden,
                                   WeakHashMap<Object, Long> hiddenAtMs,
                                   WeakHashMap<Object, ViewTreeObserver.OnPreDrawListener> preDrawListeners,
                                   WeakHashMap<View, FadeState> fadingStates,
                                   ThreadLocal<Boolean> applyingFadeAlpha,
                                   boolean allowFade) {
        for (Object recents : hidden.keySet().toArray()) {
            restore(recents, hidden, hiddenAtMs, preDrawListeners, fadingStates, applyingFadeAlpha, allowFade);
        }
        for (Object recents : preDrawListeners.keySet().toArray()) {
            detachPreDraw(recents, preDrawListeners);
        }
    }
}
