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

typedef _SoundsHapticsSlice = ({
  NativeWatchSettings settings,
  bool hasPair,
  WatchFeatures features,
});

/// Native Apple Watch Sounds & Haptics settings screen (`NanoPreferencesSync`).
///
/// Covers NPS-backed haptic and gesture settings (`CROWN_HAPTICS`,
/// `PROMINENT_HAPTIC`, `COVER_TO_MUTE`) and surfaces an honest notice that live
/// Silent Mode, Alert Volume, and Haptic Alert Strength are managed directly on
/// Apple Watch via Apple's separate `NanoAudioControl` protocol.
class SoundsHapticsScreen extends StatefulWidget {
  const SoundsHapticsScreen({super.key});

  @override
  State<SoundsHapticsScreen> createState() => _SoundsHapticsScreenState();
}

class _SoundsHapticsScreenState extends State<SoundsHapticsScreen>
    with WatchSettingsScreenControllerMixin<SoundsHapticsScreen> {
  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final slice = context.select<WatchProvider, _SoundsHapticsSlice>(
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
        title: s.soundsHapticsTitle,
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
            header: s.soundsHapticsSection,
            footer: s.soundsHapticsFooter,
            children: [
              // Logical polarity (`true = ON`, `false = OFF`); the bridge codec
              // handles wire inversion of `CSLDisableDetents`.
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.crownHaptics,
                title: s.crownHaptics,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.prominentHaptic,
                title: s.soundsProminentHaptic,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
            ],
          ),
          IosListSection(
            header: s.soundsGesturesSection,
            footer: s.notificationCoverToMuteDescription,
            children: [
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.coverToMute,
                title: s.coverToMute,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
            ],
          ),
          IosListSection(
            children: [
              Padding(
                key: const ValueKey('sounds_audio_control_info_card'),
                padding: const EdgeInsets.all(16),
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Container(
                      width: 30,
                      height: 30,
                      decoration: BoxDecoration(
                        color: IosColors.systemPink.withValues(alpha: 0.18),
                        borderRadius: BorderRadius.circular(8),
                      ),
                      child: const Icon(
                        CupertinoIcons.speaker_2_fill,
                        color: IosColors.systemPink,
                        size: 16,
                      ),
                    ),
                    const SizedBox(width: 12),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            s.soundsAudioControlTitle,
                            style: const TextStyle(
                              color: IosColors.label,
                              fontSize: 15,
                              fontWeight: FontWeight.w600,
                              letterSpacing: -0.24,
                            ),
                          ),
                          const SizedBox(height: 4),
                          Text(
                            s.soundsAudioControlNotice,
                            style: const TextStyle(
                              color: IosColors.secondaryLabel,
                              fontSize: 13,
                              height: 1.38,
                              letterSpacing: -0.08,
                            ),
                          ),
                        ],
                      ),
                    ),
                  ],
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }
}
