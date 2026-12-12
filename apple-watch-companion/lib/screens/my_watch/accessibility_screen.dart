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

typedef _AccessibilitySlice = ({
  NativeWatchSettings settings,
  bool hasPair,
  WatchFeatures features,
});

/// Native Apple Watch Accessibility settings screen (`NanoPreferencesSync`).
class AccessibilityScreen extends StatefulWidget {
  const AccessibilityScreen({super.key});

  @override
  State<AccessibilityScreen> createState() => _AccessibilityScreenState();
}

class _AccessibilityScreenState extends State<AccessibilityScreen>
    with WatchSettingsScreenControllerMixin<AccessibilityScreen> {
  static String _formatAudioBalance(AppLocalizations s, Object value) {
    final balance = (value is num ? value.toDouble() : 0.5).clamp(0.0, 1.0);
    final offset = ((balance - 0.5) * 200).round();
    if (offset == 0) return s.accessibilityAudioBalanceCenter;
    if (offset < 0) return s.accessibilityAudioBalanceLeft(-offset);
    return s.accessibilityAudioBalanceRight(offset);
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final slice = context.select<WatchProvider, _AccessibilitySlice>(
      (p) => (
        settings: p.nativeSettings,
        hasPair: p.hasPair,
        features: p.features,
      ),
    );
    final provider = context.read<WatchProvider>();
    final supported = slice.features.watchSettings || !slice.features.known;
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.accessibilityTitle,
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
          IosListSection(
            header: s.accessibilityVisionSection,
            footer: s.accessibilityVisionFooter,
            children: [
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.zoomEnabled,
                title: s.accessibilityZoom,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.grayscaleDisplay,
                title: s.accessibilityGrayscale,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.reduceTransparency,
                title: s.accessibilityReduceTransparency,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.increaseContrast,
                title: s.accessibilityIncreaseContrast,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.onOffLabels,
                title: s.accessibilityOnOffLabels,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.buttonShapes,
                title: s.accessibilityButtonShapes,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.minimumBrightness,
                title: s.accessibilityMinimumBrightness,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
            ],
          ),
          IosListSection(
            header: s.accessibilityMotionSection,
            footer: s.accessibilityMotionFooter,
            children: [
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.reduceMotion,
                title: s.accessibilityReduceMotion,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.autoplayMessageEffects,
                title: s.accessibilityAutoplayMessageEffects,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
            ],
          ),
          IosListSection(
            header: s.accessibilityHearingSection,
            footer: s.accessibilityAudioBalanceFooter,
            children: [
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.monoAudio,
                title: s.accessibilityMonoAudio,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
              WatchSettingSliderRow.continuous(
                key: const ValueKey('accessibility_audio_balance_slider'),
                setting: NativeWatchSetting.audioBalance,
                title: s.accessibilityAudioBalance,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
                min: 0.0,
                max: 1.0,
                defaultValue: 0.5,
                divisions: 20,
                leading: Text(
                  s.accessibilityAudioBalanceLeftShort,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 14,
                    fontWeight: FontWeight.w600,
                  ),
                ),
                trailing: Text(
                  s.accessibilityAudioBalanceRightShort,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 14,
                    fontWeight: FontWeight.w600,
                  ),
                ),
                valueLabelBuilder: (value) => _formatAudioBalance(s, value),
              ),
            ],
          ),
          IosListSection(
            header: s.accessibilityMotorSection,
            footer: s.accessibilityMotorFooter,
            children: [
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.assistiveTouch,
                title: s.accessibilityAssistiveTouch,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
              WatchSettingPickerRow<int>(
                setting: NativeWatchSetting.quickActions,
                title: s.accessibilityQuickActions,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
                options: [
                  WatchSettingOption(
                    value: 0,
                    title: s.accessibilityQuickActionsWhenAssistiveTouch,
                  ),
                  WatchSettingOption(
                    value: 1,
                    title: s.accessibilityQuickActionsOn,
                  ),
                  WatchSettingOption(
                    value: 2,
                    title: s.accessibilityQuickActionsOff,
                  ),
                ],
              ),
            ],
          ),
        ],
      ),
    );
  }
}
