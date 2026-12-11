import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../models/health_dashboard.dart';
import '../../theme/health_colors.dart';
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
          if (vitals.vitalsSevenDayTrend.length >= 2) ...[
            const SizedBox(height: 14),
            _VitalsSevenDayTrendChart(trend: vitals.vitalsSevenDayTrend),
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
    if (vitals.basalBodyTemperatureC case final basalTemp?) {
      addTile(
        icon: CupertinoIcons.thermometer,
        color: IosColors.systemPink,
        label: s.healthBasalBodyTemp,
        value: basalTemp.value.toStringAsFixed(2),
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
    if (vitals.bloodGlucoseMgDl case final glucose?) {
      addTile(
        icon: CupertinoIcons.drop_triangle_fill,
        color: IosColors.systemRed,
        label: s.healthBloodGlucose,
        value: HealthFormat.compactNumber(glucose.value),
        unit: HealthUnits.of(s.localeName).mgDl,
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
    if (vitals.environmentalSoundReductionDb case final sr?) {
      addTile(
        icon: CupertinoIcons.speaker_slash_fill,
        color: IosColors.systemTeal,
        label: s.healthSoundReduction,
        value: sr.value.round().toString(),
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
    if (vitals.waistCircumferenceM case final waist?) {
      addTile(
        icon: CupertinoIcons.resize_h,
        color: IosColors.systemPurple,
        label: s.healthWaistCircumference,
        value: HealthFormat.compactNumber(waist.value * 100.0),
        unit: HealthUnits.of(s.localeName).cm,
      );
    }
    return tiles;
  }

  Widget _buildAlertsBanner(AppLocalizations s) {
    final has30d =
        vitals.hypertensionEvents30d > 0 ||
        vitals.lowCardioFitnessEvents30d > 0 ||
        vitals.walkingSteadinessEvents30d > 0;
    final parts = <String>[
      if (vitals.highHeartRateEvents7d > 0)
        s.healthAlertHighHr(vitals.highHeartRateEvents7d),
      if (vitals.lowHeartRateEvents7d > 0)
        s.healthAlertLowHr(vitals.lowHeartRateEvents7d),
      if (vitals.irregularRhythmEvents7d > 0)
        s.healthAlertIrregularRhythm(vitals.irregularRhythmEvents7d),
      if (vitals.sleepApneaEvents7d > 0)
        s.healthAlertSleepApnea(vitals.sleepApneaEvents7d),
      if (vitals.hypertensionEvents30d > 0)
        s.healthAlertHypertension(vitals.hypertensionEvents30d),
      if (vitals.lowCardioFitnessEvents30d > 0)
        s.healthAlertLowCardioFitness(vitals.lowCardioFitnessEvents30d),
      if (vitals.audioExposureEvents7d > 0)
        s.healthAlertAudioExposure(vitals.audioExposureEvents7d),
      if (vitals.headphoneAudioExposureEvents7d > 0)
        s.healthAlertHeadphoneAudio(vitals.headphoneAudioExposureEvents7d),
      if (vitals.walkingSteadinessEvents30d > 0)
        s.healthAlertWalkingSteadiness(vitals.walkingSteadinessEvents30d),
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
                  has30d ? s.healthAlertsRecent : s.healthAlertsSevenDays,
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

enum _VitalsTrendMetric { rhr, hrv, spo2, resp, wristTemp }

class _VitalsSevenDayTrendChart extends StatefulWidget {
  final List<DailyVitalsPoint> trend;

  const _VitalsSevenDayTrendChart({required this.trend});

  @override
  State<_VitalsSevenDayTrendChart> createState() =>
      _VitalsSevenDayTrendChartState();
}

class _VitalsSevenDayTrendChartState extends State<_VitalsSevenDayTrendChart> {
  _VitalsTrendMetric? _selected;

  static double? _val(DailyVitalsPoint d, _VitalsTrendMetric m) => switch (m) {
    _VitalsTrendMetric.rhr => d.restingHeartRateBpm,
    _VitalsTrendMetric.hrv => d.hrvSdnnMs,
    _VitalsTrendMetric.spo2 => d.oxygenSaturationPct,
    _VitalsTrendMetric.resp => d.respiratoryRateBpm,
    _VitalsTrendMetric.wristTemp => d.wristTemperatureC,
  };

  List<_VitalsTrendMetric> _availableMetrics() => [
    for (final m in _VitalsTrendMetric.values)
      if (widget.trend.any((d) => _val(d, m) != null)) m,
  ];

  static ({String label, String unit, Color color, int decimals}) _meta(
    _VitalsTrendMetric m,
    AppLocalizations s,
    HealthUnits u,
  ) => switch (m) {
    _VitalsTrendMetric.rhr => (
      label: s.healthRestingHr,
      unit: s.bpm,
      color: IosColors.systemPink,
      decimals: 0,
    ),
    _VitalsTrendMetric.hrv => (
      label: s.healthHrv,
      unit: u.ms,
      color: IosColors.systemGreen,
      decimals: 0,
    ),
    _VitalsTrendMetric.spo2 => (
      label: s.bloodOxygen,
      unit: '%',
      color: IosColors.systemBlue,
      decimals: 0,
    ),
    _VitalsTrendMetric.resp => (
      label: s.healthRespiratoryRate,
      unit: u.perMin,
      color: IosColors.systemTeal,
      decimals: 1,
    ),
    _VitalsTrendMetric.wristTemp => (
      label: s.healthWristTemp,
      unit: '°C',
      color: IosColors.systemOrange,
      decimals: 1,
    ),
  };

  @override
  Widget build(BuildContext context) {
    final available = _availableMetrics();
    if (available.isEmpty) return const SizedBox.shrink();
    final active = available.contains(_selected) ? _selected! : available.first;
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final meta = _meta(active, s, u);
    final values = widget.trend
        .map((d) => _val(d, active))
        .toList(growable: false);
    final nonNull = values.whereType<double>().toList(growable: false);
    if (nonNull.isEmpty) return const SizedBox.shrink();
    final minVal = nonNull.reduce(math.min);
    final maxVal = nonNull.reduce(math.max);
    final span = math.max(0.5, maxVal - minVal);

    return Container(
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: HealthColors.metricTileBackground,
        borderRadius: BorderRadius.circular(14),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              Expanded(
                child: Text(
                  s.healthVitalsSevenDayTrend,
                  style: const TextStyle(
                    color: IosColors.label,
                    fontSize: 13,
                    fontWeight: FontWeight.w700,
                  ),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                ),
              ),
              const SizedBox(width: 8),
              Text(
                '${minVal.toStringAsFixed(meta.decimals)}–${maxVal.toStringAsFixed(meta.decimals)} ${meta.unit}',
                style: TextStyle(
                  color: meta.color,
                  fontSize: 11.5,
                  fontWeight: FontWeight.w700,
                  fontFeatures: const [FontFeature.tabularFigures()],
                ),
              ),
            ],
          ),
          if (available.length > 1) ...[
            const SizedBox(height: 8),
            SingleChildScrollView(
              scrollDirection: Axis.horizontal,
              child: Row(
                children: [
                  for (final m in available) ...[
                    if (m != available.first) const SizedBox(width: 6),
                    GestureDetector(
                      onTap: () => setState(() => _selected = m),
                      child: Container(
                        padding: const EdgeInsets.symmetric(
                          horizontal: 9,
                          vertical: 4,
                        ),
                        decoration: BoxDecoration(
                          color: m == active
                              ? _meta(m, s, u).color.withValues(alpha: 0.22)
                              : IosColors.tertiarySystemBackground,
                          borderRadius: BorderRadius.circular(999),
                          border: Border.all(
                            color: m == active
                                ? _meta(m, s, u).color.withValues(alpha: 0.7)
                                : IosColors.separator.withValues(alpha: 0.35),
                            width: 0.7,
                          ),
                        ),
                        child: Text(
                          _meta(m, s, u).label,
                          style: TextStyle(
                            color: m == active
                                ? _meta(m, s, u).color
                                : IosColors.secondaryLabel,
                            fontSize: 11,
                            fontWeight: m == active
                                ? FontWeight.w700
                                : FontWeight.w600,
                          ),
                        ),
                      ),
                    ),
                  ],
                ],
              ),
            ),
          ],
          const SizedBox(height: 12),
          SizedBox(
            height: 92,
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.end,
              children: [
                for (var i = 0; i < widget.trend.length; i++)
                  Expanded(
                    child: Padding(
                      padding: const EdgeInsets.symmetric(horizontal: 3),
                      child: Column(
                        mainAxisAlignment: MainAxisAlignment.end,
                        children: [
                          if (values[i] != null)
                            Text(
                              values[i]!.toStringAsFixed(meta.decimals),
                              style: const TextStyle(
                                color: IosColors.secondaryLabel,
                                fontSize: 9.5,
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
                                heightFactor: values[i] != null
                                    ? (0.25 +
                                              0.75 *
                                                  ((values[i]! - minVal) /
                                                      span))
                                          .clamp(0.15, 1.0)
                                    : 0.05,
                                child: Container(
                                  width: double.infinity,
                                  decoration: BoxDecoration(
                                    color: values[i] != null
                                        ? meta.color
                                        : meta.color.withValues(alpha: 0.16),
                                    borderRadius: BorderRadius.circular(5),
                                  ),
                                ),
                              ),
                            ),
                          ),
                          const SizedBox(height: 5),
                          Text(
                            widget.trend[i].dateIso.length >= 10
                                ? widget.trend[i].dateIso.substring(8, 10)
                                : widget.trend[i].dateIso,
                            style: const TextStyle(
                              color: IosColors.secondaryLabel,
                              fontSize: 10.5,
                              fontWeight: FontWeight.w600,
                            ),
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                          ),
                        ],
                      ),
                    ),
                  ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}
