package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Shared chunked upload staging store for Android `:app` transfer dispatchers
 * ({@link WatchAppTransferDispatcher} and {@link WatchWalletPassTransferDispatcher}).
 *
 * <p>Manages active in-flight {@code .partial} files with monotonic TTL eviction, incremental
 * SHA-256 hashing, fail-closed symlink checks, and atomic promotion. Callers own input buffer
 * wiping semantics (App preserves caller chunk arrays; Wallet wipes incoming chunk arrays) and
 * IPC error formatting. Strictly Android API 33 compatible.</p>
 */
final class StagedChunkUploadStore implements AutoCloseable {
    enum StagingError {
        DUPLICATE_UPLOAD_ID,
        TOO_MANY_UPLOADS,
        SYMLINK_REJECTED,
        STAGING_UNAVAILABLE,
        UPLOAD_NOT_FOUND,
        OFFSET_MISMATCH,
        OVERSIZED,
        SHA256_MISMATCH
    }

    static final class StagingException extends Exception {
        final StagingError error;

        StagingException(StagingError error, String message) {
            super(message);
            this.error = error;
        }

        StagingException(StagingError error, String message, Throwable cause) {
            super(message, cause);
            this.error = error;
        }
    }

    record AppendProgress(long byteOffset, long totalBytes) {
    }

    static final class DetachedEntry {
        final String pairId;
        final String epoch;
        final String uploadId;
        final long totalBytes;
        final String expectedSha256;
        final Path partialPath;
        final Path readyPath;
        final FileChannel channel;
        final MessageDigest sha256;

        DetachedEntry(
                String pairId,
                String epoch,
                String uploadId,
                long totalBytes,
                String expectedSha256,
                Path partialPath,
                Path readyPath,
                FileChannel channel,
                MessageDigest sha256) {
            this.pairId = pairId;
            this.epoch = epoch;
            this.uploadId = uploadId;
            this.totalBytes = totalBytes;
            this.expectedSha256 = expectedSha256;
            this.partialPath = partialPath;
            this.readyPath = readyPath;
            this.channel = channel;
            this.sha256 = sha256;
        }
    }

    private static final class ActiveUpload {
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

        ActiveUpload(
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

    private final Path stagingRoot;
    private final LongSupplier monoClock;
    private final LongSupplier wallClock;
    private final int maxConcurrentUploads;
    private final long uploadTtlMs;
    private final Predicate<String> staleFilenameMatcher;
    private final Map<String, ActiveUpload> uploads = new HashMap<>();

    StagedChunkUploadStore(
            Path stagingRoot,
            LongSupplier monoClock,
            LongSupplier wallClock,
            int maxConcurrentUploads,
            long uploadTtlMs,
            Predicate<String> staleFilenameMatcher) {
        this.stagingRoot = Objects.requireNonNull(stagingRoot, "Missing stagingRoot");
        this.monoClock = Objects.requireNonNull(monoClock, "Missing monoClock");
        this.wallClock = Objects.requireNonNull(wallClock, "Missing wallClock");
        this.maxConcurrentUploads = maxConcurrentUploads;
        this.uploadTtlMs = uploadTtlMs;
        this.staleFilenameMatcher = Objects.requireNonNull(staleFilenameMatcher, "Missing staleFilenameMatcher");
    }

    Path stagingRoot() {
        return stagingRoot;
    }

    void ensurePrivateStagingDir() throws StagingException {
        if (Files.isSymbolicLink(stagingRoot)) {
            throw new StagingException(StagingError.SYMLINK_REJECTED, "Staging directory must not be a symlink");
        }
        try {
            if (!Files.exists(stagingRoot, LinkOption.NOFOLLOW_LINKS)) {
                DurableFileIo.createPrivateDirectory(stagingRoot);
            } else if (!Files.isDirectory(stagingRoot, LinkOption.NOFOLLOW_LINKS)) {
                throw new StagingException(StagingError.STAGING_UNAVAILABLE, "Staging path is not a directory");
            }
        } catch (IOException ioError) {
            throw new StagingException(StagingError.STAGING_UNAVAILABLE, "Unable to prepare staging directory", ioError);
        }
    }

    void begin(
            String pairId,
            String epoch,
            String uploadId,
            long totalBytes,
            String expectedSha256) throws StagingException {
        synchronized (uploads) {
            if (uploads.containsKey(uploadId)) {
                throw new StagingException(StagingError.DUPLICATE_UPLOAD_ID, "Duplicate upload ID");
            }
            if (uploads.size() >= maxConcurrentUploads) {
                throw new StagingException(StagingError.TOO_MANY_UPLOADS, "Concurrent upload limit reached");
            }
            Path partialPath = null;
            FileChannel channel = null;
            try {
                ensurePrivateStagingDir();
                partialPath = stagingRoot.resolve(uploadId + ".partial");
                if (Files.isSymbolicLink(partialPath)) {
                    throw new StagingException(
                            StagingError.SYMLINK_REJECTED, "Staging file path must not be a symlink");
                }
                DurableFileIo.createPrivateFile(partialPath);
                channel = FileChannel.open(partialPath, StandardOpenOption.WRITE);
                MessageDigest digest = DurableFileIo.newSha256();
                ActiveUpload upload = new ActiveUpload(
                        pairId,
                        epoch,
                        uploadId,
                        totalBytes,
                        expectedSha256,
                        monoClock.getAsLong(),
                        partialPath,
                        channel,
                        digest);
                uploads.put(uploadId, upload);
                channel = null;
            } catch (IOException ioError) {
                closeChannelQuietly(channel);
                DurableFileIo.deleteRegularFileWindowsSafe(partialPath);
                throw new StagingException(StagingError.STAGING_UNAVAILABLE, "Unable to stage upload", ioError);
            }
        }
    }

    AppendProgress append(
            String pairId,
            String epoch,
            String uploadId,
            long byteOffset,
            byte[] chunk) throws StagingException {
        synchronized (uploads) {
            ActiveUpload upload = uploads.get(uploadId);
            if (upload == null || !upload.pairId.equals(pairId) || !upload.epoch.equals(epoch)) {
                throw new StagingException(StagingError.UPLOAD_NOT_FOUND, "Expired or unknown upload");
            }
            if (byteOffset != upload.bytesWritten) {
                throw new StagingException(StagingError.OFFSET_MISMATCH, "Out-of-order upload chunk");
            }
            if (byteOffset > upload.totalBytes - chunk.length) {
                throw new StagingException(StagingError.OVERSIZED, "Oversized upload chunk");
            }
            try {
                ByteBuffer buf = ByteBuffer.wrap(chunk);
                while (buf.hasRemaining()) {
                    upload.channel.write(buf);
                }
                upload.sha256.update(chunk, 0, chunk.length);
                upload.bytesWritten += chunk.length;
                return new AppendProgress(upload.bytesWritten, upload.totalBytes);
            } catch (IOException ioError) {
                discardUploadLocked(uploadId);
                throw new StagingException(StagingError.STAGING_UNAVAILABLE, "Failed writing upload chunk", ioError);
            }
        }
    }

    DetachedEntry detach(
            String pairId,
            String epoch,
            String uploadId,
            String expectedSha256,
            String readyExtension) throws StagingException {
        synchronized (uploads) {
            ActiveUpload upload = uploads.remove(uploadId);
            if (upload == null || !upload.pairId.equals(pairId) || !upload.epoch.equals(epoch)) {
                if (upload != null) {
                    closeAndDeleteUpload(upload);
                }
                throw new StagingException(StagingError.UPLOAD_NOT_FOUND, "Expired or unknown upload");
            }
            if (upload.bytesWritten != upload.totalBytes) {
                closeAndDeleteUpload(upload);
                throw new StagingException(StagingError.OFFSET_MISMATCH, "Incomplete upload");
            }
            if (!upload.expectedSha256.equals(expectedSha256)) {
                closeAndDeleteUpload(upload);
                throw new StagingException(StagingError.SHA256_MISMATCH, "Mismatched upload SHA-256");
            }
            Path readyPath = stagingRoot.resolve(uploadId + readyExtension);
            return new DetachedEntry(
                    upload.pairId,
                    upload.epoch,
                    upload.uploadId,
                    upload.totalBytes,
                    upload.expectedSha256,
                    upload.partialPath,
                    readyPath,
                    upload.channel,
                    upload.sha256);
        }
    }

    static boolean flushAndVerifySha256(
            FileChannel channel, MessageDigest sha256, String expectedSha256) throws IOException {
        channel.force(true);
        channel.close();
        String actualSha256 = DurableFileIo.toLowerHex(sha256.digest());
        return expectedSha256.equals(actualSha256);
    }

    static void promoteAtomically(Path partialPath, Path readyPath, Path stagingRoot)
            throws StagingException, IOException {
        if (Files.isSymbolicLink(readyPath)) {
            throw new StagingException(
                    StagingError.SYMLINK_REJECTED, "Staged destination path must not be a symlink");
        }
        boolean moved = false;
        try {
            DurableFileIo.atomicMove(partialPath, readyPath, true);
            moved = true;
            DurableFileIo.syncDirectory(stagingRoot);
        } catch (IOException | RuntimeException err) {
            if (moved) {
                DurableFileIo.deleteRegularFileWindowsSafe(readyPath);
            }
            throw err;
        }
    }

    void expireQuietly() {
        long nowMono = monoClock.getAsLong();
        long nowWall = wallClock.getAsLong();
        synchronized (uploads) {
            List<String> ids = new ArrayList<>(uploads.keySet());
            for (String id : ids) {
                ActiveUpload u = uploads.get(id);
                if (u != null && nowMono - u.createdMonoMs >= uploadTtlMs) {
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
                if (staleFilenameMatcher.test(name)) {
                    long modified = Files.getLastModifiedTime(entry, LinkOption.NOFOLLOW_LINKS).toMillis();
                    if (nowWall - modified > uploadTtlMs) {
                        DurableFileIo.deleteRegularFileWindowsSafe(entry);
                    }
                }
            }
        } catch (IOException ignored) {
        }
    }

    void discard(String uploadId) {
        synchronized (uploads) {
            discardUploadLocked(uploadId);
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

    /** Null-safe, symlink-safe, Windows-safe cleanup of {@code <filesDir>/<stagingDirName>/}. */
    static void clearAll(Path filesDir, String stagingDirName) {
        if (filesDir == null || stagingDirName == null || stagingDirName.isEmpty()) {
            return;
        }
        Path staging = filesDir.resolve(stagingDirName);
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

    static void closeChannelQuietly(FileChannel channel) {
        if (channel == null) {
            return;
        }
        try {
            channel.close();
        } catch (IOException ignored) {
        }
    }

    private void discardUploadLocked(String uploadId) {
        ActiveUpload upload = uploads.remove(uploadId);
        if (upload != null) {
            closeAndDeleteUpload(upload);
        }
    }

    private static void closeAndDeleteUpload(ActiveUpload upload) {
        closeChannelQuietly(upload.channel);
        DurableFileIo.deleteRegularFileWindowsSafe(upload.partialPath);
    }
}
