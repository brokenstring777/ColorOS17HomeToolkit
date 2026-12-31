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

        System.out.println("DualFlexibleSpreadPolicy tests passed");
    }

    private static void assertEq(long expected, long actual, String msg) {
        if (expected != actual) {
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
