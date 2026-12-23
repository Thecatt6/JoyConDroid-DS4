package com.rdapps.gamepad.ds4;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * Read-only check of the two instructions that keep HID Host alive in the A53 dual-role overlay.
 *
 * <p>Offsets and values come from a53-patch/patch_dual_role.py. Any other library, an unreadable
 * file or no overlay at all is UNKNOWN: only the exact unpatched A53 code is reported as MISSING.
 */
public final class DualRolePatch {
    public enum State { PRESENT, MISSING, UNKNOWN }

    private static final File OVERLAY = new File("/dev/btlib64/libbluetooth_jni_orig.so");

    // HID Device registration: BTA_HhDisable (stock) or start HID Device directly (patched).
    static final int DISABLE_HOST_OFFSET = 0x61f65c;
    static final int DISABLE_HOST_STOCK = 0x9400b1e2;
    static final int DISABLE_HOST_PATCHED = 0x97fffe7a;
    // HID Device release: BTA_HhEnable (stock) or nop, HID Host never stopped (patched).
    static final int RESTORE_HOST_OFFSET = 0x62099c;
    static final int RESTORE_HOST_STOCK = 0x9400ad12;
    static final int RESTORE_HOST_PATCHED = 0xd503201f;

    private DualRolePatch() {
    }

    public static State probe() {
        return probe(OVERLAY);
    }

    static State probe(File library) {
        try (RandomAccessFile file = new RandomAccessFile(library, "r")) {
            int disable = instruction(file, DISABLE_HOST_OFFSET);
            int restore = instruction(file, RESTORE_HOST_OFFSET);
            if (disable == DISABLE_HOST_PATCHED && restore == RESTORE_HOST_PATCHED) {
                return State.PRESENT;
            }
            if (disable == DISABLE_HOST_STOCK && restore == RESTORE_HOST_STOCK) {
                return State.MISSING;
            }
        } catch (IOException e) {
            return State.UNKNOWN;
        }
        return State.UNKNOWN;
    }

    private static int instruction(RandomAccessFile file, int offset) throws IOException {
        file.seek(offset);
        return Integer.reverseBytes(file.readInt()); // AArch64 code is little-endian
    }
}
