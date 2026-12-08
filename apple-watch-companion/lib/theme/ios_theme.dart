import 'package:flutter/cupertino.dart';
import 'ios_colors.dart';

/// Cupertino OLED dark theme calibrated to Apple's iOS 26.2 Watch.app.
class IosTheme {
  IosTheme._();

  static CupertinoThemeData get cupertinoDarkTheme {
    return const CupertinoThemeData(
      brightness: Brightness.dark,
      primaryColor: IosColors.systemOrange,
      // High-contrast black text on Watch Orange filled buttons (~10:1 WCAG AAA).
      primaryContrastingColor: CupertinoColors.black,
      barBackgroundColor: CupertinoColors.transparent,
      scaffoldBackgroundColor: IosColors.systemBackground,
      textTheme: CupertinoTextThemeData(
        primaryColor: IosColors.systemOrange,
        textStyle: TextStyle(
          color: IosColors.label,
          fontSize: 17.0,
          letterSpacing: -0.41,
          fontFamily: '.SF Pro Text',
        ),
        navTitleTextStyle: TextStyle(
          inherit: false,
          color: IosColors.label,
          fontSize: 17.0,
          fontWeight: FontWeight.w600,
          letterSpacing: -0.41,
        ),
        navLargeTitleTextStyle: TextStyle(
          inherit: false,
          color: IosColors.label,
          fontSize: 34.0,
          fontWeight: FontWeight.w700,
          letterSpacing: 0.25,
          height: 1.12,
        ),
        navActionTextStyle: TextStyle(
          inherit: false,
          color: IosColors.systemOrange,
          fontSize: 17.0,
          fontWeight: FontWeight.w400,
          letterSpacing: -0.41,
        ),
        actionTextStyle: TextStyle(
          color: IosColors.systemOrange,
          fontSize: 17.0,
          letterSpacing: -0.41,
        ),
        tabLabelTextStyle: TextStyle(
          fontSize: 10.0,
          fontWeight: FontWeight.w500,
          letterSpacing: -0.15,
        ),
      ),
    );
  }
}
