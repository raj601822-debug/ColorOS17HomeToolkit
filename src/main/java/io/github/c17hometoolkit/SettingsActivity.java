package io.github.c17hometoolkit;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

public final class SettingsActivity extends Activity {
    private static final String SOURCE_URL = "https://github.com/raj601822-debug/ColorOS17HomeToolkit";
    private static final long VERIFIED_LAUNCHER_VERSION = 170050005L;
    private static final Executor RECENTS_EXECUTOR = Executors.newSingleThreadExecutor();

    private Button recentsStacked;
    private Button recentsTiled;
    private TextView recentsCurrent;
    private TextView recentsStatus;
    private View recentsStatusContainer;
    private ImageView recentsStatusIcon;
    private ProgressBar recentsProgress;
    private TextView moduleBadge;
    private TextView moduleSummary;
    private Switch logsSwitch;
    private TextView logsSummary;
    private boolean suppressLogsCallback;
    private int readGeneration;
    private boolean recentsOperationInProgress;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.settings);
        LinearLayout content = findViewById(R.id.content);
        content.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            int padding = getResources().getDimensionPixelSize(R.dimen.c17_page_padding);
            // Recompute from the base token on every inset pass; rotation can reuse this view.
            view.setPadding(padding + bars.left, padding + bars.top,
                    padding + bars.right, padding + bars.bottom);
            return insets;
        });
        recentsStacked = findViewById(R.id.recents_stacked);
        recentsTiled = findViewById(R.id.recents_tiled);
        recentsCurrent = findViewById(R.id.recents_current);
        recentsStatus = findViewById(R.id.recents_status);
        recentsStatusContainer = findViewById(R.id.recents_status_container);
        recentsStatusIcon = findViewById(R.id.recents_status_icon);
        recentsProgress = findViewById(R.id.recents_progress);
        moduleBadge = findViewById(R.id.module_badge);
        moduleSummary = findViewById(R.id.module_summary);
        recentsStacked.setOnClickListener(view -> applyRecentsStyle(RecentsStyle.STACKED));
        recentsTiled.setOnClickListener(view -> applyRecentsStyle(RecentsStyle.TILED));
        findViewById(R.id.copy_diagnostics).setOnClickListener(view -> copyDiagnostics());
        findViewById(R.id.open_source).setOnClickListener(view -> openSource());
        ((TextView) findViewById(R.id.version_line)).setText(getString(R.string.version_line, moduleVersion()));

        bindFixRow(R.id.fix_trigger_panel, R.string.always_on_trigger_panel);
        bindFixRow(R.id.fix_landscape, R.string.always_on_fix_landscape);
        bindFixRow(R.id.fix_home_surface, R.string.always_on_defer_home_surface);
        bindFixRow(R.id.fix_default_home, R.string.always_on_keep_default_home);
        bindFixRow(R.id.fix_niagara, R.string.always_on_niagara_a11y);
        bindFixRow(R.id.fix_gestures, R.string.always_on_skip_gestures);
        bindFixRow(R.id.fix_skip_buttons, R.string.always_on_skip_buttons);

        logsSwitch = findViewById(R.id.logs_switch);
        logsSummary = findViewById(R.id.logs_summary);
        logsSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (suppressLogsCallback) return;
            ModuleSettings.setLogsEnabled(this, checked);
            renderLogsState();
        });
        renderLogsState();
        updateModuleCard();
    }

    private void bindFixRow(int rowId, int textId) {
        View row = findViewById(rowId);
        TextView text = row.findViewById(R.id.fix_text);
        text.setText(textId);
        row.setContentDescription(text.getText());
        // Static information stays in normal reading order without adding focus stops.
        row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.setFocusable(false);
        text.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    @Override
    protected void onResume() {
        super.onResume();
        renderLogsState();
        updateModuleCard();
        refreshRecentsStyle();
    }

    private void renderLogsState() {
        boolean enabled = ModuleSettings.logsEnabled(this);
        suppressLogsCallback = true;
        logsSwitch.setChecked(enabled);
        suppressLogsCallback = false;
        logsSwitch.setContentDescription(getString(R.string.logs_title) + "："
                + getString(enabled ? R.string.logs_state_on : R.string.logs_state_off));
        logsSummary.setText(enabled ? R.string.logs_summary : R.string.logs_summary_off);
    }

    private void updateModuleCard() {
        PackageInfo launcher = findStockLauncher();
        if (launcher == null) {
            moduleBadge.setText(R.string.module_launcher_missing);
            moduleBadge.setTextColor(getColor(R.color.c17_warning));
            moduleBadge.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_info, 0, 0, 0);
            moduleSummary.setText(R.string.module_summary_missing);
            return;
        }
        moduleBadge.setText(R.string.module_detected);
        moduleBadge.setTextColor(getColor(R.color.c17_success));
        moduleBadge.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_check, 0, 0, 0);
        String versionName = launcher.versionName == null ? "?" : launcher.versionName;
        moduleSummary.setText(getString(R.string.module_summary, launcher.packageName,
                versionName, launcher.getLongVersionCode()));
        if (launcher.getLongVersionCode() != VERIFIED_LAUNCHER_VERSION) {
            moduleSummary.append("\n\n" + getString(R.string.module_version_mismatch,
                    versionName, launcher.getLongVersionCode()));
        }
    }

    private static final class ReadResult {
        final String style;
        final boolean readable;

        ReadResult(String style, boolean readable) {
            this.style = style;
            this.readable = readable;
        }
    }

    private void refreshRecentsStyle() {
        if (recentsOperationInProgress) return;
        int generation = ++readGeneration;
        setControlsEnabled(false);
        recentsProgress.setVisibility(View.VISIBLE);
        recentsCurrent.setText(R.string.recents_reading);
        clearSelection();
        showStatus(R.string.recents_reading, R.drawable.ic_progress, false);
        recentsStatusContainer.setVisibility(View.GONE);
        RECENTS_EXECUTOR.execute(() -> {
            ReadResult result = readRecentsStyle();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || generation != readGeneration) return;
                renderRecentsRead(result);
                recentsStatusContainer.setVisibility(result.readable ? View.GONE : View.VISIBLE);
            });
        });
    }

    private ReadResult readRecentsStyle() {
        try {
            return new ReadResult(Settings.Secure.getString(getContentResolver(), RecentsStyle.KEY), true);
        } catch (RuntimeException e) {
            return new ReadResult(null, false);
        }
    }

    private void renderRecentsRead(ReadResult result) {
        recentsProgress.setVisibility(View.GONE);
        setControlsEnabled(true);
        if (!result.readable) {
            clearSelection();
            recentsCurrent.setText(R.string.recents_read_unavailable);
            showStatus(R.string.recents_read_unavailable, R.drawable.ic_error, true);
            return;
        }
        int label = RecentsStyle.STACKED.equals(result.style) ? R.string.recents_stacked
                : RecentsStyle.TILED.equals(result.style) ? R.string.recents_tiled
                : result.style == null ? R.string.recents_default : R.string.recents_unknown;
        recentsCurrent.setText(getString(R.string.recents_current, getString(label)));
        recentsStacked.setSelected(RecentsStyle.STACKED.equals(result.style));
        recentsTiled.setSelected(RecentsStyle.TILED.equals(result.style));
        updateSelectionDescriptions();
        updateSelectionIcons();
    }

    private void applyRecentsStyle(String style) {
        if (recentsOperationInProgress) return;
        recentsOperationInProgress = true;
        readGeneration++;
        setControlsEnabled(false);
        recentsProgress.setVisibility(View.VISIBLE);
        showStatus(R.string.recents_applying, R.drawable.ic_progress, false);
        String launcher = stockLauncherPackage();
        RECENTS_EXECUTOR.execute(() -> {
            RecentsStyle.Result result = RecentsStyle.apply(style, launcher, PrivilegedShell::run);
            ReadResult read = readRecentsStyle();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                recentsOperationInProgress = false;
                renderRecentsRead(read);
                int message;
                int icon = R.drawable.ic_check;
                boolean error = false;
                switch (result) {
                    case APPLIED:
                        message = R.string.recents_applied;
                        break;
                    case RELOAD_FAILED:
                        message = R.string.recents_reload_failed;
                        icon = R.drawable.ic_info;
                        error = true;
                        break;
                    case ROOT_UNAVAILABLE:
                        message = R.string.recents_root_unavailable;
                        icon = R.drawable.ic_error;
                        error = true;
                        break;
                    case TIMED_OUT:
                        message = R.string.recents_timed_out;
                        icon = R.drawable.ic_error;
                        error = true;
                        break;
                    default:
                        message = R.string.recents_write_failed;
                        icon = R.drawable.ic_error;
                        error = true;
                }
                if (!read.readable) {
                    recentsCurrent.setText(R.string.recents_read_unavailable);
                    showStatus(message, icon, true);
                    recentsStatus.append("\n" + getString(R.string.recents_read_unavailable));
                } else {
                    showStatus(message, icon, error);
                }
            });
        });
    }

    private void showStatus(int message, int icon, boolean error) {
        recentsStatusContainer.setVisibility(View.VISIBLE);
        recentsStatusContainer.setSelected(error);
        recentsStatus.setActivated(!error);
        recentsStatus.setText(message);
        recentsStatusIcon.setImageResource(icon);
        recentsStatusIcon.setImageTintList(ColorStateList.valueOf(getColor(
                error ? R.color.c17_status_error : R.color.c17_status_success)));
        recentsStatus.setTextColor(getColor(error ? R.color.c17_error : R.color.c17_text_primary));
    }

    private void setControlsEnabled(boolean enabled) {
        recentsStacked.setEnabled(enabled);
        recentsTiled.setEnabled(enabled);
    }

    private void clearSelection() {
        recentsStacked.setSelected(false);
        recentsTiled.setSelected(false);
        updateSelectionDescriptions();
        updateSelectionIcons();
    }

    private void updateSelectionIcons() {
        int padding = getResources().getDimensionPixelSize(R.dimen.c17_button_icon_padding);
        recentsStacked.setCompoundDrawablesRelativeWithIntrinsicBounds(
                recentsStacked.isSelected() ? R.drawable.ic_check : 0, 0, 0, 0);
        recentsTiled.setCompoundDrawablesRelativeWithIntrinsicBounds(
                recentsTiled.isSelected() ? R.drawable.ic_check : 0, 0, 0, 0);
        recentsStacked.setCompoundDrawablePadding(padding);
        recentsTiled.setCompoundDrawablePadding(padding);
    }

    private void updateSelectionDescriptions() {
        recentsStacked.setContentDescription(getString(R.string.recents_stacked)
                + (recentsStacked.isSelected() ? getString(R.string.recents_selected) : ""));
        recentsTiled.setContentDescription(getString(R.string.recents_tiled)
                + (recentsTiled.isSelected() ? getString(R.string.recents_selected) : ""));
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
        String report = "ColorOS 17 Home Toolkit " + moduleVersion()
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
        clipboard.setPrimaryClip(ClipData.newPlainText("C17HomeToolkit", report));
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
