import 'dart:convert';

import 'package:apple_watch_companion/controllers/native_face_controller.dart';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/health_dashboard.dart';
import 'package:apple_watch_companion/models/notification_relay_state.dart';
import 'package:apple_watch_companion/models/sleep_summary.dart';
import 'package:apple_watch_companion/models/watch_connection_state.dart';
import 'package:apple_watch_companion/models/watch_model_catalog.dart';
import 'package:apple_watch_companion/providers/watch_connection_provider.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/connection/optical_pairing_lab_screen.dart';
import 'package:apple_watch_companion/screens/main_navigation_screen.dart';
import 'package:apple_watch_companion/services/bridge_observation_cache.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/services/watch_face_api_service.dart';
import 'package:apple_watch_companion/theme/ios_theme.dart';
import 'package:apple_watch_companion/widgets/apple_watch_case_frame.dart';
import 'package:apple_watch_companion/widgets/health/activity_rings_card.dart';
import 'package:apple_watch_companion/widgets/health/ecg_section_card.dart';
import 'package:apple_watch_companion/widgets/health/sleep_hypnogram_card.dart';
import 'package:apple_watch_companion/widgets/health/ultra_performance_card.dart';
import 'package:apple_watch_companion/widgets/health/vitals_section_card.dart';
import 'package:apple_watch_companion/widgets/health/workouts_section_card.dart';
import 'package:apple_watch_companion/widgets/ios_list_tile.dart';
import 'package:apple_watch_companion/widgets/native_face_collection_panel.dart';
import 'package:apple_watch_companion/widgets/notification_relay_panel.dart';
import 'package:apple_watch_companion/widgets/watch_connection_card.dart';
import 'package:apple_watch_companion/widgets/watch_face_border_frame.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_localizations/flutter_localizations.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

class _EmptyCatalog extends http.BaseClient {
  @override
  Future<http.StreamedResponse> send(http.BaseRequest request) async =>
      http.StreamedResponse(Stream.value(utf8.encode('{"faces": []}')), 200);
}

const _delegates = <LocalizationsDelegate<dynamic>>[
  Strings.delegate,
  GlobalCupertinoLocalizations.delegate,
  GlobalMaterialLocalizations.delegate,
  GlobalWidgetsLocalizations.delegate,
];

void main() {
  tearDown(Strings.resetToDefault);
  test('WatchModelCatalog recognizes Ultra 1/2/3 and Series 1–11', () {
    expect(WatchModelCatalog.nameForProduct('Watch7,12'), 'Apple Watch Ultra 3');
    expect(WatchModelCatalog.caseSizeForProduct('Watch7,12'), '49 mm');
    expect(WatchModelCatalog.isUltraProduct('Watch7,12'), isTrue);
    expect(WatchModelCatalog.nameForProduct('Watch7,9'), 'Apple Watch Series 10');
    expect(WatchModelCatalog.caseSizeForProduct('Watch7,9'), '46 mm');
    expect(WatchModelCatalog.isUltraProduct('Watch7,9'), isFalse);
    expect(
      AppleWatchFinish.forProductType('Watch7,12'),
      AppleWatchFinish.titaniumUltra,
    );
  });

  test('IosTheme uses high-contrast black foreground on Watch Orange CTA', () {
    expect(
      IosTheme.cupertinoDarkTheme.primaryContrastingColor,
      CupertinoColors.black,
    );
  });

  test('HealthObservationCache & SoftwareUpdateObservationCache reuse identical wire payloads', () {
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
  });

  testWidgets(
    'OpticalViewfinderOverlayPainter paints cleanly across portrait, landscape, and tiny viewports',
    (tester) async {
      for (final size in const [
        Size(360, 640),
        Size(280, 480),
        Size(780, 360),
        Size(200, 200),
      ]) {
        await tester.pumpWidget(
          CupertinoApp(
            home: Center(
              child: SizedBox.fromSize(
                size: size,
                child: CustomPaint(
                  painter: OpticalViewfinderOverlayPainter(
                    scanning: true,
                    hasError: false,
                    topReserve: 72,
                    bottomReserve: 216,
                  ),
                ),
              ),
            ),
          ),
        );
        expect(tester.takeException(), isNull);
      }
    },
  );

  testWidgets('WatchConnectionCard never displays -1% sentinel battery', (
    tester,
  ) async {
    final state = WatchConnectionState.fromBridge({
      'bridgeAvailable': true,
      'identityKnown': true,
      'hasPair': true,
      'connected': true,
      'operationalEligible': true,
      'productType': 'Watch7,12',
      'pairId': '11111111-1111-4111-8111-111111111111',
    });
    await tester.pumpWidget(
      CupertinoApp(
        home: Center(
          child: SizedBox(
            width: 360,
            child: WatchConnectionCard(
              state: state,
              batteryLevel: -1,
              isCharging: false,
            ),
          ),
        ),
      ),
    );
    expect(tester.takeException(), isNull);
    expect(find.text('-1%'), findsNothing);
    expect(find.text('Apple Watch Ultra 3'), findsOneWidget);
    expect(find.text('49 mm'), findsOneWidget);
  });

  testWidgets(
    'NativeFaceCollectionPanel fits Ultra selected ring cleanly on narrow 320dp at 2.0x text scale',
    (tester) async {
      const pair = '11111111-1111-4111-8111-111111111111';
      const epoch = '22222222-2222-4222-8222-222222222222';
      const faceId = '33333333-3333-4333-8333-333333333333';
      final bridge = WatchBridgeService(
        events: Stream.multi(
          (c) => c.add({
            'type': 'connection',
            'data': {
              'connected': true,
              'faceCollectionKnown': true,
              'faceCollectionComplete': true,
              'faceCollectionOrderKnown': true,
              'faceCollectionSelectionKnown': true,
              'faceCollectionPair': pair,
              'faceCollectionEpoch': epoch,
              'faceCollectionObservedAt': 1000,
              'activeFaceId': faceId,
              'faceCollectionOrder': [faceId],
              'faceCollectionFaces': [
                {
                  'id': faceId,
                  'bundle': 'com.apple.NTKModularUltraFaceBundle',
                  'configurationBytes': 6665,
                  'archiveAvailable': true,
                },
              ],
            },
          }),
        ),
      );
      final controller = NativeFaceController(bridge);
      await tester.pumpWidget(
        CupertinoApp(
          locale: const Locale('ru'),
          localizationsDelegates: _delegates,
          supportedLocales: Strings.supportedLocales,
          home: MediaQuery(
            data: const MediaQueryData(
              size: Size(320, 640),
              textScaler: TextScaler.linear(2.0),
            ),
            child: CupertinoPageScaffold(
              child: SafeArea(
                child: ListView(
                  children: [
                    NativeFaceCollectionPanel(
                      controller: controller,
                      productType: 'Watch7,5',
                      faceTitle: (_) => 'Модульный Ultra со сложным названием',
                      manage: () {},
                    ),
                  ],
                ),
              ),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      expect(find.byType(WatchFaceBorderFrame), findsOneWidget);
      expect(find.byType(AppleWatchCaseFrame), findsNothing);
      controller.dispose();
      bridge.dispose();
    },
  );

  testWidgets(
    'Russian Health dashboard cards localize units, ECG, workouts and fit 360dp at 1.3x',
    (tester) async {
      final now = DateTime(2026, 5, 1, 8, 30).millisecondsSinceEpoch;
      final activity = ActivityDashboard(
        activeEnergyKcal: 420,
        exerciseMinutes: 35,
        standHours: 10,
        steps: 6400,
        basalEnergyKcal: 1500,
        sevenDayTrend: [
          DailyActivityPoint(
            dateIso: '2026-05-01',
            activeEnergyKcal: 420,
            exerciseMinutes: 35,
            standHours: 10,
            steps: 6400,
            distanceMeters: 4200,
          ),
        ],
      );
      final vitals = VitalsDashboard(
        hrvSdnnMs: TimedMetricPoint(timestampMs: now, value: 58),
        respiratoryRateBpm: TimedMetricPoint(timestampMs: now, value: 14),
        bodyMassKg: TimedMetricPoint(timestampMs: now, value: 78),
      );
      final perf = PerformanceDashboard(
        runningPowerW: TimedMetricPoint(timestampMs: now, value: 260),
        runningSpeedMps: TimedMetricPoint(timestampMs: now, value: 3.5),
      );
      final sleep = SleepSummary(
        observedAtMs: now,
        sessionStartMs: now - 7 * 3600000,
        sessionEndMs: now,
        asleepMinutes: 420,
        awakeMinutes: 20,
        coreMinutes: 240,
        deepMinutes: 90,
        remMinutes: 90,
        unspecifiedMinutes: 0,
        inBedMinutes: 440,
        windowMinutes: 440,
        maskedUnionMinutes: 440,
        uncoveredMinutes: 0,
        overlapMinutes: 0,
      );
      final ecg = EcgRecord(
        startMs: now,
        endMs: now + 30000,
        classificationCode: 3,
        classificationLabel: 'Sinus Rhythm',
        averageHeartRateBpm: 68,
        samplingFrequencyHz: 512,
        waveformUv: const [0, 120, -40, 20, 0],
      );
      final workouts = [
        for (var i = 0; i < 7; i++)
          WorkoutItem(
            startMs: now - i * 86400000,
            endMs: now - i * 86400000 + 1800000,
            durationSeconds: 1800,
            activityType: 37,
            activityLabel: 'Running',
            totalEnergyBurnedKcal: 310,
          ),
      ];

      await tester.pumpWidget(
        CupertinoApp(
          locale: const Locale('ru'),
          localizationsDelegates: _delegates,
          supportedLocales: Strings.supportedLocales,
          home: MediaQuery(
            data: const MediaQueryData(
              size: Size(360, 800),
              textScaler: TextScaler.linear(1.3),
            ),
            child: CupertinoPageScaffold(
              child: SingleChildScrollView(
                child: Column(
                  children: [
                    ActivityRingsCard(activity: activity),
                    VitalsSectionCard(vitals: vitals),
                    UltraPerformanceCard(performance: perf),
                    SleepHypnogramCard(
                      sleep: sleep,
                      segments: [
                        SleepTimelineSegment(
                          startMs: sleep.sessionStartMs,
                          endMs: sleep.sessionStartMs + 3600000,
                          stageCode: 4,
                        ),
                      ],
                    ),
                    EcgSectionCard(recordings: [ecg]),
                    WorkoutsSectionCard(workouts: workouts),
                  ],
                ),
              ),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      expect(find.textContaining('ккал'), findsWidgets);
      expect(find.textContaining('Синусовый ритм'), findsOneWidget);
      expect(find.text('Бег'), findsWidgets);
      expect(find.text('Показать ещё 2'), findsOneWidget);
    },
  );

  testWidgets(
    'NotificationRelayPanel lazyScrollView renders and filters 300 apps smoothly',
    (tester) async {
      final state = NotificationRelayState(
        available: true,
        connected: true,
        accessGranted: true,
        listenerConnected: true,
        enabled: true,
        ready: true,
        apps: [
          for (var i = 0; i < 300; i++)
            NotificationApp(
              'com.example.app$i',
              i == 250 ? 'Target Messenger' : 'App $i',
              i.isEven,
            ),
        ],
      );
      await tester.pumpWidget(
        CupertinoApp(
          localizationsDelegates: _delegates,
          supportedLocales: Strings.supportedLocales,
          home: CupertinoPageScaffold(
            child: SafeArea(
              child: NotificationRelayPanel(
                state: state,
                lazyScrollView: true,
                requestAccess: () async => true,
                setPolicy: (_, {packageName}) async => 'STORED',
                sendTest: () async => (status: 'QUEUED', requestId: null),
              ),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      await tester.enterText(
        find.byType(CupertinoSearchTextField),
        'Target Messenger',
      );
      await tester.pumpAndSettle();
      expect(
        find.widgetWithText(IosListTile, 'Target Messenger'),
        findsOneWidget,
      );
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets('MainNavigationScreen repeat-tap pops active tab back to root', (
    tester,
  ) async {
    SharedPreferences.setMockInitialValues({});
    final prefs = await SharedPreferences.getInstance();
    final bridge = WatchBridgeService(
      events: Stream.multi(
        (c) => c.add({
          'type': 'connection',
          'data': {
            'features': {'watchSettings': true, 'telemetry': true},
          },
        }),
      ),
    );
    final api = WatchFaceApiService(client: _EmptyCatalog());
    await tester.pumpWidget(
      MultiProvider(
        providers: [
          ChangeNotifierProvider(
            create: (_) => WatchProvider(
              storage: SettingsStorage(prefs),
              bridge: bridge,
              apiService: api,
            ),
          ),
          ChangeNotifierProvider(
            create: (_) => WatchConnectionProvider(bridge: bridge),
          ),
        ],
        child: CupertinoApp(
          locale: const Locale('en'),
          localizationsDelegates: _delegates,
          supportedLocales: Strings.supportedLocales,
          home: const MainNavigationScreen(),
        ),
      ),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.text('General'));
    await tester.pumpAndSettle();
    expect(find.text('About'), findsOneWidget);

    // Repeat-tap active My Watch tab pops nested General screen back to root.
    await tester.tap(find.text('My Watch').last);
    await tester.pumpAndSettle();
    expect(find.text('About'), findsNothing);
    expect(find.text('General'), findsOneWidget);

    await tester.pumpWidget(const SizedBox());
    bridge.dispose();
  });
}
