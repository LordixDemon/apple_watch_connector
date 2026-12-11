package dev.applewatchandroid.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public final class NativeCallHistorySyncCodecTest {
    private static final UUID ID = new UUID(0, 1);

    @Test public void dateUsesUnixEpochAndDirectionIsSeparateFromCallType() {
        byte[] bytes = NativeCallHistorySyncCodec.upsert(new NativeCallHistorySyncCodec.Call(ID, "555-0100",
                1700000000000L, 20, NativeCallHistorySyncCodec.CONNECTED_OUTGOING, 0, true, "Fixture"), false);
        var fields = PhoneSyncProtobuf.fields(bytes);
        try {
            assertEquals(1, PhoneSyncProtobuf.number(fields, 4));
            assertEquals(2, PhoneSyncProtobuf.number(fields, 5));
            assertEquals("Insert", new String(PhoneSyncProtobuf.data(fields, 14), java.nio.charset.StandardCharsets.UTF_8));
            assertEquals(0x19, bytes[bytes.length - 18] & 255);
            assertEquals(1700000000.0, ByteBuffer.wrap(bytes, bytes.length - 17, 8).order(ByteOrder.LITTLE_ENDIAN).getDouble(), 0);
            assertEquals(0x49, bytes[bytes.length - 9] & 255);
            assertEquals(20.0, ByteBuffer.wrap(bytes, bytes.length - 8, 8).order(ByteOrder.LITTLE_ENDIAN).getDouble(), 0);
        } finally { IdsMessageProtectionIdentity.wipeValues(fields); }
    }

    @Test public void blockedNumbersAndNamesAreNotForwarded() {
        byte[] bytes = NativeCallHistorySyncCodec.upsert(new NativeCallHistorySyncCodec.Call(ID, "555-0100",
                1700000000000L, 0, NativeCallHistorySyncCodec.MISSED, NativeCallHistorySyncCodec.BLOCKED, false, "Fixture"), true);
        var fields = PhoneSyncProtobuf.fields(bytes);
        try {
            assertEquals(0, PhoneSyncProtobuf.data(fields, 2).length);
            assertFalse(fields.containsKey(27));
            assertEquals(1, PhoneSyncProtobuf.number(fields, 6));
            assertEquals(1, PhoneSyncProtobuf.number(fields, 8));
        } finally { IdsMessageProtectionIdentity.wipeValues(fields); }
    }

    @Test public void nativeDictionaryContainsProtobufTransactionsAndConfiguration() {
        byte[] record = NativeCallHistorySyncCodec.delete(ID);
        Object decoded = AppleBinaryPropertyList.decode(NativeCallHistorySyncCodec.dictionary(List.of(record)));
        try {
            var dictionary = (Map<?, ?>) decoded;
            assertEquals(java.util.Set.of("ProtobufTransactions", "Configuration"), dictionary.keySet());
            assertEquals(2L, dictionary.get("Configuration"));
            var transactions = PhoneSyncProtobuf.fields((byte[]) dictionary.get("ProtobufTransactions"));
            try { assertArrayEquals(record, PhoneSyncProtobuf.data(transactions, 1)); }
            finally { IdsMessageProtectionIdentity.wipeValues(transactions); }
        } finally { IdsMessageProtectionIdentity.wipeValues(decoded); }
        assertThrows(IllegalArgumentException.class, () -> NativeCallHistorySyncCodec.dictionary(List.of()));
        assertThrows(IllegalArgumentException.class, () -> NativeCallHistorySyncCodec.dictionary(List.of(new byte[65536])));
    }

    @Test public void operationalExportCannotRequestBulkHistoryDeletion() {
        byte[] deletion = NativeCallHistorySyncCodec.dictionary(List.of(NativeCallHistorySyncCodec.delete(ID)));
        String command = NativeCallHistorySyncCodec.command(deletion);
        assertTrue(OperationalCommandPolicy.isAllowed(command));
        assertArrayEquals(deletion, NativeCallHistorySyncCodec.commandPayload(command));
        byte[] bulkDelete = new PhoneSyncProtobuf().text(1, ID.toString()).text(14, "BatchDeleteAll").bytes();
        byte[] dictionary = NativeCallHistorySyncCodec.dictionary(List.of(bulkDelete));
        assertThrows(IllegalArgumentException.class, () -> NativeCallHistorySyncCodec.command(dictionary));
        assertFalse(OperationalCommandPolicy.isAllowed(command + "\nSTOP"));
    }
}
