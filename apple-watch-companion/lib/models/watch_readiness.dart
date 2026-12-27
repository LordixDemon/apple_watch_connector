import 'watch_json_helpers.dart';

const int kWatchReadinessMaxJsonBytes = 16 * 1024;

/// Merged live Watch + offline local host probe readiness snapshot (`§1.4B`).
final class WatchReadinessSnapshot {
  static const Set<String> _allowedKeys = {
    'schemaVersion',
    'pair',
    'epoch',
    'revision',
    'updatedAtMs',
    'passcodeKnown',
    'hasPasscodeSet',
    'isPasscodeLocked',
    'unlockWithPhoneEnabled',
    'passcodeSource',
    'internetRelayEnabled',
    'internetRelayLegacyS3',
    'proxyAnnouncementAcknowledged',
    'activeRelayFlows',
    'totalRelayFlowsConnected',
    'totalRelayFlowsFailed',
    'socksProxyConfigured',
    'socksProxyHostRulesCount',
    'lastProbeAtMs',
    'applePayEndpointReachable',
    'apnsEndpointReachable',
    'appStoreBagReachable',
    'appStoreCdnReachable',
    'probeViaSocksProxy',
    'lastProbeErrorCode',
  };

  static const Set<String> _validPasscodeSources = {
    'passbook_provisioning',
    'continuity_auth',
    'none',
  };

  final String? pair;
  final String? epoch;
  final int revision;
  final int updatedAtMs;
  final bool live;
  final bool passcodeKnown;
  final bool? hasPasscodeSet;
  final bool? isPasscodeLocked;
  final bool? unlockWithPhoneEnabled;
  final String passcodeSource;
  final bool internetRelayEnabled;
  final bool internetRelayLegacyS3;
  final bool proxyAnnouncementAcknowledged;
  final int activeRelayFlows;
  final int totalRelayFlowsConnected;
  final int totalRelayFlowsFailed;
  final bool socksProxyConfigured;
  final int socksProxyHostRulesCount;
  final int lastProbeAtMs;
  final bool? applePayEndpointReachable;
  final bool? apnsEndpointReachable;
  final bool? appStoreBagReachable;
  final bool? appStoreCdnReachable;
  final bool probeViaSocksProxy;
  final String? lastProbeErrorCode;

  const WatchReadinessSnapshot({
    this.pair,
    this.epoch,
    this.revision = 0,
    this.updatedAtMs = 0,
    this.live = false,
    this.passcodeKnown = false,
    this.hasPasscodeSet,
    this.isPasscodeLocked,
    this.unlockWithPhoneEnabled,
    this.passcodeSource = 'none',
    this.internetRelayEnabled = false,
    this.internetRelayLegacyS3 = false,
    this.proxyAnnouncementAcknowledged = false,
    this.activeRelayFlows = 0,
    this.totalRelayFlowsConnected = 0,
    this.totalRelayFlowsFailed = 0,
    this.socksProxyConfigured = false,
    this.socksProxyHostRulesCount = 0,
    this.lastProbeAtMs = 0,
    this.applePayEndpointReachable,
    this.apnsEndpointReachable,
    this.appStoreBagReachable,
    this.appStoreCdnReachable,
    this.probeViaSocksProxy = false,
    this.lastProbeErrorCode,
  });

  bool get hasCompletedProbe => lastProbeAtMs > 0;

  /// Clears ONLY live Watch fields while preserving offline probe reachability results.
  WatchReadinessSnapshot withoutWatchState() => WatchReadinessSnapshot(
    revision: revision,
    updatedAtMs: lastProbeAtMs,
    live: false,
    lastProbeAtMs: lastProbeAtMs,
    applePayEndpointReachable: applePayEndpointReachable,
    apnsEndpointReachable: apnsEndpointReachable,
    appStoreBagReachable: appStoreBagReachable,
    appStoreCdnReachable: appStoreCdnReachable,
    probeViaSocksProxy: probeViaSocksProxy,
    lastProbeErrorCode: lastProbeErrorCode,
  );

  static WatchReadinessSnapshot? fromBridgeResponse(Object? response) =>
      unpackWatchBridgeResponse<WatchReadinessSnapshot>(
        response,
        liveKey: 'watchReadinessLive',
        jsonKey: 'watchReadinessJson',
        mapKey: 'watchReadiness',
        fromJsonString: fromJsonString,
        fromJsonMap: fromJsonMap,
      );

  /// Extracts an optional readiness snapshot embedded in `refreshWatchReadiness` receipts
  /// regardless of whether `status` is `QUEUED` or `REJECTED` (`RATE_LIMITED`).
  static WatchReadinessSnapshot? fromOptionalEmbedded(
    Map<Object?, Object?> map,
  ) {
    final live = map.containsKey('watchReadinessLive')
        ? map['watchReadinessLive'] == true
        : true;
    final rawJson = map['watchReadinessJson'];
    if (rawJson is String) {
      return fromJsonString(rawJson, live: live);
    }
    final rawMap = map['watchReadiness'];
    if (rawMap is Map<Object?, Object?>) {
      return fromJsonMap(rawMap, live: live);
    }
    return null;
  }

  static WatchReadinessSnapshot? fromJsonString(
    String raw, {
    required bool live,
  }) {
    final decoded = decodeBoundedWatchJsonMap(
      raw,
      kWatchReadinessMaxJsonBytes,
      rejectControlChars: true,
    );
    if (decoded == null) return null;
    return fromJsonMap(decoded, live: live);
  }

  static WatchReadinessSnapshot? fromJsonMap(
    Map<Object?, Object?> map, {
    required bool live,
  }) {
    if (!hasOnlyAllowedWatchKeys(map, _allowedKeys)) return null;
    if (map['schemaVersion'] != 1) return null;

    final (pairOk, pair) = parseWatchOptionalPattern(
      map['pair'],
      kWatchUuidPattern,
    );
    final (epochOk, epoch) = parseWatchOptionalPattern(
      map['epoch'],
      kWatchUuidPattern,
    );
    final revision = parseWatchSafeInt(map['revision']);
    final updatedAtMs = parseWatchEpochMs(map['updatedAtMs']);
    final passcodeKnown = map['passcodeKnown'];
    final (hasPassOk, hasPasscodeSet) = parseWatchOptionalBool(
      map['hasPasscodeSet'],
    );
    final (lockedOk, isPasscodeLocked) = parseWatchOptionalBool(
      map['isPasscodeLocked'],
    );
    final (unlockOk, unlockWithPhoneEnabled) = parseWatchOptionalBool(
      map['unlockWithPhoneEnabled'],
    );
    final passcodeSource = map['passcodeSource'];
    final relayEnabled = map['internetRelayEnabled'];
    final relayLegacy = map['internetRelayLegacyS3'];
    final proxyAck = map['proxyAnnouncementAcknowledged'];
    final activeFlows = parseWatchSafeInt(map['activeRelayFlows']);
    final totalConnected = parseWatchSafeInt(map['totalRelayFlowsConnected']);
    final totalFailed = parseWatchSafeInt(map['totalRelayFlowsFailed']);
    final socksConfigured = map['socksProxyConfigured'];
    final socksRules = parseWatchSafeInt(map['socksProxyHostRulesCount']);
    final lastProbeAtMs = parseWatchEpochMs(map['lastProbeAtMs']);
    final (apOk, applePayReachable) = parseWatchOptionalBool(
      map['applePayEndpointReachable'],
    );
    final (apnsOk, apnsReachable) = parseWatchOptionalBool(
      map['apnsEndpointReachable'],
    );
    final (bagOk, appStoreBagReachable) = parseWatchOptionalBool(
      map['appStoreBagReachable'],
    );
    final (cdnOk, appStoreCdnReachable) = parseWatchOptionalBool(
      map['appStoreCdnReachable'],
    );
    final probeViaSocks = map['probeViaSocksProxy'];
    final (probeErrOk, lastProbeErrorCode) = parseWatchOptionalPattern(
      map['lastProbeErrorCode'],
      kWatchUpperErrorCodePattern,
    );

    if (!pairOk ||
        !epochOk ||
        revision == null ||
        updatedAtMs == null ||
        passcodeKnown is! bool ||
        !hasPassOk ||
        !lockedOk ||
        !unlockOk ||
        passcodeSource is! String ||
        !_validPasscodeSources.contains(passcodeSource) ||
        relayEnabled is! bool ||
        relayLegacy is! bool ||
        proxyAck is! bool ||
        activeFlows == null ||
        totalConnected == null ||
        totalFailed == null ||
        socksConfigured is! bool ||
        socksRules == null ||
        lastProbeAtMs == null ||
        !apOk ||
        !apnsOk ||
        !bagOk ||
        !cdnOk ||
        probeViaSocks is! bool ||
        !probeErrOk) {
      return null;
    }

    final effectiveLive = live && pair != null && epoch != null;
    return WatchReadinessSnapshot(
      pair: pair,
      epoch: epoch,
      revision: revision,
      updatedAtMs: updatedAtMs,
      live: effectiveLive,
      passcodeKnown: passcodeKnown,
      hasPasscodeSet: passcodeKnown ? hasPasscodeSet : null,
      isPasscodeLocked: passcodeKnown ? isPasscodeLocked : null,
      unlockWithPhoneEnabled: passcodeKnown ? unlockWithPhoneEnabled : null,
      passcodeSource: passcodeSource,
      internetRelayEnabled: relayEnabled,
      internetRelayLegacyS3: relayLegacy,
      proxyAnnouncementAcknowledged: proxyAck,
      activeRelayFlows: activeFlows,
      totalRelayFlowsConnected: totalConnected,
      totalRelayFlowsFailed: totalFailed,
      socksProxyConfigured: socksConfigured,
      socksProxyHostRulesCount: socksRules,
      lastProbeAtMs: lastProbeAtMs,
      applePayEndpointReachable: applePayReachable,
      apnsEndpointReachable: apnsReachable,
      appStoreBagReachable: appStoreBagReachable,
      appStoreCdnReachable: appStoreCdnReachable,
      probeViaSocksProxy: probeViaSocks,
      lastProbeErrorCode: lastProbeErrorCode,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchReadinessSnapshot &&
          pair == other.pair &&
          epoch == other.epoch &&
          revision == other.revision &&
          updatedAtMs == other.updatedAtMs &&
          live == other.live &&
          passcodeKnown == other.passcodeKnown &&
          hasPasscodeSet == other.hasPasscodeSet &&
          isPasscodeLocked == other.isPasscodeLocked &&
          unlockWithPhoneEnabled == other.unlockWithPhoneEnabled &&
          passcodeSource == other.passcodeSource &&
          internetRelayEnabled == other.internetRelayEnabled &&
          internetRelayLegacyS3 == other.internetRelayLegacyS3 &&
          proxyAnnouncementAcknowledged ==
              other.proxyAnnouncementAcknowledged &&
          activeRelayFlows == other.activeRelayFlows &&
          totalRelayFlowsConnected == other.totalRelayFlowsConnected &&
          totalRelayFlowsFailed == other.totalRelayFlowsFailed &&
          socksProxyConfigured == other.socksProxyConfigured &&
          socksProxyHostRulesCount == other.socksProxyHostRulesCount &&
          lastProbeAtMs == other.lastProbeAtMs &&
          applePayEndpointReachable == other.applePayEndpointReachable &&
          apnsEndpointReachable == other.apnsEndpointReachable &&
          appStoreBagReachable == other.appStoreBagReachable &&
          appStoreCdnReachable == other.appStoreCdnReachable &&
          probeViaSocksProxy == other.probeViaSocksProxy &&
          lastProbeErrorCode == other.lastProbeErrorCode;

  @override
  int get hashCode => Object.hashAll([
    pair,
    epoch,
    revision,
    updatedAtMs,
    live,
    passcodeKnown,
    hasPasscodeSet,
    isPasscodeLocked,
    unlockWithPhoneEnabled,
    passcodeSource,
    internetRelayEnabled,
    internetRelayLegacyS3,
    proxyAnnouncementAcknowledged,
    activeRelayFlows,
    totalRelayFlowsConnected,
    totalRelayFlowsFailed,
    socksProxyConfigured,
    socksProxyHostRulesCount,
    lastProbeAtMs,
    applePayEndpointReachable,
    apnsEndpointReachable,
    appStoreBagReachable,
    appStoreCdnReachable,
    probeViaSocksProxy,
    lastProbeErrorCode,
  ]);
}

/// Offline-capable Readiness metadata projected in flat camelCase connection broadcasts (`§1.4C`).
final class WatchReadinessMetadata {
  final int? seq;
  final String? pair;
  final String? epoch;
  final int? revision;
  final int? observedAt;
  final bool passcodeKnown;
  final bool? hasPasscodeSet;
  final bool proxyAck;
  final int lastProbeAt;

  const WatchReadinessMetadata({
    this.seq,
    this.pair,
    this.epoch,
    this.revision,
    this.observedAt,
    this.passcodeKnown = false,
    this.hasPasscodeSet,
    this.proxyAck = false,
    this.lastProbeAt = 0,
  });

  bool get observed =>
      revision != null || lastProbeAt > 0 || passcodeKnown || proxyAck;

  /// Clears ONLY Watch-bound fields while preserving offline probe metadata.
  WatchReadinessMetadata withoutWatchState() => WatchReadinessMetadata(
    seq: seq,
    revision: revision,
    observedAt: lastProbeAt > 0 ? lastProbeAt : observedAt,
    lastProbeAt: lastProbeAt,
  );

  factory WatchReadinessMetadata.fromBridge(Map data) {
    final seq = parseWatchSeq(data['watchReadinessSeq']);
    final revision = parseWatchSafeInt(data['watchReadinessRevision']);
    final observedAt = parseWatchEpochMs(data['watchReadinessObservedAt']);
    final lastProbeAt =
        parseWatchEpochMs(data['watchReadinessLastProbeAt']) ?? 0;

    final connected = data['connected'] == true;
    if (!connected) {
      return WatchReadinessMetadata(
        seq: seq,
        revision: revision,
        observedAt: observedAt,
        lastProbeAt: lastProbeAt,
      );
    }

    final pair = parseWatchOptionalUuid(data['watchReadinessPair']);
    final epoch = parseWatchOptionalUuid(data['watchReadinessEpoch']);
    final passcodeKnown = data['watchReadinessPasscodeKnown'] == true;
    final rawHasPasscode = data['watchReadinessHasPasscodeSet'];
    final hasPasscodeSet = passcodeKnown && rawHasPasscode is bool
        ? rawHasPasscode
        : null;
    final proxyAck = data['watchReadinessProxyAck'] == true;

    return WatchReadinessMetadata(
      seq: seq,
      pair: pair,
      epoch: epoch,
      revision: revision,
      observedAt: observedAt,
      passcodeKnown: passcodeKnown,
      hasPasscodeSet: hasPasscodeSet,
      proxyAck: proxyAck,
      lastProbeAt: lastProbeAt,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchReadinessMetadata &&
          seq == other.seq &&
          pair == other.pair &&
          epoch == other.epoch &&
          revision == other.revision &&
          observedAt == other.observedAt &&
          passcodeKnown == other.passcodeKnown &&
          hasPasscodeSet == other.hasPasscodeSet &&
          proxyAck == other.proxyAck &&
          lastProbeAt == other.lastProbeAt;

  @override
  int get hashCode => Object.hash(
    seq,
    pair,
    epoch,
    revision,
    observedAt,
    passcodeKnown,
    hasPasscodeSet,
    proxyAck,
    lastProbeAt,
  );
}
