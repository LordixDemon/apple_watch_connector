import 'dart:convert';
import 'package:apple_watch_companion/l10n/generated/app_localizations.dart';
import 'package:apple_watch_companion/main.dart';
import 'package:apple_watch_companion/providers/watch_connection_provider.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/health_activity_screen.dart';
import 'package:apple_watch_companion/services/native_gallery_collections.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/services/watch_face_api_service.dart';
import 'package:apple_watch_companion/theme/ios_colors.dart';
import 'package:apple_watch_companion/widgets/health/fitness_bento_widgets.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/ios26_controls.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

class _EmptyFacesClient extends http.BaseClient {
  @override
  Future<http.StreamedResponse> send(http.BaseRequest request) async =>
      http.StreamedResponse(Stream.value(utf8.encode('{"faces": []}')), 200);
}

void main() {
  testWidgets(
    '4-tab LiquidGlassTabBar shows Watch, Faces, Health, Discover and switches cleanly at compact width',
    (tester) async {
      await tester.runAsync(NativeGalleryCollections.load);
      tester.view.physicalSize = const Size(320, 640);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.reset);

      SharedPreferences.setMockInitialValues({});
      final prefs = await SharedPreferences.getInstance();
      final bridge = WatchBridgeService(
        events: Stream.multi(
          (controller) => controller.add({
            'type': 'connection',
            'data': {
              'bridgeAvailable': true,
              'identityKnown': true,
              'hasPair': true,
              'connected': true,
              'operationalEligible': true,
              'productType': 'Watch7,5',
              'modelName': 'Apple Watch Ultra 2',
              'features': {
                'nativeFaces': true,
                'watchSettings': true,
                'health': true,
                'notificationRelay': true,
                'telemetry': true,
              },
            },
          }),
        ),
      );
      final api = WatchFaceApiService(client: _EmptyFacesClient());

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
          child: const AppleWatchCompanionApp(),
        ),
      );
      await tester.pumpAndSettle();

      final bar = tester.widget<LiquidGlassTabBar>(
        find.byType(LiquidGlassTabBar),
      );
      expect(bar.items, hasLength(4));
      expect(find.text('Apple Watch Ultra 2'), findsWidgets);

      // Inline Settings Search filters live rows and clears cleanly.
      await tester.enterText(
        find.byType(CupertinoSearchTextField).first,
        'diagnostics',
      );
      await tester.pump();
      expect(find.text('Connection diagnostics'), findsOneWidget);

      await tester.enterText(find.byType(CupertinoSearchTextField).first, '');
      await tester.pump();

      // Switch to Health tab -> HealthActivityScreen is mounted cleanly.
      await tester.tap(
        find.descendant(
          of: find.byType(LiquidGlassTabBar),
          matching: find.text('Health'),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.byType(HealthActivityScreen), findsOneWidget);
      expect(tester.takeException(), isNull);

      await tester.pumpWidget(const SizedBox());
      bridge.dispose();
    },
  );

  testWidgets('HealthActivityScreen toggles Fitness Bento and Health Ambient Categories', (
    tester,
  ) async {
    SharedPreferences.setMockInitialValues({});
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
      apiService: WatchFaceApiService(client: _EmptyFacesClient()),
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
  });

  testWidgets('Ios26Switch and Ios26Slider emit updated values cleanly', (
    tester,
  ) async {
    var toggled = false;
    var sliderVal = 0.25;
    await tester.pumpWidget(
      CupertinoApp(
        home: StatefulBuilder(
          builder: (context, setState) => CupertinoPageScaffold(
            backgroundColor: IosColors.systemBackground,
            child: Column(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                Ios26Switch(
                  value: toggled,
                  onChanged: (v) => setState(() => toggled = v),
                ),
                Ios26Slider(
                  value: sliderVal,
                  divisions: 4,
                  onChanged: (v) => setState(() => sliderVal = v),
                ),
              ],
            ),
          ),
        ),
      ),
    );

    await tester.tap(find.byType(Ios26Switch));
    await tester.pumpAndSettle();
    expect(toggled, isTrue);

    await tester.tap(find.byType(Ios26Slider));
    await tester.pumpAndSettle();
    expect(sliderVal, greaterThan(0.25));
    expect(tester.takeException(), isNull);
  });
}
