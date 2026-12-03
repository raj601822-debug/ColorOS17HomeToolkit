package io.github.c17launcherfix;

/** Pending dwell for one native quick-switch target. Caller serializes access. */
final class SwipeTaskPromotion {
    static final long HOLD_MS = 2500L;
    private int pendingTask = -1;
    private long since;

    boolean begin(int taskId, int rank, long now) {
        cancel();
        if (taskId < 0 || rank < 2) return false;
        pendingTask = taskId;
        since = now;
        return true;
    }

    void focusLost(int taskId) {
        if (pendingTask == taskId) cancel();
    }

    void cancel() {
        pendingTask = -1;
    }

    int finish(int focusedTask, int rank, long now, boolean eligible) {
        if (now - since < HOLD_MS) return -1;
        int taskId = pendingTask;
        cancel();
        return eligible && taskId >= 0 && taskId == focusedTask && rank >= 2 ? taskId : -1;
    }
}
