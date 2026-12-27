import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/native_watch_settings.dart';
import '../../models/watch_app_preferences.dart';
import '../../models/watch_features.dart';
import '../../providers/watch_provider.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_subpage_scaffold.dart';
import '../../widgets/watch_operation_tracker.dart';
import '../../widgets/watch_settings_controls.dart';
import 'watch_app_ui_helpers.dart';

typedef _DisplaySlice = ({
  NativeWatchSettings settings,
  bool hasPair,
  bool connected,
  WatchFeatures features,
  WatchAppPreferencesSnapshot? appPrefs,
});

/// Native Apple Watch Display & Brightness settings screen (`NanoPreferencesSync`).
class DisplayBrightnessScreen extends StatefulWidget {
  const DisplayBrightnessScreen({super.key});

  @override
  State<DisplayBrightnessScreen> createState() =>
      _DisplayBrightnessScreenState();
}

class _DisplayBrightnessScreenState extends State<DisplayBrightnessScreen>
    with WatchSettingsScreenControllerMixin<DisplayBrightnessScreen> {
  late final WatchAppPrefsCommandController _prefsController;

  @override
  void initState() {
    super.initState();
    _prefsController = WatchAppPrefsCommandController(
      provider: context.read<WatchProvider>(),
    )..addListener(_onPrefsControllerChanged);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      final provider = context.read<WatchProvider>();
      if (provider.features.appLayout) {
        unawaited(provider.getWatchAppPreferences());
      }
    });
  }

  void _onPrefsControllerChanged() {
    if (mounted) setState(() {});
  }

  Future<void> _submitPrefDelta(String? payloadJson) {
    return _prefsController.submitDelta(payloadJson);
  }

  @override
  void dispose() {
    _prefsController.removeListener(_onPrefsControllerChanged);
    _prefsController.dispose();
    super.dispose();
  }

  static const Map<String, ({String badge, double previewFontSize})>
  _textSizeStyles = {
    'UICTContentSizeCategoryXS': (badge: 'XS', previewFontSize: 12.0),
    'UICTContentSizeCategoryS': (badge: 'S', previewFontSize: 13.0),
    'UICTContentSizeCategoryL': (badge: 'L', previewFontSize: 14.5),
    'UICTContentSizeCategoryXL': (badge: 'XL', previewFontSize: 16.0),
    'UICTContentSizeCategoryXXL': (badge: 'XXL', previewFontSize: 17.5),
    'UICTContentSizeCategoryXXXL': (badge: 'XXXL', previewFontSize: 19.0),
    'UICTContentSizeCategoryAccessibilityM': (
      badge: 'AX M',
      previewFontSize: 20.5,
    ),
    'UICTContentSizeCategoryAccessibilityL': (
      badge: 'AX L',
      previewFontSize: 22.0,
    ),
    'UICTContentSizeCategoryAccessibilityXL': (
      badge: 'AX XL',
      previewFontSize: 24.0,
    ),
  };

  String _brightnessLabel(AppLocalizations s, Object value) => switch (value) {
    0 => s.displayBrightnessLow,
    1 => s.displayBrightnessMedium,
    2 => s.displayBrightnessHigh,
    _ => s.displayBrightnessMedium,
  };

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final slice = context.select<WatchProvider, _DisplaySlice>(
      (p) => (
        settings: p.nativeSettings,
        hasPair: p.hasPair,
        connected: p.device.isConnected,
        features: p.features,
        appPrefs: p.watchAppPrefsSnapshot,
      ),
    );
    final provider = context.read<WatchProvider>();
    final supported = slice.features.watchSettings || !slice.features.known;
    final brightnessValues = NativeWatchSetting.brightnessLevel.allowedInts!;
    final textSizeValues = NativeWatchSetting.textSize.allowedStrings!;
    final prefs = slice.appPrefs;
    final canEditPrefs =
        slice.features.appLayout &&
        slice.connected &&
        prefs != null &&
        prefs.live &&
        prefs.canEdit &&
        !_prefsController.isBusy;
    final bp =
        prefs?.backlightPrivacy ?? const WatchBacklightPrivacyPreferences();
    final la = prefs?.liveActivities ?? const WatchLiveActivitiesPreferences();
    final prefMessages = WatchOperationMessages(
      queued: s.appPrefsStatusQueued,
      confirmed: s.appPrefsStatusConfirmed,
      rejected: s.appPrefsStatusRejected,
      failed: s.appPrefsStatusFailed,
      unavailable: s.appPrefsStatusUnavailable,
    );
    final prefStatusMessage = _prefsController.showBanner
        ? prefMessages.textFor(_prefsController.phase)
        : null;

    return IosSubpageScaffold(
      title: s.displayBrightnessTitle,
      previousPageTitle: s.myWatch,
      children: [
        WatchSettingStatusBanner(
          controller: watchSettingsController,
          hasPair: slice.hasPair,
          supported: supported,
        ),
        IosListSection(
          header: s.displayBrightnessHeader,
          children: [
            WatchSettingSliderRow.discrete(
              key: const ValueKey('display_brightness_slider'),
              setting: NativeWatchSetting.brightnessLevel,
              controller: watchSettingsController,
              settings: slice.settings,
              provider: provider,
              discreteValues: brightnessValues,
              defaultIndex: 1,
              leading: const Icon(
                CupertinoIcons.sun_min_fill,
                color: IosColors.secondaryLabel,
                size: 18,
              ),
              trailing: const Icon(
                CupertinoIcons.sun_max_fill,
                color: IosColors.label,
                size: 22,
              ),
              valueLabelBuilder: (value) => _brightnessLabel(s, value),
            ),
          ],
        ),
        ListenableBuilder(
          listenable: watchSettingsController,
          builder: (context, _) {
            final alwaysOn = watchSettingsController.effectiveBool(
              NativeWatchSetting.alwaysOnDisplay,
              slice.settings,
            );
            return IosListSection(
              header: s.alwaysOnDisplay,
              footer: s.displayAlwaysOnFooter,
              children: [
                WatchSettingSwitchRow(
                  setting: NativeWatchSetting.alwaysOnDisplay,
                  title: s.alwaysOnDisplay,
                  controller: watchSettingsController,
                  settings: slice.settings,
                  provider: provider,
                ),
                WatchSettingSwitchRow(
                  setting: NativeWatchSetting.alwaysOnHideComplications,
                  title: s.displayAlwaysOnHideComplications,
                  controller: watchSettingsController,
                  settings: slice.settings,
                  provider: provider,
                  enabled: alwaysOn != false,
                ),
              ],
            );
          },
        ),
        IosListSection(
          header: s.displayTextSize,
          children: [
            WatchSettingSliderRow.discrete(
              key: const ValueKey('display_text_size_slider'),
              setting: NativeWatchSetting.textSize,
              controller: watchSettingsController,
              settings: slice.settings,
              provider: provider,
              discreteValues: textSizeValues,
              defaultIndex: 2,
              leading: const Text(
                'A',
                style: TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 13,
                  fontWeight: FontWeight.w500,
                ),
              ),
              trailing: const Text(
                'A',
                style: TextStyle(
                  color: IosColors.label,
                  fontSize: 22,
                  fontWeight: FontWeight.w500,
                ),
              ),
              valueLabelBuilder: (value) =>
                  _textSizeStyles[value]?.badge ?? value.toString(),
              previewBuilder: (context, value) {
                final bold =
                    watchSettingsController.effectiveBool(
                      NativeWatchSetting.boldText,
                      slice.settings,
                    ) ==
                    true;
                final previewSize =
                    _textSizeStyles[value]?.previewFontSize ?? 14.5;
                return Text(
                  s.displayTextSizePreview,
                  style: TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: previewSize,
                    fontWeight: bold ? FontWeight.w700 : FontWeight.w400,
                    height: 1.32,
                  ),
                );
              },
            ),
            WatchSettingSwitchRow(
              setting: NativeWatchSetting.boldText,
              title: s.boldText,
              controller: watchSettingsController,
              settings: slice.settings,
              provider: provider,
            ),
          ],
        ),
        IosListSection(
          header: s.displayWakeSection,
          children: [
            WatchSettingSwitchRow(
              setting: NativeWatchSetting.wakeOnWristRaise,
              title: s.wakeOnWristRaise,
              controller: watchSettingsController,
              settings: slice.settings,
              provider: provider,
            ),
            WatchSettingSwitchRow(
              setting: NativeWatchSetting.wakeOnCrownUp,
              title: s.displayWakeOnCrownUp,
              controller: watchSettingsController,
              settings: slice.settings,
              provider: provider,
            ),
          ],
        ),
        WatchSettingRadioSection<int>(
          header: s.displayWakeDuration,
          footer: s.displayWakeDurationFooter,
          setting: NativeWatchSetting.wakeDuration,
          controller: watchSettingsController,
          settings: slice.settings,
          provider: provider,
          options: [
            WatchSettingOption(value: 15, title: s.displayWakeFor15Seconds),
            WatchSettingOption(value: 70, title: s.displayWakeFor70Seconds),
          ],
        ),
        if (slice.features.appLayout) ...[
          if (prefStatusMessage != null)
            WatchStatusBanner.feedback(
              text: prefStatusMessage,
              isError: _prefsController.isError,
              pending: _prefsController.isPending,
            ),
          IosListSection(
            header: s.displayAlwaysOnPrivacyHeader,
            footer: s.displayAlwaysOnPrivacyFooter,
            children: [
              IosListTile(
                key: const ValueKey('display_global_privacy_app'),
                title: s.appPrefsHideAppData,
                showChevron: false,
                trailing: CupertinoSwitch(
                  value: bp.globalPrivateForApp,
                  activeTrackColor: IosColors.systemGreen,
                  onChanged: canEditPrefs
                      ? (v) => unawaited(
                          _submitPrefDelta(
                            WatchAppPreferencesSnapshot.encodeBacklightPrivacyGlobalDelta(
                              privateForApp: v,
                              privateForNotification:
                                  bp.globalPrivateForNotification,
                              privateForLiveActivities:
                                  bp.globalPrivateForLiveActivities,
                            ),
                          ),
                        )
                      : null,
                ),
              ),
              IosListTile(
                key: const ValueKey('display_global_privacy_notif'),
                title: s.appPrefsHideNotifications,
                showChevron: false,
                trailing: CupertinoSwitch(
                  value: bp.globalPrivateForNotification,
                  activeTrackColor: IosColors.systemGreen,
                  onChanged: canEditPrefs
                      ? (v) => unawaited(
                          _submitPrefDelta(
                            WatchAppPreferencesSnapshot.encodeBacklightPrivacyGlobalDelta(
                              privateForApp: bp.globalPrivateForApp,
                              privateForNotification: v,
                              privateForLiveActivities:
                                  bp.globalPrivateForLiveActivities,
                            ),
                          ),
                        )
                      : null,
                ),
              ),
              IosListTile(
                key: const ValueKey('display_global_privacy_la'),
                title: s.appPrefsHideLiveActivities,
                showChevron: false,
                trailing: CupertinoSwitch(
                  value: bp.globalPrivateForLiveActivities,
                  activeTrackColor: IosColors.systemGreen,
                  onChanged: canEditPrefs
                      ? (v) => unawaited(
                          _submitPrefDelta(
                            WatchAppPreferencesSnapshot.encodeBacklightPrivacyGlobalDelta(
                              privateForApp: bp.globalPrivateForApp,
                              privateForNotification:
                                  bp.globalPrivateForNotification,
                              privateForLiveActivities: v,
                            ),
                          ),
                        )
                      : null,
                ),
              ),
            ],
          ),
          IosListSection(
            header: s.displayLiveActivitiesHeader,
            children: [
              IosListTile(
                key: const ValueKey('display_global_la_allow'),
                title: s.appPrefsAllowLiveActivities,
                showChevron: false,
                trailing: CupertinoSwitch(
                  value: la.globalAllow,
                  activeTrackColor: IosColors.systemGreen,
                  onChanged: canEditPrefs
                      ? (v) => unawaited(
                          _submitPrefDelta(
                            WatchAppPreferencesSnapshot.encodeLiveActivitiesGlobalDelta(
                              allow: v,
                              autoLaunch: la.globalAutoLaunch,
                            ),
                          ),
                        )
                      : null,
                ),
              ),
              IosListTile(
                key: const ValueKey('display_global_la_autolaunch'),
                title: s.displayAutoLaunchLiveActivities,
                showChevron: false,
                trailing: CupertinoSwitch(
                  value: la.globalAutoLaunch,
                  activeTrackColor: IosColors.systemGreen,
                  onChanged: canEditPrefs
                      ? (v) => unawaited(
                          _submitPrefDelta(
                            WatchAppPreferencesSnapshot.encodeLiveActivitiesGlobalDelta(
                              allow: la.globalAllow,
                              autoLaunch: v,
                            ),
                          ),
                        )
                      : null,
                ),
              ),
            ],
          ),
        ],
      ],
    );
  }
}
