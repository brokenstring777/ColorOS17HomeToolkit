package io.github.c17hometoolkit;

/** Host JVM unit tests for {@link LaunchBridgePolicy}. */
public final class LaunchBridgePolicyTest {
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
        testLaunchFilter();
        testIconRectValidation();
        testServerAdmissionTtlAndDedupe();
        testServerPrecheckAndForget();
        testPendingLaunchStore();
        testSingleShotGateAndFallback();
        testIconScaleAndCornerEstimation();
        testWindowCornerClamp();
        testEnvelopesAndRatioSmoothing();
        testLaunchSettleThresholds();
        testTopScrimSuppressionPolicy();
        System.out.println("LaunchBridgePolicyTest OK (" + passed + " assertions)");
    }

    private static void testLaunchFilter() {
        // isIntent=false (LauncherApps.startMainActivity) allowed.
        LaunchBridgePolicy.FilterResult r1 = LaunchBridgePolicy.evaluateLaunchFilter(
                true, false, false, null, 0,
                "com.coloros.filemanager", "com.coloros.filemanager.MainActivity",
                false, 0, false, true);
        check(r1.allowed && "ok".equals(r1.reason), "isIntent=false app allowed");

        // isIntent=true with regular ACTION_MAIN explicit non-launcher component allowed.
        LaunchBridgePolicy.FilterResult r2 = LaunchBridgePolicy.evaluateLaunchFilter(
                true, true, false, LaunchBridgePolicy.ACTION_MAIN, 0,
                "com.coloros.calculator", "com.coloros.calculator.Calculator",
                false, 1, false, true);
        check(r2.allowed, "isIntent=true ACTION_MAIN allowed");

        // isIntent=true with non-MAIN action denied.
        check(!LaunchBridgePolicy.evaluateLaunchFilter(
                true, true, false, "android.intent.action.VIEW", 0,
                "com.coloros.calculator", "com.coloros.calculator.Calculator",
                false, 0, false, true).allowed, "isIntent=true ACTION_VIEW denied");

        // Self & stock launcher excluded.
        check(!LaunchBridgePolicy.evaluateLaunchFilter(
                true, false, false, null, 0,
                "bitpit.launcher", "bitpit.launcher.settings.SettingsActivity",
                false, 0, false, true).allowed, "bitpit.launcher denied");
        check(!LaunchBridgePolicy.evaluateLaunchFilter(
                true, true, false, LaunchBridgePolicy.ACTION_MAIN, 0,
                "com.android.launcher", "com.android.launcher.Launcher",
                false, 0, false, true).allowed, "com.android.launcher denied");
        check(!LaunchBridgePolicy.evaluateLaunchFilter(
                true, false, false, null, 0,
                "com.oppo.launcher", "com.oppo.launcher.Launcher",
                false, 0, false, true).allowed, "com.oppo.launcher denied");

        // Chooser / permission / adjacent / launchBounds / multi-window / non-main / shortcut / special opts.
        check(!LaunchBridgePolicy.evaluateLaunchFilter(
                true, true, false, LaunchBridgePolicy.ACTION_CHOOSER, 0,
                "com.example.app", "com.example.Main", false, 0, false, true).allowed, "chooser denied");
        check(!LaunchBridgePolicy.evaluateLaunchFilter(
                true, true, false, LaunchBridgePolicy.ACTION_MAIN, 0,
                "com.android.permissioncontroller", "com.android.permissioncontroller.Grant",
                false, 0, false, true).allowed, "permission controller denied");
        check(!LaunchBridgePolicy.evaluateLaunchFilter(
                true, true, false, LaunchBridgePolicy.ACTION_MAIN, LaunchBridgePolicy.FLAG_ACTIVITY_LAUNCH_ADJACENT,
                "com.coloros.calculator", "com.coloros.calculator.Calculator",
                false, 0, false, true).allowed, "LAUNCH_ADJACENT denied");
        check(!LaunchBridgePolicy.evaluateLaunchFilter(
                true, false, false, null, 0,
                "com.coloros.calculator", "com.coloros.calculator.Calculator",
                true, 0, false, true).allowed, "non-empty launchBounds denied");
        check(!LaunchBridgePolicy.evaluateLaunchFilter(
                true, false, false, null, 0,
                "com.coloros.calculator", "com.coloros.calculator.Calculator",
                false, 5, false, true).allowed, "freeform/split windowingMode denied");
        check(!LaunchBridgePolicy.evaluateLaunchFilter(
                false, false, false, null, 0,
                "com.coloros.calculator", "com.coloros.calculator.Calculator",
                false, 0, false, true).allowed, "non-main thread denied");
        check(!LaunchBridgePolicy.evaluateLaunchFilter(
                true, false, true, null, 0,
                "com.coloros.calculator", "com.coloros.calculator.Calculator",
                false, 0, false, true).allowed, "shortcut denied");
        check(!LaunchBridgePolicy.evaluateLaunchFilter(
                true, false, false, null, 0,
                "com.coloros.calculator", "com.coloros.calculator.Calculator",
                false, 0, true, true).allowed, "special options denied");
        check(!LaunchBridgePolicy.evaluateLaunchFilter(
                true, false, false, null, 0,
                "com.coloros.calculator", "com.coloros.calculator.Calculator",
                false, 0, false, false).allowed, "invalid icon rect denied");

        check(!LaunchBridgePolicy.isSafeServerTarget("com.android.launcher", "com.android.launcher.Launcher"),
                "server forbids stock launcher");
        check(!LaunchBridgePolicy.isSafeServerTarget("bitpit.launcher", "bitpit.launcher.ui.HomeActivity"),
                "server forbids niagara");
        check(LaunchBridgePolicy.isSafeServerTarget("com.coloros.calculator", "com.coloros.calculator.Calculator"),
                "server allows calculator");
    }

    private static void testIconRectValidation() {
        check(LaunchBridgePolicy.isValidIconRect(184f, 2050f, 352f, 2218f, 1440, 3168),
                "168x168 icon rect valid");
        check(!LaunchBridgePolicy.isValidIconRect(160f, 2026f, 1208f, 2242f, 1440, 3168),
                "1048x216 full row rect rejected");
        check(!LaunchBridgePolicy.isValidIconRect(0f, 0f, 10f, 10f, 1440, 3168),
                "tiny rect rejected");
        check(!LaunchBridgePolicy.isValidIconRect(-300f, 100f, -100f, 300f, 1440, 3168),
                "offscreen rect rejected");
    }

    private static void testServerAdmissionTtlAndDedupe() {
        // Hard TTL cap refuses values > 38ms.
        LaunchBridgePolicy.ServerAdmissionTracker tracker =
                new LaunchBridgePolicy.ServerAdmissionTracker(500_000_000L, 150_000_000L);
        check(tracker.ttlNs() == 38_000_000L, "TTL hard capped at 38ms");

        long t0 = 1_000_000_000L;
        LaunchBridgePolicy.AdmissionResult ok = tracker.admit(
                10481, 10481, false, t0, t0 + 2_000_000L,
                "com.coloros.calculator", "com.coloros.calculator.Calculator");
        check(ok.admitted && LaunchBridgePolicy.STATUS_OK.equals(ok.status), "fresh authed click admitted");

        // Unauthorized UID rejected.
        LaunchBridgePolicy.AdmissionResult unauth = tracker.admit(
                2000, 10481, false, t0, t0 + 1_000_000L,
                "com.coloros.calendar", "com.coloros.calendar.Main");
        check(!unauth.admitted && LaunchBridgePolicy.STATUS_UNAUTH_UID.equals(unauth.status), "wrong uid rejected");

        // Circuit breaker tripped rejected.
        LaunchBridgePolicy.AdmissionResult brk = tracker.admit(
                10481, 10481, true, t0, t0 + 1_000_000L,
                "com.coloros.calendar", "com.coloros.calendar.Main");
        check(!brk.admitted && LaunchBridgePolicy.STATUS_BREAKER_TRIPPED.equals(brk.status), "breaker rejected");

        // Boundary: exact 38ms allowed for a new component, 38ms+1ns rejected as stale_expired.
        LaunchBridgePolicy.AdmissionResult exact38 = tracker.admit(
                10481, 10481, false, t0, t0 + 38_000_000L,
                "com.coloros.calendar", "com.coloros.calendar.Main");
        check(exact38.admitted, "exact 38ms allowed");

        LaunchBridgePolicy.AdmissionResult over38 = tracker.admit(
                10481, 10481, false, t0, t0 + 38_000_001L,
                "com.coloros.alarmclock", "com.coloros.alarmclock.Main");
        check(!over38.admitted && LaunchBridgePolicy.STATUS_STALE_EXPIRED.equals(over38.status),
                "38ms+1ns rejected stale_expired");

        // Simulate T2-DEAD late IPC arriving 1.715s after force-stop restart.
        LaunchBridgePolicy.AdmissionResult late17s = tracker.admit(
                10481, 10481, false, t0, t0 + 1_715_866_000L,
                "com.coloros.calculator", "com.coloros.calculator.Calculator");
        check(!late17s.admitted && LaunchBridgePolicy.STATUS_STALE_EXPIRED.equals(late17s.status),
                "1.7s late IPC blocked");

        // Same component within 150ms dedupe window rejected.
        LaunchBridgePolicy.AdmissionResult dup = tracker.admit(
                10481, 10481, false, t0 + 50_000_000L, t0 + 52_000_000L,
                "com.coloros.calculator", "com.coloros.calculator.Calculator");
        check(!dup.admitted && LaunchBridgePolicy.STATUS_DUPLICATE.equals(dup.status),
                "same component within 150ms deduplicated");

        // Same component after 150ms dedupe window allowed with new click timestamp.
        LaunchBridgePolicy.AdmissionResult freshAgain = tracker.admit(
                10481, 10481, false, t0 + 200_000_000L, t0 + 202_000_000L,
                "com.coloros.calculator", "com.coloros.calculator.Calculator");
        check(freshAgain.admitted, "same component after 150ms allowed");

        // Future timestamp rejected.
        LaunchBridgePolicy.AdmissionResult future = tracker.admit(
                10481, 10481, false, t0 + 10_000_000L, t0,
                "com.coloros.filemanager", "com.coloros.filemanager.Main");
        check(!future.admitted && LaunchBridgePolicy.STATUS_INVALID_TS.equals(future.status), "future ts rejected");
    }

    private static void testServerPrecheckAndForget() {
        LaunchBridgePolicy.ServerAdmissionTracker tracker = new LaunchBridgePolicy.ServerAdmissionTracker();
        check(LaunchBridgePolicy.STATUS_UNAUTH_UID.equals(tracker.precheck(0, 0, false)),
                "precheck missing home uid");
        check(LaunchBridgePolicy.STATUS_UNAUTH_UID.equals(tracker.precheck(2000, 10481, false)),
                "precheck wrong uid");
        check(LaunchBridgePolicy.STATUS_BREAKER_TRIPPED.equals(tracker.precheck(10481, 10481, true)),
                "precheck breaker tripped");
        check(tracker.precheck(10481, 10481, false) == null, "precheck normal pass");

        long click = 1_000_000_000L;
        String pkg = "com.coloros.calculator";
        String cls = "com.coloros.calculator.Calculator";
        LaunchBridgePolicy.AdmissionResult ok = tracker.admit(
                10481, 10481, false, click, click + 2_000_000L, pkg, cls);
        check(ok.admitted, "initial admit ok");

        // Wrong click timestamp must not evict another click's dedupe entry.
        tracker.forgetIfSame(pkg, cls, click + 1L);
        LaunchBridgePolicy.AdmissionResult dup = tracker.admit(
                10481, 10481, false, click, click + 3_000_000L, pkg, cls);
        check(!dup.admitted && LaunchBridgePolicy.STATUS_DUPLICATE.equals(dup.status),
                "wrong timestamp rollback keeps dedupe entry");

        // Exact rollback clears only this click so a retry is admitted.
        tracker.forgetIfSame(pkg, cls, click);
        LaunchBridgePolicy.AdmissionResult retry = tracker.admit(
                10481, 10481, false, click, click + 4_000_000L, pkg, cls);
        check(retry.admitted, "exact timestamp rollback allows retry");
    }

    private static void testPendingLaunchStore() {
        check(LaunchBridgePolicy.MAX_PENDING_LAUNCHES == 4, "MAX_PENDING_LAUNCHES=4");
        check(LaunchBridgePolicy.PENDING_LAUNCH_TTL_NS == 1_500_000_000L, "PENDING_LAUNCH_TTL_NS=1.5s");
        check("exact".equals(LaunchBridgePolicy.MATCH_EXACT), "MATCH_EXACT");
        check("pkg_fallback".equals(LaunchBridgePolicy.MATCH_PKG_FALLBACK), "MATCH_PKG_FALLBACK");
        check("none".equals(LaunchBridgePolicy.MATCH_NONE), "MATCH_NONE");

        LaunchBridgePolicy.PendingLaunchStore<String> store =
                new LaunchBridgePolicy.PendingLaunchStore<>(
                        LaunchBridgePolicy.MAX_PENDING_LAUNCHES,
                        LaunchBridgePolicy.PENDING_LAUNCH_TTL_NS);

        // Invalid arguments rejected.
        check(!store.put(null, "C", 100L, "p"), "null pkg rejected");
        check(!store.put("", "C", 100L, "p"), "empty pkg rejected");
        check(!store.put("P", null, 100L, "p"), "null cls rejected");
        check(!store.put("P", "", 100L, "p"), "empty cls rejected");
        check(!store.put("P", "C", 100L, null), "null payload rejected");
        LaunchBridgePolicy.PendingMatch<String> empty = store.consumeBestMatch("P", "C", 200L);
        check(empty.payload == null && LaunchBridgePolicy.MATCH_NONE.equals(empty.mode),
                "empty store returns none");
        check(LaunchBridgePolicy.PendingMatch.none().payload == null
                && LaunchBridgePolicy.MATCH_NONE.equals(LaunchBridgePolicy.PendingMatch.none().mode),
                "PendingMatch.none()");

        // A/B interleaved out-of-order exact consumption.
        check(store.put("pA", "cA1", 100L, "A1"), "put A1");
        check(store.put("pB", "cB1", 200L, "B1"), "put B1");
        check(store.put("pA", "cA2", 300L, "A2"), "put A2");
        LaunchBridgePolicy.PendingMatch<String> a2 = store.consumeBestMatch("pA", "cA2", 350L);
        check("A2".equals(a2.payload) && LaunchBridgePolicy.MATCH_EXACT.equals(a2.mode), "exact A2");
        LaunchBridgePolicy.PendingMatch<String> b1 = store.consumeBestMatch("pB", "cB1", 360L);
        check("B1".equals(b1.payload) && LaunchBridgePolicy.MATCH_EXACT.equals(b1.mode), "exact B1");
        LaunchBridgePolicy.PendingMatch<String> a1 = store.consumeBestMatch("pA", "cA1", 370L);
        check("A1".equals(a1.payload) && LaunchBridgePolicy.MATCH_EXACT.equals(a1.mode), "exact A1");

        // Miss must not drop existing entries.
        check(store.put("pA", "cA", 100L, "A1"), "put A1 again");
        check(store.consumeBestMatch("pZ", "cZ", 110L).mode.equals(LaunchBridgePolicy.MATCH_NONE),
                "miss returns none");
        check("A1".equals(store.consumeBestMatch("pA", "cA", 120L).payload), "entry survives miss");

        // Same-package FIFO pkg_fallback.
        check(store.put("pA", "c1", 100L, "A1"), "put c1");
        check(store.put("pA", "c2", 200L, "A2"), "put c2");
        LaunchBridgePolicy.PendingMatch<String> fb1 = store.consumeBestMatch("pA", "cUnknown", 250L);
        check("A1".equals(fb1.payload) && LaunchBridgePolicy.MATCH_PKG_FALLBACK.equals(fb1.mode),
                "FIFO pkg_fallback first");
        LaunchBridgePolicy.PendingMatch<String> fb2 = store.consumeBestMatch("pA", "cUnknown", 260L);
        check("A2".equals(fb2.payload) && LaunchBridgePolicy.MATCH_PKG_FALLBACK.equals(fb2.mode),
                "FIFO pkg_fallback second");
        check(LaunchBridgePolicy.MATCH_NONE.equals(store.consumeBestMatch("pA", "cUnknown", 270L).mode),
                "FIFO exhausted");

        // admitted > now entries are skipped, never deleted.
        check(store.put("pF", "cF", 500L, "F"), "put future exact");
        check(store.consumeBestMatch("pF", "cF", 400L).mode.equals(LaunchBridgePolicy.MATCH_NONE),
                "future exact skipped");
        check("F".equals(store.consumeBestMatch("pF", "cF", 500L).payload), "future exact survives");
        check(store.put("pB", "cOld", 100L, "O"), "put old B");
        check(store.put("pB", "cFuture", 500L, "F2"), "put future B");
        LaunchBridgePolicy.PendingMatch<String> fbOld = store.consumeBestMatch("pB", "cMissing", 400L);
        check("O".equals(fbOld.payload) && LaunchBridgePolicy.MATCH_PKG_FALLBACK.equals(fbOld.mode),
                "fallback skips future B");
        check("F2".equals(store.consumeBestMatch("pB", "cFuture", 500L).payload), "future B survives");

        // Out-of-order older timestamp insertion evicts itself, never newer entries.
        check(store.put("p1", "c1", 100L, "N1"), "put N1");
        check(store.put("p2", "c2", 200L, "N2"), "put N2");
        check(store.put("p3", "c3", 300L, "N3"), "put N3");
        check(store.put("p4", "c4", 400L, "N4"), "put N4");
        check(store.put("p0", "c0", 50L, "OLD"), "put older OLD");
        check(LaunchBridgePolicy.MATCH_NONE.equals(store.consumeBestMatch("p0", "c0", 600L).mode),
                "oldest OLD evicted");
        check("N1".equals(store.consumeBestMatch("p1", "c1", 600L).payload), "N1 survives");
        check("N2".equals(store.consumeBestMatch("p2", "c2", 600L).payload), "N2 survives");
        check("N3".equals(store.consumeBestMatch("p3", "c3", 600L).payload), "N3 survives");
        check("N4".equals(store.consumeBestMatch("p4", "c4", 600L).payload), "N4 survives");

        // Refreshing the same key updates its admitted timestamp.
        check(store.put("pR", "cR", 100L, "v1"), "put v1");
        check(store.put("pR", "cR", 200L, "v2"), "put v2");
        check(LaunchBridgePolicy.MATCH_NONE.equals(store.consumeBestMatch("pR", "cR", 150L).mode),
                "refreshed key not consumable before new admit time");
        check("v2".equals(store.consumeBestMatch("pR", "cR", 200L).payload), "refreshed key returns v2");

        // Capacity 4: 5th distinct entry evicts oldest admittedElapsedNs.
        check(store.put("q1", "c1", 100L, "Q1"), "put Q1");
        check(store.put("q2", "c2", 200L, "Q2"), "put Q2");
        check(store.put("q3", "c3", 300L, "Q3"), "put Q3");
        check(store.put("q4", "c4", 400L, "Q4"), "put Q4");
        check(store.put("q5", "c5", 500L, "Q5"), "put Q5");
        check(LaunchBridgePolicy.MATCH_NONE.equals(store.consumeBestMatch("q1", "c1", 600L).mode),
                "oldest Q1 evicted at capacity 4");
        check("Q2".equals(store.consumeBestMatch("q2", "c2", 600L).payload), "Q2 kept");
        check("Q3".equals(store.consumeBestMatch("q3", "c3", 600L).payload), "Q3 kept");
        check("Q4".equals(store.consumeBestMatch("q4", "c4", 600L).payload), "Q4 kept");
        check("Q5".equals(store.consumeBestMatch("q5", "c5", 600L).payload), "Q5 kept");

        // removeIfSame matches by reference identity only.
        check(store.put("pX", "cX", 100L, "v1"), "put X v1");
        check(store.put("pX", "cX", 200L, "v2"), "put X v2");
        check(!store.removeIfSame("pX", "cX", "v1"), "old reference rollback rejected");
        check(!store.removeIfSame("pX", "cX", new String("v2")), "equal but different reference rejected");
        check(store.removeIfSame("pX", "cX", "v2"), "same reference rollback accepted");
        check(LaunchBridgePolicy.MATCH_NONE.equals(store.consumeBestMatch("pX", "cX", 300L).mode),
                "rollback removed entry");

        // Exact TTL boundary and TTL+1ns expiry.
        LaunchBridgePolicy.PendingLaunchStore<String> ttlStore =
                new LaunchBridgePolicy.PendingLaunchStore<>(4, LaunchBridgePolicy.PENDING_LAUNCH_TTL_NS);
        long base = 1_000L;
        check(ttlStore.put("pT", "cT", base, "T"), "put TTL entry");
        check("T".equals(ttlStore.consumeBestMatch("pT", "cT",
                base + LaunchBridgePolicy.PENDING_LAUNCH_TTL_NS).payload),
                "exact TTL boundary still valid");
        check(ttlStore.put("pT", "cT", base, "T2"), "put TTL+1 entry");
        check(LaunchBridgePolicy.MATCH_NONE.equals(ttlStore.consumeBestMatch("pT", "cT",
                base + LaunchBridgePolicy.PENDING_LAUNCH_TTL_NS + 1L).mode),
                "TTL+1ns expired");
    }

    private static void testSingleShotGateAndFallback() {
        LaunchBridgePolicy.SingleShotGate g1 = new LaunchBridgePolicy.SingleShotGate();
        check(g1.tryAcquireRemote(), "remote wins first");
        check(!g1.tryAcquireLocal(), "local blocked after remote");
        check(g1.isRemote() && !g1.isLocal() && g1.isDecided(), "gate state remote");

        LaunchBridgePolicy.SingleShotGate g2 = new LaunchBridgePolicy.SingleShotGate();
        check(g2.tryAcquireLocal(), "local wins first");
        check(!g2.tryAcquireRemote(), "remote blocked after local");
        check(g2.isLocal() && !g2.isRemote(), "gate state local");

        check(!LaunchBridgePolicy.shouldFallbackToLocal(LaunchBridgePolicy.STATUS_OK, false, false), "ok no fallback");
        check(!LaunchBridgePolicy.shouldFallbackToLocal(LaunchBridgePolicy.STATUS_DUPLICATE, false, false), "dup no double launch");
        check(LaunchBridgePolicy.shouldFallbackToLocal(LaunchBridgePolicy.STATUS_STALE_EXPIRED, false, false), "stale falls back");
        check(LaunchBridgePolicy.shouldFallbackToLocal(LaunchBridgePolicy.STATUS_BREAKER_TRIPPED, false, false), "breaker falls back");
        check(LaunchBridgePolicy.shouldFallbackToLocal(LaunchBridgePolicy.STATUS_UNAUTH_UID, false, false), "unauth falls back");
        check(LaunchBridgePolicy.shouldFallbackToLocal(LaunchBridgePolicy.STATUS_OK, true, false), "timeout always falls back");
        check(LaunchBridgePolicy.shouldFallbackToLocal(LaunchBridgePolicy.STATUS_OK, false, true), "exception always falls back");
    }

    private static void testIconScaleAndCornerEstimation() {
        int[] keep = LaunchBridgePolicy.computeIconScaleDim(168, 168);
        check(keep[0] == 168 && keep[1] == 168, "168 preserved");
        int[] down = LaunchBridgePolicy.computeIconScaleDim(420, 210);
        check(down[0] == 210 && down[1] == 105, "420x210 scaled to 210x105");
        int[] tall = LaunchBridgePolicy.computeIconScaleDim(200, 400);
        check(tall[0] == 105 && tall[1] == 210, "200x400 scaled to 105x210");

        // Transparent wireframe icon pack (low edgeOpaqueRatio) falls back to 0.23 * iconW.
        float wire = LaunchBridgePolicy.estimateIconCornerRadius(false, -1f, 168f, 168f, 0.08f, 35f);
        near(wire, 168f * 0.23f, 0.01, "wireframe icon fallback 0.23*iconW");

        // Adaptive icon without mask radius uses 0.23 * iconW.
        float adap = LaunchBridgePolicy.estimateIconCornerRadius(true, -1f, 168f, 168f, 0f, 0f);
        near(adap, 168f * 0.23f, 0.01, "adaptive icon fallback 0.23*iconW");

        // Adaptive icon with explicit mask radius uses mask radius.
        float adapMask = LaunchBridgePolicy.estimateIconCornerRadius(true, 40f, 168f, 168f, 0f, 0f);
        near(adapMask, 40f, 0.01, "adaptive icon explicit mask");

        // Opaque rounded square: diagonal dist d = r * (sqrt(2)-1) for r=36.
        float d = (float) (36.0 * (Math.sqrt(2.0) - 1.0));
        float rounded = LaunchBridgePolicy.estimateIconCornerRadius(false, -1f, 168f, 168f, 0.90f, d);
        near(rounded, 36.0, 0.1, "opaque rounded square estimate");
    }

    private static void testWindowCornerClamp() {
        // Normal small scale: cornerR / s < crop * 0.45 -> cornerR / s.
        float buf1 = LaunchBridgePolicy.clampedBufferCornerRadius(38f, 168f / 1440f, 1440f, 1440f);
        near(buf1, 38f / (168f / 1440f), 0.1, "buffer corner radius scaled cleanly");

        // Very large cornerR relative to crop -> clamped to min(cropW, cropH) * 0.45.
        float buf2 = LaunchBridgePolicy.clampedBufferCornerRadius(200f, 0.1f, 1440f, 800f);
        near(buf2, 800f * 0.45f, 0.01, "buffer corner radius clamped to 0.45*min(cropW,cropH)");

        // Degenerate inputs return 0.
        near(LaunchBridgePolicy.clampedBufferCornerRadius(38f, 0f, 1440f, 1440f), 0.0, 0.001, "scale=0 safe");
        near(LaunchBridgePolicy.clampedBufferCornerRadius(-5f, 0.5f, 1440f, 1440f), 0.0, 0.001, "neg radius safe");
    }

    private static void testEnvelopesAndRatioSmoothing() {
        near(LaunchBridgePolicy.iconAlphaAt(0.0), 1.0, 0.001, "icon solid at 0ms");
        near(LaunchBridgePolicy.iconAlphaAt(18.0), 1.0, 0.001, "icon solid at 18ms");
        check(LaunchBridgePolicy.iconAlphaAt(55.0) > 0.3 && LaunchBridgePolicy.iconAlphaAt(55.0) < 0.7,
                "icon cross-fades mid-envelope");
        near(LaunchBridgePolicy.iconAlphaAt(95.0), 0.0, 0.001, "icon exact 0 at 95ms");
        near(LaunchBridgePolicy.iconAlphaAt(120.0), 0.0, 0.001, "icon stays 0 past 95ms");

        near(LaunchBridgePolicy.windowAlphaAt(0.0), 0.0, 0.001, "window hidden at 0ms");
        float w12 = LaunchBridgePolicy.windowAlphaAt(12.0);
        check(w12 > 0.0f && w12 < 0.35f, "window soft reveal at 12ms");
        near(LaunchBridgePolicy.windowAlphaAt(48.0), 1.0, 0.001, "window full at 48ms");

        // Early ratio smoothing prevents vertical elongation at 12ms.
        float r12 = LaunchBridgePolicy.smoothOpeningRatio(1.22f, 1.0f, 2.2f, 12.0, 0.12);
        check(r12 >= 1.0f && r12 < 1.15f, "ratio eased at 12ms: " + r12);
        near(LaunchBridgePolicy.smoothOpeningRatio(1.85f, 1.0f, 2.2f, 60.0, 0.7), 1.85, 0.001,
                "ratio follows ck2 seamlessly after 56ms");

        near(LaunchBridgePolicy.HOME_OPEN_MIN_SCALE, 1.0, 0.0001, "home open min scale locked to 1.0");
        near(LaunchBridgePolicy.openingHomeScaleAt(0.0), 1.0, 0.0001, "home scale 1.0 at start");
        near(LaunchBridgePolicy.openingHomeScaleAt(90.0), 1.0, 0.0001, "home scale 1.0 at mid");
        near(LaunchBridgePolicy.openingHomeScaleAt(180.0), 1.0, 0.0001, "home scale 1.0 at 180ms");
        near(LaunchBridgePolicy.openingHomeScaleAt(300.0), 1.0, 0.0001, "home scale 1.0 at settle");
    }

    private static void testLaunchSettleThresholds() {
        check(LaunchBridgePolicy.LAUNCH_SETTLE_MIN_MS == 280L, "settle min 280ms");
        check(LaunchBridgePolicy.LAUNCH_SETTLE_MAX_MS == 350L, "settle max 350ms");
        check(!LaunchBridgePolicy.isLaunchSettled(279.0, 1440f, 3168f, 1440f, 3168f),
                "below 280ms never settles early");
        check(LaunchBridgePolicy.isLaunchSettled(280.0, 1435f, 3158f, 1440f, 3168f),
                "exact 280ms with gapW=5 gapH=10 settles");
        check(!LaunchBridgePolicy.isLaunchSettled(310.0, 1434.9f, 3160f, 1440f, 3168f),
                "gapW>5px at 310ms keeps running");
        check(!LaunchBridgePolicy.isLaunchSettled(310.0, 1436f, 3157.9f, 1440f, 3168f),
                "gapH>10px at 310ms keeps running");
        check(LaunchBridgePolicy.isLaunchSettled(349.9, 1435.5f, 3159f, 1440f, 3168f),
                "settles smoothly around 310-345ms");
        check(LaunchBridgePolicy.isLaunchSettled(350.0, 900f, 2000f, 1440f, 3168f),
                "hard ceiling 350ms always settles");
    }

    private static void testTopScrimSuppressionPolicy() {
        check(LaunchBridgePolicy.HIDE_NIAGARA_TOP_SCRIM_ENABLED, "top scrim suppression enabled");
        check("scrim_view_top".equals(LaunchBridgePolicy.NIAGARA_TOP_SCRIM_RES_NAME), "scrim res name");
        check("id".equals(LaunchBridgePolicy.NIAGARA_TOP_SCRIM_RES_TYPE), "scrim res type");

        int fakeResolvedId = 0x7f0a1234;
        check(LaunchBridgePolicy.shouldSuppressNiagaraTopScrim(LaunchBridgePolicy.NIAGARA_PKG, fakeResolvedId),
                "enabled inside bitpit.launcher with valid dynamic id");
        check(!LaunchBridgePolicy.shouldSuppressNiagaraTopScrim("com.android.launcher", fakeResolvedId),
                "never active in com.android.launcher");
        check(!LaunchBridgePolicy.shouldSuppressNiagaraTopScrim("com.android.systemui", fakeResolvedId),
                "never active in com.android.systemui");
        check(!LaunchBridgePolicy.shouldSuppressNiagaraTopScrim(null, fakeResolvedId),
                "never active for null pkg");
        check(!LaunchBridgePolicy.shouldSuppressNiagaraTopScrim(LaunchBridgePolicy.NIAGARA_PKG, 0),
                "skipped when resource lookup returns 0");
        check(!LaunchBridgePolicy.shouldSuppressNiagaraTopScrim(LaunchBridgePolicy.NIAGARA_PKG, -1),
                "skipped for View.NO_ID (-1)");

        check(LaunchBridgePolicy.shouldSuppressNiagaraTopScrimView(
                LaunchBridgePolicy.NIAGARA_PKG, fakeResolvedId, fakeResolvedId),
                "matching view id suppressed");
        check(!LaunchBridgePolicy.shouldSuppressNiagaraTopScrimView(
                LaunchBridgePolicy.NIAGARA_PKG, fakeResolvedId, fakeResolvedId + 1),
                "non-matching view id untouched");
        check(!LaunchBridgePolicy.shouldSuppressNiagaraTopScrimView(
                "com.android.launcher", fakeResolvedId, fakeResolvedId),
                "wrong process package untouched even on id match");
        check(!LaunchBridgePolicy.shouldSuppressNiagaraTopScrimView(
                LaunchBridgePolicy.NIAGARA_PKG, 0, 0),
                "zero id never matches View.id 0");
    }
}
