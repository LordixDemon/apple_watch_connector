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
  final bool enableBackdropBlur;
  final bool bypassBlurDuringRouteTransition;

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
    this.enableBackdropBlur = true,
    this.bypassBlurDuringRouteTransition = true,
  });

  @override
  Widget build(BuildContext context) {
    final resolvedFill = fillColor ?? IosColors.glassFill;
    final resolvedBorder = borderColor ?? IosColors.glassSpecularBorder;
    final surface = Container(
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
    );

    final Widget blurredSurface;
    if (!enableBackdropBlur) {
      blurredSurface = surface;
    } else if (bypassBlurDuringRouteTransition) {
      blurredSurface = _RouteTransitionBlurGate(
        blurSigma: blurSigma,
        child: surface,
      );
    } else {
      blurredSurface = BackdropFilter(
        filter: ImageFilter.blur(
          sigmaX: blurSigma,
          sigmaY: blurSigma,
          tileMode: TileMode.clamp,
        ),
        child: surface,
      );
    }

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
      child: ClipRRect(borderRadius: borderRadius, child: blurredSurface),
    );
  }
}

/// Suppresses [BackdropFilter] only while the enclosing [ModalRoute]'s primary
/// or secondary transition animation is actively running (`forward`/`reverse`),
/// using status listeners exclusively so zero per-frame builds occur.
class _RouteTransitionBlurGate extends StatefulWidget {
  final double blurSigma;
  final Widget child;

  const _RouteTransitionBlurGate({
    required this.blurSigma,
    required this.child,
  });

  @override
  State<_RouteTransitionBlurGate> createState() =>
      _RouteTransitionBlurGateState();
}

class _RouteTransitionBlurGateState extends State<_RouteTransitionBlurGate> {
  Animation<double>? _primary;
  Animation<double>? _secondary;
  bool _transitioning = false;

  static bool _isAnimating(Animation<double>? animation) {
    if (animation == null) return false;
    final status = animation.status;
    return status == AnimationStatus.forward ||
        status == AnimationStatus.reverse;
  }

  void _onStatusChanged(AnimationStatus _) {
    final next = _isAnimating(_primary) || _isAnimating(_secondary);
    if (next == _transitioning || !mounted) return;
    setState(() => _transitioning = next);
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final route = ModalRoute.of(context);
    final nextPrimary = route?.animation;
    final nextSecondary = route?.secondaryAnimation;
    if (!identical(nextPrimary, _primary)) {
      _primary?.removeStatusListener(_onStatusChanged);
      _primary = nextPrimary;
      _primary?.addStatusListener(_onStatusChanged);
    }
    if (!identical(nextSecondary, _secondary)) {
      _secondary?.removeStatusListener(_onStatusChanged);
      _secondary = nextSecondary;
      _secondary?.addStatusListener(_onStatusChanged);
    }
    _transitioning = _isAnimating(_primary) || _isAnimating(_secondary);
  }

  @override
  void dispose() {
    _primary?.removeStatusListener(_onStatusChanged);
    _secondary?.removeStatusListener(_onStatusChanged);
    _primary = null;
    _secondary = null;
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    if (_transitioning) return widget.child;
    return BackdropFilter(
      filter: ImageFilter.blur(
        sigmaX: widget.blurSigma,
        sigmaY: widget.blurSigma,
        tileMode: TileMode.clamp,
      ),
      child: widget.child,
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
  final bool enableBackdropBlur;

  const LiquidGlassActionPill({
    super.key,
    required this.actions,
    this.height = 40,
    this.enableBackdropBlur = true,
  });

  @override
  Widget build(BuildContext context) {
    return LiquidGlassContainer(
      height: height,
      padding: const EdgeInsets.symmetric(horizontal: 6),
      borderRadius: BorderRadius.circular(height / 2),
      blurSigma: 12,
      enableBackdropBlur: enableBackdropBlur,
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
