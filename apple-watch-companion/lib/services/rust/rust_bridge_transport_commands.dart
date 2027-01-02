part of 'rust_bridge_transport.dart';

extension _RustBridgeTransportCommands on RustBridgeTransport {
  static final RegExp _pinPattern = RegExp(r'^[0-9]{6}$');
  static final RegExp _sectionIdPattern = RegExp(r'^[A-Za-z0-9._-]{1,256}$');
  static final RegExp _multilineControlCharsPattern = RegExp(
    r'[\x00-\x09\x0b-\x1f\x7f-\x9f]',
  );
  static const Map<String, String> _watchNotificationSettingWireNames = {
    'notificationIndicator': 'NOTIFICATION_INDICATOR',
    'showSummaryWhenLocked': 'NOTIFICATION_SHOW_PREVIEWS',
    'tapToShowFullNotification': 'NOTIFICATION_PRIVACY',
    'coverToMute': 'COVER_TO_MUTE',
  };
  static const String _defaultTestSectionId =
      'dev.applewatchandroid.companion.apple_watch_companion';
  static const String _defaultTestSectionName = 'Watch Companion';
  static const String _defaultTestTitle = 'Test Notification';
  static const String _defaultTestMessage = 'Apple Watch Companion test alert';

  static _TransportCommandResult _statusResponse(String status) =>
      (response: {'status': status}, request: null);

  static List<int>? _parseStrategies(Map<String, dynamic>? arguments) {
    final raw = arguments?['strategies'];
    if (raw is! List) return null;
    final ids = <int>[];
    for (final item in raw) {
      if (item is int && item >= 1 && item <= 4 && !ids.contains(item)) {
        ids.add(item);
      }
    }
    return ids.isEmpty ? null : ids;
  }

  static String? _validatedNotificationField(
    Object? raw, {
    required String defaultValue,
    required int maxChars,
    bool allowNewlines = false,
  }) {
    if (raw == null) return defaultValue;
    if (raw is! String) return null;
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return defaultValue;
    if (trimmed.length > maxChars) return null;
    final forbidden = allowNewlines
        ? _multilineControlCharsPattern
        : kWatchControlCharsPattern;
    if (forbidden.hasMatch(trimmed)) return null;
    return trimmed;
  }

  _TransportCommandResult _handleCoreCommand(
    String method,
    Map<String, dynamic>? arguments,
    _PreRefreshSession preRefresh,
  ) =>
      _handleConnectionAndPairingCommand(method, arguments) ??
      _handleWatchControlAndHealthCommand(method, arguments) ??
      _handleFaceCommand(method, arguments, preRefresh) ??
      _handleNotificationCommand(method, arguments) ??
      _statusResponse('UNSUPPORTED_OPERATION');

  _TransportCommandResult? _handleConnectionAndPairingCommand(
    String method,
    Map<String, dynamic>? arguments,
  ) {
    switch (method) {
      case 'refreshBluetoothAdapters':
      case 'selectBluetoothAdapter':
        if (_connection['adapterSelectionAvailable'] != true) {
          return _statusResponse('UNSUPPORTED_OPERATION');
        }
        if (_connection['adapterSelectionBusy'] == true) {
          return _statusResponse('BUSY');
        }
        if (method == 'selectBluetoothAdapter') {
          final id = arguments?['id'];
          if (id is! String ||
              !(_connection['bluetoothAdapters'] as List).any(
                (a) => a is Map && a['id'] == id,
              )) {
            return _statusResponse('REJECTED');
          }
          return RustBridgeTransport._transportRequest({
            'method': 'selectAdapter',
            'id': id,
          });
        }
        return RustBridgeTransport._transportRequest({
          'method': 'refreshAdapters',
        });
      case 'discoverWatches':
        final strategies = _parseStrategies(arguments);
        return RustBridgeTransport._transportRequest({
          'method': 'scan',
          'strategies': ?strategies,
        });
      case 'requestConnectionPermissions':
        final isResume = _connection['hasPair'] == true;
        final strategies = isResume ? null : _parseStrategies(arguments);
        return RustBridgeTransport._transportRequest({
          'method': isResume ? 'resume' : 'scan',
          'strategies': ?strategies,
        });
      case 'selectDiscoveredWatch':
        final id = _discoveredIds[arguments?['discoveryToken']];
        if (id == null || _connection['setupPhase'] != 'DISCOVERING') {
          return _statusResponse('REJECTED');
        }
        return RustBridgeTransport._transportRequest({
          'method': 'connect',
          'id': id,
        });
      case 'disconnectWatch':
        _clearAllDomainCaches();
        return RustBridgeTransport._transportRequest({'method': 'stop'});
      case 'unpairWatch':
        _clearAllDomainCaches();
        _appleAccountDomain.clearCache();
        return RustBridgeTransport._transportRequest({
          'method': 'unpairWatch',
          if (arguments?['pairId'] is String) 'pairId': arguments!['pairId'],
        });
      case 'beginPairing':
      case 'submitPin':
        if (_connection['pairingAvailable'] != true) {
          return _statusResponse('WATCH_PROTOCOL_UNAVAILABLE');
        }
        if (method == 'submitPin') {
          final pin = arguments?['pin'];
          if (_connection['pinRequired'] != true ||
              pin is! String ||
              !_pinPattern.hasMatch(pin)) {
            return _statusResponse('REJECTED');
          }
          return RustBridgeTransport._transportRequest({
            'method': 'submitPin',
            'pin': pin,
          });
        }
        final strategies = _parseStrategies(arguments);
        return RustBridgeTransport._transportRequest({
          'method': 'pair',
          'mode': 'code',
          'strategies': ?strategies,
        });
      case 'activationResponse':
        final challengeId = arguments?['challengeId'];
        final action = arguments?['action'];
        if (challengeId is! int ||
            challengeId != _connection['activationChallengeId'] ||
            !const {'submit', 'retry', 'cancel'}.contains(action)) {
          return _statusResponse('REJECTED');
        }
        final credentials = arguments?['credentials'];
        return RustBridgeTransport._transportRequest({
          'method': 'activationResponse',
          'challengeId': challengeId,
          'action': action,
          if (credentials is Map) 'credentials': credentials,
        });
      case 'connectWatch':
      case 'resumeSetup':
        if (_connection['hasPair'] != true) {
          return _statusResponse('WATCH_PROTOCOL_UNAVAILABLE');
        }
        return RustBridgeTransport._transportRequest({'method': 'resume'});
      case 'confirmSetup':
        if (_connection['ownerConfirmationAvailable'] != true) {
          return _statusResponse('WATCH_PROTOCOL_UNAVAILABLE');
        }
        if (_connection['hasPair'] != true ||
            _connection['activationConfirmed'] != true) {
          return _statusResponse('REJECTED');
        }
        return RustBridgeTransport._transportRequest({
          'method': 'confirmSetup',
        });
      default:
        return null;
    }
  }

  _TransportCommandResult? _handleWatchControlAndHealthCommand(
    String method,
    Map<String, dynamic>? arguments,
  ) {
    switch (method) {
      case 'querySoftwareUpdate':
      case 'checkSoftwareUpdate':
      case 'resetSoftwareUpdateCheckpoint':
      case 'downloadSoftwareUpdate':
      case 'installSoftwareUpdate':
      case 'acceptSoftwareUpdateTerms':
      case 'readSoftwareUpdateTerms':
        if (_connection['connected'] != true ||
            (_connection['features'] as Map?)?['softwareUpdates'] != true) {
          return _statusResponse('UNAVAILABLE');
        }
        return RustBridgeTransport._transportRequest({
          'method': method,
          ...?arguments,
        });
      case 'refreshWatchState':
        if (_connection['connected'] != true ||
            (_connection['features'] as Map?)?['telemetry'] != true) {
          return _statusResponse('OBSERVED');
        }
        return RustBridgeTransport._transportRequest({
          'method': 'refreshWatchState',
        });
      case 'pullHealth':
      case 'backfillHealthHistory':
      case 'startLiveHeartRate':
      case 'stopLiveHeartRate':
      case 'triggerHeartRateMeasurement':
        if (_connection['connected'] != true ||
            (_connection['features'] as Map?)?['health'] != true) {
          return _statusResponse('UNAVAILABLE');
        }
        return RustBridgeTransport._transportRequest({'method': method});
      case 'setWatchSetting':
        if ((_connection['features'] as Map?)?['watchSettings'] != true ||
            (_connection['connected'] != true &&
                _connection['hasPair'] != true)) {
          return _statusResponse('UNAVAILABLE');
        }
        final rawSetting = arguments?['setting'];
        final setting = rawSetting is String
            ? NativeWatchSetting.fromWireName(rawSetting)
            : null;
        final normalizedValue = setting?.normalizeValue(arguments?['value']);
        if (setting == null || normalizedValue == null) {
          return _statusResponse('REJECTED');
        }
        return RustBridgeTransport._transportRequest({
          'method': 'setWatchSetting',
          'setting': setting.wireName,
          'value': normalizedValue,
        });
      case 'setWeatherCities':
        if ((_connection['features'] as Map?)?['watchSettings'] != true ||
            _connection['connected'] != true) {
          return _statusResponse('UNAVAILABLE');
        }
        final citiesJson = arguments?['cities'];
        if (citiesJson is! String ||
            WeatherCity.decodeStrictList(citiesJson) == null) {
          return _statusResponse('REJECTED');
        }
        return RustBridgeTransport._transportRequest({
          'method': 'setWeatherCities',
          'cities': citiesJson,
        });
      case 'pingWatch':
        if (_connection['connected'] != true) {
          return _statusResponse('UNAVAILABLE');
        }
        return RustBridgeTransport._transportRequest({'method': 'pingWatch'});
      case 'rebootWatch':
      case 'listWatchSysdiagnose':
      case 'collectWatchSysdiagnose':
        if (_connection['connected'] != true) {
          return _statusResponse('UNAVAILABLE');
        }
        return RustBridgeTransport._transportRequest({
          'method': method,
          if (arguments?['pairId'] is String) 'pairId': arguments!['pairId'],
          if (arguments?['epoch'] is String) 'epoch': arguments!['epoch'],
        });
      default:
        return null;
    }
  }

  _TransportCommandResult? _handleFaceCommand(
    String method,
    Map<String, dynamic>? arguments,
    _PreRefreshSession preRefresh,
  ) {
    switch (method) {
      case 'refreshFaceCollection':
      case 'setActiveFace':
      case 'addNativeFace':
        final archive = arguments?['archive'];
        if (method == 'addNativeFace' &&
            (archive is! Uint8List ||
                archive.isEmpty ||
                archive.length > 128 * 1024)) {
          return _statusResponse('REJECTED');
        }
        if (method == 'setActiveFace') {
          final faceId = arguments?['faceId'];
          if (faceId is! String || !kWatchLowerUuidPattern.hasMatch(faceId)) {
            return _statusResponse('REJECTED');
          }
        }
        final session = _resolveConnectedDomainSession(
          arguments,
          featureKey: 'faceSelection',
          epochKey: 'faceCollectionEpoch',
          preRefresh: preRefresh,
          preRefreshEpoch: preRefresh.faceEpoch,
          checkPreRefresh: true,
          allowFreshConnect: method == 'refreshFaceCollection',
        );
        if (session == null) {
          return _statusResponse('UNAVAILABLE');
        }
        return RustBridgeTransport._transportRequest({
          'method': method,
          'pairId': session.pair,
          'epoch': session.epoch,
          if (method == 'addNativeFace')
            'archive': base64Encode(archive as Uint8List),
          if (method == 'setActiveFace') 'faceId': arguments!['faceId'],
        });
      default:
        return null;
    }
  }

  _TransportCommandResult? _handleNotificationCommand(
    String method,
    Map<String, dynamic>? arguments,
  ) {
    switch (method) {
      case 'setNotificationRelay':
        if (arguments?['mode'] != 'watchNotificationSetting') {
          // Android NotificationListenerService forwarding modes are Android-only.
          return _statusResponse('UNSUPPORTED_OPERATION');
        }
        if ((_connection['features'] as Map?)?['watchSettings'] != true ||
            (_connection['connected'] != true &&
                _connection['hasPair'] != true)) {
          return _statusResponse('UNAVAILABLE');
        }
        final wireSetting =
            _watchNotificationSettingWireNames[arguments?['setting']];
        final rawEnabled = arguments?['enabled'] ?? arguments?['value'];
        if (wireSetting == null || rawEnabled is! bool) {
          return _statusResponse('REJECTED');
        }
        return RustBridgeTransport._transportRequest({
          'method': 'setWatchSetting',
          'setting': wireSetting,
          'value': rawEnabled,
        });
      case 'notificationDiagnostics':
        if (!_watchNotificationsAvailable) {
          return _statusResponse('UNSUPPORTED_OPERATION');
        }
        return RustBridgeTransport._transportRequest({
          'method': 'notificationDiagnostics',
        });
      case 'sendNotification':
        if (!_watchNotificationsAvailable) {
          return _statusResponse('UNSUPPORTED_OPERATION');
        }
        if (_connection['connected'] != true) {
          return _statusResponse('UNAVAILABLE');
        }
        final sectionId = _validatedNotificationField(
          arguments?['sectionId'],
          defaultValue: _defaultTestSectionId,
          maxChars: 256,
        );
        final sectionDisplayName = _validatedNotificationField(
          arguments?['sectionDisplayName'],
          defaultValue: _defaultTestSectionName,
          maxChars: 256,
        );
        final title = _validatedNotificationField(
          arguments?['title'],
          defaultValue: _defaultTestTitle,
          maxChars: 512,
        );
        final message = _validatedNotificationField(
          arguments?['message'],
          defaultValue: _defaultTestMessage,
          maxChars: 2048,
          allowNewlines: true,
        );
        if (sectionId == null ||
            !_sectionIdPattern.hasMatch(sectionId) ||
            sectionDisplayName == null ||
            title == null ||
            message == null) {
          return _statusResponse('REJECTED');
        }
        return RustBridgeTransport._transportRequest({
          'method': 'sendNotification',
          'title': title,
          'message': message,
          'sectionId': sectionId,
          'sectionDisplayName': sectionDisplayName,
        });
      case 'listNotificationApps':
      case 'getNotificationAppIcons':
      case 'retryPendingNotifications':
      case 'requestNotificationAccess':
        // Android NotificationListenerService & app-icon catalog are Android-only.
        return _statusResponse('UNSUPPORTED_OPERATION');
      default:
        return null;
    }
  }
}
