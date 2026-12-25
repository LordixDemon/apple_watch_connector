import 'dart:convert';
import 'package:flutter/foundation.dart';

/// App Store automatic download/update settings (`com.apple.appstored` / `AutoSettingsData`).
/// Raw Apple DSID values are never exposed across IPC; only [activeDsidPresent] is projected.
final class WatchAppStorePreferences {
  final bool observed;
  final bool activeDsidPresent;
  final bool autoDownloadsEnabled;
  final bool autoUpdatesEnabled;

  const WatchAppStorePreferences({
    this.observed = false,
    this.activeDsidPresent = false,
    this.autoDownloadsEnabled = false,
    this.autoUpdatesEnabled = true,
  });

  static WatchAppStorePreferences? fromJsonMap(Object? raw) {
    if (raw is! Map) return null;
    if (raw.containsKey('activeDsid') ||
        raw.containsKey('ActiveDSID') ||
        raw.containsKey('dsid')) {
      return null;
    }
    final observed = raw['observed'];
    final activeDsidPresent = raw['activeDsidPresent'];
    final autoDownloadsEnabled = raw['autoDownloadsEnabled'];
    final autoUpdatesEnabled = raw['autoUpdatesEnabled'];
    if (observed is! bool ||
        activeDsidPresent is! bool ||
        autoDownloadsEnabled is! bool ||
        autoUpdatesEnabled is! bool) {
      return null;
    }
    return WatchAppStorePreferences(
      observed: observed,
      activeDsidPresent: activeDsidPresent,
      autoDownloadsEnabled: autoDownloadsEnabled,
      autoUpdatesEnabled: autoUpdatesEnabled,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchAppStorePreferences &&
          observed == other.observed &&
          activeDsidPresent == other.activeDsidPresent &&
          autoDownloadsEnabled == other.autoDownloadsEnabled &&
          autoUpdatesEnabled == other.autoUpdatesEnabled;

  @override
  int get hashCode => Object.hash(
    observed,
    activeDsidPresent,
    autoDownloadsEnabled,
    autoUpdatesEnabled,
  );
}

/// Single Home Screen icon node (`com.apple.Carousel` / `IconPositions`).
final class WatchIconPositionNode {
  final String bundleId;
  final int q;
  final int r;

  const WatchIconPositionNode({
    required this.bundleId,
    required this.q,
    required this.r,
  });

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchIconPositionNode &&
          bundleId == other.bundleId &&
          q == other.q &&
          r == other.r;

  @override
  int get hashCode => Object.hash(bundleId, q, r);
}

/// Home Screen icon layout (`com.apple.Carousel` / `IconPositions`).
final class WatchIconPositionsPreferences {
  final bool observed;
  final bool verticalOnly;
  final int lastReason;
  final List<WatchIconPositionNode> nodes;

  const WatchIconPositionsPreferences({
    this.observed = false,
    this.verticalOnly = true,
    this.lastReason = 0,
    this.nodes = const [],
  });

  static WatchIconPositionsPreferences? fromJsonMap(Object? raw) {
    if (raw is! Map) return null;
    final observed = raw['observed'];
    final verticalOnly = raw['verticalOnly'];
    final lastReason = WatchAppPreferencesSnapshot._safeNonNegativeInt(
      raw['lastReason'],
    );
    final rawNodes = raw['nodes'];
    if (observed is! bool ||
        verticalOnly is! bool ||
        lastReason == null ||
        rawNodes is! List ||
        rawNodes.length > WatchAppPreferencesSnapshot.maxNodes) {
      return null;
    }
    final seen = <String>{};
    final nodes = <WatchIconPositionNode>[];
    for (final item in rawNodes) {
      if (item is! Map) return null;
      final bundleId = item['bundleId'];
      final q = item['q'];
      final r = item['r'];
      if (bundleId is! String ||
          !WatchAppPreferencesSnapshot.isValidBundleId(bundleId) ||
          !seen.add(bundleId) ||
          q is! int ||
          q < WatchAppPreferencesSnapshot.minHexCoord ||
          q > WatchAppPreferencesSnapshot.maxHexCoord ||
          r is! int ||
          r < WatchAppPreferencesSnapshot.minHexCoord ||
          r > WatchAppPreferencesSnapshot.maxHexCoord) {
        return null;
      }
      nodes.add(WatchIconPositionNode(bundleId: bundleId, q: q, r: r));
    }
    return WatchIconPositionsPreferences(
      observed: observed,
      verticalOnly: verticalOnly,
      lastReason: lastReason,
      nodes: List<WatchIconPositionNode>.unmodifiable(nodes),
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchIconPositionsPreferences &&
          observed == other.observed &&
          verticalOnly == other.verticalOnly &&
          lastReason == other.lastReason &&
          listEquals(nodes, other.nodes);

  @override
  int get hashCode =>
      Object.hash(observed, verticalOnly, lastReason, Object.hashAll(nodes));
}

/// Dock / App Switcher favorites (`FavoriteApplications` & `MaximumFavoriteApplications`).
final class WatchFavoriteAppsPreferences {
  final bool observed;
  final int maxFavorites;
  final List<String> bundleIds;

  const WatchFavoriteAppsPreferences({
    this.observed = false,
    this.maxFavorites = 10,
    this.bundleIds = const [],
  });

  static WatchFavoriteAppsPreferences? fromJsonMap(Object? raw) {
    if (raw is! Map) return null;
    final observed = raw['observed'];
    final maxFavorites = raw['maxFavorites'];
    final rawIds = raw['bundleIds'];
    if (observed is! bool ||
        maxFavorites is! int ||
        maxFavorites < 1 ||
        maxFavorites > WatchAppPreferencesSnapshot.maxFavorites ||
        rawIds is! List ||
        rawIds.length > WatchAppPreferencesSnapshot.maxFavorites) {
      return null;
    }
    final seen = <String>{};
    final bundleIds = <String>[];
    for (final item in rawIds) {
      if (item is! String ||
          !WatchAppPreferencesSnapshot.isValidBundleId(item) ||
          !seen.add(item)) {
        return null;
      }
      bundleIds.add(item);
    }
    return WatchFavoriteAppsPreferences(
      observed: observed,
      maxFavorites: maxFavorites,
      bundleIds: List<String>.unmodifiable(bundleIds),
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchFavoriteAppsPreferences &&
          observed == other.observed &&
          maxFavorites == other.maxFavorites &&
          listEquals(bundleIds, other.bundleIds);

  @override
  int get hashCode =>
      Object.hash(observed, maxFavorites, Object.hashAll(bundleIds));
}

/// Per-app Live Activities setting entry (`LiveActivitiesAppSettings`).
final class WatchLiveActivitiesAppEntry {
  final String bundleId;
  final bool allow;
  final int autoLaunchBehavior;

  const WatchLiveActivitiesAppEntry({
    required this.bundleId,
    required this.allow,
    required this.autoLaunchBehavior,
  });

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchLiveActivitiesAppEntry &&
          bundleId == other.bundleId &&
          allow == other.allow &&
          autoLaunchBehavior == other.autoLaunchBehavior;

  @override
  int get hashCode => Object.hash(bundleId, allow, autoLaunchBehavior);
}

/// Global and per-app Live Activities preferences (`LiveActivitiesAppSettings`).
final class WatchLiveActivitiesPreferences {
  final bool observed;
  final bool globalAllow;
  final bool globalAutoLaunch;
  final List<WatchLiveActivitiesAppEntry> apps;

  const WatchLiveActivitiesPreferences({
    this.observed = false,
    this.globalAllow = true,
    this.globalAutoLaunch = true,
    this.apps = const [],
  });

  WatchLiveActivitiesAppEntry? findApp(String bundleId) {
    for (final app in apps) {
      if (app.bundleId == bundleId) return app;
    }
    return null;
  }

  static WatchLiveActivitiesPreferences? fromJsonMap(Object? raw) {
    if (raw is! Map) return null;
    final observed = raw['observed'];
    final globalAllow = raw['globalAllow'];
    final globalAutoLaunch = raw['globalAutoLaunch'];
    final rawApps = raw['apps'];
    if (observed is! bool ||
        globalAllow is! bool ||
        globalAutoLaunch is! bool ||
        rawApps is! List ||
        rawApps.length > WatchAppPreferencesSnapshot.maxApps) {
      return null;
    }
    final seen = <String>{};
    final apps = <WatchLiveActivitiesAppEntry>[];
    for (final item in rawApps) {
      if (item is! Map) return null;
      final bundleId = item['bundleId'];
      final allow = item['allow'];
      final behavior = item['autoLaunchBehavior'];
      if (bundleId is! String ||
          !WatchAppPreferencesSnapshot.isValidPerAppBundleId(bundleId) ||
          !seen.add(bundleId) ||
          allow is! bool ||
          behavior is! int ||
          behavior < 0 ||
          behavior > 2) {
        return null;
      }
      apps.add(
        WatchLiveActivitiesAppEntry(
          bundleId: bundleId,
          allow: allow,
          autoLaunchBehavior: behavior,
        ),
      );
    }
    return WatchLiveActivitiesPreferences(
      observed: observed,
      globalAllow: globalAllow,
      globalAutoLaunch: globalAutoLaunch,
      apps: List<WatchLiveActivitiesAppEntry>.unmodifiable(apps),
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchLiveActivitiesPreferences &&
          observed == other.observed &&
          globalAllow == other.globalAllow &&
          globalAutoLaunch == other.globalAutoLaunch &&
          listEquals(apps, other.apps);

  @override
  int get hashCode =>
      Object.hash(observed, globalAllow, globalAutoLaunch, Object.hashAll(apps));
}

/// Per-app Always On privacy entry (`AppBacklightPrivacySettings`).
final class WatchBacklightPrivacyAppEntry {
  final String bundleId;
  final bool privateForApp;
  final bool privateForNotification;
  final bool privateForLiveActivities;

  const WatchBacklightPrivacyAppEntry({
    required this.bundleId,
    required this.privateForApp,
    required this.privateForNotification,
    required this.privateForLiveActivities,
  });

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchBacklightPrivacyAppEntry &&
          bundleId == other.bundleId &&
          privateForApp == other.privateForApp &&
          privateForNotification == other.privateForNotification &&
          privateForLiveActivities == other.privateForLiveActivities;

  @override
  int get hashCode => Object.hash(
    bundleId,
    privateForApp,
    privateForNotification,
    privateForLiveActivities,
  );
}

/// Global and per-app Always On privacy settings (`AppBacklightPrivacySettings`).
final class WatchBacklightPrivacyPreferences {
  final bool observed;
  final bool globalPrivateForApp;
  final bool globalPrivateForNotification;
  final bool globalPrivateForLiveActivities;
  final List<WatchBacklightPrivacyAppEntry> apps;

  const WatchBacklightPrivacyPreferences({
    this.observed = false,
    this.globalPrivateForApp = false,
    this.globalPrivateForNotification = false,
    this.globalPrivateForLiveActivities = false,
    this.apps = const [],
  });

  WatchBacklightPrivacyAppEntry? findApp(String bundleId) {
    for (final app in apps) {
      if (app.bundleId == bundleId) return app;
    }
    return null;
  }

  static WatchBacklightPrivacyPreferences? fromJsonMap(Object? raw) {
    if (raw is! Map) return null;
    final observed = raw['observed'];
    final globalApp = raw['globalPrivateForApp'];
    final globalNotif = raw['globalPrivateForNotification'];
    final globalLa = raw['globalPrivateForLiveActivities'];
    final rawApps = raw['apps'];
    if (observed is! bool ||
        globalApp is! bool ||
        globalNotif is! bool ||
        globalLa is! bool ||
        rawApps is! List ||
        rawApps.length > WatchAppPreferencesSnapshot.maxApps) {
      return null;
    }
    final seen = <String>{};
    final apps = <WatchBacklightPrivacyAppEntry>[];
    for (final item in rawApps) {
      if (item is! Map) return null;
      final bundleId = item['bundleId'];
      final privateForApp = item['privateForApp'];
      final privateForNotification = item['privateForNotification'];
      final privateForLiveActivities = item['privateForLiveActivities'];
      if (bundleId is! String ||
          !WatchAppPreferencesSnapshot.isValidPerAppBundleId(bundleId) ||
          !seen.add(bundleId) ||
          privateForApp is! bool ||
          privateForNotification is! bool ||
          privateForLiveActivities is! bool) {
        return null;
      }
      apps.add(
        WatchBacklightPrivacyAppEntry(
          bundleId: bundleId,
          privateForApp: privateForApp,
          privateForNotification: privateForNotification,
          privateForLiveActivities: privateForLiveActivities,
        ),
      );
    }
    return WatchBacklightPrivacyPreferences(
      observed: observed,
      globalPrivateForApp: globalApp,
      globalPrivateForNotification: globalNotif,
      globalPrivateForLiveActivities: globalLa,
      apps: List<WatchBacklightPrivacyAppEntry>.unmodifiable(apps),
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchBacklightPrivacyPreferences &&
          observed == other.observed &&
          globalPrivateForApp == other.globalPrivateForApp &&
          globalPrivateForNotification == other.globalPrivateForNotification &&
          globalPrivateForLiveActivities ==
              other.globalPrivateForLiveActivities &&
          listEquals(apps, other.apps);

  @override
  int get hashCode => Object.hash(
    observed,
    globalPrivateForApp,
    globalPrivateForNotification,
    globalPrivateForLiveActivities,
    Object.hashAll(apps),
  );
}

/// Per-app Return to Clock entry (`ReturnToAppSettings`).
final class WatchReturnToAppEntry {
  final String bundleId;
  final int? customTimeoutSeconds;
  final bool sessionCapable;
  final bool alwaysReturnInSession;

  const WatchReturnToAppEntry({
    required this.bundleId,
    this.customTimeoutSeconds,
    required this.sessionCapable,
    required this.alwaysReturnInSession,
  });

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchReturnToAppEntry &&
          bundleId == other.bundleId &&
          customTimeoutSeconds == other.customTimeoutSeconds &&
          sessionCapable == other.sessionCapable &&
          alwaysReturnInSession == other.alwaysReturnInSession;

  @override
  int get hashCode => Object.hash(
    bundleId,
    customTimeoutSeconds,
    sessionCapable,
    alwaysReturnInSession,
  );
}

/// Per-app Return to Clock preferences (`ReturnToAppSettings`).
final class WatchReturnToAppPreferences {
  final bool observed;
  final List<WatchReturnToAppEntry> apps;

  const WatchReturnToAppPreferences({
    this.observed = false,
    this.apps = const [],
  });

  WatchReturnToAppEntry? findApp(String bundleId) {
    for (final app in apps) {
      if (app.bundleId == bundleId) return app;
    }
    return null;
  }

  static WatchReturnToAppPreferences? fromJsonMap(Object? raw) {
    if (raw is! Map) return null;
    final observed = raw['observed'];
    final rawApps = raw['apps'];
    if (observed is! bool ||
        rawApps is! List ||
        rawApps.length > WatchAppPreferencesSnapshot.maxApps) {
      return null;
    }
    final seen = <String>{};
    final apps = <WatchReturnToAppEntry>[];
    for (final item in rawApps) {
      if (item is! Map) return null;
      final bundleId = item['bundleId'];
      final rawTimeout = item['customTimeoutSeconds'];
      final sessionCapable = item['sessionCapable'];
      final alwaysReturnInSession = item['alwaysReturnInSession'];
      if (bundleId is! String ||
          !WatchAppPreferencesSnapshot.isValidPerAppBundleId(bundleId) ||
          !seen.add(bundleId) ||
          sessionCapable is! bool ||
          alwaysReturnInSession is! bool) {
        return null;
      }
      int? customTimeoutSeconds;
      if (rawTimeout != null) {
        if (rawTimeout is! int ||
            (rawTimeout != -1 &&
                (rawTimeout < 0 ||
                    rawTimeout >
                        WatchAppPreferencesSnapshot.maxReturnTimeoutSeconds))) {
          return null;
        }
        customTimeoutSeconds = rawTimeout;
      }
      apps.add(
        WatchReturnToAppEntry(
          bundleId: bundleId,
          customTimeoutSeconds: customTimeoutSeconds,
          sessionCapable: sessionCapable,
          alwaysReturnInSession: alwaysReturnInSession,
        ),
      );
    }
    return WatchReturnToAppPreferences(
      observed: observed,
      apps: List<WatchReturnToAppEntry>.unmodifiable(apps),
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchReturnToAppPreferences &&
          observed == other.observed &&
          listEquals(apps, other.apps);

  @override
  int get hashCode => Object.hash(observed, Object.hashAll(apps));
}

/// Submersion / Depth auto-launch preferences (`AutoLaunchDepthSettings`).
final class WatchDepthAutoLaunchPreferences {
  final bool observed;
  final int behavior;
  final String? bundleId;
  final int threshold;

  const WatchDepthAutoLaunchPreferences({
    this.observed = false,
    this.behavior = 0,
    this.bundleId,
    this.threshold = 0,
  });

  static WatchDepthAutoLaunchPreferences? fromJsonMap(Object? raw) {
    if (raw is! Map) return null;
    final observed = raw['observed'];
    final behavior = raw['behavior'];
    final rawBundleId = raw['bundleId'];
    final threshold = raw['threshold'];
    if (observed is! bool ||
        behavior is! int ||
        behavior < 0 ||
        behavior > 2 ||
        threshold is! int ||
        threshold < 0 ||
        threshold > 1) {
      return null;
    }
    String? bundleId;
    if (rawBundleId != null) {
      if (rawBundleId is! String ||
          !WatchAppPreferencesSnapshot.isValidBundleId(rawBundleId)) {
        return null;
      }
      bundleId = rawBundleId;
    }
    return WatchDepthAutoLaunchPreferences(
      observed: observed,
      behavior: behavior,
      bundleId: bundleId,
      threshold: threshold,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchDepthAutoLaunchPreferences &&
          observed == other.observed &&
          behavior == other.behavior &&
          bundleId == other.bundleId &&
          threshold == other.threshold;

  @override
  int get hashCode => Object.hash(observed, behavior, bundleId, threshold);
}

/// Action Button Quick Switch settings (`StingQuickSwitchSettings`).
final class WatchStingQuickSwitchPreferences {
  final bool observed;
  final bool enabled;
  final Map<String, bool> actionAvailability;

  const WatchStingQuickSwitchPreferences({
    this.observed = false,
    this.enabled = true,
    this.actionAvailability = const {},
  });

  static WatchStingQuickSwitchPreferences? fromJsonMap(Object? raw) {
    if (raw is! Map) return null;
    final observed = raw['observed'];
    final enabled = raw['enabled'];
    final rawActions = raw['actionAvailability'];
    if (observed is! bool ||
        enabled is! bool ||
        rawActions is! Map ||
        rawActions.length > WatchAppPreferencesSnapshot.maxStingActions) {
      return null;
    }
    final clean = <String, bool>{};
    for (final entry in rawActions.entries) {
      final k = entry.key;
      final v = entry.value;
      if (k is! String ||
          !WatchAppPreferencesSnapshot.isValidStingActionKey(k) ||
          v is! bool) {
        return null;
      }
      clean[k] = v;
    }
    return WatchStingQuickSwitchPreferences(
      observed: observed,
      enabled: enabled,
      actionAvailability: Map<String, bool>.unmodifiable(clean),
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchStingQuickSwitchPreferences &&
          observed == other.observed &&
          enabled == other.enabled &&
          mapEquals(actionAvailability, other.actionAvailability);

  @override
  int get hashCode => Object.hash(
    observed,
    enabled,
    Object.hashAllUnordered(
      actionAvailability.entries.map((e) => Object.hash(e.key, e.value)),
    ),
  );
}

/// Decoded on-demand Watch App Preferences & Layout snapshot (`version: 1`).
final class WatchAppPreferencesSnapshot {
  static const int maxJsonBytes = 256 * 1024;
  static const int maxCommandJsonBytes = 12 * 1024;
  static const int maxNodes = 512;
  static const int maxFavorites = 32;
  static const int maxApps = 512;
  static const int maxStingActions = 64;
  static const int minHexCoord = -1000;
  static const int maxHexCoord = 1000;
  static const int maxReturnTimeoutSeconds = 86400;
  static const String globalAllAppsBundleId = 'com.apple.Carousel.AllApps';
  static const int maxSafeJsonInt = 9007199254740992;
  static const int _maxEpochMs = 8640000000000000;
  static final RegExp _uuidPattern = RegExp(
    r'^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$',
  );
  static final RegExp _bundleIdPattern = RegExp(r'^[A-Za-z0-9._-]{1,255}$');
  static final RegExp _asciiAlnumPattern = RegExp(r'[A-Za-z0-9]');
  static final RegExp _stingActionKeyPattern = RegExp(r'^[A-Za-z0-9._-]{1,64}$');
  static final RegExp _controlCharsPattern = RegExp(r'[\x00-\x1f\x7f-\x9f]');

  final String pair;
  final String epoch;
  final int revision;
  final int observedAt;
  final bool live;
  final bool canEdit;
  final bool truncated;
  final WatchAppStorePreferences appStore;
  final WatchIconPositionsPreferences iconPositions;
  final WatchFavoriteAppsPreferences favorites;
  final WatchLiveActivitiesPreferences liveActivities;
  final WatchBacklightPrivacyPreferences backlightPrivacy;
  final WatchReturnToAppPreferences returnToApp;
  final WatchDepthAutoLaunchPreferences depthAutoLaunch;
  final WatchStingQuickSwitchPreferences stingQuickSwitch;

  const WatchAppPreferencesSnapshot({
    required this.pair,
    required this.epoch,
    required this.revision,
    required this.observedAt,
    required this.live,
    required this.canEdit,
    this.truncated = false,
    this.appStore = const WatchAppStorePreferences(),
    this.iconPositions = const WatchIconPositionsPreferences(),
    this.favorites = const WatchFavoriteAppsPreferences(),
    this.liveActivities = const WatchLiveActivitiesPreferences(),
    this.backlightPrivacy = const WatchBacklightPrivacyPreferences(),
    this.returnToApp = const WatchReturnToAppPreferences(),
    this.depthAutoLaunch = const WatchDepthAutoLaunchPreferences(),
    this.stingQuickSwitch = const WatchStingQuickSwitchPreferences(),
  });

  static bool isValidBundleId(String value) =>
      _bundleIdPattern.hasMatch(value) &&
      !value.contains('..') &&
      _asciiAlnumPattern.hasMatch(value);

  static bool isValidPerAppBundleId(String value) =>
      isValidBundleId(value) && value != globalAllAppsBundleId;

  static bool isValidStingActionKey(String value) =>
      _stingActionKeyPattern.hasMatch(value);

  static int? _safeNonNegativeInt(Object? raw) =>
      raw is int && raw >= 0 && raw <= maxSafeJsonInt ? raw : null;

  static WatchAppPreferencesSnapshot? fromJsonString(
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

  static WatchAppPreferencesSnapshot? fromBridgeResponse(Object? response) {
    if (response is! Map || response['status'] != 'OK') return null;
    final live = response['watchAppPrefsLive'] == true;
    final rawJson = response['watchAppPrefsJson'];
    if (rawJson is String) {
      return fromJsonString(rawJson, live: live);
    }
    final rawMap = response['watchAppPrefs'];
    if (rawMap is Map<Object?, Object?>) {
      return fromJsonMap(rawMap, live: live);
    }
    return null;
  }

  static WatchAppPreferencesSnapshot? fromJsonMap(
    Map<Object?, Object?> map, {
    required bool live,
  }) {
    if (map['version'] != 1) return null;
    final pair = map['pair'];
    final epoch = map['epoch'];
    final revision = _safeNonNegativeInt(map['revision']);
    final observedAt = map['observedAt'];
    final rawCanEdit = map['canEdit'];
    final rawTruncated = map['truncated'];
    if (pair is! String ||
        !_uuidPattern.hasMatch(pair) ||
        epoch is! String ||
        !_uuidPattern.hasMatch(epoch) ||
        revision == null ||
        observedAt is! int ||
        observedAt < 0 ||
        observedAt > _maxEpochMs ||
        rawCanEdit is! bool ||
        (rawTruncated != null && rawTruncated is! bool)) {
      return null;
    }
    final appStore = WatchAppStorePreferences.fromJsonMap(map['appStore']);
    final iconPositions = WatchIconPositionsPreferences.fromJsonMap(
      map['iconPositions'],
    );
    final favorites = WatchFavoriteAppsPreferences.fromJsonMap(
      map['favorites'],
    );
    final liveActivities = WatchLiveActivitiesPreferences.fromJsonMap(
      map['liveActivities'],
    );
    final backlightPrivacy = WatchBacklightPrivacyPreferences.fromJsonMap(
      map['backlightPrivacy'],
    );
    final returnToApp = WatchReturnToAppPreferences.fromJsonMap(
      map['returnToApp'],
    );
    final depthAutoLaunch = WatchDepthAutoLaunchPreferences.fromJsonMap(
      map['depthAutoLaunch'],
    );
    final stingQuickSwitch = WatchStingQuickSwitchPreferences.fromJsonMap(
      map['stingQuickSwitch'],
    );
    if (appStore == null ||
        iconPositions == null ||
        favorites == null ||
        liveActivities == null ||
        backlightPrivacy == null ||
        returnToApp == null ||
        depthAutoLaunch == null ||
        stingQuickSwitch == null) {
      return null;
    }

    return WatchAppPreferencesSnapshot(
      pair: pair,
      epoch: epoch,
      revision: revision,
      observedAt: observedAt,
      live: live,
      canEdit: live && rawCanEdit,
      truncated: rawTruncated == true,
      appStore: appStore,
      iconPositions: iconPositions,
      favorites: favorites,
      liveActivities: liveActivities,
      backlightPrivacy: backlightPrivacy,
      returnToApp: returnToApp,
      depthAutoLaunch: depthAutoLaunch,
      stingQuickSwitch: stingQuickSwitch,
    );
  }

  WatchAppPreferencesSnapshot asOfflineReadOnly() =>
      WatchAppPreferencesSnapshot(
        pair: pair,
        epoch: epoch,
        revision: revision,
        observedAt: observedAt,
        live: false,
        canEdit: false,
        truncated: truncated,
        appStore: appStore,
        iconPositions: iconPositions,
        favorites: favorites,
        liveActivities: liveActivities,
        backlightPrivacy: backlightPrivacy,
        returnToApp: returnToApp,
        depthAutoLaunch: depthAutoLaunch,
        stingQuickSwitch: stingQuickSwitch,
      );

  static String? _encodeBoundedDelta(Map<String, Object?> payload) {
    final encoded = jsonEncode(payload);
    if (utf8.encode(encoded).length > maxCommandJsonBytes ||
        _controlCharsPattern.hasMatch(encoded)) {
      return null;
    }
    return encoded;
  }

  static String? encodeAppStoreDelta({
    bool? autoDownloadsEnabled,
    bool? autoUpdatesEnabled,
  }) {
    if (autoDownloadsEnabled == null && autoUpdatesEnabled == null) {
      return null;
    }
    return _encodeBoundedDelta({
      'kind': 'appStore',
      'autoDownloadsEnabled': ?autoDownloadsEnabled,
      'autoUpdatesEnabled': ?autoUpdatesEnabled,
    });
  }

  static String? encodeIconMoveDelta({
    required String moveBundleId,
    required int toIndex,
  }) {
    if (!isValidBundleId(moveBundleId) || toIndex < 0 || toIndex >= maxNodes) {
      return null;
    }
    return _encodeBoundedDelta({
      'kind': 'iconPositions',
      'moveBundleId': moveBundleId,
      'toIndex': toIndex,
    });
  }

  static String? encodeIconOrderDelta(List<String> orderedBundleIds) {
    if (orderedBundleIds.isEmpty || orderedBundleIds.length > maxNodes) {
      return null;
    }
    final seen = <String>{};
    for (final id in orderedBundleIds) {
      if (!isValidBundleId(id) || !seen.add(id)) return null;
    }
    return _encodeBoundedDelta({
      'kind': 'iconPositions',
      'orderedBundleIds': orderedBundleIds,
    });
  }

  static String? encodeFavoritesDelta(List<String> bundleIds) {
    if (bundleIds.length > maxFavorites) return null;
    final seen = <String>{};
    for (final id in bundleIds) {
      if (!isValidBundleId(id) || !seen.add(id)) return null;
    }
    return _encodeBoundedDelta({
      'kind': 'favoriteApplications',
      'bundleIds': bundleIds,
    });
  }

  static String? encodeLiveActivitiesGlobalDelta({
    required bool allow,
    required bool autoLaunch,
  }) => _encodeBoundedDelta({
    'kind': 'liveActivitiesGlobal',
    'allow': allow,
    'autoLaunch': autoLaunch,
  });

  static String? encodeLiveActivitiesAppDelta({
    required String bundleId,
    bool resetToDefault = false,
    bool? allow,
    int? autoLaunchBehavior,
  }) {
    if (!isValidPerAppBundleId(bundleId)) return null;
    if (resetToDefault) {
      return _encodeBoundedDelta({
        'kind': 'liveActivitiesApp',
        'bundleId': bundleId,
        'resetToDefault': true,
      });
    }
    if (allow == null && autoLaunchBehavior == null) return null;
    if (autoLaunchBehavior != null &&
        (autoLaunchBehavior < 0 || autoLaunchBehavior > 2)) {
      return null;
    }
    return _encodeBoundedDelta({
      'kind': 'liveActivitiesApp',
      'bundleId': bundleId,
      'allow': ?allow,
      'autoLaunchBehavior': ?autoLaunchBehavior,
    });
  }

  static String? encodeBacklightPrivacyGlobalDelta({
    required bool privateForApp,
    required bool privateForNotification,
    required bool privateForLiveActivities,
  }) => _encodeBoundedDelta({
    'kind': 'backlightPrivacyGlobal',
    'privateForApp': privateForApp,
    'privateForNotification': privateForNotification,
    'privateForLiveActivities': privateForLiveActivities,
  });

  static String? encodeBacklightPrivacyAppDelta({
    required String bundleId,
    bool resetToDefault = false,
    bool? privateForApp,
    bool? privateForNotification,
    bool? privateForLiveActivities,
  }) {
    if (!isValidPerAppBundleId(bundleId)) return null;
    if (resetToDefault) {
      return _encodeBoundedDelta({
        'kind': 'backlightPrivacyApp',
        'bundleId': bundleId,
        'resetToDefault': true,
      });
    }
    if (privateForApp == null &&
        privateForNotification == null &&
        privateForLiveActivities == null) {
      return null;
    }
    return _encodeBoundedDelta({
      'kind': 'backlightPrivacyApp',
      'bundleId': bundleId,
      'privateForApp': ?privateForApp,
      'privateForNotification': ?privateForNotification,
      'privateForLiveActivities': ?privateForLiveActivities,
    });
  }

  static String? encodeReturnToAppDelta({
    required String bundleId,
    bool resetToDefault = false,
    bool includeCustomTimeout = false,
    int? customTimeoutSeconds,
    bool? alwaysReturnInSession,
  }) {
    if (!isValidPerAppBundleId(bundleId)) return null;
    if (resetToDefault) {
      return _encodeBoundedDelta({
        'kind': 'returnToApp',
        'bundleId': bundleId,
        'resetToDefault': true,
      });
    }
    if (!includeCustomTimeout && alwaysReturnInSession == null) return null;
    if (includeCustomTimeout &&
        customTimeoutSeconds != null &&
        customTimeoutSeconds != -1 &&
        customTimeoutSeconds != 120 &&
        customTimeoutSeconds != 3600) {
      return null;
    }
    return _encodeBoundedDelta({
      'kind': 'returnToApp',
      'bundleId': bundleId,
      if (includeCustomTimeout) 'customTimeoutSeconds': customTimeoutSeconds,
      'alwaysReturnInSession': ?alwaysReturnInSession,
    });
  }

  static String? encodeDepthAutoLaunchDelta({
    required int behavior,
    String? bundleId,
    required int threshold,
  }) {
    if (behavior < 0 || behavior > 2 || threshold < 0 || threshold > 1) {
      return null;
    }
    if (behavior == 1 && (bundleId == null || !isValidBundleId(bundleId))) {
      return null;
    }
    if (bundleId != null && !isValidBundleId(bundleId)) return null;
    return _encodeBoundedDelta({
      'kind': 'depthAutoLaunch',
      'behavior': behavior,
      'bundleId': ?bundleId,
      'threshold': threshold,
    });
  }

  static String? encodeStingQuickSwitchDelta({
    bool? enabled,
    Map<String, bool>? actionAvailability,
  }) {
    if (enabled == null &&
        (actionAvailability == null || actionAvailability.isEmpty)) {
      return null;
    }
    if (actionAvailability != null) {
      if (actionAvailability.length > maxStingActions) return null;
      for (final key in actionAvailability.keys) {
        if (!isValidStingActionKey(key)) return null;
      }
    }
    return _encodeBoundedDelta({
      'kind': 'stingQuickSwitch',
      'enabled': ?enabled,
      'actionAvailability': ?actionAvailability,
    });
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchAppPreferencesSnapshot &&
          pair == other.pair &&
          epoch == other.epoch &&
          revision == other.revision &&
          observedAt == other.observedAt &&
          live == other.live &&
          canEdit == other.canEdit &&
          truncated == other.truncated &&
          appStore == other.appStore &&
          iconPositions == other.iconPositions &&
          favorites == other.favorites &&
          liveActivities == other.liveActivities &&
          backlightPrivacy == other.backlightPrivacy &&
          returnToApp == other.returnToApp &&
          depthAutoLaunch == other.depthAutoLaunch &&
          stingQuickSwitch == other.stingQuickSwitch;

  @override
  int get hashCode => Object.hash(
    pair,
    epoch,
    revision,
    observedAt,
    live,
    canEdit,
    truncated,
    appStore,
    iconPositions,
    favorites,
    liveActivities,
    backlightPrivacy,
    returnToApp,
    depthAutoLaunch,
    stingQuickSwitch,
  );
}

/// Compact Watch app preferences metadata carried in connection state broadcasts.
final class WatchAppPreferencesMetadata {
  static const int _maxEpochMs = 8640000000000000;
  static final RegExp _uuidPattern = RegExp(
    r'^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$',
  );

  final int? observedAt;
  final int? revision;
  final int iconCount;
  final int favoritesCount;
  final bool appStoreReady;
  final String? pair;
  final String? epoch;
  final int? seq;

  const WatchAppPreferencesMetadata({
    this.observedAt,
    this.revision,
    this.iconCount = 0,
    this.favoritesCount = 0,
    this.appStoreReady = false,
    this.pair,
    this.epoch,
    this.seq,
  });

  bool get observed => observedAt != null && revision != null;

  factory WatchAppPreferencesMetadata.fromBridge(Map data) {
    if (data['connected'] != true) {
      return const WatchAppPreferencesMetadata();
    }
    final rawObservedAt = data['watchAppPrefsObservedAt'];
    final observedAt =
        rawObservedAt is int &&
            rawObservedAt >= 0 &&
            rawObservedAt <= _maxEpochMs
        ? rawObservedAt
        : null;
    final rawRevision = data['watchAppPrefsRevision'];
    final revision =
        rawRevision is int &&
            rawRevision >= 0 &&
            rawRevision <= WatchAppPreferencesSnapshot.maxSafeJsonInt
        ? rawRevision
        : null;
    final rawIcons = data['watchAppPrefsIconCount'];
    final iconCount = rawIcons is int && rawIcons >= 0 ? rawIcons : 0;
    final rawFavs = data['watchAppPrefsFavoritesCount'];
    final favoritesCount = rawFavs is int && rawFavs >= 0 ? rawFavs : 0;
    final rawPair = data['watchAppPrefsPair'];
    final pair = rawPair is String && _uuidPattern.hasMatch(rawPair)
        ? rawPair
        : null;
    final rawEpoch = data['watchAppPrefsEpoch'];
    final epoch = rawEpoch is String && _uuidPattern.hasMatch(rawEpoch)
        ? rawEpoch
        : null;
    final rawSeq = data['watchAppPrefsSeq'];
    final seq = rawSeq is int && rawSeq >= 0 ? rawSeq : null;
    return WatchAppPreferencesMetadata(
      observedAt: observedAt,
      revision: revision,
      iconCount: iconCount,
      favoritesCount: favoritesCount,
      appStoreReady: data['watchAppPrefsAppStoreReady'] == true,
      pair: pair,
      epoch: epoch,
      seq: seq,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchAppPreferencesMetadata &&
          observedAt == other.observedAt &&
          revision == other.revision &&
          iconCount == other.iconCount &&
          favoritesCount == other.favoritesCount &&
          appStoreReady == other.appStoreReady &&
          pair == other.pair &&
          epoch == other.epoch &&
          seq == other.seq;

  @override
  int get hashCode => Object.hash(
    observedAt,
    revision,
    iconCount,
    favoritesCount,
    appStoreReady,
    pair,
    epoch,
    seq,
  );
}
