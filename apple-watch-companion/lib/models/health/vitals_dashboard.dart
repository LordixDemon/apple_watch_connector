import 'package:flutter/foundation.dart';
import 'health_json.dart';
import 'timed_metric_point.dart';

/// Observed physiological vitals, intraday heart-rate series, body metrics, and 7-day alerts.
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
  final TimedMetricPoint? vo2Max;
  final TimedMetricPoint? bloodPressureSystolicMmHg;
  final TimedMetricPoint? bloodPressureDiastolicMmHg;
  final TimedMetricPoint? breathingDisturbances;
  final TimedMetricPoint? environmentalAudioDb;
  final TimedMetricPoint? headphoneAudioDb;
  final TimedMetricPoint? bodyMassKg;
  final TimedMetricPoint? heightM;
  final TimedMetricPoint? bmi;
  final TimedMetricPoint? bodyFatPct;
  final TimedMetricPoint? leanBodyMassKg;
  final int highHeartRateEvents7d;
  final int lowHeartRateEvents7d;
  final int irregularRhythmEvents7d;
  final int sleepApneaEvents7d;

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
    this.vo2Max,
    this.bloodPressureSystolicMmHg,
    this.bloodPressureDiastolicMmHg,
    this.breathingDisturbances,
    this.environmentalAudioDb,
    this.headphoneAudioDb,
    this.bodyMassKg,
    this.heightM,
    this.bmi,
    this.bodyFatPct,
    this.leanBodyMassKg,
    this.highHeartRateEvents7d = 0,
    this.lowHeartRateEvents7d = 0,
    this.irregularRhythmEvents7d = 0,
    this.sleepApneaEvents7d = 0,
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
      vo2Max != null ||
      bloodPressureSystolicMmHg != null ||
      bloodPressureDiastolicMmHg != null ||
      breathingDisturbances != null ||
      environmentalAudioDb != null ||
      headphoneAudioDb != null ||
      bodyMassKg != null ||
      heightM != null ||
      bmi != null ||
      bodyFatPct != null ||
      leanBodyMassKg != null ||
      hasAlerts;

  bool get hasAlerts =>
      highHeartRateEvents7d > 0 ||
      lowHeartRateEvents7d > 0 ||
      irregularRhythmEvents7d > 0 ||
      sleepApneaEvents7d > 0;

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
      vo2Max: TimedMetricPoint.fromMap(raw['vo2Max']),
      bloodPressureSystolicMmHg: TimedMetricPoint.fromMap(
        raw['bloodPressureSystolicMmHg'],
      ),
      bloodPressureDiastolicMmHg: TimedMetricPoint.fromMap(
        raw['bloodPressureDiastolicMmHg'],
      ),
      breathingDisturbances: TimedMetricPoint.fromMap(
        raw['breathingDisturbances'],
      ),
      environmentalAudioDb: TimedMetricPoint.fromMap(
        raw['environmentalAudioDb'],
      ),
      headphoneAudioDb: TimedMetricPoint.fromMap(raw['headphoneAudioDb']),
      bodyMassKg: TimedMetricPoint.fromMap(raw['bodyMassKg']),
      heightM: TimedMetricPoint.fromMap(raw['heightM']),
      bmi: TimedMetricPoint.fromMap(raw['bmi']),
      bodyFatPct: TimedMetricPoint.fromMap(raw['bodyFatPct']),
      leanBodyMassKg: TimedMetricPoint.fromMap(raw['leanBodyMassKg']),
      highHeartRateEvents7d:
          HealthJson.nonNegativeInt(raw['highHeartRateEvents7d']) ?? 0,
      lowHeartRateEvents7d:
          HealthJson.nonNegativeInt(raw['lowHeartRateEvents7d']) ?? 0,
      irregularRhythmEvents7d:
          HealthJson.nonNegativeInt(raw['irregularRhythmEvents7d']) ?? 0,
      sleepApneaEvents7d:
          HealthJson.nonNegativeInt(raw['sleepApneaEvents7d']) ?? 0,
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
    if (vo2Max != null) 'vo2Max': vo2Max!.toJson(),
    if (bloodPressureSystolicMmHg != null)
      'bloodPressureSystolicMmHg': bloodPressureSystolicMmHg!.toJson(),
    if (bloodPressureDiastolicMmHg != null)
      'bloodPressureDiastolicMmHg': bloodPressureDiastolicMmHg!.toJson(),
    if (breathingDisturbances != null)
      'breathingDisturbances': breathingDisturbances!.toJson(),
    if (environmentalAudioDb != null)
      'environmentalAudioDb': environmentalAudioDb!.toJson(),
    if (headphoneAudioDb != null)
      'headphoneAudioDb': headphoneAudioDb!.toJson(),
    if (bodyMassKg != null) 'bodyMassKg': bodyMassKg!.toJson(),
    if (heightM != null) 'heightM': heightM!.toJson(),
    if (bmi != null) 'bmi': bmi!.toJson(),
    if (bodyFatPct != null) 'bodyFatPct': bodyFatPct!.toJson(),
    if (leanBodyMassKg != null) 'leanBodyMassKg': leanBodyMassKg!.toJson(),
    if (highHeartRateEvents7d > 0)
      'highHeartRateEvents7d': highHeartRateEvents7d,
    if (lowHeartRateEvents7d > 0) 'lowHeartRateEvents7d': lowHeartRateEvents7d,
    if (irregularRhythmEvents7d > 0)
      'irregularRhythmEvents7d': irregularRhythmEvents7d,
    if (sleepApneaEvents7d > 0) 'sleepApneaEvents7d': sleepApneaEvents7d,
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
          other.vo2Max == vo2Max &&
          other.bloodPressureSystolicMmHg == bloodPressureSystolicMmHg &&
          other.bloodPressureDiastolicMmHg == bloodPressureDiastolicMmHg &&
          other.breathingDisturbances == breathingDisturbances &&
          other.environmentalAudioDb == environmentalAudioDb &&
          other.headphoneAudioDb == headphoneAudioDb &&
          other.bodyMassKg == bodyMassKg &&
          other.heightM == heightM &&
          other.bmi == bmi &&
          other.bodyFatPct == bodyFatPct &&
          other.leanBodyMassKg == leanBodyMassKg &&
          other.highHeartRateEvents7d == highHeartRateEvents7d &&
          other.lowHeartRateEvents7d == lowHeartRateEvents7d &&
          other.irregularRhythmEvents7d == irregularRhythmEvents7d &&
          other.sleepApneaEvents7d == sleepApneaEvents7d;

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
    vo2Max,
    bloodPressureSystolicMmHg,
    bloodPressureDiastolicMmHg,
    breathingDisturbances,
    environmentalAudioDb,
    headphoneAudioDb,
    bodyMassKg,
    heightM,
    bmi,
    bodyFatPct,
    leanBodyMassKg,
    highHeartRateEvents7d,
    lowHeartRateEvents7d,
    irregularRhythmEvents7d,
    sleepApneaEvents7d,
  ]);
}
