package io.github.c17launcherfix;

public final class StartingSurfacePolicyTest {
    public static void main(String[] args) {
        expect(true, "bitpit.launcher", true, true, true, "warm Niagara Home snapshot");
        expect(false, "bitpit.launcher", true, false, true, "cold Niagara Home");
        expect(false, "bitpit.launcher", false, true, true, "Niagara settings page");
        expect(false, "tv.danmaku.bili", false, true, true, "BiliBili task snapshot");
        expect(false, "com.android.launcher", true, true, true, "stock Home");
        expect(false, "other.launcher", true, true, true, "unverified third-party Home");
        expect(false, "bitpit.launcher", true, true, false, "non-image starting surface");
        expect(false, null, true, true, true, "unknown surface owner");
        expectBitmap(true, "bitpit.launcher", true, true, true, true, "async old bitmap for warm Niagara Home");
        expectBitmap(false, "bitpit.launcher", true, true, true, false, "bitmap request does not belong to the launch owner");
        expectBitmap(false, "bitpit.launcher", false, true, true, true, "Niagara settings bitmap");
        expectBitmap(false, "bitpit.launcher", true, false, true, true, "cold Niagara Home bitmap");
        expectBitmap(false, "bitpit.launcher", true, true, false, true, "non-bitmap surface");
        expectBitmap(false, "tv.danmaku.bili", false, true, true, true, "ordinary app bitmap");
        expectAlpha(true, "bitpit.launcher", true, true, 3, true, "warm Niagara solid-color placeholder");
        expectAlpha(true, "bitpit.launcher", true, true, 2, true, "warm Niagara cached bitmap");
        expectAlpha(true, "bitpit.launcher", true, true, 1, true, "warm Niagara snapshot");
        expectAlpha(false, "bitpit.launcher", true, true, 0, true, "unknown surface type");
        expectAlpha(false, "bitpit.launcher", true, true, 2, false, "surface replaced before move completed");
        expectAlpha(false, "bitpit.launcher", true, false, 3, true, "cold Niagara splash");
        expectAlpha(false, "bitpit.launcher", false, true, 3, true, "Niagara settings splash");
        expectAlpha(false, "tv.danmaku.bili", false, true, 3, true, "ordinary app splash");
        System.out.println("StartingSurfacePolicyTest passed");
    }

    private static void expectAlpha(boolean expected, String pkg, boolean home, boolean warm,
                                    int surfaceType, boolean ownLayer, String scenario) {
        boolean actual = StartingSurfacePolicy.keepPlaceholderTransparent(pkg, home, warm, surfaceType, ownLayer);
        if (actual != expected) throw new AssertionError(scenario + ": expected " + expected + ", got " + actual);
    }

    private static void expectBitmap(boolean expected, String pkg, boolean home, boolean warm,
                                     boolean bitmap, boolean ownLayer, String scenario) {
        boolean actual = StartingSurfacePolicy.skipCachedBitmapDraw(pkg, home, warm, bitmap, ownLayer);
        if (actual != expected) throw new AssertionError(scenario + ": expected " + expected + ", got " + actual);
    }

    private static void expect(boolean expected, String pkg, boolean home, boolean warm,
                               boolean imageSurface, String scenario) {
        boolean actual = StartingSurfacePolicy.hideInPublishTransaction(pkg, home, warm, imageSurface);
        if (actual != expected) throw new AssertionError(scenario + ": expected " + expected + ", got " + actual);
    }
}
