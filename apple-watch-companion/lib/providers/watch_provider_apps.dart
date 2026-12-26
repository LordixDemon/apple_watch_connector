part of 'watch_provider.dart';

mixin _WatchProviderAppsMixin on _WatchProviderBase {
  void _clearWatchAppsCache() => _watchAppsCache.clear();

  void _syncWatchAppsState() => _syncDomainCache<WatchAppCatalog>(
    cache: _watchAppsCache,
    featureEnabled: _features.appManagement,
    isObserved: () => _observations.watchApps.observed,
    metaRevision: () => _observations.watchApps.revision,
    metaEpoch: () => _observations.watchApps.epoch,
    asOfflineReadOnly: (c) => c.asOfflineReadOnly(),
    isLive: (c) => c.live,
    startFetch: _startWatchAppsFetch,
  );

  WatchAppsMetadata get watchAppsMetadata => _observations.watchApps;
  WatchAppCatalog? get watchAppCatalog => _watchAppsCache.snapshot;
  bool get watchAppsLoading => _watchAppsCache.loading;

  Future<WatchAppCatalog?> getWatchApps({bool force = false}) =>
      _getDomainSnapshot<WatchAppCatalog>(
        cache: _watchAppsCache,
        force: force,
        isObserved: () => _observations.watchApps.observed,
        metaRevision: () => _observations.watchApps.revision,
        metaEpoch: () => _observations.watchApps.epoch,
        startFetch: _startWatchAppsFetch,
      );

  Future<WatchAppCatalog?> _startWatchAppsFetch() =>
      _startDomainFetch<WatchAppCatalog>(
        cache: _watchAppsCache,
        fetch: (generation) => _fetchDomainSnapshot<WatchAppCatalog>(
          cache: _watchAppsCache,
          generation: generation,
          guardPairChange: false,
          isObserved: () => _observations.watchApps.observed,
          metaRevision: () => _observations.watchApps.revision,
          metaEpoch: () => _observations.watchApps.epoch,
          fetchFromBridge: _bridge.getWatchApps,
          getPair: (c) => c.pair,
          getEpoch: (c) => c.epoch,
          getRevision: (c) => c.revision,
          isLive: (c) => c.live,
          asOfflineReadOnly: (c) => c.asOfflineReadOnly(),
          startFetch: _startWatchAppsFetch,
        ),
      );

  Future<({String status, String? requestId})> refreshWatchApps() {
    if (_disposed || !_observations.device.isConnected) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    final pairId =
        _observations.watchApps.pair ??
        _bridge.sessionPairId ??
        (_observations.device.id.isNotEmpty ? _observations.device.id : null);
    final epoch =
        _observations.watchApps.epoch ??
        _bridge.sessionEpoch ??
        (_watchAppsCache.snapshot?.live == true
            ? _watchAppsCache.snapshot?.epoch
            : null);
    return _bridge.refreshWatchApps(pairId: pairId, epoch: epoch);
  }

  Future<({String status, String? requestId})> uninstallWatchApp(
    String bundleId,
  ) {
    if (_disposed || !_observations.device.isConnected) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    final catalog = _watchAppsCache.snapshot;
    if (catalog == null || !catalog.canUninstallApp(bundleId)) {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    final pairId = _observations.watchApps.pair ?? _bridge.sessionPairId;
    final epoch = _observations.watchApps.epoch ?? _bridge.sessionEpoch;
    if (pairId != catalog.pair || epoch != catalog.epoch) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _bridge.uninstallWatchApp(
      bundleId,
      pairId: catalog.pair,
      epoch: catalog.epoch,
    );
  }

  Future<({String status, String? requestId})> installSystemWatchApp(
    String bundleId,
  ) {
    if (_disposed || !_observations.device.isConnected) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    final catalog = _watchAppsCache.snapshot;
    if (catalog == null || !catalog.canReinstallSystemApp(bundleId)) {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    final pairId = _observations.watchApps.pair ?? _bridge.sessionPairId;
    final epoch = _observations.watchApps.epoch ?? _bridge.sessionEpoch;
    if (pairId != catalog.pair || epoch != catalog.epoch) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _bridge.installSystemWatchApp(
      bundleId,
      pairId: catalog.pair,
      epoch: catalog.epoch,
    );
  }

  void _clearWatchStorageCache() => _watchStorageCache.clear();

  void _syncWatchStorageState() => _syncDomainCache<WatchStorageSnapshot>(
    cache: _watchStorageCache,
    featureEnabled: _features.appStorage,
    isObserved: () => _observations.watchStorage.observed,
    metaRevision: () => _observations.watchStorage.revision,
    metaEpoch: () => _observations.watchStorage.epoch,
    asOfflineReadOnly: (s) => s.asOfflineReadOnly(),
    isLive: (s) => s.live,
    startFetch: _startWatchStorageFetch,
  );

  WatchStorageMetadata get watchStorageMetadata => _observations.watchStorage;
  WatchStorageSnapshot? get watchStorageSnapshot => _watchStorageCache.snapshot;
  bool get watchStorageLoading => _watchStorageCache.loading;

  Future<WatchStorageSnapshot?> getWatchStorage({bool force = false}) =>
      _getDomainSnapshot<WatchStorageSnapshot>(
        cache: _watchStorageCache,
        force: force,
        isObserved: () => _observations.watchStorage.observed,
        metaRevision: () => _observations.watchStorage.revision,
        metaEpoch: () => _observations.watchStorage.epoch,
        startFetch: _startWatchStorageFetch,
      );

  Future<WatchStorageSnapshot?> _startWatchStorageFetch() =>
      _startDomainFetch<WatchStorageSnapshot>(
        cache: _watchStorageCache,
        fetch: (generation) => _fetchDomainSnapshot<WatchStorageSnapshot>(
          cache: _watchStorageCache,
          generation: generation,
          guardPairChange: true,
          isObserved: () => _observations.watchStorage.observed,
          metaRevision: () => _observations.watchStorage.revision,
          metaEpoch: () => _observations.watchStorage.epoch,
          fetchFromBridge: _bridge.getWatchStorage,
          getPair: (s) => s.pair,
          getEpoch: (s) => s.epoch,
          getRevision: (s) => s.revision,
          isLive: (s) => s.live,
          asOfflineReadOnly: (s) => s.asOfflineReadOnly(),
          startFetch: _startWatchStorageFetch,
        ),
      );

  Future<({String status, String? requestId})> refreshWatchStorage() {
    if (_disposed || !_observations.device.isConnected) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    final pairId =
        _observations.watchStorage.pair ??
        _bridge.sessionPairId ??
        (_observations.device.id.isNotEmpty ? _observations.device.id : null);
    final epoch =
        _observations.watchStorage.epoch ??
        _bridge.sessionEpoch ??
        (_watchStorageCache.snapshot?.live == true
            ? _watchStorageCache.snapshot?.epoch
            : null);
    return _bridge.refreshWatchStorage(pairId: pairId, epoch: epoch);
  }

  Future<({String status, String? requestId})> purgeWatchStorageCache(
    String bundleId,
  ) {
    if (_disposed || !_observations.device.isConnected) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    final snapshot = _watchStorageCache.snapshot;
    if (snapshot == null || !snapshot.canPurgeBundle(bundleId)) {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    final pairId = _observations.watchStorage.pair ?? _bridge.sessionPairId;
    final epoch = _observations.watchStorage.epoch ?? _bridge.sessionEpoch;
    if (pairId != snapshot.pair || epoch != snapshot.epoch) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _bridge.purgeWatchStorageCache(
      bundleId,
      pairId: snapshot.pair,
      epoch: snapshot.epoch,
    );
  }

  void _clearWatchAppPrefsCache() => _watchAppPrefsCache.clear();

  void _syncWatchAppPrefsState() =>
      _syncDomainCache<WatchAppPreferencesSnapshot>(
        cache: _watchAppPrefsCache,
        featureEnabled: _features.appLayout,
        isObserved: () => _observations.watchAppPrefs.observed,
        metaRevision: () => _observations.watchAppPrefs.revision,
        metaEpoch: () => _observations.watchAppPrefs.epoch,
        asOfflineReadOnly: (s) => s.asOfflineReadOnly(),
        isLive: (s) => s.live,
        startFetch: _startWatchAppPrefsFetch,
      );

  WatchAppPreferencesMetadata get watchAppPrefsMetadata =>
      _observations.watchAppPrefs;
  WatchAppPreferencesSnapshot? get watchAppPrefsSnapshot =>
      _watchAppPrefsCache.snapshot;
  bool get watchAppPrefsLoading => _watchAppPrefsCache.loading;

  /// Active connected `(pair, epoch)` session key for Watch app preferences,
  /// matching the session identity checked by [updateWatchAppPreferences].
  ({String pair, String epoch})? get activeWatchAppPrefsSession {
    if (!_observations.device.isConnected) return null;
    final snap = _watchAppPrefsCache.snapshot;
    final pair =
        _observations.watchAppPrefs.pair ??
        _bridge.sessionPairId ??
        (_observations.device.id.isNotEmpty ? _observations.device.id : null) ??
        (snap != null && snap.live ? snap.pair : null);
    final epoch =
        _observations.watchAppPrefs.epoch ??
        _bridge.sessionEpoch ??
        (snap != null && snap.live ? snap.epoch : null);
    if (pair == null || epoch == null) return null;
    return (pair: pair, epoch: epoch);
  }

  Future<WatchAppPreferencesSnapshot?> getWatchAppPreferences({
    bool force = false,
  }) => _getDomainSnapshot<WatchAppPreferencesSnapshot>(
    cache: _watchAppPrefsCache,
    force: force,
    isObserved: () => _observations.watchAppPrefs.observed,
    metaRevision: () => _observations.watchAppPrefs.revision,
    metaEpoch: () => _observations.watchAppPrefs.epoch,
    startFetch: _startWatchAppPrefsFetch,
  );

  Future<WatchAppPreferencesSnapshot?> _startWatchAppPrefsFetch() =>
      _startDomainFetch<WatchAppPreferencesSnapshot>(
        cache: _watchAppPrefsCache,
        fetch: (generation) =>
            _fetchDomainSnapshot<WatchAppPreferencesSnapshot>(
              cache: _watchAppPrefsCache,
              generation: generation,
              guardPairChange: true,
              isObserved: () => _observations.watchAppPrefs.observed,
              metaRevision: () => _observations.watchAppPrefs.revision,
              metaEpoch: () => _observations.watchAppPrefs.epoch,
              fetchFromBridge: _bridge.getWatchAppPreferences,
              getPair: (s) => s.pair,
              getEpoch: (s) => s.epoch,
              getRevision: (s) => s.revision,
              isLive: (s) => s.live,
              asOfflineReadOnly: (s) => s.asOfflineReadOnly(),
              startFetch: _startWatchAppPrefsFetch,
            ),
      );

  Future<({String status, String? requestId})> updateWatchAppPreferences(
    String payloadJson,
  ) {
    if (_disposed || !_observations.device.isConnected) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    if (payloadJson.isEmpty ||
        utf8.encode(payloadJson).length >
            WatchAppPreferencesSnapshot.maxCommandJsonBytes) {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    String? kind;
    try {
      final decoded = jsonDecode(payloadJson);
      if (decoded is! Map || decoded['kind'] is! String) {
        return Future.value((status: 'REJECTED', requestId: null));
      }
      kind = decoded['kind'] as String;
    } on FormatException {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    final snapshot = _watchAppPrefsCache.snapshot;
    if (kind == 'appStore' &&
        (snapshot == null ||
            !snapshot.live ||
            !snapshot.canEdit ||
            !snapshot.appStore.activeDsidPresent)) {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    if (kind == 'iconPositions' &&
        (snapshot == null ||
            !snapshot.live ||
            !snapshot.canEdit ||
            snapshot.iconPositions.nodes.isEmpty)) {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    final pairId =
        _observations.watchAppPrefs.pair ??
        _bridge.sessionPairId ??
        (_observations.device.id.isNotEmpty ? _observations.device.id : null);
    final epoch =
        _observations.watchAppPrefs.epoch ??
        _bridge.sessionEpoch ??
        (snapshot?.live == true ? snapshot?.epoch : null);
    if (pairId == null || epoch == null) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    if (snapshot != null &&
        snapshot.live &&
        (pairId != snapshot.pair || epoch != snapshot.epoch)) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _bridge.updateWatchAppPreferences(
      payloadJson,
      pairId: pairId,
      epoch: epoch,
    );
  }
}
