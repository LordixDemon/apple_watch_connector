package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;

/**
 * Fixed, read-only source in the same Android user's DeskClock-compatible Clock app
 * (AOSP DeskClock or Google Clock). No shell or caller-supplied paths.
 */
final class RootWorldClockSource {
    static final String AOSP_PACKAGE = "com.android.deskclock";
    static final String GOOGLE_PACKAGE = "com.google.android.deskclock";
    static final List<String> PACKAGES = List.of(AOSP_PACKAGE, GOOGLE_PACKAGE);

    static Path source(Path bridgeFiles) {
        return source(bridgeFiles, AOSP_PACKAGE);
    }

    static Path mirroredSource(Path bridgeFiles) {
        return mirroredSource(bridgeFiles, AOSP_PACKAGE);
    }

    static Path source(Path bridgeFiles, String packageName) {
        validatePackage(packageName);
        return Paths.get(
                "/data/user_de/"
                        + user(bridgeFiles)
                        + "/"
                        + packageName
                        + "/shared_prefs/"
                        + packageName
                        + "_preferences.xml");
    }

    static Path mirroredSource(Path bridgeFiles, String packageName) {
        validatePackage(packageName);
        // Zygote hides unrelated app directories in inherited mount namespaces.
        // The internal-storage mirror still names this user's same device-protected Clock file.
        return Paths.get(
                "/data_mirror/data_de/null/"
                        + user(bridgeFiles)
                        + "/"
                        + packageName
                        + "/shared_prefs/"
                        + packageName
                        + "_preferences.xml");
    }

    static Path userDataSource(Path bridgeFiles, String packageName) {
        validatePackage(packageName);
        return Paths.get(
                "/data/user/"
                        + user(bridgeFiles)
                        + "/"
                        + packageName
                        + "/shared_prefs/"
                        + packageName
                        + "_preferences.xml");
    }

    static Path resolvePreferencesSource(Path bridgeFiles) {
        for (String pkg : PACKAGES) {
            Path direct = source(bridgeFiles, pkg);
            if (direct.toFile().isFile()) return direct;
            Path mirrored = mirroredSource(bridgeFiles, pkg);
            if (mirrored.toFile().isFile()) return mirrored;
            Path userData = userDataSource(bridgeFiles, pkg);
            if (userData.toFile().isFile()) return userData;
        }
        for (String pkg : PACKAGES) {
            Path direct = source(bridgeFiles, pkg);
            if (direct.getParent() != null && direct.getParent().toFile().isDirectory()) return direct;
            Path mirrored = mirroredSource(bridgeFiles, pkg);
            if (mirrored.getParent() != null && mirrored.getParent().toFile().isDirectory()) return mirrored;
        }
        return null;
    }

    static String detectPackage(Path bridgeFiles) {
        for (String pkg : PACKAGES) {
            if (source(bridgeFiles, pkg).toFile().isFile()
                    || mirroredSource(bridgeFiles, pkg).toFile().isFile()
                    || userDataSource(bridgeFiles, pkg).toFile().isFile()) {
                return pkg;
            }
        }
        for (String pkg : PACKAGES) {
            Path direct = source(bridgeFiles, pkg);
            if (direct.getParent() != null && direct.getParent().toFile().isDirectory()) return pkg;
            Path mirrored = mirroredSource(bridgeFiles, pkg);
            if (mirrored.getParent() != null && mirrored.getParent().toFile().isDirectory()) return pkg;
        }
        return AOSP_PACKAGE;
    }

    private static void validatePackage(String packageName) {
        if (!PACKAGES.contains(packageName)) {
            throw new IllegalArgumentException("Unsupported Clock package");
        }
    }

    static String user(Path bridgeFiles) {
        String directory = bridgeFiles.toAbsolutePath().normalize().toString();
        var owner =
                java.util.regex.Pattern.compile(
                                "/data/user/([0-9]+)/dev\\.applewatchandroid\\.bridge/files")
                        .matcher(directory);
        String user;
        if (owner.matches()) user = owner.group(1);
        else if (directory.equals("/data/data/dev.applewatchandroid.bridge/files")) user = "0";
        else throw new IllegalArgumentException("Unsupported Bridge data directory");
        return user;
    }

    static byte[] read(Path direct, Path mirrored) throws IOException {
        java.io.InputStream stream;
        try {
            stream = Files.newInputStream(direct);
        } catch (java.nio.file.NoSuchFileException hidden) {
            stream = Files.newInputStream(mirrored);
        }
        try (var input = stream) {
            byte[] xml = input.readNBytes(WorldClockSourceIpc.MAX_XML + 1);
            if (xml.length <= WorldClockSourceIpc.MAX_XML) return xml;
            Arrays.fill(xml, (byte) 0);
            throw new IOException("Clock preferences exceed source bounds");
        }
    }

    static byte[] readFirstAvailable(Path bridgeFiles) throws IOException {
        IOException last = null;
        for (String pkg : PACKAGES) {
            try {
                return read(source(bridgeFiles, pkg), mirroredSource(bridgeFiles, pkg));
            } catch (IOException missing) {
                last = missing;
                try {
                    return read(userDataSource(bridgeFiles, pkg), mirroredSource(bridgeFiles, pkg));
                } catch (IOException ignored) {
                    // Try next supported Clock package.
                }
            }
        }
        throw last != null ? last : new IOException("Clock preferences unavailable");
    }

    static void publish(BridgeCommandCodec.Request request) {
        byte[] xml = null, payload = null, frame = null;
        try {
            try {
                xml = readFirstAvailable(ProtocolPaths.files());
            } catch (IOException | IllegalArgumentException unavailable) {
                xml = new byte[0];
            }
            payload = WorldClockSourceIpc.encode(request, xml);
            try (var event =
                    new BridgeApplicationEventCodec.Event(
                            WorldClockSourceIpc.TOPIC, 0, false, payload)) {
                frame = BridgeApplicationEventCodec.encode(event);
                System.out.println(
                        BridgeApplicationEventCodec.PREFIX
                                + BridgeBase64.encodeToString(frame, BridgeBase64.NO_WRAP));
                System.out.flush();
            }
        } finally {
            if (xml != null) Arrays.fill(xml, (byte) 0);
            if (payload != null) Arrays.fill(payload, (byte) 0);
            if (frame != null) Arrays.fill(frame, (byte) 0);
        }
    }
}
