import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/app/companion_app.dart';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/providers/watch_connection_provider.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/services/watch_face_api_service.dart';
import 'package:apple_watch_companion/theme/ios_theme.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/ios26_controls.dart';
import 'bridge_fixtures.dart';
import 'fake_bridge_transport.dart';
import 'fake_watch_face_api.dart';

/// Shared handle returned by [pumpWithWatchProviders] and [pumpCompanionApp].
class WatchTestHarness {
  WatchTestHarness({
    required this.transport,
    required this.bridge,
    required this.provider,
    required this.connection,
  });

  final FakeBridgeTransport transport;
  final WatchBridgeService bridge;
  final WatchProvider provider;
  final WatchConnectionProvider connection;
  bool _disposed = false;

  Future<void> dispose() async {
    if (_disposed) return;
    _disposed = true;
    connection.dispose();
    provider.dispose();
    bridge.dispose();
    await transport.close();
  }
}

/// Pumps [home] inside a localized [CupertinoApp] backed by [WatchProvider]
/// and [WatchConnectionProvider] wired to a [FakeBridgeTransport].
Future<WatchTestHarness> pumpWithWatchProviders(
  WidgetTester tester,
  Widget home, {
  FakeBridgeTransport? transport,
  WatchFaceApiService? apiService,
  Map<String, Object> initialPrefs = const {},
  Map<String, dynamic>? initialConnection,
  CupertinoThemeData? theme,
  Locale? locale,
  bool settle = true,
}) async {
  SharedPreferences.setMockInitialValues(initialPrefs);
  final prefs = await SharedPreferences.getInstance();
  final activeTransport = transport ?? FakeBridgeTransport();
  final bridge = WatchBridgeService(transport: activeTransport);
  final provider = WatchProvider(
    storage: SettingsStorage(prefs),
    bridge: bridge,
    apiService: apiService ?? NoNetworkWatchFaceApi(),
  );
  final connection = WatchConnectionProvider(bridge: bridge);
  final harness = WatchTestHarness(
    transport: activeTransport,
    bridge: bridge,
    provider: provider,
    connection: connection,
  );
  addTearDown(harness.dispose);

  if (initialConnection != null) {
    activeTransport.publishConnection(initialConnection);
  }

  await tester.pumpWidget(
    MultiProvider(
      providers: [
        ChangeNotifierProvider<WatchProvider>.value(value: provider),
        ChangeNotifierProvider<WatchConnectionProvider>.value(
          value: connection,
        ),
      ],
      child: CupertinoApp(
        theme: theme ?? IosTheme.cupertinoDarkTheme,
        localizationsDelegates: const [
          Strings.delegate,
          ...AppLocalizations.localizationsDelegates,
        ],
        supportedLocales: Strings.supportedLocales,
        locale: locale,
        home: home,
      ),
    ),
  );
  if (settle) {
    await tester.pumpAndSettle();
  } else {
    await tester.pump();
  }
  return harness;
}

/// Pumps the full [AppleWatchCompanionApp] wired to a [FakeBridgeTransport]
/// and [NoNetworkWatchFaceApi].
Future<WatchTestHarness> pumpCompanionApp(
  WidgetTester tester, {
  FakeBridgeTransport? transport,
  WatchFaceApiService? apiService,
  Map<String, Object> initialPrefs = const {},
  Map<String, dynamic>? initialConnection,
  Duration pumpDuration = const Duration(milliseconds: 200),
}) async {
  SharedPreferences.setMockInitialValues(initialPrefs);
  final prefs = await SharedPreferences.getInstance();
  final activeTransport = transport ?? FakeBridgeTransport();
  final bridge = WatchBridgeService(transport: activeTransport);
  final provider = WatchProvider(
    storage: SettingsStorage(prefs),
    bridge: bridge,
    apiService: apiService ?? NoNetworkWatchFaceApi(),
  );
  final connection = WatchConnectionProvider(bridge: bridge);
  final harness = WatchTestHarness(
    transport: activeTransport,
    bridge: bridge,
    provider: provider,
    connection: connection,
  );
  addTearDown(harness.dispose);

  if (initialConnection != null) {
    activeTransport.publishConnection(initialConnection);
  }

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
  await tester.pump(pumpDuration);
  return harness;
}

/// Scrolls the first [Scrollable] until [finder] is mounted and centered.
Future<void> scrollIntoView(WidgetTester tester, Finder finder) async {
  if (finder.evaluate().isEmpty) {
    await tester.scrollUntilVisible(
      finder,
      180,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.pumpAndSettle();
  }
  await Scrollable.ensureVisible(tester.element(finder.first), alignment: 0.45);
  await tester.pumpAndSettle();
}

/// Scrolls to the settings row containing [label] and taps its switch control.
Future<void> tapSwitchInRow(WidgetTester tester, String label) async {
  final finder = find.text(label);
  await scrollIntoView(tester, finder);
  final row = find.ancestor(of: finder, matching: find.byType(Row)).first;
  final iosSwitch = find.descendant(
    of: row,
    matching: find.byType(Ios26Switch),
  );
  final target = iosSwitch.evaluate().isNotEmpty
      ? iosSwitch
      : find.descendant(of: row, matching: find.byType(CupertinoSwitch));
  await scrollIntoView(tester, target);
  await tester.tap(target);
  await tester.pumpAndSettle();
}

/// Pumps a Watch settings screen wired to a [FakeBridgeTransport] supporting
/// `setWatchSetting`, `setWatchNotificationSetting`, and `getClockSync`.
Future<WatchTestHarness> pumpWatchSettingsScreen(
  WidgetTester tester,
  Widget screen, {
  Map<String, dynamic> watchSettings = const {},
  bool connected = true,
  bool hasPair = true,
  Map<String, bool> features = const {
    'watchSettings': true,
    'watchNotifications': true,
    'telemetry': true,
    'softwareUpdates': true,
  },
  bool notificationsAvailable = false,
  String nextSetSettingStatus = 'QUEUED',
  CupertinoThemeData? theme,
  Locale locale = const Locale('en'),
}) async {
  final transport = FakeBridgeTransport(
    onInvoke: (method, arguments) async {
      if (method == 'setWatchSetting' ||
          method == 'setWatchNotificationSetting') {
        return {'status': nextSetSettingStatus};
      }
      if (method == 'getClockSync') {
        return {
          'status': 'CLOCK_STATUS',
          'clockAppAvailable': true,
          'pairId': '11111111-1111-4111-8111-111111111111',
          'epoch': '22222222-2222-4222-8222-222222222222',
          'alarms': {
            'status': 'READY',
            'alarmsEnabled': false,
            'alarms': [
              {'label': 'Morning', 'hour': 7, 'minute': 30, 'enabled': true},
            ],
          },
        };
      }
      return {'status': 'QUEUED'};
    },
  );
  return pumpWithWatchProviders(
    tester,
    screen,
    transport: transport,
    initialConnection: watchSettingsConnectionPayload(
      connected: connected,
      hasPair: hasPair,
      watchSettings: watchSettings,
      features: features,
      notificationsAvailable: notificationsAvailable,
    ),
    theme: theme ?? IosTheme.cupertinoDarkTheme,
    locale: locale,
  );
}
