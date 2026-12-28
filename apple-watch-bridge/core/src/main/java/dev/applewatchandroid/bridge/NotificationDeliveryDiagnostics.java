package dev.applewatchandroid.bridge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Thread-safe bounded ring buffer of strictly content-free notification delivery telemetry.
 *
 * <p>Never stores notification titles, bodies, sender names, reply text, action labels, or UUIDs.
 * Every recorded {@code sectionId} is validated as an Android-style package identifier and every
 * {@code detailCode} is strictly bounded to short lowercase ASCII machine codes.</p>
 */
final class NotificationDeliveryDiagnostics {
    static final int DEFAULT_CAPACITY = 20;
    static final int MAX_CAPACITY = 200;
    static final int MAX_DETAIL_CODE_LENGTH = 32;
    static final String UNKNOWN_SECTION = "unknown";
    static final String DEFAULT_DETAIL_CODE = "none";
    static final String INVALID_DETAIL_CODE = "invalid";

    enum EventKind {
        QUEUED,
        APP_ACK,
        LIGHTS_PLAYED,
        LIGHTS_SUPPRESSED,
        FAILED,
        EXPIRED,
        REJECTED,
        DISMISSED_FROM_WATCH,
        REPLIED_FROM_WATCH,
        ACTION_FROM_WATCH,
        SNOOZED_FROM_WATCH,
        IMAGE_ATTACHED,
        IMAGE_DROPPED
    }

    record Entry(long timestampMs, String sectionId, EventKind kind, String detailCode) {
        Entry {
            if (kind == null) {
                throw new IllegalArgumentException("Missing diagnostic event kind");
            }
            timestampMs = Math.max(0L, timestampMs);
            sectionId = sanitizeSectionId(sectionId);
            detailCode = sanitizeDetailCode(detailCode);
        }
    }

    private final Entry[] ring;
    private int head;
    private int size;

    NotificationDeliveryDiagnostics() {
        this(DEFAULT_CAPACITY);
    }

    NotificationDeliveryDiagnostics(int capacity) {
        if (capacity < 1 || capacity > MAX_CAPACITY) {
            throw new IllegalArgumentException("Invalid diagnostics capacity");
        }
        this.ring = new Entry[capacity];
    }

    int capacity() {
        return ring.length;
    }

    synchronized int size() {
        return size;
    }

    synchronized void record(long timestampMs, String sectionId, EventKind kind, String detailCode) {
        if (kind == null) {
            throw new IllegalArgumentException("Missing diagnostic event kind");
        }
        Entry entry = new Entry(timestampMs, sectionId, kind, detailCode);
        if (size < ring.length) {
            ring[(head + size) % ring.length] = entry;
            size++;
        } else {
            ring[head] = entry;
            head = (head + 1) % ring.length;
        }
    }

    /** Returns an immutable chronological snapshot (oldest first, newest last). */
    synchronized List<Entry> snapshot() {
        if (size == 0) {
            return List.of();
        }
        List<Entry> result = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            result.add(ring[(head + i) % ring.length]);
        }
        return List.copyOf(result);
    }

    synchronized void clear() {
        Arrays.fill(ring, null);
        head = 0;
        size = 0;
    }

    /**
     * Accepts only valid package-style identifiers (e.g. {@code com.whatsapp}). Rejects UUIDs,
     * contact names, titles, whitespace, and malformed strings to guarantee zero PII leakage.
     */
    static String sanitizeSectionId(String sectionId) {
        if (sectionId == null || !NotificationRelayPolicy.validPackage(sectionId)) {
            return UNKNOWN_SECTION;
        }
        return sectionId;
    }

    /**
     * Accepts only short lowercase ASCII machine codes matching {@code [a-z0-9_.-]{1,32}}.
     * Rejects mixed-case prose, whitespace, UUIDs (36 chars), and any non-ASCII text without
     * trying to strip/salvage input that might contain user content.
     */
    static String sanitizeDetailCode(String detailCode) {
        if (detailCode == null || detailCode.isEmpty()) {
            return DEFAULT_DETAIL_CODE;
        }
        if (detailCode.length() > MAX_DETAIL_CODE_LENGTH) {
            return INVALID_DETAIL_CODE;
        }
        for (int i = 0; i < detailCode.length(); i++) {
            char c = detailCode.charAt(i);
            boolean valid = (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '_' || c == '.' || c == '-';
            if (!valid) {
                return INVALID_DETAIL_CODE;
            }
        }
        return detailCode;
    }
}
