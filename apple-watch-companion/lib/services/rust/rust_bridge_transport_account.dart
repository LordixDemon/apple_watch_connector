part of 'rust_bridge_transport.dart';

extension _RustBridgeTransportAccount on RustBridgeTransport {
  bool get _appleAccountFeatureEnabled =>
      (_connection['features'] as Map?)?['appleAccount'] == true;

  Map<String, dynamic> _optionalAccountSessionArgs(
    Map<String, dynamic>? arguments,
  ) => {
    if (arguments?['pairId'] is String) 'pairId': arguments!['pairId'],
    if (arguments?['epoch'] is String) 'epoch': arguments!['epoch'],
  };

  Map<String, dynamic> _invokeAppleAccountRead() {
    if (!_appleAccountFeatureEnabled) {
      return {'status': 'UNAVAILABLE'};
    }
    final seq = _appleAccountDomain.lastSeq;
    final cacheKey = seq != null ? ('appleAccount', null, seq, true) : null;
    if (cacheKey != null &&
        _appleAccountDomain._cacheKey == cacheKey &&
        _appleAccountDomain._cachedResponse != null) {
      return _appleAccountDomain._cachedResponse!;
    }
    try {
      final result = _api.command({'method': 'getAppleAccountState'});
      if (result['status'] == 'OK') {
        final resSeq = result['appleAccountSeq'] is int
            ? result['appleAccountSeq'] as int
            : seq;
        if (resSeq != null && result['appleAccount'] != null) {
          _appleAccountDomain._cacheKey = ('appleAccount', null, resSeq, true);
          _appleAccountDomain._cachedResponse = result;
        } else {
          _appleAccountDomain.clearCache();
        }
      }
      return result;
    } catch (error) {
      return _handleCoreCommandFailure(error);
    }
  }

  _TransportCommandResult? _handleAppleAccountCommand(
    String method,
    Map<String, dynamic>? arguments,
  ) {
    switch (method) {
      case 'getAppleAccountState':
        return (response: _invokeAppleAccountRead(), request: null);
      case 'getWatchAccounts':
        return (
          response: _invokeSeqCachedRead(
            method: 'getWatchAccounts',
            featureKey: 'appleAccount',
            prefix: 'watchAccounts',
            domain: _watchAccountsDomain,
            requirePairOrConnected: false,
          ),
          request: null,
        );
      case 'getWatchAccountSync':
        return (
          response: _invokeSeqCachedRead(
            method: 'getWatchAccountSync',
            featureKey: 'appleAccount',
            prefix: 'watchAccountSync',
            domain: _watchAccountSyncDomain,
            requirePairOrConnected: false,
          ),
          request: null,
        );
      case 'refreshWatchAccounts':
      case 'refreshWatchAnisette':
        if (!_appleAccountFeatureEnabled || _connection['connected'] != true) {
          return RustBridgeTransport._transportUnavailable(
            errorCode: 'WATCH_NOT_CONNECTED',
          );
        }
        return RustBridgeTransport._transportRequest({
          'method': method,
          ..._optionalAccountSessionArgs(arguments),
        });
      case 'appleAccountBeginSignIn':
        if (!_appleAccountFeatureEnabled) {
          return RustBridgeTransport._transportUnavailable(
            errorCode: 'ACCOUNT_UNAVAILABLE',
          );
        }
        final appleIdB64 = RustBridgeTransport._encodeBytesBase64Zeroized(
          arguments?['appleIdUtf8'],
        );
        final passwordB64 = RustBridgeTransport._encodeBytesBase64Zeroized(
          arguments?['passwordUtf8'],
        );
        final mode = normalizeAppleAccountAnisetteMode(
          arguments?['anisetteMode'],
        );
        if (appleIdB64 == null || passwordB64 == null || mode == null) {
          return RustBridgeTransport._transportRejected(
            errorCode: 'INVALID_ARGUMENT',
          );
        }
        final rawUrl = arguments?['companionAnisetteUrl'];
        String? companionUrl;
        if (rawUrl != null) {
          if (rawUrl is! String || !isValidCompanionAnisetteUrl(rawUrl)) {
            return RustBridgeTransport._transportRejected(
              errorCode: 'INVALID_ANISETTE_URL',
            );
          }
          companionUrl = rawUrl.trim();
        }
        if (mode == kAnisetteModeCompanionProxied && companionUrl == null) {
          return RustBridgeTransport._transportRejected(
            errorCode: 'INVALID_ANISETTE_URL',
          );
        }
        _appleAccountDomain.clearCache();
        return RustBridgeTransport._transportRequest({
          'method': 'appleAccountBeginSignIn',
          'appleIdB64': appleIdB64,
          'passwordB64': passwordB64,
          'anisetteMode': mode,
          'companionAnisetteUrl': ?companionUrl,
        });
      case 'appleAccountTriggerTwoFactor':
      case 'appleAccountCancelSignIn':
        if (!_appleAccountFeatureEnabled) {
          return RustBridgeTransport._transportUnavailable(
            errorCode: 'ACCOUNT_UNAVAILABLE',
          );
        }
        _appleAccountDomain.clearCache();
        return RustBridgeTransport._transportRequest({'method': method});
      case 'appleAccountSubmitTwoFactorCode':
        if (!_appleAccountFeatureEnabled) {
          return RustBridgeTransport._transportUnavailable(
            errorCode: 'ACCOUNT_UNAVAILABLE',
          );
        }
        final codeB64 = RustBridgeTransport._encodeBytesBase64Zeroized(
          arguments?['twoFactorCodeUtf8'],
        );
        if (codeB64 == null) {
          return RustBridgeTransport._transportRejected(
            errorCode: 'INVALID_TWO_FACTOR_CODE',
          );
        }
        _appleAccountDomain.clearCache();
        return RustBridgeTransport._transportRequest({
          'method': 'appleAccountSubmitTwoFactorCode',
          'twoFactorCodeB64': codeB64,
        });
      case 'appleAccountRequestSmsCode':
        if (!_appleAccountFeatureEnabled) {
          return RustBridgeTransport._transportUnavailable(
            errorCode: 'ACCOUNT_UNAVAILABLE',
          );
        }
        final phoneId = arguments?['phoneId'];
        if (phoneId is! int) {
          return RustBridgeTransport._transportRejected(
            errorCode: 'INVALID_ARGUMENT',
          );
        }
        _appleAccountDomain.clearCache();
        return RustBridgeTransport._transportRequest({
          'method': 'appleAccountRequestSmsCode',
          'phoneId': phoneId,
        });
      case 'appleAccountSubmitSmsCode':
        if (!_appleAccountFeatureEnabled) {
          return RustBridgeTransport._transportUnavailable(
            errorCode: 'ACCOUNT_UNAVAILABLE',
          );
        }
        final phoneId = arguments?['phoneId'];
        final codeB64 = RustBridgeTransport._encodeBytesBase64Zeroized(
          arguments?['twoFactorCodeUtf8'],
        );
        if (phoneId is! int || codeB64 == null) {
          return RustBridgeTransport._transportRejected(
            errorCode: 'INVALID_ARGUMENT',
          );
        }
        _appleAccountDomain.clearCache();
        return RustBridgeTransport._transportRequest({
          'method': 'appleAccountSubmitSmsCode',
          'phoneId': phoneId,
          'twoFactorCodeB64': codeB64,
        });
      case 'appleAccountSignOut':
        if (!_appleAccountFeatureEnabled) {
          return RustBridgeTransport._transportUnavailable(
            errorCode: 'ACCOUNT_UNAVAILABLE',
          );
        }
        _appleAccountDomain.clearCache();
        return RustBridgeTransport._transportRequest({
          'method': 'appleAccountSignOut',
          'removeFromWatch': arguments?['removeFromWatch'] == true,
        });
      case 'syncWatchAppleAccount':
        if (!_appleAccountFeatureEnabled || _connection['connected'] != true) {
          return RustBridgeTransport._transportUnavailable(
            errorCode: 'WATCH_NOT_CONNECTED',
          );
        }
        final accountType = arguments?['accountType'];
        if (accountType is! String ||
            !isValidWatchSyncAccountType(accountType)) {
          return RustBridgeTransport._transportRejected(
            errorCode: 'INVALID_ACCOUNT_TYPE',
          );
        }
        final rawPassword = arguments?['rawPasswordUtf8'];
        String? rawPasswordB64;
        if (rawPassword != null) {
          rawPasswordB64 = RustBridgeTransport._encodeBytesBase64Zeroized(
            rawPassword,
          );
          if (rawPasswordB64 == null) {
            return RustBridgeTransport._transportRejected(
              errorCode: 'INVALID_ARGUMENT',
            );
          }
        }
        return RustBridgeTransport._transportRequest({
          'method': 'syncWatchAppleAccount',
          ..._optionalAccountSessionArgs(arguments),
          'accountType': accountType,
          'skipInventoryCheck': arguments?['skipInventoryCheck'] == true,
          'rawPasswordB64': ?rawPasswordB64,
        });
      case 'deleteWatchAppleAccount':
        if (!_appleAccountFeatureEnabled || _connection['connected'] != true) {
          return RustBridgeTransport._transportUnavailable(
            errorCode: 'WATCH_NOT_CONNECTED',
          );
        }
        final accountType = arguments?['accountType'];
        if (accountType is! String ||
            !isValidWatchSyncAccountType(accountType)) {
          return RustBridgeTransport._transportRejected(
            errorCode: 'INVALID_ACCOUNT_TYPE',
          );
        }
        return RustBridgeTransport._transportRequest({
          'method': 'deleteWatchAppleAccount',
          ..._optionalAccountSessionArgs(arguments),
          'accountType': accountType,
        });
      case 'respondWatchAccountPrompt':
        if (!_appleAccountFeatureEnabled || _connection['connected'] != true) {
          return RustBridgeTransport._transportUnavailable(
            errorCode: 'WATCH_NOT_CONNECTED',
          );
        }
        final promptIdn = arguments?['promptIdn'];
        final credB64 = RustBridgeTransport._encodeBytesBase64Zeroized(
          arguments?['credentialUtf8'],
        );
        if (promptIdn is! String ||
            !RustBridgeTransport._uuidPattern.hasMatch(promptIdn) ||
            credB64 == null) {
          return RustBridgeTransport._transportRejected(
            errorCode: 'INVALID_ARGUMENT',
          );
        }
        return RustBridgeTransport._transportRequest({
          'method': 'respondWatchAccountPrompt',
          ..._optionalAccountSessionArgs(arguments),
          'promptIdn': promptIdn,
          'credentialB64': credB64,
        });
      case 'cancelWatchAccountPrompt':
        if (!_appleAccountFeatureEnabled || _connection['connected'] != true) {
          return RustBridgeTransport._transportUnavailable(
            errorCode: 'WATCH_NOT_CONNECTED',
          );
        }
        final promptIdn = arguments?['promptIdn'];
        if (promptIdn is! String ||
            !RustBridgeTransport._uuidPattern.hasMatch(promptIdn)) {
          return RustBridgeTransport._transportRejected(
            errorCode: 'INVALID_PROMPT_ID',
          );
        }
        return RustBridgeTransport._transportRequest({
          'method': 'cancelWatchAccountPrompt',
          ..._optionalAccountSessionArgs(arguments),
          'promptIdn': promptIdn,
        });
      default:
        return null;
    }
  }
}
