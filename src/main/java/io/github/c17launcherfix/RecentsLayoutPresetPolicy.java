package io.github.c17launcherfix;

final class RecentsLayoutPresetPolicy {
    private RecentsLayoutPresetPolicy() {}

    static boolean shouldRestoreStackPreset(
            boolean v2Enabled,
            String style,
            String model,
            String homePackage,
            boolean stackedActive,
            boolean targetStateEligible,
            boolean alreadyStackAndIdle,
            boolean animatingToStack) {
        return v2Enabled
                && stackedActive
                && targetStateEligible
                && !alreadyStackAndIdle
                && !animatingToStack
                && RecentsStyle.shouldEnableStackSupport(style, model, homePackage);
    }
}
