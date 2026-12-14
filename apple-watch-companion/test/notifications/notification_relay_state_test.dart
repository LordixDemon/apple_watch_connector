@Tags(['unit'])
library;

import 'dart:async';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/controllers/watch_observation_controller.dart';
import 'package:apple_watch_companion/models/notification_relay_state.dart';
import 'package:apple_watch_companion/models/watch_features.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import '../support/channel_mocks.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_watch_face_api.dart';

final Uint8List _valid1x1Png = Uint8List.fromList(const [
  0x89,
  0x50,
  0x4E,
  0x47,
  0x0D,
  0x0A,
  0x1A,
  0x0A,
  0x00,
  0x00,
  0x00,
  0x0D,
  0x49,
  0x48,
  0x44,
  0x52,
  0x00,
  0x00,
  0x00,
  0x01,
  0x00,
  0x00,
  0x00,
  0x01,
  0x08,
  0x06,
  0x00,
  0x00,
  0x00,
  0x1F,
  0x15,
  0xC4,
  0x89,
  0x00,
  0x00,
  0x00,
  0x0A,
  0x49,
  0x44,
  0x41,
  0x54,
  0x78,
  0x9C,
  0x63,
  0x00,
  0x01,
  0x00,
  0x00,
  0x05,
  0x00,
  0x01,
  0x0D,
  0x0A,
  0x2D,
  0xB4,
  0x00,
  0x00,
  0x00,
  0x00,
  0x49,
  0x45,
  0x4E,
  0x44,
  0xAE,
  0x42,
  0x60,
  0x82,
]);

Map<String, dynamic> _snapshot({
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

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('NotificationRelayState parsing and WatchFeatures mapping', () {
    test(
      'NotificationRelayState parses all summary fields and preserves offline policy',
      () {
        final legacy = NotificationRelayState.fromBridge(_snapshot());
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
          ..._snapshot(),
          'notificationOnlyWhenScreenOff': true,
        });
        expect(legacyScreenOff.screenOnMode, NotificationScreenOnMode.skip);
        expect(legacyScreenOff.onlyWhenScreenOff, isTrue);

        final rich = NotificationRelayState.fromBridge({
          ..._snapshot(includeLegacyApps: false),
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
          NotificationRelayState.fromBridge(_snapshot(access: false)).ready,
          isFalse,
        );
        expect(
          NotificationRelayState.fromBridge(_snapshot(connected: false)).ready,
          isFalse,
        );
        expect(NotificationRelayState.fromBridge(_snapshot()).ready, isTrue);
        final state = NotificationRelayState.fromBridge({
          ..._snapshot(),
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
      'WatchFeatures maps notification IPC commands to notificationRelay',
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
  });

  group('Notification relay bridge commands, catalog, and icon batching', () {
    test(
      'Opening settings is not a permission grant and policy/extended commands send exact IPC payloads',
      () async {
        final calls = <MethodCall>[];
        mockBridgeChannel((call) async {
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
        final transport = FakeBridgeTransport(
          defaultResponse: const {'status': 'STORED'},
        );
        var currentRev = 1;
        var catalogCalls = 0;
        final iconBatchSizes = <int>[];

        transport.onInvoke = (method, args) async {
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
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

        // Publish lightweight state with NO inline notificationApps.
        transport.publishConnection({
          ..._snapshot(includeLegacyApps: false),
          'notificationCatalogRevision': 1,
          'notificationBlockedCount': 0,
          'notificationQuietCount': 0,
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
        transport.publishConnection({
          ..._snapshot(includeLegacyApps: false),
          'notificationCatalogRevision': 2,
          'notificationBlockedCount': 1,
          'notificationQuietCount': 0,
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
        await transport.close();
      },
    );

    test(
      'Only correlated queue receipt accepts test; ACK is not display confirmation',
      () async {
        var receipt = <String, dynamic>{'status': 'QUEUED'};
        mockBridgeChannel((_) async => receipt);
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

        events.add({'type': 'connection', 'data': _snapshot()});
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

    test(
      'Failed listNotificationApps does not infinite-loop and recovers on newer catalogRevision, reconnect, or force',
      () async {
        SharedPreferences.setMockInitialValues({});
        final prefs = await SharedPreferences.getInstance();
        final storage = SettingsStorage(prefs);
        final transport = FakeBridgeTransport(
          defaultResponse: const {'status': 'STORED'},
        );
        var catalogCalls = 0;
        var failCatalog = false;
        var serverRev = 1;

        transport.onInvoke = (method, args) async {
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
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

        // Initial load at rev 1 succeeds.
        transport.publishConnection({
          ..._snapshot(includeLegacyApps: false),
          'pairId': 'pair-loop-test',
          'notificationCatalogRevision': 1,
        });
        await Future<void>.delayed(Duration.zero);
        expect(await provider.listNotificationApps(), isNotNull);
        expect(catalogCalls, 1);
        expect(
          provider.notifications.apps.single.packageName,
          'com.example.rev1',
        );

        // Rev 2 arrives while bridge transiently fails: must attempt ONCE and stop.
        failCatalog = true;
        serverRev = 2;
        transport.publishConnection({
          ..._snapshot(includeLegacyApps: false),
          'pairId': 'pair-loop-test',
          'notificationCatalogRevision': 2,
        });
        await Future<void>.delayed(const Duration(milliseconds: 30));
        expect(catalogCalls, 2);
        expect(provider.notificationCatalogLoading, isFalse);

        // Unrelated observation at the same failed rev 2 must NOT re-trigger.
        transport.publishConnection({
          ..._snapshot(includeLegacyApps: false),
          'pairId': 'pair-loop-test',
          'batteryLevel': 84,
          'notificationCatalogRevision': 2,
        });
        await Future<void>.delayed(const Duration(milliseconds: 30));
        expect(catalogCalls, 2);

        // Disconnect -> reconnect clears _failedCatalogRevision and retries once (still no loop).
        transport.publishConnection({
          ..._snapshot(includeLegacyApps: false, connected: false),
          'pairId': 'pair-loop-test',
          'notificationCatalogRevision': 2,
        });
        await Future<void>.delayed(Duration.zero);
        transport.publishConnection({
          ..._snapshot(includeLegacyApps: false, connected: true),
          'pairId': 'pair-loop-test',
          'notificationCatalogRevision': 2,
        });
        await Future<void>.delayed(const Duration(milliseconds: 30));
        expect(catalogCalls, 3);

        // Newer rev 3 arrives and succeeds cleanly.
        failCatalog = false;
        serverRev = 3;
        transport.publishConnection({
          ..._snapshot(includeLegacyApps: false),
          'pairId': 'pair-loop-test',
          'notificationCatalogRevision': 3,
        });
        await Future<void>.delayed(const Duration(milliseconds: 30));
        expect(catalogCalls, 4);
        expect(
          provider.notifications.apps.single.packageName,
          'com.example.rev3',
        );

        // Explicit force: true resets failed state and retries same rev 4.
        failCatalog = true;
        serverRev = 4;
        transport.publishConnection({
          ..._snapshot(includeLegacyApps: false),
          'pairId': 'pair-loop-test',
          'notificationCatalogRevision': 4,
        });
        await Future<void>.delayed(const Duration(milliseconds: 30));
        expect(catalogCalls, 5);

        failCatalog = false;
        final forced = await provider.listNotificationApps(force: true);
        expect(forced, isNotNull);
        expect(catalogCalls, 6);
        expect(
          provider.notifications.apps.single.packageName,
          'com.example.rev4',
        );

        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    test(
      'clearLocalPairing, unpairWatch, and Watch pair switch clear caches and fence stale in-flight completions',
      () async {
        SharedPreferences.setMockInitialValues({});
        final prefs = await SharedPreferences.getInstance();
        final storage = SettingsStorage(prefs);
        final transport = FakeBridgeTransport(
          defaultResponse: const {'status': 'STORED'},
        );

        Completer<Map<String, dynamic>>? pendingCatalog;
        Completer<Map<String, dynamic>>? pendingIcons;
        var iconFetchCount = 0;

        transport.onInvoke = (method, args) async {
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
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

        // 1) clearLocalPairing() clears caches and fences stale in-flight catalog + icon requests.
        transport.publishConnection({
          ..._snapshot(includeLegacyApps: false),
          'pairId': 'pair-A',
          'notificationCatalogRevision': 1,
        });
        await Future<void>.delayed(Duration.zero);
        await provider.listNotificationApps();
        await provider.loadNotificationAppIcons(const ['com.alpha.chat']);
        expect(provider.notifications.apps, hasLength(1));
        expect(
          provider.notificationAppIcons.containsKey('com.alpha.chat'),
          isTrue,
        );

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
            {'packageName': 'com.stale.app', 'name': 'Stale', 'enabled': true},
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
        transport.publishConnection({
          ..._snapshot(includeLegacyApps: false),
          'pairId': 'pair-A',
          'notificationCatalogRevision': 2,
        });
        await Future<void>.delayed(Duration.zero);
        await provider.listNotificationApps();
        await provider.loadNotificationAppIcons(const ['com.alpha.chat']);
        expect(provider.notifications.apps, hasLength(1));
        expect(
          provider.notificationAppIcons.containsKey('com.alpha.chat'),
          isTrue,
        );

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
        transport.publishConnection({
          ..._snapshot(includeLegacyApps: false),
          'pairId': 'pair-A',
          'notificationCatalogRevision': 3,
        });
        await Future<void>.delayed(Duration.zero);
        await provider.listNotificationApps();
        await provider.loadNotificationAppIcons(const ['com.alpha.chat']);
        expect(provider.notifications.apps, hasLength(1));
        expect(
          provider.notificationAppIcons.containsKey('com.alpha.chat'),
          isTrue,
        );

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
        transport.publishConnection({
          ..._snapshot(includeLegacyApps: false),
          'pairId': 'pair-B',
          'notificationCatalogRevision': 1,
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
        expect(
          provider.notificationAppIcons.containsKey('com.shared.pkg'),
          isTrue,
        );

        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    test(
      'Concurrent multi-chunk (>32) loadNotificationAppIcons deduplicates beyond index 31 and releases unattempted packages on error',
      () async {
        SharedPreferences.setMockInitialValues({});
        final prefs = await SharedPreferences.getInstance();
        final storage = SettingsStorage(prefs);
        final transport = FakeBridgeTransport(
          defaultResponse: const {'status': 'STORED'},
        );

        final requestedChunks = <List<String>>[];
        final firstChunkGate = Completer<void>();
        var throwOnNextChunk = false;

        transport.onInvoke = (method, args) async {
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
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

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
        await transport.close();
      },
    );

    test(
      'WatchProvider.notificationAppIcons preserves identical map reference across unrelated notifyListeners ticks',
      () async {
        SharedPreferences.setMockInitialValues({});
        final prefs = await SharedPreferences.getInstance();
        final storage = SettingsStorage(prefs);
        final transport = FakeBridgeTransport(
          defaultResponse: const {'status': 'STORED'},
        );
        transport.onInvoke = (method, args) async {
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
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

        transport.publishConnection({
          ..._snapshot(includeLegacyApps: false),
          'pairId': 'pair-hr-test',
          'notificationCatalogRevision': 1,
        });
        await Future<void>.delayed(Duration.zero);

        await provider.loadNotificationAppIcons(const ['com.whatsapp']);
        final initialRef = provider.notificationAppIcons;
        expect(identical(initialRef, provider.notificationAppIcons), isTrue);

        var notifications = 0;
        provider.addListener(() => notifications++);

        // Simulate unrelated 1 Hz live heart rate / battery ticks.
        for (final bpm in [72, 74, 76]) {
          transport.publishConnection({
            ..._snapshot(includeLegacyApps: false),
            'pairId': 'pair-hr-test',
            'notificationCatalogRevision': 1,
            'batteryLevel': 80 + bpm - 72,
            'liveHeartRateActive': true,
            'liveHeartRateBpm': bpm,
          });
          await Future<void>.delayed(Duration.zero);
          expect(identical(initialRef, provider.notificationAppIcons), isTrue);
        }
        expect(notifications, greaterThanOrEqualTo(3));

        // Mutating icon cache produces a fresh reference.
        await provider.loadNotificationAppIcons(const ['com.signal.chat']);
        final updatedRef = provider.notificationAppIcons;
        expect(identical(initialRef, updatedRef), isFalse);
        expect(
          updatedRef.keys,
          containsAll(['com.whatsapp', 'com.signal.chat']),
        );

        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );
  });
}
