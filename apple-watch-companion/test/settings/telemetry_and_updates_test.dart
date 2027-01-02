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
import 'package:apple_watch_companion/services/rust/rust_bridge_transport.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/widgets/ios_nav_bar.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'package:apple_watch_companion/widgets/watch_telemetry_panel.dart';
import '../support/channel_mocks.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_core_api.dart';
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

    test(
      'errorDomain and errorDiagnostic enforce UTF-8 byte limits, control-char rejection, and equality/hashCode',
      tags: ['unit'],
      () {
        const diag =
            'Failed to download catalog "https://gdmf.apple.com" C:\\ota ошибка 更新';
        final validMap = {
          ..._nativeUpdate(phase: 'FAILED'),
          'errorCode': 3,
          'errorDomain': 'SUBError',
          'errorDiagnostic': diag,
        };
        final desktop = SoftwareUpdateState.fromBridge(
          _updateBridgePayload(validMap),
        );
        final android = SoftwareUpdateState.fromBridge({
          ..._updateBridgePayload(validMap),
          'softwareUpdate': null,
          'softwareUpdateJson': jsonEncode(validMap),
        });
        expect(desktop.known, isTrue);
        expect(desktop.errorDomain, 'SUBError');
        expect(desktop.errorDiagnostic, diag);
        expect(desktop, equals(android));
        expect(desktop.hashCode, equals(android.hashCode));

        // Equality & hashCode distinguish errorDomain and errorDiagnostic.
        final diffDomain = SoftwareUpdateState.fromBridge(
          _updateBridgePayload({...validMap, 'errorDomain': 'SUBErrorDomain'}),
        );
        final diffDiag = SoftwareUpdateState.fromBridge(
          _updateBridgePayload({...validMap, 'errorDiagnostic': 'other'}),
        );
        expect(desktop, isNot(equals(diffDomain)));
        expect(desktop, isNot(equals(diffDiag)));

        // Exact UTF-8 byte boundaries succeed (128 bytes for errorDomain, 512 bytes for errorDiagnostic).
        final exactDomain128 = 'Ж' * 64; // 64 * 2 = 128 UTF-8 bytes
        final exactDiag512 = '${'中' * 170}ab'; // 170 * 3 + 2 = 512 UTF-8 bytes
        expect(utf8.encode(exactDomain128).length, 128);
        expect(utf8.encode(exactDiag512).length, 512);
        final boundary = SoftwareUpdateState.fromBridge(
          _updateBridgePayload({
            ...validMap,
            'errorDomain': exactDomain128,
            'errorDiagnostic': exactDiag512,
          }),
        );
        expect(boundary.known, isTrue);
        expect(boundary.errorDomain, exactDomain128);
        expect(boundary.errorDiagnostic, exactDiag512);

        // Over-limit UTF-8 bytes, empty strings, wrong types, C0/C1 controls fail closed.
        for (final bad in [
          {...validMap, 'errorDomain': ''},
          {...validMap, 'errorDiagnostic': ''},
          {...validMap, 'errorDomain': 42},
          {...validMap, 'errorDiagnostic': true},
          {...validMap, 'errorDomain': '${'Ж' * 64}a'}, // 129 UTF-8 bytes
          {...validMap, 'errorDiagnostic': '中' * 171}, // 513 UTF-8 bytes (171 chars)
          {...validMap, 'errorDomain': 'SUBError\n'},
          {...validMap, 'errorDomain': 'SUBError\u0085'},
          {...validMap, 'errorDiagnostic': 'bad\x00diag'},
          {...validMap, 'errorDiagnostic': 'bad\x7fdiag'},
          {...validMap, 'errorDiagnostic': 'bad\u0085diag'},
          {...validMap, 'errorDiagnostic': 'bad\u009fdiag'},
        ]) {
          final parsed = SoftwareUpdateState.fromBridge(
            _updateBridgePayload(bad),
          );
          expect(parsed.known, isFalse, reason: 'should reject $bad');
          expect(parsed.errorDomain, isNull);
          expect(parsed.errorDiagnostic, isNull);
        }
      },
    );

    test(
      'resetSoftwareUpdateCheckpoint maps to softwareUpdates, gates installAttempted and active phases, and forwards via RustBridgeTransport',
      tags: ['unit'],
      () async {
        expect(
          WatchFeatures.featureForCommand('resetSoftwareUpdateCheckpoint'),
          'softwareUpdates',
        );
        expect(
          WatchFeatures.fromMap({'softwareUpdates': true})
              .supportsCommand('resetSoftwareUpdateCheckpoint'),
          isTrue,
        );
        expect(
          WatchFeatures.fromMap({'softwareUpdates': false})
              .supportsCommand('resetSoftwareUpdateCheckpoint'),
          isFalse,
        );

        final transport = FakeBridgeTransport(
          onInvoke: (method, arguments) async => {'status': 'QUEUED'},
        );
        final bridge = WatchBridgeService(transport: transport);

        // Rejected when installAttempted is false.
        transport.publishConnection(
          _updateBridgePayload({
            ..._nativeUpdate(phase: 'PREPARED'),
            'installAttempted': false,
          }),
        );
        await Future<void>.delayed(Duration.zero);
        expect(
          await bridge.updateSoftware(
            'resetSoftwareUpdateCheckpoint',
            bridge.softwareUpdate,
          ),
          'REJECTED',
        );
        expect(transport.calls, isEmpty);

        // Rejected during active update phases even if installAttempted is true.
        for (final blockedPhase in const [
          'DOWNLOADING_PREPARING',
          'WAITING_PREPARATION',
          'WAITING_INSTALLATION',
          'INSTALLING',
          'VERIFYING_RESTART',
        ]) {
          transport.publishConnection(
            _updateBridgePayload({
              ..._nativeUpdate(phase: blockedPhase),
              'installAttempted': true,
            }),
          );
          await Future<void>.delayed(Duration.zero);
          expect(
            await bridge.updateSoftware(
              'resetSoftwareUpdateCheckpoint',
              bridge.softwareUpdate,
            ),
            'REJECTED',
            reason: 'must reject in $blockedPhase',
          );
        }
        expect(transport.calls, isEmpty);

        // Allowed when installAttempted == true and phase is PREPARED/IDLE/AVAILABLE/FAILED,
        // and exempt from baseline.targetBuild != softwareUpdate.targetBuild.
        for (final allowedPhase in const [
          'PREPARED',
          'IDLE',
          'AVAILABLE',
          'FAILED',
        ]) {
          transport.publishConnection(
            _updateBridgePayload({
              ..._nativeUpdate(phase: allowedPhase),
              'installAttempted': true,
              'targetBuild': '24R366',
            }),
          );
          await Future<void>.delayed(Duration.zero);
          final baselineDifferentBuild = SoftwareUpdateState(
            available: true,
            connected: true,
            pair: _pair,
            epoch: _epoch,
            installAttempted: true,
            phase: allowedPhase,
            targetBuild: '24R365',
          );
          expect(
            await bridge.updateSoftware(
              'resetSoftwareUpdateCheckpoint',
              baselineDifferentBuild,
            ),
            'QUEUED',
            reason: 'must allow in $allowedPhase',
          );
          expect(transport.calls.last.method, 'resetSoftwareUpdateCheckpoint');
          expect(transport.calls.last.arguments, {
            'pairId': _pair,
            'epoch': _epoch,
          });
        }

        bridge.dispose();
        await transport.close();

        // RustBridgeTransport routes resetSoftwareUpdateCheckpoint when connected + feature enabled.
        final api = FakeCoreApi(
          initialState: {
            'apiVersion': 1,
            'epoch': 1,
            'phase': 'OPERATIONAL',
            'adapterState': 'POWERED_ON',
            'watchReady': true,
            'pairId': _pair,
            'transportEpoch': _epoch,
            'devices': <Map<String, dynamic>>[],
            'capabilities': {
              'platform': 'linux',
              'discovery': true,
              'pairing': true,
              'operationalIds': true,
              'features': {'softwareUpdates': true},
            },
          },
          onCommand: (req) {
            if (req['method'] == 'resetSoftwareUpdateCheckpoint') {
              return {'status': 'QUEUED'};
            }
            return null;
          },
        );
        final rustTransport = RustBridgeTransport(api, pollInterval: null);
        final sub = rustTransport.events.listen((_) {});
        await Future<void>.delayed(Duration.zero);
        final resp = await rustTransport.invoke(
          'resetSoftwareUpdateCheckpoint',
          {'pairId': _pair, 'epoch': _epoch},
        );
        expect(resp['status'], 'QUEUED');
        expect(
          api.commands.any(
            (c) =>
                c['method'] == 'resetSoftwareUpdateCheckpoint' &&
                c['pairId'] == _pair &&
                c['epoch'] == _epoch,
          ),
          isTrue,
        );
        await sub.cancel();
        rustTransport.dispose();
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

    testWidgets(
      'SoftwareUpdateScreen renders human-readable SUBError 3/34, MobileAssetError guidance, diagnostic, and pre-update checklist',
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

        // SUBError 3 + errorDiagnostic.
        transport.publishConnection(
          _updateBridgePayload({
            ..._nativeUpdate(phase: 'FAILED'),
            'observedAt': DateTime.now().millisecondsSinceEpoch,
            'errorCode': 3,
            'errorDomain': 'SUBError',
            'errorDiagnostic':
                'Failed to download SU asset catalog [underlying: NSURLErrorDomain:-1200]',
          }),
        );

        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: const CupertinoApp(home: SoftwareUpdateScreen()),
          ),
        );
        await tester.pumpAndSettle();

        expect(find.text('SUBError (error 3)'), findsOneWidget);
        expect(find.text('3'), findsNothing);
        expect(
          find.textContaining('Failed to download SU asset catalog'),
          findsOneWidget,
        );
        expect(
          find.textContaining('Connect your Apple Watch to Wi-Fi'),
          findsOneWidget,
        );

        // SUBError 34 -> companion compatibility guidance.
        transport.publishConnection(
          _updateBridgePayload({
            ..._nativeUpdate(phase: 'FAILED'),
            'observedAt': DateTime.now().millisecondsSinceEpoch,
            'errorCode': 34,
            'errorDomain': 'SUBError',
            'errorDiagnostic': 'Update requires companion update',
          }),
        );
        await tester.pumpAndSettle();

        expect(find.text('SUBError (error 34)'), findsOneWidget);
        expect(find.text('Update requires companion update'), findsOneWidget);
        expect(
          find.textContaining('newer companion compatibility version'),
          findsOneWidget,
        );

        // com.apple.MobileAssetError.Download 53 -> network/timeout guidance.
        transport.publishConnection(
          _updateBridgePayload({
            ..._nativeUpdate(phase: 'FAILED'),
            'observedAt': DateTime.now().millisecondsSinceEpoch,
            'errorCode': 53,
            'errorDomain': 'com.apple.MobileAssetError.Download',
            'errorDiagnostic': 'MADownloadTimedOutResource',
          }),
        );
        await tester.pumpAndSettle();

        expect(
          find.text('com.apple.MobileAssetError.Download (error 53)'),
          findsOneWidget,
        );
        expect(
          find.textContaining('interrupted or timed out'),
          findsOneWidget,
        );

        // AVAILABLE shows pre-update checklist hint; IDLE hides it.
        transport.publishConnection(
          _updateBridgePayload({
            ..._nativeUpdate(phase: 'AVAILABLE'),
            'observedAt': DateTime.now().millisecondsSinceEpoch,
          }),
        );
        await tester.pumpAndSettle();
        expect(
          find.textContaining('place your Apple Watch on its charger'),
          findsOneWidget,
        );

        transport.publishConnection(
          _updateBridgePayload({
            ..._nativeUpdate(phase: 'IDLE'),
            'observedAt': DateTime.now().millisecondsSinceEpoch,
            'targetVersion': null,
            'targetBuild': null,
          }),
        );
        await tester.pumpAndSettle();
        expect(
          find.textContaining('place your Apple Watch on its charger'),
          findsNothing,
        );

        await tester.pumpWidget(const SizedBox());
        await tester.pump();
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    testWidgets(
      'SoftwareUpdateScreen preserves rebooting banner across disconnect and clears on unpair, pair switch, and post-reboot connect',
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

        void publishInstalling() {
          transport.publishConnection({
            ..._updateBridgePayload({
              ..._nativeUpdate(phase: 'VERIFYING_RESTART'),
              'observedAt': DateTime.now().millisecondsSinceEpoch,
            }),
            'hasPair': true,
          });
        }

        publishInstalling();
        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: const CupertinoApp(home: SoftwareUpdateScreen()),
          ),
        );
        await tester.pump();
        await tester.pump();

        // Watch disconnects mid-reboot (connected=false, softwareUpdate.pair=null, hasPair=true).
        transport.publishConnection({
          'bridgeAvailable': true,
          'hasPair': true,
          'connected': false,
          'features': {'softwareUpdates': true},
        });
        await tester.pumpAndSettle();

        expect(
          find.text(
            'Watch is restarting to finish installing watchOS 27.0.1 — keep Watch on charger and nearby.',
          ),
          findsOneWidget,
        );
        expect(find.text('watchOS 27.0.1 (24R365)'), findsOneWidget);
        expect(
          find.text('Connect your Apple Watch to check for updates.'),
          findsNothing,
        );

        // Unpair (hasPair=false) clears reboot banner.
        transport.publishConnection({
          'bridgeAvailable': true,
          'hasPair': false,
          'connected': false,
          'features': {'softwareUpdates': true},
        });
        await tester.pumpAndSettle();
        expect(
          find.text('Connect your Apple Watch to check for updates.'),
          findsOneWidget,
        );

        // Re-enter INSTALLING -> disconnect -> switch pairId while disconnected -> clears banner.
        transport.publishConnection({
          ..._updateBridgePayload({
            ..._nativeUpdate(phase: 'INSTALLING'),
            'observedAt': DateTime.now().millisecondsSinceEpoch,
          }),
          'hasPair': true,
        });
        await tester.pump();
        await tester.pump();
        transport.publishConnection({
          'bridgeAvailable': true,
          'hasPair': true,
          'connected': false,
          'pairId': _pair,
          'features': {'softwareUpdates': true},
        });
        await tester.pumpAndSettle();
        expect(
          find.textContaining('Watch is restarting to finish installing'),
          findsOneWidget,
        );
        transport.publishConnection({
          'bridgeAvailable': true,
          'hasPair': true,
          'connected': false,
          'pairId': '33333333-3333-4333-8333-333333333333',
          'features': {'softwareUpdates': true},
        });
        await tester.pumpAndSettle();
        expect(
          find.text('Connect your Apple Watch to check for updates.'),
          findsOneWidget,
        );

        // Re-enter VERIFYING_RESTART -> post-reboot connect (COMPLETE) -> later disconnect clears banner.
        publishInstalling();
        await tester.pump();
        await tester.pump();
        transport.publishConnection({
          ..._updateBridgePayload({
            ..._nativeUpdate(phase: 'COMPLETE'),
            'installedVersion': '27.0.1',
            'installedBuild': '24R365',
            'observedAt': DateTime.now().millisecondsSinceEpoch,
          }),
          'hasPair': true,
        });
        await tester.pumpAndSettle();
        expect(
          find.text('The watch has confirmed the installed build.'),
          findsOneWidget,
        );
        transport.publishConnection({
          'bridgeAvailable': true,
          'hasPair': true,
          'connected': false,
          'pairId': _pair,
          'features': {'softwareUpdates': true},
        });
        await tester.pumpAndSettle();
        expect(
          find.text('Connect your Apple Watch to check for updates.'),
          findsOneWidget,
        );

        await tester.pumpWidget(const SizedBox());
        await tester.pump();
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    testWidgets(
      'SoftwareUpdateScreen shows unconfirmed-install reset button with confirmation dialog and sends resetSoftwareUpdateCheckpoint',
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
            ..._nativeUpdate(phase: 'PREPARED'),
            'installAttempted': true,
            'observedAt': DateTime.now().millisecondsSinceEpoch,
          }),
        );

        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: const CupertinoApp(home: SoftwareUpdateScreen()),
          ),
        );
        await tester.pumpAndSettle();

        expect(find.text('Clear & Re-check Update'), findsOneWidget);
        await tester.ensureVisible(find.text('Clear & Re-check Update'));
        await tester.tap(find.text('Clear & Re-check Update'));
        await tester.pumpAndSettle();

        expect(find.text('Clear Pending Update State?'), findsOneWidget);
        expect(
          find.textContaining('Apple logo or an installation progress ring'),
          findsOneWidget,
        );

        // Cancel must not send resetSoftwareUpdateCheckpoint.
        await tester.tap(find.widgetWithText(CupertinoDialogAction, 'Cancel'));
        await tester.pumpAndSettle();
        expect(
          transport.calls.where(
            (c) => c.method == 'resetSoftwareUpdateCheckpoint',
          ),
          isEmpty,
        );

        // Confirm sends resetSoftwareUpdateCheckpoint.
        await tester.tap(find.text('Clear & Re-check Update'));
        await tester.pumpAndSettle();
        await tester.tap(
          find.widgetWithText(CupertinoDialogAction, 'Clear & Re-check Update'),
        );
        await tester.pumpAndSettle();
        expect(
          transport.calls.where(
            (c) => c.method == 'resetSoftwareUpdateCheckpoint',
          ),
          hasLength(1),
        );

        await tester.pumpWidget(const SizedBox());
        await tester.pump();
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    testWidgets(
      'SoftwareUpdateScreen auto-refreshes stale AVAILABLE state after reading terms before accepting',
      tags: ['widget'],
      (tester) async {
        late FakeBridgeTransport transport;
        var autoRespondFresh = true;
        transport = FakeBridgeTransport(
          onInvoke: (method, arguments) async {
            if (method == 'readSoftwareUpdateTerms') {
              return {
                'status': 'OK',
                'termsUtf8': Uint8List.fromList(
                  utf8.encode('Long Apple watchOS Terms'),
                ),
              };
            }
            if (method == 'querySoftwareUpdate' && autoRespondFresh) {
              // Simulate Watch replying promptly with a fresh AVAILABLE observation.
              scheduleMicrotask(() {
                transport.publishConnection(
                  _updateBridgePayload({
                    ..._nativeUpdate(phase: 'AVAILABLE'),
                    'observedAt': DateTime.now().millisecondsSinceEpoch,
                    'termsAccepted': false,
                    'termsAvailable': true,
                  }),
                );
              });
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

        // Start with stale observedAt (>60s old). Disable auto-respond during initState query.
        autoRespondFresh = false;
        transport.publishConnection(
          _updateBridgePayload({
            ..._nativeUpdate(phase: 'AVAILABLE'),
            'observedAt': DateTime.now().millisecondsSinceEpoch - 120000,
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

        autoRespondFresh = true;
        transport.calls.clear();
        await tester.tap(find.text('Read Terms and Conditions'));
        await tester.pumpAndSettle();
        await tester.tap(find.text('Agree'));
        await tester.pumpAndSettle();

        final methods = transport.calls.map((c) => c.method).toList();
        final queryIdx = methods.indexOf('querySoftwareUpdate');
        final acceptIdx = methods.indexOf('acceptSoftwareUpdateTerms');
        expect(queryIdx, greaterThanOrEqualTo(0));
        expect(acceptIdx, greaterThan(queryIdx));

        await tester.pumpWidget(const SizedBox());
        await tester.pump();
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    testWidgets(
      'SoftwareUpdateScreen disposes cleanly during stale terms refresh without pending timers or disposed-provider errors',
      tags: ['widget'],
      (tester) async {
        final transport = FakeBridgeTransport(
          onInvoke: (method, arguments) async {
            if (method == 'readSoftwareUpdateTerms') {
              return {
                'status': 'OK',
                'termsUtf8': Uint8List.fromList(
                  utf8.encode('Long Apple watchOS Terms'),
                ),
              };
            }
            // Deliberately never publish a fresh snapshot so the screen waits in
            // _awaitFreshAvailableTermsState on its 5s timer + provider listener.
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
            'observedAt': DateTime.now().millisecondsSinceEpoch - 120000,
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

        transport.calls.clear();
        await tester.tap(find.text('Read Terms and Conditions'));
        await tester.pumpAndSettle();
        await tester.tap(find.text('Agree'));
        // Allow Navigator.pop -> _readTerms -> _awaitFreshAvailableTermsState to
        // register its listener, start the 5s timer, and queue querySoftwareUpdate.
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));

        expect(
          transport.calls.where((c) => c.method == 'querySoftwareUpdate'),
          hasLength(1),
        );
        expect(
          transport.calls.where((c) => c.method == 'acceptSoftwareUpdateTerms'),
          isEmpty,
        );

        // Immediately unmount SoftwareUpdateScreen AND dispose WatchProvider
        // without waiting for the 5-second refresh timeout.
        await tester.pumpWidget(const SizedBox());
        provider.dispose();
        bridge.dispose();
        await transport.close();

        // Pump well past the 5s refresh timeout: must leave ZERO pending timers
        // and raise ZERO uncaught FlutterError (e.g. removeListener after dispose).
        await tester.pump(const Duration(seconds: 6));
        expect(tester.takeException(), isNull);
        expect(
          transport.calls.where((c) => c.method == 'acceptSoftwareUpdateTerms'),
          isEmpty,
        );
      },
    );
  });
}
