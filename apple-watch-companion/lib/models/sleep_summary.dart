import 'health/health_json.dart';

/// Observed Watch sleep stage breakdown decoded from HealthKit entity 63.
///
/// Follows Apple's `HKCategoryValueSleepAnalysis` enum (`0=InBed`,
/// `1=AsleepUnspecified`, `2=Awake`, `3=Core`, `4=Deep`, `5=REM`) after UUID
/// deduplication, tombstone retirement, and minute-grid prevailing-stage
/// masking. `inBedMinutes` stays nullable when the Watch did not publish
/// `InBed` rows for the session.
final class SleepSummary {
  final int observedAtMs;
  final int sessionStartMs;
  final int sessionEndMs;
  final int asleepMinutes;
  final int awakeMinutes;
  final int coreMinutes;
  final int deepMinutes;
  final int remMinutes;
  final int unspecifiedMinutes;
  final int? inBedMinutes;
  final int windowMinutes;
  final int maskedUnionMinutes;
  final int uncoveredMinutes;
  final int overlapMinutes;
  final int sleepDayBoundaryHour;
  final String? wakeDate;
  final String? boundaryStartDate;

  const SleepSummary({
    required this.observedAtMs,
    required this.sessionStartMs,
    required this.sessionEndMs,
    required this.asleepMinutes,
    required this.awakeMinutes,
    required this.coreMinutes,
    required this.deepMinutes,
    required this.remMinutes,
    required this.unspecifiedMinutes,
    this.inBedMinutes,
    required this.windowMinutes,
    required this.maskedUnionMinutes,
    required this.uncoveredMinutes,
    required this.overlapMinutes,
    this.sleepDayBoundaryHour = 18,
    this.wakeDate,
    this.boundaryStartDate,
  });

  bool get inBedPresent => inBedMinutes != null;

  static SleepSummary? fromBridge(Map data) {
    if (data['connected'] != true || data['sleepPresent'] != true) return null;
    final observedAt = HealthJson.nonNegativeInt(data['sleepObservedAt']);
    final startMs = HealthJson.nonNegativeInt(data['sleepSessionStartMs']);
    final endMs = HealthJson.nonNegativeInt(data['sleepSessionEndMs']);
    final asleep = HealthJson.nonNegativeInt(data['sleepAsleepMinutes']);
    final awake = HealthJson.nonNegativeInt(data['sleepAwakeMinutes']);
    final core = HealthJson.nonNegativeInt(data['sleepCoreMinutes']);
    final deep = HealthJson.nonNegativeInt(data['sleepDeepMinutes']);
    final rem = HealthJson.nonNegativeInt(data['sleepRemMinutes']);
    final unspecified =
        HealthJson.nonNegativeInt(data['sleepUnspecifiedMinutes']) ?? 0;
    final window = HealthJson.nonNegativeInt(data['sleepWindowMinutes']);
    final maskedUnion = HealthJson.nonNegativeInt(
      data['sleepMaskedUnionMinutes'],
    );
    final uncovered =
        HealthJson.nonNegativeInt(data['sleepWindowUncoveredMinutes']) ?? 0;
    final overlap =
        HealthJson.nonNegativeInt(data['sleepStageOverlapMinutes']) ?? 0;
    final boundaryHour =
        HealthJson.nonNegativeInt(data['sleepDayBoundaryHour']) ?? 18;
    if (observedAt == null ||
        startMs == null ||
        endMs == null ||
        endMs < startMs ||
        asleep == null ||
        awake == null ||
        core == null ||
        deep == null ||
        rem == null ||
        window == null ||
        maskedUnion == null) {
      return null;
    }
    final inBedPresent = data['sleepInBedPresent'] == true;
    final inBed = inBedPresent
        ? HealthJson.nonNegativeInt(data['sleepInBedMinutes'])
        : null;
    return SleepSummary(
      observedAtMs: observedAt,
      sessionStartMs: startMs,
      sessionEndMs: endMs,
      asleepMinutes: asleep,
      awakeMinutes: awake,
      coreMinutes: core,
      deepMinutes: deep,
      remMinutes: rem,
      unspecifiedMinutes: unspecified,
      inBedMinutes: inBed,
      windowMinutes: window,
      maskedUnionMinutes: maskedUnion,
      uncoveredMinutes: uncovered,
      overlapMinutes: overlap,
      sleepDayBoundaryHour: boundaryHour,
      wakeDate: HealthJson.optionalString(data['sleepWakeDate']),
      boundaryStartDate: HealthJson.optionalString(
        data['sleepBoundaryStartDate'],
      ),
    );
  }

  @override
  bool operator ==(Object other) =>
      other is SleepSummary &&
      other.observedAtMs == observedAtMs &&
      other.sessionStartMs == sessionStartMs &&
      other.sessionEndMs == sessionEndMs &&
      other.asleepMinutes == asleepMinutes &&
      other.awakeMinutes == awakeMinutes &&
      other.coreMinutes == coreMinutes &&
      other.deepMinutes == deepMinutes &&
      other.remMinutes == remMinutes &&
      other.unspecifiedMinutes == unspecifiedMinutes &&
      other.inBedMinutes == inBedMinutes &&
      other.windowMinutes == windowMinutes &&
      other.maskedUnionMinutes == maskedUnionMinutes &&
      other.uncoveredMinutes == uncoveredMinutes &&
      other.overlapMinutes == overlapMinutes &&
      other.sleepDayBoundaryHour == sleepDayBoundaryHour &&
      other.wakeDate == wakeDate &&
      other.boundaryStartDate == boundaryStartDate;

  @override
  int get hashCode => Object.hash(
    observedAtMs,
    sessionStartMs,
    sessionEndMs,
    asleepMinutes,
    awakeMinutes,
    coreMinutes,
    deepMinutes,
    remMinutes,
    unspecifiedMinutes,
    inBedMinutes,
    windowMinutes,
    maskedUnionMinutes,
    uncoveredMinutes,
    overlapMinutes,
    sleepDayBoundaryHour,
    wakeDate,
    boundaryStartDate,
  );
}
