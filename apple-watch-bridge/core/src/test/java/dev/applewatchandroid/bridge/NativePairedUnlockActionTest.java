package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Map;
import org.junit.Test;

public final class NativePairedUnlockActionTest {

    @Test
    public void encodesStartPairForUnlockAndOmitsField2WhenZero() {
        assertArrayEquals(new byte[]{8, 4}, NativePairedUnlockAction.startPairForUnlock(0));
        assertArrayEquals(new byte[]{8, 4, 16, 1}, NativePairedUnlockAction.startPairForUnlock(1));
        assertArrayEquals(new byte[]{8, 4, 16, 2}, NativePairedUnlockAction.startPairForUnlock(2));

        assertEquals("PAIRED_UNLOCK_SETUP_PROMPT:0", NativePairedUnlockAction.setupPromptCommand(0));
        assertEquals("PAIRED_UNLOCK_SETUP_PROMPT:1", NativePairedUnlockAction.setupPromptCommand(1));
        assertEquals("PAIRED_UNLOCK_SETUP_PROMPT:2", NativePairedUnlockAction.setupPromptCommand(2));

        assertArrayEquals(
                new byte[]{8, 4},
                NativePairedUnlockAction.commandPayload("PAIRED_UNLOCK_SETUP_PROMPT:0"));
        assertArrayEquals(
                new byte[]{8, 4, 16, 2},
                NativePairedUnlockAction.commandPayload("PAIRED_UNLOCK_SETUP_PROMPT:2"));

        assertThrows(IllegalArgumentException.class, () -> NativePairedUnlockAction.startPairForUnlock(-1));
        assertThrows(IllegalArgumentException.class, () -> NativePairedUnlockAction.startPairForUnlock(3));
        assertThrows(IllegalArgumentException.class, () -> NativePairedUnlockAction.setupPromptCommand(3));
    }

    @Test
    public void policyAdmitsOnlySetupPromptAndNeverAdmitsGetState() {
        for (int type : new int[]{0, 1, 2}) {
            String cmd = NativePairedUnlockAction.setupPromptCommand(type);
            assertTrue(NativePairedUnlockAction.allows(cmd));
            assertTrue(OperationalCommandPolicy.isAllowed(cmd));
        }

        // Explicitly omitted debug probe MUST be rejected everywhere.
        assertFalse(NativePairedUnlockAction.allows("PAIRED_UNLOCK_GET_STATE"));
        assertFalse(OperationalCommandPolicy.isAllowed("PAIRED_UNLOCK_GET_STATE"));

        for (String bad : new String[]{
                null,
                "",
                "PAIRED_UNLOCK_SETUP_PROMPT:",
                "PAIRED_UNLOCK_SETUP_PROMPT:3",
                "PAIRED_UNLOCK_SETUP_PROMPT:-1",
                "PAIRED_UNLOCK_SETUP_PROMPT:01",
                "PAIRED_UNLOCK_SETUP_PROMPT:0\nPING_WATCH"}) {
            assertFalse("Expected rejected: " + bad, NativePairedUnlockAction.allows(bad));
            assertFalse("Expected policy rejected: " + bad, OperationalCommandPolicy.isAllowed(bad));
        }
    }

    @Test
    public void decodesRequestCompletedBoundedAndRejectsMalformedPayloads() {
        byte[] ok = new AppleKeychainWire().number(1, 100).number(2, 1).bytes();
        assertEquals(new NativePairedUnlockAction.Result(true, false),
                NativePairedUnlockAction.decodeRequestCompleted(ok));

        byte[] archivedError = AppleBinaryPropertyList.encode(Map.of(
                "NSDomain", "com.apple.pairedunlock",
                "NSCode", 7L,
                "NSLocalizedDescription", "Sensitive Device Name"));
        byte[] failedWithError = new AppleKeychainWire()
                .number(1, 100)
                .number(2, 0)
                .data(3, archivedError)
                .bytes();
        assertEquals(new NativePairedUnlockAction.Result(false, true),
                NativePairedUnlockAction.decodeRequestCompleted(failedWithError));

        byte[] failedWithoutError = new AppleKeychainWire().number(1, 100).number(2, 0).bytes();
        assertEquals(new NativePairedUnlockAction.Result(false, false),
                NativePairedUnlockAction.decodeRequestCompleted(failedWithoutError));

        byte[] okWithEmptyError = new AppleKeychainWire()
                .number(1, 100).number(2, 1).data(3, new byte[0]).bytes();
        assertEquals(new NativePairedUnlockAction.Result(true, false),
                NativePairedUnlockAction.decodeRequestCompleted(okWithEmptyError));

        byte[] okWithError = new AppleKeychainWire()
                .number(1, 100).number(2, 1).data(3, new byte[]{1, 2, 3}).bytes();
        assertEquals(new NativePairedUnlockAction.Result(true, true),
                NativePairedUnlockAction.decodeRequestCompleted(okWithError));

        assertThrows(IllegalArgumentException.class,
                () -> NativePairedUnlockAction.decodeRequestCompleted(null));
        assertThrows(IllegalArgumentException.class,
                () -> NativePairedUnlockAction.decodeRequestCompleted(new byte[0]));
        assertThrows(IllegalArgumentException.class,
                () -> NativePairedUnlockAction.decodeRequestCompleted(new byte[64 * 1024 + 1]));
        // Missing success field
        assertThrows(IllegalArgumentException.class,
                () -> NativePairedUnlockAction.decodeRequestCompleted(new byte[]{8, 100}));
        // Non-boolean success value
        assertThrows(IllegalArgumentException.class,
                () -> NativePairedUnlockAction.decodeRequestCompleted(new byte[]{8, 100, 16, 2}));
        // Truncated varint
        assertThrows(IllegalArgumentException.class,
                () -> NativePairedUnlockAction.decodeRequestCompleted(new byte[]{(byte) 0xff, (byte) 0xff}));
    }

    @Test
    public void routesOnClassDAndExpectsPeerResponseAndAppAck() {
        IdsApplicationRoute route = IdsApplicationRoute.forTopic(NativePairedUnlockAction.TOPIC);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_D, route.idsProtectionClass);
        assertEquals(IdsUtunConnectionName.PRIORITY_URGENT, route.idsPriority);

        assertThrows(IllegalArgumentException.class,
                () -> NativePairedUnlockAction.requireStartPairForUnlockPayload(new byte[0]));
        assertThrows(IllegalArgumentException.class,
                () -> NativePairedUnlockAction.requireStartPairForUnlockPayload(new byte[]{8, 5}));
    }
}
