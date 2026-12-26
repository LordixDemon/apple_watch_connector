import 'package:flutter/foundation.dart';
import 'watch_json_helpers.dart';

const String kAppleAccountTypeItunesStore = 'com.apple.account.iTunesStore';
const String kAppleAccountTypeAppleAccount = 'com.apple.account.AppleAccount';

const String kAnisetteModeWatchDirect = 'watch_direct';
const String kAnisetteModeCompanionProxied = 'companion_proxied';

final RegExp _sixDigitCodePattern = RegExp(r'^\d{6}$');
final RegExp _upperErrorCodePattern = RegExp(r'^[A-Z0-9_]{1,64}$');
final RegExp _authErrorCodePattern = RegExp(r'^[A-Z0-9_]{1,48}$');
final RegExp _accountTypePattern = RegExp(r'^[A-Za-z0-9._-]{1,128}$');
final RegExp _tokenNamePattern = RegExp(r'^[A-Za-z0-9._:-]{1,128}$');
final RegExp _syncCommandPattern = RegExp(r'^[a-z0-9-]{1,64}$');
final RegExp _errorDomainPattern = RegExp(r'^[A-Za-z0-9._-]{1,128}$');
final RegExp _whitespacePattern = RegExp(r'\s');

/// Strict `https://` validator for Companion-Proxied Anisette server URLs.
/// Rejects HTTP, missing host, userInfo (`user@host`), fragments, control chars,
/// whitespace, or strings longer than 256 characters.
bool isValidCompanionAnisetteUrl(String value) {
  final trimmed = value.trim();
  if (trimmed.isEmpty ||
      trimmed.length > 256 ||
      kWatchControlCharsPattern.hasMatch(trimmed) ||
      _whitespacePattern.hasMatch(trimmed) ||
      trimmed.contains('#')) {
    return false;
  }
  if (!trimmed.startsWith('https://')) {
    return false;
  }
  final rest = trimmed.substring('https://'.length);
  final authorityEnd = rest.indexOf(RegExp(r'[/?]'));
  final authority = authorityEnd == -1 ? rest : rest.substring(0, authorityEnd);
  if (authority.isEmpty || authority.contains('@')) {
    return false;
  }
  final uri = Uri.tryParse(trimmed);
  if (uri == null ||
      uri.scheme != 'https' ||
      uri.host.isEmpty ||
      uri.userInfo.isNotEmpty ||
      uri.hasFragment) {
    return false;
  }
  return true;
}

/// Validates a 6-digit numeric HSA2 / SMS verification code.
bool isValidSixDigitCode(String value) => _sixDigitCodePattern.hasMatch(value);

/// Validates an Apple Watch syncable account type identifier.
bool isValidWatchSyncAccountType(String value) =>
    value == kAppleAccountTypeItunesStore ||
    value == kAppleAccountTypeAppleAccount;

/// Normalizes an Anisette mode string to canonical lowercase wire form.
String? normalizeAppleAccountAnisetteMode(Object? raw) {
  if (raw is! String) return null;
  return switch (raw.trim().toLowerCase()) {
    kAnisetteModeWatchDirect => kAnisetteModeWatchDirect,
    kAnisetteModeCompanionProxied => kAnisetteModeCompanionProxied,
    _ => null,
  };
}

/// Companion GSA / HSA2 authentication lifecycle phase.
enum AppleAccountAuthPhase {
  idle('IDLE'),
  signingIn('SIGNING_IN'),
  awaitingTwoFactor('AWAITING_TWO_FACTOR'),
  verifyingTwoFactor('VERIFYING_TWO_FACTOR'),
  signedIn('SIGNED_IN'),
  error('ERROR');

  final String wireName;
  const AppleAccountAuthPhase(this.wireName);

  static AppleAccountAuthPhase? fromWire(Object? raw) {
    if (raw is! String) return null;
    for (final value in values) {
      if (value.wireName == raw) return value;
    }
    return null;
  }
}

/// Apple Watch `accountssync` state machine phase.
enum WatchAccountSyncPhase {
  idle('IDLE'),
  syncing('SYNCING'),
  synced('SYNCED'),
  failed('FAILED'),
  promptPending('PROMPT_PENDING');

  final String wireName;
  const WatchAccountSyncPhase(this.wireName);

  static WatchAccountSyncPhase? fromWire(Object? raw) {
    if (raw is! String) return null;
    for (final value in values) {
      if (value.wireName == raw) return value;
    }
    return null;
  }
}

/// Unified non-blocking command receipt returned across Android Binder & Desktop Rust FFI.
final class AppleAccountCommandReceipt {
  final String status;
  final bool accepted;
  final String? requestId;
  final String? errorCode;

  const AppleAccountCommandReceipt({
    required this.status,
    required this.accepted,
    this.requestId,
    this.errorCode,
  });

  factory AppleAccountCommandReceipt.fromBridge(Object? receipt) {
    if (receipt is! Map) {
      return const AppleAccountCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
      );
    }
    final rawStatus = receipt['status'];
    final status = rawStatus is String ? rawStatus : 'UNAVAILABLE';
    final rawAccepted = receipt['accepted'];
    final accepted = rawAccepted is bool ? rawAccepted : status == 'QUEUED';
    final rawRequestId = receipt['requestId'];
    final requestId =
        rawRequestId is String && isValidWatchUuid(rawRequestId)
        ? rawRequestId
        : null;
    final rawErr = receipt['errorCode'];
    final errorCode = rawErr?.toString();
    return AppleAccountCommandReceipt(
      status: status,
      accepted: accepted,
      requestId: requestId,
      errorCode: errorCode,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is AppleAccountCommandReceipt &&
          status == other.status &&
          accepted == other.accepted &&
          requestId == other.requestId &&
          errorCode == other.errorCode;

  @override
  int get hashCode => Object.hash(status, accepted, requestId, errorCode);
}

/// Masked trusted phone entry offered for HSA2 SMS 2FA fallback.
final class TrustedPhoneSummary {
  final int id;
  final String obfuscatedNumber;
  final String pushMode;

  const TrustedPhoneSummary({
    required this.id,
    required this.obfuscatedNumber,
    this.pushMode = '',
  });

  static TrustedPhoneSummary? fromJsonMap(Object? raw) {
    if (raw is! Map) return null;
    final id = raw['id'];
    if (id is! int) return null;
    final obfuscated = cleanWatchText(raw['obfuscatedNumber'], 64);
    if (obfuscated == null) return null;
    final (modeOk, pushMode) = parseWatchOptionalText(raw['pushMode'], 64);
    if (!modeOk) return null;
    return TrustedPhoneSummary(
      id: id,
      obfuscatedNumber: obfuscated,
      pushMode: pushMode ?? '',
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is TrustedPhoneSummary &&
          id == other.id &&
          obfuscatedNumber == other.obfuscatedNumber &&
          pushMode == other.pushMode;

  @override
  int get hashCode => Object.hash(id, obfuscatedNumber, pushMode);
}

/// Sanitized Companion Apple Account vault & auth session snapshot (zero PII/secrets).
final class AppleAccountCompanionStatus {
  static const int maxJsonBytes = 8 * 1024;
  static const int maxTrustedPhones = 16;
  static const int maxServiceTokenNames = 64;
  static const Set<String> _validAuthTypes = {
    'hsa2',
    'hsa1',
    'sa',
    'managed',
    'unknown',
  };

  final int revision;
  final int updatedAtMs;
  final AppleAccountAuthPhase phase;
  final bool signedIn;
  final String? authType;
  final String? anisetteMode;
  final bool companionAnisetteConfigured;
  final bool hasPet;
  final bool hasPlt;
  final bool hasIdmsData;
  final bool hasPassbookAuth;
  final List<String> serviceTokenNames;
  final bool trustedDeviceChallengeSent;
  final List<TrustedPhoneSummary> trustedPhones;
  final String? errorCode;
  final int? serverErrorCode;

  const AppleAccountCompanionStatus({
    this.revision = 0,
    this.updatedAtMs = 0,
    this.phase = AppleAccountAuthPhase.idle,
    this.signedIn = false,
    this.authType,
    this.anisetteMode,
    this.companionAnisetteConfigured = false,
    this.hasPet = false,
    this.hasPlt = false,
    this.hasIdmsData = false,
    this.hasPassbookAuth = false,
    this.serviceTokenNames = const [],
    this.trustedDeviceChallengeSent = false,
    this.trustedPhones = const [],
    this.errorCode,
    this.serverErrorCode,
  });

  bool get isBusy =>
      phase == AppleAccountAuthPhase.signingIn ||
      phase == AppleAccountAuthPhase.verifyingTwoFactor;

  bool get isAwaitingTwoFactor =>
      phase == AppleAccountAuthPhase.awaitingTwoFactor;

  bool get isInvalidTwoFactorCode =>
      errorCode == 'INVALID_SECOND_FACTOR_CODE' || serverErrorCode == -21669;

  /// True when the Companion vault can sync Media & Purchases (`iTunesStore`) using PET.
  bool get canSyncITunesStore => signedIn && hasPet;

  /// True when the Companion vault can sync iCloud (`AppleAccount`) passwordlessly (Yorktown).
  bool get canSyncAppleAccountPasswordless =>
      signedIn && hasPlt && hasIdmsData;

  /// True when syncing iCloud (`AppleAccount`) requires a one-time raw password fallback.
  bool get requiresRawPasswordForAppleAccount =>
      signedIn && (!hasPlt || !hasIdmsData);

  static AppleAccountCompanionStatus? fromJsonString(String raw) {
    final decoded = decodeBoundedWatchJsonMap(
      raw,
      maxJsonBytes,
      rejectControlChars: true,
    );
    if (decoded == null) return null;
    return fromJsonMap(decoded);
  }

  static AppleAccountCompanionStatus? fromBridgeResponse(Object? response) {
    if (response is! Map || response['status'] != 'OK') return null;
    final rawJson = response['appleAccountJson'];
    if (rawJson is String) {
      return fromJsonString(rawJson);
    }
    final rawMap = response['appleAccount'];
    if (rawMap is Map<Object?, Object?>) {
      return fromJsonMap(rawMap);
    }
    return null;
  }

  static AppleAccountCompanionStatus? fromJsonMap(Map<Object?, Object?> map) {
    if (map['version'] != 1) return null;
    final revision = parseWatchSafeInt(map['revision']);
    final updatedAtMs = parseWatchEpochMs(map['updatedAtMs']);
    final phase = AppleAccountAuthPhase.fromWire(map['phase']);
    final signedIn = map['signedIn'];
    final companionConfigured = map['companionAnisetteConfigured'];
    final hasPet = map['hasPet'];
    final hasPlt = map['hasPlt'];
    final hasIdmsData = map['hasIdmsData'];
    final hasPassbookAuth = map['hasPassbookAuth'];
    final challengeSent = map['trustedDeviceChallengeSent'];
    if (revision == null ||
        updatedAtMs == null ||
        phase == null ||
        signedIn is! bool ||
        companionConfigured is! bool ||
        hasPet is! bool ||
        hasPlt is! bool ||
        hasIdmsData is! bool ||
        hasPassbookAuth is! bool ||
        challengeSent is! bool) {
      return null;
    }

    String? authType;
    final rawAuthType = map['authType'];
    if (rawAuthType != null) {
      if (rawAuthType is! String) return null;
      final normalized = rawAuthType.trim().toLowerCase();
      if (!_validAuthTypes.contains(normalized)) return null;
      authType = normalized;
    }

    String? anisetteMode;
    final rawMode = map['anisetteMode'];
    if (rawMode != null) {
      anisetteMode = normalizeAppleAccountAnisetteMode(rawMode);
      if (anisetteMode == null) return null;
    }

    final rawTokens = map['serviceTokenNames'];
    if (rawTokens is! List || rawTokens.length > maxServiceTokenNames) {
      return null;
    }
    final tokens = <String>[];
    for (final item in rawTokens) {
      if (item is! String || !_tokenNamePattern.hasMatch(item)) return null;
      tokens.add(item);
    }

    final rawPhones = map['trustedPhones'];
    if (rawPhones is! List || rawPhones.length > maxTrustedPhones) {
      return null;
    }
    final phones = <TrustedPhoneSummary>[];
    for (final item in rawPhones) {
      final parsed = TrustedPhoneSummary.fromJsonMap(item);
      if (parsed == null) return null;
      phones.add(parsed);
    }

    String? errorCode;
    final rawErr = map['errorCode'];
    if (rawErr != null) {
      if (rawErr is! String || !_authErrorCodePattern.hasMatch(rawErr)) {
        return null;
      }
      errorCode = rawErr;
    }

    int? serverErrorCode;
    final rawServerErr = map['serverErrorCode'];
    if (rawServerErr != null) {
      if (rawServerErr is! int ||
          rawServerErr < -kWatchMaxSafeInt ||
          rawServerErr > kWatchMaxSafeInt) {
        return null;
      }
      serverErrorCode = rawServerErr;
    }

    return AppleAccountCompanionStatus(
      revision: revision,
      updatedAtMs: updatedAtMs,
      phase: phase,
      signedIn: signedIn,
      authType: authType,
      anisetteMode: anisetteMode,
      companionAnisetteConfigured: companionConfigured,
      hasPet: hasPet,
      hasPlt: hasPlt,
      hasIdmsData: hasIdmsData,
      hasPassbookAuth: hasPassbookAuth,
      serviceTokenNames: List<String>.unmodifiable(tokens),
      trustedDeviceChallengeSent: challengeSent,
      trustedPhones: List<TrustedPhoneSummary>.unmodifiable(phones),
      errorCode: errorCode,
      serverErrorCode: serverErrorCode,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is AppleAccountCompanionStatus &&
          revision == other.revision &&
          updatedAtMs == other.updatedAtMs &&
          phase == other.phase &&
          signedIn == other.signedIn &&
          authType == other.authType &&
          anisetteMode == other.anisetteMode &&
          companionAnisetteConfigured == other.companionAnisetteConfigured &&
          hasPet == other.hasPet &&
          hasPlt == other.hasPlt &&
          hasIdmsData == other.hasIdmsData &&
          hasPassbookAuth == other.hasPassbookAuth &&
          listEquals(serviceTokenNames, other.serviceTokenNames) &&
          trustedDeviceChallengeSent == other.trustedDeviceChallengeSent &&
          listEquals(trustedPhones, other.trustedPhones) &&
          errorCode == other.errorCode &&
          serverErrorCode == other.serverErrorCode;

  @override
  int get hashCode => Object.hash(
    revision,
    updatedAtMs,
    phase,
    signedIn,
    authType,
    anisetteMode,
    companionAnisetteConfigured,
    hasPet,
    hasPlt,
    hasIdmsData,
    hasPassbookAuth,
    Object.hashAll(serviceTokenNames),
    trustedDeviceChallengeSent,
    Object.hashAll(trustedPhones),
    errorCode,
    serverErrorCode,
  );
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
    for (final entry in accounts) {
      if (entry.isITunesStore) return entry;
    }
    return null;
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
        anisetteExpiresAtMs == null) {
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

    String? lastErrorCode;
    final rawErr = map['lastErrorCode'];
    if (rawErr != null) {
      if (rawErr is! String || !_upperErrorCodePattern.hasMatch(rawErr)) {
        return null;
      }
      lastErrorCode = rawErr;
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

    String? parseOptPattern(Object? raw, RegExp pattern) {
      if (raw == null) return null;
      if (raw is! String || !pattern.hasMatch(raw)) {
        throw const FormatException('Invalid optional field');
      }
      return raw;
    }

    try {
      final lastOperation = parseOptPattern(
        map['lastOperation'],
        _upperErrorCodePattern,
      );
      final lastAccountType = parseOptPattern(
        map['lastAccountType'],
        _accountTypePattern,
      );
      final lastCommand = parseOptPattern(
        map['lastCommand'],
        _syncCommandPattern,
      );
      final rawReplySuccess = map['lastReplySuccess'];
      if (rawReplySuccess != null && rawReplySuccess is! bool) return null;
      final lastErrorDomain = parseOptPattern(
        map['lastErrorDomain'],
        _errorDomainPattern,
      );
      final rawErrCode = map['lastErrorCode'];
      int? lastErrorCode;
      if (rawErrCode != null) {
        if (rawErrCode is! int ||
            rawErrCode < -kWatchMaxSafeInt ||
            rawErrCode > kWatchMaxSafeInt) {
          return null;
        }
        lastErrorCode = rawErrCode;
      }
      final lastErrorReason = parseOptPattern(
        map['lastErrorReason'],
        _upperErrorCodePattern,
      );
      final rawPromptIdn = map['pendingPromptIdn'];
      String? pendingPromptIdn;
      if (rawPromptIdn != null) {
        if (rawPromptIdn is! String || !isValidWatchUuid(rawPromptIdn)) {
          return null;
        }
        pendingPromptIdn = rawPromptIdn;
      }
      final pendingPromptAccountType = parseOptPattern(
        map['pendingPromptAccountType'],
        _accountTypePattern,
      );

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
        lastReplySuccess: rawReplySuccess as bool?,
        lastErrorDomain: lastErrorDomain,
        lastErrorCode: lastErrorCode,
        lastErrorReason: lastErrorReason,
        pendingPromptIdn: pendingPromptIdn,
        pendingPromptAccountType: pendingPromptAccountType,
        pendingPromptObservedAtMs: pendingPromptObservedAtMs,
        verificationPending: verificationPending,
      );
    } on FormatException {
      return null;
    }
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
    final rawAcctSeq = data['appleAccountSeq'];
    final appleAccountSeq = rawAcctSeq is int && rawAcctSeq >= 0
        ? rawAcctSeq
        : null;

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

    String? validUuid(Object? raw) =>
        raw is String && isValidWatchUuid(raw) ? raw : null;
    int? validSeq(Object? raw) => raw is int && raw >= 0 ? raw : null;

    final watchAccountsPair = validUuid(data['watchAccountsPair']);
    final watchAccountsEpoch = validUuid(data['watchAccountsEpoch']);
    final watchAccountsRevision = parseWatchSafeInt(
      data['watchAccountsRevision'],
    );
    final watchAccountsObservedAt = parseWatchEpochMs(
      data['watchAccountsObservedAt'],
    );
    final watchAccountsSeq = validSeq(data['watchAccountsSeq']);

    final watchAccountSyncPair = validUuid(data['watchAccountSyncPair']);
    final watchAccountSyncEpoch = validUuid(data['watchAccountSyncEpoch']);
    final watchAccountSyncRevision = parseWatchSafeInt(
      data['watchAccountSyncRevision'],
    );
    final watchAccountSyncObservedAt = parseWatchEpochMs(
      data['watchAccountSyncObservedAt'],
    );
    final watchAccountSyncState = WatchAccountSyncPhase.fromWire(
      data['watchAccountSyncState'],
    );
    final watchAccountSyncSeq = validSeq(data['watchAccountSyncSeq']);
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
