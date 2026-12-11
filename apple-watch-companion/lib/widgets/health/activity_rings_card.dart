import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../models/health_dashboard.dart';
import '../../theme/health_colors.dart';
import '../../theme/ios_colors.dart';
import 'activity_rings_painter.dart';
import 'activity_trend_chart.dart';
import 'health_primitives.dart';

/// Concentric Apple-style Activity Rings card with Today metrics, 24h Stand strip,
/// and 7-day / 30-day trend toggle. Never fabricates unobserved daily goals.
class ActivityRingsCard extends StatefulWidget {
  final ActivityDashboard activity;

  const ActivityRingsCard({super.key, required this.activity});

  @override
  State<ActivityRingsCard> createState() => _ActivityRingsCardState();
}

class _ActivityRingsCardState extends State<ActivityRingsCard> {
  int _selectedView = 0; // 0 = Today, 1 = 7 Days, 2 = 30 Days

  static double? _ratio(num? value, num? goal) {
    if (value == null || goal == null || goal <= 0) return null;
    final r = value / goal;
    if (!r.isFinite) return null;
    return r.clamp(0.0, 1.5).toDouble();
  }

  static String _intFmt(double value) => value.round().toString();

  static Widget _segmentLabel(String text) => Padding(
    padding: const EdgeInsets.symmetric(horizontal: 6),
    child: Text(
      text,
      style: const TextStyle(
        color: IosColors.label,
        fontSize: 12,
        fontWeight: FontWeight.w600,
      ),
    ),
  );

  @override
  Widget build(BuildContext context) {
    final a = widget.activity;
    final s = Strings.of(context);
    final has7d = a.sevenDayTrend.isNotEmpty;
    final has30d = a.thirtyDayTrend.length > 7;
    final activeView = switch (_selectedView) {
      2 when has30d => 2,
      1 when has7d => 1,
      _ => 0,
    };

    return HealthSectionCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          SizedBox(
            width: double.infinity,
            child: Wrap(
              alignment: WrapAlignment.spaceBetween,
              crossAxisAlignment: WrapCrossAlignment.center,
              spacing: 8,
              runSpacing: 8,
              children: [
                Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    HealthSectionTitle(s.healthActivitySection),
                    if (a.ringsPaused) ...[
                      const SizedBox(width: 8),
                      Container(
                        padding: const EdgeInsets.symmetric(
                          horizontal: 7,
                          vertical: 2,
                        ),
                        decoration: BoxDecoration(
                          color: IosColors.systemOrange.withValues(alpha: 0.18),
                          borderRadius: BorderRadius.circular(999),
                        ),
                        child: Text(
                          s.healthRingsPaused,
                          style: const TextStyle(
                            color: IosColors.systemOrange,
                            fontSize: 10,
                            fontWeight: FontWeight.w700,
                          ),
                        ),
                      ),
                    ],
                  ],
                ),
                if (has7d)
                  CupertinoSlidingSegmentedControl<int>(
                    groupValue: activeView,
                    backgroundColor: HealthColors.segmentedBackground,
                    thumbColor: HealthColors.segmentedThumb,
                    children: {
                      0: _segmentLabel(s.healthToday),
                      1: _segmentLabel(s.healthSevenDays),
                      if (has30d) 2: _segmentLabel(s.healthThirtyDays),
                    },
                    onValueChanged: (v) {
                      if (v != null) setState(() => _selectedView = v);
                    },
                  ),
              ],
            ),
          ),
          const SizedBox(height: 16),
          if (activeView == 0)
            _buildTodayContent(a, s)
          else if (activeView == 2)
            ActivityTrendChart(trend: a.thirtyDayTrend, dense: true)
          else
            ActivityTrendChart(trend: a.sevenDayTrend, dense: false),
        ],
      ),
    );
  }

  Widget _buildTodayContent(ActivityDashboard a, AppLocalizations s) {
    final moveProgress = _ratio(a.activeEnergyKcal, a.activeEnergyGoalKcal);
    final exerciseProgress = _ratio(a.exerciseMinutes, a.exerciseGoalMinutes);
    final standProgress = _ratio(a.standHours, a.standHourGoal);

    final secondaryPills = <Widget>[
      if (a.steps != null)
        _MetricPill(
          icon: CupertinoIcons.flame_fill,
          color: IosColors.systemOrange,
          label: s.steps,
          value: _intFmt(a.steps!),
        ),
      if (a.distanceWalkingRunningMeters != null)
        _MetricPill(
          icon: CupertinoIcons.location_fill,
          color: IosColors.systemBlue,
          label: s.healthDistance,
          value: s.km(
            (a.distanceWalkingRunningMeters! / 1000.0).toStringAsFixed(2),
          ),
        ),
      if (a.moveTimeMinutes != null)
        _MetricPill(
          icon: CupertinoIcons.timer,
          color: IosColors.activityRed,
          label: s.healthMoveTime,
          value: '${_intFmt(a.moveTimeMinutes!)} ${HealthUnits.of(s.localeName).min}',
        ),
      if (a.distanceCyclingMeters != null)
        _MetricPill(
          icon: CupertinoIcons.sportscourt_fill,
          color: IosColors.activityGreen,
          label: s.healthCyclingDistance,
          value: s.km((a.distanceCyclingMeters! / 1000.0).toStringAsFixed(2)),
        ),
      if (a.distanceSwimmingMeters != null)
        _MetricPill(
          icon: CupertinoIcons.drop_fill,
          color: IosColors.systemTeal,
          label: s.healthSwimmingDistance,
          value:
              '${_intFmt(a.distanceSwimmingMeters!)} ${HealthUnits.of(s.localeName).meter}',
        ),
      if (a.swimmingStrokeCount != null)
        _MetricPill(
          icon: CupertinoIcons.drop_fill,
          color: IosColors.systemBlue,
          label: s.healthSwimStrokes,
          value: _intFmt(a.swimmingStrokeCount!),
        ),
      if (a.pushCount != null)
        _MetricPill(
          icon: CupertinoIcons.arrow_right_circle_fill,
          color: IosColors.systemTeal,
          label: s.healthPushCount,
          value: _intFmt(a.pushCount!),
        ),
      if (a.distanceWheelchairMeters != null)
        _MetricPill(
          icon: CupertinoIcons.location_fill,
          color: IosColors.systemBlue,
          label: s.healthWheelchairDistance,
          value: s.km(
            (a.distanceWheelchairMeters! / 1000.0).toStringAsFixed(2),
          ),
        ),
      if (a.distanceSnowSportsMeters != null)
        _MetricPill(
          icon: CupertinoIcons.snow,
          color: IosColors.systemTeal,
          label: s.healthSnowSportsDistance,
          value: s.km(
            (a.distanceSnowSportsMeters! / 1000.0).toStringAsFixed(2),
          ),
        ),
      if (a.distancePaddleMeters != null)
        _MetricPill(
          icon: CupertinoIcons.compass_fill,
          color: IosColors.systemBlue,
          label: s.healthPaddleDistance,
          value: s.km((a.distancePaddleMeters! / 1000.0).toStringAsFixed(2)),
        ),
      if (a.distanceRowingMeters != null)
        _MetricPill(
          icon: CupertinoIcons.compass_fill,
          color: IosColors.systemIndigo,
          label: s.healthRowingDistance,
          value: s.km((a.distanceRowingMeters! / 1000.0).toStringAsFixed(2)),
        ),
      if (a.distanceCrossCountrySkiingMeters != null)
        _MetricPill(
          icon: CupertinoIcons.snow,
          color: IosColors.activityBlue,
          label: s.healthXcSkiingDistance,
          value: s.km(
            (a.distanceCrossCountrySkiingMeters! / 1000.0).toStringAsFixed(2),
          ),
        ),
      if (a.distanceSkatingMeters != null)
        _MetricPill(
          icon: CupertinoIcons.wind,
          color: IosColors.systemTeal,
          label: s.healthSkatingDistance,
          value: s.km((a.distanceSkatingMeters! / 1000.0).toStringAsFixed(2)),
        ),
      if (a.flightsClimbed != null)
        _MetricPill(
          icon: CupertinoIcons.arrow_up_right,
          color: IosColors.systemPurple,
          label: s.healthFlights,
          value: _intFmt(a.flightsClimbed!),
        ),
      if (a.basalEnergyKcal != null)
        _MetricPill(
          icon: CupertinoIcons.bolt_fill,
          color: IosColors.systemYellow,
          label: s.healthBasalEnergy,
          value:
              '${_intFmt(a.basalEnergyKcal!)} ${HealthUnits.of(s.localeName).kcal}',
        ),
      if (a.timeInDaylightMinutes != null)
        _MetricPill(
          icon: CupertinoIcons.sun_max_fill,
          color: IosColors.systemOrange,
          label: s.healthDaylight,
          value:
              '${_intFmt(a.timeInDaylightMinutes!)} ${HealthUnits.of(s.localeName).min}',
        ),
      if (a.mindfulMinutes != null)
        _MetricPill(
          icon: CupertinoIcons.sparkles,
          color: IosColors.systemTeal,
          label: s.healthMindful,
          value:
              '${_intFmt(a.mindfulMinutes!)} ${HealthUnits.of(s.localeName).min}',
        ),
      if (a.dietaryWaterMl != null)
        _MetricPill(
          icon: CupertinoIcons.drop_fill,
          color: IosColors.activityBlue,
          label: s.healthWater,
          value:
              '${_intFmt(a.dietaryWaterMl!)} ${HealthUnits.of(s.localeName).ml}',
        ),
      if (a.dietaryEnergyKcal != null)
        _MetricPill(
          icon: CupertinoIcons.flame,
          color: IosColors.systemOrange,
          label: s.healthDietaryEnergy,
          value:
              '${_intFmt(a.dietaryEnergyKcal!)} ${HealthUnits.of(s.localeName).kcal}',
        ),
      if (a.dietaryCaffeineMg != null)
        _MetricPill(
          icon: CupertinoIcons.bolt_circle_fill,
          color: IosColors.systemYellow,
          label: s.healthDietaryCaffeine,
          value:
              '${_intFmt(a.dietaryCaffeineMg!)} ${HealthUnits.of(s.localeName).mg}',
        ),
    ];

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Row(
          crossAxisAlignment: CrossAxisAlignment.center,
          children: [
            SizedBox(
              width: 118,
              height: 118,
              child: CustomPaint(
                painter: ActivityDashboardRingsPainter(
                  moveProgress:
                      moveProgress ??
                      (a.activeEnergyKcal != null && a.activeEnergyKcal! > 0
                          ? 0.08
                          : 0.0),
                  exerciseProgress:
                      exerciseProgress ??
                      (a.exerciseMinutes != null && a.exerciseMinutes! > 0
                          ? 0.08
                          : 0.0),
                  standProgress:
                      standProgress ??
                      (a.standHours != null && a.standHours! > 0 ? 0.08 : 0.0),
                ),
              ),
            ),
            const SizedBox(width: 18),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  ActivityRingStatRow(
                    title: s.move,
                    color: IosColors.activityRed,
                    valueText: a.activeEnergyKcal == null
                        ? '—'
                        : a.activeEnergyGoalKcal != null
                        ? s.kcal(
                            _intFmt(a.activeEnergyKcal!),
                            _intFmt(a.activeEnergyGoalKcal!),
                          )
                        : '${_intFmt(a.activeEnergyKcal!)} ${HealthUnits.of(s.localeName).kcal}',
                    goalUnobserved:
                        a.activeEnergyKcal != null &&
                        a.activeEnergyGoalKcal == null,
                    goalHint: s.healthGoalUnobserved,
                  ),
                  const SizedBox(height: 10),
                  ActivityRingStatRow(
                    title: s.exercise,
                    color: IosColors.activityGreen,
                    valueText: a.exerciseMinutes == null
                        ? '—'
                        : a.exerciseGoalMinutes != null
                        ? s.min(
                            _intFmt(a.exerciseMinutes!),
                            _intFmt(a.exerciseGoalMinutes!),
                          )
                        : '${_intFmt(a.exerciseMinutes!)} ${HealthUnits.of(s.localeName).min}',
                    goalUnobserved:
                        a.exerciseMinutes != null &&
                        a.exerciseGoalMinutes == null,
                    goalHint: s.healthGoalUnobserved,
                  ),
                  const SizedBox(height: 10),
                  ActivityRingStatRow(
                    title: s.stand,
                    color: IosColors.activityBlue,
                    valueText: a.standHours == null
                        ? '—'
                        : a.standHourGoal != null
                        ? s.hr('${a.standHours}', '${a.standHourGoal}')
                        : '${a.standHours} ${HealthUnits.of(s.localeName).hr}',
                    goalUnobserved:
                        a.standHours != null && a.standHourGoal == null,
                    goalHint: s.healthGoalUnobserved,
                  ),
                ],
              ),
            ),
          ],
        ),
        if (secondaryPills.isNotEmpty) ...[
          const SizedBox(height: 16),
          Wrap(spacing: 8, runSpacing: 8, children: secondaryPills),
        ],
        if (a.standHours != null) ...[
          const SizedBox(height: 16),
          Text(
            s.healthStandHoursStrip,
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 11,
              fontWeight: FontWeight.w600,
            ),
          ),
          const SizedBox(height: 8),
          StandHoursStrip(stoodHours: a.stoodHourIndices),
        ],
      ],
    );
  }
}

class _MetricPill extends StatelessWidget {
  final IconData icon;
  final Color color;
  final String label;
  final String value;

  const _MetricPill({
    required this.icon,
    required this.color,
    required this.label,
    required this.value,
  });

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
      decoration: BoxDecoration(
        color: HealthColors.metricTileBackground,
        borderRadius: BorderRadius.circular(10),
        border: Border.all(color: IosColors.separator.withValues(alpha: 0.35)),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          Icon(icon, color: color, size: 14),
          const SizedBox(width: 6),
          Flexible(
            child: Text.rich(
              TextSpan(
                children: [
                  TextSpan(
                    text: '$label: ',
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 12,
                    ),
                  ),
                  TextSpan(
                    text: value,
                    style: const TextStyle(
                      color: IosColors.label,
                      fontSize: 12,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                ],
              ),
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
            ),
          ),
        ],
      ),
    );
  }
}
