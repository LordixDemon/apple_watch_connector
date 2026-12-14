package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;

public final class TelephonyCallHistoryAndContactsTest {
    private static final UUID ID = new UUID(0, 1);
    private static final byte[] VCARD =
            "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Fixture\r\nEND:VCARD\r\n".getBytes(StandardCharsets.UTF_8);

    // --- TelephonyRelayCodec ---

    @Test
    public void testIncomingCallAlertEncodeDecode() {
        TelephonyRelayCodec.IncomingCallAlert alert =
                new TelephonyRelayCodec.IncomingCallAlert("call-99", "John Doe", "+1234567890", false);

        byte[] encoded = alert.encode();
        assertNotNull(encoded);
        assertTrue(encoded.length > 0);

        TelephonyRelayCodec.IncomingCallAlert decoded = TelephonyRelayCodec.IncomingCallAlert.decode(encoded);

        assertEquals("call-99", decoded.callId);
        assertEquals("John Doe", decoded.callerName);
        assertEquals("+1234567890", decoded.callerNumber);
        assertEquals(false, decoded.isVideo);
    }

    @Test
    public void testCallActionEncodeDecode() {
        TelephonyRelayCodec.CallAction action =
                new TelephonyRelayCodec.CallAction("call-99", TelephonyRelayCodec.ACTION_ANSWER);

        byte[] encoded = action.encode();
        TelephonyRelayCodec.CallAction decoded = TelephonyRelayCodec.CallAction.decode(encoded);

        assertEquals("call-99", decoded.callId);
        assertEquals(TelephonyRelayCodec.ACTION_ANSWER, decoded.action);
    }

    // --- NativeCallHistorySyncCodec ---

    @Test
    public void dateUsesUnixEpochAndDirectionIsSeparateFromCallType() {
        byte[] bytes = NativeCallHistorySyncCodec.upsert(
                new NativeCallHistorySyncCodec.Call(
                        ID, "555-0100", 1700000000000L, 20, NativeCallHistorySyncCodec.CONNECTED_OUTGOING, 0, true,
                        "Fixture"),
                false);
        var fields = PhoneSyncProtobuf.fields(bytes);
        try {
            assertEquals(1, PhoneSyncProtobuf.number(fields, 4));
            assertEquals(2, PhoneSyncProtobuf.number(fields, 5));
            assertEquals("Insert", new String(PhoneSyncProtobuf.data(fields, 14), StandardCharsets.UTF_8));
            assertEquals(0x19, bytes[bytes.length - 18] & 255);
            assertEquals(
                    1700000000.0,
                    ByteBuffer.wrap(bytes, bytes.length - 17, 8).order(ByteOrder.LITTLE_ENDIAN).getDouble(),
                    0);
            assertEquals(0x49, bytes[bytes.length - 9] & 255);
            assertEquals(
                    20.0,
                    ByteBuffer.wrap(bytes, bytes.length - 8, 8).order(ByteOrder.LITTLE_ENDIAN).getDouble(),
                    0);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(fields);
        }
    }

    @Test
    public void blockedNumbersAndNamesAreNotForwarded() {
        byte[] bytes = NativeCallHistorySyncCodec.upsert(
                new NativeCallHistorySyncCodec.Call(
                        ID, "555-0100", 1700000000000L, 0, NativeCallHistorySyncCodec.MISSED,
                        NativeCallHistorySyncCodec.BLOCKED, false, "Fixture"),
                true);
        var fields = PhoneSyncProtobuf.fields(bytes);
        try {
            assertEquals(0, PhoneSyncProtobuf.data(fields, 2).length);
            assertFalse(fields.containsKey(27));
            assertEquals(1, PhoneSyncProtobuf.number(fields, 6));
            assertEquals(1, PhoneSyncProtobuf.number(fields, 8));
        } finally {
            IdsMessageProtectionIdentity.wipeValues(fields);
        }
    }

    @Test
    public void nativeDictionaryContainsProtobufTransactionsAndConfiguration() {
        byte[] record = NativeCallHistorySyncCodec.delete(ID);
        Object decoded = AppleBinaryPropertyList.decode(NativeCallHistorySyncCodec.dictionary(List.of(record)));
        try {
            var dictionary = (Map<?, ?>) decoded;
            assertEquals(Set.of("ProtobufTransactions", "Configuration"), dictionary.keySet());
            assertEquals(2L, dictionary.get("Configuration"));
            var transactions = PhoneSyncProtobuf.fields((byte[]) dictionary.get("ProtobufTransactions"));
            try {
                assertArrayEquals(record, PhoneSyncProtobuf.data(transactions, 1));
            } finally {
                IdsMessageProtectionIdentity.wipeValues(transactions);
            }
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
        assertThrows(IllegalArgumentException.class, () -> NativeCallHistorySyncCodec.dictionary(List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> NativeCallHistorySyncCodec.dictionary(List.of(new byte[65536])));
    }

    @Test
    public void operationalExportCannotRequestBulkHistoryDeletion() {
        byte[] deletion = NativeCallHistorySyncCodec.dictionary(List.of(NativeCallHistorySyncCodec.delete(ID)));
        String command = NativeCallHistorySyncCodec.command(deletion);
        assertTrue(OperationalCommandPolicy.isAllowed(command));
        assertArrayEquals(deletion, NativeCallHistorySyncCodec.commandPayload(command));
        byte[] bulkDelete = new PhoneSyncProtobuf().text(1, ID.toString()).text(14, "BatchDeleteAll").bytes();
        byte[] dictionary = NativeCallHistorySyncCodec.dictionary(List.of(bulkDelete));
        assertThrows(IllegalArgumentException.class, () -> NativeCallHistorySyncCodec.command(dictionary));
        assertFalse(OperationalCommandPolicy.isAllowed(command + "\nSTOP"));
    }

    // --- NativeAddressBookSyncCodec ---

    @Test
    public void deltaStartUsesPriorityByteAbsoluteExpiryAndNeverResetsContacts() {
        byte[] header = ClockFaceSyncHeaderCodec.header(ID, ID, 1, 1793740000000L, Map.of(ID, 1L));
        String session = "P2026-11-03T21:30:00.000";
        byte[] request = NativeAddressBookSyncCodec.start(header, session);
        try (var frame = ClockFaceSyncFrame.parse(request)) {
            assertEquals(102, frame.messageId);
            assertEquals(session, frame.sessionText());
            assertFalse(frame.resetSync);
            assertNull(frame.metadata);
        }
        var fields = PhoneSyncProtobuf.fields(Arrays.copyOfRange(request, 3, request.length));
        try {
            assertEquals(0, PhoneSyncProtobuf.number(fields, 2));
        } finally {
            IdsMessageProtectionIdentity.wipeValues(fields);
        }
        double deadline = ByteBuffer.wrap(request, request.length - 8, 8)
                .order(ByteOrder.LITTLE_ENDIAN)
                .getDouble();
        assertEquals(ClockFaceSyncHeaderCodec.decode(header).timestamp() + 1800, deadline, 0);
        byte[] reset = request.clone();
        // Locate field 2 immediately after the length-delimited SYMessageHeader.
        int resetValue = 3 + 1 + (header.length < 128 ? 1 : 2) + header.length + 1;
        reset[resetValue] = 1;
        assertThrows(IllegalArgumentException.class, () -> NativeAddressBookSyncCodec.validateRequest(reset));
    }

    @Test
    public void matchesWatchContactWrapperFieldLayout() {
        // Independent fixture from 21S71 ABSPBContactWrapper/ABSPBSyncObject writeTo: tags.
        byte[] wrapper = ByteBuffer.allocate(2 + VCARD.length + 2 + 36 + 9)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put((byte) 0x1a)
                .put((byte) VCARD.length)
                .put(VCARD)
                .put((byte) 0x22)
                .put((byte) 36)
                .put(ID.toString().getBytes(StandardCharsets.US_ASCII))
                .put((byte) 0x31)
                .putDouble(700000000)
                .array();
        byte[] expected = ByteBuffer.allocate(2 + wrapper.length + 2)
                .put((byte) 0x0a)
                .put((byte) wrapper.length)
                .put(wrapper)
                .put((byte) 0x28)
                .put((byte) 7)
                .array();
        byte[] before = VCARD.clone();
        assertArrayEquals(expected, NativeAddressBookSyncCodec.contact(ID, VCARD, 7, 700000000));
        assertArrayEquals(before, VCARD);
    }

    @Test
    public void identifierSurvivesDisplayNameAndPhoneNumberChanges() {
        assertEquals(
                new UUID(0x419c4ccc7d07326dL, 0xb2490b3b167f9cffL),
                NativeAddressBookSyncCodec.contactIdentifier("test-lookup"));
        assertNotEquals(
                NativeAddressBookSyncCodec.contactIdentifier("test-lookup"),
                NativeAddressBookSyncCodec.contactIdentifier("another-lookup"));
    }

    @Test
    public void addUpdateAndDeleteUseSameGuidWithNativeOperationValues() {
        for (boolean existing : new boolean[]{false, true}) {
            byte[] change = NativeAddressBookSyncCodec.upsert(ID, VCARD, 1, 1793740000000L, existing);
            var fields = PhoneSyncProtobuf.fields(change);
            try {
                assertEquals(existing ? 1 : 0, PhoneSyncProtobuf.number(fields, 1));
                assertEquals(ID.toString(), new String(PhoneSyncProtobuf.data(fields, 2), StandardCharsets.UTF_8));
                assertEquals(1793740000000L, PhoneSyncProtobuf.number(fields, 3));
            } finally {
                IdsMessageProtectionIdentity.wipeValues(fields);
            }
        }
        var deletion = PhoneSyncProtobuf.fields(NativeAddressBookSyncCodec.delete(ID, 2));
        try {
            assertEquals(2, PhoneSyncProtobuf.number(deletion, 1));
            byte[] expected = ByteBuffer.allocate(40)
                    .put(new byte[]{0x12, 38, 0x0a, 36})
                    .put(ID.toString().getBytes(StandardCharsets.US_ASCII))
                    .array();
            assertArrayEquals(expected, PhoneSyncProtobuf.data(deletion, 4));
        } finally {
            IdsMessageProtectionIdentity.wipeValues(deletion);
        }
    }

    @Test
    public void operationalBatchesRejectResetAndMismatchedContactIdentifiers() {
        byte[] header = ClockFaceSyncHeaderCodec.header(ID, ID, 1, 1793740000000L, Map.of(ID, 1L));
        String session = "P2026-11-03T21:30:00.000";
        byte[] change = NativeAddressBookSyncCodec.upsert(ID, VCARD, 1, 1793740000000L, false);
        byte[] batch = NativeAddressBookSyncCodec.batch(header, session, 3, List.of(change));
        try (var frame = ClockFaceSyncFrame.parse(batch)) {
            assertEquals(103, frame.messageId);
            assertEquals(3, frame.batchIndex);
            assertEquals(1, frame.changes.size());
            assertArrayEquals(change, frame.changes.get(0));
        }
        assertTrue(OperationalCommandPolicy.isAllowed(NativeAddressBookSyncCodec.command(batch)));
        assertFalse(OperationalCommandPolicy.isAllowed(NativeAddressBookSyncCodec.command(batch) + "\nSTOP"));
        byte[] record = NativeAddressBookSyncCodec.contact(new UUID(0, 2), VCARD, 1, 1);
        byte[] mismatch =
                new PhoneSyncProtobuf().number(1, 0).text(2, ID.toString()).number(3, 1).data(4, record).bytes();
        assertThrows(
                IllegalArgumentException.class,
                () -> NativeAddressBookSyncCodec.batch(header, session, 0, List.of(mismatch)));
        assertThrows(
                IllegalArgumentException.class,
                () -> NativeAddressBookSyncCodec.batch(header, session, 0, Collections.nCopies(9, change)));
    }

    @Test
    public void invalidRecordsFailWithoutIncludingContactData() {
        var invalid = assertThrows(
                IllegalArgumentException.class, () -> NativeAddressBookSyncCodec.contact(ID, VCARD, 0, Double.NaN));
        assertEquals("Invalid Android contact sync record", invalid.getMessage());
        assertThrows(
                IllegalArgumentException.class,
                () -> NativeAddressBookSyncCodec.contact(
                        ID, new byte[NativeAddressBookSyncCodec.MAX_VCARD_BYTES + 1], 0, 1));
        assertThrows(
                IllegalArgumentException.class, () -> NativeAddressBookSyncCodec.contact(ID, VCARD, -1, 1));
        assertThrows(IllegalArgumentException.class, () -> NativeAddressBookSyncCodec.contactIdentifier(""));
    }

    @Test
    public void injectJpegPhotoFoldsLinesForVCard30And21AndFailsOpenWhenInvalidOrOversized() {
        byte[] jpeg = new byte[120];
        jpeg[0] = (byte) 0xFF;
        jpeg[1] = (byte) 0xD8;
        jpeg[2] = (byte) 0xFF;
        for (int i = 3; i < jpeg.length - 2; i++) jpeg[i] = (byte) (i * 31);
        jpeg[jpeg.length - 2] = (byte) 0xFF;
        jpeg[jpeg.length - 1] = (byte) 0xD9;

        // vCard 3.0 -> PHOTO;ENCODING=b;TYPE=JPEG:, RFC-folded <= 75 chars, before END:VCARD
        byte[] v3 = NativeAddressBookSyncCodec.injectJpegPhoto(VCARD, jpeg);
        String v3Text = new String(v3, StandardCharsets.UTF_8);
        assertTrue(v3Text.contains("PHOTO;ENCODING=b;TYPE=JPEG:"));
        assertTrue(v3Text.indexOf("PHOTO;ENCODING=b;TYPE=JPEG:") < v3Text.lastIndexOf("END:VCARD"));
        assertTrue(v3Text.endsWith("END:VCARD\r\n"));
        for (String line : v3Text.split("\r\n")) {
            assertTrue("Folded vCard 3.0 line exceeded 75 chars: " + line.length(), line.length() <= 75);
        }
        // Round-trips cleanly into an upsert change & batch within 96 KB cap
        byte[] change = NativeAddressBookSyncCodec.upsert(ID, v3, 1, 1793740000000L, false);
        byte[] header = ClockFaceSyncHeaderCodec.header(ID, ID, 1, 1793740000000L, Map.of(ID, 1L));
        NativeAddressBookSyncCodec.validateRequest(
                NativeAddressBookSyncCodec.batch(header, "P2026-11-03T21:30:00.000", 0, List.of(change)));

        // vCard 2.1 -> PHOTO;ENCODING=BASE64;JPEG:
        byte[] vcard21 = "BEGIN:VCARD\nVERSION:2.1\nFN:Fixture 21\nEND:VCARD\n".getBytes(StandardCharsets.UTF_8);
        byte[] v21 = NativeAddressBookSyncCodec.injectJpegPhoto(vcard21, jpeg);
        String v21Text = new String(v21, StandardCharsets.UTF_8);
        assertTrue(v21Text.contains("PHOTO;ENCODING=BASE64;JPEG:"));
        assertTrue(v21Text.indexOf("PHOTO;ENCODING=BASE64;JPEG:") < v21Text.lastIndexOf("END:VCARD"));
        for (String line : v21Text.split("\n")) {
            assertTrue("Folded vCard 2.1 line exceeded 75 chars: " + line.length(), line.length() <= 75);
        }

        // Already containing PHOTO -> fails open (unchanged)
        assertArrayEquals(v3, NativeAddressBookSyncCodec.injectJpegPhoto(v3, jpeg));

        // Null / empty / non-JPEG SOI / oversized JPEG (>16 KB) -> fails open (original vCard returned)
        assertArrayEquals(VCARD, NativeAddressBookSyncCodec.injectJpegPhoto(VCARD, null));
        assertArrayEquals(VCARD, NativeAddressBookSyncCodec.injectJpegPhoto(VCARD, new byte[0]));
        assertArrayEquals(VCARD, NativeAddressBookSyncCodec.injectJpegPhoto(VCARD, new byte[]{(byte) 0x89, 'P', 'N', 'G'}));
        byte[] hugeJpeg = new byte[NativeAddressBookSyncCodec.MAX_PHOTO_JPEG_BYTES + 1];
        hugeJpeg[0] = (byte) 0xFF;
        hugeJpeg[1] = (byte) 0xD8;
        assertArrayEquals(VCARD, NativeAddressBookSyncCodec.injectJpegPhoto(VCARD, hugeJpeg));

        // Total vCard + photo exceeding 64 KB -> fails open (original vCard returned)
        byte[] bigVcard = ("BEGIN:VCARD\r\nVERSION:3.0\r\nNOTE:" + "A".repeat(60_000) + "\r\nEND:VCARD\r\n")
                .getBytes(StandardCharsets.UTF_8);
        byte[] mediumJpeg = new byte[8 * 1024];
        mediumJpeg[0] = (byte) 0xFF;
        mediumJpeg[1] = (byte) 0xD8;
        assertArrayEquals(bigVcard, NativeAddressBookSyncCodec.injectJpegPhoto(bigVcard, mediumJpeg));
    }
}
