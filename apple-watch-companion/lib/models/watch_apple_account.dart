import 'package:flutter/foundation.dart';
import 'watch_json_helpers.dart';

part 'watch_apple_account_sync.dart';

const String kAppleAccountTypeItunesStore = 'com.apple.account.iTunesStore';
const String kAppleAccountTypeAppleAccount = 'com.apple.account.AppleAccount';

const String kAnisetteModeWatchDirect = 'watch_direct';
const String kAnisetteModeCompanionProxied = 'companion_proxied';

final RegExp _sixDigitCodePattern = RegExp(r'^\d{6}$');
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

  static AppleAccountAuthPhase? fromWire(Object? raw) =>
      parseWatchEnumWire(raw, values, (v) => v.wireName);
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
    final requestId = parseWatchOptionalUuid(receipt['requestId']);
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

    final (errOk, errorCode) = parseWatchOptionalPattern(
      map['errorCode'],
      _authErrorCodePattern,
    );
    if (!errOk) return null;

    int? serverErrorCode;
    final rawServerErr = map['serverErrorCode'];
    if (rawServerErr != null) {
      serverErrorCode = parseWatchSignedSafeInt(rawServerErr);
      if (serverErrorCode == null) return null;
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
