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
            XC_MethodHook hideLayer = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failed.get() || param.getResult() == null) return;
                    try {
                        if (homeRecordOfSurface(param.thisObject, arClass) == null) return;
                        Object surfaceControl = param.getResult();
                        hideSurfaceControl(surfaceControl);
                        for (long delay : new long[] {60L, 150L, 320L, 640L}) {
                            mainHandler.postDelayed(() -> hideSurfaceControl(surfaceControl), delay);
                        }
                        if (logged.compareAndSet(false, true)) {
                            HookSettings.log(TAG + "kept OplusStartingSurface transparent for third-party Home");
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "OplusStartingSurface hide", error);
                    }
                }
            };
            int neutralized = XposedBridge.hookAllMethods(
                    surfaceClass, "createSurfaceControl", hideLayer).size();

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

    /** Sets a starting-surface layer to alpha 0 through a fresh SurfaceControl transaction. */
    private static void hideSurfaceControl(Object surfaceControl) {
        try {
            Class<?> controlClass = Class.forName("android.view.SurfaceControl");
            Class<?> txnClass = Class.forName("android.view.SurfaceControl$Transaction");
            java.lang.reflect.Constructor<?> ctor = txnClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object transaction = ctor.newInstance();
            java.lang.reflect.Method setAlpha = txnClass.getDeclaredMethod("setAlpha", controlClass, float.class);
            setAlpha.setAccessible(true);
            setAlpha.invoke(transaction, surfaceControl, 0f);
            java.lang.reflect.Method apply = txnClass.getDeclaredMethod("apply");
            apply.setAccessible(true);
            apply.invoke(transaction);
        } catch (Throwable ignored) {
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
