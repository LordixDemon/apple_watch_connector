package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.util.UUID;
import org.junit.Test;

public class NativeAutoUnlockWireTest {
    @Test public void attestedSetupUsesOnlyNativeVersionTwoAndPersistedPublicKey() {
        try(var key=NativeAutoUnlockLocalKey.generate(new java.security.SecureRandom())) {
            UUID session=UUID.randomUUID();String command=NativeAutoUnlockWire.attestedPreflightCommand(key.record());
            assertFalse(OperationalCommandPolicy.isAllowed(command));assertTrue(NativeAutoUnlockWire.isPreflight(command));
            byte[] wire=NativeAutoUnlockWire.preflight(session,command);
            var outer=AppleKeychainWire.fields(wire);
            try {
                assertEquals(java.util.Set.of(1,2,3),outer.keySet());
                var fields=AppleKeychainWire.fields(NativeAutoUnlockKeyTransfer.sessionPayload(wire,session));
                try {
                    assertEquals(java.util.Set.of(1,3),fields.keySet());assertEquals(2,AppleKeychainWire.number(fields,1));
                    assertArrayEquals(key.record(),AppleKeychainWire.data(fields,3));
                }finally { IdsMessageProtectionIdentity.wipeValues(fields); }
                assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockKeyTransfer.sessionPayload(wire,UUID.randomUUID()));
            }finally { IdsMessageProtectionIdentity.wipeValues(outer); }
        }
    }
    @Test public void attestedSetupRejectsNonPhoneKeyClassAndMalformedCommands() {
        try(var key=NativeAutoUnlockLocalKey.generate(new java.security.SecureRandom())) {
            String command=NativeAutoUnlockWire.attestedPreflightCommand(key.record());
            byte[] changed=key.record();changed[38]=9;
            assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockWire.attestedPreflightCommand(changed));
            for(String invalid:new String[]{command+"\nSTOP",command+"A",command.substring(0,command.length()-1),
                    NativeAutoUnlockWire.ATTESTED_PREFLIGHT+java.util.Base64.getEncoder().encodeToString(changed),
                    NativeAutoUnlockWire.ATTESTED_PREFLIGHT+java.util.Base64.getEncoder().encodeToString(key.seed())})
                assertFalse(OperationalCommandPolicy.isAllowed(invalid));
        }
    }
    @Test public void enrollmentPreflightUsesNativeHashOfPersistedPublicRecordOnly() throws Exception {
        try(var key=NativeAutoUnlockLocalKey.generate(new java.security.SecureRandom())) {
            UUID session=UUID.randomUUID();String command=NativeAutoUnlockWire.preflightCommand(key.record());
            assertFalse(OperationalCommandPolicy.isAllowed(command));
            try(var message=NativeAutoUnlockEnvelope.decode(NativeAutoUnlockWire.preflight(session,command),session)) {
                var fields=AppleKeychainWire.fields(message.payload());
                try {
                    assertEquals(java.util.Set.of(1,4,5),fields.keySet());
                    assertArrayEquals(java.security.MessageDigest.getInstance("SHA-256").digest(key.record()),AppleKeychainWire.data(fields,4));
                    assertEquals(1,AppleKeychainWire.number(fields,1));assertEquals(1,AppleKeychainWire.number(fields,5));
                } finally { IdsMessageProtectionIdentity.wipeValues(fields); }
            }
            assertFalse(OperationalCommandPolicy.isAllowed(command+"\nSTOP"));
            assertFalse(OperationalCommandPolicy.isAllowed(command.substring(0,command.length()-1)));
            assertFalse(OperationalCommandPolicy.isAllowed(NativeAutoUnlockWire.PREFLIGHT_HASH+java.util.Base64.getEncoder().encodeToString(new byte[31])));
        }
    }
    @Test public void preflightHasOnlyNativeSetupVersionAndKeyRequest() {
        UUID session = UUID.randomUUID();
        try (var message = NativeAutoUnlockEnvelope.decode(NativeAutoUnlockWire.preflight(session), session)) {
            assertEquals(101, message.type());
            assertArrayEquals(new byte[]{8, 1, 40, 1}, message.payload());
        }
        assertFalse(OperationalCommandPolicy.isAllowed(NativeAutoUnlockWire.PREFLIGHT));
        assertFalse(OperationalCommandPolicy.isAllowed(NativeAutoUnlockWire.PREFLIGHT + ":CAEB"));
        assertFalse(OperationalCommandPolicy.isAllowed(NativeAutoUnlockWire.PREFLIGHT + "\nPING_WATCH"));
    }

    @Test public void nativeServiceDefinitionsKeepKeyTransferSeparateFromProtectedAuthentication() {
        var keys = IdsApplicationRoute.forTopic(NativeAutoUnlockWire.KEY_TOPIC);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_D, keys.idsProtectionClass);
        assertEquals(IdsUtunConnectionName.PRIORITY_URGENT, keys.idsPriority);
        var auth = IdsApplicationRoute.forTopic(NativeAutoUnlockEnvelope.TOPIC);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C, auth.idsProtectionClass);
        assertEquals(IdsUtunConnectionName.PRIORITY_URGENT, auth.idsPriority);
    }

    @Test public void protectedTransportRejectsUnknownTypeAndUnboundedPayload() {
        NativeAutoUnlockWire.requirePayload(2001, NativeAutoUnlockWire.preflight(UUID.randomUUID()));
        NativeAutoUnlockWire.requirePayload(2002, NativeAutoUnlockKeyTransfer.sessionPacket(UUID.randomUUID(),new byte[]{8,4}));
        for (int type : new int[]{0, 5, 110, 201, 202, 65535}) {
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockWire.requirePayload(type, new byte[]{8, 1}));
        }
        for (byte[] payload : new byte[][]{null, new byte[0], new byte[NativeAutoUnlockEnvelope.MAX_PAYLOAD + 65]}) {
            for(int type:new int[]{2001,2002})assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockWire.requirePayload(type, payload));
        }
    }
}
