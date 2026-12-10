package dev.applewatchandroid.bridge;

/** Android IPC deadlines and RSSI timestamps include time spent in suspend. */
public final class BridgeClock {
    private static final java.lang.reflect.Method ANDROID_ELAPSED_NANOS;
    static {
        java.lang.reflect.Method clock = null;
        try {
            clock = Class.forName("android.os.SystemClock").getMethod("elapsedRealtimeNanos");
        } catch (ClassNotFoundException desktop) {
            // Desktop hosts have no Android IPC deadlines to compare.
        } catch (NoSuchMethodException invalidAndroid) {
            throw new ExceptionInInitializerError(invalidAndroid);
        }
        ANDROID_ELAPSED_NANOS = clock;
    }
    private BridgeClock() { }
    public static long elapsedRealtimeNanos() {
        if (ANDROID_ELAPSED_NANOS == null) return System.nanoTime();
        try { return (Long) ANDROID_ELAPSED_NANOS.invoke(null); }
        catch (ReflectiveOperationException unavailable) { throw new IllegalStateException(unavailable); }
    }
    public static long elapsedRealtime() { return elapsedRealtimeNanos() / 1_000_000; }
    public static void sleep(long milliseconds) {
        long deadline = elapsedRealtime() + milliseconds;
        boolean interrupted = false;
        while (elapsedRealtime() < deadline) {
            try { Thread.sleep(deadline - elapsedRealtime()); }
            catch (InterruptedException signal) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}
