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
import '../../models/watch_apple_account.dart';
import '../../models/watch_connectivity.dart';
import '../../models/watch_storage.dart';
import '../../models/watch_wallet.dart';
import 'rust_core_api.dart';

part 'rust_bridge_transport_account.dart';
part 'rust_bridge_transport_apps.dart';
part 'rust_bridge_transport_wallet.dart';

typedef _TransportCommandResult = ({
  Map<String, dynamic>? response,
  Map<String, dynamic>? request,
});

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

  /// Copies [raw] before Base64-encoding and zeroes ONLY the temporary copy
  /// in `finally`, leaving the caller's `Uint8List` unmodified.
  static String? _encodeBytesBase64Zeroized(Object? raw, {int? maxBytes}) {
    if (raw is! Uint8List ||
        raw.isEmpty ||
        (maxBytes != null && raw.length > maxBytes)) {
      return null;
    }
    final copy = Uint8List.fromList(raw);
    try {
      return base64Encode(copy);
    } finally {
      copy.fillRange(0, copy.length, 0);
    }
  }

  static _TransportCommandResult _transportRejected({
    String? errorCode,
    bool includeAccepted = true,
  }) => (
    response: {
      'status': 'REJECTED',
      if (includeAccepted) 'accepted': false,
      'errorCode': ?errorCode,
    },
    request: null,
  );

  static _TransportCommandResult _transportUnavailable({
    String? errorCode,
    bool includeAccepted = true,
  }) => (
    response: {
      'status': 'UNAVAILABLE',
      if (includeAccepted) 'accepted': false,
      'errorCode': ?errorCode,
    },
    request: null,
  );

  static _TransportCommandResult _transportRequest(
    Map<String, dynamic> request,
  ) => (response: null, request: request);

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
  final _SeqCachedDomain _watchAppsDomain = _SeqCachedDomain();
  final _SeqCachedDomain _watchStorageDomain = _SeqCachedDomain();
  final _SeqCachedDomain _watchAppPrefsDomain = _SeqCachedDomain();
  final _SeqCachedDomain _watchAppInstallDomain = _SeqCachedDomain();
  final _SeqCachedDomain _watchProfilesDomain = _SeqCachedDomain();
  final _SeqCachedDomain _watchConnectivityDomain = _SeqCachedDomain();
  final _SeqCachedDomain _appleAccountDomain = _SeqCachedDomain();
  final _SeqCachedDomain _watchAccountsDomain = _SeqCachedDomain();
  final _SeqCachedDomain _watchAccountSyncDomain = _SeqCachedDomain();
  final _SeqCachedDomain _watchWalletDomain = _SeqCachedDomain();
  final _SeqCachedDomain _watchReadinessDomain = _SeqCachedDomain();
  Map<String, dynamic> _connection = const {};
  final Duration? pollInterval;

  void _clearFaceCache() {
    _faceCacheKey = null;
    _cachedFaceRows = null;
    _cachedFaceCatalog = null;
    _cachedFaceCatalogComplete = null;
    _cachedFaceOrder = null;
  }

  void _clearAllDomainCaches() {
    _watchAppsDomain.clearCache();
    _watchStorageDomain.clearCache();
    _watchAppPrefsDomain.clearCache();
    _watchAppInstallDomain.clearCache();
    _watchProfilesDomain.clearCache();
    _watchConnectivityDomain.clearCache();
    _watchAccountsDomain.clearCache();
    _watchAccountSyncDomain.clearCache();
    _watchWalletDomain.clearCache();
    _watchReadinessDomain.clearCache();
  }

  void _resetAllCachesAndSeqs() {
    _clearFaceCache();
    _watchAppsDomain.reset();
    _watchStorageDomain.reset();
    _watchAppPrefsDomain.reset();
    _watchAppInstallDomain.reset();
    _watchProfilesDomain.reset();
    _watchConnectivityDomain.reset();
    _appleAccountDomain.reset();
    _watchAccountsDomain.reset();
    _watchAccountSyncDomain.reset();
    _watchWalletDomain.reset();
    _watchReadinessDomain.reset();
  }

  Map<String, dynamic> _handleCoreCommandFailure(Object error) {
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
      final normalizedPair = pairId.isNotEmpty ? pairId : null;
      final watchAppsMeta = _watchAppsDomain.syncFromSnapshot(
        snapshot,
        prefix: 'watchApps',
        ready: ready,
        normalizedPair: normalizedPair,
        validFaceEpoch: validFaceEpoch,
        uuidPattern: _uuidPattern,
      );
      final watchStorageMeta = _watchStorageDomain.syncFromSnapshot(
        snapshot,
        prefix: 'watchStorage',
        ready: ready,
        normalizedPair: normalizedPair,
        validFaceEpoch: validFaceEpoch,
        uuidPattern: _uuidPattern,
      );
      final watchAppPrefsMeta = _watchAppPrefsDomain.syncFromSnapshot(
        snapshot,
        prefix: 'watchAppPrefs',
        ready: ready,
        normalizedPair: normalizedPair,
        validFaceEpoch: validFaceEpoch,
        uuidPattern: _uuidPattern,
      );
      final watchAppInstallMeta = _watchAppInstallDomain.syncFromSnapshot(
        snapshot,
        prefix: 'watchAppInstall',
        ready: ready,
        normalizedPair: normalizedPair,
        validFaceEpoch: validFaceEpoch,
        uuidPattern: _uuidPattern,
      );
      final watchProfilesMeta = _watchProfilesDomain.syncFromSnapshot(
        snapshot,
        prefix: 'watchProfiles',
        ready: ready,
        normalizedPair: normalizedPair,
        validFaceEpoch: validFaceEpoch,
        uuidPattern: _uuidPattern,
      );
      final watchConnectivityMeta = _watchConnectivityDomain.syncFromSnapshot(
        snapshot,
        prefix: 'watchConnectivity',
        ready: ready,
        normalizedPair: normalizedPair,
        validFaceEpoch: validFaceEpoch,
        uuidPattern: _uuidPattern,
      );
      final appleAccountSeq = _appleAccountDomain.syncSeqOnly(
        snapshot,
        'appleAccountSeq',
      );
      final watchAccountsMeta = _watchAccountsDomain.syncFromSnapshot(
        snapshot,
        prefix: 'watchAccounts',
        ready: ready,
        normalizedPair: normalizedPair,
        validFaceEpoch: validFaceEpoch,
        uuidPattern: _uuidPattern,
      );
      final watchAccountSyncMeta = _watchAccountSyncDomain.syncFromSnapshot(
        snapshot,
        prefix: 'watchAccountSync',
        ready: ready,
        normalizedPair: normalizedPair,
        validFaceEpoch: validFaceEpoch,
        uuidPattern: _uuidPattern,
      );
      final watchWalletMeta = _watchWalletDomain.syncFromSnapshot(
        snapshot,
        prefix: 'watchWallet',
        ready: ready,
        normalizedPair: normalizedPair,
        validFaceEpoch: validFaceEpoch,
        uuidPattern: _uuidPattern,
      );
      final watchReadinessSeq = _watchReadinessDomain.syncSeqOnly(
        snapshot,
        'watchReadinessSeq',
      );
      final rawReadinessPair = snapshot['watchReadinessPair'];
      final watchReadinessPair =
          ready &&
              rawReadinessPair is String &&
              _uuidPattern.hasMatch(rawReadinessPair)
          ? rawReadinessPair
          : null;
      final rawReadinessEpoch = snapshot['watchReadinessEpoch'];
      final watchReadinessEpoch =
          ready &&
              rawReadinessEpoch is String &&
              _uuidPattern.hasMatch(rawReadinessEpoch)
          ? rawReadinessEpoch
          : null;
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
        if (ready && watchAppsMeta.seq != null)
          'watchAppsSeq': watchAppsMeta.seq,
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
          'watchAppsPair': ?watchAppsMeta.pair,
          'watchAppsEpoch': ?watchAppsMeta.epoch,
        },
        if (ready && watchStorageMeta.seq != null)
          'watchStorageSeq': watchStorageMeta.seq,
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
          'watchStoragePair': ?watchStorageMeta.pair,
          'watchStorageEpoch': ?watchStorageMeta.epoch,
        },
        if (ready && watchAppPrefsMeta.seq != null)
          'watchAppPrefsSeq': watchAppPrefsMeta.seq,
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
          'watchAppPrefsPair': ?watchAppPrefsMeta.pair,
          'watchAppPrefsEpoch': ?watchAppPrefsMeta.epoch,
        },
        if (ready && watchAppInstallMeta.seq != null)
          'watchAppInstallSeq': watchAppInstallMeta.seq,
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
          'watchAppInstallPair': ?watchAppInstallMeta.pair,
          'watchAppInstallEpoch': ?watchAppInstallMeta.epoch,
        },
        if (ready && watchProfilesMeta.seq != null)
          'watchProfilesSeq': watchProfilesMeta.seq,
        if (ready &&
            snapshot['watchProfilesObservedAt'] is int &&
            snapshot['watchProfilesRevision'] is int) ...{
          'watchProfilesObservedAt': snapshot['watchProfilesObservedAt'],
          'watchProfilesRevision': snapshot['watchProfilesRevision'],
          if (snapshot['watchProfilesCount'] is int)
            'watchProfilesCount': snapshot['watchProfilesCount'],
          'watchProfilesPair': ?watchProfilesMeta.pair,
          'watchProfilesEpoch': ?watchProfilesMeta.epoch,
        },
        'watchConnectivitySeq': ?watchConnectivityMeta.seq,
        if (snapshot['watchConnectivityEndpoint'] is String &&
            (snapshot['watchConnectivityEndpoint'] as String).isNotEmpty)
          'watchConnectivityEndpoint': snapshot['watchConnectivityEndpoint'],
        if (pairId.isNotEmpty) ...{
          'watchConnectivityPair': watchConnectivityMeta.pair ?? pairId,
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
          'watchConnectivityEpoch': ?watchConnectivityMeta.epoch,
        },
        // Unconditional Companion Apple Account vault metadata (works offline & unpaired).
        'appleAccountSeq': ?appleAccountSeq,
        if (snapshot['appleAccountRevision'] is int)
          'appleAccountRevision': snapshot['appleAccountRevision'],
        if (snapshot['appleAccountUpdatedAt'] is int)
          'appleAccountUpdatedAt': snapshot['appleAccountUpdatedAt'],
        if (snapshot['appleAccountPhase'] is String)
          'appleAccountPhase': snapshot['appleAccountPhase'],
        'appleAccountSignedIn': snapshot['appleAccountSignedIn'] == true,
        'appleAccountHasPendingPrompt':
            ready && snapshot['appleAccountHasPendingPrompt'] == true,
        if (ready && watchAccountsMeta.seq != null)
          'watchAccountsSeq': watchAccountsMeta.seq,
        if (ready &&
            snapshot['watchAccountsObservedAt'] is int &&
            snapshot['watchAccountsRevision'] is int) ...{
          'watchAccountsObservedAt': snapshot['watchAccountsObservedAt'],
          'watchAccountsRevision': snapshot['watchAccountsRevision'],
          'watchAccountsPair': ?watchAccountsMeta.pair,
          'watchAccountsEpoch': ?watchAccountsMeta.epoch,
        },
        if (ready && watchAccountSyncMeta.seq != null)
          'watchAccountSyncSeq': watchAccountSyncMeta.seq,
        if (ready &&
            snapshot['watchAccountSyncObservedAt'] is int &&
            snapshot['watchAccountSyncRevision'] is int) ...{
          'watchAccountSyncObservedAt': snapshot['watchAccountSyncObservedAt'],
          'watchAccountSyncRevision': snapshot['watchAccountSyncRevision'],
          if (snapshot['watchAccountSyncState'] is String)
            'watchAccountSyncState': snapshot['watchAccountSyncState'],
          'watchAccountSyncPair': ?watchAccountSyncMeta.pair,
          'watchAccountSyncEpoch': ?watchAccountSyncMeta.epoch,
        },
        if (ready && watchWalletMeta.seq != null)
          'watchWalletSeq': watchWalletMeta.seq,
        if (ready &&
            snapshot['watchWalletObservedAt'] is int &&
            snapshot['watchWalletRevision'] is int) ...{
          'watchWalletObservedAt': snapshot['watchWalletObservedAt'],
          'watchWalletRevision': snapshot['watchWalletRevision'],
          if (snapshot['watchWalletSyncPhase'] is String)
            'watchWalletSyncPhase': snapshot['watchWalletSyncPhase'],
          'watchWalletReconciled': snapshot['watchWalletReconciled'] == true,
          if (snapshot['watchWalletPassCount'] is int)
            'watchWalletPassCount': snapshot['watchWalletPassCount'],
          'watchWalletPair': ?watchWalletMeta.pair,
          'watchWalletEpoch': ?watchWalletMeta.epoch,
        },
        // Unconditional Watch Readiness metadata (offline probe + live Watch state).
        'watchReadinessSeq': ?watchReadinessSeq,
        'watchReadinessPair': ?watchReadinessPair,
        'watchReadinessEpoch': ?watchReadinessEpoch,
        if (snapshot['watchReadinessRevision'] is int)
          'watchReadinessRevision': snapshot['watchReadinessRevision'],
        if (snapshot['watchReadinessObservedAt'] is int)
          'watchReadinessObservedAt': snapshot['watchReadinessObservedAt'],
        'watchReadinessPasscodeKnown':
            ready && snapshot['watchReadinessPasscodeKnown'] == true,
        if (ready &&
            snapshot['watchReadinessPasscodeKnown'] == true &&
            snapshot['watchReadinessHasPasscodeSet'] is bool)
          'watchReadinessHasPasscodeSet':
              snapshot['watchReadinessHasPasscodeSet'],
        'watchReadinessProxyAck':
            ready && snapshot['watchReadinessProxyAck'] == true,
        if (snapshot['watchReadinessLastProbeAt'] is int)
          'watchReadinessLastProbeAt': snapshot['watchReadinessLastProbeAt'],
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
    final preRefresh = _PreRefreshSession(
      connected: _connection['connected'] == true,
      pair: _connection['pairId'],
      faceEpoch: _connection['faceCollectionEpoch'],
      watchAppsEpoch:
          _connection['watchAppsEpoch'] ?? _connection['faceCollectionEpoch'],
      watchStorageEpoch:
          _connection['watchStorageEpoch'] ??
          _connection['faceCollectionEpoch'],
      watchAppPrefsEpoch:
          _connection['watchAppPrefsEpoch'] ??
          _connection['faceCollectionEpoch'],
      watchAppInstallEpoch:
          _connection['watchAppInstallEpoch'] ??
          _connection['faceCollectionEpoch'],
      watchProfilesEpoch:
          _connection['watchProfilesEpoch'] ??
          _connection['faceCollectionEpoch'],
      watchWalletEpoch:
          _connection['watchWalletEpoch'] ?? _connection['faceCollectionEpoch'],
    );
    refresh();
    if (_connection['bridgeAvailable'] != true && method != 'disconnectWatch') {
      return {'status': 'UNAVAILABLE'};
    }
    final appCommand =
        _handleAppleAccountCommand(method, arguments) ??
        _handleWalletCommand(method, arguments, preRefresh) ??
        _handleAppEcosystemCommand(method, arguments, preRefresh);
    Map<String, dynamic> request;
    if (appCommand != null) {
      if (appCommand.response != null) {
        return appCommand.response!;
      }
      request = appCommand.request!;
    } else {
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
        _clearAllDomainCaches();
        request = {'method': 'stop'};
      case 'unpairWatch':
        _clearAllDomainCaches();
        _appleAccountDomain.clearCache();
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
      case 'refreshFaceCollection':
      case 'setActiveFace':
      case 'addNativeFace':
        final archive = arguments?['archive'];
        if (method == 'addNativeFace' &&
            (archive is! Uint8List ||
                archive.isEmpty ||
                archive.length > 128 * 1024)) {
          return {'status': 'REJECTED'};
        }
        if (method == 'setActiveFace') {
          final faceId = arguments?['faceId'];
          if (faceId is! String || !_uuidPattern.hasMatch(faceId)) {
            return {'status': 'REJECTED'};
          }
        }
        final session = _resolveConnectedDomainSession(
          arguments,
          featureKey: 'faceSelection',
          epochKey: 'faceCollectionEpoch',
          preRefresh: preRefresh,
          preRefreshEpoch: preRefresh.faceEpoch,
          checkPreRefresh: true,
          allowFreshConnect: method == 'refreshFaceCollection',
        );
        if (session == null) {
          return {'status': 'UNAVAILABLE'};
        }
        request = {
          'method': method,
          'pairId': session.pair,
          'epoch': session.epoch,
          if (method == 'addNativeFace')
            'archive': base64Encode(archive as Uint8List),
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
    }
    try {
      final result = _api.command(request);
      scheduleMicrotask(refresh);
      return result;
    } catch (error) {
      return _handleCoreCommandFailure(error);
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
