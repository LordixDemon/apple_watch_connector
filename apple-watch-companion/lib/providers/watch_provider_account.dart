part of 'watch_provider.dart';

mixin _WatchProviderAccountMixin on _WatchProviderBase {
  (int?, int?, int?)? _appleAccountFailureKey(WatchAppleAccountMetadata meta) =>
      (meta.appleAccountRevision != null ||
          meta.appleAccountUpdatedAt != null ||
          meta.appleAccountSeq != null)
      ? (
          meta.appleAccountRevision,
          meta.appleAccountUpdatedAt,
          meta.appleAccountSeq,
        )
      : null;

  bool _appleAccountNeedsRefresh(WatchAppleAccountMetadata meta) {
    final snapshot = _appleAccountCache.snapshot;
    if (snapshot == null) return true;
    if (meta.appleAccountRevision != null &&
        meta.appleAccountRevision != snapshot.revision) {
      return true;
    }
    if (meta.appleAccountUpdatedAt != null &&
        meta.appleAccountUpdatedAt != snapshot.updatedAtMs) {
      return true;
    }
    if (meta.appleAccountSeq != null &&
        meta.appleAccountSeq != _appleAccountCache.loadedSeq) {
      return true;
    }
    if (meta.appleAccountPhase != null &&
        meta.appleAccountPhase != snapshot.phase) {
      return true;
    }
    if (meta.appleAccountSignedIn != snapshot.signedIn) {
      return true;
    }
    return false;
  }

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
    final meta = _observations.watchAppleAccount;
    _syncOfflineCache<AppleAccountCompanionStatus, (int?, int?, int?)>(
      cache: _appleAccountCache,
      featureEnabled: _features.appleAccount,
      observed: meta.companionObserved,
      failureKey: _appleAccountFailureKey(meta),
      needsRefresh: () => _appleAccountNeedsRefresh(meta),
      startFetch: _startAppleAccountFetch,
    );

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
  }) => _getOfflineSnapshot<AppleAccountCompanionStatus, (int?, int?, int?)>(
    cache: _appleAccountCache,
    featureEnabled: _features.appleAccount,
    force: force,
    needsRefresh: () =>
        _appleAccountNeedsRefresh(_observations.watchAppleAccount),
    startFetch: _startAppleAccountFetch,
  );

  Future<AppleAccountCompanionStatus?> _startAppleAccountFetch() =>
      _startOfflineFetch<AppleAccountCompanionStatus, (int?, int?, int?)>(
        cache: _appleAccountCache,
        fetch: (generation) =>
            _fetchOfflineSnapshot<
              AppleAccountCompanionStatus,
              (int?, int?, int?)
            >(
              cache: _appleAccountCache,
              generation: generation,
              featureEnabled: () => _features.appleAccount,
              currentFailureKey: () =>
                  _appleAccountFailureKey(_observations.watchAppleAccount),
              currentSeq: () => _observations.watchAppleAccount.appleAccountSeq,
              getObservedAt: (s) => s.updatedAtMs,
              fetchFromBridge: _bridge.getAppleAccountState,
              needsRefresh: () =>
                  _appleAccountNeedsRefresh(_observations.watchAppleAccount),
              startFetch: _startAppleAccountFetch,
            ),
      );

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

  Future<AppleAccountCommandReceipt> _runCompanionAccountAction(
    Future<AppleAccountCommandReceipt> Function() action, {
    bool refreshStateOnAccept = true,
  }) async {
    if (_disposed || !_features.appleAccount) {
      return const AppleAccountCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
        errorCode: 'ACCOUNT_UNAVAILABLE',
      );
    }
    final receipt = await action();
    if (refreshStateOnAccept && !_disposed && receipt.accepted) {
      unawaited(getAppleAccountState(force: true));
    }
    return receipt;
  }

  Future<AppleAccountCommandReceipt> _runConnectedWatchAccountAction(
    Future<AppleAccountCommandReceipt> Function(
      ({String? pairId, String? epoch}) session,
    )
    action, {
    bool refreshSyncOnAccept = true,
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
    final receipt = await action(_activeWatchAccountSession());
    if (refreshSyncOnAccept && !_disposed && receipt.accepted) {
      unawaited(getWatchAccountSync(force: true));
    }
    return receipt;
  }

  Future<AppleAccountCommandReceipt> refreshWatchAccounts() =>
      _runConnectedWatchAccountAction(
        (session) => _bridge.refreshWatchAccounts(
          pairId: session.pairId,
          epoch: session.epoch,
        ),
        refreshSyncOnAccept: false,
      );

  Future<AppleAccountCommandReceipt> refreshWatchAnisette() =>
      _runConnectedWatchAccountAction(
        (session) => _bridge.refreshWatchAnisette(
          pairId: session.pairId,
          epoch: session.epoch,
        ),
        refreshSyncOnAccept: false,
      );

  Future<AppleAccountCommandReceipt> appleAccountBeginSignIn({
    required String appleId,
    required String password,
    required String anisetteMode,
    String? companionAnisetteUrl,
  }) => _runCompanionAccountAction(
    () => _bridge.appleAccountBeginSignIn(
      appleId: appleId,
      password: password,
      anisetteMode: anisetteMode,
      companionAnisetteUrl: companionAnisetteUrl,
    ),
  );

  Future<AppleAccountCommandReceipt> appleAccountTriggerTwoFactor() =>
      _runCompanionAccountAction(
        _bridge.appleAccountTriggerTwoFactor,
        refreshStateOnAccept: false,
      );

  Future<AppleAccountCommandReceipt> appleAccountSubmitTwoFactorCode(
    String code,
  ) => _runCompanionAccountAction(
    () => _bridge.appleAccountSubmitTwoFactorCode(code),
  );

  Future<AppleAccountCommandReceipt> appleAccountRequestSmsCode(int phoneId) =>
      _runCompanionAccountAction(
        () => _bridge.appleAccountRequestSmsCode(phoneId),
        refreshStateOnAccept: false,
      );

  Future<AppleAccountCommandReceipt> appleAccountSubmitSmsCode({
    required int phoneId,
    required String code,
  }) => _runCompanionAccountAction(
    () => _bridge.appleAccountSubmitSmsCode(phoneId: phoneId, code: code),
  );

  Future<AppleAccountCommandReceipt> appleAccountCancelSignIn() =>
      _runCompanionAccountAction(_bridge.appleAccountCancelSignIn);

  Future<AppleAccountCommandReceipt> appleAccountSignOut({
    bool removeFromWatch = false,
  }) => _runCompanionAccountAction(
    () => _bridge.appleAccountSignOut(removeFromWatch: removeFromWatch),
  );

  Future<AppleAccountCommandReceipt> syncWatchAppleAccount({
    required String accountType,
    bool skipInventoryCheck = false,
    String? rawPassword,
  }) => _runConnectedWatchAccountAction(
    (session) => _bridge.syncWatchAppleAccount(
      accountType: accountType,
      skipInventoryCheck: skipInventoryCheck,
      rawPassword: rawPassword,
      pairId: session.pairId,
      epoch: session.epoch,
    ),
  );

  Future<AppleAccountCommandReceipt> deleteWatchAppleAccount({
    required String accountType,
  }) => _runConnectedWatchAccountAction(
    (session) => _bridge.deleteWatchAppleAccount(
      accountType: accountType,
      pairId: session.pairId,
      epoch: session.epoch,
    ),
  );

  Future<AppleAccountCommandReceipt> respondWatchAccountPrompt({
    required String promptIdn,
    required String credential,
  }) => _runConnectedWatchAccountAction(
    (session) => _bridge.respondWatchAccountPrompt(
      promptIdn: promptIdn,
      credential: credential,
      pairId: session.pairId,
      epoch: session.epoch,
    ),
  );

  Future<AppleAccountCommandReceipt> cancelWatchAccountPrompt({
    required String promptIdn,
  }) => _runConnectedWatchAccountAction(
    (session) => _bridge.cancelWatchAccountPrompt(
      promptIdn: promptIdn,
      pairId: session.pairId,
      epoch: session.epoch,
    ),
  );
}
