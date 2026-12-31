package dev.applewatchandroid.bridge;


import dev.applewatchandroid.bridge.spi.StrategyPolicy;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Shared protocol coordinator; no platform controller or OS services. */
class ProtocolHost {
    static final AtomicReference<NativeNearbyGattProbeWire.Request>
            PENDING_NATIVE_NEARBY_PROBE = new AtomicReference<>();
    static final AtomicReference<NativeNearbyGattProbeWire.Continuation>
            PENDING_NATIVE_NEARBY_CONTINUATION = new AtomicReference<>();
    static final AtomicBoolean COMPANION_DISCOVERY = new AtomicBoolean();
    /** Opt-in toggle for experimental legacy watchOS 1-9 pairing (Strategies 1-3). Off by default. */
    static final AtomicBoolean EXPERIMENTAL_LEGACY_PAIRING = new AtomicBoolean(false);
    /** Active ordered strategy policy for discovery and pairing. Defaults to Strategy 4 only. */
    static final AtomicReference<StrategyPolicy> ACTIVE_STRATEGY_POLICY =
            new AtomicReference<>(StrategyPolicy.PRODUCTION_DEFAULT);

    static StrategyPolicy effectiveStrategyPolicy() {
        StrategyPolicy policy = ACTIVE_STRATEGY_POLICY.get();
        if (policy == null) {
            policy = StrategyPolicy.PRODUCTION_DEFAULT;
        }
        if (EXPERIMENTAL_LEGACY_PAIRING.get() && !policy.includesExperimental()) {
            return StrategyPolicy.ALL_WITH_EXPERIMENTAL;
        }
        return policy;
    }

    static void setStrategyPolicy(StrategyPolicy policy) {
        StrategyPolicy next = policy == null ? StrategyPolicy.PRODUCTION_DEFAULT : policy;
        ACTIVE_STRATEGY_POLICY.set(next);
        EXPERIMENTAL_LEGACY_PAIRING.set(next.includesExperimental());
    }
    static final BlockingQueue<String> COMPANION_WATCH_SELECTIONS = new LinkedBlockingQueue<>(1);
    /**
     * SEED_STALE_FLOW commands queued by the command reader and drained on
     * the HAL thread next to the outbound app-message queue. A seeded flow
     * is persisted and immediately reset so the Watch identityservicesd
     * retries its ids-control-channel without waiting out its TCP RTO.
     */
    static final BlockingQueue<PendingStaleFlowSeed>
            PENDING_STALE_FLOW_SEEDS =
                    new LinkedBlockingQueue<>();

    /** Command-line seed for one Watch flow observed in an earlier run. */
    static final class PendingStaleFlowSeed {
        final OrdinaryIkeAuth.DataClass dataClass;
        final int localPort;
        final int remotePort;
        final long peerAck;
        final long peerTimestamp;
        final long lastSeenEpochMs;

        PendingStaleFlowSeed(
                OrdinaryIkeAuth.DataClass dataClass,
                int localPort,
                int remotePort,
                long peerAck,
                long peerTimestamp,
                long lastSeenEpochMs) {
            this.dataClass = dataClass;
            this.localPort = localPort;
            this.remotePort = remotePort;
            this.peerAck = peerAck;
            this.peerTimestamp = peerTimestamp;
            this.lastSeenEpochMs = lastSeenEpochMs;
        }
    }

    static final long HAL_INIT_TIMEOUT_MS = 15_000;
    static final long COMMAND_TIMEOUT_MS = 5_000;
    static final long SCAN_TIMEOUT_MS = 60_000;
    static final long CONNECT_TIMEOUT_MS = 10_000;
    static final long BT_CL_TIMEOUT_MS = 8_000;
    /** Window the Watch gets to answer the activation permit with ProxyActivation. */
    static final long ACTIVATION_REQUEST_GRACE_MS = 20_000;
    /** Window for collecting competing Apple proximity beacons before locking one. */
    /** Apple devices probed for terminusPairing before giving up on the scan. */
    static final int MAX_SETUP_CANDIDATES = 4;
    static final long IKE_SA_INIT_TIMEOUT_MS = 10_000;
    static final long IKE_INTERMEDIATE_TIMEOUT_MS = 20_000;
    static final long IKE_AUTH_TIMEOUT_MS = 15_000;
    static final long PIN_AUTH_METHOD_TIMEOUT_MS = 15_000;
    static final long PIN_INPUT_TIMEOUT_MS = 600_000;
    static final long PAIRING_IKE_TIMEOUT_MS = 25_000;
    static final long PAIRING_IKE_ACK_TIMEOUT_MS = 5_000;
    static final long SMP_RESPONSE_TIMEOUT_MS = 20_000;
    static final long SMP_ENCRYPTION_TIMEOUT_MS = 10_000;
    static final long LEGACY_GATT_TIMEOUT_MS = 10_000;
    static final long LEGACY_POST_SMP_DIAGNOSTIC_WINDOW_MS = 5_000;
    /** Bring-up window for modular watchOS 1–5 UTun TCP 1024 control handshake before holding live. */
    static final long LEGACY_UTUN_BRINGUP_WINDOW_MS = 25_000;
    static final long MODERN_REGISTRATION_TIMEOUT_MS =
            40_000;
    static final long IDS_BOOTSTRAP_TIMEOUT_MS =
            120_000;
    static final long BOND_STORE_TIMEOUT_MS = 15_000;
    static final long PAIRING_SESSION_STORE_TIMEOUT_MS =
            15_000;
    static final long LOCAL_IDENTITY_INPUT_TIMEOUT_MS =
            5_000;
    static final long DISCONNECT_TIMEOUT_MS = 3_000;
    static final boolean TERMINUS_FCS_ENABLED = false;
    static final String BOND_SECRET_PREFIX =
            "BOND_SECRET_V1:";
    static final String PAIRING_SESSION_PREFIX =
            "PAIRING_SESSION_V2:";
    static final String RESTORED_PAIRING_SESSION_PREFIX =
            "RESTORED_PAIRING_SESSION_V2:";
    static final String LOCAL_IDENTITY_PREFIX =
            "LOCAL_IDENTITY_V1:";
    static final String LOCAL_IDS_PUBLIC_PREFIX = "LOCAL_IDS_PUBLIC_KEYS_V1:";

    static final class OutboundAppMessage {
        final String topic;
        final int protobufType;
        final byte[] payload;
        final boolean dataFrame;
        final BridgeCommandCodec.Request request;
        final HealthOutboundIpcCodec.Header health;
        final WatchAccountSyncIpcCodec.Request accountSync;

        OutboundAppMessage(String topic, int protobufType, byte[] payload) {
            this(topic, protobufType, payload, false);
        }

        OutboundAppMessage(String topic, int protobufType, byte[] payload, boolean dataFrame) {
            this(topic, protobufType, payload, dataFrame, null);
        }
        OutboundAppMessage(String topic, int protobufType, byte[] payload, boolean dataFrame,
                BridgeCommandCodec.Request request) {
            this(topic,protobufType,payload,dataFrame,request,null);
        }
        OutboundAppMessage(String topic,int protobufType,byte[] payload,boolean dataFrame,
                BridgeCommandCodec.Request request,HealthOutboundIpcCodec.Header health) {
            this(topic, protobufType, payload, dataFrame, request, health, null);
        }
        OutboundAppMessage(String topic, int protobufType, byte[] payload, boolean dataFrame,
                BridgeCommandCodec.Request request, HealthOutboundIpcCodec.Header health,
                WatchAccountSyncIpcCodec.Request accountSync) {
            this.topic = topic;
            this.protobufType = protobufType;
            this.payload = payload == null ? null : payload.clone();
            this.dataFrame = dataFrame;
            this.request = request;
            this.health = health;
            this.accountSync = accountSync;
        }

        void destroy() {
            if (payload != null) {
                Arrays.fill(payload, (byte) 0);
            }
            if (accountSync != null) {
                accountSync.close();
            }
        }
    }

    static final OperationalRequestTracker OPERATIONAL_REQUESTS =
            new OperationalRequestTracker(256, ProtocolHost::publishCommandStatus);
    static final BlockingQueue<FindMyPhoneIpcCodec.Result> FIND_MY_PHONE_RESULTS =
            new java.util.concurrent.ArrayBlockingQueue<>(16);
    /** Dedicated bounded queue for raw WatchConnectivity stdin commands, isolated from 32-slot outboundAppMessages. */
    static final BlockingQueue<String> WC_OUTBOUND_COMMANDS =
            new LinkedBlockingQueue<>(64);

    static void publishCommandStatus(BridgeCommandCodec.Status status) {
        byte[] frame = BridgeCommandCodec.encode(status);
        try {
            System.out.println(BridgeCommandCodec.STATUS_PREFIX + BridgeBase64.encodeToString(frame, BridgeBase64.NO_WRAP));
            System.out.flush();
        } finally { Arrays.fill(frame, (byte) 0); }
    }

    static void publishHealthSendStatus(HealthOutboundIpcCodec.Header header,BridgeCommandCodec.Stage stage) {
        byte[] frame=BridgeCommandCodec.encode(new BridgeCommandCodec.Status(header.message(),header.epoch(),stage));
        try { System.out.println(HealthOutboundIpcCodec.STATUS_PREFIX+BridgeBase64.encodeToString(frame,BridgeBase64.NO_WRAP));System.out.flush(); }
        finally { Arrays.fill(frame,(byte)0); }
    }

    static void queueStructuredRequest(BridgeCommandCodec.Request request,
            BlockingQueue<OutboundAppMessage> queue) {
        byte[] payload = null;
        OutboundAppMessage message = null;
        try {
            String topic;
            int type;
            String command = request.command();
            if (WatchUnlockSession.WAKE_COMMAND.equals(command)) {
                long now=BridgeClock.elapsedRealtime();
                if(request.deadlineMs()-now>WatchUnlockSession.WAKE_TIMEOUT_MS)
                    publishCommandStatus(new BridgeCommandCodec.Status(request.id(),request.epoch(),BridgeCommandCodec.Stage.REJECTED));
                else if(OPERATIONAL_REQUESTS.accept(request,now,()->true))RootPhoneDisplayWake.submit(request);
                return;
            }
            if (command.startsWith(AndroidAlarmCodec.COMMAND)) {
                if (OPERATIONAL_REQUESTS.accept(request, BridgeClock.elapsedRealtime(), () -> true)) RootAndroidAlarmControl.submit(request);
                return;
            } else if (command.startsWith(AndroidTimerControlCodec.COMMAND)) {
                if (OPERATIONAL_REQUESTS.accept(request, BridgeClock.elapsedRealtime(), () -> true)) RootAndroidTimerControl.submit(request);
                return;
            } else if (WorldClockSourceIpc.COMMAND.equals(command)) {
                if (OPERATIONAL_REQUESTS.accept(request, BridgeClock.elapsedRealtime(), () -> true)) {
                    try { RootWorldClockSource.publish(request); }
                    finally { OPERATIONAL_REQUESTS.clockLocalConsumed(request); }
                }
                return;
            }
            if (command.startsWith(NativeAutoUnlockWire.SEALED_PREFLIGHT)) {
                topic = NativeAutoUnlockEnvelope.TOPIC;
                type = NativeAutoUnlockEnvelope.PROTOBUF_TYPE;
                payload = NativeAutoUnlockWire.sealedPayload(command);
            } else if (command.startsWith(NativeAutoUnlockWire.KEY_REPLY)) {
                topic = NativeAutoUnlockWire.KEY_TOPIC;
                type = NativeAutoUnlockWire.KEY_RESPONSE;
                payload = NativeAutoUnlockWire.keyReply(command);
            } else if (command.startsWith(NativeAutoUnlockWire.PAIRING_STEP)) {
                topic = NativeAutoUnlockWire.KEY_TOPIC;
                type = 103;
                payload = NativeAutoUnlockWire.pairingStep(command);
            } else if (command.equals(NativePairedUnlockStatus.COMMAND)) {
                topic = NativePairedUnlockStatus.TOPIC;
                type = NativePairedUnlockStatus.REQUEST;
                payload = NativePairedUnlockStatus.request();
            } else if (command.startsWith(NativePairedUnlockAction.COMMAND_SETUP_PROMPT)) {
                topic = NativePairedUnlockAction.TOPIC;
                type = NativePairedUnlockAction.START_REMOTE_ACTION;
                payload = NativePairedUnlockAction.commandPayload(command);
            } else if (command.startsWith(NativePhoneUnlocksWatch.COMMAND_PREFIX)) {
                type = NativePhoneUnlocksWatch.commandType(command);
                topic = NativePhoneUnlocksWatch.topic(type);
                payload = NativePhoneUnlocksWatch.commandPayload(command);
            } else if (command.startsWith(NativeAlarmIntentCodec.COMMAND)) {
                topic = NativeAlarmIntentCodec.TOPIC;
                type = NativeTimerIntentCodec.REQUEST_TYPE;
                payload = NativeAlarmIntentCodec.commandPayload(request.id(), command);
            } else if (command.startsWith(NativeTimerIntentCodec.COMMAND)) {
                topic = NativeTimerIntentCodec.TOPIC;
                type = NativeTimerIntentCodec.REQUEST_TYPE;
                payload = NativeTimerIntentCodec.commandPayload(request.id(), command);
            } else if (command.startsWith(NativeWorldClockCodec.COMMAND)) {
                topic = IdsApplicationRoute.PREFERENCE_SYNC_SERVICE;
                type = 0;
                payload = NativeWorldClockCodec.commandPayload(command, System.currentTimeMillis());
            } else if (command.equals("REQUEST_REGISTRY")) {
                topic = NanoRegistryPropertyCodec.CLASS_C_SERVICE;
                type = NanoRegistryPropertyCodec.TYPE_PROPERTY_REQUEST;
                payload = NanoRegistryPropertyCodec.encode(new NanoRegistryPropertyCodec.PropertyRequest());
            } else if (command.equals("REQUEST_DEVICE_ABOUT")) {
                topic = NanoSystemSettingsDiagnostics.TOPIC;
                type = NanoSystemSettingsDiagnostics.ABOUT_REQUEST;
                payload = new byte[0];
            } else if (WatchStorageCodec.COMMAND_REFRESH.equals(command)) {
                topic = NanoSystemSettingsDiagnostics.TOPIC;
                type = NanoSystemSettingsDiagnostics.USAGE_REQUEST;
                payload = new byte[0];
            } else if (command.startsWith(WatchStorageCodec.COMMAND_PURGE_PREFIX)) {
                WatchStorageCodec.parsePurgeBundleId(command);
                topic = NanoSystemSettingsDiagnostics.TOPIC;
                type = NanoSystemSettingsDiagnostics.PURGE_USAGE_REQUEST;
                payload = new byte[0];
            } else if (WatchAccountsInfoCodec.COMMAND_REFRESH.equals(command)) {
                topic = NanoSystemSettingsDiagnostics.TOPIC;
                type = NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_REQUEST;
                payload = new byte[0];
            } else if (WatchAccountsInfoCodec.COMMAND_FETCH_ANISETTE.equals(command)
                    || WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL.equals(command)) {
                topic = IdsApplicationRoute.ANISETTE_SERVICE;
                type = 0;
                payload = new byte[0];
            } else if (command.equals(NativeWatchReboot.COMMAND)) {
                topic = NativeWatchReboot.TOPIC;
                type = NativeWatchReboot.TYPE;
                payload = new byte[0];
            } else if (command.equals(SysdiagnoseArchiveInventory.COMMAND)) {
                topic = SysdiagnoseArchiveInventory.TOPIC;
                type = SysdiagnoseArchiveInventory.LIST_REQUEST;
                payload = request.id().toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            } else if (command.equals(SysdiagnoseCollection.COMMAND)) {
                topic = SysdiagnoseArchiveInventory.TOPIC;
                type = SysdiagnoseCollection.START;
                payload = request.id().toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            } else if (SoftwareUpdateSession.allows(command)) {
                topic = SoftwareUpdateCodec.TOPIC;
                type = 0;
                payload = command.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            } else if (command.equals("REQUEST_FACE_COLLECTION")) {
                topic = IdsApplicationRoute.CLOCKFACE_SYNC_SERVICE;
                type = ClockFaceSyncHeaderCodec.FULL_REQUEST;
                payload = new byte[0]; // Identity/counter/time reserved on HAL send thread.
            } else if (EventKitCalendarCommand.isCommand(command)) {
                topic = NativeEventKitSyncCodec.TOPIC;
                type = EventKitSyncProtocol.START;
                payload = new byte[0]; // Calendar changes/session header are generated on the HAL send thread.
            } else if (command.equals(WifiNetworkSyncCodec.COMMAND)) {
                topic = WifiNetworkSyncCodec.TOPIC;
                type = -1;
                payload = new byte[0]; // Credentials read only on the authenticated HAL send thread.
            } else if (ClockFaceDeltaCommand.matches(command)) {
                ClockFaceDeltaCommand.parse(command);
                topic = IdsApplicationRoute.CLOCKFACE_SYNC_SERVICE;
                type = ClockFaceSyncAccept.START;
                payload = new byte[0]; // Derived only from a committed snapshot on the HAL send thread.
            } else if (command.equals("PING_WATCH")) {
                topic = IdsApplicationRoute.FIND_MY_LOCAL_SERVICE;
                type = FindMyLocalDeviceCodec.TYPE_PLAY_SOUND;
                payload = new byte[0]; // Timestamp is generated on the HAL send thread.
            } else if (PigmentPreferenceCommand.matches(command)) {
                PigmentPreferenceCommand.parse(command);
                topic = IdsApplicationRoute.PREFERENCE_SYNC_SERVICE; type = 0;
                payload = new byte[0]; // Rechecked/derived from the owned Watch observation on the send thread.
            } else if (MonogramPreferenceCommand.matches(command)) {
                MonogramPreferenceCommand.parse(command);
                topic = IdsApplicationRoute.PREFERENCE_SYNC_SERVICE; type = 0;
                payload = new byte[0]; // Durable native preference is prepared only on the owned send thread.
            } else if (command.startsWith(WatchSettingsCodec.COMMAND_PREFIX)) {
                topic = IdsApplicationRoute.PREFERENCE_SYNC_SERVICE; type = 0;
                payload = WatchSettingsCodec.encode(WatchSettingsCodec.parseCommand(command), System.currentTimeMillis());
            } else if (WatchAppPreferencesCodec.isCommand(command)) {
                WatchAppPreferencesCodec.parseUpdateCommand(command);
                topic = IdsApplicationRoute.PREFERENCE_SYNC_SERVICE;
                type = PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS;
                payload = new byte[0]; // Merged from private HAL mirror on the owned send thread.
            } else if (NativeWeatherLocationsCodec.matchesCommand(command)) {
                NativeWeatherLocationsCodec.parseCommandCities(command);
                topic = IdsApplicationRoute.PREFERENCE_SYNC_SERVICE;
                type = PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS;
                payload = new byte[0]; // Encoded statefully from private HAL mirror on the owned send thread.
            } else if (command.startsWith("SET_ACTIVE_FACE:")) {
                throw new IllegalArgumentException("Native face collection command is not implemented");
            } else if (command.startsWith(NowPlayingCodec.SNAPSHOT) || command.startsWith(NowPlayingCodec.RESULT)) {
                topic = NowPlayingCodec.TOPIC;
                type = 0;
                payload = NowPlayingCodec.commandPayload(command, command.startsWith(NowPlayingCodec.SNAPSHOT)
                        ? NowPlayingCodec.SNAPSHOT : NowPlayingCodec.RESULT);
            } else if (WeatherCompanionCatalog.COMMAND.equals(command)
                    || WeatherCompanionCatalog.CALENDAR_ONLY_COMMAND.equals(command)
                    || WeatherCompanionCatalog.DISABLE.equals(command)) {
                topic = AppSyncConduitCodec.TOPIC;
                type = 0;
                payload = new byte[0];
            } else if (WatchAppCatalogCodec.isCommand(command)) {
                topic = AppSyncConduitCodec.TOPIC;
                type = 0;
                payload = new byte[0];
            } else if (WatchAppInstallCodec.isAppInstallCommand(command)) {
                topic = IdsEncryptedChannelPolicy.APPCONDUIT_SERVICE;
                type = 0;
                payload = new byte[0];
            } else if (WatchAppInstallCodec.isProfileCommand(command)) {
                topic = AppSyncConduitCodec.TOPIC;
                type = 0;
                payload = new byte[0];
            } else if (WatchWalletSyncCodec.COMMAND_READINESS_REFRESH.equals(command)) {
                topic = IdsApplicationRoute.PASSBOOK_PROVISIONING_SERVICE;
                type = WatchWalletSyncCodec.TYPE_REMOTE_PASSCODE_STATE;
                payload = new byte[0];
            } else if (WatchWalletSyncCodec.isCommand(command)) {
                topic = IdsApplicationRoute.PASSBOOK_GENERAL_SERVICE;
                type = WatchWalletSyncCodec.TYPE_PASS_SYNC_STATE_CHANGE;
                payload = new byte[0];
            } else if (command.startsWith(NativeAddressBookSyncCodec.COMMAND)) {
                topic = NativeAddressBookSyncCodec.TOPIC;
                type = 0;
                payload = NativeAddressBookSyncCodec.commandPayload(command);
            } else if (command.startsWith(NativeCallHistorySyncCodec.COMMAND)) {
                topic = NativeCallHistorySyncCodec.TOPIC;
                type = 0;
                payload = NativeCallHistorySyncCodec.commandPayload(command);
            } else if (command.startsWith(NativeSmsRelayCodec.COMMAND)) {
                topic = NativeSmsRelayCodec.TOPIC;
                type = -1;
                payload = NativeSmsRelayCodec.commandPayload(command);
            } else if (command.startsWith(NativeSmsOutgoingCodec.RESULT)) {
                topic = NativeSmsRelayCodec.TOPIC;
                type = -1;
                payload = NativeSmsOutgoingCodec.resultPayload(command);
            } else if (command.startsWith(CallRelayCodec.SNAPSHOT)) {
                topic = CallRelayCodec.TOPIC;
                type = 0;
                payload = CallRelayCodec.commandPayload(command);
            } else if (command.startsWith("REMOVE_BULLETIN:")) {
                topic = IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE;
                type = BulletinDistributorCodec.TYPE_REMOVE_BULLETIN;
                String encoded = command.substring("REMOVE_BULLETIN:".length());
                if (encoded.isEmpty() || encoded.length() > 8_192) {
                    throw new IllegalArgumentException("Invalid bulletin removal command size");
                }
                payload = BridgeBase64.decode(encoded, BridgeBase64.NO_WRAP);
                BulletinDistributorCodec.RemoveBulletinRequest.decodeExact(payload);
            } else if (command.startsWith("SEND_SECTION_INFO:")) {
                topic = IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE;
                type = BulletinDistributorCodec.TYPE_SET_SECTION_INFO;
                String encoded = command.substring("SEND_SECTION_INFO:".length());
                if (encoded.isEmpty()
                        || encoded.length() > ((BulletinDistributorCodec.SetSectionInfoRequest.MAX_BYTES + 2) / 3) * 4) {
                    throw new IllegalArgumentException("Invalid section info command size");
                }
                payload = BridgeBase64.decode(encoded, BridgeBase64.NO_WRAP);
                BulletinDistributorCodec.SetSectionInfoRequest.decodeExact(payload);
            } else if (command.startsWith(BulletinDistributorCodec.SETTINGS_COMMAND_PREFIX)) {
                try (var parsed = BulletinDistributorCodec.parseSettingsCommand(command)) {
                    topic = IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE;
                    type = parsed.protobufType();
                    payload = parsed.payload();
                }
            } else if (command.startsWith(BulletinDistributorCodec.TEST_BULLETIN_COMMAND_PREFIX)) {
                var parsed = BulletinDistributorCodec.parseTestBulletinCommand(command);
                topic = IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE;
                type = BulletinDistributorCodec.TYPE_ADD_BULLETIN;
                payload = BridgeIpcDispatcher.getInstance().createBulletinPayload(
                        parsed.title(),
                        parsed.body(),
                        parsed.sectionId(),
                        parsed.sectionDisplayName(),
                        true);
            } else if (command.startsWith("SEND_BULLETIN:")) {
                topic = IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE;
                type = BulletinDistributorCodec.TYPE_ADD_BULLETIN;
                String encoded = command.substring("SEND_BULLETIN:".length());
                if (encoded.isEmpty() || encoded.length() > 180_000) {
                    throw new IllegalArgumentException("Invalid bulletin command size");
                }
                payload = BridgeBase64.decode(encoded, BridgeBase64.NO_WRAP);
                if (payload.length == 0 || payload.length > 135_000) {
                    throw new IllegalArgumentException("Invalid bulletin payload size");
                }
                BulletinDistributorCodec.BulletinRequest decoded =
                        BulletinDistributorCodec.BulletinRequest.decode(payload);
                if (decoded.bulletin == null) {
                    throw new IllegalArgumentException("Missing bulletin payload");
                }
            } else {
                throw new IllegalArgumentException("Unsupported operational command");
            }
            message = new OutboundAppMessage(topic, type, payload, command.equals("REQUEST_FACE_COLLECTION")
                    || command.startsWith(CallRelayCodec.SNAPSHOT)
                    || command.startsWith(NativeSmsOutgoingCodec.RESULT)
                    || command.startsWith(NativeSmsRelayCodec.COMMAND)
                    || command.startsWith(NativeCallHistorySyncCodec.COMMAND)
                    || command.startsWith(NativeAddressBookSyncCodec.COMMAND)
                    || SoftwareUpdateSession.allows(command)
                    || WatchAccountsInfoCodec.COMMAND_FETCH_ANISETTE.equals(command)
                    || WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL.equals(command)
                    || command.equals(WifiNetworkSyncCodec.COMMAND)
                    || EventKitCalendarCommand.isCommand(command)
                    || ClockFaceDeltaCommand.matches(command), request);
            OutboundAppMessage outgoing = message;
            boolean accepted = OPERATIONAL_REQUESTS.accept(request, BridgeClock.elapsedRealtime(),
                    () -> offerOutbound(queue, outgoing));
            if (!accepted) {
                Arrays.fill(message.payload, (byte) 0);
                if (WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL.equals(command)) {
                    notifyAuthMaterialRejected(request.id(), "ANISETTE_BUSY");
                }
            }
        } catch (RuntimeException invalid) {
            if (message != null) Arrays.fill(message.payload, (byte) 0);
            publishCommandStatus(new BridgeCommandCodec.Status(request.id(), request.epoch(), BridgeCommandCodec.Stage.REJECTED));
            if (request != null && WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL.equals(request.command())) {
                notifyAuthMaterialRejected(request.id(), "ANISETTE_BUSY");
            }
        } finally { if (payload != null) Arrays.fill(payload, (byte) 0); }
    }

    private static void notifyAuthMaterialRejected(java.util.UUID requestId, String errorCode) {
        WatchAccountMaterialListener listener = watchAccountMaterialListener;
        if (listener != null && requestId != null) {
            try {
                listener.onAuthMaterial(requestId, false, errorCode, null, null);
            } catch (RuntimeException ignored) {
                // Never break command queueing on listener error.
            }
        }
    }

    static boolean offerOutbound(BlockingQueue<OutboundAppMessage> queue, OutboundAppMessage message) {
        if (message.request!=null && message.request.command().startsWith(NowPlayingCodec.SNAPSHOT)) {
            for (OutboundAppMessage old:queue) {
                if (old.request!=null && old.request.epoch().equals(message.request.epoch())
                        && old.request.command().startsWith(NowPlayingCodec.SNAPSHOT) && queue.remove(old)) {
                    OPERATIONAL_REQUESTS.mediaSuperseded(old.request);
                    Arrays.fill(old.payload,(byte)0);
                }
            }
        }
        if (queue.offer(message)) return true;
        if (message.accountSync != null) {
            publishCommandStatus(new BridgeCommandCodec.Status(
                    message.accountSync.requestId(),
                    message.accountSync.epoch(),
                    BridgeCommandCodec.Stage.REJECTED));
        }
        message.destroy();
        log("COMMAND INPUT REJECTED: bounded outbound queue is full; values logged=false.");
        return false;
    }

    private static final long HOST_START_TIME_MS = BridgeClock.elapsedRealtime();
    private static volatile long lastLogTimeMs = HOST_START_TIME_MS;

    static void log(String message) {
        // Release default drops per-packet traffic here, before it is formatted onto the helper pipe.
        if (!DiagnosticLogPolicy.shouldLog(message)) return;
        long now = BridgeClock.elapsedRealtime();
        long totalElapsed = now - HOST_START_TIME_MS;
        long delta = now - lastLogTimeMs;
        lastLogTimeMs = now;
        System.out.println(String.format(
                Locale.US,
                "[WatchHal] [T+%05dms|Δ%04dms] %s",
                totalElapsed,
                delta,
                message));
        System.out.flush();
    }

    static String safeMessage(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? "(no message)" : message;
    }

    /**
     * Owner override: Albert returned 200 with a full activation record and
     * the Watch never reported a rejection, but also never declared
     * PBBProtoActivationSucceeded, so the post-commit coordinator parks in
     * "awaiting ProxyActivation" while the Watch waits for the setup drive.
     * The next poll checkpoints ACTIVATION_CONFIRMED to resume the flow.
     */
    static final java.util.concurrent.atomic.AtomicBoolean
            PENDING_FORCE_ACTIVATION_CONFIRMED =
            new java.util.concurrent.atomic.AtomicBoolean();

    static void requestForceActivationConfirmed() {
        PENDING_FORCE_ACTIVATION_CONFIRMED.set(true);
    }

    /**
     * Diagnostic: republish the PairedSync completion defaults on the live
     * session, bypassing the coordinator's one-shot send guard. Used to probe
     * whether a repeated publication makes the Watch apply the state and fire
     * its sync-completion chain.
     */
    static final java.util.concurrent.atomic.AtomicBoolean
            PENDING_PUBLISH_PAIRED_SYNC =
            new java.util.concurrent.atomic.AtomicBoolean();

    static final AtomicBoolean PENDING_CLOSE_IKE_SESSION = new AtomicBoolean();
    static final AtomicBoolean PENDING_IDS_KEY_PROBE = new AtomicBoolean();
    static final AtomicBoolean PENDING_IDS_CONTROL_OPEN = new AtomicBoolean();
    static final java.util.concurrent.atomic.AtomicReference<NativeApplicationServiceDiscovery>
            PENDING_NATIVE_SNAPSHOT_DISCOVERY = new AtomicReference<>();

    static void requestPublishPairedSync() {
        PENDING_PUBLISH_PAIRED_SYNC.set(true);
    }

    /**
     * Diagnostic: queue one PBBridge type-19 sync progress/state update
     * (progress in [0,1], state uint32) for the live session.
     */
    static final java.util.concurrent.ConcurrentLinkedQueue<double[]>
            PENDING_SYNC_PROGRESS =
            new java.util.concurrent.ConcurrentLinkedQueue<>();

    static void requestSyncProgress(double progress, int state) {
        PENDING_SYNC_PROGRESS.add(new double[] {progress, state});
    }

    /**
     * Owner override: the durable ACTIVATION_CONFIRMED checkpoint was forced
     * on an earlier Watch erase cycle, so the current (freshly reset) Watch
     * is unactivated while the pipeline believes otherwise and never
     * re-asserts CanBeginActivation. The next poll downgrades the durable
     * checkpoint to IS_PAIRED_COMMITTED (keys and bond are preserved) and
     * replays the activation drive.
     */
    static final java.util.concurrent.atomic.AtomicBoolean
            PENDING_REDRIVE_ACTIVATION =
            new java.util.concurrent.atomic.AtomicBoolean();

    static void requestRedriveActivation() {
        PENDING_REDRIVE_ACTIVATION.set(true);
    }

    /**
     * Owner override: the Watch's gizmoDidFinishActivating (PBBridge
     * protobuf 4) already arrived and was consumed on a previous live
     * session — the Watch finished Buddy and will not re-report — so the
     * in-memory coordinator of the current session never latches the
     * setup-finished evidence. The next poll replays
     * onGizmoDidFinishActivating into the active coordinator; the regular
     * gate still requires our PairedSync completion publication (sending
     * it when needed), so the checkpoint order is preserved.
     */
    static final java.util.concurrent.atomic.AtomicBoolean
            PENDING_FORCE_SETUP_OBSERVED =
            new java.util.concurrent.atomic.AtomicBoolean();

    static void requestForceSetupObserved() {
        PENDING_FORCE_SETUP_OBSERVED.set(true);
    }

    /**
     * Owner override: the Watch activation state machine can be parked in a
     * state where CanBeginActivation is silently ignored (Setup no longer
     * observes the ability notification, or ActivationController sits in a
     * non-Idle state from a poisoned earlier drive). PBBridge message 15
     * (RetryActivation) forces _cleanup + Idle + _startActivation on the
     * Watch, so the next poll sends it and re-arms WAITING_SESSION_REQUEST.
     */
    static final java.util.concurrent.atomic.AtomicBoolean
            PENDING_RETRY_ACTIVATION =
            new java.util.concurrent.atomic.AtomicBoolean();

    static void requestRetryActivation() {
        PENDING_RETRY_ACTIVATION.set(true);
    }

    /** Resets all process-wide session flags and queues between sessions or tests. */
    static void resetSessionControls() {
        COMPANION_DISCOVERY.set(false);
        EXPERIMENTAL_LEGACY_PAIRING.set(false);
        ACTIVE_STRATEGY_POLICY.set(StrategyPolicy.PRODUCTION_DEFAULT);
        COMPANION_WATCH_SELECTIONS.clear();
        PENDING_STALE_FLOW_SEEDS.clear();
        OPERATIONAL_REQUESTS.disconnect();
        FIND_MY_PHONE_RESULTS.clear();
        WC_OUTBOUND_COMMANDS.clear();
        PENDING_FORCE_ACTIVATION_CONFIRMED.set(false);
        PENDING_PUBLISH_PAIRED_SYNC.set(false);
        PENDING_CLOSE_IKE_SESSION.set(false);
        PENDING_IDS_KEY_PROBE.set(false);
        PENDING_IDS_CONTROL_OPEN.set(false);
        PENDING_NATIVE_SNAPSHOT_DISCOVERY.set(null);
        PENDING_SYNC_PROGRESS.clear();
        PENDING_REDRIVE_ACTIVATION.set(false);
        PENDING_FORCE_SETUP_OBSERVED.set(false);
        PENDING_RETRY_ACTIVATION.set(false);
        healthCommandHandler = null;
        controlChannelCrypto = null;
        watchAccountMaterialListener = null;
        desktopAccountCommandHandler = null;
    }

    /**
     * Persists a raw activation artifact (archived Watch request or Albert
     * response body) for offline analysis. Best-effort diagnostics only.
     */
    static void captureActivationArtifact(String label, byte[] data) {
        if (data == null || data.length == 0) return;
        try {
            File dir = BridgePaths.files().resolve("activation-capture").toFile();
            if (!dir.isDirectory() && !dir.mkdirs()) {
                log("ACTIVATION CAPTURE FAILED: cannot create " + dir.getAbsolutePath());
                return;
            }
            File out = java.nio.file.Files.createTempFile(dir.toPath(),
                    System.currentTimeMillis() + "-" + label + "-", ".bin").toFile();
            try (FileOutputStream stream = new FileOutputStream(out)) {
                stream.write(data);
            }
            log("ACTIVATION CAPTURE: wrote " + out.getName() + " bytes=" + data.length);
        } catch (Exception failure) {
            log("ACTIVATION CAPTURE FAILED: " + safeMessage(failure));
        }
    }

    /**
     * Re-serializes a successful activation response body into the canonical
     * form Albert signed (see ActivationResponseCanonicalizer) before the
     * bytes are queued for the Watch. Non-activation payloads pass through.
     */
    static MobileActivationHttpProxy.ProxyResponse canonicalizeActivationResponse(
            MobileActivationHttpProxy.ProxyResponse response) {
        try {
            ActivationResponseCanonicalizer.Result transformed =
                    ActivationResponseCanonicalizer.maybeTransform(response.body());
            if (!transformed.changed()) {
                log("ACTIVATION CANONICALIZE SKIPPED: " + transformed.note());
                return response;
            }
            log("ACTIVATION BODY CANONICALIZED: variant=" + transformed.variant()
                    + " in=" + transformed.inputLength()
                    + " out=" + transformed.body().length + ".");
            captureActivationArtifact(
                    "activation-delivered-body",
                    transformed.body());
            MobileActivationHttpProxy.ProxyResponse rebuilt =
                    MobileActivationHttpProxy.proxyResponseOf(
                            response.statusCode(),
                            transformed.body(),
                            response.archivedHeaders());
            response.destroy();
            return rebuilt;
        } catch (Exception failure) {
            log("ACTIVATION CANONICALIZE FAILED: " + safeMessage(failure)
                    + "; delivering raw body.");
            return response;
        }
    }

    /** Printable-ASCII excerpt for HTTP/protobuf diagnostics; escapes the rest. */
    static String printablePreview(byte[] data, int maxLength) {
        if (data == null || data.length == 0) return "";
        StringBuilder out = new StringBuilder(Math.min(data.length, maxLength));
        int limit = Math.min(data.length, maxLength);
        for (int i = 0; i < limit; i++) {
            int b = data[i] & 0xff;
            if (b >= 0x20 && b <= 0x7e) {
                out.append((char) b);
            } else if (b == '\n' || b == '\r' || b == '\t') {
                out.append(' ');
            } else {
                out.append(String.format(Locale.US, "\\x%02x", b));
            }
        }
        if (data.length > limit) out.append("…");
        return out.toString();
    }

    static String formatHexList(List<Integer> values) {
        StringBuilder output = new StringBuilder("[");
        for (int index = 0; index < values.size(); index++) {
            if (index != 0) {
                output.append(',');
            }
            output.append(String.format(
                    Locale.US,
                    "0x%04X",
                    values.get(index)));
        }
        return output.append(']').toString();
    }

    /** Dispatches stdin health commands from {@link HalCommandReader} to the desktop health controller. */
    interface HealthCommandHandler {
        void pullHealth();
        void backfillHealthHistory();
        void startLiveHeartRate();
        void stopLiveHeartRate();
        void triggerHeartRateMeasurement();
    }

    interface WatchAccountMaterialListener {
        void onAuthMaterial(
                java.util.UUID requestId,
                boolean ok,
                String errorCode,
                WatchAccountsInfoCodec.WatchAkDevice deviceCopy,
                WatchAnisetteCodec.AnisetteData anisetteCopy);
    }

    interface DesktopAccountCommandHandler {
        void handlePrivateAccountLine(String rawPayload);
    }

    private static volatile HealthCommandHandler healthCommandHandler;
    private static volatile IdsControlChannelCrypto controlChannelCrypto;
    private static volatile WatchAccountMaterialListener watchAccountMaterialListener;
    private static volatile DesktopAccountCommandHandler desktopAccountCommandHandler;

    static void setWatchAccountMaterialListener(WatchAccountMaterialListener listener) {
        watchAccountMaterialListener = listener;
    }

    static WatchAccountMaterialListener watchAccountMaterialListener() {
        return watchAccountMaterialListener;
    }

    static void setDesktopAccountCommandHandler(DesktopAccountCommandHandler handler) {
        desktopAccountCommandHandler = handler;
    }

    static void dispatchDesktopAccountCommand(String rawPayload) {
        DesktopAccountCommandHandler handler = desktopAccountCommandHandler;
        if (handler != null && rawPayload != null) {
            handler.handlePrivateAccountLine(rawPayload);
        }
    }

    static void setHealthCommandHandler(HealthCommandHandler handler) {
        healthCommandHandler = handler;
    }

    static void setHealthPullHandler(Runnable handler) {
        if (handler == null) {
            healthCommandHandler = null;
            return;
        }
        healthCommandHandler = new HealthCommandHandler() {
            @Override public void pullHealth() { handler.run(); }
            @Override public void backfillHealthHistory() { }
            @Override public void startLiveHeartRate() { }
            @Override public void stopLiveHeartRate() { }
            @Override public void triggerHeartRateMeasurement() { }
        };
    }

    static void triggerHealthPull() {
        HealthCommandHandler handler = healthCommandHandler;
        if (handler != null) {
            handler.pullHealth();
        }
    }

    static void triggerHealthHistoryBackfill() {
        HealthCommandHandler handler = healthCommandHandler;
        if (handler != null) {
            handler.backfillHealthHistory();
        }
    }

    static void triggerStartLiveHeartRate() {
        HealthCommandHandler handler = healthCommandHandler;
        if (handler != null) {
            handler.startLiveHeartRate();
        }
    }

    static void triggerStopLiveHeartRate() {
        HealthCommandHandler handler = healthCommandHandler;
        if (handler != null) {
            handler.stopLiveHeartRate();
        }
    }

    static void triggerHeartRateMeasurement() {
        HealthCommandHandler handler = healthCommandHandler;
        if (handler != null) {
            handler.triggerHeartRateMeasurement();
        }
    }

    static void setControlChannelCrypto(IdsControlChannelCrypto crypto) {
        controlChannelCrypto = crypto;
    }

    static IdsControlChannelCrypto controlChannelCrypto() {
        return controlChannelCrypto;
    }

}
