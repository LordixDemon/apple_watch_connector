import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/controllers/watch_observation_controller.dart';
import 'package:apple_watch_companion/models/notification_relay_state.dart';
import 'package:apple_watch_companion/models/watch_features.dart';
import 'package:apple_watch_companion/providers/watch_connection_provider.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/general_settings_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/notifications_screen.dart';
import 'package:apple_watch_companion/services/bridge_transport.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/widgets/notification_relay_panel.dart';

final Uint8List _valid1x1Png = Uint8List.fromList(const [
  0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
  0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
  0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
  0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4,
  0x89, 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41,
  0x54, 0x78, 0x9C, 0x63, 0x00, 0x01, 0x00, 0x00,
  0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4, 0x00,
  0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE,
  0x42, 0x60, 0x82,
]);

Map<String, dynamic> snapshot({
  bool access = true,
  bool connected = true,
  bool includeLegacyApps = true,
}) => {
  'bridgeAvailable': true,
  'connected': connected,
  'notificationAccessGranted': access,
  'notificationListenerConnected': true,
  'notificationRelayEnabled': true,
  'notificationRelayReady': true,
  'notificationPendingCount': 2,
  if (includeLegacyApps)
    'notificationApps': [
      {
        'packageName': 'org.example.chat',
        'name': 'Example Chat',
        'enabled': true,
      },
    ],
};

class _FakeTransport implements BridgeTransport {
  final StreamController<dynamic> controller =
      StreamController<dynamic>.broadcast();
  final List<({String method, Map<String, dynamic>? args})> calls = [];
  Future<dynamic> Function(String method, Map<String, dynamic>? args)? handler;

  @override
  Stream<dynamic> get events => controller.stream;

  @override
  Future<dynamic> invoke(
    String method, [
    Map<String, dynamic>? arguments,
  ]) async {
    calls.add((method: method, args: arguments));
    if (handler != null) return handler!(method, arguments);
    return {'status': 'STORED'};
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('dev.applewatchandroid.companion/bridge');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test(
    'NotificationRelayState parses all Phase 4/5 summary fields and preserves offline policy',
    () {
      final legacy = NotificationRelayState.fromBridge(snapshot());
      expect(legacy.nowPlayingEnabled, isNull);
      expect(legacy.notificationImages, isNull);
      expect(legacy.weatherMapsCompass, isNull);
      expect(legacy.screenOnMode, NotificationScreenOnMode.always);
      expect(legacy.onlyWhenScreenOff, isFalse);
      expect(legacy.mirrorDnd, isFalse);
      expect(legacy.watchPreferences.known, isFalse);
      expect(legacy.watchPreferences.indicator, isTrue);
      expect(legacy.watchPreferences.showSummaryWhenLocked, isTrue);
      expect(legacy.watchPreferences.tapToShowFullNotification, isFalse);
      expect(legacy.watchPreferences.coverToMute, isTrue);

      final legacyScreenOff = NotificationRelayState.fromBridge({
        ...snapshot(),
        'notificationOnlyWhenScreenOff': true,
      });
      expect(legacyScreenOff.screenOnMode, NotificationScreenOnMode.skip);
      expect(legacyScreenOff.onlyWhenScreenOff, isTrue);

      final rich = NotificationRelayState.fromBridge({
        ...snapshot(includeLegacyApps: false),
        'nowPlayingEnabled': false,
        'notificationImages': true,
        'weatherMapsCompass': false,
        'notificationScreenOnMode': 1,
        'notificationMirrorDnd': true,
        'watchNotificationIndicator': false,
        'watchShowSummaryWhenLocked': false,
        'watchTapToShowFullNotification': true,
        'watchCoverToMute': false,
        'notificationCatalogRevision': 17,
        'notificationBlockedCount': 5,
        'notificationQuietCount': 3,
        'lastLightsObservedMs': 1791253000123,
        'lastLightsPlayed': true,
      });
      expect(rich.apps, isEmpty);
      expect(rich.screenOnMode, NotificationScreenOnMode.deliverQuietly);
      expect(rich.onlyWhenScreenOff, isFalse);
      expect(rich.mirrorDnd, isTrue);
      expect(rich.watchPreferences.known, isTrue);
      expect(rich.watchPreferences.indicator, isFalse);
      expect(rich.watchPreferences.showSummaryWhenLocked, isFalse);
      expect(rich.watchPreferences.tapToShowFullNotification, isTrue);
      expect(rich.watchPreferences.coverToMute, isFalse);
      expect(rich.catalogRevision, 17);
      expect(rich.blockedCount, 5);
      expect(rich.quietCount, 3);
      expect(rich.lastLightsObservedMs, 1791253000123);
      expect(rich.lastLightsPlayed, isTrue);

      final offline = rich.disconnected();
      expect(offline.connected, isFalse);
      expect(offline.ready, isFalse);
      expect(offline.nowPlayingEnabled, isFalse);
      expect(offline.notificationImages, isTrue);
      expect(offline.weatherMapsCompass, isFalse);
      expect(offline.screenOnMode, NotificationScreenOnMode.deliverQuietly);
      expect(offline.mirrorDnd, isTrue);
      expect(offline.watchPreferences, rich.watchPreferences);
      expect(offline.catalogRevision, 17);
      expect(offline.blockedCount, 5);
      expect(offline.quietCount, 3);
      expect(offline.lastLightsObservedMs, 1791253000123);
      expect(offline.lastLightsPlayed, isTrue);
    },
  );

  test(
    'Missing permission or Watch connection cannot manufacture ready state',
    () {
      expect(NotificationRelayState.fromBridge({}).available, isFalse);
      // Desktop observation without Android listener booleans keeps available=false
      // while preserving Watch notification preferences, connected, and lights telemetry.
      final desktopOnly = NotificationRelayState.fromBridge({
        'bridgeAvailable': true,
        'connected': true,
        'watchNotificationIndicator': false,
        'watchShowSummaryWhenLocked': false,
        'watchTapToShowFullNotification': true,
        'watchCoverToMute': false,
        'lastLightsObservedMs': 1791253000999,
        'lastLightsPlayed': false,
      });
      expect(desktopOnly.available, isFalse);
      expect(desktopOnly.ready, isFalse);
      expect(desktopOnly.connected, isTrue);
      expect(desktopOnly.watchPreferences.known, isTrue);
      expect(desktopOnly.watchPreferences.indicator, isFalse);
      expect(desktopOnly.watchPreferences.showSummaryWhenLocked, isFalse);
      expect(desktopOnly.watchPreferences.tapToShowFullNotification, isTrue);
      expect(desktopOnly.watchPreferences.coverToMute, isFalse);
      expect(desktopOnly.lastLightsObservedMs, 1791253000999);
      expect(desktopOnly.lastLightsPlayed, isFalse);
      expect(
        NotificationRelayState.fromBridge(snapshot(access: false)).ready,
        isFalse,
      );
      expect(
        NotificationRelayState.fromBridge(snapshot(connected: false)).ready,
        isFalse,
      );
      expect(NotificationRelayState.fromBridge(snapshot()).ready, isTrue);
      final state = NotificationRelayState.fromBridge({
        ...snapshot(),
        'notificationApps': [
          {'packageName': 'bad\npackage', 'name': 'Bad', 'enabled': true},
          {
            'packageName': 'org.example.chat',
            'name': 'Example Chat',
            'enabled': false,
            'alertLevel': 2,
            'grouping': 1,
            'soundEnabled': false,
          },
          {
            'packageName': 'org.example.chat',
            'name': 'Duplicate',
            'enabled': true,
          },
          {
            'packageName': 'org.example.quiet',
            'name': 'Quiet Mail',
            'enabled': true,
            'alertLevel': 1,
            'grouping': 2,
            'soundEnabled': false,
          },
        ],
      });
      expect(state.apps.length, 2);
      expect(state.apps[0].enabled, isFalse);
      expect(state.apps[0].alertLevel, NotificationAlertLevel.off);
      expect(state.apps[0].grouping, NotificationGrouping.byApp);
      expect(state.apps[0].soundEnabled, isFalse);
      expect(state.apps[1].enabled, isTrue);
      expect(state.apps[1].deliversQuietly, isTrue);
      expect(state.apps[1].grouping, NotificationGrouping.off);
    },
  );

  test(
    'WatchFeatures maps Phase 4 notification IPC commands to notificationRelay',
    () {
      expect(
        WatchFeatures.featureForCommand('listNotificationApps'),
        'notificationRelay',
      );
      expect(
        WatchFeatures.featureForCommand('getNotificationAppIcons'),
        'notificationRelay',
      );
      expect(
        WatchFeatures.featureForCommand('notificationDiagnostics'),
        'notificationRelay',
      );
    },
  );

  test(
    'Opening settings is not a permission grant and policy/extended commands send exact IPC payloads',
    () async {
      final calls = <MethodCall>[];
      messenger.setMockMethodCallHandler(channel, (call) async {
        calls.add(call);
        if (call.method == 'requestNotificationAccess') {
          return {'status': 'OPENED'};
        }
        if (call.method == 'setNotificationRelay' &&
            (call.arguments as Map?)?['mode'] == 'watchNotificationSetting') {
          return {'status': 'QUEUED'};
        }
        return {'status': 'STORED'};
      });
      final bridge = WatchBridgeService(events: const Stream.empty());
      expect(await bridge.requestNotificationAccess(), isTrue);
      expect(bridge.notifications.accessGranted, isFalse);
      expect(
        await bridge.setNotificationRelay(
          false,
          packageName: 'org.example.chat',
        ),
        'STORED',
      );
      expect(calls.last.arguments, {
        'value': false,
        'packageName': 'org.example.chat',
      });

      expect(
        await bridge.setNotificationScreenOnMode(
          NotificationScreenOnMode.deliverQuietly,
        ),
        'STORED',
      );
      expect(calls.last.arguments, {
        'mode': 'screenOnMode',
        'screenOnMode': 1,
      });

      expect(await bridge.setNotificationMirrorDnd(true), 'STORED');
      expect(calls.last.arguments, {
        'mode': 'mirrorDnd',
        'enabled': true,
        'value': true,
      });

      expect(
        await bridge.setWatchNotificationSetting('coverToMute', false),
        'QUEUED',
      );
      expect(calls.last.arguments, {
        'mode': 'watchNotificationSetting',
        'setting': 'coverToMute',
        'enabled': false,
        'value': false,
      });

      expect(
        await bridge.setNotificationAppConfig(
          packageName: 'com.whatsapp',
          alertLevel: 1,
          grouping: 1,
          soundEnabled: false,
        ),
        'STORED',
      );
      expect(calls.last.arguments, {
        'mode': 'appConfig',
        'packageName': 'com.whatsapp',
        'alertLevel': 1,
        'grouping': 1,
        'soundEnabled': false,
      });

      expect(
        await bridge.setBulkNotificationApps(
          enabled: false,
          packages: const ['com.whatsapp', 'org.telegram.messenger'],
        ),
        'STORED',
      );
      expect(calls.last.arguments, {
        'mode': 'bulkApps',
        'enabled': false,
        'value': false,
        'packages': ['com.whatsapp', 'org.telegram.messenger'],
      });
      bridge.dispose();
    },
  );

  test(
    'Lazy listNotificationApps refreshes on catalogRevision change and icon loader batches <= 32 with cache',
    () async {
      SharedPreferences.setMockInitialValues({});
      final prefs = await SharedPreferences.getInstance();
      final storage = SettingsStorage(prefs);
      final transport = _FakeTransport();
      var currentRev = 1;
      var catalogCalls = 0;
      final iconBatchSizes = <int>[];

      transport.handler = (method, args) async {
        if (method == 'listNotificationApps') {
          catalogCalls++;
          return {
            'status': 'OK',
            'catalogRevision': currentRev,
            'blockedCount': currentRev == 1 ? 0 : 1,
            'quietCount': 0,
            'apps': [
              {
                'packageName': 'com.whatsapp',
                'name': 'WhatsApp',
                'enabled': currentRev == 1,
                'observed': true,
                'alertLevel': currentRev == 1 ? 2 : 0,
                'grouping': 0,
                'soundEnabled': true,
              },
            ],
          };
        }
        if (method == 'getNotificationAppIcons') {
          final pkgs = (args?['packages'] as List).cast<String>();
          iconBatchSizes.add(pkgs.length);
          return {
            'status': 'OK',
            'capped': false,
            'icons': {
              for (final pkg in pkgs)
                if (pkg != 'com.missing.icon') pkg: _valid1x1Png,
            },
          };
        }
        return {'status': 'STORED'};
      };

      final bridge = WatchBridgeService(transport: transport);
      final provider = WatchProvider(storage: storage, bridge: bridge);

      // Publish lightweight state with NO inline notificationApps.
      transport.controller.add({
        'type': 'connection',
        'data': {
          ...snapshot(includeLegacyApps: false),
          'notificationCatalogRevision': 1,
          'notificationBlockedCount': 0,
          'notificationQuietCount': 0,
        },
      });
      await Future<void>.delayed(Duration.zero);
      // Catalog has not been fetched yet (zero IPC bloat before screen opens).
      expect(catalogCalls, 0);
      expect(provider.notifications.apps, isEmpty);

      // Opening NotificationsScreen calls listNotificationApps() -> populates apps.
      final first = await provider.listNotificationApps();
      expect(first, isNotNull);
      expect(catalogCalls, 1);
      expect(provider.notifications.apps.single.packageName, 'com.whatsapp');
      expect(provider.notifications.apps.single.enabled, isTrue);

      // Re-calling at same revision serves cached result without extra IPC.
      await provider.listNotificationApps();
      expect(catalogCalls, 1);

      // Bumping catalogRevision on Bridge triggers automatic catalog refresh!
      currentRev = 2;
      transport.controller.add({
        'type': 'connection',
        'data': {
          ...snapshot(includeLegacyApps: false),
          'notificationCatalogRevision': 2,
          'notificationBlockedCount': 1,
          'notificationQuietCount': 0,
        },
      });
      await Future<void>.delayed(const Duration(milliseconds: 10));
      expect(catalogCalls, 2);
      expect(provider.notifications.apps.single.enabled, isFalse);

      // Requesting 40 packages + 1 missing splits strictly into batches <= 32 (32 + 9).
      final manyPkgs = [
        for (var i = 0; i < 40; i++) 'com.batch.app$i',
        'com.missing.icon',
      ];
      final loaded = await provider.loadNotificationAppIcons(manyPkgs);
      expect(iconBatchSizes, [32, 9]);
      expect(loaded.length, 40);
      expect(loaded.containsKey('com.missing.icon'), isFalse);

      // Re-requesting cached + already-known-missing packages makes ZERO new IPC calls.
      iconBatchSizes.clear();
      final cachedAgain = await provider.loadNotificationAppIcons(manyPkgs);
      expect(iconBatchSizes, isEmpty);
      expect(cachedAgain.length, 40);

      provider.dispose();
      bridge.dispose();
      await transport.controller.close();
    },
  );

  test(
    'Only correlated queue receipt accepts test; ACK is not display confirmation',
    () async {
      var receipt = <String, dynamic>{'status': 'QUEUED'};
      messenger.setMockMethodCallHandler(channel, (_) async => receipt);
      final bridge = WatchBridgeService(events: const Stream.empty());
      expect(
        (await bridge.queueNotificationTest('Test', 'Body')).status,
        'UNKNOWN',
      );
      receipt = {
        'status': 'QUEUED',
        'requestId': '10000000-0000-0000-0000-000000000001',
      };
      expect(await bridge.sendNotificationTest('Test', 'Body'), isTrue);
      receipt = {'status': 'APP_ACK_RECEIVED'};
      expect(await bridge.sendNotificationTest('Test', 'Body'), isFalse);
      bridge.dispose();
    },
  );

  test(
    'disconnectLocally clears notifications ready state and operationStatusStream works',
    () async {
      final events = StreamController<dynamic>.broadcast();
      final bridge = WatchBridgeService(events: events.stream);
      final obs = WatchObservationController(bridge: bridge);
      final ops = <Map<String, dynamic>>[];
      final s2 = bridge.operationStatusStream.listen(ops.add);

      events.add({'type': 'connection', 'data': snapshot()});
      events.add({
        'type': 'operation',
        'data': {'requestId': 'req-1', 'status': 'APP_ACK_RECEIVED'},
      });
      await Future<void>.delayed(Duration.zero);
      expect(obs.notifications.ready, isTrue);
      expect(obs.notifications.connected, isTrue);
      expect(ops.single['status'], 'APP_ACK_RECEIVED');

      obs.disconnectLocally();
      expect(obs.notifications.connected, isFalse);
      expect(obs.notifications.ready, isFalse);

      await s2.cancel();
      obs.dispose();
      bridge.dispose();
      await events.close();
    },
  );

  testWidgets(
    'Permission panel remains permission-required after opening settings',
    (tester) async {
      await tester.pumpWidget(
        CupertinoApp(
          home: CupertinoPageScaffold(
            child: ListView(
              children: [
                NotificationRelayPanel(
                  state: NotificationRelayState.fromBridge(
                    snapshot(access: false),
                  ),
                  requestAccess: () async => true,
                  setPolicy: (_, {packageName}) async => 'STORED',
                  sendTest: () async =>
                      (status: 'UNAVAILABLE', requestId: null),
                ),
              ],
            ),
          ),
        ),
      );
      await tester.tap(find.text('Allow Notification Access'));
      await tester.pumpAndSettle();
      expect(
        find.text('Allow notification access on your phone.'),
        findsOneWidget,
      );
      expect(find.text('Ready to forward phone notifications.'), findsNothing);
    },
  );

  testWidgets('Refused test does not show success', (tester) async {
    await tester.pumpWidget(
      CupertinoApp(
        home: CupertinoPageScaffold(
          child: ListView(
            children: [
              NotificationRelayPanel(
                state: NotificationRelayState.fromBridge(snapshot()),
                requestAccess: () async => true,
                setPolicy: (_, {packageName}) async => 'STORED',
                sendTest: () async => (status: 'UNAVAILABLE', requestId: null),
              ),
            ],
          ),
        ),
      ),
    );
    await tester.ensureVisible(find.text('Send Test Notification'));
    await tester.tap(find.text('Send Test Notification'));
    await tester.pumpAndSettle();
    expect(find.text('Notification Not Queued'), findsOneWidget);
    expect(find.text('Notification Queued'), findsNothing);
  });

  testWidgets(
    'Failed policy update retains observed switch and reports error',
    (tester) async {
      await tester.pumpWidget(
        CupertinoApp(
          home: CupertinoPageScaffold(
            child: ListView(
              children: [
                NotificationRelayPanel(
                  state: NotificationRelayState.fromBridge(snapshot()),
                  requestAccess: () async => false,
                  setPolicy: (_, {packageName}) async => 'REJECTED',
                  sendTest: () async =>
                      (status: 'UNAVAILABLE', requestId: null),
                ),
              ],
            ),
          ),
        ),
      );
      await tester.tap(find.byType(CupertinoSwitch).first);
      await tester.pumpAndSettle();
      expect(
        tester
            .widget<CupertinoSwitch>(find.byType(CupertinoSwitch).first)
            .value,
        isTrue,
      );
      expect(
        find.text('Could not save notification settings. Try again.'),
        findsOneWidget,
      );
    },
  );

  testWidgets(
    'LiveTestStatusDialog race-fix captures synchronous APP_ACK_RECEIVED emitted before dialog builds',
    (tester) async {
      final ops = StreamController<Map<String, dynamic>>.broadcast();
      const reqId = '10000000-0000-0000-0000-000000000077';
      String? capturedTitle;
      String? capturedMessage;

      await tester.pumpWidget(
        CupertinoApp(
          home: CupertinoPageScaffold(
            child: ListView(
              children: [
                NotificationRelayPanel(
                  state: NotificationRelayState.fromBridge(snapshot()),
                  requestAccess: () async => true,
                  setPolicy: (_, {packageName}) async => 'STORED',
                  operationStream: ops.stream,
                  sendCustomTest: ({title, message}) async {
                    capturedTitle = title;
                    capturedMessage = message;
                    // Emit APP_ACK_RECEIVED immediately BEFORE returning receipt (Bug #23 race!).
                    ops.add({
                      'requestId': reqId,
                      'status': 'APP_ACK_RECEIVED',
                    });
                    // Trailing QUEUED must NOT overwrite terminal APP_ACK_RECEIVED.
                    ops.add({'requestId': reqId, 'status': 'QUEUED'});
                    return (status: 'QUEUED', requestId: reqId);
                  },
                ),
              ],
            ),
          ),
        ),
      );

      // Expand custom test message inputs and enter custom text.
      await tester.ensureVisible(find.text('Customize Test Message'));
      await tester.tap(find.text('Customize Test Message'));
      await tester.pumpAndSettle();
      await tester.enterText(
        find.byKey(const ValueKey('test_notification_title_field')),
        'Custom Alert',
      );
      await tester.enterText(
        find.byKey(const ValueKey('test_notification_message_field')),
        'Hello Ultra',
      );

      await tester.ensureVisible(find.text('Send Test Notification'));
      await tester.tap(find.text('Send Test Notification'));
      await tester.pumpAndSettle();

      expect(capturedTitle, 'Custom Alert');
      expect(capturedMessage, 'Hello Ultra');
      // Immediately delivered (NOT stuck on "Notification Queued" and NO spinner).
      expect(find.text('Delivered to Apple Watch'), findsOneWidget);
      expect(
        find.text(
          'The Apple Watch acknowledged receipt over IDS. Check the watch screen to confirm it appeared.',
        ),
        findsOneWidget,
      );
      expect(find.byType(CupertinoActivityIndicator), findsNothing);
      await ops.close();
    },
  );

  testWidgets(
    'LiveTestStatusDialog shows spinner while waiting and transitions cleanly on timeout and delayed ACK',
    (tester) async {
      final ops = StreamController<Map<String, dynamic>>.broadcast();
      const req1 = '10000000-0000-0000-0000-000000000091';
      const req2 = '10000000-0000-0000-0000-000000000092';
      var nextReq = req1;

      await tester.pumpWidget(
        CupertinoApp(
          home: CupertinoPageScaffold(
            child: ListView(
              children: [
                NotificationRelayPanel(
                  state: NotificationRelayState.fromBridge(
                    snapshot(access: false, connected: true),
                  ),
                  requestAccess: () async => true,
                  setPolicy: (_, {packageName}) async => 'STORED',
                  operationStream: ops.stream,
                  testAckTimeout: const Duration(seconds: 15),
                  sendTest: () async => (status: 'QUEUED', requestId: nextReq),
                ),
              ],
            ),
          ),
        ),
      );

      // 1) Delayed ACK path: starts in Queued with spinner -> updates to Delivered.
      await tester.ensureVisible(find.text('Send Test Notification'));
      await tester.tap(find.text('Send Test Notification'));
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 250));
      expect(find.text('Notification Queued'), findsOneWidget);
      expect(find.byType(CupertinoActivityIndicator), findsOneWidget);

      ops.add({'requestId': req1, 'status': 'APP_ACK_RECEIVED'});
      await tester.pumpAndSettle();
      expect(find.text('Delivered to Apple Watch'), findsOneWidget);
      expect(find.byType(CupertinoActivityIndicator), findsNothing);
      await tester.tap(find.text('OK'));
      await tester.pumpAndSettle();

      // 2) Timeout path: no ACK arrives within 15s -> transitions to timeout state.
      nextReq = req2;
      await tester.tap(find.text('Send Test Notification'));
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 250));
      expect(find.text('Notification Queued'), findsOneWidget);
      expect(find.byType(CupertinoActivityIndicator), findsOneWidget);

      await tester.pump(const Duration(seconds: 16));
      await tester.pumpAndSettle();
      expect(find.text('No Confirmation Received'), findsOneWidget);
      expect(find.byType(CupertinoActivityIndicator), findsNothing);
      await ops.close();
    },
  );

  testWidgets(
    'Watch Settings, 3-way ScreenOnMode, Mirror DND, real app icons, per-app sheet, filter, bulk actions & diagnostics work end-to-end',
    (tester) async {
      final watchSettingCalls = <(String, bool)>[];
      NotificationScreenOnMode? savedScreenOnMode;
      bool? savedMirrorDnd;
      final appConfigCalls =
          <({String pkg, int? alertLevel, int? grouping, bool? sound})>[];
      final bulkCalls = <({bool enabled, List<String>? packages})>[];
      final requestedIconBatches = <List<String>>[];

      final state = NotificationRelayState.fromBridge({
        ...snapshot(includeLegacyApps: false),
        'notificationScreenOnMode': 0,
        'notificationMirrorDnd': false,
        'notificationImages': true,
        'nowPlayingEnabled': true,
        'weatherMapsCompass': true,
        'watchNotificationIndicator': true,
        'watchShowSummaryWhenLocked': true,
        'watchTapToShowFullNotification': false,
        'watchCoverToMute': true,
        'notificationCatalogRevision': 4,
        'notificationBlockedCount': 1,
        'notificationQuietCount': 1,
        'lastLightsObservedMs': 1791253000000,
        'lastLightsPlayed': true,
      }).copyWithApps(const [
        NotificationAppPolicy(
          'org.telegram.messenger',
          'Telegram',
          true,
          observed: true,
          alertLevel: NotificationAlertLevel.all,
          grouping: NotificationGrouping.auto,
          soundEnabled: true,
        ),
        NotificationAppPolicy(
          'com.whatsapp',
          'WhatsApp',
          true,
          observed: false,
          alertLevel: NotificationAlertLevel.notificationCenter,
          grouping: NotificationGrouping.byApp,
          soundEnabled: false,
        ),
        NotificationAppPolicy(
          'com.spam.app',
          'Spam App',
          false,
          observed: false,
          alertLevel: NotificationAlertLevel.off,
        ),
      ]);

      await tester.pumpWidget(
        CupertinoApp(
          home: CupertinoPageScaffold(
            child: ListView(
              children: [
                NotificationRelayPanel(
                  state: state,
                  requestAccess: () async => true,
                  setPolicy: (_, {packageName}) async => 'STORED',
                  setScreenOnMode: (mode) async {
                    savedScreenOnMode = mode;
                    return 'STORED';
                  },
                  setMirrorDnd: (enabled) async {
                    savedMirrorDnd = enabled;
                    return 'STORED';
                  },
                  setWatchNotificationSetting: (setting, enabled) async {
                    watchSettingCalls.add((setting, enabled));
                    return 'QUEUED';
                  },
                  setAppConfig: ({
                    required packageName,
                    alertLevel,
                    grouping,
                    soundEnabled,
                  }) async {
                    appConfigCalls.add((
                      pkg: packageName,
                      alertLevel: alertLevel,
                      grouping: grouping,
                      sound: soundEnabled,
                    ));
                    return 'STORED';
                  },
                  setBulkApps: ({required enabled, packages}) async {
                    bulkCalls.add((enabled: enabled, packages: packages));
                    return 'STORED';
                  },
                  setFeature: (_, _) async => 'STORED',
                  appIcons: {'org.telegram.messenger': _valid1x1Png},
                  loadAppIcons: (packages) async {
                    requestedIconBatches.add(packages);
                    return const {};
                  },
                  loadDiagnostics: () async => NotificationDiagnosticsSnapshot(
                    lastLightsObservedMs: 1791253000000,
                    lastLightsPlayed: true,
                    entries: const [
                      NotificationDiagnosticEntry(
                        timestampMs: 1791252995000,
                        sectionId: 'org.telegram.messenger',
                        kind: 'APP_ACK',
                        detailCode: 'ok',
                      ),
                      NotificationDiagnosticEntry(
                        timestampMs: 1791253000000,
                        sectionId: 'org.telegram.messenger',
                        kind: 'LIGHTS_PLAYED',
                        detailCode: 'none',
                      ),
                      NotificationDiagnosticEntry(
                        timestampMs: 1791253005000,
                        sectionId: 'com.whatsapp',
                        kind: 'DISMISSED_FROM_WATCH',
                        detailCode: 'user',
                      ),
                    ],
                  ),
                  sendTest: () async => (status: 'UNAVAILABLE', requestId: null),
                ),
              ],
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();

      // Relocated media/counterpart toggles must NOT appear inside NotificationRelayPanel.
      expect(find.text('Now Playing controls'), findsNothing);
      expect(find.text('Weather, Maps and Compass'), findsNothing);

      // Watch Settings section toggles fire exact IPC keys (accepting QUEUED without error).
      expect(find.text('Watch Settings'), findsOneWidget);
      final indicatorRow = find.ancestor(
        of: find.text('Notification Indicator'),
        matching: find.byType(Row),
      );
      await tester.tap(
        find.descendant(
          of: indicatorRow.first,
          matching: find.byType(CupertinoSwitch),
        ),
      );
      await tester.pumpAndSettle();
      expect(watchSettingCalls.last, ('notificationIndicator', false));

      final tapFullRow = find.ancestor(
        of: find.text('Tap to Show Full Notification'),
        matching: find.byType(Row),
      );
      await tester.tap(
        find.descendant(
          of: tapFullRow.first,
          matching: find.byType(CupertinoSwitch),
        ),
      );
      await tester.pumpAndSettle();
      expect(watchSettingCalls.last, ('tapToShowFullNotification', true));
      expect(
        find.text('Could not save notification settings. Try again.'),
        findsNothing,
      );

      // 3-way ScreenOnMode selector.
      await tester.ensureVisible(find.text('Quietly'));
      await tester.tap(find.text('Quietly'));
      await tester.pumpAndSettle();
      expect(savedScreenOnMode, NotificationScreenOnMode.deliverQuietly);

      // Mirror Android Do Not Disturb toggle.
      await tester.ensureVisible(find.text('Mirror Android Do Not Disturb'));
      final dndRow = find.ancestor(
        of: find.text('Mirror Android Do Not Disturb'),
        matching: find.byType(Row),
      );
      await tester.tap(
        find.descendant(
          of: dndRow.first,
          matching: find.byType(CupertinoSwitch),
        ),
      );
      await tester.pumpAndSettle();
      expect(savedMirrorDnd, isTrue);

      // Real PNG icon rendered via Image.memory for cached app, and uncached apps requested lazily.
      await tester.ensureVisible(find.text('Telegram'));
      expect(find.byType(Image), findsOneWidget);
      expect(
        requestedIconBatches.expand((b) => b).toSet(),
        containsAll(['com.whatsapp', 'com.spam.app']),
      );
      expect(
        requestedIconBatches.expand((b) => b),
        isNot(contains('org.telegram.messenger')),
      );

      // 3-way filter: Quiet & Off hides Telegram and keeps WhatsApp & Spam App.
      await tester.ensureVisible(find.text('Quiet & Off'));
      await tester.tap(find.text('Quiet & Off'));
      await tester.pumpAndSettle();
      expect(find.text('Telegram'), findsNothing);
      expect(find.text('WhatsApp'), findsOneWidget);
      expect(find.text('Spam App'), findsOneWidget);

      // Bulk Enable All while filtered sends exact visible package subset.
      await tester.ensureVisible(find.text('Enable All'));
      await tester.tap(find.text('Enable All'));
      await tester.pumpAndSettle();
      expect(bulkCalls.last.enabled, isTrue);
      expect(bulkCalls.last.packages, ['com.whatsapp', 'com.spam.app']);

      // Back to All -> Disable All sends packages: null for full atomic disable.
      await tester.ensureVisible(find.text('All'));
      await tester.tap(find.text('All'));
      await tester.pumpAndSettle();
      await tester.ensureVisible(find.text('Disable All'));
      await tester.tap(find.text('Disable All'));
      await tester.pumpAndSettle();
      expect(bulkCalls.last.enabled, isFalse);
      expect(bulkCalls.last.packages, isNull);

      // Tapping an app opens per-app customization bottom sheet (Alert Level, Grouping, Sound).
      await tester.ensureVisible(find.text('Telegram'));
      await tester.tap(find.text('Telegram'));
      await tester.pumpAndSettle();
      expect(find.text('Alert Delivery'), findsOneWidget);
      expect(find.text('Notification Grouping'), findsOneWidget);
      await tester.tap(find.text('Deliver Quietly').last);
      await tester.pumpAndSettle();
      expect(appConfigCalls.last.pkg, 'org.telegram.messenger');
      expect(appConfigCalls.last.alertLevel, 1);

      await tester.tap(find.text('By App').last);
      await tester.pumpAndSettle();
      expect(appConfigCalls.last.grouping, 1);

      final soundRow = find.ancestor(
        of: find.text('Sound'),
        matching: find.byType(Row),
      );
      await tester.tap(
        find.descendant(
          of: soundRow.first,
          matching: find.byType(CupertinoSwitch),
        ),
      );
      await tester.pumpAndSettle();
      expect(appConfigCalls.last.sound, isFalse);

      await tester.tap(find.text('Done'));
      await tester.pumpAndSettle();

      // Recent Delivery Diagnostics modal sheet renders PII-free entries.
      await tester.ensureVisible(find.text('Recent Delivery Diagnostics'));
      await tester.tap(find.text('Recent Delivery Diagnostics'));
      await tester.pumpAndSettle();
      expect(find.text('Watch Acknowledged'), findsOneWidget);
      expect(find.text('Watch Alerted'), findsOneWidget);
      expect(find.text('Dismissed on Watch'), findsOneWidget);
      expect(
        find.text(
          'Only package IDs, timestamps, and status codes are recorded — never notification text.',
        ),
        findsOneWidget,
      );
    },
  );

  testWidgets(
    'Relocated nowPlayingEnabled and weatherMapsCompass live in GeneralSettingsScreen and send exact Bridge IPC',
    (tester) async {
      SharedPreferences.setMockInitialValues({});
      final prefs = await SharedPreferences.getInstance();
      final storage = SettingsStorage(prefs);
      final transport = _FakeTransport();
      final bridge = WatchBridgeService(transport: transport);
      final provider = WatchProvider(storage: storage, bridge: bridge);
      final connection = WatchConnectionProvider(bridge: bridge);

      await tester.pumpWidget(
        MultiProvider(
          providers: [
            ChangeNotifierProvider<WatchProvider>.value(value: provider),
            ChangeNotifierProvider<WatchConnectionProvider>.value(
              value: connection,
            ),
          ],
          child: const CupertinoApp(home: GeneralSettingsScreen()),
        ),
      );
      transport.controller.add({
        'type': 'connection',
        'data': {
          ...snapshot(includeLegacyApps: false),
          'features': {
            'watchSettings': true,
            'telemetry': true,
            'notificationRelay': true,
          },
          'nowPlayingEnabled': true,
          'weatherMapsCompass': false,
        },
      });
      await tester.pumpAndSettle();

      expect(find.text('Media & Services'), findsOneWidget);
      expect(find.text('Now Playing controls'), findsOneWidget);
      expect(find.text('Weather, Maps and Compass'), findsOneWidget);

      final nowPlayingRow = find.ancestor(
        of: find.text('Now Playing controls'),
        matching: find.byType(Row),
      );
      await tester.tap(
        find.descendant(
          of: nowPlayingRow.first,
          matching: find.byType(CupertinoSwitch),
        ),
      );
      await tester.pumpAndSettle();
      expect(transport.calls.last.method, 'setNotificationRelay');
      expect(transport.calls.last.args, {
        'value': false,
        'mode': 'nowPlayingEnabled',
      });

      final weatherRow = find.ancestor(
        of: find.text('Weather, Maps and Compass'),
        matching: find.byType(Row),
      );
      await tester.tap(
        find.descendant(
          of: weatherRow.first,
          matching: find.byType(CupertinoSwitch),
        ),
      );
      await tester.pumpAndSettle();
      expect(transport.calls.last.method, 'setNotificationRelay');
      expect(transport.calls.last.args, {
        'value': true,
        'mode': 'weatherMapsCompass',
      });

      await tester.pumpWidget(const SizedBox());
      connection.dispose();
      provider.dispose();
      bridge.dispose();
      await transport.controller.close();
    },
  );

  testWidgets(
    'NotificationsScreen lazily triggers listNotificationApps on mount',
    (tester) async {
      SharedPreferences.setMockInitialValues({});
      final prefs = await SharedPreferences.getInstance();
      final storage = SettingsStorage(prefs);
      final transport = _FakeTransport();
      transport.handler = (method, args) async {
        if (method == 'listNotificationApps') {
          return {
            'status': 'OK',
            'catalogRevision': 3,
            'blockedCount': 0,
            'quietCount': 0,
            'apps': [
              {
                'packageName': 'com.signal.chat',
                'name': 'Signal',
                'enabled': true,
                'observed': true,
                'alertLevel': 2,
                'grouping': 0,
                'soundEnabled': true,
              },
            ],
          };
        }
        if (method == 'getNotificationAppIcons') {
          return {
            'status': 'OK',
            'capped': false,
            'icons': {'com.signal.chat': _valid1x1Png},
          };
        }
        return {'status': 'STORED'};
      };
      final bridge = WatchBridgeService(transport: transport);
      final provider = WatchProvider(storage: storage, bridge: bridge);

      await tester.pumpWidget(
        ChangeNotifierProvider<WatchProvider>.value(
          value: provider,
          child: const CupertinoApp(home: NotificationsScreen()),
        ),
      );
      transport.controller.add({
        'type': 'connection',
        'data': {
          ...snapshot(includeLegacyApps: false),
          'notificationCatalogRevision': 3,
        },
      });
      await tester.pumpAndSettle();

      expect(
        transport.calls.any((c) => c.method == 'listNotificationApps'),
        isTrue,
      );
      await tester.scrollUntilVisible(
        find.text('Signal'),
        200,
        scrollable: find.byType(Scrollable).first,
      );
      expect(find.text('Signal'), findsOneWidget);

      await tester.pumpWidget(const SizedBox());
      provider.dispose();
      bridge.dispose();
      await transport.controller.close();
    },
  );

  test(
    'Failed listNotificationApps does not infinite-loop and recovers on newer catalogRevision, reconnect, or force',
    () async {
      SharedPreferences.setMockInitialValues({});
      final prefs = await SharedPreferences.getInstance();
      final storage = SettingsStorage(prefs);
      final transport = _FakeTransport();
      var catalogCalls = 0;
      var failCatalog = false;
      var serverRev = 1;

      transport.handler = (method, args) async {
        if (method == 'listNotificationApps') {
          catalogCalls++;
          if (failCatalog) return {'status': 'UNAVAILABLE'};
          return {
            'status': 'OK',
            'catalogRevision': serverRev,
            'blockedCount': 0,
            'quietCount': 0,
            'apps': [
              {
                'packageName': 'com.example.rev$serverRev',
                'name': 'App Rev $serverRev',
                'enabled': true,
                'observed': true,
                'alertLevel': 2,
                'grouping': 0,
                'soundEnabled': true,
              },
            ],
          };
        }
        return {'status': 'STORED'};
      };

      final bridge = WatchBridgeService(transport: transport);
      final provider = WatchProvider(storage: storage, bridge: bridge);

      // Initial load at rev 1 succeeds.
      transport.controller.add({
        'type': 'connection',
        'data': {
          ...snapshot(includeLegacyApps: false),
          'pairId': 'pair-loop-test',
          'notificationCatalogRevision': 1,
        },
      });
      await Future<void>.delayed(Duration.zero);
      expect(await provider.listNotificationApps(), isNotNull);
      expect(catalogCalls, 1);
      expect(provider.notifications.apps.single.packageName, 'com.example.rev1');

      // Rev 2 arrives while bridge transiently fails: must attempt ONCE and stop.
      failCatalog = true;
      serverRev = 2;
      transport.controller.add({
        'type': 'connection',
        'data': {
          ...snapshot(includeLegacyApps: false),
          'pairId': 'pair-loop-test',
          'notificationCatalogRevision': 2,
        },
      });
      await Future<void>.delayed(const Duration(milliseconds: 30));
      expect(catalogCalls, 2);
      expect(provider.notificationCatalogLoading, isFalse);

      // Unrelated observation at the same failed rev 2 must NOT re-trigger.
      transport.controller.add({
        'type': 'connection',
        'data': {
          ...snapshot(includeLegacyApps: false),
          'pairId': 'pair-loop-test',
          'batteryLevel': 84,
          'notificationCatalogRevision': 2,
        },
      });
      await Future<void>.delayed(const Duration(milliseconds: 30));
      expect(catalogCalls, 2);

      // Disconnect -> reconnect clears _failedCatalogRevision and retries once (still no loop).
      transport.controller.add({
        'type': 'connection',
        'data': {
          ...snapshot(includeLegacyApps: false, connected: false),
          'pairId': 'pair-loop-test',
          'notificationCatalogRevision': 2,
        },
      });
      await Future<void>.delayed(Duration.zero);
      transport.controller.add({
        'type': 'connection',
        'data': {
          ...snapshot(includeLegacyApps: false, connected: true),
          'pairId': 'pair-loop-test',
          'notificationCatalogRevision': 2,
        },
      });
      await Future<void>.delayed(const Duration(milliseconds: 30));
      expect(catalogCalls, 3);

      // Newer rev 3 arrives and succeeds cleanly.
      failCatalog = false;
      serverRev = 3;
      transport.controller.add({
        'type': 'connection',
        'data': {
          ...snapshot(includeLegacyApps: false),
          'pairId': 'pair-loop-test',
          'notificationCatalogRevision': 3,
        },
      });
      await Future<void>.delayed(const Duration(milliseconds: 30));
      expect(catalogCalls, 4);
      expect(provider.notifications.apps.single.packageName, 'com.example.rev3');

      // Explicit force: true resets failed state and retries same rev 4.
      failCatalog = true;
      serverRev = 4;
      transport.controller.add({
        'type': 'connection',
        'data': {
          ...snapshot(includeLegacyApps: false),
          'pairId': 'pair-loop-test',
          'notificationCatalogRevision': 4,
        },
      });
      await Future<void>.delayed(const Duration(milliseconds: 30));
      expect(catalogCalls, 5);

      failCatalog = false;
      final forced = await provider.listNotificationApps(force: true);
      expect(forced, isNotNull);
      expect(catalogCalls, 6);
      expect(provider.notifications.apps.single.packageName, 'com.example.rev4');

      provider.dispose();
      bridge.dispose();
      await transport.controller.close();
    },
  );

  test(
    'clearLocalPairing, unpairWatch, and Watch pair switch clear caches and fence stale in-flight completions',
    () async {
      SharedPreferences.setMockInitialValues({});
      final prefs = await SharedPreferences.getInstance();
      final storage = SettingsStorage(prefs);
      final transport = _FakeTransport();

      Completer<Map<String, dynamic>>? pendingCatalog;
      Completer<Map<String, dynamic>>? pendingIcons;
      var iconFetchCount = 0;

      transport.handler = (method, args) async {
        if (method == 'listNotificationApps') {
          if (pendingCatalog != null) {
            final c = pendingCatalog!;
            pendingCatalog = null;
            return c.future;
          }
          return {
            'status': 'OK',
            'catalogRevision': 1,
            'blockedCount': 0,
            'quietCount': 0,
            'apps': [
              {
                'packageName': 'com.alpha.chat',
                'name': 'Alpha',
                'enabled': true,
                'observed': true,
                'alertLevel': 2,
                'grouping': 0,
                'soundEnabled': true,
              },
            ],
          };
        }
        if (method == 'getNotificationAppIcons') {
          iconFetchCount++;
          if (pendingIcons != null) {
            final c = pendingIcons!;
            pendingIcons = null;
            return c.future;
          }
          final pkgs = (args?['packages'] as List).cast<String>();
          return {
            'status': 'OK',
            'capped': false,
            'icons': {for (final p in pkgs) p: _valid1x1Png},
          };
        }
        if (method == 'unpairWatch') {
          return {'status': 'APPLIED'};
        }
        return {'status': 'STORED'};
      };

      final bridge = WatchBridgeService(transport: transport);
      final provider = WatchProvider(storage: storage, bridge: bridge);

      // 1) clearLocalPairing() clears caches and fences stale in-flight catalog + icon requests.
      transport.controller.add({
        'type': 'connection',
        'data': {
          ...snapshot(includeLegacyApps: false),
          'pairId': 'pair-A',
          'notificationCatalogRevision': 1,
        },
      });
      await Future<void>.delayed(Duration.zero);
      await provider.listNotificationApps();
      await provider.loadNotificationAppIcons(const ['com.alpha.chat']);
      expect(provider.notifications.apps, hasLength(1));
      expect(provider.notificationAppIcons.containsKey('com.alpha.chat'), isTrue);

      final staleCatalog1 = Completer<Map<String, dynamic>>();
      final staleIcons1 = Completer<Map<String, dynamic>>();
      pendingCatalog = staleCatalog1;
      pendingIcons = staleIcons1;
      final staleCatalogFuture1 = provider.listNotificationApps(force: true);
      final staleIconFuture1 = provider.loadNotificationAppIcons(const [
        'com.stale.afterclear',
      ]);
      await Future<void>.delayed(Duration.zero);

      await provider.clearLocalPairing();
      expect(provider.notifications.apps, isEmpty);
      expect(provider.notificationAppIcons, isEmpty);
      expect(provider.notificationCatalogLoading, isFalse);

      staleCatalog1.complete({
        'status': 'OK',
        'catalogRevision': 1,
        'apps': [
          {
            'packageName': 'com.stale.app',
            'name': 'Stale',
            'enabled': true,
          },
        ],
      });
      staleIcons1.complete({
        'status': 'OK',
        'capped': false,
        'icons': {'com.stale.afterclear': _valid1x1Png},
      });
      expect(await staleCatalogFuture1, isNull);
      expect(await staleIconFuture1, isEmpty);
      expect(provider.notifications.apps, isEmpty);
      expect(provider.notificationAppIcons, isEmpty);

      // 2) unpairWatch() (when APPLIED) clears caches and fences stale in-flight icons.
      transport.controller.add({
        'type': 'connection',
        'data': {
          ...snapshot(includeLegacyApps: false),
          'pairId': 'pair-A',
          'notificationCatalogRevision': 2,
        },
      });
      await Future<void>.delayed(Duration.zero);
      await provider.listNotificationApps();
      await provider.loadNotificationAppIcons(const ['com.alpha.chat']);
      expect(provider.notifications.apps, hasLength(1));
      expect(provider.notificationAppIcons.containsKey('com.alpha.chat'), isTrue);

      final staleIcons2 = Completer<Map<String, dynamic>>();
      pendingIcons = staleIcons2;
      final staleIconFuture2 = provider.loadNotificationAppIcons(const [
        'com.stale.afterunpair',
      ]);
      await Future<void>.delayed(Duration.zero);

      await provider.unpairWatch();
      expect(provider.notifications.apps, isEmpty);
      expect(provider.notificationAppIcons, isEmpty);

      staleIcons2.complete({
        'status': 'OK',
        'capped': false,
        'icons': {'com.stale.afterunpair': _valid1x1Png},
      });
      expect(await staleIconFuture2, isEmpty);
      expect(provider.notificationAppIcons, isEmpty);

      // 3) Pair ID switch ('pair-A' -> 'pair-B') clears caches, fences stale fetches,
      //    and does NOT disturb Watch B's new in-flight icon reservation.
      transport.controller.add({
        'type': 'connection',
        'data': {
          ...snapshot(includeLegacyApps: false),
          'pairId': 'pair-A',
          'notificationCatalogRevision': 3,
        },
      });
      await Future<void>.delayed(Duration.zero);
      await provider.listNotificationApps();
      await provider.loadNotificationAppIcons(const ['com.alpha.chat']);
      expect(provider.notifications.apps, hasLength(1));
      expect(provider.notificationAppIcons.containsKey('com.alpha.chat'), isTrue);

      final staleWatchACatalog = Completer<Map<String, dynamic>>();
      final staleWatchAIcons = Completer<Map<String, dynamic>>();
      pendingCatalog = staleWatchACatalog;
      pendingIcons = staleWatchAIcons;
      final staleWatchACatalogFuture = provider.listNotificationApps(
        force: true,
      );
      final staleWatchAIconsFuture = provider.loadNotificationAppIcons(const [
        'com.shared.pkg',
      ]);
      await Future<void>.delayed(Duration.zero);

      // Switch to pair-B.
      transport.controller.add({
        'type': 'connection',
        'data': {
          ...snapshot(includeLegacyApps: false),
          'pairId': 'pair-B',
          'notificationCatalogRevision': 1,
        },
      });
      await Future<void>.delayed(Duration.zero);
      expect(provider.notifications.apps, isEmpty);
      expect(provider.notificationAppIcons, isEmpty);

      // Start Watch B fetch for 'com.shared.pkg'.
      final watchBIcons = Completer<Map<String, dynamic>>();
      pendingIcons = watchBIcons;
      final fetchesBeforeWatchB = iconFetchCount;
      final watchBFuture = provider.loadNotificationAppIcons(const [
        'com.shared.pkg',
      ]);
      await Future<void>.delayed(Duration.zero);
      expect(iconFetchCount, fetchesBeforeWatchB + 1);

      // Complete stale Watch A futures: must be discarded and must NOT clear Watch B's in-flight lock.
      staleWatchACatalog.complete({
        'status': 'OK',
        'catalogRevision': 3,
        'apps': [
          {
            'packageName': 'com.watcha.only',
            'name': 'Watch A Only',
            'enabled': true,
          },
        ],
      });
      staleWatchAIcons.complete({
        'status': 'OK',
        'capped': false,
        'icons': {'com.shared.pkg': _valid1x1Png},
      });
      expect(await staleWatchACatalogFuture, isNull);
      expect(await staleWatchAIconsFuture, isEmpty);
      expect(provider.notifications.apps, isEmpty);
      expect(provider.notificationAppIcons, isEmpty);

      // Concurrent Watch B request for 'com.shared.pkg' is still deduplicated (in-flight lock intact).
      await provider.loadNotificationAppIcons(const ['com.shared.pkg']);
      expect(iconFetchCount, fetchesBeforeWatchB + 1);

      watchBIcons.complete({
        'status': 'OK',
        'capped': false,
        'icons': {'com.shared.pkg': _valid1x1Png},
      });
      final loadedForB = await watchBFuture;
      expect(loadedForB.containsKey('com.shared.pkg'), isTrue);
      expect(provider.notificationAppIcons.containsKey('com.shared.pkg'), isTrue);

      provider.dispose();
      bridge.dispose();
      await transport.controller.close();
    },
  );

  test(
    'Concurrent multi-chunk (>32) loadNotificationAppIcons deduplicates beyond index 31 and releases unattempted packages on error',
    () async {
      SharedPreferences.setMockInitialValues({});
      final prefs = await SharedPreferences.getInstance();
      final storage = SettingsStorage(prefs);
      final transport = _FakeTransport();

      final requestedChunks = <List<String>>[];
      final firstChunkGate = Completer<void>();
      var throwOnNextChunk = false;

      transport.handler = (method, args) async {
        if (method == 'getNotificationAppIcons') {
          final pkgs = (args?['packages'] as List).cast<String>();
          requestedChunks.add(List<String>.of(pkgs));
          if (throwOnNextChunk) {
            throwOnNextChunk = false;
            throw StateError('transient chunk failure');
          }
          if (requestedChunks.length == 1) {
            await firstChunkGate.future;
          }
          return {
            'status': 'OK',
            'capped': false,
            'icons': {for (final pkg in pkgs) pkg: _valid1x1Png},
          };
        }
        return {'status': 'STORED'};
      };

      final bridge = WatchBridgeService(transport: transport);
      final provider = WatchProvider(storage: storage, bridge: bridge);

      final all50 = [for (var i = 0; i < 50; i++) 'com.scroll.app$i'];
      final firstCall = provider.loadNotificationAppIcons(all50);
      await Future<void>.delayed(Duration.zero);
      expect(requestedChunks, hasLength(1));
      expect(requestedChunks.single, hasLength(32));

      // Overlapping call during chunk 0 covers both indices 20..31 AND unstarted chunk 1 (32..49).
      final overlappingCall = provider.loadNotificationAppIcons(
        all50.sublist(20),
      );
      await Future<void>.delayed(Duration.zero);

      firstChunkGate.complete();
      final result1 = await firstCall;
      await overlappingCall;

      expect(requestedChunks.map((c) => c.length).toList(), [32, 18]);
      final allRequested = requestedChunks.expand((c) => c).toList();
      expect(allRequested.length, 50);
      expect(allRequested.toSet().length, 50);
      expect(result1.length, 50);

      // Early error on chunk 0 of a 40-package call must release chunk 1 packages (32..39).
      requestedChunks.clear();
      throwOnNextChunk = true;
      final err40 = [for (var i = 0; i < 40; i++) 'com.err.app$i'];
      await expectLater(
        provider.loadNotificationAppIcons(err40),
        throwsA(isA<StateError>()),
      );
      expect(requestedChunks, hasLength(1));

      // Unattempted package from chunk 1 (index 35) must NOT remain stuck in _inFlightIconPackages.
      final recovered = await provider.loadNotificationAppIcons(const [
        'com.err.app35',
      ]);
      expect(recovered.containsKey('com.err.app35'), isTrue);
      expect(requestedChunks, hasLength(2));
      expect(requestedChunks.last, ['com.err.app35']);

      provider.dispose();
      bridge.dispose();
      await transport.controller.close();
    },
  );

  test(
    'WatchProvider.notificationAppIcons preserves identical map reference across unrelated notifyListeners ticks',
    () async {
      SharedPreferences.setMockInitialValues({});
      final prefs = await SharedPreferences.getInstance();
      final storage = SettingsStorage(prefs);
      final transport = _FakeTransport();
      transport.handler = (method, args) async {
        if (method == 'getNotificationAppIcons') {
          final pkgs = (args?['packages'] as List).cast<String>();
          return {
            'status': 'OK',
            'capped': false,
            'icons': {for (final pkg in pkgs) pkg: _valid1x1Png},
          };
        }
        return {'status': 'STORED'};
      };

      final bridge = WatchBridgeService(transport: transport);
      final provider = WatchProvider(storage: storage, bridge: bridge);

      transport.controller.add({
        'type': 'connection',
        'data': {
          ...snapshot(includeLegacyApps: false),
          'pairId': 'pair-hr-test',
          'notificationCatalogRevision': 1,
        },
      });
      await Future<void>.delayed(Duration.zero);

      await provider.loadNotificationAppIcons(const ['com.whatsapp']);
      final initialRef = provider.notificationAppIcons;
      expect(identical(initialRef, provider.notificationAppIcons), isTrue);

      var notifications = 0;
      provider.addListener(() => notifications++);

      // Simulate unrelated 1 Hz live heart rate / battery ticks.
      for (final bpm in [72, 74, 76]) {
        transport.controller.add({
          'type': 'connection',
          'data': {
            ...snapshot(includeLegacyApps: false),
            'pairId': 'pair-hr-test',
            'notificationCatalogRevision': 1,
            'batteryLevel': 80 + bpm - 72,
            'liveHeartRateActive': true,
            'liveHeartRateBpm': bpm,
          },
        });
        await Future<void>.delayed(Duration.zero);
        expect(identical(initialRef, provider.notificationAppIcons), isTrue);
      }
      expect(notifications, greaterThanOrEqualTo(3));

      // Mutating icon cache produces a fresh reference.
      await provider.loadNotificationAppIcons(const ['com.signal.chat']);
      final updatedRef = provider.notificationAppIcons;
      expect(identical(initialRef, updatedRef), isFalse);
      expect(updatedRef.keys, containsAll(['com.whatsapp', 'com.signal.chat']));

      provider.dispose();
      bridge.dispose();
      await transport.controller.close();
    },
  );

  testWidgets(
    'NotificationsScreen recovers after transient initial listNotificationApps failure when catalogRevision advances',
    (tester) async {
      SharedPreferences.setMockInitialValues({});
      final prefs = await SharedPreferences.getInstance();
      final storage = SettingsStorage(prefs);
      final transport = _FakeTransport();
      var catalogCalls = 0;

      transport.handler = (method, args) async {
        if (method == 'listNotificationApps') {
          catalogCalls++;
          if (catalogCalls == 1) {
            return {'status': 'UNAVAILABLE'};
          }
          return {
            'status': 'OK',
            'catalogRevision': 4,
            'blockedCount': 0,
            'quietCount': 0,
            'apps': [
              {
                'packageName': 'com.signal.chat',
                'name': 'Signal',
                'enabled': true,
                'observed': true,
                'alertLevel': 2,
                'grouping': 0,
                'soundEnabled': true,
              },
            ],
          };
        }
        if (method == 'getNotificationAppIcons') {
          return {
            'status': 'OK',
            'capped': false,
            'icons': {'com.signal.chat': _valid1x1Png},
          };
        }
        return {'status': 'STORED'};
      };

      final bridge = WatchBridgeService(transport: transport);
      final provider = WatchProvider(storage: storage, bridge: bridge);

      await tester.pumpWidget(
        ChangeNotifierProvider<WatchProvider>.value(
          value: provider,
          child: const CupertinoApp(home: NotificationsScreen()),
        ),
      );

      // Initial revision 3 arrives, but initial fetch transiently returns null.
      transport.controller.add({
        'type': 'connection',
        'data': {
          ...snapshot(includeLegacyApps: false),
          'pairId': 'pair-screen-recovery',
          'notificationCatalogRevision': 3,
        },
      });
      await tester.pumpAndSettle();
      expect(catalogCalls, 1);
      expect(find.text('Signal'), findsNothing);

      // Unrelated update at same rev 3 must not loop or re-fetch.
      transport.controller.add({
        'type': 'connection',
        'data': {
          ...snapshot(includeLegacyApps: false),
          'pairId': 'pair-screen-recovery',
          'batteryLevel': 91,
          'notificationCatalogRevision': 3,
        },
      });
      await tester.pumpAndSettle();
      expect(catalogCalls, 1);

      // Later catalogRevision advances to 4 -> NotificationsScreen cleanly retries and renders Signal.
      transport.controller.add({
        'type': 'connection',
        'data': {
          ...snapshot(includeLegacyApps: false),
          'pairId': 'pair-screen-recovery',
          'notificationCatalogRevision': 4,
        },
      });
      await tester.pumpAndSettle();
      expect(catalogCalls, 2);

      await tester.scrollUntilVisible(
        find.text('Signal'),
        200,
        scrollable: find.byType(Scrollable).first,
      );
      expect(find.text('Signal'), findsOneWidget);

      await tester.pumpWidget(const SizedBox());
      provider.dispose();
      bridge.dispose();
      await transport.controller.close();
    },
  );
}
