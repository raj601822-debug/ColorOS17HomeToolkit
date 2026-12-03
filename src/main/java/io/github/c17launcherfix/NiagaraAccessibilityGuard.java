package io.github.c17launcherfix;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Binder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XposedHelpers;

/**
 * Niagara Launcher accessibility keep-alive inside system_server, inspired by Mangi-11/Eta's
 * event-driven architecture (Settings.Secure ContentObserver + package/lifecycle BroadcastReceivers +
 * exponential backoff + toggle-rebind cooldown) and upgraded with direct AccessibilityManagerService
 * crash-state recovery (clearing mCrashedServices + AccessibilityServiceInfo.crashed + triggering
 * onUserStateChangedLocked(userState, true) without Settings flicker).
 */
final class NiagaraAccessibilityGuard {
    private static final String TAG = "C17LauncherFix[a11y]: ";
    static final String TARGET_PACKAGE = "bitpit.launcher";
    static final String TARGET_CLASS = "bitpit.launcher.lock_screen.LockScreenService";
    static final ComponentName TARGET_COMPONENT = new ComponentName(TARGET_PACKAGE, TARGET_CLASS);
    private static final String BIND_A11Y_PERMISSION = "android.permission.BIND_ACCESSIBILITY_SERVICE";

    private static final long[] SETTINGS_BACKOFF_MS = {300L, 1000L, 5000L, 30000L};
    private static final long[] REBIND_DELAYS_MS = {500L, 1000L, 2000L};
    private static final long BACKOFF_RESET_MS = 60_000L;
    private static final long HEALTH_CHECK_DELAY_MS = 4_000L;
    private static final long LOG_THROTTLE_MS = 10_000L;

    private static final Uri URI_ENABLED_SERVICES =
            Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
    private static final Uri URI_A11Y_ENABLED =
            Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED);

    private static final NiagaraAccessibilityGuard INSTANCE = new NiagaraAccessibilityGuard();

    private volatile Object ams;
    private volatile Object amsLock;
    private volatile Context context;
    private HandlerThread workerThread;
    private Handler bgHandler;

    private final AtomicBoolean restoreScheduled = new AtomicBoolean();
    private final AtomicBoolean healthCheckScheduled = new AtomicBoolean();
    private final AtomicBoolean rebindInProgress = new AtomicBoolean();

    private ContentObserver settingsObserver;
    private BroadcastReceiver packageReceiver;
    private BroadcastReceiver lifecycleReceiver;
    private boolean settingsObserverRegistered;
    private boolean packageReceiverRegistered;
    private boolean lifecycleReceiverRegistered;

    private int settingsBackoffIndex;
    private long settingsLastRestoreUptime;

    private int rebindAttempts;
    private long rebindLastAttemptUptime;

    private long lastInfoLogUptime;
    private long lastWarnLogUptime;

    private enum ConnectionState {
        BOUND,
        BINDING,
        NOT_ENABLED,
        UNBOUND_OR_CRASHED,
        UNKNOWN
    }

    private NiagaraAccessibilityGuard() {}

    static NiagaraAccessibilityGuard getInstance() {
        return INSTANCE;
    }

    void onBootPhase(Object amsInstance, int phase) {
        if (amsInstance == null) return;
        this.ams = amsInstance;
        try {
            Object ctxObj = XposedHelpers.getObjectField(amsInstance, "mContext");
            Object lockObj = XposedHelpers.getObjectField(amsInstance, "mLock");
            if (ctxObj instanceof Context) {
                this.context = (Context) ctxObj;
            }
            if (lockObj != null) {
                this.amsLock = lockObj;
            }
        } catch (Throwable error) {
            logWarn("failed to inspect AccessibilityManagerService fields", error);
            return;
        }
        if (this.context == null) return;

        Handler handler = ensureWorkerHandler();
        HookSettings.initializeForSystemServer(this.context, handler, this::onModuleSettingsChanged);
        handler.post(() -> {
            HookSettings.reload(true);
            syncWatchersAndCheck("boot_phase_" + phase);
        });
    }

    void onTargetDisconnected() {
        if (!HookSettings.niagaraA11yKeepAlive()) return;
        if (this.bgHandler == null || this.context == null) return;
        if (this.rebindInProgress.get()) return;
        scheduleHealthCheck("service_disconnected", 800L);
    }

    private synchronized Handler ensureWorkerHandler() {
        if (this.bgHandler == null) {
            this.workerThread = new HandlerThread("C17NiagaraA11yGuard", Process.THREAD_PRIORITY_BACKGROUND);
            this.workerThread.setDaemon(true);
            this.workerThread.start();
            this.bgHandler = new Handler(this.workerThread.getLooper());
        }
        return this.bgHandler;
    }

    private void onModuleSettingsChanged() {
        Handler handler = this.bgHandler;
        if (handler == null) return;
        handler.post(() -> syncWatchersAndCheck("module_settings_changed"));
    }

    private void syncWatchersAndCheck(String reason) {
        Context ctx = this.context;
        if (ctx == null) return;

        boolean enabled = HookSettings.niagaraA11yKeepAlive();
        if (enabled) {
            registerWatchers(ctx);
            if (!this.rebindInProgress.get()) {
                ensureEnabledInSettings(ctx, reason);
                if (isOwnerUserUnlocked(ctx) && isTargetEnabledInSettings(ctx)) {
                    scheduleHealthCheck(reason, HEALTH_CHECK_DELAY_MS);
                }
            }
        } else {
            unregisterWatchers(ctx);
            resetSettingsBackoff();
            resetRebindBackoff();
            HookSettings.log(TAG + "Niagara accessibility keep-alive disabled (" + reason + ")");
        }
    }

    private void registerWatchers(Context ctx) {
        Handler handler = this.bgHandler;
        if (handler == null) return;
        long token = Binder.clearCallingIdentity();
        try {
            if (!this.settingsObserverRegistered) {
                if (this.settingsObserver == null) {
                    this.settingsObserver = new ContentObserver(handler) {
                        @Override
                        public void onChange(boolean selfChange) {
                            if (!HookSettings.niagaraA11yKeepAlive() || rebindInProgress.get()) return;
                            scheduleSettingsCheck("settings_observer", null);
                        }
                    };
                }
                ContentResolver cr = ctx.getContentResolver();
                cr.registerContentObserver(URI_ENABLED_SERVICES, false, this.settingsObserver);
                cr.registerContentObserver(URI_A11Y_ENABLED, false, this.settingsObserver);
                this.settingsObserverRegistered = true;
            }
            if (!this.packageReceiverRegistered) {
                if (this.packageReceiver == null) {
                    this.packageReceiver = new BroadcastReceiver() {
                        @Override
                        public void onReceive(Context c, Intent intent) {
                            if (!HookSettings.niagaraA11yKeepAlive() || intent == null) return;
                            Uri data = intent.getData();
                            String pkg = data != null ? data.getSchemeSpecificPart() : null;
                            if (!TARGET_PACKAGE.equals(pkg)) return;
                            resetRebindBackoff();
                            scheduleSettingsCheck("package_" + intent.getAction(), 500L);
                        }
                    };
                }
                IntentFilter pkgFilter = new IntentFilter();
                pkgFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
                pkgFilter.addAction(Intent.ACTION_PACKAGE_CHANGED);
                pkgFilter.addAction(Intent.ACTION_PACKAGE_REPLACED);
                pkgFilter.addDataScheme("package");
                ctx.registerReceiver(this.packageReceiver, pkgFilter, null, handler, Context.RECEIVER_NOT_EXPORTED);
                this.packageReceiverRegistered = true;
            }
            if (!this.lifecycleReceiverRegistered) {
                if (this.lifecycleReceiver == null) {
                    this.lifecycleReceiver = new BroadcastReceiver() {
                        @Override
                        public void onReceive(Context c, Intent intent) {
                            String action = intent != null ? intent.getAction() : "lifecycle";
                            if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                                    || Intent.ACTION_USER_UNLOCKED.equals(action)) {
                                HookSettings.reload(true);
                            }
                            if (!HookSettings.niagaraA11yKeepAlive()) return;
                            scheduleSettingsCheck("lifecycle_" + action, 500L);
                        }
                    };
                }
                IntentFilter lifeFilter = new IntentFilter();
                lifeFilter.addAction(Intent.ACTION_LOCKED_BOOT_COMPLETED);
                lifeFilter.addAction(Intent.ACTION_BOOT_COMPLETED);
                lifeFilter.addAction(Intent.ACTION_USER_UNLOCKED);
                lifeFilter.addAction(Intent.ACTION_USER_PRESENT);
                ctx.registerReceiver(this.lifecycleReceiver, lifeFilter, null, handler, Context.RECEIVER_NOT_EXPORTED);
                this.lifecycleReceiverRegistered = true;
            }
        } catch (Throwable error) {
            logWarn("failed to register accessibility watchers", error);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private void unregisterWatchers(Context ctx) {
        long token = Binder.clearCallingIdentity();
        try {
            if (this.settingsObserverRegistered && this.settingsObserver != null) {
                ctx.getContentResolver().unregisterContentObserver(this.settingsObserver);
                this.settingsObserverRegistered = false;
            }
            if (this.packageReceiverRegistered && this.packageReceiver != null) {
                ctx.unregisterReceiver(this.packageReceiver);
                this.packageReceiverRegistered = false;
            }
            if (this.lifecycleReceiverRegistered && this.lifecycleReceiver != null) {
                ctx.unregisterReceiver(this.lifecycleReceiver);
                this.lifecycleReceiverRegistered = false;
            }
        } catch (Throwable error) {
            logWarn("failed to unregister accessibility watchers", error);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private void scheduleSettingsCheck(String reason, Long explicitDelayMs) {
        Handler handler = this.bgHandler;
        Context ctx = this.context;
        if (handler == null || ctx == null) return;
        if (!this.restoreScheduled.compareAndSet(false, true)) return;

        long delayMs = explicitDelayMs != null ? explicitDelayMs : nextSettingsBackoffDelay();
        boolean posted = handler.postDelayed(() -> {
            this.restoreScheduled.set(false);
            if (!HookSettings.niagaraA11yKeepAlive() || this.rebindInProgress.get()) return;
            ensureEnabledInSettings(ctx, reason);
            if (isOwnerUserUnlocked(ctx) && isTargetEnabledInSettings(ctx)) {
                scheduleHealthCheck(reason, HEALTH_CHECK_DELAY_MS);
            }
        }, delayMs);
        if (!posted) {
            this.restoreScheduled.set(false);
        }
    }

    private void scheduleHealthCheck(String reason, long delayMs) {
        Handler handler = this.bgHandler;
        if (handler == null) return;
        if (!this.healthCheckScheduled.compareAndSet(false, true)) return;

        boolean posted = handler.postDelayed(() -> {
            this.healthCheckScheduled.set(false);
            if (!HookSettings.niagaraA11yKeepAlive() || this.rebindInProgress.get()) return;
            checkAndRecoverConnection(reason, true);
        }, delayMs);
        if (!posted) {
            this.healthCheckScheduled.set(false);
        }
    }

    private void ensureEnabledInSettings(Context ctx, String reason) {
        if (!HookSettings.niagaraA11yKeepAlive() || this.rebindInProgress.get()) return;
        if (!isOwnerUserUnlocked(ctx) || !isTargetServiceValid(ctx)) return;

        long token = Binder.clearCallingIdentity();
        try {
            ContentResolver cr = ctx.getContentResolver();
            String raw = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            boolean listRestored = false;
            if (!containsTargetComponent(raw)) {
                String updated = appendTargetComponent(raw);
                listRestored = Settings.Secure.putString(
                        cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, updated);
                if (!listRestored) {
                    logWarn("failed to restore enabled_accessibility_services", null);
                }
            }
            boolean masterRestored = false;
            if (Settings.Secure.getInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) {
                masterRestored = Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
                if (!masterRestored) {
                    logWarn("failed to restore accessibility_enabled", null);
                }
            }
            if (listRestored || masterRestored) {
                recordSettingsRestore();
                logInfo("restored Niagara accessibility setting (reason=" + reason
                        + ", list=" + listRestored + ", master=" + masterRestored + ")");
            }
        } catch (Throwable error) {
            logWarn("error restoring Niagara accessibility setting", error);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private void checkAndRecoverConnection(String reason, boolean allowDirectAmsRebind) {
        Context ctx = this.context;
        if (ctx == null || !HookSettings.niagaraA11yKeepAlive() || this.rebindInProgress.get()) return;
        if (!isOwnerUserUnlocked(ctx) || !isTargetServiceValid(ctx)) return;

        if (!isTargetEnabledInSettings(ctx)) {
            ensureEnabledInSettings(ctx, "health_missing_" + reason);
            if (isTargetEnabledInSettings(ctx)) {
                scheduleHealthCheck("post_setting_restore", HEALTH_CHECK_DELAY_MS);
            }
            return;
        }

        ConnectionState state = inspectAmsConnectionState();
        if (state == ConnectionState.BOUND) {
            resetRebindBackoff();
            return;
        }
        if (state == ConnectionState.BINDING) {
            // Still connecting; verify once more shortly.
            scheduleHealthCheck("binding_wait", HEALTH_CHECK_DELAY_MS);
            return;
        }
        if (state == ConnectionState.NOT_ENABLED) {
            // Settings has Niagara enabled, but AMS userState hasn't picked it up yet -> trigger toggle or direct update.
            if (allowDirectAmsRebind && tryDirectAmsRebind(reason + "_not_enabled")) {
                scheduleFollowUpToggleCheck(reason);
                return;
            }
            startToggleRebind(ctx, reason + "_not_enabled");
            return;
        }
        if (state == ConnectionState.UNBOUND_OR_CRASHED) {
            if (allowDirectAmsRebind && tryDirectAmsRebind(reason)) {
                scheduleFollowUpToggleCheck(reason);
                return;
            }
            startToggleRebind(ctx, reason);
        }
    }

    private void scheduleFollowUpToggleCheck(String reason) {
        Handler handler = this.bgHandler;
        if (handler == null) return;
        handler.postDelayed(() -> {
            if (!HookSettings.niagaraA11yKeepAlive() || this.rebindInProgress.get()) return;
            // If direct AMS rebind didn't bring Niagara to BOUND within 4s, escalate to Eta-style toggle rebind.
            checkAndRecoverConnection("verify_direct_" + reason, false);
        }, HEALTH_CHECK_DELAY_MS);
    }

    private ConnectionState inspectAmsConnectionState() {
        Object service = this.ams;
        Object lock = this.amsLock;
        if (service == null || lock == null) return ConnectionState.UNKNOWN;

        long token = Binder.clearCallingIdentity();
        try {
            synchronized (lock) {
                Object userState = XposedHelpers.callMethod(service, "getUserStateLocked", 0);
                if (userState == null) return ConnectionState.UNKNOWN;

                Map<?, ?> compMap = (Map<?, ?>) XposedHelpers.getObjectField(userState, "mComponentNameToServiceMap");
                Collection<?> boundServices = (Collection<?>) XposedHelpers.getObjectField(userState, "mBoundServices");
                Object conn = compMap != null ? compMap.get(TARGET_COMPONENT) : null;
                if (conn != null && boundServices != null && boundServices.contains(conn)) {
                    return ConnectionState.BOUND;
                }
                Set<?> binding = (Set<?>) XposedHelpers.getObjectField(userState, "mBindingServices");
                if (binding != null && binding.contains(TARGET_COMPONENT)) {
                    return ConnectionState.BINDING;
                }
                Set<?> enabled = (Set<?>) XposedHelpers.getObjectField(userState, "mEnabledServices");
                if (enabled == null || !enabled.contains(TARGET_COMPONENT)) {
                    return ConnectionState.NOT_ENABLED;
                }
                return ConnectionState.UNBOUND_OR_CRASHED;
            }
        } catch (Throwable error) {
            logWarn("failed to inspect AMS user state", error);
            return ConnectionState.UNKNOWN;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private boolean tryDirectAmsRebind(String reason) {
        Object service = this.ams;
        Object lock = this.amsLock;
        if (service == null || lock == null) return false;

        long token = Binder.clearCallingIdentity();
        boolean triggered = false;
        boolean wasCrashed = false;
        try {
            synchronized (lock) {
                Object userState = XposedHelpers.callMethod(service, "getUserStateLocked", 0);
                if (userState == null) return false;

                Map<?, ?> compMap = (Map<?, ?>) XposedHelpers.getObjectField(userState, "mComponentNameToServiceMap");
                Collection<?> boundServices = (Collection<?>) XposedHelpers.getObjectField(userState, "mBoundServices");
                Object conn = compMap != null ? compMap.get(TARGET_COMPONENT) : null;
                if (conn != null && boundServices != null && boundServices.contains(conn)) {
                    return false;
                }

                Set<?> crashed = (Set<?>) XposedHelpers.getObjectField(userState, "mCrashedServices");
                if (crashed != null) {
                    wasCrashed = crashed.remove(TARGET_COMPONENT);
                }

                @SuppressWarnings("unchecked")
                Set<ComponentName> enabled = (Set<ComponentName>) XposedHelpers.getObjectField(userState, "mEnabledServices");
                if (enabled != null && !enabled.contains(TARGET_COMPONENT)) {
                    enabled.add(TARGET_COMPONENT);
                }

                Map<?, ?> installedMap = (Map<?, ?>) XposedHelpers.getObjectField(userState, "mInstalledServicesMap");
                Object serviceInfo = installedMap != null ? installedMap.get(TARGET_COMPONENT) : null;
                if (serviceInfo != null) {
                    try {
                        XposedHelpers.setBooleanField(serviceInfo, "crashed", false);
                    } catch (Throwable ignored) {
                    }
                }

                try {
                    XposedHelpers.callMethod(service, "onUserStateChangedLocked", userState, true);
                } catch (NoSuchMethodError e) {
                    XposedHelpers.callMethod(service, "onUserStateChangedLocked", userState);
                }
                triggered = true;
            }
        } catch (Throwable error) {
            logWarn("direct AMS rebind failed", error);
            return false;
        } finally {
            Binder.restoreCallingIdentity(token);
        }

        if (triggered) {
            logInfo("direct AMS rebind triggered for Niagara LockScreenService (wasCrashed="
                    + wasCrashed + ", reason=" + reason + ")");
        }
        return triggered;
    }

    private void startToggleRebind(Context ctx, String reason) {
        long now = SystemClock.elapsedRealtime();
        if (this.rebindAttempts >= REBIND_DELAYS_MS.length) {
            if (now - this.rebindLastAttemptUptime < BACKOFF_RESET_MS) {
                logWarn("Niagara rebind attempts exhausted; cooling down for 60s", null);
                return;
            }
            this.rebindAttempts = 0;
        }
        int attempt = this.rebindAttempts + 1;
        long toggleDelay = REBIND_DELAYS_MS[this.rebindAttempts];
        this.rebindAttempts = attempt;
        this.rebindLastAttemptUptime = now;

        if (!this.rebindInProgress.compareAndSet(false, true)) return;

        long token = Binder.clearCallingIdentity();
        boolean removedOk = false;
        try {
            ContentResolver cr = ctx.getContentResolver();
            String raw = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            String withoutTarget = removeTargetComponent(raw);
            if (withoutTarget == null) {
                this.rebindInProgress.set(false);
                scheduleSettingsCheck("toggle_target_missing", 0L);
                return;
            }
            removedOk = Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, withoutTarget);
        } catch (Throwable error) {
            logWarn("failed to toggle off Niagara accessibility service", error);
        } finally {
            Binder.restoreCallingIdentity(token);
        }

        if (!removedOk) {
            this.rebindInProgress.set(false);
            return;
        }

        logInfo("starting toggle rebind for Niagara LockScreenService (reason=" + reason
                + ", attempt=" + attempt + ", delay=" + toggleDelay + "ms)");

        Handler handler = this.bgHandler;
        boolean posted = handler != null && handler.postDelayed(() -> {
            try {
                if (HookSettings.niagaraA11yKeepAlive()) {
                    long t = Binder.clearCallingIdentity();
                    try {
                        ContentResolver cr = ctx.getContentResolver();
                        String raw = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                        if (!containsTargetComponent(raw)) {
                            Settings.Secure.putString(
                                    cr,
                                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                                    appendTargetComponent(raw));
                        }
                        if (Settings.Secure.getInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) {
                            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
                        }
                    } finally {
                        Binder.restoreCallingIdentity(t);
                    }
                }
            } catch (Throwable error) {
                logWarn("failed to toggle back on Niagara accessibility service", error);
            } finally {
                this.rebindInProgress.set(false);
            }
            if (HookSettings.niagaraA11yKeepAlive()) {
                scheduleHealthCheck("post_toggle_attempt_" + attempt, HEALTH_CHECK_DELAY_MS);
            }
        }, toggleDelay);

        if (!posted) {
            this.rebindInProgress.set(false);
            scheduleSettingsCheck("toggle_schedule_failed", 0L);
        }
    }

    private boolean isOwnerUserUnlocked(Context ctx) {
        try {
            UserManager um = ctx.getSystemService(UserManager.class);
            return um != null && um.isUserUnlocked();
        } catch (RuntimeException error) {
            logWarn("failed to check owner user unlock state", error);
            return false;
        }
    }

    private boolean isTargetServiceValid(Context ctx) {
        long token = Binder.clearCallingIdentity();
        try {
            int flags = PackageManager.MATCH_DIRECT_BOOT_AWARE | PackageManager.MATCH_DIRECT_BOOT_UNAWARE;
            ServiceInfo info = ctx.getPackageManager().getServiceInfo(TARGET_COMPONENT, flags);
            return info != null
                    && info.enabled
                    && info.applicationInfo != null
                    && info.applicationInfo.enabled
                    && info.exported
                    && BIND_A11Y_PERMISSION.equals(info.permission);
        } catch (PackageManager.NameNotFoundException ignored) {
            return false;
        } catch (RuntimeException error) {
            logWarn("failed to validate Niagara LockScreenService", error);
            return false;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private boolean isTargetEnabledInSettings(Context ctx) {
        long token = Binder.clearCallingIdentity();
        try {
            ContentResolver cr = ctx.getContentResolver();
            if (Settings.Secure.getInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) {
                return false;
            }
            String raw = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return containsTargetComponent(raw);
        } catch (RuntimeException error) {
            logWarn("failed to read accessibility settings", error);
            return false;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static boolean containsTargetComponent(String raw) {
        if (raw == null || raw.isEmpty()) return false;
        String[] parts = raw.split(":");
        for (String part : parts) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) continue;
            ComponentName cn = ComponentName.unflattenFromString(trimmed);
            if (TARGET_COMPONENT.equals(cn)) {
                return true;
            }
        }
        return false;
    }

    private static String appendTargetComponent(String raw) {
        String canonical = TARGET_COMPONENT.flattenToString();
        if (raw == null || raw.trim().isEmpty()) {
            return canonical;
        }
        List<String> kept = new ArrayList<>();
        for (String part : raw.split(":")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) continue;
            ComponentName cn = ComponentName.unflattenFromString(trimmed);
            if (!TARGET_COMPONENT.equals(cn)) {
                kept.add(trimmed);
            }
        }
        kept.add(canonical);
        return String.join(":", kept);
    }

    private static String removeTargetComponent(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        boolean found = false;
        List<String> kept = new ArrayList<>();
        for (String part : raw.split(":")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) continue;
            ComponentName cn = ComponentName.unflattenFromString(trimmed);
            if (TARGET_COMPONENT.equals(cn)) {
                found = true;
            } else {
                kept.add(trimmed);
            }
        }
        if (!found) return null;
        return String.join(":", kept);
    }

    private long nextSettingsBackoffDelay() {
        long now = SystemClock.elapsedRealtime();
        if (this.settingsLastRestoreUptime > 0 && now - this.settingsLastRestoreUptime >= BACKOFF_RESET_MS) {
            this.settingsBackoffIndex = 0;
            this.settingsLastRestoreUptime = 0;
        }
        return SETTINGS_BACKOFF_MS[Math.min(this.settingsBackoffIndex, SETTINGS_BACKOFF_MS.length - 1)];
    }

    private void recordSettingsRestore() {
        long now = SystemClock.elapsedRealtime();
        if (this.settingsLastRestoreUptime > 0 && now - this.settingsLastRestoreUptime >= BACKOFF_RESET_MS) {
            this.settingsBackoffIndex = 0;
        }
        if (this.settingsBackoffIndex < SETTINGS_BACKOFF_MS.length - 1) {
            this.settingsBackoffIndex++;
        }
        this.settingsLastRestoreUptime = now;
    }

    private void resetSettingsBackoff() {
        this.settingsBackoffIndex = 0;
        this.settingsLastRestoreUptime = 0;
    }

    private void resetRebindBackoff() {
        this.rebindAttempts = 0;
        this.rebindLastAttemptUptime = 0;
    }

    private void logInfo(String message) {
        long now = SystemClock.elapsedRealtime();
        if (this.lastInfoLogUptime == 0 || now - this.lastInfoLogUptime >= LOG_THROTTLE_MS) {
            this.lastInfoLogUptime = now;
            HookSettings.log(TAG + message);
        }
    }

    private void logWarn(String message, Throwable error) {
        long now = SystemClock.elapsedRealtime();
        if (this.lastWarnLogUptime == 0 || now - this.lastWarnLogUptime >= LOG_THROTTLE_MS) {
            this.lastWarnLogUptime = now;
            HookSettings.log(TAG + message);
            if (error != null) {
                HookSettings.log(error);
            }
        }
    }
}
