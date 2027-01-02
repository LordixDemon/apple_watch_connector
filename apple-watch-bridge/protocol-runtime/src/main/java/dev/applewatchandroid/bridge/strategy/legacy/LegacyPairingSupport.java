package dev.applewatchandroid.bridge.strategy.legacy;

import dev.applewatchandroid.bridge.BluetoothLocalIdentity;
import dev.applewatchandroid.bridge.BridgeClock;
import dev.applewatchandroid.bridge.BridgeCoreCodecs;
import dev.applewatchandroid.bridge.HostException;
import dev.applewatchandroid.bridge.IdsControlChannelCodec;
import dev.applewatchandroid.bridge.IdsUtunSession;
import dev.applewatchandroid.bridge.LegacyActivationProxy;
import dev.applewatchandroid.bridge.LegacyIdsPeerKeysCodec;
import dev.applewatchandroid.bridge.PairingSessionRecord;
import dev.applewatchandroid.bridge.spi.IdsLinkKind;
import dev.applewatchandroid.bridge.spi.PairingStrategyId;
import dev.applewatchandroid.bridge.strategy.PairingOutcome;
import dev.applewatchandroid.bridge.strategy.StrategySessionContext;
import dev.applewatchandroid.bridge.strategy.UiPromptPort;
import dev.applewatchandroid.bridge.transport.BtClControlPlane;
import dev.applewatchandroid.bridge.transport.IdsBtLinkTransport;
import dev.applewatchandroid.bridge.transport.SmpAuthMode;
import dev.applewatchandroid.bridge.transport.SmpBondResult;
import dev.applewatchandroid.bridge.transport.SmpEngine;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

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
    private static final long ERTM_BLOCKED_POLL_INTERVAL_MS = 1_500L;
    private static final long ERTM_BLOCKED_ABORT_MS = 15_000L;
    private static final long PERSIST_IDLE_QUIET_MS = 400L;
    private static final int MAX_PENDING_UTUN_OUTBOUND = 256;
    public static final int OPERATIONAL_OUTBOUND_QUEUE_HIGH_WATER = 64;
    public static final int MAX_OPERATIONAL_OUTBOUND_PER_TICK = 8;

    public record OperationalOutboundDrainResult(
            int envelopesSent,
            int framesDrained,
            boolean deferred,
            boolean linkLost) {}

    @FunctionalInterface
    public interface OutboundFrameDrainer {
        int drain(ArrayDeque<byte[]> queue) throws Exception;
    }

    record IdsBtLinkSessionSummary(
            int frames,
            boolean controlTcpEstablished,
            boolean peerHelloReceived,
            boolean bareLegacyHelloOnly,
            int readyDataLanes,
            String nanoRegistryProbeStatus,
            boolean watchPropertiesReceived,
            String diagnosticSummary,
            boolean progressPersisted) {
        IdsBtLinkSessionSummary(
                int frames,
                boolean controlTcpEstablished,
                boolean peerHelloReceived,
                boolean bareLegacyHelloOnly,
                int readyDataLanes,
                String nanoRegistryProbeStatus,
                boolean watchPropertiesReceived,
                String diagnosticSummary) {
            this(
                    frames,
                    controlTcpEstablished,
                    peerHelloReceived,
                    bareLegacyHelloOnly,
                    readyDataLanes,
                    nanoRegistryProbeStatus,
                    watchPropertiesReceived,
                    diagnosticSummary,
                    false);
        }
    }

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
            btcl.enablePipeCapabilityReply(true);
            try {
                btcl.exchangeVersion(BridgeCoreCodecs.APPLE_IOS_BT_CL_FEATURES, ctx.btClTimeoutMs());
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
                : new SmpAuthMode.LeScPasskey(strategyId == PairingStrategyId.DIRECT_IPSEC_S3);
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
                if (strategyId == PairingStrategyId.DIRECT_IPSEC_S3) {
                    btcl.exchangeVersion(BridgeCoreCodecs.APPLE_IOS_BT_CL_FEATURES, ctx.btClTimeoutMs());
                } else {
                    btcl.exchangeVersion(ctx.btClTimeoutMs());
                }
            }
            if (strategyId == PairingStrategyId.DIRECT_IPSEC_S3) {
                btcl.sendPipeCapabilityExchange();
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
                        LegacyOobkIkeHandshake.runFreshPrelude(ctx, ch, bond);
                terminusReconciled = prelude.reconciledStateName();
                terminusRole = prelude.localRole();
            } else if (common.contains(BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID)) {
                negotiatedKind = IdsLinkKind.IDS_BT_LINK;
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

                boolean recoveredToTerminus = false;
                if (offerTerminusLink
                        && btcl.isServiceRemoved(BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID)
                        && idsSummary.frames() == 0
                        && !idsSummary.controlTcpEstablished()) {
                    ctx.ui().log("[EXPERIMENTAL LEGACY] IDSBTLink (0x0003) removed with 0 frames; waiting/renegotiating terminusLink (0x0002).");
                    List<Integer> recovered = List.of();
                    try {
                        recovered = btcl.renegotiateServiceAfterRemoval(
                                BridgeCoreCodecs.terminusLinkService(),
                                Math.min(ctx.btClTimeoutMs(), 4_000L));
                    } catch (HostException recoveryFailure) {
                        ctx.transport().checkStop();
                        ctx.ui().log("[EXPERIMENTAL LEGACY] terminusLink (0x0002) recovery after IDSBTLink removal failed: "
                                + (recoveryFailure.getMessage() != null
                                        ? recoveryFailure.getMessage()
                                        : recoveryFailure.getClass().getSimpleName()));
                    }
                    if (recovered.contains(BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID)) {
                        common = recovered;
                        negotiatedKind = IdsLinkKind.DIRECT_IPSEC_OOBK;
                        BtClControlPlane.OpenedChannel termCh = btcl.openChannel(
                                BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID,
                                BridgeCoreCodecs.TERMINUS_LINK_LOCAL_CID,
                                false,
                                ctx.btClTimeoutMs());
                        LegacyOobkIkeHandshake.PreludeOutcome prelude =
                                LegacyOobkIkeHandshake.runFreshPrelude(ctx, termCh, bond);
                        terminusReconciled = prelude.reconciledStateName();
                        terminusRole = prelude.localRole();
                        recoveredToTerminus = true;
                    }
                }
                if (!recoveredToTerminus
                        && !idsSummary.progressPersisted()
                        && persistedRecord != null
                        && negotiatedKind != initialLinkKind) {
                    PairingSessionRecord updated = buildAndPersistLegacySessionRecord(
                            ctx, strategyId, negotiatedKind, bond);
                    if (updated != null) {
                        persistedRecord.destroy();
                        persistedRecord = updated;
                    }
                }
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
        long lastBlockedPollMs = startMs;
        long lastTrafficMs = startMs;
        long txBlockedSinceMs = -1L;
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
        byte[] localIdsBundle = ctx.copyLocalIdsPublicBundle();
        PairingSessionRecord workingRecord = baseRecord;
        boolean ownsWorkingRecord = false;
        PairingSessionRecord.DurableState lastPersistedState =
                workingRecord != null ? workingRecord.state() : null;
        int pendingChallengeAttempt = 0;
        IdsUtunSession.ActivationLeg pendingChallengeLeg = null;
        boolean challengeAttached = false;
        boolean operationalMode = reconnectMode && ctx.config().isOperationalMode();
        boolean operationalReadyPublished = false;
        boolean operationalOutboundDeferred = false;
        long firstDataLaneReadyAtMs = -1L;
        boolean resumePostActivationSync = reconnectMode
                && !operationalMode
                && workingRecord != null
                && workingRecord.state() != null
                && workingRecord.state().ordinal() >= PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED.ordinal()
                && workingRecord.state().ordinal() < PairingSessionRecord.DurableState.PAIRED_SYNC_COMPLETE.ordinal();
        String expectedPeerBuild = ctx.watchOsVersion();
        byte[] savedPeerClassDKey = null;
        byte[] savedPeerClassCKey = null;
        byte[] savedPeerClassAKey = null;
        if (workingRecord != null) {
            byte[] savedExtension = workingRecord.strategyExtension();
            try (LegacyIdsPeerKeysCodec.PeerKeys savedKeys = LegacyIdsPeerKeysCodec.decodeOrNull(savedExtension)) {
                if (savedKeys != null) {
                    savedPeerClassDKey = savedKeys.copyClassDPublicKey();
                    savedPeerClassCKey = savedKeys.copyClassCPublicKey();
                    savedPeerClassAKey = savedKeys.copyClassAPublicKey();
                }
            } finally {
                if (savedExtension != null) {
                    Arrays.fill(savedExtension, (byte) 0);
                }
            }
        }
        boolean peerKeysPersisted = savedPeerClassDKey != null;
        String lastAttemptedBuildPersist = null;
        boolean expectEncryptedControl = reconnectMode
                && workingRecord != null
                && workingRecord.state() != null
                && workingRecord.state().ordinal() >= PairingSessionRecord.DurableState.IS_PAIRED_COMMITTED.ordinal();
        ArrayDeque<byte[]> pendingOutbound = new ArrayDeque<>();
        try (IdsBtLinkTransport link = new IdsBtLinkTransport(ctx.mux(), channel);
             IdsUtunSession utun = IdsUtunSession.create(
                     ctx.random(),
                     localIdsUuid,
                     localBtAddr,
                     localIdsBundle,
                     reconnectMode,
                     ctx.config().commitAuthorized(),
                     resumePostActivationSync,
                     expectedPeerBuild,
                     ctx.requestedStrategy().wireId(),
                     ctx.controlChannelCrypto(),
                     savedPeerClassDKey,
                     savedPeerClassCKey,
                     savedPeerClassAKey,
                     expectEncryptedControl,
                     startMs);
             LegacyActivationProxy activationProxy = new LegacyActivationProxy()) {
            ctx.ui().attachActivationChallenge();
            challengeAttached = true;
            if (reconnectMode) {
                ctx.ui().log(String.format(
                        Locale.US,
                        "[EXPERIMENTAL LEGACY] IDSBTLink REOPENED: strategy=S%d localCID=0x%04X remoteCID=0x%04X fcs=%s resumeSync=%s hasCtrlCrypto=%s hasPeerClassDKey=%s hasPeerClassCKey=%s hasPeerClassAKey=%s.",
                        ctx.requestedStrategy().wireId(),
                        channel.localCid(),
                        channel.remoteCid(),
                        channel.fcs(),
                        resumePostActivationSync,
                        ctx.controlChannelCrypto() != null,
                        savedPeerClassDKey != null,
                        savedPeerClassCKey != null,
                        savedPeerClassAKey != null));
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
                        if (btcl.isServiceRemoved(channel.serviceId())) {
                            ctx.ui().log(String.format(
                                    Locale.US,
                                    "[EXPERIMENTAL LEGACY] Watch removed BT_CL service 0x%04X; closing IDSBTLink cleanly.",
                                    channel.serviceId()));
                            break;
                        }
                    }
                    long now = BridgeClock.elapsedRealtime();
                    long pollBudget = (pendingOutbound.isEmpty() && !operationalOutboundDeferred) ? 100L : 25L;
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
                        lastTrafficMs = now;
                        if (liveHoldMode && !utun.controlTcpEstablished()) {
                            initialDeadline = Math.min(
                                    maxBringUpDeadline,
                                    Math.max(initialDeadline, now + ACTIVE_TRAFFIC_DEADLINE_EXTENSION_MS));
                        }
                        try (IdsUtunSession.StepResult step = utun.acceptIdsBtLinkPayload(frame, now)) {
                            logUtunEvents(ctx, utun, step.events(), operationalMode);
                            enqueueUtunOutbound(pendingOutbound, step.outboundPayloads());
                        } finally {
                            Arrays.fill(frame, (byte) 0);
                        }
                    }

                    if (!linkLost && !pendingOutbound.isEmpty()) {
                        try {
                            if (drainUtunOutbound(link, pendingOutbound) > 0) {
                                lastErtmPollMs = now;
                                lastTrafficMs = now;
                            }
                        } catch (HostException sendDisconnect) {
                            ctx.ui().log("[EXPERIMENTAL LEGACY] IDSBTLink TX ended: "
                                    + sendDisconnect.getMessage());
                            linkLost = true;
                        }
                    }

                    // Stage 3 asynchronous Albert HTTPS activation proxy + Activation Lock challenge loop.
                    if (!linkLost) {
                        IdsUtunSession.PendingActivationRequest actReq = utun.pollPendingActivationRequest();
                        if (actReq != null) {
                            try (actReq) {
                                byte[] archived = actReq.copyArchivedRequest();
                                try {
                                    activationProxy.start(
                                            actReq.generation(),
                                            actReq.attempt(),
                                            actReq.leg(),
                                            archived);
                                    ctx.ui().emitSetupPhase("ACTIVATING");
                                    ctx.ui().log(String.format(
                                            Locale.US,
                                            "[EXPERIMENTAL LEGACY] STAGE3 ALBERT HTTPS STARTED: leg=%s attempt=%d bytes=%d; servicing ERTM asynchronously.",
                                            actReq.leg(),
                                            actReq.attempt(),
                                            archived == null ? 0 : archived.length));
                                } catch (RuntimeException startFailure) {
                                    ctx.ui().log("[EXPERIMENTAL LEGACY] STAGE3 ALBERT START FAILED: "
                                            + startFailure.getMessage());
                                    try (IdsUtunSession.StepResult failStep = utun.onActivationProxyFailed(
                                            actReq.attempt(), actReq.leg(), startFailure.getMessage(), now)) {
                                        logUtunEvents(ctx, utun, failStep.events(), operationalMode);
                                    }
                                } finally {
                                    if (archived != null) {
                                        Arrays.fill(archived, (byte) 0);
                                    }
                                }
                            }
                        }

                        LegacyActivationProxy.CompletedResult actResult = activationProxy.poll();
                        if (actResult != null) {
                            try (actResult) {
                                if (actResult.isChallengePage()) {
                                    byte[] pageBody = actResult.copyBody();
                                    try {
                                        ctx.ui().emitSetupPhase("ACTIVATION_INPUT");
                                        boolean offered = ctx.ui().offerActivationChallenge(
                                                pageBody, actResult.generation(), actResult.attempt());
                                        if (offered) {
                                            pendingChallengeAttempt = actResult.attempt();
                                            pendingChallengeLeg = actResult.leg();
                                            ctx.ui().log("[EXPERIMENTAL LEGACY] STAGE3 ACTIVATION LOCK CHALLENGE: awaiting owner credentials.");
                                        } else {
                                            try (IdsUtunSession.StepResult failStep = utun.onActivationProxyFailed(
                                                    actResult.attempt(), actResult.leg(), "challenge-ui-unavailable", now)) {
                                                logUtunEvents(ctx, utun, failStep.events(), operationalMode);
                                            }
                                        }
                                    } finally {
                                        if (pageBody != null) {
                                            Arrays.fill(pageBody, (byte) 0);
                                        }
                                    }
                                } else if (actResult.isSuccess()) {
                                    byte[] respBody = actResult.copyBody();
                                    byte[] respHeaders = actResult.copyArchivedHeaders();
                                    try {
                                        ctx.ui().log(String.format(
                                                Locale.US,
                                                "[EXPERIMENTAL LEGACY] STAGE3 ALBERT HTTPS RESPONSE: leg=%s attempt=%d status=%d bodyBytes=%d note=%s.",
                                                actResult.leg(),
                                                actResult.attempt(),
                                                actResult.statusCode(),
                                                respBody == null ? 0 : respBody.length,
                                                actResult.note() != null ? actResult.note() : "none"));
                                        try (IdsUtunSession.StepResult deliverStep = utun.deliverActivationProxyResponse(
                                                actResult.attempt(), actResult.leg(), respBody, respHeaders, now)) {
                                            logUtunEvents(ctx, utun, deliverStep.events(), operationalMode);
                                            enqueueUtunOutbound(pendingOutbound, deliverStep.outboundPayloads());
                                            if (drainUtunOutbound(link, pendingOutbound) > 0) {
                                                lastErtmPollMs = now;
                                                lastTrafficMs = now;
                                            }
                                        } catch (HostException sendDisconnect) {
                                            ctx.ui().log("[EXPERIMENTAL LEGACY] IDSBTLink ActivationData TX ended: "
                                                    + sendDisconnect.getMessage());
                                            linkLost = true;
                                        }
                                    } finally {
                                        if (respBody != null) {
                                            Arrays.fill(respBody, (byte) 0);
                                        }
                                        if (respHeaders != null) {
                                            Arrays.fill(respHeaders, (byte) 0);
                                        }
                                    }
                                } else {
                                    ctx.ui().log("[EXPERIMENTAL LEGACY] STAGE3 ALBERT HTTPS FAILED: leg="
                                            + actResult.leg() + " reason=" + actResult.failureMessage());
                                    try (IdsUtunSession.StepResult failStep = utun.onActivationProxyFailed(
                                            actResult.attempt(), actResult.leg(), actResult.failureMessage(), now)) {
                                        logUtunEvents(ctx, utun, failStep.events(), operationalMode);
                                    }
                                }
                            }
                        }

                        if (!linkLost && pendingChallengeLeg != null) {
                            UiPromptPort.ActivationChallengeOutcome challengeOutcome =
                                    ctx.ui().pollActivationChallenge();
                            if (challengeOutcome != null) {
                                int attempt = pendingChallengeAttempt;
                                IdsUtunSession.ActivationLeg leg = pendingChallengeLeg;
                                pendingChallengeAttempt = 0;
                                pendingChallengeLeg = null;
                                try (challengeOutcome) {
                                    if (challengeOutcome.isResolved()) {
                                        byte[] rawBody = challengeOutcome.copyBody();
                                        byte[] headers = challengeOutcome.copyArchivedHeaders();
                                        byte[] canonical = null;
                                        try {
                                            canonical = LegacyActivationProxy.canonicalizeActivationBody(rawBody);
                                            ctx.ui().emitSetupPhase("ACTIVATING");
                                            ctx.ui().log(String.format(
                                                    Locale.US,
                                                    "[EXPERIMENTAL LEGACY] STAGE3 ACTIVATION CHALLENGE RESOLVED: status=%d bodyBytes=%d.",
                                                    challengeOutcome.statusCode(),
                                                    canonical == null ? 0 : canonical.length));
                                            try (IdsUtunSession.StepResult deliverStep = utun.deliverActivationProxyResponse(
                                                    attempt, leg, canonical, headers, now)) {
                                                logUtunEvents(ctx, utun, deliverStep.events(), operationalMode);
                                                enqueueUtunOutbound(pendingOutbound, deliverStep.outboundPayloads());
                                                if (drainUtunOutbound(link, pendingOutbound) > 0) {
                                                    lastErtmPollMs = now;
                                                    lastTrafficMs = now;
                                                }
                                            } catch (HostException sendDisconnect) {
                                                ctx.ui().log("[EXPERIMENTAL LEGACY] IDSBTLink challenge TX ended: "
                                                        + sendDisconnect.getMessage());
                                                linkLost = true;
                                            }
                                        } finally {
                                            if (rawBody != null) {
                                                Arrays.fill(rawBody, (byte) 0);
                                            }
                                            if (canonical != null) {
                                                Arrays.fill(canonical, (byte) 0);
                                            }
                                            if (headers != null) {
                                                Arrays.fill(headers, (byte) 0);
                                            }
                                        }
                                    } else {
                                        String reason = challengeOutcome.isCancelled()
                                                ? "owner-cancelled"
                                                : (challengeOutcome.failure() != null
                                                        ? challengeOutcome.failure()
                                                        : "challenge-failed");
                                        try (IdsUtunSession.StepResult failStep = utun.onActivationProxyFailed(
                                                attempt, leg, reason, now)) {
                                            logUtunEvents(ctx, utun, failStep.events(), operationalMode);
                                        }
                                    }
                                }
                            }
                        }
                    }

                    boolean txBackpressured = false;
                    if (!linkLost) {
                        txBackpressured = link.isTransmitBlocked()
                                || (!pendingOutbound.isEmpty() && !link.canSendPayload(pendingOutbound.peekFirst()));
                        if (txBackpressured) {
                            if (txBlockedSinceMs < 0L) {
                                txBlockedSinceMs = now;
                                lastBlockedPollMs = now - ERTM_BLOCKED_POLL_INTERVAL_MS;
                                ctx.ui().log(String.format(
                                        Locale.US,
                                        "[EXPERIMENTAL LEGACY] IDSBTLink ERTM TX backpressure (%s queued=%d); buffering outbound and polling RR.",
                                        link.ertmDiagnosticState(),
                                        pendingOutbound.size()));
                            }
                            if ((now - txBlockedSinceMs) >= ERTM_BLOCKED_ABORT_MS) {
                                ctx.ui().log(String.format(
                                        Locale.US,
                                        "[EXPERIMENTAL LEGACY] IDSBTLink ERTM TX window stalled for %d ms (%s queued=%d); closing cleanly.",
                                        now - txBlockedSinceMs,
                                        link.ertmDiagnosticState(),
                                        pendingOutbound.size()));
                                linkLost = true;
                            } else if ((now - lastBlockedPollMs) >= ERTM_BLOCKED_POLL_INTERVAL_MS) {
                                lastBlockedPollMs = now;
                                lastErtmPollMs = now;
                                try {
                                    link.sendKeepAlivePoll();
                                } catch (HostException pollDisconnect) {
                                    ctx.ui().log("[EXPERIMENTAL LEGACY] IDSBTLink blocked-poll ended: "
                                            + pollDisconnect.getMessage());
                                    linkLost = true;
                                }
                            }
                        } else {
                            if (txBlockedSinceMs >= 0L) {
                                ctx.ui().log(String.format(
                                        Locale.US,
                                        "[EXPERIMENTAL LEGACY] IDSBTLink ERTM TX resumed after %d ms (%s queued=%d).",
                                        now - txBlockedSinceMs,
                                        link.ertmDiagnosticState(),
                                        pendingOutbound.size()));
                                txBlockedSinceMs = -1L;
                            }
                            try (IdsUtunSession.StepResult timerStep = utun.pollTimers(now)) {
                                logUtunEvents(ctx, utun, timerStep.events(), operationalMode);
                                enqueueUtunOutbound(pendingOutbound, timerStep.outboundPayloads());
                                try {
                                    if (drainUtunOutbound(link, pendingOutbound) > 0) {
                                        lastErtmPollMs = now;
                                        lastTrafficMs = now;
                                    }
                                } catch (HostException sendDisconnect) {
                                    ctx.ui().log("[EXPERIMENTAL LEGACY] IDSBTLink timer TX ended: "
                                            + sendDisconnect.getMessage());
                                    linkLost = true;
                                }
                            }
                        }
                    }

                    if (firstDataLaneReadyAtMs < 0L && utun.readyDataLaneCount() > 0) {
                        firstDataLaneReadyAtMs = now;
                    }
                    // On watchOS 5+, wait briefly for Watch's Class-C lane (opened milliseconds after Class-D)
                    // so Health Restore and OTA traffic immediately land on their native Class-C lane.
                    boolean operationalLanesReady = utun.classCReady()
                            || (firstDataLaneReadyAtMs >= 0L && (now - firstDataLaneReadyAtMs) >= 1_500L);
                    if (!linkLost
                            && operationalMode
                            && !operationalReadyPublished
                            && !utun.bareLegacyHelloOnly()
                            && !utun.controlChannelMissingPeerKey()
                            && utun.peerHello() != null
                            && utun.readyDataLaneCount() > 0
                            && operationalLanesReady) {
                        IdsControlChannelCodec.HelloMessage peer = utun.peerHello();
                        byte[] liveClassAKey = utun.copyPeerClassAPublicKey();
                        try {
                            operationalReadyPublished = ctx.ui().publishOperationalIdsReady(
                                    workingRecord,
                                    peer.model,
                                    peer.productVersion,
                                    peer.productBuildVersion,
                                    liveClassAKey);
                        } finally {
                            if (liveClassAKey != null) {
                                Arrays.fill(liveClassAKey, (byte) 0);
                            }
                        }
                    }

                    if (!linkLost && operationalReadyPublished && utun.readyDataLaneCount() > 0) {
                        IdsUtunSession.InboundTransportAck inTransportAck;
                        while ((inTransportAck = utun.pollInboundTransportAck()) != null) {
                            ctx.ui().deliverOperationalTransportAck(
                                    inTransportAck.topic(),
                                    inTransportAck.messageUuid(),
                                    inTransportAck.expired());
                        }
                        IdsUtunSession.InboundAppAck inAck;
                        while ((inAck = utun.pollInboundAppAck()) != null) {
                            ctx.ui().deliverOperationalAppAck(inAck.topic(), inAck.peerResponseIdentifier());
                        }
                        IdsUtunSession.InboundAppMessage inApp;
                        while ((inApp = utun.pollInboundAppMessage()) != null) {
                            try (IdsUtunSession.InboundAppMessage msg = inApp) {
                                byte[] inPayload = msg.copyPayload();
                                try {
                                    ctx.ui().deliverOperationalInboundMessage(
                                            msg.topic(),
                                            msg.isDataMessage(),
                                            msg.protobufType(),
                                            msg.isResponse(),
                                            msg.peerResponseIdentifier(),
                                            msg.messageUuid(),
                                            msg.streamId(),
                                            msg.flags(),
                                            msg.laneName(),
                                            msg.priority(),
                                            msg.otrProtectionClass(),
                                            inPayload);
                                } finally {
                                    Arrays.fill(inPayload, (byte) 0);
                                }
                            }
                        }
                        OperationalOutboundDrainResult outResult = drainOperationalOutboundTick(
                                ctx.ui(),
                                utun,
                                pendingOutbound,
                                txBackpressured,
                                () -> link.isTransmitBlocked()
                                        || (!pendingOutbound.isEmpty()
                                        && !link.canSendPayload(pendingOutbound.peekFirst())),
                                q -> drainUtunOutbound(link, q),
                                events -> logUtunEvents(ctx, utun, events, operationalMode),
                                now);
                        operationalOutboundDeferred = outResult.deferred();
                        if (outResult.framesDrained() > 0) {
                            lastErtmPollMs = now;
                            lastTrafficMs = now;
                        }
                        if (outResult.linkLost()) {
                            linkLost = true;
                        }
                    } else {
                        operationalOutboundDeferred = false;
                    }

                    if (!linkLost
                            && liveHoldMode
                            && !utun.bareLegacyHelloOnly()
                            && (frames > 0 || link.framesSent() > 0)
                            && (now - lastErtmPollMs) >= ERTM_KEEPALIVE_POLL_INTERVAL_MS) {
                        lastErtmPollMs = now;
                        try {
                            link.sendKeepAliveRr();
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

                    // Coalesce encrypted disk persistence so 1-2s Keystore/disk writes never freeze
                    // active ERTM/TCP bursts; always flushed on idle quiet window, major Stage 3
                    // completion milestones, Watch Class-D key capture, and unconditionally in finally.
                    if (workingRecord != null) {
                        PairingSessionRecord.DurableState desired = computeLegacyDurableState(utun, lastPersistedState);
                        boolean needPeerKeysPersist = !peerKeysPersisted && utun.hasPeerClassDPublicKey();
                        boolean stateChanged = desired != null && desired != lastPersistedState;
                        String observedBuild = utun.observedWatchBuildVersion();
                        boolean buildChanged = observedBuild != null
                                && isValidWatchBuild(observedBuild)
                                && !observedBuild.equals(workingRecord.peerBuildVersion())
                                && !observedBuild.equals(lastAttemptedBuildPersist);
                        boolean majorMilestone = needPeerKeysPersist
                                || (desired != null
                                        && desired.ordinal() >= PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED.ordinal());
                        boolean linkQuiescent = pendingOutbound.isEmpty()
                                && !operationalOutboundDeferred
                                && link.ertmOutstandingCount() == 0
                                && (now - lastTrafficMs) >= PERSIST_IDLE_QUIET_MS;
                        if ((stateChanged || needPeerKeysPersist || buildChanged) && (majorMilestone || linkQuiescent)) {
                            if (buildChanged) {
                                lastAttemptedBuildPersist = observedBuild;
                            }
                            byte[] peerKeysExt = needPeerKeysPersist ? utun.copyPeerIdsKeysExtension() : null;
                            try {
                                PairingSessionRecord next = persistLegacyProgressIfAllowed(
                                        ctx,
                                        workingRecord,
                                        desired != null ? desired : lastPersistedState,
                                        utun.observedWatchProductType(),
                                        utun.observedWatchBuildVersion(),
                                        utun.observedPeerIdsDeviceId(),
                                        peerKeysExt);
                                if (next != null) {
                                    if (ownsWorkingRecord) {
                                        workingRecord.destroy();
                                    }
                                    workingRecord = next;
                                    ownsWorkingRecord = true;
                                    lastPersistedState = next.state();
                                    if (peerKeysExt != null) {
                                        peerKeysPersisted = true;
                                        ctx.ui().log("[EXPERIMENTAL LEGACY] Watch Class-D/C/A IDS public keys persisted in AWP2 session record; keys logged=false.");
                                    }
                                }
                            } finally {
                                if (peerKeysExt != null) {
                                    Arrays.fill(peerKeysExt, (byte) 0);
                                }
                            }
                        }
                    }

                    // Synthetic / bare watchOS 1 Hello peers do not speak UTun TCP: exit promptly.
                    if (linkLost || utun.bareLegacyHelloOnly()) {
                        break;
                    }
                }
            } finally {
                if (operationalReadyPublished) {
                    ctx.ui().publishOperationalIdsDown();
                }
                if (workingRecord != null) {
                    PairingSessionRecord.DurableState finalDesired = computeLegacyDurableState(utun, lastPersistedState);
                    boolean needFinalPeerKeys = !peerKeysPersisted && utun.hasPeerClassDPublicKey();
                    String observedBuild = utun.observedWatchBuildVersion();
                    boolean buildChanged = observedBuild != null
                            && isValidWatchBuild(observedBuild)
                            && !observedBuild.equals(workingRecord.peerBuildVersion())
                            && !observedBuild.equals(lastAttemptedBuildPersist);
                    if ((finalDesired != null && finalDesired != lastPersistedState)
                            || needFinalPeerKeys
                            || buildChanged) {
                        if (buildChanged) {
                            lastAttemptedBuildPersist = observedBuild;
                        }
                        byte[] peerKeysExt = needFinalPeerKeys ? utun.copyPeerIdsKeysExtension() : null;
                        try {
                            PairingSessionRecord next = persistLegacyProgressIfAllowed(
                                    ctx,
                                    workingRecord,
                                    finalDesired != null ? finalDesired : lastPersistedState,
                                    utun.observedWatchProductType(),
                                    utun.observedWatchBuildVersion(),
                                    utun.observedPeerIdsDeviceId(),
                                    peerKeysExt);
                            if (next != null) {
                                if (ownsWorkingRecord) {
                                    workingRecord.destroy();
                                }
                                workingRecord = next;
                                ownsWorkingRecord = true;
                                lastPersistedState = next.state();
                                if (peerKeysExt != null) {
                                    peerKeysPersisted = true;
                                }
                            }
                        } finally {
                            if (peerKeysExt != null) {
                                Arrays.fill(peerKeysExt, (byte) 0);
                            }
                        }
                    }
                }
                byte[] leftover;
                while ((leftover = pendingOutbound.pollFirst()) != null) {
                    Arrays.fill(leftover, (byte) 0);
                }
                ctx.ui().reportLegacyIdsStatus(utun.reachabilityProbeStatus(), utun.watchPropertiesReceived());
                ctx.ui().log(String.format(
                        Locale.US,
                        "[EXPERIMENTAL LEGACY] IDSBTLink RX SUMMARY: frames=%d fcs=%s checksumFlagged=%s %s; payload bytes logged=false.",
                        frames, link.fcsEnabled(), link.checksumFlagSeen(), utun.diagnosticSummary()));
            }
            return new IdsBtLinkSessionSummary(
                    frames,
                    utun.controlTcpEstablished(),
                    utun.peerHello() != null,
                    utun.bareLegacyHelloOnly(),
                    utun.readyDataLaneCount(),
                    utun.reachabilityProbeStatus(),
                    utun.watchPropertiesReceived(),
                    utun.diagnosticSummary(),
                    ownsWorkingRecord);
        } finally {
            if (challengeAttached) {
                ctx.ui().detachActivationChallenge();
            }
            if (localBtAddr != null) {
                Arrays.fill(localBtAddr, (byte) 0);
            }
            if (localIdsBundle != null) {
                Arrays.fill(localIdsBundle, (byte) 0);
            }
            if (savedPeerClassDKey != null) {
                Arrays.fill(savedPeerClassDKey, (byte) 0);
            }
            if (savedPeerClassCKey != null) {
                Arrays.fill(savedPeerClassCKey, (byte) 0);
            }
            if (savedPeerClassAKey != null) {
                Arrays.fill(savedPeerClassAKey, (byte) 0);
            }
            if (ownsWorkingRecord && workingRecord != null) {
                workingRecord.destroy();
            }
        }
    }

    public static boolean isOperationalOutboundBackpressured(
            boolean txBackpressured,
            boolean linkTransmitBlocked,
            int pendingOutboundSize,
            boolean utunBackpressured) {
        return txBackpressured
                || linkTransmitBlocked
                || pendingOutboundSize >= OPERATIONAL_OUTBOUND_QUEUE_HIGH_WATER
                || utunBackpressured;
    }

    public static OperationalOutboundDrainResult drainOperationalOutboundTick(
            UiPromptPort ui,
            IdsUtunSession utun,
            ArrayDeque<byte[]> pendingOutbound,
            boolean txBackpressured,
            BooleanSupplier linkTransmitBlocked,
            OutboundFrameDrainer frameDrainer,
            Consumer<List<IdsUtunSession.Event>> eventLogger,
            long nowMs) throws Exception {
        if (isOperationalOutboundBackpressured(
                txBackpressured,
                linkTransmitBlocked.getAsBoolean(),
                pendingOutbound.size(),
                utun.hasOutboundBackpressure())) {
            return new OperationalOutboundDrainResult(0, 0, true, false);
        }
        int envelopesSent = 0;
        int framesDrained = 0;
        boolean deferred = false;
        boolean linkLost = false;
        while (envelopesSent < MAX_OPERATIONAL_OUTBOUND_PER_TICK) {
            if (isOperationalOutboundBackpressured(
                    false,
                    linkTransmitBlocked.getAsBoolean(),
                    pendingOutbound.size(),
                    utun.hasOutboundBackpressure())) {
                deferred = true;
                break;
            }
            UiPromptPort.OperationalAppEnvelope outApp = ui.pollOperationalOutboundMessage();
            if (outApp == null) {
                break;
            }
            envelopesSent++;
            try (UiPromptPort.OperationalAppEnvelope env = outApp) {
                byte[] outPayload = env.copyPayload();
                try (IdsUtunSession.StepResult appStep = env.isDataMessage()
                        ? utun.sendApplicationData(
                                env.topic(),
                                outPayload,
                                env.messageUuid(),
                                env.expectsPeerResponse(),
                                nowMs)
                        : utun.sendApplicationProtobuf(
                                env.topic(),
                                env.protobufType(),
                                env.isResponse(),
                                outPayload,
                                env.messageUuid(),
                                env.peerResponseIdentifier(),
                                env.wantsAppAck(),
                                env.expectsPeerResponse(),
                                env.laneName(),
                                env.protectionClass(),
                                env.idsPriority(),
                                nowMs)) {
                    eventLogger.accept(appStep.events());
                    enqueueUtunOutbound(pendingOutbound, appStep.outboundPayloads());
                    framesDrained += frameDrainer.drain(pendingOutbound);
                } catch (HostException sendDisconnect) {
                    ui.log("[EXPERIMENTAL LEGACY] IDSBTLink operational TX ended: "
                            + sendDisconnect.getMessage());
                    linkLost = true;
                    break;
                } finally {
                    Arrays.fill(outPayload, (byte) 0);
                }
            }
            if (isOperationalOutboundBackpressured(
                    false,
                    linkTransmitBlocked.getAsBoolean(),
                    pendingOutbound.size(),
                    utun.hasOutboundBackpressure())) {
                deferred = true;
                break;
            }
        }
        if (!linkLost && envelopesSent >= MAX_OPERATIONAL_OUTBOUND_PER_TICK) {
            deferred = true;
        }
        return new OperationalOutboundDrainResult(envelopesSent, framesDrained, deferred, linkLost);
    }

    private static void enqueueUtunOutbound(ArrayDeque<byte[]> queue, List<byte[]> payloads) {
        for (byte[] payload : payloads) {
            if (payload == null || payload.length == 0) {
                continue;
            }
            if (queue.size() >= MAX_PENDING_UTUN_OUTBOUND) {
                byte[] dropped = queue.pollFirst();
                if (dropped != null) {
                    Arrays.fill(dropped, (byte) 0);
                }
            }
            queue.addLast(payload);
        }
    }

    private static int drainUtunOutbound(IdsBtLinkTransport link, ArrayDeque<byte[]> queue) throws Exception {
        if (queue.isEmpty() || !link.isOpen()) {
            return 0;
        }
        link.drainInbound();
        int sent = 0;
        while (!queue.isEmpty() && link.isOpen()) {
            byte[] next = queue.peekFirst();
            if (!link.canSendPayload(next)) {
                break;
            }
            queue.pollFirst();
            try {
                link.sendControlFrame(next);
                sent++;
            } finally {
                Arrays.fill(next, (byte) 0);
            }
        }
        return sent;
    }

    private static PairingSessionRecord.DurableState computeLegacyDurableState(
            IdsUtunSession utun,
            PairingSessionRecord.DurableState current) {
        PairingSessionRecord.DurableState target = current;
        if (utun.peerPairedSyncComplete()) {
            target = maxDurableState(target, PairingSessionRecord.DurableState.PAIRED_SYNC_COMPLETE);
        } else if (utun.watchIsSetupObserved()) {
            target = maxDurableState(target, PairingSessionRecord.DurableState.IS_SETUP_CONFIRMED);
        } else if (utun.activationConfirmed()) {
            target = maxDurableState(target, PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED);
        } else if (utun.stage3Started()) {
            target = maxDurableState(target, PairingSessionRecord.DurableState.IS_PAIRED_COMMITTED);
        } else if (utun.watchPropertiesReceived()) {
            target = maxDurableState(target, PairingSessionRecord.DurableState.INITIAL_PROPERTIES_RECEIVED);
        } else if (utun.readyDataLaneCount() > 0) {
            target = maxDurableState(target, PairingSessionRecord.DurableState.IDS_DATA_READY);
        } else if (utun.peerHello() != null) {
            target = maxDurableState(target, PairingSessionRecord.DurableState.IDS_CONTROL_READY);
        }
        return target;
    }

    private static PairingSessionRecord.DurableState maxDurableState(
            PairingSessionRecord.DurableState current,
            PairingSessionRecord.DurableState candidate) {
        if (current == null) {
            return candidate;
        }
        return current.ordinal() >= candidate.ordinal() ? current : candidate;
    }

    private static void logUtunEvents(
            StrategySessionContext ctx,
            IdsUtunSession utun,
            List<IdsUtunSession.Event> events,
            boolean operationalMode) {
        for (IdsUtunSession.Event event : events) {
            switch (event.kind()) {
                case PEER_HELLO_RECEIVED -> {
                    IdsControlChannelCodec.HelloMessage hello = utun.peerHello();
                    if (hello != null) {
                        ctx.ui().log(String.format(
                                Locale.US,
                                "[EXPERIMENTAL LEGACY] IDSBTLink HELLO RX: product=%s version=%s build=%s model=%s "
                                        + "ctrlVer=%s pairingProto=%d compat=%d..%d capFlags=0x%X svcMin=%d; payload bytes logged=false.",
                                hello.productName, hello.productVersion, hello.productBuildVersion,
                                hello.model, hello.controlChannelVersion, hello.pairingProtocolVersion,
                                hello.minCompatibilityVersion, hello.maxCompatibilityVersion,
                                hello.capabilityFlags, hello.serviceMinCompatibilityVersion));
                    }
                    if (!utun.bareLegacyHelloOnly()) {
                        if (!operationalMode) {
                            ctx.ui().emitSetupPhase("CONFIGURING");
                        }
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
                case STAGE3_POST_COMMIT_STARTED -> {
                    ctx.ui().emitSetupPhase("ACTIVATING");
                    ctx.ui().log("[EXPERIMENTAL LEGACY] STAGE3 POST-COMMIT: " + event.summary());
                }
                case STAGE3_ACTIVATION_CONFIRMED -> {
                    ctx.ui().emitSetupPhase("ACTIVATED");
                    ctx.ui().log("[EXPERIMENTAL LEGACY] STAGE3 ACTIVATION CONFIRMED: " + event.summary());
                }
                case STAGE3_INITIAL_SYNC_PREPARED -> {
                    ctx.ui().emitSetupPhase("SYNCING");
                    ctx.ui().log("[EXPERIMENTAL LEGACY] STAGE3 INITIAL SYNC PREPARED: " + event.summary());
                }
                case STAGE3_PAIRED_SYNC_TX -> {
                    if (utun.pairedSyncSent()) {
                        ctx.ui().emitSetupPhase("WAITING_FOR_WATCH");
                    }
                    ctx.ui().log("[EXPERIMENTAL LEGACY] STAGE3 PAIREDSYNC TX: " + event.summary());
                }
                case STAGE3_PAIRED_SYNC_COMPLETE, STAGE3_IS_SETUP_OBSERVED -> {
                    ctx.ui().emitSetupPhase("WAITING_FOR_WATCH");
                    ctx.ui().log("[EXPERIMENTAL LEGACY] STAGE3 " + event.kind() + ": " + event.summary());
                }
                default ->
                        ctx.ui().log("[EXPERIMENTAL LEGACY] IDSBTLink " + event.kind() + ": " + event.summary());
            }
        }
    }

    private static boolean isValidWatchBuild(String value) {
        return value != null && value.matches("[0-9]{1,3}[A-Za-z][0-9]{1,6}[a-z]?");
    }

    private static PairingSessionRecord persistLegacyProgressIfAllowed(
            StrategySessionContext ctx,
            PairingSessionRecord current,
            PairingSessionRecord.DurableState targetState,
            String observedProductType,
            String observedBuildVersion,
            String observedPeerIdsDeviceId,
            byte[] peerIdsKeysExtension) {
        if (current == null || !current.isLegacyStrategy()) {
            return null;
        }
        PairingSessionRecord.DurableState nextState =
                targetState == null || current.state().ordinal() >= targetState.ordinal()
                        ? current.state()
                        : targetState;
        PairingSessionRecord updated = null;
        try {
            updated = current.withLegacyProgress(
                    nextState,
                    IdsLinkKind.IDS_BT_LINK,
                    observedProductType,
                    observedBuildVersion,
                    observedPeerIdsDeviceId,
                    peerIdsKeysExtension);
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
