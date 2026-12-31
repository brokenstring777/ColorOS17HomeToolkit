package io.github.c17hometoolkit;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;

public final class DualFlexibleSpreadPolicyTest {
    private static final String NIAGARA = "bitpit.launcher";

    public static void main(String[] args) {
        // countOtherTaskIds edge cases
        assertEq(0, DualFlexibleSpreadPolicy.countOtherTaskIds(null, 100), "null keys");
        assertEq(0, DualFlexibleSpreadPolicy.countOtherTaskIds(Collections.emptyList(), 100), "empty keys");
        assertEq(0, DualFlexibleSpreadPolicy.countOtherTaskIds(Arrays.asList(100, -1, 0, "bad", null), 100), "only self/invalid");
        assertEq(1, DualFlexibleSpreadPolicy.countOtherTaskIds(Arrays.asList(100, 200), 100), "one other task");
        assertEq(2, DualFlexibleSpreadPolicy.countOtherTaskIds(new HashSet<>(Arrays.asList(100, 200, 300)), 100), "two other tasks");

        // shouldSpread positive cases: Niagara & other third-party HOME
        assertTrue(DualFlexibleSpreadPolicy.shouldSpread("PJZ110", 37, NIAGARA, true, 100, true, 1), "niagara dual");
        assertTrue(DualFlexibleSpreadPolicy.shouldSpread("PJZ110", 37, NIAGARA, true, 100, true, 2), "niagara triple");
        assertTrue(DualFlexibleSpreadPolicy.shouldSpread("PJZ110", 37, "other.launcher", true, 100, true, 1), "other 3p home");

        // shouldSpread negative cases: stock launcher, bad runtime, failed finish, single task, missing key
        assertFalse(DualFlexibleSpreadPolicy.shouldSpread("PJZ110", 37, "com.android.launcher", true, 100, true, 1), "stock home");
        assertFalse(DualFlexibleSpreadPolicy.shouldSpread("PJZ110", 37, "com.oppo.launcher", true, 100, true, 1), "stock alt home");
        assertFalse(DualFlexibleSpreadPolicy.shouldSpread("PJZ110", 37, null, true, 100, true, 1), "null home");
        assertFalse(DualFlexibleSpreadPolicy.shouldSpread("PJZ110", 37, "", true, 100, true, 1), "empty home");
        assertFalse(DualFlexibleSpreadPolicy.shouldSpread("PJZ110", 36, NIAGARA, true, 100, true, 1), "wrong sdk");
        assertFalse(DualFlexibleSpreadPolicy.shouldSpread("OTHER", 37, NIAGARA, true, 100, true, 1), "wrong model");
        assertFalse(DualFlexibleSpreadPolicy.shouldSpread("PJZ110", 37, NIAGARA, false, 100, true, 1), "failed finish");
        assertFalse(DualFlexibleSpreadPolicy.shouldSpread("PJZ110", 37, NIAGARA, true, 0, true, 1), "zero taskId");
        assertFalse(DualFlexibleSpreadPolicy.shouldSpread("PJZ110", 37, NIAGARA, true, -1, true, 1), "negative taskId");
        assertFalse(DualFlexibleSpreadPolicy.shouldSpread("PJZ110", 37, NIAGARA, true, 100, true, 0), "single mini window");
        assertTrue(DualFlexibleSpreadPolicy.shouldSpread("PJZ110", 37, NIAGARA, true, 100, false, 0), "missing key fallback");
        assertTrue(DualFlexibleSpreadPolicy.shouldSpread("PJZ110", 37, NIAGARA, true, 100, false, 1), "missing key fallback 2");
        assertFalse(DualFlexibleSpreadPolicy.shouldSpread("PJZ110", 37, "com.android.launcher", true, 100, false, 0), "stock home missing key");

        // delayMsForSpread
        assertEq(0L, DualFlexibleSpreadPolicy.delayMsForSpread(false), "no spread delay");
        assertEq(120L, DualFlexibleSpreadPolicy.delayMsForSpread(true), "spread delay");
        assertEq(12, DualFlexibleSpreadPolicy.HIDE_ZOOM_FLAG_TO_MINI, "flag 12");

        // Rotation constants and landscape gate.
        assertEq(420L, DualFlexibleSpreadPolicy.LANDSCAPE_SPREAD_DELAY_MS, "landscape delay 420ms");
        assertEq(-1, DualFlexibleSpreadPolicy.ROTATION_UNKNOWN, "rotation unknown");
        assertEq(0, DualFlexibleSpreadPolicy.ROTATION_0, "rotation 0");
        assertEq(1, DualFlexibleSpreadPolicy.ROTATION_90, "rotation 90");
        assertEq(2, DualFlexibleSpreadPolicy.ROTATION_180, "rotation 180");
        assertEq(3, DualFlexibleSpreadPolicy.ROTATION_270, "rotation 270");
        assertFalse(DualFlexibleSpreadPolicy.ALLOW_LANDSCAPE_SPREAD, "landscape spread stays disabled");
        assertFalse(DualFlexibleSpreadPolicy.isLandscapeRotation(DualFlexibleSpreadPolicy.ROTATION_UNKNOWN),
                "unknown rotation not landscape");
        assertFalse(DualFlexibleSpreadPolicy.isLandscapeRotation(DualFlexibleSpreadPolicy.ROTATION_0),
                "rotation 0 not landscape");
        assertTrue(DualFlexibleSpreadPolicy.isLandscapeRotation(DualFlexibleSpreadPolicy.ROTATION_90),
                "rotation 90 is landscape");
        assertFalse(DualFlexibleSpreadPolicy.isLandscapeRotation(DualFlexibleSpreadPolicy.ROTATION_180),
                "rotation 180 not landscape");
        assertTrue(DualFlexibleSpreadPolicy.isLandscapeRotation(DualFlexibleSpreadPolicy.ROTATION_270),
                "rotation 270 is landscape");

        // Portrait rotations allow multi-flexible spread with 120ms delay.
        DualFlexibleSpreadPolicy.SpreadDecision p0 = DualFlexibleSpreadPolicy.evaluateSpread(
                "PJZ110", 37, NIAGARA, true, 100, true, 1, true, DualFlexibleSpreadPolicy.ROTATION_0);
        assertTrue(p0.spread, "rotation 0 spread");
        assertEq(120L, p0.delayMs, "rotation 0 delay 120ms");
        assertEqStr("multi_flexible", p0.reason, "rotation 0 reason");

        DualFlexibleSpreadPolicy.SpreadDecision p180 = DualFlexibleSpreadPolicy.evaluateSpread(
                "PJZ110", 37, NIAGARA, true, 100, true, 1, true, DualFlexibleSpreadPolicy.ROTATION_180);
        assertTrue(p180.spread, "rotation 180 spread");
        assertEq(120L, p180.delayMs, "rotation 180 delay 120ms");
        assertEqStr("multi_flexible", p180.reason, "rotation 180 reason");

        // Landscape rotations are gated off with zero delay.
        DualFlexibleSpreadPolicy.SpreadDecision l90 = DualFlexibleSpreadPolicy.evaluateSpread(
                "PJZ110", 37, NIAGARA, true, 100, true, 1, true, DualFlexibleSpreadPolicy.ROTATION_90);
        assertFalse(l90.spread, "rotation 90 gated");
        assertEq(0L, l90.delayMs, "rotation 90 delay 0");
        assertEqStr("landscape_gated", l90.reason, "rotation 90 reason");

        DualFlexibleSpreadPolicy.SpreadDecision l270 = DualFlexibleSpreadPolicy.evaluateSpread(
                "PJZ110", 37, NIAGARA, true, 100, true, 1, true, DualFlexibleSpreadPolicy.ROTATION_270);
        assertFalse(l270.spread, "rotation 270 gated");
        assertEq(0L, l270.delayMs, "rotation 270 delay 0");
        assertEqStr("landscape_gated", l270.reason, "rotation 270 reason");

        // Unexpected list type is never spread even with another flexible task.
        DualFlexibleSpreadPolicy.SpreadDecision badList = DualFlexibleSpreadPolicy.evaluateSpread(
                "PJZ110", 37, NIAGARA, true, 100, true, 1, false, DualFlexibleSpreadPolicy.ROTATION_0);
        assertFalse(badList.spread, "hasKey with non-Map list blocked");
        assertEq(0L, badList.delayMs, "unexpected list delay 0");
        assertEqStr("unexpected_list_type", badList.reason, "unexpected list reason");

        // Single mini window -> single_flexible, no spread.
        DualFlexibleSpreadPolicy.SpreadDecision single = DualFlexibleSpreadPolicy.evaluateSpread(
                "PJZ110", 37, NIAGARA, true, 100, true, 0, true, DualFlexibleSpreadPolicy.ROTATION_0);
        assertFalse(single.spread, "single flexible blocked");
        assertEq(0L, single.delayMs, "single flexible delay 0");
        assertEqStr("single_flexible", single.reason, "single flexible reason");

        // Missing key fallback and earlier rejection reasons.
        DualFlexibleSpreadPolicy.SpreadDecision fallback = DualFlexibleSpreadPolicy.evaluateSpread(
                "PJZ110", 37, NIAGARA, true, 100, false, 0, true, DualFlexibleSpreadPolicy.ROTATION_0);
        assertTrue(fallback.spread, "missing key fallback spreads");
        assertEq(120L, fallback.delayMs, "missing key fallback delay 120ms");
        assertEqStr("missing_key_fallback", fallback.reason, "missing key reason");
        assertEqStr("raf_false", DualFlexibleSpreadPolicy.evaluateSpread(
                "PJZ110", 37, NIAGARA, false, 100, true, 1, true,
                DualFlexibleSpreadPolicy.ROTATION_0).reason, "raf_false reason");
        assertEqStr("runtime_mismatch", DualFlexibleSpreadPolicy.evaluateSpread(
                "OTHER", 37, NIAGARA, true, 100, true, 1, true,
                DualFlexibleSpreadPolicy.ROTATION_0).reason, "runtime_mismatch reason");
        assertEqStr("stock_or_empty_home", DualFlexibleSpreadPolicy.evaluateSpread(
                "PJZ110", 37, "com.android.launcher", true, 100, true, 1, true,
                DualFlexibleSpreadPolicy.ROTATION_0).reason, "stock_or_empty_home reason");
        assertEqStr("invalid_task_id", DualFlexibleSpreadPolicy.evaluateSpread(
                "PJZ110", 37, NIAGARA, true, 0, true, 1, true,
                DualFlexibleSpreadPolicy.ROTATION_0).reason, "invalid_task_id reason");

        // 9-arg backward-compatible overload.
        assertTrue(DualFlexibleSpreadPolicy.shouldSpread(
                "PJZ110", 37, NIAGARA, true, 100, true, 1, true, DualFlexibleSpreadPolicy.ROTATION_0),
                "9-arg shouldSpread portrait");
        assertFalse(DualFlexibleSpreadPolicy.shouldSpread(
                "PJZ110", 37, NIAGARA, true, 100, true, 1, true, DualFlexibleSpreadPolicy.ROTATION_90),
                "9-arg shouldSpread landscape gated");

        // Deferred landscape window boundaries.
        assertEq(2500L, DualFlexibleSpreadPolicy.LANDSCAPE_DEFERRED_WINDOW_MS, "deferred window 2500ms");
        assertFalse(DualFlexibleSpreadPolicy.isRecentLandscapeDeferred(0L, 500L), "deferred <= 0 (zero)");
        assertFalse(DualFlexibleSpreadPolicy.isRecentLandscapeDeferred(-1L, 500L), "deferred <= 0 (neg)");
        assertFalse(DualFlexibleSpreadPolicy.isRecentLandscapeDeferred(1000L, 999L), "deferred negative delta");
        assertTrue(DualFlexibleSpreadPolicy.isRecentLandscapeDeferred(1000L, 1000L), "deferred 0ms");
        assertTrue(DualFlexibleSpreadPolicy.isRecentLandscapeDeferred(1000L, 1517L), "deferred 517ms");
        assertTrue(DualFlexibleSpreadPolicy.isRecentLandscapeDeferred(1000L, 3500L), "deferred exact 2500ms");
        assertFalse(DualFlexibleSpreadPolicy.isRecentLandscapeDeferred(1000L, 3501L), "deferred 2501ms expired");

        // B2 A1 regression: Display.getRotation() already reverted to 0 while deferred_home fired 517ms ago.
        DualFlexibleSpreadPolicy.SpreadDecision defHit = DualFlexibleSpreadPolicy.evaluateSpread(
                "PJZ110", 37, NIAGARA, true, 100, true, 1, true,
                DualFlexibleSpreadPolicy.ROTATION_0, DualFlexibleSpreadPolicy.ROTATION_0, 1000L, 1517L);
        assertFalse(defHit.spread, "deferred_home gates rot=0");
        assertEq(0L, defHit.delayMs, "deferred_home delay 0");
        assertEqStr("landscape_gated", defHit.reason, "deferred_home reason");
        assertEqStr("deferred_home", defHit.landscapeSource, "deferred_home source");

        // Missing key fallback is also gated when deferred_home is active.
        DualFlexibleSpreadPolicy.SpreadDecision defMissingKey = DualFlexibleSpreadPolicy.evaluateSpread(
                "PJZ110", 37, NIAGARA, true, 100, false, 0, true,
                DualFlexibleSpreadPolicy.ROTATION_0, DualFlexibleSpreadPolicy.ROTATION_0, 1000L, 1517L);
        assertFalse(defMissingKey.spread, "deferred_home gates missing_key_fallback");
        assertEq(0L, defMissingKey.delayMs, "deferred_home missing_key delay 0");
        assertEqStr("landscape_gated", defMissingKey.reason, "deferred_home missing_key reason");
        assertEqStr("deferred_home", defMissingKey.landscapeSource, "deferred_home missing_key source");

        // Task 1 verified arg3 is Surface rotation (Lp39.a() -> B or A): raf_arg3 gates rot=0.
        DualFlexibleSpreadPolicy.SpreadDecision arg3Rot90 = DualFlexibleSpreadPolicy.evaluateSpread(
                "PJZ110", 37, NIAGARA, true, 100, true, 1, true,
                DualFlexibleSpreadPolicy.ROTATION_0, DualFlexibleSpreadPolicy.ROTATION_90, 0L, 1517L);
        assertFalse(arg3Rot90.spread, "raf_arg3=1 gates rot=0");
        assertEq(0L, arg3Rot90.delayMs, "raf_arg3=1 delay 0");
        assertEqStr("landscape_gated", arg3Rot90.reason, "raf_arg3=1 reason");
        assertEqStr("raf_arg3", arg3Rot90.landscapeSource, "raf_arg3=1 source");

        DualFlexibleSpreadPolicy.SpreadDecision arg3Rot270 = DualFlexibleSpreadPolicy.evaluateSpread(
                "PJZ110", 37, NIAGARA, true, 100, true, 1, true,
                DualFlexibleSpreadPolicy.ROTATION_0, DualFlexibleSpreadPolicy.ROTATION_270, 1000L, 1517L);
        assertFalse(arg3Rot270.spread, "raf_arg3=3 gates rot=0");
        assertEq(0L, arg3Rot270.delayMs, "raf_arg3=3 delay 0");
        assertEqStr("landscape_gated", arg3Rot270.reason, "raf_arg3=3 reason");
        assertEqStr("raf_arg3", arg3Rot270.landscapeSource, "raf_arg3=3 source priority");

        // Signal priority: display_rot takes precedence over raf_arg3 and deferred_home.
        DualFlexibleSpreadPolicy.SpreadDecision dispWin = DualFlexibleSpreadPolicy.evaluateSpread(
                "PJZ110", 37, NIAGARA, true, 100, true, 1, true,
                DualFlexibleSpreadPolicy.ROTATION_90, DualFlexibleSpreadPolicy.ROTATION_270, 1000L, 1517L);
        assertEqStr("display_rot", dispWin.landscapeSource, "display_rot priority");

        // Portrait with arg3=0 and no/expired deferred_home spreads normally.
        DualFlexibleSpreadPolicy.SpreadDecision portraitArg3Zero = DualFlexibleSpreadPolicy.evaluateSpread(
                "PJZ110", 37, NIAGARA, true, 100, true, 1, true,
                DualFlexibleSpreadPolicy.ROTATION_0, DualFlexibleSpreadPolicy.ROTATION_0, 1000L, 3501L);
        assertTrue(portraitArg3Zero.spread, "rot=0 arg3=0 expired deferred spreads");
        assertEq(120L, portraitArg3Zero.delayMs, "rot=0 arg3=0 delay 120ms");
        assertEqStr("multi_flexible", portraitArg3Zero.reason, "rot=0 arg3=0 reason");
        assertEqStr("none", portraitArg3Zero.landscapeSource, "rot=0 arg3=0 landSrc none");

        System.out.println("DualFlexibleSpreadPolicy tests passed");
    }

    private static void assertEq(long expected, long actual, String msg) {
        if (expected != actual) {
            throw new AssertionError(msg + ": expected " + expected + ", got " + actual);
        }
    }

    private static void assertEqStr(String expected, String actual, String msg) {
        if (!expected.equals(actual)) {
            throw new AssertionError(msg + ": expected " + expected + ", got " + actual);
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg + ": expected true");
    }

    private static void assertFalse(boolean cond, String msg) {
        if (cond) throw new AssertionError(msg + ": expected false");
    }
}
