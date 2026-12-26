import 'package:flutter/cupertino.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/apple_watch_case_frame.dart';

class AppViewPreviewCard extends StatelessWidget {
  final String label;
  final bool selected;
  final bool enabled;
  final AppleWatchFinish finish;
  final double screenWidth;
  final VoidCallback? onTap;
  final Widget screen;

  const AppViewPreviewCard({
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
                    color: selected
                        ? IosColors.label
                        : IosColors.secondaryLabel,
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
class GridViewWatchArt extends StatelessWidget {
  const GridViewWatchArt({super.key});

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
class ListViewWatchArt extends StatelessWidget {
  const ListViewWatchArt({super.key});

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
