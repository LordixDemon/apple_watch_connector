import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import '../../theme/ios_colors.dart';

/// Elongated iOS 26.2 pill switch (`56 × 28 pt` visual, green `#30D158` ON state)
/// with minimum `48 pt` touch target and crisp oval white thumb.
class Ios26Switch extends StatelessWidget {
  final bool value;
  final ValueChanged<bool>? onChanged;
  final Color activeColor;
  final EdgeInsetsGeometry padding;

  const Ios26Switch({
    super.key,
    required this.value,
    required this.onChanged,
    this.activeColor = IosColors.systemGreen,
    this.padding = const EdgeInsets.symmetric(vertical: 8),
  });

  @override
  Widget build(BuildContext context) {
    final enabled = onChanged != null;
    return Semantics(
      toggled: value,
      enabled: enabled,
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: enabled
            ? () {
                HapticFeedback.selectionClick();
                onChanged!(!value);
              }
            : null,
        child: Padding(
          padding: padding,
          child: Opacity(
            opacity: enabled ? 1.0 : 0.45,
            child: AnimatedContainer(
              duration: const Duration(milliseconds: 210),
              curve: Curves.easeOutCubic,
              width: 56,
              height: 28,
              padding: const EdgeInsets.all(2.5),
              decoration: BoxDecoration(
                color: value ? activeColor : IosColors.systemGray4,
                borderRadius: BorderRadius.circular(14),
              ),
              child: AnimatedAlign(
                duration: const Duration(milliseconds: 210),
                curve: Curves.easeOutCubic,
                alignment: value ? Alignment.centerRight : Alignment.centerLeft,
                child: Container(
                  width: 31,
                  height: 23,
                  decoration: BoxDecoration(
                    color: CupertinoColors.white,
                    borderRadius: BorderRadius.circular(11.5),
                    boxShadow: const [
                      BoxShadow(
                        color: Color(0x40000000),
                        blurRadius: 4,
                        offset: Offset(0, 1.5),
                      ),
                    ],
                  ),
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }
}

/// Wide-pill iOS 26.2 slider with Watch Orange `#FF9F0A` active track, wide white
/// capsule thumb (`34 × 22 pt`), optional step dots, and leading/trailing icons.
class Ios26Slider extends StatefulWidget {
  final double value;
  final double min;
  final double max;
  final int? divisions;
  final ValueChanged<double>? onChanged;
  final ValueChanged<double>? onChangeEnd;
  final VoidCallback? onChangeCancel;
  final Color activeColor;
  final Widget? leading;
  final Widget? trailing;

  const Ios26Slider({
    super.key,
    required this.value,
    this.min = 0.0,
    this.max = 1.0,
    this.divisions,
    required this.onChanged,
    this.onChangeEnd,
    this.onChangeCancel,
    this.activeColor = IosColors.systemOrange,
    this.leading,
    this.trailing,
  });

  @override
  State<Ios26Slider> createState() => _Ios26SliderState();
}

class _Ios26SliderState extends State<Ios26Slider> {
  double? _dragValue;

  double get _effectiveValue =>
      (_dragValue ?? widget.value).clamp(widget.min, widget.max);

  double get _fraction {
    if (widget.max <= widget.min) return 0;
    return ((_effectiveValue - widget.min) / (widget.max - widget.min))
        .clamp(0.0, 1.0);
  }

  double get _step {
    final range = widget.max - widget.min;
    if (range <= 0) return 0;
    if (widget.divisions != null && widget.divisions! > 0) {
      return range / widget.divisions!;
    }
    return range * 0.1;
  }

  double _steppedValue(int delta) {
    final step = _step;
    if (step <= 0) return _effectiveValue;
    final raw = (_effectiveValue + delta * step).clamp(widget.min, widget.max);
    if (widget.divisions != null && widget.divisions! > 0) {
      final idx = ((raw - widget.min) / step)
          .round()
          .clamp(0, widget.divisions!);
      return (widget.min + idx * step).clamp(widget.min, widget.max);
    }
    return raw;
  }

  String _semanticValue(double value) {
    if (widget.max <= widget.min) return '0%';
    final pct =
        (((value - widget.min) / (widget.max - widget.min)).clamp(0.0, 1.0) *
                100)
            .round();
    return '$pct%';
  }

  void _setDragValue(double? next) {
    if (_dragValue == next) return;
    if (mounted) {
      setState(() => _dragValue = next);
    } else {
      _dragValue = next;
    }
  }

  void _commitSemanticStep(int delta) {
    if (widget.onChanged == null) return;
    final next = _steppedValue(delta);
    if ((next - _effectiveValue).abs() <= 1e-6) return;
    HapticFeedback.selectionClick();
    _setDragValue(null);
    widget.onChanged!(next);
    widget.onChangeEnd?.call(next);
  }

  @override
  void didUpdateWidget(covariant Ios26Slider oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.onChanged == null && _dragValue != null) {
      _dragValue = null;
      final onCancel = widget.onChangeCancel;
      if (onCancel != null) {
        WidgetsBinding.instance.addPostFrameCallback((_) {
          if (mounted) onCancel();
        });
      }
    }
  }

  double _valueForLocalX(double dx, double trackWidth) {
    if (trackWidth <= 0) return widget.min;
    final t = (dx / trackWidth).clamp(0.0, 1.0);
    if (widget.divisions != null && widget.divisions! > 0) {
      final step = (widget.max - widget.min) / widget.divisions!;
      return (widget.min + ((t * widget.divisions!).round() * step))
          .clamp(widget.min, widget.max);
    }
    return (widget.min + t * (widget.max - widget.min))
        .clamp(widget.min, widget.max);
  }

  @override
  Widget build(BuildContext context) {
    final enabled = widget.onChanged != null;
    final canStep = enabled && widget.max > widget.min;
    return Semantics(
      slider: true,
      enabled: enabled,
      value: _semanticValue(_effectiveValue),
      increasedValue: canStep ? _semanticValue(_steppedValue(1)) : null,
      decreasedValue: canStep ? _semanticValue(_steppedValue(-1)) : null,
      onIncrease: canStep ? () => _commitSemanticStep(1) : null,
      onDecrease: canStep ? () => _commitSemanticStep(-1) : null,
      child: Opacity(
        opacity: enabled ? 1.0 : 0.45,
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
          child: Row(
            children: [
              if (widget.leading != null) ...[
                ExcludeSemantics(child: widget.leading!),
                const SizedBox(width: 12),
              ],
              Expanded(
                child: LayoutBuilder(
                  builder: (context, constraints) {
                    final rawWidth = constraints.maxWidth;
                    final trackWidth =
                        rawWidth.isFinite && rawWidth > 0 ? rawWidth : 0.0;
                    const thumbW = 34.0;
                    const thumbH = 22.0;
                    final usable =
                        trackWidth > thumbW ? trackWidth - thumbW : 1.0;
                    final thumbLeft =
                        trackWidth > thumbW ? usable * _fraction : 0.0;
                    final renderedThumbW =
                        trackWidth < thumbW ? trackWidth : thumbW;

                    void updateDrag(double dx) {
                      if (!enabled || trackWidth <= 0) return;
                      final next = _valueForLocalX(dx - thumbW / 2, usable);
                      final previous = _dragValue ?? widget.value;
                      _setDragValue(next);
                      if ((next - previous).abs() > 1e-6) {
                        widget.onChanged!(next);
                      }
                    }

                    return GestureDetector(
                      behavior: HitTestBehavior.opaque,
                      excludeFromSemantics: true,
                      onTapUp: enabled
                          ? (d) {
                              if (trackWidth <= 0) return;
                              HapticFeedback.selectionClick();
                              final next = _valueForLocalX(
                                d.localPosition.dx - thumbW / 2,
                                usable,
                              );
                              _setDragValue(null);
                              if ((next - widget.value).abs() > 1e-6) {
                                widget.onChanged!(next);
                              }
                              widget.onChangeEnd?.call(next);
                            }
                          : null,
                      onHorizontalDragStart: enabled
                          ? (d) => updateDrag(d.localPosition.dx)
                          : null,
                      onHorizontalDragUpdate: enabled
                          ? (d) => updateDrag(d.localPosition.dx)
                          : null,
                      onHorizontalDragEnd: enabled
                          ? (_) {
                              final committed = _dragValue ?? widget.value;
                              _setDragValue(null);
                              widget.onChangeEnd?.call(committed);
                            }
                          : null,
                      onHorizontalDragCancel: enabled
                          ? () {
                              if (_dragValue != null) {
                                _setDragValue(null);
                                widget.onChangeCancel?.call();
                              }
                            }
                          : null,
                      child: SizedBox(
                        height: 36,
                        child: Stack(
                          alignment: Alignment.centerLeft,
                          children: [
                            // Base inactive track
                            Container(
                              height: 5,
                              width: trackWidth,
                              decoration: BoxDecoration(
                                color: IosColors.systemGray4,
                                borderRadius: BorderRadius.circular(2.5),
                              ),
                            ),
                            // Stepped tick marks (Text Size slider style)
                            if (widget.divisions != null &&
                                widget.divisions! > 1 &&
                                trackWidth >=
                                    thumbW + (widget.divisions! + 1) * 3.0)
                              Positioned.fill(
                                child: Align(
                                  alignment: Alignment.bottomCenter,
                                  child: Padding(
                                    padding: const EdgeInsets.only(
                                      left: thumbW / 2,
                                      right: thumbW / 2,
                                      bottom: 2,
                                    ),
                                    child: Row(
                                      mainAxisAlignment:
                                          MainAxisAlignment.spaceBetween,
                                      children: List.generate(
                                        widget.divisions! + 1,
                                        (_) => Container(
                                          width: 3,
                                          height: 3,
                                          decoration: const BoxDecoration(
                                            color: IosColors.systemGray3,
                                            shape: BoxShape.circle,
                                          ),
                                        ),
                                      ),
                                    ),
                                  ),
                                ),
                              ),
                            // Active orange track
                            Container(
                              height: 5,
                              width: trackWidth <= 0
                                  ? 0.0
                                  : (thumbLeft + renderedThumbW / 2)
                                      .clamp(0.0, trackWidth),
                              decoration: BoxDecoration(
                                color: enabled
                                    ? widget.activeColor
                                    : IosColors.systemGray2,
                                borderRadius: BorderRadius.circular(2.5),
                              ),
                            ),
                            // Wide white pill thumb
                            if (renderedThumbW > 0)
                              Positioned(
                                left: thumbLeft,
                                child: Container(
                                  width: renderedThumbW,
                                  height: thumbH,
                                  decoration: BoxDecoration(
                                    color: CupertinoColors.white,
                                    borderRadius: BorderRadius.circular(
                                      thumbH / 2,
                                    ),
                                    boxShadow: const [
                                      BoxShadow(
                                        color: Color(0x55000000),
                                        blurRadius: 6,
                                        offset: Offset(0, 2),
                                      ),
                                    ],
                                  ),
                                ),
                              ),
                          ],
                        ),
                      ),
                    );
                  },
                ),
              ),
              if (widget.trailing != null) ...[
                const SizedBox(width: 12),
                ExcludeSemantics(child: widget.trailing!),
              ],
            ],
          ),
        ),
      ),
    );
  }
}

/// Health.app iOS 26.2 category ambient top-glow layer (`306 pt` vertical fade
/// from a rich category tint into pure OLED `#000000`).
class AmbientTopGlow extends StatelessWidget {
  final Color glowColor;
  final double height;
  final Widget child;

  const AmbientTopGlow({
    super.key,
    required this.glowColor,
    this.height = 306,
    required this.child,
  });

  @override
  Widget build(BuildContext context) {
    return Stack(
      children: [
        const Positioned.fill(
          child: ColoredBox(color: IosColors.systemBackground),
        ),
        Positioned(
          top: 0,
          left: 0,
          right: 0,
          height: height,
          child: IgnorePointer(
            child: DecoratedBox(
              decoration: BoxDecoration(
                gradient: LinearGradient(
                  begin: Alignment.topCenter,
                  end: Alignment.bottomCenter,
                  stops: const [0.0, 0.58, 1.0],
                  colors: [
                    glowColor,
                    glowColor.withValues(alpha: 0.32),
                    IosColors.systemBackground,
                  ],
                ),
              ),
            ),
          ),
        ),
        child,
      ],
    );
  }
}
