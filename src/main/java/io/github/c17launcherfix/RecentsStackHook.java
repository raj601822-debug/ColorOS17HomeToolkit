package io.github.c17launcherfix;

import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.provider.Settings;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Compatibility for the PJZ110 factory launcher; called only after the launcher version check. */
final class RecentsStackHook {
    private static final String TAG = "C17LauncherFix: recents stack: ";
    private static final String DEFAULT_HOME = "launcher_overview_default_home_component";

    private RecentsStackHook() {}

    static void install(Context context, ClassLoader loader) {
        if (!"PJZ110".equals(Build.MODEL)) return;
        try {
            // wq7.c() is the stack capability check, not the global default-home check.
            // The vendor style reader and fallback effect engine use this capability separately.
            Class<?> config = XposedHelpers.findClass("wq7", loader);
            Method capability = config.getDeclaredMethod("c");
            if (capability.getReturnType() != boolean.class || !Modifier.isStatic(capability.getModifiers())) return;
            AtomicBoolean logged = new AtomicBoolean();
            XposedBridge.hookMethod(capability, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!Boolean.FALSE.equals(param.getResult()) || param.hasThrowable()) return;
                    try {
                        String style = Settings.Secure.getString(context.getContentResolver(), RecentsStyle.KEY);
                        if (!RecentsStyle.STACKED.equals(style)) return;
                        String home = Settings.Secure.getString(context.getContentResolver(), DEFAULT_HOME);
                        ComponentName component = home == null ? null : ComponentName.unflattenFromString(home);
                        String homePackage = component == null ? null : component.getPackageName();
                        if (RecentsStyle.shouldEnableStackSupport(style, Build.MODEL, homePackage)) {
                            param.setResult(true);
                            if (logged.compareAndSet(false, true)) HookSettings.log(TAG + "enabled for Niagara");
                        }
                    } catch (RuntimeException e) {
                        if (logged.compareAndSet(false, true)) HookSettings.log(e);
                    }
                }
            });
            HookSettings.log(TAG + "hook installed");
        } catch (Throwable error) {
            HookSettings.log(TAG + "hook skipped");
            HookSettings.log(error);
        }
    }
}
