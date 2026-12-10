package dev.applewatchandroid.bridge;

import java.util.UUID;

/** One active-unlock attempt. Only a native adapter's verified authorization may complete it. */
final class WatchUnlockSession {
    static final long AUTHORIZATION_TIMEOUT_MS = 10_000;
    static final long MAX_GRANT_MS = 5_000;
    static final String WAKE_COMMAND = "WAKE_PHONE_FOR_WATCH_UNLOCK";
    static final long WAKE_TIMEOUT_MS = 1_500;
    static final long RELOCK_TIMEOUT_MS = 60_000;

    record Connection(UUID pair, UUID epoch, int user) {
        Connection {
            if (pair == null || epoch == null || user < 0) throw new IllegalArgumentException("Invalid unlock connection");
        }
    }
    record Request(UUID challenge, Connection connection, long startedAt) { }
    /** All assertions must come from the authenticated Watch authorization, never cached preferences. */
    record Authorization(UUID challenge, Connection connection, boolean cryptographicallyVerified,
                         boolean passcodeEnabled, boolean wristDetectionEnabled,
                         boolean onWrist, boolean unlocked, boolean proximityVerified) { }

    private Request pending;
    private UUID relockToken;
    private UUID grantChallenge;
    private Connection grantedConnection;
    private long grantedAt;
    private long authorizedAt;
    private boolean awaitingGrantResult;
    private boolean credentialRequired;

    synchronized Request begin(Connection connection, long now) {
        if (connection == null || now <= 0 || credentialRequired) return null;
        if (pending != null && within(now, pending.startedAt(), AUTHORIZATION_TIMEOUT_MS)) return null;
        invalidate();
        pending = new Request(UUID.randomUUID(), connection, now);
        return pending;
    }

    synchronized boolean authorize(Authorization proof, Connection current, long now) {
        if (pending == null || proof == null || current == null || credentialRequired
                || !pending.challenge().equals(proof.challenge())
                || !pending.connection().equals(proof.connection()) || !current.equals(proof.connection())) return false;
        Request request = pending;
        pending = null; // A matching response is consumed even when it rejects the request.
        if (!within(now, request.startedAt(), AUTHORIZATION_TIMEOUT_MS)
                || !proof.cryptographicallyVerified() || !proof.passcodeEnabled()
                || !proof.wristDetectionEnabled() || !proof.onWrist() || !proof.unlocked()
                || !proof.proximityVerified()) return false;
        grantedConnection = current;
        grantChallenge = request.challenge();
        grantedAt = request.startedAt();
        authorizedAt = now;
        awaitingGrantResult = true;
        return true;
    }

    /** Called only with Android's actual grant result, not a generic device-unlocked callback. */
    synchronized UUID grantResult(UUID challenge, boolean unlockedByThisGrant, Connection current, long now) {
        if (!awaitingGrantResult || !grantChallenge.equals(challenge)) return null;
        awaitingGrantResult = false;
        if (!unlockedByThisGrant || !grantedConnection.equals(current)
                || !within(now, grantedAt, AUTHORIZATION_TIMEOUT_MS)
                || !within(now, authorizedAt, MAX_GRANT_MS)) return null;
        relockToken = UUID.randomUUID();
        grantedAt = now;
        return relockToken;
    }

    synchronized boolean relock(UUID token, Connection current, long now) {
        if (token == null || !token.equals(relockToken) || !grantedConnection.equals(current)
                || !within(now, grantedAt, RELOCK_TIMEOUT_MS)) return false;
        invalidate();
        credentialRequired = true;
        return true;
    }

    synchronized void requireCredential() { invalidate(); credentialRequired = true; }
    synchronized void credentialVerified() { invalidate(); credentialRequired = false; }
    synchronized boolean credentialRequired() { return credentialRequired; }
    synchronized void invalidate() {
        pending = null;
        relockToken = null;
        grantedConnection = null;
        grantChallenge = null;
        awaitingGrantResult = false;
    }

    private static boolean within(long now, long start, long limit) {
        return now >= start && now - start < limit;
    }
}
