import 'dart:async';
import 'package:flutter/foundation.dart';
import '../models/watch_app_catalog.dart';
import '../models/watch_app_install.dart';
import '../models/watch_app_preferences.dart';
import '../models/watch_apple_account.dart';
import '../models/watch_connectivity.dart';
import '../models/watch_device.dart';
import '../models/watch_features.dart';
import '../models/watch_storage.dart';
import '../models/watch_wallet.dart';
import '../models/health_metrics.dart';
import '../models/health_dashboard.dart';
import '../models/sleep_summary.dart';
import '../models/phone_find_state.dart';
import '../models/notification_relay_state.dart';
import '../models/software_update_state.dart';
import '../models/native_watch_settings.dart';
import '../models/native_monogram_preferences.dart';
import '../models/native_monogram_mirror.dart';
import '../models/native_pigment_preferences.dart';
import '../models/native_pigment_mirror.dart';
import '../models/native_face_collection.dart';
import '../services/bridge_observation.dart';
import '../services/watch_bridge_service.dart';

/// Owns subscriptions to native observations; local preferences/catalog never enter them.
class WatchObservationController extends ChangeNotifier {
  final WatchBridgeService _bridge;
  bool _disposed = false;
  WatchDevice _device;
  HealthMetrics _health = HealthMetrics.initial();
  bool _hasHealthObservation = false;
  SleepSummary? _sleep;
  HealthDashboard? _healthDashboard;
  LiveHeartRateState _liveHeartRate = const LiveHeartRateState();
  String? _rawHealthDashboardJson;
  HealthSharingState _healthSharing = unavailableHealthSharing;
  PhoneFindState _phoneFind = const PhoneFindState();
  NotificationRelayState _notifications = const NotificationRelayState();
  SoftwareUpdateState _softwareUpdate = const SoftwareUpdateState();
  NativeWatchSettings _nativeSettings = const NativeWatchSettings();
  NativeMonogramPreferences _monogram =
      const NativeMonogramPreferences.unknown();
  NativePigmentPreferences _pigmentPreferences =
      const NativePigmentPreferences.unknown();
  NativeFaceCollection _faceCollection = const NativeFaceCollection();
  NativePigmentMirror? _pigmentMirror;
  NativeMonogramMirror? _monogramMirror;
  WatchFeatures _features = const WatchFeatures.unknown();
  bool _hasPair = false;
  WatchSysdiagnoseInventory _sysdiagnose = const WatchSysdiagnoseInventory();
  WatchAppsMetadata _watchApps = const WatchAppsMetadata();
  WatchStorageMetadata _watchStorage = const WatchStorageMetadata();
  WatchAppPreferencesMetadata _watchAppPrefs =
      const WatchAppPreferencesMetadata();
  WatchAppInstallMetadata _watchAppInstall = const WatchAppInstallMetadata();
  WatchProfilesMetadata _watchProfiles = const WatchProfilesMetadata();
  WatchConnectivityMetadata _watchConnectivity =
      const WatchConnectivityMetadata();
  WatchAppleAccountMetadata _watchAppleAccount =
      const WatchAppleAccountMetadata();
  WatchWalletMetadata _watchWallet = const WatchWalletMetadata();
  WatchReadinessMetadata _watchReadiness = const WatchReadinessMetadata();
  final List<StreamSubscription<dynamic>> _subscriptions = [];

  WatchObservationController({required WatchBridgeService bridge})
    : _bridge = bridge,
      _device = bridge.currentDevice {
    _phoneFind = bridge.phoneFindState;
    _notifications = bridge.notifications;
    _softwareUpdate = bridge.softwareUpdate;
    _sleep = bridge.sleepSummary;
    _healthDashboard = bridge.healthDashboard;
    _liveHeartRate = bridge.liveHeartRate;
    _rawHealthDashboardJson = bridge.rawHealthDashboardJson;
    _healthSharing = bridge.healthSharing;
    _nativeSettings = bridge.nativeSettings;
    _monogram = bridge.monogramPreferences;
    _pigmentPreferences = bridge.pigmentPreferences;
    _pigmentMirror = bridge.pigmentMirror;
    _monogramMirror = bridge.monogramMirror;
    _faceCollection = bridge.faceCollection;
    _features = bridge.connectionState.features;
    _hasPair =
        bridge.connectionState.hasPair || bridge.connectionState.connected;
    _sysdiagnose = bridge.sysdiagnose;
    _watchApps = bridge.watchApps;
    _watchStorage = bridge.watchStorage;
    _watchAppPrefs = bridge.watchAppPrefs;
    _watchAppInstall = bridge.watchAppInstall;
    _watchProfiles = bridge.watchProfiles;
    _watchConnectivity = bridge.watchConnectivity;
    _watchAppleAccount = bridge.watchAppleAccount;
    _watchWallet = bridge.watchWallet;
    _watchReadiness = bridge.watchReadiness;
    _initBridgeListeners();
  }
  WatchDevice get device => _device;
  HealthMetrics get health => _health;
  bool get hasHealthObservation => _hasHealthObservation;
  SleepSummary? get sleep => _sleep;
  bool get hasSleepObservation => _sleep != null;
  HealthDashboard? get healthDashboard => _healthDashboard;
  bool get hasHealthDashboard => _healthDashboard != null;
  LiveHeartRateState get liveHeartRate => _liveHeartRate;
  String? get rawHealthDashboardJson => _rawHealthDashboardJson;
  HealthSharingState get healthSharing => _healthSharing;
  PhoneFindState get phoneFind => _phoneFind;
  NotificationRelayState get notifications => _notifications;
  SoftwareUpdateState get softwareUpdate => _softwareUpdate;
  NativeWatchSettings get nativeSettings => _nativeSettings;
  NativeMonogramPreferences get monogramPreferences => _monogram;
  NativeMonogramMirror? get monogramMirror => _monogramMirror;
  NativePigmentPreferences get pigmentPreferences => _pigmentPreferences;
  NativePigmentMirror? get pigmentMirror => _pigmentMirror;
  NativeFaceCollection get faceCollection => _faceCollection;
  WatchFeatures get features => _features;
  bool get hasPair => _hasPair;
  WatchSysdiagnoseInventory get sysdiagnose => _sysdiagnose;
  WatchAppsMetadata get watchApps => _watchApps;
  WatchStorageMetadata get watchStorage => _watchStorage;
  WatchAppPreferencesMetadata get watchAppPrefs => _watchAppPrefs;
  WatchAppInstallMetadata get watchAppInstall => _watchAppInstall;
  WatchProfilesMetadata get watchProfiles => _watchProfiles;
  WatchConnectivityMetadata get watchConnectivity => _watchConnectivity;
  WatchAppleAccountMetadata get watchAppleAccount => _watchAppleAccount;
  WatchWalletMetadata get watchWallet => _watchWallet;
  WatchReadinessMetadata get watchReadiness => _watchReadiness;
  void _changed() {
    if (!_disposed) notifyListeners();
  }

  void disconnectLocally() {
    _device = _device.copyWith(
      isConnected: false,
      serialNumber: '—',
      bluetoothAddress: '—',
      wifiAddress: '—',
    );
    _health = HealthMetrics.initial();
    _hasHealthObservation = false;
    _faceCollection = const NativeFaceCollection();
    _nativeSettings = const NativeWatchSettings();
    _phoneFind = const PhoneFindState();
    _notifications = _notifications.disconnected();
    _softwareUpdate = const SoftwareUpdateState();
    _sleep = null;
    _healthDashboard = null;
    _liveHeartRate = const LiveHeartRateState();
    _rawHealthDashboardJson = null;
    _pigmentPreferences = const NativePigmentPreferences.unknown();
    _monogram = const NativeMonogramPreferences.unknown();
    _pigmentMirror = null;
    _monogramMirror = null;
    _hasPair = false;
    _sysdiagnose = const WatchSysdiagnoseInventory();
    _watchApps = const WatchAppsMetadata();
    _watchStorage = const WatchStorageMetadata();
    _watchAppPrefs = const WatchAppPreferencesMetadata();
    _watchAppInstall = const WatchAppInstallMetadata();
    _watchProfiles = const WatchProfilesMetadata();
    _watchConnectivity = const WatchConnectivityMetadata();
    // Preserve Companion vault metadata across local Watch disconnects so
    // offline Companion-Proxied sign-in and 2FA continue seamlessly.
    _watchAppleAccount = _watchAppleAccount.withoutWatchState();
    _watchWallet = const WatchWalletMetadata();
    _watchReadiness = _watchReadiness.withoutWatchState();
    _changed();
  }

  void _initBridgeListeners() {
    // One immutable native publication updates all projections together. Listening
    // to each stream separately exposed partial states and notified five times.
    _subscriptions.add(
      _bridge.observationStream.listen((state) {
        final clearLegacyHealth =
            _hasHealthObservation &&
            (!state.device.isConnected ||
                (state.device.id.isNotEmpty && state.device.id != _device.id));
        final changed =
            clearLegacyHealth ||
            _device != state.device ||
            _nativeSettings != state.settings ||
            _monogram != state.monogram ||
            _monogramMirror != state.monogramMirror ||
            _pigmentPreferences != state.pigments ||
            _pigmentMirror != state.pigmentMirror ||
            _phoneFind != state.phoneFind ||
            _notifications != state.notifications ||
            _softwareUpdate != state.softwareUpdate ||
            _sleep != state.sleep ||
            _healthDashboard != state.healthDashboard ||
            _liveHeartRate != state.liveHeartRate ||
            _rawHealthDashboardJson != state.rawHealthDashboardJson ||
            _healthSharing != state.healthSharing ||
            _features != state.features ||
            _hasPair != state.hasPair ||
            _sysdiagnose != state.sysdiagnose ||
            _watchApps != state.watchApps ||
            _watchStorage != state.watchStorage ||
            _watchAppPrefs != state.watchAppPrefs ||
            _watchAppInstall != state.watchAppInstall ||
            _watchProfiles != state.watchProfiles ||
            _watchConnectivity != state.watchConnectivity ||
            _watchAppleAccount != state.watchAppleAccount ||
            _watchWallet != state.watchWallet ||
            _watchReadiness != state.watchReadiness;
        _faceCollection = state.faces;
        if (!changed) return;
        if (clearLegacyHealth) {
          _health = HealthMetrics.initial();
          _hasHealthObservation = false;
        }
        _device = state.device;
        _faceCollection = state.faces;
        _nativeSettings = state.settings;
        _monogram = state.monogram;
        _monogramMirror = state.monogramMirror;
        _pigmentPreferences = state.pigments;
        _pigmentMirror = state.pigmentMirror;
        _phoneFind = state.phoneFind;
        _notifications = state.notifications;
        _softwareUpdate = state.softwareUpdate;
        _sleep = state.sleep;
        _healthDashboard = state.healthDashboard;
        _liveHeartRate = state.liveHeartRate;
        _rawHealthDashboardJson = state.rawHealthDashboardJson;
        _healthSharing = state.healthSharing;
        _features = state.features;
        _hasPair = state.hasPair;
        _sysdiagnose = state.sysdiagnose;
        _watchApps = state.watchApps;
        _watchStorage = state.watchStorage;
        _watchAppPrefs = state.watchAppPrefs;
        _watchAppInstall = state.watchAppInstall;
        _watchProfiles = state.watchProfiles;
        _watchConnectivity = state.watchConnectivity;
        _watchAppleAccount = state.watchAppleAccount;
        _watchWallet = state.watchWallet;
        _watchReadiness = state.watchReadiness;
        _changed();
      }),
    );
    _subscriptions.add(
      _bridge.healthStream.listen((m) {
        _health = m;
        _hasHealthObservation = true;
        _changed();
      }),
    );
  }

  @override
  void dispose() {
    if (_disposed) return;
    _disposed = true;
    for (final subscription in _subscriptions) {
      unawaited(subscription.cancel());
    }
    super.dispose();
  }
}
