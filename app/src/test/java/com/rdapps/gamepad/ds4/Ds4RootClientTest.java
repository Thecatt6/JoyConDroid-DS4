package com.rdapps.gamepad.ds4;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

/** Runs the client against small shell scripts in place of su and the root reader. */
public class Ds4RootClientTest {
    private static final String MAGIC = "\\000JCD4\\001";

    private static final class Recorder implements Ds4RootClient.Listener {
        final StringBuffer log = new StringBuffer();
        final CountDownLatch input = new CountDownLatch(1);
        final CountDownLatch end = new CountDownLatch(1);

        @Override public void onStatus(byte status) {
            log.append("status ").append(status).append("; ");
        }

        @Override public void onReport(Ds4Report report) {
            log.append("buttons ").append(report.buttons).append(" hat ").append(report.hat)
                    .append(" lx ").append(report.lx).append(" r2 ").append(report.r2)
                    .append("; ");
            input.countDown();
        }

        @Override public void onEnd(String reason) {
            log.append("end ").append(reason);
            end.countDown();
        }
    }

    private static String run(String... command) throws Exception {
        Recorder recorder = new Recorder();
        new Ds4RootClient(recorder, command).start();
        assertTrue(recorder.end.await(10, TimeUnit.SECONDS));
        return recorder.log.toString();
    }

    @Test public void readsMessagesAfterOtherOutput() throws Exception {
        assertEquals("status 1; buttons 4098 hat 8 lx 255 r2 7; end null", run("sh", "-c",
                "echo a warning; printf '" + MAGIC
                        + "S\\001I\\020\\002\\10\\377\\200\\200\\200\\000\\7'"));
    }

    @Test public void explainsWhyTheReaderDidNotStart() throws Exception {
        assertEquals("end " + Ds4RootClient.NO_ROOT, run("/nonexistent/su"));
        assertEquals("end " + Ds4RootClient.NO_ROOT, run("sh", "-c", "exit 1"));
        assertEquals("end not allowed", run("sh", "-c", "echo first; echo not allowed >&2"));
    }

    @Test public void closingEndsTheReader() throws Exception {
        Recorder recorder = new Recorder();
        Ds4RootClient client = new Ds4RootClient(recorder, "sh", "-c", "printf '" + MAGIC
                + "I\\000\\000\\10\\200\\200\\200\\200\\000\\000'; cat >/dev/null");
        client.start();
        assertTrue(recorder.input.await(10, TimeUnit.SECONDS));
        client.close();
        assertTrue(recorder.end.await(10, TimeUnit.SECONDS));
    }

    @Test public void commandAcceptsOnlyAnAddress() {
        String[] command = Ds4RootClient.command("/data/app/base.apk", "AA:BB:CC:00:11:22");
        assertTrue(command[2].startsWith("CLASSPATH='/data/app/base.apk' exec "));
        assertTrue(command[2].endsWith(".Ds4RootReader AA:BB:CC:00:11:22"));
        boolean refused = false;
        try {
            Ds4RootClient.command("/data/app/base.apk", "AA:BB; reboot #  ");
        } catch (IllegalArgumentException e) {
            refused = true;
        }
        assertTrue(refused);
    }
}
