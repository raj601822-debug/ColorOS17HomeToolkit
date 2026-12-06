package io.github.c17hometoolkit;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * ColorOS 17「应用间跳转确认」（"A 想要打开 B" / 30 天内允许）旁路，system_server 侧实现。
 *
 * <p>调用链与语义（oplus-services.jar，Android 17 / ColorOS 17.0.1 反汇编确认）：
 * <pre>
 *   OplusAccessControlManagerService#checkStartActivity(...)         // 消费方
 *     pair = mAppStartConfirmManager.checkStartActivityForConfirm(
 *         ActivityRecord caller, ActivityInfo callee, Intent intent, int, int,
 *         String callerPkg, ActivityOptions, ProfilerInfo, boolean)
 *     if (pair != null) return pair;          // 非 null = 要拦，随后拉起确认界面
 *     ...继续 app-lock 等检查...
 * </pre>
 * 也就是说返回 null 表示"这次检查不要求确认"，直接进入正常启动流程。方法内所有早退分支
 * （0x97/0x9e/0xae/0x16f/0x19a/0x1de/0x29d/0x2c4/0x2e4/0x322/0x346）返回的都是未赋值的
 * 零值局部寄存器，只有构造了 Pair 的路径（0x27a）才 return-object 真值。
 *
 * <p>调用方包名取自第 6 个参数（{@code args[5]}）：该方法把同一个 String 原样传给
 * {@code IOplusSecurityPermissionManager.checkAllowStartActivity(String callerPkg, String calleePkg,
 * Intent, int, int)}，是权威来源；ActivityRecord 反射只作为兜底（ColorOS 的
 * {@code ActivityRecord.packageName} 字段存在，但运行时该参数并不总能取到）。
 *
 * <p>门控：只有调用方是桌面（HOME 任务或已知启动器包名）才旁路，其它调用方原样放回，
 * 应用内广告跳转拦截保持不变。
 */
final class AppStartConfirmHook {
    private static final String TAG = "C17HomeToolkit[appstart]: ";
    /** oplus-services.jar 中的跳转确认管理器（类名未混淆）。 */
    private static final String MANAGER_CLASS = "com.android.server.wm.OplusAppStartConfirmManager";
    private static final String MANAGER_METHOD = "checkStartActivityForConfirm";
    /** checkStartActivityForConfirm 里 callerPackage String 的参数下标。 */
    private static final int ARG_CALLER_PACKAGE = 5;
    /** 已知启动器包名（HOME 类型判定失败时的兜底）。 */
    private static final Set<String> LAUNCHER_PACKAGES = new HashSet<>(Arrays.asList(
            "bitpit.launcher",        // Niagara
            "com.android.launcher",   // ColorOS / 原生 Launcher3 衍生
            "com.oppo.launcher",
            "com.android.launcher3"));
    /** 诊断日志上限，避免刷爆 LSPosed 日志。 */
    private static final int MAX_LOG_LINES = 60;
    private static final AtomicBoolean installed = new AtomicBoolean();
    private static final AtomicBoolean diagnosticDone = new AtomicBoolean();
    private static final Set<String> logged = new HashSet<>();
    private static final Object homeLock = new Object();
    /** 运行时解析到的默认 HOME 包名，null = 尚未解析。 */
    private static volatile String resolvedHome;
    private static int logCount;

    private AppStartConfirmHook() {}

    static void install(ClassLoader loader) {
        if (!installed.compareAndSet(false, true)) {
            return;
        }
        try {
            Class<?> manager = XposedHelpers.findClass(MANAGER_CLASS, loader);
            AtomicBoolean failed = new AtomicBoolean();
            XposedBridge.hookAllMethods(manager, MANAGER_METHOD, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (failed.get() || param.hasThrowable() || param.getResult() == null) {
                        return; // 原生"不需要确认"，或方法本身出错：都不介入
                    }
                    try {
                        Object[] args = param.args;
                        String callerPkg = callerPackage(args);
                        String recordPkg = recordPackage(args.length > 0 ? args[0] : null);
                        String homePkg = homePackage();
                        boolean fromHome = matchesHome(callerPkg, homePkg)
                                || matchesHome(recordPkg, homePkg);
                        if (fromHome) {
                            param.setResult(null);
                        }
                        logOnce(callerPkg + " / " + recordPkg + " -> " + calleePackage(args)
                                + " home=" + homePkg
                                + (fromHome ? " => confirm skipped" : " => confirm kept"));
                        diagnoseOnce(args);
                    } catch (Throwable error) {
                        reportFailure(failed, error);
                    }
                }
            });
            HookSettings.log(TAG + "installed " + MANAGER_CLASS + "#" + MANAGER_METHOD + " hook");
        } catch (Throwable error) {
            HookSettings.log(TAG + "failed to install app-start-confirm hook");
            HookSettings.log(error);
        }
    }

    /** 调用方包名：优先 args[5]（原生 callerPackage），其次 ActivityRecord 反射。 */
    private static String callerPackage(Object[] args) {
        if (args.length > ARG_CALLER_PACKAGE && args[ARG_CALLER_PACKAGE] instanceof String) {
            String candidate = (String) args[ARG_CALLER_PACKAGE];
            if (looksLikePackage(candidate)) {
                return candidate;
            }
        }
        if (args.length > 0 && args[0] instanceof String && looksLikePackage((String) args[0])) {
            return (String) args[0];
        }
        return recordPackage(args.length > 0 ? args[0] : null);
    }

    private static String calleePackage(Object[] args) {
        return packageOfActivityInfo(args.length > 1 ? args[1] : null);
    }

    /** ActivityInfo / ApplicationInfo 上的包名。 */
    private static String packageOfActivityInfo(Object activityInfo) {
        if (activityInfo == null) {
            return "?";
        }
        try {
            Object applicationInfo = XposedHelpers.getObjectField(activityInfo, "applicationInfo");
            Object name = applicationInfo == null
                    ? null : XposedHelpers.getObjectField(applicationInfo, "packageName");
            if (name != null) {
                return name.toString();
            }
        } catch (Throwable ignored) {
            // 落到 "?" 并由诊断日志记录一次
        }
        return "?";
    }

    /** ActivityRecord 上的包名，多路径兜底。 */
    private static String recordPackage(Object record) {
        if (record == null || record instanceof String) {
            return "?";
        }
        String pkg = null;
        // 1) 直接字段 packageName
        try {
            Object name = XposedHelpers.getObjectField(record, "packageName");
            if (name != null) pkg = name.toString();
        } catch (Throwable ignored) {
            // 换下一条路径
        }
        // 2) info.applicationInfo.packageName
        if (pkg == null) {
            try {
                Object info = XposedHelpers.getObjectField(record, "info");
                String fromInfo = packageOfActivityInfo(info);
                if (!"?".equals(fromInfo)) pkg = fromInfo;
            } catch (Throwable ignored) {
                // 换下一条路径
            }
        }
        // 3) mActivityComponent.getPackageName()
        if (pkg == null) {
            try {
                Object component = XposedHelpers.getObjectField(record, "mActivityComponent");
                if (component != null) {
                    Object name = XposedHelpers.callMethod(component, "getPackageName");
                    if (name != null) pkg = name.toString();
                }
            } catch (Throwable ignored) {
                // 全部失败时按未知处理
            }
        }
        return pkg == null ? "?" : pkg;
    }

    /** ActivityRecord 是否属于 HOME 任务（仅用于诊断，不参与门控）。 */
    private static boolean isHomeRecord(Object record) {
        if (record == null || record instanceof String) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(XposedHelpers.callMethod(record, "isActivityTypeHome"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 调用方是否（当前）默认桌面。
     * 以运行时解析的 HOME 包名为准；写死包名只作为解析失败时的兜底，避免误放行任意应用。
     */
    private static boolean matchesHome(String pkg, String homePkg) {
        if (pkg == null || "?".equals(pkg)) {
            return false;
        }
        return (homePkg != null && homePkg.equals(pkg)) || LAUNCHER_PACKAGES.contains(pkg);
    }

    /** 运行时解析默认 HOME 包名：优先 getHomeActivities，其次 resolveActivity。 */
    private static String homePackage() {
        String cached = resolvedHome;
        if (cached != null) {
            return cached;
        }
        synchronized (homeLock) {
            if (resolvedHome != null) {
                return resolvedHome;
            }
            String found = resolveHomeFromSystemContext();
            if (found == null) {
                found = "?";
            }
            resolvedHome = found;
            return found;
        }
    }

    private static String resolveHomeFromSystemContext() {
        try {
            Class<?> activityThread = XposedHelpers.findClass("android.app.ActivityThread",
                    ClassLoader.getSystemClassLoader());
            Object thread = XposedHelpers.callStaticMethod(activityThread, "currentActivityThread");
            Object context = thread == null ? null : XposedHelpers.callMethod(thread, "getSystemContext");
            if (context == null) {
                return null;
            }
            try {
                List<Object> homes = new ArrayList<>();
                Object component = XposedHelpers.callMethod(context, "getHomeActivities", homes);
                String pkg = packageOfComponent(component);
                if (pkg != null) {
                    return pkg;
                }
            } catch (Throwable ignored) {
                // 落到 resolveActivity
            }
            Object pm = XposedHelpers.callMethod(context, "getPackageManager");
            android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_MAIN);
            intent.addCategory(android.content.Intent.CATEGORY_HOME);
            Object resolved = XposedHelpers.callMethod(pm, "resolveActivity", intent,
                    android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
            if (resolved != null) {
                Object info = XposedHelpers.getObjectField(resolved, "activityInfo");
                return packageOfActivityInfo(info);
            }
        } catch (Throwable ignored) {
            // 解析失败交给兜底白名单
        }
        return null;
    }

    private static String packageOfComponent(Object component) {
        if (component == null) {
            return null;
        }
        try {
            Object name = XposedHelpers.callMethod(component, "getPackageName");
            return name == null ? null : name.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 一次性诊断：把该机型上真实传进来的实参摊开，供后续按机型修正取包名路径。 */
    private static void diagnoseOnce(Object[] args) {
        if (!diagnosticDone.compareAndSet(false, true)) {
            return;
        }
        try {
            Object a0 = args.length > 0 ? args[0] : null;
            StringBuilder sb = new StringBuilder("diag argc=").append(args.length);
            sb.append(" a0=").append(a0 == null ? "null" : a0.getClass().getName());
            for (int i = 1; i < args.length; i++) {
                Object value = args[i];
                if (value == null) {
                    sb.append(" a").append(i).append("=null");
                } else if (value instanceof Integer || value instanceof Boolean || value instanceof String) {
                    sb.append(" a").append(i).append('=').append(value);
                } else {
                    sb.append(" a").append(i).append('=').append(value.getClass().getSimpleName());
                }
            }
            HookSettings.log(TAG + sb);
            HookSettings.log(TAG + "diag a0.isHome=" + isHomeRecord(a0) + " homePkg=" + homePackage());
        } catch (Throwable ignored) {
            // 诊断不允许影响主流程
        }
    }

    /** 形如 com.example.app 的包名，排除空串/随机字符串。 */
    private static boolean looksLikePackage(String value) {
        if (value == null || value.length() < 3 || value.length() > 128) {
            return false;
        }
        if (value.indexOf('.') <= 0 || value.indexOf(' ') >= 0 || value.indexOf('/') >= 0) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_';
            if (!ok) return false;
        }
        return true;
    }

    /** 同一结论只记一次，总量封顶。 */
    private static void logOnce(String message) {
        synchronized (logged) {
            if (logCount >= MAX_LOG_LINES || !logged.add(message)) {
                return;
            }
            logCount++;
        }
        HookSettings.log(TAG + message);
    }

    private static void reportFailure(AtomicBoolean failed, Throwable error) {
        if (failed.compareAndSet(false, true)) {
            HookSettings.log(TAG + "hook body failed; leaving native behaviour untouched");
            HookSettings.log(error);
        }
    }
}
