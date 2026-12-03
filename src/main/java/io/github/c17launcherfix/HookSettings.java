package io.github.c17launcherfix;

import android.content.Context;
import android.database.ContentObserver;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import de.robv.android.xposed.XposedBridge;

final class HookSettings {
    private static volatile Bundle snapshot = defaults();
    private static volatile Context context;
    private static final AtomicBoolean observerRegistered = new AtomicBoolean();
    private static final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();

    private static Bundle defaults() {
        Bundle result = new Bundle();
        result.putBoolean(ModuleSettings.TRIGGER_PANEL, true);
        result.putBoolean(ModuleSettings.FIX_LANDSCAPE, true);
        result.putBoolean(ModuleSettings.NIAGARA_A11Y_KEEP_ALIVE, true);
        result.putBoolean(ModuleSettings.LOGS, true);
        result.putBoolean(ModuleSettings.BUTTONS, false);
        result.putBoolean(ModuleSettings.GESTURES, false);
        return result;
    }

    static void initialize(Context appContext) {
        if (appContext == null) return;
        context = appContext;
        registerObserver(new Handler(Looper.getMainLooper()), false);
        reload(false);
    }

    static void initializeForSystemServer(Context sysContext, Handler bgHandler, Runnable onChange) {
        if (sysContext == null) return;
        context = sysContext;
        if (onChange != null && !listeners.contains(onChange)) {
            listeners.add(onChange);
        }
        Runnable initTask = () -> {
            registerObserver(bgHandler, true);
            reload(true);
        };
        if (bgHandler != null) {
            bgHandler.post(initTask);
        } else {
            initTask.run();
        }
    }

    private static void registerObserver(Handler handler, boolean quiet) {
        Context ctx = context;
        if (ctx == null || !observerRegistered.compareAndSet(false, true)) return;
        long token = Binder.clearCallingIdentity();
        try {
            ctx.getContentResolver().registerContentObserver(
                    ModuleSettings.URI,
                    false,
                    new ContentObserver(handler) {
                        @Override
                        public void onChange(boolean selfChange) {
                            reload(quiet);
                        }
                    });
        } catch (RuntimeException error) {
            observerRegistered.set(false);
            if (!quiet) {
                log(error);
            }
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    static boolean reload() {
        return reload(false);
    }

    static boolean reload(boolean quiet) {
        Context ctx = context;
        if (ctx == null) return false;
        long token = Binder.clearCallingIdentity();
        try {
            Bundle values = ctx.getContentResolver().call(ModuleSettings.URI, "read", null, null);
            if (values != null) {
                snapshot = values;
                notifyListeners();
                return true;
            }
        } catch (RuntimeException error) {
            if (!quiet) {
                log(error);
            }
        } finally {
            Binder.restoreCallingIdentity(token);
        }
        return false;
    }

    private static void notifyListeners() {
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (Throwable error) {
                log(error);
            }
        }
    }

    static boolean enableTriggerPanel() {
        return snapshot.getBoolean(ModuleSettings.TRIGGER_PANEL, true);
    }

    static boolean fixLandscape() {
        return snapshot.getBoolean(ModuleSettings.FIX_LANDSCAPE, true);
    }

    static boolean niagaraA11yKeepAlive() {
        return snapshot.getBoolean(ModuleSettings.NIAGARA_A11Y_KEEP_ALIVE, true);
    }

    static boolean skipButtons() {
        return snapshot.getBoolean(ModuleSettings.BUTTONS, false);
    }

    static boolean skipGestures() {
        return snapshot.getBoolean(ModuleSettings.GESTURES, false);
    }

    static boolean keepDefaultHome() {
        return snapshot.getBoolean(ModuleSettings.KEEP_DEFAULT_HOME, false);
    }

    static boolean promoteSwipeTask() {
        return snapshot.getBoolean(ModuleSettings.PROMOTE_SWIPE_TASK, false);
    }

    static void log(String message) {
        if (snapshot.getBoolean(ModuleSettings.LOGS, true)) {
            XposedBridge.log(message);
        }
    }

    static void log(Throwable error) {
        if (snapshot.getBoolean(ModuleSettings.LOGS, true)) {
            XposedBridge.log(error);
        }
    }
}
