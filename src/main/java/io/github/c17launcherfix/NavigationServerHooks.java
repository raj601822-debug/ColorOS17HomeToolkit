package io.github.c17launcherfix;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.atomic.AtomicBoolean;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

/** Install the new framework hooks only on the inspected ROM/launcher pair. */
final class NavigationServerHooks {
    private static final String TAG = "C17LauncherFix[navigation]: ";

    static void install(ClassLoader loader) {
        if (!"PJZ110".equals(Build.MODEL) || Build.VERSION.SDK_INT != 37) return;
        try {
            Class<?> props = XposedHelpers.findClass("android.os.SystemProperties", loader);
            if (!"V17.0.0".equals(XposedHelpers.callStaticMethod(props, "get", "ro.build.version.oplusrom"))) return;
            Class<?> atms = XposedHelpers.findClass("com.android.server.wm.ActivityTaskManagerService", loader);
            AtomicBoolean initialized = new AtomicBoolean();
            XposedHelpers.findAndHookMethod(atms, "onSystemReady", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable() || !initialized.compareAndSet(false, true)) return;
                    try {
                        Context context = (Context) XposedHelpers.getObjectField(param.thisObject, "mContext");
                        if (!ColorOS17LauncherHook.verifyLauncherVersion(context)) return;
                        HookSettings.initializeForSystemServer(context, new Handler(Looper.getMainLooper()), null);
                        try {
                            DefaultHomeHook.install(context, loader);
                        } catch (Throwable error) {
                            HookSettings.log(TAG + "default HOME hook skipped");
                            HookSettings.log(error);
                        }
                        try {
                            QuickSwitchServer.install(context, loader, param.thisObject);
                        } catch (Throwable error) {
                            HookSettings.log(TAG + "quick-switch hook skipped");
                            HookSettings.log(error);
                        }
                    } catch (Throwable error) {
                        HookSettings.log(TAG + "initialization skipped");
                        HookSettings.log(error);
                    }
                }
            });
        } catch (Throwable error) {
            HookSettings.log(TAG + "framework hooks skipped");
            HookSettings.log(error);
        }
    }
}
