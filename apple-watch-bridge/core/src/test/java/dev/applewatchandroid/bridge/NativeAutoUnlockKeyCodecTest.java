package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.HexFormat;
import org.bouncycastle.math.ec.rfc8032.Ed25519;
import org.junit.Test;

public class NativeAutoUnlockKeyCodecTest {
    // Synthetic software peer and a signature from an owned, disposable iOS 17 keybag.
    // Neither is associated with an account, paired Watch, or phone's system keybag.
    private static final byte[] PEER = hex("30470420ccad9c7c309e867af890f3c7f31e2975fe0b75cd8e2ea6f3352a5feb657e1c4002010a0420ed03a564f4e36b3d53c478030a4ae6e398aea6ce715428255dc0e21b30b17c4c");
    private static final byte[] SIGNER = hex("30470420506b244e99acc151ca8685b7846937a205d4e8f000c5bb474241849a2416416602010a0420822bb036413ed9623681b581131f04d8edbbc74caf735436a309383718ab2393");
    private static final byte[] SIGNED = hex("308189804021e7019234601bd3724ea513c3f6e67e44d07e0a11198bfee4fbd83fdfe8fd26387fd449219d74e805d04a5e1a916e7d59b9d7d5f021e3aca7288377e92a450d0420ccad9c7c309e867af890f3c7f31e2975fe0b75cd8e2ea6f3352a5feb657e1c4002010a0420ed03a564f4e36b3d53c478030a4ae6e398aea6ce715428255dc0e21b30b17c4c");

    @Test public void reproducesNativeDerAndVerifiesNativeSignature() {
        assertArrayEquals(PEER, NativeAutoUnlockKeyCodec.unsignedRecord(
                Arrays.copyOfRange(PEER, 4, 36), 10, Arrays.copyOfRange(PEER, 41, 73)));
        assertArrayEquals(Arrays.copyOfRange(PEER, 2, 73), NativeAutoUnlockKeyCodec.signingPayload(PEER));
        assertArrayEquals(SIGNED, NativeAutoUnlockKeyCodec.signedPeerRecord(PEER, Arrays.copyOfRange(SIGNED, 5, 69)));
        assertTrue(NativeAutoUnlockKeyCodec.verifyPeerRecord(SIGNED, PEER, SIGNER));
    }

    @Test public void softwareEd25519SignatureUsesTheSameNativePayload() {
        byte[] seed = new byte[32], publicKey = new byte[32], signature = new byte[64];
        Arrays.fill(seed, (byte) 42);
        Ed25519.generatePublicKey(seed, 0, publicKey, 0);
        byte[] signer = NativeAutoUnlockKeyCodec.unsignedRecord(new byte[32], 10, publicKey);
        byte[] body = NativeAutoUnlockKeyCodec.signingPayload(PEER);
        Ed25519.sign(seed, 0, body, 0, body.length, signature, 0);
        assertTrue(NativeAutoUnlockKeyCodec.verifyPeerRecord(
                NativeAutoUnlockKeyCodec.signedPeerRecord(PEER, signature), PEER, signer));
        // Signing the entire DER object is a different signature and must fail.
        Ed25519.sign(seed, 0, PEER, 0, PEER.length, signature, 0);
        assertFalse(NativeAutoUnlockKeyCodec.verifyPeerRecord(
                NativeAutoUnlockKeyCodec.signedPeerRecord(PEER, signature), PEER, signer));
    }

    @Test public void rejectsTamperingAndWrongPeerOrSigner() {
        byte[] changed = SIGNED.clone(); changed[5] ^= 1;
        assertFalse(NativeAutoUnlockKeyCodec.verifyPeerRecord(changed, PEER, SIGNER));
        changed = PEER.clone(); changed[4] ^= 1;
        assertFalse(NativeAutoUnlockKeyCodec.verifyPeerRecord(SIGNED, changed, SIGNER));
        changed = PEER.clone(); changed[38] = 11;
        assertFalse(NativeAutoUnlockKeyCodec.verifyPeerRecord(SIGNED, changed, SIGNER));
        assertFalse(NativeAutoUnlockKeyCodec.verifyPeerRecord(SIGNED, PEER, PEER));
    }

    @Test public void rejectsNoncanonicalAndMalformedRecords() {
        for (int offset : new int[]{0, 1, 2, 3, 36, 37, 39, 40}) {
            byte[] changed = PEER.clone(); changed[offset] ^= 1;
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyCodec.signingPayload(changed));
        }
        for (byte[] bad : new byte[][]{null, new byte[0], Arrays.copyOf(PEER, 72), Arrays.copyOf(PEER, 74)}) {
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyCodec.signingPayload(bad));
        }
        for (int offset : new int[]{0, 1, 2, 3, 4}) {
            byte[] changed = SIGNED.clone(); changed[offset] ^= 1;
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyCodec.verifyPeerRecord(changed, PEER, SIGNER));
        }
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyCodec.verifyPeerRecord(
                Arrays.copyOf(SIGNED, 141), PEER, SIGNER));
    }

    @Test public void rejectsUnsupportedClassAndInvalidEd25519Point() {
        for (int keyClass : new int[]{0, 8, 12, 255}) {
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyCodec.unsignedRecord(
                    new byte[32], keyClass, Arrays.copyOfRange(PEER, 41, 73)));
        }
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyCodec.unsignedRecord(new byte[32], 10, new byte[32]));
        byte[] identity = new byte[32]; identity[0] = 1;
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyCodec.unsignedRecord(new byte[32], 10, identity));
        byte[] changed = SIGNER.clone(); Arrays.fill(changed, 41, 73, (byte) 0);
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyCodec.verifyPeerRecord(SIGNED, PEER, changed));
    }

    @Test public void buffersAreIndependentAndNoInputIsModified() {
        byte[] peer = PEER.clone(), signature = Arrays.copyOfRange(SIGNED, 5, 69);
        byte[] result = NativeAutoUnlockKeyCodec.signedPeerRecord(peer, signature);
        Arrays.fill(result, (byte) 0);
        assertArrayEquals(PEER, peer);
        assertArrayEquals(Arrays.copyOfRange(SIGNED, 5, 69), signature);
        byte[] payload = NativeAutoUnlockKeyCodec.signingPayload(peer);
        Arrays.fill(payload, (byte) 0);
        assertArrayEquals(PEER, peer);
    }

    private static byte[] hex(String value) { return HexFormat.of().parseHex(value); }
}
