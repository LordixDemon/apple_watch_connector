package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Watch7,5 23S303 SDStart sets requestSource=4, idsCase=5 and creates a tarball.
 * Only an explicit caller can start collection. No stop/reset/erase requests. */
final class SysdiagnoseCollection {
    static final String COMMAND = "COLLECT_WATCH_DIAGNOSTIC";
    static final int START = 1;
    static final int FETCH_ARCHIVE = 8;
    static final int COMPANION_TIMEOUT = 3;
    private boolean requested;

    static boolean isSafeArchiveBasename(String selector) {
        return selector != null
                && selector.length() <= 200
                && selector.matches("sysdiagnose_[A-Za-z0-9._+\\-]{1,180}\\.tar\\.gz")
                && !selector.contains("..");
    }

    static void requireDiagnosticRequest(int type, byte[] payload) {
        // SDTransfer_Remote only enumerates diagnostic cache entries and selects
        // one whose path contains this diagnostic ID. Accept an archive basename
        // observed on the wire, never an arbitrary path or collection flags.
        if (type == FETCH_ARCHIVE && payload != null && payload.length <= 200) {
            String selector = new String(payload, java.nio.charset.StandardCharsets.US_ASCII);
            if (isSafeArchiveBasename(selector)) return;
        }
        // SDStart/SDWatch_List use bounded UUID correlation strings.
        if (type == COMPANION_TIMEOUT && java.util.Arrays.equals(payload,
                "CompanionTimedout".getBytes(java.nio.charset.StandardCharsets.US_ASCII))) return;
        if (type != START && type != FETCH_ARCHIVE && type != SysdiagnoseArchiveInventory.LIST_REQUEST) {
            throw new IllegalArgumentException("Unsupported sysdiagnose diagnostic request");
        }
        SysdiagnoseArchiveInventory.requireReadOnlyRequest(SysdiagnoseArchiveInventory.LIST_REQUEST, payload);
    }

    void queued(int type, byte[] payload) {
        requireDiagnosticRequest(type, payload);
        if (type == START || type == FETCH_ARCHIVE) requested = true;
    }

    Path receive(int type, byte[] payload, Path parent) throws IOException {
        if (!requested || (type < 3 || type > 5) && type != 9) return null;
        if (payload == null || payload.length > SysdiagnoseArchiveInventory.MAX_BYTES) {
            throw new IllegalArgumentException("Sysdiagnose status exceeds limit");
        }
        Path dir = DurableFileIo.createPrivateTempDirectory(parent, "apple-watch-bridge-sysdiagnose-status-");
        Path file = DurableFileIo.createPrivateFile(dir.resolve("type-" + type + ".bin"));
        Files.write(file, payload);
        return file;
    }

    void reset() { requested = false; }
}
