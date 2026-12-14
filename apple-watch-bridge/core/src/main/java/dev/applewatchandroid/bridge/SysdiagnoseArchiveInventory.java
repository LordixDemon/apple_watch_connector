package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Read-only archive inventory: Watch7,5 23S303 SystemDiagnosticIDS, types 6/7.
 * The payload is UTF-8, despite the outer IDS Protobuf envelope. The Watch
 * replies with a new type-7 request containing an NSKeyedArchiver array.
 * No named Objective-C classes from that archive are instantiated.
 */
final class SysdiagnoseArchiveInventory {
    static final String COMMAND = "REQUEST_DIAGNOSTIC_ARCHIVES";
    static final String TOPIC = "com.apple.private.alloy.sysdiagnose";
    static final String IPC_PREFIX = "SYSDIAGNOSE_INVENTORY_V1:";
    static final int LIST_REQUEST = 6;
    static final int LIST_RESULT = 7;
    static final int MAX_BYTES = 256 * 1024;
    static final int MAX_ARCHIVES = 64;
    static final int MAX_IPC_JSON_BYTES = 16 * 1024;
    private final Set<String> pending = new LinkedHashSet<>();

    record Snapshot(long observedAt, boolean correlated, int entryCount, List<String> archives) {
        Snapshot {
            if (observedAt < 0 || entryCount < 0 || archives == null || archives.size() > MAX_ARCHIVES) {
                throw new IllegalArgumentException("Invalid sysdiagnose inventory snapshot");
            }
            for (String archive : archives) {
                if (!SysdiagnoseCollection.isSafeArchiveBasename(archive)) {
                    throw new IllegalArgumentException("Invalid sysdiagnose archive name");
                }
            }
            archives = List.copyOf(archives);
        }

        @Override
        public String toString() {
            return "SysdiagnoseInventorySnapshot[entries=" + entryCount + "]";
        }
    }

    static void requireReadOnlyRequest(int type, byte[] payload) {
        if (type != LIST_REQUEST || payload == null || payload.length != 36) {
            throw new IllegalArgumentException("Only a sysdiagnose archive-list request with a UUID is supported");
        }
        String nonce = new String(payload, StandardCharsets.US_ASCII);
        if (!UUID.fromString(nonce).toString().equalsIgnoreCase(nonce)) {
            throw new IllegalArgumentException("Invalid sysdiagnose inventory correlation");
        }
    }

    void queued(int type, byte[] payload) {
        requireReadOnlyRequest(type, payload);
        if (pending.size() >= 4) pending.remove(pending.iterator().next());
        pending.add(new String(payload, StandardCharsets.US_ASCII));
    }

    /** Empty inventories omit the nonce in Apple's implementation. They are
     * reported as uncorrelated and never used to advance pairing/setup state. */
    Observation receive(int type, byte[] payload, Path parent) throws IOException {
        if (type != LIST_RESULT || pending.isEmpty()) return null;
        if (payload == null || payload.length == 0 || payload.length > MAX_BYTES) {
            throw new IllegalArgumentException("Invalid sysdiagnose inventory size");
        }
        Object decoded = AppleBinaryPropertyList.decode(payload);
        try {
            if (!(decoded instanceof Map<?, ?> archive)
                    || !"NSKeyedArchiver".equals(archive.get("$archiver"))
                    || !Long.valueOf(100000).equals(archive.get("$version"))
                    || !(archive.get("$objects") instanceof List<?> objects)
                    || objects.isEmpty() || objects.size() > 4096
                    || !(archive.get("$top") instanceof Map<?, ?> top)) {
                throw new IllegalArgumentException("Invalid sysdiagnose keyed archive");
            }
            Object root = resolve(objects, top.get("root"));
            if (!(root instanceof Map<?, ?> array)
                    || !Set.of("NSArray", "NSMutableArray").contains(className(objects, array))
                    || !(array.get("NS.objects") instanceof List<?> items)
                    || items.isEmpty() || items.size() > 1025) {
                throw new IllegalArgumentException("Invalid sysdiagnose archive-list root");
            }
            Object first = resolve(objects, items.get(0));
            String correlation = first instanceof String string ? string : null;
            boolean empty = items.size() == 1 && first instanceof Map<?, ?> object
                    && "NSNull".equals(className(objects, object));
            if (!empty && (correlation == null || !pending.contains(correlation))) return null;
            Path directory = DurableFileIo.createPrivateTempDirectory(parent, "apple-watch-bridge-sysdiagnose-");
            Path file = directory.resolve("inventory.bplist");
            try (SeekableByteChannel channel = DurableFileIo.newPrivateByteChannel(
                    file, Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE))) {
                ByteBuffer data = ByteBuffer.wrap(payload);
                while (data.hasRemaining()) channel.write(data);
            }
            // The nonce-less empty reply cannot identify one of several requests.
            if (empty) pending.clear(); else pending.remove(correlation);
            List<String> archives = empty ? List.of() : extractSafeArchives(objects, items);
            return new Observation(!empty, empty ? 0 : items.size() - 1, file, empty ? null : correlation, archives);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    private static List<String> extractSafeArchives(List<?> objects, List<?> items) {
        Set<String> safe = new LinkedHashSet<>();
        for (int i = 1; i < items.size() && safe.size() < MAX_ARCHIVES; i++) {
            Object item = resolve(objects, items.get(i));
            if (!(item instanceof String raw)) continue;
            String sanitized = sanitizeArchiveBasename(raw);
            if (sanitized != null) safe.add(sanitized);
        }
        return List.copyOf(safe);
    }

    static String sanitizeArchiveBasename(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > 1024
                || raw.indexOf('\0') >= 0 || raw.indexOf('\n') >= 0 || raw.indexOf('\r') >= 0
                || raw.contains("..") || raw.contains("\\")) {
            return null;
        }
        int slash = raw.lastIndexOf('/');
        String base = slash >= 0 ? raw.substring(slash + 1) : raw;
        return SysdiagnoseCollection.isSafeArchiveBasename(base) ? base : null;
    }

    static String encodeIpcJson(long observedAt, boolean correlated, int entryCount, List<String> archives) {
        Snapshot snapshot = new Snapshot(observedAt, correlated, entryCount, archives == null ? List.of() : archives);
        StringBuilder out = new StringBuilder();
        out.append("{\"observedAt\":").append(snapshot.observedAt())
                .append(",\"correlated\":").append(snapshot.correlated())
                .append(",\"entryCount\":").append(snapshot.entryCount())
                .append(",\"archives\":[");
        List<String> names = snapshot.archives();
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) out.append(',');
            out.append('"').append(names.get(i)).append('"');
        }
        out.append("]}");
        String encoded = out.toString();
        if (encoded.getBytes(StandardCharsets.UTF_8).length > MAX_IPC_JSON_BYTES) {
            throw new IllegalArgumentException("Sysdiagnose inventory IPC exceeds limit");
        }
        return encoded;
    }

    static Snapshot decodeIpcJson(String json) {
        if (json == null || json.isEmpty()) {
            throw new IllegalArgumentException("Missing sysdiagnose inventory JSON");
        }
        byte[] raw = json.getBytes(StandardCharsets.UTF_8);
        try {
            if (raw.length > MAX_IPC_JSON_BYTES) {
                throw new IllegalArgumentException("Sysdiagnose inventory JSON exceeds limit");
            }
            Object decoded = BoundedJson.decode(raw, MAX_IPC_JSON_BYTES);
            if (!(decoded instanceof Map<?, ?> map)
                    || !map.keySet().equals(Set.of("observedAt", "correlated", "entryCount", "archives"))
                    || !(map.get("observedAt") instanceof Number obsNum)
                    || !(map.get("correlated") instanceof Boolean correlated)
                    || !(map.get("entryCount") instanceof Number countNum)
                    || !(map.get("archives") instanceof List<?> rawList)) {
                throw new IllegalArgumentException("Invalid sysdiagnose inventory JSON");
            }
            double obsVal = obsNum.doubleValue();
            double countVal = countNum.doubleValue();
            if (!Double.isFinite(obsVal) || obsVal < 0 || Math.rint(obsVal) != obsVal
                    || !Double.isFinite(countVal) || countVal < 0 || countVal > Integer.MAX_VALUE
                    || Math.rint(countVal) != countVal
                    || rawList.size() > MAX_ARCHIVES) {
                throw new IllegalArgumentException("Invalid sysdiagnose inventory bounds");
            }
            List<String> archives = new ArrayList<>(rawList.size());
            for (Object entry : rawList) {
                if (!(entry instanceof String name) || !SysdiagnoseCollection.isSafeArchiveBasename(name)) {
                    throw new IllegalArgumentException("Invalid sysdiagnose archive entry");
                }
                archives.add(name);
            }
            return new Snapshot((long) obsVal, correlated, (int) countVal, archives);
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    void reset() { pending.clear(); }

    private static Object resolve(List<?> objects, Object reference) {
        if (!(reference instanceof AppleBinaryPropertyList.Uid uid)
                || uid.value() <= 0 || uid.value() >= objects.size()) {
            throw new IllegalArgumentException("Invalid sysdiagnose archive reference");
        }
        return objects.get(uid.value());
    }

    private static String className(List<?> objects, Map<?, ?> object) {
        Object definition = resolve(objects, object.get("$class"));
        if (!(definition instanceof Map<?, ?> dictionary)
                || !(dictionary.get("$classname") instanceof String name)) {
            throw new IllegalArgumentException("Invalid sysdiagnose archive class descriptor");
        }
        return name;
    }

    static final class Observation {
        final boolean correlated;
        final int entries;
        final Path file;
        final String correlation;
        final List<String> archives;
        Observation(boolean correlated, int entries, Path file, String correlation, List<String> archives) {
            this.correlated = correlated;
            this.entries = entries;
            this.file = file;
            this.correlation = correlation;
            this.archives = archives == null ? List.of() : List.copyOf(archives);
        }
    }
}
