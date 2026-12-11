import 'dart:async';
import 'dart:convert';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/l10n/generated/app_localizations.dart';
import 'package:apple_watch_companion/models/health_dashboard.dart';
import 'package:apple_watch_companion/models/watch_face.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/health_activity_screen.dart';
import 'package:apple_watch_companion/services/bridge_observation.dart';
import 'package:apple_watch_companion/services/bridge_transport.dart';
import 'package:apple_watch_companion/services/health_export_service.dart';
import 'package:apple_watch_companion/services/rust/rust_bridge_transport.dart';
import 'package:apple_watch_companion/services/rust/rust_core_api.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/services/watch_face_api_service.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/ios26_controls.dart';

Map<String, dynamic> _sampleDashboardPayload() => {
  'schemaVersion': 2,
  'generatedAtMs': 1796137200000,
  'timeZone': 'UTC',
  'peerBuild': '23S620',
  'counts': {
    'quantity': 42,
    'category': 18,
    'workouts': 2,
    'retired': 1,
    'tombstones': 1,
    'unrecognized': 0,
  },
  'activity': {
    'dateIso': '2026-12-01',
    'activeEnergyKcal': 485.0,
    'basalEnergyKcal': 1420.0,
    'exerciseMinutes': 34.0,
    'standHours': 9,
    'stoodHourIndices': [8, 9, 10, 11, 13, 14, 15, 16, 17],
    'steps': 8420.0,
    'distanceWalkingRunningMeters': 6250.0,
    'flightsClimbed': 12.0,
    'timeInDaylightMinutes': 45.0,
    'mindfulMinutes': 10.0,
    'activeEnergyGoalKcal': 600.0,
    // exerciseGoalMinutes & standHourGoal intentionally omitted to verify observed-only goals!
    'ringsPaused': true,
    'sevenDayTrend': [
      {'dateIso': '2026-11-25', 'activeEnergyKcal': 520, 'exerciseMinutes': 30, 'standHours': 11, 'steps': 7800, 'distanceMeters': 5600},
      {'dateIso': '2026-11-26', 'activeEnergyKcal': 610, 'exerciseMinutes': 45, 'standHours': 12, 'steps': 9400, 'distanceMeters': 6900},
      {'dateIso': '2026-11-27', 'activeEnergyKcal': 440, 'exerciseMinutes': 22, 'standHours': 9, 'steps': 6100, 'distanceMeters': 4200},
      {'dateIso': '2026-11-28', 'activeEnergyKcal': 710, 'exerciseMinutes': 55, 'standHours': 13, 'steps': 11200, 'distanceMeters': 8400},
      {'dateIso': '2026-11-29', 'activeEnergyKcal': 390, 'exerciseMinutes': 18, 'standHours': 8, 'steps': 5300, 'distanceMeters': 3800},
      {'dateIso': '2026-11-30', 'activeEnergyKcal': 580, 'exerciseMinutes': 40, 'standHours': 12, 'steps': 8900, 'distanceMeters': 6500},
      {'dateIso': '2026-12-01', 'activeEnergyKcal': 485, 'exerciseMinutes': 34, 'standHours': 9, 'steps': 8420, 'distanceMeters': 6250},
    ],
    'thirtyDayTrend': List.generate(
      14,
      (i) => {
        'dateIso': '2026-11-${(18 + i).toString().padLeft(2, '0')}',
        'activeEnergyKcal': 400 + i * 25,
        'exerciseMinutes': 25 + i,
        'standHours': 10,
        'steps': 7000 + i * 200,
        'distanceMeters': 5000 + i * 150,
      },
    ),
  },
  'performance': {
    'runningPowerW': {'tsMs': 1796130000000, 'v': 295},
    'runningSpeedMps': {'tsMs': 1796130000000, 'v': 3.5},
    'underwaterDepthM': {'tsMs': 1796100000000, 'v': 14.5},
    'waterTemperatureC': {'tsMs': 1796100000000, 'v': 21.8},
    'walkingSteadinessPct': {'tsMs': 1796100000000, 'v': 94},
    'workoutEffortScore': {'tsMs': 1796124100000, 'v': 7},
  },
  'ecg': [
    {
      'classificationCode': 3,
      'classificationLabel': 'Sinus Rhythm',
      'startMs': 1796131000000,
      'endMs': 1796131030000,
      'averageHeartRateBpm': 66.0,
      'symptomsStatus': 1,
      'samplingFrequencyHz': 512.0,
      'totalVoltageSamples': 15360,
      'waveformUv': [12.0, -40.0, 280.0, -110.0, 35.0, 15.0, 310.0, -90.0],
    },
  ],
  'vitals': {
    'heartRate': {'tsMs': 1796137100000, 'v': 74},
    'heartRateTodayMin': 54,
    'heartRateTodayMax': 148,
    'heartRateTodayAvg': 78,
    'heartRateSeries': [
      {'tsMs': 1796100000000, 'v': 58},
      {'tsMs': 1796112000000, 'v': 72},
      {'tsMs': 1796124000000, 'v': 142},
      {'tsMs': 1796137100000, 'v': 74},
    ],
    'restingHeartRateBpm': {'tsMs': 1796100000000, 'v': 55},
    'walkingHeartRateAvgBpm': {'tsMs': 1796120000000, 'v': 96},
    'heartRateRecoveryBpm': {'tsMs': 1796125000000, 'v': 34},
    'hrvSdnnMs': {'tsMs': 1796105000000, 'v': 62},
    'oxygenSaturationPct': {'tsMs': 1796108000000, 'v': 98},
    'oxygenSaturationTodayMin': 96,
    'oxygenSaturationTodayMax': 99,
    'respiratoryRateBpm': {'tsMs': 1796102000000, 'v': 14.5},
    'wristTemperatureC': {'tsMs': 1796100000000, 'v': 36.4},
    'vo2Max': {'tsMs': 1796000000000, 'v': 49.2},
    'bloodPressureSystolicMmHg': {'tsMs': 1796110000000, 'v': 118},
    'bloodPressureDiastolicMmHg': {'tsMs': 1796110000000, 'v': 76},
    'environmentalAudioDb': {'tsMs': 1796130000000, 'v': 61},
    'bodyMassKg': {'tsMs': 1796090000000, 'v': 78.5},
    'highHeartRateEvents7d': 1,
    'lowHeartRateEvents7d': 0,
    'irregularRhythmEvents7d': 0,
    'sleepApneaEvents7d': 0,
  },
  'sleep': {
    'present': true,
    'inBedPresent': true,
    'overflow': false,
    'sessionStartMs': 1796083200000,
    'sessionEndMs': 1796110200000,
    'asleepMinutes': 420,
    'awakeMinutes': 20,
    'coreMinutes': 230,
    'deepMinutes': 95,
    'remMinutes': 95,
    'asleepUnspecifiedMinutes': 0,
    'inBedMinutes': 450,
    'windowMinutes': 450,
    'maskedUnionMinutes': 440,
    'uncoveredMinutes': 10,
    'overlapMinutes': 0,
    'sleepDayBoundaryHour': 18,
    'wakeDateIso': '2026-12-01',
    'boundaryStartDateIso': '2026-11-30',
    'segments': [
      {'stage': 3, 'startMs': 1796083200000, 'endMs': 1796090400000},
      {'stage': 4, 'startMs': 1796090400000, 'endMs': 1796096100000},
      {'stage': 2, 'startMs': 1796096100000, 'endMs': 1796097300000},
      {'stage': 5, 'startMs': 1796097300000, 'endMs': 1796103000000},
      {'stage': 3, 'startMs': 1796103000000, 'endMs': 1796110200000},
    ],
  },
  'workouts': [
    {
      'activityType': 52,
      'activityLabel': 'Indoor Walk',
      'startMs': 1796122000000,
      'endMs': 1796124100000,
      'durationSeconds': 2100.0,
      'totalEnergyBurnedKcal': 225.0,
      'totalDistanceMeters': 3100.0,
      'avgHeartRateBpm': 135.0,
      'maxHeartRateBpm': 150.0,
    },
    {
      'activityType': 37,
      'activityLabel': 'Running',
      'startMs': 1796040000000,
      'endMs': 1796042400000,
      'durationSeconds': 2400.0,
      'totalEnergyBurnedKcal': 410.0,
      'totalDistanceMeters': 6500.0,
      'avgHeartRateBpm': 154.0,
      'maxHeartRateBpm': 174.0,
      'route': {
        'totalPoints': 3,
        'elevationGainMeters': 68.0,
        'minAltitudeMeters': 25.0,
        'maxAltitudeMeters': 93.0,
        'points': [
          [1796040010000, 37.331800, -122.031200, 25.0],
          [1796041200000, 37.334000, -122.029000, 93.0],
          [1796042390000, 37.336500, -122.026500, 62.0],
        ],
      },
    },
  ],
};

final class _FakeCoreApi implements CoreApi {
  final List<Map<String, dynamic>> commands = [];
  Map<String, dynamic> snapshot;

  _FakeCoreApi(this.snapshot);

  @override
  Map<String, dynamic> command(Map<String, dynamic> request) {
    commands.add(Map<String, dynamic>.from(request));
    return switch (request['method']) {
      'snapshot' => snapshot,
      'pullHealth' || 'backfillHealthHistory' => const {'status': 'QUEUED'},
      'startLiveHeartRate' => const {'status': 'STARTED'},
      'stopLiveHeartRate' => const {'status': 'STOPPED'},
      'triggerHeartRateMeasurement' => const {'status': 'SENT'},
      _ => const {'status': 'OK'},
    };
  }
}

final class _FakeTransport implements BridgeTransport {
  final List<String> invoked = [];
  final StreamController<dynamic> controller = StreamController.broadcast();

  @override
  Stream<dynamic> get events => controller.stream;

  @override
  Future<dynamic> invoke(String method, [Map<String, dynamic>? args]) async {
    invoked.add(method);
    return {
      'status': switch (method) {
        'setHealthConnectExport' when args?['value'] == true => 'STORED',
        'requestHealthConnectPermissions' => 'OPENED',
        _ => 'QUEUED',
      },
    };
  }
}

final class _NoNetworkFaces extends WatchFaceApiService {
  @override
  Future<List<WatchFace>> loadCachedFaces() async => [];

  @override
  Future<List<WatchFace>> fetchRemoteFaces({String endpoint = ''}) async => [];
}

void main() {
  test('HealthDashboard.fromBridge decodes Android JSON and Desktop snapshot shapes cleanly', () {
    final payload = _sampleDashboardPayload();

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
    expect(android.activity.stoodHourIndices, [8, 9, 10, 11, 13, 14, 15, 16, 17]);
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
  });

  test('RustBridgeTransport embeds health from snapshot with zero extra FFI calls and gates pullHealth', () async {
    final payload = _sampleDashboardPayload();
    final api = _FakeCoreApi({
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
    await Future<void>.delayed(Duration.zero);

    // ZERO extra FFI commands beyond 'snapshot'!
    expect(api.commands.map((c) => c['method']).toList(), ['snapshot']);
    expect(events, isNotEmpty);
    final obs = BridgeObservation.decode(events.last);
    expect(obs.healthDashboard, isNotNull);
    expect(obs.healthDashboard!.live, true);
    expect(obs.sleep?.asleepMinutes, 420);
    expect(obs.sleep?.uncoveredMinutes, 10);

    // pullHealth invokes FFI when connected & health feature enabled
    final res = await transport.invoke('pullHealth');
    expect(res['status'], 'QUEUED');
    expect(api.commands.any((c) => c['method'] == 'pullHealth'), true);

    await sub.cancel();
    transport.dispose();
  });

  test('RustBridgeTransport projects Phase 4 desktop live HR, workout wakeup, sync timestamp, and history backfill', () async {
    final payload = _sampleDashboardPayload();
    final api = _FakeCoreApi({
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
    await Future<void>.delayed(Duration.zero);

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

    expect((await transport.invoke('backfillHealthHistory'))['status'], 'QUEUED');
    expect((await transport.invoke('startLiveHeartRate'))['status'], 'STARTED');
    expect((await transport.invoke('triggerHeartRateMeasurement'))['status'], 'SENT');
    expect((await transport.invoke('stopLiveHeartRate'))['status'], 'STOPPED');
    expect(
      api.commands.map((c) => c['method']).toList(),
      containsAll([
        'backfillHealthHistory',
        'startLiveHeartRate',
        'triggerHeartRateMeasurement',
        'stopLiveHeartRate',
      ]),
    );

    // When disconnected, all 4 desktop health commands fail closed as UNAVAILABLE and LiveHeartRateState resets
    api.snapshot = {
      ...api.snapshot,
      'phase': 'IDLE',
      'watchReady': false,
      'health': {
        ...(api.snapshot['health'] as Map),
        'live': false,
        'healthHistoryStatus': 'COMPLETE',
      },
    };
    transport.refresh();
    await Future<void>.delayed(Duration.zero);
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
  });

  testWidgets('Desktop HealthSharingScreen exposes Watch history backfill without Android Health Connect', (
    tester,
  ) async {
    SharedPreferences.setMockInitialValues({});
    final prefs = await SharedPreferences.getInstance();
    final transport = _FakeTransport();
    final bridge = WatchBridgeService(transport: transport);
    final provider = WatchProvider(
      storage: SettingsStorage(prefs),
      bridge: bridge,
      apiService: _NoNetworkFaces(),
    );
    addTearDown(() async {
      provider.dispose();
      bridge.dispose();
      await transport.controller.close();
    });
    await tester.pumpWidget(
      ChangeNotifierProvider<WatchProvider>.value(
        value: provider,
        child: const CupertinoApp(
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          locale: Locale('en'),
          home: HealthActivityScreen(),
        ),
      ),
    );
    transport.controller.add({
      'type': 'connection',
      'data': {
        'connected': true,
        'hasPair': true,
        'features': {'health': true},
        'healthHistoryStatus': 'IDLE',
      },
    });
    await tester.pumpAndSettle();

    await tester.tap(find.byIcon(CupertinoIcons.gear));
    await tester.pumpAndSettle();
    expect(find.byType(Ios26Switch), findsNothing);
    expect(find.text('Fetch Watch history'), findsOneWidget);
    await tester.tap(find.text('Fetch Watch history'));
    await tester.pumpAndSettle();
    expect(transport.invoked, contains('backfillHealthHistory'));
  });

  test('HealthExportService generates clean JSON and RFC-4180 CSV without UUIDs', () {
    final dashboard = HealthDashboard.fromBridge({
      'connected': true,
      'healthPresent': true,
      'healthObservedAt': 1796137200000,
      'healthDashboardJson': jsonEncode(_sampleDashboardPayload()),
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
    expect(csv.startsWith('category,metric,timestamp_utc,value,unit,extra'), true);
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
  });

  testWidgets('Health sharing opts in before requesting permissions', (
    tester,
  ) async {
    SharedPreferences.setMockInitialValues({});
    final prefs = await SharedPreferences.getInstance();
    final transport = _FakeTransport();
    final bridge = WatchBridgeService(transport: transport);
    final provider = WatchProvider(
      storage: SettingsStorage(prefs),
      bridge: bridge,
      apiService: _NoNetworkFaces(),
    );
    addTearDown(() async {
      provider.dispose();
      bridge.dispose();
      await transport.controller.close();
    });
    await tester.pumpWidget(
      ChangeNotifierProvider<WatchProvider>.value(
        value: provider,
        child: const CupertinoApp(
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          locale: Locale('en'),
          home: HealthActivityScreen(),
        ),
      ),
    );
    transport.controller.add({
      'type': 'connection',
      'data': {
        'connected': true,
        'hasPair': true,
        'features': {'health': true},
        'healthConnectAvailable': true,
        'healthConnectNeedsPermissions': true,
        'healthHistoryStatus': 'IDLE',
      },
    });
    await tester.pumpAndSettle();
    await tester.tap(find.byIcon(CupertinoIcons.gear));
    await tester.pumpAndSettle();
    expect(find.text('Health sharing'), findsOneWidget);
    expect(transport.invoked, isNot(contains('requestHealthConnectPermissions')));
    await tester.tap(find.byType(Ios26Switch));
    await tester.pumpAndSettle();
    expect(transport.invoked, containsAllInOrder([
      'setHealthConnectExport',
      'requestHealthConnectPermissions',
    ]));
    await tester.tap(find.text('Fetch Watch history'));
    await tester.pumpAndSettle();
    expect(transport.invoked, contains('backfillHealthHistory'));
  });

  test('BridgeObservation decodes healthConnectGrantedCount and healthConnectTotalCount', () {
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
  });

  testWidgets('HealthSharingScreen displays partial and full Health Connect permission progress', (
    tester,
  ) async {
    SharedPreferences.setMockInitialValues({});
    final prefs = await SharedPreferences.getInstance();
    final transport = _FakeTransport();
    final bridge = WatchBridgeService(transport: transport);
    final provider = WatchProvider(
      storage: SettingsStorage(prefs),
      bridge: bridge,
      apiService: _NoNetworkFaces(),
    );
    addTearDown(() async {
      provider.dispose();
      bridge.dispose();
      await transport.controller.close();
    });
    await tester.pumpWidget(
      ChangeNotifierProvider<WatchProvider>.value(
        value: provider,
        child: const CupertinoApp(
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          locale: Locale('en'),
          home: HealthActivityScreen(),
        ),
      ),
    );
    transport.controller.add({
      'type': 'connection',
      'data': {
        'connected': true,
        'hasPair': true,
        'features': {'health': true},
        'healthConnectAvailable': true,
        'healthConnectEnabled': true,
        'healthConnectNeedsPermissions': true,
        'healthConnectGrantedCount': 14,
        'healthConnectTotalCount': 23,
        'healthConnectStatus': 'UP_TO_DATE',
      },
    });
    await tester.pumpAndSettle();
    await tester.tap(find.byIcon(CupertinoIcons.gear));
    await tester.pumpAndSettle();
    expect(find.text('Manage permissions'), findsOneWidget);
    expect(find.text('14 / 23'), findsOneWidget);

    // Full grant still shows Manage permissions with 23 / 23 and opens permission manager on tap
    transport.controller.add({
      'type': 'connection',
      'data': {
        'connected': true,
        'hasPair': true,
        'features': {'health': true},
        'healthConnectAvailable': true,
        'healthConnectEnabled': true,
        'healthConnectNeedsPermissions': false,
        'healthConnectGrantedCount': 23,
        'healthConnectTotalCount': 23,
        'healthConnectStatus': 'UP_TO_DATE',
      },
    });
    await tester.pumpAndSettle();
    expect(find.text('Manage permissions'), findsOneWidget);
    expect(find.text('23 / 23'), findsOneWidget);
    await tester.tap(find.text('Manage permissions'));
    await tester.pumpAndSettle();
    expect(transport.invoked, contains('requestHealthConnectPermissions'));
  });

  testWidgets('HealthActivityScreen renders full dashboard, 7-day toggle, Sync Now, and Export without overflow', (
    tester,
  ) async {
    SharedPreferences.setMockInitialValues({});
    final prefs = await SharedPreferences.getInstance();
    final transport = _FakeTransport();
    final bridge = WatchBridgeService(transport: transport);
    final provider = WatchProvider(
      storage: SettingsStorage(prefs),
      bridge: bridge,
      apiService: _NoNetworkFaces(),
    );
    addTearDown(() async {
      provider.dispose();
      bridge.dispose();
      await transport.controller.close();
    });

    // Test at both mobile width and desktop width
    for (final surface in const [Size(390, 844), Size(1280, 900)]) {
      tester.view.physicalSize = surface;
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.resetPhysicalSize);

      await tester.pumpWidget(
        ChangeNotifierProvider<WatchProvider>.value(
          value: provider,
          child: CupertinoApp(
            localizationsDelegates: AppLocalizations.localizationsDelegates,
            supportedLocales: AppLocalizations.supportedLocales,
            locale: const Locale('en'),
            home: HealthActivityScreen(key: ValueKey(surface)),
          ),
        ),
      );
      transport.controller.add({
        'type': 'connection',
        'data': {
          'connected': true,
          'hasPair': true,
          'features': {'health': true},
          'healthPresent': true,
          'healthObservedAt': 1796137200000,
          'healthDashboardJson': jsonEncode(_sampleDashboardPayload()),
        },
      });
      await tester.pumpAndSettle();

      expect(tester.takeException(), isNull);
      expect(find.text('ACTIVITY'), findsOneWidget);
      expect(find.text('Paused'), findsOneWidget);
      expect(find.text('485 / 600 kcal'), findsOneWidget);

      // Toggle to 7 Days and 30 Days trend
      await tester.tap(find.text('7 Days'));
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      expect(find.text('Max 710 kcal'), findsOneWidget);

      await tester.tap(find.text('30 Days'));
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);

      // Scroll through iOS 26.2 Fitness Bento (Steps/Distance/Trends), Vitals,
      // ECG, Ultra & Performance, Sleep Hypnogram, and Workouts + GPS Route.
      await tester.scrollUntilVisible(
        find.text('VITALS'),
        240,
        scrollable: find.byType(Scrollable).first,
      );
      await tester.pumpAndSettle();
      expect(find.text('VITALS'), findsOneWidget);
      expect(find.text('74'), findsOneWidget);
      await tester.scrollUntilVisible(
        find.text('ECG RECORDINGS'),
        240,
        scrollable: find.byType(Scrollable).first,
      );
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      expect(find.text('Sinus Rhythm'), findsOneWidget);

      await tester.scrollUntilVisible(
        find.text('ULTRA & PERFORMANCE'),
        240,
        scrollable: find.byType(Scrollable).first,
      );
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      expect(find.text('Running Power'), findsOneWidget);

      await tester.scrollUntilVisible(
        find.text('SLEEP STAGES'),
        240,
        scrollable: find.byType(Scrollable).first,
      );
      await tester.pumpAndSettle();
      expect(find.text('Time Asleep: 7h'), findsOneWidget);

      await tester.scrollUntilVisible(
        find.text('Export GPX'),
        240,
        scrollable: find.byType(Scrollable).first,
      );
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      expect(find.text('RECENT WORKOUTS'), findsOneWidget);
      expect(find.text('Indoor Walk'), findsOneWidget);
      expect(find.text('Avg 135 · Max 150 bpm'), findsOneWidget);
      expect(find.text('3 GPS pts'), findsOneWidget);
      expect(find.text('↑ 68 m'), findsOneWidget);

      // Trigger Sync Now button in navbar
      await tester.tap(find.byIcon(CupertinoIcons.arrow_2_circlepath));
      await tester.pumpAndSettle();
      expect(transport.invoked, contains('pullHealth'));

      // Open Export action sheet and dismiss
      await tester.tap(find.byIcon(CupertinoIcons.share));
      await tester.pumpAndSettle();
      expect(find.text('Export Health Data'), findsOneWidget);
      expect(find.text('Export JSON'), findsOneWidget);
      expect(find.text('Export CSV'), findsOneWidget);
      await tester.tap(find.text('Cancel'));
      await tester.pumpAndSettle();
    }
  });
}
