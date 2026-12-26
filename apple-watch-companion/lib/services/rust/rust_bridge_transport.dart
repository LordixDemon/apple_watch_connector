import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';
import '../bridge_observation.dart';
import '../bridge_transport.dart';
import '../../l10n/strings.dart';
import '../../models/native_watch_settings.dart';
import '../../models/watch_app_catalog.dart';
import '../../models/watch_app_install.dart';
import '../../models/watch_app_preferences.dart';
import '../../models/watch_connectivity.dart';
import '../../models/watch_storage.dart';
import 'rust_core_api.dart';

/// Projects observed Rust facts into the same contract used by Android Binder.
/// No native device UUID is a persisted pairing, and no BLE callback is IDS.
final class RustBridgeTransport implements OwnedBridgeTransport {
  static const Map<String, String> _watchNotificationSettingWireNames = {
    'notificationIndicator': 'NOTIFICATION_INDICATOR',
    'showSummaryWhenLocked': 'NOTIFICATION_SHOW_PREVIEWS',
    'tapToShowFullNotification': 'NOTIFICATION_PRIVACY',
    'coverToMute': 'COVER_TO_MUTE',
  };
  static final RegExp _sectionIdPattern = RegExp(r'^[A-Za-z0-9._-]{1,256}$');
  static final RegExp _uuidPattern = RegExp(
    r'^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$',
  );
  static final RegExp _sha256Pattern = RegExp(r'^[0-9a-f]{64}$');
  static const Set<String> _validOperationStatuses = {
    'HAL_ACCEPTED',
    'IDS_QUEUED',
    'APP_ACK_RECEIVED',
    'APP_RESPONSE_RECEIVED',
    'REJECTED',
    'EXPIRED',
    'FAILED',
    'UNKNOWN',
    'NATIVE_FACE_APPLIED',
    'HAL_CONSUMED',
  };
  static final RegExp _controlCharsPattern = RegExp(r'[\x00-\x1f\x7f-\x9f]');
  static final RegExp _multilineControlCharsPattern = RegExp(
    r'[\x00-\x09\x0b-\x1f\x7f-\x9f]',
  );
  static const String _defaultTestSectionId =
      'dev.applewatchandroid.companion.apple_watch_companion';
  static const String _defaultTestSectionName = 'Watch Companion';
  static const String _defaultTestTitle = 'Test Notification';
  static const String _defaultTestMessage = 'Apple Watch Companion test alert';

  final CoreApi _api;
  late final StreamController<dynamic> _events;
  Timer? _poll;
  bool _closed = false;
  bool _hasPublished = false;
  bool _initialConnectionChecked = false;
  bool _operationalIdsAvailable = false;
  int _epoch = -1;
  int _lastOperationSeq = 0;
  final Map<String, String> _discoveredIds = {};
  (String, String, int)? _faceCacheKey;
  List<Map<String, dynamic>>? _cachedFaceRows;
  Uint8List? _cachedFaceCatalog;
  bool? _cachedFaceCatalogComplete;
  List<Object?>? _cachedFaceOrder;
  (String, String?, int, bool)? _watchAppsCacheKey;
  Map<String, dynamic>? _cachedWatchAppsResponse;
  int? _lastWatchAppsSeq;
  String? _lastWatchAppsPair;
  String? _lastWatchAppsEpoch;
  (String, String?, int, bool)? _watchStorageCacheKey;
  Map<String, dynamic>? _cachedWatchStorageResponse;
  int? _lastWatchStorageSeq;
  String? _lastWatchStoragePair;
  String? _lastWatchStorageEpoch;
  (String, String?, int, bool)? _watchAppPrefsCacheKey;
  Map<String, dynamic>? _cachedWatchAppPrefsResponse;
  int? _lastWatchAppPrefsSeq;
  String? _lastWatchAppPrefsPair;
  String? _lastWatchAppPrefsEpoch;
  (String, String?, int, bool)? _watchAppInstallCacheKey;
  Map<String, dynamic>? _cachedWatchAppInstallResponse;
  int? _lastWatchAppInstallSeq;
  String? _lastWatchAppInstallPair;
  String? _lastWatchAppInstallEpoch;
  (String, String?, int, bool)? _watchProfilesCacheKey;
  Map<String, dynamic>? _cachedWatchProfilesResponse;
  int? _lastWatchProfilesSeq;
  String? _lastWatchProfilesPair;
  String? _lastWatchProfilesEpoch;
  (String, String?, int, bool)? _watchConnectivityCacheKey;
  Map<String, dynamic>? _cachedWatchConnectivityResponse;
  int? _lastWatchConnectivitySeq;
  String? _lastWatchConnectivityPair;
  String? _lastWatchConnectivityEpoch;
  Map<String, dynamic> _connection = const {};
  final Duration? pollInterval;

  void _clearFaceCache() {
    _faceCacheKey = null;
    _cachedFaceRows = null;
    _cachedFaceCatalog = null;
    _cachedFaceCatalogComplete = null;
    _cachedFaceOrder = null;
  }

  void _clearWatchAppsCache() {
    _watchAppsCacheKey = null;
    _cachedWatchAppsResponse = null;
  }

  void _clearWatchStorageCache() {
    _watchStorageCacheKey = null;
    _cachedWatchStorageResponse = null;
  }

  void _clearWatchAppPrefsCache() {
    _watchAppPrefsCacheKey = null;
    _cachedWatchAppPrefsResponse = null;
  }

  void _clearWatchAppInstallCache() {
    _watchAppInstallCacheKey = null;
    _cachedWatchAppInstallResponse = null;
  }

  void _clearWatchProfilesCache() {
    _watchProfilesCacheKey = null;
    _cachedWatchProfilesResponse = null;
  }

  void _clearWatchConnectivityCache() {
    _watchConnectivityCacheKey = null;
    _cachedWatchConnectivityResponse = null;
  }

  void _resetAllCachesAndSeqs() {
    _clearFaceCache();
    _clearWatchAppsCache();
    _lastWatchAppsSeq = null;
    _lastWatchAppsPair = null;
    _lastWatchAppsEpoch = null;
    _clearWatchStorageCache();
    _lastWatchStorageSeq = null;
    _lastWatchStoragePair = null;
    _lastWatchStorageEpoch = null;
    _clearWatchAppPrefsCache();
    _lastWatchAppPrefsSeq = null;
    _lastWatchAppPrefsPair = null;
    _lastWatchAppPrefsEpoch = null;
    _clearWatchAppInstallCache();
    _lastWatchAppInstallSeq = null;
    _lastWatchAppInstallPair = null;
    _lastWatchAppInstallEpoch = null;
    _clearWatchProfilesCache();
    _lastWatchProfilesSeq = null;
    _lastWatchProfilesPair = null;
    _lastWatchProfilesEpoch = null;
    _clearWatchConnectivityCache();
    _lastWatchConnectivitySeq = null;
    _lastWatchConnectivityPair = null;
    _lastWatchConnectivityEpoch = null;
  }

  RustBridgeTransport(
    this._api, {
    this.pollInterval = const Duration(milliseconds: 250),
  }) {
    _events = StreamController<dynamic>.broadcast(
      onListen: () {
        _hasPublished = false;
        refresh();
        final interval = pollInterval;
        if (interval != null) {
          _poll = Timer.periodic(interval, (_) => refresh());
        }
      },
      onCancel: () {
        _poll?.cancel();
        _poll = null;
      },
    );
  }
  @override
  Stream<dynamic> get events => _events.stream;

  void refresh() {
    if (_closed) return;
    try {
      final snapshot = _api.command({'method': 'snapshot'});
      if (snapshot['apiVersion'] != 1) {
        throw StateError('Unsupported Rust core API');
      }
      final capabilities = snapshot['capabilities'] is Map
          ? snapshot['capabilities'] as Map
          : const {};
      final phase = snapshot['phase'] is String
          ? snapshot['phase'] as String
          : 'IDLE';
      final adapter = snapshot['adapterState'] is String
          ? snapshot['adapterState'] as String
          : 'UNKNOWN';
      final epoch = snapshot['epoch'] is int ? snapshot['epoch'] as int : 0;
      if (epoch != _epoch) {
        _epoch = epoch;
        _lastOperationSeq = 0;
        _resetAllCachesAndSeqs();
      }
      final watches = <Map<String, dynamic>>[];
      Map? selected;
      _discoveredIds.clear();
      final rawDevices = snapshot['devices'];
      for (final device
          in (rawDevices is List ? rawDevices : const []).take(64)) {
        if (device is! Map ||
            device['id'] is! String ||
            device['rssi'] is! int) {
          continue;
        }
        final rawProductType = device['productType'];
        final rawWatchOs = device['watchOs'];
        final rawDisplayName = device['displayName'];
        final rawStrategy = device['strategy'];
        if ((rawProductType != null && rawProductType is! String) ||
            (rawWatchOs != null && rawWatchOs is! String) ||
            (rawDisplayName != null && rawDisplayName is! String)) {
          continue;
        }
        final productType = rawProductType as String? ?? '';
        final watchOs = rawWatchOs as String? ?? '';
        final displayName = (rawDisplayName as String?)?.trim() ?? '';
        if (productType.isEmpty && displayName.isEmpty && rawStrategy is! int) {
          continue;
        }
        final id = device['id'] as String;
        final token = id.toLowerCase();
        if (!RegExp(
          r'^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$',
        ).hasMatch(token)) {
          continue;
        }
        if (id == snapshot['selectedId']) selected = device;
        if (phase == 'DISCOVERING') {
          _discoveredIds[token] = id;
          watches.add({
            'token': token,
            'productType': productType,
            'watchOs': watchOs,
            'rssi': device['rssi'],
            if (displayName.isNotEmpty) 'displayName': displayName,
            if (rawStrategy is int) 'strategy': rawStrategy,
            if (device['experimental'] is bool)
              'experimental': device['experimental'],
            if (device['authStyles'] is List)
              'authStyles': device['authStyles'],
          });
        }
      }
      final bluetoothLink =
          phase == 'BLUETOOTH_LINK' || snapshot['pairingStreamOpen'] == true;
      final pairing = capabilities['pairing'] == true;
      _operationalIdsAvailable = capabilities['operationalIds'] == true;
      final pairId = snapshot['pairId'] is String
          ? snapshot['pairId'] as String
          : '';
      if (!_initialConnectionChecked &&
          (capabilities['adapterSelection'] != true ||
              snapshot['adapterSelectionStatus'] == 'READY')) {
        _initialConnectionChecked = true;
        if (const {'linux', 'windows'}.contains(capabilities['platform']) &&
            pairId.isNotEmpty &&
            snapshot['operationalEligible'] == true &&
            phase == 'IDLE') {
          _api.command({'method': 'resume'});
        }
      }
      final ready =
          pairId.isNotEmpty &&
          phase == 'OPERATIONAL' &&
          snapshot['watchReady'] == true &&
          capabilities['operationalIds'] == true;
      final setupPhase = switch (phase) {
        'DISCONNECTING' => 'STOPPING',
        'ACTIVATION_REJECTED' => 'FAILED',
        'OPERATIONAL' => ready ? 'VERIFIED' : 'IDS',
        'PAIRING_SECURITY' || 'PIN_AUTHENTICATION' => 'SECURITY',
        'PIN_DERIVATION' => 'CHECKING_CODE',
        'PIN_AUTHENTICATED' => 'BOND_REQUIRED',
        _ => phase,
      };
      final coreGitRev = snapshot['coreGitRev'] is String
          ? (snapshot['coreGitRev'] as String).trim()
          : '';
      final protocolFingerprint = snapshot['protocolFingerprint'] is String
          ? (snapshot['protocolFingerprint'] as String).trim()
          : '';
      final leLinkSummary = snapshot['leLinkSummary'] is String
          ? (snapshot['leLinkSummary'] as String).trim()
          : '';
      final coreHeader = StringBuffer(
        'Core ${snapshot['coreVersion'] ?? '—'} • API 1',
      );
      if (coreGitRev.isNotEmpty) {
        coreHeader.write(' • rev $coreGitRev');
      }
      if (protocolFingerprint.isNotEmpty) {
        coreHeader.write(' • jar $protocolFingerprint');
      }
      final selectedProduct = selected?['productType'] is String
          ? selected!['productType'] as String
          : null;
      final selectedDisplay = selected?['displayName'] is String
          ? selected!['displayName'] as String
          : null;
      final desktopHealth = snapshot['health'] is Map
          ? snapshot['health'] as Map
          : null;
      final rawFeatures = capabilities['features'];
      final featuresMap = rawFeatures is Map
          ? rawFeatures
          : const <String, bool>{};
      final healthFeatureEnabled = featuresMap['health'] == true;
      final desktopHistoryStatus =
          desktopHealth != null &&
              desktopHealth['healthHistoryStatus'] is String
          ? desktopHealth['healthHistoryStatus'] as String
          : (ready && healthFeatureEnabled ? 'IDLE' : null);
      final desktopSyncCompletedAtMs =
          ready &&
              desktopHealth != null &&
              desktopHealth['healthSyncCompletedAtMs'] is num &&
              (desktopHealth['healthSyncCompletedAtMs'] as num) > 0
          ? (desktopHealth['healthSyncCompletedAtMs'] as num).toInt()
          : null;
      final desktopSleep =
          ready &&
              desktopHealth != null &&
              desktopHealth['sleep'] is Map &&
              (desktopHealth['sleep'] as Map)['present'] == true
          ? desktopHealth['sleep'] as Map
          : null;
      final rawFaceEpoch = snapshot['faceEpoch'];
      final validFaceEpoch =
          rawFaceEpoch is String && _uuidPattern.hasMatch(rawFaceEpoch)
          ? rawFaceEpoch
          : null;
      final rawWatchAppsSeq = snapshot['watchAppsSeq'];
      final watchAppsSeq = rawWatchAppsSeq is int && rawWatchAppsSeq >= 0
          ? rawWatchAppsSeq
          : null;
      final rawWatchAppsPair = snapshot['watchAppsPair'];
      final validWatchAppsPair =
          rawWatchAppsPair is String && _uuidPattern.hasMatch(rawWatchAppsPair)
          ? rawWatchAppsPair
          : null;
      final rawWatchAppsEpoch = snapshot['watchAppsEpoch'];
      final validWatchAppsEpoch =
          rawWatchAppsEpoch is String &&
              _uuidPattern.hasMatch(rawWatchAppsEpoch)
          ? rawWatchAppsEpoch
          : null;
      final effectiveWatchAppsEpoch = ready
          ? (validWatchAppsEpoch ?? validFaceEpoch)
          : null;
      final normalizedPair = pairId.isNotEmpty ? pairId : null;
      if (normalizedPair != _lastWatchAppsPair ||
          effectiveWatchAppsEpoch != _lastWatchAppsEpoch ||
          watchAppsSeq != _lastWatchAppsSeq) {
        _clearWatchAppsCache();
      }
      _lastWatchAppsSeq = watchAppsSeq;
      _lastWatchAppsPair = normalizedPair;
      _lastWatchAppsEpoch = effectiveWatchAppsEpoch;
      final rawWatchStorageSeq = snapshot['watchStorageSeq'];
      final watchStorageSeq =
          rawWatchStorageSeq is int && rawWatchStorageSeq >= 0
          ? rawWatchStorageSeq
          : null;
      final rawWatchStoragePair = snapshot['watchStoragePair'];
      final validWatchStoragePair =
          rawWatchStoragePair is String &&
              _uuidPattern.hasMatch(rawWatchStoragePair)
          ? rawWatchStoragePair
          : null;
      final rawWatchStorageEpoch = snapshot['watchStorageEpoch'];
      final validWatchStorageEpoch =
          rawWatchStorageEpoch is String &&
              _uuidPattern.hasMatch(rawWatchStorageEpoch)
          ? rawWatchStorageEpoch
          : null;
      final effectiveWatchStorageEpoch = ready
          ? (validWatchStorageEpoch ?? validFaceEpoch)
          : null;
      if (normalizedPair != _lastWatchStoragePair ||
          effectiveWatchStorageEpoch != _lastWatchStorageEpoch ||
          watchStorageSeq != _lastWatchStorageSeq) {
        _clearWatchStorageCache();
      }
      _lastWatchStorageSeq = watchStorageSeq;
      _lastWatchStoragePair = normalizedPair;
      _lastWatchStorageEpoch = effectiveWatchStorageEpoch;
      final rawWatchAppPrefsSeq = snapshot['watchAppPrefsSeq'];
      final watchAppPrefsSeq =
          rawWatchAppPrefsSeq is int && rawWatchAppPrefsSeq >= 0
          ? rawWatchAppPrefsSeq
          : null;
      final rawWatchAppPrefsPair = snapshot['watchAppPrefsPair'];
      final validWatchAppPrefsPair =
          rawWatchAppPrefsPair is String &&
              _uuidPattern.hasMatch(rawWatchAppPrefsPair)
          ? rawWatchAppPrefsPair
          : null;
      final rawWatchAppPrefsEpoch = snapshot['watchAppPrefsEpoch'];
      final validWatchAppPrefsEpoch =
          rawWatchAppPrefsEpoch is String &&
              _uuidPattern.hasMatch(rawWatchAppPrefsEpoch)
          ? rawWatchAppPrefsEpoch
          : null;
      final effectiveWatchAppPrefsEpoch = ready
          ? (validWatchAppPrefsEpoch ?? validFaceEpoch)
          : null;
      if (normalizedPair != _lastWatchAppPrefsPair ||
          effectiveWatchAppPrefsEpoch != _lastWatchAppPrefsEpoch ||
          watchAppPrefsSeq != _lastWatchAppPrefsSeq) {
        _clearWatchAppPrefsCache();
      }
      _lastWatchAppPrefsSeq = watchAppPrefsSeq;
      _lastWatchAppPrefsPair = normalizedPair;
      _lastWatchAppPrefsEpoch = effectiveWatchAppPrefsEpoch;
      final rawWatchAppInstallSeq = snapshot['watchAppInstallSeq'];
      final watchAppInstallSeq =
          rawWatchAppInstallSeq is int && rawWatchAppInstallSeq >= 0
          ? rawWatchAppInstallSeq
          : null;
      final rawWatchAppInstallPair = snapshot['watchAppInstallPair'];
      final validWatchAppInstallPair =
          rawWatchAppInstallPair is String &&
              _uuidPattern.hasMatch(rawWatchAppInstallPair)
          ? rawWatchAppInstallPair
          : null;
      final rawWatchAppInstallEpoch = snapshot['watchAppInstallEpoch'];
      final validWatchAppInstallEpoch =
          rawWatchAppInstallEpoch is String &&
              _uuidPattern.hasMatch(rawWatchAppInstallEpoch)
          ? rawWatchAppInstallEpoch
          : null;
      final effectiveWatchAppInstallEpoch = ready
          ? (validWatchAppInstallEpoch ?? validFaceEpoch)
          : null;
      if (normalizedPair != _lastWatchAppInstallPair ||
          effectiveWatchAppInstallEpoch != _lastWatchAppInstallEpoch ||
          watchAppInstallSeq != _lastWatchAppInstallSeq) {
        _clearWatchAppInstallCache();
      }
      _lastWatchAppInstallSeq = watchAppInstallSeq;
      _lastWatchAppInstallPair = normalizedPair;
      _lastWatchAppInstallEpoch = effectiveWatchAppInstallEpoch;
      final rawWatchProfilesSeq = snapshot['watchProfilesSeq'];
      final watchProfilesSeq =
          rawWatchProfilesSeq is int && rawWatchProfilesSeq >= 0
          ? rawWatchProfilesSeq
          : null;
      final rawWatchProfilesPair = snapshot['watchProfilesPair'];
      final validWatchProfilesPair =
          rawWatchProfilesPair is String &&
              _uuidPattern.hasMatch(rawWatchProfilesPair)
          ? rawWatchProfilesPair
          : null;
      final rawWatchProfilesEpoch = snapshot['watchProfilesEpoch'];
      final validWatchProfilesEpoch =
          rawWatchProfilesEpoch is String &&
              _uuidPattern.hasMatch(rawWatchProfilesEpoch)
          ? rawWatchProfilesEpoch
          : null;
      final effectiveWatchProfilesEpoch = ready
          ? (validWatchProfilesEpoch ?? validFaceEpoch)
          : null;
      if (normalizedPair != _lastWatchProfilesPair ||
          effectiveWatchProfilesEpoch != _lastWatchProfilesEpoch ||
          watchProfilesSeq != _lastWatchProfilesSeq) {
        _clearWatchProfilesCache();
      }
      _lastWatchProfilesSeq = watchProfilesSeq;
      _lastWatchProfilesPair = normalizedPair;
      _lastWatchProfilesEpoch = effectiveWatchProfilesEpoch;
      final rawWatchConnectivitySeq = snapshot['watchConnectivitySeq'];
      final watchConnectivitySeq =
          rawWatchConnectivitySeq is int && rawWatchConnectivitySeq >= 0
          ? rawWatchConnectivitySeq
          : null;
      final rawWatchConnectivityPair = snapshot['watchConnectivityPair'];
      final validWatchConnectivityPair =
          rawWatchConnectivityPair is String &&
              _uuidPattern.hasMatch(rawWatchConnectivityPair)
          ? rawWatchConnectivityPair
          : null;
      final rawWatchConnectivityEpoch = snapshot['watchConnectivityEpoch'];
      final validWatchConnectivityEpoch =
          rawWatchConnectivityEpoch is String &&
              _uuidPattern.hasMatch(rawWatchConnectivityEpoch)
          ? rawWatchConnectivityEpoch
          : null;
      final effectiveWatchConnectivityEpoch = ready
          ? (validWatchConnectivityEpoch ?? validFaceEpoch)
          : null;
      if (normalizedPair != _lastWatchConnectivityPair ||
          effectiveWatchConnectivityEpoch != _lastWatchConnectivityEpoch ||
          watchConnectivitySeq != _lastWatchConnectivitySeq) {
        _clearWatchConnectivityCache();
      }
      _lastWatchConnectivitySeq = watchConnectivitySeq;
      _lastWatchConnectivityPair = normalizedPair;
      _lastWatchConnectivityEpoch = effectiveWatchConnectivityEpoch;
      final softwareUpdateMap = snapshot['softwareUpdate'] is Map
          ? snapshot['softwareUpdate'] as Map
          : null;
      final rawUpdateEpoch = softwareUpdateMap?['epoch'];
      final faceCollectionEpoch =
          validFaceEpoch ?? (rawUpdateEpoch is String ? rawUpdateEpoch : null);
      final faces = ready && snapshot['faceList'] is Map
          ? snapshot['faceList'] as Map
          : null;
      final facesMatch =
          faces != null &&
          validFaceEpoch != null &&
          faces['pair'] == pairId &&
          faces['epoch'] == validFaceEpoch;
      List<Map<String, dynamic>>? projectedFaceRows;
      Uint8List? projectedFaceCatalog;
      bool? projectedFaceCatalogComplete;
      List<Object?>? projectedFaceOrder;
      if (facesMatch) {
        final rawFaceListSeq = snapshot['faceListSeq'];
        final cacheKey = rawFaceListSeq is int
            ? (pairId, validFaceEpoch, rawFaceListSeq)
            : null;
        if (cacheKey != null &&
            _faceCacheKey == cacheKey &&
            _cachedFaceRows != null) {
          projectedFaceRows = _cachedFaceRows;
          projectedFaceCatalog = _cachedFaceCatalog;
          projectedFaceCatalogComplete = _cachedFaceCatalogComplete;
          projectedFaceOrder = _cachedFaceOrder;
        } else {
          final rawRows = faces['rows'];
          projectedFaceRows = List<Map<String, dynamic>>.unmodifiable([
            if (rawRows is List)
              for (final row in rawRows.whereType<Map>())
                Map<String, dynamic>.unmodifiable({
                  'id': row['id'],
                  'bundle': row['bundle'],
                  'configurationBytes': row['configurationBytes'],
                  if (row['configuration'] is String)
                    'configuration': utf8
                        .encode(row['configuration'] as String)
                        .asUnmodifiableView(),
                }),
          ]);
          final rawCatalog = faces['catalog'];
          if (rawCatalog is String) {
            projectedFaceCatalog = utf8
                .encode(rawCatalog)
                .asUnmodifiableView();
            projectedFaceCatalogComplete = faces['catalogComplete'] == true;
          }
          final rawOrder = faces['order'];
          projectedFaceOrder = rawOrder is List
              ? List<Object?>.unmodifiable(rawOrder)
              : null;
          if (cacheKey != null) {
            _faceCacheKey = cacheKey;
            _cachedFaceRows = projectedFaceRows;
            _cachedFaceCatalog = projectedFaceCatalog;
            _cachedFaceCatalogComplete = projectedFaceCatalogComplete;
            _cachedFaceOrder = projectedFaceOrder;
          } else {
            _clearFaceCache();
          }
        }
      } else {
        _clearFaceCache();
      }
      final desktopWatchSettings = _projectWatchSettingsMap(
        snapshot['watchSettings'],
      );
      final flatWatchSettings = _projectFlatWatchSettings(snapshot);
      bool? resolveLegacyNotificationBool(
        String legacyKey,
        String wireSetting,
      ) {
        if (snapshot[legacyKey] is bool) return snapshot[legacyKey] as bool;
        final flat = snapshot['watchSetting_$wireSetting'];
        if (flat is bool) return flat;
        final nested = desktopWatchSettings?[wireSetting];
        if (nested != null && nested['value'] is bool) {
          return nested['value'] as bool;
        }
        return null;
      }

      final watchNotificationIndicator = resolveLegacyNotificationBool(
        'watchNotificationIndicator',
        'NOTIFICATION_INDICATOR',
      );
      final watchShowSummaryWhenLocked = resolveLegacyNotificationBool(
        'watchShowSummaryWhenLocked',
        'NOTIFICATION_SHOW_PREVIEWS',
      );
      final watchTapToShowFullNotification = resolveLegacyNotificationBool(
        'watchTapToShowFullNotification',
        'NOTIFICATION_PRIVACY',
      );
      final watchCoverToMute = resolveLegacyNotificationBool(
        'watchCoverToMute',
        'COVER_TO_MUTE',
      );
      _publish({
        'bridgeAvailable': true,
        'identityKnown': true,
        // This backend exposes connection/setup commands only. IDS readiness
        // does not imply that application services have been wired into FFI.
        'features': featuresMap,
        'health': ?desktopHealth,
        'healthHistoryStatus': ?desktopHistoryStatus,
        if (ready && desktopHealth != null) ...{
          'liveHeartRateActive': desktopHealth['liveHeartRateActive'] == true,
          if (desktopHealth['liveHeartRateBpm'] is num)
            'liveHeartRateBpm': desktopHealth['liveHeartRateBpm'],
          if (desktopHealth['liveHeartRateTimestampMs'] is num)
            'liveHeartRateTimestampMs':
                desktopHealth['liveHeartRateTimestampMs'],
          if (desktopHealth['liveHeartRateReceivedAtMs'] is num)
            'liveHeartRateReceivedAtMs':
                desktopHealth['liveHeartRateReceivedAtMs'],
          'liveHeartRateSpeculative':
              desktopHealth['liveHeartRateSpeculative'] == true,
          if (desktopHealth['watchWorkoutTriggerStatus'] is String)
            'watchWorkoutTriggerStatus':
                desktopHealth['watchWorkoutTriggerStatus'],
          'healthSyncCompletedAtMs': ?desktopSyncCompletedAtMs,
        },
        if (desktopSleep != null) ...{
          'sleepPresent': true,
          'sleepObservedAt': desktopHealth!['updatedAtMs'] ?? 0,
          'sleepSessionStartMs': desktopSleep['sessionStartMs'],
          'sleepSessionEndMs': desktopSleep['sessionEndMs'],
          'sleepAsleepMinutes': desktopSleep['asleepMinutes'],
          'sleepAwakeMinutes': desktopSleep['awakeMinutes'],
          'sleepCoreMinutes': desktopSleep['coreMinutes'],
          'sleepDeepMinutes': desktopSleep['deepMinutes'],
          'sleepRemMinutes': desktopSleep['remMinutes'],
          'sleepUnspecifiedMinutes':
              desktopSleep['unspecifiedMinutes'] ??
              desktopSleep['asleepUnspecifiedMinutes'] ??
              0,
          'sleepInBedPresent': desktopSleep['inBedPresent'] == true,
          if (desktopSleep['inBedMinutes'] != null)
            'sleepInBedMinutes': desktopSleep['inBedMinutes'],
          'sleepWindowMinutes': desktopSleep['windowMinutes'],
          'sleepMaskedUnionMinutes': desktopSleep['maskedUnionMinutes'],
          'sleepWindowUncoveredMinutes': desktopSleep['uncoveredMinutes'] ?? 0,
          'sleepStageOverlapMinutes': desktopSleep['overlapMinutes'] ?? 0,
          'sleepDayBoundaryHour': desktopSleep['sleepDayBoundaryHour'] ?? 18,
          if (desktopSleep['wakeDate'] is String)
            'sleepWakeDate': desktopSleep['wakeDate'],
          if (desktopSleep['boundaryStartDate'] is String)
            'sleepBoundaryStartDate': desktopSleep['boundaryStartDate'],
        },
        'bluetoothPermission': adapter == 'POWERED_ON',
        'discoveryAvailable': capabilities['discovery'] == true,
        'pairingAvailable': pairing,
        'wifiAvailable': capabilities['wifi'] == true,
        'ownerConfirmationAvailable': capabilities['ownerConfirmation'] == true,
        'adapterSelectionAvailable': capabilities['adapterSelection'] == true,
        'bluetoothAdapters': snapshot['bluetoothAdapters'] is List
            ? snapshot['bluetoothAdapters'] as List
            : const [],
        'selectedAdapterId': snapshot['selectedAdapterId'] is String
            ? snapshot['selectedAdapterId'] as String
            : '',
        'adapterSelectionStatus': snapshot['adapterSelectionStatus'] is String
            ? snapshot['adapterSelectionStatus'] as String
            : '',
        'adapterSelectionError': snapshot['adapterSelectionError'] is String
            ? snapshot['adapterSelectionError'] as String
            : '',
        'adapterSelectionBusy': snapshot['adapterSelectionBusy'] == true,
        'adapterInventoryRefreshing':
            snapshot['adapterInventoryRefreshing'] == true,
        'bluetoothLink': bluetoothLink,
        'hasPair': pairId.isNotEmpty,
        'pairId': pairId,
        'connected': ready,
        'softwareUpdate': snapshot['softwareUpdate'],
        'faceCollectionEpoch': faceCollectionEpoch,
        if (ready && validFaceEpoch != null) 'faceCollectionPair': pairId,
        if (ready && watchAppsSeq != null) 'watchAppsSeq': watchAppsSeq,
        if (ready &&
            snapshot['watchAppsObservedAt'] is int &&
            snapshot['watchAppsRevision'] is int) ...{
          'watchAppsObservedAt': snapshot['watchAppsObservedAt'],
          'watchAppsRevision': snapshot['watchAppsRevision'],
          if (snapshot['watchAppsCount'] is int)
            'watchAppsCount': snapshot['watchAppsCount'],
          if (snapshot['watchAppsAvailableSystemCount'] is int)
            'watchAppsAvailableSystemCount':
                snapshot['watchAppsAvailableSystemCount'],
          'watchAppsRemovabilityObserved':
              snapshot['watchAppsRemovabilityObserved'] == true,
          'watchAppsComplete': snapshot['watchAppsComplete'] == true,
          'watchAppsPair': ?validWatchAppsPair,
          'watchAppsEpoch': ?validWatchAppsEpoch,
        },
        if (ready && watchStorageSeq != null)
          'watchStorageSeq': watchStorageSeq,
        if (ready &&
            snapshot['watchStorageObservedAt'] is int &&
            snapshot['watchStorageRevision'] is int) ...{
          'watchStorageObservedAt': snapshot['watchStorageObservedAt'],
          'watchStorageRevision': snapshot['watchStorageRevision'],
          if (snapshot['watchStorageCapacityBytes'] is int)
            'watchStorageCapacityBytes': snapshot['watchStorageCapacityBytes'],
          if (snapshot['watchStorageUsedBytes'] is int)
            'watchStorageUsedBytes': snapshot['watchStorageUsedBytes'],
          if (snapshot['watchStorageAvailableBytes'] is int)
            'watchStorageAvailableBytes':
                snapshot['watchStorageAvailableBytes'],
          if (snapshot['watchStorageAppCount'] is int)
            'watchStorageAppCount': snapshot['watchStorageAppCount'],
          'watchStoragePair': ?validWatchStoragePair,
          'watchStorageEpoch': ?validWatchStorageEpoch,
        },
        if (ready && watchAppPrefsSeq != null)
          'watchAppPrefsSeq': watchAppPrefsSeq,
        if (ready &&
            snapshot['watchAppPrefsObservedAt'] is int &&
            snapshot['watchAppPrefsRevision'] is int) ...{
          'watchAppPrefsObservedAt': snapshot['watchAppPrefsObservedAt'],
          'watchAppPrefsRevision': snapshot['watchAppPrefsRevision'],
          if (snapshot['watchAppPrefsIconCount'] is int)
            'watchAppPrefsIconCount': snapshot['watchAppPrefsIconCount'],
          if (snapshot['watchAppPrefsFavoritesCount'] is int)
            'watchAppPrefsFavoritesCount':
                snapshot['watchAppPrefsFavoritesCount'],
          'watchAppPrefsAppStoreReady':
              snapshot['watchAppPrefsAppStoreReady'] == true,
          'watchAppPrefsPair': ?validWatchAppPrefsPair,
          'watchAppPrefsEpoch': ?validWatchAppPrefsEpoch,
        },
        if (ready && watchAppInstallSeq != null)
          'watchAppInstallSeq': watchAppInstallSeq,
        if (ready &&
            snapshot['watchAppInstallObservedAt'] is int &&
            snapshot['watchAppInstallRevision'] is int) ...{
          'watchAppInstallObservedAt': snapshot['watchAppInstallObservedAt'],
          'watchAppInstallRevision': snapshot['watchAppInstallRevision'],
          if (snapshot['watchAppInstallState'] is String)
            'watchAppInstallState': snapshot['watchAppInstallState'],
          if (snapshot['watchAppInstallProgress'] is num)
            'watchAppInstallProgress': snapshot['watchAppInstallProgress'],
          if (snapshot['watchAppInstallBundleId'] is String)
            'watchAppInstallBundleId': snapshot['watchAppInstallBundleId'],
          if (snapshot['watchAppInstallInstallId'] is String)
            'watchAppInstallInstallId': snapshot['watchAppInstallInstallId'],
          'watchAppInstallPair': ?validWatchAppInstallPair,
          'watchAppInstallEpoch': ?validWatchAppInstallEpoch,
        },
        if (ready && watchProfilesSeq != null)
          'watchProfilesSeq': watchProfilesSeq,
        if (ready &&
            snapshot['watchProfilesObservedAt'] is int &&
            snapshot['watchProfilesRevision'] is int) ...{
          'watchProfilesObservedAt': snapshot['watchProfilesObservedAt'],
          'watchProfilesRevision': snapshot['watchProfilesRevision'],
          if (snapshot['watchProfilesCount'] is int)
            'watchProfilesCount': snapshot['watchProfilesCount'],
          'watchProfilesPair': ?validWatchProfilesPair,
          'watchProfilesEpoch': ?validWatchProfilesEpoch,
        },
        'watchConnectivitySeq': ?watchConnectivitySeq,
        if (snapshot['watchConnectivityEndpoint'] is String &&
            (snapshot['watchConnectivityEndpoint'] as String).isNotEmpty)
          'watchConnectivityEndpoint': snapshot['watchConnectivityEndpoint'],
        if (pairId.isNotEmpty) ...{
          'watchConnectivityPair': validWatchConnectivityPair ?? pairId,
          if (snapshot['watchConnectivityBindingCount'] is int)
            'watchConnectivityBindingCount':
                snapshot['watchConnectivityBindingCount'],
          if (snapshot['watchConnectivityPendingApprovalCount'] is int)
            'watchConnectivityPendingApprovalCount':
                snapshot['watchConnectivityPendingApprovalCount'],
        },
        if (ready &&
            snapshot['watchConnectivityObservedAt'] is int &&
            snapshot['watchConnectivityRevision'] is int) ...{
          'watchConnectivityObservedAt':
              snapshot['watchConnectivityObservedAt'],
          'watchConnectivityRevision': snapshot['watchConnectivityRevision'],
          'watchConnectivityDaemonReady':
              snapshot['watchConnectivityDaemonReady'] == true,
          if (snapshot['watchConnectivityReachableCount'] is int)
            'watchConnectivityReachableCount':
                snapshot['watchConnectivityReachableCount'],
          'watchConnectivityEpoch': ?validWatchConnectivityEpoch,
        },
        if (facesMatch) ...{
          'faceCollectionKnown': true,
          'faceCollectionObservedAt': faces['time'],
          'faceCollectionComplete': faces['complete'],
          'faceCollectionOrderKnown': faces['orderKnown'],
          'faceCollectionSelectionKnown': faces['selectionKnown'],
          'activeFaceId': faces['active'],
          'faceCollectionOrder': projectedFaceOrder,
          'faceCollectionFaces': projectedFaceRows,
          if (projectedFaceCatalog != null) ...{
            'faceComplicationCatalog': projectedFaceCatalog,
            'faceComplicationCatalogComplete':
                projectedFaceCatalogComplete == true,
          },
        },
        if (snapshot['activationChallengeId'] != null)
          'activationChallengeId': snapshot['activationChallengeId'],
        if (snapshot['activationTitle'] != null)
          'activationTitle': snapshot['activationTitle'],
        if (snapshot['activationMessage'] != null)
          'activationMessage': snapshot['activationMessage'],
        if (snapshot['activationFields'] != null)
          'activationFields': snapshot['activationFields'],
        if (snapshot.containsKey('aboutObservedAt'))
          'aboutObservedAt': snapshot['aboutObservedAt'],
        if (snapshot.containsKey('batteryLevel'))
          'batteryLevel': snapshot['batteryLevel'],
        if (snapshot.containsKey('isCharging'))
          'isCharging': snapshot['isCharging'],
        if (snapshot.containsKey('chargingObserved'))
          'chargingObserved': snapshot['chargingObserved'],
        if (snapshot.containsKey('availableStorageBytes'))
          'availableStorageBytes': snapshot['availableStorageBytes'],
        if (snapshot.containsKey('numberOfApps'))
          'numberOfApps': snapshot['numberOfApps'],
        if (snapshot.containsKey('numberOfSongs'))
          'numberOfSongs': snapshot['numberOfSongs'],
        if (snapshot.containsKey('numberOfPhotos'))
          'numberOfPhotos': snapshot['numberOfPhotos'],
        if (snapshot.containsKey('purgeableSpaceBytes'))
          'purgeableSpaceBytes': snapshot['purgeableSpaceBytes'],
        if (snapshot.containsKey('userDeletableSpaceBytes'))
          'userDeletableSpaceBytes': snapshot['userDeletableSpaceBytes'],
        if (ready &&
            snapshot['serialNumber'] is String &&
            (snapshot['serialNumber'] as String).trim().isNotEmpty)
          'serialNumber': (snapshot['serialNumber'] as String).trim(),
        if (ready &&
            snapshot['bluetoothAddress'] is String &&
            (snapshot['bluetoothAddress'] as String).trim().isNotEmpty)
          'bluetoothAddress': (snapshot['bluetoothAddress'] as String).trim(),
        if (ready &&
            snapshot['wifiAddress'] is String &&
            (snapshot['wifiAddress'] as String).trim().isNotEmpty)
          'wifiAddress': (snapshot['wifiAddress'] as String).trim(),
        if (ready && snapshot['sysdiagnoseObservedAt'] is int) ...{
          'sysdiagnoseObservedAt': snapshot['sysdiagnoseObservedAt'],
          if (snapshot['sysdiagnoseEntryCount'] is int)
            'sysdiagnoseEntryCount': snapshot['sysdiagnoseEntryCount'],
          if (snapshot['sysdiagnoseArchives'] is List)
            'sysdiagnoseArchives': List<String>.unmodifiable(
              (snapshot['sysdiagnoseArchives'] as List)
                  .whereType<String>()
                  .where(WatchSysdiagnoseInventory.isSafeFilename)
                  .take(WatchSysdiagnoseInventory.maxArchives),
            ),
        },
        'watchSettings': ?desktopWatchSettings,
        ...flatWatchSettings,
        'watchNotificationIndicator': ?watchNotificationIndicator,
        'watchShowSummaryWhenLocked': ?watchShowSummaryWhenLocked,
        'watchTapToShowFullNotification': ?watchTapToShowFullNotification,
        'watchCoverToMute': ?watchCoverToMute,
        if (snapshot['lastLightsObservedMs'] is int &&
            (snapshot['lastLightsObservedMs'] as int) > 0)
          'lastLightsObservedMs': snapshot['lastLightsObservedMs'],
        if (snapshot['lastLightsPlayed'] is bool)
          'lastLightsPlayed': snapshot['lastLightsPlayed'],
        'operationalEligible':
            snapshot['operationalEligible'] == true && pairId.isNotEmpty,
        'activationConfirmed':
            snapshot['activationConfirmed'] == true && pairId.isNotEmpty,
        'connectionStatus': ready
            ? 'CONNECTED'
            : switch (phase) {
                'CONNECTING' || 'RECONNECTING' => 'CONNECTING',
                'DISCONNECTING' => 'STOPPING',
                'BLUETOOTH_LINK' => 'BLUETOOTH_LINK',
                'PAIRING_SECURITY' ||
                'PIN_DERIVATION' ||
                'PIN_AUTHENTICATION' ||
                'PIN_REQUIRED' => 'CONNECTING',
                'PIN_AUTHENTICATED' => 'BLUETOOTH_LINK',
                _ => 'DISCONNECTED',
              },
        'setupRunning':
            snapshot['operationalEligible'] != true &&
            !const {
              'IDLE',
              'FAILED',
              'BLUETOOTH_LINK',
              'OPERATIONAL',
              'PIN_AUTHENTICATED',
            }.contains(phase),
        'setupPhase': setupPhase,
        'pinRequired':
            pairing &&
            phase == 'PIN_REQUIRED' &&
            snapshot['pinRequired'] == true,
        'discoveredProductType':
            (selectedProduct != null && selectedProduct.isNotEmpty)
            ? selectedProduct
            : (selectedDisplay ?? ''),
        'discoveredWatchOs': selected?['watchOs'] as String? ?? '',
        'productType': pairId.isNotEmpty && snapshot['productType'] is String
            ? snapshot['productType'] as String
            : '',
        'discoveredWatches': watches,
        if (capabilities['strategies'] is List)
          'capabilities': {'strategies': capabilities['strategies']},
        if (snapshot['pairingStrategy'] is int)
          'pairingStrategy': snapshot['pairingStrategy']
        else if (selected?['strategy'] is int)
          'pairingStrategy': selected!['strategy'],
        'backendError': snapshot['error'] is String
            ? snapshot['error'] as String
            : switch (capabilities['pairingUnavailableReason']) {
                'MACOS_PAIRING_BOOTSTRAP_RESTRICTED' =>
                  Strings.current.macosPairingBootstrapRestricted,
                'WINDOWS_PAIRING_BOOTSTRAP_RESTRICTED' =>
                  Strings.current.windowsPairingBootstrapRestricted,
                'WINDOWS_RAW_HCI_REQUIRED' =>
                  Strings.current.windowsRawHciRequired,
                'LINUX_BACKEND_NOT_INSTALLED' =>
                  Strings.current.desktopCoreUnavailable,
                _ => '',
              },
        'bridgeJournal':
            '$coreHeader\n'
            'Adapter: $adapter\nPhase: $phase • epoch: $epoch\n'
            'Pairing exchange: ${snapshot['pairingStage'] ?? '—'}\n'
            'Endpoint registered: ${snapshot['pairingEndpointRegistered'] == true} • stream open: ${snapshot['pairingStreamOpen'] == true}\n'
            'Verified setup advertisements: ${watches.length}\n'
            'Pairing available: $pairing • IDS available: ${capabilities['operationalIds'] == true}\n'
            'Pairing restriction: ${capabilities['pairingUnavailableReason'] ?? '—'}\n'
            '${leLinkSummary.isNotEmpty ? 'LE link: $leLinkSummary\n' : ''}'
            'Log file: ${snapshot['logPath'] ?? '—'}\n'
            '${snapshot['error'] is String ? snapshot['error'] as String : ''}\n'
            '${snapshot['journal'] is String ? snapshot['journal'] as String : ''}',
      });
      final rawOperations = snapshot['operationStatuses'];
      if (rawOperations is List) {
        for (final entry in rawOperations.take(64)) {
          if (entry is! Map) continue;
          final seq = entry['seq'];
          final requestId = entry['requestId'];
          final status = entry['status'];
          if (seq is! int ||
              seq <= _lastOperationSeq ||
              requestId is! String ||
              !_uuidPattern.hasMatch(requestId) ||
              status is! String ||
              !_validOperationStatuses.contains(status)) {
            continue;
          }
          _lastOperationSeq = seq;
          if (!_closed) {
            final rawOpEpoch = entry['epoch'];
            final validOpEpoch =
                rawOpEpoch is String && _uuidPattern.hasMatch(rawOpEpoch)
                ? rawOpEpoch
                : null;
            _events.add({
              'type': 'operation',
              'data': {
                'requestId': requestId,
                'status': status,
                'epoch': ?validOpEpoch,
              },
            });
          }
        }
      }
    } catch (error) {
      _discoveredIds.clear();
      _operationalIdsAvailable = false;
      _lastOperationSeq = 0;
      _resetAllCachesAndSeqs();
      _publish({
        'bridgeAvailable': false,
        'identityKnown': false,
        'discoveryAvailable': false,
        'pairingAvailable': false,
        'wifiAvailable': false,
        'backendError': error.toString(),
        'bridgeJournal': error.toString(),
      });
    }
  }

  static bool _deepEquals(Object? a, Object? b) {
    if (identical(a, b)) return true;
    if (a is Map && b is Map) {
      if (a.length != b.length) return false;
      for (final entry in a.entries) {
        if (!b.containsKey(entry.key) ||
            !_deepEquals(entry.value, b[entry.key])) {
          return false;
        }
      }
      return true;
    }
    if (a is List && b is List) {
      if (a.length != b.length) return false;
      for (var i = 0; i < a.length; i++) {
        if (!_deepEquals(a[i], b[i])) return false;
      }
      return true;
    }
    return a == b;
  }

  void _publish(Map<String, dynamic> connection) {
    final unchanged = _hasPublished && _deepEquals(_connection, connection);
    _connection = connection;
    if (unchanged || _closed) return;
    _hasPublished = true;
    _events.add({'type': 'connection', 'data': connection});
  }

  static Map<String, Map<String, dynamic>>? _projectWatchSettingsMap(
    Object? raw,
  ) {
    if (raw is! Map) return null;
    final projected = <String, Map<String, dynamic>>{};
    for (final entry in raw.entries) {
      final key = entry.key;
      final value = entry.value;
      if (key is! String ||
          value is! Map ||
          NativeWatchSetting.fromWireName(key) == null) {
        continue;
      }
      final clean = <String, dynamic>{};
      for (final field in const [
        'value',
        'valueType',
        'origin',
        'observedAtMs',
        'observedAt',
        'sourceTimestamp',
        'phoneWriteMs',
      ]) {
        if (value.containsKey(field) && value[field] != null) {
          clean[field] = value[field];
        }
      }
      if (clean.isNotEmpty) {
        projected[key] = clean;
      }
    }
    return projected;
  }

  static Map<String, dynamic> _projectFlatWatchSettings(
    Map<String, dynamic> snapshot,
  ) {
    final flat = <String, dynamic>{};
    for (final entry in snapshot.entries) {
      final key = entry.key;
      if (!key.startsWith('watchSetting_')) continue;
      final isObservedAt = key.endsWith('_observedAt');
      final wireName = isObservedAt
          ? key.substring(
              'watchSetting_'.length,
              key.length - '_observedAt'.length,
            )
          : key.substring('watchSetting_'.length);
      if (NativeWatchSetting.fromWireName(wireName) == null) continue;
      flat[key] = entry.value;
    }
    return flat;
  }

  static List<int>? _parseStrategies(Map<String, dynamic>? arguments) {
    final raw = arguments?['strategies'];
    if (raw is! List) return null;
    final ids = <int>[];
    for (final item in raw) {
      if (item is int && item >= 1 && item <= 4 && !ids.contains(item)) {
        ids.add(item);
      }
    }
    return ids.isEmpty ? null : ids;
  }

  static String? _validatedNotificationField(
    Object? raw, {
    required String defaultValue,
    required int maxChars,
    bool allowNewlines = false,
  }) {
    if (raw == null) return defaultValue;
    if (raw is! String) return null;
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return defaultValue;
    if (trimmed.length > maxChars) return null;
    final forbidden = allowNewlines
        ? _multilineControlCharsPattern
        : _controlCharsPattern;
    if (forbidden.hasMatch(trimmed)) return null;
    return trimmed;
  }

  @override
  Future<dynamic> invoke(
    String method, [
    Map<String, dynamic>? arguments,
  ]) async {
    if (_closed) return {'status': 'UNAVAILABLE'};
    final preRefreshConnected = _connection['connected'] == true;
    final preRefreshPair = _connection['pairId'];
    final preRefreshEpoch = _connection['faceCollectionEpoch'];
    final preRefreshWatchAppsEpoch =
        _connection['watchAppsEpoch'] ?? _connection['faceCollectionEpoch'];
    final preRefreshWatchStorageEpoch =
        _connection['watchStorageEpoch'] ?? _connection['faceCollectionEpoch'];
    final preRefreshWatchAppPrefsEpoch =
        _connection['watchAppPrefsEpoch'] ?? _connection['faceCollectionEpoch'];
    final preRefreshWatchAppInstallEpoch =
        _connection['watchAppInstallEpoch'] ??
        _connection['faceCollectionEpoch'];
    final preRefreshWatchProfilesEpoch =
        _connection['watchProfilesEpoch'] ?? _connection['faceCollectionEpoch'];
    refresh();
    if (_connection['bridgeAvailable'] != true && method != 'disconnectWatch') {
      return {'status': 'UNAVAILABLE'};
    }
    Map<String, dynamic> request;
    switch (method) {
      case 'querySoftwareUpdate':
      case 'checkSoftwareUpdate':
      case 'downloadSoftwareUpdate':
      case 'installSoftwareUpdate':
      case 'acceptSoftwareUpdateTerms':
      case 'readSoftwareUpdateTerms':
        if (_connection['connected'] != true ||
            (_connection['features'] as Map?)?['softwareUpdates'] != true) {
          return {'status': 'UNAVAILABLE'};
        }
        request = {'method': method, ...?arguments};
      case 'refreshBluetoothAdapters':
      case 'selectBluetoothAdapter':
        if (_connection['adapterSelectionAvailable'] != true) {
          return {'status': 'UNSUPPORTED_OPERATION'};
        }
        if (_connection['adapterSelectionBusy'] == true) {
          return {'status': 'BUSY'};
        }
        if (method == 'selectBluetoothAdapter') {
          final id = arguments?['id'];
          if (id is! String ||
              !(_connection['bluetoothAdapters'] as List).any(
                (a) => a is Map && a['id'] == id,
              )) {
            return {'status': 'REJECTED'};
          }
          request = {'method': 'selectAdapter', 'id': id};
        } else {
          request = {'method': 'refreshAdapters'};
        }
      case 'discoverWatches':
        final strategies = _parseStrategies(arguments);
        request = {'method': 'scan', 'strategies': ?strategies};
      case 'requestConnectionPermissions':
        final isResume = _connection['hasPair'] == true;
        final strategies = isResume ? null : _parseStrategies(arguments);
        request = {
          'method': isResume ? 'resume' : 'scan',
          'strategies': ?strategies,
        };
      case 'selectDiscoveredWatch':
        final id = _discoveredIds[arguments?['discoveryToken']];
        if (id == null || _connection['setupPhase'] != 'DISCOVERING') {
          return {'status': 'REJECTED'};
        }
        request = {'method': 'connect', 'id': id};
      case 'disconnectWatch':
        _clearWatchAppsCache();
        _clearWatchStorageCache();
        _clearWatchAppPrefsCache();
        _clearWatchAppInstallCache();
        _clearWatchProfilesCache();
        _clearWatchConnectivityCache();
        request = {'method': 'stop'};
      case 'unpairWatch':
        _clearWatchAppsCache();
        _clearWatchStorageCache();
        _clearWatchAppPrefsCache();
        _clearWatchAppInstallCache();
        _clearWatchProfilesCache();
        _clearWatchConnectivityCache();
        request = {
          'method': 'unpairWatch',
          if (arguments?['pairId'] is String) 'pairId': arguments!['pairId'],
        };
      case 'beginPairing':
      case 'submitPin':
        if (_connection['pairingAvailable'] != true) {
          return {'status': 'WATCH_PROTOCOL_UNAVAILABLE'};
        }
        if (method == 'submitPin') {
          final pin = arguments?['pin'];
          if (_connection['pinRequired'] != true ||
              pin is! String ||
              !RegExp(r'^[0-9]{6}$').hasMatch(pin)) {
            return {'status': 'REJECTED'};
          }
          request = {'method': 'submitPin', 'pin': pin};
        } else {
          final strategies = _parseStrategies(arguments);
          request = {
            'method': 'pair',
            'mode': 'code',
            'strategies': ?strategies,
          };
        }
      case 'refreshWatchState':
        if (_connection['connected'] != true ||
            (_connection['features'] as Map?)?['telemetry'] != true) {
          return {'status': 'OBSERVED'};
        }
        request = {'method': 'refreshWatchState'};
      case 'pullHealth':
      case 'backfillHealthHistory':
      case 'startLiveHeartRate':
      case 'stopLiveHeartRate':
      case 'triggerHeartRateMeasurement':
        if (_connection['connected'] != true ||
            (_connection['features'] as Map?)?['health'] != true) {
          return {'status': 'UNAVAILABLE'};
        }
        request = {'method': method};
      case 'setWatchSetting':
        if ((_connection['features'] as Map?)?['watchSettings'] != true ||
            (_connection['connected'] != true &&
                _connection['hasPair'] != true)) {
          return {'status': 'UNAVAILABLE'};
        }
        final rawSetting = arguments?['setting'];
        final setting = rawSetting is String
            ? NativeWatchSetting.fromWireName(rawSetting)
            : null;
        final normalizedValue = setting?.normalizeValue(arguments?['value']);
        if (setting == null || normalizedValue == null) {
          return {'status': 'REJECTED'};
        }
        request = {
          'method': 'setWatchSetting',
          'setting': setting.wireName,
          'value': normalizedValue,
        };
      case 'pingWatch':
        if (_connection['connected'] != true) {
          return {'status': 'UNAVAILABLE'};
        }
        request = {'method': 'pingWatch'};
      case 'rebootWatch':
      case 'listWatchSysdiagnose':
      case 'collectWatchSysdiagnose':
        if (_connection['connected'] != true) {
          return {'status': 'UNAVAILABLE'};
        }
        request = {
          'method': method,
          if (arguments?['pairId'] is String) 'pairId': arguments!['pairId'],
          if (arguments?['epoch'] is String) 'epoch': arguments!['epoch'],
        };
      case 'activationResponse':
        final challengeId = arguments?['challengeId'];
        final action = arguments?['action'];
        if (challengeId is! int ||
            challengeId != _connection['activationChallengeId'] ||
            !const {'submit', 'retry', 'cancel'}.contains(action)) {
          return {'status': 'REJECTED'};
        }
        final credentials = arguments?['credentials'];
        request = {
          'method': 'activationResponse',
          'challengeId': challengeId,
          'action': action,
          if (credentials is Map) 'credentials': credentials,
        };
      case 'connectWatch':
      case 'resumeSetup':
        if (_connection['hasPair'] != true) {
          return {'status': 'WATCH_PROTOCOL_UNAVAILABLE'};
        }
        request = {'method': 'resume'};
      case 'confirmSetup':
        if (_connection['ownerConfirmationAvailable'] != true) {
          return {'status': 'WATCH_PROTOCOL_UNAVAILABLE'};
        }
        if (_connection['hasPair'] != true ||
            _connection['activationConfirmed'] != true) {
          return {'status': 'REJECTED'};
        }
        request = {'method': 'confirmSetup'};
      case 'setNotificationRelay':
        if (arguments?['mode'] != 'watchNotificationSetting') {
          // Android NotificationListenerService forwarding modes are Android-only.
          return {'status': 'UNSUPPORTED_OPERATION'};
        }
        if ((_connection['features'] as Map?)?['watchSettings'] != true ||
            (_connection['connected'] != true &&
                _connection['hasPair'] != true)) {
          return {'status': 'UNAVAILABLE'};
        }
        final wireSetting =
            _watchNotificationSettingWireNames[arguments?['setting']];
        final rawEnabled = arguments?['enabled'] ?? arguments?['value'];
        if (wireSetting == null || rawEnabled is! bool) {
          return {'status': 'REJECTED'};
        }
        request = {
          'method': 'setWatchSetting',
          'setting': wireSetting,
          'value': rawEnabled,
        };
      case 'notificationDiagnostics':
        if (!_watchNotificationsAvailable) {
          return {'status': 'UNSUPPORTED_OPERATION'};
        }
        request = {'method': 'notificationDiagnostics'};
      case 'getWatchApps':
        final appFeatures = _connection['features'];
        if (appFeatures is! Map || appFeatures['appManagement'] != true) {
          return {'status': 'UNAVAILABLE'};
        }
        final isConnected = _connection['connected'] == true;
        final hasPair = _connection['hasPair'] == true;
        final currentPair = _connection['pairId'];
        if ((!isConnected && !hasPair) ||
            currentPair is! String ||
            currentPair.isEmpty) {
          return {'status': 'UNAVAILABLE'};
        }
        final currentEpoch = isConnected
            ? ((_connection['watchAppsEpoch'] ??
                      _connection['faceCollectionEpoch'])
                  as String?)
            : null;
        final seq = _lastWatchAppsSeq;
        final cacheKey = seq != null
            ? (currentPair, currentEpoch, seq, isConnected)
            : null;
        if (cacheKey != null &&
            _watchAppsCacheKey == cacheKey &&
            _cachedWatchAppsResponse != null) {
          return _cachedWatchAppsResponse!;
        }
        try {
          final result = _api.command({'method': 'getWatchApps'});
          if (result['status'] == 'OK') {
            final resLive = result['watchAppsLive'] == true;
            final resSeq = result['watchAppsSeq'] is int
                ? result['watchAppsSeq'] as int
                : seq;
            if (resSeq != null && resLive == isConnected) {
              _watchAppsCacheKey = (currentPair, currentEpoch, resSeq, resLive);
              _cachedWatchAppsResponse = result;
            } else {
              _clearWatchAppsCache();
            }
          }
          return result;
        } catch (error) {
          _discoveredIds.clear();
          _operationalIdsAvailable = false;
          _lastOperationSeq = 0;
          _clearFaceCache();
          _clearWatchAppsCache();
          _lastWatchAppsSeq = null;
          _lastWatchAppsPair = null;
          _lastWatchAppsEpoch = null;
          _clearWatchStorageCache();
          _lastWatchStorageSeq = null;
          _lastWatchStoragePair = null;
          _lastWatchStorageEpoch = null;
          _publish({
            'bridgeAvailable': false,
            'identityKnown': false,
            'discoveryAvailable': false,
            'pairingAvailable': false,
            'wifiAvailable': false,
            'backendError': 'Rust core command failed',
            'bridgeJournal': 'Rust core command failed: $error',
          });
          return {'status': 'UNAVAILABLE'};
        }
      case 'refreshWatchApps':
      case 'uninstallWatchApp':
      case 'installSystemWatchApp':
        if (method != 'refreshWatchApps') {
          final bundleId = arguments?['bundleId'];
          if (bundleId is! String ||
              !WatchAppCatalog.isValidBundleId(bundleId)) {
            return {'status': 'REJECTED'};
          }
        }
        final appFeatures = _connection['features'];
        if (_connection['connected'] != true ||
            appFeatures is! Map ||
            appFeatures['appManagement'] != true) {
          return {'status': 'UNAVAILABLE'};
        }
        final currentPair = _connection['pairId'];
        final currentEpoch =
            _connection['watchAppsEpoch'] ?? _connection['faceCollectionEpoch'];
        if (currentPair is! String ||
            !_uuidPattern.hasMatch(currentPair) ||
            currentEpoch is! String ||
            !_uuidPattern.hasMatch(currentEpoch)) {
          return {'status': 'UNAVAILABLE'};
        }
        final argPair = arguments?['pairId'];
        if (argPair != null && argPair != currentPair) {
          return {'status': 'UNAVAILABLE'};
        }
        final argEpoch = arguments?['epoch'];
        if (argEpoch != null && argEpoch != currentEpoch) {
          return {'status': 'UNAVAILABLE'};
        }
        if (method == 'refreshWatchApps') {
          if ((preRefreshConnected ||
                  (preRefreshPair is String && preRefreshPair.isNotEmpty) ||
                  preRefreshWatchAppsEpoch != null) &&
              (preRefreshPair != currentPair ||
                  preRefreshWatchAppsEpoch != currentEpoch)) {
            return {'status': 'UNAVAILABLE'};
          }
        } else {
          if (!preRefreshConnected ||
              preRefreshPair != currentPair ||
              preRefreshWatchAppsEpoch != currentEpoch) {
            return {'status': 'UNAVAILABLE'};
          }
        }
        request = {
          'method': method,
          'pairId': currentPair,
          'epoch': currentEpoch,
          if (method != 'refreshWatchApps') 'bundleId': arguments!['bundleId'],
        };
      case 'getWatchStorage':
        final storageFeatures = _connection['features'];
        if (storageFeatures is! Map || storageFeatures['appStorage'] != true) {
          return {'status': 'UNAVAILABLE'};
        }
        final isConnected = _connection['connected'] == true;
        final hasPair = _connection['hasPair'] == true;
        final currentPair = _connection['pairId'];
        if ((!isConnected && !hasPair) ||
            currentPair is! String ||
            currentPair.isEmpty) {
          return {'status': 'UNAVAILABLE'};
        }
        final currentEpoch = isConnected
            ? ((_connection['watchStorageEpoch'] ??
                      _connection['faceCollectionEpoch'])
                  as String?)
            : null;
        final seq = _lastWatchStorageSeq;
        final cacheKey = seq != null
            ? (currentPair, currentEpoch, seq, isConnected)
            : null;
        if (cacheKey != null &&
            _watchStorageCacheKey == cacheKey &&
            _cachedWatchStorageResponse != null) {
          return _cachedWatchStorageResponse!;
        }
        try {
          final result = _api.command({'method': 'getWatchStorage'});
          if (result['status'] == 'OK') {
            final resLive = result['watchStorageLive'] == true;
            final resSeq = result['watchStorageSeq'] is int
                ? result['watchStorageSeq'] as int
                : seq;
            if (resSeq != null && resLive == isConnected) {
              _watchStorageCacheKey = (
                currentPair,
                currentEpoch,
                resSeq,
                resLive,
              );
              _cachedWatchStorageResponse = result;
            } else {
              _clearWatchStorageCache();
            }
          }
          return result;
        } catch (error) {
          _discoveredIds.clear();
          _operationalIdsAvailable = false;
          _lastOperationSeq = 0;
          _clearFaceCache();
          _clearWatchAppsCache();
          _lastWatchAppsSeq = null;
          _lastWatchAppsPair = null;
          _lastWatchAppsEpoch = null;
          _clearWatchStorageCache();
          _lastWatchStorageSeq = null;
          _lastWatchStoragePair = null;
          _lastWatchStorageEpoch = null;
          _publish({
            'bridgeAvailable': false,
            'identityKnown': false,
            'discoveryAvailable': false,
            'pairingAvailable': false,
            'wifiAvailable': false,
            'backendError': 'Rust core command failed',
            'bridgeJournal': 'Rust core command failed: $error',
          });
          return {'status': 'UNAVAILABLE'};
        }
      case 'refreshWatchStorage':
      case 'purgeWatchStorageCache':
        if (method == 'purgeWatchStorageCache') {
          final bundleId = arguments?['bundleId'];
          if (bundleId is! String ||
              !WatchStorageSnapshot.isValidBundleId(bundleId)) {
            return {'status': 'REJECTED'};
          }
        }
        final storageFeatures = _connection['features'];
        if (_connection['connected'] != true ||
            storageFeatures is! Map ||
            storageFeatures['appStorage'] != true) {
          return {'status': 'UNAVAILABLE'};
        }
        final currentPair = _connection['pairId'];
        final currentEpoch =
            _connection['watchStorageEpoch'] ??
            _connection['faceCollectionEpoch'];
        if (currentPair is! String ||
            !_uuidPattern.hasMatch(currentPair) ||
            currentEpoch is! String ||
            !_uuidPattern.hasMatch(currentEpoch)) {
          return {'status': 'UNAVAILABLE'};
        }
        final argPair = arguments?['pairId'];
        if (argPair != null && argPair != currentPair) {
          return {'status': 'UNAVAILABLE'};
        }
        final argEpoch = arguments?['epoch'];
        if (argEpoch != null && argEpoch != currentEpoch) {
          return {'status': 'UNAVAILABLE'};
        }
        if (method == 'refreshWatchStorage') {
          if ((preRefreshConnected ||
                  (preRefreshPair is String && preRefreshPair.isNotEmpty) ||
                  preRefreshWatchStorageEpoch != null) &&
              (preRefreshPair != currentPair ||
                  preRefreshWatchStorageEpoch != currentEpoch)) {
            return {'status': 'UNAVAILABLE'};
          }
        } else {
          if (!preRefreshConnected ||
              preRefreshPair != currentPair ||
              preRefreshWatchStorageEpoch != currentEpoch) {
            return {'status': 'UNAVAILABLE'};
          }
        }
        request = {
          'method': method,
          'pairId': currentPair,
          'epoch': currentEpoch,
          if (method == 'purgeWatchStorageCache')
            'bundleId': arguments!['bundleId'],
        };
      case 'getWatchAppPreferences':
        final prefsFeatures = _connection['features'];
        if (prefsFeatures is! Map || prefsFeatures['appLayout'] != true) {
          return {'status': 'UNAVAILABLE'};
        }
        final isConnected = _connection['connected'] == true;
        final hasPair = _connection['hasPair'] == true;
        final currentPair = _connection['pairId'];
        if ((!isConnected && !hasPair) ||
            currentPair is! String ||
            currentPair.isEmpty) {
          return {'status': 'UNAVAILABLE'};
        }
        final currentEpoch = isConnected
            ? ((_connection['watchAppPrefsEpoch'] ??
                      _connection['faceCollectionEpoch'])
                  as String?)
            : null;
        final seq = _lastWatchAppPrefsSeq;
        final cacheKey = seq != null
            ? (currentPair, currentEpoch, seq, isConnected)
            : null;
        if (cacheKey != null &&
            _watchAppPrefsCacheKey == cacheKey &&
            _cachedWatchAppPrefsResponse != null) {
          return _cachedWatchAppPrefsResponse!;
        }
        try {
          final result = _api.command({'method': 'getWatchAppPreferences'});
          if (result['status'] == 'OK') {
            final resLive = result['watchAppPrefsLive'] == true;
            final resSeq = result['watchAppPrefsSeq'] is int
                ? result['watchAppPrefsSeq'] as int
                : seq;
            if (resSeq != null && resLive == isConnected) {
              _watchAppPrefsCacheKey = (
                currentPair,
                currentEpoch,
                resSeq,
                resLive,
              );
              _cachedWatchAppPrefsResponse = result;
            } else {
              _clearWatchAppPrefsCache();
            }
          }
          return result;
        } catch (error) {
          _discoveredIds.clear();
          _operationalIdsAvailable = false;
          _lastOperationSeq = 0;
          _clearFaceCache();
          _clearWatchAppsCache();
          _lastWatchAppsSeq = null;
          _lastWatchAppsPair = null;
          _lastWatchAppsEpoch = null;
          _clearWatchStorageCache();
          _lastWatchStorageSeq = null;
          _lastWatchStoragePair = null;
          _lastWatchStorageEpoch = null;
          _clearWatchAppPrefsCache();
          _lastWatchAppPrefsSeq = null;
          _lastWatchAppPrefsPair = null;
          _lastWatchAppPrefsEpoch = null;
          _publish({
            'bridgeAvailable': false,
            'identityKnown': false,
            'discoveryAvailable': false,
            'pairingAvailable': false,
            'wifiAvailable': false,
            'backendError': 'Rust core command failed',
            'bridgeJournal': 'Rust core command failed: $error',
          });
          return {'status': 'UNAVAILABLE'};
        }
      case 'updateWatchAppPreferences':
        final payloadJson = arguments?['payloadJson'];
        if (payloadJson is! String ||
            payloadJson.isEmpty ||
            _controlCharsPattern.hasMatch(payloadJson) ||
            utf8.encode(payloadJson).length >
                WatchAppPreferencesSnapshot.maxCommandJsonBytes) {
          return {'status': 'REJECTED'};
        }
        final prefsFeatures = _connection['features'];
        if (_connection['connected'] != true ||
            prefsFeatures is! Map ||
            prefsFeatures['appLayout'] != true) {
          return {'status': 'UNAVAILABLE'};
        }
        final currentPair = _connection['pairId'];
        final currentEpoch =
            _connection['watchAppPrefsEpoch'] ??
            _connection['faceCollectionEpoch'];
        if (currentPair is! String ||
            !_uuidPattern.hasMatch(currentPair) ||
            currentEpoch is! String ||
            !_uuidPattern.hasMatch(currentEpoch)) {
          return {'status': 'UNAVAILABLE'};
        }
        final argPair = arguments?['pairId'];
        if (argPair != null && argPair != currentPair) {
          return {'status': 'UNAVAILABLE'};
        }
        final argEpoch = arguments?['epoch'];
        if (argEpoch != null && argEpoch != currentEpoch) {
          return {'status': 'UNAVAILABLE'};
        }
        if (!preRefreshConnected ||
            preRefreshPair != currentPair ||
            preRefreshWatchAppPrefsEpoch != currentEpoch) {
          return {'status': 'UNAVAILABLE'};
        }
        request = {
          'method': 'updateWatchAppPreferences',
          'pairId': currentPair,
          'epoch': currentEpoch,
          'payloadJson': payloadJson,
        };
      case 'getWatchAppInstallState':
        final installerFeatures = _connection['features'];
        if (installerFeatures is! Map ||
            installerFeatures['appInstaller'] != true) {
          return {'status': 'UNAVAILABLE'};
        }
        final isConnected = _connection['connected'] == true;
        final currentPair = _connection['pairId'];
        final currentEpoch = isConnected
            ? ((_connection['watchAppInstallEpoch'] ??
                      _connection['faceCollectionEpoch'])
                  as String?)
            : null;
        final seq = _lastWatchAppInstallSeq;
        final cacheKey =
            isConnected &&
                currentPair is String &&
                currentPair.isNotEmpty &&
                seq != null
            ? (currentPair, currentEpoch, seq, isConnected)
            : null;
        if (cacheKey != null &&
            _watchAppInstallCacheKey == cacheKey &&
            _cachedWatchAppInstallResponse != null) {
          return _cachedWatchAppInstallResponse!;
        }
        try {
          final result = _api.command({'method': 'getWatchAppInstallState'});
          if (result['status'] == 'OK') {
            final resLive = result['watchAppInstallLive'] == true;
            final resSeq = result['watchAppInstallSeq'] is int
                ? result['watchAppInstallSeq'] as int
                : seq;
            if (isConnected &&
                currentPair is String &&
                currentPair.isNotEmpty &&
                resSeq != null &&
                resLive == isConnected) {
              _watchAppInstallCacheKey = (
                currentPair,
                currentEpoch,
                resSeq,
                resLive,
              );
              _cachedWatchAppInstallResponse = result;
            } else {
              _clearWatchAppInstallCache();
            }
          }
          return result;
        } catch (error) {
          _discoveredIds.clear();
          _operationalIdsAvailable = false;
          _lastOperationSeq = 0;
          _resetAllCachesAndSeqs();
          _publish({
            'bridgeAvailable': false,
            'identityKnown': false,
            'discoveryAvailable': false,
            'pairingAvailable': false,
            'wifiAvailable': false,
            'backendError': 'Rust core command failed',
            'bridgeJournal': 'Rust core command failed: $error',
          });
          return {'status': 'UNAVAILABLE'};
        }
      case 'getWatchProfiles':
        final installerFeatures = _connection['features'];
        if (installerFeatures is! Map ||
            installerFeatures['appInstaller'] != true) {
          return {'status': 'UNAVAILABLE'};
        }
        final isConnected = _connection['connected'] == true;
        final currentPair = _connection['pairId'];
        final currentEpoch = isConnected
            ? ((_connection['watchProfilesEpoch'] ??
                      _connection['faceCollectionEpoch'])
                  as String?)
            : null;
        final seq = _lastWatchProfilesSeq;
        final cacheKey =
            isConnected &&
                currentPair is String &&
                currentPair.isNotEmpty &&
                seq != null
            ? (currentPair, currentEpoch, seq, isConnected)
            : null;
        if (cacheKey != null &&
            _watchProfilesCacheKey == cacheKey &&
            _cachedWatchProfilesResponse != null) {
          return _cachedWatchProfilesResponse!;
        }
        try {
          final result = _api.command({'method': 'getWatchProfiles'});
          if (result['status'] == 'OK') {
            final resLive = result['watchProfilesLive'] == true;
            final resSeq = result['watchProfilesSeq'] is int
                ? result['watchProfilesSeq'] as int
                : seq;
            if (isConnected &&
                currentPair is String &&
                currentPair.isNotEmpty &&
                resSeq != null &&
                resLive == isConnected) {
              _watchProfilesCacheKey = (
                currentPair,
                currentEpoch,
                resSeq,
                resLive,
              );
              _cachedWatchProfilesResponse = result;
            } else {
              _clearWatchProfilesCache();
            }
          }
          return result;
        } catch (error) {
          _discoveredIds.clear();
          _operationalIdsAvailable = false;
          _lastOperationSeq = 0;
          _resetAllCachesAndSeqs();
          _publish({
            'bridgeAvailable': false,
            'identityKnown': false,
            'discoveryAvailable': false,
            'pairingAvailable': false,
            'wifiAvailable': false,
            'backendError': 'Rust core command failed',
            'bridgeJournal': 'Rust core command failed: $error',
          });
          return {'status': 'UNAVAILABLE'};
        }
      case 'cancelWatchAppUpload':
        final uploadId = arguments?['uploadId'];
        if (uploadId is! String || !_uuidPattern.hasMatch(uploadId)) {
          return {'status': 'REJECTED'};
        }
        request = {'method': 'cancelWatchAppUpload', 'uploadId': uploadId};
      case 'beginWatchAppUpload':
      case 'appendWatchAppUpload':
      case 'finishWatchAppUpload':
      case 'installWatchAppFromPath':
      case 'cancelWatchAppInstall':
        final installerFeatures = _connection['features'];
        if (_connection['connected'] != true ||
            installerFeatures is! Map ||
            installerFeatures['appInstaller'] != true) {
          return {'status': 'UNAVAILABLE'};
        }
        final currentPair = _connection['pairId'];
        final currentEpoch =
            _connection['watchAppInstallEpoch'] ??
            _connection['faceCollectionEpoch'];
        if (currentPair is! String ||
            !_uuidPattern.hasMatch(currentPair) ||
            currentEpoch is! String ||
            !_uuidPattern.hasMatch(currentEpoch)) {
          return {'status': 'UNAVAILABLE'};
        }
        final argPair = arguments?['pairId'];
        if (argPair != null && argPair != currentPair) {
          return {'status': 'UNAVAILABLE'};
        }
        final argEpoch = arguments?['epoch'];
        if (argEpoch != null && argEpoch != currentEpoch) {
          return {'status': 'UNAVAILABLE'};
        }
        if (method != 'cancelWatchAppInstall' &&
            (!preRefreshConnected ||
                preRefreshPair != currentPair ||
                preRefreshWatchAppInstallEpoch != currentEpoch)) {
          return {'status': 'UNAVAILABLE'};
        }
        switch (method) {
          case 'beginWatchAppUpload':
            final totalBytes = arguments?['totalBytes'];
            final digest = arguments?['sha256'];
            if (totalBytes is! int ||
                totalBytes < 1 ||
                totalBytes > 128 * 1024 * 1024 ||
                digest is! String ||
                !_sha256Pattern.hasMatch(digest)) {
              return {'status': 'REJECTED'};
            }
            request = {
              'method': 'beginWatchAppUpload',
              'pairId': currentPair,
              'epoch': currentEpoch,
              'totalBytes': totalBytes,
              'sha256': digest,
            };
          case 'appendWatchAppUpload':
            final uploadId = arguments?['uploadId'];
            final byteOffset = arguments?['byteOffset'];
            final chunk = arguments?['chunk'];
            if (uploadId is! String ||
                !_uuidPattern.hasMatch(uploadId) ||
                byteOffset is! int ||
                byteOffset < 0 ||
                chunk is! Uint8List ||
                chunk.isEmpty ||
                chunk.length > 65536) {
              return {'status': 'REJECTED'};
            }
            request = {
              'method': 'appendWatchAppUpload',
              'pairId': currentPair,
              'epoch': currentEpoch,
              'uploadId': uploadId,
              'byteOffset': byteOffset,
              'chunk': base64Encode(chunk),
            };
          case 'finishWatchAppUpload':
            final uploadId = arguments?['uploadId'];
            final digest = arguments?['sha256'];
            if (uploadId is! String ||
                !_uuidPattern.hasMatch(uploadId) ||
                digest is! String ||
                !_sha256Pattern.hasMatch(digest)) {
              return {'status': 'REJECTED'};
            }
            request = {
              'method': 'finishWatchAppUpload',
              'pairId': currentPair,
              'epoch': currentEpoch,
              'uploadId': uploadId,
              'sha256': digest,
            };
          case 'installWatchAppFromPath':
            final filePath = arguments?['filePath'];
            if (filePath is! String ||
                filePath.isEmpty ||
                filePath.length > 4096 ||
                _controlCharsPattern.hasMatch(filePath)) {
              return {'status': 'REJECTED'};
            }
            request = {
              'method': 'installWatchAppFromPath',
              'pairId': currentPair,
              'epoch': currentEpoch,
              'filePath': filePath,
            };
          default:
            request = {
              'method': 'cancelWatchAppInstall',
              'pairId': currentPair,
              'epoch': currentEpoch,
            };
        }
      case 'refreshWatchProfiles':
      case 'installWatchProfile':
      case 'removeWatchProfile':
        final installerFeatures = _connection['features'];
        if (_connection['connected'] != true ||
            installerFeatures is! Map ||
            installerFeatures['appInstaller'] != true) {
          return {'status': 'UNAVAILABLE'};
        }
        final currentPair = _connection['pairId'];
        final currentEpoch =
            _connection['watchProfilesEpoch'] ??
            _connection['faceCollectionEpoch'];
        if (currentPair is! String ||
            !_uuidPattern.hasMatch(currentPair) ||
            currentEpoch is! String ||
            !_uuidPattern.hasMatch(currentEpoch)) {
          return {'status': 'UNAVAILABLE'};
        }
        final argPair = arguments?['pairId'];
        if (argPair != null && argPair != currentPair) {
          return {'status': 'UNAVAILABLE'};
        }
        final argEpoch = arguments?['epoch'];
        if (argEpoch != null && argEpoch != currentEpoch) {
          return {'status': 'UNAVAILABLE'};
        }
        if (method == 'refreshWatchProfiles') {
          if ((preRefreshConnected ||
                  (preRefreshPair is String && preRefreshPair.isNotEmpty) ||
                  preRefreshWatchProfilesEpoch != null) &&
              (preRefreshPair != currentPair ||
                  preRefreshWatchProfilesEpoch != currentEpoch)) {
            return {'status': 'UNAVAILABLE'};
          }
          request = {
            'method': 'refreshWatchProfiles',
            'pairId': currentPair,
            'epoch': currentEpoch,
          };
        } else {
          if (!preRefreshConnected ||
              preRefreshPair != currentPair ||
              preRefreshWatchProfilesEpoch != currentEpoch) {
            return {'status': 'UNAVAILABLE'};
          }
          if (method == 'installWatchProfile') {
            final profileBytes = arguments?['profileBytes'];
            final digest = arguments?['sha256'];
            if (profileBytes is! Uint8List ||
                profileBytes.isEmpty ||
                profileBytes.length > 128 * 1024 ||
                digest is! String ||
                !_sha256Pattern.hasMatch(digest)) {
              return {'status': 'REJECTED'};
            }
            request = {
              'method': 'installWatchProfile',
              'pairId': currentPair,
              'epoch': currentEpoch,
              'profileBytes': base64Encode(profileBytes),
              'sha256': digest,
            };
          } else {
            final profileUuid = arguments?['profileUuid'];
            if (profileUuid is! String ||
                !WatchProfilesSnapshot.isValidProfileUuid(profileUuid)) {
              return {'status': 'REJECTED'};
            }
            request = {
              'method': 'removeWatchProfile',
              'pairId': currentPair,
              'epoch': currentEpoch,
              'profileUuid': profileUuid,
            };
          }
        }
      case 'getWatchConnectivityState':
        final wcFeatures = _connection['features'];
        if (wcFeatures is! Map || wcFeatures['watchConnectivity'] != true) {
          return {'status': 'UNAVAILABLE'};
        }
        final isConnected = _connection['connected'] == true;
        final hasPair = _connection['hasPair'] == true;
        final currentPair = _connection['pairId'];
        if ((!isConnected && !hasPair) ||
            currentPair is! String ||
            currentPair.isEmpty) {
          return {'status': 'UNAVAILABLE'};
        }
        final currentEpoch = isConnected
            ? ((_connection['watchConnectivityEpoch'] ??
                      _connection['faceCollectionEpoch'])
                  as String?)
            : null;
        final seq = _lastWatchConnectivitySeq;
        final cacheKey = seq != null
            ? (currentPair, currentEpoch, seq, isConnected)
            : null;
        if (cacheKey != null &&
            _watchConnectivityCacheKey == cacheKey &&
            _cachedWatchConnectivityResponse != null) {
          return _cachedWatchConnectivityResponse!;
        }
        try {
          final result = _api.command({'method': 'getWatchConnectivityState'});
          if (result['status'] == 'OK') {
            final resLive = result['watchConnectivityLive'] == true;
            final resSeq = result['watchConnectivitySeq'] is int
                ? result['watchConnectivitySeq'] as int
                : seq;
            if (resSeq != null && resLive == isConnected) {
              _watchConnectivityCacheKey = (
                currentPair,
                currentEpoch,
                resSeq,
                resLive,
              );
              _cachedWatchConnectivityResponse = result;
            } else {
              _clearWatchConnectivityCache();
            }
          }
          return result;
        } catch (error) {
          _discoveredIds.clear();
          _operationalIdsAvailable = false;
          _lastOperationSeq = 0;
          _resetAllCachesAndSeqs();
          _publish({
            'bridgeAvailable': false,
            'identityKnown': false,
            'discoveryAvailable': false,
            'pairingAvailable': false,
            'wifiAvailable': false,
            'backendError': 'Rust core command failed',
            'bridgeJournal': 'Rust core command failed: $error',
          });
          return {'status': 'UNAVAILABLE'};
        }
      case 'approveWatchConnectivityPlugin':
      case 'revokeWatchConnectivityPlugin':
      case 'rotateWatchConnectivityToken':
        final wcFeatures = _connection['features'];
        if (wcFeatures is! Map || wcFeatures['watchConnectivity'] != true) {
          return {'status': 'UNAVAILABLE'};
        }
        final isConnected = _connection['connected'] == true;
        final hasPair = _connection['hasPair'] == true;
        final currentPair = _connection['pairId'];
        if ((!isConnected && !hasPair) ||
            currentPair is! String ||
            !_uuidPattern.hasMatch(currentPair)) {
          return {'status': 'UNAVAILABLE'};
        }
        final argPair = arguments?['pairId'];
        if (argPair != null && argPair != currentPair) {
          return {'status': 'REJECTED'};
        }
        if (method == 'approveWatchConnectivityPlugin') {
          final bundleId = arguments?['watchAppBundleId'];
          final rawName = arguments?['pluginName'] ?? arguments?['displayName'];
          if (bundleId is! String ||
              !WatchConnectivityState.isValidBundleId(bundleId) ||
              rawName is! String ||
              rawName.trim().isEmpty ||
              rawName.trim().length > 80 ||
              _controlCharsPattern.hasMatch(rawName)) {
            return {'status': 'REJECTED'};
          }
          _clearWatchConnectivityCache();
          request = {
            'method': method,
            'pairId': currentPair,
            'pluginName': rawName.trim(),
            'watchAppBundleId': bundleId,
          };
        } else {
          final bindingId = arguments?['bindingId'];
          if (bindingId is! String || !_uuidPattern.hasMatch(bindingId)) {
            return {'status': 'REJECTED'};
          }
          _clearWatchConnectivityCache();
          request = {
            'method': method,
            'pairId': currentPair,
            'bindingId': bindingId,
          };
        }
      case 'refreshFaceCollection':
      case 'setActiveFace':
      case 'addNativeFace':
        final archive = arguments?['archive'];
        if (method == 'addNativeFace' &&
            (archive is! Uint8List || archive.isEmpty || archive.length > 128 * 1024)) {
          return {'status': 'REJECTED'};
        }
        if (method == 'setActiveFace') {
          final faceId = arguments?['faceId'];
          if (faceId is! String || !_uuidPattern.hasMatch(faceId)) {
            return {'status': 'REJECTED'};
          }
        }
        final faceFeatures = _connection['features'];
        if (_connection['connected'] != true ||
            faceFeatures is! Map ||
            faceFeatures['faceSelection'] != true) {
          return {'status': 'UNAVAILABLE'};
        }
        final currentPair = _connection['pairId'];
        final currentEpoch = _connection['faceCollectionEpoch'];
        if (currentPair is! String ||
            !_uuidPattern.hasMatch(currentPair) ||
            currentEpoch is! String ||
            !_uuidPattern.hasMatch(currentEpoch)) {
          return {'status': 'UNAVAILABLE'};
        }
        final argPair = arguments?['pairId'];
        if (argPair != null && argPair != currentPair) {
          return {'status': 'UNAVAILABLE'};
        }
        final argEpoch = arguments?['epoch'];
        if (argEpoch != null && argEpoch != currentEpoch) {
          return {'status': 'UNAVAILABLE'};
        }
        if (method == 'refreshFaceCollection') {
          if ((preRefreshConnected ||
                  (preRefreshPair is String && preRefreshPair.isNotEmpty) ||
                  preRefreshEpoch != null) &&
              (preRefreshPair != currentPair || preRefreshEpoch != currentEpoch)) {
            return {'status': 'UNAVAILABLE'};
          }
        } else {
          if (!preRefreshConnected ||
              preRefreshPair != currentPair ||
              preRefreshEpoch != currentEpoch) {
            return {'status': 'UNAVAILABLE'};
          }
        }
        request = {
          'method': method,
          'pairId': currentPair,
          'epoch': currentEpoch,
          if (method == 'addNativeFace') 'archive': base64Encode(archive as Uint8List),
          if (method == 'setActiveFace') 'faceId': arguments!['faceId'],
        };
      case 'sendNotification':
        if (!_watchNotificationsAvailable) {
          return {'status': 'UNSUPPORTED_OPERATION'};
        }
        if (_connection['connected'] != true) {
          return {'status': 'UNAVAILABLE'};
        }
        final sectionId = _validatedNotificationField(
          arguments?['sectionId'],
          defaultValue: _defaultTestSectionId,
          maxChars: 256,
        );
        final sectionDisplayName = _validatedNotificationField(
          arguments?['sectionDisplayName'],
          defaultValue: _defaultTestSectionName,
          maxChars: 256,
        );
        final title = _validatedNotificationField(
          arguments?['title'],
          defaultValue: _defaultTestTitle,
          maxChars: 512,
        );
        final message = _validatedNotificationField(
          arguments?['message'],
          defaultValue: _defaultTestMessage,
          maxChars: 2048,
          allowNewlines: true,
        );
        if (sectionId == null ||
            !_sectionIdPattern.hasMatch(sectionId) ||
            sectionDisplayName == null ||
            title == null ||
            message == null) {
          return {'status': 'REJECTED'};
        }
        request = {
          'method': 'sendNotification',
          'title': title,
          'message': message,
          'sectionId': sectionId,
          'sectionDisplayName': sectionDisplayName,
        };
      case 'listNotificationApps':
      case 'getNotificationAppIcons':
      case 'retryPendingNotifications':
      case 'requestNotificationAccess':
        // Android NotificationListenerService & app-icon catalog are Android-only.
        return {'status': 'UNSUPPORTED_OPERATION'};
      default:
        return {'status': 'UNSUPPORTED_OPERATION'};
    }
    try {
      final result = _api.command(request);
      scheduleMicrotask(refresh);
      return result;
    } catch (error) {
      _discoveredIds.clear();
      _operationalIdsAvailable = false;
      _lastOperationSeq = 0;
      _resetAllCachesAndSeqs();
      _publish({
        'bridgeAvailable': false,
        'identityKnown': false,
        'discoveryAvailable': false,
        'pairingAvailable': false,
        'wifiAvailable': false,
        'backendError': 'Rust core command failed',
        'bridgeJournal': 'Rust core command failed: $error',
      });
      return {'status': 'UNAVAILABLE'};
    }
  }

  bool get _watchNotificationsAvailable =>
      _operationalIdsAvailable &&
      (_connection['features'] as Map?)?['watchNotifications'] == true;

  @override
  void dispose() {
    if (_closed) return;
    _closed = true;
    _poll?.cancel();
    _discoveredIds.clear();
    _operationalIdsAvailable = false;
    _lastOperationSeq = 0;
    _resetAllCachesAndSeqs();
    _connection = const {};
    try {
      _api.command({'method': 'stop'});
    } catch (_) {
      /* Already unavailable. */
    }
    unawaited(_events.close());
  }
}

/// Loading errors stay visible in the common diagnostics screen; no fallback
/// to Android method channels is attempted on a desktop.
final class UnavailableRustTransport implements OwnedBridgeTransport {
  final String error;
  bool _closed = false;
  late final StreamController<dynamic> _events =
      StreamController<dynamic>.broadcast(
        onListen: () => _events.add({
          'type': 'connection',
          'data': {
            'bridgeAvailable': false,
            'identityKnown': false,
            'pairingAvailable': false,
            'discoveryAvailable': false,
            'wifiAvailable': false,
            'backendError': error,
            'bridgeJournal': error,
          },
        }),
      );
  UnavailableRustTransport(this.error);
  @override
  Stream<dynamic> get events => _events.stream;
  @override
  Future<dynamic> invoke(
    String method, [
    Map<String, dynamic>? arguments,
  ]) async => {'status': 'UNAVAILABLE'};
  @override
  void dispose() {
    if (_closed) return;
    _closed = true;
    unawaited(_events.close());
  }
}
