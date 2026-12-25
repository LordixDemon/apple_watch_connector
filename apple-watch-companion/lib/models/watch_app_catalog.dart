import 'dart:convert';
import 'dart:ui' show Locale;
import 'package:flutter/foundation.dart';

/// Verified `IXAppRemovability` values from watchOS/iOS `InstallCoordination`.
enum WatchAppRemovability {
  unknown(0),
  possibleAndAllowed(1),
  possibleButDisallowed(2),
  notPossible(3);

  final int code;
  const WatchAppRemovability(this.code);

  static WatchAppRemovability fromCode(int? code) => switch (code) {
    1 => WatchAppRemovability.possibleAndAllowed,
    2 => WatchAppRemovability.possibleButDisallowed,
    3 => WatchAppRemovability.notPossible,
    _ => WatchAppRemovability.unknown,
  };
}

/// Verified `applicationType` values from `ACXSyncedApplication`.
enum WatchAppType {
  unknown(0),
  system(1),
  user(2);

  final int code;
  const WatchAppType(this.code);

  static WatchAppType fromCode(int? code) => switch (code) {
    1 => WatchAppType.system,
    2 => WatchAppType.user,
    _ => WatchAppType.unknown,
  };
}

/// Verified `applicationMode` values from `ACXSyncedApplication`.
enum WatchAppMode {
  unknown(0),
  dependent(1),
  independent(2),
  watchOnly(3);

  final int code;
  const WatchAppMode(this.code);

  static WatchAppMode fromCode(int? code) => switch (code) {
    1 => WatchAppMode.dependent,
    2 => WatchAppMode.independent,
    3 => WatchAppMode.watchOnly,
    _ => WatchAppMode.unknown,
  };
}

/// Single installed or installable-system Watch application entry.
final class WatchAppInfo {
  final String bundleId;
  final String name;
  final Map<String, String> localizedNames;
  final String? shortVersion;
  final String? bundleVersion;
  final WatchAppType appType;
  final WatchAppMode appMode;
  final String? companionBundleId;
  final WatchAppRemovability removability;
  final bool canUninstall;
  final bool canReinstall;
  final bool placeholder;
  final bool beta;
  final bool profileValidated;

  const WatchAppInfo({
    required this.bundleId,
    required this.name,
    this.localizedNames = const {},
    this.shortVersion,
    this.bundleVersion,
    this.appType = WatchAppType.unknown,
    this.appMode = WatchAppMode.unknown,
    this.companionBundleId,
    this.removability = WatchAppRemovability.unknown,
    this.canUninstall = false,
    this.canReinstall = false,
    this.placeholder = false,
    this.beta = false,
    this.profileValidated = false,
  });

  bool get isUserApp => appType == WatchAppType.user;
  bool get isSystemApp => appType == WatchAppType.system;

  String? get versionLabel {
    if (shortVersion != null && shortVersion!.isNotEmpty) return shortVersion;
    if (bundleVersion != null && bundleVersion!.isNotEmpty) {
      return bundleVersion;
    }
    return null;
  }

  /// Resolves the best display name for [locale] using bounded localized names
  /// returned by `ACXRemoteApplication`, falling back to [name] then [bundleId].
  String resolvedName(Locale locale) {
    if (localizedNames.isNotEmpty) {
      final normalized = <String, String>{};
      for (final entry in localizedNames.entries) {
        final key = entry.key.trim().replaceAll('_', '-').toLowerCase();
        final value = entry.value.trim();
        if (value.isNotEmpty) {
          normalized[key] = value;
        }
      }
      final lang = locale.languageCode.toLowerCase();
      final script = locale.scriptCode?.toLowerCase();
      final country = locale.countryCode?.toLowerCase();
      final candidates = <String>[
        if (script != null && script.isNotEmpty) '$lang-$script',
        if (country != null && country.isNotEmpty) '$lang-$country',
        if (lang == 'zh') ...[
          if (script == 'hant' ||
              const {'tw', 'hk', 'mo'}.contains(country)) ...[
            'zh-hant',
            'zh',
            'zh-hans',
          ] else ...[
            'zh-hans',
            'zh',
            'zh-hant',
          ],
        ],
        if (lang != 'zh') lang,
        '',
        'en',
      ];
      for (final key in candidates) {
        final match = normalized[key];
        if (match != null && match.isNotEmpty) return match;
      }
    }
    return name.isNotEmpty ? name : bundleId;
  }

  WatchAppInfo asOfflineReadOnly() => WatchAppInfo(
    bundleId: bundleId,
    name: name,
    localizedNames: localizedNames,
    shortVersion: shortVersion,
    bundleVersion: bundleVersion,
    appType: appType,
    appMode: appMode,
    companionBundleId: companionBundleId,
    removability: removability,
    canUninstall: false,
    canReinstall: false,
    placeholder: placeholder,
    beta: beta,
    profileValidated: profileValidated,
  );

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchAppInfo &&
          bundleId == other.bundleId &&
          name == other.name &&
          mapEquals(localizedNames, other.localizedNames) &&
          shortVersion == other.shortVersion &&
          bundleVersion == other.bundleVersion &&
          appType == other.appType &&
          appMode == other.appMode &&
          companionBundleId == other.companionBundleId &&
          removability == other.removability &&
          canUninstall == other.canUninstall &&
          canReinstall == other.canReinstall &&
          placeholder == other.placeholder &&
          beta == other.beta &&
          profileValidated == other.profileValidated;

  @override
  int get hashCode => Object.hash(
    bundleId,
    name,
    Object.hashAllUnordered(
      localizedNames.entries.map((e) => Object.hash(e.key, e.value)),
    ),
    shortVersion,
    bundleVersion,
    appType,
    appMode,
    companionBundleId,
    removability,
    canUninstall,
    canReinstall,
    placeholder,
    beta,
    profileValidated,
  );
}

/// Last app management error observed from the Watch (`T=5`, `T=22`, `T=32`).
final class WatchAppActionError {
  final String? bundleId;
  final String action;
  final int code;
  final String? domain;

  const WatchAppActionError({
    this.bundleId,
    required this.action,
    required this.code,
    this.domain,
  });

  static WatchAppActionError? parse(Object? raw) {
    if (raw is! Map) return null;
    final rawAction = raw['action'];
    final rawCode = raw['code'];
    if (rawAction is! String ||
        WatchAppCatalog._controlCharsPattern.hasMatch(rawAction) ||
        (rawAction != 'uninstall' && rawAction != 'install') ||
        rawCode is! int) {
      return null;
    }
    final rawBundle = raw['bundleId'];
    String? bundleId;
    if (rawBundle != null) {
      if (rawBundle is! String || !WatchAppCatalog.isValidBundleId(rawBundle)) {
        return null;
      }
      bundleId = rawBundle;
    }
    final rawDomain = raw['domain'];
    String? domain;
    if (rawDomain != null) {
      if (rawDomain is! String ||
          WatchAppCatalog._controlCharsPattern.hasMatch(rawDomain)) {
        return null;
      }
      final trimmed = rawDomain.trim();
      if (trimmed.length > 128) return null;
      if (trimmed.isNotEmpty) domain = trimmed;
    }
    return WatchAppActionError(
      bundleId: bundleId,
      action: rawAction,
      code: rawCode,
      domain: domain,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchAppActionError &&
          bundleId == other.bundleId &&
          action == other.action &&
          code == other.code &&
          domain == other.domain;

  @override
  int get hashCode => Object.hash(bundleId, action, code, domain);
}

/// Decoded on-demand Watch application catalog snapshot (`version: 1`).
final class WatchAppCatalog {
  static const int maxJsonBytes = 256 * 1024;
  static const int maxInstalled = 512;
  static const int maxAvailableSystem = 128;
  static const int _maxLocalizedNames = 8;
  static const int _maxEpochMs = 8640000000000000;
  static final RegExp _uuidPattern = RegExp(
    r'^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$',
  );
  static final RegExp _bundleIdPattern = RegExp(r'^[A-Za-z0-9._-]{1,255}$');
  static final RegExp _asciiAlnumPattern = RegExp(r'[A-Za-z0-9]');
  static final RegExp _controlCharsPattern = RegExp(r'[\x00-\x1f\x7f-\x9f]');

  final String pair;
  final String epoch;
  final int revision;
  final int observedAt;
  final bool live;
  final bool reunionComplete;
  final bool appInfoComplete;
  final bool removabilityObserved;
  final bool availableSystemAppsObserved;
  final List<WatchAppInfo> installed;
  final List<WatchAppInfo> availableSystem;
  final WatchAppActionError? lastError;

  const WatchAppCatalog({
    required this.pair,
    required this.epoch,
    required this.revision,
    required this.observedAt,
    required this.live,
    required this.reunionComplete,
    required this.appInfoComplete,
    required this.removabilityObserved,
    required this.availableSystemAppsObserved,
    this.installed = const [],
    this.availableSystem = const [],
    this.lastError,
  });

  static bool isValidBundleId(String value) =>
      _bundleIdPattern.hasMatch(value) &&
      !value.contains('..') &&
      _asciiAlnumPattern.hasMatch(value);

  static String? _cleanText(Object? raw, int maxChars) {
    if (raw == null) return null;
    if (raw is! String || _controlCharsPattern.hasMatch(raw)) return null;
    final trimmed = raw.trim();
    if (trimmed.isEmpty || trimmed.length > maxChars) return null;
    return trimmed;
  }

  static Map<String, String>? _parseLocalizedNames(Object? raw) {
    if (raw == null) return const {};
    if (raw is! Map || raw.length > _maxLocalizedNames) return null;
    final clean = <String, String>{};
    for (final entry in raw.entries) {
      final key = entry.key;
      final value = entry.value;
      if (key is! String ||
          key.length > 32 ||
          _controlCharsPattern.hasMatch(key)) {
        return null;
      }
      final name = _cleanText(value, 255);
      if (name == null) return null;
      clean[key] = name;
    }
    return Map<String, String>.unmodifiable(clean);
  }

  static WatchAppCatalog? fromJsonString(String raw, {required bool live}) {
    if (raw.isEmpty) return null;
    if (utf8.encode(raw).length > maxJsonBytes) return null;
    try {
      final decoded = jsonDecode(raw);
      if (decoded is! Map<Object?, Object?>) return null;
      return fromJsonMap(decoded, live: live);
    } on FormatException {
      return null;
    }
  }

  static WatchAppCatalog? fromBridgeResponse(Object? response) {
    if (response is! Map || response['status'] != 'OK') return null;
    final live = response['watchAppsLive'] == true;
    final rawJson = response['watchAppsJson'];
    if (rawJson is String) {
      return fromJsonString(rawJson, live: live);
    }
    final rawMap = response['watchApps'];
    if (rawMap is Map<Object?, Object?>) {
      return fromJsonMap(rawMap, live: live);
    }
    return null;
  }

  static WatchAppCatalog? fromJsonMap(
    Map<Object?, Object?> map, {
    required bool live,
  }) {
    if (map['version'] != 1) return null;
    final pair = map['pair'];
    final epoch = map['epoch'];
    final revision = map['revision'];
    final observedAt = map['observedAt'];
    final reunionComplete = map['reunionComplete'];
    final appInfoComplete = map['appInfoComplete'];
    final removabilityObserved = map['removabilityObserved'];
    final availableSystemAppsObserved = map['availableSystemAppsObserved'];
    final rawInstalled = map['installed'];
    final rawAvailable = map['availableSystem'];
    if (pair is! String ||
        !_uuidPattern.hasMatch(pair) ||
        epoch is! String ||
        !_uuidPattern.hasMatch(epoch) ||
        revision is! int ||
        revision < 0 ||
        observedAt is! int ||
        observedAt < 0 ||
        observedAt > _maxEpochMs ||
        reunionComplete is! bool ||
        appInfoComplete is! bool ||
        removabilityObserved is! bool ||
        availableSystemAppsObserved is! bool ||
        rawInstalled is! List ||
        rawInstalled.length > maxInstalled ||
        rawAvailable is! List ||
        rawAvailable.length > maxAvailableSystem) {
      return null;
    }

    final installedIds = <String>{};
    final installedList = <WatchAppInfo>[];
    for (final item in rawInstalled) {
      if (item is! Map) return null;
      final bundleId = item['bundleId'];
      if (bundleId is! String ||
          !isValidBundleId(bundleId) ||
          !installedIds.add(bundleId)) {
        return null;
      }
      final name = _cleanText(item['name'], 255);
      if (name == null) return null;
      final localizedNames = _parseLocalizedNames(item['localizedNames']);
      if (localizedNames == null) return null;
      final rawShortVersion = item['shortVersion'];
      final shortVersion = rawShortVersion == null
          ? null
          : _cleanText(rawShortVersion, 64);
      if (rawShortVersion != null && shortVersion == null) return null;
      final rawBundleVersion = item['bundleVersion'];
      final bundleVersion = rawBundleVersion == null
          ? null
          : _cleanText(rawBundleVersion, 64);
      if (rawBundleVersion != null && bundleVersion == null) return null;
      final rawAppType = item['appType'];
      final rawAppMode = item['appMode'];
      final rawRemovability = item['removability'];
      final rawCanUninstall = item['canUninstall'];
      final placeholder = item['placeholder'];
      final beta = item['beta'];
      final profileValidated = item['profileValidated'];
      if (rawAppType is! int ||
          rawAppType < 0 ||
          rawAppType > 2 ||
          rawAppMode is! int ||
          rawAppMode < 0 ||
          rawAppMode > 3 ||
          rawRemovability is! int ||
          rawRemovability < 0 ||
          rawRemovability > 3 ||
          rawCanUninstall is! bool ||
          placeholder is! bool ||
          beta is! bool ||
          profileValidated is! bool) {
        return null;
      }
      final rawCompanion = item['companionBundleId'];
      String? companionBundleId;
      if (rawCompanion != null) {
        if (rawCompanion is! String || !isValidBundleId(rawCompanion)) {
          return null;
        }
        companionBundleId = rawCompanion;
      }
      final removability = WatchAppRemovability.fromCode(rawRemovability);
      if (rawCanUninstall &&
          (!removabilityObserved ||
              removability != WatchAppRemovability.possibleAndAllowed ||
              placeholder)) {
        return null;
      }
      installedList.add(
        WatchAppInfo(
          bundleId: bundleId,
          name: name,
          localizedNames: localizedNames,
          shortVersion: shortVersion,
          bundleVersion: bundleVersion,
          appType: WatchAppType.fromCode(rawAppType),
          appMode: WatchAppMode.fromCode(rawAppMode),
          companionBundleId: companionBundleId,
          removability: removability,
          canUninstall:
              live &&
              removabilityObserved &&
              rawCanUninstall &&
              removability == WatchAppRemovability.possibleAndAllowed &&
              !placeholder,
          canReinstall: false,
          placeholder: placeholder,
          beta: beta,
          profileValidated: profileValidated,
        ),
      );
    }

    final availableIds = <String>{};
    final availableList = <WatchAppInfo>[];
    for (final item in rawAvailable) {
      if (item is! Map) return null;
      final bundleId = item['bundleId'];
      if (bundleId is! String ||
          !isValidBundleId(bundleId) ||
          !availableIds.add(bundleId)) {
        return null;
      }
      final name = _cleanText(item['name'], 255);
      if (name == null) return null;
      final localizedNames = _parseLocalizedNames(item['localizedNames']);
      if (localizedNames == null) return null;
      final rawShortVersion = item['shortVersion'];
      final shortVersion = rawShortVersion == null
          ? null
          : _cleanText(rawShortVersion, 64);
      if (rawShortVersion != null && shortVersion == null) return null;
      final rawBundleVersion = item['bundleVersion'];
      final bundleVersion = rawBundleVersion == null
          ? null
          : _cleanText(rawBundleVersion, 64);
      if (rawBundleVersion != null && bundleVersion == null) return null;
      final rawAppType = item['appType'];
      final rawAppMode = item['appMode'];
      final rawCanReinstall = item['canReinstall'];
      if (rawAppType != 1 ||
          rawAppMode is! int ||
          rawAppMode < 0 ||
          rawAppMode > 3 ||
          rawCanReinstall is! bool) {
        return null;
      }
      if (rawCanReinstall &&
          (!reunionComplete ||
              !availableSystemAppsObserved ||
              installedIds.contains(bundleId))) {
        return null;
      }
      availableList.add(
        WatchAppInfo(
          bundleId: bundleId,
          name: name,
          localizedNames: localizedNames,
          shortVersion: shortVersion,
          bundleVersion: bundleVersion,
          appType: WatchAppType.system,
          appMode: WatchAppMode.fromCode(rawAppMode),
          removability: WatchAppRemovability.unknown,
          canUninstall: false,
          canReinstall:
              live &&
              reunionComplete &&
              availableSystemAppsObserved &&
              rawCanReinstall &&
              !installedIds.contains(bundleId),
        ),
      );
    }

    WatchAppActionError? lastError;
    if (map['lastError'] != null) {
      lastError = WatchAppActionError.parse(map['lastError']);
      if (lastError == null) return null;
    }

    return WatchAppCatalog(
      pair: pair,
      epoch: epoch,
      revision: revision,
      observedAt: observedAt,
      live: live,
      reunionComplete: reunionComplete,
      appInfoComplete: appInfoComplete,
      removabilityObserved: removabilityObserved,
      availableSystemAppsObserved: availableSystemAppsObserved,
      installed: List<WatchAppInfo>.unmodifiable(installedList),
      availableSystem: List<WatchAppInfo>.unmodifiable(availableList),
      lastError: lastError,
    );
  }

  bool get complete => reunionComplete && appInfoComplete;

  WatchAppInfo? findInstalled(String bundleId) {
    for (final app in installed) {
      if (app.bundleId == bundleId) return app;
    }
    return null;
  }

  WatchAppInfo? findAvailableSystem(String bundleId) {
    for (final app in availableSystem) {
      if (app.bundleId == bundleId) return app;
    }
    return null;
  }

  bool canUninstallApp(String bundleId) {
    if (!live || !removabilityObserved) return false;
    final app = findInstalled(bundleId);
    return app != null &&
        app.canUninstall &&
        app.removability == WatchAppRemovability.possibleAndAllowed &&
        !app.placeholder;
  }

  bool canReinstallSystemApp(String bundleId) {
    if (!live || !reunionComplete || !availableSystemAppsObserved) return false;
    if (findInstalled(bundleId) != null) return false;
    final app = findAvailableSystem(bundleId);
    return app != null && app.canReinstall;
  }

  WatchAppCatalog asOfflineReadOnly() => WatchAppCatalog(
    pair: pair,
    epoch: epoch,
    revision: revision,
    observedAt: observedAt,
    live: false,
    reunionComplete: reunionComplete,
    appInfoComplete: appInfoComplete,
    removabilityObserved: removabilityObserved,
    availableSystemAppsObserved: availableSystemAppsObserved,
    installed: List<WatchAppInfo>.unmodifiable(
      installed.map((app) => app.asOfflineReadOnly()),
    ),
    availableSystem: List<WatchAppInfo>.unmodifiable(
      availableSystem.map((app) => app.asOfflineReadOnly()),
    ),
    lastError: lastError,
  );

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchAppCatalog &&
          pair == other.pair &&
          epoch == other.epoch &&
          revision == other.revision &&
          observedAt == other.observedAt &&
          live == other.live &&
          reunionComplete == other.reunionComplete &&
          appInfoComplete == other.appInfoComplete &&
          removabilityObserved == other.removabilityObserved &&
          availableSystemAppsObserved == other.availableSystemAppsObserved &&
          listEquals(installed, other.installed) &&
          listEquals(availableSystem, other.availableSystem) &&
          lastError == other.lastError;

  @override
  int get hashCode => Object.hash(
    pair,
    epoch,
    revision,
    observedAt,
    live,
    reunionComplete,
    appInfoComplete,
    removabilityObserved,
    availableSystemAppsObserved,
    Object.hashAll(installed),
    Object.hashAll(availableSystem),
    lastError,
  );
}

/// Compact Watch apps catalog metadata carried in connection state broadcasts.
final class WatchAppsMetadata {
  static const int _maxEpochMs = 8640000000000000;
  static final RegExp _uuidPattern = RegExp(
    r'^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$',
  );

  final int? observedAt;
  final int? revision;
  final int installedCount;
  final int availableSystemCount;
  final bool removabilityObserved;
  final bool complete;
  final String? pair;
  final String? epoch;
  final int? seq;

  const WatchAppsMetadata({
    this.observedAt,
    this.revision,
    this.installedCount = 0,
    this.availableSystemCount = 0,
    this.removabilityObserved = false,
    this.complete = false,
    this.pair,
    this.epoch,
    this.seq,
  });

  bool get observed => observedAt != null && revision != null;

  factory WatchAppsMetadata.fromBridge(Map data) {
    if (data['connected'] != true) {
      return const WatchAppsMetadata();
    }
    final rawObservedAt = data['watchAppsObservedAt'];
    final observedAt =
        rawObservedAt is int &&
            rawObservedAt >= 0 &&
            rawObservedAt <= _maxEpochMs
        ? rawObservedAt
        : null;
    final rawRevision = data['watchAppsRevision'];
    final revision = rawRevision is int && rawRevision >= 0
        ? rawRevision
        : null;
    final rawInstalled = data['watchAppsCount'];
    final installedCount = rawInstalled is int && rawInstalled >= 0
        ? rawInstalled
        : 0;
    final rawAvailable = data['watchAppsAvailableSystemCount'];
    final availableSystemCount = rawAvailable is int && rawAvailable >= 0
        ? rawAvailable
        : 0;
    final rawPair = data['watchAppsPair'];
    final pair = rawPair is String && _uuidPattern.hasMatch(rawPair)
        ? rawPair
        : null;
    final rawEpoch = data['watchAppsEpoch'];
    final epoch = rawEpoch is String && _uuidPattern.hasMatch(rawEpoch)
        ? rawEpoch
        : null;
    final rawSeq = data['watchAppsSeq'];
    final seq = rawSeq is int && rawSeq >= 0 ? rawSeq : null;
    return WatchAppsMetadata(
      observedAt: observedAt,
      revision: revision,
      installedCount: installedCount,
      availableSystemCount: availableSystemCount,
      removabilityObserved: data['watchAppsRemovabilityObserved'] == true,
      complete: data['watchAppsComplete'] == true,
      pair: pair,
      epoch: epoch,
      seq: seq,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchAppsMetadata &&
          observedAt == other.observedAt &&
          revision == other.revision &&
          installedCount == other.installedCount &&
          availableSystemCount == other.availableSystemCount &&
          removabilityObserved == other.removabilityObserved &&
          complete == other.complete &&
          pair == other.pair &&
          epoch == other.epoch &&
          seq == other.seq;

  @override
  int get hashCode => Object.hash(
    observedAt,
    revision,
    installedCount,
    availableSystemCount,
    removabilityObserved,
    complete,
    pair,
    epoch,
    seq,
  );
}
