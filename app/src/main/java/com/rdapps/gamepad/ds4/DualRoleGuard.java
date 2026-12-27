package com.rdapps.gamepad.ds4;

/**
 * Recognises, from Bluetooth events alone, that Android gave up HID Host for our HID Device.
 *
 * <p>Without the dual-role patch, registering a HID Device app disables HID Host: a connected DS4
 * is dropped at once, and every later PS press reaches HID Device, which rejects gamepads. The
 * controller then cannot return to the phone until the registration is released. No Android
 * dependencies, so both stacks can be modelled in unit tests.
 */
public final class DualRoleGuard {
    /** Registration that never completes must not stay suspicious for the whole session. */
    static final long REQUEST_WINDOW_MS = 10000;
    /** Allowance for the HID Host broadcast to arrive after the registration callback. */
    static final long REGISTERED_WINDOW_MS = 3000;
    /** A single failed link can also be a flat battery, range or a stale pairing. */
    static final int MAX_REJECTED_LINKS = 2;
    /** HID Device rejects at once; longer links are real use, even if no host event was seen. */
    static final long REJECTED_LINK_MS = 15000;

    private boolean registered;
    private boolean linkUp;
    private boolean hostReached;
    private long linkUpAt;
    private long suspiciousUntil;
    private int rejectedLinks;

    public synchronized void registrationRequested(long now) {
        suspiciousUntil = now + REQUEST_WINDOW_MS;
    }

    public synchronized void registrationChanged(boolean registered, long now) {
        this.registered = registered;
        suspiciousUntil = registered ? now + REGISTERED_WINDOW_MS : 0;
        rejectedLinks = 0;
        linkUp = false;
    }

    /**
     * HID Host connection change of the DS4.
     *
     * @return true if the DS4 was dropped by our own registration
     */
    public synchronized boolean hostChanged(boolean wasConnected, boolean connected, long now) {
        if (connected) {
            hostReached = true;
            rejectedLinks = 0;
            return false;
        }
        return wasConnected && now < suspiciousUntil;
    }

    /** Radio link of the DS4 came up. */
    public synchronized void linkConnected(long now) {
        linkUp = registered;
        linkUpAt = now;
    }

    /**
     * Radio link of the DS4 went down.
     *
     * @return true if it repeatedly connected without ever reaching HID Host
     */
    public synchronized boolean linkDisconnected(long now) {
        boolean rejected = linkUp && registered && !hostReached
                && now - linkUpAt < REJECTED_LINK_MS;
        linkUp = false;
        hostReached = false;
        rejectedLinks = rejected ? rejectedLinks + 1 : 0;
        return rejectedLinks >= MAX_REJECTED_LINKS;
    }
}
