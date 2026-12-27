package io.github.c17hometoolkit;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;

/**
 * Package-local XposedBridge facade backed strictly by libxposed API 102 XposedInterface.
 *
 * <p>Uses ExceptionMode.PASSTHROUGH and isolates hook callback exceptions inside this adapter:
 * callback errors are logged and skipped (same visible semantics as legacy Xposed), while
 * exceptions thrown by the target method itself propagate from Chain.proceed() without ever
 * being swallowed or causing a second invocation of the original method.
 */
public final class XposedBridge {
    private static final Object[] EMPTY_ARGS = new Object[0];
    private static volatile XposedInterface xi;

    private XposedBridge() {}

    static void init(XposedInterface xposedInterface) {
        if (xposedInterface != null) xi = xposedInterface;
    }

    public static XC_MethodHook.Unhook hookMethod(Member member, XC_MethodHook callback) {
        if (!(member instanceof Executable)) throw new IllegalArgumentException("Not executable: " + member);
        if (callback == null) throw new IllegalArgumentException("callback == null");
        XposedInterface api = xi;
        if (api == null) throw new IllegalStateException("XposedInterface not initialized");
        final Executable origin = (Executable) member;
        XposedInterface.HookHandle handle = api.hook(origin)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept(chain -> {
                    XC_MethodHook.MethodHookParam p = new XC_MethodHook.MethodHookParam();
                    p.method = origin;
                    p.thisObject = chain.getThisObject();
                    List<Object> argList = chain.getArgs();
                    p.args = (argList == null || argList.isEmpty()) ? EMPTY_ARGS : argList.toArray(EMPTY_ARGS);

                    try {
                        callback.beforeHookedMethod(p);
                    } catch (Throwable t) {
                        logHookCallbackError(api, origin, "before", t);
                    }

                    if (!p.isReturnEarly()) {
                        Object outcome = null;
                        Throwable error = null;
                        try {
                            outcome = chain.proceed(p.args);
                        } catch (Throwable t) {
                            error = t;
                        }
                        p.setChainOutcome(outcome, error);
                        p.clearReturnEarly();
                        try {
                            callback.afterHookedMethod(p);
                        } catch (Throwable t) {
                            logHookCallbackError(api, origin, "after", t);
                        }
                    }

                    if (p.getThrowable() != null) throw p.getThrowable();
                    return p.getResult();
                });
        return new XC_MethodHook.Unhook(handle);
    }

    public static Set<XC_MethodHook.Unhook> hookAllMethods(Class<?> clazz, String methodName,
                                                         XC_MethodHook callback) {
        Set<XC_MethodHook.Unhook> hooks = new LinkedHashSet<>();
        if (clazz == null || methodName == null) return hooks;
        for (Method m : clazz.getDeclaredMethods()) {
            if (!methodName.equals(m.getName())) continue;
            try {
                m.setAccessible(true);
                hooks.add(hookMethod(m, callback));
            } catch (Throwable t) {
                log("hookAllMethods failed for " + clazz.getName() + "." + methodName + ": " + t);
            }
        }
        return hooks;
    }

    public static void log(String message) {
        XposedInterface api = xi;
        if (api != null) api.log(android.util.Log.INFO, "LSPosed-Bridge", String.valueOf(message));
        else android.util.Log.i("C17HomeToolkit", String.valueOf(message));
    }

    public static void log(Throwable error) {
        XposedInterface api = xi;
        String msg = error != null ? android.util.Log.getStackTraceString(error) : "null";
        if (api != null) api.log(android.util.Log.ERROR, "LSPosed-Bridge", msg);
        else android.util.Log.e("C17HomeToolkit", msg);
    }

    private static void logHookCallbackError(XposedInterface api, Executable origin,
                                             String phase, Throwable t) {
        String msg = "Hook callback error (" + phase + ") at " + origin + ": " + t;
        try {
            api.log(android.util.Log.ERROR, "C17HomeToolkit[ERR]", msg);
        } catch (Throwable ignored) {
            android.util.Log.e("C17HomeToolkit[ERR]", msg, t);
        }
    }
}
