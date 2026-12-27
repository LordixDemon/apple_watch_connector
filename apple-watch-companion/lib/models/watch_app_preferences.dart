import 'dart:convert';
import 'package:flutter/foundation.dart';
import 'watch_json_helpers.dart';

part 'watch_app_preferences_domains.dart';
part 'watch_app_preferences_encoders.dart';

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
  static const int maxSafeJsonInt = kWatchMaxSafeInt;
  static final RegExp _stingActionKeyPattern = RegExp(
    r'^[A-Za-z0-9._-]{1,64}$',
  );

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

  static bool isValidBundleId(String value) => isValidWatchBundleId(value);

  static bool isValidPerAppBundleId(String value) =>
      isValidBundleId(value) && value != globalAllAppsBundleId;

  static bool isValidStingActionKey(String value) =>
      _stingActionKeyPattern.hasMatch(value);

  static WatchAppPreferencesSnapshot? fromJsonString(
    String raw, {
    required bool live,
  }) {
    final decoded = decodeBoundedWatchJsonMap(
      raw,
      maxJsonBytes,
      rejectControlChars: true,
    );
    if (decoded == null) return null;
    return fromJsonMap(decoded, live: live);
  }

  static WatchAppPreferencesSnapshot? fromBridgeResponse(Object? response) =>
      unpackWatchBridgeResponse(
        response,
        liveKey: 'watchAppPrefsLive',
        jsonKey: 'watchAppPrefsJson',
        mapKey: 'watchAppPrefs',
        fromJsonString: fromJsonString,
        fromJsonMap: fromJsonMap,
      );

  static WatchAppPreferencesSnapshot? fromJsonMap(
    Map<Object?, Object?> map, {
    required bool live,
  }) {
    if (map['version'] != 1) return null;
    final pair = map['pair'];
    final epoch = map['epoch'];
    final revision = parseWatchSafeInt(map['revision']);
    final observedAt = parseWatchEpochMs(map['observedAt']);
    final rawCanEdit = map['canEdit'];
    final rawTruncated = map['truncated'];
    if (pair is! String ||
        !isValidWatchUuid(pair) ||
        epoch is! String ||
        !isValidWatchUuid(epoch) ||
        revision == null ||
        observedAt == null ||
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

  static String? encodeAppStoreDelta({
    bool? autoDownloadsEnabled,
    bool? autoUpdatesEnabled,
  }) => _encodeAppStoreDelta(
    autoDownloadsEnabled: autoDownloadsEnabled,
    autoUpdatesEnabled: autoUpdatesEnabled,
  );

  static String? encodeIconMoveDelta({
    required String moveBundleId,
    required int toIndex,
  }) => _encodeIconMoveDelta(moveBundleId: moveBundleId, toIndex: toIndex);

  static String? encodeIconOrderDelta(List<String> orderedBundleIds) =>
      _encodeIconOrderDelta(orderedBundleIds);

  static String? encodeFavoritesDelta(List<String> bundleIds) =>
      _encodeFavoritesDelta(bundleIds);

  static String? encodeLiveActivitiesGlobalDelta({
    required bool allow,
    required bool autoLaunch,
  }) => _encodeLiveActivitiesGlobalDelta(allow: allow, autoLaunch: autoLaunch);

  static String? encodeLiveActivitiesAppDelta({
    required String bundleId,
    bool resetToDefault = false,
    bool? allow,
    int? autoLaunchBehavior,
  }) => _encodeLiveActivitiesAppDelta(
    bundleId: bundleId,
    resetToDefault: resetToDefault,
    allow: allow,
    autoLaunchBehavior: autoLaunchBehavior,
  );

  static String? encodeBacklightPrivacyGlobalDelta({
    required bool privateForApp,
    required bool privateForNotification,
    required bool privateForLiveActivities,
  }) => _encodeBacklightPrivacyGlobalDelta(
    privateForApp: privateForApp,
    privateForNotification: privateForNotification,
    privateForLiveActivities: privateForLiveActivities,
  );

  static String? encodeBacklightPrivacyAppDelta({
    required String bundleId,
    bool resetToDefault = false,
    bool? privateForApp,
    bool? privateForNotification,
    bool? privateForLiveActivities,
  }) => _encodeBacklightPrivacyAppDelta(
    bundleId: bundleId,
    resetToDefault: resetToDefault,
    privateForApp: privateForApp,
    privateForNotification: privateForNotification,
    privateForLiveActivities: privateForLiveActivities,
  );

  static String? encodeReturnToAppDelta({
    required String bundleId,
    bool resetToDefault = false,
    bool includeCustomTimeout = false,
    int? customTimeoutSeconds,
    bool? alwaysReturnInSession,
  }) => _encodeReturnToAppDelta(
    bundleId: bundleId,
    resetToDefault: resetToDefault,
    includeCustomTimeout: includeCustomTimeout,
    customTimeoutSeconds: customTimeoutSeconds,
    alwaysReturnInSession: alwaysReturnInSession,
  );

  static String? encodeDepthAutoLaunchDelta({
    required int behavior,
    String? bundleId,
    required int threshold,
  }) => _encodeDepthAutoLaunchDelta(
    behavior: behavior,
    bundleId: bundleId,
    threshold: threshold,
  );

  static String? encodeStingQuickSwitchDelta({
    bool? enabled,
    Map<String, bool>? actionAvailability,
  }) => _encodeStingQuickSwitchDelta(
    enabled: enabled,
    actionAvailability: actionAvailability,
  );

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
    final observedAt = parseWatchEpochMs(data['watchAppPrefsObservedAt']);
    final revision = parseWatchSafeInt(data['watchAppPrefsRevision']);
    final rawIcons = data['watchAppPrefsIconCount'];
    final iconCount = rawIcons is int && rawIcons >= 0 ? rawIcons : 0;
    final rawFavs = data['watchAppPrefsFavoritesCount'];
    final favoritesCount = rawFavs is int && rawFavs >= 0 ? rawFavs : 0;
    final rawPair = data['watchAppPrefsPair'];
    final pair = rawPair is String && isValidWatchUuid(rawPair)
        ? rawPair
        : null;
    final rawEpoch = data['watchAppPrefsEpoch'];
    final epoch = rawEpoch is String && isValidWatchUuid(rawEpoch)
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
