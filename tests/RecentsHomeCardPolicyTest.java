package io.github.c17launcherfix;

public final class RecentsHomeCardPolicyTest {
    public static void main(String[] args) throws Exception {
        var policy = Class.forName("io.github.c17launcherfix.RecentsHomeCardPolicy")
                .getDeclaredMethod("exclude", boolean.class, String.class, String.class, String.class, boolean.class);
        String pkg = "bitpit.launcher";
        String home = "bitpit.launcher.ui.HomeActivity";
        check(true, policy.invoke(null, true, pkg, pkg, home, false));
        check(false, policy.invoke(null, true, pkg, pkg, "bitpit.launcher.settings.SettingsActivity", false));
        check(false, policy.invoke(null, true, pkg, pkg, home, true));
        check(false, policy.invoke(null, false, pkg, pkg, home, false));
        check(false, policy.invoke(null, true, "com.android.launcher", pkg, home, false));
        var stub = Class.forName("io.github.c17launcherfix.RecentsHomeCardPolicy")
                .getDeclaredMethod("shouldSkipHomeStub",
                        int.class, boolean.class, String.class, String.class, String.class);
        check(true, stub.invoke(null, 1, true, pkg, pkg, home));
        check(false, stub.invoke(null, 2, true, pkg, pkg, home));
        check(false, stub.invoke(null, 1, true, pkg, pkg, "bitpit.launcher.settings.SettingsActivity"));
        check(false, stub.invoke(null, 1, false, pkg, pkg, home));
        check(false, stub.invoke(null, 1, true, "com.android.launcher", pkg, home));
        var clear = Class.forName("io.github.c17launcherfix.RecentsHomeCardPolicy")
                .getDeclaredMethod("shouldClearHomeTaskOnRecentsEnd",
                        boolean.class, boolean.class, boolean.class, boolean.class,
                        String.class, String.class, String.class);
        check(true, clear.invoke(null, true, true, true, true, pkg, pkg, home));
        check(true, clear.invoke(null, false, false, true, true, pkg, pkg, home));
        check(false, clear.invoke(null, false, true, true, true, pkg, pkg, home));
        check(false, clear.invoke(null, true, false, false, true, pkg, pkg, home));
        check(false, clear.invoke(null, true, false, true, false, pkg, pkg, home));
        check(false, clear.invoke(null, true, false, true, true, pkg, pkg, "bitpit.launcher.settings.SettingsActivity"));
        System.out.println("RecentsHomeCardPolicy tests passed");
    }
    private static void check(boolean expected, Object actual) {
        if (!Boolean.valueOf(expected).equals(actual)) throw new AssertionError(actual);
    }
}
