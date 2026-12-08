package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public final class NativeHealthStartWorkoutCodecTest {

    @Test
    public void encodesMessageId8DefaultPriorityWorkoutPlanAndMirroredStart() throws Exception {
        UUID reqId = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
        UUID workoutId = UUID.fromString("6e65df0b-a6b3-44b6-9920-cad14e008ced");

        // Primary compact wakeup uses Field 4 (55-byte WorkoutPlan) with priority=1 matching iOS 26.2 HDNanoSyncManager
        byte[] planFrame = NativeHealthStartWorkoutCodec.encodeWorkoutPlanHeartRateRequest(reqId, workoutId);
        assertEquals(8, planFrame[0] & 0xff);
        assertEquals(0, planFrame[1] & 0xff);
        assertEquals(1, planFrame[2] & 0xff);
        assertTrue(planFrame.length < 120);
        try (var decoded = NativeHealthSyncCodec.decodePlaintext(planFrame, false)) {
            assertEquals(8, decoded.messageId);
            assertFalse(decoded.response);
            var reader = new NativeHealthSyncCodec.Reader(decoded.protobuf());
            String seenReq = null;
            byte[] seenPlan = null;
            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if (field == 1 && wire == 2) seenReq = new String(reader.bytes(), StandardCharsets.UTF_8);
                else if (field == 4 && wire == 2) seenPlan = reader.bytes();
                else reader.skip(tag);
            }
            assertEquals("AAAAAAAA-BBBB-4CCC-8DDD-EEEEEEEEEEEE", seenReq);
            assertNotNull(seenPlan);
            assertEquals(55, seenPlan.length);
            assertEquals(0x4a, seenPlan[0] & 0xff);
            assertEquals(0x24, seenPlan[1] & 0xff);
        }

        byte[] frame = NativeHealthStartWorkoutCodec.encodeMirroredStartHeartRateRequest(reqId, workoutId, 818457512.125);
        assertTrue(frame.length > 500);
        // Header: msgId=8 (little-endian), priority=1 (default)
        assertEquals(8, frame[0] & 0xff);
        assertEquals(0, frame[1] & 0xff);
        assertEquals(1, frame[2] & 0xff);

        try (var decoded = NativeHealthSyncCodec.decodePlaintext(frame, false)) {
            assertEquals(8, decoded.messageId);
            assertFalse(decoded.response);
            byte[] pb = decoded.protobuf();
            var reader = new NativeHealthSyncCodec.Reader(pb);
            String seenReq = null;
            String seenApp = null;
            byte[] seenMirrored = null;
            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if (field == 1 && wire == 2) seenReq = new String(reader.bytes(), StandardCharsets.UTF_8);
                else if (field == 2 && wire == 2) seenApp = new String(reader.bytes(), StandardCharsets.UTF_8);
                else if (field == 5 && wire == 2) seenMirrored = reader.bytes();
                else reader.skip(tag);
            }
            assertEquals("AAAAAAAA-BBBB-4CCC-8DDD-EEEEEEEEEEEE", seenReq);
            // Must NOT set field 2 (applicationIdentifier) so watchOS routes to WorkoutKitXPCService!
            assertNull(seenApp);
            assertNotNull(seenMirrored);
            String mirroredJson = new String(seenMirrored, StandardCharsets.UTF_8);
            assertTrue(mirroredJson.contains("\"contentType\":0"));
            assertTrue(mirroredJson.contains("\"startSource\":19"));
            assertTrue(mirroredJson.contains("\"contentData\":\""));
            int start = mirroredJson.indexOf("\"contentData\":\"") + 15;
            int end = mirroredJson.indexOf('"', start);
            byte[] persistenceBytes = Base64.getDecoder().decode(mirroredJson.substring(start, end));
            assertTrue(persistenceBytes.length > 1500);
            // Verify WOHealthBridgeProtoPersistence header: field 1 (version=1) & field 2 (type=2)
            assertEquals(0x08, persistenceBytes[0] & 0xff);
            assertEquals(0x01, persistenceBytes[1] & 0xff);
            assertEquals(0x10, persistenceBytes[2] & 0xff);
            assertEquals(0x02, persistenceBytes[3] & 0xff);
        }

        // Verify exact 55-byte WorkoutPlan binary layout matches Apple iOS 26.2 WorkoutKit
        byte[] plan = NativeHealthStartWorkoutCodec.encodeWorkoutPlanBinary(workoutId);
        assertEquals(55, plan.length);
        assertEquals(0x4a, plan[0] & 0xff);
        assertEquals(0x24, plan[1] & 0xff);
    }

    @Test
    public void decodesSuccessAndErrorStartWorkoutAppResponses() {
        byte[] successPb = new byte[] {
                0x0a, 0x04, 'A', 'B', 'C', 'D',
                0x10, 0x01
        };
        var ok = NativeHealthStartWorkoutCodec.decodeResponse(successPb);
        assertEquals("ABCD", ok.requestIdentifier());
        assertTrue(ok.success());
        assertNull(ok.errorCode());

        byte[] errPb = new byte[] {
                0x0a, 0x04, 'W', 'X', 'Y', 'Z',
                0x10, 0x00,
                0x1a, 0x0b, 0x0a, 0x07, 'H', 'K', 'E', 'r', 'r', 'o', 'r', 0x10, 0x05
        };
        var err = NativeHealthStartWorkoutCodec.decodeResponse(errPb);
        assertEquals("WXYZ", err.requestIdentifier());
        assertFalse(err.success());
        assertEquals("HKError", err.errorDomain());
        assertEquals(Long.valueOf(5L), err.errorCode());
    }

    @Test
    public void rollingHealthAllocatorExceeds256RequestsWithoutExhaustingSession() {
        var alloc = new IdsApplicationMessageAllocator(new SecureRandom());
        long prev = -1L;
        for (int i = 0; i < 400; i++) {
            UUID msg = UUID.randomUUID();
            var meta = alloc.nextRollingHealthRequest(msg);
            assertTrue(msg.toString().equalsIgnoreCase(meta.messageUuid));
            assertTrue(meta.sequence > prev);
            prev = meta.sequence;
        }
    }

    @Test
    public void inboundJournalEvictProcessedFreesSlotsWithoutTouchingPeers() throws Exception {
        var tmp = Files.createTempDirectory("health-inbox-evict");
        UUID pair = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        var journal = new HealthInboundJournal(tmp, pair);

        UUID msg1 = UUID.randomUUID();
        UUID msg2 = UUID.randomUUID();
        byte[] sed1 = new byte[16]; sed1[0] = 1;
        byte[] sed2 = new byte[16]; sed2[0] = 2;
        byte[] enc1 = AppleBinaryPropertyList.encode(java.util.Map.of("ekd", new byte[]{2, 0, 1, 0}, "sed", sed1));
        byte[] enc2 = AppleBinaryPropertyList.encode(java.util.Map.of("ekd", new byte[]{2, 0, 1, 0}, "sed", sed2));
        try (var e1 = new HealthDataEventCodec.Event(pair, epoch, msg1, null, 2, 5, null, enc1);
             var e2 = new HealthDataEventCodec.Event(pair, epoch, msg2, null, 2, 5, null, enc2)) {
            assertEquals(HealthInboundJournal.Outcome.STAGED_ENCRYPTED, journal.stage(e1, epoch));
            assertEquals(HealthInboundJournal.Outcome.STAGED_ENCRYPTED, journal.stage(e2, epoch));
        }

        assertTrue(journal.evictProcessed(msg1));
        assertFalse(journal.evictProcessed(msg1));

        int[] seen = {0};
        assertEquals(1, journal.replay(ev -> {
            seen[0]++;
            assertEquals(msg2, ev.messageId);
        }));
        assertEquals(1, seen[0]);
    }
}
