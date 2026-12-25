import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/native_watch_settings.dart';
import '../../models/notification_relay_state.dart';
import '../../models/watch_features.dart';
import '../../providers/watch_provider.dart';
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
});

class GeneralSettingsScreen extends StatefulWidget {
  const GeneralSettingsScreen({super.key});

  @override
  State<GeneralSettingsScreen> createState() => _GeneralSettingsScreenState();
}

class _GeneralSettingsScreenState extends State<GeneralSettingsScreen>
    with WatchSettingsScreenControllerMixin<GeneralSettingsScreen> {
  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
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
      );
    });
    final provider = context.read<WatchProvider>();
    final features = slice.features;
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
