part of 'bridge_commands.dart';

extension _BridgeNotificationCommandImpl on BridgeCommands {
  Future<bool> _requestNotificationAccessImpl() =>
      _invokeExpectedStatus('requestNotificationAccess', 'OPENED');

  Future<String> _setNotificationRelayImpl(
    bool enabled, {
    String? packageName,
    String? mode,
  }) => _invokeReceiptStatus('setNotificationRelay', {
    'value': enabled,
    'packageName': ?packageName,
    'mode': ?mode,
  });

  Future<String> _setNotificationScreenOnModeImpl(
    NotificationScreenOnMode mode,
  ) => _invokeReceiptStatus('setNotificationRelay', {
    'mode': 'screenOnMode',
    'screenOnMode': mode.code,
  });

  Future<String> _setNotificationMirrorDndImpl(bool enabled) =>
      _invokeReceiptStatus('setNotificationRelay', {
        'mode': 'mirrorDnd',
        'enabled': enabled,
        'value': enabled,
      });

  Future<String> _setWatchNotificationSettingImpl(
    String setting,
    bool enabled,
  ) => _invokeReceiptStatus('setNotificationRelay', {
    'mode': 'watchNotificationSetting',
    'setting': setting,
    'enabled': enabled,
    'value': enabled,
  });

  Future<String> _setNotificationAppConfigImpl({
    required String packageName,
    int? alertLevel,
    int? grouping,
    bool? soundEnabled,
  }) {
    if (alertLevel == null && grouping == null && soundEnabled == null) {
      return Future.value('REJECTED');
    }
    return _invokeReceiptStatus('setNotificationRelay', {
      'mode': 'appConfig',
      'packageName': packageName,
      'alertLevel': ?alertLevel,
      'grouping': ?grouping,
      'soundEnabled': ?soundEnabled,
    });
  }

  Future<String> _setBulkNotificationAppsImpl({
    required bool enabled,
    List<String>? packages,
  }) => _invokeReceiptStatus('setNotificationRelay', {
    'mode': 'bulkApps',
    'enabled': enabled,
    'value': enabled,
    'packages': ?packages,
  });

  Future<NotificationAppCatalog?> _listNotificationAppsImpl() =>
      _invokeDomainRead(
        'listNotificationApps',
        NotificationAppCatalog.fromBridge,
      );

  Future<({Map<String, Uint8List> icons, bool capped, bool ok})>
  _getNotificationAppIconsImpl(List<String> packages) async {
    if (packages.isEmpty) {
      return (icons: const <String, Uint8List>{}, capped: false, ok: true);
    }
    final batch = packages.length > 32 ? packages.sublist(0, 32) : packages;
    try {
      final response = await invokeBridgeMethod('getNotificationAppIcons', {
        'packages': List<String>.of(batch),
      });
      if (response is! Map || response['status'] != 'OK') {
        return (icons: const <String, Uint8List>{}, capped: false, ok: false);
      }
      final rawIcons = response['icons'];
      final icons = <String, Uint8List>{};
      if (rawIcons is Map) {
        for (final entry in rawIcons.entries) {
          final key = entry.key;
          final value = entry.value;
          if (key is String &&
              value is Uint8List &&
              value.isNotEmpty &&
              value.length <= 8192) {
            icons[key] = value;
          }
        }
      }
      return (
        icons: Map<String, Uint8List>.unmodifiable(icons),
        capped: response['capped'] == true,
        ok: true,
      );
    } on MissingPluginException {
      return (icons: const <String, Uint8List>{}, capped: false, ok: false);
    } on PlatformException {
      return (icons: const <String, Uint8List>{}, capped: false, ok: false);
    }
  }

  Future<NotificationDiagnosticsSnapshot?> _loadNotificationDiagnosticsImpl() =>
      _invokeDomainRead(
        'notificationDiagnostics',
        NotificationDiagnosticsSnapshot.fromBridge,
      );

  Future<String> _retryPendingNotificationsImpl() =>
      _invokeReceiptStatus('retryPendingNotifications');

  Future<({String status, String? requestId})> _queueNotificationTestImpl(
    String? title,
    String? message, {
    String? sectionDisplayName,
    String? sectionId,
  }) async {
    final trimmedTitle = title?.trim();
    final trimmedMessage = message?.trim();
    try {
      final receipt = await invokeBridgeMethod('sendNotification', {
        if (trimmedTitle != null && trimmedTitle.isNotEmpty)
          'title': trimmedTitle,
        if (trimmedMessage != null && trimmedMessage.isNotEmpty)
          'message': trimmedMessage,
        'sectionDisplayName': sectionDisplayName ?? 'Watch Companion',
        'sectionId':
            sectionId ??
            'dev.applewatchandroid.companion.apple_watch_companion',
      });
      final status = receipt is Map ? receipt['status'] : null;
      final id = _readNativeRequestId(receipt);
      if (status is String) {
        return (
          status: status == 'QUEUED' && id == null ? 'UNKNOWN' : status,
          requestId: id,
        );
      }
    } on MissingPluginException {
      return (status: 'UNAVAILABLE', requestId: null);
    } on PlatformException {
      return (status: 'UNAVAILABLE', requestId: null);
    }
    return (status: 'UNKNOWN', requestId: null);
  }

  Future<bool> _sendNotificationTestImpl(
    String title,
    String message, {
    String? sectionDisplayName,
    String? sectionId,
  }) async =>
      (await queueNotificationTest(
        title,
        message,
        sectionDisplayName: sectionDisplayName,
        sectionId: sectionId,
      )).status ==
      'QUEUED';

  Future<bool> _triggerIncomingCallImpl(
    String callerName,
    String callerNumber, {
    bool isVideo = false,
  }) => _invokeConfirmed('triggerCall', {
    'callerName': callerName,
    'callerNumber': callerNumber,
    'isVideo': isVideo,
  });

  Future<void> _handleCallActionImpl(String callId, int action) async {
    await _invokeConfirmed('callAction', {'callId': callId, 'action': action});
  }
}
