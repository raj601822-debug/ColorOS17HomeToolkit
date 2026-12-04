package io.github.c17launcherfix;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;

public final class ModuleSettings {
    public static final Uri URI = Uri.parse("content://io.github.c17launcherfix.settings");
    public static final String TRIGGER_PANEL = "enable_trigger_panel";
    public static final String FIX_LANDSCAPE = "fix_landscape";
    public static final String NIAGARA_A11Y_KEEP_ALIVE = "niagara_a11y_keep_alive";
    public static final String LOGS = "logs";
    public static final String BUTTONS = "skip_buttons";
    public static final String GESTURES = "skip_gestures";
    public static final String KEEP_DEFAULT_HOME = "keep_default_home";
    public static final String DEFER_HOME_SURFACE = "defer_home_surface";

    private ModuleSettings() {}

    public static SharedPreferences preferences(Context context) {
        return context.createDeviceProtectedStorageContext()
                .getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    public static Bundle read(Context context) {
        Bundle result = new Bundle();
        result.putBoolean(TRIGGER_PANEL, true);
        result.putBoolean(FIX_LANDSCAPE, true);
        result.putBoolean(NIAGARA_A11Y_KEEP_ALIVE, true);
        result.putBoolean(LOGS, true);
        result.putBoolean(BUTTONS, true);
        result.putBoolean(GESTURES, true);
        result.putBoolean(KEEP_DEFAULT_HOME, true);
        result.putBoolean(DEFER_HOME_SURFACE, true);
        return result;
    }
}
