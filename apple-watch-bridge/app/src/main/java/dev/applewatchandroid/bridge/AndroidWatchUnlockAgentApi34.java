package dev.applewatchandroid.bridge;

import android.annotation.TargetApi;
import android.service.trust.GrantTrustResult;
import android.service.trust.TrustAgentService;
import java.util.function.IntConsumer;

/** API 34+ Active Unlock TrustAgent calls isolated so Android 13 (API 33) never verifies GrantTrustResult. */
@TargetApi(34)
final class AndroidWatchUnlockAgentApi34 {
    static final int STATUS_UNLOCKED_BY_GRANT = GrantTrustResult.STATUS_UNLOCKED_BY_GRANT;
    static final int FLAG_GRANT_TRUST_TEMPORARY_AND_RENEWABLE =
            TrustAgentService.FLAG_GRANT_TRUST_TEMPORARY_AND_RENEWABLE;

    private AndroidWatchUnlockAgentApi34() {
    }

    static void grantTrust(TrustAgentService service, CharSequence message, long durationMs,
                           int flags, IntConsumer statusCallback) {
        service.grantTrust(message, durationMs, flags,
                result -> statusCallback.accept(result == null ? -1 : result.getStatus()));
    }
}
