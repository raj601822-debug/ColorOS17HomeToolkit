package io.github.c17launcherfix;

import android.app.BroadcastOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Observe the stock NEW_TASK completion. No input interception, synthetic gestures or app relaunch. */
final class QuickSwitchHook {
    static final String ACTION = "io.github.c17launcherfix.action.NATIVE_QUICK_SWITCH";
    static final String TASK = "task";
    static final String AT = "at";
    static final String TRUSTED_PERMISSION = "android.permission.MANAGE_ACTIVITY_TASKS";
    private static final String TAG = "C17LauncherFix[quick-switch]: ";

    static void install(Context context, ClassLoader loader) throws ReflectiveOperationException {
        Class<?> handler = XposedHelpers.findClass("i3", loader);
        Class<?> target = XposedHelpers.findClass("com.android.quickstep.GestureState$GestureEndTarget", loader);
        Class<?> taskView = XposedHelpers.findClass("com.android.quickstep.views.c", loader);
        Method completed = handler.getDeclaredMethod("s", target, taskView);
        Method getTaskIds = taskView.getDeclaredMethod("getTaskIds");
        if (completed.getReturnType() != void.class || getTaskIds.getReturnType() != int[].class
                || !target.isEnum()) return;
        getTaskIds.setAccessible(true);
        Handler main = new Handler(Looper.getMainLooper());
        AtomicBoolean failed = new AtomicBoolean();
        XposedBridge.hookMethod(completed, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (failed.get() || !HookSettings.promoteSwipeTask() || param.hasThrowable()
                        || param.args[0] == null || !"NEW_TASK".equals(((Enum<?>) param.args[0]).name())
                        || param.args[1] == null) return;
                try {
                    int found = -1;
                    for (int id : (int[]) getTaskIds.invoke(param.args[1])) {
                        if (id < 0) continue;
                        if (found != -1) return; // Exclude split pairs and other multi-task cards.
                        found = id;
                    }
                    if (found < 0) return;
                    int taskId = found;
                    long at = SystemClock.elapsedRealtime();
                    main.post(() -> {
                        if (failed.get() || !HookSettings.promoteSwipeTask()) return;
                        try {
                            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
                            ComponentName resolvedHome = home.resolveActivity(context.getPackageManager());
                            String homePackage = resolvedHome == null ? null : resolvedHome.getPackageName();
                            if (homePackage == null || DefaultHomePolicy.STOCK.equals(homePackage)
                                    || "android".equals(homePackage)) return;
                            BroadcastOptions options = BroadcastOptions.makeBasic().setShareIdentityEnabled(true);
                            context.sendBroadcast(new Intent(ACTION).setPackage("android")
                                    .putExtra(TASK, taskId).putExtra(AT, at), null, options.toBundle());
                        } catch (RuntimeException error) {
                            if (failed.compareAndSet(false, true)) HookSettings.log(error);
                        }
                    });
                } catch (Throwable error) {
                    if (failed.compareAndSet(false, true)) HookSettings.log(error);
                }
            }
        });
        HookSettings.log(TAG + "native completion hook installed");
    }
}
