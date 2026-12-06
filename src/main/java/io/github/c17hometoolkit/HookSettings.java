package io.github.c17hometoolkit;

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
        result.putBoolean(ModuleSettings.BUTTONS, true);
        result.putBoolean(ModuleSettings.GESTURES, true);
        result.putBoolean(ModuleSettings.KEEP_DEFAULT_HOME, true);
        result.putBoolean(ModuleSettings.DEFER_HOME_SURFACE, true);
        return result;
    }

    static void initialize(Context appContext) {
        if (appContext == null) return;
        context = appContext;
        registerObserver(new Handler(Looper.getMainLooper()), false);
        // Configuration is fixed now; a missing provider (module just installed, launcher already
        // running) must not spam the launcher log with "Failed to find provider info".
        reload(true);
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

    /*
     * Every fix is permanently on. The module is meant to be install-and-forget,
     * so the settings screen exposes no toggles; a half-applied state (e.g. the
     * surface show() patch disabled while the gesture animation patch stays on)
     * only produces black or missing home surfaces.
     */
    static boolean enableTriggerPanel() {
        return true;
    }

    static boolean fixLandscape() {
        return true;
    }

    static boolean niagaraA11yKeepAlive() {
        return true;
    }

    static boolean skipButtons() {
        return true;
    }

    static boolean skipGestures() {
        return true;
    }

    static boolean deferHomeSurface() {
        return true;
    }

    static boolean keepDefaultHome() {
        return true;
    }

    /** Only the log switch is live; every other fix is intentionally hard-wired on. */
    static boolean logsEnabled() {
        return snapshot.getBoolean(ModuleSettings.LOGS, ModuleSettings.DEFAULT_LOGS);
    }

    static void log(String message) {
        if (!logsEnabled()) return;
        XposedBridge.log(message);
    }

    static void log(Throwable error) {
        if (!logsEnabled()) return;
        XposedBridge.log(error);
    }
}
