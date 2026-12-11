package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

/** A replay cursor bounded by the live anchors present when the user requested history. */
final class HealthHistoryBackfill {
    private final HealthSyncAnchorStore target;
    private final HealthSyncAnchorStore cursor;

    HealthHistoryBackfill(Path directory) {
        target = new HealthSyncAnchorStore(directory.resolve("target"));
        cursor = new HealthSyncAnchorStore(directory.resolve("cursor"));
    }

    synchronized boolean start(UUID pair, UUID local, UUID peer, Map<Long, Long> live) throws IOException {
        if (active(pair, local, peer)) return true;
        if (live.isEmpty()) return false;
        cursor.write(pair, local, peer, Map.of());
        target.write(pair, local, peer, live);
        return true;
    }

    synchronized boolean active(UUID pair, UUID local, UUID peer) {
        return !target.read(pair, local, peer).isEmpty();
    }

    synchronized Map<Long, Long> anchors(UUID pair, UUID local, UUID peer) {
        var replay = new java.util.TreeMap<Long, Long>();
        for (Long entity : target.read(pair, local, peer).keySet()) replay.put(entity, 0L);
        replay.putAll(cursor.read(pair, local, peer));
        return replay;
    }

    enum Progress { NONE, ADVANCED, COMPLETE }

    synchronized Progress advance(UUID pair, UUID local, UUID peer, NativeHealthChangesCodec.Node changeSet) throws IOException {
        var end = target.read(pair, local, peer);
        if (end.isEmpty()) return Progress.NONE;
        var current = anchors(pair, local, peer);
        boolean advanced = false;
        for (var change : changeSet.children(1)) {
            Long entity = HealthSyncAnchorStore.entityCode(change);
            if (entity == null || !end.containsKey(entity) || Boolean.TRUE.equals(change.bool(6))) continue;
            if (change.int64(7) != null && !Boolean.TRUE.equals(change.bool(8))) continue;
            Long start = change.int64(2), stop = change.int64(3);
            long previous = current.get(entity);
            if (start == null || stop == null || start < 0 || previous >= end.get(entity) || stop <= previous || stop < start
                    || (start > previous && start - previous > 1)) continue;
            current.put(entity, Math.min(stop, end.get(entity)));
            advanced = true;
        }
        if (!advanced) return Progress.NONE;
        cursor.write(pair, local, peer, current);
        if (end.entrySet().stream().allMatch(entry -> current.get(entry.getKey()) >= entry.getValue())) {
            target.write(pair, local, peer, Map.of());
            return Progress.COMPLETE;
        }
        return Progress.ADVANCED;
    }

    /** Completes an active backfill when the Watch responds STATUS_ONLY with no further retained history. */
    synchronized boolean complete(UUID pair, UUID local, UUID peer) throws IOException {
        if (!active(pair, local, peer)) return false;
        target.write(pair, local, peer, Map.of());
        return true;
    }
}
