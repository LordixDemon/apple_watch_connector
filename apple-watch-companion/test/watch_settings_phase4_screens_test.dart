import 'dart:async';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/native_watch_settings.dart';
import 'package:apple_watch_companion/models/watch_connection_state.dart';
import 'package:apple_watch_companion/providers/watch_connection_provider.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/app_view_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/clock_sync_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/display_brightness_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/general_settings_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/my_watch_sections.dart';
import 'package:apple_watch_companion/screens/my_watch/orientation_screen.dart';
import 'package:apple_watch_companion/services/bridge_transport.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/theme/ios_theme.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/ios26_controls.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

class _Phase4Transport implements BridgeTransport {
  final StreamController<dynamic> controller =
      StreamController<dynamic>.broadcast();
  final List<({String method, Map<String, dynamic>? args})> calls = [];
  String nextSetSettingStatus = 'QUEUED';

  @override
  Stream<dynamic> get events => controller.stream;

  @override
  Future<dynamic> invoke(
    String method, [
    Map<String, dynamic>? arguments,
  ]) async {
    calls.add((method: method, args: arguments));
    if (method == 'setWatchSetting') {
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
  }

  List<Map<String, dynamic>> get watchSettingCalls => calls
      .where((c) => c.method == 'setWatchSetting')
      .map((c) => c.args!)
      .toList();

  void emit({
    bool connected = true,
    bool hasPair = true,
    Map<String, dynamic> watchSettings = const {},
    Map<String, bool> features = const {
      'watchSettings': true,
      'telemetry': true,
      'softwareUpdates': true,
    },
  }) {
    controller.add({
      'type': 'connection',
      'data': {
        'bridgeAvailable': true,
        'connected': connected,
        'hasPair': hasPair,
        'pairId': hasPair ? '11111111-1111-4111-8111-111111111111' : '',
        'features': features,
        'watchSettings': watchSettings,
      },
    });
  }
}

Map<String, dynamic> _obs(Object value, String type, [int ms = 1750000001000]) =>
    {
      'value': value,
      'valueType': type,
      'origin': 'watch',
      'observedAtMs': ms,
    };

Future<
  ({
    _Phase4Transport transport,
    WatchBridgeService bridge,
    WatchProvider provider,
    WatchConnectionProvider connection,
  })
>
_pumpScreen(
  WidgetTester tester,
  Widget screen, {
  Map<String, dynamic> watchSettings = const {},
  bool connected = true,
  bool hasPair = true,
  Map<String, bool> features = const {
    'watchSettings': true,
    'telemetry': true,
    'softwareUpdates': true,
  },
  String nextSetSettingStatus = 'QUEUED',
  CupertinoThemeData? theme,
  Locale locale = const Locale('en'),
}) async {
  SharedPreferences.setMockInitialValues({});
  final prefs = await SharedPreferences.getInstance();
  final transport = _Phase4Transport()
    ..nextSetSettingStatus = nextSetSettingStatus;
  final bridge = WatchBridgeService(transport: transport);
  final provider = WatchProvider(
    storage: SettingsStorage(prefs),
    bridge: bridge,
  );
  final connection = WatchConnectionProvider(bridge: bridge);
  addTearDown(() async {
    provider.dispose();
    connection.dispose();
    bridge.dispose();
    await transport.controller.close();
  });

  transport.emit(
    connected: connected,
    hasPair: hasPair,
    watchSettings: watchSettings,
    features: features,
  );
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
          DefaultCupertinoLocalizations.delegate,
          DefaultWidgetsLocalizations.delegate,
        ],
        supportedLocales: Strings.supportedLocales,
        locale: locale,
        home: screen,
      ),
    ),
  );
  await tester.pumpAndSettle();
  return (
    transport: transport,
    bridge: bridge,
    provider: provider,
    connection: connection,
  );
}

Future<void> _scrollIntoView(WidgetTester tester, Finder finder) async {
  if (finder.evaluate().isEmpty) {
    await tester.scrollUntilVisible(
      finder,
      180,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.pumpAndSettle();
  }
  await Scrollable.ensureVisible(
    tester.element(finder.first),
    alignment: 0.45,
  );
  await tester.pumpAndSettle();
}

Future<void> _tapSwitchInRow(WidgetTester tester, String label) async {
  final finder = find.text(label);
  await _scrollIntoView(tester, finder);
  final row = find.ancestor(of: finder, matching: find.byType(Row)).first;
  final sw = find.descendant(of: row, matching: find.byType(Ios26Switch));
  await _scrollIntoView(tester, sw);
  await tester.tap(sw);
  await tester.pumpAndSettle();
}

void main() {
  testWidgets(
    'DisplayBrightnessScreen drives brightness 0..2, Always-On, 9-step TEXT_SIZE without M, bold, and wake controls',
    (tester) async {
      final h = await _pumpScreen(
        tester,
        const DisplayBrightnessScreen(),
        watchSettings: {
          'BRIGHTNESS_LEVEL': _obs(1, 'INTEGER'),
          'ALWAYS_ON_DISPLAY': _obs(true, 'BOOLEAN'),
          'ALWAYS_ON_HIDE_COMPLICATIONS': _obs(false, 'BOOLEAN'),
          'TEXT_SIZE': _obs('UICTContentSizeCategoryL', 'STRING'),
          'BOLD_TEXT': _obs(false, 'BOOLEAN'),
          'WAKE_ON_WRIST_RAISE': _obs(true, 'BOOLEAN'),
          'WAKE_ON_CROWN_UP': _obs(false, 'BOOLEAN'),
          'WAKE_DURATION': _obs(15, 'INTEGER'),
        },
      );

      // 1) Brightness 3-step slider -> drag to right edge (2) and left edge (0).
      final brightnessSlider = find.descendant(
        of: find.byKey(const ValueKey('display_brightness_slider')),
        matching: find.byType(Ios26Slider),
      );
      await tester.drag(brightnessSlider, const Offset(300, 0));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'BRIGHTNESS_LEVEL',
        'value': 2,
      });

      await tester.drag(brightnessSlider, const Offset(-300, 0));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'BRIGHTNESS_LEVEL',
        'value': 0,
      });

      // 2) Always On & Hide Sensitive Complications.
      await _tapSwitchInRow(tester, 'Hide Sensitive Complications');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'ALWAYS_ON_HIDE_COMPLICATIONS',
        'value': true,
      });

      await _tapSwitchInRow(tester, 'Always-On Display');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'ALWAYS_ON_DISPLAY',
        'value': false,
      });

      // With Always-On Display turned off, Hide Sensitive Complications is disabled.
      final callsBeforeDisabledTap = h.transport.watchSettingCalls.length;
      await _tapSwitchInRow(tester, 'Hide Sensitive Complications');
      expect(h.transport.watchSettingCalls.length, callsBeforeDisabledTap);

      // 3) TEXT_SIZE 9-step discrete slider: verify rightmost is AccessibilityXL (step 8),
      // leftmost is XS (step 0), and UICTContentSizeCategoryM is never in allowed values.
      expect(
        NativeWatchSetting.textSize.allowedStrings,
        isNot(contains('UICTContentSizeCategoryM')),
      );
      expect(NativeWatchSetting.textSize.allowedStrings!.length, 9);
      expect(
        NativeWatchSetting.textSize.allowedStrings![8],
        'UICTContentSizeCategoryAccessibilityXL',
      );

      final textSizeSlider = find.descendant(
        of: find.byKey(const ValueKey('display_text_size_slider')),
        matching: find.byType(Ios26Slider),
      );
      await _scrollIntoView(tester, textSizeSlider);
      await tester.drag(textSizeSlider, const Offset(400, 0));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'TEXT_SIZE',
        'value': 'UICTContentSizeCategoryAccessibilityXL',
      });

      await tester.drag(textSizeSlider, const Offset(-400, 0));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'TEXT_SIZE',
        'value': 'UICTContentSizeCategoryXS',
      });

      // 4) Bold Text, Wake on Wrist Raise, Wake on Crown Up, Wake Duration 70s.
      await _tapSwitchInRow(tester, 'Bold Text');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'BOLD_TEXT',
        'value': true,
      });

      await _tapSwitchInRow(tester, 'Wake on Wrist Raise');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'WAKE_ON_WRIST_RAISE',
        'value': false,
      });

      await _tapSwitchInRow(tester, 'Wake on Crown Up');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'WAKE_ON_CROWN_UP',
        'value': true,
      });

      final wake70 = find.text('Wake for 70 Seconds');
      await _scrollIntoView(tester, wake70);
      await tester.tap(wake70);
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'WAKE_DURATION',
        'value': 70,
      });
    },
  );

  testWidgets(
    'AppViewScreen preview cards and radio rows emit exact APP_VIEW_MODE 1 and 2',
    (tester) async {
      final h = await _pumpScreen(
        tester,
        const AppViewScreen(),
        watchSettings: {'APP_VIEW_MODE': _obs(1, 'INTEGER')},
      );

      // Tap List View preview card -> APP_VIEW_MODE = 2.
      await tester.tap(find.byKey(const ValueKey('app_view_card_list')));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'APP_VIEW_MODE',
        'value': 2,
      });

      // Tap Grid View preview card -> APP_VIEW_MODE = 1.
      await tester.tap(find.byKey(const ValueKey('app_view_card_grid')));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'APP_VIEW_MODE',
        'value': 1,
      });

      // Tap List View radio row -> APP_VIEW_MODE = 2.
      await tester.tap(find.text('List View').last);
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'APP_VIEW_MODE',
        'value': 2,
      });
    },
  );

  testWidgets(
    'OrientationScreen preserves exact RIGHT_WRIST and INVERT_SCREEN polarity and updates diagram',
    (tester) async {
      final h = await _pumpScreen(
        tester,
        const OrientationScreen(),
        watchSettings: {
          'RIGHT_WRIST': _obs(false, 'BOOLEAN'),
          'INVERT_SCREEN': _obs(false, 'BOOLEAN'),
        },
      );

      expect(
        find.byKey(const ValueKey('orientation_diagram_right')),
        findsOneWidget,
      );

      await tester.tap(find.text('Right wrist'));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'RIGHT_WRIST',
        'value': true,
      });

      // Digital Crown on Left Side MUST map to INVERT_SCREEN = true (180° rotated).
      await tester.tap(find.text('Digital Crown on Left Side'));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'INVERT_SCREEN',
        'value': true,
      });
      expect(
        find.byKey(const ValueKey('orientation_diagram_left')),
        findsOneWidget,
      );

      // Digital Crown on Right Side MUST map to INVERT_SCREEN = false (default).
      await tester.tap(find.text('Digital Crown on Right Side'));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'INVERT_SCREEN',
        'value': false,
      });
      expect(
        find.byKey(const ValueKey('orientation_diagram_right')),
        findsOneWidget,
      );
    },
  );

  testWidgets(
    'GeneralSettingsScreen supports Return to Clock (-1), Auto-Launch, Features, Focus DND, and Units',
    (tester) async {
      final h = await _pumpScreen(
        tester,
        const GeneralSettingsScreen(),
        watchSettings: {
          'RIGHT_WRIST': _obs(false, 'BOOLEAN'),
          'RETURN_TO_CLOCK': _obs(120, 'INTEGER'),
          'AUTO_LAUNCH_AUDIO_APPS': _obs(true, 'BOOLEAN'),
          'AUTO_LAUNCH_PHONE': _obs(false, 'BOOLEAN'),
          'NIGHTSTAND_MODE': _obs(false, 'BOOLEAN'),
          'ENABLE_SCREENSHOTS': _obs(false, 'BOOLEAN'),
          'BACKGROUND_APP_REFRESH': _obs(true, 'BOOLEAN'),
          'HANDOFF_ENABLED': _obs(true, 'BOOLEAN'),
          'MIRROR_DND': _obs(false, 'BOOLEAN'),
          'WORKOUT_DND': _obs(false, 'BOOLEAN'),
          'TEMPERATURE_UNIT': _obs('Celsius', 'STRING'),
          'MEASUREMENT_SYSTEM': _obs('Metric', 'STRING'),
        },
      );

      // Existing links intact.
      expect(find.text('About'), findsOneWidget);
      expect(find.text('Software Update'), findsOneWidget);
      expect(find.text('Storage'), findsOneWidget);
      expect(find.text('Watch Orientation'), findsOneWidget);

      // Return to Clock -> select -1 ("When Digital Crown Pressed").
      await _scrollIntoView(tester, find.text('Return to Clock'));
      await tester.tap(find.text('Return to Clock'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('When Digital Crown Pressed'));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'RETURN_TO_CLOCK',
        'value': -1,
      });

      // Feature & Focus toggles.
      await _tapSwitchInRow(tester, 'Auto-Launch Audio Apps');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'AUTO_LAUNCH_AUDIO_APPS',
        'value': false,
      });

      await _tapSwitchInRow(tester, 'Nightstand Mode');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'NIGHTSTAND_MODE',
        'value': true,
      });

      await _tapSwitchInRow(tester, 'Enable Screenshots');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'ENABLE_SCREENSHOTS',
        'value': true,
      });

      await _tapSwitchInRow(tester, 'Mirror Do Not Disturb');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'MIRROR_DND',
        'value': true,
      });

      await _tapSwitchInRow(tester, 'Workout Do Not Disturb');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'WORKOUT_DND',
        'value': true,
      });

      // Units pickers.
      await _scrollIntoView(tester, find.text('Temperature'));
      await tester.tap(find.text('Temperature'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Fahrenheit (°F)'));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'TEMPERATURE_UNIT',
        'value': 'Fahrenheit',
      });

      await _scrollIntoView(tester, find.text('Measurement System'));
      await tester.tap(find.text('Measurement System'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('UK'));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'MEASUREMENT_SYSTEM',
        'value': 'UK',
      });
    },
  );

  testWidgets(
    'ClockSyncScreen drives 24-hour, Speak Time, Chimes, Taptic Time speed, and coexists with Android Clock Sync',
    (tester) async {
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
      final h = await _pumpScreen(
        tester,
        const ClockSyncScreen(),
        watchSettings: {
          'TIME_24_HOUR': _obs(false, 'BOOLEAN'),
          'TAP_TO_SPEAK_TIME': _obs(true, 'BOOLEAN'),
          'TAP_TO_SPEAK_TIME_AVAILABILITY': _obs(1, 'INTEGER'),
          'SPEAK_TIME_CHARACTER_VOICE': _obs(false, 'BOOLEAN'),
          'CHIMES_ENABLED': _obs(true, 'BOOLEAN'),
          'CHIMES_SCHEDULE': _obs(1, 'INTEGER'),
          'CHIMES_SOUND': _obs(1, 'INTEGER'),
          'TAPTIC_TIME_ENABLED': _obs(true, 'BOOLEAN'),
          'TAPTIC_TIME_STYLE': _obs(1, 'INTEGER'),
          'TAPTIC_TIME_SPEED': _obs(1.0, 'FLOAT'),
        },
      );

      // Section headers separate Watch Clock NPS settings from Android Clock Sync.
      expect(find.text('Watch Clock'), findsOneWidget);

      // 24-hour time toggle.
      await _tapSwitchInRow(tester, '24-hour time');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'TIME_24_HOUR',
        'value': true,
      });

      // Speak Time availability (2 = Always Speak) + character voice.
      await _scrollIntoView(tester, find.text('Always Speak'));
      await tester.tap(find.text('Always Speak'));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'TAP_TO_SPEAK_TIME_AVAILABILITY',
        'value': 2,
      });

      await _tapSwitchInRow(tester, 'Character Voices');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'SPEAK_TIME_CHARACTER_VOICE',
        'value': true,
      });

      // Chimes schedule (3 = Every 15 Minutes) + sound (2 = Birds).
      await _scrollIntoView(tester, find.text('Schedule'));
      await tester.tap(find.text('Schedule'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Every 15 Minutes'));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'CHIMES_SCHEDULE',
        'value': 3,
      });

      await _scrollIntoView(tester, find.text('Birds'));
      await tester.tap(find.text('Birds'));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'CHIMES_SOUND',
        'value': 2,
      });

      // Taptic Time style (3 = Morse Code) + speed slider (0.5..2.0).
      await _scrollIntoView(tester, find.text('Morse Code'));
      await tester.tap(find.text('Morse Code'));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'TAPTIC_TIME_STYLE',
        'value': 3,
      });

      final speedSlider = find.descendant(
        of: find.byKey(const ValueKey('clock_taptic_speed_slider')),
        matching: find.byType(Ios26Slider),
      );
      await _scrollIntoView(tester, speedSlider);
      expect(find.text('1.0×'), findsOneWidget);
      await tester.drag(speedSlider, const Offset(300, 0));
      await tester.pumpAndSettle();
      final lastCall = h.transport.watchSettingCalls.last;
      expect(lastCall['setting'], 'TAPTIC_TIME_SPEED');
      expect(lastCall['value'] as double, greaterThan(1.0));
      expect(lastCall['value'] as double, lessThanOrEqualTo(2.0));

      // Android Clock Sync coexists below on Android with its section header.
      await _scrollIntoView(tester, find.text('Android Clock Sync'));
      expect(find.text('Android Clock Sync'), findsOneWidget);
      await _scrollIntoView(tester, find.text('Share with Android Clock'));
      expect(find.text('Share with Android Clock'), findsOneWidget);
      expect(find.text('07:30'), findsOneWidget);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'ClockSyncScreen on Desktop shows native Watch Clock settings and omits Android-only Clock Sync',
    (tester) async {
      debugDefaultTargetPlatformOverride = TargetPlatform.macOS;
      try {
        final h = await _pumpScreen(
          tester,
          const ClockSyncScreen(),
          watchSettings: {'TIME_24_HOUR': _obs(false, 'BOOLEAN')},
        );

        expect(find.text('Watch Clock'), findsOneWidget);
        expect(find.text('24-hour time'), findsOneWidget);
        expect(find.text('Speak Time'), findsOneWidget);
        expect(find.text('Chimes'), findsOneWidget);
        expect(find.text('Taptic Time'), findsOneWidget);
        expect(find.text('Android Clock Sync'), findsNothing);
        expect(find.text('Share with Android Clock'), findsNothing);
        expect(
          h.transport.calls.where((c) => c.method == 'getClockSync'),
          isEmpty,
        );

        await _tapSwitchInRow(tester, '24-hour time');
        expect(h.transport.watchSettingCalls.last, {
          'setting': 'TIME_24_HOUR',
          'value': true,
        });
      } finally {
        debugDefaultTargetPlatformOverride = null;
      }
    },
  );

  testWidgets(
    'MyWatchSettingsGroups & Search expose Display & Brightness, App View, and Clock on Desktop',
    (tester) async {
      debugDefaultTargetPlatformOverride = TargetPlatform.linux;
      try {
        final connection = WatchConnectionState.fromBridge({
          'bridgeAvailable': true,
          'connected': true,
          'hasPair': true,
          'features': {'watchSettings': true},
        });
        final pushed = <Type>[];

        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: ListView(
                children: [
                  MyWatchSettingsGroups(
                    connection: connection,
                    updateBadge: false,
                    onPushScreen: (w) => pushed.add(w.runtimeType),
                  ),
                ],
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        expect(find.text('Clock'), findsOneWidget);
        expect(find.text('App View'), findsOneWidget);
        expect(find.text('Display & Brightness'), findsOneWidget);
        expect(find.text('Watch Orientation'), findsOneWidget);

        await tester.tap(find.text('Display & Brightness'));
        await tester.tap(find.text('App View'));
        await tester.tap(find.text('Clock'));
        expect(pushed, [
          DisplayBrightnessScreen,
          AppViewScreen,
          ClockSyncScreen,
        ]);

        // Search index resolves new Phase 4 settings, and '24' maps to Clock only.
        for (final pair in [
          ('brightness', 'Display & Brightness'),
          ('grid', 'App View'),
          ('chimes', 'Clock'),
          ('nightstand', 'General'),
        ]) {
          await tester.pumpWidget(
            CupertinoApp(
              home: CupertinoPageScaffold(
                child: MyWatchSettingsSearchResults(
                  connection: connection,
                  query: pair.$1,
                  onOpenConnection: () {},
                  onOpenFaceLibrary: () {},
                  onPushScreen: (_) {},
                ),
              ),
            ),
          );
          expect(find.text(pair.$2), findsOneWidget);
        }

        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: MyWatchSettingsSearchResults(
                connection: connection,
                query: '24',
                onOpenConnection: () {},
                onOpenFaceLibrary: () {},
                onPushScreen: (_) {},
              ),
            ),
          ),
        );
        expect(find.text('Clock'), findsOneWidget);
        expect(find.text('Watch Orientation'), findsNothing);
      } finally {
        debugDefaultTargetPlatformOverride = null;
      }
    },
  );

  testWidgets(
    'All Phase 4 screens render cleanly in both light and dark themes at compact 320px width with zero overflow',
    (tester) async {
      tester.view.physicalSize = const Size(320, 640);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.reset);

      final sampleSettings = <String, dynamic>{
        'BRIGHTNESS_LEVEL': _obs(1, 'INTEGER'),
        'ALWAYS_ON_DISPLAY': _obs(true, 'BOOLEAN'),
        'TEXT_SIZE': _obs('UICTContentSizeCategoryL', 'STRING'),
        'APP_VIEW_MODE': _obs(1, 'INTEGER'),
        'RIGHT_WRIST': _obs(false, 'BOOLEAN'),
        'INVERT_SCREEN': _obs(true, 'BOOLEAN'),
        'RETURN_TO_CLOCK': _obs(-1, 'INTEGER'),
        'TIME_24_HOUR': _obs(true, 'BOOLEAN'),
        'CHIMES_ENABLED': _obs(true, 'BOOLEAN'),
        'TAPTIC_TIME_ENABLED': _obs(true, 'BOOLEAN'),
        'TAPTIC_TIME_SPEED': _obs(1.5, 'FLOAT'),
      };

      final screens = <Widget>[
        const DisplayBrightnessScreen(),
        const AppViewScreen(),
        const OrientationScreen(),
        const GeneralSettingsScreen(),
        const ClockSyncScreen(),
      ];

      for (final theme in [
        IosTheme.cupertinoDarkTheme,
        const CupertinoThemeData(brightness: Brightness.light),
      ]) {
        for (final screen in screens) {
          await _pumpScreen(
            tester,
            screen,
            watchSettings: sampleSettings,
            theme: theme,
          );
          expect(
            tester.takeException(),
            isNull,
            reason:
                '${screen.runtimeType} failed under ${theme.brightness}',
          );
        }
      }
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'Phase 4 screen allows editing when paired offline (connected: false) and shows STORED banner',
    (tester) async {
      final h = await _pumpScreen(
        tester,
        const DisplayBrightnessScreen(),
        hasPair: true,
        connected: false,
        nextSetSettingStatus: 'STORED',
        watchSettings: {
          'BRIGHTNESS_LEVEL': _obs(1, 'INTEGER'),
          'ALWAYS_ON_DISPLAY': _obs(true, 'BOOLEAN'),
        },
      );

      await _tapSwitchInRow(tester, 'Always-On Display');
      expect(h.transport.watchSettingCalls, [
        {'setting': 'ALWAYS_ON_DISPLAY', 'value': false},
      ]);
      expect(
        find.text(
          'Saved on this device. Changes will sync when your Apple Watch connects.',
        ),
        findsOneWidget,
      );
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'Phase 4 screen disables controls and shows watchSettingUnpairedNotice when hasPair is false',
    (tester) async {
      final h = await _pumpScreen(
        tester,
        const DisplayBrightnessScreen(),
        hasPair: false,
        connected: false,
      );

      expect(
        find.text('Pair an Apple Watch to view and change Watch settings.'),
        findsOneWidget,
      );

      final brightnessSlider = find.descendant(
        of: find.byKey(const ValueKey('display_brightness_slider')),
        matching: find.byType(Ios26Slider),
      );
      await tester.drag(brightnessSlider, const Offset(200, 0));
      await tester.pumpAndSettle();
      await _tapSwitchInRow(tester, 'Always-On Display');
      await _scrollIntoView(tester, find.text('Wake for 70 Seconds'));
      await tester.tap(find.text('Wake for 70 Seconds'));
      await tester.pumpAndSettle();

      expect(h.transport.watchSettingCalls, isEmpty);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'Phase 4 screen disables controls and shows featureNotSupported when watchSettings feature is false',
    (tester) async {
      final h = await _pumpScreen(
        tester,
        const DisplayBrightnessScreen(),
        hasPair: true,
        connected: true,
        features: const {
          'watchSettings': false,
          'telemetry': true,
          'softwareUpdates': true,
        },
        watchSettings: {
          'BRIGHTNESS_LEVEL': _obs(1, 'INTEGER'),
          'ALWAYS_ON_DISPLAY': _obs(true, 'BOOLEAN'),
        },
      );

      expect(find.text('Not supported yet'), findsOneWidget);

      final brightnessSlider = find.descendant(
        of: find.byKey(const ValueKey('display_brightness_slider')),
        matching: find.byType(Ios26Slider),
      );
      await tester.drag(brightnessSlider, const Offset(200, 0));
      await tester.pumpAndSettle();
      await _tapSwitchInRow(tester, 'Always-On Display');
      await _scrollIntoView(tester, find.text('Wake for 70 Seconds'));
      await tester.tap(find.text('Wake for 70 Seconds'));
      await tester.pumpAndSettle();

      expect(h.transport.watchSettingCalls, isEmpty);
      await tester.pumpWidget(const SizedBox());
    },
  );

  test('All 4 shipped locales resolve Phase 4 watch settings strings', () {
    for (final code in ['en', 'ru', 'ko', 'zh']) {
      final l10n = lookupAppLocalizations(Locale(code));
      expect(l10n.displayBrightnessTitle, isNotEmpty);
      expect(l10n.appViewTitle, isNotEmpty);
      expect(l10n.watchOrientationTitle, isNotEmpty);
      expect(l10n.watchClockTitle, isNotEmpty);
      expect(l10n.returnToClockPressCrown, isNotEmpty);
      expect(l10n.watchSettingStoredOfflineNotice, isNotEmpty);
      expect(l10n.watchSettingUnpairedNotice, isNotEmpty);
      expect(l10n.clockTapticTimeSpeed, isNotEmpty);
    }
  });
}
