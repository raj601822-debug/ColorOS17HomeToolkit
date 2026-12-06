package io.github.c17hometoolkit;

import android.animation.Animator;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.Application;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.graphics.PointF;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.Interpolator;

import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * ColorOS 17 (OplusLauncher 17.5.5 / versionCode 170050005) third-party launcher fix:
 * 1) Inject & bind OEM MultiTriggerPanelView in RecentsActivity for floating-window / split-screen gestures.
 * 2) Restore fallback-home surface visibility (setShow) in FallbackSwipeHandler.setHomeScaleAndAlpha.
 * 3) Defensively exclude HOME target from closing-app RectTransformHelper animation.
 * 4) Preserve FallbackSwipeHandler across RecentsActivity configuration recreation.
 * 5) Fix three-button Home-to-Home simulated exit animation (+ optional skip button animation).
 * 6) Optional skip gesture Home completion animation (strictly guarded against active trigger-panel selection).
 */
public final class ColorOS17HomeToolkitHook implements IXposedHookLoadPackage {
    private static final String TAG = "C17HomeToolkit: ";
    /** Bumped whenever the hook set changes; appears in every install log line. */
    private static final String API_TAG = "v1.6 ";
    /** Stock OplusLauncher package names across ColorOS builds. */
    private static final String[] TARGET_PACKAGES = {DefaultHomePolicy.STOCK, DefaultHomePolicy.STOCK_ALT};
    private static final long EXPECTED_VERSION_CODE = 170050005L;
    private static final String PANEL_TAG = "c17_injected_multi_trigger_panel";
    /** Launcher package of the process being hooked; a single desktop process at a time. */
    private static volatile String activePackage = TARGET_PACKAGES[0];
    /** versionCode of the hooked launcher, used to pick the obfuscation symbol table. */
    private static volatile long activeVersionCode = LauncherSymbols.V17_5_5;

    static boolean isTargetPackage(String name) {
        for (String target : TARGET_PACKAGES) {
            if (target.equals(name)) return true;
        }
        return false;
    }

    /** First stock launcher package actually installed on this device, or null. */
    static String resolveInstalledStockPackage(Context context) {
        for (String target : TARGET_PACKAGES) {
            try {
                context.getPackageManager().getPackageInfo(target, 0);
                return target;
            } catch (Throwable ignored) {
                // Not this build's launcher package; try the next one.
            }
        }
        return null;
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam pkg) {
        if ("android".equals(pkg.packageName)) {
            SystemServerHook.install(pkg.classLoader);
            return;
        }
        if (!isTargetPackage(pkg.packageName) || !pkg.packageName.equals(pkg.processName)) {
            return;
        }
        activePackage = pkg.packageName;
        AtomicBoolean initialized = new AtomicBoolean();
        XposedHelpers.findAndHookMethod(Application.class, "attach", Context.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!initialized.compareAndSet(false, true)) return;
                Application app = (Application) param.thisObject;
                HookSettings.initialize(app);
                if (!verifyLauncherVersion(app)) {
                    return;
                }
                ClassLoader loader = pkg.classLoader;
                RecentsStackHook.install(app, loader);
                RecentsLayoutPresetHook.install(app, loader);
                PanoramaHomeHook.install(loader);
                RecentsHomeCardHook.install(app, loader);
                RecentsThumbnailHook.install(app, loader);
                RecentsTaskScaleHook.install(app, loader);
                installLandscapeFixHook(loader);
                installTriggerPanelHook(loader, LauncherSymbols.forVersion(activeVersionCode));
                installSurfaceHook(loader);
                installHomeTargetHook(loader);
                installConfigurationHook(loader);
                installHomeKeyHook(loader);
                installGestureAnimationHook(loader);
            }
        });
    }

    /**
     * Reports the launcher build. An unknown version no longer disables every hook: each hook validates
     * its own structure (field/method types) and disables only itself when the API moved, so a minor
     * OplusLauncher update keeps the patches whose symbols did not change.
     */
    static boolean verifyLauncherVersion(Context app) {
        String pkg = resolveInstalledStockPackage(app);
        if (pkg == null) pkg = activePackage;
        try {
            PackageInfo pi = app.getPackageManager().getPackageInfo(pkg, 0);
            long code = pi.getLongVersionCode();
            boolean known = code == EXPECTED_VERSION_CODE;
            activeVersionCode = code;
            HookSettings.log(TAG + "loaded in " + pkg + " versionName=" + pi.versionName
                    + " versionCode=" + code
                    + (known ? " (verified build)" : " (unverified build: hooks install defensively)"));
            return true;
        } catch (Throwable error) {
            HookSettings.log(TAG + "failed to read launcher PackageInfo; skipping hooks");
            HookSettings.log(error);
            return false;
        }
    }

    /**
     * Hook 1: ColorOS 17 R8-obfuscated onActivityInit Predicate (g0.test, case 0).
     * In stock ColorOS 17, MultiTriggerPanelView is only inflated in Launcher (oplus_overview_panel.xml),
     * omitted from oplus_fallback_recents_activity.xml, and only bound inside `if (k instanceof Launcher)`.
     * We inflate OEM rapid_multi_trigger_panel_stub into RecentsActivity's RecentsDragLayer right before
     * FallbackRecentsView and bind c.a2 (triggerPanel), c.X1 (isSplitAndFloatTriggerPanel),
     * panel.setSwipeUpHandler(c), and io7.setSwipeUpHandler(WeakReference(c)).
     */
    private static void installTriggerPanelHook(ClassLoader loader, LauncherSymbols symbols) {
        try {
            if (!symbols.isComplete()) throw new IllegalStateException("launcher symbol table incomplete");
            Class<?> g0Class = XposedHelpers.findClass(symbols.predicateClass, loader);
            Class<?> swipeBase = XposedHelpers.findClass(symbols.swipeHandlerClass, loader);
            Class<?> absSwipe = swipeBase.getSuperclass();
            Class<?> recentsActivityClass = XposedHelpers.findClass("com.android.quickstep.RecentsActivity", loader);
            Class<?> multiTriggerClass = XposedHelpers.findClass(
                    "com.oplus.quickstep.rapidreaction.widget.MultiTriggerPanelView", loader);
            Class<?> triggerBaseClass = multiTriggerClass.getSuperclass(); // t97
            Class<?> fallbackRecentsViewClass = XposedHelpers.findClass(
                    "com.android.quickstep.fallback.FallbackRecentsView", loader);
            Class<?> io7Class = fallbackRecentsViewClass.getSuperclass(); // io7
            Class<?> insetLpClass = XposedHelpers.findClass(
                    "com.android.launcher3.InsettableFrameLayout$LayoutParams", loader);

            // R8 renaming is positional: an unknown launcher build can keep our expected shape while the
            // tokens now point at different classes. Compare the table's parent tokens with reality.
            if (!symbols.swipeBaseClass.equals(absSwipe.getName())) {
                throw new IllegalStateException("swipe base mismatch: table=" + symbols.swipeBaseClass
                        + " actual=" + absSwipe.getName());
            }
            if (!symbols.recentsViewBaseClass.equals(io7Class.getName())) {
                throw new IllegalStateException("recents view base mismatch: table=" + symbols.recentsViewBaseClass
                        + " actual=" + io7Class.getName());
            }

            Field g0CaseField = XposedHelpers.findField(g0Class, symbols.predicateCaseField);
            Field g0TargetField = XposedHelpers.findField(g0Class, symbols.predicateTargetField);
            Field activityInterfaceField = XposedHelpers.findField(absSwipe, symbols.swipeActivityInterfaceField);
            Field mActivityField = XposedHelpers.findField(absSwipe, symbols.swipeActivityField);
            Field triggerPanelField = XposedHelpers.findField(swipeBase, symbols.triggerPanelField);
            Field isMultiPanelField = XposedHelpers.findField(swipeBase, symbols.multiPanelFlagField);
            if (g0CaseField.getType() != int.class
                    || triggerPanelField.getType() != triggerBaseClass
                    || isMultiPanelField.getType() != boolean.class) {
                throw new IllegalStateException("trigger panel field types mismatch");
            }
            // Instance fields, never static: a static hit means the token now names something else.
            if (Modifier.isStatic(triggerPanelField.getModifiers())
                    || Modifier.isStatic(isMultiPanelField.getModifiers())
                    || Modifier.isStatic(g0CaseField.getModifiers())
                    || Modifier.isStatic(mActivityField.getModifiers())) {
                throw new IllegalStateException("trigger panel fields are unexpectedly static");
            }

            Method getCreatedActivity = XposedHelpers.findMethodExact(activityInterfaceField.getType(), "k");
            Method getDragLayer = XposedHelpers.findMethodExact(recentsActivityClass, "getDragLayer");
            Method getOverviewPanel = XposedHelpers.findMethodExact(recentsActivityClass, "getOverviewPanel");
            Method panelSetHandler = XposedHelpers.findMethodExact(triggerBaseClass, "setSwipeUpHandler", swipeBase);
            Method recentsSetHandler = XposedHelpers.findMethodExact(io7Class, "setSwipeUpHandler", WeakReference.class);
            Constructor<?> insetLpCtor = insetLpClass.getConstructor(int.class, int.class);
            Field ignoreInsetsField = XposedHelpers.findField(insetLpClass, "ignoreInsets");

            AtomicBoolean loggedInject = new AtomicBoolean();
            AtomicBoolean loggedBind = new AtomicBoolean();
            AtomicBoolean failed = new AtomicBoolean();

            Runnable[] noop = null; // unused
            XposedHelpers.findAndHookMethod(g0Class, "test", Object.class, new XC_MethodHook() {
                private void bindIfFallback(Object g0Obj, boolean fromAfter) {
                    if (failed.get()) return;
                    try {
                        if (g0CaseField.getInt(g0Obj) != 0) return;
                        Object handler = g0TargetField.get(g0Obj);
                        if (!swipeBase.isInstance(handler)) return;

                        Object activityObj = fromAfter ? mActivityField.get(handler) : null;
                        if (activityObj == null) {
                            Object iface = activityInterfaceField.get(handler);
                            if (iface != null) {
                                activityObj = getCreatedActivity.invoke(iface);
                            }
                        }
                        if (!recentsActivityClass.isInstance(activityObj)) return;
                        Activity activity = (Activity) activityObj;

                        if (!HookSettings.enableTriggerPanel()) {
                            return;
                        }
                        if (triggerPanelField.get(handler) != null) {
                            return;
                        }
                        if (Looper.myLooper() != Looper.getMainLooper()) {
                            return;
                        }

                        View dragLayerView = (View) getDragLayer.invoke(activity);
                        View overviewPanel = (View) getOverviewPanel.invoke(activity);
                        if (!(dragLayerView instanceof ViewGroup)) return;
                        ViewGroup dragLayer = (ViewGroup) dragLayerView;

                        if (overviewPanel != null && io7Class.isInstance(overviewPanel)) {
                            recentsSetHandler.invoke(overviewPanel, new WeakReference<>(handler));
                        }

                        View panel = dragLayer.findViewWithTag(PANEL_TAG);
                        if (panel == null || !multiTriggerClass.isInstance(panel)) {
                            int layoutId = activity.getResources().getIdentifier(
                                    "rapid_multi_trigger_panel_stub", "layout", activePackage);
                            if (layoutId != 0) {
                                panel = LayoutInflater.from(activity).inflate(layoutId, dragLayer, false);
                            } else {
                                panel = (View) multiTriggerClass.getConstructor(Context.class).newInstance(activity);
                            }
                            if (!multiTriggerClass.isInstance(panel)) {
                                HookSettings.log(TAG + "inflated panel is not MultiTriggerPanelView: " + panel);
                                return;
                            }
                            ViewGroup.LayoutParams lp = (ViewGroup.LayoutParams) insetLpCtor.newInstance(
                                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                            ignoreInsetsField.setBoolean(lp, true);
                            panel.setTag(PANEL_TAG);
                            panel.setVisibility(View.INVISIBLE);
                            panel.setAlpha(0.0f);
                            int insertIndex = overviewPanel != null ? dragLayer.indexOfChild(overviewPanel) : -1;
                            if (insertIndex < 0) insertIndex = 0;
                            dragLayer.addView(panel, insertIndex, lp);
                            if (loggedInject.compareAndSet(false, true)) {
                                HookSettings.log(TAG + "injected OEM MultiTriggerPanelView into RecentsDragLayer at index="
                                        + insertIndex + " (layoutId=0x" + Integer.toHexString(layoutId) + ")");
                            }
                        }

                        triggerPanelField.set(handler, panel);
                        isMultiPanelField.setBoolean(handler, true);
                        panelSetHandler.invoke(panel, handler);
                        if (loggedBind.compareAndSet(false, true)) {
                            HookSettings.log(TAG + "bound MultiTriggerPanelView to FallbackSwipeHandler ("
                                    + (fromAfter ? "after" : "before") + ")");
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "trigger panel", error);
                    }
                }

                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    bindIfFallback(param.thisObject, false);
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    bindIfFallback(param.thisObject, true);
                }
            });
            HookSettings.log(TAG + API_TAG + "installed trigger panel hook (g0.test -> MultiTriggerPanelView)");
        } catch (Throwable error) {
            HookSettings.log(TAG + "unsupported trigger panel API; no trigger panel hook installed");
            HookSettings.log(error);
        }
    }

    /**
     * Hook 2: FallbackSwipeHandler (io3) setHomeScaleAndAlpha (K2) -> SurfaceProperties (wka) setShow (m).
     *
     * Showing the fallback home surface on every frame exposes the transparent third-party Home
     * window while ColorOS still keeps the wallpaper layer off-screen (its recents transition hides
     * WallpaperWindowToken and only re-enables it when the Home activity becomes visible to WMS).
     * With DEFER_HOME_SURFACE the extra show is limited to the settled state (alpha/scale == 1) and
     * re-issued once when the gesture finishes, so the surface is never left hidden.
     */
    private static void installSurfaceHook(ClassLoader loader) {
        try {
            Class<?> fallback = XposedHelpers.findClass("io3", loader);
            Class<?> swipeBase = XposedHelpers.findClass("com.oplus.quickstep.gesture.c", loader);
            if (fallback.getSuperclass() != swipeBase) {
                throw new IllegalStateException("io3 superclass mismatch");
            }
            Class<?> properties = XposedHelpers.findClass("wka", loader);
            Class<?> target = XposedHelpers.findClass("w99", loader);
            Method show = XposedHelpers.findMethodExact(properties, "m");
            Method transform = XposedHelpers.findMethodExact(
                    fallback, "K2", properties, target, float.class, float.class);
            Method endRunningAnim = XposedHelpers.findMethodExact(swipeBase, "u", boolean.class);
            Method finishToHome = XposedHelpers.findMethodExact(swipeBase, "v");

            Handler mainHandler = new Handler(Looper.getMainLooper());
            WeakHashMap<Object, Object> lastProperties = new WeakHashMap<>();
            WeakHashMap<Object, Runnable> pendingShow = new WeakHashMap<>();
            AtomicBoolean reported = new AtomicBoolean();
            AtomicBoolean failed = new AtomicBoolean();

            XposedBridge.hookMethod(transform, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable() || failed.get()) return;
                    try {
                        Object props = param.args[0];
                        if (!HookSettings.deferHomeSurface()) {
                            show.invoke(props);
                            return;
                        }
                        float scale = (Float) param.args[2];
                        float alpha = (Float) param.args[3];
                        synchronized (lastProperties) {
                            lastProperties.put(param.thisObject, props);
                        }
                        if (alpha >= 0.999f && scale >= 0.999f) {
                            show.invoke(props);
                            return;
                        }
                        // Still mid-gesture: keep the home leash hidden and arm a fallback so a
                        // missed completion callback can never leave the home surface invisible.
                        Object handler = param.thisObject;
                        synchronized (pendingShow) {
                            if (pendingShow.containsKey(handler)) return;
                            Runnable fallbackShow = () -> {
                                Object pending;
                                synchronized (pendingShow) {
                                    pendingShow.remove(handler);
                                }
                                synchronized (lastProperties) {
                                    pending = lastProperties.get(handler);
                                }
                                if (pending == null) return;
                                try {
                                    show.invoke(pending);
                                } catch (Throwable ignored) {
                                }
                            };
                            pendingShow.put(handler, fallbackShow);
                            mainHandler.postDelayed(fallbackShow, 900L);
                        }
                        if (reported.compareAndSet(false, true)) {
                            HookSettings.log(TAG + "deferring fallback home surface until gesture settles");
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "surface", error);
                    }
                }
            });

            XC_MethodHook finishShow = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failed.get() || !HookSettings.deferHomeSurface()) return;
                    Object handler = param.thisObject;
                    Object props;
                    synchronized (lastProperties) {
                        props = lastProperties.get(handler);
                    }
                    if (props == null) return;
                    Runnable pending;
                    synchronized (pendingShow) {
                        pending = pendingShow.remove(handler);
                    }
                    if (pending != null) mainHandler.removeCallbacks(pending);
                    mainHandler.post(() -> {
                        try {
                            show.invoke(props);
                        } catch (Throwable error) {
                            reportFailure(failed, "surface", error);
                        }
                    });
                }
            };
            XposedBridge.hookMethod(endRunningAnim, finishShow);
            XposedBridge.hookMethod(finishToHome, finishShow);

            HookSettings.log(TAG + API_TAG + "installed surface hook (io3.K2 -> wka.m, defer="
                    + HookSettings.deferHomeSurface() + ")");
        } catch (Throwable error) {
            HookSettings.log(TAG + "unsupported surface API; no surface hook installed");
            HookSettings.log(error);
        }
    }

    /**
     * Hook 3: Defensive exclusion of HOME target from RectTransformHelper (i69) isAppTarget (h).
     */
    private static void installHomeTargetHook(ClassLoader loader) {
        try {
            Class<?> helper = XposedHelpers.findClass("i69", loader);
            Class<?> target = XposedHelpers.findClass("w99", loader);
            Class<?> observer = XposedHelpers.findClass("l28", loader);
            Method isOtherDesk = XposedHelpers.findMethodExact(observer, "b");
            Field animType = XposedHelpers.findField(helper, "e");
            Field activityType = XposedHelpers.findField(target, "s");
            if (activityType.getType() != int.class) {
                throw new IllegalStateException("w99.s type mismatch");
            }
            AtomicBoolean reported = new AtomicBoolean();
            AtomicBoolean failed = new AtomicBoolean();
            XposedHelpers.findAndHookMethod(helper, "h", int.class, target, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failed.get() || param.hasThrowable() || !Boolean.TRUE.equals(param.getResult())) return;
                    try {
                        if (activityType.getInt(param.args[1]) == 2
                                && "SWIPE_TO_HOME".equals(String.valueOf(animType.get(param.thisObject)))
                                && Boolean.TRUE.equals(isOtherDesk.invoke(null))) {
                            param.setResult(false);
                            if (reported.compareAndSet(false, true)) {
                                HookSettings.log(TAG + "excluded underlying Home from closing-app animation");
                            }
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "home target", error);
                    }
                }
            });
            HookSettings.log(TAG + API_TAG + "installed home target hook (i69.h)");
        } catch (Throwable error) {
            HookSettings.log(TAG + "unsupported home target API; no home target hook installed");
            HookSettings.log(error);
        }
    }

    /**
     * Hook 4: Preserve FallbackSwipeHandler across RecentsActivity configuration recreation.
     */
    private static void installConfigurationHook(ClassLoader loader) {
        try {
            Class<?> lifecycle = XposedHelpers.findClass("com.android.quickstep.AbsSwipeUpHandler$1", loader);
            Class<?> swipeBase = XposedHelpers.findClass("com.oplus.quickstep.gesture.c", loader);
            Class<?> absSwipe = swipeBase.getSuperclass(); // i3
            Class<?> fallback = XposedHelpers.findClass("io3", loader);
            Class<?> states = XposedHelpers.findClass("wo6", loader);

            Field owner = XposedHelpers.findField(lifecycle, "c"); // this$0
            Field activityField = XposedHelpers.findField(absSwipe, "X"); // mActivity
            Field recentsField = XposedHelpers.findField(absSwipe, "Y"); // mRecentsView
            Field stateField = XposedHelpers.findField(absSwipe, "b0"); // mStateCallback
            Field controllerField = XposedHelpers.findField(absSwipe, "V"); // mRecentsAnimationController
            Field initField = XposedHelpers.findField(absSwipe, "E"); // mActivityInitListener (e9)
            Field registered = XposedHelpers.findField(initField.getType(), "mIsRegistered");
            Field triggerPanelField = XposedHelpers.findField(swipeBase, "a2"); // t97
            Field uiStatesField = XposedHelpers.findField(absSwipe, "r1"); // LAUNCHER_UI_STATES
            Field invalidatedField = XposedHelpers.findField(absSwipe, "c1"); // STATE_HANDLER_INVALIDATED
            Field rawStateField = XposedHelpers.findField(states, "e"); // mState
            Method setState = XposedHelpers.findMethodExact(states, "i", int.class); // setStateOnUiThread
            Method resetListeners = XposedHelpers.findMethodExact(absSwipe, "f0"); // resetLauncherListeners
            Method initStates = XposedHelpers.findMethodExact(absSwipe, "K"); // initStateCallbacks

            AtomicBoolean reported = new AtomicBoolean();
            AtomicBoolean failed = new AtomicBoolean();
            XposedHelpers.findAndHookMethod(lifecycle, "onActivityDestroyed", Activity.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (failed.get()) return;
                    Object handler = null, oldState = null, oldRecents = null, oldPanel = null;
                    Activity activity = (Activity) param.args[0];
                    boolean detached = false;
                    try {
                        if (!activity.isChangingConfigurations()) return;
                        handler = owner.get(param.thisObject);
                        if (!fallback.isInstance(handler) || activityField.get(handler) != activity
                                || controllerField.get(handler) != null) return;
                        Object init = initField.get(handler);
                        if (init == null || !registered.getBoolean(init)) return;
                        oldState = stateField.get(handler);
                        int state = rawStateField.getInt(oldState);
                        int uiStates = uiStatesField.getInt(null);
                        int invalidated = invalidatedField.getInt(null);
                        if ((state & invalidated) != 0) return;

                        oldRecents = recentsField.get(handler);
                        oldPanel = triggerPanelField.get(handler);
                        resetListeners.invoke(handler);
                        detached = true;
                        activityField.set(handler, null);
                        recentsField.set(handler, null);
                        triggerPanelField.set(handler, null);
                        initStates.invoke(handler);
                        setState.invoke(stateField.get(handler), state & ~uiStates);
                        activity.unregisterActivityLifecycleCallbacks(
                                (Application.ActivityLifecycleCallbacks) param.thisObject);
                        param.setResult(null);
                        if (reported.compareAndSet(false, true)) {
                            HookSettings.log(TAG + "preserved fallback gesture across configuration recreation");
                        }
                    } catch (Throwable error) {
                        if (detached && handler != null) {
                            try {
                                activityField.set(handler, activity);
                                recentsField.set(handler, oldRecents);
                                stateField.set(handler, oldState);
                                triggerPanelField.set(handler, oldPanel);
                            } catch (Throwable ignored) {
                            }
                        }
                        reportFailure(failed, "configuration", error);
                    }
                }
            });
            HookSettings.log(TAG + API_TAG + "installed configuration hook (AbsSwipeUpHandler$1.onActivityDestroyed)");
        } catch (Throwable error) {
            HookSettings.log(TAG + "unsupported configuration API; no configuration hook installed");
            HookSettings.log(error);
        }
    }

    /**
     * Hook 5: OplusBaseTouchInteractionService (q97) simulateUpSlide (H).
     */
    private static void installHomeKeyHook(ClassLoader loader) {
        try {
            Class<?> tisClass = XposedHelpers.findClass("com.android.quickstep.TouchInteractionService", loader);
            Class<?> service = tisClass.getSuperclass(); // q97
            Class<?> observerClass = XposedHelpers.findClass("l28", loader);
            Class<?> deviceClass = XposedHelpers.findClass("b09", loader);
            Class<?> animMgrClass = XposedHelpers.findClass("gra", loader);
            Class<?> amwClass = XposedHelpers.findClass("f9", loader);

            Field observerField = XposedHelpers.findField(service, "w"); // l28
            Field sameField = XposedHelpers.findField(observerClass, "o"); // mIsHomeAndOverviewSame
            Field homeIntentField = XposedHelpers.findField(observerClass, "g"); // mHomeIntent
            Method getDeviceState = XposedHelpers.findMethodExact(service, "g"); // -> b09
            Method isButtonNavMode = XposedHelpers.findMethodExact(deviceClass, "f"); // -> boolean
            Method getTaskAnimMgr = XposedHelpers.findMethodExact(service, "l"); // -> gra
            Method isRecentsRunning = XposedHelpers.findMethodExact(animMgrClass, "s"); // -> boolean
            Field amwInstanceField = XposedHelpers.findField(amwClass, "c"); // static f9
            Method getRunningTask = XposedHelpers.findMethodExact(amwClass, "l", boolean.class);

            AtomicBoolean reported = new AtomicBoolean();
            AtomicBoolean failed = new AtomicBoolean();
            XposedHelpers.findAndHookMethod(service, "H", boolean.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!Boolean.TRUE.equals(param.args[0])) return;
                    try {
                        Context context = (Context) param.thisObject;
                        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
                        if (keyguard == null || keyguard.isKeyguardLocked()) return;
                        Object observer = observerField.get(param.thisObject);
                        if (observer == null) return;
                        if (sameField.getBoolean(observer)) return;
                        Object device = getDeviceState.invoke(param.thisObject);
                        if (device == null || !Boolean.TRUE.equals(isButtonNavMode.invoke(device))) return;
                        Object animMgr = getTaskAnimMgr.invoke(param.thisObject);
                        if (animMgr != null && Boolean.TRUE.equals(isRecentsRunning.invoke(animMgr))) return;

                        Intent home = (Intent) homeIntentField.get(observer);
                        if (home == null) return;
                        ComponentName component = home.getComponent();
                        if (component == null || DefaultHomePolicy.isStock(component.getPackageName())) return;

                        Object amw = amwInstanceField.get(null);
                        ActivityManager.RunningTaskInfo task = amw != null
                                ? (ActivityManager.RunningTaskInfo) getRunningTask.invoke(amw, false)
                                : null;
                        boolean skipAnimation = HookSettings.skipButtons();
                        if (!skipAnimation && (task == null || !component.equals(task.topActivity))) return;

                        Intent intent = new Intent(home);
                        if (skipAnimation) {
                            intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
                            context.startActivity(intent,
                                    ActivityOptions.makeCustomAnimation(context, 0, 0).toBundle());
                        } else {
                            context.startActivity(intent);
                        }
                        param.setResult(null);
                        if (reported.compareAndSet(false, true)) {
                            HookSettings.log(TAG + "dispatched Home without simulated exit animation");
                        }
                    } catch (Throwable error) {
                        if (failed.compareAndSet(false, true)) {
                            HookSettings.log(TAG + "home key check failed; using OEM behavior");
                            HookSettings.log(error);
                        }
                    }
                }
            });
            HookSettings.log(TAG + API_TAG + "installed home key hook (q97.H)");
        } catch (Throwable error) {
            HookSettings.log(TAG + "unsupported home key API; no home key hook installed");
            HookSettings.log(error);
        }
    }

    /**
     * Hook 6: Optional skip gesture Home completion animation.
     * Strictly guarded so active trigger-panel selections (floating window / split screen / capsule)
     * are NEVER skipped.
     */
    private static void installGestureAnimationHook(ClassLoader loader) {
        try {
            Class<?> swipeBase = XposedHelpers.findClass("com.oplus.quickstep.gesture.c", loader);
            Class<?> absSwipe = swipeBase.getSuperclass(); // i3
            Class<?> logicBase = absSwipe.getSuperclass(); // nna
            Class<?> fallback = XposedHelpers.findClass("io3", loader);
            Class<?> factory = XposedHelpers.findClass("fo3", loader);
            Class<?> animatedFloat = XposedHelpers.findClass("gh", loader);
            Class<?> deviceClass = XposedHelpers.findClass("b09", loader);
            Class<?> rotHelperClass = XposedHelpers.findClass("pi9", loader);
            Class<?> targetClass = XposedHelpers.findClass("w99", loader);
            Class<?> targetArrayClass = Array.newInstance(targetClass, 0).getClass();
            Class<?> k49Class = XposedHelpers.findClass("k49", loader);
            Class<?> endTarget = XposedHelpers.findClass(
                    "com.android.quickstep.GestureState$GestureEndTarget", loader);

            Method animate = XposedHelpers.findMethodExact(
                    swipeBase, "D0",
                    float.class, float.class, long.class, Interpolator.class,
                    endTarget, PointF.class, boolean.class, boolean.class);
            Method finish = XposedHelpers.findMethodExact(swipeBase, "u", boolean.class); // endRunningWindowAnim
            Method handleTaskAppeared = XposedHelpers.findMethodExact(fallback, "y1", targetArrayClass);
            Field deviceField = XposedHelpers.findField(logicBase, "s"); // b09
            Method isFullyGestural = XposedHelpers.findMethodExact(deviceClass, "g"); // isFullyGesturalNavMode
            Field rotHelperField = XposedHelpers.findField(deviceClass, "c"); // pi9
            Method getActiveRotation = XposedHelpers.findMethodExact(rotHelperClass, "c"); // int
            Field displayRotationField = XposedHelpers.findField(rotHelperClass, "r"); // int
            Field isLandscapeField = XposedHelpers.findField(swipeBase, "x1"); // boolean
            Field pendingHomeFactoryField = XposedHelpers.findField(fallback, "N3"); // fo3
            Field targetActivityTypeField = XposedHelpers.findField(targetClass, "s"); // int
            Field parallelField = XposedHelpers.findField(absSwipe, "o0"); // Animator mParallelRunningAnim
            Field triggerSelectedTypeField = XposedHelpers.findField(swipeBase, "q2"); // int (0 = none)
            Field isInSelectedField = findStaticBooleanField(k49Class, "k");

            Field factoryOwner = XposedHelpers.findField(factory, "C"); // io3
            Field factoryAlpha = XposedHelpers.findField(factory, "t"); // gh mHomeAlpha
            Field factoryShift = XposedHelpers.findField(factory, "u"); // gh mVerticalShiftForScale
            Method updateValue = XposedHelpers.findMethodExact(animatedFloat, "f", float.class);

            Handler mainHandler = new Handler(Looper.getMainLooper());
            WeakHashMap<Object, Runnable> pendingLandscapeFinishes = new WeakHashMap<>();

            AtomicBoolean failed = new AtomicBoolean();
            XposedBridge.hookMethod(animate, new XC_MethodHook() {
                private boolean isLandscapeSwipe(Object handler, Object device) {
                    try {
                        if (isLandscapeField.getBoolean(handler)) return true;
                        Object rotHelper = rotHelperField.get(device);
                        if (rotHelper != null) {
                            int activeRot = (Integer) getActiveRotation.invoke(rotHelper);
                            int dispRot = displayRotationField.getInt(rotHelper);
                            if (activeRot == 1 || activeRot == 3 || dispRot == 1 || dispRot == 3) {
                                return true;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return false;
                }

                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (failed.get() || !HookSettings.skipGestures()
                            || !fallback.isInstance(param.thisObject)
                            || !"HOME".equals(String.valueOf(param.args[4]))) return;
                    try {
                        // NEVER skip when user selected floating window / split screen / capsule!
                        if (triggerSelectedTypeField.getInt(param.thisObject) != 0) return;
                        if (isInSelectedField != null && isInSelectedField.getBoolean(null)) return;
                        Object device = deviceField.get(param.thisObject);
                        if (device == null || !Boolean.TRUE.equals(isFullyGestural.invoke(device))) return;
                        boolean landscape = HookSettings.fixLandscape() && isLandscapeSwipe(param.thisObject, device);
                        param.setObjectExtra("skipHome", true);
                        param.setObjectExtra("landscapeHome", landscape);
                        // In landscape, keep a brief hold (160ms) until Niagara's Home leash arrives in io3.y1,
                        // preventing a snap-back flicker to the landscape app before rotation completes.
                        param.args[2] = landscape ? 160L : 0L;
                    } catch (Throwable error) {
                        reportFailure(failed, "gesture animation", error);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable() || !Boolean.TRUE.equals(param.getObjectExtra("skipHome"))) return;
                    try {
                        Object handler = param.thisObject;
                        boolean landscape = Boolean.TRUE.equals(param.getObjectExtra("landscapeHome"));
                        if (landscape && pendingHomeFactoryField.get(handler) != null) {
                            Runnable fallbackFinish = () -> {
                                synchronized (pendingLandscapeFinishes) {
                                    if (pendingLandscapeFinishes.remove(handler) == null) return;
                                }
                                try {
                                    Animator parallel = (Animator) parallelField.get(handler);
                                    finish.invoke(handler, false);
                                    if (parallel != null && parallel.isStarted()) {
                                        parallel.end();
                                    }
                                    HookSettings.log(TAG + "completed landscape gesture Home animation (timeout)");
                                } catch (Throwable error) {
                                    reportFailure(failed, "gesture animation", error);
                                }
                            };
                            synchronized (pendingLandscapeFinishes) {
                                Runnable prev = pendingLandscapeFinishes.put(handler, fallbackFinish);
                                if (prev != null) mainHandler.removeCallbacks(prev);
                            }
                            mainHandler.postDelayed(fallbackFinish, 220L);
                            return;
                        }
                        Animator parallel = (Animator) parallelField.get(handler);
                        finish.invoke(handler, false);
                        if (parallel != null && parallel.isStarted()) {
                            parallel.end();
                        }
                        HookSettings.log(TAG + "completed gesture Home animation immediately");
                    } catch (Throwable error) {
                        reportFailure(failed, "gesture animation", error);
                    }
                }
            });

            XposedBridge.hookMethod(handleTaskAppeared, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failed.get() || param.hasThrowable()) return;
                    Object handler = param.thisObject;
                    Runnable pending;
                    synchronized (pendingLandscapeFinishes) {
                        pending = pendingLandscapeFinishes.get(handler);
                    }
                    if (pending == null) return;
                    try {
                        Object arr = param.args[0];
                        if (arr == null || Array.getLength(arr) == 0) return;
                        Object first = Array.get(arr, 0);
                        if (first == null || targetActivityTypeField.getInt(first) != 2) return;
                        synchronized (pendingLandscapeFinishes) {
                            pending = pendingLandscapeFinishes.remove(handler);
                        }
                        if (pending == null) return;
                        mainHandler.removeCallbacks(pending);
                        Animator parallel = (Animator) parallelField.get(handler);
                        finish.invoke(handler, false);
                        if (parallel != null && parallel.isStarted()) {
                            parallel.end();
                        }
                        HookSettings.log(TAG + "completed landscape gesture Home animation after Home appeared");
                    } catch (Throwable error) {
                        reportFailure(failed, "gesture animation", error);
                    }
                }
            });

            XposedHelpers.findAndHookMethod(factory, "D", float.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (failed.get() || !HookSettings.skipGestures()) return;
                    try {
                        Object handler = factoryOwner.get(param.thisObject);
                        if (handler == null) return;
                        if (triggerSelectedTypeField.getInt(handler) != 0) return;
                        if (isInSelectedField != null && isInSelectedField.getBoolean(null)) return;
                        Object device = deviceField.get(handler);
                        if (device == null || !Boolean.TRUE.equals(isFullyGestural.invoke(device))) return;
                        updateValue.invoke(factoryAlpha.get(param.thisObject), 1.0f);
                        updateValue.invoke(factoryShift.get(param.thisObject), 0.0f);
                        param.setResult(null);
                    } catch (Throwable error) {
                        reportFailure(failed, "gesture animation", error);
                    }
                }
            });
            HookSettings.log(TAG + API_TAG + "installed gesture animation hook (c.D0 + io3.y1 + fo3.D)");
        } catch (Throwable error) {
            HookSettings.log(TAG + "unsupported gesture animation API; no gesture animation hook installed");
            HookSettings.log(error);
        }
    }

    /**
     * Hook 7: Fix landscape-to-portrait gesture flicker, slow start (onConfigurationChanged),
     * and landscape MultiTriggerPanelView double-rotation offset on bar phones.
     *
     * Root cause in ColorOS 17 OplusLauncher 17.5.5:
     * - Stock Launcher uses SCREEN_ORIENTATION_NOSENSOR (5, always portrait) and mi5.a = true, so
     *   RecentsOrientedState (cn7) keeps mRecentsActivityRotation = 0 and virtually rotates OplusRecentsView
     *   and MultiTriggerPanelView inside a 1440x3168 portrait window via FixedRotationTransform.
     * - RecentsActivity instead sets SCREEN_ORIENTATION_LOCKED (14) in onResume() and un3.m.a = false,
     *   so swiping up from a landscape app rotates RecentsActivity to landscape (triggering onConfigurationChanged
     *   + reapplyUi + recreateControllers), breaks FixedRotation handoff to portrait Niagara, and causes
     *   MultiTriggerPanelView/SplitFloatParams (g6a) to double-rotate by 90/270 deg on an already-landscape canvas.
     * - Also io7.K2() (OplusRecentsView.reset) only resets MultiTriggerPanelView when s1 instanceof Launcher.
     */
    private static void installLandscapeFixHook(ClassLoader loader) {
        try {
            Class<?> recentsActivityClass = XposedHelpers.findClass("com.android.quickstep.RecentsActivity", loader);
            Class<?> un3Class = XposedHelpers.findClass("un3", loader);
            Class<?> wg0Class = XposedHelpers.findClass("wg0", loader);
            Class<?> bo9Class = XposedHelpers.findClass("bo9", loader);
            Class<?> cn7Class = XposedHelpers.findClass("cn7", loader);
            Class<?> io7Class = XposedHelpers.findClass("io7", loader);
            Class<?> u29Class = XposedHelpers.findClass("u29", loader);
            Class<?> multiTriggerClass = XposedHelpers.findClass(
                    "com.oplus.quickstep.rapidreaction.widget.MultiTriggerPanelView", loader);

            Field un3InstanceField = XposedHelpers.findField(un3Class, "m");
            Field wg0VirtualRotField = XposedHelpers.findField(wg0Class, "a");
            Method isFoldOrTablet = XposedHelpers.findMethodExact(bo9Class, "d");
            Field recentsActivityField = XposedHelpers.findField(u29Class, "s1");
            Method getDragLayer = XposedHelpers.findMethodExact(recentsActivityClass, "getDragLayer");
            Field panelAlreadyResetField = XposedHelpers.findField(multiTriggerClass, "C");
            Method panelResetMethod = XposedHelpers.findMethodExact(multiTriggerClass, "b");

            if (wg0VirtualRotField.getType() != boolean.class
                    || panelAlreadyResetField.getType() != boolean.class) {
                throw new IllegalStateException("landscape hook field type mismatch");
            }

            // Patch singleton un3.m immediately for any future RecentsOrientedState / TaskViewSimulator.
            Object un3Instance = un3InstanceField.get(null);
            if (un3Instance != null && !Boolean.TRUE.equals(isFoldOrTablet.invoke(null))
                    && HookSettings.fixLandscape()) {
                wg0VirtualRotField.setBoolean(un3Instance, true);
            }

            AtomicBoolean loggedOrientation = new AtomicBoolean();
            AtomicBoolean loggedPanelReset = new AtomicBoolean();
            AtomicBoolean failed = new AtomicBoolean();

            XposedHelpers.findAndHookConstructor(
                    cn7Class, Context.class, wg0Class, boolean.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (failed.get() || !un3Class.isInstance(param.args[1])) return;
                            try {
                                if (Boolean.TRUE.equals(isFoldOrTablet.invoke(null))) return;
                                wg0VirtualRotField.setBoolean(param.args[1], HookSettings.fixLandscape());
                            } catch (Throwable error) {
                                reportFailure(failed, "landscape oriented-state", error);
                            }
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    recentsActivityClass, "onCreate", Bundle.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (failed.get() || !HookSettings.fixLandscape()) return;
                            try {
                                if (Boolean.TRUE.equals(isFoldOrTablet.invoke(null))) return;
                                ((Activity) param.thisObject).setRequestedOrientation(
                                        ActivityInfo.SCREEN_ORIENTATION_NOSENSOR);
                                if (loggedOrientation.compareAndSet(false, true)) {
                                    HookSettings.log(TAG + "locked RecentsActivity to portrait (NOSENSOR) + virtual rotation");
                                }
                            } catch (Throwable error) {
                                reportFailure(failed, "landscape onCreate", error);
                            }
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    Activity.class, "setRequestedOrientation", int.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (failed.get() || !recentsActivityClass.isInstance(param.thisObject)
                                    || !HookSettings.fixLandscape()) return;
                            try {
                                if (Boolean.TRUE.equals(isFoldOrTablet.invoke(null))) return;
                                int req = (Integer) param.args[0];
                                if (req == ActivityInfo.SCREEN_ORIENTATION_LOCKED
                                        || req == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) {
                                    param.args[0] = ActivityInfo.SCREEN_ORIENTATION_NOSENSOR;
                                }
                            } catch (Throwable error) {
                                reportFailure(failed, "landscape setRequestedOrientation", error);
                            }
                        }
                    });

            XposedHelpers.findAndHookMethod(io7Class, "K2", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failed.get() || param.hasThrowable()) return;
                    try {
                        Object activity = recentsActivityField.get(param.thisObject);
                        if (!recentsActivityClass.isInstance(activity)) return;
                        View dragLayer = (View) getDragLayer.invoke(activity);
                        if (!(dragLayer instanceof ViewGroup)) return;
                        View panel = dragLayer.findViewWithTag(PANEL_TAG);
                        if (panel != null && multiTriggerClass.isInstance(panel)
                                && !panelAlreadyResetField.getBoolean(panel)) {
                            panelResetMethod.invoke(panel);
                            if (loggedPanelReset.compareAndSet(false, true)) {
                                HookSettings.log(TAG + "reset injected MultiTriggerPanelView on RecentsView.reset (io7.K2)");
                            }
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "landscape panel reset", error);
                    }
                }
            });

            HookSettings.log(TAG + API_TAG + "installed landscape fix hook (un3.a + RecentsActivity NOSENSOR + io7.K2 reset)");
            installLandscapeFloatingHomeDeferHook(loader);
        } catch (Throwable error) {
            HookSettings.log(TAG + "unsupported landscape fix API; no landscape hook installed");
            HookSettings.log(error);
        }
    }

    private static final class DeferredHomeLaunch {
        final Context context;
        final Intent homeIntent;
        final WeakReference<View> recentsViewRef;
        final int selectedType;

        DeferredHomeLaunch(Context context, Intent homeIntent, View recentsView, int selectedType) {
            this.context = context;
            this.homeIntent = homeIntent;
            this.recentsViewRef = new WeakReference<>(recentsView);
            this.selectedType = selectedType;
        }
    }

    /**
     * Hook 7b: Defer FallbackSwipeHandler.startHomeActivity (io3.L2) when releasing a landscape swipe-up
     * into floating window (q2 == 1) or split screen (q2 == 3).
     *
     * Without this, io3.q() launches the third-party portrait Home activity at T=0ms (before the 420ms
     * rm7/m67 floating-window shrink+fade animation even begins), causing DisplayRotation to snap
     * ROTATION_90 -> ROTATION_0 mid-animation and causing FlexibleTaskController.recentAnimationFinished()
     * to see isPortScreen()==true instead of taking the landscape floating-window handoff path.
     */
    private static void installLandscapeFloatingHomeDeferHook(ClassLoader loader) {
        try {
            Class<?> fallback = XposedHelpers.findClass("io3", loader);
            Class<?> swipeBase = XposedHelpers.findClass("com.oplus.quickstep.gesture.c", loader);
            Class<?> absSwipe = swipeBase.getSuperclass(); // i3
            Class<?> logicBase = absSwipe.getSuperclass(); // nna
            Class<?> factoryClass = XposedHelpers.findClass("fo3", loader);
            Class<?> targetClass = XposedHelpers.findClass("w99", loader);
            Class<?> deviceClass = XposedHelpers.findClass("b09", loader);
            Class<?> rotHelperClass = XposedHelpers.findClass("pi9", loader);
            Class<?> gestureStateClass = XposedHelpers.findClass("h84", loader);
            Class<?> zoomInfoClass = XposedHelpers.findClass("p6c", loader);
            Class<?> k49Class = XposedHelpers.findClass("k49", loader);
            Class<?> animListenerClass = XposedHelpers.findClass("n67", loader);

            Field contextField = XposedHelpers.findField(logicBase, "r"); // Context
            Field deviceField = XposedHelpers.findField(logicBase, "s"); // b09
            Field gestureStateField = XposedHelpers.findField(logicBase, "t"); // h84
            Field homeIntentField = XposedHelpers.findField(gestureStateClass, "c"); // Intent
            Field recentsField = XposedHelpers.findField(absSwipe, "Y"); // u29
            Field isLandscapeField = XposedHelpers.findField(swipeBase, "x1"); // boolean
            Field triggerSelectedTypeField = XposedHelpers.findField(swipeBase, "q2"); // int
            Field rotHelperField = XposedHelpers.findField(deviceClass, "c"); // pi9
            Method getActiveRotation = XposedHelpers.findMethodExact(rotHelperClass, "c"); // int
            Field displayRotationField = XposedHelpers.findField(rotHelperClass, "r"); // int
            Field isInSelectedField = findStaticBooleanField(k49Class, "k");
            Field animListenerHandlerField = XposedHelpers.findField(animListenerClass, "c"); // c

            if (contextField.getType() != Context.class
                    || homeIntentField.getType() != Intent.class
                    || isLandscapeField.getType() != boolean.class
                    || triggerSelectedTypeField.getType() != int.class) {
                throw new IllegalStateException("landscape deferred-home field type mismatch");
            }

            Method startHomeMethod = XposedHelpers.findMethodExact(fallback, "L2", factoryClass, targetClass);
            Method finishZoomMethod = XposedHelpers.findMethodExact(swipeBase, "g1", zoomInfoClass, Runnable.class);
            Method finishToHomeMethod = XposedHelpers.findMethodExact(swipeBase, "v");
            Method onAnimCancelMethod = XposedHelpers.findMethodExact(animListenerClass, "onAnimationCancel", Animator.class);

            Handler mainHandler = new Handler(Looper.getMainLooper());
            WeakHashMap<Object, DeferredHomeLaunch> deferredHomeMap = new WeakHashMap<>();
            AtomicBoolean failed = new AtomicBoolean();

            XposedBridge.hookMethod(startHomeMethod, new XC_MethodHook() {
                private boolean isLandscapeSwipe(Object handler) {
                    try {
                        if (isLandscapeField.getBoolean(handler)) return true;
                        Object device = deviceField.get(handler);
                        Object rotHelper = device != null ? rotHelperField.get(device) : null;
                        if (rotHelper != null) {
                            int activeRot = (Integer) getActiveRotation.invoke(rotHelper);
                            int dispRot = displayRotationField.getInt(rotHelper);
                            if (activeRot == 1 || activeRot == 3 || dispRot == 1 || dispRot == 3) {
                                return true;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return false;
                }

                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (failed.get() || !HookSettings.fixLandscape()) return;
                    try {
                        Object handler = param.thisObject;
                        if (!isLandscapeSwipe(handler)) return;
                        int selectedType = triggerSelectedTypeField.getInt(handler);
                        boolean inSelected = isInSelectedField != null && isInSelectedField.getBoolean(null);
                        if (selectedType == 0 && !inSelected) return;

                        Context ctx = (Context) contextField.get(handler);
                        Object gestureState = gestureStateField.get(handler);
                        Intent homeIntent = gestureState != null ? (Intent) homeIntentField.get(gestureState) : null;
                        if (ctx == null || homeIntent == null) return;

                        Context appCtx = ctx.getApplicationContext();
                        View recentsView = (View) recentsField.get(handler);
                        DeferredHomeLaunch pending = new DeferredHomeLaunch(
                                appCtx != null ? appCtx : ctx,
                                new Intent(homeIntent),
                                recentsView,
                                selectedType);
                        synchronized (deferredHomeMap) {
                            deferredHomeMap.put(handler, pending);
                        }
                        param.setResult(null);
                        HookSettings.log(TAG + "deferred Home launch for landscape trigger animation (q2="
                                + selectedType + ", inSelected=" + inSelected + ")");
                    } catch (Throwable error) {
                        reportFailure(failed, "landscape deferred-home L2", error);
                    }
                }
            });

            XposedBridge.hookMethod(finishZoomMethod, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (failed.get()) return;
                    DeferredHomeLaunch pending;
                    synchronized (deferredHomeMap) {
                        pending = deferredHomeMap.remove(param.thisObject);
                    }
                    if (pending == null) return;
                    try {
                        Runnable original = (Runnable) param.args[1];
                        param.args[1] = (Runnable) () -> {
                            if (original != null) {
                                original.run();
                            }
                            dispatchDeferredHome(mainHandler, pending, 260L, "zoom-finish");
                        };
                    } catch (Throwable error) {
                        reportFailure(failed, "landscape deferred-home g1", error);
                        dispatchDeferredHome(mainHandler, pending, 0L, "zoom-finish-fallback");
                    }
                }
            });

            XposedBridge.hookMethod(finishToHomeMethod, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failed.get()) return;
                    DeferredHomeLaunch pending;
                    synchronized (deferredHomeMap) {
                        pending = deferredHomeMap.remove(param.thisObject);
                    }
                    if (pending == null) return;
                    long delayMs = pending.selectedType == 3 ? 200L : 0L;
                    dispatchDeferredHome(mainHandler, pending, delayMs,
                            "transition-finish(q2=" + pending.selectedType + ")");
                }
            });

            XposedBridge.hookMethod(onAnimCancelMethod, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failed.get()) return;
                    try {
                        Object handler = animListenerHandlerField.get(param.thisObject);
                        if (handler == null) return;
                        DeferredHomeLaunch cancelled;
                        synchronized (deferredHomeMap) {
                            cancelled = deferredHomeMap.remove(handler);
                        }
                        if (cancelled != null) {
                            View rv = cancelled.recentsViewRef.get();
                            if (rv != null && rv.getAlpha() == 0.0f) {
                                rv.setAlpha(1.0f);
                            }
                            HookSettings.log(TAG + "dropped deferred Home launch on animation cancel");
                        }
                    } catch (Throwable error) {
                        reportFailure(failed, "landscape deferred-home cancel", error);
                    }
                }
            });

            HookSettings.log(TAG + API_TAG + "installed landscape floating-window deferred-Home hook (io3.L2 + c.g1 + c.v + n67.onAnimationCancel)");
        } catch (Throwable error) {
            HookSettings.log(TAG + "unsupported landscape deferred-Home API; skipping deferred-Home hook");
            HookSettings.log(error);
        }
    }

    private static void dispatchDeferredHome(
            Handler mainHandler, DeferredHomeLaunch pending, long delayMs, String reason) {
        Runnable launchTask = () -> {
            try {
                Intent launch = new Intent(pending.homeIntent);
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                Bundle opts = ActivityOptions.makeCustomAnimation(pending.context, 0, 0).toBundle();
                pending.context.startActivity(launch, opts);
                HookSettings.log(TAG + "launched deferred Home after " + reason + " (delay=" + delayMs + "ms)");
            } catch (Throwable error) {
                HookSettings.log(TAG + "failed to launch deferred Home after " + reason);
                HookSettings.log(error);
            } finally {
                mainHandler.postDelayed(() -> {
                    View rv = pending.recentsViewRef.get();
                    if (rv != null && rv.getAlpha() == 0.0f) {
                        rv.setAlpha(1.0f);
                    }
                }, 150L);
            }
        };
        if (delayMs > 0L) {
            mainHandler.postDelayed(launchTask, delayMs);
        } else {
            mainHandler.post(launchTask);
        }
    }

    private static Field findStaticBooleanField(Class<?> cls, String name) {
        for (Field f : cls.getDeclaredFields()) {
            if (name.equals(f.getName()) && Modifier.isStatic(f.getModifiers()) && f.getType() == boolean.class) {
                f.setAccessible(true);
                return f;
            }
        }
        return null;
    }

    private static void reportFailure(AtomicBoolean failed, String hook, Throwable error) {
        if (failed.compareAndSet(false, true)) {
            HookSettings.log(TAG + "disabled " + hook + " patch after incompatible API");
            HookSettings.log(error);
        }
    }
}
