package dev.applewatchandroid.bridge;

import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Memory-safe staged-file transfer manager for WatchKit {@code .ipa} packages ({@code <= 128 MiB})
 * and {@code .mobileprovision} profiles ({@code <= 128 KiB}) over chunked 64 KiB Android Binder IPC.
 *
 * <p>Uses {@code long} {@code byteOffset}/{@code totalBytes}, computes SHA-256 incrementally on
 * every sequential chunk, detaches uploads on the main Looper before handing off {@code fsync} +
 * {@link WatchAppPackageValidator#inspect} + atomic move + command enqueue to
 * {@link CompanionBridgeService}'s dedicated background executor, and never sets DOS read-only
 * flags so staged files always clean up cleanly.</p>
 */
final class WatchAppTransferDispatcher implements AutoCloseable {
    static final String STAGING_DIR_NAME = "app-install-staging";
    static final int CHUNK_BYTES = 64 * 1024;
    static final long MAX_IPA_BYTES = WatchAppPackageValidator.MAX_COMPRESSED_IPA_BYTES;
    static final int MAX_PROFILE_BYTES = AppSyncConduitCodec.MAX_PROFILE_BYTES;
    static final long UPLOAD_TTL_MS = 30L * 60L * 1000L;
    static final int MAX_CONCURRENT_UPLOADS = 2;

    @FunctionalInterface
    interface CommandSender {
        boolean send(String command, UUID requestId, UUID expectedEpoch);
    }

    interface SessionContext {
        boolean isConnected();
        String currentPairing();
        UUID readyEpoch();
        String observedWatchUdid();
    }

    static final class DetachedUpload {
        final String pairId;
        final String epoch;
        final String uploadId;
        final String requestId;
        final long totalBytes;
        final String expectedSha256;
        final Path partialPath;
        final Path readyPath;
        final FileChannel channel;
        final MessageDigest sha256;

        DetachedUpload(
                String pairId,
                String epoch,
                String uploadId,
                String requestId,
                long totalBytes,
                String expectedSha256,
                Path partialPath,
                Path readyPath,
                FileChannel channel,
                MessageDigest sha256) {
            this.pairId = pairId;
            this.epoch = epoch;
            this.uploadId = uploadId;
            this.requestId = requestId;
            this.totalBytes = totalBytes;
            this.expectedSha256 = expectedSha256;
            this.partialPath = partialPath;
            this.readyPath = readyPath;
            this.channel = channel;
            this.sha256 = sha256;
        }

        void discardQuietly() {
            StagedChunkUploadStore.closeChannelQuietly(channel);
            DurableFileIo.deleteRegularFileWindowsSafe(partialPath);
        }
    }

    private final StagedChunkUploadStore store;
    private final SessionContext session;
    private final CommandSender commandSender;
    private final LongSupplier wallClock;
    private final Supplier<Bundle> bundleFactory;

    WatchAppTransferDispatcher(Context context) {
        this(
                context.getFilesDir().toPath().resolve(STAGING_DIR_NAME),
                defaultSessionContext(),
                OperationalWatchService::sendCommand,
                SystemClock::elapsedRealtime,
                System::currentTimeMillis,
                Bundle::new);
    }

    WatchAppTransferDispatcher(
            Path stagingRoot,
            SessionContext session,
            CommandSender commandSender,
            LongSupplier monoClock,
            LongSupplier wallClock,
            Supplier<Bundle> bundleFactory) {
        this.store = new StagedChunkUploadStore(
                stagingRoot,
                monoClock,
                wallClock,
                MAX_CONCURRENT_UPLOADS,
                UPLOAD_TTL_MS,
                WatchAppTransferDispatcher::isStaleStagingFileName);
        this.session = Objects.requireNonNull(session, "Missing session");
        this.commandSender = Objects.requireNonNull(commandSender, "Missing commandSender");
        this.wallClock = Objects.requireNonNull(wallClock, "Missing wallClock");
        this.bundleFactory = Objects.requireNonNull(bundleFactory, "Missing bundleFactory");
    }

    private static boolean isStaleStagingFileName(String name) {
        return name.matches("[0-9a-f-]{36}\\.(ipa|partial|mobileprovision)")
                || name.matches("\\.[0-9a-f-]{36}\\.mobileprovision\\.tmp");
    }

    private static SessionContext defaultSessionContext() {
        return new SessionContext() {
            @Override
            public boolean isConnected() {
                return BridgeIpcDispatcher.getInstance().isConnected();
            }

            @Override
            public String currentPairing() {
                return OperationalWatchService.currentPairing();
            }

            @Override
            public UUID readyEpoch() {
                return OperationalWatchService.readyEpoch();
            }

            @Override
            public String observedWatchUdid() {
                WatchHardwareProperties.Properties props =
                        BridgeIpcDispatcher.getInstance().watchDeviceProperties();
                return props == null ? null : props.udid();
            }
        };
    }

    Bundle handleSync(String method, Bundle data, String requestId) {
        if ("cancelWatchAppUpload".equals(method)) {
            store.expireQuietly();
            String uploadId = requireLowercaseUuid(data, "uploadId");
            store.discard(uploadId);
            return CompanionIpcSupport.response(bundleFactory, requestId, "CANCELLED");
        }
        if ("beginWatchAppUpload".equals(method)) {
            return beginUpload(data, requestId);
        }
        if ("appendWatchAppUpload".equals(method)) {
            return appendUpload(data, requestId);
        }
        if ("installWatchProfile".equals(method)) {
            return installProfile(data, requestId);
        }
        return null;
    }

    private Bundle beginUpload(Bundle data, String requestId) {
        store.expireQuietly();
        String pairId = requireActivePair(data);
        String epoch = requireActiveEpoch(data);
        long totalBytes = requireLongArg(data, "totalBytes");
        String sha256Hex = requireSha256(data, "sha256");
        if (totalBytes < 22L || totalBytes > MAX_IPA_BYTES) {
            throw new IllegalArgumentException("Watch app package size out of bounds");
        }
        String uploadId = requireLowercaseUuidValue(requestId);
        try {
            store.begin(pairId, epoch, uploadId, totalBytes, sha256Hex);
            Bundle out = CompanionIpcSupport.response(bundleFactory, requestId, "UPLOADING");
            out.putString("uploadId", uploadId);
            out.putLong("byteOffset", 0L);
            out.putLong("totalBytes", totalBytes);
            return out;
        } catch (StagedChunkUploadStore.StagingException err) {
            if (err.error == StagedChunkUploadStore.StagingError.TOO_MANY_UPLOADS) {
                throw new IllegalArgumentException("Concurrent Watch app upload limit reached");
            }
            if (err.error == StagedChunkUploadStore.StagingError.DUPLICATE_UPLOAD_ID) {
                throw new IllegalArgumentException("Duplicate Watch app upload ID");
            }
            throw new IllegalArgumentException("Unable to stage Watch app upload", err.getCause());
        }
    }

    private Bundle appendUpload(Bundle data, String requestId) {
        store.expireQuietly();
        String pairId = requireActivePair(data);
        String epoch = requireActiveEpoch(data);
        String uploadId = requireLowercaseUuid(data, "uploadId");
        long byteOffset = requireLongArg(data, "byteOffset");
        byte[] chunk = data.getByteArray("chunk");
        if (chunk == null || chunk.length < 1 || chunk.length > CHUNK_BYTES) {
            throw new IllegalArgumentException("Invalid Watch app upload chunk size");
        }
        try {
            StagedChunkUploadStore.AppendProgress progress =
                    store.append(pairId, epoch, uploadId, byteOffset, chunk);
            Bundle out = CompanionIpcSupport.response(bundleFactory, requestId, "UPLOADING");
            out.putString("uploadId", uploadId);
            out.putLong("byteOffset", progress.byteOffset());
            out.putLong("totalBytes", progress.totalBytes());
            return out;
        } catch (StagedChunkUploadStore.StagingException err) {
            if (err.error == StagedChunkUploadStore.StagingError.UPLOAD_NOT_FOUND) {
                throw new IllegalArgumentException("Expired or unknown Watch app upload");
            }
            if (err.error == StagedChunkUploadStore.StagingError.OFFSET_MISMATCH
                    || err.error == StagedChunkUploadStore.StagingError.OVERSIZED) {
                throw new IllegalArgumentException("Out-of-order or oversized Watch app upload chunk");
            }
            throw new IllegalArgumentException("Failed writing Watch app upload chunk", err.getCause());
        }
    }

    /**
     * Synchronously validates and detaches the finished upload on the main Looper so the
     * heavy {@code fsync} + {@link WatchAppPackageValidator#inspect} + atomic rename work
     * executes safely on {@link CompanionBridgeService}'s background executor.
     */
    DetachedUpload detachForFinish(Bundle data, String requestId) {
        store.expireQuietly();
        String pairId = requireActivePair(data);
        String epoch = requireActiveEpoch(data);
        String uploadId = requireLowercaseUuid(data, "uploadId");
        String sha256Hex = requireSha256(data, "sha256");
        try {
            StagedChunkUploadStore.DetachedEntry entry =
                    store.detach(pairId, epoch, uploadId, sha256Hex, ".ipa");
            return new DetachedUpload(
                    entry.pairId,
                    entry.epoch,
                    entry.uploadId,
                    requestId,
                    entry.totalBytes,
                    entry.expectedSha256,
                    entry.partialPath,
                    entry.readyPath,
                    entry.channel,
                    entry.sha256);
        } catch (StagedChunkUploadStore.StagingException err) {
            if (err.error == StagedChunkUploadStore.StagingError.UPLOAD_NOT_FOUND) {
                throw new IllegalArgumentException("Expired or unknown Watch app upload");
            }
            throw new IllegalArgumentException("Incomplete or mismatched Watch app upload");
        }
    }

    /** Runs on {@code appInstallFinishExecutor}: fsync, SHA-256 verify, package inspect, atomic move, queue. */
    Bundle completeDetachedFinish(DetachedUpload detached) {
        Objects.requireNonNull(detached, "Missing detached upload");
        boolean moved = false;
        boolean queued = false;
        try {
            if (!StagedChunkUploadStore.flushAndVerifySha256(
                    detached.channel, detached.sha256, detached.expectedSha256)) {
                return rejected(detached.requestId, "SHA256_MISMATCH", "Uploaded package SHA-256 digest mismatch");
            }

            String observedUdid = session.observedWatchUdid();
            WatchAppPackageValidator.InspectionResult inspection;
            try {
                inspection = WatchAppPackageValidator.inspect(
                        detached.partialPath, observedUdid, wallClock.getAsLong());
            } catch (WatchAppPackageValidator.ValidationException invalid) {
                return rejected(detached.requestId, invalid.errorCode, safeDetail(invalid.getMessage()));
            }

            StagedChunkUploadStore.promoteAtomically(
                    detached.partialPath, detached.readyPath, store.stagingRoot());
            moved = true;

            String command = WatchAppInstallCodec.installAppCommand(detached.uploadId, detached.expectedSha256);
            queued = commandSender.send(
                    command, UUID.fromString(detached.requestId), UUID.fromString(detached.epoch));
            if (!queued) {
                DurableFileIo.deleteRegularFileWindowsSafe(detached.readyPath);
                return CompanionIpcSupport.response(bundleFactory, detached.requestId, "UNAVAILABLE");
            }
            Bundle out = CompanionIpcSupport.response(bundleFactory, detached.requestId, "QUEUED");
            out.putString("uploadId", detached.uploadId);
            out.putString("bundleId", inspection.bundleId());
            if (inspection.displayName() != null) {
                out.putString("displayName", inspection.displayName());
            }
            if (inspection.shortVersion() != null) {
                out.putString("shortVersion", inspection.shortVersion());
            }
            out.putString("profileUdidStatus", inspection.profileUdidStatus().name());
            return out;
        } catch (StagedChunkUploadStore.StagingException | IOException | RuntimeException failure) {
            return rejected(detached.requestId, "STAGING_FAILED", safeDetail(failure.getMessage()));
        } finally {
            StagedChunkUploadStore.closeChannelQuietly(detached.channel);
            if (!moved) {
                DurableFileIo.deleteRegularFileWindowsSafe(detached.partialPath);
            } else if (!queued) {
                DurableFileIo.deleteRegularFileWindowsSafe(detached.readyPath);
            }
        }
    }

    private Bundle installProfile(Bundle data, String requestId) {
        byte[] raw = data != null ? data.getByteArray("profileBytes") : null;
        byte[] copy = null;
        Path tempPath = null;
        Path readyPath = null;
        boolean moved = false;
        boolean queued = false;
        try {
            store.expireQuietly();
            requireActivePair(data);
            String epoch = requireActiveEpoch(data);
            String expectedSha256 = requireSha256(data, "sha256");
            if (raw == null || raw.length == 0 || raw.length > MAX_PROFILE_BYTES) {
                throw new IllegalArgumentException("Invalid provisioning profile payload size");
            }
            copy = raw.clone();
            String tokenUuid = requireLowercaseUuidValue(requestId);
            String actualSha256 = DurableFileIo.computeBytesSha256Hex(copy);
            if (!expectedSha256.equals(actualSha256)) {
                return rejected(requestId, "SHA256_MISMATCH", "Provisioning profile digest mismatch");
            }
            try {
                WatchAppInstallCodec.inspectMobileProvision(
                        copy, session.observedWatchUdid(), wallClock.getAsLong());
            } catch (IllegalArgumentException invalidProfile) {
                return rejected(requestId, "INVALID_PROFILE", safeDetail(invalidProfile.getMessage()));
            }
            store.ensurePrivateStagingDir();
            Path stagingRoot = store.stagingRoot();
            tempPath = stagingRoot.resolve("." + tokenUuid + ".mobileprovision.tmp");
            readyPath = stagingRoot.resolve(tokenUuid + ".mobileprovision");
            if (Files.isSymbolicLink(tempPath) || Files.isSymbolicLink(readyPath)) {
                throw new IOException("Profile staging path must not be a symlink");
            }
            DurableFileIo.createPrivateFile(tempPath);
            try (FileChannel ch = FileChannel.open(tempPath, StandardOpenOption.WRITE)) {
                ByteBuffer buf = ByteBuffer.wrap(copy);
                while (buf.hasRemaining()) {
                    ch.write(buf);
                }
                ch.force(true);
            }
            DurableFileIo.atomicMove(tempPath, readyPath, true);
            moved = true;
            DurableFileIo.syncDirectory(stagingRoot);

            String cmd = WatchAppInstallCodec.installProfileCommand(tokenUuid, expectedSha256);
            queued = commandSender.send(cmd, UUID.fromString(requestId), UUID.fromString(epoch));
            if (!queued) {
                DurableFileIo.deleteRegularFileWindowsSafe(readyPath);
            }
            return CompanionIpcSupport.response(bundleFactory, requestId, queued ? "QUEUED" : "UNAVAILABLE");
        } catch (StagedChunkUploadStore.StagingException | IOException failure) {
            throw new IllegalArgumentException("Failed to stage provisioning profile", failure);
        } finally {
            BridgeCodecSupport.wipe(copy);
            BridgeCodecSupport.wipe(raw);
            if (data != null) {
                data.remove("profileBytes");
            }
            if (!moved) {
                DurableFileIo.deleteRegularFileWindowsSafe(tempPath);
            } else if (!queued) {
                DurableFileIo.deleteRegularFileWindowsSafe(readyPath);
            }
        }
    }

    /** Null-safe, symlink-safe, Windows-safe cleanup of {@code <filesDir>/app-install-staging/}. */
    static void clearAll(Path filesDir) {
        StagedChunkUploadStore.clearAll(filesDir, STAGING_DIR_NAME);
    }

    @Override
    public void close() {
        store.close();
    }

    private String requireActivePair(Bundle data) {
        String pairId = requireLowercaseUuid(data, "pairId");
        String current = session.currentPairing();
        if (!session.isConnected() || current == null || !current.equalsIgnoreCase(pairId)) {
            throw new IllegalArgumentException("Watch connection changed");
        }
        return pairId;
    }

    private String requireActiveEpoch(Bundle data) {
        String epoch = requireLowercaseUuid(data, "epoch");
        UUID active = session.readyEpoch();
        if (!session.isConnected() || active == null || !active.toString().equalsIgnoreCase(epoch)) {
            throw new IllegalArgumentException("Watch session epoch changed");
        }
        return epoch;
    }

    private static String requireLowercaseUuid(Bundle data, String key) {
        return requireLowercaseUuidValue(data.getString(key));
    }

    private static String requireLowercaseUuidValue(String value) {
        if (!WatchAppInstallCodec.isLowercaseCanonicalUuid(value)) {
            throw new IllegalArgumentException("Invalid lowercase canonical UUID");
        }
        return value;
    }

    private static String requireSha256(Bundle data, String key) {
        String value = data.getString(key);
        if (!WatchAppInstallCodec.isLowercaseSha256Hex(value)) {
            throw new IllegalArgumentException("Invalid SHA-256 hex");
        }
        return value;
    }

    private static long requireLongArg(Bundle data, String key) {
        Long value = CompanionIpcSupport.readOptionalLongArg(data, key);
        if (value == null) {
            throw new IllegalArgumentException("Missing long argument: " + key);
        }
        return value.longValue();
    }

    private Bundle rejected(String requestId, String errorCode, String detail) {
        Bundle rejected = CompanionIpcSupport.response(bundleFactory, requestId, "REJECTED");
        rejected.putString("errorCode", errorCode);
        rejected.putString("detail", detail);
        return rejected;
    }

    private static String safeDetail(String raw) {
        String clean = AppSyncConduitCodec.sanitizeOptional(raw, 256);
        return clean != null ? clean : "Validation failed";
    }
}
