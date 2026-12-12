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

typedef _GesturesSlice = ({
  NativeWatchSettings settings,
  bool hasPair,
  WatchFeatures features,
});

/// Native Apple Watch Gestures settings screen (`NanoPreferencesSync`).
///
/// Preserves exact watchOS integer contracts:
/// - `ALL_HAND_GESTURES`, `DOUBLE_TAP_ENABLED`, `WRIST_FLICK_ENABLED`: `INTEGER {0, 1}`
/// - `DOUBLE_TAP_PLAYBACK_ACTION`: `INTEGER {0 = Play / Pause, 1 = Skip}`
/// - `DOUBLE_TAP_SMART_STACK_ACTION`: `INTEGER {1 = Advance, 2 = Select}` (never `0`)
class GesturesScreen extends StatefulWidget {
  const GesturesScreen({super.key});

  @override
  State<GesturesScreen> createState() => _GesturesScreenState();
}

class _GesturesScreenState extends State<GesturesScreen>
    with WatchSettingsScreenControllerMixin<GesturesScreen> {
  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final slice = context.select<WatchProvider, _GesturesSlice>(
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
        title: s.gesturesTitle,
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
            header: s.gesturesHandSection,
            footer: s.gesturesHandFooter,
            children: [
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.allHandGestures,
                title: s.gesturesAllHandGestures,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
                trueValue: 1,
                falseValue: 0,
              ),
            ],
          ),
          ListenableBuilder(
            listenable: watchSettingsController,
            builder: (context, _) {
              final doubleTapState = watchSettingsController.effectiveInt(
                NativeWatchSetting.doubleTapEnabled,
                slice.settings,
              );
              final doubleTapSubEnabled = doubleTapState != 0;
              return IosListSection(
                header: s.doubleTap,
                footer: s.gesturesDoubleTapFooter,
                children: [
                  WatchSettingSwitchRow(
                    setting: NativeWatchSetting.doubleTapEnabled,
                    title: s.doubleTap,
                    controller: watchSettingsController,
                    settings: slice.settings,
                    provider: provider,
                    trueValue: 1,
                    falseValue: 0,
                  ),
                  WatchSettingPickerRow<int>(
                    setting: NativeWatchSetting.doubleTapPlaybackAction,
                    title: s.gesturesDoubleTapPlayback,
                    enabled: doubleTapSubEnabled,
                    controller: watchSettingsController,
                    settings: slice.settings,
                    provider: provider,
                    options: [
                      WatchSettingOption(
                        value: 0,
                        title: s.gesturesDoubleTapPlayPause,
                      ),
                      WatchSettingOption(
                        value: 1,
                        title: s.gesturesDoubleTapSkip,
                      ),
                    ],
                  ),
                  WatchSettingPickerRow<int>(
                    setting: NativeWatchSetting.doubleTapSmartStackAction,
                    title: s.gesturesDoubleTapSmartStack,
                    enabled: doubleTapSubEnabled,
                    controller: watchSettingsController,
                    settings: slice.settings,
                    provider: provider,
                    options: [
                      WatchSettingOption(
                        value: 1,
                        title: s.gesturesDoubleTapAdvance,
                      ),
                      WatchSettingOption(
                        value: 2,
                        title: s.gesturesDoubleTapSelect,
                      ),
                    ],
                  ),
                  WatchSettingSwitchRow(
                    setting: NativeWatchSetting.ignoreGesturesVisionPro,
                    title: s.gesturesIgnoreVisionPro,
                    controller: watchSettingsController,
                    settings: slice.settings,
                    provider: provider,
                  ),
                ],
              );
            },
          ),
          IosListSection(
            header: s.gesturesWristCoverSection,
            footer: s.gesturesWristCoverFooter,
            children: [
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.wristFlickEnabled,
                title: s.gesturesWristFlick,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
                trueValue: 1,
                falseValue: 0,
              ),
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.coverToMute,
                title: s.coverToMute,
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
