package dev.applewatchandroid.bridge;

/** Accept only Android's DEVICE_CREDENTIAL timestamp; no IPC may supply this evidence. */
final class WatchUnlockCredentialHistory {
    static final long LIFETIME_MS=23_400_000L;
    record Verified(long elapsed,long wall) { }
    private WatchUnlockCredentialHistory() { }

    static Verified verify(long authenticated,long now,long wall,int boot,boolean required,int cutoffBoot,long cutoff) {
        if(boot<0 || authenticated<=0 || authenticated>now || now-authenticated>=LIFETIME_MS
                || wall<=now-authenticated)return null;
        if(required && (cutoffBoot<0 || cutoffBoot>boot || cutoff<0
                || cutoffBoot==boot && authenticated<=cutoff))return null;
        return new Verified(authenticated,wall-(now-authenticated));
    }
}
