package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * Compact, zero-dependency, zero-{@code String}-secret binary TLV codec for Desktop Rust ->
 * Desktop Java Apple Account commands ({@value #SEND_PREFIX}).
 *
 * <p>Wire format: {@code MAGIC ('A','W','A','1') || u8 version (1) || u8 actionCode (1..12)
 * || u8 fieldCount (0..16) || repeated(u8 tag, u16_be len, byte[len])}.
 * All sensitive fields remain private wipeable {@code byte[]} arrays cleared unconditionally
 * in {@link Command#close()} and on construction/decode failure. Strictly Android API 33 compatible.</p>
 */
final class DesktopAppleAccountIpcCodec {
    static final String SEND_PREFIX = "DESKTOP_APPLE_ACCOUNT_SEND_V1:";
    static final int VERSION = 1;
    static final int MAX_FRAME = 16 * 1024;
    static final int MAX_FIELD_COUNT = 16;
    static final int MAX_FIELD_BYTES = 8 * 1024;
    private static final int HEADER_LEN = 7;

    static final byte[] MAGIC = new byte[]{'A', 'W', 'A', '1'};

    static final int TAG_APPLE_ID_UTF8 = 0x01;
    static final int TAG_PASSWORD_UTF8 = 0x02;
    static final int TAG_ANISETTE_MODE_ASCII = 0x03;
    static final int TAG_COMPANION_ANISETTE_URL_UTF8 = 0x04;
    static final int TAG_TWO_FACTOR_CODE_UTF8 = 0x05;
    static final int TAG_PHONE_ID_INT32_BE = 0x06;
    static final int TAG_FLAGS = 0x07;
    static final int TAG_ACCOUNT_TYPE_ASCII = 0x08;
    static final int TAG_RAW_PASSWORD_UTF8 = 0x09;
    static final int TAG_PROMPT_IDN_ASCII = 0x0A;
    static final int TAG_CREDENTIAL_UTF8 = 0x0B;
    static final int TAG_REQUEST_ID_ASCII = 0x0C;

    static final int FLAG_REMOVE_FROM_WATCH = 0x01;
    static final int FLAG_SKIP_INVENTORY_CHECK = 0x02;
    private static final int ALLOWED_FLAGS_MASK = FLAG_REMOVE_FROM_WATCH | FLAG_SKIP_INVENTORY_CHECK;

    private DesktopAppleAccountIpcCodec() {
    }

    enum Action {
        GET_STATUS(1),
        BEGIN_SIGN_IN(2),
        TRIGGER_2FA(3),
        SUBMIT_2FA_CODE(4),
        REQUEST_SMS_CODE(5),
        SUBMIT_SMS_CODE(6),
        CANCEL_SIGN_IN(7),
        SIGN_OUT(8),
        SYNC_WATCH_ACCOUNT(9),
        DELETE_WATCH_ACCOUNT(10),
        RESPOND_PROMPT(11),
        CANCEL_PROMPT(12);

        private final int code;

        Action(int code) {
            this.code = code;
        }

        int code() {
            return code;
        }

        static Action fromCode(int code) {
            for (Action a : values()) {
                if (a.code == code) {
                    return a;
                }
            }
            throw new IllegalArgumentException("Unknown Desktop Apple account action code");
        }
    }

    static final class Command implements AutoCloseable {
        private final Action action;
        private final byte[] appleIdUtf8;
        private final byte[] passwordUtf8;
        private final String anisetteMode;
        private final byte[] companionAnisetteUrlUtf8;
        private final byte[] twoFactorCodeUtf8;
        private final Integer phoneId;
        private final boolean removeFromWatch;
        private final boolean skipInventoryCheck;
        private final String accountType;
        private final byte[] rawPasswordUtf8;
        private final UUID promptIdn;
        private final byte[] credentialUtf8;
        private final UUID requestId;
        private boolean destroyed;

        Command(
                Action action,
                byte[] appleIdUtf8,
                byte[] passwordUtf8,
                String anisetteMode,
                byte[] companionAnisetteUrlUtf8,
                byte[] twoFactorCodeUtf8,
                Integer phoneId,
                boolean removeFromWatch,
                boolean skipInventoryCheck,
                String accountType,
                byte[] rawPasswordUtf8,
                UUID promptIdn,
                byte[] credentialUtf8,
                UUID requestId) {
            byte[] cAppleId = null;
            byte[] cPassword = null;
            byte[] cCompanionUrl = null;
            byte[] cTwoFactorCode = null;
            byte[] cRawPassword = null;
            byte[] cCredential = null;
            boolean ok = false;
            try {
                Objects.requireNonNull(action, "Missing Desktop Apple account action");
                if (anisetteMode != null && !isSafeAscii(anisetteMode, 64)) {
                    throw new IllegalArgumentException("Invalid anisetteMode field");
                }
                if (accountType != null && !WatchAccountsInfoCodec.isValidAccountType(accountType)) {
                    throw new IllegalArgumentException("Invalid accountType field");
                }
                cAppleId = cloneValidatedUtf8(appleIdUtf8);
                cPassword = cloneValidatedUtf8(passwordUtf8);
                cCompanionUrl = cloneValidatedUtf8(companionAnisetteUrlUtf8);
                cTwoFactorCode = cloneValidatedUtf8(twoFactorCodeUtf8);
                cRawPassword = cloneValidatedUtf8(rawPasswordUtf8);
                cCredential = cloneValidatedUtf8(credentialUtf8);
                ok = true;
            } finally {
                if (!ok) {
                    wipe(cAppleId);
                    wipe(cPassword);
                    wipe(cCompanionUrl);
                    wipe(cTwoFactorCode);
                    wipe(cRawPassword);
                    wipe(cCredential);
                }
            }
            this.action = action;
            this.appleIdUtf8 = cAppleId;
            this.passwordUtf8 = cPassword;
            this.anisetteMode = anisetteMode;
            this.companionAnisetteUrlUtf8 = cCompanionUrl;
            this.twoFactorCodeUtf8 = cTwoFactorCode;
            this.phoneId = phoneId;
            this.removeFromWatch = removeFromWatch;
            this.skipInventoryCheck = skipInventoryCheck;
            this.accountType = accountType;
            this.rawPasswordUtf8 = cRawPassword;
            this.promptIdn = promptIdn;
            this.credentialUtf8 = cCredential;
            this.requestId = requestId;
        }

        Action action() { return action; }
        byte[] appleIdUtf8() { return copyIfAlive(appleIdUtf8); }
        byte[] passwordUtf8() { return copyIfAlive(passwordUtf8); }
        String anisetteMode() { return destroyed ? null : anisetteMode; }
        byte[] companionAnisetteUrlUtf8() { return copyIfAlive(companionAnisetteUrlUtf8); }
        byte[] twoFactorCodeUtf8() { return copyIfAlive(twoFactorCodeUtf8); }
        Integer phoneId() { return destroyed ? null : phoneId; }
        boolean removeFromWatch() { return !destroyed && removeFromWatch; }
        boolean skipInventoryCheck() { return !destroyed && skipInventoryCheck; }
        String accountType() { return destroyed ? null : accountType; }
        byte[] rawPasswordUtf8() { return copyIfAlive(rawPasswordUtf8); }
        UUID promptIdn() { return destroyed ? null : promptIdn; }
        byte[] credentialUtf8() { return copyIfAlive(credentialUtf8); }
        UUID requestId() { return destroyed ? null : requestId; }
        boolean isDestroyed() { return destroyed; }

        void destroy() {
            destroyed = true;
            wipe(appleIdUtf8);
            wipe(passwordUtf8);
            wipe(companionAnisetteUrlUtf8);
            wipe(twoFactorCodeUtf8);
            wipe(rawPasswordUtf8);
            wipe(credentialUtf8);
        }

        @Override
        public void close() {
            destroy();
        }

        @Override
        public String toString() {
            return "DesktopAppleAccountCommand[values withheld]";
        }

        private byte[] copyIfAlive(byte[] field) {
            return destroyed || field == null ? null : field.clone();
        }
    }

    static byte[] encode(Command command) {
        if (command == null || command.isDestroyed()) {
            throw new IllegalArgumentException("Desktop Apple account command is absent or destroyed");
        }
        int fieldCount = 0;
        int totalLen = HEADER_LEN;

        byte[] appleId = command.appleIdUtf8();
        byte[] password = command.passwordUtf8();
        byte[] anisetteMode = command.anisetteMode() == null
                ? null : command.anisetteMode().getBytes(StandardCharsets.US_ASCII);
        byte[] companionUrl = command.companionAnisetteUrlUtf8();
        byte[] twoFactorCode = command.twoFactorCodeUtf8();
        Integer phoneId = command.phoneId();
        int flags = (command.removeFromWatch() ? FLAG_REMOVE_FROM_WATCH : 0)
                | (command.skipInventoryCheck() ? FLAG_SKIP_INVENTORY_CHECK : 0);
        byte[] accountType = command.accountType() == null
                ? null : command.accountType().getBytes(StandardCharsets.US_ASCII);
        byte[] rawPassword = command.rawPasswordUtf8();
        byte[] promptIdn = command.promptIdn() == null
                ? null : command.promptIdn().toString().getBytes(StandardCharsets.US_ASCII);
        byte[] credential = command.credentialUtf8();
        byte[] requestId = command.requestId() == null
                ? null : command.requestId().toString().getBytes(StandardCharsets.US_ASCII);

        byte[] out = null;
        boolean ok = false;
        try {
            if (appleId != null) { fieldCount++; totalLen += 3 + appleId.length; }
            if (password != null) { fieldCount++; totalLen += 3 + password.length; }
            if (anisetteMode != null) { fieldCount++; totalLen += 3 + anisetteMode.length; }
            if (companionUrl != null) { fieldCount++; totalLen += 3 + companionUrl.length; }
            if (twoFactorCode != null) { fieldCount++; totalLen += 3 + twoFactorCode.length; }
            if (phoneId != null) { fieldCount++; totalLen += 3 + 4; }
            if (flags != 0) { fieldCount++; totalLen += 3 + 1; }
            if (accountType != null) { fieldCount++; totalLen += 3 + accountType.length; }
            if (rawPassword != null) { fieldCount++; totalLen += 3 + rawPassword.length; }
            if (promptIdn != null) { fieldCount++; totalLen += 3 + promptIdn.length; }
            if (credential != null) { fieldCount++; totalLen += 3 + credential.length; }
            if (requestId != null) { fieldCount++; totalLen += 3 + requestId.length; }

            if (fieldCount > MAX_FIELD_COUNT || totalLen > MAX_FRAME) {
                throw new IllegalArgumentException("Desktop Apple account TLV exceeds bounds");
            }
            out = new byte[totalLen];
            int pos = 0;
            System.arraycopy(MAGIC, 0, out, pos, MAGIC.length);
            pos += MAGIC.length;
            out[pos++] = (byte) VERSION;
            out[pos++] = (byte) command.action().code();
            out[pos++] = (byte) fieldCount;

            pos = writeTlv(out, pos, TAG_APPLE_ID_UTF8, appleId);
            pos = writeTlv(out, pos, TAG_PASSWORD_UTF8, password);
            pos = writeTlv(out, pos, TAG_ANISETTE_MODE_ASCII, anisetteMode);
            pos = writeTlv(out, pos, TAG_COMPANION_ANISETTE_URL_UTF8, companionUrl);
            pos = writeTlv(out, pos, TAG_TWO_FACTOR_CODE_UTF8, twoFactorCode);
            if (phoneId != null) {
                int v = phoneId.intValue();
                out[pos++] = (byte) TAG_PHONE_ID_INT32_BE;
                out[pos++] = 0;
                out[pos++] = 4;
                out[pos++] = (byte) (v >>> 24);
                out[pos++] = (byte) (v >>> 16);
                out[pos++] = (byte) (v >>> 8);
                out[pos++] = (byte) v;
            }
            if (flags != 0) {
                out[pos++] = (byte) TAG_FLAGS;
                out[pos++] = 0;
                out[pos++] = 1;
                out[pos++] = (byte) flags;
            }
            pos = writeTlv(out, pos, TAG_ACCOUNT_TYPE_ASCII, accountType);
            pos = writeTlv(out, pos, TAG_RAW_PASSWORD_UTF8, rawPassword);
            pos = writeTlv(out, pos, TAG_PROMPT_IDN_ASCII, promptIdn);
            pos = writeTlv(out, pos, TAG_CREDENTIAL_UTF8, credential);
            pos = writeTlv(out, pos, TAG_REQUEST_ID_ASCII, requestId);

            if (pos != totalLen) {
                throw new IllegalStateException("TLV encoding length mismatch");
            }
            ok = true;
            return out;
        } finally {
            wipe(appleId);
            wipe(password);
            wipe(anisetteMode);
            wipe(companionUrl);
            wipe(twoFactorCode);
            wipe(accountType);
            wipe(rawPassword);
            wipe(promptIdn);
            wipe(credential);
            wipe(requestId);
            if (!ok) {
                wipe(out);
            }
        }
    }

    static Command decode(byte[] frame) {
        if (frame == null || frame.length < HEADER_LEN || frame.length > MAX_FRAME) {
            throw new IllegalArgumentException("Invalid Desktop Apple account TLV frame size");
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (frame[i] != MAGIC[i]) {
                throw new IllegalArgumentException("Invalid Desktop Apple account TLV magic");
            }
        }
        int version = frame[4] & 0xFF;
        if (version != VERSION) {
            throw new IllegalArgumentException("Unsupported Desktop Apple account TLV version");
        }
        Action action = Action.fromCode(frame[5] & 0xFF);
        int fieldCount = frame[6] & 0xFF;
        if (fieldCount > MAX_FIELD_COUNT) {
            throw new IllegalArgumentException("Desktop Apple account TLV fieldCount exceeds limit");
        }

        byte[] appleIdUtf8 = null;
        byte[] passwordUtf8 = null;
        String anisetteMode = null;
        byte[] companionAnisetteUrlUtf8 = null;
        byte[] twoFactorCodeUtf8 = null;
        Integer phoneId = null;
        boolean removeFromWatch = false;
        boolean skipInventoryCheck = false;
        String accountType = null;
        byte[] rawPasswordUtf8 = null;
        UUID promptIdn = null;
        byte[] credentialUtf8 = null;
        UUID requestId = null;

        int seenTagMask = 0;
        int pos = HEADER_LEN;
        try {
            for (int i = 0; i < fieldCount; i++) {
                if (frame.length - pos < 3) {
                    throw new IllegalArgumentException("Truncated Desktop Apple account TLV header");
                }
                int tag = frame[pos++] & 0xFF;
                int len = ((frame[pos++] & 0xFF) << 8) | (frame[pos++] & 0xFF);
                if (len > frame.length - pos) {
                    throw new IllegalArgumentException("Truncated Desktop Apple account TLV value");
                }
                if (tag < 1 || tag > 12) {
                    throw new IllegalArgumentException("Unknown Desktop Apple account TLV tag");
                }
                int bit = 1 << tag;
                if ((seenTagMask & bit) != 0) {
                    throw new IllegalArgumentException("Duplicate Desktop Apple account TLV tag");
                }
                seenTagMask |= bit;

                switch (tag) {
                    case TAG_APPLE_ID_UTF8 -> appleIdUtf8 = copySecretUtf8(frame, pos, len);
                    case TAG_PASSWORD_UTF8 -> passwordUtf8 = copySecretUtf8(frame, pos, len);
                    case TAG_ANISETTE_MODE_ASCII -> anisetteMode = decodeSafeAscii(frame, pos, len, 64);
                    case TAG_COMPANION_ANISETTE_URL_UTF8 -> companionAnisetteUrlUtf8 = copySecretUtf8(frame, pos, len);
                    case TAG_TWO_FACTOR_CODE_UTF8 -> twoFactorCodeUtf8 = copySecretUtf8(frame, pos, len);
                    case TAG_PHONE_ID_INT32_BE -> {
                        if (len != 4) {
                            throw new IllegalArgumentException("Invalid phoneId TLV length");
                        }
                        int value = ((frame[pos] & 0xFF) << 24)
                                | ((frame[pos + 1] & 0xFF) << 16)
                                | ((frame[pos + 2] & 0xFF) << 8)
                                | (frame[pos + 3] & 0xFF);
                        phoneId = Integer.valueOf(value);
                    }
                    case TAG_FLAGS -> {
                        if (len != 1) {
                            throw new IllegalArgumentException("Invalid flags TLV length");
                        }
                        int flags = frame[pos] & 0xFF;
                        if ((flags & ~ALLOWED_FLAGS_MASK) != 0) {
                            throw new IllegalArgumentException("Unknown flag bits in Desktop Apple account TLV");
                        }
                        removeFromWatch = (flags & FLAG_REMOVE_FROM_WATCH) != 0;
                        skipInventoryCheck = (flags & FLAG_SKIP_INVENTORY_CHECK) != 0;
                    }
                    case TAG_ACCOUNT_TYPE_ASCII -> {
                        accountType = decodeSafeAscii(frame, pos, len, WatchAccountsInfoCodec.MAX_ACCOUNT_TYPE_LEN);
                        if (!WatchAccountsInfoCodec.isValidAccountType(accountType)) {
                            throw new IllegalArgumentException("Invalid accountType TLV value");
                        }
                    }
                    case TAG_RAW_PASSWORD_UTF8 -> rawPasswordUtf8 = copySecretUtf8(frame, pos, len);
                    case TAG_PROMPT_IDN_ASCII -> {
                        String rawUuid = decodeSafeAscii(frame, pos, len, 36);
                        promptIdn = BridgeCodecSupport.parseCanonicalUuid(rawUuid);
                    }
                    case TAG_CREDENTIAL_UTF8 -> credentialUtf8 = copySecretUtf8(frame, pos, len);
                    case TAG_REQUEST_ID_ASCII -> {
                        String rawUuid = decodeSafeAscii(frame, pos, len, 36);
                        requestId = BridgeCodecSupport.parseCanonicalUuid(rawUuid);
                    }
                    default -> throw new IllegalArgumentException("Unknown Desktop Apple account TLV tag");
                }
                pos += len;
            }
            if (pos != frame.length) {
                throw new IllegalArgumentException("Trailing bytes in Desktop Apple account TLV frame");
            }
            return new Command(
                    action,
                    appleIdUtf8,
                    passwordUtf8,
                    anisetteMode,
                    companionAnisetteUrlUtf8,
                    twoFactorCodeUtf8,
                    phoneId,
                    removeFromWatch,
                    skipInventoryCheck,
                    accountType,
                    rawPasswordUtf8,
                    promptIdn,
                    credentialUtf8,
                    requestId);
        } finally {
            wipe(appleIdUtf8);
            wipe(passwordUtf8);
            wipe(companionAnisetteUrlUtf8);
            wipe(twoFactorCodeUtf8);
            wipe(rawPasswordUtf8);
            wipe(credentialUtf8);
        }
    }

    private static int writeTlv(byte[] out, int pos, int tag, byte[] value) {
        if (value == null) {
            return pos;
        }
        if (value.length > 0xFFFF || value.length > MAX_FIELD_BYTES) {
            throw new IllegalArgumentException("TLV field exceeds maximum length");
        }
        out[pos++] = (byte) tag;
        out[pos++] = (byte) ((value.length >>> 8) & 0xFF);
        out[pos++] = (byte) (value.length & 0xFF);
        System.arraycopy(value, 0, out, pos, value.length);
        return pos + value.length;
    }

    private static byte[] copySecretUtf8(byte[] frame, int pos, int len) {
        if (len == 0 || len > MAX_FIELD_BYTES) {
            throw new IllegalArgumentException("Invalid Desktop Apple account TLV secret field length");
        }
        if (!WatchAccountsInfoCodec.isValidUtf8(frame, pos, len)) {
            throw new IllegalArgumentException("Malformed UTF-8 in Desktop Apple account TLV");
        }
        byte[] copy = new byte[len];
        System.arraycopy(frame, pos, copy, 0, len);
        return copy;
    }

    private static String decodeSafeAscii(byte[] frame, int pos, int len, int maxLen) {
        if (len == 0 || len > maxLen) {
            throw new IllegalArgumentException("Invalid Desktop Apple account TLV ASCII field length");
        }
        for (int i = pos; i < pos + len; i++) {
            int b = frame[i] & 0xFF;
            if (b < 0x20 || b > 0x7E) {
                throw new IllegalArgumentException("Non-printable ASCII in Desktop Apple account TLV");
            }
        }
        return new String(frame, pos, len, StandardCharsets.US_ASCII);
    }

    private static boolean isSafeAscii(String text, int maxLen) {
        if (text.isEmpty() || text.length() > maxLen) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c > 0x7E) {
                return false;
            }
        }
        return true;
    }

    private static byte[] cloneValidatedUtf8(byte[] src) {
        if (src == null || src.length == 0) {
            return null;
        }
        if (src.length > MAX_FIELD_BYTES) {
            throw new IllegalArgumentException("Desktop Apple account field exceeds maximum size");
        }
        if (!WatchAccountsInfoCodec.isValidUtf8(src, 0, src.length)) {
            throw new IllegalArgumentException("Desktop Apple account field is not valid UTF-8");
        }
        return src.clone();
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }
}
