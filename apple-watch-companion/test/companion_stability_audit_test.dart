import 'dart:async';
import 'dart:convert';
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/app/companion_app.dart';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/health_dashboard.dart';
import 'package:apple_watch_companion/models/native_watch_settings.dart';
import 'package:apple_watch_companion/models/notification_relay_state.dart';
import 'package:apple_watch_companion/models/watch_face.dart';
import 'package:apple_watch_companion/providers/watch_connection_provider.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/connection/watch_connection_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/health_activity_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/software_update_screen.dart';
import 'package:apple_watch_companion/services/bridge_observation.dart';
import 'package:apple_watch_companion/services/bridge_transport.dart';
import 'package:apple_watch_companion/services/optical/optical_frame.dart';
import 'package:apple_watch_companion/services/optical/optical_reader.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/services/watch_face_api_service.dart';
import 'package:apple_watch_companion/widgets/health/vitals_section_card.dart';
import 'package:apple_watch_companion/widgets/ios_nav_bar.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'package:apple_watch_companion/widgets/notification_relay_panel.dart';

class _StubTransport implements BridgeTransport {
  final controller = StreamController<dynamic>.broadcast();
  final calls = <(String, Map<String, dynamic>?)>[];
  Future<dynamic> Function(String method, Map<String, dynamic>? arguments)?
  onInvoke;

  @override
  Stream<dynamic> get events => controller.stream;

  @override
  Future<dynamic> invoke(
    String method, [
    Map<String, dynamic>? arguments,
  ]) async {
    calls.add((method, arguments));
    if (onInvoke != null) return onInvoke!(method, arguments);
    return {'status': 'QUEUED'};
  }

  void publish(Map<String, dynamic> data) =>
      controller.add({'type': 'connection', 'data': data});
}

class _NoNetworkFaces extends WatchFaceApiService {
  @override
  Future<List<WatchFace>> loadCachedFaces() async => [];

  @override
  Future<List<WatchFace>> fetchRemoteFaces({String endpoint = ''}) async => [];
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    Strings.resetToDefault();
  });

  tearDown(Strings.resetToDefault);

  testWidgets(
    'MainNavigationScreen survives nativeFaces toggling true -> false -> true on Discover tab',
    (tester) async {
      final transport = _StubTransport()
        ..onInvoke = (method, arguments) async => {'status': 'APPLIED'};
      final bridge = WatchBridgeService(transport: transport);
      final storage = SettingsStorage(await SharedPreferences.getInstance());
      final provider = WatchProvider(
        storage: storage,
        bridge: bridge,
        apiService: _NoNetworkFaces(),
      );
      final connection = WatchConnectionProvider(bridge: bridge);

      transport.publish({
        'bridgeAvailable': true,
        'connected': true,
        'features': {'nativeFaces': true, 'watchSettings': true},
      });

      await tester.pumpWidget(
        MultiProvider(
          providers: [
            ChangeNotifierProvider<WatchProvider>.value(value: provider),
            ChangeNotifierProvider<WatchConnectionProvider>.value(
              value: connection,
            ),
          ],
          child: const AppleWatchCompanionApp(),
        ),
      );
      await tester.pump(const Duration(milliseconds: 200));

      // Navigate to Discover (index 2 when Face Gallery tab is shown).
      await tester.tap(find.text('Discover'));
      await tester.pumpAndSettle();
      expect(find.text('WATCH COMPANION'), findsOneWidget);

      // Hide Face Gallery while on index 2 -> controller must rebuild cleanly at index 1 without RangeError.
      transport.publish({
        'bridgeAvailable': true,
        'connected': true,
        'features': {'nativeFaces': false, 'watchSettings': true},
      });
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      expect(
        tester.widget<LiquidGlassTabBar>(find.byType(LiquidGlassTabBar)).items,
        hasLength(2),
      );
      expect(find.text('WATCH COMPANION'), findsOneWidget);

      // Show Face Gallery again -> Discover stays stable without throwing.
      transport.publish({
        'bridgeAvailable': true,
        'connected': true,
        'features': {'nativeFaces': true, 'watchSettings': true},
      });
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      expect(
        tester.widget<LiquidGlassTabBar>(find.byType(LiquidGlassTabBar)).items,
        hasLength(3),
      );

      await tester.pumpWidget(const SizedBox());
      await tester.pump();
      connection.dispose();
      provider.dispose();
      bridge.dispose();
      await transport.controller.close();
    },
  );

  test(
    'WatchBridgeService suppresses repeated faceCollection emissions on identical disconnected events',
    () async {
      final transport = _StubTransport()
        ..onInvoke = (method, arguments) async => {'status': 'APPLIED'};
      final bridge = WatchBridgeService(transport: transport);
      var faceEvents = 0;
      final sub = bridge.faceCollectionStream.listen((_) => faceEvents++);

      for (var i = 0; i < 10; i++) {
        transport.publish({
          'bridgeAvailable': true,
          'connected': false,
          'bridgeJournal': 'poll $i',
        });
      }
      await Future<void>.delayed(Duration.zero);
      expect(faceEvents, 0);

      await sub.cancel();
      bridge.dispose();
      await transport.controller.close();
    },
  );

  const pairUuid = '125c3d32-adf0-4d49-bc7c-6ed0f7b8a999';
  const epochUuid = '225c3d32-adf0-4d49-bc7c-6ed0f7b8a999';

  test(
    'BridgeCommands preserves TIMEOUT -> UNKNOWN and REJECTED -> REJECTED instead of UNAVAILABLE',
    () async {
      var code = 'TIMEOUT';
      final transport = _StubTransport()
        ..onInvoke = (method, arguments) async {
          throw PlatformException(code: code, message: 'simulated');
        };
      final bridge = WatchBridgeService(transport: transport);
      transport.publish({
        'bridgeAvailable': true,
        'connected': true,
        'pairId': pairUuid,
        'faceCollectionEpoch': epochUuid,
        'features': {
          'watchSettings': true,
          'nativeFaces': true,
          'softwareUpdates': true,
        },
        'softwareUpdate': {
          'pairId': pairUuid,
          'epoch': epochUuid,
          'known': true,
          'phase': 'IDLE',
          'observedAt': DateTime.now().millisecondsSinceEpoch,
          'scanCompleted': false,
          'installAttempted': false,
          'stalled': false,
          'termsAccepted': false,
        },
      });
      await Future<void>.delayed(Duration.zero);
      final baseline = bridge.softwareUpdate;
      expect(baseline.canQuery, isTrue);

      expect(
        await bridge.setWatchSetting(NativeWatchSetting.time24Hour, true),
        'UNKNOWN',
      );
      expect(await bridge.refreshFaceCollection(), 'UNKNOWN');
      expect(
        await bridge.updateSoftware('querySoftwareUpdate', baseline),
        'UNKNOWN',
      );

      code = 'REJECTED';
      expect(
        await bridge.setWatchSetting(NativeWatchSetting.time24Hour, true),
        'REJECTED',
      );
      expect(await bridge.refreshFaceCollection(), 'REJECTED');
      expect(
        await bridge.updateSoftware('querySoftwareUpdate', baseline),
        'REJECTED',
      );

      bridge.dispose();
      await transport.controller.close();
    },
  );

  test(
    'WatchConnectionProvider survives late stream events after dispose and resets sending on unexpected error',
    () async {
      final transport = _StubTransport();
      transport.onInvoke = (method, arguments) async =>
          throw StateError('boom');
      final bridge = WatchBridgeService(transport: transport);
      final provider = WatchConnectionProvider(bridge: bridge);

      var notifications = 0;
      provider.addListener(() => notifications++);

      final receipt = await provider.command('disconnectWatch');
      expect(receipt, 'UNAVAILABLE');
      expect(provider.sending, isFalse);
      expect(notifications, 2);

      // Disposing twice is idempotent and late events do not throw.
      provider.dispose();
      provider.dispose();
      transport.publish({
        'bridgeAvailable': true,
        'connected': true,
        'pairId': 'late-pair',
      });
      await Future<void>.delayed(Duration.zero);

      bridge.dispose();
      await transport.controller.close();
    },
  );

  test(
    'BridgeObservation ignores empty productType and disconnectLocally clears stale health',
    () async {
      final obs = BridgeObservation.decode({
        'bridgeAvailable': true,
        'connected': true,
        'productType': '',
        'deviceName': 'My Ultra',
        'batteryLevel': 88,
      });
      expect(obs.device.name, 'My Ultra');
      expect(obs.device.model, '—');
      expect(obs.device.modelIdentifier, '—');
      expect(obs.device.batteryLevel, 88);

      final transport = _StubTransport()
        ..onInvoke = (method, arguments) async => {'status': 'APPLIED'};
      final bridge = WatchBridgeService(transport: transport);
      final storage = SettingsStorage(await SharedPreferences.getInstance());
      final provider = WatchProvider(
        storage: storage,
        bridge: bridge,
        apiService: _NoNetworkFaces(),
      );

      transport.controller.add({
        'type': 'health',
        'data': {
          'heartRateBpm': 72.0,
          'heartRateTimestamp': DateTime.now().millisecondsSinceEpoch,
          'activeCalories': 250.0,
          'calorieGoal': 500.0,
          'exerciseMinutes': 20,
          'exerciseGoalMinutes': 30,
          'standHours': 8,
          'standGoalHours': 12,
          'stepCount': 4000,
          'distanceMeters': 3100.0,
        },
      });
      await Future<void>.delayed(Duration.zero);
      expect(provider.hasHealthObservation, isTrue);
      expect(provider.health.heartRateBpm, 72.0);

      await provider.unpairWatch();
      expect(provider.hasHealthObservation, isFalse);
      expect(provider.health.heartRateBpm, 0.0);

      provider.dispose();
      bridge.dispose();
      await transport.controller.close();
    },
  );

  testWidgets(
    'SoftwareUpdateScreen omits (null) when build is absent and respects custom previousPageTitle',
    (tester) async {
      final transport = _StubTransport()
        ..onInvoke = (method, arguments) async => {'status': 'APPLIED'};
      final bridge = WatchBridgeService(transport: transport);
      final storage = SettingsStorage(await SharedPreferences.getInstance());
      final provider = WatchProvider(
        storage: storage,
        bridge: bridge,
        apiService: _NoNetworkFaces(),
      );

      transport.publish({
        'bridgeAvailable': true,
        'connected': true,
        'pairId': pairUuid,
        'faceCollectionEpoch': epochUuid,
        'features': {'softwareUpdates': true},
        'softwareUpdate': {
          'pairId': pairUuid,
          'epoch': epochUuid,
          'known': true,
          'phase': 'AVAILABLE',
          'targetVersion': '11.4',
          'observedAt': DateTime.now().millisecondsSinceEpoch,
          'scanCompleted': true,
          'installAttempted': false,
          'stalled': false,
          'termsAccepted': false,
        },
      });

      await tester.pumpWidget(
        ChangeNotifierProvider<WatchProvider>.value(
          value: provider,
          child: const CupertinoApp(
            home: SoftwareUpdateScreen(previousPageTitle: 'Discover'),
          ),
        ),
      );
      await tester.pump();
      await tester.pump();

      expect(find.text('watchOS 11.4'), findsOneWidget);
      expect(find.textContaining('null'), findsNothing);
      final navBar = tester.widget<Ios26NavigationBar>(
        find.byType(Ios26NavigationBar),
      );
      expect(navBar.previousPageTitle, 'Discover');

      await tester.pumpWidget(const SizedBox());
      await tester.pump();
      provider.dispose();
      bridge.dispose();
      await transport.controller.close();
    },
  );

  testWidgets(
    'HealthActivityScreen has no fake switches and VitalsSectionCard renders body composition & single-side BP',
    (tester) async {
      final transport = _StubTransport()
        ..onInvoke = (method, arguments) async => {'status': 'APPLIED'};
      final bridge = WatchBridgeService(transport: transport);
      final storage = SettingsStorage(await SharedPreferences.getInstance());
      final provider = WatchProvider(
        storage: storage,
        bridge: bridge,
        apiService: _NoNetworkFaces(),
      );

      transport.publish({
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
                  heightM: TimedMetricPoint(timestampMs: 1700000000000, value: 1.75),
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
      await transport.controller.close();
    },
  );

  testWidgets(
    'NotificationRelayPanel distinguishes empty search results from no observed apps',
    (tester) async {
      await tester.pumpWidget(
        CupertinoApp(
          home: CupertinoPageScaffold(
            child: SingleChildScrollView(
              child: NotificationRelayPanel(
                state: const NotificationRelayState(
                  available: true,
                  accessGranted: true,
                  listenerConnected: true,
                  enabled: true,
                  connected: true,
                  ready: true,
                  apps: [NotificationApp('com.example.chat', 'Chat', true)],
                ),
                requestAccess: () async => true,
                setPolicy: (_, {packageName}) async => 'STORED',
                sendTest: () async => (status: 'QUEUED', requestId: null),
              ),
            ),
          ),
        ),
      );

      expect(find.text('Chat'), findsOneWidget);
      await tester.enterText(find.byType(CupertinoSearchTextField), 'zzz');
      await tester.pump();

      expect(find.text('No matching apps'), findsOneWidget);
      expect(find.text('No apps observed yet'), findsNothing);
    },
  );

  test(
    'OpticalReader throws FormatException on invalid frames or non-UUID tokens',
    () async {
      const channel = MethodChannel('dev.applewatchandroid.companion/bridge');
      Map<String, dynamic> response = {'frames': 'bad', 'recognized': false};
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(channel, (call) async {
            if (call.method == 'processOpticalFrame') return response;
            return null;
          });
      addTearDown(
        () => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
            .setMockMethodCallHandler(channel, null),
      );

      final plane = OpticalPlane(Uint8List(4), 2, 1);
      final frame = OpticalFrame.fromYuv420(4, 4, plane, plane);
      final reader = OpticalReader();

      await expectLater(reader.add(frame), throwsA(isA<FormatException>()));

      response = {
        'frames': 1,
        'recognized': true,
        'token': 'not-a-valid-uuid-token-1234',
        'advertisedName': '12345ABC',
      };
      await expectLater(reader.add(frame), throwsA(isA<FormatException>()));
      await reader.close();
    },
  );

  testWidgets(
    'WatchConnectionScreen lets owner remove a saved watch after confirmation',
    (tester) async {
      final transport = _StubTransport();
      transport.onInvoke = (method, arguments) async {
        if (method == 'unpairWatch') {
          transport.publish({
            'bridgeAvailable': true,
            'identityKnown': true,
            'hasPair': false,
            'connected': false,
            'bluetoothPermission': true,
          });
          return {'status': 'APPLIED'};
        }
        return {'status': 'QUEUED'};
      };
      final bridge = WatchBridgeService(transport: transport);
      final storage = SettingsStorage(await SharedPreferences.getInstance());
      final provider = WatchProvider(
        storage: storage,
        bridge: bridge,
        apiService: _NoNetworkFaces(),
      );
      final connection = WatchConnectionProvider(bridge: bridge);

      transport.publish({
        'bridgeAvailable': true,
        'identityKnown': true,
        'hasPair': true,
        'pairId': pairUuid,
        'productType': 'Watch7,5',
        'operationalEligible': true,
        'connected': false,
        'bluetoothPermission': true,
      });

      await tester.pumpWidget(
        MultiProvider(
          providers: [
            ChangeNotifierProvider<WatchProvider>.value(value: provider),
            ChangeNotifierProvider<WatchConnectionProvider>.value(
              value: connection,
            ),
          ],
          child: const CupertinoApp(home: WatchConnectionScreen()),
        ),
      );
      await tester.pumpAndSettle();

      await tester.drag(find.byType(Scrollable).first, const Offset(0, -600));
      await tester.pumpAndSettle();
      await tester.ensureVisible(find.text('Remove Saved Watch'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Remove Saved Watch'));
      await tester.pumpAndSettle();

      expect(find.text('Remove Watch'), findsOneWidget);
      await tester.tap(find.text('Remove Watch'));
      await tester.pumpAndSettle();

      expect(
        transport.calls.any(
          (c) => c.$1 == 'unpairWatch' && c.$2?['pairId'] == pairUuid,
        ),
        isTrue,
      );
      expect(connection.state.hasPair, isFalse);
      expect(find.text('No paired watch'), findsOneWidget);
      expect(tester.takeException(), isNull);

      await tester.pumpWidget(const SizedBox());
      await tester.pump();
      connection.dispose();
      provider.dispose();
      bridge.dispose();
      await transport.controller.close();
    },
  );
}
