import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/native_watch_settings.dart';
import '../../models/watch_features.dart';
import '../../providers/watch_provider.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/apple_watch_case_frame.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import '../../widgets/watch_settings_controls.dart';

typedef _OrientationSlice = ({
  NativeWatchSettings settings,
  bool hasPair,
  WatchFeatures features,
});

/// Native Apple Watch Orientation screen (`RIGHT_WRIST` & `INVERT_SCREEN`).
///
/// watchOS polarity (`com.apple.nano`):
/// - `RIGHT_WRIST` (`wornOnRightArm`): `false` = Left Wrist, `true` = Right Wrist
/// - `INVERT_SCREEN` (`invertUI`): `false` = Digital Crown on Right Side (default),
///   `true` = 180° rotated screen (Digital Crown on Left Side).
class OrientationScreen extends StatefulWidget {
  const OrientationScreen({super.key});

  @override
  State<OrientationScreen> createState() => _OrientationScreenState();
}

class _OrientationScreenState extends State<OrientationScreen>
    with WatchSettingsScreenControllerMixin<OrientationScreen> {
  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final slice = context.select<WatchProvider, _OrientationSlice>(
      (p) => (
        settings: p.nativeSettings,
        hasPair: p.hasPair,
        features: p.features,
      ),
    );
    final provider = context.read<WatchProvider>();
    final supported = slice.features.watchSettings || !slice.features.known;
    final finish = AppleWatchFinish.maybeOf(context);
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.watchOrientationTitle,
        previousPageTitle: s.general,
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
              final rightWrist = watchSettingsController.effectiveBool(
                NativeWatchSetting.rightWrist,
                slice.settings,
              );
              final crownOnLeft = watchSettingsController.effectiveBool(
                NativeWatchSetting.invertScreen,
                slice.settings,
              );
              final wristLabel = switch (rightWrist) {
                true => s.rightWrist,
                false => s.leftWrist,
                null => s.notReceived,
              };
              final crownLabel = switch (crownOnLeft) {
                true => s.orientationCrownOnLeft,
                false => s.orientationCrownOnRight,
                null => s.notReceived,
              };
              return IosListSection(
                children: [
                  Padding(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 16,
                      vertical: 18,
                    ),
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        _WatchOrientationDiagram(
                          crownOnLeft: crownOnLeft == true,
                          finish: finish,
                        ),
                        const SizedBox(height: 12),
                        Text(
                          '$wristLabel · $crownLabel',
                          textAlign: TextAlign.center,
                          style: const TextStyle(
                            color: IosColors.secondaryLabel,
                            fontSize: 13,
                            letterSpacing: -0.08,
                          ),
                        ),
                      ],
                    ),
                  ),
                ],
              );
            },
          ),
          WatchSettingRadioSection<bool>(
            header: s.orientationWearWatchOn,
            setting: NativeWatchSetting.rightWrist,
            controller: watchSettingsController,
            settings: slice.settings,
            provider: provider,
            options: [
              WatchSettingOption(value: false, title: s.leftWrist),
              WatchSettingOption(value: true, title: s.rightWrist),
            ],
          ),
          WatchSettingRadioSection<bool>(
            header: s.digitalCrown,
            footer: s.orientationFooter,
            setting: NativeWatchSetting.invertScreen,
            controller: watchSettingsController,
            settings: slice.settings,
            provider: provider,
            options: [
              WatchSettingOption(value: true, title: s.orientationCrownOnLeft),
              WatchSettingOption(
                value: false,
                title: s.orientationCrownOnRight,
              ),
            ],
          ),
        ],
      ),
    );
  }
}

/// Visual Apple Watch diagram whose Digital Crown moves smoothly between the
/// right edge (`INVERT_SCREEN = false`) and left edge (`INVERT_SCREEN = true`).
class _WatchOrientationDiagram extends StatelessWidget {
  final bool crownOnLeft;
  final AppleWatchFinish finish;

  const _WatchOrientationDiagram({
    required this.crownOnLeft,
    required this.finish,
  });

  @override
  Widget build(BuildContext context) {
    final ultra = finish == AppleWatchFinish.titaniumUltra;
    const caseW = 68.0;
    const caseH = 82.0;
    const bandH = 18.0;
    const crownW = 7.0;
    const crownH = 18.0;
    const sideW = 4.5;
    const sideH = 15.0;
    const totalW = caseW + crownW * 2 + 8;
    const totalH = caseH + bandH * 2;
    const caseLeft = (totalW - caseW) / 2;

    return SizedBox(
      key: ValueKey('orientation_diagram_${crownOnLeft ? 'left' : 'right'}'),
      width: totalW,
      height: totalH,
      child: Stack(
        alignment: Alignment.center,
        children: [
          // Top band stub
          Positioned(
            top: 0,
            width: caseW * 0.56,
            height: bandH + 8,
            child: DecoratedBox(
              decoration: BoxDecoration(
                color: IosColors.watchBandDark,
                borderRadius: BorderRadius.vertical(top: Radius.circular(8)),
              ),
            ),
          ),
          // Bottom band stub
          Positioned(
            bottom: 0,
            width: caseW * 0.56,
            height: bandH + 8,
            child: DecoratedBox(
              decoration: BoxDecoration(
                color: IosColors.watchBandDark,
                borderRadius: BorderRadius.vertical(bottom: Radius.circular(8)),
              ),
            ),
          ),
          // Animated Digital Crown (top-right normally, bottom-left when rotated 180°)
          AnimatedPositioned(
            duration: const Duration(milliseconds: 220),
            curve: Curves.easeOutCubic,
            left: crownOnLeft ? caseLeft - crownW + 1 : caseLeft + caseW - 1,
            top: crownOnLeft
                ? bandH + caseH * 0.54
                : bandH + caseH * 0.18,
            width: crownW,
            height: crownH,
            child: DecoratedBox(
              decoration: BoxDecoration(
                color: IosColors.systemOrange,
                borderRadius: BorderRadius.horizontal(
                  left: crownOnLeft ? const Radius.circular(4) : Radius.zero,
                  right: crownOnLeft ? Radius.zero : const Radius.circular(4),
                ),
              ),
            ),
          ),
          // Animated Side Button (below crown normally, above crown when rotated 180°)
          AnimatedPositioned(
            duration: const Duration(milliseconds: 220),
            curve: Curves.easeOutCubic,
            left: crownOnLeft ? caseLeft - sideW + 1 : caseLeft + caseW - 1,
            top: crownOnLeft
                ? bandH + caseH * 0.24
                : bandH + caseH * 0.54,
            width: sideW,
            height: sideH,
            child: DecoratedBox(
              decoration: BoxDecoration(
                color: IosColors.systemGray2,
                borderRadius: BorderRadius.horizontal(
                  left: crownOnLeft ? const Radius.circular(3) : Radius.zero,
                  right: crownOnLeft ? Radius.zero : const Radius.circular(3),
                ),
              ),
            ),
          ),
          // Watch metallic case & screen
          Positioned(
            left: caseLeft,
            top: bandH,
            width: caseW,
            height: caseH,
            child: DecoratedBox(
              decoration: BoxDecoration(
                gradient: LinearGradient(
                  begin: Alignment.topLeft,
                  end: Alignment.bottomRight,
                  colors: ultra
                      ? const [
                          IosColors.watchCaseTitaniumLight,
                          IosColors.watchCaseTitaniumMid,
                          IosColors.watchCaseTitaniumDark,
                        ]
                      : const [
                          IosColors.watchCaseDarkLight,
                          IosColors.watchCaseDarkMid,
                          IosColors.watchCaseDarkShadow,
                        ],
                ),
                borderRadius: BorderRadius.circular(18),
                border: Border.all(
                  color: IosColors.glassSpecularBorderSoft,
                  width: 0.75,
                ),
              ),
              child: Padding(
                padding: const EdgeInsets.all(5.5),
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    color: CupertinoColors.black,
                    borderRadius: BorderRadius.circular(13),
                  ),
                  child: const Center(
                    child: Text(
                      '10:09',
                      style: TextStyle(
                        color: IosColors.label,
                        fontSize: 15,
                        fontWeight: FontWeight.w600,
                        letterSpacing: -0.3,
                      ),
                    ),
                  ),
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }
}
