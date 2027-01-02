import 'package:flutter/foundation.dart';

/// Implemented service groups, declared by the backend independently of connection readiness.
final class WatchFeatures {
  final bool known;
  final Set<String> _available;
  const WatchFeatures.unknown() : known = false, _available = const {};
  WatchFeatures.fromMap(Map? value)
    : known = value != null,
      _available = Set.unmodifiable(
        value?.entries
                .where((e) => e.value == true)
                .map((e) => e.key.toString()) ??
            const <String>[],
      );

  bool supports(String feature) => _available.contains(feature);
  bool get nativeFaces => supports('nativeFaces');
  bool get watchSettings => supports('watchSettings');
  bool get telemetry => supports('telemetry');
  bool get phoneFind => supports('phoneFind');
  bool get notifications => supports('notificationRelay');
  bool get watchNotifications => supports('watchNotifications');
  bool get softwareUpdates => supports('softwareUpdates');
  bool get health => supports('health');
  bool get appManagement => supports('appManagement');
  bool get appStorage => supports('appStorage');
  bool get appLayout => supports('appLayout');
  bool get appInstaller => supports('appInstaller');
  bool get watchConnectivity => supports('watchConnectivity');
  bool get appleAccount => supports('appleAccount');
  bool get watchWallet => supports('watchWallet');
  bool get phoneServices => supports('phoneServices');
  bool get watchUnlock => supports('watchUnlock');

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchFeatures &&
          known == other.known &&
          setEquals(_available, other._available);

  @override
  int get hashCode => Object.hash(known, Object.hashAllUnordered(_available));

  bool supportsCommand(String method, [Map<String, dynamic>? arguments]) {
    if (!known) return true;
    if ((method == 'refreshFaceCollection' ||
            method == 'setActiveFace' ||
            method == 'addNativeFace') &&
        supports('faceSelection')) {
      return true;
    }
    if (method == 'setNotificationRelay' &&
        arguments?['mode'] == 'watchNotificationSetting') {
      return supports('notificationRelay') || supports('watchSettings');
    }
    if (method == 'sendNotification' || method == 'notificationDiagnostics') {
      return supports('notificationRelay') || supports('watchNotifications');
    }
    final feature = featureForCommand(method);
    return feature == null || supports(feature);
  }

  static String? featureForCommand(String method) => switch (method) {
    'setActiveFace' ||
    'duplicateNativeFace' ||
    'removeNativeFace' ||
    'reorderNativeFaces' ||
    'updateNativeFace' ||
    'addNativeFace' ||
    'exportNativeFace' ||
    'beginNativeFaceImport' ||
    'appendNativeFaceImport' ||
    'finishNativeFaceImport' ||
    'cancelNativeFaceImport' ||
    'refreshFaceCollection' ||
    'setNativePigmentVisibility' ||
    'setNativeMonogram' => 'nativeFaces',
    'setWatchSetting' || 'setWeatherCities' => 'watchSettings',
    'refreshWatchState' => 'telemetry',
    'pullHealth' ||
    'backfillHealthHistory' ||
    'startLiveHeartRate' ||
    'stopLiveHeartRate' ||
    'triggerHeartRateMeasurement' => 'health',
    'querySoftwareUpdate' ||
    'checkSoftwareUpdate' ||
    'resetSoftwareUpdateCheckpoint' ||
    'downloadSoftwareUpdate' ||
    'installSoftwareUpdate' ||
    'acceptSoftwareUpdateTerms' ||
    'readSoftwareUpdateTerms' => 'softwareUpdates',
    'getWatchApps' ||
    'refreshWatchApps' ||
    'uninstallWatchApp' ||
    'installSystemWatchApp' => 'appManagement',
    'getWatchStorage' ||
    'refreshWatchStorage' ||
    'purgeWatchStorageCache' => 'appStorage',
    'getWatchAppPreferences' || 'updateWatchAppPreferences' => 'appLayout',
    'beginWatchAppUpload' ||
    'appendWatchAppUpload' ||
    'finishWatchAppUpload' ||
    'cancelWatchAppUpload' ||
    'installWatchAppFromPath' ||
    'cancelWatchAppInstall' ||
    'getWatchAppInstallState' ||
    'getWatchProfiles' ||
    'refreshWatchProfiles' ||
    'installWatchProfile' ||
    'removeWatchProfile' => 'appInstaller',
    'getWatchConnectivityState' ||
    'approveWatchConnectivityPlugin' ||
    'revokeWatchConnectivityPlugin' ||
    'rotateWatchConnectivityToken' => 'watchConnectivity',
    'getAppleAccountState' ||
    'getWatchAccounts' ||
    'getWatchAccountSync' ||
    'refreshWatchAccounts' ||
    'refreshWatchAnisette' ||
    'appleAccountBeginSignIn' ||
    'appleAccountTriggerTwoFactor' ||
    'appleAccountSubmitTwoFactorCode' ||
    'appleAccountRequestSmsCode' ||
    'appleAccountSubmitSmsCode' ||
    'appleAccountCancelSignIn' ||
    'appleAccountSignOut' ||
    'syncWatchAppleAccount' ||
    'deleteWatchAppleAccount' ||
    'respondWatchAccountPrompt' ||
    'cancelWatchAccountPrompt' => 'appleAccount',
    'getWatchWalletState' ||
    'refreshWatchWallet' ||
    'stageWatchWalletPassFromPath' ||
    'beginWatchWalletPassUpload' ||
    'appendWatchWalletPassUpload' ||
    'finishWatchWalletPassUpload' ||
    'cancelWatchWalletPassUpload' ||
    'removeWatchWalletPass' ||
    'getWatchReadinessState' ||
    'refreshWatchReadiness' => 'watchWallet',
    'pingWatch' ||
    'rebootWatch' ||
    'listWatchSysdiagnose' ||
    'collectWatchSysdiagnose' ||
    'clockTimerAction' ||
    'clockAlarmAction' => null,
    'stopPhonePing' || 'requestPhoneFlashPermission' => 'phoneFind',
    'sendNotification' ||
    'setNotificationRelay' ||
    'listNotificationApps' ||
    'getNotificationAppIcons' ||
    'notificationDiagnostics' ||
    'retryPendingNotifications' ||
    'requestNotificationAccess' => 'notificationRelay',
    'getCallsStatus' ||
    'setCallsEnabled' ||
    'getContactsStatus' ||
    'setContactsEnabled' ||
    'syncContacts' ||
    'getCalendarStatus' ||
    'setCalendarEnabled' ||
    'syncCalendar' ||
    'requestCalendarPermission' ||
    'requestContactsPermission' ||
    'getCallHistoryStatus' ||
    'setCallHistoryEnabled' ||
    'syncCallHistory' ||
    'requestCallHistoryPermission' ||
    'getSmsStatus' ||
    'setSmsSyncEnabled' ||
    'setSmsSendEnabled' ||
    'setSmsReceivingNumber' ||
    'syncSms' ||
    'requestSmsPermission' ||
    'requestSmsSendPermission' ||
    'requestCallPhonePermission' => 'phoneServices',
    'openWatchUnlockSettings' ||
    'getWatchUnlockStatus' ||
    'disableWatchUnlock' ||
    'startUnlockWatchWithPhone' ||
    'stopUnlockWatchWithPhone' ||
    'setUnlockWatchWhenWorn' => 'watchUnlock',
    _ => null,
  };
}
