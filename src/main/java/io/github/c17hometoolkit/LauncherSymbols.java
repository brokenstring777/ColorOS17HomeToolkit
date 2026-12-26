package io.github.c17hometoolkit;

import java.lang.reflect.Field;

/**
 * R8-obfuscated OplusLauncher symbols, kept in one place per build so a new version only needs
 * one more table row instead of edits scattered across every hook.
 *
 * <p>Why not runtime DexKit: the desktop classes we need are renamed to bare tokens ({@code g0},
 * {@code e2}, {@code er7}) with no package to filter on. DexKit solves it in C++ but pulls in
 * kotlin-stdlib and a native library, roughly tripling this module's APK. Instead we keep a
 * single declarative table here and generate candidate rows offline with
 * {@code tools/find_launcher_symbols.py}. Each builtin row is fully self-contained (no shared mutable
 * defaults); forVersion is exact-match only, and unknown builds explicitly use priorCandidateFor as an
 * unverified prior plus per-key/group structural validation.
 */
final class LauncherSymbols {
    /** Present in OplusLauncher 17.5.5 (versionCode 170050005). */
    static final long V17_5_5 = 170050005L;
    /** Present in OplusLauncher 17.6.4 (versionCode 170060004). */
    static final long V17_6_4 = 170060004L;

    final long versionCode;
    final String versionLabel;

    // Shared core / gesture classes.
    final String swipeHandlerClass;
    final String swipeBaseClass;
    final String swipeActivityInterfaceField;
    final String swipeActivityField;
    final String recentsViewBaseClass;
    final String fallbackSwipeClass;
    final String homeObserverClass;
    final String remoteTargetClass;
    final String deviceStateClass;
    final String rotHelperClass;
    final String recentsStateClass;
    final String recentsStateDefaultField;
    final String recentsStateHomeField;
    final String fallbackRecentsFieldOnSwipe;
    final boolean recentsGestureEndOnSuper;
    final String recentsGestureEndMethod;

    // Hook 1: MultiTriggerPanelView injection & focus hiding.
    final String predicateClass;
    final String predicateCaseField;       // nullable when synthetic predicate has no case selector
    final String predicateTargetField;
    final String triggerPanelField;
    final String multiPanelFlagField;
    final String triggerSelectedTypeField;
    final String triggerListenerClass;     // nullable (17.6.4+ TriggerFocusHook)
    final String triggerListenerHandlerField;
    final String triggerListenerTypeField;
    final String triggerFocusRecentsBaseClass;
    final String resetTriggerPanelMethod;

    // Hook 2: Fallback home surface visibility.
    final String surfacePropertiesClass;
    final String surfaceShowMethod;
    final String homeTransformMethod;
    final String endRunningAnimMethod;
    final String finishToHomeMethod;

    // Hook 3: Closing-app HOME target guard.
    final String rectTransformHelperClass;
    final String rectTransformAnimTypeField;
    final String rectTransformIsAppTargetMethod;
    final String remoteTargetActivityTypeField;
    final String homeObserverIsOtherDeskMethod;
    final String swipeToHomeEnumClass;     // nullable (falls back to String.valueOf == "SWIPE_TO_HOME")
    final String swipeToHomeEnumField;

    // Hook 4: RecentsActivity configuration recreation guard.
    final String stateCallbackClass;
    final String stateCallbackRawField;
    final String stateCallbackSetMethod;
    final String swipeStateCallbackField;
    final String swipeRecentsControllerField;
    final String swipeActivityInitField;
    final String swipeUiStatesField;
    final String swipeInvalidatedField;
    final String swipeResetListenersMethod;
    final String swipeInitStatesMethod;
    final String lifecycleOwnerField;

    // Hook 5: Three-button Home key fix.
    final String taskAnimManagerClass;
    final String amwClass;
    final String amwInstanceField;
    final String amwGetRunningTaskMethod;
    final String tisObserverField;
    final String homeObserverSameField;
    final String homeObserverIntentField;
    final String tisGetDeviceStateMethod;
    final String deviceIsButtonNavMethod;
    final String tisGetTaskAnimMgrMethod;
    final String taskAnimRunningMethod;
    final String tisSimulateUpSlideMethod;

    // Hook 6: Gesture Home completion animation skip.
    final String swipeAnimateMethod;
    final String fallbackTaskAppearedMethod;
    final String logicDeviceField;
    final String deviceIsGesturalMethod;
    final String deviceRotHelperField;
    final String rotHelperActiveRotMethod;
    final String rotHelperDisplayRotField;
    final String swipeIsLandscapeField;    // nullable (falls back to rotHelper)
    final String fallbackPendingHomeFactoryField;
    final String swipeParallelAnimField;
    final String selectedFlagClass;        // nullable
    final String selectedFlagField;        // nullable
    final String homeFactoryClass;         // nullable (17.5.5 fo3.D override)
    final String homeFactoryOwnerField;
    final String homeFactoryAlphaField;
    final String homeFactoryShiftField;
    final String homeFactoryUpdateMethod;
    final String animatedFloatClass;
    final String animatedFloatUpdateMethod;

    // Hook 7: Landscape virtual rotation, panel reset & deferred Home launch.
    final String recentsActivityInterfaceClass;
    final String baseActivityInterfaceClass;
    final String orientedStateClass;
    final String recentsInterfaceInstanceField;
    final String virtualRotationField;
    final String foldHelperClass;          // nullable
    final String foldHelperCheckMethod;    // nullable
    final String recentsViewActivityOwnerClass; // nullable
    final String recentsViewActivityField; // nullable
    final String recentsViewResetMethod;   // nullable
    final String panelAlreadyResetField;
    final String panelResetMethod;
    final String logicContextField;        // nullable (deferred Home launch)
    final String logicGestureStateField;
    final String gestureStateClass;
    final String gestureStateHomeIntentField;
    final String zoomInfoClass;
    final String animListenerClass;
    final String animListenerHandlerField;
    final String fallbackStartHomeMethod;
    final String swipeFinishZoomMethod;

    // PanoramaHomeHook.
    final String homeObserverRefreshMethod;
    final String homeObserverCurrentMethod;

    // RecentsStackHook.
    final String stackConfigClass;
    final String stackCapabilityMethod;

    // RecentsHomeCardHook.
    final String taskGroupClass;
    final String recentsRemoteTargetClass;
    final String taskGroupFirstField;
    final String taskGroupSecondField;
    final String fallbackHomeTaskField;
    final String gestureEndRecentsField;
    final String fallbackBindGroupsMethod;
    final boolean fallbackBindGroupsOnSuper;
    final String fallbackShouldAddStubMethod;
    final String fallbackPrepareGestureEndMethod;

    // RecentsLayoutPresetHook.
    final String recentsStateControllerClass;
    final String layoutManagerClass;
    final String layoutMergeClass;
    final String layoutV2FlagClass;        // nullable (when omitted, stacked setting is authoritative)
    final String layoutV2FlagMethod;       // nullable
    final String layoutSetActivePresetMethod;
    final String layoutActivePresetField;
    final String layoutAppliedPresetField;
    final String layoutRuntimeStateField;
    final String layoutActiveMergeField;
    final String layoutMergeTargetField;
    final String layoutStateControllerViewField;
    final String layoutStackPresetField;
    final String layoutIdleRuntimeField;
    final String layoutStackedSettingMethod;

    // RecentsTaskScaleHook.
    final String taskOrientedStateClass;
    final String taskBindMethod;
    final String taskViewResetMethod;
    final String stackLaunchAnimField;
    final String stackAdjacentAnimField;
    final String stackPressedField;
    final String oplusTaskLaunchAnimField;
    final String oplusTaskAdjacentAnimField;
    final String taskSnapshotScaleField;
    final String taskActivityField;

    // RecentsThumbnailHook.
    final String thumbOwnerField;
    final String thumbTaskField;
    final String thumbHelperField;
    final String thumbSkipFloatDrawField;
    final String thumbDataField;
    final String thumbDataInsetsField;
    final String thumbHelperMatrixField;
    final String thumbHelperExtField;
    final String thumbPositionMethod;
    final String thumbClipTopField;
    final String thumbClipSideField;
    final String thumbClipScaleField;
    final String thumbRefreshMethod;

    private LauncherSymbols(Builder b) {
        this.versionCode = b.versionCode;
        this.versionLabel = b.versionLabel;
        this.swipeHandlerClass = b.swipeHandlerClass;
        this.swipeBaseClass = b.swipeBaseClass;
        this.swipeActivityInterfaceField = b.swipeActivityInterfaceField;
        this.swipeActivityField = b.swipeActivityField;
        this.recentsViewBaseClass = b.recentsViewBaseClass;
        this.fallbackSwipeClass = b.fallbackSwipeClass;
        this.homeObserverClass = b.homeObserverClass;
        this.remoteTargetClass = b.remoteTargetClass;
        this.deviceStateClass = b.deviceStateClass;
        this.rotHelperClass = b.rotHelperClass;
        this.recentsStateClass = b.recentsStateClass;
        this.recentsStateDefaultField = b.recentsStateDefaultField;
        this.recentsStateHomeField = b.recentsStateHomeField;
        this.fallbackRecentsFieldOnSwipe = b.fallbackRecentsFieldOnSwipe;
        this.recentsGestureEndOnSuper = b.recentsGestureEndOnSuper;
        this.recentsGestureEndMethod = b.recentsGestureEndMethod;

        this.predicateClass = b.predicateClass;
        this.predicateCaseField = b.predicateCaseField;
        this.predicateTargetField = b.predicateTargetField;
        this.triggerPanelField = b.triggerPanelField;
        this.multiPanelFlagField = b.multiPanelFlagField;
        this.triggerSelectedTypeField = b.triggerSelectedTypeField;
        this.triggerListenerClass = b.triggerListenerClass;
        this.triggerListenerHandlerField = b.triggerListenerHandlerField;
        this.triggerListenerTypeField = b.triggerListenerTypeField;
        this.triggerFocusRecentsBaseClass = b.triggerFocusRecentsBaseClass;
        this.resetTriggerPanelMethod = b.resetTriggerPanelMethod;

        this.surfacePropertiesClass = b.surfacePropertiesClass;
        this.surfaceShowMethod = b.surfaceShowMethod;
        this.homeTransformMethod = b.homeTransformMethod;
        this.endRunningAnimMethod = b.endRunningAnimMethod;
        this.finishToHomeMethod = b.finishToHomeMethod;

        this.rectTransformHelperClass = b.rectTransformHelperClass;
        this.rectTransformAnimTypeField = b.rectTransformAnimTypeField;
        this.rectTransformIsAppTargetMethod = b.rectTransformIsAppTargetMethod;
        this.remoteTargetActivityTypeField = b.remoteTargetActivityTypeField;
        this.homeObserverIsOtherDeskMethod = b.homeObserverIsOtherDeskMethod;
        this.swipeToHomeEnumClass = b.swipeToHomeEnumClass;
        this.swipeToHomeEnumField = b.swipeToHomeEnumField;

        this.stateCallbackClass = b.stateCallbackClass;
        this.stateCallbackRawField = b.stateCallbackRawField;
        this.stateCallbackSetMethod = b.stateCallbackSetMethod;
        this.swipeStateCallbackField = b.swipeStateCallbackField;
        this.swipeRecentsControllerField = b.swipeRecentsControllerField;
        this.swipeActivityInitField = b.swipeActivityInitField;
        this.swipeUiStatesField = b.swipeUiStatesField;
        this.swipeInvalidatedField = b.swipeInvalidatedField;
        this.swipeResetListenersMethod = b.swipeResetListenersMethod;
        this.swipeInitStatesMethod = b.swipeInitStatesMethod;
        this.lifecycleOwnerField = b.lifecycleOwnerField;

        this.taskAnimManagerClass = b.taskAnimManagerClass;
        this.amwClass = b.amwClass;
        this.amwInstanceField = b.amwInstanceField;
        this.amwGetRunningTaskMethod = b.amwGetRunningTaskMethod;
        this.tisObserverField = b.tisObserverField;
        this.homeObserverSameField = b.homeObserverSameField;
        this.homeObserverIntentField = b.homeObserverIntentField;
        this.tisGetDeviceStateMethod = b.tisGetDeviceStateMethod;
        this.deviceIsButtonNavMethod = b.deviceIsButtonNavMethod;
        this.tisGetTaskAnimMgrMethod = b.tisGetTaskAnimMgrMethod;
        this.taskAnimRunningMethod = b.taskAnimRunningMethod;
        this.tisSimulateUpSlideMethod = b.tisSimulateUpSlideMethod;

        this.swipeAnimateMethod = b.swipeAnimateMethod;
        this.fallbackTaskAppearedMethod = b.fallbackTaskAppearedMethod;
        this.logicDeviceField = b.logicDeviceField;
        this.deviceIsGesturalMethod = b.deviceIsGesturalMethod;
        this.deviceRotHelperField = b.deviceRotHelperField;
        this.rotHelperActiveRotMethod = b.rotHelperActiveRotMethod;
        this.rotHelperDisplayRotField = b.rotHelperDisplayRotField;
        this.swipeIsLandscapeField = b.swipeIsLandscapeField;
        this.fallbackPendingHomeFactoryField = b.fallbackPendingHomeFactoryField;
        this.swipeParallelAnimField = b.swipeParallelAnimField;
        this.selectedFlagClass = b.selectedFlagClass;
        this.selectedFlagField = b.selectedFlagField;
        this.homeFactoryClass = b.homeFactoryClass;
        this.homeFactoryOwnerField = b.homeFactoryOwnerField;
        this.homeFactoryAlphaField = b.homeFactoryAlphaField;
        this.homeFactoryShiftField = b.homeFactoryShiftField;
        this.homeFactoryUpdateMethod = b.homeFactoryUpdateMethod;
        this.animatedFloatClass = b.animatedFloatClass;
        this.animatedFloatUpdateMethod = b.animatedFloatUpdateMethod;

        this.recentsActivityInterfaceClass = b.recentsActivityInterfaceClass;
        this.baseActivityInterfaceClass = b.baseActivityInterfaceClass;
        this.orientedStateClass = b.orientedStateClass;
        this.recentsInterfaceInstanceField = b.recentsInterfaceInstanceField;
        this.virtualRotationField = b.virtualRotationField;
        this.foldHelperClass = b.foldHelperClass;
        this.foldHelperCheckMethod = b.foldHelperCheckMethod;
        this.recentsViewActivityOwnerClass = b.recentsViewActivityOwnerClass;
        this.recentsViewActivityField = b.recentsViewActivityField;
        this.recentsViewResetMethod = b.recentsViewResetMethod;
        this.panelAlreadyResetField = b.panelAlreadyResetField;
        this.panelResetMethod = b.panelResetMethod;
        this.logicContextField = b.logicContextField;
        this.logicGestureStateField = b.logicGestureStateField;
        this.gestureStateClass = b.gestureStateClass;
        this.gestureStateHomeIntentField = b.gestureStateHomeIntentField;
        this.zoomInfoClass = b.zoomInfoClass;
        this.animListenerClass = b.animListenerClass;
        this.animListenerHandlerField = b.animListenerHandlerField;
        this.fallbackStartHomeMethod = b.fallbackStartHomeMethod;
        this.swipeFinishZoomMethod = b.swipeFinishZoomMethod;

        this.homeObserverRefreshMethod = b.homeObserverRefreshMethod;
        this.homeObserverCurrentMethod = b.homeObserverCurrentMethod;

        this.stackConfigClass = b.stackConfigClass;
        this.stackCapabilityMethod = b.stackCapabilityMethod;

        this.taskGroupClass = b.taskGroupClass;
        this.recentsRemoteTargetClass = b.recentsRemoteTargetClass;
        this.taskGroupFirstField = b.taskGroupFirstField;
        this.taskGroupSecondField = b.taskGroupSecondField;
        this.fallbackHomeTaskField = b.fallbackHomeTaskField;
        this.gestureEndRecentsField = b.gestureEndRecentsField;
        this.fallbackBindGroupsMethod = b.fallbackBindGroupsMethod;
        this.fallbackBindGroupsOnSuper = b.fallbackBindGroupsOnSuper;
        this.fallbackShouldAddStubMethod = b.fallbackShouldAddStubMethod;
        this.fallbackPrepareGestureEndMethod = b.fallbackPrepareGestureEndMethod;

        this.recentsStateControllerClass = b.recentsStateControllerClass;
        this.layoutManagerClass = b.layoutManagerClass;
        this.layoutMergeClass = b.layoutMergeClass;
        this.layoutV2FlagClass = b.layoutV2FlagClass;
        this.layoutV2FlagMethod = b.layoutV2FlagMethod;
        this.layoutSetActivePresetMethod = b.layoutSetActivePresetMethod;
        this.layoutActivePresetField = b.layoutActivePresetField;
        this.layoutAppliedPresetField = b.layoutAppliedPresetField;
        this.layoutRuntimeStateField = b.layoutRuntimeStateField;
        this.layoutActiveMergeField = b.layoutActiveMergeField;
        this.layoutMergeTargetField = b.layoutMergeTargetField;
        this.layoutStateControllerViewField = b.layoutStateControllerViewField;
        this.layoutStackPresetField = b.layoutStackPresetField;
        this.layoutIdleRuntimeField = b.layoutIdleRuntimeField;
        this.layoutStackedSettingMethod = b.layoutStackedSettingMethod;

        this.taskOrientedStateClass = b.taskOrientedStateClass;
        this.taskBindMethod = b.taskBindMethod;
        this.taskViewResetMethod = b.taskViewResetMethod;
        this.stackLaunchAnimField = b.stackLaunchAnimField;
        this.stackAdjacentAnimField = b.stackAdjacentAnimField;
        this.stackPressedField = b.stackPressedField;
        this.oplusTaskLaunchAnimField = b.oplusTaskLaunchAnimField;
        this.oplusTaskAdjacentAnimField = b.oplusTaskAdjacentAnimField;
        this.taskSnapshotScaleField = b.taskSnapshotScaleField;
        this.taskActivityField = b.taskActivityField;

        this.thumbOwnerField = b.thumbOwnerField;
        this.thumbTaskField = b.thumbTaskField;
        this.thumbHelperField = b.thumbHelperField;
        this.thumbSkipFloatDrawField = b.thumbSkipFloatDrawField;
        this.thumbDataField = b.thumbDataField;
        this.thumbDataInsetsField = b.thumbDataInsetsField;
        this.thumbHelperMatrixField = b.thumbHelperMatrixField;
        this.thumbHelperExtField = b.thumbHelperExtField;
        this.thumbPositionMethod = b.thumbPositionMethod;
        this.thumbClipTopField = b.thumbClipTopField;
        this.thumbClipSideField = b.thumbClipSideField;
        this.thumbClipScaleField = b.thumbClipScaleField;
        this.thumbRefreshMethod = b.thumbRefreshMethod;
    }

    static final LauncherSymbols V17_5_5_SYMBOLS = build1755();
    static final LauncherSymbols V17_6_4_SYMBOLS = build1764();

    private static LauncherSymbols build1755() {
        Builder b = new Builder(V17_5_5, "17.5.5");
        // Self-contained table: every symbol field assigned explicitly (no cross-version inheritance).
        b.swipeHandlerClass = "com.oplus.quickstep.gesture.c";
        b.swipeBaseClass = "i3";
        b.swipeActivityInterfaceField = "B";
        b.swipeActivityField = "X";
        b.recentsViewBaseClass = "io7";
        b.fallbackSwipeClass = "io3";
        b.homeObserverClass = "l28";
        b.remoteTargetClass = "w99";
        b.deviceStateClass = "b09";
        b.rotHelperClass = "pi9";
        b.recentsStateClass = "w09";
        b.recentsStateDefaultField = "j";
        b.recentsStateHomeField = "m";
        b.fallbackRecentsFieldOnSwipe = "Y";
        b.recentsGestureEndMethod = "B2";
        b.predicateClass = "g0";
        b.predicateCaseField = "a";
        b.predicateTargetField = "b";
        b.triggerPanelField = "a2";
        b.multiPanelFlagField = "X1";
        b.triggerSelectedTypeField = "q2";
        b.triggerListenerClass = null;
        b.triggerListenerHandlerField = null;
        b.triggerListenerTypeField = null;
        b.triggerFocusRecentsBaseClass = null;
        b.resetTriggerPanelMethod = null;
        b.surfacePropertiesClass = "wka";
        b.surfaceShowMethod = "m";
        b.homeTransformMethod = "K2";
        b.endRunningAnimMethod = "u";
        b.finishToHomeMethod = "v";
        b.rectTransformHelperClass = "i69";
        b.rectTransformAnimTypeField = "e";
        b.rectTransformIsAppTargetMethod = "h";
        b.remoteTargetActivityTypeField = "s";
        b.homeObserverIsOtherDeskMethod = "b";
        b.swipeToHomeEnumClass = null;
        b.swipeToHomeEnumField = null;
        b.stateCallbackClass = "wo6";
        b.stateCallbackRawField = "e";
        b.stateCallbackSetMethod = "i";
        b.swipeStateCallbackField = "b0";
        b.swipeRecentsControllerField = "V";
        b.swipeActivityInitField = "E";
        b.swipeUiStatesField = "r1";
        b.swipeInvalidatedField = "c1";
        b.swipeResetListenersMethod = "f0";
        b.swipeInitStatesMethod = "K";
        b.lifecycleOwnerField = "c";
        b.taskAnimManagerClass = "gra";
        b.amwClass = "f9";
        b.amwInstanceField = "c";
        b.amwGetRunningTaskMethod = "l";
        b.tisObserverField = "w";
        b.homeObserverSameField = "o";
        b.homeObserverIntentField = "g";
        b.tisGetDeviceStateMethod = "g";
        b.deviceIsButtonNavMethod = "f";
        b.tisGetTaskAnimMgrMethod = "l";
        b.taskAnimRunningMethod = "s";
        b.tisSimulateUpSlideMethod = "H";
        b.swipeAnimateMethod = "D0";
        b.fallbackTaskAppearedMethod = "y1";
        b.logicDeviceField = "s";
        b.deviceIsGesturalMethod = "g";
        b.deviceRotHelperField = "c";
        b.rotHelperActiveRotMethod = "c";
        b.rotHelperDisplayRotField = "r";
        b.swipeIsLandscapeField = "x1";
        b.fallbackPendingHomeFactoryField = "N3";
        b.swipeParallelAnimField = "o0";
        b.selectedFlagClass = "k49";
        b.selectedFlagField = "k";
        b.homeFactoryClass = "fo3";
        b.homeFactoryOwnerField = "C";
        b.homeFactoryAlphaField = "t";
        b.homeFactoryShiftField = "u";
        b.homeFactoryUpdateMethod = "D";
        b.animatedFloatClass = "gh";
        b.animatedFloatUpdateMethod = "f";
        b.recentsActivityInterfaceClass = "un3";
        b.baseActivityInterfaceClass = "wg0";
        b.orientedStateClass = "cn7";
        b.recentsInterfaceInstanceField = "m";
        b.virtualRotationField = "a";
        b.foldHelperClass = "bo9";
        b.foldHelperCheckMethod = "d";
        b.recentsViewActivityOwnerClass = "u29";
        b.recentsViewActivityField = "s1";
        b.recentsViewResetMethod = "K2";
        b.panelAlreadyResetField = "C";
        b.panelResetMethod = "b";
        b.logicContextField = "r";
        b.logicGestureStateField = "t";
        b.gestureStateClass = "h84";
        b.gestureStateHomeIntentField = "c";
        b.zoomInfoClass = "p6c";
        b.animListenerClass = "n67";
        b.animListenerHandlerField = "c";
        b.fallbackStartHomeMethod = "L2";
        b.swipeFinishZoomMethod = "g1";
        b.homeObserverRefreshMethod = "n";
        b.homeObserverCurrentMethod = "a";
        b.stackConfigClass = "wq7";
        b.stackCapabilityMethod = "c";
        b.taskGroupClass = "bc4";
        b.recentsRemoteTargetClass = "wya";
        b.taskGroupFirstField = "a";
        b.taskGroupSecondField = "b";
        b.fallbackHomeTaskField = "C6";
        b.gestureEndRecentsField = "q";
        b.fallbackBindGroupsMethod = "N1";
        b.fallbackShouldAddStubMethod = "W2";
        b.fallbackPrepareGestureEndMethod = "E2";
        b.recentsStateControllerClass = "zn3";
        b.layoutManagerClass = "xu5";
        b.layoutMergeClass = "av5";
        b.layoutV2FlagClass = "xy";
        b.layoutV2FlagMethod = "t0";
        b.layoutSetActivePresetMethod = "n";
        b.layoutActivePresetField = "e";
        b.layoutAppliedPresetField = "f";
        b.layoutRuntimeStateField = "i";
        b.layoutActiveMergeField = "q";
        b.layoutMergeTargetField = "c";
        b.layoutStateControllerViewField = "r";
        b.layoutStackPresetField = "q";
        b.layoutIdleRuntimeField = "c";
        b.layoutStackedSettingMethod = "d";
        b.taskOrientedStateClass = "p09";
        b.taskBindMethod = "D";
        b.taskViewResetMethod = "A";
        b.stackLaunchAnimField = "l2";
        b.stackAdjacentAnimField = "m2";
        b.stackPressedField = "k2";
        b.oplusTaskLaunchAnimField = "r1";
        b.oplusTaskAdjacentAnimField = "L1";
        b.taskSnapshotScaleField = "J";
        b.taskActivityField = "L";
        b.thumbOwnerField = "c";
        b.thumbTaskField = "A";
        b.thumbHelperField = "y";
        b.thumbSkipFloatDrawField = "M";
        b.thumbDataField = "B";
        b.thumbDataInsetsField = "d";
        b.thumbHelperMatrixField = "b";
        b.thumbHelperExtField = "c";
        b.thumbPositionMethod = "b";
        b.thumbClipTopField = "a";
        b.thumbClipSideField = "b";
        b.thumbClipScaleField = "c";
        b.thumbRefreshMethod = "i";
        b.recentsGestureEndOnSuper = false;
        b.fallbackBindGroupsOnSuper = true;
        return new LauncherSymbols(b);
    }

    private static LauncherSymbols build1764() {
        Builder b = new Builder(V17_6_4, "17.6.4");
        // Self-contained table: every symbol field assigned explicitly (no cross-version inheritance).
        b.swipeHandlerClass = "com.oplus.quickstep.gesture.c";
        b.swipeBaseClass = "i3";
        b.swipeActivityInterfaceField = "B";
        b.swipeActivityField = "X";
        b.recentsViewBaseClass = "er7";
        b.fallbackSwipeClass = "lp3";
        b.homeObserverClass = "h58";
        b.remoteTargetClass = "vc9";
        b.deviceStateClass = "w29";
        b.rotHelperClass = "hm9";
        b.recentsStateClass = "w39";
        b.recentsStateDefaultField = "j";
        b.recentsStateHomeField = "m";
        b.fallbackRecentsFieldOnSwipe = "Y";
        b.recentsGestureEndMethod = "B2";
        b.predicateClass = "g0";
        b.predicateCaseField = null;
        b.predicateTargetField = "a";
        b.triggerPanelField = "e2";
        b.multiPanelFlagField = "b2";
        b.triggerSelectedTypeField = "u2";
        b.triggerListenerClass = "t97";
        b.triggerListenerHandlerField = "r";
        b.triggerListenerTypeField = "q";
        b.triggerFocusRecentsBaseClass = "t59";
        b.resetTriggerPanelMethod = "i2";
        b.surfacePropertiesClass = "uoa";
        b.surfaceShowMethod = "m";
        b.homeTransformMethod = "L2";
        b.endRunningAnimMethod = "u";
        b.finishToHomeMethod = "v";
        b.rectTransformHelperClass = "h99";
        b.rectTransformAnimTypeField = "e";
        b.rectTransformIsAppTargetMethod = "h";
        b.remoteTargetActivityTypeField = "s";
        b.homeObserverIsOtherDeskMethod = "b";
        b.swipeToHomeEnumClass = "com.oplus.animation.core.controller.AnimationType";
        b.swipeToHomeEnumField = "A";
        b.stateCallbackClass = "nr6";
        b.stateCallbackRawField = "e";
        b.stateCallbackSetMethod = "i";
        b.swipeStateCallbackField = "b0";
        b.swipeRecentsControllerField = "V";
        b.swipeActivityInitField = "E";
        b.swipeUiStatesField = "t1";
        b.swipeInvalidatedField = "e1";
        b.swipeResetListenersMethod = "f0";
        b.swipeInitStatesMethod = "K";
        b.lifecycleOwnerField = "c";
        b.taskAnimManagerClass = "dva";
        b.amwClass = "i9";
        b.amwInstanceField = "c";
        b.amwGetRunningTaskMethod = "l";
        b.tisObserverField = "w";
        b.homeObserverSameField = "o";
        b.homeObserverIntentField = "g";
        b.tisGetDeviceStateMethod = "h";
        b.deviceIsButtonNavMethod = "f";
        b.tisGetTaskAnimMgrMethod = "m";
        b.taskAnimRunningMethod = "r";
        b.tisSimulateUpSlideMethod = "I";
        b.swipeAnimateMethod = "D0";
        b.fallbackTaskAppearedMethod = "y1";
        b.logicDeviceField = "s";
        b.deviceIsGesturalMethod = "g";
        b.deviceRotHelperField = "c";
        b.rotHelperActiveRotMethod = "c";
        b.rotHelperDisplayRotField = "r";
        b.swipeIsLandscapeField = "z1";
        b.fallbackPendingHomeFactoryField = "R3";
        b.swipeParallelAnimField = "o0";
        b.selectedFlagClass = "i79";
        b.selectedFlagField = "j";
        b.homeFactoryClass = "ip3";
        b.homeFactoryOwnerField = null;
        b.homeFactoryAlphaField = null;
        b.homeFactoryShiftField = null;
        b.homeFactoryUpdateMethod = null;
        b.animatedFloatClass = null;
        b.animatedFloatUpdateMethod = null;
        b.recentsActivityInterfaceClass = "wo3";
        b.baseActivityInterfaceClass = "eh0";
        b.orientedStateClass = "bq7";
        b.recentsInterfaceInstanceField = "m";
        b.virtualRotationField = "a";
        b.foldHelperClass = null;
        b.foldHelperCheckMethod = null;
        b.recentsViewActivityOwnerClass = "t59";
        b.recentsViewActivityField = "s1";
        b.recentsViewResetMethod = "L2";
        b.panelAlreadyResetField = "C";
        b.panelResetMethod = "b";
        b.logicContextField = "r";
        b.logicGestureStateField = "t";
        b.gestureStateClass = "j94";
        b.gestureStateHomeIntentField = "c";
        b.zoomInfoClass = "hac";
        b.animListenerClass = "s97";
        b.animListenerHandlerField = "c";
        b.fallbackStartHomeMethod = "M2";
        b.swipeFinishZoomMethod = "g1";
        b.homeObserverRefreshMethod = "n";
        b.homeObserverCurrentMethod = "a";
        b.stackConfigClass = "ot7";
        b.stackCapabilityMethod = "c";
        b.taskGroupClass = "id4";
        b.recentsRemoteTargetClass = "m2b";
        b.taskGroupFirstField = "a";
        b.taskGroupSecondField = "b";
        b.fallbackHomeTaskField = "C6";
        b.gestureEndRecentsField = "q";
        b.fallbackBindGroupsMethod = "N1";
        b.fallbackShouldAddStubMethod = "X2";
        b.fallbackPrepareGestureEndMethod = "F2";
        b.recentsStateControllerClass = "ap3";
        b.layoutManagerClass = "ix5";
        b.layoutMergeClass = "lx5";
        b.layoutV2FlagClass = null;
        b.layoutV2FlagMethod = null;
        b.layoutSetActivePresetMethod = "n";
        b.layoutActivePresetField = "e";
        b.layoutAppliedPresetField = "f";
        b.layoutRuntimeStateField = "i";
        b.layoutActiveMergeField = "q";
        b.layoutMergeTargetField = "c";
        b.layoutStateControllerViewField = "r";
        b.layoutStackPresetField = "q";
        b.layoutIdleRuntimeField = "c";
        b.layoutStackedSettingMethod = "d";
        b.taskOrientedStateClass = "p39";
        b.taskBindMethod = "D";
        b.taskViewResetMethod = "A";
        b.stackLaunchAnimField = "l2";
        b.stackAdjacentAnimField = "m2";
        b.stackPressedField = "i2";
        b.oplusTaskLaunchAnimField = "r1";
        b.oplusTaskAdjacentAnimField = "L1";
        b.taskSnapshotScaleField = "J";
        b.taskActivityField = "L";
        b.thumbOwnerField = "c";
        b.thumbTaskField = "A";
        b.thumbHelperField = "y";
        b.thumbSkipFloatDrawField = "M";
        b.thumbDataField = "B";
        b.thumbDataInsetsField = "d";
        b.thumbHelperMatrixField = "b";
        b.thumbHelperExtField = "c";
        b.thumbPositionMethod = "b";
        b.thumbClipTopField = "a";
        b.thumbClipSideField = "b";
        b.thumbClipScaleField = "c";
        b.thumbRefreshMethod = "i";
        b.recentsGestureEndOnSuper = true;
        b.fallbackBindGroupsOnSuper = false;
        return new LauncherSymbols(b);
    }

    /** Returns an immutable copy with non-empty String overrides applied by symbol key. */
    LauncherSymbols withStringOverrides(java.util.Map<String, String> overrides) {
        if (overrides == null || overrides.isEmpty()) return this;
        Builder b = new Builder(this.versionCode, this.versionLabel);
        b.swipeHandlerClass = this.swipeHandlerClass;
        b.swipeBaseClass = this.swipeBaseClass;
        b.swipeActivityInterfaceField = this.swipeActivityInterfaceField;
        b.swipeActivityField = this.swipeActivityField;
        b.recentsViewBaseClass = this.recentsViewBaseClass;
        b.fallbackSwipeClass = this.fallbackSwipeClass;
        b.homeObserverClass = this.homeObserverClass;
        b.remoteTargetClass = this.remoteTargetClass;
        b.deviceStateClass = this.deviceStateClass;
        b.rotHelperClass = this.rotHelperClass;
        b.recentsStateClass = this.recentsStateClass;
        b.recentsStateDefaultField = this.recentsStateDefaultField;
        b.recentsStateHomeField = this.recentsStateHomeField;
        b.fallbackRecentsFieldOnSwipe = this.fallbackRecentsFieldOnSwipe;
        b.recentsGestureEndMethod = this.recentsGestureEndMethod;
        b.predicateClass = this.predicateClass;
        b.predicateCaseField = this.predicateCaseField;
        b.predicateTargetField = this.predicateTargetField;
        b.triggerPanelField = this.triggerPanelField;
        b.multiPanelFlagField = this.multiPanelFlagField;
        b.triggerSelectedTypeField = this.triggerSelectedTypeField;
        b.triggerListenerClass = this.triggerListenerClass;
        b.triggerListenerHandlerField = this.triggerListenerHandlerField;
        b.triggerListenerTypeField = this.triggerListenerTypeField;
        b.triggerFocusRecentsBaseClass = this.triggerFocusRecentsBaseClass;
        b.resetTriggerPanelMethod = this.resetTriggerPanelMethod;
        b.surfacePropertiesClass = this.surfacePropertiesClass;
        b.surfaceShowMethod = this.surfaceShowMethod;
        b.homeTransformMethod = this.homeTransformMethod;
        b.endRunningAnimMethod = this.endRunningAnimMethod;
        b.finishToHomeMethod = this.finishToHomeMethod;
        b.rectTransformHelperClass = this.rectTransformHelperClass;
        b.rectTransformAnimTypeField = this.rectTransformAnimTypeField;
        b.rectTransformIsAppTargetMethod = this.rectTransformIsAppTargetMethod;
        b.remoteTargetActivityTypeField = this.remoteTargetActivityTypeField;
        b.homeObserverIsOtherDeskMethod = this.homeObserverIsOtherDeskMethod;
        b.swipeToHomeEnumClass = this.swipeToHomeEnumClass;
        b.swipeToHomeEnumField = this.swipeToHomeEnumField;
        b.stateCallbackClass = this.stateCallbackClass;
        b.stateCallbackRawField = this.stateCallbackRawField;
        b.stateCallbackSetMethod = this.stateCallbackSetMethod;
        b.swipeStateCallbackField = this.swipeStateCallbackField;
        b.swipeRecentsControllerField = this.swipeRecentsControllerField;
        b.swipeActivityInitField = this.swipeActivityInitField;
        b.swipeUiStatesField = this.swipeUiStatesField;
        b.swipeInvalidatedField = this.swipeInvalidatedField;
        b.swipeResetListenersMethod = this.swipeResetListenersMethod;
        b.swipeInitStatesMethod = this.swipeInitStatesMethod;
        b.lifecycleOwnerField = this.lifecycleOwnerField;
        b.taskAnimManagerClass = this.taskAnimManagerClass;
        b.amwClass = this.amwClass;
        b.amwInstanceField = this.amwInstanceField;
        b.amwGetRunningTaskMethod = this.amwGetRunningTaskMethod;
        b.tisObserverField = this.tisObserverField;
        b.homeObserverSameField = this.homeObserverSameField;
        b.homeObserverIntentField = this.homeObserverIntentField;
        b.tisGetDeviceStateMethod = this.tisGetDeviceStateMethod;
        b.deviceIsButtonNavMethod = this.deviceIsButtonNavMethod;
        b.tisGetTaskAnimMgrMethod = this.tisGetTaskAnimMgrMethod;
        b.taskAnimRunningMethod = this.taskAnimRunningMethod;
        b.tisSimulateUpSlideMethod = this.tisSimulateUpSlideMethod;
        b.swipeAnimateMethod = this.swipeAnimateMethod;
        b.fallbackTaskAppearedMethod = this.fallbackTaskAppearedMethod;
        b.logicDeviceField = this.logicDeviceField;
        b.deviceIsGesturalMethod = this.deviceIsGesturalMethod;
        b.deviceRotHelperField = this.deviceRotHelperField;
        b.rotHelperActiveRotMethod = this.rotHelperActiveRotMethod;
        b.rotHelperDisplayRotField = this.rotHelperDisplayRotField;
        b.swipeIsLandscapeField = this.swipeIsLandscapeField;
        b.fallbackPendingHomeFactoryField = this.fallbackPendingHomeFactoryField;
        b.swipeParallelAnimField = this.swipeParallelAnimField;
        b.selectedFlagClass = this.selectedFlagClass;
        b.selectedFlagField = this.selectedFlagField;
        b.homeFactoryClass = this.homeFactoryClass;
        b.homeFactoryOwnerField = this.homeFactoryOwnerField;
        b.homeFactoryAlphaField = this.homeFactoryAlphaField;
        b.homeFactoryShiftField = this.homeFactoryShiftField;
        b.homeFactoryUpdateMethod = this.homeFactoryUpdateMethod;
        b.animatedFloatClass = this.animatedFloatClass;
        b.animatedFloatUpdateMethod = this.animatedFloatUpdateMethod;
        b.recentsActivityInterfaceClass = this.recentsActivityInterfaceClass;
        b.baseActivityInterfaceClass = this.baseActivityInterfaceClass;
        b.orientedStateClass = this.orientedStateClass;
        b.recentsInterfaceInstanceField = this.recentsInterfaceInstanceField;
        b.virtualRotationField = this.virtualRotationField;
        b.foldHelperClass = this.foldHelperClass;
        b.foldHelperCheckMethod = this.foldHelperCheckMethod;
        b.recentsViewActivityOwnerClass = this.recentsViewActivityOwnerClass;
        b.recentsViewActivityField = this.recentsViewActivityField;
        b.recentsViewResetMethod = this.recentsViewResetMethod;
        b.panelAlreadyResetField = this.panelAlreadyResetField;
        b.panelResetMethod = this.panelResetMethod;
        b.logicContextField = this.logicContextField;
        b.logicGestureStateField = this.logicGestureStateField;
        b.gestureStateClass = this.gestureStateClass;
        b.gestureStateHomeIntentField = this.gestureStateHomeIntentField;
        b.zoomInfoClass = this.zoomInfoClass;
        b.animListenerClass = this.animListenerClass;
        b.animListenerHandlerField = this.animListenerHandlerField;
        b.fallbackStartHomeMethod = this.fallbackStartHomeMethod;
        b.swipeFinishZoomMethod = this.swipeFinishZoomMethod;
        b.homeObserverRefreshMethod = this.homeObserverRefreshMethod;
        b.homeObserverCurrentMethod = this.homeObserverCurrentMethod;
        b.stackConfigClass = this.stackConfigClass;
        b.stackCapabilityMethod = this.stackCapabilityMethod;
        b.taskGroupClass = this.taskGroupClass;
        b.recentsRemoteTargetClass = this.recentsRemoteTargetClass;
        b.taskGroupFirstField = this.taskGroupFirstField;
        b.taskGroupSecondField = this.taskGroupSecondField;
        b.fallbackHomeTaskField = this.fallbackHomeTaskField;
        b.gestureEndRecentsField = this.gestureEndRecentsField;
        b.fallbackBindGroupsMethod = this.fallbackBindGroupsMethod;
        b.fallbackShouldAddStubMethod = this.fallbackShouldAddStubMethod;
        b.fallbackPrepareGestureEndMethod = this.fallbackPrepareGestureEndMethod;
        b.recentsStateControllerClass = this.recentsStateControllerClass;
        b.layoutManagerClass = this.layoutManagerClass;
        b.layoutMergeClass = this.layoutMergeClass;
        b.layoutV2FlagClass = this.layoutV2FlagClass;
        b.layoutV2FlagMethod = this.layoutV2FlagMethod;
        b.layoutSetActivePresetMethod = this.layoutSetActivePresetMethod;
        b.layoutActivePresetField = this.layoutActivePresetField;
        b.layoutAppliedPresetField = this.layoutAppliedPresetField;
        b.layoutRuntimeStateField = this.layoutRuntimeStateField;
        b.layoutActiveMergeField = this.layoutActiveMergeField;
        b.layoutMergeTargetField = this.layoutMergeTargetField;
        b.layoutStateControllerViewField = this.layoutStateControllerViewField;
        b.layoutStackPresetField = this.layoutStackPresetField;
        b.layoutIdleRuntimeField = this.layoutIdleRuntimeField;
        b.layoutStackedSettingMethod = this.layoutStackedSettingMethod;
        b.taskOrientedStateClass = this.taskOrientedStateClass;
        b.taskBindMethod = this.taskBindMethod;
        b.taskViewResetMethod = this.taskViewResetMethod;
        b.stackLaunchAnimField = this.stackLaunchAnimField;
        b.stackAdjacentAnimField = this.stackAdjacentAnimField;
        b.stackPressedField = this.stackPressedField;
        b.oplusTaskLaunchAnimField = this.oplusTaskLaunchAnimField;
        b.oplusTaskAdjacentAnimField = this.oplusTaskAdjacentAnimField;
        b.taskSnapshotScaleField = this.taskSnapshotScaleField;
        b.taskActivityField = this.taskActivityField;
        b.thumbOwnerField = this.thumbOwnerField;
        b.thumbTaskField = this.thumbTaskField;
        b.thumbHelperField = this.thumbHelperField;
        b.thumbSkipFloatDrawField = this.thumbSkipFloatDrawField;
        b.thumbDataField = this.thumbDataField;
        b.thumbDataInsetsField = this.thumbDataInsetsField;
        b.thumbHelperMatrixField = this.thumbHelperMatrixField;
        b.thumbHelperExtField = this.thumbHelperExtField;
        b.thumbPositionMethod = this.thumbPositionMethod;
        b.thumbClipTopField = this.thumbClipTopField;
        b.thumbClipSideField = this.thumbClipSideField;
        b.thumbClipScaleField = this.thumbClipScaleField;
        b.thumbRefreshMethod = this.thumbRefreshMethod;
        b.recentsGestureEndOnSuper = this.recentsGestureEndOnSuper;
        b.fallbackBindGroupsOnSuper = this.fallbackBindGroupsOnSuper;
        for (java.util.Map.Entry<String, String> e : overrides.entrySet()) {
            String val = e.getValue();
            if (val == null || val.isEmpty()) continue;
            try {
                java.lang.reflect.Field f = Builder.class.getDeclaredField(e.getKey());
                if (f.getType() != String.class) continue;
                f.setAccessible(true);
                f.set(b, val);
            } catch (Throwable ignored) {
                // Unknown key names are ignored rather than failing resolution.
            }
        }
        return new LauncherSymbols(b);
    }

    static boolean isKnownVersion(long versionCode) {
        return versionCode == V17_5_5 || versionCode == V17_6_4;
    }

    /** Exact builtin lookup only: returns null when this launcher build has no dedicated table. */
    static LauncherSymbols forVersion(long versionCode) {
        if (versionCode == V17_5_5) return V17_5_5_SYMBOLS;
        if (versionCode == V17_6_4) return V17_6_4_SYMBOLS;
        return null;
    }

    /**
     * Explicit prior-candidate table for unknown OTA builds when {@link #forVersion} returns null.
     * Not a verified match for the runtime version; callers must mark provenance as unverified prior
     * and rely on per-key/group structural checks (and later runtime probing) rather than trusting it blindly.
     */
    static LauncherSymbols priorCandidateFor(long versionCode) {
        LauncherSymbols exact = forVersion(versionCode);
        return exact != null ? exact : V17_6_4_SYMBOLS;
    }

    boolean isComplete() {
        return isNonEmpty(predicateClass) && isNonEmpty(swipeHandlerClass)
                && isNonEmpty(swipeBaseClass) && isNonEmpty(recentsViewBaseClass)
                && isNonEmpty(fallbackSwipeClass) && isNonEmpty(homeObserverClass)
                && isNonEmpty(remoteTargetClass) && isNonEmpty(deviceStateClass)
                && isNonEmpty(rotHelperClass) && isNonEmpty(recentsStateClass)
                && isNonEmpty(triggerPanelField) && isNonEmpty(multiPanelFlagField)
                && isNonEmpty(predicateTargetField) && isNonEmpty(surfacePropertiesClass)
                && isNonEmpty(rectTransformHelperClass) && isNonEmpty(stateCallbackClass)
                && isNonEmpty(taskAnimManagerClass) && isNonEmpty(amwClass)
                && isNonEmpty(recentsActivityInterfaceClass) && isNonEmpty(baseActivityInterfaceClass)
                && isNonEmpty(orientedStateClass) && isNonEmpty(stackConfigClass)
                && isNonEmpty(taskGroupClass) && isNonEmpty(recentsRemoteTargetClass)
                && isNonEmpty(recentsStateControllerClass) && isNonEmpty(layoutManagerClass)
                && isNonEmpty(layoutMergeClass) && isNonEmpty(taskOrientedStateClass);
    }

    boolean hasTriggerFocus() {
        return isNonEmpty(triggerListenerClass) && isNonEmpty(triggerListenerHandlerField)
                && isNonEmpty(triggerListenerTypeField) && isNonEmpty(triggerFocusRecentsBaseClass)
                && isNonEmpty(resetTriggerPanelMethod);
    }

    boolean hasFoldHelper() {
        return isNonEmpty(foldHelperClass) && isNonEmpty(foldHelperCheckMethod);
    }

    boolean hasPanelReset() {
        return isNonEmpty(recentsViewActivityOwnerClass) && isNonEmpty(recentsViewActivityField)
                && isNonEmpty(recentsViewResetMethod);
    }

    boolean hasDeferredHomeLaunch() {
        return isNonEmpty(logicContextField) && isNonEmpty(logicGestureStateField)
                && isNonEmpty(gestureStateClass) && isNonEmpty(gestureStateHomeIntentField)
                && isNonEmpty(zoomInfoClass) && isNonEmpty(animListenerClass)
                && isNonEmpty(animListenerHandlerField) && isNonEmpty(fallbackStartHomeMethod)
                && isNonEmpty(swipeFinishZoomMethod) && isNonEmpty(homeFactoryClass);
    }

    boolean hasHomeFactoryOverride() {
        return isNonEmpty(homeFactoryClass) && isNonEmpty(homeFactoryOwnerField)
                && isNonEmpty(homeFactoryAlphaField) && isNonEmpty(homeFactoryShiftField)
                && isNonEmpty(homeFactoryUpdateMethod) && isNonEmpty(animatedFloatClass)
                && isNonEmpty(animatedFloatUpdateMethod);
    }

    boolean hasLayoutV2Flag() {
        return isNonEmpty(layoutV2FlagClass) && isNonEmpty(layoutV2FlagMethod);
    }

    /** Returns every non-null String field value for sanity checks/tests. */
    static boolean isNonEmpty(String value) {
        return value != null && !value.isEmpty();
    }

    String describeValue(String fieldName) throws ReflectiveOperationException {
        Field f = LauncherSymbols.class.getDeclaredField(fieldName);
        Object v = f.get(this);
        return v == null ? null : String.valueOf(v);
    }

    private static final class Builder {
        final long versionCode;
        final String versionLabel;

        String swipeHandlerClass;
        String swipeBaseClass;
        String swipeActivityInterfaceField;
        String swipeActivityField;
        String recentsViewBaseClass;
        String fallbackSwipeClass;
        String homeObserverClass;
        String remoteTargetClass;
        String deviceStateClass;
        String rotHelperClass;
        String recentsStateClass;
        String recentsStateDefaultField;
        String recentsStateHomeField;
        String fallbackRecentsFieldOnSwipe;
        boolean recentsGestureEndOnSuper;
        String recentsGestureEndMethod;

        String predicateClass;
        String predicateCaseField;
        String predicateTargetField;
        String triggerPanelField;
        String multiPanelFlagField;
        String triggerSelectedTypeField;
        String triggerListenerClass;
        String triggerListenerHandlerField;
        String triggerListenerTypeField;
        String triggerFocusRecentsBaseClass;
        String resetTriggerPanelMethod;

        String surfacePropertiesClass;
        String surfaceShowMethod;
        String homeTransformMethod;
        String endRunningAnimMethod;
        String finishToHomeMethod;

        String rectTransformHelperClass;
        String rectTransformAnimTypeField;
        String rectTransformIsAppTargetMethod;
        String remoteTargetActivityTypeField;
        String homeObserverIsOtherDeskMethod;
        String swipeToHomeEnumClass;
        String swipeToHomeEnumField;

        String stateCallbackClass;
        String stateCallbackRawField;
        String stateCallbackSetMethod;
        String swipeStateCallbackField;
        String swipeRecentsControllerField;
        String swipeActivityInitField;
        String swipeUiStatesField;
        String swipeInvalidatedField;
        String swipeResetListenersMethod;
        String swipeInitStatesMethod;
        String lifecycleOwnerField;

        String taskAnimManagerClass;
        String amwClass;
        String amwInstanceField;
        String amwGetRunningTaskMethod;
        String tisObserverField;
        String homeObserverSameField;
        String homeObserverIntentField;
        String tisGetDeviceStateMethod;
        String deviceIsButtonNavMethod;
        String tisGetTaskAnimMgrMethod;
        String taskAnimRunningMethod;
        String tisSimulateUpSlideMethod;

        String swipeAnimateMethod;
        String fallbackTaskAppearedMethod;
        String logicDeviceField;
        String deviceIsGesturalMethod;
        String deviceRotHelperField;
        String rotHelperActiveRotMethod;
        String rotHelperDisplayRotField;
        String swipeIsLandscapeField;
        String fallbackPendingHomeFactoryField;
        String swipeParallelAnimField;
        String selectedFlagClass;
        String selectedFlagField;
        String homeFactoryClass;
        String homeFactoryOwnerField;
        String homeFactoryAlphaField;
        String homeFactoryShiftField;
        String homeFactoryUpdateMethod;
        String animatedFloatClass;
        String animatedFloatUpdateMethod;

        String recentsActivityInterfaceClass;
        String baseActivityInterfaceClass;
        String orientedStateClass;
        String recentsInterfaceInstanceField;
        String virtualRotationField;
        String foldHelperClass;
        String foldHelperCheckMethod;
        String recentsViewActivityOwnerClass;
        String recentsViewActivityField;
        String recentsViewResetMethod;
        String panelAlreadyResetField;
        String panelResetMethod;
        String logicContextField;
        String logicGestureStateField;
        String gestureStateClass;
        String gestureStateHomeIntentField;
        String zoomInfoClass;
        String animListenerClass;
        String animListenerHandlerField;
        String fallbackStartHomeMethod;
        String swipeFinishZoomMethod;

        String homeObserverRefreshMethod;
        String homeObserverCurrentMethod;

        String stackConfigClass;
        String stackCapabilityMethod;

        String taskGroupClass;
        String recentsRemoteTargetClass;
        String taskGroupFirstField;
        String taskGroupSecondField;
        String fallbackHomeTaskField;
        String gestureEndRecentsField;
        String fallbackBindGroupsMethod;
        boolean fallbackBindGroupsOnSuper;
        String fallbackShouldAddStubMethod;
        String fallbackPrepareGestureEndMethod;

        String recentsStateControllerClass;
        String layoutManagerClass;
        String layoutMergeClass;
        String layoutV2FlagClass;
        String layoutV2FlagMethod;
        String layoutSetActivePresetMethod;
        String layoutActivePresetField;
        String layoutAppliedPresetField;
        String layoutRuntimeStateField;
        String layoutActiveMergeField;
        String layoutMergeTargetField;
        String layoutStateControllerViewField;
        String layoutStackPresetField;
        String layoutIdleRuntimeField;
        String layoutStackedSettingMethod;

        String taskOrientedStateClass;
        String taskBindMethod;
        String taskViewResetMethod;
        String stackLaunchAnimField;
        String stackAdjacentAnimField;
        String stackPressedField;
        String oplusTaskLaunchAnimField;
        String oplusTaskAdjacentAnimField;
        String taskSnapshotScaleField;
        String taskActivityField;

        String thumbOwnerField;
        String thumbTaskField;
        String thumbHelperField;
        String thumbSkipFloatDrawField;
        String thumbDataField;
        String thumbDataInsetsField;
        String thumbHelperMatrixField;
        String thumbHelperExtField;
        String thumbPositionMethod;
        String thumbClipTopField;
        String thumbClipSideField;
        String thumbClipScaleField;
        String thumbRefreshMethod;

        Builder(long versionCode, String versionLabel) {
            this.versionCode = versionCode;
            this.versionLabel = versionLabel;
        }
    }
}
