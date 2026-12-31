package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Phase A3 binary-verified {@code watchOS 26.2 (23S303)} {@code ACRemoteDeviceMessage}
 * ({@code NSKeyedArchiver} over {@code com.apple.private.alloy.accountssync}
 * {@code COMMAND_DATA 0x00}) and sanitized {@code BRIDGE_WATCH_ACCOUNT_SYNC_V1:} JSON codec.
 *
 * <p>Never allocates immutable {@code java.lang.String} instances for account credentials,
 * passwords, tokens, emails, DSIDs, altDSIDs, or identifiers during archive encoding; all
 * sensitive strings use {@link AppleBinaryPropertyList.WipeableUtf8String} wiped inside
 * {@link KeyedArchiverCodec.Builder#close()}. Strictly Android API 33 compatible.</p>
 */
final class WatchAccountSyncCodec {
    static final int VERSION = 1;
    static final String BRIDGE_PREFIX = "BRIDGE_WATCH_ACCOUNT_SYNC_V1:";
    static final String DESKTOP_PREFIX = "DESKTOP_WATCH_ACCOUNT_SYNC_V1:";

    static final int MAX_ARCHIVE_BYTES = 128 * 1024;
    static final int MAX_ARCHIVE_OBJECTS = 1024;
    static final int MAX_JSON_BYTES = 8 * 1024;
    static final int MAX_FIELD_BYTES = 8192;

    static final String ACCOUNT_TYPE_ITUNES_STORE = "com.apple.account.iTunesStore";
    static final String ACCOUNT_TYPE_APPLE_ACCOUNT = "com.apple.account.AppleAccount";
    static final String ACCOUNT_TYPE_IDMS = "com.apple.account.idms";

    static final String CMD_NEW = "new";
    static final String CMD_CHANGED = "changed";
    static final String CMD_DELETED = "deleted";
    static final String CMD_AUTH = "auth";
    static final String CMD_PROMPT = "prompt";
    static final String CMD_FETCH_ACCOUNTS = "fetch-accounts";
    static final String CMD_DELETE_ALL = "delete-all";
    static final String CMD_INVALIDATE_CACHE = "invalidate-fetched-accounts-cache";

    static final String OPT_ASK_FOR_REPLY = "ACAskForReply";
    static final String OPT_PASSWORDLESS_TOKEN = "AASaveOptionPasswordlessToken";
    static final String OPT_IDMS_DATA_TOKEN = "AASaveOptionIdmsDataToken";
    /** Explicitly NEVER emitted outbound (verified companion-proxy guard). */
    static final String OPT_COMPANION_UDID = "AASaveOptionCompanionDeviceUDID";
    /** Explicitly NEVER emitted outbound (verified companion-proxy guard). */
    static final String OPT_COMPANION_CLIENT_INFO = "AASaveOptionCompanionDeviceClientInfo";
    static final String OPT_PROXIED_DEVICE_DATA = "AAErrorDetailsProxiedDeviceData";

    static final String AC_ERROR_DOMAIN = "ACErrorDomain";
    static final long AC_ERROR_UNKNOWN = 1L;
    static final long AC_ERROR_ACCOUNT_ALREADY_EXISTS = 5L;
    static final long AC_ERROR_UNSUPPORTED_COMMAND = 20L;

    private static final int MAX_COMMAND_LEN = 64;
    private static final int MAX_OPERATION_LEN = 64;
    private static final Set<String> PUSH_COMMANDS = Set.of(CMD_NEW, CMD_CHANGED, CMD_AUTH);

    private static final Set<String> SNAPSHOT_KEYS = Set.of(
            "version",
            "pair",
            "epoch",
            "revision",
            "observedAtMs",
            "state",
            "lastOperation",
            "lastAccountType",
            "lastCommand",
            "lastReplySuccess",
            "lastErrorDomain",
            "lastErrorCode",
            "lastErrorReason",
            "lastErrorChain",
            "pendingPromptIdn",
            "pendingPromptAccountType",
            "pendingPromptObservedAtMs",
            "verificationPending");

    private WatchAccountSyncCodec() {
    }

    enum SyncState {
        IDLE,
        SYNCING,
        SYNCED,
        FAILED,
        PROMPT_PENDING
    }

    // -------------------------------------------------------------------------
    // Zero-String Strict Signed 64-Bit Decimal DSID Parser
    // -------------------------------------------------------------------------

    static long parseDecimalLong(byte[] ascii) {
        if (ascii == null || ascii.length == 0 || ascii.length > 20) {
            throw new IllegalArgumentException("Invalid decimal DSID length");
        }
        int i = 0;
        boolean negative = false;
        long limit = -Long.MAX_VALUE;
        int first = ascii[0] & 0xff;
        if (first == '-') {
            negative = true;
            limit = Long.MIN_VALUE;
            i = 1;
        } else if (first == '+') {
            i = 1;
        }
        if (i >= ascii.length) {
            throw new IllegalArgumentException("Invalid decimal DSID digits");
        }
        long multmin = limit / 10L;
        long result = 0L;
        while (i < ascii.length) {
            int b = ascii[i++] & 0xff;
            if (b < '0' || b > '9') {
                throw new IllegalArgumentException("Invalid decimal DSID character");
            }
            int digit = b - '0';
            if (result < multmin) {
                throw new IllegalArgumentException("Decimal DSID overflow");
            }
            result *= 10L;
            if (result < limit + digit) {
                throw new IllegalArgumentException("Decimal DSID overflow");
            }
            result -= digit;
        }
        return negative ? result : -result;
    }

    // -------------------------------------------------------------------------
    // Wipeable Parameter Containers
    // -------------------------------------------------------------------------

    static final class AccountPushParams implements AutoCloseable {
        private final byte[] identifierUtf8;
        private final byte[] appleIdUtf8;
        private final byte[] altDsidUtf8;
        private final byte[] dsidUtf8;
        private final byte[] petOrPasswordUtf8;
        private final byte[] pltUtf8;
        private final byte[] idmsDataUtf8;
        private final byte[] rawPasswordUtf8;
        private final byte[] storefrontUtf8;
        private boolean destroyed;

        AccountPushParams(
                byte[] identifierUtf8,
                byte[] appleIdUtf8,
                byte[] altDsidUtf8,
                byte[] dsidUtf8,
                byte[] petOrPasswordUtf8,
                byte[] pltUtf8,
                byte[] idmsDataUtf8,
                byte[] rawPasswordUtf8,
                byte[] storefrontUtf8) {
            byte[] cIdentifier = null;
            byte[] cAppleId = null;
            byte[] cAltDsid = null;
            byte[] cDsid = null;
            byte[] cPet = null;
            byte[] cPlt = null;
            byte[] cIdmsData = null;
            byte[] cRawPassword = null;
            byte[] cStorefront = null;
            boolean ok = false;
            try {
                cIdentifier = cloneBounded(identifierUtf8);
                cAppleId = cloneBounded(appleIdUtf8);
                cAltDsid = cloneBounded(altDsidUtf8);
                cDsid = cloneBounded(dsidUtf8);
                cPet = cloneBounded(petOrPasswordUtf8);
                cPlt = cloneBounded(pltUtf8);
                cIdmsData = cloneBounded(idmsDataUtf8);
                cRawPassword = cloneBounded(rawPasswordUtf8);
                cStorefront = cloneBounded(storefrontUtf8);
                ok = true;
            } finally {
                if (!ok) {
                    wipe(cIdentifier);
                    wipe(cAppleId);
                    wipe(cAltDsid);
                    wipe(cDsid);
                    wipe(cPet);
                    wipe(cPlt);
                    wipe(cIdmsData);
                    wipe(cRawPassword);
                    wipe(cStorefront);
                }
            }
            this.identifierUtf8 = cIdentifier;
            this.appleIdUtf8 = cAppleId;
            this.altDsidUtf8 = cAltDsid;
            this.dsidUtf8 = cDsid;
            this.petOrPasswordUtf8 = cPet;
            this.pltUtf8 = cPlt;
            this.idmsDataUtf8 = cIdmsData;
            this.rawPasswordUtf8 = cRawPassword;
            this.storefrontUtf8 = cStorefront;
        }

        boolean isDestroyed() {
            return destroyed;
        }

        void destroy() {
            destroyed = true;
            wipe(identifierUtf8);
            wipe(appleIdUtf8);
            wipe(altDsidUtf8);
            wipe(dsidUtf8);
            wipe(petOrPasswordUtf8);
            wipe(pltUtf8);
            wipe(idmsDataUtf8);
            wipe(rawPasswordUtf8);
            wipe(storefrontUtf8);
        }

        @Override
        public void close() {
            destroy();
        }

        @Override
        public String toString() {
            return "AccountPushParams[values withheld]";
        }
    }

    static final class DeleteAccountParams implements AutoCloseable {
        private final String accountType;
        private final byte[] identifierUtf8;
        private final byte[] appleIdUtf8;
        private final byte[] altDsidUtf8;
        private final byte[] dsidUtf8;
        private boolean destroyed;

        DeleteAccountParams(
                String accountType,
                byte[] identifierUtf8,
                byte[] appleIdUtf8,
                byte[] altDsidUtf8,
                byte[] dsidUtf8) {
            if (!WatchAccountsInfoCodec.isValidAccountType(accountType)) {
                throw new IllegalArgumentException("Invalid delete account type");
            }
            byte[] cIdentifier = null;
            byte[] cAppleId = null;
            byte[] cAltDsid = null;
            byte[] cDsid = null;
            boolean ok = false;
            try {
                cIdentifier = cloneBounded(identifierUtf8);
                cAppleId = cloneBounded(appleIdUtf8);
                cAltDsid = cloneBounded(altDsidUtf8);
                cDsid = cloneBounded(dsidUtf8);
                if (!hasBytes(cIdentifier) && !hasBytes(cAppleId) && !hasBytes(cDsid)) {
                    throw new IllegalArgumentException("Delete account requires identifier, appleId, or dsid");
                }
                ok = true;
            } finally {
                if (!ok) {
                    wipe(cIdentifier);
                    wipe(cAppleId);
                    wipe(cAltDsid);
                    wipe(cDsid);
                }
            }
            this.accountType = accountType;
            this.identifierUtf8 = cIdentifier;
            this.appleIdUtf8 = cAppleId;
            this.altDsidUtf8 = cAltDsid;
            this.dsidUtf8 = cDsid;
        }

        boolean isDestroyed() {
            return destroyed;
        }

        void destroy() {
            destroyed = true;
            wipe(identifierUtf8);
            wipe(appleIdUtf8);
            wipe(altDsidUtf8);
            wipe(dsidUtf8);
        }

        @Override
        public void close() {
            destroy();
        }

        @Override
        public String toString() {
            return "DeleteAccountParams[type=" + accountType + ", values withheld]";
        }
    }

    // -------------------------------------------------------------------------
    // Exact watchOS 26.2 ACRemoteDeviceMessage NSKeyedArchiver Encoders
    // -------------------------------------------------------------------------

    static byte[] encodeITunesStoreSyncMessage(UUID idn, String command, AccountPushParams params) {
        requirePushInputs(idn, command, params);
        if (!hasBytes(params.identifierUtf8) || !hasBytes(params.appleIdUtf8)) {
            throw new IllegalArgumentException("iTunesStore sync requires identifier and appleId");
        }
        byte[] primarySecret = hasBytes(params.petOrPasswordUtf8)
                ? params.petOrPasswordUtf8
                : params.rawPasswordUtf8;
        if (!hasBytes(primarySecret)) {
            throw new IllegalArgumentException("iTunesStore sync requires PET or password");
        }
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            AppleBinaryPropertyList.Uid accountTypeUid = addAccountType(
                    b, ACCOUNT_TYPE_ITUNES_STORE, "iTunes Store");

            LinkedHashMap<String, Object> props = new LinkedHashMap<>();
            props.put("isRemoteDeviceChange", b.add(Boolean.TRUE));
            if (hasBytes(params.altDsidUtf8)) {
                props.put("altDSID", b.addSecretUtf8(params.altDsidUtf8));
            }
            if (hasBytes(params.dsidUtf8)) {
                props.put("dsid", b.add(Long.valueOf(parseDecimalLong(params.dsidUtf8))));
            }
            if (hasBytes(params.storefrontUtf8)) {
                props.put("storefrontID", b.addSecretUtf8(params.storefrontUtf8));
            }
            AppleBinaryPropertyList.Uid propsUid = b.addObjectDictionary(props, false);

            LinkedHashMap<String, Object> credItems = new LinkedHashMap<>();
            credItems.put("password", b.addSecretUtf8(primarySecret));
            if (hasBytes(params.rawPasswordUtf8)) {
                credItems.put("rpassword", b.addSecretUtf8(params.rawPasswordUtf8));
            }
            AppleBinaryPropertyList.Uid credUid = addAccountCredential(b, credItems);

            AppleBinaryPropertyList.Uid accountUid = addAcAccount(
                    b,
                    accountTypeUid,
                    params.identifierUtf8,
                    "Media & Purchases",
                    params.appleIdUtf8,
                    propsUid,
                    null,
                    credUid,
                    true);

            LinkedHashMap<String, Object> opt = new LinkedHashMap<>();
            opt.put(OPT_ASK_FOR_REPLY, b.add(Boolean.TRUE));
            if (hasBytes(params.pltUtf8)) {
                opt.put(OPT_PASSWORDLESS_TOKEN, b.addSecretUtf8(params.pltUtf8));
            }
            return finishAccountCommandEnvelope(b, idn, command, accountUid, opt);
        }
    }

    static byte[] encodeAppleAccountSyncMessage(UUID idn, String command, AccountPushParams params) {
        requirePushInputs(idn, command, params);
        if (!hasBytes(params.identifierUtf8) || !hasBytes(params.appleIdUtf8)) {
            throw new IllegalArgumentException("AppleAccount sync requires identifier and appleId");
        }
        boolean yorktown = hasBytes(params.pltUtf8) && hasBytes(params.idmsDataUtf8);
        boolean hasRawPassword = hasBytes(params.rawPasswordUtf8);
        if (!yorktown && !hasRawPassword) {
            throw new IllegalArgumentException(
                    "AppleAccount sync requires PLT+idmsdata or raw password");
        }
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            AppleBinaryPropertyList.Uid accountTypeUid = addAccountType(
                    b, ACCOUNT_TYPE_APPLE_ACCOUNT, "iCloud");

            LinkedHashMap<String, Object> props = new LinkedHashMap<>();
            props.put("accountClass", b.add("primary"));
            props.put("primaryAccount", b.add(Boolean.TRUE));
            props.put("primaryEmail", b.addSecretUtf8(params.appleIdUtf8));
            props.put("appleId", b.addSecretUtf8(params.appleIdUtf8));
            if (hasBytes(params.altDsidUtf8)) {
                props.put("altDSID", b.addSecretUtf8(params.altDsidUtf8));
            }
            if (hasBytes(params.dsidUtf8)) {
                props.put("personID", b.addSecretUtf8(params.dsidUtf8));
            }
            AppleBinaryPropertyList.Uid propsUid = b.addObjectDictionary(props, false);

            AppleBinaryPropertyList.Uid credUid = null;
            if (hasRawPassword) {
                LinkedHashMap<String, Object> credItems = new LinkedHashMap<>();
                credItems.put("rpassword", b.addSecretUtf8(params.rawPasswordUtf8));
                credItems.put("password", b.addSecretUtf8(params.rawPasswordUtf8));
                credUid = addAccountCredential(b, credItems);
            }

            AppleBinaryPropertyList.Uid accountUid = addAcAccount(
                    b,
                    accountTypeUid,
                    params.identifierUtf8,
                    "iCloud",
                    params.appleIdUtf8,
                    propsUid,
                    null,
                    credUid,
                    false);

            LinkedHashMap<String, Object> opt = new LinkedHashMap<>();
            opt.put(OPT_ASK_FOR_REPLY, b.add(Boolean.TRUE));
            if (yorktown) {
                opt.put(OPT_PASSWORDLESS_TOKEN, b.addSecretUtf8(params.pltUtf8));
                opt.put(OPT_IDMS_DATA_TOKEN, b.addSecretUtf8(params.idmsDataUtf8));
            }
            return finishAccountCommandEnvelope(b, idn, command, accountUid, opt);
        }
    }

    static byte[] encodeDeleteAccountMessage(UUID idn, DeleteAccountParams params) {
        if (idn == null || params == null || params.isDestroyed()) {
            throw new IllegalArgumentException("Invalid delete account message inputs");
        }
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            String description = descriptionForAccountType(params.accountType);
            AppleBinaryPropertyList.Uid accountTypeUid = addAccountType(
                    b, params.accountType, description);

            LinkedHashMap<String, Object> props = new LinkedHashMap<>();
            if (ACCOUNT_TYPE_ITUNES_STORE.equals(params.accountType)) {
                props.put("isRemoteDeviceChange", b.add(Boolean.TRUE));
                if (hasBytes(params.altDsidUtf8)) {
                    props.put("altDSID", b.addSecretUtf8(params.altDsidUtf8));
                }
                if (hasBytes(params.dsidUtf8)) {
                    props.put("dsid", b.add(Long.valueOf(parseDecimalLong(params.dsidUtf8))));
                }
            } else {
                if (hasBytes(params.altDsidUtf8)) {
                    props.put("altDSID", b.addSecretUtf8(params.altDsidUtf8));
                }
                if (hasBytes(params.dsidUtf8)) {
                    props.put("personID", b.addSecretUtf8(params.dsidUtf8));
                }
                if (hasBytes(params.appleIdUtf8)) {
                    props.put("appleId", b.addSecretUtf8(params.appleIdUtf8));
                }
            }

            AppleBinaryPropertyList.Uid accountUid = addAcAccount(
                    b,
                    accountTypeUid,
                    params.identifierUtf8,
                    description,
                    params.appleIdUtf8,
                    null,
                    props,
                    null,
                    false);

            LinkedHashMap<String, Object> opt = new LinkedHashMap<>();
            opt.put(OPT_ASK_FOR_REPLY, b.add(Boolean.TRUE));
            return finishAccountCommandEnvelope(b, idn, CMD_DELETED, accountUid, opt);
        }
    }

    static byte[] encodePromptSuccessReply(
            UUID replyIdn,
            UUID originalRequestIdn,
            byte[] credentialUtf8) {
        if (replyIdn == null || originalRequestIdn == null
                || !hasBytes(credentialUtf8) || credentialUtf8.length > MAX_FIELD_BYTES) {
            throw new IllegalArgumentException("Invalid prompt success reply inputs");
        }
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            LinkedHashMap<String, Object> pld = new LinkedHashMap<>();
            pld.put("sid", b.add(originalRequestIdn.toString().toUpperCase(Locale.ROOT)));
            pld.put("suc", b.add(Boolean.TRUE));
            pld.put("res", b.addSecretUtf8(credentialUtf8));
            AppleBinaryPropertyList.Uid pldUid = b.addObjectDictionary(pld, true);
            return finishEnvelope(b, replyIdn, false, true, pldUid);
        }
    }

    static byte[] encodeFailureReply(
            UUID replyIdn,
            UUID originalRequestIdn,
            String errorDomain,
            long errorCode) {
        if (replyIdn == null || originalRequestIdn == null
                || !KeyedArchiverCodec.isSafeErrorDomain(errorDomain)) {
            throw new IllegalArgumentException("Invalid failure reply inputs");
        }
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            AppleBinaryPropertyList.Uid errUid = b.addError(errorDomain, errorCode, null);
            LinkedHashMap<String, Object> pld = new LinkedHashMap<>();
            pld.put("sid", b.add(originalRequestIdn.toString().toUpperCase(Locale.ROOT)));
            pld.put("suc", b.add(Boolean.FALSE));
            pld.put("err", errUid);
            AppleBinaryPropertyList.Uid pldUid = b.addObjectDictionary(pld, true);
            return finishEnvelope(b, replyIdn, false, true, pldUid);
        }
    }

    static byte[] encodeFetchAccountsReply(UUID replyIdn, UUID originalRequestIdn) {
        if (replyIdn == null || originalRequestIdn == null) {
            throw new IllegalArgumentException("Invalid fetch-accounts reply inputs");
        }
        try (KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder()) {
            AppleBinaryPropertyList.Uid emptyArrayUid = b.addArray(List.of(), false);
            LinkedHashMap<String, Object> pld = new LinkedHashMap<>();
            pld.put("sid", b.add(originalRequestIdn.toString().toUpperCase(Locale.ROOT)));
            pld.put("suc", b.add(Boolean.TRUE));
            pld.put("res", emptyArrayUid);
            AppleBinaryPropertyList.Uid pldUid = b.addObjectDictionary(pld, true);
            return finishEnvelope(b, replyIdn, false, true, pldUid);
        }
    }

    private static AppleBinaryPropertyList.Uid addAccountType(
            KeyedArchiverCodec.Builder b,
            String accountTypeIdentifier,
            String description) {
        AppleBinaryPropertyList.Uid uid = b.reserve();
        LinkedHashMap<String, Object> map = new LinkedHashMap<>();
        map.put("$class", b.addClass("ACAccountType", List.of("ACAccountType", "NSObject")));
        map.put("identifier", b.add(accountTypeIdentifier));
        map.put("accountTypeDescription", b.add(description));
        // Verified watchOS 26.2 Accounts.framework 0x3190c..0x3193c: visibility is UID to NSNumber.
        map.put("visibility", b.add(Long.valueOf(1L)));
        map.put("supportsAuthentication", b.add(Boolean.TRUE));
        map.put("supportsMultipleAccounts", b.add(Boolean.FALSE));
        map.put("obsolete", b.add(Boolean.FALSE));
        map.put("credentialType", b.add("password"));
        b.set(uid, map);
        return uid;
    }

    private static AppleBinaryPropertyList.Uid addAccountCredential(
            KeyedArchiverCodec.Builder b,
            Map<String, Object> credentialItems) {
        AppleBinaryPropertyList.Uid uid = b.reserve();
        LinkedHashMap<String, Object> map = new LinkedHashMap<>();
        map.put("$class", b.addClass("ACAccountCredential", List.of("ACAccountCredential", "NSObject")));
        map.put("credentialItems", b.addObjectDictionary(credentialItems, false));
        map.put("credentialType", b.add("password"));
        // Verified watchOS 26.2 Accounts.framework 0x356e4 & 0x35d6c: MUST be NSMutableSet!
        map.put("dirtyProperties", b.addSet(List.of("credentialItems"), true));
        map.put("_requiresTouchID", b.add(Boolean.FALSE));
        b.set(uid, map);
        return uid;
    }

    private static AppleBinaryPropertyList.Uid addAcAccount(
            KeyedArchiverCodec.Builder b,
            AppleBinaryPropertyList.Uid accountTypeUid,
            byte[] identifierUtf8,
            String description,
            byte[] usernameUtf8,
            AppleBinaryPropertyList.Uid prebuiltPropsUid,
            Map<String, Object> inlineProps,
            AppleBinaryPropertyList.Uid credUid,
            boolean credentialTypeBeforeReset) {
        AppleBinaryPropertyList.Uid accountUid = b.reserve();
        LinkedHashMap<String, Object> account = new LinkedHashMap<>();
        account.put("$class", b.addClass("ACAccount", List.of("ACAccount", "NSObject")));
        account.put("accountType", accountTypeUid);
        if (hasBytes(identifierUtf8)) {
            account.put("identifier", b.addSecretUtf8(identifierUtf8));
        }
        account.put("accountDescription", b.add(description));
        if (hasBytes(usernameUtf8)) {
            account.put("username", b.addSecretUtf8(usernameUtf8));
        }
        account.put("authenticated", b.add(Boolean.FALSE));
        account.put("active", b.add(Boolean.TRUE));
        account.put("warmingUp", b.add(Boolean.FALSE));
        account.put("visible", b.add(Boolean.TRUE));
        account.put("supportsAuthentication", b.add(Boolean.TRUE));
        if (credentialTypeBeforeReset && credUid != null) {
            account.put("credentialType", b.add("password"));
        }
        account.put("wasProvisionedDataclassesReset", Boolean.FALSE);
        account.put("wasEnabledDataclassesReset", Boolean.FALSE);
        if (prebuiltPropsUid != null) {
            account.put("accountProperties", prebuiltPropsUid);
        } else if (inlineProps != null && !inlineProps.isEmpty()) {
            account.put("accountProperties", b.addObjectDictionary(inlineProps, false));
        }
        if (credUid != null) {
            if (!credentialTypeBeforeReset) {
                account.put("credentialType", b.add("password"));
            }
            account.put("credential", credUid);
        }
        b.set(accountUid, account);
        return accountUid;
    }

    private static byte[] finishAccountCommandEnvelope(
            KeyedArchiverCodec.Builder b,
            UUID idn,
            String command,
            AppleBinaryPropertyList.Uid accountUid,
            Map<String, Object> opt) {
        AppleBinaryPropertyList.Uid optUid = b.addObjectDictionary(opt, false);
        LinkedHashMap<String, Object> pld = new LinkedHashMap<>();
        pld.put("cmd", b.add(command));
        pld.put("acc", accountUid);
        pld.put("opt", optUid);
        AppleBinaryPropertyList.Uid pldUid = b.addObjectDictionary(pld, true);
        return finishEnvelope(b, idn, true, false, pldUid);
    }

    private static byte[] finishEnvelope(
            KeyedArchiverCodec.Builder b,
            UUID idn,
            boolean needsReply,
            boolean isReply,
            AppleBinaryPropertyList.Uid pldUid) {
        LinkedHashMap<String, Object> root = new LinkedHashMap<>();
        root.put("idn", b.add(idn.toString().toUpperCase(Locale.ROOT)));
        root.put("nrp", b.add(Boolean.valueOf(needsReply)));
        root.put("irp", b.add(Boolean.valueOf(isReply)));
        root.put("pld", pldUid);
        AppleBinaryPropertyList.Uid rootUid = b.addObjectDictionary(root, true);
        return b.finishBounded(rootUid, MAX_ARCHIVE_BYTES);
    }

    private static void requirePushInputs(UUID idn, String command, AccountPushParams params) {
        if (idn == null || command == null || !PUSH_COMMANDS.contains(command)
                || params == null || params.isDestroyed()) {
            throw new IllegalArgumentException("Invalid account sync push parameters");
        }
    }

    private static String descriptionForAccountType(String accountType) {
        if (ACCOUNT_TYPE_ITUNES_STORE.equals(accountType)) {
            return "iTunes Store";
        }
        if (ACCOUNT_TYPE_APPLE_ACCOUNT.equals(accountType)) {
            return "iCloud";
        }
        return accountType;
    }

    // -------------------------------------------------------------------------
    // Exact Sanitized ACRemoteDeviceMessage Decoder (Zero PII Extraction)
    // -------------------------------------------------------------------------

    record DecodedMessage(
            UUID idn,
            boolean isReply,
            boolean needsReply,
            UUID sentMessageId,
            Boolean success,
            String errorDomain,
            Long errorCode,
            String underlyingErrorChain,
            boolean hasResult,
            String command,
            String accountType,
            boolean hasProxiedDeviceData,
            boolean proxiedAuthRequested) {

        DecodedMessage {
            if (underlyingErrorChain != null && !KeyedArchiverCodec.isValidErrorChain(underlyingErrorChain)) {
                throw new IllegalArgumentException("Invalid Watch account sync underlying error chain");
            }
        }

        static DecodedMessage reply(
                UUID idn,
                UUID sentMessageId,
                boolean success,
                String errorDomain,
                Long errorCode,
                boolean hasResult) {
            return reply(idn, sentMessageId, success, errorDomain, errorCode, hasResult, null, false);
        }

        static DecodedMessage reply(
                UUID idn,
                UUID sentMessageId,
                boolean success,
                String errorDomain,
                Long errorCode,
                boolean hasResult,
                String underlyingErrorChain) {
            return reply(
                    idn,
                    sentMessageId,
                    success,
                    errorDomain,
                    errorCode,
                    hasResult,
                    underlyingErrorChain,
                    false);
        }

        static DecodedMessage reply(
                UUID idn,
                UUID sentMessageId,
                boolean success,
                String errorDomain,
                Long errorCode,
                boolean hasResult,
                String underlyingErrorChain,
                boolean proxiedAuthRequested) {
            Objects.requireNonNull(idn, "Missing reply idn");
            Objects.requireNonNull(sentMessageId, "Missing reply sid");
            return new DecodedMessage(
                    idn,
                    true,
                    false,
                    sentMessageId,
                    Boolean.valueOf(success),
                    errorDomain,
                    errorCode,
                    underlyingErrorChain,
                    hasResult,
                    null,
                    null,
                    false,
                    proxiedAuthRequested);
        }

        static DecodedMessage command(
                UUID idn,
                boolean needsReply,
                String command,
                String accountType,
                boolean hasProxiedDeviceData) {
            Objects.requireNonNull(idn, "Missing command idn");
            if (!isValidCommand(command)) {
                throw new IllegalArgumentException("Invalid Watch account sync command");
            }
            String safeType = WatchAccountsInfoCodec.isValidAccountType(accountType)
                    ? accountType
                    : "unknown";
            return new DecodedMessage(
                    idn,
                    false,
                    needsReply,
                    null,
                    null,
                    null,
                    null,
                    null,
                    false,
                    command,
                    safeType,
                    hasProxiedDeviceData,
                    false);
        }
    }

    static DecodedMessage decodeMessage(byte[] archiveBytes) {
        KeyedArchiverCodec.Archive archive = KeyedArchiverCodec.decodeArchive(
                archiveBytes, MAX_ARCHIVE_BYTES, MAX_ARCHIVE_OBJECTS, true);
        try {
            List<Object> objects = archive.objects();
            KeyedArchiverCodec.DecodeBudget budget =
                    new KeyedArchiverCodec.DecodeBudget(MAX_ARCHIVE_OBJECTS, MAX_ARCHIVE_BYTES);
            Map<String, Object> root = KeyedArchiverCodec.decodeKeyedDictionary(
                    objects, archive.topReference(), "ACRemoteDeviceMessage", budget);
            UUID idn = parseRequiredUuid(objects, root.get("idn"), "ACRemoteDeviceMessage idn", budget);
            Boolean nrpObj = KeyedArchiverCodec.optionalBooleanField(
                    objects, root.get("nrp"), "ACRemoteDeviceMessage nrp");
            Boolean irpObj = KeyedArchiverCodec.optionalBooleanField(
                    objects, root.get("irp"), "ACRemoteDeviceMessage irp");
            boolean nrp = Boolean.TRUE.equals(nrpObj);
            boolean irp = Boolean.TRUE.equals(irpObj);

            Object pldRef = root.get("pld");
            if (pldRef == null || KeyedArchiverCodec.isNullReference(objects, pldRef)) {
                throw new IllegalArgumentException("ACRemoteDeviceMessage missing pld");
            }
            Map<String, Object> pld = KeyedArchiverCodec.decodeKeyedDictionary(
                    objects, pldRef, "ACRemoteDeviceMessage pld", budget);

            if (irp) {
                UUID sid = parseRequiredUuid(
                        objects, pld.get("sid"), "ACRemoteDeviceMessage sid", budget);
                Boolean suc = KeyedArchiverCodec.optionalBooleanField(
                        objects, pld.get("suc"), "ACRemoteDeviceMessage suc");
                if (suc == null) {
                    throw new IllegalArgumentException("ACRemoteDeviceMessage reply missing suc");
                }
                KeyedArchiverCodec.ErrorInfo err = KeyedArchiverCodec.decodeSanitizedError(
                        objects, pld.get("err"), budget);
                boolean hasResult = isPresentNonNull(objects, pld.get("res"));
                return DecodedMessage.reply(
                        idn,
                        sid,
                        suc.booleanValue(),
                        err == null ? null : err.domain(),
                        err == null ? null : err.code(),
                        hasResult,
                        err == null ? null : err.formatUnderlyingChain(),
                        err != null && err.proxiedAuthRequested());
            }

            Object cmdRef = pld.get("cmd");
            if (cmdRef == null || KeyedArchiverCodec.isNullReference(objects, cmdRef)) {
                throw new IllegalArgumentException("ACRemoteDeviceMessage command missing cmd");
            }
            String cmd = KeyedArchiverCodec.requireStringObject(
                    objects, cmdRef, "ACRemoteDeviceMessage cmd", budget);
            if (!isValidCommand(cmd)) {
                throw new IllegalArgumentException("ACRemoteDeviceMessage cmd is invalid");
            }

            String accountType = extractSafeAccountType(objects, pld.get("acc"), budget);
            boolean hasProxiedDeviceData = false;
            Object optRef = pld.get("opt");
            if (isPresentNonNull(objects, optRef)) {
                Map<String, Object> opt = KeyedArchiverCodec.decodeKeyedDictionary(
                        objects, optRef, "ACRemoteDeviceMessage opt", budget);
                hasProxiedDeviceData = isPresentNonNull(objects, opt.get(OPT_PROXIED_DEVICE_DATA));
            }
            return DecodedMessage.command(idn, nrp, cmd, accountType, hasProxiedDeviceData);
        } finally {
            archive.wipeByteArrays();
        }
    }

    private static String extractSafeAccountType(
            List<Object> objects,
            Object accRef,
            KeyedArchiverCodec.DecodeBudget budget) {
        if (!isPresentNonNull(objects, accRef)) {
            return "unknown";
        }
        AppleBinaryPropertyList.Uid accUid = KeyedArchiverCodec.requireUid(accRef, "ACAccount");
        budget.consumeNode();
        budget.enterUid(accUid.value());
        try {
            Object resolvedAcc = KeyedArchiverCodec.resolveObject(objects, accUid, "ACAccount");
            if (!(resolvedAcc instanceof Map<?, ?>)) {
                return "unknown";
            }
            Map<String, Object> accMap = KeyedArchiverCodec.requireDictionary(resolvedAcc, "ACAccount");
            Object typeRef = accMap.get("accountType");
            if (!isPresentNonNull(objects, typeRef)) {
                return "unknown";
            }
            AppleBinaryPropertyList.Uid typeUid = KeyedArchiverCodec.requireUid(typeRef, "ACAccountType");
            budget.consumeNode();
            budget.enterUid(typeUid.value());
            try {
                Object resolvedType = KeyedArchiverCodec.resolveObject(objects, typeUid, "ACAccountType");
                if (!(resolvedType instanceof Map<?, ?>)) {
                    return "unknown";
                }
                Map<String, Object> typeMap = KeyedArchiverCodec.requireDictionary(
                        resolvedType, "ACAccountType");
                String identifier = KeyedArchiverCodec.optionalStringField(
                        objects, typeMap, "identifier", "ACAccountType identifier", budget);
                return WatchAccountsInfoCodec.isValidAccountType(identifier) ? identifier : "unknown";
            } finally {
                budget.exitUid(typeUid.value());
            }
        } finally {
            budget.exitUid(accUid.value());
        }
    }

    private static boolean isPresentNonNull(List<Object> objects, Object ref) {
        if (ref == null || KeyedArchiverCodec.isNullReference(objects, ref)) {
            return false;
        }
        Object resolved = ref instanceof AppleBinaryPropertyList.Uid
                ? KeyedArchiverCodec.resolveObject(objects, ref, "ACRemoteDeviceMessage value")
                : ref;
        return !KeyedArchiverCodec.isNsNullObject(objects, resolved);
    }

    private static UUID parseRequiredUuid(
            List<Object> objects,
            Object ref,
            String label,
            KeyedArchiverCodec.DecodeBudget budget) {
        if (ref == null || KeyedArchiverCodec.isNullReference(objects, ref)) {
            throw new IllegalArgumentException(label + " is absent");
        }
        String raw = KeyedArchiverCodec.requireStringObject(objects, ref, label, budget);
        return BridgeCodecSupport.parseCanonicalUuid(raw);
    }

    // -------------------------------------------------------------------------
    // Sanitized JSON Snapshot Codec (Zero PII / Zero Secrets)
    // -------------------------------------------------------------------------

    record SyncSnapshot(
            int version,
            UUID pair,
            UUID epoch,
            long revision,
            long observedAtMs,
            SyncState state,
            String lastOperation,
            String lastAccountType,
            String lastCommand,
            Boolean lastReplySuccess,
            String lastErrorDomain,
            Long lastErrorCode,
            String lastErrorReason,
            UUID pendingPromptIdn,
            String pendingPromptAccountType,
            long pendingPromptObservedAtMs,
            boolean verificationPending,
            String lastErrorChain) {

        SyncSnapshot(
                int version,
                UUID pair,
                UUID epoch,
                long revision,
                long observedAtMs,
                SyncState state,
                String lastOperation,
                String lastAccountType,
                String lastCommand,
                Boolean lastReplySuccess,
                String lastErrorDomain,
                Long lastErrorCode,
                String lastErrorReason,
                UUID pendingPromptIdn,
                String pendingPromptAccountType,
                long pendingPromptObservedAtMs,
                boolean verificationPending) {
            this(
                    version,
                    pair,
                    epoch,
                    revision,
                    observedAtMs,
                    state,
                    lastOperation,
                    lastAccountType,
                    lastCommand,
                    lastReplySuccess,
                    lastErrorDomain,
                    lastErrorCode,
                    lastErrorReason,
                    pendingPromptIdn,
                    pendingPromptAccountType,
                    pendingPromptObservedAtMs,
                    verificationPending,
                    null);
        }

        SyncSnapshot {
            if (version != VERSION) {
                throw new IllegalArgumentException("Unsupported Watch account sync snapshot version");
            }
            Objects.requireNonNull(pair, "Missing Watch account sync pair");
            Objects.requireNonNull(epoch, "Missing Watch account sync epoch");
            if (revision < 0L || revision > BridgeCodecSupport.MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("Invalid Watch account sync revision");
            }
            validateEpochMs(observedAtMs);
            Objects.requireNonNull(state, "Missing Watch account sync state");
            if (lastOperation != null && !isValidOperationName(lastOperation)) {
                throw new IllegalArgumentException("Invalid Watch account sync operation");
            }
            if (lastAccountType != null && !WatchAccountsInfoCodec.isValidAccountType(lastAccountType)) {
                throw new IllegalArgumentException("Invalid Watch account sync account type");
            }
            if (lastCommand != null && !isValidCommand(lastCommand)) {
                throw new IllegalArgumentException("Invalid Watch account sync command");
            }
            if (lastErrorDomain != null && !KeyedArchiverCodec.isSafeErrorDomain(lastErrorDomain)) {
                throw new IllegalArgumentException("Invalid Watch account sync error domain");
            }
            if (lastErrorCode != null
                    && (lastErrorCode.longValue() < -BridgeCodecSupport.MAX_SAFE_JSON_INT
                        || lastErrorCode.longValue() > BridgeCodecSupport.MAX_SAFE_JSON_INT)) {
                throw new IllegalArgumentException("Invalid Watch account sync error code");
            }
            if (lastErrorReason != null && !WatchAccountsInfoCodec.isValidErrorCode(lastErrorReason)) {
                throw new IllegalArgumentException("Invalid Watch account sync error reason");
            }
            if (lastErrorChain != null && !KeyedArchiverCodec.isValidErrorChain(lastErrorChain)) {
                throw new IllegalArgumentException("Invalid Watch account sync error chain");
            }
            if (pendingPromptAccountType != null
                    && !WatchAccountsInfoCodec.isValidAccountType(pendingPromptAccountType)) {
                throw new IllegalArgumentException("Invalid Watch account sync prompt account type");
            }
            validateEpochMs(pendingPromptObservedAtMs);
        }
    }

    static String encodeJson(SyncSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("Missing Watch account sync snapshot");
        }
        StringBuilder out = new StringBuilder(512);
        out.append("{\"version\":").append(snapshot.version());
        out.append(",\"pair\":");
        BridgeCodecSupport.appendJsonString(out, snapshot.pair().toString());
        out.append(",\"epoch\":");
        BridgeCodecSupport.appendJsonString(out, snapshot.epoch().toString());
        out.append(",\"revision\":").append(snapshot.revision());
        out.append(",\"observedAtMs\":").append(snapshot.observedAtMs());
        out.append(",\"state\":");
        BridgeCodecSupport.appendJsonString(out, snapshot.state().name());
        if (snapshot.lastOperation() != null) {
            out.append(",\"lastOperation\":");
            BridgeCodecSupport.appendJsonString(out, snapshot.lastOperation());
        }
        if (snapshot.lastAccountType() != null) {
            out.append(",\"lastAccountType\":");
            BridgeCodecSupport.appendJsonString(out, snapshot.lastAccountType());
        }
        if (snapshot.lastCommand() != null) {
            out.append(",\"lastCommand\":");
            BridgeCodecSupport.appendJsonString(out, snapshot.lastCommand());
        }
        if (snapshot.lastReplySuccess() != null) {
            out.append(",\"lastReplySuccess\":").append(snapshot.lastReplySuccess().booleanValue());
        }
        if (snapshot.lastErrorDomain() != null) {
            out.append(",\"lastErrorDomain\":");
            BridgeCodecSupport.appendJsonString(out, snapshot.lastErrorDomain());
        }
        if (snapshot.lastErrorCode() != null) {
            out.append(",\"lastErrorCode\":").append(snapshot.lastErrorCode().longValue());
        }
        if (snapshot.lastErrorReason() != null) {
            out.append(",\"lastErrorReason\":");
            BridgeCodecSupport.appendJsonString(out, snapshot.lastErrorReason());
        }
        if (snapshot.lastErrorChain() != null) {
            out.append(",\"lastErrorChain\":");
            BridgeCodecSupport.appendJsonString(out, snapshot.lastErrorChain());
        }
        if (snapshot.pendingPromptIdn() != null) {
            out.append(",\"pendingPromptIdn\":");
            BridgeCodecSupport.appendJsonString(out, snapshot.pendingPromptIdn().toString());
        }
        if (snapshot.pendingPromptAccountType() != null) {
            out.append(",\"pendingPromptAccountType\":");
            BridgeCodecSupport.appendJsonString(out, snapshot.pendingPromptAccountType());
        }
        out.append(",\"pendingPromptObservedAtMs\":").append(snapshot.pendingPromptObservedAtMs());
        out.append(",\"verificationPending\":").append(snapshot.verificationPending());
        out.append('}');
        String json = out.toString();
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_JSON_BYTES) {
            throw new IllegalArgumentException("Watch account sync JSON exceeds maximum size");
        }
        return json;
    }

    static byte[] encodeUtf8(SyncSnapshot snapshot) {
        return BridgeCodecSupport.encodeBoundedJsonUtf8(
                encodeJson(snapshot), MAX_JSON_BYTES, "Watch account sync JSON");
    }

    static SyncSnapshot decodeJson(String json) {
        return BridgeCodecSupport.decodeJsonString(
                json, MAX_JSON_BYTES, WatchAccountSyncCodec::decodeUtf8);
    }

    static SyncSnapshot decodeUtf8(byte[] utf8) {
        if (utf8 == null || utf8.length == 0 || utf8.length > MAX_JSON_BYTES) {
            throw new IllegalArgumentException("Invalid Watch account sync JSON length");
        }
        Object raw = BoundedJson.decode(utf8, MAX_JSON_BYTES);
        Map<?, ?> root = BridgeCodecSupport.requireObject(raw, "Watch account sync snapshot");
        BridgeCodecSupport.requireAllowedKeys(root, SNAPSHOT_KEYS, "Watch account sync snapshot");

        int version = BridgeCodecSupport.requireInt(root, "version");
        UUID pair = BridgeCodecSupport.requireLowercaseCanonicalUuid(root, "pair");
        UUID epoch = BridgeCodecSupport.requireLowercaseCanonicalUuid(root, "epoch");
        long revision = BridgeCodecSupport.requireLong(root, "revision");
        long observedAtMs = BridgeCodecSupport.requireLong(root, "observedAtMs");
        String stateText = BridgeCodecSupport.requireString(root, "state");
        SyncState state;
        try {
            state = SyncState.valueOf(stateText);
        } catch (IllegalArgumentException badState) {
            throw new IllegalArgumentException("Invalid Watch account sync state", badState);
        }

        String lastOperation = BridgeCodecSupport.optionalString(root, "lastOperation");
        String lastAccountType = BridgeCodecSupport.optionalString(root, "lastAccountType");
        String lastCommand = BridgeCodecSupport.optionalString(root, "lastCommand");
        Boolean lastReplySuccess = BridgeCodecSupport.optionalBoolean(root, "lastReplySuccess");
        String lastErrorDomain = BridgeCodecSupport.optionalString(root, "lastErrorDomain");
        Long lastErrorCode = BridgeCodecSupport.optionalLong(root, "lastErrorCode");
        String lastErrorReason = BridgeCodecSupport.optionalString(root, "lastErrorReason");
        String lastErrorChain = BridgeCodecSupport.optionalString(root, "lastErrorChain");
        if (lastErrorChain != null && !KeyedArchiverCodec.isValidErrorChain(lastErrorChain)) {
            throw new IllegalArgumentException("Invalid Watch account sync error chain");
        }

        UUID pendingPromptIdn = BridgeCodecSupport.optionalLowercaseCanonicalUuid(
                root, "pendingPromptIdn");
        String pendingPromptAccountType = BridgeCodecSupport.optionalString(
                root, "pendingPromptAccountType");
        long pendingPromptObservedAtMs = BridgeCodecSupport.requireLong(
                root, "pendingPromptObservedAtMs");
        boolean verificationPending = BridgeCodecSupport.requireBoolean(
                root, "verificationPending");

        return new SyncSnapshot(
                version,
                pair,
                epoch,
                revision,
                observedAtMs,
                state,
                lastOperation,
                lastAccountType,
                lastCommand,
                lastReplySuccess,
                lastErrorDomain,
                lastErrorCode,
                lastErrorReason,
                pendingPromptIdn,
                pendingPromptAccountType,
                pendingPromptObservedAtMs,
                verificationPending,
                lastErrorChain);
    }

    // -------------------------------------------------------------------------
    // Validators & Wipe Helpers
    // -------------------------------------------------------------------------

    static boolean isValidCommand(String value) {
        if (value == null || value.isEmpty() || value.length() > MAX_COMMAND_LEN) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-')) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidOperationName(String value) {
        return BridgeCodecSupport.isUppercaseIdentifier(value, MAX_OPERATION_LEN);
    }

    private static void validateEpochMs(long ms) {
        BridgeCodecSupport.requireValidEpochMs(ms, "Watch account sync timestamp");
    }

    private static boolean hasBytes(byte[] bytes) {
        return bytes != null && bytes.length > 0;
    }

    private static byte[] cloneBounded(byte[] source) {
        if (source == null || source.length == 0) {
            return null;
        }
        if (source.length > MAX_FIELD_BYTES) {
            throw new IllegalArgumentException("Watch account sync field exceeds maximum size");
        }
        return source.clone();
    }

    private static void wipe(byte[] bytes) {
        BridgeCodecSupport.wipe(bytes);
    }
}
