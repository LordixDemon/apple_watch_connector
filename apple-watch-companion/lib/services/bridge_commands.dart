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
import '../models/watch_storage.dart';
import '../models/watch_wallet.dart';
import 'native_monogram_text_rules.dart';

/// Commands return delivery receipts; only observations establish Watch state.
mixin BridgeCommands {
  static final RegExp _uuidPattern = RegExp(
    r'^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$',
  );
  static final RegExp _sha256Pattern = RegExp(r'^[0-9a-f]{64}$');
  static final RegExp _controlCharsPattern = RegExp(r'[\x00-\x1f\x7f-\x9f]');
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
      value is String && _uuidPattern.hasMatch(value) ? value : null;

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
    T? Function(dynamic response) parse,
  ) async {
    try {
      final response = await invokeBridgeMethod(method);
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
  ({String? pair, String? epoch}) _watchAccountSession() => (
    pair:
        watchAppleAccount.watchAccountsPair ??
        watchAppleAccount.watchAccountSyncPair,
    epoch:
        watchAppleAccount.watchAccountsEpoch ??
        watchAppleAccount.watchAccountSyncEpoch,
  );
  ({String? pair, String? epoch}) _watchWalletSession() =>
      (pair: watchWallet.pair, epoch: watchWallet.epoch);

  Future<WatchWalletCommandReceipt> _invokeWalletReceipt(
    String method, [
    Map<String, dynamic>? args,
  ]) async {
    try {
      final receipt = await invokeBridgeMethod(method, args);
      return WatchWalletCommandReceipt.fromBridge(receipt);
    } on MissingPluginException {
      return const WatchWalletCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
      );
    } on PlatformException catch (e) {
      return WatchWalletCommandReceipt(
        status: _statusFromPlatformException(e),
        accepted: false,
        errorCode: e.code,
      );
    }
  }

  static Uint8List _encodeSecretUtf8(String value) =>
      Uint8List.fromList(utf8.encode(value));

  static void _zeroSecretBytes(Uint8List? bytes) {
    if (bytes != null) {
      bytes.fillRange(0, bytes.length, 0);
    }
  }

  Future<AppleAccountCommandReceipt> _invokeAppleAccountReceipt(
    String method, [
    Map<String, dynamic>? args,
  ]) async {
    try {
      final receipt = await invokeBridgeMethod(method, args);
      return AppleAccountCommandReceipt.fromBridge(receipt);
    } on MissingPluginException {
      return const AppleAccountCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
      );
    } on PlatformException catch (e) {
      return AppleAccountCommandReceipt(
        status: _statusFromPlatformException(e),
        accepted: false,
        errorCode: e.code,
      );
    }
  }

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
        !method.startsWith('query') &&
            !method.startsWith('check') &&
            baseline.targetBuild != softwareUpdate.targetBuild) {
      return 'REJECTED';
    }
    try {
      final receipt = await invokeBridgeMethod(method, {
        'pairId': baseline.pair,
        'epoch': baseline.epoch,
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

  Future<({String status, String? requestId})> setNativeMonogram(
    String text,
    NativeMonogramMirror baseline,
  ) async {
    if (!NativeMonogramTextRules.valid(text) ||
        monogramMirror == null ||
        !baseline.sameBaseline(monogramMirror!) ||
        !baseline.canWrite(DateTime.now().millisecondsSinceEpoch) ||
        !_sameConnectedPairEpoch(baseline.pair, baseline.epoch)) {
      return (status: 'REJECTED', requestId: null);
    }
    return _invokeNativeRequest(
      'setNativeMonogram',
      {
        'pairId': baseline.pair,
        'epoch': baseline.epoch,
        'revision': baseline.revision,
        'text': text,
      },
      isStaleAfterCall: (_) =>
          !_sameConnectedPairEpoch(baseline.pair, baseline.epoch),
    );
  }

  /// Manual deltas only. A queue receipt/IDS ACK cannot establish Watch state.
  Future<({String status, String? requestId})> setNativePigmentVisibility(
    Map<String, bool> changes, {
    required NativePigmentBaseline baseline,
  }) async {
    if (baseline is! NativePigmentMirror ||
        baseline.automatic?.known != true ||
        pigmentMirror == null ||
        !samePigmentBaseline(baseline, pigmentMirror!) ||
        !baseline.canWrite(DateTime.now().millisecondsSinceEpoch) ||
        !baseline.connected ||
        !baseline.known ||
        !_sameConnectedPairEpoch(baseline.pair, baseline.epoch) ||
        changes.isEmpty ||
        changes.length > 1023 ||
        changes.keys.any(
          (name) =>
              name.isEmpty ||
              name.length > 256 ||
              name.contains(':') ||
              _controlCharsPattern.hasMatch(name),
        )) {
      return (status: 'REJECTED', requestId: null);
    }
    return _invokeNativeRequest(
      'setNativePigmentVisibility',
      {
        'pairId': baseline.pair,
        'epoch': baseline.epoch,
        'sourceTimestamp': baseline.sourceTimestamp,
        'expectedNames': baseline.names,
        'automaticTimestamp': baseline.automatic!.sourceTimestamp,
        'expectedAutomaticNames': baseline.automatic!.names,
        'changes': Map<String, bool>.of(changes),
      },
      isStaleAfterCall: (status) =>
          status == 'QUEUED' &&
          !_sameConnectedPairEpoch(baseline.pair, baseline.epoch),
    );
  }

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

  /// Queue receipt only; inventory changes only on a committed Watch observation.
  Future<String> refreshFaceCollection() async {
    try {
      final receipt = await invokeBridgeMethod('refreshFaceCollection');
      nativeFaceRequestId = _readNativeRequestId(receipt);
      return receipt is Map && receipt['status'] is String
          ? receipt['status'] as String
          : 'UNAVAILABLE';
    } on MissingPluginException {
      return 'UNAVAILABLE';
    } on PlatformException catch (e) {
      return _statusFromPlatformException(e);
    }
  }

  /// Native queue receipt only. The selected UUID is confirmed by collection observations.
  Future<({String status, String? faceId})> selectNativeFace(String faceId) =>
      _queueNativeFace('setActiveFace', {'faceId': faceId});

  Future<({String status, String? faceId})> duplicateNativeFace(
    String source,
  ) => _queueNativeFace('duplicateNativeFace', {'sourceFaceId': source});

  Future<({String status, String? faceId})> removeNativeFace(String id) =>
      _queueNativeFace('removeNativeFace', {'faceId': id});

  Future<({String status, String? faceId})> reorderNativeFaces(
    List<String> ids,
  ) => _queueNativeFace('reorderNativeFaces', {'faceIds': ids});

  Future<({String status, String? faceId})> updateNativeFace(
    String id,
    Uint8List configuration,
  ) => _queueNativeFace('updateNativeFace', {
    'faceId': id,
    'configuration': configuration,
  });

  Future<({String status, String? faceId})> addNativeFace(Uint8List archive) =>
      _stageNativeFace(archive);

  Future<({String status, String? faceId})> replaceNativeFaceResources(
    String id,
    Uint8List archive,
    String baselineHash,
  ) => _stageNativeFace(archive, faceId: id, baselineHash: baselineHash);

  Future<({String status, String? faceId})> _stageNativeFace(
    Uint8List archive, {
    String? faceId,
    String? baselineHash,
  }) async {
    if (faceId == null && archive.length <= 128 * 1024) {
      return _queueNativeFace('addNativeFace', {'archive': archive});
    }
    if (archive.length > 16 * 1024 * 1024 ||
        faceCollection.pair == null ||
        faceCollection.epoch == null) {
      return (status: 'REJECTED', faceId: null);
    }
    final pair = faceCollection.pair!, epoch = faceCollection.epoch!;
    String? upload;
    bool queued = false;
    try {
      final start = await invokeBridgeMethod('beginNativeFaceImport', {
        'pairId': pair,
        'epoch': epoch,
        'total': archive.length,
        'faceId': ?faceId,
        'baselineHash': ?baselineHash,
      });
      if (start is! Map ||
          start['status'] != 'UPLOADING' ||
          start['uploadId'] is! String) {
        return (status: 'UNAVAILABLE', faceId: null);
      }
      upload = start['uploadId'] as String;
      var offset = 0;
      while (offset < archive.length) {
        if (!_sameConnectedPairEpoch(pair, epoch)) {
          return (status: 'UNAVAILABLE', faceId: null);
        }
        final end = (offset + 65536).clamp(0, archive.length);
        final result = await invokeBridgeMethod('appendNativeFaceImport', {
          'pairId': pair,
          'epoch': epoch,
          'uploadId': upload,
          'offset': offset,
          'chunk': Uint8List.sublistView(archive, offset, end),
        });
        if (result is! Map ||
            result['status'] != 'UPLOADING' ||
            result['offset'] != end) {
          return (status: 'REJECTED', faceId: null);
        }
        offset = end;
      }
      final result = await _queueNativeFace('finishNativeFaceImport', {
        'pairId': pair,
        'epoch': epoch,
        'uploadId': upload,
      });
      queued = result.status == 'QUEUED' || result.status == 'UNKNOWN';
      return result;
    } on PlatformException catch (e) {
      return (status: _statusFromPlatformException(e), faceId: null);
    } on MissingPluginException {
      return (status: 'UNAVAILABLE', faceId: null);
    } finally {
      if (upload != null && !queued) {
        try {
          await invokeBridgeMethod('cancelNativeFaceImport', {
            'uploadId': upload,
          });
        } on PlatformException {
          // Bridge also expires incomplete transfers.
        } on MissingPluginException {
          // Bridge channel unavailable on non-Android hosts or unit tests.
        }
      }
    }
  }

  Future<Uint8List?> exportNativeFace(
    String id,
    String pair,
    String epoch,
  ) async {
    try {
      final bytes = BytesBuilder(copy: false);
      String? hash;
      int? total;
      do {
        if (!_sameConnectedPairEpoch(pair, epoch)) return null;
        final value = await invokeBridgeMethod('exportNativeFace', {
          'faceId': id,
          'pairId': pair,
          'epoch': epoch,
          'offset': bytes.length,
          'sha256': ?hash,
        });
        if (value is! Map ||
            value['status'] != 'EXPORTED' ||
            value['archive'] is! Uint8List ||
            value['offset'] != bytes.length ||
            value['total'] is! int ||
            value['sha256'] is! String) {
          return null;
        }
        final chunk = value['archive'] as Uint8List;
        final reportedTotal = value['total'] as int;
        if (chunk.isEmpty ||
            chunk.length > 65536 ||
            reportedTotal < 1 ||
            reportedTotal > 16 * 1024 * 1024 ||
            total != null && total != reportedTotal ||
            hash != null && hash != value['sha256']) {
          return null;
        }
        hash = value['sha256'] as String;
        total = reportedTotal;
        if (bytes.length + chunk.length > total) return null;
        bytes.add(chunk);
      } while (bytes.length < total);
      final result = bytes.takeBytes();
      if (sha256.convert(result).toString() == hash) {
        return result;
      }
    } on PlatformException {
      return null;
    } on MissingPluginException {
      return null;
    }
    return null;
  }

  Future<({String status, String? faceId})> _queueNativeFace(
    String method,
    Map<String, dynamic> args,
  ) async {
    try {
      final receipt = await invokeBridgeMethod(method, args);
      if (receipt is Map && receipt['status'] is String) {
        nativeFaceRequestId = _readNativeRequestId(receipt);
        return (
          status: receipt['status'] as String,
          faceId: _readUuid(receipt['faceId']),
        );
      }
    } on MissingPluginException {
      return (status: 'UNAVAILABLE', faceId: null);
    } on PlatformException catch (e) {
      return (status: _statusFromPlatformException(e), faceId: null);
    }
    return (status: 'UNAVAILABLE', faceId: null);
  }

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

  /// Loads the on-demand live or offline cached Watch app catalog.
  Future<WatchAppCatalog?> getWatchApps() =>
      _invokeDomainRead('getWatchApps', WatchAppCatalog.fromBridgeResponse);

  /// Requests an on-demand AppConduit reunion/appInfo/removability refresh.
  Future<({String status, String? requestId})> refreshWatchApps({
    String? pairId,
    String? epoch,
  }) => _invokeSessionNativeRequest(
    'refreshWatchApps',
    readDomainSession: _watchAppsSession,
    pairId: pairId,
    epoch: epoch,
  );

  /// Requests uninstalling a Watch app (`T=3`), gated by live removability.
  Future<({String status, String? requestId})> uninstallWatchApp(
    String bundleId, {
    String? pairId,
    String? epoch,
  }) {
    if (!WatchAppCatalog.isValidBundleId(bundleId)) {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    return _invokeSessionNativeRequest(
      'uninstallWatchApp',
      readDomainSession: _watchAppsSession,
      pairId: pairId,
      epoch: epoch,
      extraArgs: {'bundleId': bundleId},
    );
  }

  /// Requests reinstalling an available built-in Apple Watch system app (`T=21`).
  Future<({String status, String? requestId})> installSystemWatchApp(
    String bundleId, {
    String? pairId,
    String? epoch,
  }) {
    if (!WatchAppCatalog.isValidBundleId(bundleId)) {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    return _invokeSessionNativeRequest(
      'installSystemWatchApp',
      readDomainSession: _watchAppsSession,
      pairId: pairId,
      epoch: epoch,
      extraArgs: {'bundleId': bundleId},
    );
  }

  /// Loads the on-demand live or offline cached Watch storage usage snapshot.
  Future<WatchStorageSnapshot?> getWatchStorage() => _invokeDomainRead(
    'getWatchStorage',
    WatchStorageSnapshot.fromBridgeResponse,
  );

  /// Requests an on-demand `NSSUsage` storage scan from the connected Watch.
  Future<({String status, String? requestId})> refreshWatchStorage({
    String? pairId,
    String? epoch,
  }) => _invokeSessionNativeRequest(
    'refreshWatchStorage',
    readDomainSession: _watchStorageSession,
    pairId: pairId,
    epoch: epoch,
  );

  /// Requests purging cache for a Watch app (`NSSUsagePurgeBundleReqMsg`).
  Future<({String status, String? requestId})> purgeWatchStorageCache(
    String bundleId, {
    String? pairId,
    String? epoch,
  }) {
    if (!WatchStorageSnapshot.isValidBundleId(bundleId)) {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    return _invokeSessionNativeRequest(
      'purgeWatchStorageCache',
      readDomainSession: _watchStorageSession,
      pairId: pairId,
      epoch: epoch,
      extraArgs: {'bundleId': bundleId},
    );
  }

  /// Loads the on-demand live or offline cached Watch app preferences & layout snapshot.
  Future<WatchAppPreferencesSnapshot?> getWatchAppPreferences() =>
      _invokeDomainRead(
        'getWatchAppPreferences',
        WatchAppPreferencesSnapshot.fromBridgeResponse,
      );

  /// Submits a structured Watch app preference or layout JSON delta (`UPDATE_WATCH_APP_PREF`).
  Future<({String status, String? requestId})> updateWatchAppPreferences(
    String payloadJson, {
    String? pairId,
    String? epoch,
  }) {
    if (payloadJson.isEmpty ||
        _controlCharsPattern.hasMatch(payloadJson) ||
        utf8.encode(payloadJson).length >
            WatchAppPreferencesSnapshot.maxCommandJsonBytes) {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    return _invokeSessionNativeRequest(
      'updateWatchAppPreferences',
      readDomainSession: _watchAppPrefsSession,
      pairId: pairId,
      epoch: epoch,
      extraArgs: {'payloadJson': payloadJson},
    );
  }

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
  }) {
    ({
      String status,
      String? uploadId,
      int? byteOffset,
      int? totalBytes,
      String? errorCode,
      String? detail,
    })
    fail(String status, String? errorCode, String? detail) => (
      status: status,
      uploadId: null,
      byteOffset: null,
      totalBytes: null,
      errorCode: errorCode,
      detail: detail,
    );
    if (pairId.isEmpty ||
        epoch.isEmpty ||
        totalBytes < 1 ||
        totalBytes > 128 * 1024 * 1024 ||
        !_sha256Pattern.hasMatch(sha256)) {
      return Future.value(fail('REJECTED', 'INVALID_ARGUMENT', null));
    }
    return _invokeMappedReceipt(
      'beginWatchAppUpload',
      {
        'pairId': pairId,
        'epoch': epoch,
        'totalBytes': totalBytes,
        'sha256': sha256,
      },
      onReceipt: (receipt, status) {
        final rawOffset = receipt['byteOffset'];
        final rawTotal = receipt['totalBytes'];
        return (
          status: status,
          uploadId: receipt['uploadId'] is String
              ? receipt['uploadId'] as String
              : null,
          byteOffset: rawOffset is int ? rawOffset : null,
          totalBytes: rawTotal is int ? rawTotal : null,
          errorCode: receipt['errorCode']?.toString(),
          detail: receipt['detail'] is String
              ? receipt['detail'] as String
              : null,
        );
      },
      onFailure: fail,
    );
  }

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
  }) {
    ({
      String status,
      int? byteOffset,
      int? totalBytes,
      String? errorCode,
      String? detail,
    })
    fail(String status, String? errorCode, String? detail) => (
      status: status,
      byteOffset: null,
      totalBytes: null,
      errorCode: errorCode,
      detail: detail,
    );
    if (pairId.isEmpty ||
        epoch.isEmpty ||
        !_uuidPattern.hasMatch(uploadId) ||
        byteOffset < 0 ||
        chunk.isEmpty ||
        chunk.length > 65536) {
      return Future.value(fail('REJECTED', 'INVALID_CHUNK', null));
    }
    return _invokeMappedReceipt(
      'appendWatchAppUpload',
      {
        'pairId': pairId,
        'epoch': epoch,
        'uploadId': uploadId,
        'byteOffset': byteOffset,
        'chunk': chunk,
      },
      onReceipt: (receipt, status) {
        final rawOffset = receipt['byteOffset'];
        final rawTotal = receipt['totalBytes'];
        return (
          status: status,
          byteOffset: rawOffset is int ? rawOffset : null,
          totalBytes: rawTotal is int ? rawTotal : null,
          errorCode: receipt['errorCode']?.toString(),
          detail: receipt['detail'] is String
              ? receipt['detail'] as String
              : null,
        );
      },
      onFailure: fail,
    );
  }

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
  }) {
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
    fail(String status, String? errorCode, String? detail) => (
      status: status,
      requestId: null,
      uploadId: null,
      bundleId: null,
      displayName: null,
      shortVersion: null,
      profileUdidStatus: null,
      errorCode: errorCode,
      detail: detail,
    );
    if (pairId.isEmpty ||
        epoch.isEmpty ||
        !_uuidPattern.hasMatch(uploadId) ||
        !_sha256Pattern.hasMatch(sha256)) {
      return Future.value(fail('REJECTED', 'INVALID_ARGUMENT', null));
    }
    return _invokeMappedReceipt(
      'finishWatchAppUpload',
      {
        'pairId': pairId,
        'epoch': epoch,
        'uploadId': uploadId,
        'sha256': sha256,
      },
      onReceipt: (receipt, rawStatus) {
        final requestId = _readNativeRequestId(receipt);
        final stale =
            rawStatus == 'QUEUED' &&
            !_sameActiveDomainSession(_watchAppInstallSession, pairId, epoch);
        return (
          status: stale ? 'UNKNOWN' : rawStatus,
          requestId: requestId,
          uploadId: receipt['uploadId'] is String
              ? receipt['uploadId'] as String
              : uploadId,
          bundleId: receipt['bundleId'] is String
              ? receipt['bundleId'] as String
              : null,
          displayName: receipt['displayName'] is String
              ? receipt['displayName'] as String
              : null,
          shortVersion: receipt['shortVersion'] is String
              ? receipt['shortVersion'] as String
              : null,
          profileUdidStatus: WatchAppProfileUdidStatus.fromWire(
            receipt['profileUdidStatus'],
          ),
          errorCode: receipt['errorCode']?.toString(),
          detail: receipt['detail'] is String
              ? receipt['detail'] as String
              : null,
        );
      },
      onFailure: fail,
    );
  }

  /// Discards an incomplete `.ipa` upload session.
  Future<void> cancelWatchAppUpload(String uploadId) async {
    if (!_uuidPattern.hasMatch(uploadId)) return;
    try {
      await invokeBridgeMethod('cancelWatchAppUpload', {'uploadId': uploadId});
    } on MissingPluginException {
      // Host unavailable.
    } on PlatformException {
      // Host also expires incomplete uploads automatically.
    }
  }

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
  }) {
    ({
      String status,
      String? requestId,
      String? uploadId,
      String? errorCode,
      String? detail,
    })
    fail(String status, String? errorCode, String? detail) => (
      status: status,
      requestId: null,
      uploadId: null,
      errorCode: errorCode,
      detail: detail,
    );
    if (pairId.isEmpty ||
        epoch.isEmpty ||
        filePath.isEmpty ||
        filePath.length > 4096 ||
        _controlCharsPattern.hasMatch(filePath)) {
      return Future.value(fail('REJECTED', 'INVALID_PATH', null));
    }
    return _invokeMappedReceipt(
      'installWatchAppFromPath',
      {'pairId': pairId, 'epoch': epoch, 'filePath': filePath},
      onReceipt: (receipt, rawStatus) {
        final requestId = _readNativeRequestId(receipt);
        final stale =
            rawStatus == 'QUEUED' &&
            !_sameActiveDomainSession(_watchAppInstallSession, pairId, epoch);
        return (
          status: stale ? 'UNKNOWN' : rawStatus,
          requestId: requestId,
          uploadId: receipt['uploadId'] is String
              ? receipt['uploadId'] as String
              : null,
          errorCode: receipt['errorCode']?.toString(),
          detail: receipt['detail'] is String
              ? receipt['detail'] as String
              : null,
        );
      },
      onFailure: fail,
    );
  }

  /// Requests cancelling an active Watch app installation (`T=7`).
  Future<({String status, String? requestId})> cancelWatchAppInstall({
    String? pairId,
    String? epoch,
  }) => _invokeSessionNativeRequest(
    'cancelWatchAppInstall',
    readDomainSession: _watchAppInstallSession,
    pairId: pairId,
    epoch: epoch,
  );

  /// Loads the latest live Watch app installation state snapshot.
  Future<WatchAppInstallState?> getWatchAppInstallState() => _invokeDomainRead(
    'getWatchAppInstallState',
    WatchAppInstallState.fromBridgeResponse,
  );

  /// Loads the latest live Watch provisioning profiles snapshot.
  Future<WatchProfilesSnapshot?> getWatchProfiles() => _invokeDomainRead(
    'getWatchProfiles',
    WatchProfilesSnapshot.fromBridgeResponse,
  );

  /// Requests fetching provisioning profiles from Apple Watch (`T=8/9`).
  Future<({String status, String? requestId})> refreshWatchProfiles({
    String? pairId,
    String? epoch,
  }) => _invokeSessionNativeRequest(
    'refreshWatchProfiles',
    readDomainSession: _watchProfilesSession,
    pairId: pairId,
    epoch: epoch,
  );

  /// Installs a `.mobileprovision` file (`<= 128 KiB`) onto Apple Watch (`T=6/7`).
  Future<({String status, String? requestId})> installWatchProfile({
    required Uint8List profileBytes,
    required String sha256,
    String? pairId,
    String? epoch,
  }) {
    if (profileBytes.isEmpty ||
        profileBytes.length > 128 * 1024 ||
        !_sha256Pattern.hasMatch(sha256)) {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    return _invokeSessionNativeRequest(
      'installWatchProfile',
      readDomainSession: _watchProfilesSession,
      pairId: pairId,
      epoch: epoch,
      extraArgs: {'profileBytes': profileBytes, 'sha256': sha256},
    );
  }

  /// Removes a provisioning profile from Apple Watch by UUID (`T=12/13`).
  Future<({String status, String? requestId})> removeWatchProfile(
    String profileUuid, {
    String? pairId,
    String? epoch,
  }) {
    if (!WatchProfilesSnapshot.isValidProfileUuid(profileUuid)) {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    return _invokeSessionNativeRequest(
      'removeWatchProfile',
      readDomainSession: _watchProfilesSession,
      pairId: pairId,
      epoch: epoch,
      extraArgs: {'profileUuid': profileUuid},
    );
  }

  /// Loads the combined live or offline-pair WatchConnectivity (`wcd`) state.
  Future<WatchConnectivityState?> getWatchConnectivityState() =>
      _invokeDomainRead(
        'getWatchConnectivityState',
        WatchConnectivityState.fromBridgeResponse,
      );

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
  }) {
    ({
      String status,
      String? bindingId,
      String? watchAppBundleId,
      String? clientToken,
      String? endpoint,
      String? errorCode,
    })
    fail(String status, String? errorCode, [String? _]) => (
      status: status,
      bindingId: null,
      watchAppBundleId: null,
      clientToken: null,
      endpoint: null,
      errorCode: errorCode,
    );
    if (!WatchConnectivityState.isValidUuid(pairId) ||
        !WatchConnectivityState.isValidBundleId(watchAppBundleId)) {
      return Future.value(fail('REJECTED', 'INVALID_BUNDLE_ID'));
    }
    if (androidPackage != null &&
        !WatchConnectivityState.isValidAndroidPackage(androidPackage)) {
      return Future.value(fail('REJECTED', 'INVALID_ANDROID_PACKAGE'));
    }
    if (certSha256 != null &&
        !WatchConnectivityState.isValidSha256Hex(certSha256)) {
      return Future.value(fail('REJECTED', 'INVALID_CERT_SHA256'));
    }
    if (displayName != null &&
        !WatchConnectivityState.parseOptionalText(displayName, 120).$1) {
      return Future.value(fail('REJECTED', 'INVALID_DISPLAY_NAME'));
    }
    return _invokeMappedReceipt(
      'approveWatchConnectivityPlugin',
      {
        'pairId': pairId,
        'watchAppBundleId': watchAppBundleId,
        'androidPackage': ?androidPackage,
        'certSha256': ?certSha256,
        'displayName': ?displayName,
        'pluginName': ?pluginName,
      },
      onReceipt: (receipt, status) => (
        status: status,
        bindingId: receipt['bindingId'] is String
            ? receipt['bindingId'] as String
            : null,
        watchAppBundleId: receipt['watchAppBundleId'] is String
            ? receipt['watchAppBundleId'] as String
            : null,
        clientToken: receipt['clientToken'] is String
            ? receipt['clientToken'] as String
            : null,
        endpoint: receipt['endpoint'] is String
            ? receipt['endpoint'] as String
            : null,
        errorCode: receipt['errorCode']?.toString(),
      ),
      onFailure: fail,
    );
  }

  /// Revokes a WatchConnectivity plugin binding and disconnects active clients.
  Future<({String status, String? bindingId, String? errorCode})>
  revokeWatchConnectivityPlugin({
    required String pairId,
    required String bindingId,
  }) {
    ({String status, String? bindingId, String? errorCode}) fail(
      String status,
      String? errorCode, [
      String? _,
    ]) => (status: status, bindingId: null, errorCode: errorCode);
    if (!WatchConnectivityState.isValidUuid(pairId) ||
        !WatchConnectivityState.isValidUuid(bindingId)) {
      return Future.value(fail('REJECTED', 'INVALID_ARGUMENT'));
    }
    return _invokeMappedReceipt(
      'revokeWatchConnectivityPlugin',
      {'pairId': pairId, 'bindingId': bindingId},
      onReceipt: (receipt, status) => (
        status: status,
        bindingId: receipt['bindingId'] is String
            ? receipt['bindingId'] as String
            : null,
        errorCode: receipt['errorCode']?.toString(),
      ),
      onFailure: fail,
    );
  }

  /// Desktop-only: rotates a plugin's CSPRNG token and disconnects active clients.
  Future<
    ({
      String status,
      String? bindingId,
      String? clientToken,
      String? errorCode,
    })
  >
  rotateWatchConnectivityToken({
    required String pairId,
    required String bindingId,
  }) {
    ({
      String status,
      String? bindingId,
      String? clientToken,
      String? errorCode,
    })
    fail(String status, String? errorCode, [String? _]) => (
      status: status,
      bindingId: null,
      clientToken: null,
      errorCode: errorCode,
    );
    if (!WatchConnectivityState.isValidUuid(pairId) ||
        !WatchConnectivityState.isValidUuid(bindingId)) {
      return Future.value(fail('REJECTED', 'INVALID_ARGUMENT'));
    }
    return _invokeMappedReceipt(
      'rotateWatchConnectivityToken',
      {'pairId': pairId, 'bindingId': bindingId},
      onReceipt: (receipt, status) => (
        status: status,
        bindingId: receipt['bindingId'] is String
            ? receipt['bindingId'] as String
            : null,
        clientToken: receipt['clientToken'] is String
            ? receipt['clientToken'] as String
            : null,
        errorCode: receipt['errorCode']?.toString(),
      ),
      onFailure: fail,
    );
  }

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

  Future<bool> openWatchUnlockSettings() =>
      _invokeExpectedStatus('openWatchUnlockSettings', 'OPENED');

  Future<bool> requestNotificationAccess() =>
      _invokeExpectedStatus('requestNotificationAccess', 'OPENED');

  Future<String> setNotificationRelay(
    bool enabled, {
    String? packageName,
    String? mode,
  }) => _invokeReceiptStatus('setNotificationRelay', {
    'value': enabled,
    'packageName': ?packageName,
    'mode': ?mode,
  });

  Future<String> setNotificationScreenOnMode(NotificationScreenOnMode mode) =>
      _invokeReceiptStatus('setNotificationRelay', {
        'mode': 'screenOnMode',
        'screenOnMode': mode.code,
      });

  Future<String> setNotificationMirrorDnd(bool enabled) => _invokeReceiptStatus(
    'setNotificationRelay',
    {'mode': 'mirrorDnd', 'enabled': enabled, 'value': enabled},
  );

  Future<String> setWatchNotificationSetting(String setting, bool enabled) =>
      _invokeReceiptStatus('setNotificationRelay', {
        'mode': 'watchNotificationSetting',
        'setting': setting,
        'enabled': enabled,
        'value': enabled,
      });

  Future<String> setNotificationAppConfig({
    required String packageName,
    int? alertLevel,
    int? grouping,
    bool? soundEnabled,
  }) {
    if (alertLevel == null && grouping == null && soundEnabled == null) {
      return Future.value('REJECTED');
    }
    return _invokeReceiptStatus('setNotificationRelay', {
      'mode': 'appConfig',
      'packageName': packageName,
      'alertLevel': ?alertLevel,
      'grouping': ?grouping,
      'soundEnabled': ?soundEnabled,
    });
  }

  Future<String> setBulkNotificationApps({
    required bool enabled,
    List<String>? packages,
  }) => _invokeReceiptStatus('setNotificationRelay', {
    'mode': 'bulkApps',
    'enabled': enabled,
    'value': enabled,
    'packages': ?packages,
  });

  Future<NotificationAppCatalog?> listNotificationApps() => _invokeDomainRead(
    'listNotificationApps',
    NotificationAppCatalog.fromBridge,
  );

  /// Fetches up to 32 PNG app icons in a single bounded IPC batch.
  Future<({Map<String, Uint8List> icons, bool capped, bool ok})>
  getNotificationAppIcons(List<String> packages) async {
    if (packages.isEmpty) {
      return (icons: const <String, Uint8List>{}, capped: false, ok: true);
    }
    final batch = packages.length > 32 ? packages.sublist(0, 32) : packages;
    try {
      final response = await invokeBridgeMethod('getNotificationAppIcons', {
        'packages': List<String>.of(batch),
      });
      if (response is! Map || response['status'] != 'OK') {
        return (icons: const <String, Uint8List>{}, capped: false, ok: false);
      }
      final rawIcons = response['icons'];
      final icons = <String, Uint8List>{};
      if (rawIcons is Map) {
        for (final entry in rawIcons.entries) {
          final key = entry.key;
          final value = entry.value;
          if (key is String &&
              value is Uint8List &&
              value.isNotEmpty &&
              value.length <= 8192) {
            icons[key] = value;
          }
        }
      }
      return (
        icons: Map<String, Uint8List>.unmodifiable(icons),
        capped: response['capped'] == true,
        ok: true,
      );
    } on MissingPluginException {
      return (icons: const <String, Uint8List>{}, capped: false, ok: false);
    } on PlatformException {
      return (icons: const <String, Uint8List>{}, capped: false, ok: false);
    }
  }

  Future<NotificationDiagnosticsSnapshot?> loadNotificationDiagnostics() =>
      _invokeDomainRead(
        'notificationDiagnostics',
        NotificationDiagnosticsSnapshot.fromBridge,
      );

  Future<String> retryPendingNotifications() =>
      _invokeReceiptStatus('retryPendingNotifications');

  Future<({String status, String? requestId})> queueNotificationTest(
    String? title,
    String? message, {
    String? sectionDisplayName,
    String? sectionId,
  }) async {
    final trimmedTitle = title?.trim();
    final trimmedMessage = message?.trim();
    try {
      final receipt = await invokeBridgeMethod('sendNotification', {
        if (trimmedTitle != null && trimmedTitle.isNotEmpty)
          'title': trimmedTitle,
        if (trimmedMessage != null && trimmedMessage.isNotEmpty)
          'message': trimmedMessage,
        'sectionDisplayName': sectionDisplayName ?? 'Watch Companion',
        'sectionId':
            sectionId ??
            'dev.applewatchandroid.companion.apple_watch_companion',
      });
      final status = receipt is Map ? receipt['status'] : null;
      final id = _readNativeRequestId(receipt);
      if (status is String) {
        return (
          status: status == 'QUEUED' && id == null ? 'UNKNOWN' : status,
          requestId: id,
        );
      }
    } on MissingPluginException {
      return (status: 'UNAVAILABLE', requestId: null);
    } on PlatformException {
      return (status: 'UNAVAILABLE', requestId: null);
    }
    return (status: 'UNKNOWN', requestId: null);
  }

  /// True means accepted into the phone queue, never confirmed Watch display.
  Future<bool> sendNotificationTest(
    String title,
    String message, {
    String? sectionDisplayName,
    String? sectionId,
  }) async =>
      (await queueNotificationTest(
        title,
        message,
        sectionDisplayName: sectionDisplayName,
        sectionId: sectionId,
      )).status ==
      'QUEUED';

  /// Sends incoming call notification to Apple Watch (com.apple.private.alloy.telephony).
  Future<bool> triggerIncomingCall(
    String callerName,
    String callerNumber, {
    bool isVideo = false,
  }) => _invokeConfirmed('triggerCall', {
    'callerName': callerName,
    'callerNumber': callerNumber,
    'isVideo': isVideo,
  });

  /// Responds to watch call action (answer/decline).
  Future<void> handleCallAction(String callId, int action) async {
    await _invokeConfirmed('callAction', {'callId': callId, 'action': action});
  }

  // ---------------------------------------------------------------------------
  // Phase A4: Apple Account Companion Vault, Watch Accounts & Watch Account Sync
  // ---------------------------------------------------------------------------

  /// Reads the sanitized Companion Apple Account auth/vault status (works offline & unpaired).
  Future<AppleAccountCompanionStatus?> getAppleAccountState() =>
      _invokeDomainRead(
        'getAppleAccountState',
        AppleAccountCompanionStatus.fromBridgeResponse,
      );

  /// Reads the latest live Watch `NSSAccountsInfo` snapshot.
  Future<WatchAccountsInfoSnapshot?> getWatchAccounts() => _invokeDomainRead(
    'getWatchAccounts',
    WatchAccountsInfoSnapshot.fromBridgeResponse,
  );

  /// Reads the latest live Watch `accountssync` status snapshot.
  Future<WatchAccountSyncState?> getWatchAccountSync() => _invokeDomainRead(
    'getWatchAccountSync',
    WatchAccountSyncState.fromBridgeResponse,
  );

  /// Requests an on-demand Watch `NSSAccountsInfo` refresh.
  Future<AppleAccountCommandReceipt> refreshWatchAccounts({
    String? pairId,
    String? epoch,
  }) {
    final current = _watchAccountSession();
    final pair = pairId ?? current.pair ?? sessionPairId;
    final ep = epoch ?? current.epoch ?? sessionEpoch;
    return _invokeAppleAccountReceipt('refreshWatchAccounts', {
      if (pair != null && pair.isNotEmpty) 'pairId': pair,
      if (ep != null && ep.isNotEmpty) 'epoch': ep,
    });
  }

  /// Requests fresh Watch Hardware Anisette material from the connected Apple Watch.
  Future<AppleAccountCommandReceipt> refreshWatchAnisette({
    String? pairId,
    String? epoch,
  }) {
    final current = _watchAccountSession();
    final pair = pairId ?? current.pair ?? sessionPairId;
    final ep = epoch ?? current.epoch ?? sessionEpoch;
    return _invokeAppleAccountReceipt('refreshWatchAnisette', {
      if (pair != null && pair.isNotEmpty) 'pairId': pair,
      if (ep != null && ep.isNotEmpty) 'epoch': ep,
    });
  }

  /// Initiates Apple Account GSA sign-in; zeroes encoded UTF-8 secret buffers in `finally`.
  Future<AppleAccountCommandReceipt> appleAccountBeginSignIn({
    required String appleId,
    required String password,
    required String anisetteMode,
    String? companionAnisetteUrl,
  }) async {
    final trimmedId = appleId.trim();
    final mode = normalizeAppleAccountAnisetteMode(anisetteMode);
    if (trimmedId.isEmpty ||
        password.isEmpty ||
        _controlCharsPattern.hasMatch(trimmedId) ||
        mode == null) {
      return const AppleAccountCommandReceipt(
        status: 'REJECTED',
        accepted: false,
        errorCode: 'INVALID_ARGUMENT',
      );
    }
    final trimmedUrl = companionAnisetteUrl?.trim();
    if (mode == kAnisetteModeCompanionProxied &&
        (trimmedUrl == null || !isValidCompanionAnisetteUrl(trimmedUrl))) {
      return const AppleAccountCommandReceipt(
        status: 'REJECTED',
        accepted: false,
        errorCode: 'INVALID_ANISETTE_URL',
      );
    }
    if (trimmedUrl != null &&
        trimmedUrl.isNotEmpty &&
        !isValidCompanionAnisetteUrl(trimmedUrl)) {
      return const AppleAccountCommandReceipt(
        status: 'REJECTED',
        accepted: false,
        errorCode: 'INVALID_ANISETTE_URL',
      );
    }
    Uint8List? appleIdBytes;
    Uint8List? passwordBytes;
    try {
      appleIdBytes = _encodeSecretUtf8(trimmedId);
      passwordBytes = _encodeSecretUtf8(password);
      return await _invokeAppleAccountReceipt('appleAccountBeginSignIn', {
        'appleIdUtf8': appleIdBytes,
        'passwordUtf8': passwordBytes,
        'anisetteMode': mode,
        if (trimmedUrl != null && trimmedUrl.isNotEmpty)
          'companionAnisetteUrl': trimmedUrl,
      });
    } finally {
      _zeroSecretBytes(appleIdBytes);
      _zeroSecretBytes(passwordBytes);
    }
  }

  /// Re-triggers the HSA2 Trusted Device 2FA push challenge for an active sign-in session.
  Future<AppleAccountCommandReceipt> appleAccountTriggerTwoFactor() =>
      _invokeAppleAccountReceipt('appleAccountTriggerTwoFactor');

  /// Submits a 6-digit HSA2 Trusted Device 2FA code; zeroes encoded bytes in `finally`.
  Future<AppleAccountCommandReceipt> appleAccountSubmitTwoFactorCode(
    String code,
  ) async {
    final trimmed = code.trim();
    if (!isValidSixDigitCode(trimmed)) {
      return const AppleAccountCommandReceipt(
        status: 'REJECTED',
        accepted: false,
        errorCode: 'INVALID_TWO_FACTOR_CODE',
      );
    }
    Uint8List? codeBytes;
    try {
      codeBytes = _encodeSecretUtf8(trimmed);
      return await _invokeAppleAccountReceipt(
        'appleAccountSubmitTwoFactorCode',
        {'twoFactorCodeUtf8': codeBytes},
      );
    } finally {
      _zeroSecretBytes(codeBytes);
    }
  }

  /// Requests an SMS verification code for a trusted phone ID.
  Future<AppleAccountCommandReceipt> appleAccountRequestSmsCode(int phoneId) =>
      _invokeAppleAccountReceipt('appleAccountRequestSmsCode', {
        'phoneId': phoneId,
      });

  /// Submits a 6-digit SMS verification code; zeroes encoded bytes in `finally`.
  Future<AppleAccountCommandReceipt> appleAccountSubmitSmsCode({
    required int phoneId,
    required String code,
  }) async {
    final trimmed = code.trim();
    if (!isValidSixDigitCode(trimmed)) {
      return const AppleAccountCommandReceipt(
        status: 'REJECTED',
        accepted: false,
        errorCode: 'INVALID_TWO_FACTOR_CODE',
      );
    }
    Uint8List? codeBytes;
    try {
      codeBytes = _encodeSecretUtf8(trimmed);
      return await _invokeAppleAccountReceipt('appleAccountSubmitSmsCode', {
        'phoneId': phoneId,
        'twoFactorCodeUtf8': codeBytes,
      });
    } finally {
      _zeroSecretBytes(codeBytes);
    }
  }

  /// Immediately cancels any in-flight Apple Account sign-in or 2FA session.
  Future<AppleAccountCommandReceipt> appleAccountCancelSignIn() =>
      _invokeAppleAccountReceipt('appleAccountCancelSignIn');

  /// Signs out of the Companion Apple Account vault, optionally removing accounts from Watch.
  Future<AppleAccountCommandReceipt> appleAccountSignOut({
    bool removeFromWatch = false,
  }) => _invokeAppleAccountReceipt('appleAccountSignOut', {
    'removeFromWatch': removeFromWatch,
  });

  /// Pushes a Companion Apple Account (`iTunesStore` or `AppleAccount`) to Apple Watch.
  /// Zeroes optional one-time raw password bytes in `finally`.
  Future<AppleAccountCommandReceipt> syncWatchAppleAccount({
    required String accountType,
    bool skipInventoryCheck = false,
    String? rawPassword,
    String? pairId,
    String? epoch,
  }) async {
    if (!isValidWatchSyncAccountType(accountType)) {
      return const AppleAccountCommandReceipt(
        status: 'REJECTED',
        accepted: false,
        errorCode: 'INVALID_ACCOUNT_TYPE',
      );
    }
    final current = _watchAccountSession();
    final pair = pairId ?? current.pair ?? sessionPairId;
    final ep = epoch ?? current.epoch ?? sessionEpoch;
    Uint8List? rawPasswordBytes;
    try {
      if (rawPassword != null && rawPassword.isNotEmpty) {
        rawPasswordBytes = _encodeSecretUtf8(rawPassword);
      }
      return await _invokeAppleAccountReceipt('syncWatchAppleAccount', {
        if (pair != null && pair.isNotEmpty) 'pairId': pair,
        if (ep != null && ep.isNotEmpty) 'epoch': ep,
        'accountType': accountType,
        'skipInventoryCheck': skipInventoryCheck,
        'rawPasswordUtf8': ?rawPasswordBytes,
      });
    } finally {
      _zeroSecretBytes(rawPasswordBytes);
    }
  }

  /// Removes a synced Apple Account (`iTunesStore` or `AppleAccount`) from Apple Watch.
  Future<AppleAccountCommandReceipt> deleteWatchAppleAccount({
    required String accountType,
    String? pairId,
    String? epoch,
  }) {
    if (!isValidWatchSyncAccountType(accountType)) {
      return Future.value(
        const AppleAccountCommandReceipt(
          status: 'REJECTED',
          accepted: false,
          errorCode: 'INVALID_ACCOUNT_TYPE',
        ),
      );
    }
    final current = _watchAccountSession();
    final pair = pairId ?? current.pair ?? sessionPairId;
    final ep = epoch ?? current.epoch ?? sessionEpoch;
    return _invokeAppleAccountReceipt('deleteWatchAppleAccount', {
      if (pair != null && pair.isNotEmpty) 'pairId': pair,
      if (ep != null && ep.isNotEmpty) 'epoch': ep,
      'accountType': accountType,
    });
  }

  /// Replies to an active Watch `accountssync` `prompt` with a one-time credential.
  /// Zeroes encoded credential bytes in `finally`.
  Future<AppleAccountCommandReceipt> respondWatchAccountPrompt({
    required String promptIdn,
    required String credential,
    String? pairId,
    String? epoch,
  }) async {
    if (!_uuidPattern.hasMatch(promptIdn) || credential.isEmpty) {
      return const AppleAccountCommandReceipt(
        status: 'REJECTED',
        accepted: false,
        errorCode: 'INVALID_ARGUMENT',
      );
    }
    final current = _watchAccountSession();
    final pair = pairId ?? current.pair ?? sessionPairId;
    final ep = epoch ?? current.epoch ?? sessionEpoch;
    Uint8List? credentialBytes;
    try {
      credentialBytes = _encodeSecretUtf8(credential);
      return await _invokeAppleAccountReceipt('respondWatchAccountPrompt', {
        if (pair != null && pair.isNotEmpty) 'pairId': pair,
        if (ep != null && ep.isNotEmpty) 'epoch': ep,
        'promptIdn': promptIdn,
        'credentialUtf8': credentialBytes,
      });
    } finally {
      _zeroSecretBytes(credentialBytes);
    }
  }

  /// Cancels an active Watch `accountssync` `prompt`.
  Future<AppleAccountCommandReceipt> cancelWatchAccountPrompt({
    required String promptIdn,
    String? pairId,
    String? epoch,
  }) {
    if (!_uuidPattern.hasMatch(promptIdn)) {
      return Future.value(
        const AppleAccountCommandReceipt(
          status: 'REJECTED',
          accepted: false,
          errorCode: 'INVALID_PROMPT_ID',
        ),
      );
    }
    final current = _watchAccountSession();
    final pair = pairId ?? current.pair ?? sessionPairId;
    final ep = epoch ?? current.epoch ?? sessionEpoch;
    return _invokeAppleAccountReceipt('cancelWatchAccountPrompt', {
      if (pair != null && pair.isNotEmpty) 'pairId': pair,
      if (ep != null && ep.isNotEmpty) 'epoch': ep,
      'promptIdn': promptIdn,
    });
  }

  // ---------------------------------------------------------------------------
  // Phase A5: Apple Wallet (.pkpass) Sync & Autonomous Apple Pay / App Store Readiness
  // ---------------------------------------------------------------------------

  /// Reads the latest live Watch Wallet pass sync snapshot.
  Future<WatchWalletSnapshot?> getWatchWalletState({
    String? pairId,
    String? epoch,
  }) async {
    try {
      final args = <String, dynamic>{
        if (pairId != null && pairId.isNotEmpty) 'pairId': pairId,
        if (epoch != null && epoch.isNotEmpty) 'epoch': epoch,
      };
      final response = await invokeBridgeMethod(
        'getWatchWalletState',
        args.isEmpty ? null : args,
      );
      return WatchWalletSnapshot.fromBridgeResponse(response);
    } on MissingPluginException {
      return null;
    } on PlatformException {
      return null;
    }
  }

  /// Triggers Wallet baseline reconciliation / refresh with the connected Watch.
  Future<WatchWalletCommandReceipt> refreshWatchWallet({
    String? pairId,
    String? epoch,
  }) {
    final current = _watchWalletSession();
    final pair = pairId ?? current.pair ?? sessionPairId;
    final ep = epoch ?? current.epoch ?? sessionEpoch;
    return _invokeWalletReceipt('refreshWatchWallet', {
      if (pair != null && pair.isNotEmpty) 'pairId': pair,
      if (ep != null && ep.isNotEmpty) 'epoch': ep,
    });
  }

  /// Desktop fast-path: stages a local `.pkpass` (`<= 4 MiB`) by file path.
  Future<WatchWalletCommandReceipt> stageWatchWalletPassFromPath({
    required String pairId,
    required String epoch,
    required String filePath,
    required String sha256,
  }) {
    if (!_uuidPattern.hasMatch(pairId) ||
        !_uuidPattern.hasMatch(epoch) ||
        filePath.isEmpty ||
        filePath.length > 4096 ||
        _controlCharsPattern.hasMatch(filePath) ||
        !_sha256Pattern.hasMatch(sha256)) {
      return Future.value(
        const WatchWalletCommandReceipt(
          status: 'REJECTED',
          accepted: false,
          errorCode: 'INVALID_ARGUMENT',
        ),
      );
    }
    return _invokeWalletReceipt('stageWatchWalletPassFromPath', {
      'pairId': pairId,
      'epoch': epoch,
      'filePath': filePath,
      'sha256': sha256,
    });
  }

  /// Begins a chunked `.pkpass` upload (`<= 8 MiB`).
  Future<WatchWalletCommandReceipt> beginWatchWalletPassUpload({
    required String pairId,
    required String epoch,
    required int totalBytes,
    required String sha256,
  }) {
    if (!_uuidPattern.hasMatch(pairId) ||
        !_uuidPattern.hasMatch(epoch) ||
        !_sha256Pattern.hasMatch(sha256)) {
      return Future.value(
        const WatchWalletCommandReceipt(
          status: 'REJECTED',
          accepted: false,
          errorCode: 'INVALID_ARGUMENT',
        ),
      );
    }
    if (totalBytes <= 0) {
      return Future.value(
        const WatchWalletCommandReceipt(
          status: 'REJECTED',
          accepted: false,
          errorCode: 'EMPTY_FILE',
        ),
      );
    }
    if (totalBytes > kWatchWalletMaxPassBytes) {
      return Future.value(
        const WatchWalletCommandReceipt(
          status: 'REJECTED',
          accepted: false,
          errorCode: 'OVERSIZED',
        ),
      );
    }
    return _invokeWalletReceipt('beginWatchWalletPassUpload', {
      'pairId': pairId,
      'epoch': epoch,
      'totalBytes': totalBytes,
      'sha256': sha256,
    });
  }

  /// Appends a single `<= 64 KiB` chunk to an active `.pkpass` upload.
  /// Zeroes the temporary copy in `finally`.
  Future<WatchWalletCommandReceipt> appendWatchWalletPassUpload({
    required String pairId,
    required String epoch,
    required String uploadId,
    required int byteOffset,
    required Uint8List chunk,
  }) async {
    if (!_uuidPattern.hasMatch(pairId) ||
        !_uuidPattern.hasMatch(epoch) ||
        !_uuidPattern.hasMatch(uploadId) ||
        byteOffset < 0 ||
        chunk.isEmpty ||
        chunk.length > kWatchWalletChunkBytes) {
      return const WatchWalletCommandReceipt(
        status: 'REJECTED',
        accepted: false,
        errorCode: 'INVALID_ARGUMENT',
      );
    }
    final copy = Uint8List.fromList(chunk);
    try {
      return await _invokeWalletReceipt('appendWatchWalletPassUpload', {
        'pairId': pairId,
        'epoch': epoch,
        'uploadId': uploadId,
        'byteOffset': byteOffset,
        'chunk': copy,
      });
    } finally {
      copy.fillRange(0, copy.length, 0);
    }
  }

  /// Verifies SHA-256 and queues `WATCH_WALLET_ADD` for the completed upload.
  Future<WatchWalletCommandReceipt> finishWatchWalletPassUpload({
    required String pairId,
    required String epoch,
    required String uploadId,
    required String sha256,
  }) {
    if (!_uuidPattern.hasMatch(pairId) ||
        !_uuidPattern.hasMatch(epoch) ||
        !_uuidPattern.hasMatch(uploadId) ||
        !_sha256Pattern.hasMatch(sha256)) {
      return Future.value(
        const WatchWalletCommandReceipt(
          status: 'REJECTED',
          accepted: false,
          errorCode: 'INVALID_ARGUMENT',
        ),
      );
    }
    return _invokeWalletReceipt('finishWatchWalletPassUpload', {
      'pairId': pairId,
      'epoch': epoch,
      'uploadId': uploadId,
      'sha256': sha256,
    });
  }

  /// Cancels an active `.pkpass` upload and deletes its partial staging file.
  Future<WatchWalletCommandReceipt> cancelWatchWalletPassUpload(
    String uploadId, {
    String? pairId,
    String? epoch,
  }) {
    if (!_uuidPattern.hasMatch(uploadId)) {
      return Future.value(
        const WatchWalletCommandReceipt(
          status: 'REJECTED',
          accepted: false,
          errorCode: 'INVALID_ARGUMENT',
        ),
      );
    }
    return _invokeWalletReceipt('cancelWatchWalletPassUpload', {
      if (pairId != null && pairId.isNotEmpty) 'pairId': pairId,
      if (epoch != null && epoch.isNotEmpty) 'epoch': epoch,
      'uploadId': uploadId,
    });
  }

  /// Removes a pass from the connected Apple Watch by canonical `uniqueId`.
  Future<WatchWalletCommandReceipt> removeWatchWalletPass(
    String uniqueId, {
    String? pairId,
    String? epoch,
  }) {
    if (!isValidCanonicalWalletUniqueId(uniqueId)) {
      return Future.value(
        const WatchWalletCommandReceipt(
          status: 'REJECTED',
          accepted: false,
          errorCode: 'INVALID_ARGUMENT',
        ),
      );
    }
    final current = _watchWalletSession();
    final pair = pairId ?? current.pair ?? sessionPairId;
    final ep = epoch ?? current.epoch ?? sessionEpoch;
    if (pair == null || pair.isEmpty || ep == null || ep.isEmpty) {
      return Future.value(
        const WatchWalletCommandReceipt(
          status: 'UNAVAILABLE',
          accepted: false,
          errorCode: 'WATCH_NOT_CONNECTED',
        ),
      );
    }
    return _invokeWalletReceipt('removeWatchWalletPass', {
      'pairId': pair,
      'epoch': ep,
      'uniqueId': uniqueId,
    });
  }

  /// Reads the merged Watch + offline host probe readiness snapshot (works offline & connected).
  Future<WatchReadinessSnapshot?> getWatchReadinessState({
    String? pairId,
    String? epoch,
  }) async {
    try {
      final args = <String, dynamic>{
        if (pairId != null && pairId.isNotEmpty) 'pairId': pairId,
        if (epoch != null && epoch.isNotEmpty) 'epoch': epoch,
      };
      final response = await invokeBridgeMethod(
        'getWatchReadinessState',
        args.isEmpty ? null : args,
      );
      return WatchReadinessSnapshot.fromBridgeResponse(response);
    } on MissingPluginException {
      return null;
    } on PlatformException {
      return null;
    }
  }

  /// Triggers the 4-endpoint network probe (and Watch passcode/relay refresh when connected).
  /// Works offline & connected; rate-limited to once per 5 s (`RATE_LIMITED`).
  Future<WatchWalletCommandReceipt> refreshWatchReadiness({
    String? pairId,
    String? epoch,
  }) {
    final pair = pairId ?? watchReadiness.pair ?? sessionPairId;
    final ep = epoch ?? watchReadiness.epoch ?? sessionEpoch;
    final args = <String, dynamic>{
      if (pair != null && pair.isNotEmpty) 'pairId': pair,
      if (ep != null && ep.isNotEmpty) 'epoch': ep,
    };
    return _invokeWalletReceipt(
      'refreshWatchReadiness',
      args.isEmpty ? null : args,
    );
  }
}
