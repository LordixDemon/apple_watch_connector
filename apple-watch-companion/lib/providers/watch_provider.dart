import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'package:crypto/crypto.dart';
import '../controllers/watch_observation_controller.dart';
import '../controllers/native_pigment_sync_controller.dart';
import '../controllers/native_monogram_sync_controller.dart';
import 'package:flutter/foundation.dart';
import '../models/watch_app_catalog.dart';
import '../models/watch_app_install.dart';
import '../models/watch_app_preferences.dart';
import '../models/watch_apple_account.dart';
import '../models/watch_connectivity.dart';
import '../models/watch_device.dart';
import '../models/watch_face.dart';
import '../models/watch_features.dart';
import '../models/watch_storage.dart';
import '../models/watch_wallet.dart';
import '../controllers/face_library_controller.dart';
import '../controllers/native_face_controller.dart';
import '../controllers/native_face_autosave_controller.dart';
import '../services/bridge_observation.dart';
import '../services/companion_platform.dart';
import '../services/settings_storage.dart';
import '../services/watch_bridge_service.dart';
import '../services/watch_face_api_service.dart';
import '../services/watch_face_files.dart';
import '../services/native_face_gallery.dart';
import '../services/native_pigment_favorites.dart';

import '../models/health_metrics.dart';
import '../models/health_dashboard.dart';
import '../models/sleep_summary.dart';
import '../models/phone_find_state.dart';
import '../models/notification_relay_state.dart';
import '../models/software_update_state.dart';
import '../models/native_watch_settings.dart';
import '../models/native_monogram_preferences.dart';
import '../models/native_monogram_mirror.dart';
import '../models/native_pigment_preferences.dart';
import '../models/native_face_collection.dart';

part 'watch_provider_account.dart';
part 'watch_provider_apps.dart';
part 'watch_provider_install.dart';
part 'watch_provider_connectivity.dart';
part 'watch_provider_wallet.dart';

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
  int _walletUploadGeneration = 0;
  bool _walletUploadCancelled = false;
  String? _activeWalletUploadId;
  String? _walletUploadPair;
  String? _walletUploadEpoch;

  WatchAppLocalUploadState _watchAppLocalUpload =
      const WatchAppLocalUploadState();
  int _localUploadGeneration = 0;
  bool _localUploadCancelled = false;
  String? _activeLocalUploadId;
  String? _localUploadPair;
  String? _localUploadEpoch;
  int? _watchAppInstallBaselineRevision;
  String? _watchAppInstallBaselineInstallId;
  String? _watchAppInstallBaselineEpoch;

  int _loadedWatchConnectivityBindingCount = -1;
  int _loadedWatchConnectivityPendingCount = -1;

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
              return (bytesSent: byteOffset, cancelled: false, failure: failure);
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

class WatchProvider extends _WatchProviderBase
    with
        _WatchProviderAccountMixin,
        _WatchProviderAppsMixin,
        _WatchProviderInstallMixin,
        _WatchProviderConnectivityMixin,
        _WatchProviderWalletMixin {
  final SettingsStorage _storage;
  @override
  final WatchBridgeService _bridge;
  late final FaceLibraryController _faces;
  late final NativeFaceController nativeFaces;
  late final NativeFaceAutosaveController nativeFaceAutosave;
  late final NativePigmentFavorites pigmentFavorites;
  late final NativePigmentSyncController _pigmentSync;
  late final StreamSubscription<Map<String, dynamic>> _pigmentOperations;
  late final NativeMonogramSyncController monogramSync;
  late final StreamSubscription<Map<String, dynamic>> _monogramOperations;
  @override
  bool _disposed = false;
  bool _faceProfilesRequested = false;
  bool _faceProfilesLoaded = false;
  NativeFaceCollection? _cachedFaceCollection;
  NativeFaceCollection? _lastSyncedLiveCollection;
  String? _lastSavedFaceCollectionJson;
  String? _cachedHealthPairId;
  HealthDashboard? _cachedHealthDashboard;
  String? _lastSavedHealthDashboardJson;

  static const int _maxIconCacheEntries = 512;
  static const int _maxIconBatchSize = 32;
  static const int desktopFastPathMaxBytes = 4 * 1024 * 1024;
  static const int _uploadChunkBytes = 65536;

  @override
  final WatchObservationController _observations;
  WatchDevice get _device => _observations.device;
  bool _isLoading = false;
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

  WatchProvider({
    required SettingsStorage storage,
    required WatchBridgeService bridge,
    WatchFaceApiService? apiService,
    bool? ownsApiService,
  }) : _storage = storage,
       _bridge = bridge,
       _observations = WatchObservationController(bridge: bridge) {
    _faces = FaceLibraryController(
      storage: storage,
      api: apiService ?? WatchFaceApiService(),
      ownsApi: ownsApiService ?? apiService == null,
    );
    _faces.addListener(_changed);
    nativeFaces = NativeFaceController(bridge)..addListener(_changed);
    nativeFaceAutosave = NativeFaceAutosaveController(
      faces: nativeFaces,
      saved: storage.loadFaceEditIntents(),
      persist: storage.saveFaceEditIntents,
    )..addListener(_changed);
    _pigmentSync = NativePigmentSyncController(
      saved: storage.loadPigmentIntents(),
      persist: storage.savePigmentIntents,
      send: bridge.setNativePigmentVisibility,
    );
    pigmentFavorites = NativePigmentFavorites.synchronized(_pigmentSync);
    _pigmentOperations = bridge.operationStatusStream.listen(
      _pigmentSync.operation,
    );
    _observePigments();
    _observations.addListener(_observePigments);
    monogramSync = NativeMonogramSyncController(
      saved: storage.loadMonogramIntents(),
      persist: storage.saveMonogramIntents,
      send: bridge.setNativeMonogram,
    )..addListener(_changed);
    _monogramOperations = bridge.operationStatusStream.listen(
      monogramSync.operation,
    );
    _observeMonogram();
    _observations.addListener(_observeMonogram);
    _observations.addListener(_changed);
    _cachedFaceCollection = NativeFaceCollection.fromCacheJson(
      storage.loadCachedFaceCollection(),
    );
    final savedHealth = HealthDashboard.decodeCacheEnvelope(
      storage.loadCachedHealthDashboard(),
    );
    if (savedHealth != null) {
      _cachedHealthPairId = savedHealth.pairId;
      _cachedHealthDashboard = savedHealth.dashboard;
    }
    _syncCachedFaceCollection();
    _syncCachedHealthDashboard();
    _syncNotificationCatalog();
    _syncWatchAppsState();
    _syncWatchStorageState();
    _syncWatchAppPrefsState();
    _syncWatchAppInstallState();
    _syncWatchProfilesState();
    _syncWatchConnectivityState();
    _syncAppleAccountState();
    _syncWatchWalletState();
    if (!_faceProfilesRequested &&
        (nativeFaces.collection.faces.isNotEmpty ||
            (_cachedFaceCollection?.faces.isNotEmpty ?? false))) {
      _faceProfilesRequested = true;
      unawaited(_loadFaceProfiles());
    }
  }

  void _syncCachedFaceCollection() {
    final live = nativeFaces.collection;
    if (identical(live, _lastSyncedLiveCollection) ||
        live == _lastSyncedLiveCollection) {
      return;
    }
    _lastSyncedLiveCollection = live;
    if (live.pair != null &&
        _cachedFaceCollection?.pair != null &&
        live.pair != _cachedFaceCollection!.pair) {
      _cachedFaceCollection = null;
      _lastSavedFaceCollectionJson = null;
      unawaited(_storage.clearCachedFaceCollection());
    }
    if (live.connected &&
        live.complete &&
        live.faces.isNotEmpty &&
        live.pair != null) {
      final encoded = live.toCacheJson();
      if (encoded != null && encoded != _lastSavedFaceCollectionJson) {
        _lastSavedFaceCollectionJson = encoded;
        _cachedFaceCollection = NativeFaceCollection.fromCacheJson(encoded);
        unawaited(_storage.saveCachedFaceCollection(encoded));
      }
    }
  }

  void _syncCachedHealthDashboard() {
    final currentPair = _observations.device.id;
    if (currentPair.isNotEmpty &&
        _cachedHealthPairId != null &&
        currentPair != _cachedHealthPairId) {
      _cachedHealthPairId = null;
      _cachedHealthDashboard = null;
      _lastSavedHealthDashboardJson = null;
      unawaited(_storage.clearCachedHealthDashboard());
    }
    final raw = _observations.rawHealthDashboardJson;
    final live = _observations.healthDashboard;
    if (raw != null &&
        live != null &&
        currentPair.isNotEmpty &&
        raw != _lastSavedHealthDashboardJson) {
      final envelope = HealthDashboard.encodeCacheEnvelope(
        pairId: currentPair,
        rawDashboardJson: raw,
        observedAtMs: live.generatedAtMs,
        productType: live.product,
      );
      if (envelope != null) {
        _lastSavedHealthDashboardJson = raw;
        final decoded = HealthDashboard.decodeCacheEnvelope(envelope);
        if (decoded != null) {
          _cachedHealthPairId = decoded.pairId;
          _cachedHealthDashboard = decoded.dashboard;
        }
        unawaited(_storage.saveCachedHealthDashboard(envelope));
      }
    }
  }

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

  void _changed() {
    if (_disposed) return;
    _syncCachedFaceCollection();
    _syncCachedHealthDashboard();
    _syncNotificationCatalog();
    _syncWatchAppsState();
    _syncWatchStorageState();
    _syncWatchAppPrefsState();
    _syncWatchAppInstallState();
    _syncWatchProfilesState();
    _syncWatchConnectivityState();
    _syncAppleAccountState();
    _syncWatchWalletState();
    if (!_faceProfilesRequested &&
        (nativeFaces.collection.faces.isNotEmpty ||
            (_cachedFaceCollection?.faces.isNotEmpty ?? false))) {
      _faceProfilesRequested = true;
      unawaited(_loadFaceProfiles());
    }
    notifyListeners();
  }

  Future<Map<Object?, Object?>> clockCommand(
    String method,
    Map<String, Object?> arguments,
  ) async {
    final result = await _bridge.invokeBridgeMethod(method, arguments);
    return result is Map<Object?, Object?> ? result : const {};
  }

  void _observePigments() {
    _pigmentSync.observe(
      _observations.device.id,
      _observations.pigmentPreferences,
      baseline: _observations.pigmentMirror,
    );
  }

  void _observeMonogram() => monogramSync.observe(
    _observations.monogramMirror,
    _observations.monogramPreferences,
  );

  Future<void> _loadFaceProfiles() async {
    try {
      await NativeFaceGallery.load();
      _faceProfilesLoaded = true;
      if (!_disposed) notifyListeners();
    } catch (_) {
      _faceProfilesRequested = false;
      // The received native names/configurations remain the fallback.
    }
  }

  Future<void> saveFaceDesign(WatchFace face) => _faces.saveFaceDesign(face);
  Future<void> removeLocalFaceDesign(String id) =>
      _faces.removeLocalFaceDesign(id);
  Future<void> fetchRemoteCatalog() => _faces.fetchRemoteCatalog();
  Future<WatchFace> importWatchFace(Uint8List bytes) async {
    final face = await _faces.importWatchFace(bytes);
    if (!_disposed) await _storage.saveDevice(_device);
    return face;
  }

  Uint8List exportWatchFace(WatchFace face, {Uint8List? snapshotBytes}) =>
      _faces.exportWatchFace(face, snapshotBytes: snapshotBytes);

  WatchDevice get device => _device;
  bool get hasPair => _observations.hasPair;
  WatchFeatures get features => _observations.features;
  PhoneFindState get phoneFind => _observations.phoneFind;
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

  Stream<Map<String, dynamic>> get operationStatusStream =>
      _bridge.operationStatusStream;
  SoftwareUpdateState get softwareUpdate => _observations.softwareUpdate;
  Future<String> updateSoftware(String method, SoftwareUpdateState baseline) =>
      _bridge.updateSoftware(method, baseline);
  Future<String?> readSoftwareUpdateTerms(SoftwareUpdateState baseline) =>
      _bridge.readSoftwareUpdateTerms(baseline);
  WatchSysdiagnoseInventory get sysdiagnose => _observations.sysdiagnose;
  int? get sysdiagnoseObservedAt => _observations.sysdiagnose.observedAt;
  int? get sysdiagnoseEntryCount => _observations.sysdiagnose.entryCount;
  List<String> get sysdiagnoseArchives => _observations.sysdiagnose.archives;
  Future<String> rebootWatch() => _bridge.rebootWatch();
  Future<String> listWatchSysdiagnose() => _bridge.listWatchSysdiagnose();
  Future<String> collectWatchSysdiagnose() => _bridge.collectWatchSysdiagnose();
  Future<String> clockAlarmAction({
    required String pairId,
    required String epoch,
    required String action,
    String? alarmId,
    int? hour,
    int? minute,
    int? days,
    bool? enabled,
    String? label,
  }) => _bridge.clockAlarmAction(
    pairId: pairId,
    epoch: epoch,
    action: action,
    alarmId: alarmId,
    hour: hour,
    minute: minute,
    days: days,
    enabled: enabled,
    label: label,
  );
  Future<Map<String, dynamic>> phoneServicesCommand(
    String method, [
    Map<String, dynamic>? arguments,
  ]) async {
    final value = await _bridge.invokeBridgeMethod(method, arguments);
    return value is Map ? Map<String, dynamic>.from(value) : const {};
  }

  Future<bool> openWatchUnlockSettings() => _bridge.openWatchUnlockSettings();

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
  NativeWatchSettings get nativeSettings => _observations.nativeSettings;
  NativeMonogramPreferences get monogramPreferences =>
      _observations.monogramPreferences;
  NativeMonogramMirror? get monogramMirror => _observations.monogramMirror;
  Future<({String status, String? requestId})> setNativeMonogram(
    String text,
    NativeMonogramMirror baseline,
  ) => monogramSync.update(text, baseline);
  NativePigmentPreferences get pigmentPreferences =>
      _observations.pigmentPreferences;
  NativeFaceCollection get faceCollection => nativeFaces.collection;

  /// True once firmware face profiles are ready so cached/live My Faces cards
  /// immediately rebuild with their verified previews.
  bool get faceProfilesLoaded => _faceProfilesLoaded;

  /// Last complete My Faces snapshot persisted locally for instant display on
  /// cold start or transient Watch disconnects (never authorizes mutations).
  NativeFaceCollection? get cachedFaceCollection => _cachedFaceCollection;
  Future<String> setWatchSetting(NativeWatchSetting setting, Object value) =>
      _bridge.setWatchSetting(setting, value);
  Future<bool> stopPhonePing() => _bridge.stopPhonePing();
  Future<bool> requestPhoneFlashPermission() =>
      _bridge.requestPhoneFlashPermission();
  HealthMetrics get health => _observations.health;
  bool get hasHealthObservation => _observations.hasHealthObservation;
  SleepSummary? get sleep => _observations.sleep;
  bool get hasSleepObservation => _observations.hasSleepObservation;
  HealthDashboard? get healthDashboard =>
      _observations.healthDashboard ?? _cachedHealthDashboard;
  bool get hasHealthDashboard => healthDashboard != null;
  bool get isHealthCached =>
      _observations.healthDashboard == null && _cachedHealthDashboard != null;
  LiveHeartRateState get liveHeartRate => _observations.liveHeartRate;
  Future<String> pullHealth() => _bridge.pullHealth();
  HealthSharingState get healthSharing => _observations.healthSharing;
  Future<bool> setHealthConnectExport(bool value) =>
      _bridge.setHealthConnectExport(value);
  Future<bool> requestHealthConnectPermissions() =>
      _bridge.requestHealthConnectPermissions();
  Future<String> retryHealthConnectExport() =>
      _bridge.retryHealthConnectExport();
  Future<String> backfillHealthHistory() => _bridge.backfillHealthHistory();
  Future<String> startLiveHeartRate() => _bridge.startLiveHeartRate();
  Future<String> stopLiveHeartRate() => _bridge.stopLiveHeartRate();
  Future<String> triggerHeartRateMeasurement() =>
      _bridge.triggerHeartRateMeasurement();
  List<WatchFace> get localFaceDesigns => _faces.designs;
  List<WatchFace> get remoteFaces => _faces.remote;
  bool get isLoading => _isLoading;
  Future<String> refreshDeviceInfo() => _bridge.refreshDeviceInfo();

  Future<String> pingWatch() => _bridge.pingWatch();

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

  Future<void> clearLocalPairing() async {
    if (_disposed) return;
    _lastSyncedLiveCollection = nativeFaces.collection;
    _cachedFaceCollection = null;
    _lastSavedFaceCollectionJson = null;
    _cachedHealthPairId = null;
    _cachedHealthDashboard = null;
    _lastSavedHealthDashboardJson = null;
    _clearNotificationCaches();
    _clearWatchAppsCache();
    _clearWatchStorageCache();
    _clearWatchAppPrefsCache();
    _clearWatchAppInstallCache();
    _clearWatchProfilesCache();
    _clearWatchConnectivityCache();
    _clearAppleAccountWatchCaches();
    _clearWatchWalletCache();
    _watchReadinessCache.downgradeToOffline();
    await _storage.clearCachedFaceCollection();
    await _storage.clearCachedHealthDashboard();
    _observations.disconnectLocally();
    await _storage.saveDevice(_device);
    if (!_disposed) _changed();
  }

  Future<void> unpairWatch() async {
    _isLoading = true;
    _changed();
    try {
      final applied = await _bridge.unpairWatch();
      if (_disposed) return;
      if (applied) {
        _lastSyncedLiveCollection = nativeFaces.collection;
        _cachedFaceCollection = null;
        _lastSavedFaceCollectionJson = null;
        _cachedHealthPairId = null;
        _cachedHealthDashboard = null;
        _lastSavedHealthDashboardJson = null;
        _clearNotificationCaches();
        _clearWatchAppsCache();
        _clearWatchStorageCache();
        _clearWatchAppPrefsCache();
        _clearWatchAppInstallCache();
        _clearWatchProfilesCache();
        _clearWatchConnectivityCache();
        _clearAllAppleAccountCaches();
        _clearWatchWalletCache();
        _watchReadinessCache.downgradeToOffline();
        await _storage.clearCachedFaceCollection();
        await _storage.clearCachedHealthDashboard();
        _observations.disconnectLocally();
      }
      await _storage.saveDevice(_device);
    } finally {
      _isLoading = false;
      if (!_disposed) _changed();
    }
  }

  @override
  void dispose() {
    if (_disposed) return;
    _disposed = true;
    nativeFaceAutosave.removeListener(_changed);
    nativeFaceAutosave.dispose();
    nativeFaces.removeListener(_changed);
    nativeFaces.dispose();
    pigmentFavorites.dispose();
    unawaited(_pigmentOperations.cancel());
    _pigmentSync.dispose();
    unawaited(_monogramOperations.cancel());
    monogramSync.removeListener(_changed);
    monogramSync.dispose();
    _faces.removeListener(_changed);
    _faces.dispose();
    _observations.removeListener(_changed);
    _observations.removeListener(_observePigments);
    _observations.removeListener(_observeMonogram);
    _observations.dispose();
    super.dispose();
  }
}
