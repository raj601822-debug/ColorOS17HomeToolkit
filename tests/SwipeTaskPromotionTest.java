package io.github.c17launcherfix;

public final class SwipeTaskPromotionTest {
    public static void main(String[] args) {
        SwipeTaskPromotion p = new SwipeTaskPromotion();
        for (int rank : new int[]{-1, 0, 1}) {
            p.begin(10, rank, 100);
            check(p.finish(10, rank, 2700, true) == -1, "unknown and first two ranks stay native");
        }
        p.begin(30, 2, 100);
        check(p.finish(30, 2, 2599, true) == -1, "no promotion before 2.5 seconds");
        check(p.finish(30, 2, 2600, true) == 30, "third task promotes after continuous dwell");
        check(p.finish(30, 2, 2700, true) == -1, "promotion is one-shot");

        p.begin(40, 3, 0);
        p.focusLost(44);
        check(p.finish(40, 3, 2500, true) == 40, "an unrelated task losing focus does not cancel");
        p.begin(40, 3, 0);
        p.focusLost(40);
        check(p.finish(40, 3, 2500, true) == -1, "leaving and returning is not continuous dwell");
        p.begin(40, 3, 0);
        check(p.finish(41, 3, 2500, true) == -1, "never pull another task to front");
        p.begin(40, 3, 0);
        check(p.finish(40, 3, 2500, false) == -1, "disabled/locked does not commit");
        p.begin(40, 3, 0);
        check(p.finish(40, 1, 2500, true) == -1, "do not reorder if stock already brought it forward");
        p.begin(40, 3, 0);
        p.begin(50, 4, 200);
        check(p.finish(50, 4, 2500, true) == -1, "new swipe restarts dwell");
        check(p.finish(50, 4, 2700, true) == 50, "only new target can commit");
        p.begin(61, 4, 0);
        p.cancel();
        check(p.finish(61, 4, 2500, true) == -1, "new gesture or screen off cancels pending dwell");
        System.out.println("SwipeTaskPromotionTest passed");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
