import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../models/health_dashboard.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import 'activity_rings_card.dart';
import 'health_category_browse.dart';
import 'health_primitives.dart';

/// iOS 26.2 Fitness.app 2-column Bento metric cards (`fitness/01_summary_top.png`):
/// Step Count (purple `#AF8CFF`) and Step Distance (cyan `#00C7FE`) with mini
/// hourly/daily bar charts and circular `(>)` indicator badges.
class FitnessBentoMetricRow extends StatelessWidget {
  final ActivityDashboard activity;
  final VoidCallback? onTapSteps;
  final VoidCallback? onTapDistance;

  const FitnessBentoMetricRow({
    super.key,
    required this.activity,
    this.onTapSteps,
    this.onTapDistance,
  });

  void _openMetricBreakdown(
    BuildContext context, {
    required String title,
    required Color accentColor,
    required Color glowColor,
    required bool isDistance,
  }) {
    Navigator.of(context).push(
      CupertinoPageRoute(
        builder: (_) => HealthCategoryDetailScreen.reactive(
          title: title,
          glowColor: glowColor,
          tintColor: accentColor,
          builder: (ctx, dashboard, _, _, _) {
            final act = dashboard?.activity ?? activity;
            return [
              DailyMetricBreakdownCard(
                activity: act,
                accentColor: accentColor,
                isDistance: isDistance,
              ),
              if (act.hasAnyData) ...[
                const SizedBox(height: 14),
                ActivityRingsCard(activity: act),
              ],
            ];
          },
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final hasSteps = activity.steps != null;
    final hasDist = activity.distanceWalkingRunningMeters != null;
    if (!hasSteps && !hasDist) return const SizedBox.shrink();

    final stepBars = activity.sevenDayTrend
        .map((d) => d.steps)
        .toList(growable: false);
    final distBars = activity.sevenDayTrend
        .map((d) => d.distanceMeters)
        .toList(growable: false);

    final stepsCard = hasSteps
        ? _BentoMetricTile(
            title: s.stepCountLabel,
            subtitle: s.healthToday,
            value: activity.steps!.round().toString(),
            accentColor: IosColors.fitnessStepsPurple,
            bars: stepBars,
            onTap:
                onTapSteps ??
                () => _openMetricBreakdown(
                  context,
                  title: s.stepCountLabel,
                  accentColor: IosColors.fitnessStepsPurple,
                  glowColor: const Color(0xFF2E1E59),
                  isDistance: false,
                ),
          )
        : null;

    final distKm = hasDist
        ? (activity.distanceWalkingRunningMeters! / 1000.0).toStringAsFixed(2)
        : null;
    final distanceCard = distKm != null
        ? _BentoMetricTile(
            title: s.stepDistanceLabel,
            subtitle: s.healthToday,
            value: s.km(distKm),
            accentColor: IosColors.fitnessDistanceCyan,
            bars: distBars,
            onTap:
                onTapDistance ??
                () => _openMetricBreakdown(
                  context,
                  title: s.stepDistanceLabel,
                  accentColor: IosColors.fitnessDistanceCyan,
                  glowColor: const Color(0xFF0A3A4D),
                  isDistance: true,
                ),
          )
        : null;

    return Padding(
      padding: const EdgeInsets.symmetric(
        horizontal: CompanionSpacing.pageInset,
      ),
      child: LayoutBuilder(
        builder: (context, constraints) {
          if (stepsCard != null &&
              distanceCard != null &&
              constraints.maxWidth >= 290) {
            return Row(
              children: [
                Expanded(child: stepsCard),
                const SizedBox(width: 10),
                Expanded(child: distanceCard),
              ],
            );
          }
          return Column(
            children: [
              ?stepsCard,
              if (stepsCard != null && distanceCard != null)
                const SizedBox(height: 10),
              ?distanceCard,
            ],
          );
        },
      ),
    );
  }
}

class _BentoMetricTile extends StatelessWidget {
  final String title;
  final String subtitle;
  final String value;
  final Color accentColor;
  final List<double> bars;
  final VoidCallback? onTap;

  const _BentoMetricTile({
    required this.title,
    required this.subtitle,
    required this.value,
    required this.accentColor,
    required this.bars,
    this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final card = Container(
      padding: const EdgeInsets.fromLTRB(16, 14, 14, 14),
      decoration: BoxDecoration(
        color: IosColors.secondaryGroupedBackground,
        borderRadius: BorderRadius.circular(CompanionSpacing.cardRadius),
        border: Border.all(color: IosColors.cardSpecularBorder, width: 0.5),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(
                  title,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(
                    color: IosColors.label,
                    fontSize: 16,
                    fontWeight: FontWeight.w600,
                    letterSpacing: -0.35,
                  ),
                ),
              ),
              const SizedBox(width: 4),
              Container(
                width: 20,
                height: 20,
                decoration: const BoxDecoration(
                  color: IosColors.tertiarySystemBackground,
                  shape: BoxShape.circle,
                ),
                child: const Icon(
                  CupertinoIcons.chevron_forward,
                  color: IosColors.secondaryLabel,
                  size: 11,
                ),
              ),
            ],
          ),
          const SizedBox(height: 8),
          Text(
            subtitle,
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 12.5,
            ),
          ),
          const SizedBox(height: 2),
          FittedBox(
            fit: BoxFit.scaleDown,
            alignment: Alignment.centerLeft,
            child: Text(
              value,
              maxLines: 1,
              style: TextStyle(
                color: accentColor,
                fontSize: 26,
                fontWeight: FontWeight.w700,
                letterSpacing: -0.5,
                fontFeatures: const [FontFeature.tabularFigures()],
              ),
            ),
          ),
          const SizedBox(height: 12),
          SizedBox(
            height: 46,
            child: _MiniVerticalBarChart(values: bars, color: accentColor),
          ),
        ],
      ),
    );
    if (onTap == null) return card;
    return GestureDetector(
      behavior: HitTestBehavior.opaque,
      onTap: onTap,
      child: card,
    );
  }
}

class _MiniVerticalBarChart extends StatelessWidget {
  final List<double> values;
  final Color color;

  const _MiniVerticalBarChart({required this.values, required this.color});

  @override
  Widget build(BuildContext context) {
    final samples = values.isEmpty ? List<double>.filled(12, 0.0) : values;
    final maxVal = samples.fold<double>(0.0, math.max);
    return Row(
      crossAxisAlignment: CrossAxisAlignment.end,
      children: [
        for (var i = 0; i < samples.length; i++) ...[
          Expanded(
            child: LayoutBuilder(
              builder: (context, constraints) {
                final ratio = maxVal > 0
                    ? (samples[i] / maxVal).clamp(0.08, 1.0)
                    : 0.08;
                final barH = math.max(4.0, constraints.maxHeight * ratio);
                final isLatest = i == samples.length - 1;
                return Align(
                  alignment: Alignment.bottomCenter,
                  child: Container(
                    width: 5,
                    height: barH,
                    decoration: BoxDecoration(
                      color: maxVal > 0
                          ? (isLatest ? color : color.withValues(alpha: 0.45))
                          : IosColors.systemGray4,
                      borderRadius: BorderRadius.circular(2.5),
                    ),
                  ),
                );
              },
            ),
          ),
          if (i < samples.length - 1) const SizedBox(width: 4),
        ],
      ],
    );
  }
}

/// iOS 26.2 Fitness.app 2-column Trends Bento card (`fitness/03_summary_scroll2.png`)
/// driven strictly by observed Watch trend history (never fabricated numbers).
class FitnessTrendsBentoCard extends StatelessWidget {
  final HealthDashboard dashboard;
  final VoidCallback? onTap;

  const FitnessTrendsBentoCard({
    super.key,
    required this.dashboard,
    this.onTap,
  });

  /// Returns `direction`: `1` (up), `-1` (down), or `0` (single point — no trend).
  static ({double avg, int direction})? _trendStats(List<double> values) {
    if (values.isEmpty) return null;
    final sum = values.reduce((a, b) => a + b);
    final avg = sum / values.length;
    final dir = values.length < 2 ? 0 : (values.last >= avg ? 1 : -1);
    return (avg: avg, direction: dir);
  }

  void _openTrendsDetail(BuildContext context, AppLocalizations s) {
    Navigator.of(context).push(
      CupertinoPageRoute(
        builder: (_) => HealthCategoryDetailScreen.reactive(
          title: s.trendsSection,
          glowColor: const Color(0xFF1A2A0A),
          tintColor: IosColors.fitnessLime,
          builder: (ctx, liveDash, _, _, _) {
            final d = liveDash ?? dashboard;
            return [
              if (d.activity.hasAnyData) ...[
                ActivityRingsCard(activity: d.activity),
                const SizedBox(height: 14),
                DailyMetricBreakdownCard(
                  activity: d.activity,
                  accentColor: IosColors.fitnessStepsPurple,
                  isDistance: false,
                ),
                const SizedBox(height: 14),
                DailyMetricBreakdownCard(
                  activity: d.activity,
                  accentColor: IosColors.fitnessDistanceCyan,
                  isDistance: true,
                ),
              ],
            ];
          },
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final trend = dashboard.activity.sevenDayTrend;
    final vitals = dashboard.vitals;

    final moveStats = _trendStats([
      for (final d in trend)
        if (d.activeEnergyKcal > 0) d.activeEnergyKcal,
    ]);
    final exStats = _trendStats([
      for (final d in trend)
        if (d.exerciseMinutes > 0) d.exerciseMinutes,
    ]);
    final standStats = _trendStats([
      for (final d in trend)
        if (d.standHours > 0) d.standHours.toDouble(),
    ]);
    final distStats = _trendStats([
      for (final d in trend)
        if (d.distanceMeters > 0) d.distanceMeters / 1000.0,
    ]);

    final items = <({String label, String value, Color color, int direction})>[
      if (moveStats != null)
        (
          label: s.move,
          value: '${moveStats.avg.round()} ${u.kcal}',
          color: IosColors.activityRed,
          direction: moveStats.direction,
        ),
      if (exStats != null)
        (
          label: s.exercise,
          value: '${exStats.avg.round()} ${u.min}',
          color: IosColors.fitnessLime,
          direction: exStats.direction,
        ),
      if (standStats != null)
        (
          label: s.stand,
          value: '${standStats.avg.round()} ${u.hr}',
          color: IosColors.activityBlue,
          direction: standStats.direction,
        ),
      if (distStats != null)
        (
          label: s.healthDistance,
          value: s.km(distStats.avg.toStringAsFixed(1)),
          color: IosColors.fitnessDistanceCyan,
          direction: distStats.direction,
        ),
      if (vitals.vo2Max != null)
        (
          label: s.healthVo2Max,
          value: '${vitals.vo2Max!.value.toStringAsFixed(1)} VO2',
          color: IosColors.systemOrange,
          direction: 0,
        ),
      if (vitals.restingHeartRateBpm != null)
        (
          label: s.healthRestingHr,
          value: '${vitals.restingHeartRateBpm!.value.round()} ${s.bpm}',
          color: IosColors.systemPink,
          direction: 0,
        ),
    ];

    if (items.isEmpty) return const SizedBox.shrink();

    return GestureDetector(
      behavior: HitTestBehavior.opaque,
      onTap: onTap ?? () => _openTrendsDetail(context, s),
      child: HealthSectionCard(
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Expanded(
                  child: Text(
                    s.trendsSection,
                    style: const TextStyle(
                      color: IosColors.label,
                      fontSize: 19,
                      fontWeight: FontWeight.w700,
                      letterSpacing: -0.4,
                    ),
                  ),
                ),
                Container(
                  width: 22,
                  height: 22,
                  decoration: const BoxDecoration(
                    color: IosColors.tertiarySystemBackground,
                    shape: BoxShape.circle,
                  ),
                  child: const Icon(
                    CupertinoIcons.chevron_forward,
                    color: IosColors.secondaryLabel,
                    size: 12,
                  ),
                ),
              ],
            ),
            const SizedBox(height: 14),
            LayoutBuilder(
              builder: (context, constraints) {
                final twoCols = constraints.maxWidth >= 280;
                if (!twoCols) {
                  return Column(
                    children: [
                      for (final item in items)
                        Padding(
                          padding: const EdgeInsets.only(bottom: 12),
                          child: _TrendEntry(item: item),
                        ),
                    ],
                  );
                }
                final rows = <Widget>[];
                for (var i = 0; i < items.length; i += 2) {
                  rows.add(
                    Padding(
                      padding: EdgeInsets.only(
                        bottom: i + 2 < items.length ? 14 : 0,
                      ),
                      child: Row(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Expanded(child: _TrendEntry(item: items[i])),
                          const SizedBox(width: 12),
                          Expanded(
                            child: i + 1 < items.length
                                ? _TrendEntry(item: items[i + 1])
                                : const SizedBox.shrink(),
                          ),
                        ],
                      ),
                    ),
                  );
                }
                return Column(children: rows);
              },
            ),
          ],
        ),
      ),
    );
  }
}

class _TrendEntry extends StatelessWidget {
  final ({String label, String value, Color color, int direction}) item;

  const _TrendEntry({required this.item});

  @override
  Widget build(BuildContext context) {
    final IconData iconData;
    final double iconSize;
    if (item.direction > 0) {
      iconData = CupertinoIcons.chevron_up;
      iconSize = 17;
    } else if (item.direction < 0) {
      iconData = CupertinoIcons.chevron_down;
      iconSize = 17;
    } else {
      iconData = CupertinoIcons.circle_fill;
      iconSize = 8;
    }
    return Row(
      children: [
        Container(
          width: 34,
          height: 34,
          decoration: const BoxDecoration(
            color: IosColors.tertiarySystemBackground,
            shape: BoxShape.circle,
          ),
          child: Icon(iconData, color: item.color, size: iconSize),
        ),
        const SizedBox(width: 10),
        Expanded(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                item.label,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: const TextStyle(
                  color: IosColors.label,
                  fontSize: 13.5,
                  fontWeight: FontWeight.w500,
                ),
              ),
              const SizedBox(height: 1),
              Text(
                item.value,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  color: item.color,
                  fontSize: 16,
                  fontWeight: FontWeight.w700,
                  fontFeatures: const [FontFeature.tabularFigures()],
                ),
              ),
            ],
          ),
        ),
      ],
    );
  }
}

/// 7-day daily history breakdown card for Step Count or Walking/Running Distance.
class DailyMetricBreakdownCard extends StatelessWidget {
  final ActivityDashboard activity;
  final Color accentColor;
  final bool isDistance;

  const DailyMetricBreakdownCard({
    super.key,
    required this.activity,
    required this.accentColor,
    required this.isDistance,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final trend = activity.sevenDayTrend;
    final todayValue = isDistance
        ? (activity.distanceWalkingRunningMeters != null
              ? s.km(
                  (activity.distanceWalkingRunningMeters! / 1000.0)
                      .toStringAsFixed(2),
                )
              : '—')
        : (activity.steps != null ? activity.steps!.round().toString() : '—');

    final bars = trend
        .map((d) => isDistance ? d.distanceMeters : d.steps)
        .toList(growable: false);

    return HealthSectionCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          HealthSectionTitle(u.sevenDayHistoryTitle),
          const SizedBox(height: 10),
          Text(
            todayValue,
            style: TextStyle(
              color: accentColor,
              fontSize: 32,
              fontWeight: FontWeight.w800,
              fontFeatures: const [FontFeature.tabularFigures()],
            ),
          ),
          if (bars.isNotEmpty) ...[
            const SizedBox(height: 14),
            SizedBox(
              height: 92,
              child: _MiniVerticalBarChart(values: bars, color: accentColor),
            ),
            const SizedBox(height: 12),
            for (var i = trend.length - 1; i >= 0; i--) ...[
              if (i < trend.length - 1)
                Container(
                  height: 0.5,
                  margin: const EdgeInsets.symmetric(vertical: 7),
                  color: IosColors.separator.withValues(alpha: 0.5),
                ),
              Row(
                mainAxisAlignment: MainAxisAlignment.spaceBetween,
                children: [
                  Text(
                    trend[i].dateIso,
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 13,
                      fontFeatures: [FontFeature.tabularFigures()],
                    ),
                  ),
                  Text(
                    isDistance
                        ? s.km(
                            (trend[i].distanceMeters / 1000.0).toStringAsFixed(
                              2,
                            ),
                          )
                        : trend[i].steps.round().toString(),
                    style: TextStyle(
                      color: i == trend.length - 1
                          ? accentColor
                          : IosColors.label,
                      fontSize: 14,
                      fontWeight: FontWeight.w700,
                      fontFeatures: const [FontFeature.tabularFigures()],
                    ),
                  ),
                ],
              ),
            ],
          ],
        ],
      ),
    );
  }
}
