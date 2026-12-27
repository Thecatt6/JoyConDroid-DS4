package com.rdapps.gamepad.ds4;

import android.os.Build;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Asks the A53 root module to put the dual-role patch back. The module restarts Bluetooth,
 * not the phone. Besides this fixed command, only {@link Ds4RootReader} runs as root.
 */
public final class DualRoleRepair {
    private static final String SCRIPT =
            "/data/adb/modules/jcd_ds4_dual_role_a53/jcd-overlay.sh";
    private static final String FINGERPRINT = "samsung/a53xnaeea/a53x:16/"
            + "BP2A.250605.031.A3/A536BXXSPGZK2:user/release-keys";
    // The script itself waits for a repair already running and for two radio changes.
    private static final long TIMEOUT_SECONDS = 240;

    private DualRoleRepair() {
    }

    public static boolean isSupported() {
        return FINGERPRINT.equals(Build.FINGERPRINT);
    }

    /** Blocks until the repair ends. Returns null if the patch is active, else the reason. */
    public static String run() {
        return run(TIMEOUT_SECONDS, "su", "-c", "sh " + SCRIPT + " repair");
    }

    static String run(long timeoutSeconds, String... command) {
        Process process;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
        } catch (IOException e) {
            return "root not granted; allow JoyConDroid in KernelSU > Superuser";
        }
        try {
            process.getOutputStream().close();
            // Drain concurrently: reading only after waitFor deadlocks once the
            // script fills the pipe buffer (64 KiB) while still running.
            AtomicReference<String> lastLine = new AtomicReference<>("");
            Thread drain = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(process.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (!line.trim().isEmpty()) {
                            lastLine.set(line.trim());
                        }
                    }
                } catch (IOException ignored) {
                    // Process ended; the exit code below decides the result.
                }
            }, "jcd-repair-output");
            drain.start();
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                return "patch module did not answer";
            }
            drain.join(2000);
            String last = lastLine.get();
            if (process.exitValue() == 0) {
                return null;
            }
            if (last.contains(SCRIPT)) {
                return "patch module missing or older than 0.2.0";
            }
            return last.isEmpty() ? "root request refused" : last;
        } catch (IOException e) {
            return "patch module: " + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        } finally {
            process.destroy();
        }
    }
}
