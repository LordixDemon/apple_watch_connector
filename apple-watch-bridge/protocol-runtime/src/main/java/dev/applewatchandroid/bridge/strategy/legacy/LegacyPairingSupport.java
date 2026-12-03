package dev.applewatchandroid.bridge.strategy.legacy;

import dev.applewatchandroid.bridge.BluetoothLocalIdentity;
import dev.applewatchandroid.bridge.BridgeClock;
import dev.applewatchandroid.bridge.BridgeCoreCodecs;
import dev.applewatchandroid.bridge.HostException;
import dev.applewatchandroid.bridge.IdsControlChannelCodec;
import dev.applewatchandroid.bridge.IdsUtunSession;
import dev.applewatchandroid.bridge.PairingSessionRecord;
import dev.applewatchandroid.bridge.spi.IdsLinkKind;
import dev.applewatchandroid.bridge.spi.PairingStrategyId;
import dev.applewatchandroid.bridge.strategy.PairingOutcome;
import dev.applewatchandroid.bridge.strategy.StrategySessionContext;
import dev.applewatchandroid.bridge.transport.BtClControlPlane;
import dev.applewatchandroid.bridge.transport.IdsBtLinkTransport;
import dev.applewatchandroid.bridge.transport.SmpAuthMode;
import dev.applewatchandroid.bridge.transport.SmpBondResult;
import dev.applewatchandroid.bridge.transport.SmpEngine;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Shared modular pairing coordinator for legacy Apple Watch Strategies 1, 2, and 3:
 * optional GATT {@code NANO} write -> unified {@link SmpEngine} (capturing {@code SC=0}
 * {@code EDIV}/{@code Rand}) -> fail-closed {@code AWB1} bond + {@code AWP2} session persistence
 * -> {@link BtClControlPlane} -> {@link IdsBtLinkTransport} or {@link LegacyOobkIkeHandshake}.
 */
public final class LegacyPairingSupport {
    private static final long ACTIVE_TRAFFIC_DEADLINE_EXTENSION_MS = 10_000L;
    private static final long MAX_BRINGUP_DEADLINE_MS = 60_000L;
    private static final long ERTM_KEEPALIVE_POLL_INTERVAL_MS = 3_000L;

    record IdsBtLinkSessionSummary(
            int frames,
            boolean controlTcpEstablished,
            boolean peerHelloReceived,
            boolean bareLegacyHelloOnly,
            int readyDataLanes,
            String nanoRegistryProbeStatus,
            boolean watchPropertiesReceived,
            String diagnosticSummary) {}

    private LegacyPairingSupport() {
    }

    public static PairingOutcome runLegacyPair(
            StrategySessionContext ctx,
            PairingStrategyId strategyId,
            boolean performGattNanoWrite,
            boolean offerTerminusLink) throws Exception {
        ctx.transport().checkStop();
        if (performGattNanoWrite) {
            LegacyNanoControlHandshake.execute(ctx, strategyId);
        } else {
            ctx.ui().log("[EXPERIMENTAL LEGACY] Strategy " + strategyId.wireId()
                    + " skips GATT NANO control write; proceeding directly to BLE SMP.");
        }

        byte[] opticalKey = ctx.copyOpticalOobKey16();
        SmpAuthMode authMode = opticalKey != null
                ? new SmpAuthMode.LeScOob(opticalKey)
                : new SmpAuthMode.LeScPasskey();
        if (opticalKey != null) {
            Arrays.fill(opticalKey, (byte) 0);
        }

        SmpEngine smpEngine = new SmpEngine(ctx.mux(), ctx.random());
        boolean sessionPersisted = false;
        PairingSessionRecord persistedRecord = null;
        try (authMode;
             SmpBondResult bond = smpEngine.pair(
                     authMode,
                     timeoutMs -> readSixDigitPasskey(ctx, timeoutMs),
                     (code, timeoutMs) -> ctx.ui().confirmNumericComparison(code, timeoutMs),
                     (bondRecord, sc, ediv, rand) -> ctx.persistence().persistBondSecretOrFail(bondRecord),
                     ctx.smpResponseTimeoutMs(),
                     ctx.pinInputTimeoutMs())) {

            IdsLinkKind initialLinkKind = offerTerminusLink
                    ? IdsLinkKind.DIRECT_IPSEC_OOBK
                    : IdsLinkKind.IDS_BT_LINK;
            persistedRecord = buildAndPersistLegacySessionRecord(ctx, strategyId, initialLinkKind, bond);
            sessionPersisted = persistedRecord != null;

            BtClControlPlane btcl = new BtClControlPlane(ctx.mux());
            btcl.exchangeVersion(ctx.btClTimeoutMs());

            List<BridgeCoreCodecs.BtClService> offered = offerTerminusLink
                    ? List.of(BridgeCoreCodecs.terminusLinkService(), BridgeCoreCodecs.idsBtLinkService())
                    : List.of(BridgeCoreCodecs.idsBtLinkService());
            List<Integer> common = btcl.negotiateServices(offered, ctx.btClTimeoutMs());

            IdsLinkKind negotiatedKind = initialLinkKind;
            String terminusReconciled = null;
            String terminusRole = null;
            boolean idsLinkOpened = false;
            int idsFrames = 0;
            String nanoRegistryProbeStatus = null;
            boolean watchPropertiesObserved = false;

            if (offerTerminusLink && common.contains(BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID)) {
                negotiatedKind = IdsLinkKind.DIRECT_IPSEC_OOBK;
                BtClControlPlane.OpenedChannel ch = btcl.openChannel(
                        BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID,
                        BridgeCoreCodecs.TERMINUS_LINK_LOCAL_CID,
                        false,
                        ctx.btClTimeoutMs());
                idsLinkOpened = true;
                LegacyOobkIkeHandshake.PreludeOutcome prelude =
                        LegacyOobkIkeHandshake.runFreshPrelude(ctx, ch);
                terminusReconciled = prelude.reconciledStateName();
                terminusRole = prelude.localRole();
            } else if (common.contains(BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID)) {
                negotiatedKind = IdsLinkKind.IDS_BT_LINK;
                if (persistedRecord != null && negotiatedKind != initialLinkKind) {
                    PairingSessionRecord updated = buildAndPersistLegacySessionRecord(
                            ctx, strategyId, negotiatedKind, bond);
                    if (updated != null) {
                        persistedRecord.destroy();
                        persistedRecord = updated;
                    }
                }
                BtClControlPlane.OpenedChannel ch = btcl.openChannel(
                        BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID,
                        BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID,
                        false,
                        ctx.btClTimeoutMs());
                idsLinkOpened = true;
                IdsBtLinkSessionSummary idsSummary =
                        runIdsBtLinkSession(ctx, btcl, ch, persistedRecord, false);
                idsFrames = idsSummary.frames();
                nanoRegistryProbeStatus = idsSummary.nanoRegistryProbeStatus();
                watchPropertiesObserved = idsSummary.watchPropertiesReceived();
            } else {
                ctx.ui().log("[EXPERIMENTAL LEGACY] Watch accepted neither terminusLink nor com.apple.ids; common=" + common);
            }

            String summary = String.format(
                    Locale.US,
                    "strategy=S%d link=%s sc=%s bondPersisted=%s sessionPersisted=%s idsOpen=%s idsFrames=%d nrProbe=%s watchProps=%s",
                    strategyId.wireId(), negotiatedKind, bond.secureConnections(),
                    bond.bondPersisted(), sessionPersisted, idsLinkOpened, idsFrames,
                    nanoRegistryProbeStatus != null ? nanoRegistryProbeStatus : "NOT_STARTED",
                    watchPropertiesObserved);
            ctx.ui().log("[EXPERIMENTAL LEGACY] STRATEGY COMPLETE: " + summary + "; secrets logged=false.");
            return new PairingOutcome(
                    strategyId,
                    negotiatedKind,
                    bond.secureConnections(),
                    bond.bondPersisted(),
                    sessionPersisted,
                    idsLinkOpened,
                    idsFrames,
                    terminusReconciled,
                    terminusRole,
                    common,
                    summary,
                    nanoRegistryProbeStatus,
                    watchPropertiesObserved);
        } finally {
            if (persistedRecord != null) {
                persistedRecord.destroy();
            }
        }
    }

    static IdsBtLinkSessionSummary runIdsBtLinkSession(
            StrategySessionContext ctx,
            BtClControlPlane btcl,
            BtClControlPlane.OpenedChannel channel,
            PairingSessionRecord baseRecord,
            boolean reconnectMode) throws Exception {
        long startMs = BridgeClock.elapsedRealtime();
        long initialDeadline = startMs + Math.max(ctx.postSmpWindowMs(), 1_000L);
        long maxBringUpDeadline = startMs + Math.max(ctx.postSmpWindowMs(), MAX_BRINGUP_DEADLINE_MS);
        boolean liveHoldMode = ctx.postSmpWindowMs() >= StrategySessionContext.DEFAULT_POST_SMP_WINDOW_MS;
        long lastErtmPollMs = startMs;
        int frames = 0;
        String lastReportedProbe = null;
        boolean lastReportedProps = false;
        UUID localIdsUuid;
        try {
            localIdsUuid = UUID.fromString(ctx.localIdsDeviceUuid());
        } catch (IllegalArgumentException ignored) {
            localIdsUuid = UUID.randomUUID();
        }
        BluetoothLocalIdentity identity = ctx.transport().localIdentity();
        byte[] localBtAddr = identity != null ? identity.address() : null;
        PairingSessionRecord workingRecord = baseRecord;
        boolean ownsWorkingRecord = false;
        boolean persistedControlReady = false;
        boolean persistedDataReady = false;
        boolean persistedProperties = false;
        try (IdsBtLinkTransport link = new IdsBtLinkTransport(ctx.mux(), channel);
             IdsUtunSession utun = IdsUtunSession.create(
                     ctx.random(), localIdsUuid, localBtAddr, reconnectMode, startMs)) {
            if (reconnectMode) {
                ctx.ui().log(String.format(
                        Locale.US,
                        "[EXPERIMENTAL LEGACY] IDSBTLink REOPENED: strategy=S%d localCID=0x%04X remoteCID=0x%04X fcs=%s.",
                        ctx.requestedStrategy().wireId(),
                        channel.localCid(),
                        channel.remoteCid(),
                        channel.fcs()));
            }
            try {
                while (link.isOpen()) {
                    ctx.transport().checkStop();
                    if (btcl != null) {
                        try {
                            btcl.servicePendingSideChannel();
                        } catch (HostException sideChannelEnd) {
                            ctx.ui().log("[EXPERIMENTAL LEGACY] BT_CL side-channel ended: "
                                    + sideChannelEnd.getMessage());
                            break;
                        }
                    }
                    long now = BridgeClock.elapsedRealtime();
                    long pollBudget = 100L;
                    if (!utun.controlTcpEstablished() || !liveHoldMode) {
                        long remaining = initialDeadline - now;
                        if (remaining <= 0) {
                            break;
                        }
                        pollBudget = Math.min(pollBudget, remaining);
                    }

                    byte[] frame = null;
                    try {
                        frame = link.pollControlFrame(pollBudget);
                    } catch (HostException disconnectOrLinkLoss) {
                        ctx.ui().log("[EXPERIMENTAL LEGACY] IDSBTLink link ended: "
                                + disconnectOrLinkLoss.getMessage());
                        break;
                    }

                    now = BridgeClock.elapsedRealtime();
                    boolean linkLost = false;
                    if (frame != null) {
                        frames++;
                        lastErtmPollMs = now;
                        if (liveHoldMode && !utun.controlTcpEstablished()) {
                            initialDeadline = Math.min(
                                    maxBringUpDeadline,
                                    Math.max(initialDeadline, now + ACTIVE_TRAFFIC_DEADLINE_EXTENSION_MS));
                        }
                        try (IdsUtunSession.StepResult step = utun.acceptIdsBtLinkPayload(frame, now)) {
                            logUtunEvents(ctx, utun, step.events());
                            try {
                                List<byte[]> out = step.outboundPayloads();
                                if (!out.isEmpty()) {
                                    lastErtmPollMs = now;
                                }
                                sendUtunOutbound(link, out);
                            } catch (HostException sendDisconnect) {
                                ctx.ui().log("[EXPERIMENTAL LEGACY] IDSBTLink TX ended: "
                                        + sendDisconnect.getMessage());
                                linkLost = true;
                            }
                        } finally {
                            Arrays.fill(frame, (byte) 0);
                        }
                    }

                    if (!linkLost) {
                        try (IdsUtunSession.StepResult timerStep = utun.pollTimers(now)) {
                            logUtunEvents(ctx, utun, timerStep.events());
                            try {
                                List<byte[]> out = timerStep.outboundPayloads();
                                if (!out.isEmpty()) {
                                    lastErtmPollMs = now;
                                }
                                sendUtunOutbound(link, out);
                            } catch (HostException sendDisconnect) {
                                ctx.ui().log("[EXPERIMENTAL LEGACY] IDSBTLink timer TX ended: "
                                        + sendDisconnect.getMessage());
                                linkLost = true;
                            }
                        }
                    }

                    if (!linkLost
                            && liveHoldMode
                            && !utun.bareLegacyHelloOnly()
                            && (frames > 0 || link.framesSent() > 0)
                            && (now - lastErtmPollMs) >= ERTM_KEEPALIVE_POLL_INTERVAL_MS) {
                        lastErtmPollMs = now;
                        try {
                            link.sendKeepAlivePoll();
                        } catch (HostException pollDisconnect) {
                            ctx.ui().log("[EXPERIMENTAL LEGACY] IDSBTLink keepalive ended: "
                                    + pollDisconnect.getMessage());
                            linkLost = true;
                        }
                    }

                    String probeNow = utun.reachabilityProbeStatus();
                    boolean propsNow = utun.watchPropertiesReceived();
                    if (!probeNow.equals(lastReportedProbe) || propsNow != lastReportedProps) {
                        lastReportedProbe = probeNow;
                        lastReportedProps = propsNow;
                        ctx.ui().reportLegacyIdsStatus(probeNow, propsNow);
                    }

                    // Persist observed peer metadata & progress checkpoints fail-safely.
                    if (workingRecord != null && !persistedControlReady && utun.peerHello() != null) {
                        persistedControlReady = true;
                        PairingSessionRecord next = persistLegacyProgressIfAllowed(
                                ctx,
                                workingRecord,
                                PairingSessionRecord.DurableState.IDS_CONTROL_READY,
                                utun.observedWatchProductType(),
                                utun.observedWatchBuildVersion());
                        if (next != null) {
                            if (ownsWorkingRecord) {
                                workingRecord.destroy();
                            }
                            workingRecord = next;
                            ownsWorkingRecord = true;
                        }
                    }
                    if (workingRecord != null && !persistedDataReady && utun.readyDataLaneCount() > 0) {
                        persistedDataReady = true;
                        PairingSessionRecord next = persistLegacyProgressIfAllowed(
                                ctx,
                                workingRecord,
                                PairingSessionRecord.DurableState.IDS_DATA_READY,
                                utun.observedWatchProductType(),
                                utun.observedWatchBuildVersion());
                        if (next != null) {
                            if (ownsWorkingRecord) {
                                workingRecord.destroy();
                            }
                            workingRecord = next;
                            ownsWorkingRecord = true;
                        }
                    }
                    if (workingRecord != null && !persistedProperties && utun.watchPropertiesReceived()) {
                        persistedProperties = true;
                        PairingSessionRecord next = persistLegacyProgressIfAllowed(
                                ctx,
                                workingRecord,
                                PairingSessionRecord.DurableState.INITIAL_PROPERTIES_RECEIVED,
                                utun.observedWatchProductType(),
                                utun.observedWatchBuildVersion());
                        if (next != null) {
                            if (ownsWorkingRecord) {
                                workingRecord.destroy();
                            }
                            workingRecord = next;
                            ownsWorkingRecord = true;
                        }
                    }

                    // Synthetic / bare watchOS 1 Hello peers do not speak UTun TCP: exit promptly.
                    if (linkLost || utun.bareLegacyHelloOnly()) {
                        break;
                    }
                }
                return new IdsBtLinkSessionSummary(
                        frames,
                        utun.controlTcpEstablished(),
                        utun.peerHello() != null,
                        utun.bareLegacyHelloOnly(),
                        utun.readyDataLaneCount(),
                        utun.reachabilityProbeStatus(),
                        utun.watchPropertiesReceived(),
                        utun.diagnosticSummary());
            } finally {
                ctx.ui().reportLegacyIdsStatus(utun.reachabilityProbeStatus(), utun.watchPropertiesReceived());
                ctx.ui().log(String.format(
                        Locale.US,
                        "[EXPERIMENTAL LEGACY] IDSBTLink RX SUMMARY: frames=%d fcs=%s checksumFlagged=%s %s; payload bytes logged=false.",
                        frames, link.fcsEnabled(), link.checksumFlagSeen(), utun.diagnosticSummary()));
            }
        } finally {
            if (localBtAddr != null) {
                Arrays.fill(localBtAddr, (byte) 0);
            }
            if (ownsWorkingRecord && workingRecord != null) {
                workingRecord.destroy();
            }
        }
    }

    private static void sendUtunOutbound(IdsBtLinkTransport link, List<byte[]> payloads) throws Exception {
        for (byte[] payload : payloads) {
            try {
                if (link.isOpen()) {
                    link.sendControlFrame(payload);
                }
            } finally {
                Arrays.fill(payload, (byte) 0);
            }
        }
    }

    private static void logUtunEvents(
            StrategySessionContext ctx,
            IdsUtunSession utun,
            List<IdsUtunSession.Event> events) {
        for (IdsUtunSession.Event event : events) {
            switch (event.kind()) {
                case PEER_HELLO_RECEIVED -> {
                    IdsControlChannelCodec.HelloMessage hello = utun.peerHello();
                    if (hello != null) {
                        ctx.ui().log(String.format(
                                Locale.US,
                                "[EXPERIMENTAL LEGACY] IDSBTLink HELLO RX: product=%s version=%s build=%s model=%s "
                                        + "ctrlVer=%s pairingProto=%d compat=%d..%d; payload bytes logged=false.",
                                hello.productName, hello.productVersion, hello.productBuildVersion,
                                hello.model, hello.controlChannelVersion, hello.pairingProtocolVersion,
                                hello.minCompatibilityVersion, hello.maxCompatibilityVersion));
                    }
                    if (!utun.bareLegacyHelloOnly()) {
                        ctx.ui().emitSetupPhase("CONFIGURING");
                        ctx.ui().log("[EXPERIMENTAL LEGACY] IDSBTLink CONTROL READY: " + event.summary());
                    }
                }
                case CONTROL_TCP_ESTABLISHED ->
                        ctx.ui().log("[EXPERIMENTAL LEGACY] IDSBTLink UTUN TCP 1024 ESTABLISHED: " + event.summary());
                case DATA_CHANNEL_READY ->
                        ctx.ui().log("[EXPERIMENTAL LEGACY] IDSBTLink DATA CHANNEL READY: " + event.summary());
                case NANOREGISTRY_PROBE_UPDATED ->
                        ctx.ui().log("[EXPERIMENTAL LEGACY] NANOREGISTRY PROBE: " + event.summary());
                case NANOREGISTRY_WATCH_PROPERTIES_RX ->
                        ctx.ui().log("[EXPERIMENTAL LEGACY] NANOREGISTRY WATCH PROPERTIES RX: "
                                + event.summary() + "; secrets logged=false.");
                default ->
                        ctx.ui().log("[EXPERIMENTAL LEGACY] IDSBTLink " + event.kind() + ": " + event.summary());
            }
        }
    }

    private static PairingSessionRecord persistLegacyProgressIfAllowed(
            StrategySessionContext ctx,
            PairingSessionRecord current,
            PairingSessionRecord.DurableState targetState,
            String observedProductType,
            String observedBuildVersion) {
        if (current == null || !current.isLegacyStrategy()) {
            return null;
        }
        PairingSessionRecord.DurableState nextState =
                current.state().ordinal() >= targetState.ordinal() ? current.state() : targetState;
        PairingSessionRecord updated = null;
        try {
            updated = current.withLegacyProgress(
                    nextState,
                    IdsLinkKind.IDS_BT_LINK,
                    observedProductType,
                    observedBuildVersion,
                    null);
            ctx.persistence().persistPairingSessionOrFail(updated);
            PairingSessionRecord retained = updated;
            updated = null;
            return retained;
        } catch (Exception bestEffort) {
            ctx.ui().log("[EXPERIMENTAL LEGACY] Legacy progress checkpoint skipped: " + bestEffort.getMessage());
            return null;
        } finally {
            if (updated != null) {
                updated.destroy();
            }
        }
    }

    private static PairingSessionRecord buildAndPersistLegacySessionRecord(
            StrategySessionContext ctx,
            PairingStrategyId strategyId,
            IdsLinkKind linkKind,
            SmpBondResult bond) throws Exception {
        byte[] bondBytes = bond.bondSecretRecord();
        if (bondBytes == null) {
            return null;
        }
        byte[] rand = bond.rand();
        UUID gen = UUID.randomUUID();
        byte[] generationUuid = ByteBuffer.allocate(16)
                .putLong(gen.getMostSignificantBits())
                .putLong(gen.getLeastSignificantBits())
                .array();
        PairingSessionRecord record = null;
        try {
            record = PairingSessionRecord.createLegacyBonded(
                    generationUuid,
                    strategyId,
                    linkKind,
                    bondBytes,
                    bond.secureConnections(),
                    bond.ediv(),
                    rand,
                    "Apple Watch (Legacy S" + strategyId.wireId() + ")",
                    ctx.watchOsVersion() != null && !ctx.watchOsVersion().isBlank()
                            ? ctx.watchOsVersion() : strategyId.watchOsRange(),
                    ctx.productType(),
                    ctx.bluetoothCbUuid(),
                    ctx.nrUuid(),
                    ctx.localIdsDeviceUuid(),
                    null);
            ctx.persistence().persistPairingSessionOrFail(record);
            PairingSessionRecord retained = record;
            record = null;
            return retained;
        } finally {
            Arrays.fill(bondBytes, (byte) 0);
            Arrays.fill(rand, (byte) 0);
            Arrays.fill(generationUuid, (byte) 0);
            if (record != null) {
                record.destroy();
            }
        }
    }

    private static int readSixDigitPasskey(StrategySessionContext ctx, long timeoutMs) throws Exception {
        char[] digits = ctx.ui().awaitSixDigitPin(timeoutMs);
        if (digits == null || digits.length != 6) {
            if (digits != null) {
                Arrays.fill(digits, '\0');
            }
            throw new HostException("Six-digit PIN input was not supplied");
        }
        try {
            int value = 0;
            for (char c : digits) {
                if (c < '0' || c > '9') {
                    throw new HostException("PIN input must contain six ASCII digits");
                }
                value = value * 10 + (c - '0');
            }
            return value;
        } finally {
            Arrays.fill(digits, '\0');
        }
    }
}
