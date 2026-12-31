package dev.applewatchandroid.bridge;

import static dev.applewatchandroid.bridge.ProtocolHost.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/**
 * Phase M2 Watch Storage ({@code NSSUsage}) and Phase M3 Watch App Preferences
 * ({@code NanoPreferencesSync}) orchestration extracted from {@link ModernIdsAppServiceBridge}.
 * Strictly Android API 33 compatible.
 */
final class ModernIdsWatchStorageAndPrefsBridge {
    private final HalTransportSession session;
    private final ModernIdsSessionRunner runner;

    ModernIdsWatchStorageAndPrefsBridge(HalTransportSession session, ModernIdsSessionRunner runner) {
        this.session = session;
        this.runner = runner;
    }

    void handleStorageCommand(OutboundAppMessage msg, int remoteCid) throws Exception {
        if (!runner.operationalSnapshotPublished
                || session.activePairingSessionRecord == null
                || session.operationalPairingId == null
                || runner.clockFaceObservationEpoch == null
                || !msg.request.epoch().equals(runner.clockFaceObservationEpoch)) {
            throw new IllegalArgumentException("Watch storage command outside active transport");
        }
        OperationalSessionPolicy.requireMatchingActivatedPair(
                session.activePairingSessionRecord, session.operationalPairingId);
        UUID pair = UUID.fromString(session.operationalPairingId);
        UUID epoch = runner.clockFaceObservationEpoch;
        WatchStorageSession storage = runner.ensureWatchStorageSession(pair, epoch);
        String cmd = msg.request.command();
        long elapsedMs = BridgeClock.elapsedRealtime();
        if (WatchStorageCodec.COMMAND_REFRESH.equals(cmd)) {
            WatchStorageSession.RefreshPlan plan = storage.prepareRefresh(msg.request.id(), elapsedMs);
            if (!plan.shouldSend()) {
                OPERATIONAL_REQUESTS.idsQueued(
                        msg.request,
                        NanoSystemSettingsDiagnostics.TOPIC,
                        plan.coalescedMessageUuid(),
                        NanoSystemSettingsDiagnostics.USAGE_RESPONSE);
                log("WATCH STORAGE REFRESH coalesced onto in-flight NSSUsage scan; app names logged=false.");
            } else {
                sendWatchStorageProtobuf(
                        storage,
                        WatchStorageSession.Kind.USAGE_REQUEST,
                        new byte[0],
                        msg.request,
                        null,
                        remoteCid,
                        "WATCH STORAGE REFRESH TX");
                log("WATCH STORAGE REFRESH queued: NSS type=1 empty; app names logged=false.");
            }
        } else if (cmd.startsWith(WatchStorageCodec.COMMAND_PURGE_PREFIX)) {
            String bundleId = WatchStorageCodec.parsePurgeBundleId(cmd);
            byte[] purgePayload = storage.preparePurge(bundleId, elapsedMs);
            try {
                sendWatchStorageProtobuf(
                        storage,
                        WatchStorageSession.Kind.PURGE_BUNDLE,
                        purgePayload,
                        msg.request,
                        bundleId,
                        remoteCid,
                        "WATCH STORAGE PURGE TX");
                log("WATCH STORAGE PURGE queued: NSS type=3; bundleId logged=false.");
            } finally {
                HalTransportSession.wipe(purgePayload);
            }
        } else {
            throw new IllegalArgumentException("Unsupported Watch storage command");
        }
    }

    void sendWatchStorageProtobuf(
            WatchStorageSession storage,
            WatchStorageSession.Kind kind,
            byte[] payload,
            BridgeCommandCodec.Request request,
            String bundleId,
            int remoteCid,
            String label) throws Exception {
        int expectedType = kind == WatchStorageSession.Kind.PURGE_BUNDLE
                ? NanoSystemSettingsDiagnostics.PURGE_USAGE_REQUEST
                : NanoSystemSettingsDiagnostics.USAGE_REQUEST;
        int responseType = kind == WatchStorageSession.Kind.PURGE_BUNDLE
                ? NanoSystemSettingsDiagnostics.PURGE_USAGE_RESPONSE
                : NanoSystemSettingsDiagnostics.USAGE_RESPONSE;
        boolean processed = false;
        NormalLinkIdsSessionBridge.Output out = kind == WatchStorageSession.Kind.PURGE_BUNDLE
                ? runner.activeIdsBridge.sendWatchStoragePurge(payload)
                : runner.activeIdsBridge.sendApplicationProtobuf(
                        NanoSystemSettingsDiagnostics.TOPIC,
                        NanoSystemSettingsDiagnostics.USAGE_REQUEST,
                        payload);
        try {
            String messageUuid;
            try {
                messageUuid = ModernIdsAppServiceBridge.extractProtobufSentUuid(
                        out, NanoSystemSettingsDiagnostics.TOPIC, expectedType);
                if (messageUuid == null) {
                    throw new IllegalStateException("Watch storage protobuf had no IDS message UUID");
                }
            } catch (RuntimeException earlyFailure) {
                out.close();
                throw earlyFailure;
            }
            runner.outputProcessor.processModernIdsOutput(out, remoteCid, label);
            processed = true;
            storage.registerSent(
                    kind,
                    messageUuid,
                    request != null ? request.id() : null,
                    bundleId,
                    BridgeClock.elapsedRealtime());
            if (request != null) {
                OPERATIONAL_REQUESTS.idsQueued(
                        request,
                        NanoSystemSettingsDiagnostics.TOPIC,
                        messageUuid,
                        responseType);
            }
        } finally {
            if (processed) {
                runner.flushPendingIdsFrames(remoteCid);
            }
        }
    }

    void handleAppPrefsCommand(OutboundAppMessage msg, int remoteCid) throws Exception {
        if (!runner.operationalSnapshotPublished
                || session.activePairingSessionRecord == null
                || session.operationalPairingId == null
                || runner.clockFaceObservationEpoch == null
                || !msg.request.epoch().equals(runner.clockFaceObservationEpoch)) {
            throw new IllegalArgumentException("Watch app preferences command outside active transport");
        }
        OperationalSessionPolicy.requireMatchingActivatedPair(
                session.activePairingSessionRecord, session.operationalPairingId);
        UUID pair = UUID.fromString(session.operationalPairingId);
        WatchAppPreferencesCodec.UpdateDelta delta =
                WatchAppPreferencesCodec.parseUpdateCommand(msg.request.command());
        WatchAppPreferencesMirror mirror = appPreferencesMirror(pair);
        boolean processed = false;
        try (WatchAppPreferencesMirror.StagedUpdate staged =
                     mirror.stageUpdate(delta, runner.clockFaceObservationEpoch, System.currentTimeMillis())) {
            byte[] payload = staged.npsProtobufPayload();
            NormalLinkIdsSessionBridge.Output out;
            try {
                out = runner.activeIdsBridge.sendApplicationProtobuf(
                        IdsApplicationRoute.PREFERENCE_SYNC_SERVICE,
                        PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS,
                        payload);
            } finally {
                HalTransportSession.wipe(payload);
            }
            String messageUuid;
            try {
                messageUuid = ModernIdsAppServiceBridge.extractProtobufSentUuid(
                        out,
                        IdsApplicationRoute.PREFERENCE_SYNC_SERVICE,
                        PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS);
                if (messageUuid == null) {
                    throw new IllegalStateException("Watch app preferences protobuf had no IDS message UUID");
                }
            } catch (RuntimeException earlyFailure) {
                out.close();
                throw earlyFailure;
            }
            runner.outputProcessor.processModernIdsOutput(out, remoteCid, "WATCH APP PREFS TX");
            processed = true;
            OPERATIONAL_REQUESTS.idsQueued(
                    msg.request,
                    IdsApplicationRoute.PREFERENCE_SYNC_SERVICE,
                    messageUuid,
                    OperationalRequestTracker.TERMINAL_AT_APP_ACK);
            try {
                mirror.commitStagedUpdate(staged);
                publishAppPreferencesMirror();
            } catch (IOException localPersistFailure) {
                log("WATCH APP PREFS mirror commit/publish warning; IDS request remains queued; values logged=false.");
            }
            log("WATCH APP PREFS TX queued: kind=" + delta.kind() + "; values logged=false.");
        } finally {
            if (processed) {
                runner.flushPendingIdsFrames(remoteCid);
            }
        }
    }

    WatchAppPreferencesMirror appPreferencesMirror(UUID pair) throws IOException {
        if (runner.appPreferencesMirror == null
                || !runner.appPreferencesMirror.available()
                || !pair.equals(runner.appPreferencesMirrorPair)) {
            if (runner.appPreferencesMirror != null) {
                runner.appPreferencesMirror.destroy();
                runner.appPreferencesMirror = null;
                runner.appPreferencesMirrorPair = null;
            }
            WatchAppPreferencesMirror next = new WatchAppPreferencesMirror(BridgePaths.files(), pair);
            runner.appPreferencesMirror = next;
            runner.appPreferencesMirrorPair = pair;
        }
        return runner.appPreferencesMirror;
    }

    void handleWeatherLocationsCommand(OutboundAppMessage msg, int remoteCid) throws Exception {
        if (!runner.operationalSnapshotPublished
                || session.activePairingSessionRecord == null
                || session.operationalPairingId == null
                || runner.clockFaceObservationEpoch == null
                || !msg.request.epoch().equals(runner.clockFaceObservationEpoch)) {
            throw new IllegalArgumentException("Watch weather locations command outside active transport");
        }
        OperationalSessionPolicy.requireMatchingActivatedPair(
                session.activePairingSessionRecord, session.operationalPairingId);
        UUID pair = UUID.fromString(session.operationalPairingId);
        List<NativeWeatherLocationsCodec.City> cities =
                NativeWeatherLocationsCodec.parseCommandCities(msg.request.command());
        WeatherLocationsMirror mirror = weatherLocationsMirror(pair);
        boolean processed = false;
        try (WeatherLocationsMirror.StagedPublish staged =
                     mirror.stagePublish(cities, System.currentTimeMillis())) {
            byte[] preparedWeather = staged.npsProtobufPayload();
            NormalLinkIdsSessionBridge.Output out;
            try {
                out = runner.activeIdsBridge.sendApplicationProtobuf(
                        msg.topic,
                        msg.protobufType,
                        preparedWeather);
            } finally {
                HalTransportSession.wipe(preparedWeather);
            }
            String messageUuid;
            try {
                messageUuid = ModernIdsAppServiceBridge.extractProtobufSentUuid(
                        out,
                        IdsApplicationRoute.PREFERENCE_SYNC_SERVICE,
                        PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS);
                if (messageUuid == null) {
                    throw new IllegalStateException("Watch weather locations protobuf had no IDS message UUID");
                }
            } catch (RuntimeException earlyFailure) {
                out.close();
                throw earlyFailure;
            }
            runner.outputProcessor.processModernIdsOutput(out, remoteCid, "NORMAL OUTBOUND APP TX");
            processed = true;
            OPERATIONAL_REQUESTS.idsQueued(
                    msg.request,
                    msg.topic,
                    messageUuid,
                    OperationalRequestTracker.TERMINAL_AT_APP_ACK);
            try {
                mirror.commitStagedPublish(staged);
            } catch (IOException localPersistFailure) {
                log("WEATHER LOCATIONS mirror commit warning; IDS request remains queued; names/coords logged=false.");
            }
            log("WEATHER LOCATIONS TX: count=" + cities.size() + "; names/coords logged=false.");
        } finally {
            if (processed) {
                runner.flushPendingIdsFrames(remoteCid);
            }
        }
    }

    WeatherLocationsMirror weatherLocationsMirror(UUID pair) throws IOException {
        if (runner.weatherLocationsMirror == null
                || !runner.weatherLocationsMirror.available()
                || !pair.equals(runner.weatherLocationsMirrorPair)) {
            if (runner.weatherLocationsMirror != null) {
                runner.weatherLocationsMirror.destroy();
                runner.weatherLocationsMirror = null;
                runner.weatherLocationsMirrorPair = null;
            }
            WeatherLocationsMirror next = new WeatherLocationsMirror(BridgePaths.files(), pair);
            runner.weatherLocationsMirror = next;
            runner.weatherLocationsMirrorPair = pair;
        }
        return runner.weatherLocationsMirror;
    }

    void publishAppPreferencesMirror() throws IOException {
        if (!runner.operationalSnapshotPublished
                || session.operationalPairingId == null
                || runner.clockFaceObservationEpoch == null) {
            return;
        }
        WatchAppPreferencesMirror mirror = appPreferencesMirror(UUID.fromString(session.operationalPairingId));
        if (!mirror.hasState()) {
            return;
        }
        WatchAppPreferencesCodec.Snapshot snapshot = mirror.snapshot(runner.clockFaceObservationEpoch, true);
        byte[] utf8 = WatchAppPreferencesCodec.encodeUtf8(snapshot);
        try {
            System.out.println(WatchAppPreferencesCodec.BRIDGE_PREFIX + new String(utf8, StandardCharsets.UTF_8));
            System.out.flush();
        } finally {
            HalTransportSession.wipe(utf8);
        }
    }
}
