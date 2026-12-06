package io.github.c17hometoolkit;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

final class RecentsThumbnailHook {
    private static final class ActiveCall {
        final Object view;
        final Object helper;
        boolean applied;

        ActiveCall(Object view, Object helper) {
            this.view = view;
            this.helper = helper;
        }
    }

    private RecentsThumbnailHook() {}

    static void install(Context app, ClassLoader loader) {
        if (!NiagaraCompatGate.matchesTargetRuntime()) return;
        try {
            Class<?> thumb = XposedHelpers.findClass("com.android.quickstep.views.OplusTaskThumbnailViewImpl", loader);
            Class<?> fallback = XposedHelpers.findClass("com.android.quickstep.RecentsActivity", loader);
            Class<?> base = thumb.getSuperclass();
            Field owner = field(base, "c"), task = field(base, "A"), helper = field(base, "y"),
                    skipFloatDraw = field(base, "M");
            Class<?> helperType = helper.getType(), dataType = field(base, "B").getType();
            Method packageName = task.getType().getMethod("getPackageName");
            Field insets = field(dataType, "d"), matrix = field(helperType, "b");
            Class<?> profile = XposedHelpers.findClass("com.android.launcher3.DeviceProfile", loader);
            Method position = helperType.getDeclaredMethod("b", Rect.class, dataType,
                    int.class, int.class, profile, int.class, boolean.class);
            Field helperExt = field(helperType, "c");
            Method irregular = helperExt.getType().getMethod("getIrregularPreviewHelper");
            Field top = field(irregular.getReturnType(), "a"), side = field(irregular.getReturnType(), "b"),
                    scale = field(irregular.getReturnType(), "c");
            Map<Object, Boolean> savedSkipFloatDraw = Collections.synchronizedMap(new WeakHashMap<>());
            ThreadLocal<ActiveCall> active = new ThreadLocal<>();
            AtomicBoolean failed = new AtomicBoolean(), logged = new AtomicBoolean();
            XposedBridge.hookMethod(position, new XC_MethodHook() {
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
                        // Clear irregular letterbox clip, apply cover-crop matrix, and set b.M so
                        // OplusTaskThumbnailViewImpl.onDraw skips drawThumbWithScale's inner float rect.
                        float uniform = (float) height / source.height();
                        top.setFloat(clip, 0f);
                        side.setFloat(clip, 0f);
                        scale.setFloat(clip, uniform);
                        original.setScale(uniform, uniform);
                        original.postTranslate((width - source.width() * uniform) * .5f, 0f);
                        call.applied = true;
                        applyFloatDrawBypass(skipFloatDraw, savedSkipFloatDraw, call.view, true);
                        if (logged.compareAndSet(false, true))
                            HookSettings.log("C17HomeToolkit: QQ fallback thumbnail cover crop applied (float-window draw bypassed)");
                    } catch (Throwable e) {
                        if (failed.compareAndSet(false, true)) HookSettings.log(e);
                    }
                }

            });
            XposedBridge.hookMethod(thumb.getDeclaredMethod("i"), new XC_MethodHook() {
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
                        if (failed.compareAndSet(false, true)) HookSettings.log(e);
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
                        if (failed.compareAndSet(false, true)) HookSettings.log(e);
                    }
                }
            });
        } catch (Throwable e) { HookSettings.log(e); }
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
