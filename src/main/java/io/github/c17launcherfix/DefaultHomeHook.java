package io.github.c17launcherfix;

import android.app.role.RoleManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.os.Binder;
import android.os.UserHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Preserve the user's Android HOME role against ColorOS's stock-launcher preference. */
final class DefaultHomeHook {
    private static final String TAG = "C17LauncherFix[home]: ";

    static void install(Context context, ClassLoader loader) throws ReflectiveOperationException {
        Class<?> policy = XposedHelpers.findClass("com.android.server.pm.OplusDefaultAppPolicyManager", loader);
        Class<?> computer = XposedHelpers.findClass("com.android.server.pm.Computer", loader);
        Method before = policy.getDeclaredMethod("getForceAppBeforeChooseBestActivity", Intent.class, List.class);
        Method after = policy.getDeclaredMethod("getDefaultAppAfterChooseBestActivity", computer,
                Intent.class, List.class, ResolveInfo.class);
        Field user = XposedHelpers.findField(policy, "mUserId");
        Method focusMode = XposedHelpers.findMethodExact(policy, "isInFocusMode");
        if (before.getReturnType() != ResolveInfo.class || after.getReturnType() != ResolveInfo.class) return;

        RoleManager roles = context.getSystemService(RoleManager.class);
        if (roles == null) return;
        Method getRole = XposedHelpers.findMethodExact(RoleManager.class,
                "getRoleHoldersAsUser", String.class, UserHandle.class);
        AtomicBoolean logged = new AtomicBoolean();
        AtomicBoolean failed = new AtomicBoolean();
        XC_MethodHook.Unhook beforeHook = XposedBridge.hookMethod(before,
                callback(roles, getRole, focusMode, user, false, logged, failed));
        try {
            XposedBridge.hookMethod(after, callback(roles, getRole, focusMode, user, true, logged, failed));
        } catch (RuntimeException | Error e) {
            beforeHook.unhook();
            throw e;
        }
        HookSettings.log(TAG + "hooks installed");
    }

    private static XC_MethodHook callback(RoleManager roles, Method getRole, Method focusMode, Field user,
                                         boolean afterResolution, AtomicBoolean logged, AtomicBoolean failed) {
        return new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (failed.get() || !HookSettings.keepDefaultHome() || param.hasThrowable()) return;
                ResolveInfo vendor = (ResolveInfo) param.getResult();
                if (vendor == null || vendor.activityInfo == null || vendor.activityInfo.applicationInfo == null
                        || !DefaultHomePolicy.STOCK.equals(vendor.activityInfo.packageName)) return;
                Intent intent = (Intent) param.args[afterResolution ? 1 : 0];
                boolean implicitHome = intent != null && Intent.ACTION_MAIN.equals(intent.getAction())
                        && intent.hasCategory(Intent.CATEGORY_HOME) && intent.getComponent() == null
                        && intent.getPackage() == null && intent.getSelector() == null && intent.getData() == null;
                if (!implicitHome) return;

                try {
                    // Never override focus-mode routing or a definitive stock choice from Android itself.
                    ResolveInfo original = afterResolution ? (ResolveInfo) param.args[3] : null;
                    if (Boolean.TRUE.equals(focusMode.invoke(param.thisObject)) || original == vendor
                            || (original != null && original.activityInfo != null
                                && DefaultHomePolicy.STOCK.equals(original.activityInfo.packageName))) return;
                    UserHandle handle = UserHandle.getUserHandleForUid(vendor.activityInfo.applicationInfo.uid);
                    int userId = user.getInt(param.thisObject);
                    if (userId != 0 || !UserHandle.getUserHandleForUid(0).equals(handle)) return;
                    List<?> holders;
                    long identity = Binder.clearCallingIdentity();
                    try {
                        holders = (List<?>) getRole.invoke(roles, RoleManager.ROLE_HOME, handle);
                    } finally {
                        Binder.restoreCallingIdentity(identity);
                    }
                    if (holders == null || holders.size() != 1) return;
                    String holder = (String) holders.get(0);
                    if (holder == null || DefaultHomePolicy.STOCK.equals(holder)) return;

                    ResolveInfo selected = null;
                    int matches = 0;
                    for (Object item : (List<?>) param.args[afterResolution ? 2 : 1]) {
                        ResolveInfo ri = (ResolveInfo) item;
                        ActivityInfo ai = ri == null ? null : ri.activityInfo;
                        if (ai != null && ai.applicationInfo != null && ai.exported && ai.enabled
                                && ai.applicationInfo.enabled && holder.equals(ai.packageName)
                                && handle.equals(UserHandle.getUserHandleForUid(ai.applicationInfo.uid))) {
                            selected = ri;
                            matches++;
                        }
                    }
                    if (!DefaultHomePolicy.keepRoleHolder(true, true, vendor.activityInfo.packageName, holder, matches)) return;
                    if (afterResolution) {
                        // Do not overwrite an explicit non-ROLE choice from the platform either.
                        if (original != null && (original.activityInfo == null
                                || !holder.equals(original.activityInfo.packageName))) return;
                        param.setResult(original == null ? selected : original);
                    } else {
                        // Let the normal preferred-activity resolver and device policy run.
                        param.setResult(null);
                    }
                    if (logged.compareAndSet(false, true)) HookSettings.log(TAG + "preserved selected HOME");
                } catch (Throwable error) {
                    if (failed.compareAndSet(false, true)) {
                        HookSettings.log(TAG + "resolution hook disabled after error");
                        HookSettings.log(error);
                    }
                }
            }
        };
    }
}
