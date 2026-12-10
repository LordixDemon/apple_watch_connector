package dev.applewatchandroid.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Watch 21S71 CHRecentCallPb / TransactionsPb, carried by the native IDS dictionary service. */
final class NativeCallHistorySyncCodec {
    static final String TOPIC = IdsApplicationRoute.CALL_HISTORY_SYNC_SERVICE;
    static final int CONNECTED_INCOMING = 1, CONNECTED_OUTGOING = 2, ANSWERED_ELSEWHERE = 4,
            MISSED = 8, CANCELLED_OUTGOING = 16;
    static final int AVAILABLE = 0, BLOCKED = 1, UNAVAILABLE = 2;
    static final int MAX_BATCH_BYTES = 64 * 1024;
    static final String COMMAND = "CALL_HISTORY_SYNC_V1:";

    record Call(UUID identifier, String address, long startedAtMs, long durationSeconds,
                int status, int availability, boolean read, String displayName) {
        @Override public String toString() { return "CallHistoryRecord[details withheld]"; }
    }

    static byte[] upsert(Call call, boolean existing) {
        if (call == null || call.identifier() == null || call.address() == null || call.address().length() > 256
                || call.startedAtMs() < 0 || call.durationSeconds() < 0 || call.durationSeconds() > 366 * 86400L
                || !List.of(1, 2, 4, 8, 16).contains(call.status())
                || call.availability() < AVAILABLE || call.availability() > UNAVAILABLE
                || call.displayName() != null && call.displayName().length() > 1024) throw invalid();
        var body = new PhoneSyncProtobuf().text(1, call.identifier().toString())
                .text(2, call.availability() == AVAILABLE ? call.address() : "")
                .number(4, 1) // kCHCallTypeNormal, not the direction/status flags
                .number(5, call.status()).number(6, call.availability())
                .number(7, call.read() ? 1 : 0).number(8, call.read() ? 0 : 1)
                .text(14, existing ? "Update" : "Insert");
        if (call.displayName() != null && call.availability() == AVAILABLE) body.text(27, call.displayName());
        byte[] fields = body.bytes();
        try {
            // CHRecentCallPb.chRecentCall constructs NSDate with initWithTimeIntervalSince1970:.
            return ByteBuffer.allocate(fields.length + 18).order(ByteOrder.LITTLE_ENDIAN).put(fields)
                    .put((byte) 0x19).putDouble(call.startedAtMs() / 1000.0)
                    .put((byte) 0x49).putDouble(call.durationSeconds()).array();
        } finally { Arrays.fill(fields, (byte) 0); }
    }

    static byte[] delete(UUID identifier) {
        if (identifier == null) throw invalid();
        return new PhoneSyncProtobuf().text(1, identifier.toString()).text(14, "Delete").bytes();
    }

    static byte[] dictionary(List<byte[]> calls) {
        if (calls == null || calls.isEmpty() || calls.size() > 100) throw invalid();
        var transactions = new PhoneSyncProtobuf();
        int length = 0;
        for (byte[] call : calls) {
            if (call == null || call.length == 0 || (length += call.length + 8) > MAX_BATCH_BYTES - 1024) throw invalid();
            transactions.data(1, call);
        }
        byte[] bytes = transactions.bytes();
        try { return AppleBinaryPropertyList.encode(Map.of("ProtobufTransactions", bytes, "Configuration", 2L)); }
        finally { Arrays.fill(bytes, (byte) 0); }
    }

    static String command(byte[] dictionary) {
        validate(dictionary);
        return COMMAND + java.util.Base64.getEncoder().encodeToString(dictionary);
    }

    static byte[] commandPayload(String command) {
        if (command == null || !command.startsWith(COMMAND)
                || command.length() > COMMAND.length() + (MAX_BATCH_BYTES + 2) / 3 * 4) throw invalid();
        byte[] bytes = java.util.Base64.getDecoder().decode(command.substring(COMMAND.length()));
        try { validate(bytes); return bytes; }
        catch (RuntimeException invalid) { Arrays.fill(bytes, (byte) 0); throw invalid; }
    }

    private static void validate(byte[] bytes) {
        if (bytes == null || bytes.length > MAX_BATCH_BYTES) throw invalid();
        Object decoded = AppleBinaryPropertyList.decode(bytes);
        Map<Integer, List<Object>> transactions = null;
        try {
            if (!(decoded instanceof Map<?, ?> dictionary)
                    || !dictionary.keySet().equals(java.util.Set.of("ProtobufTransactions", "Configuration"))
                    || !Long.valueOf(2).equals(dictionary.get("Configuration"))
                    || !(dictionary.get("ProtobufTransactions") instanceof byte[] payload)) throw invalid();
            transactions = PhoneSyncProtobuf.fields(payload);
            if (!transactions.keySet().equals(java.util.Set.of(1)) || transactions.get(1).size() > 100) throw invalid();
            for (Object call : transactions.get(1)) {
                if (!(call instanceof byte[] record)) throw invalid();
                var fields = PhoneSyncProtobuf.fields(record);
                try {
                    UUID.fromString(new String(PhoneSyncProtobuf.data(fields, 1), java.nio.charset.StandardCharsets.UTF_8));
                    String action = new String(PhoneSyncProtobuf.data(fields, 14), java.nio.charset.StandardCharsets.UTF_8);
                    if (!java.util.Set.of("Insert", "Update", "Delete").contains(action)) throw invalid();
                } finally { IdsMessageProtectionIdentity.wipeValues(fields); }
            }
        } finally { IdsMessageProtectionIdentity.wipeValues(decoded); IdsMessageProtectionIdentity.wipeValues(transactions); }
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid Android call-history sync record"); }
}
