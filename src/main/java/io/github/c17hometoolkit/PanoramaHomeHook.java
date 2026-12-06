package io.github.c17hometoolkit;

import android.content.ComponentName;
import android.content.ContentResolver;
import android.os.Build;
import android.provider.Settings;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Adjust only the stock Launcher's Panorama report, not its general third-party HOME check. */
final class PanoramaHomeHook {
    private static final String TAG = "C17HomeToolkit[panorama]: ";

    private PanoramaHomeHook() {}

    static void install(ClassLoader loader) {
        if (!NiagaraCompatGate.matchesTargetRuntime()) return;
        try {
            Class<?> homeObserver = XposedHelpers.findClass("l28", loader);
            Method refreshHome = homeObserver.getDeclaredMethod("n");
            Method currentHome = homeObserver.getDeclaredMethod("a");
            Method putString = Settings.Secure.class.getDeclaredMethod("putString",
                    ContentResolver.class, String.class, String.class);
            if (refreshHome.getReturnType() != void.class || Modifier.isStatic(refreshHome.getModifiers())
                    || currentHome.getReturnType() != ComponentName.class
                    || !Modifier.isStatic(currentHome.getModifiers()) || putString.getReturnType() != boolean.class) return;
            currentHome.setAccessible(true);

            ThreadLocal<Integer> depth = new ThreadLocal<>();
            AtomicBoolean failed = new AtomicBoolean();
            AtomicBoolean logged = new AtomicBoolean();
            XposedBridge.hookMethod(putString, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (failed.get() || !PanoramaHomePolicy.DOWNGRADE_KEY.equals(param.args[1])
                            || !"1".equals(param.args[2]) || depth.get() == null) return;
                    try {
                        ComponentName home = (ComponentName) currentHome.invoke(null);
                        String value = PanoramaHomePolicy.valueForWrite(Build.MODEL, Build.VERSION.SDK_INT,
                                home == null ? null : home.getPackageName(),
                                true, (String) param.args[1], (String) param.args[2]);
                        if ("0".equals(value)) {
                            param.args[2] = value;
                            param.setObjectExtra("panoramaForNiagara", Boolean.TRUE);
                        }
                    } catch (Throwable error) {
                        if (failed.compareAndSet(false, true)) {
                            HookSettings.log(TAG + "HOME probe failed; preserving OEM policy");
                            HookSettings.log(error);
                        }
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(param.getObjectExtra("panoramaForNiagara")) && !param.hasThrowable()
                            && Boolean.TRUE.equals(param.getResult()) && logged.compareAndSet(false, true)) {
                        HookSettings.log(TAG + "kept native Panorama enabled for Niagara");
                    }
                }
            });
            XposedBridge.hookMethod(refreshHome, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Integer previous = depth.get();
                    depth.set(previous == null ? 1 : previous + 1);
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Integer current = depth.get();
                    if (current == null || current == 1) depth.remove();
                    else depth.set(current - 1);
                }
            });
        } catch (Throwable error) {
            HookSettings.log(TAG + "OEM HOME refresh method unavailable; preserving OEM policy");
            HookSettings.log(error);
        }
    }
}
