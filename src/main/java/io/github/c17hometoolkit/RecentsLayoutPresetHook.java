package io.github.c17hometoolkit;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicBoolean;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Restores LayoutEffectEngineManager to ActivePreset.STACK on FallbackRecentsView
 * when ColorOS 17 leaves it in ActivePreset.LINEAR after non-Recents swipe gestures
 * (such as landscape swipe-up into floating window).
 */
final class RecentsLayoutPresetHook {
    private static final String TAG = "C17HomeToolkit: recents layout preset: ";

    private RecentsLayoutPresetHook() {}

    static void install(Context app, ClassLoader loader) {
        if (!NiagaraCompatGate.matchesTargetRuntime()) return;
        try {
            Class<?> fallback = XposedHelpers.findClass(
                    "com.android.quickstep.fallback.FallbackRecentsView", loader);
            Class<?> baseState = XposedHelpers.findClass(
                    "com.android.launcher3.statemanager.BaseState", loader);
            Class<?> recentsState = XposedHelpers.findClass("w09", loader);
            Class<?> stateController = XposedHelpers.findClass("zn3", loader);
            Class<?> oplusPaged = XposedHelpers.findClass("com.oplus.quickstep.views.a", loader);
            Class<?> managerClass = XposedHelpers.findClass("xu5", loader);
            Class<?> mergeClass = XposedHelpers.findClass("av5", loader);
            Class<?> presetEnum = XposedHelpers.findClass(
                    "com.oplus.quickstep.v2.layouteffect.LayoutEffectEngineManager$ActivePreset", loader);
            Class<?> runtimeEnum = XposedHelpers.findClass(
                    "com.oplus.quickstep.v2.layouteffect.LayoutEffectEngineManager$RuntimeState", loader);
            Class<?> featureFlags = XposedHelpers.findClass("xy", loader);
            Class<?> stackSettings = XposedHelpers.findClass(
                    "com.oplus.quickstep.common.settingsvalue.a", loader);

            Method onTransitionComplete = fallback.getDeclaredMethod("onStateTransitionComplete", baseState);
            Method onGestureEnd = fallback.getDeclaredMethod("B2");
            Method controllerSetState = stateController.getDeclaredMethod("setState", Object.class);
            Field controllerView = stateController.getDeclaredField("r");
            Method getManager = oplusPaged.getDeclaredMethod("getLayoutEffectEngineManager");
            Method setActivePreset = managerClass.getDeclaredMethod("n", presetEnum);
            Field activePresetField = managerClass.getDeclaredField("e");
            Field appliedPresetField = managerClass.getDeclaredField("f");
            Field runtimeStateField = managerClass.getDeclaredField("i");
            Field activeMergeField = managerClass.getDeclaredField("q");
            Field mergeTargetField = mergeClass.getDeclaredField("c");
            Method v2EnabledMethod = featureFlags.getDeclaredMethod("t0");
            Method stackedSettingMethod = stackSettings.getDeclaredMethod("d");

            Field stateDefaultField = recentsState.getDeclaredField("j");
            Field stateHomeField = recentsState.getDeclaredField("m");
            Field stackPresetField = presetEnum.getDeclaredField("q");
            Field idleRuntimeField = runtimeEnum.getDeclaredField("c");

            if (onTransitionComplete.getReturnType() != void.class
                    || onGestureEnd.getReturnType() != void.class
                    || controllerSetState.getReturnType() != void.class
                    || controllerView.getType() != fallback
                    || getManager.getReturnType() != managerClass
                    || setActivePreset.getReturnType() != void.class
                    || activePresetField.getType() != presetEnum
                    || appliedPresetField.getType() != presetEnum
                    || runtimeStateField.getType() != runtimeEnum
                    || activeMergeField.getType() != mergeClass
                    || mergeTargetField.getType() != presetEnum
                    || v2EnabledMethod.getReturnType() != boolean.class
                    || !Modifier.isStatic(v2EnabledMethod.getModifiers())
                    || stackedSettingMethod.getReturnType() != boolean.class
                    || !Modifier.isStatic(stackedSettingMethod.getModifiers())) {
                return;
            }

            for (Field f : new Field[]{controllerView, activePresetField, appliedPresetField,
                    runtimeStateField, activeMergeField, mergeTargetField,
                    stateDefaultField, stateHomeField, stackPresetField, idleRuntimeField}) {
                f.setAccessible(true);
            }
            for (Method m : new Method[]{getManager, setActivePreset, v2EnabledMethod, stackedSettingMethod}) {
                m.setAccessible(true);
            }

            Object stateDefault = stateDefaultField.get(null);
            Object stateHome = stateHomeField.get(null);
            Object stackPreset = stackPresetField.get(null);
            Object idleRuntime = idleRuntimeField.get(null);
            if (stateDefault == null || stateHome == null || stackPreset == null || idleRuntime == null) return;

            AtomicBoolean failed = new AtomicBoolean();
            AtomicBoolean logged = new AtomicBoolean();

            RunnableGuard restorer = (recentsView, stateEligible) -> {
                if (failed.get() || recentsView == null) return;
                try {
                    String style = Settings.Secure.getString(app.getContentResolver(), RecentsStyle.KEY);
                    String homePkg = NiagaraCompatGate.readDefaultHomePackage(app);
                    boolean v2 = Boolean.TRUE.equals(v2EnabledMethod.invoke(null));
                    boolean stacked = Boolean.TRUE.equals(stackedSettingMethod.invoke(null));
                    Object manager = getManager.invoke(recentsView);
                    if (manager == null) return;
                    Object active = activePresetField.get(manager);
                    Object applied = appliedPresetField.get(manager);
                    Object runtime = runtimeStateField.get(manager);
                    Object merge = activeMergeField.get(manager);
                    boolean alreadyStackAndIdle = active == stackPreset
                            && applied == stackPreset
                            && runtime == idleRuntime
                            && merge == null;
                    boolean animatingToStack = merge != null && mergeTargetField.get(merge) == stackPreset;
                    if (!RecentsLayoutPresetPolicy.shouldRestoreStackPreset(
                            v2, style, Build.MODEL, homePkg, stacked, stateEligible,
                            alreadyStackAndIdle, animatingToStack)) {
                        return;
                    }
                    if (runtime != idleRuntime) {
                        runtimeStateField.set(manager, idleRuntime);
                    }
                    setActivePreset.invoke(manager, stackPreset);
                    if (logged.compareAndSet(false, true)) {
                        HookSettings.log(TAG + "restored STACK preset on FallbackRecentsView");
                    }
                } catch (Throwable e) {
                    if (failed.compareAndSet(false, true)) HookSettings.log(e);
                }
            };

            XposedBridge.hookMethod(onTransitionComplete, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    Object finalState = p.args[0];
                    boolean eligible = finalState == stateDefault || finalState == stateHome;
                    restorer.run(p.thisObject, eligible);
                }
            });

            XposedBridge.hookMethod(onGestureEnd, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    restorer.run(p.thisObject, true);
                }
            });

            XposedBridge.hookMethod(controllerSetState, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (failed.get()) return;
                    Object state = p.args[0];
                    boolean eligible = state == stateDefault || state == stateHome;
                    if (!eligible) return;
                    try {
                        Object rv = controllerView.get(p.thisObject);
                        restorer.run(rv, true);
                    } catch (Throwable e) {
                        if (failed.compareAndSet(false, true)) HookSettings.log(e);
                    }
                }
            });

            HookSettings.log(TAG + "hook installed");
        } catch (Throwable e) {
            HookSettings.log(TAG + "hook skipped");
            HookSettings.log(e);
        }
    }

    private interface RunnableGuard {
        void run(Object recentsView, boolean stateEligible);
    }
}
