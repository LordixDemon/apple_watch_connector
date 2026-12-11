package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import org.junit.Test;

public final class DurableFileIoTest {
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
        if (DurableFileIo.supportsPosix(privateDir)) {
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(privateDir)));
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(privateFile)));
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(channelFile)));
        }
    }
}
