import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../models/health_dashboard.dart';
import '../../theme/health_colors.dart';
import '../../theme/ios_colors.dart';
import 'health_primitives.dart';
import 'workout_route_painter.dart';

/// Card listing decoded HealthKit workouts (`HKWorkout`) with sport icon,
/// duration, distance, active kcal, correlated Watch heart rate, GPS route
/// mini-map, and GPX export trigger.
class WorkoutsSectionCard extends StatefulWidget {
  final List<WorkoutItem> workouts;
  final ValueChanged<WorkoutItem>? onExportGpx;

  const WorkoutsSectionCard({
    super.key,
    required this.workouts,
    this.onExportGpx,
  });

  @override
  State<WorkoutsSectionCard> createState() => _WorkoutsSectionCardState();
}

class _WorkoutsSectionCardState extends State<WorkoutsSectionCard> {
  bool _expanded = false;

  static ({IconData icon, Color color}) _styleFor(WorkoutItem w) {
    final label = w.activityLabel.toLowerCase();
    if (w.activityType == 37 || label.contains('run')) {
      return (icon: CupertinoIcons.flame_fill, color: IosColors.activityGreen);
    }
    if (w.activityType == 52 || label.contains('walk')) {
      return (icon: CupertinoIcons.person_fill, color: IosColors.systemTeal);
    }
    if (w.activityType == 13 || label.contains('cycl')) {
      return (icon: CupertinoIcons.speedometer, color: IosColors.systemOrange);
    }
    if (w.activityType == 46 ||
        label.contains('swim') ||
        label.contains('water')) {
      return (icon: CupertinoIcons.drop_fill, color: IosColors.systemBlue);
    }
    if (w.activityType == 24 || label.contains('hik')) {
      return (icon: CupertinoIcons.compass_fill, color: IosColors.systemGreen);
    }
    if (w.activityType == 57 ||
        label.contains('yoga') ||
        label.contains('mind')) {
      return (icon: CupertinoIcons.sparkles, color: IosColors.systemPurple);
    }
    if (w.activityType == 50 ||
        w.activityType == 20 ||
        w.activityType == 63 ||
        label.contains('strength') ||
        label.contains('hiit')) {
      return (icon: CupertinoIcons.bolt_fill, color: IosColors.activityRed);
    }
    return (
      icon: CupertinoIcons.sportscourt_fill,
      color: IosColors.ultraOrange,
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final visible = _expanded
        ? widget.workouts
        : widget.workouts.take(5).toList(growable: false);

    return HealthSectionCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              Expanded(
                child: HealthSectionTitle(s.healthWorkoutsSection, maxLines: 1),
              ),
              const SizedBox(width: 8),
              Text(
                '${widget.workouts.length}',
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 12,
                  fontWeight: FontWeight.w700,
                ),
              ),
            ],
          ),
          const SizedBox(height: 12),
          for (var i = 0; i < visible.length; i++) ...[
            if (i > 0) const SizedBox(height: 10),
            _buildWorkoutRow(visible[i], s),
          ],
          if (widget.workouts.length > 5) ...[
            const SizedBox(height: 10),
            Center(
              child: CupertinoButton(
                padding: const EdgeInsets.symmetric(
                  horizontal: 16,
                  vertical: 8,
                ),
                minimumSize: const Size(44, 40),
                onPressed: () => setState(() => _expanded = !_expanded),
                child: Text(
                  _expanded
                      ? HealthUnits.of(s.localeName).showLess
                      : HealthUnits.of(
                          s.localeName,
                        ).showMore(widget.workouts.length - 5),
                  style: const TextStyle(
                    color: IosColors.systemOrange,
                    fontSize: 14,
                    fontWeight: FontWeight.w600,
                  ),
                ),
              ),
            ),
          ],
        ],
      ),
    );
  }

  Widget _buildWorkoutRow(WorkoutItem w, AppLocalizations s) {
    final style = _styleFor(w);
    final route = w.route;
    return Container(
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: HealthColors.metricTileBackground,
        borderRadius: BorderRadius.circular(12),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Container(
                width: 38,
                height: 38,
                decoration: BoxDecoration(
                  color: style.color.withValues(alpha: 0.18),
                  borderRadius: BorderRadius.circular(10),
                ),
                child: Icon(style.icon, color: style.color, size: 20),
              ),
              const SizedBox(width: 12),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        Expanded(
                          child: Text(
                            HealthUnits.of(s.localeName).localizeWorkoutTitle(
                              w.activityType ?? 0,
                              w.activityLabel,
                            ),
                            style: const TextStyle(
                              color: IosColors.label,
                              fontSize: 15,
                              fontWeight: FontWeight.w700,
                            ),
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                          ),
                        ),
                        const SizedBox(width: 8),
                        Text(
                          HealthFormat.dateTime(w.startMs),
                          style: const TextStyle(
                            color: IosColors.secondaryLabel,
                            fontSize: 11,
                          ),
                        ),
                      ],
                    ),
                    const SizedBox(height: 6),
                    Wrap(
                      spacing: 10,
                      runSpacing: 4,
                      children: [
                        Text(
                          HealthUnits.of(
                            s.localeName,
                          ).formatDurationSeconds(w.durationSeconds),
                          style: TextStyle(
                            color: style.color,
                            fontSize: 13,
                            fontWeight: FontWeight.w700,
                          ),
                        ),
                        if (w.totalEnergyBurnedKcal != null)
                          Text(
                            '${w.totalEnergyBurnedKcal!.round()} ${HealthUnits.of(s.localeName).kcal}',
                            style: const TextStyle(
                              color: IosColors.activityRed,
                              fontSize: 13,
                              fontWeight: FontWeight.w600,
                            ),
                          ),
                        if (w.totalDistanceMeters != null &&
                            w.totalDistanceMeters! > 0)
                          Text(
                            s.km(
                              (w.totalDistanceMeters! / 1000.0)
                                  .toStringAsFixed(2),
                            ),
                            style: const TextStyle(
                              color: IosColors.systemBlue,
                              fontSize: 13,
                              fontWeight: FontWeight.w600,
                            ),
                          ),
                        if (w.totalSwimmingStrokeCount != null &&
                            w.totalSwimmingStrokeCount! > 0)
                          Text(
                            s.healthWorkoutStrokes(
                              w.totalSwimmingStrokeCount!.round(),
                            ),
                            style: const TextStyle(
                              color: IosColors.systemTeal,
                              fontSize: 12,
                              fontWeight: FontWeight.w600,
                            ),
                          ),
                        if (w.totalFlightsClimbed != null &&
                            w.totalFlightsClimbed! > 0)
                          Text(
                            s.healthWorkoutFlights(
                              w.totalFlightsClimbed!.round(),
                            ),
                            style: const TextStyle(
                              color: IosColors.systemPurple,
                              fontSize: 12,
                              fontWeight: FontWeight.w600,
                            ),
                          ),
                        if (w.avgHeartRateBpm != null &&
                            w.maxHeartRateBpm != null)
                          Text(
                            s.healthAvgMaxHr(
                              w.avgHeartRateBpm!.round().toString(),
                              w.maxHeartRateBpm!.round().toString(),
                            ),
                            style: const TextStyle(
                              color: IosColors.systemPink,
                              fontSize: 12,
                              fontWeight: FontWeight.w600,
                            ),
                          ),
                      ],
                    ),
                  ],
                ),
              ),
            ],
          ),
          if (route != null && route.points.length >= 2) ...[
            const SizedBox(height: 10),
            _buildRoutePreview(w, route, s),
          ],
        ],
      ),
    );
  }

  Widget _buildRoutePreview(
    WorkoutItem workout,
    WorkoutRoute route,
    AppLocalizations s,
  ) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        ClipRRect(
          borderRadius: BorderRadius.circular(10),
          child: Container(
            height: 92,
            width: double.infinity,
            decoration: BoxDecoration(
              color: HealthColors.routeMapBackground,
              borderRadius: BorderRadius.circular(10),
              border: Border.all(
                color: IosColors.separator.withValues(alpha: 0.4),
              ),
            ),
            child: CustomPaint(
              painter: WorkoutRoutePainter(points: route.points),
            ),
          ),
        ),
        const SizedBox(height: 8),
        SizedBox(
          width: double.infinity,
          child: Wrap(
            alignment: WrapAlignment.spaceBetween,
            crossAxisAlignment: WrapCrossAlignment.center,
            spacing: 8,
            runSpacing: 6,
            children: [
              Wrap(
                spacing: 10,
                runSpacing: 4,
                children: [
                  Text(
                    s.healthRoutePoints(route.totalPoints),
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 11,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                  if (route.elevationGainMeters != null &&
                      route.elevationGainMeters! > 0)
                    Text(
                      s.healthElevationGain(
                        route.elevationGainMeters!.round().toString(),
                      ),
                      style: const TextStyle(
                        color: IosColors.activityGreen,
                        fontSize: 11,
                        fontWeight: FontWeight.w700,
                      ),
                    ),
                ],
              ),
              if (widget.onExportGpx != null)
                CupertinoButton(
                  padding: const EdgeInsets.symmetric(
                    horizontal: 12,
                    vertical: 6,
                  ),
                  minimumSize: const Size(44, 36),
                  color: IosColors.activityGreen.withValues(alpha: 0.16),
                  borderRadius: BorderRadius.circular(8),
                  onPressed: () => widget.onExportGpx!(workout),
                  child: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      const Icon(
                        CupertinoIcons.map_pin_ellipse,
                        size: 12,
                        color: IosColors.activityGreen,
                      ),
                      const SizedBox(width: 4),
                      Text(
                        s.healthExportGpx,
                        style: const TextStyle(
                          color: IosColors.activityGreen,
                          fontSize: 11,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                    ],
                  ),
                ),
            ],
          ),
        ),
      ],
    );
  }
}
