import 'package:flutter/cupertino.dart';
import '../theme/companion_spacing.dart';
import '../theme/ios_colors.dart';
import 'ios_nav_bar.dart';
import 'liquid_glass/liquid_glass_tab_bar.dart';

/// Shared iOS 26.2 subpage scaffold with translucent [iosNavigationBar],
/// automatic top navigation-bar offset ([CompanionSpacing.navBarTopOffset]),
/// and [LiquidGlassChromeScope.bottomClearanceOf] bottom inset.
///
/// Provide either [children] (rendered in a [ListView]) or a custom [child].
/// [horizontalPadding] and [extraPadding] are strictly additive onto the
/// built-in top and bottom chrome clearances.
class IosSubpageScaffold extends StatelessWidget {
  final String title;
  final List<Widget>? children;
  final Widget? child;
  final Widget? trailing;
  final Widget? leading;
  final bool automaticallyImplyLeading;
  final String? previousPageTitle;
  final Color? backTintBorderColor;
  final double horizontalPadding;
  final EdgeInsets extraPadding;
  final ScrollController? controller;
  final Color? backgroundColor;

  const IosSubpageScaffold({
    super.key,
    required this.title,
    this.children,
    this.child,
    this.trailing,
    this.leading,
    this.automaticallyImplyLeading = true,
    this.previousPageTitle,
    this.backTintBorderColor,
    this.horizontalPadding = 0,
    this.extraPadding = EdgeInsets.zero,
    this.controller,
    this.backgroundColor,
  }) : assert((children != null) ^ (child != null));

  @override
  Widget build(BuildContext context) {
    final effectivePadding = EdgeInsets.fromLTRB(
      horizontalPadding + extraPadding.left,
      MediaQuery.paddingOf(context).top +
          CompanionSpacing.navBarTopOffset +
          extraPadding.top,
      horizontalPadding + extraPadding.right,
      LiquidGlassChromeScope.bottomClearanceOf(context) + extraPadding.bottom,
    );

    final body = children != null
        ? ListView(
            controller: controller,
            padding: effectivePadding,
            children: children!,
          )
        : Padding(
            padding: effectivePadding,
            child: Builder(
              builder: (bodyContext) => MediaQuery.removePadding(
                context: bodyContext,
                removeTop: true,
                removeBottom: true,
                child: child!,
              ),
            ),
          );

    return CupertinoPageScaffold(
      backgroundColor: backgroundColor ?? IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: title,
        previousPageTitle: previousPageTitle,
        leading: leading,
        trailing: trailing,
        automaticallyImplyLeading: automaticallyImplyLeading,
        backTintBorderColor: backTintBorderColor,
      ),
      child: body,
    );
  }
}
