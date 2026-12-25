import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/models/native_watch_settings.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/services/rust/rust_bridge_transport.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/widgets/native_watch_settings_panel.dart';
import '../support/channel_mocks.dart';
import '../support/fake_core_api.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  Map<String, dynamic> report() => {
    'connected': true,
    'bridgeAvailable': true,
    'watchSetting_RIGHT_WRIST': false,
    'watchSetting_RIGHT_WRIST_observedAt': 1000,
  };

  group('NativeWatchSettings catalog, parsing, and bridge transport', () {
    test(
      'Unknown, false, malformed, offline persisted, and unpaired settings remain distinct',
      tags: ['unit'],
      () {
        expect(NativeWatchSettings.fromBridge({}).values, isEmpty);
        final state = NativeWatchSettings.fromBridge(report());
        expect(state.values[NativeWatchSetting.rightWrist]?.value, isFalse);
        expect(state.boolOf(NativeWatchSetting.rightWrist), isFalse);
        expect(state.values[NativeWatchSetting.invertScreen], isNull);
        // Temporarily offline while paired keeps persisted Watch settings.
        final offline = NativeWatchSettings.fromBridge({
          ...report(),
          'connected': false,
          'hasPair': true,
        });
        expect(offline.connected, isFalse);
        expect(offline.boolOf(NativeWatchSetting.rightWrist), isFalse);
        // Explicitly unpaired clears persisted settings.
        expect(
          NativeWatchSettings.fromBridge({
            ...report(),
            'connected': false,
            'hasPair': false,
          }).values,
          isEmpty,
        );
        expect(
          NativeWatchSettings.fromBridge({
            ...report(),
            'bridgeAvailable': false,
          }).values,
          isEmpty,
        );
        expect(
          NativeWatchSettings.fromBridge({
            ...report(),
            'watchSetting_RIGHT_WRIST': 'false',
          }).values,
          isEmpty,
        );
        expect(
          NativeWatchSettings.fromBridge({
            ...report(),
            'watchSetting_RIGHT_WRIST_observedAt': -1,
          }).values,
          isEmpty,
        );
      },
    );

    test(
      'Typed setting sends one boolean command and QUEUED never changes observations',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final received = <MethodCall>[];
        mockBridgeChannel((call) async {
          received.add(call);
          return {'status': 'QUEUED'};
        });
        events.add({'type': 'connection', 'data': report()});
        await Future<void>.delayed(Duration.zero);
        expect(
          await bridge.setWatchSetting(NativeWatchSetting.rightWrist, true),
          'QUEUED',
        );
        expect(received.single.method, 'setWatchSetting');
        expect(received.single.arguments, {
          'setting': 'RIGHT_WRIST',
          'value': true,
        });
        expect(
          bridge.nativeSettings.values[NativeWatchSetting.rightWrist]?.value,
          isFalse,
        );
        events.add({
          'type': 'connection',
          'data': {'connected': false},
        });
        await Future<void>.delayed(Duration.zero);
        expect(bridge.nativeSettings.values, isEmpty);
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'NativeWatchSetting catalog matches all 72 WatchSettingsCodec settings and strict validators',
      tags: ['unit'],
      () {
        expect(NativeWatchSetting.values.length, 72);
        final wireNames = NativeWatchSetting.values
            .map((s) => s.wireName)
            .toSet();
        expect(wireNames.length, 72);

        const expectedWireNames = <String>{
          'RIGHT_WRIST',
          'INVERT_SCREEN',
          'TIME_24_HOUR',
          'NOTIFICATION_INDICATOR',
          'NOTIFICATION_SHOW_PREVIEWS',
          'NOTIFICATION_PRIVACY',
          'COVER_TO_MUTE',
          'BRIGHTNESS_LEVEL',
          'ALWAYS_ON_DISPLAY',
          'ALWAYS_ON_HIDE_COMPLICATIONS',
          'WAKE_ON_WRIST_RAISE',
          'WAKE_ON_CROWN_UP',
          'WAKE_DURATION',
          'TEXT_SIZE',
          'BOLD_TEXT',
          'APP_VIEW_MODE',
          'APP_SWITCHER_MODE',
          'RETURN_TO_CLOCK',
          'AUTO_LAUNCH_AUDIO_APPS',
          'AUTO_LAUNCH_PHONE',
          'NIGHTSTAND_MODE',
          'ENABLE_SCREENSHOTS',
          'BACKGROUND_APP_REFRESH',
          'HANDOFF_ENABLED',
          'MIRROR_DND',
          'WORKOUT_DND',
          'TEMPERATURE_UNIT',
          'MEASUREMENT_SYSTEM',
          'TAP_TO_SPEAK_TIME',
          'TAP_TO_SPEAK_TIME_AVAILABILITY',
          'SPEAK_TIME_CHARACTER_VOICE',
          'CHIMES_ENABLED',
          'CHIMES_SCHEDULE',
          'CHIMES_SOUND',
          'TAPTIC_TIME_ENABLED',
          'TAPTIC_TIME_STYLE',
          'TAPTIC_TIME_SPEED',
          'CROWN_HAPTICS',
          'PROMINENT_HAPTIC',
          'ALL_HAND_GESTURES',
          'DOUBLE_TAP_ENABLED',
          'DOUBLE_TAP_PLAYBACK_ACTION',
          'DOUBLE_TAP_SMART_STACK_ACTION',
          'IGNORE_GESTURES_VISION_PRO',
          'WRIST_FLICK_ENABLED',
          'ASSISTIVE_TOUCH',
          'QUICK_ACTIONS',
          'REDUCE_MOTION',
          'AUTOPLAY_MESSAGE_EFFECTS',
          'REDUCE_TRANSPARENCY',
          'INCREASE_CONTRAST',
          'ON_OFF_LABELS',
          'BUTTON_SHAPES',
          'GRAYSCALE_DISPLAY',
          'MONO_AUDIO',
          'AUDIO_BALANCE',
          'ZOOM_ENABLED',
          'MINIMUM_BRIGHTNESS',
          'HEART_RATE_SENSOR',
          'FITNESS_TRACKING',
          'RESPIRATORY_RATE',
          'TIME_IN_DAYLIGHT',
          'HIGH_HR_ALERT_ENABLED',
          'HIGH_HR_ALERT_BPM',
          'LOW_HR_ALERT_ENABLED',
          'LOW_HR_ALERT_BPM',
          'IRREGULAR_RHYTHM_NOTIFICATIONS',
          'CARDIO_FITNESS_NOTIFICATIONS',
          'BLOOD_OXYGEN_ENABLED',
          'BLOOD_OXYGEN_IN_SLEEP',
          'BLOOD_OXYGEN_IN_THEATER',
          'SHOW_COMPLICATIONS_WHEN_LOCKED',
        };
        expect(wireNames, expectedWireNames);
        for (final setting in NativeWatchSetting.values) {
          expect(NativeWatchSetting.fromWireName(setting.wireName), setting);
        }
        expect(NativeWatchSetting.fromWireName('SILENT_MODE'), isNull);
        expect(NativeWatchSetting.fromWireName(null), isNull);

        // One-way GlobalPreferences settings vs two-way settings.
        expect(NativeWatchSetting.time24Hour.twoWay, isFalse);
        expect(NativeWatchSetting.temperatureUnit.twoWay, isFalse);
        expect(NativeWatchSetting.measurementSystem.twoWay, isFalse);
        expect(NativeWatchSetting.values.where((s) => !s.twoWay).length, 3);

        // Boolean validation.
        expect(NativeWatchSetting.wakeOnWristRaise.isValidValue(true), isTrue);
        expect(NativeWatchSetting.wakeOnWristRaise.isValidValue(false), isTrue);
        expect(NativeWatchSetting.wakeOnWristRaise.isValidValue(1), isFalse);
        expect(
          NativeWatchSetting.wakeOnWristRaise.isValidValue('true'),
          isFalse,
        );

        // Signed negative & discrete integer allowlists.
        for (final ok in [-1, 5, 120, 3600]) {
          expect(NativeWatchSetting.returnToClock.normalizeValue(ok), ok);
        }
        for (final bad in [0, -2, 60, 5.0, '-1', true]) {
          expect(NativeWatchSetting.returnToClock.isValidValue(bad), isFalse);
        }

        expect(
          NativeWatchSetting.doubleTapSmartStackAction.isValidValue(1),
          isTrue,
        );
        expect(
          NativeWatchSetting.doubleTapSmartStackAction.isValidValue(2),
          isTrue,
        );
        expect(
          NativeWatchSetting.doubleTapSmartStackAction.isValidValue(0),
          isFalse,
        );
        expect(
          NativeWatchSetting.doubleTapSmartStackAction.isValidValue(3),
          isFalse,
        );

        expect(NativeWatchSetting.appSwitcherMode.twoWay, isTrue);
        expect(NativeWatchSetting.appSwitcherMode.isValidValue(0), isTrue);
        expect(NativeWatchSetting.appSwitcherMode.isValidValue(1), isTrue);
        expect(NativeWatchSetting.appSwitcherMode.isValidValue(2), isFalse);
        expect(NativeWatchSetting.appSwitcherMode.isValidValue(-1), isFalse);

        for (final ok in [100, 110, 120, 130, 140, 150]) {
          expect(NativeWatchSetting.highHrAlertBpm.isValidValue(ok), isTrue);
        }
        for (final bad in [90, 105, 160]) {
          expect(NativeWatchSetting.highHrAlertBpm.isValidValue(bad), isFalse);
        }

        for (final ok in [40, 45, 50]) {
          expect(NativeWatchSetting.lowHrAlertBpm.isValidValue(ok), isTrue);
        }
        for (final bad in [35, 42, 55]) {
          expect(NativeWatchSetting.lowHrAlertBpm.isValidValue(bad), isFalse);
        }

        // Float ranges + float32 canonicalization + -0.0 -> +0.0.
        expect(NativeWatchSetting.tapticTimeSpeed.normalizeValue(0.5), 0.5);
        expect(NativeWatchSetting.tapticTimeSpeed.normalizeValue(1), 1.0);
        expect(NativeWatchSetting.tapticTimeSpeed.normalizeValue(1.25), 1.25);
        expect(NativeWatchSetting.tapticTimeSpeed.normalizeValue(2.0), 2.0);
        for (final bad in [
          0.49,
          2.01,
          double.nan,
          double.infinity,
          double.negativeInfinity,
          '1.0',
          true,
        ]) {
          expect(NativeWatchSetting.tapticTimeSpeed.isValidValue(bad), isFalse);
        }

        final zeroBalance =
            NativeWatchSetting.audioBalance.normalizeValue(-0.0) as double;
        expect(zeroBalance, 0.0);
        expect(zeroBalance.isNegative, isFalse);
        expect(NativeWatchSetting.audioBalance.normalizeValue(0.5), 0.5);
        expect(NativeWatchSetting.audioBalance.normalizeValue(1), 1.0);
        expect(NativeWatchSetting.audioBalance.isValidValue(-0.01), isFalse);
        expect(NativeWatchSetting.audioBalance.isValidValue(1.01), isFalse);

        // TEXT_SIZE has 9 exact values (no UICTContentSizeCategoryM).
        expect(NativeWatchSetting.textSize.allowedStrings!.length, 9);
        for (final size in NativeWatchSetting.textSize.allowedStrings!) {
          expect(NativeWatchSetting.textSize.isValidValue(size), isTrue);
        }
        expect(
          NativeWatchSetting.textSize.isValidValue('UICTContentSizeCategoryM'),
          isFalse,
        );
        expect(NativeWatchSetting.textSize.isValidValue(''), isFalse);

        expect(
          NativeWatchSetting.temperatureUnit.isValidValue('Celsius'),
          isTrue,
        );
        expect(
          NativeWatchSetting.temperatureUnit.isValidValue('Fahrenheit'),
          isTrue,
        );
        expect(
          NativeWatchSetting.temperatureUnit.isValidValue('Kelvin'),
          isFalse,
        );

        for (final system in ['Metric', 'US', 'UK']) {
          expect(
            NativeWatchSetting.measurementSystem.isValidValue(system),
            isTrue,
          );
        }
        expect(
          NativeWatchSetting.measurementSystem.isValidValue('Imperial'),
          isFalse,
        );
      },
    );

    test(
      'NativeWatchSettings.fromBridge parses nested watchSettings, tombstones, flat fallback, and corrupt payloads',
      tags: ['unit'],
      () {
        final parsed = NativeWatchSettings.fromBridge({
          'bridgeAvailable': true,
          'connected': false,
          'hasPair': true,
          'watchSettings': {
            'BRIGHTNESS_LEVEL': {
              'value': 2,
              'valueType': 'INTEGER',
              'origin': 'watch',
              'observedAtMs': 1750000001000,
              'sourceTimestamp': 771692801.5,
            },
            'RETURN_TO_CLOCK': {
              'value': -1,
              'valueType': 'INTEGER',
              'origin': 'phone',
              'phoneWriteMs': 1750000002000,
            },
            'TAPTIC_TIME_SPEED': {
              'value': 1.25,
              'valueType': 'FLOAT',
              'origin': 'watch',
              'observedAtMs': 1750000003000,
            },
            'TEXT_SIZE': {
              'value': 'UICTContentSizeCategoryAccessibilityL',
              'valueType': 'STRING',
              'origin': 'watch',
              'observedAtMs': 1750000004000,
            },
            // Tombstone omits value and blocks stale flat fallback.
            'COVER_TO_MUTE': {
              'valueType': 'BOOLEAN',
              'origin': 'watch',
              'observedAtMs': 1750000005000,
              'sourceTimestamp': 771692805.0,
            },
            // Corrupt entries are dropped fail-closed.
            'DOUBLE_TAP_SMART_STACK_ACTION': {
              'value': 0,
              'valueType': 'INTEGER',
              'origin': 'watch',
              'observedAtMs': 1750000006000,
            },
            'WAKE_DURATION': {
              'value': 70,
              'valueType': 'BOOLEAN',
              'origin': 'watch',
              'observedAtMs': 1750000007000,
            },
            'UNKNOWN_SETTING': {
              'value': true,
              'valueType': 'BOOLEAN',
              'origin': 'watch',
              'observedAtMs': 1750000008000,
            },
          },
          // Flat fallback for setting absent from nested map.
          'watchSetting_APP_VIEW_MODE': 2,
          'watchSetting_APP_VIEW_MODE_observedAt': 1750000009000,
          // Stale flat key must not override nested tombstone.
          'watchSetting_COVER_TO_MUTE': true,
          'watchSetting_COVER_TO_MUTE_observedAt': 1750000001000,
        });

        expect(parsed.connected, isFalse);
        expect(parsed.intOf(NativeWatchSetting.brightnessLevel), 2);
        expect(
          parsed.observationOf(NativeWatchSetting.brightnessLevel)?.origin,
          NativeWatchSettingOrigin.watch,
        );
        expect(
          parsed
              .observationOf(NativeWatchSetting.brightnessLevel)
              ?.sourceTimestamp,
          771692801.5,
        );
        expect(parsed.intOf(NativeWatchSetting.returnToClock), -1);
        expect(
          parsed.observationOf(NativeWatchSetting.returnToClock)?.origin,
          NativeWatchSettingOrigin.phone,
        );
        expect(
          parsed.observationOf(NativeWatchSetting.returnToClock)?.phoneWriteMs,
          1750000002000,
        );
        expect(parsed.doubleOf(NativeWatchSetting.tapticTimeSpeed), 1.25);
        expect(
          parsed.stringOf(NativeWatchSetting.textSize),
          'UICTContentSizeCategoryAccessibilityL',
        );
        expect(parsed.intOf(NativeWatchSetting.appViewMode), 2);

        // Tombstone preserved with null value and provenance.
        final tomb = parsed.observationOf(NativeWatchSetting.coverToMute);
        expect(tomb, isNotNull);
        expect(tomb!.isTombstone, isTrue);
        expect(tomb.value, isNull);
        expect(tomb.boolValue, isNull);
        expect(tomb.origin, NativeWatchSettingOrigin.watch);
        expect(tomb.observedAtMs, 1750000005000);
        expect(parsed.hasValue(NativeWatchSetting.coverToMute), isFalse);

        // Corrupt nested entries rejected fail-closed.
        expect(
          parsed.observationOf(NativeWatchSetting.doubleTapSmartStackAction),
          isNull,
        );
        expect(parsed.observationOf(NativeWatchSetting.wakeDuration), isNull);

        // Nested and flat observedAt agree when origin == phone (phoneWriteMs takes precedence
        // over an older watch observedAtMs), and watch origin prefers observedAtMs.
        const priorWatchMs = 1750000001000;
        const newerPhoneMs = 1750000005000;
        const newerWatchMs = 1750000009000;
        final nestedPhone = NativeWatchSettings.fromBridge({
          'bridgeAvailable': true,
          'connected': false,
          'hasPair': true,
          'watchSettings': {
            'BRIGHTNESS_LEVEL': {
              'value': 2,
              'valueType': 'INTEGER',
              'origin': 'phone',
              'observedAtMs': priorWatchMs,
              'phoneWriteMs': newerPhoneMs,
            },
            'WAKE_DURATION': {
              'value': 70,
              'valueType': 'INTEGER',
              'origin': 'watch',
              'observedAtMs': newerWatchMs,
              'phoneWriteMs': newerPhoneMs,
            },
          },
        });
        final flatPhone = NativeWatchSettings.fromBridge({
          'bridgeAvailable': true,
          'connected': false,
          'hasPair': true,
          'watchSetting_BRIGHTNESS_LEVEL': 2,
          'watchSetting_BRIGHTNESS_LEVEL_observedAt': newerPhoneMs,
        });
        expect(
          nestedPhone
              .observationOf(NativeWatchSetting.brightnessLevel)
              ?.observedAt,
          DateTime.fromMillisecondsSinceEpoch(newerPhoneMs),
        );
        expect(
          nestedPhone
              .observationOf(NativeWatchSetting.brightnessLevel)
              ?.observedAt,
          flatPhone
              .observationOf(NativeWatchSetting.brightnessLevel)
              ?.observedAt,
        );
        expect(
          nestedPhone
              .observationOf(NativeWatchSetting.wakeDuration)
              ?.observedAt,
          DateTime.fromMillisecondsSinceEpoch(newerWatchMs),
        );
      },
    );

    test(
      'BridgeCommands & WatchProvider support typed setWatchSetting (QUEUED, STORED, fail-closed REJECTED)',
      tags: ['unit'],
      () async {
        SharedPreferences.setMockInitialValues({});
        final storage = SettingsStorage(await SharedPreferences.getInstance());
        final events = StreamController<dynamic>.broadcast();
        final bridge = WatchBridgeService(events: events.stream);
        final provider = WatchProvider(storage: storage, bridge: bridge);
        addTearDown(() async {
          provider.dispose();
          bridge.dispose();
          await events.close();
        });

        final received = <MethodCall>[];
        var nextStatus = 'QUEUED';
        mockBridgeChannel((call) async {
          received.add(call);
          if (nextStatus == 'INVALID_ARGUMENT') {
            throw PlatformException(code: 'INVALID_ARGUMENT');
          }
          return {'status': nextStatus};
        });

        events.add({
          'type': 'connection',
          'data': {
            'connected': true,
            'bridgeAvailable': true,
            'hasPair': true,
            'features': {'watchSettings': true},
          },
        });
        await Future<void>.delayed(Duration.zero);

        // Typed int (-1), float, string, bool succeed with QUEUED.
        expect(
          await provider.setWatchSetting(NativeWatchSetting.returnToClock, -1),
          'QUEUED',
        );
        expect(received.last.arguments, {
          'setting': 'RETURN_TO_CLOCK',
          'value': -1,
        });

        expect(
          await provider.setWatchSetting(
            NativeWatchSetting.tapticTimeSpeed,
            1.25,
          ),
          'QUEUED',
        );
        expect(received.last.arguments, {
          'setting': 'TAPTIC_TIME_SPEED',
          'value': 1.25,
        });

        expect(
          await provider.setWatchSetting(
            NativeWatchSetting.textSize,
            'UICTContentSizeCategoryXXL',
          ),
          'QUEUED',
        );
        expect(received.last.arguments, {
          'setting': 'TEXT_SIZE',
          'value': 'UICTContentSizeCategoryXXL',
        });

        // Offline persisted status STORED is propagated cleanly.
        nextStatus = 'STORED';
        expect(
          await provider.setWatchSetting(NativeWatchSetting.brightnessLevel, 2),
          'STORED',
        );

        // Invalid values fail closed before touching the platform channel.
        final countBeforeInvalid = received.length;
        expect(
          await provider.setWatchSetting(
            NativeWatchSetting.doubleTapSmartStackAction,
            0,
          ),
          'REJECTED',
        );
        expect(
          await provider.setWatchSetting(
            NativeWatchSetting.textSize,
            'UICTContentSizeCategoryM',
          ),
          'REJECTED',
        );
        expect(
          await provider.setWatchSetting(
            NativeWatchSetting.tapticTimeSpeed,
            2.5,
          ),
          'REJECTED',
        );
        expect(
          await provider.setWatchSetting(NativeWatchSetting.rightWrist, 1),
          'REJECTED',
        );
        expect(received.length, countBeforeInvalid);

        // PlatformException(INVALID_ARGUMENT) maps cleanly to REJECTED.
        nextStatus = 'INVALID_ARGUMENT';
        expect(
          await provider.setWatchSetting(NativeWatchSetting.boldText, true),
          'REJECTED',
        );
      },
    );

    test(
      'RustBridgeTransport projects nested watchSettings, dynamic flat keys, and typed online/offline setWatchSetting',
      tags: ['unit'],
      () async {
        const pairId = '11111111-1111-4111-8111-111111111111';
        final api = FakeCoreApi(
          initialState: {
            'apiVersion': 1,
            'phase': 'IDLE',
            'watchReady': false,
            'pairId': pairId,
            'operationalEligible': true,
            'activationConfirmed': true,
            'capabilities': {
              'platform': 'linux',
              'operationalIds': true,
              'features': {'watchSettings': true},
            },
            'watchSettings': {
              'RETURN_TO_CLOCK': {
                'value': -1,
                'valueType': 'INTEGER',
                'origin': 'phone',
                'phoneWriteMs': 1750000001000,
              },
              'TEXT_SIZE': {
                'value': 'UICTContentSizeCategoryXL',
                'valueType': 'STRING',
                'origin': 'watch',
                'observedAtMs': 1750000002000,
              },
              'COVER_TO_MUTE': {
                'value': false,
                'valueType': 'BOOLEAN',
                'origin': 'watch',
                'observedAtMs': 1750000003000,
              },
            },
            'watchSetting_HIGH_HR_ALERT_BPM': 130,
            'watchSetting_HIGH_HR_ALERT_BPM_observedAt': 1750000004000,
          },
        );
        api.onCommand = (request) {
          if (request['method'] == 'setWatchSetting') {
            return {
              'status': api.state['watchReady'] == true ? 'QUEUED' : 'STORED',
            };
          }
          return null;
        };

        final transport = RustBridgeTransport(api, pollInterval: null);
        final bridge = WatchBridgeService(transport: transport);
        addTearDown(bridge.dispose);

        transport.refresh();
        await Future<void>.delayed(Duration.zero);

        // Offline persisted settings are projected dynamically across nested + flat + legacy keys.
        expect(bridge.nativeSettings.connected, isFalse);
        expect(
          bridge.nativeSettings.intOf(NativeWatchSetting.returnToClock),
          -1,
        );
        expect(
          bridge.nativeSettings.stringOf(NativeWatchSetting.textSize),
          'UICTContentSizeCategoryXL',
        );
        expect(
          bridge.nativeSettings.intOf(NativeWatchSetting.highHrAlertBpm),
          130,
        );
        expect(bridge.notifications.watchPreferences.coverToMute, isFalse);

        // Offline paired setWatchSetting reaches Rust CoreApi and returns STORED.
        expect(
          await bridge.setWatchSetting(NativeWatchSetting.audioBalance, 0.5),
          'STORED',
        );
        expect(api.commands.last, {
          'method': 'setWatchSetting',
          'setting': 'AUDIO_BALANCE',
          'value': 0.5,
        });

        // Offline paired setNotificationRelay(mode: 'watchNotificationSetting') persists
        // identically via setWatchSetting and returns STORED.
        expect(
          await transport.invoke('setNotificationRelay', {
            'mode': 'watchNotificationSetting',
            'setting': 'coverToMute',
            'enabled': true,
          }),
          {'status': 'STORED'},
        );
        expect(api.commands.last, {
          'method': 'setWatchSetting',
          'setting': 'COVER_TO_MUTE',
          'value': true,
        });

        // Invalid values fail closed before hitting CoreApi.
        final countBeforeBad = api.commands.length;
        expect(
          await transport.invoke('setWatchSetting', {
            'setting': 'DOUBLE_TAP_SMART_STACK_ACTION',
            'value': 0,
          }),
          {'status': 'REJECTED'},
        );
        expect(api.commands.length, countBeforeBad);

        // Online setWatchSetting returns QUEUED.
        api.state['phase'] = 'OPERATIONAL';
        api.state['watchReady'] = true;
        transport.refresh();
        await Future<void>.delayed(Duration.zero);
        expect(
          await bridge.setWatchSetting(
            NativeWatchSetting.measurementSystem,
            'UK',
          ),
          'QUEUED',
        );
        expect(api.commands.last, {
          'method': 'setWatchSetting',
          'setting': 'MEASUREMENT_SYSTEM',
          'value': 'UK',
        });

        // Unpaired offline backend rejects both setWatchSetting and watchNotificationSetting.
        api.state['phase'] = 'IDLE';
        api.state['watchReady'] = false;
        api.state['pairId'] = null;
        transport.refresh();
        await Future<void>.delayed(Duration.zero);
        final countBeforeUnpaired = api.commands.length;
        expect(
          await bridge.setWatchSetting(NativeWatchSetting.boldText, true),
          'UNAVAILABLE',
        );
        expect(
          await transport.invoke('setNotificationRelay', {
            'mode': 'watchNotificationSetting',
            'setting': 'coverToMute',
            'enabled': false,
          }),
          {'status': 'UNAVAILABLE'},
        );
        expect(api.commands.length, countBeforeUnpaired);
      },
    );
  });

  group('NativeWatchSettingsPanel UI', () {
    testWidgets(
      'Unknown settings show no invented switch and queue receipt clears on newer observation',
      tags: ['widget'],
      (tester) async {
        var settings = NativeWatchSettings.fromBridge(report());
        final calls = <String>[];
        Widget panel() => CupertinoApp(
          home: CupertinoPageScaffold(
            child: NativeWatchSettingsPanel(
              settings: settings,
              onChange: (key, value) async {
                calls.add('${key.wireName}:$value');
                return 'QUEUED';
              },
            ),
          ),
        );
        await tester.pumpWidget(panel());
        expect(find.text("Not received"), findsNWidgets(2));
        // Only the 1 observed setting renders a switch.
        expect(find.byType(CupertinoSwitch), findsOneWidget);
        await tester.tap(find.byType(CupertinoSwitch));
        await tester.pump();
        expect(calls, ['RIGHT_WRIST:true']);
        expect(
          tester.widget<CupertinoSwitch>(find.byType(CupertinoSwitch)).value,
          isFalse,
        );
        expect(
          find.text("Command sent. Waiting for the watch result."),
          findsOneWidget,
        );
        // Newer observation from the Watch updates the switch and clears the pending receipt.
        settings = NativeWatchSettings.fromBridge({
          ...report(),
          'watchSetting_RIGHT_WRIST': true,
          'watchSetting_RIGHT_WRIST_observedAt': 2000,
        });
        await tester.pumpWidget(panel());
        expect(
          tester.widget<CupertinoSwitch>(find.byType(CupertinoSwitch)).value,
          isTrue,
        );
        expect(
          find.text("Command sent. Waiting for the watch result."),
          findsNothing,
        );
        // Unreceived setting still uses the explicit Enable/Disable sheet.
        await tester.tap(find.text("Rotate screen 180°"));
        await tester.pumpAndSettle();
        await tester.tap(find.text("Enable"));
        await tester.pumpAndSettle();
        expect(calls, ['RIGHT_WRIST:true', 'INVERT_SCREEN:true']);
      },
    );

    testWidgets(
      'NativeWatchSettingsPanel treats STORED receipt as non-error without connection banner',
      tags: ['widget'],
      (tester) async {
        var settings = NativeWatchSettings.fromBridge(report());
        Widget panel() => CupertinoApp(
          home: CupertinoPageScaffold(
            child: NativeWatchSettingsPanel(
              settings: settings,
              onChange: (_, _) async => 'STORED',
            ),
          ),
        );
        await tester.pumpWidget(panel());
        await tester.tap(find.byType(CupertinoSwitch));
        await tester.pump();
        expect(
          find.text("Command not sent. Check the connection."),
          findsNothing,
        );
        expect(
          find.text("Command sent. Waiting for the watch result."),
          findsOneWidget,
        );
        // Updated phone-origin observation clears the pending receipt cleanly.
        settings = NativeWatchSettings.fromBridge({
          'connected': true,
          'bridgeAvailable': true,
          'hasPair': true,
          'watchSettings': {
            'RIGHT_WRIST': {
              'value': true,
              'valueType': 'BOOLEAN',
              'origin': 'phone',
              'observedAtMs': 1000,
              'phoneWriteMs': 2000,
            },
          },
        });
        await tester.pumpWidget(panel());
        expect(
          find.text("Command sent. Waiting for the watch result."),
          findsNothing,
        );
        expect(
          tester.widget<CupertinoSwitch>(find.byType(CupertinoSwitch)).value,
          isTrue,
        );
      },
    );

    testWidgets(
      'Late receipt after leaving screen cannot update disposed state',
      tags: ['widget'],
      (tester) async {
        final complete = Completer<String>();
        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: NativeWatchSettingsPanel(
                settings: NativeWatchSettings.fromBridge(report()),
                onChange: (_, _) => complete.future,
              ),
            ),
          ),
        );
        await tester.tap(find.byType(CupertinoSwitch));
        await tester.pump();
        await tester.pumpWidget(const CupertinoApp(home: SizedBox()));
        complete.complete('QUEUED');
        await tester.pump();
        expect(tester.takeException(), isNull);
      },
    );
  });
}
