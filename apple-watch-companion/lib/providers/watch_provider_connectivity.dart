part of 'watch_provider.dart';

mixin _WatchProviderConnectivityMixin on _WatchProviderBase {
  bool _watchConnectivityNeedsRefresh(WatchConnectivityMetadata meta) {
    if (meta.bindingCount != _loadedWatchConnectivityBindingCount ||
        meta.pendingApprovalCount != _loadedWatchConnectivityPendingCount) {
      return true;
    }
    if (_observations.device.isConnected) {
      if (!_watchConnectivityCache.loadedLive) return true;
      if (meta.observed &&
          (meta.revision != _watchConnectivityCache.loadedRevision ||
              (meta.epoch != null &&
                  meta.epoch != _watchConnectivityCache.loadedEpoch))) {
        return true;
      }
    }
    return false;
  }

  void _clearWatchConnectivityCache() {
    _watchConnectivityCache.clear();
    _loadedWatchConnectivityBindingCount = -1;
    _loadedWatchConnectivityPendingCount = -1;
  }

  void _syncWatchConnectivityState() {
    if (!_features.watchConnectivity ||
        (!_hasPair && !_observations.device.isConnected)) {
      _watchConnectivityCache.lastConnected = false;
      if (_watchConnectivityCache.hasAnyState) {
        _clearWatchConnectivityCache();
      }
      return;
    }
    final currentPair = _observations.device.id;
    if (currentPair.isNotEmpty &&
        _watchConnectivityCache.loadedPair != null &&
        currentPair != _watchConnectivityCache.loadedPair) {
      _clearWatchConnectivityCache();
      _watchConnectivityCache.lastConnected = _observations.device.isConnected;
      return;
    }
    final connected = _observations.device.isConnected;
    final reconnected = !_watchConnectivityCache.lastConnected && connected;
    _watchConnectivityCache.lastConnected = connected;
    final meta = _observations.watchConnectivity;
    if (!connected) {
      if (_watchConnectivityCache.hasFailure &&
          _watchConnectivityCache.failedLive == true) {
        _watchConnectivityCache.clearFailure();
      }
      final snap = _watchConnectivityCache.snapshot;
      if (snap != null && snap.live) {
        _watchConnectivityCache.snapshot = snap.asOfflineReadOnly();
        _watchConnectivityCache.loadedLive = false;
      }
      if ((_watchConnectivityCache.snapshot != null ||
              _watchConnectivityCache.requested) &&
          _watchConnectivityCache.inFlightFetch == null &&
          (meta.bindingCount != _loadedWatchConnectivityBindingCount ||
              meta.pendingApprovalCount !=
                  _loadedWatchConnectivityPendingCount) &&
          !_watchConnectivityCache.matchesFailed(null, null, false)) {
        unawaited(_startWatchConnectivityFetch());
      }
      return;
    }
    if (reconnected) {
      _watchConnectivityCache.clearFailure();
    } else if (_watchConnectivityCache.hasFailure &&
        !_watchConnectivityCache.matchesFailed(
          meta.observed ? meta.revision : null,
          meta.observed ? meta.epoch : null,
          true,
        )) {
      _watchConnectivityCache.clearFailure();
    }
    if ((_watchConnectivityCache.snapshot != null ||
            _watchConnectivityCache.requested) &&
        _watchConnectivityCache.inFlightFetch == null &&
        _watchConnectivityNeedsRefresh(meta) &&
        !_watchConnectivityCache.matchesFailed(
          meta.observed ? meta.revision : null,
          meta.observed ? meta.epoch : null,
          true,
        )) {
      unawaited(_startWatchConnectivityFetch());
    }
  }

  WatchConnectivityMetadata get watchConnectivityMetadata =>
      _observations.watchConnectivity;
  WatchConnectivityState? get watchConnectivityState =>
      _watchConnectivityCache.snapshot;
  bool get watchConnectivityLoading => _watchConnectivityCache.loading;
  CompanionPlatform get companionPlatform => _bridge.platform;

  String? _activeWatchConnectivityPairId() {
    final pair =
        _observations.watchConnectivity.pair ??
        _bridge.sessionPairId ??
        (_observations.device.id.isNotEmpty ? _observations.device.id : null) ??
        _watchConnectivityCache.snapshot?.pair;
    return pair != null && WatchConnectivityState.isValidUuid(pair)
        ? pair
        : null;
  }

  Future<WatchConnectivityState?> getWatchConnectivityState({
    bool force = false,
  }) {
    if (_disposed) return Future.value(null);
    _watchConnectivityCache.requested = true;
    if (force) {
      _watchConnectivityCache.clearFailure();
    }
    final meta = _observations.watchConnectivity;
    if (!force &&
        _watchConnectivityCache.snapshot != null &&
        _observations.device.isConnected == _watchConnectivityCache.loadedLive &&
        !_watchConnectivityNeedsRefresh(meta)) {
      return Future.value(_watchConnectivityCache.snapshot);
    }
    final existing = _watchConnectivityCache.inFlightFetch;
    if (existing != null && !force) return existing;
    return _startWatchConnectivityFetch();
  }

  Future<WatchConnectivityState?> _startWatchConnectivityFetch() =>
      _startDomainFetch<WatchConnectivityState>(
        cache: _watchConnectivityCache,
        fetch: _fetchWatchConnectivityState,
      );

  Future<WatchConnectivityState?> _fetchWatchConnectivityState(
    int generation,
  ) async {
    final targetLive = _observations.device.isConnected;
    final targetMeta = _observations.watchConnectivity;
    final targetRevision = targetMeta.observed ? targetMeta.revision : null;
    final targetEpoch = targetMeta.observed ? targetMeta.epoch : null;

    final wasLoading = _watchConnectivityCache.loading;
    _watchConnectivityCache.loading = true;
    if (!wasLoading && !_disposed) notifyListeners();
    var succeeded = false;
    try {
      if (_disposed || generation != _watchConnectivityCache.generation) {
        return null;
      }
      final state = await _bridge.getWatchConnectivityState();
      if (_disposed || generation != _watchConnectivityCache.generation) {
        return null;
      }
      final currentPair = _observations.device.id;
      if (currentPair.isNotEmpty &&
          state != null &&
          state.pair != currentPair) {
        return null;
      }
      if (state != null) {
        final effective = _observations.device.isConnected
            ? state
            : state.asOfflineReadOnly();
        _watchConnectivityCache.snapshot = effective;
        _watchConnectivityCache.loadedRevision = effective.revision;
        _loadedWatchConnectivityBindingCount = effective.bindings.length;
        _loadedWatchConnectivityPendingCount = effective.pendingCallers.length;
        _watchConnectivityCache.loadedPair = effective.pair;
        _watchConnectivityCache.loadedEpoch = effective.epoch;
        _watchConnectivityCache.loadedLive = effective.live;
        _watchConnectivityCache.clearFailure();
        succeeded = true;
        return effective;
      }
      _watchConnectivityCache.recordFailure(
        targetRevision,
        targetEpoch,
        targetLive,
      );
      return _watchConnectivityCache.snapshot;
    } finally {
      if (generation == _watchConnectivityCache.generation) {
        if (!succeeded && !_disposed) {
          _watchConnectivityCache.recordFailure(
            targetRevision,
            targetEpoch,
            targetLive,
          );
        }
        _watchConnectivityCache.inFlightFetch = null;
        _watchConnectivityCache.loading = false;
        if (!_disposed) {
          notifyListeners();
        }
      }
    }
  }

  /// Approves a plugin binding. Any Desktop one-time `clientToken` is returned
  /// strictly to the caller and is NEVER persisted inside [WatchProvider].
  Future<({
    String status,
    String? bindingId,
    String? watchAppBundleId,
    String? clientToken,
    String? endpoint,
    String? errorCode,
  })> approveWatchConnectivityPlugin({
    required String watchAppBundleId,
    String? androidPackage,
    String? certSha256,
    String? displayName,
    String? pluginName,
  }) async {
    if (_disposed || !_features.watchConnectivity) {
      return (
        status: 'UNAVAILABLE',
        bindingId: null,
        watchAppBundleId: null,
        clientToken: null,
        endpoint: null,
        errorCode: null,
      );
    }
    final pairId = _activeWatchConnectivityPairId();
    if (pairId == null) {
      return (
        status: 'UNAVAILABLE',
        bindingId: null,
        watchAppBundleId: null,
        clientToken: null,
        endpoint: null,
        errorCode: null,
      );
    }
    final res = await _bridge.approveWatchConnectivityPlugin(
      pairId: pairId,
      watchAppBundleId: watchAppBundleId,
      androidPackage: androidPackage,
      certSha256: certSha256,
      displayName: displayName,
      pluginName: pluginName,
    );
    if (!_disposed && res.status == 'APPROVED') {
      unawaited(getWatchConnectivityState(force: true));
    }
    return res;
  }

  Future<({String status, String? bindingId, String? errorCode})>
  revokeWatchConnectivityPlugin(String bindingId) async {
    if (_disposed || !_features.watchConnectivity) {
      return (status: 'UNAVAILABLE', bindingId: null, errorCode: null);
    }
    final pairId = _activeWatchConnectivityPairId();
    if (pairId == null) {
      return (status: 'UNAVAILABLE', bindingId: null, errorCode: null);
    }
    final res = await _bridge.revokeWatchConnectivityPlugin(
      pairId: pairId,
      bindingId: bindingId,
    );
    if (!_disposed && res.status == 'REVOKED') {
      unawaited(getWatchConnectivityState(force: true));
    }
    return res;
  }

  /// Desktop-only: rotates a plugin token. One-time `clientToken` is NEVER stored in provider state.
  Future<({
    String status,
    String? bindingId,
    String? clientToken,
    String? errorCode,
  })> rotateWatchConnectivityToken(String bindingId) async {
    if (_disposed || !_features.watchConnectivity) {
      return (
        status: 'UNAVAILABLE',
        bindingId: null,
        clientToken: null,
        errorCode: null,
      );
    }
    final pairId = _activeWatchConnectivityPairId();
    if (pairId == null) {
      return (
        status: 'UNAVAILABLE',
        bindingId: null,
        clientToken: null,
        errorCode: null,
      );
    }
    final res = await _bridge.rotateWatchConnectivityToken(
      pairId: pairId,
      bindingId: bindingId,
    );
    if (!_disposed && res.status == 'ROTATED') {
      unawaited(getWatchConnectivityState(force: true));
    }
    return res;
  }
}
