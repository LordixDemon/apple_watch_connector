import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';

class GestureGuideScreen extends StatelessWidget {
  const GestureGuideScreen({super.key});

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);
    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.gesturesControls,
        previousPageTitle: s.discover,
      ),
      child: ListView(
        padding: EdgeInsets.only(
          top: MediaQuery.paddingOf(context).top + 66,
          bottom: bottomClearance,
        ),
        children: [
          Padding(
            padding: const EdgeInsets.symmetric(
              horizontal: CompanionSpacing.pageInset,
            ),
            child: Container(
              padding: const EdgeInsets.all(20),
              decoration: BoxDecoration(
                gradient: const LinearGradient(
                  colors: [
                    IosColors.tertiarySystemBackground,
                    IosColors.secondarySystemBackground,
                  ],
                  begin: Alignment.topLeft,
                  end: Alignment.bottomRight,
                ),
                borderRadius: BorderRadius.circular(
                  CompanionSpacing.cardRadius,
                ),
                border: Border.all(
                  color: IosColors.cardSpecularBorder,
                  width: 0.5,
                ),
              ),
              child: Column(
                children: [
                  const Icon(
                    CupertinoIcons.hand_raised_fill,
                    color: IosColors.systemOrange,
                    size: 48,
                  ),
                  const SizedBox(height: 12),
                  Text(
                    s.appleWatchUltra2Controls,
                    textAlign: TextAlign.center,
                    style: const TextStyle(
                      color: IosColors.label,
                      fontSize: 20,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                  const SizedBox(height: 6),
                  Text(
                    s.useDoubleTapTheDigitalCrownAndTheOrange,
                    textAlign: TextAlign.center,
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 14,
                    ),
                  ),
                ],
              ),
            ),
          ),
          const SizedBox(height: 16),
          IosListSection(
            header: s.essentialGestures,
            children: [
              IosListTile(
                icon: CupertinoIcons.hand_point_right_fill,
                iconBackgroundColor: IosColors.systemBlue,
                title: s.doubleTap,
                subtitle: s.tapYourIndexFingerAndThumbTogetherTwiceTo,
                showChevron: false,
              ),
              IosListTile(
                icon: CupertinoIcons.circle,
                iconBackgroundColor: IosColors.systemOrange,
                title: s.digitalCrown,
                subtitle: s.turnToScrollThroughListsAndZoomOrPress,
                showChevron: false,
              ),
              IosListTile(
                icon: CupertinoIcons.slider_horizontal_below_rectangle,
                iconBackgroundColor: IosColors.actionButtonOrange,
                title: s.orangeActionButton,
                subtitle: s.startAWorkoutMarkAWaypointOrHoldTo,
                showChevron: false,
              ),
              IosListTile(
                icon: CupertinoIcons.drop_fill,
                iconBackgroundColor: IosColors.systemTeal,
                title: s.waterLock,
                subtitle: s.preventsAccidentalTouchesInWaterUseTheDigitalCrown,
                showChevron: false,
              ),
            ],
          ),
        ],
      ),
    );
  }
}
