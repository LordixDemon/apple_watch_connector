import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import '../../theme/ios_colors.dart';

/// Elongated iOS 26.2 pill switch (`56 × 28 pt` visual, green `#30D158` ON state)
/// with minimum `48 pt` touch target and crisp oval white thumb.
class Ios26Switch extends StatelessWidget {
  final bool value;
  final ValueChanged<bool>? onChanged;
  final Color activeColor;

  const Ios26Switch({
    super.key,
    required this.value,
    required this.onChanged,
    this.activeColor = IosColors.systemGreen,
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
          padding: const EdgeInsets.symmetric(vertical: 8),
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
class Ios26Slider extends StatelessWidget {
  final double value;
  final double min;
  final double max;
  final int? divisions;
  final ValueChanged<double>? onChanged;
  final ValueChanged<double>? onChangeEnd;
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
    this.activeColor = IosColors.systemOrange,
    this.leading,
    this.trailing,
  });

  double get _fraction {
    if (max <= min) return 0;
    return ((value - min) / (max - min)).clamp(0.0, 1.0);
  }

  double _valueForLocalX(double dx, double trackWidth) {
    final t = (dx / trackWidth).clamp(0.0, 1.0);
    var raw = min + t * (max - min);
    if (divisions != null && divisions! > 0) {
      final step = (max - min) / divisions!;
      raw = min + (raw - min) ~/ step * step;
      final rounded = min + ((t * divisions!).round() * step);
      raw = rounded.clamp(min, max);
    }
    return raw;
  }

  @override
  Widget build(BuildContext context) {
    final enabled = onChanged != null;
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
      child: Row(
        children: [
          if (leading != null) ...[leading!, const SizedBox(width: 12)],
          Expanded(
            child: LayoutBuilder(
              builder: (context, constraints) {
                final trackWidth = constraints.maxWidth;
                const thumbW = 34.0;
                const thumbH = 22.0;
                final usable = (trackWidth - thumbW).clamp(1.0, trackWidth);
                final thumbLeft = usable * _fraction;

                void emit(double dx) {
                  if (!enabled) return;
                  final next = _valueForLocalX(dx - thumbW / 2, usable);
                  if ((next - value).abs() > 1e-6) {
                    onChanged!(next);
                  }
                }

                return GestureDetector(
                  behavior: HitTestBehavior.opaque,
                  onTapDown: enabled
                      ? (d) {
                          HapticFeedback.selectionClick();
                          emit(d.localPosition.dx);
                          onChangeEnd?.call(
                            _valueForLocalX(
                              d.localPosition.dx - thumbW / 2,
                              usable,
                            ),
                          );
                        }
                      : null,
                  onHorizontalDragUpdate: enabled
                      ? (d) => emit(d.localPosition.dx)
                      : null,
                  onHorizontalDragEnd: enabled
                      ? (_) => onChangeEnd?.call(value)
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
                        if (divisions != null && divisions! > 1)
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
                                    divisions! + 1,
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
                          width: (thumbLeft + thumbW / 2).clamp(0, trackWidth),
                          decoration: BoxDecoration(
                            color: enabled
                                ? activeColor
                                : IosColors.systemGray2,
                            borderRadius: BorderRadius.circular(2.5),
                          ),
                        ),
                        // Wide white pill thumb
                        Positioned(
                          left: thumbLeft,
                          child: Container(
                            width: thumbW,
                            height: thumbH,
                            decoration: BoxDecoration(
                              color: CupertinoColors.white,
                              borderRadius: BorderRadius.circular(thumbH / 2),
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
          if (trailing != null) ...[const SizedBox(width: 12), trailing!],
        ],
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
