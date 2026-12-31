package io.github.c17hometoolkit;

public final class GestureDirectorPolicyTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) {
        // 1. Width-progress envelope: exact 1 before p=0.68, smooth fade, exact 0 only at p>=0.96 or t>=360ms.
        check(GestureDirectorPolicy.timeSafetyAlphaAt(0L) == 1.0, "t=0 alpha=1");
        check(GestureDirectorPolicy.timeSafetyAlphaAt(270L) == 1.0, "t=270 alpha=1");
        check(GestureDirectorPolicy.timeSafetyAlphaAt(360L) == 0.0, "t=360 alpha exact 0");
        check(GestureDirectorPolicy.timeSafetyAlphaAt(1000L) == 0.0, "t=1000 alpha exact 0");
        double prevT = 1.0;
        for (long t = 0; t <= 500; t++) {
            double v = GestureDirectorPolicy.timeSafetyAlphaAt(t);
            check(v >= 0.0 && v <= 1.0 && v <= prevT + 1e-12, "time alpha monotonic non-increasing at t=" + t);
            prevT = v;
        }

        // Simulated width shrinking wFull=1440 -> wTarget=160: p reaches 0.68 and 0.96.
        double wFull = 1440.0, wTarget = 160.0;
        double wStart = wFull - 0.68 * (wFull - wTarget);
        double wEnd = wFull - 0.96 * (wFull - wTarget);
        check(GestureDirectorPolicy.widthAlphaFactor(wFull, wStart, wTarget, 10L, 1f) == 1.0,
                "at p=0.68 factor still 1");
        double fMid = GestureDirectorPolicy.widthAlphaFactor(wFull, (wStart + wEnd) / 2.0, wTarget, 10L, 1f);
        check(fMid < 1.0 && fMid > 0.0, "mid fade in (0,1)");
        check(GestureDirectorPolicy.widthAlphaFactor(wFull, wEnd, wTarget, 10L, 1f) == 0.0,
                "p=0.96 exact 0");
        check(GestureDirectorPolicy.widthAlphaFactor(wFull, wTarget, wTarget, 10L, 1f) == 0.0,
                "arrived exact 0");
        // Monotonic non-increasing even when width oscillates or grows back transiently!
        float prev = 1f;
        double[] widths = {1440, 1200, 900, 1000, 600, 800, 300, 220, 210, 205, 160};
        for (double w : widths) {
            float f = (float) GestureDirectorPolicy.widthAlphaFactor(wFull, w, wTarget, 20L, prev);
            check(f <= prev + 1e-6f, "monotonic non-increasing across width bounce w=" + w);
            prev = f;
        }
        // Time cap dominates when width is stuck at full width (no reply target position accepted).
        check(GestureDirectorPolicy.widthAlphaFactor(wFull, wFull, wTarget, 360L, 1f) == 0.0,
                "time cap exact 0 at 360ms even if width never moved");

        // 2. No-reply envelope: 60ms grace full 1, smooth fade, exact 0 at 260ms, monotonic.
        check(GestureDirectorPolicy.noReplyAlphaFactor(0L, 1f) == 1.0, "no-reply 0ms=1");
        check(GestureDirectorPolicy.noReplyAlphaFactor(60L, 1f) == 1.0, "no-reply 60ms=1");
        check(GestureDirectorPolicy.noReplyAlphaFactor(61L, 1f) < 1.0, "no-reply 61ms<1");
        check(GestureDirectorPolicy.noReplyAlphaFactor(260L, 1f) == 0.0, "no-reply 260ms exact 0");
        check(GestureDirectorPolicy.noReplyAlphaFactor(10000L, 0.2f) == 0.0, "no-reply stays 0");
        float prevNr = 1f;
        for (long t = 0; t <= 300; t++) {
            float f = (float) GestureDirectorPolicy.noReplyAlphaFactor(t, prevNr);
            check(f <= prevNr + 1e-6f && f >= 0f && f <= 1f, "no-reply monotonic t=" + t);
            prevNr = f;
        }
        // If target arrives late during no-reply fade, switching to width envelope never raises alpha.
        float prevSwitch = (float) GestureDirectorPolicy.noReplyAlphaFactor(120L, 1f);
        float afterSwitch = (float) GestureDirectorPolicy.widthAlphaFactor(wFull, 1000L, wTarget, 130L, prevSwitch);
        check(afterSwitch <= prevSwitch, "switching no-reply->width factor cannot bounce alpha up");

        // 3. Zero-alpha streak & non-cancel D() gate: strictly 0.0f written for >=2 frames, once per session.
        int s0 = GestureDirectorPolicy.nextZeroAlphaStreak(false, 0.5f, 0);
        check(s0 == 0, "non-zero factor resets streak");
        int s1 = GestureDirectorPolicy.nextZeroAlphaStreak(true, 0.0001f, 0);
        check(s1 == 0, "tiny nonzero written alpha does NOT count as zero frame");
        int s2 = GestureDirectorPolicy.nextZeroAlphaStreak(true, 0.0f, s1);
        check(s2 == 1 && !GestureDirectorPolicy.shouldFinishOnAlphaZero(true, s2, false),
                "1 zero frame not enough to call D()");
        int s3 = GestureDirectorPolicy.nextZeroAlphaStreak(true, 0.0f, s2);
        check(s3 == 2 && GestureDirectorPolicy.shouldFinishOnAlphaZero(true, s3, false),
                "2 consecutive exact 0 frames triggers finish");
        check(!GestureDirectorPolicy.shouldFinishOnAlphaZero(true, s3, true),
                "already-invoked D prevents second D call");
        check(!GestureDirectorPolicy.shouldFinishOnAlphaZero(false, s3, false),
                "inactive session never calls D()");
        check(GestureDirectorPolicy.nextZeroAlphaStreak(true, 0.0f, Integer.MAX_VALUE - 1) == 1000
                || GestureDirectorPolicy.nextZeroAlphaStreak(true, 0.0f, 1000) == 1000, "streak overflow capped");

        // 4. Velocity bridge px/ms <-> px/s: hold >40ms zeroes both axes, otherwise vx*1.0, vy*0.35.
        double[] vHold = GestureDirectorPolicy.shapeHomeVelocityToPxPerMs(
                2.5, -1.2, 41L, 1800.0, 120.0, 2500.0, 200.0);
        check(vHold[0] == 0.0 && vHold[1] == 0.0, "hold 41ms (>40ms) zeroes velocity");
        double[] v40 = GestureDirectorPolicy.shapeHomeVelocityToPxPerMs(
                2.0, -1.0, 40L, 1800.0, 120.0, 2500.0, 200.0);
        check(Math.abs(v40[0] - 2.0) < 1e-9 && Math.abs(v40[1] - (-0.35)) < 1e-9,
                "hold 40ms keeps vx*1.0 and vy*0.35 (px/ms in == px/ms out scaled)");
        // Barrier cap test with closed-form spring simulation for 2 seconds: never cross minAllowedYPx.
        for (double vyMsIn : new double[]{-0.5, -5.0, -50.0, -200.0}) {
            double yCur = 900.0, minY = 130.0, targetY = 2400.0, k = 210.0;
            double[] out = GestureDirectorPolicy.shapeHomeVelocityToPxPerMs(vyMsIn, vyMsIn, 5L, yCur, minY, targetY, k);
            ClosedFormSpring spring = ClosedFormSpring.create(yCur, out[1] * 1000.0, targetY, k, 0.80, 0.0);
            double minPos = Double.MAX_VALUE;
            for (double t = 0.0; t <= 2.0; t += 0.002) {
                minPos = Math.min(minPos, spring.position(t));
            }
            check(minPos >= minY - 1e-6,
                    "barrier never crossed for vyIn=" + vyMsIn + " minPos=" + minPos + " minY=" + minY);
        }

        // 4b. Passive touch track velocity (px/ms): dt>=8ms computed from (dx,dy)/dt, tiny dt zeroed.
        double[] tv = GestureDirectorPolicy.velocityFromTrackPxPerMs(1000L, 600f, 2500f, 1032L, 610f, 2410f);
        check(Math.abs(tv[0] - (10.0 / 32.0)) < 1e-9 && Math.abs(tv[1] - (-90.0 / 32.0)) < 1e-9,
                "track velocity computes dx/dt, dy/dt in px/ms");
        double[] tvTinyDt = GestureDirectorPolicy.velocityFromTrackPxPerMs(1000L, 0f, 0f, 1004L, 100f, -100f);
        check(tvTinyDt[0] == 0.0 && tvTinyDt[1] == 0.0, "track velocity guards dt<8ms jitter to zero");

        // 4c. holdBeforeReleaseMs: touch.R gives no ACTION_UP before ck2.C (lastUpMs == -1); real hold pause = now - lastMove.
        long hFlick = GestureDirectorPolicy.holdBeforeReleaseMs(5000L, 4988L, 4800L, -1L);
        check(hFlick == 12L, "continuous flick hold pause 12ms computed from now-lastMove without UP event");
        double[] vFlick = GestureDirectorPolicy.shapeHomeVelocityToPxPerMs(2.5, -1.2, hFlick, 1800.0, 120.0, 2500.0, 200.0);
        check(vFlick[0] != 0.0 || vFlick[1] != 0.0, "flick hold 12ms preserves momentum");
        long hHold = GestureDirectorPolicy.holdBeforeReleaseMs(5000L, 4850L, 4800L, -1L);
        check(hHold == 150L, "stationary finger pause 150ms recovered even with lastUpMs=-1");
        double[] vHoldReal = GestureDirectorPolicy.shapeHomeVelocityToPxPerMs(2.5, -1.2, hHold, 1800.0, 120.0, 2500.0, 200.0);
        check(vHoldReal[0] == 0.0 && vHoldReal[1] == 0.0, "recovered hold 150ms (>40ms) zeroes velocity");
        check(GestureDirectorPolicy.holdBeforeReleaseMs(5000L, 4800L, 4700L, 4850L) == 200L,
                "now-lastMove authoritative even if UP timestamp present");
        check(GestureDirectorPolicy.holdBeforeReleaseMs(5000L, 4900L, 1000L, 4950L) == 50L,
                "fallback to upMs-moveMs when gesture older than 2s but recent UP known");
        check(GestureDirectorPolicy.holdBeforeReleaseMs(10000L, 1000L, 900L, 1100L) == 0L,
                "stale gesture >2s with old UP yields 0 hold");
        check(GestureDirectorPolicy.holdBeforeReleaseMs(5000L, 5100L, 4900L, -1L) == 0L,
                "future lastMove (>now+20ms tolerance) rejected safely");
        check(GestureDirectorPolicy.holdBeforeReleaseMs(5000L, 5010L, 4900L, -1L) == 0L,
                "tiny 10ms timestamp skew clamped to 0, never negative");
        check(GestureDirectorPolicy.holdBeforeReleaseMs(5000L, -1L, -1L, -1L) == 0L,
                "no touch samples yields 0 hold");

        // 5. normYC & desktop breath: 0.92 start rising smoothly to 1.0 with tiny overshoot only, converges to 1.0.
        check(GestureDirectorPolicy.normYCForScreen(-50.0, 3168.0) == 0.0, "normYC clamps low");
        check(GestureDirectorPolicy.normYCForScreen(9999.0, 3168.0) == 1.0, "normYC clamps high");
        check(Math.abs(GestureDirectorPolicy.normYCForScreen(1584.0, 3168.0) - 0.5) < 1e-9, "normYC midpoint 0.5");
        float b0 = GestureDirectorPolicy.breathScaleAt(10.0, 10.0);
        check(Math.abs(b0 - 0.92f) < 1e-4f, "breath starts at 0.92");
        boolean roseAboveStart = false;
        for (double t = 0.0; t <= 1.0; t += 0.005) {
            float s = GestureDirectorPolicy.breathScaleAt(10.0 + t, 10.0);
            if (s > b0 + 0.01f) roseAboveStart = true;
            check(s >= 0.90f && s <= 1.02f, "breath scale stays in tight 0.90..1.02 band");
        }
        check(roseAboveStart, "breath scales up from 0.92 toward 1.0");
        check(Math.abs(GestureDirectorPolicy.breathScaleAt(12.0, 10.0) - 1.0f) < 1e-4f,
                "breath converges to 1.0 within 2s");
        check(!GestureDirectorPolicy.HOME_LEASH_BREATH_SCALE_ENABLED,
                "runtime homeLeash breath shrink disabled to prevent Scrim seam");
        for (double t = 0.0; t <= 2.0; t += 0.1) {
            check(GestureDirectorPolicy.effectiveHomeBreathScaleAt(10.0 + t, 10.0) == 1.0f,
                    "effectiveHomeBreathScaleAt stays locked to 1.0f");
        }

        // 6. homeLeash opaque guard: force uoa.b(1.0f) only during active session without M3 opening owner.
        check(GestureDirectorPolicy.HOME_LEASH_FORCE_OPAQUE_ENABLED,
                "homeLeash force-opaque guard enabled to eliminate ip3.t fade-in and teardown jump");
        check(GestureDirectorPolicy.shouldForceHomeLeashOpaque(true, false),
                "force opaque during active portrait GNC session without opening owner");
        check(!GestureDirectorPolicy.shouldForceHomeLeashOpaque(false, false),
                "do not force opaque when session inactive");
        check(!GestureDirectorPolicy.shouldForceHomeLeashOpaque(true, true),
                "do not force opaque while M3 opening owns homeLeash");
        check(!GestureDirectorPolicy.shouldForceHomeLeashOpaque(false, true),
                "do not force opaque when inactive and M3 opening owns homeLeash");
        for (float orig : new float[]{0.0f, 0.2f, 0.5f, 0.75f, 1.0f}) {
            check(GestureDirectorPolicy.effectiveHomeLeashAlpha(orig, true, false) == 1.0f,
                    "active session forces homeLeash alpha to 1.0f from orig=" + orig);
            check(GestureDirectorPolicy.effectiveHomeLeashAlpha(orig, false, false) == orig,
                    "inactive session preserves orig alpha=" + orig);
            check(GestureDirectorPolicy.effectiveHomeLeashAlpha(orig, true, true) == orig,
                    "M3 opening owner preserves orig alpha=" + orig);
        }

        System.out.println("GestureDirectorPolicyTest passed");
    }
}
