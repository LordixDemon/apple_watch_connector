part of 'watch_provider.dart';

typedef _InstallPackageReceipt = ({
  String status,
  String? requestId,
  String? errorCode,
  String? detail,
});

mixin _WatchProviderInstallMixin on _WatchProviderBase, _WatchProviderAppsMixin {
  void _clearWatchAppInstallBaseline() {
    _watchAppInstallBaselineRevision = null;
    _watchAppInstallBaselineInstallId = null;
    _watchAppInstallBaselineEpoch = null;
  }

  bool _isSupersededByPendingInstall(WatchAppInstallState state) {
    if (_watchAppInstallBaselineRevision == null &&
        _watchAppInstallBaselineInstallId == null) {
      return false;
    }
    if (!state.phase.isTerminal) return false;
    if (_watchAppInstallBaselineEpoch != null &&
        state.epoch != _watchAppInstallBaselineEpoch) {
      return false;
    }
    if (_watchAppInstallBaselineRevision != null &&
        state.revision > _watchAppInstallBaselineRevision!) {
      return false;
    }
    if (_watchAppInstallBaselineInstallId != null &&
        state.installId != _watchAppInstallBaselineInstallId) {
      return false;
    }
    return true;
  }

  void _abortActiveLocalUpload({required bool resetSessionRefs}) {
    if (_watchAppLocalUpload.isBusy ||
        _watchAppLocalUpload.stage == WatchAppLocalUploadStage.queued) {
      _localUploadGeneration++;
      _localUploadCancelled = true;
      final staleUploadId = _activeLocalUploadId;
      _activeLocalUploadId = null;
      if (resetSessionRefs) {
        _localUploadPair = null;
        _localUploadEpoch = null;
      }
      if (staleUploadId != null) {
        unawaited(_bridge.cancelWatchAppUpload(staleUploadId));
      }
      _watchAppLocalUpload = const WatchAppLocalUploadState();
    }
  }

  void _clearWatchAppInstallCache() {
    _localUploadGeneration++;
    _localUploadCancelled = true;
    final staleUploadId = _activeLocalUploadId;
    _activeLocalUploadId = null;
    _localUploadPair = null;
    _localUploadEpoch = null;
    _clearWatchAppInstallBaseline();
    if (staleUploadId != null) {
      unawaited(_bridge.cancelWatchAppUpload(staleUploadId));
    }
    _watchAppLocalUpload = const WatchAppLocalUploadState();
    _watchAppInstallCache.clear();
  }

  void _syncWatchAppInstallState() => _syncDomainCache<WatchAppInstallState>(
    cache: _watchAppInstallCache,
    featureEnabled: _features.appInstaller,
    isObserved: () => _observations.watchAppInstall.observed,
    metaRevision: () => _observations.watchAppInstall.revision,
    metaEpoch: () => _observations.watchAppInstall.epoch,
    asOfflineReadOnly: (s) => s.asOfflineReadOnly(),
    isLive: (s) => s.live,
    startFetch: _startWatchAppInstallFetch,
    onClear: _clearWatchAppInstallCache,
    hasExtraStateToClear: () =>
        _watchAppLocalUpload.stage != WatchAppLocalUploadStage.idle ||
        _localUploadPair != null ||
        _watchAppInstallBaselineRevision != null ||
        _watchAppInstallBaselineInstallId != null,
    hasExtraPairMismatch: (currentPair) =>
        _localUploadPair != null && currentPair != _localUploadPair,
    onDisconnected: () {
      _clearWatchAppInstallBaseline();
      _abortActiveLocalUpload(resetSessionRefs: true);
    },
    onConnectedPreCheck: () {
      final activeEpoch = _activeAppInstallerSession()?.epoch;
      if (activeEpoch != null &&
          ((_localUploadEpoch != null && activeEpoch != _localUploadEpoch) ||
              (_watchAppInstallBaselineEpoch != null &&
                  activeEpoch != _watchAppInstallBaselineEpoch))) {
        _clearWatchAppInstallBaseline();
        _abortActiveLocalUpload(resetSessionRefs: false);
        _localUploadPair = null;
        _localUploadEpoch = null;
      }
    },
    extraAutoFetchTrigger: () =>
        _watchAppLocalUpload.stage == WatchAppLocalUploadStage.queued ||
        (_observations.watchAppInstall.observed &&
            _observations.watchAppInstall.phase?.isActive == true),
  );

  WatchAppInstallMetadata get watchAppInstallMetadata =>
      _observations.watchAppInstall;
  WatchAppInstallState? get watchAppInstallState =>
      _watchAppInstallCache.snapshot;
  WatchAppLocalUploadState get watchAppLocalUpload => _watchAppLocalUpload;
  bool get watchAppInstallLoading => _watchAppInstallCache.loading;

  Future<WatchAppInstallState?> getWatchAppInstallState({bool force = false}) =>
      _getDomainSnapshot<WatchAppInstallState>(
        cache: _watchAppInstallCache,
        force: force,
        isObserved: () => _observations.watchAppInstall.observed,
        metaRevision: () => _observations.watchAppInstall.revision,
        metaEpoch: () => _observations.watchAppInstall.epoch,
        startFetch: _startWatchAppInstallFetch,
      );

  Future<WatchAppInstallState?> _startWatchAppInstallFetch() =>
      _startDomainFetch<WatchAppInstallState>(
        cache: _watchAppInstallCache,
        fetch: (generation) => _fetchDomainSnapshot<WatchAppInstallState>(
          cache: _watchAppInstallCache,
          generation: generation,
          guardPairChange: true,
          isObserved: () => _observations.watchAppInstall.observed,
          metaRevision: () => _observations.watchAppInstall.revision,
          metaEpoch: () => _observations.watchAppInstall.epoch,
          fetchFromBridge: _bridge.getWatchAppInstallState,
          getPair: (s) => s.pair,
          getEpoch: (s) => s.epoch,
          getRevision: (s) => s.revision,
          isLive: (s) => s.live,
          asOfflineReadOnly: (s) => s.asOfflineReadOnly(),
          startFetch: _startWatchAppInstallFetch,
          handleSuperseded: _isSupersededByPendingInstall,
          onAccepted: (previous, effective) {
            _clearWatchAppInstallBaseline();
            if (effective.live &&
                _watchAppLocalUpload.stage == WatchAppLocalUploadStage.queued) {
              _watchAppLocalUpload = const WatchAppLocalUploadState();
              _localUploadPair = null;
              _localUploadEpoch = null;
            }
            if (effective.live &&
                effective.phase == WatchAppInstallPhase.completed &&
                previous?.phase != WatchAppInstallPhase.completed &&
                _features.appManagement) {
              unawaited(getWatchApps(force: true));
            }
          },
        ),
      );

  ({String pair, String epoch})? _activeAppInstallerSession() {
    if (!_observations.device.isConnected) return null;
    final pair =
        _observations.watchAppInstall.pair ??
        _observations.watchProfiles.pair ??
        _bridge.sessionPairId ??
        (_observations.device.id.isNotEmpty ? _observations.device.id : null);
    final epoch =
        _observations.watchAppInstall.epoch ??
        _observations.watchProfiles.epoch ??
        _bridge.sessionEpoch;
    if (pair == null || pair.isEmpty || epoch == null || epoch.isEmpty) {
      return null;
    }
    return (pair: pair, epoch: epoch);
  }

  bool _isUploadActive(int uploadGen, String pairId, String epoch) {
    if (_disposed ||
        _localUploadCancelled ||
        uploadGen != _localUploadGeneration) {
      return false;
    }
    final active = _activeAppInstallerSession();
    return active != null && active.pair == pairId && active.epoch == epoch;
  }

  void _setLocalUploadState(WatchAppLocalUploadState next) {
    if (_disposed || _watchAppLocalUpload == next) return;
    _watchAppLocalUpload = next;
    notifyListeners();
  }

  void _cancelWatchInstallIfLocallyAborted(({String pair, String epoch}) session) {
    if (!_disposed && _localUploadCancelled) {
      final current = _activeAppInstallerSession();
      if (current != null &&
          current.pair == session.pair &&
          current.epoch == session.epoch) {
        unawaited(
          _bridge.cancelWatchAppInstall(
            pairId: session.pair,
            epoch: session.epoch,
          ),
        );
      }
    }
  }

  Future<({bool queued, _InstallPackageReceipt receipt})>
  _installWatchAppDesktopFastPath({
    required PickedWatchAppPackage package,
    required ({String pair, String epoch}) session,
    required int uploadGen,
    required int actualLength,
  }) async {
    final receipt = await _bridge.installWatchAppFromPath(
      pairId: session.pair,
      epoch: session.epoch,
      filePath: package.path,
    );
    if (!_isUploadActive(uploadGen, session.pair, session.epoch)) {
      var queued = false;
      if (receipt.status == 'QUEUED') {
        queued = true;
        _cancelWatchInstallIfLocallyAborted(session);
      }
      return (
        queued: queued,
        receipt: (
          status: 'CANCELLED',
          requestId: null,
          errorCode: null,
          detail: null,
        ),
      );
    }
    var queued = false;
    if (receipt.status == 'QUEUED' || receipt.status == 'UNKNOWN') {
      queued = true;
      _setLocalUploadState(
        WatchAppLocalUploadState(
          stage: WatchAppLocalUploadStage.queued,
          fileName: package.name,
          bytesSent: actualLength,
          totalBytes: actualLength,
          uploadId: receipt.uploadId,
          requestId: receipt.requestId,
        ),
      );
      unawaited(getWatchAppInstallState(force: true));
    } else {
      _setLocalUploadState(
        WatchAppLocalUploadState(
          stage: WatchAppLocalUploadStage.failed,
          fileName: package.name,
          totalBytes: actualLength,
          errorCode: receipt.errorCode ?? receipt.status,
          detail: receipt.detail,
        ),
      );
    }
    return (
      queued: queued,
      receipt: (
        status: receipt.status,
        requestId: receipt.requestId,
        errorCode: receipt.errorCode,
        detail: receipt.detail,
      ),
    );
  }

  Future<({String? uploadId, String? digest, _InstallPackageReceipt? failure})>
  _installWatchAppChunkedUpload({
    required PickedWatchAppPackage package,
    required File file,
    required ({String pair, String epoch}) session,
    required int uploadGen,
    required int actualLength,
    required Uint8List chunkBuf,
    required void Function(String uploadId) onUploadStarted,
  }) async {
    var digest = package.sha256;
    if (digest == null) {
      final sink = _SingleDigestSink();
      final conv = sha256.startChunkedConversion(sink);
      var hashedBytes = 0;
      await for (final piece in file.openRead()) {
        if (!_isUploadActive(uploadGen, session.pair, session.epoch)) {
          conv.close();
          return (
            uploadId: null,
            digest: null,
            failure: (
              status: 'CANCELLED',
              requestId: null,
              errorCode: null,
              detail: null,
            ),
          );
        }
        hashedBytes += piece.length;
        if (hashedBytes > 128 * 1024 * 1024) {
          conv.close();
          _setLocalUploadState(
            WatchAppLocalUploadState(
              stage: WatchAppLocalUploadStage.failed,
              fileName: package.name,
              totalBytes: actualLength,
              errorCode: 'INVALID_SIZE',
            ),
          );
          return (
            uploadId: null,
            digest: null,
            failure: (
              status: 'REJECTED',
              requestId: null,
              errorCode: 'INVALID_SIZE',
              detail: null,
            ),
          );
        }
        conv.add(piece);
      }
      conv.close();
      if (hashedBytes != actualLength || sink.digest == null) {
        _setLocalUploadState(
          WatchAppLocalUploadState(
            stage: WatchAppLocalUploadStage.failed,
            fileName: package.name,
            totalBytes: actualLength,
            errorCode: 'READ_FAILED',
          ),
        );
        return (
          uploadId: null,
          digest: null,
          failure: (
            status: 'REJECTED',
            requestId: null,
            errorCode: 'READ_FAILED',
            detail: null,
          ),
        );
      }
      digest = sink.digest.toString();
    }

    final start = await _bridge.beginWatchAppUpload(
      pairId: session.pair,
      epoch: session.epoch,
      totalBytes: actualLength,
      sha256: digest,
    );
    if (!_isUploadActive(uploadGen, session.pair, session.epoch)) {
      if (start.uploadId != null) {
        await _bridge.cancelWatchAppUpload(start.uploadId!);
      }
      return (
        uploadId: null,
        digest: null,
        failure: (
          status: 'CANCELLED',
          requestId: null,
          errorCode: null,
          detail: null,
        ),
      );
    }
    if (start.status != 'UPLOADING' || start.uploadId == null) {
      _setLocalUploadState(
        WatchAppLocalUploadState(
          stage: WatchAppLocalUploadStage.failed,
          fileName: package.name,
          totalBytes: actualLength,
          errorCode: start.errorCode ?? start.status,
          detail: start.detail,
        ),
      );
      return (
        uploadId: null,
        digest: null,
        failure: (
          status: start.status,
          requestId: null,
          errorCode: start.errorCode,
          detail: start.detail,
        ),
      );
    }

    final uploadId = start.uploadId!;
    onUploadStarted(uploadId);
    _setLocalUploadState(
      WatchAppLocalUploadState(
        stage: WatchAppLocalUploadStage.uploading,
        fileName: package.name,
        bytesSent: 0,
        totalBytes: actualLength,
        uploadId: uploadId,
      ),
    );

    var byteOffset = 0;
    var filled = 0;
    var lastReportedOffset = 0;

    Future<({String status, String? errorCode, String? detail})?> sendSlice(
      Uint8List slice,
    ) async {
      final resp = await _bridge.appendWatchAppUpload(
        pairId: session.pair,
        epoch: session.epoch,
        uploadId: uploadId,
        byteOffset: byteOffset,
        chunk: slice,
      );
      if (!_isUploadActive(uploadGen, session.pair, session.epoch)) {
        return (status: 'CANCELLED', errorCode: null, detail: null);
      }
      final expectedEnd = byteOffset + slice.length;
      if (resp.status != 'UPLOADING' || resp.byteOffset != expectedEnd) {
        return (
          status: resp.status == 'UPLOADING' ? 'REJECTED' : resp.status,
          errorCode: resp.errorCode ?? 'UPLOAD_FAILED',
          detail: resp.detail,
        );
      }
      byteOffset = expectedEnd;
      if (byteOffset == actualLength ||
          byteOffset - lastReportedOffset >= 256 * 1024) {
        lastReportedOffset = byteOffset;
        _setLocalUploadState(
          WatchAppLocalUploadState(
            stage: WatchAppLocalUploadStage.uploading,
            fileName: package.name,
            bytesSent: byteOffset,
            totalBytes: actualLength,
            uploadId: uploadId,
          ),
        );
      }
      return null;
    }

    await for (final rawChunk in file.openRead()) {
      if (!_isUploadActive(uploadGen, session.pair, session.epoch)) {
        return (
          uploadId: uploadId,
          digest: digest,
          failure: (
            status: 'CANCELLED',
            requestId: null,
            errorCode: null,
            detail: null,
          ),
        );
      }
      var pos = 0;
      while (pos < rawChunk.length) {
        final take = (rawChunk.length - pos).clamp(
          0,
          WatchProvider._uploadChunkBytes - filled,
        );
        chunkBuf.setRange(filled, filled + take, rawChunk, pos);
        filled += take;
        pos += take;
        if (filled == WatchProvider._uploadChunkBytes) {
          final slice = Uint8List.fromList(chunkBuf);
          filled = 0;
          final failure = await sendSlice(slice);
          if (failure != null) {
            if (failure.status != 'CANCELLED') {
              _setLocalUploadState(
                WatchAppLocalUploadState(
                  stage: WatchAppLocalUploadStage.failed,
                  fileName: package.name,
                  bytesSent: byteOffset,
                  totalBytes: actualLength,
                  errorCode: failure.errorCode,
                  detail: failure.detail,
                ),
              );
            }
            return (
              uploadId: uploadId,
              digest: digest,
              failure: (
                status: failure.status,
                requestId: null,
                errorCode: failure.errorCode,
                detail: failure.detail,
              ),
            );
          }
        }
      }
    }
    if (filled > 0) {
      final slice = Uint8List.fromList(
        Uint8List.sublistView(chunkBuf, 0, filled),
      );
      filled = 0;
      final failure = await sendSlice(slice);
      if (failure != null) {
        if (failure.status != 'CANCELLED') {
          _setLocalUploadState(
            WatchAppLocalUploadState(
              stage: WatchAppLocalUploadStage.failed,
              fileName: package.name,
              bytesSent: byteOffset,
              totalBytes: actualLength,
              errorCode: failure.errorCode,
              detail: failure.detail,
            ),
          );
        }
        return (
          uploadId: uploadId,
          digest: digest,
          failure: (
            status: failure.status,
            requestId: null,
            errorCode: failure.errorCode,
            detail: failure.detail,
          ),
        );
      }
    }

    if (byteOffset != actualLength) {
      _setLocalUploadState(
        WatchAppLocalUploadState(
          stage: WatchAppLocalUploadStage.failed,
          fileName: package.name,
          bytesSent: byteOffset,
          totalBytes: actualLength,
          errorCode: 'INCOMPLETE_UPLOAD',
        ),
      );
      return (
        uploadId: uploadId,
        digest: digest,
        failure: (
          status: 'REJECTED',
          requestId: null,
          errorCode: 'INCOMPLETE_UPLOAD',
          detail: null,
        ),
      );
    }

    return (uploadId: uploadId, digest: digest, failure: null);
  }

  Future<({bool queued, _InstallPackageReceipt receipt})>
  _finalizeWatchAppInstall({
    required PickedWatchAppPackage package,
    required ({String pair, String epoch}) session,
    required int uploadGen,
    required int actualLength,
    required String uploadId,
    required String digest,
  }) async {
    _setLocalUploadState(
      WatchAppLocalUploadState(
        stage: WatchAppLocalUploadStage.finalizing,
        fileName: package.name,
        bytesSent: actualLength,
        totalBytes: actualLength,
        uploadId: uploadId,
      ),
    );
    final finish = await _bridge.finishWatchAppUpload(
      pairId: session.pair,
      epoch: session.epoch,
      uploadId: uploadId,
      sha256: digest,
    );
    if (!_isUploadActive(uploadGen, session.pair, session.epoch)) {
      var queued = false;
      if (finish.status == 'QUEUED') {
        queued = true;
        _cancelWatchInstallIfLocallyAborted(session);
      }
      return (
        queued: queued,
        receipt: (
          status: 'CANCELLED',
          requestId: null,
          errorCode: null,
          detail: null,
        ),
      );
    }
    var queued = false;
    if (finish.status == 'QUEUED' || finish.status == 'UNKNOWN') {
      queued = true;
      _setLocalUploadState(
        WatchAppLocalUploadState(
          stage: WatchAppLocalUploadStage.queued,
          fileName: package.name,
          bytesSent: actualLength,
          totalBytes: actualLength,
          uploadId: finish.uploadId ?? uploadId,
          requestId: finish.requestId,
          bundleId: finish.bundleId,
          displayName: finish.displayName,
          shortVersion: finish.shortVersion,
          profileUdidStatus: finish.profileUdidStatus,
        ),
      );
      unawaited(getWatchAppInstallState(force: true));
    } else {
      _setLocalUploadState(
        WatchAppLocalUploadState(
          stage: WatchAppLocalUploadStage.failed,
          fileName: package.name,
          bytesSent: actualLength,
          totalBytes: actualLength,
          errorCode: finish.errorCode ?? finish.status,
          detail: finish.detail,
        ),
      );
    }
    return (
      queued: queued,
      receipt: (
        status: finish.status,
        requestId: finish.requestId,
        errorCode: finish.errorCode,
        detail: finish.detail,
      ),
    );
  }

  Future<_InstallPackageReceipt> installWatchAppPackage(
    PickedWatchAppPackage package,
  ) async {
    Future<void> deleteTempIfOwned() async {
      if (!package.isTemporaryFile) return;
      try {
        final f = File(package.path);
        if (await f.exists()) {
          await f.delete();
        }
      } catch (_) {
        // Best-effort cleanup of Android picker temp file.
      }
    }

    if (_disposed ||
        !_features.appInstaller ||
        !_observations.device.isConnected) {
      await deleteTempIfOwned();
      return (
        status: 'UNAVAILABLE',
        requestId: null,
        errorCode: null,
        detail: null,
      );
    }
    if (_watchAppLocalUpload.isBusy ||
        _watchAppLocalUpload.stage == WatchAppLocalUploadStage.queued ||
        (_watchAppInstallCache.snapshot?.live == true &&
            _watchAppInstallCache.snapshot!.phase.isActive)) {
      await deleteTempIfOwned();
      return (
        status: 'BUSY',
        requestId: null,
        errorCode: 'INSTALL_IN_PROGRESS',
        detail: null,
      );
    }
    final session = _activeAppInstallerSession();
    if (session == null) {
      await deleteTempIfOwned();
      return (
        status: 'UNAVAILABLE',
        requestId: null,
        errorCode: null,
        detail: null,
      );
    }

    final uploadGen = ++_localUploadGeneration;
    _localUploadCancelled = false;
    _localUploadPair = session.pair;
    _localUploadEpoch = session.epoch;
    _watchAppInstallCache.requested = true;
    final priorState = _watchAppInstallCache.snapshot;
    final priorMeta = _observations.watchAppInstall;
    if (priorState != null && priorState.phase.isTerminal) {
      _watchAppInstallBaselineRevision = priorState.revision;
      _watchAppInstallBaselineInstallId = priorState.installId;
      _watchAppInstallBaselineEpoch = priorState.epoch;
      _watchAppInstallCache.snapshot = null;
    } else if (priorMeta.observed && priorMeta.phase?.isTerminal == true) {
      _watchAppInstallBaselineRevision = priorMeta.revision;
      _watchAppInstallBaselineInstallId = priorMeta.installId;
      _watchAppInstallBaselineEpoch = priorMeta.epoch ?? session.epoch;
    } else {
      _clearWatchAppInstallBaseline();
    }
    String? uploadId;
    var queued = false;
    final chunkBuf = Uint8List(WatchProvider._uploadChunkBytes);

    try {
      final file = File(package.path);
      final actualLength = await file.length();
      if (!_isUploadActive(uploadGen, session.pair, session.epoch)) {
        return (
          status: 'CANCELLED',
          requestId: null,
          errorCode: null,
          detail: null,
        );
      }
      if (actualLength < 1 || actualLength > 128 * 1024 * 1024) {
        _setLocalUploadState(
          WatchAppLocalUploadState(
            stage: WatchAppLocalUploadStage.failed,
            fileName: package.name,
            totalBytes: actualLength,
            errorCode: 'INVALID_SIZE',
          ),
        );
        return (
          status: 'REJECTED',
          requestId: null,
          errorCode: 'INVALID_SIZE',
          detail: null,
        );
      }

      // Paint "Preparing package..." before any file/FFI I/O.
      _setLocalUploadState(
        WatchAppLocalUploadState(
          stage: WatchAppLocalUploadStage.preparing,
          fileName: package.name,
          bytesSent: 0,
          totalBytes: actualLength,
        ),
      );
      await Future<void>.delayed(Duration.zero);
      if (!_isUploadActive(uploadGen, session.pair, session.epoch)) {
        return (
          status: 'CANCELLED',
          requestId: null,
          errorCode: null,
          detail: null,
        );
      }

      // Desktop fast-path ONLY for packages <= 4 MiB so UI isolate never stalls.
      final useDesktopFastPath =
          _bridge.platform != CompanionPlatform.android &&
          !package.isTemporaryFile &&
          actualLength <= WatchProvider.desktopFastPathMaxBytes;
      if (useDesktopFastPath) {
        final fastResult = await _installWatchAppDesktopFastPath(
          package: package,
          session: session,
          uploadGen: uploadGen,
          actualLength: actualLength,
        );
        queued = fastResult.queued;
        return fastResult.receipt;
      }

      // Streaming 64 KiB chunked upload path (always on Android; Desktop > 4 MiB).
      final uploadResult = await _installWatchAppChunkedUpload(
        package: package,
        file: file,
        session: session,
        uploadGen: uploadGen,
        actualLength: actualLength,
        chunkBuf: chunkBuf,
        onUploadStarted: (startedId) {
          uploadId = startedId;
          _activeLocalUploadId = startedId;
        },
      );
      if (uploadResult.failure != null) {
        return uploadResult.failure!;
      }

      final finalized = await _finalizeWatchAppInstall(
        package: package,
        session: session,
        uploadGen: uploadGen,
        actualLength: actualLength,
        uploadId: uploadResult.uploadId!,
        digest: uploadResult.digest!,
      );
      queued = finalized.queued;
      return finalized.receipt;
    } on FileSystemException catch (e) {
      if (!_isUploadActive(uploadGen, session.pair, session.epoch)) {
        return (
          status: 'CANCELLED',
          requestId: null,
          errorCode: null,
          detail: null,
        );
      }
      _setLocalUploadState(
        WatchAppLocalUploadState(
          stage: WatchAppLocalUploadStage.failed,
          fileName: package.name,
          totalBytes: package.totalBytes,
          errorCode: 'FILE_READ_ERROR',
          detail: e.message,
        ),
      );
      return (
        status: 'REJECTED',
        requestId: null,
        errorCode: 'FILE_READ_ERROR',
        detail: e.message,
      );
    } finally {
      chunkBuf.fillRange(0, chunkBuf.length, 0);
      if (_activeLocalUploadId == uploadId) {
        _activeLocalUploadId = null;
      }
      if (uploadId != null && !queued) {
        await _bridge.cancelWatchAppUpload(uploadId!);
      }
      await deleteTempIfOwned();
    }
  }

  Future<({String status, String? requestId})> cancelWatchAppInstall() async {
    if (_disposed) return (status: 'UNAVAILABLE', requestId: null);
    if (_watchAppLocalUpload.isBusy) {
      _localUploadGeneration++;
      _localUploadCancelled = true;
      final activeId = _activeLocalUploadId;
      _activeLocalUploadId = null;
      if (activeId != null) {
        await _bridge.cancelWatchAppUpload(activeId);
      }
      _setLocalUploadState(
        WatchAppLocalUploadState(
          stage: WatchAppLocalUploadStage.cancelled,
          fileName: _watchAppLocalUpload.fileName,
          bytesSent: _watchAppLocalUpload.bytesSent,
          totalBytes: _watchAppLocalUpload.totalBytes,
        ),
      );
      return (status: 'CANCELLED', requestId: null);
    }
    if (!_observations.device.isConnected) {
      return (status: 'UNAVAILABLE', requestId: null);
    }
    final session = _activeAppInstallerSession();
    if (session == null) {
      return (status: 'UNAVAILABLE', requestId: null);
    }
    final res = await _bridge.cancelWatchAppInstall(
      pairId: session.pair,
      epoch: session.epoch,
    );
    if (!_disposed &&
        _watchAppLocalUpload.stage == WatchAppLocalUploadStage.queued &&
        (res.status == 'QUEUED' || res.status == 'CANCELLED')) {
      _setLocalUploadState(
        WatchAppLocalUploadState(
          stage: WatchAppLocalUploadStage.cancelled,
          fileName: _watchAppLocalUpload.fileName,
          bytesSent: _watchAppLocalUpload.bytesSent,
          totalBytes: _watchAppLocalUpload.totalBytes,
        ),
      );
    }
    return res;
  }

  void _clearWatchProfilesCache() => _watchProfilesCache.clear();

  void _syncWatchProfilesState() => _syncDomainCache<WatchProfilesSnapshot>(
    cache: _watchProfilesCache,
    featureEnabled: _features.appInstaller,
    isObserved: () => _observations.watchProfiles.observed,
    metaRevision: () => _observations.watchProfiles.revision,
    metaEpoch: () => _observations.watchProfiles.epoch,
    asOfflineReadOnly: (s) => s.asOfflineReadOnly(),
    isLive: (s) => s.live,
    startFetch: _startWatchProfilesFetch,
  );

  WatchProfilesMetadata get watchProfilesMetadata =>
      _observations.watchProfiles;
  WatchProfilesSnapshot? get watchProfilesSnapshot =>
      _watchProfilesCache.snapshot;
  bool get watchProfilesLoading => _watchProfilesCache.loading;

  Future<WatchProfilesSnapshot?> getWatchProfiles({bool force = false}) =>
      _getDomainSnapshot<WatchProfilesSnapshot>(
        cache: _watchProfilesCache,
        force: force,
        isObserved: () => _observations.watchProfiles.observed,
        metaRevision: () => _observations.watchProfiles.revision,
        metaEpoch: () => _observations.watchProfiles.epoch,
        startFetch: _startWatchProfilesFetch,
      );

  Future<WatchProfilesSnapshot?> _startWatchProfilesFetch() =>
      _startDomainFetch<WatchProfilesSnapshot>(
        cache: _watchProfilesCache,
        fetch: (generation) => _fetchDomainSnapshot<WatchProfilesSnapshot>(
          cache: _watchProfilesCache,
          generation: generation,
          guardPairChange: true,
          isObserved: () => _observations.watchProfiles.observed,
          metaRevision: () => _observations.watchProfiles.revision,
          metaEpoch: () => _observations.watchProfiles.epoch,
          fetchFromBridge: _bridge.getWatchProfiles,
          getPair: (s) => s.pair,
          getEpoch: (s) => s.epoch,
          getRevision: (s) => s.revision,
          isLive: (s) => s.live,
          asOfflineReadOnly: (s) => s.asOfflineReadOnly(),
          startFetch: _startWatchProfilesFetch,
        ),
      );

  Future<({String status, String? requestId})> refreshWatchProfiles() {
    if (_disposed ||
        !_features.appInstaller ||
        !_observations.device.isConnected) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    final session = _activeAppInstallerSession();
    if (session == null) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _bridge.refreshWatchProfiles(
      pairId: session.pair,
      epoch: session.epoch,
    );
  }

  Future<({String status, String? requestId})> installWatchProfile(
    Uint8List profileBytes,
    String sha256,
  ) {
    if (_disposed ||
        !_features.appInstaller ||
        !_observations.device.isConnected) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    final session = _activeAppInstallerSession();
    if (session == null) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _bridge.installWatchProfile(
      profileBytes: profileBytes,
      sha256: sha256,
      pairId: session.pair,
      epoch: session.epoch,
    );
  }

  Future<({String status, String? requestId})> removeWatchProfile(
    String profileUuid,
  ) {
    if (_disposed ||
        !_features.appInstaller ||
        !_observations.device.isConnected) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    if (!WatchProfilesSnapshot.isValidProfileUuid(profileUuid)) {
      return Future.value((status: 'REJECTED', requestId: null));
    }
    final session = _activeAppInstallerSession();
    if (session == null) {
      return Future.value((status: 'UNAVAILABLE', requestId: null));
    }
    return _bridge.removeWatchProfile(
      profileUuid,
      pairId: session.pair,
      epoch: session.epoch,
    );
  }
}

final class _SingleDigestSink implements Sink<Digest> {
  Digest? digest;

  @override
  void add(Digest data) {
    digest = data;
  }

  @override
  void close() {}
}
