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

    static boolean shouldSpread(String model, int sdk, String homePackage,
            boolean finishedOk, int enteringTaskId, boolean hasFlexibleListKey,
            int otherFlexibleCount) {
        if (!finishedOk) return false;
        if (!NiagaraCompatPolicy.matchesTargetRuntime(model, sdk)) return false;
        if (homePackage == null || homePackage.isEmpty() || DefaultHomePolicy.isStock(homePackage)) {
            return false;
        }
        if (enteringTaskId <= 0) return false;
        // FallbackRecentsActivity leaves g29.c empty so key_flexible_apps_list is absent even when
        // another mini window exists; hideZoomWindow(12) is a 0ms no-op for a single mini window.
        return !hasFlexibleListKey || otherFlexibleCount >= 1;
    }

    static long delayMsForSpread(boolean shouldSpread) {
        return shouldSpread ? SPREAD_DELAY_MS : 0L;
    }
}
