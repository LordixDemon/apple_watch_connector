import 'dart:async';
import 'dart:convert';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:apple_watch_companion/controllers/native_face_autosave_controller.dart';
import 'package:apple_watch_companion/controllers/native_face_controller.dart';
import 'package:apple_watch_companion/controllers/native_face_transient_preview.dart';
import 'package:apple_watch_companion/services/native_face_edit_metadata.dart';
import 'package:apple_watch_companion/services/native_face_gallery.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import '../support/bridge_fixtures.dart';
import '../support/channel_mocks.dart';

String _changeJson(String json, void Function(Map<String, dynamic>) edit) {
  final value = jsonDecode(json) as Map<String, dynamic>;
  edit(value);
  return jsonEncode(value);
}

class _AutosaveHarness {
  final events = StreamController<dynamic>();
  late final bridge = WatchBridgeService(events: events.stream);
  late final faces = NativeFaceController(bridge);
  late NativeFaceAutosaveController saves;
  final writes = <String>[];
  final calls = <MethodCall>[];
  int stamp = DateTime.now().millisecondsSinceEpoch;
  String epoch = kTestEpoch;
  Completer<void>? hold;
  bool failStorage = false;
  String receipt = 'QUEUED';

  Future<void> start({String? saved}) async {
    mockBridgeChannel((call) async {
      calls.add(call);
      return {
        'status': receipt,
        'requestId': calls.length == 1 ? kTestFace1 : kTestFace2,
        'faceId': kTestFace1,
      };
    });
    saves = NativeFaceAutosaveController(
      faces: faces,
      saved: saved,
      persist: (value) async {
        await hold?.future;
        if (failStorage) throw StateError('storage unavailable');
        writes.add(value);
      },
    );
    observe(kTestFaceConfig);
    await flushMicrotasks(4);
  }

  void observe(String json) => events.add({
    'type': 'connection',
    'data': {
      ...nativeFaceReport(++stamp, json: json),
      'faceCollectionEpoch': epoch,
    },
  });

  void operation(String request, String status) => events.add({
    'type': 'operation',
    'data': {'requestId': request, 'epoch': epoch, 'status': status},
  });

  Future<bool> stage(String expected, String desired) =>
      saves.stage(kTestPair, epoch, kTestFace1, expected, desired);

  NativeFaceEdit? get edit => saves.edit(kTestPair, kTestFace1);

  Map<String, dynamic> submitted(int i) =>
      jsonDecode(utf8.decode(calls[i].arguments['configuration'] as Uint8List))
          as Map<String, dynamic>;

  Future<void> close() async {
    saves.dispose();
    faces.dispose();
    bridge.dispose();
    await events.close();
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('NativeFaceAutosaveController', () {
    final blue = _changeJson(
      kTestFaceConfig,
      (c) => c['customization']['color'] = 'blue',
    );

    test(
      'Autosave is durable before sending; ACK is not proof and newer edits preserve normalized readback',
      tags: ['unit'],
      () async {
        final h = _AutosaveHarness();
        await h.start();
        addTearDown(h.close);
        expect(await h.stage(kTestFaceConfig, blue), true);
        await flushMicrotasks(4);
        expect(h.calls.single.method, 'updateNativeFace');
        expect(
          h.writes.any(
            (s) =>
                (jsonDecode(s)['edits'] as List).single['state'] == 'sending',
          ),
          true,
        );
        expect(h.saves.canLeave(kTestPair, kTestFace1), true);
        final latest = _changeJson(blue, (c) {
          c['customization']['style'] = 'round';
          c['complications'].remove('bottom');
        });
        expect(await h.stage(blue, latest), true);
        await flushMicrotasks(4);
        expect(h.calls.length, 1);
        h.operation(kTestFace1, 'APP_ACK_RECEIVED');
        final normalized = _changeJson(blue, (c) {
          c['customization']['color'] = 'watch-normalized-blue';
          c['customization']['opaque'] = 'peer';
          c['peer field'] = {'keep': true};
        });
        h.observe(normalized);
        await flushMicrotasks(4);
        expect(h.edit!.state, NativeFaceSaveState.sending);
        expect(h.calls.length, 1);
        h.operation(kTestFace1, 'NATIVE_FACE_APPLIED');
        await flushMicrotasks(4);
        expect(h.calls.length, 2);
        final second = h.submitted(1);
        expect(second['customization'], {
          'color': 'watch-normalized-blue',
          'opaque': 'peer',
          'style': 'round',
        });
        expect(second['peer field'], {'keep': true});
        expect(second['complications'], isEmpty);
        h.observe(jsonEncode(second));
        h.operation(kTestFace2, 'NATIVE_FACE_APPLIED');
        await flushMicrotasks(4);
        expect(h.edit, null);
        expect(jsonDecode(h.writes.last)['edits'], isEmpty);
      },
    );

    test(
      'Unsent rapid edits coalesce while storage is held and never send before durable save',
      tags: ['unit'],
      () async {
        final h = _AutosaveHarness();
        await h.start();
        addTearDown(h.close);
        h.hold = Completer<void>();
        final one = h.stage(kTestFaceConfig, blue);
        final latest = _changeJson(
          blue,
          (c) => c['customization']['style'] = 'round',
        );
        final two = h.stage(blue, latest);
        await flushMicrotasks(4);
        expect(h.calls, isEmpty);
        expect(h.saves.canLeave(kTestPair, kTestFace1), false);
        h.hold!.complete();
        h.hold = null;
        expect(await one, true);
        expect(await two, true);
        await flushMicrotasks(4);
        expect(h.calls.length, 1);
        expect(h.submitted(0)['customization']['style'], 'round');
        expect(h.saves.canLeave(kTestPair, kTestFace1), true);
      },
    );

    test(
      'A changed epoch during storage prevents transmission and requires explicit retry with current owner',
      tags: ['unit'],
      () async {
        final h = _AutosaveHarness();
        await h.start();
        addTearDown(h.close);
        h.hold = Completer<void>();
        final pending = h.stage(kTestFaceConfig, blue);
        await flushMicrotasks(4);
        h.epoch = kTestFace2;
        h.observe(kTestFaceConfig);
        await flushMicrotasks(4);
        h.hold!.complete();
        h.hold = null;
        await pending;
        await flushMicrotasks(4);
        expect(h.calls, isEmpty);
        expect(h.saves.canEdit(kTestPair, h.epoch, kTestFace1), false);
        expect(h.edit!.state, NativeFaceSaveState.conflict);
        expect(await h.saves.retry(kTestPair, h.epoch, kTestFace1), true);
        await flushMicrotasks(4);
        expect(h.calls.length, 1);
        expect(h.edit!.epoch, h.epoch);
        expect(h.faces.collection.epoch, h.epoch);
      },
    );

    test(
      'Failed storage does not transmit; explicit retry saves before sending',
      tags: ['unit'],
      () async {
        final h = _AutosaveHarness();
        await h.start();
        addTearDown(h.close);
        h.failStorage = true;
        expect(await h.stage(kTestFaceConfig, blue), false);
        await flushMicrotasks(4);
        expect(h.calls, isEmpty);
        expect(h.edit!.state, NativeFaceSaveState.storageFailure);
        expect(h.saves.canLeave(kTestPair, kTestFace1), false);
        h.failStorage = false;
        expect(await h.saves.retry(kTestPair, h.epoch, kTestFace1), true);
        await flushMicrotasks(4);
        expect(h.calls.length, 1);
      },
    );

    test(
      'Storage failure during an active operation cannot allow retry or duplicate transmission',
      tags: ['unit'],
      () async {
        final h = _AutosaveHarness();
        await h.start();
        addTearDown(h.close);
        await h.stage(kTestFaceConfig, blue);
        await flushMicrotasks(4);
        h.failStorage = true;
        final latest = _changeJson(
          blue,
          (c) => c['customization']['style'] = 'round',
        );
        expect(await h.stage(blue, latest), false);
        await flushMicrotasks(4);
        h.failStorage = false;
        expect(await h.saves.retry(kTestPair, h.epoch, kTestFace1), false);
        expect(h.calls.length, 1);
        h.observe(blue);
        h.operation(kTestFace1, 'NATIVE_FACE_APPLIED');
        await flushMicrotasks(4);
        expect(h.calls.length, 2);
        expect(h.submitted(1)['customization']['style'], 'round');
      },
    );

    test(
      'Unknown result, reconnect and process reload keep the draft but never automatically replay',
      tags: ['unit'],
      () async {
        final h = _AutosaveHarness();
        await h.start();
        await h.stage(kTestFaceConfig, blue);
        await flushMicrotasks(4);
        h.operation(kTestFace1, 'UNKNOWN');
        await flushMicrotasks(4);
        expect(h.edit!.state, NativeFaceSaveState.uncertain);
        final saved = h.writes.last;
        h.observe(kTestFaceConfig);
        await flushMicrotasks(4);
        expect(h.calls.length, 1);
        await h.close();
        final resumed = _AutosaveHarness();
        await resumed.start(saved: saved);
        addTearDown(resumed.close);
        expect(resumed.calls, isEmpty);
        expect(resumed.edit!.desired, blue);
        expect(resumed.edit!.state, NativeFaceSaveState.uncertain);
        expect(resumed.saves.canLeave(kTestPair, kTestFace1), true);
        expect(
          await resumed.saves.retry(kTestPair, resumed.epoch, kTestFace1),
          true,
        );
        await flushMicrotasks(4);
        expect(resumed.calls.length, 1);
      },
    );

    test(
      'An external configuration conflict never overwrites the peer; explicit retry merges only edited fields',
      tags: ['unit'],
      () async {
        final h = _AutosaveHarness();
        await h.start();
        addTearDown(h.close);
        h.hold = Completer<void>();
        final staged = h.stage(kTestFaceConfig, blue);
        await flushMicrotasks(4);
        final peer = _changeJson(
          kTestFaceConfig,
          (c) => c['customization']['peer'] = 'untouched',
        );
        h.observe(peer);
        await flushMicrotasks(4);
        h.hold!.complete();
        h.hold = null;
        await staged;
        await flushMicrotasks(4);
        expect(h.calls, isEmpty);
        expect(h.edit!.state, NativeFaceSaveState.conflict);
        expect(await h.saves.retry(kTestPair, h.epoch, kTestFace1), true);
        await flushMicrotasks(4);
        expect(h.submitted(0)['customization'], {
          'color': 'blue',
          'peer': 'untouched',
        });
      },
    );

    test(
      'Retry retains intervening Watch metrics without counting a retained editor visit twice',
      tags: ['unit'],
      () async {
        final h = _AutosaveHarness();
        await h.start();
        addTearDown(h.close);
        final baseline = _changeJson(kTestFaceConfig, (c) {
          c['metrics'] = {
            'origin': 9,
            'editedState': 1,
            'dateCreated': 10,
            'dateLastEdited': 20,
            'numberOfCompanionEdits': 7,
            'numberOfGizmoEdits': 1,
          };
        });
        h.observe(baseline);
        await flushMicrotasks(4);
        final edited = jsonDecode(baseline) as Map<String, dynamic>;
        edited['customization']['color'] = 'blue';
        final session = NativeFaceEditMetadata(
          now: () => DateTime.fromMicrosecondsSinceEpoch(30 * 1000000),
        );
        session.markEdited(edited);
        expect(await h.stage(baseline, jsonEncode(edited)), true);
        await flushMicrotasks(4);
        expect(h.submitted(0)['metrics']['numberOfCompanionEdits'], 8);
        h.operation(kTestFace1, 'UNKNOWN');
        await flushMicrotasks(4);
        expect(h.edit!.state, NativeFaceSaveState.uncertain);
        final peer = _changeJson(baseline, (c) {
          c['metrics']['numberOfCompanionEdits'] = 9;
          c['metrics']['numberOfGizmoEdits'] = 2;
          c['metrics']['dateLastEdited'] = 40;
          c['metrics']['editedState'] = 3;
          c['metrics']['future'] = {'keep': true};
        });
        h.observe(peer);
        await flushMicrotasks(4);
        expect(h.calls, hasLength(1));
        expect(await h.saves.retry(kTestPair, h.epoch, kTestFace1), true);
        await flushMicrotasks(4);
        expect(h.calls, hasLength(2));
        final retried = h.submitted(1);
        expect(retried['customization']['color'], 'blue');
        expect(retried['metrics'], jsonDecode(peer)['metrics']);
        h.operation(kTestFace2, 'APP_ACK_RECEIVED');
        h.observe(jsonEncode(retried));
        await flushMicrotasks(4);
        expect(h.edit!.state, NativeFaceSaveState.sending);
        h.operation(kTestFace2, 'NATIVE_FACE_APPLIED');
        await flushMicrotasks(4);
        expect(h.edit, null);
      },
    );

    test(
      'A first edit with absent metrics preserves peer-created metrics when retrying',
      tags: ['unit'],
      () async {
        final h = _AutosaveHarness();
        await h.start();
        addTearDown(h.close);
        final edited = jsonDecode(blue) as Map<String, dynamic>;
        NativeFaceEditMetadata(
          now: () => DateTime.fromMicrosecondsSinceEpoch(30 * 1000000),
        ).markEdited(edited);
        expect(await h.stage(kTestFaceConfig, jsonEncode(edited)), true);
        await flushMicrotasks(4);
        h.operation(kTestFace1, 'UNKNOWN');
        await flushMicrotasks(4);
        final peer = _changeJson(kTestFaceConfig, (c) {
          c['metrics'] = {
            'origin': 5,
            'dateCreated': 10,
            'dateLastEdited': 40,
            'numberOfCompanionEdits': 2,
            'numberOfGizmoEdits': 1,
            'editedState': 2,
            'future': {'keep': true},
          };
        });
        h.observe(peer);
        await flushMicrotasks(4);
        expect(h.calls, hasLength(1));
        expect(await h.saves.retry(kTestPair, h.epoch, kTestFace1), true);
        await flushMicrotasks(4);
        expect(h.calls, hasLength(2));
        final retried = h.submitted(1);
        expect(retried['customization']['color'], 'blue');
        expect(retried['metrics'], jsonDecode(peer)['metrics']);
        expect(h.faces.collection.face(kTestFace1)!.configurationJson, peer);
        expect(edited['metrics']['numberOfCompanionEdits'], 1);
      },
    );

    test(
      'Stale editors, malformed input and different face families do not reserve, save or transmit',
      tags: ['unit'],
      () async {
        final h = _AutosaveHarness();
        await h.start();
        addTearDown(h.close);
        expect(await h.stage('invalid', blue), false);
        expect(await h.stage(kTestFaceConfig, '{'), false);
        expect(
          await h.stage(
            kTestFaceConfig,
            blue.replaceAll('com.apple.NativeFace', 'another.bundle'),
          ),
          false,
        );
        expect(await h.stage(blue, kTestFaceConfig), false);
        expect(h.writes, isEmpty);
        expect(h.calls, isEmpty);
        expect(h.edit, null);
      },
    );

    test(
      'Disposal during durable storage prevents sending after the provider goes away',
      tags: ['unit'],
      () async {
        final h = _AutosaveHarness();
        await h.start();
        h.hold = Completer<void>();
        final stage = h.stage(kTestFaceConfig, blue);
        await flushMicrotasks(4);
        h.saves.dispose();
        h.hold!.complete();
        h.hold = null;
        await stage;
        await flushMicrotasks(4);
        expect(h.calls, isEmpty);
        h.faces.dispose();
        h.bridge.dispose();
        await h.events.close();
      },
    );
  });

  group('NativeFaceEditMetadata', () {
    final first = DateTime.utc(2026, 10, 8, 12, 1, 2, 345, 678);
    final seconds =
        first.microsecondsSinceEpoch / Duration.microsecondsPerSecond;

    test(
      'An edit marks date, companion count and state once per detail controller, retaining opaque metrics',
      tags: ['unit'],
      () {
        var now = first;
        final original = <String, dynamic>{
          'origin': 9,
          'editedState': 1,
          'dateCreated': 123.456,
          'numberOfGizmoEdits': 4,
          'numberOfCompanionEdits': 7,
          'future': {
            'keep': ['opaque'],
          },
        };
        final configuration = <String, dynamic>{
          'face type': 'california',
          'metrics': original,
        };
        final edit = NativeFaceEditMetadata(now: () => now);
        edit.markEdited(configuration);
        expect(configuration['metrics'], {
          ...original,
          'editedState': 2,
          'numberOfCompanionEdits': 8,
          'dateLastEdited': seconds,
        });
        expect(original['numberOfCompanionEdits'], 7);
        now = first.add(const Duration(minutes: 1));
        edit.markEdited(configuration);
        expect(configuration['metrics']['numberOfCompanionEdits'], 8);
        expect(configuration['metrics']['dateLastEdited'], seconds);
        NativeFaceEditMetadata(now: () => now).markEdited(configuration);
        expect(configuration['metrics']['numberOfCompanionEdits'], 9);
        expect(configuration['metrics']['dateLastEdited'], seconds + 60);
      },
    );

    test(
      'Absent native metrics initialize only owned edit fields; nonnumeric counters and future edited states survive',
      tags: ['unit'],
      () {
        final configuration = <String, dynamic>{'face type': 'california'};
        NativeFaceEditMetadata(now: () => first).markEdited(configuration);
        expect(configuration['metrics'], {
          'dateLastEdited': seconds,
          'numberOfCompanionEdits': 1,
          'editedState': 2,
        });
        for (final counter in [
          'opaque',
          null,
          {'unknown': 1},
        ]) {
          final future = <String, dynamic>{
            'metrics': <String, dynamic>{
              'numberOfCompanionEdits': counter,
              'editedState': 3,
              'dateCreated': 12,
            },
          };
          NativeFaceEditMetadata(now: () => first).markEdited(future);
          expect(future['metrics']['numberOfCompanionEdits'], counter);
          expect(future['metrics']['editedState'], 3);
          expect(future['metrics']['dateCreated'], 12);
        }
        final invalid = <String, dynamic>{
          'metrics': ['opaque'],
        };
        final session = NativeFaceEditMetadata(now: () => first);
        expect(() => session.markEdited(invalid), throwsFormatException);
        invalid.remove('metrics');
        session.markEdited(invalid);
        expect(invalid['metrics']['numberOfCompanionEdits'], 1);
      },
    );

    test(
      'NSNumber counters truncate like integerValue, and booleans are numeric in the native model',
      tags: ['unit'],
      () {
        for (final entry in {2.75: 3, true: 2, false: 1}.entries) {
          final config = <String, dynamic>{
            'metrics': <String, dynamic>{'numberOfCompanionEdits': entry.key},
          };
          NativeFaceEditMetadata(now: () => first).markEdited(config);
          expect(config['metrics']['numberOfCompanionEdits'], entry.value);
        }
      },
    );

    test(
      'Unedited gallery Add assigns origin6, state1 and a fresh creation date on a copy',
      tags: ['unit'],
      () {
        final draft = <String, dynamic>{
          'face type': 'california',
          'customization': {'style': 'round'},
        };
        final before = jsonEncode(draft);
        final added = NativeFaceEditMetadata.forGalleryAddition(
          draft,
          now: first,
        );
        expect(added['metrics'], {
          'origin': 6,
          'dateCreated': seconds,
          'editedState': 1,
        });
        expect(jsonEncode(draft), before);
        final next = NativeFaceEditMetadata.forGalleryAddition(
          draft,
          now: first.add(const Duration(seconds: 1)),
        );
        expect(next['metrics']['dateCreated'], seconds + 1);
        expect(next['metrics'].containsKey('numberOfCompanionEdits'), false);
      },
    );

    test(
      'Shared Add supplies origin12 only for native zero and preserves import history',
      tags: ['unit'],
      () {
        for (final origin in [null, 0, false, .25, 6, 8, 12, true, 'future']) {
          final draft = <String, dynamic>{
            'face type': 'california',
            'metrics': <String, dynamic>{
              'origin': ?origin,
              'editedState': 2,
              'dateCreated': 10,
              'dateLastEdited': 20.5,
              'numberOfCompanionEdits': 3,
              'numberOfGizmoEdits': 4,
              'future': {'keep': true},
            },
          };
          final before = jsonEncode(draft);
          final added = NativeFaceEditMetadata.forSharedAddition(
            draft,
            now: first,
          );
          expect(
            added['metrics']['origin'],
            [null, 0, false, .25].contains(origin) ? 12 : origin,
          );
          expect(added['metrics']['dateCreated'], 20.5);
          expect(added['metrics']['dateLastEdited'], 20.5);
          expect(added['metrics']['editedState'], 2);
          expect(added['metrics']['numberOfCompanionEdits'], 3);
          expect(added['metrics']['numberOfGizmoEdits'], 4);
          expect(added['metrics']['future'], {'keep': true});
          expect(jsonEncode(draft), before);
        }
        final plain = NativeFaceEditMetadata.forSharedAddition({}, now: first);
        expect(plain['metrics'], {
          'origin': 12,
          'dateCreated': seconds,
          'editedState': 1,
        });
      },
    );

    test(
      'Edited gallery Add uses its first edit date, preserving metrics; external-assets origin is distinct',
      tags: ['unit'],
      () {
        final draft = <String, dynamic>{
          'metrics': <String, dynamic>{
            'editedState': 1,
            'dateCreated': 10,
            'numberOfGizmoEdits': 2,
            'future': 'opaque',
          },
        };
        NativeFaceEditMetadata(now: () => first).markEdited(draft);
        final before = jsonEncode(draft);
        final added = NativeFaceEditMetadata.forGalleryAddition(
          draft,
          now: first.add(const Duration(days: 1)),
        );
        expect(added['metrics']['dateCreated'], seconds);
        expect(added['metrics']['dateLastEdited'], seconds);
        expect(added['metrics']['numberOfCompanionEdits'], 1);
        expect(added['metrics']['numberOfGizmoEdits'], 2);
        expect(added['metrics']['editedState'], 2);
        expect(added['metrics']['future'], 'opaque');
        expect(jsonEncode(draft), before);
        expect(
          NativeFaceEditMetadata.forGalleryAddition(
            draft,
            externalAssets: true,
          )['metrics']['origin'],
          8,
        );
        final future = <String, dynamic>{
          'metrics': <String, dynamic>{'editedState': 3},
        };
        expect(
          NativeFaceEditMetadata.forGalleryAddition(
            future,
            now: first,
          )['metrics']['editedState'],
          3,
        );
      },
    );
  });

  group('NativeFaceTransientPreview', () {
    testWidgets(
      'Visual shades follow current native customization rules',
      tags: ['widget', 'assets'],
      (tester) async {
        final profiles = await tester.runAsync(NativeFaceGallery.load);
        final preview = NativeFaceTransientPreview();
        var checked = 0;
        for (final profile in profiles!) {
          for (final field in profile.editableFields) {
            final section = profile.pigmentSection(field);
            if (section == null) continue;
            for (final pigment in section.options.values.where(
              (p) => p.supportsShade,
            )) {
              final source =
                  jsonDecode(profile.configurationJson) as Map<String, dynamic>;
              final before = jsonEncode(source);
              final expected = jsonDecode(before) as Map<String, dynamic>;
              final token = pigment.tokenAt(25);
              profile.selectPigment(expected, field, token);
              preview.bind(source, profile.family, enabled: true);
              preview.show(field, token);
              expect(
                preview.configuration,
                expected,
                reason: '${profile.family}/$field/$token',
              );
              expect(jsonEncode(source), before);
              checked++;
            }
          }
        }
        expect(checked, greaterThanOrEqualTo(19));
        preview.dispose();
      },
    );

    test(
      'Transient shades share opaque intents and leave source/metrics untouched',
      tags: ['unit'],
      () {
        final opaque = {'intent': Object()};
        final source = <String, dynamic>{
          'customization': {'color': 'standard.orange', 'style': 'simple'},
          'complications': opaque,
          'metrics': {'numberOfCompanionEdits': 4},
        };
        final preview = NativeFaceTransientPreview();
        var notifications = 0;
        preview.addListener(() => notifications++);
        preview.bind(source, ('pair', 'epoch'), enabled: true);
        preview.show('color', 'standard.orange:0.25');
        expect(
          preview.configuration!['customization']['color'],
          'standard.orange:0.25',
        );
        expect(source['customization']['color'], 'standard.orange');
        expect(
          identical(preview.configuration!['complications'], opaque),
          isTrue,
        );
        expect(
          identical(preview.configuration!['metrics'], source['metrics']),
          isTrue,
        );
        expect(
          () => preview.configuration!['customization']['color'] = 'changed',
          throwsUnsupportedError,
        );
        preview.show('color', 'standard.orange:0.25');
        expect(notifications, 1);
        preview.bind(source, ('pair', 'epoch'), enabled: true);
        expect(
          preview.configuration!['customization']['color'],
          'standard.orange:0.25',
        );
        preview.clear();
        expect(identical(preview.configuration, source), isTrue);
        expect(notifications, 2);
        preview.dispose();
      },
    );

    test(
      'Rebinding, disable and external style edits discard transient shades',
      tags: ['unit'],
      () {
        final source = <String, dynamic>{
          'customization': {'color': 'standard.blue', 'style': 'simple'},
        };
        final preview = NativeFaceTransientPreview();
        void drag() => preview.show('color', 'standard.blue:0.41');
        preview.bind(source, ('pair', 'epoch'), enabled: true);
        drag();
        preview.bind(source, ('pair', 'epoch'), enabled: false);
        drag();
        expect(identical(preview.configuration, source), isTrue);
        preview.bind(source, ('pair', 'epoch'), enabled: true);
        expect(identical(preview.configuration, source), isTrue);
        drag();
        source['customization']['style'] = 'detailed';
        preview.bind(source, ('pair', 'epoch'), enabled: true);
        expect(identical(preview.configuration, source), isTrue);
        drag();
        preview.bind(source, ('different-pair', 'epoch'), enabled: true);
        expect(identical(preview.configuration, source), isTrue);
        drag();
        final replacement = <String, dynamic>{...source};
        preview.bind(replacement, ('different-pair', 'epoch'), enabled: true);
        expect(identical(preview.configuration, replacement), isTrue);
        preview.dispose();
      },
    );
  });
}
