package io.github.c17hometoolkit;

/**
 * Pure-Java closed-form damped harmonic oscillator (unit mass m = 1, no Android dependency).
 *
 * <p>Equation: {@code x'' + c*x' + k*(x - target) = 0} with {@code c = 2*zeta*omega0}
 * and {@code omega0 = sqrt(k)} (equivalently {@code r = 2*pi/omega0}, {@code k = (2*pi/r)^2}).
 * The instance is immutable and thread-safe: retargeting at interrupt time {@code tInt} evaluates
 * current {@code (x, v)} and returns a new spring with new target/{@code k}/{@code zeta}, which
 * guarantees C1 continuity of position and velocity across interruption boundaries.
 */
final class ClosedFormSpring {
    /** Half-width around zeta = 1 mapped to the analytically equivalent critical-damping branch. */
    static final double CRIT_ZETA_BAND = 1e-4;

    private final double base;
    private final double x0;
    private final double v0;
    private final double k;
    private final double zeta;
    private final double startTimeSec;

    private ClosedFormSpring(double startPos, double startVel, double target,
                             double k, double zeta, double startTimeSec) {
        checkFinite(startPos, "startPos");
        checkFinite(startVel, "startVel");
        checkFinite(target, "target");
        checkFinite(startTimeSec, "startTimeSec");
        if (!Double.isFinite(k) || k <= 0.0) {
            throw new IllegalArgumentException("k must be finite and > 0: " + k);
        }
        if (!Double.isFinite(zeta) || zeta < 0.0) {
            throw new IllegalArgumentException("zeta must be finite and >= 0: " + zeta);
        }
        this.base = target;
        this.x0 = startPos - target;
        this.v0 = startVel;
        this.k = k;
        this.zeta = zeta;
        this.startTimeSec = startTimeSec;
    }

    static ClosedFormSpring create(double position, double velocity, double target,
                                  double k, double zeta, double timeSec) {
        return new ClosedFormSpring(position, velocity, target, k, zeta, timeSec);
    }

    static ClosedFormSpring create(double position, double velocity, double target,
                                  double k, double zeta) {
        return new ClosedFormSpring(position, velocity, target, k, zeta, 0.0);
    }

    static double kFromPeriod(double periodSec) {
        if (!Double.isFinite(periodSec) || periodSec <= 0.0) {
            throw new IllegalArgumentException("periodSec must be finite and > 0: " + periodSec);
        }
        double w0 = omega0FromPeriod(periodSec);
        return w0 * w0;
    }

    static double omega0FromPeriod(double periodSec) {
        if (!Double.isFinite(periodSec) || periodSec <= 0.0) {
            throw new IllegalArgumentException("periodSec must be finite and > 0: " + periodSec);
        }
        return 2.0 * Math.PI / periodSec;
    }

    /**
     * Peak overshoot ratio of a unit step response from rest ({@code x0 = -1, v0 = 0}) for
     * underdamped springs; returns 0 for {@code zeta >= 1}. This is a step-response metric, not a
     * universal zero-overshoot promise for arbitrary large velocities toward the target.
     */
    static double stepResponseOvershootRatio(double zeta) {
        if (!Double.isFinite(zeta) || zeta < 0.0) {
            throw new IllegalArgumentException("zeta must be finite and >= 0: " + zeta);
        }
        if (zeta >= 1.0) return 0.0;
        return Math.exp(-Math.PI * zeta / Math.sqrt(1.0 - zeta * zeta));
    }

    /** Absolute position at {@code timeSec} (values before startTime clamp to initial offset). */
    double position(double timeSec) {
        double t = Math.max(0.0, timeSec - startTimeSec);
        double w0 = Math.sqrt(k);
        if (Math.abs(zeta - 1.0) < CRIT_ZETA_BAND) {
            double a = x0;
            double b = v0 + w0 * x0;
            return base + Math.exp(-w0 * t) * (a + b * t);
        }
        if (zeta < 1.0) {
            double wd = w0 * Math.sqrt(1.0 - zeta * zeta);
            double a = x0;
            double b = (v0 + zeta * w0 * x0) / wd;
            double e = Math.exp(-zeta * w0 * t);
            return base + e * (a * Math.cos(wd * t) + b * Math.sin(wd * t));
        }
        double root = Math.sqrt(zeta * zeta - 1.0);
        double s1 = -w0 / (zeta + root);
        double s2 = -w0 * (zeta + root);
        double c1 = (v0 - s2 * x0) / (s1 - s2);
        double c2 = x0 - c1;
        return base + c1 * Math.exp(s1 * t) + c2 * Math.exp(s2 * t);
    }

    /** Velocity (position units per second) at {@code timeSec}. */
    double velocity(double timeSec) {
        double t = Math.max(0.0, timeSec - startTimeSec);
        double w0 = Math.sqrt(k);
        if (Math.abs(zeta - 1.0) < CRIT_ZETA_BAND) {
            double a = x0;
            double b = v0 + w0 * x0;
            return Math.exp(-w0 * t) * (b - w0 * (a + b * t));
        }
        if (zeta < 1.0) {
            double wd = w0 * Math.sqrt(1.0 - zeta * zeta);
            double a = x0;
            double b = (v0 + zeta * w0 * x0) / wd;
            double e = Math.exp(-zeta * w0 * t);
            double c = Math.cos(wd * t);
            double s = Math.sin(wd * t);
            return e * ((b * wd - a * zeta * w0) * c - (a * wd + b * zeta * w0) * s);
        }
        double root = Math.sqrt(zeta * zeta - 1.0);
        double s1 = -w0 / (zeta + root);
        double s2 = -w0 * (zeta + root);
        double c1 = (v0 - s2 * x0) / (s1 - s2);
        double c2 = x0 - c1;
        return c1 * s1 * Math.exp(s1 * t) + c2 * s2 * Math.exp(s2 * t);
    }

    /** Instantaneous acceleration {@code -k*(x-target) - c*v}. */
    double acceleration(double timeSec) {
        double pos = position(timeSec);
        double vel = velocity(timeSec);
        return -k * (pos - base) - dampingCoefficient() * vel;
    }

    /** Mechanical energy {@code E = 0.5*v^2 + 0.5*k*(x-target)^2}; dE/dt = -c*v^2 <= 0. */
    double energy(double timeSec) {
        double disp = position(timeSec) - base;
        double vel = velocity(timeSec);
        return 0.5 * vel * vel + 0.5 * k * disp * disp;
    }

    double dampingCoefficient() {
        return 2.0 * zeta * Math.sqrt(k);
    }

    double k() {
        return k;
    }

    double zeta() {
        return zeta;
    }

    double target() {
        return base;
    }

    double startTimeSec() {
        return startTimeSec;
    }

    /** Immutable retarget preserving exact position and velocity at {@code timeSec} (C1 continuous). */
    ClosedFormSpring retarget(double timeSec, double newTarget, double newK, double newZeta) {
        double xCur = position(timeSec);
        double vCur = velocity(timeSec);
        return new ClosedFormSpring(xCur, vCur, newTarget, newK, newZeta, timeSec);
    }

    /**
     * Last time (in milliseconds relative to start) at which position deviates from target by more
     * than {@code toleranceRatio} of initial characteristic amplitude
     * {@code hypot(x0, v0/omega0)}. Used by tuning tests and parameter calibration (O(ms) scan once,
     * never per animation frame).
     */
    double settleTimeMs(double toleranceRatio) {
        if (!Double.isFinite(toleranceRatio) || toleranceRatio <= 0.0 || toleranceRatio >= 1.0) {
            throw new IllegalArgumentException("toleranceRatio must be in (0, 1): " + toleranceRatio);
        }
        double amp = Math.hypot(x0, v0 / Math.sqrt(k));
        if (amp == 0.0) return 0.0;
        double threshold = toleranceRatio * amp;
        double horizonSec = 5.0;
        double stepSec = 0.0005;
        double lastOutside = -1.0;
        for (int i = 1; i <= 10000; i++) {
            double t = i * stepSec;
            if (Math.abs(position(startTimeSec + t) - base) > threshold) {
                lastOutside = t;
            }
        }
        if (lastOutside < 0.0) return 0.0;
        double lo = Math.max(0.0, lastOutside - stepSec);
        double hi = Math.min(horizonSec, lastOutside + stepSec);
        double lastMs = lastOutside * 1000.0;
        for (int j = 0; j <= 400; j++) {
            double t = lo + (hi - lo) * (j / 400.0);
            if (Math.abs(position(startTimeSec + t) - base) > threshold) {
                lastMs = t * 1000.0;
            }
        }
        return lastMs;
    }

    private static void checkFinite(double v, String name) {
        if (!Double.isFinite(v)) {
            throw new IllegalArgumentException(name + " must be finite: " + v);
        }
    }
}
