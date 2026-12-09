package dev.applewatchandroid.bridge;

import java.nio.file.Path;
import java.nio.file.Paths;

/** Portable state root. Android retains its app directory; desktop supplies its own. */
final class ProtocolPaths {
    private ProtocolPaths() { }
    static Path files() {
        return Paths.get(System.getProperty("watch.files", "/data/data/dev.applewatchandroid.bridge/files"));
    }
}
