import 'package:flutter/foundation.dart';
import 'health_json.dart';

/// One GPS trackpoint inside a decoded `HKWorkoutRoute` (`HDCodableLocationSeries`).
final class WorkoutRoutePoint {
  final int timestampMs;
  final double latitude;
  final double longitude;
  final double? altitudeMeters;

  const WorkoutRoutePoint({
    required this.timestampMs,
    required this.latitude,
    required this.longitude,
    this.altitudeMeters,
  });

  static WorkoutRoutePoint? fromJsonValue(Object? raw) {
    int? ts;
    double? lat;
    double? lon;
    double? alt;
    if (raw is List && raw.length >= 3) {
      ts = HealthJson.nonNegativeInt(raw[0]);
      lat = HealthJson.finiteDouble(raw[1]);
      lon = HealthJson.finiteDouble(raw[2]);
      alt = raw.length >= 4 ? HealthJson.finiteDouble(raw[3]) : null;
    } else if (raw is Map) {
      ts = HealthJson.nonNegativeInt(raw['timestampMs']);
      lat = HealthJson.finiteDouble(raw['latitude']);
      lon = HealthJson.finiteDouble(raw['longitude']);
      alt = HealthJson.finiteDouble(raw['altitudeMeters']);
    }
    if (ts == null ||
        lat == null ||
        lon == null ||
        lat.abs() > 90 ||
        lon.abs() > 180) {
      return null;
    }
    return WorkoutRoutePoint(
      timestampMs: ts,
      latitude: lat,
      longitude: lon,
      altitudeMeters: alt,
    );
  }

  Map<String, dynamic> toJson() => {
    'timestampMs': timestampMs,
    'latitude': latitude,
    'longitude': longitude,
    if (altitudeMeters != null) 'altitudeMeters': altitudeMeters,
  };

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WorkoutRoutePoint &&
          other.timestampMs == timestampMs &&
          other.latitude == latitude &&
          other.longitude == longitude &&
          other.altitudeMeters == altitudeMeters;

  @override
  int get hashCode =>
      Object.hash(timestampMs, latitude, longitude, altitudeMeters);
}

/// Simplified GPS route correlated to an outdoor workout.
final class WorkoutRoute {
  final int totalPoints;
  final double? elevationGainMeters;
  final double? minAltitudeMeters;
  final double? maxAltitudeMeters;
  final List<WorkoutRoutePoint> points;

  const WorkoutRoute({
    required this.totalPoints,
    this.elevationGainMeters,
    this.minAltitudeMeters,
    this.maxAltitudeMeters,
    required this.points,
  });

  static WorkoutRoute? fromMap(Object? raw) {
    if (raw is! Map) return null;
    final pts = HealthJson.boundedList(
      raw['points'],
      200,
      WorkoutRoutePoint.fromJsonValue,
    );
    if (pts.isEmpty) return null;
    return WorkoutRoute(
      totalPoints: HealthJson.nonNegativeInt(raw['totalPoints']) ?? pts.length,
      elevationGainMeters: HealthJson.nonNegativeDouble(
        raw['elevationGainMeters'],
      ),
      minAltitudeMeters: HealthJson.finiteDouble(raw['minAltitudeMeters']),
      maxAltitudeMeters: HealthJson.finiteDouble(raw['maxAltitudeMeters']),
      points: pts,
    );
  }

  Map<String, dynamic> toJson() => {
    'totalPoints': totalPoints,
    if (elevationGainMeters != null) 'elevationGainMeters': elevationGainMeters,
    if (minAltitudeMeters != null) 'minAltitudeMeters': minAltitudeMeters,
    if (maxAltitudeMeters != null) 'maxAltitudeMeters': maxAltitudeMeters,
    'points': points.map((p) => p.toJson()).toList(),
  };

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WorkoutRoute &&
          other.totalPoints == totalPoints &&
          other.elevationGainMeters == elevationGainMeters &&
          other.minAltitudeMeters == minAltitudeMeters &&
          other.maxAltitudeMeters == maxAltitudeMeters &&
          listEquals(other.points, points);

  @override
  int get hashCode => Object.hashAll([
    totalPoints,
    elevationGainMeters,
    minAltitudeMeters,
    maxAltitudeMeters,
    Object.hashAll(points),
  ]);
}

/// Decoded HealthKit workout (`HKWorkout`) with correlated Watch heart rate and GPS route.
final class WorkoutItem {
  final int? activityType;
  final String activityLabel;
  final int startMs;
  final int endMs;
  final double durationSeconds;
  final double? totalEnergyBurnedKcal;
  final double? totalBasalEnergyBurnedKcal;
  final double? totalDistanceMeters;
  final double? totalSwimmingStrokeCount;
  final double? totalFlightsClimbed;
  final double? avgHeartRateBpm;
  final double? maxHeartRateBpm;
  final WorkoutRoute? route;

  const WorkoutItem({
    this.activityType,
    required this.activityLabel,
    required this.startMs,
    required this.endMs,
    required this.durationSeconds,
    this.totalEnergyBurnedKcal,
    this.totalBasalEnergyBurnedKcal,
    this.totalDistanceMeters,
    this.totalSwimmingStrokeCount,
    this.totalFlightsClimbed,
    this.avgHeartRateBpm,
    this.maxHeartRateBpm,
    this.route,
  });

  static WorkoutItem? fromMap(Object? raw) {
    if (raw is! Map) return null;
    final start = HealthJson.nonNegativeInt(raw['startMs']);
    final end = HealthJson.nonNegativeInt(raw['endMs']);
    final duration = HealthJson.nonNegativeDouble(raw['durationSeconds']);
    if (start == null || end == null || end < start || duration == null) {
      return null;
    }
    final label = HealthJson.trimmedNonEmptyString(raw['activityLabel']);
    return WorkoutItem(
      activityType: HealthJson.nonNegativeInt(raw['activityType']),
      activityLabel: label ?? 'Workout',
      startMs: start,
      endMs: end,
      durationSeconds: duration,
      totalEnergyBurnedKcal: HealthJson.nonNegativeDouble(
        raw['totalEnergyBurnedKcal'],
      ),
      totalBasalEnergyBurnedKcal: HealthJson.nonNegativeDouble(
        raw['totalBasalEnergyBurnedKcal'],
      ),
      totalDistanceMeters: HealthJson.nonNegativeDouble(
        raw['totalDistanceMeters'],
      ),
      totalSwimmingStrokeCount: HealthJson.nonNegativeDouble(
        raw['totalSwimmingStrokeCount'],
      ),
      totalFlightsClimbed: HealthJson.nonNegativeDouble(
        raw['totalFlightsClimbed'],
      ),
      avgHeartRateBpm: HealthJson.positiveDouble(raw['avgHeartRateBpm']),
      maxHeartRateBpm: HealthJson.positiveDouble(raw['maxHeartRateBpm']),
      route: WorkoutRoute.fromMap(raw['route']),
    );
  }

  Map<String, dynamic> toJson() => {
    if (activityType != null) 'activityType': activityType,
    'activityLabel': activityLabel,
    'startMs': startMs,
    'endMs': endMs,
    'durationSeconds': durationSeconds,
    if (totalEnergyBurnedKcal != null)
      'totalEnergyBurnedKcal': totalEnergyBurnedKcal,
    if (totalBasalEnergyBurnedKcal != null)
      'totalBasalEnergyBurnedKcal': totalBasalEnergyBurnedKcal,
    if (totalDistanceMeters != null) 'totalDistanceMeters': totalDistanceMeters,
    if (totalSwimmingStrokeCount != null)
      'totalSwimmingStrokeCount': totalSwimmingStrokeCount,
    if (totalFlightsClimbed != null) 'totalFlightsClimbed': totalFlightsClimbed,
    if (avgHeartRateBpm != null) 'avgHeartRateBpm': avgHeartRateBpm,
    if (maxHeartRateBpm != null) 'maxHeartRateBpm': maxHeartRateBpm,
    if (route != null) 'route': route!.toJson(),
  };

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WorkoutItem &&
          other.activityType == activityType &&
          other.activityLabel == activityLabel &&
          other.startMs == startMs &&
          other.endMs == endMs &&
          other.durationSeconds == durationSeconds &&
          other.totalEnergyBurnedKcal == totalEnergyBurnedKcal &&
          other.totalBasalEnergyBurnedKcal == totalBasalEnergyBurnedKcal &&
          other.totalDistanceMeters == totalDistanceMeters &&
          other.totalSwimmingStrokeCount == totalSwimmingStrokeCount &&
          other.totalFlightsClimbed == totalFlightsClimbed &&
          other.avgHeartRateBpm == avgHeartRateBpm &&
          other.maxHeartRateBpm == maxHeartRateBpm &&
          other.route == route;

  @override
  int get hashCode => Object.hash(
    activityType,
    activityLabel,
    startMs,
    endMs,
    durationSeconds,
    totalEnergyBurnedKcal,
    totalBasalEnergyBurnedKcal,
    totalDistanceMeters,
    totalSwimmingStrokeCount,
    totalFlightsClimbed,
    avgHeartRateBpm,
    maxHeartRateBpm,
    route,
  );
}
