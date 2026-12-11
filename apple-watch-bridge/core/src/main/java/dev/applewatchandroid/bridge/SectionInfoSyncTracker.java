package dev.applewatchandroid.bridge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Pure-Java, ACK-gated per-section synchronization state machine for
 * {@code com.apple.private.alloy.bulletindistributor.settings}.
 *
 * <p>Key guarantees:</p>
 * <ul>
 *   <li>{@code ackedStateHash} and {@code ackedIconHash} are updated <em>only</em> on
 *       {@link #onAcked(UUID)} (IDS {@code APP_ACK_RECEIVED}) or Watch-originated state updates
 *       ({@link #markWatchObserved(String, String)}), never on enqueue.</li>
 *   <li>Once an app's icon has been ACKed in the current transport epoch, subsequent metadata-only
 *       changes (allow/quiet/off/grouping/sound) plan {@link SyncDecision#SEND_STRIPPED}
 *       ({@code iconsStripped = true}) without re-uploading PNG bytes.</li>
 *   <li>Eliminates the Class-D vs Class-C first-bulletin race: {@link #shouldHoldBulletin(String, long)}
 *       holds a bulletin only while the section's initial sync in this epoch is in-flight for less than
 *       {@link #SECTION_WAIT_DEADLINE_MS} (1,500 ms), releasing immediately on ACK, failure, or timeout.</li>
 *   <li>Failed syncs back off across {@link #BACKOFF_MS} up to {@link #MAX_ATTEMPTS} attempts per
 *       desired state per epoch, and clear cleanly on {@link #reset()}.</li>
 * </ul>
 */
public final class SectionInfoSyncTracker {

    public static final long[] BACKOFF_MS = {2_000L, 5_000L, 15_000L, 30_000L};
    public static final int MAX_ATTEMPTS = BACKOFF_MS.length;
    public static final long SECTION_WAIT_DEADLINE_MS = 1_500L;
    public static final int DEFAULT_MAX_SECTIONS = 128;

    public enum SyncDecision {
        UP_TO_DATE,
        IN_FLIGHT,
        RETRY_BACKOFF,
        EXHAUSTED,
        SEND_FULL,
        SEND_STRIPPED
    }

    public record Plan(SyncDecision decision, boolean iconsStripped, long retryDelayMs) {
        public boolean shouldSend() {
            return decision == SyncDecision.SEND_FULL || decision == SyncDecision.SEND_STRIPPED;
        }
    }

    private static final class Entry {
        String ackedStateHash;
        String ackedIconHash;
        boolean ackedInEpoch;

        UUID inFlightRequestId;
        long inFlightSinceMs;
        String inFlightStateHash;
        String inFlightIconHash;
        boolean inFlightIconsStripped;

        String desiredKey;
        int attempts;
        long nextRetryAtMs;
    }

    private final int maxSections;
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>(32, 0.75f, true);
    private final Map<UUID, String> inFlightByRequest = new HashMap<>();
    private final Set<String> pendingSectionSyncs = new LinkedHashSet<>();
    private final Set<String> explicitPendingSyncs = new LinkedHashSet<>();
    private int sectionInfoResponsesObserved;
    private long lastSectionInfoResponseAtMs;

    public SectionInfoSyncTracker() {
        this(DEFAULT_MAX_SECTIONS);
    }

    public SectionInfoSyncTracker(int maxSections) {
        if (maxSections < 1) {
            throw new IllegalArgumentException("maxSections must be positive");
        }
        this.maxSections = maxSections;
    }

    /**
     * Decides whether {@code sectionId} needs to transmit a {@code SectionInfo} update right now.
     *
     * @param sectionId non-blank section identifier
     * @param stateHash deterministic hash of section metadata (display name + policy/prefs)
     * @param iconHash  deterministic hash of rendered icon variants for the active Watch profile,
     *                  or {@code null} when no icon is available
     * @param nowMs     monotonic clock milliseconds
     */
    public synchronized Plan planSync(String sectionId, String stateHash, String iconHash, long nowMs) {
        requireSectionId(sectionId);
        if (stateHash == null) {
            throw new IllegalArgumentException("Missing stateHash");
        }
        String normalizedIcon = normalizeOptional(iconHash);
        Entry entry = entries.get(sectionId);
        if (entry != null && entry.inFlightRequestId != null) {
            return new Plan(SyncDecision.IN_FLIGHT, false, 0L);
        }

        boolean stateMatches = entry != null && stateHash.equals(entry.ackedStateHash);
        boolean iconMatches = normalizedIcon == null
                || (entry != null && normalizedIcon.equals(entry.ackedIconHash));
        if (stateMatches && iconMatches) {
            if (entry != null) {
                entry.attempts = 0;
                entry.nextRetryAtMs = 0L;
                entry.desiredKey = null;
            }
            pendingSectionSyncs.remove(sectionId);
            explicitPendingSyncs.remove(sectionId);
            return new Plan(SyncDecision.UP_TO_DATE, false, 0L);
        }

        String desiredKey = desiredKey(stateHash, normalizedIcon);
        if (entry != null) {
            if (desiredKey.equals(entry.desiredKey)) {
                if (entry.attempts >= MAX_ATTEMPTS) {
                    pendingSectionSyncs.remove(sectionId);
                    explicitPendingSyncs.remove(sectionId);
                    return new Plan(SyncDecision.EXHAUSTED, false, Long.MAX_VALUE);
                }
                if (entry.nextRetryAtMs > nowMs) {
                    explicitPendingSyncs.remove(sectionId);
                    return new Plan(SyncDecision.RETRY_BACKOFF, false, entry.nextRetryAtMs - nowMs);
                }
            } else {
                // Desired metadata or icon changed: grant a fresh retry budget.
                entry.attempts = 0;
                entry.nextRetryAtMs = 0L;
            }
        }

        boolean canStripIcons = entry != null
                && entry.ackedIconHash != null
                && (normalizedIcon == null || normalizedIcon.equals(entry.ackedIconHash));
        if (canStripIcons) {
            return new Plan(SyncDecision.SEND_STRIPPED, true, 0L);
        }
        return new Plan(SyncDecision.SEND_FULL, false, 0L);
    }

    /**
     * Records that a {@code SectionInfo} sync request has been enqueued onto the transport.
     * Does <em>not</em> update {@code ackedStateHash} or {@code ackedIconHash}.
     */
    public synchronized void onSent(
            String sectionId,
            UUID requestId,
            String stateHash,
            String iconHash,
            boolean iconsStripped,
            long nowMs) {
        requireSectionId(sectionId);
        Objects.requireNonNull(requestId, "requestId");
        if (stateHash == null) {
            throw new IllegalArgumentException("Missing stateHash");
        }
        String normalizedIcon = normalizeOptional(iconHash);
        Entry entry = getOrCreateEntry(sectionId);
        if (entry.inFlightRequestId != null) {
            inFlightByRequest.remove(entry.inFlightRequestId);
        }
        String desiredKey = desiredKey(stateHash, normalizedIcon);
        if (!desiredKey.equals(entry.desiredKey)) {
            entry.attempts = 0;
            entry.nextRetryAtMs = 0L;
            entry.desiredKey = desiredKey;
        }
        entry.inFlightRequestId = requestId;
        entry.inFlightSinceMs = nowMs;
        entry.inFlightStateHash = stateHash;
        entry.inFlightIconHash = iconsStripped ? null : normalizedIcon;
        entry.inFlightIconsStripped = iconsStripped;
        inFlightByRequest.put(requestId, sectionId);
        pendingSectionSyncs.remove(sectionId);
        explicitPendingSyncs.remove(sectionId);
    }

    /**
     * Records a local enqueue failure (e.g., outbound queue busy) so backoff retry schedules cleanly.
     */
    public synchronized void onEnqueueFailed(
            String sectionId,
            String stateHash,
            String iconHash,
            long nowMs) {
        requireSectionId(sectionId);
        if (stateHash == null) {
            throw new IllegalArgumentException("Missing stateHash");
        }
        String normalizedIcon = normalizeOptional(iconHash);
        Entry entry = getOrCreateEntry(sectionId);
        String desiredKey = desiredKey(stateHash, normalizedIcon);
        if (!desiredKey.equals(entry.desiredKey)) {
            entry.attempts = 0;
            entry.desiredKey = desiredKey;
        }
        explicitPendingSyncs.remove(sectionId);
        advanceFailureBackoff(sectionId, entry, nowMs);
    }

    /**
     * Commits {@code ackedStateHash} (and {@code ackedIconHash} when icons were not stripped)
     * upon IDS {@code APP_ACK_RECEIVED} for {@code requestId}.
     *
     * @return the ACKed {@code sectionId}, or {@code null} if {@code requestId} was not tracked.
     */
    public synchronized String onAcked(UUID requestId) {
        if (requestId == null) {
            return null;
        }
        String sectionId = inFlightByRequest.remove(requestId);
        if (sectionId == null) {
            return null;
        }
        Entry entry = entries.get(sectionId);
        if (entry != null && requestId.equals(entry.inFlightRequestId)) {
            entry.ackedStateHash = entry.inFlightStateHash;
            if (!entry.inFlightIconsStripped) {
                entry.ackedIconHash = entry.inFlightIconHash;
            }
            entry.ackedInEpoch = true;
            clearInFlightFields(entry);
            entry.attempts = 0;
            entry.nextRetryAtMs = 0L;
        }
        return sectionId;
    }

    /**
     * Handles {@code FAILED}, {@code REJECTED}, {@code EXPIRED}, or {@code UNKNOWN} for a tracked request.
     * Releases any held bulletin immediately and schedules backoff retry if attempts remain.
     *
     * @return the failed {@code sectionId}, or {@code null} if {@code requestId} was not tracked.
     */
    public synchronized String onFailed(UUID requestId, long nowMs) {
        if (requestId == null) {
            return null;
        }
        String sectionId = inFlightByRequest.remove(requestId);
        if (sectionId == null) {
            return null;
        }
        Entry entry = entries.get(sectionId);
        if (entry != null && requestId.equals(entry.inFlightRequestId)) {
            clearInFlightFields(entry);
            advanceFailureBackoff(sectionId, entry, nowMs);
        }
        return sectionId;
    }

    /**
     * Releases an in-flight request on failure without incrementing backoff or adding
     * {@code sectionId} to background retry queues (used for synthetic/test sections).
     *
     * @return the failed {@code sectionId}, or {@code null} if {@code requestId} was not tracked.
     */
    public synchronized String onFailedWithoutRetry(UUID requestId) {
        if (requestId == null) {
            return null;
        }
        String sectionId = inFlightByRequest.remove(requestId);
        if (sectionId == null) {
            return null;
        }
        Entry entry = entries.get(sectionId);
        if (entry != null && requestId.equals(entry.inFlightRequestId)) {
            clearInFlightFields(entry);
        }
        return sectionId;
    }

    /**
     * Marks a section's metadata state as already observed/initiated by the Watch itself,
     * suppressing an echo {@code SectionInfo} sync back to Watch while preserving {@code ackedIconHash}.
     */
    public synchronized void markWatchObserved(String sectionId, String stateHash) {
        requireSectionId(sectionId);
        if (stateHash == null) {
            throw new IllegalArgumentException("Missing stateHash");
        }
        Entry entry = getOrCreateEntry(sectionId);
        if (entry.inFlightRequestId != null) {
            inFlightByRequest.remove(entry.inFlightRequestId);
            clearInFlightFields(entry);
        }
        entry.ackedStateHash = stateHash;
        entry.attempts = 0;
        entry.nextRetryAtMs = 0L;
        entry.desiredKey = null;
        pendingSectionSyncs.remove(sectionId);
        explicitPendingSyncs.remove(sectionId);
    }

    /**
     * Enqueues {@code sectionId} for background/proactive synchronization (e.g., settings toggle
     * or reconnect sync of customized/blocked apps).
     */
    public synchronized void markPendingSync(String sectionId) {
        requireSectionId(sectionId);
        if (pendingSectionSyncs.size() < maxSections || pendingSectionSyncs.contains(sectionId)) {
            pendingSectionSyncs.add(sectionId);
            explicitPendingSyncs.add(sectionId);
        }
    }

    /**
     * Returns pending sections that are currently eligible to sync (not in-flight; explicit
     * user/policy pending syncs are always returned so {@link #planSync} can evaluate changed state,
     * while failure retries respect backoff and {@link #MAX_ATTEMPTS}).
     */
    public synchronized List<String> duePendingSyncs(long nowMs) {
        if (pendingSectionSyncs.isEmpty()) {
            return List.of();
        }
        List<String> due = new ArrayList<>();
        Iterator<String> it = pendingSectionSyncs.iterator();
        while (it.hasNext()) {
            String sectionId = it.next();
            Entry entry = entries.get(sectionId);
            if (entry == null) {
                due.add(sectionId);
                continue;
            }
            if (entry.inFlightRequestId != null) {
                continue;
            }
            if (explicitPendingSyncs.contains(sectionId)) {
                due.add(sectionId);
                continue;
            }
            if (entry.attempts >= MAX_ATTEMPTS) {
                it.remove();
                continue;
            }
            if (entry.nextRetryAtMs <= nowMs) {
                due.add(sectionId);
            }
        }
        return List.copyOf(due);
    }

    /**
     * Clears any ACKed/in-flight/retry state for {@code sectionId} (e.g., on Watch {@code RemoveSection}),
     * so the next notification re-syncs full metadata and crisp icon variants.
     */
    public synchronized void invalidate(String sectionId) {
        if (sectionId == null || sectionId.isBlank()) {
            return;
        }
        Entry removed = entries.remove(sectionId);
        if (removed != null && removed.inFlightRequestId != null) {
            inFlightByRequest.remove(removed.inFlightRequestId);
        }
        pendingSectionSyncs.remove(sectionId);
        explicitPendingSyncs.remove(sectionId);
    }

    /**
     * Returns {@code true} if a bulletin for {@code sectionId} should wait briefly for an in-flight
     * initial {@code SectionInfo} sync (Class-D) before dispatching on Class-C.
     */
    public synchronized boolean shouldHoldBulletin(String sectionId, long nowMs) {
        return holdRemainingMs(sectionId, nowMs) > 0L;
    }

    /**
     * Remaining hold window in milliseconds ({@code 0} when not held, already ACKed in this epoch,
     * not in-flight, or once {@link #SECTION_WAIT_DEADLINE_MS} has elapsed).
     */
    public synchronized long holdRemainingMs(String sectionId, long nowMs) {
        if (sectionId == null || sectionId.isBlank()) {
            return 0L;
        }
        Entry entry = entries.get(sectionId);
        if (entry == null || entry.ackedInEpoch || entry.inFlightRequestId == null) {
            return 0L;
        }
        long elapsed = nowMs - entry.inFlightSinceMs;
        if (elapsed < 0L) {
            elapsed = 0L;
        }
        if (elapsed >= SECTION_WAIT_DEADLINE_MS) {
            return 0L;
        }
        return SECTION_WAIT_DEADLINE_MS - elapsed;
    }

    /**
     * Minimum delay in milliseconds until the next explicit pending sync or backed-off section
     * retry becomes due, or {@link Long#MAX_VALUE} if nothing is waiting.
     */
    public synchronized long nextRetryDelayMs(long nowMs) {
        if (pendingSectionSyncs.isEmpty()) {
            return Long.MAX_VALUE;
        }
        long earliest = Long.MAX_VALUE;
        for (String sectionId : pendingSectionSyncs) {
            Entry entry = entries.get(sectionId);
            if (entry == null) {
                return 0L;
            }
            if (entry.inFlightRequestId != null) {
                continue;
            }
            if (explicitPendingSyncs.contains(sectionId)) {
                return 0L;
            }
            if (entry.attempts >= MAX_ATTEMPTS || entry.nextRetryAtMs == Long.MAX_VALUE) {
                continue;
            }
            if (entry.nextRetryAtMs <= nowMs) {
                return 0L;
            }
            earliest = Math.min(earliest, entry.nextRetryAtMs - nowMs);
        }
        return earliest;
    }

    /** Resets retry counters/backoff windows (e.g., on manual "Retry Pending Delivery"). */
    public synchronized void clearRetries() {
        for (Map.Entry<String, Entry> pair : entries.entrySet()) {
            Entry entry = pair.getValue();
            if (entry.attempts > 0) {
                entry.attempts = 0;
                entry.nextRetryAtMs = 0L;
                if (entry.inFlightRequestId == null && entry.desiredKey != null
                        && pendingSectionSyncs.size() < maxSections) {
                    pendingSectionSyncs.add(pair.getKey());
                }
            }
        }
    }

    /** Records an inbound {@code BLTPBSetSectionInfoResponse} observation from Watch. */
    public synchronized void onSectionInfoResponseObserved(long nowMs) {
        sectionInfoResponsesObserved++;
        lastSectionInfoResponseAtMs = nowMs;
    }

    public synchronized int sectionInfoResponsesObserved() {
        return sectionInfoResponsesObserved;
    }

    public synchronized long lastSectionInfoResponseAtMs() {
        return lastSectionInfoResponseAtMs;
    }

    /** Resets all epoch-scoped tracking state on transport disconnect or epoch change. */
    public synchronized void reset() {
        entries.clear();
        inFlightByRequest.clear();
        pendingSectionSyncs.clear();
        explicitPendingSyncs.clear();
        sectionInfoResponsesObserved = 0;
        lastSectionInfoResponseAtMs = 0L;
    }

    public synchronized boolean isTrackedRequest(UUID requestId) {
        return requestId != null && inFlightByRequest.containsKey(requestId);
    }

    public synchronized boolean isInFlight(String sectionId) {
        Entry entry = sectionId == null ? null : entries.get(sectionId);
        return entry != null && entry.inFlightRequestId != null;
    }

    public synchronized int inFlightCount() {
        return inFlightByRequest.size();
    }

    public synchronized int trackedSectionCount() {
        return entries.size();
    }

    public synchronized String ackedStateHash(String sectionId) {
        Entry entry = sectionId == null ? null : entries.get(sectionId);
        return entry == null ? null : entry.ackedStateHash;
    }

    public synchronized String ackedIconHash(String sectionId) {
        Entry entry = sectionId == null ? null : entries.get(sectionId);
        return entry == null ? null : entry.ackedIconHash;
    }

    public synchronized int attempts(String sectionId) {
        Entry entry = sectionId == null ? null : entries.get(sectionId);
        return entry == null ? 0 : entry.attempts;
    }

    private Entry getOrCreateEntry(String sectionId) {
        Entry entry = entries.get(sectionId);
        if (entry != null) {
            return entry;
        }
        if (entries.size() >= maxSections) {
            evictOne();
        }
        entry = new Entry();
        entries.put(sectionId, entry);
        return entry;
    }

    private void evictOne() {
        // Prefer evicting the least-recently-used idle section over an actively in-flight one.
        String victim = null;
        for (Map.Entry<String, Entry> pair : entries.entrySet()) {
            if (pair.getValue().inFlightRequestId == null) {
                victim = pair.getKey();
                break;
            }
        }
        if (victim == null && !entries.isEmpty()) {
            victim = entries.keySet().iterator().next();
        }
        if (victim != null) {
            invalidate(victim);
        }
    }

    private void advanceFailureBackoff(String sectionId, Entry entry, long nowMs) {
        entry.attempts++;
        if (entry.attempts >= MAX_ATTEMPTS) {
            entry.nextRetryAtMs = Long.MAX_VALUE;
            if (!explicitPendingSyncs.contains(sectionId)) {
                pendingSectionSyncs.remove(sectionId);
            }
        } else {
            long delay = BACKOFF_MS[Math.min(entry.attempts - 1, BACKOFF_MS.length - 1)];
            entry.nextRetryAtMs = nowMs + delay;
            if (pendingSectionSyncs.size() < maxSections || pendingSectionSyncs.contains(sectionId)) {
                pendingSectionSyncs.add(sectionId);
            }
        }
    }

    private static void clearInFlightFields(Entry entry) {
        entry.inFlightRequestId = null;
        entry.inFlightSinceMs = 0L;
        entry.inFlightStateHash = null;
        entry.inFlightIconHash = null;
        entry.inFlightIconsStripped = false;
    }

    private static String desiredKey(String stateHash, String normalizedIcon) {
        return stateHash + "\u0000" + (normalizedIcon == null ? "" : normalizedIcon);
    }

    private static String normalizeOptional(String value) {
        return (value == null || value.isEmpty()) ? null : value;
    }

    private static void requireSectionId(String sectionId) {
        if (sectionId == null || sectionId.isBlank() || sectionId.length() > 256) {
            throw new IllegalArgumentException("Invalid sectionId");
        }
    }
}
