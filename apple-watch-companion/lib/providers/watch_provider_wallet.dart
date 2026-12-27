part of 'watch_provider.dart';

mixin _WatchProviderWalletMixin on _WatchProviderBase {
  (int?, int?, int?, int) _watchReadinessFailureKey(
    WatchReadinessMetadata meta,
  ) => (meta.revision, meta.observedAt, meta.seq, meta.lastProbeAt);

  bool _watchReadinessNeedsRefresh(
    WatchReadinessMetadata meta,
    bool connected,
  ) {
    final snapshot = _watchReadinessCache.snapshot;
    if (snapshot == null) return true;
    if (meta.revision != null && meta.revision != snapshot.revision) {
      return true;
    }
    if (meta.observedAt != null &&
        meta.observedAt != _watchReadinessCache.loadedObservedAt) {
      return true;
    }
    if (meta.seq != null && meta.seq != _watchReadinessCache.loadedSeq) {
      return true;
    }
    if (meta.lastProbeAt != snapshot.lastProbeAtMs) {
      return true;
    }
    if (meta.passcodeKnown != snapshot.passcodeKnown ||
        meta.hasPasscodeSet != snapshot.hasPasscodeSet ||
        meta.proxyAck != snapshot.proxyAnnouncementAcknowledged) {
      return true;
    }
    final liveExpected = connected && meta.pair != null && meta.epoch != null;
    if (liveExpected != snapshot.live) {
      return true;
    }
    return false;
  }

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
    final connected = _observations.device.isConnected;
    final meta = _observations.watchReadiness;
    _syncOfflineCache<WatchReadinessSnapshot, (int?, int?, int?, int)>(
      cache: _watchReadinessCache,
      featureEnabled: _features.watchWallet,
      observed: meta.observed,
      failureKey: _watchReadinessFailureKey(meta),
      failureLive: connected,
      beforeCheck: () {
        if (!connected && _watchReadinessCache.snapshot?.live == true) {
          _watchReadinessCache.downgradeToOffline();
        }
      },
      needsRefresh: () => _watchReadinessNeedsRefresh(meta, connected),
      startFetch: _startWatchReadinessFetch,
    );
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

  Future<WatchReadinessSnapshot?> getWatchReadinessState({
    bool force = false,
  }) => _getOfflineSnapshot<WatchReadinessSnapshot, (int?, int?, int?, int)>(
    cache: _watchReadinessCache,
    featureEnabled: _features.watchWallet,
    force: force,
    needsRefresh: () => _watchReadinessNeedsRefresh(
      _observations.watchReadiness,
      _observations.device.isConnected,
    ),
    startFetch: _startWatchReadinessFetch,
  );

  Future<WatchReadinessSnapshot?> _startWatchReadinessFetch() =>
      _startOfflineFetch<WatchReadinessSnapshot, (int?, int?, int?, int)>(
        cache: _watchReadinessCache,
        fetch: (generation) =>
            _fetchOfflineSnapshot<
              WatchReadinessSnapshot,
              (int?, int?, int?, int)
            >(
              cache: _watchReadinessCache,
              generation: generation,
              featureEnabled: () => _features.watchWallet,
              currentFailureKey: () =>
                  _watchReadinessFailureKey(_observations.watchReadiness),
              currentFailureLive: () => _observations.device.isConnected,
              currentSeq: () => _observations.watchReadiness.seq,
              getObservedAt: (s) => s.updatedAtMs,
              fetchFromBridge: _bridge.getWatchReadinessState,
              normalizeFetched: (fetched) => _observations.device.isConnected
                  ? fetched
                  : fetched.withoutWatchState(),
              needsRefresh: () => _watchReadinessNeedsRefresh(
                _observations.watchReadiness,
                _observations.device.isConnected,
              ),
              startFetch: _startWatchReadinessFetch,
            ),
      );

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
        _watchReadinessCache.loadedObservedAt = effective.updatedAtMs;
        _watchReadinessCache.loadedSeq = _observations.watchReadiness.seq;
        notifyListeners();
      }
      if (receipt.accepted) {
        unawaited(getWatchReadinessState(force: true));
      }
    }
    return receipt;
  }

  Future<({bool queued, WatchWalletCommandReceipt receipt})>
  _importWalletPassDesktopFastPath({
    required PickedWalletPassFile pickedFile,
    required ({String pair, String epoch}) session,
    required int uploadGen,
    required int actualLength,
  }) async {
    final receipt = await _bridge.stageWatchWalletPassFromPath(
      pairId: session.pair,
      epoch: session.epoch,
      filePath: pickedFile.path,
      sha256: pickedFile.sha256,
    );
    if (!_isWalletUploadActive(uploadGen, session.pair, session.epoch)) {
      return (
        queued: false,
        receipt: const WatchWalletCommandReceipt(
          status: 'CANCELLED',
          accepted: false,
        ),
      );
    }
    if (receipt.status == 'QUEUED') {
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
      return (queued: true, receipt: receipt);
    }
    _setWalletLocalUploadState(
      WatchWalletLocalUploadState(
        stage: WatchWalletLocalUploadStage.failed,
        fileName: pickedFile.name,
        totalBytes: actualLength,
        errorCode: receipt.errorCode ?? receipt.status,
      ),
    );
    return (queued: false, receipt: receipt);
  }

  Future<({bool queued, WatchWalletCommandReceipt receipt})>
  _importWalletPassChunkedUpload({
    required PickedWalletPassFile pickedFile,
    required File file,
    required ({String pair, String epoch}) session,
    required int uploadGen,
    required int actualLength,
    required void Function(String uploadId) onUploadStarted,
  }) async {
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
      return (
        queued: false,
        receipt: const WatchWalletCommandReceipt(
          status: 'CANCELLED',
          accepted: false,
        ),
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
      return (queued: false, receipt: start);
    }

    final uploadId = start.uploadId!;
    onUploadStarted(uploadId);
    _setWalletLocalUploadState(
      WatchWalletLocalUploadState(
        stage: WatchWalletLocalUploadStage.uploading,
        fileName: pickedFile.name,
        bytesSent: 0,
        totalBytes: actualLength,
        uploadId: uploadId,
      ),
    );

    final streamResult =
        await _streamFileInFixedChunks<WatchWalletCommandReceipt>(
          file,
          chunkSize: kWatchWalletChunkBytes,
          isActive: () =>
              _isWalletUploadActive(uploadGen, session.pair, session.epoch),
          onChunk: (offset, slice) async {
            final resp = await _bridge.appendWatchWalletPassUpload(
              pairId: session.pair,
              epoch: session.epoch,
              uploadId: uploadId,
              byteOffset: offset,
              chunk: slice,
            );
            if (!_isWalletUploadActive(
              uploadGen,
              session.pair,
              session.epoch,
            )) {
              return const WatchWalletCommandReceipt(
                status: 'CANCELLED',
                accepted: false,
              );
            }
            final expectedEnd = offset + slice.length;
            if (resp.status != 'UPLOADING' || resp.byteOffset != expectedEnd) {
              _setWalletLocalUploadState(
                WatchWalletLocalUploadState(
                  stage: WatchWalletLocalUploadStage.failed,
                  fileName: pickedFile.name,
                  bytesSent: offset,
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
            _setWalletLocalUploadState(
              WatchWalletLocalUploadState(
                stage: WatchWalletLocalUploadStage.uploading,
                fileName: pickedFile.name,
                bytesSent: expectedEnd,
                totalBytes: actualLength,
                uploadId: uploadId,
              ),
            );
            return null;
          },
        );

    if (streamResult.cancelled) {
      return (
        queued: false,
        receipt: const WatchWalletCommandReceipt(
          status: 'CANCELLED',
          accepted: false,
        ),
      );
    }
    if (streamResult.failure != null) {
      return (queued: false, receipt: streamResult.failure!);
    }
    if (streamResult.bytesSent != actualLength) {
      _setWalletLocalUploadState(
        WatchWalletLocalUploadState(
          stage: WatchWalletLocalUploadStage.failed,
          fileName: pickedFile.name,
          bytesSent: streamResult.bytesSent,
          totalBytes: actualLength,
          errorCode: 'OFFSET_MISMATCH',
        ),
      );
      return (
        queued: false,
        receipt: const WatchWalletCommandReceipt(
          status: 'REJECTED',
          accepted: false,
          errorCode: 'OFFSET_MISMATCH',
        ),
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
      return (
        queued: false,
        receipt: const WatchWalletCommandReceipt(
          status: 'CANCELLED',
          accepted: false,
        ),
      );
    }
    if (finish.status == 'QUEUED') {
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
      return (queued: true, receipt: finish);
    }
    _setWalletLocalUploadState(
      WatchWalletLocalUploadState(
        stage: WatchWalletLocalUploadStage.failed,
        fileName: pickedFile.name,
        bytesSent: actualLength,
        totalBytes: actualLength,
        errorCode: finish.errorCode ?? finish.status,
      ),
    );
    return (queued: false, receipt: finish);
  }

  /// Imports a picked `.pkpass` file to the connected Apple Watch via Desktop
  /// fast-path (`<= 4 MiB`) or streaming 64 KiB chunks (`<= 8 MiB`).
  /// Always deletes Android picked temp files and zeroes chunk buffers in `finally`.
  Future<WatchWalletCommandReceipt> importWalletPass(
    PickedWalletPassFile pickedFile,
  ) async {
    Future<void> deleteTemp() => WatchFaceFiles.deleteTemporaryFile(
      pickedFile.path,
      isTemporaryFile: pickedFile.isTemporaryFile,
    );

    if (_disposed ||
        !_features.watchWallet ||
        !_observations.device.isConnected) {
      await deleteTemp();
      return const WatchWalletCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
        errorCode: 'WATCH_NOT_CONNECTED',
      );
    }
    if (_watchWalletLocalUpload.isBusy ||
        (_watchWalletCache.snapshot?.live == true &&
            _watchWalletCache.snapshot!.syncPhase.isActive)) {
      await deleteTemp();
      return const WatchWalletCommandReceipt(
        status: 'REJECTED',
        accepted: false,
        errorCode: 'BUSY',
      );
    }
    final session = _activeWalletSession();
    if (session == null) {
      await deleteTemp();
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
      final result = useDesktopFastPath
          ? await _importWalletPassDesktopFastPath(
              pickedFile: pickedFile,
              session: session,
              uploadGen: uploadGen,
              actualLength: actualLength,
            )
          : await _importWalletPassChunkedUpload(
              pickedFile: pickedFile,
              file: file,
              session: session,
              uploadGen: uploadGen,
              actualLength: actualLength,
              onUploadStarted: (startedId) {
                uploadId = startedId;
                _activeWalletUploadId = startedId;
              },
            );
      queued = result.queued;
      return result.receipt;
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
          await _bridge.cancelWatchWalletPassUpload(uploadId!);
        } catch (_) {
          // Best-effort cleanup of abandoned staging upload.
        }
      }
      await deleteTemp();
    }
  }
}
