part of 'watch_provider.dart';

mixin _WatchProviderProfilesMixin on _WatchProviderBase {
  void _clearWatchProfilesCache() => _watchProfilesCache.clear();

  void _syncWatchProfilesState() => _syncDomainCache<WatchProfilesSnapshot>(
    cache: _watchProfilesCache,
    featureEnabled: _features.appInstaller,
    isObserved: () => _observations.watchProfiles.observed,
    metaRevision: () => _observations.watchProfiles.revision,
    metaEpoch: () => _observations.watchProfiles.epoch,
    asOfflineReadOnly: (s) => s.asOfflineReadOnly(),
    isLive: (s) => s.live,
    startFetch: _startWatchProfilesFetch,
  );

  WatchProfilesMetadata get watchProfilesMetadata =>
      _observations.watchProfiles;
  WatchProfilesSnapshot? get watchProfilesSnapshot =>
      _watchProfilesCache.snapshot;
  bool get watchProfilesLoading => _watchProfilesCache.loading;

  Future<WatchProfilesSnapshot?> getWatchProfiles({bool force = false}) =>
      _getDomainSnapshot<WatchProfilesSnapshot>(
        cache: _watchProfilesCache,
        force: force,
        isObserved: () => _observations.watchProfiles.observed,
        metaRevision: () => _observations.watchProfiles.revision,
        metaEpoch: () => _observations.watchProfiles.epoch,
        startFetch: _startWatchProfilesFetch,
      );

  Future<WatchProfilesSnapshot?> _startWatchProfilesFetch() =>
      _startDomainFetch<WatchProfilesSnapshot>(
        cache: _watchProfilesCache,
        fetch: (generation) => _fetchDomainSnapshot<WatchProfilesSnapshot>(
          cache: _watchProfilesCache,
          generation: generation,
          guardPairChange: true,
          isObserved: () => _observations.watchProfiles.observed,
          metaRevision: () => _observations.watchProfiles.revision,
          metaEpoch: () => _observations.watchProfiles.epoch,
          fetchFromBridge: _bridge.getWatchProfiles,
          getPair: (s) => s.pair,
          getEpoch: (s) => s.epoch,
          getRevision: (s) => s.revision,
          isLive: (s) => s.live,
          asOfflineReadOnly: (s) => s.asOfflineReadOnly(),
          startFetch: _startWatchProfilesFetch,
        ),
      );

  Future<({String status, String? requestId})> refreshWatchProfiles() {
    if (_disposed ||
        !_features.appInstaller ||
        !_observations.device.isConnected) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    final session = _activeAppInstallerSession();
    if (session == null) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _bridge.refreshWatchProfiles(
      pairId: session.pair,
      epoch: session.epoch,
    );
  }

  Future<({String status, String? requestId})> installWatchProfile(
    Uint8List profileBytes,
    String sha256,
  ) {
    if (_disposed ||
        !_features.appInstaller ||
        !_observations.device.isConnected) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    final session = _activeAppInstallerSession();
    if (session == null) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _bridge.installWatchProfile(
      profileBytes: profileBytes,
      sha256: sha256,
      pairId: session.pair,
      epoch: session.epoch,
    );
  }

  Future<({String status, String? requestId})> removeWatchProfile(
    String profileUuid,
  ) {
    if (_disposed ||
        !_features.appInstaller ||
        !_observations.device.isConnected) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    if (!WatchProfilesSnapshot.isValidProfileUuid(profileUuid)) {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    final session = _activeAppInstallerSession();
    if (session == null) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _bridge.removeWatchProfile(
      profileUuid,
      pairId: session.pair,
      epoch: session.epoch,
    );
  }
}
