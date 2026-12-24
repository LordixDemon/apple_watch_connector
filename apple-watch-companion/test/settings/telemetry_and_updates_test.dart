import 'dart:async';
import 'dart:convert';
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/software_update_state.dart';
import 'package:apple_watch_companion/models/watch_device.dart';
import 'package:apple_watch_companion/models/watch_features.dart';
import 'package:apple_watch_companion/models/watch_telemetry.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/about_device_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/software_update_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/storage_screen.dart';
import 'package:apple_watch_companion/services/bridge_observation.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/widgets/ios_nav_bar.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'package:apple_watch_companion/widgets/watch_telemetry_panel.dart';
import '../support/channel_mocks.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_watch_face_api.dart';

class _SnapshotBridge extends WatchBridgeService {
  _SnapshotBridge() : super(events: const Stream.empty());
  // This fixture exposes one fixed snapshot, independent of platform stream closure.
  @override
  Stream<BridgeObservation> get observationStream => const Stream.empty();
  @override
  WatchDevice get currentDevice => WatchDevice.unknown().copyWith(
    isConnected: true,
    telemetry: WatchTelemetry(
      observedAt: DateTime.now().millisecondsSinceEpoch,
      batteryLevel: 64,
      availableStorageBytes: 12345678901,
      numberOfApps: 42,
      numberOfSongs: 0,
    ),
  );
}

class _UpdateBridge extends WatchBridgeService {
  final SoftwareUpdateState state;
  final calls = <String>[];
  _UpdateBridge(this.state) : super(events: const Stream.empty());
  @override
  SoftwareUpdateState get softwareUpdate => state;
  @override
  Future<String> updateSoftware(
    String method,
    SoftwareUpdateState baseline,
  ) async {
    calls.add(method);
    return 'QUEUED';
  }
}

const _pair = '11111111-1111-4111-8111-111111111111';
const _epoch = '22222222-2222-4222-8222-222222222222';

Map<String, dynamic> _nativeUpdate({String phase = 'AVAILABLE'}) => {
  'pairId': _pair,
  'epoch': _epoch,
  'known': true,
  'phase': phase,
  'observedAt': 100000,
  'scanCompleted': true,
  'installAttempted': false,
  'stalled': false,
  'termsAccepted': true,
  'installedVersion': '26.2',
  'installedBuild': '23S303',
  'targetVersion': '27.0.1',
  'targetBuild': '24R365',
  'downloadBytes': 1000000,
  'requiredSpaceBytes': 2000000,
  'progress': null,
  'errorCode': null,
};

Map<String, dynamic> _updateBridgePayload(Map update) => {
  'features': {'softwareUpdates': true},
  'connected': true,
  'pairId': _pair,
  'faceCollectionEpoch': _epoch,
  'softwareUpdate': update,
};

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    Strings.resetToDefault();
  });

  tearDown(Strings.resetToDefault);

  group('WatchTelemetry model and storage', () {
    test(
      'About snapshot preserves zero and clears absent scalars without defaults',
      tags: ['unit'],
      () {
        final data = WatchTelemetry.fromBridge({
          'connected': true,
          'aboutObservedAt': 1000,
          'batteryLevel': 0,
          'chargingObserved': true,
          'isCharging': false,
          'availableStorageBytes': 12345678901,
          'numberOfApps': 42,
          'numberOfSongs': 0,
        });
        expect(data.batteryLevel, 0);
        expect(data.isCharging, false);
        expect(data.availableStorageBytes, 12345678901);
        expect(data.numberOfSongs, 0);
        expect(data.numberOfPhotos, isNull);
        expect(data.userDeletableSpaceBytes, isNull);
        expect(
          WatchTelemetry.fromBridge({
            'connected': true,
            'aboutObservedAt': 1001,
          }).availableStorageBytes,
          isNull,
        );
        expect(
          WatchTelemetry.fromBridge({
            'connected': false,
            'aboutObservedAt': 1001,
            'batteryLevel': 99,
          }).batteryLevel,
          isNull,
        );
      },
    );

    test(
      'Freshness uses the actual reading time and rejects invalid scalars',
      tags: ['unit'],
      () {
        final now = DateTime.fromMillisecondsSinceEpoch(1000000);
        expect(
          const WatchTelemetry(observedAt: 1000000).isFreshAt(now),
          isTrue,
        );
        expect(
          const WatchTelemetry(observedAt: 700000).isFreshAt(now),
          isFalse,
        );
        expect(
          const WatchTelemetry(observedAt: 1000001).isFreshAt(now),
          isFalse,
        );
        final data = WatchTelemetry.fromBridge({
          'connected': true,
          'aboutObservedAt': 1000,
          'batteryLevel': 101,
          'chargingObserved': false,
          'isCharging': true,
          'numberOfApps': -1,
          'numberOfSongs': '3',
          'numberOfPhotos': 1.2,
        });
        expect(data.batteryLevel, isNull);
        expect(data.isCharging, isNull);
        expect(data.numberOfApps, isNull);
        expect(data.numberOfSongs, isNull);
        expect(data.numberOfPhotos, isNull);
        expect(
          WatchTelemetry.fromBridge({
            'connected': true,
            'aboutObservedAt': 9223372036854775807,
          }).observedAt,
          isNull,
        );
        expect(WatchTelemetry.formatBytes(null), '—');
        expect(WatchTelemetry.formatBytes(0), '0 B');
        expect(WatchTelemetry.formatBytes(12345678901), "12.3 GB");
      },
    );

    test(
      'Cached telemetry cannot resurrect connection or fabricated charge after restart',
      tags: ['unit'],
      () async {
        SharedPreferences.setMockInitialValues({
          'aw_device_v1': jsonEncode({
            'batteryLevel': 88,
            'isCharging': true,
            'isConnected': true,
          }),
        });
        final storage = SettingsStorage(await SharedPreferences.getInstance());
        final device = storage.loadDevice()!;
        expect(device.batteryLevel, -1);
        expect(device.isConnected, isFalse);
        expect(device.telemetry.observedAt, isNull);
        await storage.saveDevice(device);
        expect(storage.loadDevice()!.batteryLevel, -1);
      },
    );

    test(
      'Native snapshots replace rather than merge when fields disappear',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        var next = bridge.deviceStream.first;
        events.add({
          'type': 'connection',
          'data': {
            'connected': true,
            'aboutObservedAt': 1000,
            'batteryLevel': 77,
            'availableStorageBytes': 12345,
            'chargingObserved': true,
            'isCharging': true,
          },
        });
        expect((await next).telemetry.availableStorageBytes, 12345);
        next = bridge.deviceStream.first;
        events.add({
          'type': 'connection',
          'data': {
            'connected': true,
            'aboutObservedAt': 1001,
            'batteryLevel': 76,
          },
        });
        final replacement = await next;
        expect(replacement.telemetry.availableStorageBytes, isNull);
        expect(replacement.telemetry.isCharging, isNull);
        mockBridgeChannel((_) async => {'status': 'QUEUED'});
        expect(await bridge.refreshDeviceInfo(), 'QUEUED');
        expect(bridge.currentDevice.telemetry.observedAt, 1001);
        bridge.dispose();
        await events.close();
      },
    );
  });

  group('SoftwareUpdateState contract', () {
    test(
      'Android JSON and Rust observations use one contract',
      tags: ['unit'],
      () {
        final value = _nativeUpdate();
        final desktop = SoftwareUpdateState.fromBridge(
          _updateBridgePayload(value),
        );
        final android = SoftwareUpdateState.fromBridge({
          ..._updateBridgePayload(value),
          'softwareUpdate': null,
          'softwareUpdateJson': jsonEncode(value),
        });
        expect(desktop.targetBuild, android.targetBuild);
        expect(android.canDownload(100001), isTrue);
        expect(android.canInstall(100001), isFalse);
      },
    );

    test(
      'disconnect, wrong pair, wrong epoch and invalid phases cannot enable updates',
      tags: ['unit'],
      () {
        for (final data in [
          {..._updateBridgePayload(_nativeUpdate()), 'connected': false},
          _updateBridgePayload({..._nativeUpdate(), 'pairId': _epoch}),
          _updateBridgePayload({..._nativeUpdate(), 'epoch': _pair}),
          _updateBridgePayload(_nativeUpdate(phase: 'APPLIED')),
          {
            ..._updateBridgePayload(_nativeUpdate()),
            'features': <String, bool>{},
          },
        ]) {
          final state = SoftwareUpdateState.fromBridge(data);
          expect(state.canQuery, isFalse);
          expect(state.canDownload(100001), isFalse);
        }
      },
    );

    test(
      'prepared, accepted, fresh, unattempted and different build are required',
      tags: ['unit'],
      () {
        final value = _nativeUpdate(phase: 'PREPARED');
        expect(
          SoftwareUpdateState.fromBridge(
            _updateBridgePayload(value),
          ).canInstall(100001),
          isTrue,
        );
        for (final changed in [
          {...value, 'installAttempted': true},
          {...value, 'termsAccepted': false},
          {...value, 'installedBuild': '24R365'},
          {...value, 'known': false},
          {...value, 'observedAt': 1},
        ]) {
          expect(
            SoftwareUpdateState.fromBridge(
              _updateBridgePayload(changed),
            ).canInstall(100001),
            isFalse,
          );
        }
      },
    );

    test('restart barrier cannot imply a completed update', tags: ['unit'], () {
      final restart = SoftwareUpdateState.fromBridge(
        _updateBridgePayload(_nativeUpdate(phase: 'VERIFYING_RESTART')),
      );
      expect(restart.phase, 'VERIFYING_RESTART');
      expect(restart.canInstall(100001), isFalse);
      expect(
        SoftwareUpdateState.fromBridge(
          _updateBridgePayload(_nativeUpdate(phase: 'COMPLETE')),
        ).known,
        isFalse,
      );
      final completed = {
        ..._nativeUpdate(phase: 'COMPLETE'),
        'installedBuild': '24R365',
      };
      expect(
        SoftwareUpdateState.fromBridge(_updateBridgePayload(completed)).phase,
        'COMPLETE',
      );
    });

    test(
      'malformed, oversized and nonfinite data are rejected',
      tags: ['unit'],
      () {
        for (final value in [
          {..._nativeUpdate(), 'progress': double.nan},
          {..._nativeUpdate(), 'progress': 1.01},
          {..._nativeUpdate(), 'targetBuild': '24R365\nUPDATE_INSTALL'},
          {..._nativeUpdate(), 'downloadBytes': -1},
          {..._nativeUpdate(), 'stalled': 'false'},
          {..._nativeUpdate(), 'observedAt': 1.5},
        ]) {
          expect(
            SoftwareUpdateState.fromBridge(_updateBridgePayload(value)).known,
            isFalse,
          );
        }
        expect(
          SoftwareUpdateState.fromBridge({
            ..._updateBridgePayload(_nativeUpdate()),
            'softwareUpdateJson': '{invalid',
          }).known,
          isFalse,
        );
        expect(
          SoftwareUpdateState.fromBridge({
            ..._updateBridgePayload(_nativeUpdate()),
            'softwareUpdate': null,
            'softwareUpdateJson': 'x' * 8193,
          }).known,
          isFalse,
        );
      },
    );

    test(
      'initial authenticated epoch can query without claiming an update',
      tags: ['unit'],
      () {
        final state = SoftwareUpdateState.fromBridge(
          _updateBridgePayload({
            ..._nativeUpdate(phase: 'UNKNOWN'),
            'known': false,
            'observedAt': 0,
            'scanCompleted': false,
          }),
        );
        expect(state.canQuery, isTrue);
        expect(state.canDownload(100001), isFalse);
        expect(
          WatchFeatures.featureForCommand('installSoftwareUpdate'),
          'softwareUpdates',
        );
        expect(
          WatchFeatures.featureForCommand('readSoftwareUpdateTerms'),
          'softwareUpdates',
        );
      },
    );

    test(
      'readSoftwareUpdateTerms decodes Android termsUtf8, Desktop terms, and rejects invalid UTF-8 or stale baseline',
      tags: ['unit'],
      () async {
        var nextReceipt = <String, dynamic>{
          'status': 'OK',
          'termsUtf8': Uint8List.fromList(utf8.encode('Apple watchOS Terms')),
        };
        final transport = FakeBridgeTransport(
          onInvoke: (method, arguments) async => nextReceipt,
        );
        final bridge = WatchBridgeService(transport: transport);
        transport.publishConnection(
          _updateBridgePayload({
            ..._nativeUpdate(phase: 'AVAILABLE'),
            'termsAccepted': false,
            'termsAvailable': true,
          }),
        );
        await Future<void>.delayed(Duration.zero);

        final baseline = bridge.softwareUpdate;
        expect(baseline.termsAvailable, isTrue);
        expect(
          baseline ==
              SoftwareUpdateState.fromBridge(
                _updateBridgePayload({
                  ..._nativeUpdate(phase: 'AVAILABLE'),
                  'termsAccepted': false,
                  'termsAvailable': false,
                }),
              ),
          isFalse,
        );

        // Android Uint8List termsUtf8 path.
        expect(
          await bridge.readSoftwareUpdateTerms(baseline),
          'Apple watchOS Terms',
        );
        expect(transport.calls.last.method, 'readSoftwareUpdateTerms');
        expect(transport.calls.last.arguments, {
          'pairId': _pair,
          'epoch': _epoch,
          'build': '24R365',
        });

        // Malformed UTF-8 must fail closed -> null.
        nextReceipt = {
          'status': 'OK',
          'termsUtf8': Uint8List.fromList([0xFF, 0xFE, 0xFD]),
        };
        expect(await bridge.readSoftwareUpdateTerms(baseline), isNull);

        // Desktop String terms path.
        nextReceipt = {'status': 'OK', 'terms': 'Desktop watchOS Terms'};
        expect(
          await bridge.readSoftwareUpdateTerms(baseline),
          'Desktop watchOS Terms',
        );

        // Non-OK status -> null.
        nextReceipt = {'status': 'UNAVAILABLE'};
        expect(await bridge.readSoftwareUpdateTerms(baseline), isNull);

        // Mismatched baseline epoch -> never invokes transport.
        final callsBeforeStale = transport.calls.length;
        final stale = SoftwareUpdateState(
          available: true,
          connected: true,
          pair: _pair,
          epoch: '33333333-3333-4333-8333-333333333333',
          targetBuild: '24R365',
        );
        expect(await bridge.readSoftwareUpdateTerms(stale), isNull);
        expect(transport.calls.length, callsBeforeStale);

        // watchOS 5 has no on-watch Software Update menu; watchOS 6+ does.
        expect(
          SoftwareUpdateState.fromBridge(
            _updateBridgePayload({
              ..._nativeUpdate(phase: 'AVAILABLE'),
              'installedVersion': '5.3',
            }),
          ).supportsOnWatchSoftwareUpdate,
          isFalse,
        );
        expect(
          SoftwareUpdateState.fromBridge(
            _updateBridgePayload({
              ..._nativeUpdate(phase: 'AVAILABLE'),
              'installedVersion': '6.0',
            }),
          ).supportsOnWatchSoftwareUpdate,
          isTrue,
        );
        expect(
          SoftwareUpdateState.fromBridge(
            _updateBridgePayload(_nativeUpdate(phase: 'AVAILABLE')),
          ).supportsOnWatchSoftwareUpdate,
          isTrue,
        );

        bridge.dispose();
        await transport.close();
      },
    );
  });

  group('Telemetry, Storage, About, and Software Update UI', () {
    testWidgets(
      'Queued refresh stays pending until actual newer data or timeout',
      tags: ['widget'],
      (tester) async {
        var now = DateTime.fromMillisecondsSinceEpoch(1000000);
        var telemetry = const WatchTelemetry(
          observedAt: 999999,
          batteryLevel: 75,
        );
        var calls = 0;
        Widget panel() => CupertinoApp(
          home: CupertinoPageScaffold(
            child: WatchTelemetryPanel(
              telemetry: telemetry,
              connected: true,
              clock: () => now,
              refresh: () async {
                calls++;
                return 'QUEUED';
              },
            ),
          ),
        );
        await tester.pumpWidget(panel());
        await tester.tap(find.text("Refresh Data"));
        await tester.pump();
        expect(calls, 1);
        expect(find.text("Waiting for watch reply…"), findsOneWidget);
        expect(find.text("Data updated"), findsNothing);
        await tester.pumpWidget(panel());
        expect(calls, 1);
        telemetry = const WatchTelemetry(
          observedAt: 1000001,
          batteryLevel: 74,
          isCharging: false,
        );
        now = DateTime.fromMillisecondsSinceEpoch(1000001);
        await tester.pumpWidget(panel());
        expect(find.text("Data updated"), findsOneWidget);
        await tester.tap(find.text("Refresh Data"));
        await tester.pump();
        now = now.add(const Duration(seconds: 60));
        await tester.pump(const Duration(seconds: 60));
        expect(
          find.text("The watch has not replied yet. Refresh again."),
          findsOneWidget,
        );
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'Stale reading is labelled and refresh unavailable offline',
      tags: ['widget'],
      (tester) async {
        var now = DateTime.fromMillisecondsSinceEpoch(1000000);
        Widget panel(bool connected) => CupertinoApp(
          home: CupertinoPageScaffold(
            child: WatchTelemetryPanel(
              telemetry: const WatchTelemetry(
                observedAt: 1000000,
                batteryLevel: 100,
              ),
              connected: connected,
              clock: () => now,
              refresh: () async => throw StateError('unavailable'),
            ),
          ),
        );
        await tester.pumpWidget(panel(true));
        expect(find.textContaining("Battery: 100%"), findsOneWidget);
        now = now.add(const Duration(minutes: 5));
        await tester.pump(const Duration(minutes: 5));
        expect(find.textContaining("Data is stale"), findsOneWidget);
        expect(find.textContaining("Last battery: 100%"), findsOneWidget);
        await tester.tap(find.text("Refresh Data"));
        await tester.pump();
        expect(find.text("Could not send request"), findsOneWidget);
        await tester.pumpWidget(panel(false));
        expect(find.text("No connection to watch"), findsOneWidget);
        expect(
          tester
              .widget<CupertinoButton>(find.byType(CupertinoButton))
              .onPressed,
          isNull,
        );
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'Storage screen renders native counts and no fabricated capacity breakdown',
      tags: ['widget'],
      (tester) async {
        final prefs = await SharedPreferences.getInstance();
        final bridge = _SnapshotBridge();
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: const CupertinoApp(home: StorageScreen()),
          ),
        );
        await tester.pump();
        expect(find.text("12.3 GB"), findsOneWidget);
        expect(find.text('42'), findsOneWidget);
        expect(find.text('0'), findsOneWidget);
        expect(find.text('—'), findsWidgets);
        expect(find.textContaining("of 64 GB"), findsNothing);
        expect(find.text("3.8 GB"), findsNothing);
        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox());
        provider.dispose();
        bridge.dispose();
      },
    );

    testWidgets(
      'AboutDeviceScreen hides unknown fields and copies identifiers',
      tags: ['widget'],
      (tester) async {
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
            .setMockMethodCallHandler(SystemChannels.platform, (call) async {
              if (call.method == 'Clipboard.setData') return null;
              return null;
            });
        addTearDown(
          () => TestDefaultBinaryMessengerBinding
              .instance
              .defaultBinaryMessenger
              .setMockMethodCallHandler(SystemChannels.platform, null),
        );

        final transport = FakeBridgeTransport();
        final bridge = WatchBridgeService(transport: transport);
        final storage = SettingsStorage(await SharedPreferences.getInstance());
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'pairId': 'pair-abc',
          'productType': 'Watch7,5',
          'buildVersion': '23S303',
        });

        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: const CupertinoApp(home: AboutDeviceScreen()),
          ),
        );
        await tester.pump();
        await tester.pump();

        expect(find.text('23S303'), findsOneWidget);
        expect(find.text('Network Addresses'), findsNothing);
        expect(find.text('Serial Number'), findsNothing);

        await tester.tap(find.text('23S303'));
        await tester.pump();
        expect(find.text('Copied: watchOS Version'), findsOneWidget);

        await tester.pumpWidget(const SizedBox());
        await tester.pump();
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    testWidgets(
      'waiting screen cannot manufacture up-to-date status after a timer',
      tags: ['widget'],
      (tester) async {
        final service = _UpdateBridge(
          const SoftwareUpdateState(available: true, connected: true),
        );
        final provider = WatchProvider(
          storage: SettingsStorage(await SharedPreferences.getInstance()),
          bridge: service,
          apiService: NoNetworkWatchFaceApi(),
        );
        await tester.pumpWidget(
          ChangeNotifierProvider.value(
            value: provider,
            child: const CupertinoApp(home: SoftwareUpdateScreen()),
          ),
        );
        await tester.pump(const Duration(seconds: 3));
        expect(
          find.text("Waiting for the watch's update status."),
          findsOneWidget,
        );
        expect(
          find.text('Your Apple Watch software is up to date.'),
          findsNothing,
        );
        expect(service.calls, isEmpty);
        await tester.pumpWidget(const SizedBox.shrink());
        provider.dispose();
        service.dispose();
      },
    );

    testWidgets(
      'installation is explicit and queue receipt cannot advance native state',
      tags: ['widget'],
      (tester) async {
        final state = SoftwareUpdateState.fromBridge(
          _updateBridgePayload({
            ..._nativeUpdate(phase: 'PREPARED'),
            'observedAt': DateTime.now().millisecondsSinceEpoch,
          }),
        );
        final service = _UpdateBridge(state);
        final provider = WatchProvider(
          storage: SettingsStorage(await SharedPreferences.getInstance()),
          bridge: service,
          apiService: NoNetworkWatchFaceApi(),
        );
        await tester.pumpWidget(
          ChangeNotifierProvider.value(
            value: provider,
            child: const CupertinoApp(home: SoftwareUpdateScreen()),
          ),
        );
        await tester.pump();
        await tester.ensureVisible(find.text('Install Update'));
        await tester.tap(find.text('Install Update'));
        await tester.pumpAndSettle();
        expect(service.calls, ['querySoftwareUpdate']);
        expect(find.textContaining('24R365'), findsWidgets);
        await tester.tap(
          find.widgetWithText(CupertinoDialogAction, 'Install Update'),
        );
        await tester.pumpAndSettle();
        expect(service.calls.last, 'installSoftwareUpdate');
        expect(provider.softwareUpdate.phase, 'PREPARED');
        expect(
          find.text('Request queued. Waiting for confirmation from the watch.'),
          findsOneWidget,
        );
        expect(
          find.text('The watch has confirmed the installed build.'),
          findsNothing,
        );
        await tester.pumpWidget(const SizedBox.shrink());
        provider.dispose();
        service.dispose();
      },
    );

    testWidgets(
      'SoftwareUpdateScreen omits (null) when build is absent and respects custom previousPageTitle',
      tags: ['widget'],
      (tester) async {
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

        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'pairId': _pair,
          'faceCollectionEpoch': _epoch,
          'features': {'softwareUpdates': true},
          'softwareUpdate': {
            'pairId': _pair,
            'epoch': _epoch,
            'known': true,
            'phase': 'AVAILABLE',
            'targetVersion': '11.4',
            'observedAt': DateTime.now().millisecondsSinceEpoch,
            'scanCompleted': true,
            'installAttempted': false,
            'stalled': false,
            'termsAccepted': false,
          },
        });

        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: const CupertinoApp(
              home: SoftwareUpdateScreen(previousPageTitle: 'Discover'),
            ),
          ),
        );
        await tester.pump();
        await tester.pump();

        expect(find.text('watchOS 11.4'), findsOneWidget);
        expect(find.textContaining('null'), findsNothing);
        final navBar = tester.widget<Ios26NavigationBar>(
          find.byType(Ios26NavigationBar),
        );
        expect(navBar.previousPageTitle, 'Discover');

        await tester.pumpWidget(const SizedBox());
        await tester.pump();
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    testWidgets(
      'AboutDeviceScreen displays real serialNumber, bluetoothAddress, and wifiAddress from BridgeObservation',
      tags: ['widget'],
      (tester) async {
        final transport = FakeBridgeTransport();
        final bridge = WatchBridgeService(transport: transport);
        final storage = SettingsStorage(await SharedPreferences.getInstance());
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'pairId': _pair,
          'productType': 'Watch7,5',
          'buildVersion': '23S303',
          'serialNumber': 'G99XY12345',
          'bluetoothAddress': 'AA:BB:CC:DD:EE:01',
          'wifiAddress': 'AA:BB:CC:DD:EE:02',
        });

        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: const CupertinoApp(home: AboutDeviceScreen()),
          ),
        );
        await tester.pump();
        await tester.pump();

        expect(find.text('Serial Number'), findsOneWidget);
        expect(find.text('G99XY12345'), findsOneWidget);
        expect(find.text('Network Addresses'), findsOneWidget);
        expect(find.text('AA:BB:CC:DD:EE:01'), findsOneWidget);
        expect(find.text('AA:BB:CC:DD:EE:02'), findsOneWidget);

        await tester.pumpWidget(const SizedBox());
        await tester.pump();
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    testWidgets(
      'SoftwareUpdateScreen reads terms via IPC, displays viewer, and queues acceptSoftwareUpdateTerms on Agree',
      tags: ['widget'],
      (tester) async {
        String? termsResponse = 'Apple Watch Software License Agreement';
        final transport = FakeBridgeTransport(
          onInvoke: (method, arguments) async {
            if (method == 'readSoftwareUpdateTerms') {
              final text = termsResponse;
              if (text == null) return {'status': 'UNAVAILABLE'};
              return {
                'status': 'OK',
                'termsUtf8': Uint8List.fromList(utf8.encode(text)),
              };
            }
            return {'status': 'QUEUED'};
          },
        );
        final bridge = WatchBridgeService(transport: transport);
        final storage = SettingsStorage(await SharedPreferences.getInstance());
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

        transport.publishConnection(
          _updateBridgePayload({
            ..._nativeUpdate(phase: 'AVAILABLE'),
            'observedAt': DateTime.now().millisecondsSinceEpoch,
            'termsAccepted': false,
            'termsAvailable': true,
          }),
        );

        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: const CupertinoApp(home: SoftwareUpdateScreen()),
          ),
        );
        await tester.pumpAndSettle();

        expect(find.text('Read Terms and Conditions'), findsOneWidget);

        // First test failure path -> shows localized error.
        termsResponse = null;
        await tester.ensureVisible(find.text('Read Terms and Conditions'));
        await tester.tap(find.text('Read Terms and Conditions'));
        await tester.pumpAndSettle();
        expect(
          find.text(
            'Could not load the update agreement. Refresh status and try again.',
          ),
          findsOneWidget,
        );

        // Now return real terms -> opens viewer -> tap Agree -> invokes acceptSoftwareUpdateTerms.
        termsResponse = 'Apple Watch Software License Agreement';
        await tester.tap(find.text('Read Terms and Conditions'));
        await tester.pumpAndSettle();
        expect(find.text('Terms and Conditions'), findsOneWidget);
        expect(
          find.text('Apple Watch Software License Agreement'),
          findsOneWidget,
        );

        await tester.tap(find.text('Agree'));
        await tester.pumpAndSettle();
        expect(
          transport.calls.any(
            (c) =>
                c.method == 'acceptSoftwareUpdateTerms' &&
                c.arguments?['build'] == '24R365',
          ),
          isTrue,
        );

        await tester.pumpWidget(const SizedBox());
        await tester.pump();
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    testWidgets(
      'SoftwareUpdateScreen terms actions clear the floating tab bar and remain tappable',
      tags: ['widget'],
      (tester) async {
        final transport = FakeBridgeTransport(
          onInvoke: (method, arguments) async {
            if (method == 'readSoftwareUpdateTerms') {
              return {
                'status': 'OK',
                'termsUtf8': Uint8List.fromList(
                  utf8.encode('Apple Watch Software License Agreement'),
                ),
              };
            }
            return {'status': 'QUEUED'};
          },
        );
        final bridge = WatchBridgeService(transport: transport);
        final storage = SettingsStorage(await SharedPreferences.getInstance());
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        transport.publishConnection(
          _updateBridgePayload({
            ..._nativeUpdate(phase: 'AVAILABLE'),
            'observedAt': DateTime.now().millisecondsSinceEpoch,
            'termsAccepted': false,
            'termsAvailable': true,
          }),
        );

        var tabBarTaps = 0;
        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: CupertinoApp(
              builder: (context, child) => Stack(
                children: [
                  Positioned.fill(
                    child: LiquidGlassChromeScope(
                      bottomClearance: 106,
                      child: child!,
                    ),
                  ),
                  Positioned(
                    left: 20,
                    right: 20,
                    bottom: 14,
                    height: 62,
                    child: GestureDetector(
                      behavior: HitTestBehavior.opaque,
                      onTap: () => tabBarTaps++,
                      child: const SizedBox.expand(),
                    ),
                  ),
                ],
              ),
              home: const SoftwareUpdateScreen(),
            ),
          ),
        );
        await tester.pumpAndSettle();
        await tester.tap(find.text('Read Terms and Conditions'));
        await tester.pumpAndSettle();

        final agree = find.text('Agree');
        expect(agree, findsOneWidget);
        final agreeRect = tester.getRect(agree);
        expect(
          agreeRect.bottom,
          lessThanOrEqualTo(600 - 14 - 62),
          reason: 'Terms actions must sit above the floating tab bar',
        );
        await tester.tap(agree);
        await tester.pumpAndSettle();
        expect(tabBarTaps, 0);
        expect(
          transport.calls.any(
            (c) =>
                c.method == 'acceptSoftwareUpdateTerms' &&
                c.arguments?['build'] == '24R365',
          ),
          isTrue,
        );

        await tester.pumpWidget(const SizedBox());
        await tester.pump();
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    testWidgets(
      'SoftwareUpdateScreen uses determinate progress ring without continuous spinner during active download',
      tags: ['widget'],
      (tester) async {
        final transport = FakeBridgeTransport(
          onInvoke: (method, arguments) async => {'status': 'QUEUED'},
        );
        final bridge = WatchBridgeService(transport: transport);
        final storage = SettingsStorage(await SharedPreferences.getInstance());
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

        transport.publishConnection(
          _updateBridgePayload({
            ..._nativeUpdate(phase: 'DOWNLOADING_PREPARING'),
            'progress': 0.696,
            'observedAt': DateTime.now().millisecondsSinceEpoch,
          }),
        );

        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: const CupertinoApp(home: SoftwareUpdateScreen()),
          ),
        );
        await tester.pump();
        await tester.pump();

        expect(find.byType(CupertinoActivityIndicator), findsNothing);
        expect(find.byIcon(CupertinoIcons.arrow_down), findsOneWidget);
        expect(find.textContaining('70%'), findsOneWidget);
        expect(tester.binding.hasScheduledFrame, isFalse);

        // Edge values 0.0 and 1.0 paint cleanly with zero continuous tickers.
        for (final edge in [0.0, 1.0]) {
          transport.publishConnection(
            _updateBridgePayload({
              ..._nativeUpdate(phase: 'DOWNLOADING_PREPARING'),
              'progress': edge,
              'observedAt': DateTime.now().millisecondsSinceEpoch,
            }),
          );
          await tester.pump();
          await tester.pump();
          expect(find.byType(CupertinoActivityIndicator), findsNothing);
          expect(tester.binding.hasScheduledFrame, isFalse);
          expect(tester.takeException(), isNull);
        }

        // Indeterminate active phase (CHECKING, progress == null) keeps spinner.
        transport.publishConnection(
          _updateBridgePayload({
            ..._nativeUpdate(phase: 'CHECKING'),
            'progress': null,
            'observedAt': DateTime.now().millisecondsSinceEpoch,
          }),
        );
        await tester.pump();
        await tester.pump();
        expect(find.byType(CupertinoActivityIndicator), findsOneWidget);

        await tester.pumpWidget(const SizedBox());
        await tester.pump();
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );
  });
}
