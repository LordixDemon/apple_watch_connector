import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/l10n/generated/app_localizations.dart';
import 'package:apple_watch_companion/models/health_dashboard.dart';
import 'package:apple_watch_companion/models/sleep_summary.dart';
import 'package:apple_watch_companion/models/watch_face.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/health_activity_screen.dart';
import 'package:apple_watch_companion/services/bridge_observation.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/services/watch_face_api_service.dart';
import 'package:apple_watch_companion/controllers/watch_observation_controller.dart';
import 'package:apple_watch_companion/services/bridge_transport.dart';
import 'package:apple_watch_companion/widgets/health/sleep_hypnogram_card.dart';

final class _FakeTransport implements BridgeTransport {
  @override
  Stream<dynamic> get events => const Stream.empty();

  @override
  Future<dynamic> invoke(String method, [Map<String, dynamic>? args]) async =>
      {'status': 'OK'};
}

final class _NoNetworkFaces extends WatchFaceApiService {
  @override
  Future<List<WatchFace>> loadCachedFaces() async => [];

  @override
  Future<List<WatchFace>> fetchRemoteFaces({String endpoint = ''}) async => [];
}

final class _SleepOnlyWatchProvider extends WatchProvider {
  final SleepSummary? _sleep;

  _SleepOnlyWatchProvider(
    this._sleep, {
    required super.storage,
    required super.bridge,
  }) : super(apiService: _NoNetworkFaces());

  @override
  bool get hasHealthObservation => false;

  @override
  SleepSummary? get sleep => _sleep;

  @override
  bool get hasSleepObservation => _sleep != null;
}

void main() {
  test('SleepSummary.fromBridge decodes valid observations and rejects disconnected or malformed maps', () {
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
    expect(SleepSummary.fromBridge({...valid, 'sleepRemMinutes': -1}), isNull);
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
  });

  test('WatchObservationController clears sleep observation on disconnectLocally', () async {
    final events = StreamController<dynamic>.broadcast();
    final bridge = WatchBridgeService(
      events: events.stream,
      transport: _FakeTransport(),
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
  });

  testWidgets(
    'HealthActivityScreen renders Sleep Stages card with coverage diagnostics without fabricating activity rings',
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
      final bridge = WatchBridgeService(transport: _FakeTransport());
      final provider = _SleepOnlyWatchProvider(
        sleep,
        storage: SettingsStorage(prefs),
        bridge: bridge,
      );
      addTearDown(() {
        provider.dispose();
        bridge.dispose();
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
      expect(find.text('4 min overlapping stage rows resolved'), findsOneWidget);
      // Activity rings card must NOT be fabricated when hasHealthObservation is false.
      expect(find.text('WATCH MEASUREMENTS'), findsNothing);
    },
  );

  testWidgets('SleepHypnogramCard renders 7-night stacked stage chart when >= 2 nights exist', (
    tester,
  ) async {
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
  });
}
