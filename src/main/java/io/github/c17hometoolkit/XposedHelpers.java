package io.github.c17hometoolkit;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Package-local reflection helpers mirroring the XposedHelpers overloads used by this module
 * (searching superclasses, caching resolved Field/Method handles for hot-path calls, and
 * NoSuchFieldError / NoSuchMethodError failure types). Contains no framework dependencies.
 */
public final class XposedHelpers {
    private static final int MAX_CACHE_SIZE = 512;
    private static final ConcurrentHashMap<FieldKey, Field> FIELD_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<MethodKey, Method> METHOD_CACHE = new ConcurrentHashMap<>();

    private static final class FieldKey {
        final Class<?> cls;
        final String name;
        final int hash;

        FieldKey(Class<?> cls, String name) {
            this.cls = cls;
            this.name = name;
            this.hash = 31 * System.identityHashCode(cls) + name.hashCode();
        }

        @Override public int hashCode() { return hash; }

        @Override public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof FieldKey)) return false;
            FieldKey k = (FieldKey) o;
            return cls == k.cls && name.equals(k.name);
        }
    }

    private static final class MethodKey {
        final Class<?> cls;
        final String name;
        final boolean requireStatic;
        final Class<?>[] argTypes;
        final int hash;

        MethodKey(Class<?> cls, String name, boolean requireStatic, Class<?>[] argTypes) {
            this.cls = cls;
            this.name = name;
            this.requireStatic = requireStatic;
            this.argTypes = argTypes;
            int h = System.identityHashCode(cls);
            h = 31 * h + name.hashCode();
            h = 31 * h + (requireStatic ? 1 : 0);
            h = 31 * h + Arrays.hashCode(argTypes);
            this.hash = h;
        }

        @Override public int hashCode() { return hash; }

        @Override public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof MethodKey)) return false;
            MethodKey k = (MethodKey) o;
            return cls == k.cls && requireStatic == k.requireStatic
                    && name.equals(k.name) && Arrays.equals(argTypes, k.argTypes);
        }
    }

    private XposedHelpers() {}

    public static Class<?> findClass(String className, ClassLoader loader) {
        try {
            return Class.forName(className, false, loader);
        } catch (Throwable t) {
            throw new IllegalArgumentException("Class not found: " + className, t);
        }
    }

    public static Field findField(Class<?> clazz, String fieldName) {
        FieldKey key = new FieldKey(clazz, fieldName);
        Field cached = FIELD_CACHE.get(key);
        if (cached != null) return cached;
        Class<?> cur = clazz;
        while (cur != null) {
            try {
                Field f = cur.getDeclaredField(fieldName);
                f.setAccessible(true);
                if (FIELD_CACHE.size() < MAX_CACHE_SIZE) FIELD_CACHE.putIfAbsent(key, f);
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
        Object[] vals = args != null ? args : new Object[0];
        Class<?> cls = obj.getClass();
        Method m = resolveBestMethod(cls, methodName, false, vals);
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
        Object[] vals = args != null ? args : new Object[0];
        Method m = resolveBestMethod(cls, methodName, true, vals);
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
        Object[] vals = args != null ? args : new Object[0];
        Constructor<?> c = resolveBestConstructor(clazz, vals);
        c.setAccessible(true);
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
                                            Object[] vals) throws NoSuchMethodException {
        Class<?>[] argTypes = new Class<?>[vals.length];
        for (int i = 0; i < vals.length; i++) {
            argTypes[i] = vals[i] != null ? vals[i].getClass() : null;
        }
        MethodKey key = new MethodKey(cls, name, requireStatic, argTypes);
        Method cached = METHOD_CACHE.get(key);
        if (cached != null) return cached;

        List<Method> candidates = new ArrayList<>();
        for (Method m : cls.getMethods()) collectMatching(m, name, requireStatic, vals, candidates);
        for (Method m : cls.getDeclaredMethods()) collectMatching(m, name, requireStatic, vals, candidates);
        if (candidates.isEmpty()) {
            throw new NoSuchMethodException(cls.getName() + "#" + name + " argc=" + vals.length);
        }
        candidates.sort((a, b) -> scoreMethod(b, vals) - scoreMethod(a, vals));
        Method chosen = candidates.get(0);
        chosen.setAccessible(true);
        if (METHOD_CACHE.size() < MAX_CACHE_SIZE) METHOD_CACHE.putIfAbsent(key, chosen);
        return chosen;
    }

    private static Constructor<?> resolveBestConstructor(Class<?> cls, Object[] vals) throws NoSuchMethodException {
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
}
