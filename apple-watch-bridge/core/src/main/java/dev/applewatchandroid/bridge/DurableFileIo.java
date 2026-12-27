package dev.applewatchandroid.bridge;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Cross-platform durable file-system helpers for Android, Linux, macOS, and Windows.
 *
 * <p>On POSIX platforms, directory metadata is flushed via {@code FileChannel.open(dir, READ)}
 * and private directories/files are created with owner-only POSIX mode bits. On Windows NTFS,
 * opening a directory with {@link FileChannel} throws {@link AccessDeniedException} (JDK does not
 * pass {@code FILE_FLAG_BACKUP_SEMANTICS}) and POSIX attribute views are unsupported, so directory
 * fsync is skipped after the file itself is flushed and moved, and POSIX attributes are applied
 * only when the underlying {@link FileSystem} advertises the {@code posix} attribute view.</p>
 */
final class DurableFileIo {
    private static final int WINDOWS_MOVE_MAX_ATTEMPTS = 4;
    private static final long WINDOWS_MOVE_RETRY_BASE_MS = 25L;
    private static final int HASH_BUFFER_BYTES = 64 * 1024;
    private static final char[] LOWER_HEX = "0123456789abcdef".toCharArray();
    private static final Pattern SAFE_FILE_NAME_PATTERN =
            Pattern.compile("^[A-Za-z0-9._+\\-]{1,180}$");

    private DurableFileIo() {
    }

    static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("win");
    }

    static boolean supportsPosix(Path path) {
        if (isWindows() || path == null) {
            return false;
        }
        try {
            // Query the in-memory FileSystem view set instead of Files.getFileStore(path),
            // which reads /proc/mounts and triggers SELinux SecurityException on Android 17+.
            FileSystem fs = path.getFileSystem();
            return fs != null && fs.supportedFileAttributeViews().contains("posix");
        } catch (SecurityException | UnsupportedOperationException unavailable) {
            return false;
        }
    }

    static void syncDirectory(Path directory) throws IOException {
        syncDirectory(directory, isWindows());
    }

    static void syncDirectory(Path directory, boolean windowsPlatform) throws IOException {
        if (directory == null || windowsPlatform) {
            return;
        }
        try (FileChannel parent = FileChannel.open(directory, StandardOpenOption.READ)) {
            parent.force(true);
        } catch (AccessDeniedException denied) {
            if (supportsPosix(directory)) {
                throw denied;
            }
        } catch (UnsupportedOperationException | SecurityException unavailable) {
            // Non-POSIX filesystems or restricted sandboxes cannot fsync directories via FileChannel.
        }
    }

    static void atomicMove(Path source, Path destination, boolean replaceExisting) throws IOException {
        atomicMove(source, destination, replaceExisting, isWindows());
    }

    static void atomicMove(Path source, Path destination, boolean replaceExisting, boolean windowsPlatform)
            throws IOException {
        if (!windowsPlatform) {
            if (replaceExisting) {
                try {
                    Files.move(source, destination,
                            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException fallback) {
                    Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING);
                }
            } else {
                Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE);
            }
            return;
        }
        IOException lastError = null;
        for (int attempt = 0; attempt < WINDOWS_MOVE_MAX_ATTEMPTS; attempt++) {
            try {
                if (replaceExisting) {
                    try {
                        Files.move(source, destination,
                                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    } catch (AtomicMoveNotSupportedException fallback) {
                        Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING);
                    }
                } else {
                    try {
                        Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException fallback) {
                        Files.move(source, destination);
                    }
                }
                return;
            } catch (AccessDeniedException transientLock) {
                lastError = transientLock;
                if (replaceExisting) {
                    try {
                        Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING);
                        return;
                    } catch (IOException retryErr) {
                        lastError = retryErr;
                    }
                }
                if (attempt + 1 < WINDOWS_MOVE_MAX_ATTEMPTS) {
                    try {
                        Thread.sleep(WINDOWS_MOVE_RETRY_BASE_MS * (attempt + 1));
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw lastError;
                    }
                }
            }
        }
        if (lastError != null) {
            throw lastError;
        }
    }

    static Path createPrivateDirectory(Path directory) throws IOException {
        if (supportsPosix(directory)) {
            return Files.createDirectory(directory,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        }
        return Files.createDirectory(directory);
    }

    /**
     * Creates {@code directory} and any missing parent directories using owner-only {@code 0700}
     * permissions on POSIX filesystems, failing closed if the target already exists as a symlink
     * or non-directory.
     */
    static Path createPrivateDirectories(Path directory) throws IOException {
        if (directory == null) {
            throw new IllegalArgumentException("Missing directory path");
        }
        Path normalized = directory.toAbsolutePath().normalize();
        if (Files.exists(normalized, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(normalized) || !Files.isDirectory(normalized, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Target path exists and is not a private directory");
            }
            return normalized;
        }
        List<Path> missing = new ArrayList<>();
        Path cur = normalized;
        while (cur != null && !Files.exists(cur, LinkOption.NOFOLLOW_LINKS)) {
            missing.add(cur);
            cur = cur.getParent();
        }
        if (cur == null || !Files.isDirectory(cur)) {
            throw new IOException("Existing ancestor is not a directory");
        }
        for (int i = missing.size() - 1; i >= 0; i--) {
            Path toCreate = missing.get(i);
            try {
                createPrivateDirectory(toCreate);
            } catch (FileAlreadyExistsException raced) {
                if (Files.isSymbolicLink(toCreate) || !Files.isDirectory(toCreate, LinkOption.NOFOLLOW_LINKS)) {
                    throw raced;
                }
            }
        }
        return normalized;
    }

    static Path createPrivateTempDirectory(Path parent, String prefix) throws IOException {
        if (supportsPosix(parent)) {
            return Files.createTempDirectory(parent, prefix,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        }
        return Files.createTempDirectory(parent, prefix);
    }

    static Path createPrivateFile(Path file) throws IOException {
        if (supportsPosix(file)) {
            return Files.createFile(file,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        }
        return Files.createFile(file);
    }

    static SeekableByteChannel newPrivateByteChannel(Path file, Set<? extends OpenOption> options)
            throws IOException {
        if (supportsPosix(file)) {
            return Files.newByteChannel(file, options,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        }
        return Files.newByteChannel(file, options);
    }

    /**
     * Deletes a regular file OR symlink entry itself safely on POSIX and Windows.
     * Checks {@code !Files.isSymbolicLink(path)} before clearing owner read-only state
     * so symlink targets and group/world permissions are never modified.
     */
    static boolean deleteEntryWindowsSafe(Path path) {
        if (path == null) {
            return false;
        }
        try {
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
            if (!Files.isSymbolicLink(path)) {
                path.toFile().setWritable(true);
            }
            return Files.deleteIfExists(path);
        } catch (IOException | SecurityException ignored) {
            return false;
        }
    }

    /**
     * Deletes a regular file safely on POSIX and Windows without ever deleting symlinks or
     * non-regular entries. Uses owner-only {@code setWritable(true)}.
     */
    static void deleteRegularFileWindowsSafe(Path path) {
        if (path == null) {
            return;
        }
        try {
            if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            path.toFile().setWritable(true);
            Files.deleteIfExists(path);
        } catch (IOException | SecurityException ignored) {
        }
    }

    /**
     * Recursively deletes a directory tree post-order without following symbolic links.
     */
    static void deleteTreeWindowsSafe(Path root) {
        if (root == null || !Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (Files.isSymbolicLink(root) || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            deleteEntryWindowsSafe(root);
            return;
        }
        File[] children = root.toFile().listFiles();
        if (children != null) {
            for (File child : children) {
                deleteTreeWindowsSafe(child.toPath());
            }
        }
        deleteEntryWindowsSafe(root);
    }

    static boolean isSafeFileName(String name) {
        return name != null
                && !name.isEmpty()
                && name.length() <= 180
                && !".".equals(name)
                && !name.contains("..")
                && name.indexOf('/') < 0
                && name.indexOf('\\') < 0
                && !BridgeCodecSupport.hasControlChar(name)
                && SAFE_FILE_NAME_PATTERN.matcher(name).matches();
    }

    static Path resolveSafeStagedFile(
            Path stagingDir,
            String fileName,
            long minBytes,
            long maxBytes,
            String label) throws IOException {
        if (stagingDir == null || !isSafeFileName(fileName)) {
            throw new IllegalArgumentException("Invalid " + label + " filename");
        }
        if (Files.isSymbolicLink(stagingDir) || !Files.isDirectory(stagingDir, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException(label + " staging directory is absent or invalid");
        }
        Path candidate = stagingDir.resolve(fileName);
        if (Files.isSymbolicLink(candidate) || !Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException(label + " file is absent or not a regular file");
        }
        Path realDir = stagingDir.toRealPath();
        Path realFile = candidate.toRealPath();
        if (!realDir.equals(realFile.getParent())) {
            throw new IOException(label + " file escapes staging directory");
        }
        long size = Files.size(realFile);
        if (size < minBytes || size > maxBytes) {
            throw new IOException(label + " file size out of bounds");
        }
        return realFile;
    }

    static byte[] readFileBytesBounded(Path file, int minBytes, int maxBytes, String label)
            throws IOException {
        byte[] bytes = null;
        boolean ok = false;
        try {
            try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                bytes = in.readNBytes(maxBytes + 1);
            }
            if (bytes.length < minBytes || bytes.length > maxBytes) {
                throw new IOException(label + " size out of bounds");
            }
            ok = true;
            return bytes;
        } finally {
            if (!ok && bytes != null) {
                Arrays.fill(bytes, (byte) 0);
            }
        }
    }

    /**
     * Securely zeroes up to {@code maxZeroBytes} of an existing regular file, flushes data to
     * storage, and removes it without following symlinks.
     *
     * @return {@code true} if the file existed and was deleted, {@code false} if {@code file}
     *         was {@code null} or absent
     * @throws IOException if {@code file} is a symlink, non-regular file, or cannot be overwritten/deleted
     */
    static boolean zeroOverwriteAndDeleteRegularFile(Path file, long maxZeroBytes) throws IOException {
        if (maxZeroBytes < 0L) {
            throw new IllegalArgumentException("maxZeroBytes must be non-negative");
        }
        if (file == null || !Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Refusing to overwrite non-regular file");
        }
        long size = Files.size(file);
        long toZero = Math.min(size, maxZeroBytes);
        if (toZero > 0L) {
            byte[] zeros = new byte[4096];
            try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
                long remaining = toZero;
                while (remaining > 0L) {
                    int chunk = (int) Math.min((long) zeros.length, remaining);
                    ByteBuffer buf = ByteBuffer.wrap(zeros, 0, chunk);
                    while (buf.hasRemaining()) {
                        channel.write(buf);
                    }
                    remaining -= chunk;
                }
                channel.force(true);
            }
        }
        Files.deleteIfExists(file);
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Failed to delete regular file");
        }
        return true;
    }

    /**
     * Atomically writes {@code payload} to {@code dir/fileName} via a private ({@code 0600})
     * temporary file, flushing data before rename and fsyncing {@code dir}.
     *
     * <p>On failure, removes ONLY the temporary file and never deletes {@code dest}.</p>
     */
    static void writePrivateFileAtomic(Path dir, String fileName, String tempPrefix, byte[] payload)
            throws IOException {
        if (dir == null || fileName == null || fileName.isEmpty() || payload == null) {
            throw new IllegalArgumentException("Directory, file name, and payload are required");
        }
        if (Files.isSymbolicLink(dir) || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Target directory is absent or invalid");
        }
        Path dest = dir.resolve(fileName);
        if (Files.isSymbolicLink(dest)) {
            throw new IOException("Target file must not be a symlink");
        }
        String tmpName = (tempPrefix != null && !tempPrefix.isEmpty())
                ? tempPrefix + UUID.randomUUID() + ".tmp"
                : fileName + ".tmp";
        Path tmp = dir.resolve(tmpName);
        if (Files.isSymbolicLink(tmp)) {
            throw new IOException("Temp file path must not be a symlink");
        }
        deleteEntryWindowsSafe(tmp);
        boolean moved = false;
        try {
            createPrivateFile(tmp);
            try (FileChannel channel = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(payload);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            atomicMove(tmp, dest, true);
            moved = true;
            syncDirectory(dir);
        } finally {
            if (!moved) {
                deleteEntryWindowsSafe(tmp);
            }
        }
    }

    static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    static String computeBytesSha256Hex(byte[] bytes) {
        return toLowerHex(newSha256().digest(bytes));
    }

    static String computeFileSha256Hex(Path file, long maxBytes) throws IOException {
        MessageDigest digest = newSha256();
        byte[] buf = new byte[HASH_BUFFER_BYTES];
        long total = 0L;
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException("File exceeded max bytes while hashing");
                }
                if (n > 0) {
                    digest.update(buf, 0, n);
                }
            }
        } finally {
            Arrays.fill(buf, (byte) 0);
        }
        return toLowerHex(digest.digest());
    }

    static String toLowerHex(byte[] digest) {
        char[] hex = new char[digest.length * 2];
        for (int i = 0; i < digest.length; i++) {
            int v = digest[i] & 0xFF;
            hex[i * 2] = LOWER_HEX[v >>> 4];
            hex[i * 2 + 1] = LOWER_HEX[v & 0x0F];
        }
        return new String(hex);
    }
}
