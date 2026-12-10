package android.os;

/**
 * Compile-only stub for Android framework {@code android.os.HwBinder}.
 * Resolved against the device's boot classpath at runtime inside {@code app_process}.
 * The constructor is a no-op so JVM unit tests can instantiate subclasses; every
 * method still throws.
 */
public abstract class HwBinder implements IHwBinder {
    public HwBinder() {
    }

    public static IHwBinder getService(String iface, String serviceName) throws RemoteException {
        throw new RuntimeException("Stub!");
    }

    public static IHwBinder getService(String iface, String serviceName, boolean retry) throws RemoteException {
        throw new RuntimeException("Stub!");
    }

    public static void configureRpcThreadpool(long maxThreads, boolean callerWillJoin) {
        throw new RuntimeException("Stub!");
    }

    public static void joinRpcThreadpool() {
        throw new RuntimeException("Stub!");
    }

    @Override
    public void transact(int code, HwParcel request, HwParcel reply, int flags) throws RemoteException {
        throw new RuntimeException("Stub!");
    }

    @Override
    public IHwInterface queryLocalInterface(String descriptor) {
        throw new RuntimeException("Stub!");
    }

    @Override
    public boolean linkToDeath(DeathRecipient recipient, long cookie) {
        throw new RuntimeException("Stub!");
    }

    @Override
    public boolean unlinkToDeath(DeathRecipient recipient) {
        throw new RuntimeException("Stub!");
    }

    public final void registerService(String serviceName) throws RemoteException {
        throw new RuntimeException("Stub!");
    }

    public abstract void onTransact(int code, HwParcel request, HwParcel reply, int flags) throws RemoteException;
}
