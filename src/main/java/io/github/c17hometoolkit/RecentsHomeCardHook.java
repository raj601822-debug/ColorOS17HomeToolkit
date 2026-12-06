package io.github.c17hometoolkit;

import android.animation.AnimatorSet;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

final class RecentsHomeCardHook {
    private RecentsHomeCardHook() {}

    static void install(Context app, ClassLoader loader) {
        if (!NiagaraCompatGate.matchesTargetRuntime()) return;
        try {
            Class<?> fallback = XposedHelpers.findClass("com.android.quickstep.fallback.FallbackRecentsView", loader);
            Class<?> groups = XposedHelpers.findClass("bc4", loader);
            Class<?> endTargetClass = XposedHelpers.findClass(
                    "com.android.quickstep.GestureState$GestureEndTarget", loader);
            Class<?> remoteTargetClass = XposedHelpers.findClass("wya", loader);
            Field first = groups.getDeclaredField("a");
            Field second = groups.getDeclaredField("b");
            Class<?> taskClass = first.getType();
            Field key = taskClass.getDeclaredField("key");
            Field intent = key.getType().getDeclaredField("baseIntent");
            Field homeTaskField = fallback.getDeclaredField("C6");
            Field endTargetRecentsField = endTargetClass.getDeclaredField("q");
            Method bind = fallback.getSuperclass().getDeclaredMethod("N1", ArrayList.class);
            Method shouldAddStub = fallback.getDeclaredMethod("W2", Array.newInstance(taskClass, 0).getClass());
            Method prepareGestureEnd = fallback.getDeclaredMethod(
                    "E2", AnimatorSet.class, endTargetClass, Array.newInstance(remoteTargetClass, 0).getClass());
            Method getHomeTaskView = fallback.getDeclaredMethod("getHomeTaskView");
            Method setCurrentTask = fallback.getDeclaredMethod("setCurrentTask", int.class);
            if (second.getType() != taskClass || intent.getType() != Intent.class
                    || homeTaskField.getType() != taskClass
                    || endTargetRecentsField.getType() != endTargetClass
                    || bind.getReturnType() != void.class
                    || shouldAddStub.getReturnType() != boolean.class
                    || prepareGestureEnd.getReturnType() != void.class
                    || setCurrentTask.getReturnType() != void.class) return;
            for (Field field : new Field[]{first, second, key, intent, homeTaskField, endTargetRecentsField}) {
                field.setAccessible(true);
            }
            getHomeTaskView.setAccessible(true);
            setCurrentTask.setAccessible(true);
            Object endTargetRecents = endTargetRecentsField.get(null);
            if (endTargetRecents == null) return;
            AtomicBoolean failed = new AtomicBoolean();
            AtomicBoolean loggedBind = new AtomicBoolean();
            AtomicBoolean loggedStub = new AtomicBoolean();
            AtomicBoolean loggedClear = new AtomicBoolean();

            // 1. Filter Niagara HOME placeholder before final task-group bind (io7.N1).
            XposedBridge.hookMethod(bind, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (failed.get() || !fallback.isInstance(p.thisObject) || !(p.args[0] instanceof ArrayList)) return;
                    try {
                        String homePkg = NiagaraCompatGate.readDefaultHomePackage(app);
                        if (!NiagaraCompatPolicy.isNiagaraPackage(homePkg)) return;
                        ArrayList<?> original = (ArrayList<?>) p.args[0];
                        ArrayList<Object> filtered = new ArrayList<>(original.size());
                        for (Object group : original) {
                            if (groups.isInstance(group) && second.get(group) == null) {
                                Object task = first.get(group);
                                if (matchesNiagaraHomeTask(task, key, intent, homePkg)) continue;
                            }
                            filtered.add(group);
                        }
                        if (filtered.size() != original.size()) {
                            p.args[0] = filtered;
                            if (loggedBind.compareAndSet(false, true)) {
                                HookSettings.log("C17HomeToolkit: omitted Niagara HOME placeholder from fallback cards");
                            }
                        }
                    } catch (Throwable e) {
                        if (failed.compareAndSet(false, true)) HookSettings.log(e);
                    }
                }
            });

            // 2. Prevent u29.Y2 (showCurrentTask) from creating a Niagara HOME stub TaskView directly.
            XposedBridge.hookMethod(shouldAddStub, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (failed.get() || !(p.args[0] instanceof Object[])) return;
                    try {
                        Object[] tasks = (Object[]) p.args[0];
                        if (tasks.length != 1 || tasks[0] == null) return;
                        String homePkg = NiagaraCompatGate.readDefaultHomePackage(app);
                        if (!NiagaraCompatPolicy.isNiagaraPackage(homePkg)) return;
                        Object taskKey = key.get(tasks[0]);
                        Intent base = taskKey == null ? null : (Intent) intent.get(taskKey);
                        ComponentName cmp = base == null ? null : base.getComponent();
                        if (cmp != null && RecentsHomeCardPolicy.shouldSkipHomeStub(
                                tasks.length, isHomeIntent(base), homePkg,
                                cmp.getPackageName(), cmp.getClassName())) {
                            p.setResult(false);
                            if (loggedStub.compareAndSet(false, true)) {
                                HookSettings.log("C17HomeToolkit: skipped Niagara HOME stub TaskView in fallback");
                            }
                        }
                    } catch (Throwable e) {
                        if (failed.compareAndSet(false, true)) HookSettings.log(e);
                    }
                }
            });

            // 3. Clear stale Niagara HOME C6 when E2 cannot schedule its end-listener
            // (either ColorOS 17 passed animSet == null, or our W2 hook skipped creating the stub TaskView).
            XposedBridge.hookMethod(prepareGestureEnd, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (failed.get() || p.args[1] != endTargetRecents) return;
                    try {
                        Object homeTask = homeTaskField.get(p.thisObject);
                        if (homeTask == null) return;
                        String homePkg = NiagaraCompatGate.readDefaultHomePackage(app);
                        if (!NiagaraCompatPolicy.isNiagaraPackage(homePkg)) return;
                        boolean animSetNull = p.args[0] == null;
                        boolean hasHomeTaskView = getHomeTaskView.invoke(p.thisObject) != null;
                        Object taskKey = key.get(homeTask);
                        Intent base = taskKey == null ? null : (Intent) intent.get(taskKey);
                        ComponentName cmp = base == null ? null : base.getComponent();
                        if (cmp != null && RecentsHomeCardPolicy.shouldClearHomeTaskOnRecentsEnd(
                                animSetNull, hasHomeTaskView, true, isHomeIntent(base), homePkg,
                                cmp.getPackageName(), cmp.getClassName())) {
                            setCurrentTask.invoke(p.thisObject, -1);
                            if (loggedClear.compareAndSet(false, true)) {
                                HookSettings.log("C17HomeToolkit: cleared stale Niagara HOME C6 after E2");
                            }
                        }
                    } catch (Throwable e) {
                        if (failed.compareAndSet(false, true)) HookSettings.log(e);
                    }
                }
            });
        } catch (Throwable e) { HookSettings.log(e); }
    }

    private static boolean isHomeIntent(Intent base) {
        return base != null && Intent.ACTION_MAIN.equals(base.getAction())
                && base.hasCategory(Intent.CATEGORY_HOME);
    }

    private static boolean matchesNiagaraHomeTask(Object task, Field key, Field intent, String homePkg)
            throws IllegalAccessException {
        if (task == null) return false;
        Object taskKey = key.get(task);
        Intent base = taskKey == null ? null : (Intent) intent.get(taskKey);
        ComponentName cmp = base == null ? null : base.getComponent();
        return cmp != null && RecentsHomeCardPolicy.exclude(
                isHomeIntent(base), homePkg, cmp.getPackageName(), cmp.getClassName(), false);
    }
}
