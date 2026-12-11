package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import dev.applewatchandroid.bridge.WatchLinkPowerPolicy.ErtmKeepalive;
import dev.applewatchandroid.bridge.WatchLinkPowerPolicy.Keepalive;
import dev.applewatchandroid.bridge.WatchLinkPowerPolicy.LeParameters;
import dev.applewatchandroid.bridge.WatchLinkPowerPolicy.LeScheduler;
import dev.applewatchandroid.bridge.WatchLinkPowerPolicy.Mode;
import dev.applewatchandroid.bridge.spi.PairingStrategyId;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public final class WatchLinkPowerPolicyTest {

    // ------------------------------------------------------------- ERTM idle

    @Test public void iosModeSendsNothingWhileNothingIsOutstanding() {
        ErtmKeepalive keepalive = new ErtmKeepalive(Mode.IOS);
        for (long now = 0; now < 10 * 60_000L; now += 500) {
            assertEquals(Keepalive.NONE, keepalive.onQuietSlice(now, 0, -1, false));
        }
    }

    @Test public void iosModePollsOnlyAfterRetransmissionTimeoutWithoutProgress() {
        ErtmKeepalive keepalive = new ErtmKeepalive(Mode.IOS);
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(1_000, 2, 7, false));
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(2_500, 2, 7, false));
        assertEquals(Keepalive.POLL, keepalive.onQuietSlice(3_000, 2, 7, false));
        // Poll now outstanding (transmit blocked): monitor timer, not another poll every slice.
        for (long now = 3_500; now < 15_000; now += 500) {
            assertEquals(Keepalive.NONE, keepalive.onQuietSlice(now, 2, 7, true));
        }
        assertEquals(Keepalive.POLL, keepalive.onQuietSlice(15_000, 2, 7, true));
    }

    @Test public void acknowledgementProgressRestartsTheRetransmissionTimer() {
        ErtmKeepalive keepalive = new ErtmKeepalive(Mode.IOS);
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(0, 3, 4, false));
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(1_500, 2, 5, false)); // Watch acked TxSeq 4
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(3_000, 2, 5, false));
        assertEquals(Keepalive.POLL, keepalive.onQuietSlice(3_500, 2, 5, false));
        // Everything acked: silent again.
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(4_000, 0, -1, false));
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(60_000, 0, -1, false));
    }

    @Test public void lostFinalIsRecoveredByMonitorTimeoutEvenWithNothingOutstanding() {
        ErtmKeepalive keepalive = new ErtmKeepalive(Mode.IOS);
        assertEquals(Keepalive.POLL, keepalive.onQuietSlice(0, 0, -1, true));
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(11_999, 0, -1, true));
        assertEquals(Keepalive.POLL, keepalive.onQuietSlice(12_000, 0, -1, true));
    }

    @Test public void nullModeFallsBackToLegacyCadence() {
        assertEquals(Mode.LEGACY, new ErtmKeepalive(null).mode());
        assertEquals(Mode.LEGACY, new LeScheduler(null).mode());
    }

    @Test public void legacyModeKeepsTheOld500msRrAnd3sPollCadence() {
        ErtmKeepalive keepalive = new ErtmKeepalive(Mode.LEGACY);
        List<Keepalive> sent = new ArrayList<>();
        for (long now = 3_000; now < 9_000; now += 500) sent.add(keepalive.onQuietSlice(now, 0, -1, false));
        assertEquals(12, sent.size());
        assertEquals(2, sent.stream().filter(k -> k == Keepalive.POLL).count());
        assertEquals(10, sent.stream().filter(k -> k == Keepalive.RECEIVER_READY).count());
        assertEquals(Keepalive.POLL, sent.get(0));
        assertEquals(Keepalive.POLL, sent.get(6));
    }

    @Test public void tenIdleMinutesCostNoFramesInsteadOfTwelveHundred() {
        ErtmKeepalive ios = new ErtmKeepalive(Mode.IOS);
        ErtmKeepalive legacy = new ErtmKeepalive(Mode.LEGACY);
        int iosFrames = 0, legacyFrames = 0;
        for (long now = 0; now < 600_000L; now += 500) {
            if (ios.onQuietSlice(now, 0, -1, false) != Keepalive.NONE) iosFrames++;
            if (legacy.onQuietSlice(now, 0, -1, false) != Keepalive.NONE) legacyFrames++;
        }
        assertEquals(0, iosFrames);
        assertEquals(1200, legacyFrames);
    }

    // ------------------------------------------------------- mode resolution

    @Test public void configuredModeRequiresAnExplicitValue() throws Exception {
        Path dir = Files.createTempDirectory("link-power");
        Path modeFile = dir.resolve(WatchLinkPowerPolicy.MODE_FILE);
        String property = WatchLinkPowerPolicy.MODE_PROPERTY;
        String previous = System.clearProperty(property);
        try {
            assertNull(WatchLinkPowerPolicy.resolveMode(dir));
            assertNull(WatchLinkPowerPolicy.resolveMode(null));
            Files.writeString(modeFile, "legacy\n", StandardCharsets.US_ASCII);
            assertEquals(Mode.LEGACY, WatchLinkPowerPolicy.resolveMode(dir));
            Files.writeString(modeFile, "ios-fixed-params", StandardCharsets.US_ASCII);
            assertEquals(Mode.IOS_FIXED_PARAMS, WatchLinkPowerPolicy.resolveMode(dir));
            System.setProperty(property, "ios");
            assertEquals(Mode.IOS, WatchLinkPowerPolicy.resolveMode(dir));
            System.setProperty(property, "default");
            assertNull(WatchLinkPowerPolicy.resolveMode(dir));
            System.clearProperty(property);
            for (String value : List.of("default", "", "bogus")) {
                Files.writeString(modeFile, value, StandardCharsets.US_ASCII);
                assertNull(WatchLinkPowerPolicy.resolveMode(dir));
            }
        } finally {
            if (previous == null) System.clearProperty(property);
            else System.setProperty(property, previous);
            Files.deleteIfExists(modeFile);
            Files.deleteIfExists(dir);
        }
    }

    @Test public void strategy3UsesIosByDefaultAndHonorsOverrides() {
        var strategy = PairingStrategyId.DIRECT_IPSEC_S3;
        assertEquals(Mode.IOS, WatchLinkPowerPolicy.forStrategy(strategy, null));
        for (Mode mode : Mode.values()) {
            assertEquals(mode, WatchLinkPowerPolicy.forStrategy(strategy, mode));
        }
    }

    @Test public void strategy4RequiresOptInAndOtherStrategiesStayLegacy() {
        var strategy = PairingStrategyId.NETWORK_RELAY_S4;
        assertEquals(Mode.LEGACY, WatchLinkPowerPolicy.forStrategy(strategy, null));
        for (Mode mode : Mode.values()) {
            assertEquals(mode, WatchLinkPowerPolicy.forStrategy(strategy, mode));
        }
        for (PairingStrategyId legacy : new PairingStrategyId[]{
                PairingStrategyId.SIMULTANEOUS_S1, PairingStrategyId.SEQUENTIAL_S2, null}) {
            assertEquals(Mode.LEGACY, WatchLinkPowerPolicy.forStrategy(legacy, Mode.IOS));
        }
    }

    // ------------------------------------------------ iOS acceptance rules

    @Test public void iosValidatorMatchesBluetoothdRules() {
        assertTrue(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(12, 24, 0, 400)));  // 15-30 ms
        assertTrue(WatchLinkPowerPolicy.iosAcceptsPeerRequest(WatchLinkPowerPolicy.IDLE));
        assertTrue(WatchLinkPowerPolicy.iosAcceptsPeerRequest(WatchLinkPowerPolicy.ACTIVE));
        // min interval below 10 ms
        assertFalse(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(6, 24, 0, 400)));
        // max - min below 10 ms
        assertFalse(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(24, 24, 0, 400)));
        // peripheral latency above 4
        assertFalse(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(12, 24, 5, 600)));
        // interval*(latency+1) above 2 s
        assertFalse(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(300, 400, 4, 600)));
        // timeout above 6 s
        assertFalse(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(12, 24, 0, 601)));
        // timeout below 3 * interval * (latency+1): 3*30ms*5 = 450 ms > 400 ms
        assertFalse(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(12, 24, 4, 40)));
        assertTrue(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(12, 24, 4, 45)));
        // spec range violations
        assertFalse(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(24, 12, 0, 400)));
        assertFalse(WatchLinkPowerPolicy.iosAcceptsPeerRequest(null));
    }

    @Test public void l2capUpdateRequestAcceptedWithinIosRulesAndAppliedByCaller() {
        byte[] acceptable = {0x12, 0x21, 8, 0, 12, 0, 24, 0, 0, 0, (byte) 0x90, 1}; // 15-30ms, 0, 4 s
        List<LeParameters> applied = new ArrayList<>();
        var replies = BluetoothLinkMaintenance.leSignalingReplies(acceptable, applied::add);
        assertEquals(1, replies.size());
        assertArrayEquals(new byte[]{0x13, 0x21, 2, 0, 0, 0}, replies.get(0));
        assertEquals(List.of(new LeParameters(12, 24, 0, 400)), applied);

        byte[] tooLazy = {0x12, 0x22, 8, 0, 12, 0, 24, 0, 9, 0, (byte) 0x90, 1}; // latency 9
        applied.clear();
        replies = BluetoothLinkMaintenance.leSignalingReplies(tooLazy, applied::add);
        assertArrayEquals(new byte[]{0x13, 0x22, 2, 0, 1, 0}, replies.get(0));
        assertTrue(applied.isEmpty());

        // Legacy (no consumer) still rejects everything.
        replies = BluetoothLinkMaintenance.leSignalingReplies(acceptable);
        assertArrayEquals(new byte[]{0x13, 0x21, 2, 0, 1, 0}, replies.get(0));
    }

    @Test public void linkLayerRequestRepliedPositivelyOnlyWithinIosRules() {
        byte[] event = {0x3e, 11, 6, 0x37, 0, 12, 0, 24, 0, 0, 0, (byte) 0x90, 1};
        byte[] reply = WatchLinkPowerPolicy.remoteParameterRequestAnswer(event, 0x37);
        assertArrayEquals(new byte[]{0x20, 0x20, 14, 0x37, 0, 12, 0, 24, 0, 0, 0, (byte) 0x90, 1, 0, 0, 0, 0}, reply);
        assertNull(WatchLinkPowerPolicy.remoteParameterRequestAnswer(event, 0x38));
        event[9] = 9; // latency 9: negative reply, unacceptable parameters
        byte[] rejection = WatchLinkPowerPolicy.remoteParameterRequestAnswer(event, 0x37);
        assertArrayEquals(new byte[]{0x21, 0x20, 3, 0x37, 0, 0x3b}, rejection);
        assertFalse(WatchLinkPowerPolicy.isRemoteParameterReply(rejection));
        assertTrue(WatchLinkPowerPolicy.isRemoteParameterReply(reply));
    }

    @Test public void connectionUpdateCommandEncodesHandleAndParameters() {
        assertArrayEquals(new byte[]{0x13, 0x20, 14, 0x41, 0, 0x30, 0, 0x3C, 0, 4, 0, (byte) 0xF4, 1, 0, 0, 0, 0},
                WatchLinkPowerPolicy.connectionUpdateCommand(0x41, WatchLinkPowerPolicy.IDLE));
    }

    // ------------------------------------------------------ LE scheduler

    private static byte[] updateComplete(int status, int handle, int interval, int latency, int timeout) {
        return new byte[]{0x3e, 10, 3, (byte) status, (byte) handle, (byte) (handle >>> 8),
                (byte) interval, (byte) (interval >>> 8), (byte) latency, 0, (byte) timeout, (byte) (timeout >>> 8)};
    }

    @Test public void relaxesAfterIdleAndReturnsToActiveUnderBurst() {
        LeScheduler scheduler = new LeScheduler(Mode.IOS);
        assertNull(scheduler.poll(0, 0x41, false));
        assertNull(scheduler.poll(19_999, 0x41, false));
        byte[] idle = scheduler.poll(20_000, 0x41, false);
        assertArrayEquals(WatchLinkPowerPolicy.connectionUpdateCommand(0x41, WatchLinkPowerPolicy.IDLE), idle);
        assertNull(scheduler.poll(21_000, 0x41, false)); // one update in flight
        assertNotNull(scheduler.onEvent(updateComplete(0, 0x41, 0x3C, 4, 0x1F4), 21_100));
        assertEquals(WatchLinkPowerPolicy.IDLE, scheduler.current());
        assertNull(scheduler.poll(30_000, 0x41, false));

        // A single notification does not wake the link up ...
        scheduler.frame(40_000);
        scheduler.frame(40_010);
        assertNull(scheduler.poll(40_020, 0x41, false));
        // ... a sustained burst does.
        for (int i = 0; i < 6; i++) scheduler.frame(41_000 + i * 100);
        byte[] active = scheduler.poll(41_600, 0x41, false);
        assertArrayEquals(WatchLinkPowerPolicy.connectionUpdateCommand(0x41, WatchLinkPowerPolicy.ACTIVE), active);
        scheduler.onEvent(updateComplete(0, 0x41, 0x24, 0, 0x1F4), 42_000);
        assertEquals(WatchLinkPowerPolicy.ACTIVE, scheduler.current());
    }

    @Test public void forcedActivityHoldsActiveParameters() {
        LeScheduler scheduler = new LeScheduler(Mode.IOS);
        for (long now = 0; now < 120_000; now += 500) assertNull(scheduler.poll(now, 0x41, true));
        assertNull(scheduler.poll(139_000, 0x41, false));
        assertNotNull(scheduler.poll(140_000, 0x41, false));
    }

    @Test public void failedUpdateBacksOffInsteadOfRetryingEverySlice() {
        LeScheduler scheduler = new LeScheduler(Mode.IOS);
        assertNull(scheduler.poll(0, 0x41, false));
        assertNotNull(scheduler.poll(20_000, 0x41, false));
        assertNotNull(scheduler.onEvent(updateComplete(0x3b, 0x41, 0, 0, 0), 20_200));
        assertEquals(WatchLinkPowerPolicy.ACTIVE, scheduler.current());
        for (long now = 20_500; now < 140_000; now += 500) assertNull(scheduler.poll(now, 0x41, false));
        assertNotNull(scheduler.poll(140_200, 0x41, false));
    }

    @Test public void missingCompletionTimesOutAndBacksOff() {
        LeScheduler scheduler = new LeScheduler(Mode.IOS);
        assertNull(scheduler.poll(0, 0x41, false));
        assertNotNull(scheduler.poll(20_000, 0x41, false));
        for (long now = 20_500; now < 150_000; now += 500) assertNull(scheduler.poll(now, 0x41, false));
        assertNotNull(scheduler.poll(150_000, 0x41, false));
    }

    @Test public void peerAcceptedParametersBecomeTheIdleTarget() {
        LeScheduler scheduler = new LeScheduler(Mode.IOS);
        LeParameters watchWants = new LeParameters(12, 24, 2, 300);
        assertNull(scheduler.poll(0, 0x41, false));
        scheduler.peerAccepted(watchWants, 1_000);
        assertNotNull(scheduler.onEvent(updateComplete(0, 0x41, 20, 2, 300), 1_200));
        assertEquals(watchWants, scheduler.current());
        // Idle: already at the Watch's preference, nothing to send.
        assertNull(scheduler.poll(60_000, 0x41, false));
    }

    @Test public void newConnectionHandleRestartsFromCreationParameters() {
        LeScheduler scheduler = new LeScheduler(Mode.IOS);
        assertNull(scheduler.poll(0, 0x41, false));
        assertNotNull(scheduler.poll(20_000, 0x41, false));
        scheduler.onEvent(updateComplete(0, 0x41, 0x3C, 4, 0x1F4), 20_100);
        assertNull(scheduler.poll(30_000, 0x42, false));
        assertEquals(WatchLinkPowerPolicy.ACTIVE, scheduler.current());
        assertNull(scheduler.onEvent(updateComplete(0, 0x41, 0x3C, 4, 0x1F4), 30_100)); // stale handle ignored
    }

    @Test public void fixedAndLegacyModesNeverInitiateUpdates() {
        for (Mode mode : new Mode[]{Mode.LEGACY, Mode.IOS_FIXED_PARAMS}) {
            LeScheduler scheduler = new LeScheduler(mode);
            for (long now = 0; now < 300_000; now += 500) assertNull(scheduler.poll(now, 0x41, false));
        }
    }

    @Test public void informationFramesAreDistinguishedFromSupervisoryFrames() {
        assertTrue(WatchLinkPowerPolicy.isInformationFrame(new byte[]{0x02, 0x05, 1}));
        assertFalse(WatchLinkPowerPolicy.isInformationFrame(new byte[]{0x01, 0x05}));
        assertFalse(WatchLinkPowerPolicy.isInformationFrame(new byte[]{0x00}));
        assertFalse(WatchLinkPowerPolicy.isInformationFrame(null));
    }

    @Test public void operationalIosLinkWaitsTheRetransmissionTimeoutBeforeCopyingErtmFrames() {
        // A 4-frame image burst drains in ~1.3 s at 60 ms/latency 4; no copy before the 2 s ERTM timer.
        assertEquals(2_000L, WatchLinkPowerPolicy.firstErtmRetransmitDelayMs(Mode.IOS, true, 0L));
        assertEquals(2_000L, WatchLinkPowerPolicy.firstErtmRetransmitDelayMs(Mode.IOS, true, 600L));
        assertEquals(2_000L, WatchLinkPowerPolicy.firstErtmRetransmitDelayMs(Mode.IOS_FIXED_PARAMS, true, 600L));
        // Setup and the legacy rollback keep their proven cadence.
        assertEquals(0L, WatchLinkPowerPolicy.firstErtmRetransmitDelayMs(Mode.IOS, false, 0L));
        assertEquals(600L, WatchLinkPowerPolicy.firstErtmRetransmitDelayMs(Mode.IOS, false, 600L));
        assertEquals(600L, WatchLinkPowerPolicy.firstErtmRetransmitDelayMs(Mode.LEGACY, true, 600L));
        assertEquals(0L, WatchLinkPowerPolicy.firstErtmRetransmitDelayMs(Mode.LEGACY, true, 0L));
    }

    @Test public void growingOutstandingWithSameOldestTxDoesNotResetRetransmissionTimer() {
        ErtmKeepalive keepalive = new ErtmKeepalive(Mode.IOS);
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(1_000, 1, 7, false));
        // More frames queued behind stalled TxSeq 7 must NOT reset progressMs.
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(2_500, 2, 7, false));
        assertEquals(Keepalive.POLL, keepalive.onQuietSlice(3_000, 3, 7, false));
    }

    @Test public void validatorRejectsNegativeLatencyAndRemoteRequestMasksHandleBits() {
        assertFalse(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(12, 24, -1, 400)));
        byte[] eventWithReservedBits = {0x3e, 11, 6, 0x37, (byte) 0xF0, 12, 0, 24, 0, 0, 0, (byte) 0x90, 1};
        assertEquals(new LeParameters(12, 24, 0, 400),
                WatchLinkPowerPolicy.remoteParameterRequest(eventWithReservedBits, 0x37));
    }

    @Test public void peerAcceptedBeforeFirstPollBindsHandleAndFastBurstKeepsIdleTarget() {
        LeScheduler setupScheduler = new LeScheduler(Mode.IOS);
        LeParameters fastBurst = new LeParameters(12, 24, 0, 400); // 15-30 ms, latency 0
        // Accepted during setup before poll() was ever called.
        setupScheduler.peerAccepted(0x41, fastBurst, 1_000);
        assertNotNull(setupScheduler.onEvent(updateComplete(0, 0x41, 16, 0, 400), 1_200));
        assertEquals(fastBurst, setupScheduler.current());

        // Transferring into the operational scheduler preserves the negotiated state.
        LeScheduler operational = new LeScheduler(Mode.IOS);
        operational.adoptExistingConnection(setupScheduler, 0x41, 2_000);
        assertEquals(fastBurst, operational.current());
        // After 20 s of idle, the fast burst must still relax to IDLE rather than staying fast forever.
        byte[] idle = operational.poll(22_000, 0x41, false);
        assertArrayEquals(WatchLinkPowerPolicy.connectionUpdateCommand(0x41, WatchLinkPowerPolicy.IDLE), idle);
    }

    @Test public void commandSendFailureClearsPendingAndBacksOff() {
        LeScheduler scheduler = new LeScheduler(Mode.IOS);
        assertNull(scheduler.poll(0, 0x41, false));
        assertNotNull(scheduler.poll(20_000, 0x41, false));
        assertTrue(scheduler.hasPendingUpdate(20_100));
        scheduler.onCommandSendFailed(20_100);
        assertFalse(scheduler.hasPendingUpdate(20_100));
        assertNull(scheduler.poll(30_000, 0x41, false));
        assertNotNull(scheduler.poll(140_100, 0x41, false));
    }
}
