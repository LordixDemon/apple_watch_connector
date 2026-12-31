package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Stateful Coherence CRDT v5 codec for the Watch Weather app's synced saved locations
 * ({@code group.com.apple.weather} / {@code phoneData} &amp; {@code watchData}).
 *
 * <p>Allocates monotonic per-pair OR-Set dots, register timestamps, sequence character/addedBy
 * clocks, and ordered-set position generations without reusing deleted dots, and decodes inbound
 * {@code watchData} archives so Watch-side edits/deletions merge cleanly into subsequent
 * Phone publications.</p>
 */
final class NativeWeatherLocationsCodec {
    static final String DOMAIN = "group.com.apple.weather";
    static final String KEY_PHONE_DATA = "phoneData";
    static final String KEY_WATCH_DATA = "watchData";
    static final String LEGACY_DOMAIN = "com.apple.nanoweatherprefs";
    static final String LEGACY_KEY = "UserSelected";
    static final String COMMAND_PREFIX = "SYNC_WEATHER_LOCATIONS:";
    static final int MAX_CITIES = WeatherCitiesJson.MAX_CITIES;
    static final int MAX_BLOB_BYTES = 262_144;
    static final int MAX_REPLICAS = 64;
    static final int MAX_RANGES_PER_REPLICA = 4_096;

    static final UUID ZERO_UUID = new UUID(0L, 0L);

    private static final byte[] MAGIC_HEADER = new byte[] {
            'c', 'r', 'd', 't', 0x05, 0x00, 0x00, 0x00
    };
    private static final String SAVED_LOCATIONS_FIELD = "savedLocations";
    private static final int MAX_COMMAND_B64_CHARS = ((WeatherCitiesJson.MAX_JSON_BYTES + 2) / 3) * 4;
    private static final int MAX_UUID_TABLE_ENTRIES = MAX_REPLICAS + 16;
    private static final int MAX_STRING_TABLE_ENTRIES = 1_024;
    private static final int MAX_PROTO_FIELDS = 65_536;
    private static final int MAX_PROTO_DEPTH = 16;
    private static final int WIRE_VARINT = 0;
    private static final int WIRE_FIXED64 = 1;
    private static final int WIRE_LENGTH_DELIMITED = 2;
    private static final int WIRE_FIXED32 = 5;

    private static final SecureRandom RANDOM = new SecureRandom();

    private NativeWeatherLocationsCodec() {
    }

    static boolean isPairedPreference(String domain, String key) {
        return (DOMAIN.equals(domain) && (KEY_PHONE_DATA.equals(key) || KEY_WATCH_DATA.equals(key)))
                || (LEGACY_DOMAIN.equals(domain) && LEGACY_KEY.equals(key));
    }

    static double normalizeCoord(double value) {
        return value == 0.0 ? 0.0 : value;
    }

    static String coordinateText(double value) {
        if (!Double.isFinite(value)) {
            throw invalid();
        }
        String text = BigDecimal.valueOf(normalizeCoord(value))
                .stripTrailingZeros()
                .toPlainString();
        return text.indexOf('.') >= 0 ? text : text + ".0";
    }

    record City(String name, double latitude, double longitude, String timeZone) {
        City {
            if (name == null || BridgeCodecSupport.hasControlChar(name)) {
                throw invalid();
            }
            name = name.trim();
            if (name.isEmpty() || name.length() > WeatherCitiesJson.MAX_NAME_LENGTH) {
                throw invalid();
            }
            if (!Double.isFinite(latitude) || latitude < -90.0 || latitude > 90.0) {
                throw invalid();
            }
            if (!Double.isFinite(longitude) || longitude < -180.0 || longitude > 180.0) {
                throw invalid();
            }
            latitude = normalizeCoord(latitude);
            longitude = normalizeCoord(longitude);
            if (timeZone == null || BridgeCodecSupport.hasControlChar(timeZone)) {
                throw invalid();
            }
            timeZone = timeZone.trim();
            if (!WeatherCitiesJson.isAllowedTimeZone(timeZone)) {
                throw invalid();
            }
        }

        String identifier() {
            return "LocationID:" + coordinateText(latitude) + ":" + coordinateText(longitude);
        }
    }

    static boolean matchesCommand(String command) {
        return command != null && command.startsWith(COMMAND_PREFIX);
    }

    static String commandForCities(List<City> cities) {
        byte[] jsonUtf8 = WeatherCitiesJson.encodeUtf8(cities);
        try {
            return COMMAND_PREFIX + Base64.getEncoder().encodeToString(jsonUtf8);
        } finally {
            Arrays.fill(jsonUtf8, (byte) 0);
        }
    }

    static List<City> parseCommandCities(String command) {
        if (!matchesCommand(command)) {
            throw invalid();
        }
        String encoded = command.substring(COMMAND_PREFIX.length());
        if (encoded.isEmpty()
                || encoded.length() > MAX_COMMAND_B64_CHARS
                || (encoded.length() & 3) != 0
                || !isStrictStandardBase64(encoded)) {
            throw invalid();
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException malformed) {
            throw invalid();
        }
        try {
            if (decoded.length == 0 || decoded.length > WeatherCitiesJson.MAX_JSON_BYTES) {
                throw invalid();
            }
            return WeatherCitiesJson.parseUtf8(decoded);
        } finally {
            Arrays.fill(decoded, (byte) 0);
        }
    }

    /** Half-open {@code [start, end)} index range. */
    record Range(long start, long end) {
        Range {
            if (start < 0L || end <= start) {
                throw new IllegalArgumentException("Invalid IndexSet range");
            }
        }
    }

    /** Sorted, coalesced, non-overlapping half-open {@code [start, end)} ranges. */
    static final class IndexSet {
        private final List<Range> ranges = new ArrayList<>();

        IndexSet() {
        }

        boolean isEmpty() {
            return ranges.isEmpty();
        }

        int rangeCount() {
            return ranges.size();
        }

        List<Range> ranges() {
            return Collections.unmodifiableList(new ArrayList<>(ranges));
        }

        long maxEnd() {
            return ranges.isEmpty() ? 0L : ranges.get(ranges.size() - 1).end();
        }

        boolean contains(long value) {
            if (value < 0L) {
                return false;
            }
            int lo = 0;
            int hi = ranges.size() - 1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                Range current = ranges.get(mid);
                if (value < current.start()) {
                    hi = mid - 1;
                } else if (value >= current.end()) {
                    lo = mid + 1;
                } else {
                    return true;
                }
            }
            return false;
        }

        boolean addRange(long start, long end) {
            if (start < 0L || end <= start) {
                throw new IllegalArgumentException("Invalid IndexSet range");
            }
            long mergedStart = start;
            long mergedEnd = end;
            int insertAt = 0;
            int removeStart = -1;
            int removeEnd = -1;
            for (int i = 0; i < ranges.size(); i++) {
                Range current = ranges.get(i);
                if (current.end() < mergedStart) {
                    insertAt = i + 1;
                } else if (current.start() > mergedEnd) {
                    break;
                } else {
                    if (current.start() <= start && current.end() >= end) {
                        return false;
                    }
                    if (removeStart < 0) {
                        removeStart = i;
                    }
                    removeEnd = i + 1;
                    if (current.start() < mergedStart) {
                        mergedStart = current.start();
                    }
                    if (current.end() > mergedEnd) {
                        mergedEnd = current.end();
                    }
                }
            }
            if (removeStart >= 0) {
                ranges.subList(removeStart, removeEnd).clear();
                ranges.add(removeStart, new Range(mergedStart, mergedEnd));
            } else {
                if (ranges.size() >= MAX_RANGES_PER_REPLICA) {
                    throw new IllegalArgumentException("IndexSet exceeds range limit");
                }
                ranges.add(insertAt, new Range(mergedStart, mergedEnd));
            }
            return true;
        }

        boolean unionWith(IndexSet other) {
            if (other == null || other.isEmpty()) {
                return false;
            }
            boolean changed = false;
            for (Range range : other.ranges) {
                if (addRange(range.start(), range.end())) {
                    changed = true;
                }
            }
            return changed;
        }

        IndexSet copy() {
            IndexSet copy = new IndexSet();
            copy.ranges.addAll(this.ranges);
            return copy;
        }

        byte[] encodeRleRuns() {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(4, ranges.size() * 4));
            long cursor = 0L;
            for (Range range : ranges) {
                long delta = range.start() - cursor;
                long length = range.end() - range.start();
                if (delta < 0L || length <= 0L) {
                    throw new IllegalStateException("Corrupt IndexSet range order");
                }
                writeVarint(out, delta);
                writeVarint(out, length);
                cursor = range.end();
            }
            return out.toByteArray();
        }

        static IndexSet decodeRleRuns(byte[] runs) {
            if (runs == null) {
                throw invalid();
            }
            IndexSet set = new IndexSet();
            ProtoReader reader = new ProtoReader(runs, 0, runs.length);
            long cursor = 0L;
            while (reader.hasRemaining()) {
                long delta = reader.readNonNegativeVarint();
                if (!reader.hasRemaining()) {
                    throw invalid();
                }
                long length = reader.readNonNegativeVarint();
                if (length <= 0L) {
                    throw invalid();
                }
                long start;
                long end;
                try {
                    start = Math.addExact(cursor, delta);
                    end = Math.addExact(start, length);
                } catch (ArithmeticException overflow) {
                    throw invalid();
                }
                set.addRange(start, end);
                cursor = end;
            }
            return set;
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof IndexSet other && ranges.equals(other.ranges);
        }

        @Override
        public int hashCode() {
            return ranges.hashCode();
        }
    }

    /** Per-pair durable Coherence CRDT v5 replica clocks and observed version sets. */
    static final class CrdtState {
        final UUID seqUuid;
        final UUID seqAddedByUuid;
        final UUID setInstanceUuid;
        final UUID setVersionUuid;
        final UUID regTimestampUuid;
        final UUID orderTimestampUuid;

        long setClock;
        long regClock;
        long orderGen;
        long seqCharClock;
        long seqAddedByClock;

        final Map<UUID, IndexSet> observedSetVersion;
        final Map<UUID, IndexSet> observedSeqVersion;
        final Map<UUID, IndexSet> observedSeqAddedByVersion;

        CrdtState(
                UUID seqUuid,
                UUID seqAddedByUuid,
                UUID setInstanceUuid,
                UUID setVersionUuid,
                UUID regTimestampUuid,
                UUID orderTimestampUuid,
                long setClock,
                long regClock,
                long orderGen,
                long seqCharClock,
                long seqAddedByClock,
                Map<UUID, IndexSet> observedSetVersion,
                Map<UUID, IndexSet> observedSeqVersion,
                Map<UUID, IndexSet> observedSeqAddedByVersion) {
            this.seqUuid = requireNonZeroUuid(seqUuid);
            this.seqAddedByUuid = requireNonZeroUuid(seqAddedByUuid);
            this.setInstanceUuid = requireNonZeroUuid(setInstanceUuid);
            this.setVersionUuid = requireNonZeroUuid(setVersionUuid);
            this.regTimestampUuid = requireNonZeroUuid(regTimestampUuid);
            this.orderTimestampUuid = requireNonZeroUuid(orderTimestampUuid);
            Set<UUID> phoneIds = new HashSet<>();
            phoneIds.add(this.seqUuid);
            phoneIds.add(this.seqAddedByUuid);
            phoneIds.add(this.setInstanceUuid);
            phoneIds.add(this.setVersionUuid);
            phoneIds.add(this.regTimestampUuid);
            phoneIds.add(this.orderTimestampUuid);
            if (phoneIds.size() != 6) {
                throw invalid();
            }
            if (setClock < 0L || regClock < 0L || orderGen < -1L
                    || seqCharClock < 0L || seqAddedByClock < 0L) {
                throw invalid();
            }
            this.setClock = setClock;
            this.regClock = regClock;
            this.orderGen = orderGen;
            this.seqCharClock = seqCharClock;
            this.seqAddedByClock = seqAddedByClock;
            this.observedSetVersion = copyVersionMap(observedSetVersion);
            this.observedSeqVersion = copyVersionMap(observedSeqVersion);
            this.observedSeqAddedByVersion = copyVersionMap(observedSeqAddedByVersion);
            enforceReplicaBounds();
        }

        static CrdtState freshRandom() {
            Set<UUID> used = new HashSet<>();
            UUID u1 = nextNonZeroUniqueUuid(used);
            UUID u2 = nextNonZeroUniqueUuid(used);
            UUID u3 = nextNonZeroUniqueUuid(used);
            UUID u4 = nextNonZeroUniqueUuid(used);
            UUID u5 = nextNonZeroUniqueUuid(used);
            UUID u6 = nextNonZeroUniqueUuid(used);
            return freshWithUuids(u1, u2, u3, u4, u5, u6);
        }

        static CrdtState freshWithUuids(
                UUID seqUuid,
                UUID seqAddedByUuid,
                UUID setInstanceUuid,
                UUID setVersionUuid,
                UUID regTimestampUuid,
                UUID orderTimestampUuid) {
            return new CrdtState(
                    seqUuid,
                    seqAddedByUuid,
                    setInstanceUuid,
                    setVersionUuid,
                    regTimestampUuid,
                    orderTimestampUuid,
                    0L, 0L, -1L, 0L, 0L,
                    Map.of(), Map.of(), Map.of());
        }

        static CrdtState freshWithUuidTable(byte[] uuidTable112) {
            if (uuidTable112 == null || uuidTable112.length != 7 * 16) {
                throw invalid();
            }
            ByteBuffer buf = ByteBuffer.wrap(uuidTable112).order(ByteOrder.BIG_ENDIAN);
            UUID zero = new UUID(buf.getLong(), buf.getLong());
            if (!ZERO_UUID.equals(zero)) {
                throw invalid();
            }
            UUID u1 = new UUID(buf.getLong(), buf.getLong());
            UUID u2 = new UUID(buf.getLong(), buf.getLong());
            UUID u3 = new UUID(buf.getLong(), buf.getLong());
            UUID u4 = new UUID(buf.getLong(), buf.getLong());
            UUID u5 = new UUID(buf.getLong(), buf.getLong());
            UUID u6 = new UUID(buf.getLong(), buf.getLong());
            return freshWithUuids(u1, u2, u3, u4, u5, u6);
        }

        CrdtState copy() {
            return new CrdtState(
                    seqUuid,
                    seqAddedByUuid,
                    setInstanceUuid,
                    setVersionUuid,
                    regTimestampUuid,
                    orderTimestampUuid,
                    setClock,
                    regClock,
                    orderGen,
                    seqCharClock,
                    seqAddedByClock,
                    observedSetVersion,
                    observedSeqVersion,
                    observedSeqAddedByVersion);
        }

        void addSetVersionRange(UUID replica, long start, long end) {
            addVersionRange(observedSetVersion, replica, start, end);
            enforceReplicaBounds();
        }

        void addSeqVersionRange(UUID replica, long start, long end) {
            addVersionRange(observedSeqVersion, replica, start, end);
            enforceReplicaBounds();
        }

        void addSeqAddedByVersionRange(UUID replica, long start, long end) {
            addVersionRange(observedSeqAddedByVersion, replica, start, end);
            enforceReplicaBounds();
        }

        boolean mergeObserved(DecodedWatchData decoded) {
            if (decoded == null || decoded.isEmpty()) {
                return false;
            }
            CrdtState candidate = this.copy();
            boolean changed = false;
            if (mergeVersionMap(candidate.observedSetVersion, decoded.observedSetVersion)) {
                changed = true;
            }
            if (mergeVersionMap(candidate.observedSeqVersion, decoded.observedSeqVersion)) {
                changed = true;
            }
            if (mergeVersionMap(candidate.observedSeqAddedByVersion, decoded.observedSeqAddedByVersion)) {
                changed = true;
            }
            candidate.enforceReplicaBounds();

            if (decoded.maxRegCounter > candidate.regClock) {
                candidate.regClock = decoded.maxRegCounter;
                changed = true;
            }
            if (decoded.maxOrderCounter > candidate.orderGen) {
                candidate.orderGen = decoded.maxOrderCounter;
                changed = true;
            }
            long observedSetEnd = maxEndFor(candidate.observedSetVersion, candidate.setVersionUuid);
            if (observedSetEnd > candidate.setClock) {
                candidate.setClock = observedSetEnd;
                changed = true;
            }
            long observedSeqEnd = maxEndFor(candidate.observedSeqVersion, candidate.seqUuid);
            if (observedSeqEnd > candidate.seqCharClock) {
                candidate.seqCharClock = observedSeqEnd;
                changed = true;
            }
            long observedSeqAddedByEnd = maxEndFor(
                    candidate.observedSeqAddedByVersion, candidate.seqAddedByUuid);
            if (observedSeqAddedByEnd > candidate.seqAddedByClock) {
                candidate.seqAddedByClock = observedSeqAddedByEnd;
                changed = true;
            }
            if (!changed) {
                return false;
            }
            this.setClock = candidate.setClock;
            this.regClock = candidate.regClock;
            this.orderGen = candidate.orderGen;
            this.seqCharClock = candidate.seqCharClock;
            this.seqAddedByClock = candidate.seqAddedByClock;
            this.observedSetVersion.clear();
            this.observedSetVersion.putAll(candidate.observedSetVersion);
            this.observedSeqVersion.clear();
            this.observedSeqVersion.putAll(candidate.observedSeqVersion);
            this.observedSeqAddedByVersion.clear();
            this.observedSeqAddedByVersion.putAll(candidate.observedSeqAddedByVersion);
            return true;
        }

        List<UUID> buildUuidTable() {
            List<UUID> fixed = List.of(
                    ZERO_UUID,
                    seqUuid,
                    seqAddedByUuid,
                    setInstanceUuid,
                    setVersionUuid,
                    regTimestampUuid,
                    orderTimestampUuid);
            Set<UUID> fixedSet = new HashSet<>(fixed);
            Set<UUID> extras = new HashSet<>();
            collectExtraUuids(observedSetVersion, fixedSet, extras);
            collectExtraUuids(observedSeqVersion, fixedSet, extras);
            collectExtraUuids(observedSeqAddedByVersion, fixedSet, extras);
            List<UUID> sortedExtras = new ArrayList<>(extras);
            sortedExtras.sort(NativeWeatherLocationsCodec::compareUuidUnsigned);
            List<UUID> table = new ArrayList<>(fixed.size() + sortedExtras.size());
            table.addAll(fixed);
            table.addAll(sortedExtras);
            return table;
        }

        void clearForDestroy() {
            observedSetVersion.clear();
            observedSeqVersion.clear();
            observedSeqAddedByVersion.clear();
            setClock = 0L;
            regClock = 0L;
            orderGen = -1L;
            seqCharClock = 0L;
            seqAddedByClock = 0L;
        }

        private void enforceReplicaBounds() {
            if (observedSetVersion.size() > MAX_REPLICAS
                    || observedSeqVersion.size() > MAX_REPLICAS
                    || observedSeqAddedByVersion.size() > MAX_REPLICAS) {
                throw invalid();
            }
            Set<UUID> allNonZero = new HashSet<>();
            allNonZero.add(seqUuid);
            allNonZero.add(seqAddedByUuid);
            allNonZero.add(setInstanceUuid);
            allNonZero.add(setVersionUuid);
            allNonZero.add(regTimestampUuid);
            allNonZero.add(orderTimestampUuid);
            allNonZero.addAll(observedSetVersion.keySet());
            allNonZero.addAll(observedSeqVersion.keySet());
            allNonZero.addAll(observedSeqAddedByVersion.keySet());
            if (allNonZero.contains(ZERO_UUID) || allNonZero.size() > MAX_REPLICAS) {
                throw invalid();
            }
        }

        private static void collectExtraUuids(
                Map<UUID, IndexSet> map, Set<UUID> fixedSet, Set<UUID> extras) {
            for (Map.Entry<UUID, IndexSet> entry : map.entrySet()) {
                if (entry.getValue() != null && !entry.getValue().isEmpty()
                        && !fixedSet.contains(entry.getKey())) {
                    extras.add(entry.getKey());
                }
            }
        }

        private static long maxEndFor(Map<UUID, IndexSet> map, UUID replica) {
            IndexSet set = map.get(replica);
            return set == null ? 0L : set.maxEnd();
        }
    }

    /** Extracted causal metadata from an inbound Watch {@code watchData} CRDT archive. */
    static final class DecodedWatchData {
        static final DecodedWatchData EMPTY =
                new DecodedWatchData(Map.of(), Map.of(), Map.of(), 0L, -1L);

        final Map<UUID, IndexSet> observedSetVersion;
        final Map<UUID, IndexSet> observedSeqVersion;
        final Map<UUID, IndexSet> observedSeqAddedByVersion;
        final long maxRegCounter;
        final long maxOrderCounter;

        DecodedWatchData(
                Map<UUID, IndexSet> observedSetVersion,
                Map<UUID, IndexSet> observedSeqVersion,
                Map<UUID, IndexSet> observedSeqAddedByVersion,
                long maxRegCounter,
                long maxOrderCounter) {
            this.observedSetVersion = Collections.unmodifiableMap(copyVersionMap(observedSetVersion));
            this.observedSeqVersion = Collections.unmodifiableMap(copyVersionMap(observedSeqVersion));
            this.observedSeqAddedByVersion =
                    Collections.unmodifiableMap(copyVersionMap(observedSeqAddedByVersion));
            this.maxRegCounter = Math.max(0L, maxRegCounter);
            this.maxOrderCounter = maxOrderCounter;
        }

        boolean isEmpty() {
            return observedSetVersion.isEmpty()
                    && observedSeqVersion.isEmpty()
                    && observedSeqAddedByVersion.isEmpty()
                    && maxRegCounter == 0L
                    && maxOrderCounter < 0L;
        }
    }

    /**
     * Encodes a stateful Coherence CRDT v5 archive for {@code cities}, advancing {@code nextState}
     * monotonically in place. Callers performing two-phase publishing should pass a cloned
     * {@link CrdtState}.
     */
    static byte[] encodeStatefulBlob(CrdtState nextState, List<City> cities) {
        if (nextState == null || cities == null || cities.size() > MAX_CITIES) {
            throw invalid();
        }
        int n = cities.size();
        Set<String> seenIdentifiers = new HashSet<>(n);
        for (City city : cities) {
            if (city == null || !seenIdentifiers.add(city.identifier())) {
                throw invalid();
            }
        }

        try {
            nextState.orderGen = nextState.orderGen < 0L
                    ? 0L
                    : Math.addExact(nextState.orderGen, 1L);
        } catch (ArithmeticException overflow) {
            throw invalid();
        }

        List<String> strings = new ArrayList<>(n * 3 + 1);
        Map<String, Integer> stringIndexMap = new LinkedHashMap<>();
        int[] idIdx = new int[n];
        int[] nameIdx = new int[n];
        int[] tzIdx = new int[n];
        for (int i = 0; i < n; i++) {
            City city = cities.get(i);
            idIdx[i] = internString(strings, stringIndexMap, city.identifier());
            nameIdx[i] = internString(strings, stringIndexMap, city.name());
            tzIdx[i] = internString(strings, stringIndexMap, city.timeZone());
        }
        int savedLocationsIdx = internString(strings, stringIndexMap, SAVED_LOCATIONS_FIELD);

        long[] elementDots = new long[n];
        long[] elementRegCounters = new long[n];
        long setTimestampCounter;
        long startChar = 0L;
        long startAddedBy = 0L;
        try {
            if (n > 0) {
                for (int i = 0; i < n; i++) {
                    long dot = nextState.setClock;
                    nextState.setClock = Math.addExact(dot, 1L);
                    nextState.addSetVersionRange(nextState.setVersionUuid, dot, dot + 1L);
                    elementDots[i] = dot;

                    long regCounter = Math.addExact(nextState.regClock, 1L);
                    nextState.regClock = regCounter;
                    elementRegCounters[i] = regCounter;
                }
                setTimestampCounter = nextState.regClock;

                startChar = nextState.seqCharClock;
                nextState.seqCharClock = Math.addExact(startChar, n);
                nextState.addSeqVersionRange(nextState.seqUuid, startChar, startChar + n);

                startAddedBy = nextState.seqAddedByClock;
                nextState.seqAddedByClock = Math.addExact(startAddedBy, n);
                nextState.addSeqAddedByVersionRange(
                        nextState.seqAddedByUuid, startAddedBy, startAddedBy + n);
            } else {
                long dot = nextState.setClock;
                nextState.setClock = Math.addExact(dot, 1L);
                nextState.addSetVersionRange(nextState.setVersionUuid, dot, dot + 1L);

                nextState.regClock = Math.addExact(nextState.regClock, 1L);
                setTimestampCounter = nextState.regClock;

                startAddedBy = nextState.seqAddedByClock;
                nextState.seqAddedByClock = Math.addExact(startAddedBy, 1L);
                nextState.addSeqAddedByVersionRange(
                        nextState.seqAddedByUuid, startAddedBy, startAddedBy + 1L);
            }
        } catch (ArithmeticException overflow) {
            throw invalid();
        }

        List<UUID> uuidTable = nextState.buildUuidTable();
        Map<UUID, Integer> uuidIndices = new HashMap<>(uuidTable.size() * 2);
        for (int i = 0; i < uuidTable.size(); i++) {
            uuidIndices.put(uuidTable.get(i), i);
        }

        ByteArrayOutputStream setOut = new ByteArrayOutputStream();
        writeVarintField(setOut, 1, 3L);
        writeMessageField(setOut, 2, encodeVersion(nextState.observedSetVersion, uuidIndices));
        writeMessageField(setOut, 3, encodeTimestamp(5, setTimestampCounter));
        for (int i = 0; i < n; i++) {
            City city = cities.get(i);
            byte[] key = customValue(
                    valueString(idIdx[i]),
                    valueString(nameIdx[i]),
                    valueRepeatedDoubles(city.latitude(), city.longitude()));
            byte[] locationValue = customValue(
                    valueString(idIdx[i]),
                    valueString(nameIdx[i]),
                    valueRepeatedDoubles(city.latitude(), city.longitude()),
                    valueString(tzIdx[i]));
            byte[] register = concat(
                    messageFieldBytes(1, encodeTimestamp(5, elementRegCounters[i])),
                    messageFieldBytes(2, locationValue));
            byte[] value = messageFieldBytes(1, register);
            byte[] addedBy = encodeSingleRangeVersion(4, elementDots[i], 1L);
            byte[] element = concat(
                    messageFieldBytes(1, key),
                    messageFieldBytes(2, value),
                    messageFieldBytes(3, addedBy));
            writeMessageField(setOut, 4, element);
        }

        ByteArrayOutputStream seqOut = new ByteArrayOutputStream();
        if (n > 0) {
            byte[] startSub = concat(
                    messageFieldBytes(1, encodeTimestamp(0, 0L)),
                    messageFieldBytes(4, varintBytes(1L)));
            byte[] runSub = concat(
                    messageFieldBytes(1, encodeTimestamp(1, startChar)),
                    varintField(2, n),
                    messageFieldBytes(3, encodeTimestamp(2, startAddedBy)),
                    messageFieldBytes(4, varintBytes(2L)));
            byte[] endSub = messageFieldBytes(1, encodeTimestamp(0, 0xffffffffL));
            writeMessageField(seqOut, 3, startSub);
            writeMessageField(seqOut, 3, runSub);
            writeMessageField(seqOut, 3, endSub);
        } else {
            byte[] startSub = concat(
                    messageFieldBytes(1, encodeTimestamp(0, 0L)),
                    messageFieldBytes(4, varintBytes(1L)));
            byte[] endSub = messageFieldBytes(1, encodeTimestamp(0, 0xffffffffL));
            writeMessageField(seqOut, 3, startSub);
            writeMessageField(seqOut, 3, endSub);
        }
        writeMessageField(seqOut, 4, encodeVersion(nextState.observedSeqVersion, uuidIndices));
        writeMessageField(seqOut, 5, encodeVersion(nextState.observedSeqAddedByVersion, uuidIndices));

        ByteArrayOutputStream orderedSetOut = new ByteArrayOutputStream();
        writeMessageField(orderedSetOut, 1, setOut.toByteArray());
        writeMessageField(orderedSetOut, 2, seqOut.toByteArray());
        if (n > 0) {
            byte[] orderTs = encodeTimestamp(6, nextState.orderGen);
            for (int i = 0; i < n; i++) {
                writeMessageField(orderedSetOut, 3, orderTs);
            }
        }
        writeVarintField(orderedSetOut, 4, 1L);

        byte[] crdtValue = messageFieldBytes(9, orderedSetOut.toByteArray());
        byte[] struct = concat(
                messageFieldBytes(1, varintBytes(savedLocationsIdx)),
                messageFieldBytes(2, crdtValue));
        byte[] documentHead = messageFieldBytes(1, messageFieldBytes(4, struct));

        ByteArrayOutputStream constantsOut = new ByteArrayOutputStream();
        byte[] uuidBytes = encodeUuidTable(uuidTable);
        writeMessageField(constantsOut, 1, uuidBytes);
        for (String str : strings) {
            writeStringField(constantsOut, 2, str);
        }

        byte[] constantsField = messageFieldBytes(6, constantsOut.toByteArray());
        ByteArrayOutputStream blob = new ByteArrayOutputStream(
                MAGIC_HEADER.length + documentHead.length + constantsField.length);
        blob.writeBytes(MAGIC_HEADER);
        blob.writeBytes(documentHead);
        blob.writeBytes(constantsField);
        byte[] result = blob.toByteArray();
        if (result.length > MAX_BLOB_BYTES) {
            Arrays.fill(result, (byte) 0);
            throw invalid();
        }
        return result;
    }

    /**
     * Decodes causal metadata from an inbound Watch {@code watchData} Coherence CRDT v5 blob.
     * Skips unknown protobuf fields by wire type, tolerates minimal/empty {@code watchData}
     * archives ({@code 6372647405000000 0a022200}), and locates {@code "savedLocations"} at
     * any index of {@code Proto_Struct}.
     */
    static DecodedWatchData decodeWatchDataBlob(byte[] blob) {
        if (blob == null || blob.length < MAGIC_HEADER.length + 1 || blob.length > MAX_BLOB_BYTES) {
            throw invalid();
        }
        for (int i = 0; i < MAGIC_HEADER.length; i++) {
            if (blob[i] != MAGIC_HEADER[i]) {
                throw invalid();
            }
        }
        byte[] crdtBytes = null;
        byte[] constantsBytes = null;
        byte[] structBytes = null;
        List<byte[]> structValues = new ArrayList<>();
        byte[] orderedSetBytes = null;
        byte[] setBytes = null;
        byte[] seqBytes = null;
        try {
            ProtoReader docReader = new ProtoReader(blob, MAGIC_HEADER.length, blob.length);
            int fieldBudget = MAX_PROTO_FIELDS;
            while (docReader.hasRemaining()) {
                if (--fieldBudget < 0) {
                    throw invalid();
                }
                long tag = docReader.readTag();
                int field = (int) (tag >>> 3);
                int wire = (int) (tag & 7);
                if (field == 1 && wire == WIRE_LENGTH_DELIMITED) {
                    BridgeCodecSupport.wipe(crdtBytes);
                    crdtBytes = docReader.readBytes();
                } else if (field == 6 && wire == WIRE_LENGTH_DELIMITED) {
                    BridgeCodecSupport.wipe(constantsBytes);
                    constantsBytes = docReader.readBytes();
                } else {
                    docReader.skipField(wire, 0);
                }
            }
            if (crdtBytes == null) {
                throw invalid();
            }

            List<UUID> uuids = new ArrayList<>();
            List<String> strings = new ArrayList<>();
            if (constantsBytes != null) {
                parseConstants(constantsBytes, uuids, strings);
            }

            structBytes = extractLengthDelimitedField(crdtBytes, 4);
            if (structBytes == null || structBytes.length == 0) {
                return DecodedWatchData.EMPTY;
            }

            List<Integer> structFieldNameIndices = new ArrayList<>();
            ProtoReader structReader = new ProtoReader(structBytes, 0, structBytes.length);
            int structBudget = MAX_PROTO_FIELDS;
            while (structReader.hasRemaining()) {
                if (--structBudget < 0) {
                    throw invalid();
                }
                long tag = structReader.readTag();
                int field = (int) (tag >>> 3);
                int wire = (int) (tag & 7);
                if (field == 1 && wire == WIRE_LENGTH_DELIMITED) {
                    byte[] packed = structReader.readBytes();
                    try {
                        readPackedIntVarints(packed, structFieldNameIndices, MAX_STRING_TABLE_ENTRIES);
                    } finally {
                        Arrays.fill(packed, (byte) 0);
                    }
                } else if (field == 1 && wire == WIRE_VARINT) {
                    if (structFieldNameIndices.size() >= MAX_STRING_TABLE_ENTRIES) {
                        throw invalid();
                    }
                    structFieldNameIndices.add(toNonNegativeInt(structReader.readNonNegativeVarint()));
                } else if (field == 2 && wire == WIRE_LENGTH_DELIMITED) {
                    if (structValues.size() >= MAX_STRING_TABLE_ENTRIES) {
                        throw invalid();
                    }
                    structValues.add(structReader.readBytes());
                } else {
                    structReader.skipField(wire, 0);
                }
            }
            if (structFieldNameIndices.isEmpty() && structValues.isEmpty()) {
                return DecodedWatchData.EMPTY;
            }
            if (structFieldNameIndices.size() != structValues.size()) {
                throw invalid();
            }

            byte[] savedLocationsCrdt = null;
            for (int i = 0; i < structFieldNameIndices.size(); i++) {
                int strIdx = structFieldNameIndices.get(i);
                if (strIdx < 0 || strIdx >= strings.size()) {
                    throw invalid();
                }
                if (SAVED_LOCATIONS_FIELD.equals(strings.get(strIdx))) {
                    savedLocationsCrdt = structValues.get(i);
                    break;
                }
            }
            if (savedLocationsCrdt == null || savedLocationsCrdt.length == 0) {
                return DecodedWatchData.EMPTY;
            }

            orderedSetBytes = extractLengthDelimitedField(savedLocationsCrdt, 9);
            if (orderedSetBytes == null || orderedSetBytes.length == 0) {
                return DecodedWatchData.EMPTY;
            }

            Map<UUID, IndexSet> observedSetVersion = new LinkedHashMap<>();
            Map<UUID, IndexSet> observedSeqVersion = new LinkedHashMap<>();
            Map<UUID, IndexSet> observedSeqAddedByVersion = new LinkedHashMap<>();
            long[] maxRegCounter = new long[] {0L};
            long maxOrderCounter = -1L;

            ProtoReader orderedReader = new ProtoReader(orderedSetBytes, 0, orderedSetBytes.length);
            int orderedBudget = MAX_PROTO_FIELDS;
            while (orderedReader.hasRemaining()) {
                if (--orderedBudget < 0) {
                    throw invalid();
                }
                long tag = orderedReader.readTag();
                int field = (int) (tag >>> 3);
                int wire = (int) (tag & 7);
                if (field == 1 && wire == WIRE_LENGTH_DELIMITED) {
                    BridgeCodecSupport.wipe(setBytes);
                    setBytes = orderedReader.readBytes();
                } else if (field == 2 && wire == WIRE_LENGTH_DELIMITED) {
                    BridgeCodecSupport.wipe(seqBytes);
                    seqBytes = orderedReader.readBytes();
                } else if (field == 3 && wire == WIRE_LENGTH_DELIMITED) {
                    byte[] tsBytes = orderedReader.readBytes();
                    try {
                        long counter = decodeTimestampCounter(tsBytes);
                        if (counter > maxOrderCounter) {
                            maxOrderCounter = counter;
                        }
                    } finally {
                        Arrays.fill(tsBytes, (byte) 0);
                    }
                } else {
                    orderedReader.skipField(wire, 0);
                }
            }

            if (setBytes != null) {
                parseProtoSet(setBytes, uuids, observedSetVersion, maxRegCounter);
            }
            if (seqBytes != null) {
                parseProtoSequence(seqBytes, uuids, observedSeqVersion, observedSeqAddedByVersion);
            }

            return new DecodedWatchData(
                    observedSetVersion,
                    observedSeqVersion,
                    observedSeqAddedByVersion,
                    maxRegCounter[0],
                    maxOrderCounter);
        } finally {
            BridgeCodecSupport.wipe(crdtBytes);
            BridgeCodecSupport.wipe(constantsBytes);
            BridgeCodecSupport.wipe(structBytes);
            for (byte[] value : structValues) {
                BridgeCodecSupport.wipe(value);
            }
            BridgeCodecSupport.wipe(orderedSetBytes);
            BridgeCodecSupport.wipe(setBytes);
            BridgeCodecSupport.wipe(seqBytes);
        }
    }

    /**
     * Wraps a Coherence CRDT v5 blob into a one-way {@code group.com.apple.weather} /
     * {@code phoneData} NanoPreferencesSync {@code NPSUserDefaultsMsg}.
     */
    static byte[] encodeUserDefaultsPayload(byte[] crdtBlob, double sourceTimestamp) {
        if (crdtBlob == null || crdtBlob.length < MAGIC_HEADER.length || crdtBlob.length > MAX_BLOB_BYTES) {
            throw invalid();
        }
        if (!Double.isFinite(sourceTimestamp) || sourceTimestamp <= 0.0) {
            throw invalid();
        }
        byte[] bplist = null;
        PairedSyncCodec.UserDefaultsKey key = null;
        PairedSyncCodec.UserDefaultsMessage message = null;
        try {
            bplist = BinaryPropertyListCodec.encodeDataRoot(crdtBlob);
            key = new PairedSyncCodec.UserDefaultsKey(KEY_PHONE_DATA, bplist, null, null);
            message = new PairedSyncCodec.UserDefaultsMessage(
                    sourceTimestamp, DOMAIN, List.of(key), false);
            return PairedSyncCodec.encode(message);
        } finally {
            if (message != null) {
                message.destroy();
            }
            if (key != null) {
                key.destroy();
            }
            BridgeCodecSupport.wipe(bplist);
        }
    }

    // --- Protobuf decoding helpers ---

    private static void parseConstants(byte[] bytes, List<UUID> uuids, List<String> strings) {
        ProtoReader reader = new ProtoReader(bytes, 0, bytes.length);
        int budget = MAX_PROTO_FIELDS;
        while (reader.hasRemaining()) {
            if (--budget < 0) {
                throw invalid();
            }
            long tag = reader.readTag();
            int field = (int) (tag >>> 3);
            int wire = (int) (tag & 7);
            if (field == 1 && wire == WIRE_LENGTH_DELIMITED) {
                byte[] rawUuids = reader.readBytes();
                try {
                    if ((rawUuids.length & 15) != 0) {
                        throw invalid();
                    }
                    int count = rawUuids.length >>> 4;
                    if (uuids.size() + count > MAX_UUID_TABLE_ENTRIES) {
                        throw invalid();
                    }
                    ByteBuffer buf = ByteBuffer.wrap(rawUuids).order(ByteOrder.BIG_ENDIAN);
                    for (int i = 0; i < count; i++) {
                        uuids.add(new UUID(buf.getLong(), buf.getLong()));
                    }
                } finally {
                    Arrays.fill(rawUuids, (byte) 0);
                }
            } else if (field == 2 && wire == WIRE_LENGTH_DELIMITED) {
                if (strings.size() >= MAX_STRING_TABLE_ENTRIES) {
                    throw invalid();
                }
                byte[] utf8 = reader.readBytes();
                try {
                    strings.add(new String(utf8, StandardCharsets.UTF_8));
                } finally {
                    Arrays.fill(utf8, (byte) 0);
                }
            } else {
                reader.skipField(wire, 0);
            }
        }
    }

    private static byte[] extractLengthDelimitedField(byte[] message, int targetField) {
        ProtoReader reader = new ProtoReader(message, 0, message.length);
        byte[] found = null;
        int budget = MAX_PROTO_FIELDS;
        try {
            while (reader.hasRemaining()) {
                if (--budget < 0) {
                    throw invalid();
                }
                long tag = reader.readTag();
                int field = (int) (tag >>> 3);
                int wire = (int) (tag & 7);
                if (field == targetField && wire == WIRE_LENGTH_DELIMITED) {
                    BridgeCodecSupport.wipe(found);
                    found = reader.readBytes();
                } else {
                    reader.skipField(wire, 0);
                }
            }
            byte[] result = found;
            found = null;
            return result;
        } finally {
            BridgeCodecSupport.wipe(found);
        }
    }

    private static void parseProtoSet(
            byte[] setBytes,
            List<UUID> uuids,
            Map<UUID, IndexSet> observedSetVersion,
            long[] maxRegCounter) {
        ProtoReader reader = new ProtoReader(setBytes, 0, setBytes.length);
        int budget = MAX_PROTO_FIELDS;
        while (reader.hasRemaining()) {
            if (--budget < 0) {
                throw invalid();
            }
            long tag = reader.readTag();
            int field = (int) (tag >>> 3);
            int wire = (int) (tag & 7);
            if (field == 2 && wire == WIRE_LENGTH_DELIMITED) {
                byte[] versionBytes = reader.readBytes();
                try {
                    parseVersionInto(versionBytes, uuids, observedSetVersion);
                } finally {
                    Arrays.fill(versionBytes, (byte) 0);
                }
            } else if (field == 3 && wire == WIRE_LENGTH_DELIMITED) {
                byte[] tsBytes = reader.readBytes();
                try {
                    long counter = decodeTimestampCounter(tsBytes);
                    if (counter > maxRegCounter[0]) {
                        maxRegCounter[0] = counter;
                    }
                } finally {
                    Arrays.fill(tsBytes, (byte) 0);
                }
            } else if (field == 4 && wire == WIRE_LENGTH_DELIMITED) {
                byte[] elementBytes = reader.readBytes();
                try {
                    parseSetElement(elementBytes, uuids, observedSetVersion, maxRegCounter);
                } finally {
                    Arrays.fill(elementBytes, (byte) 0);
                }
            } else {
                reader.skipField(wire, 0);
            }
        }
    }

    private static void parseSetElement(
            byte[] elementBytes,
            List<UUID> uuids,
            Map<UUID, IndexSet> observedSetVersion,
            long[] maxRegCounter) {
        ProtoReader reader = new ProtoReader(elementBytes, 0, elementBytes.length);
        int budget = MAX_PROTO_FIELDS;
        while (reader.hasRemaining()) {
            if (--budget < 0) {
                throw invalid();
            }
            long tag = reader.readTag();
            int field = (int) (tag >>> 3);
            int wire = (int) (tag & 7);
            if (field == 2 && wire == WIRE_LENGTH_DELIMITED) {
                byte[] valueBytes = reader.readBytes();
                byte[] registerBytes = null;
                byte[] tsBytes = null;
                try {
                    registerBytes = extractLengthDelimitedField(valueBytes, 1);
                    if (registerBytes != null) {
                        tsBytes = extractLengthDelimitedField(registerBytes, 1);
                        if (tsBytes != null) {
                            long counter = decodeTimestampCounter(tsBytes);
                            if (counter > maxRegCounter[0]) {
                                maxRegCounter[0] = counter;
                            }
                        }
                    }
                } finally {
                    BridgeCodecSupport.wipe(tsBytes);
                    BridgeCodecSupport.wipe(registerBytes);
                    Arrays.fill(valueBytes, (byte) 0);
                }
            } else if (field == 3 && wire == WIRE_LENGTH_DELIMITED) {
                byte[] addedByBytes = reader.readBytes();
                try {
                    parseVersionInto(addedByBytes, uuids, observedSetVersion);
                } finally {
                    Arrays.fill(addedByBytes, (byte) 0);
                }
            } else {
                reader.skipField(wire, 0);
            }
        }
    }

    private static void parseProtoSequence(
            byte[] seqBytes,
            List<UUID> uuids,
            Map<UUID, IndexSet> observedSeqVersion,
            Map<UUID, IndexSet> observedSeqAddedByVersion) {
        ProtoReader reader = new ProtoReader(seqBytes, 0, seqBytes.length);
        int budget = MAX_PROTO_FIELDS;
        while (reader.hasRemaining()) {
            if (--budget < 0) {
                throw invalid();
            }
            long tag = reader.readTag();
            int field = (int) (tag >>> 3);
            int wire = (int) (tag & 7);
            if (field == 4 && wire == WIRE_LENGTH_DELIMITED) {
                byte[] versionBytes = reader.readBytes();
                try {
                    parseVersionInto(versionBytes, uuids, observedSeqVersion);
                } finally {
                    Arrays.fill(versionBytes, (byte) 0);
                }
            } else if (field == 5 && wire == WIRE_LENGTH_DELIMITED) {
                byte[] addedByBytes = reader.readBytes();
                try {
                    parseVersionInto(addedByBytes, uuids, observedSeqAddedByVersion);
                } finally {
                    Arrays.fill(addedByBytes, (byte) 0);
                }
            } else {
                reader.skipField(wire, 0);
            }
        }
    }

    private static void parseVersionInto(
            byte[] versionBytes,
            List<UUID> uuids,
            Map<UUID, IndexSet> target) {
        if (versionBytes.length == 0) {
            return;
        }
        List<Integer> uuidIndices = new ArrayList<>();
        List<IndexSet> rles = new ArrayList<>();
        ProtoReader reader = new ProtoReader(versionBytes, 0, versionBytes.length);
        int budget = MAX_PROTO_FIELDS;
        while (reader.hasRemaining()) {
            if (--budget < 0) {
                throw invalid();
            }
            long tag = reader.readTag();
            int field = (int) (tag >>> 3);
            int wire = (int) (tag & 7);
            if (field == 1 && wire == WIRE_LENGTH_DELIMITED) {
                byte[] packed = reader.readBytes();
                try {
                    readPackedIntVarints(packed, uuidIndices, MAX_REPLICAS);
                } finally {
                    Arrays.fill(packed, (byte) 0);
                }
            } else if (field == 1 && wire == WIRE_VARINT) {
                if (uuidIndices.size() >= MAX_REPLICAS) {
                    throw invalid();
                }
                uuidIndices.add(toNonNegativeInt(reader.readNonNegativeVarint()));
            } else if (field == 2 && wire == WIRE_LENGTH_DELIMITED) {
                if (rles.size() >= MAX_REPLICAS) {
                    throw invalid();
                }
                byte[] rleBytes = reader.readBytes();
                try {
                    rles.add(parseProtoRle(rleBytes));
                } finally {
                    Arrays.fill(rleBytes, (byte) 0);
                }
            } else {
                reader.skipField(wire, 0);
            }
        }
        if (uuidIndices.size() != rles.size()) {
            throw invalid();
        }
        for (int i = 0; i < uuidIndices.size(); i++) {
            int idx = uuidIndices.get(i);
            if (idx < 0 || idx >= uuids.size()) {
                throw invalid();
            }
            UUID replica = uuids.get(idx);
            IndexSet set = rles.get(i);
            if (ZERO_UUID.equals(replica) || set.isEmpty()) {
                continue;
            }
            IndexSet existing = target.get(replica);
            if (existing == null) {
                if (target.size() >= MAX_REPLICAS) {
                    throw invalid();
                }
                target.put(replica, set.copy());
            } else {
                existing.unionWith(set);
            }
        }
    }

    private static IndexSet parseProtoRle(byte[] rleBytes) {
        ProtoReader reader = new ProtoReader(rleBytes, 0, rleBytes.length);
        IndexSet combined = new IndexSet();
        ByteArrayOutputStream unpackedRuns = null;
        int budget = MAX_PROTO_FIELDS;
        while (reader.hasRemaining()) {
            if (--budget < 0) {
                throw invalid();
            }
            long tag = reader.readTag();
            int field = (int) (tag >>> 3);
            int wire = (int) (tag & 7);
            if (field == 2 && wire == WIRE_LENGTH_DELIMITED) {
                byte[] runs = reader.readBytes();
                try {
                    combined.unionWith(IndexSet.decodeRleRuns(runs));
                } finally {
                    Arrays.fill(runs, (byte) 0);
                }
            } else if (field == 2 && wire == WIRE_VARINT) {
                if (unpackedRuns == null) {
                    unpackedRuns = new ByteArrayOutputStream();
                }
                writeVarint(unpackedRuns, reader.readNonNegativeVarint());
            } else {
                reader.skipField(wire, 0);
            }
        }
        if (unpackedRuns != null) {
            byte[] runs = unpackedRuns.toByteArray();
            try {
                combined.unionWith(IndexSet.decodeRleRuns(runs));
            } finally {
                Arrays.fill(runs, (byte) 0);
            }
        }
        return combined;
    }

    private static long decodeTimestampCounter(byte[] tsBytes) {
        ProtoReader reader = new ProtoReader(tsBytes, 0, tsBytes.length);
        long counter = 0L;
        int budget = MAX_PROTO_FIELDS;
        while (reader.hasRemaining()) {
            if (--budget < 0) {
                throw invalid();
            }
            long tag = reader.readTag();
            int field = (int) (tag >>> 3);
            int wire = (int) (tag & 7);
            if (field == 2 && wire == WIRE_VARINT) {
                counter = reader.readNonNegativeVarint();
            } else {
                reader.skipField(wire, 0);
            }
        }
        return counter;
    }

    private static void readPackedIntVarints(byte[] packed, List<Integer> target, int maxEntries) {
        ProtoReader reader = new ProtoReader(packed, 0, packed.length);
        while (reader.hasRemaining()) {
            if (target.size() >= maxEntries) {
                throw invalid();
            }
            target.add(toNonNegativeInt(reader.readNonNegativeVarint()));
        }
    }

    private static int toNonNegativeInt(long value) {
        if (value < 0L || value > Integer.MAX_VALUE) {
            throw invalid();
        }
        return (int) value;
    }

    // --- Protobuf encoding helpers ---

    private record IndexedVersion(int uuidIndex, IndexSet indexSet) {
    }

    private static byte[] encodeVersion(Map<UUID, IndexSet> versionMap, Map<UUID, Integer> uuidIndices) {
        List<IndexedVersion> entries = new ArrayList<>(versionMap.size());
        for (Map.Entry<UUID, IndexSet> entry : versionMap.entrySet()) {
            IndexSet set = entry.getValue();
            if (set == null || set.isEmpty()) {
                continue;
            }
            Integer idx = uuidIndices.get(entry.getKey());
            if (idx == null || idx <= 0) {
                throw new IllegalStateException("Missing UUID index for CRDT version replica");
            }
            entries.add(new IndexedVersion(idx, set));
        }
        if (entries.isEmpty()) {
            return new byte[0];
        }
        entries.sort(Comparator.comparingInt(IndexedVersion::uuidIndex));
        ByteArrayOutputStream uuidsPacked = new ByteArrayOutputStream(entries.size() * 2);
        for (IndexedVersion entry : entries) {
            writeVarint(uuidsPacked, entry.uuidIndex());
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeMessageField(out, 1, uuidsPacked.toByteArray());
        for (IndexedVersion entry : entries) {
            byte[] runs = entry.indexSet().encodeRleRuns();
            writeMessageField(out, 2, messageFieldBytes(2, runs));
        }
        return out.toByteArray();
    }

    private static byte[] encodeSingleRangeVersion(int uuidIndex, long start, long length) {
        ByteArrayOutputStream uuidsPacked = new ByteArrayOutputStream(4);
        writeVarint(uuidsPacked, uuidIndex);
        ByteArrayOutputStream runs = new ByteArrayOutputStream(10);
        writeVarint(runs, start);
        writeVarint(runs, length);
        return concat(
                messageFieldBytes(1, uuidsPacked.toByteArray()),
                messageFieldBytes(2, messageFieldBytes(2, runs.toByteArray())));
    }

    private static byte[] encodeTimestamp(int replicaIdx, long counter) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(16);
        if (replicaIdx != 0) {
            writeVarintField(out, 1, replicaIdx);
        }
        if (counter != 0L) {
            writeVarintField(out, 2, counter);
        }
        return out.toByteArray();
    }

    private static byte[] encodeUuidTable(List<UUID> uuids) {
        ByteBuffer buf = ByteBuffer.allocate(uuids.size() * 16).order(ByteOrder.BIG_ENDIAN);
        for (UUID uuid : uuids) {
            buf.putLong(uuid.getMostSignificantBits());
            buf.putLong(uuid.getLeastSignificantBits());
        }
        return buf.array();
    }

    private static int internString(
            List<String> strings, Map<String, Integer> indexMap, String value) {
        Integer existing = indexMap.get(value);
        if (existing != null) {
            return existing;
        }
        int next = strings.size();
        strings.add(value);
        indexMap.put(value, next);
        return next;
    }

    private static byte[] valueString(int stringIndex) {
        return varintField(3, stringIndex);
    }

    private static byte[] valueDouble(double value) {
        byte[] result = new byte[9];
        result[0] = 0x11; // Proto_Value case double (field 2), wire fixed64
        long bits = Double.doubleToRawLongBits(value);
        for (int i = 0; i < 8; i++) {
            result[1 + i] = (byte) (bits >>> (8 * i));
        }
        return result;
    }

    private static byte[] valueRepeatedDoubles(double latitude, double longitude) {
        return messageFieldBytes(11, concat(
                messageFieldBytes(1, valueDouble(latitude)),
                messageFieldBytes(1, valueDouble(longitude))));
    }

    private static byte[] customValue(byte[]... values) {
        ByteArrayOutputStream inner = new ByteArrayOutputStream();
        for (byte[] value : values) {
            writeMessageField(inner, 2, value);
        }
        return messageFieldBytes(14, inner.toByteArray());
    }

    private static byte[] varintBytes(long value) {
        ByteArrayOutputStream output = new ByteArrayOutputStream(10);
        writeVarint(output, value);
        return output.toByteArray();
    }

    private static byte[] varintField(int field, long value) {
        ByteArrayOutputStream output = new ByteArrayOutputStream(12);
        writeTag(output, field, WIRE_VARINT);
        writeVarint(output, value);
        return output.toByteArray();
    }

    private static byte[] messageFieldBytes(int field, byte[] value) {
        ByteArrayOutputStream output = new ByteArrayOutputStream(value.length + 6);
        writeMessageField(output, field, value);
        return output.toByteArray();
    }

    private static byte[] concat(byte[]... chunks) {
        int length = 0;
        for (byte[] chunk : chunks) {
            length += chunk.length;
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream(length);
        for (byte[] chunk : chunks) {
            output.writeBytes(chunk);
        }
        return output.toByteArray();
    }

    private static void writeMessageField(ByteArrayOutputStream output, int field, byte[] value) {
        writeTag(output, field, WIRE_LENGTH_DELIMITED);
        writeVarint(output, value.length);
        output.writeBytes(value);
    }

    private static void writeVarintField(ByteArrayOutputStream output, int field, long value) {
        writeTag(output, field, WIRE_VARINT);
        writeVarint(output, value);
    }

    private static void writeStringField(ByteArrayOutputStream output, int field, String value) {
        writeMessageField(output, field, value.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeTag(ByteArrayOutputStream output, int field, int wireType) {
        writeVarint(output, ((long) field << 3) | wireType);
    }

    static void writeVarint(ByteArrayOutputStream output, long value) {
        long cur = value;
        while ((cur & ~0x7fL) != 0L) {
            output.write((int) ((cur & 0x7fL) | 0x80L));
            cur >>>= 7;
        }
        output.write((int) cur);
    }

    // --- State & UUID helpers ---

    private static Map<UUID, IndexSet> copyVersionMap(Map<UUID, IndexSet> source) {
        Map<UUID, IndexSet> copy = new LinkedHashMap<>();
        if (source == null) {
            return copy;
        }
        if (source.size() > MAX_REPLICAS) {
            throw invalid();
        }
        for (Map.Entry<UUID, IndexSet> entry : source.entrySet()) {
            UUID key = requireNonZeroUuid(entry.getKey());
            IndexSet value = entry.getValue();
            if (value == null) {
                throw invalid();
            }
            if (!value.isEmpty()) {
                copy.put(key, value.copy());
            }
        }
        return copy;
    }

    private static void addVersionRange(Map<UUID, IndexSet> target, UUID replica, long start, long end) {
        IndexSet set = target.get(replica);
        if (set == null) {
            if (target.size() >= MAX_REPLICAS) {
                throw invalid();
            }
            set = new IndexSet();
            target.put(replica, set);
        }
        set.addRange(start, end);
    }

    private static boolean mergeVersionMap(Map<UUID, IndexSet> target, Map<UUID, IndexSet> incoming) {
        boolean changed = false;
        for (Map.Entry<UUID, IndexSet> entry : incoming.entrySet()) {
            UUID replica = entry.getKey();
            IndexSet incomingSet = entry.getValue();
            if (replica == null || ZERO_UUID.equals(replica) || incomingSet == null || incomingSet.isEmpty()) {
                continue;
            }
            IndexSet existing = target.get(replica);
            if (existing == null) {
                if (target.size() >= MAX_REPLICAS) {
                    throw invalid();
                }
                target.put(replica, incomingSet.copy());
                changed = true;
            } else if (existing.unionWith(incomingSet)) {
                changed = true;
            }
        }
        return changed;
    }

    private static UUID requireNonZeroUuid(UUID uuid) {
        if (uuid == null || ZERO_UUID.equals(uuid)) {
            throw invalid();
        }
        return uuid;
    }

    private static UUID nextNonZeroUniqueUuid(Set<UUID> used) {
        byte[] raw = new byte[16];
        try {
            while (true) {
                RANDOM.nextBytes(raw);
                raw[6] = (byte) ((raw[6] & 0x0f) | 0x40);
                raw[8] = (byte) ((raw[8] & 0x3f) | 0x80);
                ByteBuffer buf = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN);
                UUID candidate = new UUID(buf.getLong(), buf.getLong());
                if (!ZERO_UUID.equals(candidate) && used.add(candidate)) {
                    return candidate;
                }
            }
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    private static int compareUuidUnsigned(UUID a, UUID b) {
        int msb = Long.compareUnsigned(a.getMostSignificantBits(), b.getMostSignificantBits());
        if (msb != 0) {
            return msb;
        }
        return Long.compareUnsigned(a.getLeastSignificantBits(), b.getLeastSignificantBits());
    }

    private static boolean isStrictStandardBase64(String text) {
        int len = text.length();
        int pad = 0;
        if (len >= 1 && text.charAt(len - 1) == '=') {
            pad++;
            if (len >= 2 && text.charAt(len - 2) == '=') {
                pad++;
            }
        }
        int bodyEnd = len - pad;
        if (bodyEnd <= 0) {
            return false;
        }
        for (int i = 0; i < bodyEnd; i++) {
            char c = text.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '+'
                    || c == '/';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static final class ProtoReader {
        private final byte[] data;
        private int offset;
        private final int end;

        ProtoReader(byte[] data, int start, int end) {
            this.data = Objects.requireNonNull(data);
            this.offset = start;
            this.end = end;
        }

        boolean hasRemaining() {
            return offset < end;
        }

        long readTag() {
            long tag = readVarintRaw();
            long field = tag >>> 3;
            int wire = (int) (tag & 7);
            if (field <= 0L || field > Integer.MAX_VALUE) {
                throw invalid();
            }
            if (wire != WIRE_VARINT && wire != WIRE_FIXED64
                    && wire != WIRE_LENGTH_DELIMITED && wire != WIRE_FIXED32) {
                throw invalid();
            }
            return tag;
        }

        long readVarintRaw() {
            long value = 0L;
            for (int shift = 0; shift < 64; shift += 7) {
                if (offset >= end) {
                    throw invalid();
                }
                int next = data[offset++] & 0xff;
                if (shift == 63 && (next & 0xfe) != 0) {
                    throw invalid();
                }
                value |= (long) (next & 0x7f) << shift;
                if ((next & 0x80) == 0) {
                    return value;
                }
            }
            throw invalid();
        }

        long readNonNegativeVarint() {
            long value = readVarintRaw();
            if (value < 0L) {
                throw invalid();
            }
            return value;
        }

        byte[] readBytes() {
            long length = readNonNegativeVarint();
            if (length > end - offset || length > MAX_BLOB_BYTES) {
                throw invalid();
            }
            int len = (int) length;
            byte[] copy = Arrays.copyOfRange(data, offset, offset + len);
            offset += len;
            return copy;
        }

        void skipField(int wire, int depth) {
            if (depth > MAX_PROTO_DEPTH) {
                throw invalid();
            }
            switch (wire) {
                case WIRE_VARINT -> readVarintRaw();
                case WIRE_FIXED64 -> {
                    if (end - offset < 8) {
                        throw invalid();
                    }
                    offset += 8;
                }
                case WIRE_LENGTH_DELIMITED -> {
                    long length = readNonNegativeVarint();
                    if (length > end - offset || length > MAX_BLOB_BYTES) {
                        throw invalid();
                    }
                    offset += (int) length;
                }
                case WIRE_FIXED32 -> {
                    if (end - offset < 4) {
                        throw invalid();
                    }
                    offset += 4;
                }
                default -> throw invalid();
            }
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid Watch Weather locations payload");
    }
}
