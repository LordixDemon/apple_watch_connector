part of 'bridge_commands.dart';

extension _BridgeAppCommandImpl on BridgeCommands {
  Future<WatchAppCatalog?> _getWatchAppsImpl() =>
      _invokeDomainRead('getWatchApps', WatchAppCatalog.fromBridgeResponse);

  Future<({String status, String? requestId})> _refreshWatchAppsImpl({
    String? pairId,
    String? epoch,
  }) => _invokeSessionNativeRequest(
    'refreshWatchApps',
    readDomainSession: _watchAppsSession,
    pairId: pairId,
    epoch: epoch,
  );

  Future<({String status, String? requestId})> _uninstallWatchAppImpl(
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

  Future<({String status, String? requestId})> _installSystemWatchAppImpl(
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

  Future<WatchStorageSnapshot?> _getWatchStorageImpl() => _invokeDomainRead(
    'getWatchStorage',
    WatchStorageSnapshot.fromBridgeResponse,
  );

  Future<({String status, String? requestId})> _refreshWatchStorageImpl({
    String? pairId,
    String? epoch,
  }) => _invokeSessionNativeRequest(
    'refreshWatchStorage',
    readDomainSession: _watchStorageSession,
    pairId: pairId,
    epoch: epoch,
  );

  Future<({String status, String? requestId})> _purgeWatchStorageCacheImpl(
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

  Future<WatchAppPreferencesSnapshot?> _getWatchAppPreferencesImpl() =>
      _invokeDomainRead(
        'getWatchAppPreferences',
        WatchAppPreferencesSnapshot.fromBridgeResponse,
      );

  Future<({String status, String? requestId})> _updateWatchAppPreferencesImpl(
    String payloadJson, {
    String? pairId,
    String? epoch,
  }) {
    if (payloadJson.isEmpty ||
        kWatchControlCharsPattern.hasMatch(payloadJson) ||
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

  Future<WatchProfilesSnapshot?> _getWatchProfilesImpl() => _invokeDomainRead(
    'getWatchProfiles',
    WatchProfilesSnapshot.fromBridgeResponse,
  );

  Future<({String status, String? requestId})> _refreshWatchProfilesImpl({
    String? pairId,
    String? epoch,
  }) => _invokeSessionNativeRequest(
    'refreshWatchProfiles',
    readDomainSession: _watchProfilesSession,
    pairId: pairId,
    epoch: epoch,
  );

  Future<({String status, String? requestId})> _installWatchProfileImpl({
    required Uint8List profileBytes,
    required String sha256,
    String? pairId,
    String? epoch,
  }) {
    if (profileBytes.isEmpty ||
        profileBytes.length > 128 * 1024 ||
        !kWatchSha256Pattern.hasMatch(sha256)) {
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

  Future<({String status, String? requestId})> _removeWatchProfileImpl(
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

  Future<WatchConnectivityState?> _getWatchConnectivityStateImpl() =>
      _invokeDomainRead(
        'getWatchConnectivityState',
        WatchConnectivityState.fromBridgeResponse,
      );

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
  _approveWatchConnectivityPluginImpl({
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

  Future<({String status, String? bindingId, String? errorCode})>
  _revokeWatchConnectivityPluginImpl({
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

  Future<
    ({String status, String? bindingId, String? clientToken, String? errorCode})
  >
  _rotateWatchConnectivityTokenImpl({
    required String pairId,
    required String bindingId,
  }) {
    ({String status, String? bindingId, String? clientToken, String? errorCode})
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
}
