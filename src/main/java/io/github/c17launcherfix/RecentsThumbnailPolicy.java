package io.github.c17launcherfix;

final class RecentsThumbnailPolicy {
    private RecentsThumbnailPolicy() {}

    static float coverScale(int bitmapWidth, int bitmapHeight, int width, int height,
                            float left, float top, float right, float bottom) {
        // Only the observed portrait 16:9 capture, fitted to the full card width
        // and vertically centered inside a taller portrait card.
        if (bitmapWidth <= 0 || bitmapHeight <= bitmapWidth || width <= 0 || height <= width
                || Math.abs(bitmapWidth - bitmapHeight * (9f / 16f)) > 2f
                || !(Math.abs(left) <= 1f && Math.abs(right - width) <= 1f
                && top >= 2f && Math.abs(top - (height - bottom)) <= 1f)) return 1f;
        float scale = height / (bottom - top);
        return scale > 1f && scale <= 1.30f ? scale : 1f;
    }

    static boolean effectiveFloatDrawBypass(boolean originalBypass, boolean coverApplied) {
        return coverApplied || originalBypass;
    }
}
