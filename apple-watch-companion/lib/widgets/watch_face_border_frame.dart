import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../theme/ios_colors.dart';

/// Authentic iOS 26.2 Apple Watch face frame extracted from
/// `NanoFaceGallery.framework` (`FaceBorderViewModifer.swift` + `Assets.car`):
/// - Background: `faceBorderBackground` (`#000000`)
/// - Outer continuous superellipse stroke: `faceBorderOverlay` (`#434345`)
/// - Concentric corner geometry: `outerCornerRadius = innerCornerRadius + inset`,
///   where `innerCornerRadius = innerWidth * 0.231` (Apple Watch 46mm display ratio)
/// - Zero `Opacity` `saveLayer`s; renders via native Impeller `RSuperellipse`.
///
/// Used across My Faces (`47_my_watch_multi_faces.png`), Edit My Faces
/// (`48_my_faces_edit_multi.png`), Bento Face Gallery (`25_face_gallery_top.png`),
/// Collection & All Faces grids (`30_gallery_face_detail_top.png`,
/// `41_informative_collection.png`), Active Face Editor (`06_active_face_editor_top.png`),
/// and Gallery Face Detail (`42_modular_face_detail_top.png`).
/// Physical hardware cases with Digital Crown remain in [AppleWatchCaseFrame]
/// exclusively for hardware surfaces like All Watches (`03_all_watches.png`).
class WatchFaceBorderFrame extends StatelessWidget {
  /// Matches [NativeFacePreview]'s display aspect ratio (`width * 1.22`).
  static const double screenAspectRatio = 1.22;

  /// Apple Watch Series 10 46mm display corner radius ratio (`48 / 208`),
  /// verified against iOS 26.2 donor contours.
  static const double screenCornerRadiusRatio = 0.231;

  static const double _strokeWidthRatio = 0.0226;
  static const double _bezelGapRatio = 0.046;

  final double outerWidth;
  final Widget child;
  final Color borderColor;
  final Color backgroundColor;
  final bool dimmed;
  final bool elevatedShadow;

  const WatchFaceBorderFrame({
    super.key,
    required this.outerWidth,
    required this.child,
    this.borderColor = IosColors.faceBorderOverlay,
    this.backgroundColor = IosColors.faceBorderBackground,
    this.dimmed = false,
    this.elevatedShadow = false,
  });

  /// Creates a [WatchFaceBorderFrame] sized around a known inner [screenWidth].
  factory WatchFaceBorderFrame.fromScreenWidth({
    Key? key,
    required double screenWidth,
    required Widget child,
    Color borderColor = IosColors.faceBorderOverlay,
    Color backgroundColor = IosColors.faceBorderBackground,
    bool dimmed = false,
    bool elevatedShadow = false,
  }) => WatchFaceBorderFrame(
    key: key,
    outerWidth: outerWidthForInnerWidth(screenWidth),
    borderColor: borderColor,
    backgroundColor: backgroundColor,
    dimmed: dimmed,
    elevatedShadow: elevatedShadow,
    child: child,
  );

  /// Border stroke thickness matching iOS 26.2 donor frames
  /// (`~2.3pt` at 112pt, `3.0pt` at 133pt, `3.6–4.0pt` at 158–176pt).
  static double strokeWidthFor(double outerWidth) =>
      (outerWidth * _strokeWidthRatio).clamp(1.6, 4.0);

  /// Pure-black OLED bezel gap between the `#434345` border stroke and the
  /// watch face display surface.
  static double bezelGapFor(double outerWidth) =>
      (outerWidth * _bezelGapRatio).clamp(2.4, 7.5);

  /// Total radial inset from the outer border edge to the inner watch screen.
  static double totalInsetFor(double outerWidth) =>
      strokeWidthFor(outerWidth) + bezelGapFor(outerWidth);

  /// Inner watch face screen width rendered inside [outerWidth].
  static double innerWidthFor(double outerWidth) =>
      math.max(1.0, outerWidth - totalInsetFor(outerWidth) * 2);

  /// Inner watch face screen height rendered inside [outerWidth].
  static double innerHeightFor(double outerWidth) =>
      innerWidthFor(outerWidth) * screenAspectRatio;

  /// Exact rendered outer height of [WatchFaceBorderFrame] for [outerWidth].
  static double outerHeightFor(double outerWidth) =>
      innerHeightFor(outerWidth) + totalInsetFor(outerWidth) * 2;

  /// Exact inverse of [innerWidthFor] across both proportional and clamped ranges.
  static double outerWidthForInnerWidth(double innerWidth) {
    var outer =
        innerWidth / (1.0 - 2.0 * (_strokeWidthRatio + _bezelGapRatio));
    for (var i = 0; i < 3; i++) {
      outer = innerWidth + totalInsetFor(outer) * 2;
    }
    return outer;
  }

  @override
  Widget build(BuildContext context) {
    final stroke = strokeWidthFor(outerWidth);
    final inset = totalInsetFor(outerWidth);
    final innerW = innerWidthFor(outerWidth);
    final innerH = innerW * screenAspectRatio;
    final outerH = innerH + inset * 2;
    final innerRadius = innerW * screenCornerRadiusRatio;
    final outerRadius = innerRadius + inset;

    final screen = ClipRSuperellipse(
      borderRadius: BorderRadius.circular(innerRadius),
      child: SizedBox(
        width: innerW,
        height: innerH,
        child: dimmed
            ? Stack(
                fit: StackFit.expand,
                children: [
                  child,
                  const ColoredBox(color: Color(0x45000000)),
                ],
              )
            : child,
      ),
    );

    return SizedBox(
      width: outerWidth,
      height: outerH,
      child: DecoratedBox(
        decoration: ShapeDecoration(
          color: backgroundColor,
          shape: RoundedSuperellipseBorder(
            borderRadius: BorderRadius.circular(outerRadius),
            side: BorderSide(
              color: borderColor,
              width: stroke,
              strokeAlign: BorderSide.strokeAlignInside,
            ),
          ),
          shadows: elevatedShadow
              ? const [
                  BoxShadow(
                    color: Color(0x88000000),
                    blurRadius: 12,
                    offset: Offset(0, 5),
                  ),
                ]
              : null,
        ),
        child: Center(child: screen),
      ),
    );
  }
}
