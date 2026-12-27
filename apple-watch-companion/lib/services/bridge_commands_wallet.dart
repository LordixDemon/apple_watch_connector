part of 'bridge_commands.dart';

/// Phase A5: Apple Wallet (`.pkpass`) Sync & Autonomous Apple Pay / App Store Readiness.
mixin BridgeWalletCommands on BridgeCommands {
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

  Map<String, dynamic>? _optionalPairEpochArgs({String? pairId, String? epoch}) {
    final args = <String, dynamic>{
      if (pairId != null && pairId.isNotEmpty) 'pairId': pairId,
      if (epoch != null && epoch.isNotEmpty) 'epoch': epoch,
    };
    return args.isEmpty ? null : args;
  }

  /// Reads the latest live Watch Wallet pass sync snapshot.
  Future<WatchWalletSnapshot?> getWatchWalletState({
    String? pairId,
    String? epoch,
  }) => _invokeDomainRead(
    'getWatchWalletState',
    WatchWalletSnapshot.fromBridgeResponse,
    _optionalPairEpochArgs(pairId: pairId, epoch: epoch),
  );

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
    if (!BridgeCommands._uuidPattern.hasMatch(pairId) ||
        !BridgeCommands._uuidPattern.hasMatch(epoch) ||
        filePath.isEmpty ||
        filePath.length > 4096 ||
        BridgeCommands._controlCharsPattern.hasMatch(filePath) ||
        !BridgeCommands._sha256Pattern.hasMatch(sha256)) {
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
    if (!BridgeCommands._uuidPattern.hasMatch(pairId) ||
        !BridgeCommands._uuidPattern.hasMatch(epoch) ||
        !BridgeCommands._sha256Pattern.hasMatch(sha256)) {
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
    if (!BridgeCommands._uuidPattern.hasMatch(pairId) ||
        !BridgeCommands._uuidPattern.hasMatch(epoch) ||
        !BridgeCommands._uuidPattern.hasMatch(uploadId) ||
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
    if (!BridgeCommands._uuidPattern.hasMatch(pairId) ||
        !BridgeCommands._uuidPattern.hasMatch(epoch) ||
        !BridgeCommands._uuidPattern.hasMatch(uploadId) ||
        !BridgeCommands._sha256Pattern.hasMatch(sha256)) {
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
    if (!BridgeCommands._uuidPattern.hasMatch(uploadId)) {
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
  }) => _invokeDomainRead(
    'getWatchReadinessState',
    WatchReadinessSnapshot.fromBridgeResponse,
    _optionalPairEpochArgs(pairId: pairId, epoch: epoch),
  );

  /// Triggers the 4-endpoint network probe (and Watch passcode/relay refresh when connected).
  /// Works offline & connected; rate-limited to once per 5 s (`RATE_LIMITED`).
  Future<WatchWalletCommandReceipt> refreshWatchReadiness({
    String? pairId,
    String? epoch,
  }) {
    final pair = pairId ?? watchReadiness.pair ?? sessionPairId;
    final ep = epoch ?? watchReadiness.epoch ?? sessionEpoch;
    return _invokeWalletReceipt(
      'refreshWatchReadiness',
      _optionalPairEpochArgs(pairId: pair, epoch: ep),
    );
  }
}
