import 'dart:async';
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

typedef _AppViewSlice = ({
  NativeWatchSettings settings,
  bool hasPair,
  WatchFeatures features,
});

/// Native Apple Watch App View selection screen (`APP_VIEW_MODE`: 1=Grid, 2=List).
class AppViewScreen extends StatefulWidget {
  const AppViewScreen({super.key});

  @override
  State<AppViewScreen> createState() => _AppViewScreenState();
}

class _AppViewScreenState extends State<AppViewScreen>
    with WatchSettingsScreenControllerMixin<AppViewScreen> {
  static const int _gridViewMode = 1;
  static const int _listViewMode = 2;

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final slice = context.select<WatchProvider, _AppViewSlice>(
      (p) => (
        settings: p.nativeSettings,
        hasPair: p.hasPair,
        features: p.features,
      ),
    );
    final provider = context.read<WatchProvider>();
    final supported = slice.features.watchSettings || !slice.features.known;
    final interactive = canEditWatchSettings(provider);
    final finish = AppleWatchFinish.maybeOf(context);
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.appViewTitle,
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
              final effectiveMode = watchSettingsController.effectiveInt(
                NativeWatchSetting.appViewMode,
                slice.settings,
              );
              return IosListSection(
                children: [
                  Padding(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 12,
                      vertical: 18,
                    ),
                    child: LayoutBuilder(
                      builder: (context, constraints) {
                        final cardWidth = ((constraints.maxWidth - 12) / 2)
                            .clamp(100.0, 220.0);
                        final screenWidth =
                            AppleWatchCaseFrame.screenWidthForOuterWidth(
                              (cardWidth * 0.72).clamp(64.0, 108.0),
                            );
                        return Row(
                          children: [
                            Expanded(
                              child: _AppViewPreviewCard(
                                key: const ValueKey('app_view_card_grid'),
                                label: s.appViewGrid,
                                selected: effectiveMode == _gridViewMode,
                                enabled: interactive,
                                finish: finish,
                                screenWidth: screenWidth,
                                onTap: interactive
                                    ? () => unawaited(
                                        watchSettingsController.setValue(
                                          provider,
                                          NativeWatchSetting.appViewMode,
                                          _gridViewMode,
                                        ),
                                      )
                                    : null,
                                screen: const _GridViewWatchArt(),
                              ),
                            ),
                            const SizedBox(width: 12),
                            Expanded(
                              child: _AppViewPreviewCard(
                                key: const ValueKey('app_view_card_list'),
                                label: s.appViewList,
                                selected: effectiveMode == _listViewMode,
                                enabled: interactive,
                                finish: finish,
                                screenWidth: screenWidth,
                                onTap: interactive
                                    ? () => unawaited(
                                        watchSettingsController.setValue(
                                          provider,
                                          NativeWatchSetting.appViewMode,
                                          _listViewMode,
                                        ),
                                      )
                                    : null,
                                screen: const _ListViewWatchArt(),
                              ),
                            ),
                          ],
                        );
                      },
                    ),
                  ),
                ],
              );
            },
          ),
          WatchSettingRadioSection<int>(
            setting: NativeWatchSetting.appViewMode,
            controller: watchSettingsController,
            settings: slice.settings,
            provider: provider,
            footer: s.appViewFooter,
            options: [
              WatchSettingOption(value: _gridViewMode, title: s.appViewGrid),
              WatchSettingOption(value: _listViewMode, title: s.appViewList),
            ],
          ),
        ],
      ),
    );
  }
}

class _AppViewPreviewCard extends StatelessWidget {
  final String label;
  final bool selected;
  final bool enabled;
  final AppleWatchFinish finish;
  final double screenWidth;
  final VoidCallback? onTap;
  final Widget screen;

  const _AppViewPreviewCard({
    super.key,
    required this.label,
    required this.selected,
    required this.enabled,
    required this.finish,
    required this.screenWidth,
    required this.onTap,
    required this.screen,
  });

  @override
  Widget build(BuildContext context) {
    return Semantics(
      button: true,
      selected: selected,
      enabled: enabled,
      label: label,
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: onTap,
        child: Opacity(
          opacity: enabled ? 1.0 : 0.55,
          child: AnimatedContainer(
            duration: const Duration(milliseconds: 180),
            curve: Curves.easeOut,
            padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 14),
            decoration: BoxDecoration(
              color: selected
                  ? IosColors.systemOrange.withValues(alpha: 0.12)
                  : IosColors.tertiarySystemBackground.withValues(alpha: 0.5),
              borderRadius: BorderRadius.circular(18),
              border: Border.all(
                color: selected
                    ? IosColors.systemOrange
                    : IosColors.cardSpecularBorder,
                width: selected ? 1.5 : 0.75,
              ),
            ),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                AppleWatchCaseFrame(
                  screenWidth: screenWidth,
                  finish: finish,
                  showBands: false,
                  showShadow: false,
                  child: screen,
                ),
                const SizedBox(height: 12),
                Text(
                  label,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    color: selected ? IosColors.label : IosColors.secondaryLabel,
                    fontSize: 15,
                    fontWeight: selected ? FontWeight.w600 : FontWeight.w400,
                    letterSpacing: -0.24,
                  ),
                ),
                const SizedBox(height: 8),
                Container(
                  width: 20,
                  height: 20,
                  decoration: BoxDecoration(
                    shape: BoxShape.circle,
                    color: selected
                        ? IosColors.systemOrange
                        : CupertinoColors.transparent,
                    border: Border.all(
                      color: selected
                          ? IosColors.systemOrange
                          : IosColors.systemGray2,
                      width: 1.5,
                    ),
                  ),
                  child: selected
                      ? const Icon(
                          CupertinoIcons.check_mark,
                          color: CupertinoColors.black,
                          size: 12,
                        )
                      : null,
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

/// Miniature watchOS hexagonal bubble cluster artwork for Grid View.
class _GridViewWatchArt extends StatelessWidget {
  const _GridViewWatchArt();

  static const List<List<Color>> _rows = [
    [IosColors.systemBlue, IosColors.systemGreen, IosColors.systemOrange],
    [
      IosColors.systemPink,
      IosColors.systemYellow,
      IosColors.systemTeal,
      IosColors.systemPurple,
    ],
    [IosColors.systemRed, IosColors.systemIndigo, IosColors.systemGreen],
    [IosColors.systemTeal, IosColors.systemOrange],
  ];

  @override
  Widget build(BuildContext context) {
    return ColoredBox(
      color: CupertinoColors.black,
      child: LayoutBuilder(
        builder: (context, constraints) {
          final dot = (constraints.maxWidth * 0.19).clamp(6.0, 14.0);
          final gap = (dot * 0.22).clamp(1.5, 3.5);
          return Center(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                for (var r = 0; r < _rows.length; r++) ...[
                  if (r > 0) SizedBox(height: gap),
                  Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      for (var c = 0; c < _rows[r].length; c++) ...[
                        if (c > 0) SizedBox(width: gap),
                        Container(
                          width: dot,
                          height: dot,
                          decoration: BoxDecoration(
                            color: _rows[r][c],
                            shape: BoxShape.circle,
                          ),
                        ),
                      ],
                    ],
                  ),
                ],
              ],
            ),
          );
        },
      ),
    );
  }
}

/// Miniature watchOS alphabetical list artwork for List View.
class _ListViewWatchArt extends StatelessWidget {
  const _ListViewWatchArt();

  static const List<({Color color, double widthFraction})> _items = [
    (color: IosColors.activityRed, widthFraction: 0.72),
    (color: IosColors.systemOrange, widthFraction: 0.56),
    (color: IosColors.systemBlue, widthFraction: 0.80),
    (color: IosColors.systemGreen, widthFraction: 0.64),
  ];

  @override
  Widget build(BuildContext context) {
    return ColoredBox(
      color: CupertinoColors.black,
      child: LayoutBuilder(
        builder: (context, constraints) {
          final padX = (constraints.maxWidth * 0.12).clamp(4.0, 10.0);
          final dot = (constraints.maxWidth * 0.17).clamp(6.0, 12.0);
          final gapY = (constraints.maxHeight * 0.06).clamp(3.0, 7.0);
          return Padding(
            padding: EdgeInsets.symmetric(horizontal: padX),
            child: Column(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                for (var i = 0; i < _items.length; i++) ...[
                  if (i > 0) SizedBox(height: gapY),
                  Row(
                    children: [
                      Container(
                        width: dot,
                        height: dot,
                        decoration: BoxDecoration(
                          color: _items[i].color,
                          shape: BoxShape.circle,
                        ),
                      ),
                      const SizedBox(width: 5),
                      Expanded(
                        child: Align(
                          alignment: Alignment.centerLeft,
                          child: FractionallySizedBox(
                            widthFactor: _items[i].widthFraction,
                            child: Container(
                              height: (dot * 0.42).clamp(2.5, 5.0),
                              decoration: BoxDecoration(
                                color: IosColors.systemGray2,
                                borderRadius: BorderRadius.circular(3),
                              ),
                            ),
                          ),
                        ),
                      ),
                    ],
                  ),
                ],
              ],
            ),
          );
        },
      ),
    );
  }
}
