package io.github.c17hometoolkit;

import android.app.ActivityOptions;
import android.graphics.Matrix;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcelable;
import android.view.InputEvent;
import android.view.SurfaceControl;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * Independent reflection shape/signature gate for the M1 gesture spring enhancements.
 *
 * <p>Kept separate from {@link LauncherSymbols} so its 152-symbol contract remains byte-identical.
 * Any missing field, wrong type, wrong parameter list, static-ness or return type mismatch causes
 * only the {@code l_gesture_director_enhance} group to report INACTIVE; the base bridge keeps running.
 */
final class GestureBridgeSymbols {
    static final String LRA_CLASS_NAME = "lra";
    static final String LRA_ALLOW_METHOD = "e";
    static final String CK2_CLASS_NAME = "ck2";
    static final String CK2_C_METHOD = "C";
    static final String CK2_D_METHOD = "D";

    static final String[] STIFFNESS_FIELDS = {"l", "t", "B", "L", "T", "b0"};
    static final String[] DAMPING_FIELDS = {"m", "u", "C", "M", "U", "c0"};

    static final String CB_FULL_RECT_FIELD = "$appWindowFullScreenRectF";
    static final String CB_CUR_DISPLAY_RECT_FIELD = "$appCurDisplayWindowRectF";
    static final String LP3_MATRIX_FIELD = "T3";
    static final String UOA_SET_MATRIX_METHOD = "i";
    static final String UOA_SET_ALPHA_METHOD = "b";
    static final String VC9_RECT_FIELD = "i";
    static final String VC9_LEASH_FIELD = "d";

    static final String RECENTS_VIEW_BASE_CLASS = "com.oplus.quickstep.views.a";
    static final String RECENTS_SCROLLER_FIELD = "F";
    static final String OVER_SCROLLER_CLASS = "com.android.launcher3.util.OverScroller";
    static final String OVER_SCROLLER_FIELD = "mScroller";
    static final String SPLINE_SCROLLER_CLASS = "com.android.launcher3.util.OverScroller$SplineOverScroller";
    static final String GATE2_OBSERVER_CLASS = "er7";
    static final String GATE2_END_TRANSITION_METHOD = "g1";

    static final class Gate2Refs {
        Field swipeRecentsField;       // i3.Y (t59 extending views.a)
        Field recentsScrollerField;    // views.a.F (OverScroller)
        Field overScrollerInnerField;  // OverScroller.mScroller (SplineOverScroller)
        Field splineStateField;        // SplineOverScroller.mState (int)
        Field splineDurationField;     // SplineOverScroller.mDuration (int)
        Field splineSplineDurField;    // SplineOverScroller.mSplineDuration (int)
        Field splineStartTimeField;    // SplineOverScroller.mStartTime (long)
        Field splineFinishedField;     // SplineOverScroller.mFinished (boolean)
        Method gate2EndMethod;         // er7.g1()V (read-only natural completion observer)
        Field vc9LeashField;           // vc9.d SurfaceControl (optional diagnostic)
    }

    static final class Refs {
        Class<?> factoryClass;
        Class<?> lraClass;
        Method lraEMethod;           // lra.e()Z (inherited by ip3)
        Method ck2CMethod;           // ck2.C(FFFF)V
        Method ck2DMethod;           // ck2.D()V (non-cancel finish)
        Method touchInputMethod;     // R(TouchInteractionService, InputEvent)Z on lp3 ancestor (i3)
        Method paramsVelocityMethod; // SwipeToHomeAnimRunner$Params.getVelocityPxPerMs() -> PointF
        Method uoaSetMatrixMethod;   // uoa.i(Matrix) -> uoa
        Method uoaSetAlphaMethod;    // uoa.b(float) -> uoa (setAlpha)
        Field lp3MatrixField;        // lp3.T3 Matrix
        Field vc9RectField;          // vc9.i Rect (pivot source for L2)
        Field cbFullRectField;       // $7.$appWindowFullScreenRectF
        Field cbCurDisplayRectField; // $7.$appCurDisplayWindowRectF

        Field stiffX, stiffY, stiffW, stiffRatio, stiffRadius, stiffAlpha;
        Field dampX, dampY, dampW, dampRatio, dampRadius, dampAlpha;

        // Optional helpers for exact yCurPx / targetY anchor geometry at ck2.C time.
        Field ckInitRectField;       // ck2.d (RectF, optional)
        Field ckEndRectField;        // ck2.e (RectF, optional)
        Field ckAnchorQ0Field;       // ck2.q0 (float, optional)
        Field ckCancelFlagField;     // ck2.D0 (boolean, optional - read-only diagnostic)
    }

    private GestureBridgeSymbols() {}

    /**
     * Verifies all required M1 shapes and returns populated Refs, or null with a non-empty reason.
     * Never throws.
     */
    static Refs resolve(long versionCode, ClassLoader loader, LauncherSymbols symbols, StringBuilder err) {
        StringBuilder e = err != null ? err : new StringBuilder();
        try {
            if (!GncBridgeSymbols.isSupportedVersion(versionCode)) {
                e.append("unsupported versionCode=").append(versionCode);
                return null;
            }
            if (symbols == null || symbols.homeFactoryClass == null
                    || symbols.fallbackSwipeClass == null || symbols.surfacePropertiesClass == null
                    || symbols.remoteTargetClass == null) {
                e.append("incomplete base symbols");
                return null;
            }
            // Also ensure base GNC shape gate itself passes (C method's spring class consistency).
            String baseIssue = GncBridgeSymbols.checkShape(versionCode, loader, symbols);
            if (baseIssue != null) {
                e.append("base shape: ").append(baseIssue);
                return null;
            }

            Refs r = new Refs();
            r.factoryClass = XposedHelpers.findClass(symbols.homeFactoryClass, loader);
            Class<?> fallbackCls = XposedHelpers.findClass(symbols.fallbackSwipeClass, loader);
            Class<?> uoaCls = XposedHelpers.findClass(symbols.surfacePropertiesClass, loader);
            Class<?> vc9Cls = XposedHelpers.findClass(symbols.remoteTargetClass, loader);

            // 1. ck2 6-channel stiffness + damping float fields
            Class<?> ck2Cls = XposedHelpers.findClass(GncBridgeSymbols.SPRING_ANIM_CLASS, loader);
            Field[] stiff = new Field[6];
            Field[] damp = new Field[6];
            for (int i = 0; i < 6; i++) {
                stiff[i] = floatField(ck2Cls, STIFFNESS_FIELDS[i], e);
                damp[i] = floatField(ck2Cls, DAMPING_FIELDS[i], e);
                if (stiff[i] == null || damp[i] == null) return null;
            }
            r.stiffX = stiff[0]; r.stiffY = stiff[1]; r.stiffW = stiff[2];
            r.stiffRatio = stiff[3]; r.stiffRadius = stiff[4]; r.stiffAlpha = stiff[5];
            r.dampX = damp[0]; r.dampY = damp[1]; r.dampW = damp[2];
            r.dampRatio = damp[3]; r.dampRadius = damp[4]; r.dampAlpha = damp[5];

            // 2. ck2.C(FFFF)V and ck2.D()V non-static void
            Method cM = ck2Cls.getDeclaredMethod(CK2_C_METHOD,
                    float.class, float.class, float.class, float.class);
            if (Modifier.isStatic(cM.getModifiers()) || cM.getReturnType() != void.class) {
                e.append("ck2.C(FFFF) must be non-static void");
                return null;
            }
            Method dM = ck2Cls.getDeclaredMethod(CK2_D_METHOD);
            if (Modifier.isStatic(dM.getModifiers()) || dM.getReturnType() != void.class) {
                e.append("ck2.D() must be non-static void");
                return null;
            }
            cM.setAccessible(true);
            dM.setAccessible(true);
            r.ck2CMethod = cM;
            r.ck2DMethod = dM;

            // 3. lra.e()Z inherited by ip3 (non-static boolean)
            Class<?> lraCls = XposedHelpers.findClass(LRA_CLASS_NAME, loader);
            if (!lraCls.isAssignableFrom(r.factoryClass)) {
                e.append("ip3 is not subclass of lra");
                return null;
            }
            Method lraE = lraCls.getDeclaredMethod(LRA_ALLOW_METHOD);
            if (Modifier.isStatic(lraE.getModifiers()) || lraE.getReturnType() != boolean.class
                    || lraE.getParameterTypes().length != 0) {
                e.append("lra.e()Z signature mismatch");
                return null;
            }
            // Verify public lookup from ip3 resolves to an inherited instance method on lra chain.
            Method resolvedOnFactory = r.factoryClass.getMethod(LRA_ALLOW_METHOD);
            if (resolvedOnFactory.getReturnType() != boolean.class
                    || Modifier.isStatic(resolvedOnFactory.getModifiers())) {
                e.append("ip3 public e() lookup mismatch");
                return null;
            }
            if (resolvedOnFactory.getDeclaringClass() != lraCls && resolvedOnFactory.getDeclaringClass() != r.factoryClass) {
                e.append("unexpected declaring class for e(): ").append(resolvedOnFactory.getDeclaringClass().getName());
                return null;
            }
            lraE.setAccessible(true);
            r.lraClass = lraCls;
            r.lraEMethod = lraE;

            // 4. $7 full/cur display RectF fields
            Class<?> cbCls = XposedHelpers.findClass(GncBridgeSymbols.SPRING_CALLBACK_CLASS, loader);
            Field fullF = cbCls.getDeclaredField(CB_FULL_RECT_FIELD);
            Field curF = cbCls.getDeclaredField(CB_CUR_DISPLAY_RECT_FIELD);
            if (fullF.getType() != RectF.class || curF.getType() != RectF.class
                    || Modifier.isStatic(fullF.getModifiers()) || Modifier.isStatic(curF.getModifiers())) {
                e.append("$7 full/cur display RectF field type mismatch");
                return null;
            }
            fullF.setAccessible(true);
            curF.setAccessible(true);
            r.cbFullRectField = fullF;
            r.cbCurDisplayRectField = curF;

            // 5. lp3.T3 Matrix + uoa.i(Matrix) -> uoa
            Field t3 = fallbackCls.getDeclaredField(LP3_MATRIX_FIELD);
            if (t3.getType() != Matrix.class || Modifier.isStatic(t3.getModifiers())) {
                e.append("lp3.T3 is not instance Matrix field");
                return null;
            }
            t3.setAccessible(true);
            Method uoaI = uoaCls.getDeclaredMethod(UOA_SET_MATRIX_METHOD, Matrix.class);
            if (Modifier.isStatic(uoaI.getModifiers()) || uoaI.getReturnType() != uoaCls) {
                e.append("uoa.i(Matrix) signature/return mismatch");
                return null;
            }
            uoaI.setAccessible(true);
            Method uoaB = uoaCls.getDeclaredMethod(UOA_SET_ALPHA_METHOD, float.class);
            if (Modifier.isStatic(uoaB.getModifiers()) || uoaB.getReturnType() != uoaCls) {
                e.append("uoa.b(float) signature/return mismatch");
                return null;
            }
            uoaB.setAccessible(true);
            r.lp3MatrixField = t3;
            r.uoaSetMatrixMethod = uoaI;
            r.uoaSetAlphaMethod = uoaB;

            // 6. vc9.i Rect for L2 pivot centers (must match L2 bytecode's Rect center usage)
            Field vr = vc9Cls.getDeclaredField(VC9_RECT_FIELD);
            if (vr.getType() != Rect.class) {
                e.append("vc9.i type != Rect");
                return null;
            }
            vr.setAccessible(true);
            r.vc9RectField = vr;

            // 7. Passive touch-event timestamp source R(TouchInteractionService, InputEvent)Z on lp3 ancestor
            Method touchM = findTouchInputMethod(fallbackCls);
            if (touchM == null) {
                e.append("i3.R(TouchInteractionService,InputEvent)Z method not found");
                return null;
            }
            touchM.setAccessible(true);
            r.touchInputMethod = touchM;
            Class<?> paramsCls = Class.forName(
                    "com.android.launcher3.anim.engine.factory.SwipeToHomeAnimRunner$Params", false, loader);
            Method pvM = paramsCls.getDeclaredMethod("getVelocityPxPerMs");
            if (Modifier.isStatic(pvM.getModifiers()) || pvM.getReturnType() != android.graphics.PointF.class
                    || pvM.getParameterTypes().length != 0) {
                e.append("Params.getVelocityPxPerMs() signature mismatch");
                return null;
            }
            pvM.setAccessible(true);
            r.paramsVelocityMethod = pvM;

            // Optional diagnostic fields (never gate group failure).
            r.ckInitRectField = optionalField(ck2Cls, "d", RectF.class);
            r.ckEndRectField = optionalField(ck2Cls, "e", RectF.class);
            r.ckAnchorQ0Field = optionalField(ck2Cls, "q0", float.class);
            r.ckCancelFlagField = optionalField(ck2Cls, "D0", boolean.class);
            return r;
        } catch (Throwable t) {
            e.append("reflection error: ").append(t.getClass().getSimpleName()).append(":").append(t.getMessage());
            return null;
        }
    }

    private static Field floatField(Class<?> cls, String name, StringBuilder err) throws NoSuchFieldException {
        Field f = cls.getDeclaredField(name);
        if (f.getType() != float.class || Modifier.isStatic(f.getModifiers())) {
            err.append("field ").append(name).append(" must be instance float");
            return null;
        }
        f.setAccessible(true);
        return f;
    }

    private static Field optionalField(Class<?> cls, String name, Class<?> type) {
        try {
            Field f = cls.getDeclaredField(name);
            if (f.getType() == type) {
                f.setAccessible(true);
                return f;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Method findTouchInputMethod(Class<?> fallbackCls) {
        Class<?> c = fallbackCls;
        while (c != null && c != Object.class) {
            for (Method m : c.getDeclaredMethods()) {
                if (!"R".equals(m.getName()) || Modifier.isStatic(m.getModifiers())
                        || m.getReturnType() != boolean.class) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length == 2
                        && "com.android.quickstep.TouchInteractionService".equals(pt[0].getName())
                        && pt[1] == InputEvent.class) {
                    return m;
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    /**
     * Verifies M2 Gate 2 G-A (OverScroller mState=0 startScroll) and er7.g1() observer shapes.
     * Kept isolated from {@link #resolve} so M1 remains healthy even if Gate 2 fields ever move.
     */
    static Gate2Refs resolveGate2(long versionCode, ClassLoader loader, LauncherSymbols symbols, StringBuilder err) {
        StringBuilder e = err != null ? err : new StringBuilder();
        try {
            if (!GncBridgeSymbols.isSupportedVersion(versionCode)) {
                e.append("unsupported versionCode=").append(versionCode);
                return null;
            }
            if (symbols == null || symbols.fallbackSwipeClass == null
                    || symbols.fallbackRecentsFieldOnSwipe == null
                    || symbols.remoteTargetClass == null) {
                e.append("incomplete base symbols for gate2");
                return null;
            }
            Class<?> fallbackCls = XposedHelpers.findClass(symbols.fallbackSwipeClass, loader);
            Class<?> viewsACls = XposedHelpers.findClass(RECENTS_VIEW_BASE_CLASS, loader);
            Class<?> overScrollerCls = XposedHelpers.findClass(OVER_SCROLLER_CLASS, loader);
            Class<?> splineCls = XposedHelpers.findClass(SPLINE_SCROLLER_CLASS, loader);
            Class<?> observerCls = XposedHelpers.findClass(GATE2_OBSERVER_CLASS, loader);

            Field recentsF = findInstanceFieldInHierarchy(fallbackCls, symbols.fallbackRecentsFieldOnSwipe, null);
            if (recentsF == null || !viewsACls.isAssignableFrom(recentsF.getType())) {
                e.append("swipe recents field missing or incompatible with views.a");
                return null;
            }
            Field scrollerF = viewsACls.getDeclaredField(RECENTS_SCROLLER_FIELD);
            if (Modifier.isStatic(scrollerF.getModifiers()) || scrollerF.getType() != overScrollerCls) {
                e.append("views.a.F is not instance OverScroller");
                return null;
            }
            Field innerF = overScrollerCls.getDeclaredField(OVER_SCROLLER_FIELD);
            if (Modifier.isStatic(innerF.getModifiers()) || innerF.getType() != splineCls) {
                e.append("OverScroller.mScroller is not instance SplineOverScroller");
                return null;
            }
            Field stF = typedInstanceField(splineCls, "mState", int.class, e);
            Field durF = typedInstanceField(splineCls, "mDuration", int.class, e);
            Field sDurF = typedInstanceField(splineCls, "mSplineDuration", int.class, e);
            Field startF = typedInstanceField(splineCls, "mStartTime", long.class, e);
            Field finF = typedInstanceField(splineCls, "mFinished", boolean.class, e);
            if (stF == null || durF == null || sDurF == null || startF == null || finF == null) return null;

            Method endM = observerCls.getDeclaredMethod(GATE2_END_TRANSITION_METHOD);
            if (Modifier.isStatic(endM.getModifiers()) || endM.getReturnType() != void.class
                    || endM.getParameterTypes().length != 0) {
                e.append("er7.g1() must be non-static void()");
                return null;
            }

            recentsF.setAccessible(true);
            scrollerF.setAccessible(true);
            innerF.setAccessible(true);
            endM.setAccessible(true);

            Gate2Refs r = new Gate2Refs();
            r.swipeRecentsField = recentsF;
            r.recentsScrollerField = scrollerF;
            r.overScrollerInnerField = innerF;
            r.splineStateField = stF;
            r.splineDurationField = durF;
            r.splineSplineDurField = sDurF;
            r.splineStartTimeField = startF;
            r.splineFinishedField = finF;
            r.gate2EndMethod = endM;
            try {
                Class<?> vc9Cls = XposedHelpers.findClass(symbols.remoteTargetClass, loader);
                r.vc9LeashField = optionalField(vc9Cls, VC9_LEASH_FIELD, android.view.SurfaceControl.class);
            } catch (Throwable ignored) {
            }
            return r;
        } catch (Throwable t) {
            e.append("gate2 reflection error: ").append(t.getClass().getSimpleName()).append(":").append(t.getMessage());
            return null;
        }
    }

    private static Field typedInstanceField(Class<?> cls, String name, Class<?> expected, StringBuilder err)
            throws NoSuchFieldException {
        Field f = cls.getDeclaredField(name);
        if (f.getType() != expected || Modifier.isStatic(f.getModifiers())) {
            err.append("field ").append(name).append(" must be instance ").append(expected.getSimpleName());
            return null;
        }
        f.setAccessible(true);
        return f;
    }

    private static Field findInstanceFieldInHierarchy(Class<?> cls, String name, Class<?> expected) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            try {
                Field f = c.getDeclaredField(name);
                if (!Modifier.isStatic(f.getModifiers()) && (expected == null || expected.isAssignableFrom(f.getType()))) {
                    return f;
                }
            } catch (NoSuchFieldException ignored) {
            }
            c = c.getSuperclass();
        }
        return null;
    }

    static final class LaunchBridgeRefs {
        Method gridCallMethod;
        Method currentActivityThreadMethod;
        Method getApplicationThreadMethod;
        Method iRemoteAsInterface;
        Method finishedCbAsInterface;
        Method onTransitionFinishedMethod;
        Constructor<?> remoteTransitionCtorWithThread;
        Constructor<?> remoteTransitionCtorSimple;
        Method makeRemoteTransitionMethod;
        Parcelable.Creator<?> transitionInfoCreator;
        Method getTypeMethod;
        Method getFlagsMethod;
        Method releaseAllSurfacesMethod;
        Method getChangesMethod;
        Method getRootLeashMethod;
        Method getRootMethod;
        Method changeGetModeMethod;
        Method changeGetLeashMethod;
        Method changeGetTaskInfoMethod;
        Method changeGetEndAbsBoundsMethod;
        int txStartAnimation = 1;
        int txMergeAnimation = 2;
        int txTakeOverAnimation = 3;
        int txOnTransitionConsumed = 4;
        int txOnTransitionAbort = 5;

        Constructor<?> ck2Ctor;
        Field ck2V0Field;
        Field ck2W0Field;
        Field ck2H0Field;
        Object ck2AnimTypeLaunchEnum;
        Method ck2StartRadiusMethod;
        Method ck2EndRadiusMethod;
        Method ck2InitMethod;
        Method ck2EndMethod;
        Method ck2CopyNextMethod;
        Method ck2RetargetMethod;
        Method ck2UpdateParamsMethod;
        Object rotationNoneEnum;
        Field ck2StartRectField;
        Field ck2CurRectField;
        Field ck2VelXField;
        Field ck2VelYField;
        Field ck2VelWField;
        Field ck2VelRField;
        Method ck2AddListenerMethod;
        Class<?> uj2Interface;
        Field stiffX, stiffY, stiffW, stiffRatio, stiffRadius, stiffAlpha, stiffRotate;
        Field dampX, dampY, dampW, dampRatio, dampRadius, dampAlpha, dampRotate;

        Method txSetMatrixMethod;
        Method txSetWindowCropMethod;
        Method txSetCornerRadiusMethod;
        Method txShowMethod;
        Method txHideMethod;
        Method txRemoveMethod;
        Method roleGetHoldersMethod;
    }

    /**
     * Verifies M3 Route A privileged launch bridge shapes independently of {@link LauncherSymbols}
     * and caches Method/Field/Constructor handles for low-latency dispatch. Never throws.
     */
    static LaunchBridgeRefs resolveLaunchBridge(long versionCode, ClassLoader loader,
                                                LauncherSymbols symbols, StringBuilder err) {
        StringBuilder e = err != null ? err : new StringBuilder();
        try {
            if (!GncBridgeSymbols.isSupportedVersion(versionCode)) {
                e.append("unsupported versionCode=").append(versionCode);
                return null;
            }
            LaunchBridgeRefs r = new LaunchBridgeRefs();

            Class<?> gridCls = Class.forName(
                    "com.android.launcher3.graphics.GridCustomizationsProvider", false, loader);
            Method callM = gridCls.getDeclaredMethod("call", String.class, String.class, Bundle.class);
            if (Modifier.isStatic(callM.getModifiers()) || callM.getReturnType() != Bundle.class) {
                e.append("GridCustomizationsProvider.call signature mismatch");
                return null;
            }
            callM.setAccessible(true);
            r.gridCallMethod = callM;

            Class<?> atCls = Class.forName("android.app.ActivityThread", false, loader);
            r.currentActivityThreadMethod = atCls.getMethod("currentActivityThread");
            r.getApplicationThreadMethod = atCls.getMethod("getApplicationThread");
            Class<?> iAppThreadCls = Class.forName("android.app.IApplicationThread", false, loader);

            Class<?> iRemoteCls = Class.forName("android.window.IRemoteTransition", false, loader);
            Class<?> iRemoteStubCls = Class.forName("android.window.IRemoteTransition$Stub", false, loader);
            r.iRemoteAsInterface = iRemoteStubCls.getMethod("asInterface", IBinder.class);
            r.txStartAnimation = readStaticIntOrDefault(iRemoteStubCls, "TRANSACTION_startAnimation", 1);
            r.txMergeAnimation = readStaticIntOrDefault(iRemoteStubCls, "TRANSACTION_mergeAnimation", 2);
            r.txTakeOverAnimation = readStaticIntOrDefault(iRemoteStubCls, "TRANSACTION_takeOverAnimation", 3);
            r.txOnTransitionConsumed = readStaticIntOrDefault(iRemoteStubCls, "TRANSACTION_onTransitionConsumed", 4);
            r.txOnTransitionAbort = readStaticIntOrDefault(iRemoteStubCls, "TRANSACTION_onTransitionAbort", 5);

            Class<?> finCbCls = Class.forName("android.window.IRemoteTransitionFinishedCallback", false, loader);
            Class<?> finCbStubCls = Class.forName("android.window.IRemoteTransitionFinishedCallback$Stub", false, loader);
            r.finishedCbAsInterface = finCbStubCls.getMethod("asInterface", IBinder.class);
            Class<?> wctCls = Class.forName("android.window.WindowContainerTransaction", false, loader);
            r.onTransitionFinishedMethod = finCbCls.getMethod(
                    "onTransitionFinished", wctCls, SurfaceControl.Transaction.class);

            Class<?> rtCls = Class.forName("android.window.RemoteTransition", false, loader);
            try {
                r.remoteTransitionCtorWithThread = rtCls.getConstructor(iRemoteCls, iAppThreadCls, String.class);
            } catch (NoSuchMethodException ignored) {
                r.remoteTransitionCtorSimple = rtCls.getConstructor(iRemoteCls, String.class);
            }
            r.makeRemoteTransitionMethod = ActivityOptions.class.getMethod("makeRemoteTransition", rtCls);

            Class<?> tiCls = Class.forName("android.window.TransitionInfo", false, loader);
            Field creatorF = tiCls.getField("CREATOR");
            r.transitionInfoCreator = (Parcelable.Creator<?>) creatorF.get(null);
            r.getTypeMethod = optionalMethod(tiCls, "getType", int.class);
            r.getFlagsMethod = optionalMethod(tiCls, "getFlags", int.class);
            r.releaseAllSurfacesMethod = optionalMethod(tiCls, "releaseAllSurfaces", void.class);
            r.getChangesMethod = tiCls.getMethod("getChanges");
            try {
                r.getRootLeashMethod = tiCls.getMethod("getRootLeash");
            } catch (NoSuchMethodException ignored) {
                r.getRootMethod = tiCls.getMethod("getRoot", int.class);
            }
            Class<?> changeCls = Class.forName("android.window.TransitionInfo$Change", false, loader);
            r.changeGetModeMethod = changeCls.getMethod("getMode");
            r.changeGetLeashMethod = changeCls.getMethod("getLeash");
            r.changeGetTaskInfoMethod = changeCls.getMethod("getTaskInfo");
            r.changeGetEndAbsBoundsMethod = changeCls.getMethod("getEndAbsBounds");

            Class<?> ck2Cls = XposedHelpers.findClass(CK2_CLASS_NAME, loader);
            r.ck2Ctor = ck2Cls.getDeclaredConstructor(RectF.class, RectF.class, PointF.class, boolean.class);
            r.ck2Ctor.setAccessible(true);
            r.ck2W0Field = typedInstanceField(ck2Cls, "W0", boolean.class, e);
            r.ck2H0Field = typedInstanceField(ck2Cls, "H0", boolean.class, e);
            if (r.ck2W0Field == null || r.ck2H0Field == null) return null;

            Class<?> animTypeCls = Class.forName("com.oplus.animation.core.controller.AnimationType", false, loader);
            Field v0F = ck2Cls.getDeclaredField("v0");
            if (Modifier.isStatic(v0F.getModifiers()) || v0F.getType() != animTypeCls) {
                e.append("ck2.v0 type mismatch");
                return null;
            }
            v0F.setAccessible(true);
            r.ck2V0Field = v0F;
            Field launchEnumF = animTypeCls.getField("c");
            r.ck2AnimTypeLaunchEnum = launchEnumF.get(null);
            if (r.ck2AnimTypeLaunchEnum == null) {
                e.append("AnimationType.c missing");
                return null;
            }

            r.ck2StartRadiusMethod = ck2Cls.getDeclaredMethod("A", float.class);
            r.ck2EndRadiusMethod = ck2Cls.getDeclaredMethod("w", float.class);
            r.ck2InitMethod = ck2Cls.getDeclaredMethod("E");
            r.ck2EndMethod = ck2Cls.getDeclaredMethod("D");
            r.ck2StartRadiusMethod.setAccessible(true);
            r.ck2EndRadiusMethod.setAccessible(true);
            r.ck2InitMethod.setAccessible(true);
            r.ck2EndMethod.setAccessible(true);
            r.ck2RetargetMethod = optionalMethod(ck2Cls, "G", void.class, RectF.class, float.class);
            r.ck2UpdateParamsMethod = optionalMethod(ck2Cls, "H", void.class);
            try {
                Class<?> rotConvCls = Class.forName(
                        "com.android.quickstep.util.animation.RotationConversion", false, loader);
                Method gM = ck2Cls.getDeclaredMethod("g", RectF.class, float.class, float.class,
                        rotConvCls, boolean.class, boolean.class, boolean.class, boolean.class);
                if (!Modifier.isStatic(gM.getModifiers()) && gM.getReturnType() == ck2Cls) {
                    gM.setAccessible(true);
                    r.ck2CopyNextMethod = gM;
                }
                Field noneF = rotConvCls.getField("r");
                r.rotationNoneEnum = noneF.get(null);
            } catch (Throwable ignored) {
            }
            r.ck2StartRectField = optionalField(ck2Cls, "d", RectF.class);
            r.ck2CurRectField = optionalField(ck2Cls, "y0", RectF.class);
            r.ck2VelXField = optionalField(ck2Cls, "k", float.class);
            r.ck2VelYField = optionalField(ck2Cls, "s", float.class);
            r.ck2VelWField = optionalField(ck2Cls, "A", float.class);
            r.ck2VelRField = optionalField(ck2Cls, "S", float.class);

            r.uj2Interface = XposedHelpers.findClass("uj2", loader);
            if (!r.uj2Interface.isInterface()) {
                e.append("uj2 is not interface");
                return null;
            }
            r.ck2AddListenerMethod = ck2Cls.getDeclaredMethod("b", r.uj2Interface);
            r.ck2AddListenerMethod.setAccessible(true);

            r.stiffX = floatField(ck2Cls, "l", e);
            r.stiffY = floatField(ck2Cls, "t", e);
            r.stiffW = floatField(ck2Cls, "B", e);
            r.stiffRatio = floatField(ck2Cls, "L", e);
            r.stiffRadius = floatField(ck2Cls, "T", e);
            r.stiffAlpha = floatField(ck2Cls, "b0", e);
            r.stiffRotate = floatField(ck2Cls, "k0", e);
            r.dampX = floatField(ck2Cls, "m", e);
            r.dampY = floatField(ck2Cls, "u", e);
            r.dampW = floatField(ck2Cls, "C", e);
            r.dampRatio = floatField(ck2Cls, "M", e);
            r.dampRadius = floatField(ck2Cls, "U", e);
            r.dampAlpha = floatField(ck2Cls, "c0", e);
            r.dampRotate = floatField(ck2Cls, "l0", e);
            if (r.stiffX == null || r.stiffY == null || r.stiffW == null || r.stiffRatio == null
                    || r.stiffRadius == null || r.stiffAlpha == null || r.stiffRotate == null
                    || r.dampX == null || r.dampY == null || r.dampW == null || r.dampRatio == null
                    || r.dampRadius == null || r.dampAlpha == null || r.dampRotate == null) {
                return null;
            }

            Class<?> txCls = SurfaceControl.Transaction.class;
            r.txSetMatrixMethod = txCls.getMethod("setMatrix", SurfaceControl.class,
                    float.class, float.class, float.class, float.class);
            r.txSetWindowCropMethod = txCls.getMethod("setWindowCrop", SurfaceControl.class, Rect.class);
            r.txSetCornerRadiusMethod = txCls.getMethod("setCornerRadius", SurfaceControl.class, float.class);
            r.txShowMethod = txCls.getMethod("show", SurfaceControl.class);
            r.txHideMethod = txCls.getMethod("hide", SurfaceControl.class);
            r.txRemoveMethod = txCls.getMethod("remove", SurfaceControl.class);
            Class<?> rmCls = Class.forName("android.app.role.RoleManager", false, loader);
            r.roleGetHoldersMethod = rmCls.getMethod("getRoleHolders", String.class);
            return r;
        } catch (Throwable t) {
            e.append("launch bridge reflection error: ").append(t.getClass().getSimpleName())
                    .append(":").append(t.getMessage());
            return null;
        }
    }

    static final class InterruptHandoverRefs {
        Method getTypeMethod;
        Method getFlagsMethod;
        Method releaseAllSurfacesMethod;
        Method ck2CopyNextMethod;
        Method ck2RetargetMethod;
        Method ck2UpdateParamsMethod;
        Object rotationNoneEnum;
        Field ck2StartRectField;
        Field ck2VelXField;
        Field ck2VelYField;
        Field ck2VelWField;
        Field ck2VelRField;
        Method rectTransformApplyMethod; // h99.a(g99, vc9[], int, voa, n6c, RectF, boolean, RectF, vc9)
        Field g99ScaleField;             // g99.a
        Field g99RadiusField;            // g99.j
        Field vc9TaskIdField;            // vc9.a (RemoteAnimationTarget.taskId)
        Field vc9ActivityTypeField;      // vc9.s (activityType; 2=HOME)
        Method tvsApplyMethod;           // m2b.d(uoa, vc9, zhb) (optional drag handover)
        Field tvsCurRectField;           // hc7.s (RectF mapped current rect)
        Method tvsCornerMethod;          // m2b.l()F (current corner radius)
        Method uoaSetMatrixMethod;       // uoa.i(Matrix)
        Method uoaSetCropMethod;         // uoa.n(Rect)
        Method uoaSetSmoothCornerMethod; // uoa.e(FF)V
        Method uoaSetCornerMethod;       // uoa.d(F)Luoa;
    }

    /**
     * Independent reflection shape check for M4 InterruptHandoverAdapter (TransitionInfo rc9
     * methods, ck2.g 8-arg copyNextAnimState, and h99.a anti-jump handover surface blend).
     * Never modifies {@link LauncherSymbols}. Never throws.
     */
    static InterruptHandoverRefs resolveInterruptHandover(long versionCode, ClassLoader loader,
                                                          LauncherSymbols symbols, StringBuilder err) {
        StringBuilder e = err != null ? err : new StringBuilder();
        try {
            if (!GncBridgeSymbols.isSupportedVersion(versionCode)) {
                e.append("unsupported versionCode=").append(versionCode);
                return null;
            }
            Class<?> tiCls = Class.forName("android.window.TransitionInfo", false, loader);
            Method getTypeM = tiCls.getMethod("getType");
            Method getFlagsM = tiCls.getMethod("getFlags");
            Method relM = tiCls.getMethod("releaseAllSurfaces");
            if (getTypeM.getReturnType() != int.class
                    || getFlagsM.getReturnType() != int.class
                    || relM.getReturnType() != void.class) {
                e.append("TransitionInfo method signature mismatch");
                return null;
            }

            Class<?> ck2Cls = XposedHelpers.findClass(CK2_CLASS_NAME, loader);
            Class<?> rotConvCls = Class.forName(
                    "com.android.quickstep.util.animation.RotationConversion", false, loader);
            Method gM = ck2Cls.getDeclaredMethod("g", RectF.class, float.class, float.class,
                    rotConvCls, boolean.class, boolean.class, boolean.class, boolean.class);
            if (Modifier.isStatic(gM.getModifiers()) || gM.getReturnType() != ck2Cls) {
                e.append("ck2.g(8) signature/return mismatch");
                return null;
            }
            gM.setAccessible(true);
            Object noneEnum = rotConvCls.getField("r").get(null);
            if (noneEnum == null) {
                e.append("RotationConversion.r(NONE) missing");
                return null;
            }

            InterruptHandoverRefs r = new InterruptHandoverRefs();
            r.getTypeMethod = getTypeM;
            r.getFlagsMethod = getFlagsM;
            r.releaseAllSurfacesMethod = relM;
            r.ck2CopyNextMethod = gM;
            r.rotationNoneEnum = noneEnum;
            r.ck2RetargetMethod = optionalMethod(ck2Cls, "G", void.class, RectF.class, float.class);
            r.ck2UpdateParamsMethod = optionalMethod(ck2Cls, "H", void.class);
            r.ck2StartRectField = optionalField(ck2Cls, "d", RectF.class);
            r.ck2VelXField = optionalField(ck2Cls, "k", float.class);
            r.ck2VelYField = optionalField(ck2Cls, "s", float.class);
            r.ck2VelWField = optionalField(ck2Cls, "A", float.class);
            r.ck2VelRField = optionalField(ck2Cls, "S", float.class);

            Class<?> h99Cls = XposedHelpers.findClass("h99", loader);
            Class<?> g99Cls = XposedHelpers.findClass(GncBridgeSymbols.SURFACE_PARAMS_CLASS, loader);
            Class<?> vc9Cls = XposedHelpers.findClass(
                    symbols != null && symbols.remoteTargetClass != null ? symbols.remoteTargetClass : "vc9",
                    loader);
            Class<?> vc9ArrCls = java.lang.reflect.Array.newInstance(vc9Cls, 0).getClass();
            Class<?> voaCls = XposedHelpers.findClass("voa", loader);
            Class<?> n6cCls = XposedHelpers.findClass("n6c", loader);
            Method applyM = h99Cls.getDeclaredMethod("a", g99Cls, vc9ArrCls, int.class,
                    voaCls, n6cCls, RectF.class, boolean.class, RectF.class, vc9Cls);
            if (Modifier.isStatic(applyM.getModifiers()) || applyM.getReturnType() != void.class) {
                e.append("h99.a signature mismatch");
                return null;
            }
            applyM.setAccessible(true);
            r.rectTransformApplyMethod = applyM;
            r.g99ScaleField = floatField(g99Cls, "a", e);
            r.g99RadiusField = floatField(g99Cls, "j", e);
            r.vc9TaskIdField = typedInstanceField(vc9Cls, "a", int.class, e);
            r.vc9ActivityTypeField = typedInstanceField(vc9Cls, "s", int.class, e);
            if (r.g99ScaleField == null || r.g99RadiusField == null
                    || r.vc9TaskIdField == null || r.vc9ActivityTypeField == null) {
                return null;
            }
            // Optional TaskViewSimulator (m2b.d) hook for drag-phase seamless handover.
            try {
                Class<?> m2bCls = XposedHelpers.findClass("m2b", loader);
                Class<?> hc7Cls = m2bCls.getSuperclass();
                Class<?> uoaCls = XposedHelpers.findClass(
                        symbols != null && symbols.surfacePropertiesClass != null ? symbols.surfacePropertiesClass : "uoa",
                        loader);
                Class<?> zhbCls = XposedHelpers.findClass("zhb", loader);
                Method dM = optionalMethod(m2bCls, "d", void.class, uoaCls, vc9Cls, zhbCls);
                Field sF = hc7Cls != null ? optionalField(hc7Cls, "s", RectF.class) : null;
                Method lM = optionalMethod(m2bCls, "l", float.class);
                Method uiM = optionalMethod(uoaCls, "i", uoaCls, android.graphics.Matrix.class);
                Method unM = optionalMethod(uoaCls, "n", uoaCls, Rect.class);
                Method ueM = optionalMethod(uoaCls, "e", void.class, float.class, float.class);
                Method udM = optionalMethod(uoaCls, "d", uoaCls, float.class);
                if (dM != null && sF != null && uiM != null && unM != null && (ueM != null || udM != null)) {
                    r.tvsApplyMethod = dM;
                    r.tvsCurRectField = sF;
                    r.tvsCornerMethod = lM;
                    r.uoaSetMatrixMethod = uiM;
                    r.uoaSetCropMethod = unM;
                    r.uoaSetSmoothCornerMethod = ueM;
                    r.uoaSetCornerMethod = udM;
                }
            } catch (Throwable ignored) {
            }
            return r;
        } catch (Throwable t) {
            e.append("interrupt handover reflection error: ").append(t.getClass().getSimpleName())
                    .append(":").append(t.getMessage());
            return null;
        }
    }

    private static Method optionalMethod(Class<?> cls, String name, Class<?> retType, Class<?>... params) {
        try {
            Method m = cls.getDeclaredMethod(name, params);
            if (m.getReturnType() == retType) {
                m.setAccessible(true);
                return m;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static int readStaticIntOrDefault(Class<?> cls, String name, int fallback) {
        try {
            Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            return f.getInt(null);
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
