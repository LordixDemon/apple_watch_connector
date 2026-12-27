package dev.applewatchandroid.bridge;

import java.util.UUID;

/** Native paired-phone preflight only; it cannot authenticate or unlock Android. */
final class NativeAutoUnlockWire {
    static final String PREFLIGHT = "WATCH_UNLOCK_KEY_PREFLIGHT";
    static final String PREFLIGHT_HASH = "WATCH_UNLOCK_KEY_PREFLIGHT_HASH:";
    static final String ATTESTED_PREFLIGHT = "WATCH_UNLOCK_ATTESTED_KEY_PREFLIGHT:";
    static final String KEY_REPLY = "WATCH_UNLOCK_KEY_REPLY:";
    static final String PAIRING_STEP = "WATCH_UNLOCK_PAIRING_STEP:";
    static final String KEY_TOPIC = "com.apple.private.alloy.continuity.unlock";
    static final int KEY_REQUEST = 201, KEY_RESPONSE = 202;
    static final int ATTESTED_SETUP_RESPONSE = 2002;

    static final String SEALED_PREFLIGHT = "WATCH_UNLOCK_SEALED_PREFLIGHT:";
    static boolean topic(String topic) {
        return KEY_TOPIC.equals(topic) || NativeAutoUnlockEnvelope.TOPIC.equals(topic)
                || NativePairedUnlockStatus.TOPIC.equals(topic);
    }

    static byte[] sealedPayload(String command) {
        if (!command.startsWith(SEALED_PREFLIGHT) || command.length() > 16_384)
            throw new IllegalArgumentException("Invalid sealed Watch enrollment");
        byte[] payload = java.util.Base64.getDecoder().decode(command.substring(SEALED_PREFLIGHT.length()));
        try {
            HealthDataEventCodec.requireEncryptedDictionary(payload);
            return payload;
        } catch (RuntimeException invalid) {
            java.util.Arrays.fill(payload, (byte) 0);
            throw invalid;
        }
    }
    static boolean terminalAtAppAck(String topic, int type) {
        if (KEY_TOPIC.equals(topic)) {
            return type == KEY_RESPONSE || type == 103;
        }
        if (NativePairedUnlockStatus.TOPIC.equals(topic)) {
            return type == NativePairedUnlockStatus.REQUEST
                    || type == NativePhoneUnlocksWatch.DISABLE
                    || type == NativePhoneUnlocksWatch.SETUP_SESSION_CREATED
                    || type == NativePhoneUnlocksWatch.SETUP_CREATE_RECORD
                    || type == NativePhoneUnlocksWatch.KEY_EXCHANGE_REQUEST
                    || type == NativePhoneUnlocksWatch.AUTH_TOKEN
                    || type == NativePhoneUnlocksWatch.RELOCK;
        }
        if (NativeAutoUnlockEnvelope.TOPIC.equals(topic)) {
            return type == NativeAutoUnlockEnvelope.PROTOBUF_TYPE
                    || type == NativePhoneUnlocksWatch.CLASS_A_KEY_RESPONSE;
        }
        return false;
    }

    private NativeAutoUnlockWire() { }

    static byte[] preflight(UUID session) {
        // SDUnlockSetupRequest: version 1, remoteNeedsLTK true. No keys or passcode are changed.
        return NativeAutoUnlockEnvelope.encode(session, 101, new byte[]{8, 1, 40, 1});
    }
    static byte[] preflight(UUID session,String command) {
        if(PREFLIGHT.equals(command))return preflight(session);
        if(command!=null && command.startsWith(ATTESTED_PREFLIGHT)) {
            byte[] key=attestedPreflightKey(command),body=null;
            try {
                body=new AppleKeychainWire().number(1,2).data(3,key).bytes();
                return NativeAutoUnlockKeyTransfer.sessionPacket(session,body);
            }finally { java.util.Arrays.fill(key,(byte)0);if(body!=null)java.util.Arrays.fill(body,(byte)0); }
        }
        byte[] hash=preflightHash(command);
        try { return NativeAutoUnlockEnvelope.encode(session,101,new AppleKeychainWire().number(1,1).data(4,hash).number(5,1).bytes()); }
        finally { java.util.Arrays.fill(hash,(byte)0); }
    }
    static boolean isPreflight(String command) {
        return PREFLIGHT.equals(command) || command!=null && (command.startsWith(PREFLIGHT_HASH) || command.startsWith(ATTESTED_PREFLIGHT));
    }
    static boolean isProtectedCommand(String command) {
        return isPreflight(command) || NativePairedUnlockStatus.PROTECTED_COMMAND.equals(command);
    }
    static String attestedPreflightCommand(byte[] localKey) {
        byte[] publicKey=NativeAutoUnlockKeyCodec.publicKey(localKey);java.util.Arrays.fill(publicKey,(byte)0);
        if(localKey[38]!=10)throw new IllegalArgumentException();
        return ATTESTED_PREFLIGHT+java.util.Base64.getEncoder().encodeToString(localKey);
    }
    static byte[] attestedPreflightKey(String command) {
        if(command==null || !command.startsWith(ATTESTED_PREFLIGHT) || command.length()!=ATTESTED_PREFLIGHT.length()+100)
            throw new IllegalArgumentException();
        byte[] key=java.util.Base64.getDecoder().decode(command.substring(ATTESTED_PREFLIGHT.length()));
        try {
            if(!attestedPreflightCommand(key).equals(command))throw new IllegalArgumentException();return key;
        }catch(RuntimeException invalid) { java.util.Arrays.fill(key,(byte)0);throw invalid; }
    }
    static String preflightCommand(byte[] localKey) {
        byte[] pub=NativeAutoUnlockKeyCodec.publicKey(localKey);java.util.Arrays.fill(pub,(byte)0);
        try { return PREFLIGHT_HASH+java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(localKey)); }
        catch(java.security.GeneralSecurityException unavailable) { throw new IllegalStateException(unavailable); }
    }
    static byte[] preflightHash(String command) {
        if(command==null || !command.startsWith(PREFLIGHT_HASH) || command.length()!=PREFLIGHT_HASH.length()+44)throw new IllegalArgumentException();
        byte[] hash=java.util.Base64.getDecoder().decode(command.substring(PREFLIGHT_HASH.length()));
        if(hash.length!=32)throw new IllegalArgumentException();return hash;
    }

    static String keyReply(byte[] payload) {
        NativeAutoUnlockKeyTransfer.requireResponse(payload);
        return KEY_REPLY+java.util.Base64.getEncoder().encodeToString(payload);
    }
    static byte[] keyReply(String command) {
        if(command==null || !command.startsWith(KEY_REPLY) || command.length()>3000)throw new IllegalArgumentException();
        byte[] payload=java.util.Base64.getDecoder().decode(command.substring(KEY_REPLY.length()));
        try { NativeAutoUnlockKeyTransfer.requireResponse(payload);return payload; }
        catch(RuntimeException invalid) { java.util.Arrays.fill(payload,(byte)0);throw invalid; }
    }
    static String pairingStep(UUID session,byte[] wire) {
        NativeAutoUnlockEnrollmentExchange.requireStep(session,wire);
        return PAIRING_STEP+session+":"+java.util.Base64.getEncoder().encodeToString(wire);
    }
    static byte[] pairingStep(String command) {
        if(command==null || !command.startsWith(PAIRING_STEP) || command.length()>3000)throw new IllegalArgumentException();
        String[] parts=command.substring(PAIRING_STEP.length()).split(":",-1);
        if(parts.length!=2)throw new IllegalArgumentException();UUID session=UUID.fromString(parts[0]);
        if(!session.toString().equals(parts[0]))throw new IllegalArgumentException();
        byte[] wire=java.util.Base64.getDecoder().decode(parts[1]);
        try { NativeAutoUnlockEnrollmentExchange.requireStep(session,wire);return wire; }
        catch(RuntimeException rejected) { java.util.Arrays.fill(wire,(byte)0);throw rejected; }
    }

    /** Transport bounds only. The enrollment controller must bind the native session and peer. */
    static void requirePayload(int type, byte[] payload) {
        if ((type != NativeAutoUnlockEnvelope.PROTOBUF_TYPE && type != ATTESTED_SETUP_RESPONSE
                && type != NativePhoneUnlocksWatch.CLASS_A_KEY_REQUEST
                && type != NativePairedUnlockStatus.REQUEST && type != NativePairedUnlockStatus.RESPONSE) || payload == null
                || payload.length == 0 || payload.length > NativeAutoUnlockEnvelope.MAX_PAYLOAD + 64)
            throw new IllegalArgumentException("Unsupported native Auto Unlock transport payload");
    }
}
