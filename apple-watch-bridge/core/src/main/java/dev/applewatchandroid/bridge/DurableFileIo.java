package dev.applewatchandroid.bridge;

import java.io.IOException;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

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
}
