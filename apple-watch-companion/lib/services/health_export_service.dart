import 'dart:convert';
import 'dart:io';
import 'package:file_selector/file_selector.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import '../models/health_dashboard.dart';

/// Privacy-safe local export of observed Health dashboard data (JSON, CSV, GPX, Apple Health XML).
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
      if (dashboard.wellness.hasAnyData)
        'wellness': dashboard.wellness.toJson(),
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
      if (dashboard.sleepSevenDayTrend.isNotEmpty)
        'sleepSevenDayTrend': dashboard.sleepSevenDayTrend
            .map((d) => d.toJson())
            .toList(),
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
    if (a.moveTimeMinutes != null) {
      addRow('activity', 'move_time', genTs, _num(a.moveTimeMinutes!), 'min', dayExtra);
    }
    if (a.standTimeMinutes != null) {
      addRow('activity', 'stand_time', genTs, _num(a.standTimeMinutes!), 'min', dayExtra);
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
    if (a.distanceCyclingMeters != null) {
      addRow('activity', 'distance_cycling', genTs, _num(a.distanceCyclingMeters!), 'm', dayExtra);
    }
    if (a.distanceSwimmingMeters != null) {
      addRow('activity', 'distance_swimming', genTs, _num(a.distanceSwimmingMeters!), 'm', dayExtra);
    }
    if (a.swimmingStrokeCount != null) {
      addRow('activity', 'swimming_stroke_count', genTs, _num(a.swimmingStrokeCount!), 'count', dayExtra);
    }
    if (a.pushCount != null) {
      addRow('activity', 'push_count', genTs, _num(a.pushCount!), 'count', dayExtra);
    }
    if (a.distanceWheelchairMeters != null) {
      addRow('activity', 'distance_wheelchair', genTs, _num(a.distanceWheelchairMeters!), 'm', dayExtra);
    }
    if (a.distanceSnowSportsMeters != null) {
      addRow('activity', 'distance_snow_sports', genTs, _num(a.distanceSnowSportsMeters!), 'm', dayExtra);
    }
    if (a.distancePaddleMeters != null) {
      addRow('activity', 'distance_paddle', genTs, _num(a.distancePaddleMeters!), 'm', dayExtra);
    }
    if (a.distanceRowingMeters != null) {
      addRow('activity', 'distance_rowing', genTs, _num(a.distanceRowingMeters!), 'm', dayExtra);
    }
    if (a.distanceCrossCountrySkiingMeters != null) {
      addRow('activity', 'distance_cross_country_skiing', genTs, _num(a.distanceCrossCountrySkiingMeters!), 'm', dayExtra);
    }
    if (a.distanceSkatingMeters != null) {
      addRow('activity', 'distance_skating', genTs, _num(a.distanceSkatingMeters!), 'm', dayExtra);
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
    if (a.dietaryWaterMl != null) {
      addRow('activity', 'dietary_water', genTs, _num(a.dietaryWaterMl!), 'mL', dayExtra);
    }
    if (a.dietaryEnergyKcal != null) {
      addRow('activity', 'dietary_energy', genTs, _num(a.dietaryEnergyKcal!), 'kcal', dayExtra);
    }
    if (a.dietaryCaffeineMg != null) {
      addRow('activity', 'dietary_caffeine', genTs, _num(a.dietaryCaffeineMg!), 'mg', dayExtra);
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
    if (a.moveTimeGoalMinutes != null) {
      addRow('goal', 'move_time_goal', genTs, _num(a.moveTimeGoalMinutes!), 'min', '');
    }
    if (a.sleepDurationGoalMinutes != null) {
      addRow('goal', 'sleep_duration_goal', genTs, _num(a.sleepDurationGoalMinutes!), 'min', '');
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
    for (final d in a.thirtyDayTrend) {
      addRow(
        'activity_30d',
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
    addVital('basal_body_temperature', v.basalBodyTemperatureC, 'degC');
    addVital('vo2_max', v.vo2Max, 'ml/(kg*min)');
    addVital('blood_pressure_systolic', v.bloodPressureSystolicMmHg, 'mmHg');
    addVital('blood_pressure_diastolic', v.bloodPressureDiastolicMmHg, 'mmHg');
    addVital('blood_glucose', v.bloodGlucoseMgDl, 'mg/dL');
    addVital('breathing_disturbances', v.breathingDisturbances, 'count');
    addVital('environmental_audio', v.environmentalAudioDb, 'dBASPL');
    addVital('headphone_audio', v.headphoneAudioDb, 'dBASPL');
    addVital('environmental_sound_reduction', v.environmentalSoundReductionDb, 'dBASPL');
    addVital('body_mass', v.bodyMassKg, 'kg');
    addVital('height', v.heightM, 'm');
    addVital('bmi', v.bmi, 'count');
    addVital('body_fat', v.bodyFatPct, '%');
    addVital('lean_body_mass', v.leanBodyMassKg, 'kg');
    addVital('waist_circumference', v.waistCircumferenceM, 'm');

    void addAlert(String metric, int count, String window) {
      if (count > 0) {
        addRow('vital_alert', metric, genTs, '$count', 'events', 'window=$window');
      }
    }

    addAlert('high_heart_rate', v.highHeartRateEvents7d, '7d');
    addAlert('low_heart_rate', v.lowHeartRateEvents7d, '7d');
    addAlert('irregular_rhythm', v.irregularRhythmEvents7d, '7d');
    addAlert('sleep_apnea', v.sleepApneaEvents7d, '7d');
    addAlert('hypertension', v.hypertensionEvents30d, '30d');
    addAlert('low_cardio_fitness', v.lowCardioFitnessEvents30d, '30d');
    addAlert('audio_exposure', v.audioExposureEvents7d, '7d');
    addAlert('headphone_audio_exposure', v.headphoneAudioExposureEvents7d, '7d');
    addAlert('walking_steadiness', v.walkingSteadinessEvents30d, '30d');

    for (final dv in v.vitalsSevenDayTrend) {
      final parts = <String>[
        if (dv.restingHeartRateBpm != null) 'rhr_bpm=${_num(dv.restingHeartRateBpm!)}',
        if (dv.hrvSdnnMs != null) 'hrv_ms=${_num(dv.hrvSdnnMs!)}',
        if (dv.oxygenSaturationPct != null) 'spo2_pct=${_num(dv.oxygenSaturationPct!)}',
        if (dv.respiratoryRateBpm != null) 'resp_bpm=${_num(dv.respiratoryRateBpm!)}',
        if (dv.wristTemperatureC != null) 'wrist_temp_c=${_num(dv.wristTemperatureC!)}',
      ];
      if (parts.isNotEmpty) {
        addRow('vitals_7d', 'daily_vitals', dv.dateIso, '', '', parts.join(';'));
      }
    }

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
    addPerf('stair_ascent_speed', p.stairAscentSpeedMps, 'm/s');
    addPerf('stair_descent_speed', p.stairDescentSpeedMps, 'm/s');
    addPerf('rowing_speed', p.rowingSpeedMps, 'm/s');
    addPerf('cross_country_skiing_speed', p.crossCountrySkiingSpeedMps, 'm/s');
    addPerf('paddle_sports_speed', p.paddleSportsSpeedMps, 'm/s');
    addPerf('physical_effort', p.physicalEffort, 'kcal/(kg*hr)');
    addPerf('afib_burden', p.afibBurdenPct, '%');
    addPerf('workout_effort', p.workoutEffortScore, 'score');

    final wln = dashboard.wellness;
    if (wln.handwashingEventsToday > 0) {
      addRow(
        'wellness',
        'handwashing_today',
        genTs,
        '${wln.handwashingEventsToday}',
        'events',
        wln.handwashingAvgDurationSec != null
            ? 'avg_sec=${_num(wln.handwashingAvgDurationSec!)}'
            : '',
      );
    }
    if (wln.toothbrushingEventsToday > 0) {
      addRow('wellness', 'toothbrushing_today', genTs, '${wln.toothbrushingEventsToday}', 'events', dayExtra);
    }
    if (wln.menstrualFlowLatest case final mf?) {
      addRow('wellness', 'menstrual_flow', _utcIso(mf.timestampMs), '${mf.value}', 'category');
    }
    if (wln.intermenstrualBleedingEvents30d > 0) {
      addRow('wellness', 'intermenstrual_bleeding_30d', genTs, '${wln.intermenstrualBleedingEvents30d}', 'events');
    }
    if (wln.ovulationTestLatest case final ov?) {
      addRow('wellness', 'ovulation_test', _utcIso(ov.timestampMs), '${ov.value}', 'category');
    }
    if (wln.cervicalMucusLatest case final cm?) {
      addRow('wellness', 'cervical_mucus', _utcIso(cm.timestampMs), '${cm.value}', 'category');
    }
    for (final sym in wln.recentSymptoms7d.entries) {
      addRow('symptom_7d', sym.key, genTs, '${sym.value}', 'events');
    }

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
    for (final night in dashboard.sleepSevenDayTrend) {
      addRow(
        'sleep_7d',
        'nightly_summary',
        night.wakeDateIso,
        '${night.asleepMinutes}',
        'min',
        'deep=${night.deepMinutes};core=${night.coreMinutes};rem=${night.remMinutes};awake=${night.awakeMinutes}',
      );
    }

    for (final w in dashboard.workouts) {
      final parts = <String>[
        'end_utc=${_utcIso(w.endMs)}',
        if (w.totalEnergyBurnedKcal != null) 'energy_kcal=${_num(w.totalEnergyBurnedKcal!)}',
        if (w.totalDistanceMeters != null) 'distance_m=${_num(w.totalDistanceMeters!)}',
        if (w.totalSwimmingStrokeCount != null) 'swim_strokes=${_num(w.totalSwimmingStrokeCount!)}',
        if (w.totalFlightsClimbed != null) 'flights_climbed=${_num(w.totalFlightsClimbed!)}',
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

  /// Generates a well-formed Apple Health `export.xml` document containing observed
  /// `<Record>`, `<Workout>`, and `<ActivitySummary>` elements with zero raw UUIDs or secrets.
  static String toAppleHealthXmlString(
    HealthDashboard dashboard, {
    DateTime? exportedAt,
    String locale = 'en_US',
  }) {
    final now = (exportedAt ?? DateTime.now()).toUtc();
    final source = _xmlEscape(
      dashboard.product != null && dashboard.product!.trim().isNotEmpty
          ? 'Apple Watch (${dashboard.product!.trim()})'
          : 'Apple Watch',
    );
    final safeLocale = _xmlEscape(_appleHealthLocale(locale));
    final genDate = _appleHealthDate(dashboard.generatedAtMs);

    final buf = StringBuffer();
    buf.writeln('<?xml version="1.0" encoding="UTF-8"?>');
    buf.writeln('<HealthData locale="$safeLocale">');
    buf.writeln('  <ExportDate value="${_appleHealthDateFromUtc(now)}"/>');

    void addQtyRecord(
      String hkType,
      String unit,
      double? value,
      int startMs, [
      int? endMs,
    ]) {
      if (value == null || !value.isFinite) return;
      final sDate = _appleHealthDate(startMs);
      final eDate = _appleHealthDate(endMs ?? startMs);
      buf.writeln(
        '  <Record type="${_xmlEscape(hkType)}" sourceName="$source" '
        'unit="${_xmlEscape(unit)}" creationDate="$genDate" '
        'startDate="$sDate" endDate="$eDate" value="${_xmlNum(value)}"/>',
      );
    }

    void addTimedQty(
      String hkType,
      String unit,
      TimedMetricPoint? pt, {
      bool fractionFromPercent = false,
    }) {
      if (pt == null || !pt.value.isFinite) return;
      final v = fractionFromPercent ? pt.value / 100.0 : pt.value;
      addQtyRecord(hkType, unit, v, pt.timestampMs);
    }

    final a = dashboard.activity;
    final dayStartMs = _dayStartUtcMs(a.dateIso) ?? dashboard.generatedAtMs;
    final dayEndMs = dashboard.generatedAtMs >= dayStartMs
        ? dashboard.generatedAtMs
        : dayStartMs;

    addQtyRecord('HKQuantityTypeIdentifierActiveEnergyBurned', 'kcal', a.activeEnergyKcal, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierBasalEnergyBurned', 'kcal', a.basalEnergyKcal, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierAppleExerciseTime', 'min', a.exerciseMinutes, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierAppleMoveTime', 'min', a.moveTimeMinutes, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierAppleStandTime', 'min', a.standTimeMinutes, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierStepCount', 'count', a.steps, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierDistanceWalkingRunning', 'm', a.distanceWalkingRunningMeters, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierDistanceCycling', 'm', a.distanceCyclingMeters, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierDistanceSwimming', 'm', a.distanceSwimmingMeters, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierSwimmingStrokeCount', 'count', a.swimmingStrokeCount, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierPushCount', 'count', a.pushCount, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierDistanceWheelchair', 'm', a.distanceWheelchairMeters, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierDistanceDownhillSnowSports', 'm', a.distanceSnowSportsMeters, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierDistancePaddleSports', 'm', a.distancePaddleMeters, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierDistanceRowing', 'm', a.distanceRowingMeters, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierDistanceCrossCountrySkiing', 'm', a.distanceCrossCountrySkiingMeters, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierDistanceSkatingSports', 'm', a.distanceSkatingMeters, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierFlightsClimbed', 'count', a.flightsClimbed, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierTimeInDaylight', 'min', a.timeInDaylightMinutes, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierDietaryWater', 'mL', a.dietaryWaterMl, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierDietaryEnergyConsumed', 'kcal', a.dietaryEnergyKcal, dayStartMs, dayEndMs);
    addQtyRecord('HKQuantityTypeIdentifierDietaryCaffeine', 'mg', a.dietaryCaffeineMg, dayStartMs, dayEndMs);

    final v = dashboard.vitals;
    if (v.heartRateSeries.isNotEmpty) {
      for (final pt in v.heartRateSeries) {
        addTimedQty('HKQuantityTypeIdentifierHeartRate', 'count/min', pt);
      }
    } else {
      addTimedQty('HKQuantityTypeIdentifierHeartRate', 'count/min', v.heartRate);
    }
    addTimedQty('HKQuantityTypeIdentifierRestingHeartRate', 'count/min', v.restingHeartRateBpm);
    addTimedQty('HKQuantityTypeIdentifierWalkingHeartRateAverage', 'count/min', v.walkingHeartRateAvgBpm);
    addTimedQty('HKQuantityTypeIdentifierHeartRateRecoveryOneMinute', 'count/min', v.heartRateRecoveryBpm);
    addTimedQty('HKQuantityTypeIdentifierHeartRateVariabilitySDNN', 'ms', v.hrvSdnnMs);
    addTimedQty('HKQuantityTypeIdentifierOxygenSaturation', '%', v.oxygenSaturationPct, fractionFromPercent: true);
    addTimedQty('HKQuantityTypeIdentifierRespiratoryRate', 'count/min', v.respiratoryRateBpm);
    addTimedQty('HKQuantityTypeIdentifierAppleSleepingWristTemperature', 'degC', v.wristTemperatureC);
    addTimedQty('HKQuantityTypeIdentifierBodyTemperature', 'degC', v.bodyTemperatureC);
    addTimedQty('HKQuantityTypeIdentifierBasalBodyTemperature', 'degC', v.basalBodyTemperatureC);
    addTimedQty('HKQuantityTypeIdentifierVO2Max', 'mL/min·kg', v.vo2Max);
    addTimedQty('HKQuantityTypeIdentifierBloodPressureSystolic', 'mmHg', v.bloodPressureSystolicMmHg);
    addTimedQty('HKQuantityTypeIdentifierBloodPressureDiastolic', 'mmHg', v.bloodPressureDiastolicMmHg);
    addTimedQty('HKQuantityTypeIdentifierBloodGlucose', 'mg/dL', v.bloodGlucoseMgDl);
    addTimedQty('HKQuantityTypeIdentifierAppleSleepingBreathingDisturbances', 'count', v.breathingDisturbances);
    addTimedQty('HKQuantityTypeIdentifierEnvironmentalAudioExposure', 'dBASPL', v.environmentalAudioDb);
    addTimedQty('HKQuantityTypeIdentifierHeadphoneAudioExposure', 'dBASPL', v.headphoneAudioDb);
    addTimedQty('HKQuantityTypeIdentifierEnvironmentalSoundReduction', 'dBASPL', v.environmentalSoundReductionDb);
    addTimedQty('HKQuantityTypeIdentifierBodyMass', 'kg', v.bodyMassKg);
    addTimedQty('HKQuantityTypeIdentifierHeight', 'm', v.heightM);
    addTimedQty('HKQuantityTypeIdentifierBodyMassIndex', 'count', v.bmi);
    addTimedQty('HKQuantityTypeIdentifierBodyFatPercentage', '%', v.bodyFatPct, fractionFromPercent: true);
    addTimedQty('HKQuantityTypeIdentifierLeanBodyMass', 'kg', v.leanBodyMassKg);
    addTimedQty('HKQuantityTypeIdentifierWaistCircumference', 'm', v.waistCircumferenceM);

    final p = dashboard.performance;
    addTimedQty('HKQuantityTypeIdentifierRunningPower', 'W', p.runningPowerW);
    addTimedQty('HKQuantityTypeIdentifierRunningSpeed', 'm/s', p.runningSpeedMps);
    addTimedQty('HKQuantityTypeIdentifierRunningStrideLength', 'm', p.runningStrideLengthM);
    addTimedQty('HKQuantityTypeIdentifierRunningVerticalOscillation', 'cm', p.runningVerticalOscillationCm);
    addTimedQty('HKQuantityTypeIdentifierRunningGroundContactTime', 'ms', p.runningGroundContactTimeMs);
    addTimedQty('HKQuantityTypeIdentifierCyclingPower', 'W', p.cyclingPowerW);
    addTimedQty('HKQuantityTypeIdentifierCyclingSpeed', 'm/s', p.cyclingSpeedMps);
    addTimedQty('HKQuantityTypeIdentifierCyclingCadence', 'count/min', p.cyclingCadenceRpm);
    addTimedQty('HKQuantityTypeIdentifierCyclingFunctionalThresholdPower', 'W', p.cyclingFtpW);
    addTimedQty('HKQuantityTypeIdentifierUnderwaterDepth', 'm', p.underwaterDepthM);
    addTimedQty('HKQuantityTypeIdentifierWaterTemperature', 'degC', p.waterTemperatureC);
    addTimedQty('HKQuantityTypeIdentifierWalkingSpeed', 'm/s', p.walkingSpeedMps);
    addTimedQty('HKQuantityTypeIdentifierWalkingStepLength', 'm', p.walkingStepLengthM);
    addTimedQty('HKQuantityTypeIdentifierWalkingDoubleSupportPercentage', '%', p.walkingDoubleSupportPct, fractionFromPercent: true);
    addTimedQty('HKQuantityTypeIdentifierWalkingAsymmetryPercentage', '%', p.walkingAsymmetryPct, fractionFromPercent: true);
    addTimedQty('HKQuantityTypeIdentifierAppleWalkingSteadiness', '%', p.walkingSteadinessPct, fractionFromPercent: true);
    addTimedQty('HKQuantityTypeIdentifierSixMinuteWalkTestDistance', 'm', p.sixMinuteWalkDistanceM);
    addTimedQty('HKQuantityTypeIdentifierStairAscentSpeed', 'm/s', p.stairAscentSpeedMps);
    addTimedQty('HKQuantityTypeIdentifierStairDescentSpeed', 'm/s', p.stairDescentSpeedMps);
    addTimedQty('HKQuantityTypeIdentifierRowingSpeed', 'm/s', p.rowingSpeedMps);
    addTimedQty('HKQuantityTypeIdentifierCrossCountrySkiingSpeed', 'm/s', p.crossCountrySkiingSpeedMps);
    addTimedQty('HKQuantityTypeIdentifierPaddleSportsSpeed', 'm/s', p.paddleSportsSpeedMps);
    addTimedQty('HKQuantityTypeIdentifierPhysicalEffort', 'kcal/hr·kg', p.physicalEffort);
    addTimedQty('HKQuantityTypeIdentifierAtrialFibrillationBurden', '%', p.afibBurdenPct, fractionFromPercent: true);
    addTimedQty('HKQuantityTypeIdentifierWorkoutEffortScore', 'appleEffortScore', p.workoutEffortScore);

    // Sleep stage category records
    for (final seg in dashboard.sleepSegments) {
      final stageValue = _hkSleepCategoryValue(seg.stageCode);
      if (stageValue == null) continue;
      buf.writeln(
        '  <Record type="HKCategoryTypeIdentifierSleepAnalysis" sourceName="$source" '
        'creationDate="$genDate" startDate="${_appleHealthDate(seg.startMs)}" '
        'endDate="${_appleHealthDate(seg.endMs)}" value="$stageValue"/>',
      );
    }

    // Wellness latest category records
    final wln = dashboard.wellness;
    if (wln.menstrualFlowLatest case final mf?) {
      final flowValue = _hkMenstrualFlowCategoryValue(mf.value);
      if (flowValue != null) {
        final ts = _appleHealthDate(mf.timestampMs);
        buf.writeln(
          '  <Record type="HKCategoryTypeIdentifierMenstrualFlow" sourceName="$source" '
          'creationDate="$genDate" startDate="$ts" endDate="$ts" value="$flowValue"/>',
        );
      }
    }
    if (wln.ovulationTestLatest case final ov?) {
      final ovValue = _hkOvulationTestCategoryValue(ov.value);
      if (ovValue != null) {
        final ts = _appleHealthDate(ov.timestampMs);
        buf.writeln(
          '  <Record type="HKCategoryTypeIdentifierOvulationTestResult" sourceName="$source" '
          'creationDate="$genDate" startDate="$ts" endDate="$ts" value="$ovValue"/>',
        );
      }
    }
    if (wln.cervicalMucusLatest case final cm?) {
      final cmValue = _hkCervicalMucusCategoryValue(cm.value);
      if (cmValue != null) {
        final ts = _appleHealthDate(cm.timestampMs);
        buf.writeln(
          '  <Record type="HKCategoryTypeIdentifierCervicalMucusQuality" sourceName="$source" '
          'creationDate="$genDate" startDate="$ts" endDate="$ts" value="$cmValue"/>',
        );
      }
    }

    // Workouts
    for (final w in dashboard.workouts) {
      if (!w.durationSeconds.isFinite || w.durationSeconds <= 0) continue;
      final wkType = _hkWorkoutActivityType(w.activityType);
      final durationMin = _num(w.durationSeconds / 60.0);
      final attrs = StringBuffer()
        ..write('workoutActivityType="$wkType"')
        ..write(' duration="$durationMin" durationUnit="min"');
      if (w.totalDistanceMeters != null && w.totalDistanceMeters!.isFinite) {
        attrs.write(' totalDistance="${_num(w.totalDistanceMeters!)}" totalDistanceUnit="m"');
      }
      if (w.totalEnergyBurnedKcal != null && w.totalEnergyBurnedKcal!.isFinite) {
        attrs.write(' totalEnergyBurned="${_num(w.totalEnergyBurnedKcal!)}" totalEnergyBurnedUnit="kcal"');
      }
      attrs.write(
        ' sourceName="$source" creationDate="$genDate" '
        'startDate="${_appleHealthDate(w.startMs)}" endDate="${_appleHealthDate(w.endMs)}"',
      );
      final hasAvgHr = w.avgHeartRateBpm != null && w.avgHeartRateBpm!.isFinite;
      final hasSwimStrokes =
          w.totalSwimmingStrokeCount != null &&
          w.totalSwimmingStrokeCount!.isFinite;
      final hasFlights =
          w.totalFlightsClimbed != null && w.totalFlightsClimbed!.isFinite;
      final hasStats = hasAvgHr || hasSwimStrokes || hasFlights;
      if (!hasStats) {
        buf.writeln('  <Workout $attrs/>');
      } else {
        buf.writeln('  <Workout $attrs>');
        final wStart = _appleHealthDate(w.startMs);
        final wEnd = _appleHealthDate(w.endMs);
        if (hasAvgHr) {
          final maxAttr =
              (w.maxHeartRateBpm != null && w.maxHeartRateBpm!.isFinite)
              ? ' maximum="${_num(w.maxHeartRateBpm!)}"'
              : '';
          buf.writeln(
            '    <WorkoutStatistics type="HKQuantityTypeIdentifierHeartRate" '
            'startDate="$wStart" endDate="$wEnd" average="${_num(w.avgHeartRateBpm!)}"$maxAttr unit="count/min"/>',
          );
        }
        if (hasSwimStrokes) {
          buf.writeln(
            '    <WorkoutStatistics type="HKQuantityTypeIdentifierSwimmingStrokeCount" '
            'startDate="$wStart" endDate="$wEnd" sum="${_num(w.totalSwimmingStrokeCount!)}" unit="count"/>',
          );
        }
        if (hasFlights) {
          buf.writeln(
            '    <WorkoutStatistics type="HKQuantityTypeIdentifierFlightsClimbed" '
            'startDate="$wStart" endDate="$wEnd" sum="${_num(w.totalFlightsClimbed!)}" unit="count"/>',
          );
        }
        buf.writeln('  </Workout>');
      }
    }

    // ActivitySummary rows (30d trend if present, else 7d trend, else today's rings)
    final summaries = a.thirtyDayTrend.isNotEmpty
        ? a.thirtyDayTrend
        : a.sevenDayTrend;
    final kcalGoal =
        a.activeEnergyGoalKcal != null && a.activeEnergyGoalKcal!.isFinite
        ? _num(a.activeEnergyGoalKcal!)
        : '0';
    final exGoal =
        a.exerciseGoalMinutes != null && a.exerciseGoalMinutes!.isFinite
        ? _num(a.exerciseGoalMinutes!)
        : '0';
    final standGoal = a.standHourGoal != null ? '${a.standHourGoal}' : '0';

    if (summaries.isNotEmpty) {
      for (final d in summaries) {
        final activeKcal = d.activeEnergyKcal.isFinite
            ? _num(d.activeEnergyKcal)
            : '0';
        final exerciseMin = d.exerciseMinutes.isFinite
            ? _num(d.exerciseMinutes)
            : '0';
        buf.writeln(
          '  <ActivitySummary dateComponents="${_xmlEscape(d.dateIso)}" '
          'activeEnergyBurned="$activeKcal" '
          'activeEnergyBurnedGoal="$kcalGoal" activeEnergyBurnedUnit="kcal" '
          'appleExerciseTime="$exerciseMin" '
          'appleExerciseTimeGoal="$exGoal" '
          'appleStandHours="${d.standHours}" appleStandHoursGoal="$standGoal"/>',
        );
      }
    } else if (a.dateIso != null &&
        (a.activeEnergyKcal != null ||
            a.exerciseMinutes != null ||
            a.standHours != null)) {
      final activeKcal =
          a.activeEnergyKcal != null && a.activeEnergyKcal!.isFinite
          ? _num(a.activeEnergyKcal!)
          : '0';
      final exerciseMin =
          a.exerciseMinutes != null && a.exerciseMinutes!.isFinite
          ? _num(a.exerciseMinutes!)
          : '0';
      buf.writeln(
        '  <ActivitySummary dateComponents="${_xmlEscape(a.dateIso!)}" '
        'activeEnergyBurned="$activeKcal" '
        'activeEnergyBurnedGoal="$kcalGoal" activeEnergyBurnedUnit="kcal" '
        'appleExerciseTime="$exerciseMin" '
        'appleExerciseTimeGoal="$exGoal" '
        'appleStandHours="${a.standHours ?? 0}" appleStandHoursGoal="$standGoal"/>',
      );
    }

    buf.writeln('</HealthData>');
    return buf.toString();
  }

  static Future<String?> saveAppleHealthXml(
    HealthDashboard dashboard, {
    String locale = 'en_US',
  }) async {
    final content = toAppleHealthXmlString(dashboard, locale: locale);
    return _saveTextFile(
      suggestedName: 'export.xml',
      content: content,
      label: 'Apple Health XML',
      extension: 'xml',
      mimeType: 'application/xml',
      acceptedMimeTypes: const ['application/xml', 'text/xml'],
    );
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

  static String _num(double value, {int maxDecimals = 2}) {
    if (!value.isFinite) return '0';
    final rounded = value.roundToDouble();
    if (value.abs() < 9e15 && (value - rounded).abs() < 1e-6) {
      return rounded == 0 ? '0' : rounded.toInt().toString();
    }
    final fixed = value.toStringAsFixed(maxDecimals);
    final trimmed =
        (maxDecimals > 0 &&
            fixed.contains('.') &&
            !fixed.contains('e') &&
            !fixed.contains('E'))
        ? fixed.replaceFirst(RegExp(r'\.?0+$'), '')
        : fixed;
    return trimmed == '-0' ? '0' : trimmed;
  }

  static String _xmlNum(double value) => _num(value, maxDecimals: 4);

  static String _sleepStageLabel(int code) => switch (code) {
    1 => 'asleep_unspecified',
    2 => 'awake',
    3 => 'core',
    4 => 'deep',
    5 => 'rem',
    _ => 'unknown',
  };

  static final RegExp _plainNumberRe = RegExp(r'^-?\d+(\.\d+)?$');
  static final RegExp _xmlIllegalControlChars = RegExp(
    r'[\x00-\x08\x0B\x0C\x0E-\x1F]',
  );

  static String _csvEscape(String value) {
    var safe = value;
    if (safe.isNotEmpty) {
      final first = safe[0];
      if ((first == '=' ||
              first == '+' ||
              first == '-' ||
              first == '@' ||
              first == '\t' ||
              first == '\r') &&
          !_plainNumberRe.hasMatch(safe)) {
        safe = "'$safe";
      }
    }
    if (safe.contains(',') ||
        safe.contains('"') ||
        safe.contains('\n') ||
        safe.contains('\r')) {
      return '"${safe.replaceAll('"', '""')}"';
    }
    return safe;
  }

  static String _xmlEscape(String value) => value
      .replaceAll(_xmlIllegalControlChars, '')
      .replaceAll('&', '&amp;')
      .replaceAll('<', '&lt;')
      .replaceAll('>', '&gt;')
      .replaceAll('"', '&quot;')
      .replaceAll("'", '&apos;');

  static String _appleHealthDate(int epochMs) => _appleHealthDateFromUtc(
    DateTime.fromMillisecondsSinceEpoch(epochMs, isUtc: true),
  );

  static String _appleHealthDateFromUtc(DateTime utc) {
    final y = utc.year.toString().padLeft(4, '0');
    final mo = utc.month.toString().padLeft(2, '0');
    final d = utc.day.toString().padLeft(2, '0');
    final h = utc.hour.toString().padLeft(2, '0');
    final mi = utc.minute.toString().padLeft(2, '0');
    final s = utc.second.toString().padLeft(2, '0');
    return '$y-$mo-$d $h:$mi:$s +0000';
  }

  static int? _dayStartUtcMs(String? dateIso) {
    if (dateIso == null || dateIso.length < 10) return null;
    final parsed = DateTime.tryParse('${dateIso.substring(0, 10)}T00:00:00Z');
    return parsed?.millisecondsSinceEpoch;
  }

  static String _appleHealthLocale(String locale) {
    final lower = locale.toLowerCase();
    if (lower.startsWith('ru')) return 'ru_RU';
    if (lower.startsWith('zh')) return 'zh_CN';
    if (lower.startsWith('ko')) return 'ko_KR';
    if (locale.contains('_')) return locale;
    return 'en_US';
  }

  static String? _hkSleepCategoryValue(int stageCode) => switch (stageCode) {
    0 => 'HKCategoryValueSleepAnalysisInBed',
    1 => 'HKCategoryValueSleepAnalysisAsleepUnspecified',
    2 => 'HKCategoryValueSleepAnalysisAwake',
    3 => 'HKCategoryValueSleepAnalysisAsleepCore',
    4 => 'HKCategoryValueSleepAnalysisAsleepDeep',
    5 => 'HKCategoryValueSleepAnalysisAsleepREM',
    _ => null,
  };

  static String? _hkMenstrualFlowCategoryValue(int code) => switch (code) {
    1 => 'HKCategoryValueMenstrualFlowUnspecified',
    2 => 'HKCategoryValueMenstrualFlowLight',
    3 => 'HKCategoryValueMenstrualFlowMedium',
    4 => 'HKCategoryValueMenstrualFlowHeavy',
    5 => 'HKCategoryValueMenstrualFlowNone',
    _ => null,
  };

  static String? _hkOvulationTestCategoryValue(int code) => switch (code) {
    1 => 'HKCategoryValueOvulationTestResultNegative',
    2 => 'HKCategoryValueOvulationTestResultLuteinizingHormoneSurge',
    3 => 'HKCategoryValueOvulationTestResultIndeterminate',
    4 => 'HKCategoryValueOvulationTestResultEstrogenSurge',
    _ => null,
  };

  static String? _hkCervicalMucusCategoryValue(int code) => switch (code) {
    1 => 'HKCategoryValueCervicalMucusQualityDry',
    2 => 'HKCategoryValueCervicalMucusQualitySticky',
    3 => 'HKCategoryValueCervicalMucusQualityCreamy',
    4 => 'HKCategoryValueCervicalMucusQualityWatery',
    5 => 'HKCategoryValueCervicalMucusQualityEggWhite',
    _ => null,
  };

  static String _hkWorkoutActivityType(int? activityType) =>
      switch (activityType) {
        1 => 'HKWorkoutActivityTypeAmericanFootball',
        2 => 'HKWorkoutActivityTypeArchery',
        3 => 'HKWorkoutActivityTypeAustralianFootball',
        4 => 'HKWorkoutActivityTypeBadminton',
        5 => 'HKWorkoutActivityTypeBaseball',
        6 => 'HKWorkoutActivityTypeBasketball',
        7 => 'HKWorkoutActivityTypeBowling',
        8 => 'HKWorkoutActivityTypeBoxing',
        9 => 'HKWorkoutActivityTypeClimbing',
        10 => 'HKWorkoutActivityTypeCricket',
        11 => 'HKWorkoutActivityTypeCrossTraining',
        12 => 'HKWorkoutActivityTypeCurling',
        13 => 'HKWorkoutActivityTypeCycling',
        14 => 'HKWorkoutActivityTypeDance',
        16 => 'HKWorkoutActivityTypeElliptical',
        17 => 'HKWorkoutActivityTypeEquestrianSports',
        18 => 'HKWorkoutActivityTypeFencing',
        19 => 'HKWorkoutActivityTypeFishing',
        20 => 'HKWorkoutActivityTypeFunctionalStrengthTraining',
        21 => 'HKWorkoutActivityTypeGolf',
        22 => 'HKWorkoutActivityTypeGymnastics',
        23 => 'HKWorkoutActivityTypeHandball',
        24 => 'HKWorkoutActivityTypeHiking',
        25 => 'HKWorkoutActivityTypeHockey',
        27 => 'HKWorkoutActivityTypeLacrosse',
        28 => 'HKWorkoutActivityTypeMartialArts',
        29 => 'HKWorkoutActivityTypeMindAndBody',
        31 => 'HKWorkoutActivityTypePaddleSports',
        32 => 'HKWorkoutActivityTypePlay',
        33 => 'HKWorkoutActivityTypePreparationAndRecovery',
        34 => 'HKWorkoutActivityTypeRacquetball',
        35 => 'HKWorkoutActivityTypeRowing',
        36 => 'HKWorkoutActivityTypeRugby',
        37 => 'HKWorkoutActivityTypeRunning',
        38 => 'HKWorkoutActivityTypeSailing',
        39 => 'HKWorkoutActivityTypeSkatingSports',
        40 => 'HKWorkoutActivityTypeSnowSports',
        41 => 'HKWorkoutActivityTypeSoccer',
        42 => 'HKWorkoutActivityTypeSoftball',
        43 => 'HKWorkoutActivityTypeSquash',
        44 => 'HKWorkoutActivityTypeStairClimbing',
        45 => 'HKWorkoutActivityTypeSurfingSports',
        46 => 'HKWorkoutActivityTypeSwimming',
        47 => 'HKWorkoutActivityTypeTableTennis',
        48 => 'HKWorkoutActivityTypeTennis',
        49 => 'HKWorkoutActivityTypeTrackAndField',
        50 => 'HKWorkoutActivityTypeTraditionalStrengthTraining',
        51 => 'HKWorkoutActivityTypeVolleyball',
        52 => 'HKWorkoutActivityTypeWalking',
        53 => 'HKWorkoutActivityTypeWaterFitness',
        54 => 'HKWorkoutActivityTypeWaterPolo',
        55 => 'HKWorkoutActivityTypeWaterSports',
        56 => 'HKWorkoutActivityTypeWrestling',
        57 => 'HKWorkoutActivityTypeYoga',
        58 => 'HKWorkoutActivityTypeBarre',
        59 => 'HKWorkoutActivityTypeCoreTraining',
        60 => 'HKWorkoutActivityTypeCrossCountrySkiing',
        61 => 'HKWorkoutActivityTypeDownhillSkiing',
        62 => 'HKWorkoutActivityTypeFlexibility',
        63 => 'HKWorkoutActivityTypeHighIntensityIntervalTraining',
        64 => 'HKWorkoutActivityTypeJumpRope',
        65 => 'HKWorkoutActivityTypeKickboxing',
        66 => 'HKWorkoutActivityTypePilates',
        67 => 'HKWorkoutActivityTypeSnowboarding',
        68 => 'HKWorkoutActivityTypeStairs',
        69 => 'HKWorkoutActivityTypeStepTraining',
        70 => 'HKWorkoutActivityTypeWheelchairWalkPace',
        71 => 'HKWorkoutActivityTypeWheelchairRunPace',
        72 => 'HKWorkoutActivityTypeTaiChi',
        73 => 'HKWorkoutActivityTypeMixedCardio',
        74 => 'HKWorkoutActivityTypeHandCycling',
        75 => 'HKWorkoutActivityTypeDiscSports',
        76 => 'HKWorkoutActivityTypeFitnessGaming',
        77 => 'HKWorkoutActivityTypeCardioDance',
        78 => 'HKWorkoutActivityTypeSocialDance',
        79 => 'HKWorkoutActivityTypePickleball',
        80 => 'HKWorkoutActivityTypeCooldown',
        82 => 'HKWorkoutActivityTypeSwimBikeRun',
        83 => 'HKWorkoutActivityTypeTransition',
        84 => 'HKWorkoutActivityTypeUnderwaterDiving',
        _ => 'HKWorkoutActivityTypeOther',
      };
}
