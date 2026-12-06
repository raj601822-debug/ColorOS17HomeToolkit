package io.github.c17hometoolkit;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;

/**
 * Runs one privileged shell command: root first, then a granted Shizuku.
 * Both paths keep the module usable when only one of them is available, and
 * never throw for "capability missing" reasons the UI cannot explain.
 */
final class PrivilegedShell {
    private static final int SHIZUKU_PERMISSION_GRANTED = 0;
    private static final long TIMEOUT_SECONDS = 30;

    private PrivilegedShell() {}

    static int run(String command) throws IOException, InterruptedException {
        try {
            return runAsRoot(command);
        } catch (IOException noRoot) {
            return runViaShizuku(command);
        }
    }

    private static int runAsRoot(String command) throws IOException, InterruptedException {
        Process process = new ProcessBuilder("su", "-c", command)
                .redirectInput(new File("/dev/null"))
                .redirectOutput(new File("/dev/null"))
                .redirectErrorStream(true)
                .start();
        try {
            return process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS) ? process.exitValue() : -1;
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    /** Shizuku is optional at runtime, so it is reached through reflection only. */
    private static int runViaShizuku(String command) throws IOException, InterruptedException {
        try {
            Class<?> shizuku = Class.forName("rikka.shizuku.Shizuku");
            if (!Boolean.TRUE.equals(shizuku.getMethod("pingBinder").invoke(null))) {
                throw new IOException("shizuku not running");
            }
            Object granted = shizuku.getMethod("checkSelfPermission").invoke(null);
            if (!(granted instanceof Integer) || (Integer) granted != SHIZUKU_PERMISSION_GRANTED) {
                throw new IOException("shizuku permission not granted");
            }
            Object binder = shizuku.getMethod("getBinder").invoke(null);
            if (binder == null) throw new IOException("shizuku binder unavailable");

            Class<?> serviceClass = Class.forName("moe.shizuku.server.IShizukuService");
            Class<?> stubClass = Class.forName("moe.shizuku.server.IShizukuService$Stub");
            Class<?> binderClass = Class.forName("android.os.IBinder");
            Object service = stubClass.getMethod("asInterface", binderClass).invoke(null, binder);
            Method newProcess = serviceClass.getMethod("newProcess",
                    String[].class, String[].class, String[].class);
            Object process = newProcess.invoke(service,
                    new String[]{"/system/bin/sh", "-c", command}, null, null);
            if (process == null) throw new IOException("shizuku process unavailable");
            // Pipes hold ~64KB; the command's output would otherwise block until the timeout.
            drainAsync(process);
            return awaitWithTimeout(process, TIMEOUT_SECONDS * 1000L);
        } catch (IOException e) {
            throw e;
        } catch (Throwable error) {
            throw new IOException("shizuku unavailable: " + error.getMessage(), error);
        }
    }

    /**
     * Shizuku's waitFor() has no timeout, so a wedged shell would hang this call forever.
     * Block on a helper thread, then destroy the remote process and report the timeout code.
     */
    private static int awaitWithTimeout(Object process, long timeoutMs) throws IOException {
        final Object[] exit = new Object[1];
        Thread wait = new Thread(() -> {
            try {
                exit[0] = process.getClass().getMethod("waitFor").invoke(process);
            } catch (Throwable ignored) {
                exit[0] = null;
            }
        }, "c17-shizuku-wait");
        wait.setDaemon(true);
        wait.start();
        try {
            wait.join(timeoutMs);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            destroyQuietly(process);
            throw new IOException("shizuku wait interrupted", interrupted);
        }
        if (wait.isAlive()) {
            destroyQuietly(process);
            return -1;
        }
        return exit[0] instanceof Integer ? (Integer) exit[0] : -1;
    }

    private static void destroyQuietly(Object process) {
        for (String name : new String[]{"destroy", "destroyForcibly"}) {
            try {
                process.getClass().getMethod(name).invoke(process);
                return;
            } catch (Throwable ignored) {
                // Older builds may expose only one of the two.
            }
        }
    }

    private static void drainAsync(Object process) {
        for (String getter : new String[]{"getInputStream", "getErrorStream"}) {
            try {
                Object stream = process.getClass().getMethod(getter).invoke(process);
                if (!(stream instanceof java.io.InputStream)) continue;
                java.io.InputStream input = (java.io.InputStream) stream;
                Thread drain = new Thread(() -> {
                    byte[] buffer = new byte[4096];
                    try {
                        while (input.read(buffer) != -1) {
                            // discard
                        }
                    } catch (Throwable ignored) {
                        // Stream closed with the process.
                    }
                }, "c17-shizuku-drain");
                drain.setDaemon(true);
                drain.start();
            } catch (Throwable ignored) {
                // Older Shizuku builds may not expose the stream; waitFor still carries the exit code.
            }
        }
    }
}
