package dev.applewatchandroid.bridge;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Compact versioned codec storing a legacy Apple Watch's {@code com.apple.private.alloy.idscredentials}
 * MessageProtection public keys (Class D required for {@code IDSUTunControlChannel} encryption,
 * plus optional Class C/A and peer IDS device UUID) inside {@link PairingSessionRecord#strategyExtension()}.
 */
public final class LegacyIdsPeerKeysCodec {
    private static final byte[] MAGIC = new byte[]{'A', 'W', 'K', '1'};
    private static final long FORMAT_VERSION = 1L;

    private LegacyIdsPeerKeysCodec() {
    }

    public static final class PeerKeys implements AutoCloseable {
        private byte[] classDPublicKey;
        private byte[] classCPublicKey;
        private byte[] classAPublicKey;
        private final String peerIdsDeviceId;
        private boolean closed;

        PeerKeys(byte[] classD, byte[] classC, byte[] classA, String peerIdsDeviceId) {
            this.classDPublicKey = classD == null ? null : classD.clone();
            this.classCPublicKey = classC == null ? null : classC.clone();
            this.classAPublicKey = classA == null ? null : classA.clone();
            this.peerIdsDeviceId = peerIdsDeviceId;
        }

        public byte[] copyClassDPublicKey() {
            return (closed || classDPublicKey == null) ? null : classDPublicKey.clone();
        }

        public byte[] copyClassCPublicKey() {
            return (closed || classCPublicKey == null) ? null : classCPublicKey.clone();
        }

        public byte[] copyClassAPublicKey() {
            return (closed || classAPublicKey == null) ? null : classAPublicKey.clone();
        }

        public String peerIdsDeviceId() {
            return peerIdsDeviceId;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            wipe(classDPublicKey);
            wipe(classCPublicKey);
            wipe(classAPublicKey);
            classDPublicKey = null;
            classCPublicKey = null;
            classAPublicKey = null;
        }
    }

    public static byte[] encode(
            byte[] classDPublicKey,
            byte[] classCPublicKey,
            byte[] classAPublicKey,
            String peerIdsDeviceId) {
        IdsMessageProtectionIdentity.validatePublic(classDPublicKey);
        if (classCPublicKey != null) {
            IdsMessageProtectionIdentity.validatePublic(classCPublicKey);
        }
        if (classAPublicKey != null) {
            IdsMessageProtectionIdentity.validatePublic(classAPublicKey);
        }
        String canonicalPeerId = null;
        if (peerIdsDeviceId != null && !peerIdsDeviceId.isBlank()) {
            canonicalPeerId = IdsDeviceIdentifier.canonical(peerIdsDeviceId);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("version", FORMAT_VERSION);
        root.put("D", classDPublicKey.clone());
        if (classCPublicKey != null) {
            root.put("C", classCPublicKey.clone());
        }
        if (classAPublicKey != null) {
            root.put("A", classAPublicKey.clone());
        }
        if (canonicalPeerId != null) {
            root.put("identifier", canonicalPeerId);
        }
        byte[] plist = null;
        try {
            plist = AppleBinaryPropertyList.encode(root);
            int total = MAGIC.length + plist.length;
            if (total > PairingSessionRecord.MAX_STRATEGY_EXTENSION_LENGTH) {
                throw new IllegalArgumentException("Legacy peer IDS keys extension exceeds limit");
            }
            byte[] out = new byte[total];
            System.arraycopy(MAGIC, 0, out, 0, MAGIC.length);
            System.arraycopy(plist, 0, out, MAGIC.length, plist.length);
            return out;
        } finally {
            IdsMessageProtectionIdentity.wipeValues(root);
            wipe(plist);
        }
    }

    public static PeerKeys decodeOrNull(byte[] strategyExtension) {
        if (strategyExtension == null
                || strategyExtension.length <= MAGIC.length
                || strategyExtension.length > PairingSessionRecord.MAX_STRATEGY_EXTENSION_LENGTH) {
            return null;
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (strategyExtension[i] != MAGIC[i]) {
                return null;
            }
        }
        byte[] plist = Arrays.copyOfRange(strategyExtension, MAGIC.length, strategyExtension.length);
        Object decoded = null;
        try {
            decoded = AppleBinaryPropertyList.decode(plist);
            if (!(decoded instanceof Map<?, ?> map) || !Long.valueOf(FORMAT_VERSION).equals(map.get("version"))) {
                return null;
            }
            if (!(map.get("D") instanceof byte[] classD)) {
                return null;
            }
            IdsMessageProtectionIdentity.validatePublic(classD);
            byte[] classC = null;
            if (map.get("C") instanceof byte[] cBytes) {
                IdsMessageProtectionIdentity.validatePublic(cBytes);
                classC = cBytes;
            }
            byte[] classA = null;
            if (map.get("A") instanceof byte[] aBytes) {
                IdsMessageProtectionIdentity.validatePublic(aBytes);
                classA = aBytes;
            }
            String peerId = null;
            if (map.get("identifier") instanceof String id && !id.isBlank()) {
                peerId = IdsDeviceIdentifier.canonical(id);
            }
            return new PeerKeys(classD, classC, classA, peerId);
        } catch (RuntimeException malformed) {
            return null;
        } finally {
            wipe(plist);
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    private static void wipe(byte[] value) {
        if (value != null) {
            Arrays.fill(value, (byte) 0);
        }
    }
}
