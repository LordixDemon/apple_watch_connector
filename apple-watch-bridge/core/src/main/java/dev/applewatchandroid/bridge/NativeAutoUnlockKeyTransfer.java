package dev.applewatchandroid.bridge;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Watch 21S71 companion LTK exchange; separate from the protected session protocol. */
final class NativeAutoUnlockKeyTransfer {
    // The catalog protocol uses a fixed wrapper identifier in both directions.
    // Enrollment and phone unlock each use an independent random session challenge.
    private static final UUID SESSION = UUID.fromString("A70C5EAF-F24F-48A7-B834-F5297000C7A2");

    record Request(UUID peer, byte[] key, boolean targetMatches, String target) implements AutoCloseable {
        Request { key = key.clone(); }
        @Override public byte[] key() { return key.clone(); }
        @Override public void close() { Arrays.fill(key, (byte) 0); }
        @Override public String toString() { return "AutoUnlockKeyRequest[valuesRedacted=true]"; }
    }

    static Request request(byte[] wire, UUID localDevice) {
        byte[] payload = unwrap(wire);
        var fields = AppleKeychainWire.fields(payload);
        try {
            if (localDevice == null || !Set.of(1,2,3,4,5,6,7,8).containsAll(fields.keySet())
                    || AppleKeychainWire.number(fields,1) != 2) throw invalid();
            UUID peer = identifier(AppleKeychainWire.data(fields,2));
            byte[] key = AppleKeychainWire.data(fields,3);
            byte[] publicKey = NativeAutoUnlockKeyCodec.publicKey(key); Arrays.fill(publicKey,(byte)0);
            if (fields.containsKey(4) && AppleKeychainWire.data(fields,4).length != 16) throw invalid();
            for (int field : new int[]{5,7,8}) if (fields.containsKey(field)) {
                long flag=AppleKeychainWire.number(fields,field); if (flag != 0 && flag != 1) throw invalid();
            }
            String target=fields.containsKey(6)?new String(AppleKeychainWire.data(fields,6),StandardCharsets.US_ASCII):null;
            boolean matches = target==null || localDevice.equals(identifier(AppleKeychainWire.data(fields,6)));
            return new Request(peer,key,matches,target);
        } finally { Arrays.fill(payload,(byte)0); IdsMessageProtectionIdentity.wipeValues(fields); }
    }

    /** Version 1 adds our one missing LTK; Watch leaves existing device entries intact. */
    static byte[] response(UUID localDevice, byte[] localKey) {
        if(localDevice==null)throw invalid();
        return response(localDevice.toString().toUpperCase(java.util.Locale.ROOT),localKey);
    }
    /** Answer only the enrolled Watch's request, without importing or changing either identity. */
    static byte[] responseToRequest(byte[] wire,UUID localDevice,UUID peerDevice,byte[] savedPeerKey,byte[] localKey) {
        try(var requested=request(wire,localDevice)) {
            byte[] peerKey=requested.key();
            try {
                if(peerDevice==null || savedPeerKey==null || !requested.targetMatches() || !peerDevice.equals(requested.peer())
                        || !java.security.MessageDigest.isEqual(savedPeerKey,peerKey))throw invalid();
                return requested.target()==null?response(localDevice,localKey):response(requested.target(),localKey);
            }finally { Arrays.fill(peerKey,(byte)0); }
        }
    }
    static byte[] response(String localDevice, byte[] localKey) {
        byte[] publicKey = NativeAutoUnlockKeyCodec.publicKey(localKey); Arrays.fill(publicKey,(byte)0);
        if (localDevice == null) throw invalid();
        identifier(localDevice.getBytes(StandardCharsets.US_ASCII));
        byte[] catalog = AppleBinaryPropertyList.encode(Map.of(localDevice,localKey));
        byte[] payload = new AppleKeychainWire().number(1,1).data(2,catalog).number(3,1).number(4,0).number(5,0).bytes();
        try { return wrap(payload); } finally { Arrays.fill(catalog,(byte)0); Arrays.fill(payload,(byte)0); }
    }

    static void requireResponse(byte[] wire) {
        byte[] payload = unwrap(wire);
        var fields = AppleKeychainWire.fields(payload);
        Map<String,Object> catalog = null;
        try {
            if (!fields.keySet().equals(Set.of(1,2,3,4,5)) || AppleKeychainWire.number(fields,1)!=1
                    || AppleKeychainWire.number(fields,3)!=1 || AppleKeychainWire.number(fields,4)!=0
                    || AppleKeychainWire.number(fields,5)!=0) throw invalid();
            Object decoded=AppleBinaryPropertyList.decode(AppleKeychainWire.data(fields,2));
            if (!(decoded instanceof Map<?,?> entries) || entries.size()!=1) throw invalid();
            @SuppressWarnings("unchecked") var typed=(Map<String,Object>)entries; catalog=typed;
            var entry=catalog.entrySet().iterator().next(); identifier(entry.getKey().getBytes(StandardCharsets.US_ASCII));
            if (!(entry.getValue() instanceof byte[] key)) throw invalid();
            byte[] publicKey=NativeAutoUnlockKeyCodec.publicKey(key); Arrays.fill(publicKey,(byte)0);
        } finally { Arrays.fill(payload,(byte)0); IdsMessageProtectionIdentity.wipeValues(fields); IdsMessageProtectionIdentity.wipeValues(catalog); }
    }

    private static byte[] unwrap(byte[] wire) {
        return sessionPayload(wire,SESSION);
    }
    static byte[] sessionPayload(byte[] wire,UUID expectedSession) {
        if (wire==null || wire.length>2048) throw invalid();
        var fields=AppleKeychainWire.fields(wire);
        try {
            if (!fields.keySet().equals(Set.of(1,2,3)) || AppleKeychainWire.number(fields,1)!=1) throw invalid();
            byte[] session=AppleKeychainWire.data(fields,2); if(session.length!=16)throw invalid();
            var bytes=ByteBuffer.wrap(session); if(expectedSession==null || !expectedSession.equals(new UUID(bytes.getLong(),bytes.getLong())))throw invalid();
            return AppleKeychainWire.data(fields,3).clone();
        } finally { IdsMessageProtectionIdentity.wipeValues(fields); }
    }
    private static byte[] wrap(byte[] payload) {
        return sessionPacket(SESSION,payload);
    }
    static byte[] sessionPacket(UUID session,byte[] payload) {
        if(session==null || session.version()!=4 || session.variant()!=2 || payload==null || payload.length>1024)throw invalid();
        return new AppleKeychainWire().number(1,1).data(2,ByteBuffer.allocate(16)
                .putLong(session.getMostSignificantBits()).putLong(session.getLeastSignificantBits()).array()).data(3,payload).bytes();
    }
    private static UUID identifier(byte[] bytes) {
        if (bytes.length!=36)throw invalid();
        String text=new String(bytes,StandardCharsets.US_ASCII);
        UUID id=UUID.fromString(text);if(!id.toString().equalsIgnoreCase(text))throw invalid();return id;
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid native companion key transfer"); }
}
