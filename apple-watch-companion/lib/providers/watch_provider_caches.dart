part of 'watch_provider.dart';

final class _WatchDomainCache<T> {
  T? snapshot;
  bool loading = false;
  bool requested = false;
  bool lastConnected = false;
  int generation = 0;
  int loadedRevision = -1;
  String? loadedPair;
  String? loadedEpoch;
  bool loadedLive = false;
  int? failedRevision;
  String? failedEpoch;
  bool? failedLive;
  Future<T?>? inFlightFetch;

  bool get hasFailure => failedLive != null;

  bool get hasAnyState =>
      snapshot != null ||
      loading ||
      requested ||
      hasFailure ||
      loadedPair != null;

  bool matchesFailed(int? revision, String? epoch, bool live) =>
      hasFailure &&
      failedRevision == revision &&
      failedEpoch == epoch &&
      failedLive == live;

  void recordFailure(int? revision, String? epoch, bool live) {
    failedRevision = revision;
    failedEpoch = epoch;
    failedLive = live;
  }

  void clearFailure() {
    failedRevision = null;
    failedEpoch = null;
    failedLive = null;
  }

  bool needsRefresh({required int? revision, required String? epoch}) =>
      revision != loadedRevision ||
      (epoch != null && epoch != loadedEpoch) ||
      !loadedLive;

  void clear() {
    generation++;
    snapshot = null;
    loading = false;
    requested = false;
    lastConnected = false;
    loadedRevision = -1;
    loadedPair = null;
    loadedEpoch = null;
    loadedLive = false;
    clearFailure();
    inFlightFetch = null;
  }
}

/// Offline-capable domain cache (used by Companion Apple Account vault status
/// and Watch + host readiness probes) that survives Watch disconnects cleanly.
final class _OfflineDomainCache<TSnapshot, TKey> {
  final bool Function(TSnapshot current)? _isLive;
  final TSnapshot Function(TSnapshot current)? _withoutWatchState;

  _OfflineDomainCache({
    bool Function(TSnapshot current)? isLive,
    TSnapshot Function(TSnapshot current)? withoutWatchState,
  }) : _isLive = isLive,
       _withoutWatchState = withoutWatchState;

  TSnapshot? snapshot;
  bool loading = false;
  bool requested = false;
  int generation = 0;
  int loadedObservedAt = -1;
  int? loadedSeq;
  TKey? failedKey;
  bool? failedLive;
  Future<TSnapshot?>? inFlightFetch;

  bool get hasFailure => failedKey != null || failedLive != null;

  bool get hasAnyState =>
      snapshot != null || loading || requested || hasFailure;

  bool matchesFailed(TKey? key, {bool? live}) =>
      hasFailure && failedKey == key && failedLive == live;

  void recordFailure(TKey? key, {bool? live}) {
    failedKey = key;
    failedLive = live;
  }

  void clearFailure() {
    failedKey = null;
    failedLive = null;
  }

  void downgradeToOffline() {
    final current = snapshot;
    if (current != null &&
        _withoutWatchState != null &&
        (_isLive?.call(current) ?? true)) {
      snapshot = _withoutWatchState(current);
    }
    if (failedLive == true) {
      clearFailure();
    }
  }

  void clear() {
    generation++;
    snapshot = null;
    loading = false;
    requested = false;
    loadedObservedAt = -1;
    loadedSeq = null;
    clearFailure();
    inFlightFetch = null;
  }
}

/// Tracks generation, cancellation, active upload ID, and bound `(pair, epoch)`
/// session for a single in-flight chunked upload pipeline (`.ipa` or `.pkpass`).
final class _SessionUploadGuard {
  int _generation = 0;
  bool _cancelled = false;
  String? _activeUploadId;
  String? _pair;
  String? _epoch;

  int get generation => _generation;
  bool get cancelled => _cancelled;
  bool get hasSession => _pair != null;

  bool hasPairMismatch(String currentPair) =>
      _pair != null && currentPair != _pair;

  bool hasEpochMismatch(String? activeEpoch) =>
      activeEpoch != null && _epoch != null && activeEpoch != _epoch;

  int begin(({String pair, String epoch}) session) {
    _cancelled = false;
    _pair = session.pair;
    _epoch = session.epoch;
    return ++_generation;
  }

  void setActiveUploadId(String uploadId) {
    _activeUploadId = uploadId;
  }

  void clearActiveUploadIdIf(String? uploadId) {
    if (_activeUploadId == uploadId) {
      _activeUploadId = null;
    }
  }

  void clearSessionRefs() {
    _pair = null;
    _epoch = null;
  }

  bool isActive({
    required bool disposed,
    required int uploadGen,
    required ({String pair, String epoch})? activeSession,
    required String pairId,
    required String epoch,
  }) {
    if (disposed || _cancelled || uploadGen != _generation) {
      return false;
    }
    return activeSession != null &&
        activeSession.pair == pairId &&
        activeSession.epoch == epoch;
  }

  /// Marks the active upload aborted and returns any upload ID to cancel.
  String? abort({required bool resetSessionRefs}) {
    _generation++;
    _cancelled = true;
    final staleUploadId = _activeUploadId;
    _activeUploadId = null;
    if (resetSessionRefs) {
      clearSessionRefs();
    }
    return staleUploadId;
  }
}

abstract class _WatchProviderBase extends ChangeNotifier {
  WatchBridgeService get _bridge;
  WatchObservationController get _observations;
  bool get _disposed;
  bool get _hasPair => _observations.hasPair;
  WatchFeatures get _features => _observations.features;

  final _WatchDomainCache<WatchAppCatalog> _watchAppsCache =
      _WatchDomainCache<WatchAppCatalog>();
  final _WatchDomainCache<WatchStorageSnapshot> _watchStorageCache =
      _WatchDomainCache<WatchStorageSnapshot>();
  final _WatchDomainCache<WatchAppPreferencesSnapshot> _watchAppPrefsCache =
      _WatchDomainCache<WatchAppPreferencesSnapshot>();
  final _WatchDomainCache<WatchAppInstallState> _watchAppInstallCache =
      _WatchDomainCache<WatchAppInstallState>();
  final _WatchDomainCache<WatchProfilesSnapshot> _watchProfilesCache =
      _WatchDomainCache<WatchProfilesSnapshot>();
  final _WatchDomainCache<WatchConnectivityState> _watchConnectivityCache =
      _WatchDomainCache<WatchConnectivityState>();
  final _OfflineDomainCache<AppleAccountCompanionStatus, (int?, int?, int?)>
  _appleAccountCache =
      _OfflineDomainCache<AppleAccountCompanionStatus, (int?, int?, int?)>();
  final _WatchDomainCache<WatchAccountsInfoSnapshot> _watchAccountsCache =
      _WatchDomainCache<WatchAccountsInfoSnapshot>();
  final _WatchDomainCache<WatchAccountSyncState> _watchAccountSyncCache =
      _WatchDomainCache<WatchAccountSyncState>();
  final _WatchDomainCache<WatchWalletSnapshot> _watchWalletCache =
      _WatchDomainCache<WatchWalletSnapshot>();
  final _OfflineDomainCache<WatchReadinessSnapshot, (int?, int?, int?, int)>
  _watchReadinessCache =
      _OfflineDomainCache<WatchReadinessSnapshot, (int?, int?, int?, int)>(
        isLive: (s) => s.live,
        withoutWatchState: (s) => s.withoutWatchState(),
      );

  WatchWalletLocalUploadState _watchWalletLocalUpload =
      const WatchWalletLocalUploadState();
  final _SessionUploadGuard _walletUploadGuard = _SessionUploadGuard();

  WatchAppLocalUploadState _watchAppLocalUpload =
      const WatchAppLocalUploadState();
  final _SessionUploadGuard _appUploadGuard = _SessionUploadGuard();
  int? _watchAppInstallBaselineRevision;
  String? _watchAppInstallBaselineInstallId;
  String? _watchAppInstallBaselineEpoch;

  int _loadedWatchConnectivityBindingCount = -1;
  int _loadedWatchConnectivityPendingCount = -1;

  ({String pair, String epoch})? _activeAppInstallerSession() {
    if (!_observations.device.isConnected) return null;
    final pair =
        _observations.watchAppInstall.pair ??
        _observations.watchProfiles.pair ??
        _bridge.sessionPairId ??
        (_observations.device.id.isNotEmpty ? _observations.device.id : null);
    final epoch =
        _observations.watchAppInstall.epoch ??
        _observations.watchProfiles.epoch ??
        _bridge.sessionEpoch;
    if (pair == null || pair.isEmpty || epoch == null || epoch.isEmpty) {
      return null;
    }
    return (pair: pair, epoch: epoch);
  }

  void _syncDomainCache<T>({
    required _WatchDomainCache<T> cache,
    required bool featureEnabled,
    required bool Function() isObserved,
    required int? Function() metaRevision,
    required String? Function() metaEpoch,
    required T Function(T current) asOfflineReadOnly,
    required bool Function(T current) isLive,
    required Future<T?> Function() startFetch,
    void Function()? onClear,
    bool Function()? hasExtraStateToClear,
    bool Function(String currentPair)? hasExtraPairMismatch,
    void Function()? onDisconnected,
    void Function()? onConnectedPreCheck,
    bool Function()? extraAutoFetchTrigger,
  }) {
    if (!featureEnabled || (!_hasPair && !_observations.device.isConnected)) {
      cache.lastConnected = false;
      if (cache.hasAnyState || (hasExtraStateToClear?.call() ?? false)) {
        if (onClear != null) {
          onClear();
        } else {
          cache.clear();
        }
      }
      return;
    }
    final currentPair = _observations.device.id;
    if (currentPair.isNotEmpty &&
        ((cache.loadedPair != null && currentPair != cache.loadedPair) ||
            (hasExtraPairMismatch?.call(currentPair) ?? false))) {
      if (onClear != null) {
        onClear();
      } else {
        cache.clear();
      }
      cache.lastConnected = _observations.device.isConnected;
      return;
    }
    final connected = _observations.device.isConnected;
    final reconnected = !cache.lastConnected && connected;
    cache.lastConnected = connected;
    if (!connected) {
      onDisconnected?.call();
      if (cache.hasFailure && cache.failedLive == true) {
        cache.clearFailure();
      }
      final snap = cache.snapshot;
      if (snap != null && isLive(snap)) {
        cache.snapshot = asOfflineReadOnly(snap);
        cache.loadedLive = false;
      }
      return;
    }
    onConnectedPreCheck?.call();
    final observed = isObserved();
    final rev = observed ? metaRevision() : null;
    final epoch = observed ? metaEpoch() : null;
    if (reconnected) {
      cache.clearFailure();
    } else if (cache.hasFailure && !cache.matchesFailed(rev, epoch, true)) {
      cache.clearFailure();
    }
    if ((cache.snapshot != null ||
            cache.requested ||
            (extraAutoFetchTrigger?.call() ?? false)) &&
        observed &&
        cache.inFlightFetch == null &&
        cache.needsRefresh(revision: metaRevision(), epoch: metaEpoch()) &&
        !cache.matchesFailed(metaRevision(), metaEpoch(), true)) {
      unawaited(startFetch());
    }
  }

  Future<T?> _getDomainSnapshot<T>({
    required _WatchDomainCache<T> cache,
    required bool force,
    required bool Function() isObserved,
    required int? Function() metaRevision,
    required String? Function() metaEpoch,
    required Future<T?> Function() startFetch,
  }) {
    if (_disposed) return Future.value(null);
    cache.requested = true;
    if (force) {
      cache.clearFailure();
    }
    if (!force &&
        cache.snapshot != null &&
        _observations.device.isConnected == cache.loadedLive &&
        (!_observations.device.isConnected ||
            (isObserved() &&
                !cache.needsRefresh(
                  revision: metaRevision(),
                  epoch: metaEpoch(),
                )))) {
      return Future.value(cache.snapshot);
    }
    final existing = cache.inFlightFetch;
    if (existing != null && !force) return existing;
    return startFetch();
  }

  Future<T?> _startDomainFetch<T>({
    required _WatchDomainCache<T> cache,
    required Future<T?> Function(int generation) fetch,
  }) {
    final generation = ++cache.generation;
    final request = fetch(generation);
    if (generation == cache.generation && cache.loading) {
      cache.inFlightFetch = request;
    }
    return request;
  }

  Future<T?> _fetchDomainSnapshot<T>({
    required _WatchDomainCache<T> cache,
    required int generation,
    required bool guardPairChange,
    required bool Function() isObserved,
    required int? Function() metaRevision,
    required String? Function() metaEpoch,
    required Future<T?> Function() fetchFromBridge,
    required String Function(T value) getPair,
    required String Function(T value) getEpoch,
    required int Function(T value) getRevision,
    required bool Function(T value) isLive,
    required T Function(T value) asOfflineReadOnly,
    required Future<T?> Function() startFetch,
    bool Function(T effective)? handleSuperseded,
    void Function(T? previous, T effective)? onAccepted,
  }) async {
    final targetPair = _observations.device.id;
    final targetLive = _observations.device.isConnected;
    final targetObserved = isObserved();
    final targetRevision = targetObserved ? metaRevision() : null;
    final targetEpoch = targetObserved ? metaEpoch() : null;

    final wasLoading = cache.loading;
    cache.loading = true;
    if (!wasLoading && !_disposed) notifyListeners();
    var succeeded = false;
    try {
      if (_disposed || generation != cache.generation) return null;
      final fetched = await fetchFromBridge();
      if (_disposed || generation != cache.generation) return null;
      if (guardPairChange) {
        final currentPair = _observations.device.id;
        if (currentPair.isNotEmpty &&
            fetched != null &&
            getPair(fetched) != currentPair) {
          return null;
        }
      }
      if (fetched != null) {
        final effective = _observations.device.isConnected
            ? fetched
            : asOfflineReadOnly(fetched);
        if (handleSuperseded != null && handleSuperseded(effective)) {
          cache.loadedRevision = getRevision(effective);
          cache.loadedPair = getPair(effective);
          cache.loadedEpoch = getEpoch(effective);
          cache.loadedLive = isLive(effective);
          cache.clearFailure();
          succeeded = true;
          return cache.snapshot;
        }
        final previous = cache.snapshot;
        cache.snapshot = effective;
        cache.loadedRevision = getRevision(effective);
        cache.loadedPair = getPair(effective);
        cache.loadedEpoch = getEpoch(effective);
        cache.loadedLive = isLive(effective);
        onAccepted?.call(previous, effective);
        final currentLive = _observations.device.isConnected;
        final currentObserved = isObserved();
        final currentMetaRev = metaRevision();
        final currentMetaEpoch = metaEpoch();
        final effectiveRev = getRevision(effective);
        final effectiveEpoch = getEpoch(effective);
        final matchesCurrent =
            currentObserved &&
            effectiveRev == currentMetaRev &&
            (currentMetaEpoch == null || effectiveEpoch == currentMetaEpoch);
        final matchesTarget =
            targetLive &&
            targetRevision != null &&
            effectiveRev == targetRevision &&
            (targetEpoch == null || effectiveEpoch == targetEpoch);
        final noExpectedMeta = !currentObserved && targetRevision == null;
        final isFresh =
            !currentLive ||
            (isLive(effective) &&
                (matchesCurrent || matchesTarget || noExpectedMeta));
        if (isFresh) {
          cache.clearFailure();
          succeeded = true;
        } else {
          cache.recordFailure(targetRevision, targetEpoch, targetLive);
        }
        return effective;
      }
      cache.recordFailure(targetRevision, targetEpoch, targetLive);
      return cache.snapshot;
    } finally {
      if (generation == cache.generation) {
        final currentPair = _observations.device.id;
        final pairChanged =
            guardPairChange &&
            currentPair.isNotEmpty &&
            currentPair != targetPair;
        if (!succeeded && !pairChanged && !_disposed) {
          cache.recordFailure(targetRevision, targetEpoch, targetLive);
        }
        cache.inFlightFetch = null;
        cache.loading = false;
        if (!_disposed) {
          notifyListeners();
          final observed = isObserved();
          final rev = metaRevision();
          final epoch = metaEpoch();
          final metaAdvanced =
              observed &&
              (pairChanged ||
                  rev != targetRevision ||
                  epoch != targetEpoch ||
                  !targetLive);
          if (_observations.device.isConnected &&
              metaAdvanced &&
              cache.needsRefresh(revision: rev, epoch: epoch) &&
              !cache.matchesFailed(rev, epoch, true)) {
            unawaited(startFetch());
          }
        }
      }
    }
  }

  void _syncOfflineCache<TSnapshot, TKey>({
    required _OfflineDomainCache<TSnapshot, TKey> cache,
    required bool featureEnabled,
    required bool observed,
    required TKey? failureKey,
    bool? failureLive,
    required bool Function() needsRefresh,
    required Future<TSnapshot?> Function() startFetch,
    void Function()? beforeCheck,
  }) {
    if (!featureEnabled) {
      if (cache.hasAnyState) {
        cache.clear();
      }
      return;
    }
    beforeCheck?.call();
    if (cache.hasFailure &&
        !cache.matchesFailed(failureKey, live: failureLive)) {
      cache.clearFailure();
    }
    final shouldRefresh =
        (cache.snapshot != null || cache.requested || observed) &&
        cache.inFlightFetch == null &&
        needsRefresh() &&
        !cache.matchesFailed(failureKey, live: failureLive);
    if (shouldRefresh) {
      unawaited(startFetch());
    }
  }

  Future<TSnapshot?> _getOfflineSnapshot<TSnapshot, TKey>({
    required _OfflineDomainCache<TSnapshot, TKey> cache,
    required bool featureEnabled,
    required bool force,
    required bool Function() needsRefresh,
    required Future<TSnapshot?> Function() startFetch,
  }) {
    if (_disposed || !featureEnabled) return Future.value(null);
    cache.requested = true;
    if (force) {
      cache.clearFailure();
    }
    if (!force && cache.snapshot != null && !needsRefresh()) {
      return Future.value(cache.snapshot);
    }
    final existing = cache.inFlightFetch;
    if (existing != null && !force) return existing;
    return startFetch();
  }

  Future<TSnapshot?> _startOfflineFetch<TSnapshot, TKey>({
    required _OfflineDomainCache<TSnapshot, TKey> cache,
    required Future<TSnapshot?> Function(int generation) fetch,
  }) {
    final generation = ++cache.generation;
    final request = fetch(generation);
    if (generation == cache.generation && cache.loading) {
      cache.inFlightFetch = request;
    }
    return request;
  }

  Future<TSnapshot?> _fetchOfflineSnapshot<TSnapshot, TKey>({
    required _OfflineDomainCache<TSnapshot, TKey> cache,
    required int generation,
    required bool Function() featureEnabled,
    required TKey? Function() currentFailureKey,
    bool? Function()? currentFailureLive,
    required int? Function() currentSeq,
    required int Function(TSnapshot value) getObservedAt,
    required Future<TSnapshot?> Function() fetchFromBridge,
    TSnapshot Function(TSnapshot fetched)? normalizeFetched,
    required bool Function() needsRefresh,
    required Future<TSnapshot?> Function() startFetch,
  }) async {
    final targetKey = currentFailureKey();
    final targetLive = currentFailureLive?.call();
    final targetSeq = currentSeq();
    final wasLoading = cache.loading;
    cache.loading = true;
    if (!wasLoading && !_disposed) notifyListeners();
    var succeeded = false;
    try {
      if (_disposed || generation != cache.generation) return null;
      final fetched = await fetchFromBridge();
      if (_disposed || generation != cache.generation) return null;
      if (fetched != null) {
        final effective = normalizeFetched != null
            ? normalizeFetched(fetched)
            : fetched;
        cache.snapshot = effective;
        cache.loadedObservedAt = getObservedAt(effective);
        cache.loadedSeq = currentSeq() ?? targetSeq;
        cache.clearFailure();
        succeeded = true;
        return effective;
      }
      cache.recordFailure(targetKey, live: targetLive);
      return cache.snapshot;
    } finally {
      if (generation == cache.generation) {
        if (!succeeded && !_disposed) {
          cache.recordFailure(targetKey, live: targetLive);
        }
        cache.inFlightFetch = null;
        cache.loading = false;
        if (!_disposed) {
          notifyListeners();
          final currentKey = currentFailureKey();
          final currentLive = currentFailureLive?.call();
          if (featureEnabled() &&
              needsRefresh() &&
              !cache.matchesFailed(currentKey, live: currentLive) &&
              (currentKey != targetKey || currentLive != targetLive)) {
            unawaited(startFetch());
          }
        }
      }
    }
  }

  /// Streams [file] in fixed [chunkSize]-byte slices, passing each copied
  /// slice to [onChunk] and unconditionally zeroing both each slice and the
  /// internal accumulation buffer in `finally`.
  Future<({int bytesSent, bool cancelled, F? failure})>
  _streamFileInFixedChunks<F>(
    File file, {
    required int chunkSize,
    required bool Function() isActive,
    required Future<F?> Function(int offset, Uint8List slice) onChunk,
  }) async {
    final chunkBuf = Uint8List(chunkSize);
    var byteOffset = 0;
    var filled = 0;
    try {
      Future<F?> flushSlice(Uint8List slice) async {
        try {
          final failure = await onChunk(byteOffset, slice);
          if (failure == null) {
            byteOffset += slice.length;
          }
          return failure;
        } finally {
          slice.fillRange(0, slice.length, 0);
        }
      }

      await for (final rawChunk in file.openRead()) {
        if (!isActive()) {
          return (bytesSent: byteOffset, cancelled: true, failure: null);
        }
        var pos = 0;
        while (pos < rawChunk.length) {
          final take = (rawChunk.length - pos).clamp(0, chunkSize - filled);
          chunkBuf.setRange(filled, filled + take, rawChunk, pos);
          filled += take;
          pos += take;
          if (filled == chunkSize) {
            final slice = Uint8List.fromList(chunkBuf);
            filled = 0;
            final failure = await flushSlice(slice);
            if (failure != null) {
              return (
                bytesSent: byteOffset,
                cancelled: false,
                failure: failure,
              );
            }
          }
        }
      }
      if (filled > 0) {
        final slice = Uint8List.fromList(
          Uint8List.sublistView(chunkBuf, 0, filled),
        );
        filled = 0;
        final failure = await flushSlice(slice);
        if (failure != null) {
          return (bytesSent: byteOffset, cancelled: false, failure: failure);
        }
      }
      return (bytesSent: byteOffset, cancelled: false, failure: null);
    } finally {
      chunkBuf.fillRange(0, chunkBuf.length, 0);
    }
  }
}
