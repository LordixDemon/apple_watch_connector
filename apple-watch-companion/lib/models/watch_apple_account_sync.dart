part of 'watch_apple_account.dart';

/// Apple Watch `accountssync` state machine phase.
enum WatchAccountSyncPhase {
  idle('IDLE'),
  syncing('SYNCING'),
  synced('SYNCED'),
  failed('FAILED'),
  promptPending('PROMPT_PENDING');

  final String wireName;
  const WatchAccountSyncPhase(this.wireName);

  static WatchAccountSyncPhase? fromWire(Object? raw) =>
      parseWatchEnumWire(raw, values, (v) => v.wireName);
}

/// Sanitized Watch account entry from `NSSAccountsInfoRespMsg`.
final class WatchAccountEntry {
  final String type;
  final bool authenticated;
  final bool primaryAccount;
  final bool managed;
  final bool identifierPresent;
  final bool usernamePresent;
  final bool dsidPresent;
  final bool altDsidPresent;

  const WatchAccountEntry({
    required this.type,
    required this.authenticated,
    required this.primaryAccount,
    required this.managed,
    required this.identifierPresent,
    required this.usernamePresent,
    required this.dsidPresent,
    required this.altDsidPresent,
  });

  bool get isITunesStore => type == kAppleAccountTypeItunesStore;
  bool get isAppleAccount => type == kAppleAccountTypeAppleAccount;

  static WatchAccountEntry? fromJsonMap(Object? raw) {
    if (raw is! Map) return null;
    final type = raw['type'];
    final authenticated = raw['authenticated'];
    final primaryAccount = raw['primaryAccount'];
    final managed = raw['managed'];
    final identifierPresent = raw['identifierPresent'];
    final usernamePresent = raw['usernamePresent'];
    final dsidPresent = raw['dsidPresent'];
    final altDsidPresent = raw['altDsidPresent'];
    if (type is! String ||
        !_accountTypePattern.hasMatch(type) ||
        authenticated is! bool ||
        primaryAccount is! bool ||
        managed is! bool ||
        identifierPresent is! bool ||
        usernamePresent is! bool ||
        dsidPresent is! bool ||
        altDsidPresent is! bool) {
      return null;
    }
    return WatchAccountEntry(
      type: type,
      authenticated: authenticated,
      primaryAccount: primaryAccount,
      managed: managed,
      identifierPresent: identifierPresent,
      usernamePresent: usernamePresent,
      dsidPresent: dsidPresent,
      altDsidPresent: altDsidPresent,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchAccountEntry &&
          type == other.type &&
          authenticated == other.authenticated &&
          primaryAccount == other.primaryAccount &&
          managed == other.managed &&
          identifierPresent == other.identifierPresent &&
          usernamePresent == other.usernamePresent &&
          dsidPresent == other.dsidPresent &&
          altDsidPresent == other.altDsidPresent;

  @override
  int get hashCode => Object.hash(
    type,
    authenticated,
    primaryAccount,
    managed,
    identifierPresent,
    usernamePresent,
    dsidPresent,
    altDsidPresent,
  );
}

/// Sanitized live Apple Watch accounts & hardware Anisette readiness snapshot (`NSSAccountsInfo`).
final class WatchAccountsInfoSnapshot {
  static const int maxJsonBytes = 16 * 1024;
  static const int maxAccounts = 32;

  final String pair;
  final String epoch;
  final int revision;
  final int observedAtMs;
  final bool live;
  final List<WatchAccountEntry> accounts;
  final bool watchDevicePresent;
  final int watchDeviceObservedAtMs;
  final bool anisettePresent;
  final int anisetteObservedAtMs;
  final int anisetteExpiresAtMs;
  final String? lastErrorCode;

  const WatchAccountsInfoSnapshot({
    required this.pair,
    required this.epoch,
    required this.revision,
    required this.observedAtMs,
    required this.live,
    this.accounts = const [],
    this.watchDevicePresent = false,
    this.watchDeviceObservedAtMs = 0,
    this.anisettePresent = false,
    this.anisetteObservedAtMs = 0,
    this.anisetteExpiresAtMs = 0,
    this.lastErrorCode,
  });

  WatchAccountEntry? get iCloudAccount {
    for (final entry in accounts) {
      if (entry.isAppleAccount) return entry;
    }
    return null;
  }

  WatchAccountEntry? get mediaAccount {
    WatchAccountEntry? fallback;
    for (final entry in accounts) {
      if (!entry.isITunesStore) continue;
      if (entry.authenticated || entry.altDsidPresent) return entry;
      fallback ??= entry;
    }
    return fallback;
  }

  WatchAccountsInfoSnapshot asOfflineReadOnly() => WatchAccountsInfoSnapshot(
    pair: pair,
    epoch: epoch,
    revision: revision,
    observedAtMs: observedAtMs,
    live: false,
    accounts: accounts,
    watchDevicePresent: watchDevicePresent,
    watchDeviceObservedAtMs: watchDeviceObservedAtMs,
    anisettePresent: anisettePresent,
    anisetteObservedAtMs: anisetteObservedAtMs,
    anisetteExpiresAtMs: anisetteExpiresAtMs,
    lastErrorCode: lastErrorCode,
  );

  static WatchAccountsInfoSnapshot? fromJsonString(
    String raw, {
    required bool live,
  }) {
    final decoded = decodeBoundedWatchJsonMap(
      raw,
      maxJsonBytes,
      rejectControlChars: true,
    );
    if (decoded == null) return null;
    return fromJsonMap(decoded, live: live);
  }

  static WatchAccountsInfoSnapshot? fromBridgeResponse(Object? response) =>
      unpackWatchBridgeResponse(
        response,
        liveKey: 'watchAccountsLive',
        jsonKey: 'watchAccountsJson',
        mapKey: 'watchAccounts',
        fromJsonString: fromJsonString,
        fromJsonMap: fromJsonMap,
      );

  static WatchAccountsInfoSnapshot? fromJsonMap(
    Map<Object?, Object?> map, {
    required bool live,
  }) {
    if (map['version'] != 1) return null;
    final pair = map['pair'];
    final epoch = map['epoch'];
    final revision = parseWatchSafeInt(map['revision']);
    final observedAtMs = parseWatchEpochMs(map['observedAtMs']);
    final watchDevicePresent = map['watchDevicePresent'];
    final watchDeviceObservedAtMs = parseWatchEpochMs(
      map['watchDeviceObservedAtMs'],
    );
    final anisettePresent = map['anisettePresent'];
    final anisetteObservedAtMs = parseWatchEpochMs(map['anisetteObservedAtMs']);
    final anisetteExpiresAtMs = parseWatchEpochMs(map['anisetteExpiresAtMs']);
    final (errOk, lastErrorCode) = parseWatchOptionalPattern(
      map['lastErrorCode'],
      kWatchUpperErrorCodePattern,
    );
    if (pair is! String ||
        !isValidWatchUuid(pair) ||
        epoch is! String ||
        !isValidWatchUuid(epoch) ||
        revision == null ||
        observedAtMs == null ||
        watchDevicePresent is! bool ||
        watchDeviceObservedAtMs == null ||
        anisettePresent is! bool ||
        anisetteObservedAtMs == null ||
        anisetteExpiresAtMs == null ||
        !errOk) {
      return null;
    }

    final rawAccounts = map['accounts'];
    if (rawAccounts is! List || rawAccounts.length > maxAccounts) return null;
    final accounts = <WatchAccountEntry>[];
    for (final item in rawAccounts) {
      final parsed = WatchAccountEntry.fromJsonMap(item);
      if (parsed == null) return null;
      accounts.add(parsed);
    }

    return WatchAccountsInfoSnapshot(
      pair: pair,
      epoch: epoch,
      revision: revision,
      observedAtMs: observedAtMs,
      live: live,
      accounts: List<WatchAccountEntry>.unmodifiable(accounts),
      watchDevicePresent: watchDevicePresent,
      watchDeviceObservedAtMs: watchDeviceObservedAtMs,
      anisettePresent: anisettePresent,
      anisetteObservedAtMs: anisetteObservedAtMs,
      anisetteExpiresAtMs: anisetteExpiresAtMs,
      lastErrorCode: lastErrorCode,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchAccountsInfoSnapshot &&
          pair == other.pair &&
          epoch == other.epoch &&
          revision == other.revision &&
          observedAtMs == other.observedAtMs &&
          live == other.live &&
          listEquals(accounts, other.accounts) &&
          watchDevicePresent == other.watchDevicePresent &&
          watchDeviceObservedAtMs == other.watchDeviceObservedAtMs &&
          anisettePresent == other.anisettePresent &&
          anisetteObservedAtMs == other.anisetteObservedAtMs &&
          anisetteExpiresAtMs == other.anisetteExpiresAtMs &&
          lastErrorCode == other.lastErrorCode;

  @override
  int get hashCode => Object.hash(
    pair,
    epoch,
    revision,
    observedAtMs,
    live,
    Object.hashAll(accounts),
    watchDevicePresent,
    watchDeviceObservedAtMs,
    anisettePresent,
    anisetteObservedAtMs,
    anisetteExpiresAtMs,
    lastErrorCode,
  );
}

/// Sanitized Apple Watch `accountssync` sync & prompt state snapshot.
final class WatchAccountSyncState {
  static const int maxJsonBytes = 8 * 1024;
  static final RegExp _errorChainPattern = RegExp(
    r'^[A-Za-z0-9._:,>;-](?:[A-Za-z0-9._:,>; -]{0,254}[A-Za-z0-9._:,>;-])?$',
  );

  final String pair;
  final String epoch;
  final int revision;
  final int observedAtMs;
  final bool live;
  final WatchAccountSyncPhase state;
  final String? lastOperation;
  final String? lastAccountType;
  final String? lastCommand;
  final bool? lastReplySuccess;
  final String? lastErrorDomain;
  final int? lastErrorCode;
  final String? lastErrorReason;
  final String? lastErrorChain;
  final String? pendingPromptIdn;
  final String? pendingPromptAccountType;
  final int pendingPromptObservedAtMs;
  final bool verificationPending;

  const WatchAccountSyncState({
    required this.pair,
    required this.epoch,
    required this.revision,
    required this.observedAtMs,
    required this.live,
    required this.state,
    this.lastOperation,
    this.lastAccountType,
    this.lastCommand,
    this.lastReplySuccess,
    this.lastErrorDomain,
    this.lastErrorCode,
    this.lastErrorReason,
    this.lastErrorChain,
    this.pendingPromptIdn,
    this.pendingPromptAccountType,
    this.pendingPromptObservedAtMs = 0,
    this.verificationPending = false,
  });

  bool get hasPendingPrompt =>
      state == WatchAccountSyncPhase.promptPending && pendingPromptIdn != null;

  bool get isSyncing => state == WatchAccountSyncPhase.syncing;

  WatchAccountSyncState asOfflineReadOnly() => WatchAccountSyncState(
    pair: pair,
    epoch: epoch,
    revision: revision,
    observedAtMs: observedAtMs,
    live: false,
    state: state,
    lastOperation: lastOperation,
    lastAccountType: lastAccountType,
    lastCommand: lastCommand,
    lastReplySuccess: lastReplySuccess,
    lastErrorDomain: lastErrorDomain,
    lastErrorCode: lastErrorCode,
    lastErrorReason: lastErrorReason,
    lastErrorChain: lastErrorChain,
    pendingPromptIdn: pendingPromptIdn,
    pendingPromptAccountType: pendingPromptAccountType,
    pendingPromptObservedAtMs: pendingPromptObservedAtMs,
    verificationPending: verificationPending,
  );

  static WatchAccountSyncState? fromJsonString(
    String raw, {
    required bool live,
  }) {
    final decoded = decodeBoundedWatchJsonMap(
      raw,
      maxJsonBytes,
      rejectControlChars: true,
    );
    if (decoded == null) return null;
    return fromJsonMap(decoded, live: live);
  }

  static WatchAccountSyncState? fromBridgeResponse(Object? response) =>
      unpackWatchBridgeResponse(
        response,
        liveKey: 'watchAccountSyncLive',
        jsonKey: 'watchAccountSyncJson',
        mapKey: 'watchAccountSync',
        fromJsonString: fromJsonString,
        fromJsonMap: fromJsonMap,
      );

  static WatchAccountSyncState? fromJsonMap(
    Map<Object?, Object?> map, {
    required bool live,
  }) {
    if (map['version'] != 1) return null;
    final pair = map['pair'];
    final epoch = map['epoch'];
    final revision = parseWatchSafeInt(map['revision']);
    final observedAtMs = parseWatchEpochMs(map['observedAtMs']);
    final state = WatchAccountSyncPhase.fromWire(map['state']);
    final pendingPromptObservedAtMs = parseWatchEpochMs(
      map['pendingPromptObservedAtMs'],
    );
    final verificationPending = map['verificationPending'];
    if (pair is! String ||
        !isValidWatchUuid(pair) ||
        epoch is! String ||
        !isValidWatchUuid(epoch) ||
        revision == null ||
        observedAtMs == null ||
        state == null ||
        pendingPromptObservedAtMs == null ||
        verificationPending is! bool) {
      return null;
    }

    final (opOk, lastOperation) = parseWatchOptionalPattern(
      map['lastOperation'],
      kWatchUpperErrorCodePattern,
    );
    final (typeOk, lastAccountType) = parseWatchOptionalPattern(
      map['lastAccountType'],
      _accountTypePattern,
    );
    final (cmdOk, lastCommand) = parseWatchOptionalPattern(
      map['lastCommand'],
      _syncCommandPattern,
    );
    final (replyOk, lastReplySuccess) = parseWatchOptionalBool(
      map['lastReplySuccess'],
    );
    final (domainOk, lastErrorDomain) = parseWatchOptionalPattern(
      map['lastErrorDomain'],
      _errorDomainPattern,
    );
    final rawErrCode = map['lastErrorCode'];
    int? lastErrorCode;
    if (rawErrCode != null) {
      lastErrorCode = parseWatchSignedSafeInt(rawErrCode);
      if (lastErrorCode == null) return null;
    }
    final (reasonOk, lastErrorReason) = parseWatchOptionalPattern(
      map['lastErrorReason'],
      kWatchUpperErrorCodePattern,
    );
    final (chainOk, lastErrorChain) = parseWatchOptionalPattern(
      map['lastErrorChain'],
      _errorChainPattern,
    );
    final (promptIdOk, pendingPromptIdn) = parseWatchOptionalPattern(
      map['pendingPromptIdn'],
      kWatchUuidPattern,
    );
    final (promptTypeOk, pendingPromptAccountType) = parseWatchOptionalPattern(
      map['pendingPromptAccountType'],
      _accountTypePattern,
    );
    if (!opOk ||
        !typeOk ||
        !cmdOk ||
        !replyOk ||
        !domainOk ||
        !reasonOk ||
        !chainOk ||
        !promptIdOk ||
        !promptTypeOk) {
      return null;
    }

    return WatchAccountSyncState(
      pair: pair,
      epoch: epoch,
      revision: revision,
      observedAtMs: observedAtMs,
      live: live,
      state: state,
      lastOperation: lastOperation,
      lastAccountType: lastAccountType,
      lastCommand: lastCommand,
      lastReplySuccess: lastReplySuccess,
      lastErrorDomain: lastErrorDomain,
      lastErrorCode: lastErrorCode,
      lastErrorReason: lastErrorReason,
      lastErrorChain: lastErrorChain,
      pendingPromptIdn: pendingPromptIdn,
      pendingPromptAccountType: pendingPromptAccountType,
      pendingPromptObservedAtMs: pendingPromptObservedAtMs,
      verificationPending: verificationPending,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchAccountSyncState &&
          pair == other.pair &&
          epoch == other.epoch &&
          revision == other.revision &&
          observedAtMs == other.observedAtMs &&
          live == other.live &&
          state == other.state &&
          lastOperation == other.lastOperation &&
          lastAccountType == other.lastAccountType &&
          lastCommand == other.lastCommand &&
          lastReplySuccess == other.lastReplySuccess &&
          lastErrorDomain == other.lastErrorDomain &&
          lastErrorCode == other.lastErrorCode &&
          lastErrorReason == other.lastErrorReason &&
          lastErrorChain == other.lastErrorChain &&
          pendingPromptIdn == other.pendingPromptIdn &&
          pendingPromptAccountType == other.pendingPromptAccountType &&
          pendingPromptObservedAtMs == other.pendingPromptObservedAtMs &&
          verificationPending == other.verificationPending;

  @override
  int get hashCode => Object.hash(
    pair,
    epoch,
    revision,
    observedAtMs,
    live,
    state,
    lastOperation,
    lastAccountType,
    lastCommand,
    lastReplySuccess,
    lastErrorDomain,
    lastErrorCode,
    lastErrorReason,
    lastErrorChain,
    pendingPromptIdn,
    pendingPromptAccountType,
    pendingPromptObservedAtMs,
    verificationPending,
  );
}

/// Compact Apple Account + Watch Accounts + Watch Account Sync metadata projected
/// in connection broadcasts. Companion vault metadata is preserved even when the
/// Watch is unpaired or disconnected.
final class WatchAppleAccountMetadata {
  final int? appleAccountRevision;
  final int? appleAccountUpdatedAt;
  final AppleAccountAuthPhase? appleAccountPhase;
  final bool appleAccountSignedIn;
  final int? appleAccountSeq;
  final bool appleAccountHasPendingPrompt;
  final String? watchAccountsPair;
  final String? watchAccountsEpoch;
  final int? watchAccountsRevision;
  final int? watchAccountsObservedAt;
  final int? watchAccountsSeq;
  final String? watchAccountSyncPair;
  final String? watchAccountSyncEpoch;
  final int? watchAccountSyncRevision;
  final int? watchAccountSyncObservedAt;
  final WatchAccountSyncPhase? watchAccountSyncState;
  final int? watchAccountSyncSeq;

  const WatchAppleAccountMetadata({
    this.appleAccountRevision,
    this.appleAccountUpdatedAt,
    this.appleAccountPhase,
    this.appleAccountSignedIn = false,
    this.appleAccountSeq,
    this.appleAccountHasPendingPrompt = false,
    this.watchAccountsPair,
    this.watchAccountsEpoch,
    this.watchAccountsRevision,
    this.watchAccountsObservedAt,
    this.watchAccountsSeq,
    this.watchAccountSyncPair,
    this.watchAccountSyncEpoch,
    this.watchAccountSyncRevision,
    this.watchAccountSyncObservedAt,
    this.watchAccountSyncState,
    this.watchAccountSyncSeq,
  });

  bool get companionObserved =>
      appleAccountRevision != null ||
      appleAccountPhase != null ||
      appleAccountSignedIn;

  bool get watchAccountsObserved =>
      watchAccountsObservedAt != null && watchAccountsRevision != null;

  bool get watchAccountSyncObserved =>
      watchAccountSyncObservedAt != null && watchAccountSyncRevision != null;

  /// Clears ONLY Watch-bound fields while preserving Companion vault status for offline flows.
  WatchAppleAccountMetadata withoutWatchState() => WatchAppleAccountMetadata(
    appleAccountRevision: appleAccountRevision,
    appleAccountUpdatedAt: appleAccountUpdatedAt,
    appleAccountPhase: appleAccountPhase,
    appleAccountSignedIn: appleAccountSignedIn,
    appleAccountSeq: appleAccountSeq,
  );

  factory WatchAppleAccountMetadata.fromBridge(Map data) {
    final appleAccountRevision = parseWatchSafeInt(
      data['appleAccountRevision'],
    );
    final appleAccountUpdatedAt = parseWatchEpochMs(
      data['appleAccountUpdatedAt'],
    );
    final appleAccountPhase = AppleAccountAuthPhase.fromWire(
      data['appleAccountPhase'],
    );
    final appleAccountSignedIn = data['appleAccountSignedIn'] == true;
    final appleAccountSeq = parseWatchSeq(data['appleAccountSeq']);

    final connected = data['connected'] == true;
    if (!connected) {
      return WatchAppleAccountMetadata(
        appleAccountRevision: appleAccountRevision,
        appleAccountUpdatedAt: appleAccountUpdatedAt,
        appleAccountPhase: appleAccountPhase,
        appleAccountSignedIn: appleAccountSignedIn,
        appleAccountSeq: appleAccountSeq,
      );
    }

    final watchAccountsPair = parseWatchOptionalUuid(data['watchAccountsPair']);
    final watchAccountsEpoch = parseWatchOptionalUuid(
      data['watchAccountsEpoch'],
    );
    final watchAccountsRevision = parseWatchSafeInt(
      data['watchAccountsRevision'],
    );
    final watchAccountsObservedAt = parseWatchEpochMs(
      data['watchAccountsObservedAt'],
    );
    final watchAccountsSeq = parseWatchSeq(data['watchAccountsSeq']);

    final watchAccountSyncPair = parseWatchOptionalUuid(
      data['watchAccountSyncPair'],
    );
    final watchAccountSyncEpoch = parseWatchOptionalUuid(
      data['watchAccountSyncEpoch'],
    );
    final watchAccountSyncRevision = parseWatchSafeInt(
      data['watchAccountSyncRevision'],
    );
    final watchAccountSyncObservedAt = parseWatchEpochMs(
      data['watchAccountSyncObservedAt'],
    );
    final watchAccountSyncState = WatchAccountSyncPhase.fromWire(
      data['watchAccountSyncState'],
    );
    final watchAccountSyncSeq = parseWatchSeq(data['watchAccountSyncSeq']);
    final hasPendingPrompt =
        data['appleAccountHasPendingPrompt'] == true ||
        watchAccountSyncState == WatchAccountSyncPhase.promptPending;

    return WatchAppleAccountMetadata(
      appleAccountRevision: appleAccountRevision,
      appleAccountUpdatedAt: appleAccountUpdatedAt,
      appleAccountPhase: appleAccountPhase,
      appleAccountSignedIn: appleAccountSignedIn,
      appleAccountSeq: appleAccountSeq,
      appleAccountHasPendingPrompt: hasPendingPrompt,
      watchAccountsPair: watchAccountsPair,
      watchAccountsEpoch: watchAccountsEpoch,
      watchAccountsRevision: watchAccountsRevision,
      watchAccountsObservedAt: watchAccountsObservedAt,
      watchAccountsSeq: watchAccountsSeq,
      watchAccountSyncPair: watchAccountSyncPair,
      watchAccountSyncEpoch: watchAccountSyncEpoch,
      watchAccountSyncRevision: watchAccountSyncRevision,
      watchAccountSyncObservedAt: watchAccountSyncObservedAt,
      watchAccountSyncState: watchAccountSyncState,
      watchAccountSyncSeq: watchAccountSyncSeq,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchAppleAccountMetadata &&
          appleAccountRevision == other.appleAccountRevision &&
          appleAccountUpdatedAt == other.appleAccountUpdatedAt &&
          appleAccountPhase == other.appleAccountPhase &&
          appleAccountSignedIn == other.appleAccountSignedIn &&
          appleAccountSeq == other.appleAccountSeq &&
          appleAccountHasPendingPrompt == other.appleAccountHasPendingPrompt &&
          watchAccountsPair == other.watchAccountsPair &&
          watchAccountsEpoch == other.watchAccountsEpoch &&
          watchAccountsRevision == other.watchAccountsRevision &&
          watchAccountsObservedAt == other.watchAccountsObservedAt &&
          watchAccountsSeq == other.watchAccountsSeq &&
          watchAccountSyncPair == other.watchAccountSyncPair &&
          watchAccountSyncEpoch == other.watchAccountSyncEpoch &&
          watchAccountSyncRevision == other.watchAccountSyncRevision &&
          watchAccountSyncObservedAt == other.watchAccountSyncObservedAt &&
          watchAccountSyncState == other.watchAccountSyncState &&
          watchAccountSyncSeq == other.watchAccountSyncSeq;

  @override
  int get hashCode => Object.hash(
    appleAccountRevision,
    appleAccountUpdatedAt,
    appleAccountPhase,
    appleAccountSignedIn,
    appleAccountSeq,
    appleAccountHasPendingPrompt,
    watchAccountsPair,
    watchAccountsEpoch,
    watchAccountsRevision,
    watchAccountsObservedAt,
    watchAccountsSeq,
    watchAccountSyncPair,
    watchAccountSyncEpoch,
    watchAccountSyncRevision,
    watchAccountSyncObservedAt,
    watchAccountSyncState,
    watchAccountSyncSeq,
  );
}
