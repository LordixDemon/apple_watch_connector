import 'package:flutter/cupertino.dart';
import '../theme/ios_colors.dart';

/// Standard translucent iOS Watch.app navigation bar with crisp 0.5px bottom
/// hairline border and single-line ellipsized title safe for long localized text.
CupertinoNavigationBar iosNavigationBar({
  required String title,
  String? previousPageTitle,
  Widget? leading,
  Widget? trailing,
  bool automaticallyImplyLeading = true,
  Color backgroundColor = IosColors.barBackground,
}) {
  return CupertinoNavigationBar(
    automaticallyImplyLeading: automaticallyImplyLeading,
    backgroundColor: backgroundColor,
    border: const Border(
      bottom: BorderSide(color: IosColors.hairlineBorder, width: 0.5),
    ),
    leading: leading,
    middle: Text(title, maxLines: 1, overflow: TextOverflow.ellipsis),
    previousPageTitle: previousPageTitle,
    trailing: trailing,
  );
}
