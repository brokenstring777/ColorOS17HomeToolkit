package io.github.c17hometoolkit;

/**
 * Pure-Java iOS 27 crisp spring parameter table and gesture helpers (master plan §2).
 * Zero Android dependency; thin shells pass px, px/s, dp density and timestamps explicitly.
 */
final class Ios27SpringSpec {
    // 2.1/2.2 App open: position k=980..1117 (r=0.188..0.200s), zeta=1.07, 0% overshoot, never underdamped.
    static final double OPEN_POS_K_MIN = 980.0;
    static final double OPEN_POS_K_MAX = 1117.0;
    static final double OPEN_POS_K_DEFAULT = 1050.0; // r ~ 0.194s, 2% envelope settle ~204ms (plan nominal 175-210ms).
    static final double OPEN_SCALE_K_MIN = 808.0;
    static final double OPEN_SCALE_K_MAX = 846.0;
    static final double OPEN_SCALE_K_DEFAULT = 827.0; // r ~ 0.218s (plan nominal 0.216-0.221s).
    static final double OPEN_CORNER_K = 600.0;
    static final double OPEN_CORNER_ZETA = 1.0;
    static final double OPEN_ZETA = 1.07;

    // Portrait release-to-home: yc/H linear interpolation top k=245 zeta=0.78 -> bottom k=175 zeta=0.84.
    static final double HOME_Y_K_TOP = 245.0;
    static final double HOME_Y_K_BOTTOM = 175.0;
    static final double HOME_Y_ZETA_TOP = 0.78;
    static final double HOME_Y_ZETA_BOTTOM = 0.84;
    static final double HOME_WIDTH_K = 246.0;
    static final double HOME_WIDTH_ZETA = 0.78;
    static final double HOME_VX_SCALE = 1.0;
    static final double HOME_VY_SCALE = 0.35;
    static final long HOME_HOLD_STILL_MS = 40L;

    /**
     * Composite speed stiffness multiplier. Plan requires factor in [1.25, 1.65] once composite
     * speed exceeds 2800 dp/s. To avoid a hard jump at 2800 dp/s we pre-ramp smoothly on
     * [2400, 2800] from 1.0 to 1.25 and continue smoothly on [2800, 4800] from 1.25 to 1.65.
     */
    static final double SPEED_BOOST_RAMP_START_DP_S = 2400.0;
    static final double SPEED_BOOST_FULL_START_DP_S = 2800.0;
    static final double SPEED_BOOST_RAMP_END_DP_S = 4800.0;
    static final double BOOST_FACTOR_BASE = 1.0;
    static final double BOOST_FACTOR_AT_2800 = 1.25;
    static final double BOOST_FACTOR_MAX = 1.65;

    static final double ALPHA_FADE_START_P = 0.68;
    static final double ALPHA_FADE_END_P = 0.96;
    static final long NO_REPLY_GRACE_MS = 60L;

    static final double RATE_NORMAL = 0.998;
    static final double RATE_FAST_FLING = 0.990;

    // Desktop breathing: scale 0.92 -> 1.0, k=110, zeta=0.88 (~0.3% micro overshoot).
    static final double BREATH_K = 110.0;
    static final double BREATH_ZETA = 0.88;
    static final double BREATH_FROM_SCALE = 0.92;
    static final double BREATH_TO_SCALE = 1.0;

    // Landscape: keep 160ms rotation guard baseline; M2 exit curve k=420 zeta=1.0 inside 160-200ms window.
    static final long LANDSCAPE_ROTATION_GUARD_MS = 160L;
    static final long LANDSCAPE_WINDOW_MS_MIN = 160L;
    static final long LANDSCAPE_WINDOW_MS_MAX = 220L;
    static final long LANDSCAPE_EXIT_MS_MIN = 160L;
    static final long LANDSCAPE_EXIT_MS_MAX = 200L;
    static final double LANDSCAPE_EXIT_K = 420.0;
    static final double LANDSCAPE_EXIT_ZETA = 1.0;

    // Recents settle: plan §2.2 k=260..320 zeta=0.90..0.95, M2 refined lock k~300 zeta=0.92 (within 280..320).
    static final double RECENTS_K_MIN = 260.0;
    static final double RECENTS_K_MAX = 320.0;
    static final double RECENTS_K_REFINED_MIN = 280.0;
    static final double RECENTS_K_DEFAULT = 300.0;
    static final double RECENTS_ZETA_MIN = 0.90;
    static final double RECENTS_ZETA_MAX = 0.95;
    static final double RECENTS_ZETA_DEFAULT = 0.92;

    // Bottom horizontal quick switch NEW_TASK/LAST_TASK: §2.2 k=290..350 zeta=0.92..0.96,
    // M2 refined lock k~325 zeta=0.94 (within 300..350). Never reorders task stack.
    static final double QS_K_MIN = 290.0;
    static final double QS_K_MAX = 350.0;
    static final double QS_K_REFINED_MIN = 300.0;
    static final double QS_K_DEFAULT = 325.0;
    static final double QS_ZETA_MIN = 0.92;
    static final double QS_ZETA_MAX = 0.96;
    static final double QS_ZETA_DEFAULT = 0.94;

    // Bidirectional interrupt CLOSING -> OPENING in-place retarget: k=900..1117, zeta=1.07.
    static final double RETARGET_OPEN_K_MIN = 900.0;
    static final double RETARGET_OPEN_K_MAX = 1117.0;
    static final double RETARGET_OPEN_K_DEFAULT = 1050.0;

    private Ios27SpringSpec() {}

    /** Immutable spring parameter pair (k, zeta) for unit mass. */
    static final class Params {
        private final double k;
        private final double zeta;

        Params(double k, double zeta) {
            if (!Double.isFinite(k) || k <= 0.0) {
                throw new IllegalArgumentException("k must be finite and > 0: " + k);
            }
            if (!Double.isFinite(zeta) || zeta < 0.0) {
                throw new IllegalArgumentException("zeta must be finite and >= 0: " + zeta);
            }
            this.k = k;
            this.zeta = zeta;
        }

        double k() { return k; }
        double zeta() { return zeta; }

        ClosedFormSpring spring(double position, double velocity, double target, double timeSec) {
            return ClosedFormSpring.create(position, velocity, target, k, zeta, timeSec);
        }

        @Override public String toString() {
            return "Params{k=" + k + ", zeta=" + zeta + '}';
        }
    }

    /** Immutable velocity pair after release scaling and upward safety cap. */
    static final class ProjectedVelocity {
        private final double vx;
        private final double vy;

        ProjectedVelocity(double vx, double vy) {
            this.vx = vx;
            this.vy = vy;
        }

        double vx() { return vx; }
        double vy() { return vy; }
        double speedPxPerSec() { return Math.hypot(vx, vy); }
        double speedDpPerSec(double density) {
            if (!Double.isFinite(density) || density <= 0.0) {
                throw new IllegalArgumentException("density must be > 0: " + density);
            }
            return speedPxPerSec() / density;
        }
    }

    static Params openPosition() {
        return new Params(OPEN_POS_K_DEFAULT, OPEN_ZETA);
    }

    static Params openPositionForPeriod(double periodSec) {
        double k = ClosedFormSpring.kFromPeriod(periodSec);
        return new Params(clamp(k, OPEN_POS_K_MIN, OPEN_POS_K_MAX), OPEN_ZETA);
    }

    static Params openScale() {
        return new Params(OPEN_SCALE_K_DEFAULT, OPEN_ZETA);
    }

    static Params openCorner() {
        return new Params(OPEN_CORNER_K, OPEN_CORNER_ZETA);
    }

    /** Enforces plan rule "app open never underdamped" (zeta must be >= 1.0). */
    static void requireOpenZetaNotUnderdamped(double zeta) {
        if (!Double.isFinite(zeta) || zeta < 1.0) {
            throw new IllegalArgumentException("Open spec forbids underdamping (zeta < 1): " + zeta);
        }
    }

    static Params openPositionWithZeta(double zeta) {
        requireOpenZetaNotUnderdamped(zeta);
        return new Params(OPEN_POS_K_DEFAULT, zeta);
    }

    static Params homeYForNormYC(double ycNorm) {
        if (!Double.isFinite(ycNorm)) {
            throw new IllegalArgumentException("ycNorm must be finite: " + ycNorm);
        }
        double c = clamp(ycNorm, 0.0, 1.0);
        double k = HOME_Y_K_TOP + (HOME_Y_K_BOTTOM - HOME_Y_K_TOP) * c;
        double zeta = HOME_Y_ZETA_TOP + (HOME_Y_ZETA_BOTTOM - HOME_Y_ZETA_TOP) * c;
        return new Params(k, zeta);
    }

    static Params homeYForYC(double ycPx, double screenHeightPx) {
        if (!Double.isFinite(screenHeightPx) || screenHeightPx <= 0.0) {
            throw new IllegalArgumentException("screenHeightPx must be > 0: " + screenHeightPx);
        }
        if (!Double.isFinite(ycPx)) {
            throw new IllegalArgumentException("ycPx must be finite: " + ycPx);
        }
        return homeYForNormYC(ycPx / screenHeightPx);
    }

    static Params homeWidthScale() {
        return new Params(HOME_WIDTH_K, HOME_WIDTH_ZETA);
    }

    static Params boostedHomeY(Params base, double vxPxPerSec, double vyPxPerSec, double density) {
        if (base == null) throw new IllegalArgumentException("base params must not be null");
        if (!Double.isFinite(vxPxPerSec) || !Double.isFinite(vyPxPerSec)) {
            throw new IllegalArgumentException("velocity must be finite");
        }
        if (!Double.isFinite(density) || density <= 0.0) {
            throw new IllegalArgumentException("density must be > 0: " + density);
        }
        double speedDp = Math.hypot(vxPxPerSec, vyPxPerSec) / density;
        return new Params(base.k * stiffnessMultiplierForSpeedDpPerSec(speedDp), base.zeta);
    }

    static double stiffnessMultiplierForSpeedDpPerSec(double speedDpPerSec) {
        if (!Double.isFinite(speedDpPerSec)) {
            throw new IllegalArgumentException("speedDpPerSec must be finite: " + speedDpPerSec);
        }
        double s = Math.abs(speedDpPerSec);
        if (s <= SPEED_BOOST_RAMP_START_DP_S) return BOOST_FACTOR_BASE;
        if (s <= SPEED_BOOST_FULL_START_DP_S) {
            double u = (s - SPEED_BOOST_RAMP_START_DP_S)
                    / (SPEED_BOOST_FULL_START_DP_S - SPEED_BOOST_RAMP_START_DP_S);
            return BOOST_FACTOR_BASE + (BOOST_FACTOR_AT_2800 - BOOST_FACTOR_BASE) * smoothstep(u);
        }
        if (s <= SPEED_BOOST_RAMP_END_DP_S) {
            double u = (s - SPEED_BOOST_FULL_START_DP_S)
                    / (SPEED_BOOST_RAMP_END_DP_S - SPEED_BOOST_FULL_START_DP_S);
            return BOOST_FACTOR_AT_2800 + (BOOST_FACTOR_MAX - BOOST_FACTOR_AT_2800) * smoothstep(u);
        }
        return BOOST_FACTOR_MAX;
    }

    /**
     * Release velocity mapping for portrait home gesture:
     * hold &gt; 40ms zeroes both vx/vy; otherwise vx*1.0 and vy*0.35, and upward velocity
     * (negative vy on Android y-down coordinates) is capped so that total spring mechanical energy
     * {@code E0 = 0.5*v^2 + 0.5*k*(yCur-target)^2} cannot reach the potential barrier at
     * {@code minAllowedYPx} (status-bar / safe top line supplied by thin shell). Because damping
     * only dissipates energy (dE/dt <= 0), this energy ceiling guarantees position(t) &gt;= minAllowedYPx
     * for all future t whenever {@code targetY >= minAllowedYPx}.
     */
    static ProjectedVelocity projectHomeVelocity(double vxPxPerSec, double vyPxPerSec,
                                                 long lastMoveToUpMs, double yCurPx,
                                                 double minAllowedYPx, double targetY, double k) {
        if (!Double.isFinite(vxPxPerSec) || !Double.isFinite(vyPxPerSec)
                || !Double.isFinite(yCurPx) || !Double.isFinite(minAllowedYPx)
                || !Double.isFinite(targetY) || !Double.isFinite(k) || k <= 0.0) {
            throw new IllegalArgumentException("non-finite velocity/geometry or non-positive k");
        }
        if (lastMoveToUpMs > HOME_HOLD_STILL_MS) {
            return new ProjectedVelocity(0.0, 0.0);
        }
        double vxOut = vxPxPerSec * HOME_VX_SCALE;
        double vyOut = vyPxPerSec * HOME_VY_SCALE;
        if (vyOut < 0.0) {
            double targetAboveFloor = Math.max(0.0, targetY - minAllowedYPx);
            double eBarrier = 0.5 * k * targetAboveFloor * targetAboveFloor;
            double vCurPotential = 0.5 * k * (yCurPx - targetY) * (yCurPx - targetY);
            double maxKin = eBarrier - vCurPotential;
            double vCap = maxKin > 0.0 ? Math.sqrt(2.0 * maxKin) : 0.0;
            vyOut = Math.max(vyOut, -vCap);
        }
        return new ProjectedVelocity(vxOut, vyOut);
    }

    static double widthProgress(double wFull, double wCur, double wTarget) {
        if (!Double.isFinite(wFull) || !Double.isFinite(wCur) || !Double.isFinite(wTarget)) {
            throw new IllegalArgumentException("width values must be finite");
        }
        double denom = wFull - wTarget;
        if (denom == 0.0) return 1.0;
        return clamp((wFull - wCur) / denom, 0.0, 1.0);
    }

    /** Home card alpha by geometric width progress: 1 on [0,0.68], smoothstep to 0 on [0.68,0.96]. */
    static double alphaAtProgress(double p) {
        double u = clamp((p - ALPHA_FADE_START_P) / (ALPHA_FADE_END_P - ALPHA_FADE_START_P), 0.0, 1.0);
        return 1.0 - smoothstep(u);
    }

    /** Projection formula (v/1000)*rate/(1-rate). */
    static double projectRestOffsetPx(double velocityPxPerSec, double rate) {
        if (!Double.isFinite(velocityPxPerSec)) {
            throw new IllegalArgumentException("velocity must be finite: " + velocityPxPerSec);
        }
        if (!Double.isFinite(rate) || rate <= 0.0 || rate >= 1.0) {
            throw new IllegalArgumentException("rate must be in (0, 1): " + rate);
        }
        return (velocityPxPerSec / 1000.0) * (rate / (1.0 - rate));
    }

    static double projectHomeTargetY(double yCurPx, double vyPxPerSec, double rate, long lastMoveToUpMs) {
        double v = lastMoveToUpMs > HOME_HOLD_STILL_MS ? 0.0 : vyPxPerSec;
        return yCurPx + projectRestOffsetPx(v, rate);
    }

    static Params desktopBreath() {
        return new Params(BREATH_K, BREATH_ZETA);
    }

    static Params landscapeHomeExit() {
        return new Params(LANDSCAPE_EXIT_K, LANDSCAPE_EXIT_ZETA);
    }

    static Params recentsSettle() {
        return new Params(RECENTS_K_DEFAULT, RECENTS_ZETA_DEFAULT);
    }

    static Params quickSwitch() {
        return new Params(QS_K_DEFAULT, QS_ZETA_DEFAULT);
    }

    static Params closingToOpening() {
        return new Params(RETARGET_OPEN_K_DEFAULT, OPEN_ZETA);
    }

    static Params closingToOpeningForK(double k) {
        if (!Double.isFinite(k) || k <= 0.0) {
            throw new IllegalArgumentException("k must be finite and > 0: " + k);
        }
        return new Params(clamp(k, RETARGET_OPEN_K_MIN, RETARGET_OPEN_K_MAX), OPEN_ZETA);
    }

    static double smoothstep(double u) {
        double c = clamp(u, 0.0, 1.0);
        return c * c * (3.0 - 2.0 * c);
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
