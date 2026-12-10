package dev.applewatchandroid.bridge;

import java.util.Arrays;
import org.bouncycastle.math.ec.rfc8032.Ed25519;

/** Native AKS signing-key records. A valid record/signature is not an unlock authorization. */
final class NativeAutoUnlockKeyCodec {
    private static final int RECORD_BYTES = 73;
    private static final int SIGNED_BYTES = 140;
    private static final int PUBLIC_KEY_OFFSET = 41;

    private NativeAutoUnlockKeyCodec() { }

    /** The first field is opaque; it is not assumed to be a portable private-key seed. */
    static byte[] unsignedRecord(byte[] opaque, int keyClass, byte[] publicKey) {
        if (opaque == null || opaque.length != 32 || publicKey == null || publicKey.length != 32
                || keyClass < 9 || keyClass > 11 || !Ed25519.validatePublicKeyFull(publicKey, 0)) throw invalid();
        byte[] record = new byte[RECORD_BYTES];
        record[0] = 0x30; record[1] = 0x47; record[2] = 4; record[3] = 32;
        System.arraycopy(opaque, 0, record, 4, 32);
        record[36] = 2; record[37] = 1; record[38] = (byte) keyClass;
        record[39] = 4; record[40] = 32;
        System.arraycopy(publicKey, 0, record, PUBLIC_KEY_OFFSET, 32);
        return record;
    }

    /** AKS signs the DER sequence contents, excluding the outer sequence tag and length. */
    static byte[] signingPayload(byte[] unsignedRecord) {
        validate(unsignedRecord);
        return Arrays.copyOfRange(unsignedRecord, 2, RECORD_BYTES);
    }

    static byte[] publicKey(byte[] unsignedRecord) {
        validate(unsignedRecord);
        return Arrays.copyOfRange(unsignedRecord, PUBLIC_KEY_OFFSET, RECORD_BYTES);
    }

    static byte[] signedPeerRecord(byte[] unsignedRecord, byte[] signature) {
        validate(unsignedRecord);
        if (signature == null || signature.length != Ed25519.SIGNATURE_SIZE) throw invalid();
        byte[] signed = new byte[SIGNED_BYTES];
        signed[0] = 0x30; signed[1] = (byte) 0x81; signed[2] = (byte) 0x89;
        signed[3] = (byte) 0x80; signed[4] = 64;
        System.arraycopy(signature, 0, signed, 5, 64);
        System.arraycopy(unsignedRecord, 2, signed, 69, RECORD_BYTES - 2);
        return signed;
    }

    /** Verify a locally signed peer record against both the expected peer and its trusted signer. */
    static boolean verifyPeerRecord(byte[] signedRecord, byte[] expectedPeer, byte[] trustedSigner) {
        validate(expectedPeer);
        validate(trustedSigner);
        if (signedRecord == null || signedRecord.length != SIGNED_BYTES || signedRecord[0] != 0x30
                || signedRecord[1] != (byte) 0x81 || signedRecord[2] != (byte) 0x89
                || signedRecord[3] != (byte) 0x80 || signedRecord[4] != 64) throw invalid();
        byte[] body = signingPayload(expectedPeer);
        try {
            if (!org.bouncycastle.util.Arrays.constantTimeAreEqual(
                    body.length, signedRecord, 69, body, 0)) return false;
            return Ed25519.verify(signedRecord, 5, trustedSigner, PUBLIC_KEY_OFFSET, body, 0, body.length);
        } finally { Arrays.fill(body, (byte) 0); }
    }

    private static void validate(byte[] record) {
        if (record == null || record.length != RECORD_BYTES || record[0] != 0x30 || record[1] != 0x47
                || record[2] != 4 || record[3] != 32 || record[36] != 2 || record[37] != 1
                || record[38] < 9 || record[38] > 11 || record[39] != 4 || record[40] != 32
                || !Ed25519.validatePublicKeyFull(record, PUBLIC_KEY_OFFSET)) throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid native Auto Unlock key record");
    }
}
