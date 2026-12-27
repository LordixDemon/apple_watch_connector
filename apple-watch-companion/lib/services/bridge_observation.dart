import 'package:flutter/foundation.dart';
import '../models/native_face_collection.dart';
import '../models/native_watch_settings.dart';
import '../models/native_pigment_preferences.dart';
import '../models/native_monogram_preferences.dart';
import '../models/native_monogram_mirror.dart';
import '../models/native_pigment_mirror.dart';
import '../models/phone_find_state.dart';
import '../models/watch_app_catalog.dart';
import '../models/watch_app_install.dart';
import '../models/watch_app_preferences.dart';
import '../models/watch_apple_account.dart';
import '../models/watch_connectivity.dart';
import '../models/watch_device.dart';
import '../models/watch_features.dart';
import '../models/watch_storage.dart';
import '../models/watch_wallet.dart';
import '../models/watch_telemetry.dart';
import '../models/watch_connection_state.dart';
import '../models/watch_model_catalog.dart';
import '../models/notification_relay_state.dart';
import '../models/software_update_state.dart';
import '../models/sleep_summary.dart';
import '../models/health_dashboard.dart';

typedef HealthSharingState = ({
  bool connectAvailable,
  bool connectEnabled,
  bool needsPermissions,
  int grantedPermissions,
  int totalPermissions,
  String connectStatus,
  String? historyStatus,
});

const unavailableHealthSharing = (
  connectAvailable: false,
  connectEnabled: false,
  needsPermissions: false,
  grantedPermissions: 0,
  totalPermissions: 0,
  connectStatus: '',
  historyStatus: null,
);

int _nonNegativeInt(Object? value) {
  if (value is num) {
    final v = value.toInt();
    return v > 0 ? v : 0;
  }
  return 0;
}

String _deviceHardwareProperty(Map data, String key) {
  final raw = data[key];
  if (raw is! String) return '—';
  final trimmed = raw.trim();
  if (trimmed.isEmpty || trimmed.length > 64) return '—';
  for (var i = 0; i < trimmed.length; i++) {
    final unit = trimmed.codeUnitAt(i);
    if (unit < 0x20 || unit > 0x7E) return '—';
  }
  return trimmed;
}

/// Sanitized Watch sysdiagnose archive inventory observed from Bridge or Rust.
final class WatchSysdiagnoseInventory {
  static const int maxArchives = 64;
  static const int maxFilenameChars = 200;
  static const int _maxEpochMs = 8640000000000000;

  final int? observedAt;
  final int? entryCount;
  final List<String> archives;

  const WatchSysdiagnoseInventory({
    this.observedAt,
    this.entryCount,
    this.archives = const [],
  });

  bool get observed => observedAt != null;

  static bool isSafeFilename(String value) {
    if (value.isEmpty || value.length > maxFilenameChars) return false;
    if (value == '.' ||
        value.contains('..') ||
        value.contains('/') ||
        value.contains(r'\')) {
      return false;
    }
    for (var i = 0; i < value.length; i++) {
      final unit = value.codeUnitAt(i);
      if (unit < 0x21 || unit > 0x7E) return false;
    }
    return true;
  }

  factory WatchSysdiagnoseInventory.fromBridge(Map data) {
    if (data['connected'] != true) {
      return const WatchSysdiagnoseInventory();
    }
    final rawObservedAt = data['sysdiagnoseObservedAt'];
    if (rawObservedAt is! int ||
        rawObservedAt < 0 ||
        rawObservedAt > _maxEpochMs) {
      return const WatchSysdiagnoseInventory();
    }
    final rawCount = data['sysdiagnoseEntryCount'];
    final int? count = rawCount is int && rawCount >= 0 ? rawCount : null;
    final rawArchives = data['sysdiagnoseArchives'];
    final safeArchives = <String>[];
    if (rawArchives is List) {
      for (final item in rawArchives) {
        if (safeArchives.length >= maxArchives) break;
        if (item is String &&
            isSafeFilename(item) &&
            !safeArchives.contains(item)) {
          safeArchives.add(item);
        }
      }
    }
    return WatchSysdiagnoseInventory(
      observedAt: rawObservedAt,
      entryCount: count ?? safeArchives.length,
      archives: List<String>.unmodifiable(safeArchives),
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchSysdiagnoseInventory &&
          observedAt == other.observedAt &&
          entryCount == other.entryCount &&
          listEquals(archives, other.archives);

  @override
  int get hashCode =>
      Object.hash(observedAt, entryCount, Object.hashAll(archives));
}

/// One connection publication decoded before any of its projections are emitted.
final class BridgeObservation {
  final WatchDevice device;
  final NativeFaceCollection faces;
  final NativeWatchSettings settings;
  final NativePigmentPreferences pigments;
  final NativePigmentMirror? pigmentMirror;
  final NativeMonogramPreferences monogram;
  final NativeMonogramMirror? monogramMirror;
  final PhoneFindState phoneFind;
  final NotificationRelayState notifications;
  final SoftwareUpdateState softwareUpdate;
  final SleepSummary? sleep;
  final HealthDashboard? healthDashboard;
  final LiveHeartRateState liveHeartRate;
  final String? rawHealthDashboardJson;
  final HealthSharingState healthSharing;
  final WatchFeatures features;
  final bool hasPair;
  final WatchSysdiagnoseInventory sysdiagnose;
  final WatchAppsMetadata watchApps;
  final WatchStorageMetadata watchStorage;
  final WatchAppPreferencesMetadata watchAppPrefs;
  final WatchAppInstallMetadata watchAppInstall;
  final WatchProfilesMetadata watchProfiles;
  final WatchConnectivityMetadata watchConnectivity;
  final WatchAppleAccountMetadata watchAppleAccount;
  final WatchWalletMetadata watchWallet;
  final WatchReadinessMetadata watchReadiness;

  int? get sysdiagnoseObservedAt => sysdiagnose.observedAt;
  int? get sysdiagnoseEntryCount => sysdiagnose.entryCount;
  List<String> get sysdiagnoseArchives => sysdiagnose.archives;

  const BridgeObservation(
    this.device,
    this.faces,
    this.settings,
    this.phoneFind,
    this.pigments, [
    this.pigmentMirror,
    this.monogram = const NativeMonogramPreferences.unknown(),
    this.monogramMirror,
    this.notifications = const NotificationRelayState(),
    this.softwareUpdate = const SoftwareUpdateState(),
    this.sleep,
    this.healthDashboard,
    this.liveHeartRate = const LiveHeartRateState(),
    this.rawHealthDashboardJson,
    this.healthSharing = unavailableHealthSharing,
    this.features = const WatchFeatures.unknown(),
    this.hasPair = false,
    this.sysdiagnose = const WatchSysdiagnoseInventory(),
    this.watchApps = const WatchAppsMetadata(),
    this.watchStorage = const WatchStorageMetadata(),
    this.watchAppPrefs = const WatchAppPreferencesMetadata(),
    this.watchAppInstall = const WatchAppInstallMetadata(),
    this.watchProfiles = const WatchProfilesMetadata(),
    this.watchConnectivity = const WatchConnectivityMetadata(),
    this.watchAppleAccount = const WatchAppleAccountMetadata(),
    this.watchWallet = const WatchWalletMetadata(),
    this.watchReadiness = const WatchReadinessMetadata(),
  ]);

  factory BridgeObservation.decode(
    Map data, {
    NativeFaceCollection? faces,
    SoftwareUpdateState? softwareUpdate,
    HealthDashboard? healthDashboard,
    bool healthDashboardResolved = false,
  }) {
    faces ??= NativeFaceCollection.fromBridge(data);
    final connected = data['connected'] == true;
    final hasPair =
        data['hasPair'] == true || (data['hasPair'] != false && connected);
    softwareUpdate ??= SoftwareUpdateState.fromBridge(data);
    final resolvedHealthDashboard = healthDashboardResolved
        ? healthDashboard
        : HealthDashboard.fromBridge(data);
    final buildVersion = data['buildVersion'] as String?;
    final installedVersion = softwareUpdate.installedVersion;
    final installedBuild = softwareUpdate.installedBuild;
    final watchOsVersion =
        installedVersion != null && installedVersion.isNotEmpty
        ? (installedBuild != null && installedBuild.isNotEmpty
              ? '$installedVersion ($installedBuild)'
              : installedVersion)
        : (buildVersion != null && buildVersion.isNotEmpty
              ? buildVersion
              : '—');
    final rawProduct = data['productType'] is String
        ? (data['productType'] as String).trim()
        : '';
    final hasProduct = rawProduct.isNotEmpty;
    final rawDeviceName = data['deviceName'] is String
        ? (data['deviceName'] as String).trim()
        : '';
    return BridgeObservation(
      WatchDevice.unknown().copyWith(
        id: data['pairId'] as String? ?? '',
        isConnected: connected,
        name: hasProduct
            ? WatchConnectionState.nameForProduct(rawProduct)
            : (rawDeviceName.isNotEmpty ? rawDeviceName : null),
        model: hasProduct
            ? WatchConnectionState.nameForProduct(rawProduct)
            : '—',
        modelIdentifier: hasProduct ? rawProduct : '—',
        caseSize: WatchModelCatalog.caseSizeForProduct(rawProduct),
        watchOsVersion: watchOsVersion,
        serialNumber: connected
            ? _deviceHardwareProperty(data, 'serialNumber')
            : '—',
        bluetoothAddress: connected
            ? _deviceHardwareProperty(data, 'bluetoothAddress')
            : '—',
        wifiAddress: connected
            ? _deviceHardwareProperty(data, 'wifiAddress')
            : '—',
        batteryLevel: connected ? data['batteryLevel'] as int? ?? -1 : -1,
        isCharging: connected && data['isCharging'] == true,
        telemetry: WatchTelemetry.fromBridge(data),
        activeFaceId: faces.selected ?? '',
      ),
      faces,
      NativeWatchSettings.fromBridge(data),
      PhoneFindState.fromBridge(data),
      NativePigmentPreferences.fromBridge(data),
      NativePigmentMirror.fromBridge(data),
      NativeMonogramPreferences.fromBridge(data),
      NativeMonogramMirror.fromBridge(data),
      NotificationRelayState.fromBridge(data),
      softwareUpdate,
      SleepSummary.fromBridge(data),
      resolvedHealthDashboard,
      LiveHeartRateState.fromBridge(data),
      connected &&
              data['healthPresent'] == true &&
              data['healthDashboardJson'] is String
          ? data['healthDashboardJson'] as String
          : null,
      (
        connectAvailable: data['healthConnectAvailable'] == true,
        connectEnabled: data['healthConnectEnabled'] == true,
        needsPermissions: data['healthConnectNeedsPermissions'] == true,
        grantedPermissions: _nonNegativeInt(data['healthConnectGrantedCount']),
        totalPermissions: _nonNegativeInt(data['healthConnectTotalCount']),
        connectStatus: data['healthConnectStatus'] as String? ?? '',
        historyStatus: data['healthHistoryStatus'] as String?,
      ),
      WatchFeatures.fromMap(
        data['features'] is Map ? data['features'] as Map : null,
      ),
      hasPair,
      WatchSysdiagnoseInventory.fromBridge(data),
      WatchAppsMetadata.fromBridge(data),
      WatchStorageMetadata.fromBridge(data),
      WatchAppPreferencesMetadata.fromBridge(data),
      WatchAppInstallMetadata.fromBridge(data),
      WatchProfilesMetadata.fromBridge(data),
      WatchConnectivityMetadata.fromBridge(data),
      WatchAppleAccountMetadata.fromBridge(data),
      WatchWalletMetadata.fromBridge(data),
      WatchReadinessMetadata.fromBridge(data),
    );
  }
}
