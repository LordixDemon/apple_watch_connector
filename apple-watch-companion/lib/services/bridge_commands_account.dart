part of 'bridge_commands.dart';

/// Phase A4: Apple Account Companion Vault, Watch Accounts & Watch Account Sync.
mixin BridgeAccountCommands on BridgeCommands {
  ({String? pair, String? epoch}) _watchAccountSession() => (
    pair:
        watchAppleAccount.watchAccountsPair ??
        watchAppleAccount.watchAccountSyncPair,
    epoch:
        watchAppleAccount.watchAccountsEpoch ??
        watchAppleAccount.watchAccountSyncEpoch,
  );

  Map<String, dynamic> _accountSessionArgs({String? pairId, String? epoch}) {
    final current = _watchAccountSession();
    final pair = pairId ?? current.pair ?? sessionPairId;
    final ep = epoch ?? current.epoch ?? sessionEpoch;
    return {
      if (pair != null && pair.isNotEmpty) 'pairId': pair,
      if (ep != null && ep.isNotEmpty) 'epoch': ep,
    };
  }

  static Uint8List _encodeSecretUtf8(String value) =>
      Uint8List.fromList(utf8.encode(value));

  static void _zeroSecretBytes(Uint8List? bytes) {
    if (bytes != null) {
      bytes.fillRange(0, bytes.length, 0);
    }
  }

  Future<AppleAccountCommandReceipt> _invokeAppleAccountReceipt(
    String method, [
    Map<String, dynamic>? args,
  ]) async {
    try {
      final receipt = await invokeBridgeMethod(method, args);
      return AppleAccountCommandReceipt.fromBridge(receipt);
    } on MissingPluginException {
      return const AppleAccountCommandReceipt(
        status: 'UNAVAILABLE',
        accepted: false,
      );
    } on PlatformException catch (e) {
      return AppleAccountCommandReceipt(
        status: _statusFromPlatformException(e),
        accepted: false,
        errorCode: e.code,
      );
    }
  }

  /// Reads the sanitized Companion Apple Account auth/vault status (works offline & unpaired).
  Future<AppleAccountCompanionStatus?> getAppleAccountState() =>
      _invokeDomainRead(
        'getAppleAccountState',
        AppleAccountCompanionStatus.fromBridgeResponse,
      );

  /// Reads the latest live Watch `NSSAccountsInfo` snapshot.
  Future<WatchAccountsInfoSnapshot?> getWatchAccounts() => _invokeDomainRead(
    'getWatchAccounts',
    WatchAccountsInfoSnapshot.fromBridgeResponse,
  );

  /// Reads the latest live Watch `accountssync` status snapshot.
  Future<WatchAccountSyncState?> getWatchAccountSync() => _invokeDomainRead(
    'getWatchAccountSync',
    WatchAccountSyncState.fromBridgeResponse,
  );

  /// Requests an on-demand Watch `NSSAccountsInfo` refresh.
  Future<AppleAccountCommandReceipt> refreshWatchAccounts({
    String? pairId,
    String? epoch,
  }) => _invokeAppleAccountReceipt(
    'refreshWatchAccounts',
    _accountSessionArgs(pairId: pairId, epoch: epoch),
  );

  /// Requests fresh Watch Hardware Anisette material from the connected Apple Watch.
  Future<AppleAccountCommandReceipt> refreshWatchAnisette({
    String? pairId,
    String? epoch,
  }) => _invokeAppleAccountReceipt(
    'refreshWatchAnisette',
    _accountSessionArgs(pairId: pairId, epoch: epoch),
  );

  /// Initiates Apple Account GSA sign-in; zeroes encoded UTF-8 secret buffers in `finally`.
  Future<AppleAccountCommandReceipt> appleAccountBeginSignIn({
    required String appleId,
    required String password,
    required String anisetteMode,
    String? companionAnisetteUrl,
  }) async {
    final trimmedId = appleId.trim();
    final mode = normalizeAppleAccountAnisetteMode(anisetteMode);
    if (trimmedId.isEmpty ||
        password.isEmpty ||
        BridgeCommands._controlCharsPattern.hasMatch(trimmedId) ||
        mode == null) {
      return const AppleAccountCommandReceipt(
        status: 'REJECTED',
        accepted: false,
        errorCode: 'INVALID_ARGUMENT',
      );
    }
    final trimmedUrl = companionAnisetteUrl?.trim();
    if (mode == kAnisetteModeCompanionProxied &&
        (trimmedUrl == null || !isValidCompanionAnisetteUrl(trimmedUrl))) {
      return const AppleAccountCommandReceipt(
        status: 'REJECTED',
        accepted: false,
        errorCode: 'INVALID_ANISETTE_URL',
      );
    }
    if (trimmedUrl != null &&
        trimmedUrl.isNotEmpty &&
        !isValidCompanionAnisetteUrl(trimmedUrl)) {
      return const AppleAccountCommandReceipt(
        status: 'REJECTED',
        accepted: false,
        errorCode: 'INVALID_ANISETTE_URL',
      );
    }
    Uint8List? appleIdBytes;
    Uint8List? passwordBytes;
    try {
      appleIdBytes = _encodeSecretUtf8(trimmedId);
      passwordBytes = _encodeSecretUtf8(password);
      return await _invokeAppleAccountReceipt('appleAccountBeginSignIn', {
        'appleIdUtf8': appleIdBytes,
        'passwordUtf8': passwordBytes,
        'anisetteMode': mode,
        if (trimmedUrl != null && trimmedUrl.isNotEmpty)
          'companionAnisetteUrl': trimmedUrl,
      });
    } finally {
      _zeroSecretBytes(appleIdBytes);
      _zeroSecretBytes(passwordBytes);
    }
  }

  /// Re-triggers the HSA2 Trusted Device 2FA push challenge for an active sign-in session.
  Future<AppleAccountCommandReceipt> appleAccountTriggerTwoFactor() =>
      _invokeAppleAccountReceipt('appleAccountTriggerTwoFactor');

  /// Submits a 6-digit HSA2 Trusted Device 2FA code; zeroes encoded bytes in `finally`.
  Future<AppleAccountCommandReceipt> appleAccountSubmitTwoFactorCode(
    String code,
  ) async {
    final trimmed = code.trim();
    if (!isValidSixDigitCode(trimmed)) {
      return const AppleAccountCommandReceipt(
        status: 'REJECTED',
        accepted: false,
        errorCode: 'INVALID_TWO_FACTOR_CODE',
      );
    }
    Uint8List? codeBytes;
    try {
      codeBytes = _encodeSecretUtf8(trimmed);
      return await _invokeAppleAccountReceipt(
        'appleAccountSubmitTwoFactorCode',
        {'twoFactorCodeUtf8': codeBytes},
      );
    } finally {
      _zeroSecretBytes(codeBytes);
    }
  }

  /// Requests an SMS verification code for a trusted phone ID.
  Future<AppleAccountCommandReceipt> appleAccountRequestSmsCode(int phoneId) =>
      _invokeAppleAccountReceipt('appleAccountRequestSmsCode', {
        'phoneId': phoneId,
      });

  /// Submits a 6-digit SMS verification code; zeroes encoded bytes in `finally`.
  Future<AppleAccountCommandReceipt> appleAccountSubmitSmsCode({
    required int phoneId,
    required String code,
  }) async {
    final trimmed = code.trim();
    if (!isValidSixDigitCode(trimmed)) {
      return const AppleAccountCommandReceipt(
        status: 'REJECTED',
        accepted: false,
        errorCode: 'INVALID_TWO_FACTOR_CODE',
      );
    }
    Uint8List? codeBytes;
    try {
      codeBytes = _encodeSecretUtf8(trimmed);
      return await _invokeAppleAccountReceipt('appleAccountSubmitSmsCode', {
        'phoneId': phoneId,
        'twoFactorCodeUtf8': codeBytes,
      });
    } finally {
      _zeroSecretBytes(codeBytes);
    }
  }

  /// Immediately cancels any in-flight Apple Account sign-in or 2FA session.
  Future<AppleAccountCommandReceipt> appleAccountCancelSignIn() =>
      _invokeAppleAccountReceipt('appleAccountCancelSignIn');

  /// Signs out of the Companion Apple Account vault, optionally removing accounts from Watch.
  Future<AppleAccountCommandReceipt> appleAccountSignOut({
    bool removeFromWatch = false,
  }) => _invokeAppleAccountReceipt('appleAccountSignOut', {
    'removeFromWatch': removeFromWatch,
  });

  /// Pushes a Companion Apple Account (`iTunesStore` or `AppleAccount`) to Apple Watch.
  /// Zeroes optional one-time raw password bytes in `finally`.
  Future<AppleAccountCommandReceipt> syncWatchAppleAccount({
    required String accountType,
    bool skipInventoryCheck = false,
    String? rawPassword,
    String? pairId,
    String? epoch,
  }) async {
    if (!isValidWatchSyncAccountType(accountType)) {
      return const AppleAccountCommandReceipt(
        status: 'REJECTED',
        accepted: false,
        errorCode: 'INVALID_ACCOUNT_TYPE',
      );
    }
    Uint8List? rawPasswordBytes;
    try {
      if (rawPassword != null && rawPassword.isNotEmpty) {
        rawPasswordBytes = _encodeSecretUtf8(rawPassword);
      }
      return await _invokeAppleAccountReceipt('syncWatchAppleAccount', {
        ..._accountSessionArgs(pairId: pairId, epoch: epoch),
        'accountType': accountType,
        'skipInventoryCheck': skipInventoryCheck,
        'rawPasswordUtf8': ?rawPasswordBytes,
      });
    } finally {
      _zeroSecretBytes(rawPasswordBytes);
    }
  }

  /// Removes a synced Apple Account (`iTunesStore` or `AppleAccount`) from Apple Watch.
  Future<AppleAccountCommandReceipt> deleteWatchAppleAccount({
    required String accountType,
    String? pairId,
    String? epoch,
  }) {
    if (!isValidWatchSyncAccountType(accountType)) {
      return Future.value(
        const AppleAccountCommandReceipt(
          status: 'REJECTED',
          accepted: false,
          errorCode: 'INVALID_ACCOUNT_TYPE',
        ),
      );
    }
    return _invokeAppleAccountReceipt('deleteWatchAppleAccount', {
      ..._accountSessionArgs(pairId: pairId, epoch: epoch),
      'accountType': accountType,
    });
  }

  /// Replies to an active Watch `accountssync` `prompt` with a one-time credential.
  /// Zeroes encoded credential bytes in `finally`.
  Future<AppleAccountCommandReceipt> respondWatchAccountPrompt({
    required String promptIdn,
    required String credential,
    String? pairId,
    String? epoch,
  }) async {
    if (!BridgeCommands._uuidPattern.hasMatch(promptIdn) ||
        credential.isEmpty) {
      return const AppleAccountCommandReceipt(
        status: 'REJECTED',
        accepted: false,
        errorCode: 'INVALID_ARGUMENT',
      );
    }
    Uint8List? credentialBytes;
    try {
      credentialBytes = _encodeSecretUtf8(credential);
      return await _invokeAppleAccountReceipt('respondWatchAccountPrompt', {
        ..._accountSessionArgs(pairId: pairId, epoch: epoch),
        'promptIdn': promptIdn,
        'credentialUtf8': credentialBytes,
      });
    } finally {
      _zeroSecretBytes(credentialBytes);
    }
  }

  /// Cancels an active Watch `accountssync` `prompt`.
  Future<AppleAccountCommandReceipt> cancelWatchAccountPrompt({
    required String promptIdn,
    String? pairId,
    String? epoch,
  }) {
    if (!BridgeCommands._uuidPattern.hasMatch(promptIdn)) {
      return Future.value(
        const AppleAccountCommandReceipt(
          status: 'REJECTED',
          accepted: false,
          errorCode: 'INVALID_PROMPT_ID',
        ),
      );
    }
    return _invokeAppleAccountReceipt('cancelWatchAccountPrompt', {
      ..._accountSessionArgs(pairId: pairId, epoch: epoch),
      'promptIdn': promptIdn,
    });
  }
}
