package dev.applewatchandroid.bridge;

/**
 * Security-bounded crypto callback for watchOS 1–5 {@code IDSUTunControlChannel}
 * ({@code IDSBTLink}) Class-D {@code SecMP v2} message encryption/decryption and
 * {@code IDSSocketPairOTRMessage (0x18)} {@code SecOTR} AKE signing.
 *
 * <p>Implementations hold or load the installation's persistent
 * {@link IdsMessageProtectionIdentity} inside the secret-store boundary so the protocol state
 * machine never touches raw private key material.</p>
 */
public interface IdsControlChannelCrypto {
    /** Apple {@code IDSDataProtectionClassC} wire enum value ({@code 0}). */
    int PROTECTION_CLASS_C = 0;
    /** Apple {@code IDSDataProtectionClassA} wire enum value ({@code 1}). */
    int PROTECTION_CLASS_A = 1;
    /** Apple {@code IDSDataProtectionClassD} wire enum value ({@code 2}). */
    int PROTECTION_CLASS_D = 2;

    /** Encrypts and signs an outbound control-channel payload for {@code peerClassDPublicKey}. */
    byte[] encryptControlMessage(byte[] plaintext, byte[] peerClassDPublicKey) throws Exception;

    /** Decrypts and verifies an inbound control-channel capsule signed by {@code peerClassDPublicKey}. */
    byte[] decryptControlMessage(byte[] encrypted, byte[] peerClassDPublicKey) throws Exception;

    /**
     * Diagnostic-only decryption using the local Class-D RSA private key when the peer's Class-D
     * public key was not persisted by a pre-fix pairing build.
     */
    default byte[] decryptControlMessageUnverified(byte[] encrypted) throws Exception {
        throw new UnsupportedOperationException("Unverified control-channel decryption is unavailable");
    }

    /**
     * Returns the local installation's 65-byte uncompressed P-256 ECDSA public signing point
     * ({@code 0x04 || X || Y}) for the given Apple {@code IDSDataProtectionClass} wire enum
     * ({@code 0=Class C, 1=Class A, 2=Class D}).
     */
    default byte[] copyLocalOtrSigningPoint(int wireProtectionClass) throws Exception {
        throw new UnsupportedOperationException("SecOTR signing identity is unavailable");
    }

    /**
     * Signs a 32-byte SecOTR AKE authentication hash ({@code mb}) using {@code SHA1withECDSA}
     * with the local installation's P-256 signing private key for {@code wireProtectionClass}
     * ({@code 0=Class C, 1=Class A, 2=Class D}).
     */
    default byte[] signOtrAkeHash(int wireProtectionClass, byte[] mbHash32) throws Exception {
        throw new UnsupportedOperationException("SecOTR AKE signing is unavailable");
    }
}
