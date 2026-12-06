package io.github.c17hometoolkit;

/**
 * Pure-Java decision policy for resetting stale NativeScale (MultiPropertyFactory slot 2)
 * and snapshot dismiss scale on OplusStackTaskView in ColorOS 17 Stack mode.
 *
 * <p>On ColorOS 17.5.5, launching a task from Recents animates TaskView.setScaleX/Y
 * (NativeScaleX/Y, slot 2) up to fullscreen scale (~1.54x). When the card is later reset
 * or recycled in Stack mode, OplusStackTaskView.A() skips super.A() to preserve stack
 * translationZ, leaving NativeScaleX/Y stuck at ~1.54x while Stack V2 scroll curve writes
 * only slot 3 (~0.95x). Any non-index-0 card then renders at ~1.46x behind the front card.
 */
final class RecentsTaskScalePolicy {
    static final float SCALE_EPSILON = 0.005f;

    private RecentsTaskScalePolicy() {}

    static boolean shouldResetNativeScale(
            String model,
            String defaultHomePackage,
            boolean isFallbackRecents,
            boolean isStackMode,
            boolean launchAnimRunning,
            boolean adjacentAnimRunning,
            boolean pressedOrDragged,
            float nativeScaleX,
            float nativeScaleY,
            float snapshotScale) {
        if (!NiagaraCompatPolicy.TARGET_MODEL.equals(model)) return false;
        if (!NiagaraCompatPolicy.isNiagaraPackage(defaultHomePackage)) return false;
        if (!isFallbackRecents || !isStackMode) return false;
        if (launchAnimRunning || adjacentAnimRunning || pressedOrDragged) return false;
        return needsNormalization(nativeScaleX)
                || needsNormalization(nativeScaleY)
                || needsNormalization(snapshotScale);
    }

    static boolean needsNormalization(float scale) {
        return Float.isNaN(scale)
                || Float.isInfinite(scale)
                || Math.abs(scale - 1.0f) > SCALE_EPSILON;
    }
}
