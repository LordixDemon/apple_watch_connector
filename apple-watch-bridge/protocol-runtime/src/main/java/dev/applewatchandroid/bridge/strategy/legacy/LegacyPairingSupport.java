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

        // 2026-12-03: a real iPhone negotiates and opens BT_CL's `wp.nearby` service *before*
        // SMP pairing starts (captured on Watch5,11 21S651 + iPhone 11). Note: sysdiagnose proof
        // later established that the iPhone host registers all BT_CL services itself via
        // REMOTE_SERVICES / SERVICE_ADDED and the Watch never initiates service discovery (it only
        // replies COMMON_SERVICES). Still, mirroring `wp.nearby` pre-SMP is benign and matches
        // the capture timeline; we also do a quick non-blocking poll to log any Watch hello PDU.
        // created here and reused (not re-exchanging VERSION_INFO) for the post-SMP negotiation
        // below, matching the real capture's single BT_CL signaling session for the whole
        // connection. Best-effort: if the Watch doesn't cooperate, log and continue to SMP exactly
        // as before this change -- this step must never be able to make pairing worse.
        BtClControlPlane btcl = new BtClControlPlane(ctx.mux());
        boolean btClVersionExchanged = false;
        // Gated on strategyId (not offerTerminusLink): this is the real iPhone's observed S3
        // pre-SMP behavior specifically, independent of which service S3 goes on to negotiate
        // post-SMP (-Dwatch.s3.offerIds flips that choice without touching this step). S1/S2's
        // own, separately-implemented pre-SMP behavior is left untouched.
        if (strategyId == PairingStrategyId.DIRECT_IPSEC_S3) {
            try {
                btcl.exchangeVersion(ctx.btClTimeoutMs());
                btClVersionExchanged = true;
                List<Integer> preSmpCommon = btcl.negotiateServices(
                        List.of(BridgeCoreCodecs.wpNearbyService()), ctx.btClTimeoutMs());
                if (preSmpCommon.contains(BridgeCoreCodecs.WP_NEARBY_SERVICE_ID)) {
                    btcl.openChannel(
                            BridgeCoreCodecs.WP_NEARBY_SERVICE_ID,
                            BridgeCoreCodecs.WP_NEARBY_LOCAL_CID,
                            false,
                            ctx.btClTimeoutMs());
                    byte[] wpHello = ctx.mux().pollDynamicCidPdu(
                            BridgeCoreCodecs.WP_NEARBY_LOCAL_CID, 150L, "BT_CL wp.nearby hello");
                    if (wpHello != null) {
                        Arrays.fill(wpHello, (byte) 0);
                        ctx.ui().log("[EXPERIMENTAL LEGACY] BT_CL wp.nearby Watch hello RX: len=" + wpHello.length);
                    }
                    ctx.ui().log("[EXPERIMENTAL LEGACY] BT_CL wp.nearby PASS (pre-SMP, iPhone-mirrored)");
                } else {
                    ctx.ui().log("[EXPERIMENTAL LEGACY] BT_CL wp.nearby not in common=" + preSmpCommon);
                }
            } catch (Exception preSmpBtClFailure) {
                String reason = preSmpBtClFailure.getMessage();
                ctx.ui().log("[EXPERIMENTAL LEGACY] BT_CL wp.nearby (pre-SMP) failed, continuing to SMP: "
                        + (reason != null ? reason : preSmpBtClFailure.getClass().getSimpleName()));
            }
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

            if (!btClVersionExchanged) {
                btcl.exchangeVersion(ctx.btClTimeoutMs());
            }

            List<BridgeCoreCodecs.BtClService> offered = offerTerminusLink
                    ? List.of(
                            BridgeCoreCodecs.terminusLinkService(),
                            BridgeCoreCodecs.terminusPairingService(),
                            BridgeCoreCodecs.idsBtLinkService())
                    : List.of(BridgeCoreCodecs.idsBtLinkService());
            List<Integer> common = btcl.negotiateServices(offered, ctx.btClTimeoutMs());

            IdsLinkKind negotiatedKind = initialLinkKind;
            String terminusReconciled = null;
            String terminusRole = null;
            boolean idsLinkOpened = false;
            int idsFrames = 0;

            if (offerTerminusLink && common.contains(BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID)) {
                negotiatedKind = IdsLinkKind.DIRECT_IPSEC_OOBK;
                BtClControlPlane.OpenedChannel ch = btcl.openChannel(
                        BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID,
                        BridgeCoreCodecs.TERMINUS_LINK_LOCAL_CID,
                        false,
                        ctx.btClTimeoutMs());
                idsLinkOpened = true;
                LegacyOobkIkeHandshake.PreludeOutcome prelude =
                        LegacyOobkIkeHandshake.runFreshPrelude(ctx, ch, bond);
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
                idsFrames = runIdsBtLinkSession(ctx, ch, persistedRecord, false);
            } else {
                ctx.ui().log("[EXPERIMENTAL LEGACY] Watch accepted neither terminusLink nor com.apple.ids; common=" + common);
            }

            String summary = String.format(
                    Locale.US,
                    "strategy=S%d link=%s sc=%s bondPersisted=%s sessionPersisted=%s idsOpen=%s idsFrames=%d",
                    strategyId.wireId(), negotiatedKind, bond.secureConnections(),
                    bond.bondPersisted(), sessionPersisted, idsLinkOpened, idsFrames);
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
                    summary);
        } finally {
            if (persistedRecord != null) {
                persistedRecord.destroy();
            }
        }
    }

    static int runIdsBtLinkSession(
            StrategySessionContext ctx,
            BtClControlPlane.OpenedChannel channel,
            PairingSessionRecord baseRecord,
            boolean reconnectMode) throws Exception {
        long startMs = BridgeClock.elapsedRealtime();
        long initialDeadline = startMs + Math.max(ctx.postSmpWindowMs(), 1_000L);
        boolean liveHoldMode = ctx.postSmpWindowMs() >= StrategySessionContext.DEFAULT_POST_SMP_WINDOW_MS;
        int frames = 0;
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
            while (link.isOpen()) {
                ctx.transport().checkStop();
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
                    ctx.ui().log("[EXPERIMENTAL LEGACY] IDSBTLink link ended: " + disconnectOrLinkLoss.getMessage());
                    break;
                }

                now = BridgeClock.elapsedRealtime();
                boolean linkLost = false;
                if (frame != null) {
                    frames++;
                    try (IdsUtunSession.StepResult step = utun.acceptIdsBtLinkPayload(frame, now)) {
                        logUtunEvents(ctx, utun, step.events());
                        try {
                            sendUtunOutbound(link, step.outboundPayloads());
                        } catch (HostException sendDisconnect) {
                            ctx.ui().log("[EXPERIMENTAL LEGACY] IDSBTLink TX ended: " + sendDisconnect.getMessage());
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
                            sendUtunOutbound(link, timerStep.outboundPayloads());
                        } catch (HostException sendDisconnect) {
                            ctx.ui().log("[EXPERIMENTAL LEGACY] IDSBTLink timer TX ended: " + sendDisconnect.getMessage());
                            linkLost = true;
                        }
                    }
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
            ctx.ui().log(String.format(
                    Locale.US,
                    "[EXPERIMENTAL LEGACY] IDSBTLink RX SUMMARY: frames=%d fcs=%s checksumFlagged=%s %s; payload bytes logged=false.",
                    frames, link.fcsEnabled(), link.checksumFlagSeen(), utun.diagnosticSummary()));
        } finally {
            if (localBtAddr != null) {
                Arrays.fill(localBtAddr, (byte) 0);
            }
            if (ownsWorkingRecord && workingRecord != null) {
                workingRecord.destroy();
            }
        }
        return frames;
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
                        ctx.ui().log("WATCH_SETUP_PHASE_V1:CONFIGURING");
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
            for (int i = 0; i < 6; i++) {
                char c = digits[i];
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
