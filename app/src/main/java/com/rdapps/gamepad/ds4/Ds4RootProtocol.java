package com.rdapps.gamepad.ds4;

import java.io.DataInputStream;
import java.io.IOException;

/** Messages from the root reader to the app, over its standard output. */
final class Ds4RootProtocol {
    static final byte STATUS = 'S';
    static final byte INPUT = 'I';

    /** The reader works, but no DS4 is connected to the phone. */
    static final byte WAITING = 0;
    /** The DS4 is read exclusively; Android gets none of its events. */
    static final byte CAPTURING = 1;
    /** The DS4 is there, but another program holds it. */
    static final byte BUSY = 2;
    /** Taking the DS4 exclusively was refused (EVIOCGRAB); the reader is ending. */
    static final byte GRAB_FAILED = 3;

    private static final byte[] MAGIC = {0, 'J', 'C', 'D', '4', 1};

    private Ds4RootProtocol() {
    }

    static byte[] magic() {
        return MAGIC.clone();
    }

    static byte[] status(byte status) {
        return new byte[]{STATUS, status};
    }

    static byte[] input(Ds4Report report) {
        return new byte[]{INPUT, (byte) (report.buttons >> 8), (byte) report.buttons,
            (byte) report.hat, (byte) report.lx, (byte) report.ly, (byte) report.rx,
            (byte) report.ry, (byte) report.l2, (byte) report.r2};
    }

    static Ds4Report readInput(DataInputStream in) throws IOException {
        int buttons = in.readUnsignedShort();
        return Ds4Report.fromNative(buttons, in.readUnsignedByte(), in.readUnsignedByte(),
                in.readUnsignedByte(), in.readUnsignedByte(), in.readUnsignedByte(),
                in.readUnsignedByte(), in.readUnsignedByte());
    }

    /**
     * Skips what su prints before the reader starts.
     *
     * @param output receives the skipped text, which is the reason if the reader never starts
     * @return false if the output ended first
     */
    static boolean awaitMagic(DataInputStream in, StringBuilder output) throws IOException {
        int matched = 0;
        int next;
        while ((next = in.read()) >= 0) {
            // The first byte occurs only once in MAGIC, so a mismatch can restart there.
            if (next == MAGIC[matched]) {
                if (++matched == MAGIC.length) {
                    return true;
                }
            } else {
                matched = next == MAGIC[0] ? 1 : 0;
                if (output.length() < 2000 && next != 0) {
                    output.append((char) next);
                }
            }
        }
        return false;
    }
}
