package io.github.c17launcherfix;

final class DefaultHomePolicy {
    static final String STOCK = "com.android.launcher";

    private DefaultHomePolicy() {}

    static boolean keepRoleHolder(boolean enabled, boolean implicitHome, String vendorPackage,
                                  String roleHolder, int eligibleCandidates) {
        return enabled && implicitHome && STOCK.equals(vendorPackage)
                && roleHolder != null && !roleHolder.isEmpty() && !STOCK.equals(roleHolder)
                && eligibleCandidates == 1;
    }
}
