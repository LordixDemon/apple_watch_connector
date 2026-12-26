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
import '../models/watch_connectivity.dart';
import '../models/watch_device.dart';
import '../models/watch_face.dart';
import '../models/watch_features.dart';
import '../models/watch_storage.dart';
import '../controllers/face_library_controller.dart';
import '../controllers/native_face_controller.dart';
import '../controllers/native_face_autosave_controller.dart';
import '../services/bridge_observation.dart';
import '../services/companion_platform.dart';
import '../services/settings_storage.dart';
import '../services/watch_bridge_service.dart';
import '../services/watch_face_api_service.dart';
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

class WatchProvider extends ChangeNotifier {
  final SettingsStorage _storage;
  final WatchBridgeService _bridge;
  late final FaceLibraryController _faces;
  late final NativeFaceController nativeFaces;
  late final NativeFaceAutosaveController nativeFaceAutosave;
  late final NativePigmentFavorites pigmentFavorites;
  late final NativePigmentSyncController _pigmentSync;
  late final StreamSubscription<Map<String, dynamic>> _pigmentOperations;
  late final NativeMonogramSyncController monogramSync;
  late final StreamSubscription<Map<String, dynamic>> _monogramOperations;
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
  WatchAppCatalog? _watchAppCatalog;
  bool _watchAppsLoading = false;
  bool _watchAppsRequested = false;
  bool _lastWatchAppsConnected = false;
  int _watchAppsGeneration = 0;
  int _loadedWatchAppsRevision = -1;
  String? _loadedWatchAppsPair;
  String? _loadedWatchAppsEpoch;
  bool _loadedWatchAppsLive = false;
  int? _failedWatchAppsRevision;
  String? _failedWatchAppsEpoch;
  bool? _failedWatchAppsLive;
  Future<WatchAppCatalog?>? _inFlightWatchAppsFetch;
  WatchStorageSnapshot? _watchStorageSnapshot;
  bool _watchStorageLoading = false;
  bool _watchStorageRequested = false;
  bool _lastWatchStorageConnected = false;
  int _watchStorageGeneration = 0;
  int _loadedWatchStorageRevision = -1;
  String? _loadedWatchStoragePair;
  String? _loadedWatchStorageEpoch;
  bool _loadedWatchStorageLive = false;
  int? _failedWatchStorageRevision;
  String? _failedWatchStorageEpoch;
  bool? _failedWatchStorageLive;
  Future<WatchStorageSnapshot?>? _inFlightWatchStorageFetch;
  WatchAppPreferencesSnapshot? _watchAppPrefsSnapshot;
  bool _watchAppPrefsLoading = false;
  bool _watchAppPrefsRequested = false;
  bool _lastWatchAppPrefsConnected = false;
  int _watchAppPrefsGeneration = 0;
  int _loadedWatchAppPrefsRevision = -1;
  String? _loadedWatchAppPrefsPair;
  String? _loadedWatchAppPrefsEpoch;
  bool _loadedWatchAppPrefsLive = false;
  int? _failedWatchAppPrefsRevision;
  String? _failedWatchAppPrefsEpoch;
  bool? _failedWatchAppPrefsLive;
  Future<WatchAppPreferencesSnapshot?>? _inFlightWatchAppPrefsFetch;
  WatchAppInstallState? _watchAppInstallState;
  WatchAppLocalUploadState _watchAppLocalUpload =
      const WatchAppLocalUploadState();
  bool _watchAppInstallLoading = false;
  bool _watchAppInstallRequested = false;
  bool _lastWatchAppInstallConnected = false;
  int _watchAppInstallGeneration = 0;
  int _loadedWatchAppInstallRevision = -1;
  String? _loadedWatchAppInstallPair;
  String? _loadedWatchAppInstallEpoch;
  bool _loadedWatchAppInstallLive = false;
  int? _failedWatchAppInstallRevision;
  String? _failedWatchAppInstallEpoch;
  bool? _failedWatchAppInstallLive;
  Future<WatchAppInstallState?>? _inFlightWatchAppInstallFetch;
  int _localUploadGeneration = 0;
  bool _localUploadCancelled = false;
  String? _activeLocalUploadId;
  String? _localUploadPair;
  String? _localUploadEpoch;
  int? _watchAppInstallBaselineRevision;
  String? _watchAppInstallBaselineInstallId;
  String? _watchAppInstallBaselineEpoch;
  WatchProfilesSnapshot? _watchProfilesSnapshot;
  bool _watchProfilesLoading = false;
  bool _watchProfilesRequested = false;
  bool _lastWatchProfilesConnected = false;
  int _watchProfilesGeneration = 0;
  int _loadedWatchProfilesRevision = -1;
  String? _loadedWatchProfilesPair;
  String? _loadedWatchProfilesEpoch;
  bool _loadedWatchProfilesLive = false;
  int? _failedWatchProfilesRevision;
  String? _failedWatchProfilesEpoch;
  bool? _failedWatchProfilesLive;
  Future<WatchProfilesSnapshot?>? _inFlightWatchProfilesFetch;
  WatchConnectivityState? _watchConnectivityState;
  bool _watchConnectivityLoading = false;
  bool _watchConnectivityRequested = false;
  bool _lastWatchConnectivityConnected = false;
  int _watchConnectivityGeneration = 0;
  int _loadedWatchConnectivityRevision = -1;
  int _loadedWatchConnectivityBindingCount = -1;
  int _loadedWatchConnectivityPendingCount = -1;
  String? _loadedWatchConnectivityPair;
  String? _loadedWatchConnectivityEpoch;
  bool _loadedWatchConnectivityLive = false;
  int? _failedWatchConnectivityRevision;
  String? _failedWatchConnectivityEpoch;
  bool? _failedWatchConnectivityLive;
  Future<WatchConnectivityState?>? _inFlightWatchConnectivityFetch;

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

  bool get _hasWatchAppsFailure => _failedWatchAppsLive != null;

  bool _matchesFailedWatchApps(int? revision, String? epoch, bool live) =>
      _hasWatchAppsFailure &&
      _failedWatchAppsRevision == revision &&
      _failedWatchAppsEpoch == epoch &&
      _failedWatchAppsLive == live;

  void _recordWatchAppsFailure(int? revision, String? epoch, bool live) {
    _failedWatchAppsRevision = revision;
    _failedWatchAppsEpoch = epoch;
    _failedWatchAppsLive = live;
  }

  void _clearWatchAppsFailure() {
    _failedWatchAppsRevision = null;
    _failedWatchAppsEpoch = null;
    _failedWatchAppsLive = null;
  }

  bool _watchAppsNeedsRefresh(WatchAppsMetadata meta) =>
      meta.revision != _loadedWatchAppsRevision ||
      (meta.epoch != null && meta.epoch != _loadedWatchAppsEpoch) ||
      !_loadedWatchAppsLive;

  void _clearWatchAppsCache() {
    _watchAppsGeneration++;
    _watchAppCatalog = null;
    _watchAppsLoading = false;
    _watchAppsRequested = false;
    _lastWatchAppsConnected = false;
    _loadedWatchAppsRevision = -1;
    _loadedWatchAppsPair = null;
    _loadedWatchAppsEpoch = null;
    _loadedWatchAppsLive = false;
    _clearWatchAppsFailure();
    _inFlightWatchAppsFetch = null;
  }

  void _syncWatchAppsState() {
    if (!features.appManagement ||
        (!hasPair && !_observations.device.isConnected)) {
      _lastWatchAppsConnected = false;
      if (_watchAppCatalog != null ||
          _watchAppsLoading ||
          _watchAppsRequested ||
          _hasWatchAppsFailure ||
          _loadedWatchAppsPair != null) {
        _clearWatchAppsCache();
      }
      return;
    }
    final currentPair = _observations.device.id;
    if (currentPair.isNotEmpty &&
        _loadedWatchAppsPair != null &&
        currentPair != _loadedWatchAppsPair) {
      _clearWatchAppsCache();
      _lastWatchAppsConnected = _observations.device.isConnected;
      return;
    }
    final connected = _observations.device.isConnected;
    final reconnected = !_lastWatchAppsConnected && connected;
    _lastWatchAppsConnected = connected;
    if (!connected) {
      if (_hasWatchAppsFailure && _failedWatchAppsLive == true) {
        _clearWatchAppsFailure();
      }
      if (_watchAppCatalog != null && _watchAppCatalog!.live) {
        _watchAppCatalog = _watchAppCatalog!.asOfflineReadOnly();
        _loadedWatchAppsLive = false;
      }
      return;
    }
    final meta = _observations.watchApps;
    if (reconnected) {
      _clearWatchAppsFailure();
    } else if (_hasWatchAppsFailure &&
        !_matchesFailedWatchApps(
          meta.observed ? meta.revision : null,
          meta.observed ? meta.epoch : null,
          true,
        )) {
      _clearWatchAppsFailure();
    }
    if ((_watchAppCatalog != null || _watchAppsRequested) &&
        meta.observed &&
        _inFlightWatchAppsFetch == null &&
        _watchAppsNeedsRefresh(meta) &&
        !_matchesFailedWatchApps(meta.revision, meta.epoch, true)) {
      unawaited(_startWatchAppsFetch());
    }
  }

  bool get _hasWatchStorageFailure => _failedWatchStorageLive != null;

  bool _matchesFailedWatchStorage(int? revision, String? epoch, bool live) =>
      _hasWatchStorageFailure &&
      _failedWatchStorageRevision == revision &&
      _failedWatchStorageEpoch == epoch &&
      _failedWatchStorageLive == live;

  void _recordWatchStorageFailure(int? revision, String? epoch, bool live) {
    _failedWatchStorageRevision = revision;
    _failedWatchStorageEpoch = epoch;
    _failedWatchStorageLive = live;
  }

  void _clearWatchStorageFailure() {
    _failedWatchStorageRevision = null;
    _failedWatchStorageEpoch = null;
    _failedWatchStorageLive = null;
  }

  bool _watchStorageNeedsRefresh(WatchStorageMetadata meta) =>
      meta.revision != _loadedWatchStorageRevision ||
      (meta.epoch != null && meta.epoch != _loadedWatchStorageEpoch) ||
      !_loadedWatchStorageLive;

  void _clearWatchStorageCache() {
    _watchStorageGeneration++;
    _watchStorageSnapshot = null;
    _watchStorageLoading = false;
    _watchStorageRequested = false;
    _lastWatchStorageConnected = false;
    _loadedWatchStorageRevision = -1;
    _loadedWatchStoragePair = null;
    _loadedWatchStorageEpoch = null;
    _loadedWatchStorageLive = false;
    _clearWatchStorageFailure();
    _inFlightWatchStorageFetch = null;
  }

  void _syncWatchStorageState() {
    if (!features.appStorage ||
        (!hasPair && !_observations.device.isConnected)) {
      _lastWatchStorageConnected = false;
      if (_watchStorageSnapshot != null ||
          _watchStorageLoading ||
          _watchStorageRequested ||
          _hasWatchStorageFailure ||
          _loadedWatchStoragePair != null) {
        _clearWatchStorageCache();
      }
      return;
    }
    final currentPair = _observations.device.id;
    if (currentPair.isNotEmpty &&
        _loadedWatchStoragePair != null &&
        currentPair != _loadedWatchStoragePair) {
      _clearWatchStorageCache();
      _lastWatchStorageConnected = _observations.device.isConnected;
      return;
    }
    final connected = _observations.device.isConnected;
    final reconnected = !_lastWatchStorageConnected && connected;
    _lastWatchStorageConnected = connected;
    if (!connected) {
      if (_hasWatchStorageFailure && _failedWatchStorageLive == true) {
        _clearWatchStorageFailure();
      }
      if (_watchStorageSnapshot != null && _watchStorageSnapshot!.live) {
        _watchStorageSnapshot = _watchStorageSnapshot!.asOfflineReadOnly();
        _loadedWatchStorageLive = false;
      }
      return;
    }
    final meta = _observations.watchStorage;
    if (reconnected) {
      _clearWatchStorageFailure();
    } else if (_hasWatchStorageFailure &&
        !_matchesFailedWatchStorage(
          meta.observed ? meta.revision : null,
          meta.observed ? meta.epoch : null,
          true,
        )) {
      _clearWatchStorageFailure();
    }
    if ((_watchStorageSnapshot != null || _watchStorageRequested) &&
        meta.observed &&
        _inFlightWatchStorageFetch == null &&
        _watchStorageNeedsRefresh(meta) &&
        !_matchesFailedWatchStorage(meta.revision, meta.epoch, true)) {
      unawaited(_startWatchStorageFetch());
    }
  }

  bool get _hasWatchAppPrefsFailure => _failedWatchAppPrefsLive != null;

  bool _matchesFailedWatchAppPrefs(int? revision, String? epoch, bool live) =>
      _hasWatchAppPrefsFailure &&
      _failedWatchAppPrefsRevision == revision &&
      _failedWatchAppPrefsEpoch == epoch &&
      _failedWatchAppPrefsLive == live;

  void _recordWatchAppPrefsFailure(int? revision, String? epoch, bool live) {
    _failedWatchAppPrefsRevision = revision;
    _failedWatchAppPrefsEpoch = epoch;
    _failedWatchAppPrefsLive = live;
  }

  void _clearWatchAppPrefsFailure() {
    _failedWatchAppPrefsRevision = null;
    _failedWatchAppPrefsEpoch = null;
    _failedWatchAppPrefsLive = null;
  }

  bool _watchAppPrefsNeedsRefresh(WatchAppPreferencesMetadata meta) =>
      meta.revision != _loadedWatchAppPrefsRevision ||
      (meta.epoch != null && meta.epoch != _loadedWatchAppPrefsEpoch) ||
      !_loadedWatchAppPrefsLive;

  void _clearWatchAppPrefsCache() {
    _watchAppPrefsGeneration++;
    _watchAppPrefsSnapshot = null;
    _watchAppPrefsLoading = false;
    _watchAppPrefsRequested = false;
    _lastWatchAppPrefsConnected = false;
    _loadedWatchAppPrefsRevision = -1;
    _loadedWatchAppPrefsPair = null;
    _loadedWatchAppPrefsEpoch = null;
    _loadedWatchAppPrefsLive = false;
    _clearWatchAppPrefsFailure();
    _inFlightWatchAppPrefsFetch = null;
  }

  void _syncWatchAppPrefsState() {
    if (!features.appLayout ||
        (!hasPair && !_observations.device.isConnected)) {
      _lastWatchAppPrefsConnected = false;
      if (_watchAppPrefsSnapshot != null ||
          _watchAppPrefsLoading ||
          _watchAppPrefsRequested ||
          _hasWatchAppPrefsFailure ||
          _loadedWatchAppPrefsPair != null) {
        _clearWatchAppPrefsCache();
      }
      return;
    }
    final currentPair = _observations.device.id;
    if (currentPair.isNotEmpty &&
        _loadedWatchAppPrefsPair != null &&
        currentPair != _loadedWatchAppPrefsPair) {
      _clearWatchAppPrefsCache();
      _lastWatchAppPrefsConnected = _observations.device.isConnected;
      return;
    }
    final connected = _observations.device.isConnected;
    final reconnected = !_lastWatchAppPrefsConnected && connected;
    _lastWatchAppPrefsConnected = connected;
    if (!connected) {
      if (_hasWatchAppPrefsFailure && _failedWatchAppPrefsLive == true) {
        _clearWatchAppPrefsFailure();
      }
      if (_watchAppPrefsSnapshot != null && _watchAppPrefsSnapshot!.live) {
        _watchAppPrefsSnapshot = _watchAppPrefsSnapshot!.asOfflineReadOnly();
        _loadedWatchAppPrefsLive = false;
      }
      return;
    }
    final meta = _observations.watchAppPrefs;
    if (reconnected) {
      _clearWatchAppPrefsFailure();
    } else if (_hasWatchAppPrefsFailure &&
        !_matchesFailedWatchAppPrefs(
          meta.observed ? meta.revision : null,
          meta.observed ? meta.epoch : null,
          true,
        )) {
      _clearWatchAppPrefsFailure();
    }
    if ((_watchAppPrefsSnapshot != null || _watchAppPrefsRequested) &&
        meta.observed &&
        _inFlightWatchAppPrefsFetch == null &&
        _watchAppPrefsNeedsRefresh(meta) &&
        !_matchesFailedWatchAppPrefs(meta.revision, meta.epoch, true)) {
      unawaited(_startWatchAppPrefsFetch());
    }
  }

  bool get _hasWatchAppInstallFailure => _failedWatchAppInstallLive != null;

  bool _matchesFailedWatchAppInstall(int? revision, String? epoch, bool live) =>
      _hasWatchAppInstallFailure &&
      _failedWatchAppInstallRevision == revision &&
      _failedWatchAppInstallEpoch == epoch &&
      _failedWatchAppInstallLive == live;

  void _recordWatchAppInstallFailure(int? revision, String? epoch, bool live) {
    _failedWatchAppInstallRevision = revision;
    _failedWatchAppInstallEpoch = epoch;
    _failedWatchAppInstallLive = live;
  }

  void _clearWatchAppInstallFailure() {
    _failedWatchAppInstallRevision = null;
    _failedWatchAppInstallEpoch = null;
    _failedWatchAppInstallLive = null;
  }

  bool _watchAppInstallNeedsRefresh(WatchAppInstallMetadata meta) =>
      meta.revision != _loadedWatchAppInstallRevision ||
      (meta.epoch != null && meta.epoch != _loadedWatchAppInstallEpoch) ||
      !_loadedWatchAppInstallLive;

  void _clearWatchAppInstallBaseline() {
    _watchAppInstallBaselineRevision = null;
    _watchAppInstallBaselineInstallId = null;
    _watchAppInstallBaselineEpoch = null;
  }

  bool _isSupersededByPendingInstall(WatchAppInstallState state) {
    if (_watchAppInstallBaselineRevision == null &&
        _watchAppInstallBaselineInstallId == null) {
      return false;
    }
    if (!state.phase.isTerminal) return false;
    if (_watchAppInstallBaselineEpoch != null &&
        state.epoch != _watchAppInstallBaselineEpoch) {
      return false;
    }
    if (_watchAppInstallBaselineRevision != null &&
        state.revision > _watchAppInstallBaselineRevision!) {
      return false;
    }
    if (_watchAppInstallBaselineInstallId != null &&
        state.installId != _watchAppInstallBaselineInstallId) {
      return false;
    }
    return true;
  }

  void _clearWatchAppInstallCache() {
    _watchAppInstallGeneration++;
    _localUploadGeneration++;
    _localUploadCancelled = true;
    final staleUploadId = _activeLocalUploadId;
    _activeLocalUploadId = null;
    _localUploadPair = null;
    _localUploadEpoch = null;
    _clearWatchAppInstallBaseline();
    if (staleUploadId != null) {
      unawaited(_bridge.cancelWatchAppUpload(staleUploadId));
    }
    _watchAppInstallState = null;
    _watchAppLocalUpload = const WatchAppLocalUploadState();
    _watchAppInstallLoading = false;
    _watchAppInstallRequested = false;
    _lastWatchAppInstallConnected = false;
    _loadedWatchAppInstallRevision = -1;
    _loadedWatchAppInstallPair = null;
    _loadedWatchAppInstallEpoch = null;
    _loadedWatchAppInstallLive = false;
    _clearWatchAppInstallFailure();
    _inFlightWatchAppInstallFetch = null;
  }

  void _syncWatchAppInstallState() {
    if (!features.appInstaller ||
        (!hasPair && !_observations.device.isConnected)) {
      _lastWatchAppInstallConnected = false;
      if (_watchAppInstallState != null ||
          _watchAppLocalUpload.stage != WatchAppLocalUploadStage.idle ||
          _watchAppInstallLoading ||
          _watchAppInstallRequested ||
          _hasWatchAppInstallFailure ||
          _loadedWatchAppInstallPair != null ||
          _localUploadPair != null ||
          _watchAppInstallBaselineRevision != null ||
          _watchAppInstallBaselineInstallId != null) {
        _clearWatchAppInstallCache();
      }
      return;
    }
    final currentPair = _observations.device.id;
    if (currentPair.isNotEmpty &&
        ((_loadedWatchAppInstallPair != null &&
                currentPair != _loadedWatchAppInstallPair) ||
            (_localUploadPair != null && currentPair != _localUploadPair))) {
      _clearWatchAppInstallCache();
      _lastWatchAppInstallConnected = _observations.device.isConnected;
      return;
    }
    final connected = _observations.device.isConnected;
    final reconnected = !_lastWatchAppInstallConnected && connected;
    _lastWatchAppInstallConnected = connected;
    if (!connected) {
      _clearWatchAppInstallBaseline();
      if (_watchAppLocalUpload.isBusy ||
          _watchAppLocalUpload.stage == WatchAppLocalUploadStage.queued) {
        _localUploadGeneration++;
        _localUploadCancelled = true;
        final staleUploadId = _activeLocalUploadId;
        _activeLocalUploadId = null;
        _localUploadPair = null;
        _localUploadEpoch = null;
        if (staleUploadId != null) {
          unawaited(_bridge.cancelWatchAppUpload(staleUploadId));
        }
        _watchAppLocalUpload = const WatchAppLocalUploadState();
      }
      if (_hasWatchAppInstallFailure && _failedWatchAppInstallLive == true) {
        _clearWatchAppInstallFailure();
      }
      if (_watchAppInstallState != null && _watchAppInstallState!.live) {
        _watchAppInstallState = _watchAppInstallState!.asOfflineReadOnly();
        _loadedWatchAppInstallLive = false;
      }
      return;
    }
    final activeEpoch = _activeAppInstallerSession()?.epoch;
    if (activeEpoch != null &&
        ((_localUploadEpoch != null && activeEpoch != _localUploadEpoch) ||
            (_watchAppInstallBaselineEpoch != null &&
                activeEpoch != _watchAppInstallBaselineEpoch))) {
      _clearWatchAppInstallBaseline();
      if (_watchAppLocalUpload.isBusy ||
          _watchAppLocalUpload.stage == WatchAppLocalUploadStage.queued) {
        _localUploadGeneration++;
        _localUploadCancelled = true;
        final staleUploadId = _activeLocalUploadId;
        _activeLocalUploadId = null;
        if (staleUploadId != null) {
          unawaited(_bridge.cancelWatchAppUpload(staleUploadId));
        }
        _watchAppLocalUpload = const WatchAppLocalUploadState();
      }
      _localUploadPair = null;
      _localUploadEpoch = null;
    }
    final meta = _observations.watchAppInstall;
    if (reconnected) {
      _clearWatchAppInstallFailure();
    } else if (_hasWatchAppInstallFailure &&
        !_matchesFailedWatchAppInstall(
          meta.observed ? meta.revision : null,
          meta.observed ? meta.epoch : null,
          true,
        )) {
      _clearWatchAppInstallFailure();
    }
    if ((_watchAppInstallState != null ||
            _watchAppInstallRequested ||
            _watchAppLocalUpload.stage == WatchAppLocalUploadStage.queued ||
            (meta.observed && meta.phase?.isActive == true)) &&
        meta.observed &&
        _inFlightWatchAppInstallFetch == null &&
        _watchAppInstallNeedsRefresh(meta) &&
        !_matchesFailedWatchAppInstall(meta.revision, meta.epoch, true)) {
      unawaited(_startWatchAppInstallFetch());
    }
  }

  bool get _hasWatchProfilesFailure => _failedWatchProfilesLive != null;

  bool _matchesFailedWatchProfiles(int? revision, String? epoch, bool live) =>
      _hasWatchProfilesFailure &&
      _failedWatchProfilesRevision == revision &&
      _failedWatchProfilesEpoch == epoch &&
      _failedWatchProfilesLive == live;

  void _recordWatchProfilesFailure(int? revision, String? epoch, bool live) {
    _failedWatchProfilesRevision = revision;
    _failedWatchProfilesEpoch = epoch;
    _failedWatchProfilesLive = live;
  }

  void _clearWatchProfilesFailure() {
    _failedWatchProfilesRevision = null;
    _failedWatchProfilesEpoch = null;
    _failedWatchProfilesLive = null;
  }

  bool _watchProfilesNeedsRefresh(WatchProfilesMetadata meta) =>
      meta.revision != _loadedWatchProfilesRevision ||
      (meta.epoch != null && meta.epoch != _loadedWatchProfilesEpoch) ||
      !_loadedWatchProfilesLive;

  void _clearWatchProfilesCache() {
    _watchProfilesGeneration++;
    _watchProfilesSnapshot = null;
    _watchProfilesLoading = false;
    _watchProfilesRequested = false;
    _lastWatchProfilesConnected = false;
    _loadedWatchProfilesRevision = -1;
    _loadedWatchProfilesPair = null;
    _loadedWatchProfilesEpoch = null;
    _loadedWatchProfilesLive = false;
    _clearWatchProfilesFailure();
    _inFlightWatchProfilesFetch = null;
  }

  void _syncWatchProfilesState() {
    if (!features.appInstaller ||
        (!hasPair && !_observations.device.isConnected)) {
      _lastWatchProfilesConnected = false;
      if (_watchProfilesSnapshot != null ||
          _watchProfilesLoading ||
          _watchProfilesRequested ||
          _hasWatchProfilesFailure ||
          _loadedWatchProfilesPair != null) {
        _clearWatchProfilesCache();
      }
      return;
    }
    final currentPair = _observations.device.id;
    if (currentPair.isNotEmpty &&
        _loadedWatchProfilesPair != null &&
        currentPair != _loadedWatchProfilesPair) {
      _clearWatchProfilesCache();
      _lastWatchProfilesConnected = _observations.device.isConnected;
      return;
    }
    final connected = _observations.device.isConnected;
    final reconnected = !_lastWatchProfilesConnected && connected;
    _lastWatchProfilesConnected = connected;
    if (!connected) {
      if (_hasWatchProfilesFailure && _failedWatchProfilesLive == true) {
        _clearWatchProfilesFailure();
      }
      if (_watchProfilesSnapshot != null && _watchProfilesSnapshot!.live) {
        _watchProfilesSnapshot = _watchProfilesSnapshot!.asOfflineReadOnly();
        _loadedWatchProfilesLive = false;
      }
      return;
    }
    final meta = _observations.watchProfiles;
    if (reconnected) {
      _clearWatchProfilesFailure();
    } else if (_hasWatchProfilesFailure &&
        !_matchesFailedWatchProfiles(
          meta.observed ? meta.revision : null,
          meta.observed ? meta.epoch : null,
          true,
        )) {
      _clearWatchProfilesFailure();
    }
    if ((_watchProfilesSnapshot != null || _watchProfilesRequested) &&
        meta.observed &&
        _inFlightWatchProfilesFetch == null &&
        _watchProfilesNeedsRefresh(meta) &&
        !_matchesFailedWatchProfiles(meta.revision, meta.epoch, true)) {
      unawaited(_startWatchProfilesFetch());
    }
  }

  bool get _hasWatchConnectivityFailure => _failedWatchConnectivityLive != null;

  bool _matchesFailedWatchConnectivity(
    int? revision,
    String? epoch,
    bool live,
  ) =>
      _hasWatchConnectivityFailure &&
      _failedWatchConnectivityRevision == revision &&
      _failedWatchConnectivityEpoch == epoch &&
      _failedWatchConnectivityLive == live;

  void _recordWatchConnectivityFailure(
    int? revision,
    String? epoch,
    bool live,
  ) {
    _failedWatchConnectivityRevision = revision;
    _failedWatchConnectivityEpoch = epoch;
    _failedWatchConnectivityLive = live;
  }

  void _clearWatchConnectivityFailure() {
    _failedWatchConnectivityRevision = null;
    _failedWatchConnectivityEpoch = null;
    _failedWatchConnectivityLive = null;
  }

  bool _watchConnectivityNeedsRefresh(WatchConnectivityMetadata meta) {
    if (meta.bindingCount != _loadedWatchConnectivityBindingCount ||
        meta.pendingApprovalCount != _loadedWatchConnectivityPendingCount) {
      return true;
    }
    if (_observations.device.isConnected) {
      if (!_loadedWatchConnectivityLive) return true;
      if (meta.observed &&
          (meta.revision != _loadedWatchConnectivityRevision ||
              (meta.epoch != null &&
                  meta.epoch != _loadedWatchConnectivityEpoch))) {
        return true;
      }
    }
    return false;
  }

  void _clearWatchConnectivityCache() {
    _watchConnectivityGeneration++;
    _watchConnectivityState = null;
    _watchConnectivityLoading = false;
    _watchConnectivityRequested = false;
    _lastWatchConnectivityConnected = false;
    _loadedWatchConnectivityRevision = -1;
    _loadedWatchConnectivityBindingCount = -1;
    _loadedWatchConnectivityPendingCount = -1;
    _loadedWatchConnectivityPair = null;
    _loadedWatchConnectivityEpoch = null;
    _loadedWatchConnectivityLive = false;
    _clearWatchConnectivityFailure();
    _inFlightWatchConnectivityFetch = null;
  }

  void _syncWatchConnectivityState() {
    if (!features.watchConnectivity ||
        (!hasPair && !_observations.device.isConnected)) {
      _lastWatchConnectivityConnected = false;
      if (_watchConnectivityState != null ||
          _watchConnectivityLoading ||
          _watchConnectivityRequested ||
          _hasWatchConnectivityFailure ||
          _loadedWatchConnectivityPair != null) {
        _clearWatchConnectivityCache();
      }
      return;
    }
    final currentPair = _observations.device.id;
    if (currentPair.isNotEmpty &&
        _loadedWatchConnectivityPair != null &&
        currentPair != _loadedWatchConnectivityPair) {
      _clearWatchConnectivityCache();
      _lastWatchConnectivityConnected = _observations.device.isConnected;
      return;
    }
    final connected = _observations.device.isConnected;
    final reconnected = !_lastWatchConnectivityConnected && connected;
    _lastWatchConnectivityConnected = connected;
    final meta = _observations.watchConnectivity;
    if (!connected) {
      if (_hasWatchConnectivityFailure &&
          _failedWatchConnectivityLive == true) {
        _clearWatchConnectivityFailure();
      }
      if (_watchConnectivityState != null && _watchConnectivityState!.live) {
        _watchConnectivityState = _watchConnectivityState!.asOfflineReadOnly();
        _loadedWatchConnectivityLive = false;
      }
      if ((_watchConnectivityState != null || _watchConnectivityRequested) &&
          _inFlightWatchConnectivityFetch == null &&
          (meta.bindingCount != _loadedWatchConnectivityBindingCount ||
              meta.pendingApprovalCount !=
                  _loadedWatchConnectivityPendingCount) &&
          !_matchesFailedWatchConnectivity(null, null, false)) {
        unawaited(_startWatchConnectivityFetch());
      }
      return;
    }
    if (reconnected) {
      _clearWatchConnectivityFailure();
    } else if (_hasWatchConnectivityFailure &&
        !_matchesFailedWatchConnectivity(
          meta.observed ? meta.revision : null,
          meta.observed ? meta.epoch : null,
          true,
        )) {
      _clearWatchConnectivityFailure();
    }
    if ((_watchConnectivityState != null || _watchConnectivityRequested) &&
        _inFlightWatchConnectivityFetch == null &&
        _watchConnectivityNeedsRefresh(meta) &&
        !_matchesFailedWatchConnectivity(
          meta.observed ? meta.revision : null,
          meta.observed ? meta.epoch : null,
          true,
        )) {
      unawaited(_startWatchConnectivityFetch());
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
  WatchAppsMetadata get watchAppsMetadata => _observations.watchApps;
  WatchAppCatalog? get watchAppCatalog => _watchAppCatalog;
  bool get watchAppsLoading => _watchAppsLoading;

  Future<WatchAppCatalog?> getWatchApps({bool force = false}) {
    if (_disposed) return Future.value(null);
    _watchAppsRequested = true;
    if (force) {
      _clearWatchAppsFailure();
    }
    final meta = _observations.watchApps;
    if (!force &&
        _watchAppCatalog != null &&
        _observations.device.isConnected == _loadedWatchAppsLive &&
        (!_observations.device.isConnected ||
            (meta.observed && !_watchAppsNeedsRefresh(meta)))) {
      return Future.value(_watchAppCatalog);
    }
    final existing = _inFlightWatchAppsFetch;
    if (existing != null && !force) return existing;
    return _startWatchAppsFetch();
  }

  Future<WatchAppCatalog?> _startWatchAppsFetch() {
    final generation = ++_watchAppsGeneration;
    final request = _fetchWatchApps(generation);
    if (generation == _watchAppsGeneration && _watchAppsLoading) {
      _inFlightWatchAppsFetch = request;
    }
    return request;
  }

  Future<WatchAppCatalog?> _fetchWatchApps(int generation) async {
    final targetLive = _observations.device.isConnected;
    final targetMeta = _observations.watchApps;
    final targetRevision = targetMeta.observed ? targetMeta.revision : null;
    final targetEpoch = targetMeta.observed ? targetMeta.epoch : null;

    final wasLoading = _watchAppsLoading;
    _watchAppsLoading = true;
    if (!wasLoading && !_disposed) notifyListeners();
    var succeeded = false;
    try {
      if (_disposed || generation != _watchAppsGeneration) return null;
      final catalog = await _bridge.getWatchApps();
      if (_disposed || generation != _watchAppsGeneration) return null;
      if (catalog != null) {
        final effective = _observations.device.isConnected
            ? catalog
            : catalog.asOfflineReadOnly();
        _watchAppCatalog = effective;
        _loadedWatchAppsRevision = effective.revision;
        _loadedWatchAppsPair = effective.pair;
        _loadedWatchAppsEpoch = effective.epoch;
        _loadedWatchAppsLive = effective.live;
        final currentLive = _observations.device.isConnected;
        final currentMeta = _observations.watchApps;
        final matchesCurrent =
            currentMeta.observed &&
            effective.revision == currentMeta.revision &&
            (currentMeta.epoch == null || effective.epoch == currentMeta.epoch);
        final matchesTarget =
            targetLive &&
            targetRevision != null &&
            effective.revision == targetRevision &&
            (targetEpoch == null || effective.epoch == targetEpoch);
        final noExpectedMeta = !currentMeta.observed && targetRevision == null;
        final isFresh =
            !currentLive ||
            (effective.live &&
                (matchesCurrent || matchesTarget || noExpectedMeta));
        if (isFresh) {
          _clearWatchAppsFailure();
          succeeded = true;
        } else {
          _recordWatchAppsFailure(targetRevision, targetEpoch, targetLive);
        }
        return effective;
      }
      _recordWatchAppsFailure(targetRevision, targetEpoch, targetLive);
      return _watchAppCatalog;
    } finally {
      if (generation == _watchAppsGeneration) {
        if (!succeeded && !_disposed) {
          _recordWatchAppsFailure(targetRevision, targetEpoch, targetLive);
        }
        _inFlightWatchAppsFetch = null;
        _watchAppsLoading = false;
        if (!_disposed) {
          notifyListeners();
          final meta = _observations.watchApps;
          final metaAdvanced =
              meta.observed &&
              (meta.revision != targetRevision ||
                  meta.epoch != targetEpoch ||
                  !targetLive);
          if (_observations.device.isConnected &&
              metaAdvanced &&
              _watchAppsNeedsRefresh(meta) &&
              !_matchesFailedWatchApps(meta.revision, meta.epoch, true)) {
            unawaited(_startWatchAppsFetch());
          }
        }
      }
    }
  }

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
        (_watchAppCatalog?.live == true ? _watchAppCatalog?.epoch : null);
    return _bridge.refreshWatchApps(pairId: pairId, epoch: epoch);
  }

  Future<({String status, String? requestId})> uninstallWatchApp(
    String bundleId,
  ) {
    if (_disposed || !_observations.device.isConnected) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    final catalog = _watchAppCatalog;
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
    final catalog = _watchAppCatalog;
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

  WatchStorageMetadata get watchStorageMetadata => _observations.watchStorage;
  WatchStorageSnapshot? get watchStorageSnapshot => _watchStorageSnapshot;
  bool get watchStorageLoading => _watchStorageLoading;

  Future<WatchStorageSnapshot?> getWatchStorage({bool force = false}) {
    if (_disposed) return Future.value(null);
    _watchStorageRequested = true;
    if (force) {
      _clearWatchStorageFailure();
    }
    final meta = _observations.watchStorage;
    if (!force &&
        _watchStorageSnapshot != null &&
        _observations.device.isConnected == _loadedWatchStorageLive &&
        (!_observations.device.isConnected ||
            (meta.observed && !_watchStorageNeedsRefresh(meta)))) {
      return Future.value(_watchStorageSnapshot);
    }
    final existing = _inFlightWatchStorageFetch;
    if (existing != null && !force) return existing;
    return _startWatchStorageFetch();
  }

  Future<WatchStorageSnapshot?> _startWatchStorageFetch() {
    final generation = ++_watchStorageGeneration;
    final request = _fetchWatchStorage(generation);
    if (generation == _watchStorageGeneration && _watchStorageLoading) {
      _inFlightWatchStorageFetch = request;
    }
    return request;
  }

  Future<WatchStorageSnapshot?> _fetchWatchStorage(int generation) async {
    final targetPair = _observations.device.id;
    final targetLive = _observations.device.isConnected;
    final targetMeta = _observations.watchStorage;
    final targetRevision = targetMeta.observed ? targetMeta.revision : null;
    final targetEpoch = targetMeta.observed ? targetMeta.epoch : null;

    final wasLoading = _watchStorageLoading;
    _watchStorageLoading = true;
    if (!wasLoading && !_disposed) notifyListeners();
    var succeeded = false;
    try {
      if (_disposed || generation != _watchStorageGeneration) return null;
      final snapshot = await _bridge.getWatchStorage();
      if (_disposed || generation != _watchStorageGeneration) return null;
      final currentPair = _observations.device.id;
      if (currentPair.isNotEmpty &&
          snapshot != null &&
          snapshot.pair != currentPair) {
        return null;
      }
      if (snapshot != null) {
        final effective = _observations.device.isConnected
            ? snapshot
            : snapshot.asOfflineReadOnly();
        _watchStorageSnapshot = effective;
        _loadedWatchStorageRevision = effective.revision;
        _loadedWatchStoragePair = effective.pair;
        _loadedWatchStorageEpoch = effective.epoch;
        _loadedWatchStorageLive = effective.live;
        final currentLive = _observations.device.isConnected;
        final currentMeta = _observations.watchStorage;
        final matchesCurrent =
            currentMeta.observed &&
            effective.revision == currentMeta.revision &&
            (currentMeta.epoch == null || effective.epoch == currentMeta.epoch);
        final matchesTarget =
            targetLive &&
            targetRevision != null &&
            effective.revision == targetRevision &&
            (targetEpoch == null || effective.epoch == targetEpoch);
        final noExpectedMeta = !currentMeta.observed && targetRevision == null;
        final isFresh =
            !currentLive ||
            (effective.live &&
                (matchesCurrent || matchesTarget || noExpectedMeta));
        if (isFresh) {
          _clearWatchStorageFailure();
          succeeded = true;
        } else {
          _recordWatchStorageFailure(targetRevision, targetEpoch, targetLive);
        }
        return effective;
      }
      _recordWatchStorageFailure(targetRevision, targetEpoch, targetLive);
      return _watchStorageSnapshot;
    } finally {
      if (generation == _watchStorageGeneration) {
        final currentPair = _observations.device.id;
        final pairChanged =
            currentPair.isNotEmpty && currentPair != targetPair;
        if (!succeeded && !pairChanged && !_disposed) {
          _recordWatchStorageFailure(targetRevision, targetEpoch, targetLive);
        }
        _inFlightWatchStorageFetch = null;
        _watchStorageLoading = false;
        if (!_disposed) {
          notifyListeners();
          final meta = _observations.watchStorage;
          final metaAdvanced =
              meta.observed &&
              (pairChanged ||
                  meta.revision != targetRevision ||
                  meta.epoch != targetEpoch ||
                  !targetLive);
          if (_observations.device.isConnected &&
              metaAdvanced &&
              _watchStorageNeedsRefresh(meta) &&
              !_matchesFailedWatchStorage(meta.revision, meta.epoch, true)) {
            unawaited(_startWatchStorageFetch());
          }
        }
      }
    }
  }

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
        (_watchStorageSnapshot?.live == true
            ? _watchStorageSnapshot?.epoch
            : null);
    return _bridge.refreshWatchStorage(pairId: pairId, epoch: epoch);
  }

  Future<({String status, String? requestId})> purgeWatchStorageCache(
    String bundleId,
  ) {
    if (_disposed || !_observations.device.isConnected) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    final snapshot = _watchStorageSnapshot;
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

  WatchAppPreferencesMetadata get watchAppPrefsMetadata =>
      _observations.watchAppPrefs;
  WatchAppPreferencesSnapshot? get watchAppPrefsSnapshot =>
      _watchAppPrefsSnapshot;
  bool get watchAppPrefsLoading => _watchAppPrefsLoading;

  /// Active connected `(pair, epoch)` session key for Watch app preferences,
  /// matching the session identity checked by [updateWatchAppPreferences].
  ({String pair, String epoch})? get activeWatchAppPrefsSession {
    if (!_observations.device.isConnected) return null;
    final snap = _watchAppPrefsSnapshot;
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
  }) {
    if (_disposed) return Future.value(null);
    _watchAppPrefsRequested = true;
    if (force) {
      _clearWatchAppPrefsFailure();
    }
    final meta = _observations.watchAppPrefs;
    if (!force &&
        _watchAppPrefsSnapshot != null &&
        _observations.device.isConnected == _loadedWatchAppPrefsLive &&
        (!_observations.device.isConnected ||
            (meta.observed && !_watchAppPrefsNeedsRefresh(meta)))) {
      return Future.value(_watchAppPrefsSnapshot);
    }
    final existing = _inFlightWatchAppPrefsFetch;
    if (existing != null && !force) return existing;
    return _startWatchAppPrefsFetch();
  }

  Future<WatchAppPreferencesSnapshot?> _startWatchAppPrefsFetch() {
    final generation = ++_watchAppPrefsGeneration;
    final request = _fetchWatchAppPrefs(generation);
    if (generation == _watchAppPrefsGeneration && _watchAppPrefsLoading) {
      _inFlightWatchAppPrefsFetch = request;
    }
    return request;
  }

  Future<WatchAppPreferencesSnapshot?> _fetchWatchAppPrefs(
    int generation,
  ) async {
    final targetPair = _observations.device.id;
    final targetLive = _observations.device.isConnected;
    final targetMeta = _observations.watchAppPrefs;
    final targetRevision = targetMeta.observed ? targetMeta.revision : null;
    final targetEpoch = targetMeta.observed ? targetMeta.epoch : null;

    final wasLoading = _watchAppPrefsLoading;
    _watchAppPrefsLoading = true;
    if (!wasLoading && !_disposed) notifyListeners();
    var succeeded = false;
    try {
      if (_disposed || generation != _watchAppPrefsGeneration) return null;
      final snapshot = await _bridge.getWatchAppPreferences();
      if (_disposed || generation != _watchAppPrefsGeneration) return null;
      final currentPair = _observations.device.id;
      if (currentPair.isNotEmpty &&
          snapshot != null &&
          snapshot.pair != currentPair) {
        return null;
      }
      if (snapshot != null) {
        final effective = _observations.device.isConnected
            ? snapshot
            : snapshot.asOfflineReadOnly();
        _watchAppPrefsSnapshot = effective;
        _loadedWatchAppPrefsRevision = effective.revision;
        _loadedWatchAppPrefsPair = effective.pair;
        _loadedWatchAppPrefsEpoch = effective.epoch;
        _loadedWatchAppPrefsLive = effective.live;
        final currentLive = _observations.device.isConnected;
        final currentMeta = _observations.watchAppPrefs;
        final matchesCurrent =
            currentMeta.observed &&
            effective.revision == currentMeta.revision &&
            (currentMeta.epoch == null || effective.epoch == currentMeta.epoch);
        final matchesTarget =
            targetLive &&
            targetRevision != null &&
            effective.revision == targetRevision &&
            (targetEpoch == null || effective.epoch == targetEpoch);
        final noExpectedMeta = !currentMeta.observed && targetRevision == null;
        final isFresh =
            !currentLive ||
            (effective.live &&
                (matchesCurrent || matchesTarget || noExpectedMeta));
        if (isFresh) {
          _clearWatchAppPrefsFailure();
          succeeded = true;
        } else {
          _recordWatchAppPrefsFailure(targetRevision, targetEpoch, targetLive);
        }
        return effective;
      }
      _recordWatchAppPrefsFailure(targetRevision, targetEpoch, targetLive);
      return _watchAppPrefsSnapshot;
    } finally {
      if (generation == _watchAppPrefsGeneration) {
        final currentPair = _observations.device.id;
        final pairChanged =
            currentPair.isNotEmpty && currentPair != targetPair;
        if (!succeeded && !pairChanged && !_disposed) {
          _recordWatchAppPrefsFailure(targetRevision, targetEpoch, targetLive);
        }
        _inFlightWatchAppPrefsFetch = null;
        _watchAppPrefsLoading = false;
        if (!_disposed) {
          notifyListeners();
          final meta = _observations.watchAppPrefs;
          final metaAdvanced =
              meta.observed &&
              (pairChanged ||
                  meta.revision != targetRevision ||
                  meta.epoch != targetEpoch ||
                  !targetLive);
          if (_observations.device.isConnected &&
              metaAdvanced &&
              _watchAppPrefsNeedsRefresh(meta) &&
              !_matchesFailedWatchAppPrefs(meta.revision, meta.epoch, true)) {
            unawaited(_startWatchAppPrefsFetch());
          }
        }
      }
    }
  }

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
    final snapshot = _watchAppPrefsSnapshot;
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

  WatchAppInstallMetadata get watchAppInstallMetadata =>
      _observations.watchAppInstall;
  WatchAppInstallState? get watchAppInstallState => _watchAppInstallState;
  WatchAppLocalUploadState get watchAppLocalUpload => _watchAppLocalUpload;
  bool get watchAppInstallLoading => _watchAppInstallLoading;

  Future<WatchAppInstallState?> getWatchAppInstallState({bool force = false}) {
    if (_disposed) return Future.value(null);
    _watchAppInstallRequested = true;
    if (force) {
      _clearWatchAppInstallFailure();
    }
    final meta = _observations.watchAppInstall;
    if (!force &&
        _watchAppInstallState != null &&
        _observations.device.isConnected == _loadedWatchAppInstallLive &&
        (!_observations.device.isConnected ||
            (meta.observed && !_watchAppInstallNeedsRefresh(meta)))) {
      return Future.value(_watchAppInstallState);
    }
    final existing = _inFlightWatchAppInstallFetch;
    if (existing != null && !force) return existing;
    return _startWatchAppInstallFetch();
  }

  Future<WatchAppInstallState?> _startWatchAppInstallFetch() {
    final generation = ++_watchAppInstallGeneration;
    final request = _fetchWatchAppInstallState(generation);
    if (generation == _watchAppInstallGeneration && _watchAppInstallLoading) {
      _inFlightWatchAppInstallFetch = request;
    }
    return request;
  }

  Future<WatchAppInstallState?> _fetchWatchAppInstallState(
    int generation,
  ) async {
    final targetPair = _observations.device.id;
    final targetLive = _observations.device.isConnected;
    final targetMeta = _observations.watchAppInstall;
    final targetRevision = targetMeta.observed ? targetMeta.revision : null;
    final targetEpoch = targetMeta.observed ? targetMeta.epoch : null;

    final wasLoading = _watchAppInstallLoading;
    _watchAppInstallLoading = true;
    if (!wasLoading && !_disposed) notifyListeners();
    var succeeded = false;
    try {
      if (_disposed || generation != _watchAppInstallGeneration) return null;
      final state = await _bridge.getWatchAppInstallState();
      if (_disposed || generation != _watchAppInstallGeneration) return null;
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
        if (_isSupersededByPendingInstall(effective)) {
          _loadedWatchAppInstallRevision = effective.revision;
          _loadedWatchAppInstallPair = effective.pair;
          _loadedWatchAppInstallEpoch = effective.epoch;
          _loadedWatchAppInstallLive = effective.live;
          _clearWatchAppInstallFailure();
          succeeded = true;
          return _watchAppInstallState;
        }
        _clearWatchAppInstallBaseline();
        final prevPhase = _watchAppInstallState?.phase;
        _watchAppInstallState = effective;
        _loadedWatchAppInstallRevision = effective.revision;
        _loadedWatchAppInstallPair = effective.pair;
        _loadedWatchAppInstallEpoch = effective.epoch;
        _loadedWatchAppInstallLive = effective.live;
        if (effective.live &&
            _watchAppLocalUpload.stage == WatchAppLocalUploadStage.queued) {
          _watchAppLocalUpload = const WatchAppLocalUploadState();
          _localUploadPair = null;
          _localUploadEpoch = null;
        }
        if (effective.live &&
            effective.phase == WatchAppInstallPhase.completed &&
            prevPhase != WatchAppInstallPhase.completed &&
            features.appManagement) {
          unawaited(getWatchApps(force: true));
        }
        final currentLive = _observations.device.isConnected;
        final currentMeta = _observations.watchAppInstall;
        final matchesCurrent =
            currentMeta.observed &&
            effective.revision == currentMeta.revision &&
            (currentMeta.epoch == null || effective.epoch == currentMeta.epoch);
        final matchesTarget =
            targetLive &&
            targetRevision != null &&
            effective.revision == targetRevision &&
            (targetEpoch == null || effective.epoch == targetEpoch);
        final noExpectedMeta = !currentMeta.observed && targetRevision == null;
        final isFresh =
            !currentLive ||
            (effective.live &&
                (matchesCurrent || matchesTarget || noExpectedMeta));
        if (isFresh) {
          _clearWatchAppInstallFailure();
          succeeded = true;
        } else {
          _recordWatchAppInstallFailure(targetRevision, targetEpoch, targetLive);
        }
        return effective;
      }
      _recordWatchAppInstallFailure(targetRevision, targetEpoch, targetLive);
      return _watchAppInstallState;
    } finally {
      if (generation == _watchAppInstallGeneration) {
        final currentPair = _observations.device.id;
        final pairChanged =
            currentPair.isNotEmpty && currentPair != targetPair;
        if (!succeeded && !pairChanged && !_disposed) {
          _recordWatchAppInstallFailure(targetRevision, targetEpoch, targetLive);
        }
        _inFlightWatchAppInstallFetch = null;
        _watchAppInstallLoading = false;
        if (!_disposed) {
          notifyListeners();
          final meta = _observations.watchAppInstall;
          final metaAdvanced =
              meta.observed &&
              (pairChanged ||
                  meta.revision != targetRevision ||
                  meta.epoch != targetEpoch ||
                  !targetLive);
          if (_observations.device.isConnected &&
              metaAdvanced &&
              _watchAppInstallNeedsRefresh(meta) &&
              !_matchesFailedWatchAppInstall(meta.revision, meta.epoch, true)) {
            unawaited(_startWatchAppInstallFetch());
          }
        }
      }
    }
  }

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

  bool _isUploadActive(int uploadGen, String pairId, String epoch) {
    if (_disposed || _localUploadCancelled || uploadGen != _localUploadGeneration) {
      return false;
    }
    final active = _activeAppInstallerSession();
    return active != null && active.pair == pairId && active.epoch == epoch;
  }

  void _setLocalUploadState(WatchAppLocalUploadState next) {
    if (_disposed || _watchAppLocalUpload == next) return;
    _watchAppLocalUpload = next;
    notifyListeners();
  }

  Future<({String status, String? requestId, String? errorCode, String? detail})>
  installWatchAppPackage(PickedWatchAppPackage package) async {
    Future<void> deleteTempIfOwned() async {
      if (!package.isTemporaryFile) return;
      try {
        final f = File(package.path);
        if (await f.exists()) {
          await f.delete();
        }
      } catch (_) {
        // Best-effort cleanup of Android picker temp file.
      }
    }

    if (_disposed || !features.appInstaller || !_observations.device.isConnected) {
      await deleteTempIfOwned();
      return (
        status: 'UNAVAILABLE',
        requestId: null,
        errorCode: null,
        detail: null,
      );
    }
    if (_watchAppLocalUpload.isBusy ||
        _watchAppLocalUpload.stage == WatchAppLocalUploadStage.queued ||
        (_watchAppInstallState?.live == true &&
            _watchAppInstallState!.phase.isActive)) {
      await deleteTempIfOwned();
      return (
        status: 'BUSY',
        requestId: null,
        errorCode: 'INSTALL_IN_PROGRESS',
        detail: null,
      );
    }
    final session = _activeAppInstallerSession();
    if (session == null) {
      await deleteTempIfOwned();
      return (
        status: 'UNAVAILABLE',
        requestId: null,
        errorCode: null,
        detail: null,
      );
    }

    final uploadGen = ++_localUploadGeneration;
    _localUploadCancelled = false;
    _localUploadPair = session.pair;
    _localUploadEpoch = session.epoch;
    _watchAppInstallRequested = true;
    final priorState = _watchAppInstallState;
    final priorMeta = _observations.watchAppInstall;
    if (priorState != null && priorState.phase.isTerminal) {
      _watchAppInstallBaselineRevision = priorState.revision;
      _watchAppInstallBaselineInstallId = priorState.installId;
      _watchAppInstallBaselineEpoch = priorState.epoch;
      _watchAppInstallState = null;
    } else if (priorMeta.observed && priorMeta.phase?.isTerminal == true) {
      _watchAppInstallBaselineRevision = priorMeta.revision;
      _watchAppInstallBaselineInstallId = priorMeta.installId;
      _watchAppInstallBaselineEpoch = priorMeta.epoch ?? session.epoch;
    } else {
      _clearWatchAppInstallBaseline();
    }
    String? uploadId;
    var queued = false;
    final chunkBuf = Uint8List(_uploadChunkBytes);

    try {
      final file = File(package.path);
      final actualLength = await file.length();
      if (!_isUploadActive(uploadGen, session.pair, session.epoch)) {
        return (
          status: 'CANCELLED',
          requestId: null,
          errorCode: null,
          detail: null,
        );
      }
      if (actualLength < 1 || actualLength > 128 * 1024 * 1024) {
        _setLocalUploadState(
          WatchAppLocalUploadState(
            stage: WatchAppLocalUploadStage.failed,
            fileName: package.name,
            totalBytes: actualLength,
            errorCode: 'INVALID_SIZE',
          ),
        );
        return (
          status: 'REJECTED',
          requestId: null,
          errorCode: 'INVALID_SIZE',
          detail: null,
        );
      }

      // Paint "Preparing package..." before any file/FFI I/O.
      _setLocalUploadState(
        WatchAppLocalUploadState(
          stage: WatchAppLocalUploadStage.preparing,
          fileName: package.name,
          bytesSent: 0,
          totalBytes: actualLength,
        ),
      );
      await Future<void>.delayed(Duration.zero);
      if (!_isUploadActive(uploadGen, session.pair, session.epoch)) {
        return (
          status: 'CANCELLED',
          requestId: null,
          errorCode: null,
          detail: null,
        );
      }

      // Desktop fast-path ONLY for packages <= 4 MiB so UI isolate never stalls.
      final useDesktopFastPath =
          _bridge.platform != CompanionPlatform.android &&
          !package.isTemporaryFile &&
          actualLength <= desktopFastPathMaxBytes;
      if (useDesktopFastPath) {
        final receipt = await _bridge.installWatchAppFromPath(
          pairId: session.pair,
          epoch: session.epoch,
          filePath: package.path,
        );
        if (!_isUploadActive(uploadGen, session.pair, session.epoch)) {
          if (receipt.status == 'QUEUED') {
            queued = true;
            if (!_disposed && _localUploadCancelled) {
              final current = _activeAppInstallerSession();
              if (current != null &&
                  current.pair == session.pair &&
                  current.epoch == session.epoch) {
                unawaited(
                  _bridge.cancelWatchAppInstall(
                    pairId: session.pair,
                    epoch: session.epoch,
                  ),
                );
              }
            }
          }
          return (
            status: 'CANCELLED',
            requestId: null,
            errorCode: null,
            detail: null,
          );
        }
        if (receipt.status == 'QUEUED' || receipt.status == 'UNKNOWN') {
          queued = true;
          _setLocalUploadState(
            WatchAppLocalUploadState(
              stage: WatchAppLocalUploadStage.queued,
              fileName: package.name,
              bytesSent: actualLength,
              totalBytes: actualLength,
              uploadId: receipt.uploadId,
              requestId: receipt.requestId,
            ),
          );
          unawaited(getWatchAppInstallState(force: true));
        } else {
          _setLocalUploadState(
            WatchAppLocalUploadState(
              stage: WatchAppLocalUploadStage.failed,
              fileName: package.name,
              totalBytes: actualLength,
              errorCode: receipt.errorCode ?? receipt.status,
              detail: receipt.detail,
            ),
          );
        }
        return (
          status: receipt.status,
          requestId: receipt.requestId,
          errorCode: receipt.errorCode,
          detail: receipt.detail,
        );
      }

      // Streaming 64 KiB chunked upload path (always on Android; Desktop > 4 MiB).
      var digest = package.sha256;
      if (digest == null) {
        final sink = _SingleDigestSink();
        final conv = sha256.startChunkedConversion(sink);
        var hashedBytes = 0;
        await for (final piece in file.openRead()) {
          if (!_isUploadActive(uploadGen, session.pair, session.epoch)) {
            conv.close();
            return (
              status: 'CANCELLED',
              requestId: null,
              errorCode: null,
              detail: null,
            );
          }
          hashedBytes += piece.length;
          if (hashedBytes > 128 * 1024 * 1024) {
            conv.close();
            _setLocalUploadState(
              WatchAppLocalUploadState(
                stage: WatchAppLocalUploadStage.failed,
                fileName: package.name,
                totalBytes: actualLength,
                errorCode: 'INVALID_SIZE',
              ),
            );
            return (
              status: 'REJECTED',
              requestId: null,
              errorCode: 'INVALID_SIZE',
              detail: null,
            );
          }
          conv.add(piece);
        }
        conv.close();
        if (hashedBytes != actualLength || sink.digest == null) {
          _setLocalUploadState(
            WatchAppLocalUploadState(
              stage: WatchAppLocalUploadStage.failed,
              fileName: package.name,
              totalBytes: actualLength,
              errorCode: 'READ_FAILED',
            ),
          );
          return (
            status: 'REJECTED',
            requestId: null,
            errorCode: 'READ_FAILED',
            detail: null,
          );
        }
        digest = sink.digest.toString();
      }

      final start = await _bridge.beginWatchAppUpload(
        pairId: session.pair,
        epoch: session.epoch,
        totalBytes: actualLength,
        sha256: digest,
      );
      if (!_isUploadActive(uploadGen, session.pair, session.epoch)) {
        if (start.uploadId != null) {
          await _bridge.cancelWatchAppUpload(start.uploadId!);
        }
        return (
          status: 'CANCELLED',
          requestId: null,
          errorCode: null,
          detail: null,
        );
      }
      if (start.status != 'UPLOADING' || start.uploadId == null) {
        _setLocalUploadState(
          WatchAppLocalUploadState(
            stage: WatchAppLocalUploadStage.failed,
            fileName: package.name,
            totalBytes: actualLength,
            errorCode: start.errorCode ?? start.status,
            detail: start.detail,
          ),
        );
        return (
          status: start.status,
          requestId: null,
          errorCode: start.errorCode,
          detail: start.detail,
        );
      }

      uploadId = start.uploadId!;
      _activeLocalUploadId = uploadId;
      _setLocalUploadState(
        WatchAppLocalUploadState(
          stage: WatchAppLocalUploadStage.uploading,
          fileName: package.name,
          bytesSent: 0,
          totalBytes: actualLength,
          uploadId: uploadId,
        ),
      );

      var byteOffset = 0;
      var filled = 0;
      var lastReportedOffset = 0;

      Future<({String status, String? errorCode, String? detail})?> sendSlice(
        Uint8List slice,
      ) async {
        final resp = await _bridge.appendWatchAppUpload(
          pairId: session.pair,
          epoch: session.epoch,
          uploadId: uploadId!,
          byteOffset: byteOffset,
          chunk: slice,
        );
        if (!_isUploadActive(uploadGen, session.pair, session.epoch)) {
          return (status: 'CANCELLED', errorCode: null, detail: null);
        }
        final expectedEnd = byteOffset + slice.length;
        if (resp.status != 'UPLOADING' || resp.byteOffset != expectedEnd) {
          return (
            status: resp.status == 'UPLOADING' ? 'REJECTED' : resp.status,
            errorCode: resp.errorCode ?? 'UPLOAD_FAILED',
            detail: resp.detail,
          );
        }
        byteOffset = expectedEnd;
        if (byteOffset == actualLength ||
            byteOffset - lastReportedOffset >= 256 * 1024) {
          lastReportedOffset = byteOffset;
          _setLocalUploadState(
            WatchAppLocalUploadState(
              stage: WatchAppLocalUploadStage.uploading,
              fileName: package.name,
              bytesSent: byteOffset,
              totalBytes: actualLength,
              uploadId: uploadId,
            ),
          );
        }
        return null;
      }

      await for (final rawChunk in file.openRead()) {
        if (!_isUploadActive(uploadGen, session.pair, session.epoch)) {
          return (
            status: 'CANCELLED',
            requestId: null,
            errorCode: null,
            detail: null,
          );
        }
        var pos = 0;
        while (pos < rawChunk.length) {
          final take = (rawChunk.length - pos).clamp(
            0,
            _uploadChunkBytes - filled,
          );
          chunkBuf.setRange(filled, filled + take, rawChunk, pos);
          filled += take;
          pos += take;
          if (filled == _uploadChunkBytes) {
            final slice = Uint8List.fromList(chunkBuf);
            filled = 0;
            final failure = await sendSlice(slice);
            if (failure != null) {
              if (failure.status != 'CANCELLED') {
                _setLocalUploadState(
                  WatchAppLocalUploadState(
                    stage: WatchAppLocalUploadStage.failed,
                    fileName: package.name,
                    bytesSent: byteOffset,
                    totalBytes: actualLength,
                    errorCode: failure.errorCode,
                    detail: failure.detail,
                  ),
                );
              }
              return (
                status: failure.status,
                requestId: null,
                errorCode: failure.errorCode,
                detail: failure.detail,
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
        final failure = await sendSlice(slice);
        if (failure != null) {
          if (failure.status != 'CANCELLED') {
            _setLocalUploadState(
              WatchAppLocalUploadState(
                stage: WatchAppLocalUploadStage.failed,
                fileName: package.name,
                bytesSent: byteOffset,
                totalBytes: actualLength,
                errorCode: failure.errorCode,
                detail: failure.detail,
              ),
            );
          }
          return (
            status: failure.status,
            requestId: null,
            errorCode: failure.errorCode,
            detail: failure.detail,
          );
        }
      }

      if (byteOffset != actualLength) {
        _setLocalUploadState(
          WatchAppLocalUploadState(
            stage: WatchAppLocalUploadStage.failed,
            fileName: package.name,
            bytesSent: byteOffset,
            totalBytes: actualLength,
            errorCode: 'INCOMPLETE_UPLOAD',
          ),
        );
        return (
          status: 'REJECTED',
          requestId: null,
          errorCode: 'INCOMPLETE_UPLOAD',
          detail: null,
        );
      }

      _setLocalUploadState(
        WatchAppLocalUploadState(
          stage: WatchAppLocalUploadStage.finalizing,
          fileName: package.name,
          bytesSent: actualLength,
          totalBytes: actualLength,
          uploadId: uploadId,
        ),
      );
      final finish = await _bridge.finishWatchAppUpload(
        pairId: session.pair,
        epoch: session.epoch,
        uploadId: uploadId,
        sha256: digest,
      );
      if (!_isUploadActive(uploadGen, session.pair, session.epoch)) {
        if (finish.status == 'QUEUED') {
          queued = true;
          if (!_disposed && _localUploadCancelled) {
            final current = _activeAppInstallerSession();
            if (current != null &&
                current.pair == session.pair &&
                current.epoch == session.epoch) {
              unawaited(
                _bridge.cancelWatchAppInstall(
                  pairId: session.pair,
                  epoch: session.epoch,
                ),
              );
            }
          }
        }
        return (
          status: 'CANCELLED',
          requestId: null,
          errorCode: null,
          detail: null,
        );
      }
      if (finish.status == 'QUEUED' || finish.status == 'UNKNOWN') {
        queued = true;
        _setLocalUploadState(
          WatchAppLocalUploadState(
            stage: WatchAppLocalUploadStage.queued,
            fileName: package.name,
            bytesSent: actualLength,
            totalBytes: actualLength,
            uploadId: finish.uploadId ?? uploadId,
            requestId: finish.requestId,
            bundleId: finish.bundleId,
            displayName: finish.displayName,
            shortVersion: finish.shortVersion,
            profileUdidStatus: finish.profileUdidStatus,
          ),
        );
        unawaited(getWatchAppInstallState(force: true));
      } else {
        _setLocalUploadState(
          WatchAppLocalUploadState(
            stage: WatchAppLocalUploadStage.failed,
            fileName: package.name,
            bytesSent: actualLength,
            totalBytes: actualLength,
            errorCode: finish.errorCode ?? finish.status,
            detail: finish.detail,
          ),
        );
      }
      return (
        status: finish.status,
        requestId: finish.requestId,
        errorCode: finish.errorCode,
        detail: finish.detail,
      );
    } on FileSystemException catch (e) {
      if (!_isUploadActive(uploadGen, session.pair, session.epoch)) {
        return (
          status: 'CANCELLED',
          requestId: null,
          errorCode: null,
          detail: null,
        );
      }
      _setLocalUploadState(
        WatchAppLocalUploadState(
          stage: WatchAppLocalUploadStage.failed,
          fileName: package.name,
          totalBytes: package.totalBytes,
          errorCode: 'FILE_READ_ERROR',
          detail: e.message,
        ),
      );
      return (
        status: 'REJECTED',
        requestId: null,
        errorCode: 'FILE_READ_ERROR',
        detail: e.message,
      );
    } finally {
      chunkBuf.fillRange(0, chunkBuf.length, 0);
      if (_activeLocalUploadId == uploadId) {
        _activeLocalUploadId = null;
      }
      if (uploadId != null && !queued) {
        await _bridge.cancelWatchAppUpload(uploadId);
      }
      await deleteTempIfOwned();
    }
  }

  Future<({String status, String? requestId})> cancelWatchAppInstall() async {
    if (_disposed) return (status: 'UNAVAILABLE', requestId: null);
    if (_watchAppLocalUpload.isBusy) {
      _localUploadGeneration++;
      _localUploadCancelled = true;
      final activeId = _activeLocalUploadId;
      _activeLocalUploadId = null;
      if (activeId != null) {
        await _bridge.cancelWatchAppUpload(activeId);
      }
      _setLocalUploadState(
        WatchAppLocalUploadState(
          stage: WatchAppLocalUploadStage.cancelled,
          fileName: _watchAppLocalUpload.fileName,
          bytesSent: _watchAppLocalUpload.bytesSent,
          totalBytes: _watchAppLocalUpload.totalBytes,
        ),
      );
      return (status: 'CANCELLED', requestId: null);
    }
    if (!_observations.device.isConnected) {
      return (status: 'UNAVAILABLE', requestId: null);
    }
    final session = _activeAppInstallerSession();
    if (session == null) {
      return (status: 'UNAVAILABLE', requestId: null);
    }
    final res = await _bridge.cancelWatchAppInstall(
      pairId: session.pair,
      epoch: session.epoch,
    );
    if (!_disposed &&
        _watchAppLocalUpload.stage == WatchAppLocalUploadStage.queued &&
        (res.status == 'QUEUED' || res.status == 'CANCELLED')) {
      _setLocalUploadState(
        WatchAppLocalUploadState(
          stage: WatchAppLocalUploadStage.cancelled,
          fileName: _watchAppLocalUpload.fileName,
          bytesSent: _watchAppLocalUpload.bytesSent,
          totalBytes: _watchAppLocalUpload.totalBytes,
        ),
      );
    }
    return res;
  }

  WatchProfilesMetadata get watchProfilesMetadata =>
      _observations.watchProfiles;
  WatchProfilesSnapshot? get watchProfilesSnapshot => _watchProfilesSnapshot;
  bool get watchProfilesLoading => _watchProfilesLoading;

  Future<WatchProfilesSnapshot?> getWatchProfiles({bool force = false}) {
    if (_disposed) return Future.value(null);
    _watchProfilesRequested = true;
    if (force) {
      _clearWatchProfilesFailure();
    }
    final meta = _observations.watchProfiles;
    if (!force &&
        _watchProfilesSnapshot != null &&
        _observations.device.isConnected == _loadedWatchProfilesLive &&
        (!_observations.device.isConnected ||
            (meta.observed && !_watchProfilesNeedsRefresh(meta)))) {
      return Future.value(_watchProfilesSnapshot);
    }
    final existing = _inFlightWatchProfilesFetch;
    if (existing != null && !force) return existing;
    return _startWatchProfilesFetch();
  }

  Future<WatchProfilesSnapshot?> _startWatchProfilesFetch() {
    final generation = ++_watchProfilesGeneration;
    final request = _fetchWatchProfiles(generation);
    if (generation == _watchProfilesGeneration && _watchProfilesLoading) {
      _inFlightWatchProfilesFetch = request;
    }
    return request;
  }

  Future<WatchProfilesSnapshot?> _fetchWatchProfiles(int generation) async {
    final targetPair = _observations.device.id;
    final targetLive = _observations.device.isConnected;
    final targetMeta = _observations.watchProfiles;
    final targetRevision = targetMeta.observed ? targetMeta.revision : null;
    final targetEpoch = targetMeta.observed ? targetMeta.epoch : null;

    final wasLoading = _watchProfilesLoading;
    _watchProfilesLoading = true;
    if (!wasLoading && !_disposed) notifyListeners();
    var succeeded = false;
    try {
      if (_disposed || generation != _watchProfilesGeneration) return null;
      final snapshot = await _bridge.getWatchProfiles();
      if (_disposed || generation != _watchProfilesGeneration) return null;
      final currentPair = _observations.device.id;
      if (currentPair.isNotEmpty &&
          snapshot != null &&
          snapshot.pair != currentPair) {
        return null;
      }
      if (snapshot != null) {
        final effective = _observations.device.isConnected
            ? snapshot
            : snapshot.asOfflineReadOnly();
        _watchProfilesSnapshot = effective;
        _loadedWatchProfilesRevision = effective.revision;
        _loadedWatchProfilesPair = effective.pair;
        _loadedWatchProfilesEpoch = effective.epoch;
        _loadedWatchProfilesLive = effective.live;
        final currentLive = _observations.device.isConnected;
        final currentMeta = _observations.watchProfiles;
        final matchesCurrent =
            currentMeta.observed &&
            effective.revision == currentMeta.revision &&
            (currentMeta.epoch == null || effective.epoch == currentMeta.epoch);
        final matchesTarget =
            targetLive &&
            targetRevision != null &&
            effective.revision == targetRevision &&
            (targetEpoch == null || effective.epoch == targetEpoch);
        final noExpectedMeta = !currentMeta.observed && targetRevision == null;
        final isFresh =
            !currentLive ||
            (effective.live &&
                (matchesCurrent || matchesTarget || noExpectedMeta));
        if (isFresh) {
          _clearWatchProfilesFailure();
          succeeded = true;
        } else {
          _recordWatchProfilesFailure(targetRevision, targetEpoch, targetLive);
        }
        return effective;
      }
      _recordWatchProfilesFailure(targetRevision, targetEpoch, targetLive);
      return _watchProfilesSnapshot;
    } finally {
      if (generation == _watchProfilesGeneration) {
        final currentPair = _observations.device.id;
        final pairChanged =
            currentPair.isNotEmpty && currentPair != targetPair;
        if (!succeeded && !pairChanged && !_disposed) {
          _recordWatchProfilesFailure(targetRevision, targetEpoch, targetLive);
        }
        _inFlightWatchProfilesFetch = null;
        _watchProfilesLoading = false;
        if (!_disposed) {
          notifyListeners();
          final meta = _observations.watchProfiles;
          final metaAdvanced =
              meta.observed &&
              (pairChanged ||
                  meta.revision != targetRevision ||
                  meta.epoch != targetEpoch ||
                  !targetLive);
          if (_observations.device.isConnected &&
              metaAdvanced &&
              _watchProfilesNeedsRefresh(meta) &&
              !_matchesFailedWatchProfiles(meta.revision, meta.epoch, true)) {
            unawaited(_startWatchProfilesFetch());
          }
        }
      }
    }
  }

  Future<({String status, String? requestId})> refreshWatchProfiles() {
    if (_disposed || !features.appInstaller || !_observations.device.isConnected) {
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
    if (_disposed || !features.appInstaller || !_observations.device.isConnected) {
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
    if (_disposed || !features.appInstaller || !_observations.device.isConnected) {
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

  WatchConnectivityMetadata get watchConnectivityMetadata =>
      _observations.watchConnectivity;
  WatchConnectivityState? get watchConnectivityState => _watchConnectivityState;
  bool get watchConnectivityLoading => _watchConnectivityLoading;
  CompanionPlatform get companionPlatform => _bridge.platform;

  String? _activeWatchConnectivityPairId() {
    final pair =
        _observations.watchConnectivity.pair ??
        _bridge.sessionPairId ??
        (_observations.device.id.isNotEmpty ? _observations.device.id : null) ??
        _watchConnectivityState?.pair;
    return pair != null && WatchConnectivityState.isValidUuid(pair)
        ? pair
        : null;
  }

  Future<WatchConnectivityState?> getWatchConnectivityState({
    bool force = false,
  }) {
    if (_disposed) return Future.value(null);
    _watchConnectivityRequested = true;
    if (force) {
      _clearWatchConnectivityFailure();
    }
    final meta = _observations.watchConnectivity;
    if (!force &&
        _watchConnectivityState != null &&
        _observations.device.isConnected == _loadedWatchConnectivityLive &&
        !_watchConnectivityNeedsRefresh(meta)) {
      return Future.value(_watchConnectivityState);
    }
    final existing = _inFlightWatchConnectivityFetch;
    if (existing != null && !force) return existing;
    return _startWatchConnectivityFetch();
  }

  Future<WatchConnectivityState?> _startWatchConnectivityFetch() {
    final generation = ++_watchConnectivityGeneration;
    final request = _fetchWatchConnectivityState(generation);
    if (generation == _watchConnectivityGeneration &&
        _watchConnectivityLoading) {
      _inFlightWatchConnectivityFetch = request;
    }
    return request;
  }

  Future<WatchConnectivityState?> _fetchWatchConnectivityState(
    int generation,
  ) async {
    final targetLive = _observations.device.isConnected;
    final targetMeta = _observations.watchConnectivity;
    final targetRevision = targetMeta.observed ? targetMeta.revision : null;
    final targetEpoch = targetMeta.observed ? targetMeta.epoch : null;

    final wasLoading = _watchConnectivityLoading;
    _watchConnectivityLoading = true;
    if (!wasLoading && !_disposed) notifyListeners();
    var succeeded = false;
    try {
      if (_disposed || generation != _watchConnectivityGeneration) return null;
      final state = await _bridge.getWatchConnectivityState();
      if (_disposed || generation != _watchConnectivityGeneration) return null;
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
        _watchConnectivityState = effective;
        _loadedWatchConnectivityRevision = effective.revision;
        _loadedWatchConnectivityBindingCount = effective.bindings.length;
        _loadedWatchConnectivityPendingCount = effective.pendingCallers.length;
        _loadedWatchConnectivityPair = effective.pair;
        _loadedWatchConnectivityEpoch = effective.epoch;
        _loadedWatchConnectivityLive = effective.live;
        _clearWatchConnectivityFailure();
        succeeded = true;
        return effective;
      }
      _recordWatchConnectivityFailure(targetRevision, targetEpoch, targetLive);
      return _watchConnectivityState;
    } finally {
      if (generation == _watchConnectivityGeneration) {
        if (!succeeded && !_disposed) {
          _recordWatchConnectivityFailure(
            targetRevision,
            targetEpoch,
            targetLive,
          );
        }
        _inFlightWatchConnectivityFetch = null;
        _watchConnectivityLoading = false;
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
    if (_disposed || !features.watchConnectivity) {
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
    if (_disposed || !features.watchConnectivity) {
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
    if (_disposed || !features.watchConnectivity) {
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

final class _SingleDigestSink implements Sink<Digest> {
  Digest? digest;

  @override
  void add(Digest data) {
    digest = data;
  }

  @override
  void close() {}
}
