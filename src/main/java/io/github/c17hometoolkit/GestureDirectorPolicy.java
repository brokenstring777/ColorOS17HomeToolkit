package io.github.c17hometoolkit;

/**
 * Pure-Java M1 policy for the iOS 27 portrait close-to-home enhancement:
 * geometric width-progress alpha envelope with monotonic non-increasing guarantee and a
 * 360ms time-based safety cap, the 60ms-grace no-reply centered fade, exact-zero alpha streak
 * counting for the single non-cancel {@code ck2.D()} finish, px/ms velocity shaping bridge, and
 * desktop breathing scale sampling. Zero Android dependencies.
 */
final class GestureDirectorPolicy {
    /** Time-based alpha safety cap window: fade from 1 to exact 0 across [270ms, 360ms]. */
    static final long ALPHA_SAFETY_FADE_START_MS = 270L;
    static final long ALPHA_SAFETY_MAX_MS = 360L;
    /** Minimum consecutive frames with exact 0.0f output alpha before non-cancel finish. */
    static final int ALPHA_MIN_ZERO_FRAMES = 2;
    /** No-reply grace period before centered fade, and end of centered fade. */
    static final long NO_REPLY_GRACE_MS = Ios27SpringSpec.NO_REPLY_GRACE_MS; // 60ms
    static final long NO_REPLY_FADE_END_MS = 260L;

    private GestureDirectorPolicy() {}

    static double smoothstep01(double u) {
        if (Double.isNaN(u) || u <= 0.0) return 0.0;
        if (u >= 1.0) return 1.0;
        return u * u * (3.0 - 2.0 * u);
    }

    /** Time safety alpha factor in [0,1]: 1 up to 270ms, smoothstep to exact 0 at 360ms. */
    static double timeSafetyAlphaAt(long elapsedMs) {
        if (elapsedMs <= ALPHA_SAFETY_FADE_START_MS) return 1.0;
        if (elapsedMs >= ALPHA_SAFETY_MAX_MS) return 0.0;
        double u = (double) (elapsedMs - ALPHA_SAFETY_FADE_START_MS)
                / (double) (ALPHA_SAFETY_MAX_MS - ALPHA_SAFETY_FADE_START_MS);
        return 1.0 - smoothstep01(u);
    }

    /**
     * Output leash alpha multiplier for the icon-target branch:
     * min(alphaAtProgress(p), timeSafetyAlphaAt(elapsedMs)), monotonically non-increasing per session.
     * Reaches exact 0.0 whenever p >= 0.96 or elapsedMs >= 360ms.
     */
    static double widthAlphaFactor(double wFull, double wCur, double wTarget,
                                   long elapsedMs, float prevFactor) {
        double p = 1.0;
        if (Double.isFinite(wFull) && Double.isFinite(wCur) && Double.isFinite(wTarget)
                && wFull > 0.0 && wTarget >= 0.0) {
            try {
                p = Ios27SpringSpec.widthProgress(wFull, wCur, wTarget);
            } catch (RuntimeException e) {
                p = 1.0;
            }
        }
        double progAlpha = Ios27SpringSpec.alphaAtProgress(p);
        double tAlpha = timeSafetyAlphaAt(elapsedMs);
        double f = Math.min(progAlpha, tAlpha);
        if (Float.isFinite(prevFactor) && prevFactor < f) f = prevFactor;
        if (!(f > 0.0) || Double.isNaN(f)) return 0.0;
        return Math.min(f, 1.0);
    }

    /**
     * No-reply branch factor: full opacity through the 60ms grace window, then centered smoothstep
     * fade reaching exact 0.0 at 260ms; monotonically non-increasing.
     */
    static double noReplyAlphaFactor(long elapsedMs, float prevFactor) {
        double f;
        if (elapsedMs <= NO_REPLY_GRACE_MS) {
            f = 1.0;
        } else if (elapsedMs >= NO_REPLY_FADE_END_MS) {
            f = 0.0;
        } else {
            double u = (double) (elapsedMs - NO_REPLY_GRACE_MS)
                    / (double) (NO_REPLY_FADE_END_MS - NO_REPLY_GRACE_MS);
            f = 1.0 - smoothstep01(u);
        }
        if (Float.isFinite(prevFactor) && prevFactor < f) f = prevFactor;
        return Math.max(f, 0.0);
    }

    /** Increment streak only when the exact float written to g99.b is 0.0f (and factor reached 0). */
    static int nextZeroAlphaStreak(boolean factorZero, float writtenAlpha, int prevStreak) {
        if (factorZero && writtenAlpha == 0.0f) {
            return prevStreak >= 1000 ? prevStreak : prevStreak + 1;
        }
        return 0;
    }

    /** True exactly once per session when full transparent alpha held for >=2 frames. */
    static boolean shouldFinishOnAlphaZero(boolean sessionActive, int zeroAlphaStreak, boolean dAlreadyInvoked) {
        return sessionActive && zeroAlphaStreak >= ALPHA_MIN_ZERO_FRAMES && !dAlreadyInvoked;
    }

    /**
     * Shapes ck2.C velocity inputs given in px/ms and returns px/ms values to write back:
     * converts px/ms * 1000.0 -> px/s, delegates to Ios27SpringSpec.projectHomeVelocity (hold >40ms
     * zeroes velocity; otherwise vx*1.0, vy*0.35 and upward energy ceiling), then divides by 1000.0.
     */
    static double[] shapeHomeVelocityToPxPerMs(double vxPxPerMs, double vyPxPerMs, long lastMoveToUpMs,
                                              double yCurPx, double minAllowedYPx, double targetY, double k) {
        if (!Double.isFinite(vxPxPerMs) || !Double.isFinite(vyPxPerMs)) {
            return new double[]{0.0, 0.0};
        }
        double vxPxS = vxPxPerMs * 1000.0;
        double vyPxS = vyPxPerMs * 1000.0;
        Ios27SpringSpec.ProjectedVelocity proj = Ios27SpringSpec.projectHomeVelocity(
                vxPxS, vyPxS, lastMoveToUpMs, yCurPx, minAllowedYPx, targetY, k);
        return new double[]{proj.vx() / 1000.0, proj.vy() / 1000.0};
    }

    static double normYCForScreen(double yPx, double screenHeightPx) {
        if (!Double.isFinite(yPx) || !Double.isFinite(screenHeightPx) || screenHeightPx <= 0.0) return 0.5;
        double v = yPx / screenHeightPx;
        if (v < 0.0) return 0.0;
        if (v > 1.0) return 1.0;
        return v;
    }

    /**
     * Computes lastMoveToUpMs (finger stationary pause before release) in uptimeMillis domain.
     * touch.R (i3.R) does not deliver ACTION_UP before ck2.C runs, so lastUpEventMs is usually -1;
     * at ck2.C (spring creation at release), nowMs - lastMoveMs is the real hold pause (>40ms zeroes
     * velocity). Falls back to lastUpMs - lastMoveMs only when lastUpMs was observed recently.
     */
    static long holdBeforeReleaseMs(long nowMs, long lastMoveMs, long lastDownMs, long lastUpMs) {
        if (lastMoveMs > 0L && lastDownMs > 0L && nowMs >= lastDownMs
                && nowMs - lastDownMs <= 2000L
                && lastMoveMs >= lastDownMs && lastMoveMs <= nowMs + 20L) {
            long v = nowMs - lastMoveMs;
            if (v < 0L) v = 0L;
            return v > 2000L ? 2000L : v;
        }
        if (lastUpMs > 0L && lastMoveMs > 0L && lastUpMs >= lastMoveMs && nowMs - lastUpMs <= 2000L) {
            return lastUpMs - lastMoveMs;
        }
        return 0L;
    }

    /** Passive finger velocity from a touch track segment in px/ms (dt < 8ms yields 0). */
    static double[] velocityFromTrackPxPerMs(long t0, float x0, float y0, long t1, float x1, float y1) {
        long dt = t1 - t0;
        if (dt < 8L) return new double[]{0.0, 0.0};
        return new double[]{(x1 - x0) / (double) dt, (y1 - y0) / (double) dt};
    }

    /**
     * Runtime guard locking third-party homeLeash breath scale at 1.0f.
     * Scaling homeLeash below 1.0 pulls the translucent top Scrim inside the screen against the
     * static Wallpaper SurfaceControl, creating a horizontal brightness seam and a 1-frame snap
     * when G-A 240ms tears down the leash.
     */
    static final boolean HOME_LEASH_BREATH_SCALE_ENABLED = false;

    /** Desktop breathing scale sampled from ClosedFormSpring (k=110, zeta=0.88, 0.92 -> 1.0). */
    static float breathScaleAt(double nowSec, double startSec) {
        if (!Double.isFinite(nowSec) || !Double.isFinite(startSec)) return 1.0f;
        Ios27SpringSpec.Params p = Ios27SpringSpec.desktopBreath();
        double v = p.spring(Ios27SpringSpec.BREATH_FROM_SCALE, 0.0,
                Ios27SpringSpec.BREATH_TO_SCALE, startSec).position(nowSec);
        if (!Double.isFinite(v)) return 1.0f;
        return (float) v;
    }

    /** Runtime homeLeash breath scale; always returns 1.0f when HOME_LEASH_BREATH_SCALE_ENABLED is false. */
    static float effectiveHomeBreathScaleAt(double nowSec, double startSec) {
        return HOME_LEASH_BREATH_SCALE_ENABLED ? breathScaleAt(nowSec, startSec) : 1.0f;
    }

    /**
     * Runtime guard forcing third-party homeLeash alpha to 1.0f during active portrait GNC bridge
     * sessions. Prevents stock ip3.t's 0 -> 1 AccelerateInterpolator fade-in (17.6.4 lacks
     * homeFactoryAlphaField) from leaving Niagara dimmed and snapping to 1.0 on leash teardown.
     */
    static final boolean HOME_LEASH_FORCE_OPAQUE_ENABLED = true;

    /** True when onHomeL2After should force homeLeash alpha to 1.0f via uoa.b(1.0f). */
    static boolean shouldForceHomeLeashOpaque(boolean activeSession, boolean hasOpeningOwner) {
        return HOME_LEASH_FORCE_OPAQUE_ENABLED && activeSession && !hasOpeningOwner;
    }

    /** Effective homeLeash alpha for L2; returns 1.0f when forced opaque, otherwise original alpha. */
    static float effectiveHomeLeashAlpha(float origAlpha, boolean activeSession, boolean hasOpeningOwner) {
        return shouldForceHomeLeashOpaque(activeSession, hasOpeningOwner) ? 1.0f : origAlpha;
    }
}
