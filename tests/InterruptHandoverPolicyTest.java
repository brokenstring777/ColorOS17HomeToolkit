package io.github.c17hometoolkit;

import java.util.Arrays;
import java.util.List;

/** Host JVM unit tests for {@link InterruptHandoverPolicy}. */
public final class InterruptHandoverPolicyTest {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void near(double actual, double expected, double eps, String msg) {
        if (Math.abs(actual - expected) > eps) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
        passed++;
    }

    public static void main(String[] args) {
        testMergeClassificationRc9Protocol();
        testSnapshotValidityAndStore();
        testAntiJumpBlending();
        testHomeLeashArbitration();
        testBoundedConcurrencyEviction();
        testFinishOnceGuard();
        testRetargetClosingToOpeningGuard();
        System.out.println("InterruptHandoverPolicyTest OK (" + passed + " assertions)");
    }

    private static void testMergeClassificationRc9Protocol() {
        check(InterruptHandoverPolicy.isRecentsTransition(1021, 0), "type=1021 is recents");
        check(InterruptHandoverPolicy.isRecentsTransition(1, 128), "flags&128 is recents");
        check(InterruptHandoverPolicy.isRecentsTransition(1021, 128), "type=1021 flags=128 is recents");
        check(!InterruptHandoverPolicy.isRecentsTransition(1, 0), "type=1 flags=0 non-recents");

        InterruptHandoverPolicy.MergeDecision r = InterruptHandoverPolicy.decideMerge(
                InterruptHandoverPolicy.MergeKind.MERGE, 1021, 128);
        check(r.action == InterruptHandoverPolicy.MergeAction.REJECT_YIELD_RECENTS, "recents merge yields");
        check(!r.applyMergeTx, "rc9: never apply mergeT");
        check(r.closeMergeTx, "rc9: close mergeT");
        check(r.releaseInfoSurfaces, "rc9: releaseAllSurfaces");
        check(!r.callMergeCb, "rc9: NEVER call mergeCb");
        check(!r.resetOpenLeash, "rc9: NEVER reset openLeash to full-screen square");
        check(r.resetHomeLeash, "reset homeLeash");
        check(r.removeIconLayer, "remove icon layer");
        check(r.callOwnFinishCb, "call own finishCb");
        check(r.captureHandoverSnapshot, "capture snapshot for adapter");

        InterruptHandoverPolicy.MergeDecision rf = InterruptHandoverPolicy.decideMerge(
                InterruptHandoverPolicy.MergeKind.MERGE, 3, 128);
        check(rf.action == InterruptHandoverPolicy.MergeAction.REJECT_YIELD_RECENTS, "flags=128 triggers yield");
        check(!rf.callMergeCb && !rf.applyMergeTx && !rf.resetOpenLeash, "flags=128 follows rc9");

        InterruptHandoverPolicy.MergeDecision tr = InterruptHandoverPolicy.decideMerge(
                InterruptHandoverPolicy.MergeKind.TAKEOVER, 1021, 0);
        check(tr.action == InterruptHandoverPolicy.MergeAction.REJECT_YIELD_RECENTS, "recents takeover yields");
        check(!tr.callMergeCb && !tr.applyMergeTx && !tr.resetOpenLeash, "recents takeover follows rc9");

        InterruptHandoverPolicy.MergeDecision nr = InterruptHandoverPolicy.decideMerge(
                InterruptHandoverPolicy.MergeKind.MERGE, 1, 0);
        check(nr.action == InterruptHandoverPolicy.MergeAction.CLEANUP_NON_RECENTS, "non-recents cleanup");
        check(!nr.applyMergeTx && nr.closeMergeTx && nr.releaseInfoSurfaces, "non-recents closes tx & info");
        check(!nr.callMergeCb && nr.resetOpenLeash && nr.callOwnFinishCb, "non-recents cleans up own leash");
        check(!nr.captureHandoverSnapshot, "non-recents skips handover snapshot");

        InterruptHandoverPolicy.MergeDecision cons = InterruptHandoverPolicy.decideMerge(
                InterruptHandoverPolicy.MergeKind.CONSUMED, 1021, 128);
        check(cons.action == InterruptHandoverPolicy.MergeAction.CLEANUP_NON_RECENTS, "consumed cleans up");
        check(!cons.closeMergeTx && !cons.releaseInfoSurfaces && cons.resetOpenLeash, "consumed no mergeT");

        InterruptHandoverPolicy.MergeDecision ab = InterruptHandoverPolicy.decideMerge(
                InterruptHandoverPolicy.MergeKind.ABORT, 0, 0);
        check(ab.action == InterruptHandoverPolicy.MergeAction.CLEANUP_NON_RECENTS, "abort cleans up");
        check(!ab.closeMergeTx && ab.callOwnFinishCb && ab.resetOpenLeash, "abort single-shot cleanup");
    }

    private static void testSnapshotValidityAndStore() {
        long t0 = 10_000L;
        InterruptHandoverPolicy.HandoverSnapshot s1 = new InterruptHandoverPolicy.HandoverSnapshot(
                101, 5L, "com.coloros.calculator/.Calculator", t0, 400L,
                100f, 200f, 1000f, 1800f, 88f, 1.0f,
                3200f, -4100f, 9000f, 8.2f, 1440f, 3168f, 133f, true);
        check(s1.isValidAt(t0), "valid at capture time");
        check(s1.isValidAt(t0 + 400L), "valid at exact TTL boundary");
        check(!s1.isValidAt(t0 + 401L), "expired past TTL");
        check(!s1.isValidAt(t0 - 1L), "invalid before capture time");
        check(s1.matches(101, 5L, t0 + 100L), "matches taskId+gen");
        check(!s1.matches(101, 6L, t0 + 100L), "rejects wrong gen");
        check(!s1.matches(102, 5L, t0 + 100L), "rejects wrong taskId");
        check(s1.matchesTask(101, t0 + 100L), "matches taskId only");

        InterruptHandoverPolicy.HandoverStore store = new InterruptHandoverPolicy.HandoverStore(4);
        for (int i = 1; i <= 5; i++) {
            InterruptHandoverPolicy.HandoverSnapshot s = new InterruptHandoverPolicy.HandoverSnapshot(
                    i, i * 10L, "pkg" + i + "/.Main", t0 + i, 400L,
                    50f, 100f, 800f, 1600f, 70f, 1.0f,
                    0f, 0f, 0f, 0f, 1440f, 3168f, 133f, false);
            store.put(s, t0 + i);
        }
        check(store.size() == 4, "store bounded at 4");
        check(store.peekValid(1, t0 + 10L) == null, "oldest task 1 evicted");
        check(store.peekValid(5, t0 + 10L) != null, "newest task 5 retained");
        check(!store.removeIfMatch(5, 999L), "removeIfMatch respects gen");
        check(store.removeIfMatch(5, 50L), "removeIfMatch removes exact gen");
        check(store.peekValid(5, t0 + 10L) == null, "removed task gone");
        check(store.peekValid(2, t0 + 450L) == null, "expired pruned on peek");
        check(store.size() == 0, "all expired entries pruned");

        // Degenerate rect ignored.
        InterruptHandoverPolicy.HandoverSnapshot bad = new InterruptHandoverPolicy.HandoverSnapshot(
                99, 1L, "x", t0, 400L, 10f, 10f, 10f, 10f, 0f, 1f, 0, 0, 0, 0, 1440, 3168, 133, false);
        store.put(bad, t0);
        check(store.size() == 0, "degenerate rect not stored");
    }

    private static void testAntiJumpBlending() {
        long t0 = 5_000L;
        InterruptHandoverPolicy.HandoverSnapshot s = new InterruptHandoverPolicy.HandoverSnapshot(
                7, 3L, "com.coloros.calculator/.Calculator", t0, 400L,
                100f, 200f, 900f, 1600f, 90f, 1.0f,
                1000f, -2000f, 5000f, 4f, 1440f, 3168f, 133f, true);

        near(InterruptHandoverPolicy.HANDOVER_BLEND_DURATION_MS, 160L, 0.0, "blend duration is 160ms");
        near(InterruptHandoverPolicy.blendWeight(0L, 160L), 0.0, 1e-6, "weight 0 at start");
        near(InterruptHandoverPolicy.blendWeight(16L, 160L), 0.028, 1e-6, "smoothstep u=0.1 exact");
        check(InterruptHandoverPolicy.blendWeight(16L, 160L) < 0.05, "smoothstep u=0.1 weight < 0.05");
        near(InterruptHandoverPolicy.blendWeight(80L, 160L), 0.5, 1e-6, "smoothstep u=0.5 midpoint");
        near(InterruptHandoverPolicy.blendWeight(144L, 160L), 0.972, 1e-6, "smoothstep u=0.9 exact");
        near(InterruptHandoverPolicy.blendWeight(160L, 160L), 1.0, 1e-6, "weight 1 at end");
        double prev = 0.0;
        for (int t = 8; t <= 160; t += 8) {
            double w = InterruptHandoverPolicy.blendWeight(t, 160L);
            check(w >= prev && w <= 1.0, "blendWeight monotonic at t=" + t);
            prev = w;
        }

        check(InterruptHandoverPolicy.shouldSuppressFullScreenJump(
                s, 0f, 0f, 1440f, 3168f, 0f, t0 + 16L, 160L), "full-screen square jump suppressed");
        check(!InterruptHandoverPolicy.shouldSuppressFullScreenJump(
                s, 105f, 205f, 905f, 1605f, 88f, t0 + 16L, 160L), "tiny delta not suppressed");
        check(!InterruptHandoverPolicy.shouldSuppressFullScreenJump(
                s, 0f, 0f, 1440f, 3168f, 0f, t0 + 170L, 160L), "past blend window not suppressed");

        float[] r0 = InterruptHandoverPolicy.blendRect(s, 0f, 0f, 1440f, 3168f, t0, 160L);
        near(r0[0], 100f, 0.01, "rect starts at snap left");
        near(r0[2], 900f, 0.01, "rect starts at snap right");
        float[] rm = InterruptHandoverPolicy.blendRect(s, 0f, 0f, 1440f, 3168f, t0 + 80L, 160L);
        near(rm[0], 50f, 0.01, "rect exact midpoint left");
        near(rm[2], 1170f, 0.01, "rect exact midpoint right");
        float[] r1 = InterruptHandoverPolicy.blendRect(s, 0f, 0f, 1440f, 3168f, t0 + 160L, 160L);
        near(r1[0], 0f, 0.01, "rect lands on incoming left");
        near(r1[2], 1440f, 0.01, "rect lands on incoming right");

        near(InterruptHandoverPolicy.blendCornerRadius(s, 0f, t0, 160L), 90f, 0.01, "corner starts at snap");
        float cm = InterruptHandoverPolicy.blendCornerRadius(s, 0f, t0 + 80L, 160L);
        near(cm, 45f, 0.01, "corner exact midpoint");
        near(InterruptHandoverPolicy.blendCornerRadius(s, 133f, t0 + 160L, 160L), 133f, 0.01, "corner lands");

        // Scale blend check.
        float sc0 = InterruptHandoverPolicy.blendScale(s, 1.0f, t0, 160L);
        near(sc0, 800f / 1440f, 0.001, "scale starts at snap width/fullW");
        float sc1 = InterruptHandoverPolicy.blendScale(s, 1.0f, t0 + 160L, 160L);
        near(sc1, 1.0f, 0.001, "scale lands on incoming");

        // Late-arriving first frame (t0 + 205ms, still within TTL=400ms) blends from blendStartMs.
        long lateStart = t0 + 205L;
        check(InterruptHandoverPolicy.shouldSuppressFullScreenJumpFromStart(
                s, lateStart, 0f, 0f, 1440f, 3168f, 0f, lateStart, 160L),
                "late first frame within TTL still suppresses full-screen jump");
        float[] lr0 = InterruptHandoverPolicy.blendRectFromStart(
                s, lateStart, 0f, 0f, 1440f, 3168f, lateStart, 160L);
        near(lr0[0], 100f, 0.01, "late blend starts smoothly at snap left");
        near(InterruptHandoverPolicy.blendCornerRadiusFromStart(
                s, lateStart, 0f, lateStart, 160L), 90f, 0.01, "late blend starts at snap corner");
        check(!InterruptHandoverPolicy.shouldSuppressFullScreenJumpFromStart(
                s, lateStart, 0f, 0f, 1440f, 3168f, 0f, t0 + 401L, 160L),
                "TTL expiration still stops late blend");
    }

    private static void testHomeLeashArbitration() {
        check(InterruptHandoverPolicy.canWriteHomeLeash(
                InterruptHandoverPolicy.HomeLeashOwner.M3_OPENING, true, false), "M3 owns during opening");
        check(!InterruptHandoverPolicy.canWriteHomeLeash(
                InterruptHandoverPolicy.HomeLeashOwner.M1_CLOSING, true, true), "M1 blocked while M3 opening");
        check(InterruptHandoverPolicy.canWriteHomeLeash(
                InterruptHandoverPolicy.HomeLeashOwner.M1_CLOSING, false, true), "M1 allowed when no opening");
        check(!InterruptHandoverPolicy.canWriteHomeLeash(
                InterruptHandoverPolicy.HomeLeashOwner.NONE, false, false), "NONE never writes");

        check(!InterruptHandoverPolicy.canM1ResetHomeLeash(true, 5L, 5L), "timeout blocked during M3 opening");
        check(!InterruptHandoverPolicy.canM1ResetHomeLeash(false, 6L, 5L), "stale seq timeout blocked");
        check(InterruptHandoverPolicy.canM1ResetHomeLeash(false, 5L, 5L), "current seq no opening allowed");
    }

    private static void testBoundedConcurrencyEviction() {
        InterruptHandoverPolicy.SessionMeta a = new InterruptHandoverPolicy.SessionMeta(10, 1L, 100L);
        InterruptHandoverPolicy.SessionMeta b = new InterruptHandoverPolicy.SessionMeta(20, 2L, 50L);
        InterruptHandoverPolicy.SessionMeta c = new InterruptHandoverPolicy.SessionMeta(30, 1L, 50L);
        InterruptHandoverPolicy.SessionMeta d = new InterruptHandoverPolicy.SessionMeta(40, 3L, 200L);
        InterruptHandoverPolicy.SessionMeta e = new InterruptHandoverPolicy.SessionMeta(50, 4L, 150L);

        List<InterruptHandoverPolicy.SessionMeta> evict =
                InterruptHandoverPolicy.selectEvictions(Arrays.asList(a, b, c, d, e), 3);
        check(evict.size() == 2, "evicts 2 oldest to fit maxAllowed=3");
        check(evict.get(0).taskId == 30, "tie-break by gen picks task 30 (gen=1) before 20 (gen=2)");
        check(evict.get(1).taskId == 20, "second oldest is task 20");

        check(InterruptHandoverPolicy.selectEvictions(Arrays.asList(a, b), 4).isEmpty(), "under cap no eviction");
    }

    private static void testFinishOnceGuard() {
        InterruptHandoverPolicy.FinishOnceGuard g = new InterruptHandoverPolicy.FinishOnceGuard();
        check(!g.isFinished(), "initially not finished");
        check(g.tryFinish("rc9_reject_yield_recents"), "first finish succeeds");
        check(!g.tryFinish("abort"), "second finish ignored");
        check(g.isFinished(), "stays finished");
        check("rc9_reject_yield_recents".equals(g.finishReason()), "preserves first reason");
    }

    private static void testRetargetClosingToOpeningGuard() {
        check(InterruptHandoverPolicy.shouldRetargetClosingToOpening(
                true, "com.coloros.calculator/.Calculator", "com.coloros.calculator/.Calculator",
                false, false), "matching active closing retargets");
        check(!InterruptHandoverPolicy.shouldRetargetClosingToOpening(
                true, "com.coloros.calculator/.Calculator", "com.coloros.calendar/.Main",
                false, false), "different component does not retarget");
        check(!InterruptHandoverPolicy.shouldRetargetClosingToOpening(
                true, "com.coloros.calculator/.Calculator", "com.coloros.calculator/.Calculator",
                true, false), "breaker blocks retarget");
        check(!InterruptHandoverPolicy.shouldRetargetClosingToOpening(
                true, "com.coloros.calculator/.Calculator", "com.coloros.calculator/.Calculator",
                false, true), "trigger panel blocks retarget");
    }
}
