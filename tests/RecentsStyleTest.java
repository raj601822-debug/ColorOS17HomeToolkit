package io.github.c17launcherfix;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public final class RecentsStyleTest {
    private static void expect(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }

    public static void main(String[] args) {
        try {
            Class.forName("io.github.c17launcherfix.RecentsStyle");
        } catch (ClassNotFoundException e) {
            throw new AssertionError("Recent style support is missing", e);
        }
        for (String style : List.of("stacked", "tiled")) {
            List<String> commands = new ArrayList<>();
            expect(RecentsStyle.Result.APPLIED, RecentsStyle.apply(style, command -> {
                commands.add(command);
                return 0;
            }));
            expect(1, commands.size());
            String command = commands.get(0);
            int write = command.indexOf("settings --user \"$user\" put secure key_recent_style " + style);
            int read = command.indexOf("settings --user \"$user\" get secure key_recent_style");
            int stop = command.indexOf("am force-stop --user \"$user\" com.android.launcher");
            expect(true, write >= 0 && write < read && read < stop);
        }
        expect(RecentsStyle.Result.INVALID_STYLE, RecentsStyle.apply("stacked; unexpected", command -> {
            throw new AssertionError("Unrecognized styles must never start a shell");
        }));
        List<String> altCommands = new ArrayList<>();
        expect(RecentsStyle.Result.APPLIED, RecentsStyle.apply("tiled", "com.oppo.launcher", command -> {
            altCommands.add(command);
            return 0;
        }));
        expect(true, altCommands.get(0).contains("am force-stop --user \"$user\" com.oppo.launcher"));
        expect(false, altCommands.get(0).contains("com.android.launcher"));
        expect(RecentsStyle.Result.ROOT_UNAVAILABLE, RecentsStyle.apply("stacked", command -> 1));
        expect(RecentsStyle.Result.ROOT_UNAVAILABLE, RecentsStyle.apply("stacked", command -> {
            throw new IOException("su unavailable");
        }));
        expect(RecentsStyle.Result.WRITE_FAILED, RecentsStyle.apply("stacked", command -> 71));
        expect(RecentsStyle.Result.RELOAD_FAILED, RecentsStyle.apply("stacked", command -> 72));
        expect(RecentsStyle.Result.TIMED_OUT, RecentsStyle.apply("stacked", command -> -1));
        expect(true, RecentsStyle.shouldEnableStackSupport("stacked", "PJZ110", "bitpit.launcher"));
        expect(false, RecentsStyle.shouldEnableStackSupport("tiled", "PJZ110", "bitpit.launcher"));
        expect(false, RecentsStyle.shouldEnableStackSupport(null, "PJZ110", "bitpit.launcher"));
        expect(false, RecentsStyle.shouldEnableStackSupport("stacked", "PJZ110", "com.android.launcher"));
        expect(false, RecentsStyle.shouldEnableStackSupport("stacked", "PJZ110", null));
        expect(false, RecentsStyle.shouldEnableStackSupport("stacked", "another-model", "bitpit.launcher"));
        System.out.println("RecentsStyle tests passed");
    }
}
