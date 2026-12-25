import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/native_watch_settings.dart';
import '../../models/notification_relay_state.dart';
import '../../models/watch_app_catalog.dart';
import '../../models/watch_app_preferences.dart';
import '../../models/watch_features.dart';
import '../../providers/watch_provider.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import '../../widgets/watch_settings_controls.dart';
import '../connection/watch_diagnostics_screen.dart';
import 'about_device_screen.dart';
import 'orientation_screen.dart';
import 'software_update_screen.dart';
import 'storage_screen.dart';

typedef _GeneralSlice = ({
  NativeWatchSettings settings,
  bool hasPair,
  bool connected,
  bool updateAvailable,
  NotificationRelayState notifications,
  WatchFeatures features,
  WatchAppPreferencesSnapshot? appPrefs,
  WatchAppCatalog? appCatalog,
});

class GeneralSettingsScreen extends StatefulWidget {
  const GeneralSettingsScreen({super.key});

  @override
  State<GeneralSettingsScreen> createState() => _GeneralSettingsScreenState();
}

class _GeneralSettingsScreenState extends State<GeneralSettingsScreen>
    with WatchSettingsScreenControllerMixin<GeneralSettingsScreen> {
  WatchProvider? _provider;
  StreamSubscription<Map<String, dynamic>>? _opSub;
  bool _prefSubmitting = false;
  String? _prefRequestId;
  ({String pair, String epoch})? _submittedPrefSession;
  String? _prefStatusMessage;
  bool _prefStatusIsError = false;

  @override
  void initState() {
    super.initState();
    _provider = context.read<WatchProvider>();
    _provider!.addListener(_handleSessionChanged);
    _opSub = _provider!.operationStatusStream.listen(_handleOperationStatus);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      final provider = context.read<WatchProvider>();
      if (provider.features.appLayout) {
        unawaited(provider.getWatchAppPreferences());
        if (provider.features.appManagement &&
            provider.watchAppCatalog == null) {
          unawaited(provider.getWatchApps());
        }
      }
    });
  }

  bool _isActivePrefSession(
    WatchProvider provider,
    ({String pair, String epoch})? expected,
  ) {
    if (!provider.device.isConnected) return false;
    final snap = provider.watchAppPrefsSnapshot;
    if (snap == null || !snap.live) return false;
    if (expected == null) return true;
    final current = provider.activeWatchAppPrefsSession;
    if (current != expected) return false;
    return snap.pair == expected.pair && snap.epoch == expected.epoch;
  }

  void _handleSessionChanged() {
    if (!mounted) return;
    final provider = _provider;
    if (provider == null) return;
    if ((_prefSubmitting || _prefRequestId != null) &&
        !_isActivePrefSession(provider, _submittedPrefSession)) {
      setState(() {
        _prefSubmitting = false;
        _prefRequestId = null;
        _submittedPrefSession = null;
        _prefStatusMessage = null;
        _prefStatusIsError = false;
      });
    }
  }

  void _handleOperationStatus(Map<String, dynamic> event) {
    if (!mounted || _prefRequestId == null) return;
    if (event['requestId'] != _prefRequestId) return;
    final status = event['status'];
    if (status is! String) return;
    final s = Strings.of(context);
    switch (status) {
      case 'HAL_ACCEPTED':
      case 'IDS_QUEUED':
        setState(() {
          _prefStatusMessage = s.appPrefsStatusQueued;
          _prefStatusIsError = false;
        });
      case 'APP_ACK_RECEIVED':
      case 'APP_RESPONSE_RECEIVED':
        setState(() {
          _prefRequestId = null;
          _prefSubmitting = false;
          _submittedPrefSession = null;
          _prefStatusMessage = s.appPrefsStatusConfirmed;
          _prefStatusIsError = false;
        });
        unawaited(
          context.read<WatchProvider>().getWatchAppPreferences(force: true),
        );
      case 'REJECTED':
        setState(() {
          _prefRequestId = null;
          _prefSubmitting = false;
          _submittedPrefSession = null;
          _prefStatusMessage = s.appPrefsStatusRejected;
          _prefStatusIsError = true;
        });
      case 'FAILED':
      case 'EXPIRED':
      case 'UNKNOWN':
        setState(() {
          _prefRequestId = null;
          _prefSubmitting = false;
          _submittedPrefSession = null;
          _prefStatusMessage = s.appPrefsStatusFailed;
          _prefStatusIsError = true;
        });
    }
  }

  Future<void> _submitPrefDelta(String? payloadJson) async {
    if (_prefSubmitting || payloadJson == null) return;
    final s = Strings.of(context);
    final provider = context.read<WatchProvider>();
    final snap = provider.watchAppPrefsSnapshot;
    final submittedSession = provider.activeWatchAppPrefsSession;
    if (snap == null ||
        !snap.live ||
        !snap.canEdit ||
        submittedSession == null ||
        !_isActivePrefSession(provider, submittedSession)) {
      return;
    }
    setState(() {
      _prefSubmitting = true;
      _prefRequestId = null;
      _submittedPrefSession = submittedSession;
      _prefStatusMessage = null;
      _prefStatusIsError = false;
    });
    final receipt = await provider.updateWatchAppPreferences(payloadJson);
    if (!mounted) return;
    if (!_isActivePrefSession(provider, submittedSession)) {
      setState(() {
        _prefSubmitting = false;
        _prefRequestId = null;
        _submittedPrefSession = null;
        _prefStatusMessage = null;
        _prefStatusIsError = false;
      });
      return;
    }
    if (receipt.status == 'QUEUED' && receipt.requestId != null) {
      setState(() {
        _prefRequestId = receipt.requestId;
        _prefStatusMessage = s.appPrefsStatusQueued;
        _prefStatusIsError = false;
      });
      return;
    }
    setState(() {
      _prefSubmitting = false;
      _prefRequestId = null;
      _submittedPrefSession = null;
      _prefStatusIsError = true;
      _prefStatusMessage = receipt.status == 'REJECTED'
          ? s.appPrefsStatusRejected
          : s.appPrefsStatusUnavailable;
    });
  }

  String _depthBehaviorLabel(AppLocalizations s, int behavior) =>
      switch (behavior) {
        0 => s.generalDepthBehaviorOff,
        1 => s.generalDepthBehaviorSelectedApp,
        2 => s.generalDepthBehaviorWatchFace,
        _ => s.generalDepthBehaviorOff,
      };

  String _depthThresholdLabel(AppLocalizations s, int threshold) =>
      switch (threshold) {
        0 => s.generalDepthThresholdImmediate,
        1 => s.generalDepthThresholdOneMeter,
        _ => s.generalDepthThresholdImmediate,
      };

  Future<void> _pickDepthBehavior(
    WatchDepthAutoLaunchPreferences current,
  ) async {
    final s = Strings.of(context);
    final picked = await showCupertinoModalPopup<int>(
      context: context,
      builder: (sheetCtx) => CupertinoActionSheet(
        title: Text(s.generalDepthAutoLaunchBehavior),
        actions: [
          for (final opt in [
            (value: 0, label: s.generalDepthBehaviorOff),
            (value: 1, label: s.generalDepthBehaviorSelectedApp),
            (value: 2, label: s.generalDepthBehaviorWatchFace),
          ])
            CupertinoActionSheetAction(
              onPressed: () => Navigator.of(sheetCtx).pop(opt.value),
              child: Text(opt.label),
            ),
        ],
        cancelButton: CupertinoActionSheetAction(
          onPressed: () => Navigator.of(sheetCtx).pop(),
          child: Text(s.cancel),
        ),
      ),
    );
    if (picked == null || picked == current.behavior || !mounted) return;
    final bundleId = picked == 1
        ? (current.bundleId ?? 'com.apple.Depth')
        : current.bundleId;
    await _submitPrefDelta(
      WatchAppPreferencesSnapshot.encodeDepthAutoLaunchDelta(
        behavior: picked,
        bundleId: bundleId,
        threshold: current.threshold,
      ),
    );
  }

  Future<void> _pickDepthThreshold(
    WatchDepthAutoLaunchPreferences current,
  ) async {
    final s = Strings.of(context);
    final picked = await showCupertinoModalPopup<int>(
      context: context,
      builder: (sheetCtx) => CupertinoActionSheet(
        title: Text(s.generalDepthThreshold),
        actions: [
          for (final opt in [
            (value: 0, label: s.generalDepthThresholdImmediate),
            (value: 1, label: s.generalDepthThresholdOneMeter),
          ])
            CupertinoActionSheetAction(
              onPressed: () => Navigator.of(sheetCtx).pop(opt.value),
              child: Text(opt.label),
            ),
        ],
        cancelButton: CupertinoActionSheetAction(
          onPressed: () => Navigator.of(sheetCtx).pop(),
          child: Text(s.cancel),
        ),
      ),
    );
    if (picked == null || picked == current.threshold || !mounted) return;
    final bundleId = current.behavior == 1
        ? (current.bundleId ?? 'com.apple.Depth')
        : current.bundleId;
    await _submitPrefDelta(
      WatchAppPreferencesSnapshot.encodeDepthAutoLaunchDelta(
        behavior: current.behavior,
        bundleId: bundleId,
        threshold: picked,
      ),
    );
  }

  Future<void> _pickDepthApp(
    WatchDepthAutoLaunchPreferences current,
    WatchAppCatalog? catalog,
    Locale locale,
  ) async {
    final s = Strings.of(context);
    final candidates = <String>['com.apple.Depth'];
    if (current.bundleId != null && !candidates.contains(current.bundleId)) {
      candidates.add(current.bundleId!);
    }
    if (catalog != null) {
      for (final app in catalog.installed) {
        if (!candidates.contains(app.bundleId)) {
          candidates.add(app.bundleId);
        }
      }
    }
    final picked = await showCupertinoModalPopup<String>(
      context: context,
      builder: (sheetCtx) => CupertinoActionSheet(
        title: Text(s.generalDepthSelectedApp),
        actions: [
          for (final bid in candidates.take(40))
            CupertinoActionSheetAction(
              onPressed: () => Navigator.of(sheetCtx).pop(bid),
              child: Text(catalog?.findInstalled(bid)?.resolvedName(locale) ?? bid),
            ),
        ],
        cancelButton: CupertinoActionSheetAction(
          onPressed: () => Navigator.of(sheetCtx).pop(),
          child: Text(s.cancel),
        ),
      ),
    );
    if (picked == null || picked == current.bundleId || !mounted) return;
    await _submitPrefDelta(
      WatchAppPreferencesSnapshot.encodeDepthAutoLaunchDelta(
        behavior: 1,
        bundleId: picked,
        threshold: current.threshold,
      ),
    );
  }

  @override
  void dispose() {
    _provider?.removeListener(_handleSessionChanged);
    unawaited(_opSub?.cancel());
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final locale = Localizations.localeOf(context);
    final slice = context.select<WatchProvider, _GeneralSlice>((p) {
      final phase = p.softwareUpdate.phase;
      return (
        settings: p.nativeSettings,
        hasPair: p.hasPair,
        connected: p.device.isConnected,
        updateAvailable:
            p.softwareUpdate.connected &&
            (phase == 'AVAILABLE' || phase == 'PREPARED'),
        notifications: p.notifications,
        features: p.features,
        appPrefs: p.watchAppPrefsSnapshot,
        appCatalog: p.watchAppCatalog,
      );
    });
    final provider = context.read<WatchProvider>();
    final features = slice.features;
    final prefs = slice.appPrefs;
    final canEditPrefs =
        features.appLayout &&
        slice.connected &&
        prefs != null &&
        prefs.live &&
        prefs.canEdit &&
        !_prefSubmitting;
    final depth =
        prefs?.depthAutoLaunch ?? const WatchDepthAutoLaunchPreferences();
    final sting =
        prefs?.stingQuickSwitch ?? const WatchStingQuickSwitchPreferences();
    final stingKeys = sting.actionAvailability.keys.toList()..sort();
    final softwareUpdatesAvailable = features.softwareUpdates;
    final watchSettingsAvailable = features.watchSettings || !features.known;
    final telemetryAvailable = features.telemetry;
    final showCompanionServices =
        slice.notifications.available &&
        (slice.notifications.nowPlayingEnabled != null ||
            slice.notifications.weatherMapsCompass != null);
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.general,
        previousPageTitle: s.myWatch,
      ),
      child: ListView(
        padding: EdgeInsets.only(
          top: MediaQuery.paddingOf(context).top + 66,
          bottom: bottomClearance,
        ),
        children: [
          IosListSection(
            children: [
              IosListTile(
                title: s.about,
                onTap: () {
                  Navigator.of(context).push(
                    CupertinoPageRoute(
                      builder: (_) => const AboutDeviceScreen(),
                    ),
                  );
                },
              ),
              if (softwareUpdatesAvailable)
                IosListTile(
                  title: s.softwareUpdate,
                  trailing: slice.updateAvailable
                      ? Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            Container(
                              width: 22,
                              height: 22,
                              alignment: Alignment.center,
                              decoration: const BoxDecoration(
                                color: IosColors.systemRed,
                                shape: BoxShape.circle,
                              ),
                              child: const Text(
                                '1',
                                style: TextStyle(
                                  color: CupertinoColors.white,
                                  fontSize: 12,
                                  fontWeight: FontWeight.w700,
                                ),
                              ),
                            ),
                            const SizedBox(width: 6),
                            const Icon(
                              CupertinoIcons.chevron_forward,
                              color: IosColors.systemGray2,
                              size: 14,
                            ),
                          ],
                        )
                      : null,
                  onTap: () {
                    Navigator.of(context).push(
                      CupertinoPageRoute(
                        builder: (_) => const SoftwareUpdateScreen(),
                      ),
                    );
                  },
                ),
              if (telemetryAvailable || features.appStorage || !features.known)
                IosListTile(
                  title: s.storage,
                  onTap: () {
                    Navigator.of(context).push(
                      CupertinoPageRoute(builder: (_) => const StorageScreen()),
                    );
                  },
                ),
            ],
          ),
          if (watchSettingsAvailable)
            WatchSettingStatusBanner(
              controller: watchSettingsController,
              hasPair: slice.hasPair,
              supported: watchSettingsAvailable,
            ),
          if (watchSettingsAvailable)
            ListenableBuilder(
              listenable: watchSettingsController,
              builder: (context, _) {
                final rightWrist = watchSettingsController.effectiveBool(
                  NativeWatchSetting.rightWrist,
                  slice.settings,
                );
                return IosListSection(
                  children: [
                    IosListTile(
                      title: s.watchOrientationTitle,
                      trailingText: switch (rightWrist) {
                        true => s.rightWrist,
                        false => s.leftWrist,
                        null => s.notReceived,
                      },
                      onTap: () {
                        Navigator.of(context).push(
                          CupertinoPageRoute(
                            builder: (_) => const OrientationScreen(),
                          ),
                        );
                      },
                    ),
                  ],
                );
              },
            ),
          if (showCompanionServices)
            CompanionServicesSection(
              nowPlayingEnabled: slice.notifications.nowPlayingEnabled,
              weatherMapsCompass: slice.notifications.weatherMapsCompass,
              setFeature: (mode, enabled) => context
                  .read<WatchProvider>()
                  .setNotificationRelay(enabled, mode: mode),
            ),
          if (watchSettingsAvailable) ...[
            IosListSection(
              footer: s.returnToClockFooter,
              children: [
                WatchSettingPickerRow<int>(
                  setting: NativeWatchSetting.returnToClock,
                  title: s.returnToClockTitle,
                  sheetFooter: s.returnToClockFooter,
                  controller: watchSettingsController,
                  settings: slice.settings,
                  provider: provider,
                  options: [
                    WatchSettingOption(value: 5, title: s.returnToClockAlways),
                    WatchSettingOption(
                      value: 120,
                      title: s.returnToClockAfter2Minutes,
                    ),
                    WatchSettingOption(
                      value: 3600,
                      title: s.returnToClockAfter1Hour,
                    ),
                    WatchSettingOption(
                      value: -1,
                      title: s.returnToClockPressCrown,
                    ),
                  ],
                ),
              ],
            ),
            IosListSection(
              header: s.generalAutoLaunchSection,
              children: [
                WatchSettingSwitchRow(
                  setting: NativeWatchSetting.autoLaunchAudioApps,
                  title: s.generalAutoLaunchAudioApps,
                  controller: watchSettingsController,
                  settings: slice.settings,
                  provider: provider,
                ),
                WatchSettingSwitchRow(
                  setting: NativeWatchSetting.autoLaunchPhone,
                  title: s.generalAutoLaunchPhone,
                  controller: watchSettingsController,
                  settings: slice.settings,
                  provider: provider,
                ),
              ],
            ),
          ],
          if (features.appLayout) ...[
              if (_prefStatusMessage != null)
                Padding(
                  padding: const EdgeInsets.fromLTRB(
                    CompanionSpacing.pageInset,
                    8,
                    CompanionSpacing.pageInset,
                    8,
                  ),
                  child: Container(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 14,
                      vertical: 12,
                    ),
                    decoration: BoxDecoration(
                      color: IosColors.secondaryGroupedBackground,
                      borderRadius: BorderRadius.circular(18),
                      border: Border.all(
                        color: IosColors.cardSpecularBorder,
                        width: 0.5,
                      ),
                    ),
                    child: Row(
                      children: [
                        if (_prefRequestId != null)
                          const CupertinoActivityIndicator(radius: 8)
                        else
                          Icon(
                            _prefStatusIsError
                                ? CupertinoIcons.exclamationmark_triangle_fill
                                : CupertinoIcons.checkmark_circle_fill,
                            size: 18,
                            color: _prefStatusIsError
                                ? IosColors.systemRed
                                : IosColors.systemGreen,
                          ),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Text(
                            _prefStatusMessage!,
                            style: const TextStyle(
                              color: IosColors.secondaryLabel,
                              fontSize: 13.5,
                            ),
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              IosListSection(
                header: s.generalDepthAutoLaunchHeader,
                children: [
                  IosListTile(
                    key: const ValueKey('general_depth_behavior'),
                    title: s.generalDepthAutoLaunchBehavior,
                    trailingText: _depthBehaviorLabel(s, depth.behavior),
                    enabled: canEditPrefs,
                    onTap: canEditPrefs
                        ? () => unawaited(_pickDepthBehavior(depth))
                        : null,
                  ),
                  if (depth.behavior == 1)
                    IosListTile(
                      key: const ValueKey('general_depth_app'),
                      title: s.generalDepthSelectedApp,
                      trailingText:
                          slice.appCatalog
                              ?.findInstalled(
                                depth.bundleId ?? 'com.apple.Depth',
                              )
                              ?.resolvedName(locale) ??
                          (depth.bundleId ?? 'com.apple.Depth'),
                      enabled: canEditPrefs,
                      onTap: canEditPrefs
                          ? () => unawaited(
                              _pickDepthApp(depth, slice.appCatalog, locale),
                            )
                          : null,
                    ),
                  IosListTile(
                    key: const ValueKey('general_depth_threshold'),
                    title: s.generalDepthThreshold,
                    trailingText: _depthThresholdLabel(s, depth.threshold),
                    enabled: canEditPrefs,
                    onTap: canEditPrefs
                        ? () => unawaited(_pickDepthThreshold(depth))
                        : null,
                  ),
                ],
              ),
              IosListSection(
                header: s.generalQuickSwitchHeader,
                footer: s.generalQuickSwitchFooter,
                children: [
                  IosListTile(
                    key: const ValueKey('general_sting_enabled'),
                    title: s.generalQuickSwitchEnabled,
                    showChevron: false,
                    trailing: CupertinoSwitch(
                      value: sting.enabled,
                      activeTrackColor: IosColors.systemGreen,
                      onChanged: canEditPrefs
                          ? (v) => unawaited(
                              _submitPrefDelta(
                                WatchAppPreferencesSnapshot
                                    .encodeStingQuickSwitchDelta(enabled: v),
                              ),
                            )
                          : null,
                    ),
                  ),
                  for (final actionKey in stingKeys)
                    IosListTile(
                      key: ValueKey('general_sting_action_$actionKey'),
                      title: actionKey,
                      showChevron: false,
                      trailing: CupertinoSwitch(
                        value: sting.actionAvailability[actionKey] == true,
                        activeTrackColor: IosColors.systemGreen,
                        onChanged: canEditPrefs && sting.enabled
                            ? (v) => unawaited(
                                _submitPrefDelta(
                                  WatchAppPreferencesSnapshot
                                      .encodeStingQuickSwitchDelta(
                                        actionAvailability: {actionKey: v},
                                      ),
                                ),
                              )
                            : null,
                      ),
                    ),
                ],
              ),
            ],
          if (watchSettingsAvailable) ...[
            IosListSection(
              header: s.generalFeaturesSection,
              children: [
                WatchSettingSwitchRow(
                  setting: NativeWatchSetting.nightstandMode,
                  title: s.generalNightstandMode,
                  controller: watchSettingsController,
                  settings: slice.settings,
                  provider: provider,
                ),
                WatchSettingSwitchRow(
                  setting: NativeWatchSetting.enableScreenshots,
                  title: s.generalEnableScreenshots,
                  controller: watchSettingsController,
                  settings: slice.settings,
                  provider: provider,
                ),
                WatchSettingSwitchRow(
                  setting: NativeWatchSetting.backgroundAppRefresh,
                  title: s.generalBackgroundAppRefresh,
                  controller: watchSettingsController,
                  settings: slice.settings,
                  provider: provider,
                ),
                WatchSettingSwitchRow(
                  setting: NativeWatchSetting.handoffEnabled,
                  title: s.generalHandoff,
                  controller: watchSettingsController,
                  settings: slice.settings,
                  provider: provider,
                ),
              ],
            ),
            IosListSection(
              header: s.generalFocusSection,
              children: [
                WatchSettingSwitchRow(
                  setting: NativeWatchSetting.mirrorDnd,
                  title: s.generalMirrorDnd,
                  controller: watchSettingsController,
                  settings: slice.settings,
                  provider: provider,
                ),
                WatchSettingSwitchRow(
                  setting: NativeWatchSetting.workoutDnd,
                  title: s.generalWorkoutDnd,
                  controller: watchSettingsController,
                  settings: slice.settings,
                  provider: provider,
                ),
              ],
            ),
            IosListSection(
              header: s.generalUnitsSection,
              children: [
                WatchSettingPickerRow<String>(
                  setting: NativeWatchSetting.temperatureUnit,
                  title: s.generalTemperatureUnit,
                  controller: watchSettingsController,
                  settings: slice.settings,
                  provider: provider,
                  options: [
                    WatchSettingOption(value: 'Celsius', title: s.unitCelsius),
                    WatchSettingOption(
                      value: 'Fahrenheit',
                      title: s.unitFahrenheit,
                    ),
                  ],
                ),
                WatchSettingPickerRow<String>(
                  setting: NativeWatchSetting.measurementSystem,
                  title: s.generalMeasurementSystem,
                  controller: watchSettingsController,
                  settings: slice.settings,
                  provider: provider,
                  options: [
                    WatchSettingOption(value: 'Metric', title: s.unitMetric),
                    WatchSettingOption(value: 'US', title: s.unitUS),
                    WatchSettingOption(value: 'UK', title: s.unitUK),
                  ],
                ),
              ],
            ),
          ],
          IosListSection(
            children: [
              _RestartWatchListTile(
                connected: slice.connected,
                onReboot: provider.rebootWatch,
              ),
              IosListTile(
                title: s.watchDiagnostics,
                onTap: () {
                  Navigator.of(context).push(
                    CupertinoPageRoute(
                      builder: (_) => const WatchDiagnosticsScreen(),
                    ),
                  );
                },
              ),
            ],
          ),
        ],
      ),
    );
  }
}

/// Companion media & live services controls relocated from Notifications into General.
class CompanionServicesSection extends StatefulWidget {
  final bool? nowPlayingEnabled;
  final bool? weatherMapsCompass;
  final Future<String> Function(String mode, bool enabled) setFeature;

  const CompanionServicesSection({
    super.key,
    required this.nowPlayingEnabled,
    required this.weatherMapsCompass,
    required this.setFeature,
  });

  @override
  State<CompanionServicesSection> createState() =>
      _CompanionServicesSectionState();
}

class _CompanionServicesSectionState extends State<CompanionServicesSection> {
  final Set<String> _busyKeys = {};
  String? _error;

  Future<void> _toggle(String mode, bool enabled) async {
    setState(() {
      _busyKeys.add(mode);
      _error = null;
    });
    final status = await widget.setFeature(mode, enabled);
    if (!mounted) return;
    setState(() {
      _busyKeys.remove(mode);
      if (status != 'STORED') {
        _error = Strings.of(context).notificationSettingsFailed;
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        IosListSection(
          header: s.companionServicesSection,
          footer: _error == null ? s.companionServicesFooter : null,
          children: [
            if (widget.nowPlayingEnabled != null)
              IosListTile(
                title: s.nowPlayingEnabled,
                icon: CupertinoIcons.play_circle_fill,
                iconBackgroundColor: IosColors.systemPink,
                trailing: CupertinoSwitch(
                  value: widget.nowPlayingEnabled!,
                  activeTrackColor: IosColors.systemGreen,
                  onChanged: _busyKeys.contains('nowPlayingEnabled')
                      ? null
                      : (v) => _toggle('nowPlayingEnabled', v),
                ),
                showChevron: false,
              ),
            if (widget.weatherMapsCompass != null)
              IosListTile(
                title: s.weatherMapsCompass,
                icon: CupertinoIcons.location_fill,
                iconBackgroundColor: IosColors.systemBlue,
                trailing: CupertinoSwitch(
                  value: widget.weatherMapsCompass!,
                  activeTrackColor: IosColors.systemGreen,
                  onChanged: _busyKeys.contains('weatherMapsCompass')
                      ? null
                      : (v) => _toggle('weatherMapsCompass', v),
                ),
                showChevron: false,
              ),
          ],
        ),
        if (_error != null)
          Padding(
            padding: const EdgeInsets.fromLTRB(32, 0, 32, 10),
            child: Text(
              _error!,
              style: const TextStyle(
                color: IosColors.systemRed,
                fontSize: 13,
                height: 1.35,
              ),
            ),
          ),
      ],
    );
  }
}

class _RestartWatchListTile extends StatefulWidget {
  final bool connected;
  final Future<String> Function() onReboot;

  const _RestartWatchListTile({
    required this.connected,
    required this.onReboot,
  });

  @override
  State<_RestartWatchListTile> createState() => _RestartWatchListTileState();
}

class _RestartWatchListTileState extends State<_RestartWatchListTile> {
  bool _rebooting = false;
  String? _receiptStatus;

  @override
  void didUpdateWidget(covariant _RestartWatchListTile oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!widget.connected && oldWidget.connected) {
      _receiptStatus = null;
    }
  }

  Future<void> _confirmAndReboot() async {
    if (_rebooting || !widget.connected) return;
    final s = Strings.of(context);
    final confirmed = await showCupertinoDialog<bool>(
      context: context,
      builder: (ctx) => CupertinoAlertDialog(
        title: Text(s.restartWatchTitle),
        content: Text(s.restartWatchConfirmDetail),
        actions: [
          CupertinoDialogAction(
            onPressed: () => Navigator.pop(ctx, false),
            child: Text(s.cancel),
          ),
          CupertinoDialogAction(
            isDefaultAction: true,
            onPressed: () => Navigator.pop(ctx, true),
            child: Text(s.restartWatchAction),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted || !widget.connected) return;
    setState(() {
      _rebooting = true;
      _receiptStatus = null;
    });
    String status;
    try {
      status = await widget.onReboot();
    } catch (_) {
      status = 'UNAVAILABLE';
    }
    if (!mounted) return;
    setState(() {
      _rebooting = false;
      _receiptStatus = widget.connected ? status : null;
    });
  }

  String? _receiptMessage(AppLocalizations s) => switch (_receiptStatus) {
    null => null,
    'QUEUED' => s.restartWatchQueued,
    'REJECTED' => s.restartWatchRejected,
    _ => s.restartWatchUnavailable,
  };

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final canTap = widget.connected && !_rebooting;
    final subtitle = _receiptMessage(s);
    return IosListTile(
      key: const ValueKey('restart-watch-tile'),
      title: s.restartWatchTitle,
      subtitle: subtitle,
      subtitleColor: subtitle == null
          ? null
          : (_receiptStatus == 'QUEUED'
                ? IosColors.systemGreen
                : IosColors.systemRed),
      trailing: _rebooting ? const CupertinoActivityIndicator() : null,
      showChevron: false,
      enabled: canTap,
      onTap: canTap ? _confirmAndReboot : null,
    );
  }
}
