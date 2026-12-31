package io.github.c17hometoolkit;

public class AutoPipHomePolicyTest {
    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void assertFalse(boolean cond, String msg) {
        if (cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) {
        // Repro case: YouTube playing video (isAutoPip=true) swiped to floating window / split.
        assertTrue(AutoPipHomePolicy.shouldForceHomeLaunch(true, true, 1, true),
                "auto-PiP fallback entering selectedType=1 must force Home launch");
        assertTrue(AutoPipHomePolicy.shouldForceHomeLaunch(true, true, 2, true),
                "auto-PiP fallback entering selectedType=2 must force Home launch");
        assertTrue(AutoPipHomePolicy.shouldForceHomeLaunch(true, true, 3, true),
                "auto-PiP fallback entering selectedType=3 must force Home launch");
        assertTrue(AutoPipHomePolicy.shouldForceHomeLaunch(true, true, 0, true),
                "auto-PiP fallback with inSelected=true must force Home launch");
        assertTrue(AutoPipHomePolicy.shouldForceHomeLaunch(true, true, 1, false),
                "auto-PiP fallback with selectedType=1 must force Home launch even if static flag cleared");

        // Negative: normal swipe-to-Home preserves native auto-PiP deferral.
        assertFalse(AutoPipHomePolicy.shouldForceHomeLaunch(true, true, 0, false),
                "normal auto-PiP swipe-to-Home must keep native deferral");

        // Negative: capsule target continues into lp3.x(), preserve native auto-PiP deferral.
        assertFalse(AutoPipHomePolicy.shouldForceHomeLaunch(true, true, AutoPipHomePolicy.SELECTED_TYPE_CAPSULE, true),
                "capsule target must keep native auto-PiP deferral");

        // Negative: non-auto-PiP apps already launch Home natively.
        assertFalse(AutoPipHomePolicy.shouldForceHomeLaunch(true, false, 1, true),
                "non-auto-PiP swipe must not be altered");

        // Negative: stock Launcher handler must never be touched.
        assertFalse(AutoPipHomePolicy.shouldForceHomeLaunch(false, true, 1, true),
                "stock Launcher handler must not be touched");

        System.out.println("AutoPipHomePolicyTest: ALL PASSED");
    }
}
