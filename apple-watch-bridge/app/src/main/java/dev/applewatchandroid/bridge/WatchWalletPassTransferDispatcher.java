package dev.applewatchandroid.bridge;

import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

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

    record DetachResult(DetachedUpload detached, Bundle errorResponse) {
    }

    private final StagedChunkUploadStore store;
    private final SessionContext session;
    private final CommandSender commandSender;
    private final Supplier<Bundle> bundleFactory;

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
        this.store = new StagedChunkUploadStore(
                stagingRoot,
                monoClock,
                wallClock,
                MAX_CONCURRENT_UPLOADS,
                UPLOAD_TTL_MS,
                name -> name.matches("[0-9a-f-]{36}\\.(pkpass|partial)"));
        this.session = Objects.requireNonNull(session, "Missing session");
        this.commandSender = Objects.requireNonNull(commandSender, "Missing commandSender");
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
        store.expireQuietly();
        Bundle sessionErr = validateRequiredActiveSession(data, requestId);
        if (sessionErr != null) {
            return sessionErr;
        }
        String pairId = data.getString("pairId");
        String epoch = data.getString("epoch");
        Long totalBytes = CompanionIpcSupport.readOptionalLongArg(data, "totalBytes");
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
        if (!BridgeCodecSupport.isLowercaseSha256Hex(sha256Hex)
                || !BridgeCodecSupport.isLowercaseCanonicalUuid(requestId)) {
            return errorReply(requestId, "REJECTED", "INVALID_ARGUMENT");
        }
        String uploadId = requestId;
        try {
            store.begin(pairId, epoch, uploadId, totalBytes.longValue(), sha256Hex);
            Bundle out = reply(requestId, "UPLOADING", true);
            out.putString("uploadId", uploadId);
            out.putLong("byteOffset", 0L);
            out.putLong("totalBytes", totalBytes.longValue());
            return out;
        } catch (StagedChunkUploadStore.StagingException err) {
            return errorReply(requestId, "REJECTED", mapStagingErrorCode(err.error));
        }
    }

    private Bundle appendUpload(Bundle data, String requestId) {
        byte[] chunk = data != null ? data.getByteArray("chunk") : null;
        try {
            store.expireQuietly();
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
            Long byteOffset = CompanionIpcSupport.readOptionalLongArg(data, "byteOffset");
            if (byteOffset == null || byteOffset.longValue() < 0L) {
                return errorReply(requestId, "REJECTED", "INVALID_ARGUMENT");
            }
            if (chunk == null || chunk.length < 1 || chunk.length > CHUNK_BYTES) {
                return errorReply(requestId, "REJECTED", "INVALID_ARGUMENT");
            }
            try {
                StagedChunkUploadStore.AppendProgress progress =
                        store.append(pairId, epoch, uploadId, byteOffset.longValue(), chunk);
                Bundle out = reply(requestId, "UPLOADING", true);
                out.putString("uploadId", uploadId);
                out.putLong("byteOffset", progress.byteOffset());
                out.putLong("totalBytes", progress.totalBytes());
                return out;
            } catch (StagedChunkUploadStore.StagingException err) {
                return errorReply(requestId, "REJECTED", mapStagingErrorCode(err.error));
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
        store.expireQuietly();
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
        store.discard(uploadId);
        Bundle out = reply(requestId, "CANCELLED", true);
        out.putString("uploadId", uploadId);
        return out;
    }

    DetachResult detachForFinish(Bundle data, String requestId) {
        store.expireQuietly();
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
        try {
            StagedChunkUploadStore.DetachedEntry entry =
                    store.detach(pairId, epoch, uploadId, sha256Hex, ".pkpass");
            return new DetachResult(
                    new DetachedUpload(
                            entry.pairId,
                            entry.epoch,
                            entry.uploadId,
                            requestId,
                            entry.totalBytes,
                            entry.expectedSha256,
                            entry.partialPath,
                            entry.readyPath,
                            entry.channel,
                            entry.sha256),
                    null);
        } catch (StagedChunkUploadStore.StagingException err) {
            return new DetachResult(null, errorReply(requestId, "REJECTED", mapStagingErrorCode(err.error)));
        }
    }

    Bundle completeDetachedFinish(DetachedUpload detached) {
        Objects.requireNonNull(detached, "Missing detached wallet pass upload");
        boolean moved = false;
        boolean queued = false;
        try {
            if (!StagedChunkUploadStore.flushAndVerifySha256(
                    detached.channel, detached.sha256, detached.expectedSha256)) {
                return errorReply(detached.requestId, "REJECTED", "SHA256_MISMATCH");
            }

            try (WatchWalletPassPackage.WireSyncInput ignored =
                         WatchWalletPassPackage.inspectFile(detached.partialPath, detached.expectedSha256)) {
                // Validated .pkpass structure, manifest SHA-1s, and bounds; closed immediately.
            } catch (WatchWalletPassPackage.ValidationException invalid) {
                return errorReply(detached.requestId, "REJECTED", invalid.errorCode);
            }

            try {
                StagedChunkUploadStore.promoteAtomically(
                        detached.partialPath, detached.readyPath, store.stagingRoot());
            } catch (StagedChunkUploadStore.StagingException err) {
                return errorReply(detached.requestId, "REJECTED", mapStagingErrorCode(err.error));
            }
            moved = true;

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
            StagedChunkUploadStore.closeChannelQuietly(detached.channel);
            if (!moved) {
                DurableFileIo.deleteRegularFileWindowsSafe(detached.partialPath);
            } else if (!queued) {
                DurableFileIo.deleteRegularFileWindowsSafe(detached.readyPath);
            }
        }
    }

    void clearActiveUploads() {
        store.clearActiveUploads();
    }

    @Override
    public void close() {
        store.close();
    }

    /** Null-safe, symlink-safe, Windows-safe cleanup of {@code <filesDir>/wallet-pass-staging/}. */
    static void clearAll(Path filesDir) {
        StagedChunkUploadStore.clearAll(filesDir, STAGING_DIR_NAME);
    }

    private static String mapStagingErrorCode(StagedChunkUploadStore.StagingError error) {
        return switch (error) {
            case DUPLICATE_UPLOAD_ID -> "INVALID_ARGUMENT";
            case TOO_MANY_UPLOADS -> "TOO_MANY_UPLOADS";
            case SYMLINK_REJECTED -> "SYMLINK_REJECTED";
            case STAGING_UNAVAILABLE -> "STAGING_UNAVAILABLE";
            case UPLOAD_NOT_FOUND -> "UPLOAD_NOT_FOUND";
            case OFFSET_MISMATCH -> "OFFSET_MISMATCH";
            case OVERSIZED -> "OVERSIZED";
            case SHA256_MISMATCH -> "SHA256_MISMATCH";
        };
    }

    private Bundle validateRequiredActiveSession(Bundle data, String requestId) {
        String err = CompanionIpcSupport.validateRequiredWatchSession(
                data, session.isConnected(), session.currentPairing(), session.readyEpoch());
        if (err == null) {
            return null;
        }
        return errorReply(requestId, CompanionIpcSupport.statusForSessionError(err), err);
    }

    private Bundle reply(String requestId, String status, boolean accepted) {
        return CompanionIpcSupport.reply(bundleFactory, requestId, status, accepted);
    }

    private Bundle errorReply(String requestId, String status, String errorCode) {
        return CompanionIpcSupport.errorReply(bundleFactory, requestId, status, errorCode);
    }
}
