part of 'watch_app_preferences.dart';

String? _encodeBoundedWatchAppPrefDelta(Map<String, Object?> payload) {
  final encoded = jsonEncode(payload);
  if (utf8.encode(encoded).length >
          WatchAppPreferencesSnapshot.maxCommandJsonBytes ||
      kWatchControlCharsPattern.hasMatch(encoded)) {
    return null;
  }
  return encoded;
}

String? _encodeAppStoreDelta({
  bool? autoDownloadsEnabled,
  bool? autoUpdatesEnabled,
}) {
  if (autoDownloadsEnabled == null && autoUpdatesEnabled == null) {
    return null;
  }
  return _encodeBoundedWatchAppPrefDelta({
    'kind': 'appStore',
    'autoDownloadsEnabled': ?autoDownloadsEnabled,
    'autoUpdatesEnabled': ?autoUpdatesEnabled,
  });
}

String? _encodeIconMoveDelta({
  required String moveBundleId,
  required int toIndex,
}) {
  if (!WatchAppPreferencesSnapshot.isValidBundleId(moveBundleId) ||
      toIndex < 0 ||
      toIndex >= WatchAppPreferencesSnapshot.maxNodes) {
    return null;
  }
  return _encodeBoundedWatchAppPrefDelta({
    'kind': 'iconPositions',
    'moveBundleId': moveBundleId,
    'toIndex': toIndex,
  });
}

String? _encodeIconOrderDelta(List<String> orderedBundleIds) {
  if (orderedBundleIds.isEmpty ||
      orderedBundleIds.length > WatchAppPreferencesSnapshot.maxNodes) {
    return null;
  }
  final seen = <String>{};
  for (final id in orderedBundleIds) {
    if (!WatchAppPreferencesSnapshot.isValidBundleId(id) || !seen.add(id)) {
      return null;
    }
  }
  return _encodeBoundedWatchAppPrefDelta({
    'kind': 'iconPositions',
    'orderedBundleIds': orderedBundleIds,
  });
}

String? _encodeFavoritesDelta(List<String> bundleIds) {
  if (bundleIds.length > WatchAppPreferencesSnapshot.maxFavorites) return null;
  final seen = <String>{};
  for (final id in bundleIds) {
    if (!WatchAppPreferencesSnapshot.isValidBundleId(id) || !seen.add(id)) {
      return null;
    }
  }
  return _encodeBoundedWatchAppPrefDelta({
    'kind': 'favoriteApplications',
    'bundleIds': bundleIds,
  });
}

String? _encodeLiveActivitiesGlobalDelta({
  required bool allow,
  required bool autoLaunch,
}) => _encodeBoundedWatchAppPrefDelta({
  'kind': 'liveActivitiesGlobal',
  'allow': allow,
  'autoLaunch': autoLaunch,
});

String? _encodeLiveActivitiesAppDelta({
  required String bundleId,
  bool resetToDefault = false,
  bool? allow,
  int? autoLaunchBehavior,
}) {
  if (!WatchAppPreferencesSnapshot.isValidPerAppBundleId(bundleId)) return null;
  if (resetToDefault) {
    return _encodeBoundedWatchAppPrefDelta({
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
  return _encodeBoundedWatchAppPrefDelta({
    'kind': 'liveActivitiesApp',
    'bundleId': bundleId,
    'allow': ?allow,
    'autoLaunchBehavior': ?autoLaunchBehavior,
  });
}

String? _encodeBacklightPrivacyGlobalDelta({
  required bool privateForApp,
  required bool privateForNotification,
  required bool privateForLiveActivities,
}) => _encodeBoundedWatchAppPrefDelta({
  'kind': 'backlightPrivacyGlobal',
  'privateForApp': privateForApp,
  'privateForNotification': privateForNotification,
  'privateForLiveActivities': privateForLiveActivities,
});

String? _encodeBacklightPrivacyAppDelta({
  required String bundleId,
  bool resetToDefault = false,
  bool? privateForApp,
  bool? privateForNotification,
  bool? privateForLiveActivities,
}) {
  if (!WatchAppPreferencesSnapshot.isValidPerAppBundleId(bundleId)) return null;
  if (resetToDefault) {
    return _encodeBoundedWatchAppPrefDelta({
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
  return _encodeBoundedWatchAppPrefDelta({
    'kind': 'backlightPrivacyApp',
    'bundleId': bundleId,
    'privateForApp': ?privateForApp,
    'privateForNotification': ?privateForNotification,
    'privateForLiveActivities': ?privateForLiveActivities,
  });
}

String? _encodeReturnToAppDelta({
  required String bundleId,
  bool resetToDefault = false,
  bool includeCustomTimeout = false,
  int? customTimeoutSeconds,
  bool? alwaysReturnInSession,
}) {
  if (!WatchAppPreferencesSnapshot.isValidPerAppBundleId(bundleId)) return null;
  if (resetToDefault) {
    return _encodeBoundedWatchAppPrefDelta({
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
  return _encodeBoundedWatchAppPrefDelta({
    'kind': 'returnToApp',
    'bundleId': bundleId,
    if (includeCustomTimeout) 'customTimeoutSeconds': customTimeoutSeconds,
    'alwaysReturnInSession': ?alwaysReturnInSession,
  });
}

String? _encodeDepthAutoLaunchDelta({
  required int behavior,
  String? bundleId,
  required int threshold,
}) {
  if (behavior < 0 || behavior > 2 || threshold < 0 || threshold > 1) {
    return null;
  }
  if (behavior == 1 &&
      (bundleId == null ||
          !WatchAppPreferencesSnapshot.isValidBundleId(bundleId))) {
    return null;
  }
  if (bundleId != null &&
      !WatchAppPreferencesSnapshot.isValidBundleId(bundleId)) {
    return null;
  }
  return _encodeBoundedWatchAppPrefDelta({
    'kind': 'depthAutoLaunch',
    'behavior': behavior,
    'bundleId': ?bundleId,
    'threshold': threshold,
  });
}

String? _encodeStingQuickSwitchDelta({
  bool? enabled,
  Map<String, bool>? actionAvailability,
}) {
  if (enabled == null &&
      (actionAvailability == null || actionAvailability.isEmpty)) {
    return null;
  }
  if (actionAvailability != null) {
    if (actionAvailability.length >
        WatchAppPreferencesSnapshot.maxStingActions) {
      return null;
    }
    for (final key in actionAvailability.keys) {
      if (!WatchAppPreferencesSnapshot.isValidStingActionKey(key)) return null;
    }
  }
  return _encodeBoundedWatchAppPrefDelta({
    'kind': 'stingQuickSwitch',
    'enabled': ?enabled,
    'actionAvailability': ?actionAvailability,
  });
}
