package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.file.Path;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class HealthHistoryBackfillTest {
    @Rule public final TemporaryFolder directory = new TemporaryFolder();
    private static final UUID PAIR = new UUID(0, 1), LOCAL = new UUID(0, 2), PEER = new UUID(0, 3);

    @Test public void rewindIsResumableAndLeavesLiveAnchorsIntact() throws Exception {
        Path root = directory.getRoot().toPath();
        var live = new HealthSyncAnchorStore(root.resolve("live"));
        live.write(PAIR, LOCAL, PEER, Map.of(4L, 40L));
        var history = new HealthHistoryBackfill(root.resolve("history"));
        assertTrue(history.start(PAIR, LOCAL, PEER, live.read(PAIR, LOCAL, PEER)));
        assertEquals(Map.of(4L, 0L), history.anchors(PAIR, LOCAL, PEER));
        assertEquals(HealthHistoryBackfill.Progress.NONE, advance(history, "0a06080210141828")); // gap
        assertEquals(HealthHistoryBackfill.Progress.NONE, advance(history, "0a080802100018143001")); // speculative
        assertEquals(HealthHistoryBackfill.Progress.NONE, advance(history, "0a080802100018143801")); // intermediate
        assertEquals(HealthHistoryBackfill.Progress.ADVANCED, advance(history, "0a06080210001814"));

        history = new HealthHistoryBackfill(root.resolve("history"));
        assertTrue(history.start(PAIR, LOCAL, PEER, Map.of(4L, 100L)));
        assertEquals(Map.of(4L, 20L), history.anchors(PAIR, LOCAL, PEER));
        assertEquals(HealthHistoryBackfill.Progress.COMPLETE, advance(history, "0a06080210141829"));
        assertFalse(history.active(PAIR, LOCAL, PEER));
        assertEquals(Map.of(4L, 40L), live.read(PAIR, LOCAL, PEER));
    }

    @Test public void emptyOrForeignLiveScopeDoesNotStartReplay() throws Exception {
        var history = new HealthHistoryBackfill(directory.getRoot().toPath());
        assertFalse(history.start(PAIR, LOCAL, PEER, Map.of()));
        assertTrue(history.start(PAIR, LOCAL, PEER, Map.of(4L, 40L)));
        assertFalse(history.active(PAIR, LOCAL, new UUID(0, 4)));
        assertFalse(history.active(new UUID(0, 5), LOCAL, PEER));
    }

    @Test public void statusOnlyCompletionClearsActiveReplayWithoutAdvancingLiveAnchors() throws Exception {
        var history = new HealthHistoryBackfill(directory.getRoot().toPath());
        assertFalse(history.complete(PAIR, LOCAL, PEER));
        assertTrue(history.start(PAIR, LOCAL, PEER, Map.of(4L, 40L)));
        assertTrue(history.active(PAIR, LOCAL, PEER));
        assertTrue(history.complete(PAIR, LOCAL, PEER));
        assertFalse(history.active(PAIR, LOCAL, PEER));
    }

    private static HealthHistoryBackfill.Progress advance(HealthHistoryBackfill backfill, String wire) throws Exception {
        try (var page = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.CHANGE_SET,
                HexFormat.of().parseHex(wire))) {
            return backfill.advance(PAIR, LOCAL, PEER, page);
        }
    }
}
