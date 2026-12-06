package io.github.c17hometoolkit;

public class RecentsTaskScalePolicyTest {
    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void assertFalse(boolean cond, String msg) {
        if (cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) {
        // Positive: stale fullscreen launch scale (~1.538x) on Niagara FallbackRecentsView in Stack mode
        assertTrue(RecentsTaskScalePolicy.shouldResetNativeScale(
                "PJZ110", "bitpit.launcher", true, true,
                false, false, false,
                1.53846f, 1.53846f, 1.0f),
                "stale NativeScaleX/Y from task launch should reset");

        // Positive: stale snapshot scale J alone should reset
        assertTrue(RecentsTaskScalePolicy.shouldResetNativeScale(
                "PJZ110", "bitpit.launcher", true, true,
                false, false, false,
                1.0f, 1.0f, 1.53846f),
                "stale snapshot scale J should reset");

        // Positive: NaN / Infinity scale should reset
        assertTrue(RecentsTaskScalePolicy.shouldResetNativeScale(
                "PJZ110", "bitpit.launcher", true, true,
                false, false, false,
                Float.NaN, 1.0f, 1.0f),
                "NaN scale should reset");
        assertTrue(RecentsTaskScalePolicy.shouldResetNativeScale(
                "PJZ110", "bitpit.launcher", true, true,
                false, false, false,
                1.0f, Float.POSITIVE_INFINITY, 1.0f),
                "Infinite scale should reset");

        // Negative: already normalized within epsilon -> no-op
        assertFalse(RecentsTaskScalePolicy.shouldResetNativeScale(
                "PJZ110", "bitpit.launcher", true, true,
                false, false, false,
                1.0f, 1.0f, 1.0f),
                "unit scales should not trigger reset");
        assertFalse(RecentsTaskScalePolicy.shouldResetNativeScale(
                "PJZ110", "bitpit.launcher", true, true,
                false, false, false,
                1.002f, 0.998f, 1.001f),
                "scales within epsilon should not trigger reset");

        // Negative: active launch animation / adjacent animation / press-drag must NOT be interrupted
        assertFalse(RecentsTaskScalePolicy.shouldResetNativeScale(
                "PJZ110", "bitpit.launcher", true, true,
                true, false, false,
                1.53846f, 1.53846f, 1.0f),
                "active launch animation must not be reset");
        assertFalse(RecentsTaskScalePolicy.shouldResetNativeScale(
                "PJZ110", "bitpit.launcher", true, true,
                false, true, false,
                1.53846f, 1.53846f, 1.0f),
                "active adjacent animation must not be reset");
        assertFalse(RecentsTaskScalePolicy.shouldResetNativeScale(
                "PJZ110", "bitpit.launcher", true, true,
                false, false, true,
                1.53846f, 1.53846f, 1.0f),
                "pressed or dragged card must not be reset");

        // Negative: non-Niagara, non-PJZ110, stock LauncherRecentsView, or flat (non-stack) mode
        assertFalse(RecentsTaskScalePolicy.shouldResetNativeScale(
                "PJZ110", "com.android.launcher", true, true,
                false, false, false,
                1.53846f, 1.53846f, 1.0f),
                "stock home must not be modified");
        assertFalse(RecentsTaskScalePolicy.shouldResetNativeScale(
                "PJZ110", "com.teslacoilsw.launcher", true, true,
                false, false, false,
                1.53846f, 1.53846f, 1.0f),
                "other third-party launcher must not be modified");
        assertFalse(RecentsTaskScalePolicy.shouldResetNativeScale(
                "OTHER", "bitpit.launcher", true, true,
                false, false, false,
                1.53846f, 1.53846f, 1.0f),
                "other model must not be modified");
        assertFalse(RecentsTaskScalePolicy.shouldResetNativeScale(
                "PJZ110", "bitpit.launcher", false, true,
                false, false, false,
                1.53846f, 1.53846f, 1.0f),
                "stock LauncherRecentsView must not be modified");
        assertFalse(RecentsTaskScalePolicy.shouldResetNativeScale(
                "PJZ110", "bitpit.launcher", true, false,
                false, false, false,
                1.53846f, 1.53846f, 1.0f),
                "flat (non-stack) mode already calls super.A() and must not be modified");

        System.out.println("RecentsTaskScalePolicyTest: ALL PASSED");
    }
}
