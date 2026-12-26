package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import android.content.Context;
import android.os.Handler;
import android.util.Base64;
import dev.applewatchandroid.bridge.spi.IdsLinkKind;
import dev.applewatchandroid.bridge.spi.PairingStrategyId;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import org.junit.Test;
import org.mockito.MockedStatic;

/**
 * Pure JVM unit tests for Legacy S3 null/blank peer IDS identity guards and Health readiness
 * gating in {@link OperationalHealthController}.
 */
public final class OperationalHealthControllerLegacyS3Test {
    private static final String CB_UUID = "00112233-4455-6677-8899-aabbccddeeff";
    private static final String NR_UUID = "10213243-5465-7687-98a9-bacbdcedfe0f";
    private static final String LOCAL_IDS = "20314253-6475-8697-a8b9-cadbecfd0e1f";
    private static final String PEER_IDS = "11111111-2222-4333-8444-555555555555";
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");

    @Test
    public void healthContextThrowsIllegalStateInsteadOfNpeWhenIdsIdentitiesAreMissing() throws Exception {
        Path tempDir = Files.createTempDirectory("health-s3-ctx-");
        List<PairingSessionRecord> records = new ArrayList<>();
        OperationalHealthController controller = null;
        try {
            PairingSessionRecord nullPeer = createLegacyS3ActivatedRecord(records, LOCAL_IDS, null);
            PairingSessionRecord blankPeer = createLegacyS3ActivatedRecordWithExactPeerIds(records, LOCAL_IDS, "   ");
            PairingSessionRecord nullLocal = createLegacyS3ActivatedRecord(records, null, PEER_IDS);
            PairingSessionRecord populated = createLegacyS3ActivatedRecord(records, LOCAL_IDS, PEER_IDS);
            String pairId = OperationalSessionPolicy.pairingId(nullPeer);

            OperationalSessionAccess host = mockHost(tempDir, pairId, EPOCH, mock(BridgeIdentityStore.class),
                    mock(Handler.class), new ArrayList<>());
            controller = new OperationalHealthController(host);

            OperationalHealthController active = controller;
            IllegalStateException e1 = assertThrows(IllegalStateException.class, () -> active.healthContext(nullPeer));
            assertEquals("Health endpoint IDS identity unavailable", e1.getMessage());
            IllegalStateException e2 = assertThrows(IllegalStateException.class, () -> active.healthContext(blankPeer));
            assertEquals("Health endpoint IDS identity unavailable", e2.getMessage());
            IllegalStateException e3 = assertThrows(IllegalStateException.class, () -> active.healthContext(nullLocal));
            assertEquals("Health endpoint IDS identity unavailable", e3.getMessage());

            OperationalHealthController.HealthContext ctx = active.healthContext(populated);
            assertNotNull(ctx);
            assertEquals(UUID.fromString(pairId), ctx.pair());
            assertEquals(UUID.fromString(LOCAL_IDS), ctx.local());
            assertEquals(UUID.fromString(PEER_IDS), ctx.peer());
            assertEquals("22U95", ctx.peerBuild());
        } finally {
            if (controller != null) controller.close();
            records.forEach(PairingSessionRecord::destroy);
            deleteRecursive(tempDir);
        }
    }

    @Test
    public void savedHealthPeerKeyAndHandleHealthPeerIdentityFailClosedWithoutNpeWhenPeerIdIsNull() throws Exception {
        Path tempDir = Files.createTempDirectory("health-s3-peer-");
        List<PairingSessionRecord> records = new ArrayList<>();
        List<String> logs = new ArrayList<>();
        OperationalHealthController controller = null;
        byte[] peerFrame = null;
        byte[] watchClassA = null;
        try (IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(new SecureRandom());
             MockedStatic<Base64> base64 = mockStatic(Base64.class)) {
            base64.when(() -> Base64.decode(anyString(), anyInt()))
                    .thenAnswer(inv -> java.util.Base64.getDecoder().decode((String) inv.getArgument(0)));
            base64.when(() -> Base64.encodeToString(any(byte[].class), anyInt()))
                    .thenAnswer(inv -> java.util.Base64.getEncoder().encodeToString((byte[]) inv.getArgument(0)));

            PairingSessionRecord template = createLegacyS3ActivatedRecord(records, LOCAL_IDS, null);
            String pairId = OperationalSessionPolicy.pairingId(template);
            BridgeIdentityStore identities = mock(BridgeIdentityStore.class);
            when(identities.readRecord()).thenAnswer(inv -> createLegacyS3ActivatedRecord(records, LOCAL_IDS, null));

            Handler handler = mock(Handler.class);
            OperationalSessionAccess host = mockHost(tempDir, pairId, EPOCH, identities, handler, logs);
            controller = new OperationalHealthController(host);

            // savedHealthPeerKey() returns null cleanly instead of throwing NullPointerException.
            assertNull(controller.savedHealthPeerKey());

            // Also verify null localIdsDeviceUuid returns null cleanly without NPE.
            when(identities.readRecord()).thenAnswer(inv -> createLegacyS3ActivatedRecord(records, null, PEER_IDS));
            assertNull(controller.savedHealthPeerKey());

            // handleHealthPeerIdentity() catches IllegalStateException cleanly when peerIdsDeviceId is null,
            // destroys the read record in finally, does not persist a peer key, and does not arm live HR.
            List<PairingSessionRecord> readByHandler = new ArrayList<>();
            when(identities.readRecord()).thenAnswer(inv -> {
                PairingSessionRecord r = createLegacyS3ActivatedRecord(records, LOCAL_IDS, null);
                readByHandler.add(r);
                return r;
            });
            watchClassA = watchId.publicClassA();
            try (var identity = new HealthPeerIdentityCodec.Identity(
                    UUID.fromString(pairId), EPOCH, UUID.fromString(LOCAL_IDS), UUID.fromString(PEER_IDS), watchClassA)) {
                peerFrame = HealthPeerIdentityCodec.encode(identity);
            }
            String encodedPeer = java.util.Base64.getEncoder().encodeToString(peerFrame);
            controller.handleHealthPeerIdentity(encodedPeer);

            assertEquals(1, readByHandler.size());
            assertThrows("Read record must be destroyed in finally", IllegalStateException.class,
                    () -> readByHandler.get(0).state());
            assertTrue("Expected rejection log", logs.stream().anyMatch(l -> l.contains("HEALTH PEER rejected")));
            assertFalse("Live HR must stay unavailable after rejected peer identity", controller.startLiveHeartRate());
            verify(handler, never()).postDelayed(any(Runnable.class), anyLong());
        } finally {
            if (controller != null) controller.close();
            records.forEach(PairingSessionRecord::destroy);
            if (peerFrame != null) Arrays.fill(peerFrame, (byte) 0);
            if (watchClassA != null) Arrays.fill(watchClassA, (byte) 0);
            deleteRecursive(tempDir);
        }
    }

    @Test
    public void startLiveHeartRateRequiresMatchingHealthPeerAndRegistryEpochs() throws Exception {
        Path tempDir = Files.createTempDirectory("health-s3-livehr-");
        List<PairingSessionRecord> records = new ArrayList<>();
        List<String> logs = new ArrayList<>();
        OperationalHealthController controller = null;
        byte[] peerFrame = null;
        byte[] regFrame = null;
        byte[] watchClassA = null;
        try (IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(new SecureRandom());
             MockedStatic<Base64> base64 = mockStatic(Base64.class)) {
            base64.when(() -> Base64.decode(anyString(), anyInt()))
                    .thenAnswer(inv -> java.util.Base64.getDecoder().decode((String) inv.getArgument(0)));
            base64.when(() -> Base64.encodeToString(any(byte[].class), anyInt()))
                    .thenAnswer(inv -> java.util.Base64.getEncoder().encodeToString((byte[]) inv.getArgument(0)));

            PairingSessionRecord template = createLegacyS3ActivatedRecord(records, LOCAL_IDS, PEER_IDS);
            String pairId = OperationalSessionPolicy.pairingId(template);
            BridgeIdentityStore identities = mock(BridgeIdentityStore.class);
            when(identities.readRecord()).thenAnswer(inv -> createLegacyS3ActivatedRecord(records, LOCAL_IDS, PEER_IDS));

            Handler handler = mock(Handler.class);
            OperationalSessionAccess host = mockHost(tempDir, pairId, EPOCH, identities, handler, logs);
            controller = new OperationalHealthController(host);

            // Neither health peer nor registry observation present -> returns false, no 3s timer scheduled.
            assertFalse(controller.startLiveHeartRate());
            verify(handler, never()).postDelayed(any(Runnable.class), anyLong());

            // Peer identity saved without registry observation -> still returns false, no 3s timer scheduled.
            watchClassA = watchId.publicClassA();
            try (var identity = new HealthPeerIdentityCodec.Identity(
                    UUID.fromString(pairId), EPOCH, UUID.fromString(LOCAL_IDS), UUID.fromString(PEER_IDS), watchClassA)) {
                peerFrame = HealthPeerIdentityCodec.encode(identity);
            }
            controller.handleHealthPeerIdentity(java.util.Base64.getEncoder().encodeToString(peerFrame));
            assertFalse(controller.startLiveHeartRate());
            verify(handler, never()).postDelayed(any(Runnable.class), anyLong());

            // Registry observation saved for the same epoch -> now Health is ready and startLiveHeartRate() returns true.
            var obs = new HealthRegistryObservationCodec.Observation(
                    UUID.fromString(pairId), EPOCH, UUID.fromString(LOCAL_IDS), UUID.fromString(PEER_IDS),
                    "Watch6,18", "22U95", null);
            regFrame = HealthRegistryObservationCodec.encode(obs);
            controller.handleHealthRegistryObservation(java.util.Base64.getEncoder().encodeToString(regFrame));
            assertTrue(controller.startLiveHeartRate());
            assertTrue(controller.stopLiveHeartRate());
        } finally {
            if (controller != null) controller.close();
            records.forEach(PairingSessionRecord::destroy);
            if (peerFrame != null) Arrays.fill(peerFrame, (byte) 0);
            if (regFrame != null) Arrays.fill(regFrame, (byte) 0);
            if (watchClassA != null) Arrays.fill(watchClassA, (byte) 0);
            deleteRecursive(tempDir);
        }
    }

    private static OperationalSessionAccess mockHost(
            Path filesDir,
            String pairId,
            UUID epoch,
            BridgeIdentityStore identities,
            Handler handler,
            List<String> logs) {
        Context context = mock(Context.class);
        when(context.getFilesDir()).thenReturn(filesDir.toFile());
        BufferedWriter writer = new BufferedWriter(new StringWriter());
        Executor immediate = Runnable::run;
        return new OperationalSessionAccess() {
            @Override public Context context() { return context; }
            @Override public Handler handler() { return handler; }
            @Override public Executor commands() { return immediate; }
            @Override public boolean stopping() { return false; }
            @Override public boolean connected() { return true; }
            @Override public UUID epoch() { return epoch; }
            @Override public String pairing() { return pairId; }
            @Override public BufferedWriter input() { return writer; }
            @Override public BridgeIdentityStore identities() { return identities; }
            @Override public void log(String line) { logs.add(line); }
        };
    }

    private static PairingSessionRecord createLegacyS3ActivatedRecord(
            List<PairingSessionRecord> track,
            String localIds,
            String peerIds) {
        byte[] generation = sequence(1, 16);
        byte[] bond = BluetoothBondSecretRecord.encode(
                0, sequence(1, 6), 1, sequence(11, 6), 0, sequence(21, 6),
                sequence(31, 16), sequence(51, 16), sequence(71, 16), 16);
        try {
            PairingSessionRecord base = PairingSessionRecord.createLegacyBonded(
                    generation,
                    PairingStrategyId.DIRECT_IPSEC_S3,
                    IdsLinkKind.DIRECT_IPSEC_OOBK,
                    bond,
                    true,
                    0,
                    new byte[8],
                    "Apple Watch",
                    "22U95",
                    "Watch6,18",
                    CB_UUID,
                    NR_UUID,
                    localIds,
                    null);
            track.add(base);
            PairingSessionRecord activated = base.withLegacyProgress(
                    PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED,
                    IdsLinkKind.DIRECT_IPSEC_OOBK,
                    "Watch6,18",
                    "22U95",
                    peerIds,
                    null);
            track.add(activated);
            return activated;
        } finally {
            Arrays.fill(generation, (byte) 0);
            Arrays.fill(bond, (byte) 0);
        }
    }

    private static PairingSessionRecord createLegacyS3ActivatedRecordWithExactPeerIds(
            List<PairingSessionRecord> track,
            String localIds,
            String exactPeerIds) {
        byte[] generation = sequence(1, 16);
        byte[] bond = BluetoothBondSecretRecord.encode(
                0, sequence(1, 6), 1, sequence(11, 6), 0, sequence(21, 6),
                sequence(31, 16), sequence(51, 16), sequence(71, 16), 16);
        try {
            PairingSessionRecord record = new PairingSessionRecord(
                    generation,
                    PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED,
                    2,
                    false,
                    true,
                    true,
                    false,
                    NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                    bond,
                    null, null, null,
                    null, null, null, null,
                    null, null, null, null,
                    0, 0, false,
                    "Apple Watch",
                    "22U95",
                    exactPeerIds,
                    "Watch6,18",
                    null,
                    CB_UUID,
                    NR_UUID,
                    localIds,
                    null,
                    PairingStrategyId.DIRECT_IPSEC_S3,
                    IdsLinkKind.DIRECT_IPSEC_OOBK,
                    true,
                    0,
                    new byte[8],
                    null,
                    false);
            record.observedSetupEvidence = true;
            record.validate();
            track.add(record);
            return record;
        } finally {
            Arrays.fill(generation, (byte) 0);
            Arrays.fill(bond, (byte) 0);
        }
    }

    private static byte[] sequence(int first, int length) {
        byte[] out = new byte[length];
        for (int i = 0; i < length; i++) {
            out[i] = (byte) (first + i);
        }
        return out;
    }

    private static void deleteRecursive(Path root) throws IOException {
        if (root == null || !Files.exists(root)) return;
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.deleteIfExists(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
