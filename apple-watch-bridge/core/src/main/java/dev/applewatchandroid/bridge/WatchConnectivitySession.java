package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Full 6-channel WatchConnectivity ({@code wcd}) protocol state machine for one
 * authenticated operational pair/epoch.
 *
 * <p>Handles bidirectional daemon lifecycle ({@code DaemonStarted},
 * {@code DaemonsClientsInformation}, {@code InstalledAppsUpdated},
 * {@code FirstUnlock*}, {@code PairedSyncComplicationsStarted*}), interactive
 * {@code sendMessage}/{@code sendMessageData} with 15-second reply correlation,
 * coalesced {@code updateApplicationContext}, {@code transferUserInfo} ({@code 0x16}
 * {@code t=2}), {@code transferCurrentComplicationUserInfo} ({@code type=9}), and
 * lazy multi-chunk {@code transferFile} ({@code 0x16} {@code t=1}).</p>
 *
 * <p>Enforces fail-closed non-{@code com.apple.*} allowlist isolation: unapproved
 * Watch apps are recorded only in bounded {@code discoveredApps} and receive
 * {@code WCErrorCode 7018 CompanionAppNotInstalled} for interactive requests.</p>
 */
final class WatchConnectivitySession implements AutoCloseable {
    static final long MAX_FILE_BYTES = WatchConnectivityCodec.MAX_FILE_BYTES;
    static final long MESSAGE_REPLY_TIMEOUT_MS = 15_000L;
    static final long MESSAGE_EXPIRY_SECONDS = 15L;
    static final long AWAITING_APP_ACK_TIMEOUT_MS = 120_000L;
    static final int MAX_CONCURRENT_OUTBOUND_TRANSFERS = 8;
    static final int MAX_PENDING_REPLIES = 64;
    static final int MAX_USER_INFO_FILE_BYTES = 128 * 1024;

    static final class ProtobufToSend implements AutoCloseable {
        final String topic;
        final int protobufType;
        final boolean expectsPeerResponse;
        final boolean wantsAppAck;
        final String peerResponseIdentifier;
        final long timeoutSeconds;
        final String clientReplyTrackId;
        final String clientReplyCommId;
        private byte[] payload;
        private boolean closed;

        ProtobufToSend(
                String topic,
                int protobufType,
                byte[] payload,
                boolean expectsPeerResponse,
                boolean wantsAppAck,
                String peerResponseIdentifier,
                long timeoutSeconds,
                String clientReplyTrackId,
                String clientReplyCommId) {
            this.topic = topic;
            this.protobufType = protobufType;
            this.payload = payload == null ? new byte[0] : payload.clone();
            this.expectsPeerResponse = expectsPeerResponse;
            this.wantsAppAck = wantsAppAck;
            this.peerResponseIdentifier = peerResponseIdentifier;
            this.timeoutSeconds = timeoutSeconds;
            this.clientReplyTrackId = clientReplyTrackId;
            this.clientReplyCommId = clientReplyCommId;
        }

        byte[] payload() {
            if (closed) {
                throw new IllegalStateException("WC protobuf send item is closed");
            }
            return payload.clone();
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            Arrays.fill(payload, (byte) 0);
            payload = new byte[0];
        }
    }

    record AppAckToSend(String topic, String messageUuid) {
    }

    static final class StepOutput implements AutoCloseable {
        final List<ProtobufToSend> protobufs = new ArrayList<>();
        final List<AppAckToSend> appAcks = new ArrayList<>();
        final List<IdsResourceTransferSender.OutboundFrame> resourceFrames = new ArrayList<>();
        final List<WatchConnectivityCodec.Event> events = new ArrayList<>();
        final List<Path> filesToPrepareAccess = new ArrayList<>();
        boolean stateChanged;
        private boolean closed;

        boolean hasActions() {
            return !protobufs.isEmpty()
                    || !appAcks.isEmpty()
                    || !resourceFrames.isEmpty()
                    || !events.isEmpty()
                    || stateChanged;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            for (ProtobufToSend p : protobufs) {
                p.close();
            }
            protobufs.clear();
            for (IdsResourceTransferSender.OutboundFrame f : resourceFrames) {
                f.close();
            }
            resourceFrames.clear();
            appAcks.clear();
            events.clear();
            filesToPrepareAccess.clear();
        }
    }

    private static final class PendingOutboundReply {
        final String clientRequestId;
        final String communicationId;
        final long expiresAtMonoMs;

        PendingOutboundReply(String clientRequestId, String communicationId, long expiresAtMonoMs) {
            this.clientRequestId = clientRequestId;
            this.communicationId = communicationId;
            this.expiresAtMonoMs = expiresAtMonoMs;
        }
    }

    private static final class PendingInboundReply {
        final String communicationId;
        final long expiresAtMonoMs;

        PendingInboundReply(String communicationId, long expiresAtMonoMs) {
            this.communicationId = communicationId;
            this.expiresAtMonoMs = expiresAtMonoMs;
        }
    }

    private static final class OutboundTransfer implements AutoCloseable {
        final String transferId;
        final String communicationId;
        final String kind;
        final IdsResourceTransferSender sender;
        final Path stagedFileToDelete;
        boolean finalChunkSent;
        long completedAtMonoMs = -1L;

        OutboundTransfer(
                String transferId,
                String communicationId,
                String kind,
                IdsResourceTransferSender sender,
                Path stagedFileToDelete) {
            this.transferId = transferId;
            this.communicationId = communicationId;
            this.kind = kind;
            this.sender = sender;
            this.stagedFileToDelete = stagedFileToDelete;
        }

        @Override
        public void close() {
            sender.close();
            if (stagedFileToDelete != null) {
                IdsResourceTransferStore.deleteFileWindowsSafe(stagedFileToDelete);
            }
        }
    }

    private final UUID pairId;
    private final UUID epoch;
    private final Path resourceDir;
    private final Path stagingDir;
    private long revision;
    private long observedAtMs;
    private boolean daemonReady;
    private boolean firstUnlocked = true;
    private boolean watchFirstUnlocked;
    private final Set<String> allowlist = new TreeSet<>();
    private final Set<String> reachableApps = new TreeSet<>();
    private final Set<String> discoveredApps = new LinkedHashSet<>();
    private final Map<String, PendingOutboundReply> pendingOutboundReplies = new LinkedHashMap<>();
    private final Map<String, PendingInboundReply> pendingInboundReplies = new LinkedHashMap<>();
    private final Map<String, OutboundTransfer> activeOutboundTransfers = new LinkedHashMap<>();
    private final Map<String, OutboundTransfer> awaitingAppAckTransfers = new LinkedHashMap<>();
    private final Map<String, byte[]> coalescedContexts = new LinkedHashMap<>();
    private boolean destroyed;

    WatchConnectivitySession(UUID pairId, UUID epoch, Path filesRoot) {
        this.pairId = Objects.requireNonNull(pairId, "Missing pairId");
        this.epoch = Objects.requireNonNull(epoch, "Missing epoch");
        Objects.requireNonNull(filesRoot, "Missing filesRoot");
        this.resourceDir = filesRoot.resolve("wc-resources").resolve(pairId.toString());
        this.stagingDir = filesRoot.resolve("wc-staging");
    }

    UUID pairId() {
        return pairId;
    }

    UUID epoch() {
        return epoch;
    }

    Path resourceDir() {
        return resourceDir;
    }

    Path stagingDir() {
        return stagingDir;
    }

    Set<String> allowlist() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(allowlist));
    }

    boolean hasActiveFileStreaming() {
        return !destroyed && !activeOutboundTransfers.isEmpty();
    }

    WatchConnectivityCodec.LiveState snapshot(long nowWallMs) {
        long ts = observedAtMs > 0L ? observedAtMs : clampEpochMs(nowWallMs);
        List<WatchConnectivityCodec.TransferInfo> transfers = new ArrayList<>();
        for (OutboundTransfer t : activeOutboundTransfers.values()) {
            if (transfers.size() >= WatchConnectivityCodec.MAX_TRANSFERS) {
                break;
            }
            transfers.add(new WatchConnectivityCodec.TransferInfo(
                    t.transferId, t.communicationId, "outgoing", t.kind,
                    t.sender.bytesSent(), t.sender.totalBytes()));
        }
        for (OutboundTransfer t : awaitingAppAckTransfers.values()) {
            if (transfers.size() >= WatchConnectivityCodec.MAX_TRANSFERS) {
                break;
            }
            transfers.add(new WatchConnectivityCodec.TransferInfo(
                    t.transferId, t.communicationId, "outgoing", t.kind,
                    t.sender.totalBytes(), t.sender.totalBytes()));
        }
        return new WatchConnectivityCodec.LiveState(
                WatchConnectivityCodec.VERSION,
                pairId,
                epoch,
                revision,
                ts,
                daemonReady,
                watchFirstUnlocked,
                new ArrayList<>(reachableApps),
                new ArrayList<>(discoveredApps),
                transfers);
    }

    /** Updates the approved non-{@code com.apple.*} allowlist and notifies the Watch when connected. */
    StepOutput setAllowlist(Set<String> nextAllowlist, boolean connected, long nowWallMs) {
        requireUsable();
        StepOutput out = new StepOutput();
        Set<String> validated = new TreeSet<>();
        if (nextAllowlist != null) {
            if (nextAllowlist.size() > WatchConnectivityCodec.MAX_ALLOWLIST) {
                throw new IllegalArgumentException("Allowlist exceeds 32 entries");
            }
            for (String item : nextAllowlist) {
                if (!IdsApplicationRoute.isValidWatchConnectivitySubService(item)) {
                    throw new IllegalArgumentException("Disallowed WC allowlist entry");
                }
                validated.add(item);
            }
        }
        boolean changed = !allowlist.equals(validated);
        // Cancel & close any active or awaiting-AppAck transfers for revoked apps!
        Iterator<Map.Entry<String, OutboundTransfer>> it = activeOutboundTransfers.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, OutboundTransfer> entry = it.next();
            if (!validated.contains(entry.getValue().communicationId)) {
                OutboundTransfer revoked = entry.getValue();
                it.remove();
                out.resourceFrames.add(revoked.sender.buildCancelFrame(
                        IdsResourceTransferSender.CANCEL_REASON_WRITE_OR_CANCEL));
                revoked.close();
                changed = true;
            }
        }
        Iterator<Map.Entry<String, OutboundTransfer>> ackIt = awaitingAppAckTransfers.entrySet().iterator();
        while (ackIt.hasNext()) {
            Map.Entry<String, OutboundTransfer> entry = ackIt.next();
            if (!validated.contains(entry.getValue().communicationId)) {
                OutboundTransfer revoked = entry.getValue();
                ackIt.remove();
                out.resourceFrames.add(revoked.sender.buildCancelFrame(
                        IdsResourceTransferSender.CANCEL_REASON_WRITE_OR_CANCEL));
                revoked.close();
                changed = true;
            }
        }
        // Purge revoked entries from pending replies and coalesced contexts!
        pendingOutboundReplies.entrySet().removeIf(
                e -> !validated.contains(e.getValue().communicationId));
        pendingInboundReplies.entrySet().removeIf(
                e -> !validated.contains(e.getValue().communicationId));
        Iterator<Map.Entry<String, byte[]>> ctxIt = coalescedContexts.entrySet().iterator();
        while (ctxIt.hasNext()) {
            Map.Entry<String, byte[]> entry = ctxIt.next();
            if (!validated.contains(entry.getKey())) {
                if (entry.getValue() != null) {
                    Arrays.fill(entry.getValue(), (byte) 0);
                }
                ctxIt.remove();
            }
        }
        allowlist.clear();
        allowlist.addAll(validated);
        // Remove newly approved apps from discoveredApps? Keep or remove — keeping discoveredApps
        // as clean unapproved-only makes the Companion UI clearer.
        if (discoveredApps.removeAll(allowlist)) {
            changed = true;
        }
        if (connected) {
            enqueueDaemonAllowlistSync(out);
        }
        if (changed) {
            bumpRevision(nowWallMs);
            out.stateChanged = true;
        }
        return out;
    }

    /** Registers the IDS {@code messageUuid} returned after sending a reply-expecting {@code sendMessage}. */
    void registerOutboundMessageUuid(ProtobufToSend sent, String idsMessageUuid, long nowMonoMs) {
        if (destroyed
                || sent == null
                || sent.clientReplyTrackId == null
                || sent.clientReplyCommId == null
                || idsMessageUuid == null) {
            return;
        }
        if (pendingOutboundReplies.size() >= MAX_PENDING_REPLIES) {
            String oldest = pendingOutboundReplies.keySet().iterator().next();
            pendingOutboundReplies.remove(oldest);
        }
        pendingOutboundReplies.put(
                idsMessageUuid,
                new PendingOutboundReply(
                        sent.clientReplyTrackId,
                        sent.clientReplyCommId,
                        nowMonoMs + MESSAGE_REPLY_TIMEOUT_MS));
    }

    StepOutput onProtobufReceived(
            IdsModernSessionCoordinator.SessionEvent event,
            long nowMonoMs,
            long nowWallMs) {
        requireUsable();
        StepOutput out = new StepOutput();
        if (event == null || event.topic == null) {
            return out;
        }
        boolean wantsAppAck = (event.flags & IdsSocketPairCodec.FLAG_WANTS_APP_ACK) != 0;
        if (wantsAppAck && event.messageUuid != null) {
            out.appAcks.add(new AppAckToSend(event.topic, event.messageUuid));
        }

        byte[] payload = event.payload();
        try {
            if (IdsApplicationRoute.WATCH_CONNECTIVITY_CLASSD_SERVICE.equals(event.topic)) {
                handleClassDProtobuf(event, payload, out, nowWallMs);
            } else if (IdsApplicationRoute.WATCH_CONNECTIVITY_SERVICE.equals(event.topic)) {
                handleClassCDaemonProtobuf(event, payload, out, nowWallMs);
            } else if (IdsApplicationRoute.isValidWatchConnectivitySubService(event.topic)) {
                handleAppSubServiceProtobuf(event, payload, out, nowMonoMs, nowWallMs);
            }
            return out;
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    StepOutput onResourceReceived(
            IdsModernSessionCoordinator.SessionEvent event,
            long nowWallMs) {
        requireUsable();
        StepOutput out = new StepOutput();
        if (event == null || event.topic == null || event.resourceSavedName == null) {
            return out;
        }
        if (!allowlist.contains(event.topic)) {
            if (recordDiscoveredApp(event.topic, nowWallMs)) {
                out.stateChanged = true;
            }
            return out;
        }
        Path storedFile = null;
        byte[] metaBplist = event.payload();
        Object decodedMeta = null;
        try {
            storedFile = resolveInsideResourceDir(event.resourceSavedName);
            int transferType = 1; // default transferFile
            byte[] fileUserMetaPizBuf = null;
            if (metaBplist.length > 0) {
                decodedMeta = AppleBinaryPropertyList.decodeBounded(
                        metaBplist, IdsResourceTransferStore.MAX_METADATA_BYTES, 1024);
                if (decodedMeta instanceof Map<?, ?> metaMap) {
                    Object tObj = metaMap.get("t");
                    if (tObj instanceof Number n) {
                        transferType = n.intValue();
                    }
                    Object uObj = metaMap.get("u");
                    if (uObj instanceof byte[] uBytes) {
                        fileUserMetaPizBuf = uBytes;
                    }
                }
            }
            if (transferType == 2) {
                // transferUserInfo: file contains serialized WCDProtoUserInfoTransfer
                byte[] protoBytes = readFileBytesBounded(storedFile, MAX_USER_INFO_FILE_BYTES);
                byte[] clientPiz = null;
                byte[] jsonBytes = null;
                try (WatchConnectivityProtoCodec.UserInfoTransfer transfer =
                             WatchConnectivityProtoCodec.UserInfoTransfer.decode(protoBytes)) {
                    clientPiz = transfer.clientData();
                    String json = PizBufCodec.decodeDictionaryToJson(clientPiz);
                    jsonBytes = json.getBytes(StandardCharsets.UTF_8);
                    if (jsonBytes.length > WatchConnectivityCodec.MAX_USER_INFO_BYTES) {
                        throw new IllegalArgumentException("Inbound userInfo JSON exceeds 64 KiB");
                    }
                    String payloadB64 = java.util.Base64.getEncoder().encodeToString(jsonBytes);
                    String safeRequestId = normalizeTransferIdentifier(
                            transfer.transferIdentifier, event.messageUuid);
                    out.events.add(new WatchConnectivityCodec.Event(
                            WatchConnectivityCodec.VERSION,
                            pairId,
                            epoch,
                            UUID.randomUUID().toString(),
                            event.topic,
                            "userInfo",
                            safeRequestId,
                            null,
                            Boolean.TRUE,
                            payloadB64,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            clampEpochMs(nowWallMs)));
                } finally {
                    Arrays.fill(protoBytes, (byte) 0);
                    if (clientPiz != null) {
                        Arrays.fill(clientPiz, (byte) 0);
                    }
                    if (jsonBytes != null) {
                        Arrays.fill(jsonBytes, (byte) 0);
                    }
                    IdsResourceTransferStore.deleteFileWindowsSafe(storedFile);
                    if (event.messageUuid != null) {
                        IdsResourceTransferStore.cancel(event.messageUuid, resourceDir);
                    }
                }
            } else {
                // transferFile: prepare ownership/SELinux access in :protocol-runtime, compute SHA-256
                String sha256 = computeFileSha256(storedFile, MAX_FILE_BYTES);
                String metadataB64 = null;
                if (fileUserMetaPizBuf != null && fileUserMetaPizBuf.length > 0) {
                    String metaJson = PizBufCodec.decodeDictionaryToJson(fileUserMetaPizBuf);
                    byte[] metaUtf8 = metaJson.getBytes(StandardCharsets.UTF_8);
                    try {
                        if (metaUtf8.length > WatchConnectivityCodec.MAX_METADATA_JSON_BYTES) {
                            throw new IllegalArgumentException("Inbound file metadata exceeds 32 KiB");
                        }
                        metadataB64 = java.util.Base64.getEncoder().encodeToString(metaUtf8);
                    } finally {
                        Arrays.fill(metaUtf8, (byte) 0);
                    }
                }
                out.filesToPrepareAccess.add(storedFile);
                out.events.add(new WatchConnectivityCodec.Event(
                        WatchConnectivityCodec.VERSION,
                        pairId,
                        epoch,
                        UUID.randomUUID().toString(),
                        event.topic,
                        "file",
                        normalizeTransferIdentifier(event.messageUuid, null),
                        null,
                        null,
                        null,
                        event.resourceSavedName,
                        sha256,
                        event.resourceFileName,
                        metadataB64,
                        null,
                        null,
                        clampEpochMs(nowWallMs)));
            }
            // Enqueue AppAck ONLY after allowlist & decode validation succeeded!
            if ((event.flags & IdsSocketPairCodec.FLAG_WANTS_APP_ACK) != 0 && event.messageUuid != null) {
                out.appAcks.add(new AppAckToSend(event.topic, event.messageUuid));
            }
        } catch (IOException | RuntimeException invalid) {
            if (storedFile != null) {
                IdsResourceTransferStore.deleteFileWindowsSafe(storedFile);
            }
            if (event.messageUuid != null) {
                IdsResourceTransferStore.cancel(event.messageUuid, resourceDir);
            }
        } finally {
            Arrays.fill(metaBplist, (byte) 0);
            IdsMessageProtectionIdentity.wipeValues(decodedMeta);
        }
        return out;
    }

    StepOutput onUnapprovedResource(String topic, long nowWallMs) {
        requireUsable();
        StepOutput out = new StepOutput();
        if (recordDiscoveredApp(topic, nowWallMs)) {
            out.stateChanged = true;
        }
        return out;
    }

    StepOutput onResourceResumeRequested(String messageUuid, long nextByteOffset, long nowWallMs) {
        requireUsable();
        StepOutput out = new StepOutput();
        if (messageUuid == null) {
            return out;
        }
        OutboundTransfer transfer = activeOutboundTransfers.get(messageUuid);
        if (transfer == null) {
            transfer = awaitingAppAckTransfers.remove(messageUuid);
            if (transfer != null) {
                if (!allowlist.contains(transfer.communicationId)) {
                    out.resourceFrames.add(transfer.sender.buildCancelFrame(
                            IdsResourceTransferSender.CANCEL_REASON_WRITE_OR_CANCEL));
                    transfer.close();
                    bumpRevision(nowWallMs);
                    out.stateChanged = true;
                    return out;
                }
                transfer.finalChunkSent = false;
                transfer.completedAtMonoMs = -1L;
                activeOutboundTransfers.put(messageUuid, transfer);
            }
        }
        if (transfer != null && !transfer.sender.handleResume(nextByteOffset)) {
            activeOutboundTransfers.remove(messageUuid);
            out.resourceFrames.add(transfer.sender.buildCancelFrame(
                    IdsResourceTransferSender.CANCEL_REASON_WRITE_OR_CANCEL));
            emitTransferFinished(out, transfer, WatchConnectivityProtoCodec.WC_ERROR_DELIVERY_FAILED, nowWallMs);
            transfer.close();
            bumpRevision(nowWallMs);
            out.stateChanged = true;
        }
        return out;
    }

    StepOutput onResourceCancelled(String messageUuid, int cancelReason, long nowWallMs) {
        requireUsable();
        StepOutput out = new StepOutput();
        if (messageUuid == null) {
            return out;
        }
        OutboundTransfer transfer = activeOutboundTransfers.remove(messageUuid);
        if (transfer == null) {
            transfer = awaitingAppAckTransfers.remove(messageUuid);
        }
        if (transfer != null) {
            int wcError = cancelReason == IdsResourceTransferSender.CANCEL_REASON_INSUFFICIENT_SPACE
                    ? WatchConnectivityProtoCodec.WC_ERROR_INSUFFICIENT_SPACE
                    : WatchConnectivityProtoCodec.WC_ERROR_DELIVERY_FAILED;
            emitTransferFinished(out, transfer, wcError, nowWallMs);
            transfer.close();
            bumpRevision(nowWallMs);
            out.stateChanged = true;
        }
        return out;
    }

    StepOutput onAppAckReceived(String topic, String peerResponseIdentifier, long nowWallMs) {
        requireUsable();
        StepOutput out = new StepOutput();
        if (peerResponseIdentifier == null) {
            return out;
        }
        OutboundTransfer completed = awaitingAppAckTransfers.remove(peerResponseIdentifier);
        if (completed != null) {
            emitTransferFinished(out, completed, 0, nowWallMs);
            completed.close();
            bumpRevision(nowWallMs);
            out.stateChanged = true;
        }
        return out;
    }

    StepOutput handleSendStagedCommand(
            WatchConnectivityCodec.StagedRef ref,
            Supplier<IdsApplicationMessageAllocator.ResourceTransferAllocation> resourceAllocator,
            long nowMonoMs,
            long nowWallMs) throws IOException {
        requireUsable();
        Objects.requireNonNull(ref, "Missing staged ref");
        Objects.requireNonNull(resourceAllocator, "Missing resource allocator");
        Path jsonPath = resolveSafeStagedFile(
                stagingDir,
                ref.tokenUuid() + ".wc.json",
                WatchConnectivityCodec.MAX_STAGED_JSON_BYTES);
        byte[] jsonBytes = null;
        Path stagedBinFile = null;
        boolean binOwnershipTransferred = false;
        StepOutput out = new StepOutput();
        try {
            jsonBytes = readFileBytesBounded(jsonPath, WatchConnectivityCodec.MAX_STAGED_JSON_BYTES);
            String actualSha = computeBytesSha256(jsonBytes);
            if (!ref.sha256Hex().equals(actualSha)) {
                throw new IllegalArgumentException("Staged WC command digest mismatch");
            }
            WatchConnectivityCodec.StagedCommand cmd =
                    WatchConnectivityCodec.decodeStagedCommandUtf8(jsonBytes);
            if (cmd.fileToken() != null) {
                stagedBinFile = resolveSafeStagedFile(
                        stagingDir,
                        cmd.fileToken() + ".wc.bin",
                        MAX_FILE_BYTES);
            }
            if (!allowlist.contains(cmd.communicationId())) {
                throw new IllegalArgumentException("WatchConnectivity communicationId is not allowlisted");
            }
            switch (cmd.op()) {
                case "sendMessage" -> {
                    byte[] rawJson = decodeRequiredBase64(cmd.payloadB64(), WatchConnectivityCodec.MAX_MESSAGE_BYTES);
                    byte[] piz = null;
                    try {
                        String jsonText = new String(rawJson, StandardCharsets.UTF_8);
                        piz = PizBufCodec.encodeJsonDictionary(jsonText, WatchConnectivityCodec.MAX_MESSAGE_BYTES);
                        if (piz.length > WatchConnectivityProtoCodec.MAX_MESSAGE_BYTES) {
                            throw new IllegalArgumentException("Encoded PizBuf message exceeds 64 KiB");
                        }
                        boolean expectsReply = Boolean.TRUE.equals(cmd.expectsReply());
                        try (WatchConnectivityProtoCodec.MessageRequest req =
                                     new WatchConnectivityProtoCodec.MessageRequest(
                                             WatchConnectivityProtoCodec.PROTOCOL_VERSION,
                                             piz, expectsReply, true, true, null)) {
                            out.protobufs.add(new ProtobufToSend(
                                    cmd.communicationId(),
                                    WatchConnectivityProtoCodec.TYPE_REQUEST,
                                    req.encode(),
                                    expectsReply,
                                    true,
                                    null,
                                    MESSAGE_EXPIRY_SECONDS,
                                    expectsReply ? (cmd.requestId() != null ? cmd.requestId() : UUID.randomUUID().toString()) : null,
                                    expectsReply ? cmd.communicationId() : null));
                        }
                    } finally {
                        Arrays.fill(rawJson, (byte) 0);
                        if (piz != null) {
                            Arrays.fill(piz, (byte) 0);
                        }
                    }
                }
                case "sendMessageData" -> {
                    byte[] rawData = decodeRequiredBase64(cmd.payloadB64(), WatchConnectivityCodec.MAX_MESSAGE_BYTES);
                    try {
                        boolean expectsReply = Boolean.TRUE.equals(cmd.expectsReply());
                        try (WatchConnectivityProtoCodec.MessageRequest req =
                                     new WatchConnectivityProtoCodec.MessageRequest(
                                             WatchConnectivityProtoCodec.PROTOCOL_VERSION,
                                             rawData, expectsReply, false, true, null)) {
                            out.protobufs.add(new ProtobufToSend(
                                    cmd.communicationId(),
                                    WatchConnectivityProtoCodec.TYPE_REQUEST,
                                    req.encode(),
                                    expectsReply,
                                    true,
                                    null,
                                    MESSAGE_EXPIRY_SECONDS,
                                    expectsReply ? (cmd.requestId() != null ? cmd.requestId() : UUID.randomUUID().toString()) : null,
                                    expectsReply ? cmd.communicationId() : null));
                        }
                    } finally {
                        Arrays.fill(rawData, (byte) 0);
                    }
                }
                case "replyMessage" -> {
                    if (cmd.requestId() == null) {
                        throw new IllegalArgumentException("replyMessage requires requestId");
                    }
                    PendingInboundReply pending = pendingInboundReplies.remove(cmd.requestId());
                    if (pending == null
                            || !pending.communicationId.equals(cmd.communicationId())
                            || nowMonoMs > pending.expiresAtMonoMs) {
                        throw new IllegalArgumentException("Unknown or expired inbound WC requestId");
                    }
                    int errorCode = cmd.errorCode() != null ? cmd.errorCode() : 0;
                    boolean dictMsg = Boolean.TRUE.equals(cmd.dictionaryMessage());
                    byte[] replyBytes = null;
                    byte[] decodedB64 = null;
                    try {
                        if (errorCode == 0 && cmd.payloadB64() != null) {
                            decodedB64 = decodeRequiredBase64(cmd.payloadB64(), WatchConnectivityCodec.MAX_MESSAGE_BYTES);
                            if (dictMsg) {
                                String jsonText = new String(decodedB64, StandardCharsets.UTF_8);
                                replyBytes = PizBufCodec.encodeJsonDictionary(
                                        jsonText, WatchConnectivityCodec.MAX_MESSAGE_BYTES);
                                if (replyBytes.length > WatchConnectivityProtoCodec.MAX_MESSAGE_BYTES) {
                                    throw new IllegalArgumentException("Encoded PizBuf reply exceeds 64 KiB");
                                }
                            } else {
                                replyBytes = decodedB64.clone();
                            }
                        }
                        try (WatchConnectivityProtoCodec.MessageResponse resp =
                                     new WatchConnectivityProtoCodec.MessageResponse(
                                             WatchConnectivityProtoCodec.PROTOCOL_VERSION,
                                             replyBytes, errorCode, dictMsg)) {
                            out.protobufs.add(new ProtobufToSend(
                                    cmd.communicationId(),
                                    WatchConnectivityProtoCodec.TYPE_RESPONSE,
                                    resp.encode(),
                                    false,
                                    true,
                                    cmd.requestId(),
                                    MESSAGE_EXPIRY_SECONDS,
                                    null,
                                    null));
                        }
                    } finally {
                        if (decodedB64 != null) {
                            Arrays.fill(decodedB64, (byte) 0);
                        }
                        if (replyBytes != null) {
                            Arrays.fill(replyBytes, (byte) 0);
                        }
                    }
                }
                case "updateApplicationContext" -> {
                    byte[] rawJson = decodeRequiredBase64(cmd.payloadB64(), WatchConnectivityCodec.MAX_CONTEXT_BYTES);
                    byte[] piz = null;
                    try {
                        String jsonText = new String(rawJson, StandardCharsets.UTF_8);
                        piz = PizBufCodec.encodeJsonDictionary(jsonText, WatchConnectivityCodec.MAX_CONTEXT_BYTES);
                        if (piz.length > WatchConnectivityProtoCodec.MAX_APPLICATION_CONTEXT_BYTES) {
                            throw new IllegalArgumentException("Encoded ApplicationContext exceeds 256 KiB");
                        }
                        byte[] prev = coalescedContexts.put(cmd.communicationId(), piz.clone());
                        if (prev != null) {
                            Arrays.fill(prev, (byte) 0);
                        }
                        try (WatchConnectivityProtoCodec.ApplicationContext ctx =
                                     new WatchConnectivityProtoCodec.ApplicationContext(
                                             WatchConnectivityProtoCodec.PROTOCOL_VERSION, piz)) {
                            out.protobufs.add(new ProtobufToSend(
                                    cmd.communicationId(),
                                    WatchConnectivityProtoCodec.TYPE_APPLICATION_CONTEXT,
                                    ctx.encode(),
                                    false,
                                    true,
                                    null,
                                    0L,
                                    null,
                                    null));
                        }
                    } finally {
                        Arrays.fill(rawJson, (byte) 0);
                        if (piz != null) {
                            Arrays.fill(piz, (byte) 0);
                        }
                    }
                }
                case "transferCurrentComplicationUserInfo" -> {
                    byte[] rawJson = decodeRequiredBase64(cmd.payloadB64(), WatchConnectivityCodec.MAX_USER_INFO_BYTES);
                    byte[] piz = null;
                    try {
                        String jsonText = new String(rawJson, StandardCharsets.UTF_8);
                        piz = PizBufCodec.encodeJsonDictionary(jsonText, WatchConnectivityCodec.MAX_USER_INFO_BYTES);
                        if (piz.length > WatchConnectivityProtoCodec.MAX_USER_INFO_BYTES) {
                            throw new IllegalArgumentException("Encoded complication userInfo exceeds 64 KiB");
                        }
                        String transferId = cmd.requestId() != null ? cmd.requestId() : UUID.randomUUID().toString();
                        try (WatchConnectivityProtoCodec.UserInfoTransfer transfer =
                                     new WatchConnectivityProtoCodec.UserInfoTransfer(
                                             WatchConnectivityProtoCodec.PROTOCOL_VERSION, piz, transferId)) {
                            out.protobufs.add(new ProtobufToSend(
                                    cmd.communicationId(),
                                    WatchConnectivityProtoCodec.TYPE_USER_INFO_COMPLICATION,
                                    transfer.encode(),
                                    false,
                                    true,
                                    null,
                                    0L,
                                    null,
                                    null));
                        }
                    } finally {
                        Arrays.fill(rawJson, (byte) 0);
                        if (piz != null) {
                            Arrays.fill(piz, (byte) 0);
                        }
                    }
                }
                case "transferUserInfo" -> {
                    if (activeOutboundTransfers.size() + awaitingAppAckTransfers.size()
                            >= MAX_CONCURRENT_OUTBOUND_TRANSFERS) {
                        throw new IllegalStateException("Concurrent outbound WC transfer limit reached");
                    }
                    byte[] rawJson = decodeRequiredBase64(cmd.payloadB64(), WatchConnectivityCodec.MAX_USER_INFO_BYTES);
                    byte[] piz = null;
                    byte[] protoBytes = null;
                    try {
                        String jsonText = new String(rawJson, StandardCharsets.UTF_8);
                        piz = PizBufCodec.encodeJsonDictionary(jsonText, WatchConnectivityCodec.MAX_USER_INFO_BYTES);
                        if (piz.length > WatchConnectivityProtoCodec.MAX_USER_INFO_BYTES) {
                            throw new IllegalArgumentException("Encoded userInfo exceeds 64 KiB");
                        }
                        IdsApplicationMessageAllocator.ResourceTransferAllocation alloc = resourceAllocator.get();
                        String transferId = cmd.requestId() != null ? cmd.requestId() : alloc.messageUuid;
                        try (WatchConnectivityProtoCodec.UserInfoTransfer transfer =
                                     new WatchConnectivityProtoCodec.UserInfoTransfer(
                                             WatchConnectivityProtoCodec.PROTOCOL_VERSION, piz, transferId)) {
                            protoBytes = transfer.encode();
                        }
                        IdsResourceTransferSender sender = IdsResourceTransferSender.fromBytes(
                                cmd.communicationId(),
                                alloc,
                                protoBytes,
                                "userinfo-transfer-wire-data",
                                Collections.singletonMap("t", 2L),
                                null);
                        activeOutboundTransfers.put(
                                alloc.messageUuid,
                                new OutboundTransfer(alloc.messageUuid, cmd.communicationId(), "userInfo", sender, null));
                        bumpRevision(nowWallMs);
                        out.stateChanged = true;
                    } finally {
                        Arrays.fill(rawJson, (byte) 0);
                        if (piz != null) {
                            Arrays.fill(piz, (byte) 0);
                        }
                        if (protoBytes != null) {
                            Arrays.fill(protoBytes, (byte) 0);
                        }
                    }
                }
                case "transferFile" -> {
                    if (activeOutboundTransfers.size() + awaitingAppAckTransfers.size()
                            >= MAX_CONCURRENT_OUTBOUND_TRANSFERS) {
                        throw new IllegalStateException("Concurrent outbound WC transfer limit reached");
                    }
                    if (stagedBinFile == null || cmd.fileSha256() == null) {
                        throw new IllegalArgumentException("transferFile requires fileToken and fileSha256");
                    }
                    String actualFileSha = computeFileSha256(stagedBinFile, MAX_FILE_BYTES);
                    if (!cmd.fileSha256().equals(actualFileSha)) {
                        throw new IllegalArgumentException("Staged transferFile SHA-256 mismatch");
                    }
                    Map<String, Object> meta = new LinkedHashMap<>();
                    meta.put("t", 1L);
                    byte[] metaPiz = null;
                    try {
                        if (cmd.metadataJson() != null && !cmd.metadataJson().isEmpty()) {
                            metaPiz = PizBufCodec.encodeJsonDictionary(
                                    cmd.metadataJson(), WatchConnectivityCodec.MAX_METADATA_JSON_BYTES);
                            meta.put("u", metaPiz);
                        }
                        IdsApplicationMessageAllocator.ResourceTransferAllocation alloc = resourceAllocator.get();
                        String wireName = cmd.fileName() != null ? cmd.fileName() : "file.bin";
                        IdsResourceTransferSender sender = IdsResourceTransferSender.openFile(
                                cmd.communicationId(),
                                alloc,
                                stagedBinFile,
                                wireName,
                                meta,
                                null,
                                MAX_FILE_BYTES);
                        activeOutboundTransfers.put(
                                alloc.messageUuid,
                                new OutboundTransfer(
                                        alloc.messageUuid, cmd.communicationId(), "file", sender, stagedBinFile));
                        binOwnershipTransferred = true;
                        bumpRevision(nowWallMs);
                        out.stateChanged = true;
                    } finally {
                        if (metaPiz != null) {
                            Arrays.fill(metaPiz, (byte) 0);
                        }
                    }
                }
                default -> throw new IllegalArgumentException("Unsupported WC staged op");
            }
            return out;
        } catch (IOException | RuntimeException failure) {
            out.close();
            throw failure;
        } finally {
            if (jsonBytes != null) {
                Arrays.fill(jsonBytes, (byte) 0);
            }
            IdsResourceTransferStore.deleteFileWindowsSafe(jsonPath);
            if (!binOwnershipTransferred && stagedBinFile != null) {
                IdsResourceTransferStore.deleteFileWindowsSafe(stagedBinFile);
            }
        }
    }

    StepOutput handleCancelTransferCommand(String transferId, long nowWallMs) {
        requireUsable();
        StepOutput out = new StepOutput();
        if (transferId == null) {
            return out;
        }
        OutboundTransfer transfer = activeOutboundTransfers.remove(transferId);
        if (transfer == null) {
            transfer = awaitingAppAckTransfers.remove(transferId);
        }
        if (transfer != null) {
            out.resourceFrames.add(transfer.sender.buildCancelFrame(
                    IdsResourceTransferSender.CANCEL_REASON_WRITE_OR_CANCEL));
            emitTransferFinished(out, transfer, WatchConnectivityProtoCodec.WC_ERROR_DELIVERY_FAILED, nowWallMs);
            transfer.close();
            bumpRevision(nowWallMs);
            out.stateChanged = true;
        }
        return out;
    }

    StepOutput poll(long nowMonoMs, long nowWallMs, boolean canSendResourceChunk) {
        requireUsable();
        StepOutput out = new StepOutput();
        // 1. Expire outbound interactive message replies (15s timeout -> 7012)
        Iterator<Map.Entry<String, PendingOutboundReply>> outIt = pendingOutboundReplies.entrySet().iterator();
        while (outIt.hasNext()) {
            PendingOutboundReply pending = outIt.next().getValue();
            if (nowMonoMs >= pending.expiresAtMonoMs) {
                outIt.remove();
                out.events.add(new WatchConnectivityCodec.Event(
                        WatchConnectivityCodec.VERSION,
                        pairId,
                        epoch,
                        UUID.randomUUID().toString(),
                        pending.communicationId,
                        "messageReply",
                        pending.clientRequestId,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        WatchConnectivityProtoCodec.WC_ERROR_MESSAGE_REPLY_TIMED_OUT,
                        clampEpochMs(nowWallMs)));
            }
        }
        // 2. Expire stale inbound reply tokens
        Iterator<Map.Entry<String, PendingInboundReply>> inIt = pendingInboundReplies.entrySet().iterator();
        while (inIt.hasNext()) {
            if (nowMonoMs >= inIt.next().getValue().expiresAtMonoMs) {
                inIt.remove();
            }
        }
        // 3. Expire stale outbound transfers awaiting AppAck (120s timeout)
        Iterator<Map.Entry<String, OutboundTransfer>> ackIt = awaitingAppAckTransfers.entrySet().iterator();
        while (ackIt.hasNext()) {
            OutboundTransfer pendingAck = ackIt.next().getValue();
            if (pendingAck.completedAtMonoMs >= 0L
                    && nowMonoMs >= pendingAck.completedAtMonoMs
                    && nowMonoMs - pendingAck.completedAtMonoMs >= AWAITING_APP_ACK_TIMEOUT_MS) {
                ackIt.remove();
                out.resourceFrames.add(pendingAck.sender.buildCancelFrame(
                        IdsResourceTransferSender.CANCEL_REASON_WRITE_OR_CANCEL));
                emitTransferFinished(
                        out,
                        pendingAck,
                        WatchConnectivityProtoCodec.WC_ERROR_TRANSFER_TIMED_OUT,
                        nowWallMs);
                pendingAck.close();
                bumpRevision(nowWallMs);
                out.stateChanged = true;
            }
        }
        // 4. Pump at most one outbound 0x16 chunk per poll under transport backpressure
        if (canSendResourceChunk && !activeOutboundTransfers.isEmpty()) {
            Iterator<Map.Entry<String, OutboundTransfer>> transferIt =
                    activeOutboundTransfers.entrySet().iterator();
            if (transferIt.hasNext()) {
                OutboundTransfer transfer = transferIt.next().getValue();
                try {
                    IdsResourceTransferSender.OutboundFrame frame = transfer.sender.nextFrame();
                    if (frame != null) {
                        out.resourceFrames.add(frame);
                        if (frame.finalChunk) {
                            transfer.finalChunkSent = true;
                            transfer.completedAtMonoMs = nowMonoMs;
                            transferIt.remove();
                            awaitingAppAckTransfers.put(transfer.transferId, transfer);
                        }
                        bumpRevision(nowWallMs);
                        out.stateChanged = true;
                    } else {
                        transfer.finalChunkSent = true;
                        transfer.completedAtMonoMs = nowMonoMs;
                        transferIt.remove();
                        awaitingAppAckTransfers.put(transfer.transferId, transfer);
                    }
                } catch (IOException readError) {
                    transferIt.remove();
                    out.resourceFrames.add(transfer.sender.buildCancelFrame(
                            IdsResourceTransferSender.CANCEL_REASON_OPEN_ERROR));
                    emitTransferFinished(
                            out, transfer, WatchConnectivityProtoCodec.WC_ERROR_FILE_ACCESS_DENIED, nowWallMs);
                    transfer.close();
                    bumpRevision(nowWallMs);
                    out.stateChanged = true;
                }
            }
        }
        return out;
    }

    @Override
    public void close() {
        destroy();
    }

    void destroy() {
        if (destroyed) {
            return;
        }
        destroyed = true;
        for (OutboundTransfer t : activeOutboundTransfers.values()) {
            t.close();
        }
        activeOutboundTransfers.clear();
        for (OutboundTransfer t : awaitingAppAckTransfers.values()) {
            t.close();
        }
        awaitingAppAckTransfers.clear();
        for (byte[] ctx : coalescedContexts.values()) {
            Arrays.fill(ctx, (byte) 0);
        }
        coalescedContexts.clear();
        pendingOutboundReplies.clear();
        pendingInboundReplies.clear();
        reachableApps.clear();
        discoveredApps.clear();
        allowlist.clear();
        daemonReady = false;
        watchFirstUnlocked = false;
    }

    // --- Internal Handlers ---

    private void handleClassDProtobuf(
            IdsModernSessionCoordinator.SessionEvent event,
            byte[] payload,
            StepOutput out,
            long nowWallMs) {
        switch (event.protobufType) {
            case WatchConnectivityProtoCodec.TYPE_FIRST_UNLOCK_STATE -> {
                WatchConnectivityProtoCodec.FirstUnlockState state =
                        WatchConnectivityProtoCodec.FirstUnlockState.decode(payload);
                boolean changed = watchFirstUnlocked != state.firstUnlocked();
                watchFirstUnlocked = state.firstUnlocked();
                out.protobufs.add(new ProtobufToSend(
                        IdsApplicationRoute.WATCH_CONNECTIVITY_CLASSD_SERVICE,
                        WatchConnectivityProtoCodec.TYPE_FIRST_UNLOCK_ACK,
                        new WatchConnectivityProtoCodec.FirstUnlockAck(
                                WatchConnectivityProtoCodec.PROTOCOL_VERSION,
                                state.firstUnlocked()).encode(),
                        false,
                        false,
                        event.messageUuid,
                        0L,
                        null,
                        null));
                if (changed) {
                    bumpRevision(nowWallMs);
                    out.stateChanged = true;
                }
            }
            case WatchConnectivityProtoCodec.TYPE_FIRST_UNLOCK_REQUEST -> {
                WatchConnectivityProtoCodec.FirstUnlockRequest.decode(payload);
                out.protobufs.add(new ProtobufToSend(
                        IdsApplicationRoute.WATCH_CONNECTIVITY_CLASSD_SERVICE,
                        WatchConnectivityProtoCodec.TYPE_FIRST_UNLOCK_STATE,
                        new WatchConnectivityProtoCodec.FirstUnlockState(
                                WatchConnectivityProtoCodec.PROTOCOL_VERSION,
                                firstUnlocked).encode(),
                        false,
                        false,
                        event.messageUuid,
                        0L,
                        null,
                        null));
            }
            case WatchConnectivityProtoCodec.TYPE_FIRST_UNLOCK_ACK -> {
                WatchConnectivityProtoCodec.FirstUnlockAck.decode(payload);
            }
            case WatchConnectivityProtoCodec.TYPE_PAIRED_SYNC_COMPLICATIONS_STARTED -> {
                WatchConnectivityProtoCodec.PairedSyncComplicationsStarted.decode(payload);
                out.protobufs.add(new ProtobufToSend(
                        IdsApplicationRoute.WATCH_CONNECTIVITY_CLASSD_SERVICE,
                        WatchConnectivityProtoCodec.TYPE_PAIRED_SYNC_COMPLICATIONS_STARTED_ACK,
                        new WatchConnectivityProtoCodec.PairedSyncComplicationsStartedAck(
                                WatchConnectivityProtoCodec.PROTOCOL_VERSION,
                                true).encode(),
                        false,
                        false,
                        event.messageUuid,
                        0L,
                        null,
                        null));
            }
            case WatchConnectivityProtoCodec.TYPE_PAIRED_SYNC_COMPLICATIONS_STARTED_ACK -> {
                WatchConnectivityProtoCodec.PairedSyncComplicationsStartedAck.decode(payload);
            }
            default -> {
                // Unknown Class-D WatchConnectivity protobuf type: ignore cleanly.
            }
        }
    }

    private void handleClassCDaemonProtobuf(
            IdsModernSessionCoordinator.SessionEvent event,
            byte[] payload,
            StepOutput out,
            long nowWallMs) {
        switch (event.protobufType) {
            case WatchConnectivityProtoCodec.TYPE_DAEMON_STARTED -> {
                WatchConnectivityProtoCodec.DaemonStartedUp.decode(payload);
                if (!daemonReady) {
                    daemonReady = true;
                    bumpRevision(nowWallMs);
                    out.stateChanged = true;
                }
                enqueueDaemonAllowlistSync(out);
            }
            case WatchConnectivityProtoCodec.TYPE_DAEMONS_CLIENTS_INFORMATION -> {
                try (WatchConnectivityProtoCodec.DaemonClientsInformation info =
                             WatchConnectivityProtoCodec.DaemonClientsInformation.decode(payload)) {
                    Set<String> nextReachable = new TreeSet<>();
                    for (String clientId : info.clientIds()) {
                        if (IdsApplicationRoute.isValidWatchConnectivitySubService(clientId)
                                && nextReachable.size() < WatchConnectivityCodec.MAX_ALLOWLIST) {
                            nextReachable.add(clientId);
                        }
                    }
                    boolean changed = !daemonReady || !reachableApps.equals(nextReachable);
                    daemonReady = true;
                    Set<String> previous = new TreeSet<>(reachableApps);
                    reachableApps.clear();
                    reachableApps.addAll(nextReachable);
                    // Emit reachability change events for allowlisted apps
                    Set<String> union = new TreeSet<>(previous);
                    union.addAll(nextReachable);
                    long ts = clampEpochMs(nowWallMs);
                    for (String appId : union) {
                        if (!allowlist.contains(appId)) {
                            continue;
                        }
                        boolean was = previous.contains(appId);
                        boolean now = nextReachable.contains(appId);
                        if (was != now) {
                            out.events.add(new WatchConnectivityCodec.Event(
                                    WatchConnectivityCodec.VERSION,
                                    pairId,
                                    epoch,
                                    UUID.randomUUID().toString(),
                                    appId,
                                    "reachability",
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    now,
                                    null,
                                    ts));
                        }
                    }
                    if (changed) {
                        bumpRevision(nowWallMs);
                        out.stateChanged = true;
                    }
                }
            }
            case WatchConnectivityProtoCodec.TYPE_INSTALLED_APPS_UPDATED -> {
                WatchConnectivityProtoCodec.InstalledAppsChanged.decode(payload);
                if (!daemonReady) {
                    daemonReady = true;
                    bumpRevision(nowWallMs);
                    out.stateChanged = true;
                }
                enqueueCompanionClientsInformation(out);
            }
            default -> {
                // Unknown daemon control protobuf: ignore safely.
            }
        }
    }

    private void handleAppSubServiceProtobuf(
            IdsModernSessionCoordinator.SessionEvent event,
            byte[] payload,
            StepOutput out,
            long nowMonoMs,
            long nowWallMs) {
        String commId = event.topic;
        if (!allowlist.contains(commId)) {
            if (recordDiscoveredApp(commId, nowWallMs)) {
                out.stateChanged = true;
            }
            if (event.protobufType == WatchConnectivityProtoCodec.TYPE_REQUEST) {
                try (WatchConnectivityProtoCodec.MessageRequest req =
                             WatchConnectivityProtoCodec.MessageRequest.decode(payload)) {
                    boolean needsReply = req.expectsResponse
                            || (event.flags & IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE) != 0;
                    if (needsReply && event.messageUuid != null) {
                        try (WatchConnectivityProtoCodec.MessageResponse denied =
                                     new WatchConnectivityProtoCodec.MessageResponse(
                                             WatchConnectivityProtoCodec.PROTOCOL_VERSION,
                                             null,
                                             WatchConnectivityProtoCodec.WC_ERROR_COMPANION_APP_NOT_INSTALLED,
                                             req.dictionaryMessage)) {
                            out.protobufs.add(new ProtobufToSend(
                                    commId,
                                    WatchConnectivityProtoCodec.TYPE_RESPONSE,
                                    denied.encode(),
                                    false,
                                    false,
                                    event.messageUuid,
                                    MESSAGE_EXPIRY_SECONDS,
                                    null,
                                    null));
                        }
                    }
                }
            }
            return;
        }

        switch (event.protobufType) {
            case WatchConnectivityProtoCodec.TYPE_REQUEST -> {
                try (WatchConnectivityProtoCodec.MessageRequest req =
                             WatchConnectivityProtoCodec.MessageRequest.decode(payload)) {
                    byte[] rawClientData = req.clientData();
                    byte[] eventPayloadBytes = null;
                    try {
                        if (req.dictionaryMessage) {
                            String json = PizBufCodec.decodeDictionaryToJson(rawClientData);
                            eventPayloadBytes = json.getBytes(StandardCharsets.UTF_8);
                        } else {
                            eventPayloadBytes = rawClientData.clone();
                        }
                        if (eventPayloadBytes.length > WatchConnectivityCodec.MAX_MESSAGE_BYTES) {
                            throw new IllegalArgumentException("Inbound WC message exceeds 64 KiB");
                        }
                        boolean expectsReply = req.expectsResponse
                                || (event.flags & IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE) != 0;
                        if (expectsReply && event.messageUuid != null) {
                            if (pendingInboundReplies.size() >= MAX_PENDING_REPLIES) {
                                String oldest = pendingInboundReplies.keySet().iterator().next();
                                pendingInboundReplies.remove(oldest);
                            }
                            pendingInboundReplies.put(
                                    event.messageUuid,
                                    new PendingInboundReply(commId, nowMonoMs + MESSAGE_REPLY_TIMEOUT_MS));
                        }
                        out.events.add(new WatchConnectivityCodec.Event(
                                WatchConnectivityCodec.VERSION,
                                pairId,
                                epoch,
                                UUID.randomUUID().toString(),
                                commId,
                                "message",
                                event.messageUuid,
                                expectsReply,
                                req.dictionaryMessage,
                                java.util.Base64.getEncoder().encodeToString(eventPayloadBytes),
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                clampEpochMs(nowWallMs)));
                    } finally {
                        Arrays.fill(rawClientData, (byte) 0);
                        if (eventPayloadBytes != null) {
                            Arrays.fill(eventPayloadBytes, (byte) 0);
                        }
                    }
                }
            }
            case WatchConnectivityProtoCodec.TYPE_RESPONSE -> {
                if (event.peerResponseIdentifier == null) {
                    return;
                }
                PendingOutboundReply pending = pendingOutboundReplies.remove(event.peerResponseIdentifier);
                if (pending == null || !pending.communicationId.equals(commId)) {
                    return;
                }
                try (WatchConnectivityProtoCodec.MessageResponse resp =
                             WatchConnectivityProtoCodec.MessageResponse.decode(payload)) {
                    byte[] rawClientData = resp.clientData();
                    byte[] eventPayloadBytes = null;
                    try {
                        String payloadB64 = null;
                        if (resp.errorCode == 0 && rawClientData.length > 0) {
                            if (resp.dictionaryMessage) {
                                String json = PizBufCodec.decodeDictionaryToJson(rawClientData);
                                eventPayloadBytes = json.getBytes(StandardCharsets.UTF_8);
                            } else {
                                eventPayloadBytes = rawClientData.clone();
                            }
                            if (eventPayloadBytes.length > WatchConnectivityCodec.MAX_MESSAGE_BYTES) {
                                throw new IllegalArgumentException("Inbound WC messageReply exceeds 64 KiB");
                            }
                            payloadB64 = java.util.Base64.getEncoder().encodeToString(eventPayloadBytes);
                        }
                        int safeErr = WatchConnectivityProtoCodec.isValidWcErrorCode(resp.errorCode)
                                ? resp.errorCode
                                : WatchConnectivityProtoCodec.WC_ERROR_MESSAGE_REPLY_FAILED;
                        out.events.add(new WatchConnectivityCodec.Event(
                                WatchConnectivityCodec.VERSION,
                                pairId,
                                epoch,
                                UUID.randomUUID().toString(),
                                commId,
                                "messageReply",
                                pending.clientRequestId,
                                null,
                                resp.dictionaryMessage,
                                payloadB64,
                                null,
                                null,
                                null,
                                null,
                                null,
                                safeErr,
                                clampEpochMs(nowWallMs)));
                    } finally {
                        Arrays.fill(rawClientData, (byte) 0);
                        if (eventPayloadBytes != null) {
                            Arrays.fill(eventPayloadBytes, (byte) 0);
                        }
                    }
                }
            }
            case WatchConnectivityProtoCodec.TYPE_APPLICATION_CONTEXT -> {
                try (WatchConnectivityProtoCodec.ApplicationContext ctx =
                             WatchConnectivityProtoCodec.ApplicationContext.decode(payload)) {
                    byte[] rawPiz = ctx.clientData();
                    byte[] jsonBytes = null;
                    try {
                        String json = PizBufCodec.decodeDictionaryToJson(rawPiz);
                        jsonBytes = json.getBytes(StandardCharsets.UTF_8);
                        if (jsonBytes.length > PizBufCodec.MAX_DECOMPRESSED_BYTES) {
                            throw new IllegalArgumentException("Decoded ApplicationContext JSON exceeds limit");
                        }
                        String eventId = UUID.randomUUID().toString();
                        if (jsonBytes.length <= WatchConnectivityCodec.MAX_MESSAGE_BYTES) {
                            out.events.add(new WatchConnectivityCodec.Event(
                                    WatchConnectivityCodec.VERSION,
                                    pairId,
                                    epoch,
                                    eventId,
                                    commId,
                                    "applicationContext",
                                    null,
                                    null,
                                    Boolean.TRUE,
                                    java.util.Base64.getEncoder().encodeToString(jsonBytes),
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    clampEpochMs(nowWallMs)));
                        } else {
                            // > 64 KiB context staged privately under wc-resources/<pairId>/<eventId>.ctx.json
                            String relPath = eventId + ".ctx.json";
                            Path dest = writePrivateResourceFile(relPath, jsonBytes);
                            String sha = computeBytesSha256(jsonBytes);
                            out.filesToPrepareAccess.add(dest);
                            out.events.add(new WatchConnectivityCodec.Event(
                                    WatchConnectivityCodec.VERSION,
                                    pairId,
                                    epoch,
                                    eventId,
                                    commId,
                                    "applicationContext",
                                    null,
                                    null,
                                    Boolean.TRUE,
                                    null,
                                    relPath,
                                    sha,
                                    relPath,
                                    null,
                                    null,
                                    null,
                                    clampEpochMs(nowWallMs)));
                        }
                    } catch (IOException ioError) {
                        throw new IllegalStateException("Could not stage large ApplicationContext", ioError);
                    } finally {
                        Arrays.fill(rawPiz, (byte) 0);
                        if (jsonBytes != null) {
                            Arrays.fill(jsonBytes, (byte) 0);
                        }
                    }
                }
            }
            case WatchConnectivityProtoCodec.TYPE_USER_INFO_COMPLICATION -> {
                try (WatchConnectivityProtoCodec.UserInfoTransfer transfer =
                             WatchConnectivityProtoCodec.UserInfoTransfer.decode(payload)) {
                    byte[] rawPiz = transfer.clientData();
                    byte[] jsonBytes = null;
                    try {
                        String json = PizBufCodec.decodeDictionaryToJson(rawPiz);
                        jsonBytes = json.getBytes(StandardCharsets.UTF_8);
                        if (jsonBytes.length > WatchConnectivityCodec.MAX_USER_INFO_BYTES) {
                            throw new IllegalArgumentException("Decoded complication userInfo exceeds 64 KiB");
                        }
                        String safeRequestId = normalizeTransferIdentifier(
                                transfer.transferIdentifier, event.messageUuid);
                        out.events.add(new WatchConnectivityCodec.Event(
                                WatchConnectivityCodec.VERSION,
                                pairId,
                                epoch,
                                UUID.randomUUID().toString(),
                                commId,
                                "complicationUserInfo",
                                safeRequestId,
                                null,
                                Boolean.TRUE,
                                java.util.Base64.getEncoder().encodeToString(jsonBytes),
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                clampEpochMs(nowWallMs)));
                    } finally {
                        Arrays.fill(rawPiz, (byte) 0);
                        if (jsonBytes != null) {
                            Arrays.fill(jsonBytes, (byte) 0);
                        }
                    }
                }
            }
            default -> {
                // Unknown subService protobuf type: ignore cleanly.
            }
        }
    }

    private void enqueueDaemonAllowlistSync(StepOutput out) {
        out.protobufs.add(new ProtobufToSend(
                IdsApplicationRoute.WATCH_CONNECTIVITY_SERVICE,
                WatchConnectivityProtoCodec.TYPE_INSTALLED_APPS_UPDATED,
                new WatchConnectivityProtoCodec.InstalledAppsChanged(
                        WatchConnectivityProtoCodec.PROTOCOL_VERSION).encode(),
                false,
                false,
                null,
                0L,
                null,
                null));
        enqueueCompanionClientsInformation(out);
    }

    private void enqueueCompanionClientsInformation(StepOutput out) {
        try (WatchConnectivityProtoCodec.DaemonClientsInformation info =
                     WatchConnectivityProtoCodec.DaemonClientsInformation.forClients(
                             WatchConnectivityProtoCodec.PROTOCOL_VERSION,
                             new ArrayList<>(allowlist))) {
            out.protobufs.add(new ProtobufToSend(
                    IdsApplicationRoute.WATCH_CONNECTIVITY_SERVICE,
                    WatchConnectivityProtoCodec.TYPE_DAEMONS_CLIENTS_INFORMATION,
                    info.encode(),
                    false,
                    false,
                    null,
                    0L,
                    null,
                    null));
        }
    }

    private void emitTransferFinished(StepOutput out, OutboundTransfer transfer, int errorCode, long nowWallMs) {
        out.events.add(new WatchConnectivityCodec.Event(
                WatchConnectivityCodec.VERSION,
                pairId,
                epoch,
                UUID.randomUUID().toString(),
                transfer.communicationId,
                "transferFinished",
                transfer.transferId,
                null,
                null,
                null,
                null,
                null,
                transfer.sender.wireFileName(),
                null,
                null,
                errorCode,
                clampEpochMs(nowWallMs)));
    }

    private boolean recordDiscoveredApp(String topic, long nowWallMs) {
        if (!IdsApplicationRoute.isValidWatchConnectivitySubService(topic)
                || allowlist.contains(topic)
                || discoveredApps.contains(topic)
                || discoveredApps.size() >= WatchConnectivityCodec.MAX_DISCOVERED) {
            return false;
        }
        discoveredApps.add(topic);
        bumpRevision(nowWallMs);
        return true;
    }

    private void bumpRevision(long nowWallMs) {
        revision++;
        observedAtMs = clampEpochMs(nowWallMs);
    }

    static String normalizeTransferIdentifier(String transferId, String fallbackMessageUuid) {
        if (transferId == null || transferId.isEmpty()) {
            return null;
        }
        if (WatchConnectivityCodec.isSafeToken(transferId, 128)) {
            return transferId;
        }
        if (fallbackMessageUuid != null && WatchConnectivityCodec.isCanonicalUuid(fallbackMessageUuid)) {
            return fallbackMessageUuid;
        }
        StringBuilder clean = new StringBuilder(Math.min(transferId.length(), 128));
        for (int i = 0; i < transferId.length() && clean.length() < 128; i++) {
            char c = transferId.charAt(i);
            if (!(c < 0x20 || (c >= 0x7f && c <= 0x9f))) {
                clean.append(c);
            }
        }
        if (clean.length() > 0 && Character.isHighSurrogate(clean.charAt(clean.length() - 1))) {
            clean.deleteCharAt(clean.length() - 1);
        }
        return clean.length() == 0 ? null : clean.toString();
    }

    private Path writePrivateResourceFile(String relativeFileName, byte[] contents) throws IOException {
        Path parentRoot = resourceDir.getParent();
        if (parentRoot != null && !Files.exists(parentRoot, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(parentRoot.getParent() != null ? parentRoot.getParent() : parentRoot);
            DurableFileIo.createPrivateDirectory(parentRoot);
        }
        if (!Files.exists(resourceDir, LinkOption.NOFOLLOW_LINKS)) {
            DurableFileIo.createPrivateDirectory(resourceDir);
        }
        Path tmp = resourceDir.resolve(relativeFileName + ".tmp");
        Path dest = resourceDir.resolve(relativeFileName);
        IdsResourceTransferStore.deleteFileWindowsSafe(tmp);
        DurableFileIo.createPrivateFile(tmp);
        boolean moved = false;
        try {
            try (OutputStream os = Files.newOutputStream(tmp)) {
                os.write(contents);
                os.flush();
            }
            DurableFileIo.atomicMove(tmp, dest, true);
            DurableFileIo.syncDirectory(resourceDir);
            moved = true;
            return dest;
        } finally {
            if (!moved) {
                IdsResourceTransferStore.deleteFileWindowsSafe(tmp);
            }
        }
    }

    private Path resolveInsideResourceDir(String relativePath) {
        if (!WatchConnectivityCodec.isSafeRelativeResourcePath(relativePath)) {
            throw new IllegalArgumentException("Unsafe WC resource path");
        }
        Path resolved = resourceDir.resolve(relativePath).normalize();
        if (!resolved.startsWith(resourceDir.normalize())) {
            throw new IllegalArgumentException("WC resource path escapes pair directory");
        }
        return resolved;
    }

    static Path resolveSafeStagedFile(Path stagingDir, String fileName, long maxBytes) throws IOException {
        if (stagingDir == null || fileName == null || fileName.isEmpty()
                || fileName.indexOf('/') >= 0 || fileName.indexOf('\\') >= 0 || fileName.contains("..")) {
            throw new IllegalArgumentException("Invalid WC staged filename");
        }
        if (Files.isSymbolicLink(stagingDir) || !Files.isDirectory(stagingDir, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("WC staging directory is absent or invalid");
        }
        Path candidate = stagingDir.resolve(fileName);
        if (Files.isSymbolicLink(candidate) || !Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("WC staged file is absent or not a regular file");
        }
        Path realDir = stagingDir.toRealPath();
        Path realFile = candidate.toRealPath();
        if (!realDir.equals(realFile.getParent())) {
            throw new IOException("WC staged file escapes staging directory");
        }
        long size = Files.size(realFile);
        if (size < 0L || size > maxBytes) {
            throw new IOException("WC staged file size out of bounds");
        }
        return realFile;
    }

    private static byte[] decodeRequiredBase64(String b64, int maxRawBytes) {
        if (b64 == null) {
            throw new IllegalArgumentException("Missing base64 payload");
        }
        if (b64.isEmpty()) {
            return new byte[0];
        }
        byte[] decoded = java.util.Base64.getDecoder().decode(b64);
        if (decoded.length > maxRawBytes) {
            Arrays.fill(decoded, (byte) 0);
            throw new IllegalArgumentException("Decoded base64 payload exceeds limit");
        }
        return decoded;
    }

    private static byte[] readFileBytesBounded(Path file, int maxBytes) throws IOException {
        byte[] bytes;
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            bytes = in.readNBytes(maxBytes + 1);
        }
        if (bytes.length > maxBytes) {
            Arrays.fill(bytes, (byte) 0);
            throw new IOException("File exceeds maximum read size");
        }
        return bytes;
    }

    static String computeFileSha256(Path file, long maxBytes) throws IOException {
        MessageDigest digest = newSha256();
        byte[] buf = new byte[64 * 1024];
        long total = 0L;
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException("File exceeded max bytes while hashing");
                }
                if (n > 0) {
                    digest.update(buf, 0, n);
                }
            }
        } finally {
            Arrays.fill(buf, (byte) 0);
        }
        return toLowerHex(digest.digest());
    }

    static String computeBytesSha256(byte[] data) {
        return toLowerHex(newSha256().digest(data));
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    private static String toLowerHex(byte[] bytes) {
        char[] hex = new char[bytes.length * 2];
        char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xff;
            hex[i * 2] = digits[v >>> 4];
            hex[i * 2 + 1] = digits[v & 0x0f];
        }
        return new String(hex);
    }

    private static long clampEpochMs(long ms) {
        return Math.max(0L, Math.min(ms, WatchConnectivityCodec.MAX_EPOCH_MS));
    }

    private void requireUsable() {
        if (destroyed) {
            throw new IllegalStateException("WatchConnectivitySession is destroyed");
        }
    }
}
