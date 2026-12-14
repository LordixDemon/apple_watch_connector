package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Classpath-safe fixture resource loader for {@code :core} tests. */
final class BridgeTestResources {

    private BridgeTestResources() { }

    static byte[] readBytes(String resourcePath) throws IOException {
        String normalized = normalize(resourcePath);
        try (InputStream stream = BridgeTestResources.class.getResourceAsStream(normalized)) {
            if (stream == null) {
                throw new IOException("Missing test resource on classpath: " + normalized);
            }
            return stream.readAllBytes();
        }
    }

    static String readString(String resourcePath) throws IOException {
        return new String(readBytes(resourcePath), StandardCharsets.UTF_8);
    }

    static Path resolvePath(String resourcePath) {
        String normalized = normalize(resourcePath);
        URL url = BridgeTestResources.class.getResource(normalized);
        if (url == null) {
            throw new IllegalArgumentException("Missing test resource on classpath: " + normalized);
        }
        try {
            return Path.of(url.toURI());
        } catch (URISyntaxException failure) {
            throw new IllegalStateException("Invalid resource URI for " + normalized, failure);
        }
    }

    static List<Path> listDirectory(String resourceDir) throws IOException {
        Path dir = resolvePath(resourceDir);
        try (Stream<Path> entries = Files.list(dir)) {
            return entries.sorted(Comparator.comparing(p -> p.getFileName().toString())).toList();
        }
    }

    private static String normalize(String resourcePath) {
        if (resourcePath == null || resourcePath.isEmpty()) {
            throw new IllegalArgumentException("Resource path must be non-empty");
        }
        return resourcePath.startsWith("/") ? resourcePath : "/" + resourcePath;
    }
}
