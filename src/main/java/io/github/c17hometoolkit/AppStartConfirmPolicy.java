package io.github.c17hometoolkit;

/**
 * Pure-Java signature/shape checks for OplusAppStartConfirmManager.checkStartActivityForConfirm.
 * Verified on PJZ110 ColorOS 17.0.2 (oplus-services.jar): 9 parameters,
 * (ActivityRecord caller, ActivityInfo callee, Intent intent, int, int, String callerPkg,
 *  ActivityOptions, ProfilerInfo, boolean). Runtime caller ActivityRecord may be null.
 */
public final class AppStartConfirmPolicy {
    public static final int EXPECTED_ARG_COUNT = 9;
    public static final int ARG_CALLER_PACKAGE = 5;

    private AppStartConfirmPolicy() {}

    public static boolean isSupportedSignature(String[] typeNames) {
        if (typeNames == null || typeNames.length != EXPECTED_ARG_COUNT) return false;
        // args[0]: ActivityRecord reference type (nullable at call time), not a primitive/String.
        if (!isNonPrimitiveReference(typeNames[0]) || "java.lang.String".equals(typeNames[0])) return false;
        if (!"android.content.pm.ActivityInfo".equals(typeNames[1])) return false;
        if (!"android.content.Intent".equals(typeNames[2])) return false;
        if (!"int".equals(typeNames[3]) || !"int".equals(typeNames[4])) return false;
        if (!"java.lang.String".equals(typeNames[ARG_CALLER_PACKAGE])) return false;
        if (!isNonPrimitiveReference(typeNames[6])) return false; // ActivityOptions
        if (!isNonPrimitiveReference(typeNames[7])) return false; // ProfilerInfo
        return "boolean".equals(typeNames[8]);
    }

    private static boolean isNonPrimitiveReference(String name) {
        return name != null && !name.isEmpty() && !isPrimitiveName(name) && name.indexOf('.') > 0;
    }

    private static boolean isPrimitiveName(String name) {
        return "int".equals(name) || "boolean".equals(name) || "long".equals(name)
                || "short".equals(name) || "byte".equals(name) || "char".equals(name)
                || "float".equals(name) || "double".equals(name) || "void".equals(name);
    }

    /**
     * D4-A caller policy:
     * - When default HOME resolves to a valid package, ONLY that package is allowed
     *   (fallback launcher whitelist is not mixed in for non-default launchers).
     * - Only when resolvedHomePkg is unresolved/invalid, fall back to fallbackWhitelist.
     */
    public static boolean isAllowedHomeCaller(String pkg, String resolvedHomePkg,
                                              java.util.Set<String> fallbackWhitelist) {
        if (!looksLikePackage(pkg)) return false;
        if (looksLikePackage(resolvedHomePkg)) {
            return resolvedHomePkg.equals(pkg);
        }
        return fallbackWhitelist != null && fallbackWhitelist.contains(pkg);
    }

    /** Package-shaped string such as com.example.app (rejects "?", "", random strings). */
    public static boolean looksLikePackage(String value) {
        if (value == null || value.length() < 3 || value.length() > 128) return false;
        if (value.indexOf('.') <= 0 || value.indexOf(' ') >= 0 || value.indexOf('/') >= 0) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_';
            if (!ok) return false;
        }
        return true;
    }
}
