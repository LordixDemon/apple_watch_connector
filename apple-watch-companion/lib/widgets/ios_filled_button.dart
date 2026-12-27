import 'package:flutter/cupertino.dart';
import '../theme/companion_spacing.dart';
import '../theme/ios_colors.dart';

/// Accessible iOS OLED dark-mode filled button wrapping [CupertinoButton.filled].
///
/// Guarantees WCAG 2.1 AA contrast for both enabled (default black on Watch
/// Orange, `~10:1`) and disabled (`#AEAEB2` on `#2C2C2E`, `6.30:1`) states,
/// avoiding Flutter's default `CupertinoButton.filled` behavior of painting
/// `primaryContrastingColor` onto a dark disabled surface.
class IosFilledButton extends StatelessWidget {
  /// Disabled foreground color (`#AEAEB2` on `#2C2C2E` = `6.30:1` WCAG AA).
  static const Color defaultDisabledForegroundColor = Color(0xFFAEAEB2);

  final Widget child;
  final VoidCallback? onPressed;
  final Color? color;
  final Color? foregroundColor;
  final Color disabledColor;
  final EdgeInsetsGeometry? padding;
  final double minHeight;
  final BorderRadius? borderRadius;

  const IosFilledButton({
    super.key,
    required this.child,
    required this.onPressed,
    this.color,
    this.foregroundColor,
    this.disabledColor = IosColors.tertiarySystemBackground,
    this.padding,
    this.minHeight = CompanionSpacing.minimumTapExtent,
    this.borderRadius,
  });

  @override
  Widget build(BuildContext context) {
    final enabled = onPressed != null;
    final effectiveForeground = enabled
        ? (foregroundColor ?? CupertinoColors.black)
        : defaultDisabledForegroundColor;

    return CupertinoButton.filled(
      onPressed: onPressed,
      color: color,
      disabledColor: disabledColor,
      foregroundColor: effectiveForeground,
      padding: padding,
      minimumSize: Size(minHeight, minHeight),
      borderRadius: borderRadius,
      child: child,
    );
  }
}
