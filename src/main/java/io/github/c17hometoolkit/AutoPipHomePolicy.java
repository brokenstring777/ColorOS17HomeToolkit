package io.github.c17hometoolkit;

/**
 * Pure-Java decision policy for forcing third-party Home launch in
 * {@code FallbackSwipeHandler.createHomeAnimationFactory} ({@code lp3.q}) when an
 * auto-PiP app (e.g. YouTube with {@code isAutoPipEnabled=true}) enters a floating
 * window or split-screen trigger target.
 *
 * <p>On ColorOS 17 ({@code OplusLauncher 17.6.4}), {@code gesture.c.D0} passes
 * {@code PictureInPictureParams.isAutoEnterEnabled()} into {@code lp3.q(..., isAutoPip, ...)}.
 * When {@code isAutoPip} is {@code true}, {@code lp3.q} stores {@code V3 = true} and skips
 * {@code M2()} (launching the third-party Home), expecting {@code lp3.x()} to launch Home later.
 * However, {@code gesture.c.v()} returns early on {@code TO_FLOAT_WINDOW} /
 * {@code TO_SPLIT_WINDOW} without calling {@code lp3.x()}, while system_server suppresses
 * auto-PiP ({@code interceptEnterPIPMode}). The transparent {@code RecentsActivity} therefore
 * stays behind the floating window, exposing the bare wallpaper instead of the Home launcher.
 */
final class AutoPipHomePolicy {
    static final int SELECTED_TYPE_NONE = 0;
    /** Capsule trigger target ({@code F0}); continues into {@code lp3.x()} so keep native auto-PiP. */
    static final int SELECTED_TYPE_CAPSULE = 4;

    private AutoPipHomePolicy() {}

    static boolean shouldForceHomeLaunch(
            boolean isFallbackHandler,
            boolean isAutoPip,
            int selectedType,
            boolean inSelected) {
        if (!isFallbackHandler || !isAutoPip) return false;
        if (selectedType == SELECTED_TYPE_CAPSULE) return false;
        return selectedType != SELECTED_TYPE_NONE || inSelected;
    }
}
