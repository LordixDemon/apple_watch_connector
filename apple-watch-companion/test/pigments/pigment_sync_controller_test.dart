import 'dart:async';
import 'dart:convert';
import 'package:flutter_test/flutter_test.dart';
import 'package:apple_watch_companion/controllers/native_pigment_sync_controller.dart';
import 'package:apple_watch_companion/models/native_pigment_preferences.dart';
import '../support/bridge_fixtures.dart';

const _pairA = '10000000-0000-0000-0000-000000000001';
const _pairB = '10000000-0000-0000-0000-000000000002';
const _epoch = '20000000-0000-0000-0000-000000000001';
const _request1 = '30000000-0000-0000-0000-000000000001';
const _request2 = '30000000-0000-0000-0000-000000000002';
const _originalTime = 1791253000000;
const _originalSource = 812945799.0;

NativePigmentPreferences _report(
  List<String> names, {
  String pair = _pairA,
  int at = _originalTime,
  double source = _originalSource,
}) => NativePigmentPreferences.fromBridge({
  'connected': true,
  'bridgeAvailable': true,
  'faceCollectionPair': pair,
  'faceCollectionEpoch': _epoch,
  'pigmentPreferencePair': pair,
  'pigmentPreferenceEpoch': _epoch,
  'pigmentPreferenceObservedAt': at,
  'observedAt': at,
  'pigmentPreferenceSourceTimestamp': source,
  'pigmentPreferenceNames': names,
});

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('NativePigmentSyncController', () {
    test(
      'Large native readback reconciles additions and removals without replay',
      tags: ['unit'],
      () async {
        String? saved;
        var now = _originalTime, sends = 0;
        final initial = List.generate(1023, (i) => 'native.$i');
        final changes = {
          for (var i = 0; i < 511; i++) 'native.$i': false,
          for (var i = 0; i < 511; i++) 'next.$i': true,
        };
        final next = [
          ...initial.skip(511),
          for (var i = 0; i < 511; i++) 'next.$i',
        ];
        final sync = NativePigmentSyncController(
          persist: (value) async => saved = value,
          now: () => now,
          send: (delta, {required baseline}) async {
            sends++;
            expect(delta, changes);
            expect(baseline.names, initial);
            return (status: 'QUEUED', requestId: _request1);
          },
        );
        sync.observe(_pairA, _report(initial));
        await sync.update(changes);
        await flushMicrotasks();
        expect(sends, 1);
        expect(sync.state, PigmentSyncState.awaitingDelivery);
        now += 1000;
        // One manual removal still differs; all remaining 1021 changes match.
        sync.observe(
          _pairA,
          _report(
            ['native.0', ...next.skip(1)],
            at: now,
            source: _originalSource + 1,
          ),
        );
        await flushMicrotasks();
        expect(sync.state, PigmentSyncState.uncertain);
        expect(sends, 1);
        now += 1000;
        sync.observe(
          _pairA,
          _report(next, at: now, source: _originalSource + 2),
        );
        await flushMicrotasks();
        expect(sync.state, PigmentSyncState.idle);
        expect(jsonDecode(saved!)['pairs'], isEmpty);
        expect(sends, 1);
        expect(sync.visible('native.0', true), isFalse);
        expect(sync.visible('native.1022', false), isTrue);
        expect(sync.visible('next.510', false), isTrue);
        sync.dispose();
      },
    );

    test(
      'A receipt for an earlier Done cannot claim delivery of later unsent edits, including after restart',
      tags: ['unit'],
      () async {
        String? saved;
        var sends = 0;
        final sync = NativePigmentSyncController(
          persist: (value) async => saved = value,
          now: () => _originalTime,
          send: (delta, {required baseline}) async {
            sends++;
            expect(delta, {'standard.blue': true});
            return (status: 'QUEUED', requestId: _request1);
          },
        );
        sync.observe(_pairA, _report([]));
        await sync.update({'standard.blue': true});
        await flushMicrotasks();
        await sync.update({'standard.red': true});
        await flushMicrotasks();
        expect(sends, 1);
        sync.dispose();
        final restarted = NativePigmentSyncController(
          saved: saved,
          persist: (value) async => saved = value,
          now: () => _originalTime,
          send: (_, {required baseline}) async {
            fail(
              'An uncertain superseded submission cannot replay automatically',
            );
          },
        );
        restarted.observe(_pairA, _report([]));
        restarted.operation({
          'epoch': _epoch,
          'requestId': _request1,
          'status': 'APP_ACK_RECEIVED',
        });
        await flushMicrotasks();
        expect(restarted.state, PigmentSyncState.deliveryUncertain);
        expect(jsonDecode(saved!)['pairs'][_pairA]['changes'], {
          'standard.blue': true,
          'standard.red': true,
        });
        expect(jsonDecode(saved!)['pairs'][_pairA]['delivered'], isNull);
        expect(restarted.visible('standard.red', false), isTrue);
        expect(restarted.canRetry, isFalse);
        restarted.dispose();
      },
    );

    test(
      'Native delivery ACK ends sending without fabricating a Watch preference report; later expiry does not undo it',
      tags: ['unit'],
      () async {
        String? saved;
        final native = _report([]);
        var sends = 0;
        final sync = NativePigmentSyncController(
          persist: (value) async => saved = value,
          now: () => _originalTime,
          send: (_, {required baseline}) async {
            sends++;
            return (status: 'QUEUED', requestId: _request1);
          },
        );
        sync.observe(_pairA, native);
        await sync.update({'standard.blue': true});
        await flushMicrotasks();
        sync.operation({
          'epoch': _epoch,
          'requestId': _request1,
          'status': 'IDS_QUEUED',
        });
        await flushMicrotasks();
        expect(sync.state, PigmentSyncState.awaitingDelivery);
        sync.operation({
          'epoch': _epoch,
          'requestId': _request1,
          'status': 'APP_ACK_RECEIVED',
        });
        await flushMicrotasks();
        expect(sync.state, PigmentSyncState.delivered);
        expect(native.names, isEmpty);
        expect(jsonDecode(saved!)['pairs'][_pairA]['delivered'], isTrue);
        expect(jsonDecode(saved!)['pairs'][_pairA]['changes'], {
          'standard.blue': true,
        });
        for (final status in ['EXPIRED', 'UNKNOWN', 'FAILED']) {
          sync.operation({
            'epoch': _epoch,
            'requestId': _request1,
            'status': status,
          });
          await flushMicrotasks();
        }
        expect(sync.state, PigmentSyncState.delivered);
        expect(sends, 1);
        sync.dispose();
      },
    );

    test(
      'An ACK before the queue receipt is correlated after submission finishes',
      tags: ['unit'],
      () async {
        final held = Completer<PigmentReceipt>();
        final sync = NativePigmentSyncController(
          persist: (_) async {},
          now: () => _originalTime,
          send: (_, {required baseline}) => held.future,
        );
        sync.observe(_pairA, _report([]));
        await sync.update({'standard.blue': true});
        await flushMicrotasks();
        sync.operation({
          'epoch': _epoch,
          'requestId': _request1,
          'status': 'APP_ACK_RECEIVED',
        });
        held.complete((status: 'QUEUED', requestId: _request1));
        await flushMicrotasks();
        expect(sync.state, PigmentSyncState.delivered);
        sync.dispose();
      },
    );

    test(
      'Another request, another epoch, absent ownership or forged applied stages cannot mark delivery',
      tags: ['unit'],
      () async {
        final sync = NativePigmentSyncController(
          persist: (_) async {},
          now: () => _originalTime,
          send: (_, {required baseline}) async =>
              (status: 'QUEUED', requestId: _request1),
        );
        sync.observe(_pairA, _report([]));
        await sync.update({'standard.blue': true});
        await flushMicrotasks();
        for (final event in [
          {
            'epoch': _epoch,
            'requestId': _request2,
            'status': 'APP_ACK_RECEIVED',
          },
          {
            'epoch': _pairB,
            'requestId': _request1,
            'status': 'APP_ACK_RECEIVED',
          },
          {'epoch': _epoch, 'requestId': _request1, 'status': 'APPLIED'},
          {
            'epoch': _epoch,
            'requestId': _request1,
            'status': 'NATIVE_FACE_APPLIED',
          },
          {
            'epoch': _epoch,
            'requestId': _request1,
            'status': 'APP_RESPONSE_RECEIVED',
          },
          {'epoch': _epoch, 'requestId': '', 'status': 'APP_ACK_RECEIVED'},
        ]) {
          sync.operation(event);
          await flushMicrotasks();
        }
        expect(sync.state, PigmentSyncState.awaitingDelivery);
        sync.observe(_pairB, _report([], pair: _pairB));
        sync.operation({
          'epoch': _epoch,
          'requestId': _request1,
          'status': 'APP_ACK_RECEIVED',
        });
        await flushMicrotasks();
        sync.observe(_pairA, _report([]));
        await flushMicrotasks();
        expect(sync.state, PigmentSyncState.awaitingDelivery);
        sync.dispose();
      },
    );

    test(
      'Delivered desired selections survive restart without replay; the next manual Done is a new request',
      tags: ['unit'],
      () async {
        String? saved;
        var sends = 0;
        final sync = NativePigmentSyncController(
          persist: (value) async => saved = value,
          now: () => _originalTime,
          send: (_, {required baseline}) async {
            sends++;
            return (status: 'QUEUED', requestId: _request1);
          },
        );
        sync.observe(_pairA, _report([]));
        await sync.update({'standard.blue': true});
        await flushMicrotasks();
        sync.operation({
          'epoch': _epoch,
          'requestId': _request1,
          'status': 'APP_ACK_RECEIVED',
        });
        await flushMicrotasks();
        sync.dispose();
        final restarted = NativePigmentSyncController(
          saved: saved,
          persist: (value) async => saved = value,
          now: () => _originalTime,
          send: (delta, {required baseline}) async {
            sends++;
            expect(delta, {'standard.blue': true, 'standard.red': true});
            return (status: 'QUEUED', requestId: _request2);
          },
        );
        restarted.observe(_pairA, _report([]));
        await flushMicrotasks();
        expect(restarted.state, PigmentSyncState.delivered);
        expect(sends, 1);
        await restarted.update({'standard.red': true});
        await flushMicrotasks();
        expect(sends, 2);
        restarted.operation({
          'epoch': _epoch,
          'requestId': _request1,
          'status': 'APP_ACK_RECEIVED',
        });
        await flushMicrotasks();
        expect(restarted.state, PigmentSyncState.awaitingDelivery);
        restarted.operation({
          'epoch': _epoch,
          'requestId': _request2,
          'status': 'APP_ACK_RECEIVED',
        });
        await flushMicrotasks();
        expect(restarted.state, PigmentSyncState.delivered);
        restarted.dispose();
      },
    );

    test(
      'A queued request can expire without confirming delivery or triggering a duplicate',
      tags: ['unit'],
      () async {
        var sends = 0;
        final sync = NativePigmentSyncController(
          persist: (_) async {},
          now: () => _originalTime,
          send: (_, {required baseline}) async {
            sends++;
            return (status: 'QUEUED', requestId: _request1);
          },
        );
        sync.observe(_pairA, _report([]));
        await sync.update({'standard.blue': true});
        await flushMicrotasks();
        sync.operation({
          'epoch': _epoch,
          'requestId': _request1,
          'status': 'EXPIRED',
        });
        await flushMicrotasks();
        expect(sync.state, PigmentSyncState.deliveryUncertain);
        expect(sends, 1);
        expect(sync.canRetry, isFalse);
        expect(await sync.retry(), isFalse);
        sync.dispose();
      },
    );

    test(
      'Persisting a received ACK can fail; delivery must remain unconfirmed until a successful durable receipt',
      tags: ['unit'],
      () async {
        var fail = false;
        final sync = NativePigmentSyncController(
          persist: (_) async {
            if (fail) throw StateError('disk full');
          },
          now: () => _originalTime,
          send: (_, {required baseline}) async =>
              (status: 'QUEUED', requestId: _request1),
        );
        sync.observe(_pairA, _report([]));
        await sync.update({'standard.blue': true});
        await flushMicrotasks();
        fail = true;
        sync.operation({
          'epoch': _epoch,
          'requestId': _request1,
          'status': 'APP_ACK_RECEIVED',
        });
        await flushMicrotasks();
        expect(sync.state, PigmentSyncState.storageError);
        fail = false;
        sync.operation({
          'epoch': _epoch,
          'requestId': _request1,
          'status': 'APP_ACK_RECEIVED',
        });
        await flushMicrotasks();
        expect(sync.state, PigmentSyncState.delivered);
        sync.dispose();
      },
    );

    test(
      'New Done changes stay durable during uncertain delivery without resending the first command',
      tags: ['unit'],
      () async {
        var now = _originalTime, sends = 0;
        String? saved;
        final sync = NativePigmentSyncController(
          persist: (value) async => saved = value,
          now: () => now,
          send: (_, {required baseline}) async {
            sends++;
            return (status: 'UNKNOWN', requestId: null);
          },
        );
        sync.observe(_pairA, _report([]));
        await sync.update({'standard.blue': true});
        await flushMicrotasks();
        await sync.update({'standard.red': true});
        await flushMicrotasks();
        expect(sends, 1);
        expect(sync.canRetry, isFalse);
        expect(jsonDecode(saved!)['pairs'][_pairA]['changes'], {
          'standard.blue': true,
          'standard.red': true,
        });
        expect(jsonDecode(saved!)['pairs'][_pairA]['attemptAt'], _originalTime);
        now++;
        sync.observe(
          _pairA,
          _report(['standard.blue'], at: now, source: _originalSource + 1),
        );
        await flushMicrotasks();
        expect(sends, 1);
        expect(sync.state, PigmentSyncState.uncertain);
        await sync.retry();
        await flushMicrotasks();
        expect(sends, 2);
        sync.dispose();
      },
    );

    test(
      'Manual retry requires a newer peer readback; never replays an ambiguous initial submission',
      tags: ['unit'],
      () async {
        var now = _originalTime, sends = 0;
        final sync = NativePigmentSyncController(
          persist: (_) async {},
          now: () => now,
          send: (_, {required baseline}) async {
            sends++;
            return (status: 'UNKNOWN', requestId: null);
          },
        );
        sync.observe(_pairA, _report([]));
        await sync.update({'standard.blue': true});
        await flushMicrotasks();
        expect(sends, 1);
        expect(sync.canRetry, isFalse);
        expect(await sync.retry(), isFalse);
        now++;
        sync.observe(_pairA, _report([], at: now));
        await flushMicrotasks();
        expect(sync.canRetry, isFalse);
        expect(await sync.retry(), isFalse);
        sync.observe(_pairA, _report([], at: now, source: _originalSource + 1));
        await flushMicrotasks();
        expect(sends, 1);
        expect(sync.canRetry, isTrue);
        expect(await sync.retry(), isTrue);
        await flushMicrotasks();
        expect(sends, 2);
        expect(sync.canRetry, isFalse);
        sync.dispose();
      },
    );

    testWidgets(
      'Missing transport receipt times out without replay or blocking subsequent targets',
      tags: ['widget'],
      (tester) async {
        final held = Completer<PigmentReceipt>();
        final targets = <String>[];
        final sync = NativePigmentSyncController(
          persist: (_) async {},
          now: () => _originalTime,
          send: (_, {required baseline}) {
            targets.add(baseline.pair!);
            return targets.length == 1
                ? held.future
                : Future.value((status: 'QUEUED', requestId: _request1));
          },
        );
        sync.observe(_pairA, _report([]));
        await tester.pump();
        await sync.update({'standard.blue': true});
        await tester.pump();
        expect(targets, [_pairA]);
        sync.observe(_pairB, _report([], pair: _pairB));
        final other = sync.update({'standard.red': true});
        await tester.pump(const Duration(seconds: 16));
        await other;
        await tester.pump();
        expect(targets, [_pairA, _pairB]);
        held.complete((status: 'QUEUED', requestId: _request1));
        await tester.pump();
        expect(sync.pair, _pairB);
        expect(targets, hasLength(2));
        sync.dispose();
      },
    );

    test(
      'A native deletion clears displayed cached names; disconnected intent still cannot send',
      tags: ['unit'],
      () async {
        var sends = 0;
        final sync = NativePigmentSyncController(
          persist: (_) async {},
          now: () => _originalTime,
          send: (_, {required baseline}) async {
            sends++;
            return (status: 'QUEUED', requestId: _request1);
          },
        );
        sync.observe(_pairA, _report(['standard.blue']));
        await flushMicrotasks();
        expect(sync.visible('standard.blue', false), isTrue);
        final tombstone = NativePigmentPreferences.fromBridge({
          'connected': true,
          'bridgeAvailable': true,
          'faceCollectionPair': _pairA,
          'faceCollectionEpoch': _epoch,
          'pigmentPreferencePair': _pairA,
          'pigmentPreferenceEpoch': _epoch,
          'pigmentPreferenceObservedAt': _originalTime,
          'observedAt': _originalTime,
          'pigmentPreferenceSourceTimestamp': _originalSource + 1,
        });
        sync.observe(_pairA, tombstone);
        await flushMicrotasks();
        expect(sync.visible('standard.blue', false), isFalse);
        await sync.update({'standard.blue': true});
        await flushMicrotasks();
        expect(sends, 0);
        sync.dispose();
      },
    );

    test(
      'Disposing during storage cannot submit or notify a released UI owner',
      tags: ['unit'],
      () async {
        final held = Completer<void>();
        var sends = 0, notifications = 0;
        final sync = NativePigmentSyncController(
          persist: (_) => held.future,
          now: () => _originalTime,
          send: (_, {required baseline}) async {
            sends++;
            return (status: 'QUEUED', requestId: _request1);
          },
        );
        sync.observe(_pairA, _report([]));
        sync.addListener(() => notifications++);
        final update = sync.update({'standard.blue': true});
        await flushMicrotasks();
        sync.dispose();
        held.complete();
        expect(await update, isFalse);
        await flushMicrotasks();
        expect(sends, 0);
        expect(notifications, 0);
      },
    );

    test(
      'Done is persisted for one pair before submission; queue receipt is not confirmation',
      tags: ['unit'],
      () async {
        final writes = <String>[];
        var sends = 0;
        final sync = NativePigmentSyncController(
          persist: (value) async => writes.add(value),
          now: () => _originalTime,
          send: (changes, {required baseline}) async {
            sends++;
            final pending = jsonDecode(writes.last)['pairs'][_pairA];
            expect(pending['attemptAt'], _originalTime);
            expect(pending['sourceTimestamp'], _originalSource);
            expect(changes, {
              'standard.blue': true,
              'standard.navyBlue': false,
            });
            expect(baseline.names, ['standard.navyBlue', 'zeus.unknown']);
            return (status: 'QUEUED', requestId: _request1);
          },
        );
        sync.observe(_pairA, _report(['standard.navyBlue', 'zeus.unknown']));
        expect(
          await sync.update({
            'standard.blue': true,
            'standard.navyBlue': false,
          }),
          isTrue,
        );
        await flushMicrotasks();
        expect(sends, 1);
        expect(sync.state, PigmentSyncState.awaitingDelivery);
        expect(
          sync.visible('standard.blue', false),
          isTrue,
        ); // Desired overlay, not observed state.
        expect(jsonDecode(writes.last)['pairs'][_pairA]['changes'], isNotEmpty);
        sync.dispose();
      },
    );

    test(
      'Fresh matching Watch values clear intent; duplicates, conflicts and other pairs do not',
      tags: ['unit'],
      () async {
        var now = _originalTime;
        String? saved;
        var sends = 0;
        final sync = NativePigmentSyncController(
          persist: (value) async => saved = value,
          now: () => now,
          send: (_, {required baseline}) async {
            sends++;
            return (status: 'QUEUED', requestId: _request1);
          },
        );
        sync.observe(_pairA, _report([]));
        await sync.update({'standard.blue': true});
        await flushMicrotasks();
        now++;
        sync.observe(_pairA, _report(['standard.blue'], at: now));
        await flushMicrotasks();
        expect(
          sync.state,
          PigmentSyncState.awaitingDelivery,
        ); // Same source is not proof.
        sync.observe(
          _pairB,
          _report(
            ['standard.blue'],
            pair: _pairB,
            at: now,
            source: _originalSource + 1,
          ),
        );
        await flushMicrotasks();
        expect(sync.state, PigmentSyncState.idle);
        sync.observe(_pairA, _report([], at: now, source: _originalSource + 1));
        await flushMicrotasks();
        expect(sync.state, PigmentSyncState.uncertain);
        expect(sends, 1);
        sync.observe(
          _pairA,
          _report(
            ['standard.blue', 'zeus.unknown'],
            at: now,
            source: _originalSource + 2,
          ),
        );
        await flushMicrotasks();
        expect(sync.state, PigmentSyncState.idle);
        expect(jsonDecode(saved!)['pairs'], isEmpty);
        expect(sync.visible('zeus.unknown', false), isTrue);
        sync.observe(_pairA, _report([], at: now, source: _originalSource + 3));
        await flushMicrotasks();
        expect(
          sync.visible('standard.blue', true),
          isFalse,
        ); // Confirmed overrides do not pin peer state.
        sync.dispose();
      },
    );

    test(
      'Offline intent survives restart; no migration of legacy global preferences',
      tags: ['unit'],
      () async {
        String? saved;
        var sends = 0;
        final sync = NativePigmentSyncController(
          saved: jsonEncode({
            'version': 1,
            'overrides': {'legacy.red': true},
          }),
          persist: (value) async => saved = value,
          now: () => _originalTime,
          send: (_, {required baseline}) async {
            sends++;
            return (status: 'QUEUED', requestId: _request1);
          },
        );
        sync.observe(_pairA, const NativePigmentPreferences.unknown());
        expect(sync.visible('legacy.red', false), isFalse);
        await sync.update({'standard.blue': true});
        await flushMicrotasks();
        expect(sends, 0);
        sync.dispose();
        final restarted = NativePigmentSyncController(
          saved: saved,
          persist: (value) async => saved = value,
          now: () => _originalTime,
          send: (_, {required baseline}) async {
            expect(baseline.pair, _pairA);
            sends++;
            return (status: 'QUEUED', requestId: _request1);
          },
        );
        restarted.observe(_pairB, _report([], pair: _pairB));
        await flushMicrotasks();
        expect(sends, 0);
        expect(restarted.visible('standard.blue', false), isFalse);
        restarted.observe(_pairA, _report([]));
        await flushMicrotasks();
        expect(sends, 1);
        expect(restarted.state, PigmentSyncState.awaitingDelivery);
        restarted.dispose();
      },
    );

    test(
      'Crash after submission marker never auto-replays; matching newer readback recovers',
      tags: ['unit'],
      () async {
        var now = _originalTime;
        String? saved;
        final sync = NativePigmentSyncController(
          persist: (value) async => saved = value,
          now: () => now,
          send: (_, {required baseline}) async =>
              throw StateError('lost receipt'),
        );
        sync.observe(_pairA, _report([]));
        await sync.update({'standard.blue': true});
        await flushMicrotasks();
        sync.dispose();
        now++;
        var sends = 0;
        final restarted = NativePigmentSyncController(
          saved: saved,
          persist: (_) async {},
          now: () => now,
          send: (_, {required baseline}) async {
            sends++;
            return (status: 'QUEUED', requestId: _request1);
          },
        );
        restarted.observe(
          _pairA,
          _report([], at: now, source: _originalSource + 1),
        );
        await flushMicrotasks();
        expect(sends, 0);
        expect(restarted.state, PigmentSyncState.uncertain);
        restarted.observe(
          _pairA,
          _report(['standard.blue'], at: now, source: _originalSource + 2),
        );
        await flushMicrotasks();
        expect(restarted.state, PigmentSyncState.idle);
        expect(sends, 0);
        restarted.dispose();
      },
    );

    test(
      'Storage failures before submission cannot reach Watch and remain retryable',
      tags: ['unit'],
      () async {
        var writes = 0, sends = 0, failAt = 1;
        final sync = NativePigmentSyncController(
          persist: (_) async {
            if (++writes == failAt) throw StateError('disk full');
          },
          now: () => _originalTime,
          send: (_, {required baseline}) async {
            sends++;
            return (status: 'QUEUED', requestId: _request1);
          },
        );
        sync.observe(_pairA, _report([]));
        await expectLater(
          sync.update({'standard.blue': true}),
          throwsStateError,
        );
        expect(sends, 0);
        expect(sync.visible('standard.blue', false), isFalse);
        failAt = 3;
        await sync.update({'standard.blue': true});
        await flushMicrotasks();
        expect(sends, 0);
        expect(sync.state, PigmentSyncState.storageError);
        failAt = -1;
        sync.observe(_pairA, _report([], source: _originalSource + 1));
        await flushMicrotasks();
        expect(sends, 1);
        sync.dispose();
      },
    );

    test(
      'Pair switch while durable write waits cannot send or expose the old target',
      tags: ['unit'],
      () async {
        final gate = Completer<void>();
        String? saved;
        var sends = 0;
        final sync = NativePigmentSyncController(
          persist: (value) async {
            saved = value;
            await gate.future;
          },
          now: () => _originalTime,
          send: (_, {required baseline}) async {
            sends++;
            return (status: 'QUEUED', requestId: _request1);
          },
        );
        sync.observe(_pairA, _report([]));
        final update = sync.update({'standard.blue': true});
        await flushMicrotasks();
        sync.observe(_pairB, _report([], pair: _pairB));
        gate.complete();
        await update;
        await flushMicrotasks();
        expect(sends, 0);
        expect(sync.visible('standard.blue', false), isFalse);
        expect(jsonDecode(saved!)['pairs'].keys, [_pairA]);
        sync.dispose();
      },
    );

    test(
      'Readback arriving before a held queue receipt is still reconciled',
      tags: ['unit'],
      () async {
        final receipt = Completer<PigmentReceipt>();
        var now = _originalTime;
        final sync = NativePigmentSyncController(
          persist: (_) async {},
          now: () => now,
          send: (_, {required baseline}) => receipt.future,
        );
        sync.observe(_pairA, _report([]));
        await sync.update({'standard.blue': true});
        await flushMicrotasks();
        now++;
        sync.observe(
          _pairA,
          _report(['standard.blue'], at: now, source: _originalSource + 1),
        );
        receipt.complete((status: 'QUEUED', requestId: _request1));
        await flushMicrotasks();
        expect(sync.state, PigmentSyncState.idle);
        sync.dispose();
      },
    );

    test(
      'Stale, future and missing baselines do not send; empty current baseline can add',
      tags: ['unit'],
      () async {
        var sends = 0;
        final sync = NativePigmentSyncController(
          persist: (_) async {},
          now: () => _originalTime,
          send: (_, {required baseline}) async {
            sends++;
            return (status: 'QUEUED', requestId: _request1);
          },
        );
        sync.observe(_pairA, _report([], at: _originalTime - 300001));
        await sync.update({'standard.blue': true});
        await flushMicrotasks();
        expect(sends, 0);
        sync.observe(_pairA, _report([], at: _originalTime + 1));
        await flushMicrotasks();
        expect(sends, 0);
        sync.observe(_pairA, _report([]));
        await flushMicrotasks();
        expect(sends, 1);
        sync.dispose();
      },
    );

    test(
      'Known values already satisfy manual intent without another command',
      tags: ['unit'],
      () async {
        var sends = 0;
        final sync = NativePigmentSyncController(
          persist: (_) async {},
          now: () => _originalTime,
          send: (_, {required baseline}) async {
            sends++;
            return (status: 'QUEUED', requestId: _request1);
          },
        );
        sync.observe(_pairA, _report(['standard.blue']));
        await sync.update({'standard.blue': true, 'standard.red': false});
        await flushMicrotasks();
        expect(sync.state, PigmentSyncState.idle);
        expect(sends, 0);
        sync.dispose();
      },
    );

    test(
      'Invalid values, unscoped saved data and stale modal edits cannot persist',
      tags: ['unit'],
      () async {
        var writes = 0;
        final sync = NativePigmentSyncController(
          persist: (_) async {
            writes++;
          },
          now: () => _originalTime,
          send: (_, {required baseline}) async =>
              (status: 'QUEUED', requestId: _request1),
        );
        expect(await sync.update({'standard.blue': true}), isFalse);
        sync.observe(_pairA, const NativePigmentPreferences.unknown());
        for (final changes in [
          <String, bool>{},
          {'native.test:0.50': true},
          {'native.\x00test': false},
          {for (var i = 0; i < 1024; i++) 'native.color$i': true},
        ]) {
          await expectLater(sync.update(changes), throwsFormatException);
        }
        expect(
          await sync.update({'standard.blue': true}, canCommit: () => false),
          isFalse,
        );
        expect(writes, 0);
        sync.dispose();
      },
    );
  });
}
