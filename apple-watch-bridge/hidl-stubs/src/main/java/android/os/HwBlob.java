package android.os;

/**
 * Compile-only stub for Android framework {@code android.os.HwBlob}.
 * Resolved against the device's boot classpath at runtime inside {@code app_process}.
 */
public class HwBlob {
    public HwBlob(int size) {
    }

    public final void putInt32(long offset, int x) {
        throw new RuntimeException("Stub!");
    }

    public final void putInt64(long offset, long x) {
        throw new RuntimeException("Stub!");
    }

    public final void putBool(long offset, boolean x) {
        throw new RuntimeException("Stub!");
    }

    public final void putInt8Array(long offset, byte[] x) {
        throw new RuntimeException("Stub!");
    }

    public final void putBlob(long offset, HwBlob blob) {
        throw new RuntimeException("Stub!");
    }
}
