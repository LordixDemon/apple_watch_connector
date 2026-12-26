import 'dart:convert';
import 'package:flutter/foundation.dart';

/// Verified M4 WatchKit `.ipa`/`.app` installer lifecycle phase.
enum WatchAppInstallPhase {
  openingChannel('OPENING_CHANNEL'),
  stage1Placeholder('STAGE1_PLACEHOLDER'),
  stage2Transferring('STAGE2_TRANSFERRING'),
  stage2Installing('STAGE2_INSTALLING'),
  cancelling('CANCELLING'),
  completed('COMPLETED'),
  failed('FAILED'),
  cancelled('CANCELLED');

  final String wireName;
  const WatchAppInstallPhase(this.wireName);

  bool get isTerminal =>
      this == WatchAppInstallPhase.completed ||
      this == WatchAppInstallPhase.failed ||
      this == WatchAppInstallPhase.cancelled;

  bool get isActive => !isTerminal;

  bool get canCancel =>
      this == WatchAppInstallPhase.openingChannel ||
      this == WatchAppInstallPhase.stage1Placeholder ||
      this == WatchAppInstallPhase.stage2Transferring ||
      this == WatchAppInstallPhase.stage2Installing;

  static WatchAppInstallPhase? fromWire(Object? raw) => switch (raw) {
    'OPENING_CHANNEL' => WatchAppInstallPhase.openingChannel,
    'STAGE1_PLACEHOLDER' => WatchAppInstallPhase.stage1Placeholder,
    'STAGE2_TRANSFERRING' => WatchAppInstallPhase.stage2Transferring,
    'STAGE2_INSTALLING' => WatchAppInstallPhase.stage2Installing,
    'CANCELLING' => WatchAppInstallPhase.cancelling,
    'COMPLETED' => WatchAppInstallPhase.completed,
    'FAILED' => WatchAppInstallPhase.failed,
    'CANCELLED' => WatchAppInstallPhase.cancelled,
    _ => null,
  };
}

/// Result of optional embedded provisioning profile UDID check against Watch.
enum WatchAppProfileUdidStatus {
  matched('MATCHED'),
  mismatch('MISMATCH'),
  enterprise('ENTERPRISE'),
  unchecked('UNCHECKED'),
  none('NONE');

  final String wireName;
  const WatchAppProfileUdidStatus(this.wireName);

  static WatchAppProfileUdidStatus? fromWire(Object? raw) => switch (raw) {
    'MATCHED' => WatchAppProfileUdidStatus.matched,
    'MISMATCH' => WatchAppProfileUdidStatus.mismatch,
    'ENTERPRISE' => WatchAppProfileUdidStatus.enterprise,
    'UNCHECKED' => WatchAppProfileUdidStatus.unchecked,
    'NONE' => WatchAppProfileUdidStatus.none,
    _ => null,
  };
}

/// Local companion upload stage before the Watch-side ACX transfer takes over.
enum WatchAppLocalUploadStage {
  idle,
  preparing,
  uploading,
  finalizing,
  queued,
  failed,
  cancelled,
}

/// Local companion staging & upload state shown before Watch progress arrives.
final class WatchAppLocalUploadState {
  final WatchAppLocalUploadStage stage;
  final String? fileName;
  final int bytesSent;
  final int totalBytes;
  final String? uploadId;
  final String? requestId;
  final String? bundleId;
  final String? displayName;
  final String? shortVersion;
  final WatchAppProfileUdidStatus? profileUdidStatus;
  final String? errorCode;
  final String? detail;

  const WatchAppLocalUploadState({
    this.stage = WatchAppLocalUploadStage.idle,
    this.fileName,
    this.bytesSent = 0,
    this.totalBytes = 0,
    this.uploadId,
    this.requestId,
    this.bundleId,
    this.displayName,
    this.shortVersion,
    this.profileUdidStatus,
    this.errorCode,
    this.detail,
  });

  bool get isBusy =>
      stage == WatchAppLocalUploadStage.preparing ||
      stage == WatchAppLocalUploadStage.uploading ||
      stage == WatchAppLocalUploadStage.finalizing;

  double get progress =>
      totalBytes > 0 ? (bytesSent / totalBytes).clamp(0.0, 1.0) : 0.0;

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchAppLocalUploadState &&
          stage == other.stage &&
          fileName == other.fileName &&
          bytesSent == other.bytesSent &&
          totalBytes == other.totalBytes &&
          uploadId == other.uploadId &&
          requestId == other.requestId &&
          bundleId == other.bundleId &&
          displayName == other.displayName &&
          shortVersion == other.shortVersion &&
          profileUdidStatus == other.profileUdidStatus &&
          errorCode == other.errorCode &&
          detail == other.detail;

  @override
  int get hashCode => Object.hash(
    stage,
    fileName,
    bytesSent,
    totalBytes,
    uploadId,
    requestId,
    bundleId,
    displayName,
    shortVersion,
    profileUdidStatus,
    errorCode,
    detail,
  );
}

/// Result of picking a WatchKit `.ipa`/`.zip` package via platform file picker.
final class PickedWatchAppPackage {
  final String path;
  final String name;
  final int totalBytes;
  final String? sha256;
  final bool isTemporaryFile;

  const PickedWatchAppPackage({
    required this.path,
    required this.name,
    required this.totalBytes,
    this.sha256,
    this.isTemporaryFile = false,
  });

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is PickedWatchAppPackage &&
          path == other.path &&
          name == other.name &&
          totalBytes == other.totalBytes &&
          sha256 == other.sha256 &&
          isTemporaryFile == other.isTemporaryFile;

  @override
  int get hashCode => Object.hash(path, name, totalBytes, sha256, isTemporaryFile);
}

/// Result of picking a `.mobileprovision` file (`<= 128 KiB`).
final class PickedProvisioningProfile {
  final Uint8List bytes;
  final String name;
  final String sha256;

  const PickedProvisioningProfile({
    required this.bytes,
    required this.name,
    required this.sha256,
  });

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is PickedProvisioningProfile &&
          name == other.name &&
          sha256 == other.sha256 &&
          listEquals(bytes, other.bytes);

  @override
  int get hashCode => Object.hash(name, sha256, Object.hashAll(bytes));
}

/// Decoded live Watch app installation state (`BRIDGE_APP_INSTALL_V1` / `DESKTOP_APP_INSTALL_V1`).
final class WatchAppInstallState {
  static const int maxJsonBytes = 16 * 1024;
  static const int _maxSafeInt = 9007199254740992;
  static const int _maxEpochMs = 8640000000000000;
  static final RegExp _uuidPattern = RegExp(
    r'^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$',
  );
  static final RegExp _bundleIdPattern = RegExp(r'^[A-Za-z0-9._-]{1,255}$');
  static final RegExp _asciiAlnumPattern = RegExp(r'[A-Za-z0-9]');
  static final RegExp _errorCodePattern = RegExp(r'^[A-Za-z0-9._-]{1,64}$');
  static final RegExp _controlCharsPattern = RegExp(r'[\x00-\x1f\x7f-\x9f]');

  final String pair;
  final String epoch;
  final int revision;
  final int observedAt;
  final bool live;
  final String installId;
  final String? bundleId;
  final String? displayName;
  final String? shortVersion;
  final WatchAppInstallPhase phase;
  final double progress;
  final int bytesSent;
  final int totalBytes;
  final WatchAppProfileUdidStatus profileUdidStatus;
  final String? errorCode;
  final String? errorDomain;
  final int? misErrorCode;
  final String? errorMessage;

  const WatchAppInstallState({
    required this.pair,
    required this.epoch,
    required this.revision,
    required this.observedAt,
    required this.live,
    required this.installId,
    this.bundleId,
    this.displayName,
    this.shortVersion,
    required this.phase,
    required this.progress,
    required this.bytesSent,
    required this.totalBytes,
    this.profileUdidStatus = WatchAppProfileUdidStatus.none,
    this.errorCode,
    this.errorDomain,
    this.misErrorCode,
    this.errorMessage,
  });

  static bool isValidBundleId(String value) =>
      _bundleIdPattern.hasMatch(value) &&
      !value.contains('..') &&
      _asciiAlnumPattern.hasMatch(value);

  static String? _cleanOptionalText(Object? raw, int maxChars) {
    if (raw == null) return null;
    if (raw is! String || _controlCharsPattern.hasMatch(raw)) return null;
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return null;
    if (trimmed.length > maxChars) return null;
    return trimmed;
  }

  static (bool valid, String? value) _parseOptionalText(
    Object? raw,
    int maxChars,
  ) {
    if (raw == null) return (true, null);
    if (raw is! String || _controlCharsPattern.hasMatch(raw)) {
      return (false, null);
    }
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return (true, null);
    if (trimmed.length > maxChars) return (false, null);
    return (true, trimmed);
  }

  static (bool valid, String? value) _parseOptionalErrorCode(Object? raw) {
    if (raw == null) return (true, null);
    if (raw is int && raw >= -_maxSafeInt && raw <= _maxSafeInt) {
      return (true, '$raw');
    }
    if (raw is String && _errorCodePattern.hasMatch(raw)) {
      return (true, raw);
    }
    return (false, null);
  }

  static WatchAppInstallState? fromJsonString(
    String raw, {
    required bool live,
  }) {
    if (raw.isEmpty || _controlCharsPattern.hasMatch(raw)) return null;
    if (utf8.encode(raw).length > maxJsonBytes) return null;
    try {
      final decoded = jsonDecode(raw);
      if (decoded is! Map<Object?, Object?>) return null;
      return fromJsonMap(decoded, live: live);
    } on FormatException {
      return null;
    }
  }

  static WatchAppInstallState? fromBridgeResponse(Object? response) {
    if (response is! Map || response['status'] != 'OK') return null;
    final live = response['watchAppInstallLive'] == true;
    final rawJson = response['watchAppInstallJson'];
    if (rawJson is String) {
      return fromJsonString(rawJson, live: live);
    }
    final rawMap = response['watchAppInstall'];
    if (rawMap is Map<Object?, Object?>) {
      return fromJsonMap(rawMap, live: live);
    }
    return null;
  }

  static WatchAppInstallState? fromJsonMap(
    Map<Object?, Object?> map, {
    required bool live,
  }) {
    if (map['version'] != 1) return null;
    final pair = map['pair'];
    final epoch = map['epoch'];
    final revision = map['revision'];
    final observedAt = map['observedAt'];
    final installId = map['installId'];
    final phase = WatchAppInstallPhase.fromWire(map['state']);
    final rawProgress = map['progress'];
    final bytesSent = map['bytesSent'];
    final totalBytes = map['totalBytes'];
    if (pair is! String ||
        !_uuidPattern.hasMatch(pair) ||
        epoch is! String ||
        !_uuidPattern.hasMatch(epoch) ||
        revision is! int ||
        revision < 0 ||
        revision > _maxSafeInt ||
        observedAt is! int ||
        observedAt < 0 ||
        observedAt > _maxEpochMs ||
        installId is! String ||
        !_uuidPattern.hasMatch(installId) ||
        phase == null ||
        rawProgress is! num ||
        !rawProgress.isFinite ||
        rawProgress < 0.0 ||
        rawProgress > 1.0 ||
        bytesSent is! int ||
        bytesSent < 0 ||
        bytesSent > _maxSafeInt ||
        totalBytes is! int ||
        totalBytes < 0 ||
        totalBytes > _maxSafeInt) {
      return null;
    }

    final rawBundleId = map['bundleId'];
    String? bundleId;
    if (rawBundleId != null) {
      if (rawBundleId is! String) return null;
      if (rawBundleId.isNotEmpty) {
        if (!isValidBundleId(rawBundleId)) return null;
        bundleId = rawBundleId;
      }
    }

    final (displayOk, displayName) = _parseOptionalText(map['displayName'], 255);
    if (!displayOk) return null;
    final (versionOk, shortVersion) = _parseOptionalText(map['shortVersion'], 64);
    if (!versionOk) return null;

    final rawUdidStatus = map['profileUdidStatus'];
    final profileUdidStatus = rawUdidStatus == null
        ? WatchAppProfileUdidStatus.none
        : WatchAppProfileUdidStatus.fromWire(rawUdidStatus);
    if (profileUdidStatus == null) return null;

    final (codeOk, errorCode) = _parseOptionalErrorCode(map['errorCode']);
    if (!codeOk) return null;
    final (domainOk, errorDomain) = _parseOptionalText(map['errorDomain'], 128);
    if (!domainOk) return null;
    final rawMis = map['misErrorCode'];
    int? misErrorCode;
    if (rawMis != null) {
      if (rawMis is! int || rawMis < -2147483648 || rawMis > 4294967295) {
        return null;
      }
      misErrorCode = rawMis;
    }
    final (msgOk, errorMessage) = _parseOptionalText(map['errorMessage'], 512);
    if (!msgOk) return null;

    final progress = rawProgress.toDouble() == 0.0 ? 0.0 : rawProgress.toDouble();
    return WatchAppInstallState(
      pair: pair,
      epoch: epoch,
      revision: revision,
      observedAt: observedAt,
      live: live,
      installId: installId,
      bundleId: bundleId,
      displayName: displayName,
      shortVersion: shortVersion,
      phase: phase,
      progress: progress,
      bytesSent: bytesSent,
      totalBytes: totalBytes,
      profileUdidStatus: profileUdidStatus,
      errorCode: errorCode,
      errorDomain: errorDomain,
      misErrorCode: misErrorCode,
      errorMessage: errorMessage,
    );
  }

  WatchAppInstallState asOfflineReadOnly() => WatchAppInstallState(
    pair: pair,
    epoch: epoch,
    revision: revision,
    observedAt: observedAt,
    live: false,
    installId: installId,
    bundleId: bundleId,
    displayName: displayName,
    shortVersion: shortVersion,
    phase: phase,
    progress: progress,
    bytesSent: bytesSent,
    totalBytes: totalBytes,
    profileUdidStatus: profileUdidStatus,
    errorCode: errorCode,
    errorDomain: errorDomain,
    misErrorCode: misErrorCode,
    errorMessage: errorMessage,
  );

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchAppInstallState &&
          pair == other.pair &&
          epoch == other.epoch &&
          revision == other.revision &&
          observedAt == other.observedAt &&
          live == other.live &&
          installId == other.installId &&
          bundleId == other.bundleId &&
          displayName == other.displayName &&
          shortVersion == other.shortVersion &&
          phase == other.phase &&
          progress == other.progress &&
          bytesSent == other.bytesSent &&
          totalBytes == other.totalBytes &&
          profileUdidStatus == other.profileUdidStatus &&
          errorCode == other.errorCode &&
          errorDomain == other.errorDomain &&
          misErrorCode == other.misErrorCode &&
          errorMessage == other.errorMessage;

  @override
  int get hashCode => Object.hash(
    pair,
    epoch,
    revision,
    observedAt,
    live,
    installId,
    bundleId,
    displayName,
    shortVersion,
    phase,
    progress,
    bytesSent,
    totalBytes,
    profileUdidStatus,
    errorCode,
    errorDomain,
    misErrorCode,
    errorMessage,
  );
}

/// Compact Watch app install metadata carried in connection broadcasts.
final class WatchAppInstallMetadata {
  static const int _maxSafeInt = 9007199254740992;
  static const int _maxEpochMs = 8640000000000000;
  static final RegExp _uuidPattern = RegExp(
    r'^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$',
  );

  final String? pair;
  final String? epoch;
  final int? revision;
  final int? observedAt;
  final WatchAppInstallPhase? phase;
  final double? progress;
  final String? bundleId;
  final String? installId;
  final int? seq;

  const WatchAppInstallMetadata({
    this.pair,
    this.epoch,
    this.revision,
    this.observedAt,
    this.phase,
    this.progress,
    this.bundleId,
    this.installId,
    this.seq,
  });

  bool get observed => observedAt != null && revision != null;

  factory WatchAppInstallMetadata.fromBridge(Map data) {
    if (data['connected'] != true) {
      return const WatchAppInstallMetadata();
    }
    final rawPair = data['watchAppInstallPair'];
    final pair = rawPair is String && _uuidPattern.hasMatch(rawPair)
        ? rawPair
        : null;
    final rawEpoch = data['watchAppInstallEpoch'];
    final epoch = rawEpoch is String && _uuidPattern.hasMatch(rawEpoch)
        ? rawEpoch
        : null;
    final rawRev = data['watchAppInstallRevision'];
    final revision = rawRev is int && rawRev >= 0 && rawRev <= _maxSafeInt
        ? rawRev
        : null;
    final rawObs = data['watchAppInstallObservedAt'];
    final observedAt = rawObs is int && rawObs >= 0 && rawObs <= _maxEpochMs
        ? rawObs
        : null;
    final phase = WatchAppInstallPhase.fromWire(data['watchAppInstallState']);
    final rawProgress = data['watchAppInstallProgress'];
    final double? progress =
        rawProgress is num &&
            rawProgress.isFinite &&
            rawProgress >= 0.0 &&
            rawProgress <= 1.0
        ? (rawProgress.toDouble() == 0.0 ? 0.0 : rawProgress.toDouble())
        : null;
    final rawBundle = data['watchAppInstallBundleId'];
    final bundleId =
        rawBundle is String && WatchAppInstallState.isValidBundleId(rawBundle)
        ? rawBundle
        : null;
    final rawInstallId = data['watchAppInstallInstallId'];
    final installId =
        rawInstallId is String && _uuidPattern.hasMatch(rawInstallId)
        ? rawInstallId
        : null;
    final rawSeq = data['watchAppInstallSeq'];
    final seq = rawSeq is int && rawSeq >= 0 ? rawSeq : null;
    return WatchAppInstallMetadata(
      pair: pair,
      epoch: epoch,
      revision: revision,
      observedAt: observedAt,
      phase: phase,
      progress: progress,
      bundleId: bundleId,
      installId: installId,
      seq: seq,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchAppInstallMetadata &&
          pair == other.pair &&
          epoch == other.epoch &&
          revision == other.revision &&
          observedAt == other.observedAt &&
          phase == other.phase &&
          progress == other.progress &&
          bundleId == other.bundleId &&
          installId == other.installId &&
          seq == other.seq;

  @override
  int get hashCode => Object.hash(
    pair,
    epoch,
    revision,
    observedAt,
    phase,
    progress,
    bundleId,
    installId,
    seq,
  );
}

/// Single sanitized provisioning profile installed on Apple Watch (`T=8/9`).
final class WatchProvisioningProfile {
  static const Set<String> _forbiddenKeys = {
    'rawBytes',
    'data',
    'cms',
    'certificates',
    'developerCertificates',
    'DeveloperCertificates',
    'provisionedDevices',
    'ProvisionedDevices',
    'udids',
    'UDIDs',
    'entitlements',
    'Entitlements',
  };

  final String uuid;
  final String name;
  final String? teamName;
  final String? teamId;
  final String? appId;
  final int? expirationEpochMs;
  final bool expired;
  final bool provisionsAllDevices;

  const WatchProvisioningProfile({
    required this.uuid,
    required this.name,
    this.teamName,
    this.teamId,
    this.appId,
    this.expirationEpochMs,
    this.expired = false,
    this.provisionsAllDevices = false,
  });

  static WatchProvisioningProfile? fromJsonMap(Object? raw) {
    if (raw is! Map) return null;
    for (final forbidden in _forbiddenKeys) {
      if (raw.containsKey(forbidden)) return null;
    }
    final uuid = raw['uuid'];
    if (uuid is! String || !WatchProfilesSnapshot.isValidProfileUuid(uuid)) {
      return null;
    }
    final name = WatchAppInstallState._cleanOptionalText(raw['name'], 255);
    if (name == null) return null;
    final (teamNameOk, teamName) =
        WatchAppInstallState._parseOptionalText(raw['teamName'], 255);
    if (!teamNameOk) return null;
    final (teamIdOk, teamId) =
        WatchAppInstallState._parseOptionalText(raw['teamId'], 64);
    if (!teamIdOk) return null;
    final (appIdOk, appId) =
        WatchAppInstallState._parseOptionalText(raw['appId'], 255);
    if (!appIdOk) return null;
    final rawExp = raw['expirationEpochMs'];
    int? expirationEpochMs;
    if (rawExp != null) {
      if (rawExp is! int ||
          rawExp < 0 ||
          rawExp > WatchAppInstallState._maxEpochMs) {
        return null;
      }
      expirationEpochMs = rawExp;
    }
    final expired = raw['expired'];
    final provisionsAllDevices = raw['provisionsAllDevices'];
    if (expired is! bool || provisionsAllDevices is! bool) return null;

    return WatchProvisioningProfile(
      uuid: uuid,
      name: name,
      teamName: teamName,
      teamId: teamId,
      appId: appId,
      expirationEpochMs: expirationEpochMs,
      expired: expired,
      provisionsAllDevices: provisionsAllDevices,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchProvisioningProfile &&
          uuid == other.uuid &&
          name == other.name &&
          teamName == other.teamName &&
          teamId == other.teamId &&
          appId == other.appId &&
          expirationEpochMs == other.expirationEpochMs &&
          expired == other.expired &&
          provisionsAllDevices == other.provisionsAllDevices;

  @override
  int get hashCode => Object.hash(
    uuid,
    name,
    teamName,
    teamId,
    appId,
    expirationEpochMs,
    expired,
    provisionsAllDevices,
  );
}

/// Last provisioning profile management error observed from the Watch (`T=7/9/13`).
final class WatchProfilesError {
  final String action;
  final String code;
  final int? misErrorCode;

  const WatchProfilesError({
    required this.action,
    required this.code,
    this.misErrorCode,
  });

  static WatchProfilesError? parse(Object? raw) {
    if (raw is! Map) return null;
    final action = raw['action'];
    if (action is! String ||
        !const {'fetch', 'install', 'remove'}.contains(action)) {
      return null;
    }
    final (codeOk, code) = WatchAppInstallState._parseOptionalErrorCode(
      raw['code'],
    );
    if (!codeOk || code == null) return null;
    final rawMis = raw['misErrorCode'];
    int? misErrorCode;
    if (rawMis != null) {
      if (rawMis is! int || rawMis < -2147483648 || rawMis > 4294967295) {
        return null;
      }
      misErrorCode = rawMis;
    }
    return WatchProfilesError(
      action: action,
      code: code,
      misErrorCode: misErrorCode,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchProfilesError &&
          action == other.action &&
          code == other.code &&
          misErrorCode == other.misErrorCode;

  @override
  int get hashCode => Object.hash(action, code, misErrorCode);
}

/// Decoded live provisioning profiles snapshot (`BRIDGE_PROFILES_V1` / `DESKTOP_PROFILES_V1`).
final class WatchProfilesSnapshot {
  static const int maxJsonBytes = 128 * 1024;
  static const int maxProfiles = 256;
  static final RegExp _profileUuidPattern = RegExp(r'^[A-Za-z0-9._-]{1,128}$');

  final String pair;
  final String epoch;
  final int revision;
  final int observedAt;
  final bool live;
  final bool canManage;
  final List<WatchProvisioningProfile> profiles;
  final WatchProfilesError? lastError;

  const WatchProfilesSnapshot({
    required this.pair,
    required this.epoch,
    required this.revision,
    required this.observedAt,
    required this.live,
    required this.canManage,
    this.profiles = const [],
    this.lastError,
  });

  static bool isValidProfileUuid(String value) =>
      _profileUuidPattern.hasMatch(value) && !value.contains('..');

  static WatchProfilesSnapshot? fromJsonString(
    String raw, {
    required bool live,
  }) {
    if (raw.isEmpty || WatchAppInstallState._controlCharsPattern.hasMatch(raw)) {
      return null;
    }
    if (utf8.encode(raw).length > maxJsonBytes) return null;
    try {
      final decoded = jsonDecode(raw);
      if (decoded is! Map<Object?, Object?>) return null;
      return fromJsonMap(decoded, live: live);
    } on FormatException {
      return null;
    }
  }

  static WatchProfilesSnapshot? fromBridgeResponse(Object? response) {
    if (response is! Map || response['status'] != 'OK') return null;
    final live = response['watchProfilesLive'] == true;
    final rawJson = response['watchProfilesJson'];
    if (rawJson is String) {
      return fromJsonString(rawJson, live: live);
    }
    final rawMap = response['watchProfiles'];
    if (rawMap is Map<Object?, Object?>) {
      return fromJsonMap(rawMap, live: live);
    }
    return null;
  }

  static WatchProfilesSnapshot? fromJsonMap(
    Map<Object?, Object?> map, {
    required bool live,
  }) {
    if (map['version'] != 1) return null;
    final pair = map['pair'];
    final epoch = map['epoch'];
    final revision = map['revision'];
    final observedAt = map['observedAt'];
    final canManage = map['canManage'];
    final rawProfiles = map['profiles'];
    if (pair is! String ||
        !WatchAppInstallState._uuidPattern.hasMatch(pair) ||
        epoch is! String ||
        !WatchAppInstallState._uuidPattern.hasMatch(epoch) ||
        revision is! int ||
        revision < 0 ||
        revision > WatchAppInstallState._maxSafeInt ||
        observedAt is! int ||
        observedAt < 0 ||
        observedAt > WatchAppInstallState._maxEpochMs ||
        canManage is! bool ||
        rawProfiles is! List ||
        rawProfiles.length > maxProfiles) {
      return null;
    }

    final seen = <String>{};
    final profiles = <WatchProvisioningProfile>[];
    for (final entry in rawProfiles) {
      final profile = WatchProvisioningProfile.fromJsonMap(entry);
      if (profile == null || !seen.add(profile.uuid)) return null;
      profiles.add(profile);
    }

    WatchProfilesError? lastError;
    if (map['lastError'] != null) {
      lastError = WatchProfilesError.parse(map['lastError']);
      if (lastError == null) return null;
    }

    return WatchProfilesSnapshot(
      pair: pair,
      epoch: epoch,
      revision: revision,
      observedAt: observedAt,
      live: live,
      canManage: live && canManage,
      profiles: List<WatchProvisioningProfile>.unmodifiable(profiles),
      lastError: lastError,
    );
  }

  WatchProfilesSnapshot asOfflineReadOnly() => WatchProfilesSnapshot(
    pair: pair,
    epoch: epoch,
    revision: revision,
    observedAt: observedAt,
    live: false,
    canManage: false,
    profiles: profiles,
    lastError: lastError,
  );

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchProfilesSnapshot &&
          pair == other.pair &&
          epoch == other.epoch &&
          revision == other.revision &&
          observedAt == other.observedAt &&
          live == other.live &&
          canManage == other.canManage &&
          listEquals(profiles, other.profiles) &&
          lastError == other.lastError;

  @override
  int get hashCode => Object.hash(
    pair,
    epoch,
    revision,
    observedAt,
    live,
    canManage,
    Object.hashAll(profiles),
    lastError,
  );
}

/// Compact Watch provisioning profiles metadata carried in connection broadcasts.
final class WatchProfilesMetadata {
  static const int _maxSafeInt = 9007199254740992;
  static const int _maxEpochMs = 8640000000000000;
  static final RegExp _uuidPattern = RegExp(
    r'^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$',
  );

  final String? pair;
  final String? epoch;
  final int? revision;
  final int? observedAt;
  final int count;
  final int? seq;

  const WatchProfilesMetadata({
    this.pair,
    this.epoch,
    this.revision,
    this.observedAt,
    this.count = 0,
    this.seq,
  });

  bool get observed => observedAt != null && revision != null;

  factory WatchProfilesMetadata.fromBridge(Map data) {
    if (data['connected'] != true) {
      return const WatchProfilesMetadata();
    }
    final rawPair = data['watchProfilesPair'];
    final pair = rawPair is String && _uuidPattern.hasMatch(rawPair)
        ? rawPair
        : null;
    final rawEpoch = data['watchProfilesEpoch'];
    final epoch = rawEpoch is String && _uuidPattern.hasMatch(rawEpoch)
        ? rawEpoch
        : null;
    final rawRev = data['watchProfilesRevision'];
    final revision = rawRev is int && rawRev >= 0 && rawRev <= _maxSafeInt
        ? rawRev
        : null;
    final rawObs = data['watchProfilesObservedAt'];
    final observedAt = rawObs is int && rawObs >= 0 && rawObs <= _maxEpochMs
        ? rawObs
        : null;
    final rawCount = data['watchProfilesCount'];
    final count = rawCount is int && rawCount >= 0 ? rawCount : 0;
    final rawSeq = data['watchProfilesSeq'];
    final seq = rawSeq is int && rawSeq >= 0 ? rawSeq : null;
    return WatchProfilesMetadata(
      pair: pair,
      epoch: epoch,
      revision: revision,
      observedAt: observedAt,
      count: count,
      seq: seq,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchProfilesMetadata &&
          pair == other.pair &&
          epoch == other.epoch &&
          revision == other.revision &&
          observedAt == other.observedAt &&
          count == other.count &&
          seq == other.seq;

  @override
  int get hashCode => Object.hash(pair, epoch, revision, observedAt, count, seq);
}
