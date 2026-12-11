import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../models/health_dashboard.dart';
import '../../theme/health_colors.dart';
import '../../theme/ios_colors.dart';
import 'health_primitives.dart';

/// Selectable activity series plotted by [ActivityTrendChart].
enum ActivityTrendMetric { move, exercise, stand, steps, distance }

/// Interactive 7-day or 30-day trailing activity bar chart with selectable
/// metric pills (Move kcal / Exercise min / Stand hr / Steps / Distance).
class ActivityTrendChart extends StatefulWidget {
  final List<DailyActivityPoint> trend;
  final bool dense;

  const ActivityTrendChart({
    super.key,
    required this.trend,
    required this.dense,
  });

  @override
  State<ActivityTrendChart> createState() => _ActivityTrendChartState();
}

class _ActivityTrendChartState extends State<ActivityTrendChart> {
  ActivityTrendMetric? _selectedMetric;

  ActivityTrendMetric _effectiveMetric() {
    if (_selectedMetric != null) return _selectedMetric!;
    final hasKcal = widget.trend.any((d) => d.activeEnergyKcal > 1.0);
    if (hasKcal) return ActivityTrendMetric.move;
    final hasSteps = widget.trend.any((d) => d.steps > 1.0);
    if (hasSteps) return ActivityTrendMetric.steps;
    final hasExercise = widget.trend.any((d) => d.exerciseMinutes > 0.0);
    if (hasExercise) return ActivityTrendMetric.exercise;
    final hasStand = widget.trend.any((d) => d.standHours > 0);
    if (hasStand) return ActivityTrendMetric.stand;
    final hasDistance = widget.trend.any((d) => d.distanceMeters > 0.0);
    if (hasDistance) return ActivityTrendMetric.distance;
    return ActivityTrendMetric.move;
  }

  static double _valueFor(DailyActivityPoint d, ActivityTrendMetric metric) =>
      switch (metric) {
        ActivityTrendMetric.move => d.activeEnergyKcal,
        ActivityTrendMetric.exercise => d.exerciseMinutes,
        ActivityTrendMetric.stand => d.standHours.toDouble(),
        ActivityTrendMetric.steps => d.steps,
        ActivityTrendMetric.distance => d.distanceMeters / 1000.0,
      };

  static String _formatValue(double v, ActivityTrendMetric metric) {
    if (metric == ActivityTrendMetric.distance) {
      return v.toStringAsFixed(1);
    }
    return v.round().toString();
  }

  static ({String label, String unit, Color color}) _metaFor(
    ActivityTrendMetric metric,
    AppLocalizations s,
    HealthUnits units,
  ) => switch (metric) {
    ActivityTrendMetric.move => (
      label: s.move,
      unit: units.kcal,
      color: IosColors.activityRed,
    ),
    ActivityTrendMetric.exercise => (
      label: s.exercise,
      unit: units.min,
      color: IosColors.activityGreen,
    ),
    ActivityTrendMetric.stand => (
      label: s.stand,
      unit: units.hr,
      color: IosColors.activityBlue,
    ),
    ActivityTrendMetric.steps => (
      label: s.steps,
      unit: s.steps.toLowerCase(),
      color: IosColors.systemOrange,
    ),
    ActivityTrendMetric.distance => (
      label: s.healthDistance,
      unit: units.km,
      color: IosColors.fitnessDistanceCyan,
    ),
  };

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final units = HealthUnits.of(s.localeName);
    final metric = _effectiveMetric();
    final meta = _metaFor(metric, s, units);
    final values = widget.trend
        .map((d) => _valueFor(d, metric))
        .toList(growable: false);
    final rawMax = values.fold<double>(0.0, math.max);
    final maxVal = rawMax > 0.0 ? rawMax : 1.0;

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        SingleChildScrollView(
          scrollDirection: Axis.horizontal,
          child: Row(
            children: [
              for (final m in ActivityTrendMetric.values) ...[
                if (m != ActivityTrendMetric.values.first)
                  const SizedBox(width: 6),
                _MetricSelectorPill(
                  label: _metaFor(m, s, units).label,
                  color: _metaFor(m, s, units).color,
                  selected: m == metric,
                  onTap: () => setState(() => _selectedMetric = m),
                ),
              ],
            ],
          ),
        ),
        const SizedBox(height: 12),
        Row(
          mainAxisAlignment: MainAxisAlignment.spaceBetween,
          children: [
            Expanded(
              child: Text(
                meta.label,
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
              '${units.maxPrefix} ${_formatValue(rawMax, metric)} ${meta.unit}',
              style: const TextStyle(
                color: IosColors.secondaryLabel,
                fontSize: 12,
                fontFeatures: [FontFeature.tabularFigures()],
              ),
            ),
          ],
        ),
        const SizedBox(height: 14),
        SizedBox(
          height: widget.dense ? 116 : 132,
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.end,
            children: [
              for (var i = 0; i < widget.trend.length; i++)
                Expanded(
                  child: Padding(
                    padding: EdgeInsets.symmetric(
                      horizontal: widget.dense ? 1.0 : 3.0,
                    ),
                    child: _TrendBarColumn(
                      value: values[i],
                      valueLabel: _formatValue(values[i], metric),
                      maxValue: maxVal,
                      color: meta.color,
                      dense: widget.dense,
                      dayLabel: widget.dense
                          ? null
                          : (widget.trend[i].dateIso.length >= 10
                                ? widget.trend[i].dateIso.substring(8, 10)
                                : widget.trend[i].dateIso),
                    ),
                  ),
                ),
            ],
          ),
        ),
        if (widget.dense && widget.trend.isNotEmpty) ...[
          const SizedBox(height: 6),
          Row(
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              for (final idx in <int>{
                0,
                widget.trend.length ~/ 3,
                (widget.trend.length * 2) ~/ 3,
                widget.trend.length - 1,
              })
                Text(
                  widget.trend[idx].dateIso.length >= 10
                      ? widget.trend[idx].dateIso.substring(5, 10)
                      : widget.trend[idx].dateIso,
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

class _MetricSelectorPill extends StatelessWidget {
  final String label;
  final Color color;
  final bool selected;
  final VoidCallback onTap;

  const _MetricSelectorPill({
    required this.label,
    required this.color,
    required this.selected,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      onTap: onTap,
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 140),
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
        decoration: BoxDecoration(
          color: selected
              ? color.withValues(alpha: 0.22)
              : HealthColors.metricTileBackground,
          borderRadius: BorderRadius.circular(999),
          border: Border.all(
            color: selected
                ? color.withValues(alpha: 0.7)
                : IosColors.separator.withValues(alpha: 0.35),
            width: selected ? 1.0 : 0.6,
          ),
        ),
        child: Text(
          label,
          style: TextStyle(
            color: selected ? color : IosColors.secondaryLabel,
            fontSize: 11.5,
            fontWeight: selected ? FontWeight.w700 : FontWeight.w600,
          ),
        ),
      ),
    );
  }
}

class _TrendBarColumn extends StatelessWidget {
  final double value;
  final String valueLabel;
  final double maxValue;
  final Color color;
  final String? dayLabel;
  final bool dense;

  const _TrendBarColumn({
    required this.value,
    required this.valueLabel,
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
            valueLabel,
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 10,
              fontWeight: FontWeight.w600,
              fontFeatures: [FontFeature.tabularFigures()],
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
