import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/native_watch_settings.dart';
import 'package:apple_watch_companion/models/watch_connection_state.dart';
import 'package:apple_watch_companion/screens/my_watch/app_view_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/clock_sync_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/display_brightness_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/general_settings_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/my_watch_sections.dart';
import 'package:apple_watch_companion/screens/my_watch/orientation_screen.dart';
import 'package:apple_watch_companion/theme/ios_theme.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/ios26_controls.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter_test/flutter_test.dart';
import '../support/bridge_fixtures.dart';
import '../support/fake_bridge_transport.dart';
import '../support/test_app.dart';

const _clockPair = '00000000-0000-0000-0000-000000000001';
const _clockEpoch = '00000000-0000-0000-0000-000000000002';
const _clockTimer = '00000000-0000-0000-0000-000000000003';
const _clockAlarm = '00000000-0000-0000-0000-000000000004';

Future<({FakeBridgeTransport transport, void Function(String) setTimerStatus})>
_openAndroidClockSync(
  WidgetTester tester, {
  bool supported = true,
  bool rootAvailable = true,
  List<Map<String, Object?>>? alarms,
}) async {
  final enabled = <String, bool>{};
  var timerStatus = 'READY';
  final transport = FakeBridgeTransport(
    onInvoke: (method, args) async {
      if (method == 'setClockSync') {
        enabled[args!['mode'] as String] = args['value'] == true;
        return {'status': 'SAVED'};
      }
      if (method == 'clockTimerAction' || method == 'clockAlarmAction') {
        return {'status': 'QUEUED'};
      }
      if (method != 'getClockSync') return <String, dynamic>{};
      return {
        'status': 'CLOCK_STATUS',
        'clockAppAvailable': supported,
        'clockRootAvailable': rootAvailable,
        'pairId': _clockPair,
        'epoch': _clockEpoch,
        'alarms': {
          'status': 'READY',
          'alarmsEnabled': enabled['alarms'] ?? false,
          'alarms':
              alarms ??
              [
                {
                  'id': _clockAlarm,
                  'label': 'Test alarm',
                  'hour': 23,
                  'minute': 17,
                  'days': 0,
                  'enabled': false,
                },
              ],
        },
        'timers': {
          'status': timerStatus,
          'timersEnabled': enabled['timers'] ?? false,
          'timers': [
            {
              'timerId': _clockTimer,
              'label': 'Test timer',
              'state': 'paused',
              'remainingMillis': 90000,
            },
          ],
        },
      };
    },
  );
  tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
  await pumpWithWatchProviders(
    tester,
    const ClockSyncScreen(),
    transport: transport,
  );
  return (transport: transport, setTimerStatus: (s) => timerStatus = s);
}

void main() {
  group('Display, App View, Orientation, General, and Clock settings screens', () {
    testWidgets(
      'DisplayBrightnessScreen drives brightness 0..2, Always-On, 9-step TEXT_SIZE without M, bold, and wake controls',
      tags: ['widget'],
      (tester) async {
        final h = await pumpWatchSettingsScreen(
          tester,
          const DisplayBrightnessScreen(),
          watchSettings: {
            'BRIGHTNESS_LEVEL': watchSettingObs(1, 'INTEGER'),
            'ALWAYS_ON_DISPLAY': watchSettingObs(true, 'BOOLEAN'),
            'ALWAYS_ON_HIDE_COMPLICATIONS': watchSettingObs(false, 'BOOLEAN'),
            'TEXT_SIZE': watchSettingObs('UICTContentSizeCategoryL', 'STRING'),
            'BOLD_TEXT': watchSettingObs(false, 'BOOLEAN'),
            'WAKE_ON_WRIST_RAISE': watchSettingObs(true, 'BOOLEAN'),
            'WAKE_ON_CROWN_UP': watchSettingObs(false, 'BOOLEAN'),
            'WAKE_DURATION': watchSettingObs(15, 'INTEGER'),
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
        await tapSwitchInRow(tester, 'Hide Sensitive Complications');
        expect(h.transport.watchSettingCalls.last, {
          'setting': 'ALWAYS_ON_HIDE_COMPLICATIONS',
          'value': true,
        });

        await tapSwitchInRow(tester, 'Always-On Display');
        expect(h.transport.watchSettingCalls.last, {
          'setting': 'ALWAYS_ON_DISPLAY',
          'value': false,
        });

        // With Always-On Display turned off, Hide Sensitive Complications is disabled.
        final callsBeforeDisabledTap = h.transport.watchSettingCalls.length;
        await tapSwitchInRow(tester, 'Hide Sensitive Complications');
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
        await scrollIntoView(tester, textSizeSlider);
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
        await tapSwitchInRow(tester, 'Bold Text');
        expect(h.transport.watchSettingCalls.last, {
          'setting': 'BOLD_TEXT',
          'value': true,
        });

        await tapSwitchInRow(tester, 'Wake on Wrist Raise');
        expect(h.transport.watchSettingCalls.last, {
          'setting': 'WAKE_ON_WRIST_RAISE',
          'value': false,
        });

        await tapSwitchInRow(tester, 'Wake on Crown Up');
        expect(h.transport.watchSettingCalls.last, {
          'setting': 'WAKE_ON_CROWN_UP',
          'value': true,
        });

        final wake70 = find.text('Wake for 70 Seconds');
        await scrollIntoView(tester, wake70);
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
      tags: ['widget'],
      (tester) async {
        final h = await pumpWatchSettingsScreen(
          tester,
          const AppViewScreen(),
          watchSettings: {'APP_VIEW_MODE': watchSettingObs(1, 'INTEGER')},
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
      tags: ['widget'],
      (tester) async {
        final h = await pumpWatchSettingsScreen(
          tester,
          const OrientationScreen(),
          watchSettings: {
            'RIGHT_WRIST': watchSettingObs(false, 'BOOLEAN'),
            'INVERT_SCREEN': watchSettingObs(false, 'BOOLEAN'),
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
      tags: ['widget'],
      (tester) async {
        final h = await pumpWatchSettingsScreen(
          tester,
          const GeneralSettingsScreen(),
          watchSettings: {
            'RIGHT_WRIST': watchSettingObs(false, 'BOOLEAN'),
            'RETURN_TO_CLOCK': watchSettingObs(120, 'INTEGER'),
            'AUTO_LAUNCH_AUDIO_APPS': watchSettingObs(true, 'BOOLEAN'),
            'AUTO_LAUNCH_PHONE': watchSettingObs(false, 'BOOLEAN'),
            'NIGHTSTAND_MODE': watchSettingObs(false, 'BOOLEAN'),
            'ENABLE_SCREENSHOTS': watchSettingObs(false, 'BOOLEAN'),
            'BACKGROUND_APP_REFRESH': watchSettingObs(true, 'BOOLEAN'),
            'HANDOFF_ENABLED': watchSettingObs(true, 'BOOLEAN'),
            'MIRROR_DND': watchSettingObs(false, 'BOOLEAN'),
            'WORKOUT_DND': watchSettingObs(false, 'BOOLEAN'),
            'TEMPERATURE_UNIT': watchSettingObs('Celsius', 'STRING'),
            'MEASUREMENT_SYSTEM': watchSettingObs('Metric', 'STRING'),
          },
        );

        // Existing links intact.
        expect(find.text('About'), findsOneWidget);
        expect(find.text('Software Update'), findsOneWidget);
        expect(find.text('Storage'), findsOneWidget);
        expect(find.text('Watch Orientation'), findsOneWidget);

        // Return to Clock -> select -1 ("When Digital Crown Pressed").
        await scrollIntoView(tester, find.text('Return to Clock'));
        await tester.tap(find.text('Return to Clock'));
        await tester.pumpAndSettle();
        await tester.tap(find.text('When Digital Crown Pressed'));
        await tester.pumpAndSettle();
        expect(h.transport.watchSettingCalls.last, {
          'setting': 'RETURN_TO_CLOCK',
          'value': -1,
        });

        // Feature & Focus toggles.
        await tapSwitchInRow(tester, 'Auto-Launch Audio Apps');
        expect(h.transport.watchSettingCalls.last, {
          'setting': 'AUTO_LAUNCH_AUDIO_APPS',
          'value': false,
        });

        await tapSwitchInRow(tester, 'Nightstand Mode');
        expect(h.transport.watchSettingCalls.last, {
          'setting': 'NIGHTSTAND_MODE',
          'value': true,
        });

        await tapSwitchInRow(tester, 'Enable Screenshots');
        expect(h.transport.watchSettingCalls.last, {
          'setting': 'ENABLE_SCREENSHOTS',
          'value': true,
        });

        await tapSwitchInRow(tester, 'Mirror Do Not Disturb');
        expect(h.transport.watchSettingCalls.last, {
          'setting': 'MIRROR_DND',
          'value': true,
        });

        await tapSwitchInRow(tester, 'Workout Do Not Disturb');
        expect(h.transport.watchSettingCalls.last, {
          'setting': 'WORKOUT_DND',
          'value': true,
        });

        // Units pickers.
        await scrollIntoView(tester, find.text('Temperature'));
        await tester.tap(find.text('Temperature'));
        await tester.pumpAndSettle();
        await tester.tap(find.text('Fahrenheit (°F)'));
        await tester.pumpAndSettle();
        expect(h.transport.watchSettingCalls.last, {
          'setting': 'TEMPERATURE_UNIT',
          'value': 'Fahrenheit',
        });

        await scrollIntoView(tester, find.text('Measurement System'));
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
      'GeneralSettingsScreen Restart Apple Watch requires confirmation and displays receipt feedback',
      tags: ['widget'],
      (tester) async {
        var rebootStatus = 'QUEUED';
        final transport = FakeBridgeTransport(
          onInvoke: (method, arguments) async {
            if (method == 'rebootWatch') return {'status': rebootStatus};
            return {'status': 'QUEUED'};
          },
        );
        await pumpWithWatchProviders(
          tester,
          const GeneralSettingsScreen(),
          transport: transport,
          initialConnection: {
            ...watchSettingsConnectionPayload(),
            'faceCollectionPair': _clockPair,
            'faceCollectionEpoch': _clockEpoch,
          },
        );

        final tile = find.byKey(const ValueKey('restart-watch-tile'));
        await scrollIntoView(tester, tile);
        expect(find.text('Restart Apple Watch'), findsOneWidget);

        // Cancel does not send rebootWatch.
        await tester.tap(tile);
        await tester.pumpAndSettle();
        expect(find.byType(CupertinoAlertDialog), findsOneWidget);
        await tester.tap(find.text('Cancel'));
        await tester.pumpAndSettle();
        expect(
          transport.calls.where((c) => c.method == 'rebootWatch'),
          isEmpty,
        );

        // Confirm sends rebootWatch with pairId & epoch and shows green queued receipt.
        await tester.tap(tile);
        await tester.pumpAndSettle();
        await tester.tap(find.widgetWithText(CupertinoDialogAction, 'Restart'));
        await tester.pumpAndSettle();
        final call = transport.calls.lastWhere(
          (c) => c.method == 'rebootWatch',
        );
        expect(call.arguments, {'pairId': _clockPair, 'epoch': _clockEpoch});
        expect(
          find.text('Restart requested. Your Apple Watch will reboot shortly.'),
          findsOneWidget,
        );

        // REJECTED receipt renders rejection message.
        rebootStatus = 'REJECTED';
        await tester.tap(tile);
        await tester.pumpAndSettle();
        await tester.tap(find.widgetWithText(CupertinoDialogAction, 'Restart'));
        await tester.pumpAndSettle();
        expect(
          find.text(
            'Restart request rejected. Wait for watch face edits to finish or reconnect.',
          ),
          findsOneWidget,
        );

        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'ClockSyncScreen drives 24-hour, Speak Time, Chimes, Taptic Time speed, and coexists with Android Clock Sync',
      tags: ['widget'],
      (tester) async {
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        final h = await pumpWatchSettingsScreen(
          tester,
          const ClockSyncScreen(),
          watchSettings: {
            'TIME_24_HOUR': watchSettingObs(false, 'BOOLEAN'),
            'TAP_TO_SPEAK_TIME': watchSettingObs(true, 'BOOLEAN'),
            'TAP_TO_SPEAK_TIME_AVAILABILITY': watchSettingObs(1, 'INTEGER'),
            'SPEAK_TIME_CHARACTER_VOICE': watchSettingObs(false, 'BOOLEAN'),
            'CHIMES_ENABLED': watchSettingObs(true, 'BOOLEAN'),
            'CHIMES_SCHEDULE': watchSettingObs(1, 'INTEGER'),
            'CHIMES_SOUND': watchSettingObs(1, 'INTEGER'),
            'TAPTIC_TIME_ENABLED': watchSettingObs(true, 'BOOLEAN'),
            'TAPTIC_TIME_STYLE': watchSettingObs(1, 'INTEGER'),
            'TAPTIC_TIME_SPEED': watchSettingObs(1.0, 'FLOAT'),
          },
        );

        // Section headers separate Watch Clock NPS settings from Android Clock Sync.
        expect(find.text('Watch Clock'), findsOneWidget);

        // 24-hour time toggle.
        await tapSwitchInRow(tester, '24-hour time');
        expect(h.transport.watchSettingCalls.last, {
          'setting': 'TIME_24_HOUR',
          'value': true,
        });

        // Speak Time availability (2 = Always Speak) + character voice.
        await scrollIntoView(tester, find.text('Always Speak'));
        await tester.tap(find.text('Always Speak'));
        await tester.pumpAndSettle();
        expect(h.transport.watchSettingCalls.last, {
          'setting': 'TAP_TO_SPEAK_TIME_AVAILABILITY',
          'value': 2,
        });

        await tapSwitchInRow(tester, 'Character Voices');
        expect(h.transport.watchSettingCalls.last, {
          'setting': 'SPEAK_TIME_CHARACTER_VOICE',
          'value': true,
        });

        // Chimes schedule (3 = Every 15 Minutes) + sound (2 = Birds).
        await scrollIntoView(tester, find.text('Schedule'));
        await tester.tap(find.text('Schedule'));
        await tester.pumpAndSettle();
        await tester.tap(find.text('Every 15 Minutes'));
        await tester.pumpAndSettle();
        expect(h.transport.watchSettingCalls.last, {
          'setting': 'CHIMES_SCHEDULE',
          'value': 3,
        });

        await scrollIntoView(tester, find.text('Birds'));
        await tester.tap(find.text('Birds'));
        await tester.pumpAndSettle();
        expect(h.transport.watchSettingCalls.last, {
          'setting': 'CHIMES_SOUND',
          'value': 2,
        });

        // Taptic Time style (3 = Morse Code) + speed slider (0.5..2.0).
        await scrollIntoView(tester, find.text('Morse Code'));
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
        await scrollIntoView(tester, speedSlider);
        expect(find.text('1.0×'), findsOneWidget);
        await tester.drag(speedSlider, const Offset(300, 0));
        await tester.pumpAndSettle();
        final lastCall = h.transport.watchSettingCalls.last;
        expect(lastCall['setting'], 'TAPTIC_TIME_SPEED');
        expect(lastCall['value'] as double, greaterThan(1.0));
        expect(lastCall['value'] as double, lessThanOrEqualTo(2.0));

        // Android Clock Sync coexists below on Android with its section header.
        await scrollIntoView(tester, find.text('Android Clock Sync'));
        expect(find.text('Android Clock Sync'), findsOneWidget);
        await scrollIntoView(tester, find.text('Share with Android Clock'));
        expect(find.text('Share with Android Clock'), findsOneWidget);
        expect(find.text('07:30'), findsOneWidget);
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'ClockSyncScreen on Desktop shows native Watch Clock settings and omits Android-only Clock Sync',
      tags: ['widget'],
      (tester) async {
        debugDefaultTargetPlatformOverride = TargetPlatform.macOS;
        try {
          final h = await pumpWatchSettingsScreen(
            tester,
            const ClockSyncScreen(),
            watchSettings: {'TIME_24_HOUR': watchSettingObs(false, 'BOOLEAN')},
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

          await tapSwitchInRow(tester, '24-hour time');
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
      tags: ['widget'],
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

          // Search index resolves Display/AppView/Clock/General settings, and '24' maps to Clock only.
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
      'Display, App View, Orientation, General, and Clock screens render cleanly in light and dark themes at 320px width',
      tags: ['widget'],
      (tester) async {
        tester.view.physicalSize = const Size(320, 640);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(tester.view.reset);

        final sampleSettings = <String, dynamic>{
          'BRIGHTNESS_LEVEL': watchSettingObs(1, 'INTEGER'),
          'ALWAYS_ON_DISPLAY': watchSettingObs(true, 'BOOLEAN'),
          'TEXT_SIZE': watchSettingObs('UICTContentSizeCategoryL', 'STRING'),
          'APP_VIEW_MODE': watchSettingObs(1, 'INTEGER'),
          'RIGHT_WRIST': watchSettingObs(false, 'BOOLEAN'),
          'INVERT_SCREEN': watchSettingObs(true, 'BOOLEAN'),
          'RETURN_TO_CLOCK': watchSettingObs(-1, 'INTEGER'),
          'TIME_24_HOUR': watchSettingObs(true, 'BOOLEAN'),
          'CHIMES_ENABLED': watchSettingObs(true, 'BOOLEAN'),
          'TAPTIC_TIME_ENABLED': watchSettingObs(true, 'BOOLEAN'),
          'TAPTIC_TIME_SPEED': watchSettingObs(1.5, 'FLOAT'),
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
            await pumpWatchSettingsScreen(
              tester,
              screen,
              watchSettings: sampleSettings,
              theme: theme,
            );
            expect(
              tester.takeException(),
              isNull,
              reason: '${screen.runtimeType} failed under ${theme.brightness}',
            );
          }
        }
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'DisplayBrightnessScreen allows editing when paired offline (connected: false) and shows STORED banner',
      tags: ['widget'],
      (tester) async {
        final h = await pumpWatchSettingsScreen(
          tester,
          const DisplayBrightnessScreen(),
          hasPair: true,
          connected: false,
          nextSetSettingStatus: 'STORED',
          watchSettings: {
            'BRIGHTNESS_LEVEL': watchSettingObs(1, 'INTEGER'),
            'ALWAYS_ON_DISPLAY': watchSettingObs(true, 'BOOLEAN'),
          },
        );

        await tapSwitchInRow(tester, 'Always-On Display');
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
      'DisplayBrightnessScreen disables controls and shows watchSettingUnpairedNotice when hasPair is false',
      tags: ['widget'],
      (tester) async {
        final h = await pumpWatchSettingsScreen(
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
        await tapSwitchInRow(tester, 'Always-On Display');
        await scrollIntoView(tester, find.text('Wake for 70 Seconds'));
        await tester.tap(find.text('Wake for 70 Seconds'));
        await tester.pumpAndSettle();

        expect(h.transport.watchSettingCalls, isEmpty);
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'DisplayBrightnessScreen disables controls and shows featureNotSupported when watchSettings feature is false',
      tags: ['widget'],
      (tester) async {
        final h = await pumpWatchSettingsScreen(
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
            'BRIGHTNESS_LEVEL': watchSettingObs(1, 'INTEGER'),
            'ALWAYS_ON_DISPLAY': watchSettingObs(true, 'BOOLEAN'),
          },
        );

        expect(find.text('Not supported yet'), findsOneWidget);

        final brightnessSlider = find.descendant(
          of: find.byKey(const ValueKey('display_brightness_slider')),
          matching: find.byType(Ios26Slider),
        );
        await tester.drag(brightnessSlider, const Offset(200, 0));
        await tester.pumpAndSettle();
        await tapSwitchInRow(tester, 'Always-On Display');
        await scrollIntoView(tester, find.text('Wake for 70 Seconds'));
        await tester.tap(find.text('Wake for 70 Seconds'));
        await tester.pumpAndSettle();

        expect(h.transport.watchSettingCalls, isEmpty);
        await tester.pumpWidget(const SizedBox());
      },
    );
  });

  group('Android Clock Sync (alarms and timers)', () {
    testWidgets(
      'alarm sharing is opt-in and status reads are scoped to alarms',
      tags: ['widget'],
      (tester) async {
        final h = await _openAndroidClockSync(tester);
        expect(find.text('23:17'), findsOneWidget);
        expect(find.text('Test alarm'), findsOneWidget);
        final shareSwitch = find.byKey(const ValueKey('clock_share_switch'));
        expect(tester.widget<CupertinoSwitch>(shareSwitch).value, isFalse);
        await tester.tap(shareSwitch);
        await tester.pumpAndSettle();
        expect(
          h.transport.calls
              .lastWhere((call) => call.method == 'setClockSync')
              .arguments,
          {'mode': 'alarms', 'value': true},
        );
        expect(
          h.transport.calls
              .lastWhere((call) => call.method == 'getClockSync')
              .arguments,
          {'mode': 'alarms'},
        );
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'timer action uses the rendered pair, epoch and native timer ID',
      tags: ['widget'],
      (tester) async {
        final h = await _openAndroidClockSync(tester);
        await tester.tap(find.text('Timers'));
        await tester.pumpAndSettle();
        await tester.ensureVisible(find.text('Test timer'));
        await tester.pumpAndSettle();
        expect(find.text('1:30'), findsOneWidget);
        await tester.tap(find.text('Test timer'));
        await tester.pumpAndSettle();
        await tester.tap(find.text('Resume'));
        await tester.pumpAndSettle();
        final request = h.transport.calls
            .lastWhere((call) => call.method == 'clockTimerAction')
            .arguments!;
        expect(request['action'], 'resume');
        expect(request['pairId'], _clockPair);
        expect(request['epoch'], _clockEpoch);
        expect(request['timerId'], _clockTimer);
        h.setTimerStatus('CONFIRMING');
        await tester.pump(const Duration(seconds: 3));
        await tester.pumpAndSettle();
        await tester.ensureVisible(find.text('New Watch Timer'));
        await tester.pumpAndSettle();
        await tester.tap(find.text('New Watch Timer'));
        await tester.pumpAndSettle();
        expect(find.byType(CupertinoAlertDialog), findsNothing);
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'missing Android Clock disables the sharing switch while direct Watch alarms work without root',
      tags: ['widget'],
      (tester) async {
        final h = await _openAndroidClockSync(
          tester,
          supported: false,
          rootAvailable: false,
          alarms: [
            {
              'id': _clockAlarm,
              'label': 'Stand up',
              'hour': 8,
              'minute': 15,
              'days': 0x15, // Mon, Wed, Fri
              'enabled': false,
            },
          ],
        );
        expect(
          find.text(
            'Android Clock mirroring requires AOSP Clock. Direct Watch alarms and timers work without it.',
          ),
          findsOneWidget,
        );
        await tester.tap(find.byKey(const ValueKey('clock_share_switch')));
        await tester.pumpAndSettle();
        expect(
          h.transport.calls.where((call) => call.method == 'setClockSync'),
          isEmpty,
        );

        // Watch alarm row renders formatted time + label + repeat summary.
        await scrollIntoView(tester, find.text('08:15'));
        expect(find.text('08:15'), findsOneWidget);
        expect(find.text('Stand up · Mon, Wed, Fri'), findsOneWidget);

        // 1) Toggle alarm switch -> clockAlarmAction(enable).
        final alarmSwitch = find.byKey(
          const ValueKey('clock_alarm_switch_$_clockAlarm'),
        );
        await scrollIntoView(tester, alarmSwitch);
        await tester.tap(alarmSwitch);
        await tester.pumpAndSettle();
        expect(
          h.transport.calls
              .lastWhere((c) => c.method == 'clockAlarmAction')
              .arguments,
          {
            'pairId': _clockPair,
            'epoch': _clockEpoch,
            'action': 'enable',
            'alarmId': _clockAlarm,
          },
        );

        // 2) Tap New Watch Alarm -> select Mon+Wed+Fri + label -> Save -> clockAlarmAction(create).
        final newAlarmTile = find.byKey(const ValueKey('clock_new_alarm_tile'));
        await scrollIntoView(tester, newAlarmTile);
        await tester.tap(newAlarmTile);
        await tester.pumpAndSettle();
        await tester.tap(find.byKey(const ValueKey('alarm_day_0')));
        await tester.tap(find.byKey(const ValueKey('alarm_day_2')));
        await tester.tap(find.byKey(const ValueKey('alarm_day_4')));
        await tester.enterText(
          find.byKey(const ValueKey('alarm_label_field')),
          'Workout',
        );
        await tester.pumpAndSettle();
        await tester.tap(find.widgetWithText(CupertinoDialogAction, 'Save'));
        await tester.pumpAndSettle();
        expect(
          h.transport.calls
              .lastWhere((c) => c.method == 'clockAlarmAction')
              .arguments,
          {
            'pairId': _clockPair,
            'epoch': _clockEpoch,
            'action': 'create',
            'hour': 7,
            'minute': 0,
            'days': 0x15,
            'enabled': true,
            'label': 'Workout',
          },
        );

        // 3) Tap alarm row -> Edit -> Save -> clockAlarmAction(update).
        final alarmRow = find.byKey(
          const ValueKey('clock_alarm_row_$_clockAlarm'),
        );
        await scrollIntoView(tester, alarmRow);
        await tester.tap(find.text('08:15'));
        await tester.pumpAndSettle();
        await tester.tap(find.text('Edit'));
        await tester.pumpAndSettle();
        await tester.enterText(
          find.byKey(const ValueKey('alarm_label_field')),
          'Stand up updated',
        );
        await tester.pumpAndSettle();
        await tester.tap(find.widgetWithText(CupertinoDialogAction, 'Save'));
        await tester.pumpAndSettle();
        expect(
          h.transport.calls
              .lastWhere((c) => c.method == 'clockAlarmAction')
              .arguments,
          {
            'pairId': _clockPair,
            'epoch': _clockEpoch,
            'action': 'update',
            'alarmId': _clockAlarm,
            'hour': 8,
            'minute': 15,
            'days': 0x15,
            'enabled': false,
            'label': 'Stand up updated',
          },
        );

        // 4) Tap alarm row -> Delete -> clockAlarmAction(delete).
        await scrollIntoView(tester, alarmRow);
        await tester.tap(find.text('08:15'));
        await tester.pumpAndSettle();
        await tester.tap(find.text('Delete'));
        await tester.pumpAndSettle();
        expect(
          h.transport.calls
              .lastWhere((c) => c.method == 'clockAlarmAction')
              .arguments,
          {
            'pairId': _clockPair,
            'epoch': _clockEpoch,
            'action': 'delete',
            'alarmId': _clockAlarm,
          },
        );

        await tester.pumpWidget(const SizedBox());
      },
    );

    test(
      'formatAlarmRepeat formats 7-bit Mon..Sun weekday masks cleanly',
      tags: ['unit'],
      () {
        final en = lookupAppLocalizations(const Locale('en'));
        expect(ClockSyncScreen.formatAlarmRepeat(en, 0x00), 'Never');
        expect(ClockSyncScreen.formatAlarmRepeat(en, 0x7F), 'Every day');
        expect(ClockSyncScreen.formatAlarmRepeat(en, 0x1F), 'Weekdays');
        expect(ClockSyncScreen.formatAlarmRepeat(en, 0x60), 'Weekends');
        expect(ClockSyncScreen.formatAlarmRepeat(en, 0x15), 'Mon, Wed, Fri');
      },
    );
  });

  group('Display, Clock, and General settings localization', () {
    test(
      'All 4 shipped locales resolve display, clock, and general watch settings strings',
      tags: ['unit'],
      () {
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
      },
    );
  });
}
