import '../models/native_face_collection.dart';
import '../models/native_watch_settings.dart';
import '../models/native_pigment_preferences.dart';
import '../models/native_monogram_preferences.dart';
import '../models/native_monogram_mirror.dart';
import '../models/native_pigment_mirror.dart';
import '../models/phone_find_state.dart';
import '../models/watch_device.dart';
import '../models/watch_features.dart';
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
    );
  }
}
