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
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * HAL-side durable pair-scoped mirror for Phase M3 structured NPS preferences
 * ({@code <root>/app-prefs-mirror/<pair>/mirror.bin}).
 *
 * <p>Preserves raw observed binary plists (including private {@code ActiveDSID}, sibling DSIDs,
 * Watch {@code Reason}/{@code DirectReason}, {@code SessionCapable}, {@code changeSource}, and
 * unknown Sting action keys) strictly inside private {@code 0600} HAL storage without leaking
 * raw Apple account identifiers to IPC/JSON/logs.</p>
 *
 * <p>Supports non-mutating two-phase writes ({@link #stageUpdate} -> IDS send ->
 * {@link #commitStagedUpdate}), foreign-pair directory pruning on open (under HAL UID),
 * symlink-hardened {@link #clearAll(Path)}, and explicit {@link #destroy()} wiping.</p>
 */
final class WatchAppPreferencesMirror {
    static final String DIR_NAME = "app-prefs-mirror";
    static final String FILE_NAME = "mirror.bin";
    private static final int MAGIC = 0x57415031; // "WAP1"
    private static final int FORMAT_VERSION = 1;
    private static final int MAX_ENTRIES = 11;
    private static final int MAX_STORE_BYTES = 4 * 1024 * 1024;
    private static final int WIPE_CHUNK_BYTES = 4096;

    private static final class StoredKeyEntry {
        final String domain;
        final String key;
        final byte[] rawBplist;
        final double sourceTimestamp;
        final boolean fromBackup;

        StoredKeyEntry(String domain, String key, byte[] rawBplist, double sourceTimestamp, boolean fromBackup) {
            this.domain = domain;
            this.key = key;
            this.rawBplist = rawBplist.clone();
            this.sourceTimestamp = sourceTimestamp;
            this.fromBackup = fromBackup;
        }

        StoredKeyEntry copy() {
            return new StoredKeyEntry(domain, key, rawBplist, sourceTimestamp, fromBackup);
        }

        void wipe() {
            Arrays.fill(rawBplist, (byte) 0);
        }
    }

    /** Non-mutating staged NPS update holding encoded wire payload and candidate raw bplist. */
    static final class StagedUpdate implements AutoCloseable {
        final String domain;
        final String key;
        final double nextTimestamp;
        final long wallClockMs;
        final UUID epoch;
        private final byte[] mergedBplist;
        private final byte[] npsPayload;
        private boolean committed;
        private boolean closed;

        private StagedUpdate(
                String domain,
                String key,
                byte[] mergedBplist,
                double nextTimestamp,
                long wallClockMs,
                UUID epoch,
                byte[] npsPayload) {
            this.domain = domain;
            this.key = key;
            this.mergedBplist = mergedBplist;
            this.nextTimestamp = nextTimestamp;
            this.wallClockMs = wallClockMs;
            this.epoch = epoch;
            this.npsPayload = npsPayload;
        }

        byte[] npsProtobufPayload() {
            if (closed) {
                throw new IllegalStateException("StagedUpdate already closed");
            }
            return npsPayload.clone();
        }

        byte[] mergedBplistCopy() {
            if (closed) {
                throw new IllegalStateException("StagedUpdate already closed");
            }
            return mergedBplist.clone();
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            Arrays.fill(mergedBplist, (byte) 0);
            Arrays.fill(npsPayload, (byte) 0);
        }
    }

    private final UUID pair;
    private final Path baseDir;
    private final Path pairDir;
    private final Path file;
    private final Map<String, StoredKeyEntry> entries = new LinkedHashMap<>();

    private long revision;
    private long observedAt;
    private boolean unavailable;
    private boolean destroyed;

    private WatchAppPreferencesCodec.ParsedAppStore parsedAppStore;
    private WatchAppPreferencesCodec.ParsedIconPositions parsedIconPositions;
    private List<String> parsedFavorites;
    private Integer parsedMaxFavorites;
    private WatchAppPreferencesCodec.LiveActivitiesState parsedLiveActivities;
    private WatchAppPreferencesCodec.BacklightPrivacyState parsedBacklightPrivacy;
    private WatchAppPreferencesCodec.ReturnToAppState parsedReturnToApp;
    private WatchAppPreferencesCodec.ParsedDepthAutoLaunch parsedDepthV1;
    private String parsedLegacyDepthApp;
    private Boolean parsedLegacyDepthEnabled;
    private WatchAppPreferencesCodec.StingQuickSwitchState parsedStingQuickSwitch;

    WatchAppPreferencesMirror(Path filesRoot, UUID pair) throws IOException {
        if (filesRoot == null || pair == null) {
            throw new IllegalArgumentException("Mirror root and pair are required");
        }
        if (Files.isSymbolicLink(filesRoot)) {
            throw new IOException("Mirror root must not be a symlink");
        }
        this.pair = pair;
        this.baseDir = filesRoot.resolve(DIR_NAME);
        if (Files.isSymbolicLink(baseDir)) {
            throw new IOException("App preferences mirror base must not be a symlink");
        }
        pruneForeignPairs(baseDir, pair.toString());

        this.pairDir = baseDir.resolve(pair.toString());
        if (Files.isSymbolicLink(pairDir)) {
            throw new IOException("App preferences mirror pair directory must not be a symlink");
        }
        this.file = pairDir.resolve(FILE_NAME);
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Invalid app preferences mirror file");
            }
            Path realPairDir = pairDir.toRealPath();
            Path realFile = file.toRealPath();
            if (!realPairDir.equals(realFile.getParent())) {
                throw new IOException("App preferences mirror path escaped pair directory");
            }
            long size = Files.size(file);
            if (size <= 0L || size > MAX_STORE_BYTES) {
                throw new IOException("Invalid app preferences mirror size");
            }
            byte[] bytes = null;
            try (InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                bytes = input.readNBytes(MAX_STORE_BYTES + 1);
                if (bytes.length > MAX_STORE_BYTES) {
                    throw new IOException("App preferences mirror exceeds size bound");
                }
                decodeStore(bytes);
            } finally {
                if (bytes != null) {
                    Arrays.fill(bytes, (byte) 0);
                }
            }
        }
    }

    synchronized boolean available() {
        return !unavailable && !destroyed;
    }

    synchronized boolean hasState() {
        return !destroyed && !unavailable && (revision > 0L || !entries.isEmpty());
    }

    synchronized long revision() {
        return revision;
    }

    synchronized long observedAt() {
        return observedAt;
    }

    synchronized void destroy() {
        if (destroyed) {
            return;
        }
        destroyed = true;
        unavailable = true;
        for (StoredKeyEntry entry : entries.values()) {
            entry.wipe();
        }
        entries.clear();
        clearDerivedState();
    }

    synchronized WatchAppPreferencesCodec.Snapshot snapshot(UUID epoch, boolean live) {
        if (destroyed || unavailable) {
            throw new IllegalStateException("Watch app preferences mirror is unavailable");
        }
        Objects.requireNonNull(epoch, "Missing snapshot epoch");
        WatchAppPreferencesCodec.AppStoreState appStore = parsedAppStore != null
                ? parsedAppStore.toPublicState()
                : WatchAppPreferencesCodec.AppStoreState.UNOBSERVED;
        WatchAppPreferencesCodec.IconPositionsState iconPositions = parsedIconPositions != null
                ? parsedIconPositions.toPublicState()
                : WatchAppPreferencesCodec.IconPositionsState.UNOBSERVED;
        boolean favObserved = parsedFavorites != null || parsedMaxFavorites != null;
        int maxFavs = parsedMaxFavorites != null
                ? parsedMaxFavorites
                : WatchAppPreferencesCodec.DEFAULT_MAX_FAVORITES;
        WatchAppPreferencesCodec.FavoritesState favorites = favObserved
                ? new WatchAppPreferencesCodec.FavoritesState(
                        true,
                        maxFavs,
                        parsedFavorites != null ? parsedFavorites : List.of())
                : WatchAppPreferencesCodec.FavoritesState.UNOBSERVED;
        WatchAppPreferencesCodec.LiveActivitiesState liveActivities = parsedLiveActivities != null
                ? parsedLiveActivities
                : WatchAppPreferencesCodec.LiveActivitiesState.UNOBSERVED;
        WatchAppPreferencesCodec.BacklightPrivacyState backlightPrivacy = parsedBacklightPrivacy != null
                ? parsedBacklightPrivacy
                : WatchAppPreferencesCodec.BacklightPrivacyState.UNOBSERVED;
        WatchAppPreferencesCodec.ReturnToAppState returnToApp = parsedReturnToApp != null
                ? parsedReturnToApp
                : WatchAppPreferencesCodec.ReturnToAppState.UNOBSERVED;
        WatchAppPreferencesCodec.DepthAutoLaunchState depthAutoLaunch = resolveDepthState();
        WatchAppPreferencesCodec.StingQuickSwitchState stingQuickSwitch = parsedStingQuickSwitch != null
                ? parsedStingQuickSwitch
                : WatchAppPreferencesCodec.StingQuickSwitchState.UNOBSERVED;
        return new WatchAppPreferencesCodec.Snapshot(
                WatchAppPreferencesCodec.VERSION,
                pair,
                epoch,
                revision,
                observedAt,
                live,
                appStore,
                iconPositions,
                favorites,
                liveActivities,
                backlightPrivacy,
                returnToApp,
                depthAutoLaunch,
                stingQuickSwitch);
    }

    synchronized boolean observe(
            PairedSyncCodec.UserDefaultsMessage message,
            boolean backupEnvelope,
            long wallClockMs) throws IOException {
        if (destroyed || unavailable) {
            throw new IOException("Reload paired app preferences mirror before continuing");
        }
        if (message == null || wallClockMs <= 0L) {
            throw new IllegalArgumentException("Invalid app preferences observation context");
        }
        if (!WatchAppPreferencesCodec.DOMAIN_APPSTORED.equals(message.domain)
                && !WatchAppPreferencesCodec.DOMAIN_CAROUSEL.equals(message.domain)) {
            return false;
        }
        double appleNow = wallClockMs / 1000.0 - WatchSettingsCodec.APPLE_EPOCH_UNIX_SECONDS;
        if (!Double.isFinite(appleNow) || appleNow <= 0.0) {
            throw new IllegalArgumentException("Invalid observation wall clock");
        }
        if (!backupEnvelope) {
            if (!Double.isFinite(message.timestamp) || message.timestamp < 0.0 || message.timestamp > appleNow + 5.0) {
                throw new IllegalArgumentException("Invalid NPS preference message timestamp");
            }
        }

        List<PairedSyncCodec.UserDefaultsKey> keys = message.keys();
        Map<String, StoredKeyEntry> stagedMap = copyEntriesMap(entries);
        boolean changed = false;
        try {
            for (PairedSyncCodec.UserDefaultsKey key : keys) {
                if (key == null || !WatchAppPreferencesCodec.isTrackedKey(message.domain, key.key)) {
                    continue;
                }
                String composite = compositeKey(message.domain, key.key);
                StoredKeyEntry existing = stagedMap.get(composite);
                double ts;
                if (backupEnvelope) {
                    if (existing != null && !existing.fromBackup) {
                        continue;
                    }
                    ts = 0.0;
                } else {
                    ts = key.timestamp != null ? key.timestamp : message.timestamp;
                    if (!Double.isFinite(ts) || ts < 0.0 || ts > appleNow + 5.0) {
                        continue;
                    }
                    if (existing != null && !existing.fromBackup && ts < existing.sourceTimestamp) {
                        continue;
                    }
                }
                byte[] raw = key.value();
                try {
                    if (raw == null) {
                        if (!backupEnvelope && existing != null) {
                            existing.wipe();
                            stagedMap.remove(composite);
                            changed = true;
                        }
                        continue;
                    }
                    if (raw.length == 0 || raw.length > WatchAppPreferencesCodec.MAX_NPS_VALUE_BYTES) {
                        continue;
                    }
                    try {
                        validateParsedKey(message.domain, key.key, raw);
                    } catch (IllegalArgumentException invalidKeyValue) {
                        continue;
                    }
                    if (existing != null
                            && existing.fromBackup == backupEnvelope
                            && existing.sourceTimestamp == ts
                            && Arrays.equals(existing.rawBplist, raw)) {
                        continue;
                    }
                    if (existing != null) {
                        existing.wipe();
                    }
                    stagedMap.put(composite, new StoredKeyEntry(message.domain, key.key, raw, ts, backupEnvelope));
                    changed = true;
                } finally {
                    if (raw != null) {
                        Arrays.fill(raw, (byte) 0);
                    }
                }
            }
            if (!changed) {
                wipeEntriesMap(stagedMap);
                return false;
            }
            long nextRevision = revision + 1L;
            long nextObservedAt = Math.max(observedAt, wallClockMs);
            persistAtomic(stagedMap, nextRevision, nextObservedAt);
            swapEntries(stagedMap, nextRevision, nextObservedAt);
            return true;
        } catch (IOException | RuntimeException failure) {
            wipeEntriesMap(stagedMap);
            throw failure;
        } finally {
            for (PairedSyncCodec.UserDefaultsKey key : keys) {
                key.destroy();
            }
        }
    }

    /**
     * Strictly non-mutating phase 1 of a Watch preference write: validates fail-closed
     * preconditions, merges into preserved raw bplist, and encodes the NPS protobuf.
     */
    synchronized StagedUpdate stageUpdate(
            WatchAppPreferencesCodec.UpdateDelta delta,
            UUID epoch,
            long wallClockMs) {
        if (destroyed || unavailable) {
            throw new IllegalStateException("Watch app preferences mirror is unavailable");
        }
        Objects.requireNonNull(delta, "Missing update delta");
        Objects.requireNonNull(epoch, "Missing session epoch");
        if (wallClockMs <= 0L) {
            throw new IllegalArgumentException("Invalid wall clock timestamp");
        }
        double appleNow = wallClockMs / 1000.0 - WatchSettingsCodec.APPLE_EPOCH_UNIX_SECONDS;
        if (!Double.isFinite(appleNow) || appleNow <= 0.0) {
            throw new IllegalArgumentException("Invalid Apple reference timestamp");
        }

        String domain;
        String keyName;
        byte[] mergedBplist;
        switch (delta.kind()) {
            case APP_STORE -> {
                domain = WatchAppPreferencesCodec.DOMAIN_APPSTORED;
                keyName = WatchAppPreferencesCodec.KEY_AUTO_SETTINGS_DATA;
                if (parsedAppStore == null || parsedAppStore.activeDsid() == null) {
                    throw new IllegalArgumentException("App Store update requires observed ActiveDSID");
                }
                StoredKeyEntry existing = entries.get(compositeKey(domain, keyName));
                mergedBplist = WatchAppPreferencesCodec.encodeAutoSettingsData(
                        existing != null ? existing.rawBplist : null,
                        parsedAppStore.activeDsid(),
                        delta.autoDownloadsEnabled(),
                        delta.autoUpdatesEnabled());
            }
            case ICON_POSITIONS -> {
                domain = WatchAppPreferencesCodec.DOMAIN_CAROUSEL;
                keyName = WatchAppPreferencesCodec.KEY_ICON_POSITIONS;
                StoredKeyEntry existing = entries.get(compositeKey(domain, keyName));
                mergedBplist = WatchAppPreferencesCodec.encodeIconPositionsReorder(
                        existing != null ? existing.rawBplist : null,
                        parsedIconPositions,
                        delta);
            }
            case FAVORITE_APPLICATIONS -> {
                domain = WatchAppPreferencesCodec.DOMAIN_CAROUSEL;
                keyName = WatchAppPreferencesCodec.KEY_FAVORITE_APPLICATIONS;
                int maxFavs = parsedMaxFavorites != null
                        ? parsedMaxFavorites
                        : WatchAppPreferencesCodec.DEFAULT_MAX_FAVORITES;
                mergedBplist = WatchAppPreferencesCodec.encodeFavoriteApplications(
                        delta.favoriteBundleIds(), maxFavs);
            }
            case LIVE_ACTIVITIES_GLOBAL -> {
                domain = WatchAppPreferencesCodec.DOMAIN_CAROUSEL;
                keyName = WatchAppPreferencesCodec.KEY_LIVE_ACTIVITIES;
                StoredKeyEntry existing = entries.get(compositeKey(domain, keyName));
                mergedBplist = WatchAppPreferencesCodec.encodeLiveActivitiesGlobal(
                        existing != null ? existing.rawBplist : null,
                        delta.allow(),
                        delta.autoLaunch());
            }
            case LIVE_ACTIVITIES_APP -> {
                domain = WatchAppPreferencesCodec.DOMAIN_CAROUSEL;
                keyName = WatchAppPreferencesCodec.KEY_LIVE_ACTIVITIES;
                StoredKeyEntry existing = entries.get(compositeKey(domain, keyName));
                mergedBplist = WatchAppPreferencesCodec.encodeLiveActivitiesApp(
                        existing != null ? existing.rawBplist : null,
                        delta.bundleId(),
                        delta.resetToDefault(),
                        delta.allow(),
                        delta.autoLaunchBehavior());
            }
            case BACKLIGHT_PRIVACY_GLOBAL -> {
                domain = WatchAppPreferencesCodec.DOMAIN_CAROUSEL;
                keyName = WatchAppPreferencesCodec.KEY_BACKLIGHT_PRIVACY;
                StoredKeyEntry existing = entries.get(compositeKey(domain, keyName));
                mergedBplist = WatchAppPreferencesCodec.encodeBacklightPrivacyGlobal(
                        existing != null ? existing.rawBplist : null,
                        delta.privateForApp(),
                        delta.privateForNotification(),
                        delta.privateForLiveActivities());
            }
            case BACKLIGHT_PRIVACY_APP -> {
                domain = WatchAppPreferencesCodec.DOMAIN_CAROUSEL;
                keyName = WatchAppPreferencesCodec.KEY_BACKLIGHT_PRIVACY;
                StoredKeyEntry existing = entries.get(compositeKey(domain, keyName));
                mergedBplist = WatchAppPreferencesCodec.encodeBacklightPrivacyApp(
                        existing != null ? existing.rawBplist : null,
                        delta.bundleId(),
                        delta.resetToDefault(),
                        delta.privateForApp(),
                        delta.privateForNotification(),
                        delta.privateForLiveActivities());
            }
            case RETURN_TO_APP -> {
                domain = WatchAppPreferencesCodec.DOMAIN_CAROUSEL;
                keyName = WatchAppPreferencesCodec.KEY_RETURN_TO_APP;
                StoredKeyEntry existing = entries.get(compositeKey(domain, keyName));
                mergedBplist = WatchAppPreferencesCodec.encodeReturnToApp(
                        existing != null ? existing.rawBplist : null,
                        parsedReturnToApp,
                        delta.bundleId(),
                        delta.resetToDefault(),
                        delta.hasCustomTimeout(),
                        delta.customTimeoutSeconds(),
                        delta.alwaysReturnInSession());
            }
            case DEPTH_AUTO_LAUNCH -> {
                domain = WatchAppPreferencesCodec.DOMAIN_CAROUSEL;
                keyName = WatchAppPreferencesCodec.KEY_AUTO_LAUNCH_DEPTH;
                StoredKeyEntry existing = entries.get(compositeKey(domain, keyName));
                mergedBplist = WatchAppPreferencesCodec.encodeAutoLaunchDepth(
                        existing != null ? existing.rawBplist : null,
                        parsedDepthV1,
                        delta.depthBehavior(),
                        delta.bundleId(),
                        delta.depthThreshold());
            }
            case STING_QUICK_SWITCH -> {
                domain = WatchAppPreferencesCodec.DOMAIN_CAROUSEL;
                keyName = WatchAppPreferencesCodec.KEY_STING_QUICK_SWITCH;
                StoredKeyEntry existing = entries.get(compositeKey(domain, keyName));
                mergedBplist = WatchAppPreferencesCodec.encodeStingQuickSwitch(
                        existing != null ? existing.rawBplist : null,
                        delta.stingEnabled(),
                        delta.stingActionAvailability());
            }
            default -> throw new IllegalArgumentException("Unsupported delta kind");
        }

        try {
            // Verify lossless round-trip parse before handing bytes to IDS.
            validateParsedKey(domain, keyName, mergedBplist);
            StoredKeyEntry existing = entries.get(compositeKey(domain, keyName));
            double prevTs = existing != null && !existing.fromBackup ? existing.sourceTimestamp : 0.0;
            double nextTs = Math.max(appleNow, Math.nextUp(prevTs));
            if (!Double.isFinite(nextTs) || nextTs > appleNow + 5.0) {
                throw new IllegalArgumentException("Preference clock cannot advance safely");
            }
            PairedSyncCodec.UserDefaultsKey npsKey = new PairedSyncCodec.UserDefaultsKey(
                    keyName, mergedBplist, Boolean.TRUE, nextTs);
            PairedSyncCodec.UserDefaultsMessage npsMessage = new PairedSyncCodec.UserDefaultsMessage(
                    nextTs, domain, List.of(npsKey), false);
            byte[] npsPayload;
            try {
                npsPayload = PairedSyncCodec.encode(npsMessage);
            } finally {
                npsMessage.destroy();
                npsKey.destroy();
            }
            return new StagedUpdate(domain, keyName, mergedBplist, nextTs, wallClockMs, epoch, npsPayload);
        } catch (RuntimeException failure) {
            Arrays.fill(mergedBplist, (byte) 0);
            throw failure;
        }
    }

    /**
     * Phase 2: commits a staged update to memory and durable {@code mirror.bin}.
     * Must be invoked ONLY after the IDS send and operational tracker registration succeed.
     */
    synchronized WatchAppPreferencesCodec.Snapshot commitStagedUpdate(StagedUpdate staged) throws IOException {
        if (destroyed || unavailable) {
            throw new IOException("Watch app preferences mirror is unavailable");
        }
        if (staged == null || staged.closed || staged.committed) {
            throw new IllegalArgumentException("Invalid or already-committed staged update");
        }
        byte[] rawCopy = staged.mergedBplistCopy();
        Map<String, StoredKeyEntry> stagedMap = copyEntriesMap(entries);
        try {
            String composite = compositeKey(staged.domain, staged.key);
            StoredKeyEntry old = stagedMap.get(composite);
            if (old != null) {
                old.wipe();
            }
            stagedMap.put(composite, new StoredKeyEntry(
                    staged.domain, staged.key, rawCopy, staged.nextTimestamp, false));
            long nextRevision = revision + 1L;
            long nextObservedAt = Math.max(observedAt, staged.wallClockMs);
            persistAtomic(stagedMap, nextRevision, nextObservedAt);
            swapEntries(stagedMap, nextRevision, nextObservedAt);
            staged.committed = true;
            return snapshot(staged.epoch, true);
        } catch (IOException | RuntimeException failure) {
            wipeEntriesMap(stagedMap);
            throw failure;
        } finally {
            Arrays.fill(rawCopy, (byte) 0);
        }
    }

    /**
     * Null-safe, symlink-safe cleanup of {@code <filesRoot>/app-prefs-mirror/},
     * zero-overwriting {@code mirror.bin} files before deletion and swallowing
     * {@link IOException}/{@link SecurityException} so non-root unpair never crashes.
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

    private void persistAtomic(Map<String, StoredKeyEntry> state, long nextRevision, long nextObservedAt)
            throws IOException {
        ensurePrivateDirectory(baseDir);
        ensurePrivateDirectory(pairDir);
        if (Files.isSymbolicLink(file)) {
            unavailable = true;
            throw new IOException("Mirror target must not be a symlink");
        }
        byte[] encoded = encodeStore(state, nextRevision, nextObservedAt);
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
            throw new IOException("Mirror directory must not be a symlink");
        }
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            DurableFileIo.createPrivateDirectory(dir);
        } else if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Mirror path is not a directory");
        }
    }

    private byte[] encodeStore(Map<String, StoredKeyEntry> state, long nextRevision, long nextObservedAt)
            throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC);
            out.writeInt(FORMAT_VERSION);
            out.writeLong(pair.getMostSignificantBits());
            out.writeLong(pair.getLeastSignificantBits());
            out.writeLong(nextRevision);
            out.writeLong(nextObservedAt);
            out.writeInt(state.size());
            for (StoredKeyEntry entry : state.values()) {
                out.writeUTF(entry.domain);
                out.writeUTF(entry.key);
                out.writeDouble(entry.sourceTimestamp);
                out.writeBoolean(entry.fromBackup);
                out.writeInt(entry.rawBplist.length);
                out.write(entry.rawBplist);
            }
        }
        byte[] body = bytes.toByteArray();
        byte[] digest = sha256(body);
        try {
            bytes.write(digest);
            byte[] full = bytes.toByteArray();
            if (full.length > MAX_STORE_BYTES) {
                Arrays.fill(full, (byte) 0);
                throw new IOException("Encoded app preferences mirror exceeds size bound");
            }
            return full;
        } finally {
            Arrays.fill(body, (byte) 0);
            Arrays.fill(digest, (byte) 0);
        }
    }

    private void decodeStore(byte[] bytes) throws IOException {
        if (bytes.length < 76 || bytes.length > MAX_STORE_BYTES) {
            throw new IOException("Invalid app preferences mirror size");
        }
        byte[] body = Arrays.copyOf(bytes, bytes.length - 32);
        byte[] checksum = Arrays.copyOfRange(bytes, bytes.length - 32, bytes.length);
        byte[] digest = sha256(body);
        Map<String, StoredKeyEntry> loaded = new LinkedHashMap<>();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(body))) {
            if (!MessageDigest.isEqual(checksum, digest)) {
                throw new IOException("App preferences mirror checksum mismatch");
            }
            int magic = in.readInt();
            int version = in.readInt();
            UUID storedPair = new UUID(in.readLong(), in.readLong());
            if (magic != MAGIC || version != FORMAT_VERSION || !pair.equals(storedPair)) {
                throw new IOException("App preferences mirror header/pair mismatch");
            }
            long storedRevision = in.readLong();
            long storedObservedAt = in.readLong();
            int count = in.readInt();
            if (storedRevision < 0L || storedRevision > WatchAppPreferencesCodec.MAX_SAFE_JSON_INT
                    || storedObservedAt < 0L || storedObservedAt > WatchAppPreferencesCodec.MAX_EPOCH_MS
                    || count < 0 || count > MAX_ENTRIES) {
                throw new IOException("App preferences mirror metadata out of range");
            }
            for (int i = 0; i < count; i++) {
                String domain = in.readUTF();
                String key = in.readUTF();
                double ts = in.readDouble();
                boolean fromBackup = in.readBoolean();
                int len = in.readInt();
                if (!WatchAppPreferencesCodec.isTrackedKey(domain, key)
                        || !Double.isFinite(ts) || ts < 0.0
                        || len <= 0 || len > WatchAppPreferencesCodec.MAX_NPS_VALUE_BYTES) {
                    throw new IOException("Invalid app preferences mirror entry header");
                }
                String composite = compositeKey(domain, key);
                if (loaded.containsKey(composite)) {
                    throw new IOException("Duplicate app preferences mirror entry");
                }
                byte[] raw = in.readNBytes(len);
                if (raw.length != len) {
                    Arrays.fill(raw, (byte) 0);
                    throw new IOException("Truncated app preferences mirror entry");
                }
                try {
                    validateParsedKey(domain, key, raw);
                    loaded.put(composite, new StoredKeyEntry(domain, key, raw, ts, fromBackup));
                } finally {
                    Arrays.fill(raw, (byte) 0);
                }
            }
            if (in.available() != 0) {
                throw new IOException("Trailing bytes in app preferences mirror");
            }
            swapEntries(loaded, storedRevision, storedObservedAt);
        } catch (IllegalArgumentException malformed) {
            wipeEntriesMap(loaded);
            throw new IOException("Corrupted app preferences mirror payload", malformed);
        } catch (IOException failure) {
            wipeEntriesMap(loaded);
            throw failure;
        } finally {
            Arrays.fill(body, (byte) 0);
            Arrays.fill(checksum, (byte) 0);
            Arrays.fill(digest, (byte) 0);
        }
    }

    private void swapEntries(Map<String, StoredKeyEntry> next, long nextRevision, long nextObservedAt) {
        for (StoredKeyEntry old : entries.values()) {
            old.wipe();
        }
        entries.clear();
        entries.putAll(next);
        revision = nextRevision;
        observedAt = nextObservedAt;
        rebuildDerivedState();
    }

    private void clearDerivedState() {
        parsedAppStore = null;
        parsedIconPositions = null;
        parsedFavorites = null;
        parsedMaxFavorites = null;
        parsedLiveActivities = null;
        parsedBacklightPrivacy = null;
        parsedReturnToApp = null;
        parsedDepthV1 = null;
        parsedLegacyDepthApp = null;
        parsedLegacyDepthEnabled = null;
        parsedStingQuickSwitch = null;
    }

    private void rebuildDerivedState() {
        clearDerivedState();
        for (StoredKeyEntry entry : entries.values()) {
            applyDerivedEntry(entry.domain, entry.key, entry.rawBplist);
        }
    }

    private void applyDerivedEntry(String domain, String key, byte[] raw) {
        if (WatchAppPreferencesCodec.DOMAIN_APPSTORED.equals(domain)
                && WatchAppPreferencesCodec.KEY_AUTO_SETTINGS_DATA.equals(key)) {
            parsedAppStore = WatchAppPreferencesCodec.decodeAutoSettingsData(raw);
            return;
        }
        if (!WatchAppPreferencesCodec.DOMAIN_CAROUSEL.equals(domain)) {
            return;
        }
        switch (key) {
            case WatchAppPreferencesCodec.KEY_ICON_POSITIONS ->
                    parsedIconPositions = WatchAppPreferencesCodec.decodeIconPositions(raw);
            case WatchAppPreferencesCodec.KEY_FAVORITE_APPLICATIONS ->
                    parsedFavorites = WatchAppPreferencesCodec.decodeFavoriteApplications(raw);
            case WatchAppPreferencesCodec.KEY_MAX_FAVORITE_APPLICATIONS ->
                    parsedMaxFavorites = WatchAppPreferencesCodec.decodeMaximumFavoriteApplications(raw);
            case WatchAppPreferencesCodec.KEY_LIVE_ACTIVITIES ->
                    parsedLiveActivities = WatchAppPreferencesCodec.decodeLiveActivities(raw);
            case WatchAppPreferencesCodec.KEY_BACKLIGHT_PRIVACY ->
                    parsedBacklightPrivacy = WatchAppPreferencesCodec.decodeBacklightPrivacy(raw);
            case WatchAppPreferencesCodec.KEY_RETURN_TO_APP ->
                    parsedReturnToApp = WatchAppPreferencesCodec.decodeReturnToApp(raw);
            case WatchAppPreferencesCodec.KEY_AUTO_LAUNCH_DEPTH ->
                    parsedDepthV1 = WatchAppPreferencesCodec.decodeAutoLaunchDepthSettings(raw);
            case WatchAppPreferencesCodec.KEY_AUTO_LAUNCH_DEPTH_APP ->
                    parsedLegacyDepthApp = WatchAppPreferencesCodec.decodeLegacyAutoLaunchDepthApp(raw);
            case WatchAppPreferencesCodec.KEY_AUTO_LAUNCH_DEPTH_ENABLED ->
                    parsedLegacyDepthEnabled = WatchAppPreferencesCodec.decodeLegacyAutoLaunchDepthEnabled(raw);
            case WatchAppPreferencesCodec.KEY_STING_QUICK_SWITCH ->
                    parsedStingQuickSwitch = WatchAppPreferencesCodec.decodeStingQuickSwitch(raw);
            default -> {
            }
        }
    }

    private WatchAppPreferencesCodec.DepthAutoLaunchState resolveDepthState() {
        if (parsedDepthV1 != null) {
            return parsedDepthV1.toPublicState();
        }
        if (parsedLegacyDepthEnabled != null || parsedLegacyDepthApp != null) {
            int behavior = Boolean.TRUE.equals(parsedLegacyDepthEnabled) ? 1 : 0;
            return new WatchAppPreferencesCodec.DepthAutoLaunchState(true, behavior, parsedLegacyDepthApp, 0);
        }
        return WatchAppPreferencesCodec.DepthAutoLaunchState.UNOBSERVED;
    }

    private static void validateParsedKey(String domain, String key, byte[] raw) {
        if (WatchAppPreferencesCodec.DOMAIN_APPSTORED.equals(domain)
                && WatchAppPreferencesCodec.KEY_AUTO_SETTINGS_DATA.equals(key)) {
            WatchAppPreferencesCodec.decodeAutoSettingsData(raw);
            return;
        }
        if (!WatchAppPreferencesCodec.DOMAIN_CAROUSEL.equals(domain)) {
            throw new IllegalArgumentException("Untracked preference domain");
        }
        switch (key) {
            case WatchAppPreferencesCodec.KEY_ICON_POSITIONS ->
                    WatchAppPreferencesCodec.decodeIconPositions(raw);
            case WatchAppPreferencesCodec.KEY_FAVORITE_APPLICATIONS ->
                    WatchAppPreferencesCodec.decodeFavoriteApplications(raw);
            case WatchAppPreferencesCodec.KEY_MAX_FAVORITE_APPLICATIONS ->
                    WatchAppPreferencesCodec.decodeMaximumFavoriteApplications(raw);
            case WatchAppPreferencesCodec.KEY_LIVE_ACTIVITIES ->
                    WatchAppPreferencesCodec.decodeLiveActivities(raw);
            case WatchAppPreferencesCodec.KEY_BACKLIGHT_PRIVACY ->
                    WatchAppPreferencesCodec.decodeBacklightPrivacy(raw);
            case WatchAppPreferencesCodec.KEY_RETURN_TO_APP ->
                    WatchAppPreferencesCodec.decodeReturnToApp(raw);
            case WatchAppPreferencesCodec.KEY_AUTO_LAUNCH_DEPTH ->
                    WatchAppPreferencesCodec.decodeAutoLaunchDepthSettings(raw);
            case WatchAppPreferencesCodec.KEY_AUTO_LAUNCH_DEPTH_APP ->
                    WatchAppPreferencesCodec.decodeLegacyAutoLaunchDepthApp(raw);
            case WatchAppPreferencesCodec.KEY_AUTO_LAUNCH_DEPTH_ENABLED ->
                    WatchAppPreferencesCodec.decodeLegacyAutoLaunchDepthEnabled(raw);
            case WatchAppPreferencesCodec.KEY_STING_QUICK_SWITCH ->
                    WatchAppPreferencesCodec.decodeStingQuickSwitch(raw);
            default -> throw new IllegalArgumentException("Untracked Carousel preference key");
        }
    }

    private static Map<String, StoredKeyEntry> copyEntriesMap(Map<String, StoredKeyEntry> source) {
        Map<String, StoredKeyEntry> copy = new LinkedHashMap<>(source.size() * 2 + 2);
        for (Map.Entry<String, StoredKeyEntry> entry : source.entrySet()) {
            copy.put(entry.getKey(), entry.getValue().copy());
        }
        return copy;
    }

    private static void wipeEntriesMap(Map<String, StoredKeyEntry> map) {
        for (StoredKeyEntry entry : map.values()) {
            entry.wipe();
        }
        map.clear();
    }

    private static String compositeKey(String domain, String key) {
        return domain + '\0' + key;
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
