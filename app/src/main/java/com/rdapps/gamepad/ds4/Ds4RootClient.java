package com.rdapps.gamepad.ds4;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;

/** Runs {@link Ds4RootReader} as root and passes on what it reads. Calls back on its own thread. */
final class Ds4RootClient implements AutoCloseable {
    /** The reason given when su itself is missing, which is how KernelSU refuses an app. */
    static final String NO_ROOT = "root not granted";

    interface Listener {
        void onStatus(byte status);

        void onReport(Ds4Report report);

        /** Always the last call. The reason is null if the reader had started. */
        void onEnd(String reason);
    }

    private final Listener listener;
    private final String[] command;
    private Process process;
    private boolean closed;

    Ds4RootClient(Listener listener, String... command) {
        this.listener = listener;
        this.command = command;
    }

    static String[] command(String apk, String address) {
        if (!address.matches("[0-9A-Fa-f:]{17}") || apk.indexOf('\'') >= 0) {
            throw new IllegalArgumentException("Unexpected address or APK path");
        }
        String reader = "CLASSPATH='" + apk + "' exec /system/bin/app_process "
                + "-Djava.class.path='" + apk + "' /system/bin "
                + "--nice-name=jcd_ds4_input " + Ds4RootReader.class.getName() + " " + address;
        return new String[]{"su", "-c", reader};
    }

    void start() {
        new Thread(this::run, "jcd-ds4-root").start();
    }

    private void run() {
        String reason = null;
        try {
            reason = follow();
        } catch (IOException e) {
            // The reader ended while a message was on its way.
        }
        close();
        listener.onEnd(reason);
    }

    private String follow() throws IOException {
        Process started;
        try {
            started = startProcess();
        } catch (IOException e) {
            return NO_ROOT;
        }
        synchronized (this) {
            process = started;
            if (closed) {
                stop();
            }
        }
        try (DataInputStream in = new DataInputStream(
                new BufferedInputStream(started.getInputStream()))) {
            StringBuilder output = new StringBuilder();
            if (!Ds4RootProtocol.awaitMagic(in, output)) {
                String text = output.toString().trim();
                return text.isEmpty() ? NO_ROOT : text.substring(text.lastIndexOf('\n') + 1);
            }
            while (true) {
                int type = in.read();
                if (type == Ds4RootProtocol.STATUS) {
                    listener.onStatus(in.readByte());
                } else if (type == Ds4RootProtocol.INPUT) {
                    listener.onReport(Ds4RootProtocol.readInput(in));
                } else if (type < 0) {
                    return null;
                } else {
                    throw new EOFException("Unexpected message " + type);
                }
            }
        }
    }

    private Process startProcess() throws IOException {
        try {
            return new ProcessBuilder(command).redirectErrorStream(true).start();
        } catch (IOException e) {
            if (!"su".equals(command[0])) {
                throw e;
            }
            // KernelSU has installed su in different directories across releases.
            for (String path : new String[]{"/system/bin/su", "/system/xbin/su"}) {
                try {
                    String[] resolved = command.clone();
                    resolved[0] = path;
                    return new ProcessBuilder(resolved).redirectErrorStream(true).start();
                } catch (IOException ignored) {
                    // Try the next location.
                }
            }
            throw e;
        }
    }

    /** Ends the reader, which gives the DS4 back to Android. */
    @Override
    public synchronized void close() {
        closed = true;
        stop();
    }

    // The app cannot signal a root process; the reader ends when its input is closed.
    private void stop() {
        if (process != null) {
            try {
                process.getOutputStream().close();
            } catch (IOException e) {
                // Already ended.
            }
            // Also ends a su still waiting for its root prompt. After exec the reader
            // is this same process, so destroying it releases the DS4 immediately.
            process.destroy();
        }
    }
}
