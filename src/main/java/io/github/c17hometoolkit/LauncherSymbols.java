package io.github.c17hometoolkit;

/**
 * R8-obfuscated launcher symbols, kept in one place per OplusLauncher build so a new version only
 * needs one more table row instead of edits scattered across every hook.
 *
 * <p>Why not dynamic discovery: the desktop classes we need are renamed to bare tokens ({@code g0},
 * {@code a2}, {@code io7}) with no package to filter on, so a pure-Java scan would have to load and
 * verify hundreds of top-level classes on every launcher start. DexKit solves it in C++ but pulls in
 * kotlin-stdlib and a native library, roughly tripling this module's APK for one lookup, so the
 * version table stays the cheaper trade-off. Unknown builds fall back to the newest row and every
 * hook still validates its own field and method types before binding.
 */
final class LauncherSymbols {
    /** Present in OplusLauncher 17.5.5 (versionCode 170050005). */
    static final long V17_5_5 = 170050005L;
    /** Present in OplusLauncher 17.6.4 (versionCode 170060004). */
    static final long V17_6_4 = 170060004L;

    /** Bare-named predicate class that decides whether the multi-trigger panel is bound. */
    final String predicateClass;
    /** Obfuscated SwipeUpHandler base (com.oplus.quickstep.gesture.c). */
    final String swipeHandlerClass;
    /** Base class of the swipe handler; holds the trigger panel and the multi-panel flag. */
    final String swipeBaseClass;
    /** Predicate's case selector and target fields. */
    final String predicateCaseField;
    final String predicateTargetField;
    /** Swipe handler field holding the MultiTriggerPanelView. */
    final String triggerPanelField;
    /** Swipe handler boolean flag: the binding is a split-and-float trigger panel. */
    final String multiPanelFlagField;
    /** Abstract swipe base fields: activity interface (wg0) and StatefulActivity. */
    final String swipeActivityInterfaceField;
    final String swipeActivityField;
    /** FallbackRecentsView superclass carrying setSwipeUpHandler(WeakReference). */
    final String recentsViewBaseClass;

    private LauncherSymbols(String predicateClass, String swipeHandlerClass, String swipeBaseClass,
                            String predicateCaseField, String predicateTargetField,
                            String triggerPanelField, String multiPanelFlagField,
                            String swipeActivityInterfaceField, String swipeActivityField,
                            String recentsViewBaseClass) {
        this.predicateClass = predicateClass;
        this.swipeHandlerClass = swipeHandlerClass;
        this.swipeBaseClass = swipeBaseClass;
        this.predicateCaseField = predicateCaseField;
        this.predicateTargetField = predicateTargetField;
        this.triggerPanelField = triggerPanelField;
        this.multiPanelFlagField = multiPanelFlagField;
        this.swipeActivityInterfaceField = swipeActivityInterfaceField;
        this.swipeActivityField = swipeActivityField;
        this.recentsViewBaseClass = recentsViewBaseClass;
    }

    private static final LauncherSymbols V17_5_5_SYMBOLS = new LauncherSymbols(
            "g0",
            "com.oplus.quickstep.gesture.c",
            "i3",
            "a",
            "b",
            "a2",
            "X1",
            "B",
            "X",
            "io7");

    /**
     * OplusLauncher 17.6.4. R8 renamed the predicate fields and moved the fallback recents view
     * base from io7 to er7; the trigger panel field moved from a2/X1 to e2/b2. The synthetic
     * predicate g0 now carries only the handler in field a (no case selector).
     */
    private static final LauncherSymbols V17_6_4_SYMBOLS = new LauncherSymbols(
            "g0",
            "com.oplus.quickstep.gesture.c",
            "i3",
            null,
            "a",
            "e2",
            "b2",
            "B",
            "X",
            "er7");

    /** Newest known table row; unverified builds still benefit from per-hook structural checks. */
    static LauncherSymbols forVersion(long versionCode) {
        if (versionCode == V17_6_4) return V17_6_4_SYMBOLS;
        return V17_5_5_SYMBOLS;
    }

    boolean isComplete() {
        return predicateClass != null && !predicateClass.isEmpty()
                && swipeHandlerClass != null && !swipeHandlerClass.isEmpty();
    }
}
