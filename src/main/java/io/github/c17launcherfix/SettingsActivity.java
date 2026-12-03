package io.github.c17launcherfix;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Insets;
import android.os.Bundle;
import android.view.WindowInsets;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.Toast;

public final class SettingsActivity extends Activity {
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
        bind(R.id.trigger_panel, ModuleSettings.TRIGGER_PANEL, true);
        bind(R.id.fix_landscape, ModuleSettings.FIX_LANDSCAPE, true);
        bind(R.id.niagara_a11y_keep_alive, ModuleSettings.NIAGARA_A11Y_KEEP_ALIVE, true);
        bind(R.id.gestures, ModuleSettings.GESTURES, false);
        bind(R.id.buttons, ModuleSettings.BUTTONS, false);
        bind(R.id.logs, ModuleSettings.LOGS, true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        SharedPreferences prefs = ModuleSettings.preferences(this);
        ((Switch) findViewById(R.id.trigger_panel)).setChecked(prefs.getBoolean(ModuleSettings.TRIGGER_PANEL, true));
        ((Switch) findViewById(R.id.fix_landscape)).setChecked(prefs.getBoolean(ModuleSettings.FIX_LANDSCAPE, true));
        ((Switch) findViewById(R.id.niagara_a11y_keep_alive)).setChecked(prefs.getBoolean(ModuleSettings.NIAGARA_A11Y_KEEP_ALIVE, true));
        ((Switch) findViewById(R.id.gestures)).setChecked(prefs.getBoolean(ModuleSettings.GESTURES, false));
        ((Switch) findViewById(R.id.buttons)).setChecked(prefs.getBoolean(ModuleSettings.BUTTONS, false));
        ((Switch) findViewById(R.id.logs)).setChecked(prefs.getBoolean(ModuleSettings.LOGS, true));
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
