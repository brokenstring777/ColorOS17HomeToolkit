package io.github.c17hometoolkit;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * Package-local reflection helpers mirroring the exact XposedHelpers overloads used by this
 * module (searching superclasses, trailing Class<?> parameter hints for varargs calls, and
 * NoSuchFieldError / NoSuchMethodError failure types). Contains no framework dependencies.
 */
public final class XposedHelpers {
    private XposedHelpers() {}

    public static Class<?> findClass(String className, ClassLoader loader) {
        try {
            return Class.forName(className, false, loader);
        } catch (Throwable t) {
            throw new IllegalArgumentException("Class not found: " + className, t);
        }
    }

    public static Field findField(Class<?> clazz, String fieldName) {
        Class<?> cur = clazz;
        while (cur != null) {
            try {
                Field f = cur.getDeclaredField(fieldName);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                cur = cur.getSuperclass();
            }
        }
        throw new NoSuchFieldError(clazz.getName() + "#" + fieldName);
    }

    public static Method findMethodExact(Class<?> clazz, String methodName, Object... parameterTypes) {
        Class<?>[] types = extractParamTypes(parameterTypes, parameterTypes.length);
        Class<?> cur = clazz;
        while (cur != null) {
            try {
                Method m = cur.getDeclaredMethod(methodName, types);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
                cur = cur.getSuperclass();
            }
        }
        throw new NoSuchMethodError(clazz.getName() + "#" + methodName);
    }

    public static XC_MethodHook.Unhook findAndHookMethod(Class<?> clazz, String methodName,
                                                         Object... parameterTypesAndCallback) {
        if (parameterTypesAndCallback == null || parameterTypesAndCallback.length == 0) {
            throw new IllegalArgumentException("no callback supplied");
        }
        Object last = parameterTypesAndCallback[parameterTypesAndCallback.length - 1];
        if (!(last instanceof XC_MethodHook)) {
            throw new IllegalArgumentException("last arg must be XC_MethodHook: " + last);
        }
        Method m = findMethodExact(clazz, methodName, (Object[]) extractParamTypes(
                parameterTypesAndCallback, parameterTypesAndCallback.length - 1));
        return XposedBridge.hookMethod(m, (XC_MethodHook) last);
    }

    public static XC_MethodHook.Unhook findAndHookMethod(String className, ClassLoader classLoader,
                                                         String methodName,
                                                         Object... parameterTypesAndCallback) {
        return findAndHookMethod(findClass(className, classLoader), methodName, parameterTypesAndCallback);
    }

    public static XC_MethodHook.Unhook findAndHookConstructor(Class<?> clazz,
                                                              Object... parameterTypesAndCallback) {
        if (parameterTypesAndCallback == null || parameterTypesAndCallback.length == 0) {
            throw new IllegalArgumentException("no callback supplied");
        }
        Object last = parameterTypesAndCallback[parameterTypesAndCallback.length - 1];
        if (!(last instanceof XC_MethodHook)) {
            throw new IllegalArgumentException("last arg must be XC_MethodHook");
        }
        Class<?>[] types = extractParamTypes(parameterTypesAndCallback,
                parameterTypesAndCallback.length - 1);
        Class<?> cur = clazz;
        while (cur != null) {
            try {
                Constructor<?> c = cur.getDeclaredConstructor(types);
                c.setAccessible(true);
                return XposedBridge.hookMethod(c, (XC_MethodHook) last);
            } catch (NoSuchMethodException ignored) {
                cur = cur.getSuperclass();
            }
        }
        throw new NoSuchMethodError("Constructor not found on " + clazz.getName());
    }

    public static Object callMethod(Object obj, String methodName, Object... args) throws Exception {
        if (obj == null) throw new NullPointerException("target is null");
        Class<?> cls = obj.getClass();
        Method m = resolveBestMethod(cls, methodName, false, args);
        m.setAccessible(true);
        Object[] vals = stripTypeHints(args);
        try {
            return m.invoke(obj, vals);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new RuntimeException(cause);
        }
    }

    public static Object callStaticMethod(Class<?> cls, String methodName, Object... args) throws Exception {
        Method m = resolveBestMethod(cls, methodName, true, args);
        m.setAccessible(true);
        Object[] vals = stripTypeHints(args);
        try {
            return m.invoke(null, vals);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new RuntimeException(cause);
        }
    }

    public static Object newInstance(Class<?> clazz, Object... args) throws Exception {
        Class<?>[] types = trailingExplicitTypes(args);
        Constructor<?> c = types != null
                ? clazz.getDeclaredConstructor(types)
                : resolveBestConstructor(clazz, args);
        c.setAccessible(true);
        Object[] vals = stripTypeHints(args);
        try {
            return c.newInstance(vals);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new RuntimeException(cause);
        }
    }

    public static Object getObjectField(Object obj, String fieldName) {
        try { return findField(obj.getClass(), fieldName).get(obj); }
        catch (IllegalAccessException e) { throw new RuntimeException(e); }
    }

    public static Object getStaticObjectField(Class<?> cls, String fieldName) {
        try { return findField(cls, fieldName).get(null); }
        catch (IllegalAccessException e) { throw new RuntimeException(e); }
    }

    public static int getIntField(Object obj, String fieldName) {
        try { return findField(obj.getClass(), fieldName).getInt(obj); }
        catch (IllegalAccessException e) { throw new RuntimeException(e); }
    }

    public static int getStaticIntField(Class<?> cls, String fieldName) {
        try { return findField(cls, fieldName).getInt(null); }
        catch (IllegalAccessException e) { throw new RuntimeException(e); }
    }

    public static boolean getBooleanField(Object obj, String fieldName) {
        try { return findField(obj.getClass(), fieldName).getBoolean(obj); }
        catch (IllegalAccessException e) { throw new RuntimeException(e); }
    }

    public static void setBooleanField(Object obj, String fieldName, boolean value) {
        try { findField(obj.getClass(), fieldName).setBoolean(obj, value); }
        catch (IllegalAccessException e) { throw new RuntimeException(e); }
    }

    private static Class<?>[] extractParamTypes(Object[] raw, int count) {
        List<Class<?>> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Object o = raw[i];
            if (o instanceof ClassLoader) continue;
            if (!(o instanceof Class)) {
                throw new IllegalArgumentException("param[" + i + "] is not Class: " + o);
            }
            out.add((Class<?>) o);
        }
        return out.toArray(new Class<?>[0]);
    }

    private static Method resolveBestMethod(Class<?> cls, String name, boolean requireStatic,
                                            Object[] args) throws NoSuchMethodException {
        Class<?>[] explicit = trailingExplicitTypes(args);
        Object[] vals = stripTypeHints(args);
        if (explicit != null) {
            Class<?> cur = cls;
            while (cur != null) {
                try {
                    Method m = cur.getDeclaredMethod(name, explicit);
                    if (!requireStatic || Modifier.isStatic(m.getModifiers())) return m;
                } catch (NoSuchMethodException ignored) {
                }
                cur = cur.getSuperclass();
            }
        }
        List<Method> candidates = new ArrayList<>();
        for (Method m : cls.getMethods()) collectMatching(m, name, requireStatic, vals, candidates);
        for (Method m : cls.getDeclaredMethods()) collectMatching(m, name, requireStatic, vals, candidates);
        if (candidates.isEmpty()) {
            throw new NoSuchMethodException(cls.getName() + "#" + name + " argc=" + vals.length);
        }
        candidates.sort((a, b) -> scoreMethod(b, vals) - scoreMethod(a, vals));
        return candidates.get(0);
    }

    private static Constructor<?> resolveBestConstructor(Class<?> cls, Object[] args) throws NoSuchMethodException {
        Object[] vals = stripTypeHints(args);
        List<Constructor<?>> candidates = new ArrayList<>();
        for (Constructor<?> c : cls.getConstructors()) {
            if (isAssignableParams(c.getParameterTypes(), vals)) candidates.add(c);
        }
        for (Constructor<?> c : cls.getDeclaredConstructors()) {
            if (isAssignableParams(c.getParameterTypes(), vals)) candidates.add(c);
        }
        if (candidates.isEmpty()) throw new NoSuchMethodException(cls.getName() + " ctor argc=" + vals.length);
        candidates.sort((a, b) -> scoreParams(b.getParameterTypes(), vals)
                - scoreParams(a.getParameterTypes(), vals));
        return candidates.get(0);
    }

    private static void collectMatching(Method m, String name, boolean requireStatic, Object[] vals,
                                        List<Method> out) {
        if (m.getName().equals(name) && m.getParameterCount() == vals.length
                && (!requireStatic || Modifier.isStatic(m.getModifiers()))
                && isAssignableParams(m.getParameterTypes(), vals)) {
            out.add(m);
        }
    }

    private static int scoreMethod(Method m, Object[] vals) {
        return scoreParams(m.getParameterTypes(), vals);
    }

    private static int scoreParams(Class<?>[] types, Object[] vals) {
        int score = 0;
        for (int i = 0; i < types.length; i++) {
            if (vals[i] == null) continue;
            if (types[i].equals(vals[i].getClass())) score += 2;
            else if (wrap(types[i]).isAssignableFrom(wrap(vals[i].getClass()))) score += 1;
        }
        return score;
    }

    private static boolean isAssignableParams(Class<?>[] types, Object[] vals) {
        if (types.length != vals.length) return false;
        for (int i = 0; i < types.length; i++) {
            if (vals[i] == null) {
                if (types[i].isPrimitive()) return false;
            } else if (!wrap(types[i]).isAssignableFrom(wrap(vals[i].getClass()))) {
                return false;
            }
        }
        return true;
    }

    private static Class<?> wrap(Class<?> c) {
        if (!c.isPrimitive()) return c;
        if (c == int.class) return Integer.class;
        if (c == long.class) return Long.class;
        if (c == boolean.class) return Boolean.class;
        if (c == float.class) return Float.class;
        if (c == double.class) return Double.class;
        if (c == short.class) return Short.class;
        if (c == byte.class) return Byte.class;
        if (c == char.class) return Character.class;
        return Void.class;
    }

    private static Class<?>[] trailingExplicitTypes(Object[] args) {
        if (args == null || args.length == 0 || !(args[args.length - 1] instanceof Class)) return null;
        int end = args.length;
        int start = end;
        while (start > 0 && args[start - 1] instanceof Class) start--;
        Class<?>[] types = new Class<?>[end - start];
        for (int i = start; i < end; i++) types[i - start] = (Class<?>) args[i];
        return types;
    }

    private static Object[] stripTypeHints(Object[] args) {
        Class<?>[] types = trailingExplicitTypes(args);
        if (types == null) return args != null ? args : new Object[0];
        Object[] vals = new Object[args.length - types.length];
        System.arraycopy(args, 0, vals, 0, vals.length);
        return vals;
    }
}
