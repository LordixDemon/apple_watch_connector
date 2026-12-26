package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Pair-scoped private {@code 0600} allowlist store ({@code <filesDir>/wc-allowlist/<pairId>.json})
 * mapping authenticated third-party Android plugin callers {@code (androidPackage, certSha256)}
 * to approved non-{@code com.apple.*} Watch app bundle identifiers, plus a bounded in-memory
 * queue of pending unapproved callers ({@code <= 16}).
 */
final class WatchConnectivityAllowlistStore {
    static final String ALLOWLIST_DIR_NAME = "wc-allowlist";
    static final String STAGING_DIR_NAME = "wc-staging";
    static final String RESOURCES_DIR_NAME = "wc-resources";
    private static final int MAX_STORE_BYTES = 64 * 1024;
    private static final Set<String> ROOT_KEYS = Set.of("version", "pairId", "bindings");
    private static final Set<String> BINDING_KEYS = Set.of(
            "bindingId", "watchAppBundleId", "displayName",
            "androidPackage", "certSha256", "createdAtMs");

    private static final Object LOCK = new Object();
    private static final Map<UUID, Map<String, WatchConnectivityCodec.PendingCallerInfo>> PENDING_BY_PAIR =
            new LinkedHashMap<>();

    private WatchConnectivityAllowlistStore() {
    }

    record Binding(
            String bindingId,
            String watchAppBundleId,
            String displayName,
            String androidPackage,
            String certSha256,
            long createdAtMs) {
        Binding {
            if (!WatchConnectivityCodec.isCanonicalUuid(bindingId)) {
                throw new IllegalArgumentException("Invalid WC bindingId");
            }
            if (!IdsApplicationRoute.isValidWatchConnectivitySubService(watchAppBundleId)) {
                throw new IllegalArgumentException("Disallowed or invalid watchAppBundleId");
            }
            displayName = WatchConnectivityCodec.sanitizeDisplayString(
                    displayName, WatchConnectivityCodec.MAX_DISPLAY_NAME_CHARS);
            validateAndroidPackage(androidPackage);
            if (!WatchConnectivityCodec.isLowercaseSha256Hex(certSha256)) {
                throw new IllegalArgumentException("Invalid certSha256");
            }
            if (createdAtMs < 0L || createdAtMs > WatchConnectivityCodec.MAX_EPOCH_MS) {
                throw new IllegalArgumentException("Invalid binding createdAtMs");
            }
        }

        WatchConnectivityCodec.BindingInfo toCodecInfo(int connectedClients) {
            return new WatchConnectivityCodec.BindingInfo(
                    bindingId,
                    watchAppBundleId,
                    displayName,
                    androidPackage,
                    certSha256,
                    null,
                    createdAtMs,
                    connectedClients);
        }

        @Override
        public String toString() {
            return "WcAllowlistBinding[redacted]";
        }
    }

    static void validateAndroidPackage(String androidPackage) {
        if (!WatchConnectivityCodec.isValidPackageName(androidPackage)) {
            throw new IllegalArgumentException("Invalid androidPackage");
        }
        String lower = androidPackage.toLowerCase(Locale.ROOT);
        if ("com.apple".equals(lower) || lower.startsWith("com.apple.")) {
            throw new IllegalArgumentException("com.apple.* Android packages are disallowed");
        }
    }

    static List<Binding> loadBindings(Path filesDir, UUID pairId) {
        if (filesDir == null || pairId == null) {
            return List.of();
        }
        synchronized (LOCK) {
            return loadBindingsLocked(filesDir, pairId);
        }
    }

    static Set<String> approvedWatchAppBundleIds(Path filesDir, UUID pairId) {
        List<Binding> bindings = loadBindings(filesDir, pairId);
        if (bindings.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> out = new TreeSet<>();
        for (Binding b : bindings) {
            out.add(b.watchAppBundleId());
        }
        return Collections.unmodifiableSet(out);
    }

    static List<Binding> findBindingsForCaller(
            Path filesDir,
            UUID pairId,
            String androidPackage,
            String certSha256) {
        if (filesDir == null || pairId == null || androidPackage == null || certSha256 == null) {
            return List.of();
        }
        List<Binding> all = loadBindings(filesDir, pairId);
        List<Binding> matched = new ArrayList<>();
        for (Binding b : all) {
            if (b.androidPackage().equals(androidPackage) && b.certSha256().equals(certSha256)) {
                matched.add(b);
            }
        }
        return matched;
    }

    static Binding approve(
            Path filesDir,
            UUID pairId,
            String androidPackage,
            String certSha256,
            String watchAppBundleId,
            String displayName,
            long nowMs) throws IOException {
        Objects.requireNonNull(filesDir, "Missing filesDir");
        Objects.requireNonNull(pairId, "Missing pairId");
        validateAndroidPackage(androidPackage);
        if (!WatchConnectivityCodec.isLowercaseSha256Hex(certSha256)) {
            throw new IllegalArgumentException("Invalid certSha256");
        }
        if (!IdsApplicationRoute.isValidWatchConnectivitySubService(watchAppBundleId)) {
            throw new IllegalArgumentException("Disallowed or invalid watchAppBundleId");
        }
        String cleanDisplay = WatchConnectivityCodec.sanitizeDisplayString(
                displayName, WatchConnectivityCodec.MAX_DISPLAY_NAME_CHARS);
        long clampedNow = Math.max(0L, Math.min(nowMs, WatchConnectivityCodec.MAX_EPOCH_MS));
        synchronized (LOCK) {
            List<Binding> current = new ArrayList<>(loadBindingsLocked(filesDir, pairId));
            Binding existing = null;
            int existingIdx = -1;
            for (int i = 0; i < current.size(); i++) {
                Binding b = current.get(i);
                if (b.androidPackage().equals(androidPackage)
                        && b.certSha256().equals(certSha256)
                        && b.watchAppBundleId().equals(watchAppBundleId)) {
                    existing = b;
                    existingIdx = i;
                    break;
                }
            }
            Binding saved;
            if (existing != null) {
                saved = new Binding(
                        existing.bindingId(),
                        watchAppBundleId,
                        cleanDisplay != null ? cleanDisplay : existing.displayName(),
                        androidPackage,
                        certSha256,
                        existing.createdAtMs());
                current.set(existingIdx, saved);
            } else {
                if (current.size() >= WatchConnectivityCodec.MAX_ALLOWLIST) {
                    throw new IllegalStateException("WatchConnectivity binding limit (32) reached");
                }
                saved = new Binding(
                        UUID.randomUUID().toString(),
                        watchAppBundleId,
                        cleanDisplay,
                        androidPackage,
                        certSha256,
                        clampedNow);
                current.add(saved);
            }
            saveBindingsLocked(filesDir, pairId, current);
            Map<String, WatchConnectivityCodec.PendingCallerInfo> pending = PENDING_BY_PAIR.get(pairId);
            if (pending != null) {
                pending.remove(pendingKey(androidPackage, certSha256));
                if (pending.isEmpty()) {
                    PENDING_BY_PAIR.remove(pairId);
                }
            }
            return saved;
        }
    }

    static Binding revoke(Path filesDir, UUID pairId, String bindingId) throws IOException {
        Objects.requireNonNull(filesDir, "Missing filesDir");
        Objects.requireNonNull(pairId, "Missing pairId");
        if (!WatchConnectivityCodec.isCanonicalUuid(bindingId)) {
            throw new IllegalArgumentException("Invalid bindingId");
        }
        synchronized (LOCK) {
            List<Binding> current = new ArrayList<>(loadBindingsLocked(filesDir, pairId));
            Binding removed = null;
            Iterator<Binding> it = current.iterator();
            while (it.hasNext()) {
                Binding b = it.next();
                if (b.bindingId().equalsIgnoreCase(bindingId)) {
                    removed = b;
                    it.remove();
                    break;
                }
            }
            if (removed == null) {
                return null;
            }
            saveBindingsLocked(filesDir, pairId, current);
            return removed;
        }
    }

    static boolean recordPendingCaller(
            UUID pairId,
            String androidPackage,
            String certSha256,
            String requestedWatchAppBundleId,
            long nowMs) {
        if (pairId == null || androidPackage == null || certSha256 == null) {
            return false;
        }
        try {
            validateAndroidPackage(androidPackage);
            if (!WatchConnectivityCodec.isLowercaseSha256Hex(certSha256)) {
                return false;
            }
        } catch (IllegalArgumentException rejected) {
            return false;
        }
        String safeRequested = null;
        if (requestedWatchAppBundleId != null && !requestedWatchAppBundleId.isEmpty()) {
            if (!IdsApplicationRoute.isValidWatchConnectivitySubService(requestedWatchAppBundleId)) {
                // Never record com.apple.* or malformed bundle requests as pending approvals!
                return false;
            }
            safeRequested = requestedWatchAppBundleId;
        }
        long clampedNow = Math.max(0L, Math.min(nowMs, WatchConnectivityCodec.MAX_EPOCH_MS));
        synchronized (LOCK) {
            Map<String, WatchConnectivityCodec.PendingCallerInfo> pending =
                    PENDING_BY_PAIR.computeIfAbsent(pairId, k -> new LinkedHashMap<>());
            String key = pendingKey(androidPackage, certSha256);
            WatchConnectivityCodec.PendingCallerInfo prev = pending.get(key);
            if (prev != null) {
                WatchConnectivityCodec.PendingCallerInfo updated =
                        new WatchConnectivityCodec.PendingCallerInfo(
                                androidPackage,
                                certSha256,
                                safeRequested != null ? safeRequested : prev.requestedWatchAppBundleId(),
                                prev.firstSeenAtMs(),
                                clampedNow);
                pending.put(key, updated);
                return !Objects.equals(prev.requestedWatchAppBundleId(), updated.requestedWatchAppBundleId());
            }
            if (pending.size() >= WatchConnectivityCodec.MAX_PENDING_CALLERS) {
                String oldestKey = pending.keySet().iterator().next();
                pending.remove(oldestKey);
            }
            pending.put(key, new WatchConnectivityCodec.PendingCallerInfo(
                    androidPackage,
                    certSha256,
                    safeRequested,
                    clampedNow,
                    clampedNow));
            return true;
        }
    }

    static List<WatchConnectivityCodec.PendingCallerInfo> pendingCallers(UUID pairId) {
        if (pairId == null) {
            return List.of();
        }
        synchronized (LOCK) {
            Map<String, WatchConnectivityCodec.PendingCallerInfo> pending = PENDING_BY_PAIR.get(pairId);
            if (pending == null || pending.isEmpty()) {
                return List.of();
            }
            return List.copyOf(pending.values());
        }
    }

    static void clearForPair(Path filesDir, UUID pairId) {
        synchronized (LOCK) {
            if (pairId != null) {
                PENDING_BY_PAIR.remove(pairId);
                if (filesDir != null) {
                    IdsResourceTransferStore.deleteFileWindowsSafe(storeFile(filesDir, pairId));
                    IdsResourceTransferStore.deleteTreeWindowsSafe(
                            filesDir.resolve(RESOURCES_DIR_NAME).resolve(pairId.toString()));
                }
            }
            if (filesDir != null) {
                IdsResourceTransferStore.deleteTreeWindowsSafe(filesDir.resolve(STAGING_DIR_NAME));
            }
        }
    }

    static void clearAll(Path filesDir) {
        synchronized (LOCK) {
            PENDING_BY_PAIR.clear();
            if (filesDir != null) {
                IdsResourceTransferStore.deleteTreeWindowsSafe(filesDir.resolve(ALLOWLIST_DIR_NAME));
                IdsResourceTransferStore.deleteTreeWindowsSafe(filesDir.resolve(RESOURCES_DIR_NAME));
                IdsResourceTransferStore.deleteTreeWindowsSafe(filesDir.resolve(STAGING_DIR_NAME));
            }
        }
    }

    static void clearStaging(Path filesDir) {
        if (filesDir == null) {
            return;
        }
        synchronized (LOCK) {
            IdsResourceTransferStore.deleteTreeWindowsSafe(filesDir.resolve(STAGING_DIR_NAME));
        }
    }

    private static String pendingKey(String androidPackage, String certSha256) {
        return androidPackage + "|" + certSha256;
    }

    private static Path storeFile(Path filesDir, UUID pairId) {
        return filesDir.resolve(ALLOWLIST_DIR_NAME).resolve(pairId.toString() + ".json");
    }

    @SuppressWarnings("unchecked")
    private static List<Binding> loadBindingsLocked(Path filesDir, UUID pairId) {
        Path file = storeFile(filesDir, pairId);
        if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        byte[] bytes = null;
        try {
            long size = Files.size(file);
            if (size <= 0L || size > MAX_STORE_BYTES) {
                return List.of();
            }
            bytes = Files.readAllBytes(file);
            Object decoded = BoundedJson.decode(bytes, MAX_STORE_BYTES);
            if (!(decoded instanceof Map<?, ?> rawRoot)) {
                return List.of();
            }
            for (Object k : rawRoot.keySet()) {
                if (!(k instanceof String s) || !ROOT_KEYS.contains(s)) {
                    return List.of();
                }
            }
            Map<String, Object> root = (Map<String, Object>) rawRoot;
            Object ver = root.get("version");
            Object storedPair = root.get("pairId");
            Object rawBindings = root.get("bindings");
            if (!(ver instanceof Number n) || n.intValue() != WatchConnectivityCodec.VERSION
                    || !pairId.toString().equals(storedPair)
                    || !(rawBindings instanceof List<?> list)) {
                return List.of();
            }
            List<Binding> out = new ArrayList<>(Math.min(list.size(), WatchConnectivityCodec.MAX_ALLOWLIST));
            for (Object item : list) {
                if (out.size() >= WatchConnectivityCodec.MAX_ALLOWLIST) {
                    break;
                }
                if (!(item instanceof Map<?, ?> rawMap)) {
                    continue;
                }
                boolean keysOk = true;
                for (Object k : rawMap.keySet()) {
                    if (!(k instanceof String s) || !BINDING_KEYS.contains(s)) {
                        keysOk = false;
                        break;
                    }
                }
                if (!keysOk) {
                    continue;
                }
                Map<String, Object> m = (Map<String, Object>) rawMap;
                try {
                    String bindingId = (String) m.get("bindingId");
                    String watchAppBundleId = (String) m.get("watchAppBundleId");
                    String displayName = m.get("displayName") instanceof String ds ? ds : null;
                    String androidPackage = (String) m.get("androidPackage");
                    String certSha256 = (String) m.get("certSha256");
                    Number createdNum = (Number) m.get("createdAtMs");
                    if (createdNum == null) {
                        continue;
                    }
                    out.add(new Binding(
                            bindingId, watchAppBundleId, displayName,
                            androidPackage, certSha256, createdNum.longValue()));
                } catch (ClassCastException | IllegalArgumentException skipBadEntry) {
                    // Fail-closed on individual malformed entries.
                }
            }
            return Collections.unmodifiableList(out);
        } catch (IOException | RuntimeException unreadable) {
            return List.of();
        } finally {
            if (bytes != null) {
                Arrays.fill(bytes, (byte) 0);
            }
        }
    }

    private static void saveBindingsLocked(Path filesDir, UUID pairId, List<Binding> bindings)
            throws IOException {
        Path dir = filesDir.resolve(ALLOWLIST_DIR_NAME);
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(filesDir);
            DurableFileIo.createPrivateDirectory(dir);
        } else if (Files.isSymbolicLink(dir) || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("WC allowlist directory is invalid");
        }
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"version\":").append(WatchConnectivityCodec.VERSION)
                .append(",\"pairId\":");
        PizBufCodec.appendJsonString(sb, pairId.toString());
        sb.append(",\"bindings\":[");
        for (int i = 0; i < bindings.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            Binding b = bindings.get(i);
            sb.append("{\"bindingId\":");
            PizBufCodec.appendJsonString(sb, b.bindingId());
            sb.append(",\"watchAppBundleId\":");
            PizBufCodec.appendJsonString(sb, b.watchAppBundleId());
            if (b.displayName() != null) {
                sb.append(",\"displayName\":");
                PizBufCodec.appendJsonString(sb, b.displayName());
            }
            sb.append(",\"androidPackage\":");
            PizBufCodec.appendJsonString(sb, b.androidPackage());
            sb.append(",\"certSha256\":");
            PizBufCodec.appendJsonString(sb, b.certSha256());
            sb.append(",\"createdAtMs\":").append(b.createdAtMs()).append('}');
        }
        sb.append("]}");
        byte[] utf8 = sb.toString().getBytes(StandardCharsets.UTF_8);
        Path dest = storeFile(filesDir, pairId);
        Path tmp = dir.resolve(pairId.toString() + ".json.tmp");
        boolean moved = false;
        try {
            if (utf8.length > MAX_STORE_BYTES) {
                throw new IOException("WC allowlist JSON exceeds 64 KiB");
            }
            IdsResourceTransferStore.deleteFileWindowsSafe(tmp);
            DurableFileIo.createPrivateFile(tmp);
            try (OutputStream os = Files.newOutputStream(tmp)) {
                os.write(utf8);
                os.flush();
            }
            DurableFileIo.atomicMove(tmp, dest, true);
            DurableFileIo.syncDirectory(dir);
            moved = true;
        } finally {
            Arrays.fill(utf8, (byte) 0);
            if (!moved) {
                IdsResourceTransferStore.deleteFileWindowsSafe(tmp);
            }
        }
    }
}
