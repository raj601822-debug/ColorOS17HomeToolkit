package io.github.c17launcherfix;

import android.content.Context;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Resets stale NativeScaleX/Y (MultiPropertyFactory slot 2) and snapshot scale J on
 * OplusStackTaskView inside Niagara's FallbackRecentsView in Stack mode.
 *
 * <p>Root cause: launching a task from Recents animates TaskView.setScaleX/Y (slot 2)
 * up to fullscreen scale (~1.54x) via k49.f. On reset/recycle/re-bind in Stack mode,
 * OplusStackTaskView.A() skips super.A() to preserve stack translationZ, and Stack V2
 * scroll curve (fo9.a) only writes slot 3 (~0.95x), leaving any non-index-0 card
 * multiplied to ~1.46x behind the front card and extending behind the Clear button.
 */
final class RecentsTaskScaleHook {
    private static final String TAG = "C17LauncherFix: recents task scale: ";

    private RecentsTaskScaleHook() {}

    static void install(Context app, ClassLoader loader) {
        if (!NiagaraCompatGate.matchesTargetRuntime()) return;
        try {
            Class<?> stackTaskViewClass = XposedHelpers.findClass(
                    "com.android.quickstep.views.OplusStackTaskView", loader);
            Class<?> oplusTaskViewClass = XposedHelpers.findClass(
                    "com.android.quickstep.views.a", loader);
            Class<?> taskViewClass = XposedHelpers.findClass(
                    "com.android.quickstep.views.c", loader);
            Class<?> taskClass = XposedHelpers.findClass(
                    "com.android.systemui.shared.recents.model.Task", loader);
            Class<?> orientedStateClass = XposedHelpers.findClass("p09", loader);
            Class<?> recentsActivityClass = XposedHelpers.findClass(
                    "com.android.quickstep.RecentsActivity", loader);
            Class<?> fallbackRecentsClass = XposedHelpers.findClass(
                    "com.android.quickstep.fallback.FallbackRecentsView", loader);
            Class<?> baseStateClass = XposedHelpers.findClass(
                    "com.android.launcher3.statemanager.BaseState", loader);
            Class<?> recentsStateClass = XposedHelpers.findClass("w09", loader);

            Method resetTransformsA = stackTaskViewClass.getDeclaredMethod("A");
            Method getMIsStack = stackTaskViewClass.getDeclaredMethod("getMIsStack");
            Method bindTask = oplusTaskViewClass.getDeclaredMethod("D", taskClass, orientedStateClass);
            Method getNativeScaleX = taskViewClass.getDeclaredMethod("getNativeScaleX");
            Method getNativeScaleY = taskViewClass.getDeclaredMethod("getNativeScaleY");
            Method setNativeScaleX = taskViewClass.getDeclaredMethod("setNativeScaleX", float.class);
            Method setNativeScaleY = taskViewClass.getDeclaredMethod("setNativeScaleY", float.class);
            Method onTransitionComplete = fallbackRecentsClass.getDeclaredMethod(
                    "onStateTransitionComplete", baseStateClass);
            Method onGestureEnd = fallbackRecentsClass.getDeclaredMethod("B2");

            Field stackLaunchAnimField = stackTaskViewClass.getDeclaredField("l2");
            Field stackAdjacentAnimField = stackTaskViewClass.getDeclaredField("m2");
            Field stackPressedField = stackTaskViewClass.getDeclaredField("k2");
            Field launchAnimField = oplusTaskViewClass.getDeclaredField("r1");
            Field adjacentAnimField = oplusTaskViewClass.getDeclaredField("L1");
            Field snapshotScaleField = taskViewClass.getDeclaredField("J");
            Field activityField = taskViewClass.getDeclaredField("L");
            Field stateDefaultField = recentsStateClass.getDeclaredField("j");
            Field stateHomeField = recentsStateClass.getDeclaredField("m");

            if (resetTransformsA.getReturnType() != void.class
                    || getMIsStack.getReturnType() != boolean.class
                    || bindTask.getReturnType() != void.class
                    || getNativeScaleX.getReturnType() != float.class
                    || getNativeScaleY.getReturnType() != float.class
                    || setNativeScaleX.getReturnType() != void.class
                    || setNativeScaleY.getReturnType() != void.class
                    || onTransitionComplete.getReturnType() != void.class
                    || onGestureEnd.getReturnType() != void.class
                    || stackLaunchAnimField.getType() != boolean.class
                    || stackAdjacentAnimField.getType() != boolean.class
                    || stackPressedField.getType() != boolean.class
                    || launchAnimField.getType() != boolean.class
                    || adjacentAnimField.getType() != boolean.class
                    || snapshotScaleField.getType() != float.class) {
                return;
            }

            for (Field f : new Field[]{stackLaunchAnimField, stackAdjacentAnimField, stackPressedField,
                    launchAnimField, adjacentAnimField, snapshotScaleField, activityField,
                    stateDefaultField, stateHomeField}) {
                f.setAccessible(true);
            }
            for (Method m : new Method[]{getMIsStack, getNativeScaleX, getNativeScaleY,
                    setNativeScaleX, setNativeScaleY}) {
                m.setAccessible(true);
            }

            Object stateDefault = stateDefaultField.get(null);
            Object stateHome = stateHomeField.get(null);
            if (stateDefault == null || stateHome == null) return;

            AtomicBoolean failed = new AtomicBoolean();
            AtomicBoolean logged = new AtomicBoolean();

            TaskViewSanitizer sanitizer = (taskView, homePkg, reason) -> {
                if (failed.get() || !stackTaskViewClass.isInstance(taskView)) return;
                try {
                    boolean isFallback = recentsActivityClass.isInstance(activityField.get(taskView));
                    if (!isFallback && taskView instanceof View) {
                        isFallback = fallbackRecentsClass.isInstance(((View) taskView).getParent());
                    }
                    if (!isFallback) return;

                    boolean isStack = Boolean.TRUE.equals(getMIsStack.invoke(taskView));
                    boolean launchRunning = stackLaunchAnimField.getBoolean(taskView)
                            || launchAnimField.getBoolean(taskView);
                    boolean adjacentRunning = stackAdjacentAnimField.getBoolean(taskView)
                            || adjacentAnimField.getBoolean(taskView);
                    boolean pressedOrDragged = stackPressedField.getBoolean(taskView);
                    float nativeScaleX = (Float) getNativeScaleX.invoke(taskView);
                    float nativeScaleY = (Float) getNativeScaleY.invoke(taskView);
                    float snapshotScale = snapshotScaleField.getFloat(taskView);

                    if (!RecentsTaskScalePolicy.shouldResetNativeScale(
                            Build.MODEL, homePkg, isFallback, isStack,
                            launchRunning, adjacentRunning, pressedOrDragged,
                            nativeScaleX, nativeScaleY, snapshotScale)) {
                        return;
                    }

                    snapshotScaleField.setFloat(taskView, 1.0f);
                    setNativeScaleX.invoke(taskView, 1.0f);
                    setNativeScaleY.invoke(taskView, 1.0f);

                    if (logged.compareAndSet(false, true)) {
                        HookSettings.log(TAG + "reset stale NativeScale (" + reason
                                + ", scaleX=" + nativeScaleX
                                + ", scaleY=" + nativeScaleY
                                + ", J=" + snapshotScale + ")");
                    }
                } catch (Throwable e) {
                    if (failed.compareAndSet(false, true)) HookSettings.log(e);
                }
            };

            XposedBridge.hookMethod(resetTransformsA, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (failed.get()) return;
                    String homePkg = NiagaraCompatGate.readDefaultHomePackage(app);
                    sanitizer.sanitize(p.thisObject, homePkg, "OplusStackTaskView.A");
                }
            });

            XposedBridge.hookMethod(bindTask, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (failed.get()) return;
                    if (!stackTaskViewClass.isInstance(p.thisObject)) return;
                    String homePkg = NiagaraCompatGate.readDefaultHomePackage(app);
                    sanitizer.sanitize(p.thisObject, homePkg, "OplusTaskView.bind");
                }
            });

            RecentsSweeper sweeper = (recentsView, reason) -> {
                if (failed.get() || !(recentsView instanceof ViewGroup)) return;
                String homePkg = NiagaraCompatGate.readDefaultHomePackage(app);
                if (!NiagaraCompatPolicy.isNiagaraPackage(homePkg)) return;
                ViewGroup group = (ViewGroup) recentsView;
                int count = group.getChildCount();
                for (int i = 0; i < count; i++) {
                    View child = group.getChildAt(i);
                    if (stackTaskViewClass.isInstance(child)) {
                        sanitizer.sanitize(child, homePkg, reason);
                    }
                }
            };

            XposedBridge.hookMethod(onTransitionComplete, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    Object finalState = p.args[0];
                    if (finalState == stateDefault || finalState == stateHome) {
                        sweeper.sweep(p.thisObject, "onStateTransitionComplete");
                    }
                }
            });

            XposedBridge.hookMethod(onGestureEnd, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    sweeper.sweep(p.thisObject, "FallbackRecentsView.B2");
                }
            });

            HookSettings.log(TAG + "hook installed");
        } catch (Throwable e) {
            HookSettings.log(TAG + "hook skipped");
            HookSettings.log(e);
        }
    }

    private interface TaskViewSanitizer {
        void sanitize(Object taskView, String homePkg, String reason);
    }

    private interface RecentsSweeper {
        void sweep(Object recentsView, String reason);
    }
}
