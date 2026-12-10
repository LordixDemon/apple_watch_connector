package dev.applewatchandroid.bridge;

import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public final class WatchUnlockSessionTest {
    private final WatchUnlockSession.Connection connection =
            new WatchUnlockSession.Connection(UUID.randomUUID(), UUID.randomUUID(), 0);

    private WatchUnlockSession.Authorization proof(WatchUnlockSession.Request request, int rejected) {
        return new WatchUnlockSession.Authorization(request.challenge(), request.connection(),
                rejected != 0, rejected != 1, rejected != 2, rejected != 3, rejected != 4, rejected != 5);
    }

    @Test public void successfulGrantHasOneUseRelockAndRequiresCredentialAfterwards() {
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

    @Test public void everyWatchSecurityAssertionIsRequiredAndRejectionConsumesChallenge() {
        for (int rejected = 0; rejected < 6; rejected++) {
            var session = new WatchUnlockSession();
            var request = session.begin(connection, 100);
            assertFalse(session.authorize(proof(request, rejected), connection, 200));
            assertFalse(session.authorize(proof(request, -1), connection, 201));
            assertNull(session.grantResult(request.challenge(), true, connection, 202));
        }
    }

    @Test public void expiredAndBackwardsClockResponsesCannotAuthorize() {
        for (long now : new long[]{99, 10_100, Long.MAX_VALUE}) {
            var session = new WatchUnlockSession();
            var request = session.begin(connection, 100);
            assertFalse(session.authorize(proof(request, -1), connection, now));
        }
    }

    @Test public void anotherPairEpochUserOrChallengeCannotAuthorize() {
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

    @Test public void disconnectDisableOrNewChallengeInvalidatesOldAuthorization() {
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

    @Test public void unrelatedUnlockAndExpiredOrOldConnectionRelockCannotLockPhone() {
        for (boolean granted : new boolean[]{false, true}) {
            var session = new WatchUnlockSession();
            var request = session.begin(connection, 100);
            assertTrue(session.authorize(proof(request, -1), connection, 200));
            UUID token = session.grantResult(request.challenge(), granted, connection, 250);
            if (!granted) { assertNull(token); continue; }
            assertFalse(session.relock(UUID.randomUUID(), connection, 300));
            assertFalse(session.relock(token, new WatchUnlockSession.Connection(connection.pair(), UUID.randomUUID(), 0), 300));
            assertFalse(session.relock(token, connection, 60_250));
        }
    }

    @Test public void delayedGrantResultAndLockoutCannotProduceRelockCard() {
        var session = new WatchUnlockSession();
        var request = session.begin(connection, 100);
        assertTrue(session.authorize(proof(request, -1), connection, 200));
        assertNull(session.grantResult(request.challenge(), true, connection, 5_200));
        session.requireCredential();
        assertNull(session.begin(connection, 6_000));
        session.invalidate();
        assertNull(session.begin(connection, 6_001));
    }

    @Test public void previousAndroidGrantCallbackCannotCompleteANewerAttempt() {
        var session = new WatchUnlockSession();
        var first = session.begin(connection, 100);
        assertTrue(session.authorize(proof(first, -1), connection, 200));
        var second = session.begin(connection, 300);
        assertTrue(session.authorize(proof(second, -1), connection, 400));
        assertNull(session.grantResult(first.challenge(), true, connection, 450));
        assertNotNull(session.grantResult(second.challenge(), true, connection, 451));
    }

    @Test public void delayedWatchReplyDoesNotExtendTheAndroidGrantDeadline() {
        var session = new WatchUnlockSession();
        var request = session.begin(connection, 100);
        assertTrue(session.authorize(proof(request, -1), connection, 10_099));
        assertNull(session.grantResult(request.challenge(), true, connection, 10_100));
    }

    @Test public void coldReconnectCanPrepareAndAuthenticateWithinTenSeconds() {
        var session = new WatchUnlockSession();
        var request = session.begin(connection, 100);
        assertTrue(session.authorize(proof(request, -1), connection, 8_100));
        assertNotNull(session.grantResult(request.challenge(), true, connection, 8_200));
    }

    @Test public void earlyProofCannotLeaveAnUnlockGrantPendingForTenSeconds() {
        var session = new WatchUnlockSession();
        var request = session.begin(connection, 100);
        assertTrue(session.authorize(proof(request, -1), connection, 200));
        assertNull(session.grantResult(request.challenge(), true, connection, 5_200));
    }
}
