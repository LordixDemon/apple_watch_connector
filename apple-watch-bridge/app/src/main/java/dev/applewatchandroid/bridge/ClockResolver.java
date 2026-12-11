package dev.applewatchandroid.bridge;

import android.content.*;
import android.os.*;

import java.util.*;

final class ClockResolver extends ContentResolver {
    private final IBinder broker;
    private final String sessionToken;
    private final Map<String, IContentProvider> providers = new HashMap<>();

    ClockResolver(Context owner, IBinder broker, String sessionToken) {
        super(owner);
        this.broker = broker;
        this.sessionToken = sessionToken;
    }

    protected synchronized IContentProvider acquireProvider(Context context, String name) {
        try {
            IContentProvider provider = providers.get(name);
            if (provider != null) return provider;
            Parcel request = Parcel.obtain(), reply = Parcel.obtain();
            try {
                request.writeString(sessionToken);
                request.writeString(name);
                if (!broker.transact(1, request, reply, 0))
                    throw new IllegalStateException("Provider acquisition rejected");
                reply.readException();
                IBinder remote = reply.readStrongBinder();
                provider =
                        (IContentProvider)
                                Class.forName("android.content.ContentProviderNative")
                                        .getDeclaredMethod("asInterface", IBinder.class)
                                        .invoke(null, remote);
                providers.put(name, provider);
                return provider;
            } finally {
                request.recycle();
                reply.recycle();
            }
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    protected IContentProvider acquireUnstableProvider(Context context, String name) {
        return acquireProvider(context, name);
    }

    public boolean releaseProvider(IContentProvider provider) {
        return true;
    }

    public boolean releaseUnstableProvider(IContentProvider provider) {
        return true;
    }

    public void unstableProviderDied(IContentProvider provider) {
        providers.values().removeIf(p -> p == provider);
    }
}
