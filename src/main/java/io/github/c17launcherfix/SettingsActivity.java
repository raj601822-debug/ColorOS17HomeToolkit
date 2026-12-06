package io.github.c17launcherfix;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

public final class SettingsActivity extends Activity {
    private static final String SOURCE_URL = "https://github.com/raj601822-debug/ColorOS17LauncherFix";
    private static final Executor RECENTS_EXECUTOR = Executors.newSingleThreadExecutor();
    private Button recentsStacked;
    private Button recentsTiled;
    private TextView recentsCurrent;
    private TextView recentsStatus;
    private TextView version;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.settings);
        LinearLayout content = findViewById(R.id.content);
        int padding = (int) (24 * getResources().getDisplayMetrics().density);
        content.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(padding + bars.left, padding + bars.top,
                    padding + bars.right, padding + bars.bottom);
            return insets;
        });
        recentsStacked = findViewById(R.id.recents_stacked);
        recentsTiled = findViewById(R.id.recents_tiled);
        recentsCurrent = findViewById(R.id.recents_current);
        recentsStatus = findViewById(R.id.recents_status);
        version = findViewById(R.id.version_line);
        recentsStacked.setOnClickListener(view -> applyRecentsStyle(RecentsStyle.STACKED));
        recentsTiled.setOnClickListener(view -> applyRecentsStyle(RecentsStyle.TILED));
        findViewById(R.id.copy_diagnostics).setOnClickListener(view -> copyDiagnostics());
        findViewById(R.id.open_source).setOnClickListener(view -> openSource());
        version.setText(getString(R.string.version_line, moduleVersion()));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshRecentsStyle();
    }

    private void refreshRecentsStyle() {
        try {
            String style = Settings.Secure.getString(getContentResolver(), RecentsStyle.KEY);
            int label = RecentsStyle.STACKED.equals(style) ? R.string.recents_stacked
                    : RecentsStyle.TILED.equals(style) ? R.string.recents_tiled
                    : style == null ? R.string.recents_default : R.string.recents_unknown;
            recentsCurrent.setText(getString(R.string.recents_current, getString(label)));
        } catch (SecurityException e) {
            recentsCurrent.setText(R.string.recents_read_unavailable);
        }
    }

    private void applyRecentsStyle(String style) {
        recentsStacked.setEnabled(false);
        recentsTiled.setEnabled(false);
        recentsStatus.setText(R.string.recents_applying);
        String launcher = stockLauncherPackage();
        RECENTS_EXECUTOR.execute(() -> {
            RecentsStyle.Result result = RecentsStyle.apply(style, launcher, PrivilegedShell::run);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                refreshRecentsStyle();
                int message;
                switch (result) {
                    case APPLIED: message = R.string.recents_applied; break;
                    case RELOAD_FAILED: message = R.string.recents_reload_failed; break;
                    case ROOT_UNAVAILABLE: message = R.string.recents_root_unavailable; break;
                    case TIMED_OUT: message = R.string.recents_timed_out; break;
                    default: message = R.string.recents_write_failed;
                }
                recentsStatus.setText(message);
                recentsStacked.setEnabled(true);
                recentsTiled.setEnabled(true);
            });
        });
    }

    /** Stock launcher package installed on this device; the first one is the reload fallback. */
    private String stockLauncherPackage() {
        PackageInfo launcher = findStockLauncher();
        return launcher != null ? launcher.packageName : RecentsStyle.LAUNCHER_PACKAGES[0];
    }

    private PackageInfo findStockLauncher() {
        for (String pkg : RecentsStyle.LAUNCHER_PACKAGES) {
            try {
                return getPackageManager().getPackageInfo(pkg, 0);
            } catch (PackageManager.NameNotFoundException | SecurityException ignored) {
                // Try the next candidate.
            }
        }
        return null;
    }

    private String readDefaultHomePackage() {
        try {
            String raw = Settings.Secure.getString(getContentResolver(),
                    NiagaraCompatPolicy.DEFAULT_HOME_KEY);
            if (raw == null) return "?";
            android.content.ComponentName home = android.content.ComponentName.unflattenFromString(raw);
            return home == null ? raw : home.getPackageName();
        } catch (SecurityException ignored) {
            return "unreadable";
        }
    }

    private String moduleVersion() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return pi.versionName + " (" + pi.getLongVersionCode() + ")";
        } catch (PackageManager.NameNotFoundException e) {
            return "?";
        }
    }

    private void copyDiagnostics() {
        String style;
        try {
            style = Settings.Secure.getString(getContentResolver(), RecentsStyle.KEY);
        } catch (SecurityException e) {
            style = "unreadable";
        }
        PackageInfo launcher = findStockLauncher();
        String launcherPackage = launcher != null ? launcher.packageName : "?";
        String launcherScope = launcher != null ? launcherPackage : "com.android.launcher / com.oppo.launcher";
        String report = "ColorOS 17 Launcher Fix " + moduleVersion()
                + "\ndevice=" + Build.MODEL + " sdk=" + Build.VERSION.SDK_INT
                + " rom=" + Build.DISPLAY
                + "\nstockLauncher=" + launcherPackage
                + " versionName=" + (launcher == null || launcher.versionName == null ? "?" : launcher.versionName)
                + " versionCode=" + (launcher == null ? "?" : Long.toString(launcher.getLongVersionCode()))
                + "\ndefaultHome=" + readDefaultHomePackage()
                + "\nrecentsStyle=" + (style == null ? "default" : style)
                + "\nrecommendedLsposedScope=" + launcherScope + " + android";
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        if (clipboard == null) {
            Toast.makeText(this, R.string.diagnostics_failed, Toast.LENGTH_LONG).show();
            return;
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("C17LauncherFix", report));
        Toast.makeText(this, R.string.diagnostics_copied, Toast.LENGTH_SHORT).show();
    }

    private void openSource() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE_URL)));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_browser, Toast.LENGTH_LONG).show();
        }
    }
}
