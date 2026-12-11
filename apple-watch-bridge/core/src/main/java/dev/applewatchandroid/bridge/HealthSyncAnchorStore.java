package dev.applewatchandroid.bridge;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Durable, pair-scoped, SHA-256-verified per-entity NanoSync anchor map.
 *
 * <p>Tracks the highest received {@code endAnchor} per HealthDaemon {@code HDSyncEntityIdentifier}
 * so incremental {@code Changes} pulls advance smoothly past initial batches instead of re-reading
 * from anchor 0 forever. Monotonically advances anchors only when {@code endAnchor > current}.</p>
 */
final class HealthSyncAnchorStore {
    private static final int MAGIC = 0x41574841; // "AWHA"
    private static final int FORMAT_VERSION = 1;
    private static final int MAX_FILE_BYTES = 16 * 1024;
    private static final int MAX_ENTITIES = 128;

    private final Path directory;

    HealthSyncAnchorStore(Path directory) {
        this.directory = directory;
    }

    /** Extracts the authoritative HealthDaemon entity code from a decoded {@code CHANGE} node. */
    static Long entityCode(NativeHealthChangesCodec.Node change) {
        if (change == null || change.schema != NativeHealthChangesCodec.Schema.CHANGE) return null;
        var identifiers = change.children(9);
        if (!identifiers.isEmpty()) {
            var id = identifiers.get(0);
            if (id.unknownFields() == 0 && id.string(1) == null) {
                Long code = id.int64(2);
                if (code != null && code > 0) return code;
            }
            return null;
        }
        Integer legacy = change.int32(1);
        if (legacy == null) return null;
        return switch (legacy) {
            case 1 -> 2L;   // Category
            case 2 -> 4L;   // Quantity
            case 3 -> 5L;   // Workout
            case 4 -> 1L;   // ActivityCache
            case 10 -> 11L; // Source
            case 12 -> 13L; // Device
            case 16 -> 16L; // Unprotected Defaults
            case 17 -> 17L; // Protected Defaults
            case 18 -> 18L; // LocationSeries
            case 19 -> 19L; // DeletedSamples
            default -> null;
        };
    }

    synchronized Map<Long, Long> read(UUID pair, UUID local, UUID peer) {
        if (pair == null || local == null || peer == null) return Collections.emptyMap();
        Path file = fileFor(pair);
        try {
            if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                return Collections.emptyMap();
            }
            long size = Files.size(file);
            if (size < 88 || size > MAX_FILE_BYTES) return Collections.emptyMap();
            byte[] raw = Files.readAllBytes(file);
            int bodyLen = raw.length - 32;
            if (!MessageDigest.isEqual(sha256(raw, 0, bodyLen), Arrays.copyOfRange(raw, bodyLen, raw.length))) {
                return Collections.emptyMap();
            }
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw, 0, bodyLen))) {
                if (in.readInt() != MAGIC || in.readInt() != FORMAT_VERSION) return Collections.emptyMap();
                UUID storedPair = new UUID(in.readLong(), in.readLong());
                UUID storedLocal = new UUID(in.readLong(), in.readLong());
                UUID storedPeer = new UUID(in.readLong(), in.readLong());
                if (!pair.equals(storedPair) || !local.equals(storedLocal) || !peer.equals(storedPeer)) {
                    return Collections.emptyMap();
                }
                int count = in.readInt();
                if (count < 0 || count > MAX_ENTITIES) return Collections.emptyMap();
                Map<Long, Long> out = new TreeMap<>();
                for (int i = 0; i < count; i++) {
                    long entity = in.readLong();
                    long anchor = in.readLong();
                    if (entity > 0 && anchor >= 0) {
                        out.put(entity, anchor);
                    }
                }
                return Collections.unmodifiableMap(out);
            }
        } catch (Exception ignored) {
            return Collections.emptyMap();
        }
    }

    /**
     * Advances anchors monotonically from a decoded {@code CHANGE_SET} (non-speculative completed
     * changes only). Returns {@code true} if at least one entity anchor moved strictly forward.
     */
    synchronized boolean advanceFromChangeSet(UUID pair, UUID local, UUID peer,
                                              NativeHealthChangesCodec.Node changeSet) throws IOException {
        if (pair == null || local == null || peer == null || changeSet == null
                || changeSet.schema != NativeHealthChangesCodec.Schema.CHANGE_SET) {
            return false;
        }
        Map<Long, Long> merged = new TreeMap<>(read(pair, local, peer));
        boolean advanced = false;
        for (var change : changeSet.children(1)) {
            if (Boolean.TRUE.equals(change.bool(6))) continue; // Speculative changes never advance anchors.
            Long seq = change.int64(7);
            boolean done = Boolean.TRUE.equals(change.bool(8));
            if (seq != null && !done) continue; // Intermediate chunk in a sequence.
            Long entity = entityCode(change);
            Long start = change.int64(2);
            Long end = change.int64(3);
            if (entity == null || start == null || end == null || start < 0 || end < start) continue;
            long prev = merged.getOrDefault(entity, 0L);
            if (end > prev && (merged.containsKey(entity) || merged.size() < MAX_ENTITIES)) {
                merged.put(entity, end);
                advanced = true;
            }
        }
        if (advanced) {
            write(pair, local, peer, merged);
        }
        return advanced;
    }

    synchronized void write(UUID pair, UUID local, UUID peer, Map<Long, Long> anchors) throws IOException {
        if (pair == null || local == null || peer == null) throw new IllegalArgumentException("Missing anchor scope");
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)
                && !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Invalid anchor store directory");
        }
        Files.createDirectories(directory);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(512);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(MAGIC);
            out.writeInt(FORMAT_VERSION);
            out.writeLong(pair.getMostSignificantBits());
            out.writeLong(pair.getLeastSignificantBits());
            out.writeLong(local.getMostSignificantBits());
            out.writeLong(local.getLeastSignificantBits());
            out.writeLong(peer.getMostSignificantBits());
            out.writeLong(peer.getLeastSignificantBits());
            Map<Long, Long> clean = new TreeMap<>();
            if (anchors != null) {
                for (Map.Entry<Long, Long> e : anchors.entrySet()) {
                    if (e.getKey() != null && e.getKey() > 0 && e.getValue() != null && e.getValue() >= 0
                            && clean.size() < MAX_ENTITIES) {
                        clean.put(e.getKey(), e.getValue());
                    }
                }
            }
            out.writeInt(clean.size());
            for (Map.Entry<Long, Long> e : clean.entrySet()) {
                out.writeLong(e.getKey());
                out.writeLong(e.getValue());
            }
            out.flush();
        }
        byte[] body = baos.toByteArray();
        byte[] hash = sha256(body, 0, body.length);
        byte[] full = Arrays.copyOf(body, body.length + hash.length);
        System.arraycopy(hash, 0, full, body.length, hash.length);

        Path dst = fileFor(pair);
        if (Files.exists(dst, LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(dst, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Refusing to overwrite non-regular anchor file");
        }
        Path tmp = null;
        try {
            tmp = Files.createTempFile(directory, "anchors-", ".tmp");
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                ByteBuffer buf = ByteBuffer.wrap(full);
                while (buf.hasRemaining()) ch.write(buf);
                ch.force(true);
            }
            try {
                Files.move(tmp, dst, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException fallback) {
                Files.move(tmp, dst, StandardCopyOption.REPLACE_EXISTING);
            }
            tmp = null;
            try (FileChannel parent = FileChannel.open(directory, StandardOpenOption.READ)) {
                parent.force(true);
            } catch (IOException ignored) { }
        } finally {
            if (tmp != null) {
                try { Files.deleteIfExists(tmp); } catch (IOException ignored) { }
            }
            Arrays.fill(body, (byte) 0);
            Arrays.fill(hash, (byte) 0);
            Arrays.fill(full, (byte) 0);
        }
    }

    private Path fileFor(UUID pair) {
        return directory.resolve(pair + ".anchors");
    }

    private static byte[] sha256(byte[] data, int off, int len) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(data, off, len);
            return md.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
