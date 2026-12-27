package com.rdapps.gamepad.ds4;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DualRoleGuardTest {
    private final DualRoleGuard guard = new DualRoleGuard();

    @Test public void registrationDropsConnectedController() {
        guard.registrationRequested(1000);
        // Stock Android closes HID Host before it reports HID Device as registered.
        assertTrue(guard.hostChanged(true, false, 1100));
        guard.registrationChanged(true, 1200);
        // The same broadcast can also be delivered just after the callback.
        assertTrue(guard.hostChanged(true, false, 1300));
        // DISCONNECTING -> DISCONNECTED is not a second loss.
        assertFalse(guard.hostChanged(false, false, 1300));
    }

    @Test public void laterDisconnectIsNotBlamedOnRegistration() {
        guard.registrationRequested(1000);
        guard.registrationChanged(true, 1200);
        assertFalse(guard.hostChanged(true, false, 1200 + DualRoleGuard.REGISTERED_WINDOW_MS));
        guard.registrationChanged(false, 9000);
        assertFalse(guard.hostChanged(true, false, 9001));
    }

    @Test public void repeatedLinksThatNeverReachHidHost() {
        guard.registrationChanged(true, 1000);
        guard.linkConnected(6000);
        assertFalse(guard.linkDisconnected(7000));
        guard.linkConnected(6000);
        assertTrue(guard.linkDisconnected(7000));
        // A new registration starts counting again.
        guard.registrationChanged(true, 5000);
        guard.linkConnected(6000);
        assertFalse(guard.linkDisconnected(7000));
    }

    @Test public void workingControllerResetsTheCount() {
        guard.registrationChanged(true, 1000);
        for (int i = 0; i < 5; i++) {
            guard.linkConnected(6000);
            assertFalse(guard.linkDisconnected(7000));
            guard.linkConnected(6000);
            assertFalse(guard.hostChanged(false, true, 20000));
            assertFalse(guard.hostChanged(true, false, 30000));
            assertFalse(guard.linkDisconnected(7000));
        }
    }

    @Test public void linksOutsideRegistrationAreIgnored() {
        for (int i = 0; i < 5; i++) {
            guard.linkConnected(6000);
            assertFalse(guard.linkDisconnected(7000));
        }
        // Link already up when HID Device registers: its later loss proves nothing.
        guard.linkConnected(6000);
        guard.registrationChanged(true, 1000);
        assertFalse(guard.linkDisconnected(7000));
        assertFalse(guard.linkDisconnected(7000));
    }

    @Test public void longLinksAreRealUseEvenWithoutHostEvents() {
        guard.registrationChanged(true, 1000);
        for (int i = 0; i < 5; i++) {
            guard.linkConnected(6000);
            assertFalse(guard.linkDisconnected(6000 + DualRoleGuard.REJECTED_LINK_MS));
        }
    }
}
