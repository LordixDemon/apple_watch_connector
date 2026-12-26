part of 'rust_bridge_transport.dart';

extension _RustBridgeTransportAccount on RustBridgeTransport {
  int? _syncAppleAccountSeqFromSnapshot(Map<String, dynamic> snapshot) {
    final rawSeq = snapshot['appleAccountSeq'];
    final seq = rawSeq is int && rawSeq >= 0 ? rawSeq : null;
    if (seq != _appleAccountDomain.lastSeq) {
      _appleAccountDomain.clearCache();
    }
    _appleAccountDomain.lastSeq = seq;
    return seq;
  }

  Map<String, dynamic> _invokeAppleAccountRead() {
    final features = _connection['features'];
    if (features is! Map || features['appleAccount'] != true) {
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

  static String? _encodeUint8ListToBase64(Object? raw) {
    if (raw is! Uint8List || raw.isEmpty) return null;
    final copy = Uint8List.fromList(raw);
    try {
      return base64Encode(copy);
    } finally {
      copy.fillRange(0, copy.length, 0);
    }
  }

  ({Map<String, dynamic>? response, Map<String, dynamic>? request})?
  _handleAppleAccountCommand(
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
          return (
            response: {
              'status': 'UNAVAILABLE',
              'accepted': false,
              'errorCode': 'WATCH_NOT_CONNECTED',
            },
            request: null,
          );
        }
        return (
          response: null,
          request: {
            'method': method,
            if (arguments?['pairId'] is String) 'pairId': arguments!['pairId'],
            if (arguments?['epoch'] is String) 'epoch': arguments!['epoch'],
          },
        );
      case 'appleAccountBeginSignIn':
        if (!_appleAccountFeatureEnabled) {
          return (
            response: {
              'status': 'UNAVAILABLE',
              'accepted': false,
              'errorCode': 'ACCOUNT_UNAVAILABLE',
            },
            request: null,
          );
        }
        final appleIdB64 = _encodeUint8ListToBase64(arguments?['appleIdUtf8']);
        final passwordB64 = _encodeUint8ListToBase64(
          arguments?['passwordUtf8'],
        );
        final mode = normalizeAppleAccountAnisetteMode(
          arguments?['anisetteMode'],
        );
        if (appleIdB64 == null || passwordB64 == null || mode == null) {
          return (
            response: {
              'status': 'REJECTED',
              'accepted': false,
              'errorCode': 'INVALID_ARGUMENT',
            },
            request: null,
          );
        }
        final rawUrl = arguments?['companionAnisetteUrl'];
        String? companionUrl;
        if (rawUrl != null) {
          if (rawUrl is! String || !isValidCompanionAnisetteUrl(rawUrl)) {
            return (
              response: {
                'status': 'REJECTED',
                'accepted': false,
                'errorCode': 'INVALID_ANISETTE_URL',
              },
              request: null,
            );
          }
          companionUrl = rawUrl.trim();
        }
        if (mode == kAnisetteModeCompanionProxied && companionUrl == null) {
          return (
            response: {
              'status': 'REJECTED',
              'accepted': false,
              'errorCode': 'INVALID_ANISETTE_URL',
            },
            request: null,
          );
        }
        _appleAccountDomain.clearCache();
        return (
          response: null,
          request: {
            'method': 'appleAccountBeginSignIn',
            'appleIdB64': appleIdB64,
            'passwordB64': passwordB64,
            'anisetteMode': mode,
            'companionAnisetteUrl': ?companionUrl,
          },
        );
      case 'appleAccountTriggerTwoFactor':
      case 'appleAccountCancelSignIn':
        if (!_appleAccountFeatureEnabled) {
          return (
            response: {
              'status': 'UNAVAILABLE',
              'accepted': false,
              'errorCode': 'ACCOUNT_UNAVAILABLE',
            },
            request: null,
          );
        }
        _appleAccountDomain.clearCache();
        return (response: null, request: {'method': method});
      case 'appleAccountSubmitTwoFactorCode':
        if (!_appleAccountFeatureEnabled) {
          return (
            response: {
              'status': 'UNAVAILABLE',
              'accepted': false,
              'errorCode': 'ACCOUNT_UNAVAILABLE',
            },
            request: null,
          );
        }
        final codeB64 = _encodeUint8ListToBase64(
          arguments?['twoFactorCodeUtf8'],
        );
        if (codeB64 == null) {
          return (
            response: {
              'status': 'REJECTED',
              'accepted': false,
              'errorCode': 'INVALID_TWO_FACTOR_CODE',
            },
            request: null,
          );
        }
        _appleAccountDomain.clearCache();
        return (
          response: null,
          request: {
            'method': 'appleAccountSubmitTwoFactorCode',
            'twoFactorCodeB64': codeB64,
          },
        );
      case 'appleAccountRequestSmsCode':
        if (!_appleAccountFeatureEnabled) {
          return (
            response: {
              'status': 'UNAVAILABLE',
              'accepted': false,
              'errorCode': 'ACCOUNT_UNAVAILABLE',
            },
            request: null,
          );
        }
        final phoneId = arguments?['phoneId'];
        if (phoneId is! int) {
          return (
            response: {
              'status': 'REJECTED',
              'accepted': false,
              'errorCode': 'INVALID_ARGUMENT',
            },
            request: null,
          );
        }
        _appleAccountDomain.clearCache();
        return (
          response: null,
          request: {
            'method': 'appleAccountRequestSmsCode',
            'phoneId': phoneId,
          },
        );
      case 'appleAccountSubmitSmsCode':
        if (!_appleAccountFeatureEnabled) {
          return (
            response: {
              'status': 'UNAVAILABLE',
              'accepted': false,
              'errorCode': 'ACCOUNT_UNAVAILABLE',
            },
            request: null,
          );
        }
        final phoneId = arguments?['phoneId'];
        final codeB64 = _encodeUint8ListToBase64(
          arguments?['twoFactorCodeUtf8'],
        );
        if (phoneId is! int || codeB64 == null) {
          return (
            response: {
              'status': 'REJECTED',
              'accepted': false,
              'errorCode': 'INVALID_ARGUMENT',
            },
            request: null,
          );
        }
        _appleAccountDomain.clearCache();
        return (
          response: null,
          request: {
            'method': 'appleAccountSubmitSmsCode',
            'phoneId': phoneId,
            'twoFactorCodeB64': codeB64,
          },
        );
      case 'appleAccountSignOut':
        if (!_appleAccountFeatureEnabled) {
          return (
            response: {
              'status': 'UNAVAILABLE',
              'accepted': false,
              'errorCode': 'ACCOUNT_UNAVAILABLE',
            },
            request: null,
          );
        }
        _appleAccountDomain.clearCache();
        return (
          response: null,
          request: {
            'method': 'appleAccountSignOut',
            'removeFromWatch': arguments?['removeFromWatch'] == true,
          },
        );
      case 'syncWatchAppleAccount':
        if (!_appleAccountFeatureEnabled || _connection['connected'] != true) {
          return (
            response: {
              'status': 'UNAVAILABLE',
              'accepted': false,
              'errorCode': 'WATCH_NOT_CONNECTED',
            },
            request: null,
          );
        }
        final accountType = arguments?['accountType'];
        if (accountType is! String ||
            !isValidWatchSyncAccountType(accountType)) {
          return (
            response: {
              'status': 'REJECTED',
              'accepted': false,
              'errorCode': 'INVALID_ACCOUNT_TYPE',
            },
            request: null,
          );
        }
        final rawPassword = arguments?['rawPasswordUtf8'];
        String? rawPasswordB64;
        if (rawPassword != null) {
          rawPasswordB64 = _encodeUint8ListToBase64(rawPassword);
          if (rawPasswordB64 == null) {
            return (
              response: {
                'status': 'REJECTED',
                'accepted': false,
                'errorCode': 'INVALID_ARGUMENT',
              },
              request: null,
            );
          }
        }
        return (
          response: null,
          request: {
            'method': 'syncWatchAppleAccount',
            if (arguments?['pairId'] is String) 'pairId': arguments!['pairId'],
            if (arguments?['epoch'] is String) 'epoch': arguments!['epoch'],
            'accountType': accountType,
            'skipInventoryCheck': arguments?['skipInventoryCheck'] == true,
            'rawPasswordB64': ?rawPasswordB64,
          },
        );
      case 'deleteWatchAppleAccount':
        if (!_appleAccountFeatureEnabled || _connection['connected'] != true) {
          return (
            response: {
              'status': 'UNAVAILABLE',
              'accepted': false,
              'errorCode': 'WATCH_NOT_CONNECTED',
            },
            request: null,
          );
        }
        final accountType = arguments?['accountType'];
        if (accountType is! String ||
            !isValidWatchSyncAccountType(accountType)) {
          return (
            response: {
              'status': 'REJECTED',
              'accepted': false,
              'errorCode': 'INVALID_ACCOUNT_TYPE',
            },
            request: null,
          );
        }
        return (
          response: null,
          request: {
            'method': 'deleteWatchAppleAccount',
            if (arguments?['pairId'] is String) 'pairId': arguments!['pairId'],
            if (arguments?['epoch'] is String) 'epoch': arguments!['epoch'],
            'accountType': accountType,
          },
        );
      case 'respondWatchAccountPrompt':
        if (!_appleAccountFeatureEnabled || _connection['connected'] != true) {
          return (
            response: {
              'status': 'UNAVAILABLE',
              'accepted': false,
              'errorCode': 'WATCH_NOT_CONNECTED',
            },
            request: null,
          );
        }
        final promptIdn = arguments?['promptIdn'];
        final credB64 = _encodeUint8ListToBase64(arguments?['credentialUtf8']);
        if (promptIdn is! String ||
            !RustBridgeTransport._uuidPattern.hasMatch(promptIdn) ||
            credB64 == null) {
          return (
            response: {
              'status': 'REJECTED',
              'accepted': false,
              'errorCode': 'INVALID_ARGUMENT',
            },
            request: null,
          );
        }
        return (
          response: null,
          request: {
            'method': 'respondWatchAccountPrompt',
            if (arguments?['pairId'] is String) 'pairId': arguments!['pairId'],
            if (arguments?['epoch'] is String) 'epoch': arguments!['epoch'],
            'promptIdn': promptIdn,
            'credentialB64': credB64,
          },
        );
      case 'cancelWatchAccountPrompt':
        if (!_appleAccountFeatureEnabled || _connection['connected'] != true) {
          return (
            response: {
              'status': 'UNAVAILABLE',
              'accepted': false,
              'errorCode': 'WATCH_NOT_CONNECTED',
            },
            request: null,
          );
        }
        final promptIdn = arguments?['promptIdn'];
        if (promptIdn is! String ||
            !RustBridgeTransport._uuidPattern.hasMatch(promptIdn)) {
          return (
            response: {
              'status': 'REJECTED',
              'accepted': false,
              'errorCode': 'INVALID_PROMPT_ID',
            },
            request: null,
          );
        }
        return (
          response: null,
          request: {
            'method': 'cancelWatchAccountPrompt',
            if (arguments?['pairId'] is String) 'pairId': arguments!['pairId'],
            if (arguments?['epoch'] is String) 'epoch': arguments!['epoch'],
            'promptIdn': promptIdn,
          },
        );
      default:
        return null;
    }
  }

  bool get _appleAccountFeatureEnabled =>
      (_connection['features'] as Map?)?['appleAccount'] == true;
}
