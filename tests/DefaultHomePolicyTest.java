package io.github.c17hometoolkit;

public final class DefaultHomePolicyTest {
    public static void main(String[] args) {
        check(DefaultHomePolicy.keepRoleHolder(true, true, "com.android.launcher", "bitpit.launcher", 1),
                "keep the selected third-party HOME when the vendor chooses stock");
        check(!DefaultHomePolicy.keepRoleHolder(false, true, "com.android.launcher", "bitpit.launcher", 1),
                "switch off preserves stock behavior");
        check(!DefaultHomePolicy.keepRoleHolder(true, false, "com.android.launcher", "bitpit.launcher", 1),
                "explicit or non-HOME intents are excluded");
        check(!DefaultHomePolicy.keepRoleHolder(true, true, "com.android.launcher", "com.android.launcher", 1),
                "explicit choice of the stock launcher still works");
        check(!DefaultHomePolicy.keepRoleHolder(true, true, "com.android.launcher", null, 1),
                "missing role holder preserves normal resolution");
        check(!DefaultHomePolicy.keepRoleHolder(true, true, "com.android.launcher", "bitpit.launcher", 0),
                "role holder must have a matching exported candidate");
        check(!DefaultHomePolicy.keepRoleHolder(true, true, "com.android.launcher", "bitpit.launcher", 2),
                "ambiguous candidates preserve normal resolution");
        check(!DefaultHomePolicy.keepRoleHolder(true, true, "other.launcher", "bitpit.launcher", 1),
                "does not overwrite other non-stock decisions");
        System.out.println("DefaultHomePolicyTest passed");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
