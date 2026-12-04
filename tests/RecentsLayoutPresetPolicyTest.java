package io.github.c17launcherfix;

public final class RecentsLayoutPresetPolicyTest {
    public static void main(String[] args) throws Exception {
        var policy = Class.forName("io.github.c17launcherfix.RecentsLayoutPresetPolicy")
                .getDeclaredMethod("shouldRestoreStackPreset",
                        boolean.class, String.class, String.class, String.class,
                        boolean.class, boolean.class, boolean.class, boolean.class);
        String pkg = "bitpit.launcher";
        // Restores STACK when v2 is enabled, stacked style is active on PJZ110 + Niagara,
        // fallback state is eligible, preset is stuck in LINEAR, and not already animating to STACK.
        check(true, policy.invoke(null, true, "stacked", "PJZ110", pkg, true, true, false, false));
        // Skip if already STACK + IDLE with no active merge.
        check(false, policy.invoke(null, true, "stacked", "PJZ110", pkg, true, true, true, false));
        // Skip if already animating smoothly toward STACK.
        check(false, policy.invoke(null, true, "stacked", "PJZ110", pkg, true, true, false, true));
        // Skip if user selected flat Recents style.
        check(false, policy.invoke(null, true, "flat", "PJZ110", pkg, true, true, false, false));
        // Skip if stack setting reader reports false.
        check(false, policy.invoke(null, true, "stacked", "PJZ110", pkg, false, true, false, false));
        // Skip if v2 layout effect engine is disabled.
        check(false, policy.invoke(null, false, "stacked", "PJZ110", pkg, true, true, false, false));
        // Skip on non-Niagara default home (e.g. stock launcher).
        check(false, policy.invoke(null, true, "stacked", "PJZ110", "com.android.launcher", true, true, false, false));
        // Skip on non-eligible transition state (e.g. BACKGROUND_APP while dragging).
        check(false, policy.invoke(null, true, "stacked", "PJZ110", pkg, true, false, false, false));
        // Skip on other models.
        check(false, policy.invoke(null, true, "stacked", "OTHER", pkg, true, true, false, false));
        System.out.println("RecentsLayoutPresetPolicy tests passed");
    }

    private static void check(boolean expected, Object actual) {
        if (!Boolean.valueOf(expected).equals(actual)) {
            throw new AssertionError("expected " + expected + " but got " + actual);
        }
    }
}
