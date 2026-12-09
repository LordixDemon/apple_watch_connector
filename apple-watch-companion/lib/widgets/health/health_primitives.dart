import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/health_colors.dart';
import '../../theme/ios_colors.dart';

export 'health_units.dart';

/// Shared formatting and progress clamping helpers for Health UI cards.
abstract final class HealthFormat {
  static String clock(int epochMs) {
    if (epochMs <= 0) return '—';
    final dt = DateTime.fromMillisecondsSinceEpoch(epochMs).toLocal();
    return '${dt.hour.toString().padLeft(2, '0')}:${dt.minute.toString().padLeft(2, '0')}';
  }

  static String dateTime(int epochMs) {
    final dt = DateTime.fromMillisecondsSinceEpoch(epochMs).toLocal();
    final mo = dt.month.toString().padLeft(2, '0');
    final da = dt.day.toString().padLeft(2, '0');
    final hr = dt.hour.toString().padLeft(2, '0');
    final mn = dt.minute.toString().padLeft(2, '0');
    return '$mo-$da · $hr:$mn';
  }

  static String compactNumber(double value, {int decimals = 1}) {
    if ((value - value.roundToDouble()).abs() < 1e-6) {
      return value.round().toString();
    }
    return value.toStringAsFixed(decimals);
  }

  static double safeProgress(num value, num goal, {double max = 1.0}) {
    if (goal <= 0 || !value.isFinite || !goal.isFinite) return 0.0;
    final ratio = value / goal;
    if (!ratio.isFinite) return 0.0;
    return ratio.clamp(0.0, max).toDouble();
  }

  static String formatMinutes(int minutes, {String? locale}) {
    final code = (locale ?? 'en').toLowerCase();
    final hours = minutes ~/ 60;
    final rem = minutes % 60;
    if (code.startsWith('ru')) {
      if (minutes <= 0) return '0 мин';
      if (hours == 0) return '$rem мин';
      if (rem == 0) return '$hours ч';
      return '$hours ч $rem мин';
    }
    if (code.startsWith('zh')) {
      if (minutes <= 0) return '0分';
      if (hours == 0) return '$rem分';
      if (rem == 0) return '$hours小时';
      return '$hours小时$rem分';
    }
    if (code.startsWith('ko')) {
      if (minutes <= 0) return '0분';
      if (hours == 0) return '$rem분';
      if (rem == 0) return '$hours시간';
      return '$hours시간 $rem분';
    }
    if (minutes <= 0) return '0m';
    if (hours == 0) return '${rem}m';
    if (rem == 0) return '${hours}h';
    return '${hours}h ${rem}m';
  }
}

/// Standard iOS 26.2 rounded Bento dark card container shared across Health sections.
class HealthSectionCard extends StatelessWidget {
  final Widget child;

  const HealthSectionCard({super.key, required this.child});

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.symmetric(
        horizontal: CompanionSpacing.pageInset,
      ),
      child: Container(
        padding: const EdgeInsets.all(18),
        decoration: BoxDecoration(
          color: IosColors.secondaryGroupedBackground,
          borderRadius: BorderRadius.circular(CompanionSpacing.cardRadius),
          border: Border.all(
            color: IosColors.cardSpecularBorder,
            width: 0.5,
          ),
        ),
        child: child,
      ),
    );
  }
}

/// Uppercase section header typography shared across Health dashboard cards.
class HealthSectionTitle extends StatelessWidget {
  final String text;
  final int? maxLines;

  const HealthSectionTitle(this.text, {super.key, this.maxLines});

  @override
  Widget build(BuildContext context) {
    return Text(
      text,
      style: const TextStyle(
        color: IosColors.secondaryLabel,
        fontSize: 12,
        fontWeight: FontWeight.w700,
        letterSpacing: 0.5,
      ),
      maxLines: maxLines,
      overflow: maxLines == null ? null : TextOverflow.ellipsis,
    );
  }
}

/// Labeled horizontal progress bar used by Sleep stages and legacy Activity rings.
class HealthProgressBar extends StatelessWidget {
  final String title;
  final String valueText;
  final double progress;
  final Color color;

  const HealthProgressBar({
    super.key,
    required this.title,
    required this.valueText,
    required this.progress,
    required this.color,
  });

  @override
  Widget build(BuildContext context) {
    final clamped = progress.isFinite ? progress.clamp(0.0, 1.0) : 0.0;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Row(
          mainAxisAlignment: MainAxisAlignment.spaceBetween,
          children: [
            Expanded(
              child: Text(
                title,
                style: const TextStyle(
                  color: IosColors.label,
                  fontSize: 13,
                  fontWeight: FontWeight.w600,
                ),
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
              ),
            ),
            const SizedBox(width: 8),
            Text(
              valueText,
              style: TextStyle(
                color: color,
                fontSize: 12,
                fontWeight: FontWeight.w700,
                fontFeatures: const [FontFeature.tabularFigures()],
              ),
            ),
          ],
        ),
        const SizedBox(height: 6),
        ClipRRect(
          borderRadius: BorderRadius.circular(4),
          child: Container(
            height: 7,
            width: double.infinity,
            color: color.withValues(alpha: 0.2),
            alignment: Alignment.centerLeft,
            child: FractionallySizedBox(
              widthFactor: clamped,
              child: Container(color: color),
            ),
          ),
        ),
      ],
    );
  }
}

/// Compact metric card tile used in responsive Health grids (Vitals & Performance).
class HealthMetricTile extends StatelessWidget {
  final IconData icon;
  final Color color;
  final String label;
  final String value;
  final String unit;
  final String? detail;
  final bool accentUnit;

  const HealthMetricTile({
    super.key,
    required this.icon,
    required this.color,
    required this.label,
    required this.value,
    this.unit = '',
    this.detail,
    this.accentUnit = true,
  });

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: HealthColors.metricTileBackground,
        borderRadius: BorderRadius.circular(18),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(icon, color: color, size: 15),
              const SizedBox(width: 5),
              Expanded(
                child: Text(
                  label,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 12,
                    fontWeight: FontWeight.w600,
                  ),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                ),
              ),
            ],
          ),
          const SizedBox(height: 8),
          Row(
            crossAxisAlignment: CrossAxisAlignment.baseline,
            textBaseline: TextBaseline.alphabetic,
            children: [
              Flexible(
                child: Text(
                  value,
                  style: TextStyle(
                    color: IosColors.label,
                    fontSize: accentUnit ? 22 : 21,
                    fontWeight: FontWeight.w800,
                    fontFeatures: const [FontFeature.tabularFigures()],
                  ),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                ),
              ),
              if (unit.isNotEmpty) ...[
                const SizedBox(width: 4),
                Text(
                  unit,
                  style: TextStyle(
                    color: accentUnit ? color : IosColors.secondaryLabel,
                    fontSize: accentUnit ? 11 : 12,
                    fontWeight: accentUnit ? FontWeight.w700 : FontWeight.w600,
                  ),
                ),
              ],
            ],
          ),
          if (detail != null) ...[
            const SizedBox(height: 2),
            Text(
              detail!,
              style: const TextStyle(
                color: IosColors.secondaryLabel,
                fontSize: 10,
              ),
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
            ),
          ],
        ],
      ),
    );
  }
}

/// Responsive 2-column (mobile) / 3-column (desktop) tile grid for Health metrics.
class HealthMetricGrid extends StatelessWidget {
  final List<Widget> children;
  final double minTileWidth;

  const HealthMetricGrid({
    super.key,
    required this.children,
    this.minTileWidth = 0,
  });

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(
      builder: (context, constraints) {
        final maxW = constraints.maxWidth;
        const spacing = 10.0;
        final cols = maxW >= 560 ? 3 : (maxW < 230 ? 1 : 2);
        final tileWidth = math.max(
          0.0,
          (maxW - spacing * (cols - 1)) / cols,
        );
        final width = math.min(
          maxW,
          minTileWidth > 0 ? math.max(minTileWidth, tileWidth) : tileWidth,
        );
        return Wrap(
          spacing: spacing,
          runSpacing: spacing,
          children: [
            for (final child in children) SizedBox(width: width, child: child),
          ],
        );
      },
    );
  }
}
