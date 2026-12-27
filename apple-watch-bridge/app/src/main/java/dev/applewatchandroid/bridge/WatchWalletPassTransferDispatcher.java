package dev.applewatchandroid.bridge;

import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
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
 * Memory-safe staged-file transfer manager for Apple Wallet {@code .pkpass} bundles
 * ({@code <= 8 MiB}) over chunked 64 KiB Android Binder IPC.
 *
 * <p>Uses {@code long} {@code byteOffset}/{@code totalBytes}, computes SHA-256 incrementally on
 * every sequential chunk, wipes incoming {@code chunk} {@code byte[]} in {@code finally}, detaches
 * finished uploads on the main Looper before running {@code fsync} +
 * {@link WatchWalletPassPackage#inspectFile} + atomic rename + {@code WATCH_WALLET_ADD} enqueue on
 * a background executor, and reuses the exact incoming Binder {@code requestId} UUID for 1:1
 * operation correlation. Strictly Android API 33 compatible.</p>
 */
final class WatchWalletPassTransferDispatcher implements AutoCloseable {
    static final String STAGING_DIR_NAME = "wallet-pass-staging";
    static final int CHUNK_BYTES = 64 * 1024;
    static final long MAX_PKPASS_BYTES = WatchWalletPassPackage.MAX_PKPASS_BYTES;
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
            DurableFileIo.deleteRegularFileWindowsSafe(partialPath);
        }
    }

    record DetachResult(DetachedUpload detached, Bundle errorResponse) {
    }

    private final Path stagingRoot;
    private final SessionContext session;
    private final CommandSender commandSender;
    private final LongSupplier monoClock;
    private final LongSupplier wallClock;
    private final Supplier<Bundle> bundleFactory;
    private final Map<String, Upload> uploads = new HashMap<>();

    WatchWalletPassTransferDispatcher(Context context) {
        this(
                context.getFilesDir().toPath().resolve(STAGING_DIR_NAME),
                defaultSessionContext(),
                OperationalWatchService::sendCommand,
                SystemClock::elapsedRealtime,
                System::currentTimeMillis,
                Bundle::new);
    }

    WatchWalletPassTransferDispatcher(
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
        };
    }

    Bundle handleSync(String method, Bundle data, String requestId) {
        if ("beginWatchWalletPassUpload".equals(method)) {
            return beginUpload(data, requestId);
        }
        if ("appendWatchWalletPassUpload".equals(method)) {
            return appendUpload(data, requestId);
        }
        if ("cancelWatchWalletPassUpload".equals(method)) {
            return cancelUpload(data, requestId);
        }
        return null;
    }

    private Bundle beginUpload(Bundle data, String requestId) {
        expireQuietly();
        Bundle sessionErr = validateRequiredActiveSession(data, requestId);
        if (sessionErr != null) {
            return sessionErr;
        }
        String pairId = data.getString("pairId");
        String epoch = data.getString("epoch");
        Long totalBytes = readOptionalLongArg(data, "totalBytes");
        if (totalBytes == null) {
            return errorReply(requestId, "REJECTED", "INVALID_ARGUMENT");
        }
        if (totalBytes.longValue() <= 0L) {
            return errorReply(requestId, "REJECTED", "EMPTY_FILE");
        }
        if (totalBytes.longValue() > MAX_PKPASS_BYTES) {
            return errorReply(requestId, "REJECTED", "OVERSIZED");
        }
        String sha256Hex = data.getString("sha256");
        if (!BridgeCodecSupport.isLowercaseSha256Hex(sha256Hex)) {
            return errorReply(requestId, "REJECTED", "INVALID_ARGUMENT");
        }
        if (!BridgeCodecSupport.isLowercaseCanonicalUuid(requestId)) {
            return errorReply(requestId, "REJECTED", "INVALID_ARGUMENT");
        }
        String uploadId = requestId;
        synchronized (uploads) {
            if (uploads.containsKey(uploadId)) {
                return errorReply(requestId, "REJECTED", "INVALID_ARGUMENT");
            }
            if (uploads.size() >= MAX_CONCURRENT_UPLOADS) {
                return errorReply(requestId, "REJECTED", "TOO_MANY_UPLOADS");
            }
            Path partialPath = null;
            FileChannel channel = null;
            try {
                if (Files.isSymbolicLink(stagingRoot)) {
                    return errorReply(requestId, "REJECTED", "SYMLINK_REJECTED");
                }
                ensurePrivateStagingDir();
                partialPath = stagingRoot.resolve(uploadId + ".partial");
                if (Files.isSymbolicLink(partialPath)) {
                    return errorReply(requestId, "REJECTED", "SYMLINK_REJECTED");
                }
                DurableFileIo.createPrivateFile(partialPath);
                channel = FileChannel.open(partialPath, StandardOpenOption.WRITE);
                MessageDigest digest = DurableFileIo.newSha256();
                Upload upload = new Upload(
                        pairId,
                        epoch,
                        uploadId,
                        totalBytes.longValue(),
                        sha256Hex,
                        monoClock.getAsLong(),
                        partialPath,
                        channel,
                        digest);
                uploads.put(uploadId, upload);
                channel = null;
                Bundle out = reply(requestId, "UPLOADING", true);
                out.putString("uploadId", uploadId);
                out.putLong("byteOffset", 0L);
                out.putLong("totalBytes", totalBytes.longValue());
                return out;
            } catch (IOException ioError) {
                if (channel != null) {
                    try {
                        channel.close();
                    } catch (IOException ignored) {
                    }
                }
                DurableFileIo.deleteRegularFileWindowsSafe(partialPath);
                return errorReply(requestId, "REJECTED", "STAGING_UNAVAILABLE");
            }
        }
    }

    private Bundle appendUpload(Bundle data, String requestId) {
        byte[] chunk = data != null ? data.getByteArray("chunk") : null;
        try {
            expireQuietly();
            Bundle sessionErr = validateRequiredActiveSession(data, requestId);
            if (sessionErr != null) {
                return sessionErr;
            }
            String pairId = data.getString("pairId");
            String epoch = data.getString("epoch");
            String uploadId = data.getString("uploadId");
            if (!BridgeCodecSupport.isLowercaseCanonicalUuid(uploadId)) {
                return errorReply(requestId, "REJECTED", "INVALID_ARGUMENT");
            }
            Long byteOffset = readOptionalLongArg(data, "byteOffset");
            if (byteOffset == null || byteOffset.longValue() < 0L) {
                return errorReply(requestId, "REJECTED", "INVALID_ARGUMENT");
            }
            if (chunk == null || chunk.length < 1 || chunk.length > CHUNK_BYTES) {
                return errorReply(requestId, "REJECTED", "INVALID_ARGUMENT");
            }
            synchronized (uploads) {
                Upload upload = uploads.get(uploadId);
                if (upload == null || !upload.pairId.equals(pairId) || !upload.epoch.equals(epoch)) {
                    return errorReply(requestId, "REJECTED", "UPLOAD_NOT_FOUND");
                }
                if (byteOffset.longValue() != upload.bytesWritten) {
                    return errorReply(requestId, "REJECTED", "OFFSET_MISMATCH");
                }
                if (byteOffset.longValue() > upload.totalBytes - chunk.length) {
                    return errorReply(requestId, "REJECTED", "OVERSIZED");
                }
                try {
                    ByteBuffer buf = ByteBuffer.wrap(chunk);
                    while (buf.hasRemaining()) {
                        upload.channel.write(buf);
                    }
                    upload.sha256.update(chunk, 0, chunk.length);
                    upload.bytesWritten += chunk.length;
                    Bundle out = reply(requestId, "UPLOADING", true);
                    out.putString("uploadId", uploadId);
                    out.putLong("byteOffset", upload.bytesWritten);
                    out.putLong("totalBytes", upload.totalBytes);
                    return out;
                } catch (IOException ioError) {
                    discardUploadLocked(uploadId);
                    return errorReply(requestId, "REJECTED", "STAGING_UNAVAILABLE");
                }
            }
        } finally {
            if (chunk != null) {
                Arrays.fill(chunk, (byte) 0);
            }
            if (data != null) {
                data.remove("chunk");
            }
        }
    }

    private Bundle cancelUpload(Bundle data, String requestId) {
        expireQuietly();
        if (data == null) {
            return errorReply(requestId, "REJECTED", "INVALID_ARGUMENT");
        }
        String uploadId = data.getString("uploadId");
        if (!BridgeCodecSupport.isLowercaseCanonicalUuid(uploadId)) {
            return errorReply(requestId, "REJECTED", "INVALID_ARGUMENT");
        }
        String optPair = data.getString("pairId");
        if (optPair != null && !BridgeCodecSupport.isCanonicalUuid(optPair)) {
            return errorReply(requestId, "REJECTED", "INVALID_ARGUMENT");
        }
        String optEpoch = data.getString("epoch");
        if (optEpoch != null && !BridgeCodecSupport.isCanonicalUuid(optEpoch)) {
            return errorReply(requestId, "REJECTED", "INVALID_ARGUMENT");
        }
        discardUpload(uploadId);
        Bundle out = reply(requestId, "CANCELLED", true);
        out.putString("uploadId", uploadId);
        return out;
    }

    DetachResult detachForFinish(Bundle data, String requestId) {
        expireQuietly();
        Bundle sessionErr = validateRequiredActiveSession(data, requestId);
        if (sessionErr != null) {
            return new DetachResult(null, sessionErr);
        }
        if (!BridgeCodecSupport.isCanonicalUuid(requestId)) {
            return new DetachResult(null, errorReply(requestId, "REJECTED", "INVALID_ARGUMENT"));
        }
        String pairId = data.getString("pairId");
        String epoch = data.getString("epoch");
        String uploadId = data.getString("uploadId");
        String sha256Hex = data.getString("sha256");
        if (!BridgeCodecSupport.isLowercaseCanonicalUuid(uploadId)
                || !BridgeCodecSupport.isLowercaseSha256Hex(sha256Hex)) {
            return new DetachResult(null, errorReply(requestId, "REJECTED", "INVALID_ARGUMENT"));
        }
        synchronized (uploads) {
            Upload upload = uploads.remove(uploadId);
            if (upload == null || !upload.pairId.equals(pairId) || !upload.epoch.equals(epoch)) {
                if (upload != null) {
                    closeAndDeleteUpload(upload);
                }
                return new DetachResult(null, errorReply(requestId, "REJECTED", "UPLOAD_NOT_FOUND"));
            }
            if (upload.bytesWritten != upload.totalBytes) {
                closeAndDeleteUpload(upload);
                return new DetachResult(null, errorReply(requestId, "REJECTED", "OFFSET_MISMATCH"));
            }
            if (!upload.expectedSha256.equals(sha256Hex)) {
                closeAndDeleteUpload(upload);
                return new DetachResult(null, errorReply(requestId, "REJECTED", "SHA256_MISMATCH"));
            }
            Path readyPath = stagingRoot.resolve(uploadId + ".pkpass");
            return new DetachResult(
                    new DetachedUpload(
                            upload.pairId,
                            upload.epoch,
                            upload.uploadId,
                            requestId,
                            upload.totalBytes,
                            upload.expectedSha256,
                            upload.partialPath,
                            readyPath,
                            upload.channel,
                            upload.sha256),
                    null);
        }
    }

    Bundle completeDetachedFinish(DetachedUpload detached) {
        Objects.requireNonNull(detached, "Missing detached wallet pass upload");
        boolean moved = false;
        boolean queued = false;
        try {
            detached.channel.force(true);
            detached.channel.close();

            String actualSha256 = DurableFileIo.toLowerHex(detached.sha256.digest());
            if (!detached.expectedSha256.equals(actualSha256)) {
                return errorReply(detached.requestId, "REJECTED", "SHA256_MISMATCH");
            }

            try (WatchWalletPassPackage.WireSyncInput ignored =
                         WatchWalletPassPackage.inspectFile(detached.partialPath, detached.expectedSha256)) {
                // Validated .pkpass structure, manifest SHA-1s, and bounds; closed immediately.
            } catch (WatchWalletPassPackage.ValidationException invalid) {
                return errorReply(detached.requestId, "REJECTED", invalid.errorCode);
            }

            if (Files.isSymbolicLink(detached.readyPath)) {
                return errorReply(detached.requestId, "REJECTED", "SYMLINK_REJECTED");
            }
            DurableFileIo.atomicMove(detached.partialPath, detached.readyPath, true);
            moved = true;
            DurableFileIo.syncDirectory(stagingRoot);

            String command = WatchWalletSyncCodec.addCommand(detached.uploadId, detached.expectedSha256);
            // Reuse the EXACT incoming Binder requestId UUID for 1:1 operation tracking.
            queued = commandSender.send(
                    command, UUID.fromString(detached.requestId), UUID.fromString(detached.epoch));
            if (!queued) {
                DurableFileIo.deleteRegularFileWindowsSafe(detached.readyPath);
                return errorReply(detached.requestId, "UNAVAILABLE", "WATCH_NOT_CONNECTED");
            }
            Bundle out = reply(detached.requestId, "QUEUED", true);
            out.putString("uploadId", detached.uploadId);
            return out;
        } catch (IOException | RuntimeException failure) {
            return errorReply(detached.requestId, "REJECTED", "STAGING_UNAVAILABLE");
        } finally {
            try {
                detached.channel.close();
            } catch (IOException ignored) {
            }
            if (!moved) {
                DurableFileIo.deleteRegularFileWindowsSafe(detached.partialPath);
            } else if (!queued) {
                DurableFileIo.deleteRegularFileWindowsSafe(detached.readyPath);
            }
        }
    }

    void clearActiveUploads() {
        synchronized (uploads) {
            List<String> ids = new ArrayList<>(uploads.keySet());
            for (String id : ids) {
                discardUploadLocked(id);
            }
            uploads.clear();
        }
    }

    @Override
    public void close() {
        clearActiveUploads();
    }

    /** Null-safe, symlink-safe, Windows-safe cleanup of {@code <filesDir>/wallet-pass-staging/}. */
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
                    DurableFileIo.deleteRegularFileWindowsSafe(entry);
                }
            }
            Files.deleteIfExists(realStaging);
        } catch (IOException | SecurityException ignored) {
        }
    }

    private void ensurePrivateStagingDir() throws IOException {
        if (Files.isSymbolicLink(stagingRoot)) {
            throw new IOException("Wallet staging directory must not be a symlink");
        }
        if (!Files.exists(stagingRoot, LinkOption.NOFOLLOW_LINKS)) {
            DurableFileIo.createPrivateDirectory(stagingRoot);
        } else if (!Files.isDirectory(stagingRoot, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Wallet staging path is not a directory");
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
                if (name.matches("[0-9a-f-]{36}\\.(pkpass|partial)")) {
                    long modified = Files.getLastModifiedTime(entry, LinkOption.NOFOLLOW_LINKS).toMillis();
                    if (nowWall - modified > UPLOAD_TTL_MS) {
                        DurableFileIo.deleteRegularFileWindowsSafe(entry);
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
        DurableFileIo.deleteRegularFileWindowsSafe(upload.partialPath);
    }

    private Bundle validateRequiredActiveSession(Bundle data, String requestId) {
        boolean connected = session.isConnected();
        String currentPair = session.currentPairing();
        UUID currentEpoch = session.readyEpoch();
        if (!connected || currentPair == null || currentEpoch == null) {
            return errorReply(requestId, "UNAVAILABLE", "WATCH_NOT_CONNECTED");
        }
        if (data == null) {
            return errorReply(requestId, "REJECTED", "SESSION_MISMATCH");
        }
        String reqPair = data.getString("pairId");
        String reqEpoch = data.getString("epoch");
        if (!BridgeCodecSupport.isCanonicalUuid(reqPair)
                || !reqPair.equalsIgnoreCase(currentPair)
                || !BridgeCodecSupport.isCanonicalUuid(reqEpoch)
                || !reqEpoch.equalsIgnoreCase(currentEpoch.toString())) {
            return errorReply(requestId, "REJECTED", "SESSION_MISMATCH");
        }
        return null;
    }

    @SuppressWarnings("deprecation")
    private static Long readOptionalLongArg(Bundle data, String key) {
        if (data == null || !data.containsKey(key)) {
            return null;
        }
        Object raw = data.get(key);
        if (raw instanceof Long l) {
            return l;
        }
        if (raw instanceof Integer i) {
            return Long.valueOf(i.longValue());
        }
        return null;
    }

    private Bundle reply(String requestId, String status, boolean accepted) {
        Bundle out = bundleFactory.get();
        out.putInt("version", 1);
        out.putString("requestId", requestId);
        out.putString("status", status);
        out.putBoolean("accepted", accepted);
        return out;
    }

    private Bundle errorReply(String requestId, String status, String errorCode) {
        Bundle out = reply(requestId, status, false);
        out.putString("errorCode", errorCode);
        return out;
    }
}
