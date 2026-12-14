@Tags(['unit'])
library;

import 'dart:async';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/controllers/watch_observation_controller.dart';
import 'package:apple_watch_companion/models/health_metrics.dart';
import 'package:apple_watch_companion/models/native_face_collection.dart';
import 'package:apple_watch_companion/models/native_monogram_mirror.dart';
import 'package:apple_watch_companion/models/native_pigment_mirror.dart';
import 'package:apple_watch_companion/models/native_watch_settings.dart';
import 'package:apple_watch_companion/models/software_update_state.dart';
import 'package:apple_watch_companion/providers/watch_connection_provider.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/services/bridge_commands.dart';
import 'package:apple_watch_companion/services/bridge_observation.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import '../support/channel_mocks.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_watch_face_api.dart';

final class _FakeBridgeCommands with BridgeCommands {
  final Future<dynamic> Function(String method, Map<String, dynamic>? args)
  handler;

  _FakeBridgeCommands(this.handler);

  @override
  SoftwareUpdateState softwareUpdate = const SoftwareUpdateState();

  @override
  NativeFaceCollection faceCollection = const NativeFaceCollection();

  @override
  NativePigmentMirror? pigmentMirror;

  @override
  NativeMonogramMirror? monogramMirror;

  @override
  Future<dynamic> invokeBridgeMethod(
    String method, [
    Map<String, dynamic>? args,
  ]) => handler(method, args);
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    SharedPreferences.setMockInitialValues({});
  });

  group('WatchBridgeService and BridgeCommands', () {
    test(
      'Queue receipts, missing plugin, and old mock true never mean applied',
      () async {
        final bridge = WatchBridgeService(events: const Stream.empty());
        expect((await bridge.selectNativeFace('face')).status, 'UNAVAILABLE');
        mockBridgeChannel((_) async => true);
        expect((await bridge.selectNativeFace('face')).status, 'UNAVAILABLE');
        mockBridgeChannel(
          (_) async => {'status': 'QUEUED', 'requestId': 'test'},
        );
        expect(await bridge.sendNotificationTest('Title', 'Body'), isFalse);
        mockBridgeChannel((_) async => {'status': 'APP_ACK_RECEIVED'});
        expect(await bridge.unpairWatch(), isFalse);
        mockBridgeChannel(
          (_) async => throw PlatformException(code: 'UNAVAILABLE'),
        );
        expect(await bridge.unpairWatch(), isFalse);
        bridge.dispose();
      },
    );

    test(
      'Only observed connection fields replace unknown device telemetry',
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        expect(bridge.currentDevice.isConnected, isFalse);
        expect(bridge.currentDevice.batteryLevel, -1);
        final update = bridge.deviceStream.first;
        events.add({
          'type': 'connection',
          'data': {'connected': true},
        });
        expect((await update).isConnected, isTrue);
        expect(bridge.currentDevice.batteryLevel, -1);
        final battery = bridge.deviceStream.first;
        events.add({
          'type': 'connection',
          'data': {'connected': true, 'batteryLevel': 64, 'isCharging': true},
        });
        expect((await battery).batteryLevel, 64);
        expect(bridge.currentDevice.isCharging, isTrue);
        final lost = bridge.deviceStream.first;
        events.add({
          'type': 'connection',
          'data': {'connected': false},
        });
        expect((await lost).isConnected, isFalse);
        expect(bridge.currentDevice.batteryLevel, -1);
        expect(bridge.currentDevice.isCharging, isFalse);
        expect(bridge.currentDevice.telemetry.observedAt, isNull);
        bridge.dispose();
        await events.close();
      },
    );

    test('Incomplete health broadcast cannot invent samples or goals', () {
      expect(
        HealthMetrics.initial().heartRateTimestamp.millisecondsSinceEpoch,
        0,
      );
      expect(
        HealthMetrics.isCompleteObservation({'heartRateBpm': 76}),
        isFalse,
      );
      expect(() => HealthMetrics.fromMap({}), throwsFormatException);
    });

    test('PIN submission cannot finish pairing through a timer', () async {
      mockBridgeChannel(
        (_) async => throw PlatformException(code: 'UNIMPLEMENTED'),
      );
      final bridge = WatchBridgeService(events: const Stream.empty());
      final pairing = WatchConnectionProvider(bridge: bridge);
      await pairing.submitPin('123456');
      expect(pairing.state.connected, isFalse);
      expect(pairing.state.operationalEligible, isFalse);
      pairing.dispose();
      bridge.dispose();
    });

    test(
      'WatchBridgeService suppresses repeated faceCollection emissions on identical disconnected events',
      () async {
        final transport = FakeBridgeTransport(
          onInvoke: (method, arguments) async => {'status': 'APPLIED'},
        );
        final bridge = WatchBridgeService(transport: transport);
        var faceEvents = 0;
        final sub = bridge.faceCollectionStream.listen((_) => faceEvents++);

        for (var i = 0; i < 10; i++) {
          transport.publishConnection({
            'bridgeAvailable': true,
            'connected': false,
            'bridgeJournal': 'poll $i',
          });
        }
        await Future<void>.delayed(Duration.zero);
        expect(faceEvents, 0);

        await sub.cancel();
        bridge.dispose();
        await transport.close();
      },
    );

    test(
      'BridgeCommands preserves TIMEOUT -> UNKNOWN and REJECTED -> REJECTED instead of UNAVAILABLE',
      () async {
        const pairUuid = '125c3d32-adf0-4d49-bc7c-6ed0f7b8a999';
        const epochUuid = '225c3d32-adf0-4d49-bc7c-6ed0f7b8a999';
        var code = 'TIMEOUT';
        final transport = FakeBridgeTransport(
          onInvoke: (method, arguments) async {
            throw PlatformException(code: code, message: 'simulated');
          },
        );
        final bridge = WatchBridgeService(transport: transport);
        transport.publishConnection({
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
        await transport.close();
      },
    );

    test(
      'BridgeCommands receipt and expected-status helpers map receipts and exceptions consistently',
      () async {
        final calls = <(String, Map<String, dynamic>?)>[];
        final bridge = _FakeBridgeCommands((method, args) async {
          calls.add((method, args));
          return switch (method) {
            'setWatchSetting' => {'status': 'QUEUED'},
            'setNotificationRelay' => {'status': 'STORED'},
            'retryPendingNotifications' => throw PlatformException(
              code: 'TIMEOUT',
            ),
            'stopPhonePing' => {'status': 'STOPPED'},
            'requestPhoneFlashPermission' => {'status': 'OPENED'},
            'requestNotificationAccess' => throw MissingPluginException(),
            'setActiveFace' => {
              'status': 'QUEUED',
              'requestId': '11111111-1111-4111-8111-111111111111',
              'faceId': 'not-a-uuid',
            },
            _ => {'status': 'UNAVAILABLE'},
          };
        });

        expect(
          await bridge.setWatchSetting(NativeWatchSetting.rightWrist, true),
          'QUEUED',
        );
        expect(
          await bridge.setNotificationRelay(true, mode: 'onlyWhenScreenOff'),
          'STORED',
        );
        expect(await bridge.retryPendingNotifications(), 'UNKNOWN');
        expect(await bridge.stopPhonePing(), isTrue);
        expect(await bridge.requestPhoneFlashPermission(), isTrue);
        expect(await bridge.requestNotificationAccess(), isFalse);

        final faceReceipt = await bridge.selectNativeFace('face-1');
        expect(faceReceipt.status, 'QUEUED');
        expect(faceReceipt.faceId, isNull);
        expect(
          bridge.nativeFaceRequestId,
          '11111111-1111-4111-8111-111111111111',
        );
        expect(calls.first.$1, 'setWatchSetting');
        expect(calls.first.$2, {
          'setting': NativeWatchSetting.rightWrist.wireName,
          'value': true,
        });
      },
    );

    test('HealthMetrics and WatchBridgeService communication', () async {
      final prefs = await SharedPreferences.getInstance();
      final storage = SettingsStorage(prefs);
      final bridge = WatchBridgeService();
      final provider = WatchProvider(
        storage: storage,
        bridge: bridge,
        apiService: NoNetworkWatchFaceApi(),
      );

      // No Watch health observation has arrived.
      expect(provider.hasHealthObservation, isFalse);
      expect(provider.health.heartRateBpm, 0);
      expect(provider.health.activeCalories, 0);
      expect(provider.health.stepCount, 0);

      // Test notification dispatch
      final notifSent = await provider.sendTestNotification(
        'Заголовок',
        'Текст сообщения',
      );
      expect(notifSent, isFalse);

      // Test incoming call alert
      final callSent = await provider.triggerIncomingCall(
        'Иван Иванов',
        '+79991234567',
      );
      expect(callSent, isFalse);
      provider.dispose();
      bridge.dispose();
    });
  });

  group('BridgeObservation and WatchObservationController', () {
    test(
      'Queued native reports notify once each and expose no partial state',
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final observations = WatchObservationController(bridge: bridge);
        final seen = <int>[];
        observations.addListener(() {
          final battery = observations.device.batteryLevel;
          seen.add(battery);
          expect(observations.nativeSettings.connected, battery != -1);
          if (battery != -1) {
            expect(
              observations
                  .nativeSettings
                  .values[NativeWatchSetting.time24Hour]!
                  .value,
              battery == 80,
            );
            expect(observations.pigmentPreferences.names, [
              'native.color$battery',
            ]);
          } else {
            expect(observations.pigmentPreferences.known, isFalse);
            expect(observations.nativeSettings.values, isEmpty);
          }
        });
        const pair = '10000000-0000-0000-0000-000000000001';
        const epoch = '20000000-0000-0000-0000-000000000001';
        const now = 1791253000000;
        for (final battery in [80, 79]) {
          events.add({
            'type': 'connection',
            'data': {
              'connected': true,
              'bridgeAvailable': true,
              'batteryLevel': battery,
              'watchSetting_TIME_24_HOUR': battery == 80,
              'watchSetting_TIME_24_HOUR_observedAt': now,
              'faceCollectionPair': pair,
              'faceCollectionEpoch': epoch,
              'pigmentPreferencePair': pair,
              'pigmentPreferenceEpoch': epoch,
              'pigmentPreferenceObservedAt': now,
              'pigmentPreferenceSourceTimestamp': 812945799.0,
              'pigmentPreferenceNames': ['native.color$battery'],
              'observedAt': now,
            },
          });
        }
        events.add({
          'type': 'connection',
          'data': {'connected': false},
        });
        await Future<void>.delayed(Duration.zero);
        expect(seen, [80, 79, -1]);
        observations.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'WatchObservationController skips redundant notifications when projected data is unchanged',
      () async {
        final transport = FakeBridgeTransport();
        final bridge = WatchBridgeService(transport: transport);
        final controller = WatchObservationController(bridge: bridge);
        var changes = 0;
        controller.addListener(() => changes++);

        final snapshot = {
          'bridgeAvailable': true,
          'connected': true,
          'pairId': 'pair-1',
          'productType': 'Watch7,5',
          'buildVersion': '23S303',
          'bridgeJournal': 'tick 1',
        };
        transport.publishConnection(snapshot);
        await Future<void>.delayed(Duration.zero);
        expect(changes, 1);

        transport.publishConnection({...snapshot, 'bridgeJournal': 'tick 2'});
        await Future<void>.delayed(Duration.zero);
        expect(changes, 1);

        controller.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    test(
      'BridgeObservation decodes watchOsVersion from buildVersion and softwareUpdate',
      () {
        final fromBuild = BridgeObservation.decode({
          'connected': true,
          'pairId': 'pair-1',
          'productType': 'Watch7,5',
          'buildVersion': '23S303',
        });
        expect(fromBuild.device.watchOsVersion, '23S303');

        const pair = '11111111-1111-4111-8111-111111111111';
        const epoch = '22222222-2222-4222-8222-222222222222';
        final fromUpdate = BridgeObservation.decode({
          'connected': true,
          'pairId': pair,
          'productType': 'Watch7,5',
          'buildVersion': '23S303',
          'faceCollectionEpoch': epoch,
          'features': {'softwareUpdates': true},
          'softwareUpdate': {
            'pairId': pair,
            'epoch': epoch,
            'known': true,
            'phase': 'IDLE',
            'observedAt': 100000,
            'scanCompleted': true,
            'installAttempted': false,
            'stalled': false,
            'termsAccepted': true,
            'installedVersion': '26.2',
            'installedBuild': '23S303',
          },
        });
        expect(fromUpdate.device.watchOsVersion, '26.2 (23S303)');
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

        final transport = FakeBridgeTransport(
          onInvoke: (method, arguments) async => {'status': 'APPLIED'},
        );
        final bridge = WatchBridgeService(transport: transport);
        final storage = SettingsStorage(await SharedPreferences.getInstance());
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

        transport.publishHealth({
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
        });
        await Future<void>.delayed(Duration.zero);
        expect(provider.hasHealthObservation, isTrue);
        expect(provider.health.heartRateBpm, 72.0);

        await provider.unpairWatch();
        expect(provider.hasHealthObservation, isFalse);
        expect(provider.health.heartRateBpm, 0.0);

        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );
  });
}
