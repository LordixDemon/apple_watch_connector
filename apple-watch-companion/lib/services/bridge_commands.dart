import 'dart:convert';
import 'dart:typed_data';
import 'package:crypto/crypto.dart';
import 'package:flutter/services.dart';
import '../models/native_face_collection.dart';
import '../models/native_monogram_mirror.dart';
import '../models/native_pigment_baseline.dart';
import '../models/native_pigment_mirror.dart';
import '../models/native_watch_settings.dart';
import '../models/notification_relay_state.dart';
import '../models/software_update_state.dart';
import '../models/watch_app_catalog.dart';
import '../models/watch_app_install.dart';
import '../models/watch_app_preferences.dart';
import '../models/watch_apple_account.dart';
import '../models/watch_connectivity.dart';
import '../models/watch_json_helpers.dart';
import '../models/watch_storage.dart';
import '../models/watch_wallet.dart';
import '../models/weather_city.dart';
import 'native_monogram_text_rules.dart';

part 'bridge_commands_account.dart';
part 'bridge_commands_apps.dart';
part 'bridge_commands_faces.dart';
part 'bridge_commands_install.dart';
part 'bridge_commands_notifications.dart';
part 'bridge_commands_wallet.dart';

/// Commands return delivery receipts; only observations establish Watch state.
mixin BridgeCommands {
  static const Set<String> _validQueueStatuses = {
    'QUEUED',
    'REJECTED',
    'UNAVAILABLE',
  };

  String _statusFromPlatformException(PlatformException error) =>
      switch (error.code) {
        'TIMEOUT' || 'UNKNOWN' => 'UNKNOWN',
        'REJECTED' || 'INVALID_ARGUMENT' => 'REJECTED',
        _ => 'UNAVAILABLE',
      };

  static String? _readUuid(Object? value) =>
      value is String && kWatchLowerUuidPattern.hasMatch(value) ? value : null;

  String? _readNativeRequestId(dynamic receipt) =>
      receipt is Map ? _readUuid(receipt['requestId']) : null;

  bool _sameConnectedPairEpoch(String? pair, String? epoch) =>
      faceCollection.connected &&
      faceCollection.pair == pair &&
      faceCollection.epoch == epoch;

  SoftwareUpdateState get softwareUpdate;
  NativeFaceCollection get faceCollection;
  NativePigmentMirror? get pigmentMirror;
  NativeMonogramMirror? get monogramMirror;
  WatchAppsMetadata get watchApps => const WatchAppsMetadata();
  WatchStorageMetadata get watchStorage => const WatchStorageMetadata();
  WatchAppPreferencesMetadata get watchAppPreferences =>
      const WatchAppPreferencesMetadata();
  WatchAppInstallMetadata get watchAppInstall =>
      const WatchAppInstallMetadata();
  WatchProfilesMetadata get watchProfiles => const WatchProfilesMetadata();
  WatchConnectivityMetadata get watchConnectivity =>
      const WatchConnectivityMetadata();
  WatchAppleAccountMetadata get watchAppleAccount =>
      const WatchAppleAccountMetadata();
  WatchWalletMetadata get watchWallet => const WatchWalletMetadata();
  WatchReadinessMetadata get watchReadiness => const WatchReadinessMetadata();
  String? nativeFaceRequestId;

  String? get sessionPairId =>
      faceCollection.pair ??
      softwareUpdate.pair ??
      watchApps.pair ??
      watchStorage.pair ??
      watchAppPreferences.pair ??
      watchAppInstall.pair ??
      watchProfiles.pair ??
      watchConnectivity.pair ??
      watchAppleAccount.watchAccountsPair ??
      watchAppleAccount.watchAccountSyncPair ??
      watchWallet.pair ??
      watchReadiness.pair;
  String? get sessionEpoch =>
      faceCollection.epoch ??
      softwareUpdate.epoch ??
      watchApps.epoch ??
      watchStorage.epoch ??
      watchAppPreferences.epoch ??
      watchAppInstall.epoch ??
      watchProfiles.epoch ??
      watchConnectivity.epoch ??
      watchAppleAccount.watchAccountsEpoch ??
      watchAppleAccount.watchAccountSyncEpoch ??
      watchWallet.epoch ??
      watchReadiness.epoch;

  bool _sameActiveDomainSession(
    ({String? pair, String? epoch}) Function() readDomainSession,
    String pair,
    String epoch,
  ) {
    final current = readDomainSession();
    final currentPair = current.pair ?? sessionPairId;
    final currentEpoch = current.epoch ?? sessionEpoch;
    return currentPair == pair && currentEpoch == epoch;
  }

  Future<T?> _invokeDomainRead<T>(
    String method,
    T? Function(dynamic response) parse, [
    Map<String, dynamic>? args,
  ]) async {
    try {
      final response = await invokeBridgeMethod(method, args);
      return parse(response);
    } on MissingPluginException {
      return null;
    } on PlatformException {
      return null;
    }
  }

  Future<({String status, String? requestId})> _invokeSessionNativeRequest(
    String method, {
    required ({String? pair, String? epoch}) Function() readDomainSession,
    String? pairId,
    String? epoch,
    Map<String, dynamic> extraArgs = const {},
  }) {
    final current = readDomainSession();
    final pair = pairId ?? current.pair ?? sessionPairId;
    final ep = epoch ?? current.epoch ?? sessionEpoch;
    if (pair == null || pair.isEmpty || ep == null || ep.isEmpty) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _invokeNativeRequest(
      method,
      {'pairId': pair, 'epoch': ep, ...extraArgs},
      isStaleAfterCall: (status) =>
          status == 'QUEUED' &&
          !_sameActiveDomainSession(readDomainSession, pair, ep),
    );
  }

  Future<T> _invokeMappedReceipt<T>(
    String method,
    Map<String, dynamic> args, {
    required T Function(Map receipt, String status) onReceipt,
    required T Function(String status, String? errorCode, String? detail)
    onFailure,
  }) async {
    try {
      final receipt = await invokeBridgeMethod(method, args);
      if (receipt is Map && receipt['status'] is String) {
        return onReceipt(receipt, receipt['status'] as String);
      }
    } on MissingPluginException {
      return onFailure('UNAVAILABLE', null, null);
    } on PlatformException catch (e) {
      return onFailure(_statusFromPlatformException(e), e.code, e.message);
    }
    return onFailure('UNAVAILABLE', null, null);
  }

  ({String? pair, String? epoch}) _watchAppsSession() =>
      (pair: watchApps.pair, epoch: watchApps.epoch);
  ({String? pair, String? epoch}) _watchStorageSession() =>
      (pair: watchStorage.pair, epoch: watchStorage.epoch);
  ({String? pair, String? epoch}) _watchAppPrefsSession() =>
      (pair: watchAppPreferences.pair, epoch: watchAppPreferences.epoch);
  ({String? pair, String? epoch}) _watchAppInstallSession() =>
      (pair: watchAppInstall.pair, epoch: watchAppInstall.epoch);
  ({String? pair, String? epoch}) _watchProfilesSession() =>
      (pair: watchProfiles.pair, epoch: watchProfiles.epoch);

  Future<dynamic> invokeBridgeMethod(
    String method, [
    Map<String, dynamic>? args,
  ]);

  Future<String> _invokeReceiptStatus(
    String method, [
    Map<String, dynamic>? args,
  ]) async {
    try {
      final receipt = await invokeBridgeMethod(method, args);
      return receipt is Map && receipt['status'] is String
          ? receipt['status'] as String
          : 'UNAVAILABLE';
    } on MissingPluginException {
      return 'UNAVAILABLE';
    } on PlatformException catch (e) {
      return _statusFromPlatformException(e);
    }
  }

  Future<bool> _invokeExpectedStatus(
    String method,
    String expectedStatus, [
    Map<String, dynamic>? args,
  ]) async {
    try {
      final receipt = await invokeBridgeMethod(method, args);
      return receipt is Map && receipt['status'] == expectedStatus;
    } on MissingPluginException {
      return false;
    } on PlatformException {
      return false;
    }
  }

  Future<bool> _invokeConfirmed(String method, [Map<String, dynamic>? args]) =>
      // A Binder queue receipt or an IDS ACK does not establish Watch-local effect.
      _invokeExpectedStatus(method, 'APPLIED', args);

  Future<({String status, String? requestId})> _invokeNativeRequest(
    String method,
    Map<String, dynamic> args, {
    required bool Function(String status) isStaleAfterCall,
  }) async {
    try {
      final receipt = await invokeBridgeMethod(method, args);
      final status = receipt is Map ? receipt['status'] : null;
      final request = _readNativeRequestId(receipt);
      if (status is String &&
          _validQueueStatuses.contains(status) &&
          (status != 'QUEUED' || request != null)) {
        if (isStaleAfterCall(status)) {
          return (status: 'UNKNOWN', requestId: request);
        }
        return (status: status, requestId: request);
      }
    } on MissingPluginException {
      return (status: 'UNAVAILABLE', requestId: null);
    } on PlatformException catch (e) {
      return (status: _statusFromPlatformException(e), requestId: null);
    }
    return (status: 'UNAVAILABLE', requestId: null);
  }

  Future<String> updateSoftware(
    String method,
    SoftwareUpdateState baseline,
  ) async {
    if (!const {
          'querySoftwareUpdate',
          'checkSoftwareUpdate',
          'resetSoftwareUpdateCheckpoint',
          'downloadSoftwareUpdate',
          'installSoftwareUpdate',
          'acceptSoftwareUpdateTerms',
        }.contains(method) ||
        !baseline.canQuery ||
        baseline.pair != softwareUpdate.pair ||
        baseline.epoch != softwareUpdate.epoch ||
        !softwareUpdate.canQuery) {
      return 'UNAVAILABLE';
    }
    final now = DateTime.now().millisecondsSinceEpoch;
    if (method == 'downloadSoftwareUpdate' &&
            !softwareUpdate.canDownload(now) ||
        method == 'installSoftwareUpdate' && !softwareUpdate.canInstall(now) ||
        method == 'resetSoftwareUpdateCheckpoint' &&
            (!softwareUpdate.installAttempted ||
                const {
                  'DOWNLOADING_PREPARING',
                  'WAITING_PREPARATION',
                  'WAITING_INSTALLATION',
                  'INSTALLING',
                  'VERIFYING_RESTART',
                }.contains(softwareUpdate.phase)) ||
        !method.startsWith('query') &&
            !method.startsWith('check') &&
            method != 'resetSoftwareUpdateCheckpoint' &&
            baseline.targetBuild != softwareUpdate.targetBuild) {
      return 'REJECTED';
    }
    try {
      final receipt = await invokeBridgeMethod(method, {
        'pairId': baseline.pair,
        'epoch': baseline.epoch,
        if (method != 'resetSoftwareUpdateCheckpoint')
          'build': ?baseline.targetBuild,
      });
      if (!softwareUpdate.canQuery ||
          baseline.epoch != softwareUpdate.epoch ||
          baseline.pair != softwareUpdate.pair) {
        return 'UNKNOWN';
      }
      final status = receipt is Map ? receipt['status'] : null;
      return _validQueueStatuses.contains(status)
          ? status as String
          : 'UNKNOWN';
    } on PlatformException catch (e) {
      return _statusFromPlatformException(e);
    } on MissingPluginException {
      return 'UNAVAILABLE';
    }
  }

  /// Reads the pending software update terms text from Bridge (`termsUtf8`) or
  /// desktop Rust (`terms`) bound to the observed pair, epoch, and target build.
  Future<String?> readSoftwareUpdateTerms(SoftwareUpdateState baseline) async {
    if (!baseline.canQuery ||
        baseline.targetBuild == null ||
        !softwareUpdate.canQuery ||
        baseline.pair != softwareUpdate.pair ||
        baseline.epoch != softwareUpdate.epoch) {
      return null;
    }
    try {
      final receipt = await invokeBridgeMethod('readSoftwareUpdateTerms', {
        'pairId': baseline.pair,
        'epoch': baseline.epoch,
        'build': baseline.targetBuild,
      });
      if (!softwareUpdate.canQuery ||
          baseline.pair != softwareUpdate.pair ||
          baseline.epoch != softwareUpdate.epoch ||
          receipt is! Map ||
          receipt['status'] != 'OK') {
        return null;
      }
      final rawBytes = receipt['termsUtf8'];
      if (rawBytes is Uint8List) {
        if (rawBytes.isEmpty) return null;
        return utf8.decode(rawBytes, allowMalformed: false);
      }
      final rawText = receipt['terms'];
      if (rawText is String && rawText.isNotEmpty) {
        return rawText;
      }
    } on FormatException {
      return null;
    } on PlatformException {
      return null;
    } on MissingPluginException {
      return null;
    }
    return null;
  }

  // ---- Faces, Monogram & Pigment (implemented in bridge_commands_faces.dart) ----

  Future<({String status, String? requestId})> setNativeMonogram(
    String text,
    NativeMonogramMirror baseline,
  ) => _setNativeMonogramImpl(text, baseline);

  /// Manual deltas only. A queue receipt/IDS ACK cannot establish Watch state.
  Future<({String status, String? requestId})> setNativePigmentVisibility(
    Map<String, bool> changes, {
    required NativePigmentBaseline baseline,
  }) => _setNativePigmentVisibilityImpl(changes, baseline: baseline);

  /// Queue receipt only; inventory changes only on a committed Watch observation.
  Future<String> refreshFaceCollection() => _refreshFaceCollectionImpl();

  /// Native queue receipt only. The selected UUID is confirmed by collection observations.
  Future<({String status, String? faceId})> selectNativeFace(String faceId) =>
      _selectNativeFaceImpl(faceId);

  Future<({String status, String? faceId})> duplicateNativeFace(
    String source,
  ) => _duplicateNativeFaceImpl(source);

  Future<({String status, String? faceId})> removeNativeFace(String id) =>
      _removeNativeFaceImpl(id);

  Future<({String status, String? faceId})> reorderNativeFaces(
    List<String> ids,
  ) => _reorderNativeFacesImpl(ids);

  Future<({String status, String? faceId})> updateNativeFace(
    String id,
    Uint8List configuration,
  ) => _updateNativeFaceImpl(id, configuration);

  Future<({String status, String? faceId})> addNativeFace(Uint8List archive) =>
      _addNativeFaceImpl(archive);

  Future<({String status, String? faceId})> replaceNativeFaceResources(
    String id,
    Uint8List archive,
    String baselineHash,
  ) => _replaceNativeFaceResourcesImpl(id, archive, baselineHash);

  Future<Uint8List?> exportNativeFace(String id, String pair, String epoch) =>
      _exportNativeFaceImpl(id, pair, epoch);

  // ---- Discovery, Pairing, Health & Core Watch Settings ----

  /// Queue receipt only. Initiates nearby Watch discovery with optional strategy IDs.
  Future<String> discoverWatches({List<int>? strategies}) =>
      _invokeReceiptStatus(
        'discoverWatches',
        strategies != null && strategies.isNotEmpty
            ? {'strategies': List<int>.of(strategies)}
            : null,
      );

  /// Queue receipt only. Initiates pairing with optional strategy IDs.
  Future<String> beginPairing({List<int>? strategies}) => _invokeReceiptStatus(
    'beginPairing',
    strategies != null && strategies.isNotEmpty
        ? {'strategies': List<int>.of(strategies)}
        : null,
  );

  /// Queue receipt only. Actual device info arrives separately on deviceStream.
  Future<String> refreshDeviceInfo() =>
      _invokeReceiptStatus('refreshWatchState');

  /// Queue receipt only. Triggers an on-demand read-only Health Changes pull.
  Future<String> pullHealth() => _invokeReceiptStatus('pullHealth');

  Future<bool> setHealthConnectExport(bool value) => _invokeExpectedStatus(
    'setHealthConnectExport',
    'STORED',
    {'value': value},
  );

  Future<bool> requestHealthConnectPermissions() =>
      _invokeExpectedStatus('requestHealthConnectPermissions', 'OPENED');

  Future<String> retryHealthConnectExport() =>
      _invokeReceiptStatus('retryHealthConnectExport');

  Future<String> backfillHealthHistory() =>
      _invokeReceiptStatus('backfillHealthHistory');

  /// Starts low-latency live Watch Heart Rate polling + instant speculative HR delivery.
  Future<String> startLiveHeartRate() =>
      _invokeReceiptStatus('startLiveHeartRate');

  /// Stops active live Watch Heart Rate polling.
  Future<String> stopLiveHeartRate() =>
      _invokeReceiptStatus('stopLiveHeartRate');

  /// Sends native watchOS NanoSync Message ID 8 (StartWorkoutApp) to wake Watch optical PPG.
  Future<String> triggerHeartRateMeasurement() =>
      _invokeReceiptStatus('triggerHeartRateMeasurement');

  /// Delivery receipt only (`QUEUED` online, `STORED` offline, `REJECTED`/`UNAVAILABLE`).
  /// Current values arrive as separate Watch or Bridge observations.
  Future<String> setWatchSetting(NativeWatchSetting setting, Object value) {
    final normalized = setting.normalizeValue(value);
    if (normalized == null) {
      return Future.value('REJECTED');
    }
    return _invokeReceiptStatus('setWatchSetting', {
      'setting': setting.wireName,
      'value': normalized,
    });
  }

  /// Pushes the ordered Watch Weather saved-city list (`<= 50` cities,
  /// `<= 32 KiB`). Returns a correlated delivery receipt tracked to `APP_ACK`.
  Future<({String status, String? requestId})> setWeatherCities(
    List<WeatherCity> cities,
  ) {
    if (cities.length > WeatherCity.maxCities) {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    final sanitized = WeatherCity.sanitizeList(cities);
    if (sanitized.length != cities.length) {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    final encoded = WeatherCity.encodeList(sanitized);
    if (utf8.encode(encoded).length > WeatherCity.maxJsonBytes) {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    final startPair = sessionPairId;
    final startEpoch = sessionEpoch;
    return _invokeNativeRequest(
      'setWeatherCities',
      {'cities': encoded},
      isStaleAfterCall: (status) =>
          status == 'QUEUED' &&
          ((startPair != null && sessionPairId != startPair) ||
              (startEpoch != null && sessionEpoch != startEpoch)),
    );
  }

  Map<String, dynamic> _sessionArgs() {
    final pairId = sessionPairId;
    final epoch = sessionEpoch;
    return {
      if (pairId != null && pairId.isNotEmpty) 'pairId': pairId,
      if (epoch != null && epoch.isNotEmpty) 'epoch': epoch,
    };
  }

  /// Triggers a test vibration / ping on the watch and returns the queue receipt.
  Future<String> pingWatch() => _invokeReceiptStatus('pingWatch');

  /// Requests an ordinary non-destructive Apple Watch restart.
  Future<String> rebootWatch() =>
      _invokeReceiptStatus('rebootWatch', _sessionArgs());

  // ---- Watch Apps, Storage, App Prefs, Profiles & WatchConnectivity (bridge_commands_apps.dart) ----

  /// Loads the on-demand live or offline cached Watch app catalog.
  Future<WatchAppCatalog?> getWatchApps() => _getWatchAppsImpl();

  /// Requests an on-demand AppConduit reunion/appInfo/removability refresh.
  Future<({String status, String? requestId})> refreshWatchApps({
    String? pairId,
    String? epoch,
  }) => _refreshWatchAppsImpl(pairId: pairId, epoch: epoch);

  /// Requests uninstalling a Watch app (`T=3`), gated by live removability.
  Future<({String status, String? requestId})> uninstallWatchApp(
    String bundleId, {
    String? pairId,
    String? epoch,
  }) => _uninstallWatchAppImpl(bundleId, pairId: pairId, epoch: epoch);

  /// Requests reinstalling an available built-in Apple Watch system app (`T=21`).
  Future<({String status, String? requestId})> installSystemWatchApp(
    String bundleId, {
    String? pairId,
    String? epoch,
  }) => _installSystemWatchAppImpl(bundleId, pairId: pairId, epoch: epoch);

  /// Loads the on-demand live or offline cached Watch storage usage snapshot.
  Future<WatchStorageSnapshot?> getWatchStorage() => _getWatchStorageImpl();

  /// Requests an on-demand `NSSUsage` storage scan from the connected Watch.
  Future<({String status, String? requestId})> refreshWatchStorage({
    String? pairId,
    String? epoch,
  }) => _refreshWatchStorageImpl(pairId: pairId, epoch: epoch);

  /// Requests purging cache for a Watch app (`NSSUsagePurgeBundleReqMsg`).
  Future<({String status, String? requestId})> purgeWatchStorageCache(
    String bundleId, {
    String? pairId,
    String? epoch,
  }) => _purgeWatchStorageCacheImpl(bundleId, pairId: pairId, epoch: epoch);

  /// Loads the on-demand live or offline cached Watch app preferences & layout snapshot.
  Future<WatchAppPreferencesSnapshot?> getWatchAppPreferences() =>
      _getWatchAppPreferencesImpl();

  /// Submits a structured Watch app preference or layout JSON delta (`UPDATE_WATCH_APP_PREF`).
  Future<({String status, String? requestId})> updateWatchAppPreferences(
    String payloadJson, {
    String? pairId,
    String? epoch,
  }) =>
      _updateWatchAppPreferencesImpl(payloadJson, pairId: pairId, epoch: epoch);

  /// Loads the latest live Watch provisioning profiles snapshot.
  Future<WatchProfilesSnapshot?> getWatchProfiles() => _getWatchProfilesImpl();

  /// Requests fetching provisioning profiles from Apple Watch (`T=8/9`).
  Future<({String status, String? requestId})> refreshWatchProfiles({
    String? pairId,
    String? epoch,
  }) => _refreshWatchProfilesImpl(pairId: pairId, epoch: epoch);

  /// Installs a `.mobileprovision` file (`<= 128 KiB`) onto Apple Watch (`T=6/7`).
  Future<({String status, String? requestId})> installWatchProfile({
    required Uint8List profileBytes,
    required String sha256,
    String? pairId,
    String? epoch,
  }) => _installWatchProfileImpl(
    profileBytes: profileBytes,
    sha256: sha256,
    pairId: pairId,
    epoch: epoch,
  );

  /// Removes a provisioning profile from Apple Watch by UUID (`T=12/13`).
  Future<({String status, String? requestId})> removeWatchProfile(
    String profileUuid, {
    String? pairId,
    String? epoch,
  }) => _removeWatchProfileImpl(profileUuid, pairId: pairId, epoch: epoch);

  /// Loads the combined live or offline-pair WatchConnectivity (`wcd`) state.
  Future<WatchConnectivityState?> getWatchConnectivityState() =>
      _getWatchConnectivityStateImpl();

  /// Approves a third-party plugin binding for the active paired Apple Watch.
  /// On Desktop, returns a one-time `clientToken` that callers must NOT persist in app state.
  Future<
    ({
      String status,
      String? bindingId,
      String? watchAppBundleId,
      String? clientToken,
      String? endpoint,
      String? errorCode,
    })
  >
  approveWatchConnectivityPlugin({
    required String pairId,
    required String watchAppBundleId,
    String? androidPackage,
    String? certSha256,
    String? displayName,
    String? pluginName,
  }) => _approveWatchConnectivityPluginImpl(
    pairId: pairId,
    watchAppBundleId: watchAppBundleId,
    androidPackage: androidPackage,
    certSha256: certSha256,
    displayName: displayName,
    pluginName: pluginName,
  );

  /// Revokes a WatchConnectivity plugin binding and disconnects active clients.
  Future<({String status, String? bindingId, String? errorCode})>
  revokeWatchConnectivityPlugin({
    required String pairId,
    required String bindingId,
  }) =>
      _revokeWatchConnectivityPluginImpl(pairId: pairId, bindingId: bindingId);

  /// Desktop-only: rotates a plugin's CSPRNG token and disconnects active clients.
  Future<
    ({String status, String? bindingId, String? clientToken, String? errorCode})
  >
  rotateWatchConnectivityToken({
    required String pairId,
    required String bindingId,
  }) => _rotateWatchConnectivityTokenImpl(pairId: pairId, bindingId: bindingId);

  // ---- Watch App Installer (.ipa uploads, implemented in bridge_commands_install.dart) ----

  /// Starts a chunked WatchKit `.ipa` upload session (`<= 128 MiB`).
  Future<
    ({
      String status,
      String? uploadId,
      int? byteOffset,
      int? totalBytes,
      String? errorCode,
      String? detail,
    })
  >
  beginWatchAppUpload({
    required String pairId,
    required String epoch,
    required int totalBytes,
    required String sha256,
  }) => _beginWatchAppUploadImpl(
    pairId: pairId,
    epoch: epoch,
    totalBytes: totalBytes,
    sha256: sha256,
  );

  /// Appends a sequential `<= 64 KiB` chunk to an active `.ipa` upload session.
  Future<
    ({
      String status,
      int? byteOffset,
      int? totalBytes,
      String? errorCode,
      String? detail,
    })
  >
  appendWatchAppUpload({
    required String pairId,
    required String epoch,
    required String uploadId,
    required int byteOffset,
    required Uint8List chunk,
  }) => _appendWatchAppUploadImpl(
    pairId: pairId,
    epoch: epoch,
    uploadId: uploadId,
    byteOffset: byteOffset,
    chunk: chunk,
  );

  /// Finalizes a chunked `.ipa` upload and queues Watch installation.
  /// Pre-flight metadata fields (`bundleId`, `displayName`, `shortVersion`,
  /// `profileUdidStatus`) are optional and populated inline on Android.
  Future<
    ({
      String status,
      String? requestId,
      String? uploadId,
      String? bundleId,
      String? displayName,
      String? shortVersion,
      WatchAppProfileUdidStatus? profileUdidStatus,
      String? errorCode,
      String? detail,
    })
  >
  finishWatchAppUpload({
    required String pairId,
    required String epoch,
    required String uploadId,
    required String sha256,
  }) => _finishWatchAppUploadImpl(
    pairId: pairId,
    epoch: epoch,
    uploadId: uploadId,
    sha256: sha256,
  );

  /// Discards an incomplete `.ipa` upload session.
  Future<void> cancelWatchAppUpload(String uploadId) =>
      _cancelWatchAppUploadImpl(uploadId);

  /// Desktop-only fast-path staging a validated local `.ipa` file path (`<= 4 MiB` from UI).
  Future<
    ({
      String status,
      String? requestId,
      String? uploadId,
      String? errorCode,
      String? detail,
    })
  >
  installWatchAppFromPath({
    required String pairId,
    required String epoch,
    required String filePath,
  }) => _installWatchAppFromPathImpl(
    pairId: pairId,
    epoch: epoch,
    filePath: filePath,
  );

  /// Requests cancelling an active Watch app installation (`T=7`).
  Future<({String status, String? requestId})> cancelWatchAppInstall({
    String? pairId,
    String? epoch,
  }) => _cancelWatchAppInstallImpl(pairId: pairId, epoch: epoch);

  /// Loads the latest live Watch app installation state snapshot.
  Future<WatchAppInstallState?> getWatchAppInstallState() =>
      _getWatchAppInstallStateImpl();

  // ---- Sysdiagnose, Clock, Wi-Fi & Phone Control ----

  /// Requests the Watch's current sysdiagnose archive inventory.
  Future<String> listWatchSysdiagnose() =>
      _invokeReceiptStatus('listWatchSysdiagnose', _sessionArgs());

  /// Starts a non-destructive Watch sysdiagnose diagnostic capture.
  Future<String> collectWatchSysdiagnose() =>
      _invokeReceiptStatus('collectWatchSysdiagnose', _sessionArgs());

  /// Direct Watch alarm CRUD (`create`, `enable`, `disable`, `update`, `delete`).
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
  }) => _invokeReceiptStatus('clockAlarmAction', {
    'pairId': pairId,
    'epoch': epoch,
    'action': action,
    'alarmId': ?alarmId,
    'hour': ?hour,
    'minute': ?minute,
    'days': ?days,
    'enabled': ?enabled,
    'label': ?label,
  });

  /// Stores encrypted Wi-Fi credentials in Bridge for watch setup / sync.
  Future<String> saveWifiCredentials({
    required String ssid,
    required String password,
    String? security,
    bool? hidden,
  }) => _invokeReceiptStatus('saveWifiCredentials', {
    'ssid': ssid,
    'password': password,
    'security': ?security,
    'hidden': ?hidden,
  });

  /// Queues Wi-Fi credentials sync to the connected Watch (inline or saved).
  Future<String> syncWifi({
    String? ssid,
    String? password,
    String? security,
    bool? hidden,
  }) => _invokeReceiptStatus(
    'syncWifi',
    ssid != null && password != null
        ? {
            'ssid': ssid,
            'password': password,
            'security': ?security,
            'hidden': ?hidden,
          }
        : null,
  );

  Future<bool> stopPhonePing() =>
      _invokeExpectedStatus('stopPhonePing', 'STOPPED');

  Future<bool> requestPhoneFlashPermission() =>
      // OPENED means only the permission screen opened, never that permission was granted.
      _invokeExpectedStatus('requestPhoneFlashPermission', 'OPENED');

  /// Unpairs the current Apple Watch and wipes keys.
  Future<bool> unpairWatch() => _invokeConfirmed('unpairWatch');

  /// Opens Bridge's transparent credential prompt (`enable` or `reset`) for
  /// Unlock Android with Apple Watch.
  Future<bool> openWatchUnlockPrompt(String action) {
    if (action != 'enable' && action != 'reset') {
      return Future.value(false);
    }
    return _invokeExpectedStatus('openWatchUnlockSettings', 'OPENED', {
      'action': action,
    });
  }

  Future<bool> openWatchUnlockSettings() => openWatchUnlockPrompt('enable');

  /// Reads the combined Watch Unlock status snapshot from Bridge.
  Future<Map<String, dynamic>> getWatchUnlockStatus() async {
    try {
      final result = await invokeBridgeMethod('getWatchUnlockStatus');
      if (result is Map && result['status'] == 'OK') {
        return {
          for (final entry in result.entries)
            if (entry.key is String) entry.key as String: entry.value,
        };
      }
    } on MissingPluginException {
      return const {'status': 'UNAVAILABLE'};
    } on PlatformException {
      return const {'status': 'UNAVAILABLE'};
    }
    return const {'status': 'UNAVAILABLE'};
  }

  /// Disables Android TrustAgent unlock with Apple Watch.
  Future<bool> disableWatchUnlock() =>
      _invokeExpectedStatus('disableWatchUnlock', 'DISABLED');

  /// Starts Phone-unlocks-Watch setup and returns Bridge's exact receipt status.
  Future<String> startUnlockWatchWithPhone() async {
    try {
      final receipt = await invokeBridgeMethod('startUnlockWatchWithPhone');
      final status = receipt is Map ? receipt['status'] : null;
      return status is String && status.isNotEmpty ? status : 'UNAVAILABLE';
    } on MissingPluginException {
      return 'UNAVAILABLE';
    } on PlatformException {
      return 'UNAVAILABLE';
    }
  }

  /// Disables Phone-unlocks-Watch and clears stored keys (works offline too).
  Future<bool> stopUnlockWatchWithPhone() =>
      _invokeExpectedStatus('stopUnlockWatchWithPhone', 'STOPPED');

  /// Stores the "Unlock Watch when put on wrist" preference on Bridge.
  Future<bool> setUnlockWatchWhenWorn(bool value) => _invokeExpectedStatus(
    'setUnlockWatchWhenWorn',
    'STORED',
    {'value': value},
  );

  // ---- Notification Relay & Call Relay (bridge_commands_notifications.dart) ----

  Future<bool> requestNotificationAccess() => _requestNotificationAccessImpl();

  Future<String> setNotificationRelay(
    bool enabled, {
    String? packageName,
    String? mode,
  }) =>
      _setNotificationRelayImpl(enabled, packageName: packageName, mode: mode);

  Future<String> setNotificationScreenOnMode(NotificationScreenOnMode mode) =>
      _setNotificationScreenOnModeImpl(mode);

  Future<String> setNotificationMirrorDnd(bool enabled) =>
      _setNotificationMirrorDndImpl(enabled);

  Future<String> setWatchNotificationSetting(String setting, bool enabled) =>
      _setWatchNotificationSettingImpl(setting, enabled);

  Future<String> setNotificationAppConfig({
    required String packageName,
    int? alertLevel,
    int? grouping,
    bool? soundEnabled,
  }) => _setNotificationAppConfigImpl(
    packageName: packageName,
    alertLevel: alertLevel,
    grouping: grouping,
    soundEnabled: soundEnabled,
  );

  Future<String> setBulkNotificationApps({
    required bool enabled,
    List<String>? packages,
  }) => _setBulkNotificationAppsImpl(enabled: enabled, packages: packages);

  Future<NotificationAppCatalog?> listNotificationApps() =>
      _listNotificationAppsImpl();

  /// Fetches up to 32 PNG app icons in a single bounded IPC batch.
  Future<({Map<String, Uint8List> icons, bool capped, bool ok})>
  getNotificationAppIcons(List<String> packages) =>
      _getNotificationAppIconsImpl(packages);

  Future<NotificationDiagnosticsSnapshot?> loadNotificationDiagnostics() =>
      _loadNotificationDiagnosticsImpl();

  Future<String> retryPendingNotifications() =>
      _retryPendingNotificationsImpl();

  Future<({String status, String? requestId})> queueNotificationTest(
    String? title,
    String? message, {
    String? sectionDisplayName,
    String? sectionId,
  }) => _queueNotificationTestImpl(
    title,
    message,
    sectionDisplayName: sectionDisplayName,
    sectionId: sectionId,
  );

  /// True means accepted into the phone queue, never confirmed Watch display.
  Future<bool> sendNotificationTest(
    String title,
    String message, {
    String? sectionDisplayName,
    String? sectionId,
  }) => _sendNotificationTestImpl(
    title,
    message,
    sectionDisplayName: sectionDisplayName,
    sectionId: sectionId,
  );

  /// Sends incoming call notification to Apple Watch (com.apple.private.alloy.telephony).
  Future<bool> triggerIncomingCall(
    String callerName,
    String callerNumber, {
    bool isVideo = false,
  }) => _triggerIncomingCallImpl(callerName, callerNumber, isVideo: isVideo);

  /// Responds to watch call action (answer/decline).
  Future<void> handleCallAction(String callId, int action) =>
      _handleCallActionImpl(callId, action);
}
