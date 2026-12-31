package io.github.c17hometoolkit;

import android.content.ComponentName;
import android.content.Context;
import android.os.Bundle;
import android.os.UserHandle;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * Versioned symbol descriptor and structural shape gate for {@code bitpit.launcher}.
 *
 * <p>Avoids blind hardcoding of a single obfuscated version: known {@code versionCode}
 * entries are validated against full method signatures and field types, and unknown future
 * builds fall back to structural invariant checking or cleanly return {@code null} so
 * {@code n_launch_bridge} goes {@code INACTIVE} without ever crashing Niagara.
 */
final class NiagaraLaunchSymbols {
    static final String NIAGARA_PKG = LaunchBridgePolicy.NIAGARA_PKG;
    static final long V1_16_44 = 1651L;

    static final class Table {
        final long versionCode;
        final String versionLabel;
        final String appItemClass;
        final String launchMethodName;
        final String baseItemClass;
        final String isIntentFieldName;
        final String intentLazyFieldName;
        final String componentKeyFieldName;
        final String contextHolderClassHint;
        final String contextFieldHint;

        Table(long versionCode, String versionLabel, String appItemClass, String launchMethodName,
              String baseItemClass, String isIntentFieldName, String intentLazyFieldName,
              String componentKeyFieldName, String contextHolderClassHint, String contextFieldHint) {
            this.versionCode = versionCode;
            this.versionLabel = versionLabel;
            this.appItemClass = appItemClass;
            this.launchMethodName = launchMethodName;
            this.baseItemClass = baseItemClass;
            this.isIntentFieldName = isIntentFieldName;
            this.intentLazyFieldName = intentLazyFieldName;
            this.componentKeyFieldName = componentKeyFieldName;
            this.contextHolderClassHint = contextHolderClassHint;
            this.contextFieldHint = contextFieldHint;
        }
    }

    private static final Table[] KNOWN_TABLES = {
        new Table(
            V1_16_44,
            "1.16.44(1651)",
            "b.FF22sm4C9o8GGgfGPbW0XWNSzGy",
            "fkOWlsUwN6R0Gt77",
            "b.JLD4nEwpK8SsCEzlCsJJDQ7eaMR5",
            "QgwtZzVovWNWr3OAZ7b",
            "SIjDywJS0rt4jL",
            "y5OW96mwTmPlqtf",
            "b.M7kHSCzj1O8JORUZUGTUuq8Rnz",
            "pXuGl64NOUVIFwsDPnbqp"
        )
    };

    static final class Refs {
        final Table table;
        final boolean exactVersion;
        final Class<?> appItemClass;
        final Method launchMethod;
        final Field isIntentField;
        final Field intentLazyField;
        final Method lazyGetValueMethod;
        final Field componentKeyField;
        final Field componentNameField;
        final Field userHandleField;
        final Class<?> arg0Type;
        final Field contextFieldHint;

        Refs(Table table, boolean exactVersion, Class<?> appItemClass, Method launchMethod,
             Field isIntentField, Field intentLazyField, Method lazyGetValueMethod,
             Field componentKeyField, Field componentNameField, Field userHandleField,
             Class<?> arg0Type, Field contextFieldHint) {
            this.table = table;
            this.exactVersion = exactVersion;
            this.appItemClass = appItemClass;
            this.launchMethod = launchMethod;
            this.isIntentField = isIntentField;
            this.intentLazyField = intentLazyField;
            this.lazyGetValueMethod = lazyGetValueMethod;
            this.componentKeyField = componentKeyField;
            this.componentNameField = componentNameField;
            this.userHandleField = userHandleField;
            this.arg0Type = arg0Type;
            this.contextFieldHint = contextFieldHint;
        }
    }

    private NiagaraLaunchSymbols() {}

    static Refs resolve(long versionCode, ClassLoader loader, StringBuilder err) {
        StringBuilder e = err != null ? err : new StringBuilder();
        Table exact = null;
        for (Table t : KNOWN_TABLES) {
            if (t.versionCode == versionCode) {
                exact = t;
                break;
            }
        }
        if (exact != null) {
            Refs r = verifyTable(exact, true, loader, e);
            if (r != null) return r;
            return null;
        }
        // Unknown newer Niagara version: try structural invariant verification against known tables.
        for (Table candidate : KNOWN_TABLES) {
            StringBuilder candErr = new StringBuilder();
            Refs r = verifyTable(candidate, false, loader, candErr);
            if (r != null) return r;
        }
        e.append("unsupported bitpit.launcher versionCode=").append(versionCode)
                .append(" (no structurally matching launch table; falling back to native)");
        return null;
    }

    private static Refs verifyTable(Table t, boolean exactVersion, ClassLoader loader, StringBuilder err) {
        try {
            Class<?> itemCls = Class.forName(t.appItemClass, false, loader);
            Class<?> superCls = itemCls.getSuperclass();
            if (superCls == null || (!t.baseItemClass.equals(superCls.getName()) && exactVersion)) {
                err.append("superclass mismatch for ").append(t.appItemClass);
                return null;
            }
            if (!exactVersion && superCls == Object.class) {
                err.append("unexpected Object superclass");
                return null;
            }

            // Find exact 4-param launch method: (?, View, ?, Bundle) -> void, non-static.
            Method launchM = findLaunchMethod(itemCls, t.launchMethodName);
            if (launchM == null && !exactVersion) {
                launchM = findLaunchMethodByShape(itemCls);
            }
            if (launchM == null) {
                err.append("launch method signature mismatch on ").append(t.appItemClass);
                return null;
            }
            Class<?>[] pt = launchM.getParameterTypes();
            if (pt.length != 4 || pt[1] != View.class || pt[3] != Bundle.class) {
                err.append("launch method params mismatch");
                return null;
            }

            // Verify boolean isIntent field on superclass.
            // Bytecode note (bitpit.launcher 1.16.44(1651)): QgwtZzVovWNWr3OAZ7b actually encodes
            // isPrimaryUser (true on PRIMARY -> Context.startActivity(Intent); false on
            // WORK/PRIVATE_SPACE/clone -> LauncherApps.startMainActivity; non-0 users are already
            // passed through natively as secondary_user earlier in the hook). Keep field/log names
            // unchanged for Batch 1 and unit-test compatibility.
            Field isIntentF = findFieldInHierarchy(itemCls, t.isIntentFieldName, boolean.class);
            if (isIntentF == null || Modifier.isStatic(isIntentF.getModifiers())) {
                err.append("isIntent boolean field missing");
                return null;
            }

            // Verify lazy Intent holder field (exposes 0-arg getValue() -> Object).
            Field lazyF = findInstanceField(itemCls, t.intentLazyFieldName);
            Method getValueM = lazyF != null ? findZeroArgMethod(lazyF.getType(), "getValue") : null;
            if (lazyF == null || getValueM == null) {
                // Structural fallback by shape on unknown versions only if unambiguous.
                if (!exactVersion) {
                    Field[] cand = findSingleLazyField(itemCls);
                    if (cand != null) {
                        lazyF = cand[0];
                        getValueM = findZeroArgMethod(lazyF.getType(), "getValue");
                    }
                }
                if (lazyF == null || getValueM == null) {
                    err.append("intent lazy field/getValue missing");
                    return null;
                }
            }

            // Verify ComponentKey field holding (ComponentName, UserHandle).
            Field keyF = findInstanceField(itemCls, t.componentKeyFieldName);
            Field cnF = keyF != null ? findUniqueTypedField(keyF.getType(), ComponentName.class) : null;
            Field uhF = keyF != null ? findUniqueTypedField(keyF.getType(), UserHandle.class) : null;
            if (keyF == null || cnF == null || uhF == null) {
                if (!exactVersion) {
                    keyF = findUniqueComponentKeyField(itemCls);
                    if (keyF != null) {
                        cnF = findUniqueTypedField(keyF.getType(), ComponentName.class);
                        uhF = findUniqueTypedField(keyF.getType(), UserHandle.class);
                    }
                }
                if (keyF == null || cnF == null || uhF == null) {
                    err.append("component key (ComponentName, UserHandle) shape missing");
                    return null;
                }
            }

            // Pre-resolve arg0 Context field hint when concrete class is visible.
            Field ctxHint = null;
            try {
                Class<?> holderCls = Class.forName(t.contextHolderClassHint, false, loader);
                Field f = findInstanceField(holderCls, t.contextFieldHint);
                if (f != null && Context.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    ctxHint = f;
                }
            } catch (Throwable ignored) {
                // Fallback resolves Context field dynamically by type from arg0.getClass().
            }

            launchM.setAccessible(true);
            isIntentF.setAccessible(true);
            lazyF.setAccessible(true);
            getValueM.setAccessible(true);
            keyF.setAccessible(true);
            cnF.setAccessible(true);
            uhF.setAccessible(true);

            return new Refs(t, exactVersion, itemCls, launchM, isIntentF, lazyF, getValueM,
                    keyF, cnF, uhF, pt[0], ctxHint);
        } catch (Throwable error) {
            err.append("niagara symbol verify error: ").append(error.getClass().getSimpleName())
                    .append(":").append(error.getMessage());
            return null;
        }
    }

    /** Dynamically locates the unique non-static Context field on arg0 (cached by caller). */
    static Field resolveContextField(Object arg0, Refs refs) {
        if (arg0 == null) return null;
        if (refs != null && refs.contextFieldHint != null
                && refs.contextFieldHint.getDeclaringClass().isInstance(arg0)) {
            return refs.contextFieldHint;
        }
        Field f = findUniqueTypedField(arg0.getClass(), Context.class);
        if (f != null) f.setAccessible(true);
        return f;
    }

    private static Method findLaunchMethod(Class<?> cls, String name) {
        for (Method m : cls.getDeclaredMethods()) {
            if (!name.equals(m.getName()) || Modifier.isStatic(m.getModifiers())
                    || m.getReturnType() != void.class) continue;
            Class<?>[] pt = m.getParameterTypes();
            if (pt.length == 4 && pt[1] == View.class && pt[3] == Bundle.class) {
                return m;
            }
        }
        return null;
    }

    private static Method findLaunchMethodByShape(Class<?> cls) {
        Method hit = null;
        for (Method m : cls.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) || m.getReturnType() != void.class) continue;
            Class<?>[] pt = m.getParameterTypes();
            if (pt.length == 4 && pt[1] == View.class && pt[3] == Bundle.class) {
                if (hit != null) return null; // ambiguous
                hit = m;
            }
        }
        return hit;
    }

    private static Field findInstanceField(Class<?> cls, String name) {
        try {
            Field f = cls.getDeclaredField(name);
            return Modifier.isStatic(f.getModifiers()) ? null : f;
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    private static Field findFieldInHierarchy(Class<?> cls, String name, Class<?> expectedType) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            try {
                Field f = c.getDeclaredField(name);
                if (!Modifier.isStatic(f.getModifiers()) && f.getType() == expectedType) {
                    return f;
                }
            } catch (NoSuchFieldException ignored) {
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static Method findZeroArgMethod(Class<?> cls, String name) {
        try {
            Method m = cls.getMethod(name);
            if (!Modifier.isStatic(m.getModifiers()) && m.getParameterTypes().length == 0
                    && m.getReturnType() != void.class) {
                return m;
            }
        } catch (NoSuchMethodException ignored) {
        }
        return null;
    }

    private static Field[] findSingleLazyField(Class<?> cls) {
        Field hit = null;
        for (Field f : cls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            if (findZeroArgMethod(f.getType(), "getValue") != null) {
                if (hit != null) return null;
                hit = f;
            }
        }
        return hit != null ? new Field[]{hit} : null;
    }

    private static Field findUniqueComponentKeyField(Class<?> cls) {
        Field hit = null;
        for (Field f : cls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            Class<?> t = f.getType();
            if (t.isPrimitive() || t.isArray() || t == String.class) continue;
            if (findUniqueTypedField(t, ComponentName.class) != null
                    && findUniqueTypedField(t, UserHandle.class) != null) {
                if (hit != null) return null;
                hit = f;
            }
        }
        return hit;
    }

    private static Field findUniqueTypedField(Class<?> cls, Class<?> expectedType) {
        Field hit = null;
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (f.getType() == expectedType) {
                    if (hit != null) return null;
                    hit = f;
                }
            }
            c = c.getSuperclass();
        }
        return hit;
    }
}
