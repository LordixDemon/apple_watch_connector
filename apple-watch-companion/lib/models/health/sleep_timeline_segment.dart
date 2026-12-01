import 'health_json.dart';

/// Merged contiguous sleep stage span for hypnogram rendering.
/// Stage codes: 1=Unspecified, 2=Awake, 3=Core, 4=Deep, 5=REM.
final class SleepTimelineSegment {
  final int stageCode;
  final int startMs;
  final int endMs;

  const SleepTimelineSegment({
    required this.stageCode,
    required this.startMs,
    required this.endMs,
  });

  static SleepTimelineSegment? fromMap(Object? raw) {
    if (raw is! Map) return null;
    final stage = HealthJson.nonNegativeInt(raw['stage']);
    final start = HealthJson.nonNegativeInt(raw['startMs']);
    final end = HealthJson.nonNegativeInt(raw['endMs']);
    if (stage == null ||
        stage < 1 ||
        stage > 5 ||
        start == null ||
        end == null ||
        end <= start) {
      return null;
    }
    return SleepTimelineSegment(stageCode: stage, startMs: start, endMs: end);
  }

  Map<String, dynamic> toJson() => {
    'stage': stageCode,
    'startMs': startMs,
    'endMs': endMs,
  };

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is SleepTimelineSegment &&
          other.stageCode == stageCode &&
          other.startMs == startMs &&
          other.endMs == endMs;

  @override
  int get hashCode => Object.hash(stageCode, startMs, endMs);
}
