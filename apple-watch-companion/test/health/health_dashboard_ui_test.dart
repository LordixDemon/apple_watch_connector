@Tags(['widget'])
library;

import 'dart:convert';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/health_dashboard.dart';
import 'package:apple_watch_companion/models/health_metrics.dart';
import 'package:apple_watch_companion/models/sleep_summary.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/health_activity_screen.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/theme/ios_colors.dart';
import 'package:apple_watch_companion/widgets/health/activity_rings_card.dart';
import 'package:apple_watch_companion/widgets/health/activity_trend_chart.dart';
import 'package:apple_watch_companion/widgets/health/ecg_section_card.dart';
import 'package:apple_watch_companion/widgets/health/fitness_bento_widgets.dart';
import 'package:apple_watch_companion/widgets/health/health_empty_state.dart';
import 'package:apple_watch_companion/widgets/health/health_primitives.dart';
import 'package:apple_watch_companion/widgets/health/legacy_measurements_card.dart';
import 'package:apple_watch_companion/widgets/health/sleep_hypnogram_card.dart';
import 'package:apple_watch_companion/widgets/health/ultra_performance_card.dart';
import 'package:apple_watch_companion/widgets/health/vitals_section_card.dart';
import 'package:apple_watch_companion/widgets/health/workouts_section_card.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/ios26_controls.dart';
import '../support/bridge_fixtures.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_watch_face_api.dart';

class _ZeroGoalProvider extends WatchProvider {
  _ZeroGoalProvider({required super.storage, required super.bridge})
    : super(apiService: NoNetworkWatchFaceApi());
  @override
  bool get hasHealthObservation => true;
  @override
  HealthMetrics get health => HealthMetrics.initial();
}

FakeBridgeTransport _healthSharingTransport() => FakeBridgeTransport(
  onInvoke: (method, args) async => {
    'status': switch (method) {
      'setHealthConnectExport' when args?['value'] == true => 'STORED',
      'requestHealthConnectPermissions' => 'OPENED',
      _ => 'QUEUED',
    },
  },
);

const _delegates = <LocalizationsDelegate<dynamic>>[
  Strings.delegate,
  ...AppLocalizations.localizationsDelegates,
];

void main() {
  setUp(() {
    SharedPreferences.setMockInitialValues({});
    Strings.resetToDefault();
  });

  tearDown(Strings.resetToDefault);

  group('HealthActivityScreen and HealthSharingScreen', () {
    testWidgets(
      'Desktop HealthSharingScreen exposes Watch history backfill without Android Health Connect',
      (tester) async {
        final prefs = await SharedPreferences.getInstance();
        final transport = _healthSharingTransport();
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
        transport.publishConnection({
          'connected': true,
          'hasPair': true,
          'features': {'health': true},
          'healthHistoryStatus': 'IDLE',
        });
        await tester.pumpAndSettle();

        await tester.tap(find.byIcon(CupertinoIcons.gear));
        await tester.pumpAndSettle();
        expect(find.byType(Ios26Switch), findsNothing);
        expect(find.text('Fetch Watch history'), findsOneWidget);
        await tester.tap(find.text('Fetch Watch history'));
        await tester.pumpAndSettle();
        expect(transport.invokedMethods, contains('backfillHealthHistory'));
      },
    );

    testWidgets('Health sharing opts in before requesting permissions', (
      tester,
    ) async {
      final prefs = await SharedPreferences.getInstance();
      final transport = _healthSharingTransport();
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
      transport.publishConnection({
        'connected': true,
        'hasPair': true,
        'features': {'health': true},
        'healthConnectAvailable': true,
        'healthConnectNeedsPermissions': true,
        'healthHistoryStatus': 'IDLE',
      });
      await tester.pumpAndSettle();
      await tester.tap(find.byIcon(CupertinoIcons.gear));
      await tester.pumpAndSettle();
      expect(find.text('Health sharing'), findsOneWidget);
      expect(
        transport.invokedMethods,
        isNot(contains('requestHealthConnectPermissions')),
      );
      await tester.tap(find.byType(Ios26Switch));
      await tester.pumpAndSettle();
      expect(
        transport.invokedMethods,
        containsAllInOrder([
          'setHealthConnectExport',
          'requestHealthConnectPermissions',
        ]),
      );
      await tester.tap(find.text('Fetch Watch history'));
      await tester.pumpAndSettle();
      expect(transport.invokedMethods, contains('backfillHealthHistory'));
    });

    testWidgets(
      'HealthSharingScreen displays partial and full Health Connect permission progress',
      (tester) async {
        final prefs = await SharedPreferences.getInstance();
        final transport = _healthSharingTransport();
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
        transport.publishConnection({
          'connected': true,
          'hasPair': true,
          'features': {'health': true},
          'healthConnectAvailable': true,
          'healthConnectEnabled': true,
          'healthConnectNeedsPermissions': true,
          'healthConnectGrantedCount': 14,
          'healthConnectTotalCount': 23,
          'healthConnectStatus': 'UP_TO_DATE',
        });
        await tester.pumpAndSettle();
        await tester.tap(find.byIcon(CupertinoIcons.gear));
        await tester.pumpAndSettle();
        expect(find.text('Manage permissions'), findsOneWidget);
        expect(find.text('14 / 23'), findsOneWidget);
        expect(
          find.text('New Health Connect permissions are available to grant.'),
          findsOneWidget,
        );

        // Full grant still shows Manage permissions with 23 / 23 and opens permission manager on tap
        transport.publishConnection({
          'connected': true,
          'hasPair': true,
          'features': {'health': true},
          'healthConnectAvailable': true,
          'healthConnectEnabled': true,
          'healthConnectNeedsPermissions': false,
          'healthConnectGrantedCount': 23,
          'healthConnectTotalCount': 23,
          'healthConnectStatus': 'UP_TO_DATE',
        });
        await tester.pumpAndSettle();
        expect(find.text('Manage permissions'), findsOneWidget);
        expect(find.text('23 / 23'), findsOneWidget);
        expect(
          find.text('New Health Connect permissions are available to grant.'),
          findsNothing,
        );
        await tester.tap(find.text('Manage permissions'));
        await tester.pumpAndSettle();
        expect(
          transport.invokedMethods,
          contains('requestHealthConnectPermissions'),
        );
      },
    );

    testWidgets(
      'HealthActivityScreen renders full dashboard, 7-day toggle, Sync Now, and Export without overflow',
      (tester) async {
        final prefs = await SharedPreferences.getInstance();
        final transport = _healthSharingTransport();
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
          transport.publishConnection({
            'connected': true,
            'hasPair': true,
            'features': {'health': true},
            'healthPresent': true,
            'healthObservedAt': 1796137200000,
            'healthDashboardJson': jsonEncode(sampleHealthDashboardPayload()),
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
          expect(transport.invokedMethods, contains('pullHealth'));

          // Open Export action sheet and dismiss
          await tester.tap(find.byIcon(CupertinoIcons.share));
          await tester.pumpAndSettle();
          expect(find.text('Export Health Data'), findsOneWidget);
          expect(find.text('Export JSON'), findsOneWidget);
          expect(find.text('Export CSV'), findsOneWidget);
          expect(find.text('Export Apple Health XML'), findsOneWidget);
          await tester.tap(find.text('Cancel'));
          await tester.pumpAndSettle();
        }
      },
    );

    testWidgets(
      'HealthActivityScreen toggles Fitness Bento and Health Ambient Categories',
      (tester) async {
        final prefs = await SharedPreferences.getInstance();
        final bridge = WatchBridgeService(
          events: Stream.multi(
            (controller) => controller.add({
              'type': 'connection',
              'data': {
                'connected': true,
                'hasPair': true,
                'features': {'health': true},
                'healthPresent': true,
                'healthObservedAt': 1796137200000,
                'healthDashboardJson': jsonEncode({
                  'schemaVersion': 2,
                  'generatedAtMs': 1796137200000,
                  'counts': {'quantity': 12, 'category': 4, 'workouts': 0},
                  'activity': {
                    'activeEnergyKcal': 450.0,
                    'activeEnergyGoalKcal': 600.0,
                    'exerciseMinutes': 32.0,
                    'standHours': 10,
                    'steps': 7840.0,
                    'distanceWalkingRunningMeters': 5620.0,
                    'sevenDayTrend': [
                      {
                        'dateIso': '2026-12-07',
                        'activeEnergyKcal': 500,
                        'exerciseMinutes': 30,
                        'standHours': 11,
                        'steps': 7200,
                        'distanceMeters': 5100,
                      },
                      {
                        'dateIso': '2026-12-08',
                        'activeEnergyKcal': 450,
                        'exerciseMinutes': 32,
                        'standHours': 10,
                        'steps': 7840,
                        'distanceMeters': 5620,
                      },
                    ],
                  },
                  'vitals': {
                    'heartRate': {'tsMs': 1796137100000, 'v': 68},
                    'restingHeartRateBpm': {'tsMs': 1796130000000, 'v': 54},
                  },
                  'sleep': {
                    'present': true,
                    'inBedPresent': true,
                    'overflow': false,
                    'sessionStartMs': 1796083200000,
                    'sessionEndMs': 1796110200000,
                    'asleepMinutes': 430,
                    'awakeMinutes': 15,
                    'coreMinutes': 240,
                    'deepMinutes': 95,
                    'remMinutes': 95,
                    'asleepUnspecifiedMinutes': 0,
                    'inBedMinutes': 445,
                    'windowMinutes': 445,
                    'maskedUnionMinutes': 445,
                    'uncoveredMinutes': 0,
                    'overlapMinutes': 0,
                    'sleepDayBoundaryHour': 18,
                    'wakeDateIso': '2026-12-08',
                    'boundaryStartDateIso': '2026-12-07',
                    'segments': [],
                  },
                }),
              },
            }),
          ),
        );
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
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
        await tester.pumpAndSettle();

        // Fitness mode renders Bento Step Count / Distance and Trends
        expect(find.byType(FitnessBentoMetricRow), findsOneWidget);
        expect(find.text('Step Count'), findsOneWidget);
        expect(find.text('7840'), findsOneWidget);

        // Switch to Health mode -> Pinned + Health Categories + Ambient Top-Glow detail
        await tester.tap(find.text('Health'));
        await tester.pumpAndSettle();
        expect(find.text('Pinned'), findsOneWidget);
        await tester.scrollUntilVisible(
          find.text('Sleep Efficiency (est.)'),
          160,
          scrollable: find.byType(Scrollable).first,
        );
        expect(find.text('Sleep Efficiency (est.)'), findsOneWidget);
        await tester.scrollUntilVisible(
          find.text('Health Categories'),
          160,
          scrollable: find.byType(Scrollable).first,
        );
        expect(find.text('Health Categories'), findsOneWidget);

        await tester.scrollUntilVisible(
          find.text('Heart'),
          160,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.ensureVisible(find.text('Heart'));
        await tester.pumpAndSettle();
        await tester.tap(find.text('Heart'));
        await tester.pumpAndSettle();
        expect(find.byType(HealthCategoryDetailScreen), findsOneWidget);
        expect(find.byType(AmbientTopGlow), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets('HealthActivityScreen handles zero goals without NaN crash', (
      tester,
    ) async {
      final transport = FakeBridgeTransport();
      final bridge = WatchBridgeService(transport: transport);
      final storage = SettingsStorage(await SharedPreferences.getInstance());
      final provider = _ZeroGoalProvider(storage: storage, bridge: bridge);

      await tester.pumpWidget(
        ChangeNotifierProvider<WatchProvider>.value(
          value: provider,
          child: const CupertinoApp(home: HealthActivityScreen()),
        ),
      );
      await tester.pump();
      expect(tester.takeException(), isNull);
      expect(find.text('0 / 0 kcal'), findsOneWidget);

      await tester.pumpWidget(const SizedBox());
      await tester.pump();
      provider.dispose();
      bridge.dispose();
      await transport.close();
    });

    testWidgets(
      'HealthActivityScreen has no fake switches and VitalsSectionCard renders body composition & single-side BP',
      (tester) async {
        const pairUuid = '125c3d32-adf0-4d49-bc7c-6ed0f7b8a999';
        final transport = FakeBridgeTransport(
          onInvoke: (method, arguments) async => {'status': 'APPLIED'},
        );
        final bridge = WatchBridgeService(transport: transport);
        final storage = SettingsStorage(await SharedPreferences.getInstance());
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'pairId': pairUuid,
          'features': {'health': true},
          'healthPresent': true,
          'healthObservedAt': DateTime.now().millisecondsSinceEpoch,
          'healthDashboardJson': jsonEncode({
            'schemaVersion': 2,
            'generatedAtMs': DateTime.now().millisecondsSinceEpoch,
            'counts': {'totalRecords': 4},
            'vitals': {
              'heightM': {'tsMs': 1700000000000, 'v': 1.82},
              'bmi': {'tsMs': 1700000000000, 'v': 23.4},
              'leanBodyMassKg': {'tsMs': 1700000000000, 'v': 64.5},
              'bloodPressureSystolicMmHg': {'tsMs': 1700000000000, 'v': 118},
              'highHeartRateEvents7d': 2,
            },
          }),
        });

        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: const CupertinoApp(home: HealthActivityScreen()),
          ),
        );
        await tester.pumpAndSettle();

        // Fake unsynced switches must never appear on HealthActivityScreen.
        expect(find.byType(CupertinoSwitch), findsNothing);
        expect(find.byType(VitalsSectionCard), findsOneWidget);
        expect(find.text('182'), findsOneWidget);
        expect(find.text('23.4'), findsOneWidget);
        expect(find.text('64.5'), findsOneWidget);
        expect(find.text('118/—'), findsOneWidget);
        expect(find.text('High HR ×2'), findsOneWidget);
        expect(tester.takeException(), isNull);

        // Direct VitalsSectionCard verification for height-only vitals (hasAnyData == true).
        await tester.pumpWidget(
          const CupertinoApp(
            home: CupertinoPageScaffold(
              child: SingleChildScrollView(
                child: VitalsSectionCard(
                  vitals: VitalsDashboard(
                    heightM: TimedMetricPoint(
                      timestampMs: 1700000000000,
                      value: 1.75,
                    ),
                  ),
                ),
              ),
            ),
          ),
        );
        expect(find.text('175'), findsOneWidget);
        expect(find.text('Height'), findsOneWidget);

        await tester.pumpWidget(const SizedBox());
        await tester.pump();
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );
  });

  group('Health cards, charts, browse view, and primitives', () {
    testWidgets(
      'ActivityTrendChart switches interactively between Move, Exercise, Stand, Steps, and Distance',
      (tester) async {
        final trend = [
          const DailyActivityPoint(
            dateIso: '2026-11-29',
            activeEnergyKcal: 420,
            exerciseMinutes: 25,
            standHours: 10,
            steps: 6400,
            distanceMeters: 4800,
          ),
          const DailyActivityPoint(
            dateIso: '2026-11-30',
            activeEnergyKcal: 680,
            exerciseMinutes: 48,
            standHours: 13,
            steps: 10500,
            distanceMeters: 8200,
          ),
        ];

        await tester.pumpWidget(
          CupertinoApp(
            localizationsDelegates: AppLocalizations.localizationsDelegates,
            supportedLocales: AppLocalizations.supportedLocales,
            locale: const Locale('en'),
            home: CupertinoPageScaffold(
              child: Center(
                child: ActivityTrendChart(trend: trend, dense: false),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        expect(find.text('Max 680 kcal'), findsOneWidget);

        await tester.tap(find.text('Exercise'));
        await tester.pumpAndSettle();
        expect(find.text('Max 48 min'), findsOneWidget);

        await tester.tap(find.text('Stand'));
        await tester.pumpAndSettle();
        expect(find.text('Max 13 hr'), findsOneWidget);

        await tester.tap(find.text('Steps'));
        await tester.pumpAndSettle();
        expect(find.text('Max 10500 steps'), findsOneWidget);

        await tester.tap(find.text('Distance'));
        await tester.pumpAndSettle();
        expect(find.text('Max 8.2 km'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'HealthCategoryBrowseView surfaces observed-only categories and honest sleep efficiency label',
      (tester) async {
        final basePayload = sampleHealthDashboardPayload();
        final dashboard = HealthDashboard.fromBridge({
          'connected': true,
          'healthPresent': true,
          'healthObservedAt': 1796137200000,
          'healthDashboardJson': jsonEncode({
            ...basePayload,
            'wellness': {
              'handwashingEventsToday': 3,
              'handwashingAvgDurationSec': 20.0,
              'menstrualFlowLatest': {'tsMs': 1796100000000, 'v': 3},
              'recentSymptoms7d': {'Headache': 2},
            },
          }),
        })!;

        await tester.pumpWidget(
          CupertinoApp(
            localizationsDelegates: AppLocalizations.localizationsDelegates,
            supportedLocales: AppLocalizations.supportedLocales,
            locale: const Locale('en'),
            home: CupertinoPageScaffold(
              child: SingleChildScrollView(
                child: HealthCategoryBrowseView(
                  dashboard: dashboard,
                  sleep: dashboard.sleep,
                  sleepSegments: dashboard.sleepSegments,
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        expect(find.text('Sleep Efficiency (est.)'), findsOneWidget);
        expect(find.text('Sleep Score'), findsNothing);
        expect(find.text('Body Measurements'), findsOneWidget);
        expect(find.text('Mobility'), findsOneWidget);
        expect(find.text('Hearing'), findsOneWidget);
        expect(find.text('Cycle & Symptoms'), findsOneWidget);
        expect(find.text('Mindfulness & Hygiene'), findsOneWidget);
        expect(tester.takeException(), isNull);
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
      'HealthSectionCard, HealthMetricGrid, HealthProgressBar, HealthEmptyState, and LegacyMeasurementsCard render cleanly',
      (tester) async {
        var synced = false;
        await tester.pumpWidget(
          CupertinoApp(
            localizationsDelegates: AppLocalizations.localizationsDelegates,
            supportedLocales: AppLocalizations.supportedLocales,
            locale: const Locale('en'),
            home: CupertinoPageScaffold(
              child: ListView(
                children: [
                  const HealthSectionCard(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        HealthSectionTitle('METRICS'),
                        SizedBox(height: 8),
                        HealthMetricGrid(
                          minTileWidth: 110,
                          children: [
                            HealthMetricTile(
                              icon: CupertinoIcons.heart_fill,
                              color: IosColors.systemRed,
                              label: 'Heart Rate',
                              value: '72',
                              unit: 'bpm',
                              detail: '58–94',
                            ),
                            HealthMetricTile(
                              icon: CupertinoIcons.drop_fill,
                              color: IosColors.systemBlue,
                              label: 'Blood Oxygen',
                              value: '98',
                              unit: '%',
                              accentUnit: false,
                            ),
                          ],
                        ),
                        SizedBox(height: 8),
                        HealthProgressBar(
                          title: 'Deep',
                          valueText: '1h 30m',
                          progress: 0.4,
                          color: IosColors.systemIndigo,
                        ),
                      ],
                    ),
                  ),
                  LegacyMeasurementsCard(
                    health: HealthMetrics(
                      heartRateBpm: 68,
                      heartRateTimestamp: DateTime.fromMillisecondsSinceEpoch(
                        1796137200000,
                      ),
                      stepCount: 4200,
                      distanceMeters: 3100,
                      activeCalories: 350,
                      calorieGoal: 500,
                      exerciseMinutes: 20,
                      exerciseGoalMinutes: 30,
                      standHours: 8,
                      standGoalHours: 12,
                    ),
                  ),
                  HealthEmptyState(
                    connected: true,
                    syncing: false,
                    onSync: () => synced = true,
                    statusMessage: 'Queued',
                  ),
                ],
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        expect(tester.takeException(), isNull);
        expect(find.text('METRICS'), findsOneWidget);
        expect(find.text('72'), findsOneWidget);
        expect(find.text('Deep'), findsOneWidget);
        expect(find.text('4200'), findsOneWidget);

        await tester.ensureVisible(find.text('Sync Now'));
        await tester.tap(find.text('Sync Now'));
        expect(synced, isTrue);
      },
    );
  });
}
