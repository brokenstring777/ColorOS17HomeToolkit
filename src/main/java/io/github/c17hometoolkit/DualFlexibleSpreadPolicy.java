package io.github.c17hometoolkit;

import java.util.Collection;

/**
 * Pure-Java decision policy for triggering Panorama multi-mini side-by-side layout after
 * {@code OplusZoomTaskManagerInternal.recentAnimationFinished} completes under a third-party HOME.
 *
 * <p>Root cause on ColorOS 17 (PJZ110 API 37): {@code TransitionControllerExtImpl.finishTransition}
 * only invokes {@code OplusPanoramaWorkBranchController.finishEnterZoomFromRecent(task)} when a
 * {@code type=home} task transitions to front. Third-party launchers finish the recents transition
 * with {@code RecentsActivity (type=recents)}, so {@code hasLauncherToFront} evaluates false and
 * newly entered mini windows stay stacked at top-right. Calling
 * {@code OplusZoomWindowManager.hideZoomWindow(12)} after the transition settles invokes the exact
 * same {@code animateAllFlexibleWindow(..., type=2, ...)} engine to spread them side-by-side.
 */
final class DualFlexibleSpreadPolicy {
    static final int HIDE_ZOOM_FLAG_TO_MINI = 12;
    static final long SPREAD_DELAY_MS = 120L;
    static final long LANDSCAPE_SPREAD_DELAY_MS = 420L;
    static final long LANDSCAPE_DEFERRED_WINDOW_MS = 2500L;
    static final int ROTATION_UNKNOWN = -1;
    static final int ROTATION_0 = 0;
    static final int ROTATION_90 = 1;
    static final int ROTATION_180 = 2;
    static final int ROTATION_270 = 3;
    /** Landscape spread remains gated off until landscape layout is verified. */
    static final boolean ALLOW_LANDSCAPE_SPREAD = false;
    static final String EXTRA_FLEXIBLE_APPS_LIST = "key_flexible_apps_list";

    private DualFlexibleSpreadPolicy() {}

    static int countOtherTaskIds(Collection<?> keys, int enteringTaskId) {
        if (keys == null || keys.isEmpty()) return 0;
        int count = 0;
        for (Object key : keys) {
            if (!(key instanceof Integer)) continue;
            int id = (Integer) key;
            if (id > 0 && id != enteringTaskId) {
                count++;
            }
        }
        return count;
    }

    /** Explicit spread decision with delay and machine-readable reason for host diagnostics. */
    static final class SpreadDecision {
        final boolean spread;
        final long delayMs;
        final String reason;
        final String landscapeSource;

        SpreadDecision(boolean spread, long delayMs, String reason) {
            this(spread, delayMs, reason, "none");
        }

        SpreadDecision(boolean spread, long delayMs, String reason, String landscapeSource) {
            this.spread = spread;
            this.delayMs = delayMs;
            this.reason = reason;
            this.landscapeSource = landscapeSource;
        }
    }

    static boolean isLandscapeRotation(int displayRotation) {
        return displayRotation == ROTATION_90 || displayRotation == ROTATION_270;
    }

    static boolean isRecentLandscapeDeferred(long lastDeferredAtMs, long nowMs) {
        return lastDeferredAtMs > 0L
                && nowMs >= lastDeferredAtMs
                && (nowMs - lastDeferredAtMs) <= LANDSCAPE_DEFERRED_WINDOW_MS;
    }

    static String detectLandscapeSource(int displayRotation, int rafRotationArg,
            long lastDeferredAtMs, long nowMs) {
        if (isLandscapeRotation(displayRotation)) return "display_rot";
        if (isLandscapeRotation(rafRotationArg)) return "raf_arg3";
        if (isRecentLandscapeDeferred(lastDeferredAtMs, nowMs)) return "deferred_home";
        return "none";
    }

    static SpreadDecision evaluateSpread(String model, int sdk, String homePackage,
            boolean finishedOk, int enteringTaskId, boolean hasFlexibleListKey,
            int otherFlexibleCount, boolean listIsMap, int displayRotation) {
        return evaluateSpread(model, sdk, homePackage, finishedOk, enteringTaskId,
                hasFlexibleListKey, otherFlexibleCount, listIsMap, displayRotation,
                ROTATION_UNKNOWN, 0L, 0L);
    }

    static SpreadDecision evaluateSpread(String model, int sdk, String homePackage,
            boolean finishedOk, int enteringTaskId, boolean hasFlexibleListKey,
            int otherFlexibleCount, boolean listIsMap, int displayRotation,
            int rafRotationArg, long lastDeferredAtMs, long nowMs) {
        String landscapeSource = detectLandscapeSource(
                displayRotation, rafRotationArg, lastDeferredAtMs, nowMs);
        if (!finishedOk) return new SpreadDecision(false, 0L, "raf_false", landscapeSource);
        if (!NiagaraCompatPolicy.matchesTargetRuntime(model, sdk)) {
            return new SpreadDecision(false, 0L, "runtime_mismatch", landscapeSource);
        }
        if (homePackage == null || homePackage.isEmpty() || DefaultHomePolicy.isStock(homePackage)) {
            return new SpreadDecision(false, 0L, "stock_or_empty_home", landscapeSource);
        }
        if (enteringTaskId <= 0) {
            return new SpreadDecision(false, 0L, "invalid_task_id", landscapeSource);
        }
        boolean landscape = !"none".equals(landscapeSource);
        if (landscape && !ALLOW_LANDSCAPE_SPREAD) {
            return new SpreadDecision(false, 0L, "landscape_gated", landscapeSource);
        }
        long spreadDelay = landscape ? LANDSCAPE_SPREAD_DELAY_MS : SPREAD_DELAY_MS;
        // FallbackRecentsActivity leaves g29.c empty so key_flexible_apps_list is absent even when
        // another mini window exists; hideZoomWindow(12) is a 0ms no-op for a single mini window.
        if (!hasFlexibleListKey) {
            return new SpreadDecision(true, spreadDelay, "missing_key_fallback", landscapeSource);
        }
        if (!listIsMap) {
            return new SpreadDecision(false, 0L, "unexpected_list_type", landscapeSource);
        }
        if (otherFlexibleCount >= 1) {
            return new SpreadDecision(true, spreadDelay, "multi_flexible", landscapeSource);
        }
        return new SpreadDecision(false, 0L, "single_flexible", landscapeSource);
    }

    static boolean shouldSpread(String model, int sdk, String homePackage,
            boolean finishedOk, int enteringTaskId, boolean hasFlexibleListKey,
            int otherFlexibleCount) {
        return evaluateSpread(model, sdk, homePackage, finishedOk, enteringTaskId,
                hasFlexibleListKey, otherFlexibleCount, true, ROTATION_UNKNOWN).spread;
    }

    static boolean shouldSpread(String model, int sdk, String homePackage,
            boolean finishedOk, int enteringTaskId, boolean hasFlexibleListKey,
            int otherFlexibleCount, boolean listIsMap, int displayRotation) {
        return evaluateSpread(model, sdk, homePackage, finishedOk, enteringTaskId,
                hasFlexibleListKey, otherFlexibleCount, listIsMap, displayRotation).spread;
    }

    static long delayMsForSpread(boolean shouldSpread) {
        return shouldSpread ? SPREAD_DELAY_MS : 0L;
    }
}
