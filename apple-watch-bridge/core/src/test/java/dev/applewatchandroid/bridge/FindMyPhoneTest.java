package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import org.junit.Test;

public class FindMyPhoneTest {
    private static class Memory implements FindMyPhoneClaims.Backend {
        byte[] bytes = new byte[0];
        boolean fail;
        int writes;

        @Override
        public byte[] read() {
            return bytes.clone();
        }

        @Override
        public void write(byte[] frame) throws IOException {
            if (fail) {
                throw new IOException("disk unavailable");
            }
            bytes = frame.clone();
            writes++;
        }
    }

    private final UUID epoch = UUID.randomUUID();
    private final String ipcId = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
    private final String sessionId = UUID.randomUUID().toString();
    private final long wall = 1791250000000L;
    private final String pair = UUID.randomUUID().toString();

    private byte[] payload(double seconds) {
        return new FindMyLocalDeviceCodec.PlaySoundRequest(seconds, null).encode();
    }

    private FindMyPhoneIpcCodec.Request claimRequest(double timestamp, int behavior) {
        return new FindMyPhoneIpcCodec.Request(
                UUID.randomUUID(),
                UUID.randomUUID().toString(),
                1,
                new FindMyLocalDeviceCodec.PlaySoundRequest(timestamp, behavior),
                10001);
    }

    // --- PhoneFindObservation ---

    @Test
    public void noneAndFailedStartCannotBecomeAnActiveSignal() {
        assertThrows(IllegalArgumentException.class, () -> new PhoneFindObservation(true, 4, false, true, 100, null));
        assertThrows(IllegalArgumentException.class, () -> new PhoneFindObservation(true, 0, false, false, 100, null));
        assertThrows(
                IllegalArgumentException.class, () -> new PhoneFindObservation(true, 0, false, true, 100, "stopped"));
        assertThrows(IllegalArgumentException.class, () -> new PhoneFindObservation(false, 5, false, false, 100, null));
        assertThrows(IllegalArgumentException.class, () -> new PhoneFindObservation(false, 0, false, false, 0, null));
        assertFalse(new PhoneFindObservation(false, 4, false, true, 100, null).active());
    }

    @Test
    public void actualStopPreservesSourceAndOriginalStartResult() {
        var start = new PhoneFindObservation(true, 1, true, true, 100, null);
        var stop = start.stopped(200, "Companion stop action");
        assertFalse(stop.active());
        assertTrue(stop.didPlay());
        assertTrue(stop.localProbe());
        assertEquals(1, stop.behavior());
        assertEquals(200, stop.observedAt());
        assertEquals("Companion stop action", stop.stopReason());
    }

    @Test
    public void phoneAndWatchObservationsStaySeparateAndBadSubscriberIsIsolated() {
        var dispatcher = BridgeIpcDispatcher.getInstance();
        int[] updates = {0};
        BridgeIpcDispatcher.OnPhoneFindStateListener bad = () -> {
            throw new IllegalStateException();
        };
        BridgeIpcDispatcher.OnPhoneFindStateListener good = () -> updates[0]++;
        dispatcher.addPhoneFindListener(bad);
        dispatcher.addPhoneFindListener(good);
        try {
            var start = new PhoneFindObservation(true, 0, false, true, 100, null);
            dispatcher.observePhoneFind(start);
            assertEquals(start, dispatcher.phoneFindObservation());
            assertEquals(1, updates[0]);
            dispatcher.updateConnectionState(false, "Watch");
            assertEquals(start, dispatcher.phoneFindObservation()); // Android owner publishes its actual stop separately.
            dispatcher.observePhoneFind(start.stopped(200, "transport disconnected"));
            assertFalse(dispatcher.phoneFindObservation().active());
            assertEquals(2, updates[0]);
            dispatcher.observePhoneFind(null);
            assertNull(dispatcher.phoneFindObservation());
            assertEquals(3, updates[0]);
        } finally {
            dispatcher.removePhoneFindListener(bad);
            dispatcher.removePhoneFindListener(good);
            dispatcher.observePhoneFind(null);
        }
    }

    // --- FindMyPhoneIpcCodec ---

    @Test
    public void preservesNativeBodyDirectionAndOriginalIdentifier() {
        for (Integer behavior : new Integer[]{null, 0, 1, 2, 3, 4}) {
            var request = new FindMyPhoneIpcCodec.Request(
                    epoch, ipcId, 1, new FindMyLocalDeviceCodec.PlaySoundRequest(1791250000.125, behavior), 10001);
            byte[] frame = FindMyPhoneIpcCodec.encode(request);
            assertEquals(75, frame.length);
            assertEquals(request, FindMyPhoneIpcCodec.decodeRequest(frame));
            assertEquals(behavior == null ? 0 : behavior.intValue(), request.behavior());
            assertThrows(IllegalArgumentException.class, () -> FindMyPhoneIpcCodec.decodeResult(frame));
        }
        var flash = new FindMyPhoneIpcCodec.Request(
                epoch, ipcId, 2, new FindMyLocalDeviceCodec.PlaySoundRequest(1791250000, null), 10001);
        assertEquals(1, FindMyPhoneIpcCodec.decodeRequest(FindMyPhoneIpcCodec.encode(flash)).behavior());
        for (boolean played : new boolean[]{false, true}) {
            var result = new FindMyPhoneIpcCodec.Result(epoch, ipcId, 2, played);
            byte[] frame = FindMyPhoneIpcCodec.encode(result);
            assertEquals(59, frame.length);
            assertEquals(result, FindMyPhoneIpcCodec.decodeResult(frame));
            assertThrows(IllegalArgumentException.class, () -> FindMyPhoneIpcCodec.decodeRequest(frame));
        }
    }

    @Test
    public void rejectsTruncationOverflowNoncanonicalIdAndIllegalBoolean() {
        var request = new FindMyPhoneIpcCodec.Request(
                epoch, ipcId, 1, new FindMyLocalDeviceCodec.PlaySoundRequest(1791250000, null), 10001);
        byte[] frame = FindMyPhoneIpcCodec.encode(request);
        for (int n = 0; n < frame.length; n++) {
            byte[] shortFrame = Arrays.copyOf(frame, n);
            assertThrows(IllegalArgumentException.class, () -> FindMyPhoneIpcCodec.decodeRequest(shortFrame));
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> FindMyPhoneIpcCodec.decodeRequest(Arrays.copyOf(frame, 76)));
        assertThrows(IllegalArgumentException.class, () -> FindMyPhoneIpcCodec.decodeRequest(new byte[81]));
        frame[22] = (byte) 0xff;
        assertThrows(IllegalArgumentException.class, () -> FindMyPhoneIpcCodec.decodeRequest(frame));
        byte[] result = FindMyPhoneIpcCodec.encode(new FindMyPhoneIpcCodec.Result(epoch, ipcId, 1, true));
        result[58] = 2;
        assertThrows(IllegalArgumentException.class, () -> FindMyPhoneIpcCodec.decodeResult(result));
        assertThrows(
                IllegalArgumentException.class, () -> new FindMyPhoneIpcCodec.Result(epoch, "1-2-3-4-5", 1, true));
        assertThrows(
                IllegalArgumentException.class,
                () -> new FindMyPhoneIpcCodec.Request(
                        epoch, ipcId, 2, new FindMyLocalDeviceCodec.PlaySoundRequest(1791250000, 0), 10001));
    }

    // --- FindMyPhoneSession ---

    @Test
    public void onlyFreshNativeRequestsCanStartAnEffect() {
        var session = new FindMyPhoneSession();
        assertNull(session.receive(1, false, sessionId, payload(wall / 1000.0), wall, 100));
        session.reset(epoch);
        assertNull(session.receive(1, true, sessionId, payload(wall / 1000.0), wall, 100));
        assertNull(session.receive(3, false, sessionId, payload(wall / 1000.0), wall, 100));
        assertNull(session.receive(1, false, sessionId, payload(wall / 1000.0 - 30), wall, 100));
        assertNull(session.receive(1, false, sessionId, payload(wall / 1000.0 + 6), wall, 100));
        var incoming = session.receive(1, false, sessionId, payload(wall / 1000.0), wall, 100);
        assertNotNull(incoming.request());
        assertEquals(10100, incoming.request().deadline());
        assertNull(session.receive(1, false, sessionId, payload(wall / 1000.0), wall, 101).request());
        assertThrows(
                IllegalArgumentException.class,
                () -> session.receive(1, false, sessionId, payload(wall / 1000.0 + 1), wall, 102));
        assertThrows(
                IllegalArgumentException.class,
                () -> session.receive(2, false, sessionId, payload(wall / 1000.0), wall, 102));
    }

    @Test
    public void resultRequiresCurrentEpochTypeDeadlineAndIsConsumedOnce() {
        var session = new FindMyPhoneSession();
        session.reset(epoch);
        var request = session.receive(1, false, sessionId, payload(wall / 1000.0), wall, 100).request();
        assertNull(session.complete(new FindMyPhoneIpcCodec.Result(UUID.randomUUID(), sessionId, 1, true), 101));
        assertNull(session.complete(new FindMyPhoneIpcCodec.Result(epoch, sessionId, 2, true), 101));
        assertNull(session.complete(new FindMyPhoneIpcCodec.Result(epoch, UUID.randomUUID().toString(), 1, true), 101));
        var result = new FindMyPhoneIpcCodec.Result(epoch, sessionId, 1, false);
        assertEquals(request, session.complete(result, 101));
        assertNull(session.complete(result, 102));
        var duplicate =
                session.receive(1, false, sessionId.toUpperCase(Locale.ROOT), payload(wall / 1000.0), wall, 103);
        assertNull(duplicate.request());
        assertEquals(result, duplicate.cached());
        session.reset(epoch);
        session.receive(1, false, sessionId, payload(wall / 1000.0), wall, 100);
        assertNull(session.complete(result, 10100));
        session.reset(UUID.randomUUID());
        assertFalse(session.current(epoch));
        assertNull(session.complete(result, 10101));
    }

    @Test
    public void boundsLedgerAndExpiresWithoutExtendingDuplicateDeadline() {
        var session = new FindMyPhoneSession();
        session.reset(epoch);
        session.receive(1, false, sessionId, payload(wall / 1000.0), wall, 100);
        session.receive(1, false, sessionId, payload(wall / 1000.0), wall, 9999);
        assertNull(session.complete(new FindMyPhoneIpcCodec.Result(epoch, sessionId, 1, true), 10100));
        for (int i = 1; i < 64; i++) {
            session.receive(1, false, UUID.randomUUID().toString(), payload(wall / 1000.0), wall, 100);
        }
        assertNull(session.receive(1, false, UUID.randomUUID().toString(), payload(wall / 1000.0), wall, 101));
        assertNotNull(session.receive(
                1, false, UUID.randomUUID().toString(), payload(wall / 1000.0), wall, 60100).request());
    }

    // --- FindMyPhoneClaims ---

    @Test
    public void durablePendingSurvivesCrashAndNewIdsIdentifiersWithoutReplay() throws Exception {
        var disk = new Memory();
        var claims = new FindMyPhoneClaims(disk);
        var first = claims.claim(pair, claimRequest(1791250000, 0), 1791250000000L);
        assertTrue(first.fresh());
        assertEquals(1, disk.writes);
        var restarted = new FindMyPhoneClaims(disk);
        var duplicate = restarted.claim(pair, claimRequest(1791250000, 0), 1791250000010L);
        assertFalse(duplicate.fresh());
        assertNull(duplicate.previousResult());
        assertEquals(1, disk.writes);
        assertTrue(restarted.claim(UUID.randomUUID().toString(), claimRequest(1791250000, 0), 1791250000010L).fresh());
        assertTrue(restarted.claim(pair, claimRequest(1791250000, 1), 1791250000010L).fresh());
    }

    @Test
    public void completedResultPersistsWithoutRepeatingEffect() throws Exception {
        for (boolean played : new boolean[]{false, true}) {
            var disk = new Memory();
            var claims = new FindMyPhoneClaims(disk);
            var claim = claims.claim(pair, claimRequest(1791250000, 0), 1791250000000L);
            claims.complete(claim, played);
            assertThrows(IOException.class, () -> claims.complete(claim, !played));
            var duplicate = new FindMyPhoneClaims(disk).claim(pair, claimRequest(1791250000, 0), 1791250000010L);
            assertFalse(duplicate.fresh());
            assertEquals(Boolean.valueOf(played), duplicate.previousResult());
            assertEquals(2, disk.writes);
        }
    }

    @Test
    public void failedCommitBeforeEffectAndAfterEffectRemainConservative() throws Exception {
        var disk = new Memory();
        var claims = new FindMyPhoneClaims(disk);
        disk.fail = true;
        assertThrows(IOException.class, () -> claims.claim(pair, claimRequest(1791250000, 0), 1791250000000L));
        assertEquals(0, disk.bytes.length);
        disk.fail = false;
        var claim = claims.claim(pair, claimRequest(1791250000, 0), 1791250000000L);
        disk.fail = true;
        assertThrows(IOException.class, () -> claims.complete(claim, true));
        assertNull(new FindMyPhoneClaims(disk)
                .claim(pair, claimRequest(1791250000, 0), 1791250000010L)
                .previousResult());
    }

    @Test
    public void boundedClaimWindowExpiresAndCorruptDataNeverBecomesFresh() throws Exception {
        var disk = new Memory();
        var claims = new FindMyPhoneClaims(disk);
        for (int i = 0; i < 64; i++) {
            assertTrue(claims.claim(pair, claimRequest(1791250000 + i, 0), 1791250000000L).fresh());
        }
        assertEquals(FindMyPhoneClaims.MAX_FRAME, disk.bytes.length);
        assertThrows(IOException.class, () -> claims.claim(pair, claimRequest(1791250064, 0), 1791250000001L));
        assertTrue(claims.claim(pair, claimRequest(1791250064, 0), 1791250060000L).fresh());
        byte[] valid = disk.bytes.clone();
        for (int n = 1; n < valid.length; n++) {
            disk.bytes = Arrays.copyOf(valid, n);
            assertThrows(IOException.class, () -> new FindMyPhoneClaims(disk));
        }
        disk.bytes = valid.clone();
        disk.bytes[disk.bytes.length - 1] = 3;
        assertThrows(IOException.class, () -> new FindMyPhoneClaims(disk));
        disk.bytes = new byte[FindMyPhoneClaims.MAX_FRAME + 1];
        assertThrows(IOException.class, () -> new FindMyPhoneClaims(disk));
    }
}
