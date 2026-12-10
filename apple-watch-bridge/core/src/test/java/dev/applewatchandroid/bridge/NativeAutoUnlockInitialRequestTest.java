package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.Test;

public class NativeAutoUnlockInitialRequestTest {
    private final SyntheticUnlockFixtures.Nearby fixture = SyntheticUnlockFixtures.nearby(4);
    private SecureRandom nonce() { return SyntheticUnlockFixtures.fixedRandom(fixture.nonce()); }

    @Test public void matchesIndependentV4SenderTimestampAndEncryptionVector() {
        UUID session=fixture.session(),sender=fixture.sender();
        assertArrayEquals(fixture.payload(),NativeAutoUnlockInitialRequest.payload(SyntheticUnlockFixtures.CREDENTIAL_TIME));
        byte[] nearby=NativeAutoUnlockInitialRequest.nearby(session,sender,SyntheticUnlockFixtures.CREDENTIAL_TIME,fixture.token(),nonce());
        assertEquals(7,nearby[0]);assertArrayEquals(fixture.wire(),Arrays.copyOfRange(nearby,1,nearby.length));
        // Initial sender metadata must not silently weaken the strict four-field response decoder.
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockEnvelope.decode(fixture.plaintext(),session));
    }
    @Test public void rejectsMissingSenderBadTokenAndInvalidCredentialDate() {
        UUID id=UUID.randomUUID();
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockInitialRequest.nearby(id,null,978307200000L,fixture.token(),nonce()));
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockInitialRequest.nearby(id,id,978307200000L,new byte[63],nonce()));
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockInitialRequest.payload(0));
    }
    @Test public void radioDiagnosticIdentifiesActualPeerWithoutInventingChannelsOrRelaxingPolicy() {
        byte[] address={2,3,4,5,6,7};
        // Independently encoded protobuf: only the real address is added to the v3 fixture.
        assertArrayEquals(HexFormat.of().parseHex("080312080a060203040506071800300049000000000000000050005800"),
                NativeAutoUnlockInitialRequest.automaticRadioPayload(978307200000L,address));
        assertArrayEquals(new byte[]{2,3,4,5,6,7},address);
        for(byte[] bad:new byte[][]{null,new byte[5],new byte[6],new byte[]{3,3,4,5,6,7}})
            assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockInitialRequest.automaticRadioPayload(978307200000L,bad));
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockInitialRequest.automaticRadioPayload(0,address));
        UUID id=UUID.randomUUID();
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockInitialRequest.automaticRadioNearby(id,null,978307200000L,fixture.token(),address,nonce()));
    }
    @Test public void automaticCompatibilityUsesNativeV3WithoutApprovalOrInventedRanging() {
        var automatic = SyntheticUnlockFixtures.nearby(3);
        byte[] payload=NativeAutoUnlockInitialRequest.automaticCompatibilityPayload(SyntheticUnlockFixtures.CREDENTIAL_TIME);
        assertArrayEquals(automatic.payload(),payload);
        var fields=AppleKeychainWire.fields(payload);
        try {
            assertEquals(java.util.Set.of(1,2,3,6,9,10,11),fields.keySet());
            assertEquals(3,AppleKeychainWire.number(fields,1));
            assertEquals(0,AppleKeychainWire.data(fields,2).length);
            for(int flag:new int[]{3,6,10,11})assertEquals(0,AppleKeychainWire.number(fields,flag));
            assertFalse(fields.containsKey(8)); // No approval app-name field.
        }finally { IdsMessageProtectionIdentity.wipeValues(fields); }
        UUID session=automatic.session(),sender=automatic.sender();
        byte[] nearby=NativeAutoUnlockInitialRequest.automaticCompatibilityNearby(session,sender,SyntheticUnlockFixtures.CREDENTIAL_TIME,automatic.token(),
                SyntheticUnlockFixtures.fixedRandom(automatic.nonce()));
        assertEquals(7,nearby[0]);
        assertArrayEquals(automatic.wire(),Arrays.copyOfRange(nearby,1,nearby.length));
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockInitialRequest.automaticCompatibilityNearby(
                session,null,978307200000L,fixture.token(),nonce()));
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockInitialRequest.automaticCompatibilityNearby(
                session,sender,978307200000L,new byte[63],nonce()));
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockInitialRequest.automaticCompatibilityPayload(0));
    }
    @Test public void actualNativeAwdlIsForwardedWithoutLosingDiscoveryOrChangingUnlockPolicy() {
        byte[] descriptor=HexFormat.of().parseHex("0a06020304050607107b189501209d01280732020102"),original=descriptor.clone();
        byte[] payload=NativeAutoUnlockInitialRequest.automaticAwdlPayload(978307200000L,descriptor);
        var fields=AppleKeychainWire.fields(payload);
        try {
            assertArrayEquals(descriptor,AppleKeychainWire.data(fields,2));
            assertEquals(3,AppleKeychainWire.number(fields,1));
            for(int flag:new int[]{3,6,10,11})assertEquals(0,AppleKeychainWire.number(fields,flag));
            assertFalse(fields.containsKey(8));
        }finally { IdsMessageProtectionIdentity.wipeValues(fields); }
        assertArrayEquals(original,descriptor);
        UUID id=UUID.randomUUID();
        byte[] sealed=NativeAutoUnlockInitialRequest.automaticAwdlNearby(id,id,978307200000L,fixture.token(),descriptor,nonce());
        assertEquals(7,sealed[0]);assertTrue(sealed.length>payload.length);
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockInitialRequest.automaticAwdlPayload(0,descriptor));
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockInitialRequest.automaticAwdlPayload(978307200000L,new byte[0]));
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockInitialRequest.automaticAwdlNearby(id,null,978307200000L,fixture.token(),descriptor,nonce()));
    }
}
