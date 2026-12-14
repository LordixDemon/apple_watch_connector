import 'package:apple_watch_companion/app/companion_app.dart';
import 'package:apple_watch_companion/app/companion_scope.dart';
import 'package:apple_watch_companion/providers/watch_connection_provider.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/connection/watch_connection_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/notifications_screen.dart';
import 'package:apple_watch_companion/services/companion_backend.dart';
import 'package:apple_watch_companion/services/companion_platform.dart';
import 'package:apple_watch_companion/services/rust/rust_bridge_transport.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/widgets/bluetooth_adapter_section.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../support/fake_core_api.dart';
import '../support/fake_watch_face_api.dart';

const _id = '125C3D32-ADF0-4D49-BC7C-6ED0F7B8A999';
const _token = '125c3d32-adf0-4d49-bc7c-6ed0f7b8a999';

void _setDiscovering(FakeCoreApi api) {
  api.state.addAll({
    'phase': 'DISCOVERING',
    'epoch': 1,
    'devices': [
      {'id': 'other', 'rssi': -62, 'productType': null, 'watchOs': null},
      {'id': _id, 'rssi': -41, 'productType': 'Watch7,5', 'watchOs': '26.2.0'},
    ],
  });
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late FakeCoreApi api;
  late RustBridgeTransport transport;
  late WatchBridgeService bridge;
  late WatchConnectionProvider connection;

  Future<void> observe() async {
    transport.refresh();
    await Future<void>.delayed(Duration.zero);
  }

  setUp(() async {
    api = FakeCoreApi();
    transport = RustBridgeTransport(api, pollInterval: null);
    bridge = WatchBridgeService(
      transport: transport,
      platform: CompanionPlatform.desktop,
    );
    connection = WatchConnectionProvider(bridge: bridge);
    await Future<void>.delayed(Duration.zero);
  });

  tearDown(() {
    connection.dispose();
    bridge.dispose();
  });

  Map<String, dynamic> adapter(String id, int index, String name) => {
    'id': id,
    'address': id,
    'name': name,
    'index': index,
    'controller': 'hci$index',
  };

  void adapters({String status = 'REQUIRED'}) {
    api.state['capabilities'] = {
      'platform': 'linux',
      'adapterSelection': true,
      'discovery': true,
      'pairing': true,
      'operationalIds': true,
    };
    api.state.addAll({
      'bluetoothAdapters': [
        adapter('aa:bb:cc:dd:ee:01', 2, 'Built-in'),
        adapter('aa:bb:cc:dd:ee:02', 7, 'USB Bluetooth'),
      ],
      'adapterSelectionStatus': status,
      'adapterSelectionBusy': false,
    });
  }

  group('Desktop RustBridgeTransport and adapter selection', () {
    test(
      'Adapter choice is sent by stable address and rejects stale or busy selections',
      tags: ['unit'],
      () async {
        adapters();
        await observe();
        expect(connection.state.canPair, isFalse);
        expect(connection.state.canDiscover, isFalse);
        expect(await connection.selectAdapter('aa:bb:cc:dd:ee:02'), 'APPLIED');
        expect(api.commands.last, {
          'method': 'selectAdapter',
          'id': 'aa:bb:cc:dd:ee:02',
        });
        await observe();
        expect(connection.state.selectedAdapterId, 'aa:bb:cc:dd:ee:02');
        expect(connection.state.canPair, isTrue);
        expect(
          await transport.invoke('selectBluetoothAdapter', {
            'id': 'aa:bb:cc:dd:ee:ff',
          }),
          {'status': 'REJECTED'},
        );
        api.state['adapterSelectionBusy'] = true;
        expect(
          await transport.invoke('selectBluetoothAdapter', {
            'id': 'aa:bb:cc:dd:ee:01',
          }),
          {'status': 'BUSY'},
        );
        expect(await transport.invoke('refreshBluetoothAdapters'), {
          'status': 'BUSY',
        });
        expect(api.commands.length, 1);
      },
    );

    test(
      'Linux automatic resume waits for inventory and does not replace a missing adapter',
      tags: ['unit'],
      () {
        final saved = FakeCoreApi();
        saved.state.addAll({
          'pairId': _token,
          'operationalEligible': true,
          'adapterSelectionStatus': 'LOADING',
        });
        saved.state['capabilities'] = {
          'platform': 'linux',
          'adapterSelection': true,
        };
        final restored = RustBridgeTransport(saved, pollInterval: null);
        restored.refresh();
        expect(saved.commands, isEmpty);
        saved.state['adapterSelectionStatus'] = 'READY';
        restored.refresh();
        restored.refresh();
        expect(saved.commands, [
          {'method': 'resume'},
        ]);
        restored.dispose();
        final missing = FakeCoreApi();
        missing.state.addAll({
          'pairId': _token,
          'operationalEligible': true,
          'adapterSelectionStatus': 'MISSING',
        });
        missing.state['capabilities'] = {
          'platform': 'linux',
          'adapterSelection': true,
        };
        final unavailable = RustBridgeTransport(missing, pollInterval: null);
        unavailable.refresh();
        expect(missing.commands, isEmpty);
        unavailable.dispose();
      },
    );

    test(
      'Missing controller keeps the Watch identity while disabling connection',
      tags: ['unit'],
      () async {
        adapters(status: 'MISSING');
        api.state.addAll({
          'pairId': _token,
          'operationalEligible': true,
          'selectedAdapterId': 'aa:bb:cc:dd:ee:ff',
        });
        await observe();
        expect(connection.state.hasPair, isTrue);
        expect(connection.state.canConnect, isFalse);
        expect(connection.state.canSelectAdapter, isTrue);
        api.state['bluetoothAdapters'] = [
          adapter('bad-id', 3, 'Bad'),
          adapter('aa:bb:cc:dd:ee:02', 7, 'USB'),
        ];
        await observe();
        expect(
          connection.state.bluetoothAdapters.single.id,
          'aa:bb:cc:dd:ee:02',
        );
      },
    );

    test(
      'Linux restores its confirmed pair once without restarting a stopped session',
      tags: ['unit'],
      () async {
        final saved = FakeCoreApi();
        saved.state.addAll({
          'pairId': _token,
          'activationConfirmed': true,
          'operationalEligible': true,
        });
        saved.state['capabilities'] = {
          'platform': 'linux',
          'ownerConfirmation': true,
          'pairing': true,
          'operationalIds': true,
        };
        final restored = RustBridgeTransport(saved, pollInterval: null);
        restored.refresh();
        restored.refresh();
        expect(saved.commands, [
          {'method': 'resume'},
        ]);
        await restored.invoke('disconnectWatch');
        restored.refresh();
        expect(saved.commands.where((c) => c['method'] == 'resume').length, 1);
        restored.dispose();
      },
    );

    test(
      'Owner confirmation requires a platform capability and an activated pair',
      tags: ['unit'],
      () async {
        expect(await transport.invoke('confirmSetup'), {
          'status': 'WATCH_PROTOCOL_UNAVAILABLE',
        });
        api.state['capabilities'] = {
          'platform': 'linux',
          'ownerConfirmation': true,
          'pairing': true,
          'operationalIds': true,
        };
        expect(await transport.invoke('confirmSetup'), {'status': 'REJECTED'});
        api.state.addAll({
          'pairId': _token,
          'activationConfirmed': true,
          'phase': 'WAITING_FOR_WATCH',
        });
        expect(await transport.invoke('confirmSetup'), {'status': 'QUEUED'});
        expect(api.commands.last, {'method': 'confirmSetup'});
        expect(connection.state.connected, isFalse);
      },
    );

    test(
      'Only observed setup watches are selectable; queue/BLE cannot create a pair',
      tags: ['unit'],
      () async {
        expect(connection.state.canDiscover, isTrue);
        expect(await connection.discover(), 'QUEUED');
        expect(connection.state.setupPhase, 'IDLE');
        _setDiscovering(api);
        await observe();
        expect(connection.state.discoveredWatches.single.token, _token);
        expect(await connection.selectWatch(_token), 'QUEUED');
        expect(api.commands.last, {'method': 'connect', 'id': _id});
        expect(connection.state.hasPair, isFalse);
        api.state.addAll({'phase': 'BLUETOOTH_LINK', 'selectedId': _id});
        await observe();
        expect(connection.state.modelName, 'Apple Watch Ultra 2');
        expect(connection.state.bluetoothLink, isTrue);
        expect(connection.state.connected, isFalse);
        expect(connection.state.busy, isFalse);
        expect(connection.state.setupWorking, isFalse);
        expect(connection.state.canPair, isFalse);
        expect(await connection.selectWatch(_token), 'REJECTED');
        expect(
          await connection.pairOptically(_token, previousPair: null),
          'REJECTED',
        );
        expect(api.commands.length, 2);
      },
    );

    test(
      'Restricted native pairing stays visible without enabling a PIN or ready state',
      tags: ['unit'],
      () async {
        api.state['capabilities'] = {
          'discovery': true,
          'pairing': false,
          'operationalIds': false,
          'pairingUnavailableReason': 'MACOS_PAIRING_BOOTSTRAP_RESTRICTED',
        };
        api.state.addAll({'phase': 'PIN_REQUIRED', 'pinRequired': true});
        await observe();
        expect(connection.state.backendError, contains('macOS restricts'));
        expect(connection.state.canPair, isFalse);
        expect(connection.state.pinRequired, isFalse);
        expect(connection.state.connected, isFalse);
        expect(await transport.invoke('submitPin', {'pin': '123456'}), {
          'status': 'WATCH_PROTOCOL_UNAVAILABLE',
        });
        expect(api.commands, isEmpty);
        api.state.addAll({
          'phase': 'PIN_AUTHENTICATED',
          'pinRequired': false,
          'pairingStreamOpen': true,
          'capabilities': {
            'discovery': true,
            'pairing': true,
            'operationalIds': false,
          },
        });
        await observe();
        expect(connection.state.setupPhase, 'BOND_REQUIRED');
        expect(connection.state.setupWorking, isFalse);
        expect(connection.state.hasPair, isFalse);
        expect(connection.state.connected, isFalse);
        expect(connection.state.bluetoothLink, isTrue);
      },
    );

    test(
      'Transport rechecks native discovery before selection and rejects stale tokens',
      tags: ['unit'],
      () async {
        _setDiscovering(api);
        await observe();
        api.state.addAll({'epoch': 2, 'devices': <Map<String, dynamic>>[]});
        expect(await connection.selectWatch(_token), 'REJECTED');
        expect(api.commands, isEmpty);
      },
    );

    test(
      'Readiness requires native operational services and a persisted identity',
      tags: ['unit'],
      () async {
        api.state.addAll({'phase': 'OPERATIONAL', 'watchReady': true});
        await observe();
        expect(connection.state.connected, isFalse);
        api.state['capabilities'] = {'operationalIds': true};
        await observe();
        expect(connection.state.connected, isFalse);
        api.state['pairId'] = 'native-persisted-pair';
        await observe();
        expect(connection.state.connected, isTrue);
        expect(connection.state.features.nativeFaces, isFalse);
        expect(connection.state.features.watchSettings, isFalse);
        expect(await bridge.invokeBridgeMethod('addNativeFace'), {
          'status': 'UNSUPPORTED_OPERATION',
        });
        api.state.addAll({
          'phase': 'RECONNECTING',
          'watchReady': false,
          'operationalEligible': true,
        });
        await observe();
        expect(connection.state.connected, isFalse);
        expect(connection.state.setupWorking, isFalse);
        expect(connection.state.operationalEligible, isTrue);
      },
    );

    test(
      'API mismatch and command failures remain visible and release ownership once',
      tags: ['unit'],
      () async {
        api.state['apiVersion'] = 2;
        await observe();
        expect(connection.state.bridgeAvailable, isFalse);
        expect(
          connection.state.backendError,
          contains('Unsupported Rust core API'),
        );
        expect(await connection.command('discoverWatches'), 'UNAVAILABLE');
        expect(api.commands, isEmpty);
        api.state['apiVersion'] = 1;
        await observe();
        api.throwOn = 'scan';
        expect(await connection.discover(), 'UNAVAILABLE');
        await Future<void>.delayed(Duration.zero);
        expect(connection.state.backendError, 'Rust core command failed');
        bridge.dispose();
        bridge.dispose();
        transport.refresh();
        expect(api.commands.where((c) => c['method'] == 'stop').length, 1);
        expect(await transport.invoke('discoverWatches'), {
          'status': 'UNAVAILABLE',
        });
      },
    );

    test(
      'Windows uses the native core and keeps a BLE link separate from pairing',
      tags: ['unit'],
      () async {
        var loaded = false;
        api.state.addAll({
          'phase': 'BLUETOOTH_LINK',
          'adapterState': 'POWERED_ON',
          'capabilities': {
            'platform': 'windows',
            'backend': 'windows_winrt',
            'discovery': true,
            'bluetoothLink': true,
            'pairing': false,
            'operationalIds': false,
            'pairingUnavailableReason': 'WINDOWS_PAIRING_BOOTSTRAP_RESTRICTED',
          },
        });
        final windows = createCompanionBackend(
          platform: TargetPlatform.windows,
          coreFactory: () {
            loaded = true;
            return api;
          },
        );
        await Future<void>.delayed(Duration.zero);
        expect(loaded, isTrue);
        expect(windows.platform.opticalPairing, isFalse);
        expect(windows.connectionState.bridgeAvailable, isTrue);
        expect(windows.connectionState.discoveryAvailable, isTrue);
        expect(windows.connectionState.bluetoothLink, isTrue);
        expect(windows.connectionState.connected, isFalse);
        expect(windows.connectionState.hasPair, isFalse);
        expect(windows.connectionState.pairingAvailable, isFalse);
        expect(windows.connectionState.backendError, contains('Windows'));
        expect(await windows.invokeBridgeMethod('beginPairing'), {
          'status': 'WATCH_PROTOCOL_UNAVAILABLE',
        });
        expect(api.commands, isEmpty);
        windows.dispose();
      },
    );

    test(
      'Failed Windows loading never falls back to Android or enables the camera',
      tags: ['unit'],
      () async {
        final unavailable = createCompanionBackend(
          platform: TargetPlatform.windows,
          coreFactory: () => throw StateError('Test loading failure'),
        );
        await Future<void>.delayed(Duration.zero);
        expect(unavailable.platform.opticalPairing, isFalse);
        expect(unavailable.connectionState.bridgeAvailable, isFalse);
        expect(
          unavailable.connectionState.backendError,
          contains('Test loading failure'),
        );
        expect(await unavailable.invokeBridgeMethod('beginPairing'), {
          'status': 'UNAVAILABLE',
        });
        unavailable.dispose();
      },
    );

    test(
      'Windows USB selection reaches the protocol and never infers readiness from a PIN',
      tags: ['unit'],
      () async {
        const usb = 'winusb:2:4:0bda:b00e';
        api.state['capabilities'] = {
          'platform': 'windows',
          'backend': 'usb_hci_shared_protocol',
          'adapterSelection': true,
          'discovery': true,
          'pairing': true,
          'operationalIds': true,
        };
        api.state.addAll({
          'bluetoothAdapters': [
            {
              'id': usb,
              'address': usb,
              'name': 'Realtek',
              'index': 0,
              'controller': 'usb0',
            },
          ],
          'adapterSelectionStatus': 'REQUIRED',
          'journal': 'PIN_REQUIRED: enter the six-digit code',
          'logPath': r'C:\Users\HP\AppData\Local\watch-companion\protocol.log',
        });
        await observe();
        expect(connection.state.bluetoothAdapters.single.id, usb);
        expect(connection.state.canDiscover, isFalse);
        expect(await connection.selectAdapter(usb), 'APPLIED');
        expect(api.commands.last, {'method': 'selectAdapter', 'id': usb});
        api.state.addAll({'phase': 'PIN_REQUIRED', 'pinRequired': true});
        await observe();
        expect(connection.state.pinRequired, isTrue);
        expect(connection.state.hasPair, isFalse);
        expect(connection.state.connected, isFalse);
        expect(connection.state.journal, contains('protocol.log'));
        expect(connection.state.journal, contains('PIN_REQUIRED: enter'));
        api.state.addAll({
          'phase': 'OPERATIONAL',
          'watchReady': true,
          'pairId': _token,
        });
        await observe();
        expect(connection.state.connected, isTrue);
      },
    );

    test(
      'Desktop forwards telemetry, watch settings, pingWatch, and activation challenges',
      tags: ['unit'],
      () async {
        api.state.addAll({
          'phase': 'OPERATIONAL',
          'watchReady': true,
          'pairId': _token,
          'capabilities': {
            'platform': 'windows',
            'adapterSelection': true,
            'discovery': true,
            'pairing': true,
            'operationalIds': true,
            'features': {
              'softwareUpdates': true,
              'telemetry': true,
              'watchSettings': true,
            },
          },
          'aboutObservedAt': 1750000000123,
          'batteryLevel': 88,
          'isCharging': true,
          'chargingObserved': true,
          'availableStorageBytes': 123456789,
          'watchSetting_RIGHT_WRIST': true,
          'watchSetting_RIGHT_WRIST_observedAt': 1750000000200,
        });
        await observe();
        expect(connection.state.connected, isTrue);
        expect(connection.state.features.telemetry, isTrue);
        expect(connection.state.features.watchSettings, isTrue);
        expect(bridge.currentDevice.batteryLevel, 88);
        expect(bridge.currentDevice.isCharging, isTrue);
        expect(bridge.currentDevice.telemetry.availableStorageBytes, 123456789);
        expect(
          bridge.nativeSettings.values.keys.map((k) => k.wireName).toList(),
          ['RIGHT_WRIST'],
        );

        expect(await bridge.invokeBridgeMethod('refreshWatchState'), {
          'status': 'QUEUED',
        });
        expect(api.commands.last, {'method': 'refreshWatchState'});
        expect(
          await bridge.invokeBridgeMethod('setWatchSetting', {
            'setting': 'RIGHT_WRIST',
            'value': false,
          }),
          {'status': 'QUEUED'},
        );
        expect(api.commands.last, {
          'method': 'setWatchSetting',
          'setting': 'RIGHT_WRIST',
          'value': false,
        });
        expect(await bridge.invokeBridgeMethod('pingWatch'), {
          'status': 'QUEUED',
        });
        expect(api.commands.last, {'method': 'pingWatch'});

        api.state.addAll({
          'phase': 'ACTIVATION_INPUT',
          'watchReady': false,
          'activationChallengeId': 42,
          'activationTitle': 'Apple Watch activation',
          'activationMessage': 'Enter credentials',
          'activationFields': ['login', 'password'],
        });
        await observe();
        expect(connection.state.challengeId, 42);
        expect(connection.state.challengeFields, ['login', 'password']);
        expect(
          await bridge.invokeBridgeMethod('activationResponse', {
            'challengeId': 7,
            'action': 'cancel',
          }),
          {'status': 'REJECTED'},
        );
        expect(
          await connection.respond('submit', {
            'login': 'owner@icloud.com',
            'password': 'secret',
          }),
          'QUEUED',
        );
        expect(api.commands.last['method'], 'activationResponse');
        expect(api.commands.last['challengeId'], 42);
        expect(api.commands.last['action'], 'submit');
      },
    );

    test(
      'Desktop adapter readiness enables canResumeSetup and canConfirmSetup with adapterState UNKNOWN',
      tags: ['unit'],
      () async {
        adapters(status: 'READY');
        api.state['capabilities'] = {
          'platform': 'windows',
          'adapterSelection': true,
          'ownerConfirmation': true,
          'discovery': true,
          'pairing': true,
          'operationalIds': true,
        };
        api.state.addAll({
          'phase': 'IDLE',
          'adapterState': 'UNKNOWN',
          'pairId': _token,
          'activationConfirmed': true,
          'operationalEligible': false,
        });
        await observe();
        expect(connection.state.bluetoothPermission, isFalse);
        expect(connection.state.canConfirmSetup, isTrue);
        expect(connection.state.canResumeSetup, isTrue);
      },
    );

    test(
      'Desktop journal includes core rev, protocol jar fingerprint, and LE link summary when present',
      tags: ['unit'],
      () async {
        await observe();
        expect(connection.state.journal, isNot(contains('• rev ')));
        expect(connection.state.journal, isNot(contains('• jar ')));
        expect(connection.state.journal, isNot(contains('LE link:')));

        api.state.addAll({
          'coreVersion': '0.1.0',
          'coreGitRev': '9adffd9b',
          'protocolFingerprint': 'abcdef012345',
          'leLinkSummary':
              'LE LINK NEGOTIATION DONE: handle=0x0040 phyObserved=true(status=0x00,tx=2,rx=2) dleObserved=true(tx=251B,rx=251B).',
        });
        await observe();
        expect(
          connection.state.journal,
          contains('Core 0.1.0 • API 1 • rev 9adffd9b • jar abcdef012345'),
        );
        expect(
          connection.state.journal,
          contains(
            'LE link: LE LINK NEGOTIATION DONE: handle=0x0040 phyObserved=true(status=0x00,tx=2,rx=2) dleObserved=true(tx=251B,rx=251B).',
          ),
        );
      },
    );

    test(
      'Desktop RustBridgeTransport wires Watch notification settings, test notifications, and diagnostics while keeping Android-only relay unsupported',
      tags: ['unit'],
      () async {
        // macOS / non-operational backend rejects sendNotification and notificationDiagnostics cleanly.
        api.state['capabilities'] = {
          'platform': 'macos',
          'operationalIds': false,
          'features': <String, bool>{},
        };
        await observe();
        expect(await transport.invoke('sendNotification', {'title': 'Hi'}), {
          'status': 'UNSUPPORTED_OPERATION',
        });
        expect(await transport.invoke('notificationDiagnostics'), {
          'status': 'UNSUPPORTED_OPERATION',
        });
        expect(
          await transport.invoke('setNotificationRelay', {
            'mode': 'watchNotificationSetting',
            'setting': 'coverToMute',
            'enabled': false,
          }),
          {'status': 'UNAVAILABLE'},
        );

        // Linux / Windows operational backend while unpaired and disconnected returns UNAVAILABLE.
        api.state.addAll({
          'phase': 'IDLE',
          'watchReady': false,
          'pairId': null,
          'capabilities': {
            'platform': 'linux',
            'operationalIds': true,
            'features': {
              'health': true,
              'softwareUpdates': true,
              'telemetry': true,
              'watchSettings': true,
              'watchNotifications': true,
            },
          },
        });
        await observe();
        expect(await transport.invoke('sendNotification', {'title': 'Hi'}), {
          'status': 'UNAVAILABLE',
        });
        expect(
          await transport.invoke('setNotificationRelay', {
            'mode': 'watchNotificationSetting',
            'setting': 'notificationIndicator',
            'enabled': false,
          }),
          {'status': 'UNAVAILABLE'},
        );

        // Paired while disconnected still blocks live sendNotification, while persisting
        // watchNotificationSetting offline identically to Android (STORED).
        api.state['pairId'] = _token;
        api.onCommand = (request) => request['method'] == 'setWatchSetting'
            ? {'status': 'STORED'}
            : null;
        await observe();
        expect(await transport.invoke('sendNotification', {'title': 'Hi'}), {
          'status': 'UNAVAILABLE',
        });
        expect(
          await transport.invoke('setNotificationRelay', {
            'mode': 'watchNotificationSetting',
            'setting': 'notificationIndicator',
            'enabled': false,
          }),
          {'status': 'STORED'},
        );
        expect(api.commands.last, {
          'method': 'setWatchSetting',
          'setting': 'NOTIFICATION_INDICATOR',
          'value': false,
        });
        api.onCommand = null;

        // Connected operational Linux backend forwards all 4 Watch notification settings,
        // test notifications, and notificationDiagnostics, while rejecting Android-only relay methods.
        final observedEvents = <Map<String, dynamic>>[];
        final sub = transport.events.listen((event) {
          if (event is Map && event['type'] == 'connection') {
            observedEvents.add(Map<String, dynamic>.from(event['data'] as Map));
          }
        });
        addTearDown(sub.cancel);

        api.state.addAll({
          'phase': 'OPERATIONAL',
          'watchReady': true,
          'watchSetting_NOTIFICATION_INDICATOR': false,
          'watchSetting_NOTIFICATION_INDICATOR_observedAt': 1750000001000,
          'watchSetting_NOTIFICATION_SHOW_PREVIEWS': true,
          'watchSetting_NOTIFICATION_SHOW_PREVIEWS_observedAt': 1750000001001,
          'watchSetting_NOTIFICATION_PRIVACY': true,
          'watchSetting_NOTIFICATION_PRIVACY_observedAt': 1750000001002,
          'watchSetting_COVER_TO_MUTE': false,
          'watchSetting_COVER_TO_MUTE_observedAt': 1750000001003,
          'lastLightsObservedMs': 1750000002000,
          'lastLightsPlayed': true,
        });
        await observe();
        expect(observedEvents.last['watchNotificationIndicator'], isFalse);
        expect(observedEvents.last['watchShowSummaryWhenLocked'], isTrue);
        expect(observedEvents.last['watchTapToShowFullNotification'], isTrue);
        expect(observedEvents.last['watchCoverToMute'], isFalse);
        expect(observedEvents.last['lastLightsObservedMs'], 1750000002000);
        expect(observedEvents.last['lastLightsPlayed'], isTrue);

        const settingMap = {
          'notificationIndicator': 'NOTIFICATION_INDICATOR',
          'showSummaryWhenLocked': 'NOTIFICATION_SHOW_PREVIEWS',
          'tapToShowFullNotification': 'NOTIFICATION_PRIVACY',
          'coverToMute': 'COVER_TO_MUTE',
        };
        for (final entry in settingMap.entries) {
          expect(
            await transport.invoke('setNotificationRelay', {
              'mode': 'watchNotificationSetting',
              'setting': entry.key,
              'enabled': false,
            }),
            {'status': 'QUEUED'},
          );
          expect(api.commands.last, {
            'method': 'setWatchSetting',
            'setting': entry.value,
            'value': false,
          });
        }

        // Reject unknown Watch notification setting or non-bool values.
        expect(
          await transport.invoke('setNotificationRelay', {
            'mode': 'watchNotificationSetting',
            'setting': 'unknownSetting',
            'enabled': true,
          }),
          {'status': 'REJECTED'},
        );
        expect(
          await transport.invoke('setNotificationRelay', {
            'mode': 'watchNotificationSetting',
            'setting': 'coverToMute',
            'enabled': 'yes',
          }),
          {'status': 'REJECTED'},
        );

        // sendNotification forwards validated payload and rejects invalid fields.
        expect(
          await transport.invoke('sendNotification', {
            'title': 'Desktop Test',
            'message': 'Line 1\nLine 2',
            'sectionId': 'com.example.desktop',
            'sectionDisplayName': 'Desktop App',
          }),
          {'status': 'QUEUED'},
        );
        expect(api.commands.last, {
          'method': 'sendNotification',
          'title': 'Desktop Test',
          'message': 'Line 1\nLine 2',
          'sectionId': 'com.example.desktop',
          'sectionDisplayName': 'Desktop App',
        });
        expect(
          await transport.invoke('sendNotification', {
            'sectionId': 'bad section!',
          }),
          {'status': 'REJECTED'},
        );
        expect(
          await transport.invoke('sendNotification', {'title': 'Bad\x00Title'}),
          {'status': 'REJECTED'},
        );

        // notificationDiagnostics reaches Rust backend cleanly.
        expect(await transport.invoke('notificationDiagnostics'), {
          'status': 'QUEUED',
        });
        expect(api.commands.last, {'method': 'notificationDiagnostics'});

        // Android-only phone forwarding APIs stay UNSUPPORTED_OPERATION.
        for (final androidOnly in const [
          ('listNotificationApps', null),
          (
            'getNotificationAppIcons',
            {
              'packages': ['com.whatsapp'],
            },
          ),
          ('retryPendingNotifications', null),
          ('requestNotificationAccess', null),
          ('setNotificationRelay', {'value': true}),
          ('setNotificationRelay', {'mode': 'screenOnMode', 'screenOnMode': 1}),
          ('setNotificationRelay', {'mode': 'mirrorDnd', 'enabled': true}),
          (
            'setNotificationRelay',
            {
              'mode': 'appConfig',
              'packageName': 'com.whatsapp',
              'alertLevel': 1,
            },
          ),
        ]) {
          expect(
            await transport.invoke(androidOnly.$1, androidOnly.$2),
            {'status': 'UNSUPPORTED_OPERATION'},
            reason:
                '${androidOnly.$1} ${androidOnly.$2} must stay unsupported on desktop',
          );
        }
      },
    );

    test(
      'WatchBridgeService + BridgeCommands execute desktop Watch notifications, settings, diagnostics, and deduplicated live operationStream',
      tags: ['unit'],
      () async {
        const reqId1 = '11111111-2222-4333-8444-555555555555';
        const reqId2 = 'aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee';
        var nextReq = reqId1;

        api.onCommand = (request) {
          if (request['method'] == 'sendNotification') {
            return {'status': 'QUEUED', 'requestId': nextReq};
          }
          if (request['method'] == 'notificationDiagnostics') {
            return {
              'status': 'OK',
              'lastLightsObservedMs': 1750000002000,
              'lastLightsPlayed': true,
              'entries': [
                {
                  'timestampMs': 1750000002000,
                  'sectionId': 'com.whatsapp',
                  'kind': 'LIGHTS_PLAYED',
                  'detailCode': 'lights_played',
                },
              ],
            };
          }
          return null;
        };

        api.state.addAll({
          'epoch': 1,
          'phase': 'OPERATIONAL',
          'watchReady': true,
          'pairId': _token,
          'capabilities': {
            'platform': 'linux',
            'operationalIds': true,
            'features': {
              'health': true,
              'softwareUpdates': true,
              'telemetry': true,
              'watchSettings': true,
              'watchNotifications': true,
            },
          },
          'watchSetting_NOTIFICATION_INDICATOR': false,
          'watchSetting_NOTIFICATION_INDICATOR_observedAt': 1750000001000,
          'watchSetting_NOTIFICATION_SHOW_PREVIEWS': true,
          'watchSetting_NOTIFICATION_SHOW_PREVIEWS_observedAt': 1750000001001,
          'watchSetting_NOTIFICATION_PRIVACY': true,
          'watchSetting_NOTIFICATION_PRIVACY_observedAt': 1750000001002,
          'watchSetting_COVER_TO_MUTE': false,
          'watchSetting_COVER_TO_MUTE_observedAt': 1750000001003,
          'lastLightsObservedMs': 1750000002000,
          'lastLightsPlayed': true,
          'operationStatuses': <Map<String, dynamic>>[],
        });
        await observe();

        // 1) bridge.notifications preserves Watch preferences & lights telemetry on Desktop while available == false.
        expect(bridge.connectionState.features.watchNotifications, isTrue);
        expect(bridge.connectionState.features.notifications, isFalse);
        expect(bridge.notifications.available, isFalse);
        expect(bridge.notifications.ready, isFalse);
        expect(bridge.notifications.connected, isTrue);
        expect(bridge.notifications.watchPreferences.known, isTrue);
        expect(bridge.notifications.watchPreferences.indicator, isFalse);
        expect(
          bridge.notifications.watchPreferences.showSummaryWhenLocked,
          isTrue,
        );
        expect(
          bridge.notifications.watchPreferences.tapToShowFullNotification,
          isTrue,
        );
        expect(bridge.notifications.watchPreferences.coverToMute, isFalse);
        expect(bridge.notifications.lastLightsObservedMs, 1750000002000);
        expect(bridge.notifications.lastLightsPlayed, isTrue);

        // 2) Watch notification settings pass WatchBridgeService feature gate via watchSettings.
        expect(
          await bridge.setWatchNotificationSetting('coverToMute', true),
          'QUEUED',
        );
        expect(api.commands.last, {
          'method': 'setWatchSetting',
          'setting': 'COVER_TO_MUTE',
          'value': true,
        });

        // 3) Diagnostics pass WatchBridgeService feature gate via watchNotifications.
        final diag = await bridge.loadNotificationDiagnostics();
        expect(diag, isNotNull);
        expect(diag!.lastLightsObservedMs, 1750000002000);
        expect(diag.lastLightsPlayed, isTrue);
        expect(diag.entries.single.sectionId, 'com.whatsapp');
        expect(diag.entries.single.kind, 'LIGHTS_PLAYED');

        // 4) queueNotificationTest + sendNotificationTest + live deduplicated operationStatusStream.
        final ops = <Map<String, dynamic>>[];
        final opSub = bridge.operationStatusStream.listen(ops.add);
        addTearDown(opSub.cancel);

        final receipt = await bridge.queueNotificationTest(
          'Desktop Alert',
          'Body from Desktop',
        );
        expect(receipt.status, 'QUEUED');
        expect(receipt.requestId, reqId1);

        api.state['operationStatuses'] = [
          {'seq': 1, 'requestId': reqId1, 'status': 'HAL_ACCEPTED'},
          {'seq': 2, 'requestId': reqId1, 'status': 'IDS_QUEUED'},
          {'seq': 3, 'requestId': reqId1, 'status': 'APP_ACK_RECEIVED'},
          // Malformed entries must be ignored fail-closed.
          {'seq': 4, 'requestId': 'not-a-uuid', 'status': 'APP_ACK_RECEIVED'},
          {'seq': 5, 'requestId': reqId1, 'status': 'BOGUS_STAGE'},
        ];
        await observe();
        // Repeated snapshot poll must deduplicate seq <= 3 (no duplicate emissions).
        await observe();

        expect(ops, [
          {'requestId': reqId1, 'status': 'HAL_ACCEPTED'},
          {'requestId': reqId1, 'status': 'IDS_QUEUED'},
          {'requestId': reqId1, 'status': 'APP_ACK_RECEIVED'},
        ]);

        nextReq = reqId2;
        expect(
          await bridge.sendNotificationTest('Second Alert', 'Hello again'),
          isTrue,
        );

        // 5) Android-only NotificationListener commands are blocked at WatchBridgeService before hitting CoreApi.
        final commandsBeforeAndroidOnly = api.commands.length;
        expect(await bridge.listNotificationApps(), isNull);
        expect(
          (await bridge.getNotificationAppIcons(['com.whatsapp'])).ok,
          isFalse,
        );
        expect(
          await bridge.retryPendingNotifications(),
          'UNSUPPORTED_OPERATION',
        );
        expect(await bridge.requestNotificationAccess(), isFalse);
        expect(
          await bridge.setNotificationRelay(true),
          'UNSUPPORTED_OPERATION',
        );
        expect(api.commands.length, commandsBeforeAndroidOnly);
      },
    );

    test(
      'Desktop RustBridgeTransport forwards hardware properties, sysdiagnose inventory, OTA terms, rebootWatch, and sysdiagnose commands',
      tags: ['unit'],
      () async {
        const epoch = '22222222-2222-4222-8222-222222222222';
        api.onCommand = (request) {
          if (request['method'] == 'readSoftwareUpdateTerms') {
            return {'status': 'OK', 'terms': 'Desktop OTA License Text'};
          }
          return null;
        };

        // Disconnected state blocks rebootWatch, sysdiagnose, and OTA terms.
        api.state.addAll({
          'phase': 'IDLE',
          'watchReady': false,
          'pairId': _token,
          'capabilities': {
            'platform': 'linux',
            'operationalIds': true,
            'features': {'softwareUpdates': true, 'telemetry': true},
          },
        });
        await observe();
        expect(await transport.invoke('rebootWatch'), {
          'status': 'UNAVAILABLE',
        });
        expect(await transport.invoke('listWatchSysdiagnose'), {
          'status': 'UNAVAILABLE',
        });
        expect(await transport.invoke('collectWatchSysdiagnose'), {
          'status': 'UNAVAILABLE',
        });
        expect(await transport.invoke('readSoftwareUpdateTerms'), {
          'status': 'UNAVAILABLE',
        });

        // Connected snapshot forwards serialNumber, bluetoothAddress, wifiAddress, and sysdiagnose inventory.
        api.state.addAll({
          'phase': 'OPERATIONAL',
          'watchReady': true,
          'pairId': _token,
          'serialNumber': 'G99DESK123',
          'bluetoothAddress': '11:22:33:44:55:66',
          'wifiAddress': 'AA:BB:CC:DD:EE:FF',
          'sysdiagnoseObservedAt': 1750000005000,
          'sysdiagnoseEntryCount': 2,
          'sysdiagnoseArchives': [
            'sysdiagnose_desktop_1.tar.gz',
            '../evil.tar.gz',
            'sysdiagnose_desktop_2.tar.gz',
          ],
          'softwareUpdate': {
            'pairId': _token,
            'epoch': epoch,
            'known': true,
            'phase': 'AVAILABLE',
            'observedAt': 1750000005000,
            'scanCompleted': true,
            'installAttempted': false,
            'stalled': false,
            'termsAccepted': false,
            'termsAvailable': true,
            'targetVersion': '27.0.1',
            'targetBuild': '24R365',
          },
        });
        await observe();

        expect(bridge.currentDevice.serialNumber, 'G99DESK123');
        expect(bridge.currentDevice.bluetoothAddress, '11:22:33:44:55:66');
        expect(bridge.currentDevice.wifiAddress, 'AA:BB:CC:DD:EE:FF');
        expect(bridge.sysdiagnose.observedAt, 1750000005000);
        expect(bridge.sysdiagnose.entryCount, 2);
        expect(bridge.sysdiagnose.archives, [
          'sysdiagnose_desktop_1.tar.gz',
          'sysdiagnose_desktop_2.tar.gz',
        ]);
        expect(bridge.softwareUpdate.termsAvailable, isTrue);

        // readSoftwareUpdateTerms reaches Rust CoreApi and decodes terms String.
        expect(
          await bridge.readSoftwareUpdateTerms(bridge.softwareUpdate),
          'Desktop OTA License Text',
        );
        expect(api.commands.last, {
          'method': 'readSoftwareUpdateTerms',
          'pairId': _token,
          'epoch': epoch,
          'build': '24R365',
        });

        // rebootWatch, listWatchSysdiagnose, collectWatchSysdiagnose forward pairId & epoch.
        expect(await bridge.rebootWatch(), 'QUEUED');
        expect(api.commands.last, {
          'method': 'rebootWatch',
          'pairId': _token,
          'epoch': epoch,
        });
        expect(await bridge.listWatchSysdiagnose(), 'QUEUED');
        expect(api.commands.last, {
          'method': 'listWatchSysdiagnose',
          'pairId': _token,
          'epoch': epoch,
        });
        expect(await bridge.collectWatchSysdiagnose(), 'QUEUED');
        expect(api.commands.last, {
          'method': 'collectWatchSysdiagnose',
          'pairId': _token,
          'epoch': epoch,
        });

        // Disconnect clears hardware properties and sysdiagnose inventory.
        api.state.addAll({'phase': 'IDLE', 'watchReady': false});
        await observe();
        expect(bridge.currentDevice.serialNumber, '—');
        expect(bridge.currentDevice.bluetoothAddress, '—');
        expect(bridge.currentDevice.wifiAddress, '—');
        expect(bridge.sysdiagnose.observed, isFalse);
        expect(bridge.sysdiagnose.archives, isEmpty);
      },
    );
  });

  group('Desktop connection and notification UI', () {
    testWidgets(
      'Adapter picker selects a controller, refreshes and locks during a session at compact width',
      tags: ['widget'],
      (tester) async {
        tester.view.physicalSize = const Size(360, 640);
        tester.view.devicePixelRatio = 1;
        addTearDown(tester.view.resetPhysicalSize);
        addTearDown(tester.view.resetDevicePixelRatio);
        adapters();
        await tester.runAsync(observe);
        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: SafeArea(
                child: ListView(
                  children: [BluetoothAdapterSection(connection: connection)],
                ),
              ),
            ),
          ),
        );
        await tester.tap(
          find.byKey(const ValueKey('bluetooth-adapter-aa:bb:cc:dd:ee:02')),
        );
        await tester.pump();
        await tester.runAsync(observe);
        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: SafeArea(
                child: ListView(
                  children: [BluetoothAdapterSection(connection: connection)],
                ),
              ),
            ),
          ),
        );
        expect(find.byIcon(CupertinoIcons.check_mark), findsOneWidget);
        await tester.tap(find.text('Refresh Adapters'));
        await tester.pump();
        expect(api.commands.last, {'method': 'refreshAdapters'});
        final before = api.commands.length;
        api.state['adapterSelectionBusy'] = true;
        await tester.runAsync(observe);
        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: SafeArea(
                child: ListView(
                  children: [BluetoothAdapterSection(connection: connection)],
                ),
              ),
            ),
          ),
        );
        expect(
          find.text(
            'Disconnect your Watch before changing the Bluetooth adapter.',
          ),
          findsOneWidget,
        );
        await tester.tap(find.text('Built-in'));
        await tester.pump();
        expect(api.commands.length, before);
        expect(tester.takeException(), isNull);
      },
    );

    for (final size in [const Size(1040, 760), const Size(740, 560)]) {
      testWidgets(
        'Shared phone UI on Mac at $size; scan and PIN use the common screens',
        tags: ['widget'],
        (tester) async {
          tester.view.physicalSize = size;
          tester.view.devicePixelRatio = 1;
          addTearDown(tester.view.resetPhysicalSize);
          addTearDown(tester.view.resetDevicePixelRatio);
          SharedPreferences.setMockInitialValues({});
          final storage = SettingsStorage(
            await SharedPreferences.getInstance(),
          );
          await tester.pumpWidget(
            CompanionScope(
              storage: storage,
              bridgeFactory: () => bridge,
              faceApiFactory: NoNetworkWatchFaceApi.new,
              child: const AppleWatchCompanionApp(),
            ),
          );
          await tester.pump(const Duration(milliseconds: 200));
          expect(find.text('My Watch'), findsWidgets);
          expect(find.text('Face Gallery'), findsNothing);
          expect(find.text('Discover'), findsWidgets);
          expect(
            tester
                .widget<LiquidGlassTabBar>(find.byType(LiquidGlassTabBar))
                .items,
            hasLength(2),
          );
          await tester.tap(find.text('All Watches'));
          await tester.pumpAndSettle();
          expect(find.text('Pair with Camera'), findsNothing);
          expect(find.text('No paired watch'), findsOneWidget);
          await tester.ensureVisible(find.text('Find a Watch'));
          await tester.tap(find.text('Find a Watch'));
          await tester.pump();
          expect(api.commands.last['method'], 'scan');
          _setDiscovering(api);
          await tester.runAsync(observe);
          await tester.pump();
          expect(connection.state.discoveredWatches.single.token, _token);
          await tester.ensureVisible(find.text('Apple Watch Ultra 2'));
          expect(find.textContaining('Apple Watch Ultra 2'), findsWidgets);
          expect(find.text('Pair with Camera'), findsNothing);
          // Only an observed native challenge reveals the existing phone PIN form.
          api.state.addAll({
            'phase': 'PIN_REQUIRED',
            'pinRequired': true,
            'capabilities': {'discovery': true, 'pairing': true},
          });
          await tester.runAsync(observe);
          await tester.pump();
          await tester.ensureVisible(find.byType(CupertinoTextField));
          await tester.enterText(find.byType(CupertinoTextField), '123456');
          await tester.pump();
          await tester.ensureVisible(find.text('Send code'));
          await tester.tap(find.text('Send code'));
          await tester.pump();
          expect(api.commands.last, {'method': 'submitPin', 'pin': '123456'});
          expect(
            tester
                .widget<CupertinoTextField>(find.byType(CupertinoTextField))
                .controller!
                .text,
            '',
          );
          expect(connection.state.connected, isFalse);
          expect(tester.takeException(), isNull);
          await tester.pumpWidget(const SizedBox());
          await tester.pump();
          expect(api.commands.where((c) => c['method'] == 'stop').length, 1);
        },
      );
    }

    testWidgets(
      'Desktop Connect Watch button stays enabled after Disconnect when adapterSelectionStatus is READY and adapterState is UNKNOWN',
      tags: ['widget'],
      (tester) async {
        adapters(status: 'READY');
        api.state.addAll({
          'phase': 'IDLE',
          'adapterState': 'UNKNOWN',
          'pairId': _token,
          'activationConfirmed': true,
          'operationalEligible': true,
        });
        await tester.runAsync(observe);
        api.calls.clear();

        expect(connection.state.bluetoothPermission, isFalse);
        expect(connection.state.bluetoothReady, isTrue);
        expect(connection.state.canConnect, isTrue);

        await tester.pumpWidget(
          ChangeNotifierProvider<WatchConnectionProvider>.value(
            value: connection,
            child: const CupertinoApp(home: WatchConnectionScreen()),
          ),
        );
        await tester.pump();

        final connectFinder = find.text('Connect');
        expect(connectFinder, findsOneWidget);
        await tester.ensureVisible(connectFinder);
        await tester.tap(connectFinder);
        await tester.pump();
        expect(api.commands.last, {'method': 'resume'});

        // When adapter becomes MISSING, Connect Watch must disable again.
        api.state['adapterSelectionStatus'] = 'MISSING';
        await tester.runAsync(observe);
        await tester.pump();
        expect(connection.state.bluetoothReady, isFalse);
        expect(connection.state.canConnect, isFalse);
        final button = tester.widget<CupertinoButton>(
          find.ancestor(
            of: connectFinder,
            matching: find.byType(CupertinoButton),
          ),
        );
        expect(button.onPressed, isNull);
      },
    );

    testWidgets(
      'Desktop NotificationsScreen hides Android forwarding controls, renders Watch settings & diagnostics, and updates LiveTestStatusDialog on APP_ACK_RECEIVED',
      tags: ['widget'],
      (tester) async {
        SharedPreferences.setMockInitialValues({});
        final storage = SettingsStorage(await SharedPreferences.getInstance());
        const reqId = '22222222-3333-4444-8555-666666666666';

        api.onCommand = (request) {
          if (request['method'] == 'sendNotification') {
            return {'status': 'QUEUED', 'requestId': reqId};
          }
          if (request['method'] == 'notificationDiagnostics') {
            return {
              'status': 'OK',
              'lastLightsObservedMs': 1750000002000,
              'lastLightsPlayed': true,
              'entries': [
                {
                  'timestampMs': 1750000002000,
                  'sectionId': 'com.whatsapp',
                  'kind': 'LIGHTS_PLAYED',
                  'detailCode': 'lights_played',
                },
              ],
            };
          }
          return null;
        };

        api.state.addAll({
          'epoch': 1,
          'phase': 'OPERATIONAL',
          'watchReady': true,
          'pairId': _token,
          'capabilities': {
            'platform': 'linux',
            'operationalIds': true,
            'features': {'watchSettings': true, 'watchNotifications': true},
          },
          'watchSetting_NOTIFICATION_INDICATOR': false,
          'watchSetting_NOTIFICATION_INDICATOR_observedAt': 1750000001000,
          'watchSetting_NOTIFICATION_SHOW_PREVIEWS': true,
          'watchSetting_NOTIFICATION_SHOW_PREVIEWS_observedAt': 1750000001001,
          'watchSetting_NOTIFICATION_PRIVACY': true,
          'watchSetting_NOTIFICATION_PRIVACY_observedAt': 1750000001002,
          'watchSetting_COVER_TO_MUTE': false,
          'watchSetting_COVER_TO_MUTE_observedAt': 1750000001003,
          'lastLightsObservedMs': 1750000002000,
          'lastLightsPlayed': true,
        });

        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        addTearDown(provider.dispose);

        await tester.runAsync(observe);
        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: const CupertinoApp(home: NotificationsScreen()),
          ),
        );
        await tester.pumpAndSettle();

        // Android-only NotificationListener forwarding UI & catalog fetch must stay absent on Desktop.
        expect(
          api.commands.any((c) => c['method'] == 'listNotificationApps'),
          isFalse,
        );
        expect(
          find.text(
            'Connect to an updated Android Bridge to configure forwarding.',
          ),
          findsNothing,
        );
        expect(find.text('Allow Notification Access'), findsNothing);
        expect(find.text('Forward Phone Notifications'), findsNothing);

        // Watch-native notification settings, test notification, and diagnostics are visible.
        expect(find.text('Notification Indicator'), findsOneWidget);
        expect(find.text('Cover to Mute'), findsOneWidget);
        await tester.scrollUntilVisible(
          find.text('Recent Delivery Diagnostics'),
          200,
          scrollable: find.byType(Scrollable).first,
        );
        expect(find.text('Send Test Notification'), findsOneWidget);
        expect(find.text('Recent Delivery Diagnostics'), findsOneWidget);

        // Tap Send Test Notification -> opens LiveTestStatusDialog in QUEUED -> transitions to APP_ACK_RECEIVED!
        await tester.ensureVisible(find.text('Send Test Notification'));
        await tester.tap(find.text('Send Test Notification'));
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));
        expect(find.text('Notification Queued'), findsOneWidget);

        api.state['operationStatuses'] = [
          {'seq': 1, 'requestId': reqId, 'status': 'APP_ACK_RECEIVED'},
        ];
        await tester.runAsync(observe);
        await tester.pumpAndSettle();
        expect(find.text('Delivered to Apple Watch'), findsOneWidget);
        expect(find.byType(CupertinoActivityIndicator), findsNothing);
        await tester.tap(find.text('OK'));
        await tester.pumpAndSettle();
        await tester.pumpWidget(const SizedBox());
      },
    );
  });
}
