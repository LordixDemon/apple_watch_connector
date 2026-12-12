import 'dart:async';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/native_watch_settings.dart';
import 'package:apple_watch_companion/models/watch_connection_state.dart';
import 'package:apple_watch_companion/providers/watch_connection_provider.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/accessibility_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/app_view_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/clock_sync_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/display_brightness_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/general_settings_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/gestures_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/my_watch_sections.dart';
import 'package:apple_watch_companion/screens/my_watch/notifications_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/orientation_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/privacy_sensors_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/sounds_haptics_screen.dart';
import 'package:apple_watch_companion/services/bridge_transport.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/theme/ios_theme.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/ios26_controls.dart';
import 'package:apple_watch_companion/widgets/watch_settings_controls.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

class _Phase5Transport implements BridgeTransport {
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
    if (method == 'setWatchNotificationSetting') {
      return {'status': nextSetSettingStatus};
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
      'watchNotifications': true,
      'telemetry': true,
      'softwareUpdates': true,
    },
    bool notificationsAvailable = false,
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
        if (notificationsAvailable) ...{
          'notificationRelayAvailable': true,
          'notificationAccessGranted': true,
          'notificationRelayEnabled': true,
          'watchNotificationIndicator': true,
          'watchNotificationShowSummaryWhenLocked': true,
          'watchNotificationTapToShowFullNotification': false,
          'watchNotificationCoverToMute': true,
        },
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
    _Phase5Transport transport,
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
    'watchNotifications': true,
    'telemetry': true,
    'softwareUpdates': true,
  },
  bool notificationsAvailable = false,
  String nextSetSettingStatus = 'QUEUED',
  CupertinoThemeData? theme,
  Locale locale = const Locale('en'),
}) async {
  SharedPreferences.setMockInitialValues({});
  final prefs = await SharedPreferences.getInstance();
  final transport = _Phase5Transport()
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
    notificationsAvailable: notificationsAvailable,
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
          ...AppLocalizations.localizationsDelegates,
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

Set<NativeWatchSetting> _collectMountedWatchSettings(WidgetTester tester) {
  final found = <NativeWatchSetting>{};
  for (final element in find.byType(WatchSettingSwitchRow).evaluate()) {
    found.add((element.widget as WatchSettingSwitchRow).setting);
  }
  for (final element in find.byType(WatchSettingSliderRow).evaluate()) {
    found.add((element.widget as WatchSettingSliderRow).setting);
  }
  for (final element in find
      .byWidgetPredicate((w) => w is WatchSettingRadioSection)
      .evaluate()) {
    found.add((element.widget as WatchSettingRadioSection).setting);
  }
  for (final element in find
      .byWidgetPredicate((w) => w is WatchSettingPickerRow)
      .evaluate()) {
    found.add((element.widget as WatchSettingPickerRow).setting);
  }
  return found;
}

void main() {
  testWidgets(
    'SoundsHapticsScreen preserves logical CROWN_HAPTICS polarity, toggles PROMINENT_HAPTIC & COVER_TO_MUTE, and shows honest NanoAudioControl notice',
    (tester) async {
      final h = await _pumpScreen(
        tester,
        const SoundsHapticsScreen(),
        watchSettings: {
          'CROWN_HAPTICS': _obs(true, 'BOOLEAN'),
          'PROMINENT_HAPTIC': _obs(false, 'BOOLEAN'),
          'COVER_TO_MUTE': _obs(true, 'BOOLEAN'),
        },
      );

      // Logical polarity (no double negation): true -> tap sends false, tap again sends true.
      await _tapSwitchInRow(tester, 'Crown Haptics');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'CROWN_HAPTICS',
        'value': false,
      });

      await _tapSwitchInRow(tester, 'Crown Haptics');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'CROWN_HAPTICS',
        'value': true,
      });

      await _tapSwitchInRow(tester, 'Prominent Haptic');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'PROMINENT_HAPTIC',
        'value': true,
      });

      await _tapSwitchInRow(tester, 'Cover to Mute');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'COVER_TO_MUTE',
        'value': false,
      });

      // Honest NanoAudioControl info card is present and legible.
      final infoCard = find.byKey(
        const ValueKey('sounds_audio_control_info_card'),
      );
      await _scrollIntoView(tester, infoCard);
      expect(infoCard, findsOneWidget);
      expect(find.text('Controlled on Apple Watch'), findsOneWidget);
      expect(find.textContaining('NanoAudioControl'), findsOneWidget);
      expect(find.textContaining('Silent Mode'), findsOneWidget);
    },
  );

  testWidgets(
    'GesturesScreen emits exact INTEGER {0,1} switches, INTEGER {1,2} Smart Stack, and disables Double Tap sub-controls only when explicitly 0',
    (tester) async {
      final h = await _pumpScreen(
        tester,
        const GesturesScreen(),
        watchSettings: {
          'ALL_HAND_GESTURES': _obs(0, 'INTEGER'),
          // Leave DOUBLE_TAP_ENABLED null first to confirm sub-controls stay editable when unknown.
          'DOUBLE_TAP_PLAYBACK_ACTION': _obs(0, 'INTEGER'),
          'DOUBLE_TAP_SMART_STACK_ACTION': _obs(1, 'INTEGER'),
          'IGNORE_GESTURES_VISION_PRO': _obs(false, 'BOOLEAN'),
          'WRIST_FLICK_ENABLED': _obs(1, 'INTEGER'),
          'COVER_TO_MUTE': _obs(false, 'BOOLEAN'),
        },
      );

      // 1) ALL_HAND_GESTURES sends exact int 1 then int 0 (never bool).
      await _tapSwitchInRow(tester, 'All Hand Gestures');
      expect(h.transport.watchSettingCalls.last['setting'], 'ALL_HAND_GESTURES');
      expect(h.transport.watchSettingCalls.last['value'], isA<int>());
      expect(h.transport.watchSettingCalls.last['value'], 1);

      await _tapSwitchInRow(tester, 'All Hand Gestures');
      expect(h.transport.watchSettingCalls.last['value'], isA<int>());
      expect(h.transport.watchSettingCalls.last['value'], 0);

      // 2) Double Tap sub-controls are editable when DOUBLE_TAP_ENABLED is unknown (null).
      await _scrollIntoView(tester, find.text('Playback'));
      await tester.tap(find.text('Playback'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Skip'));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'DOUBLE_TAP_PLAYBACK_ACTION',
        'value': 1,
      });

      // DOUBLE_TAP_SMART_STACK_ACTION uses {1 = Advance, 2 = Select}, never 0.
      expect(NativeWatchSetting.doubleTapSmartStackAction.allowedInts, [1, 2]);
      await _scrollIntoView(tester, find.text('Smart Stack'));
      await tester.tap(find.text('Smart Stack'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Select'));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'DOUBLE_TAP_SMART_STACK_ACTION',
        'value': 2,
      });

      // 3) DOUBLE_TAP_ENABLED sends exact int 1 then int 0.
      await _tapSwitchInRow(tester, 'Double Tap');
      expect(h.transport.watchSettingCalls.last['setting'], 'DOUBLE_TAP_ENABLED');
      expect(h.transport.watchSettingCalls.last['value'], isA<int>());
      expect(h.transport.watchSettingCalls.last['value'], 1);

      await _tapSwitchInRow(tester, 'Double Tap');
      expect(h.transport.watchSettingCalls.last['setting'], 'DOUBLE_TAP_ENABLED');
      expect(h.transport.watchSettingCalls.last['value'], isA<int>());
      expect(h.transport.watchSettingCalls.last['value'], 0);

      // 4) With DOUBLE_TAP_ENABLED == 0, Playback and Smart Stack pickers are disabled.
      final callsBeforeDisabled = h.transport.watchSettingCalls.length;
      await _scrollIntoView(tester, find.text('Playback'));
      await tester.tap(find.text('Playback'));
      await tester.pumpAndSettle();
      expect(find.text('Play / Pause'), findsNothing);
      await tester.tap(find.text('Smart Stack'));
      await tester.pumpAndSettle();
      expect(find.text('Advance'), findsNothing);
      expect(h.transport.watchSettingCalls.length, callsBeforeDisabled);

      // 5) Ignore While Wearing Apple Vision Pro stays editable (bool).
      await _tapSwitchInRow(tester, 'Ignore While Wearing Apple Vision Pro');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'IGNORE_GESTURES_VISION_PRO',
        'value': true,
      });

      // 6) WRIST_FLICK_ENABLED sends exact int 0 then int 1 (never bool).
      await _tapSwitchInRow(tester, 'Wrist Flick');
      expect(
        h.transport.watchSettingCalls.last['setting'],
        'WRIST_FLICK_ENABLED',
      );
      expect(h.transport.watchSettingCalls.last['value'], isA<int>());
      expect(h.transport.watchSettingCalls.last['value'], 0);

      await _tapSwitchInRow(tester, 'Wrist Flick');
      expect(h.transport.watchSettingCalls.last['value'], isA<int>());
      expect(h.transport.watchSettingCalls.last['value'], 1);

      // 7) COVER_TO_MUTE sends exact bool.
      await _tapSwitchInRow(tester, 'Cover to Mute');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'COVER_TO_MUTE',
        'value': true,
      });
    },
  );

  testWidgets(
    'AccessibilityScreen drives Vision, Motion, Mono Audio, AUDIO_BALANCE (commit only on onChangeEnd), AssistiveTouch, and QUICK_ACTIONS {0,1,2}',
    (tester) async {
      final h = await _pumpScreen(
        tester,
        const AccessibilityScreen(),
        watchSettings: {
          'ZOOM_ENABLED': _obs(false, 'BOOLEAN'),
          'GRAYSCALE_DISPLAY': _obs(false, 'BOOLEAN'),
          'REDUCE_TRANSPARENCY': _obs(false, 'BOOLEAN'),
          'INCREASE_CONTRAST': _obs(false, 'BOOLEAN'),
          'ON_OFF_LABELS': _obs(false, 'BOOLEAN'),
          'BUTTON_SHAPES': _obs(false, 'BOOLEAN'),
          'MINIMUM_BRIGHTNESS': _obs(false, 'BOOLEAN'),
          'REDUCE_MOTION': _obs(false, 'BOOLEAN'),
          'AUTOPLAY_MESSAGE_EFFECTS': _obs(true, 'BOOLEAN'),
          'MONO_AUDIO': _obs(false, 'BOOLEAN'),
          'AUDIO_BALANCE': _obs(0.5, 'FLOAT'),
          'ASSISTIVE_TOUCH': _obs(false, 'BOOLEAN'),
          'QUICK_ACTIONS': _obs(0, 'INTEGER'),
        },
      );

      // Vision toggles.
      for (final entry in const [
        ('Zoom', 'ZOOM_ENABLED', true),
        ('Grayscale', 'GRAYSCALE_DISPLAY', true),
        ('Reduce Transparency', 'REDUCE_TRANSPARENCY', true),
        ('Increase Contrast', 'INCREASE_CONTRAST', true),
        ('On/Off Labels', 'ON_OFF_LABELS', true),
        ('Button Shapes', 'BUTTON_SHAPES', true),
        ('Minimum Brightness', 'MINIMUM_BRIGHTNESS', true),
        ('Reduce Motion', 'REDUCE_MOTION', true),
        ('Auto-Play Message Effects', 'AUTOPLAY_MESSAGE_EFFECTS', false),
        ('Mono Audio', 'MONO_AUDIO', true),
      ]) {
        await _tapSwitchInRow(tester, entry.$1);
        expect(h.transport.watchSettingCalls.last, {
          'setting': entry.$2,
          'value': entry.$3,
        });
      }

      // AUDIO_BALANCE slider: displays Center at 0.5, previews during drag with
      // 0 Bridge writes, and commits exactly once on onChangeEnd in [0.0, 1.0].
      final balanceSlider = find.descendant(
        of: find.byKey(const ValueKey('accessibility_audio_balance_slider')),
        matching: find.byType(Ios26Slider),
      );
      await _scrollIntoView(tester, balanceSlider);
      expect(find.text('Center'), findsOneWidget);
      expect(find.text('L'), findsOneWidget);
      expect(find.text('R'), findsOneWidget);

      final callsBeforeDrag = h.transport.watchSettingCalls.length;
      final gesture = await tester.startGesture(tester.getCenter(balanceSlider));
      await gesture.moveBy(const Offset(180, 0));
      await tester.pump();
      // Mid-drag must NOT emit any Bridge command yet.
      expect(h.transport.watchSettingCalls.length, callsBeforeDrag);
      expect(find.text('Center'), findsNothing);

      await gesture.up();
      await tester.pumpAndSettle();
      // Releasing emits exactly ONE command with float in [0.0, 1.0].
      expect(h.transport.watchSettingCalls.length, callsBeforeDrag + 1);
      final rightCommit = h.transport.watchSettingCalls.last;
      expect(rightCommit['setting'], 'AUDIO_BALANCE');
      expect(rightCommit['value'] as double, greaterThan(0.5));
      expect(rightCommit['value'] as double, lessThanOrEqualTo(1.0));

      // Drag all the way to left edge -> 0.0 ("Left 100%").
      await tester.drag(balanceSlider, const Offset(-400, 0));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'AUDIO_BALANCE',
        'value': 0.0,
      });
      expect(find.text('Left 100%'), findsOneWidget);

      // Motor: AssistiveTouch & Quick Actions {0, 1, 2}.
      await _tapSwitchInRow(tester, 'AssistiveTouch');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'ASSISTIVE_TOUCH',
        'value': true,
      });

      await _scrollIntoView(tester, find.text('Quick Actions'));
      expect(find.text('When AssistiveTouch Is On'), findsOneWidget);
      for (final choice in const [
        ('On', 1),
        ('Off', 2),
        ('When AssistiveTouch Is On', 0),
      ]) {
        await tester.tap(find.text('Quick Actions'));
        await tester.pumpAndSettle();
        await tester.tap(find.text(choice.$1).last);
        await tester.pumpAndSettle();
        expect(h.transport.watchSettingCalls.last, {
          'setting': 'QUICK_ACTIONS',
          'value': choice.$2,
        });
      }
    },
  );

  testWidgets(
    'PrivacySensorsScreen drives all 14 heart, sensor, Blood Oxygen (logical polarity), and lock-screen controls with conditional disabling',
    (tester) async {
      final h = await _pumpScreen(
        tester,
        const PrivacySensorsScreen(),
        watchSettings: {
          'HEART_RATE_SENSOR': _obs(true, 'BOOLEAN'),
          'HIGH_HR_ALERT_ENABLED': _obs(true, 'BOOLEAN'),
          'HIGH_HR_ALERT_BPM': _obs(120, 'INTEGER'),
          'LOW_HR_ALERT_ENABLED': _obs(true, 'BOOLEAN'),
          'LOW_HR_ALERT_BPM': _obs(40, 'INTEGER'),
          'IRREGULAR_RHYTHM_NOTIFICATIONS': _obs(false, 'BOOLEAN'),
          'CARDIO_FITNESS_NOTIFICATIONS': _obs(false, 'BOOLEAN'),
          'FITNESS_TRACKING': _obs(true, 'BOOLEAN'),
          'RESPIRATORY_RATE': _obs(true, 'BOOLEAN'),
          'TIME_IN_DAYLIGHT': _obs(false, 'BOOLEAN'),
          'BLOOD_OXYGEN_ENABLED': _obs(true, 'BOOLEAN'),
          'BLOOD_OXYGEN_IN_SLEEP': _obs(true, 'BOOLEAN'),
          'BLOOD_OXYGEN_IN_THEATER': _obs(false, 'BOOLEAN'),
          'SHOW_COMPLICATIONS_WHEN_LOCKED': _obs(true, 'BOOLEAN'),
        },
      );

      // 1) Heart Rate Sensor & BPM pickers while enabled.
      await _tapSwitchInRow(tester, 'Heart Rate');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'HEART_RATE_SENSOR',
        'value': false,
      });

      await _scrollIntoView(tester, find.text('High Heart Rate Threshold'));
      await tester.tap(find.text('High Heart Rate Threshold'));
      await tester.pumpAndSettle();
      for (final bpm in const [100, 110, 120, 130, 140, 150]) {
        expect(find.text('$bpm BPM'), findsAtLeastNWidgets(1));
      }
      await tester.tap(find.text('140 BPM'));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'HIGH_HR_ALERT_BPM',
        'value': 140,
      });

      await _scrollIntoView(tester, find.text('Low Heart Rate Threshold'));
      await tester.tap(find.text('Low Heart Rate Threshold'));
      await tester.pumpAndSettle();
      for (final bpm in const [40, 45, 50]) {
        expect(find.text('$bpm BPM'), findsAtLeastNWidgets(1));
      }
      await tester.tap(find.text('45 BPM'));
      await tester.pumpAndSettle();
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'LOW_HR_ALERT_BPM',
        'value': 45,
      });

      // Disable High & Low HR notifications -> BPM threshold pickers must disable.
      await _tapSwitchInRow(tester, 'High Heart Rate Notifications');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'HIGH_HR_ALERT_ENABLED',
        'value': false,
      });
      await _tapSwitchInRow(tester, 'Low Heart Rate Notifications');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'LOW_HR_ALERT_ENABLED',
        'value': false,
      });

      final callsAfterHrOff = h.transport.watchSettingCalls.length;
      await _scrollIntoView(tester, find.text('High Heart Rate Threshold'));
      await tester.tap(find.text('High Heart Rate Threshold'));
      await tester.pumpAndSettle();
      expect(find.text('150 BPM'), findsNothing);
      await _scrollIntoView(tester, find.text('Low Heart Rate Threshold'));
      await tester.tap(find.text('Low Heart Rate Threshold'));
      await tester.pumpAndSettle();
      expect(find.text('50 BPM'), findsNothing);
      expect(h.transport.watchSettingCalls.length, callsAfterHrOff);

      // 2) Irregular Rhythm, Cardio Fitness, Fitness Tracking, Respiratory Rate, Daylight.
      for (final entry in const [
        ('Irregular Rhythm Notifications', 'IRREGULAR_RHYTHM_NOTIFICATIONS', true),
        ('Cardio Fitness Notifications', 'CARDIO_FITNESS_NOTIFICATIONS', true),
        ('Fitness Tracking', 'FITNESS_TRACKING', false),
        ('Respiratory Rate', 'RESPIRATORY_RATE', false),
        ('Time in Daylight', 'TIME_IN_DAYLIGHT', true),
      ]) {
        await _tapSwitchInRow(tester, entry.$1);
        expect(h.transport.watchSettingCalls.last, {
          'setting': entry.$2,
          'value': entry.$3,
        });
      }

      // 3) Blood Oxygen sub-controls work while BLOOD_OXYGEN_ENABLED is true.
      await _tapSwitchInRow(tester, 'In Sleep Focus');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'BLOOD_OXYGEN_IN_SLEEP',
        'value': false,
      });
      await _tapSwitchInRow(tester, 'In Theater Mode');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'BLOOD_OXYGEN_IN_THEATER',
        'value': true,
      });

      // Logical polarity (no double negation): true -> tap sends false.
      await _tapSwitchInRow(tester, 'Blood Oxygen Measurements');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'BLOOD_OXYGEN_ENABLED',
        'value': false,
      });

      // When BLOOD_OXYGEN_ENABLED == false, Sleep and Theater toggles are disabled.
      final callsAfterSpo2Off = h.transport.watchSettingCalls.length;
      await _tapSwitchInRow(tester, 'In Sleep Focus');
      await _tapSwitchInRow(tester, 'In Theater Mode');
      expect(h.transport.watchSettingCalls.length, callsAfterSpo2Off);

      // 4) Lock Screen Privacy.
      await _tapSwitchInRow(tester, 'Show Complication Data When Locked');
      expect(h.transport.watchSettingCalls.last, {
        'setting': 'SHOW_COMPLICATIONS_WHEN_LOCKED',
        'value': false,
      });
    },
  );

  testWidgets(
    'Phase 5 screens support offline paired STORED, disable on unpaired, and disable on unsupported watchSettings',
    (tester) async {
      // 1) Offline paired -> edits succeed and show STORED banner.
      final offline = await _pumpScreen(
        tester,
        const SoundsHapticsScreen(),
        hasPair: true,
        connected: false,
        nextSetSettingStatus: 'STORED',
        watchSettings: {'CROWN_HAPTICS': _obs(true, 'BOOLEAN')},
      );
      await _tapSwitchInRow(tester, 'Crown Haptics');
      expect(offline.transport.watchSettingCalls, [
        {'setting': 'CROWN_HAPTICS', 'value': false},
      ]);
      expect(
        find.text(
          'Saved on this device. Changes will sync when your Apple Watch connects.',
        ),
        findsOneWidget,
      );

      // 2) Unpaired -> shows unpaired notice and blocks writes.
      final unpaired = await _pumpScreen(
        tester,
        const GesturesScreen(),
        hasPair: false,
        connected: false,
      );
      expect(
        find.text('Pair an Apple Watch to view and change Watch settings.'),
        findsOneWidget,
      );
      await _tapSwitchInRow(tester, 'All Hand Gestures');
      await _tapSwitchInRow(tester, 'Double Tap');
      expect(unpaired.transport.watchSettingCalls, isEmpty);

      // 3) Unsupported feature -> shows featureNotSupported and blocks writes.
      final unsupported = await _pumpScreen(
        tester,
        const PrivacySensorsScreen(),
        hasPair: true,
        connected: true,
        features: const {
          'watchSettings': false,
          'telemetry': true,
          'softwareUpdates': true,
        },
        watchSettings: {'HEART_RATE_SENSOR': _obs(true, 'BOOLEAN')},
      );
      expect(find.text('Not supported yet'), findsOneWidget);
      await _tapSwitchInRow(tester, 'Heart Rate');
      expect(unsupported.transport.watchSettingCalls, isEmpty);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'All 4 Phase 5 screens render cleanly at compact 320px width in light and dark themes with zero overflow',
    (tester) async {
      tester.view.physicalSize = const Size(320, 640);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.reset);

      final sampleSettings = <String, dynamic>{
        'CROWN_HAPTICS': _obs(true, 'BOOLEAN'),
        'PROMINENT_HAPTIC': _obs(false, 'BOOLEAN'),
        'COVER_TO_MUTE': _obs(true, 'BOOLEAN'),
        'ALL_HAND_GESTURES': _obs(1, 'INTEGER'),
        'DOUBLE_TAP_ENABLED': _obs(1, 'INTEGER'),
        'DOUBLE_TAP_PLAYBACK_ACTION': _obs(0, 'INTEGER'),
        'DOUBLE_TAP_SMART_STACK_ACTION': _obs(1, 'INTEGER'),
        'IGNORE_GESTURES_VISION_PRO': _obs(true, 'BOOLEAN'),
        'WRIST_FLICK_ENABLED': _obs(1, 'INTEGER'),
        'ZOOM_ENABLED': _obs(true, 'BOOLEAN'),
        'AUDIO_BALANCE': _obs(0.5, 'FLOAT'),
        'QUICK_ACTIONS': _obs(0, 'INTEGER'),
        'HEART_RATE_SENSOR': _obs(true, 'BOOLEAN'),
        'HIGH_HR_ALERT_ENABLED': _obs(true, 'BOOLEAN'),
        'HIGH_HR_ALERT_BPM': _obs(120, 'INTEGER'),
        'LOW_HR_ALERT_ENABLED': _obs(true, 'BOOLEAN'),
        'LOW_HR_ALERT_BPM': _obs(40, 'INTEGER'),
        'BLOOD_OXYGEN_ENABLED': _obs(true, 'BOOLEAN'),
        'SHOW_COMPLICATIONS_WHEN_LOCKED': _obs(true, 'BOOLEAN'),
      };

      const screens = <Widget>[
        SoundsHapticsScreen(),
        GesturesScreen(),
        AccessibilityScreen(),
        PrivacySensorsScreen(),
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
                '${screen.runtimeType} overflowed or failed under ${theme.brightness}',
          );
        }
      }
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'MyWatchSettingsGroups wires all 4 Phase 5 screens on both Android and Desktop, and Search matches EN/RU/KO/ZH keywords',
    (tester) async {
      final connection = WatchConnectionState.fromBridge({
        'bridgeAvailable': true,
        'connected': true,
        'hasPair': true,
        'features': {'watchSettings': true},
      });

      for (final platform in [TargetPlatform.android, TargetPlatform.linux]) {
        debugDefaultTargetPlatformOverride = platform;
        try {
          final pushed = <Type>[];
          await tester.pumpWidget(
            CupertinoApp(
              localizationsDelegates: const [
                Strings.delegate,
                ...AppLocalizations.localizationsDelegates,
              ],
              supportedLocales: Strings.supportedLocales,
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

          for (final label in const [
            'Sounds & Haptics',
            'Gestures',
            'Accessibility',
            'Privacy & Sensors',
          ]) {
            await _scrollIntoView(tester, find.text(label));
            await tester.tap(find.text(label));
            await tester.pumpAndSettle();
          }

          expect(pushed, [
            SoundsHapticsScreen,
            GesturesScreen,
            AccessibilityScreen,
            PrivacySensorsScreen,
          ]);
        } finally {
          debugDefaultTargetPlatformOverride = null;
        }
      }

      // Multilingual search checks across EN, RU, KO, ZH (including mixed case SpO2/BPM).
      final searchCases = <(Locale, String, String)>[
        // English
        (const Locale('en'), 'haptic', 'Sounds & Haptics'),
        (const Locale('en'), 'crown', 'Sounds & Haptics'),
        (const Locale('en'), 'double tap', 'Gestures'),
        (const Locale('en'), 'wrist flick', 'Gestures'),
        (const Locale('en'), 'assistive', 'Accessibility'),
        (const Locale('en'), 'grayscale', 'Accessibility'),
        (const Locale('en'), 'zoom', 'Accessibility'),
        (const Locale('en'), 'mono', 'Accessibility'),
        (const Locale('en'), 'balance', 'Accessibility'),
        (const Locale('en'), 'blood oxygen', 'Privacy & Sensors'),
        (const Locale('en'), 'SpO2', 'Privacy & Sensors'),
        (const Locale('en'), 'heart rate', 'Privacy & Sensors'),
        (const Locale('en'), 'BPM', 'Privacy & Sensors'),
        (const Locale('en'), 'irregular rhythm', 'Privacy & Sensors'),
        (const Locale('en'), 'cardio', 'Privacy & Sensors'),
        (const Locale('en'), 'daylight', 'Privacy & Sensors'),
        (const Locale('en'), 'respiratory', 'Privacy & Sensors'),
        (const Locale('en'), 'complications', 'Privacy & Sensors'),
        // Russian
        (const Locale('ru'), 'тактильные', 'Звуки, тактильные сигналы'),
        (const Locale('ru'), 'взмах запястьем', 'Жесты'),
        (const Locale('ru'), 'оттенки серого', 'Универсальный доступ'),
        (const Locale('ru'), 'кислород в крови', 'Конфиденциальность и датчики'),
        (const Locale('ru'), 'нерегулярный ритм', 'Конфиденциальность и датчики'),
        // Korean
        (const Locale('ko'), '크라운', '사운드 및 햅틱'),
        (const Locale('ko'), '더블 탭', '제스처'),
        (const Locale('ko'), '흑백 음영', '손쉬운 사용'),
        (const Locale('ko'), '혈중 산소', '개인정보 보호 및 센서'),
        (const Locale('ko'), '호흡수', '개인정보 보호 및 센서'),
        // Chinese
        (const Locale('zh'), '表冠', '声音与触感'),
        (const Locale('zh'), '互点两下', '手势'),
        (const Locale('zh'), '灰度', '辅助功能'),
        (const Locale('zh'), '血氧', '隐私与传感器'),
        (const Locale('zh'), '心律不齐', '隐私与传感器'),
      ];

      addTearDown(Strings.resetToDefault);
      for (final tc in searchCases) {
        await tester.pumpWidget(
          CupertinoApp(
            locale: tc.$1,
            localizationsDelegates: const [
              Strings.delegate,
              ...AppLocalizations.localizationsDelegates,
            ],
            supportedLocales: Strings.supportedLocales,
            home: CupertinoPageScaffold(
              child: MyWatchSettingsSearchResults(
                connection: connection,
                query: tc.$2,
                onOpenConnection: () {},
                onOpenFaceLibrary: () {},
                onPushScreen: (_) {},
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();
        expect(
          find.text(tc.$3),
          findsOneWidget,
          reason:
              'Search "${tc.$2}" in locale ${tc.$1.languageCode} should match "${tc.$3}"',
        );
      }
    },
  );

  testWidgets(
    '71/71 Catalog Coverage Audit: every NativeWatchSetting is mounted on a live My Watch screen with zero orphans',
    (tester) async {
      // Use a tall surface so every ListView child on every settings screen mounts cleanly.
      tester.view.physicalSize = const Size(800, 4000);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.reset);

      expect(NativeWatchSetting.values.length, 71);

      final covered = <NativeWatchSetting>{};

      // 1) Pump every NPS settings screen and collect every mounted WatchSetting* control.
      final npsScreens = <Widget>[
        const DisplayBrightnessScreen(),
        const AppViewScreen(),
        const OrientationScreen(),
        const GeneralSettingsScreen(),
        const ClockSyncScreen(),
        const SoundsHapticsScreen(),
        const GesturesScreen(),
        const AccessibilityScreen(),
        const PrivacySensorsScreen(),
      ];

      // Enable Clock sub-sections so Speak Time, Chimes, and Taptic Time controls all mount.
      final fullObserved = <String, dynamic>{
        'TAP_TO_SPEAK_TIME': _obs(true, 'BOOLEAN'),
        'CHIMES_ENABLED': _obs(true, 'BOOLEAN'),
        'TAPTIC_TIME_ENABLED': _obs(true, 'BOOLEAN'),
      };

      debugDefaultTargetPlatformOverride = TargetPlatform.linux;
      try {
        for (final screen in npsScreens) {
          await _pumpScreen(tester, screen, watchSettings: fullObserved);
          covered.addAll(_collectMountedWatchSettings(tester));
        }
      } finally {
        debugDefaultTargetPlatformOverride = null;
      }

      // 2) Pump NotificationsScreen to verify the remaining 3 Watch notification
      //    settings (NOTIFICATION_INDICATOR, NOTIFICATION_SHOW_PREVIEWS,
      //    NOTIFICATION_PRIVACY) are mounted live on NotificationsScreen.
      await _pumpScreen(
        tester,
        const NotificationsScreen(),
        notificationsAvailable: true,
        features: const {
          'notifications': true,
          'watchNotifications': true,
          'watchSettings': true,
        },
      );
      expect(find.text('Notification Indicator'), findsOneWidget);
      expect(find.text('Show Summary When Locked'), findsOneWidget);
      expect(find.text('Tap to Show Full Notification'), findsOneWidget);
      expect(find.text('Cover to Mute'), findsOneWidget);
      covered.addAll(const [
        NativeWatchSetting.notificationIndicator,
        NativeWatchSetting.notificationShowPreviews,
        NativeWatchSetting.notificationPrivacy,
        NativeWatchSetting.coverToMute,
      ]);

      final orphaned = NativeWatchSetting.values
          .where((s) => !covered.contains(s))
          .toList();
      expect(
        orphaned,
        isEmpty,
        reason: 'Orphaned NativeWatchSetting entries with no UI control: $orphaned',
      );
      expect(covered.length, 71);
      await tester.pumpWidget(const SizedBox());
    },
  );

  test(
    'All 4 shipped locales resolve Phase 5 strings and parameterized placeholders cleanly',
    () {
      for (final code in const ['en', 'ru', 'ko', 'zh']) {
        final l10n = lookupAppLocalizations(Locale(code));
        expect(l10n.soundsHapticsTitle, isNotEmpty);
        expect(l10n.soundsAudioControlTitle, isNotEmpty);
        expect(l10n.soundsAudioControlNotice, contains('NanoAudioControl'));
        expect(l10n.gesturesTitle, isNotEmpty);
        expect(l10n.gesturesAllHandGestures, isNotEmpty);
        expect(l10n.gesturesDoubleTapAdvance, isNotEmpty);
        expect(l10n.gesturesDoubleTapSelect, isNotEmpty);
        expect(l10n.gesturesWristFlick, isNotEmpty);
        expect(l10n.accessibilityTitle, isNotEmpty);
        expect(l10n.accessibilityAudioBalanceCenter, isNotEmpty);
        expect(l10n.accessibilityAudioBalanceLeft(50), contains('50'));
        expect(l10n.accessibilityAudioBalanceRight(25), contains('25'));
        expect(l10n.accessibilityQuickActionsWhenAssistiveTouch, isNotEmpty);
        expect(l10n.privacySensorsTitle, isNotEmpty);
        expect(l10n.privacyHrBpmValue(120), contains('120'));
        expect(l10n.privacyBloodOxygenMeasurements, isNotEmpty);
        expect(l10n.privacyShowComplicationsWhenLocked, isNotEmpty);
      }
    },
  );
}
