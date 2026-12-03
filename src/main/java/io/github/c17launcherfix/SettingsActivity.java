package io.github.c17launcherfix;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Insets;
import android.os.Bundle;
import android.provider.Settings;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

public final class SettingsActivity extends Activity {
    private static final Executor RECENTS_EXECUTOR = Executors.newSingleThreadExecutor();
    private Button recentsStacked;
    private Button recentsTiled;
    private TextView recentsCurrent;
    private TextView recentsStatus;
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
        bind(R.id.keep_default_home, ModuleSettings.KEEP_DEFAULT_HOME, false);
        bind(R.id.promote_swipe_task, ModuleSettings.PROMOTE_SWIPE_TASK, false);
        bind(R.id.trigger_panel, ModuleSettings.TRIGGER_PANEL, true);
        bind(R.id.fix_landscape, ModuleSettings.FIX_LANDSCAPE, true);
        bind(R.id.niagara_a11y_keep_alive, ModuleSettings.NIAGARA_A11Y_KEEP_ALIVE, true);
        bind(R.id.gestures, ModuleSettings.GESTURES, false);
        bind(R.id.buttons, ModuleSettings.BUTTONS, false);
        bind(R.id.logs, ModuleSettings.LOGS, true);
        recentsStacked = findViewById(R.id.recents_stacked);
        recentsTiled = findViewById(R.id.recents_tiled);
        recentsCurrent = findViewById(R.id.recents_current);
        recentsStatus = findViewById(R.id.recents_status);
        recentsStacked.setOnClickListener(view -> applyRecentsStyle(RecentsStyle.STACKED));
        recentsTiled.setOnClickListener(view -> applyRecentsStyle(RecentsStyle.TILED));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshRecentsStyle();
        SharedPreferences prefs = ModuleSettings.preferences(this);
        ((Switch) findViewById(R.id.keep_default_home)).setChecked(prefs.getBoolean(ModuleSettings.KEEP_DEFAULT_HOME, false));
        ((Switch) findViewById(R.id.promote_swipe_task)).setChecked(prefs.getBoolean(ModuleSettings.PROMOTE_SWIPE_TASK, false));
        ((Switch) findViewById(R.id.trigger_panel)).setChecked(prefs.getBoolean(ModuleSettings.TRIGGER_PANEL, true));
        ((Switch) findViewById(R.id.fix_landscape)).setChecked(prefs.getBoolean(ModuleSettings.FIX_LANDSCAPE, true));
        ((Switch) findViewById(R.id.niagara_a11y_keep_alive)).setChecked(prefs.getBoolean(ModuleSettings.NIAGARA_A11Y_KEEP_ALIVE, true));
        ((Switch) findViewById(R.id.gestures)).setChecked(prefs.getBoolean(ModuleSettings.GESTURES, false));
        ((Switch) findViewById(R.id.buttons)).setChecked(prefs.getBoolean(ModuleSettings.BUTTONS, false));
        ((Switch) findViewById(R.id.logs)).setChecked(prefs.getBoolean(ModuleSettings.LOGS, true));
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
        RECENTS_EXECUTOR.execute(() -> {
            RecentsStyle.Result result = RecentsStyle.apply(style);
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

    private void bind(int id, String key, boolean defaultValue) {
        Switch toggle = findViewById(id);
        SharedPreferences prefs = ModuleSettings.preferences(this);
        toggle.setSaveEnabled(false);
        toggle.setChecked(prefs.getBoolean(key, defaultValue));
        boolean[] restoring = {false};
        toggle.setOnCheckedChangeListener((button, checked) -> {
            if (restoring[0] || prefs.getBoolean(key, defaultValue) == checked) return;
            if (prefs.edit().putBoolean(key, checked).commit()) {
                getContentResolver().notifyChange(ModuleSettings.URI, null);
            } else {
                prefs.edit().putBoolean(key, !checked).commit();
                restoring[0] = true;
                toggle.setChecked(!checked);
                restoring[0] = false;
                Toast.makeText(this, R.string.save_failed, Toast.LENGTH_LONG).show();
            }
        });
    }
}
