package io.github.c17hometoolkit;

import android.graphics.RectF;
import android.os.Message;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * Isolated, strictly version-routed symbol set and runtime shape gate for the GNC spring bridge.
 *
 * <p>Kept separate from {@link LauncherSymbols} so its 152-symbol shape-probe contract and
 * offline verifier stay untouched. Unknown launcher versionCodes return no support: the bridge
 * installs INACTIVE and legacy behavior runs.
 */
final class GncBridgeSymbols {
    static final String ACCEPT_METHOD = "accept";
    static final String TARGET_RECT_FIELD = "w";
    static final String CALLBACK_MSG_FIELD = "z";
    static final String SENT_FLAG_FIELD = "y";
    static final String ICON_POSITION_EXTRA = "gesture_nav_contract_icon_position";

    static final String SPRING_CALLBACK_CLASS =
            "com.android.launcher3.anim.engine.creator.SwipeToHomeAnimCreator$Companion$buildSpringAnimation$7";
    static final String SPRING_UPDATE_METHOD = "onUpdate";
    static final String CB_SPRING_REF_FIELD = "$rectFSpringAnim";
    static final String CB_TARGET_RECT_FIELD = "$targetRect";
    static final String CB_HOME_FACTORY_FIELD = "$homeAnimationFactory";
    static final String CB_LEASH_WRITE_METHOD = "a";

    static final String SPRING_ANIM_CLASS = "ck2";
    static final String SPRING_RETARGET_METHOD = "G";
    static final String SPRING_UPDATE_PARAMS_METHOD = "H";
    static final String CK_STIFF_X_FIELD = "l";
    static final String CK_STIFF_Y_FIELD = "t";
    static final String CK_STIFF_W_FIELD = "B";
    static final String CK_STIFF_RATIO_FIELD = "L";

    static final String SURFACE_PARAMS_CLASS = "g99";
    static final String SURFACE_ALPHA_FIELD = "b";

    private GncBridgeSymbols() {}

    static boolean isSupportedVersion(long versionCode) {
        return versionCode == LauncherSymbols.V17_6_4;
    }

    /**
     * Verifies every class, field type and method signature the bridge touches via reflection.
     * Returns null when shape matches, otherwise a short non-null reason for HookInstall.inactive.
     */
    static String checkShape(long versionCode, ClassLoader loader, LauncherSymbols symbols) {
        if (!isSupportedVersion(versionCode)) {
            return "unsupported versionCode=" + versionCode;
        }
        if (symbols == null || symbols.homeFactoryClass == null
                || symbols.fallbackSwipeClass == null
                || symbols.fallbackPendingHomeFactoryField == null) {
            return "incomplete base home factory symbols";
        }
        try {
            Class<?> factoryCls = XposedHelpers.findClass(symbols.homeFactoryClass, loader);
            Class<?> fallbackCls = XposedHelpers.findClass(symbols.fallbackSwipeClass, loader);

            Method accept = factoryCls.getDeclaredMethod(ACCEPT_METHOD, Object.class);
            if (Modifier.isAbstract(accept.getModifiers()) || accept.getReturnType() != void.class) {
                return "ip3.accept(Object) signature mismatch";
            }

            Field targetRect = factoryCls.getDeclaredField(TARGET_RECT_FIELD);
            if (targetRect.getType() != RectF.class) {
                return "ip3." + TARGET_RECT_FIELD + " type != RectF";
            }
            Field msg = factoryCls.getDeclaredField(CALLBACK_MSG_FIELD);
            if (msg.getType() != Message.class) {
                return "ip3." + CALLBACK_MSG_FIELD + " type != Message";
            }
            Field sent = factoryCls.getDeclaredField(SENT_FLAG_FIELD);
            if (sent.getType() != boolean.class) {
                return "ip3." + SENT_FLAG_FIELD + " type != boolean";
            }

            Field pending = fallbackCls.getDeclaredField(symbols.fallbackPendingHomeFactoryField);
            if (pending.getType() != factoryCls && !pending.getType().isAssignableFrom(factoryCls)) {
                return "fallback pending factory field type mismatch: " + pending.getType().getName();
            }

            Class<?> cbCls = XposedHelpers.findClass(SPRING_CALLBACK_CLASS, loader);
            Method onUpdate = cbCls.getDeclaredMethod(
                    SPRING_UPDATE_METHOD,
                    RectF.class, float.class, float.class, float.class, float.class, float.class);
            if (onUpdate.getReturnType() != void.class) {
                return "spring callback onUpdate return type mismatch";
            }
            Class<?> objectRefCls = XposedHelpers.findClass("kotlin.jvm.internal.Ref$ObjectRef", loader);
            if (cbCls.getDeclaredField(CB_SPRING_REF_FIELD).getType() != objectRefCls) {
                return "spring callback $rectFSpringAnim type mismatch";
            }
            objectRefCls.getField("element");
            if (cbCls.getDeclaredField(CB_TARGET_RECT_FIELD).getType() != RectF.class) {
                return "spring callback $targetRect type != RectF";
            }
            Field homeFactoryField = cbCls.getDeclaredField(CB_HOME_FACTORY_FIELD);
            if (!factoryCls.isAssignableFrom(homeFactoryField.getType())
                    && !homeFactoryField.getType().isAssignableFrom(factoryCls)) {
                return "spring callback $homeAnimationFactory type mismatch";
            }

            Class<?> ck2Cls = XposedHelpers.findClass(SPRING_ANIM_CLASS, loader);
            Method retarget = ck2Cls.getDeclaredMethod(SPRING_RETARGET_METHOD, RectF.class, float.class);
            if (retarget.getReturnType() != void.class) {
                return "ck2.G(RectF,float) return type mismatch";
            }
            if (ck2Cls.getDeclaredMethod(SPRING_UPDATE_PARAMS_METHOD).getReturnType() != void.class) {
                return "ck2.H() return type mismatch";
            }
            for (String sf : new String[]{CK_STIFF_X_FIELD, CK_STIFF_Y_FIELD, CK_STIFF_W_FIELD, CK_STIFF_RATIO_FIELD}) {
                if (ck2Cls.getDeclaredField(sf).getType() != float.class) {
                    return "ck2 stiffness field " + sf + " != float";
                }
            }

            Class<?> g99Cls = XposedHelpers.findClass(SURFACE_PARAMS_CLASS, loader);
            if (g99Cls.getDeclaredField(SURFACE_ALPHA_FIELD).getType() != float.class) {
                return "g99.b alpha field != float";
            }
            boolean foundLeashWrite = false;
            for (Method m : cbCls.getDeclaredMethods()) {
                if (CB_LEASH_WRITE_METHOD.equals(m.getName()) && Modifier.isStatic(m.getModifiers())) {
                    Class<?>[] pt = m.getParameterTypes();
                    int cntG99 = 0;
                    int cntCb = 0;
                    for (Class<?> p : pt) {
                        if (p == g99Cls) cntG99++;
                        if (p == cbCls) cntCb++;
                    }
                    if (cntG99 == 1 && cntCb == 1) foundLeashWrite = true;
                }
            }
            if (!foundLeashWrite) {
                return "cb static leash-write method with unique g99 and cb params not found";
            }
            return null;
        } catch (Throwable error) {
            return "reflection check failed: " + error;
        }
    }
}
