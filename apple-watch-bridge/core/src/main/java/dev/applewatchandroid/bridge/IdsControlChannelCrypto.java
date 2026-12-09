package dev.applewatchandroid.bridge;

/**
 * Security-bounded crypto callback for watchOS 1–5 {@code IDSUTunControlChannel}
 * ({@code IDSBTLink}) Class-D {@code SecMP v2} message encryption and decryption.
 *
 * <p>Implementations hold or load the installation's persistent Class-D
 * {@link IdsMessageProtectionIdentity} inside the secret-store boundary so the protocol state
 * machine never touches raw private key material.</p>
 */
public interface IdsControlChannelCrypto {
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
}
