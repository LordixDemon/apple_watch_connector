import 'dart:async';
import 'dart:convert';
import '../controllers/watch_observation_controller.dart';
import '../controllers/native_pigment_sync_controller.dart';
import '../controllers/native_monogram_sync_controller.dart';
import 'package:flutter/foundation.dart';
import '../models/watch_app_catalog.dart';
import '../models/watch_app_preferences.dart';
import '../models/watch_device.dart';
import '../models/watch_face.dart';
import '../models/watch_features.dart';
import '../models/watch_storage.dart';
import '../controllers/face_library_controller.dart';
import '../controllers/native_face_controller.dart';
import '../controllers/native_face_autosave_controller.dart';
import '../services/bridge_observation.dart';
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

  void _changed() {
    if (_disposed) return;
    _syncCachedFaceCollection();
    _syncCachedHealthDashboard();
    _syncNotificationCatalog();
    _syncWatchAppsState();
    _syncWatchStorageState();
    _syncWatchAppPrefsState();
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
