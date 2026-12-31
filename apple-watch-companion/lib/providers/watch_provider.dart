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
import '../models/weather_city.dart';
import '../controllers/face_library_controller.dart';
import '../controllers/native_face_controller.dart';
import '../controllers/native_face_autosave_controller.dart';
import '../services/activity_widget_service.dart';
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
part 'watch_provider_caches.dart';
part 'watch_provider_connectivity.dart';
part 'watch_provider_install.dart';
part 'watch_provider_notifications.dart';
part 'watch_provider_profiles.dart';
part 'watch_provider_wallet.dart';

class WatchProvider extends _WatchProviderBase
    with
        _WatchProviderNotificationsMixin,
        _WatchProviderAccountMixin,
        _WatchProviderAppsMixin,
        _WatchProviderInstallMixin,
        _WatchProviderProfilesMixin,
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
  List<WeatherCity> _weatherCities = const [];

  static const int desktopFastPathMaxBytes = 4 * 1024 * 1024;
  static const int _uploadChunkBytes = 65536;

  @override
  final WatchObservationController _observations;
  WatchDevice get _device => _observations.device;
  bool _isLoading = false;

  WatchProvider({
    required SettingsStorage storage,
    required WatchBridgeService bridge,
    WatchFaceApiService? apiService,
    bool? ownsApiService,
  }) : _storage = storage,
       _bridge = bridge,
       _observations = WatchObservationController(bridge: bridge) {
    _weatherCities = storage.loadWeatherCities();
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
    if (_cachedHealthDashboard != null &&
        _observations.healthDashboard == null) {
      unawaited(
        ActivityWidgetService.update(
          _cachedHealthDashboard!,
          allowOlder: false,
        ),
      );
    }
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
      unawaited(ActivityWidgetService.clear());
    }
    final raw = _observations.rawHealthDashboardJson;
    final live = _observations.healthDashboard;
    if (raw != null &&
        live != null &&
        currentPair.isNotEmpty &&
        raw != _lastSavedHealthDashboardJson) {
      _lastSavedHealthDashboardJson = raw;
      final envelope = HealthDashboard.encodeCacheEnvelope(
        pairId: currentPair,
        rawDashboardJson: raw,
        observedAtMs: live.generatedAtMs,
        productType: live.product,
      );
      ({String pairId, HealthDashboard dashboard})? decoded;
      if (envelope != null) {
        decoded = HealthDashboard.decodeCacheEnvelope(envelope);
        if (decoded != null) {
          _cachedHealthPairId = decoded.pairId;
          _cachedHealthDashboard = decoded.dashboard;
        }
        unawaited(_storage.saveCachedHealthDashboard(envelope));
      }
      unawaited(
        ActivityWidgetService.update(
          decoded?.dashboard ?? live,
          allowOlder: true,
        ),
      );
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
  Future<bool> openWatchUnlockPrompt(String action) =>
      _bridge.openWatchUnlockPrompt(action);
  Future<Map<String, dynamic>> getWatchUnlockStatus() =>
      _bridge.getWatchUnlockStatus();
  Future<bool> disableWatchUnlock() => _bridge.disableWatchUnlock();
  Future<String> startUnlockWatchWithPhone() =>
      _bridge.startUnlockWatchWithPhone();
  Future<bool> stopUnlockWatchWithPhone() => _bridge.stopUnlockWatchWithPhone();
  Future<bool> setUnlockWatchWhenWorn(bool value) =>
      _bridge.setUnlockWatchWhenWorn(value);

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
  List<WeatherCity> get weatherCities => _weatherCities;

  Future<void> saveWeatherCities(List<WeatherCity> cities) async {
    final sanitized = WeatherCity.sanitizeList(cities);
    await _storage.saveWeatherCities(sanitized);
    _weatherCities = sanitized;
    if (!_disposed) notifyListeners();
  }

  Future<({String status, String? requestId})> syncWeatherCities(
    List<WeatherCity> cities,
  ) async {
    await saveWeatherCities(cities);
    return _bridge.setWeatherCities(_weatherCities);
  }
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
    unawaited(ActivityWidgetService.clear());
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
        unawaited(ActivityWidgetService.clear());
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
