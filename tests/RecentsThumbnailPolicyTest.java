package io.github.c17hometoolkit;

public final class RecentsThumbnailPolicyTest {
    public static void main(String[] args) {
        check(1.23738f, 1008, 1792, 0, 197.5f, 936, 1861.5f);
        check(1f, 1008, 2217, 0, .18f, 936, 2058.82f);
        check(1f, 1008, 1792, 0, 0, 936, 1664);
        check(1f, 1008, 1792, 3, 197.5f, 933, 1861.5f);
        check(1f, 1792, 1008, 0, 197.5f, 936, 1861.5f);
        check(1f, 1008, 1792, 0, 197.5f, 936, Float.NaN);
        checkBypass(true, false, true);
        checkBypass(false, false, false);
        checkBypass(true, true, false);
    }

    private static void checkBypass(boolean expected, boolean originalBypass, boolean coverApplied) {
        boolean actual = RecentsThumbnailPolicy.effectiveFloatDrawBypass(originalBypass, coverApplied);
        if (actual != expected) throw new AssertionError(actual + " != " + expected);
    }

    private static void check(float expected, int bitmapWidth, int bitmapHeight,
                              float left, float top, float right, float bottom) {
        float actual = RecentsThumbnailPolicy.coverScale(bitmapWidth, bitmapHeight, 936, 2059,
                left, top, right, bottom);
        if (Math.abs(actual - expected) > .0001f) throw new AssertionError(actual + " != " + expected);
    }
}
