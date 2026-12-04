package io.github.c17launcherfix;

import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.provider.Settings;

/** Android-side wrapper for PJZ110 + Niagara runtime gating and default HOME lookup. */
final class NiagaraCompatGate {
    private NiagaraCompatGate() {}

    static boolean matchesTargetRuntime() {
        return NiagaraCompatPolicy.matchesTargetRuntime(Build.MODEL, Build.VERSION.SDK_INT);
    }

    static String readDefaultHomePackage(Context app) {
        String raw = Settings.Secure.getString(
                app.getContentResolver(), NiagaraCompatPolicy.DEFAULT_HOME_KEY);
        ComponentName home = raw == null ? null : ComponentName.unflattenFromString(raw);
        return home == null ? null : home.getPackageName();
    }

    static boolean isNiagaraDefaultHome(Context app) {
        return NiagaraCompatPolicy.isNiagaraPackage(readDefaultHomePackage(app));
    }
}
