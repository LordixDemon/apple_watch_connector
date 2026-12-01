import 'dart:convert';
import 'dart:io';
import 'package:file_selector/file_selector.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import '../models/health_dashboard.dart';

/// Privacy-safe local export of observed Health dashboard data (JSON, CSV, GPX).
/// Never exports raw sample UUIDs, pairing secrets, or Bluetooth addresses.
final class HealthExportService {
  HealthExportService._();

  static const MethodChannel _androidFilesChannel = MethodChannel(
    'dev.applewatchandroid.companion/face_files',
  );

  static String toJsonString(HealthDashboard dashboard, {DateTime? exportedAt}) {
    final now = (exportedAt ?? DateTime.now()).toUtc();
    final payload = <String, dynamic>{
      'schemaVersion': dashboard.schemaVersion,
      'exportedAtUtc': now.toIso8601String(),
      'generatedAtUtc': _utcIso(dashboard.generatedAtMs),
      'live': dashboard.live,
      if (dashboard.timeZone != null) 'timeZone': dashboard.timeZone,
      if (dashboard.peerBuild != null) 'peerBuild': dashboard.peerBuild,
      if (dashboard.product != null) 'product': dashboard.product,
      'counts': {
        'quantity': dashboard.quantityCount,
        'category': dashboard.categoryCount,
        'workouts': dashboard.workoutCount,
        'retired': dashboard.retiredCount,
        'tombstones': dashboard.tombstoneCount,
      },
      'activity': dashboard.activity.toJson(),
      'vitals': dashboard.vitals.toJson(),
      if (dashboard.performance.hasAnyData)
        'performance': dashboard.performance.toJson(),
      if (dashboard.sleep case final sleep?)
        'sleep': {
          'sessionStartUtc': _utcIso(sleep.sessionStartMs),
          'sessionEndUtc': _utcIso(sleep.sessionEndMs),
          'asleepMinutes': sleep.asleepMinutes,
          'awakeMinutes': sleep.awakeMinutes,
          'coreMinutes': sleep.coreMinutes,
          'deepMinutes': sleep.deepMinutes,
          'remMinutes': sleep.remMinutes,
          'unspecifiedMinutes': sleep.unspecifiedMinutes,
          if (sleep.inBedMinutes != null) 'inBedMinutes': sleep.inBedMinutes,
          'windowMinutes': sleep.windowMinutes,
          'maskedUnionMinutes': sleep.maskedUnionMinutes,
          'uncoveredMinutes': sleep.uncoveredMinutes,
          'overlapMinutes': sleep.overlapMinutes,
          if (sleep.wakeDate != null) 'wakeDate': sleep.wakeDate,
          if (dashboard.sleepSegments.isNotEmpty)
            'segments': dashboard.sleepSegments
                .map(
                  (seg) => {
                    'stage': _sleepStageLabel(seg.stageCode),
                    'startUtc': _utcIso(seg.startMs),
                    'endUtc': _utcIso(seg.endMs),
                  },
                )
                .toList(),
        },
      if (dashboard.ecgRecords.isNotEmpty)
        'ecg': dashboard.ecgRecords
            .map(
              (e) => {
                ...e.toJson(),
                'startUtc': _utcIso(e.startMs),
                'endUtc': _utcIso(e.endMs),
              },
            )
            .toList(),
      'workouts': dashboard.workouts
          .map(
            (w) => {
              ...w.toJson(),
              'startUtc': _utcIso(w.startMs),
              'endUtc': _utcIso(w.endMs),
            },
          )
          .toList(),
    };
    return const JsonEncoder.withIndent('  ').convert(payload);
  }

  static String toCsvString(HealthDashboard dashboard) {
    final buf = StringBuffer();
    buf.writeln('category,metric,timestamp_utc,value,unit,extra');

    void addRow(
      String category,
      String metric,
      String tsUtc,
      String value,
      String unit, [
      String extra = '',
    ]) {
      buf.writeln(
        [category, metric, tsUtc, value, unit, extra].map(_csvEscape).join(','),
      );
    }

    final genTs = _utcIso(dashboard.generatedAtMs);
    final a = dashboard.activity;
    final dayExtra = a.dateIso ?? '';
    if (a.activeEnergyKcal != null) {
      addRow('activity', 'active_energy', genTs, _num(a.activeEnergyKcal!), 'kcal', dayExtra);
    }
    if (a.basalEnergyKcal != null) {
      addRow('activity', 'basal_energy', genTs, _num(a.basalEnergyKcal!), 'kcal', dayExtra);
    }
    if (a.exerciseMinutes != null) {
      addRow('activity', 'exercise_time', genTs, _num(a.exerciseMinutes!), 'min', dayExtra);
    }
    if (a.standHours != null) {
      addRow('activity', 'stand_hours', genTs, '${a.standHours}', 'hr', dayExtra);
    }
    if (a.steps != null) {
      addRow('activity', 'steps', genTs, _num(a.steps!), 'count', dayExtra);
    }
    if (a.distanceWalkingRunningMeters != null) {
      addRow('activity', 'distance_walking_running', genTs, _num(a.distanceWalkingRunningMeters!), 'm', dayExtra);
    }
    if (a.flightsClimbed != null) {
      addRow('activity', 'flights_climbed', genTs, _num(a.flightsClimbed!), 'count', dayExtra);
    }
    if (a.timeInDaylightMinutes != null) {
      addRow('activity', 'time_in_daylight', genTs, _num(a.timeInDaylightMinutes!), 'min', dayExtra);
    }
    if (a.mindfulMinutes != null) {
      addRow('activity', 'mindful_minutes', genTs, _num(a.mindfulMinutes!), 'min', dayExtra);
    }
    if (a.activeEnergyGoalKcal != null) {
      addRow('goal', 'active_energy_goal', genTs, _num(a.activeEnergyGoalKcal!), 'kcal', '');
    }
    if (a.exerciseGoalMinutes != null) {
      addRow('goal', 'exercise_goal', genTs, _num(a.exerciseGoalMinutes!), 'min', '');
    }
    if (a.standHourGoal != null) {
      addRow('goal', 'stand_hour_goal', genTs, '${a.standHourGoal}', 'hr', '');
    }
    for (final d in a.sevenDayTrend) {
      addRow(
        'activity_7d',
        'daily_summary',
        d.dateIso,
        _num(d.steps),
        'steps',
        'active_kcal=${_num(d.activeEnergyKcal)};exercise_min=${_num(d.exerciseMinutes)};stand_hr=${d.standHours};distance_m=${_num(d.distanceMeters)}',
      );
    }

    final v = dashboard.vitals;
    void addVital(String metric, TimedMetricPoint? pt, String unit) {
      if (pt != null) {
        addRow('vital', metric, _utcIso(pt.timestampMs), _num(pt.value), unit);
      }
    }

    addVital('heart_rate_latest', v.heartRate, 'bpm');
    addVital('resting_heart_rate', v.restingHeartRateBpm, 'bpm');
    addVital('walking_heart_rate_avg', v.walkingHeartRateAvgBpm, 'bpm');
    addVital('heart_rate_recovery_1min', v.heartRateRecoveryBpm, 'bpm');
    addVital('hrv_sdnn', v.hrvSdnnMs, 'ms');
    addVital('oxygen_saturation', v.oxygenSaturationPct, '%');
    addVital('respiratory_rate', v.respiratoryRateBpm, 'breaths/min');
    addVital('wrist_temperature', v.wristTemperatureC, 'degC');
    addVital('body_temperature', v.bodyTemperatureC, 'degC');
    addVital('vo2_max', v.vo2Max, 'ml/(kg*min)');
    addVital('blood_pressure_systolic', v.bloodPressureSystolicMmHg, 'mmHg');
    addVital('blood_pressure_diastolic', v.bloodPressureDiastolicMmHg, 'mmHg');
    addVital('breathing_disturbances', v.breathingDisturbances, 'count');
    addVital('environmental_audio', v.environmentalAudioDb, 'dBASPL');
    addVital('headphone_audio', v.headphoneAudioDb, 'dBASPL');
    addVital('body_mass', v.bodyMassKg, 'kg');
    addVital('height', v.heightM, 'm');
    addVital('bmi', v.bmi, 'count');
    addVital('body_fat', v.bodyFatPct, '%');
    addVital('lean_body_mass', v.leanBodyMassKg, 'kg');

    for (final pt in v.heartRateSeries) {
      addRow('heart_rate_series', 'heart_rate', _utcIso(pt.timestampMs), _num(pt.value), 'bpm');
    }

    final p = dashboard.performance;
    void addPerf(String metric, TimedMetricPoint? pt, String unit) {
      if (pt != null) {
        addRow('performance', metric, _utcIso(pt.timestampMs), _num(pt.value), unit);
      }
    }

    addPerf('running_power', p.runningPowerW, 'W');
    addPerf('running_speed', p.runningSpeedMps, 'm/s');
    addPerf('running_stride_length', p.runningStrideLengthM, 'm');
    addPerf('running_vertical_oscillation', p.runningVerticalOscillationCm, 'cm');
    addPerf('running_ground_contact_time', p.runningGroundContactTimeMs, 'ms');
    addPerf('cycling_power', p.cyclingPowerW, 'W');
    addPerf('cycling_speed', p.cyclingSpeedMps, 'm/s');
    addPerf('cycling_cadence', p.cyclingCadenceRpm, 'rpm');
    addPerf('cycling_ftp', p.cyclingFtpW, 'W');
    addPerf('underwater_depth', p.underwaterDepthM, 'm');
    addPerf('water_temperature', p.waterTemperatureC, 'degC');
    addPerf('walking_speed', p.walkingSpeedMps, 'm/s');
    addPerf('walking_step_length', p.walkingStepLengthM, 'm');
    addPerf('walking_double_support', p.walkingDoubleSupportPct, '%');
    addPerf('walking_asymmetry', p.walkingAsymmetryPct, '%');
    addPerf('walking_steadiness', p.walkingSteadinessPct, '%');
    addPerf('six_minute_walk', p.sixMinuteWalkDistanceM, 'm');
    addPerf('afib_burden', p.afibBurdenPct, '%');
    addPerf('workout_effort', p.workoutEffortScore, 'score');

    for (final ecg in dashboard.ecgRecords) {
      final extraParts = <String>[
        'end_utc=${_utcIso(ecg.endMs)}',
        if (ecg.averageHeartRateBpm != null)
          'avg_hr_bpm=${_num(ecg.averageHeartRateBpm!)}',
        'freq_hz=${_num(ecg.samplingFrequencyHz)}',
        'samples=${ecg.totalVoltageSamples}',
      ];
      addRow(
        'ecg',
        ecg.classificationLabel,
        _utcIso(ecg.startMs),
        ecg.averageHeartRateBpm != null ? _num(ecg.averageHeartRateBpm!) : '',
        'bpm',
        extraParts.join(';'),
      );
    }

    if (dashboard.sleep case final sleep?) {
      final sleepTs = _utcIso(sleep.sessionEndMs);
      addRow('sleep', 'asleep_total', sleepTs, '${sleep.asleepMinutes}', 'min', sleep.wakeDate ?? '');
      addRow('sleep', 'deep', sleepTs, '${sleep.deepMinutes}', 'min', '');
      addRow('sleep', 'core', sleepTs, '${sleep.coreMinutes}', 'min', '');
      addRow('sleep', 'rem', sleepTs, '${sleep.remMinutes}', 'min', '');
      addRow('sleep', 'awake', sleepTs, '${sleep.awakeMinutes}', 'min', '');
      if (sleep.inBedMinutes != null) {
        addRow('sleep', 'in_bed', sleepTs, '${sleep.inBedMinutes}', 'min', '');
      }
      for (final seg in dashboard.sleepSegments) {
        addRow(
          'sleep_segment',
          _sleepStageLabel(seg.stageCode),
          _utcIso(seg.startMs),
          ((seg.endMs - seg.startMs) / 60000.0).toStringAsFixed(1),
          'min',
          'end_utc=${_utcIso(seg.endMs)}',
        );
      }
    }

    for (final w in dashboard.workouts) {
      final parts = <String>[
        'end_utc=${_utcIso(w.endMs)}',
        if (w.totalEnergyBurnedKcal != null) 'energy_kcal=${_num(w.totalEnergyBurnedKcal!)}',
        if (w.totalDistanceMeters != null) 'distance_m=${_num(w.totalDistanceMeters!)}',
        if (w.avgHeartRateBpm != null) 'avg_hr_bpm=${_num(w.avgHeartRateBpm!)}',
        if (w.maxHeartRateBpm != null) 'max_hr_bpm=${_num(w.maxHeartRateBpm!)}',
        if (w.route != null) 'route_points=${w.route!.totalPoints}',
        if (w.route?.elevationGainMeters != null)
          'elev_gain_m=${_num(w.route!.elevationGainMeters!)}',
      ];
      addRow(
        'workout',
        w.activityLabel,
        _utcIso(w.startMs),
        _num(w.durationSeconds),
        's',
        parts.join(';'),
      );
    }
    return buf.toString();
  }

  /// Generates a standards-compliant GPX 1.1 XML track for a workout with GPS points.
  static String toGpxString(WorkoutItem workout) {
    final route = workout.route;
    if (route == null || route.points.isEmpty) {
      throw StateError('Workout has no GPS route points');
    }
    final name = _xmlEscape(workout.activityLabel);
    final startIso = _utcIso(workout.startMs);
    final buf = StringBuffer();
    buf.writeln('<?xml version="1.0" encoding="UTF-8"?>');
    buf.writeln(
      '<gpx version="1.1" creator="Watch Companion" '
      'xmlns="http://www.topografix.com/GPX/1/1">',
    );
    buf.writeln('  <metadata>');
    buf.writeln('    <name>$name</name>');
    buf.writeln('    <time>$startIso</time>');
    buf.writeln('  </metadata>');
    buf.writeln('  <trk>');
    buf.writeln('    <name>$name</name>');
    buf.writeln('    <trkseg>');
    for (final pt in route.points) {
      final lat = pt.latitude.toStringAsFixed(6);
      final lon = pt.longitude.toStringAsFixed(6);
      buf.writeln('      <trkpt lat="$lat" lon="$lon">');
      if (pt.altitudeMeters != null && pt.altitudeMeters!.isFinite) {
        buf.writeln('        <ele>${pt.altitudeMeters!.toStringAsFixed(1)}</ele>');
      }
      buf.writeln('        <time>${_utcIso(pt.timestampMs)}</time>');
      buf.writeln('      </trkpt>');
    }
    buf.writeln('    </trkseg>');
    buf.writeln('  </trk>');
    buf.writeln('</gpx>');
    return buf.toString();
  }

  static Future<String?> saveWorkoutGpx(WorkoutItem workout) async {
    final route = workout.route;
    if (route == null || route.points.isEmpty) return null;
    final dt = DateTime.fromMillisecondsSinceEpoch(workout.startMs).toLocal();
    final dateTag =
        '${dt.year.toString().padLeft(4, '0')}-'
        '${dt.month.toString().padLeft(2, '0')}-'
        '${dt.day.toString().padLeft(2, '0')}';
    final slug = workout.activityLabel
        .toLowerCase()
        .replaceAll(RegExp(r'[^a-z0-9]+'), '-')
        .replaceAll(RegExp(r'^-|-$'), '');
    final suggestedName = 'workout-${slug.isEmpty ? 'route' : slug}-$dateTag.gpx';
    final content = toGpxString(workout);
    return _saveTextFile(
      suggestedName: suggestedName,
      content: content,
      label: 'GPX',
      extension: 'gpx',
      mimeType: 'application/gpx+xml',
      acceptedMimeTypes: const ['application/gpx+xml', 'application/xml'],
    );
  }

  static Future<String?> saveExport(
    HealthDashboard dashboard, {
    required bool csv,
  }) async {
    final now = DateTime.now();
    final dateTag =
        '${now.year.toString().padLeft(4, '0')}-'
        '${now.month.toString().padLeft(2, '0')}-'
        '${now.day.toString().padLeft(2, '0')}';
    final ext = csv ? 'csv' : 'json';
    final suggestedName = 'apple-watch-health-$dateTag.$ext';
    final content = csv ? toCsvString(dashboard) : toJsonString(dashboard);
    final mimeType = csv ? 'text/csv' : 'application/json';
    return _saveTextFile(
      suggestedName: suggestedName,
      content: content,
      label: csv ? 'CSV' : 'JSON',
      extension: ext,
      mimeType: mimeType,
      acceptedMimeTypes: [mimeType],
    );
  }

  static Future<String?> _saveTextFile({
    required String suggestedName,
    required String content,
    required String label,
    required String extension,
    required String mimeType,
    required List<String> acceptedMimeTypes,
  }) async {
    final bytes = Uint8List.fromList(utf8.encode(content));
    if (!kIsWeb && Platform.isAndroid) {
      final saved =
          await _androidFilesChannel.invokeMethod<bool>('save', {
            'bytes': bytes,
            'name': suggestedName,
            'mimeType': mimeType,
          }) ??
          false;
      return saved ? suggestedName : null;
    }
    final location = await getSaveLocation(
      suggestedName: suggestedName,
      acceptedTypeGroups: [
        XTypeGroup(
          label: label,
          extensions: [extension],
          mimeTypes: acceptedMimeTypes,
        ),
      ],
    );
    if (location == null || location.path.isEmpty) return null;
    final file = XFile.fromData(
      bytes,
      name: suggestedName,
      mimeType: mimeType,
    );
    await file.saveTo(location.path);
    return location.path;
  }

  static String _utcIso(int epochMs) =>
      DateTime.fromMillisecondsSinceEpoch(epochMs, isUtc: true).toIso8601String();

  static String _num(double value) {
    final rounded = value.roundToDouble();
    if ((value - rounded).abs() < 1e-6) return rounded.toInt().toString();
    return value.toStringAsFixed(2).replaceFirst(RegExp(r'\.?0+$'), '');
  }

  static String _sleepStageLabel(int code) => switch (code) {
    1 => 'asleep_unspecified',
    2 => 'awake',
    3 => 'core',
    4 => 'deep',
    5 => 'rem',
    _ => 'unknown',
  };

  static String _csvEscape(String value) {
    if (value.contains(',') ||
        value.contains('"') ||
        value.contains('\n') ||
        value.contains('\r')) {
      return '"${value.replaceAll('"', '""')}"';
    }
    return value;
  }

  static String _xmlEscape(String value) => value
      .replaceAll('&', '&amp;')
      .replaceAll('<', '&lt;')
      .replaceAll('>', '&gt;')
      .replaceAll('"', '&quot;')
      .replaceAll("'", '&apos;');
}
