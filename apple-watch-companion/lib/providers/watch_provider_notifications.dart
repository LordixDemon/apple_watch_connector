part of 'watch_provider.dart';

mixin _WatchProviderNotificationsMixin on _WatchProviderBase {
  static const int _maxIconCacheEntries = 512;
  static const int _maxIconBatchSize = 32;

  List<NotificationAppPolicy> _notificationCatalogApps = const [];
  int _loadedCatalogRevision = -1;
  int _failedCatalogRevision = -1;
  bool _catalogLoaded = false;
  bool _notificationCatalogLoading = false;
  String? _cachedNotificationPairId;
  int _notificationCacheGeneration = 0;
  bool _lastNotificationConnected = false;
  Future<NotificationAppCatalog?>? _inFlightCatalogFetch;
  final Map<String, Uint8List> _notificationAppIcons = {};
  Map<String, Uint8List> _unmodifiableAppIcons = const {};
  final Set<String> _missingNotificationAppIcons = {};
  final Set<String> _inFlightIconPackages = {};

  bool get _hasNotificationCacheState =>
      _catalogLoaded ||
      _loadedCatalogRevision != -1 ||
      _failedCatalogRevision != -1 ||
      _cachedNotificationPairId != null ||
      _notificationCatalogApps.isNotEmpty ||
      _notificationAppIcons.isNotEmpty ||
      _missingNotificationAppIcons.isNotEmpty ||
      _inFlightIconPackages.isNotEmpty ||
      _inFlightCatalogFetch != null ||
      _notificationCatalogLoading;

  void _clearNotificationCaches() {
    _notificationCacheGeneration++;
    _catalogLoaded = false;
    _loadedCatalogRevision = -1;
    _failedCatalogRevision = -1;
    _cachedNotificationPairId = null;
    _notificationCatalogApps = const [];
    _notificationAppIcons.clear();
    _unmodifiableAppIcons = const {};
    _missingNotificationAppIcons.clear();
    _inFlightIconPackages.clear();
    _inFlightCatalogFetch = null;
    _notificationCatalogLoading = false;
  }

  void _syncNotificationCatalog() {
    final obs = _observations.notifications;
    if (!obs.available) {
      _lastNotificationConnected = false;
      if (_hasNotificationCacheState) {
        _clearNotificationCaches();
      }
      return;
    }

    final currentPair = _observations.device.id;
    if (currentPair.isNotEmpty &&
        _cachedNotificationPairId != null &&
        currentPair != _cachedNotificationPairId) {
      _clearNotificationCaches();
    }
    if (currentPair.isNotEmpty) {
      _cachedNotificationPairId = currentPair;
    }

    final reconnected = !_lastNotificationConnected && obs.connected;
    _lastNotificationConnected = obs.connected;
    if (reconnected) {
      _failedCatalogRevision = -1;
    } else if (_failedCatalogRevision != -1 &&
        obs.catalogRevision != _failedCatalogRevision) {
      _failedCatalogRevision = -1;
    }

    if (_catalogLoaded &&
        obs.apps.isEmpty &&
        obs.catalogRevision > 0 &&
        obs.catalogRevision != _loadedCatalogRevision &&
        obs.catalogRevision != _failedCatalogRevision &&
        _inFlightCatalogFetch == null) {
      _missingNotificationAppIcons.clear();
      unawaited(listNotificationApps());
    }
  }

  NotificationRelayState get notifications {
    final base = _observations.notifications;
    if (!base.available ||
        base.apps.isNotEmpty ||
        _notificationCatalogApps.isEmpty) {
      return base;
    }
    return base.copyWithApps(
      _notificationCatalogApps,
      catalogRevision: _loadedCatalogRevision > base.catalogRevision
          ? _loadedCatalogRevision
          : null,
    );
  }

  Map<String, Uint8List> get notificationAppIcons => _unmodifiableAppIcons;
  bool get notificationCatalogLoading => _notificationCatalogLoading;
  int get notificationCacheGeneration => _notificationCacheGeneration;

  Future<bool> requestNotificationAccess() =>
      _bridge.requestNotificationAccess();

  Future<String> setNotificationRelay(
    bool enabled, {
    String? packageName,
    String? mode,
  }) => _bridge.setNotificationRelay(
    enabled,
    packageName: packageName,
    mode: mode,
  );

  Future<String> setNotificationScreenOnMode(NotificationScreenOnMode mode) =>
      _bridge.setNotificationScreenOnMode(mode);

  Future<String> setNotificationMirrorDnd(bool enabled) =>
      _bridge.setNotificationMirrorDnd(enabled);

  Future<String> setWatchNotificationSetting(String setting, bool enabled) =>
      _bridge.setWatchNotificationSetting(setting, enabled);

  Future<String> setNotificationAppConfig({
    required String packageName,
    int? alertLevel,
    int? grouping,
    bool? soundEnabled,
  }) => _bridge.setNotificationAppConfig(
    packageName: packageName,
    alertLevel: alertLevel,
    grouping: grouping,
    soundEnabled: soundEnabled,
  );

  Future<String> setBulkNotificationApps({
    required bool enabled,
    List<String>? packages,
  }) => _bridge.setBulkNotificationApps(enabled: enabled, packages: packages);

  Future<NotificationAppCatalog?> listNotificationApps({bool force = false}) {
    if (_disposed) return Future.value(null);
    if (force) {
      _failedCatalogRevision = -1;
    }
    final obs = _observations.notifications;
    if (!force &&
        _catalogLoaded &&
        obs.catalogRevision > 0 &&
        obs.catalogRevision == _loadedCatalogRevision) {
      return Future.value(
        NotificationAppCatalog(
          catalogRevision: _loadedCatalogRevision,
          blockedCount: obs.blockedCount,
          quietCount: obs.quietCount,
          apps: _notificationCatalogApps,
        ),
      );
    }
    final existing = _inFlightCatalogFetch;
    if (existing != null) return existing;
    final generation = _notificationCacheGeneration;
    final request = _fetchNotificationApps(generation);
    if (generation == _notificationCacheGeneration &&
        _notificationCatalogLoading) {
      _inFlightCatalogFetch = request;
    }
    return request;
  }

  Future<NotificationAppCatalog?> _fetchNotificationApps(int generation) async {
    final targetRevision = _observations.notifications.catalogRevision;
    final wasLoading = _notificationCatalogLoading;
    _notificationCatalogLoading = true;
    if (!wasLoading && !_disposed) notifyListeners();
    NotificationAppCatalog? catalog;
    try {
      if (_disposed || generation != _notificationCacheGeneration) return null;
      catalog = await _bridge.listNotificationApps();
      if (_disposed || generation != _notificationCacheGeneration) return null;
      if (catalog != null) {
        _notificationCatalogApps = catalog.apps;
        _loadedCatalogRevision = catalog.catalogRevision;
        _failedCatalogRevision = -1;
        _catalogLoaded = true;
      } else {
        _failedCatalogRevision = targetRevision;
      }
      return catalog;
    } finally {
      if (generation == _notificationCacheGeneration) {
        if (catalog == null && !_disposed) {
          _failedCatalogRevision = targetRevision;
        }
        _inFlightCatalogFetch = null;
        _notificationCatalogLoading = false;
        if (!_disposed) {
          notifyListeners();
          final obs = _observations.notifications;
          if (catalog != null &&
              obs.available &&
              _catalogLoaded &&
              obs.apps.isEmpty &&
              obs.catalogRevision > 0 &&
              obs.catalogRevision != _loadedCatalogRevision &&
              obs.catalogRevision != targetRevision) {
            _missingNotificationAppIcons.clear();
            unawaited(listNotificationApps());
          }
        }
      }
    }
  }

  Future<Map<String, Uint8List>> loadNotificationAppIcons(
    List<String> packages,
  ) async {
    if (_disposed || packages.isEmpty) return const {};
    final generation = _notificationCacheGeneration;
    final toFetch = <String>[];
    final seen = <String>{};
    for (final pkg in packages) {
      if (pkg.isEmpty || !seen.add(pkg)) continue;
      if (_notificationAppIcons.containsKey(pkg) ||
          _missingNotificationAppIcons.contains(pkg) ||
          _inFlightIconPackages.contains(pkg)) {
        continue;
      }
      toFetch.add(pkg);
    }
    if (toFetch.isNotEmpty) {
      _inFlightIconPackages.addAll(toFetch);
      var releasedCount = 0;
      try {
        for (var i = 0; i < toFetch.length; i += _maxIconBatchSize) {
          if (_disposed || generation != _notificationCacheGeneration) break;
          final end = (i + _maxIconBatchSize).clamp(0, toFetch.length);
          final chunk = toFetch.sublist(i, end);
          try {
            final batch = await _bridge.getNotificationAppIcons(chunk);
            if (_disposed || generation != _notificationCacheGeneration) break;
            var addedAny = false;
            if (batch.ok) {
              for (final entry in batch.icons.entries) {
                if (_notificationAppIcons.length >= _maxIconCacheEntries &&
                    !_notificationAppIcons.containsKey(entry.key)) {
                  _notificationAppIcons.remove(
                    _notificationAppIcons.keys.first,
                  );
                }
                _notificationAppIcons[entry.key] = entry.value;
                _missingNotificationAppIcons.remove(entry.key);
                addedAny = true;
              }
              if (!batch.capped) {
                for (final pkg in chunk) {
                  if (!batch.icons.containsKey(pkg)) {
                    _missingNotificationAppIcons.add(pkg);
                  }
                }
              }
            }
            if (addedAny) {
              _unmodifiableAppIcons = Map<String, Uint8List>.unmodifiable(
                _notificationAppIcons,
              );
              if (!_disposed) notifyListeners();
            }
          } finally {
            if (generation == _notificationCacheGeneration) {
              _inFlightIconPackages.removeAll(chunk);
            }
            releasedCount = end;
          }
        }
      } finally {
        if (generation == _notificationCacheGeneration &&
            releasedCount < toFetch.length) {
          _inFlightIconPackages.removeAll(toFetch.sublist(releasedCount));
        }
      }
    }
    if (_disposed || generation != _notificationCacheGeneration) {
      return const {};
    }
    return Map<String, Uint8List>.unmodifiable({
      for (final pkg in packages)
        if (_notificationAppIcons.containsKey(pkg))
          pkg: _notificationAppIcons[pkg]!,
    });
  }

  Future<NotificationDiagnosticsSnapshot?> loadNotificationDiagnostics() =>
      _bridge.loadNotificationDiagnostics();

  Future<String> retryPendingNotifications() =>
      _bridge.retryPendingNotifications();

  Future<({String status, String? requestId})> queueTestNotification(
    String? title,
    String? body, {
    String? sectionDisplayName,
    String? sectionId,
  }) => _bridge.queueNotificationTest(
    title,
    body,
    sectionDisplayName: sectionDisplayName,
    sectionId: sectionId,
  );

  Future<bool> sendTestNotification(
    String title,
    String body, {
    String? appName,
  }) async {
    return await _bridge.sendNotificationTest(
      title,
      body,
      sectionDisplayName: appName,
    );
  }

  Future<bool> triggerIncomingCall(
    String callerName,
    String callerNumber, {
    bool isVideo = false,
  }) async {
    return await _bridge.triggerIncomingCall(
      callerName,
      callerNumber,
      isVideo: isVideo,
    );
  }
}
