package io.github.c17hometoolkit;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

final class RecentsThumbnailHook {
    private static final float EDGE_BLUR_RADIUS = 48f;

    private static final class ActiveCall {
        final Object view;
        final Object helper;
        boolean applied;

        ActiveCall(Object view, Object helper) {
            this.view = view;
            this.helper = helper;
        }
    }

    private static final class FloatCardState {
        final Matrix matrix;
        final int width;
        final int height;
        RenderNode backdrop;
        WeakReference<Bitmap> cachedBitmapRef;
        int cachedW;
        int cachedH;
        int cachedAlpha = -1;
        ColorFilter cachedFilter;

        FloatCardState(Matrix matrix, int width, int height) {
            this.matrix = matrix;
            this.width = width;
            this.height = height;
        }

        void release() {
            if (backdrop != null) {
                backdrop.discardDisplayList();
                backdrop = null;
            }
            cachedBitmapRef = null;
            cachedFilter = null;
        }
    }

    /** Version-gated 17.6.4 reflection bundle for ambient blurred-edge rendering. */
    private static final class AmbientFields {
        final Field thumbPaintField;
        final Field bgPaintField;
        final Field fullscreenParamsField;
        final Field heightExpandField;
        final Field clipPathField;
        final Field cornerRadiusField;
        final Field privacyField;
        final Field contentProtectField;
        final Field bitmapField;
        final Field paramsInsetsField;
        final Field paramsRadiusField;
        final Field paramsScaleField;
        final Method updateClipPathMethod;

        private AmbientFields(Field thumbPaintField, Field bgPaintField, Field fullscreenParamsField,
                              Field heightExpandField, Field clipPathField, Field cornerRadiusField,
                              Field privacyField, Field contentProtectField, Field bitmapField,
                              Field paramsInsetsField, Field paramsRadiusField, Field paramsScaleField,
                              Method updateClipPathMethod) {
            this.thumbPaintField = thumbPaintField;
            this.bgPaintField = bgPaintField;
            this.fullscreenParamsField = fullscreenParamsField;
            this.heightExpandField = heightExpandField;
            this.clipPathField = clipPathField;
            this.cornerRadiusField = cornerRadiusField;
            this.privacyField = privacyField;
            this.contentProtectField = contentProtectField;
            this.bitmapField = bitmapField;
            this.paramsInsetsField = paramsInsetsField;
            this.paramsRadiusField = paramsRadiusField;
            this.paramsScaleField = paramsScaleField;
            this.updateClipPathMethod = updateClipPathMethod;
        }

        static AmbientFields tryResolve(long versionCode, Class<?> thumb, Class<?> base, Class<?> dataType) {
            if (Build.VERSION.SDK_INT < 31 || versionCode != LauncherSymbols.V17_6_4) return null;
            try {
                Field thumbPaintField = field(base, "r");
                Field bgPaintField = field(base, "s");
                Field fullscreenParamsField = field(base, "z");
                Field heightExpandField = field(base, "J");
                Field clipPathField = field(thumb, "U0");
                Field cornerRadiusField = field(thumb, "f1");
                Field privacyField = field(thumb, "d1");
                Field contentProtectField = field(thumb, "e1");
                Class<?> paramsType = fullscreenParamsField.getType();
                Field bitmapField = field(dataType, "a");
                Field paramsInsetsField = field(paramsType, "d");
                Field paramsRadiusField = field(paramsType, "e");
                Field paramsScaleField = field(paramsType, "f");
                if (thumbPaintField.getType() != Paint.class
                        || bgPaintField.getType() != Paint.class
                        || heightExpandField.getType() != float.class
                        || clipPathField.getType() != Path.class
                        || cornerRadiusField.getType() != float.class
                        || privacyField.getType() != boolean.class
                        || contentProtectField.getType() != boolean.class
                        || bitmapField.getType() != Bitmap.class
                        || paramsInsetsField.getType() != RectF.class
                        || paramsRadiusField.getType() != float.class
                        || paramsScaleField.getType() != float.class) {
                    return null;
                }
                Method updateClipPath = null;
                try {
                    Method m = thumb.getDeclaredMethod("A", float.class, float.class, float.class, float.class);
                    if (m.getReturnType() == void.class) {
                        m.setAccessible(true);
                        updateClipPath = m;
                    }
                } catch (Throwable ignored) {
                    // Optional: fallback rounded rect path still works when A() is unavailable.
                }
                return new AmbientFields(thumbPaintField, bgPaintField, fullscreenParamsField,
                        heightExpandField, clipPathField, cornerRadiusField, privacyField,
                        contentProtectField, bitmapField, paramsInsetsField, paramsRadiusField,
                        paramsScaleField, updateClipPath);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private RecentsThumbnailHook() {}

    static void install(Context app, ClassLoader loader, LauncherSymbols symbols, long versionCode) {
        if (!NiagaraCompatGate.matchesTargetRuntime()) { HookInstall.inactive(NiagaraCompatGate.gateMismatchReason()); return; }
        try {
            Class<?> thumb = XposedHelpers.findClass("com.android.quickstep.views.OplusTaskThumbnailViewImpl", loader);
            Class<?> fallback = XposedHelpers.findClass("com.android.quickstep.RecentsActivity", loader);
            Class<?> base = thumb.getSuperclass();
            Field owner = field(base, symbols.thumbOwnerField),
                    task = field(base, symbols.thumbTaskField),
                    helper = field(base, symbols.thumbHelperField),
                    dataField = field(base, symbols.thumbDataField);
            Class<?> helperType = helper.getType(), dataType = dataField.getType();
            Method packageName = task.getType().getMethod("getPackageName");
            Field insets = field(dataType, symbols.thumbDataInsetsField),
                    matrix = field(helperType, symbols.thumbHelperMatrixField);
            Class<?> profile = XposedHelpers.findClass("com.android.launcher3.DeviceProfile", loader);
            Method position = helperType.getDeclaredMethod(symbols.thumbPositionMethod, Rect.class, dataType,
                    int.class, int.class, profile, int.class, boolean.class);
            Method refreshMethod = thumb.getDeclaredMethod(symbols.thumbRefreshMethod);

            AmbientFields ambient = AmbientFields.tryResolve(versionCode, thumb, base, dataType);
            if (ambient == null) {
                installLegacyCoverCrop(app, symbols, thumb, fallback, base, owner, task, helper,
                        packageName, insets, matrix, position, refreshMethod, helperType);
                return;
            }

            Method onDraw = thumb.getDeclaredMethod("onDraw", Canvas.class);
            Map<Object, FloatCardState> floatCards = Collections.synchronizedMap(new WeakHashMap<>());
            Rect srcRect = new Rect();
            RectF dstRect = new RectF();
            RectF pathBounds = new RectF();
            Path fallbackPath = new Path();
            Paint drawPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
            ThreadLocal<ActiveCall> active = new ThreadLocal<>();
            AtomicBoolean failed = new AtomicBoolean(), logged = new AtomicBoolean();
            HookInstall.track(XposedBridge.hookMethod(position, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    ActiveCall call = active.get();
                    if (p.hasThrowable() || call == null || p.thisObject != call.helper || failed.get()) return;
                    try {
                        Rect source = (Rect) p.args[0];
                        Rect bars = (Rect) insets.get(p.args[1]);
                        if (source == null || source.left != 0 || source.top != 0 || bars == null
                                || bars.left != 0 || bars.top != 0 || bars.right != 0 || bars.bottom != 0) return;
                        int width = (Integer) p.args[2], height = (Integer) p.args[3];
                        Matrix original = (Matrix) matrix.get(p.thisObject);
                        float[] values = new float[9];
                        original.getValues(values);
                        if (!original.isAffine() || values[Matrix.MSKEW_X] != 0f || values[Matrix.MSKEW_Y] != 0f
                                || values[Matrix.MSCALE_X] <= 0f
                                || Math.abs(values[Matrix.MSCALE_X] - values[Matrix.MSCALE_Y]) > .001f) return;
                        RectF mapped = new RectF(source);
                        original.mapRect(mapped);
                        float cover = RecentsThumbnailPolicy.coverScale(source.width(), source.height(),
                                width, height, mapped.left, mapped.top, mapped.right, mapped.bottom);
                        if (cover == 1f) return;
                        // Keep the full 9:19.8 card size and the uncropped 9:16 snapshot intact.
                        // Fill top/bottom gaps with blurred edge strips inside the outer smooth card path.
                        call.applied = true;
                        FloatCardState prev = floatCards.put(call.view, new FloatCardState(new Matrix(original), width, height));
                        if (prev != null) prev.release();
                        if (logged.compareAndSet(false, true)) {
                            Object value = task.get(call.view);
                            Object pkg = value == null ? null : packageName.invoke(value);
                            HookSettings.log("C17HomeToolkit: float-window fallback thumbnail ambient-edge fill applied (pkg=" + pkg + ")");
                        }
                    } catch (Throwable e) {
                        HookInstall.noteRuntimeError("l_thumbnail", failed, e);
                    }
                }

            }));
            HookInstall.track(XposedBridge.hookMethod(onDraw, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (failed.get()) return;
                    FloatCardState state = floatCards.get(p.thisObject);
                    if (state == null) return;
                    try {
                        if (!(p.args[0] instanceof Canvas)) return;
                        Canvas canvas = (Canvas) p.args[0];
                        if (!canvas.isHardwareAccelerated()) return;
                        if (ambient.privacyField.getBoolean(p.thisObject)
                                || ambient.contentProtectField.getBoolean(p.thisObject)) return;
                        Object data = dataField.get(p.thisObject);
                        if (data == null) return;
                        Bitmap bitmap = (Bitmap) ambient.bitmapField.get(data);
                        if (bitmap == null || bitmap.isRecycled()
                                || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) return;
                        Paint bgPaint = (Paint) ambient.bgPaintField.get(p.thisObject);
                        Paint thumbPaint = (Paint) ambient.thumbPaintField.get(p.thisObject);
                        if (bgPaint == null || thumbPaint == null) return;
                        View view = (View) p.thisObject;
                        int measuredW = view.getMeasuredWidth();
                        int measuredH = view.getMeasuredHeight();
                        if (measuredW <= 0 || measuredH <= 0
                                || measuredW != state.width || measuredH != state.height) return;

                        Object params = ambient.fullscreenParamsField.get(p.thisObject);
                        if (params == null) return;
                        RectF paramInsets = (RectF) ambient.paramsInsetsField.get(params);
                        float paramScale = ambient.paramsScaleField.getFloat(params);
                        float heightExpand = ambient.heightExpandField.getFloat(p.thisObject);
                        float left = -paramInsets.left;
                        float top = -paramInsets.top;
                        float right = measuredW + paramInsets.right;
                        float bottom = (Float.isNaN(heightExpand)
                                ? measuredH
                                : measuredH + measuredH * heightExpand) + paramInsets.bottom;
                        float cardW = right - left;
                        float cardH = bottom - top;
                        if (cardW <= 0f || cardH <= 0f) return;

                        int savedBgAlpha = bgPaint.getAlpha();
                        int savedThumbAlpha = thumbPaint.getAlpha();
                        ColorFilter filter = thumbPaint.getColorFilter();

                        Path clip = (Path) ambient.clipPathField.get(p.thisObject);
                        boolean useClip = matchesPathBounds(clip, pathBounds, cardW, cardH);
                        if (!useClip && ambient.updateClipPathMethod != null) {
                            float curRadius = ambient.cornerRadiusField.getFloat(p.thisObject);
                            if (curRadius > 0f && cardW > 2f && cardH > 2f) {
                                try {
                                    ambient.updateClipPathMethod.invoke(p.thisObject,
                                            left + 1f, top + 1f, right - 1f, bottom - 1f);
                                    clip = (Path) ambient.clipPathField.get(p.thisObject);
                                    useClip = matchesPathBounds(clip, pathBounds, cardW, cardH);
                                } catch (Throwable ignored) {
                                    // Fall through to rounded-rect path fallback.
                                }
                            }
                        }
                        if (!useClip) {
                            float radius = ambient.cornerRadiusField.getFloat(p.thisObject);
                            if (radius <= 0f) radius = ambient.paramsRadiusField.getFloat(params);
                            fallbackPath.reset();
                            fallbackPath.addRoundRect(left, top, right, bottom, radius, radius, Path.Direction.CW);
                            clip = fallbackPath;
                        }

                        int nodeW = Math.max(1, (int) Math.ceil(cardW));
                        int nodeH = Math.max(1, (int) Math.ceil(cardH));
                        if (state.backdrop == null) {
                            state.backdrop = new RenderNode("C17FloatThumbBg");
                            state.backdrop.setClipToBounds(true);
                            state.backdrop.setRenderEffect(RenderEffect.createBlurEffect(
                                    EDGE_BLUR_RADIUS, EDGE_BLUR_RADIUS, Shader.TileMode.CLAMP));
                        }
                        Bitmap prevBitmap = state.cachedBitmapRef != null ? state.cachedBitmapRef.get() : null;
                        if (prevBitmap != bitmap || state.cachedW != nodeW || state.cachedH != nodeH
                                || state.cachedAlpha != savedThumbAlpha
                                || !Objects.equals(state.cachedFilter, filter)) {
                            state.backdrop.setPosition(0, 0, nodeW, nodeH);
                            drawPaint.setColorFilter(filter);
                            drawPaint.setAlpha(savedThumbAlpha);
                            int bw = bitmap.getWidth();
                            int bh = bitmap.getHeight();
                            int sampleH = Math.max(1, Math.min(20, bh / 90));
                            float halfH = cardH * 0.5f;
                            Canvas rec = state.backdrop.beginRecording(nodeW, nodeH);
                            try {
                                srcRect.set(0, 0, bw, sampleH);
                                dstRect.set(0f, 0f, cardW, halfH);
                                rec.drawBitmap(bitmap, srcRect, dstRect, drawPaint);
                                srcRect.set(0, bh - sampleH, bw, bh);
                                dstRect.set(0f, halfH, cardW, cardH);
                                rec.drawBitmap(bitmap, srcRect, dstRect, drawPaint);
                            } finally {
                                state.backdrop.endRecording();
                            }
                            state.cachedBitmapRef = new WeakReference<>(bitmap);
                            state.cachedW = nodeW;
                            state.cachedH = nodeH;
                            state.cachedAlpha = savedThumbAlpha;
                            state.cachedFilter = filter;
                        }

                        canvas.save();
                        canvas.scale(paramScale, paramScale);
                        canvas.translate(paramInsets.left, paramInsets.top);
                        canvas.clipPath(clip);
                        canvas.save();
                        canvas.translate(left, top);
                        canvas.drawRenderNode(state.backdrop);
                        canvas.restore();
                        drawPaint.setColorFilter(filter);
                        drawPaint.setAlpha(savedThumbAlpha);
                        canvas.drawBitmap(bitmap, state.matrix, drawPaint);
                        canvas.restore();

                        p.setObjectExtra("savedBgPaint", bgPaint);
                        p.setObjectExtra("savedBgAlpha", savedBgAlpha);
                        p.setObjectExtra("savedThumbPaint", thumbPaint);
                        p.setObjectExtra("savedThumbAlpha", savedThumbAlpha);
                        if (savedBgAlpha != 0) bgPaint.setAlpha(0);
                        if (savedThumbAlpha != 0) thumbPaint.setAlpha(0);
                    } catch (Throwable e) {
                        HookInstall.noteRuntimeError("l_thumbnail", failed, e);
                    }
                }

                @Override protected void afterHookedMethod(MethodHookParam p) {
                    Paint bgPaint = (Paint) p.getObjectExtra("savedBgPaint");
                    Integer savedBgAlpha = (Integer) p.getObjectExtra("savedBgAlpha");
                    if (bgPaint != null && savedBgAlpha != null) bgPaint.setAlpha(savedBgAlpha);
                    Paint thumbPaint = (Paint) p.getObjectExtra("savedThumbPaint");
                    Integer savedThumbAlpha = (Integer) p.getObjectExtra("savedThumbAlpha");
                    if (thumbPaint != null && savedThumbAlpha != null) thumbPaint.setAlpha(savedThumbAlpha);
                }
            }));
            HookInstall.track(XposedBridge.hookMethod(refreshMethod, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    p.setObjectExtra("previousCall", active.get());
                    active.remove();
                    if (failed.get()) return;
                    try {
                        if (!fallback.isInstance(owner.get(p.thisObject))) return;
                        if (task.get(p.thisObject) == null) return;
                        if (NiagaraCompatGate.isNiagaraDefaultHome(app))
                            active.set(new ActiveCall(p.thisObject, helper.get(p.thisObject)));
                    } catch (Throwable e) {
                        HookInstall.noteRuntimeError("l_thumbnail", failed, e);
                    }
                }

                @Override protected void afterHookedMethod(MethodHookParam p) {
                    ActiveCall call = active.get();
                    Object previous = p.getObjectExtra("previousCall");
                    if (previous == null) active.remove(); else active.set((ActiveCall) previous);
                    if (failed.get() || (call != null && call.applied)) return;
                    FloatCardState removed = floatCards.remove(p.thisObject);
                    if (removed != null) removed.release();
                }
            }));
        } catch (Throwable e) { HookInstall.fail(e); }
    }

    private static boolean matchesPathBounds(Path clip, RectF pathBounds, float cardW, float cardH) {
        if (clip == null || clip.isEmpty()) return false;
        clip.computeBounds(pathBounds, true);
        return Math.abs(pathBounds.width() - cardW) <= 3f
                && Math.abs(pathBounds.height() - cardH) <= 3f;
    }

    /** Fallback for non-17.6.4 builds (e.g. 17.5.5) where ambient-fill fields are unverified. */
    private static void installLegacyCoverCrop(
            Context app, LauncherSymbols symbols, Class<?> thumb, Class<?> fallback, Class<?> base,
            Field owner, Field task, Field helper, Method packageName, Field insets, Field matrix,
            Method position, Method refreshMethod, Class<?> helperType) throws ReflectiveOperationException {
        Field skipFloatDraw = field(base, symbols.thumbSkipFloatDrawField);
        Field helperExt = field(helperType, symbols.thumbHelperExtField);
        Method irregular = helperExt.getType().getMethod("getIrregularPreviewHelper");
        Field top = field(irregular.getReturnType(), symbols.thumbClipTopField),
                side = field(irregular.getReturnType(), symbols.thumbClipSideField),
                scale = field(irregular.getReturnType(), symbols.thumbClipScaleField);
        Map<Object, Boolean> savedSkipFloatDraw = Collections.synchronizedMap(new WeakHashMap<>());
        ThreadLocal<ActiveCall> active = new ThreadLocal<>();
        AtomicBoolean failed = new AtomicBoolean(), logged = new AtomicBoolean();
        HookInstall.track(XposedBridge.hookMethod(position, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                ActiveCall call = active.get();
                if (p.hasThrowable() || call == null || p.thisObject != call.helper || failed.get()) return;
                try {
                    Rect source = (Rect) p.args[0];
                    Rect bars = (Rect) insets.get(p.args[1]);
                    if (source == null || source.left != 0 || source.top != 0 || bars == null
                            || bars.left != 0 || bars.top != 0 || bars.right != 0 || bars.bottom != 0) return;
                    int width = (Integer) p.args[2], height = (Integer) p.args[3];
                    Matrix original = (Matrix) matrix.get(p.thisObject);
                    float[] values = new float[9];
                    original.getValues(values);
                    if (!original.isAffine() || values[Matrix.MSKEW_X] != 0f || values[Matrix.MSKEW_Y] != 0f
                            || values[Matrix.MSCALE_X] <= 0f
                            || Math.abs(values[Matrix.MSCALE_X] - values[Matrix.MSCALE_Y]) > .001f) return;
                    RectF mapped = new RectF(source);
                    original.mapRect(mapped);
                    float cover = RecentsThumbnailPolicy.coverScale(source.width(), source.height(),
                            width, height, mapped.left, mapped.top, mapped.right, mapped.bottom);
                    if (cover == 1f) return;
                    Object clip = irregular.invoke(helperExt.get(p.thisObject));
                    if (clip == null) return;
                    float uniform = (float) height / source.height();
                    top.setFloat(clip, 0f);
                    side.setFloat(clip, 0f);
                    scale.setFloat(clip, uniform);
                    original.setScale(uniform, uniform);
                    original.postTranslate((width - source.width() * uniform) * .5f, 0f);
                    call.applied = true;
                    applyFloatDrawBypass(skipFloatDraw, savedSkipFloatDraw, call.view, true);
                    if (logged.compareAndSet(false, true)) {
                        HookSettings.log("C17HomeToolkit: legacy QQ fallback thumbnail cover crop applied");
                    }
                } catch (Throwable e) {
                    HookInstall.noteRuntimeError("l_thumbnail", failed, e);
                }
            }
        }));
        HookInstall.track(XposedBridge.hookMethod(refreshMethod, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                p.setObjectExtra("previousCall", active.get());
                active.remove();
                if (failed.get()) return;
                try {
                    if (!fallback.isInstance(owner.get(p.thisObject))) return;
                    Object value = task.get(p.thisObject);
                    if (value == null || !"com.tencent.mobileqq".equals(packageName.invoke(value))) return;
                    if (NiagaraCompatGate.isNiagaraDefaultHome(app))
                        active.set(new ActiveCall(p.thisObject, helper.get(p.thisObject)));
                } catch (Throwable e) {
                    HookInstall.noteRuntimeError("l_thumbnail", failed, e);
                }
            }

            @Override protected void afterHookedMethod(MethodHookParam p) {
                ActiveCall call = active.get();
                Object previous = p.getObjectExtra("previousCall");
                if (previous == null) active.remove(); else active.set((ActiveCall) previous);
                if (failed.get() || (call != null && call.applied)) return;
                try {
                    applyFloatDrawBypass(skipFloatDraw, savedSkipFloatDraw, p.thisObject, false);
                } catch (Throwable e) {
                    HookInstall.noteRuntimeError("l_thumbnail", failed, e);
                }
            }
        }));
        HookSettings.log("C17HomeToolkit: l_thumbnail fell back to legacy cover-crop mode");
    }

    private static void applyFloatDrawBypass(Field skipFloatDraw, Map<Object, Boolean> saved,
                                             Object view, boolean coverApplied)
            throws IllegalAccessException {
        if (coverApplied) {
            Boolean original = saved.get(view);
            if (original == null) {
                original = skipFloatDraw.getBoolean(view);
                saved.put(view, original);
            }
            skipFloatDraw.setBoolean(view,
                    RecentsThumbnailPolicy.effectiveFloatDrawBypass(original, true));
        } else {
            Boolean original = saved.remove(view);
            if (original != null) {
                skipFloatDraw.setBoolean(view,
                        RecentsThumbnailPolicy.effectiveFloatDrawBypass(original, false));
            }
        }
    }

    private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
