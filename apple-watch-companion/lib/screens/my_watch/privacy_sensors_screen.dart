import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/native_watch_settings.dart';
import '../../models/watch_features.dart';
import '../../providers/watch_provider.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import '../../widgets/watch_settings_controls.dart';

typedef _PrivacySensorsSlice = ({
  NativeWatchSettings settings,
  bool hasPair,
  WatchFeatures features,
});

/// Native Apple Watch Privacy & Health Sensors screen (`NanoPreferencesSync`).
class PrivacySensorsScreen extends StatefulWidget {
  const PrivacySensorsScreen({super.key});

  @override
  State<PrivacySensorsScreen> createState() => _PrivacySensorsScreenState();
}

class _PrivacySensorsScreenState extends State<PrivacySensorsScreen>
    with WatchSettingsScreenControllerMixin<PrivacySensorsScreen> {
  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final slice = context.select<WatchProvider, _PrivacySensorsSlice>(
      (p) => (
        settings: p.nativeSettings,
        hasPair: p.hasPair,
        features: p.features,
      ),
    );
    final provider = context.read<WatchProvider>();
    final supported = slice.features.watchSettings || !slice.features.known;
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);
    final highHrValues = NativeWatchSetting.highHrAlertBpm.allowedInts!;
    final lowHrValues = NativeWatchSetting.lowHrAlertBpm.allowedInts!;

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.privacySensorsTitle,
        previousPageTitle: s.myWatch,
      ),
      child: ListView(
        padding: EdgeInsets.only(
          top: MediaQuery.paddingOf(context).top + 66,
          bottom: bottomClearance,
        ),
        children: [
          WatchSettingStatusBanner(
            controller: watchSettingsController,
            hasPair: slice.hasPair,
            supported: supported,
          ),
          ListenableBuilder(
            listenable: watchSettingsController,
            builder: (context, _) {
              final highHrEnabled = watchSettingsController.effectiveBool(
                NativeWatchSetting.highHrAlertEnabled,
                slice.settings,
              );
              final lowHrEnabled = watchSettingsController.effectiveBool(
                NativeWatchSetting.lowHrAlertEnabled,
                slice.settings,
              );
              return IosListSection(
                header: s.privacyHeartSection,
                footer: s.privacyHeartFooter,
                children: [
                  WatchSettingSwitchRow(
                    setting: NativeWatchSetting.heartRateSensor,
                    title: s.heartRate,
                    controller: watchSettingsController,
                    settings: slice.settings,
                    provider: provider,
                  ),
                  WatchSettingSwitchRow(
                    setting: NativeWatchSetting.highHrAlertEnabled,
                    title: s.highHeartRateNotifications,
                    controller: watchSettingsController,
                    settings: slice.settings,
                    provider: provider,
                  ),
                  WatchSettingPickerRow<int>(
                    setting: NativeWatchSetting.highHrAlertBpm,
                    title: s.privacyHighHrThreshold,
                    enabled: highHrEnabled != false,
                    controller: watchSettingsController,
                    settings: slice.settings,
                    provider: provider,
                    options: [
                      for (final bpm in highHrValues)
                        WatchSettingOption(
                          value: bpm,
                          title: s.privacyHrBpmValue(bpm),
                        ),
                    ],
                  ),
                  WatchSettingSwitchRow(
                    setting: NativeWatchSetting.lowHrAlertEnabled,
                    title: s.lowHeartRateNotifications,
                    controller: watchSettingsController,
                    settings: slice.settings,
                    provider: provider,
                  ),
                  WatchSettingPickerRow<int>(
                    setting: NativeWatchSetting.lowHrAlertBpm,
                    title: s.privacyLowHrThreshold,
                    enabled: lowHrEnabled != false,
                    controller: watchSettingsController,
                    settings: slice.settings,
                    provider: provider,
                    options: [
                      for (final bpm in lowHrValues)
                        WatchSettingOption(
                          value: bpm,
                          title: s.privacyHrBpmValue(bpm),
                        ),
                    ],
                  ),
                  WatchSettingSwitchRow(
                    setting: NativeWatchSetting.irregularRhythmNotifications,
                    title: s.privacyIrregularRhythmNotifications,
                    controller: watchSettingsController,
                    settings: slice.settings,
                    provider: provider,
                  ),
                  WatchSettingSwitchRow(
                    setting: NativeWatchSetting.cardioFitnessNotifications,
                    title: s.privacyCardioFitnessNotifications,
                    controller: watchSettingsController,
                    settings: slice.settings,
                    provider: provider,
                  ),
                ],
              );
            },
          ),
          IosListSection(
            header: s.privacyHealthSensorsSection,
            footer: s.privacyHealthSensorsFooter,
            children: [
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.fitnessTracking,
                title: s.privacyFitnessTracking,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.respiratoryRate,
                title: s.healthRespiratoryRate,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.timeInDaylight,
                title: s.privacyTimeInDaylight,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
            ],
          ),
          ListenableBuilder(
            listenable: watchSettingsController,
            builder: (context, _) {
              final bloodOxygenEnabled = watchSettingsController.effectiveBool(
                NativeWatchSetting.bloodOxygenEnabled,
                slice.settings,
              );
              return IosListSection(
                header: s.bloodOxygen,
                footer: s.privacyBloodOxygenFooter,
                children: [
                  // Logical polarity (`true = ON`, `false = OFF`); the bridge
                  // codec handles wire inversion of `OxygenSaturationDisabled`.
                  WatchSettingSwitchRow(
                    setting: NativeWatchSetting.bloodOxygenEnabled,
                    title: s.privacyBloodOxygenMeasurements,
                    controller: watchSettingsController,
                    settings: slice.settings,
                    provider: provider,
                  ),
                  WatchSettingSwitchRow(
                    setting: NativeWatchSetting.bloodOxygenInSleep,
                    title: s.privacyBloodOxygenInSleep,
                    enabled: bloodOxygenEnabled != false,
                    controller: watchSettingsController,
                    settings: slice.settings,
                    provider: provider,
                  ),
                  WatchSettingSwitchRow(
                    setting: NativeWatchSetting.bloodOxygenInTheater,
                    title: s.privacyBloodOxygenInTheater,
                    enabled: bloodOxygenEnabled != false,
                    controller: watchSettingsController,
                    settings: slice.settings,
                    provider: provider,
                  ),
                ],
              );
            },
          ),
          IosListSection(
            header: s.privacyLockScreenSection,
            footer: s.privacyShowComplicationsLockedFooter,
            children: [
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.showComplicationsWhenLocked,
                title: s.privacyShowComplicationsWhenLocked,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
            ],
          ),
        ],
      ),
    );
  }
}
