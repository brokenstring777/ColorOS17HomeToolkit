package io.github.c17hometoolkit;

import java.lang.reflect.Member;
import java.util.HashMap;
import java.util.Map;

import io.github.libxposed.api.XposedInterface;

/**
 * Package-local compatibility callback facade for libxposed API 102.
 *
 * <p>Preserves legacy before/after callback structure and MethodHookParam fields for existing
 * hook bodies, while XposedBridge executes every registration through
 * {@link XposedInterface#hook(java.lang.reflect.Executable)} and its interceptor Chain.
 */
public class XC_MethodHook {

    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
    }

    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
    }

    public static class Unhook {
        private final XposedInterface.HookHandle handle;

        Unhook(XposedInterface.HookHandle handle) {
            this.handle = handle;
        }

        public void unhook() {
            if (handle != null) handle.unhook();
        }
    }

    public static class MethodHookParam {
        public Member method;
        public Object thisObject;
        public Object[] args;

        private Object result;
        private Throwable throwable;
        private boolean returnEarly;
        private Map<String, Object> extra;

        public Object getResult() { return result; }

        public void setResult(Object result) {
            this.result = result;
            this.throwable = null;
            this.returnEarly = true;
        }

        public Throwable getThrowable() { return throwable; }

        public void setThrowable(Throwable throwable) {
            this.throwable = throwable;
            this.result = null;
            this.returnEarly = true;
        }

        public boolean hasThrowable() { return throwable != null; }

        public Object getResultOrThrowable() throws Throwable {
            if (throwable != null) throw throwable;
            return result;
        }

        public void setObjectExtra(String key, Object value) {
            if (extra == null) extra = new HashMap<>();
            extra.put(key, value);
        }

        public Object getObjectExtra(String key) {
            return extra != null ? extra.get(key) : null;
        }

        boolean isReturnEarly() { return returnEarly; }

        void setChainOutcome(Object outcome, Throwable error) {
            this.result = outcome;
            this.throwable = error;
        }

        void clearReturnEarly() { this.returnEarly = false; }
    }
}
