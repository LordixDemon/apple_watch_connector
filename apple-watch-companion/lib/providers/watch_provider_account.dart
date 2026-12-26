part of 'watch_provider.dart';

/// Independent cache for the Companion Apple Account vault status so it works
/// even when no Apple Watch is paired or connected.
final class _AppleAccountCompanionCache {
  AppleAccountCompanionStatus? snapshot;
  bool loading = false;
  bool requested = false;
  int generation = 0;
  int loadedRevision = -1;
  int loadedUpdatedAt = -1;
  int? loadedSeq;
  AppleAccountAuthPhase? loadedPhase;
  bool loadedSignedIn = false;
  int? failedRevision;
  int? failedUpdatedAt;
  int? failedSeq;
  Future<AppleAccountCompanionStatus?>? inFlightFetch;

  bool get hasFailure =>
      failedRevision != null || failedUpdatedAt != null || failedSeq != null;

  bool get hasAnyState =>
      snapshot != null || loading || requested || hasFailure;

  bool matchesFailed(WatchAppleAccountMetadata meta) =>
      hasFailure &&
      failedRevision == meta.appleAccountRevision &&
      failedUpdatedAt == meta.appleAccountUpdatedAt &&
      failedSeq == meta.appleAccountSeq;

  void recordFailure(WatchAppleAccountMetadata meta) {
    failedRevision = meta.appleAccountRevision;
    failedUpdatedAt = meta.appleAccountUpdatedAt;
    failedSeq = meta.appleAccountSeq;
  }

  void clearFailure() {
    failedRevision = null;
    failedUpdatedAt = null;
    failedSeq = null;
  }

  bool needsRefresh(WatchAppleAccountMetadata meta) {
    if (snapshot == null) return true;
    if (meta.appleAccountRevision != null &&
        meta.appleAccountRevision != loadedRevision) {
      return true;
    }
    if (meta.appleAccountUpdatedAt != null &&
        meta.appleAccountUpdatedAt != loadedUpdatedAt) {
      return true;
    }
    if (meta.appleAccountSeq != null && meta.appleAccountSeq != loadedSeq) {
      return true;
    }
    if (meta.appleAccountPhase != null &&
        meta.appleAccountPhase != loadedPhase) {
      return true;
    }
    if (meta.appleAccountSignedIn != loadedSignedIn) {
      return true;
    }
    return false;
  }

  void clear() {
    generation++;
    snapshot = null;
    loading = false;
    requested = false;
    loadedRevision = -1;
    loadedUpdatedAt = -1;
    loadedSeq = null;
    loadedPhase = null;
    loadedSignedIn = false;
    clearFailure();
    inFlightFetch = null;
  }
}

mixin _WatchProviderAccountMixin on _WatchProviderBase {
  void _clearAppleAccountWatchCaches() {
    _watchAccountsCache.clear();
    _watchAccountSyncCache.clear();
  }

  void _clearAllAppleAccountCaches() {
    _appleAccountCache.clear();
    _clearAppleAccountWatchCaches();
  }

  void _syncAppleAccountState() {
    // 1. Companion Apple Account vault status: INDEPENDENT of Watch pairing/connection!
    if (!_features.appleAccount) {
      if (_appleAccountCache.hasAnyState) {
        _appleAccountCache.clear();
      }
    } else {
      final meta = _observations.watchAppleAccount;
      if (_appleAccountCache.hasFailure &&
          !_appleAccountCache.matchesFailed(meta)) {
        _appleAccountCache.clearFailure();
      }
      final shouldRefresh =
          (_appleAccountCache.snapshot != null ||
              _appleAccountCache.requested ||
              meta.companionObserved) &&
          _appleAccountCache.inFlightFetch == null &&
          _appleAccountCache.needsRefresh(meta) &&
          !_appleAccountCache.matchesFailed(meta);
      if (shouldRefresh) {
        unawaited(_startAppleAccountFetch());
      }
    }

    // 2. Watch-bound NSSAccountsInfo snapshot (`watchAccounts`).
    _syncDomainCache<WatchAccountsInfoSnapshot>(
      cache: _watchAccountsCache,
      featureEnabled: _features.appleAccount,
      isObserved: () => _observations.watchAppleAccount.watchAccountsObserved,
      metaRevision: () => _observations.watchAppleAccount.watchAccountsRevision,
      metaEpoch: () => _observations.watchAppleAccount.watchAccountsEpoch,
      asOfflineReadOnly: (s) => s.asOfflineReadOnly(),
      isLive: (s) => s.live,
      startFetch: _startWatchAccountsFetch,
    );

    // 3. Watch-bound accountssync status (`watchAccountSync`).
    _syncDomainCache<WatchAccountSyncState>(
      cache: _watchAccountSyncCache,
      featureEnabled: _features.appleAccount,
      isObserved: () =>
          _observations.watchAppleAccount.watchAccountSyncObserved,
      metaRevision: () =>
          _observations.watchAppleAccount.watchAccountSyncRevision,
      metaEpoch: () => _observations.watchAppleAccount.watchAccountSyncEpoch,
      asOfflineReadOnly: (s) => s.asOfflineReadOnly(),
      isLive: (s) => s.live,
      startFetch: _startWatchAccountSyncFetch,
      extraAutoFetchTrigger: () =>
          _observations.watchAppleAccount.appleAccountHasPendingPrompt,
    );
  }

  WatchAppleAccountMetadata get watchAppleAccountMetadata =>
      _observations.watchAppleAccount;
  AppleAccountCompanionStatus? get appleAccountStatus =>
      _appleAccountCache.snapshot;
  bool get appleAccountLoading => _appleAccountCache.loading;

  WatchAccountsInfoSnapshot? get watchAccountsSnapshot =>
      _watchAccountsCache.snapshot;
  bool get watchAccountsLoading => _watchAccountsCache.loading;

  WatchAccountSyncState? get watchAccountSyncState =>
      _watchAccountSyncCache.snapshot;
  bool get watchAccountSyncLoading => _watchAccountSyncCache.loading;

  Future<AppleAccountCompanionStatus?> getAppleAccountState({
    bool force = false,
  }) {
    if (_disposed || !_features.appleAccount) return Future.value(null);
    _appleAccountCache.requested = true;
    if (force) {
      _appleAccountCache.clearFailure();
    }
    final meta = _observations.watchAppleAccount;
    if (!force &&
        _appleAccountCache.snapshot != null &&
        !_appleAccountCache.needsRefresh(meta)) {
      return Future.value(_appleAccountCache.snapshot);
    }
    final existing = _appleAccountCache.inFlightFetch;
    if (existing != null && !force) return existing;
    return _startAppleAccountFetch();
  }

  Future<AppleAccountCompanionStatus?> _startAppleAccountFetch() {
    final generation = ++_appleAccountCache.generation;
    final request = _fetchAppleAccountState(generation);
    if (generation == _appleAccountCache.generation &&
        _appleAccountCache.loading) {
      _appleAccountCache.inFlightFetch = request;
    }
    return request;
  }

  Future<AppleAccountCompanionStatus?> _fetchAppleAccountState(
    int generation,
  ) async {
    final targetMeta = _observations.watchAppleAccount;
    final wasLoading = _appleAccountCache.loading;
    _appleAccountCache.loading = true;
    if (!wasLoading && !_disposed) notifyListeners();
    var succeeded = false;
    try {
      if (_disposed || generation != _appleAccountCache.generation) return null;
      final fetched = await _bridge.getAppleAccountState();
      if (_disposed || generation != _appleAccountCache.generation) return null;
      if (fetched != null) {
        final currentMeta = _observations.watchAppleAccount;
        _appleAccountCache.snapshot = fetched;
        _appleAccountCache.loadedRevision = fetched.revision;
        _appleAccountCache.loadedUpdatedAt = fetched.updatedAtMs;
        _appleAccountCache.loadedSeq =
            currentMeta.appleAccountSeq ?? targetMeta.appleAccountSeq;
        _appleAccountCache.loadedPhase = fetched.phase;
        _appleAccountCache.loadedSignedIn = fetched.signedIn;
        _appleAccountCache.clearFailure();
        succeeded = true;
        return fetched;
      }
      _appleAccountCache.recordFailure(targetMeta);
      return _appleAccountCache.snapshot;
    } finally {
      if (generation == _appleAccountCache.generation) {
        if (!succeeded && !_disposed) {
          _appleAccountCache.recordFailure(targetMeta);
        }
        _appleAccountCache.inFlightFetch = null;
        _appleAccountCache.loading = false;
        if (!_disposed) {
          notifyListeners();
          final currentMeta = _observations.watchAppleAccount;
          if (_features.appleAccount &&
              _appleAccountCache.needsRefresh(currentMeta) &&
              !_appleAccountCache.matchesFailed(currentMeta) &&
              (currentMeta.appleAccountRevision !=
                      targetMeta.appleAccountRevision ||
                  currentMeta.appleAccountUpdatedAt !=
                      targetMeta.appleAccountUpdatedAt ||
                  currentMeta.appleAccountSeq != targetMeta.appleAccountSeq)) {
            unawaited(_startAppleAccountFetch());
          }
        }
      }
    }
  }

  Future<WatchAccountsInfoSnapshot?> getWatchAccounts({bool force = false}) =>
      _getDomainSnapshot<WatchAccountsInfoSnapshot>(
        cache: _watchAccountsCache,
        force: force,
        isObserved: () => _observations.watchAppleAccount.watchAccountsObserved,
        metaRevision: () =>
            _observations.watchAppleAccount.watchAccountsRevision,
        metaEpoch: () => _observations.watchAppleAccount.watchAccountsEpoch,
        startFetch: _startWatchAccountsFetch,
      );

  Future<WatchAccountsInfoSnapshot?> _startWatchAccountsFetch() =>
      _startDomainFetch<WatchAccountsInfoSnapshot>(
        cache: _watchAccountsCache,
        fetch: (generation) => _fetchDomainSnapshot<WatchAccountsInfoSnapshot>(
          cache: _watchAccountsCache,
          generation: generation,
          guardPairChange: true,
          isObserved: () =>
              _observations.watchAppleAccount.watchAccountsObserved,
          metaRevision: () =>
              _observations.watchAppleAccount.watchAccountsRevision,
          metaEpoch: () => _observations.watchAppleAccount.watchAccountsEpoch,
          fetchFromBridge: _bridge.getWatchAccounts,
          getPair: (s) => s.pair,
          getEpoch: (s) => s.epoch,
          getRevision: (s) => s.revision,
          isLive: (s) => s.live,
          asOfflineReadOnly: (s) => s.asOfflineReadOnly(),
          startFetch: _startWatchAccountsFetch,
        ),
      );

  Future<WatchAccountSyncState?> getWatchAccountSync({bool force = false}) =>
      _getDomainSnapshot<WatchAccountSyncState>(
        cache: _watchAccountSyncCache,
        force: force,
        isObserved: () =>
            _observations.watchAppleAccount.watchAccountSyncObserved,
        metaRevision: () =>
            _observations.watchAppleAccount.watchAccountSyncRevision,
        metaEpoch: () => _observations.watchAppleAccount.watchAccountSyncEpoch,
        startFetch: _startWatchAccountSyncFetch,
      );

  Future<WatchAccountSyncState?> _startWatchAccountSyncFetch() =>
      _startDomainFetch<WatchAccountSyncState>(
        cache: _watchAccountSyncCache,
        fetch: (generation) => _fetchDomainSnapshot<WatchAccountSyncState>(
          cache: _watchAccountSyncCache,
          generation: generation,
          guardPairChange: true,
          isObserved: () =>
              _observations.watchAppleAccount.watchAccountSyncObserved,
          metaRevision: () =>
              _observations.watchAppleAccount.watchAccountSyncRevision,
          metaEpoch: () =>
              _observations.watchAppleAccount.watchAccountSyncEpoch,
          fetchFromBridge: _bridge.getWatchAccountSync,
          getPair: (s) => s.pair,
          getEpoch: (s) => s.epoch,
          getRevision: (s) => s.revision,
          isLive: (s) => s.live,
          asOfflineReadOnly: (s) => s.asOfflineReadOnly(),
          startFetch: _startWatchAccountSyncFetch,
        ),
      );

  ({String? pairId, String? epoch}) _activeWatchAccountSession() {
    final meta = _observations.watchAppleAccount;
    final pairId =
        meta.watchAccountsPair ??
        meta.watchAccountSyncPair ??
        _bridge.sessionPairId ??
        (_observations.device.id.isNotEmpty ? _observations.device.id : null);
    final epoch =
        meta.watchAccountsEpoch ??
        meta.watchAccountSyncEpoch ??
        _bridge.sessionEpoch;
    return (pairId: pairId, epoch: epoch);
  }

  Future<AppleAccountCommandReceipt> refreshWatchAccounts() {
    if (_disposed ||
        !_features.appleAccount ||
        !_observations.device.isConnected) {
      return Future.value(
        const AppleAccountCommandReceipt(
          status: 'UNAVAILABLE',
          accepted: false,
          errorCode: 'WATCH_NOT_CONNECTED',
        ),
      );
    }
    final session = _activeWatchAccountSession();
    return _bridge.refreshWatchAccounts(
      pairId: session.pairId,
      epoch: session.epoch,
    );
  }

  Future<AppleAccountCommandReceipt> refreshWatchAnisette() {
    if (_disposed ||
        !_features.appleAccount ||
        !_observations.device.isConnected) {
      return Future.value(
        const AppleAccountCommandReceipt(
          status: 'UNAVAILABLE',
          accepted: false,
          errorCode: 'WATCH_NOT_CONNECTED',
        ),
      );
    }
    final session = _activeWatchAccountSession();
    return _bridge.refreshWatchAnisette(
      pairId: session.pairId,
      epoch: session.epoch,
    );
  }

  Future<AppleAccountCommandReceipt> appleAccountBeginSignIn({
    required String appleId,
    required String password,
    required String anisetteMode,
    String? companionAnisetteUrl,
  }) async {
    if (_disposed || !_features.appleAccount) {
      return const AppleAccountCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
        errorCode: 'ACCOUNT_UNAVAILABLE',
      );
    }
    final receipt = await _bridge.appleAccountBeginSignIn(
      appleId: appleId,
      password: password,
      anisetteMode: anisetteMode,
      companionAnisetteUrl: companionAnisetteUrl,
    );
    if (!_disposed && receipt.accepted) {
      unawaited(getAppleAccountState(force: true));
    }
    return receipt;
  }

  Future<AppleAccountCommandReceipt> appleAccountTriggerTwoFactor() async {
    if (_disposed || !_features.appleAccount) {
      return const AppleAccountCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
        errorCode: 'ACCOUNT_UNAVAILABLE',
      );
    }
    return _bridge.appleAccountTriggerTwoFactor();
  }

  Future<AppleAccountCommandReceipt> appleAccountSubmitTwoFactorCode(
    String code,
  ) async {
    if (_disposed || !_features.appleAccount) {
      return const AppleAccountCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
        errorCode: 'ACCOUNT_UNAVAILABLE',
      );
    }
    final receipt = await _bridge.appleAccountSubmitTwoFactorCode(code);
    if (!_disposed && receipt.accepted) {
      unawaited(getAppleAccountState(force: true));
    }
    return receipt;
  }

  Future<AppleAccountCommandReceipt> appleAccountRequestSmsCode(
    int phoneId,
  ) async {
    if (_disposed || !_features.appleAccount) {
      return const AppleAccountCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
        errorCode: 'ACCOUNT_UNAVAILABLE',
      );
    }
    return _bridge.appleAccountRequestSmsCode(phoneId);
  }

  Future<AppleAccountCommandReceipt> appleAccountSubmitSmsCode({
    required int phoneId,
    required String code,
  }) async {
    if (_disposed || !_features.appleAccount) {
      return const AppleAccountCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
        errorCode: 'ACCOUNT_UNAVAILABLE',
      );
    }
    final receipt = await _bridge.appleAccountSubmitSmsCode(
      phoneId: phoneId,
      code: code,
    );
    if (!_disposed && receipt.accepted) {
      unawaited(getAppleAccountState(force: true));
    }
    return receipt;
  }

  Future<AppleAccountCommandReceipt> appleAccountCancelSignIn() async {
    if (_disposed || !_features.appleAccount) {
      return const AppleAccountCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
        errorCode: 'ACCOUNT_UNAVAILABLE',
      );
    }
    final receipt = await _bridge.appleAccountCancelSignIn();
    if (!_disposed && receipt.accepted) {
      unawaited(getAppleAccountState(force: true));
    }
    return receipt;
  }

  Future<AppleAccountCommandReceipt> appleAccountSignOut({
    bool removeFromWatch = false,
  }) async {
    if (_disposed || !_features.appleAccount) {
      return const AppleAccountCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
        errorCode: 'ACCOUNT_UNAVAILABLE',
      );
    }
    final receipt = await _bridge.appleAccountSignOut(
      removeFromWatch: removeFromWatch,
    );
    if (!_disposed && receipt.accepted) {
      unawaited(getAppleAccountState(force: true));
    }
    return receipt;
  }

  Future<AppleAccountCommandReceipt> syncWatchAppleAccount({
    required String accountType,
    bool skipInventoryCheck = false,
    String? rawPassword,
  }) async {
    if (_disposed ||
        !_features.appleAccount ||
        !_observations.device.isConnected) {
      return const AppleAccountCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
        errorCode: 'WATCH_NOT_CONNECTED',
      );
    }
    final session = _activeWatchAccountSession();
    final receipt = await _bridge.syncWatchAppleAccount(
      accountType: accountType,
      skipInventoryCheck: skipInventoryCheck,
      rawPassword: rawPassword,
      pairId: session.pairId,
      epoch: session.epoch,
    );
    if (!_disposed && receipt.accepted) {
      unawaited(getWatchAccountSync(force: true));
    }
    return receipt;
  }

  Future<AppleAccountCommandReceipt> deleteWatchAppleAccount({
    required String accountType,
  }) async {
    if (_disposed ||
        !_features.appleAccount ||
        !_observations.device.isConnected) {
      return const AppleAccountCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
        errorCode: 'WATCH_NOT_CONNECTED',
      );
    }
    final session = _activeWatchAccountSession();
    final receipt = await _bridge.deleteWatchAppleAccount(
      accountType: accountType,
      pairId: session.pairId,
      epoch: session.epoch,
    );
    if (!_disposed && receipt.accepted) {
      unawaited(getWatchAccountSync(force: true));
    }
    return receipt;
  }

  Future<AppleAccountCommandReceipt> respondWatchAccountPrompt({
    required String promptIdn,
    required String credential,
  }) async {
    if (_disposed ||
        !_features.appleAccount ||
        !_observations.device.isConnected) {
      return const AppleAccountCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
        errorCode: 'WATCH_NOT_CONNECTED',
      );
    }
    final session = _activeWatchAccountSession();
    final receipt = await _bridge.respondWatchAccountPrompt(
      promptIdn: promptIdn,
      credential: credential,
      pairId: session.pairId,
      epoch: session.epoch,
    );
    if (!_disposed && receipt.accepted) {
      unawaited(getWatchAccountSync(force: true));
    }
    return receipt;
  }

  Future<AppleAccountCommandReceipt> cancelWatchAccountPrompt({
    required String promptIdn,
  }) async {
    if (_disposed ||
        !_features.appleAccount ||
        !_observations.device.isConnected) {
      return const AppleAccountCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
        errorCode: 'WATCH_NOT_CONNECTED',
      );
    }
    final session = _activeWatchAccountSession();
    final receipt = await _bridge.cancelWatchAccountPrompt(
      promptIdn: promptIdn,
      pairId: session.pairId,
      epoch: session.epoch,
    );
    if (!_disposed && receipt.accepted) {
      unawaited(getWatchAccountSync(force: true));
    }
    return receipt;
  }
}
