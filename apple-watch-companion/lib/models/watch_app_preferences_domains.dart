part of 'watch_app_preferences.dart';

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
    final lastReason = parseWatchSafeInt(raw['lastReason']);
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
  int get hashCode => Object.hash(
    observed,
    globalAllow,
    globalAutoLaunch,
    Object.hashAll(apps),
  );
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
