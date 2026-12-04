package io.github.c17launcherfix;

/** Policy for keeping native Panorama enabled when Niagara is the active HOME. */
final class PanoramaHomePolicy {
    static final String DOWNGRADE_KEY = "panoramic_forced_disable_state";

    private PanoramaHomePolicy() {}

    static String valueForWrite(String model, int sdk, String homePackage,
            boolean inHomeUpdate, String key, String value) {
        if (inHomeUpdate && DOWNGRADE_KEY.equals(key) && "1".equals(value)
                && NiagaraCompatPolicy.isNiagaraPackage(homePackage)
                && NiagaraCompatPolicy.matchesTargetRuntime(model, sdk)) {
            return "0";
        }
        return value;
    }
}
