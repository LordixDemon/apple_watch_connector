package android.service.trust;

/** Compile-only; matches AOSP/YAAP's System API. */
public final class GrantTrustResult {
    public static final int STATUS_UNLOCKED_BY_GRANT = 1;
    public int getStatus() { throw new UnsupportedOperationException(); }
}
