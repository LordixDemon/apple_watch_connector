package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Phase A1 codec for Apple {@code com.apple.private.alloy.anisette}
 * ({@code AKCommandMessage} / {@code AKReplyMessage} + archived {@code AKAnisetteData}).
 *
 * <p>Every sensitive Anisette value ({@code _machineID}, {@code _oneTimePassword},
 * {@code _routingInfo}) is stored in wipeable {@code byte[]} / cleared fields, never
 * included in exception messages or {@code toString()}, and decoded binary plist
 * containers are wiped unconditionally in {@code finally}. Strictly Android API 33 compatible.</p>
 */
final class WatchAnisetteCodec {
    static final long AK_TYPE_COMMAND = 0L;
    static final long AK_TYPE_REPLY = 1L;

    static final long CMD_FETCH_ANISETTE = 1L;
    static final long CMD_LEGACY_ANISETTE = 2L;
    static final long CMD_PROVISION_ANISETTE = 3L;
    static final long CMD_SYNC_ANISETTE = 4L;
    static final long CMD_ERASE_ANISETTE = 5L;
    static final long CMD_FETCH_PEER_ATTESTATION = 6L;

    static final int MAX_MESSAGE_BYTES = 32 * 1024;
    static final int MAX_ARCHIVE_BYTES = 16 * 1024;
    static final int MAX_FIELD_BYTES = 1024;

    private static final int MAX_MESSAGE_OBJECTS = 256;
    private static final int MAX_ARCHIVE_OBJECTS = 64;
    private static final int MAX_ERROR_DOMAIN_LEN = 128;

    private WatchAnisetteCodec() {
    }

    static byte[] encodeFetchAnisetteCommand(UUID akid, boolean shouldProvision) {
        if (akid == null) {
            throw new IllegalArgumentException("Anisette command identifier is absent");
        }
        LinkedHashMap<String, Object> message = new LinkedHashMap<>();
        message.put("aktyp", Long.valueOf(AK_TYPE_COMMAND));
        message.put("akid", akid.toString().toUpperCase(Locale.ROOT));
        message.put("akcmd", Long.valueOf(CMD_FETCH_ANISETTE));
        message.put("akarg", Boolean.valueOf(shouldProvision));
        return AppleBinaryPropertyList.encodeBounded(message, MAX_MESSAGE_BYTES);
    }

    static Reply decodeReply(byte[] bplistBytes) {
        if (bplistBytes == null || bplistBytes.length == 0 || bplistBytes.length > MAX_MESSAGE_BYTES) {
            throw new IllegalArgumentException("Invalid Anisette reply length");
        }
        Object decoded = AppleBinaryPropertyList.decodeBounded(
                bplistBytes, MAX_MESSAGE_BYTES, MAX_MESSAGE_OBJECTS, true);
        AnisetteData parsedData = null;
        try {
            if (!(decoded instanceof Map<?, ?> rawMap)) {
                throw new IllegalArgumentException("Anisette message root is not a dictionary");
            }
            Object aktyp = rawMap.get("aktyp");
            if (!(aktyp instanceof Long typeValue) || typeValue.longValue() != AK_TYPE_REPLY) {
                throw new IllegalArgumentException("Anisette message is not a reply");
            }
            UUID akid = parseCanonicalUuidField(rawMap.get("akid"));
            UUID akrid = parseCanonicalUuidField(rawMap.get("akrid"));
            Object aksuc = rawMap.get("aksuc");
            if (!(aksuc instanceof Boolean successFlag)) {
                throw new IllegalArgumentException("Anisette reply success flag is invalid");
            }
            boolean success = successFlag.booleanValue();

            Object akret = rawMap.get("akret");
            if (akret != null && !(akret instanceof byte[])) {
                throw new IllegalArgumentException("Anisette reply payload has invalid type");
            }

            if (success) {
                if (!(akret instanceof byte[] archiveBytes)
                        || archiveBytes.length == 0
                        || archiveBytes.length > MAX_ARCHIVE_BYTES) {
                    throw new IllegalArgumentException("Anisette success reply is missing archive payload");
                }
                parsedData = decodeArchivedAnisetteData(archiveBytes);
                AnisetteData ownership = parsedData;
                parsedData = null;
                return new Reply(akid, akrid, true, ownership, null, null);
            }

            String errorDomain = null;
            Long errorCode = null;
            Object akerd = rawMap.get("akerd");
            if (akerd instanceof byte[] errorBytes
                    && errorBytes.length > 0
                    && errorBytes.length <= MAX_ARCHIVE_BYTES) {
                ErrorInfo errorInfo = extractBestEffortNsError(errorBytes);
                errorDomain = errorInfo.domain;
                errorCode = errorInfo.code;
            }
            return new Reply(akid, akrid, false, null, errorDomain, errorCode);
        } catch (RuntimeException failure) {
            if (parsedData != null) {
                parsedData.destroy();
            }
            throw failure;
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    private static AnisetteData decodeArchivedAnisetteData(byte[] archiveBytes) {
        KeyedArchiverCodec.Archive archive = KeyedArchiverCodec.decodeArchive(
                archiveBytes, MAX_ARCHIVE_BYTES, MAX_ARCHIVE_OBJECTS, true);
        byte[] machineIdUtf8 = null;
        byte[] otpUtf8 = null;
        try {
            KeyedArchiverCodec.DecodeBudget budget =
                    new KeyedArchiverCodec.DecodeBudget(MAX_ARCHIVE_OBJECTS, MAX_ARCHIVE_BYTES);
            budget.consumeNode();
            int rootUid = archive.topReference().value();
            budget.enterUid(rootUid);
            try {
                List<Object> objects = archive.objects();
                Map<String, Object> root = KeyedArchiverCodec.requireObjectDictionary(
                        objects, archive.topReference(), "AKAnisetteData");
                KeyedArchiverCodec.requireExactClass(objects, root.get("$class"), "AKAnisetteData");

                String machineId = KeyedArchiverCodec.optionalStringField(
                        objects, root, "_machineID", "AKAnisetteData machineID", budget);
                if (machineId == null || machineId.isEmpty()) {
                    throw new IllegalArgumentException("AKAnisetteData machineID is absent");
                }
                machineIdUtf8 = machineId.getBytes(StandardCharsets.UTF_8);
                if (machineIdUtf8.length == 0 || machineIdUtf8.length > MAX_FIELD_BYTES) {
                    throw new IllegalArgumentException("AKAnisetteData machineID length is invalid");
                }

                String oneTimePassword = KeyedArchiverCodec.optionalStringField(
                        objects, root, "_oneTimePassword", "AKAnisetteData oneTimePassword", budget);
                if (oneTimePassword == null || oneTimePassword.isEmpty()) {
                    throw new IllegalArgumentException("AKAnisetteData oneTimePassword is absent");
                }
                otpUtf8 = oneTimePassword.getBytes(StandardCharsets.UTF_8);
                if (otpUtf8.length == 0 || otpUtf8.length > MAX_FIELD_BYTES) {
                    throw new IllegalArgumentException("AKAnisetteData oneTimePassword length is invalid");
                }

                long routingInfo = KeyedArchiverCodec.requireUnsigned64(
                        objects, root.get("_routingInfo"), "AKAnisetteData routingInfo");

                return new AnisetteData(machineIdUtf8, otpUtf8, routingInfo);
            } finally {
                budget.exitUid(rootUid);
            }
        } finally {
            if (machineIdUtf8 != null) Arrays.fill(machineIdUtf8, (byte) 0);
            if (otpUtf8 != null) Arrays.fill(otpUtf8, (byte) 0);
            archive.wipeByteArrays();
        }
    }

    private static ErrorInfo extractBestEffortNsError(byte[] errorBytes) {
        KeyedArchiverCodec.Archive archive = null;
        try {
            archive = KeyedArchiverCodec.decodeArchive(
                    errorBytes, MAX_ARCHIVE_BYTES, MAX_ARCHIVE_OBJECTS, false);
            KeyedArchiverCodec.DecodeBudget budget =
                    new KeyedArchiverCodec.DecodeBudget(MAX_ARCHIVE_OBJECTS, MAX_ARCHIVE_BYTES);
            budget.consumeNode();
            int rootUid = archive.topReference().value();
            budget.enterUid(rootUid);
            try {
                List<Object> objects = archive.objects();
                Map<String, Object> root = KeyedArchiverCodec.requireObjectDictionary(
                        objects, archive.topReference(), "NSError");
                KeyedArchiverCodec.requireClass(
                        objects, root.get("$class"), KeyedArchiverCodec.NSERROR_CLASSES, "NSError");
                Long code = KeyedArchiverCodec.optionalIntegralField(
                        objects, root.get("NSCode"), "NSError code");
                String rawDomain = KeyedArchiverCodec.optionalStringField(
                        objects, root, "NSDomain", "NSError domain", budget);
                String domain = isValidErrorDomain(rawDomain) ? rawDomain : null;
                return new ErrorInfo(domain, code);
            } finally {
                budget.exitUid(rootUid);
            }
        } catch (RuntimeException ignored) {
            return ErrorInfo.EMPTY;
        } finally {
            if (archive != null) {
                archive.wipeByteArrays();
            }
        }
    }

    private static UUID parseCanonicalUuidField(Object raw) {
        if (!(raw instanceof String text) || !BridgeCodecSupport.isCanonicalUuid(text)) {
            throw new IllegalArgumentException("Anisette reply UUID field is invalid");
        }
        return UUID.fromString(text);
    }

    private static boolean isValidErrorDomain(String domain) {
        if (domain == null || domain.isEmpty() || domain.length() > MAX_ERROR_DOMAIN_LEN) {
            return false;
        }
        for (int i = 0; i < domain.length(); i++) {
            char c = domain.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '.'
                    || c == '_'
                    || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private record ErrorInfo(String domain, Long code) {
        static final ErrorInfo EMPTY = new ErrorInfo(null, null);
    }

    static final class AnisetteData implements AutoCloseable {
        private final byte[] machineIdUtf8;
        private final byte[] oneTimePasswordUtf8;
        private long routingInfo;
        private boolean destroyed;

        AnisetteData(byte[] machineIdUtf8, byte[] oneTimePasswordUtf8, long routingInfo) {
            if (machineIdUtf8 == null
                    || machineIdUtf8.length == 0
                    || machineIdUtf8.length > MAX_FIELD_BYTES) {
                throw new IllegalArgumentException("Invalid Anisette machineId");
            }
            if (oneTimePasswordUtf8 == null
                    || oneTimePasswordUtf8.length == 0
                    || oneTimePasswordUtf8.length > MAX_FIELD_BYTES) {
                throw new IllegalArgumentException("Invalid Anisette oneTimePassword");
            }
            this.machineIdUtf8 = machineIdUtf8.clone();
            this.oneTimePasswordUtf8 = oneTimePasswordUtf8.clone();
            this.routingInfo = routingInfo;
        }

        byte[] machineIdUtf8() {
            return destroyed ? null : machineIdUtf8.clone();
        }

        byte[] oneTimePasswordUtf8() {
            return destroyed ? null : oneTimePasswordUtf8.clone();
        }

        long routingInfo() {
            return destroyed ? 0L : routingInfo;
        }

        String routingInfoUnsignedString() {
            return destroyed ? null : Long.toUnsignedString(routingInfo);
        }

        AnisetteData copy() {
            if (destroyed) {
                throw new IllegalStateException("AnisetteData is destroyed");
            }
            return new AnisetteData(machineIdUtf8, oneTimePasswordUtf8, routingInfo);
        }

        boolean isDestroyed() {
            return destroyed;
        }

        void destroy() {
            destroyed = true;
            Arrays.fill(machineIdUtf8, (byte) 0);
            Arrays.fill(oneTimePasswordUtf8, (byte) 0);
            routingInfo = 0L;
        }

        @Override
        public void close() {
            destroy();
        }

        @Override
        public String toString() {
            return "AnisetteData[values withheld]";
        }
    }

    static final class Reply implements AutoCloseable {
        private final UUID akid;
        private final UUID akrid;
        private final boolean success;
        private final AnisetteData anisetteData;
        private final String errorDomain;
        private final Long errorCode;

        Reply(
                UUID akid,
                UUID akrid,
                boolean success,
                AnisetteData anisetteData,
                String errorDomain,
                Long errorCode) {
            this.akid = Objects.requireNonNull(akid, "Missing Anisette akid");
            this.akrid = Objects.requireNonNull(akrid, "Missing Anisette akrid");
            this.success = success;
            this.anisetteData = anisetteData;
            this.errorDomain = errorDomain;
            this.errorCode = errorCode;
        }

        UUID akid() { return akid; }
        UUID akrid() { return akrid; }
        boolean success() { return success; }
        AnisetteData anisetteData() { return anisetteData; }
        String errorDomain() { return errorDomain; }
        Long errorCode() { return errorCode; }

        void destroy() {
            if (anisetteData != null) {
                anisetteData.destroy();
            }
        }

        @Override
        public void close() {
            destroy();
        }

        @Override
        public String toString() {
            return "AnisetteReply[success=" + success
                    + ", hasData=" + (anisetteData != null)
                    + ", hasError=" + (errorCode != null || errorDomain != null)
                    + ", values withheld]";
        }
    }
}
