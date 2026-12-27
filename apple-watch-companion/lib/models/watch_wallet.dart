import 'package:flutter/foundation.dart';
import 'watch_json_helpers.dart';

const int kWatchWalletMaxPassBytes = 8 * 1024 * 1024;
const int kWatchWalletFastPathMaxBytes = 4 * 1024 * 1024;
const int kWatchWalletChunkBytes = 64 * 1024;
const int kWatchWalletMaxJsonBytes = 128 * 1024;
const int kWatchReadinessMaxJsonBytes = 16 * 1024;
const int kWatchWalletMaxPasses = 128;
const int kWatchWalletMaxPassTypeIdChars = 180;
const int kWatchWalletMaxOrgNameChars = 160;
const int kWatchWalletMaxLogoTextChars = 160;

final RegExp _canonicalWalletUniqueIdPattern = RegExp(
  r'^[A-Za-z0-9+\-]{27}=$',
);
final RegExp _snapshotUniqueIdPattern = RegExp(r'^[\x21-\x7E]{1,128}$');
final RegExp _upperErrorCodePattern = RegExp(r'^[A-Z0-9_]{1,64}$');

/// Validates a canonical `_PKGeneratePassUniqueID` (`^[A-Za-z0-9+\-]{27}=$`).
bool isValidCanonicalWalletUniqueId(String value) =>
    _canonicalWalletUniqueIdPattern.hasMatch(value);

/// Wallet pass sync lifecycle phase (`§1.4A`).
enum WatchWalletSyncPhase {
  idle('IDLE'),
  reconciling('RECONCILING'),
  pushing('PUSHING'),
  removing('REMOVING'),
  synced('SYNCED'),
  error('ERROR');

  final String wireName;
  const WatchWalletSyncPhase(this.wireName);

  bool get isActive =>
      this == reconciling || this == pushing || this == removing;

  static WatchWalletSyncPhase? fromWire(Object? raw) {
    if (raw is! String) return null;
    for (final value in values) {
      if (value.wireName == raw) return value;
    }
    return null;
  }
}

/// Supported Apple Wallet pass styles (`§1.4A`).
enum WatchWalletPassStyle {
  boardingPass('boardingPass'),
  coupon('coupon'),
  eventTicket('eventTicket'),
  storeCard('storeCard'),
  generic('generic');

  final String wireName;
  const WatchWalletPassStyle(this.wireName);

  static WatchWalletPassStyle? fromWire(Object? raw) {
    if (raw is! String) return null;
    for (final value in values) {
      if (value.wireName == raw) return value;
    }
    return null;
  }
}

/// Local picked `.pkpass` metadata (never retains file bytes in memory).
final class PickedWalletPassFile {
  final String path;
  final String name;
  final int totalBytes;
  final String sha256;
  final bool isTemporaryFile;

  const PickedWalletPassFile({
    required this.path,
    required this.name,
    required this.totalBytes,
    required this.sha256,
    required this.isTemporaryFile,
  });
}

/// Local companion `.pkpass` upload progress before/while Watch sync starts.
enum WatchWalletLocalUploadStage {
  idle,
  preparing,
  uploading,
  finalizing,
  queued,
  cancelled,
  failed,
}

final class WatchWalletLocalUploadState {
  final WatchWalletLocalUploadStage stage;
  final String? fileName;
  final int bytesSent;
  final int totalBytes;
  final String? uploadId;
  final String? requestId;
  final String? errorCode;

  const WatchWalletLocalUploadState({
    this.stage = WatchWalletLocalUploadStage.idle,
    this.fileName,
    this.bytesSent = 0,
    this.totalBytes = 0,
    this.uploadId,
    this.requestId,
    this.errorCode,
  });

  bool get isBusy =>
      stage == WatchWalletLocalUploadStage.preparing ||
      stage == WatchWalletLocalUploadStage.uploading ||
      stage == WatchWalletLocalUploadStage.finalizing;

  double get progress {
    if (totalBytes <= 0) return 0;
    return (bytesSent / totalBytes).clamp(0.0, 1.0);
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchWalletLocalUploadState &&
          stage == other.stage &&
          fileName == other.fileName &&
          bytesSent == other.bytesSent &&
          totalBytes == other.totalBytes &&
          uploadId == other.uploadId &&
          requestId == other.requestId &&
          errorCode == other.errorCode;

  @override
  int get hashCode => Object.hash(
    stage,
    fileName,
    bytesSent,
    totalBytes,
    uploadId,
    requestId,
    errorCode,
  );
}

/// Unified command receipt returned by Wallet & Readiness IPC/FFI calls (`§1.4D`).
final class WatchWalletCommandReceipt {
  final String status;
  final bool accepted;
  final String? requestId;
  final String? uploadId;
  final int? byteOffset;
  final int? totalBytes;
  final String? errorCode;
  final WatchReadinessSnapshot? readiness;

  const WatchWalletCommandReceipt({
    required this.status,
    required this.accepted,
    this.requestId,
    this.uploadId,
    this.byteOffset,
    this.totalBytes,
    this.errorCode,
    this.readiness,
  });

  factory WatchWalletCommandReceipt.fromBridge(Object? receipt) {
    if (receipt is! Map) {
      return const WatchWalletCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
      );
    }
    final rawStatus = receipt['status'];
    final status = rawStatus is String ? rawStatus : 'UNAVAILABLE';
    final rawAccepted = receipt['accepted'];
    final accepted = rawAccepted is bool
        ? rawAccepted
        : (status == 'OK' ||
              status == 'QUEUED' ||
              status == 'UPLOADING' ||
              status == 'CANCELLED');
    final rawRequestId = receipt['requestId'];
    final requestId = rawRequestId is String && isValidWatchUuid(rawRequestId)
        ? rawRequestId
        : null;
    final rawUploadId = receipt['uploadId'];
    final uploadId = rawUploadId is String && isValidWatchUuid(rawUploadId)
        ? rawUploadId
        : null;
    final byteOffset = parseWatchSafeInt(receipt['byteOffset']);
    final totalBytes = parseWatchSafeInt(receipt['totalBytes']);
    final rawErr = receipt['errorCode'];
    final errorCode = rawErr?.toString();
    final readiness = WatchReadinessSnapshot.fromOptionalEmbedded(receipt);
    return WatchWalletCommandReceipt(
      status: status,
      accepted: accepted,
      requestId: requestId,
      uploadId: uploadId,
      byteOffset: byteOffset,
      totalBytes: totalBytes,
      errorCode: errorCode,
      readiness: readiness,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchWalletCommandReceipt &&
          status == other.status &&
          accepted == other.accepted &&
          requestId == other.requestId &&
          uploadId == other.uploadId &&
          byteOffset == other.byteOffset &&
          totalBytes == other.totalBytes &&
          errorCode == other.errorCode &&
          readiness == other.readiness;

  @override
  int get hashCode => Object.hash(
    status,
    accepted,
    requestId,
    uploadId,
    byteOffset,
    totalBytes,
    errorCode,
    readiness,
  );
}

/// Sanitized Wallet pass summary (zero PII: no serialNumber/authToken/barcode/NFC payload).
final class WatchWalletPassItem {
  static const Set<String> _allowedKeys = {
    'uniqueId',
    'passTypeIdentifier',
    'organizationName',
    'description',
    'logoText',
    'passStyle',
    'expirationDate',
    'hasBarcode',
    'hasNfc',
    'fileSizeBytes',
    'source',
  };

  final String uniqueId;
  final String passTypeIdentifier;
  final String organizationName;
  final String description;
  final String? logoText;
  final WatchWalletPassStyle passStyle;
  final String? expirationDate;
  final bool hasBarcode;
  final bool hasNfc;
  final int fileSizeBytes;
  final String source;

  const WatchWalletPassItem({
    required this.uniqueId,
    required this.passTypeIdentifier,
    required this.organizationName,
    required this.description,
    this.logoText,
    required this.passStyle,
    this.expirationDate,
    required this.hasBarcode,
    required this.hasNfc,
    required this.fileSizeBytes,
    required this.source,
  });

  bool get canRemoveFromCompanion => isValidCanonicalWalletUniqueId(uniqueId);

  static WatchWalletPassItem? fromJsonMap(Object? raw) {
    if (raw is! Map) return null;
    for (final key in raw.keys) {
      if (key is! String || !_allowedKeys.contains(key)) return null;
    }
    final uniqueId = raw['uniqueId'];
    final passTypeIdentifier = raw['passTypeIdentifier'];
    final orgName = cleanWatchText(
      raw['organizationName'],
      kWatchWalletMaxOrgNameChars,
    );
    final rawDescription = raw['description'];
    final passStyle = WatchWalletPassStyle.fromWire(raw['passStyle']);
    final hasBarcode = raw['hasBarcode'];
    final hasNfc = raw['hasNfc'];
    final fileSizeBytes = parseWatchSafeInt(raw['fileSizeBytes']);
    final source = raw['source'];
    if (uniqueId is! String ||
        !_snapshotUniqueIdPattern.hasMatch(uniqueId) ||
        passTypeIdentifier is! String ||
        passTypeIdentifier.isEmpty ||
        passTypeIdentifier.length > kWatchWalletMaxPassTypeIdChars ||
        kWatchControlCharsPattern.hasMatch(passTypeIdentifier) ||
        orgName == null ||
        rawDescription is! String ||
        rawDescription.length > 256 ||
        kWatchControlCharsPattern.hasMatch(rawDescription) ||
        passStyle == null ||
        hasBarcode is! bool ||
        hasNfc is! bool ||
        fileSizeBytes == null ||
        fileSizeBytes > kWatchWalletMaxPassBytes ||
        (source != 'companion' && source != 'watch')) {
      return null;
    }
    final (logoOk, logoText) = parseWatchOptionalText(
      raw['logoText'],
      kWatchWalletMaxLogoTextChars,
    );
    final (expOk, expirationDate) = parseWatchOptionalText(
      raw['expirationDate'],
      64,
    );
    if (!logoOk || !expOk) return null;
    return WatchWalletPassItem(
      uniqueId: uniqueId,
      passTypeIdentifier: passTypeIdentifier,
      organizationName: orgName,
      description: rawDescription.trim(),
      logoText: logoText,
      passStyle: passStyle,
      expirationDate: expirationDate,
      hasBarcode: hasBarcode,
      hasNfc: hasNfc,
      fileSizeBytes: fileSizeBytes,
      source: source,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchWalletPassItem &&
          uniqueId == other.uniqueId &&
          passTypeIdentifier == other.passTypeIdentifier &&
          organizationName == other.organizationName &&
          description == other.description &&
          logoText == other.logoText &&
          passStyle == other.passStyle &&
          expirationDate == other.expirationDate &&
          hasBarcode == other.hasBarcode &&
          hasNfc == other.hasNfc &&
          fileSizeBytes == other.fileSizeBytes &&
          source == other.source;

  @override
  int get hashCode => Object.hash(
    uniqueId,
    passTypeIdentifier,
    organizationName,
    description,
    logoText,
    passStyle,
    expirationDate,
    hasBarcode,
    hasNfc,
    fileSizeBytes,
    source,
  );
}

/// Live Watch Wallet snapshot (`§1.4A`).
final class WatchWalletSnapshot {
  static const Set<String> _allowedKeys = {
    'schemaVersion',
    'pair',
    'epoch',
    'revision',
    'updatedAtMs',
    'syncPhase',
    'reconciled',
    'syncStateVersion',
    'passCount',
    'lastErrorCode',
    'activeTransferUniqueId',
    'activeTransferProgressPct',
    'passes',
  };

  final String pair;
  final String epoch;
  final int revision;
  final int updatedAtMs;
  final bool live;
  final WatchWalletSyncPhase syncPhase;
  final bool reconciled;
  final int syncStateVersion;
  final int passCount;
  final String? lastErrorCode;
  final String? activeTransferUniqueId;
  final int activeTransferProgressPct;
  final List<WatchWalletPassItem> passes;

  const WatchWalletSnapshot({
    required this.pair,
    required this.epoch,
    required this.revision,
    required this.updatedAtMs,
    required this.live,
    required this.syncPhase,
    required this.reconciled,
    required this.syncStateVersion,
    required this.passCount,
    this.lastErrorCode,
    this.activeTransferUniqueId,
    this.activeTransferProgressPct = 0,
    this.passes = const [],
  });

  WatchWalletSnapshot asOfflineReadOnly() => !live
      ? this
      : WatchWalletSnapshot(
          pair: pair,
          epoch: epoch,
          revision: revision,
          updatedAtMs: updatedAtMs,
          live: false,
          syncPhase: syncPhase,
          reconciled: reconciled,
          syncStateVersion: syncStateVersion,
          passCount: passCount,
          lastErrorCode: lastErrorCode,
          activeTransferUniqueId: activeTransferUniqueId,
          activeTransferProgressPct: activeTransferProgressPct,
          passes: passes,
        );

  static WatchWalletSnapshot? fromBridgeResponse(Object? response) =>
      unpackWatchBridgeResponse<WatchWalletSnapshot>(
        response,
        liveKey: 'watchWalletLive',
        jsonKey: 'watchWalletJson',
        mapKey: 'watchWallet',
        fromJsonString: fromJsonString,
        fromJsonMap: fromJsonMap,
      );

  static WatchWalletSnapshot? fromJsonString(
    String raw, {
    required bool live,
  }) {
    final decoded = decodeBoundedWatchJsonMap(
      raw,
      kWatchWalletMaxJsonBytes,
      rejectControlChars: true,
    );
    if (decoded == null) return null;
    return fromJsonMap(decoded, live: live);
  }

  static WatchWalletSnapshot? fromJsonMap(
    Map<Object?, Object?> map, {
    required bool live,
  }) {
    for (final key in map.keys) {
      if (key is! String || !_allowedKeys.contains(key)) return null;
    }
    if (map['schemaVersion'] != 1) return null;
    final pair = map['pair'];
    final epoch = map['epoch'];
    final revision = parseWatchSafeInt(map['revision']);
    final updatedAtMs = parseWatchEpochMs(map['updatedAtMs']);
    final syncPhase = WatchWalletSyncPhase.fromWire(map['syncPhase']);
    final reconciled = map['reconciled'];
    final syncStateVersion = parseWatchSafeInt(map['syncStateVersion']);
    final passCount = parseWatchSafeInt(map['passCount']);
    final progressPct = parseWatchSafeInt(map['activeTransferProgressPct']);
    final rawPasses = map['passes'];
    if (pair is! String ||
        !isValidWatchUuid(pair) ||
        epoch is! String ||
        !isValidWatchUuid(epoch) ||
        revision == null ||
        updatedAtMs == null ||
        syncPhase == null ||
        reconciled is! bool ||
        syncStateVersion == null ||
        syncStateVersion > 16 ||
        passCount == null ||
        passCount > kWatchWalletMaxPasses ||
        progressPct == null ||
        progressPct > 100 ||
        rawPasses is! List ||
        rawPasses.length > kWatchWalletMaxPasses ||
        passCount != rawPasses.length) {
      return null;
    }

    String? lastErrorCode;
    final rawErr = map['lastErrorCode'];
    if (rawErr != null) {
      if (rawErr is! String || !_upperErrorCodePattern.hasMatch(rawErr)) {
        return null;
      }
      lastErrorCode = rawErr;
    }

    String? activeTransferUniqueId;
    final rawActiveUid = map['activeTransferUniqueId'];
    if (rawActiveUid != null) {
      if (rawActiveUid is! String ||
          !_snapshotUniqueIdPattern.hasMatch(rawActiveUid)) {
        return null;
      }
      activeTransferUniqueId = rawActiveUid;
    }

    final passes = <WatchWalletPassItem>[];
    for (final item in rawPasses) {
      final parsed = WatchWalletPassItem.fromJsonMap(item);
      if (parsed == null) return null;
      passes.add(parsed);
    }

    return WatchWalletSnapshot(
      pair: pair,
      epoch: epoch,
      revision: revision,
      updatedAtMs: updatedAtMs,
      live: live,
      syncPhase: syncPhase,
      reconciled: reconciled,
      syncStateVersion: syncStateVersion,
      passCount: passCount,
      lastErrorCode: lastErrorCode,
      activeTransferUniqueId: activeTransferUniqueId,
      activeTransferProgressPct: progressPct,
      passes: List<WatchWalletPassItem>.unmodifiable(passes),
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchWalletSnapshot &&
          pair == other.pair &&
          epoch == other.epoch &&
          revision == other.revision &&
          updatedAtMs == other.updatedAtMs &&
          live == other.live &&
          syncPhase == other.syncPhase &&
          reconciled == other.reconciled &&
          syncStateVersion == other.syncStateVersion &&
          passCount == other.passCount &&
          lastErrorCode == other.lastErrorCode &&
          activeTransferUniqueId == other.activeTransferUniqueId &&
          activeTransferProgressPct == other.activeTransferProgressPct &&
          listEquals(passes, other.passes);

  @override
  int get hashCode => Object.hash(
    pair,
    epoch,
    revision,
    updatedAtMs,
    live,
    syncPhase,
    reconciled,
    syncStateVersion,
    passCount,
    lastErrorCode,
    activeTransferUniqueId,
    activeTransferProgressPct,
    Object.hashAll(passes),
  );
}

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
  static WatchReadinessSnapshot? fromOptionalEmbedded(Map<Object?, Object?> map) {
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

  static (bool valid, bool? value) _optBool(Object? raw) {
    if (raw == null) return (true, null);
    if (raw is bool) return (true, raw);
    return (false, null);
  }

  static WatchReadinessSnapshot? fromJsonMap(
    Map<Object?, Object?> map, {
    required bool live,
  }) {
    for (final key in map.keys) {
      if (key is! String || !_allowedKeys.contains(key)) return null;
    }
    if (map['schemaVersion'] != 1) return null;

    String? pair;
    final rawPair = map['pair'];
    if (rawPair != null) {
      if (rawPair is! String || !isValidWatchUuid(rawPair)) return null;
      pair = rawPair;
    }

    String? epoch;
    final rawEpoch = map['epoch'];
    if (rawEpoch != null) {
      if (rawEpoch is! String || !isValidWatchUuid(rawEpoch)) return null;
      epoch = rawEpoch;
    }

    final revision = parseWatchSafeInt(map['revision']);
    final updatedAtMs = parseWatchEpochMs(map['updatedAtMs']);
    final passcodeKnown = map['passcodeKnown'];
    final (hasPassOk, hasPasscodeSet) = _optBool(map['hasPasscodeSet']);
    final (lockedOk, isPasscodeLocked) = _optBool(map['isPasscodeLocked']);
    final (unlockOk, unlockWithPhoneEnabled) = _optBool(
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
    final (apOk, applePayReachable) = _optBool(
      map['applePayEndpointReachable'],
    );
    final (apnsOk, apnsReachable) = _optBool(map['apnsEndpointReachable']);
    final (bagOk, appStoreBagReachable) = _optBool(map['appStoreBagReachable']);
    final (cdnOk, appStoreCdnReachable) = _optBool(map['appStoreCdnReachable']);
    final probeViaSocks = map['probeViaSocksProxy'];

    if (revision == null ||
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
        probeViaSocks is! bool) {
      return null;
    }

    String? lastProbeErrorCode;
    final rawProbeErr = map['lastProbeErrorCode'];
    if (rawProbeErr != null) {
      if (rawProbeErr is! String ||
          !_upperErrorCodePattern.hasMatch(rawProbeErr)) {
        return null;
      }
      lastProbeErrorCode = rawProbeErr;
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

/// Session-scoped Wallet metadata projected in flat camelCase connection broadcasts (`§1.4C`).
final class WatchWalletMetadata {
  final int? seq;
  final String? pair;
  final String? epoch;
  final int? revision;
  final int? observedAt;
  final WatchWalletSyncPhase? syncPhase;
  final bool reconciled;
  final int passCount;

  const WatchWalletMetadata({
    this.seq,
    this.pair,
    this.epoch,
    this.revision,
    this.observedAt,
    this.syncPhase,
    this.reconciled = false,
    this.passCount = 0,
  });

  bool get observed => observedAt != null && revision != null;

  factory WatchWalletMetadata.fromBridge(Map data) {
    if (data['connected'] != true) {
      return const WatchWalletMetadata();
    }
    String? validUuid(Object? raw) =>
        raw is String && isValidWatchUuid(raw) ? raw : null;
    final rawSeq = data['watchWalletSeq'];
    final seq = rawSeq is int && rawSeq >= 0 ? rawSeq : null;
    final pair = validUuid(data['watchWalletPair']);
    final epoch = validUuid(data['watchWalletEpoch']);
    final revision = parseWatchSafeInt(data['watchWalletRevision']);
    final observedAt = parseWatchEpochMs(data['watchWalletObservedAt']);
    final syncPhase = WatchWalletSyncPhase.fromWire(
      data['watchWalletSyncPhase'],
    );
    final reconciled = data['watchWalletReconciled'] == true;
    final rawCount = parseWatchSafeInt(data['watchWalletPassCount']);
    final passCount = rawCount != null && rawCount <= kWatchWalletMaxPasses
        ? rawCount
        : 0;
    return WatchWalletMetadata(
      seq: seq,
      pair: pair,
      epoch: epoch,
      revision: revision,
      observedAt: observedAt,
      syncPhase: syncPhase,
      reconciled: reconciled,
      passCount: passCount,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchWalletMetadata &&
          seq == other.seq &&
          pair == other.pair &&
          epoch == other.epoch &&
          revision == other.revision &&
          observedAt == other.observedAt &&
          syncPhase == other.syncPhase &&
          reconciled == other.reconciled &&
          passCount == other.passCount;

  @override
  int get hashCode => Object.hash(
    seq,
    pair,
    epoch,
    revision,
    observedAt,
    syncPhase,
    reconciled,
    passCount,
  );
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
    final rawSeq = data['watchReadinessSeq'];
    final seq = rawSeq is int && rawSeq >= 0 ? rawSeq : null;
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

    String? validUuid(Object? raw) =>
        raw is String && isValidWatchUuid(raw) ? raw : null;
    final pair = validUuid(data['watchReadinessPair']);
    final epoch = validUuid(data['watchReadinessEpoch']);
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
