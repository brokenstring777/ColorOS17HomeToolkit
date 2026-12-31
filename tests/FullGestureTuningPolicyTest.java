package io.github.c17hometoolkit;

public final class FullGestureTuningPolicyTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) {
        // ---- 1. Sub-item 0: Gate 2 G-A (240ms) ----
        check(FullGestureTuningPolicy.GATE2_SCROLL_TARGET_DUR_MS == 240, "G-A target locked at 240ms");
        check(FullGestureTuningPolicy.shouldAccelerateGate2Scroll(true, true, false, false, 0, 500),
                "G-A allows portrait home mState=0 oldDur=500");
        check(FullGestureTuningPolicy.shouldAccelerateGate2Scroll(true, true, false, false, 0, 241),
                "G-A allows oldDur=241");
        check(!FullGestureTuningPolicy.shouldAccelerateGate2Scroll(true, true, false, false, 0, 240),
                "G-A skips oldDur==240");
        check(!FullGestureTuningPolicy.shouldAccelerateGate2Scroll(true, true, false, false, 0, 196),
                "G-A skips faster native 196ms scroll");
        check(!FullGestureTuningPolicy.shouldAccelerateGate2Scroll(true, true, false, false, 3, 500),
                "G-A strictly ignores mState=3 startScrollSpring");
        check(!FullGestureTuningPolicy.shouldAccelerateGate2Scroll(true, true, false, false, 1, 500),
                "G-A strictly ignores mState=1 fling");
        check(!FullGestureTuningPolicy.shouldAccelerateGate2Scroll(false, true, false, false, 0, 500),
                "G-A disabled when breaker tripped / enhance off");
        check(!FullGestureTuningPolicy.shouldAccelerateGate2Scroll(true, false, false, false, 0, 500),
                "G-A disabled for non-HOME targets");
        check(!FullGestureTuningPolicy.shouldAccelerateGate2Scroll(true, true, true, false, 0, 500),
                "G-A disabled when triggerSelectedType != 0 or inSelected");
        check(!FullGestureTuningPolicy.shouldAccelerateGate2Scroll(true, true, false, true, 0, 500),
                "G-A disabled in landscape");

        // Proportional start-time continuity
        long s0 = FullGestureTuningPolicy.scaledStartTimeMs(1000L, 1000L, 500, 240);
        check(s0 == 1000L, "elapsed=0 keeps startTime unchanged");
        long sHalf = FullGestureTuningPolicy.scaledStartTimeMs(1250L, 1000L, 500, 240);
        check(sHalf == 1130L, "elapsed=250/500 maps to 120/240 (1250-120=1130), got=" + sHalf);
        long sEnd = FullGestureTuningPolicy.scaledStartTimeMs(1600L, 1000L, 500, 240);
        check(sEnd == 1360L, "elapsed>=oldDur clamps to targetDur elapsed (1600-240=1360), got=" + sEnd);
        long sNeg = FullGestureTuningPolicy.scaledStartTimeMs(990L, 1000L, 500, 240);
        check(sNeg == 990L, "negative elapsed clamps cleanly to now");
        long sNoop = FullGestureTuningPolicy.scaledStartTimeMs(1100L, 1000L, 200, 240);
        check(sNoop == 1000L, "target>=oldDur leaves startTime untouched");

        FullGestureTuningPolicy.Gate2Plan planOk = FullGestureTuningPolicy.planGate2Scroll(
                true, true, false, false, 0, false, 500, 1000L, 1100L);
        check(planOk.apply && planOk.targetDurationMs == 240 && planOk.newStartTimeMs == 1052L,
                "planGate2Scroll exact proportional shift (100/500=48/240 -> 1100-48=1052)");
        FullGestureTuningPolicy.Gate2Plan planFin = FullGestureTuningPolicy.planGate2Scroll(
                true, true, false, false, 0, true, 500, 1000L, 1100L);
        check(!planFin.apply && "already_finished".equals(planFin.reason), "finished scroller skipped");
        FullGestureTuningPolicy.Gate2Plan planSt3 = FullGestureTuningPolicy.planGate2Scroll(
                true, true, false, false, 3, false, 500, 1000L, 1100L);
        check(!planSt3.apply && "state_3".equals(planSt3.reason), "mState=3 skipped");

        // ---- 2. Sub-item 1: Landscape ordinary home exit ----
        check(FullGestureTuningPolicy.shouldWaitVsyncAfterHomeAppeared(2, true, 0, false),
                "y1 waits VSync for Home leash in landscape normal exit");
        check(!FullGestureTuningPolicy.shouldWaitVsyncAfterHomeAppeared(1, true, 0, false),
                "y1 skips non-HOME activityType");
        check(!FullGestureTuningPolicy.shouldWaitVsyncAfterHomeAppeared(2, false, 0, false),
                "y1 skips when no landscape exit pending");
        check(!FullGestureTuningPolicy.shouldWaitVsyncAfterHomeAppeared(2, true, 2, false),
                "y1 skips when trigger panel selected");
        check(!FullGestureTuningPolicy.shouldWaitVsyncAfterHomeAppeared(2, true, 0, true),
                "y1 skips when inSelected=true");

        check(!FullGestureTuningPolicy.shouldFinishAfterVsync(0, 20_000_000L), "0 frames never finishes");
        check(!FullGestureTuningPolicy.shouldFinishAfterVsync(1, 5_000_000L), "1 frame <8.3ms waits another");
        check(FullGestureTuningPolicy.shouldFinishAfterVsync(1, 8_300_000L), "1 frame >=8.3ms finishes");
        check(FullGestureTuningPolicy.shouldFinishAfterVsync(2, 1_000_000L), "2 frames finishes (bounded wait)");

        check(FullGestureTuningPolicy.shouldTuneLandscapeExitCurve(
                true, true, "HOME", true, 0, false, true, 160L), "landscape 160ms eligible");
        check(!FullGestureTuningPolicy.shouldTuneLandscapeExitCurve(
                false, true, "HOME", true, 0, false, true, 160L), "breaker disables landscape curve");
        check(!FullGestureTuningPolicy.shouldTuneLandscapeExitCurve(
                true, true, "HOME", false, 0, false, true, 160L), "portrait never enters landscape curve");
        check(!FullGestureTuningPolicy.shouldTuneLandscapeExitCurve(
                true, true, "HOME", true, 1, false, true, 160L), "trigger selected excluded from landscape curve");
        check(!FullGestureTuningPolicy.shouldTuneLandscapeExitCurve(
                true, true, "HOME", true, 0, false, true, 250L), "out-of-window duration excluded");

        check(FullGestureTuningPolicy.landscapeExitInterpolation(0f) == 0f, "landscape curve f(0)=0");
        check(FullGestureTuningPolicy.landscapeExitInterpolation(1f) == 1f, "landscape curve f(1)=1");
        check(FullGestureTuningPolicy.landscapeExitInterpolation(Float.NaN) == 0f, "landscape curve NaN=0");
        float prevL = 0f;
        for (int i = 1; i <= 100; i++) {
            float f = i / 100f;
            float v = FullGestureTuningPolicy.landscapeExitInterpolation(f);
            check(v >= prevL - 1e-6f && v >= 0f && v <= 1f,
                    "landscape curve monotonic & bounded at " + f + " val=" + v);
            prevL = v;
        }
        float lMid = FullGestureTuningPolicy.landscapeExitInterpolation(0.5f);
        check(lMid > 0.50f && lMid < 0.70f, "landscape critically damped mid progress ~0.58, got=" + lMid);

        // ---- 3. Sub-item 2: Recents conservative M2-R1 ----
        check(FullGestureTuningPolicy.shouldCoordinateRecents(true, "RECENTS", 0, false, true),
                "Recents eligible in non-selected fallback gestural mode");
        check(!FullGestureTuningPolicy.shouldCoordinateRecents(true, "RECENTS", 3, false, true),
                "Recents excluded when trigger selected");
        check(!FullGestureTuningPolicy.shouldCoordinateRecents(true, "HOME", 0, false, true),
                "HOME not treated as Recents");
        check(FullGestureTuningPolicy.shouldKeepNativeRecentsCurve(
                FullGestureTuningPolicy.OSPRING_INTERPOLATOR_CLASS, 700L), "stacked OSpring kept");
        check(FullGestureTuningPolicy.shouldKeepNativeRecentsCurve(
                FullGestureTuningPolicy.OSPRING_INTERPOLATOR_CLASS, 340L), "tiled OSpring kept");
        check(FullGestureTuningPolicy.shouldInterruptClosingForRecents(true, "RECENTS", true),
                "active CLOSING interrupted when entering RECENTS");
        check(!FullGestureTuningPolicy.shouldInterruptClosingForRecents(true, "RECENTS", false),
                "inactive CLOSING needs no Recents interrupt");

        // ---- 4. Sub-item 3: Quick switch NEW_TASK / LAST_TASK ----
        check(FullGestureTuningPolicy.isQuickSwitchTarget("NEW_TASK"), "NEW_TASK recognized");
        check(FullGestureTuningPolicy.isQuickSwitchTarget("LAST_TASK"), "LAST_TASK recognized");
        check(!FullGestureTuningPolicy.isQuickSwitchTarget("HOME"), "HOME not quick switch");
        check(FullGestureTuningPolicy.shouldApplyQuickSwitchCurve(
                true, true, "NEW_TASK", 0, false, true, 480L,
                FullGestureTuningPolicy.DECELERATE_INTERPOLATOR_CLASS),
                "NEW_TASK 480ms DecelerateInterpolator eligible");
        check(FullGestureTuningPolicy.shouldApplyQuickSwitchCurve(
                true, true, "LAST_TASK", 0, false, true, 480L,
                FullGestureTuningPolicy.DECELERATE_INTERPOLATOR_CLASS),
                "LAST_TASK 480ms DecelerateInterpolator eligible");
        check(!FullGestureTuningPolicy.shouldApplyQuickSwitchCurve(
                false, true, "NEW_TASK", 0, false, true, 480L,
                FullGestureTuningPolicy.DECELERATE_INTERPOLATOR_CLASS),
                "breaker disables quick switch curve");
        check(!FullGestureTuningPolicy.shouldApplyQuickSwitchCurve(
                true, true, "NEW_TASK", 0, false, true, 300L,
                FullGestureTuningPolicy.DECELERATE_INTERPOLATOR_CLASS),
                "unexpected duration skipped");
        check(!FullGestureTuningPolicy.shouldApplyQuickSwitchCurve(
                true, true, "NEW_TASK", 0, false, true, 480L,
                FullGestureTuningPolicy.OSPRING_INTERPOLATOR_CLASS),
                "unexpected interpolator skipped");
        check(FullGestureTuningPolicy.shouldInterruptClosingForQuickSwitch(true, "NEW_TASK", true),
                "active CLOSING interrupted by NEW_TASK");
        check(FullGestureTuningPolicy.shouldInterruptClosingForQuickSwitch(true, "LAST_TASK", true),
                "active CLOSING interrupted by LAST_TASK");
        check(!FullGestureTuningPolicy.shouldInterruptClosingForQuickSwitch(true, "NEW_TASK", false),
                "inactive CLOSING needs no interrupt");

        check(FullGestureTuningPolicy.quickSwitchInterpolation(0f) == 0f, "quick switch f(0)=0");
        check(FullGestureTuningPolicy.quickSwitchInterpolation(1f) == 1f, "quick switch f(1)=1");
        check(FullGestureTuningPolicy.quickSwitchInterpolation(-0.1f) == 0f, "quick switch clamp low");
        check(FullGestureTuningPolicy.quickSwitchInterpolation(1.2f) == 1f, "quick switch clamp high");
        float prevQ = 0f;
        for (int i = 1; i <= 100; i++) {
            float f = i / 100f;
            float v = FullGestureTuningPolicy.quickSwitchInterpolation(f);
            check(v >= prevQ - 1e-6f && v >= 0f && v <= 1f,
                    "quick switch curve monotonic & bounded at " + f + " val=" + v);
            prevQ = v;
        }
        // Quick switch spring (k=325, zeta=0.94) must be noticeably crisper than quadratic DecelerateInterpolator.
        float qQuarter = FullGestureTuningPolicy.quickSwitchInterpolation(0.25f);
        float decelQuarter = 1f - (1f - 0.25f) * (1f - 0.25f); // 0.4375
        float qHalf = FullGestureTuningPolicy.quickSwitchInterpolation(0.50f);
        float decelHalf = 0.75f;
        check(qQuarter > decelQuarter + 0.10f, "quick switch crisper at 25%: " + qQuarter + " vs " + decelQuarter);
        check(qHalf > decelHalf + 0.10f, "quick switch crisper at 50%: " + qHalf + " vs " + decelHalf);

        System.out.println("FullGestureTuningPolicyTest: PASS (q25="
                + String.format(java.util.Locale.US, "%.3f", qQuarter)
                + ", q50=" + String.format(java.util.Locale.US, "%.3f", qHalf)
                + ", l50=" + String.format(java.util.Locale.US, "%.3f", lMid) + ")");
    }
}
