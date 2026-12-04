package io.github.c17launcherfix;

import android.content.ComponentName;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * system_server ("android") hooks for ColorOS 17 third-party launcher support:
 * 1) FlexibleTaskController.isFixRotationLandScapeRecentToFlexible: recognize RecentsActivity / third-party
 *    Home as fixed-rotation launching app so landscape swipe-up-to-floating-window uses ColorOS's native
 *    32768 pending-transition smooth portrait fade-in instead of snapping mid-animation.
 * 2) DisplayContentExtImpl.isLauncherActivity: recognize third-party Home (isActivityTypeHome()) so
 *    seamless FixedRotationTransform is not prematurely intercepted when returning to portrait Home.
 * 3) FlexibleTaskController.shouldApplyFixedRotationForNonTopVisibleActivity & applyFixedRotationIfNeeded:
 *    allow third-party Home behind floating windows to receive FixedRotationTransform like stock Launcher.
 * 4) AccessibilityManagerService.onBootPhase & AccessibilityUserState.serviceDisconnectedLocked:
 *    drive NiagaraAccessibilityGuard to keep Niagara's LockScreenService enabled and bound.
 * 5) OplusAppStartConfirmManager.checkStartActivityForConfirm: skip ColorOS "app A wants to open app B"
 *    confirmation when the caller is the Home task (third-party launcher), keeping the native
 *    interception for jumps initiated from ordinary apps.
 */
final class SystemServerHook {
    private static final String TAG = "C17LauncherFix[sys]: ";
    private static final AtomicBoolean installed = new AtomicBoolean();

    private SystemServerHook() {}

    static void install(ClassLoader loader) {
        if (!installed.compareAndSet(false, true)) {
            return;
        }
        HookSettings.log(TAG + "installing system_server hooks");
        installLandscapeFlexibleTransitionHook(loader);
        installSeamlessLauncherHook(loader);
        installFixedRotationBehindFlexibleHooks(loader);
        installAccessibilityGuardHooks(loader);
        AppStartConfirmHook.install(loader);
        NavigationServerHooks.install(loader);
    }

    /**
     * Hook A: FlexibleTaskController.isFixRotationLandScapeRecentToFlexible(Task)
     * Stock ColorOS hardcodes "com.android.launcher/.Launcher".equals(fixedRotationLaunchingApp.shortComponentName).
     * When a third-party launcher is active, fixedRotationLaunchingApp is com.android.launcher/com.android.quickstep.RecentsActivity
     * (isActivityTypeRecents) or the third-party Home (isActivityTypeHome).
     */
    private static void installLandscapeFlexibleTransitionHook(ClassLoader loader) {
        try {
            Class<?> ftcClass = XposedHelpers.findClass("com.android.server.wm.FlexibleTaskController", loader);
            Class<?> taskClass = XposedHelpers.findClass("com.android.server.wm.Task", loader);
            Class<?> zoomDisplayClass = XposedHelpers.findClass("com.android.server.wm.OplusZoomDisplay", loader);
            Method method = XposedHelpers.findMethodExact(
                    ftcClass, "isFixRotationLandScapeRecentToFlexible", taskClass);

            AtomicBoolean failed = new AtomicBoolean();
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failed.get() || param.hasThrowable()
                            || !HookSettings.fixLandscape()
                            || !Boolean.FALSE.equals(param.getResult())) {
                        return;
                    }
                    try {
                        Object task = param.args[0];
                        if (task == null) return;
                        Object zoomDisplay = XposedHelpers.callStaticMethod(zoomDisplayClass, "getInstance");
                        if (zoomDisplay == null) return;
                        int screenType = (Integer) XposedHelpers.callMethod(zoomDisplay, "getScreenType");
                        boolean isPort = (Boolean) XposedHelpers.callMethod(zoomDisplay, "isPortScreen");
                        if (screenType != 1 || isPort) return;

                        Object dc = XposedHelpers.callMethod(task, "getDisplayContent");
                        if (dc == null) return;
                        Object wrapper = XposedHelpers.callMethod(dc, "getWrapper");
                        if (wrapper == null) return;
                        Object fixedApp = XposedHelpers.callMethod(wrapper, "getFixedRotationLaunchingApp");
                        if (fixedApp == null) return;

                        boolean isRecentsOrHome = Boolean.TRUE.equals(
                                XposedHelpers.callMethod(fixedApp, "isActivityTypeRecents"))
                                || Boolean.TRUE.equals(XposedHelpers.callMethod(fixedApp, "isActivityTypeHome"));
                        if (!isRecentsOrHome) return;

                        boolean hasTransient = Boolean.TRUE.equals(
                                XposedHelpers.callMethod(dc, "hasFixedRotationTransientLaunch"));
                        if (!hasTransient) return;

                        param.setResult(true);
                        Object shortName = XposedHelpers.getObjectField(fixedApp, "shortComponentName");
                        HookSettings.log(TAG + "enabled 32768 landscape-recent-to-flexible transition for " + shortName);
                    } catch (Throwable error) {
                        reportFailure(failed, "isFixRotationLandScapeRecentToFlexible", error);
                    }
                }
            });
            HookSettings.log(TAG + "installed FlexibleTaskController.isFixRotationLandScapeRecentToFlexible hook");
        } catch (Throwable error) {
            HookSettings.log(TAG + "failed to install isFixRotationLandScapeRecentToFlexible hook");
            HookSettings.log(error);
        }
    }

    /**
     * Hook B: DisplayContentExtImpl.isLauncherActivity(ActivityRecord)
     * Stock ColorOS checks r.isActivityTypeHome() && "com.android.launcher/.Launcher".equals(r.shortComponentName).
     * Relaxing to any isActivityTypeHome() lets third-party portrait Home use seamless FixedRotationTransform.
     */
    private static void installSeamlessLauncherHook(ClassLoader loader) {
        try {
            Class<?> dcExtClass = XposedHelpers.findClass("com.android.server.wm.DisplayContentExtImpl", loader);
            Class<?> arClass = XposedHelpers.findClass("com.android.server.wm.ActivityRecord", loader);
            Method method = XposedHelpers.findMethodExact(dcExtClass, "isLauncherActivity", arClass);

            AtomicBoolean logged = new AtomicBoolean();
            AtomicBoolean failed = new AtomicBoolean();
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failed.get() || param.hasThrowable()
                            || !HookSettings.fixLandscape()
                            || !Boolean.FALSE.equals(param.getResult())) {
                        return;
                    }
                    try {
                        Object ar = param.args[0];
                        if (ar != null && Boolean.TRUE.equals(XposedHelpers.callMethod(ar, "isActivityTypeHome"))) {
                            param.setResult(true);
                            if (logged.compareAndSet(false, true)) {
                                Object shortName = XposedHelpers.getObjectField(ar, "shortComponentName");
                                HookSettings.log(TAG + "recognized third-party Home as launcher for seamless rotation: "
                                        + shortName);
                            }
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "DisplayContentExtImpl.isLauncherActivity", error);
                    }
                }
            });
            HookSettings.log(TAG + "installed DisplayContentExtImpl.isLauncherActivity hook");
        } catch (Throwable error) {
            HookSettings.log(TAG + "failed to install DisplayContentExtImpl.isLauncherActivity hook");
            HookSettings.log(error);
        }
    }

    /**
     * Hook C & D: FlexibleTaskController.shouldApplyFixedRotationForNonTopVisibleActivity & applyFixedRotationIfNeeded.
     * Both hardcode "com.android.launcher".equals(ar.packageName); extend to third-party Home activities.
     */
    private static void installFixedRotationBehindFlexibleHooks(ClassLoader loader) {
        try {
            Class<?> ftcClass = XposedHelpers.findClass("com.android.server.wm.FlexibleTaskController", loader);
            Class<?> arClass = XposedHelpers.findClass("com.android.server.wm.ActivityRecord", loader);
            Class<?> dcClass = XposedHelpers.findClass("com.android.server.wm.DisplayContent", loader);

            Method shouldApply = XposedHelpers.findMethodExact(
                    ftcClass, "shouldApplyFixedRotationForNonTopVisibleActivity", arClass);
            AtomicBoolean failedShould = new AtomicBoolean();
            XposedBridge.hookMethod(shouldApply, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failedShould.get() || param.hasThrowable()
                            || !HookSettings.fixLandscape()
                            || !Boolean.FALSE.equals(param.getResult())) {
                        return;
                    }
                    try {
                        Object ar = param.args[0];
                        if (ar == null) return;
                        if (!XposedHelpers.getBooleanField(ar, "mLaunchTaskBehind")) return;
                        if (!Boolean.TRUE.equals(XposedHelpers.callMethod(ar, "isActivityTypeHome"))) return;
                        Object task = XposedHelpers.callMethod(ar, "getTask");
                        if (task == null) return;
                        Object wrapper = XposedHelpers.callMethod(task, "getWrapper");
                        Object ext = wrapper != null ? XposedHelpers.callMethod(wrapper, "getExtImpl") : null;
                        if (ext != null && Boolean.TRUE.equals(XposedHelpers.callMethod(ext, "isLaunchTaskBehind"))) {
                            param.setResult(true);
                        }
                    } catch (Throwable error) {
                        reportFailure(failedShould, "shouldApplyFixedRotationForNonTopVisibleActivity", error);
                    }
                }
            });

            Method applyIfNeeded = XposedHelpers.findMethodExact(
                    ftcClass, "applyFixedRotationIfNeeded", arClass);
            Method applyTransform = XposedHelpers.findMethodExact(
                    ftcClass, "applyFixedRotationTransform", arClass, dcClass, int.class);
            AtomicBoolean failedApply = new AtomicBoolean();
            XposedBridge.hookMethod(applyIfNeeded, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (failedApply.get() || !HookSettings.fixLandscape()) return;
                    try {
                        Object ar = param.args[0];
                        if (ar == null) return;
                        Object pkgName = XposedHelpers.getObjectField(ar, "packageName");
                        if (DefaultHomePolicy.isStock((String) pkgName)) return;
                        if (!Boolean.TRUE.equals(XposedHelpers.callMethod(ar, "isActivityTypeHome"))) return;
                        Object dc = XposedHelpers.getObjectField(ar, "mDisplayContent");
                        if (dc == null) return;

                        int reqOrientation = (Integer) XposedHelpers.callMethod(ar, "getOverrideOrientation");
                        int dispRotation = (Integer) XposedHelpers.callMethod(dc, "getRotation");
                        Object displayRotation = XposedHelpers.callMethod(dc, "getDisplayRotation");
                        int targetRotation = (Integer) XposedHelpers.callMethod(
                                displayRotation, "rotationForOrientation", reqOrientation, dispRotation);
                        if (targetRotation != -1 && targetRotation != dispRotation) {
                            Object frames = XposedHelpers.callMethod(ar, "getFixedRotationTransformDisplayFrames");
                            if (frames == null || XposedHelpers.getIntField(frames, "mRotation") != targetRotation) {
                                applyTransform.invoke(null, ar, dc, targetRotation);
                            }
                        } else {
                            XposedHelpers.callMethod(dc, "applyFixedRotationForNonTopVisibleActivityIfNeeded", ar);
                        }
                        param.setResult(null);
                    } catch (Throwable error) {
                        reportFailure(failedApply, "applyFixedRotationIfNeeded", error);
                    }
                }
            });

            HookSettings.log(TAG + "installed FlexibleTaskController fixed-rotation Home hooks");
        } catch (Throwable error) {
            HookSettings.log(TAG + "failed to install FlexibleTaskController fixed-rotation Home hooks");
            HookSettings.log(error);
        }
    }

    /**
     * Hook E: AccessibilityManagerService.onBootPhase + AccessibilityUserState.serviceDisconnectedLocked
     * for Niagara LockScreenService keep-alive.
     */
    private static void installAccessibilityGuardHooks(ClassLoader loader) {
        try {
            Class<?> amsClass = XposedHelpers.findClass(
                    "com.android.server.accessibility.AccessibilityManagerService", loader);
            Class<?> userStateClass = XposedHelpers.findClass(
                    "com.android.server.accessibility.AccessibilityUserState", loader);
            Class<?> connClass = XposedHelpers.findClass(
                    "com.android.server.accessibility.AccessibilityServiceConnection", loader);

            Method onBootPhase = XposedHelpers.findMethodExact(amsClass, "onBootPhase", int.class);
            AtomicBoolean failedBoot = new AtomicBoolean();
            XposedBridge.hookMethod(onBootPhase, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failedBoot.get()) return;
                    try {
                        int phase = (Integer) param.args[0];
                        if (phase == 600 || phase == 1000) {
                            NiagaraAccessibilityGuard.getInstance().onBootPhase(param.thisObject, phase);
                        }
                    } catch (Throwable error) {
                        reportFailure(failedBoot, "AMS.onBootPhase", error);
                    }
                }
            });

            Method serviceDisconnected = XposedHelpers.findMethodExact(
                    userStateClass, "serviceDisconnectedLocked", connClass);
            AtomicBoolean failedDisc = new AtomicBoolean();
            XposedBridge.hookMethod(serviceDisconnected, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failedDisc.get() || !HookSettings.niagaraA11yKeepAlive()) return;
                    try {
                        int userId = XposedHelpers.getIntField(param.thisObject, "mUserId");
                        if (userId != 0) return;
                        Object conn = param.args[0];
                        if (conn == null) return;
                        Object cn = XposedHelpers.callMethod(conn, "getComponentName");
                        if (NiagaraAccessibilityGuard.TARGET_COMPONENT.equals(cn)) {
                            NiagaraAccessibilityGuard.getInstance().onTargetDisconnected();
                        }
                    } catch (Throwable error) {
                        reportFailure(failedDisc, "AccessibilityUserState.serviceDisconnectedLocked", error);
                    }
                }
            });

            HookSettings.log(TAG + "installed Niagara accessibility guard hooks (AMS.onBootPhase + serviceDisconnectedLocked)");
        } catch (Throwable error) {
            HookSettings.log(TAG + "failed to install Niagara accessibility guard hooks");
            HookSettings.log(error);
        }
    }

    private static void reportFailure(AtomicBoolean failed, String feature, Throwable error) {
        if (failed.compareAndSet(false, true)) {
            HookSettings.log(TAG + feature + " failed; disabling hook");
            HookSettings.log(error);
        }
    }
}
