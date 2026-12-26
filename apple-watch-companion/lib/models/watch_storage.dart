import 'package:flutter/foundation.dart';
import 'watch_json_helpers.dart';

/// Storage usage category reported by watchOS `NSSUsageRespMsgSizeCategory`.
final class WatchStorageCategory {
  final String id;
  final String name;
  final int fixedBytes;
  final int docsAndDataBytes;
  final int purgeableBytes;

  const WatchStorageCategory({
    required this.id,
    required this.name,
    required this.fixedBytes,
    required this.docsAndDataBytes,
    required this.purgeableBytes,
  });

  int get userTotalBytes => fixedBytes + docsAndDataBytes;
  int get totalBytes => fixedBytes + docsAndDataBytes + purgeableBytes;

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchStorageCategory &&
          id == other.id &&
          name == other.name &&
          fixedBytes == other.fixedBytes &&
          docsAndDataBytes == other.docsAndDataBytes &&
          purgeableBytes == other.purgeableBytes;

  @override
  int get hashCode =>
      Object.hash(id, name, fixedBytes, docsAndDataBytes, purgeableBytes);
}

/// Per-app storage usage entry reported by watchOS `NSSUsageRespMsgAppBundle`.
final class WatchStorageAppEntry {
  final String bundleId;
  final String name;
  final String? bundleVersion;
  final String? vendor;
  final int fixedBytes;
  final int docsAndDataBytes;
  final int purgeableBytes;
  final bool supportsManualPurge;
  final bool canPurge;

  const WatchStorageAppEntry({
    required this.bundleId,
    required this.name,
    this.bundleVersion,
    this.vendor,
    required this.fixedBytes,
    required this.docsAndDataBytes,
    required this.purgeableBytes,
    this.supportsManualPurge = false,
    this.canPurge = false,
  });

  int get userTotalBytes => fixedBytes + docsAndDataBytes;
  int get totalBytes => fixedBytes + docsAndDataBytes + purgeableBytes;

  WatchStorageAppEntry asOfflineReadOnly() => WatchStorageAppEntry(
    bundleId: bundleId,
    name: name,
    bundleVersion: bundleVersion,
    vendor: vendor,
    fixedBytes: fixedBytes,
    docsAndDataBytes: docsAndDataBytes,
    purgeableBytes: purgeableBytes,
    supportsManualPurge: supportsManualPurge,
    canPurge: false,
  );

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchStorageAppEntry &&
          bundleId == other.bundleId &&
          name == other.name &&
          bundleVersion == other.bundleVersion &&
          vendor == other.vendor &&
          fixedBytes == other.fixedBytes &&
          docsAndDataBytes == other.docsAndDataBytes &&
          purgeableBytes == other.purgeableBytes &&
          supportsManualPurge == other.supportsManualPurge &&
          canPurge == other.canPurge;

  @override
  int get hashCode => Object.hash(
    bundleId,
    name,
    bundleVersion,
    vendor,
    fixedBytes,
    docsAndDataBytes,
    purgeableBytes,
    supportsManualPurge,
    canPurge,
  );
}

/// Last cache purge error observed from watchOS `NSSUsagePurgeBundleRespMsg`.
final class WatchStoragePurgeError {
  final String bundleId;
  final int code;
  final String domain;

  const WatchStoragePurgeError({
    required this.bundleId,
    required this.code,
    required this.domain,
  });

  static WatchStoragePurgeError? parse(Object? raw) {
    if (raw is! Map) return null;
    final rawBundle = raw['bundleId'];
    final rawCode = raw['code'];
    final domain = cleanWatchText(raw['domain'], 128);
    if (rawBundle is! String ||
        !WatchStorageSnapshot.isValidBundleId(rawBundle) ||
        rawCode is! int ||
        rawCode < -WatchStorageSnapshot.maxSafeJsonInt ||
        rawCode > WatchStorageSnapshot.maxSafeJsonInt ||
        domain == null) {
      return null;
    }
    return WatchStoragePurgeError(
      bundleId: rawBundle,
      code: rawCode,
      domain: domain,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchStoragePurgeError &&
          bundleId == other.bundleId &&
          code == other.code &&
          domain == other.domain;

  @override
  int get hashCode => Object.hash(bundleId, code, domain);
}

/// Decoded on-demand Watch storage usage snapshot (`version: 1`).
final class WatchStorageSnapshot {
  static const int maxJsonBytes = 256 * 1024;
  static const int maxCategories = 32;
  static const int maxApps = 512;
  static const int maxSafeJsonInt = kWatchMaxSafeInt;

  final String pair;
  final String epoch;
  final int revision;
  final int observedAt;
  final bool live;
  final int capacityBytes;
  final int usedBytes;
  final int availableBytes;
  final int? usageTimeSeconds;
  final int? standbyTimeSeconds;
  final bool trusted;
  final bool partiallyCharged;
  final List<WatchStorageCategory> categories;
  final List<WatchStorageAppEntry> apps;
  final WatchStoragePurgeError? lastPurgeError;

  const WatchStorageSnapshot({
    required this.pair,
    required this.epoch,
    required this.revision,
    required this.observedAt,
    required this.live,
    required this.capacityBytes,
    required this.usedBytes,
    required this.availableBytes,
    this.usageTimeSeconds,
    this.standbyTimeSeconds,
    required this.trusted,
    required this.partiallyCharged,
    this.categories = const [],
    this.apps = const [],
    this.lastPurgeError,
  });

  static bool isValidBundleId(String value) => isValidWatchBundleId(value);

  static WatchStorageSnapshot? fromJsonString(
    String raw, {
    required bool live,
  }) {
    final decoded = decodeBoundedWatchJsonMap(raw, maxJsonBytes);
    if (decoded == null) return null;
    return fromJsonMap(decoded, live: live);
  }

  static WatchStorageSnapshot? fromBridgeResponse(Object? response) =>
      unpackWatchBridgeResponse(
        response,
        liveKey: 'watchStorageLive',
        jsonKey: 'watchStorageJson',
        mapKey: 'watchStorage',
        fromJsonString: fromJsonString,
        fromJsonMap: fromJsonMap,
      );

  static WatchStorageSnapshot? fromJsonMap(
    Map<Object?, Object?> map, {
    required bool live,
  }) {
    if (map['version'] != 1) return null;
    final pair = map['pair'];
    final epoch = map['epoch'];
    final revision = parseWatchSafeInt(map['revision']);
    final observedAt = parseWatchEpochMs(map['observedAt']);
    final capacityBytes = parseWatchSafeInt(map['capacityBytes']);
    final usedBytes = parseWatchSafeInt(map['usedBytes']);
    final availableBytes = parseWatchSafeInt(map['availableBytes']);
    final trusted = map['trusted'];
    final partiallyCharged = map['partiallyCharged'];
    final rawCategories = map['categories'];
    final rawApps = map['apps'];
    if (pair is! String ||
        !isValidWatchUuid(pair) ||
        epoch is! String ||
        !isValidWatchUuid(epoch) ||
        revision == null ||
        observedAt == null ||
        capacityBytes == null ||
        usedBytes == null ||
        availableBytes == null ||
        trusted is! bool ||
        partiallyCharged is! bool ||
        rawCategories is! List ||
        rawCategories.length > maxCategories ||
        rawApps is! List ||
        rawApps.length > maxApps) {
      return null;
    }

    int? usageTimeSeconds;
    if (map['usageTimeSeconds'] != null) {
      usageTimeSeconds = parseWatchSafeInt(map['usageTimeSeconds']);
      if (usageTimeSeconds == null) return null;
    }
    int? standbyTimeSeconds;
    if (map['standbyTimeSeconds'] != null) {
      standbyTimeSeconds = parseWatchSafeInt(map['standbyTimeSeconds']);
      if (standbyTimeSeconds == null) return null;
    }

    final seenCategoryIds = <String>{};
    final categoryList = <WatchStorageCategory>[];
    for (final item in rawCategories) {
      if (item is! Map) return null;
      final id = cleanWatchText(item['id'], 128);
      if (id == null || !seenCategoryIds.add(id)) return null;
      final name = cleanWatchText(item['name'], 255);
      final fixedBytes = parseWatchSafeInt(item['fixedBytes']);
      final docsAndDataBytes = parseWatchSafeInt(item['docsAndDataBytes']);
      final purgeableBytes = parseWatchSafeInt(item['purgeableBytes']);
      if (name == null ||
          fixedBytes == null ||
          docsAndDataBytes == null ||
          purgeableBytes == null) {
        return null;
      }
      categoryList.add(
        WatchStorageCategory(
          id: id,
          name: name,
          fixedBytes: fixedBytes,
          docsAndDataBytes: docsAndDataBytes,
          purgeableBytes: purgeableBytes,
        ),
      );
    }

    final seenBundleIds = <String>{};
    final appList = <WatchStorageAppEntry>[];
    for (final item in rawApps) {
      if (item is! Map) return null;
      final bundleId = item['bundleId'];
      if (bundleId is! String ||
          !isValidBundleId(bundleId) ||
          !seenBundleIds.add(bundleId)) {
        return null;
      }
      final name = cleanWatchText(item['name'], 255);
      if (name == null) return null;
      final rawVersion = item['bundleVersion'];
      final bundleVersion = rawVersion == null
          ? null
          : cleanWatchText(rawVersion, 128);
      if (rawVersion != null && bundleVersion == null) return null;
      final rawVendor = item['vendor'];
      final vendor = rawVendor == null ? null : cleanWatchText(rawVendor, 255);
      if (rawVendor != null && vendor == null) return null;
      final fixedBytes = parseWatchSafeInt(item['fixedBytes']);
      final docsAndDataBytes = parseWatchSafeInt(item['docsAndDataBytes']);
      final purgeableBytes = parseWatchSafeInt(item['purgeableBytes']);
      final supportsManualPurge = item['supportsManualPurge'];
      final rawCanPurge = item['canPurge'];
      if (fixedBytes == null ||
          docsAndDataBytes == null ||
          purgeableBytes == null ||
          supportsManualPurge is! bool ||
          rawCanPurge is! bool) {
        return null;
      }
      if (rawCanPurge && !supportsManualPurge) {
        return null;
      }
      appList.add(
        WatchStorageAppEntry(
          bundleId: bundleId,
          name: name,
          bundleVersion: bundleVersion,
          vendor: vendor,
          fixedBytes: fixedBytes,
          docsAndDataBytes: docsAndDataBytes,
          purgeableBytes: purgeableBytes,
          supportsManualPurge: supportsManualPurge,
          canPurge: live && rawCanPurge && supportsManualPurge,
        ),
      );
    }

    WatchStoragePurgeError? lastPurgeError;
    if (map['lastPurgeError'] != null) {
      lastPurgeError = WatchStoragePurgeError.parse(map['lastPurgeError']);
      if (lastPurgeError == null) return null;
    }

    return WatchStorageSnapshot(
      pair: pair,
      epoch: epoch,
      revision: revision,
      observedAt: observedAt,
      live: live,
      capacityBytes: capacityBytes,
      usedBytes: usedBytes,
      availableBytes: availableBytes,
      usageTimeSeconds: usageTimeSeconds,
      standbyTimeSeconds: standbyTimeSeconds,
      trusted: trusted,
      partiallyCharged: partiallyCharged,
      categories: List<WatchStorageCategory>.unmodifiable(categoryList),
      apps: List<WatchStorageAppEntry>.unmodifiable(appList),
      lastPurgeError: lastPurgeError,
    );
  }

  WatchStorageAppEntry? findApp(String bundleId) {
    for (final app in apps) {
      if (app.bundleId == bundleId) return app;
    }
    return null;
  }

  bool canPurgeBundle(String bundleId) {
    if (!live) return false;
    final app = findApp(bundleId);
    return app != null && app.canPurge && app.supportsManualPurge;
  }

  WatchStorageSnapshot asOfflineReadOnly() => WatchStorageSnapshot(
    pair: pair,
    epoch: epoch,
    revision: revision,
    observedAt: observedAt,
    live: false,
    capacityBytes: capacityBytes,
    usedBytes: usedBytes,
    availableBytes: availableBytes,
    usageTimeSeconds: usageTimeSeconds,
    standbyTimeSeconds: standbyTimeSeconds,
    trusted: trusted,
    partiallyCharged: partiallyCharged,
    categories: categories,
    apps: List<WatchStorageAppEntry>.unmodifiable(
      apps.map((app) => app.asOfflineReadOnly()),
    ),
    lastPurgeError: lastPurgeError,
  );

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchStorageSnapshot &&
          pair == other.pair &&
          epoch == other.epoch &&
          revision == other.revision &&
          observedAt == other.observedAt &&
          live == other.live &&
          capacityBytes == other.capacityBytes &&
          usedBytes == other.usedBytes &&
          availableBytes == other.availableBytes &&
          usageTimeSeconds == other.usageTimeSeconds &&
          standbyTimeSeconds == other.standbyTimeSeconds &&
          trusted == other.trusted &&
          partiallyCharged == other.partiallyCharged &&
          listEquals(categories, other.categories) &&
          listEquals(apps, other.apps) &&
          lastPurgeError == other.lastPurgeError;

  @override
  int get hashCode => Object.hash(
    pair,
    epoch,
    revision,
    observedAt,
    live,
    capacityBytes,
    usedBytes,
    availableBytes,
    usageTimeSeconds,
    standbyTimeSeconds,
    trusted,
    partiallyCharged,
    Object.hashAll(categories),
    Object.hashAll(apps),
    lastPurgeError,
  );
}

/// Compact Watch storage metadata carried in connection state broadcasts.
final class WatchStorageMetadata {
  final int? observedAt;
  final int? revision;
  final int? capacityBytes;
  final int? usedBytes;
  final int? availableBytes;
  final int appCount;
  final String? pair;
  final String? epoch;
  final int? seq;

  const WatchStorageMetadata({
    this.observedAt,
    this.revision,
    this.capacityBytes,
    this.usedBytes,
    this.availableBytes,
    this.appCount = 0,
    this.pair,
    this.epoch,
    this.seq,
  });

  bool get observed => observedAt != null && revision != null;

  factory WatchStorageMetadata.fromBridge(Map data) {
    if (data['connected'] != true) {
      return const WatchStorageMetadata();
    }
    final observedAt = parseWatchEpochMs(data['watchStorageObservedAt']);
    final revision = parseWatchSafeInt(data['watchStorageRevision']);
    final capacityBytes = parseWatchSafeInt(
      data['watchStorageCapacityBytes'],
    );
    final usedBytes = parseWatchSafeInt(data['watchStorageUsedBytes']);
    final availableBytes = parseWatchSafeInt(
      data['watchStorageAvailableBytes'],
    );
    final rawAppCount = data['watchStorageAppCount'];
    final appCount = rawAppCount is int && rawAppCount >= 0 ? rawAppCount : 0;
    final rawPair = data['watchStoragePair'];
    final pair = rawPair is String && isValidWatchUuid(rawPair)
        ? rawPair
        : null;
    final rawEpoch = data['watchStorageEpoch'];
    final epoch = rawEpoch is String && isValidWatchUuid(rawEpoch)
        ? rawEpoch
        : null;
    final rawSeq = data['watchStorageSeq'];
    final seq = rawSeq is int && rawSeq >= 0 ? rawSeq : null;
    return WatchStorageMetadata(
      observedAt: observedAt,
      revision: revision,
      capacityBytes: capacityBytes,
      usedBytes: usedBytes,
      availableBytes: availableBytes,
      appCount: appCount,
      pair: pair,
      epoch: epoch,
      seq: seq,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchStorageMetadata &&
          observedAt == other.observedAt &&
          revision == other.revision &&
          capacityBytes == other.capacityBytes &&
          usedBytes == other.usedBytes &&
          availableBytes == other.availableBytes &&
          appCount == other.appCount &&
          pair == other.pair &&
          epoch == other.epoch &&
          seq == other.seq;

  @override
  int get hashCode => Object.hash(
    observedAt,
    revision,
    capacityBytes,
    usedBytes,
    availableBytes,
    appCount,
    pair,
    epoch,
    seq,
  );
}
