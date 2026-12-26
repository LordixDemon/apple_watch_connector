package dev.applewatchandroid.bridge;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Private stdin-only binary-plist IPC codec for Watch Apple Account sync requests
 * ({@value #SEND_PREFIX}).
 *
 * <p>Carries strictly the minimal transient fields needed for one {@code accountssync}
 * operation; never carries {@code sessionKeySk}, {@code encryptedSessionKey},
 * {@code sessionCookieC}, {@code continuationKeyUtf8}, {@code passwordResetKeyUtf8}, or
 * unrelated service tokens. All sensitive values are stored as wipeable {@code byte[]}
 * buffers and cleared unconditionally on {@link Request#close()}, validation failure, and
 * decode {@code finally}. Strictly Android API 33 compatible.</p>
 */
final class WatchAccountSyncIpcCodec {
    static final String SEND_PREFIX = "BRIDGE_WATCH_ACCOUNT_SYNC_SEND_V1:";
    static final int VERSION = 1;
    static final int MAX_FRAME = 64 * 1024;
    static final int MAX_PLIST_OBJECTS = 256;
    static final int MAX_FIELD_BYTES = WatchAccountSyncCodec.MAX_FIELD_BYTES;

    private static final Set<String> ALLOWED_KEYS = Set.of(
            "v",
            "pair",
            "epoch",
            "requestId",
            "deadlineMs",
            "op",
            "accountType",
            "skipInventoryCheck",
            "promptIdn",
            "appleId",
            "altDsid",
            "dsid",
            "petOrPassword",
            "plt",
            "idmsData",
            "rawPassword",
            "storefront",
            "targetIdentifier");

    private WatchAccountSyncIpcCodec() {
    }

    enum Operation {
        PUSH_ITUNES_STORE,
        PUSH_APPLE_ACCOUNT,
        DELETE_ACCOUNT,
        RESPOND_PROMPT,
        CANCEL_PROMPT
    }

    static final class Request implements AutoCloseable {
        private final UUID pair;
        private final UUID epoch;
        private final UUID requestId;
        private final long deadlineMs;
        private final Operation operation;
        private final String accountType;
        private final boolean skipInventoryCheck;
        private final UUID promptIdn;
        private final byte[] appleIdUtf8;
        private final byte[] altDsidUtf8;
        private final byte[] dsidUtf8;
        private final byte[] petOrPasswordUtf8;
        private final byte[] pltUtf8;
        private final byte[] idmsDataUtf8;
        private final byte[] rawPasswordUtf8;
        private final byte[] storefrontUtf8;
        private final byte[] targetIdentifierUtf8;
        private boolean destroyed;

        Request(
                UUID pair,
                UUID epoch,
                UUID requestId,
                long deadlineMs,
                Operation operation,
                String accountType,
                boolean skipInventoryCheck,
                UUID promptIdn,
                byte[] appleIdUtf8,
                byte[] altDsidUtf8,
                byte[] dsidUtf8,
                byte[] petOrPasswordUtf8,
                byte[] pltUtf8,
                byte[] idmsDataUtf8,
                byte[] rawPasswordUtf8,
                byte[] storefrontUtf8,
                byte[] targetIdentifierUtf8) {
            byte[] cAppleId = null;
            byte[] cAltDsid = null;
            byte[] cDsid = null;
            byte[] cPet = null;
            byte[] cPlt = null;
            byte[] cIdmsData = null;
            byte[] cRawPassword = null;
            byte[] cStorefront = null;
            byte[] cTargetIdentifier = null;
            boolean ok = false;
            try {
                if (pair == null || epoch == null || requestId == null
                        || deadlineMs < 1L || operation == null) {
                    throw new IllegalArgumentException("Invalid Watch account sync IPC header");
                }
                validateAccountTypeAndPrompt(operation, accountType, promptIdn);

                cAppleId = cloneValidatedUtf8Field(appleIdUtf8);
                cAltDsid = cloneValidatedUtf8Field(altDsidUtf8);
                cDsid = cloneValidatedUtf8Field(dsidUtf8);
                cPet = cloneValidatedUtf8Field(petOrPasswordUtf8);
                cPlt = cloneValidatedUtf8Field(pltUtf8);
                cIdmsData = cloneValidatedUtf8Field(idmsDataUtf8);
                cRawPassword = cloneValidatedUtf8Field(rawPasswordUtf8);
                cStorefront = cloneValidatedUtf8Field(storefrontUtf8);
                cTargetIdentifier = cloneValidatedUtf8Field(targetIdentifierUtf8);

                validateOperationMaterial(
                        operation,
                        promptIdn,
                        cAppleId,
                        cDsid,
                        cPet,
                        cPlt,
                        cIdmsData,
                        cRawPassword,
                        cTargetIdentifier);
                ok = true;
            } finally {
                if (!ok) {
                    wipe(cAppleId);
                    wipe(cAltDsid);
                    wipe(cDsid);
                    wipe(cPet);
                    wipe(cPlt);
                    wipe(cIdmsData);
                    wipe(cRawPassword);
                    wipe(cStorefront);
                    wipe(cTargetIdentifier);
                }
            }
            this.pair = pair;
            this.epoch = epoch;
            this.requestId = requestId;
            this.deadlineMs = deadlineMs;
            this.operation = operation;
            this.accountType = accountType;
            this.skipInventoryCheck = skipInventoryCheck;
            this.promptIdn = promptIdn;
            this.appleIdUtf8 = cAppleId;
            this.altDsidUtf8 = cAltDsid;
            this.dsidUtf8 = cDsid;
            this.petOrPasswordUtf8 = cPet;
            this.pltUtf8 = cPlt;
            this.idmsDataUtf8 = cIdmsData;
            this.rawPasswordUtf8 = cRawPassword;
            this.storefrontUtf8 = cStorefront;
            this.targetIdentifierUtf8 = cTargetIdentifier;
        }

        UUID pair() { return pair; }
        UUID epoch() { return epoch; }
        UUID requestId() { return requestId; }
        long deadlineMs() { return deadlineMs; }
        Operation operation() { return operation; }
        String accountType() { return accountType; }
        boolean skipInventoryCheck() { return skipInventoryCheck; }
        UUID promptIdn() { return promptIdn; }

        byte[] appleIdUtf8() { return copyIfAlive(appleIdUtf8); }
        byte[] altDsidUtf8() { return copyIfAlive(altDsidUtf8); }
        byte[] dsidUtf8() { return copyIfAlive(dsidUtf8); }
        byte[] petOrPasswordUtf8() { return copyIfAlive(petOrPasswordUtf8); }
        byte[] promptCredentialUtf8() { return copyIfAlive(petOrPasswordUtf8); }
        byte[] pltUtf8() { return copyIfAlive(pltUtf8); }
        byte[] idmsDataUtf8() { return copyIfAlive(idmsDataUtf8); }
        byte[] rawPasswordUtf8() { return copyIfAlive(rawPasswordUtf8); }
        byte[] storefrontUtf8() { return copyIfAlive(storefrontUtf8); }
        byte[] targetIdentifierUtf8() { return copyIfAlive(targetIdentifierUtf8); }

        boolean isDestroyed() {
            return destroyed;
        }

        byte[] encode() {
            return WatchAccountSyncIpcCodec.encode(this);
        }

        void destroy() {
            destroyed = true;
            wipe(appleIdUtf8);
            wipe(altDsidUtf8);
            wipe(dsidUtf8);
            wipe(petOrPasswordUtf8);
            wipe(pltUtf8);
            wipe(idmsDataUtf8);
            wipe(rawPasswordUtf8);
            wipe(storefrontUtf8);
            wipe(targetIdentifierUtf8);
        }

        @Override
        public void close() {
            destroy();
        }

        @Override
        public String toString() {
            return "WatchAccountSyncIpcRequest[values withheld]";
        }

        private void requireOpen() {
            if (destroyed) {
                throw new IllegalStateException("WatchAccountSyncIpcRequest is destroyed");
            }
        }

        private byte[] copyIfAlive(byte[] field) {
            return destroyed || field == null ? null : field.clone();
        }
    }

    // -------------------------------------------------------------------------
    // Minimal-Subset Factory Methods from AppleAccountVaultCodec.VaultRecord
    // -------------------------------------------------------------------------

    static Request fromVaultForITunesStore(
            UUID pair,
            UUID epoch,
            UUID requestId,
            long deadlineMs,
            AppleAccountVaultCodec.VaultRecord vault,
            byte[] optionalRawPasswordUtf8,
            byte[] optionalStorefrontUtf8,
            boolean skipInventoryCheck) {
        if (vault == null || vault.isDestroyed()) {
            throw new IllegalArgumentException("Apple account vault record is absent or destroyed");
        }
        byte[] appleId = null;
        byte[] altDsid = null;
        byte[] dsid = null;
        byte[] pet = null;
        byte[] plt = null;
        try {
            appleId = vault.appleIdUtf8();
            altDsid = vault.altDsidUtf8();
            dsid = vault.dsidUtf8();
            pet = vault.petTokenUtf8();
            if (!hasBytes(pet)) {
                wipe(pet);
                pet = null;
                try (AppleAccountVaultCodec.TokenEntry petEntry =
                             vault.copyServiceToken(AppleAccountVaultCodec.TOKEN_PET)) {
                    if (petEntry != null) {
                        pet = petEntry.valueUtf8();
                    }
                }
            }
            try (AppleAccountVaultCodec.TokenEntry pltEntry =
                         vault.copyServiceToken(AppleAccountVaultCodec.TOKEN_PLT)) {
                if (pltEntry != null) {
                    plt = pltEntry.valueUtf8();
                }
            }
            return new Request(
                    pair,
                    epoch,
                    requestId,
                    deadlineMs,
                    Operation.PUSH_ITUNES_STORE,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                    skipInventoryCheck,
                    null,
                    appleId,
                    altDsid,
                    dsid,
                    pet,
                    plt,
                    null,
                    optionalRawPasswordUtf8,
                    optionalStorefrontUtf8,
                    null);
        } finally {
            wipe(appleId);
            wipe(altDsid);
            wipe(dsid);
            wipe(pet);
            wipe(plt);
        }
    }

    static Request fromVaultForAppleAccount(
            UUID pair,
            UUID epoch,
            UUID requestId,
            long deadlineMs,
            AppleAccountVaultCodec.VaultRecord vault,
            byte[] optionalRawPasswordUtf8,
            boolean skipInventoryCheck) {
        if (vault == null || vault.isDestroyed()) {
            throw new IllegalArgumentException("Apple account vault record is absent or destroyed");
        }
        byte[] appleId = null;
        byte[] altDsid = null;
        byte[] dsid = null;
        byte[] plt = null;
        byte[] idmsData = null;
        try {
            appleId = vault.appleIdUtf8();
            altDsid = vault.altDsidUtf8();
            dsid = vault.dsidUtf8();
            try (AppleAccountVaultCodec.TokenEntry pltEntry =
                         vault.copyServiceToken(AppleAccountVaultCodec.TOKEN_PLT)) {
                if (pltEntry != null) {
                    plt = pltEntry.valueUtf8();
                }
            }
            idmsData = vault.idmsDataUtf8();
            if (!hasBytes(idmsData)) {
                wipe(idmsData);
                idmsData = null;
                try (AppleAccountVaultCodec.TokenEntry idmsEntry =
                             vault.copyServiceToken(AppleAccountVaultCodec.TOKEN_IDMSDATA)) {
                    if (idmsEntry != null) {
                        idmsData = idmsEntry.valueUtf8();
                    }
                }
            }
            // Populate Yorktown PLT + idmsData atomically as a pair ONLY when both are non-empty.
            byte[] pairPlt = hasBytes(plt) && hasBytes(idmsData) ? plt : null;
            byte[] pairIdms = hasBytes(plt) && hasBytes(idmsData) ? idmsData : null;
            return new Request(
                    pair,
                    epoch,
                    requestId,
                    deadlineMs,
                    Operation.PUSH_APPLE_ACCOUNT,
                    WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                    skipInventoryCheck,
                    null,
                    appleId,
                    altDsid,
                    dsid,
                    null,
                    pairPlt,
                    pairIdms,
                    optionalRawPasswordUtf8,
                    null,
                    null);
        } finally {
            wipe(appleId);
            wipe(altDsid);
            wipe(dsid);
            wipe(plt);
            wipe(idmsData);
        }
    }

    static Request fromVaultForDelete(
            UUID pair,
            UUID epoch,
            UUID requestId,
            long deadlineMs,
            AppleAccountVaultCodec.VaultRecord vault,
            String accountType,
            byte[] optionalTargetIdentifierUtf8) {
        if (vault == null || vault.isDestroyed()) {
            throw new IllegalArgumentException("Apple account vault record is absent or destroyed");
        }
        byte[] appleId = null;
        byte[] altDsid = null;
        byte[] dsid = null;
        try {
            appleId = vault.appleIdUtf8();
            altDsid = vault.altDsidUtf8();
            dsid = vault.dsidUtf8();
            return new Request(
                    pair,
                    epoch,
                    requestId,
                    deadlineMs,
                    Operation.DELETE_ACCOUNT,
                    accountType,
                    true,
                    null,
                    appleId,
                    altDsid,
                    dsid,
                    null,
                    null,
                    null,
                    null,
                    null,
                    optionalTargetIdentifierUtf8);
        } finally {
            wipe(appleId);
            wipe(altDsid);
            wipe(dsid);
        }
    }

    static Request forPromptResponse(
            UUID pair,
            UUID epoch,
            UUID requestId,
            long deadlineMs,
            UUID promptIdn,
            byte[] credentialUtf8) {
        return new Request(
                pair,
                epoch,
                requestId,
                deadlineMs,
                Operation.RESPOND_PROMPT,
                null,
                true,
                promptIdn,
                null,
                null,
                null,
                credentialUtf8,
                null,
                null,
                null,
                null,
                null);
    }

    static Request forPromptCancel(
            UUID pair,
            UUID epoch,
            UUID requestId,
            long deadlineMs,
            UUID promptIdn) {
        return new Request(
                pair,
                epoch,
                requestId,
                deadlineMs,
                Operation.CANCEL_PROMPT,
                null,
                true,
                promptIdn,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    // -------------------------------------------------------------------------
    // Binary Plist IPC Encode / Decode
    // -------------------------------------------------------------------------

    static byte[] encode(Request request) {
        if (request == null) {
            throw new IllegalArgumentException("Missing Watch account sync IPC request");
        }
        request.requireOpen();
        LinkedHashMap<String, Object> map = new LinkedHashMap<>();
        try {
            map.put("v", Long.valueOf(VERSION));
            map.put("pair", request.pair.toString());
            map.put("epoch", request.epoch.toString());
            map.put("requestId", request.requestId.toString());
            map.put("deadlineMs", Long.valueOf(request.deadlineMs));
            map.put("op", request.operation.name());
            if (request.accountType != null) {
                map.put("accountType", request.accountType);
            }
            map.put("skipInventoryCheck", Boolean.valueOf(request.skipInventoryCheck));
            if (request.promptIdn != null) {
                map.put("promptIdn", request.promptIdn.toString());
            }
            putIfPresent(map, "appleId", request.appleIdUtf8());
            putIfPresent(map, "altDsid", request.altDsidUtf8());
            putIfPresent(map, "dsid", request.dsidUtf8());
            putIfPresent(map, "petOrPassword", request.petOrPasswordUtf8());
            putIfPresent(map, "plt", request.pltUtf8());
            putIfPresent(map, "idmsData", request.idmsDataUtf8());
            putIfPresent(map, "rawPassword", request.rawPasswordUtf8());
            putIfPresent(map, "storefront", request.storefrontUtf8());
            putIfPresent(map, "targetIdentifier", request.targetIdentifierUtf8());

            byte[] encoded = AppleBinaryPropertyList.encodeBounded(map, MAX_FRAME);
            if (encoded.length > MAX_FRAME) {
                wipe(encoded);
                throw new IllegalArgumentException("Watch account sync IPC frame exceeds limit");
            }
            return encoded;
        } finally {
            BoundedXmlPlistParser.wipeDecodedGraph(map);
        }
    }

    static Request decode(byte[] frame) {
        if (frame == null || frame.length == 0 || frame.length > MAX_FRAME) {
            throw new IllegalArgumentException("Invalid Watch account sync IPC frame size");
        }
        Object decoded = AppleBinaryPropertyList.decodeBounded(
                frame, MAX_FRAME, MAX_PLIST_OBJECTS, true);
        try {
            if (!(decoded instanceof Map<?, ?> map)) {
                throw new IllegalArgumentException("Watch account sync IPC root is not a dictionary");
            }
            for (Object key : map.keySet()) {
                if (!(key instanceof String name) || !ALLOWED_KEYS.contains(name)) {
                    throw new IllegalArgumentException("Unexpected Watch account sync IPC field");
                }
            }
            if (!Long.valueOf(VERSION).equals(map.get("v"))) {
                throw new IllegalArgumentException("Unsupported Watch account sync IPC version");
            }
            UUID pair = requireCanonicalUuid(map.get("pair"), "pair");
            UUID epoch = requireCanonicalUuid(map.get("epoch"), "epoch");
            UUID requestId = requireCanonicalUuid(map.get("requestId"), "requestId");
            Object rawDeadline = map.get("deadlineMs");
            if (!(rawDeadline instanceof Long deadlineMs) || deadlineMs.longValue() < 1L) {
                throw new IllegalArgumentException("Invalid Watch account sync IPC deadline");
            }
            Object rawOp = map.get("op");
            if (!(rawOp instanceof String opName)) {
                throw new IllegalArgumentException("Missing Watch account sync IPC operation");
            }
            Operation op;
            try {
                op = Operation.valueOf(opName);
            } catch (IllegalArgumentException badOp) {
                throw new IllegalArgumentException("Unknown Watch account sync IPC operation", badOp);
            }
            String accountType = optionalString(map.get("accountType"), "accountType");
            boolean skipInventoryCheck = false;
            Object rawSkip = map.get("skipInventoryCheck");
            if (rawSkip != null) {
                if (!(rawSkip instanceof Boolean flag)) {
                    throw new IllegalArgumentException("Invalid skipInventoryCheck field");
                }
                skipInventoryCheck = flag.booleanValue();
            }
            UUID promptIdn = null;
            if (map.get("promptIdn") != null) {
                promptIdn = requireCanonicalUuid(map.get("promptIdn"), "promptIdn");
            }

            return new Request(
                    pair,
                    epoch,
                    requestId,
                    deadlineMs.longValue(),
                    op,
                    accountType,
                    skipInventoryCheck,
                    promptIdn,
                    optionalBytes(map.get("appleId")),
                    optionalBytes(map.get("altDsid")),
                    optionalBytes(map.get("dsid")),
                    optionalBytes(map.get("petOrPassword")),
                    optionalBytes(map.get("plt")),
                    optionalBytes(map.get("idmsData")),
                    optionalBytes(map.get("rawPassword")),
                    optionalBytes(map.get("storefront")),
                    optionalBytes(map.get("targetIdentifier")));
        } finally {
            BoundedXmlPlistParser.wipeDecodedGraph(decoded);
        }
    }

    // -------------------------------------------------------------------------
    // Validation & Wipe Helpers
    // -------------------------------------------------------------------------

    private static void validateAccountTypeAndPrompt(
            Operation op,
            String accountType,
            UUID promptIdn) {
        switch (op) {
            case PUSH_ITUNES_STORE -> {
                if (!WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE.equals(accountType)) {
                    throw new IllegalArgumentException("PUSH_ITUNES_STORE requires iTunesStore accountType");
                }
                if (promptIdn != null) {
                    throw new IllegalArgumentException("Push operation must not carry promptIdn");
                }
            }
            case PUSH_APPLE_ACCOUNT -> {
                if (!WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT.equals(accountType)) {
                    throw new IllegalArgumentException("PUSH_APPLE_ACCOUNT requires AppleAccount accountType");
                }
                if (promptIdn != null) {
                    throw new IllegalArgumentException("Push operation must not carry promptIdn");
                }
            }
            case DELETE_ACCOUNT -> {
                if (!WatchAccountsInfoCodec.isValidAccountType(accountType)) {
                    throw new IllegalArgumentException("DELETE_ACCOUNT requires valid accountType");
                }
                if (promptIdn != null) {
                    throw new IllegalArgumentException("Delete operation must not carry promptIdn");
                }
            }
            case RESPOND_PROMPT, CANCEL_PROMPT -> {
                if (accountType != null && !WatchAccountsInfoCodec.isValidAccountType(accountType)) {
                    throw new IllegalArgumentException("Invalid optional accountType on prompt operation");
                }
                if (promptIdn == null) {
                    throw new IllegalArgumentException("Prompt operation requires promptIdn");
                }
            }
        }
    }

    private static void validateOperationMaterial(
            Operation op,
            UUID promptIdn,
            byte[] appleIdUtf8,
            byte[] dsidUtf8,
            byte[] petOrPasswordUtf8,
            byte[] pltUtf8,
            byte[] idmsDataUtf8,
            byte[] rawPasswordUtf8,
            byte[] targetIdentifierUtf8) {
        switch (op) {
            case PUSH_ITUNES_STORE -> {
                if (!hasBytes(appleIdUtf8)
                        || (!hasBytes(petOrPasswordUtf8) && !hasBytes(rawPasswordUtf8))) {
                    throw new IllegalArgumentException(
                            "PUSH_ITUNES_STORE requires appleId and PET or password");
                }
            }
            case PUSH_APPLE_ACCOUNT -> {
                boolean yorktown = hasBytes(pltUtf8) && hasBytes(idmsDataUtf8);
                if (!hasBytes(appleIdUtf8) || (!yorktown && !hasBytes(rawPasswordUtf8))) {
                    throw new IllegalArgumentException(
                            "PUSH_APPLE_ACCOUNT requires appleId and PLT+idmsdata or rawPassword");
                }
            }
            case DELETE_ACCOUNT -> {
                if (!hasBytes(targetIdentifierUtf8) && !hasBytes(appleIdUtf8) && !hasBytes(dsidUtf8)) {
                    throw new IllegalArgumentException(
                            "DELETE_ACCOUNT requires targetIdentifier, appleId, or dsid");
                }
            }
            case RESPOND_PROMPT -> {
                if (promptIdn == null || !hasBytes(petOrPasswordUtf8)) {
                    throw new IllegalArgumentException("RESPOND_PROMPT requires promptIdn and credential");
                }
            }
            case CANCEL_PROMPT -> {
                if (promptIdn == null) {
                    throw new IllegalArgumentException("CANCEL_PROMPT requires promptIdn");
                }
            }
        }
    }

    private static void putIfPresent(Map<String, Object> target, String key, byte[] val) {
        if (val != null && val.length > 0) {
            target.put(key, val);
        } else {
            wipe(val);
        }
    }

    private static UUID requireCanonicalUuid(Object raw, String label) {
        if (!(raw instanceof String text)) {
            throw new IllegalArgumentException("Missing Watch account sync IPC UUID: " + label);
        }
        return BridgeCodecSupport.parseCanonicalUuid(text);
    }

    private static String optionalString(Object raw, String label) {
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof String text)) {
            throw new IllegalArgumentException("Invalid Watch account sync IPC string: " + label);
        }
        return text;
    }

    private static byte[] optionalBytes(Object raw) {
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof byte[] bytes) || bytes.length > MAX_FIELD_BYTES) {
            throw new IllegalArgumentException("Invalid Watch account sync IPC binary field");
        }
        return bytes.length == 0 ? null : bytes;
    }

    private static byte[] cloneValidatedUtf8Field(byte[] source) {
        if (source == null || source.length == 0) {
            return null;
        }
        if (source.length > MAX_FIELD_BYTES) {
            throw new IllegalArgumentException("Watch account sync IPC field exceeds max size");
        }
        if (!AppleBinaryPropertyList.isValidUtf8(source, 0, source.length)) {
            throw new IllegalArgumentException("Watch account sync IPC field is not valid UTF-8");
        }
        return source.clone();
    }

    private static boolean hasBytes(byte[] bytes) {
        return bytes != null && bytes.length > 0;
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }
}
