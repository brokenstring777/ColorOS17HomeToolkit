package io.github.c17hometoolkit;

public final class AppStartConfirmPolicyTest {
    public static void main(String[] args) {
        String[] real = {
            "com.android.server.wm.ActivityRecord",
            "android.content.pm.ActivityInfo",
            "android.content.Intent",
            "int", "int", "java.lang.String",
            "android.app.ActivityOptions",
            "android.os.ProfilerInfo",
            "boolean"
        };
        check(AppStartConfirmPolicy.isSupportedSignature(real), "verified PJZ110 9-arg signature accepted");
        check(AppStartConfirmPolicy.isSupportedSignature(real) && real.length == AppStartConfirmPolicy.EXPECTED_ARG_COUNT,
                "expected arg count constant aligned");
        check("java.lang.String".equals(real[AppStartConfirmPolicy.ARG_CALLER_PACKAGE]), "caller package index 5");

        check(!AppStartConfirmPolicy.isSupportedSignature(null), "null rejected");
        String[] eightArgs = java.util.Arrays.copyOf(real, 8);
        check(!AppStartConfirmPolicy.isSupportedSignature(eightArgs), "8-arg overload rejected");
        String[] wrongPkg = real.clone();
        wrongPkg[5] = "int";
        check(!AppStartConfirmPolicy.isSupportedSignature(wrongPkg), "non-String callerPkg rejected");
        String[] primitiveRec = real.clone();
        primitiveRec[0] = "int";
        check(!AppStartConfirmPolicy.isSupportedSignature(primitiveRec), "primitive arg0 rejected");

        check(AppStartConfirmPolicy.looksLikePackage("bitpit.launcher"), "niagara package accepted");
        check(AppStartConfirmPolicy.looksLikePackage("com.android.launcher"), "stock launcher accepted");
        check(!AppStartConfirmPolicy.looksLikePackage("?"), "unknown placeholder rejected");
        check(!AppStartConfirmPolicy.looksLikePackage(""), "empty rejected");
        check(!AppStartConfirmPolicy.looksLikePackage("not a package"), "spaces rejected");
        check(!AppStartConfirmPolicy.looksLikePackage("foo/bar"), "slash rejected");
        System.out.println("AppStartConfirmPolicyTest passed");
    }

    private static void check(boolean cond, String message) {
        if (!cond) throw new AssertionError(message);
    }
}