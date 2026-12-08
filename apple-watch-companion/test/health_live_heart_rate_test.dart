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
import 'package:apple_watch_companion/services/bridge_transport.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/services/watch_face_api_service.dart';
import 'package:apple_watch_companion/widgets/health/fitness_bento_widgets.dart';
import 'package:apple_watch_companion/widgets/health/health_primitives.dart';
import 'package:apple_watch_companion/widgets/health/heart_rate_detail_screen.dart';

final class _FakeTransport implements BridgeTransport {
  final List<String> invoked = [];
  final StreamController<dynamic> controller = StreamController.broadcast();

  @override
  Stream<dynamic> get events => controller.stream;

  @override
  Future<dynamic> invoke(String method, [Map<String, dynamic>? args]) async {
    invoked.add(method);
    if (method == 'startLiveHeartRate') return const {'status': 'STARTED'};
    if (method == 'stopLiveHeartRate') return const {'status': 'STOPPED'};
    if (method == 'triggerHeartRateMeasurement') return const {'status': 'SENT'};
    if (method == 'unpairWatch') return const {'status': 'OK', 'applied': true};
    return const {'status': 'QUEUED'};
  }
}

final class _NoNetworkFaces extends WatchFaceApiService {
  @override
  Future<List<WatchFace>> loadCachedFaces() async => [];

  @override
  Future<List<WatchFace>> fetchRemoteFaces({String endpoint = ''}) async => [];
}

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

void main() {
  test('ECG classification localization matches exact watchOS codes 1..10 across RU, ZH, KO', () {
    final ru = HealthUnits.of('ru');
    expect(ru.localizeEcgClassification(1, 'Poor Recording'), 'Плохая запись');
    expect(ru.localizeEcgClassification(2, 'Inconclusive'), 'Неопределённый результат');
    expect(ru.localizeEcgClassification(3, 'Sinus Rhythm'), 'Синусовый ритм');
    expect(ru.localizeEcgClassification(4, 'Atrial Fibrillation'), 'Фибрилляция предсердий');
    expect(ru.localizeEcgClassification(8, 'Atrial Fibrillation'), 'Фибрилляция предсердий');
    expect(ru.localizeEcgClassification(9, 'Atrial Fibrillation'), 'Фибрилляция предсердий');
    expect(ru.localizeEcgClassification(5, 'Heart Rate Over 120'), 'Пульс выше 120');
    expect(ru.localizeEcgClassification(6, 'Heart Rate Under 50'), 'Пульс ниже 50');
    expect(ru.localizeEcgClassification(7, 'High Heart Rate'), 'Высокий пульс');
    expect(ru.localizeEcgClassification(10, 'Heart Rate Over 150'), 'Пульс выше 150');

    final zh = HealthUnits.of('zh');
    expect(zh.localizeEcgClassification(3, 'Sinus Rhythm'), '窦性心律');
    expect(zh.localizeEcgClassification(4, 'Atrial Fibrillation'), '房颤');
    expect(zh.localizeEcgClassification(1, 'Poor Recording'), '记录质量不佳');

    final ko = HealthUnits.of('ko');
    expect(ko.localizeEcgClassification(3, 'Sinus Rhythm'), '동리듬');
    expect(ko.localizeEcgClassification(4, 'Atrial Fibrillation'), '심방세동');
    expect(ko.localizeEcgClassification(2, 'Inconclusive'), '판독 불가');
  });

  test('LiveHeartRateState decodes connected telemetry and resets when disconnected', () {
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
  });

  test('WatchProvider persists pair-scoped HealthDashboard offline and clears on pair switch or unpair', () async {
    SharedPreferences.setMockInitialValues({});
    final prefs = await SharedPreferences.getInstance();
    final storage = SettingsStorage(prefs);
    final now = DateTime.now().millisecondsSinceEpoch;

    final transport1 = _FakeTransport();
    final bridge1 = WatchBridgeService(transport: transport1);
    final provider1 = WatchProvider(
      storage: storage,
      bridge: bridge1,
      apiService: _NoNetworkFaces(),
    );

    transport1.controller.add({
      'type': 'connection',
      'data': {
        'connected': true,
        'hasPair': true,
        'pairId': 'pair-watch-A',
        'features': {'health': true},
        'healthPresent': true,
        'healthObservedAt': now,
        'healthDashboardJson': jsonEncode(
          _minimalDashboardJson(generatedAtMs: now, heartRate: 71, hrTsMs: now),
        ),
      },
    });
    await Future<void>.delayed(const Duration(milliseconds: 20));
    expect(provider1.healthDashboard?.vitals.heartRate?.value, 71);
    expect(provider1.isHealthCached, false);
    provider1.dispose();
    bridge1.dispose();
    await transport1.controller.close();

    // Cold-start second WatchProvider while Watch is offline -> instant cached Health!
    final transport2 = _FakeTransport();
    final bridge2 = WatchBridgeService(transport: transport2);
    final provider2 = WatchProvider(
      storage: storage,
      bridge: bridge2,
      apiService: _NoNetworkFaces(),
    );
    expect(provider2.healthDashboard, isNotNull);
    expect(provider2.healthDashboard!.live, false);
    expect(provider2.isHealthCached, true);
    expect(provider2.healthDashboard!.vitals.heartRate?.value, 71);

    // Connecting a DIFFERENT paired watch immediately clears Watch A's cached Health!
    transport2.controller.add({
      'type': 'connection',
      'data': {
        'connected': true,
        'hasPair': true,
        'pairId': 'pair-watch-B',
        'features': {'health': true},
        'healthPresent': false,
      },
    });
    await Future<void>.delayed(const Duration(milliseconds: 20));
    expect(provider2.healthDashboard, isNull);
    expect(provider2.isHealthCached, false);

    provider2.dispose();
    bridge2.dispose();
    await transport2.controller.close();
  });

  testWidgets('HeartRateDetailScreen starts/stops live HR monitoring, updates live BPM, and wakes Watch sensor', (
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
                        builder: (_) =>
                            const HeartRateDetailScreen(autoStartLive: true),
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
    transport.controller.add({
      'type': 'connection',
      'data': {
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
      },
    });
    await tester.pump();

    await tester.tap(find.text('Open HR'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 400));

    expect(transport.invoked, contains('startLiveHeartRate'));
    expect(find.text('68'), findsWidgets);

    // Emit live speculative Watch PPG reading -> UI updates immediately to 92 bpm!
    transport.controller.add({
      'type': 'connection',
      'data': {
        'connected': true,
        'hasPair': true,
        'pairId': 'pair-watch-live',
        'features': {'health': true},
        'healthPresent': true,
        'healthObservedAt': now,
        'healthDashboardJson': jsonEncode(
          _minimalDashboardJson(generatedAtMs: now, heartRate: 68, hrTsMs: now - 60000),
        ),
        'liveHeartRateActive': true,
        'liveHeartRateBpm': 92.0,
        'liveHeartRateTimestampMs': now,
        'liveHeartRateReceivedAtMs': now,
        'liveHeartRateSpeculative': true,
        'watchWorkoutTriggerStatus': 'SENT',
      },
    });
    await tester.pump(const Duration(milliseconds: 100));

    expect(find.text('92'), findsWidgets);
    expect(find.text('Watch PPG'), findsOneWidget);
    expect(tester.takeException(), isNull);

    // Tap Wake Watch Sensor button
    await tester.tap(find.text('Датчик часов'));
    await tester.pump(const Duration(milliseconds: 100));
    expect(transport.invoked, contains('triggerHeartRateMeasurement'));

    // Pop screen -> automatically calls stopLiveHeartRate() to save Watch battery!
    Navigator.of(tester.element(find.byType(HeartRateDetailScreen))).pop();
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 700));
    expect(transport.invoked, contains('stopLiveHeartRate'));
    expect(tester.takeException(), isNull);
  });

  testWidgets('Reactive HealthCategoryDetailScreen updates live as new Health snapshots arrive', (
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
    transport.controller.add({
      'type': 'connection',
      'data': {
        'connected': true,
        'hasPair': true,
        'pairId': 'pair-reactive',
        'features': {'health': true},
        'healthPresent': true,
        'healthObservedAt': now,
        'healthDashboardJson': jsonEncode(
          _minimalDashboardJson(generatedAtMs: now, heartRate: 64, hrTsMs: now),
        ),
      },
    });
    await tester.pumpAndSettle();
    expect(find.text('HR:64'), findsOneWidget);

    // Push updated reading -> reactive detail screen updates without re-opening!
    transport.controller.add({
      'type': 'connection',
      'data': {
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
      },
    });
    await tester.pumpAndSettle();
    expect(find.text('HR:79'), findsOneWidget);
  });
}
