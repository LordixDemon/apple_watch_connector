package dev.applewatchandroid.bridge;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * One non-replayed EventKitSync reset/delta session (start -> batches -> end).
 * Transport acceptance does not prove the Watch applied the change; only an accepted
 * END response moves the session to {@link Stage#APPLIED}.
 */
final class EventKitSyncSession implements AutoCloseable {
    enum Stage { START_READY, START_WAIT, BATCH_READY, BATCH_WAIT, END_READY, END_WAIT, APPLIED, REJECTED, UNKNOWN }

    private static final int FRAME_OVERHEAD_BYTES = 4096;
    private final UUID pair, epoch;
    /**
     * EventKitSync is a separate CompanionSync service on the Watch with its own
     * SYPeer identity, so this is learned from the first correlated reply.
     */
    private UUID watchPeer;
    private final String session;
    private final boolean reset;
    private final double timeoutSeconds;
    private final List<List<EventKitSyncProtocol.ChangeEnvelope>> batches;
    private Stage stage = Stage.START_READY;
    private UUID pendingIdentifier;
    private UUID phonePeer, phoneGeneration;
    private long lastSequence;
    private int batchIndex;
    private long lastNow, deadline;
    private boolean packetPrepared;
    private boolean packetSent;
    private boolean closed;

    EventKitSyncSession(UUID pair, UUID epoch, UUID watchPeer, String session, boolean reset,
                        double timeoutSeconds, List<EventKitSyncProtocol.ChangeEnvelope> changes, long elapsedMs) {
        if (pair == null || epoch == null || changes == null || changes.isEmpty()
                || elapsedMs < 0 || !Double.isFinite(timeoutSeconds)
                || timeoutSeconds < EventKitSyncProtocol.MIN_TIMEOUT
                || timeoutSeconds > EventKitSyncProtocol.MAX_TIMEOUT
                || session == null || !session.matches("[WP][0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{3}")) {
            throw invalid();
        }
        this.pair = pair;
        this.epoch = epoch;
        this.watchPeer = watchPeer;
        this.session = session;
        this.reset = reset;
        this.timeoutSeconds = timeoutSeconds;
        this.batches = partition(changes);
        long timeoutMs = Math.round(timeoutSeconds * 1000.0);
        if (elapsedMs > Long.MAX_VALUE - timeoutMs) throw invalid();
        this.lastNow = elapsedMs;
        this.deadline = elapsedMs + timeoutMs;
    }

    UUID pair() { return pair; }
    UUID epoch() { return epoch; }
    UUID watchPeer() { return watchPeer; }
    Stage stage() { return stage; }
    String session() { return session; }
    boolean reset() { return reset; }
    int batchCount() { return batches.size(); }
    int currentBatchIndex() { return batchIndex; }
    boolean hasSentPacket() { return packetSent; }
    boolean terminal() { return stage == Stage.APPLIED || stage == Stage.REJECTED || stage == Stage.UNKNOWN; }

    byte[] prepare(byte[] header, long elapsedMs) {
        tick(elapsedMs);
        if (closed || terminal() || packetPrepared) throw invalid();
        var identity = ClockFaceSyncHeaderCodec.decode(header);
        if (identity.version() != 2 || identity.sequence() < 1
                || identity.peer().equals(watchPeer) || identity.sequence() <= lastSequence
                || phonePeer != null && (!phonePeer.equals(identity.peer()) || !phoneGeneration.equals(identity.generation()))) {
            throw invalid();
        }
        byte[] packet;
        if (stage == Stage.START_READY) {
            packet = EventKitSyncProtocol.start(header, session, reset, timeoutSeconds);
        } else if (stage == Stage.BATCH_READY) {
            packet = EventKitSyncProtocol.batch(header, session, batchIndex, batches.get(batchIndex));
        } else if (stage == Stage.END_READY) {
            packet = EventKitSyncProtocol.end(header, session);
        } else {
            throw invalid();
        }
        phonePeer = identity.peer();
        phoneGeneration = identity.generation();
        lastSequence = identity.sequence();
        packetPrepared = true;
        return packet;
    }

    void sent(UUID identifier, long elapsedMs) {
        tick(elapsedMs);
        if (closed || terminal() || identifier == null || !packetPrepared) throw invalid();
        stage = switch (stage) {
            case START_READY -> Stage.START_WAIT;
            case BATCH_READY -> Stage.BATCH_WAIT;
            case END_READY -> Stage.END_WAIT;
            default -> throw invalid();
        };
        pendingIdentifier = identifier;
        packetPrepared = false;
        packetSent = true;
    }

    /** Returns true when the packet was correlated with the pending request (even if malformed). */
    boolean response(String topic, int flags, UUID identifier, byte[] bytes, long elapsedMs) {
        tick(elapsedMs);
        if (closed || terminal() || pendingIdentifier == null || !pendingIdentifier.equals(identifier)
                || !NativeEventKitSyncCodec.TOPIC.equals(topic)
                || (flags & IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE) != 0) {
            return false;
        }
        try {
            var reply = EventKitSyncProtocol.parseResponse(bytes);
            int expected = switch (stage) {
                case START_WAIT -> EventKitSyncProtocol.START;
                case BATCH_WAIT -> EventKitSyncProtocol.BATCH;
                case END_WAIT -> EventKitSyncProtocol.END;
                default -> throw invalid();
            };
            UUID replyPeer = reply.header().peer();
            if (reply.type() != expected || !session.equals(reply.session())
                    || replyPeer == null || replyPeer.equals(phonePeer)
                    || watchPeer != null && !watchPeer.equals(replyPeer)
                    || expected == EventKitSyncProtocol.BATCH && reply.index() != batchIndex) {
                return false;
            }
            if (watchPeer == null) watchPeer = replyPeer;
            pendingIdentifier = null;
            if (!reply.accepted() || reply.hasError() || reply.didRollback()) {
                // A batch/end error may follow a partially applied reset; never auto-replay.
                stage = expected == EventKitSyncProtocol.START ? Stage.REJECTED : Stage.UNKNOWN;
            } else if (stage == Stage.START_WAIT) {
                stage = Stage.BATCH_READY;
            } else if (stage == Stage.BATCH_WAIT) {
                batchIndex++;
                stage = batchIndex < batches.size() ? Stage.BATCH_READY : Stage.END_READY;
            } else {
                stage = Stage.APPLIED;
            }
        } catch (IllegalArgumentException malformed) {
            pendingIdentifier = null;
            stage = Stage.UNKNOWN;
        }
        return true;
    }

    void tick(long elapsedMs) {
        if (elapsedMs < 0 || elapsedMs < lastNow || elapsedMs >= deadline) {
            if (!terminal()) {
                stage = Stage.UNKNOWN;
                pendingIdentifier = null;
            }
        }
        lastNow = Math.max(lastNow, elapsedMs);
    }

    void disconnected() {
        if (!terminal()) {
            stage = Stage.UNKNOWN;
            pendingIdentifier = null;
        }
    }

    @Override public void close() {
        disconnected();
        closed = true;
        for (var batch : batches) {
            for (var change : batch) {
                if (change.changeData() != null) java.util.Arrays.fill(change.changeData(), (byte) 0);
            }
        }
    }

    private static List<List<EventKitSyncProtocol.ChangeEnvelope>> partition(
            List<EventKitSyncProtocol.ChangeEnvelope> changes) {
        List<List<EventKitSyncProtocol.ChangeEnvelope>> result = new ArrayList<>();
        List<EventKitSyncProtocol.ChangeEnvelope> current = new ArrayList<>();
        int bytes = 0;
        for (var change : changes) {
            byte[] encoded = EventKitSyncProtocol.encodeChange(change);
            int size;
            try {
                size = encoded.length + 8;
            } finally {
                java.util.Arrays.fill(encoded, (byte) 0);
            }
            if (size > EventKitSyncProtocol.MAX_BATCH_BYTES - FRAME_OVERHEAD_BYTES) throw invalid();
            if (!current.isEmpty() && (current.size() >= EventKitSyncProtocol.MAX_CHANGES
                    || bytes + size > EventKitSyncProtocol.MAX_BATCH_BYTES - FRAME_OVERHEAD_BYTES)) {
                result.add(List.copyOf(current));
                if (result.size() > 129) throw invalid();
                current.clear();
                bytes = 0;
            }
            current.add(change);
            bytes += size;
        }
        if (!current.isEmpty()) {
            result.add(List.copyOf(current));
            if (result.size() > 129) throw invalid();
        }
        return List.copyOf(result);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid EventKit sync session transition");
    }
}
