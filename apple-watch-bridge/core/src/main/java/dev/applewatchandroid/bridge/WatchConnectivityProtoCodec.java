package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * ASM-verified protobuf wire codec for all 13 {@code WCDProto*} messages,
 * {@code WCContentIndex} ({@code bplist00 NSArray<String>}), and Apple
 * {@code WCErrorDomain} codes ({@code 7001..7019}).
 *
 * <p>All WatchConnectivity IDS protobuf frames carry {@code isResponse = false}
 * on the wire; reply correlation uses {@code peerResponseIdentifier}.</p>
 */
final class WatchConnectivityProtoCodec {
    static final int PROTOCOL_VERSION = 1;

    // Exact WCDPayloadSendType (IDSProtobuf.type, ALL sent with isResponse = false)
    static final int TYPE_REQUEST = 1;
    static final int TYPE_RESPONSE = 2;
    static final int TYPE_APPLICATION_CONTEXT = 3;
    static final int TYPE_DAEMON_STARTED = 4;
    static final int TYPE_DAEMONS_CLIENTS_INFORMATION = 5;
    static final int TYPE_USER_INFO_COMPLICATION = 9;
    static final int TYPE_FIRST_UNLOCK_STATE = 10;
    static final int TYPE_FIRST_UNLOCK_REQUEST = 11;
    static final int TYPE_FIRST_UNLOCK_ACK = 12;
    static final int TYPE_PAIRED_SYNC_COMPLICATIONS_STARTED = 15;
    static final int TYPE_PAIRED_SYNC_COMPLICATIONS_STARTED_ACK = 16;
    static final int TYPE_INSTALLED_APPS_UPDATED = 17;

    static final int MAX_MESSAGE_BYTES = 64 * 1024;
    static final int MAX_APPLICATION_CONTEXT_BYTES = 256 * 1024;
    static final int MAX_USER_INFO_BYTES = 64 * 1024;
    static final int MAX_CORE_LOCATION_BYTES = 16 * 1024;
    static final int MAX_CONTENT_INDEX_ENTRIES = 7_000;
    static final int MAX_CONTENT_INDEX_BYTES = 1024 * 1024;
    static final int MAX_STRING_BYTES = 512;

    // WCErrorDomain error codes (WatchConnectivity.framework)
    static final int WC_ERROR_GENERIC = 7001;
    static final int WC_ERROR_SESSION_NOT_SUPPORTED = 7002;
    static final int WC_ERROR_SESSION_MISSING_DELEGATE = 7003;
    static final int WC_ERROR_SESSION_NOT_ACTIVATED = 7004;
    static final int WC_ERROR_DEVICE_NOT_PAIRED = 7005;
    static final int WC_ERROR_WATCH_APP_NOT_INSTALLED = 7006;
    static final int WC_ERROR_NOT_REACHABLE = 7007;
    static final int WC_ERROR_INVALID_PARAMETER = 7008;
    static final int WC_ERROR_PAYLOAD_TOO_LARGE = 7009;
    static final int WC_ERROR_PAYLOAD_UNSUPPORTED_TYPES = 7010;
    static final int WC_ERROR_MESSAGE_REPLY_FAILED = 7011;
    static final int WC_ERROR_MESSAGE_REPLY_TIMED_OUT = 7012;
    static final int WC_ERROR_FILE_ACCESS_DENIED = 7013;
    static final int WC_ERROR_DELIVERY_FAILED = 7014;
    static final int WC_ERROR_INSUFFICIENT_SPACE = 7015;
    static final int WC_ERROR_SESSION_INACTIVE = 7016;
    static final int WC_ERROR_TRANSFER_TIMED_OUT = 7017;
    static final int WC_ERROR_COMPANION_APP_NOT_INSTALLED = 7018;
    static final int WC_ERROR_WATCH_ONLY_APP = 7019;

    private static final int WIRE_VARINT = 0;
    private static final int WIRE_FIXED64 = 1;
    private static final int WIRE_LENGTH_DELIMITED = 2;
    private static final int WIRE_FIXED32 = 5;

    private WatchConnectivityProtoCodec() {
    }

    static boolean isValidWcErrorCode(int code) {
        return code == 0 || (code >= WC_ERROR_GENERIC && code <= WC_ERROR_WATCH_ONLY_APP);
    }

    /** Maps IDS delivery/transport error codes to Apple {@code WCErrorCode} values. */
    static int wcErrorForIdsError(int idsErrorCode, boolean isMessageReply) {
        return switch (idsErrorCode) {
            case 23 -> isMessageReply ? WC_ERROR_MESSAGE_REPLY_TIMED_OUT : WC_ERROR_TRANSFER_TIMED_OUT;
            case 24, 25 -> WC_ERROR_NOT_REACHABLE;
            case 26 -> WC_ERROR_PAYLOAD_TOO_LARGE;
            case 27 -> WC_ERROR_DEVICE_NOT_PAIRED;
            case 28 -> WC_ERROR_INSUFFICIENT_SPACE;
            case 35 -> WC_ERROR_WATCH_APP_NOT_INSTALLED;
            default -> isMessageReply ? WC_ERROR_MESSAGE_REPLY_FAILED : WC_ERROR_DELIVERY_FAILED;
        };
    }

    // --- WCContentIndex (bplist00 NSArray<String>, cap 7000) ---

    static byte[] encodeContentIndex(List<String> entries) {
        if (entries == null || entries.size() > MAX_CONTENT_INDEX_ENTRIES) {
            throw new IllegalArgumentException("WCContentIndex entry count out of bounds");
        }
        List<String> clean = new ArrayList<>(entries.size());
        for (String item : entries) {
            if (item == null || item.isEmpty() || item.length() > MAX_STRING_BYTES) {
                throw new IllegalArgumentException("Invalid WCContentIndex entry");
            }
            clean.add(item);
        }
        return AppleBinaryPropertyList.encodeBounded(clean, MAX_CONTENT_INDEX_BYTES);
    }

    static List<String> decodeContentIndex(byte[] bplist) {
        if (bplist == null || bplist.length == 0) {
            return List.of();
        }
        if (bplist.length > MAX_CONTENT_INDEX_BYTES) {
            throw new IllegalArgumentException("WCContentIndex bplist exceeds size limit");
        }
        Object decoded = AppleBinaryPropertyList.decodeBounded(bplist, MAX_CONTENT_INDEX_BYTES, 16_384);
        if (!(decoded instanceof List<?> list)) {
            IdsMessageProtectionIdentity.wipeValues(decoded);
            throw new IllegalArgumentException("WCContentIndex root must be an array");
        }
        if (list.size() > MAX_CONTENT_INDEX_ENTRIES) {
            throw new IllegalArgumentException("WCContentIndex exceeds 7000 entries");
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof String s) || s.length() > MAX_STRING_BYTES) {
                throw new IllegalArgumentException("Invalid WCContentIndex element");
            }
            out.add(s);
        }
        return Collections.unmodifiableList(out);
    }

    // --- 1. WCDProtoMessageRequest (type = 1) ---
    // 1:u32 version, 2:bytes clientData, 3:bool expectsResponse, 4:bool dictionaryMessage,
    // 5:bool isInUse (default true when omitted), 6:bytes coreLocationData
    static final class MessageRequest implements AutoCloseable {
        final int version;
        private byte[] clientData;
        final boolean expectsResponse;
        final boolean dictionaryMessage;
        final boolean isInUse;
        private byte[] coreLocationData;
        private boolean closed;

        MessageRequest(
                int version,
                byte[] clientData,
                boolean expectsResponse,
                boolean dictionaryMessage,
                boolean isInUse,
                byte[] coreLocationData) {
            if (version < 0) {
                throw new IllegalArgumentException("Invalid version");
            }
            if (clientData != null && clientData.length > MAX_MESSAGE_BYTES) {
                throw new IllegalArgumentException("MessageRequest clientData exceeds 64 KiB");
            }
            if (coreLocationData != null && coreLocationData.length > MAX_CORE_LOCATION_BYTES) {
                throw new IllegalArgumentException("MessageRequest coreLocationData exceeds limit");
            }
            this.version = version;
            this.clientData = clientData == null ? new byte[0] : clientData.clone();
            this.expectsResponse = expectsResponse;
            this.dictionaryMessage = dictionaryMessage;
            this.isInUse = isInUse;
            this.coreLocationData = coreLocationData == null ? null : coreLocationData.clone();
        }

        byte[] clientData() {
            requireOpen();
            return clientData.clone();
        }

        byte[] coreLocationData() {
            requireOpen();
            return coreLocationData == null ? null : coreLocationData.clone();
        }

        byte[] encode() {
            requireOpen();
            ByteArrayOutputStream out = new ByteArrayOutputStream(64 + clientData.length);
            writeU32Field(out, 1, version);
            if (clientData.length > 0) {
                writeBytesField(out, 2, clientData);
            }
            if (expectsResponse) {
                writeBoolField(out, 3, true);
            }
            if (dictionaryMessage) {
                writeBoolField(out, 4, true);
            }
            writeBoolField(out, 5, isInUse);
            if (coreLocationData != null && coreLocationData.length > 0) {
                writeBytesField(out, 6, coreLocationData);
            }
            return out.toByteArray();
        }

        static MessageRequest decode(byte[] payload) {
            ProtoReader r = new ProtoReader(payload, MAX_MESSAGE_BYTES + MAX_CORE_LOCATION_BYTES + 256);
            int version = PROTOCOL_VERSION;
            byte[] clientData = null;
            boolean expectsResponse = false;
            boolean dictionaryMessage = false;
            boolean isInUse = true; // default true per ASM
            byte[] coreLocationData = null;
            boolean ok = false;
            try {
                while (r.hasRemaining()) {
                    int tag = r.readTag();
                    switch (fieldNumber(tag)) {
                        case 1 -> {
                            requireWire(tag, WIRE_VARINT);
                            version = r.readU32();
                        }
                        case 2 -> {
                            requireWire(tag, WIRE_LENGTH_DELIMITED);
                            wipe(clientData);
                            clientData = r.readBytes(MAX_MESSAGE_BYTES);
                        }
                        case 3 -> {
                            requireWire(tag, WIRE_VARINT);
                            expectsResponse = r.readBool();
                        }
                        case 4 -> {
                            requireWire(tag, WIRE_VARINT);
                            dictionaryMessage = r.readBool();
                        }
                        case 5 -> {
                            requireWire(tag, WIRE_VARINT);
                            isInUse = r.readBool();
                        }
                        case 6 -> {
                            requireWire(tag, WIRE_LENGTH_DELIMITED);
                            wipe(coreLocationData);
                            coreLocationData = r.readBytes(MAX_CORE_LOCATION_BYTES);
                        }
                        default -> r.skipField(tag);
                    }
                }
                MessageRequest req = new MessageRequest(
                        version, clientData, expectsResponse, dictionaryMessage, isInUse, coreLocationData);
                ok = true;
                return req;
            } finally {
                wipe(clientData);
                wipe(coreLocationData);
                if (!ok) {
                    // Already wiped above.
                }
            }
        }

        private void requireOpen() {
            if (closed) {
                throw new IllegalStateException("MessageRequest is closed");
            }
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            wipe(clientData);
            wipe(coreLocationData);
            clientData = new byte[0];
            coreLocationData = null;
        }

        @Override
        public String toString() {
            return "WCDProtoMessageRequest[v=" + version
                    + ", expectsResponse=" + expectsResponse
                    + ", dict=" + dictionaryMessage
                    + ", inUse=" + isInUse + "]";
        }
    }

    // --- 2. WCDProtoMessageResponse (type = 2) ---
    // 1:u32 version, 2:bytes clientData, 3:u32 errorCode, 4:bool dictionaryMessage
    static final class MessageResponse implements AutoCloseable {
        final int version;
        private byte[] clientData;
        final int errorCode;
        final boolean dictionaryMessage;
        private boolean closed;

        MessageResponse(int version, byte[] clientData, int errorCode, boolean dictionaryMessage) {
            if (version < 0 || errorCode < 0) {
                throw new IllegalArgumentException("Invalid MessageResponse version or errorCode");
            }
            if (clientData != null && clientData.length > MAX_MESSAGE_BYTES) {
                throw new IllegalArgumentException("MessageResponse clientData exceeds 64 KiB");
            }
            this.version = version;
            this.clientData = clientData == null ? new byte[0] : clientData.clone();
            this.errorCode = errorCode;
            this.dictionaryMessage = dictionaryMessage;
        }

        byte[] clientData() {
            requireOpen();
            return clientData.clone();
        }

        byte[] encode() {
            requireOpen();
            ByteArrayOutputStream out = new ByteArrayOutputStream(32 + clientData.length);
            writeU32Field(out, 1, version);
            if (clientData.length > 0) {
                writeBytesField(out, 2, clientData);
            }
            if (errorCode != 0) {
                writeU32Field(out, 3, errorCode);
            }
            if (dictionaryMessage) {
                writeBoolField(out, 4, true);
            }
            return out.toByteArray();
        }

        static MessageResponse decode(byte[] payload) {
            ProtoReader r = new ProtoReader(payload, MAX_MESSAGE_BYTES + 256);
            int version = PROTOCOL_VERSION;
            byte[] clientData = null;
            int errorCode = 0;
            boolean dictionaryMessage = false;
            try {
                while (r.hasRemaining()) {
                    int tag = r.readTag();
                    switch (fieldNumber(tag)) {
                        case 1 -> {
                            requireWire(tag, WIRE_VARINT);
                            version = r.readU32();
                        }
                        case 2 -> {
                            requireWire(tag, WIRE_LENGTH_DELIMITED);
                            wipe(clientData);
                            clientData = r.readBytes(MAX_MESSAGE_BYTES);
                        }
                        case 3 -> {
                            requireWire(tag, WIRE_VARINT);
                            errorCode = r.readU32();
                        }
                        case 4 -> {
                            requireWire(tag, WIRE_VARINT);
                            dictionaryMessage = r.readBool();
                        }
                        default -> r.skipField(tag);
                    }
                }
                return new MessageResponse(version, clientData, errorCode, dictionaryMessage);
            } finally {
                wipe(clientData);
            }
        }

        private void requireOpen() {
            if (closed) {
                throw new IllegalStateException("MessageResponse is closed");
            }
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            wipe(clientData);
            clientData = new byte[0];
        }

        @Override
        public String toString() {
            return "WCDProtoMessageResponse[v=" + version + ", errorCode=" + errorCode
                    + ", dict=" + dictionaryMessage + "]";
        }
    }

    // --- 3. WCDProtoApplicationContext (type = 3) ---
    // 1:u32 version, 2:bytes clientData (PizBuf, max 256 KiB)
    static final class ApplicationContext implements AutoCloseable {
        final int version;
        private byte[] clientData;
        private boolean closed;

        ApplicationContext(int version, byte[] clientData) {
            if (version < 0) {
                throw new IllegalArgumentException("Invalid version");
            }
            if (clientData != null && clientData.length > MAX_APPLICATION_CONTEXT_BYTES) {
                throw new IllegalArgumentException("ApplicationContext exceeds 256 KiB");
            }
            this.version = version;
            this.clientData = clientData == null ? new byte[0] : clientData.clone();
        }

        byte[] clientData() {
            requireOpen();
            return clientData.clone();
        }

        byte[] encode() {
            requireOpen();
            ByteArrayOutputStream out = new ByteArrayOutputStream(16 + clientData.length);
            writeU32Field(out, 1, version);
            if (clientData.length > 0) {
                writeBytesField(out, 2, clientData);
            }
            return out.toByteArray();
        }

        static ApplicationContext decode(byte[] payload) {
            ProtoReader r = new ProtoReader(payload, MAX_APPLICATION_CONTEXT_BYTES + 256);
            int version = PROTOCOL_VERSION;
            byte[] clientData = null;
            try {
                while (r.hasRemaining()) {
                    int tag = r.readTag();
                    switch (fieldNumber(tag)) {
                        case 1 -> {
                            requireWire(tag, WIRE_VARINT);
                            version = r.readU32();
                        }
                        case 2 -> {
                            requireWire(tag, WIRE_LENGTH_DELIMITED);
                            wipe(clientData);
                            clientData = r.readBytes(MAX_APPLICATION_CONTEXT_BYTES);
                        }
                        default -> r.skipField(tag);
                    }
                }
                return new ApplicationContext(version, clientData);
            } finally {
                wipe(clientData);
            }
        }

        private void requireOpen() {
            if (closed) {
                throw new IllegalStateException("ApplicationContext is closed");
            }
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            wipe(clientData);
            clientData = new byte[0];
        }

        @Override
        public String toString() {
            return "WCDProtoApplicationContext[v=" + version + "]";
        }
    }

    // --- 4. WCDProtoDaemonStartedUp (type = 4) ---
    record DaemonStartedUp(int version) {
        DaemonStartedUp {
            if (version < 0) {
                throw new IllegalArgumentException("Invalid version");
            }
        }

        byte[] encode() {
            ByteArrayOutputStream out = new ByteArrayOutputStream(8);
            writeU32Field(out, 1, version);
            return out.toByteArray();
        }

        static DaemonStartedUp decode(byte[] payload) {
            return new DaemonStartedUp(decodeVersionOnly(payload));
        }
    }

    // --- 5. WCDProtoDaemonClientsInformation (type = 5) ---
    // 1:u32 version, 2:bytes informationData (bplist00 NSArray<String>)
    static final class DaemonClientsInformation implements AutoCloseable {
        final int version;
        private byte[] informationData;
        private boolean closed;

        DaemonClientsInformation(int version, byte[] informationData) {
            if (version < 0) {
                throw new IllegalArgumentException("Invalid version");
            }
            if (informationData != null && informationData.length > MAX_CONTENT_INDEX_BYTES) {
                throw new IllegalArgumentException("DaemonClientsInformation exceeds limit");
            }
            this.version = version;
            this.informationData = informationData == null ? new byte[0] : informationData.clone();
        }

        byte[] informationData() {
            requireOpen();
            return informationData.clone();
        }

        List<String> clientIds() {
            requireOpen();
            return decodeContentIndex(informationData);
        }

        static DaemonClientsInformation forClients(int version, List<String> clientIds) {
            byte[] encoded = encodeContentIndex(clientIds);
            try {
                return new DaemonClientsInformation(version, encoded);
            } finally {
                wipe(encoded);
            }
        }

        byte[] encode() {
            requireOpen();
            ByteArrayOutputStream out = new ByteArrayOutputStream(16 + informationData.length);
            writeU32Field(out, 1, version);
            if (informationData.length > 0) {
                writeBytesField(out, 2, informationData);
            }
            return out.toByteArray();
        }

        static DaemonClientsInformation decode(byte[] payload) {
            ProtoReader r = new ProtoReader(payload, MAX_CONTENT_INDEX_BYTES + 256);
            int version = PROTOCOL_VERSION;
            byte[] info = null;
            try {
                while (r.hasRemaining()) {
                    int tag = r.readTag();
                    switch (fieldNumber(tag)) {
                        case 1 -> {
                            requireWire(tag, WIRE_VARINT);
                            version = r.readU32();
                        }
                        case 2 -> {
                            requireWire(tag, WIRE_LENGTH_DELIMITED);
                            wipe(info);
                            info = r.readBytes(MAX_CONTENT_INDEX_BYTES);
                        }
                        default -> r.skipField(tag);
                    }
                }
                return new DaemonClientsInformation(version, info);
            } finally {
                wipe(info);
            }
        }

        private void requireOpen() {
            if (closed) {
                throw new IllegalStateException("DaemonClientsInformation is closed");
            }
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            wipe(informationData);
            informationData = new byte[0];
        }

        @Override
        public String toString() {
            return "WCDProtoDaemonClientsInformation[v=" + version + "]";
        }
    }

    // --- 6. WCDProtoUserInfoTransfer (type = 9 & inside 0x16 t=2 file) ---
    // 1:u32 version, 2:bytes clientData (PizBuf, max 64 KiB), 3:string transferIdentifier
    static final class UserInfoTransfer implements AutoCloseable {
        final int version;
        private byte[] clientData;
        final String transferIdentifier;
        private boolean closed;

        UserInfoTransfer(int version, byte[] clientData, String transferIdentifier) {
            if (version < 0) {
                throw new IllegalArgumentException("Invalid version");
            }
            if (clientData != null && clientData.length > MAX_USER_INFO_BYTES) {
                throw new IllegalArgumentException("UserInfoTransfer clientData exceeds 64 KiB");
            }
            if (transferIdentifier != null && transferIdentifier.length() > MAX_STRING_BYTES) {
                throw new IllegalArgumentException("UserInfoTransfer transferIdentifier too long");
            }
            this.version = version;
            this.clientData = clientData == null ? new byte[0] : clientData.clone();
            this.transferIdentifier = transferIdentifier;
        }

        byte[] clientData() {
            requireOpen();
            return clientData.clone();
        }

        byte[] encode() {
            requireOpen();
            ByteArrayOutputStream out = new ByteArrayOutputStream(64 + clientData.length);
            writeU32Field(out, 1, version);
            if (clientData.length > 0) {
                writeBytesField(out, 2, clientData);
            }
            if (transferIdentifier != null && !transferIdentifier.isEmpty()) {
                writeStringField(out, 3, transferIdentifier);
            }
            return out.toByteArray();
        }

        static UserInfoTransfer decode(byte[] payload) {
            ProtoReader r = new ProtoReader(payload, MAX_USER_INFO_BYTES + 1024);
            int version = PROTOCOL_VERSION;
            byte[] clientData = null;
            String transferId = null;
            try {
                while (r.hasRemaining()) {
                    int tag = r.readTag();
                    switch (fieldNumber(tag)) {
                        case 1 -> {
                            requireWire(tag, WIRE_VARINT);
                            version = r.readU32();
                        }
                        case 2 -> {
                            requireWire(tag, WIRE_LENGTH_DELIMITED);
                            wipe(clientData);
                            clientData = r.readBytes(MAX_USER_INFO_BYTES);
                        }
                        case 3 -> {
                            requireWire(tag, WIRE_LENGTH_DELIMITED);
                            transferId = r.readUtf8(MAX_STRING_BYTES);
                        }
                        default -> r.skipField(tag);
                    }
                }
                return new UserInfoTransfer(version, clientData, transferId);
            } finally {
                wipe(clientData);
            }
        }

        private void requireOpen() {
            if (closed) {
                throw new IllegalStateException("UserInfoTransfer is closed");
            }
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            wipe(clientData);
            clientData = new byte[0];
        }

        @Override
        public String toString() {
            return "WCDProtoUserInfoTransfer[v=" + version + "]";
        }
    }

    // --- 7. WCDProtoFirstUnlockState (type = 10) ---
    record FirstUnlockState(int version, boolean firstUnlocked) {
        FirstUnlockState {
            if (version < 0) {
                throw new IllegalArgumentException("Invalid version");
            }
        }

        byte[] encode() {
            ByteArrayOutputStream out = new ByteArrayOutputStream(12);
            writeU32Field(out, 1, version);
            writeBoolField(out, 2, firstUnlocked);
            return out.toByteArray();
        }

        static FirstUnlockState decode(byte[] payload) {
            VersionBool vb = decodeVersionAndBool(payload);
            return new FirstUnlockState(vb.version, vb.flag);
        }
    }

    // --- 8. WCDProtoFirstUnlockRequest (type = 11) ---
    record FirstUnlockRequest(int version) {
        FirstUnlockRequest {
            if (version < 0) {
                throw new IllegalArgumentException("Invalid version");
            }
        }

        byte[] encode() {
            ByteArrayOutputStream out = new ByteArrayOutputStream(8);
            writeU32Field(out, 1, version);
            return out.toByteArray();
        }

        static FirstUnlockRequest decode(byte[] payload) {
            return new FirstUnlockRequest(decodeVersionOnly(payload));
        }
    }

    // --- 9. WCDProtoFirstUnlockAck (type = 12) ---
    record FirstUnlockAck(int version, boolean acknowledgedState) {
        FirstUnlockAck {
            if (version < 0) {
                throw new IllegalArgumentException("Invalid version");
            }
        }

        byte[] encode() {
            ByteArrayOutputStream out = new ByteArrayOutputStream(12);
            writeU32Field(out, 1, version);
            writeBoolField(out, 2, acknowledgedState);
            return out.toByteArray();
        }

        static FirstUnlockAck decode(byte[] payload) {
            VersionBool vb = decodeVersionAndBool(payload);
            return new FirstUnlockAck(vb.version, vb.flag);
        }
    }

    // --- 10. WCDProtoPairedSyncComplicationsStarted (type = 15) ---
    record PairedSyncComplicationsStarted(int version) {
        PairedSyncComplicationsStarted {
            if (version < 0) {
                throw new IllegalArgumentException("Invalid version");
            }
        }

        byte[] encode() {
            ByteArrayOutputStream out = new ByteArrayOutputStream(8);
            writeU32Field(out, 1, version);
            return out.toByteArray();
        }

        static PairedSyncComplicationsStarted decode(byte[] payload) {
            return new PairedSyncComplicationsStarted(decodeVersionOnly(payload));
        }
    }

    // --- 11. WCDProtoPairedSyncComplicationsStartedAck (type = 16) ---
    record PairedSyncComplicationsStartedAck(int version, boolean success) {
        PairedSyncComplicationsStartedAck {
            if (version < 0) {
                throw new IllegalArgumentException("Invalid version");
            }
        }

        byte[] encode() {
            ByteArrayOutputStream out = new ByteArrayOutputStream(12);
            writeU32Field(out, 1, version);
            writeBoolField(out, 2, success);
            return out.toByteArray();
        }

        static PairedSyncComplicationsStartedAck decode(byte[] payload) {
            VersionBool vb = decodeVersionAndBool(payload);
            return new PairedSyncComplicationsStartedAck(vb.version, vb.flag);
        }
    }

    // --- 12. WCDProtoInstalledAppsChanged (type = 17) ---
    record InstalledAppsChanged(int version) {
        InstalledAppsChanged {
            if (version < 0) {
                throw new IllegalArgumentException("Invalid version");
            }
        }

        byte[] encode() {
            ByteArrayOutputStream out = new ByteArrayOutputStream(8);
            writeU32Field(out, 1, version);
            return out.toByteArray();
        }

        static InstalledAppsChanged decode(byte[] payload) {
            return new InstalledAppsChanged(decodeVersionOnly(payload));
        }
    }

    // --- 13. WCDProtoComplicationPing (codec-only) ---
    record ComplicationPing(int version, String communicationID) {
        ComplicationPing {
            if (version < 0) {
                throw new IllegalArgumentException("Invalid version");
            }
            if (communicationID != null && communicationID.length() > MAX_STRING_BYTES) {
                throw new IllegalArgumentException("ComplicationPing communicationID too long");
            }
        }

        byte[] encode() {
            ByteArrayOutputStream out = new ByteArrayOutputStream(64);
            writeU32Field(out, 1, version);
            if (communicationID != null && !communicationID.isEmpty()) {
                writeStringField(out, 2, communicationID);
            }
            return out.toByteArray();
        }

        static ComplicationPing decode(byte[] payload) {
            ProtoReader r = new ProtoReader(payload, 2048);
            int version = PROTOCOL_VERSION;
            String commId = null;
            while (r.hasRemaining()) {
                int tag = r.readTag();
                switch (fieldNumber(tag)) {
                    case 1 -> {
                        requireWire(tag, WIRE_VARINT);
                        version = r.readU32();
                    }
                    case 2 -> {
                        requireWire(tag, WIRE_LENGTH_DELIMITED);
                        commId = r.readUtf8(MAX_STRING_BYTES);
                    }
                    default -> r.skipField(tag);
                }
            }
            return new ComplicationPing(version, commId);
        }

        @Override
        public String toString() {
            return "WCDProtoComplicationPing[v=" + version + "]";
        }
    }

    // --- Protobuf wire helpers ---

    private record VersionBool(int version, boolean flag) {
    }

    private static int decodeVersionOnly(byte[] payload) {
        ProtoReader r = new ProtoReader(payload, 1024);
        int version = PROTOCOL_VERSION;
        while (r.hasRemaining()) {
            int tag = r.readTag();
            if (fieldNumber(tag) == 1) {
                requireWire(tag, WIRE_VARINT);
                version = r.readU32();
            } else {
                r.skipField(tag);
            }
        }
        return version;
    }

    private static VersionBool decodeVersionAndBool(byte[] payload) {
        ProtoReader r = new ProtoReader(payload, 1024);
        int version = PROTOCOL_VERSION;
        boolean flag = false;
        while (r.hasRemaining()) {
            int tag = r.readTag();
            switch (fieldNumber(tag)) {
                case 1 -> {
                    requireWire(tag, WIRE_VARINT);
                    version = r.readU32();
                }
                case 2 -> {
                    requireWire(tag, WIRE_VARINT);
                    flag = r.readBool();
                }
                default -> r.skipField(tag);
            }
        }
        return new VersionBool(version, flag);
    }

    private static void writeU32Field(ByteArrayOutputStream out, int field, int value) {
        writeVarint(out, (field << 3) | WIRE_VARINT);
        writeVarint(out, Integer.toUnsignedLong(value));
    }

    private static void writeBoolField(ByteArrayOutputStream out, int field, boolean value) {
        writeVarint(out, (field << 3) | WIRE_VARINT);
        out.write(value ? 1 : 0);
    }

    private static void writeBytesField(ByteArrayOutputStream out, int field, byte[] bytes) {
        writeVarint(out, (field << 3) | WIRE_LENGTH_DELIMITED);
        writeVarint(out, bytes.length);
        out.write(bytes, 0, bytes.length);
    }

    private static void writeStringField(ByteArrayOutputStream out, int field, String value) {
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        try {
            writeBytesField(out, field, utf8);
        } finally {
            wipe(utf8);
        }
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long v = value;
        while ((v & ~0x7fL) != 0L) {
            out.write((int) ((v & 0x7fL) | 0x80L));
            v >>>= 7;
        }
        out.write((int) v);
    }

    private static int fieldNumber(int tag) {
        return tag >>> 3;
    }

    private static void requireWire(int tag, int expectedWire) {
        if ((tag & 0x07) != expectedWire) {
            throw new IllegalArgumentException("Unexpected protobuf wire type");
        }
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private static final class ProtoReader {
        private final byte[] buf;
        private int pos;

        ProtoReader(byte[] buf, int maxLen) {
            if (buf == null || buf.length > maxLen) {
                throw new IllegalArgumentException("Protobuf payload is null or exceeds max length");
            }
            this.buf = buf;
        }

        boolean hasRemaining() {
            return pos < buf.length;
        }

        int readTag() {
            long tag = readVarint();
            if (tag <= 0 || tag > Integer.MAX_VALUE || (tag >>> 3) == 0) {
                throw new IllegalArgumentException("Invalid protobuf tag");
            }
            return (int) tag;
        }

        int readU32() {
            long v = readVarint();
            if (v < 0 || v > 0xffff_ffffL) {
                throw new IllegalArgumentException("Protobuf uint32 out of range");
            }
            return (int) v;
        }

        boolean readBool() {
            long v = readVarint();
            return v != 0L;
        }

        byte[] readBytes(int maxLen) {
            long len = readVarint();
            if (len < 0 || len > maxLen || len > buf.length - pos) {
                throw new IllegalArgumentException("Protobuf bytes field length invalid");
            }
            byte[] copy = Arrays.copyOfRange(buf, pos, pos + (int) len);
            pos += (int) len;
            return copy;
        }

        String readUtf8(int maxLen) {
            byte[] raw = readBytes(maxLen);
            try {
                return StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(raw))
                        .toString();
            } catch (CharacterCodingException badUtf8) {
                throw new IllegalArgumentException("Invalid UTF-8 protobuf string", badUtf8);
            } finally {
                wipe(raw);
            }
        }

        void skipField(int tag) {
            int wire = tag & 0x07;
            switch (wire) {
                case WIRE_VARINT -> readVarint();
                case WIRE_FIXED64 -> skipBytes(8);
                case WIRE_LENGTH_DELIMITED -> {
                    long len = readVarint();
                    if (len < 0 || len > buf.length - pos) {
                        throw new IllegalArgumentException("Truncated length-delimited field");
                    }
                    pos += (int) len;
                }
                case WIRE_FIXED32 -> skipBytes(4);
                default -> throw new IllegalArgumentException("Unsupported protobuf wire type: " + wire);
            }
        }

        private void skipBytes(int count) {
            if (count > buf.length - pos) {
                throw new IllegalArgumentException("Truncated fixed protobuf field");
            }
            pos += count;
        }

        private long readVarint() {
            long result = 0L;
            int shift = 0;
            while (shift < 64) {
                if (pos >= buf.length) {
                    throw new IllegalArgumentException("Truncated protobuf varint");
                }
                int b = buf[pos++] & 0xff;
                result |= ((long) (b & 0x7f)) << shift;
                if ((b & 0x80) == 0) {
                    return result;
                }
                shift += 7;
            }
            throw new IllegalArgumentException("Oversized protobuf varint");
        }
    }
}
