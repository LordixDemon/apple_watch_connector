import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../models/health_dashboard.dart';
import '../../theme/ios_colors.dart';
import 'health_primitives.dart';
import 'heart_rate_hero.dart';

/// Heart Rate hero card with intraday trend chart plus responsive grid
/// of all observed physiological vitals and 7-day heart/apnea alerts.
class VitalsSectionCard extends StatelessWidget {
  final VitalsDashboard vitals;
  final LiveHeartRateState? liveHeartRate;
  final bool connected;
  final VoidCallback? onOpenHeartRate;
  final VoidCallback? onMeasureHeartRate;

  const VitalsSectionCard({
    super.key,
    required this.vitals,
    this.liveHeartRate,
    this.connected = false,
    this.onOpenHeartRate,
    this.onMeasureHeartRate,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final tiles = _buildVitalTiles(s);
    final hasHeartHero =
        vitals.heartRate != null ||
        vitals.heartRateSeries.isNotEmpty ||
        (liveHeartRate?.hasReading ?? false);

    return HealthSectionCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          HealthSectionTitle(s.healthVitalsSection),
          if (hasHeartHero) ...[
            const SizedBox(height: 14),
            HeartRateHeroCard(
              vitals: vitals,
              liveHeartRate: liveHeartRate,
              connected: connected,
              onOpenDetail: onOpenHeartRate,
              onMeasureNow: onMeasureHeartRate,
            ),
          ],
          if (tiles.isNotEmpty) ...[
            const SizedBox(height: 14),
            HealthMetricGrid(minTileWidth: 110, children: tiles),
          ],
          if (vitals.hasAlerts) ...[
            const SizedBox(height: 14),
            _buildAlertsBanner(s),
          ],
        ],
      ),
    );
  }

  List<Widget> _buildVitalTiles(AppLocalizations s) {
    final tiles = <Widget>[];
    void addTile({
      required IconData icon,
      required Color color,
      required String label,
      required String value,
      required String unit,
      String? detail,
    }) {
      tiles.add(
        HealthMetricTile(
          icon: icon,
          color: color,
          label: label,
          value: value,
          unit: unit,
          detail: detail,
        ),
      );
    }

    if (vitals.restingHeartRateBpm case final rhr?) {
      addTile(
        icon: CupertinoIcons.heart,
        color: IosColors.systemPink,
        label: s.healthRestingHr,
        value: rhr.value.round().toString(),
        unit: s.bpm,
      );
    }
    if (vitals.hrvSdnnMs case final hrv?) {
      addTile(
        icon: CupertinoIcons.waveform_path_ecg,
        color: IosColors.systemGreen,
        label: s.healthHrv,
        value: hrv.value.round().toString(),
        unit: HealthUnits.of(s.localeName).ms,
      );
    }
    if (vitals.oxygenSaturationPct case final spo2?) {
      final range =
          vitals.oxygenSaturationTodayMin != null &&
              vitals.oxygenSaturationTodayMax != null
          ? '${vitals.oxygenSaturationTodayMin!.round()}–${vitals.oxygenSaturationTodayMax!.round()}%'
          : null;
      addTile(
        icon: CupertinoIcons.drop_fill,
        color: IosColors.systemBlue,
        label: s.bloodOxygen,
        value: HealthFormat.compactNumber(spo2.value),
        unit: '%',
        detail: range,
      );
    }
    if (vitals.respiratoryRateBpm case final resp?) {
      final range =
          vitals.respiratoryRateTodayMin != null &&
              vitals.respiratoryRateTodayMax != null
          ? '${HealthFormat.compactNumber(vitals.respiratoryRateTodayMin!)}–${HealthFormat.compactNumber(vitals.respiratoryRateTodayMax!)}'
          : null;
      addTile(
        icon: CupertinoIcons.wind,
        color: IosColors.systemTeal,
        label: s.healthRespiratoryRate,
        value: HealthFormat.compactNumber(resp.value),
        unit: HealthUnits.of(s.localeName).perMin,
        detail: range,
      );
    }
    if (vitals.wristTemperatureC case final wristTemp?) {
      addTile(
        icon: CupertinoIcons.thermometer,
        color: IosColors.systemOrange,
        label: s.healthWristTemp,
        value: wristTemp.value.toStringAsFixed(1),
        unit: '°C',
      );
    }
    if (vitals.bodyTemperatureC case final bodyTemp?) {
      addTile(
        icon: CupertinoIcons.thermometer,
        color: IosColors.systemRed,
        label: s.healthBodyTemp,
        value: bodyTemp.value.toStringAsFixed(1),
        unit: '°C',
      );
    }
    if (vitals.vo2Max case final vo2?) {
      addTile(
        icon: CupertinoIcons.gauge,
        color: IosColors.activityGreen,
        label: s.healthVo2Max,
        value: HealthFormat.compactNumber(vo2.value),
        unit: 'VO2',
      );
    }
    if (vitals.walkingHeartRateAvgBpm case final whr?) {
      addTile(
        icon: CupertinoIcons.person_fill,
        color: IosColors.systemRed,
        label: s.healthWalkingHr,
        value: whr.value.round().toString(),
        unit: s.bpm,
      );
    }
    if (vitals.heartRateRecoveryBpm case final rec?) {
      addTile(
        icon: CupertinoIcons.arrow_down_circle_fill,
        color: IosColors.systemGreen,
        label: s.healthHrRecovery,
        value: rec.value.round().toString(),
        unit: s.bpm,
      );
    }
    if (vitals.bloodPressureSystolicMmHg != null ||
        vitals.bloodPressureDiastolicMmHg != null) {
      final sys =
          vitals.bloodPressureSystolicMmHg?.value.round().toString() ?? '—';
      final dia =
          vitals.bloodPressureDiastolicMmHg?.value.round().toString() ?? '—';
      addTile(
        icon: CupertinoIcons.waveform,
        color: IosColors.systemPink,
        label: s.healthBloodPressure,
        value: '$sys/$dia',
        unit: HealthUnits.of(s.localeName).mmHg,
      );
    }
    if (vitals.breathingDisturbances case final bd?) {
      addTile(
        icon: CupertinoIcons.moon_zzz_fill,
        color: IosColors.systemIndigo,
        label: s.healthBreathingDisturbances,
        value: HealthFormat.compactNumber(bd.value),
        unit: '',
      );
    }
    if (vitals.environmentalAudioDb case final env?) {
      addTile(
        icon: CupertinoIcons.ear,
        color: IosColors.systemYellow,
        label: s.healthAudioExposure,
        value: env.value.round().toString(),
        unit: HealthUnits.of(s.localeName).db,
      );
    }
    if (vitals.headphoneAudioDb case final hp?) {
      addTile(
        icon: CupertinoIcons.headphones,
        color: IosColors.systemBlue,
        label: s.healthHeadphoneAudio,
        value: hp.value.round().toString(),
        unit: HealthUnits.of(s.localeName).db,
      );
    }
    if (vitals.bodyMassKg case final weight?) {
      addTile(
        icon: CupertinoIcons.person_crop_circle,
        color: IosColors.systemPurple,
        label: s.healthBodyMass,
        value: HealthFormat.compactNumber(weight.value),
        unit: HealthUnits.of(s.localeName).kg,
      );
    }
    if (vitals.heightM case final height?) {
      addTile(
        icon: CupertinoIcons.arrow_up_down,
        color: IosColors.systemPurple,
        label: s.healthHeight,
        value: (height.value * 100.0).round().toString(),
        unit: HealthUnits.of(s.localeName).cm,
      );
    }
    if (vitals.bmi case final bmi?) {
      addTile(
        icon: CupertinoIcons.chart_bar_fill,
        color: IosColors.systemPurple,
        label: s.healthBmi,
        value: HealthFormat.compactNumber(bmi.value),
        unit: '',
      );
    }
    if (vitals.bodyFatPct case final fat?) {
      addTile(
        icon: CupertinoIcons.chart_pie_fill,
        color: IosColors.systemPurple,
        label: s.healthBodyFat,
        value: HealthFormat.compactNumber(fat.value),
        unit: '%',
      );
    }
    if (vitals.leanBodyMassKg case final lean?) {
      addTile(
        icon: CupertinoIcons.person_fill,
        color: IosColors.systemPurple,
        label: s.healthLeanBodyMass,
        value: HealthFormat.compactNumber(lean.value),
        unit: HealthUnits.of(s.localeName).kg,
      );
    }
    return tiles;
  }

  Widget _buildAlertsBanner(AppLocalizations s) {
    final parts = <String>[
      if (vitals.highHeartRateEvents7d > 0)
        s.healthAlertHighHr(vitals.highHeartRateEvents7d),
      if (vitals.lowHeartRateEvents7d > 0)
        s.healthAlertLowHr(vitals.lowHeartRateEvents7d),
      if (vitals.irregularRhythmEvents7d > 0)
        s.healthAlertIrregularRhythm(vitals.irregularRhythmEvents7d),
      if (vitals.sleepApneaEvents7d > 0)
        s.healthAlertSleepApnea(vitals.sleepApneaEvents7d),
    ];
    return Container(
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: IosColors.systemOrange.withValues(alpha: 0.14),
        borderRadius: BorderRadius.circular(12),
        border: Border.all(
          color: IosColors.systemOrange.withValues(alpha: 0.45),
        ),
      ),
      child: Row(
        children: [
          const Icon(
            CupertinoIcons.exclamationmark_triangle_fill,
            color: IosColors.systemOrange,
            size: 18,
          ),
          const SizedBox(width: 10),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  s.healthAlertsSevenDays,
                  style: const TextStyle(
                    color: IosColors.systemOrange,
                    fontSize: 12,
                    fontWeight: FontWeight.w700,
                  ),
                ),
                const SizedBox(height: 2),
                Text(
                  parts.join(' · '),
                  style: const TextStyle(color: IosColors.label, fontSize: 12),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}
