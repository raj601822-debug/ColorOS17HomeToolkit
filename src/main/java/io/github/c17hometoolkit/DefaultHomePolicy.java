package io.github.c17hometoolkit;

final class DefaultHomePolicy {
    /** Stock OplusLauncher package names seen across ColorOS builds. */
    static final String STOCK = "com.android.launcher";
    static final String STOCK_ALT = "com.oppo.launcher";

    private DefaultHomePolicy() {}

    static boolean isStock(String packageName) {
        return STOCK.equals(packageName) || STOCK_ALT.equals(packageName);
    }

    static boolean keepRoleHolder(boolean enabled, boolean implicitHome, String vendorPackage,
                                  String roleHolder, int eligibleCandidates) {
        return enabled && implicitHome && isStock(vendorPackage)
                && roleHolder != null && !roleHolder.isEmpty() && !isStock(roleHolder)
                && eligibleCandidates == 1;
    }
}
