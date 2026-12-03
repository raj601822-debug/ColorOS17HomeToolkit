package io.github.c17launcherfix;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserHandle;
import java.lang.reflect.Method;
import java.util.List;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Commit the existing focused task in RecentTasks, without changing foreground activities. */
final class QuickSwitchServer {
    private static final String TAG = "C17LauncherFix[quick-switch]: ";
    private static final int ACTIVITY_TYPE_STANDARD = 1;
    private static final int WINDOWING_MODE_FULLSCREEN = 1;
    private static final long MAX_EVENT_AGE_MS = 1250L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SwipeTaskPromotion dwell = new SwipeTaskPromotion();
    private final Object lock;
    private final Object atms;
    private final Object recents;
    private final Object notifications;
    private final KeyguardManager keyguard;
    private final PowerManager power;
    private final int launcherUid;
    private final Runnable commit = this::commit;
    private long lastEvent = -1;
    private long generation;
    private boolean failed;

    private QuickSwitchServer(Context context, Object atms) throws Exception {
        this.atms = atms;
        lock = XposedHelpers.getObjectField(atms, "mGlobalLock");
        recents = XposedHelpers.callMethod(atms, "getRecentTasks");
        notifications = XposedHelpers.getObjectField(recents, "mTaskNotificationController");
        keyguard = context.getSystemService(KeyguardManager.class);
        power = context.getSystemService(PowerManager.class);
        launcherUid = context.getPackageManager().getApplicationInfo(DefaultHomePolicy.STOCK, 0).uid;
        if (lock == null || recents == null || notifications == null || keyguard == null || power == null
                || !UserHandle.getUserHandleForUid(0).equals(UserHandle.getUserHandleForUid(launcherUid))) {
            throw new IllegalStateException("missing system dependencies");
        }
    }

    static void install(Context context, ClassLoader loader, Object service) throws Exception {
        QuickSwitchServer server = new QuickSwitchServer(context, service);
        Class<?> task = XposedHelpers.findClass("com.android.server.wm.Task", loader);
        XposedHelpers.findMethodExact(server.recents.getClass(), "isVisibleRecentTask", task);
        XposedHelpers.findMethodExact(server.recents.getClass(), "getRawTasks");
        XposedHelpers.findMethodExact(server.recents.getClass(), "resetFreezeTaskListReordering", task);
        XposedHelpers.findMethodExact(server.recents.getClass(), "add", task);
        Method focus = XposedHelpers.findMethodExact(server.notifications.getClass(),
                "notifyTaskFocusChanged", int.class, boolean.class);
        XC_MethodHook.Unhook focusHook = XposedBridge.hookMethod(focus, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.thisObject != server.notifications || (Boolean) param.args[1]) return;
                synchronized (server.lock) {
                    server.dwell.focusLost((Integer) param.args[0]);
                }
            }
        });
        IntentFilter filter = new IntentFilter(QuickSwitchHook.ACTION);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        try {
            context.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                        server.cancel();
                    } else if (QuickSwitchHook.ACTION.equals(intent.getAction())
                            && getSentFromUid() == server.launcherUid
                            && DefaultHomePolicy.STOCK.equals(getSentFromPackage())) {
                        server.onQuickSwitch(intent.getIntExtra(QuickSwitchHook.TASK, -1),
                                intent.getLongExtra(QuickSwitchHook.AT, -1));
                    }
                }
            }, filter, QuickSwitchHook.TRUSTED_PERMISSION, server.handler, Context.RECEIVER_EXPORTED);
        } catch (RuntimeException | Error error) {
            focusHook.unhook();
            throw error;
        }
        HookSettings.initializeForSystemServer(context, server.handler, () -> {
            if (!HookSettings.promoteSwipeTask()) server.handler.post(server::cancel);
        });
        HookSettings.log(TAG + "system receiver installed");
    }

    private void cancel() {
        synchronized (lock) {
            generation++;
            dwell.cancel();
            handler.removeCallbacks(commit);
        }
    }

    private boolean active() {
        return HookSettings.promoteSwipeTask() && power.isInteractive() && !keyguard.isKeyguardLocked();
    }

    private void onQuickSwitch(int id, long at) {
        try {
            long now = SystemClock.elapsedRealtime();
            if (id < 0 || at <= lastEvent || at > now || now - at > MAX_EVENT_AGE_MS) return;
            lastEvent = at;
            cancel();
            if (!active()) return;
            arm(id, generation, 3);
        } catch (Throwable error) {
            disable(error);
        }
    }

    private void arm(int id, long expectedGeneration, int retries) {
        synchronized (lock) {
            if (failed || expectedGeneration != generation || !HookSettings.promoteSwipeTask()) return;
            Object top = focusedLeaf();
            if (taskId(top) != id) {
                // The OEM completion callback may run just before WM reports the focus change.
                if (retries > 0) handler.postDelayed(() -> {
                    try {
                        if (active()) arm(id, expectedGeneration, retries - 1);
                    } catch (Throwable error) {
                        disable(error);
                    }
                }, 150L);
                return;
            }
            if (!eligibleForeground(top)) return;
            int rank = rank(top);
            if (dwell.begin(id, rank, SystemClock.elapsedRealtime())) {
                handler.postDelayed(commit, SwipeTaskPromotion.HOLD_MS);
                HookSettings.log(TAG + "armed task " + id + " at rank=" + rank);
            }
        }
    }

    private void commit() {
        try {
            boolean active = active();
            synchronized (lock) {
                if (failed || !active || !HookSettings.promoteSwipeTask()) {
                    dwell.cancel();
                    return;
                }
                Object top = focusedLeaf();
                if (!eligibleForeground(top)) {
                    dwell.cancel();
                    return;
                }
                int id = dwell.finish(taskId(top), rank(top), SystemClock.elapsedRealtime(), true);
                if (id < 0) return;
                // Use framework operations; do not call moveTaskToFront() or mutate the raw task list.
                if (Boolean.TRUE.equals(XposedHelpers.callMethod(recents, "isFreezeTaskListReorderingSet"))) {
                    XposedHelpers.callMethod(recents, "resetFreezeTaskListReordering", top);
                } else {
                    XposedHelpers.callMethod(recents, "add", top);
                    XposedHelpers.callMethod(notifications, "notifyTaskStackChanged");
                }
                HookSettings.log(TAG + "task " + id + " rank after dwell=" + rank(top));
            }
        } catch (Throwable error) {
            disable(error);
        }
    }

    private Object focusedLeaf() {
        Object root = XposedHelpers.callMethod(atms, "getTopDisplayFocusedRootTask");
        return root == null ? null : XposedHelpers.callMethod(root, "getTopMostTask");
    }

    private static int taskId(Object task) {
        return task == null ? -1 : XposedHelpers.getIntField(task, "mTaskId");
    }

    private boolean eligibleForeground(Object task) {
        return rankable(task) && Boolean.TRUE.equals(XposedHelpers.callMethod(task, "isLeafTask"))
                && (Integer) XposedHelpers.callMethod(task, "getDisplayId") == 0
                && (Integer) XposedHelpers.callMethod(task, "getWindowingMode") == WINDOWING_MODE_FULLSCREEN
                && XposedHelpers.getIntField(task, "mAffiliatedTaskId") == taskId(task)
                && XposedHelpers.getIntField(task, "mPrevAffiliateTaskId") == -1
                && XposedHelpers.getIntField(task, "mNextAffiliateTaskId") == -1;
    }

    private boolean rankable(Object task) {
        if (task == null || XposedHelpers.getIntField(task, "mUserId") != 0
                || (Integer) XposedHelpers.callMethod(task, "getActivityType") != ACTIVITY_TYPE_STANDARD) return false;
        Intent base = (Intent) XposedHelpers.callMethod(task, "getBaseIntent");
        return base != null && (base.getFlags() & Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS) == 0
                && Boolean.TRUE.equals(XposedHelpers.callMethod(recents, "isVisibleRecentTask", task));
    }

    private int rank(Object target) {
        int rank = 0;
        for (Object task : (List<?>) XposedHelpers.callMethod(recents, "getRawTasks")) {
            if (!rankable(task)) continue;
            if (task == target) return rank;
            rank++;
        }
        return -1;
    }

    private void disable(Throwable error) {
        synchronized (lock) {
            if (failed) return;
            failed = true;
            cancel();
        }
        HookSettings.log(TAG + "reordering disabled after error");
        HookSettings.log(error);
    }
}
