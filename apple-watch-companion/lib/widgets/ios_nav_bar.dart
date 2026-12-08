import 'package:flutter/cupertino.dart';
import '../theme/ios_colors.dart';
import 'liquid_glass/liquid_glass_surface.dart';

/// Floating `42 × 42 pt` circular iOS 26.2 Liquid Glass back button (`<` with
/// no redundant previous-page text beside it).
class LiquidGlassBackButton extends StatelessWidget {
  final VoidCallback? onPressed;
  final Color? tintBorderColor;

  const LiquidGlassBackButton({
    super.key,
    this.onPressed,
    this.tintBorderColor,
  });

  @override
  Widget build(BuildContext context) {
    final route = ModalRoute.of(context);
    final canPop = route?.impliesAppBarDismissal ?? Navigator.canPop(context);
    if (!canPop && onPressed == null) return const SizedBox.shrink();
    return LiquidGlassCircleButton(
      diameter: 40,
      tintBorderColor: tintBorderColor,
      semanticLabel: CupertinoLocalizations.of(context).backButtonLabel,
      onPressed: onPressed ?? () => Navigator.of(context).maybePop(),
      icon: const Padding(
        padding: EdgeInsets.only(right: 2),
        child: Icon(
          CupertinoIcons.chevron_back,
          color: IosColors.label,
          size: 21,
        ),
      ),
    );
  }
}

/// Authentic iOS 26.2 `54 pt` translucent navigation bar with floating circular
/// Liquid Glass back button on the left and clean centered inline title.
class Ios26NavigationBar extends StatelessWidget
    implements ObstructingPreferredSizeWidget {
  final String title;
  final String? previousPageTitle;
  final Widget? leading;
  final Widget? trailing;
  final bool automaticallyImplyLeading;
  final Color backgroundColor;
  final Color? backTintBorderColor;

  const Ios26NavigationBar({
    super.key,
    required this.title,
    this.previousPageTitle,
    this.leading,
    this.trailing,
    this.automaticallyImplyLeading = true,
    this.backgroundColor = CupertinoColors.transparent,
    this.backTintBorderColor,
  });

  @override
  Size get preferredSize => const Size.fromHeight(54);

  @override
  bool shouldFullyObstruct(BuildContext context) => false;

  @override
  Widget build(BuildContext context) {
    final topInset = MediaQuery.paddingOf(context).top;
    final resolvedLeading =
        leading ??
        (automaticallyImplyLeading
            ? LiquidGlassBackButton(tintBorderColor: backTintBorderColor)
            : null);

    return DecoratedBox(
      decoration: BoxDecoration(
        gradient: backgroundColor == CupertinoColors.transparent
            ? const LinearGradient(
                begin: Alignment.topCenter,
                end: Alignment.bottomCenter,
                colors: [Color(0xD9000000), Color(0x00000000)],
              )
            : null,
        color: backgroundColor == CupertinoColors.transparent
            ? null
            : backgroundColor,
      ),
      child: Padding(
        padding: EdgeInsets.fromLTRB(16, topInset, 16, 0),
        child: SizedBox(
          height: 54,
          child: NavigationToolbar(
            middleSpacing: 10,
            leading: resolvedLeading,
            middle: Text(
              title,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: const TextStyle(
                color: IosColors.label,
                fontSize: 17,
                fontWeight: FontWeight.w600,
                letterSpacing: -0.41,
              ),
            ),
            trailing: trailing,
          ),
        ),
      ),
    );
  }
}

/// Standard iOS 26.2 Watch.app navigation bar builder used across pushed screens.
ObstructingPreferredSizeWidget iosNavigationBar({
  required String title,
  String? previousPageTitle,
  Widget? leading,
  Widget? trailing,
  bool automaticallyImplyLeading = true,
  Color backgroundColor = CupertinoColors.transparent,
  Color? backTintBorderColor,
}) {
  return Ios26NavigationBar(
    title: title,
    previousPageTitle: previousPageTitle,
    leading: leading,
    trailing: trailing,
    automaticallyImplyLeading: automaticallyImplyLeading,
    backgroundColor: backgroundColor,
    backTintBorderColor: backTintBorderColor,
  );
}
