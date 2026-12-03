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
    public static final String PROMOTE_SWIPE_TASK = "promote_swipe_task";

    private ModuleSettings() {}

    public static SharedPreferences preferences(Context context) {
        return context.createDeviceProtectedStorageContext()
                .getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    public static Bundle read(Context context) {
        SharedPreferences prefs = preferences(context);
        Bundle result = new Bundle();
        result.putBoolean(TRIGGER_PANEL, prefs.getBoolean(TRIGGER_PANEL, true));
        result.putBoolean(FIX_LANDSCAPE, prefs.getBoolean(FIX_LANDSCAPE, true));
        result.putBoolean(NIAGARA_A11Y_KEEP_ALIVE, prefs.getBoolean(NIAGARA_A11Y_KEEP_ALIVE, true));
        result.putBoolean(LOGS, prefs.getBoolean(LOGS, true));
        result.putBoolean(BUTTONS, prefs.getBoolean(BUTTONS, false));
        result.putBoolean(GESTURES, prefs.getBoolean(GESTURES, false));
        result.putBoolean(KEEP_DEFAULT_HOME, prefs.getBoolean(KEEP_DEFAULT_HOME, false));
        result.putBoolean(PROMOTE_SWIPE_TASK, prefs.getBoolean(PROMOTE_SWIPE_TASK, false));
        return result;
    }
}
