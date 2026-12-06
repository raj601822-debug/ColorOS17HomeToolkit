package io.github.c17hometoolkit;

/** Shared compatibility gate for PJZ110 ColorOS 17 (API 37) + Niagara Launcher. */
final class NiagaraCompatPolicy {
    static final String TARGET_MODEL = "PJZ110";
    static final int TARGET_SDK = 37;
    static final String NIAGARA_PACKAGE = "bitpit.launcher";
    static final String NIAGARA_HOME_CLASS = "bitpit.launcher.ui.HomeActivity";
    static final String DEFAULT_HOME_KEY = "launcher_overview_default_home_component";

    private NiagaraCompatPolicy() {}

    /**
     * Launcher-side hooks already run behind ColorOS17HomeToolkitHook.verifyLauncherVersion
     * (OplusLauncher versionCode == 170050005) and strict reflection checks, so gating on
     * model + API level avoids silently breaking on minor security-patch OTA builds.
     */
    static boolean matchesTargetRuntime(String model, int sdk) {
        return TARGET_MODEL.equals(model) && sdk == TARGET_SDK;
    }

    static boolean isNiagaraPackage(String pkg) {
        return NIAGARA_PACKAGE.equals(pkg);
    }
}
