import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:apple_watch_companion/controllers/native_monogram_sync_controller.dart';
import 'package:apple_watch_companion/models/native_monogram_mirror.dart';
import 'package:apple_watch_companion/models/native_monogram_preferences.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_monogram_section.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_monogram_editor_screen.dart';
import 'package:apple_watch_companion/services/native_face_gallery.dart';
import 'package:apple_watch_companion/services/native_face_monogram.dart';
import 'package:apple_watch_companion/services/native_monogram_text_normalizer.dart';
import 'package:apple_watch_companion/services/native_monogram_text_rules.dart';
import 'package:apple_watch_companion/widgets/ios_list_tile.dart';
import '../support/bridge_fixtures.dart';
import '../support/channel_mocks.dart';

const _syncPair = '10000000-0000-0000-0000-000000000001';
const _syncEpoch = '20000000-0000-0000-0000-000000000001';
const _syncRequest = '30000000-0000-0000-0000-000000000001';
const _syncNow = 1791253000000;
const _syncSource = _syncNow / 1000 - 978307200;

Map<String, dynamic> _syncData({
  String? text = 'OLD',
  String origin = 'REMOTE',
  double stamp = _syncSource - 1,
  int at = _syncNow,
  bool known = true,
  String target = _syncPair,
  String session = _syncEpoch,
  String revision = 'a',
}) => {
  'connected': true,
  'bridgeAvailable': true,
  'observedAt': at,
  'pairId': target,
  'faceCollectionPair': target,
  'faceCollectionEpoch': session,
  'monogramMirrorVersion': 1,
  'monogramMirrorPair': target,
  'monogramMirrorEpoch': session,
  'monogramMirrorRevision': List.filled(64, revision).join(),
  'monogramMirrorKnown': known,
  if (known) ...{
    'monogramMirrorText': text,
    'monogramMirrorOrigin': origin,
    if (origin == 'LOCAL') 'monogramMirrorRequestId': _syncRequest,
    'monogramMirrorSourceTimestamp': stamp,
    'monogramMirrorUpdatedAt': at,
  },
  'monogramPreferencePair': target,
  'monogramPreferenceEpoch': session,
  'monogramPreferenceText': text,
  'monogramPreferenceSourceTimestamp': stamp,
  'monogramPreferenceObservedAt': at,
};

NativeMonogramMirror _mirror(Map map) => NativeMonogramMirror.fromBridge(map)!;

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('NativeFaceMonogram slot metadata', () {
    test(
      'Native monogram toggles retain unrelated and future data',
      tags: ['unit', 'assets'],
      () async {
        final profiles = await NativeFaceGallery.load();
        final color = profiles.singleWhere(
          (p) => p.family == 'type:color rich',
        );
        final monogram = color.complicationLayout!.monogram!;
        expect(monogram.slot, 'monogram');
        final config =
            jsonDecode(color.configurationJson) as Map<String, dynamic>;
        config['complications'] = {
          'top left': {
            'future': {
              'opaque': [1, true, 'retained'],
            },
          },
        };
        final original = jsonEncode(config);
        expect(monogram.value(config), false);
        expect(monogram.select(config, true), true);
        expect(config['complications']['monogram'], {'app': 'monogram'});
        config['complications']['monogram']['future'] = 'native extension';
        expect(monogram.select(config, true), false);
        expect(
          config['complications']['monogram']['future'],
          'native extension',
        );
        expect(monogram.select(config, false), true);
        expect(jsonEncode(config), original);
        config['complications'] = {
          'monogram': {'app': 'monogram'},
        };
        expect(monogram.select(config, false), true);
        expect(config.containsKey('complications'), false);
        for (final malformed in [
          false,
          ['invalid'],
          {'monogram': 1},
          {'monogram': {}},
        ]) {
          config['complications'] = malformed;
          final before = jsonEncode(config);
          expect(monogram.value(config), isNull);
          expect(monogram.select(config, true), false);
          expect(monogram.select(config, false), false);
          expect(jsonEncode(config), before);
        }
        expect(
          profiles.where((p) => p.complicationLayout?.monogram != null),
          hasLength(1),
        );
      },
    );

    test(
      'Monogram metadata cannot target ordinary complication slots',
      tags: ['unit'],
      () {
        for (final bad in [
          {
            'slot': 'top',
            'enabled': {'app': 'monogram'},
          },
          {
            'slot': 'monogram',
            'enabled': {'app': 'battery'},
          },
          {
            'slot': 'monogram',
            'enabled': {'app': 'monogram', 'text': 'invented'},
          },
        ]) {
          expect(
            () => NativeFaceMonogram.fromJson(bad, {'monogram'}),
            throwsFormatException,
          );
        }
      },
    );
  });

  group('NativeMonogramPreferences and text rules', () {
    test(
      'All native emoji-set scalar observations match the Dart validator',
      tags: ['unit'],
      () {
        final document =
            jsonDecode(
                  File(
                    'test/fixtures/native_faces/monogram_rules.json',
                  ).readAsStringSync(),
                )
                as Map;
        final ranges = (document['emojiRanges'] as List).cast<List>();
        var interval = 0, checked = 0;
        for (var scalar = 0; scalar < 0x110000; scalar++) {
          if (scalar >= 0xd800 && scalar <= 0xdfff) continue;
          while (interval < ranges.length && scalar > ranges[interval][1]) {
            interval++;
          }
          final emoji =
              interval < ranges.length && scalar >= ranges[interval][0];
          if (NativeMonogramTextRules.valid(String.fromCharCode(scalar)) ==
              emoji) {
            fail('Native scalar mismatch: $scalar');
          }
          checked++;
        }
        expect(checked, document['checked']);
        for (final invalid in [
          '',
          'ABCDEF',
          'ééé',
          '1️⃣',
          '🇺🇦',
          String.fromCharCode(0xd800),
        ]) {
          expect(NativeMonogramTextRules.valid(invalid), false);
        }
        for (final valid in ['ABCDE', 'É', '你好', '𐐀', 'AB CD', 'é']) {
          expect(NativeMonogramTextRules.valid(valid), true);
        }
      },
    );

    test(
      'Only exact target observations publish custom text; deletion is distinct',
      tags: ['unit'],
      () {
        const time = 1800000000000;
        final report = <String, dynamic>{
          'connected': true,
          'bridgeAvailable': true,
          'observedAt': time,
          'faceCollectionPair': kTestPair,
          'faceCollectionEpoch': kTestEpoch,
          'monogramPreferencePair': kTestPair,
          'monogramPreferenceEpoch': kTestEpoch,
          'monogramPreferenceText': 'É',
          'monogramPreferenceObservedAt': time,
          'monogramPreferenceSourceTimestamp': time / 1000 - 978307200,
        };
        final received = NativeMonogramPreferences.fromBridge(report);
        expect(received.received, true);
        expect(received.text, 'É');
        final removed = NativeMonogramPreferences.fromBridge(
          {...report}..remove('monogramPreferenceText'),
        );
        expect(removed.received, true);
        expect(removed.text, isNull);
        for (final change in <String, Object?>{
          'connected': false,
          'monogramPreferencePair': kTestEpoch,
          'monogramPreferenceEpoch': kTestPair,
          'monogramPreferenceObservedAt': 0,
          'monogramPreferenceSourceTimestamp': double.nan,
          'monogramPreferenceText': false,
        }.entries) {
          expect(
            NativeMonogramPreferences.fromBridge({
              ...report,
              change.key: change.value,
            }).received,
            false,
          );
        }
        expect(const NativeMonogramPreferences.unknown().received, false);
      },
    );
  });

  group('NativeMonogramTextNormalizer', () {
    const normalizer = NativeMonogramTextNormalizer();

    test(
      'Native locale/composed-range corpus retains order and validates the final value',
      tags: ['unit'],
      () async {
        final corpus =
            jsonDecode(
                  File(
                    'test/fixtures/native_faces/monogram_normalization.json',
                  ).readAsStringSync(),
                )
                as Map;
        for (final row in corpus['cases'] as List) {
          mockTextChannel((call) async {
            expect(call.method, 'normalizeMonogram');
            expect(call.arguments, {'text': row['input']});
            return row['normalized'];
          });
          final value = await normalizer.normalize(row['input'] as String);
          expect(value.text, row['normalized']);
          expect(value.valid, row['valid']);
        }
      },
    );

    test(
      'Malformed text and oversized input never cross the host boundary',
      tags: ['unit'],
      () async {
        mockTextChannel((_) async => fail('No host call expected'));
        for (final input in [
          String.fromCharCode(0xd800),
          String.fromCharCode(0xdc00),
          'a' * 4097,
        ]) {
          await expectLater(normalizer.normalize(input), throwsFormatException);
        }
      },
    );

    test(
      'Unavailable or malformed host replies cannot imply a successful edit',
      tags: ['unit'],
      () async {
        for (final reply in <Object?>[
          null,
          false,
          {'text': 'AB'},
          'a' * 12289,
        ]) {
          mockTextChannel((_) async => reply);
          await expectLater(normalizer.normalize('ab'), throwsFormatException);
        }
        mockTextChannel((_) async => throw MissingPluginException());
        await expectLater(
          normalizer.normalize('i'),
          throwsA(isA<MissingPluginException>()),
        );
        mockTextChannel(
          (_) async => throw PlatformException(code: 'INVALID_TEXT'),
        );
        await expectLater(
          normalizer.normalize('i'),
          throwsA(isA<PlatformException>()),
        );
      },
    );
  });

  group('NativeMonogramSyncController', () {
    test(
      'Equivalent Bridge publications do not enqueue reconciliation or notify the editor',
      tags: ['unit'],
      () async {
        var notifications = 0, sends = 0;
        final sync = NativeMonogramSyncController(
          now: () => _syncNow,
          persist: (_) async {},
          send: (_, _) async {
            sends++;
            return (status: 'QUEUED', requestId: _syncRequest);
          },
        );
        sync.addListener(() => notifications++);
        for (var i = 0; i < 1000; i++) {
          final publication = _syncData();
          sync.observe(
            _mirror(publication),
            NativeMonogramPreferences.fromBridge(publication),
          );
        }
        await flushMicrotasks();
        expect(notifications, 1);
        expect(sends, 0);
        sync.dispose();
      },
    );

    test(
      'Unknown, deletion and local intent remain separate and malformed scope is rejected',
      tags: ['unit'],
      () {
        expect(_mirror(_syncData(known: false)).known, false);
        expect(_mirror(_syncData(text: null)).known, true);
        expect(_mirror(_syncData(text: null)).text, isNull);
        expect(_mirror(_syncData(origin: 'LOCAL')).origin, 'LOCAL');
        for (final entry in <String, Object?>{
          'connected': false,
          'pairId': _syncEpoch,
          'monogramMirrorVersion': 2,
          'monogramMirrorRevision': 'a',
          'monogramMirrorText': '😀',
          'monogramMirrorSourceTimestamp': double.nan,
        }.entries) {
          expect(
            NativeMonogramMirror.fromBridge({
              ..._syncData(),
              entry.key: entry.value,
            }),
            isNull,
          );
        }
        expect(
          NativeMonogramMirror.fromBridge({
            ..._syncData(known: false),
            'monogramMirrorText': 'X',
          }),
          isNull,
        );
      },
    );

    test(
      'Persistence failure prevents transport; losing context while saving also prevents transport',
      tags: ['unit'],
      () async {
        var sends = 0;
        final baseline = _mirror(_syncData());
        final broken = NativeMonogramSyncController(
          now: () => _syncNow,
          persist: (_) async => throw StateError('disk'),
          send: (_, _) async {
            sends++;
            return (status: 'QUEUED', requestId: _syncRequest);
          },
        );
        broken.observe(baseline, const NativeMonogramPreferences.unknown());
        await expectLater(broken.update('X', baseline), throwsStateError);
        expect(sends, 0);
        expect(broken.state, MonogramSyncState.storageError);
        broken.dispose();
        final gate = Completer<void>();
        final sync = NativeMonogramSyncController(
          now: () => _syncNow,
          persist: (_) => gate.future,
          send: (_, _) async {
            sends++;
            return (status: 'QUEUED', requestId: _syncRequest);
          },
        );
        sync.observe(baseline, const NativeMonogramPreferences.unknown());
        final result = sync.update('X', baseline);
        await flushMicrotasks();
        sync.observe(null, const NativeMonogramPreferences.unknown());
        gate.complete();
        expect((await result).status, 'REJECTED');
        expect(sends, 0);
        sync.dispose();
      },
    );

    test(
      'Early ACK proves delivery only; a matching owned newer native echo confirms',
      tags: ['unit'],
      () async {
        String? saved;
        var sends = 0;
        final gate = Completer<MonogramReceipt>();
        final initial = _syncData();
        final baseline = _mirror(initial);
        final sync = NativeMonogramSyncController(
          now: () => _syncNow + 1000,
          persist: (value) async => saved = value,
          send: (text, _) {
            sends++;
            expect(jsonDecode(saved!)['pairs'][_syncPair]['text'], text);
            return gate.future;
          },
        );
        sync.observe(baseline, NativeMonogramPreferences.fromBridge(initial));
        final result = sync.update('NEW', baseline);
        await flushMicrotasks();
        sync.operation({
          'requestId': _syncRequest,
          'epoch': _syncEpoch,
          'status': 'APP_ACK_RECEIVED',
        });
        gate.complete((status: 'QUEUED', requestId: _syncRequest));
        await result;
        await flushMicrotasks();
        expect(sync.state, MonogramSyncState.delivered);
        final local = _syncData(
          text: 'NEW',
          origin: 'LOCAL',
          stamp: _syncSource + 1,
          at: _syncNow + 1000,
          revision: 'b',
        );
        sync.observe(
          _mirror(local),
          NativeMonogramPreferences.fromBridge(local),
        );
        await flushMicrotasks();
        expect(sync.state, MonogramSyncState.delivered);
        final remote = _syncData(
          text: 'NEW',
          stamp: _syncSource + 1,
          at: _syncNow + 1000,
          revision: 'c',
        );
        sync.observe(
          _mirror(remote),
          NativeMonogramPreferences.fromBridge(remote),
        );
        await flushMicrotasks();
        expect(sync.state, MonogramSyncState.confirmed);
        expect(sends, 1);
        sync.dispose();
        final restored = NativeMonogramSyncController(
          saved: saved,
          now: () => _syncNow + 1000,
          persist: (_) async {},
          send: (_, _) async {
            sends++;
            return (status: 'QUEUED', requestId: _syncRequest);
          },
        );
        restored.observe(
          baseline,
          NativeMonogramPreferences.fromBridge(initial),
        );
        await flushMicrotasks();
        expect(restored.state, MonogramSyncState.idle);
        expect(restored.text, 'OLD');
        expect(sends, 1);
        restored.dispose();
      },
    );

    test(
      'Old matching text, foreign epoch, and unrelated ACK never confirm; restart never replays',
      tags: ['unit'],
      () async {
        var sends = 0;
        String? saved;
        final initial = _syncData(text: 'NEW', stamp: _syncSource);
        final baseline = _mirror(initial);
        final sync = NativeMonogramSyncController(
          now: () => _syncNow,
          persist: (value) async => saved = value,
          send: (_, _) async {
            sends++;
            return (status: 'QUEUED', requestId: _syncRequest);
          },
        );
        sync.observe(baseline, NativeMonogramPreferences.fromBridge(initial));
        await sync.update('NEW', baseline);
        await flushMicrotasks();
        expect(sync.state, MonogramSyncState.awaitingDelivery);
        sync.operation({
          'requestId': _syncPair,
          'epoch': _syncEpoch,
          'status': 'APP_ACK_RECEIVED',
        });
        await flushMicrotasks();
        expect(sync.state, MonogramSyncState.awaitingDelivery);
        final foreign = _syncData(
          text: 'NEW',
          stamp: _syncSource + 1,
          at: _syncNow + 1000,
          session: _syncPair,
        );
        sync.observe(
          _mirror(foreign),
          NativeMonogramPreferences.fromBridge(foreign),
        );
        await flushMicrotasks();
        expect(sync.state, MonogramSyncState.uncertain);
        sync.dispose();
        final restored = NativeMonogramSyncController(
          saved: saved,
          now: () => _syncNow,
          persist: (_) async {},
          send: (_, _) async {
            sends++;
            return (status: 'QUEUED', requestId: _syncRequest);
          },
        );
        restored.observe(
          baseline,
          NativeMonogramPreferences.fromBridge(initial),
        );
        await flushMicrotasks();
        expect(restored.state, MonogramSyncState.uncertain);
        expect(sends, 1);
        restored.dispose();
      },
    );
  });

  group('NativeMonogramEditorScreen and section UI', () {
    testWidgets(
      'Text row belongs to enabled installed faces, while gallery keeps only its switch',
      tags: ['widget'],
      (tester) async {
        final monogram = NativeFaceMonogram.fromJson(
          {
            'slot': 'monogram',
            'enabled': {'app': 'monogram'},
          },
          {'monogram'},
        );
        final configuration = <String, dynamic>{
          'complications': {
            'monogram': {'app': 'monogram'},
          },
        };
        Future<void> show(bool installed) => tester.pumpWidget(
          CupertinoApp(
            home: NativeFaceMonogramSection(
              monogram: monogram,
              configuration: configuration,
              hasTextEditor: installed,
              text: 'AB',
              onEdit: () {},
              onChanged: (_) {},
            ),
          ),
        );
        await show(false);
        expect(find.byType(IosListTile), findsOneWidget);
        await show(true);
        expect(find.byType(IosListTile), findsNWidgets(2));
        expect(find.text('AB'), findsOneWidget);
        monogram.select(configuration, false);
        await show(true);
        expect(find.byType(IosListTile), findsOneWidget);
        expect(find.text('AB'), findsNothing);
      },
    );

    test(
      'Editing permits long ordinary text, preserves composition and rejects committed emoji',
      tags: ['unit'],
      () {
        const formatter = NativeMonogramInputFormatter();
        const old = TextEditingValue(text: 'ABC');
        const long = TextEditingValue(text: 'abcdefgh');
        expect(formatter.formatEditUpdate(old, long), long);
        expect(
          formatter.formatEditUpdate(old, const TextEditingValue(text: '😀')),
          old,
        );
        const composing = TextEditingValue(
          text: '你好',
          composing: TextRange(start: 0, end: 2),
        );
        expect(formatter.formatEditUpdate(old, composing), composing);
        expect(
          formatter.formatEditUpdate(old, const TextEditingValue()).text,
          '',
        );
      },
    );

    testWidgets(
      'Done commits host-normalized text; empty input leaves the previous preference intact',
      tags: ['widget'],
      (tester) async {
        var writes = 0, normalizes = 0;
        String input = 'abcdef';
        Future<void> open() async {
          await tester.pumpWidget(
            CupertinoApp(
              home: Builder(
                builder: (context) => CupertinoPageScaffold(
                  child: CupertinoButton(
                    child: const Text('Edit'),
                    onPressed: () => Navigator.of(context).push(
                      CupertinoPageRoute<void>(
                        fullscreenDialog: true,
                        builder: (_) => NativeMonogramEditorScreen(
                          initialText: input,
                          canSubmit: () => true,
                          normalize: (value) async {
                            normalizes++;
                            expect(value, input);
                            return (text: 'ABCDE', valid: true);
                          },
                          submit: (value) async {
                            writes++;
                            expect(value, 'ABCDE');
                            return (status: 'QUEUED', requestId: null);
                          },
                        ),
                      ),
                    ),
                  ),
                ),
              ),
            ),
          );
          await tester.tap(find.text('Edit'));
          await tester.pumpAndSettle();
        }

        await open();
        await tester.tap(find.text('Done'));
        await tester.pumpAndSettle();
        expect(writes, 1);
        expect(normalizes, 1);
        expect(find.byType(NativeMonogramEditorScreen), findsNothing);
        input = '';
        await open();
        await tester.tap(find.text('Done'));
        await tester.pumpAndSettle();
        expect(writes, 1);
        expect(normalizes, 1);
      },
    );

    testWidgets(
      'Invalid normalized result and changed target keep editor open without sending',
      tags: ['widget'],
      (tester) async {
        var writes = 0, allowed = true;
        await tester.pumpWidget(
          CupertinoApp(
            home: NativeMonogramEditorScreen(
              initialText: 'ßßß',
              canSubmit: () => allowed,
              normalize: (_) async => (text: 'SSSSSS', valid: false),
              submit: (_) async {
                writes++;
                return (status: 'QUEUED', requestId: null);
              },
            ),
          ),
        );
        await tester.pumpAndSettle();
        await tester.tap(find.text('Done'));
        await tester.pumpAndSettle();
        expect(writes, 0);
        expect(
          find.text('This text cannot be used as a monogram.'),
          findsOneWidget,
        );
        allowed = false;
        await tester.tap(find.text('Done'));
        await tester.pumpAndSettle();
        expect(writes, 0);
        expect(
          find.text('Connect your Apple Watch to edit its monogram.'),
          findsOneWidget,
        );
      },
    );
  });
}
