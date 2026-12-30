@Tags(['widget'])
library;

import 'dart:async';
import 'dart:typed_data';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/notification_relay_state.dart';
import 'package:apple_watch_companion/providers/watch_connection_provider.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/general_settings_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/notifications_screen.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/widgets/ios_list_tile.dart';
import 'package:apple_watch_companion/widgets/notification_relay_panel.dart';
import 'package:apple_watch_companion/widgets/notification_relay_sheets.dart';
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

const _delegates = <LocalizationsDelegate<dynamic>>[
  Strings.delegate,
  ...AppLocalizations.localizationsDelegates,
];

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
  setUp(() {
    SharedPreferences.setMockInitialValues({});
    Strings.resetToDefault();
  });

  tearDown(Strings.resetToDefault);

  group('NotificationRelayPanel controls, test dialog, and filtering', () {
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
                      _snapshot(access: false),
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
        expect(
          find.text('Ready to forward phone notifications.'),
          findsNothing,
        );
      },
    );

    testWidgets('Refused test does not show success', (tester) async {
      await tester.pumpWidget(
        CupertinoApp(
          home: CupertinoPageScaffold(
            child: ListView(
              children: [
                NotificationRelayPanel(
                  state: NotificationRelayState.fromBridge(_snapshot()),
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
                    state: NotificationRelayState.fromBridge(_snapshot()),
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
                    state: NotificationRelayState.fromBridge(_snapshot()),
                    requestAccess: () async => true,
                    setPolicy: (_, {packageName}) async => 'STORED',
                    operationStream: ops.stream,
                    sendCustomTest: ({title, message}) async {
                      capturedTitle = title;
                      capturedMessage = message;
                      // Emit APP_ACK_RECEIVED immediately BEFORE returning receipt.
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
                      _snapshot(access: false, connected: true),
                    ),
                    requestAccess: () async => true,
                    setPolicy: (_, {packageName}) async => 'STORED',
                    operationStream: ops.stream,
                    testAckTimeout: const Duration(seconds: 15),
                    sendTest: () async =>
                        (status: 'QUEUED', requestId: nextReq),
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

        final state =
            NotificationRelayState.fromBridge({
              ..._snapshot(includeLegacyApps: false),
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
                    setAppConfig:
                        ({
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
                    loadDiagnostics: () async =>
                        NotificationDiagnosticsSnapshot(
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
                    sendTest: () async =>
                        (status: 'UNAVAILABLE', requestId: null),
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
      'NotificationDiagnosticsSheet renders IMAGE_ATTACHED and IMAGE_DROPPED entries',
      (tester) async {
        await tester.pumpWidget(
          CupertinoApp(
            localizationsDelegates: _delegates,
            supportedLocales: Strings.supportedLocales,
            home: CupertinoPageScaffold(
              child: NotificationDiagnosticsSheet(
                appLabels: const {'com.example.chat': 'Example Chat'},
                loadDiagnostics: () async => const NotificationDiagnosticsSnapshot(
                  entries: [
                    NotificationDiagnosticEntry(
                      timestampMs: 1791252995000,
                      sectionId: 'com.example.chat',
                      kind: 'IMAGE_ATTACHED',
                      detailCode: 'pic_jpeg_9k',
                    ),
                    NotificationDiagnosticEntry(
                      timestampMs: 1791253000000,
                      sectionId: 'com.example.chat',
                      kind: 'IMAGE_DROPPED',
                      detailCode: 'pic_icon_failed',
                    ),
                  ],
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        expect(find.text('Image Included'), findsOneWidget);
        expect(find.text('Image Not Included'), findsOneWidget);
        expect(find.text('Example Chat · pic_jpeg_9k'), findsOneWidget);
        expect(find.text('Example Chat · pic_icon_failed'), findsOneWidget);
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
  });

  group('NotificationsScreen and GeneralSettingsScreen media wiring', () {
    testWidgets(
      'Relocated nowPlayingEnabled and weatherMapsCompass live in GeneralSettingsScreen and send exact Bridge IPC',
      (tester) async {
        final prefs = await SharedPreferences.getInstance();
        final storage = SettingsStorage(prefs);
        final transport = FakeBridgeTransport(
          defaultResponse: const {'status': 'STORED'},
        );
        final bridge = WatchBridgeService(transport: transport);
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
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
        transport.publishConnection({
          ..._snapshot(includeLegacyApps: false),
          'features': {
            'watchSettings': true,
            'telemetry': true,
            'notificationRelay': true,
          },
          'nowPlayingEnabled': true,
          'weatherMapsCompass': false,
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
        expect(transport.calls.last.arguments, {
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
        expect(transport.calls.last.arguments, {
          'value': true,
          'mode': 'weatherMapsCompass',
        });

        await tester.pumpWidget(const SizedBox());
        connection.dispose();
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    testWidgets(
      'NotificationsScreen lazily triggers listNotificationApps on mount',
      (tester) async {
        final prefs = await SharedPreferences.getInstance();
        final storage = SettingsStorage(prefs);
        final transport = FakeBridgeTransport(
          defaultResponse: const {'status': 'STORED'},
        );
        transport.onInvoke = (method, args) async {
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
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: const CupertinoApp(home: NotificationsScreen()),
          ),
        );
        transport.publishConnection({
          ..._snapshot(includeLegacyApps: false),
          'notificationCatalogRevision': 3,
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
        await transport.close();
      },
    );

    testWidgets(
      'NotificationsScreen recovers after transient initial listNotificationApps failure when catalogRevision advances',
      (tester) async {
        final prefs = await SharedPreferences.getInstance();
        final storage = SettingsStorage(prefs);
        final transport = FakeBridgeTransport(
          defaultResponse: const {'status': 'STORED'},
        );
        var catalogCalls = 0;

        transport.onInvoke = (method, args) async {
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
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: const CupertinoApp(home: NotificationsScreen()),
          ),
        );

        // Initial revision 3 arrives, but initial fetch transiently returns null.
        transport.publishConnection({
          ..._snapshot(includeLegacyApps: false),
          'pairId': 'pair-screen-recovery',
          'notificationCatalogRevision': 3,
        });
        await tester.pumpAndSettle();
        expect(catalogCalls, 1);
        expect(find.text('Signal'), findsNothing);

        // Unrelated update at same rev 3 must not loop or re-fetch.
        transport.publishConnection({
          ..._snapshot(includeLegacyApps: false),
          'pairId': 'pair-screen-recovery',
          'batteryLevel': 91,
          'notificationCatalogRevision': 3,
        });
        await tester.pumpAndSettle();
        expect(catalogCalls, 1);

        // Later catalogRevision advances to 4 -> NotificationsScreen cleanly retries and renders Signal.
        transport.publishConnection({
          ..._snapshot(includeLegacyApps: false),
          'pairId': 'pair-screen-recovery',
          'notificationCatalogRevision': 4,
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
        await transport.close();
      },
    );
  });
}
