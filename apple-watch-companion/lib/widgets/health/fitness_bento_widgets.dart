import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/health_dashboard.dart';
import '../../models/sleep_summary.dart';
import '../../providers/watch_provider.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../ios_list_section.dart';
import '../ios_list_tile.dart';
import '../ios_nav_bar.dart';
import '../liquid_glass/ios26_controls.dart';
import '../liquid_glass/liquid_glass_tab_bar.dart';
import 'activity_rings_card.dart';
import 'ecg_section_card.dart';
import 'health_primitives.dart';
import 'heart_rate_detail_screen.dart';
import 'sleep_hypnogram_card.dart';
import 'ultra_performance_card.dart';
import 'vitals_section_card.dart';
import 'workouts_section_card.dart';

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
              _DailyMetricBreakdownCard(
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
                _DailyMetricBreakdownCard(
                  activity: d.activity,
                  accentColor: IosColors.fitnessStepsPurple,
                  isDistance: false,
                ),
                const SizedBox(height: 14),
                _DailyMetricBreakdownCard(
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

class _DailyMetricBreakdownCard extends StatelessWidget {
  final ActivityDashboard activity;
  final Color accentColor;
  final bool isDistance;

  const _DailyMetricBreakdownCard({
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

/// iOS 26.2 Health.app Summary & Categories view (`health/01_summary_top.png` &
/// `health/04_browse_top.png`) with pinned metric cards and Ambient Top-Glow
/// category drill-downs (`Heart`, `Sleep`, `Vitals`, `Activity`, `Workouts`, `Ultra`).
class HealthCategoryBrowseView extends StatelessWidget {
  final HealthDashboard? dashboard;
  final LiveHeartRateState? liveHeartRate;
  final bool connected;
  final SleepSummary? sleep;
  final List<SleepTimelineSegment> sleepSegments;
  final Future<void> Function(WorkoutItem)? onExportGpx;

  const HealthCategoryBrowseView({
    super.key,
    required this.dashboard,
    this.liveHeartRate,
    this.connected = false,
    required this.sleep,
    required this.sleepSegments,
    this.onExportGpx,
  });

  int? _sleepScore(SleepSummary? s) {
    if (s == null || s.asleepMinutes <= 0) return null;
    // Honest derived score (0..100) from observed duration vs 8h (480m) & awake ratio.
    final durationRatio = (s.asleepMinutes / 480.0).clamp(0.0, 1.0);
    final total = s.asleepMinutes + s.awakeMinutes;
    final efficiency = total > 0 ? s.asleepMinutes / total : 1.0;
    final score = (durationRatio * 70 + efficiency * 30).round().clamp(1, 100);
    return score;
  }

  double? _effectiveHeartRateBpm(VitalsDashboard? vitals) {
    final hist = vitals?.heartRate;
    final live = liveHeartRate;
    if (live != null &&
        live.hasReading &&
        live.sampleTimestampMs != null &&
        (hist == null || live.sampleTimestampMs! >= hist.timestampMs)) {
      return live.bpm;
    }
    return hist?.value;
  }

  void _openHeartRateMonitor(
    BuildContext context, {
    bool autoStartLive = false,
  }) {
    Navigator.of(context).push(
      CupertinoPageRoute(
        builder: (_) => HeartRateDetailScreen(autoStartLive: autoStartLive),
      ),
    );
  }

  void _openReactiveCategory(
    BuildContext context, {
    required String title,
    required Color glowColor,
    required Color tintColor,
    required List<Widget> Function(
      BuildContext ctx,
      HealthDashboard? liveDash,
      LiveHeartRateState liveHr,
      SleepSummary? liveSleep,
      bool isConnected,
    )
    builder,
  }) {
    Navigator.of(context).push(
      CupertinoPageRoute(
        builder: (_) => HealthCategoryDetailScreen.reactive(
          title: title,
          glowColor: glowColor,
          tintColor: tintColor,
          builder: builder,
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final act = dashboard?.activity;
    final vitals = dashboard?.vitals;
    final sleepScore = _sleepScore(sleep);
    final hrBpm = _effectiveHeartRateBpm(vitals);
    final hrLiveActive = connected && (liveHeartRate?.monitorActive ?? false);

    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(
            CompanionSpacing.pageInset + 4,
            4,
            CompanionSpacing.pageInset + 4,
            10,
          ),
          child: Text(
            s.pinnedSection,
            style: const TextStyle(
              color: IosColors.label,
              fontSize: 22,
              fontWeight: FontWeight.w700,
              letterSpacing: -0.45,
            ),
          ),
        ),
        if (hrBpm != null || connected)
          _HealthPinnedCard(
            icon: CupertinoIcons.heart_fill,
            accentColor: IosColors.systemPink,
            title: s.heartRate,
            value: hrBpm != null ? '${hrBpm.round()} ${s.bpm}' : u.measureShort,
            liveBadge: hrLiveActive ? s.live : null,
            onTap: () => _openHeartRateMonitor(context),
          ),
        if (act != null && act.hasAnyData)
          _HealthPinnedCard(
            icon: CupertinoIcons.flame_fill,
            accentColor: IosColors.healthActivityAccent,
            title: s.activity,
            value: act.activeEnergyKcal != null
                ? '${act.activeEnergyKcal!.round()} ${u.kcal}'
                : (act.steps != null ? '${act.steps!.round()}' : '—'),
            onTap: () => _openReactiveCategory(
              context,
              title: s.activity,
              glowColor: IosColors.healthActivityGlow,
              tintColor: IosColors.healthActivityAccent,
              builder: (_, liveDash, _, _, _) {
                final cur = liveDash?.activity ?? act;
                return [
                  ActivityRingsCard(activity: cur),
                  const SizedBox(height: 14),
                  FitnessBentoMetricRow(activity: cur),
                ];
              },
            ),
          ),
        if (sleep != null)
          _HealthPinnedCard(
            icon: CupertinoIcons.bed_double_fill,
            accentColor: IosColors.systemIndigo,
            title: sleepScore != null ? s.sleepScoreLabel : s.sleepCategory,
            value: sleepScore != null
                ? '$sleepScore / 100'
                : u.formatDurationSeconds(sleep!.asleepMinutes * 60.0),
            onTap: () => _openReactiveCategory(
              context,
              title: s.sleepCategory,
              glowColor: IosColors.healthSleepGlow,
              tintColor: IosColors.systemIndigo,
              builder: (_, liveDash, _, liveSleep, _) {
                final curSleep = liveSleep ?? liveDash?.sleep ?? sleep!;
                final curSegs = liveDash?.sleepSegments ?? sleepSegments;
                return [
                  SleepHypnogramCard(sleep: curSleep, segments: curSegs),
                ];
              },
            ),
          ),
        const SizedBox(height: 8),
        Padding(
          padding: const EdgeInsets.fromLTRB(
            CompanionSpacing.pageInset + 4,
            8,
            CompanionSpacing.pageInset + 4,
            6,
          ),
          child: Text(
            s.healthCategories,
            style: const TextStyle(
              color: IosColors.label,
              fontSize: 22,
              fontWeight: FontWeight.w700,
              letterSpacing: -0.45,
            ),
          ),
        ),
        IosListSection(
          children: [
            if (act != null && act.hasAnyData)
              IosListTile(
                leading: const Icon(
                  CupertinoIcons.flame_fill,
                  color: IosColors.healthActivityAccent,
                  size: 24,
                ),
                title: s.activity,
                onTap: () => _openReactiveCategory(
                  context,
                  title: s.activity,
                  glowColor: IosColors.healthActivityGlow,
                  tintColor: IosColors.healthActivityAccent,
                  builder: (_, liveDash, _, _, _) {
                    final cur = liveDash?.activity ?? act;
                    return [
                      ActivityRingsCard(activity: cur),
                      const SizedBox(height: 14),
                      FitnessBentoMetricRow(activity: cur),
                    ];
                  },
                ),
              ),
            if ((vitals != null && vitals.hasAnyData) || connected)
              IosListTile(
                leading: const Icon(
                  CupertinoIcons.heart_fill,
                  color: IosColors.systemPink,
                  size: 24,
                ),
                title: s.heartCategory,
                onTap: () => _openReactiveCategory(
                  context,
                  title: s.heartCategory,
                  glowColor: IosColors.healthHeartGlow,
                  tintColor: IosColors.systemPink,
                  builder: (ctx, liveDash, liveHr, _, isConn) {
                    final curVitals = liveDash?.vitals ?? vitals ?? const VitalsDashboard();
                    final curEcg = liveDash?.ecgRecords ?? dashboard?.ecgRecords ?? const [];
                    return [
                      VitalsSectionCard(
                        vitals: curVitals,
                        liveHeartRate: liveHr,
                        connected: isConn,
                        onOpenHeartRate: () => _openHeartRateMonitor(ctx),
                        onMeasureHeartRate: () =>
                            _openHeartRateMonitor(ctx, autoStartLive: true),
                      ),
                      if (curEcg.isNotEmpty) ...[
                        const SizedBox(height: 14),
                        EcgSectionCard(recordings: curEcg),
                      ],
                    ];
                  },
                ),
              ),
            if (sleep != null)
              IosListTile(
                leading: const Icon(
                  CupertinoIcons.bed_double_fill,
                  color: IosColors.systemIndigo,
                  size: 24,
                ),
                title: s.sleepCategory,
                onTap: () => _openReactiveCategory(
                  context,
                  title: s.sleepCategory,
                  glowColor: IosColors.healthSleepGlow,
                  tintColor: IosColors.systemIndigo,
                  builder: (_, liveDash, _, liveSleep, _) {
                    final curSleep = liveSleep ?? liveDash?.sleep ?? sleep!;
                    final curSegs = liveDash?.sleepSegments ?? sleepSegments;
                    return [
                      SleepHypnogramCard(sleep: curSleep, segments: curSegs),
                    ];
                  },
                ),
              ),
            if (vitals != null && vitals.hasAnyData)
              IosListTile(
                leading: const Icon(
                  CupertinoIcons.waveform_path_ecg,
                  color: IosColors.systemRed,
                  size: 24,
                ),
                title: s.vitalsCategory,
                onTap: () => _openReactiveCategory(
                  context,
                  title: s.vitalsCategory,
                  glowColor: IosColors.healthVitalsGlow,
                  tintColor: IosColors.systemRed,
                  builder: (ctx, liveDash, liveHr, _, isConn) => [
                    VitalsSectionCard(
                      vitals: liveDash?.vitals ?? vitals,
                      liveHeartRate: liveHr,
                      connected: isConn,
                      onOpenHeartRate: () => _openHeartRateMonitor(ctx),
                      onMeasureHeartRate: () =>
                          _openHeartRateMonitor(ctx, autoStartLive: true),
                    ),
                  ],
                ),
              ),
            if (dashboard != null && dashboard!.workouts.isNotEmpty)
              IosListTile(
                leading: const Icon(
                  CupertinoIcons.sportscourt_fill,
                  color: IosColors.fitnessLime,
                  size: 24,
                ),
                title: s.workoutsCategory,
                onTap: () => _openReactiveCategory(
                  context,
                  title: s.workoutsCategory,
                  glowColor: IosColors.healthWorkoutsGlow,
                  tintColor: IosColors.fitnessLime,
                  builder: (_, liveDash, _, _, _) => [
                    WorkoutsSectionCard(
                      workouts: liveDash?.workouts ?? dashboard!.workouts,
                      onExportGpx: onExportGpx,
                    ),
                  ],
                ),
              ),
            if (dashboard != null && dashboard!.performance.hasAnyData)
              IosListTile(
                leading: const Icon(
                  CupertinoIcons.speedometer,
                  color: IosColors.systemOrange,
                  size: 24,
                ),
                title: s.ultraCategory,
                onTap: () => _openReactiveCategory(
                  context,
                  title: s.ultraCategory,
                  glowColor: IosColors.healthActivityGlow,
                  tintColor: IosColors.systemOrange,
                  builder: (_, liveDash, _, _, _) => [
                    UltraPerformanceCard(
                      performance:
                          liveDash?.performance ?? dashboard!.performance,
                    ),
                  ],
                ),
              ),
          ],
        ),
      ],
    );
  }
}

class _HealthPinnedCard extends StatelessWidget {
  final IconData icon;
  final Color accentColor;
  final String title;
  final String value;
  final String? liveBadge;
  final VoidCallback onTap;

  const _HealthPinnedCard({
    required this.icon,
    required this.accentColor,
    required this.title,
    required this.value,
    this.liveBadge,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.fromLTRB(
        CompanionSpacing.pageInset,
        0,
        CompanionSpacing.pageInset,
        12,
      ),
      child: GestureDetector(
        onTap: onTap,
        child: Container(
          constraints: const BoxConstraints(minHeight: 118),
          padding: const EdgeInsets.all(16),
          decoration: BoxDecoration(
            color: IosColors.secondaryGroupedBackground,
            borderRadius: BorderRadius.circular(CompanionSpacing.cardRadius),
            border: Border.all(
              color: liveBadge != null
                  ? accentColor.withValues(alpha: 0.4)
                  : IosColors.cardSpecularBorder,
              width: liveBadge != null ? 0.8 : 0.5,
            ),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              Row(
                children: [
                  Icon(icon, color: accentColor, size: 17),
                  const SizedBox(width: 6),
                  Expanded(
                    child: Text(
                      title,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        color: accentColor,
                        fontSize: 15,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                  ),
                  if (liveBadge != null) ...[
                    Container(
                      padding: const EdgeInsets.symmetric(
                        horizontal: 8,
                        vertical: 2,
                      ),
                      decoration: BoxDecoration(
                        color: IosColors.systemGreen.withValues(alpha: 0.18),
                        borderRadius: BorderRadius.circular(999),
                      ),
                      child: Text(
                        liveBadge!,
                        style: const TextStyle(
                          color: IosColors.systemGreen,
                          fontSize: 10.5,
                          fontWeight: FontWeight.w800,
                        ),
                      ),
                    ),
                    const SizedBox(width: 6),
                  ],
                  const Icon(
                    CupertinoIcons.chevron_forward,
                    color: IosColors.systemGray2,
                    size: 14,
                  ),
                ],
              ),
              const SizedBox(height: 24),
              Text(
                value,
                style: const TextStyle(
                  color: IosColors.label,
                  fontSize: 28,
                  fontWeight: FontWeight.w700,
                  letterSpacing: -0.5,
                  fontFeatures: [FontFeature.tabularFigures()],
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

typedef HealthCategoryReactiveBuilder =
    List<Widget> Function(
      BuildContext context,
      HealthDashboard? dashboard,
      LiveHeartRateState liveHeartRate,
      SleepSummary? sleep,
      bool connected,
    );

typedef _CategoryDetailSlice = ({
  bool connected,
  HealthDashboard? dashboard,
  LiveHeartRateState liveHeartRate,
  SleepSummary? sleep,
});

/// iOS 26.2 Health.app category detail screen with Ambient Top-Glow gradient
/// (`health/08_cat_heart.png`, `09_cat_sleep.png`, `10_cat_vitals.png`).
/// Supports both static `children` and live reactive `WatchProvider` updates.
class HealthCategoryDetailScreen extends StatelessWidget {
  final String title;
  final Color glowColor;
  final Color tintColor;
  final List<Widget>? children;
  final HealthCategoryReactiveBuilder? reactiveBuilder;

  const HealthCategoryDetailScreen({
    super.key,
    required this.title,
    required this.glowColor,
    required this.tintColor,
    required List<Widget> this.children,
  }) : reactiveBuilder = null;

  const HealthCategoryDetailScreen.reactive({
    super.key,
    required this.title,
    required this.glowColor,
    required this.tintColor,
    required HealthCategoryReactiveBuilder builder,
  }) : reactiveBuilder = builder,
       children = null;

  @override
  Widget build(BuildContext context) {
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);
    final List<Widget> bodyWidgets;
    bool allowPullToRefresh = false;

    if (reactiveBuilder != null) {
      final slice = context.select<WatchProvider, _CategoryDetailSlice>(
        (p) => (
          connected: p.device.isConnected,
          dashboard: p.healthDashboard,
          liveHeartRate: p.liveHeartRate,
          sleep: p.sleep,
        ),
      );
      allowPullToRefresh = slice.connected;
      bodyWidgets = reactiveBuilder!(
        context,
        slice.dashboard,
        slice.liveHeartRate,
        slice.sleep,
        slice.connected,
      );
    } else {
      bodyWidgets = children ?? const <Widget>[];
    }

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: title,
        backTintBorderColor: tintColor.withValues(alpha: 0.55),
      ),
      child: AmbientTopGlow(
        glowColor: glowColor,
        child: CustomScrollView(
          physics: const BouncingScrollPhysics(
            parent: AlwaysScrollableScrollPhysics(),
          ),
          slivers: [
            SliverToBoxAdapter(
              child: SizedBox(
                height: MediaQuery.paddingOf(context).top + 56,
              ),
            ),
            if (allowPullToRefresh)
              CupertinoSliverRefreshControl(
                onRefresh: () async {
                  await context.read<WatchProvider>().pullHealth();
                },
              ),
            SliverList(
              delegate: SliverChildListDelegate([
                Padding(
                  padding: const EdgeInsets.fromLTRB(
                    CompanionSpacing.pageInset + 2,
                    10,
                    CompanionSpacing.pageInset + 2,
                    16,
                  ),
                  child: Text(
                    title,
                    style: const TextStyle(
                      color: IosColors.label,
                      fontSize: 32,
                      fontWeight: FontWeight.w700,
                      letterSpacing: 0.2,
                    ),
                  ),
                ),
                ...bodyWidgets,
                SizedBox(height: bottomClearance),
              ]),
            ),
          ],
        ),
      ),
    );
  }
}
