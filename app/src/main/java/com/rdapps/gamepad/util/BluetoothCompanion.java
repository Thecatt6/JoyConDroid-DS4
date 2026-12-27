package com.rdapps.gamepad.util;

import static com.rdapps.gamepad.log.JoyConLog.log;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import lombok.RequiredArgsConstructor;

public class BluetoothCompanion {
    private static final String TAG = BluetoothCompanion.class.getName();
    private static final String BTADDR_PATH = "/dev/btaddr";
    private static final String BTLINKMODE_PATH = "/dev/btlinkmode";
    private static volatile boolean sNativeTried;
    private static volatile boolean sNativeAvailable;
    private static volatile boolean sFileFallbackLogged;

    /** Values returned by {@link #getBluetoothLinkMode()}, matching the
     * JoyConDroidCompanion shim's /dev/btlinkmode encoding. */
    @RequiredArgsConstructor
    public enum LinkMode {
        UNKNOWN(-1),
        ACTIVE(0),
        HOLD(1),
        SNIFF(2),
        PARK(3);

        private final int code;

        static LinkMode fromCode(int code) {
            return Arrays.stream(values())
                    .filter(mode -> mode.code == code)
                    .findAny()
                    .orElse(UNKNOWN);
        }
    }

    private static native String getBluetoothAddressNative();

    private static native int getBluetoothLinkModeNative();

    private static boolean nativeAvailable() {
        if (!sNativeTried) {
            synchronized (BluetoothCompanion.class) {
                if (!sNativeTried) {
                    sNativeTried = true;
                    try {
                        System.loadLibrary("joycondroid_jni");
                        sNativeAvailable = true;
                    } catch (Throwable t) {
                        // The Companion module copies the library into the app only
                        // at boot, so after an APK update it is missing until the
                        // next reboot. The status files below are readable in pure
                        // Java (0644 plus the module's sepolicy rule), so fall back.
                        sNativeAvailable = false;
                    }
                }
            }
        }
        return sNativeAvailable;
    }

    public static String getBluetoothAddress() {
        if (nativeAvailable()) {
            try {
                String address = getBluetoothAddressNative();
                if (address != null && !address.trim().isEmpty()) {
                    return address.trim();
                }
            } catch (Throwable t) {
                log(TAG, "getBluetoothAddressNative failed", t);
            }
        }
        String fromFile = readFirstLine(BTADDR_PATH);
        return fromFile == null || fromFile.isEmpty() ? null : fromFile;
    }

    /**
     * Returns the current Bluetooth link power mode (Active/Hold/Sniff/Park)
     * as observed by JoyConDroidCompanion's Mode-Change hook, or
     * {@link LinkMode#UNKNOWN} if the module isn't installed or found
     * nothing to hook on this device.
     */
    public static LinkMode getBluetoothLinkMode() {
        if (nativeAvailable()) {
            try {
                LinkMode mode = LinkMode.fromCode(getBluetoothLinkModeNative());
                if (mode != LinkMode.UNKNOWN) {
                    return mode;
                }
            } catch (Throwable t) {
                log(TAG, "getBluetoothLinkModeNative failed", t);
            }
        }
        String value = readFirstLine(BTLINKMODE_PATH);
        if (value == null || value.isEmpty()) {
            return LinkMode.UNKNOWN;
        }
        char first = value.charAt(0);
        if (first < '0' || first > '3') {
            return LinkMode.UNKNOWN;
        }
        LinkMode mode = LinkMode.fromCode(first - '0');
        if (mode != LinkMode.UNKNOWN && !sFileFallbackLogged) {
            sFileFallbackLogged = true;
            log(TAG, "Reading " + BTLINKMODE_PATH + " directly: mode=" + mode);
        }
        return mode;
    }

    private static String readFirstLine(String path) {
        try {
            String text = new String(Files.readAllBytes(Paths.get(path)),
                    StandardCharsets.UTF_8).trim();
            int newline = text.indexOf('\n');
            return newline >= 0 ? text.substring(0, newline).trim() : text;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
