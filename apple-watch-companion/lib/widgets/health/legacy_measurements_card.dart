import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../models/health_metrics.dart';
import '../../theme/health_colors.dart';
import '../../theme/ios_colors.dart';
import 'health_primitives.dart';

/// Fallback Health card for legacy bridge payloads prior to full HealthDashboard JSON.
class LegacyMeasurementsCard extends StatelessWidget {
  final HealthMetrics health;

  const LegacyMeasurementsCard({super.key, required this.health});

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return HealthSectionCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              HealthSectionTitle(s.watchMeasurements),
              Row(
                children: [
                  Container(
                    width: 8,
                    height: 8,
                    decoration: const BoxDecoration(
                      color: IosColors.systemGreen,
                      shape: BoxShape.circle,
                    ),
                  ),
                  const SizedBox(width: 6),
                  Text(
                    s.live,
                    style: const TextStyle(
                      color: IosColors.systemGreen,
                      fontSize: 11,
                      fontWeight: FontWeight.w800,
                    ),
                  ),
                ],
              ),
            ],
          ),
          const SizedBox(height: 16),
          Row(
            children: [
              Expanded(
                child: _LegacyStatTile(
                  icon: CupertinoIcons.heart_fill,
                  color: IosColors.systemRed,
                  label: s.heartRate,
                  value: '${health.heartRateBpm.toInt()}',
                  caption: s.bpm,
                ),
              ),
              const SizedBox(width: 12),
              Expanded(
                child: _LegacyStatTile(
                  icon: CupertinoIcons.flame_fill,
                  color: IosColors.systemOrange,
                  label: s.steps,
                  value: '${health.stepCount}',
                  caption: s.km(
                    (health.distanceMeters / 1000).toStringAsFixed(1),
                  ),
                ),
              ),
            ],
          ),
          const SizedBox(height: 16),
          HealthProgressBar(
            title: s.move,
            valueText: s.kcal(
              health.activeCalories.toInt().toString(),
              health.calorieGoal.toInt().toString(),
            ),
            progress: HealthFormat.safeProgress(
              health.activeCalories,
              health.calorieGoal,
            ),
            color: IosColors.activityRed,
          ),
          const SizedBox(height: 10),
          HealthProgressBar(
            title: s.exercise,
            valueText: s.min(
              health.exerciseMinutes.toString(),
              health.exerciseGoalMinutes.toString(),
            ),
            progress: HealthFormat.safeProgress(
              health.exerciseMinutes,
              health.exerciseGoalMinutes,
            ),
            color: IosColors.activityGreen,
          ),
          const SizedBox(height: 10),
          HealthProgressBar(
            title: s.stand,
            valueText: s.hr(
              health.standHours.toString(),
              health.standGoalHours.toString(),
            ),
            progress: HealthFormat.safeProgress(
              health.standHours,
              health.standGoalHours,
            ),
            color: IosColors.activityBlue,
          ),
        ],
      ),
    );
  }
}

class _LegacyStatTile extends StatelessWidget {
  final IconData icon;
  final Color color;
  final String label;
  final String value;
  final String caption;

  const _LegacyStatTile({
    required this.icon,
    required this.color,
    required this.label,
    required this.value,
    required this.caption,
  });

  @override
  Widget build(BuildContext context) {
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
            children: [
              Icon(icon, color: color, size: 18),
              const SizedBox(width: 6),
              Expanded(
                child: Text(
                  label,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 13,
                  ),
                ),
              ),
            ],
          ),
          const SizedBox(height: 8),
          Text(
            value,
            style: const TextStyle(
              color: IosColors.label,
              fontSize: 26,
              fontWeight: FontWeight.w800,
            ),
          ),
          Text(
            caption,
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 11,
            ),
          ),
        ],
      ),
    );
  }
}
