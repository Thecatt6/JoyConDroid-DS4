package com.rdapps.gamepad.ds4;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DualRoleRepairTest {
    private static String sh(String script) {
        return DualRoleRepair.run(5, "sh", "-c", script);
    }

    @Test public void reportsOnlyTheFinalReason() {
        assertEquals(null, sh("echo 'Patch active; Bluetooth restarted'"));
        assertEquals("Companion disabled",
                sh("echo first; echo 'Companion disabled'; echo; exit 1"));
        assertEquals("root request refused", sh("exit 1"));
    }

    @Test public void explainsMissingRootModuleAndTimeout() {
        assertTrue(DualRoleRepair.run(5, "/nonexistent/su").startsWith("root not granted"));
        assertTrue(sh("sh /data/adb/modules/jcd_ds4_dual_role_a53/jcd-overlay.sh repair")
                .startsWith("patch module missing"));
        assertEquals("patch module did not answer", DualRoleRepair.run(1, "sleep", "20"));
    }
}
