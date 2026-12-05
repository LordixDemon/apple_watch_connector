package dev.applewatchandroid.bridge;

import org.bouncycastle.crypto.Digest;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.macs.HMac;
import org.bouncycastle.crypto.params.KeyParameter;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * RFC 7296 §2.15 shared-key PSK authenticator for legacy Strategy 3 {@code terminusLink}
 * OOBK pairing ({@code com.apple.networkrelay.companionlink.pairing.oobk}).
 *
 * <p>In PIN pairing mode, NetworkRelay uses the fixed 34-byte US-ASCII OOBK PSK
 * {@code "Apple Watch Pairing Bluetooth PIN!"} (verified live on {@code Watch5,11}).
 * Optional optical OOBK and SMP LTK derivations are also supported for extensibility.
 * All secret buffers and intermediate digests are zeroized on completion.</p>
 */
final class LegacyTerminusPskAuth {
    private static final byte[] KEY_PAD = "Key Pad for IKEv2".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] OOBK_ID_BYTES =
            LegacyWatchPairingCodec.TERMINUS_OOBK_KEY_ID.getBytes(StandardCharsets.US_ASCII);
    private static final byte[] GENERIC_BT_PIN_OOBK =
            "Apple Watch Pairing Bluetooth PIN!".getBytes(StandardCharsets.US_ASCII);

    enum AuthVariant {
        RFC7296_MACID
    }

    @FunctionalInterface
    interface PrfFn {
        byte[] apply(byte[] key, byte[] data);
    }

    static final class Material implements AutoCloseable {
        final byte[] smpLtk;
        final byte[] opticalOobKey16;

        Material(byte[] smpLtk, byte[] opticalOobKey16) {
            this.smpLtk = cloneOrNull(smpLtk);
            this.opticalOobKey16 = cloneOrNull(opticalOobKey16);
        }

        @Override
        public void close() {
            wipe(smpLtk);
            wipe(opticalOobKey16);
        }
    }

    static final class AuthMatch implements AutoCloseable {
        final String label;
        final byte[] psk;
        final AuthVariant variant;

        private AuthMatch(String label, byte[] psk, AuthVariant variant) {
            this.label = label;
            this.psk = psk;
            this.variant = variant;
        }

        @Override
        public void close() {
            wipe(psk);
        }
    }

    record MatchOutcome(AuthMatch match, int candidatesTested) {}

    private record Candidate(String label, byte[] secret) {}

    private LegacyTerminusPskAuth() {}

    static MatchOutcome findMatchingPsk(
            PrfFn prf,
            byte[] skPi,
            byte[] skPr,
            byte[] initiatorSaInitRaw,
            byte[] responderNonce,
            byte[] idiBody,
            byte[] idrBody,
            byte[] observedAuthMac,
            Material material) {
        if (prf == null || skPi == null || initiatorSaInitRaw == null
                || responderNonce == null || idiBody == null || observedAuthMac == null) {
            return new MatchOutcome(null, 0);
        }
        List<Candidate> candidates = buildCandidates(material);
        byte[] macId = prf.apply(skPi, idiBody);
        byte[] signedOctets = concat(initiatorSaInitRaw, responderNonce, macId);

        try {
            for (Candidate candidate : candidates) {
                if (candidate.secret == null) {
                    continue;
                }
                byte[] padded = prf.apply(candidate.secret, KEY_PAD);
                try {
                    if (matches(prf, padded, signedOctets, observedAuthMac)) {
                        return new MatchOutcome(
                                new AuthMatch(
                                        candidate.label + "/rfc7296",
                                        candidate.secret.clone(),
                                        AuthVariant.RFC7296_MACID),
                                candidates.size());
                    }
                } finally {
                    wipe(padded);
                }
            }
            return new MatchOutcome(null, candidates.size());
        } finally {
            wipe(macId);
            wipe(signedOctets);
            for (Candidate candidate : candidates) {
                wipe(candidate.secret);
            }
        }
    }

    static byte[] computeResponderAuthMac(
            PrfFn prf,
            byte[] psk,
            AuthVariant variant,
            byte[] skPr,
            byte[] responderSaInitRaw,
            byte[] initiatorNonce,
            byte[] idrBody) {
        byte[] macId = prf.apply(skPr, idrBody);
        byte[] signed = concat(responderSaInitRaw, initiatorNonce, macId);
        byte[] padded = prf.apply(psk, KEY_PAD);
        try {
            return prf.apply(padded, signed);
        } finally {
            wipe(macId);
            wipe(signed);
            wipe(padded);
        }
    }

    private static List<Candidate> buildCandidates(Material m) {
        List<Candidate> list = new ArrayList<>(5);
        list.add(new Candidate("nrGenericBtPinOobk", GENERIC_BT_PIN_OOBK.clone()));
        if (m != null && m.opticalOobKey16 != null && m.opticalOobKey16.length > 0) {
            list.add(new Candidate("opticalOob16", m.opticalOobKey16.clone()));
            list.add(new Candidate("opticalOob16_hkdf256_oobk_34",
                    hkdfSha256(null, m.opticalOobKey16, OOBK_ID_BYTES, 34)));
        }
        if (m != null && m.smpLtk != null && m.smpLtk.length > 0) {
            list.add(new Candidate("smpLtk", m.smpLtk.clone()));
            list.add(new Candidate("smpLtk_hkdf256_oobk_34",
                    hkdfSha256(null, m.smpLtk, OOBK_ID_BYTES, 34)));
        }
        return list;
    }

    private static boolean matches(PrfFn prf, byte[] key, byte[] data, byte[] observedAuthMac) {
        byte[] computed = prf.apply(key, data);
        try {
            if (computed.length != observedAuthMac.length) {
                return false;
            }
            int diff = 0;
            for (int i = 0; i < computed.length; i++) {
                diff |= computed[i] ^ observedAuthMac[i];
            }
            return diff == 0;
        } finally {
            wipe(computed);
        }
    }

    private static byte[] hkdfSha256(byte[] salt, byte[] ikm, byte[] info, int len) {
        Digest digest = new SHA256Digest();
        byte[] effectiveSalt = (salt == null || salt.length == 0) ? new byte[32] : salt;
        byte[] prk = hmac(digest, effectiveSalt, ikm);
        ByteArrayOutputStream okm = new ByteArrayOutputStream(len);
        byte[] prev = new byte[0];
        int counter = 1;
        try {
            while (okm.size() < len) {
                byte[] input = concat(prev, info, new byte[]{(byte) counter});
                byte[] next = hmac(digest, prk, input);
                wipe(input);
                wipe(prev);
                prev = next;
                okm.writeBytes(prev);
                counter++;
            }
            return Arrays.copyOf(okm.toByteArray(), len);
        } finally {
            wipe(prk);
            wipe(prev);
        }
    }

    private static byte[] hmac(Digest digest, byte[] key, byte[] data) {
        HMac mac = new HMac(digest);
        mac.init(new KeyParameter(key));
        mac.update(data, 0, data.length);
        byte[] out = new byte[mac.getMacSize()];
        mac.doFinal(out, 0);
        return out;
    }

    private static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] p : parts) {
            if (p != null) {
                total += p.length;
            }
        }
        byte[] out = new byte[total];
        int off = 0;
        for (byte[] p : parts) {
            if (p != null) {
                System.arraycopy(p, 0, out, off, p.length);
                off += p.length;
            }
        }
        return out;
    }

    private static byte[] cloneOrNull(byte[] v) {
        return v == null ? null : v.clone();
    }

    static void wipe(byte[] v) {
        if (v != null) {
            Arrays.fill(v, (byte) 0);
        }
    }
}
