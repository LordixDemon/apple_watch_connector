import 'dart:convert';
import 'package:flutter/foundation.dart';
import 'health/activity_dashboard.dart';
import 'health/ecg_record.dart';
import 'health/health_json.dart';
import 'health/performance_dashboard.dart';
import 'health/sleep_timeline_segment.dart';
import 'health/vitals_dashboard.dart';
import 'health/wellness_dashboard.dart';
import 'health/workout_models.dart';
import 'sleep_summary.dart';

export 'health/activity_dashboard.dart';
export 'health/ecg_record.dart';
export 'health/live_heart_rate_state.dart';
export 'health/performance_dashboard.dart';
export 'health/sleep_timeline_segment.dart';
export 'health/timed_metric_point.dart';
export 'health/vitals_dashboard.dart';
export 'health/wellness_dashboard.dart';
export 'health/workout_models.dart';

/// Complete, unified Health dashboard model shared by Android and Desktop (Linux/Windows).
final class HealthDashboard {
  static const int maxJsonChars = 131072;

  final int schemaVersion;
  final int generatedAtMs;
  final bool live;
  final String? timeZone;
  final String? peerBuild;
  final String? product;
  final int quantityCount;
  final int categoryCount;
  final int workoutCount;
  final int retiredCount;
  final int tombstoneCount;
  final ActivityDashboard activity;
  final VitalsDashboard vitals;
  final PerformanceDashboard performance;
  final WellnessDashboard wellness;
  final SleepSummary? sleep;
  final List<SleepTimelineSegment> sleepSegments;
  final List<DailySleepPoint> sleepSevenDayTrend;
  final List<EcgRecord> ecgRecords;
  final List<WorkoutItem> workouts;

  const HealthDashboard({
    this.schemaVersion = 2,
    required this.generatedAtMs,
    required this.live,
    this.timeZone,
    this.peerBuild,
    this.product,
    this.quantityCount = 0,
    this.categoryCount = 0,
    this.workoutCount = 0,
    this.retiredCount = 0,
    this.tombstoneCount = 0,
    this.activity = const ActivityDashboard(),
    this.vitals = const VitalsDashboard(),
    this.performance = const PerformanceDashboard(),
    this.wellness = const WellnessDashboard(),
    this.sleep,
    this.sleepSegments = const [],
    this.sleepSevenDayTrend = const [],
    this.ecgRecords = const [],
    this.workouts = const [],
  });

  bool get hasAnyData =>
      activity.hasAnyData ||
      vitals.hasAnyData ||
      performance.hasAnyData ||
      wellness.hasAnyData ||
      sleep != null ||
      sleepSevenDayTrend.isNotEmpty ||
      ecgRecords.isNotEmpty ||
      workouts.isNotEmpty;

  static HealthDashboard? fromBridge(Map data) {
    // Path 1: Android Binder (JSON string emitted when connected & observed).
    if (data['connected'] == true &&
        data['healthPresent'] == true &&
        data['healthDashboardJson'] is String) {
      final rawJson = data['healthDashboardJson'] as String;
      if (rawJson.isEmpty || rawJson.length > maxJsonChars) return null;
      try {
        final decoded = jsonDecode(rawJson);
        if (decoded is Map) {
          return _decodeDashboardMap(
            decoded,
            live: true,
            observedAtFallbackMs: HealthJson.nonNegativeInt(
              data['healthObservedAt'],
            ),
            product: HealthJson.optionalString(data['productType']),
          );
        }
      } catch (_) {
        return null;
      }
    }

    // Path 2: Desktop Rust snapshot['health'] (live or cached for active pair).
    final desktopHealth = data['health'];
    if (desktopHealth is Map && data['hasPair'] == true) {
      final dashboardMap = desktopHealth['dashboard'];
      if (dashboardMap is Map) {
        final live = data['connected'] == true && desktopHealth['live'] == true;
        return _decodeDashboardMap(
          dashboardMap,
          live: live,
          observedAtFallbackMs: HealthJson.nonNegativeInt(
            desktopHealth['updatedAtMs'],
          ),
          product:
              HealthJson.optionalString(desktopHealth['product']) ??
              HealthJson.optionalString(data['productType']),
        );
      }
    }
    return null;
  }

  /// Encodes a pair-scoped local offline cache envelope for [SettingsStorage].
  static String? encodeCacheEnvelope({
    required String pairId,
    required String rawDashboardJson,
    int? observedAtMs,
    String? productType,
  }) {
    if (pairId.isEmpty ||
        rawDashboardJson.isEmpty ||
        rawDashboardJson.length > maxJsonChars) {
      return null;
    }
    return jsonEncode({
      'v': 1,
      'pairId': pairId,
      'observedAtMs': observedAtMs ?? 0,
      'productType': productType,
      'dashboardJson': rawDashboardJson,
    });
  }

  /// Decodes a pair-scoped offline cache envelope with `live: false`.
  static ({String pairId, HealthDashboard dashboard})? decodeCacheEnvelope(
    String? encoded,
  ) {
    if (encoded == null || encoded.isEmpty) return null;
    try {
      final env = jsonDecode(encoded);
      if (env is! Map || env['v'] != 1) return null;
      final pairId = env['pairId'];
      final rawJson = env['dashboardJson'];
      if (pairId is! String ||
          pairId.isEmpty ||
          rawJson is! String ||
          rawJson.isEmpty ||
          rawJson.length > maxJsonChars) {
        return null;
      }
      final decoded = jsonDecode(rawJson);
      if (decoded is! Map) return null;
      final dashboard = _decodeDashboardMap(
        decoded,
        live: false,
        observedAtFallbackMs: HealthJson.nonNegativeInt(env['observedAtMs']),
        product: HealthJson.optionalString(env['productType']),
      );
      if (dashboard == null) return null;
      return (pairId: pairId, dashboard: dashboard);
    } catch (_) {
      return null;
    }
  }

  static HealthDashboard? _decodeDashboardMap(
    Map map, {
    required bool live,
    int? observedAtFallbackMs,
    String? product,
  }) {
    final schemaVersion = HealthJson.nonNegativeInt(map['schemaVersion']) ?? 2;
    final generatedAtMs =
        HealthJson.nonNegativeInt(map['generatedAtMs']) ??
        observedAtFallbackMs ??
        0;
    final counts = map['counts'] is Map ? map['counts'] as Map : const {};
    final activity = ActivityDashboard.fromMap(map['activity']);
    final vitals = VitalsDashboard.fromMap(map['vitals']);
    final performance = PerformanceDashboard.fromMap(map['performance']);
    final wellness = WellnessDashboard.fromMap(map['wellness']);
    final sleepMap = map['sleep'] is Map ? map['sleep'] as Map : null;
    final sleep = _decodeSleep(sleepMap, generatedAtMs);
    final segments = _decodeSleepSegments(sleepMap);
    final sleepSevenDayTrend = HealthJson.boundedList(
      map['sleepSevenDayTrend'] ?? sleepMap?['sevenDayTrend'],
      14,
      DailySleepPoint.fromMap,
    );
    final ecgRecords = HealthJson.boundedList(map['ecg'], 20, EcgRecord.fromMap);
    final workouts = HealthJson.boundedList(
      map['workouts'],
      50,
      WorkoutItem.fromMap,
    );

    final dashboard = HealthDashboard(
      schemaVersion: schemaVersion,
      generatedAtMs: generatedAtMs,
      live: live,
      timeZone: HealthJson.optionalString(map['timeZone']),
      peerBuild: HealthJson.optionalString(map['peerBuild']),
      product: product,
      quantityCount: HealthJson.nonNegativeInt(counts['quantity']) ?? 0,
      categoryCount: HealthJson.nonNegativeInt(counts['category']) ?? 0,
      workoutCount:
          HealthJson.nonNegativeInt(counts['workouts']) ?? workouts.length,
      retiredCount: HealthJson.nonNegativeInt(counts['retired']) ?? 0,
      tombstoneCount: HealthJson.nonNegativeInt(counts['tombstones']) ?? 0,
      activity: activity,
      vitals: vitals,
      performance: performance,
      wellness: wellness,
      sleep: sleep,
      sleepSegments: segments,
      sleepSevenDayTrend: sleepSevenDayTrend,
      ecgRecords: ecgRecords,
      workouts: workouts,
    );
    return dashboard.hasAnyData ? dashboard : null;
  }

  static SleepSummary? _decodeSleep(Map? raw, int observedAtMs) {
    if (raw == null || raw['present'] != true) return null;
    return SleepSummary.fromBridge({
      'connected': true,
      'sleepPresent': true,
      'sleepObservedAt': observedAtMs,
      'sleepSessionStartMs': raw['sessionStartMs'],
      'sleepSessionEndMs': raw['sessionEndMs'],
      'sleepAsleepMinutes': raw['asleepMinutes'],
      'sleepAwakeMinutes': raw['awakeMinutes'],
      'sleepCoreMinutes': raw['coreMinutes'],
      'sleepDeepMinutes': raw['deepMinutes'],
      'sleepRemMinutes': raw['remMinutes'],
      'sleepUnspecifiedMinutes':
          raw['asleepUnspecifiedMinutes'] ?? raw['unspecifiedMinutes'] ?? 0,
      'sleepInBedPresent': raw['inBedPresent'] == true,
      if (raw['inBedMinutes'] != null) 'sleepInBedMinutes': raw['inBedMinutes'],
      'sleepWindowMinutes': raw['windowMinutes'],
      'sleepMaskedUnionMinutes': raw['maskedUnionMinutes'],
      'sleepWindowUncoveredMinutes': raw['uncoveredMinutes'] ?? 0,
      'sleepStageOverlapMinutes': raw['overlapMinutes'] ?? 0,
      'sleepDayBoundaryHour': raw['sleepDayBoundaryHour'] ?? 18,
      if (raw['wakeDateIso'] is String) 'sleepWakeDate': raw['wakeDateIso'],
      if (raw['boundaryStartDateIso'] is String)
        'sleepBoundaryStartDate': raw['boundaryStartDateIso'],
    });
  }

  static List<SleepTimelineSegment> _decodeSleepSegments(Map? raw) {
    if (raw == null || raw['present'] != true) return const [];
    return HealthJson.boundedList(
      raw['segments'],
      256,
      SleepTimelineSegment.fromMap,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is HealthDashboard &&
          other.schemaVersion == schemaVersion &&
          other.generatedAtMs == generatedAtMs &&
          other.live == live &&
          other.timeZone == timeZone &&
          other.peerBuild == peerBuild &&
          other.product == product &&
          other.quantityCount == quantityCount &&
          other.categoryCount == categoryCount &&
          other.workoutCount == workoutCount &&
          other.retiredCount == retiredCount &&
          other.tombstoneCount == tombstoneCount &&
          other.activity == activity &&
          other.vitals == vitals &&
          other.performance == performance &&
          other.wellness == wellness &&
          other.sleep == sleep &&
          listEquals(other.sleepSegments, sleepSegments) &&
          listEquals(other.sleepSevenDayTrend, sleepSevenDayTrend) &&
          listEquals(other.ecgRecords, ecgRecords) &&
          listEquals(other.workouts, workouts);

  @override
  int get hashCode => Object.hashAll([
    schemaVersion,
    generatedAtMs,
    live,
    timeZone,
    peerBuild,
    product,
    quantityCount,
    categoryCount,
    workoutCount,
    retiredCount,
    tombstoneCount,
    activity,
    vitals,
    performance,
    wellness,
    sleep,
    Object.hashAll(sleepSegments),
    Object.hashAll(sleepSevenDayTrend),
    Object.hashAll(ecgRecords),
    Object.hashAll(workouts),
  ]);
}
