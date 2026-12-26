package io.github.c17hometoolkit;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicBoolean;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Restores LayoutEffectEngineManager to ActivePreset.STACK on FallbackRecentsView
 * when ColorOS 17 leaves it in ActivePreset.LINEAR after non-Recents swipe gestures
 * (such as landscape swipe-up into floating window).
 */
final class RecentsLayoutPresetHook {
    private static final String TAG = "C17HomeToolkit: recents layout preset: ";

    private RecentsLayoutPresetHook() {}

    static void install(Context app, ClassLoader loader, LauncherSymbols symbols) {
        if (!NiagaraCompatGate.matchesTargetRuntime()) { HookInstall.inactive(NiagaraCompatGate.gateMismatchReason()); return; }
        try {
            Class<?> fallback = XposedHelpers.findClass(
                    "com.android.quickstep.fallback.FallbackRecentsView", loader);
            Class<?> baseState = XposedHelpers.findClass(
                    "com.android.launcher3.statemanager.BaseState", loader);
            Class<?> recentsState = XposedHelpers.findClass(symbols.recentsStateClass, loader);
            Class<?> stateController = XposedHelpers.findClass(symbols.recentsStateControllerClass, loader);
            Class<?> oplusPaged = XposedHelpers.findClass("com.oplus.quickstep.views.a", loader);
            Class<?> managerClass = XposedHelpers.findClass(symbols.layoutManagerClass, loader);
            Class<?> mergeClass = XposedHelpers.findClass(symbols.layoutMergeClass, loader);
            Class<?> presetEnum = XposedHelpers.findClass(
                    "com.oplus.quickstep.v2.layouteffect.LayoutEffectEngineManager$ActivePreset", loader);
            Class<?> runtimeEnum = XposedHelpers.findClass(
                    "com.oplus.quickstep.v2.layouteffect.LayoutEffectEngineManager$RuntimeState", loader);
            Class<?> stackSettings = XposedHelpers.findClass(
                    "com.oplus.quickstep.common.settingsvalue.a", loader);

            Method onTransitionComplete = fallback.getDeclaredMethod("onStateTransitionComplete", baseState);
            Class<?> gestureEndOwner = symbols.recentsGestureEndOnSuper ? fallback.getSuperclass() : fallback;
            Method onGestureEnd = gestureEndOwner.getDeclaredMethod(symbols.recentsGestureEndMethod);
            Method controllerSetState = stateController.getDeclaredMethod("setState", Object.class);
            Field controllerView = stateController.getDeclaredField(symbols.layoutStateControllerViewField);
            Method getManager = oplusPaged.getDeclaredMethod("getLayoutEffectEngineManager");
            Method setActivePreset = managerClass.getDeclaredMethod(symbols.layoutSetActivePresetMethod, presetEnum);
            Field activePresetField = managerClass.getDeclaredField(symbols.layoutActivePresetField);
            Field appliedPresetField = managerClass.getDeclaredField(symbols.layoutAppliedPresetField);
            Field runtimeStateField = managerClass.getDeclaredField(symbols.layoutRuntimeStateField);
            Field activeMergeField = managerClass.getDeclaredField(symbols.layoutActiveMergeField);
            Field mergeTargetField = mergeClass.getDeclaredField(symbols.layoutMergeTargetField);
            Method v2EnabledMethod = symbols.hasLayoutV2Flag()
                    ? XposedHelpers.findClass(symbols.layoutV2FlagClass, loader)
                            .getDeclaredMethod(symbols.layoutV2FlagMethod)
                    : null;
            Method stackedSettingMethod = stackSettings.getDeclaredMethod(symbols.layoutStackedSettingMethod);

            Field stateDefaultField = recentsState.getDeclaredField(symbols.recentsStateDefaultField);
            Field stateHomeField = recentsState.getDeclaredField(symbols.recentsStateHomeField);
            Field stackPresetField = presetEnum.getDeclaredField(symbols.layoutStackPresetField);
            Field idleRuntimeField = runtimeEnum.getDeclaredField(symbols.layoutIdleRuntimeField);

            if (onTransitionComplete.getReturnType() != void.class
                    || onGestureEnd.getReturnType() != void.class
                    || controllerSetState.getReturnType() != void.class
                    || controllerView.getType() != fallback
                    || getManager.getReturnType() != managerClass
                    || setActivePreset.getReturnType() != void.class
                    || activePresetField.getType() != presetEnum
                    || appliedPresetField.getType() != presetEnum
                    || runtimeStateField.getType() != runtimeEnum
                    || activeMergeField.getType() != mergeClass
                    || mergeTargetField.getType() != presetEnum
                    || (v2EnabledMethod != null && (v2EnabledMethod.getReturnType() != boolean.class
                            || !Modifier.isStatic(v2EnabledMethod.getModifiers())))
                    || stackedSettingMethod.getReturnType() != boolean.class
                    || !Modifier.isStatic(stackedSettingMethod.getModifiers())) {
                HookInstall.fail("layout preset signature mismatch");
                return;
            }

            for (Field f : new Field[]{controllerView, activePresetField, appliedPresetField,
                    runtimeStateField, activeMergeField, mergeTargetField,
                    stateDefaultField, stateHomeField, stackPresetField, idleRuntimeField}) {
                f.setAccessible(true);
            }
            if (v2EnabledMethod != null) v2EnabledMethod.setAccessible(true);
            for (Method m : new Method[]{getManager, setActivePreset, stackedSettingMethod}) {
                m.setAccessible(true);
            }

            Object stateDefault = stateDefaultField.get(null);
            Object stateHome = stateHomeField.get(null);
            Object stackPreset = stackPresetField.get(null);
            Object idleRuntime = idleRuntimeField.get(null);
            if (stateDefault == null || stateHome == null || stackPreset == null || idleRuntime == null) { HookInstall.defer("LauncherState/preset static enum field still null"); return; }

            AtomicBoolean failed = new AtomicBoolean();
            AtomicBoolean logged = new AtomicBoolean();

            RunnableGuard restorer = (recentsView, stateEligible) -> {
                if (failed.get() || recentsView == null) return;
                try {
                    String style = Settings.Secure.getString(app.getContentResolver(), RecentsStyle.KEY);
                    String homePkg = NiagaraCompatGate.readDefaultHomePackage(app);
                    // 17.6.4 no longer exposes the old V2 feature-flag method; when omitted, the
                    // stacked setting itself (stackSettings.d()) is the authoritative V2 layout switch.
                    boolean v2 = v2EnabledMethod == null || Boolean.TRUE.equals(v2EnabledMethod.invoke(null));
                    boolean stacked = Boolean.TRUE.equals(stackedSettingMethod.invoke(null));
                    Object manager = getManager.invoke(recentsView);
                    if (manager == null) return;
                    Object active = activePresetField.get(manager);
                    Object applied = appliedPresetField.get(manager);
                    Object runtime = runtimeStateField.get(manager);
                    Object merge = activeMergeField.get(manager);
                    boolean alreadyStackAndIdle = active == stackPreset
                            && applied == stackPreset
                            && runtime == idleRuntime
                            && merge == null;
                    boolean animatingToStack = merge != null && mergeTargetField.get(merge) == stackPreset;
                    if (!RecentsLayoutPresetPolicy.shouldRestoreStackPreset(
                            v2, style, Build.MODEL, homePkg, stacked, stateEligible,
                            alreadyStackAndIdle, animatingToStack)) {
                        return;
                    }
                    if (runtime != idleRuntime) {
                        runtimeStateField.set(manager, idleRuntime);
                    }
                    setActivePreset.invoke(manager, stackPreset);
                    if (logged.compareAndSet(false, true)) {
                        HookSettings.log(TAG + "restored STACK preset on FallbackRecentsView");
                    }
                } catch (Throwable e) {
                    HookInstall.noteRuntimeError("l_layout_preset", failed, e);
                }
            };

            HookInstall.track(XposedBridge.hookMethod(onTransitionComplete, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    Object finalState = p.args[0];
                    boolean eligible = finalState == stateDefault || finalState == stateHome;
                    restorer.run(p.thisObject, eligible);
                }
            }));

            HookInstall.track(XposedBridge.hookMethod(onGestureEnd, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    restorer.run(p.thisObject, true);
                }
            }));

            HookInstall.track(XposedBridge.hookMethod(controllerSetState, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (failed.get()) return;
                    Object state = p.args[0];
                    boolean eligible = state == stateDefault || state == stateHome;
                    if (!eligible) return;
                    try {
                        Object rv = controllerView.get(p.thisObject);
                        restorer.run(rv, true);
                    } catch (Throwable e) {
                        HookInstall.noteRuntimeError("l_layout_preset", failed, e);
                    }
                }
            }));

            HookSettings.log(TAG + "hook installed");
        } catch (Throwable e) {
            HookInstall.fail(e);
        }
    }

    private interface RunnableGuard {
        void run(Object recentsView, boolean stateEligible);
    }
}
