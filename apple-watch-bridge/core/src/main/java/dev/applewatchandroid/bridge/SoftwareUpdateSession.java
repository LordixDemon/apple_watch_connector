package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** One authenticated pair/epoch. The native Watch owns download/install persistence. */
final class SoftwareUpdateSession implements AutoCloseable {
    static final String PREFIX = "WATCH_UPDATE_V1:";
    static final String QUERY_COMMAND = "UPDATE_QUERY", SCAN_COMMAND = "UPDATE_SCAN";
    static final String ADD_CLIENT_COMMAND = "UPDATE_ADD_CLIENT";
    static final String RESET_CHECKPOINT_COMMAND = "UPDATE_RESET_CHECKPOINT";
    static final String DOWNLOAD_COMMAND = "UPDATE_DOWNLOAD:", INSTALL_COMMAND = "UPDATE_INSTALL:", TERMS_COMMAND = "UPDATE_TERMS:";
    private static volatile Consumer<Path> termsFilePreparer = ignored -> { };
    private final UUID pair, epoch;
    private final String installedVersion, installedBuild;
    private final Path checkpoint;
    private final Set<String> pendingQueries = new LinkedHashSet<>();
    private final Set<String> pendingScans = new LinkedHashSet<>();
    private final Map<String, String> pendingTermsAccepts = new java.util.LinkedHashMap<>();
    private boolean closed;

    record TermsFetchRequest(String build, String documentationId) { }
    private SoftwareUpdateCodec.Descriptor descriptor;
    private String targetVersion, targetBuild, phase = "UNKNOWN";
    private Double progress;
    private Long error;
    private String errorDomain, errorDiagnostic;
    private int termsRequests;
    private boolean known, scanCompleted, stalled, installAttempted, completedFromCheckpoint;
    private long observedAt;

    SoftwareUpdateSession(UUID pair, UUID epoch, String version, String build, Path files) throws IOException {
        if (pair == null || epoch == null || !validVersion(version) || !validBuild(build) || files == null)
            throw new IllegalArgumentException("Missing authenticated update context");
        this.pair = pair; this.epoch = epoch; installedVersion = version; installedBuild = build;
        checkpoint = files.resolve("watch-update-checkpoint.json");
        restoreCheckpoint();
    }
    static boolean allows(String command) {
        if (QUERY_COMMAND.equals(command) || SCAN_COMMAND.equals(command)
                || RESET_CHECKPOINT_COMMAND.equals(command)) return true;
        // TERMS is sent only after the user has read the agreement and pressed Agree.
        for (String prefix : Set.of(DOWNLOAD_COMMAND, INSTALL_COMMAND, TERMS_COMMAND))
            if (command != null && command.startsWith(prefix)) return validBuild(command.substring(prefix.length()));
        return false;
    }
    /** Internal companion client registration with Watch {@code subridged} for unsolicited ScanResult pushes. */
    byte[] prepareAddClient() {
        return SoftwareUpdateCodec.request(SoftwareUpdateCodec.ADD_CLIENT, null);
    }

    synchronized byte[] prepare(String command, long now) throws IOException {
        if (closed) throw new IllegalStateException("Update session is closed");
        if (!allows(command)) throw new IllegalArgumentException("Unsupported update operation");
        if (QUERY_COMMAND.equals(command)) return SoftwareUpdateCodec.request(SoftwareUpdateCodec.QUERY, null);
        if (SCAN_COMMAND.equals(command)) {
            if (Set.of("DOWNLOADING_PREPARING", "INSTALLING", "VERIFYING_RESTART").contains(phase))
                throw new IllegalStateException("Native update is active");
            return SoftwareUpdateCodec.request(SoftwareUpdateCodec.SCAN, null);
        }
        if (RESET_CHECKPOINT_COMMAND.equals(command)) {
            if (Set.of("DOWNLOADING_PREPARING", "WAITING_PREPARATION", "WAITING_INSTALLATION",
                    "INSTALLING", "VERIFYING_RESTART").contains(phase)) {
                throw new IllegalStateException("Native update is active");
            }
            if (!installAttempted) {
                throw new IllegalStateException("No unconfirmed update checkpoint");
            }
            Files.deleteIfExists(checkpoint);
            installAttempted = false;
            completedFromCheckpoint = false;
            if (descriptor == null) {
                targetVersion = null;
                targetBuild = null;
            }
            error = null;
            errorDomain = null;
            errorDiagnostic = null;
            phase = "CHECKING";
            return SoftwareUpdateCodec.request(SoftwareUpdateCodec.QUERY, null);
        }
        if (!known || descriptor == null || observedAt <= 0 || now < observedAt || now - observedAt > 60_000
                || !command.endsWith(":" + descriptor.build()))
            throw new IllegalStateException("Refresh the current native update descriptor");
        String type;
        if (command.startsWith(TERMS_COMMAND)) {
            if (!phase.equals("AVAILABLE") || descriptor.termsAccepted() || !descriptor.hasTerms())
                throw new IllegalStateException("No unaccepted native update terms");
            type = SoftwareUpdateCodec.TERMS;
        }
        else if (command.startsWith(DOWNLOAD_COMMAND)) {
            if (!phase.equals("AVAILABLE") || !descriptor.termsAccepted())
                throw new IllegalStateException("Download requires accepted native update terms");
            type = SoftwareUpdateCodec.DOWNLOAD;
        } else {
            if (!phase.equals("PREPARED") || installAttempted || !descriptor.termsAccepted()
                    || descriptor.build().equals(installedBuild))
                throw new IllegalStateException("Installation requires a prepared native update");
            type = SoftwareUpdateCodec.INSTALL;
        }
        byte[] original = descriptor.archive();
        try {
            byte[] payload = SoftwareUpdateCodec.request(type, original);
            if (type.equals(SoftwareUpdateCodec.INSTALL)) {
                // Commit before submission; ambiguous failures never cause automatic retries.
                try { persistCheckpoint(descriptor.version(), descriptor.build()); }
                catch (IOException failure) { Arrays.fill(payload, (byte) 0); throw failure; }
                installAttempted = true;
                pendingQueries.clear();
            }
            return payload;
        } finally { Arrays.fill(original, (byte) 0); }
    }
    synchronized void queued(String messageId, byte[] payload) {
        if (closed) return;
        Map<?, ?> message = SoftwareUpdateCodec.message(payload);
        try {
            Object msgType = message.get("MessageType");
            if (SoftwareUpdateCodec.QUERY.equals(msgType)) {
                UUID.fromString(messageId);
                pendingQueries.clear(); // Only the newest query can publish manager state.
                pendingQueries.add(messageId.toUpperCase(java.util.Locale.ROOT));
            } else if (SoftwareUpdateCodec.SCAN.equals(msgType)) {
                UUID.fromString(messageId);
                pendingScans.clear();
                pendingScans.add(messageId.toUpperCase(java.util.Locale.ROOT));
            } else if (SoftwareUpdateCodec.TERMS.equals(msgType)) {
                UUID.fromString(messageId);
                String boundBuild = null;
                if (message.get("Descriptor") instanceof byte[] descBytes) {
                    try (SoftwareUpdateCodec.Descriptor parsed = SoftwareUpdateCodec.descriptorOrNull(descBytes)) {
                        if (parsed != null) boundBuild = parsed.build();
                    }
                }
                if (boundBuild != null) {
                    pendingTermsAccepts.clear();
                    pendingTermsAccepts.put(messageId.toUpperCase(java.util.Locale.ROOT), boundBuild);
                }
            }
        } finally { IdsMessageProtectionIdentity.wipeValues(message); }
    }
    synchronized boolean receive(byte[] payload, String responseId, long now) {
        if (closed) return false;
        if (now <= 0) throw new IllegalArgumentException("Invalid update observation time");
        Map<?, ?> message = SoftwareUpdateCodec.message(payload);
        SoftwareUpdateCodec.Descriptor next = null;
        try {
            String nextPhase = phase;
            boolean stateReply = message.containsKey("ManagerState");
            String normalizedRespId = responseId == null ? null : responseId.toUpperCase(java.util.Locale.ROOT);
            boolean scanReply = normalizedRespId != null && pendingScans.contains(normalizedRespId);
            String pendingTermsBuild = normalizedRespId != null ? pendingTermsAccepts.get(normalizedRespId) : null;
            boolean termsReply = pendingTermsBuild != null;
            String type = message.get("MessageType") instanceof String text ? text : null;
            if (stateReply) {
                if (normalizedRespId == null || (!pendingQueries.contains(normalizedRespId) && !scanReply)) return false;
                if (!(message.get("ManagerState") instanceof Long state)) throw new IllegalArgumentException("Invalid native update state");
                nextPhase = managerPhase(state);
            } else if (termsReply && type == null) {
                // watchOS subridged replies to UserDidAcceptTermsAndConditionsWithReply with {"Error": NSNull|NSError}
                // and no MessageType / ManagerState.
                pendingTermsAccepts.remove(normalizedRespId);
                pendingQueries.clear(); // Prevent an older in-flight query from rolling back accepted terms.
                SoftwareUpdateCodec.ErrorInfo termsErr = SoftwareUpdateCodec.errorInfo(message.get("Error"));
                if (termsErr != null) {
                    error = termsErr.code();
                    errorDomain = termsErr.domain();
                    errorDiagnostic = termsErr.diagnostic();
                    phase = "FAILED";
                } else {
                    if (descriptor == null || !pendingTermsBuild.equals(descriptor.build())) {
                        return false;
                    }
                    if (!descriptor.termsAccepted()) {
                        SoftwareUpdateCodec.Descriptor updated = descriptor.withTermsAccepted(true);
                        descriptor.close();
                        descriptor = updated;
                    }
                    error = null;
                    errorDomain = null;
                    errorDiagnostic = null;
                    if ("FAILED".equals(phase)) {
                        phase = "AVAILABLE";
                    }
                }
                known = true;
                observedAt = now;
                completedFromCheckpoint = false;
                return true;
            } else if (scanReply && type == null && (message.containsKey("Descriptor") || message.containsKey("Error"))) {
                // watchOS 5.x subridged may answer ScanForUpdates directly via IDS peerResponseIdentifier without MessageType.
                type = "ScanResult";
            } else if (!Set.of("ScanResult", "DownloadProgress", "InstallResult", "InstallationCanProceed",
                    "InstallationWillProceed", "UserDidAcceptTermsAndConditionsChanged", "DisplayTerms",
                    "ShowInstallError", "ShowDownloadandPrepareError", "ShowDuetConditions")
                    .contains(type == null ? "" : type)) return false;
            SoftwareUpdateCodec.ErrorInfo nextErrorInfo = SoftwareUpdateCodec.errorInfo(message.get("Error"));
            Long nextError = nextErrorInfo == null ? null : nextErrorInfo.code();
            if (message.containsKey("Descriptor") && !(message.get("Descriptor") instanceof byte[])
                    || message.containsKey("Download") && !(message.get("Download") instanceof byte[]))
                throw new IllegalArgumentException("Invalid native update object envelope");
            if (message.get("Descriptor") instanceof byte[] data) next = SoftwareUpdateCodec.descriptorOrNull(data);
            SoftwareUpdateCodec.Progress nextProgress = message.get("Download") instanceof byte[] data
                    ? SoftwareUpdateCodec.progress(data) : null;
            if (nextError != null) nextPhase = "FAILED";
            else if ("ScanResult".equals(type)) nextPhase = next == null ? "IDLE" : "AVAILABLE";
            else if ("InstallResult".equals(type)) nextPhase = "VERIFYING_RESTART";
            else if ("DownloadProgress".equals(type) && nextProgress != null) nextPhase = "DOWNLOADING_PREPARING";
            if ("DisplayTerms".equals(type)) termsRequests++;
            if ("UserDidAcceptTermsAndConditionsChanged".equals(type) && next == null && descriptor != null) {
                Boolean accepted = SoftwareUpdateCodec.termsAcceptedChange(
                        message.get("UserDidAcceptTermsAndConditionsKey"));
                if (accepted != null && descriptor.termsAccepted() != accepted) {
                    SoftwareUpdateCodec.Descriptor updated = descriptor.withTermsAccepted(accepted);
                    descriptor.close();
                    descriptor = updated;
                }
            }
            if (stateReply) {
                pendingQueries.remove(normalizedRespId);
            } else {
                pendingQueries.clear(); // An older query cannot roll back a newer native notification.
            }
            if ("ScanResult".equals(type) || scanReply) {
                pendingScans.clear();
            }
            if (installAttempted
                    && ("ShowInstallError".equals(type)
                            || ("InstallResult".equals(type) && nextError != null))) {
                installAttempted = false;
                try { Files.deleteIfExists(checkpoint); }
                catch (IOException ignored) { /* Next query/reset remains unblocked. */ }
            }
            boolean keepCompletedFromCheckpoint = completedFromCheckpoint
                    && stateReply
                    && "IDLE".equals(nextPhase)
                    && next == null
                    && nextError == null
                    && !"ScanResult".equals(type);
            if (next != null && installAttempted && !next.build().equals(targetBuild)) {
                next.close(); next = null;
            }
            if (next != null) {
                if (descriptor != null && !descriptor.build().equals(next.build())) {
                    pendingTermsAccepts.clear();
                }
                // Preserve companion-fetched SLA text for the same build + documentationID across refreshes
                // while keeping the fresh native Watch archive bytes and authoritative termsAccepted flag.
                if (!next.hasTerms()
                        && descriptor != null
                        && descriptor.hasTerms()
                        && descriptor.build().equals(next.build())
                        && Objects.equals(descriptor.documentationId(), next.documentationId())) {
                    SoftwareUpdateCodec.Descriptor carried = next.withFetchedTerms(descriptor.licenseTerms());
                    next.close();
                    next = carried;
                }
                if (descriptor != null) descriptor.close();
                descriptor = next; next = null;
                targetVersion = descriptor.version(); targetBuild = descriptor.build();
                saveTerms();
            } else if (message.containsKey("Descriptor") || stateReply || "ScanResult".equals(type)) {
                pendingTermsAccepts.clear();
                if (descriptor != null) descriptor.close(); descriptor = null;
                if (!installAttempted && !keepCompletedFromCheckpoint) { targetVersion = null; targetBuild = null; }
            }
            if (nextProgress != null) { progress = nextProgress.portion(); stalled = nextProgress.stalled(); }
            else if (stateReply) { progress = null; stalled = false; }
            error = nextError;
            errorDomain = nextErrorInfo == null ? null : nextErrorInfo.domain();
            errorDiagnostic = nextErrorInfo == null ? null : nextErrorInfo.diagnostic();
            if (keepCompletedFromCheckpoint) {
                nextPhase = "COMPLETE";
            } else {
                completedFromCheckpoint = false;
            }
            phase = nextPhase; known = true; observedAt = now;
            if ("ScanResult".equals(type) && nextError == null) scanCompleted = true;
            if (installAttempted && targetBuild != null && targetBuild.equals(installedBuild)) {
                phase = "COMPLETE";
                installAttempted = false;
                try { Files.deleteIfExists(checkpoint); }
                catch (IOException ignored) { /* Matching authenticated build still proves completion. */ }
            }
            return true;
        } finally {
            if (next != null) next.close();
            IdsMessageProtectionIdentity.wipeValues(message);
        }
    }
    static String managerPhase(long state) {
        if (state < 1 || state > 10) throw new IllegalArgumentException("Unknown native manager state");
        return switch ((int) state) {
            case 1 -> "IDLE"; case 2 -> "CHECKING"; case 3 -> "AVAILABLE";
            case 4 -> "DOWNLOADING_PREPARING"; case 5 -> "WAITING_PREPARATION";
            case 6 -> "PREPARED"; case 7, 8 -> "WAITING_INSTALLATION";
            case 9 -> "INSTALLING"; case 10 -> "VERIFYING_RESTART";
            default -> throw new IllegalArgumentException("Unknown native manager state");
        };
    }
    static void installTermsFilePreparer(Consumer<Path> preparer) {
        termsFilePreparer = Objects.requireNonNull(preparer);
    }

    /** Apple's published license text, saved so the companion can show it before Agree. */
    private void saveTerms() {
        if (closed || descriptor == null || !descriptor.hasTerms() || !validBuild(descriptor.build())) return;
        Path target = checkpoint.resolveSibling("watch-update-terms-" + descriptor.build() + ".txt");
        Path temp = null;
        try {
            Path parent = target.getParent();
            if (parent != null) Files.createDirectories(parent);
            if (Files.isSymbolicLink(target)) return;
            temp = Files.createTempFile(parent, "watch-update-terms-" + descriptor.build() + "-", ".tmp");
            if (Files.isSymbolicLink(temp)) return;
            Files.write(temp, descriptor.licenseTerms().getBytes(StandardCharsets.UTF_8));
            DurableFileIo.atomicMove(temp, target, true);
            temp = null;
            termsFilePreparer.accept(target);
        } catch (IOException | RuntimeException unavailable) {
            if (temp != null) {
                try { Files.deleteIfExists(temp); } catch (IOException ignored) { }
            }
            /* Without the text the app offers no Agree button. */
        }
    }
    /**
     * Returns the current {@code (build, documentationId)} when the Watch descriptor has unaccepted
     * terms without inline SLA text, so the companion host can fetch Apple's Watch documentation asset.
     */
    synchronized TermsFetchRequest pendingTermsFetch() {
        if (closed || descriptor == null || descriptor.termsAccepted() || descriptor.hasTerms()
                || descriptor.documentationId() == null) {
            return null;
        }
        return new TermsFetchRequest(descriptor.build(), descriptor.documentationId());
    }

    /**
     * Attaches companion-fetched Apple License Agreement text for the active descriptor without
     * mutating its raw native Watch archive bytes, persists the terms file, and returns {@code true}
     * if state changed.
     */
    synchronized boolean attachFetchedTerms(String expectedBuild, String expectedDocId, String plainText) {
        if (closed || descriptor == null || expectedBuild == null || expectedDocId == null || plainText == null) {
            return false;
        }
        String trimmed = plainText.trim();
        if (trimmed.isEmpty()
                || trimmed.getBytes(StandardCharsets.UTF_8).length > SoftwareUpdateCodec.MAX_TERMS_BYTES) {
            return false;
        }
        if (descriptor.hasTerms()
                || !expectedBuild.equals(descriptor.build())
                || !expectedDocId.equals(descriptor.documentationId())) {
            return false;
        }
        SoftwareUpdateCodec.Descriptor updated = descriptor.withFetchedTerms(trimmed);
        descriptor.close();
        descriptor = updated;
        saveTerms();
        return true;
    }

    synchronized boolean isClosed() { return closed; }
    synchronized String jsonIfOpen() { return closed ? null : json(); }

    synchronized String currentTermsText() { return descriptor == null ? null : descriptor.licenseTerms(); }
    synchronized Long errorCode() { return error; }
    synchronized String errorDomain() { return errorDomain; }
    synchronized String errorDiagnostic() { return errorDiagnostic; }
    synchronized String json() {
        return "{\"pairId\":\"" + pair + "\",\"epoch\":\"" + epoch + "\",\"known\":" + known
                + ",\"phase\":\"" + phase + "\",\"observedAt\":" + observedAt
                + ",\"installAttempted\":" + installAttempted
                + ",\"scanCompleted\":" + scanCompleted + ",\"targetVersion\":" + quote(targetVersion)
                + ",\"targetBuild\":" + quote(targetBuild) + ",\"installedVersion\":" + quote(installedVersion)
                + ",\"installedBuild\":" + quote(installedBuild) + ",\"downloadBytes\":" + number(descriptor == null ? -1 : descriptor.downloadBytes())
                + ",\"requiredSpaceBytes\":" + number(descriptor == null ? -1 : descriptor.requiredSpaceBytes())
                + ",\"progress\":" + progress + ",\"stalled\":" + stalled
                + ",\"termsAccepted\":" + (descriptor != null && descriptor.termsAccepted())
                + ",\"termsAvailable\":" + (descriptor != null && descriptor.hasTerms())
                + ",\"termsRequests\":" + termsRequests
                + ",\"errorCode\":" + error
                + ",\"errorDomain\":" + quote(errorDomain)
                + ",\"errorDiagnostic\":" + quote(errorDiagnostic) + "}";
    }
    private static String quote(String value) {
        if (value == null) return "null";
        StringBuilder out = new StringBuilder(value.length() + 2);
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20 || (c >= 0x7F && c <= 0x9F)) {
                        out.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
        return out.toString();
    }
    private static String number(long value) { return value < 0 ? "null" : Long.toString(value); }
    private static boolean validVersion(String value) { return value != null && value.matches("[0-9]{1,3}(\\.[0-9]{1,3}){0,3}"); }
    static boolean validBuild(String value) { return value != null && value.matches("[0-9]{1,3}[A-Za-z][0-9]{1,6}[a-z]?"); }
    private void restoreCheckpoint() throws IOException {
        if (!Files.exists(checkpoint)) return;
        if (Files.isSymbolicLink(checkpoint) || Files.size(checkpoint) > 4096) throw new IOException("Invalid update checkpoint");
        Object root;
        try { root = BoundedJson.decode(Files.readAllBytes(checkpoint), 4096); }
        catch (IllegalArgumentException invalid) { throw new IOException("Invalid update checkpoint", invalid); }
        if (!(root instanceof Map<?, ?> map) || !(map.get("schema") instanceof Number schema)
                || schema.doubleValue() != 1.0) throw new IOException("Invalid update checkpoint schema");
        if (!pair.toString().equals(map.get("pairId"))) return;
        if (!(map.get("targetVersion") instanceof String version) || !validVersion(version)
                || !(map.get("targetBuild") instanceof String build) || !validBuild(build)) throw new IOException("Invalid update target");
        if (build.equals(installedBuild)) {
            targetVersion = version;
            targetBuild = build;
            phase = "COMPLETE";
            known = true;
            observedAt = System.currentTimeMillis();
            installAttempted = false;
            completedFromCheckpoint = true;
            try { Files.deleteIfExists(checkpoint); }
            catch (IOException ignored) { /* Matching authenticated build already proves completion. */ }
            return;
        }
        targetVersion = version; targetBuild = build; installAttempted = true; phase = "VERIFYING_RESTART";
    }
    private void persistCheckpoint(String version, String build) throws IOException {
        Files.createDirectories(checkpoint.getParent());
        Path temporary = Files.createTempFile(checkpoint.getParent(), "watch-update-", ".pending");
        try {
            String json = "{\"schema\":1,\"pairId\":\"" + pair + "\",\"targetVersion\":\"" + version + "\",\"targetBuild\":\"" + build + "\"}";
            try (var channel = java.nio.channels.FileChannel.open(temporary, java.nio.file.StandardOpenOption.WRITE)) {
                var bytes = java.nio.ByteBuffer.wrap(json.getBytes(StandardCharsets.US_ASCII));
                while (bytes.hasRemaining()) channel.write(bytes);
                channel.force(true);
            }
            DurableFileIo.atomicMove(temporary, checkpoint, true);
            DurableFileIo.syncDirectory(checkpoint.getParent());
        } finally { Files.deleteIfExists(temporary); }
    }
    @Override public synchronized void close() {
        closed = true;
        if (descriptor != null) descriptor.close(); descriptor = null;
        pendingQueries.clear(); pendingScans.clear(); pendingTermsAccepts.clear();
    }
}
