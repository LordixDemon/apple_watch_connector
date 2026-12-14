package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.ByteBuffer;
import java.util.UUID;
import org.junit.Test;

public final class WatchUnlockSessionAndProximityTest {

    // --- WatchUnlockCredentialHistoryTest ---

    @Test
    public void usesActualAuthenticationTimeWithoutExtendingItsAge() {
        var proof = WatchUnlockCredentialHistory.verify(1000, 4000, 100000, 7, false, -1, -1);
        assertNotNull(proof);
        assertEquals(1000, proof.elapsed());
        assertEquals(97000, proof.wall());
    }

    @Test
    public void relockNeedsANewerPrimaryCredentialThanItsPersistedBarrier() {
        assertNull(WatchUnlockCredentialHistory.verify(999, 2000, 100000, 7, true, 7, 1000));
        assertNull(WatchUnlockCredentialHistory.verify(1000, 2000, 100000, 7, true, 7, 1000));
        assertNotNull(WatchUnlockCredentialHistory.verify(1001, 2000, 100000, 7, true, 7, 1000));
    }

    @Test
    public void unknownOrFutureBarriersCannotBeSilentlyCleared() {
        assertNull(WatchUnlockCredentialHistory.verify(1001, 2000, 100000, 7, true, -1, -1));
        assertNull(WatchUnlockCredentialHistory.verify(1001, 2000, 100000, 7, true, 8, 1000));
        assertNull(WatchUnlockCredentialHistory.verify(1001, 2000, 100000, 7, true, 7, -1));
    }

    @Test
    public void previousBootBarrierStillRequiresPrimaryAuthenticationInThisBoot() {
        assertNotNull(WatchUnlockCredentialHistory.verify(1000, 2000, 100000, 8, true, 7, 900000));
        assertNull(WatchUnlockCredentialHistory.verify(-1, 2000, 100000, 8, true, 7, 900000));
    }

    @Test
    public void absentFutureExpiredAndInvalidClockEvidenceCannotAuthorize() {
        for (long at : new long[]{-1, 0, 10001}) {
            assertNull(WatchUnlockCredentialHistory.verify(at, 10000, 100000, 7, false, -1, -1));
        }
        assertNull(WatchUnlockCredentialHistory.verify(1, 1 + WatchUnlockCredentialHistory.LIFETIME_MS, 100000000, 7, false, -1, -1));
        assertNull(WatchUnlockCredentialHistory.verify(1000, 2000, 100000, -1, false, -1, -1));
        assertNull(WatchUnlockCredentialHistory.verify(1000, 2000, 999, 7, false, -1, -1));
    }

    // --- NativePairedUnlockStatusTest ---

    @Test
    public void nativeStateSchemaDistinguishesPasscodeFromPairedUnlock() {
        assertArrayEquals(new byte[]{8, 1}, NativePairedUnlockStatus.request());
        var state = NativePairedUnlockStatus.response(new byte[]{8, 1, 16, 0, 24, 1});
        assertFalse(state.unlockWithPhoneEnabled());
        assertTrue(state.passcodeEnabled());
        state = NativePairedUnlockStatus.response(new byte[]{24, 0, 16, 1, 8, 1});
        assertTrue(state.unlockWithPhoneEnabled());
        assertFalse(state.passcodeEnabled());
    }

    @Test
    public void missingUnknownDuplicateWrongVersionAndMalformedFlagsAreRejected() {
        for (byte[] payload : new byte[][]{null, {}, {8, 1}, {8, 1, 16, 1},
                {8, 1, 16, 1, 16, 0}, {8, 2, 16, 1, 24, 1}, {8, 1, 16, 2, 24, 1},
                {8, 1, 16, 1, 32, 1}, {8, 1, 16, 1, 24, 1, 32, 1}}) {
            assertThrows(IllegalArgumentException.class, () -> NativePairedUnlockStatus.response(payload));
        }
    }

    @Test
    public void commandCannotSupplyAnyUnlockOrConfigurationPayload() {
        assertTrue(OperationalCommandPolicy.isAllowed(NativePairedUnlockStatus.COMMAND));
        assertArrayEquals(new byte[]{8, 1}, NativePairedUnlockStatus.commandPayload(NativePairedUnlockStatus.COMMAND));
        assertThrows(IllegalArgumentException.class, () -> NativePairedUnlockStatus.commandPayload(NativePairedUnlockStatus.COMMAND + ":CAE="));
        assertFalse(OperationalCommandPolicy.isAllowed(NativePairedUnlockStatus.COMMAND + "CAE="));
        assertFalse(OperationalCommandPolicy.isAllowed(NativePairedUnlockStatus.COMMAND + "\nPING_WATCH"));
    }

    @Test
    public void protectedReadHasTheSameFixedNativeStatusBodyAndCannotSupplyParameters() {
        String command = "WATCH_UNLOCK_PROTECTED_STATE";
        assertFalse(OperationalCommandPolicy.isAllowed(command));
        assertArrayEquals(new byte[]{8, 1}, NativePairedUnlockStatus.commandPayload(command));
        NativeAutoUnlockWire.requirePayload(3, new byte[]{8, 1});
        NativeAutoUnlockWire.requirePayload(4, new byte[]{8, 1, 16, 0, 24, 1});
        assertFalse(OperationalCommandPolicy.isAllowed(command + ":CAE="));
        assertFalse(OperationalCommandPolicy.isAllowed(command + "\nPING_WATCH"));
        assertThrows(IllegalArgumentException.class, () -> NativePairedUnlockStatus.commandPayload(command + ":CAE="));
    }

    // --- BluetoothUnlockProximityTest ---

    private static byte[] rssiSample(int rssi, long at) {
        return ByteBuffer.allocate(9).put((byte) rssi).putLong(at).array();
    }

    @Test
    public void requiresTwoFreshStrongSamplesFromThisAttempt() {
        var policy = new BluetoothUnlockProximity(1000);
        policy.receive(rssiSample(-45, 900), 1000);
        assertFalse(policy.verified(1000));
        policy.receive(rssiSample(-45, 1050), 1050);
        assertFalse(policy.verified(1050));
        policy.receive(rssiSample(-55, 1300), 1300);
        assertTrue(policy.verified(1350));
        assertFalse(policy.verified(2050));
        policy.receive(rssiSample(-85, 1500), 1500);
        assertFalse(policy.verified(1500));
        policy.receive(rssiSample(-60, 1650), 1650);
        assertFalse(policy.verified(1650));
        policy.receive(rssiSample(-45, 1750), 1750);
        assertFalse(policy.verified(1750));
        policy.receive(rssiSample(-45, 2000), 2000);
        assertTrue(policy.verified(2000));
    }

    @Test
    public void duplicateFutureUnknownAndStaleSamplesCannotEstablishProximity() {
        var policy = new BluetoothUnlockProximity(1000);
        for (byte[] value : new byte[][]{rssiSample(127, 1100), rssiSample(-30, 1600), rssiSample(-30, 200)}) {
            policy.receive(value, 1500);
        }
        assertFalse(policy.verified(1500));
        policy.receive(rssiSample(-45, 1500), 1500);
        policy.receive(rssiSample(-45, 1500), 1500);
        assertFalse(policy.verified(1500));
        policy.receive(rssiSample(-45, 1550), 1550);
        assertFalse(policy.verified(1550));
    }

    @Test
    public void slowGattSetupStillRequiresRecentSamplesWhenProofCompletes() {
        var policy = new BluetoothUnlockProximity(1000);
        policy.receive(rssiSample(-45, 1250), 1250);
        policy.receive(rssiSample(-45, 1500), 1500);
        assertFalse(policy.verified(9000));
        policy.receive(rssiSample(-45, 8750), 9000);
        assertFalse(policy.verified(9000));
        policy.receive(rssiSample(-45, 9000), 9000);
        assertTrue(policy.verified(9000));
        assertFalse(policy.verified(9750));
    }

    @Test
    public void controllerCompletionMustMatchTheWatchHandleAndStatus() {
        byte[] event = {14, 7, 1, 5, 20, 0, 0x23, 1, -45};
        assertArrayEquals(rssiSample(-45, 1000), BluetoothUnlockProximity.sample(event, 0x123, 1000));
        assertNull(BluetoothUnlockProximity.sample(event, 0x124, 1000));
        event[5] = 1;
        assertNull(BluetoothUnlockProximity.sample(event, 0x123, 1000));
        event[5] = 0;
        event[8] = 127;
        assertNull(BluetoothUnlockProximity.sample(event, 0x123, 1000));
    }

    @Test
    public void proximitySamplingIsExplicitAndBoundToThePrivateConversation() {
        var id = UUID.randomUUID();
        var epoch = UUID.randomUUID();
        try (var input = new NativeNearbyGattProbeWire.Request(id, epoch, 5000, new byte[]{7, 1}, true, true);
             var parsed = NativeNearbyGattProbeWire.request(NativeNearbyGattProbeWire.command(input))) {
            assertTrue(parsed.conversation);
            assertTrue(parsed.proximity);
            assertEquals(id, parsed.id);
            assertEquals(epoch, parsed.epoch);
        }
        try (var input = new NativeNearbyGattProbeWire.Request(id, epoch, 5000, new byte[]{7, 1}, true);
             var parsed = NativeNearbyGattProbeWire.request(NativeNearbyGattProbeWire.command(input))) {
            assertFalse(parsed.proximity);
        }
        assertThrows(IllegalArgumentException.class, () -> new NativeNearbyGattProbeWire.Request(id, epoch, 5000, new byte[]{7, 1}, false, true));
    }

    // --- WatchUnlockSessionTest ---

    private final WatchUnlockSession.Connection connection =
            new WatchUnlockSession.Connection(UUID.randomUUID(), UUID.randomUUID(), 0);

    private WatchUnlockSession.Authorization proof(WatchUnlockSession.Request request, int rejected) {
        return new WatchUnlockSession.Authorization(request.challenge(), request.connection(),
                rejected != 0, rejected != 1, rejected != 2, rejected != 3, rejected != 4, rejected != 5);
    }

    @Test
    public void successfulGrantHasOneUseRelockAndRequiresCredentialAfterwards() {
        var session = new WatchUnlockSession();
        var request = session.begin(connection, 100);
        assertTrue(session.authorize(proof(request, -1), connection, 200));
        assertFalse(session.authorize(proof(request, -1), connection, 201));
        UUID token = session.grantResult(request.challenge(), true, connection, 250);
        assertNotNull(token);
        assertNull(session.grantResult(request.challenge(), true, connection, 251));
        assertTrue(session.relock(token, connection, 300));
        assertFalse(session.relock(token, connection, 301));
        assertNull(session.begin(connection, 302));
        session.credentialVerified();
        assertNotNull(session.begin(connection, 303));
    }

    @Test
    public void everyWatchSecurityAssertionIsRequiredAndRejectionConsumesChallenge() {
        for (int rejected = 0; rejected < 6; rejected++) {
            var session = new WatchUnlockSession();
            var request = session.begin(connection, 100);
            assertFalse(session.authorize(proof(request, rejected), connection, 200));
            assertFalse(session.authorize(proof(request, -1), connection, 201));
            assertNull(session.grantResult(request.challenge(), true, connection, 202));
        }
    }

    @Test
    public void expiredAndBackwardsClockResponsesCannotAuthorize() {
        for (long now : new long[]{99, 10_100, Long.MAX_VALUE}) {
            var session = new WatchUnlockSession();
            var request = session.begin(connection, 100);
            assertFalse(session.authorize(proof(request, -1), connection, now));
        }
    }

    @Test
    public void anotherPairEpochUserOrChallengeCannotAuthorize() {
        var session = new WatchUnlockSession();
        var request = session.begin(connection, 100);
        for (var other : new WatchUnlockSession.Connection[]{
                new WatchUnlockSession.Connection(UUID.randomUUID(), connection.epoch(), 0),
                new WatchUnlockSession.Connection(connection.pair(), UUID.randomUUID(), 0),
                new WatchUnlockSession.Connection(connection.pair(), connection.epoch(), 10)}) {
            assertFalse(session.authorize(proof(request, -1), other, 200));
            assertFalse(session.authorize(new WatchUnlockSession.Authorization(request.challenge(), other,
                    true, true, true, true, true, true), connection, 200));
        }
        assertFalse(session.authorize(new WatchUnlockSession.Authorization(UUID.randomUUID(), connection,
                true, true, true, true, true, true), connection, 200));
        assertTrue(session.authorize(proof(request, -1), connection, 200));
    }

    @Test
    public void disconnectDisableOrNewChallengeInvalidatesOldAuthorization() {
        var session = new WatchUnlockSession();
        var old = session.begin(connection, 100);
        assertNull(session.begin(connection, 101));
        session.invalidate();
        assertFalse(session.authorize(proof(old, -1), connection, 200));
        var current = session.begin(connection, 201);
        assertFalse(session.authorize(proof(old, -1), connection, 202));
        assertTrue(session.authorize(proof(current, -1), connection, 203));
        session.invalidate();
        assertNull(session.grantResult(current.challenge(), true, connection, 204));
    }

    @Test
    public void unrelatedUnlockAndExpiredOrOldConnectionRelockCannotLockPhone() {
        for (boolean granted : new boolean[]{false, true}) {
            var session = new WatchUnlockSession();
            var request = session.begin(connection, 100);
            assertTrue(session.authorize(proof(request, -1), connection, 200));
            UUID token = session.grantResult(request.challenge(), granted, connection, 250);
            if (!granted) {
                assertNull(token);
                continue;
            }
            assertFalse(session.relock(UUID.randomUUID(), connection, 300));
            assertFalse(session.relock(token, new WatchUnlockSession.Connection(connection.pair(), UUID.randomUUID(), 0), 300));
            assertFalse(session.relock(token, connection, 60_250));
        }
    }

    @Test
    public void delayedGrantResultAndLockoutCannotProduceRelockCard() {
        var session = new WatchUnlockSession();
        var request = session.begin(connection, 100);
        assertTrue(session.authorize(proof(request, -1), connection, 200));
        assertNull(session.grantResult(request.challenge(), true, connection, 5_200));
        session.requireCredential();
        assertNull(session.begin(connection, 6_000));
        session.invalidate();
        assertNull(session.begin(connection, 6_001));
    }

    @Test
    public void previousAndroidGrantCallbackCannotCompleteANewerAttempt() {
        var session = new WatchUnlockSession();
        var first = session.begin(connection, 100);
        assertTrue(session.authorize(proof(first, -1), connection, 200));
        var second = session.begin(connection, 300);
        assertTrue(session.authorize(proof(second, -1), connection, 400));
        assertNull(session.grantResult(first.challenge(), true, connection, 450));
        assertNotNull(session.grantResult(second.challenge(), true, connection, 451));
    }

    @Test
    public void delayedWatchReplyDoesNotExtendTheAndroidGrantDeadline() {
        var session = new WatchUnlockSession();
        var request = session.begin(connection, 100);
        assertTrue(session.authorize(proof(request, -1), connection, 10_099));
        assertNull(session.grantResult(request.challenge(), true, connection, 10_100));
    }

    @Test
    public void coldReconnectCanPrepareAndAuthenticateWithinTenSeconds() {
        var session = new WatchUnlockSession();
        var request = session.begin(connection, 100);
        assertTrue(session.authorize(proof(request, -1), connection, 8_100));
        assertNotNull(session.grantResult(request.challenge(), true, connection, 8_200));
    }

    @Test
    public void earlyProofCannotLeaveAnUnlockGrantPendingForTenSeconds() {
        var session = new WatchUnlockSession();
        var request = session.begin(connection, 100);
        assertTrue(session.authorize(proof(request, -1), connection, 200));
        assertNull(session.grantResult(request.challenge(), true, connection, 5_200));
    }
}
