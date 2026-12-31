package io.github.c17hometoolkit;

/**
 * Pure-Java policy for M2 full-gesture tuning and Gate 2 G-A (240ms) integration.
 * Zero Android dependencies so every gate, boundary, and curve runs on the host JVM.
 */
final class FullGestureTuningPolicy {
    // Sub-item 0: Gate 2 OverScroller G-A (approved default 240ms; strictly mState == 0 only).
    static final int SPLINE_STATE_SCROLL = 0;
    static final int SPLINE_STATE_SPRING = 3;
    static final int GATE2_SCROLL_TARGET_DUR_MS = 240;

    // Sub-item 1: Landscape ordinary home exit (keep 160ms guard baseline; >=1 VSync after Home show).
    static final long LANDSCAPE_D0_DURATION_MS = Ios27SpringSpec.LANDSCAPE_ROTATION_GUARD_MS;
    static final long LANDSCAPE_EXIT_FALLBACK_TIMEOUT_MS = Ios27SpringSpec.LANDSCAPE_WINDOW_MS_MAX;
    static final long LANDSCAPE_VSYNC_MIN_WAIT_NS = 8_300_000L; // >=1 frame on 120Hz display
    static final int LANDSCAPE_VSYNC_MAX_FRAMES = 2;
    static final double LANDSCAPE_EXIT_HORIZON_SEC = LANDSCAPE_D0_DURATION_MS / 1000.0;

    // Sub-item 2: Recents (conservative M2-R1: preserve native OSpringInterpolator and 700/340ms).
    static final long RECENTS_STACKED_NATIVE_DUR_MS = 700L;
    static final long RECENTS_TILED_NATIVE_DUR_MS = 340L;
    static final String OSPRING_INTERPOLATOR_CLASS = "com.android.launcher3.anim.OSpringInterpolator";

    // Sub-item 3: Quick switch NEW_TASK/LAST_TASK (keep native 480ms duration; curve k=325, zeta=0.94).
    static final long QUICK_SWITCH_NATIVE_DUR_MS = 480L;
    static final double QUICK_SWITCH_HORIZON_SEC = QUICK_SWITCH_NATIVE_DUR_MS / 1000.0;
    static final String DECELERATE_INTERPOLATOR_CLASS = "android.view.animation.DecelerateInterpolator";

    static final String TARGET_HOME = "HOME";
    static final String TARGET_RECENTS = "RECENTS";
    static final String TARGET_NEW_TASK = "NEW_TASK";
    static final String TARGET_LAST_TASK = "LAST_TASK";

    private static final ClosedFormSpring LANDSCAPE_SPRING =
            Ios27SpringSpec.landscapeHomeExit().spring(0.0, 0.0, 1.0, 0.0);
    private static final double LANDSCAPE_SPRING_END = LANDSCAPE_SPRING.position(LANDSCAPE_EXIT_HORIZON_SEC);

    private static final ClosedFormSpring QUICK_SWITCH_SPRING =
            Ios27SpringSpec.quickSwitch().spring(0.0, 0.0, 1.0, 0.0);
    private static final double QUICK_SWITCH_SPRING_END = QUICK_SWITCH_SPRING.position(QUICK_SWITCH_HORIZON_SEC);

    static final class Gate2Plan {
        final boolean apply;
        final int targetDurationMs;
        final long newStartTimeMs;
        final String reason;

        Gate2Plan(boolean apply, int targetDurationMs, long newStartTimeMs, String reason) {
            this.apply = apply;
            this.targetDurationMs = targetDurationMs;
            this.newStartTimeMs = newStartTimeMs;
            this.reason = reason;
        }
    }

    private FullGestureTuningPolicy() {}

    // ---- Sub-item 0: Gate 2 G-A (240ms) ----

    static boolean shouldAccelerateGate2Scroll(boolean enhancedAllowed, boolean isPortraitHome,
                                               boolean isTriggeredOrSelected, boolean isLandscape,
                                               int scrollerState, int oldDurationMs) {
        return enhancedAllowed
                && isPortraitHome
                && !isTriggeredOrSelected
                && !isLandscape
                && scrollerState == SPLINE_STATE_SCROLL
                && oldDurationMs > GATE2_SCROLL_TARGET_DUR_MS;
    }

    /**
     * Shifts mStartTime proportionally so elapsed / duration stays continuous when mDuration and
     * mSplineDuration are reduced from oldDurationMs to targetDurationMs. Never rewinds progress.
     */
    static long scaledStartTimeMs(long nowAnimTimeMs, long oldStartTimeMs,
                                  int oldDurationMs, int targetDurationMs) {
        if (oldDurationMs <= 0 || targetDurationMs <= 0 || targetDurationMs >= oldDurationMs) {
            return oldStartTimeMs;
        }
        long elapsed = nowAnimTimeMs - oldStartTimeMs;
        if (elapsed <= 0L) return nowAnimTimeMs;
        if (elapsed >= oldDurationMs) return nowAnimTimeMs - targetDurationMs;
        double frac = (double) elapsed / (double) oldDurationMs;
        long newElapsed = Math.round(frac * (double) targetDurationMs);
        if (newElapsed < 0L) newElapsed = 0L;
        if (newElapsed > targetDurationMs) newElapsed = targetDurationMs;
        return nowAnimTimeMs - newElapsed;
    }

    static Gate2Plan planGate2Scroll(boolean enhancedAllowed, boolean isPortraitHome,
                                     boolean isTriggeredOrSelected, boolean isLandscape,
                                     int scrollerState, boolean scrollerFinished,
                                     int oldDurationMs, long oldStartTimeMs, long nowAnimTimeMs) {
        if (!enhancedAllowed) return new Gate2Plan(false, oldDurationMs, oldStartTimeMs, "enhanced_disabled");
        if (!isPortraitHome) return new Gate2Plan(false, oldDurationMs, oldStartTimeMs, "not_portrait_home");
        if (isTriggeredOrSelected) return new Gate2Plan(false, oldDurationMs, oldStartTimeMs, "trigger_selected");
        if (isLandscape) return new Gate2Plan(false, oldDurationMs, oldStartTimeMs, "landscape");
        if (scrollerFinished) return new Gate2Plan(false, oldDurationMs, oldStartTimeMs, "already_finished");
        if (scrollerState != SPLINE_STATE_SCROLL) {
            return new Gate2Plan(false, oldDurationMs, oldStartTimeMs, "state_" + scrollerState);
        }
        if (oldDurationMs <= GATE2_SCROLL_TARGET_DUR_MS) {
            return new Gate2Plan(false, oldDurationMs, oldStartTimeMs, "already_fast");
        }
        long nextStart = scaledStartTimeMs(nowAnimTimeMs, oldStartTimeMs, oldDurationMs, GATE2_SCROLL_TARGET_DUR_MS);
        return new Gate2Plan(true, GATE2_SCROLL_TARGET_DUR_MS, nextStart, "ga_240");
    }

    // ---- Sub-item 1: Landscape ordinary home exit ----

    static boolean shouldWaitVsyncAfterHomeAppeared(int targetActivityType, boolean landscapeSessionPending,
                                                    int triggerSelectedType, boolean inSelected) {
        return landscapeSessionPending
                && targetActivityType == 2
                && triggerSelectedType == 0
                && !inSelected;
    }

    static boolean shouldFinishAfterVsync(int framesWaited, long elapsedNs) {
        if (framesWaited <= 0) return false;
        return framesWaited >= LANDSCAPE_VSYNC_MAX_FRAMES
                || elapsedNs >= LANDSCAPE_VSYNC_MIN_WAIT_NS;
    }

    static boolean shouldTuneLandscapeExitCurve(boolean enhancedAllowed, boolean isFallback,
                                                String endTargetName, boolean isLandscape,
                                                int triggerSelectedType, boolean inSelected,
                                                boolean isFullyGestural, long durationMs) {
        return enhancedAllowed
                && isFallback
                && TARGET_HOME.equals(endTargetName)
                && isLandscape
                && triggerSelectedType == 0
                && !inSelected
                && isFullyGestural
                && durationMs >= Ios27SpringSpec.LANDSCAPE_EXIT_MS_MIN
                && durationMs <= Ios27SpringSpec.LANDSCAPE_EXIT_MS_MAX;
    }

    static float landscapeExitInterpolation(float fraction) {
        if (!Float.isFinite(fraction) || fraction <= 0f) return 0f;
        if (fraction >= 1f) return 1f;
        double v = LANDSCAPE_SPRING.position(fraction * LANDSCAPE_EXIT_HORIZON_SEC) / LANDSCAPE_SPRING_END;
        return clamp01((float) v);
    }

    // ---- Sub-item 2: Recents (conservative M2-R1) ----

    static boolean shouldCoordinateRecents(boolean isFallback, String endTargetName,
                                           int triggerSelectedType, boolean inSelected,
                                           boolean isFullyGestural) {
        return isFallback
                && TARGET_RECENTS.equals(endTargetName)
                && triggerSelectedType == 0
                && !inSelected
                && isFullyGestural;
    }

    static boolean shouldKeepNativeRecentsCurve(String interpolatorClassName, long durationMs) {
        if (OSPRING_INTERPOLATOR_CLASS.equals(interpolatorClassName)) return true;
        return durationMs >= RECENTS_TILED_NATIVE_DUR_MS;
    }

    static boolean shouldInterruptClosingForRecents(boolean isFallback, String endTargetName,
                                                    boolean closingSessionActive) {
        return isFallback && TARGET_RECENTS.equals(endTargetName) && closingSessionActive;
    }

    // ---- Sub-item 3: Quick switch NEW_TASK / LAST_TASK ----

    static boolean isQuickSwitchTarget(String endTargetName) {
        return TARGET_NEW_TASK.equals(endTargetName) || TARGET_LAST_TASK.equals(endTargetName);
    }

    static boolean shouldApplyQuickSwitchCurve(boolean enhancedAllowed, boolean isFallback,
                                               String endTargetName, int triggerSelectedType,
                                               boolean inSelected, boolean isFullyGestural,
                                               long durationMs, String interpolatorClassName) {
        return enhancedAllowed
                && isFallback
                && isQuickSwitchTarget(endTargetName)
                && triggerSelectedType == 0
                && !inSelected
                && isFullyGestural
                && durationMs == QUICK_SWITCH_NATIVE_DUR_MS
                && DECELERATE_INTERPOLATOR_CLASS.equals(interpolatorClassName);
    }

    static boolean shouldInterruptClosingForQuickSwitch(boolean isFallback, String endTargetName,
                                                        boolean closingSessionActive) {
        return isFallback && isQuickSwitchTarget(endTargetName) && closingSessionActive;
    }

    static float quickSwitchInterpolation(float fraction) {
        if (!Float.isFinite(fraction) || fraction <= 0f) return 0f;
        if (fraction >= 1f) return 1f;
        double v = QUICK_SWITCH_SPRING.position(fraction * QUICK_SWITCH_HORIZON_SEC) / QUICK_SWITCH_SPRING_END;
        return clamp01((float) v);
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v) || v <= 0f) return 0f;
        if (v >= 1f) return 1f;
        return v;
    }
}
