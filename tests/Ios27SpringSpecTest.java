package io.github.c17hometoolkit;

public final class Ios27SpringSpecTest {
    public static void main(String[] args) {
        // 1. App open specs: k ranges, zeta=1.07, 0% overshoot, never underdamped.
        Ios27SpringSpec.Params op = Ios27SpringSpec.openPosition();
        check(op.k() >= Ios27SpringSpec.OPEN_POS_K_MIN && op.k() <= Ios27SpringSpec.OPEN_POS_K_MAX,
                "open position k within [980, 1117]");
        double rOpen = 2.0 * Math.PI / Math.sqrt(op.k());
        check(rOpen >= 0.188 && rOpen <= 0.200, "open position response period r within 0.188..0.200s, r=" + rOpen);
        check(close(op.zeta(), 1.07), "open position zeta = 1.07");

        // 2% envelope settling time of open position default sits in plan's 175-210ms window.
        ClosedFormSpring sOpen = op.spring(1200.0, 0.0, 0.0, 0.0);
        double settle2Open = sOpen.settleTimeMs(0.02);
        check(settle2Open >= 175.0 && settle2Open <= 210.0,
                "open position default 2% settle inside [175, 210]ms, actual=" + settle2Open);
        // Never overshoots below target for v0=0 or gentle release velocity.
        check(!crossesTarget(sOpen, 0.0, 0.0), "open position never overshoots from rest");

        Ios27SpringSpec.Params os = Ios27SpringSpec.openScale();
        check(os.k() >= Ios27SpringSpec.OPEN_SCALE_K_MIN && os.k() <= Ios27SpringSpec.OPEN_SCALE_K_MAX,
                "open scale k within [808, 846]");
        double rScale = 2.0 * Math.PI / Math.sqrt(os.k());
        check(rScale >= 0.216 && rScale <= 0.221, "open scale period r within 0.216..0.221s");
        check(close(os.zeta(), 1.07), "open scale zeta = 1.07");
        check(!crossesTarget(os.spring(1.0, 0.0, 0.0, 0.0), 1.0, 0.0), "open scale 0% overshoot from rest");

        Ios27SpringSpec.Params oc = Ios27SpringSpec.openCorner();
        check(close(oc.k(), 600.0) && close(oc.zeta(), 1.0), "open corner k=600 zeta=1.0");
        check(!crossesTarget(oc.spring(48.0, 0.0, 8.0, 0.0), 48.0, 8.0), "open corner critical no overshoot");

        // Period factory clamps k inside [980, 1117] and keeps zeta >= 1.0.
        Ios27SpringSpec.Params fastP = Ios27SpringSpec.openPositionForPeriod(0.10);
        Ios27SpringSpec.Params slowP = Ios27SpringSpec.openPositionForPeriod(0.50);
        check(close(fastP.k(), 1117.0) && close(slowP.k(), 980.0) && fastP.zeta() == 1.07,
                "openPositionForPeriod clamps k to [980, 1117] and never underdamps");

        // Explicit underdamping gate (严禁欠阻尼).
        expectIllegalArg(() -> Ios27SpringSpec.requireOpenZetaNotUnderdamped(0.95), "zeta=0.95 rejected");
        expectIllegalArg(() -> Ios27SpringSpec.openPositionWithZeta(0.78), "zeta=0.78 rejected");
        Ios27SpringSpec.requireOpenZetaNotUnderdamped(1.0); // critical allowed (not underdamped)

        // 2. Portrait home Y interpolation by yc/H (top 245/0.78 -> bottom 175/0.84), clamping, width.
        Ios27SpringSpec.Params top = Ios27SpringSpec.homeYForYC(0.0, 3168.0);
        Ios27SpringSpec.Params bottom = Ios27SpringSpec.homeYForYC(3168.0, 3168.0);
        Ios27SpringSpec.Params mid = Ios27SpringSpec.homeYForYC(1584.0, 3168.0);
        Ios27SpringSpec.Params aboveTop = Ios27SpringSpec.homeYForYC(-500.0, 3168.0);
        Ios27SpringSpec.Params belowBottom = Ios27SpringSpec.homeYForYC(99999.0, 3168.0);
        check(close(top.k(), 245.0) && close(top.zeta(), 0.78), "top row k=245 zeta=0.78");
        check(close(bottom.k(), 175.0) && close(bottom.zeta(), 0.84), "bottom row k=175 zeta=0.84");
        check(close(mid.k(), 210.0) && close(mid.zeta(), 0.81), "mid row linear interp k=210 zeta=0.81");
        check(close(aboveTop.k(), 245.0) && close(belowBottom.k(), 175.0), "yc/H clamped to [0,1]");
        expectIllegalArg(() -> Ios27SpringSpec.homeYForYC(100.0, 0.0), "zero screen height");

        // Home step overshoot bounds (<2.5% hard cap and <=2.2% micro-bounce envelope).
        for (double yc = 0.0; yc <= 1.0001; yc += 0.1) {
            Ios27SpringSpec.Params p = Ios27SpringSpec.homeYForNormYC(yc);
            double ov = ClosedFormSpring.stepResponseOvershootRatio(p.zeta());
            check(ov > 0.0 && ov < 0.022,
                    "home micro-bounce overshoot <2.2% at ycNorm=" + yc + " actual=" + ov);
        }

        Ios27SpringSpec.Params ws = Ios27SpringSpec.homeWidthScale();
        check(close(ws.k(), 246.0) && close(ws.zeta(), 0.78), "width spring k=246 zeta=0.78");
        check(ClosedFormSpring.stepResponseOvershootRatio(ws.zeta()) < 0.025, "width overshoot < 2.5%");

        // 3. Release velocity: vx*1.0, vy*0.35, hold >40ms zeroes both, energy ceiling prevents crossing top.
        check(Ios27SpringSpec.HOME_HOLD_STILL_MS == 40L, "hold threshold constant 40ms");
        Ios27SpringSpec.ProjectedVelocity vKeep40 = Ios27SpringSpec.projectHomeVelocity(
                600.0, -1000.0, 40L, 1500.0, 150.0, 900.0, 210.0);
        check(close(vKeep40.vx(), 600.0) && close(vKeep40.vy(), -350.0), "at hold=40ms velocity kept with vy*0.35");
        Ios27SpringSpec.ProjectedVelocity vZero41 = Ios27SpringSpec.projectHomeVelocity(
                600.0, -1000.0, 41L, 1500.0, 150.0, 900.0, 210.0);
        check(vZero41.vx() == 0.0 && vZero41.vy() == 0.0, "at hold=41ms (>40ms) velocity zeroed");

        // Huge upward release velocity is capped by total mechanical energy so real trajectory stays >= floor.
        Ios27SpringSpec.ProjectedVelocity capped = Ios27SpringSpec.projectHomeVelocity(
                0.0, -900_000.0, 0L, 800.0, 150.0, 900.0, 210.0);
        ClosedFormSpring capSpring = ClosedFormSpring.create(
                800.0, capped.vy(), 900.0, 210.0, 0.81, 0.0);
        double minY = Double.MAX_VALUE;
        for (int i = 0; i <= 25000; i++) {
            minY = Math.min(minY, capSpring.position(i * 0.0002));
        }
        check(minY >= 150.0 - 1e-6, "capped upward velocity trajectory never crosses screen top floor, minY=" + minY);
        check(minY < 600.0, "capped upward velocity still drives substantial upward motion (exact physics min ~516px), minY=" + minY);

        // Composite speed multiplier: 1.0 below 2400, [1.25, 1.65] for >=2800, monotonic & continuous at 2800.
        check(close(Ios27SpringSpec.stiffnessMultiplierForSpeedDpPerSec(1000.0), 1.0), "low speed mult = 1.0");
        check(close(Ios27SpringSpec.stiffnessMultiplierForSpeedDpPerSec(2400.0), 1.0), "2400 dp/s mult = 1.0");
        check(close(Ios27SpringSpec.stiffnessMultiplierForSpeedDpPerSec(2800.0), 1.25), "2800 dp/s mult = 1.25");
        double prevMult = 1.0;
        for (double s = 0.0; s <= 20_000.0; s += 25.0) {
            double m = Ios27SpringSpec.stiffnessMultiplierForSpeedDpPerSec(s);
            check(m >= prevMult - 1e-12, "boost multiplier monotonic non-decreasing");
            if (s > 2800.0) check(m >= 1.25 && m <= 1.65, "multiplier inside [1.25, 1.65] for speed>2800");
            prevMult = m;
        }
        double nearBelow = Ios27SpringSpec.stiffnessMultiplierForSpeedDpPerSec(2800.0 - 1e-6);
        double nearAbove = Ios27SpringSpec.stiffnessMultiplierForSpeedDpPerSec(2800.0 + 1e-6);
        check(Math.abs(nearAbove - nearBelow) < 1e-6, "multiplier continuous at 2800 dp/s");
        Ios27SpringSpec.Params boosted = Ios27SpringSpec.boostedHomeY(mid, 0.0, 0.0, 2.0);
        check(close(boosted.k(), mid.k()), "zero velocity does not boost k");

        // Projection formula and 60ms grace constant.
        double projN = Ios27SpringSpec.projectRestOffsetPx(1000.0, Ios27SpringSpec.RATE_NORMAL);
        double projF = Ios27SpringSpec.projectRestOffsetPx(1000.0, Ios27SpringSpec.RATE_FAST_FLING);
        check(close(projN, 1.0 * 0.998 / 0.002) && close(projF, 1.0 * 0.990 / 0.010),
                "projection formula (v/1000)*rate/(1-rate)");
        check(close(Ios27SpringSpec.projectHomeTargetY(1000.0, 500.0, 0.998, 41L), 1000.0),
                "projection target stays put when finger paused >40ms");
        expectIllegalArg(() -> Ios27SpringSpec.projectRestOffsetPx(100.0, 1.0), "rate=1 invalid");
        expectIllegalArg(() -> Ios27SpringSpec.projectRestOffsetPx(100.0, 0.0), "rate=0 invalid");
        check(Ios27SpringSpec.NO_REPLY_GRACE_MS == 60L, "no-reply grace is 60ms");

        // Alpha by width progress: 1 until 0.68, smoothstep to 0 at 0.96, midpoint 0.5.
        check(close(Ios27SpringSpec.widthProgress(1080.0, 1080.0, 300.0), 0.0), "full width progress=0");
        check(close(Ios27SpringSpec.widthProgress(1080.0, 300.0, 300.0), 1.0), "target width progress=1");
        double pMid = (Ios27SpringSpec.ALPHA_FADE_START_P + Ios27SpringSpec.ALPHA_FADE_END_P) * 0.5;
        check(close(Ios27SpringSpec.alphaAtProgress(0.0), 1.0), "alpha at p=0 is 1");
        check(close(Ios27SpringSpec.alphaAtProgress(Ios27SpringSpec.ALPHA_FADE_START_P), 1.0), "alpha at p=0.68 is 1");
        check(close(Ios27SpringSpec.alphaAtProgress(pMid), 0.5), "alpha midpoint smoothstep is 0.5");
        check(close(Ios27SpringSpec.alphaAtProgress(Ios27SpringSpec.ALPHA_FADE_END_P), 0.0), "alpha at p=0.96 is 0");
        check(close(Ios27SpringSpec.alphaAtProgress(1.0), 0.0), "alpha stays 0 at p=1");
        double prevA = 1.0;
        for (double p = 0.0; p <= 1.0001; p += 0.01) {
            double a = Ios27SpringSpec.alphaAtProgress(p);
            check(a >= 0.0 && a <= 1.0 && a <= prevA + 1e-12, "alpha in [0,1] and non-increasing");
            prevA = a;
        }

        // 4. Desktop breath, landscape baseline, RECENTS, QUICK_SWITCH, bidirectional retarget.
        Ios27SpringSpec.Params br = Ios27SpringSpec.desktopBreath();
        check(close(br.k(), 110.0) && close(br.zeta(), 0.88), "desktop breath k=110 zeta=0.88");
        check(Ios27SpringSpec.BREATH_FROM_SCALE == 0.92 && Ios27SpringSpec.BREATH_TO_SCALE == 1.0,
                "desktop breath scale 0.92 -> 1.0");
        double breathOv = ClosedFormSpring.stepResponseOvershootRatio(br.zeta());
        check(breathOv > 0.002 && breathOv < 0.004, "desktop breath overshoot ~0.3%, actual=" + breathOv);

        check(Ios27SpringSpec.LANDSCAPE_ROTATION_GUARD_MS == 160L, "landscape 160ms rotation guard retained");
        check(Ios27SpringSpec.LANDSCAPE_WINDOW_MS_MIN == 160L && Ios27SpringSpec.LANDSCAPE_WINDOW_MS_MAX == 220L,
                "landscape window 160-220ms");
        Ios27SpringSpec.Params land = Ios27SpringSpec.landscapeHomeExit();
        check(close(land.k(), 420.0) && close(land.zeta(), 1.0), "landscape exit k=420 zeta=1.0");
        check(Ios27SpringSpec.LANDSCAPE_EXIT_MS_MIN == 160L && Ios27SpringSpec.LANDSCAPE_EXIT_MS_MAX == 200L,
                "landscape exit window 160-200ms");
        check(!crossesTarget(land.spring(500.0, 0.0, 0.0, 0.0), 500.0, 0.0), "landscape exit critical no overshoot");

        Ios27SpringSpec.Params rec = Ios27SpringSpec.recentsSettle();
        check(rec.k() >= Ios27SpringSpec.RECENTS_K_MIN && rec.k() <= Ios27SpringSpec.RECENTS_K_MAX
                && rec.k() >= Ios27SpringSpec.RECENTS_K_REFINED_MIN, "recents k within refined [280,320] in [260,320]");
        check(rec.zeta() >= Ios27SpringSpec.RECENTS_ZETA_MIN && rec.zeta() <= Ios27SpringSpec.RECENTS_ZETA_MAX
                && close(rec.zeta(), 0.92), "recents zeta=0.92 within [0.90,0.95]");

        Ios27SpringSpec.Params qs = Ios27SpringSpec.quickSwitch();
        check(qs.k() >= Ios27SpringSpec.QS_K_MIN && qs.k() <= Ios27SpringSpec.QS_K_MAX
                && qs.k() >= Ios27SpringSpec.QS_K_REFINED_MIN, "quick switch k within refined [300,350] in [290,350]");
        check(qs.zeta() >= Ios27SpringSpec.QS_ZETA_MIN && qs.zeta() <= Ios27SpringSpec.QS_ZETA_MAX
                && close(qs.zeta(), 0.94), "quick switch zeta=0.94 within [0.92,0.96]");

        Ios27SpringSpec.Params ro = Ios27SpringSpec.closingToOpening();
        check(ro.k() >= Ios27SpringSpec.RETARGET_OPEN_K_MIN && ro.k() <= Ios27SpringSpec.RETARGET_OPEN_K_MAX
                && close(ro.zeta(), 1.07), "closing->opening retarget k in [900,1117] zeta=1.07");
        ClosedFormSpring closingS = Ios27SpringSpec.homeYForNormYC(0.8).spring(1500.0, -1200.0, 900.0, 0.0);
        double tInt = 0.045;
        ClosedFormSpring reopened = closingS.retarget(tInt, 0.0, ro.k(), ro.zeta());
        check(close(reopened.position(tInt), closingS.position(tInt), 1e-9)
                && close(reopened.velocity(tInt), closingS.velocity(tInt), 1e-9),
                "CLOSING->OPENING retarget keeps C1 position and velocity continuity");
        check(!Double.isNaN(reopened.position(tInt + 5.0))
                && Math.abs(reopened.position(tInt + 5.0) - reopened.target()) < 1e-3,
                "retarget converges to new target without NaN");

        System.out.println("Ios27SpringSpecTest passed");
    }

    /** True if trajectory ever crosses to the opposite side of target from its initial offset. */
    private static boolean crossesTarget(ClosedFormSpring s, double startPos, double target) {
        double initSign = Math.signum(startPos - target);
        if (initSign == 0.0) return false;
        for (int i = 1; i <= 5000; i++) {
            double x = s.position(s.startTimeSec() + i * 0.001);
            if (Math.signum(x - target) == -initSign && Math.abs(x - target) > 1e-7) {
                return true;
            }
        }
        return false;
    }

    private static void expectIllegalArg(Runnable r, String label) {
        boolean threw = false;
        try { r.run(); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "expected IllegalArgumentException for " + label);
    }

    private static boolean close(double a, double b) {
        return Math.abs(a - b) <= 1e-6;
    }

    private static boolean close(double a, double b, double tol) {
        return Math.abs(a - b) <= tol;
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
}
