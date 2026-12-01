import 'health_json.dart';

/// Timestamped HealthKit measurement point (epoch millis + normalized value).
final class TimedMetricPoint {
  final int timestampMs;
  final double value;

  const TimedMetricPoint({required this.timestampMs, required this.value});

  static TimedMetricPoint? fromMap(Object? raw) {
    if (raw is! Map) return null;
    final ts = HealthJson.nonNegativeInt(raw['tsMs']);
    final v = HealthJson.finiteDouble(raw['v']);
    if (ts == null || v == null) return null;
    return TimedMetricPoint(timestampMs: ts, value: v);
  }

  Map<String, dynamic> toJson() => {'timestampMs': timestampMs, 'value': value};

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is TimedMetricPoint &&
          other.timestampMs == timestampMs &&
          other.value == value;

  @override
  int get hashCode => Object.hash(timestampMs, value);
}
