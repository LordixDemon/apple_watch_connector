package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.regex.Pattern;
import org.junit.Test;

public final class AndroidPathApiCompatibilityTest {
    @Test
    public void textPersistenceDoesNotLinkFilesWriteStringOnApi33() throws IOException {
        for (Class<?> owner : new Class<?>[] { SoftwareUpdateSession.class, PairingReplacementBackup.class }) {
            try (var bytes = owner.getResourceAsStream(owner.getSimpleName() + ".class")) {
                assertTrue("Compiled production class must be present: " + owner, bytes != null);
                String bytecode = new String(bytes.readAllBytes(), StandardCharsets.ISO_8859_1);
                assertFalse(owner.getSimpleName() + " must not reference Files.writeString on API 33",
                        bytecode.contains("writeString"));
            }
        }
    }

    @Test
    public void updateTermsRenderWithoutApi34MatcherOverloads() throws IOException {
        assertEquals("A $5 (https://example.test/a?x=1&y=2) & B!",
                SoftwareUpdateCodec.htmlToPlainText("<p>A <a href=\"https://example.test/a?x=1&amp;y=2\">$5</a> &amp; B&#33;</p>"));
        try (var bytes = SoftwareUpdateCodec.class.getResourceAsStream("SoftwareUpdateCodec.class")) {
            assertTrue("Compiled codec must be on the test classpath", bytes != null);
            String bytecode = new String(bytes.readAllBytes(), StandardCharsets.ISO_8859_1);
            assertFalse("Matcher.appendReplacement(StringBuilder, String) requires API 34",
                    bytecode.contains("(Ljava/lang/StringBuilder;Ljava/lang/String;)Ljava/util/regex/Matcher;"));
            assertFalse("Matcher.appendTail(StringBuilder) requires API 34",
                    bytecode.contains("(Ljava/lang/StringBuilder;)Ljava/lang/StringBuilder;"));
        }
    }

    @Test
    public void productionStreamsAvoidStreamToListUnavailableOnApi33()
            throws IOException {
        assertNoApi34StreamToList(Paths.get(
                "../core/src/main/java/dev/applewatchandroid/bridge/ClockFaceSyncJournal.java"));
        assertNoApi34StreamToList(Paths.get(
                "../core/src/main/java/dev/applewatchandroid/bridge/WatchLocaleSnapshot.java"));
        assertNoApi34StreamToList(Paths.get(
                "src/main/java/dev/applewatchandroid/bridge/ModernIdsAppServiceBridge.java"));
    }

    @Test
    public void pathHelpersAvoidPathOfAndKeepConfiguredRoots() throws IOException {
        Path coreSource = Paths.get(
                "../core/src/main/java/dev/applewatchandroid/bridge/ProtocolPaths.java");
        Path runtimeSource = Paths.get(
                "src/main/java/dev/applewatchandroid/bridge/BridgePaths.java");
        assertAndroidCompatibleFactory(coreSource);
        assertAndroidCompatibleFactory(runtimeSource);

        String oldFiles = System.getProperty("watch.files");
        String oldTemporary = System.getProperty("watch.tmp");
        try {
            System.setProperty("watch.files", "/tmp/watch-path-api-files");
            System.setProperty("watch.tmp", "/tmp/watch-path-api-temporary");
            assertEquals(Paths.get("/tmp/watch-path-api-files"), ProtocolPaths.files());
            assertEquals(Paths.get("/tmp/watch-path-api-files"), BridgePaths.files());
            assertEquals(Paths.get("/tmp/watch-path-api-temporary"), BridgePaths.temporary());
        } finally {
            restoreProperty("watch.files", oldFiles);
            restoreProperty("watch.tmp", oldTemporary);
        }
    }

    private static void assertAndroidCompatibleFactory(Path source) throws IOException {
        assertTrue("Production source must exist: " + source, Files.isRegularFile(source));
        String contents = Files.readString(source, StandardCharsets.UTF_8);
        assertFalse(
                source + " must not call Path.of, which is absent on the target Android runtime",
                contents.contains("Path.of("));
        assertTrue(source + " must use Paths.get", contents.contains("Paths.get("));
    }

    private static void assertNoApi34StreamToList(Path source)
            throws IOException {
        assertTrue("Production source must exist: " + source, Files.isRegularFile(source));
        String contents = Files.readString(source, StandardCharsets.UTF_8);
        assertFalse(
                source + " must not call Stream.toList, which is unavailable on API 33",
                Pattern.compile("(?<!Collectors)\\.toList\\(\\)")
                        .matcher(contents)
                        .find());
    }

    private static void restoreProperty(String key, String previous) {
        if (previous == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previous);
        }
    }
}
