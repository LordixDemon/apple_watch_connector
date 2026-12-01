import 'timed_metric_point.dart';

/// Apple Watch Ultra & Performance telemetry (running biomechanics, cycling, diving, mobility).
final class PerformanceDashboard {
  final TimedMetricPoint? runningPowerW;
  final TimedMetricPoint? runningSpeedMps;
  final TimedMetricPoint? runningStrideLengthM;
  final TimedMetricPoint? runningVerticalOscillationCm;
  final TimedMetricPoint? runningGroundContactTimeMs;
  final TimedMetricPoint? cyclingPowerW;
  final TimedMetricPoint? cyclingSpeedMps;
  final TimedMetricPoint? cyclingCadenceRpm;
  final TimedMetricPoint? cyclingFtpW;
  final TimedMetricPoint? underwaterDepthM;
  final TimedMetricPoint? waterTemperatureC;
  final TimedMetricPoint? walkingSpeedMps;
  final TimedMetricPoint? walkingStepLengthM;
  final TimedMetricPoint? walkingDoubleSupportPct;
  final TimedMetricPoint? walkingAsymmetryPct;
  final TimedMetricPoint? walkingSteadinessPct;
  final TimedMetricPoint? sixMinuteWalkDistanceM;
  final TimedMetricPoint? afibBurdenPct;
  final TimedMetricPoint? workoutEffortScore;

  const PerformanceDashboard({
    this.runningPowerW,
    this.runningSpeedMps,
    this.runningStrideLengthM,
    this.runningVerticalOscillationCm,
    this.runningGroundContactTimeMs,
    this.cyclingPowerW,
    this.cyclingSpeedMps,
    this.cyclingCadenceRpm,
    this.cyclingFtpW,
    this.underwaterDepthM,
    this.waterTemperatureC,
    this.walkingSpeedMps,
    this.walkingStepLengthM,
    this.walkingDoubleSupportPct,
    this.walkingAsymmetryPct,
    this.walkingSteadinessPct,
    this.sixMinuteWalkDistanceM,
    this.afibBurdenPct,
    this.workoutEffortScore,
  });

  bool get hasAnyData =>
      runningPowerW != null ||
      runningSpeedMps != null ||
      runningStrideLengthM != null ||
      runningVerticalOscillationCm != null ||
      runningGroundContactTimeMs != null ||
      cyclingPowerW != null ||
      cyclingSpeedMps != null ||
      cyclingCadenceRpm != null ||
      cyclingFtpW != null ||
      underwaterDepthM != null ||
      waterTemperatureC != null ||
      walkingSpeedMps != null ||
      walkingStepLengthM != null ||
      walkingDoubleSupportPct != null ||
      walkingAsymmetryPct != null ||
      walkingSteadinessPct != null ||
      sixMinuteWalkDistanceM != null ||
      afibBurdenPct != null ||
      workoutEffortScore != null;

  static PerformanceDashboard fromMap(Object? raw) {
    if (raw is! Map) return const PerformanceDashboard();
    return PerformanceDashboard(
      runningPowerW: TimedMetricPoint.fromMap(raw['runningPowerW']),
      runningSpeedMps: TimedMetricPoint.fromMap(raw['runningSpeedMps']),
      runningStrideLengthM: TimedMetricPoint.fromMap(
        raw['runningStrideLengthM'],
      ),
      runningVerticalOscillationCm: TimedMetricPoint.fromMap(
        raw['runningVerticalOscillationCm'],
      ),
      runningGroundContactTimeMs: TimedMetricPoint.fromMap(
        raw['runningGroundContactTimeMs'],
      ),
      cyclingPowerW: TimedMetricPoint.fromMap(raw['cyclingPowerW']),
      cyclingSpeedMps: TimedMetricPoint.fromMap(raw['cyclingSpeedMps']),
      cyclingCadenceRpm: TimedMetricPoint.fromMap(raw['cyclingCadenceRpm']),
      cyclingFtpW: TimedMetricPoint.fromMap(raw['cyclingFtpW']),
      underwaterDepthM: TimedMetricPoint.fromMap(raw['underwaterDepthM']),
      waterTemperatureC: TimedMetricPoint.fromMap(raw['waterTemperatureC']),
      walkingSpeedMps: TimedMetricPoint.fromMap(raw['walkingSpeedMps']),
      walkingStepLengthM: TimedMetricPoint.fromMap(raw['walkingStepLengthM']),
      walkingDoubleSupportPct: TimedMetricPoint.fromMap(
        raw['walkingDoubleSupportPct'],
      ),
      walkingAsymmetryPct: TimedMetricPoint.fromMap(raw['walkingAsymmetryPct']),
      walkingSteadinessPct: TimedMetricPoint.fromMap(
        raw['walkingSteadinessPct'],
      ),
      sixMinuteWalkDistanceM: TimedMetricPoint.fromMap(
        raw['sixMinuteWalkDistanceM'],
      ),
      afibBurdenPct: TimedMetricPoint.fromMap(raw['afibBurdenPct']),
      workoutEffortScore: TimedMetricPoint.fromMap(raw['workoutEffortScore']),
    );
  }

  Map<String, dynamic> toJson() => {
    if (runningPowerW != null) 'runningPowerW': runningPowerW!.toJson(),
    if (runningSpeedMps != null) 'runningSpeedMps': runningSpeedMps!.toJson(),
    if (runningStrideLengthM != null)
      'runningStrideLengthM': runningStrideLengthM!.toJson(),
    if (runningVerticalOscillationCm != null)
      'runningVerticalOscillationCm': runningVerticalOscillationCm!.toJson(),
    if (runningGroundContactTimeMs != null)
      'runningGroundContactTimeMs': runningGroundContactTimeMs!.toJson(),
    if (cyclingPowerW != null) 'cyclingPowerW': cyclingPowerW!.toJson(),
    if (cyclingSpeedMps != null) 'cyclingSpeedMps': cyclingSpeedMps!.toJson(),
    if (cyclingCadenceRpm != null)
      'cyclingCadenceRpm': cyclingCadenceRpm!.toJson(),
    if (cyclingFtpW != null) 'cyclingFtpW': cyclingFtpW!.toJson(),
    if (underwaterDepthM != null)
      'underwaterDepthM': underwaterDepthM!.toJson(),
    if (waterTemperatureC != null)
      'waterTemperatureC': waterTemperatureC!.toJson(),
    if (walkingSpeedMps != null) 'walkingSpeedMps': walkingSpeedMps!.toJson(),
    if (walkingStepLengthM != null)
      'walkingStepLengthM': walkingStepLengthM!.toJson(),
    if (walkingDoubleSupportPct != null)
      'walkingDoubleSupportPct': walkingDoubleSupportPct!.toJson(),
    if (walkingAsymmetryPct != null)
      'walkingAsymmetryPct': walkingAsymmetryPct!.toJson(),
    if (walkingSteadinessPct != null)
      'walkingSteadinessPct': walkingSteadinessPct!.toJson(),
    if (sixMinuteWalkDistanceM != null)
      'sixMinuteWalkDistanceM': sixMinuteWalkDistanceM!.toJson(),
    if (afibBurdenPct != null) 'afibBurdenPct': afibBurdenPct!.toJson(),
    if (workoutEffortScore != null)
      'workoutEffortScore': workoutEffortScore!.toJson(),
  };

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is PerformanceDashboard &&
          other.runningPowerW == runningPowerW &&
          other.runningSpeedMps == runningSpeedMps &&
          other.runningStrideLengthM == runningStrideLengthM &&
          other.runningVerticalOscillationCm == runningVerticalOscillationCm &&
          other.runningGroundContactTimeMs == runningGroundContactTimeMs &&
          other.cyclingPowerW == cyclingPowerW &&
          other.cyclingSpeedMps == cyclingSpeedMps &&
          other.cyclingCadenceRpm == cyclingCadenceRpm &&
          other.cyclingFtpW == cyclingFtpW &&
          other.underwaterDepthM == underwaterDepthM &&
          other.waterTemperatureC == waterTemperatureC &&
          other.walkingSpeedMps == walkingSpeedMps &&
          other.walkingStepLengthM == walkingStepLengthM &&
          other.walkingDoubleSupportPct == walkingDoubleSupportPct &&
          other.walkingAsymmetryPct == walkingAsymmetryPct &&
          other.walkingSteadinessPct == walkingSteadinessPct &&
          other.sixMinuteWalkDistanceM == sixMinuteWalkDistanceM &&
          other.afibBurdenPct == afibBurdenPct &&
          other.workoutEffortScore == workoutEffortScore;

  @override
  int get hashCode => Object.hashAll([
    runningPowerW,
    runningSpeedMps,
    runningStrideLengthM,
    runningVerticalOscillationCm,
    runningGroundContactTimeMs,
    cyclingPowerW,
    cyclingSpeedMps,
    cyclingCadenceRpm,
    cyclingFtpW,
    underwaterDepthM,
    waterTemperatureC,
    walkingSpeedMps,
    walkingStepLengthM,
    walkingDoubleSupportPct,
    walkingAsymmetryPct,
    walkingSteadinessPct,
    sixMinuteWalkDistanceM,
    afibBurdenPct,
    workoutEffortScore,
  ]);
}
