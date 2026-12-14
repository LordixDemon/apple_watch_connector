import 'dart:async';
import 'dart:convert';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/controllers/watch_observation_controller.dart';
import 'package:apple_watch_companion/l10n/generated/app_localizations.dart';
import 'package:apple_watch_companion/models/health_dashboard.dart';
import 'package:apple_watch_companion/models/sleep_summary.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/health_activity_screen.dart';
import 'package:apple_watch_companion/services/bridge_observation.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/widgets/health/fitness_bento_widgets.dart';
import 'package:apple_watch_companion/widgets/health/health_primitives.dart';
import 'package:apple_watch_companion/widgets/health/heart_rate_detail_screen.dart';
import 'package:apple_watch_companion/widgets/health/sleep_hypnogram_card.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_watch_face_api.dart';

FakeBridgeTransport _liveHeartRateTransport() => FakeBridgeTransport(
  onInvoke: (method, args) async {
    if (method == 'startLiveHeartRate') return const {'status': 'STARTED'};
    if (method == 'stopLiveHeartRate') return const {'status': 'STOPPED'};
    if (method == 'triggerHeartRateMeasurement') {
      return const {'status': 'SENT'};
    }
    if (method == 'unpairWatch') return const {'status': 'OK', 'applied': true};
    return const {'status': 'QUEUED'};
  },
);

Map<String, dynamic> _minimalDashboardJson({
  required int generatedAtMs,
  required double heartRate,
  required int hrTsMs,
}) => {
  'schemaVersion': 2,
  'generatedAtMs': generatedAtMs,
  'counts': {'quantity': 5, 'category': 0, 'workouts': 0},
  'vitals': {
    'heartRate': {'tsMs': hrTsMs, 'v': heartRate},
    'heartRateTodayMin': 58,
    'heartRateTodayMax': 112,
    'heartRateTodayAvg': 74,
    'heartRateSeries': [
      {'tsMs': hrTsMs - 3600000, 'v': 64},
      {'tsMs': hrTsMs, 'v': heartRate},
    ],
    'restingHeartRateBpm': {'tsMs': hrTsMs - 7200000, 'v': 56},
  },
};

final class _SleepOnlyWatchProvider extends WatchProvider {
  final SleepSummary? _sleep;

  _SleepOnlyWatchProvider(
    this._sleep, {
    required super.storage,
    required super.bridge,
  }) : super(apiService: NoNetworkWatchFaceApi());

  @override
  bool get hasHealthObservation => false;

  @override
  SleepSummary? get sleep => _sleep;

  @override
  bool get hasSleepObservation => _sleep != null;
}

void main() {
  group('Heart rate, ECG, and sleep state', () {
    test(
      'ECG classification localization matches exact watchOS codes 1..10 across RU, ZH, KO',
      tags: ['unit'],
      () {
        final ru = HealthUnits.of('ru');
        expect(
          ru.localizeEcgClassification(1, 'Poor Recording'),
          'Плохая запись',
        );
        expect(
          ru.localizeEcgClassification(2, 'Inconclusive'),
          'Неопределённый результат',
        );
        expect(
          ru.localizeEcgClassification(3, 'Sinus Rhythm'),
          'Синусовый ритм',
        );
        expect(
          ru.localizeEcgClassification(4, 'Atrial Fibrillation'),
          'Фибрилляция предсердий',
        );
        expect(
          ru.localizeEcgClassification(8, 'Atrial Fibrillation'),
          'Фибрилляция предсердий',
        );
        expect(
          ru.localizeEcgClassification(9, 'Atrial Fibrillation'),
          'Фибрилляция предсердий',
        );
        expect(
          ru.localizeEcgClassification(5, 'Heart Rate Over 120'),
          'Пульс выше 120',
        );
        expect(
          ru.localizeEcgClassification(6, 'Heart Rate Under 50'),
          'Пульс ниже 50',
        );
        expect(
          ru.localizeEcgClassification(7, 'High Heart Rate'),
          'Высокий пульс',
        );
        expect(
          ru.localizeEcgClassification(10, 'Heart Rate Over 150'),
          'Пульс выше 150',
        );

        final zh = HealthUnits.of('zh');
        expect(zh.localizeEcgClassification(3, 'Sinus Rhythm'), '窦性心律');
        expect(zh.localizeEcgClassification(4, 'Atrial Fibrillation'), '房颤');
        expect(zh.localizeEcgClassification(1, 'Poor Recording'), '记录质量不佳');

        final ko = HealthUnits.of('ko');
        expect(ko.localizeEcgClassification(3, 'Sinus Rhythm'), '동리듬');
        expect(ko.localizeEcgClassification(4, 'Atrial Fibrillation'), '심방세동');
        expect(ko.localizeEcgClassification(2, 'Inconclusive'), '판독 불가');
      },
    );

    test(
      'LiveHeartRateState decodes connected telemetry and resets when disconnected',
      tags: ['unit'],
      () {
        final now = DateTime.now().millisecondsSinceEpoch;
        final state = LiveHeartRateState.fromBridge({
          'connected': true,
          'liveHeartRateActive': true,
          'liveHeartRateBpm': 84.6,
          'liveHeartRateTimestampMs': now - 5000,
          'liveHeartRateReceivedAtMs': now - 1000,
          'liveHeartRateSpeculative': true,
          'watchWorkoutTriggerStatus': 'SENT',
          'healthSyncCompletedAtMs': now - 2000,
        });
        expect(state.monitorActive, true);
        expect(state.hasReading, true);
        expect(state.bpm, 84.6);
        expect(state.speculative, true);
        expect(state.workoutTriggerStatus, 'SENT');
        expect(state.isFreshAt(now), true);

        final offline = LiveHeartRateState.fromBridge({
          'connected': false,
          'liveHeartRateActive': true,
          'liveHeartRateBpm': 84.6,
        });
        expect(offline.monitorActive, false);
        expect(offline.hasReading, false);
      },
    );

    test(
      'WatchProvider persists pair-scoped HealthDashboard offline and clears on pair switch or unpair',
      tags: ['unit'],
      () async {
        SharedPreferences.setMockInitialValues({});
        final prefs = await SharedPreferences.getInstance();
        final storage = SettingsStorage(prefs);
        final now = DateTime.now().millisecondsSinceEpoch;

        final transport1 = _liveHeartRateTransport();
        final bridge1 = WatchBridgeService(transport: transport1);
        final provider1 = WatchProvider(
          storage: storage,
          bridge: bridge1,
          apiService: NoNetworkWatchFaceApi(),
        );

        transport1.publishConnection({
          'connected': true,
          'hasPair': true,
          'pairId': 'pair-watch-A',
          'features': {'health': true},
          'healthPresent': true,
          'healthObservedAt': now,
          'healthDashboardJson': jsonEncode(
            _minimalDashboardJson(
              generatedAtMs: now,
              heartRate: 71,
              hrTsMs: now,
            ),
          ),
        });
        await Future<void>.delayed(const Duration(milliseconds: 20));
        expect(provider1.healthDashboard?.vitals.heartRate?.value, 71);
        expect(provider1.isHealthCached, false);
        provider1.dispose();
        bridge1.dispose();
        await transport1.close();

        // Cold-start second WatchProvider while Watch is offline -> instant cached Health!
        final transport2 = _liveHeartRateTransport();
        final bridge2 = WatchBridgeService(transport: transport2);
        final provider2 = WatchProvider(
          storage: storage,
          bridge: bridge2,
          apiService: NoNetworkWatchFaceApi(),
        );
        expect(provider2.healthDashboard, isNotNull);
        expect(provider2.healthDashboard!.live, false);
        expect(provider2.isHealthCached, true);
        expect(provider2.healthDashboard!.vitals.heartRate?.value, 71);

        // Connecting a DIFFERENT paired watch immediately clears Watch A's cached Health!
        transport2.publishConnection({
          'connected': true,
          'hasPair': true,
          'pairId': 'pair-watch-B',
          'features': {'health': true},
          'healthPresent': false,
        });
        await Future<void>.delayed(const Duration(milliseconds: 20));
        expect(provider2.healthDashboard, isNull);
        expect(provider2.isHealthCached, false);

        provider2.dispose();
        bridge2.dispose();
        await transport2.close();
      },
    );

    test(
      'SleepSummary.fromBridge decodes valid observations and rejects disconnected or malformed maps',
      tags: ['unit'],
      () {
        final valid = <String, dynamic>{
          'connected': true,
          'sleepPresent': true,
          'sleepObservedAt': 1795900000000,
          'sleepSessionStartMs': 1795860000000,
          'sleepSessionEndMs': 1795888800000,
          'sleepAsleepMinutes': 420,
          'sleepAwakeMinutes': 25,
          'sleepCoreMinutes': 240,
          'sleepDeepMinutes': 90,
          'sleepRemMinutes': 90,
          'sleepUnspecifiedMinutes': 0,
          'sleepInBedPresent': false,
          'sleepWindowMinutes': 480,
          'sleepMaskedUnionMinutes': 445,
          'sleepWindowUncoveredMinutes': 35,
          'sleepStageOverlapMinutes': 5,
          'sleepDayBoundaryHour': 18,
          'sleepWakeDate': '2026-11-29',
          'sleepBoundaryStartDate': '2026-11-28',
        };

        final decoded = SleepSummary.fromBridge(valid);
        expect(decoded, isNotNull);
        expect(decoded!.asleepMinutes, 420);
        expect(decoded.coreMinutes, 240);
        expect(decoded.deepMinutes, 90);
        expect(decoded.remMinutes, 90);
        expect(decoded.awakeMinutes, 25);
        expect(decoded.inBedPresent, false);
        expect(decoded.inBedMinutes, isNull);
        expect(decoded.uncoveredMinutes, 35);
        expect(decoded.overlapMinutes, 5);
        expect(decoded.sleepDayBoundaryHour, 18);

        // Disconnected drops sleep observation.
        expect(SleepSummary.fromBridge({...valid, 'connected': false}), isNull);
        // Negative durations are rejected.
        expect(
          SleepSummary.fromBridge({...valid, 'sleepRemMinutes': -1}),
          isNull,
        );
        // Inverted start/end timestamps are rejected.
        expect(
          SleepSummary.fromBridge({
            ...valid,
            'sleepSessionEndMs': valid['sleepSessionStartMs'] - 1,
          }),
          isNull,
        );
        // BridgeObservation carries SleepSummary cleanly.
        final obs = BridgeObservation.decode(valid);
        expect(obs.sleep, decoded);
      },
    );

    test(
      'WatchObservationController clears sleep observation on disconnectLocally',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>.broadcast();
        final bridge = WatchBridgeService(
          events: events.stream,
          transport: FakeBridgeTransport(
            defaultResponse: const {'status': 'OK'},
          ),
        );
        final controller = WatchObservationController(bridge: bridge);
        events.add({
          'type': 'connection',
          'data': {
            'connected': true,
            'sleepPresent': true,
            'sleepObservedAt': 1000,
            'sleepSessionStartMs': 100,
            'sleepSessionEndMs': 700,
            'sleepAsleepMinutes': 300,
            'sleepAwakeMinutes': 10,
            'sleepCoreMinutes': 180,
            'sleepDeepMinutes': 60,
            'sleepRemMinutes': 60,
            'sleepWindowMinutes': 310,
            'sleepMaskedUnionMinutes': 310,
          },
        });
        await Future<void>.delayed(Duration.zero);
        expect(controller.hasSleepObservation, true);
        expect(controller.sleep?.remMinutes, 60);

        controller.disconnectLocally();
        expect(controller.hasSleepObservation, false);
        expect(controller.sleep, isNull);

        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );
  });

  group('Heart rate and sleep UI', () {
    testWidgets(
      'HeartRateDetailScreen starts/stops live HR monitoring, updates live BPM, and wakes Watch sensor',
      tags: ['widget'],
      (tester) async {
        SharedPreferences.setMockInitialValues({});
        final prefs = await SharedPreferences.getInstance();
        final transport = _liveHeartRateTransport();
        final bridge = WatchBridgeService(transport: transport);
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        addTearDown(() async {
          provider.dispose();
          bridge.dispose();
          await transport.close();
        });

        final now = DateTime.now().millisecondsSinceEpoch;
        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: CupertinoApp(
              localizationsDelegates: AppLocalizations.localizationsDelegates,
              supportedLocales: AppLocalizations.supportedLocales,
              locale: const Locale('ru'),
              home: Builder(
                builder: (ctx) => CupertinoPageScaffold(
                  child: Center(
                    child: CupertinoButton(
                      onPressed: () {
                        Navigator.of(ctx).push(
                          CupertinoPageRoute(
                            builder: (_) => const HeartRateDetailScreen(
                              autoStartLive: true,
                            ),
                          ),
                        );
                      },
                      child: const Text('Open HR'),
                    ),
                  ),
                ),
              ),
            ),
          ),
        );
        transport.publishConnection({
          'connected': true,
          'hasPair': true,
          'pairId': 'pair-watch-live',
          'features': {'health': true},
          'healthPresent': true,
          'healthObservedAt': now,
          'healthDashboardJson': jsonEncode(
            _minimalDashboardJson(
              generatedAtMs: now,
              heartRate: 68,
              hrTsMs: now - 60000,
            ),
          ),
        });
        await tester.pump();

        await tester.tap(find.text('Open HR'));
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 400));

        expect(transport.invokedMethods, contains('startLiveHeartRate'));
        expect(find.text('68'), findsWidgets);

        // Emit live speculative Watch PPG reading -> UI updates immediately to 92 bpm!
        transport.publishConnection({
          'connected': true,
          'hasPair': true,
          'pairId': 'pair-watch-live',
          'features': {'health': true},
          'healthPresent': true,
          'healthObservedAt': now,
          'healthDashboardJson': jsonEncode(
            _minimalDashboardJson(
              generatedAtMs: now,
              heartRate: 68,
              hrTsMs: now - 60000,
            ),
          ),
          'liveHeartRateActive': true,
          'liveHeartRateBpm': 92.0,
          'liveHeartRateTimestampMs': now,
          'liveHeartRateReceivedAtMs': now,
          'liveHeartRateSpeculative': true,
          'watchWorkoutTriggerStatus': 'SENT',
        });
        await tester.pump(const Duration(milliseconds: 100));

        expect(find.text('92'), findsWidgets);
        expect(find.text('Watch PPG'), findsOneWidget);
        expect(tester.takeException(), isNull);

        // Tap Wake Watch Sensor button
        await tester.tap(find.text('Датчик часов'));
        await tester.pump(const Duration(milliseconds: 100));
        expect(
          transport.invokedMethods,
          contains('triggerHeartRateMeasurement'),
        );

        // Pop screen -> automatically calls stopLiveHeartRate() to save Watch battery!
        Navigator.of(tester.element(find.byType(HeartRateDetailScreen))).pop();
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 700));
        expect(transport.invokedMethods, contains('stopLiveHeartRate'));
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'Reactive HealthCategoryDetailScreen updates live as new Health snapshots arrive',
      tags: ['widget'],
      (tester) async {
        SharedPreferences.setMockInitialValues({});
        final prefs = await SharedPreferences.getInstance();
        final transport = _liveHeartRateTransport();
        final bridge = WatchBridgeService(transport: transport);
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        addTearDown(() async {
          provider.dispose();
          bridge.dispose();
          await transport.close();
        });

        final now = DateTime.now().millisecondsSinceEpoch;
        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: CupertinoApp(
              localizationsDelegates: AppLocalizations.localizationsDelegates,
              supportedLocales: AppLocalizations.supportedLocales,
              locale: const Locale('en'),
              home: HealthCategoryDetailScreen.reactive(
                title: 'Heart',
                glowColor: const Color(0xFF6A1026),
                tintColor: const Color(0xFFFF375F),
                builder: (_, dash, _, _, _) => [
                  Text('HR:${dash?.vitals.heartRate?.value.round() ?? 0}'),
                ],
              ),
            ),
          ),
        );
        transport.publishConnection({
          'connected': true,
          'hasPair': true,
          'pairId': 'pair-reactive',
          'features': {'health': true},
          'healthPresent': true,
          'healthObservedAt': now,
          'healthDashboardJson': jsonEncode(
            _minimalDashboardJson(
              generatedAtMs: now,
              heartRate: 64,
              hrTsMs: now,
            ),
          ),
        });
        await tester.pumpAndSettle();
        expect(find.text('HR:64'), findsOneWidget);

        // Push updated reading -> reactive detail screen updates without re-opening!
        transport.publishConnection({
          'connected': true,
          'hasPair': true,
          'pairId': 'pair-reactive',
          'features': {'health': true},
          'healthPresent': true,
          'healthObservedAt': now + 5000,
          'healthDashboardJson': jsonEncode(
            _minimalDashboardJson(
              generatedAtMs: now + 5000,
              heartRate: 79,
              hrTsMs: now + 5000,
            ),
          ),
        });
        await tester.pumpAndSettle();
        expect(find.text('HR:79'), findsOneWidget);
      },
    );

    testWidgets(
      'HealthActivityScreen renders Sleep Stages card with coverage diagnostics without fabricating activity rings',
      tags: ['widget'],
      (tester) async {
        const sleep = SleepSummary(
          observedAtMs: 1795900000000,
          sessionStartMs: 1795860000000,
          sessionEndMs: 1795888800000,
          asleepMinutes: 420,
          awakeMinutes: 25,
          coreMinutes: 240,
          deepMinutes: 90,
          remMinutes: 90,
          unspecifiedMinutes: 0,
          inBedMinutes: null,
          windowMinutes: 480,
          maskedUnionMinutes: 445,
          uncoveredMinutes: 12,
          overlapMinutes: 4,
        );

        SharedPreferences.setMockInitialValues({});
        final prefs = await SharedPreferences.getInstance();
        final transport = FakeBridgeTransport(
          defaultResponse: const {'status': 'OK'},
        );
        final bridge = WatchBridgeService(transport: transport);
        final provider = _SleepOnlyWatchProvider(
          sleep,
          storage: SettingsStorage(prefs),
          bridge: bridge,
        );
        addTearDown(() async {
          provider.dispose();
          bridge.dispose();
          await transport.close();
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
        await tester.pump();

        expect(tester.takeException(), isNull);
        expect(find.text('SLEEP STAGES'), findsOneWidget);
        expect(find.text('Time Asleep: 7h'), findsOneWidget);
        expect(find.text('Deep'), findsOneWidget);
        expect(find.text('Core'), findsOneWidget);
        expect(find.text('REM'), findsOneWidget);
        expect(find.text('Awake'), findsOneWidget);
        expect(find.text('12 min uncovered in session window'), findsOneWidget);
        expect(
          find.text('4 min overlapping stage rows resolved'),
          findsOneWidget,
        );
        // Activity rings card must NOT be fabricated when hasHealthObservation is false.
        expect(find.text('WATCH MEASUREMENTS'), findsNothing);
      },
    );

    testWidgets(
      'SleepHypnogramCard renders 7-night stacked stage chart when >= 2 nights exist',
      tags: ['widget'],
      (tester) async {
        const sleep = SleepSummary(
          observedAtMs: 1795900000000,
          sessionStartMs: 1795860000000,
          sessionEndMs: 1795888800000,
          asleepMinutes: 420,
          awakeMinutes: 20,
          coreMinutes: 230,
          deepMinutes: 95,
          remMinutes: 95,
          unspecifiedMinutes: 0,
          inBedMinutes: 450,
          windowMinutes: 450,
          maskedUnionMinutes: 440,
          uncoveredMinutes: 0,
          overlapMinutes: 0,
        );
        const nights = [
          DailySleepPoint(
            wakeDateIso: '2026-11-29',
            asleepMinutes: 390,
            deepMinutes: 80,
            coreMinutes: 220,
            remMinutes: 90,
            awakeMinutes: 15,
          ),
          DailySleepPoint(
            wakeDateIso: '2026-11-30',
            asleepMinutes: 420,
            deepMinutes: 95,
            coreMinutes: 230,
            remMinutes: 95,
            awakeMinutes: 20,
          ),
          DailySleepPoint(
            wakeDateIso: '2026-12-01',
            asleepMinutes: 450,
            deepMinutes: 100,
            coreMinutes: 250,
            remMinutes: 100,
            awakeMinutes: 10,
          ),
        ];

        await tester.pumpWidget(
          const CupertinoApp(
            localizationsDelegates: AppLocalizations.localizationsDelegates,
            supportedLocales: AppLocalizations.supportedLocales,
            locale: Locale('en'),
            home: CupertinoPageScaffold(
              child: SingleChildScrollView(
                child: SleepHypnogramCard(
                  sleep: sleep,
                  sleepSevenDayTrend: nights,
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        expect(tester.takeException(), isNull);
        expect(find.text('7-Night Sleep Trend'), findsOneWidget);
        expect(find.text('Avg 7h'), findsOneWidget);
        expect(find.text('29'), findsOneWidget);
        expect(find.text('30'), findsOneWidget);
        expect(find.text('01'), findsOneWidget);
      },
    );
  });
}
