package io.github.c17hometoolkit;

public class TriggerFocusPolicyTest {
    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void assertFalse(boolean cond, String msg) {
        if (cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) {
        // Repro case: FallbackRecentsView zoomed at 1.538x in BACKGROUND_APP while
        // MultiTriggerPanelView is visible (alpha=1.0) with selectedType == 0.
        assertTrue(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 0, true, 1.0f, 1.5384617f, 1.5384617f),
                "zoomed FallbackRecentsView with visible panel should hide adjacent cards");

        // Panel partially faded in while zoomed
        assertTrue(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 0, true, 0.2f, 1.3f, 1.3f),
                "partially visible panel with zoomed FallbackRecentsView should hide adjacent cards");

        // Hovering on floating-window / split-screen target hides even at normal scale
        assertTrue(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 2, false, 0.0f, 1.0f, 1.0f),
                "non-zero selectedType should always hide adjacent cards on fallback");

        // Returning to type 0 while still zoomed with panel visible keeps cards hidden
        assertTrue(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 0, true, 1.0f, 1.5384617f, 1.0f),
                "zoomed X scale alone with visible panel should keep adjacent cards hidden");

        // Negative: stock LauncherRecentsView must never be touched
        assertFalse(TriggerFocusPolicy.shouldHideOtherTaskViews(
                false, 0, true, 1.0f, 1.5384617f, 1.5384617f),
                "stock LauncherRecentsView must not be hidden");
        assertFalse(TriggerFocusPolicy.shouldHideOtherTaskViews(
                false, 2, true, 1.0f, 1.5384617f, 1.5384617f),
                "stock LauncherRecentsView must not be hidden even when selectedType != 0");

        // Negative: normal settled Recents (scale 1.0) with unselected panel
        assertFalse(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 0, true, 1.0f, 1.0f, 1.0f),
                "unzoomed Overview must keep adjacent cards visible");

        // Negative: quick-switch / hidden panel even when zoomed
        assertFalse(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 0, false, 1.0f, 1.5384617f, 1.5384617f),
                "invisible panel (quick-switch) must keep adjacent cards visible");
        assertFalse(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 0, true, 0.0f, 1.5384617f, 1.5384617f),
                "zero-alpha panel must keep adjacent cards visible");

        // Negative: NaN / Infinity values are treated safely
        assertFalse(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 0, true, Float.NaN, 1.5384617f, 1.5384617f),
                "NaN panel alpha must not hide");
        assertFalse(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 0, true, 1.0f, Float.NaN, Float.POSITIVE_INFINITY),
                "NaN/Infinite scale must not hide");

        // State transitions to DEFAULT/HOME restore visibility (defer while still zoomed)
        assertTrue(TriggerFocusPolicy.shouldRestoreOnStateChange(true),
                "DEFAULT/HOME transition should restore");
        assertFalse(TriggerFocusPolicy.shouldRestoreOnStateChange(false),
                "BACKGROUND_APP transition should not force restore");
        assertFalse(TriggerFocusPolicy.shouldRestoreImmediatelyOnStateChange(true, 1.5384617f, 1.5384617f),
                "onStateTransitionStart(DEFAULT) while still at 1.538x must defer restore");
        assertFalse(TriggerFocusPolicy.shouldRestoreImmediatelyOnStateChange(true, 1.03f, 1.0f),
                "onStateTransitionStart(DEFAULT) above 1.02x hysteresis floor must defer restore");
        assertTrue(TriggerFocusPolicy.shouldRestoreImmediatelyOnStateChange(true, 1.02f, 1.0f),
                "onStateTransitionStart(DEFAULT) at <=1.02x restores immediately");
        assertTrue(TriggerFocusPolicy.shouldRestoreImmediatelyOnStateChange(true, 1.0f, 1.0f),
                "settled DEFAULT scale 1.0x restores immediately");
        assertFalse(TriggerFocusPolicy.shouldRestoreImmediatelyOnStateChange(false, 1.0f, 1.0f),
                "BACKGROUND_APP state change must not force restore");

        // M5-fix4: slow-swipe hysteresis — once hidden while panel visible, dipping below 1.05x
        // or briefly dipping panelAlpha to 0.0094f must NOT prematurely restore cards during drag.
        assertTrue(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 0, true, 1.0f, 0.7829f, 0.7829f, true, false),
                "active drag dip to 0.78x must keep hidden cards suppressed to prevent pullback enlargement");
        assertTrue(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 0, true, 1.0f, 1.4475f, 1.4475f, true, false),
                "pullback re-expansion to 1.45x stays suppressed");
        assertTrue(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 0, true, 0.0094f, 1.072f, 1.072f, true, false),
                "panelAlpha jitter at 0.0094f (>0.005f) must not flicker-restore");
        assertFalse(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 0, true, 0.015f, 1.25f, 1.25f, false, false),
                "entry threshold requires panelAlpha >= 0.02f to avoid sub-threshold flicker");
        assertFalse(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 0, true, 0.004f, 1.538f, 1.538f, true, false),
                "panelAlpha <= 0.005f releases hidden cards");
        assertFalse(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 0, false, 1.0f, 1.538f, 1.538f, true, false),
                "invisible panel releases hidden cards");

        // M5-fix4: committed RECENTS settle keeps hiding while zoomed, restores once <= 1.02x
        assertTrue(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 0, true, 1.0f, 1.538f, 1.538f, true, true),
                "RECENTS settle at 1.538x keeps adjacent cards hidden");
        assertTrue(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 0, true, 1.0f, 1.038f, 1.038f, true, true),
                "RECENTS settle at 1.038x waits until <= 1.02x hysteresis floor");
        assertFalse(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 0, true, 1.0f, 1.015f, 1.015f, true, true),
                "RECENTS settle at 1.015x restores smoothly");
        assertTrue(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 2, true, 1.0f, 1.0f, 1.0f, true, true),
                "floating-window selection always keeps adjacent cards hidden even when settling");

        // M5-fix4: bottom horizontal quick-switch never hides adjacent cards
        assertFalse(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 0, true, 0.0f, 1.5384617f, 1.5384617f, false, false),
                "quick-switch with alpha=0.0 must never hide adjacent cards");
        assertFalse(TriggerFocusPolicy.shouldHideOtherTaskViews(
                true, 0, true, 0.0f, 1.5384617f, 1.5384617f, true, false),
                "quick-switch init transient returning to alpha=0.0 releases immediately");

        // M5-fix4: fade restore only after >=20ms hidden and originally visible with alpha > 0.01f
        assertFalse(TriggerFocusPolicy.shouldUseRestoreFade(1L, 0, 1.0f),
                "1ms transient toggle (quick-switch init) must restore synchronously without fade");
        assertFalse(TriggerFocusPolicy.shouldUseRestoreFade(100L, 4, 1.0f),
                "originally INVISIBLE card must not fade in");
        assertFalse(TriggerFocusPolicy.shouldUseRestoreFade(100L, 0, 0.0f),
                "zero-alpha card must not fade in");
        assertTrue(TriggerFocusPolicy.shouldUseRestoreFade(250L, 0, 1.0f),
                "hidden >= 20ms visible card restores with fade");

        // M5-fix4: native write-back of VISIBLE onto already-tracked card must be re-suppressed
        assertTrue(TriggerFocusPolicy.shouldResuppressTrackedView(0, 4),
                "tracked card reverted to VISIBLE(0) must be re-suppressed to INVISIBLE(4)");
        assertTrue(TriggerFocusPolicy.shouldResuppressTrackedView(8, 4),
                "tracked card reverted to GONE(8) must be re-suppressed to INVISIBLE(4)");
        assertFalse(TriggerFocusPolicy.shouldResuppressTrackedView(4, 4),
                "already INVISIBLE(4) tracked card needs no extra write");

        System.out.println("TriggerFocusPolicyTest: ALL PASSED");
    }
}
