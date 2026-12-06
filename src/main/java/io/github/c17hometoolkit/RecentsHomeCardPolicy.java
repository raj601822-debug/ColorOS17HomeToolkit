package io.github.c17hometoolkit;

final class RecentsHomeCardPolicy {
    private RecentsHomeCardPolicy() {}

    static boolean exclude(boolean homeIntent, String defaultHome, String taskPackage,
            String taskClass, boolean grouped) {
        return homeIntent && !grouped && "bitpit.launcher".equals(defaultHome)
                && "bitpit.launcher".equals(taskPackage)
                && "bitpit.launcher.ui.HomeActivity".equals(taskClass);
    }

    static boolean shouldSkipHomeStub(int taskCount, boolean homeIntent, String defaultHome,
            String taskPackage, String taskClass) {
        return taskCount == 1 && exclude(homeIntent, defaultHome, taskPackage, taskClass, false);
    }

    static boolean shouldClearHomeTaskOnRecentsEnd(boolean animSetNull, boolean hasHomeTaskView,
            boolean endTargetRecents, boolean homeIntent, String defaultHome,
            String taskPackage, String taskClass) {
        return (animSetNull || !hasHomeTaskView) && endTargetRecents
                && exclude(homeIntent, defaultHome, taskPackage, taskClass, false);
    }
}
