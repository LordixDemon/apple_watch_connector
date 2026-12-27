part of 'rust_bridge_transport.dart';

extension _RustBridgeTransportWallet on RustBridgeTransport {
  bool get _watchWalletFeatureEnabled {
    final features = _connection['features'];
    return features is Map && features['watchWallet'] == true;
  }

  /// Offline-capable readiness read (exempt from `_resolveConnectedDomainSession`).
  Map<String, dynamic> _invokeWatchReadinessRead(
    Map<String, dynamic>? arguments,
  ) {
    if (!_watchWalletFeatureEnabled) {
      return {'status': 'UNAVAILABLE', 'accepted': false};
    }
    final hasPairArg =
        arguments != null &&
        arguments.containsKey('pairId') &&
        arguments['pairId'] != null;
    final hasEpochArg =
        arguments != null &&
        arguments.containsKey('epoch') &&
        arguments['epoch'] != null;
    final hasExplicitSessionArgs = hasPairArg || hasEpochArg;
    final isConnected = _connection['connected'] == true;
    final rawPair = _connection['pairId'];
    final validPair = rawPair is String && rawPair.isNotEmpty ? rawPair : null;
    final seq = _watchReadinessDomain.lastSeq;
    final cacheKey = !hasExplicitSessionArgs && seq != null
        ? ('watchReadiness', isConnected ? validPair : null, seq, isConnected)
        : null;
    if (cacheKey != null &&
        _watchReadinessDomain._cacheKey == cacheKey &&
        _watchReadinessDomain._cachedResponse != null) {
      return _watchReadinessDomain._cachedResponse!;
    }
    try {
      final result = _api.command({
        'method': 'getWatchReadinessState',
        if (hasPairArg) 'pairId': arguments['pairId'],
        if (hasEpochArg) 'epoch': arguments['epoch'],
      });
      if (!hasExplicitSessionArgs && result['status'] == 'OK') {
        final resSeq = result['watchReadinessSeq'] is int
            ? result['watchReadinessSeq'] as int
            : seq;
        if (resSeq != null && result['watchReadiness'] != null) {
          _watchReadinessDomain._cacheKey = (
            'watchReadiness',
            isConnected ? validPair : null,
            resSeq,
            isConnected,
          );
          _watchReadinessDomain._cachedResponse = result;
        } else {
          _watchReadinessDomain.clearCache();
        }
      }
      return result;
    } catch (error) {
      return _handleCoreCommandFailure(error);
    }
  }

  _TransportCommandResult? _handleWalletCommand(
    String method,
    Map<String, dynamic>? arguments,
    _PreRefreshSession preRefresh,
  ) {
    switch (method) {
      case 'getWatchReadinessState':
        return (response: _invokeWatchReadinessRead(arguments), request: null);
      case 'refreshWatchReadiness':
        if (!_watchWalletFeatureEnabled) {
          return RustBridgeTransport._transportUnavailable();
        }
        _watchReadinessDomain.clearCache();
        final isConnected = _connection['connected'] == true;
        final currentPair = _connection['pairId'];
        final currentEpoch =
            _connection['watchReadinessEpoch'] ??
            _connection['watchWalletEpoch'] ??
            _connection['faceCollectionEpoch'];
        final pairArg = arguments?['pairId'];
        final epochArg = arguments?['epoch'];
        return RustBridgeTransport._transportRequest({
          'method': 'refreshWatchReadiness',
          if (isConnected && pairArg is String)
            'pairId': pairArg
          else if (isConnected &&
              currentPair is String &&
              RustBridgeTransport._uuidPattern.hasMatch(currentPair))
            'pairId': currentPair,
          if (isConnected && epochArg is String)
            'epoch': epochArg
          else if (isConnected &&
              currentEpoch is String &&
              RustBridgeTransport._uuidPattern.hasMatch(currentEpoch))
            'epoch': currentEpoch,
        });
      case 'getWatchWalletState':
        return (
          response: _invokeSeqCachedRead(
            method: 'getWatchWalletState',
            featureKey: 'watchWallet',
            prefix: 'watchWallet',
            domain: _watchWalletDomain,
            requirePairOrConnected: false,
          ),
          request: null,
        );
      case 'cancelWatchWalletPassUpload':
        if (!_watchWalletFeatureEnabled) {
          return RustBridgeTransport._transportUnavailable();
        }
        final uploadId = arguments?['uploadId'];
        if (uploadId is! String ||
            !RustBridgeTransport._uuidPattern.hasMatch(uploadId)) {
          return RustBridgeTransport._transportRejected(
            errorCode: 'INVALID_ARGUMENT',
          );
        }
        return RustBridgeTransport._transportRequest({
          'method': 'cancelWatchWalletPassUpload',
          'uploadId': uploadId,
        });
      case 'refreshWatchWallet':
      case 'stageWatchWalletPassFromPath':
      case 'beginWatchWalletPassUpload':
      case 'appendWatchWalletPassUpload':
      case 'finishWatchWalletPassUpload':
      case 'removeWatchWalletPass':
        final session = _resolveConnectedDomainSession(
          arguments,
          featureKey: 'watchWallet',
          epochKey: 'watchWalletEpoch',
          preRefresh: preRefresh,
          preRefreshEpoch: preRefresh.watchWalletEpoch,
          checkPreRefresh: true,
          allowFreshConnect: method == 'refreshWatchWallet',
        );
        if (session == null) {
          return RustBridgeTransport._transportUnavailable(
            errorCode: 'WATCH_NOT_CONNECTED',
          );
        }
        switch (method) {
          case 'refreshWatchWallet':
            return RustBridgeTransport._transportRequest({
              'method': 'refreshWatchWallet',
              'pairId': session.pair,
              'epoch': session.epoch,
            });
          case 'stageWatchWalletPassFromPath':
            final filePath = arguments?['filePath'];
            final digest = arguments?['sha256'];
            if (filePath is! String ||
                filePath.isEmpty ||
                filePath.length > 4096 ||
                RustBridgeTransport._controlCharsPattern.hasMatch(filePath) ||
                digest is! String ||
                !RustBridgeTransport._sha256Pattern.hasMatch(digest)) {
              return RustBridgeTransport._transportRejected(
                errorCode: 'INVALID_ARGUMENT',
              );
            }
            return RustBridgeTransport._transportRequest({
              'method': 'stageWatchWalletPassFromPath',
              'pairId': session.pair,
              'epoch': session.epoch,
              'filePath': filePath,
              'sha256': digest,
            });
          case 'beginWatchWalletPassUpload':
            final totalBytes = arguments?['totalBytes'];
            final digest = arguments?['sha256'];
            if (totalBytes is! int ||
                totalBytes < 1 ||
                totalBytes > kWatchWalletMaxPassBytes ||
                digest is! String ||
                !RustBridgeTransport._sha256Pattern.hasMatch(digest)) {
              return RustBridgeTransport._transportRejected(
                errorCode: totalBytes is int && totalBytes == 0
                    ? 'EMPTY_FILE'
                    : (totalBytes is int &&
                              totalBytes > kWatchWalletMaxPassBytes
                          ? 'OVERSIZED'
                          : 'INVALID_ARGUMENT'),
              );
            }
            return RustBridgeTransport._transportRequest({
              'method': 'beginWatchWalletPassUpload',
              'pairId': session.pair,
              'epoch': session.epoch,
              'totalBytes': totalBytes,
              'sha256': digest,
            });
          case 'appendWatchWalletPassUpload':
            final uploadId = arguments?['uploadId'];
            final byteOffset = arguments?['byteOffset'];
            final chunkB64 = RustBridgeTransport._encodeBytesBase64Zeroized(
              arguments?['chunk'],
              maxBytes: kWatchWalletChunkBytes,
            );
            if (uploadId is! String ||
                !RustBridgeTransport._uuidPattern.hasMatch(uploadId) ||
                byteOffset is! int ||
                byteOffset < 0 ||
                chunkB64 == null) {
              return RustBridgeTransport._transportRejected(
                errorCode: 'INVALID_ARGUMENT',
              );
            }
            return RustBridgeTransport._transportRequest({
              'method': 'appendWatchWalletPassUpload',
              'pairId': session.pair,
              'epoch': session.epoch,
              'uploadId': uploadId,
              'byteOffset': byteOffset,
              'chunk': chunkB64,
            });
          case 'finishWatchWalletPassUpload':
            final uploadId = arguments?['uploadId'];
            final digest = arguments?['sha256'];
            if (uploadId is! String ||
                !RustBridgeTransport._uuidPattern.hasMatch(uploadId) ||
                digest is! String ||
                !RustBridgeTransport._sha256Pattern.hasMatch(digest)) {
              return RustBridgeTransport._transportRejected(
                errorCode: 'INVALID_ARGUMENT',
              );
            }
            return RustBridgeTransport._transportRequest({
              'method': 'finishWatchWalletPassUpload',
              'pairId': session.pair,
              'epoch': session.epoch,
              'uploadId': uploadId,
              'sha256': digest,
            });
          default: // removeWatchWalletPass
            final uniqueId = arguments?['uniqueId'];
            if (uniqueId is! String ||
                !isValidCanonicalWalletUniqueId(uniqueId)) {
              return RustBridgeTransport._transportRejected(
                errorCode: 'INVALID_ARGUMENT',
              );
            }
            return RustBridgeTransport._transportRequest({
              'method': 'removeWatchWalletPass',
              'pairId': session.pair,
              'epoch': session.epoch,
              'uniqueId': uniqueId,
            });
        }
      default:
        return null;
    }
  }
}
