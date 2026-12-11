package dev.applewatchandroid.bridge;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Bounded, integrity-checked, owner-private local cache for Desktop Health observations
 * ({@code health/sample-cache.bin}) plus hardened atomic file writer for
 * {@code health/health-latest.json}.
 *
 * <p>Retains up to 90 days / 12,000 records / 2 MiB including official ActivityCache
 * snapshots, 512 Hz ECG waveforms, and GPS workout routes.</p>
 *
 * <p>Security and cross-platform guarantees:</p>
 * <ul>
 *   <li>Refuses symlinks for parent directory and target files ({@code NOFOLLOW_LINKS}).</li>
 *   <li>Creates temp files with mode {@code 0600} at open time on POSIX (zero TOCTOU window)
 *       and owner-only ACLs on Windows when supported.</li>
 *   <li>Calls {@code FileChannel.force(true)} before atomic replace, with bounded Windows
 *       rename retry/fallback.</li>
 *   <li>Strictly pair-scoped ({@code pairId}) and SHA-256 verified on load; corrupted or
 *       cross-pair caches are ignored cleanly.</li>
 * </ul>
 */
final class HealthDesktopSampleCache {
    private static final int MAGIC = 0x41574843; // "AWHC"
    private static final int FORMAT_VERSION = 2;
    private static final int MIN_SUPPORTED_FORMAT_VERSION = 1;
    static final int MAX_FILE_BYTES = 2 * 1024 * 1024;
    static final int MAX_RECORDS = 12_000;
    private static final int MAX_WORKOUTS = 100;
    private static final int MAX_ACTIVITY_CACHES = 120;
    private static final int MAX_ECG_SAMPLES = 20;
    private static final int MAX_ROUTES = 50;
    private static final int MAX_TOMBSTONES = 2048;
    private static final double RETENTION_DAYS_SECONDS = 90.0 * 86_400.0;
    private static final SecureRandom RNG = new SecureRandom();

    record TombstoneEntry(UUID uuid, Long dataType) {
        @Override public String toString() { return "Health tombstone (values withheld)"; }
    }

    record State(
            String pairId,
            String product,
            String build,
            String restorePhase,
            String changesPhase,
            long savedAtMs,
            Integer batteryPercentage,
            Boolean batteryCharging,
            long batteryUpdatedAtMs,
            int inboundFrames,
            int decodedObjects,
            int quantitySamples,
            int categorySamples,
            int workoutSamples,
            int activityCacheSamples,
            int ecgSamplesCount,
            int routeSamplesCount,
            int deletedSamples,
            int unknownFields,
            List<HealthSampleDeduplicator.QuantityObservation> quantities,
            List<HealthSampleDeduplicator.CategoryObservation> categories,
            List<HealthSampleDeduplicator.WorkoutObservation> workouts,
            List<HealthSampleDeduplicator.ActivityCacheObservation> activityCaches,
            List<HealthSampleDeduplicator.EcgObservation> ecgSamples,
            List<HealthSampleDeduplicator.RouteObservation> routes,
            List<TombstoneEntry> tombstones
    ) {
        @Override public String toString() { return "Health desktop cache state (values withheld)"; }
    }

    private HealthDesktopSampleCache() { }

    static void save(Path file, State state, Instant now) throws IOException {
        if (file == null || state == null || state.pairId() == null || state.pairId().isBlank()) {
            return;
        }
        double nowRefSec = (now == null ? Instant.now() : now).getEpochSecond()
                - NativeHealthSleepCatalog.APPLE_REFERENCE_EPOCH_SECONDS;
        double cutoffRefSec = nowRefSec - RETENTION_DAYS_SECONDS;

        List<HealthSampleDeduplicator.QuantityObservation> prunedQty =
                pruneQuantities(state.quantities(), cutoffRefSec, 8000);
        List<HealthSampleDeduplicator.CategoryObservation> prunedCat =
                pruneCategories(state.categories(), cutoffRefSec, 3200);
        List<HealthSampleDeduplicator.WorkoutObservation> prunedWorkouts =
                pruneWorkouts(state.workouts(), MAX_WORKOUTS);
        List<HealthSampleDeduplicator.ActivityCacheObservation> prunedCaches =
                pruneActivityCaches(state.activityCaches(), cutoffRefSec, MAX_ACTIVITY_CACHES);
        List<HealthSampleDeduplicator.EcgObservation> prunedEcg =
                pruneEcg(state.ecgSamples(), MAX_ECG_SAMPLES);
        List<HealthSampleDeduplicator.RouteObservation> prunedRoutes =
                pruneRoutes(state.routes(), MAX_ROUTES);
        List<TombstoneEntry> prunedTombstones =
                pruneTombstones(state.tombstones(), MAX_TOMBSTONES);

        byte[] payload = encode(state, prunedQty, prunedCat, prunedWorkouts,
                prunedCaches, prunedEcg, prunedRoutes, prunedTombstones);
        while (payload.length > MAX_FILE_BYTES) {
            if (prunedQty.size() > 64) {
                prunedQty = prunedQty.subList(0, prunedQty.size() / 2);
            } else if (prunedCat.size() > 64) {
                prunedCat = prunedCat.subList(0, prunedCat.size() / 2);
            } else if (prunedRoutes.size() > 5) {
                prunedRoutes = prunedRoutes.subList(0, prunedRoutes.size() / 2);
            } else if (prunedEcg.size() > 3) {
                prunedEcg = prunedEcg.subList(0, prunedEcg.size() / 2);
            } else if (prunedTombstones.size() > 64) {
                prunedTombstones = prunedTombstones.subList(0, prunedTombstones.size() / 2);
            } else {
                break;
            }
            payload = encode(state, prunedQty, prunedCat, prunedWorkouts,
                    prunedCaches, prunedEcg, prunedRoutes, prunedTombstones);
        }
        if (payload.length > MAX_FILE_BYTES) {
            return;
        }
        writePrivateAtomic(file, payload);
    }

    static State load(Path file, String expectedPairId) {
        if (file == null || expectedPairId == null || expectedPairId.isBlank()) {
            return null;
        }
        try {
            if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            long size = Files.size(file);
            if (size < 40L || size > MAX_FILE_BYTES) {
                return null;
            }
            byte[] raw = Files.readAllBytes(file);
            if (raw.length < 40 || raw.length > MAX_FILE_BYTES) {
                return null;
            }
            int bodyLen = raw.length - 32;
            byte[] expectedHash = sha256(raw, 0, bodyLen);
            byte[] storedHash = Arrays.copyOfRange(raw, bodyLen, raw.length);
            if (!MessageDigest.isEqual(expectedHash, storedHash)) {
                return null;
            }
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw, 0, bodyLen))) {
                if (in.readInt() != MAGIC) return null;
                int formatVersion = in.readInt();
                if (formatVersion < MIN_SUPPORTED_FORMAT_VERSION || formatVersion > FORMAT_VERSION) return null;

                String pairId = readNullableUtf(in, 128);
                if (!expectedPairId.equals(pairId)) {
                    return null;
                }
                String product = readNullableUtf(in, 64);
                String build = readNullableUtf(in, 64);
                String restorePhase = readNullableUtf(in, 64);
                String changesPhase = readNullableUtf(in, 64);
                long savedAtMs = in.readLong();
                Integer batteryPct = in.readBoolean() ? in.readInt() : null;
                Boolean batteryCharging = in.readBoolean() ? in.readBoolean() : null;
                long batteryUpdatedAtMs = in.readLong();
                int inboundFrames = Math.max(0, in.readInt());
                int decodedObjects = Math.max(0, in.readInt());
                int quantitySamples = Math.max(0, in.readInt());
                int categorySamples = Math.max(0, in.readInt());
                int workoutSamples = Math.max(0, in.readInt());
                int deletedSamples = Math.max(0, in.readInt());
                int unknownFields = Math.max(0, in.readInt());

                int qtyCount = in.readInt();
                if (qtyCount < 0 || qtyCount > MAX_RECORDS) return null;
                List<HealthSampleDeduplicator.QuantityObservation> quantities = new ArrayList<>(qtyCount);
                for (int i = 0; i < qtyCount; i++) {
                    UUID uuid = new UUID(in.readLong(), in.readLong());
                    long dataType = in.readLong();
                    double startRef = in.readDouble();
                    double endRef = in.readDouble();
                    Double canonical = readNullableDouble(in);
                    Double original = readNullableDouble(in);
                    String unit = readNullableUtf(in, 64);
                    quantities.add(new HealthSampleDeduplicator.QuantityObservation(
                            uuid, dataType, startRef, endRef, canonical, original, unit, i));
                }

                int catCount = in.readInt();
                if (catCount < 0 || catCount > MAX_RECORDS) return null;
                List<HealthSampleDeduplicator.CategoryObservation> categories = new ArrayList<>(catCount);
                for (int i = 0; i < catCount; i++) {
                    UUID uuid = new UUID(in.readLong(), in.readLong());
                    long dataType = in.readLong();
                    double startRef = in.readDouble();
                    double endRef = in.readDouble();
                    Long catVal = readNullableLong(in);
                    categories.add(new HealthSampleDeduplicator.CategoryObservation(
                            uuid, dataType, startRef, endRef, catVal, i));
                }

                int workoutCount = in.readInt();
                if (workoutCount < 0 || workoutCount > MAX_WORKOUTS) return null;
                List<HealthSampleDeduplicator.WorkoutObservation> workouts = new ArrayList<>(workoutCount);
                for (int i = 0; i < workoutCount; i++) {
                    UUID uuid = new UUID(in.readLong(), in.readLong());
                    long dataType = in.readLong();
                    double startRef = in.readDouble();
                    double endRef = in.readDouble();
                    Long actType = readNullableLong(in);
                    String label = readNullableUtf(in, 128);
                    Double dur = readNullableDouble(in);
                    Double energy = readNullableDouble(in);
                    Double dist = readNullableDouble(in);
                    Double basal = readNullableDouble(in);
                    Double swimStrokes = formatVersion >= 2 ? readNullableDouble(in) : null;
                    Double flights = formatVersion >= 2 ? readNullableDouble(in) : null;
                    workouts.add(new HealthSampleDeduplicator.WorkoutObservation(
                            uuid, dataType, startRef, endRef, actType, label, dur, energy, dist, basal,
                            swimStrokes, flights, i));
                }

                int tombCount = in.readInt();
                if (tombCount < 0 || tombCount > MAX_TOMBSTONES) return null;
                List<TombstoneEntry> tombstones = new ArrayList<>(tombCount);
                for (int i = 0; i < tombCount; i++) {
                    UUID uuid = new UUID(in.readLong(), in.readLong());
                    Long dataType = readNullableLong(in);
                    tombstones.add(new TombstoneEntry(uuid, dataType));
                }

                int activityCacheSamples = Math.max(0, in.readInt());
                int ecgSamplesCount = Math.max(0, in.readInt());
                int routeSamplesCount = Math.max(0, in.readInt());

                int cacheCount = in.readInt();
                if (cacheCount < 0 || cacheCount > MAX_ACTIVITY_CACHES) return null;
                List<HealthSampleDeduplicator.ActivityCacheObservation> activityCaches = new ArrayList<>(cacheCount);
                for (int i = 0; i < cacheCount; i++) {
                    UUID uuid = new UUID(in.readLong(), in.readLong());
                    long dataType = in.readLong();
                    double startRef = in.readDouble();
                    double endRef = in.readDouble();
                    String dateIso = readNullableUtf(in, 32);
                    Double energy = readNullableDouble(in);
                    Double energyGoal = readNullableDouble(in);
                    Double brisk = readNullableDouble(in);
                    Double briskGoal = readNullableDouble(in);
                    Double activeHr = readNullableDouble(in);
                    Double activeHrGoal = readNullableDouble(in);
                    Double moveMin = readNullableDouble(in);
                    Double moveMinGoal = readNullableDouble(in);
                    Long steps = readNullableLong(in);
                    Double distM = readNullableDouble(in);
                    Long flights = readNullableLong(in);
                    boolean paused = in.readBoolean();
                    activityCaches.add(new HealthSampleDeduplicator.ActivityCacheObservation(
                            uuid, dataType, startRef, endRef, dateIso,
                            energy, energyGoal, brisk, briskGoal, activeHr, activeHrGoal,
                            moveMin, moveMinGoal, steps, distM, flights, paused, i));
                }

                int ecgCount = in.readInt();
                if (ecgCount < 0 || ecgCount > MAX_ECG_SAMPLES) return null;
                List<HealthSampleDeduplicator.EcgObservation> ecgSamples = new ArrayList<>(ecgCount);
                for (int i = 0; i < ecgCount; i++) {
                    UUID uuid = new UUID(in.readLong(), in.readLong());
                    long dataType = in.readLong();
                    double startRef = in.readDouble();
                    double endRef = in.readDouble();
                    int clsCode = in.readInt();
                    String clsLabel = readNullableUtf(in, 64);
                    Double avgHr = readNullableDouble(in);
                    int symptoms = in.readInt();
                    double freqHz = in.readDouble();
                    int totalVolt = in.readInt();
                    int waveLen = in.readInt();
                    if (waveLen < 0 || waveLen > NativeHealthEcgCodec.MAX_PREVIEW_POINTS) return null;
                    float[] wave = new float[waveLen];
                    for (int j = 0; j < waveLen; j++) {
                        wave[j] = in.readFloat();
                    }
                    ecgSamples.add(new HealthSampleDeduplicator.EcgObservation(
                            uuid, dataType, startRef, endRef, clsCode, clsLabel,
                            avgHr, symptoms, freqHz, totalVolt, wave, i));
                }

                int routeCount = in.readInt();
                if (routeCount < 0 || routeCount > MAX_ROUTES) return null;
                List<HealthSampleDeduplicator.RouteObservation> routes = new ArrayList<>(routeCount);
                for (int i = 0; i < routeCount; i++) {
                    UUID uuid = new UUID(in.readLong(), in.readLong());
                    long dataType = in.readLong();
                    double startRef = in.readDouble();
                    double endRef = in.readDouble();
                    int totalPts = in.readInt();
                    Double elevGain = readNullableDouble(in);
                    Double minAlt = readNullableDouble(in);
                    Double maxAlt = readNullableDouble(in);
                    int ptCount = in.readInt();
                    if (ptCount < 0 || ptCount > NativeHealthLocationSeriesCodec.MAX_ROUTE_POINTS) return null;
                    List<NativeHealthLocationSeriesCodec.RoutePoint> pts = new ArrayList<>(ptCount);
                    for (int j = 0; j < ptCount; j++) {
                        long tsMs = in.readLong();
                        double lat = in.readDouble();
                        double lon = in.readDouble();
                        Double alt = readNullableDouble(in);
                        pts.add(new NativeHealthLocationSeriesCodec.RoutePoint(tsMs, lat, lon, alt));
                    }
                    routes.add(new HealthSampleDeduplicator.RouteObservation(
                            uuid, dataType, startRef, endRef, totalPts, elevGain, minAlt, maxAlt, pts, i));
                }

                return new State(
                        pairId, product, build, restorePhase, changesPhase, savedAtMs,
                        batteryPct, batteryCharging, batteryUpdatedAtMs,
                        inboundFrames, decodedObjects, quantitySamples, categorySamples,
                        workoutSamples, activityCacheSamples, ecgSamplesCount, routeSamplesCount,
                        deletedSamples, unknownFields,
                        quantities, categories, workouts, activityCaches, ecgSamples, routes, tombstones
                );
            }
        } catch (Exception ignored) {
            return null;
        }
    }

    static void ensurePrivateDirectory(Path dir) throws IOException {
        if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Health directory path is not a real directory");
            }
        } else {
            Files.createDirectories(dir);
        }
        if (Files.getFileStore(dir).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"));
        } else {
            applyOwnerOnlyWindowsAcl(dir);
        }
    }

    static void writePrivateAtomic(Path destination, byte[] payload) throws IOException {
        Path parent = destination.toAbsolutePath().getParent();
        if (parent == null) {
            throw new IOException("Missing parent directory");
        }
        ensurePrivateDirectory(parent);
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(destination, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Refusing to overwrite non-regular Health file");
        }

        boolean posix = Files.getFileStore(parent).supportsFileAttributeView("posix");
        String tmpName = "." + destination.getFileName() + ".tmp-" + Long.toUnsignedString(RNG.nextLong(), 16);
        Path tmp = parent.resolve(tmpName);

        Set<StandardOpenOption> options = EnumSet.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        FileChannel channel = null;
        boolean moved = false;
        try {
            if (posix) {
                FileAttribute<Set<PosixFilePermission>> attrs =
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));
                channel = FileChannel.open(tmp, options, attrs);
            } else {
                channel = FileChannel.open(tmp, options);
            }
            ByteBuffer buf = ByteBuffer.wrap(payload);
            while (buf.hasRemaining()) {
                channel.write(buf);
            }
            channel.force(true);
            channel.close();
            channel = null;

            if (!posix) {
                applyOwnerOnlyWindowsAcl(tmp);
            }
            moveWithWindowsRetry(tmp, destination);
            moved = true;
        } finally {
            if (channel != null) {
                try { channel.close(); } catch (IOException ignored) { }
            }
            if (!moved) {
                try { Files.deleteIfExists(tmp); } catch (IOException ignored) { }
            }
        }
    }

    private static void moveWithWindowsRetry(Path tmp, Path destination) throws IOException {
        IOException lastError = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                Files.move(tmp, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (AtomicMoveNotSupportedException fallback) {
                Files.move(tmp, destination, StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (IOException e) {
                lastError = e;
                try {
                    Files.move(tmp, destination, StandardCopyOption.REPLACE_EXISTING);
                    return;
                } catch (IOException retryErr) {
                    lastError = retryErr;
                }
                try {
                    Thread.sleep(25L * (attempt + 1));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw lastError;
                }
            }
        }
        if (lastError != null) throw lastError;
    }

    private static void applyOwnerOnlyWindowsAcl(Path path) {
        try {
            AclFileAttributeView view = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (view == null) return;
            UserPrincipal owner = view.getOwner();
            if (owner == null) return;
            AclEntry allowOwner = AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(owner)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                    .build();
            view.setAcl(List.of(allowOwner));
        } catch (Exception ignored) {
            // Best-effort ACL restriction on non-POSIX filesystems.
        }
    }

    private static byte[] encode(
            State state,
            List<HealthSampleDeduplicator.QuantityObservation> quantities,
            List<HealthSampleDeduplicator.CategoryObservation> categories,
            List<HealthSampleDeduplicator.WorkoutObservation> workouts,
            List<HealthSampleDeduplicator.ActivityCacheObservation> activityCaches,
            List<HealthSampleDeduplicator.EcgObservation> ecgSamples,
            List<HealthSampleDeduplicator.RouteObservation> routes,
            List<TombstoneEntry> tombstones) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(16_384);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(MAGIC);
            out.writeInt(FORMAT_VERSION);
            writeNullableUtf(out, state.pairId());
            writeNullableUtf(out, state.product());
            writeNullableUtf(out, state.build());
            writeNullableUtf(out, state.restorePhase());
            writeNullableUtf(out, state.changesPhase());
            out.writeLong(state.savedAtMs());
            out.writeBoolean(state.batteryPercentage() != null);
            if (state.batteryPercentage() != null) out.writeInt(state.batteryPercentage());
            out.writeBoolean(state.batteryCharging() != null);
            if (state.batteryCharging() != null) out.writeBoolean(state.batteryCharging());
            out.writeLong(state.batteryUpdatedAtMs());
            out.writeInt(state.inboundFrames());
            out.writeInt(state.decodedObjects());
            out.writeInt(state.quantitySamples());
            out.writeInt(state.categorySamples());
            out.writeInt(state.workoutSamples());
            out.writeInt(state.deletedSamples());
            out.writeInt(state.unknownFields());

            out.writeInt(quantities.size());
            for (HealthSampleDeduplicator.QuantityObservation q : quantities) {
                out.writeLong(q.uuid().getMostSignificantBits());
                out.writeLong(q.uuid().getLeastSignificantBits());
                out.writeLong(q.dataType());
                out.writeDouble(q.startReferenceSeconds());
                out.writeDouble(q.endReferenceSeconds());
                writeNullableDouble(out, q.canonicalValue());
                writeNullableDouble(out, q.originalValue());
                writeNullableUtf(out, q.originalUnit());
            }

            out.writeInt(categories.size());
            for (HealthSampleDeduplicator.CategoryObservation c : categories) {
                out.writeLong(c.uuid().getMostSignificantBits());
                out.writeLong(c.uuid().getLeastSignificantBits());
                out.writeLong(c.dataType());
                out.writeDouble(c.startReferenceSeconds());
                out.writeDouble(c.endReferenceSeconds());
                writeNullableLong(out, c.categoryValue());
            }

            out.writeInt(workouts.size());
            for (HealthSampleDeduplicator.WorkoutObservation w : workouts) {
                out.writeLong(w.uuid().getMostSignificantBits());
                out.writeLong(w.uuid().getLeastSignificantBits());
                out.writeLong(w.dataType());
                out.writeDouble(w.startReferenceSeconds());
                out.writeDouble(w.endReferenceSeconds());
                writeNullableLong(out, w.activityType());
                writeNullableUtf(out, w.activityLabel());
                writeNullableDouble(out, w.durationSeconds());
                writeNullableDouble(out, w.totalEnergyBurnedKcal());
                writeNullableDouble(out, w.totalDistanceMeters());
                writeNullableDouble(out, w.totalBasalEnergyBurnedKcal());
                writeNullableDouble(out, w.totalSwimmingStrokeCount());
                writeNullableDouble(out, w.totalFlightsClimbed());
            }

            out.writeInt(tombstones.size());
            for (TombstoneEntry t : tombstones) {
                out.writeLong(t.uuid().getMostSignificantBits());
                out.writeLong(t.uuid().getLeastSignificantBits());
                writeNullableLong(out, t.dataType());
            }

            // Format v2 extension block
            out.writeInt(state.activityCacheSamples());
            out.writeInt(state.ecgSamplesCount());
            out.writeInt(state.routeSamplesCount());

            out.writeInt(activityCaches.size());
            for (HealthSampleDeduplicator.ActivityCacheObservation ac : activityCaches) {
                out.writeLong(ac.uuid().getMostSignificantBits());
                out.writeLong(ac.uuid().getLeastSignificantBits());
                out.writeLong(ac.dataType());
                out.writeDouble(ac.startReferenceSeconds());
                out.writeDouble(ac.endReferenceSeconds());
                writeNullableUtf(out, ac.dateIso());
                writeNullableDouble(out, ac.energyBurnedKcal());
                writeNullableDouble(out, ac.energyBurnedGoalKcal());
                writeNullableDouble(out, ac.briskMinutes());
                writeNullableDouble(out, ac.briskMinutesGoal());
                writeNullableDouble(out, ac.activeHours());
                writeNullableDouble(out, ac.activeHoursGoal());
                writeNullableDouble(out, ac.moveMinutes());
                writeNullableDouble(out, ac.moveMinutesGoal());
                writeNullableLong(out, ac.stepCount());
                writeNullableDouble(out, ac.walkingAndRunningDistanceMeters());
                writeNullableLong(out, ac.flightsClimbed());
                out.writeBoolean(ac.paused());
            }

            out.writeInt(ecgSamples.size());
            for (HealthSampleDeduplicator.EcgObservation e : ecgSamples) {
                out.writeLong(e.uuid().getMostSignificantBits());
                out.writeLong(e.uuid().getLeastSignificantBits());
                out.writeLong(e.dataType());
                out.writeDouble(e.startReferenceSeconds());
                out.writeDouble(e.endReferenceSeconds());
                out.writeInt(e.classificationCode());
                writeNullableUtf(out, e.classificationLabel());
                writeNullableDouble(out, e.averageHeartRateBpm());
                out.writeInt(e.symptomsStatus());
                out.writeDouble(e.samplingFrequencyHz());
                out.writeInt(e.totalVoltageSamples());
                float[] wave = e.waveformPreviewUv() == null ? new float[0] : e.waveformPreviewUv();
                int len = Math.min(wave.length, NativeHealthEcgCodec.MAX_PREVIEW_POINTS);
                out.writeInt(len);
                for (int j = 0; j < len; j++) {
                    out.writeFloat(wave[j]);
                }
            }

            out.writeInt(routes.size());
            for (HealthSampleDeduplicator.RouteObservation r : routes) {
                out.writeLong(r.uuid().getMostSignificantBits());
                out.writeLong(r.uuid().getLeastSignificantBits());
                out.writeLong(r.dataType());
                out.writeDouble(r.startReferenceSeconds());
                out.writeDouble(r.endReferenceSeconds());
                out.writeInt(r.totalPoints());
                writeNullableDouble(out, r.elevationGainMeters());
                writeNullableDouble(out, r.minAltitudeMeters());
                writeNullableDouble(out, r.maxAltitudeMeters());
                List<NativeHealthLocationSeriesCodec.RoutePoint> pts = r.points() == null ? List.of() : r.points();
                int ptCount = Math.min(pts.size(), NativeHealthLocationSeriesCodec.MAX_ROUTE_POINTS);
                out.writeInt(ptCount);
                for (int j = 0; j < ptCount; j++) {
                    var pt = pts.get(j);
                    out.writeLong(pt.timestampMs());
                    out.writeDouble(pt.latitude());
                    out.writeDouble(pt.longitude());
                    writeNullableDouble(out, pt.altitudeMeters());
                }
            }
            out.flush();
        }
        byte[] body = baos.toByteArray();
        byte[] hash = sha256(body, 0, body.length);
        byte[] full = Arrays.copyOf(body, body.length + hash.length);
        System.arraycopy(hash, 0, full, body.length, hash.length);
        return full;
    }

    private static List<HealthSampleDeduplicator.QuantityObservation> pruneQuantities(
            List<HealthSampleDeduplicator.QuantityObservation> input, double cutoffRefSec, int maxCount) {
        if (input == null || input.isEmpty()) return List.of();
        Map<Long, HealthSampleDeduplicator.QuantityObservation> latestPerType = new HashMap<>();
        List<HealthSampleDeduplicator.QuantityObservation> recent = new ArrayList<>();
        for (HealthSampleDeduplicator.QuantityObservation q : input) {
            HealthSampleDeduplicator.QuantityObservation prev = latestPerType.get(q.dataType());
            if (prev == null || q.endReferenceSeconds() >= prev.endReferenceSeconds()) {
                latestPerType.put(q.dataType(), q);
            }
            if (q.endReferenceSeconds() >= cutoffRefSec) {
                recent.add(q);
            }
        }
        recent.sort(Comparator.comparingDouble(
                HealthSampleDeduplicator.QuantityObservation::endReferenceSeconds).reversed());
        Map<UUID, HealthSampleDeduplicator.QuantityObservation> selected = new LinkedHashMap<>();
        for (HealthSampleDeduplicator.QuantityObservation latest : latestPerType.values()) {
            selected.put(latest.uuid(), latest);
        }
        for (HealthSampleDeduplicator.QuantityObservation r : recent) {
            if (selected.size() >= maxCount) break;
            selected.putIfAbsent(r.uuid(), r);
        }
        return new ArrayList<>(selected.values());
    }

    private static List<HealthSampleDeduplicator.CategoryObservation> pruneCategories(
            List<HealthSampleDeduplicator.CategoryObservation> input, double cutoffRefSec, int maxCount) {
        if (input == null || input.isEmpty()) return List.of();
        Map<Long, HealthSampleDeduplicator.CategoryObservation> latestPerType = new HashMap<>();
        List<HealthSampleDeduplicator.CategoryObservation> recent = new ArrayList<>();
        for (HealthSampleDeduplicator.CategoryObservation c : input) {
            HealthSampleDeduplicator.CategoryObservation prev = latestPerType.get(c.dataType());
            if (prev == null || c.endReferenceSeconds() >= prev.endReferenceSeconds()) {
                latestPerType.put(c.dataType(), c);
            }
            if (c.endReferenceSeconds() >= cutoffRefSec) {
                recent.add(c);
            }
        }
        recent.sort(Comparator.comparingDouble(
                HealthSampleDeduplicator.CategoryObservation::endReferenceSeconds).reversed());
        Map<UUID, HealthSampleDeduplicator.CategoryObservation> selected = new LinkedHashMap<>();
        for (HealthSampleDeduplicator.CategoryObservation latest : latestPerType.values()) {
            selected.put(latest.uuid(), latest);
        }
        for (HealthSampleDeduplicator.CategoryObservation r : recent) {
            if (selected.size() >= maxCount) break;
            selected.putIfAbsent(r.uuid(), r);
        }
        return new ArrayList<>(selected.values());
    }

    private static List<HealthSampleDeduplicator.WorkoutObservation> pruneWorkouts(
            List<HealthSampleDeduplicator.WorkoutObservation> input, int maxCount) {
        if (input == null || input.isEmpty()) return List.of();
        List<HealthSampleDeduplicator.WorkoutObservation> sorted = new ArrayList<>(input);
        sorted.sort(Comparator.comparingDouble(
                HealthSampleDeduplicator.WorkoutObservation::endReferenceSeconds).reversed());
        return sorted.size() <= maxCount ? sorted : new ArrayList<>(sorted.subList(0, maxCount));
    }

    private static List<HealthSampleDeduplicator.ActivityCacheObservation> pruneActivityCaches(
            List<HealthSampleDeduplicator.ActivityCacheObservation> input, double cutoffRefSec, int maxCount) {
        if (input == null || input.isEmpty()) return List.of();
        List<HealthSampleDeduplicator.ActivityCacheObservation> recent = new ArrayList<>();
        for (var ac : input) {
            if (ac.endReferenceSeconds() >= cutoffRefSec) {
                recent.add(ac);
            }
        }
        recent.sort(Comparator.comparingDouble(
                HealthSampleDeduplicator.ActivityCacheObservation::endReferenceSeconds).reversed());
        return recent.size() <= maxCount ? recent : new ArrayList<>(recent.subList(0, maxCount));
    }

    private static List<HealthSampleDeduplicator.EcgObservation> pruneEcg(
            List<HealthSampleDeduplicator.EcgObservation> input, int maxCount) {
        if (input == null || input.isEmpty()) return List.of();
        List<HealthSampleDeduplicator.EcgObservation> sorted = new ArrayList<>(input);
        sorted.sort(Comparator.comparingDouble(
                HealthSampleDeduplicator.EcgObservation::endReferenceSeconds).reversed());
        return sorted.size() <= maxCount ? sorted : new ArrayList<>(sorted.subList(0, maxCount));
    }

    private static List<HealthSampleDeduplicator.RouteObservation> pruneRoutes(
            List<HealthSampleDeduplicator.RouteObservation> input, int maxCount) {
        if (input == null || input.isEmpty()) return List.of();
        List<HealthSampleDeduplicator.RouteObservation> sorted = new ArrayList<>(input);
        sorted.sort(Comparator.comparingDouble(
                HealthSampleDeduplicator.RouteObservation::endReferenceSeconds).reversed());
        return sorted.size() <= maxCount ? sorted : new ArrayList<>(sorted.subList(0, maxCount));
    }

    private static List<TombstoneEntry> pruneTombstones(List<TombstoneEntry> input, int maxCount) {
        if (input == null || input.isEmpty()) return List.of();
        if (input.size() <= maxCount) return new ArrayList<>(input);
        return new ArrayList<>(input.subList(input.size() - maxCount, input.size()));
    }

    private static void writeNullableDouble(DataOutputStream out, Double value) throws IOException {
        out.writeBoolean(value != null);
        if (value != null) out.writeDouble(value);
    }

    private static Double readNullableDouble(DataInputStream in) throws IOException {
        return in.readBoolean() ? in.readDouble() : null;
    }

    private static void writeNullableLong(DataOutputStream out, Long value) throws IOException {
        out.writeBoolean(value != null);
        if (value != null) out.writeLong(value);
    }

    private static Long readNullableLong(DataInputStream in) throws IOException {
        return in.readBoolean() ? in.readLong() : null;
    }

    private static void writeNullableUtf(DataOutputStream out, String value) throws IOException {
        if (value == null) {
            out.writeInt(-1);
        } else {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            out.writeInt(bytes.length);
            out.write(bytes);
        }
    }

    private static String readNullableUtf(DataInputStream in, int maxBytes) throws IOException {
        int len = in.readInt();
        if (len == -1) return null;
        if (len < 0 || len > maxBytes) throw new IOException("Invalid cached string length");
        byte[] bytes = new byte[len];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static byte[] sha256(byte[] data, int offset, int length) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(data, offset, length);
            return md.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
