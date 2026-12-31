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
