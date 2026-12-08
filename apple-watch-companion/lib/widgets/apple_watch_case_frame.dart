import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../models/watch_model_catalog.dart';
import '../providers/watch_connection_provider.dart';
import '../theme/ios_colors.dart';

/// Hardware bezel style for Apple Watch previews across My Watch, Face Gallery,
/// All Watches, Software Update, and Discover.
enum AppleWatchFinish {
  titaniumUltra,
  midnightAluminum;

  static AppleWatchFinish forProductType(String? productType) {
    if (WatchModelCatalog.isUltraProduct(productType)) {
      return AppleWatchFinish.titaniumUltra;
    }
    return AppleWatchFinish.midnightAluminum;
  }

  /// Safely resolves the finish for the connected/paired watch from
  /// [WatchConnectionProvider], falling back to [midnightAluminum] when
  /// rendered in isolated widget trees without that provider.
  static AppleWatchFinish maybeOf(BuildContext context) {
    try {
      return forProductType(
        context.select<WatchConnectionProvider, String?>(
          (c) => c.state.productType,
        ),
      );
    } on ProviderNotFoundException {
      return AppleWatchFinish.midnightAluminum;
    }
  }
}

/// Realistic miniature Apple Watch hardware bezel (metallic case, Digital Crown,
/// Side Button, optional Ultra Action Button & strap lugs) wrapping any live
/// watch face preview or glyph.
class AppleWatchCaseFrame extends StatelessWidget {
  final double screenWidth;
  final Widget child;
  final AppleWatchFinish finish;
  final bool selected;
  final bool showBands;
  final bool showShadow;
  final bool dimmed;

  const AppleWatchCaseFrame({
    super.key,
    required this.screenWidth,
    required this.child,
    this.finish = AppleWatchFinish.midnightAluminum,
    this.selected = false,
    this.showBands = false,
    this.showShadow = true,
    this.dimmed = false,
  });

  double get screenHeight => screenWidth * 1.22;

  /// Largest [screenWidth] whose full rendered case (bezel + Digital Crown +
  /// optional Ultra Action Button) fits cleanly inside [maxOuterWidth].
  static double screenWidthForOuterWidth(double maxOuterWidth) {
    return (maxOuterWidth * 0.74).floorToDouble().clamp(24.0, maxOuterWidth);
  }

  /// Exact rendered height of [AppleWatchCaseFrame] for [screenWidth].
  static double outerHeightFor(
    double screenWidth, {
    bool showBands = false,
    bool selected = false,
  }) {
    final screenHeight = screenWidth * 1.22;
    final bezel = (screenWidth * 0.095).clamp(4.0, 12.0);
    final innerGap = (screenWidth * 0.025).clamp(1.5, 3.5);
    final caseHeight = screenHeight + (bezel + innerGap) * 2;
    final bandExtension = showBands ? (caseHeight * 0.13).clamp(6.0, 18.0) : 0.0;
    return caseHeight + bandExtension * 2 + (selected ? 8 : 0);
  }

  @override
  Widget build(BuildContext context) {
    final ultra = finish == AppleWatchFinish.titaniumUltra;
    final bezel = (screenWidth * 0.095).clamp(4.0, 12.0);
    final innerGap = (screenWidth * 0.025).clamp(1.5, 3.5);
    final caseWidth = screenWidth + (bezel + innerGap) * 2;
    final caseHeight = screenHeight + (bezel + innerGap) * 2;
    final crownWidth = (screenWidth * 0.055).clamp(2.5, 6.5);
    final crownHeight = (caseHeight * 0.21).clamp(11.0, 30.0);
    final sideBtnHeight = (caseHeight * 0.16).clamp(8.0, 22.0);
    final actionBtnWidth = ultra ? (screenWidth * 0.032).clamp(1.8, 3.8) : 0.0;
    final bandExtension = showBands ? (caseHeight * 0.13).clamp(6.0, 18.0) : 0.0;
    final outerRadius = caseWidth * 0.255;
    final screenRadius = screenWidth * 0.22;

    final caseGradient = ultra
        ? const LinearGradient(
            begin: Alignment.topLeft,
            end: Alignment.bottomRight,
            colors: [
              IosColors.watchCaseTitaniumLight,
              IosColors.watchCaseTitaniumMid,
              IosColors.watchCaseTitaniumDark,
              IosColors.watchCaseTitaniumMid,
            ],
            stops: [0.0, 0.35, 0.72, 1.0],
          )
        : const LinearGradient(
            begin: Alignment.topLeft,
            end: Alignment.bottomRight,
            colors: [
              IosColors.watchCaseDarkLight,
              IosColors.watchCaseDarkMid,
              IosColors.watchCaseDarkShadow,
              IosColors.watchCaseDarkMid,
            ],
            stops: [0.0, 0.38, 0.75, 1.0],
          );

    final ringPad = selected ? 4.0 : 0.0;
    final totalWidth = caseWidth + crownWidth + actionBtnWidth + ringPad * 2;
    final totalHeight = caseHeight + bandExtension * 2 + ringPad * 2;

    return SizedBox(
      width: totalWidth,
      height: totalHeight,
      child: Stack(
        alignment: Alignment.center,
        clipBehavior: Clip.none,
        children: [
          if (selected)
            Positioned(
              left: actionBtnWidth,
              top: bandExtension,
              width: caseWidth + ringPad * 2,
              height: caseHeight + ringPad * 2,
              child: DecoratedBox(
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(outerRadius + ringPad),
                  border: Border.all(
                    color: IosColors.watchActiveGreen,
                    width: 2.5,
                  ),
                ),
              ),
            ),
          if (showBands) ...[
            Positioned(
              top: ringPad,
              left: ringPad + actionBtnWidth + caseWidth * 0.21,
              width: caseWidth * 0.58,
              height: bandExtension + outerRadius * 0.5,
              child: DecoratedBox(
                decoration: BoxDecoration(
                  gradient: const LinearGradient(
                    begin: Alignment.topCenter,
                    end: Alignment.bottomCenter,
                    colors: [Color(0xFF18181B), IosColors.watchBandDark],
                  ),
                  borderRadius: BorderRadius.vertical(
                    top: Radius.circular(caseWidth * 0.1),
                  ),
                ),
              ),
            ),
            Positioned(
              bottom: ringPad,
              left: ringPad + actionBtnWidth + caseWidth * 0.21,
              width: caseWidth * 0.58,
              height: bandExtension + outerRadius * 0.5,
              child: DecoratedBox(
                decoration: BoxDecoration(
                  gradient: const LinearGradient(
                    begin: Alignment.topCenter,
                    end: Alignment.bottomCenter,
                    colors: [IosColors.watchBandDark, Color(0xFF18181B)],
                  ),
                  borderRadius: BorderRadius.vertical(
                    bottom: Radius.circular(caseWidth * 0.1),
                  ),
                ),
              ),
            ),
          ],
          if (ultra)
            Positioned(
              left: ringPad,
              top: ringPad + bandExtension + caseHeight * 0.28,
              width: actionBtnWidth + 1.5,
              height: caseHeight * 0.17,
              child: DecoratedBox(
                decoration: BoxDecoration(
                  color: IosColors.actionButtonOrange,
                  borderRadius: BorderRadius.horizontal(
                    left: Radius.circular(actionBtnWidth),
                  ),
                ),
              ),
            ),
          // Digital Crown
          Positioned(
            right: ringPad,
            top: ringPad + bandExtension + caseHeight * 0.20,
            width: crownWidth + 1.5,
            height: crownHeight,
            child: DecoratedBox(
              decoration: BoxDecoration(
                gradient: LinearGradient(
                  begin: Alignment.topCenter,
                  end: Alignment.bottomCenter,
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
                borderRadius: BorderRadius.horizontal(
                  right: Radius.circular(crownWidth * 0.8),
                ),
                border: ultra
                    ? Border.all(
                        color: IosColors.ultraOrange.withValues(alpha: 0.75),
                        width: 0.8,
                      )
                    : null,
              ),
            ),
          ),
          // Side Button
          Positioned(
            right: ringPad + crownWidth * 0.25,
            top: ringPad + bandExtension + caseHeight * 0.50,
            width: crownWidth * 0.75,
            height: sideBtnHeight,
            child: DecoratedBox(
              decoration: BoxDecoration(
                color: ultra
                    ? IosColors.watchCaseTitaniumMid
                    : IosColors.watchCaseDarkLight,
                borderRadius: BorderRadius.horizontal(
                  right: Radius.circular(crownWidth * 0.5),
                ),
              ),
            ),
          ),
          // Metallic Watch Case + OLED Glass Bezel
          Positioned(
            left: ringPad + actionBtnWidth,
            top: ringPad + bandExtension,
            width: caseWidth,
            height: caseHeight,
            child: DecoratedBox(
              decoration: BoxDecoration(
                gradient: caseGradient,
                borderRadius: BorderRadius.circular(outerRadius),
                boxShadow: showShadow
                    ? const [
                        BoxShadow(
                          color: Color(0x8C000000),
                          blurRadius: 10,
                          offset: Offset(0, 4),
                        ),
                      ]
                    : null,
              ),
              child: Padding(
                padding: EdgeInsets.all(bezel),
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    color: CupertinoColors.black,
                    borderRadius: BorderRadius.circular(
                      (outerRadius - bezel * 0.7).clamp(6.0, outerRadius),
                    ),
                    border: Border.all(
                      color: const Color(0x14FFFFFF),
                      width: 0.5,
                    ),
                  ),
                  child: Padding(
                    padding: EdgeInsets.all(innerGap),
                    child: ClipRRect(
                      borderRadius: BorderRadius.circular(screenRadius),
                      child: SizedBox(
                        width: screenWidth,
                        height: screenHeight,
                        child: dimmed
                            ? Stack(
                                fit: StackFit.expand,
                                children: [
                                  child,
                                  const ColoredBox(color: Color(0x3D000000)),
                                ],
                              )
                            : child,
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
