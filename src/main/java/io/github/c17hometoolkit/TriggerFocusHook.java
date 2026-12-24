package io.github.c17hometoolkit;

import android.view.View;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * OplusLauncher 17.6.4 only: keep the recents background clean while the floating / split trigger
 * target is selected from FallbackRecentsView (third-party home).
 *
 * Stock Launcher's overview shows only the dragged running task card over the blurred wallpaper
 * during the trigger-panel selection. FallbackRecentsView instead leaves all stacked task cards
 * visible, so an older task (e.g. the previously used app) stays on screen as a second, differently
 * sized card next to the running one. The trigger selection animation listener (t97) tells us when
 * a non-zero target is active; hide every other task view until the panel resets / gesture ends.
 */
final class TriggerFocusHook {
    private TriggerFocusHook() {}

    static void install(ClassLoader loader, Class<?> multiTriggerClass, LauncherSymbols symbols) {
        try {
            Class<?> listenerClass = XposedHelpers.findClass(symbols.triggerListenerClass, loader);
            Class<?> handlerClass = XposedHelpers.findClass(symbols.swipeHandlerClass, loader);
            Class<?> recentsViewBase = XposedHelpers.findClass(symbols.triggerFocusRecentsBaseClass, loader);
            Field handlerField = listenerClass.getDeclaredField(symbols.triggerListenerHandlerField);
            Field selectedTypeField = listenerClass.getDeclaredField(symbols.triggerListenerTypeField);
            Field recentsField = XposedHelpers.findField(handlerClass, symbols.fallbackRecentsFieldOnSwipe);
            Method getAllTaskViews = recentsViewBase.getDeclaredMethod("getAllTaskViews");
            Method getRunningTaskView = recentsViewBase.getDeclaredMethod("getRunningTaskView");
            Method getCurrentPageTaskView = recentsViewBase.getDeclaredMethod("getCurrentPageTaskView");
            Method panelReset = multiTriggerClass.getDeclaredMethod(symbols.panelResetMethod);
            Method resetTriggerPanel = handlerClass.getDeclaredMethod(symbols.resetTriggerPanelMethod);
            if (selectedTypeField.getType() != int.class || recentsField.getType() != recentsViewBase) {
                throw new IllegalStateException("trigger focus field type mismatch");
            }
            handlerField.setAccessible(true);
            selectedTypeField.setAccessible(true);
            recentsField.setAccessible(true);
            getAllTaskViews.setAccessible(true);
            getRunningTaskView.setAccessible(true);
            getCurrentPageTaskView.setAccessible(true);
            panelReset.setAccessible(true);
            resetTriggerPanel.setAccessible(true);

            final WeakHashMap<Object, IdentityHashMap<View, Integer>> hidden = new WeakHashMap<>();
            final AtomicBoolean failed = new AtomicBoolean();

            XposedBridge.hookMethod(listenerClass.getDeclaredMethod("onAnimationStart", android.animation.Animator.class),
                    new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            if (failed.get()) return;
                            try {
                                int type = selectedTypeField.getInt(p.thisObject);
                                Object handler = handlerField.get(p.thisObject);
                                if (handler == null) return;
                                Object recents = recentsField.get(handler);
                                if (recents == null) return;
                                if (type == 0) {
                                    restore(recents, hidden);
                                    return;
                                }
                                if (hidden.containsKey(recents)) return;
                                Object listObj = getAllTaskViews.invoke(recents);
                                if (!(listObj instanceof List)) return;
                                Object running = getRunningTaskView.invoke(recents);
                                if (running == null) running = getCurrentPageTaskView.invoke(recents);
                                if (running == null) return;
                                IdentityHashMap<View, Integer> saved = new IdentityHashMap<>();
                                for (Object item : (List<?>) listObj) {
                                    if (!(item instanceof View) || item == running) continue;
                                    View v = (View) item;
                                    saved.put(v, v.getVisibility());
                                    v.setVisibility(View.INVISIBLE);
                                }
                                if (!saved.isEmpty()) hidden.put(recents, saved);
                            } catch (Throwable e) {
                                if (failed.compareAndSet(false, true)) HookSettings.log(e);
                            }
                        }
                    });

            XposedBridge.hookMethod(panelReset, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    restoreAll(hidden);
                }
            });
            XposedBridge.hookMethod(resetTriggerPanel, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    restoreAll(hidden);
                }
            });
            HookSettings.log("C17HomeToolkit: trigger focus hook installed (hide non-running task views during target selection)");
        } catch (Throwable e) {
            HookSettings.log("C17HomeToolkit: trigger focus hook unavailable");
            HookSettings.log(e);
        }
    }

    private static void restore(Object recents, WeakHashMap<Object, IdentityHashMap<View, Integer>> hidden) {
        IdentityHashMap<View, Integer> saved = hidden.remove(recents);
        if (saved == null) return;
        for (java.util.Map.Entry<View, Integer> e : saved.entrySet()) {
            try { e.getKey().setVisibility(e.getValue()); } catch (Throwable ignored) {}
        }
    }

    private static void restoreAll(WeakHashMap<Object, IdentityHashMap<View, Integer>> hidden) {
        for (Object recents : hidden.keySet().toArray()) restore(recents, hidden);
    }
}
