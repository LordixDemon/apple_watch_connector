package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AccessMode;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.StandardOpenOption;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.spi.FileSystemProvider;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public final class DurableFileIoAndTelemetryTest {
    // --- DurableFileIo ---

    @Test
    public void syncDirectorySkipsDirectoryChannelOnWindowsMode() throws Exception {
        Path tempDir = Files.createTempDirectory("durable-file-io-win");
        // Even a non-existent path succeeds in windowsPlatform=true mode because no directory FileChannel is opened.
        DurableFileIo.syncDirectory(tempDir.resolve("not-opened-on-windows"), true);
        DurableFileIo.syncDirectory(tempDir);
    }

    @Test
    public void atomicMoveWorksInBothPosixAndWindowsModes() throws Exception {
        Path tempDir = Files.createTempDirectory("durable-file-io-move");
        Path src1 = Files.createTempFile(tempDir, "src1-", ".tmp");
        Path dst = tempDir.resolve("target.bin");
        Files.write(src1, "first".getBytes(StandardCharsets.UTF_8));
        DurableFileIo.atomicMove(src1, dst, false, true);
        assertEquals("first", new String(Files.readAllBytes(dst), StandardCharsets.UTF_8));

        Path src2 = Files.createTempFile(tempDir, "src2-", ".tmp");
        Files.write(src2, "second".getBytes(StandardCharsets.UTF_8));
        DurableFileIo.atomicMove(src2, dst, true, true);
        assertEquals("second", new String(Files.readAllBytes(dst), StandardCharsets.UTF_8));
    }

    @Test
    public void privateDirectoryAndFileHelpersCreateAccessibleEntries() throws Exception {
        Path tempRoot = Files.createTempDirectory("durable-file-io-priv");
        Path privateDir = DurableFileIo.createPrivateDirectory(tempRoot.resolve("nested"));
        assertTrue(Files.isDirectory(privateDir));

        Path tempSub = DurableFileIo.createPrivateTempDirectory(privateDir, "sub-");
        assertTrue(Files.isDirectory(tempSub));

        Path privateFile = DurableFileIo.createPrivateFile(tempSub.resolve("entry.bin"));
        assertTrue(Files.isRegularFile(privateFile));

        Path channelFile = tempSub.resolve("chan.bin");
        try (SeekableByteChannel ch = DurableFileIo.newPrivateByteChannel(
                channelFile, Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE))) {
            ByteBuffer buf = ByteBuffer.wrap("hello".getBytes(StandardCharsets.UTF_8));
            while (buf.hasRemaining()) {
                ch.write(buf);
            }
        }
        assertEquals("hello", new String(Files.readAllBytes(channelFile), StandardCharsets.UTF_8));
        if (!DurableFileIo.isWindows()) {
            assertTrue(DurableFileIo.supportsPosix(privateDir));
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(privateDir)));
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(tempSub)));
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(privateFile)));
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(channelFile)));
        }
    }

    @Test
    public void supportsPosixAvoidsGetFileStoreAndHandlesNullAndNonExistentPaths() throws Exception {
        assertFalse(DurableFileIo.supportsPosix(null));

        Path tempRoot = Files.createTempDirectory("durable-file-io-nonexistent");
        Path deeplyMissing = tempRoot.resolve("missing-a").resolve("missing-b").resolve("leaf.bin");
        assertEquals(!DurableFileIo.isWindows(), DurableFileIo.supportsPosix(deeplyMissing));

        AtomicInteger getFileStoreCalls = new AtomicInteger();
        StubFileSystemProvider posixProvider = new StubFileSystemProvider(getFileStoreCalls, null);
        Path posixPath = proxyPath(new StubFileSystem(posixProvider, Set.of("basic", "posix"), false));
        assertEquals(!DurableFileIo.isWindows(), DurableFileIo.supportsPosix(posixPath));
        assertEquals(
                "supportsPosix must never call Files.getFileStore (/proc/mounts SELinux denial on Android 17+)",
                0,
                getFileStoreCalls.get());

        Path nonPosixPath = proxyPath(new StubFileSystem(posixProvider, Set.of("basic", "dos"), false));
        assertFalse(DurableFileIo.supportsPosix(nonPosixPath));
        assertEquals(0, getFileStoreCalls.get());

        Path securityDeniedViewsPath = proxyPath(new StubFileSystem(posixProvider, Set.of("basic", "posix"), true));
        assertFalse(DurableFileIo.supportsPosix(securityDeniedViewsPath));
        assertEquals(0, getFileStoreCalls.get());
    }

    @Test
    public void syncDirectoryHandlesSecurityAndUnsupportedErrorsCleanly() throws Exception {
        AtomicInteger getFileStoreCalls = new AtomicInteger();

        Path securityDeniedChannel = proxyPath(new StubFileSystem(
                new StubFileSystemProvider(getFileStoreCalls, new SecurityException("SELinux directory open denied")),
                Set.of("basic", "posix"),
                false));
        DurableFileIo.syncDirectory(securityDeniedChannel, false);

        Path unsupportedChannel = proxyPath(new StubFileSystem(
                new StubFileSystemProvider(getFileStoreCalls, new UnsupportedOperationException("no dir channel")),
                Set.of("basic", "posix"),
                false));
        DurableFileIo.syncDirectory(unsupportedChannel, false);

        Path nonPosixAccessDenied = proxyPath(new StubFileSystem(
                new StubFileSystemProvider(getFileStoreCalls, new AccessDeniedException("ntfs dir")),
                Set.of("basic", "dos"),
                false));
        DurableFileIo.syncDirectory(nonPosixAccessDenied, false);

        if (!DurableFileIo.isWindows()) {
            Path posixAccessDenied = proxyPath(new StubFileSystem(
                    new StubFileSystemProvider(getFileStoreCalls, new AccessDeniedException("posix dir denied")),
                    Set.of("basic", "posix"),
                    false));
            try {
                DurableFileIo.syncDirectory(posixAccessDenied, false);
                fail("Expected AccessDeniedException to be rethrown on POSIX filesystems");
            } catch (AccessDeniedException expected) {
                assertTrue(expected.getMessage().contains("posix dir denied"));
            }
        }
        assertEquals(0, getFileStoreCalls.get());
    }

    // --- ProtobufTelemetry ---

    @Test
    public void describesVarintAndString() {
        // field1 varint 1 ; field2 string "SIM"
        byte[] payload = new byte[]{0x08, 0x01, 0x12, 0x03, 'S', 'I', 'M'};
        String description = ProtobufTelemetry.describe(payload);
        assertTrue(description.contains("f1=varint(1)"));
        assertTrue(description.contains("f2=string(\"SIM\")"));
    }

    @Test
    public void describesNestedMessage() {
        // field1 = len-delim {field1 varint 7}
        byte[] payload = new byte[]{0x0A, 0x02, 0x08, 0x07};
        String description = ProtobufTelemetry.describe(payload);
        assertTrue(description.contains("f1=msg{f1=varint(7)}"));
    }

    @Test
    public void opaqueBytesAsLength() {
        byte[] payload = new byte[]{0x0A, 0x03, 0x01, 0x02, 0x03};
        String description = ProtobufTelemetry.describe(payload);
        assertTrue(description.contains("f1=bytes(3)"));
    }

    @Test
    public void handlesEmptyAndAbsent() {
        assertEquals("absent", ProtobufTelemetry.describe(null));
        assertEquals("empty", ProtobufTelemetry.describe(new byte[0]));
    }

    @Test
    public void stopsOnTruncatedVarint() {
        byte[] payload = new byte[]{(byte) 0x88};
        // The truncated tag consumes its byte; no fields are rendered.
        assertEquals("fields=0 {}", ProtobufTelemetry.describe(payload));
    }

    private static Path proxyPath(FileSystem fs) {
        return (Path) Proxy.newProxyInstance(
                Path.class.getClassLoader(),
                new Class<?>[]{Path.class},
                (proxy, method, args) -> {
                    if ("getFileSystem".equals(method.getName())) {
                        return fs;
                    }
                    if ("toString".equals(method.getName())) {
                        return "/stub/path";
                    }
                    throw new UnsupportedOperationException("Unexpected Path method: " + method.getName());
                });
    }

    private static final class StubFileSystem extends FileSystem {
        private final FileSystemProvider provider;
        private final Set<String> views;
        private final boolean throwSecurityOnViews;

        StubFileSystem(FileSystemProvider provider, Set<String> views, boolean throwSecurityOnViews) {
            this.provider = provider;
            this.views = views;
            this.throwSecurityOnViews = throwSecurityOnViews;
        }

        @Override
        public FileSystemProvider provider() {
            return provider;
        }

        @Override
        public void close() { }

        @Override
        public boolean isOpen() {
            return true;
        }

        @Override
        public boolean isReadOnly() {
            return false;
        }

        @Override
        public String getSeparator() {
            return "/";
        }

        @Override
        public Iterable<Path> getRootDirectories() {
            return Set.of();
        }

        @Override
        public Iterable<FileStore> getFileStores() {
            return Set.of();
        }

        @Override
        public Set<String> supportedFileAttributeViews() {
            if (throwSecurityOnViews) {
                throw new SecurityException("view query blocked");
            }
            return views;
        }

        @Override
        public Path getPath(String first, String... more) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PathMatcher getPathMatcher(String syntaxAndPattern) {
            throw new UnsupportedOperationException();
        }

        @Override
        public UserPrincipalLookupService getUserPrincipalLookupService() {
            throw new UnsupportedOperationException();
        }

        @Override
        public WatchService newWatchService() {
            throw new UnsupportedOperationException();
        }
    }

    private static final class StubFileSystemProvider extends FileSystemProvider {
        private final AtomicInteger getFileStoreCalls;
        private final Exception openChannelFailure;

        StubFileSystemProvider(AtomicInteger getFileStoreCalls, Exception openChannelFailure) {
            this.getFileStoreCalls = getFileStoreCalls;
            this.openChannelFailure = openChannelFailure;
        }

        @Override
        public String getScheme() {
            return "stub";
        }

        @Override
        public FileSystem newFileSystem(URI uri, Map<String, ?> env) {
            throw new UnsupportedOperationException();
        }

        @Override
        public FileSystem getFileSystem(URI uri) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Path getPath(URI uri) {
            throw new UnsupportedOperationException();
        }

        @Override
        public FileChannel newFileChannel(Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs)
                throws IOException {
            if (openChannelFailure instanceof IOException io) {
                throw io;
            }
            if (openChannelFailure instanceof RuntimeException rt) {
                throw rt;
            }
            throw new UnsupportedOperationException();
        }

        @Override
        public SeekableByteChannel newByteChannel(
                Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs) {
            throw new UnsupportedOperationException();
        }

        @Override
        public DirectoryStream<Path> newDirectoryStream(Path dir, DirectoryStream.Filter<? super Path> filter) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void createDirectory(Path dir, FileAttribute<?>... attrs) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void delete(Path path) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void copy(Path source, Path target, CopyOption... options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void move(Path source, Path target, CopyOption... options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isSameFile(Path path, Path path2) {
            return false;
        }

        @Override
        public boolean isHidden(Path path) {
            return false;
        }

        @Override
        public FileStore getFileStore(Path path) {
            getFileStoreCalls.incrementAndGet();
            throw new SecurityException("SELinux /proc/mounts denied");
        }

        @Override
        public void checkAccess(Path path, AccessMode... modes) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <V extends FileAttributeView> V getFileAttributeView(
                Path path, Class<V> type, LinkOption... options) {
            return null;
        }

        @Override
        public <A extends BasicFileAttributes> A readAttributes(Path path, Class<A> type, LinkOption... options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Map<String, Object> readAttributes(Path path, String attributes, LinkOption... options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setAttribute(Path path, String attribute, Object value, LinkOption... options) {
            throw new UnsupportedOperationException();
        }
    }
}
