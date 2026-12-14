@Tags(['unit'])
library;

import 'dart:convert';
import 'package:flutter_test/flutter_test.dart';
import 'package:apple_watch_companion/models/health/health_json.dart';
import 'package:apple_watch_companion/models/health_dashboard.dart';
import 'package:apple_watch_companion/services/bridge_observation.dart';
import 'package:apple_watch_companion/services/bridge_observation_cache.dart';
import 'package:apple_watch_companion/services/health_export_service.dart';
import 'package:apple_watch_companion/services/rust/rust_bridge_transport.dart';
import 'package:apple_watch_companion/widgets/health/health_primitives.dart';
import '../support/bridge_fixtures.dart';
import '../support/fake_core_api.dart';

FakeCoreApi _healthCoreApi(Map<String, dynamic> initialState) => FakeCoreApi(
  initialState: initialState,
  onCommand: (request) => switch (request['method']) {
    'pullHealth' || 'backfillHealthHistory' => const {'status': 'QUEUED'},
    'startLiveHeartRate' => const {'status': 'STARTED'},
    'stopLiveHeartRate' => const {'status': 'STOPPED'},
    'triggerHeartRateMeasurement' => const {'status': 'SENT'},
    _ => null,
  },
);

void main() {
  group('HealthDashboard bridge decoding and Rust transport', () {
    test(
      'HealthDashboard.fromBridge decodes Android JSON and Desktop snapshot shapes cleanly',
      () {
        final payload = sampleHealthDashboardPayload();

        // Android wire path
        final android = HealthDashboard.fromBridge({
          'connected': true,
          'healthPresent': true,
          'healthObservedAt': 1796137200000,
          'healthDashboardJson': jsonEncode(payload),
          'productType': 'Watch7,5',
        });
        expect(android, isNotNull);
        expect(android!.live, true);
        expect(android.activity.activeEnergyKcal, 485.0);
        expect(android.activity.activeEnergyGoalKcal, 600.0);
        expect(android.activity.exerciseGoalMinutes, isNull);
        expect(android.activity.standHourGoal, isNull);
        expect(android.activity.stoodHourIndices, [
          8,
          9,
          10,
          11,
          13,
          14,
          15,
          16,
          17,
        ]);
        expect(android.activity.ringsPaused, true);
        expect(android.activity.sevenDayTrend.length, 7);
        expect(android.activity.thirtyDayTrend.length, 14);
        expect(android.performance.runningPowerW?.value, 295);
        expect(android.performance.underwaterDepthM?.value, 14.5);
        expect(android.performance.waterTemperatureC?.value, 21.8);
        expect(android.ecgRecords.length, 1);
        expect(android.ecgRecords.first.classificationLabel, 'Sinus Rhythm');
        expect(android.ecgRecords.first.waveformUv.length, 8);
        expect(android.vitals.heartRate?.value, 74);
        expect(android.vitals.heartRateSeries.length, 4);
        expect(android.vitals.oxygenSaturationPct?.value, 98);
        expect(android.vitals.hasAlerts, true);
        expect(android.sleep?.asleepMinutes, 420);
        expect(android.sleepSegments.length, 5);
        expect(android.workouts.length, 2);
        expect(android.workouts.first.activityLabel, 'Indoor Walk');
        expect(android.workouts.first.avgHeartRateBpm, 135.0);
        expect(android.workouts.last.route?.totalPoints, 3);
        expect(android.workouts.last.route?.elevationGainMeters, 68.0);

        // Deep value equality holds for identical payloads
        final androidCopy = HealthDashboard.fromBridge({
          'connected': true,
          'healthPresent': true,
          'healthObservedAt': 1796137200000,
          'healthDashboardJson': jsonEncode(payload),
          'productType': 'Watch7,5',
        });
        expect(androidCopy, equals(android));
        expect(androidCopy.hashCode, equals(android.hashCode));

        // Desktop cached offline path (hasPair: true, connected: false -> live: false)
        final desktopCached = HealthDashboard.fromBridge({
          'hasPair': true,
          'connected': false,
          'health': {
            'schemaVersion': 2,
            'live': false,
            'updatedAtMs': 1796137200000,
            'product': 'Watch7,5',
            'dashboard': payload,
          },
        });
        expect(desktopCached, isNotNull);
        expect(desktopCached!.live, false);
        expect(desktopCached.workouts.length, 2);

        // Unpaired desktop must NEVER surface health dashboard
        expect(
          HealthDashboard.fromBridge({
            'hasPair': false,
            'connected': false,
            'health': {'dashboard': payload},
          }),
          isNull,
        );

        // Malformed Android JSON returns null safely
        expect(
          HealthDashboard.fromBridge({
            'connected': true,
            'healthPresent': true,
            'healthDashboardJson': '{not-json',
          }),
          isNull,
        );
      },
    );

    test(
      'RustBridgeTransport embeds health from snapshot with zero extra FFI calls and gates pullHealth',
      () async {
        final payload = sampleHealthDashboardPayload();
        final api = _healthCoreApi({
          'apiVersion': 1,
          'phase': 'OPERATIONAL',
          'adapterState': 'POWERED_ON',
          'epoch': 1,
          'pairId': '11111111-1111-4111-8111-111111111111',
          'watchReady': true,
          'operationalEligible': true,
          'activationConfirmed': true,
          'productType': 'Watch7,5',
          'capabilities': {
            'platform': 'linux',
            'operationalIds': true,
            'pairing': true,
            'features': {
              'health': true,
              'telemetry': true,
              'watchSettings': true,
              'softwareUpdates': true,
            },
          },
          'health': {
            'schemaVersion': 2,
            'pairId': '11111111-1111-4111-8111-111111111111',
            'live': true,
            'updatedAtMs': 1796137200000,
            'product': 'Watch7,5',
            'sleep': payload['sleep'],
            'dashboard': payload,
          },
        });

        final transport = RustBridgeTransport(api, pollInterval: null);
        final events = <Map<String, dynamic>>[];
        final sub = transport.events.listen((e) {
          if (e is Map && e['data'] is Map) {
            events.add(Map<String, dynamic>.from(e['data'] as Map));
          }
        });
        await flushMicrotasks();

        // ZERO extra FFI commands beyond 'snapshot'!
        expect(api.calls.map((c) => c['method']).toList(), ['snapshot']);
        expect(events, isNotEmpty);
        final obs = BridgeObservation.decode(events.last);
        expect(obs.healthDashboard, isNotNull);
        expect(obs.healthDashboard!.live, true);
        expect(obs.sleep?.asleepMinutes, 420);
        expect(obs.sleep?.uncoveredMinutes, 10);

        // pullHealth invokes FFI when connected & health feature enabled
        final res = await transport.invoke('pullHealth');
        expect(res['status'], 'QUEUED');
        expect(api.calls.any((c) => c['method'] == 'pullHealth'), true);

        await sub.cancel();
        transport.dispose();
      },
    );

    test(
      'RustBridgeTransport projects desktop live HR, workout wakeup, sync timestamp, and history backfill',
      () async {
        final payload = sampleHealthDashboardPayload();
        final api = _healthCoreApi({
          'apiVersion': 1,
          'phase': 'OPERATIONAL',
          'adapterState': 'POWERED_ON',
          'epoch': 1,
          'pairId': '11111111-1111-4111-8111-111111111111',
          'watchReady': true,
          'operationalEligible': true,
          'activationConfirmed': true,
          'productType': 'Watch7,5',
          'capabilities': {
            'platform': 'windows',
            'operationalIds': true,
            'pairing': true,
            'features': {
              'health': true,
              'telemetry': true,
              'watchSettings': true,
              'softwareUpdates': true,
            },
          },
          'health': {
            'schemaVersion': 2,
            'pairId': '11111111-1111-4111-8111-111111111111',
            'live': true,
            'updatedAtMs': 1796137200000,
            'product': 'Watch7,5',
            'healthHistoryStatus': 'PENDING',
            'liveHeartRateActive': true,
            'liveHeartRateBpm': 88.5,
            'liveHeartRateTimestampMs': 1796137195000,
            'liveHeartRateReceivedAtMs': 1796137199000,
            'liveHeartRateSpeculative': true,
            'watchWorkoutTriggerStatus': 'STARTED',
            'healthSyncCompletedAtMs': 1796137199500,
            'dashboard': payload,
          },
        });

        final transport = RustBridgeTransport(api, pollInterval: null);
        final events = <Map<String, dynamic>>[];
        final sub = transport.events.listen((e) {
          if (e is Map && e['data'] is Map) {
            events.add(Map<String, dynamic>.from(e['data'] as Map));
          }
        });
        await flushMicrotasks();

        final obs = BridgeObservation.decode(events.last);
        expect(obs.healthSharing.connectAvailable, false);
        expect(obs.healthSharing.historyStatus, 'PENDING');
        expect(obs.liveHeartRate.monitorActive, true);
        expect(obs.liveHeartRate.bpm, 88.5);
        expect(obs.liveHeartRate.sampleTimestampMs, 1796137195000);
        expect(obs.liveHeartRate.receivedAtMs, 1796137199000);
        expect(obs.liveHeartRate.speculative, true);
        expect(obs.liveHeartRate.workoutTriggerStatus, 'STARTED');
        expect(obs.liveHeartRate.healthSyncCompletedAtMs, 1796137199500);

        expect(
          (await transport.invoke('backfillHealthHistory'))['status'],
          'QUEUED',
        );
        expect(
          (await transport.invoke('startLiveHeartRate'))['status'],
          'STARTED',
        );
        expect(
          (await transport.invoke('triggerHeartRateMeasurement'))['status'],
          'SENT',
        );
        expect(
          (await transport.invoke('stopLiveHeartRate'))['status'],
          'STOPPED',
        );
        expect(
          api.calls.map((c) => c['method']).toList(),
          containsAll([
            'backfillHealthHistory',
            'startLiveHeartRate',
            'triggerHeartRateMeasurement',
            'stopLiveHeartRate',
          ]),
        );

        // When disconnected, all 4 desktop health commands fail closed as UNAVAILABLE and LiveHeartRateState resets
        api.state['phase'] = 'IDLE';
        api.state['watchReady'] = false;
        api.state['health'] = {
          ...(api.state['health'] as Map),
          'live': false,
          'healthHistoryStatus': 'COMPLETE',
        };
        transport.refresh();
        await flushMicrotasks();
        final offlineObs = BridgeObservation.decode(events.last);
        expect(offlineObs.liveHeartRate.monitorActive, false);
        expect(offlineObs.liveHeartRate.hasReading, false);
        expect(offlineObs.liveHeartRate.workoutTriggerStatus, 'IDLE');
        expect(offlineObs.healthSharing.historyStatus, 'COMPLETE');
        for (final method in const [
          'backfillHealthHistory',
          'startLiveHeartRate',
          'stopLiveHeartRate',
          'triggerHeartRateMeasurement',
        ]) {
          expect((await transport.invoke(method))['status'], 'UNAVAILABLE');
        }

        await sub.cancel();
        transport.dispose();
      },
    );

    test(
      'BridgeObservation decodes healthConnectGrantedCount and healthConnectTotalCount',
      () {
        final partial = BridgeObservation.decode({
          'healthConnectAvailable': true,
          'healthConnectEnabled': true,
          'healthConnectNeedsPermissions': true,
          'healthConnectGrantedCount': 14,
          'healthConnectTotalCount': 23,
          'healthConnectStatus': 'UP_TO_DATE',
        });
        expect(partial.healthSharing.connectAvailable, true);
        expect(partial.healthSharing.connectEnabled, true);
        expect(partial.healthSharing.needsPermissions, true);
        expect(partial.healthSharing.grantedPermissions, 14);
        expect(partial.healthSharing.totalPermissions, 23);

        final omitted = BridgeObservation.decode({
          'healthConnectAvailable': true,
        });
        expect(omitted.healthSharing.grantedPermissions, 0);
        expect(omitted.healthSharing.totalPermissions, 0);

        final clamped = BridgeObservation.decode({
          'healthConnectAvailable': true,
          'healthConnectGrantedCount': -3,
          'healthConnectTotalCount': -1,
        });
        expect(clamped.healthSharing.grantedPermissions, 0);
        expect(clamped.healthSharing.totalPermissions, 0);
      },
    );

    test(
      'Extended health models decode full payload and stay backwards-compatible with minimal legacy JSON',
      () {
        // 1. Minimal legacy JSON (all extended fields omitted) must parse cleanly with safe defaults
        final minimal = HealthDashboard.fromBridge({
          'connected': true,
          'healthPresent': true,
          'healthObservedAt': 1796137200000,
          'healthDashboardJson': jsonEncode({
            'schemaVersion': 2,
            'generatedAtMs': 1796137200000,
            'activity': {'dateIso': '2026-12-01', 'steps': 1234},
          }),
        });
        expect(minimal, isNotNull);
        expect(minimal!.activity.steps, 1234.0);
        expect(minimal.activity.dietaryCaffeineMg, isNull);
        expect(minimal.vitals.vitalsSevenDayTrend, isEmpty);
        expect(minimal.vitals.hypertensionEvents30d, 0);
        expect(minimal.performance.stairAscentSpeedMps, isNull);
        expect(minimal.wellness.hasAnyData, false);
        expect(minimal.sleepSevenDayTrend, isEmpty);

        // 2. Full extended payload
        final base = sampleHealthDashboardPayload();
        final fullPayload = <String, dynamic>{
          ...base,
          'activity': {
            ...(base['activity'] as Map<String, dynamic>),
            'swimmingStrokeCount': 480.0,
            'pushCount': 920.0,
            'distanceWheelchairMeters': 1200.0,
            'distanceSnowSportsMeters': 4500.0,
            'distancePaddleMeters': 1800.0,
            'distanceRowingMeters': 2600.0,
            'distanceCrossCountrySkiingMeters': 5100.0,
            'distanceSkatingMeters': 3100.0,
            'dietaryEnergyKcal': 2150.0,
            'dietaryCaffeineMg': 145.0,
          },
          'vitals': {
            ...(base['vitals'] as Map<String, dynamic>),
            'bloodGlucoseMgDl': {'tsMs': 1796130000000, 'v': 98.5},
            'basalBodyTemperatureC': {'tsMs': 1796110000000, 'v': 36.65},
            'environmentalSoundReductionDb': {'tsMs': 1796130000000, 'v': 16.0},
            'waistCircumferenceM': {'tsMs': 1796090000000, 'v': 0.82},
            'hypertensionEvents30d': 1,
            'lowCardioFitnessEvents30d': 2,
            'audioExposureEvents7d': 3,
            'headphoneAudioExposureEvents7d': 1,
            'walkingSteadinessEvents30d': 1,
            'vitalsSevenDayTrend': [
              {
                'dateIso': '2026-11-30',
                'restingHeartRateBpm': 56,
                'hrvSdnnMs': 60,
                'oxygenSaturationPct': 98,
                'respiratoryRateBpm': 14.5,
                'wristTemperatureC': 36.3,
              },
              {
                'dateIso': '2026-12-01',
                'restingHeartRateBpm': 54,
                'hrvSdnnMs': 65,
                'oxygenSaturationPct': 99,
                'respiratoryRateBpm': 14.0,
                'wristTemperatureC': 36.4,
              },
            ],
          },
          'performance': {
            ...(base['performance'] as Map<String, dynamic>),
            'stairAscentSpeedMps': {'tsMs': 1796130000000, 'v': 0.44},
            'stairDescentSpeedMps': {'tsMs': 1796130000000, 'v': 0.51},
            'rowingSpeedMps': {'tsMs': 1796130000000, 'v': 3.2},
            'crossCountrySkiingSpeedMps': {'tsMs': 1796130000000, 'v': 4.0},
            'paddleSportsSpeedMps': {'tsMs': 1796130000000, 'v': 2.1},
            'physicalEffort': {'tsMs': 1796130000000, 'v': 5.8},
          },
          'wellness': {
            'handwashingEventsToday': 5,
            'handwashingAvgDurationSec': 22.0,
            'toothbrushingEventsToday': 2,
            'menstrualFlowLatest': {'tsMs': 1796100000000, 'v': 3},
            'intermenstrualBleedingEvents30d': 1,
            'ovulationTestLatest': {'tsMs': 1796090000000, 'v': 2},
            'cervicalMucusLatest': {'tsMs': 1796090000000, 'v': 5},
            'recentSymptoms7d': {'Headache': 2, 'Fatigue': 1},
          },
          'sleepSevenDayTrend': [
            {
              'wakeDateIso': '2026-11-30',
              'asleepMinutes': 390,
              'deepMinutes': 80,
              'coreMinutes': 220,
              'remMinutes': 90,
              'awakeMinutes': 15,
            },
            {
              'wakeDateIso': '2026-12-01',
              'asleepMinutes': 420,
              'deepMinutes': 95,
              'coreMinutes': 230,
              'remMinutes': 95,
              'awakeMinutes': 20,
            },
          ],
          'workouts': [
            {
              'activityType': 46,
              'activityLabel': 'Swimming',
              'startMs': 1796122000000,
              'endMs': 1796124100000,
              'durationSeconds': 2100.0,
              'totalEnergyBurnedKcal': 380.0,
              'totalDistanceMeters': 1500.0,
              'totalSwimmingStrokeCount': 420.0,
              'totalFlightsClimbed': 18.0,
              'avgHeartRateBpm': 142.0,
              'maxHeartRateBpm': 164.0,
            },
          ],
        };

        final full = HealthDashboard.fromBridge({
          'connected': true,
          'healthPresent': true,
          'healthObservedAt': 1796137200000,
          'healthDashboardJson': jsonEncode(fullPayload),
          'productType': 'Watch7,5',
        })!;
        expect(full.activity.swimmingStrokeCount, 480.0);
        expect(full.activity.dietaryCaffeineMg, 145.0);
        expect(full.vitals.bloodGlucoseMgDl?.value, 98.5);
        expect(full.vitals.basalBodyTemperatureC?.value, 36.65);
        expect(full.vitals.environmentalSoundReductionDb?.value, 16.0);
        expect(full.vitals.waistCircumferenceM?.value, 0.82);
        expect(full.vitals.hypertensionEvents30d, 1);
        expect(full.vitals.vitalsSevenDayTrend.length, 2);
        expect(full.performance.stairAscentSpeedMps?.value, 0.44);
        expect(full.performance.physicalEffort?.value, 5.8);
        expect(full.wellness.handwashingEventsToday, 5);
        expect(full.wellness.handwashingAvgDurationSec, 22.0);
        expect(full.wellness.recentSymptoms7d['Headache'], 2);
        expect(full.sleepSevenDayTrend.length, 2);
        expect(full.workouts.first.totalSwimmingStrokeCount, 420.0);
        expect(full.workouts.first.totalFlightsClimbed, 18.0);
      },
    );

    test(
      'HealthObservationCache & SoftwareUpdateObservationCache reuse identical wire payloads',
      () {
        final healthCache = HealthObservationCache();
        final suCache = SoftwareUpdateObservationCache();
        final healthJson = jsonEncode({
          'schemaVersion': 2,
          'generatedAtMs': 1700000000000,
          'counts': {'quantity': 10, 'category': 2, 'workout': 1},
          'activity': {'activeEnergyKcal': 450, 'steps': 5200},
        });
        final payload1 = {
          'connected': true,
          'healthPresent': true,
          'healthObservedAt': 1700000000000,
          'productType': 'Watch7,5',
          'healthDashboardJson': healthJson,
        };
        final first = healthCache.decode(payload1);
        final second = healthCache.decode({...payload1, 'batteryLevel': 84});
        expect(first, isNotNull);
        expect(identical(first, second), isTrue);

        final updated = healthCache.decode({
          ...payload1,
          'healthDashboardJson': jsonEncode({
            'schemaVersion': 2,
            'generatedAtMs': 1700000060000,
            'counts': {'quantity': 12, 'category': 2, 'workout': 1},
            'activity': {'activeEnergyKcal': 480, 'steps': 5500},
          }),
        });
        expect(identical(first, updated), isFalse);
        expect(updated?.activity.steps, 5500);

        const pair = '11111111-1111-4111-8111-111111111111';
        const epoch = '22222222-2222-4222-8222-222222222222';
        final suJson = jsonEncode({
          'pairId': pair,
          'epoch': epoch,
          'known': true,
          'phase': 'IDLE',
          'observedAt': 100000,
          'scanCompleted': true,
          'installAttempted': false,
          'stalled': false,
          'termsAccepted': true,
          'installedVersion': '26.2',
          'installedBuild': '23S303',
        });
        final suPayload = {
          'features': {'softwareUpdates': true},
          'connected': true,
          'pairId': pair,
          'faceCollectionEpoch': epoch,
          'softwareUpdateJson': suJson,
        };
        final su1 = suCache.decode(suPayload);
        final su2 = suCache.decode({...suPayload, 'batteryLevel': 77});
        expect(su1.known, isTrue);
        expect(identical(su1, su2), isTrue);
      },
    );
  });

  group('HealthExportService (JSON, CSV, GPX, Apple Health XML)', () {
    test(
      'HealthExportService generates clean JSON and RFC-4180 CSV without UUIDs',
      () {
        final dashboard = HealthDashboard.fromBridge({
          'connected': true,
          'healthPresent': true,
          'healthObservedAt': 1796137200000,
          'healthDashboardJson': jsonEncode(sampleHealthDashboardPayload()),
        })!;

        final jsonStr = HealthExportService.toJsonString(
          dashboard,
          exportedAt: DateTime.utc(2026, 12, 1, 15, 0, 0),
        );
        final parsed = jsonDecode(jsonStr) as Map<String, dynamic>;
        expect(parsed['schemaVersion'], 2);
        expect(parsed['exportedAtUtc'], '2026-12-01T15:00:00.000Z');
        expect((parsed['workouts'] as List).length, 2);
        expect((parsed['sleep']['segments'] as List).length, 5);

        final csv = HealthExportService.toCsvString(dashboard);
        expect(
          csv.startsWith('category,metric,timestamp_utc,value,unit,extra'),
          true,
        );
        expect(csv.contains('activity,active_energy,'), true);
        expect(csv.contains('vital,heart_rate_latest,'), true);
        expect(csv.contains('heart_rate_series,heart_rate,'), true);
        expect(csv.contains('sleep_segment,deep,'), true);
        expect(csv.contains('performance,running_power,'), true);
        expect(csv.contains('ecg,Sinus Rhythm,'), true);
        expect(csv.contains('workout,Indoor Walk,'), true);
        expect(csv.contains('route_points=3;elev_gain_m=68'), true);

        final gpx = HealthExportService.toGpxString(dashboard.workouts.last);
        expect(gpx.contains('xmlns="http://www.topografix.com/GPX/1/1"'), true);
        expect(gpx.contains('<name>Running</name>'), true);
        expect(gpx.contains('<trkpt lat="37.331800" lon="-122.031200">'), true);
        expect(gpx.contains('<ele>93.0</ele>'), true);
      },
    );

    test(
      'HealthExportService generates valid Apple Health export.xml and formula-safe complete CSV',
      () {
        final basePayload = sampleHealthDashboardPayload();
        final dashboard = HealthDashboard.fromBridge({
          'connected': true,
          'healthPresent': true,
          'healthObservedAt': 1796137200000,
          'productType': 'Watch7,5 <&"test">',
          'healthDashboardJson': jsonEncode({
            ...basePayload,
            'activity': {
              ...(basePayload['activity'] as Map<String, dynamic>),
              'dietaryCaffeineMg': 120.0,
            },
            'vitals': {
              ...(basePayload['vitals'] as Map<String, dynamic>),
              'bloodGlucoseMgDl': {'tsMs': 1796130000000, 'v': 95.0},
              'hypertensionEvents30d': 1,
              'vitalsSevenDayTrend': [
                {
                  'dateIso': '2026-12-01',
                  'restingHeartRateBpm': 55,
                  'hrvSdnnMs': 62,
                },
              ],
            },
            'wellness': {
              'handwashingEventsToday': 4,
              'handwashingAvgDurationSec': 21.0,
              'recentSymptoms7d': {'=CMD|Headache': 2},
            },
            'sleepSevenDayTrend': [
              {
                'wakeDateIso': '2026-12-01',
                'asleepMinutes': 420,
                'deepMinutes': 95,
                'coreMinutes': 230,
                'remMinutes': 95,
                'awakeMinutes': 20,
              },
            ],
            'workouts': [
              {
                'activityType': 46,
                'activityLabel': '=SUM(A1:A2)',
                'startMs': 1796122000000,
                'endMs': 1796124100000,
                'durationSeconds': 1800.0,
                'totalEnergyBurnedKcal': 310.0,
                'totalDistanceMeters': 1200.0,
                'totalSwimmingStrokeCount': 380.0,
                'totalFlightsClimbed': 6.0,
                'avgHeartRateBpm': 138.0,
                'maxHeartRateBpm': 162.0,
              },
            ],
          }),
        })!;

        // 1. Apple Health export.xml validation
        final xml = HealthExportService.toAppleHealthXmlString(
          dashboard,
          exportedAt: DateTime.utc(2026, 12, 1, 15, 0, 0),
          locale: 'en',
        );
        expect(xml.startsWith('<?xml version="1.0" encoding="UTF-8"?>'), true);
        expect(xml.contains('<HealthData locale="en_US">'), true);
        expect(
          xml.contains('<ExportDate value="2026-12-01 15:00:00 +0000"/>'),
          true,
        );
        expect(
          xml.contains(
            'sourceName="Apple Watch (Watch7,5 &lt;&amp;&quot;test&quot;&gt;)"',
          ),
          true,
        );
        expect(xml.contains('HKQuantityTypeIdentifierStepCount'), true);
        expect(xml.contains('HKQuantityTypeIdentifierBloodGlucose'), true);
        expect(xml.contains('HKQuantityTypeIdentifierDietaryCaffeine'), true);
        expect(xml.contains('HKCategoryTypeIdentifierSleepAnalysis'), true);
        expect(xml.contains('HKCategoryValueSleepAnalysisAsleepDeep'), true);
        expect(
          xml.contains('workoutActivityType="HKWorkoutActivityTypeSwimming"'),
          true,
        );
        expect(
          xml.contains('HKQuantityTypeIdentifierSwimmingStrokeCount'),
          true,
        );
        expect(
          xml.contains('<ActivitySummary dateComponents="2026-11-18"'),
          true,
        );
        expect(xml.trimRight().endsWith('</HealthData>'), true);
        // Zero raw UUIDs
        expect(
          RegExp(
            r'[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}',
          ).hasMatch(xml),
          false,
        );

        // 2. Complete CSV + formula-injection defense
        final csv = HealthExportService.toCsvString(dashboard);
        expect(csv.contains('activity_30d,daily_summary,'), true);
        expect(csv.contains('activity,dietary_caffeine,'), true);
        expect(csv.contains('vital,blood_glucose,'), true);
        expect(csv.contains('vital_alert,hypertension,'), true);
        expect(csv.contains('vitals_7d,daily_vitals,2026-12-01'), true);
        expect(csv.contains('wellness,handwashing_today,'), true);
        expect(csv.contains('sleep_7d,nightly_summary,2026-12-01'), true);
        expect(csv.contains('swim_strokes=380;flights_climbed=6'), true);
        // Formula strings starting with '=' are prefixed with "'" to prevent spreadsheet formula execution
        expect(csv.contains("workout,'=SUM(A1:A2),"), true);
        expect(csv.contains("symptom_7d,'=CMD|Headache,"), true);
      },
    );

    test(
      'HealthExportService Apple Health XML preserves 4-decimal precision for fractional percentages and meters',
      () {
        const ts = 1796137200000;
        const dashboard = HealthDashboard(
          generatedAtMs: ts,
          live: true,
          product: 'Watch7,5',
          vitals: VitalsDashboard(
            oxygenSaturationPct: TimedMetricPoint(timestampMs: ts, value: 97.5),
            bodyFatPct: TimedMetricPoint(timestampMs: ts, value: 18.25),
            heightM: TimedMetricPoint(timestampMs: ts, value: 1.755),
            waistCircumferenceM: TimedMetricPoint(
              timestampMs: ts,
              value: 0.8128,
            ),
          ),
          performance: PerformanceDashboard(
            afibBurdenPct: TimedMetricPoint(timestampMs: ts, value: 0.4),
            walkingDoubleSupportPct: TimedMetricPoint(
              timestampMs: ts,
              value: 26.75,
            ),
            walkingAsymmetryPct: TimedMetricPoint(timestampMs: ts, value: 0.4),
            walkingSteadinessPct: TimedMetricPoint(
              timestampMs: ts,
              value: 94.5,
            ),
          ),
        );

        final xml = HealthExportService.toAppleHealthXmlString(
          dashboard,
          exportedAt: DateTime.utc(2026, 12, 1, 15, 0, 0),
        );

        expect(
          RegExp(
            r'<Record type="HKQuantityTypeIdentifierOxygenSaturation"[^>]*value="0\.975"/>',
          ).hasMatch(xml),
          true,
        );
        expect(
          RegExp(
            r'<Record type="HKQuantityTypeIdentifierBodyFatPercentage"[^>]*value="0\.1825"/>',
          ).hasMatch(xml),
          true,
        );
        expect(
          RegExp(
            r'<Record type="HKQuantityTypeIdentifierHeight"[^>]*value="1\.755"/>',
          ).hasMatch(xml),
          true,
        );
        expect(
          RegExp(
            r'<Record type="HKQuantityTypeIdentifierWaistCircumference"[^>]*value="0\.8128"/>',
          ).hasMatch(xml),
          true,
        );
        expect(
          RegExp(
            r'<Record type="HKQuantityTypeIdentifierAtrialFibrillationBurden"[^>]*value="0\.004"/>',
          ).hasMatch(xml),
          true,
        );
        expect(
          RegExp(
            r'<Record type="HKQuantityTypeIdentifierWalkingDoubleSupportPercentage"[^>]*value="0\.2675"/>',
          ).hasMatch(xml),
          true,
        );
        expect(
          RegExp(
            r'<Record type="HKQuantityTypeIdentifierWalkingAsymmetryPercentage"[^>]*value="0\.004"/>',
          ).hasMatch(xml),
          true,
        );
        expect(
          RegExp(
            r'<Record type="HKQuantityTypeIdentifierAppleWalkingSteadiness"[^>]*value="0\.945"/>',
          ).hasMatch(xml),
          true,
        );
      },
    );

    test(
      'HealthExportService Apple Health XML emits official HKCategoryValue strings for cycle records and skips unknown codes',
      () {
        const ts = 1796137200000;
        const knownDashboard = HealthDashboard(
          generatedAtMs: ts,
          live: true,
          wellness: WellnessDashboard(
            menstrualFlowLatest: TimedCategoryPoint(timestampMs: ts, value: 3),
            ovulationTestLatest: TimedCategoryPoint(timestampMs: ts, value: 2),
            cervicalMucusLatest: TimedCategoryPoint(timestampMs: ts, value: 5),
          ),
        );

        final knownXml = HealthExportService.toAppleHealthXmlString(
          knownDashboard,
          exportedAt: DateTime.utc(2026, 12, 1, 15, 0, 0),
        );
        expect(
          RegExp(
            r'<Record type="HKCategoryTypeIdentifierMenstrualFlow"[^>]*value="HKCategoryValueMenstrualFlowMedium"/>',
          ).hasMatch(knownXml),
          true,
        );
        expect(
          RegExp(
            r'<Record type="HKCategoryTypeIdentifierOvulationTestResult"[^>]*value="HKCategoryValueOvulationTestResultLuteinizingHormoneSurge"/>',
          ).hasMatch(knownXml),
          true,
        );
        expect(
          RegExp(
            r'<Record type="HKCategoryTypeIdentifierCervicalMucusQuality"[^>]*value="HKCategoryValueCervicalMucusQualityEggWhite"/>',
          ).hasMatch(knownXml),
          true,
        );
        expect(knownXml.contains('value="3"'), false);
        expect(knownXml.contains('value="2"'), false);
        expect(knownXml.contains('value="5"'), false);

        const unknownDashboard = HealthDashboard(
          generatedAtMs: ts,
          live: true,
          wellness: WellnessDashboard(
            menstrualFlowLatest: TimedCategoryPoint(timestampMs: ts, value: 99),
            ovulationTestLatest: TimedCategoryPoint(timestampMs: ts, value: 0),
            cervicalMucusLatest: TimedCategoryPoint(timestampMs: ts, value: 42),
          ),
        );

        final unknownXml = HealthExportService.toAppleHealthXmlString(
          unknownDashboard,
          exportedAt: DateTime.utc(2026, 12, 1, 15, 0, 0),
        );
        expect(
          unknownXml.contains('HKCategoryTypeIdentifierMenstrualFlow'),
          false,
        );
        expect(
          unknownXml.contains('HKCategoryTypeIdentifierOvulationTestResult'),
          false,
        );
        expect(
          unknownXml.contains('HKCategoryTypeIdentifierCervicalMucusQuality'),
          false,
        );
      },
    );

    test(
      'HealthExportService guards non-finite NaN/Infinity values across XML and CSV and keeps non-finite workout stats self-closed',
      () {
        const ts = 1796137200000;
        const dashboardWithTrend = HealthDashboard(
          generatedAtMs: ts,
          live: true,
          activity: ActivityDashboard(
            dateIso: '2026-12-01',
            activeEnergyKcal: double.nan,
            exerciseMinutes: double.infinity,
            steps: double.negativeInfinity,
            standHours: 9,
            activeEnergyGoalKcal: double.nan,
            exerciseGoalMinutes: double.infinity,
            standHourGoal: 12,
            sevenDayTrend: [
              DailyActivityPoint(
                dateIso: '2026-12-01',
                activeEnergyKcal: double.nan,
                exerciseMinutes: double.infinity,
                standHours: 9,
                steps: double.nan,
                distanceMeters: double.negativeInfinity,
              ),
            ],
          ),
          workouts: [
            // Valid duration, but every stat is non-finite -> must stay cleanly self-closed (`/>`)
            WorkoutItem(
              activityType: 37,
              activityLabel: 'Running',
              startMs: ts - 1800000,
              endMs: ts,
              durationSeconds: 1800.0,
              totalEnergyBurnedKcal: double.nan,
              totalDistanceMeters: double.infinity,
              avgHeartRateBpm: double.nan,
              maxHeartRateBpm: double.infinity,
              totalSwimmingStrokeCount: double.infinity,
              totalFlightsClimbed: double.negativeInfinity,
            ),
            // Non-finite and non-positive durations -> must be skipped from XML
            WorkoutItem(
              activityType: 46,
              activityLabel: 'Swimming',
              startMs: ts - 3600000,
              endMs: ts - 1800000,
              durationSeconds: double.nan,
            ),
            WorkoutItem(
              activityType: 13,
              activityLabel: 'Cycling',
              startMs: ts - 3600000,
              endMs: ts - 1800000,
              durationSeconds: double.infinity,
            ),
            WorkoutItem(
              activityType: 52,
              activityLabel: 'Walking',
              startMs: ts - 3600000,
              endMs: ts - 3600000,
              durationSeconds: 0.0,
            ),
          ],
        );

        final xml = HealthExportService.toAppleHealthXmlString(
          dashboardWithTrend,
          exportedAt: DateTime.utc(2026, 12, 1, 15, 0, 0),
        );
        final csv = HealthExportService.toCsvString(dashboardWithTrend);

        expect(xml.contains('NaN'), false);
        expect(xml.contains('Infinity'), false);
        expect(csv.contains('NaN'), false);
        expect(csv.contains('Infinity'), false);

        // Non-finite/zero-duration workouts are skipped
        expect(xml.contains('HKWorkoutActivityTypeSwimming'), false);
        expect(xml.contains('HKWorkoutActivityTypeCycling'), false);
        expect(xml.contains('HKWorkoutActivityTypeWalking'), false);

        // Running workout with only non-finite stats stays cleanly self-closed with no children
        expect(
          RegExp(
            r'<Workout workoutActivityType="HKWorkoutActivityTypeRunning"[^>]*/>',
          ).hasMatch(xml),
          true,
        );
        expect(xml.contains('</Workout>'), false);
        expect(xml.contains('<WorkoutStatistics'), false);

        // Trend ActivitySummary safely defaults non-finite fields and goals to 0
        expect(
          xml.contains(
            '<ActivitySummary dateComponents="2026-12-01" '
            'activeEnergyBurned="0" activeEnergyBurnedGoal="0" '
            'activeEnergyBurnedUnit="kcal" appleExerciseTime="0" '
            'appleExerciseTimeGoal="0" appleStandHours="9" appleStandHoursGoal="12"/>',
          ),
          true,
        );

        // Also verify today-only ActivitySummary fallback (no 7d/30d trend) guards non-finite fields
        const todayOnlyDashboard = HealthDashboard(
          generatedAtMs: ts,
          live: true,
          activity: ActivityDashboard(
            dateIso: '2026-12-01',
            activeEnergyKcal: double.infinity,
            exerciseMinutes: double.nan,
            standHours: 7,
            activeEnergyGoalKcal: double.negativeInfinity,
            exerciseGoalMinutes: double.nan,
            standHourGoal: 12,
          ),
        );
        final todayXml = HealthExportService.toAppleHealthXmlString(
          todayOnlyDashboard,
          exportedAt: DateTime.utc(2026, 12, 1, 15, 0, 0),
        );
        expect(todayXml.contains('NaN'), false);
        expect(todayXml.contains('Infinity'), false);
        expect(
          todayXml.contains(
            '<ActivitySummary dateComponents="2026-12-01" '
            'activeEnergyBurned="0" activeEnergyBurnedGoal="0" '
            'activeEnergyBurnedUnit="kcal" appleExerciseTime="0" '
            'appleExerciseTimeGoal="0" appleStandHours="7" appleStandHoursGoal="12"/>',
          ),
          true,
        );
      },
    );
  });

  group('HealthJson safe parsing helpers', () {
    test(
      'nonNegativeInt and positiveInt reject invalid, fractional, and non-finite values',
      () {
        expect(HealthJson.nonNegativeInt(0), 0);
        expect(HealthJson.nonNegativeInt(42), 42);
        expect(HealthJson.nonNegativeInt(7.0), 7);
        expect(HealthJson.nonNegativeInt(-1), isNull);
        expect(HealthJson.nonNegativeInt(7.5), isNull);
        expect(HealthJson.nonNegativeInt(double.nan), isNull);
        expect(HealthJson.nonNegativeInt(double.infinity), isNull);
        expect(HealthJson.nonNegativeInt('42'), isNull);
        expect(HealthJson.nonNegativeInt(null), isNull);

        expect(HealthJson.positiveInt(0), isNull);
        expect(HealthJson.positiveInt(-3), isNull);
        expect(HealthJson.positiveInt(1), 1);
        expect(HealthJson.positiveInt(12.0), 12);
      },
    );

    test(
      'finiteDouble, nonNegativeDouble, and positiveDouble enforce numeric bounds',
      () {
        expect(HealthJson.finiteDouble(-4.5), -4.5);
        expect(HealthJson.finiteDouble(0), 0.0);
        expect(HealthJson.finiteDouble(double.nan), isNull);
        expect(HealthJson.finiteDouble(double.negativeInfinity), isNull);
        expect(HealthJson.finiteDouble('1.2'), isNull);

        expect(HealthJson.nonNegativeDouble(0), 0.0);
        expect(HealthJson.nonNegativeDouble(1.25), 1.25);
        expect(HealthJson.nonNegativeDouble(-0.01), isNull);

        expect(HealthJson.positiveDouble(0), isNull);
        expect(HealthJson.positiveDouble(-1), isNull);
        expect(HealthJson.positiveDouble(0.5), 0.5);
      },
    );

    test(
      'optionalString, trimmedNonEmptyString, and boundedList decode cleanly',
      () {
        expect(HealthJson.optionalString('abc'), 'abc');
        expect(HealthJson.optionalString(123), isNull);

        expect(HealthJson.trimmedNonEmptyString('  Run  '), 'Run');
        expect(HealthJson.trimmedNonEmptyString('   '), isNull);
        expect(HealthJson.trimmedNonEmptyString(42), isNull);

        final parsed = HealthJson.boundedList<int>(
          [1, 'bad', 2, 3, 4],
          3,
          HealthJson.nonNegativeInt,
        );
        expect(parsed, [1, 2]);
        expect(() => parsed.add(9), throwsUnsupportedError);
        expect(
          HealthJson.boundedList<int>(
            'not-a-list',
            5,
            HealthJson.nonNegativeInt,
          ),
          isEmpty,
        );
      },
    );
  });

  group('HealthFormat helpers', () {
    test('formats minutes, numbers, clocks, and clamps progress safely', () {
      expect(HealthFormat.formatMinutes(-5), '0m');
      expect(HealthFormat.formatMinutes(0), '0m');
      expect(HealthFormat.formatMinutes(45), '45m');
      expect(HealthFormat.formatMinutes(120), '2h');
      expect(HealthFormat.formatMinutes(135), '2h 15m');

      expect(HealthFormat.compactNumber(72.0), '72');
      expect(HealthFormat.compactNumber(72.45), '72.5');
      expect(HealthFormat.compactNumber(1.234, decimals: 2), '1.23');

      expect(HealthFormat.clock(0), '—');
      expect(HealthFormat.clock(-10), '—');
      expect(
        HealthFormat.clock(1796137200000),
        matches(RegExp(r'^\d{2}:\d{2}$')),
      );

      expect(HealthFormat.safeProgress(50, 100), 0.5);
      expect(HealthFormat.safeProgress(200, 100), 1.0);
      expect(HealthFormat.safeProgress(200, 100, max: 1.5), 1.5);
      expect(HealthFormat.safeProgress(50, 0), 0.0);
      expect(HealthFormat.safeProgress(double.nan, 100), 0.0);
      expect(HealthFormat.safeProgress(50, double.infinity), 0.0);
    });
  });
}
