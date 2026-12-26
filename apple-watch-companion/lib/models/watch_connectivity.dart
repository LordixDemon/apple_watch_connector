import 'dart:convert';
import 'package:flutter/foundation.dart';

/// Active WatchConnectivity file or userInfo transfer (`0x16` resource stream).
final class WatchConnectivityTransfer {
  static const int _maxSafeInt = 9007199254740992;

  final String transferId;
  final String communicationId;
  final String direction;
  final String kind;
  final int bytesTransferred;
  final int totalBytes;

  const WatchConnectivityTransfer({
    required this.transferId,
    required this.communicationId,
    required this.direction,
    required this.kind,
    required this.bytesTransferred,
    required this.totalBytes,
  });

  double get progress =>
      totalBytes > 0 ? (bytesTransferred / totalBytes).clamp(0.0, 1.0) : 0.0;

  bool get isOutgoing => direction == 'outgoing';

  static WatchConnectivityTransfer? fromJsonMap(Object? raw) {
    if (raw is! Map) return null;
    final transferId = raw['transferId'];
    final communicationId = raw['communicationId'];
    final direction = raw['direction'];
    final kind = raw['kind'];
    final bytesTransferred = raw['bytesTransferred'];
    final totalBytes = raw['totalBytes'];
    if (transferId is! String ||
        !WatchConnectivityState.isValidUuid(transferId) ||
        communicationId is! String ||
        !WatchConnectivityState.isValidBundleId(communicationId) ||
        (direction != 'outgoing' && direction != 'incoming') ||
        (kind != 'file' && kind != 'userInfo') ||
        bytesTransferred is! int ||
        bytesTransferred < 0 ||
        bytesTransferred > _maxSafeInt ||
        totalBytes is! int ||
        totalBytes < 0 ||
        totalBytes > _maxSafeInt) {
      return null;
    }
    return WatchConnectivityTransfer(
      transferId: transferId,
      communicationId: communicationId,
      direction: direction as String,
      kind: kind as String,
      bytesTransferred: bytesTransferred,
      totalBytes: totalBytes,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchConnectivityTransfer &&
          transferId == other.transferId &&
          communicationId == other.communicationId &&
          direction == other.direction &&
          kind == other.kind &&
          bytesTransferred == other.bytesTransferred &&
          totalBytes == other.totalBytes;

  @override
  int get hashCode => Object.hash(
    transferId,
    communicationId,
    direction,
    kind,
    bytesTransferred,
    totalBytes,
  );
}

/// Authorized plugin binding stored for the active Watch pair.
/// Never carries a plaintext Desktop client token.
final class WatchConnectivityBinding {
  final String bindingId;
  final String watchAppBundleId;
  final String displayName;
  final String? androidPackage;
  final String? certSha256;
  final String? pluginName;
  final int createdAtMs;
  final int connectedClients;

  const WatchConnectivityBinding({
    required this.bindingId,
    required this.watchAppBundleId,
    required this.displayName,
    this.androidPackage,
    this.certSha256,
    this.pluginName,
    this.createdAtMs = 0,
    this.connectedClients = 0,
  });

  String get effectiveTitle {
    if (displayName.isNotEmpty) return displayName;
    if (pluginName != null && pluginName!.isNotEmpty) return pluginName!;
    if (androidPackage != null && androidPackage!.isNotEmpty) {
      return androidPackage!;
    }
    return watchAppBundleId;
  }

  static WatchConnectivityBinding? fromJsonMap(Object? raw) {
    if (raw is! Map) return null;
    if (raw.containsKey('clientToken') || raw.containsKey('token')) {
      return null;
    }
    final bindingId = raw['bindingId'];
    final watchAppBundleId = raw['watchAppBundleId'];
    if (bindingId is! String ||
        !WatchConnectivityState.isValidUuid(bindingId) ||
        watchAppBundleId is! String ||
        !WatchConnectivityState.isValidBundleId(watchAppBundleId)) {
      return null;
    }
    final (dispOk, rawDisplayName) = WatchConnectivityState.parseOptionalText(
      raw['displayName'],
      120,
    );
    if (!dispOk) return null;
    final (pluginOk, pluginName) = WatchConnectivityState.parseOptionalText(
      raw['pluginName'],
      120,
    );
    if (!pluginOk) return null;
    final rawPkg = raw['androidPackage'];
    String? androidPackage;
    if (rawPkg != null) {
      if (rawPkg is! String ||
          !WatchConnectivityState.isValidAndroidPackage(rawPkg)) {
        return null;
      }
      androidPackage = rawPkg;
    }
    final rawCert = raw['certSha256'];
    String? certSha256;
    if (rawCert != null) {
      if (rawCert is! String ||
          !WatchConnectivityState.isValidSha256Hex(rawCert)) {
        return null;
      }
      certSha256 = rawCert;
    }
    final rawCreated = raw['createdAtMs'];
    final int createdAtMs;
    if (rawCreated == null) {
      createdAtMs = 0;
    } else if (rawCreated is int &&
        rawCreated >= 0 &&
        rawCreated <= WatchConnectivityState.maxEpochMs) {
      createdAtMs = rawCreated;
    } else {
      return null;
    }
    final rawClients = raw['connectedClients'];
    final int connectedClients;
    if (rawClients == null) {
      connectedClients = 0;
    } else if (rawClients is int && rawClients >= 0 && rawClients <= 1024) {
      connectedClients = rawClients;
    } else {
      return null;
    }
    final displayName =
        rawDisplayName ?? pluginName ?? androidPackage ?? watchAppBundleId;
    return WatchConnectivityBinding(
      bindingId: bindingId,
      watchAppBundleId: watchAppBundleId,
      displayName: displayName,
      androidPackage: androidPackage,
      certSha256: certSha256,
      pluginName: pluginName,
      createdAtMs: createdAtMs,
      connectedClients: connectedClients,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchConnectivityBinding &&
          bindingId == other.bindingId &&
          watchAppBundleId == other.watchAppBundleId &&
          displayName == other.displayName &&
          androidPackage == other.androidPackage &&
          certSha256 == other.certSha256 &&
          pluginName == other.pluginName &&
          createdAtMs == other.createdAtMs &&
          connectedClients == other.connectedClients;

  @override
  int get hashCode => Object.hash(
    bindingId,
    watchAppBundleId,
    displayName,
    androidPackage,
    certSha256,
    pluginName,
    createdAtMs,
    connectedClients,
  );
}

/// Unapproved Android caller observed attempting to bind `WatchConnectivityPluginService`.
final class WatchConnectivityPendingCaller {
  final String androidPackage;
  final String certSha256;
  final String? requestedWatchAppBundleId;
  final int firstSeenAtMs;
  final int lastSeenAtMs;

  const WatchConnectivityPendingCaller({
    required this.androidPackage,
    required this.certSha256,
    this.requestedWatchAppBundleId,
    this.firstSeenAtMs = 0,
    this.lastSeenAtMs = 0,
  });

  static WatchConnectivityPendingCaller? fromJsonMap(Object? raw) {
    if (raw is! Map) return null;
    final pkg = raw['androidPackage'];
    final cert = raw['certSha256'];
    if (pkg is! String ||
        !WatchConnectivityState.isValidAndroidPackage(pkg) ||
        cert is! String ||
        !WatchConnectivityState.isValidSha256Hex(cert)) {
      return null;
    }
    final rawReqBundle = raw['requestedWatchAppBundleId'];
    String? requestedWatchAppBundleId;
    if (rawReqBundle != null) {
      if (rawReqBundle is! String) return null;
      if (rawReqBundle.isNotEmpty) {
        if (!WatchConnectivityState.isValidBundleId(rawReqBundle)) return null;
        requestedWatchAppBundleId = rawReqBundle;
      }
    }
    final rawFirst = raw['firstSeenAtMs'];
    final rawLast = raw['lastSeenAtMs'];
    final firstSeenAtMs =
        rawFirst is int &&
            rawFirst >= 0 &&
            rawFirst <= WatchConnectivityState.maxEpochMs
        ? rawFirst
        : 0;
    final lastSeenAtMs =
        rawLast is int &&
            rawLast >= 0 &&
            rawLast <= WatchConnectivityState.maxEpochMs
        ? rawLast
        : 0;
    return WatchConnectivityPendingCaller(
      androidPackage: pkg,
      certSha256: cert,
      requestedWatchAppBundleId: requestedWatchAppBundleId,
      firstSeenAtMs: firstSeenAtMs,
      lastSeenAtMs: lastSeenAtMs,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchConnectivityPendingCaller &&
          androidPackage == other.androidPackage &&
          certSha256 == other.certSha256 &&
          requestedWatchAppBundleId == other.requestedWatchAppBundleId &&
          firstSeenAtMs == other.firstSeenAtMs &&
          lastSeenAtMs == other.lastSeenAtMs;

  @override
  int get hashCode => Object.hash(
    androidPackage,
    certSha256,
    requestedWatchAppBundleId,
    firstSeenAtMs,
    lastSeenAtMs,
  );
}

/// Combined WatchConnectivity (`wcd`) state from `getWatchConnectivityState`
/// (`watchConnectivityJson` on Android, `watchConnectivity` on Desktop).
final class WatchConnectivityState {
  static const int maxJsonBytes = 64 * 1024;
  static const int maxEpochMs = 8640000000000000;
  static const int _maxSafeInt = 9007199254740992;
  static const int maxApps = 64;
  static const int maxBindings = 32;
  static const int maxPendingCallers = 16;
  static const int maxTransfers = 64;

  static final RegExp _uuidPattern = RegExp(
    r'^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$',
  );
  static final RegExp _sha256Pattern = RegExp(r'^[0-9a-f]{64}$');
  static final RegExp _reverseDnsPattern = RegExp(
    r'^[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)+$',
  );
  static final RegExp _androidPackagePattern = RegExp(
    r'^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$',
  );
  static final RegExp _controlCharsPattern = RegExp(r'[\x00-\x1f\x7f-\x9f]');

  final String pair;
  final String? epoch;
  final int revision;
  final int observedAt;
  final bool live;
  final bool daemonReady;
  final bool firstUnlocked;
  final List<String> reachableApps;
  final List<String> discoveredApps;
  final List<WatchConnectivityTransfer> activeTransfers;
  final List<WatchConnectivityBinding> bindings;
  final List<WatchConnectivityPendingCaller> pendingCallers;
  final String? endpoint;

  const WatchConnectivityState({
    required this.pair,
    this.epoch,
    this.revision = 0,
    this.observedAt = 0,
    this.live = false,
    this.daemonReady = false,
    this.firstUnlocked = false,
    this.reachableApps = const [],
    this.discoveredApps = const [],
    this.activeTransfers = const [],
    this.bindings = const [],
    this.pendingCallers = const [],
    this.endpoint,
  });

  static bool isValidUuid(String value) => _uuidPattern.hasMatch(value);

  static bool isValidSha256Hex(String value) => _sha256Pattern.hasMatch(value);

  /// Strict reverse-DNS WatchKit bundle ID validation rejecting `com.apple` / `com.apple.*`.
  static bool isValidBundleId(String value) {
    if (value.isEmpty || value.length > 180) return false;
    if (!_reverseDnsPattern.hasMatch(value)) return false;
    final lower = value.toLowerCase();
    if (lower == 'com.apple' || lower.startsWith('com.apple.')) return false;
    return true;
  }

  static bool isValidAndroidPackage(String value) {
    if (value.isEmpty ||
        value.length > 180 ||
        !_androidPackagePattern.hasMatch(value)) {
      return false;
    }
    final lower = value.toLowerCase();
    if (lower == 'com.apple' || lower.startsWith('com.apple.')) {
      return false;
    }
    return true;
  }

  static (bool valid, String? value) parseOptionalText(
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

  static WatchConnectivityState? fromJsonString(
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

  static WatchConnectivityState? fromBridgeResponse(Object? response) {
    if (response is! Map || response['status'] != 'OK') return null;
    final live = response['watchConnectivityLive'] == true;
    final rawJson = response['watchConnectivityJson'];
    if (rawJson is String) {
      return fromJsonString(rawJson, live: live);
    }
    final rawMap = response['watchConnectivity'];
    if (rawMap is Map<Object?, Object?>) {
      return fromJsonMap(rawMap, live: live);
    }
    return null;
  }

  static WatchConnectivityState? fromJsonMap(
    Map<Object?, Object?> map, {
    required bool live,
  }) {
    if (map['version'] != 1) return null;
    final pair = map['pair'];
    if (pair is! String || !isValidUuid(pair)) return null;
    final rawEpoch = map['epoch'];
    String? epoch;
    if (rawEpoch != null) {
      if (rawEpoch is! String || !isValidUuid(rawEpoch)) return null;
      epoch = rawEpoch;
    }
    final revision = map['revision'];
    final observedAt = map['observedAt'];
    final daemonReady = map['daemonReady'];
    final firstUnlocked = map['firstUnlocked'];
    if (revision is! int ||
        revision < 0 ||
        revision > _maxSafeInt ||
        observedAt is! int ||
        observedAt < 0 ||
        observedAt > maxEpochMs ||
        daemonReady is! bool ||
        firstUnlocked is! bool) {
      return null;
    }

    final rawReachable = map['reachableApps'];
    if (rawReachable is! List || rawReachable.length > maxApps) return null;
    final reachableApps = <String>[];
    for (final item in rawReachable) {
      if (item is! String || !isValidBundleId(item)) return null;
      if (!reachableApps.contains(item)) reachableApps.add(item);
    }

    final rawDiscovered = map['discoveredApps'];
    if (rawDiscovered is! List || rawDiscovered.length > maxApps) return null;
    final discoveredApps = <String>[];
    for (final item in rawDiscovered) {
      if (item is! String || !isValidBundleId(item)) return null;
      if (!discoveredApps.contains(item)) discoveredApps.add(item);
    }

    final rawTransfers = map['activeTransfers'];
    if (rawTransfers is! List || rawTransfers.length > maxTransfers) {
      return null;
    }
    final activeTransfers = <WatchConnectivityTransfer>[];
    for (final item in rawTransfers) {
      final parsed = WatchConnectivityTransfer.fromJsonMap(item);
      if (parsed == null) return null;
      activeTransfers.add(parsed);
    }

    final rawBindings = map['bindings'];
    if (rawBindings is! List || rawBindings.length > maxBindings) return null;
    final bindings = <WatchConnectivityBinding>[];
    final seenBindingIds = <String>{};
    for (final item in rawBindings) {
      final parsed = WatchConnectivityBinding.fromJsonMap(item);
      if (parsed == null || !seenBindingIds.add(parsed.bindingId)) return null;
      bindings.add(parsed);
    }

    final rawPending = map['pendingCallers'];
    final pendingCallers = <WatchConnectivityPendingCaller>[];
    if (rawPending != null) {
      if (rawPending is! List || rawPending.length > maxPendingCallers) {
        return null;
      }
      for (final item in rawPending) {
        final parsed = WatchConnectivityPendingCaller.fromJsonMap(item);
        if (parsed == null) return null;
        pendingCallers.add(parsed);
      }
    }

    final (epOk, endpoint) = parseOptionalText(map['endpoint'], 512);
    if (!epOk) return null;

    return WatchConnectivityState(
      pair: pair,
      epoch: epoch,
      revision: revision,
      observedAt: observedAt,
      live: live,
      daemonReady: daemonReady,
      firstUnlocked: firstUnlocked,
      reachableApps: List<String>.unmodifiable(reachableApps),
      discoveredApps: List<String>.unmodifiable(discoveredApps),
      activeTransfers: List<WatchConnectivityTransfer>.unmodifiable(
        activeTransfers,
      ),
      bindings: List<WatchConnectivityBinding>.unmodifiable(bindings),
      pendingCallers: List<WatchConnectivityPendingCaller>.unmodifiable(
        pendingCallers,
      ),
      endpoint: endpoint,
    );
  }

  WatchConnectivityState asOfflineReadOnly() => WatchConnectivityState(
    pair: pair,
    epoch: null,
    revision: revision,
    observedAt: observedAt,
    live: false,
    daemonReady: false,
    firstUnlocked: false,
    reachableApps: const [],
    discoveredApps: discoveredApps,
    activeTransfers: const [],
    bindings: bindings,
    pendingCallers: pendingCallers,
    endpoint: endpoint,
  );

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchConnectivityState &&
          pair == other.pair &&
          epoch == other.epoch &&
          revision == other.revision &&
          observedAt == other.observedAt &&
          live == other.live &&
          daemonReady == other.daemonReady &&
          firstUnlocked == other.firstUnlocked &&
          listEquals(reachableApps, other.reachableApps) &&
          listEquals(discoveredApps, other.discoveredApps) &&
          listEquals(activeTransfers, other.activeTransfers) &&
          listEquals(bindings, other.bindings) &&
          listEquals(pendingCallers, other.pendingCallers) &&
          endpoint == other.endpoint;

  @override
  int get hashCode => Object.hash(
    pair,
    epoch,
    revision,
    observedAt,
    live,
    daemonReady,
    firstUnlocked,
    Object.hashAll(reachableApps),
    Object.hashAll(discoveredApps),
    Object.hashAll(activeTransfers),
    Object.hashAll(bindings),
    Object.hashAll(pendingCallers),
    endpoint,
  );
}

/// Compact WatchConnectivity metadata carried in connection broadcasts
/// (supports offline-pair visibility for binding/pending counts and Desktop endpoint).
final class WatchConnectivityMetadata {
  static const int _maxSafeInt = 9007199254740992;

  final String? pair;
  final String? epoch;
  final int? revision;
  final int? observedAt;
  final bool daemonReady;
  final int reachableCount;
  final int bindingCount;
  final int pendingApprovalCount;
  final String? endpoint;
  final int? seq;

  const WatchConnectivityMetadata({
    this.pair,
    this.epoch,
    this.revision,
    this.observedAt,
    this.daemonReady = false,
    this.reachableCount = 0,
    this.bindingCount = 0,
    this.pendingApprovalCount = 0,
    this.endpoint,
    this.seq,
  });

  bool get observed => observedAt != null && revision != null;

  factory WatchConnectivityMetadata.fromBridge(Map data) {
    final connected = data['connected'] == true;
    final hasPair = data['hasPair'] == true || connected;
    if (!hasPair) {
      return const WatchConnectivityMetadata();
    }
    final rawPair = data['watchConnectivityPair'];
    final pair =
        rawPair is String && WatchConnectivityState.isValidUuid(rawPair)
        ? rawPair
        : null;
    final rawBindingCount = data['watchConnectivityBindingCount'];
    final bindingCount = rawBindingCount is int && rawBindingCount >= 0
        ? rawBindingCount
        : 0;
    final rawPendingCount = data['watchConnectivityPendingApprovalCount'];
    final pendingApprovalCount =
        rawPendingCount is int && rawPendingCount >= 0 ? rawPendingCount : 0;
    final (epOk, endpoint) = WatchConnectivityState.parseOptionalText(
      data['watchConnectivityEndpoint'],
      512,
    );
    final rawSeq = data['watchConnectivitySeq'];
    final seq = rawSeq is int && rawSeq >= 0 ? rawSeq : null;

    if (!connected) {
      return WatchConnectivityMetadata(
        pair: pair,
        bindingCount: bindingCount,
        pendingApprovalCount: pendingApprovalCount,
        endpoint: epOk ? endpoint : null,
        seq: seq,
      );
    }

    final rawEpoch = data['watchConnectivityEpoch'];
    final epoch =
        rawEpoch is String && WatchConnectivityState.isValidUuid(rawEpoch)
        ? rawEpoch
        : null;
    final rawRev = data['watchConnectivityRevision'];
    final revision = rawRev is int && rawRev >= 0 && rawRev <= _maxSafeInt
        ? rawRev
        : null;
    final rawObs = data['watchConnectivityObservedAt'];
    final observedAt =
        rawObs is int &&
            rawObs >= 0 &&
            rawObs <= WatchConnectivityState.maxEpochMs
        ? rawObs
        : null;
    final daemonReady = data['watchConnectivityDaemonReady'] == true;
    final rawReachableCount = data['watchConnectivityReachableCount'];
    final reachableCount =
        rawReachableCount is int && rawReachableCount >= 0
        ? rawReachableCount
        : 0;
    return WatchConnectivityMetadata(
      pair: pair,
      epoch: epoch,
      revision: revision,
      observedAt: observedAt,
      daemonReady: daemonReady,
      reachableCount: reachableCount,
      bindingCount: bindingCount,
      pendingApprovalCount: pendingApprovalCount,
      endpoint: epOk ? endpoint : null,
      seq: seq,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchConnectivityMetadata &&
          pair == other.pair &&
          epoch == other.epoch &&
          revision == other.revision &&
          observedAt == other.observedAt &&
          daemonReady == other.daemonReady &&
          reachableCount == other.reachableCount &&
          bindingCount == other.bindingCount &&
          pendingApprovalCount == other.pendingApprovalCount &&
          endpoint == other.endpoint &&
          seq == other.seq;

  @override
  int get hashCode => Object.hash(
    pair,
    epoch,
    revision,
    observedAt,
    daemonReady,
    reachableCount,
    bindingCount,
    pendingApprovalCount,
    endpoint,
    seq,
  );
}
