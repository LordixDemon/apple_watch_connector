package dev.applewatchandroid.bridge;

import java.nio.file.Path;
import java.nio.file.Paths;

/** Platform file locations supplied at process launch, never derived from peer input. */
final class BridgePaths {
    private BridgePaths() { }
    static Path files() {
        return ProtocolPaths.files();
    }
    static Path temporary() {
        return Paths.get(System.getProperty("watch.tmp", "/data/local/tmp"));
    }
}
