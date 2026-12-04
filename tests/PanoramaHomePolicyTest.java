package io.github.c17launcherfix;

import java.lang.reflect.Method;

public final class PanoramaHomePolicyTest {
    private static final String HOME = "bitpit.launcher";
    private static final String KEY = "panoramic_forced_disable_state";

    public static void main(String[] args) throws Exception {
        Class<?> policy;
        try {
            policy = Class.forName("io.github.c17launcherfix.PanoramaHomePolicy");
        } catch (ClassNotFoundException absent) {
            throw new AssertionError("Niagara's tested HOME update still writes the Panorama downgrade flag", absent);
        }
        Method write = policy.getDeclaredMethod("valueForWrite", String.class, int.class,
                String.class, boolean.class, String.class, String.class);
        expect("0", write, "PJZ110", 37, HOME, true, KEY, "1");
        expect("1", write, "PJZ110", 37, HOME, false, KEY, "1");
        expect("1", write, "PJZ110", 37, HOME, true, "key_recent_style", "1");
        expect("0", write, "PJZ110", 37, HOME, true, KEY, "0");
        expect(null, write, "PJZ110", 37, HOME, true, KEY, null);
        expect("1", write, "PJZ110", 37, "com.android.launcher", true, KEY, "1");
        expect("1", write, "PJZ110", 37, "other.launcher", true, KEY, "1");
        expect("1", write, "PJZ110", 37, null, true, KEY, "1");
        expect("1", write, "PJZ110", 36, HOME, true, KEY, "1");
        expect("1", write, "other-model", 37, HOME, true, KEY, "1");
        System.out.println("PanoramaHomePolicy tests passed");
    }

    private static void expect(String expected, Method method, Object... args) throws Exception {
        Object actual = method.invoke(null, args);
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(java.util.Arrays.toString(args) + ": expected " + expected + ", got " + actual);
        }
    }
}
