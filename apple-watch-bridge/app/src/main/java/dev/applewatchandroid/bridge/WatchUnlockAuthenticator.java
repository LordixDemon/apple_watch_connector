package dev.applewatchandroid.bridge;

import java.util.UUID;
import java.util.function.Consumer;

/** Watch-specific authentication/enrollment; never implemented using status reports alone. */
interface WatchUnlockAuthenticator {
    /** Current enrolled pair/transport/user, or null when unavailable. */
    WatchUnlockSession.Connection connection();
    /** Response must cryptographically bind the request challenge and every security assertion. */
    void authorize(WatchUnlockSession.Request request, Consumer<WatchUnlockSession.Authorization> result);
    void cancelAuthorization();
    /** Haptic/card only after Android confirms this grant unlocked the phone. */
    void phoneUnlocked(WatchUnlockSession.Request request, UUID relockToken, Consumer<UUID> relock);
    void clearPhoneUnlocked();
}
