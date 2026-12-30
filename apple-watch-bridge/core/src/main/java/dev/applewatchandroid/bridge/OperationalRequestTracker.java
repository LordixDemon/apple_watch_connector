package dev.applewatchandroid.bridge;

import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import static dev.applewatchandroid.bridge.BridgeCommandCodec.Stage.*;

/** Session-scoped IDs: deduplication, expiry, and exact IDS application correlation. */
final class OperationalRequestTracker {
    static final int TERMINAL_AT_APP_ACK = -2;
    private static final long TIMEOUT_MS = 60_000;
    private final int capacity;
    private final Consumer<BridgeCommandCodec.Status> output;
    private final LinkedHashMap<UUID, Entry> entries = new LinkedHashMap<>();
    private UUID epoch;
    private static final class Entry {
        final UUID id, epoch;
        final long deadlineMs;
        final boolean callState, diagnosticInventory, mediaRequest, clockRequest, accountsSync;
        BridgeCommandCodec.Stage stage = HAL_ACCEPTED;
        String messageUuid, topic;
        int responseType = -1;
        Entry(BridgeCommandCodec.Request request) {
            id = request.id();
            epoch = request.epoch();
            deadlineMs = request.deadlineMs();
            callState = request.command().startsWith(CallRelayCodec.SNAPSHOT);
            diagnosticInventory = SysdiagnoseArchiveInventory.COMMAND.equals(request.command());
            mediaRequest = media(request);
            clockRequest = request.command().startsWith(NativeAlarmIntentCodec.COMMAND)
                    || request.command().startsWith(NativeTimerIntentCodec.COMMAND);
            accountsSync = false;
        }
        Entry(UUID id, UUID epoch, long deadlineMs) {
            this.id = id;
            this.epoch = epoch;
            this.deadlineMs = deadlineMs;
            this.callState = false;
            this.diagnosticInventory = false;
            this.mediaRequest = false;
            this.clockRequest = false;
            this.accountsSync = true;
        }
        boolean pending() {
            return stage == HAL_ACCEPTED
                    || stage == IDS_QUEUED
                    || (stage == APP_ACK_RECEIVED && responseType != TERMINAL_AT_APP_ACK);
        }
        boolean isTerminal() {
            return !pending();
        }
    }
    OperationalRequestTracker(int capacity, Consumer<BridgeCommandCodec.Status> output) {
        if (capacity < 1 || output == null) throw new IllegalArgumentException();
        this.capacity = capacity; this.output = output;
    }
    synchronized UUID newEpoch() {
        disconnect(); entries.clear(); epoch = UUID.randomUUID(); return epoch;
    }
    synchronized void disconnect() {
        for (Entry entry : entries.values()) {
            if (entry.pending()) emit(entry, entry.stage == HAL_ACCEPTED ? EXPIRED : UNKNOWN);
        }
        epoch = null;
    }
    synchronized boolean accept(BridgeCommandCodec.Request request, long now, BooleanSupplier enqueue) {
        expire(now);
        if (!request.epoch().equals(epoch) || now >= request.deadlineMs()) {
            output.accept(new BridgeCommandCodec.Status(request.id(), request.epoch(), EXPIRED)); return false;
        }
        long maxTimeout = EventKitCalendarCommand.isCommand(request.command())
                ? EventKitCalendarCommand.REQUEST_TIMEOUT_MS : TIMEOUT_MS;
        if (request.deadlineMs() - now > maxTimeout) {
            output.accept(new BridgeCommandCodec.Status(request.id(), request.epoch(), REJECTED)); return false;
        }
        Entry existing = entries.get(request.id());
        if (existing != null) {
            // Never resend an already accepted ID, including terminal operations.
            output.accept(new BridgeCommandCodec.Status(request.id(), request.epoch(), existing.stage)); return false;
        }
        if (entries.size() >= capacity) {
            Iterator<Entry> iterator = entries.values().iterator();
            while (iterator.hasNext()) {
                Entry entry = iterator.next();
                if (!entry.pending() && (entry.deadlineMs <= now
                        || entry.callState
                            && request.command().startsWith(CallRelayCodec.SNAPSHOT))) iterator.remove();
            }
        }
        if (entries.size() >= capacity) {
            Iterator<Entry> iterator = entries.values().iterator();
            while (iterator.hasNext() && entries.size() >= capacity) {
                Entry entry = iterator.next();
                if (entry.isTerminal() && entry.mediaRequest) iterator.remove();
            }
        }
        if (entries.size() >= capacity) {
            Iterator<Entry> iterator = entries.values().iterator();
            while (iterator.hasNext() && entries.size() >= capacity) {
                Entry entry = iterator.next();
                if (entry.isTerminal()) iterator.remove();
            }
        }
        if (entries.size() >= capacity || !enqueue.getAsBoolean()) {
            output.accept(new BridgeCommandCodec.Status(request.id(), request.epoch(), REJECTED)); return false;
        }
        Entry entry = new Entry(request); entries.put(request.id(), entry);
        emit(entry, HAL_ACCEPTED); return true;
    }
    synchronized boolean canSend(BridgeCommandCodec.Request request, long now) {
        expire(now);
        Entry entry = entries.get(request.id());
        return request.epoch().equals(epoch) && entry != null && entry.stage == HAL_ACCEPTED;
    }
    synchronized void idsQueued(BridgeCommandCodec.Request request, String topic, String messageUuid, int responseType) {
        Entry entry = entries.get(request.id());
        if (entry == null || !request.epoch().equals(epoch) || entry.stage != HAL_ACCEPTED) return;
        if (topic == null || messageUuid == null || messageUuid.isEmpty()) { emit(entry, UNKNOWN); return; }
        entry.topic = topic; entry.messageUuid = messageUuid; entry.responseType = responseType;
        emit(entry, IDS_QUEUED);
    }
    synchronized void appAck(String topic, String responseId, long now) {
        expire(now);
        Entry entry = matching(topic, responseId);
        if (entry != null && entry.stage == IDS_QUEUED) emit(entry, APP_ACK_RECEIVED);
    }
    synchronized void appResponse(String topic, String responseId, int protobufType, boolean response, long now) {
        expire(now);
        Entry entry = matching(topic, responseId);
        if (response && entry != null && entry.responseType == protobufType
                && (entry.stage == IDS_QUEUED || entry.stage == APP_ACK_RECEIVED)) emit(entry, APP_RESPONSE_RECEIVED);
    }
    synchronized void completeAppSyncRequest(UUID requestId, boolean success, long now) {
        expire(now);
        if (requestId == null) return;
        Entry entry = entries.get(requestId);
        if (entry != null && entry.epoch.equals(epoch)
                && AppSyncConduitCodec.isTopic(entry.topic)
                && (entry.stage == IDS_QUEUED || entry.stage == APP_ACK_RECEIVED)) {
            emit(entry, success ? APP_RESPONSE_RECEIVED : FAILED);
        }
    }
    synchronized void completeAppInstallConsumed(BridgeCommandCodec.Request request) {
        if (request == null || !WatchAppInstallCodec.isAppInstallCommand(request.command())) {
            throw new IllegalArgumentException("Not a Watch app install command");
        }
        Entry entry = entries.get(request.id());
        if (entry != null && request.epoch().equals(epoch) && entry.stage == HAL_ACCEPTED) {
            emit(entry, HAL_CONSUMED);
        }
    }
    synchronized void completeNssStorageRequest(UUID requestId, boolean success, long now) {
        expire(now);
        if (requestId == null) return;
        Entry entry = entries.get(requestId);
        if (entry != null && entry.epoch.equals(epoch)
                && NanoSystemSettingsDiagnostics.TOPIC.equals(entry.topic)
                && (entry.responseType == NanoSystemSettingsDiagnostics.USAGE_RESPONSE
                        || entry.responseType == NanoSystemSettingsDiagnostics.PURGE_USAGE_RESPONSE)
                && (entry.stage == IDS_QUEUED || entry.stage == APP_ACK_RECEIVED)) {
            emit(entry, success ? APP_RESPONSE_RECEIVED : FAILED);
        }
    }
    private void completeTopicRequest(
            UUID requestId,
            UUID expectedEpoch,
            String expectedTopic,
            Integer expectedResponseType,
            boolean requireAccountsSync,
            boolean success,
            long now) {
        expire(now);
        if (requestId == null || expectedEpoch == null || !expectedEpoch.equals(this.epoch)) {
            return;
        }
        Entry entry = entries.get(requestId);
        if (entry != null
                && (!requireAccountsSync || entry.accountsSync)
                && entry.epoch.equals(this.epoch)
                && expectedTopic.equals(entry.topic)
                && (expectedResponseType == null || entry.responseType == expectedResponseType.intValue())
                && (entry.stage == IDS_QUEUED || entry.stage == APP_ACK_RECEIVED)) {
            emit(entry, success ? APP_RESPONSE_RECEIVED : FAILED);
        }
    }
    synchronized void completeNssAccountsRequest(UUID requestId, UUID expectedEpoch, boolean success, long now) {
        completeTopicRequest(
                requestId, expectedEpoch, NanoSystemSettingsDiagnostics.TOPIC,
                Integer.valueOf(NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_RESPONSE), false, success, now);
    }
    synchronized void completeAnisetteRequest(UUID requestId, UUID expectedEpoch, boolean success, long now) {
        completeTopicRequest(
                requestId, expectedEpoch, IdsApplicationRoute.ANISETTE_SERVICE,
                Integer.valueOf(0), false, success, now);
    }
    synchronized boolean acceptAccountsSync(UUID requestId, UUID expectedEpoch, long deadlineMs, long now) {
        expire(now);
        if (requestId == null || expectedEpoch == null) {
            return false;
        }
        if (this.epoch == null || !expectedEpoch.equals(this.epoch)) {
            output.accept(new BridgeCommandCodec.Status(requestId, expectedEpoch, REJECTED));
            return false;
        }
        if (now >= deadlineMs) {
            output.accept(new BridgeCommandCodec.Status(requestId, expectedEpoch, EXPIRED));
            return false;
        }
        if (deadlineMs - now > TIMEOUT_MS || entries.containsKey(requestId)) {
            output.accept(new BridgeCommandCodec.Status(requestId, expectedEpoch, REJECTED));
            return false;
        }
        if (entries.size() >= capacity) {
            Iterator<Entry> iterator = entries.values().iterator();
            while (iterator.hasNext() && entries.size() >= capacity) {
                Entry entry = iterator.next();
                if (entry.isTerminal()) {
                    iterator.remove();
                }
            }
        }
        if (entries.size() >= capacity) {
            output.accept(new BridgeCommandCodec.Status(requestId, expectedEpoch, REJECTED));
            return false;
        }
        Entry entry = new Entry(requestId, expectedEpoch, deadlineMs);
        entries.put(requestId, entry);
        emit(entry, HAL_ACCEPTED);
        return true;
    }
    synchronized void idsQueuedAccountsSync(UUID requestId, UUID expectedEpoch, String messageUuid) {
        if (requestId == null || expectedEpoch == null || !expectedEpoch.equals(this.epoch)) {
            return;
        }
        Entry entry = entries.get(requestId);
        if (entry == null || !entry.accountsSync || !entry.epoch.equals(this.epoch) || entry.stage != HAL_ACCEPTED) {
            return;
        }
        if (messageUuid == null || messageUuid.isEmpty()) {
            emit(entry, UNKNOWN);
            return;
        }
        entry.topic = IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE;
        entry.responseType = 0;
        entry.messageUuid = messageUuid;
        emit(entry, IDS_QUEUED);
    }
    synchronized void failAccountsSync(UUID requestId, UUID expectedEpoch) {
        if (requestId == null || expectedEpoch == null || !expectedEpoch.equals(this.epoch)) {
            return;
        }
        Entry entry = entries.get(requestId);
        if (entry != null && entry.accountsSync && entry.epoch.equals(this.epoch) && entry.pending()) {
            emit(entry, entry.stage == HAL_ACCEPTED ? FAILED : UNKNOWN);
        }
    }
    synchronized void completeAccountsSyncRequest(UUID requestId, UUID expectedEpoch, boolean success, long now) {
        completeTopicRequest(
                requestId, expectedEpoch, IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE,
                Integer.valueOf(0), true, success, now);
    }
    synchronized void completeWalletRequest(UUID requestId, UUID expectedEpoch, boolean success, long now) {
        completeTopicRequest(
                requestId, expectedEpoch, IdsApplicationRoute.PASSBOOK_GENERAL_SERVICE,
                null, false, success, now);
    }
    synchronized boolean expectsResponse(String topic, String responseId, int responseType, long now) {
        expire(now);
        Entry entry = matching(topic, responseId);
        return entry != null && entry.responseType == responseType
                && (entry.stage == IDS_QUEUED || entry.stage == APP_ACK_RECEIVED);
    }
    /** Sysdiagnose type 7 is a new IDS request, with our nonce in its validated
     * archive rather than an IDS response UUID. Only this read-only command
     * accepts payload correlation; it cannot complete another operation. */
    synchronized void diagnosticInventoryResponse(UUID requestId, long now) {
        expire(now);
        Entry entry = entries.get(requestId);
        if (entry != null && entry.epoch.equals(epoch)
                && entry.diagnosticInventory
                && SysdiagnoseArchiveInventory.TOPIC.equals(entry.topic)
                && entry.responseType == SysdiagnoseArchiveInventory.LIST_RESULT
                && (entry.stage == IDS_QUEUED || entry.stage == APP_ACK_RECEIVED)) {
            emit(entry, APP_RESPONSE_RECEIVED);
        }
    }
    synchronized void phoneWakeConsumed(BridgeCommandCodec.Request request) {
        if (!WatchUnlockSession.WAKE_COMMAND.equals(request.command())) throw new IllegalArgumentException("Not a display wake");
        Entry entry=entries.get(request.id());
        if(entry!=null && request.epoch().equals(epoch) && entry.stage==HAL_ACCEPTED)emit(entry,HAL_CONSUMED);
    }
    synchronized boolean isClockResponse(String topic, String responseId, int type, boolean response, long now) {
        if (!response || !NativeTimerIntentCodec.TOPIC.equals(topic) || type != NativeTimerIntentCodec.RESPONSE_TYPE) return false;
        expire(now);
        Entry entry = matching(topic, responseId);
        return entry != null && entry.epoch.equals(epoch) && now < entry.deadlineMs && entry.responseType == type
                && (entry.stage == IDS_QUEUED || entry.stage == APP_ACK_RECEIVED || entry.stage == APP_RESPONSE_RECEIVED)
                && entry.clockRequest;
    }
    synchronized void clockLocalConsumed(BridgeCommandCodec.Request request) {
        String command = request.command();
        if (!WorldClockSourceIpc.COMMAND.equals(command) && !command.startsWith(AndroidAlarmCodec.COMMAND)
                && !command.startsWith(AndroidTimerControlCodec.COMMAND)) {
            throw new IllegalArgumentException("Expected a local Clock request");
        }
        Entry entry = entries.get(request.id());
        if (entry != null && request.epoch().equals(epoch) && entry.stage == HAL_ACCEPTED) emit(entry, HAL_CONSUMED);
    }
    private Entry matching(String topic, String responseId) {
        if (topic == null || responseId == null) return null;
        for (Entry entry : entries.values()) {
            if (topic.equals(entry.topic) && responseId.equals(entry.messageUuid)) return entry;
        }
        return null;
    }
    synchronized void mediaConsumed(BridgeCommandCodec.Request request) {
        if (!media(request)) throw new IllegalArgumentException("Not a local media command");
        Entry entry = entries.get(request.id());
        if (entry != null && request.epoch().equals(epoch) && entry.stage == HAL_ACCEPTED) emit(entry, HAL_CONSUMED);
    }
    synchronized void mediaSuperseded(BridgeCommandCodec.Request request) {
        if (!request.command().startsWith(NowPlayingCodec.SNAPSHOT)) throw new IllegalArgumentException("Not a media snapshot");
        Entry entry=entries.get(request.id());
        if (entry!=null && request.epoch().equals(epoch) && entry.stage==HAL_ACCEPTED) emit(entry,EXPIRED);
    }
    private static boolean media(BridgeCommandCodec.Request request) {
        return request.command().startsWith(NowPlayingCodec.SNAPSHOT) || request.command().startsWith(NowPlayingCodec.RESULT);
    }
    synchronized void counterpartConsumed(BridgeCommandCodec.Request request) {
        if (!WeatherCompanionCatalog.COMMAND.equals(request.command())
                && !WeatherCompanionCatalog.CALENDAR_ONLY_COMMAND.equals(request.command())
                && !WeatherCompanionCatalog.DISABLE.equals(request.command()))
            throw new IllegalArgumentException("Not a local service command");
        Entry entry = entries.get(request.id());
        if (entry != null && request.epoch().equals(epoch) && entry.stage == HAL_ACCEPTED) emit(entry, HAL_CONSUMED);
    }
    synchronized void callStateConsumed(BridgeCommandCodec.Request request) {
        Entry entry = entries.get(request.id());
        if (entry != null && entry.callState && entry.stage == HAL_ACCEPTED && request.epoch().equals(epoch)) {
            emit(entry, HAL_CONSUMED);
        }
    }
    synchronized void failed(BridgeCommandCodec.Request request) {
        Entry entry = entries.get(request.id());
        if (entry != null && entry.pending()) emit(entry, entry.stage == HAL_ACCEPTED ? FAILED : UNKNOWN);
    }
    /** Marks a pending long multi-frame operation terminal before publishing its final status. */
    synchronized boolean complete(UUID requestId, UUID requestEpoch, BridgeCommandCodec.Stage stage) {
        if (requestId == null || requestEpoch == null || stage == null || this.epoch == null) return false;
        Entry entry = entries.get(requestId);
        if (entry == null || !entry.epoch.equals(this.epoch) || !entry.epoch.equals(requestEpoch)
                || !entry.pending()) {
            return false;
        }
        entry.stage = stage;
        return true;
    }
    /** Returns true while the tracked request is still active, expiring overdue entries first. */
    synchronized boolean isPending(BridgeCommandCodec.Request request, long now) {
        if (request == null || this.epoch == null || !request.epoch().equals(this.epoch)) return false;
        expire(now);
        Entry entry = entries.get(request.id());
        return entry != null && entry.epoch.equals(this.epoch) && entry.pending();
    }
    synchronized void expire(long now) {
        for (Entry entry : entries.values()) {
            if (entry.pending() && now >= entry.deadlineMs) {
                emit(entry, entry.stage == HAL_ACCEPTED ? EXPIRED : UNKNOWN);
            }
        }
    }
    private void emit(Entry entry, BridgeCommandCodec.Stage stage) {
        entry.stage = stage;
        output.accept(new BridgeCommandCodec.Status(entry.id, entry.epoch, stage));
    }
}
