import 'dart:ui';
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import '../../theme/ios_colors.dart';

/// Translucent iOS 26.2 Liquid Glass surface with backdrop blur and specular rim.
class LiquidGlassContainer extends StatelessWidget {
  final Widget child;
  final BorderRadius borderRadius;
  final Color? fillColor;
  final Color? borderColor;
  final double blurSigma;
  final EdgeInsetsGeometry? padding;
  final double? width;
  final double? height;
  final List<BoxShadow>? shadows;

  const LiquidGlassContainer({
    super.key,
    required this.child,
    required this.borderRadius,
    this.fillColor,
    this.borderColor,
    this.blurSigma = 14.0,
    this.padding,
    this.width,
    this.height,
    this.shadows,
  });

  @override
  Widget build(BuildContext context) {
    final resolvedFill = fillColor ?? IosColors.glassFill;
    final resolvedBorder = borderColor ?? IosColors.glassSpecularBorder;
    return DecoratedBox(
      decoration: BoxDecoration(
        borderRadius: borderRadius,
        boxShadow:
            shadows ??
            const [
              BoxShadow(
                color: Color(0x70000000),
                blurRadius: 20,
                offset: Offset(0, 8),
              ),
            ],
      ),
      child: ClipRRect(
        borderRadius: borderRadius,
        child: BackdropFilter(
          filter: ImageFilter.blur(
            sigmaX: blurSigma,
            sigmaY: blurSigma,
            tileMode: TileMode.clamp,
          ),
          child: Container(
            width: width,
            height: height,
            padding: padding,
            decoration: BoxDecoration(
              borderRadius: borderRadius,
              gradient: LinearGradient(
                begin: Alignment.topCenter,
                end: Alignment.bottomCenter,
                colors: [
                  Color.alphaBlend(IosColors.glassInnerHighlight, resolvedFill),
                  resolvedFill,
                ],
              ),
              border: Border.all(color: resolvedBorder, width: 0.8),
            ),
            child: child,
          ),
        ),
      ),
    );
  }
}

/// Floating `44 × 44 pt` circular Liquid Glass button used for Back `<`, Share,
/// Sync, and category actions across iOS 26.2 Watch, Fitness, and Health apps.
class LiquidGlassCircleButton extends StatefulWidget {
  final Widget icon;
  final VoidCallback? onPressed;
  final String? semanticLabel;
  final double diameter;
  final Color? tintBorderColor;
  final Color? fillColor;

  const LiquidGlassCircleButton({
    super.key,
    required this.icon,
    required this.onPressed,
    this.semanticLabel,
    this.diameter = 42,
    this.tintBorderColor,
    this.fillColor,
  });

  @override
  State<LiquidGlassCircleButton> createState() =>
      _LiquidGlassCircleButtonState();
}

class _LiquidGlassCircleButtonState extends State<LiquidGlassCircleButton> {
  bool _pressed = false;

  @override
  Widget build(BuildContext context) {
    final enabled = widget.onPressed != null;
    final button = GestureDetector(
      behavior: HitTestBehavior.opaque,
      onTapDown: enabled ? (_) => setState(() => _pressed = true) : null,
      onTapUp: enabled ? (_) => setState(() => _pressed = false) : null,
      onTapCancel: enabled ? () => setState(() => _pressed = false) : null,
      onTap: enabled
          ? () {
              HapticFeedback.selectionClick();
              widget.onPressed!();
            }
          : null,
      child: AnimatedScale(
        scale: _pressed ? 0.92 : 1.0,
        duration: const Duration(milliseconds: 110),
        curve: Curves.easeOut,
        child: LiquidGlassContainer(
          width: widget.diameter,
          height: widget.diameter,
          borderRadius: BorderRadius.circular(widget.diameter / 2),
          fillColor: widget.fillColor ?? IosColors.glassFill,
          borderColor: widget.tintBorderColor ?? IosColors.glassSpecularBorder,
          blurSigma: 12,
          shadows: const [
            BoxShadow(
              color: Color(0x4D000000),
              blurRadius: 10,
              offset: Offset(0, 3),
            ),
          ],
          child: Center(
            child: enabled
                ? widget.icon
                : Opacity(opacity: 0.45, child: widget.icon),
          ),
        ),
      ),
    );
    if (widget.semanticLabel == null) return button;
    return Semantics(
      button: true,
      enabled: enabled,
      label: widget.semanticLabel,
      child: button,
    );
  }
}

/// Floating `36 pt` high Liquid Glass pill button (e.g., "All Watches" top-left).
class LiquidGlassPillButton extends StatefulWidget {
  final String label;
  final VoidCallback? onPressed;
  final Color textColor;
  final IconData? leadingIcon;
  final Color? fillColor;
  final EdgeInsetsGeometry padding;

  const LiquidGlassPillButton({
    super.key,
    required this.label,
    required this.onPressed,
    this.textColor = IosColors.label,
    this.leadingIcon,
    this.fillColor,
    this.padding = const EdgeInsets.symmetric(horizontal: 14),
  });

  @override
  State<LiquidGlassPillButton> createState() => _LiquidGlassPillButtonState();
}

class _LiquidGlassPillButtonState extends State<LiquidGlassPillButton> {
  bool _pressed = false;

  @override
  Widget build(BuildContext context) {
    final enabled = widget.onPressed != null;
    return Semantics(
      button: true,
      enabled: enabled,
      label: widget.label,
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTapDown: enabled ? (_) => setState(() => _pressed = true) : null,
        onTapUp: enabled ? (_) => setState(() => _pressed = false) : null,
        onTapCancel: enabled ? () => setState(() => _pressed = false) : null,
        onTap: enabled
            ? () {
                HapticFeedback.selectionClick();
                widget.onPressed!();
              }
            : null,
        child: AnimatedScale(
          scale: _pressed ? 0.95 : 1.0,
          duration: const Duration(milliseconds: 110),
          curve: Curves.easeOut,
          child: LiquidGlassContainer(
            height: 36,
            padding: widget.padding,
            borderRadius: BorderRadius.circular(18),
            fillColor: widget.fillColor ?? IosColors.glassFill,
            blurSigma: 12,
            shadows: const [
              BoxShadow(
                color: Color(0x45000000),
                blurRadius: 10,
                offset: Offset(0, 3),
              ),
            ],
            child: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                if (widget.leadingIcon != null) ...[
                  Icon(
                    widget.leadingIcon,
                    size: 15,
                    color: enabled
                        ? widget.textColor
                        : widget.textColor.withValues(alpha: 0.45),
                  ),
                  const SizedBox(width: 5),
                ],
                Flexible(
                  child: Text(
                    widget.label,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      color: enabled
                          ? widget.textColor
                          : widget.textColor.withValues(alpha: 0.45),
                      fontSize: 15,
                      fontWeight: FontWeight.w500,
                      letterSpacing: -0.24,
                    ),
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

/// Solid Watch Orange `#FF9F0A` circular `✓` confirmation button used in iOS 26.2
/// modal sheets ("My Faces (N)", "Face Colors").
class LiquidGlassConfirmButton extends StatefulWidget {
  final VoidCallback? onPressed;
  final String semanticLabel;
  final double diameter;

  const LiquidGlassConfirmButton({
    super.key,
    required this.onPressed,
    required this.semanticLabel,
    this.diameter = 40,
  });

  @override
  State<LiquidGlassConfirmButton> createState() =>
      _LiquidGlassConfirmButtonState();
}

class _LiquidGlassConfirmButtonState extends State<LiquidGlassConfirmButton> {
  bool _pressed = false;

  @override
  Widget build(BuildContext context) {
    final enabled = widget.onPressed != null;
    return Semantics(
      button: true,
      enabled: enabled,
      label: widget.semanticLabel,
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTapDown: enabled ? (_) => setState(() => _pressed = true) : null,
        onTapUp: enabled ? (_) => setState(() => _pressed = false) : null,
        onTapCancel: enabled ? () => setState(() => _pressed = false) : null,
        onTap: enabled
            ? () {
                HapticFeedback.selectionClick();
                widget.onPressed!();
              }
            : null,
        child: AnimatedScale(
          scale: _pressed ? 0.92 : 1.0,
          duration: const Duration(milliseconds: 110),
          curve: Curves.easeOut,
          child: Container(
            width: widget.diameter,
            height: widget.diameter,
            decoration: BoxDecoration(
              color: IosColors.systemOrange,
              shape: BoxShape.circle,
              boxShadow: const [
                BoxShadow(
                  color: Color(0x55FF9F0A),
                  blurRadius: 12,
                  offset: Offset(0, 3),
                ),
              ],
            ),
            child: const Icon(
              CupertinoIcons.check_mark,
              color: CupertinoColors.white,
              size: 20,
            ),
          ),
        ),
      ),
    );
  }
}

/// Paired glass action capsule (e.g., Fitness Calendar + Share or Sync + Export).
class LiquidGlassActionPill extends StatelessWidget {
  final List<Widget> actions;
  final double height;

  const LiquidGlassActionPill({
    super.key,
    required this.actions,
    this.height = 40,
  });

  @override
  Widget build(BuildContext context) {
    return LiquidGlassContainer(
      height: height,
      padding: const EdgeInsets.symmetric(horizontal: 6),
      borderRadius: BorderRadius.circular(height / 2),
      blurSigma: 12,
      shadows: const [
        BoxShadow(
          color: Color(0x45000000),
          blurRadius: 10,
          offset: Offset(0, 3),
        ),
      ],
      child: Row(mainAxisSize: MainAxisSize.min, children: actions),
    );
  }
}
