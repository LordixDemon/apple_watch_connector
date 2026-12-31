@Tags(['unit'])
library;

import 'dart:convert';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/models/health_dashboard.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/services/activity_widget_service.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_watch_face_api.dart';

const _channel = MethodChannel(ActivityWidgetService.channelName);

List<MethodCall> _mockActivityWidgetChannel() {
  final calls = <MethodCall>[];
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  messenger.setMockMethodCallHandler(_channel, (call) async {
    calls.add(call);
    return true;
  });
  addTearDown(() => messenger.setMockMethodCallHandler(_channel, null));
  return calls;
}

HealthDashboard _dashboard({
  int generatedAtMs = 1796137200000,
  String dateIso = '2026-12-29',
  bool paused = false,
  bool includeValues = true,
  double move = 692,
  double exercise = 15,
  int stand = 13,
}) => HealthDashboard(
  generatedAtMs: generatedAtMs,
  live: true,
  activity: ActivityDashboard(
    dateIso: dateIso,
    activeEnergyKcal: includeValues ? move : null,
    activeEnergyGoalKcal: 900,
    exerciseMinutes: includeValues ? exercise : null,
    exerciseGoalMinutes: 45,
    standHours: includeValues ? stand : null,
    standHourGoal: 12,
    ringsPaused: paused,
    sevenDayTrend: const [
      DailyActivityPoint(
        dateIso: '2026-12-28',
        activeEnergyKcal: 500,
        exerciseMinutes: 30,
        standHours: 10,
        steps: 6000,
        distanceMeters: 4200,
      ),
    ],
  ),
);

Map<String, dynamic> _bridgePayload({
  double move = 692,
  double exercise = 15,
  int stand = 13,
  int generatedAtMs = 1796137200000,
}) => {
  'schemaVersion': 2,
  'generatedAtMs': generatedAtMs,
  'activity': {
    'dateIso': '2026-12-29',
    'activeEnergyKcal': move,
    'activeEnergyGoalKcal': 900,
    'exerciseMinutes': exercise,
    'exerciseGoalMinutes': 45,
    'standHours': stand,
    'standHourGoal': 12,
    'ringsPaused': false,
  },
};

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    debugDefaultTargetPlatformOverride = TargetPlatform.android;
    ActivityWidgetService.debugInvokeOverride = null;
  });

  tearDown(() {
    ActivityWidgetService.debugInvokeOverride = null;
    debugDefaultTargetPlatformOverride = null;
  });

  test(
    'payloadFromDashboard carries only 9 ring fields plus allowOlder and strips history/ids',
    () {
      final payload = ActivityWidgetService.payloadFromDashboard(
        _dashboard(),
        allowOlder: true,
      );
      expect(payload, {
        'dateIso': '2026-12-29',
        'activeEnergyKcal': 692.0,
        'activeEnergyGoalKcal': 900.0,
        'exerciseMinutes': 15.0,
        'exerciseGoalMinutes': 45.0,
        'standHours': 13,
        'standHourGoal': 12,
        'ringsPaused': false,
        'generatedAtMs': 1796137200000,
        'allowOlder': true,
      });
      expect(payload!.containsKey('pairId'), isFalse);
      expect(payload.containsKey('sevenDayTrend'), isFalse);
    },
  );

  test('payloadFromDashboard omits unobserved goals and returns null without totals', () {
    final partial = HealthDashboard(
      generatedAtMs: 1,
      live: true,
      activity: const ActivityDashboard(standHours: 9, ringsPaused: true),
    );
    expect(ActivityWidgetService.payloadFromDashboard(partial), {
      'standHours': 9,
      'ringsPaused': true,
      'generatedAtMs': 1,
      'allowOlder': false,
    });

    final goalsOnly = HealthDashboard(
      generatedAtMs: 1,
      live: true,
      activity: const ActivityDashboard(
        activeEnergyGoalKcal: 900,
        standHourGoal: 12,
      ),
    );
    expect(ActivityWidgetService.payloadFromDashboard(goalsOnly), isNull);
  });

  test('empty ring update is a no-op and never wipes existing snapshot', () async {
    final calls = _mockActivityWidgetChannel();
    await ActivityWidgetService.update(_dashboard(includeValues: false));
    expect(calls, isEmpty);
  });

  test('update, clear, and debugInvokeOverride respect Android-only gating', () async {
    final recorded = <(String, Object?)>[];
    ActivityWidgetService.debugInvokeOverride = (method, args) async {
      recorded.add((method, args));
    };

    await ActivityWidgetService.update(_dashboard(), allowOlder: true);
    await ActivityWidgetService.clear();
    expect(recorded.map((e) => e.$1), ['update', 'clear']);
    expect((recorded.first.$2 as Map)['allowOlder'], isTrue);

    recorded.clear();
    debugDefaultTargetPlatformOverride = TargetPlatform.macOS;
    await ActivityWidgetService.update(_dashboard(), allowOlder: true);
    await ActivityWidgetService.clear();
    expect(recorded, isEmpty);
  });

  test('missing native handler and PlatformException are safely ignored', () async {
    await expectLater(ActivityWidgetService.update(_dashboard()), completes);
    await expectLater(ActivityWidgetService.clear(), completes);

    ActivityWidgetService.debugInvokeOverride = (_, _) async {
      throw PlatformException(code: 'INVALID');
    };
    await expectLater(ActivityWidgetService.update(_dashboard()), completes);
    await expectLater(ActivityWidgetService.clear(), completes);
  });

  test(
    'WatchProvider seeds cached dashboard with allowOlder=false when live is absent, skips redundant cache push when live is present',
    () async {
      final calls = _mockActivityWidgetChannel();
      final prefs = await SharedPreferences.getInstance();
      final storage = SettingsStorage(prefs);
      final cachedRaw = jsonEncode(
        _bridgePayload(move: 300, exercise: 10, stand: 4, generatedAtMs: 1000),
      );
      final envelope = HealthDashboard.encodeCacheEnvelope(
        pairId: 'pair-a',
        rawDashboardJson: cachedRaw,
        observedAtMs: 1000,
      )!;
      await storage.saveCachedHealthDashboard(envelope);

      // Case 1: Startup with cache only (no live dashboard yet) -> allowOlder: false.
      final transport1 = FakeBridgeTransport();
      final bridge1 = WatchBridgeService(transport: transport1);
      final provider1 = WatchProvider(
        storage: storage,
        bridge: bridge1,
        apiService: NoNetworkWatchFaceApi(),
      );
      await Future<void>.delayed(const Duration(milliseconds: 20));
      expect(calls.map((c) => c.method), ['update']);
      expect((calls.single.arguments as Map)['activeEnergyKcal'], 300.0);
      expect((calls.single.arguments as Map)['allowOlder'], isFalse);
      provider1.dispose();
      bridge1.dispose();
      await transport1.close();

      // Case 2: Startup when bridge ALREADY holds a live dashboard -> single live push (allowOlder: true), NO cache push!
      calls.clear();
      final transport2 = FakeBridgeTransport();
      final bridge2 = WatchBridgeService(transport: transport2);
      transport2.publishConnection({
        'connected': true,
        'hasPair': true,
        'pairId': 'pair-a',
        'features': {'health': true},
        'healthPresent': true,
        'healthObservedAt': 2000,
        'healthDashboardJson': jsonEncode(
          _bridgePayload(move: 692, exercise: 15, stand: 13, generatedAtMs: 2000),
        ),
      });
      await Future<void>.delayed(const Duration(milliseconds: 20));

      final provider2 = WatchProvider(
        storage: storage,
        bridge: bridge2,
        apiService: NoNetworkWatchFaceApi(),
      );
      await Future<void>.delayed(const Duration(milliseconds: 20));
      expect(calls.map((c) => c.method), ['update']);
      expect((calls.single.arguments as Map)['activeEnergyKcal'], 692.0);
      expect((calls.single.arguments as Map)['allowOlder'], isTrue);
      provider2.dispose();
      bridge2.dispose();
      await transport2.close();
    },
  );

  test(
    'WatchProvider pushes live updates with allowOlder=true and clears on pair switch, clearLocalPairing, and applied unpairWatch',
    () async {
      final calls = _mockActivityWidgetChannel();
      final prefs = await SharedPreferences.getInstance();
      var unpairApplied = false;
      final transport = FakeBridgeTransport(
        onInvoke: (method, _) async {
          if (method == 'unpairWatch') {
            return {'status': unpairApplied ? 'APPLIED' : 'REJECTED'};
          }
          return {'status': 'QUEUED'};
        },
      );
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

      // Live health update -> allowOlder: true
      transport.publishConnection({
        'connected': true,
        'hasPair': true,
        'pairId': 'pair-a',
        'features': {'health': true},
        'healthPresent': true,
        'healthObservedAt': 1796137200000,
        'healthDashboardJson': jsonEncode(_bridgePayload()),
      });
      await Future<void>.delayed(const Duration(milliseconds: 20));
      expect(calls.map((c) => c.method), ['update']);
      expect((calls.single.arguments as Map)['activeEnergyKcal'], 692.0);
      expect((calls.single.arguments as Map)['allowOlder'], isTrue);

      // Pair switch -> clear then update
      calls.clear();
      transport.publishConnection({
        'connected': true,
        'hasPair': true,
        'pairId': 'pair-b',
        'features': {'health': true},
        'healthPresent': true,
        'healthObservedAt': 1796140800000,
        'healthDashboardJson': jsonEncode(
          _bridgePayload(move: 420, exercise: 32, stand: 7, generatedAtMs: 1796140800000),
        ),
      });
      await Future<void>.delayed(const Duration(milliseconds: 20));
      expect(calls.map((c) => c.method), ['clear', 'update']);
      expect((calls.last.arguments as Map)['activeEnergyKcal'], 420.0);
      expect((calls.last.arguments as Map)['allowOlder'], isTrue);

      // Rejected unpairWatch does NOT clear widget.
      calls.clear();
      unpairApplied = false;
      await provider.unpairWatch();
      await Future<void>.delayed(const Duration(milliseconds: 20));
      expect(calls, isEmpty);

      // Applied unpairWatch clears widget.
      unpairApplied = true;
      await provider.unpairWatch();
      await Future<void>.delayed(const Duration(milliseconds: 20));
      expect(calls.map((c) => c.method), ['clear']);

      // clearLocalPairing clears widget.
      calls.clear();
      await provider.clearLocalPairing();
      await Future<void>.delayed(const Duration(milliseconds: 20));
      expect(calls.map((c) => c.method), ['clear']);
    },
  );

  test(
    'WatchProvider does not re-emit cached widget updates on subsequent disconnected _changed() notifications',
    () async {
      final calls = _mockActivityWidgetChannel();
      final prefs = await SharedPreferences.getInstance();
      final storage = SettingsStorage(prefs);
      final cachedRaw = jsonEncode(
        _bridgePayload(move: 300, exercise: 10, stand: 4, generatedAtMs: 1000),
      );
      final envelope = HealthDashboard.encodeCacheEnvelope(
        pairId: 'pair-a',
        rawDashboardJson: cachedRaw,
        observedAtMs: 1000,
      )!;
      await storage.saveCachedHealthDashboard(envelope);

      final transport = FakeBridgeTransport(
        onInvoke: (method, _) async {
          if (method == 'unpairWatch') {
            return {'status': 'REJECTED'};
          }
          return {'status': 'QUEUED'};
        },
      );
      final bridge = WatchBridgeService(transport: transport);
      final provider = WatchProvider(
        storage: storage,
        bridge: bridge,
        apiService: NoNetworkWatchFaceApi(),
      );
      addTearDown(() async {
        provider.dispose();
        bridge.dispose();
        await transport.close();
      });

      await Future<void>.delayed(const Duration(milliseconds: 20));
      expect(calls.map((c) => c.method), ['update']);
      expect((calls.single.arguments as Map)['activeEnergyKcal'], 300.0);
      expect((calls.single.arguments as Map)['allowOlder'], isFalse);
      expect(provider.isHealthCached, isTrue);

      var notifications = 0;
      provider.addListener(() => notifications++);
      calls.clear();

      // Offline bridge status update triggers _changed() without a live dashboard.
      transport.publishConnection({
        'connected': false,
        'hasPair': true,
        'pairId': 'pair-a',
        'state': 'CONNECTING',
      });
      await Future<void>.delayed(const Duration(milliseconds: 20));

      // Offline rejected unpairWatch triggers _changed() on start and finish.
      await provider.unpairWatch();
      await Future<void>.delayed(const Duration(milliseconds: 20));

      expect(notifications, greaterThanOrEqualTo(2));
      expect(provider.isHealthCached, isTrue);
      expect(calls, isEmpty);
    },
  );
}
