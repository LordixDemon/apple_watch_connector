package android.os;

/**
 * Compile-only stub for Android framework {@code android.os.IHwBinder}.
 * Resolved against the device's boot classpath at runtime inside {@code app_process}.
 */
public interface IHwBinder {
    interface DeathRecipient {
        void serviceDied(long cookie);
    }

    void transact(int code, HwParcel request, HwParcel reply, int flags) throws RemoteException;

    IHwInterface queryLocalInterface(String descriptor);

    boolean linkToDeath(DeathRecipient recipient, long cookie);

    boolean unlinkToDeath(DeathRecipient recipient);
}
