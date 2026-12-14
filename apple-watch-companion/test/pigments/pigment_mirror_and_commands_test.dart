@Tags(['unit'])
library;

import 'dart:async';
import 'dart:convert';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/controllers/native_pigment_sync_controller.dart';
import 'package:apple_watch_companion/controllers/watch_observation_controller.dart';
import 'package:apple_watch_companion/models/native_pigment_mirror.dart';
import 'package:apple_watch_companion/models/native_pigment_preferences.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import '../support/bridge_fixtures.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_watch_face_api.dart';

const _pair = '10000000-0000-0000-0000-000000000001';
const _epoch = '20000000-0000-0000-0000-000000000001';
const _nextEpoch = '20000000-0000-0000-0000-000000000002';
const _request = '30000000-0000-0000-0000-000000000001';
const _nextRequest = '30000000-0000-0000-0000-000000000002';
const _now = 1791253000000;
const _source = 812945799.0;

Map<String, dynamic> _mirrorPublication({
  List<String>? names = const ['zeus.unknown'],
  double timestamp = _source,
  String origin = 'REMOTE',
  String session = _epoch,
  int changedAt = _now,
  int publishedAt = _now,
  String? localRequest,
}) => {
  'connected': true,
  'bridgeAvailable': true,
  'pairId': _pair,
  'faceCollectionPair': _pair,
  'faceCollectionEpoch': session,
  'observedAt': publishedAt,
  'pigmentMirrorVersion': 2,
  'pigmentMirrorPair': _pair,
  'pigmentMirrorEpoch': session,
  'pigmentMirrorOrigin': origin,
  'pigmentMirrorSourceTimestamp': timestamp,
  'pigmentMirrorUpdatedAt': changedAt,
  'pigmentMirrorNames': names,
  'pigmentMirrorRequestId': ?localRequest,
  'pigmentMirrorAutomaticOrigin': origin,
  'pigmentMirrorAutomaticTimestamp': timestamp,
  'pigmentMirrorAutomaticUpdatedAt': changedAt,
  'pigmentMirrorAutomaticNames': <String>[],
  'pigmentMirrorAutomaticRequestId': ?localRequest,
};

NativePigmentPreferences _liveContext(Map data) =>
    NativePigmentPreferences.fromBridge(data);

Map<String, Object> _commandReport() => {
  'connected': true,
  'bridgeAvailable': true,
  'pairId': _pair,
  'faceCollectionPair': _pair,
  'faceCollectionEpoch': _epoch,
  'pigmentPreferencePair': _pair,
  'pigmentPreferenceEpoch': _epoch,
  'pigmentPreferenceSourceTimestamp': _source,
  'pigmentPreferenceObservedAt': _now,
  'observedAt': _now,
  'pigmentPreferenceNames': ['standard.navyBlue', 'zeus.fall2025.bleuHydra'],
  'pigmentMirrorVersion': 2,
  'pigmentMirrorPair': _pair,
  'pigmentMirrorEpoch': _epoch,
  'pigmentMirrorOrigin': 'REMOTE',
  'pigmentMirrorSourceTimestamp': _source,
  'pigmentMirrorUpdatedAt': _now,
  'pigmentMirrorNames': ['standard.navyBlue', 'zeus.fall2025.bleuHydra'],
  'pigmentMirrorAutomaticOrigin': 'REMOTE',
  'pigmentMirrorAutomaticTimestamp': 812945798.0,
  'pigmentMirrorAutomaticUpdatedAt': _now,
  'pigmentMirrorAutomaticNames': ['standard.navyBlue', 'unknown.automatic'],
};

Map<String, Object?> _preferencesReport() => {
  'connected': true,
  'bridgeAvailable': true,
  'faceCollectionPair': _pair,
  'faceCollectionEpoch': _epoch,
  'pigmentPreferencePair': _pair,
  'pigmentPreferenceEpoch': _epoch,
  'pigmentPreferenceSourceTimestamp': _source,
  'pigmentPreferenceObservedAt': _now,
  'observedAt': _now,
  'pigmentPreferenceNames': ['standard.navyBlue', 'zeus.fall2025.bleuHydra'],
};

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('NativePigmentMirror', () {
    test(
      'Historical single-list intent is not silently cleared while the peer still tracks its manual color automatically',
      () async {
        final saved = jsonEncode({
          'version': 2,
          'pairs': {
            _pair: {
              'changes': {'standard.blue': true},
              'attemptAt': _now - 1000,
              'sourceTimestamp': _source - 1,
              'epoch': _epoch,
              'requestId': _request,
            },
          },
        });
        var sends = 0;
        final sync = NativePigmentSyncController(
          saved: saved,
          persist: (_) async {},
          now: () => _now,
          send: (_, {required baseline}) async {
            sends++;
            expect((baseline as NativePigmentMirror).automatic!.names, [
              'standard.blue',
              'unknown.automatic',
            ]);
            return (status: 'QUEUED', requestId: _nextRequest);
          },
        );
        final data = _mirrorPublication(names: ['standard.blue'])
          ..['pigmentMirrorAutomaticNames'] = [
            'standard.blue',
            'unknown.automatic',
          ]
          ..addAll({
            'pigmentPreferencePair': _pair,
            'pigmentPreferenceEpoch': _epoch,
            'pigmentPreferenceNames': ['standard.blue'],
            'pigmentPreferenceSourceTimestamp': _source,
            'pigmentPreferenceObservedAt': _now,
          });
        sync.observe(
          _pair,
          _liveContext(data),
          baseline: NativePigmentMirror.fromBridge(data),
        );
        await flushMicrotasks();
        expect(sync.state, PigmentSyncState.uncertain);
        expect(sync.canRetry, isTrue);
        expect(sends, 0);
        expect(await sync.retry(), isTrue);
        await flushMicrotasks();
        expect(sends, 1);
        expect(sync.state, PigmentSyncState.awaitingDelivery);
        sync.dispose();
      },
    );

    test(
      'A durable paired remote mirror remains writable after idle without becoming a live Watch observation',
      () {
        final data = _mirrorPublication(publishedAt: _now + 86400000);
        final mirror = NativePigmentMirror.fromBridge(data)!;
        expect(mirror.canWrite(_now + 86400000), isTrue);
        expect(mirror.observedAt, _now);
        expect(mirror.origin, 'REMOTE');
        expect(_liveContext(data).known, isFalse);
      },
    );

    test(
      'Selected-only and deleted automatic values stay readable but cannot write',
      () {
        final old = _mirrorPublication(names: ['standard.blue'])
          ..removeWhere((key, _) => key.startsWith('pigmentMirrorAutomatic'))
          ..remove('pigmentMirrorVersion');
        final mirror = NativePigmentMirror.fromBridge(old)!;
        expect(mirror.names, ['standard.blue']);
        expect(mirror.canWrite(_now), isFalse);
        final deleted = NativePigmentMirror.fromBridge(
          _mirrorPublication()..remove('pigmentMirrorAutomaticNames'),
        )!;
        expect(deleted.known, isTrue);
        expect(deleted.automatic!.known, isFalse);
        expect(deleted.canWrite(_now), isFalse);
        expect(
          NativePigmentMirror.fromBridge(_mirrorPublication())!.canWrite(_now),
          isTrue,
        );
      },
    );

    test('Malformed automatic data cannot supply a manual baseline', () {
      for (final delta in [
        {'pigmentMirrorAutomaticOrigin': 'APPLIED'},
        {'pigmentMirrorAutomaticOrigin': 'LOCAL'},
        {'pigmentMirrorAutomaticRequestId': _request},
        {'pigmentMirrorAutomaticTimestamp': _source + 100},
        {
          'pigmentMirrorAutomaticNames': ['duplicate', 'duplicate'],
        },
        {'pigmentMirrorAutomaticUpdatedAt': _now + 10000},
        {'pigmentMirrorVersion': 1},
      ]) {
        expect(
          NativePigmentMirror.fromBridge({
            ..._mirrorPublication(),
            ...delta,
          })!.canWrite(_now),
          isFalse,
          reason: '$delta',
        );
      }
    });

    test(
      'A manual already-visible choice leaves automatic tracking and needs both genuine readbacks after restart',
      () async {
        String? saved;
        var sends = 0, clock = _now + 2000;
        Future<PigmentReceipt> send(
          Map<String, bool> changes, {
          required baseline,
        }) async {
          sends++;
          expect(changes, {'standard.blue': true});
          return (status: 'QUEUED', requestId: _request);
        }

        NativePigmentSyncController owner() => NativePigmentSyncController(
          saved: saved,
          persist: (value) async => saved = value,
          now: () => clock,
          send: send,
        );
        final first =
            _mirrorPublication(names: ['standard.blue', 'unknown.visible'])
              ..['pigmentMirrorAutomaticNames'] = [
                'standard.blue',
                'unknown.automatic',
              ];
        var sync = owner();
        sync.observe(
          _pair,
          _liveContext(first),
          baseline: NativePigmentMirror.fromBridge(first),
        );
        await sync.update({'standard.blue': true});
        await flushMicrotasks();
        expect(sends, 1);
        expect(saved, contains('automaticTimestamp'));
        sync.dispose();
        sync = owner();
        clock += 1000;
        Map<String, dynamic> echo({
          required String automaticOrigin,
          required List<String> autoNames,
          required double stamp,
        }) {
          final data =
              _mirrorPublication(
                  names: ['standard.blue', 'unknown.visible'],
                  timestamp: stamp,
                  changedAt: clock,
                  publishedAt: clock,
                )
                ..['pigmentMirrorAutomaticOrigin'] = automaticOrigin
                ..['pigmentMirrorAutomaticNames'] = autoNames;
          if (automaticOrigin == 'LOCAL') {
            data['pigmentMirrorAutomaticRequestId'] = _request;
          }
          data.addAll({
            'pigmentPreferencePair': _pair,
            'pigmentPreferenceEpoch': _epoch,
            'pigmentPreferenceNames': ['standard.blue', 'unknown.visible'],
            'pigmentPreferenceSourceTimestamp': stamp,
            'pigmentPreferenceObservedAt': clock,
          });
          return data;
        }

        final selectedEchoOnly = echo(
          automaticOrigin: 'LOCAL',
          autoNames: ['unknown.automatic'],
          stamp: _source + 1,
        );
        sync.observe(
          _pair,
          _liveContext(selectedEchoOnly),
          baseline: NativePigmentMirror.fromBridge(selectedEchoOnly),
        );
        await flushMicrotasks();
        expect(sync.state, PigmentSyncState.awaitingDelivery);
        expect(sync.canRetry, isFalse);
        clock += 1000;
        final conflict = echo(
          automaticOrigin: 'REMOTE',
          autoNames: ['standard.blue', 'unknown.automatic'],
          stamp: _source + 2,
        );
        sync.observe(
          _pair,
          _liveContext(conflict),
          baseline: NativePigmentMirror.fromBridge(conflict),
        );
        await flushMicrotasks();
        expect(sync.state, PigmentSyncState.uncertain);
        expect(sync.canRetry, isTrue);
        clock += 1000;
        final both = echo(
          automaticOrigin: 'REMOTE',
          autoNames: ['unknown.automatic'],
          stamp: _source + 3,
        );
        sync.observe(
          _pair,
          _liveContext(both),
          baseline: NativePigmentMirror.fromBridge(both),
        );
        await flushMicrotasks();
        expect(sync.state, PigmentSyncState.idle);
        expect(sends, 1);
        sync.dispose();
      },
    );

    test(
      'Production automatic-only publication releases a pending edit without changing the visible list',
      () async {
        SharedPreferences.setMockInitialValues({});
        final transport = FakeBridgeTransport();
        transport.onInvoke = (method, args) async {
          expect(method, 'setNativePigmentVisibility');
          return {
            'status': 'QUEUED',
            'requestId': transport.calls.length == 1 ? _request : _nextRequest,
          };
        };
        final catalog = NoNetworkWatchFaceApi();
        final bridge = WatchBridgeService(transport: transport);
        final provider = WatchProvider(
          storage: SettingsStorage(await SharedPreferences.getInstance()),
          bridge: bridge,
          apiService: catalog,
        );
        final realNow = DateTime.now().millisecondsSinceEpoch;
        final complete = _mirrorPublication(
          names: ['standard.blue'],
          timestamp: realNow / 1000 - 978307200 - 1,
          changedAt: realNow,
          publishedAt: realNow,
        );
        final selectedOnly = Map<String, dynamic>.from(complete)
          ..removeWhere((key, _) => key.startsWith('pigmentMirrorAutomatic'));
        Future<void> publish(Map<String, dynamic> data) async {
          final event = bridge.observationStream.first;
          transport.publishConnection(data);
          await event;
          await flushMicrotasks();
        }

        await publish(selectedOnly);
        await provider.pigmentFavorites.update({'standard.blue': false});
        await flushMicrotasks();
        expect(transport.calls, isEmpty);
        expect(provider.pigmentFavorites.syncState, PigmentSyncState.pending);
        await publish(complete);
        expect(transport.calls, hasLength(1));
        expect(transport.calls.single.arguments!['expectedNames'], [
          'standard.blue',
        ]);
        expect(
          transport.calls.single.arguments!['expectedAutomaticNames'],
          isEmpty,
        );
        expect(
          transport.calls.single.arguments!['automaticTimestamp'],
          complete['pigmentMirrorAutomaticTimestamp'],
        );
        expect(provider.pigmentPreferences.known, isFalse);
        provider.dispose();
        bridge.dispose();
        catalog.dispose();
        await transport.close();
      },
    );

    test(
      'Older Bridge data is absent; malformed present mirrors cannot silently fall back',
      () {
        expect(NativePigmentMirror.fromBridge({'connected': true}), isNull);
        for (final delta in [
          {'pigmentMirrorPair': _nextEpoch},
          {'pigmentMirrorEpoch': _nextEpoch},
          {'pairId': _nextEpoch},
          {'pigmentMirrorOrigin': 'APPLIED'},
          {'pigmentMirrorOrigin': 'LOCAL'},
          {'pigmentMirrorRequestId': _request},
          {
            'pigmentMirrorNames': ['duplicate', 'duplicate'],
          },
          {'pigmentMirrorSourceTimestamp': double.nan},
          {'pigmentMirrorSourceTimestamp': _source + 100},
          {'pigmentMirrorUpdatedAt': _now + 10000},
          {'connected': false},
        ]) {
          final value = NativePigmentMirror.fromBridge({
            ..._mirrorPublication(),
            ...delta,
          });
          expect(value, isNotNull);
          expect(value!.canWrite(_now), isFalse, reason: '$delta');
        }
      },
    );

    test(
      'Deletion stays unknown while a genuine empty mirror is a complete writable baseline',
      () {
        expect(
          NativePigmentMirror.fromBridge(
            _mirrorPublication(names: null),
          )!.canWrite(_now),
          isFalse,
        );
        expect(
          NativePigmentMirror.fromBridge(
            _mirrorPublication(names: []),
          )!.canWrite(_now),
          isTrue,
        );
        final localDeletion = NativePigmentMirror.fromBridge(
          _mirrorPublication(
            names: null,
            origin: 'LOCAL',
            localRequest: _request,
          ),
        );
        expect(localDeletion!.canWrite(_now), isFalse);
      },
    );

    test(
      'Clock rollback cannot make an old mirror writable by inventing a receipt time',
      () {
        final mirror = NativePigmentMirror.fromBridge(_mirrorPublication())!;
        expect(mirror.canWrite(_now - 1), isFalse);
      },
    );

    test(
      'Local preparation alone cannot confirm an attempted native change or replay it',
      () async {
        var sends = 0;
        final sync = NativePigmentSyncController(
          persist: (_) async {},
          now: () => _now,
          send: (_, {required baseline}) async {
            sends++;
            return (status: 'QUEUED', requestId: _request);
          },
        );
        final first = _mirrorPublication();
        sync.observe(
          _pair,
          _liveContext(first),
          baseline: NativePigmentMirror.fromBridge(first),
        );
        await sync.update({'standard.blue': true});
        await flushMicrotasks();
        final prepared = _mirrorPublication(
          names: ['zeus.unknown', 'standard.blue'],
          timestamp: _source + 1,
          origin: 'LOCAL',
          localRequest: _request,
        );
        sync.observe(
          _pair,
          _liveContext(prepared),
          baseline: NativePigmentMirror.fromBridge(prepared),
        );
        await flushMicrotasks();
        expect(sync.state, PigmentSyncState.awaitingDelivery);
        expect(sync.canRetry, isFalse);
        expect(sends, 1);
        sync.dispose();
      },
    );

    test(
      'A pending new edit after idle uses the original paired full list and preserves unknown names',
      () async {
        final data = _mirrorPublication(publishedAt: _now + 86400000);
        var sends = 0;
        final sync = NativePigmentSyncController(
          persist: (_) async {},
          now: () => _now + 86400000,
          send: (changes, {required baseline}) async {
            sends++;
            expect(baseline.names, ['zeus.unknown']);
            expect(baseline.observedAt, _now);
            expect(changes, {'standard.blue': true});
            return (status: 'QUEUED', requestId: _request);
          },
        );
        sync.observe(
          _pair,
          _liveContext(data),
          baseline: NativePigmentMirror.fromBridge(data),
        );
        await sync.update({'standard.blue': true});
        await flushMicrotasks();
        expect(sends, 1);
        expect(sync.state, PigmentSyncState.awaitingDelivery);
        sync.dispose();
      },
    );

    test(
      'After reconnect a new explicit Done supersedes the persisted local value without automatic retry',
      () async {
        String? saved;
        var sends = 0;
        final original = NativePigmentSyncController(
          persist: (v) async => saved = v,
          now: () => _now,
          send: (_, {required baseline}) async {
            sends++;
            return (status: 'QUEUED', requestId: _request);
          },
        );
        final first = _mirrorPublication();
        original.observe(
          _pair,
          _liveContext(first),
          baseline: NativePigmentMirror.fromBridge(first),
        );
        await original.update({'standard.blue': true});
        await flushMicrotasks();
        original.dispose();
        final data = _mirrorPublication(
          names: ['zeus.unknown', 'standard.blue'],
          timestamp: _source + 1,
          origin: 'LOCAL',
          localRequest: _request,
          session: _nextEpoch,
        );
        final restarted = NativePigmentSyncController(
          saved: saved,
          persist: (_) async {},
          now: () => _now,
          send: (changes, {required baseline}) async {
            sends++;
            expect(changes, {'standard.blue': true, 'standard.red': true});
            expect(baseline.names, ['zeus.unknown', 'standard.blue']);
            expect(baseline.epoch, _nextEpoch);
            return (status: 'QUEUED', requestId: _nextRequest);
          },
        );
        restarted.observe(
          _pair,
          _liveContext(data),
          baseline: NativePigmentMirror.fromBridge(data),
        );
        await flushMicrotasks();
        expect(sends, 1);
        await restarted.update({'standard.red': true});
        await flushMicrotasks();
        expect(sends, 2);
        restarted.operation({
          'epoch': _epoch,
          'requestId': _request,
          'status': 'APP_ACK_RECEIVED',
        });
        await flushMicrotasks();
        expect(restarted.state, PigmentSyncState.awaitingDelivery);
        restarted.dispose();
      },
    );

    test(
      'Production Provider composes mirror, two manual requests, exact IDS receipts and separate native readback',
      () async {
        SharedPreferences.setMockInitialValues({});
        final prefs = await SharedPreferences.getInstance();
        final transport = FakeBridgeTransport();
        transport.onInvoke = (method, args) async {
          expect(method, 'setNativePigmentVisibility');
          return {
            'status': 'QUEUED',
            'requestId': transport.calls.length == 1 ? _request : _nextRequest,
          };
        };
        final bridge = WatchBridgeService(transport: transport);
        final catalog = NoNetworkWatchFaceApi();
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: catalog,
        );
        final realNow = DateTime.now().millisecondsSinceEpoch;
        final baseSource = realNow / 1000 - 978307200 - 10;
        Future<void> publish(Map<String, dynamic> data) async {
          final delivered = bridge.observationStream.first;
          transport.publishConnection(data);
          await delivered;
          await flushMicrotasks();
        }

        await publish(
          _mirrorPublication(
            timestamp: baseSource,
            changedAt: realNow - 86400000,
            publishedAt: realNow,
          )..addAll({
            'pigmentMirrorSourceTimestamp': baseSource - 86400,
            'pigmentMirrorAutomaticTimestamp': baseSource - 86400,
          }),
        );
        await provider.pigmentFavorites.update({'standard.blue': true});
        await flushMicrotasks();
        expect(transport.calls, hasLength(1));
        expect(transport.calls.first.arguments!['expectedNames'], [
          'zeus.unknown',
        ]);
        final preparedAt = DateTime.now().millisecondsSinceEpoch;
        final ownSource = preparedAt / 1000 - 978307200;
        await publish(
          _mirrorPublication(
            names: ['zeus.unknown', 'standard.blue'],
            timestamp: ownSource,
            origin: 'LOCAL',
            localRequest: _request,
            changedAt: preparedAt,
            publishedAt: preparedAt,
          ),
        );
        expect(provider.pigmentPreferences.known, isFalse);
        expect(
          provider.pigmentFavorites.syncState,
          PigmentSyncState.awaitingDelivery,
        );
        await provider.pigmentFavorites.update({'standard.red': true});
        await flushMicrotasks();
        expect(transport.calls, hasLength(2));
        expect(transport.calls.last.arguments!['expectedNames'], [
          'zeus.unknown',
          'standard.blue',
        ]);
        expect(transport.calls.last.arguments!['changes'], {
          'standard.blue': true,
          'standard.red': true,
        });
        transport.publishOperation({
          'epoch': _epoch,
          'requestId': _request,
          'status': 'APP_ACK_RECEIVED',
        });
        await flushMicrotasks();
        expect(
          provider.pigmentFavorites.syncState,
          PigmentSyncState.awaitingDelivery,
        );
        transport.publishOperation({
          'epoch': _epoch,
          'requestId': _nextRequest,
          'status': 'APP_ACK_RECEIVED',
        });
        await flushMicrotasks();
        expect(provider.pigmentFavorites.syncState, PigmentSyncState.delivered);
        expect(provider.pigmentPreferences.known, isFalse);
        final receivedAt = DateTime.now().millisecondsSinceEpoch;
        final native = _mirrorPublication(
          names: ['zeus.unknown', 'standard.blue', 'standard.red'],
          timestamp: ownSource + 0.001,
          changedAt: receivedAt,
          publishedAt: receivedAt,
        );
        native.addAll({
          'pigmentPreferencePair': _pair,
          'pigmentPreferenceEpoch': _epoch,
          'pigmentPreferenceNames': [
            'zeus.unknown',
            'standard.blue',
            'standard.red',
          ],
          'pigmentPreferenceSourceTimestamp': ownSource + 0.001,
          'pigmentPreferenceObservedAt': receivedAt,
        });
        await publish(native);
        expect(provider.pigmentPreferences.known, isTrue);
        expect(provider.pigmentFavorites.syncState, PigmentSyncState.idle);
        expect(transport.calls, hasLength(2));
        provider.dispose();
        bridge.dispose();
        catalog.dispose();
        await transport.close();
      },
    );
  });

  group('Native pigment visibility commands', () {
    late FakeBridgeTransport transport;
    late WatchBridgeService bridge;
    late Object? receipt;

    Future<void> send(Map<String, dynamic> data) async {
      final device = bridge.deviceStream.first;
      transport.publishConnection(data);
      await device;
    }

    setUp(() {
      receipt = {'status': 'QUEUED', 'requestId': _request};
      transport = FakeBridgeTransport(
        onInvoke: (method, arguments) async {
          expect(method, 'setNativePigmentVisibility');
          return receipt;
        },
      );
      bridge = WatchBridgeService(transport: transport);
    });
    tearDown(() async {
      bridge.dispose();
      await transport.close();
    });

    test(
      'Only current native baseline and manual deltas reach the platform',
      () async {
        await send(_commandReport());
        final baseline = bridge.pigmentMirror!;
        final result = await bridge.setNativePigmentVisibility({
          'standard.navyBlue': false,
          'standard.blue': true,
        }, baseline: baseline);
        expect(result, (status: 'QUEUED', requestId: _request));
        expect(transport.calls.single.arguments, {
          'pairId': _pair,
          'epoch': _epoch,
          'sourceTimestamp': _source,
          'expectedNames': ['standard.navyBlue', 'zeus.fall2025.bleuHydra'],
          'automaticTimestamp': 812945798.0,
          'expectedAutomaticNames': ['standard.navyBlue', 'unknown.automatic'],
          'changes': {'standard.navyBlue': false, 'standard.blue': true},
        });
        expect(identical(baseline, bridge.pigmentMirror), isTrue);
        expect(bridge.pigmentPreferences.names, [
          'standard.navyBlue',
          'zeus.fall2025.bleuHydra',
        ]);
      },
    );

    test(
      'Unknown, disconnected and old-session observations send nothing',
      () async {
        expect(
          (await bridge.setNativePigmentVisibility({
            'standard.blue': true,
          }, baseline: const NativePigmentPreferences.unknown())).status,
          'REJECTED',
        );
        await send(_commandReport());
        final baseline = bridge.pigmentMirror!;
        await send(_commandReport()..['faceCollectionEpoch'] = _pair);
        expect(
          (await bridge.setNativePigmentVisibility({
            'standard.blue': true,
          }, baseline: baseline)).status,
          'REJECTED',
        );
        await send({'connected': false});
        expect(
          (await bridge.setNativePigmentVisibility({
            'standard.blue': true,
          }, baseline: baseline)).status,
          'REJECTED',
        );
        expect(transport.calls, isEmpty);
      },
    );

    test(
      'A live selected report cannot stand in for the paired automatic baseline',
      () async {
        await send(_commandReport());
        final singleList = bridge.pigmentPreferences;
        expect(
          (await bridge.setNativePigmentVisibility({
            'standard.blue': true,
          }, baseline: singleList)).status,
          'REJECTED',
        );
        expect(transport.calls, isEmpty);
      },
    );

    test(
      'An automatic-only publication invalidates a previously captured command baseline',
      () async {
        await send(_commandReport());
        final previous = bridge.pigmentMirror!;
        await send(
          _commandReport()
            ..['pigmentMirrorAutomaticTimestamp'] = 812945798.5
            ..['pigmentMirrorAutomaticNames'] = ['unknown.automatic'],
        );
        expect(bridge.pigmentMirror!.names, previous.names);
        expect(
          (await bridge.setNativePigmentVisibility({
            'standard.blue': true,
          }, baseline: previous)).status,
          'REJECTED',
        );
        expect(transport.calls, isEmpty);
      },
    );

    test(
      'Shades, invalid names and oversized deltas cannot be favorites writes',
      () async {
        await send(_commandReport());
        for (final delta in [
          <String, bool>{},
          {'standard.blue:0.25': true},
          {'standard.\nblue': false},
          {'': true},
          {'x' * 257: true},
          {for (var i = 0; i < 1024; i++) 'native.$i': true},
        ]) {
          expect(
            (await bridge.setNativePigmentVisibility(
              delta,
              baseline: bridge.pigmentMirror!,
            )).status,
            'REJECTED',
          );
        }
        expect(transport.calls, isEmpty);
      },
    );

    test(
      'Boolean, applied/ACK and malformed queue receipts never confirm a color',
      () async {
        await send(_commandReport());
        final before = bridge.pigmentMirror!;
        for (final candidate in [
          true,
          {'status': 'APPLIED', 'requestId': _request},
          {'status': 'APP_ACK_RECEIVED', 'requestId': _request},
          {'status': 'QUEUED', 'requestId': 'invalid'},
          {'status': 'QUEUED'},
        ]) {
          receipt = candidate;
          expect(
            (await bridge.setNativePigmentVisibility({
              'standard.blue': true,
            }, baseline: before)).status,
            'UNAVAILABLE',
          );
          expect(identical(before, bridge.pigmentMirror), isTrue);
        }
      },
    );

    test(
      'Late receipt after reconnect stays uncertain without retry or state mutation',
      () async {
        await send(_commandReport());
        final baseline = bridge.pigmentMirror!;
        final pending = Completer<dynamic>();
        receipt = pending.future;
        final write = bridge.setNativePigmentVisibility({
          'standard.blue': true,
        }, baseline: baseline);
        await send(_commandReport()..['faceCollectionEpoch'] = _pair);
        pending.complete({'status': 'QUEUED', 'requestId': _request});
        expect(await write, (status: 'UNKNOWN', requestId: _request));
        expect(transport.calls.length, 1);
        expect(bridge.pigmentPreferences.known, isFalse);
      },
    );
  });

  group('NativePigmentPreferences', () {
    test(
      'Complete native names are immutable, including unknown catalog colors',
      () {
        final data = _preferencesReport();
        final value = NativePigmentPreferences.fromBridge(data);
        expect(value.known, isTrue);
        expect(value.pair, _pair);
        expect(value.epoch, _epoch);
        expect(value.names, ['standard.navyBlue', 'zeus.fall2025.bleuHydra']);
        (data['pigmentPreferenceNames'] as List).clear();
        expect(value.names!.length, 2);
        expect(() => value.names!.clear(), throwsUnsupportedError);
      },
    );

    test('Deletion/missing state differs from an explicit empty selection', () {
      final missing = _preferencesReport()..remove('pigmentPreferenceNames');
      final removed = NativePigmentPreferences.fromBridge(missing);
      expect(removed.known, isFalse);
      expect(removed.sourceTimestamp, _source);
      final empty = NativePigmentPreferences.fromBridge(
        _preferencesReport()..['pigmentPreferenceNames'] = <String>[],
      );
      expect(empty.known, isTrue);
      expect(empty.names, isEmpty);
      expect(removed.sameObservation(empty), isFalse);
    });

    test(
      'Disconnected, unavailable or stale pair/session never supplies names',
      () {
        for (final change in [
          {'connected': false},
          {'bridgeAvailable': false},
          {'pigmentPreferencePair': _epoch},
          {'pigmentPreferenceEpoch': _pair},
          {'faceCollectionPair': 'invalid'},
          {'faceCollectionEpoch': null},
        ]) {
          final value = NativePigmentPreferences.fromBridge(
            _preferencesReport()..addAll(change),
          );
          expect(value.known, isFalse, reason: '$change');
          expect(value.names, isNull);
        }
      },
    );

    test(
      'Malformed, partial, duplicate, future or oversized data stays unknown',
      () {
        for (final change in [
          {'pigmentPreferenceNames': 'standard.blue'},
          {
            'pigmentPreferenceNames': ['standard.blue', true],
          },
          {
            'pigmentPreferenceNames': ['standard.blue', 'standard.blue'],
          },
          {
            'pigmentPreferenceNames': ['standard.blue:0.25'],
          },
          {
            'pigmentPreferenceNames': ['standard.\nblue'],
          },
          {
            'pigmentPreferenceNames': ['standard.\u0080blue'],
          },
          {
            'pigmentPreferenceNames': [''],
          },
          {'pigmentPreferenceNames': List.generate(1024, (i) => 'native.$i')},
          {'pigmentPreferenceSourceTimestamp': double.nan},
          {'pigmentPreferenceSourceTimestamp': 812945806.0},
          {'pigmentPreferenceObservedAt': _now + 5001},
          {'pigmentPreferenceObservedAt': 8640000000000001},
          {'observedAt': null},
        ]) {
          expect(
            NativePigmentPreferences.fromBridge(
              _preferencesReport()..addAll(change),
            ).known,
            isFalse,
            reason: '$change',
          );
        }
      },
    );

    test(
      'Telemetry does not change observation but a new native report does',
      () {
        final original = NativePigmentPreferences.fromBridge(
          _preferencesReport(),
        );
        expect(
          original.sameObservation(
            NativePigmentPreferences.fromBridge(
              _preferencesReport()
                ..addAll({'batteryLevel': 64, 'observedAt': _now + 100}),
            ),
          ),
          isTrue,
        );
        expect(
          original.sameObservation(
            NativePigmentPreferences.fromBridge(
              _preferencesReport()
                ..['pigmentPreferenceNames'] = ['standard.blue'],
            ),
          ),
          isFalse,
        );
      },
    );

    test(
      'Native publication reaches controller atomically without a watch command',
      () async {
        final transport = FakeBridgeTransport(
          onInvoke: (_, _) => throw StateError(
            'Passive observations must not send watch commands',
          ),
        );
        final bridge = WatchBridgeService(transport: transport);
        final observations = WatchObservationController(bridge: bridge);
        final published = <NativePigmentPreferences>[];
        var notified = 0;
        observations.addListener(() => notified++);
        final subscription = bridge.pigmentPreferencesStream.listen(
          published.add,
        );
        Future<void> send(Map<String, dynamic> data) async {
          final device = bridge.deviceStream.first;
          transport.publishConnection(data);
          await device;
          await flushMicrotasks();
        }

        await send(_preferencesReport());
        expect(
          observations.pigmentPreferences.names,
          bridge.pigmentPreferences.names,
        );
        expect(observations.device.isConnected, isTrue);
        expect(published.length, 1);
        expect(notified, 1);
        final first = bridge.pigmentPreferences;
        await send(_preferencesReport()..['batteryLevel'] = 64);
        expect(published.length, 1);
        expect(notified, 2);
        expect(identical(first, bridge.pigmentPreferences), isTrue);
        await send(_preferencesReport()..['faceCollectionEpoch'] = _pair);
        expect(bridge.pigmentPreferences.known, isFalse);
        expect(observations.pigmentPreferences.known, isFalse);
        await send(_preferencesReport());
        expect(bridge.pigmentPreferences.known, isTrue);
        await send({'connected': false});
        expect(observations.pigmentPreferences.known, isFalse);
        expect(observations.device.isConnected, isFalse);
        await subscription.cancel();
        observations.dispose();
        bridge.dispose();
        await transport.close();
      },
    );
  });

  group('WatchProvider pigment composition', () {
    test(
      'Production composition binds Done, durable scoped storage and current Bridge readback',
      () async {
        SharedPreferences.setMockInitialValues({
          'aw_native_pigment_favorites_v1': jsonEncode({
            'version': 1,
            'overrides': {'legacy.red': true},
          }),
        });
        final prefs = await SharedPreferences.getInstance();
        final storage = SettingsStorage(prefs);
        final transport = FakeBridgeTransport(
          onInvoke: (method, arguments) async {
            expect(method, 'setNativePigmentVisibility');
            return {'status': 'QUEUED', 'requestId': _request};
          },
        );
        final bridge = WatchBridgeService(transport: transport);
        final catalog = NoNetworkWatchFaceApi();
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: catalog,
        );
        var now = DateTime.now().millisecondsSinceEpoch;
        final source = now / 1000 - 978307200 - 2;
        Future<void> publish(
          List<String> names,
          double stamp,
          List<String> automatic,
        ) async {
          final observed = bridge.deviceStream.first;
          transport.publishConnection({
            'connected': true,
            'bridgeAvailable': true,
            'pairId': _pair,
            'faceCollectionPair': _pair,
            'faceCollectionEpoch': _epoch,
            'pigmentPreferencePair': _pair,
            'pigmentPreferenceEpoch': _epoch,
            'pigmentPreferenceObservedAt': now,
            'observedAt': now,
            'pigmentPreferenceSourceTimestamp': stamp,
            'pigmentPreferenceNames': names,
            'pigmentMirrorVersion': 2,
            'pigmentMirrorPair': _pair,
            'pigmentMirrorEpoch': _epoch,
            'pigmentMirrorOrigin': 'REMOTE',
            'pigmentMirrorSourceTimestamp': stamp,
            'pigmentMirrorUpdatedAt': now,
            'pigmentMirrorNames': names,
            'pigmentMirrorAutomaticOrigin': 'REMOTE',
            'pigmentMirrorAutomaticTimestamp': stamp,
            'pigmentMirrorAutomaticUpdatedAt': now,
            'pigmentMirrorAutomaticNames': automatic,
          });
          await observed;
          await flushMicrotasks();
        }

        await publish(
          ['zeus.unknown'],
          source,
          ['zeus.unknown', 'unknown.automatic'],
        );
        expect(provider.pigmentFavorites.pair, _pair);
        expect(provider.pigmentFavorites.canEdit, isTrue);
        expect(
          transport.calls,
          isEmpty,
        ); // Never upload old global preferences.
        await provider.pigmentFavorites.update({'standard.blue': true});
        await flushMicrotasks();
        expect(transport.calls.single.arguments!['changes'], {
          'standard.blue': true,
        });
        expect(transport.calls.single.arguments!['expectedNames'], [
          'zeus.unknown',
        ]);
        expect(transport.calls.single.arguments!['expectedAutomaticNames'], [
          'zeus.unknown',
          'unknown.automatic',
        ]);
        expect(transport.calls.single.arguments!['epoch'], _epoch);
        expect(jsonDecode(storage.loadPigmentIntents()!)['pairs'].keys, [
          _pair,
        ]);
        expect(
          provider.pigmentFavorites.syncState,
          PigmentSyncState.awaitingDelivery,
        );
        expect(provider.pigmentPreferences.names, [
          'zeus.unknown',
        ]); // Intent is not observation.
        transport.publishOperation({
          'requestId': _request,
          'epoch': _epoch,
          'status': 'APP_ACK_RECEIVED',
        });
        await flushMicrotasks(2);
        expect(provider.pigmentFavorites.syncState, PigmentSyncState.delivered);
        expect(provider.pigmentPreferences.names, ['zeus.unknown']);
        now = DateTime.now().millisecondsSinceEpoch;
        await publish(
          ['zeus.unknown', 'standard.blue'],
          source + 1,
          ['zeus.unknown', 'unknown.automatic'],
        );
        expect(provider.pigmentFavorites.syncState, PigmentSyncState.idle);
        expect(jsonDecode(storage.loadPigmentIntents()!)['pairs'], isEmpty);
        expect(provider.pigmentPreferences.names, [
          'zeus.unknown',
          'standard.blue',
        ]);
        expect(transport.calls, hasLength(1));
        provider.dispose();
        bridge.dispose();
        catalog.dispose();
        await transport.close();
      },
    );
  });
}
