package dev.applewatchandroid.bridge;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Durable pair-scoped Coherence CRDT v5 mirror for Watch Weather saved locations
 * ({@code <filesRoot>/weather-locations-mirror/<pair>/mirror.bin}).
 *
 * <p>Persists stable per-pair replica UUIDs, monotonic CRDT clocks, observed Watch version maps,
 * and the latest NPS source timestamp via cross-platform {@link DurableFileIo}. Supports
 * non-mutating two-phase publishes ({@link #stagePublish} -&gt; IDS send -&gt;
 * {@link #commitStagedPublish}), inbound {@code watchData} observation, foreign-pair pruning,
 * symlink-hardened {@link #clearAll(Path)}, and explicit {@link #destroy()} wiping.</p>
 */
final class WeatherLocationsMirror {
    static final String DIR_NAME = "weather-locations-mirror";
    static final String FILE_NAME = "mirror.bin";
    private static final int MAGIC = 0x574C4D31; // "WLM1"
    private static final int FORMAT_VERSION = 1;
    private static final int MAX_STORE_BYTES = 512 * 1024;
    private static final int MIN_STORE_BYTES = 212;
    private static final int WIPE_CHUNK_BYTES = 4096;

    /** Non-mutating staged publish holding candidate CRDT state, CRDT blob, and NPS payload. */
    static final class StagedPublish implements AutoCloseable {
        private final NativeWeatherLocationsCodec.CrdtState nextState;
        private final double nextSourceTimestamp;
        private final byte[] crdtBlob;
        private final byte[] npsPayload;
        private boolean committed;
        private boolean closed;

        private StagedPublish(
                NativeWeatherLocationsCodec.CrdtState nextState,
                double nextSourceTimestamp,
                byte[] crdtBlob,
                byte[] npsPayload) {
            this.nextState = nextState;
            this.nextSourceTimestamp = nextSourceTimestamp;
            this.crdtBlob = crdtBlob;
            this.npsPayload = npsPayload;
        }

        byte[] npsProtobufPayload() {
            if (closed) {
                throw new IllegalStateException("StagedPublish already closed");
            }
            return npsPayload.clone();
        }

        byte[] crdtBlobCopy() {
            if (closed) {
                throw new IllegalStateException("StagedPublish already closed");
            }
            return crdtBlob.clone();
        }

        double sourceTimestamp() {
            return nextSourceTimestamp;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            Arrays.fill(crdtBlob, (byte) 0);
            Arrays.fill(npsPayload, (byte) 0);
        }
    }

    private final UUID pair;
    private final Path baseDir;
    private final Path pairDir;
    private final Path file;

    private NativeWeatherLocationsCodec.CrdtState state;
    private double lastSourceTimestamp;
    private boolean unavailable;
    private boolean destroyed;

    WeatherLocationsMirror(Path filesRoot, UUID pair) throws IOException {
        if (filesRoot == null || pair == null) {
            throw new IllegalArgumentException("Weather mirror root and pair are required");
        }
        if (Files.isSymbolicLink(filesRoot)) {
            throw new IOException("Weather mirror root must not be a symlink");
        }
        this.pair = pair;
        this.baseDir = filesRoot.resolve(DIR_NAME);
        if (Files.isSymbolicLink(baseDir)) {
            throw new IOException("Weather locations mirror base must not be a symlink");
        }
        pruneForeignPairs(baseDir, pair.toString());

        this.pairDir = baseDir.resolve(pair.toString());
        if (Files.isSymbolicLink(pairDir)) {
            throw new IOException("Weather locations mirror pair directory must not be a symlink");
        }
        this.file = pairDir.resolve(FILE_NAME);
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Invalid weather locations mirror file");
            }
            Path realPairDir = pairDir.toRealPath();
            Path realFile = file.toRealPath();
            if (!realPairDir.equals(realFile.getParent())) {
                throw new IOException("Weather locations mirror path escaped pair directory");
            }
            long size = Files.size(file);
            if (size < MIN_STORE_BYTES || size > MAX_STORE_BYTES) {
                throw new IOException("Invalid weather locations mirror size");
            }
            byte[] bytes = null;
            try (InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                bytes = input.readNBytes(MAX_STORE_BYTES + 1);
                if (bytes.length < MIN_STORE_BYTES || bytes.length > MAX_STORE_BYTES) {
                    throw new IOException("Weather locations mirror size out of bounds");
                }
                decodeStore(bytes);
            } finally {
                BridgeCodecSupport.wipe(bytes);
            }
        } else {
            this.state = NativeWeatherLocationsCodec.CrdtState.freshRandom();
            this.lastSourceTimestamp = 0.0;
        }
    }

    synchronized boolean available() {
        return !unavailable && !destroyed;
    }

    synchronized NativeWeatherLocationsCodec.CrdtState stateCopyForTesting() {
        if (destroyed || unavailable) {
            throw new IllegalStateException("Weather locations mirror is unavailable");
        }
        return state.copy();
    }

    synchronized double lastSourceTimestampForTesting() {
        if (destroyed || unavailable) {
            throw new IllegalStateException("Weather locations mirror is unavailable");
        }
        return lastSourceTimestamp;
    }

    synchronized void destroy() {
        if (destroyed) {
            return;
        }
        destroyed = true;
        unavailable = true;
        if (state != null) {
            state.clearForDestroy();
        }
        lastSourceTimestamp = 0.0;
    }

    /**
     * Phase 1 (non-mutating): prepares a stateful Coherence CRDT v5 blob and one-way NPS
     * {@code phoneData} payload without mutating in-memory or on-disk mirror state.
     */
    synchronized StagedPublish stagePublish(
            List<NativeWeatherLocationsCodec.City> cities,
            long wallClockMs) {
        if (destroyed || unavailable) {
            throw new IllegalStateException("Weather locations mirror is unavailable");
        }
        if (cities == null || wallClockMs <= 0L) {
            throw new IllegalArgumentException("Invalid weather locations publish context");
        }
        double appleNow = wallClockMs / 1000.0 - WatchSettingsCodec.APPLE_EPOCH_UNIX_SECONDS;
        if (!Double.isFinite(appleNow) || appleNow <= 0.0) {
            throw new IllegalArgumentException("Invalid Apple reference timestamp");
        }
        double nextTs = Math.max(appleNow, Math.nextUp(lastSourceTimestamp));
        if (!Double.isFinite(nextTs) || nextTs > appleNow + 5.0) {
            throw new IllegalArgumentException("Weather locations clock cannot advance safely");
        }
        NativeWeatherLocationsCodec.CrdtState nextState = state.copy();
        byte[] crdtBlob = NativeWeatherLocationsCodec.encodeStatefulBlob(nextState, cities);
        byte[] npsPayload = null;
        try {
            npsPayload = NativeWeatherLocationsCodec.encodeUserDefaultsPayload(crdtBlob, nextTs);
            return new StagedPublish(nextState, nextTs, crdtBlob, npsPayload);
        } catch (RuntimeException failure) {
            BridgeCodecSupport.wipe(crdtBlob);
            BridgeCodecSupport.wipe(npsPayload);
            throw failure;
        }
    }

    /**
     * Phase 2: atomically persists a staged publish to {@code mirror.bin} and promotes it to
     * in-memory state. Invoke ONLY after IDS send + operational tracker registration succeed.
     */
    synchronized void commitStagedPublish(StagedPublish staged) throws IOException {
        if (destroyed || unavailable) {
            throw new IOException("Weather locations mirror is unavailable");
        }
        if (staged == null || staged.closed || staged.committed) {
            throw new IllegalArgumentException("Invalid or already-committed staged publish");
        }
        NativeWeatherLocationsCodec.CrdtState promoted = staged.nextState.copy();
        persistAtomic(promoted, staged.nextSourceTimestamp);
        this.state = promoted;
        this.lastSourceTimestamp = staged.nextSourceTimestamp;
        staged.committed = true;
    }

    /**
     * Observes an inbound NanoPreferencesSync message ({@code group.com.apple.weather} /
     * {@code watchData}), monotonically merging Watch causal metadata into the mirror.
     * Does NOT destroy the caller-owned {@code message}; destroys only local copied keys.
     */
    synchronized boolean observe(
            PairedSyncCodec.UserDefaultsMessage message,
            boolean backupEnvelope,
            long wallClockMs) throws IOException {
        if (destroyed || unavailable) {
            throw new IOException("Reload paired weather locations mirror before continuing");
        }
        if (message == null || !NativeWeatherLocationsCodec.DOMAIN.equals(message.domain)) {
            return false;
        }
        if (wallClockMs <= 0L) {
            throw new IllegalArgumentException("Invalid weather observation wall clock");
        }
        double appleNow = wallClockMs / 1000.0 - WatchSettingsCodec.APPLE_EPOCH_UNIX_SECONDS;
        if (!Double.isFinite(appleNow) || appleNow <= 0.0) {
            throw new IllegalArgumentException("Invalid weather observation wall clock");
        }
        if (!backupEnvelope) {
            if (!Double.isFinite(message.timestamp)
                    || message.timestamp < 0.0
                    || message.timestamp > appleNow + 5.0) {
                throw new IllegalArgumentException("Invalid weather NPS message timestamp");
            }
        }

        List<PairedSyncCodec.UserDefaultsKey> keys = message.keys();
        NativeWeatherLocationsCodec.CrdtState nextState = state.copy();
        double nextLastSourceTs = lastSourceTimestamp;
        boolean changed = false;
        try {
            for (PairedSyncCodec.UserDefaultsKey key : keys) {
                if (key == null || !NativeWeatherLocationsCodec.KEY_WATCH_DATA.equals(key.key)) {
                    continue;
                }
                double keyTs = 0.0;
                if (!backupEnvelope) {
                    keyTs = key.timestamp != null ? key.timestamp : message.timestamp;
                    if (!Double.isFinite(keyTs) || keyTs < 0.0 || keyTs > appleNow + 5.0) {
                        continue;
                    }
                }
                byte[] raw = key.value();
                byte[] crdtBlob = null;
                try {
                    if (raw == null || raw.length == 0) {
                        continue;
                    }
                    NativeWeatherLocationsCodec.DecodedWatchData decoded;
                    try {
                        crdtBlob = BinaryPropertyListCodec.decodeDataRoot(raw);
                        decoded = NativeWeatherLocationsCodec.decodeWatchDataBlob(crdtBlob);
                    } catch (IllegalArgumentException invalidWatchData) {
                        continue;
                    }
                    try {
                        if (nextState.mergeObserved(decoded)) {
                            changed = true;
                        }
                    } catch (IllegalArgumentException replicaOverflow) {
                        continue;
                    }
                    if (!backupEnvelope && keyTs > nextLastSourceTs) {
                        nextLastSourceTs = keyTs;
                        changed = true;
                    }
                } finally {
                    BridgeCodecSupport.wipe(crdtBlob);
                    BridgeCodecSupport.wipe(raw);
                }
            }
            if (!changed) {
                return false;
            }
            persistAtomic(nextState, nextLastSourceTs);
            this.state = nextState;
            this.lastSourceTimestamp = nextLastSourceTs;
            return true;
        } finally {
            for (PairedSyncCodec.UserDefaultsKey key : keys) {
                key.destroy();
            }
        }
    }

    /**
     * Null-safe, symlink-safe cleanup of {@code <filesRoot>/weather-locations-mirror/},
     * zero-overwriting {@code mirror.bin} files before deletion and swallowing
     * {@link IOException}/{@link SecurityException}.
     */
    static void clearAll(Path filesRoot) {
        if (filesRoot == null) {
            return;
        }
        try {
            if (Files.isSymbolicLink(filesRoot)) {
                return;
            }
            Path base = filesRoot.resolve(DIR_NAME);
            if (!Files.exists(base, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(base)
                    || !Files.isDirectory(base, LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(base)) {
                for (Path child : stream) {
                    wipeAndDeleteSubtree(child);
                }
            }
            try {
                Files.deleteIfExists(base);
            } catch (IOException | SecurityException ignored) {
            }
        } catch (IOException | SecurityException ignored) {
        }
    }

    private static void pruneForeignPairs(Path base, String keepPairName) {
        if (!Files.exists(base, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(base)
                || !Files.isDirectory(base, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(base)) {
            for (Path child : stream) {
                Path fileName = child.getFileName();
                if (fileName == null || keepPairName.equals(fileName.toString())) {
                    continue;
                }
                wipeAndDeleteSubtree(child);
            }
        } catch (IOException | SecurityException ignored) {
        }
    }

    private static void wipeAndDeleteSubtree(Path target) {
        try {
            if (Files.isSymbolicLink(target)) {
                return;
            }
            if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
                try (DirectoryStream<Path> children = Files.newDirectoryStream(target)) {
                    for (Path entry : children) {
                        if (Files.isSymbolicLink(entry)) {
                            continue;
                        }
                        if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                            zeroOverwriteRegularFile(entry);
                            Files.deleteIfExists(entry);
                        }
                    }
                }
                Files.deleteIfExists(target);
            } else if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                zeroOverwriteRegularFile(target);
                Files.deleteIfExists(target);
            }
        } catch (IOException | SecurityException ignored) {
        }
    }

    private static void zeroOverwriteRegularFile(Path file) {
        try {
            long size = Files.size(file);
            if (size <= 0L || size > MAX_STORE_BYTES) {
                return;
            }
            try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
                byte[] zeros = new byte[WIPE_CHUNK_BYTES];
                long remaining = size;
                while (remaining > 0L) {
                    int chunk = (int) Math.min(zeros.length, remaining);
                    ByteBuffer buf = ByteBuffer.wrap(zeros, 0, chunk);
                    while (buf.hasRemaining()) {
                        channel.write(buf);
                    }
                    remaining -= chunk;
                }
                channel.force(true);
            }
        } catch (IOException | SecurityException ignored) {
        }
    }

    private void persistAtomic(NativeWeatherLocationsCodec.CrdtState nextState, double nextLastTs)
            throws IOException {
        ensurePrivateDirectory(baseDir);
        ensurePrivateDirectory(pairDir);
        if (Files.isSymbolicLink(file)) {
            unavailable = true;
            throw new IOException("Weather mirror target must not be a symlink");
        }
        byte[] encoded = encodeStore(nextState, nextLastTs);
        Path temp = pairDir.resolve(".mirror." + UUID.randomUUID() + ".tmp");
        boolean moved = false;
        try {
            DurableFileIo.createPrivateFile(temp);
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(encoded);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            DurableFileIo.atomicMove(temp, file, true);
            moved = true;
            DurableFileIo.syncDirectory(pairDir);
        } catch (IOException failure) {
            unavailable = true;
            throw failure;
        } finally {
            Arrays.fill(encoded, (byte) 0);
            if (!moved) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static void ensurePrivateDirectory(Path dir) throws IOException {
        if (Files.isSymbolicLink(dir)) {
            throw new IOException("Weather mirror directory must not be a symlink");
        }
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            DurableFileIo.createPrivateDirectory(dir);
        } else if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Weather mirror path is not a directory");
        }
    }

    private byte[] encodeStore(NativeWeatherLocationsCodec.CrdtState s, double lastTs)
            throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(512);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC);
            out.writeInt(FORMAT_VERSION);
            writeUuid(out, pair);
            out.writeDouble(lastTs);
            writeUuid(out, s.seqUuid);
            writeUuid(out, s.seqAddedByUuid);
            writeUuid(out, s.setInstanceUuid);
            writeUuid(out, s.setVersionUuid);
            writeUuid(out, s.regTimestampUuid);
            writeUuid(out, s.orderTimestampUuid);
            out.writeLong(s.setClock);
            out.writeLong(s.regClock);
            out.writeLong(s.orderGen);
            out.writeLong(s.seqCharClock);
            out.writeLong(s.seqAddedByClock);
            writeVersionMap(out, s.observedSetVersion);
            writeVersionMap(out, s.observedSeqVersion);
            writeVersionMap(out, s.observedSeqAddedByVersion);
        }
        byte[] body = bytes.toByteArray();
        byte[] digest = DurableFileIo.newSha256().digest(body);
        try {
            bytes.write(digest);
            byte[] full = bytes.toByteArray();
            if (full.length > MAX_STORE_BYTES) {
                Arrays.fill(full, (byte) 0);
                throw new IOException("Encoded weather locations mirror exceeds size bound");
            }
            return full;
        } finally {
            Arrays.fill(body, (byte) 0);
            Arrays.fill(digest, (byte) 0);
        }
    }

    private void decodeStore(byte[] bytes) throws IOException {
        if (bytes.length < MIN_STORE_BYTES || bytes.length > MAX_STORE_BYTES) {
            throw new IOException("Invalid weather locations mirror size");
        }
        byte[] body = Arrays.copyOf(bytes, bytes.length - 32);
        byte[] checksum = Arrays.copyOfRange(bytes, bytes.length - 32, bytes.length);
        byte[] digest = DurableFileIo.newSha256().digest(body);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(body))) {
            if (!MessageDigest.isEqual(checksum, digest)) {
                throw new IOException("Weather locations mirror checksum mismatch");
            }
            int magic = in.readInt();
            int version = in.readInt();
            UUID storedPair = readUuid(in);
            if (magic != MAGIC || version != FORMAT_VERSION || !pair.equals(storedPair)) {
                throw new IOException("Weather locations mirror header/pair mismatch");
            }
            double storedLastTs = in.readDouble();
            if (!Double.isFinite(storedLastTs) || storedLastTs < 0.0) {
                throw new IOException("Invalid weather locations mirror timestamp");
            }
            UUID seqUuid = readUuid(in);
            UUID seqAddedByUuid = readUuid(in);
            UUID setInstanceUuid = readUuid(in);
            UUID setVersionUuid = readUuid(in);
            UUID regTimestampUuid = readUuid(in);
            UUID orderTimestampUuid = readUuid(in);
            long setClock = in.readLong();
            long regClock = in.readLong();
            long orderGen = in.readLong();
            long seqCharClock = in.readLong();
            long seqAddedByClock = in.readLong();
            Map<UUID, NativeWeatherLocationsCodec.IndexSet> observedSet = readVersionMap(in);
            Map<UUID, NativeWeatherLocationsCodec.IndexSet> observedSeq = readVersionMap(in);
            Map<UUID, NativeWeatherLocationsCodec.IndexSet> observedSeqAddedBy = readVersionMap(in);
            if (in.available() != 0) {
                throw new IOException("Trailing bytes in weather locations mirror");
            }
            try {
                this.state = new NativeWeatherLocationsCodec.CrdtState(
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
                        observedSet,
                        observedSeq,
                        observedSeqAddedBy);
            } catch (IllegalArgumentException corrupt) {
                throw new IOException("Corrupt weather locations mirror CRDT state", corrupt);
            }
            this.lastSourceTimestamp = storedLastTs;
        } finally {
            Arrays.fill(body, (byte) 0);
            Arrays.fill(checksum, (byte) 0);
            Arrays.fill(digest, (byte) 0);
        }
    }

    private static void writeUuid(DataOutputStream out, UUID uuid) throws IOException {
        out.writeLong(uuid.getMostSignificantBits());
        out.writeLong(uuid.getLeastSignificantBits());
    }

    private static UUID readUuid(DataInputStream in) throws IOException {
        return new UUID(in.readLong(), in.readLong());
    }

    private static void writeVersionMap(
            DataOutputStream out, Map<UUID, NativeWeatherLocationsCodec.IndexSet> map)
            throws IOException {
        int nonEmpty = 0;
        for (NativeWeatherLocationsCodec.IndexSet set : map.values()) {
            if (set != null && !set.isEmpty()) {
                nonEmpty++;
            }
        }
        out.writeInt(nonEmpty);
        for (Map.Entry<UUID, NativeWeatherLocationsCodec.IndexSet> entry : map.entrySet()) {
            NativeWeatherLocationsCodec.IndexSet set = entry.getValue();
            if (set == null || set.isEmpty()) {
                continue;
            }
            writeUuid(out, entry.getKey());
            List<NativeWeatherLocationsCodec.Range> ranges = set.ranges();
            out.writeInt(ranges.size());
            for (NativeWeatherLocationsCodec.Range range : ranges) {
                out.writeLong(range.start());
                out.writeLong(range.end());
            }
        }
    }

    private static Map<UUID, NativeWeatherLocationsCodec.IndexSet> readVersionMap(DataInputStream in)
            throws IOException {
        int count = in.readInt();
        if (count < 0 || count > NativeWeatherLocationsCodec.MAX_REPLICAS) {
            throw new IOException("Weather locations mirror replica count out of bounds");
        }
        Map<UUID, NativeWeatherLocationsCodec.IndexSet> map = new LinkedHashMap<>(count);
        for (int i = 0; i < count; i++) {
            UUID replica = readUuid(in);
            if (NativeWeatherLocationsCodec.ZERO_UUID.equals(replica) || map.containsKey(replica)) {
                throw new IOException("Duplicate or zero replica UUID in weather locations mirror");
            }
            int rangeCount = in.readInt();
            if (rangeCount <= 0 || rangeCount > NativeWeatherLocationsCodec.MAX_RANGES_PER_REPLICA) {
                throw new IOException("Weather locations mirror range count out of bounds");
            }
            NativeWeatherLocationsCodec.IndexSet set = new NativeWeatherLocationsCodec.IndexSet();
            for (int j = 0; j < rangeCount; j++) {
                long start = in.readLong();
                long end = in.readLong();
                try {
                    set.addRange(start, end);
                } catch (IllegalArgumentException badRange) {
                    throw new IOException("Corrupt IndexSet range in weather locations mirror", badRange);
                }
            }
            map.put(replica, set);
        }
        return map;
    }
}
