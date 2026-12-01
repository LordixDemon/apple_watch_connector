import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../models/health_dashboard.dart';
import '../../theme/ios_colors.dart';
import 'health_primitives.dart';

/// 7-day or 30-day trailing activity bar chart (active kcal or steps fallback).
class ActivityTrendChart extends StatelessWidget {
  final List<DailyActivityPoint> trend;
  final bool dense;

  const ActivityTrendChart({
    super.key,
    required this.trend,
    required this.dense,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final units = HealthUnits.of(s.localeName);
    final maxKcal = trend.fold<double>(
      1.0,
      (prev, d) => math.max(prev, d.activeEnergyKcal),
    );
    final maxSteps = trend.fold<double>(
      1.0,
      (prev, d) => math.max(prev, d.steps),
    );
    final useSteps = maxKcal <= 1.0 && maxSteps > 1.0;
    final maxVal = useSteps ? maxSteps : maxKcal;
    final accent = useSteps ? IosColors.systemOrange : IosColors.activityRed;
    final unit = useSteps ? s.steps.toLowerCase() : units.kcal;

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Row(
          mainAxisAlignment: MainAxisAlignment.spaceBetween,
          children: [
            Expanded(
              child: Text(
                useSteps ? s.steps : s.move,
                style: const TextStyle(
                  color: IosColors.label,
                  fontSize: 14,
                  fontWeight: FontWeight.w700,
                ),
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
              ),
            ),
            const SizedBox(width: 8),
            Text(
              '${units.maxPrefix} ${maxVal.round()} $unit',
              style: const TextStyle(
                color: IosColors.secondaryLabel,
                fontSize: 12,
              ),
            ),
          ],
        ),
        const SizedBox(height: 14),
        SizedBox(
          height: dense ? 116 : 132,
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.end,
            children: [
              for (var i = 0; i < trend.length; i++)
                Expanded(
                  child: Padding(
                    padding: EdgeInsets.symmetric(horizontal: dense ? 1.0 : 3.0),
                    child: _TrendBarColumn(
                      value: useSteps
                          ? trend[i].steps
                          : trend[i].activeEnergyKcal,
                      maxValue: maxVal,
                      color: accent,
                      dense: dense,
                      dayLabel: dense
                          ? null
                          : (trend[i].dateIso.length >= 10
                                ? trend[i].dateIso.substring(8, 10)
                                : trend[i].dateIso),
                    ),
                  ),
                ),
            ],
          ),
        ),
        if (dense && trend.isNotEmpty) ...[
          const SizedBox(height: 6),
          Row(
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              for (final idx in <int>{
                0,
                trend.length ~/ 3,
                (trend.length * 2) ~/ 3,
                trend.length - 1,
              })
                Text(
                  trend[idx].dateIso.length >= 10
                      ? trend[idx].dateIso.substring(5, 10)
                      : trend[idx].dateIso,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 10,
                    fontWeight: FontWeight.w600,
                  ),
                ),
            ],
          ),
        ],
      ],
    );
  }
}

class _TrendBarColumn extends StatelessWidget {
  final double value;
  final double maxValue;
  final Color color;
  final String? dayLabel;
  final bool dense;

  const _TrendBarColumn({
    required this.value,
    required this.maxValue,
    required this.color,
    required this.dayLabel,
    this.dense = false,
  });

  @override
  Widget build(BuildContext context) {
    final ratio = maxValue > 0 ? (value / maxValue).clamp(0.0, 1.0) : 0.0;
    return Column(
      mainAxisAlignment: MainAxisAlignment.end,
      children: [
        if (!dense && value > 0)
          Text(
            value.round().toString(),
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 10,
              fontWeight: FontWeight.w600,
            ),
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
          ),
        const SizedBox(height: 4),
        Expanded(
          child: Align(
            alignment: Alignment.bottomCenter,
            child: FractionallySizedBox(
              heightFactor: ratio > 0 ? math.max(0.08, ratio) : 0.04,
              child: Container(
                width: double.infinity,
                decoration: BoxDecoration(
                  color: value > 0 ? color : color.withValues(alpha: 0.18),
                  borderRadius: BorderRadius.circular(dense ? 2.5 : 5),
                ),
              ),
            ),
          ),
        ),
        if (dayLabel != null) ...[
          const SizedBox(height: 6),
          SizedBox(
            height: 14,
            child: FittedBox(
              fit: BoxFit.scaleDown,
              child: Text(
                dayLabel!,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 11,
                  fontWeight: FontWeight.w600,
                ),
              ),
            ),
          ),
        ],
      ],
    );
  }
}
