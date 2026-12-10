package dev.applewatchandroid.bridge;

import java.nio.file.Path;
import java.util.Arrays;

/**
 * Fixed, read-only source in the same Android user's AOSP Clock app. No shell or caller-supplied
 * paths.
 */
final class RootWorldClockSource {
    static Path source(Path bridgeFiles) {
        return Path.of(
                "/data/user_de/"
                        + user(bridgeFiles)
                        + "/com.android.deskclock/shared_prefs/com.android.deskclock_preferences.xml");
    }

    static Path mirroredSource(Path bridgeFiles) {
        // Zygote hides unrelated app directories in inherited mount namespaces.
        // The internal-storage mirror still names this user's same device-protected Clock file.
        return Path.of(
                "/data_mirror/data_de/null/"
                        + user(bridgeFiles)
                        + "/com.android.deskclock/shared_prefs/com.android.deskclock_preferences.xml");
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

    static byte[] read(Path direct, Path mirrored) throws java.io.IOException {
        java.io.InputStream stream;
        try {
            stream = java.nio.file.Files.newInputStream(direct);
        } catch (java.nio.file.NoSuchFileException hidden) {
            stream = java.nio.file.Files.newInputStream(mirrored);
        }
        try (var input = stream) {
            byte[] xml = input.readNBytes(WorldClockSourceIpc.MAX_XML + 1);
            if (xml.length <= WorldClockSourceIpc.MAX_XML) return xml;
            Arrays.fill(xml, (byte) 0);
            throw new java.io.IOException("Clock preferences exceed source bounds");
        }
    }

    static void publish(BridgeCommandCodec.Request request) {
        byte[] xml = null, payload = null, frame = null;
        try {
            try {
                xml = read(source(ProtocolPaths.files()), mirroredSource(ProtocolPaths.files()));
            } catch (java.io.IOException | IllegalArgumentException unavailable) {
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
