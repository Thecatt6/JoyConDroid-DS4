package com.rdapps.gamepad.ds4;

/**
 * Decodes Linux input events of a DS4 into the same state Android's KeyEvents give. The two
 * layouts match Android's own Vendor_054c_Product_09cc*.kl files.
 */
final class EvdevDs4State {
    static final int EV_SYN = 0;
    static final int EV_KEY = 1;
    static final int EV_ABS = 3;
    static final int SYN_REPORT = 0;
    static final int SYN_DROPPED = 3;
    /** Present only if the kernel has a DualShock 4 driver; tells the two layouts apart. */
    static final int BTN_THUMBR = 0x13e;
    static final int BTN_SOUTH = 0x130;

    private static final int ABS_HAT_X = 0x10;
    private static final int ABS_HAT_Y = 0x11;

    // Report bits: square, cross, circle, triangle, L1, R1, L2, R2, share, options, L3, R3, PS.
    private static final int[] DRIVER_KEYS = {
        0x134, 0x130, 0x131, 0x133, 0x136, 0x137, 0x138, 0x139, 0x13a, 0x13b, 0x13d, 0x13e, 0x13c
    };
    private static final int[] GENERIC_KEYS = {
        0x130, 0x131, 0x132, 0x133, 0x134, 0x135, 0x136, 0x137, 0x138, 0x139, 0x13a, 0x13b, 0x13c
    };
    // Kernel axes in the order lx, ly, rx, ry, l2, r2.
    private static final int[] DRIVER_AXES = {0, 1, 3, 4, 2, 5};
    private static final int[] GENERIC_AXES = {0, 1, 2, 5, 3, 4};

    private final int[] keys;
    private final int[] axes;
    private final int[] values = new int[6];
    private int buttons;
    private int hatX;
    private int hatY;
    private boolean dropped;

    EvdevDs4State(boolean kernelDriver) {
        keys = kernelDriver ? DRIVER_KEYS : GENERIC_KEYS;
        axes = kernelDriver ? DRIVER_AXES : GENERIC_AXES;
        reset();
    }

    private void reset() {
        buttons = 0;
        hatX = 0;
        hatY = 0;
        for (int i = 0; i < values.length; i++) {
            values[i] = i < 4 ? 128 : 0;
        }
    }

    /** Returns true when a complete packet has been applied. */
    boolean event(int type, int code, int value) {
        if (type == EV_SYN) {
            if (code == SYN_DROPPED) {
                // Events were lost: release everything instead of leaving a button stuck.
                dropped = true;
                reset();
                return false;
            }
            if (code != SYN_REPORT) {
                return false;
            }
            dropped = false;
            return true;
        }
        if (dropped) {
            return false;
        }
        if (type == EV_KEY) {
            int bit = indexOf(keys, code);
            if (bit >= 0) {
                buttons = value != 0 ? buttons | (1 << bit) : buttons & ~(1 << bit);
            }
        } else if (type == EV_ABS) {
            if (code == ABS_HAT_X) {
                hatX = Integer.signum(value);
            } else if (code == ABS_HAT_Y) {
                hatY = Integer.signum(value);
            } else {
                int axis = indexOf(axes, code);
                if (axis >= 0) {
                    values[axis] = Math.max(0, Math.min(255, value));
                }
            }
        }
        return false;
    }

    /** Buttons and D-pad only; a change here must never wait for the next stick update. */
    int digital() {
        return buttons << 4 | NativeDs4State.hat(hatX, hatY);
    }

    boolean released() {
        return buttons == 0 && hatX == 0 && hatY == 0;
    }

    Ds4Report report() {
        return Ds4Report.fromNative(buttons, NativeDs4State.hat(hatX, hatY),
                values[0], values[1], values[2], values[3], values[4], values[5]);
    }

    private static int indexOf(int[] array, int value) {
        for (int i = 0; i < array.length; i++) {
            if (array[i] == value) {
                return i;
            }
        }
        return -1;
    }

    /** Reads one bit of a sysfs capability bitmap: hexadecimal longs, the highest first. */
    static boolean hasCapability(String bitmap, int bit) {
        String[] words = bitmap.trim().split("\\s+");
        int word = words.length - 1 - bit / 64;
        if (word < 0) {
            return false;
        }
        try {
            return (Long.parseUnsignedLong(words[word], 16) >>> (bit % 64) & 1) != 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
