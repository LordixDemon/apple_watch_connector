package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.UUID;
import org.junit.Test;

public class FindMyLocalDeviceTest {
    // Native field 1 fixed64 double Unix 1700000000.25, field 2 int32 behavior 1.
    private static final byte[] REQUEST = {9, 0, 0, 16, 64, (byte) 252, 84, (byte) 217, 65, 16, 1};

    // --- FindMyLocalDeviceCodec ---

    @Test
    public void nativeUnixTimestampFixtureAndBehaviorAreExact() {
        var request = FindMyLocalDeviceCodec.PlaySoundRequest.decode(1, REQUEST);
        assertEquals(1700000000.25, request.unixSeconds(), 0);
        assertEquals(Integer.valueOf(1), request.behaviorOverride());
        assertArrayEquals(REQUEST, request.encode());
        assertTrue(request.freshAt(1700000000250L));
        assertTrue(request.freshAt(1700000030249L));
        assertFalse(request.freshAt(1700000030250L));
        assertFalse(request.freshAt(1699999990000L));
        var defaultRequest = FindMyLocalDeviceCodec.PlaySoundRequest.decode(2, Arrays.copyOf(REQUEST, 9));
        assertNull(defaultRequest.behaviorOverride());
    }

    @Test
    public void didPlayFalseIsFalseAndEmptyIsNotSuccess() {
        assertFalse(FindMyLocalDeviceCodec.PlaySoundResponse.decode(new byte[]{8, 0}).didPlay());
        assertTrue(FindMyLocalDeviceCodec.PlaySoundResponse.decode(new byte[]{8, 1}).didPlay());
        for (byte[] malformed : new byte[][]{
            new byte[0], {8}, {8, 2}, {8, 1, 8, 0}, {10, 1, 0}, {8, 1, 18, 3, 0}, {0}, {8, (byte) 128}
        }) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> FindMyLocalDeviceCodec.PlaySoundResponse.decode(malformed));
        }
    }

    @Test
    public void malformedRequestsAreRejectedWithoutPartialDefaults() {
        for (byte[] malformed : new byte[][]{
            new byte[0],
            {10, 1, 0},
            Arrays.copyOf(REQUEST, 8),
            {9, 0, 0, 0, 0, 0, 0, 0, 0}, // zero timestamp
            {9, 0, 0, 0, 0, 0, 0, (byte) 248, 127}, // NaN
            {9, 0, 0, 0, 0, 0, 0, (byte) 240, 127}, // infinity
            {9, 0, 0, 16, 64, (byte) 252, 84, (byte) 217, 65, 16, 5},
            {9, 0, 0, 16, 64, (byte) 252, 84, (byte) 217, 65, 16, 1, 16, 0}
        }) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> FindMyLocalDeviceCodec.PlaySoundRequest.decode(1, malformed));
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> FindMyLocalDeviceCodec.PlaySoundRequest.decode(3, REQUEST));
        assertThrows(
                IllegalArgumentException.class,
                () -> FindMyLocalDeviceCodec.PlaySoundResponse.decode(new byte[513]));
    }

    @Test
    public void unknownFieldsAreSkippedOnlyWhenCompleteAndBounded() {
        assertTrue(FindMyLocalDeviceCodec.PlaySoundResponse.decode(
                new byte[]{8, 1, 26, 2, 0, 0, 37, 0, 0, 0, 0}).didPlay());
        byte[] tooMany = new byte[66];
        for (int i = 0; i < 66; i += 2) {
            tooMany[i] = 24;
            tooMany[i + 1] = 0;
        }
        assertThrows(
                IllegalArgumentException.class, () -> FindMyLocalDeviceCodec.PlaySoundResponse.decode(tooMany));
        assertThrows(
                IllegalArgumentException.class,
                () -> FindMyLocalDeviceCodec.PlaySoundResponse.decode(new byte[]{
                    8, 1, 24, (byte) 128, (byte) 128, (byte) 128, (byte) 128, (byte) 128,
                    (byte) 128, (byte) 128, (byte) 128, (byte) 128, 2
                }));
    }

    // --- FindMyLocalDeviceSession ---

    @Test
    public void repliesRequireExactUuidTypeDirectionAndAreConsumedOnce() {
        var session = new FindMyLocalDeviceSession();
        String id = UUID.randomUUID().toString();
        session.queued(1, false, id, 100);
        assertNull(session.receive(1, true, UUID.randomUUID().toString(), new byte[]{8, 1}, 101));
        assertNull(session.receive(2, true, id, new byte[]{8, 1}, 101));
        assertNull(session.receive(1, false, id, new byte[]{8, 1}, 101));
        assertThrows(
                IllegalArgumentException.class, () -> session.receive(1, true, id, new byte[0], 101));
        assertFalse(session.receive(1, true, id, new byte[]{8, 0}, 101).didPlay());
        assertNull(session.receive(1, true, id, new byte[]{8, 1}, 102));
    }

    @Test
    public void reconnectAndDeadlineCannotResurrectAReply() {
        var session = new FindMyLocalDeviceSession();
        String id = UUID.randomUUID().toString();
        session.queued(1, false, id, 100);
        session.reset();
        assertNull(session.receive(1, true, id, new byte[]{8, 1}, 101));
        session.queued(1, false, id, 100);
        assertNull(session.receive(1, true, id, new byte[]{8, 1}, 60100));
        session.queued(1, true, id, 60101);
        assertNull(session.receive(1, true, id, new byte[]{8, 1}, 60102));
    }

    @Test
    public void correlationWindowIsBoundedAndDoesNotExtendOnDuplicateSend() {
        var session = new FindMyLocalDeviceSession();
        String id = UUID.randomUUID().toString();
        session.queued(1, false, id, 100);
        session.queued(1, false, id, 59000);
        assertNull(session.receive(1, true, id, new byte[]{8, 1}, 60100));
        for (int i = 0; i < 8; i++) {
            session.queued(1, false, UUID.randomUUID().toString(), 61000);
        }
        assertThrows(
                IllegalStateException.class,
                () -> session.queued(1, false, UUID.randomUUID().toString(), 61001));
        session.queued(1, false, UUID.randomUUID().toString(), 121000);
    }
}
