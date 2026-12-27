package dev.applewatchandroid.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import org.bouncycastle.crypto.engines.AESEngine;
import org.bouncycastle.crypto.modes.GCMBlockCipher;
import org.bouncycastle.crypto.params.AEADParameters;
import org.bouncycastle.crypto.params.KeyParameter;
import org.bouncycastle.math.ec.rfc7748.X25519;
import org.bouncycastle.math.ec.rfc8032.Ed25519;

/**
 * One native AKS STS exchange, in either verified role. Packets must travel over an authenticated
 * paired channel. The legacy encrypted secret has no independent authentication tag; completing
 * this exchange authenticates the peer's ephemeral key, not its wrist/lock state or proximity.
 * This class never produces an Android unlock authorization.
 */
final class NativeAutoUnlockStsSession implements AutoCloseable {
    enum Role { INITIATOR, RESPONDER }
    private final Role role;
    private final byte[] remoteEphemeral = new byte[32];
    private byte[] responderKey;
    private final byte[] signingSeed;
    private final byte[] peerPublic;
    private final byte[] ephemeralPrivate = new byte[32];
    private final byte[] ephemeralPublic = new byte[32];
    private int state;

    NativeAutoUnlockStsSession(Role role, byte[] signingSeed, byte[] trustedPeerRecord, SecureRandom random) {
        if (role == null || signingSeed == null || signingSeed.length != 32 || random == null) throw invalid();
        this.role = role;
        peerPublic = NativeAutoUnlockKeyCodec.publicKey(trustedPeerRecord);
        this.signingSeed = signingSeed.clone();
        X25519.generatePrivateKey(random, ephemeralPrivate);
        X25519.scalarMultBase(ephemeralPrivate, 0, ephemeralPublic, 0);
    }

    byte[] start() {
        if (role != Role.INITIATOR || state != 0) { close(); throw invalid(); }
        state = 1;
        byte[] packet = new byte[36];
        packet[0] = 0x30; packet[1] = 0x22; packet[2] = (byte) 0x80; packet[3] = 32;
        System.arraycopy(ephemeralPublic, 0, packet, 4, 32);
        return packet;
    }

    /** Consume exactly one responder packet, and permanently erase this attempt on any result. */
    Finish finish(byte[] response) {
        return finish(response, null);
    }

    /**
     * Escrow authentication as initiator: the final 102-byte ASN.1 DER packet carries both the
     * counter-2 encrypted signature and the counter-3 encrypted 32-byte escrow secret.
     */
    Finish finishEscrow(byte[] response, byte[] escrowSecret) {
        if (escrowSecret == null || escrowSecret.length != 32) {
            close();
            throw invalid();
        }
        return finish(response, escrowSecret);
    }

    private Finish finish(byte[] response, byte[] escrowSecret) {
        byte[] key = null, signature = null, transcript = new byte[64];
        byte[] secret = null, localSignature = new byte[64], encryptedSignature = null;
        byte[] encryptedEscrow = null, packet = null;
        try {
            if (role != Role.INITIATOR || state != 1 || response == null || response.length != 137
                    || response[0] != 0x30 || response[1] != (byte) 0x81 || response[2] != (byte) 0x86
                    || response[3] != (byte) 0x80 || response[4] != 32
                    || response[37] != (byte) 0x81 || response[38] != 64
                    || response[103] != (byte) 0x82 || response[104] != 32) throw invalid();
            key = deriveKey(response, 5);
            signature = crypt(key, 0, response, 39, 64);
            System.arraycopy(response, 5, transcript, 0, 32);
            System.arraycopy(ephemeralPublic, 0, transcript, 32, 32);
            if (!Ed25519.verify(signature, 0, peerPublic, 0, transcript, 0, transcript.length)) throw invalid();
            secret = crypt(key, 1, response, 105, 32);
            System.arraycopy(ephemeralPublic, 0, transcript, 0, 32);
            System.arraycopy(response, 5, transcript, 32, 32);
            Ed25519.sign(signingSeed, 0, transcript, 0, transcript.length, localSignature, 0);
            encryptedSignature = crypt(key, 2, localSignature, 0, 64);
            packet = new byte[escrowSecret == null ? 68 : 102];
            packet[0] = 0x30; packet[1] = (byte) (packet.length - 2); packet[2] = (byte) 0x81; packet[3] = 64;
            System.arraycopy(encryptedSignature, 0, packet, 4, 64);
            if (escrowSecret != null) {
                encryptedEscrow = crypt(key, 3, escrowSecret, 0, 32);
                packet[68] = (byte) 0x82; packet[69] = 32;
                System.arraycopy(encryptedEscrow, 0, packet, 70, 32);
            }
            return new Finish(packet, secret);
        } catch (GeneralSecurityException | RuntimeException rejected) {
            throw invalid();
        } finally {
            for (byte[] value : new byte[][]{
                    key, signature, transcript, secret, localSignature, encryptedSignature, encryptedEscrow, packet}) {
                if (value != null) Arrays.fill(value, (byte) 0);
            }
            close();
        }
    }

    /** Respond to the peer's first packet; localSecret is a fresh pairing secret, never a PIN. */
    byte[] respond(byte[] first, byte[] localSecret) {
        byte[] transcript = new byte[64], signature = new byte[64], encryptedSignature = null, encryptedSecret = null;
        try {
            if (role != Role.RESPONDER || state != 0 || first == null || first.length != 36
                    || first[0] != 0x30 || first[1] != 0x22 || first[2] != (byte) 0x80 || first[3] != 32
                    || localSecret == null || localSecret.length != 32) throw invalid();
            responderKey = deriveKey(first, 4);
            System.arraycopy(first, 4, remoteEphemeral, 0, 32);
            System.arraycopy(ephemeralPublic, 0, transcript, 0, 32);
            System.arraycopy(remoteEphemeral, 0, transcript, 32, 32);
            Ed25519.sign(signingSeed, 0, transcript, 0, transcript.length, signature, 0);
            encryptedSignature = crypt(responderKey, 0, signature, 0, 64);
            encryptedSecret = crypt(responderKey, 1, localSecret, 0, 32);
            byte[] packet = new byte[137];
            packet[0] = 0x30; packet[1] = (byte) 0x81; packet[2] = (byte) 0x86;
            packet[3] = (byte) 0x80; packet[4] = 32;
            System.arraycopy(ephemeralPublic, 0, packet, 5, 32);
            packet[37] = (byte) 0x81; packet[38] = 64;
            System.arraycopy(encryptedSignature, 0, packet, 39, 64);
            packet[103] = (byte) 0x82; packet[104] = 32;
            System.arraycopy(encryptedSecret, 0, packet, 105, 32);
            state = 1;
            return packet;
        } catch (GeneralSecurityException | RuntimeException rejected) {
            close();
            throw invalid();
        } finally {
            for (byte[] value : new byte[][]{transcript, signature, encryptedSignature, encryptedSecret}) {
                if (value != null) Arrays.fill(value, (byte) 0);
            }
        }
    }

    /** Finish the responder exchange. This authenticates the peer, not an Android unlock. */
    void verifyFinal(byte[] packet) {
        byte[] token=finishResponder(packet);
        Arrays.fill(token,(byte)0);
    }

    /** Return the native 64-byte ranging token only after verifying the peer's final signature. */
    byte[] finishResponder(byte[] packet) {
        return finishResponder(packet,null,null,secret->{ });
    }

    /** Fresh native escrow authentication additionally proves the previously enrolled secret. */
    byte[] finishAuthentication(byte[] packet,byte[] previousSecret) {
        return finishAuthentication(packet,previousSecret,null,secret->{ });
    }

    /** One prior secret permits recovery when a final confirmation was lost. Both require a fresh signed proof. */
    byte[] finishAuthentication(byte[] packet,byte[] secret,byte[] previous,
            java.util.function.Consumer<byte[]> matchedSecret) {
        if(secret==null || secret.length!=32 || previous!=null && previous.length!=32 || matchedSecret==null) {
            close();throw invalid();
        }
        return finishResponder(packet,secret,previous,matchedSecret);
    }

    private byte[] finishResponder(byte[] packet,byte[] previousSecret,byte[] fallbackSecret,
            java.util.function.Consumer<byte[]> matchedSecret) {
        byte[] signature = null, transcript = new byte[64],receivedSecret=null;
        try {
            boolean authentication=previousSecret!=null;
            if (role != Role.RESPONDER || state != 1 || packet == null || packet.length != (authentication?102:68)
                    || packet[0] != 0x30 || packet[1] != (authentication?0x64:0x42)
                    || packet[2] != (byte) 0x81 || packet[3] != 64
                    || authentication && (packet[68]!=(byte)0x82 || packet[69]!=32)) throw invalid();
            signature = crypt(responderKey, 2, packet, 4, 64);
            System.arraycopy(remoteEphemeral, 0, transcript, 0, 32);
            System.arraycopy(ephemeralPublic, 0, transcript, 32, 32);
            if (!Ed25519.verify(signature, 0, peerPublic, 0, transcript, 0, transcript.length)) throw invalid();
            if(authentication) {
                receivedSecret=crypt(responderKey,3,packet,70,32);
                boolean primary=MessageDigest.isEqual(previousSecret,receivedSecret);
                boolean fallback=fallbackSecret!=null && MessageDigest.isEqual(fallbackSecret,receivedSecret);
                if(!(primary|fallback))throw invalid();
                matchedSecret.accept(receivedSecret);
            }
            var hkdf=new org.bouncycastle.crypto.generators.HKDFBytesGenerator(new org.bouncycastle.crypto.digests.SHA256Digest());
            hkdf.init(new org.bouncycastle.crypto.params.HKDFParameters(responderKey,null,
                    "session token\0".getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
            byte[] token=new byte[64];hkdf.generateBytes(token,0,token.length);return token;
        } catch (GeneralSecurityException | RuntimeException rejected) {
            throw invalid();
        } finally {
            Arrays.fill(transcript, (byte) 0);
            if (signature != null) Arrays.fill(signature, (byte) 0);
            if (receivedSecret != null) Arrays.fill(receivedSecret, (byte) 0);
            close();
        }
    }

    private byte[] deriveKey(byte[] remote, int offset) throws GeneralSecurityException {
        byte[] shared = new byte[32];
        try {
            if (!X25519.calculateAgreement(ephemeralPrivate, 0, remote, offset, shared, 0)) throw invalid();
            return MessageDigest.getInstance("SHA-256").digest(shared);
        } finally { Arrays.fill(shared, (byte) 0); }
    }

    /** AKS uses GCM's encryption stream without its tag, with a fresh per-field nonce. */
    private static byte[] crypt(byte[] key, int counter, byte[] input, int offset, int length)
            throws GeneralSecurityException {
        byte[] nonce = new byte[]{0, 0, 0, 0, 'S', 'T', 'S', '-', 'N', 'E', 'G', 'O', 'T', 'I', 'A', 'T'};
        byte[] stream = null;
        byte[] result = null;
        boolean ok = false;
        try {
            ByteBuffer.wrap(nonce).order(ByteOrder.LITTLE_ENDIAN).putInt(counter);
            // Use the portable implementation: Android's default provider can restrict GCM IV lengths.
            var cipher = GCMBlockCipher.newInstance(AESEngine.newInstance());
            cipher.init(true, new AEADParameters(new KeyParameter(key), 128, nonce));
            stream = new byte[length];
            cipher.processBytes(new byte[length], 0, length, stream, 0);
            result = new byte[length];
            for (int index = 0; index < length; index++) {
                result[index] = (byte) (input[offset + index] ^ stream[index]);
            }
            ok = true;
            return result;
        } finally {
            Arrays.fill(nonce, (byte) 0);
            if (stream != null) Arrays.fill(stream, (byte) 0);
            if (!ok && result != null) Arrays.fill(result, (byte) 0);
        }
    }

    @Override public void close() {
        state = 2;
        for (byte[] value : new byte[][]{signingSeed, peerPublic, ephemeralPrivate, ephemeralPublic, remoteEphemeral, responderKey}) {
            if (value != null) Arrays.fill(value, (byte) 0);
        }
        responderKey = null;
    }

    @Override public String toString() { return "NativeAutoUnlockSts[valuesRedacted=true]"; }

    static final class Finish implements AutoCloseable {
        private final byte[] packet;
        private final byte[] peerSecret;
        private boolean closed;
        private Finish(byte[] packet, byte[] peerSecret) {
            byte[] packetCopy = packet.clone();
            try {
                this.peerSecret = peerSecret.clone();
            } catch (Throwable failure) {
                Arrays.fill(packetCopy, (byte) 0);
                throw failure;
            }
            this.packet = packetCopy;
        }
        byte[] packet() { if (closed) throw invalid(); return packet.clone(); }
        byte[] peerSecret() { if (closed) throw invalid(); return peerSecret.clone(); }
        @Override public void close() { Arrays.fill(packet, (byte) 0); Arrays.fill(peerSecret, (byte) 0); closed = true; }
        @Override public String toString() { return "NativeAutoUnlockStsFinish[valuesRedacted=true]"; }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Native Auto Unlock STS exchange rejected");
    }
}
