package io.github.c17launcherfix;

/** Scope of the image starting-surface guards on the verified ColorOS build. */
final class StartingSurfacePolicy {
    static final int SNAPSHOT = 1;
    static final int BITMAP = 2;
    static final int SOLID_COLOR = 3;

    private StartingSurfacePolicy() {}

    static boolean keepPlaceholderTransparent(String pkg, boolean home, boolean warm,
                                              int surfaceType, boolean ownLayer) {
        boolean knownType = surfaceType == SNAPSHOT || surfaceType == BITMAP || surfaceType == SOLID_COLOR;
        return ownLayer && hideInPublishTransaction(pkg, home, warm, knownType);
    }

    static boolean hideInPublishTransaction(String pkg, boolean home, boolean warm, boolean imageSurface) {
        return home && warm && imageSurface && NiagaraCompatPolicy.isNiagaraPackage(pkg);
    }

    static boolean skipCachedBitmapDraw(String pkg, boolean home, boolean warm,
                                        boolean bitmap, boolean ownLayer) {
        return ownLayer && hideInPublishTransaction(pkg, home, warm, bitmap);
    }
}
