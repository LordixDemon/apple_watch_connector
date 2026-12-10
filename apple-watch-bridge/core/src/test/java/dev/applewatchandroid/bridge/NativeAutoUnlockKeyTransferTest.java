package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public class NativeAutoUnlockKeyTransferTest {
    private static final UUID LOCAL=UUID.fromString("00112233-4455-4677-8899-aabbccddeeff");
    private static final UUID PEER=UUID.fromString("11223344-5566-4788-99aa-bbccddeeff00");
    private static byte[] wrap(byte[] payload) {
        UUID fixed=UUID.fromString("a70c5eaf-f24f-48a7-b834-f5297000c7a2");
        return new AppleKeychainWire().number(1,1).data(2,ByteBuffer.allocate(16)
                .putLong(fixed.getMostSignificantBits()).putLong(fixed.getLeastSignificantBits()).array()).data(3,payload).bytes();
    }
    private static byte[] request(byte[] key,UUID target) {
        var wire=new AppleKeychainWire().number(1,2).text(2,PEER.toString()).data(3,key).number(5,1).number(7,1).number(8,1);
        if(target!=null)wire.text(6,target.toString());return wrap(wire.bytes());
    }
    @Test public void setupResponsesOnCompanionTransportRequireTheirOwnEnrollmentSession() {
        byte[] inner=new AppleKeychainWire().number(1,1).data(3,new byte[36]).bytes();
        byte[] wire=new AppleKeychainWire().number(1,1).data(2,ByteBuffer.allocate(16)
                .putLong(LOCAL.getMostSignificantBits()).putLong(LOCAL.getLeastSignificantBits()).array()).data(3,inner).bytes();
        assertArrayEquals(inner,NativeAutoUnlockKeyTransfer.sessionPayload(wire,LOCAL));
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockKeyTransfer.sessionPayload(wire,PEER));
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockKeyTransfer.sessionPayload(wire,null));
        assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockKeyTransfer.request(wire,LOCAL));
    }
    @Test public void requestDecodesNativeThreeFieldWrapperAndValidatesTarget() {
        try(var key=NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            for(UUID target:new UUID[]{null,LOCAL,PEER})try(var decoded=NativeAutoUnlockKeyTransfer.request(request(key.record(),target),LOCAL)) {
                assertEquals(PEER,decoded.peer());assertArrayEquals(key.record(),decoded.key());assertEquals(target!=PEER,decoded.targetMatches());
            }
            var decoded=NativeAutoUnlockKeyTransfer.request(request(key.record(),LOCAL),LOCAL);decoded.close();assertArrayEquals(new byte[73],decoded.key());
        }
    }
    @Test public void wrapperCannotAcceptSessionProtocolExtensionsWrongSessionOrDuplicateFields() {
        try(var key=NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            byte[] valid=request(key.record(),LOCAL),wrong=valid.clone();wrong[4]^=1;
            for(byte[] wire:new byte[][]{wrong,append(valid,new byte[]{32,101}),append(valid,new byte[]{8,1}),new byte[2049],new byte[0]}) {
                assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockKeyTransfer.request(wire,LOCAL));
            }
        }
    }
    @Test public void malformedKeysUnknownFieldsAndInvalidFlagsCannotBeImported() {
        try(var key=NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            for(byte[] payload:new byte[][]{
                    new AppleKeychainWire().number(1,2).text(2,PEER.toString()).data(3,new byte[73]).bytes(),
                    new AppleKeychainWire().number(1,2).text(2,"other-device").data(3,key.record()).bytes(),
                    new AppleKeychainWire().number(1,2).text(2,PEER.toString()).data(3,key.record()).number(5,2).bytes(),
                    new AppleKeychainWire().number(1,2).text(2,PEER.toString()).data(3,key.record()).number(9,1).bytes()}) {
                assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockKeyTransfer.request(wrap(payload),LOCAL));
            }
        }
    }
    @Test public void responseContainsOnlyOwnPublicRecordUsingInsertOnlyNativeVersion() {
        try(var key=NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            byte[] response=NativeAutoUnlockKeyTransfer.response(LOCAL,key.record());NativeAutoUnlockKeyTransfer.requireResponse(response);
            var outer=AppleKeychainWire.fields(response);var inner=AppleKeychainWire.fields(AppleKeychainWire.data(outer,3));
            try {
                assertEquals(1,AppleKeychainWire.number(inner,1));
                assertEquals(1,AppleKeychainWire.number(inner,3));assertEquals(0,AppleKeychainWire.number(inner,4));
                var catalog=(Map<?,?>)AppleBinaryPropertyList.decode(AppleKeychainWire.data(inner,2));
                assertEquals(1,catalog.size());assertArrayEquals(key.record(),(byte[])catalog.get(LOCAL.toString().toUpperCase(java.util.Locale.ROOT)));
                assertTrue(OperationalCommandPolicy.isAllowed(NativeAutoUnlockWire.keyReply(response)));
                assertArrayEquals(response,NativeAutoUnlockWire.keyReply(NativeAutoUnlockWire.keyReply(response)));
                assertFalse(OperationalCommandPolicy.isAllowed(NativeAutoUnlockWire.keyReply(response)+"\nSTOP"));
            } finally { IdsMessageProtectionIdentity.wipeValues(outer);IdsMessageProtectionIdentity.wipeValues(inner); }
        }
    }
    @Test public void responsePreservesRequestedIdentifierCase() {
        try(var key=NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            for(String label:new String[]{LOCAL.toString(),LOCAL.toString().toUpperCase(java.util.Locale.ROOT)}) {
                byte[] wire=NativeAutoUnlockKeyTransfer.response(label,key.record());NativeAutoUnlockKeyTransfer.requireResponse(wire);
                var outer=AppleKeychainWire.fields(wire);var inner=AppleKeychainWire.fields(AppleKeychainWire.data(outer,3));
                try { assertTrue(((Map<?,?>)AppleBinaryPropertyList.decode(AppleKeychainWire.data(inner,2))).containsKey(label)); }
                finally { IdsMessageProtectionIdentity.wipeValues(outer);IdsMessageProtectionIdentity.wipeValues(inner); }
            }
        }
    }
    @Test public void enrolledWatchRefreshReceivesOnlyThePersistedLocalPublicRecord() {
        try(var local=NativeAutoUnlockLocalKey.generate(new SecureRandom());var peer=NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            for(UUID target:new UUID[]{null,LOCAL}) {
                byte[] wire=NativeAutoUnlockKeyTransfer.responseToRequest(request(peer.record(),target),LOCAL,PEER,peer.record(),local.record());
                NativeAutoUnlockKeyTransfer.requireResponse(wire);
                var outer=AppleKeychainWire.fields(wire);var inner=AppleKeychainWire.fields(AppleKeychainWire.data(outer,3));
                try {
                    var catalog=(Map<?,?>)AppleBinaryPropertyList.decode(AppleKeychainWire.data(inner,2));
                    String label=target==null?LOCAL.toString().toUpperCase(java.util.Locale.ROOT):LOCAL.toString();
                    assertEquals(1,catalog.size());assertArrayEquals(local.record(),(byte[])catalog.get(label));
                    IdsMessageProtectionIdentity.wipeValues(catalog);
                }finally { IdsMessageProtectionIdentity.wipeValues(outer);IdsMessageProtectionIdentity.wipeValues(inner); }
            }
        }
    }
    @Test public void refreshCannotChangeThePeerIdentityOrAnswerForAnotherTarget() {
        try(var local=NativeAutoUnlockLocalKey.generate(new SecureRandom());var peer=NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            byte[] valid=request(peer.record(),LOCAL);
            assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockKeyTransfer.responseToRequest(valid,LOCAL,LOCAL,peer.record(),local.record()));
            assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockKeyTransfer.responseToRequest(valid,LOCAL,PEER,local.record(),local.record()));
            assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockKeyTransfer.responseToRequest(valid,LOCAL,PEER,null,local.record()));
            assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockKeyTransfer.responseToRequest(request(peer.record(),PEER),LOCAL,PEER,peer.record(),local.record()));
        }
    }
    @Test public void responseRejectsReplacingCatalogsMultipleDevicesOrPrivateSeed() {
        try(var key=NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            for(Map<String,byte[]> catalog:java.util.List.of(Map.of(LOCAL.toString(),key.record(),PEER.toString(),key.record()),Map.of(LOCAL.toString(),key.seed()))) {
                byte[] payload=new AppleKeychainWire().number(1,1).data(2,AppleBinaryPropertyList.encode(catalog)).number(3,1).number(4,0).number(5,0).bytes();
                assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockKeyTransfer.requireResponse(wrap(payload)));
            }
            byte[] payload=new AppleKeychainWire().number(1,2).data(2,AppleBinaryPropertyList.encode(Map.of(LOCAL.toString(),key.record())))
                    .number(3,1).number(4,0).number(5,0).bytes();
            assertThrows(IllegalArgumentException.class,()->NativeAutoUnlockKeyTransfer.requireResponse(wrap(payload)));
        }
    }
    private static byte[] append(byte[] a,byte[] b) { byte[] out=Arrays.copyOf(a,a.length+b.length);System.arraycopy(b,0,out,a.length,b.length);return out; }
}
