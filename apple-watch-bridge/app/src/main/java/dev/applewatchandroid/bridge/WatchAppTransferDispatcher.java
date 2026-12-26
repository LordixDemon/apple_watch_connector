package dev.applewatchandroid.bridge;

import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.stream.Stream;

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

    private static final class Upload {
        final String pairId;
        final String epoch;
        final String uploadId;
        final long totalBytes;
        final String expectedSha256;
        final long createdMonoMs;
        final Path partialPath;
        final FileChannel channel;
        final MessageDigest sha256;
        long bytesWritten;

        Upload(
                String pairId,
                String epoch,
                String uploadId,
                long totalBytes,
                String expectedSha256,
                long createdMonoMs,
                Path partialPath,
                FileChannel channel,
                MessageDigest sha256) {
            this.pairId = pairId;
            this.epoch = epoch;
            this.uploadId = uploadId;
            this.totalBytes = totalBytes;
            this.expectedSha256 = expectedSha256;
            this.createdMonoMs = createdMonoMs;
            this.partialPath = partialPath;
            this.channel = channel;
            this.sha256 = sha256;
        }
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
            try {
                channel.close();
            } catch (IOException ignored) {
            }
            AppConduitInstallSession.deleteFileWindowsSafe(partialPath);
        }
    }

    private final Path stagingRoot;
    private final SessionContext session;
    private final CommandSender commandSender;
    private final LongSupplier monoClock;
    private final LongSupplier wallClock;
    private final Supplier<Bundle> bundleFactory;
    private final Map<String, Upload> uploads = new HashMap<>();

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
        this.stagingRoot = Objects.requireNonNull(stagingRoot, "Missing stagingRoot");
        this.session = Objects.requireNonNull(session, "Missing session");
        this.commandSender = Objects.requireNonNull(commandSender, "Missing commandSender");
        this.monoClock = Objects.requireNonNull(monoClock, "Missing monoClock");
        this.wallClock = Objects.requireNonNull(wallClock, "Missing wallClock");
        this.bundleFactory = Objects.requireNonNull(bundleFactory, "Missing bundleFactory");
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
            expireQuietly();
            String uploadId = requireLowercaseUuid(data, "uploadId");
            discardUpload(uploadId);
            return reply(requestId, "CANCELLED");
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
        expireQuietly();
        String pairId = requireActivePair(data);
        String epoch = requireActiveEpoch(data);
        long totalBytes = requireLongArg(data, "totalBytes");
        String sha256Hex = requireSha256(data, "sha256");
        if (totalBytes < 22L || totalBytes > MAX_IPA_BYTES) {
            throw new IllegalArgumentException("Watch app package size out of bounds");
        }
        String uploadId = requireLowercaseUuidValue(requestId);
        synchronized (uploads) {
            if (uploads.size() >= MAX_CONCURRENT_UPLOADS) {
                throw new IllegalArgumentException("Concurrent Watch app upload limit reached");
            }
            Path partialPath = null;
            FileChannel channel = null;
            try {
                ensurePrivateStagingDir();
                partialPath = stagingRoot.resolve(uploadId + ".partial");
                if (Files.isSymbolicLink(partialPath)) {
                    throw new IOException("Staging file path must not be a symlink");
                }
                DurableFileIo.createPrivateFile(partialPath);
                channel = FileChannel.open(partialPath, StandardOpenOption.WRITE);
                MessageDigest digest = sha256Digest();
                Upload upload = new Upload(
                        pairId,
                        epoch,
                        uploadId,
                        totalBytes,
                        sha256Hex,
                        monoClock.getAsLong(),
                        partialPath,
                        channel,
                        digest);
                uploads.put(uploadId, upload);
                channel = null;
                Bundle out = reply(requestId, "UPLOADING");
                out.putString("uploadId", uploadId);
                out.putLong("byteOffset", 0L);
                out.putLong("totalBytes", totalBytes);
                return out;
            } catch (IOException ioError) {
                if (channel != null) {
                    try {
                        channel.close();
                    } catch (IOException ignored) {
                    }
                }
                AppConduitInstallSession.deleteFileWindowsSafe(partialPath);
                throw new IllegalArgumentException("Unable to stage Watch app upload", ioError);
            }
        }
    }

    private Bundle appendUpload(Bundle data, String requestId) {
        expireQuietly();
        String pairId = requireActivePair(data);
        String epoch = requireActiveEpoch(data);
        String uploadId = requireLowercaseUuid(data, "uploadId");
        long byteOffset = requireLongArg(data, "byteOffset");
        byte[] chunk = data.getByteArray("chunk");
        if (chunk == null || chunk.length < 1 || chunk.length > CHUNK_BYTES) {
            throw new IllegalArgumentException("Invalid Watch app upload chunk size");
        }
        synchronized (uploads) {
            Upload upload = uploads.get(uploadId);
            if (upload == null || !upload.pairId.equals(pairId) || !upload.epoch.equals(epoch)) {
                throw new IllegalArgumentException("Expired or unknown Watch app upload");
            }
            if (byteOffset != upload.bytesWritten || byteOffset > upload.totalBytes - chunk.length) {
                throw new IllegalArgumentException("Out-of-order or oversized Watch app upload chunk");
            }
            try {
                ByteBuffer buf = ByteBuffer.wrap(chunk);
                while (buf.hasRemaining()) {
                    upload.channel.write(buf);
                }
                upload.sha256.update(chunk, 0, chunk.length);
                upload.bytesWritten += chunk.length;
                Bundle out = reply(requestId, "UPLOADING");
                out.putString("uploadId", uploadId);
                out.putLong("byteOffset", upload.bytesWritten);
                out.putLong("totalBytes", upload.totalBytes);
                return out;
            } catch (IOException ioError) {
                discardUploadLocked(uploadId);
                throw new IllegalArgumentException("Failed writing Watch app upload chunk", ioError);
            }
        }
    }

    /**
     * Synchronously validates and detaches the finished upload on the main Looper so the
     * heavy {@code fsync} + {@link WatchAppPackageValidator#inspect} + atomic rename work
     * executes safely on {@link CompanionBridgeService}'s background executor.
     */
    DetachedUpload detachForFinish(Bundle data, String requestId) {
        expireQuietly();
        String pairId = requireActivePair(data);
        String epoch = requireActiveEpoch(data);
        String uploadId = requireLowercaseUuid(data, "uploadId");
        String sha256Hex = requireSha256(data, "sha256");
        synchronized (uploads) {
            Upload upload = uploads.remove(uploadId);
            if (upload == null || !upload.pairId.equals(pairId) || !upload.epoch.equals(epoch)) {
                if (upload != null) {
                    closeAndDeleteUpload(upload);
                }
                throw new IllegalArgumentException("Expired or unknown Watch app upload");
            }
            if (upload.bytesWritten != upload.totalBytes || !upload.expectedSha256.equals(sha256Hex)) {
                closeAndDeleteUpload(upload);
                throw new IllegalArgumentException("Incomplete or mismatched Watch app upload");
            }
            Path readyPath = stagingRoot.resolve(uploadId + ".ipa");
            return new DetachedUpload(
                    upload.pairId,
                    upload.epoch,
                    upload.uploadId,
                    requestId,
                    upload.totalBytes,
                    upload.expectedSha256,
                    upload.partialPath,
                    readyPath,
                    upload.channel,
                    upload.sha256);
        }
    }

    /** Runs on {@code appInstallFinishExecutor}: fsync, SHA-256 verify, package inspect, atomic move, queue. */
    Bundle completeDetachedFinish(DetachedUpload detached) {
        Objects.requireNonNull(detached, "Missing detached upload");
        boolean moved = false;
        boolean queued = false;
        try {
            detached.channel.force(true);
            detached.channel.close();

            String actualSha256 = toLowerHex(detached.sha256.digest());
            if (!detached.expectedSha256.equals(actualSha256)) {
                Bundle rejected = reply(detached.requestId, "REJECTED");
                rejected.putString("errorCode", "SHA256_MISMATCH");
                rejected.putString("detail", "Uploaded package SHA-256 digest mismatch");
                return rejected;
            }

            String observedUdid = session.observedWatchUdid();
            WatchAppPackageValidator.InspectionResult inspection;
            try {
                inspection = WatchAppPackageValidator.inspect(
                        detached.partialPath, observedUdid, wallClock.getAsLong());
            } catch (WatchAppPackageValidator.ValidationException invalid) {
                Bundle rejected = reply(detached.requestId, "REJECTED");
                rejected.putString("errorCode", invalid.errorCode);
                rejected.putString("detail", safeDetail(invalid.getMessage()));
                return rejected;
            }

            if (Files.isSymbolicLink(detached.readyPath)) {
                throw new IOException("Staged destination path must not be a symlink");
            }
            DurableFileIo.atomicMove(detached.partialPath, detached.readyPath, true);
            moved = true;
            DurableFileIo.syncDirectory(stagingRoot);

            String command = WatchAppInstallCodec.installAppCommand(detached.uploadId, detached.expectedSha256);
            queued = commandSender.send(
                    command, UUID.fromString(detached.requestId), UUID.fromString(detached.epoch));
            if (!queued) {
                AppConduitInstallSession.deleteFileWindowsSafe(detached.readyPath);
                return reply(detached.requestId, "UNAVAILABLE");
            }
            Bundle out = reply(detached.requestId, "QUEUED");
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
        } catch (IOException | RuntimeException failure) {
            Bundle rejected = reply(detached.requestId, "REJECTED");
            rejected.putString("errorCode", "STAGING_FAILED");
            rejected.putString("detail", safeDetail(failure.getMessage()));
            return rejected;
        } finally {
            try {
                detached.channel.close();
            } catch (IOException ignored) {
            }
            if (!moved) {
                AppConduitInstallSession.deleteFileWindowsSafe(detached.partialPath);
            } else if (!queued) {
                AppConduitInstallSession.deleteFileWindowsSafe(detached.readyPath);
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
            expireQuietly();
            requireActivePair(data);
            String epoch = requireActiveEpoch(data);
            String expectedSha256 = requireSha256(data, "sha256");
            if (raw == null || raw.length == 0 || raw.length > MAX_PROFILE_BYTES) {
                throw new IllegalArgumentException("Invalid provisioning profile payload size");
            }
            copy = raw.clone();
            String tokenUuid = requireLowercaseUuidValue(requestId);
            String actualSha256 = toLowerHex(sha256Digest().digest(copy));
            if (!expectedSha256.equals(actualSha256)) {
                Bundle rejected = reply(requestId, "REJECTED");
                rejected.putString("errorCode", "SHA256_MISMATCH");
                rejected.putString("detail", "Provisioning profile digest mismatch");
                return rejected;
            }
            try {
                WatchAppInstallCodec.inspectMobileProvision(
                        copy, session.observedWatchUdid(), wallClock.getAsLong());
            } catch (IllegalArgumentException invalidProfile) {
                Bundle rejected = reply(requestId, "REJECTED");
                rejected.putString("errorCode", "INVALID_PROFILE");
                rejected.putString("detail", safeDetail(invalidProfile.getMessage()));
                return rejected;
            }
            ensurePrivateStagingDir();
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
                AppConduitInstallSession.deleteFileWindowsSafe(readyPath);
            }
            return reply(requestId, queued ? "QUEUED" : "UNAVAILABLE");
        } catch (IOException failure) {
            throw new IllegalArgumentException("Failed to stage provisioning profile", failure);
        } finally {
            if (copy != null) {
                Arrays.fill(copy, (byte) 0);
            }
            if (raw != null) {
                Arrays.fill(raw, (byte) 0);
            }
            if (data != null) {
                data.remove("profileBytes");
            }
            if (!moved) {
                AppConduitInstallSession.deleteFileWindowsSafe(tempPath);
            } else if (!queued) {
                AppConduitInstallSession.deleteFileWindowsSafe(readyPath);
            }
        }
    }

    private void ensurePrivateStagingDir() throws IOException {
        if (Files.isSymbolicLink(stagingRoot)) {
            throw new IOException("Staging directory must not be a symlink");
        }
        if (!Files.exists(stagingRoot, LinkOption.NOFOLLOW_LINKS)) {
            DurableFileIo.createPrivateDirectory(stagingRoot);
        } else if (!Files.isDirectory(stagingRoot, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Staging path is not a directory");
        }
    }

    private void expireQuietly() {
        long nowMono = monoClock.getAsLong();
        long nowWall = wallClock.getAsLong();
        synchronized (uploads) {
            List<String> ids = new ArrayList<>(uploads.keySet());
            for (String id : ids) {
                Upload u = uploads.get(id);
                if (u != null && nowMono - u.createdMonoMs >= UPLOAD_TTL_MS) {
                    discardUploadLocked(id);
                }
            }
        }
        if (Files.isSymbolicLink(stagingRoot) || !Files.isDirectory(stagingRoot, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> listing = Files.list(stagingRoot)) {
            List<Path> entries = new ArrayList<>();
            listing.forEach(entries::add);
            for (Path entry : entries) {
                if (Files.isSymbolicLink(entry) || !Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                String name = entry.getFileName().toString();
                if (name.matches("[0-9a-f-]{36}\\.(ipa|partial|mobileprovision)")
                        || name.matches("\\.[0-9a-f-]{36}\\.mobileprovision\\.tmp")) {
                    long modified = Files.getLastModifiedTime(entry, LinkOption.NOFOLLOW_LINKS).toMillis();
                    if (nowWall - modified > UPLOAD_TTL_MS) {
                        AppConduitInstallSession.deleteFileWindowsSafe(entry);
                    }
                }
            }
        } catch (IOException ignored) {
        }
    }

    private void discardUpload(String uploadId) {
        synchronized (uploads) {
            discardUploadLocked(uploadId);
        }
    }

    private void discardUploadLocked(String uploadId) {
        Upload upload = uploads.remove(uploadId);
        if (upload != null) {
            closeAndDeleteUpload(upload);
        }
    }

    private static void closeAndDeleteUpload(Upload upload) {
        try {
            upload.channel.close();
        } catch (IOException ignored) {
        }
        AppConduitInstallSession.deleteFileWindowsSafe(upload.partialPath);
    }

    /** Null-safe, symlink-safe, Windows-safe cleanup of {@code <filesDir>/app-install-staging/}. */
    static void clearAll(Path filesDir) {
        if (filesDir == null) {
            return;
        }
        Path staging = filesDir.resolve(STAGING_DIR_NAME);
        if (Files.isSymbolicLink(staging) || !Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (!Files.isDirectory(staging, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            Path realFiles = filesDir.toRealPath();
            Path realStaging = staging.toRealPath();
            if (!realFiles.equals(realStaging.getParent())) {
                return;
            }
            try (Stream<Path> listing = Files.list(realStaging)) {
                List<Path> entries = new ArrayList<>();
                listing.forEach(entries::add);
                for (Path entry : entries) {
                    if (Files.isSymbolicLink(entry)) {
                        continue;
                    }
                    if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                        File f = entry.toFile();
                        f.setWritable(true);
                        Files.deleteIfExists(entry);
                    }
                }
            }
            Files.deleteIfExists(realStaging);
        } catch (IOException | SecurityException ignored) {
        }
    }

    @Override
    public void close() {
        synchronized (uploads) {
            List<String> ids = new ArrayList<>(uploads.keySet());
            for (String id : ids) {
                discardUploadLocked(id);
            }
            uploads.clear();
        }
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

    @SuppressWarnings("deprecation")
    private static long requireLongArg(Bundle data, String key) {
        Object raw = data.get(key);
        if (raw instanceof Long l) {
            return l;
        }
        if (raw instanceof Integer i) {
            return i.longValue();
        }
        throw new IllegalArgumentException("Missing long argument: " + key);
    }

    private Bundle reply(String requestId, String status) {
        Bundle out = bundleFactory.get();
        out.putInt("version", 1);
        out.putString("requestId", requestId);
        out.putString("status", status);
        return out;
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    private static String toLowerHex(byte[] bytes) {
        char[] hex = new char[bytes.length * 2];
        final char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            hex[i * 2] = digits[v >>> 4];
            hex[i * 2 + 1] = digits[v & 0x0F];
        }
        return new String(hex);
    }

    private static String safeDetail(String raw) {
        String clean = AppSyncConduitCodec.sanitizeOptional(raw, 256);
        return clean != null ? clean : "Validation failed";
    }
}
