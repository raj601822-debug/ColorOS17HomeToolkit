package io.github.c17launcherfix;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Build;
import android.view.SurfaceControl;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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
    /** Delays at which the starting-surface alpha is re-applied after creation (ms). */
    private static final long[] SURFACE_ALPHA_RETRY_DELAYS_MS = {60L, 150L, 320L, 640L};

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
        installOplusStartingSurfaceHook(loader);
        installWallpaperVisibilityHook(loader);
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

    /**
     * Hook F: suppress ColorOS {@code OplusStartingSurface} for a warm third-party Home.
     *
     * The fallback swipe handler ("io3") returns to Home with {@code startActivity(HOME intent)}
     * instead of handing the recents-animation leash over to the Home task. WindowManager therefore
     * treats every swipe-to-Home as a fresh launch of the Home activity and ColorOS attaches an
     * opaque starting surface for it ({@code [BBQ] OplusStartingSurface#...}). That surface is filled
     * from a cached app snapshot and, on a translucent third-party Home (Niagara draws over the
     * wallpaper), it stays on screen until its ~2 s timeout: the user sees a black desktop with a
     * ghost of an old snapshot. The stock Launcher path never does this, and a Home whose process is
     * already alive does not need a starting window at all, so we refuse to attach one.
     */
    private static void installOplusStartingSurfaceHook(ClassLoader loader) {
        try {
            Class<?> controllerClass = XposedHelpers.findClass(
                    "com.android.server.wm.OplusStartingSurfaceController", loader);
            Class<?> arClass = XposedHelpers.findClass("com.android.server.wm.ActivityRecord", loader);

            AtomicBoolean logged = new AtomicBoolean();
            AtomicBoolean failed = new AtomicBoolean();

            XC_MethodHook attachGuard = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failed.get() || param.hasThrowable()) return;
                    try {
                        if (!Boolean.TRUE.equals(param.getResult())) return;
                        if (findWarmThirdPartyHome(param.args, arClass) == null) return;
                        param.setResult(false);
                        if (logged.compareAndSet(false, true)) {
                            HookSettings.log(TAG + "suppressed OplusStartingSurface for third-party Home ("
                                    + param.method.getName() + ")");
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "OplusStartingSurface attach", error);
                    }
                }
            };

            XC_MethodHook forceGuard = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failed.get() || param.hasThrowable()) return;
                    try {
                        if (param.args.length == 0 || !(param.args[0] instanceof android.content.Intent)) return;
                        android.content.Intent intent = (android.content.Intent) param.args[0];
                        if (intent == null || !intent.hasCategory(android.content.Intent.CATEGORY_HOME)) return;
                        if (!Boolean.TRUE.equals(param.getResult())) return;
                        if (findWarmThirdPartyHome(param.args, arClass) == null
                                && !isThirdPartyHomeIntent(intent)) {
                            return;
                        }
                        param.setResult(false);
                        if (logged.compareAndSet(false, true)) {
                            HookSettings.log(TAG + "refused forced starting surface for third-party Home intent");
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "OplusStartingSurface force", error);
                    }
                }
            };

            // Level 2: neutralize the surface object itself. Verified on PJZ110: ColorOS still creates
            // [BBQ] OplusStartingSurface#... even after the controller refused to attach it, so keep the
            // created layer fully transparent for a warm third-party Home. Only alpha is touched, never
            // the surface's internal state, so a partially initialised surface cannot destabilise WM.
            Class<?> surfaceClass = XposedHelpers.findClass(
                    "com.android.server.wm.OplusStartingSurface", loader);
            android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
            AtomicBoolean alphaAppliedLogged = new AtomicBoolean();
            AtomicBoolean alphaErrorLogged = new AtomicBoolean();
            XC_MethodHook hideLayer = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failed.get() || param.hasThrowable()
                            || !(param.getResult() instanceof SurfaceControl)) return;
                    try {
                        if (homeRecordOfSurface(param.thisObject, arClass) == null) return;
                        SurfaceControl layer = (SurfaceControl) param.getResult();
                        Runnable hide = () -> hideSurfaceControl(layer, alphaAppliedLogged, alphaErrorLogged);
                        hide.run();
                        for (long delay : SURFACE_ALPHA_RETRY_DELAYS_MS) {
                            mainHandler.postDelayed(hide, delay);
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "OplusStartingSurface hide", error);
                    }
                }
            };
            int neutralized = XposedBridge.hookAllMethods(
                    surfaceClass, "createSurfaceControl", hideLayer).size();
            installStartingSurfacePublishGuard(surfaceClass, arClass);
            installStartingSurfaceBitmapGuard(loader, surfaceClass, arClass);

            int installed = 0;
            for (String name : new String[] {"attachStartingSurfaceIfNeed", "attachExStartingSurfaceInner"}) {
                installed += XposedBridge.hookAllMethods(controllerClass, name, attachGuard).size();
            }
            installed += XposedBridge.hookAllMethods(
                    controllerClass, "forceAddStartingSurface", forceGuard).size();

            HookSettings.log(TAG + "installed OplusStartingSurface home guard (" + installed
                    + " entry points, " + neutralized + " surface)");
        } catch (Throwable error) {
            HookSettings.log(TAG + "failed to install OplusStartingSurface home guard");
            HookSettings.log(error);
        }
    }

    /**
     * On the verified ROM, createStartingSurface writes alpha=1 after createSurfaceControl, then
     * applyAndPostDelay applies or hands off that transaction. Override the final write in that
     * transaction, not in another transaction that can arrive out of order.
     */
    private static void installStartingSurfacePublishGuard(Class<?> surfaceClass, Class<?> arClass) {
        if (!NiagaraCompatPolicy.matchesTargetRuntime(Build.MODEL, Build.VERSION.SDK_INT)) return;
        try {
            Method publish = XposedHelpers.findMethodExact(surfaceClass, "applyAndPostDelay", boolean.class);
            Method getSurface = XposedHelpers.findMethodExact(surfaceClass, "getSurfaceControl");
            Field owner = XposedHelpers.findField(surfaceClass, "mActivityRecord");
            Field pkg = XposedHelpers.findField(arClass, "packageName");
            Field type = XposedHelpers.findField(surfaceClass, "mStartingsurfaceType");
            Field transaction = XposedHelpers.findField(surfaceClass, "mTransaction");
            if (publish.getReturnType() != void.class || getSurface.getReturnType() != SurfaceControl.class
                    || owner.getType() != arClass || pkg.getType() != String.class
                    || type.getType() != int.class || transaction.getType() != SurfaceControl.Transaction.class) {
                throw new IllegalStateException("OplusStartingSurface publish signature changed");
            }
            if (XposedHelpers.getStaticIntField(surfaceClass, "STARTING_SURFACE_TYPE_SNAPSHOT")
                            != StartingSurfacePolicy.SNAPSHOT
                    || XposedHelpers.getStaticIntField(surfaceClass, "STARTING_SURFACE_TYPE_BITMAP")
                            != StartingSurfacePolicy.BITMAP
                    || XposedHelpers.getStaticIntField(surfaceClass, "STARTING_SURFACE_TYPE_SOLID_COLOR")
                            != StartingSurfacePolicy.SOLID_COLOR) {
                throw new IllegalStateException("OplusStartingSurface types changed");
            }
            AtomicBoolean failed = new AtomicBoolean();
            AtomicInteger samples = new AtomicInteger();
            XposedBridge.hookMethod(publish, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (failed.get()) return;
                    try {
                        // Use the launch owner, not the temporary record selected from the snapshot.
                        Object target = owner.get(param.thisObject);
                        if (target == null) return;
                        String packageName = (String) pkg.get(target);
                        if (!NiagaraCompatPolicy.isNiagaraPackage(packageName)) return;
                        int surfaceType = type.getInt(param.thisObject);
                        SurfaceControl layer = (SurfaceControl) getSurface.invoke(param.thisObject);
                        if (!StartingSurfacePolicy.keepPlaceholderTransparent(packageName,
                                Boolean.TRUE.equals(XposedHelpers.callMethod(target, "isActivityTypeHome")),
                                Boolean.TRUE.equals(XposedHelpers.callMethod(target, "hasProcess")),
                                surfaceType, layer != null) || !layer.isValid()) return;
                        SurfaceControl.Transaction tx =
                                (SurfaceControl.Transaction) transaction.get(param.thisObject);
                        if (tx == null) return;
                        tx.setAlpha(layer, 0f); // ROM owns apply, close and the rest of the lifecycle.
                        if (samples.get() < 8 && samples.getAndIncrement() < 8) {
                            HookSettings.log(TAG + "queued alpha=0 in Niagara starting-surface transaction: "
                                    + layer + " type=" + surfaceType);
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "OplusStartingSurface publish guard", error);
                    }
                }
            });
            HookSettings.log(TAG + "installed Niagara starting-surface publish guard");
            installStartingSurfaceMoveGuard(surfaceClass, getSurface, owner, pkg, type);
        } catch (Throwable error) {
            HookSettings.log(TAG + "Niagara starting-surface publish guard unavailable; keeping prior guard");
            HookSettings.log(error);
        }
    }

    /** The ROM can restore alpha=1 while moving the same placeholder behind Home. */
    private static void installStartingSurfaceMoveGuard(Class<?> surfaceClass, Method getSurface,
                                                        Field owner, Field pkg, Field type) {
        try {
            Method move = XposedHelpers.findMethodExact(surfaceClass, "moveToBackImmediately",
                    SurfaceControl.Transaction.class, String.class);
            Field onBottom = XposedHelpers.findField(surfaceClass, "mIsOnBottom");
            if (move.getReturnType() != void.class || onBottom.getType() != boolean.class) {
                throw new IllegalStateException("OplusStartingSurface move signature changed");
            }
            AtomicBoolean failed = new AtomicBoolean();
            AtomicBoolean logged = new AtomicBoolean();
            XposedBridge.hookMethod(move, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (failed.get() || param.args[0] == null) return;
                    try {
                        Object surface = param.thisObject;
                        Object target = owner.get(surface);
                        if (target == null) return;
                        String packageName = (String) pkg.get(target);
                        if (!NiagaraCompatPolicy.isNiagaraPackage(packageName)) return;
                        SurfaceControl layer = (SurfaceControl) getSurface.invoke(surface);
                        if (!StartingSurfacePolicy.keepPlaceholderTransparent(packageName,
                                Boolean.TRUE.equals(XposedHelpers.callMethod(target, "isActivityTypeHome")),
                                Boolean.TRUE.equals(XposedHelpers.callMethod(target, "hasProcess")),
                                type.getInt(surface), layer != null) || !layer.isValid()) return;
                        param.setObjectExtra("c17MovingPlaceholder", layer);
                    } catch (Throwable error) {
                        reportFailure(failed, "OplusStartingSurface move alpha guard", error);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    SurfaceControl layer = (SurfaceControl) param.getObjectExtra("c17MovingPlaceholder");
                    if (failed.get() || param.hasThrowable() || layer == null) return;
                    try {
                        // Removal may invalidate or replace the wrapper. Only edit the layer seen on entry.
                        if (!onBottom.getBoolean(param.thisObject) || !layer.isValid()
                                || getSurface.invoke(param.thisObject) != layer) return;
                        SurfaceControl.Transaction tx = (SurfaceControl.Transaction) param.args[0];
                        if (tx == null) return;
                        tx.setAlpha(layer, 0f); // ROM still owns transaction submission and teardown.
                        if (logged.compareAndSet(false, true)) {
                            HookSettings.log(TAG + "kept Niagara starting surface transparent on move-to-back");
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "OplusStartingSurface move alpha guard", error);
                    }
                }
            });
            HookSettings.log(TAG + "installed Niagara starting-surface move alpha guard");
        } catch (Throwable error) {
            HookSettings.log(TAG + "Niagara starting-surface move alpha guard unavailable");
            HookSettings.log(error);
        }
    }

    /** Skips the cached bitmap enqueue itself, including the asynchronous and rotated paths. */
    private static void installStartingSurfaceBitmapGuard(
            ClassLoader loader, Class<?> surfaceClass, Class<?> arClass) {
        if (!NiagaraCompatPolicy.matchesTargetRuntime(Build.MODEL, Build.VERSION.SDK_INT)) return;
        try {
            Class<?> captureFile = XposedHelpers.findClass("com.android.server.wm.OplusCaptureFile", loader);
            Method plain = XposedHelpers.findMethodExact(surfaceClass, "writeSurfaceContent",
                    Rect.class, SurfaceControl.class, Bitmap.class);
            Method rotated = XposedHelpers.findMethodExact(surfaceClass, "writeSurfaceContentRotation",
                    Rect.class, SurfaceControl.class, captureFile, arClass);
            Method getSurface = XposedHelpers.findMethodExact(surfaceClass, "getSurfaceControl");
            Field owner = XposedHelpers.findField(surfaceClass, "mActivityRecord");
            Field pkg = XposedHelpers.findField(arClass, "packageName");
            Field type = XposedHelpers.findField(surfaceClass, "mStartingsurfaceType");
            if (plain.getReturnType() != void.class || rotated.getReturnType() != void.class
                    || getSurface.getReturnType() != SurfaceControl.class || owner.getType() != arClass
                    || pkg.getType() != String.class || type.getType() != int.class) {
                throw new IllegalStateException("OplusStartingSurface bitmap signature changed");
            }
            int bitmap = XposedHelpers.getStaticIntField(surfaceClass, "STARTING_SURFACE_TYPE_BITMAP");
            AtomicBoolean failed = new AtomicBoolean();
            AtomicInteger samples = new AtomicInteger();
            XC_MethodHook skipDraw = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (failed.get()) return;
                    try {
                        Object surface = param.thisObject;
                        boolean bitmapType = type.getInt(surface) == bitmap;
                        if (!bitmapType) return;
                        Object target = owner.get(surface);
                        if (target == null) return;
                        String packageName = (String) pkg.get(target);
                        if (!NiagaraCompatPolicy.isNiagaraPackage(packageName)) return;
                        Object layer = param.args[1];
                        boolean ownLayer = layer != null && layer == getSurface.invoke(surface);
                        if (!ownLayer || !StartingSurfacePolicy.skipCachedBitmapDraw(packageName,
                                Boolean.TRUE.equals(XposedHelpers.callMethod(target, "isActivityTypeHome")),
                                Boolean.TRUE.equals(XposedHelpers.callMethod(target, "hasProcess")),
                                bitmapType, ownLayer)) return;
                        // Do not skip the outer loader: it still owns bitmap recycling, callbacks,
                        // the loading flag and the rest of the starting-surface lifecycle.
                        param.setResult(null);
                        if (samples.get() < 8 && samples.getAndIncrement() < 8) {
                            HookSettings.log(TAG + "skipped cached Niagara Home bitmap: " + layer
                                    + " (" + param.method.getName() + ")");
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "OplusStartingSurface bitmap guard", error);
                    }
                }
            };
            XC_MethodHook.Unhook plainHook = XposedBridge.hookMethod(plain, skipDraw);
            try {
                XposedBridge.hookMethod(rotated, skipDraw);
            } catch (Throwable error) {
                plainHook.unhook();
                throw error;
            }
            HookSettings.log(TAG + "installed Niagara starting-surface bitmap guard");
        } catch (Throwable error) {
            HookSettings.log(TAG + "Niagara starting-surface bitmap guard unavailable; keeping prior guards");
            HookSettings.log(error);
        }
    }

    /** Applies alpha without taking ownership of the layer; only the transaction is ours. */
    private static void hideSurfaceControl(
            SurfaceControl layer, AtomicBoolean appliedLogged, AtomicBoolean errorLogged) {
        try {
            if (!layer.isValid()) return;
            try (SurfaceControl.Transaction transaction = new SurfaceControl.Transaction()) {
                transaction.setAlpha(layer, 0f);
                transaction.apply();
            }
            if (appliedLogged.compareAndSet(false, true)) {
                HookSettings.log(TAG + "applied alpha=0 to OplusStartingSurface for third-party Home");
            }
        } catch (Throwable error) {
            // The layer can be released after isValid(). Treat failures as best-effort and keep retries.
            if (errorLogged.compareAndSet(false, true)) {
                HookSettings.log(TAG + "OplusStartingSurface alpha transaction failed");
                HookSettings.log(error);
            }
        }
    }

    /** The Home ActivityRecord behind an {@code OplusStartingSurface}, when it is a warm third party Home. */
    private static Object homeRecordOfSurface(Object surface, Class<?> arClass) {
        for (String field : new String[] {"mActivityRecord", "mActivityRecordTemp"}) {
            try {
                Object ar = XposedHelpers.getObjectField(surface, field);
                if (ar != null && isWarmThirdPartyHome(ar, arClass)) return ar;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** True when the Intent belongs to a third-party (non stock) Home package. */
    private static boolean isThirdPartyHomeIntent(android.content.Intent intent) {
        if (intent.getComponent() == null) return false;
        String pkg = intent.getComponent().getPackageName();
        return pkg != null && !DefaultHomePolicy.isStock(pkg);
    }

    /**
     * Returns the ActivityRecord in {@code args} when it is a third-party Home whose process is
     * already running, i.e. a Home that is being re-shown and needs no starting window.
     */
    private static Object findWarmThirdPartyHome(Object[] args, Class<?> arClass) {
        if (args == null) return null;
        for (Object arg : args) {
            if (arg == null || !arClass.isInstance(arg)) continue;
            if (isWarmThirdPartyHome(arg, arClass)) return arg;
        }
        return null;
    }

    /** True when {@code arg} is a third-party Home activity whose process is already running. */
    private static boolean isWarmThirdPartyHome(Object ar, Class<?> arClass) {
        if (ar == null || (arClass != null && !arClass.isInstance(ar))) return false;
        try {
            if (!Boolean.TRUE.equals(XposedHelpers.callMethod(ar, "isActivityTypeHome"))) return false;
            Object pkg = XposedHelpers.getObjectField(ar, "packageName");
            if (!(pkg instanceof String) || DefaultHomePolicy.isStock((String) pkg)) return false;
            return Boolean.TRUE.equals(XposedHelpers.callMethod(ar, "hasProcess"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Hook G: keep the wallpaper visible while a third-party Home is the wallpaper target.
     *
     * A translucent third-party Home (Niagara paints over the wallpaper) draws its background from
     * the wallpaper layer. The fallback swipe handler returns Home with {@code startActivity(HOME
     * intent)}, so WindowManager treats it as a brand new app launch: it hides the wallpaper
     * ({@code WallpaperWindowToken.clientVisible=false}) while waiting for the Home window's first
     * frame and only restores it when the window reports drawn. Niagara is already drawn and never
     * re-reports, so the desktop shows a pure black background for 0.3-4.7 s (measured on PJZ110).
     * Stock Launcher draws its own opaque background, which is why it never shows this.
     */
    private static void installWallpaperVisibilityHook(ClassLoader loader) {
        try {
            Class<?> controllerClass = XposedHelpers.findClass(
                    "com.android.server.wm.WallpaperController", loader);
            Class<?> windowStateClass = XposedHelpers.findClass("com.android.server.wm.WindowState", loader);
            Class<?> arClass = XposedHelpers.findClass("com.android.server.wm.ActivityRecord", loader);

            AtomicBoolean logged = new AtomicBoolean();
            AtomicBoolean failed = new AtomicBoolean();

            XC_MethodHook keepVisible = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (failed.get()) return;
                    try {
                        Object target = findWallpaperHomeTarget(param.thisObject, windowStateClass, arClass);
                        if (target == null) return;
                        param.setResult(null);
                        if (logged.compareAndSet(false, true)) {
                            HookSettings.log(TAG + "kept wallpaper visible for third-party Home target");
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "WallpaperController.hideWallpapers", error);
                    }
                }
            };
            int installed = XposedBridge.hookAllMethods(
                    controllerClass, "hideWallpapers", keepVisible).size();

            // The real hide path on ColorOS 17 is WindowToken.setClientVisible(false) driven by
            // WallpaperWindowToken.commitVisibility; hideWallpapers() alone is not enough (verified:
            // wallpaper still went clientVisible=false while a warm third-party Home was the target).
            Class<?> tokenClass = XposedHelpers.findClass("com.android.server.wm.WindowToken", loader);
            Class<?> wallpaperTokenClass = XposedHelpers.findClass(
                    "com.android.server.wm.WallpaperWindowToken", loader);
            XC_MethodHook blockHide = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (failed.get()) return;
                    try {
                        if (param.args.length != 1 || Boolean.TRUE.equals(param.args[0])) return;
                        if (!wallpaperTokenClass.isInstance(param.thisObject)) return;
                        if (!hasWarmThirdPartyHomeTarget(param.thisObject, arClass)) return;
                        param.args[0] = Boolean.TRUE;
                        if (logged.compareAndSet(false, true)) {
                            HookSettings.log(TAG + "kept wallpaper visible for third-party Home target");
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "WindowToken.setClientVisible", error);
                    }
                }
            };
            installed += XposedBridge.hookAllMethods(tokenClass, "setClientVisible", blockHide).size();

            HookSettings.log(TAG + "installed wallpaper visibility guard (" + installed + " entry points)");
        } catch (Throwable error) {
            HookSettings.log(TAG + "failed to install wallpaper visibility guard");
            HookSettings.log(error);
        }
    }

    /**
     * True when the wallpaper target on this token's display is a warm third-party Home. Walks
     * WindowToken -> DisplayContent -> mWallpaperController -> getWallpaperTarget().
     */
    private static boolean hasWarmThirdPartyHomeTarget(Object token, Class<?> arClass) {
        try {
            Object dc = XposedHelpers.callMethod(token, "getDisplayContent");
            if (dc == null) return false;
            Object controller = XposedHelpers.getObjectField(dc, "mWallpaperController");
            if (controller == null) return false;
            return findWallpaperHomeTarget(controller, null, arClass) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Returns the current wallpaper target when it belongs to a warm third-party Home, else null.
     * {@code getWallpaperTarget()} already resolves through the controller's find results.
     */
    private static Object findWallpaperHomeTarget(
            Object controller, Class<?> windowStateClass, Class<?> arClass) {
        Object target;
        try {
            target = XposedHelpers.callMethod(controller, "getWallpaperTarget");
        } catch (Throwable ignored) {
            return null;
        }
        if (target == null) return null;
        if (windowStateClass != null && !windowStateClass.isInstance(target)) return null;
        Object ar;
        try {
            ar = XposedHelpers.callMethod(target, "getActivityRecord");
        } catch (Throwable ignored) {
            return null;
        }
        return isWarmThirdPartyHome(ar, arClass) ? target : null;
    }

    private static void reportFailure(AtomicBoolean failed, String feature, Throwable error) {
        if (failed.compareAndSet(false, true)) {
            HookSettings.log(TAG + feature + " failed; disabling hook");
            HookSettings.log(error);
        }
    }
}
