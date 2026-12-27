part of 'watch_provider.dart';

/// Offline-capable cache for Watch + local host network readiness so probe results
/// survive Watch disconnects cleanly (mirroring `_AppleAccountCompanionCache`).
final class _WatchReadinessCache {
  WatchReadinessSnapshot? snapshot;
  bool loading = false;
  bool requested = false;
  int generation = 0;
  int loadedRevision = -1;
  int loadedObservedAt = -1;
  int? loadedSeq;
  int loadedLastProbeAt = -1;
  bool loadedPasscodeKnown = false;
  bool? loadedHasPasscodeSet;
  bool loadedProxyAck = false;
  bool loadedLive = false;
  int? failedRevision;
  int? failedObservedAt;
  int? failedSeq;
  int? failedLastProbeAt;
  bool? failedLive;
  Future<WatchReadinessSnapshot?>? inFlightFetch;

  bool get hasFailure =>
      failedRevision != null ||
      failedObservedAt != null ||
      failedSeq != null ||
      failedLastProbeAt != null ||
      failedLive != null;

  bool get hasAnyState =>
      snapshot != null || loading || requested || hasFailure;

  bool matchesFailed(WatchReadinessMetadata meta, bool connected) =>
      hasFailure &&
      failedRevision == meta.revision &&
      failedObservedAt == meta.observedAt &&
      failedSeq == meta.seq &&
      failedLastProbeAt == meta.lastProbeAt &&
      failedLive == connected;

  void recordFailure(WatchReadinessMetadata meta, bool connected) {
    failedRevision = meta.revision;
    failedObservedAt = meta.observedAt;
    failedSeq = meta.seq;
    failedLastProbeAt = meta.lastProbeAt;
    failedLive = connected;
  }

  void clearFailure() {
    failedRevision = null;
    failedObservedAt = null;
    failedSeq = null;
    failedLastProbeAt = null;
    failedLive = null;
  }

  bool needsRefresh(WatchReadinessMetadata meta, bool connected) {
    if (snapshot == null) return true;
    if (meta.revision != null && meta.revision != loadedRevision) {
      return true;
    }
    if (meta.observedAt != null && meta.observedAt != loadedObservedAt) {
      return true;
    }
    if (meta.seq != null && meta.seq != loadedSeq) {
      return true;
    }
    if (meta.lastProbeAt != loadedLastProbeAt) {
      return true;
    }
    if (meta.passcodeKnown != loadedPasscodeKnown ||
        meta.hasPasscodeSet != loadedHasPasscodeSet ||
        meta.proxyAck != loadedProxyAck) {
      return true;
    }
    final liveExpected = connected && meta.pair != null && meta.epoch != null;
    if (liveExpected != loadedLive) {
      return true;
    }
    return false;
  }

  void downgradeToOffline() {
    if (snapshot != null && snapshot!.live) {
      snapshot = snapshot!.withoutWatchState();
    }
    loadedLive = false;
    loadedPasscodeKnown = false;
    loadedHasPasscodeSet = null;
    loadedProxyAck = false;
    if (failedLive == true) {
      clearFailure();
    }
  }

  void clear() {
    generation++;
    snapshot = null;
    loading = false;
    requested = false;
    loadedRevision = -1;
    loadedObservedAt = -1;
    loadedSeq = null;
    loadedLastProbeAt = -1;
    loadedPasscodeKnown = false;
    loadedHasPasscodeSet = null;
    loadedProxyAck = false;
    loadedLive = false;
    clearFailure();
    inFlightFetch = null;
  }
}

mixin _WatchProviderWalletMixin on _WatchProviderBase {
  void _abortActiveWalletUpload({required bool resetSessionRefs}) {
    if (_watchWalletLocalUpload.isBusy ||
        _watchWalletLocalUpload.stage == WatchWalletLocalUploadStage.queued) {
      _walletUploadGeneration++;
      _walletUploadCancelled = true;
      final staleUploadId = _activeWalletUploadId;
      _activeWalletUploadId = null;
      if (resetSessionRefs) {
        _walletUploadPair = null;
        _walletUploadEpoch = null;
      }
      if (staleUploadId != null) {
        unawaited(_bridge.cancelWatchWalletPassUpload(staleUploadId));
      }
      _watchWalletLocalUpload = const WatchWalletLocalUploadState();
    }
  }

  void _clearWatchWalletCache() {
    _walletUploadGeneration++;
    _walletUploadCancelled = true;
    final staleUploadId = _activeWalletUploadId;
    _activeWalletUploadId = null;
    _walletUploadPair = null;
    _walletUploadEpoch = null;
    if (staleUploadId != null) {
      unawaited(_bridge.cancelWatchWalletPassUpload(staleUploadId));
    }
    _watchWalletLocalUpload = const WatchWalletLocalUploadState();
    _watchWalletCache.clear();
  }

  void _syncWatchWalletState() {
    // 1. Connected session-scoped Watch Wallet pass cache.
    _syncDomainCache<WatchWalletSnapshot>(
      cache: _watchWalletCache,
      featureEnabled: _features.watchWallet,
      isObserved: () => _observations.watchWallet.observed,
      metaRevision: () => _observations.watchWallet.revision,
      metaEpoch: () => _observations.watchWallet.epoch,
      asOfflineReadOnly: (s) => s.asOfflineReadOnly(),
      isLive: (s) => s.live,
      startFetch: _startWatchWalletFetch,
      onClear: _clearWatchWalletCache,
      hasExtraStateToClear: () =>
          _watchWalletLocalUpload.stage != WatchWalletLocalUploadStage.idle ||
          _walletUploadPair != null,
      hasExtraPairMismatch: (currentPair) =>
          _walletUploadPair != null && currentPair != _walletUploadPair,
      onDisconnected: () {
        _abortActiveWalletUpload(resetSessionRefs: true);
      },
      onConnectedPreCheck: () {
        final activeEpoch = _activeWalletSession()?.epoch;
        if (activeEpoch != null &&
            _walletUploadEpoch != null &&
            activeEpoch != _walletUploadEpoch) {
          _abortActiveWalletUpload(resetSessionRefs: false);
          _walletUploadPair = null;
          _walletUploadEpoch = null;
        }
      },
      extraAutoFetchTrigger: () =>
          _watchWalletLocalUpload.stage == WatchWalletLocalUploadStage.queued ||
          (_observations.watchWallet.observed &&
              _observations.watchWallet.syncPhase?.isActive == true),
    );

    // 2. Offline-capable Watch & Network Readiness cache (NEVER wiped on disconnect!).
    if (!_features.watchWallet) {
      if (_watchReadinessCache.hasAnyState) {
        _watchReadinessCache.clear();
      }
      return;
    }
    final connected = _observations.device.isConnected;
    if (!connected && _watchReadinessCache.snapshot?.live == true) {
      _watchReadinessCache.downgradeToOffline();
    }
    final meta = _observations.watchReadiness;
    if (_watchReadinessCache.hasFailure &&
        !_watchReadinessCache.matchesFailed(meta, connected)) {
      _watchReadinessCache.clearFailure();
    }
    final shouldRefresh =
        (_watchReadinessCache.snapshot != null ||
            _watchReadinessCache.requested ||
            meta.observed) &&
        _watchReadinessCache.inFlightFetch == null &&
        _watchReadinessCache.needsRefresh(meta, connected) &&
        !_watchReadinessCache.matchesFailed(meta, connected);
    if (shouldRefresh) {
      unawaited(_startWatchReadinessFetch());
    }
  }

  WatchWalletMetadata get watchWalletMetadata => _observations.watchWallet;
  WatchWalletSnapshot? get watchWalletSnapshot => _watchWalletCache.snapshot;
  WatchWalletLocalUploadState get watchWalletLocalUpload =>
      _watchWalletLocalUpload;
  bool get watchWalletLoading => _watchWalletCache.loading;

  WatchReadinessMetadata get watchReadinessMetadata =>
      _observations.watchReadiness;
  WatchReadinessSnapshot? get watchReadinessSnapshot =>
      _watchReadinessCache.snapshot;
  bool get watchReadinessLoading => _watchReadinessCache.loading;

  Future<WatchWalletSnapshot?> getWatchWalletState({bool force = false}) {
    if (_disposed || !_features.watchWallet) return Future.value(null);
    return _getDomainSnapshot<WatchWalletSnapshot>(
      cache: _watchWalletCache,
      force: force,
      isObserved: () => _observations.watchWallet.observed,
      metaRevision: () => _observations.watchWallet.revision,
      metaEpoch: () => _observations.watchWallet.epoch,
      startFetch: _startWatchWalletFetch,
    );
  }

  Future<WatchWalletSnapshot?> _startWatchWalletFetch() =>
      _startDomainFetch<WatchWalletSnapshot>(
        cache: _watchWalletCache,
        fetch: (generation) => _fetchDomainSnapshot<WatchWalletSnapshot>(
          cache: _watchWalletCache,
          generation: generation,
          guardPairChange: true,
          isObserved: () => _observations.watchWallet.observed,
          metaRevision: () => _observations.watchWallet.revision,
          metaEpoch: () => _observations.watchWallet.epoch,
          fetchFromBridge: _bridge.getWatchWalletState,
          getPair: (s) => s.pair,
          getEpoch: (s) => s.epoch,
          getRevision: (s) => s.revision,
          isLive: (s) => s.live,
          asOfflineReadOnly: (s) => s.asOfflineReadOnly(),
          startFetch: _startWatchWalletFetch,
          onAccepted: (previous, effective) {
            if (effective.live &&
                _watchWalletLocalUpload.stage ==
                    WatchWalletLocalUploadStage.queued &&
                !effective.syncPhase.isActive) {
              _watchWalletLocalUpload = const WatchWalletLocalUploadState();
              _walletUploadPair = null;
              _walletUploadEpoch = null;
            }
          },
        ),
      );

  Future<WatchReadinessSnapshot?> getWatchReadinessState({bool force = false}) {
    if (_disposed || !_features.watchWallet) return Future.value(null);
    _watchReadinessCache.requested = true;
    if (force) {
      _watchReadinessCache.clearFailure();
    }
    final meta = _observations.watchReadiness;
    final connected = _observations.device.isConnected;
    if (!force &&
        _watchReadinessCache.snapshot != null &&
        !_watchReadinessCache.needsRefresh(meta, connected)) {
      return Future.value(_watchReadinessCache.snapshot);
    }
    final existing = _watchReadinessCache.inFlightFetch;
    if (existing != null && !force) return existing;
    return _startWatchReadinessFetch();
  }

  Future<WatchReadinessSnapshot?> _startWatchReadinessFetch() {
    final generation = ++_watchReadinessCache.generation;
    final request = _fetchWatchReadinessState(generation);
    if (generation == _watchReadinessCache.generation &&
        _watchReadinessCache.loading) {
      _watchReadinessCache.inFlightFetch = request;
    }
    return request;
  }

  Future<WatchReadinessSnapshot?> _fetchWatchReadinessState(
    int generation,
  ) async {
    final targetMeta = _observations.watchReadiness;
    final targetConnected = _observations.device.isConnected;
    final wasLoading = _watchReadinessCache.loading;
    _watchReadinessCache.loading = true;
    if (!wasLoading && !_disposed) notifyListeners();
    var succeeded = false;
    try {
      if (_disposed || generation != _watchReadinessCache.generation) {
        return null;
      }
      final fetched = await _bridge.getWatchReadinessState();
      if (_disposed || generation != _watchReadinessCache.generation) {
        return null;
      }
      if (fetched != null) {
        final effective = _observations.device.isConnected
            ? fetched
            : fetched.withoutWatchState();
        final currentMeta = _observations.watchReadiness;
        _watchReadinessCache.snapshot = effective;
        _watchReadinessCache.loadedRevision = effective.revision;
        _watchReadinessCache.loadedObservedAt = effective.updatedAtMs;
        _watchReadinessCache.loadedSeq = currentMeta.seq ?? targetMeta.seq;
        _watchReadinessCache.loadedLastProbeAt = effective.lastProbeAtMs;
        _watchReadinessCache.loadedPasscodeKnown = effective.passcodeKnown;
        _watchReadinessCache.loadedHasPasscodeSet = effective.hasPasscodeSet;
        _watchReadinessCache.loadedProxyAck =
            effective.proxyAnnouncementAcknowledged;
        _watchReadinessCache.loadedLive = effective.live;
        _watchReadinessCache.clearFailure();
        succeeded = true;
        return effective;
      }
      _watchReadinessCache.recordFailure(targetMeta, targetConnected);
      return _watchReadinessCache.snapshot;
    } finally {
      if (generation == _watchReadinessCache.generation) {
        if (!succeeded && !_disposed) {
          _watchReadinessCache.recordFailure(targetMeta, targetConnected);
        }
        _watchReadinessCache.inFlightFetch = null;
        _watchReadinessCache.loading = false;
        if (!_disposed) {
          notifyListeners();
          final currentMeta = _observations.watchReadiness;
          final currentConnected = _observations.device.isConnected;
          if (_features.watchWallet &&
              _watchReadinessCache.needsRefresh(
                currentMeta,
                currentConnected,
              ) &&
              !_watchReadinessCache.matchesFailed(
                currentMeta,
                currentConnected,
              ) &&
              (currentMeta.revision != targetMeta.revision ||
                  currentMeta.observedAt != targetMeta.observedAt ||
                  currentMeta.seq != targetMeta.seq ||
                  currentMeta.lastProbeAt != targetMeta.lastProbeAt ||
                  currentConnected != targetConnected)) {
            unawaited(_startWatchReadinessFetch());
          }
        }
      }
    }
  }

  ({String pair, String epoch})? _activeWalletSession() {
    if (!_observations.device.isConnected) return null;
    final pair =
        _observations.watchWallet.pair ??
        _observations.watchReadiness.pair ??
        _bridge.sessionPairId ??
        (_observations.device.id.isNotEmpty ? _observations.device.id : null);
    final epoch =
        _observations.watchWallet.epoch ??
        _observations.watchReadiness.epoch ??
        _bridge.sessionEpoch;
    if (pair == null || pair.isEmpty || epoch == null || epoch.isEmpty) {
      return null;
    }
    return (pair: pair, epoch: epoch);
  }

  bool _isWalletUploadActive(int uploadGen, String pairId, String epoch) {
    if (_disposed ||
        _walletUploadCancelled ||
        uploadGen != _walletUploadGeneration) {
      return false;
    }
    final active = _activeWalletSession();
    return active != null && active.pair == pairId && active.epoch == epoch;
  }

  void _setWalletLocalUploadState(WatchWalletLocalUploadState next) {
    if (_disposed || _watchWalletLocalUpload == next) return;
    _watchWalletLocalUpload = next;
    notifyListeners();
  }

  Future<WatchWalletCommandReceipt> refreshWatchWallet() async {
    if (_disposed ||
        !_features.watchWallet ||
        !_observations.device.isConnected) {
      return const WatchWalletCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
        errorCode: 'WATCH_NOT_CONNECTED',
      );
    }
    final session = _activeWalletSession();
    final receipt = await _bridge.refreshWatchWallet(
      pairId: session?.pair,
      epoch: session?.epoch,
    );
    if (!_disposed && receipt.accepted) {
      unawaited(getWatchWalletState(force: true));
    }
    return receipt;
  }

  Future<WatchWalletCommandReceipt> removeWatchWalletPass(
    String uniqueId,
  ) async {
    if (_disposed ||
        !_features.watchWallet ||
        !_observations.device.isConnected) {
      return const WatchWalletCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
        errorCode: 'WATCH_NOT_CONNECTED',
      );
    }
    if (!isValidCanonicalWalletUniqueId(uniqueId)) {
      return const WatchWalletCommandReceipt(
        status: 'REJECTED',
        accepted: false,
        errorCode: 'INVALID_ARGUMENT',
      );
    }
    final session = _activeWalletSession();
    if (session == null) {
      return const WatchWalletCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
        errorCode: 'WATCH_NOT_CONNECTED',
      );
    }
    final receipt = await _bridge.removeWatchWalletPass(
      uniqueId,
      pairId: session.pair,
      epoch: session.epoch,
    );
    if (!_disposed && receipt.accepted) {
      unawaited(getWatchWalletState(force: true));
    }
    return receipt;
  }

  Future<WatchWalletCommandReceipt> refreshWatchReadiness() async {
    if (_disposed || !_features.watchWallet) {
      return const WatchWalletCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
      );
    }
    final session = _activeWalletSession();
    final receipt = await _bridge.refreshWatchReadiness(
      pairId: session?.pair,
      epoch: session?.epoch,
    );
    if (!_disposed) {
      if (receipt.readiness != null) {
        final effective = _observations.device.isConnected
            ? receipt.readiness!
            : receipt.readiness!.withoutWatchState();
        _watchReadinessCache.snapshot = effective;
        _watchReadinessCache.loadedRevision = effective.revision;
        _watchReadinessCache.loadedObservedAt = effective.updatedAtMs;
        _watchReadinessCache.loadedSeq = _observations.watchReadiness.seq;
        _watchReadinessCache.loadedLastProbeAt = effective.lastProbeAtMs;
        _watchReadinessCache.loadedPasscodeKnown = effective.passcodeKnown;
        _watchReadinessCache.loadedHasPasscodeSet = effective.hasPasscodeSet;
        _watchReadinessCache.loadedProxyAck =
            effective.proxyAnnouncementAcknowledged;
        _watchReadinessCache.loadedLive = effective.live;
        notifyListeners();
      }
      if (receipt.accepted) {
        unawaited(getWatchReadinessState(force: true));
      }
    }
    return receipt;
  }

  /// Imports a picked `.pkpass` file to the connected Apple Watch via Desktop
  /// fast-path (`<= 4 MiB`) or streaming 64 KiB chunks (`<= 8 MiB`).
  /// Always deletes Android picked temp files and zeroes chunk buffers in `finally`.
  Future<WatchWalletCommandReceipt> importWalletPass(
    PickedWalletPassFile pickedFile,
  ) async {
    Future<void> deleteTempIfOwned() async {
      if (!pickedFile.isTemporaryFile) return;
      try {
        await File(pickedFile.path).delete();
      } catch (_) {
        // Best-effort cleanup of Android picker temp file.
      }
    }

    if (_disposed ||
        !_features.watchWallet ||
        !_observations.device.isConnected) {
      await deleteTempIfOwned();
      return const WatchWalletCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
        errorCode: 'WATCH_NOT_CONNECTED',
      );
    }
    if (_watchWalletLocalUpload.isBusy ||
        (_watchWalletCache.snapshot?.live == true &&
            _watchWalletCache.snapshot!.syncPhase.isActive)) {
      await deleteTempIfOwned();
      return const WatchWalletCommandReceipt(
        status: 'REJECTED',
        accepted: false,
        errorCode: 'BUSY',
      );
    }
    final session = _activeWalletSession();
    if (session == null) {
      await deleteTempIfOwned();
      return const WatchWalletCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
        errorCode: 'WATCH_NOT_CONNECTED',
      );
    }

    final uploadGen = ++_walletUploadGeneration;
    _walletUploadCancelled = false;
    _walletUploadPair = session.pair;
    _walletUploadEpoch = session.epoch;
    _watchWalletCache.requested = true;

    String? uploadId;
    var queued = false;
    final chunkBuf = Uint8List(kWatchWalletChunkBytes);

    try {
      final file = File(pickedFile.path);
      final actualLength = await file.length();
      if (!_isWalletUploadActive(uploadGen, session.pair, session.epoch)) {
        return const WatchWalletCommandReceipt(
          status: 'CANCELLED',
          accepted: false,
        );
      }
      if (actualLength <= 0) {
        _setWalletLocalUploadState(
          WatchWalletLocalUploadState(
            stage: WatchWalletLocalUploadStage.failed,
            fileName: pickedFile.name,
            errorCode: 'EMPTY_FILE',
          ),
        );
        return const WatchWalletCommandReceipt(
          status: 'REJECTED',
          accepted: false,
          errorCode: 'EMPTY_FILE',
        );
      }
      if (actualLength > kWatchWalletMaxPassBytes) {
        _setWalletLocalUploadState(
          WatchWalletLocalUploadState(
            stage: WatchWalletLocalUploadStage.failed,
            fileName: pickedFile.name,
            totalBytes: actualLength,
            errorCode: 'OVERSIZED',
          ),
        );
        return const WatchWalletCommandReceipt(
          status: 'REJECTED',
          accepted: false,
          errorCode: 'OVERSIZED',
        );
      }

      _setWalletLocalUploadState(
        WatchWalletLocalUploadState(
          stage: WatchWalletLocalUploadStage.preparing,
          fileName: pickedFile.name,
          bytesSent: 0,
          totalBytes: actualLength,
        ),
      );
      await Future<void>.delayed(Duration.zero);
      if (!_isWalletUploadActive(uploadGen, session.pair, session.epoch)) {
        return const WatchWalletCommandReceipt(
          status: 'CANCELLED',
          accepted: false,
        );
      }

      // Desktop fast-path for local .pkpass <= 4 MiB.
      final useDesktopFastPath =
          _bridge.platform != CompanionPlatform.android &&
          !pickedFile.isTemporaryFile &&
          actualLength <= kWatchWalletFastPathMaxBytes;
      if (useDesktopFastPath) {
        final receipt = await _bridge.stageWatchWalletPassFromPath(
          pairId: session.pair,
          epoch: session.epoch,
          filePath: pickedFile.path,
          sha256: pickedFile.sha256,
        );
        if (!_isWalletUploadActive(uploadGen, session.pair, session.epoch)) {
          return const WatchWalletCommandReceipt(
            status: 'CANCELLED',
            accepted: false,
          );
        }
        if (receipt.status == 'QUEUED') {
          queued = true;
          _setWalletLocalUploadState(
            WatchWalletLocalUploadState(
              stage: WatchWalletLocalUploadStage.queued,
              fileName: pickedFile.name,
              bytesSent: actualLength,
              totalBytes: actualLength,
              requestId: receipt.requestId,
            ),
          );
          unawaited(getWatchWalletState(force: true));
        } else {
          _setWalletLocalUploadState(
            WatchWalletLocalUploadState(
              stage: WatchWalletLocalUploadStage.failed,
              fileName: pickedFile.name,
              totalBytes: actualLength,
              errorCode: receipt.errorCode ?? receipt.status,
            ),
          );
        }
        return receipt;
      }

      // Streaming 64 KiB chunked upload path (always on Android; Desktop > 4 MiB).
      final start = await _bridge.beginWatchWalletPassUpload(
        pairId: session.pair,
        epoch: session.epoch,
        totalBytes: actualLength,
        sha256: pickedFile.sha256,
      );
      if (!_isWalletUploadActive(uploadGen, session.pair, session.epoch)) {
        if (start.uploadId != null) {
          await _bridge.cancelWatchWalletPassUpload(start.uploadId!);
        }
        return const WatchWalletCommandReceipt(
          status: 'CANCELLED',
          accepted: false,
        );
      }
      if (start.status != 'UPLOADING' || start.uploadId == null) {
        _setWalletLocalUploadState(
          WatchWalletLocalUploadState(
            stage: WatchWalletLocalUploadStage.failed,
            fileName: pickedFile.name,
            totalBytes: actualLength,
            errorCode: start.errorCode ?? start.status,
          ),
        );
        return start;
      }

      uploadId = start.uploadId!;
      _activeWalletUploadId = uploadId;
      _setWalletLocalUploadState(
        WatchWalletLocalUploadState(
          stage: WatchWalletLocalUploadStage.uploading,
          fileName: pickedFile.name,
          bytesSent: 0,
          totalBytes: actualLength,
          uploadId: uploadId,
        ),
      );

      var byteOffset = 0;
      var filled = 0;

      Future<WatchWalletCommandReceipt?> sendSlice(Uint8List slice) async {
        try {
          final resp = await _bridge.appendWatchWalletPassUpload(
            pairId: session.pair,
            epoch: session.epoch,
            uploadId: uploadId!,
            byteOffset: byteOffset,
            chunk: slice,
          );
          if (!_isWalletUploadActive(uploadGen, session.pair, session.epoch)) {
            return const WatchWalletCommandReceipt(
              status: 'CANCELLED',
              accepted: false,
            );
          }
          final expectedEnd = byteOffset + slice.length;
          if (resp.status != 'UPLOADING' || resp.byteOffset != expectedEnd) {
            _setWalletLocalUploadState(
              WatchWalletLocalUploadState(
                stage: WatchWalletLocalUploadStage.failed,
                fileName: pickedFile.name,
                bytesSent: byteOffset,
                totalBytes: actualLength,
                errorCode: resp.errorCode ?? resp.status,
              ),
            );
            return WatchWalletCommandReceipt(
              status: resp.status == 'UPLOADING' ? 'REJECTED' : resp.status,
              accepted: false,
              errorCode: resp.errorCode ?? 'OFFSET_MISMATCH',
            );
          }
          byteOffset = expectedEnd;
          _setWalletLocalUploadState(
            WatchWalletLocalUploadState(
              stage: WatchWalletLocalUploadStage.uploading,
              fileName: pickedFile.name,
              bytesSent: byteOffset,
              totalBytes: actualLength,
              uploadId: uploadId,
            ),
          );
          return null;
        } finally {
          slice.fillRange(0, slice.length, 0);
        }
      }

      await for (final rawChunk in file.openRead()) {
        if (!_isWalletUploadActive(uploadGen, session.pair, session.epoch)) {
          return const WatchWalletCommandReceipt(
            status: 'CANCELLED',
            accepted: false,
          );
        }
        var pos = 0;
        while (pos < rawChunk.length) {
          final take = (rawChunk.length - pos).clamp(
            0,
            kWatchWalletChunkBytes - filled,
          );
          chunkBuf.setRange(filled, filled + take, rawChunk, pos);
          filled += take;
          pos += take;
          if (filled == kWatchWalletChunkBytes) {
            final slice = Uint8List.fromList(chunkBuf);
            filled = 0;
            final failure = await sendSlice(slice);
            if (failure != null) return failure;
          }
        }
      }
      if (filled > 0) {
        final slice = Uint8List.fromList(
          Uint8List.sublistView(chunkBuf, 0, filled),
        );
        filled = 0;
        final failure = await sendSlice(slice);
        if (failure != null) return failure;
      }

      if (byteOffset != actualLength) {
        _setWalletLocalUploadState(
          WatchWalletLocalUploadState(
            stage: WatchWalletLocalUploadStage.failed,
            fileName: pickedFile.name,
            bytesSent: byteOffset,
            totalBytes: actualLength,
            errorCode: 'OFFSET_MISMATCH',
          ),
        );
        return const WatchWalletCommandReceipt(
          status: 'REJECTED',
          accepted: false,
          errorCode: 'OFFSET_MISMATCH',
        );
      }

      _setWalletLocalUploadState(
        WatchWalletLocalUploadState(
          stage: WatchWalletLocalUploadStage.finalizing,
          fileName: pickedFile.name,
          bytesSent: actualLength,
          totalBytes: actualLength,
          uploadId: uploadId,
        ),
      );
      final finish = await _bridge.finishWatchWalletPassUpload(
        pairId: session.pair,
        epoch: session.epoch,
        uploadId: uploadId,
        sha256: pickedFile.sha256,
      );
      if (!_isWalletUploadActive(uploadGen, session.pair, session.epoch)) {
        return const WatchWalletCommandReceipt(
          status: 'CANCELLED',
          accepted: false,
        );
      }
      if (finish.status == 'QUEUED') {
        queued = true;
        _setWalletLocalUploadState(
          WatchWalletLocalUploadState(
            stage: WatchWalletLocalUploadStage.queued,
            fileName: pickedFile.name,
            bytesSent: actualLength,
            totalBytes: actualLength,
            uploadId: finish.uploadId ?? uploadId,
            requestId: finish.requestId,
          ),
        );
        unawaited(getWatchWalletState(force: true));
      } else {
        _setWalletLocalUploadState(
          WatchWalletLocalUploadState(
            stage: WatchWalletLocalUploadStage.failed,
            fileName: pickedFile.name,
            bytesSent: actualLength,
            totalBytes: actualLength,
            errorCode: finish.errorCode ?? finish.status,
          ),
        );
      }
      return finish;
    } on FileSystemException {
      if (!_isWalletUploadActive(uploadGen, session.pair, session.epoch)) {
        return const WatchWalletCommandReceipt(
          status: 'CANCELLED',
          accepted: false,
        );
      }
      _setWalletLocalUploadState(
        WatchWalletLocalUploadState(
          stage: WatchWalletLocalUploadStage.failed,
          fileName: pickedFile.name,
          totalBytes: pickedFile.totalBytes,
          errorCode: 'INVALID_PKPASS',
        ),
      );
      return const WatchWalletCommandReceipt(
        status: 'REJECTED',
        accepted: false,
        errorCode: 'INVALID_PKPASS',
      );
    } catch (_) {
      if (!_isWalletUploadActive(uploadGen, session.pair, session.epoch)) {
        return const WatchWalletCommandReceipt(
          status: 'CANCELLED',
          accepted: false,
        );
      }
      _setWalletLocalUploadState(
        WatchWalletLocalUploadState(
          stage: WatchWalletLocalUploadStage.failed,
          fileName: pickedFile.name,
          totalBytes: pickedFile.totalBytes,
          errorCode: 'UNAVAILABLE',
        ),
      );
      return const WatchWalletCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
        errorCode: 'UNAVAILABLE',
      );
    } finally {
      chunkBuf.fillRange(0, chunkBuf.length, 0);
      if (_activeWalletUploadId == uploadId) {
        _activeWalletUploadId = null;
      }
      if (!queued && uploadGen == _walletUploadGeneration) {
        _walletUploadPair = null;
        _walletUploadEpoch = null;
        if (_watchWalletLocalUpload.isBusy) {
          _setWalletLocalUploadState(
            WatchWalletLocalUploadState(
              stage: WatchWalletLocalUploadStage.failed,
              fileName: pickedFile.name,
              totalBytes: pickedFile.totalBytes,
              errorCode: 'UNAVAILABLE',
            ),
          );
        }
      }
      if (uploadId != null && !queued) {
        try {
          await _bridge.cancelWatchWalletPassUpload(uploadId);
        } catch (_) {
          // Best-effort cleanup of abandoned staging upload.
        }
      }
      await deleteTempIfOwned();
    }
  }
}
