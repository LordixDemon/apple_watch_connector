package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import org.junit.Test;

import java.nio.file.Path;

public final class RootWorldClockSourceTest {
    @Test
    public void sourcePathIsFixedToTheBridgeUsersClockPreferences() {
        assertEquals(
                Path.of(
                        "/data/user_de/0/com.android.deskclock/shared_prefs/com.android.deskclock_preferences.xml"),
                RootWorldClockSource.source(
                        Path.of("/data/data/dev.applewatchandroid.bridge/files")));
        assertEquals(
                Path.of(
                        "/data/user_de/10/com.android.deskclock/shared_prefs/com.android.deskclock_preferences.xml"),
                RootWorldClockSource.source(
                        Path.of("/data/user/10/dev.applewatchandroid.bridge/files")));
        assertEquals(
                Path.of(
                        "/data_mirror/data_de/null/10/com.android.deskclock/shared_prefs/com.android.deskclock_preferences.xml"),
                RootWorldClockSource.mirroredSource(
                        Path.of("/data/user/10/dev.applewatchandroid.bridge/files")));
        assertThrows(
                IllegalArgumentException.class,
                () -> RootWorldClockSource.source(Path.of("/data/user/10/another.app/files")));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        RootWorldClockSource.mirroredSource(
                                Path.of("/data/user/10/another.app/files")));
        assertEquals(
                Path.of(
                        "/data/user_de/0/com.google.android.deskclock/shared_prefs/com.google.android.deskclock_preferences.xml"),
                RootWorldClockSource.source(
                        Path.of("/data/data/dev.applewatchandroid.bridge/files"),
                        RootWorldClockSource.GOOGLE_PACKAGE));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        RootWorldClockSource.source(
                                Path.of("/data/data/dev.applewatchandroid.bridge/files"),
                                "com.example.untrusted"));
        assertTrue(
                RootAndroidAlarmControl.isTrustedApkClasspath(
                        "/system/priv-app/AppleWatchBridge/AppleWatchBridge.apk"));
        assertTrue(
                RootAndroidAlarmControl.isTrustedApkClasspath(
                        "/data/app/~~abc==/dev.applewatchandroid.bridge-xyz==/base.apk"));
        assertFalse(
                RootAndroidAlarmControl.isTrustedApkClasspath(
                        "/system/priv-app/../local/tmp/evil.apk"));
        assertFalse(RootAndroidAlarmControl.isTrustedApkClasspath("/data/local/tmp/evil.apk"));
    }

    @Test
    public void hiddenAppDirectoryReadsTheSameUsersMirroredPreferences() throws Exception {
        Path directory = java.nio.file.Files.createTempDirectory("clock-isolated-source");
        Path hidden = directory.resolve("hidden-clock.xml"),
                mirrored = directory.resolve("mirrored-clock.xml");
        byte[] expected =
                "<map><int name=\"number_of_cities\" value=\"1\"/></map>"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try {
            java.nio.file.Files.write(mirrored, expected);
            assertArrayEquals(expected, RootWorldClockSource.read(hidden, mirrored));
            java.nio.file.Files.write(hidden, new byte[] {1, 2});
            assertArrayEquals(new byte[] {1, 2}, RootWorldClockSource.read(hidden, mirrored));
            java.nio.file.Files.delete(hidden);
            java.nio.file.Files.write(mirrored, new byte[WorldClockSourceIpc.MAX_XML + 1]);
            assertThrows(
                    java.io.IOException.class, () -> RootWorldClockSource.read(hidden, mirrored));
        } finally {
            java.nio.file.Files.deleteIfExists(hidden);
            java.nio.file.Files.deleteIfExists(mirrored);
            java.nio.file.Files.deleteIfExists(directory);
        }
    }
}
