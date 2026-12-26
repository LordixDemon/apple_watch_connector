package dev.applewatchandroid.bridge;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Platform ownership/SELinux-label hook invoked strictly from {@code :protocol-runtime}
 * after writing inbound WatchConnectivity resource files ({@code wc-resources/<pairId>/...})
 * so Android app-UID plugin services can read UID-0-written files without {@code EACCES}.
 */
final class WatchConnectivityResourceAccess {
    @FunctionalInterface
    interface Preparer {
        void prepare(Path appFiles, String pair, Path file) throws Exception;
    }

    // Desktop runs as the unprivileged session owner; Android installs its UID/SELinux preparer.
    private static volatile Preparer preparer = (appFiles, pair, file) -> { };

    private WatchConnectivityResourceAccess() {
    }

    static void installPlatformPreparer(Preparer platform) {
        preparer = Objects.requireNonNull(platform);
    }

    static void prepareWcResource(Path appFiles, String pair, Path file) throws Exception {
        NtkFacePayloadCodec.uuid(pair);
        if (appFiles == null || file == null) {
            return;
        }
        preparer.prepare(appFiles, pair, file);
    }
}
