package dev.applewatchandroid.bridge;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Verifies process-wide {@link ProtocolHost} session controls, {@link RootPhoneDisplayWake}
 * gesture gating, {@link NativeFacePackageAccess} validation, and {@link RootWorldClockSource}
 * root path isolation.
 */
public final class ProtocolHostControlsAndWakeTest {

    @Before
    public void setUp() {
        ProtocolHost.resetSessionControls();
    }

    @After
    public void tearDown() {
        ProtocolHost.resetSessionControls();
    }

    @Test
    public void resetSessionControlsClearsAllFlagsAndQueues() {
        ProtocolHost.COMPANION_DISCOVERY.set(true);
        ProtocolHost.EXPERIMENTAL_LEGACY_PAIRING.set(true);
        ProtocolHost.COMPANION_WATCH_SELECTIONS.offer("AA:BB:CC:DD:EE:FF");
        ProtocolHost.PENDING_STALE_FLOW_SEEDS.offer(
                new ProtocolHost.PendingStaleFlowSeed(OrdinaryIkeAuth.DataClass.CLASS_C, 1, 2, 3L, 4L, 5L));
        ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        ProtocolHost.FIND_MY_PHONE_RESULTS.offer(
                new FindMyPhoneIpcCodec.Result(UUID.randomUUID(), UUID.randomUUID().toString(), 2, true));
        ProtocolHost.requestForceActivationConfirmed();
        ProtocolHost.requestPublishPairedSync();
        ProtocolHost.PENDING_CLOSE_IKE_SESSION.set(true);
        ProtocolHost.PENDING_IDS_KEY_PROBE.set(true);
        ProtocolHost.PENDING_IDS_CONTROL_OPEN.set(true);
        ProtocolHost.requestSyncProgress(0.5, 1);
        ProtocolHost.requestRedriveActivation();
        ProtocolHost.requestForceSetupObserved();
        ProtocolHost.requestRetryActivation();

        ProtocolHost.resetSessionControls();

        assertFalse(ProtocolHost.COMPANION_DISCOVERY.get());
        assertFalse(ProtocolHost.EXPERIMENTAL_LEGACY_PAIRING.get());
        assertTrue(ProtocolHost.COMPANION_WATCH_SELECTIONS.isEmpty());
        assertTrue(ProtocolHost.PENDING_STALE_FLOW_SEEDS.isEmpty());
        assertTrue(ProtocolHost.FIND_MY_PHONE_RESULTS.isEmpty());
        assertFalse(ProtocolHost.PENDING_FORCE_ACTIVATION_CONFIRMED.get());
        assertFalse(ProtocolHost.PENDING_PUBLISH_PAIRED_SYNC.get());
        assertFalse(ProtocolHost.PENDING_CLOSE_IKE_SESSION.get());
        assertFalse(ProtocolHost.PENDING_IDS_KEY_PROBE.get());
        assertFalse(ProtocolHost.PENDING_IDS_CONTROL_OPEN.get());
        assertNull(ProtocolHost.PENDING_NATIVE_SNAPSHOT_DISCOVERY.get());
        assertTrue(ProtocolHost.PENDING_SYNC_PROGRESS.isEmpty());
        assertFalse(ProtocolHost.PENDING_REDRIVE_ACTIVATION.get());
        assertFalse(ProtocolHost.PENDING_FORCE_SETUP_OBSERVED.get());
        assertFalse(ProtocolHost.PENDING_RETRY_ACTIVATION.get());
    }

    @Test
    public void healthCommandHandlerDispatchesAllCommandsAndClearsOnReset() {
        int[] counts = new int[5];
        ProtocolHost.setHealthCommandHandler(new ProtocolHost.HealthCommandHandler() {
            @Override public void pullHealth() { counts[0]++; }
            @Override public void backfillHealthHistory() { counts[1]++; }
            @Override public void startLiveHeartRate() { counts[2]++; }
            @Override public void stopLiveHeartRate() { counts[3]++; }
            @Override public void triggerHeartRateMeasurement() { counts[4]++; }
        });

        ProtocolHost.triggerHealthPull();
        ProtocolHost.triggerHealthHistoryBackfill();
        ProtocolHost.triggerStartLiveHeartRate();
        ProtocolHost.triggerStopLiveHeartRate();
        ProtocolHost.triggerHeartRateMeasurement();

        assertArrayEquals(new int[]{1, 1, 1, 1, 1}, counts);

        ProtocolHost.resetSessionControls();

        ProtocolHost.triggerHealthPull();
        ProtocolHost.triggerHealthHistoryBackfill();
        ProtocolHost.triggerStartLiveHeartRate();
        ProtocolHost.triggerStopLiveHeartRate();
        ProtocolHost.triggerHeartRateMeasurement();

        assertArrayEquals(new int[]{1, 1, 1, 1, 1}, counts);

        int[] legacyPull = new int[1];
        ProtocolHost.setHealthPullHandler(() -> legacyPull[0]++);
        ProtocolHost.triggerHealthPull();
        assertEquals(1, legacyPull[0]);
        ProtocolHost.resetSessionControls();
        ProtocolHost.triggerHealthPull();
        assertEquals(1, legacyPull[0]);
    }

    private BridgeCommandCodec.Request acceptedWake(long lifetime) {
        var epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        long now = BridgeClock.elapsedRealtime();
        var request = new BridgeCommandCodec.Request(
                UUID.randomUUID(), epoch, now + lifetime, WatchUnlockSession.WAKE_COMMAND);
        assertTrue(ProtocolHost.OPERATIONAL_REQUESTS.accept(request, lifetime < 0 ? now - 100 : now, () -> true));
        return request;
    }

    @Test
    public void wakeIsConsumedOnceAndNeverClaimsAnUnlock() {
        var request = acceptedWake(1400);
        var actions = new AtomicInteger();
        RootPhoneDisplayWake.execute(request, actions::incrementAndGet);
        RootPhoneDisplayWake.execute(request, actions::incrementAndGet);
        assertEquals(1, actions.get());
        assertFalse(ProtocolHost.OPERATIONAL_REQUESTS.canSend(request, BridgeClock.elapsedRealtime()));
    }

    @Test
    public void reconnectInvalidatesQueuedWake() {
        var request = acceptedWake(1400);
        ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var actions = new AtomicInteger();
        RootPhoneDisplayWake.execute(request, actions::incrementAndGet);
        assertEquals(0, actions.get());
    }

    @Test
    public void expiredGestureCannotWakePhone() {
        var request = acceptedWake(-1);
        var actions = new AtomicInteger();
        RootPhoneDisplayWake.execute(request, actions::incrementAndGet);
        assertEquals(0, actions.get());
    }

    @Test
    public void ordinaryLongCommandDeadlineCannotAuthorizeWake() {
        var request = acceptedWake(5000);
        var actions = new AtomicInteger();
        RootPhoneDisplayWake.execute(request, actions::incrementAndGet);
        assertEquals(0, actions.get());
    }

    @Test
    public void validatesPairBeforeCallingPlatform() throws Exception {
        AtomicBoolean called = new AtomicBoolean();
        NativeFacePackageAccess.installPlatformPreparer((files, pair) -> called.set(true));
        try {
            assertThrows(IllegalArgumentException.class,
                    () -> NativeFacePackageAccess.prepare(Path.of("."), "../other"));
            assertFalse(called.get());
            NativeFacePackageAccess.prepare(Path.of("."), "4a8c08cd-7bdb-5718-b9f6-316651d517b5");
            assertTrue(called.get());
        } finally {
            NativeFacePackageAccess.installPlatformPreparer((files, pair) -> { });
        }
    }

    @Test
    public void platformFailureIsReportedToExportTransaction() {
        NativeFacePackageAccess.installPlatformPreparer((files, pair) -> {
            throw new IOException("label failure");
        });
        try {
            assertThrows(IOException.class, () -> NativeFacePackageAccess.prepare(
                    Path.of("."), "4a8c08cd-7bdb-5718-b9f6-316651d517b5"));
        } finally {
            NativeFacePackageAccess.installPlatformPreparer((files, pair) -> { });
        }
    }

    @Test
    public void sourcePathIsFixedToTheBridgeUsersClockPreferences() {
        assertEquals(
                Path.of("/data/user_de/0/com.android.deskclock/shared_prefs/com.android.deskclock_preferences.xml"),
                RootWorldClockSource.source(Path.of("/data/data/dev.applewatchandroid.bridge/files")));
        assertEquals(
                Path.of("/data/user_de/10/com.android.deskclock/shared_prefs/com.android.deskclock_preferences.xml"),
                RootWorldClockSource.source(Path.of("/data/user/10/dev.applewatchandroid.bridge/files")));
        assertEquals(
                Path.of("/data_mirror/data_de/null/10/com.android.deskclock/shared_prefs/com.android.deskclock_preferences.xml"),
                RootWorldClockSource.mirroredSource(Path.of("/data/user/10/dev.applewatchandroid.bridge/files")));
        assertThrows(
                IllegalArgumentException.class,
                () -> RootWorldClockSource.source(Path.of("/data/user/10/another.app/files")));
        assertThrows(
                IllegalArgumentException.class,
                () -> RootWorldClockSource.mirroredSource(Path.of("/data/user/10/another.app/files")));
        assertEquals(
                Path.of("/data/user_de/0/com.google.android.deskclock/shared_prefs/com.google.android.deskclock_preferences.xml"),
                RootWorldClockSource.source(
                        Path.of("/data/data/dev.applewatchandroid.bridge/files"),
                        RootWorldClockSource.GOOGLE_PACKAGE));
        assertThrows(
                IllegalArgumentException.class,
                () -> RootWorldClockSource.source(
                        Path.of("/data/data/dev.applewatchandroid.bridge/files"),
                        "com.example.untrusted"));
        assertTrue(RootAndroidAlarmControl.isTrustedApkClasspath(
                "/system/priv-app/AppleWatchBridge/AppleWatchBridge.apk"));
        assertTrue(RootAndroidAlarmControl.isTrustedApkClasspath(
                "/data/app/~~abc==/dev.applewatchandroid.bridge-xyz==/base.apk"));
        assertFalse(RootAndroidAlarmControl.isTrustedApkClasspath(
                "/system/priv-app/../local/tmp/evil.apk"));
        assertFalse(RootAndroidAlarmControl.isTrustedApkClasspath("/data/local/tmp/evil.apk"));
    }

    @Test
    public void hiddenAppDirectoryReadsTheSameUsersMirroredPreferences() throws Exception {
        Path directory = Files.createTempDirectory("clock-isolated-source");
        Path hidden = directory.resolve("hidden-clock.xml");
        Path mirrored = directory.resolve("mirrored-clock.xml");
        byte[] expected = "<map><int name=\"number_of_cities\" value=\"1\"/></map>"
                .getBytes(StandardCharsets.UTF_8);
        try {
            Files.write(mirrored, expected);
            assertArrayEquals(expected, RootWorldClockSource.read(hidden, mirrored));
            Files.write(hidden, new byte[]{1, 2});
            assertArrayEquals(new byte[]{1, 2}, RootWorldClockSource.read(hidden, mirrored));
            Files.delete(hidden);
            Files.write(mirrored, new byte[WorldClockSourceIpc.MAX_XML + 1]);
            assertThrows(IOException.class, () -> RootWorldClockSource.read(hidden, mirrored));
        } finally {
            Files.deleteIfExists(hidden);
            Files.deleteIfExists(mirrored);
            Files.deleteIfExists(directory);
        }
    }

    @Test
    public void legacyNssGuardAllowsOnlyAboutAndRejectsRebootOnIdsBtLink() {
        var aboutMsg = new ProtocolHost.OutboundAppMessage(
                NanoSystemSettingsDiagnostics.TOPIC,
                NanoSystemSettingsDiagnostics.ABOUT_REQUEST,
                new byte[0]);
        var rebootMsg = new ProtocolHost.OutboundAppMessage(
                NativeWatchReboot.TOPIC,
                NativeWatchReboot.TYPE,
                new byte[0]);
        var logsMsg = new ProtocolHost.OutboundAppMessage(
                NanoSystemSettingsDiagnostics.TOPIC,
                NanoSystemSettingsDiagnostics.LOGS_REQUEST,
                new byte[0]);
        var dataMsg = new ProtocolHost.OutboundAppMessage(
                NanoSystemSettingsDiagnostics.TOPIC,
                NanoSystemSettingsDiagnostics.ABOUT_REQUEST,
                new byte[0],
                true,
                null);

        assertTrue(HalHciTransportAdapter.isSupportedLegacyNssRequest(aboutMsg));
        assertFalse("Reboot (type 19) must never misroute as About on legacy IDSBTLink",
                HalHciTransportAdapter.isSupportedLegacyNssRequest(rebootMsg));
        assertFalse(HalHciTransportAdapter.isSupportedLegacyNssRequest(logsMsg));
        assertFalse(HalHciTransportAdapter.isSupportedLegacyNssRequest(dataMsg));
        assertFalse(HalHciTransportAdapter.isSupportedLegacyNssRequest(null));
    }

    @Test
    public void desktopCommandAllowlistAcceptsRebootAndSysdiagnoseCommands() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new java.util.concurrent.LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(8);

        UUID rebootId = UUID.randomUUID();
        UUID listId = UUID.randomUUID();
        UUID collectId = UUID.randomUUID();
        assertTrue(HalCommandReader.handleDesktopCommand(
                "DESKTOP_COMMAND_V1:" + epoch + ":" + rebootId + ":" + NativeWatchReboot.COMMAND, queue));
        assertTrue(HalCommandReader.handleDesktopCommand(
                "DESKTOP_COMMAND_V1:" + epoch + ":" + listId + ":" + SysdiagnoseArchiveInventory.COMMAND, queue));
        assertTrue(HalCommandReader.handleDesktopCommand(
                "DESKTOP_COMMAND_V1:" + epoch + ":" + collectId + ":" + SysdiagnoseCollection.COMMAND, queue));

        assertEquals(3, queue.size());
        ProtocolHost.OutboundAppMessage first = queue.poll();
        assertEquals(NativeWatchReboot.TOPIC, first.topic);
        assertEquals(NativeWatchReboot.TYPE, first.protobufType);
        ProtocolHost.OutboundAppMessage second = queue.poll();
        assertEquals(SysdiagnoseArchiveInventory.TOPIC, second.topic);
        assertEquals(SysdiagnoseArchiveInventory.LIST_REQUEST, second.protobufType);
        ProtocolHost.OutboundAppMessage third = queue.poll();
        assertEquals(SysdiagnoseArchiveInventory.TOPIC, third.topic);
        assertEquals(SysdiagnoseCollection.START, third.protobufType);

        // Unknown / destructive commands remain rejected
        assertTrue(HalCommandReader.handleDesktopCommand(
                "DESKTOP_COMMAND_V1:" + epoch + ":" + UUID.randomUUID() + ":ERASE_WATCH", queue));
        assertTrue(queue.isEmpty());
    }

    @Test
    public void desktopFaceCommandsUse60SecondDeadlineWhileOtherCommandsUse20Seconds() throws Exception {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new java.util.concurrent.LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(8);

        java.io.ByteArrayOutputStream zipBytes = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(zipBytes)) {
            zip.putNextEntry(new java.util.zip.ZipEntry("face.json"));
            zip.write("{\"bundle id\":\"com.apple.testface\"}".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        String faceZipB64 = BridgeBase64.encodeToString(zipBytes.toByteArray(), BridgeBase64.NO_WRAP);
        String faceId = "22222222-3333-4444-8555-666666666666";

        String[] sixtySecCommands = {
                "REQUEST_FACE_COLLECTION",
                ClockFaceDeltaCommand.SELECT + faceId,
                ClockFaceDeltaCommand.ADD + faceId + ":" + faceZipB64
        };
        for (String command : sixtySecCommands) {
            long before = BridgeClock.elapsedRealtime();
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + UUID.randomUUID() + ":" + command, queue));
            long after = BridgeClock.elapsedRealtime();
            ProtocolHost.OutboundAppMessage msg = queue.poll();
            assertTrue("Expected queued message for " + command, msg != null && msg.request != null);
            long ttl = msg.request.deadlineMs() - before;
            assertTrue("Expected ~60s deadline for " + command + ", got " + ttl,
                    ttl >= 59_000L && msg.request.deadlineMs() <= after + 60_000L);
        }

        String[] twentySecCommands = {
                "REQUEST_DEVICE_ABOUT",
                "PING_WATCH",
                NativeWatchReboot.COMMAND
        };
        for (String command : twentySecCommands) {
            long before = BridgeClock.elapsedRealtime();
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + UUID.randomUUID() + ":" + command, queue));
            long after = BridgeClock.elapsedRealtime();
            ProtocolHost.OutboundAppMessage msg = queue.poll();
            assertTrue("Expected queued message for " + command, msg != null && msg.request != null);
            long ttl = msg.request.deadlineMs() - before;
            assertTrue("Expected ~20s deadline for " + command + ", got " + ttl,
                    ttl >= 19_000L && msg.request.deadlineMs() <= after + 20_000L);
        }
    }
}
