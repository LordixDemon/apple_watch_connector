import '../../l10n/strings.dart';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../models/watch_face.dart';
import '../../models/watch_features.dart';
import '../../providers/watch_connection_provider.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/apple_watch_case_frame.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import '../../widgets/watch_face_view.dart';
import '../connection/watch_connection_screen.dart';
import '../connection/watch_diagnostics_screen.dart';
import '../my_watch/notifications_screen.dart';
import '../my_watch/software_update_screen.dart';
import 'gesture_guide_screen.dart';

class DiscoverTab extends StatelessWidget {
  const DiscoverTab({super.key});

  static final DateTime _heroDisplayTime = DateTime(2026, 1, 1, 10, 9, 30);

  static const WatchFace _heroFace = WatchFace(
    id: 'discover-hero-wayfinder',
    title: 'Wayfinder',
    collection: 'Discover',
    family: WatchFaceFamily.wayfinder,
    primaryColor: IosColors.systemOrange,
    accentColor: IosColors.ultraOrange,
    bezelStyle: BezelStyle.elevation,
    complications: {},
  );

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final features = context.select<WatchConnectionProvider, WatchFeatures>(
      (c) => c.state.features,
    );
    final productType = context.select<WatchConnectionProvider, String?>(
      (c) => c.state.productType,
    );
    final finish = productType == null
        ? AppleWatchFinish.titaniumUltra
        : AppleWatchFinish.forProductType(productType);
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);
    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      child: CustomScrollView(
        physics: const BouncingScrollPhysics(
          parent: AlwaysScrollableScrollPhysics(),
        ),
        slivers: [
          CupertinoSliverNavigationBar(
            largeTitle: Text(s.discover),
            backgroundColor: IosColors.barBackground,
            border: null,
          ),
          SliverToBoxAdapter(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                const SizedBox(height: 10),
                Padding(
                  padding: const EdgeInsets.symmetric(
                    horizontal: CompanionSpacing.pageInset,
                  ),
                  child: _DiscoverHeroCard(
                    kicker: s.newInWatchos11,
                    title: s.appleWatchUltra2OnAndroid,
                    description:
                        s.syncNotificationsCallsWorkoutsAndWatchFacesWithYour,
                    finish: finish,
                  ),
                ),
                const SizedBox(height: 6),
                IosListSection(
                  header: s.guidesTips,
                  children: [
                    IosListTile(
                      icon: CupertinoIcons.hand_point_right_fill,
                      iconBackgroundColor: IosColors.systemBlue,
                      title: s.gesturesControls,
                      subtitle: s.doubleTapDigitalCrownAndActionButton,
                      onTap: () {
                        Navigator.of(context).push(
                          CupertinoPageRoute(
                            builder: (_) => const GestureGuideScreen(),
                          ),
                        );
                      },
                    ),
                    IosListTile(
                      icon: CupertinoIcons.link,
                      iconBackgroundColor: IosColors.systemOrange,
                      title: s.watchConnection,
                      subtitle: s.watchConnectionSubtitle,
                      onTap: () {
                        Navigator.of(context).push(
                          CupertinoPageRoute(
                            builder: (_) => const WatchConnectionScreen(),
                          ),
                        );
                      },
                    ),
                    if (features.notifications)
                      IosListTile(
                        icon: CupertinoIcons.bell_fill,
                        iconBackgroundColor: IosColors.systemRed,
                        title: s.notificationMirroring,
                        subtitle: s.setUpSmsCallsAndMessagingApps,
                        onTap: () {
                          Navigator.of(context).push(
                            CupertinoPageRoute(
                              builder: (_) => NotificationsScreen(
                                previousPageTitle: s.discover,
                              ),
                            ),
                          );
                        },
                      ),
                    if (features.softwareUpdates)
                      IosListTile(
                        icon: CupertinoIcons.arrow_down_circle_fill,
                        iconBackgroundColor: IosColors.systemGray,
                        title: s.softwareUpdate,
                        onTap: () {
                          Navigator.of(context).push(
                            CupertinoPageRoute(
                              builder: (_) => SoftwareUpdateScreen(
                                previousPageTitle: s.discover,
                              ),
                            ),
                          );
                        },
                      ),
                  ],
                ),
                IosListSection(
                  header: s.resources,
                  children: [
                    IosListTile(
                      icon: CupertinoIcons.waveform_path_ecg,
                      iconBackgroundColor: IosColors.systemGreen,
                      title: s.halSupportDiagnostics,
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
          ),
          SliverToBoxAdapter(child: SizedBox(height: bottomClearance)),
        ],
      ),
    );
  }
}

class _DiscoverHeroCard extends StatelessWidget {
  final String kicker;
  final String title;
  final String description;
  final AppleWatchFinish finish;

  const _DiscoverHeroCard({
    required this.kicker,
    required this.title,
    required this.description,
    required this.finish,
  });

  @override
  Widget build(BuildContext context) {
    final textScale = MediaQuery.textScalerOf(context).scale(16) / 16;
    return Container(
      padding: const EdgeInsets.all(20),
      decoration: BoxDecoration(
        gradient: const LinearGradient(
          colors: [Color(0xFF252630), Color(0xFF16161A)],
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
        ),
        borderRadius: BorderRadius.circular(CompanionSpacing.cardRadius),
        border: Border.all(color: IosColors.cardSpecularBorder, width: 0.5),
      ),
      child: LayoutBuilder(
        builder: (context, constraints) {
          final watchPreview = AppleWatchCaseFrame(
            screenWidth: 64,
            finish: finish,
            showBands: true,
            child: WatchFaceView(
              face: DiscoverTab._heroFace,
              size: 64,
              showLiveTime: false,
              showBezel: false,
              displayTime: DiscoverTab._heroDisplayTime,
            ),
          );

          final copyColumn = Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                kicker,
                style: const TextStyle(
                  color: IosColors.systemOrange,
                  fontSize: 12,
                  fontWeight: FontWeight.w700,
                  letterSpacing: 0.6,
                ),
              ),
              const SizedBox(height: 6),
              Text(
                title,
                style: const TextStyle(
                  color: IosColors.label,
                  fontSize: 21,
                  fontWeight: FontWeight.w700,
                  letterSpacing: -0.45,
                  height: 1.18,
                ),
              ),
              const SizedBox(height: 8),
              Text(
                description,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 14,
                  height: 1.38,
                  letterSpacing: -0.15,
                ),
              ),
            ],
          );

          final stackVertically = constraints.maxWidth < 300 || textScale >= 1.4;
          if (stackVertically) {
            return Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Center(child: watchPreview),
                const SizedBox(height: 14),
                copyColumn,
              ],
            );
          }

          return Row(
            crossAxisAlignment: CrossAxisAlignment.center,
            children: [
              Expanded(child: copyColumn),
              const SizedBox(width: 16),
              watchPreview,
            ],
          );
        },
      ),
    );
  }
}
