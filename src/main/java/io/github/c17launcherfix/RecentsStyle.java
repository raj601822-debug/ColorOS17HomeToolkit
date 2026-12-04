package io.github.c17launcherfix;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

final class RecentsStyle {
    static final String KEY = "key_recent_style";
    static final String STACKED = "stacked";
    static final String TILED = "tiled";
    /** Stock OplusLauncher package names; the installed one is force-stopped after the write. */
    static final String[] LAUNCHER_PACKAGES = {DefaultHomePolicy.STOCK, DefaultHomePolicy.STOCK_ALT};

    enum Result { APPLIED, INVALID_STYLE, ROOT_UNAVAILABLE, WRITE_FAILED, RELOAD_FAILED, TIMED_OUT }

    interface RootRunner {
        int run(String command) throws IOException, InterruptedException;
    }

    private RecentsStyle() {}

    static boolean shouldEnableStackSupport(String style, String model, String homePackage) {
        return STACKED.equals(style) && "PJZ110".equals(model) && "bitpit.launcher".equals(homePackage);
    }

    static Result apply(String style) {
        return apply(style, LAUNCHER_PACKAGES[0], RecentsStyle::runAsRoot);
    }

    static Result apply(String style, RootRunner runner) {
        return apply(style, LAUNCHER_PACKAGES[0], runner);
    }

    static Result apply(String style, String launcherPackage, RootRunner runner) {
        if (!STACKED.equals(style) && !TILED.equals(style)) return Result.INVALID_STYLE;
        // Only whitelisted stock launcher packages may reach the shell command below.
        String launcher = isLauncherPackage(launcherPackage) ? launcherPackage : LAUNCHER_PACKAGES[0];
        // Resolve one user for the whole operation; never change another device user's settings.
        String command = "user=$(/system/bin/am get-current-user) || exit 71; "
                + "case \"$user\" in ''|*[!0-9]*) exit 71;; esac; "
                + "/system/bin/settings --user \"$user\" put secure " + KEY + " " + style + " || exit 71; "
                + "[ \"$(/system/bin/settings --user \"$user\" get secure " + KEY + ")\" = " + style + " ] || exit 71; "
                + "/system/bin/am force-stop --user \"$user\" " + launcher + " || exit 72; exit 0";
        try {
            switch (runner.run(command)) {
                case 0: return Result.APPLIED;
                case 71: return Result.WRITE_FAILED;
                case 72: return Result.RELOAD_FAILED;
                case -1: return Result.TIMED_OUT;
                default: return Result.ROOT_UNAVAILABLE;
            }
        } catch (IOException e) {
            return Result.ROOT_UNAVAILABLE;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.TIMED_OUT;
        }
    }

    private static boolean isLauncherPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        for (String candidate : LAUNCHER_PACKAGES) {
            if (candidate.equals(pkg)) return true;
        }
        return false;
    }

    private static int runAsRoot(String command) throws IOException, InterruptedException {
        File nullDevice = new File("/dev/null");
        Process process = new ProcessBuilder("su", "-c", command)
                .redirectInput(nullDevice)
                .redirectOutput(nullDevice)
                .redirectErrorStream(true)
                .start();
        try {
            return process.waitFor(30, TimeUnit.SECONDS) ? process.exitValue() : -1;
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
