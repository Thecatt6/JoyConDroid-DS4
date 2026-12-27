package com.rdapps.gamepad.ds4;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Kernel events of both DS4 layouts, without a controller. */
public class EvdevDs4StateTest {
    private static final int KEY = EvdevDs4State.EV_KEY;
    private static final int ABS = EvdevDs4State.EV_ABS;

    private static void press(EvdevDs4State state, int code) {
        state.event(KEY, code, 1);
    }

    @Test public void kernelDriverLayout() {
        EvdevDs4State state = new EvdevDs4State(true);
        int[] codes = {0x134, 0x130, 0x131, 0x133, 0x136, 0x137, 0x138, 0x139,
            0x13a, 0x13b, 0x13d, 0x13e, 0x13c};
        for (int bit = 0; bit < codes.length; bit++) {
            press(state, codes[bit]);
            assertEquals(1 << bit, state.report().buttons);
            state.event(KEY, codes[bit], 0);
        }
        int[] axes = {0, 1, 3, 4, 2, 5};
        for (int i = 0; i < axes.length; i++) {
            state.event(ABS, axes[i], 10 + i);
        }
        assertAxes(state.report());
    }

    @Test public void genericHidLayout() {
        EvdevDs4State state = new EvdevDs4State(false);
        for (int bit = 0; bit < 13; bit++) {
            press(state, 0x130 + bit);
            assertEquals(1 << bit, state.report().buttons);
            state.event(KEY, 0x130 + bit, 0);
        }
        // The touchpad click has no Nintendo button and must not become one.
        press(state, 0x13d);
        assertTrue(state.released());
        int[] axes = {0, 1, 2, 5, 3, 4};
        for (int i = 0; i < axes.length; i++) {
            state.event(ABS, axes[i], 10 + i);
        }
        assertAxes(state.report());
    }

    private static void assertAxes(Ds4Report report) {
        assertEquals(10, report.lx);
        assertEquals(11, report.ly);
        assertEquals(12, report.rx);
        assertEquals(13, report.ry);
        assertEquals(14, report.l2);
        assertEquals(15, report.r2);
    }

    @Test public void hatAndPacketEnd() {
        EvdevDs4State state = new EvdevDs4State(true);
        assertEquals(8, state.report().hat);
        assertFalse(state.event(ABS, 0x10, 1));
        assertFalse(state.event(ABS, 0x11, -1));
        assertTrue(state.event(EvdevDs4State.EV_SYN, EvdevDs4State.SYN_REPORT, 0));
        assertEquals(1, state.report().hat);
        assertFalse(state.released());
    }

    @Test public void lostEventsReleaseEverything() {
        EvdevDs4State state = new EvdevDs4State(true);
        press(state, 0x130);
        state.event(ABS, 0, 255);
        assertFalse(state.event(EvdevDs4State.EV_SYN, EvdevDs4State.SYN_DROPPED, 0));
        // What follows up to the next packet end is incomplete.
        press(state, 0x131);
        assertTrue(state.event(EvdevDs4State.EV_SYN, EvdevDs4State.SYN_REPORT, 0));
        assertTrue(state.released());
        assertEquals(128, state.report().lx);
        press(state, 0x131);
        assertEquals(4, state.report().buttons);
    }

    @Test public void capabilityBitmap() {
        String driver = "7fdb000000000000 0 0 0 0";
        assertTrue(EvdevDs4State.hasCapability(driver, EvdevDs4State.BTN_SOUTH));
        assertTrue(EvdevDs4State.hasCapability(driver, EvdevDs4State.BTN_THUMBR));
        assertFalse(EvdevDs4State.hasCapability("3fff000000000000 0 0 0 0",
                EvdevDs4State.BTN_THUMBR));
        assertFalse(EvdevDs4State.hasCapability("0", EvdevDs4State.BTN_SOUTH));
        assertFalse(EvdevDs4State.hasCapability("", EvdevDs4State.BTN_SOUTH));
    }
}
