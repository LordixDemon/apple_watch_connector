package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.Test;

public final class NativeAddressBookSyncCodecTest {
    private static final UUID ID = new UUID(0, 1);
    private static final byte[] VCARD = ("BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Fixture\r\nEND:VCARD\r\n").getBytes(StandardCharsets.UTF_8);

    @Test public void deltaStartUsesPriorityByteAbsoluteExpiryAndNeverResetsContacts() {
        byte[] header = ClockFaceSyncHeaderCodec.header(ID, ID, 1, 1793740000000L, java.util.Map.of(ID, 1L));
        String session = "P2026-11-03T21:30:00.000";
        byte[] request = NativeAddressBookSyncCodec.start(header, session);
        try (var frame = ClockFaceSyncFrame.parse(request)) {
            assertEquals(102, frame.messageId);
            assertEquals(session, frame.sessionText());
            assertFalse(frame.resetSync);
            assertNull(frame.metadata);
        }
        var fields = PhoneSyncProtobuf.fields(java.util.Arrays.copyOfRange(request, 3, request.length));
        try { assertEquals(0, PhoneSyncProtobuf.number(fields, 2)); }
        finally { IdsMessageProtectionIdentity.wipeValues(fields); }
        double deadline = java.nio.ByteBuffer.wrap(request, request.length - 8, 8)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).getDouble();
        assertEquals(ClockFaceSyncHeaderCodec.decode(header).timestamp() + 1800, deadline, 0);
        byte[] reset = request.clone();
        // Locate field 2 immediately after the length-delimited SYMessageHeader.
        int resetValue = 3 + 1 + (header.length < 128 ? 1 : 2) + header.length + 1;
        reset[resetValue] = 1;
        assertThrows(IllegalArgumentException.class, () -> NativeAddressBookSyncCodec.validateRequest(reset));
    }

    @Test public void matchesWatchContactWrapperFieldLayout() {
        // Independent fixture from 21S71 ABSPBContactWrapper/ABSPBSyncObject writeTo: tags.
        byte[] wrapper = java.nio.ByteBuffer.allocate(2 + VCARD.length + 2 + 36 + 9)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .put((byte) 0x1a).put((byte) VCARD.length).put(VCARD)
                .put((byte) 0x22).put((byte) 36).put(ID.toString().getBytes(StandardCharsets.US_ASCII))
                .put((byte) 0x31).putDouble(700000000).array();
        byte[] expected = java.nio.ByteBuffer.allocate(2 + wrapper.length + 2)
                .put((byte) 0x0a).put((byte) wrapper.length).put(wrapper)
                .put((byte) 0x28).put((byte) 7).array();
        byte[] before = VCARD.clone();
        assertArrayEquals(expected, NativeAddressBookSyncCodec.contact(ID, VCARD, 7, 700000000));
        assertArrayEquals(before, VCARD);
    }

    @Test public void identifierSurvivesDisplayNameAndPhoneNumberChanges() {
        assertEquals(new UUID(0x419c4ccc7d07326dL, 0xb2490b3b167f9cffL),
                NativeAddressBookSyncCodec.contactIdentifier("test-lookup"));
        assertNotEquals(NativeAddressBookSyncCodec.contactIdentifier("test-lookup"),
                NativeAddressBookSyncCodec.contactIdentifier("another-lookup"));
    }

    @Test public void addUpdateAndDeleteUseSameGuidWithNativeOperationValues() {
        for (boolean existing : new boolean[]{false, true}) {
            byte[] change = NativeAddressBookSyncCodec.upsert(ID, VCARD, 1, 1793740000000L, existing);
            var fields = PhoneSyncProtobuf.fields(change);
            try {
                assertEquals(existing ? 1 : 0, PhoneSyncProtobuf.number(fields, 1));
                assertEquals(ID.toString(), new String(PhoneSyncProtobuf.data(fields, 2), StandardCharsets.UTF_8));
                assertEquals(1793740000000L, PhoneSyncProtobuf.number(fields, 3));
            } finally { IdsMessageProtectionIdentity.wipeValues(fields); }
        }
        var deletion = PhoneSyncProtobuf.fields(NativeAddressBookSyncCodec.delete(ID, 2));
        try {
            assertEquals(2, PhoneSyncProtobuf.number(deletion, 1));
            byte[] expected = java.nio.ByteBuffer.allocate(40).put(new byte[]{0x12, 38, 0x0a, 36})
                    .put(ID.toString().getBytes(StandardCharsets.US_ASCII)).array();
            assertArrayEquals(expected, PhoneSyncProtobuf.data(deletion, 4));
        } finally { IdsMessageProtectionIdentity.wipeValues(deletion); }
    }

    @Test public void operationalBatchesRejectResetAndMismatchedContactIdentifiers() {
        byte[] header = ClockFaceSyncHeaderCodec.header(ID, ID, 1, 1793740000000L, java.util.Map.of(ID, 1L));
        String session = "P2026-11-03T21:30:00.000";
        byte[] change = NativeAddressBookSyncCodec.upsert(ID, VCARD, 1, 1793740000000L, false);
        byte[] batch = NativeAddressBookSyncCodec.batch(header, session, 3, java.util.List.of(change));
        try (var frame = ClockFaceSyncFrame.parse(batch)) {
            assertEquals(103, frame.messageId); assertEquals(3, frame.batchIndex);
            assertEquals(1, frame.changes.size()); assertArrayEquals(change, frame.changes.get(0));
        }
        assertTrue(OperationalCommandPolicy.isAllowed(NativeAddressBookSyncCodec.command(batch)));
        assertFalse(OperationalCommandPolicy.isAllowed(NativeAddressBookSyncCodec.command(batch) + "\nSTOP"));
        byte[] record = NativeAddressBookSyncCodec.contact(new UUID(0, 2), VCARD, 1, 1);
        byte[] mismatch = new PhoneSyncProtobuf().number(1, 0).text(2, ID.toString()).number(3, 1).data(4, record).bytes();
        assertThrows(IllegalArgumentException.class,
                () -> NativeAddressBookSyncCodec.batch(header, session, 0, java.util.List.of(mismatch)));
        assertThrows(IllegalArgumentException.class,
                () -> NativeAddressBookSyncCodec.batch(header, session, 0, java.util.Collections.nCopies(9, change)));
    }

    @Test public void invalidRecordsFailWithoutIncludingContactData() {
        var invalid = assertThrows(IllegalArgumentException.class,
                () -> NativeAddressBookSyncCodec.contact(ID, VCARD, 0, Double.NaN));
        assertEquals("Invalid Android contact sync record", invalid.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> NativeAddressBookSyncCodec.contact(ID, new byte[NativeAddressBookSyncCodec.MAX_VCARD_BYTES + 1], 0, 1));
        assertThrows(IllegalArgumentException.class,
                () -> NativeAddressBookSyncCodec.contact(ID, VCARD, -1, 1));
        assertThrows(IllegalArgumentException.class, () -> NativeAddressBookSyncCodec.contactIdentifier(""));
    }
}
