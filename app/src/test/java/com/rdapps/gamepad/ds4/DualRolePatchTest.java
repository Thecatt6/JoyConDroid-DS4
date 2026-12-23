package com.rdapps.gamepad.ds4;

import static org.junit.Assert.assertEquals;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import org.junit.Test;

public class DualRolePatchTest {
    private static DualRolePatch.State probe(int disable, int restore) throws IOException {
        File library = File.createTempFile("jcd-overlay", ".so");
        try {
            try (RandomAccessFile file = new RandomAccessFile(library, "rw")) {
                file.seek(DualRolePatch.DISABLE_HOST_OFFSET);
                file.writeInt(Integer.reverseBytes(disable));
                file.seek(DualRolePatch.RESTORE_HOST_OFFSET);
                file.writeInt(Integer.reverseBytes(restore));
            }
            return DualRolePatch.probe(library);
        } finally {
            library.delete();
        }
    }

    @Test public void recognisesOnlyExactInstructions() throws IOException {
        assertEquals(DualRolePatch.State.PRESENT, probe(
                DualRolePatch.DISABLE_HOST_PATCHED, DualRolePatch.RESTORE_HOST_PATCHED));
        assertEquals(DualRolePatch.State.MISSING, probe(
                DualRolePatch.DISABLE_HOST_STOCK, DualRolePatch.RESTORE_HOST_STOCK));
        // Another firmware or a half-applied file must never block registration.
        assertEquals(DualRolePatch.State.UNKNOWN, probe(0, 0));
        assertEquals(DualRolePatch.State.UNKNOWN, probe(
                DualRolePatch.DISABLE_HOST_PATCHED, DualRolePatch.RESTORE_HOST_STOCK));
    }

    @Test public void missingOrShortFileIsUnknown() throws IOException {
        assertEquals(DualRolePatch.State.UNKNOWN,
                DualRolePatch.probe(new File("/nonexistent/overlay.so")));
        File empty = File.createTempFile("jcd-overlay", ".so");
        try {
            assertEquals(DualRolePatch.State.UNKNOWN, DualRolePatch.probe(empty));
        } finally {
            empty.delete();
        }
    }
}
