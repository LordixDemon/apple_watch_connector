import 'package:flutter/widgets.dart';

/// Measured iOS 26.2 layout geometry tokens shared across phone and desktop.
abstract final class CompanionSpacing {
  /// Measured iOS 26.2 horizontal inset for grouped cards (`20 pt` on 402 pt).
  static const double pageInset = 20;
  static const double sectionGap = 16;
  static const double contentGap = 10;
  static const double cardInset = 16;

  /// Measured iOS 26.2 grouped card corner radius (`26 pt`, full capsule on 1-row `52 pt` cards).
  static const double cardRadius = 26;

  /// Measured iOS 26.2 minimum row height (`52 pt`).
  static const double rowMinHeight = 52;
  static const double minimumTapExtent = 48;

  /// Measured iOS 26.2 floating Liquid Glass tab bar geometry.
  static const double floatingTabBarHeight = 62;
  static const double floatingTabBarBottomGap = 14;
  static const double floatingTabBarClearance = 106;

  /// Measured iOS 26.2 translucent navigation bar height and scroll top offset.
  static const double navBarHeight = 54;
  static const double navBarTopOffset = 66;

  static const sectionMargin = EdgeInsets.symmetric(
    horizontal: pageInset,
    vertical: sectionGap / 2,
  );
}
