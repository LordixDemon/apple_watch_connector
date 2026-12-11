import 'package:flutter/foundation.dart';
import 'health_json.dart';
import 'timed_metric_point.dart';

/// One local calendar day's daily vital averages for multi-day trend charts.
final class DailyVitalsPoint {
  final String dateIso;
  final double? restingHeartRateBpm;
  final double? hrvSdnnMs;
  final double? oxygenSaturationPct;
  final double? respiratoryRateBpm;
  final double? wristTemperatureC;

  const DailyVitalsPoint({
    required this.dateIso,
    this.restingHeartRateBpm,
    this.hrvSdnnMs,
    this.oxygenSaturationPct,
    this.respiratoryRateBpm,
    this.wristTemperatureC,
  });

  bool get hasAnyData =>
      restingHeartRateBpm != null ||
      hrvSdnnMs != null ||
      oxygenSaturationPct != null ||
      respiratoryRateBpm != null ||
      wristTemperatureC != null;

  static DailyVitalsPoint? fromMap(Object? raw) {
    if (raw is! Map) return null;
    final dateIso = HealthJson.trimmedNonEmptyString(raw['dateIso']);
    if (dateIso == null) return null;
    final point = DailyVitalsPoint(
      dateIso: dateIso,
      restingHeartRateBpm: HealthJson.positiveDouble(
        raw['restingHeartRateBpm'],
      ),
      hrvSdnnMs: HealthJson.positiveDouble(raw['hrvSdnnMs']),
      oxygenSaturationPct: HealthJson.positiveDouble(
        raw['oxygenSaturationPct'],
      ),
      respiratoryRateBpm: HealthJson.positiveDouble(raw['respiratoryRateBpm']),
      wristTemperatureC: HealthJson.finiteDouble(raw['wristTemperatureC']),
    );
    return point.hasAnyData ? point : null;
  }

  Map<String, dynamic> toJson() => {
    'dateIso': dateIso,
    if (restingHeartRateBpm != null) 'restingHeartRateBpm': restingHeartRateBpm,
    if (hrvSdnnMs != null) 'hrvSdnnMs': hrvSdnnMs,
    if (oxygenSaturationPct != null) 'oxygenSaturationPct': oxygenSaturationPct,
    if (respiratoryRateBpm != null) 'respiratoryRateBpm': respiratoryRateBpm,
    if (wristTemperatureC != null) 'wristTemperatureC': wristTemperatureC,
  };

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is DailyVitalsPoint &&
          other.dateIso == dateIso &&
          other.restingHeartRateBpm == restingHeartRateBpm &&
          other.hrvSdnnMs == hrvSdnnMs &&
          other.oxygenSaturationPct == oxygenSaturationPct &&
          other.respiratoryRateBpm == respiratoryRateBpm &&
          other.wristTemperatureC == wristTemperatureC;

  @override
  int get hashCode => Object.hash(
    dateIso,
    restingHeartRateBpm,
    hrvSdnnMs,
    oxygenSaturationPct,
    respiratoryRateBpm,
    wristTemperatureC,
  );
}

/// Observed physiological vitals, intraday heart-rate series, body metrics, 7-day trends, and health alerts.
final class VitalsDashboard {
  final TimedMetricPoint? heartRate;
  final double? heartRateTodayMin;
  final double? heartRateTodayMax;
  final double? heartRateTodayAvg;
  final List<TimedMetricPoint> heartRateSeries;
  final TimedMetricPoint? restingHeartRateBpm;
  final TimedMetricPoint? walkingHeartRateAvgBpm;
  final TimedMetricPoint? heartRateRecoveryBpm;
  final TimedMetricPoint? hrvSdnnMs;
  final TimedMetricPoint? oxygenSaturationPct;
  final double? oxygenSaturationTodayMin;
  final double? oxygenSaturationTodayMax;
  final TimedMetricPoint? respiratoryRateBpm;
  final double? respiratoryRateTodayMin;
  final double? respiratoryRateTodayMax;
  final TimedMetricPoint? wristTemperatureC;
  final TimedMetricPoint? bodyTemperatureC;
  final TimedMetricPoint? basalBodyTemperatureC;
  final TimedMetricPoint? vo2Max;
  final TimedMetricPoint? bloodPressureSystolicMmHg;
  final TimedMetricPoint? bloodPressureDiastolicMmHg;
  final TimedMetricPoint? bloodGlucoseMgDl;
  final TimedMetricPoint? breathingDisturbances;
  final TimedMetricPoint? environmentalAudioDb;
  final TimedMetricPoint? headphoneAudioDb;
  final TimedMetricPoint? environmentalSoundReductionDb;
  final TimedMetricPoint? bodyMassKg;
  final TimedMetricPoint? heightM;
  final TimedMetricPoint? bmi;
  final TimedMetricPoint? bodyFatPct;
  final TimedMetricPoint? leanBodyMassKg;
  final TimedMetricPoint? waistCircumferenceM;
  final int highHeartRateEvents7d;
  final int lowHeartRateEvents7d;
  final int irregularRhythmEvents7d;
  final int sleepApneaEvents7d;
  final int hypertensionEvents30d;
  final int lowCardioFitnessEvents30d;
  final int audioExposureEvents7d;
  final int headphoneAudioExposureEvents7d;
  final int walkingSteadinessEvents30d;
  final List<DailyVitalsPoint> vitalsSevenDayTrend;

  const VitalsDashboard({
    this.heartRate,
    this.heartRateTodayMin,
    this.heartRateTodayMax,
    this.heartRateTodayAvg,
    this.heartRateSeries = const [],
    this.restingHeartRateBpm,
    this.walkingHeartRateAvgBpm,
    this.heartRateRecoveryBpm,
    this.hrvSdnnMs,
    this.oxygenSaturationPct,
    this.oxygenSaturationTodayMin,
    this.oxygenSaturationTodayMax,
    this.respiratoryRateBpm,
    this.respiratoryRateTodayMin,
    this.respiratoryRateTodayMax,
    this.wristTemperatureC,
    this.bodyTemperatureC,
    this.basalBodyTemperatureC,
    this.vo2Max,
    this.bloodPressureSystolicMmHg,
    this.bloodPressureDiastolicMmHg,
    this.bloodGlucoseMgDl,
    this.breathingDisturbances,
    this.environmentalAudioDb,
    this.headphoneAudioDb,
    this.environmentalSoundReductionDb,
    this.bodyMassKg,
    this.heightM,
    this.bmi,
    this.bodyFatPct,
    this.leanBodyMassKg,
    this.waistCircumferenceM,
    this.highHeartRateEvents7d = 0,
    this.lowHeartRateEvents7d = 0,
    this.irregularRhythmEvents7d = 0,
    this.sleepApneaEvents7d = 0,
    this.hypertensionEvents30d = 0,
    this.lowCardioFitnessEvents30d = 0,
    this.audioExposureEvents7d = 0,
    this.headphoneAudioExposureEvents7d = 0,
    this.walkingSteadinessEvents30d = 0,
    this.vitalsSevenDayTrend = const [],
  });

  bool get hasAnyData =>
      heartRate != null ||
      heartRateSeries.isNotEmpty ||
      restingHeartRateBpm != null ||
      walkingHeartRateAvgBpm != null ||
      heartRateRecoveryBpm != null ||
      hrvSdnnMs != null ||
      oxygenSaturationPct != null ||
      respiratoryRateBpm != null ||
      wristTemperatureC != null ||
      bodyTemperatureC != null ||
      basalBodyTemperatureC != null ||
      vo2Max != null ||
      bloodPressureSystolicMmHg != null ||
      bloodPressureDiastolicMmHg != null ||
      bloodGlucoseMgDl != null ||
      breathingDisturbances != null ||
      environmentalAudioDb != null ||
      headphoneAudioDb != null ||
      environmentalSoundReductionDb != null ||
      bodyMassKg != null ||
      heightM != null ||
      bmi != null ||
      bodyFatPct != null ||
      leanBodyMassKg != null ||
      waistCircumferenceM != null ||
      vitalsSevenDayTrend.isNotEmpty ||
      hasAlerts;

  bool get hasAlerts =>
      highHeartRateEvents7d > 0 ||
      lowHeartRateEvents7d > 0 ||
      irregularRhythmEvents7d > 0 ||
      sleepApneaEvents7d > 0 ||
      hypertensionEvents30d > 0 ||
      lowCardioFitnessEvents30d > 0 ||
      audioExposureEvents7d > 0 ||
      headphoneAudioExposureEvents7d > 0 ||
      walkingSteadinessEvents30d > 0;

  static VitalsDashboard fromMap(Object? raw) {
    if (raw is! Map) return const VitalsDashboard();
    final series = HealthJson.boundedList<TimedMetricPoint>(
      raw['heartRateSeries'],
      128,
      (item) {
        final pt = TimedMetricPoint.fromMap(item);
        return pt != null && pt.value > 0 ? pt : null;
      },
    );
    return VitalsDashboard(
      heartRate: TimedMetricPoint.fromMap(raw['heartRate']),
      heartRateTodayMin: HealthJson.positiveDouble(raw['heartRateTodayMin']),
      heartRateTodayMax: HealthJson.positiveDouble(raw['heartRateTodayMax']),
      heartRateTodayAvg: HealthJson.positiveDouble(raw['heartRateTodayAvg']),
      heartRateSeries: series,
      restingHeartRateBpm: TimedMetricPoint.fromMap(raw['restingHeartRateBpm']),
      walkingHeartRateAvgBpm: TimedMetricPoint.fromMap(
        raw['walkingHeartRateAvgBpm'],
      ),
      heartRateRecoveryBpm: TimedMetricPoint.fromMap(
        raw['heartRateRecoveryBpm'],
      ),
      hrvSdnnMs: TimedMetricPoint.fromMap(raw['hrvSdnnMs']),
      oxygenSaturationPct: TimedMetricPoint.fromMap(raw['oxygenSaturationPct']),
      oxygenSaturationTodayMin: HealthJson.positiveDouble(
        raw['oxygenSaturationTodayMin'],
      ),
      oxygenSaturationTodayMax: HealthJson.positiveDouble(
        raw['oxygenSaturationTodayMax'],
      ),
      respiratoryRateBpm: TimedMetricPoint.fromMap(raw['respiratoryRateBpm']),
      respiratoryRateTodayMin: HealthJson.positiveDouble(
        raw['respiratoryRateTodayMin'],
      ),
      respiratoryRateTodayMax: HealthJson.positiveDouble(
        raw['respiratoryRateTodayMax'],
      ),
      wristTemperatureC: TimedMetricPoint.fromMap(raw['wristTemperatureC']),
      bodyTemperatureC: TimedMetricPoint.fromMap(raw['bodyTemperatureC']),
      basalBodyTemperatureC: TimedMetricPoint.fromMap(
        raw['basalBodyTemperatureC'],
      ),
      vo2Max: TimedMetricPoint.fromMap(raw['vo2Max']),
      bloodPressureSystolicMmHg: TimedMetricPoint.fromMap(
        raw['bloodPressureSystolicMmHg'],
      ),
      bloodPressureDiastolicMmHg: TimedMetricPoint.fromMap(
        raw['bloodPressureDiastolicMmHg'],
      ),
      bloodGlucoseMgDl: TimedMetricPoint.fromMap(raw['bloodGlucoseMgDl']),
      breathingDisturbances: TimedMetricPoint.fromMap(
        raw['breathingDisturbances'],
      ),
      environmentalAudioDb: TimedMetricPoint.fromMap(
        raw['environmentalAudioDb'],
      ),
      headphoneAudioDb: TimedMetricPoint.fromMap(raw['headphoneAudioDb']),
      environmentalSoundReductionDb: TimedMetricPoint.fromMap(
        raw['environmentalSoundReductionDb'],
      ),
      bodyMassKg: TimedMetricPoint.fromMap(raw['bodyMassKg']),
      heightM: TimedMetricPoint.fromMap(raw['heightM']),
      bmi: TimedMetricPoint.fromMap(raw['bmi']),
      bodyFatPct: TimedMetricPoint.fromMap(raw['bodyFatPct']),
      leanBodyMassKg: TimedMetricPoint.fromMap(raw['leanBodyMassKg']),
      waistCircumferenceM: TimedMetricPoint.fromMap(raw['waistCircumferenceM']),
      highHeartRateEvents7d:
          HealthJson.nonNegativeInt(raw['highHeartRateEvents7d']) ?? 0,
      lowHeartRateEvents7d:
          HealthJson.nonNegativeInt(raw['lowHeartRateEvents7d']) ?? 0,
      irregularRhythmEvents7d:
          HealthJson.nonNegativeInt(raw['irregularRhythmEvents7d']) ?? 0,
      sleepApneaEvents7d:
          HealthJson.nonNegativeInt(raw['sleepApneaEvents7d']) ?? 0,
      hypertensionEvents30d:
          HealthJson.nonNegativeInt(raw['hypertensionEvents30d']) ?? 0,
      lowCardioFitnessEvents30d:
          HealthJson.nonNegativeInt(raw['lowCardioFitnessEvents30d']) ?? 0,
      audioExposureEvents7d:
          HealthJson.nonNegativeInt(raw['audioExposureEvents7d']) ?? 0,
      headphoneAudioExposureEvents7d:
          HealthJson.nonNegativeInt(raw['headphoneAudioExposureEvents7d']) ?? 0,
      walkingSteadinessEvents30d:
          HealthJson.nonNegativeInt(raw['walkingSteadinessEvents30d']) ?? 0,
      vitalsSevenDayTrend: HealthJson.boundedList(
        raw['vitalsSevenDayTrend'],
        14,
        DailyVitalsPoint.fromMap,
      ),
    );
  }

  Map<String, dynamic> toJson() => {
    if (heartRate != null) 'heartRate': heartRate!.toJson(),
    if (heartRateTodayMin != null) 'heartRateTodayMin': heartRateTodayMin,
    if (heartRateTodayMax != null) 'heartRateTodayMax': heartRateTodayMax,
    if (heartRateTodayAvg != null) 'heartRateTodayAvg': heartRateTodayAvg,
    if (heartRateSeries.isNotEmpty)
      'heartRateSeries': heartRateSeries.map((p) => p.toJson()).toList(),
    if (restingHeartRateBpm != null)
      'restingHeartRateBpm': restingHeartRateBpm!.toJson(),
    if (walkingHeartRateAvgBpm != null)
      'walkingHeartRateAvgBpm': walkingHeartRateAvgBpm!.toJson(),
    if (heartRateRecoveryBpm != null)
      'heartRateRecoveryBpm': heartRateRecoveryBpm!.toJson(),
    if (hrvSdnnMs != null) 'hrvSdnnMs': hrvSdnnMs!.toJson(),
    if (oxygenSaturationPct != null)
      'oxygenSaturationPct': oxygenSaturationPct!.toJson(),
    if (oxygenSaturationTodayMin != null)
      'oxygenSaturationTodayMin': oxygenSaturationTodayMin,
    if (oxygenSaturationTodayMax != null)
      'oxygenSaturationTodayMax': oxygenSaturationTodayMax,
    if (respiratoryRateBpm != null)
      'respiratoryRateBpm': respiratoryRateBpm!.toJson(),
    if (respiratoryRateTodayMin != null)
      'respiratoryRateTodayMin': respiratoryRateTodayMin,
    if (respiratoryRateTodayMax != null)
      'respiratoryRateTodayMax': respiratoryRateTodayMax,
    if (wristTemperatureC != null)
      'wristTemperatureC': wristTemperatureC!.toJson(),
    if (bodyTemperatureC != null)
      'bodyTemperatureC': bodyTemperatureC!.toJson(),
    if (basalBodyTemperatureC != null)
      'basalBodyTemperatureC': basalBodyTemperatureC!.toJson(),
    if (vo2Max != null) 'vo2Max': vo2Max!.toJson(),
    if (bloodPressureSystolicMmHg != null)
      'bloodPressureSystolicMmHg': bloodPressureSystolicMmHg!.toJson(),
    if (bloodPressureDiastolicMmHg != null)
      'bloodPressureDiastolicMmHg': bloodPressureDiastolicMmHg!.toJson(),
    if (bloodGlucoseMgDl != null)
      'bloodGlucoseMgDl': bloodGlucoseMgDl!.toJson(),
    if (breathingDisturbances != null)
      'breathingDisturbances': breathingDisturbances!.toJson(),
    if (environmentalAudioDb != null)
      'environmentalAudioDb': environmentalAudioDb!.toJson(),
    if (headphoneAudioDb != null)
      'headphoneAudioDb': headphoneAudioDb!.toJson(),
    if (environmentalSoundReductionDb != null)
      'environmentalSoundReductionDb': environmentalSoundReductionDb!.toJson(),
    if (bodyMassKg != null) 'bodyMassKg': bodyMassKg!.toJson(),
    if (heightM != null) 'heightM': heightM!.toJson(),
    if (bmi != null) 'bmi': bmi!.toJson(),
    if (bodyFatPct != null) 'bodyFatPct': bodyFatPct!.toJson(),
    if (leanBodyMassKg != null) 'leanBodyMassKg': leanBodyMassKg!.toJson(),
    if (waistCircumferenceM != null)
      'waistCircumferenceM': waistCircumferenceM!.toJson(),
    if (highHeartRateEvents7d > 0)
      'highHeartRateEvents7d': highHeartRateEvents7d,
    if (lowHeartRateEvents7d > 0) 'lowHeartRateEvents7d': lowHeartRateEvents7d,
    if (irregularRhythmEvents7d > 0)
      'irregularRhythmEvents7d': irregularRhythmEvents7d,
    if (sleepApneaEvents7d > 0) 'sleepApneaEvents7d': sleepApneaEvents7d,
    if (hypertensionEvents30d > 0)
      'hypertensionEvents30d': hypertensionEvents30d,
    if (lowCardioFitnessEvents30d > 0)
      'lowCardioFitnessEvents30d': lowCardioFitnessEvents30d,
    if (audioExposureEvents7d > 0)
      'audioExposureEvents7d': audioExposureEvents7d,
    if (headphoneAudioExposureEvents7d > 0)
      'headphoneAudioExposureEvents7d': headphoneAudioExposureEvents7d,
    if (walkingSteadinessEvents30d > 0)
      'walkingSteadinessEvents30d': walkingSteadinessEvents30d,
    if (vitalsSevenDayTrend.isNotEmpty)
      'vitalsSevenDayTrend': vitalsSevenDayTrend
          .map((d) => d.toJson())
          .toList(),
  };

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is VitalsDashboard &&
          other.heartRate == heartRate &&
          other.heartRateTodayMin == heartRateTodayMin &&
          other.heartRateTodayMax == heartRateTodayMax &&
          other.heartRateTodayAvg == heartRateTodayAvg &&
          listEquals(other.heartRateSeries, heartRateSeries) &&
          other.restingHeartRateBpm == restingHeartRateBpm &&
          other.walkingHeartRateAvgBpm == walkingHeartRateAvgBpm &&
          other.heartRateRecoveryBpm == heartRateRecoveryBpm &&
          other.hrvSdnnMs == hrvSdnnMs &&
          other.oxygenSaturationPct == oxygenSaturationPct &&
          other.oxygenSaturationTodayMin == oxygenSaturationTodayMin &&
          other.oxygenSaturationTodayMax == oxygenSaturationTodayMax &&
          other.respiratoryRateBpm == respiratoryRateBpm &&
          other.respiratoryRateTodayMin == respiratoryRateTodayMin &&
          other.respiratoryRateTodayMax == respiratoryRateTodayMax &&
          other.wristTemperatureC == wristTemperatureC &&
          other.bodyTemperatureC == bodyTemperatureC &&
          other.basalBodyTemperatureC == basalBodyTemperatureC &&
          other.vo2Max == vo2Max &&
          other.bloodPressureSystolicMmHg == bloodPressureSystolicMmHg &&
          other.bloodPressureDiastolicMmHg == bloodPressureDiastolicMmHg &&
          other.bloodGlucoseMgDl == bloodGlucoseMgDl &&
          other.breathingDisturbances == breathingDisturbances &&
          other.environmentalAudioDb == environmentalAudioDb &&
          other.headphoneAudioDb == headphoneAudioDb &&
          other.environmentalSoundReductionDb ==
              environmentalSoundReductionDb &&
          other.bodyMassKg == bodyMassKg &&
          other.heightM == heightM &&
          other.bmi == bmi &&
          other.bodyFatPct == bodyFatPct &&
          other.leanBodyMassKg == leanBodyMassKg &&
          other.waistCircumferenceM == waistCircumferenceM &&
          other.highHeartRateEvents7d == highHeartRateEvents7d &&
          other.lowHeartRateEvents7d == lowHeartRateEvents7d &&
          other.irregularRhythmEvents7d == irregularRhythmEvents7d &&
          other.sleepApneaEvents7d == sleepApneaEvents7d &&
          other.hypertensionEvents30d == hypertensionEvents30d &&
          other.lowCardioFitnessEvents30d == lowCardioFitnessEvents30d &&
          other.audioExposureEvents7d == audioExposureEvents7d &&
          other.headphoneAudioExposureEvents7d ==
              headphoneAudioExposureEvents7d &&
          other.walkingSteadinessEvents30d == walkingSteadinessEvents30d &&
          listEquals(other.vitalsSevenDayTrend, vitalsSevenDayTrend);

  @override
  int get hashCode => Object.hashAll([
    heartRate,
    heartRateTodayMin,
    heartRateTodayMax,
    heartRateTodayAvg,
    Object.hashAll(heartRateSeries),
    restingHeartRateBpm,
    walkingHeartRateAvgBpm,
    heartRateRecoveryBpm,
    hrvSdnnMs,
    oxygenSaturationPct,
    oxygenSaturationTodayMin,
    oxygenSaturationTodayMax,
    respiratoryRateBpm,
    respiratoryRateTodayMin,
    respiratoryRateTodayMax,
    wristTemperatureC,
    bodyTemperatureC,
    basalBodyTemperatureC,
    vo2Max,
    bloodPressureSystolicMmHg,
    bloodPressureDiastolicMmHg,
    bloodGlucoseMgDl,
    breathingDisturbances,
    environmentalAudioDb,
    headphoneAudioDb,
    environmentalSoundReductionDb,
    bodyMassKg,
    heightM,
    bmi,
    bodyFatPct,
    leanBodyMassKg,
    waistCircumferenceM,
    highHeartRateEvents7d,
    lowHeartRateEvents7d,
    irregularRhythmEvents7d,
    sleepApneaEvents7d,
    hypertensionEvents30d,
    lowCardioFitnessEvents30d,
    audioExposureEvents7d,
    headphoneAudioExposureEvents7d,
    walkingSteadinessEvents30d,
    Object.hashAll(vitalsSevenDayTrend),
  ]);
}
