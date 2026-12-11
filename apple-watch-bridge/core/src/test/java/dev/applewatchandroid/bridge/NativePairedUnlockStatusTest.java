package dev.applewatchandroid.bridge;

import org.junit.Test;
import static org.junit.Assert.*;

public final class NativePairedUnlockStatusTest {
    @Test public void nativeStateSchemaDistinguishesPasscodeFromPairedUnlock() {
        assertArrayEquals(new byte[]{8, 1}, NativePairedUnlockStatus.request());
        var state = NativePairedUnlockStatus.response(new byte[]{8, 1, 16, 0, 24, 1});
        assertFalse(state.unlockWithPhoneEnabled());
        assertTrue(state.passcodeEnabled());
        state = NativePairedUnlockStatus.response(new byte[]{24, 0, 16, 1, 8, 1});
        assertTrue(state.unlockWithPhoneEnabled());
        assertFalse(state.passcodeEnabled());
    }

    @Test public void missingUnknownDuplicateWrongVersionAndMalformedFlagsAreRejected() {
        for (byte[] payload : new byte[][]{null, {}, {8, 1}, {8, 1, 16, 1},
                {8, 1, 16, 1, 16, 0}, {8, 2, 16, 1, 24, 1}, {8, 1, 16, 2, 24, 1},
                {8, 1, 16, 1, 32, 1}, {8, 1, 16, 1, 24, 1, 32, 1}}) {
            assertThrows(IllegalArgumentException.class, () -> NativePairedUnlockStatus.response(payload));
        }
    }

    @Test public void commandCannotSupplyAnyUnlockOrConfigurationPayload() {
        assertTrue(OperationalCommandPolicy.isAllowed(NativePairedUnlockStatus.COMMAND));
        assertArrayEquals(new byte[]{8, 1}, NativePairedUnlockStatus.commandPayload(NativePairedUnlockStatus.COMMAND));
        assertThrows(IllegalArgumentException.class, () -> NativePairedUnlockStatus.commandPayload(NativePairedUnlockStatus.COMMAND + ":CAE="));
        assertFalse(OperationalCommandPolicy.isAllowed(NativePairedUnlockStatus.COMMAND + "CAE="));
        assertFalse(OperationalCommandPolicy.isAllowed(NativePairedUnlockStatus.COMMAND + "\nPING_WATCH"));
    }

    @Test public void protectedReadHasTheSameFixedNativeStatusBodyAndCannotSupplyParameters() {
        String command = "WATCH_UNLOCK_PROTECTED_STATE";
        assertFalse(OperationalCommandPolicy.isAllowed(command));
        assertArrayEquals(new byte[]{8, 1}, NativePairedUnlockStatus.commandPayload(command));
        NativeAutoUnlockWire.requirePayload(3, new byte[]{8, 1});
        NativeAutoUnlockWire.requirePayload(4, new byte[]{8, 1, 16, 0, 24, 1});
        assertFalse(OperationalCommandPolicy.isAllowed(command + ":CAE="));
        assertFalse(OperationalCommandPolicy.isAllowed(command + "\nPING_WATCH"));
        assertThrows(IllegalArgumentException.class, () -> NativePairedUnlockStatus.commandPayload(command + ":CAE="));
    }
}
