part of 'rust_bridge_transport.dart';

final class _SeqCachedDomain {
  (String, String?, int, bool)? _cacheKey;
  Map<String, dynamic>? _cachedResponse;
  int? lastSeq;
  String? _lastPair;
  String? _lastEpoch;

  void clearCache() {
    _cacheKey = null;
    _cachedResponse = null;
  }

  void reset() {
    clearCache();
    lastSeq = null;
    _lastPair = null;
    _lastEpoch = null;
  }

  ({int? seq, String? pair, String? epoch}) syncFromSnapshot(
    Map<String, dynamic> snapshot, {
    required String prefix,
    required bool ready,
    required String? normalizedPair,
    required String? validFaceEpoch,
    required RegExp uuidPattern,
  }) {
    final rawSeq = snapshot['${prefix}Seq'];
    final seq = rawSeq is int && rawSeq >= 0 ? rawSeq : null;
    final rawPair = snapshot['${prefix}Pair'];
    final validPair = rawPair is String && uuidPattern.hasMatch(rawPair)
        ? rawPair
        : null;
    final rawEpoch = snapshot['${prefix}Epoch'];
    final validEpoch = rawEpoch is String && uuidPattern.hasMatch(rawEpoch)
        ? rawEpoch
        : null;
    final effectiveEpoch = ready ? (validEpoch ?? validFaceEpoch) : null;
    if (normalizedPair != _lastPair ||
        effectiveEpoch != _lastEpoch ||
        seq != lastSeq) {
      clearCache();
    }
    lastSeq = seq;
    _lastPair = normalizedPair;
    _lastEpoch = effectiveEpoch;
    return (seq: seq, pair: validPair, epoch: validEpoch);
  }
}

final class _PreRefreshSession {
  final bool connected;
  final Object? pair;
  final Object? faceEpoch;
  final Object? watchAppsEpoch;
  final Object? watchStorageEpoch;
  final Object? watchAppPrefsEpoch;
  final Object? watchAppInstallEpoch;
  final Object? watchProfilesEpoch;
  final Object? watchWalletEpoch;

  const _PreRefreshSession({
    required this.connected,
    required this.pair,
    required this.faceEpoch,
    required this.watchAppsEpoch,
    required this.watchStorageEpoch,
    required this.watchAppPrefsEpoch,
    required this.watchAppInstallEpoch,
    required this.watchProfilesEpoch,
    required this.watchWalletEpoch,
  });
}

extension _RustBridgeTransportApps on RustBridgeTransport {
  Map<String, dynamic> _invokeSeqCachedRead({
    required String method,
    required String featureKey,
    required String prefix,
    required _SeqCachedDomain domain,
    required bool requirePairOrConnected,
  }) {
    final features = _connection['features'];
    if (features is! Map || features[featureKey] != true) {
      return {'status': 'UNAVAILABLE'};
    }
    final isConnected = _connection['connected'] == true;
    final hasPair = _connection['hasPair'] == true;
    final currentPair = _connection['pairId'];
    final validPair = currentPair is String && currentPair.isNotEmpty
        ? currentPair
        : null;
    if (requirePairOrConnected &&
        ((!isConnected && !hasPair) || validPair == null)) {
      return {'status': 'UNAVAILABLE'};
    }
    final currentEpoch = isConnected
        ? ((_connection['${prefix}Epoch'] ?? _connection['faceCollectionEpoch'])
              as String?)
        : null;
    final seq = domain.lastSeq;
    final cachePair = requirePairOrConnected
        ? validPair
        : (isConnected ? validPair : null);
    final cacheKey = cachePair != null && seq != null
        ? (cachePair, currentEpoch, seq, isConnected)
        : null;
    if (cacheKey != null &&
        domain._cacheKey == cacheKey &&
        domain._cachedResponse != null) {
      return domain._cachedResponse!;
    }
    try {
      final result = _api.command({'method': method});
      if (result['status'] == 'OK') {
        final resLive = result['${prefix}Live'] == true;
        final resSeq = result['${prefix}Seq'] is int
            ? result['${prefix}Seq'] as int
            : seq;
        if (cachePair != null && resSeq != null && resLive == isConnected) {
          domain._cacheKey = (cachePair, currentEpoch, resSeq, resLive);
          domain._cachedResponse = result;
        } else {
          domain.clearCache();
        }
      }
      return result;
    } catch (error) {
      return _handleCoreCommandFailure(error);
    }
  }

  ({String pair, String epoch})? _resolveConnectedDomainSession(
    Map<String, dynamic>? arguments, {
    required String featureKey,
    required String epochKey,
    required _PreRefreshSession preRefresh,
    required Object? preRefreshEpoch,
    required bool checkPreRefresh,
    bool allowFreshConnect = false,
  }) {
    final features = _connection['features'];
    if (_connection['connected'] != true ||
        features is! Map ||
        features[featureKey] != true) {
      return null;
    }
    final currentPair = _connection['pairId'];
    final currentEpoch =
        _connection[epochKey] ?? _connection['faceCollectionEpoch'];
    if (currentPair is! String ||
        !RustBridgeTransport._uuidPattern.hasMatch(currentPair) ||
        currentEpoch is! String ||
        !RustBridgeTransport._uuidPattern.hasMatch(currentEpoch)) {
      return null;
    }
    final argPair = arguments?['pairId'];
    if (argPair != null && argPair != currentPair) {
      return null;
    }
    final argEpoch = arguments?['epoch'];
    if (argEpoch != null && argEpoch != currentEpoch) {
      return null;
    }
    if (checkPreRefresh) {
      if (allowFreshConnect) {
        final prePair = preRefresh.pair;
        if ((preRefresh.connected ||
                (prePair is String && prePair.isNotEmpty) ||
                preRefreshEpoch != null) &&
            (prePair != currentPair || preRefreshEpoch != currentEpoch)) {
          return null;
        }
      } else if (!preRefresh.connected ||
          preRefresh.pair != currentPair ||
          preRefreshEpoch != currentEpoch) {
        return null;
      }
    }
    return (pair: currentPair, epoch: currentEpoch);
  }

  ({Map<String, dynamic>? response, Map<String, dynamic>? request})?
  _handleAppEcosystemCommand(
    String method,
    Map<String, dynamic>? arguments,
    _PreRefreshSession preRefresh,
  ) {
    switch (method) {
      case 'getWatchApps':
        return (
          response: _invokeSeqCachedRead(
            method: 'getWatchApps',
            featureKey: 'appManagement',
            prefix: 'watchApps',
            domain: _watchAppsDomain,
            requirePairOrConnected: true,
          ),
          request: null,
        );
      case 'refreshWatchApps':
      case 'uninstallWatchApp':
      case 'installSystemWatchApp':
        if (method != 'refreshWatchApps') {
          final bundleId = arguments?['bundleId'];
          if (bundleId is! String ||
              !WatchAppCatalog.isValidBundleId(bundleId)) {
            return (response: {'status': 'REJECTED'}, request: null);
          }
        }
        final session = _resolveConnectedDomainSession(
          arguments,
          featureKey: 'appManagement',
          epochKey: 'watchAppsEpoch',
          preRefresh: preRefresh,
          preRefreshEpoch: preRefresh.watchAppsEpoch,
          checkPreRefresh: true,
          allowFreshConnect: method == 'refreshWatchApps',
        );
        if (session == null) {
          return (response: {'status': 'UNAVAILABLE'}, request: null);
        }
        return (
          response: null,
          request: {
            'method': method,
            'pairId': session.pair,
            'epoch': session.epoch,
            if (method != 'refreshWatchApps')
              'bundleId': arguments!['bundleId'],
          },
        );
      case 'getWatchStorage':
        return (
          response: _invokeSeqCachedRead(
            method: 'getWatchStorage',
            featureKey: 'appStorage',
            prefix: 'watchStorage',
            domain: _watchStorageDomain,
            requirePairOrConnected: true,
          ),
          request: null,
        );
      case 'refreshWatchStorage':
      case 'purgeWatchStorageCache':
        if (method == 'purgeWatchStorageCache') {
          final bundleId = arguments?['bundleId'];
          if (bundleId is! String ||
              !WatchStorageSnapshot.isValidBundleId(bundleId)) {
            return (response: {'status': 'REJECTED'}, request: null);
          }
        }
        final session = _resolveConnectedDomainSession(
          arguments,
          featureKey: 'appStorage',
          epochKey: 'watchStorageEpoch',
          preRefresh: preRefresh,
          preRefreshEpoch: preRefresh.watchStorageEpoch,
          checkPreRefresh: true,
          allowFreshConnect: method == 'refreshWatchStorage',
        );
        if (session == null) {
          return (response: {'status': 'UNAVAILABLE'}, request: null);
        }
        return (
          response: null,
          request: {
            'method': method,
            'pairId': session.pair,
            'epoch': session.epoch,
            if (method == 'purgeWatchStorageCache')
              'bundleId': arguments!['bundleId'],
          },
        );
      case 'getWatchAppPreferences':
        return (
          response: _invokeSeqCachedRead(
            method: 'getWatchAppPreferences',
            featureKey: 'appLayout',
            prefix: 'watchAppPrefs',
            domain: _watchAppPrefsDomain,
            requirePairOrConnected: true,
          ),
          request: null,
        );
      case 'updateWatchAppPreferences':
        final payloadJson = arguments?['payloadJson'];
        if (payloadJson is! String ||
            payloadJson.isEmpty ||
            RustBridgeTransport._controlCharsPattern.hasMatch(payloadJson) ||
            utf8.encode(payloadJson).length >
                WatchAppPreferencesSnapshot.maxCommandJsonBytes) {
          return (response: {'status': 'REJECTED'}, request: null);
        }
        final session = _resolveConnectedDomainSession(
          arguments,
          featureKey: 'appLayout',
          epochKey: 'watchAppPrefsEpoch',
          preRefresh: preRefresh,
          preRefreshEpoch: preRefresh.watchAppPrefsEpoch,
          checkPreRefresh: true,
        );
        if (session == null) {
          return (response: {'status': 'UNAVAILABLE'}, request: null);
        }
        return (
          response: null,
          request: {
            'method': 'updateWatchAppPreferences',
            'pairId': session.pair,
            'epoch': session.epoch,
            'payloadJson': payloadJson,
          },
        );
      case 'getWatchAppInstallState':
        return (
          response: _invokeSeqCachedRead(
            method: 'getWatchAppInstallState',
            featureKey: 'appInstaller',
            prefix: 'watchAppInstall',
            domain: _watchAppInstallDomain,
            requirePairOrConnected: false,
          ),
          request: null,
        );
      case 'getWatchProfiles':
        return (
          response: _invokeSeqCachedRead(
            method: 'getWatchProfiles',
            featureKey: 'appInstaller',
            prefix: 'watchProfiles',
            domain: _watchProfilesDomain,
            requirePairOrConnected: false,
          ),
          request: null,
        );
      case 'cancelWatchAppUpload':
        final uploadId = arguments?['uploadId'];
        if (uploadId is! String ||
            !RustBridgeTransport._uuidPattern.hasMatch(uploadId)) {
          return (response: {'status': 'REJECTED'}, request: null);
        }
        return (
          response: null,
          request: {'method': 'cancelWatchAppUpload', 'uploadId': uploadId},
        );
      case 'beginWatchAppUpload':
      case 'appendWatchAppUpload':
      case 'finishWatchAppUpload':
      case 'installWatchAppFromPath':
      case 'cancelWatchAppInstall':
        return _handleWatchAppInstallCommand(method, arguments, preRefresh);
      case 'refreshWatchProfiles':
      case 'installWatchProfile':
      case 'removeWatchProfile':
        return _handleWatchProfileCommand(method, arguments, preRefresh);
      case 'getWatchConnectivityState':
        return (
          response: _invokeSeqCachedRead(
            method: 'getWatchConnectivityState',
            featureKey: 'watchConnectivity',
            prefix: 'watchConnectivity',
            domain: _watchConnectivityDomain,
            requirePairOrConnected: true,
          ),
          request: null,
        );
      case 'approveWatchConnectivityPlugin':
      case 'revokeWatchConnectivityPlugin':
      case 'rotateWatchConnectivityToken':
        return _handleWatchConnectivityCommand(method, arguments);
      default:
        return null;
    }
  }

  ({Map<String, dynamic>? response, Map<String, dynamic>? request})
  _handleWatchAppInstallCommand(
    String method,
    Map<String, dynamic>? arguments,
    _PreRefreshSession preRefresh,
  ) {
    final session = _resolveConnectedDomainSession(
      arguments,
      featureKey: 'appInstaller',
      epochKey: 'watchAppInstallEpoch',
      preRefresh: preRefresh,
      preRefreshEpoch: preRefresh.watchAppInstallEpoch,
      checkPreRefresh: method != 'cancelWatchAppInstall',
    );
    if (session == null) {
      return (response: {'status': 'UNAVAILABLE'}, request: null);
    }
    switch (method) {
      case 'beginWatchAppUpload':
        final totalBytes = arguments?['totalBytes'];
        final digest = arguments?['sha256'];
        if (totalBytes is! int ||
            totalBytes < 1 ||
            totalBytes > 128 * 1024 * 1024 ||
            digest is! String ||
            !RustBridgeTransport._sha256Pattern.hasMatch(digest)) {
          return (response: {'status': 'REJECTED'}, request: null);
        }
        return (
          response: null,
          request: {
            'method': 'beginWatchAppUpload',
            'pairId': session.pair,
            'epoch': session.epoch,
            'totalBytes': totalBytes,
            'sha256': digest,
          },
        );
      case 'appendWatchAppUpload':
        final uploadId = arguments?['uploadId'];
        final byteOffset = arguments?['byteOffset'];
        final chunk = arguments?['chunk'];
        if (uploadId is! String ||
            !RustBridgeTransport._uuidPattern.hasMatch(uploadId) ||
            byteOffset is! int ||
            byteOffset < 0 ||
            chunk is! Uint8List ||
            chunk.isEmpty ||
            chunk.length > 65536) {
          return (response: {'status': 'REJECTED'}, request: null);
        }
        return (
          response: null,
          request: {
            'method': 'appendWatchAppUpload',
            'pairId': session.pair,
            'epoch': session.epoch,
            'uploadId': uploadId,
            'byteOffset': byteOffset,
            'chunk': base64Encode(chunk),
          },
        );
      case 'finishWatchAppUpload':
        final uploadId = arguments?['uploadId'];
        final digest = arguments?['sha256'];
        if (uploadId is! String ||
            !RustBridgeTransport._uuidPattern.hasMatch(uploadId) ||
            digest is! String ||
            !RustBridgeTransport._sha256Pattern.hasMatch(digest)) {
          return (response: {'status': 'REJECTED'}, request: null);
        }
        return (
          response: null,
          request: {
            'method': 'finishWatchAppUpload',
            'pairId': session.pair,
            'epoch': session.epoch,
            'uploadId': uploadId,
            'sha256': digest,
          },
        );
      case 'installWatchAppFromPath':
        final filePath = arguments?['filePath'];
        if (filePath is! String ||
            filePath.isEmpty ||
            filePath.length > 4096 ||
            RustBridgeTransport._controlCharsPattern.hasMatch(filePath)) {
          return (response: {'status': 'REJECTED'}, request: null);
        }
        return (
          response: null,
          request: {
            'method': 'installWatchAppFromPath',
            'pairId': session.pair,
            'epoch': session.epoch,
            'filePath': filePath,
          },
        );
      default:
        return (
          response: null,
          request: {
            'method': 'cancelWatchAppInstall',
            'pairId': session.pair,
            'epoch': session.epoch,
          },
        );
    }
  }

  ({Map<String, dynamic>? response, Map<String, dynamic>? request})
  _handleWatchProfileCommand(
    String method,
    Map<String, dynamic>? arguments,
    _PreRefreshSession preRefresh,
  ) {
    final session = _resolveConnectedDomainSession(
      arguments,
      featureKey: 'appInstaller',
      epochKey: 'watchProfilesEpoch',
      preRefresh: preRefresh,
      preRefreshEpoch: preRefresh.watchProfilesEpoch,
      checkPreRefresh: true,
      allowFreshConnect: method == 'refreshWatchProfiles',
    );
    if (session == null) {
      return (response: {'status': 'UNAVAILABLE'}, request: null);
    }
    if (method == 'refreshWatchProfiles') {
      return (
        response: null,
        request: {
          'method': 'refreshWatchProfiles',
          'pairId': session.pair,
          'epoch': session.epoch,
        },
      );
    }
    if (method == 'installWatchProfile') {
      final profileBytes = arguments?['profileBytes'];
      final digest = arguments?['sha256'];
      if (profileBytes is! Uint8List ||
          profileBytes.isEmpty ||
          profileBytes.length > 128 * 1024 ||
          digest is! String ||
          !RustBridgeTransport._sha256Pattern.hasMatch(digest)) {
        return (response: {'status': 'REJECTED'}, request: null);
      }
      return (
        response: null,
        request: {
          'method': 'installWatchProfile',
          'pairId': session.pair,
          'epoch': session.epoch,
          'profileBytes': base64Encode(profileBytes),
          'sha256': digest,
        },
      );
    }
    final profileUuid = arguments?['profileUuid'];
    if (profileUuid is! String ||
        !WatchProfilesSnapshot.isValidProfileUuid(profileUuid)) {
      return (response: {'status': 'REJECTED'}, request: null);
    }
    return (
      response: null,
      request: {
        'method': 'removeWatchProfile',
        'pairId': session.pair,
        'epoch': session.epoch,
        'profileUuid': profileUuid,
      },
    );
  }

  ({Map<String, dynamic>? response, Map<String, dynamic>? request})
  _handleWatchConnectivityCommand(
    String method,
    Map<String, dynamic>? arguments,
  ) {
    final wcFeatures = _connection['features'];
    if (wcFeatures is! Map || wcFeatures['watchConnectivity'] != true) {
      return (response: {'status': 'UNAVAILABLE'}, request: null);
    }
    final isConnected = _connection['connected'] == true;
    final hasPair = _connection['hasPair'] == true;
    final currentPair = _connection['pairId'];
    if ((!isConnected && !hasPair) ||
        currentPair is! String ||
        !RustBridgeTransport._uuidPattern.hasMatch(currentPair)) {
      return (response: {'status': 'UNAVAILABLE'}, request: null);
    }
    final argPair = arguments?['pairId'];
    if (argPair != null && argPair != currentPair) {
      return (response: {'status': 'REJECTED'}, request: null);
    }
    if (method == 'approveWatchConnectivityPlugin') {
      final bundleId = arguments?['watchAppBundleId'];
      final rawName = arguments?['pluginName'] ?? arguments?['displayName'];
      if (bundleId is! String ||
          !WatchConnectivityState.isValidBundleId(bundleId) ||
          rawName is! String ||
          rawName.trim().isEmpty ||
          rawName.trim().length > 80 ||
          RustBridgeTransport._controlCharsPattern.hasMatch(rawName)) {
        return (response: {'status': 'REJECTED'}, request: null);
      }
      _watchConnectivityDomain.clearCache();
      return (
        response: null,
        request: {
          'method': method,
          'pairId': currentPair,
          'pluginName': rawName.trim(),
          'watchAppBundleId': bundleId,
        },
      );
    }
    final bindingId = arguments?['bindingId'];
    if (bindingId is! String ||
        !RustBridgeTransport._uuidPattern.hasMatch(bindingId)) {
      return (response: {'status': 'REJECTED'}, request: null);
    }
    _watchConnectivityDomain.clearCache();
    return (
      response: null,
      request: {
        'method': method,
        'pairId': currentPair,
        'bindingId': bindingId,
      },
    );
  }
}
