import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../models/health_dashboard.dart';
import '../../theme/ios_colors.dart';
import 'health_primitives.dart';

/// Apple Watch Ultra & Performance telemetry card (Running biomechanics, Cycling,
/// Diving Depth & Water Temperature, Mobility, AFib Burden, and Workout Effort).
/// Renders ONLY observed metrics reported by the watch.
class UltraPerformanceCard extends StatelessWidget {
  final PerformanceDashboard performance;

  const UltraPerformanceCard({super.key, required this.performance});

  @override
  Widget build(BuildContext context) {
    final p = performance;
    if (!p.hasAnyData) return const SizedBox.shrink();
    final s = Strings.of(context);
    final units = HealthUnits.of(s.localeName);

    final tiles = <Widget>[
      if (p.runningPowerW != null)
        HealthMetricTile(
          icon: CupertinoIcons.bolt_fill,
          color: IosColors.ultraOrange,
          label: s.healthRunningPower,
          value: HealthFormat.compactNumber(p.runningPowerW!.value, decimals: 0),
          unit: units.watt,
          accentUnit: false,
        ),
      if (p.runningSpeedMps != null)
        HealthMetricTile(
          icon: CupertinoIcons.speedometer,
          color: IosColors.activityGreen,
          label: s.healthRunningSpeed,
          value: HealthFormat.compactNumber(p.runningSpeedMps!.value * 3.6),
          unit: units.kmh,
          accentUnit: false,
        ),
      if (p.runningStrideLengthM != null)
        HealthMetricTile(
          icon: CupertinoIcons.resize_h,
          color: IosColors.systemGreen,
          label: s.healthStrideLength,
          value: HealthFormat.compactNumber(
            p.runningStrideLengthM!.value,
            decimals: 2,
          ),
          unit: units.meter,
          accentUnit: false,
        ),
      if (p.runningVerticalOscillationCm != null)
        HealthMetricTile(
          icon: CupertinoIcons.arrow_up_down,
          color: IosColors.systemYellow,
          label: s.healthVerticalOscillation,
          value: HealthFormat.compactNumber(
            p.runningVerticalOscillationCm!.value,
          ),
          unit: units.cm,
          accentUnit: false,
        ),
      if (p.runningGroundContactTimeMs != null)
        HealthMetricTile(
          icon: CupertinoIcons.timer,
          color: IosColors.systemOrange,
          label: s.healthGroundContact,
          value: HealthFormat.compactNumber(
            p.runningGroundContactTimeMs!.value,
            decimals: 0,
          ),
          unit: units.ms,
          accentUnit: false,
        ),
      if (p.cyclingPowerW != null)
        HealthMetricTile(
          icon: CupertinoIcons.bolt_circle_fill,
          color: IosColors.systemYellow,
          label: s.healthCyclingPower,
          value: HealthFormat.compactNumber(
            p.cyclingPowerW!.value,
            decimals: 0,
          ),
          unit: units.watt,
          accentUnit: false,
        ),
      if (p.cyclingSpeedMps != null)
        HealthMetricTile(
          icon: CupertinoIcons.gauge,
          color: IosColors.systemBlue,
          label: s.healthCyclingSpeed,
          value: HealthFormat.compactNumber(p.cyclingSpeedMps!.value * 3.6),
          unit: units.kmh,
          accentUnit: false,
        ),
      if (p.cyclingCadenceRpm != null)
        HealthMetricTile(
          icon: CupertinoIcons.arrow_2_circlepath,
          color: IosColors.systemTeal,
          label: s.healthCyclingCadence,
          value: HealthFormat.compactNumber(
            p.cyclingCadenceRpm!.value,
            decimals: 0,
          ),
          unit: units.rpm,
          accentUnit: false,
        ),
      if (p.cyclingFtpW != null)
        HealthMetricTile(
          icon: CupertinoIcons.flame_fill,
          color: IosColors.ultraOrange,
          label: s.healthCyclingFtp,
          value: HealthFormat.compactNumber(p.cyclingFtpW!.value, decimals: 0),
          unit: units.watt,
          accentUnit: false,
        ),
      if (p.underwaterDepthM != null)
        HealthMetricTile(
          icon: CupertinoIcons.arrow_down_to_line,
          color: IosColors.systemBlue,
          label: s.healthUnderwaterDepth,
          value: HealthFormat.compactNumber(p.underwaterDepthM!.value),
          unit: units.meter,
          accentUnit: false,
        ),
      if (p.waterTemperatureC != null)
        HealthMetricTile(
          icon: CupertinoIcons.thermometer,
          color: IosColors.systemTeal,
          label: s.healthWaterTemp,
          value: HealthFormat.compactNumber(p.waterTemperatureC!.value),
          unit: '°C',
          accentUnit: false,
        ),
      if (p.walkingSpeedMps != null)
        HealthMetricTile(
          icon: CupertinoIcons.person_fill,
          color: IosColors.systemTeal,
          label: s.healthWalkingSpeed,
          value: HealthFormat.compactNumber(p.walkingSpeedMps!.value * 3.6),
          unit: units.kmh,
          accentUnit: false,
        ),
      if (p.walkingStepLengthM != null)
        HealthMetricTile(
          icon: CupertinoIcons.arrow_left_right,
          color: IosColors.systemIndigo,
          label: s.healthStepLength,
          value: HealthFormat.compactNumber(
            p.walkingStepLengthM!.value * 100.0,
            decimals: 0,
          ),
          unit: units.cm,
          accentUnit: false,
        ),
      if (p.walkingSteadinessPct != null)
        HealthMetricTile(
          icon: CupertinoIcons.checkmark_shield_fill,
          color: IosColors.systemGreen,
          label: s.healthWalkingSteadiness,
          value: HealthFormat.compactNumber(
            p.walkingSteadinessPct!.value,
            decimals: 0,
          ),
          unit: '%',
          accentUnit: false,
        ),
      if (p.walkingAsymmetryPct != null)
        HealthMetricTile(
          icon: CupertinoIcons.slider_horizontal_3,
          color: IosColors.systemPurple,
          label: s.healthWalkingAsymmetry,
          value: HealthFormat.compactNumber(p.walkingAsymmetryPct!.value),
          unit: '%',
          accentUnit: false,
        ),
      if (p.walkingDoubleSupportPct != null)
        HealthMetricTile(
          icon: CupertinoIcons.equal_circle_fill,
          color: IosColors.systemPurple,
          label: s.healthDoubleSupport,
          value: HealthFormat.compactNumber(p.walkingDoubleSupportPct!.value),
          unit: '%',
          accentUnit: false,
        ),
      if (p.sixMinuteWalkDistanceM != null)
        HealthMetricTile(
          icon: CupertinoIcons.flag_fill,
          color: IosColors.systemBlue,
          label: s.healthSixMinWalk,
          value: HealthFormat.compactNumber(
            p.sixMinuteWalkDistanceM!.value,
            decimals: 0,
          ),
          unit: units.meter,
          accentUnit: false,
        ),
      if (p.stairAscentSpeedMps != null)
        HealthMetricTile(
          icon: CupertinoIcons.arrow_up_right,
          color: IosColors.systemGreen,
          label: s.healthStairAscent,
          value: HealthFormat.compactNumber(
            p.stairAscentSpeedMps!.value,
            decimals: 2,
          ),
          unit: units.mps,
          accentUnit: false,
        ),
      if (p.stairDescentSpeedMps != null)
        HealthMetricTile(
          icon: CupertinoIcons.arrow_down_right,
          color: IosColors.systemTeal,
          label: s.healthStairDescent,
          value: HealthFormat.compactNumber(
            p.stairDescentSpeedMps!.value,
            decimals: 2,
          ),
          unit: units.mps,
          accentUnit: false,
        ),
      if (p.rowingSpeedMps != null)
        HealthMetricTile(
          icon: CupertinoIcons.compass_fill,
          color: IosColors.systemBlue,
          label: s.healthRowingSpeed,
          value: HealthFormat.compactNumber(p.rowingSpeedMps!.value * 3.6),
          unit: units.kmh,
          accentUnit: false,
        ),
      if (p.crossCountrySkiingSpeedMps != null)
        HealthMetricTile(
          icon: CupertinoIcons.snow,
          color: IosColors.activityBlue,
          label: s.healthSkiingSpeed,
          value: HealthFormat.compactNumber(
            p.crossCountrySkiingSpeedMps!.value * 3.6,
          ),
          unit: units.kmh,
          accentUnit: false,
        ),
      if (p.paddleSportsSpeedMps != null)
        HealthMetricTile(
          icon: CupertinoIcons.drop_fill,
          color: IosColors.systemTeal,
          label: s.healthPaddleSpeed,
          value: HealthFormat.compactNumber(
            p.paddleSportsSpeedMps!.value * 3.6,
          ),
          unit: units.kmh,
          accentUnit: false,
        ),
      if (p.physicalEffort != null)
        HealthMetricTile(
          icon: CupertinoIcons.flame_fill,
          color: IosColors.systemOrange,
          label: s.healthPhysicalEffort,
          value: HealthFormat.compactNumber(p.physicalEffort!.value),
          unit: units.met,
          accentUnit: false,
        ),
      if (p.afibBurdenPct != null)
        HealthMetricTile(
          icon: CupertinoIcons.heart_slash_fill,
          color: IosColors.systemRed,
          label: s.healthAfibBurden,
          value: HealthFormat.compactNumber(p.afibBurdenPct!.value),
          unit: '%',
          accentUnit: false,
        ),
      if (p.workoutEffortScore != null)
        HealthMetricTile(
          icon: CupertinoIcons.graph_square_fill,
          color: IosColors.activityRed,
          label: s.healthWorkoutEffort,
          value: HealthFormat.compactNumber(p.workoutEffortScore!.value),
          unit: '/ 10',
          accentUnit: false,
        ),
    ];

    if (tiles.isEmpty) return const SizedBox.shrink();

    return HealthSectionCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          HealthSectionTitle(s.healthPerformanceSection),
          const SizedBox(height: 12),
          HealthMetricGrid(children: tiles),
        ],
      ),
    );
  }
}
