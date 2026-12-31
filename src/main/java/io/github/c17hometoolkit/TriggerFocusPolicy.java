package io.github.c17hometoolkit;

/**
 * Pure-Java decision policy for hiding non-running TaskViews on FallbackRecentsView
 * while the MultiTriggerPanelView overlay is active.
 *
 * <p>On ColorOS 17.6.4 with a third-party Home launcher, RecentsActivity stays in
 * BACKGROUND_APP (scaleX/Y = getMaxScaleForFullScreen() ≈ 1.538x) during the swipe-up
 * gesture even after MultiTriggerPanelView fades in (split / floating-window icons visible,
 * selectedType == 0). Leaving adjacent OplusStackTaskView cards visible inside that zoomed
 * FallbackRecentsView magnifies them to ~1.46-1.54x full-screen height behind the dragged
 * running-task leash and covers the left trigger button.
 */
final class TriggerFocusPolicy {
    static final float PANEL_VISIBLE_ALPHA = 0.01f;
    static final float PANEL_HIDE_ALPHA = 0.02f;
    static final float PANEL_KEEP_HIDDEN_ALPHA = 0.005f;
    static final float ZOOMED_RECENTS_SCALE = 1.05f;
    static final float ZOOMED_RESTORE_SCALE = 1.02f;
    static final long RESTORE_FADE_DURATION_MS = 120L;
    static final long RESTORE_FADE_MIN_HIDDEN_MS = 20L;
    private static final float MIN_FADE_ALPHA = 0.01f;
    private static final int VIEW_VISIBLE = 0;

    private TriggerFocusPolicy() {}

    static boolean shouldHideOtherTaskViews(
            boolean isFallbackRecents,
            int selectedType,
            boolean panelVisible,
            float panelAlpha,
            float recentsScaleX,
            float recentsScaleY) {
        return shouldHideOtherTaskViews(
                isFallbackRecents, selectedType, panelVisible, panelAlpha,
                recentsScaleX, recentsScaleY, false, false);
    }

    /**
     * Hysteretic decision for hiding non-running TaskViews on FallbackRecentsView.
     *
     * <ul>
     *   <li>Entry requires {@code panelVisible && panelAlpha >= 0.02f} AND zoomed scale
     *       ({@code > 1.05f}), so bottom horizontal quick-switch (panelAlpha == 0) and settled
     *       Overview (scale == 1.0) are never hidden.</li>
     *   <li>Once hidden during an active BACKGROUND_APP drag, keep cards hidden while the panel
     *       remains visible ({@code panelAlpha > 0.005f}) even if scaleX/Y dips below 1.05f;
     *       otherwise pausing or pulling back re-expands already-restored cards to ~1.45-1.54x.</li>
     *   <li>Once the gesture commits to {@code RECENTS} ({@code recentsSettling == true}),
     *       restore as soon as scale settles to {@code <= 1.02f}.</li>
     * </ul>
     */
    static boolean shouldHideOtherTaskViews(
            boolean isFallbackRecents,
            int selectedType,
            boolean panelVisible,
            float panelAlpha,
            float recentsScaleX,
            float recentsScaleY,
            boolean currentlyHidden,
            boolean recentsSettling) {
        if (!isFallbackRecents) return false;
        if (selectedType != 0) return true;
        if (!currentlyHidden) {
            boolean panelShown = panelVisible && isAlphaAtLeast(panelAlpha, PANEL_HIDE_ALPHA);
            boolean recentsZoomed = isZoomedScale(recentsScaleX) || isZoomedScale(recentsScaleY);
            return panelShown && recentsZoomed;
        }
        if (!panelVisible || !isAlphaAbove(panelAlpha, PANEL_KEEP_HIDDEN_ALPHA)) {
            return false;
        }
        if (recentsSettling) {
            return isStillZoomedForRestore(recentsScaleX, recentsScaleY);
        }
        return true;
    }

    static boolean shouldRestoreOnStateChange(boolean isOverviewOrHomeState) {
        return isOverviewOrHomeState;
    }

    /**
     * Defer restoring on {@code onStateTransitionStart(DEFAULT/HOME)} while FallbackRecentsView
     * is still zoomed above {@link #ZOOMED_RESTORE_SCALE} so oversized adjacent cards never flash.
     */
    static boolean shouldRestoreImmediatelyOnStateChange(
            boolean isOverviewOrHomeState,
            float recentsScaleX,
            float recentsScaleY) {
        if (!isOverviewOrHomeState) return false;
        return !isStillZoomedForRestore(recentsScaleX, recentsScaleY);
    }

    /**
     * Restore with a short alpha fade only when cards were hidden for at least one frame and were
     * originally visible with non-trivial alpha; sub-frame transient toggles (e.g. quick-switch
     * init alpha 1.0 -> 0.0 within 1ms) restore synchronously without touching alpha.
     */
    static boolean shouldUseRestoreFade(
            long hiddenDurationMs,
            int savedVisibility,
            float currentAlpha) {
        return hiddenDurationMs >= RESTORE_FADE_MIN_HIDDEN_MS
                && savedVisibility == VIEW_VISIBLE
                && Float.isFinite(currentAlpha)
                && currentAlpha > MIN_FADE_ALPHA;
    }

    /** Keep already-tracked cards suppressed if native layout/reset code flips them back to VISIBLE. */
    static boolean shouldResuppressTrackedView(int currentVisibility, int invisibleConst) {
        return currentVisibility != invisibleConst;
    }

    static boolean isVisibleAlpha(float alpha) {
        return isAlphaAbove(alpha, PANEL_VISIBLE_ALPHA);
    }

    static boolean isAlphaAbove(float alpha, float threshold) {
        return Float.isFinite(alpha) && alpha > threshold;
    }

    static boolean isAlphaAtLeast(float alpha, float threshold) {
        return Float.isFinite(alpha) && alpha >= threshold;
    }

    static boolean isZoomedScale(float scale) {
        return Float.isFinite(scale) && scale > ZOOMED_RECENTS_SCALE;
    }

    static boolean isStillZoomedForRestore(float recentsScaleX, float recentsScaleY) {
        return (Float.isFinite(recentsScaleX) && recentsScaleX > ZOOMED_RESTORE_SCALE)
                || (Float.isFinite(recentsScaleY) && recentsScaleY > ZOOMED_RESTORE_SCALE);
    }
}
