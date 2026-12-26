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
import '../models/watch_connectivity.dart';
import '../models/watch_storage.dart';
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
  String? nativeFaceRequestId;

  String? get sessionPairId =>
      faceCollection.pair ??
      softwareUpdate.pair ??
      watchApps.pair ??
      watchStorage.pair ??
      watchAppPreferences.pair ??
      watchAppInstall.pair ??
      watchProfiles.pair ??
      watchConnectivity.pair;
  String? get sessionEpoch =>
      faceCollection.epoch ??
      softwareUpdate.epoch ??
      watchApps.epoch ??
      watchStorage.epoch ??
      watchAppPreferences.epoch ??
      watchAppInstall.epoch ??
      watchProfiles.epoch ??
      watchConnectivity.epoch;

  bool _sameActiveWatchAppInstallSession(String pair, String epoch) {
    final currentPair = watchAppInstall.pair ?? sessionPairId;
    final currentEpoch = watchAppInstall.epoch ?? sessionEpoch;
    return currentPair == pair && currentEpoch == epoch;
  }

  bool _sameActiveWatchProfilesSession(String pair, String epoch) {
    final currentPair = watchProfiles.pair ?? sessionPairId;
    final currentEpoch = watchProfiles.epoch ?? sessionEpoch;
    return currentPair == pair && currentEpoch == epoch;
  }

  bool _sameActiveWatchAppsSession(String pair, String epoch) {
    final currentPair = watchApps.pair ?? sessionPairId;
    final currentEpoch = watchApps.epoch ?? sessionEpoch;
    return currentPair == pair && currentEpoch == epoch;
  }

  bool _sameActiveWatchStorageSession(String pair, String epoch) {
    final currentPair = watchStorage.pair ?? sessionPairId;
    final currentEpoch = watchStorage.epoch ?? sessionEpoch;
    return currentPair == pair && currentEpoch == epoch;
  }

  bool _sameActiveWatchAppPrefsSession(String pair, String epoch) {
    final currentPair = watchAppPreferences.pair ?? sessionPairId;
    final currentEpoch = watchAppPreferences.epoch ?? sessionEpoch;
    return currentPair == pair && currentEpoch == epoch;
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
  Future<WatchAppCatalog?> getWatchApps() async {
    try {
      final response = await invokeBridgeMethod('getWatchApps');
      return WatchAppCatalog.fromBridgeResponse(response);
    } on MissingPluginException {
      return null;
    } on PlatformException {
      return null;
    }
  }

  /// Requests an on-demand AppConduit reunion/appInfo/removability refresh.
  Future<({String status, String? requestId})> refreshWatchApps({
    String? pairId,
    String? epoch,
  }) {
    final pair = pairId ?? watchApps.pair ?? sessionPairId;
    final ep = epoch ?? watchApps.epoch ?? sessionEpoch;
    if (pair == null || pair.isEmpty || ep == null || ep.isEmpty) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _invokeNativeRequest(
      'refreshWatchApps',
      {'pairId': pair, 'epoch': ep},
      isStaleAfterCall: (status) =>
          status == 'QUEUED' && !_sameActiveWatchAppsSession(pair, ep),
    );
  }

  /// Requests uninstalling a Watch app (`T=3`), gated by live removability.
  Future<({String status, String? requestId})> uninstallWatchApp(
    String bundleId, {
    String? pairId,
    String? epoch,
  }) {
    if (!WatchAppCatalog.isValidBundleId(bundleId)) {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    final pair = pairId ?? watchApps.pair ?? sessionPairId;
    final ep = epoch ?? watchApps.epoch ?? sessionEpoch;
    if (pair == null || pair.isEmpty || ep == null || ep.isEmpty) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _invokeNativeRequest(
      'uninstallWatchApp',
      {'pairId': pair, 'epoch': ep, 'bundleId': bundleId},
      isStaleAfterCall: (status) =>
          status == 'QUEUED' && !_sameActiveWatchAppsSession(pair, ep),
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
    final pair = pairId ?? watchApps.pair ?? sessionPairId;
    final ep = epoch ?? watchApps.epoch ?? sessionEpoch;
    if (pair == null || pair.isEmpty || ep == null || ep.isEmpty) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _invokeNativeRequest(
      'installSystemWatchApp',
      {'pairId': pair, 'epoch': ep, 'bundleId': bundleId},
      isStaleAfterCall: (status) =>
          status == 'QUEUED' && !_sameActiveWatchAppsSession(pair, ep),
    );
  }

  /// Loads the on-demand live or offline cached Watch storage usage snapshot.
  Future<WatchStorageSnapshot?> getWatchStorage() async {
    try {
      final response = await invokeBridgeMethod('getWatchStorage');
      return WatchStorageSnapshot.fromBridgeResponse(response);
    } on MissingPluginException {
      return null;
    } on PlatformException {
      return null;
    }
  }

  /// Requests an on-demand `NSSUsage` storage scan from the connected Watch.
  Future<({String status, String? requestId})> refreshWatchStorage({
    String? pairId,
    String? epoch,
  }) {
    final pair = pairId ?? watchStorage.pair ?? sessionPairId;
    final ep = epoch ?? watchStorage.epoch ?? sessionEpoch;
    if (pair == null || pair.isEmpty || ep == null || ep.isEmpty) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _invokeNativeRequest(
      'refreshWatchStorage',
      {'pairId': pair, 'epoch': ep},
      isStaleAfterCall: (status) =>
          status == 'QUEUED' && !_sameActiveWatchStorageSession(pair, ep),
    );
  }

  /// Requests purging cache for a Watch app (`NSSUsagePurgeBundleReqMsg`).
  Future<({String status, String? requestId})> purgeWatchStorageCache(
    String bundleId, {
    String? pairId,
    String? epoch,
  }) {
    if (!WatchStorageSnapshot.isValidBundleId(bundleId)) {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    final pair = pairId ?? watchStorage.pair ?? sessionPairId;
    final ep = epoch ?? watchStorage.epoch ?? sessionEpoch;
    if (pair == null || pair.isEmpty || ep == null || ep.isEmpty) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _invokeNativeRequest(
      'purgeWatchStorageCache',
      {'pairId': pair, 'epoch': ep, 'bundleId': bundleId},
      isStaleAfterCall: (status) =>
          status == 'QUEUED' && !_sameActiveWatchStorageSession(pair, ep),
    );
  }

  /// Loads the on-demand live or offline cached Watch app preferences & layout snapshot.
  Future<WatchAppPreferencesSnapshot?> getWatchAppPreferences() async {
    try {
      final response = await invokeBridgeMethod('getWatchAppPreferences');
      return WatchAppPreferencesSnapshot.fromBridgeResponse(response);
    } on MissingPluginException {
      return null;
    } on PlatformException {
      return null;
    }
  }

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
    final pair = pairId ?? watchAppPreferences.pair ?? sessionPairId;
    final ep = epoch ?? watchAppPreferences.epoch ?? sessionEpoch;
    if (pair == null || pair.isEmpty || ep == null || ep.isEmpty) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _invokeNativeRequest(
      'updateWatchAppPreferences',
      {'pairId': pair, 'epoch': ep, 'payloadJson': payloadJson},
      isStaleAfterCall: (status) =>
          status == 'QUEUED' && !_sameActiveWatchAppPrefsSession(pair, ep),
    );
  }

  /// Starts a chunked WatchKit `.ipa` upload session (`<= 128 MiB`).
  Future<({String status, String? uploadId, int? byteOffset, int? totalBytes, String? errorCode, String? detail})>
  beginWatchAppUpload({
    required String pairId,
    required String epoch,
    required int totalBytes,
    required String sha256,
  }) async {
    if (pairId.isEmpty ||
        epoch.isEmpty ||
        totalBytes < 1 ||
        totalBytes > 128 * 1024 * 1024 ||
        !_sha256Pattern.hasMatch(sha256)) {
      return (
        status: 'REJECTED',
        uploadId: null,
        byteOffset: null,
        totalBytes: null,
        errorCode: 'INVALID_ARGUMENT',
        detail: null,
      );
    }
    try {
      final receipt = await invokeBridgeMethod('beginWatchAppUpload', {
        'pairId': pairId,
        'epoch': epoch,
        'totalBytes': totalBytes,
        'sha256': sha256,
      });
      if (receipt is Map && receipt['status'] is String) {
        final rawOffset = receipt['byteOffset'];
        final rawTotal = receipt['totalBytes'];
        final rawErrorCode = receipt['errorCode'];
        return (
          status: receipt['status'] as String,
          uploadId: receipt['uploadId'] is String
              ? receipt['uploadId'] as String
              : null,
          byteOffset: rawOffset is int ? rawOffset : null,
          totalBytes: rawTotal is int ? rawTotal : null,
          errorCode: rawErrorCode?.toString(),
          detail: receipt['detail'] is String ? receipt['detail'] as String : null,
        );
      }
    } on MissingPluginException {
      return (
        status: 'UNAVAILABLE',
        uploadId: null,
        byteOffset: null,
        totalBytes: null,
        errorCode: null,
        detail: null,
      );
    } on PlatformException catch (e) {
      return (
        status: _statusFromPlatformException(e),
        uploadId: null,
        byteOffset: null,
        totalBytes: null,
        errorCode: e.code,
        detail: e.message,
      );
    }
    return (
      status: 'UNAVAILABLE',
      uploadId: null,
      byteOffset: null,
      totalBytes: null,
      errorCode: null,
      detail: null,
    );
  }

  /// Appends a sequential `<= 64 KiB` chunk to an active `.ipa` upload session.
  Future<({String status, int? byteOffset, int? totalBytes, String? errorCode, String? detail})>
  appendWatchAppUpload({
    required String pairId,
    required String epoch,
    required String uploadId,
    required int byteOffset,
    required Uint8List chunk,
  }) async {
    if (pairId.isEmpty ||
        epoch.isEmpty ||
        !_uuidPattern.hasMatch(uploadId) ||
        byteOffset < 0 ||
        chunk.isEmpty ||
        chunk.length > 65536) {
      return (
        status: 'REJECTED',
        byteOffset: null,
        totalBytes: null,
        errorCode: 'INVALID_CHUNK',
        detail: null,
      );
    }
    try {
      final receipt = await invokeBridgeMethod('appendWatchAppUpload', {
        'pairId': pairId,
        'epoch': epoch,
        'uploadId': uploadId,
        'byteOffset': byteOffset,
        'chunk': chunk,
      });
      if (receipt is Map && receipt['status'] is String) {
        final rawOffset = receipt['byteOffset'];
        final rawTotal = receipt['totalBytes'];
        final rawErrorCode = receipt['errorCode'];
        return (
          status: receipt['status'] as String,
          byteOffset: rawOffset is int ? rawOffset : null,
          totalBytes: rawTotal is int ? rawTotal : null,
          errorCode: rawErrorCode?.toString(),
          detail: receipt['detail'] is String ? receipt['detail'] as String : null,
        );
      }
    } on MissingPluginException {
      return (
        status: 'UNAVAILABLE',
        byteOffset: null,
        totalBytes: null,
        errorCode: null,
        detail: null,
      );
    } on PlatformException catch (e) {
      return (
        status: _statusFromPlatformException(e),
        byteOffset: null,
        totalBytes: null,
        errorCode: e.code,
        detail: e.message,
      );
    }
    return (
      status: 'UNAVAILABLE',
      byteOffset: null,
      totalBytes: null,
      errorCode: null,
      detail: null,
    );
  }

  /// Finalizes a chunked `.ipa` upload and queues Watch installation.
  /// Pre-flight metadata fields (`bundleId`, `displayName`, `shortVersion`,
  /// `profileUdidStatus`) are optional and populated inline on Android.
  Future<({
    String status,
    String? requestId,
    String? uploadId,
    String? bundleId,
    String? displayName,
    String? shortVersion,
    WatchAppProfileUdidStatus? profileUdidStatus,
    String? errorCode,
    String? detail,
  })> finishWatchAppUpload({
    required String pairId,
    required String epoch,
    required String uploadId,
    required String sha256,
  }) async {
    if (pairId.isEmpty ||
        epoch.isEmpty ||
        !_uuidPattern.hasMatch(uploadId) ||
        !_sha256Pattern.hasMatch(sha256)) {
      return (
        status: 'REJECTED',
        requestId: null,
        uploadId: null,
        bundleId: null,
        displayName: null,
        shortVersion: null,
        profileUdidStatus: null,
        errorCode: 'INVALID_ARGUMENT',
        detail: null,
      );
    }
    try {
      final receipt = await invokeBridgeMethod('finishWatchAppUpload', {
        'pairId': pairId,
        'epoch': epoch,
        'uploadId': uploadId,
        'sha256': sha256,
      });
      if (receipt is Map && receipt['status'] is String) {
        final rawStatus = receipt['status'] as String;
        final requestId = _readNativeRequestId(receipt);
        final stale =
            rawStatus == 'QUEUED' &&
            !_sameActiveWatchAppInstallSession(pairId, epoch);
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
          detail: receipt['detail'] is String ? receipt['detail'] as String : null,
        );
      }
    } on MissingPluginException {
      return (
        status: 'UNAVAILABLE',
        requestId: null,
        uploadId: null,
        bundleId: null,
        displayName: null,
        shortVersion: null,
        profileUdidStatus: null,
        errorCode: null,
        detail: null,
      );
    } on PlatformException catch (e) {
      return (
        status: _statusFromPlatformException(e),
        requestId: null,
        uploadId: null,
        bundleId: null,
        displayName: null,
        shortVersion: null,
        profileUdidStatus: null,
        errorCode: e.code,
        detail: e.message,
      );
    }
    return (
      status: 'UNAVAILABLE',
      requestId: null,
      uploadId: null,
      bundleId: null,
      displayName: null,
      shortVersion: null,
      profileUdidStatus: null,
      errorCode: null,
      detail: null,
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
  Future<({
    String status,
    String? requestId,
    String? uploadId,
    String? errorCode,
    String? detail,
  })> installWatchAppFromPath({
    required String pairId,
    required String epoch,
    required String filePath,
  }) async {
    if (pairId.isEmpty ||
        epoch.isEmpty ||
        filePath.isEmpty ||
        filePath.length > 4096 ||
        _controlCharsPattern.hasMatch(filePath)) {
      return (
        status: 'REJECTED',
        requestId: null,
        uploadId: null,
        errorCode: 'INVALID_PATH',
        detail: null,
      );
    }
    try {
      final receipt = await invokeBridgeMethod('installWatchAppFromPath', {
        'pairId': pairId,
        'epoch': epoch,
        'filePath': filePath,
      });
      if (receipt is Map && receipt['status'] is String) {
        final rawStatus = receipt['status'] as String;
        final requestId = _readNativeRequestId(receipt);
        final stale =
            rawStatus == 'QUEUED' &&
            !_sameActiveWatchAppInstallSession(pairId, epoch);
        return (
          status: stale ? 'UNKNOWN' : rawStatus,
          requestId: requestId,
          uploadId: receipt['uploadId'] is String
              ? receipt['uploadId'] as String
              : null,
          errorCode: receipt['errorCode']?.toString(),
          detail: receipt['detail'] is String ? receipt['detail'] as String : null,
        );
      }
    } on MissingPluginException {
      return (
        status: 'UNAVAILABLE',
        requestId: null,
        uploadId: null,
        errorCode: null,
        detail: null,
      );
    } on PlatformException catch (e) {
      return (
        status: _statusFromPlatformException(e),
        requestId: null,
        uploadId: null,
        errorCode: e.code,
        detail: e.message,
      );
    }
    return (
      status: 'UNAVAILABLE',
      requestId: null,
      uploadId: null,
      errorCode: null,
      detail: null,
    );
  }

  /// Requests cancelling an active Watch app installation (`T=7`).
  Future<({String status, String? requestId})> cancelWatchAppInstall({
    String? pairId,
    String? epoch,
  }) {
    final pair = pairId ?? watchAppInstall.pair ?? sessionPairId;
    final ep = epoch ?? watchAppInstall.epoch ?? sessionEpoch;
    if (pair == null || pair.isEmpty || ep == null || ep.isEmpty) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _invokeNativeRequest(
      'cancelWatchAppInstall',
      {'pairId': pair, 'epoch': ep},
      isStaleAfterCall: (status) =>
          status == 'QUEUED' && !_sameActiveWatchAppInstallSession(pair, ep),
    );
  }

  /// Loads the latest live Watch app installation state snapshot.
  Future<WatchAppInstallState?> getWatchAppInstallState() async {
    try {
      final response = await invokeBridgeMethod('getWatchAppInstallState');
      return WatchAppInstallState.fromBridgeResponse(response);
    } on MissingPluginException {
      return null;
    } on PlatformException {
      return null;
    }
  }

  /// Loads the latest live Watch provisioning profiles snapshot.
  Future<WatchProfilesSnapshot?> getWatchProfiles() async {
    try {
      final response = await invokeBridgeMethod('getWatchProfiles');
      return WatchProfilesSnapshot.fromBridgeResponse(response);
    } on MissingPluginException {
      return null;
    } on PlatformException {
      return null;
    }
  }

  /// Requests fetching provisioning profiles from Apple Watch (`T=8/9`).
  Future<({String status, String? requestId})> refreshWatchProfiles({
    String? pairId,
    String? epoch,
  }) {
    final pair = pairId ?? watchProfiles.pair ?? sessionPairId;
    final ep = epoch ?? watchProfiles.epoch ?? sessionEpoch;
    if (pair == null || pair.isEmpty || ep == null || ep.isEmpty) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _invokeNativeRequest(
      'refreshWatchProfiles',
      {'pairId': pair, 'epoch': ep},
      isStaleAfterCall: (status) =>
          status == 'QUEUED' && !_sameActiveWatchProfilesSession(pair, ep),
    );
  }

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
    final pair = pairId ?? watchProfiles.pair ?? sessionPairId;
    final ep = epoch ?? watchProfiles.epoch ?? sessionEpoch;
    if (pair == null || pair.isEmpty || ep == null || ep.isEmpty) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _invokeNativeRequest(
      'installWatchProfile',
      {
        'pairId': pair,
        'epoch': ep,
        'profileBytes': profileBytes,
        'sha256': sha256,
      },
      isStaleAfterCall: (status) =>
          status == 'QUEUED' && !_sameActiveWatchProfilesSession(pair, ep),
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
    final pair = pairId ?? watchProfiles.pair ?? sessionPairId;
    final ep = epoch ?? watchProfiles.epoch ?? sessionEpoch;
    if (pair == null || pair.isEmpty || ep == null || ep.isEmpty) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _invokeNativeRequest(
      'removeWatchProfile',
      {'pairId': pair, 'epoch': ep, 'profileUuid': profileUuid},
      isStaleAfterCall: (status) =>
          status == 'QUEUED' && !_sameActiveWatchProfilesSession(pair, ep),
    );
  }

  /// Loads the combined live or offline-pair WatchConnectivity (`wcd`) state.
  Future<WatchConnectivityState?> getWatchConnectivityState() async {
    try {
      final response = await invokeBridgeMethod('getWatchConnectivityState');
      return WatchConnectivityState.fromBridgeResponse(response);
    } on MissingPluginException {
      return null;
    } on PlatformException {
      return null;
    }
  }

  /// Approves a third-party plugin binding for the active paired Apple Watch.
  /// On Desktop, returns a one-time `clientToken` that callers must NOT persist in app state.
  Future<({
    String status,
    String? bindingId,
    String? watchAppBundleId,
    String? clientToken,
    String? endpoint,
    String? errorCode,
  })> approveWatchConnectivityPlugin({
    required String pairId,
    required String watchAppBundleId,
    String? androidPackage,
    String? certSha256,
    String? displayName,
    String? pluginName,
  }) async {
    if (!WatchConnectivityState.isValidUuid(pairId) ||
        !WatchConnectivityState.isValidBundleId(watchAppBundleId)) {
      return (
        status: 'REJECTED',
        bindingId: null,
        watchAppBundleId: null,
        clientToken: null,
        endpoint: null,
        errorCode: 'INVALID_BUNDLE_ID',
      );
    }
    if (androidPackage != null &&
        !WatchConnectivityState.isValidAndroidPackage(androidPackage)) {
      return (
        status: 'REJECTED',
        bindingId: null,
        watchAppBundleId: null,
        clientToken: null,
        endpoint: null,
        errorCode: 'INVALID_ANDROID_PACKAGE',
      );
    }
    if (certSha256 != null &&
        !WatchConnectivityState.isValidSha256Hex(certSha256)) {
      return (
        status: 'REJECTED',
        bindingId: null,
        watchAppBundleId: null,
        clientToken: null,
        endpoint: null,
        errorCode: 'INVALID_CERT_SHA256',
      );
    }
    if (displayName != null &&
        !WatchConnectivityState.parseOptionalText(displayName, 120).$1) {
      return (
        status: 'REJECTED',
        bindingId: null,
        watchAppBundleId: null,
        clientToken: null,
        endpoint: null,
        errorCode: 'INVALID_DISPLAY_NAME',
      );
    }
    try {
      final receipt = await invokeBridgeMethod(
        'approveWatchConnectivityPlugin',
        {
          'pairId': pairId,
          'watchAppBundleId': watchAppBundleId,
          'androidPackage': ?androidPackage,
          'certSha256': ?certSha256,
          'displayName': ?displayName,
          'pluginName': ?pluginName,
        },
      );
      if (receipt is Map && receipt['status'] is String) {
        return (
          status: receipt['status'] as String,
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
        );
      }
    } on MissingPluginException {
      return (
        status: 'UNAVAILABLE',
        bindingId: null,
        watchAppBundleId: null,
        clientToken: null,
        endpoint: null,
        errorCode: null,
      );
    } on PlatformException catch (e) {
      return (
        status: _statusFromPlatformException(e),
        bindingId: null,
        watchAppBundleId: null,
        clientToken: null,
        endpoint: null,
        errorCode: e.code,
      );
    }
    return (
      status: 'UNAVAILABLE',
      bindingId: null,
      watchAppBundleId: null,
      clientToken: null,
      endpoint: null,
      errorCode: null,
    );
  }

  /// Revokes a WatchConnectivity plugin binding and disconnects active clients.
  Future<({String status, String? bindingId, String? errorCode})>
  revokeWatchConnectivityPlugin({
    required String pairId,
    required String bindingId,
  }) async {
    if (!WatchConnectivityState.isValidUuid(pairId) ||
        !WatchConnectivityState.isValidUuid(bindingId)) {
      return (status: 'REJECTED', bindingId: null, errorCode: 'INVALID_ARGUMENT');
    }
    try {
      final receipt = await invokeBridgeMethod('revokeWatchConnectivityPlugin', {
        'pairId': pairId,
        'bindingId': bindingId,
      });
      if (receipt is Map && receipt['status'] is String) {
        return (
          status: receipt['status'] as String,
          bindingId: receipt['bindingId'] is String
              ? receipt['bindingId'] as String
              : null,
          errorCode: receipt['errorCode']?.toString(),
        );
      }
    } on MissingPluginException {
      return (status: 'UNAVAILABLE', bindingId: null, errorCode: null);
    } on PlatformException catch (e) {
      return (
        status: _statusFromPlatformException(e),
        bindingId: null,
        errorCode: e.code,
      );
    }
    return (status: 'UNAVAILABLE', bindingId: null, errorCode: null);
  }

  /// Desktop-only: rotates a plugin's CSPRNG token and disconnects active clients.
  Future<({
    String status,
    String? bindingId,
    String? clientToken,
    String? errorCode,
  })> rotateWatchConnectivityToken({
    required String pairId,
    required String bindingId,
  }) async {
    if (!WatchConnectivityState.isValidUuid(pairId) ||
        !WatchConnectivityState.isValidUuid(bindingId)) {
      return (
        status: 'REJECTED',
        bindingId: null,
        clientToken: null,
        errorCode: 'INVALID_ARGUMENT',
      );
    }
    try {
      final receipt = await invokeBridgeMethod('rotateWatchConnectivityToken', {
        'pairId': pairId,
        'bindingId': bindingId,
      });
      if (receipt is Map && receipt['status'] is String) {
        return (
          status: receipt['status'] as String,
          bindingId: receipt['bindingId'] is String
              ? receipt['bindingId'] as String
              : null,
          clientToken: receipt['clientToken'] is String
              ? receipt['clientToken'] as String
              : null,
          errorCode: receipt['errorCode']?.toString(),
        );
      }
    } on MissingPluginException {
      return (
        status: 'UNAVAILABLE',
        bindingId: null,
        clientToken: null,
        errorCode: null,
      );
    } on PlatformException catch (e) {
      return (
        status: _statusFromPlatformException(e),
        bindingId: null,
        clientToken: null,
        errorCode: e.code,
      );
    }
    return (
      status: 'UNAVAILABLE',
      bindingId: null,
      clientToken: null,
      errorCode: null,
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

  Future<NotificationAppCatalog?> listNotificationApps() async {
    try {
      final response = await invokeBridgeMethod('listNotificationApps');
      return NotificationAppCatalog.fromBridge(response);
    } on MissingPluginException {
      return null;
    } on PlatformException {
      return null;
    }
  }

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

  Future<NotificationDiagnosticsSnapshot?> loadNotificationDiagnostics() async {
    try {
      final response = await invokeBridgeMethod('notificationDiagnostics');
      return NotificationDiagnosticsSnapshot.fromBridge(response);
    } on MissingPluginException {
      return null;
    } on PlatformException {
      return null;
    }
  }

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
}
