import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';
import 'package:crypto/crypto.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/controllers/native_face_controller.dart';
import 'package:apple_watch_companion/models/native_face_collection.dart';
import 'package:apple_watch_companion/providers/watch_connection_provider.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/my_watch_tab.dart';
import 'package:apple_watch_companion/services/native_watch_face_archive.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/theme/ios_colors.dart';
import 'package:apple_watch_companion/widgets/native_face_collection_panel.dart';
import '../support/bridge_fixtures.dart';
import '../support/channel_mocks.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_watch_face_api.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('NativeFaceController mutations, proofs, transfers and selection', () {
    test(
      'Only correlated native readback proof can confirm Watch-normalized intent bytes',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final stamp = DateTime.now().millisecondsSinceEpoch;
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(stamp, order: [kTestFace1]),
        });
        await flushMicrotasks();
        final controller = NativeFaceController(bridge);
        mockBridgeChannel(
          (_) async => {
            'status': 'QUEUED',
            'faceId': kTestFace2,
            'requestId': kTestFace2,
          },
        );
        final result = controller.duplicate(kTestFace1);
        await flushMicrotasks();
        for (final status in ['APP_ACK_RECEIVED', 'APP_RESPONSE_RECEIVED']) {
          events.add({
            'type': 'operation',
            'data': {
              'requestId': kTestFace2,
              'epoch': kTestEpoch,
              'status': status,
            },
          });
        }
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            stamp + 1,
            order: [kTestFace1, kTestFace2],
            selected: kTestFace2,
            json: kTestFaceConfig.replaceFirst(
              '"intent":"opaque"',
              '"intent":"rearchived"',
            ),
          ),
        });
        await flushMicrotasks();
        expect(controller.busy, isTrue);
        events.add({
          'type': 'operation',
          'data': {
            'requestId': kTestFace1,
            'epoch': kTestEpoch,
            'status': 'NATIVE_FACE_APPLIED',
          },
        });
        await flushMicrotasks();
        expect(controller.busy, isTrue);
        events.add({
          'type': 'operation',
          'data': {
            'requestId': kTestFace2,
            'epoch': kTestEpoch,
            'status': 'NATIVE_FACE_APPLIED',
          },
        });
        expect(await result, isTrue);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'In-place resources stage the existing UUID and original hash and require native resource proof',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final now = DateTime.now().millisecondsSinceEpoch;
        events.add({'type': 'connection', 'data': nativeFaceReport(now)});
        await flushMicrotasks();
        final controller = NativeFaceController(bridge);
        final archive = nativeFaceArchiveZip(kTestFaceConfig);
        final hash = sha256.convert(archive).toString();
        final uploaded = BytesBuilder();
        final methods = <String>[];
        mockBridgeChannel((call) async {
          methods.add(call.method);
          final args = call.arguments as Map;
          switch (call.method) {
            case 'beginNativeFaceImport':
              expect(args['faceId'], kTestFace1);
              expect(args['baselineHash'], hash);
              return {
                'status': 'UPLOADING',
                'uploadId': kTestFace2,
                'offset': 0,
              };
            case 'appendNativeFaceImport':
              expect(args['offset'], uploaded.length);
              uploaded.add(args['chunk'] as Uint8List);
              return {'status': 'UPLOADING', 'offset': uploaded.length};
            case 'finishNativeFaceImport':
              return {
                'status': 'QUEUED',
                'faceId': kTestFace1,
                'requestId': kTestFace2,
              };
            default:
              fail('Unexpected mutation: ${call.method}');
          }
        });
        final result = controller.replaceResources(
          kTestFace1,
          archive,
          originalJson: kTestFaceConfig,
          originalArchiveHash: hash,
          pair: kTestPair,
          epoch: kTestEpoch,
        );
        await flushMicrotasks();
        expect(methods, [
          'beginNativeFaceImport',
          'appendNativeFaceImport',
          'finishNativeFaceImport',
        ]);
        expect(uploaded.takeBytes(), archive);
        events.add({'type': 'connection', 'data': nativeFaceReport(now + 1)});
        events.add({
          'type': 'operation',
          'data': {
            'requestId': kTestFace2,
            'epoch': kTestEpoch,
            'status': 'APP_ACK_RECEIVED',
          },
        });
        await flushMicrotasks();
        expect(controller.busy, isTrue);
        events.add({
          'type': 'operation',
          'data': {
            'requestId': kTestFace2,
            'epoch': kTestFace1,
            'status': 'NATIVE_FACE_APPLIED',
          },
        });
        await flushMicrotasks();
        expect(controller.busy, isTrue);
        events.add({
          'type': 'operation',
          'data': {
            'requestId': kTestFace2,
            'epoch': kTestEpoch,
            'status': 'NATIVE_FACE_APPLIED',
          },
        });
        expect(await result, isTrue);
        expect(controller.collection.selected, kTestFace1);
        expect(controller.collection.ordered, [kTestFace1, kTestFace2]);
        final calls = methods.length;
        expect(
          await controller.replaceResources(
            kTestFace1,
            archive,
            originalJson: 'stale',
            originalArchiveHash: hash,
            pair: kTestPair,
            epoch: kTestEpoch,
          ),
          isFalse,
        );
        expect(methods.length, calls);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'Native packages preserve resource bytes and opaque descriptors, while local layouts are rejected',
      tags: ['unit'],
      () {
        final bytes = nativeFaceArchiveZip(kTestFaceConfig);
        final decoded = NativeWatchFaceArchive.configuration(bytes);
        expect(decoded['customization']['color'], 'opaque-token');
        expect(
          decoded['complications']['bottom']['descriptor']['intent'],
          'opaque',
        );
        expect(
          () => NativeWatchFaceArchive.configuration(
            nativeFaceArchiveZip('{"bundle_id":"fake"}'),
          ),
          throwsFormatException,
        );
        expect(
          () => NativeWatchFaceArchive.configuration(
            nativeFaceArchiveZip(kTestFaceConfig, resource: '../escape'),
          ),
          throwsFormatException,
        );
        expect(
          () => NativeWatchFaceArchive.configuration(
            Uint8List(NativeWatchFaceArchive.maxBytes + 1),
          ),
          throwsFormatException,
        );
      },
    );

    test(
      'Malformed configuration projections never become editable observations',
      tags: ['unit'],
      () {
        final raw = nativeFaceReport(1000);
        final row = (raw['faceCollectionFaces'] as List).first as Map;
        row['configuration'] = Uint8List.fromList(
          utf8.encode(
            kTestFaceConfig.replaceAll(
              'com.apple.NativeFace',
              'another.bundle',
            ),
          ),
        );
        expect(NativeFaceCollection.fromBridge(raw).known, isFalse);
        final good = NativeFaceCollection.fromBridge(nativeFaceReport(1000));
        final copy = good.faces.first.configuration!;
        copy['customization']['color'] = 'changed';
        expect(
          good.faces.first.configuration!['customization']['color'],
          'opaque-token',
        );
      },
    );

    test(
      'Removal protects final face and confirms absence, retained selection and exact order from readback',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        final now = DateTime.now().millisecondsSinceEpoch;
        events.add({'type': 'connection', 'data': nativeFaceReport(now)});
        await flushMicrotasks();
        var calls = 0;
        mockBridgeChannel((call) async {
          calls++;
          expect(call.method, 'removeNativeFace');
          expect(call.arguments['faceId'], kTestFace1);
          return {'status': 'QUEUED', 'faceId': kTestFace1};
        });
        final result = controller.remove(kTestFace1);
        await flushMicrotasks();
        expect(controller.busy, isTrue);
        expect(await controller.select(kTestFace2), isFalse);
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(now + 1, selected: kTestFace2),
        });
        await flushMicrotasks();
        expect(controller.result, NativeFaceResult.waiting);
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            now + 2,
            selected: kTestFace2,
            order: [kTestFace2],
          ),
        });
        expect(await result, isTrue);
        expect(calls, 1);
        expect(await controller.remove(kTestFace2), isFalse);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'Reorder queue does not change order, and observation arriving before receipt can confirm later',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        final now = DateTime.now().millisecondsSinceEpoch;
        events.add({'type': 'connection', 'data': nativeFaceReport(now)});
        await flushMicrotasks();
        final receipt = Completer<Map<String, dynamic>>();
        mockBridgeChannel((call) {
          expect(call.method, 'reorderNativeFaces');
          return receipt.future;
        });
        final result = controller.reorder([kTestFace2, kTestFace1]);
        await flushMicrotasks();
        expect(controller.collection.ordered, [kTestFace1, kTestFace2]);
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(now + 1, order: [kTestFace2, kTestFace1]),
        });
        await flushMicrotasks();
        expect(controller.result, NativeFaceResult.waiting);
        receipt.complete({'status': 'QUEUED'});
        expect(await result, isTrue);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'Configuration edits retain unknown fields and require matching pair epoch original and fresh structural equality',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        final now = DateTime.now().millisecondsSinceEpoch;
        events.add({'type': 'connection', 'data': nativeFaceReport(now)});
        await flushMicrotasks();
        final changed = kTestFaceConfig.replaceAll('opaque-token', 'new-token');
        var calls = 0;
        mockBridgeChannel((call) async {
          calls++;
          expect(call.method, 'updateNativeFace');
          final value = jsonDecode(
            utf8.decode(call.arguments['configuration'] as Uint8List),
          );
          expect(
            value['complications']['bottom']['descriptor']['intent'],
            'opaque',
          );
          return {
            'status': 'QUEUED',
            'faceId': kTestFace1,
            'requestId': kTestFace1,
          };
        });
        expect(
          await controller.update(
            kTestFace1,
            changed,
            originalJson: kTestFaceConfig,
            pair: kTestFace2,
            epoch: kTestEpoch,
          ),
          isFalse,
        );
        expect(calls, 0);
        final result = controller.update(
          kTestFace1,
          changed,
          originalJson: kTestFaceConfig,
          pair: kTestPair,
          epoch: kTestEpoch,
        );
        await flushMicrotasks();
        events.add({'type': 'connection', 'data': nativeFaceReport(now + 1)});
        await flushMicrotasks();
        expect(controller.result, NativeFaceResult.waiting);
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(now + 2, json: changed),
        });
        await flushMicrotasks();
        expect(controller.result, NativeFaceResult.waiting);
        events.add({
          'type': 'operation',
          'data': {
            'requestId': kTestFace1,
            'epoch': kTestEpoch,
            'status': 'NATIVE_FACE_APPLIED',
          },
        });
        expect(await result, isTrue);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'Reconnect and late receipts cannot confirm a mutation or restart it',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        final now = DateTime.now().millisecondsSinceEpoch;
        events.add({'type': 'connection', 'data': nativeFaceReport(now)});
        await flushMicrotasks();
        final receipt = Completer<Map<String, dynamic>>();
        mockBridgeChannel((_) => receipt.future);
        final result = controller.select(kTestFace2);
        await flushMicrotasks();
        events.add({
          'type': 'connection',
          'data': {
            ...nativeFaceReport(now + 1, selected: kTestFace2),
            'faceCollectionEpoch': kTestFace1,
          },
        });
        await flushMicrotasks();
        expect(controller.result, NativeFaceResult.connectionChanged);
        receipt.complete({'status': 'QUEUED', 'faceId': kTestFace2});
        expect(await result, isFalse);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'Import requires correlated resource proof even when projected configuration and selection match',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        final now = DateTime.now().millisecondsSinceEpoch;
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(now, order: [kTestFace1]),
        });
        await flushMicrotasks();
        final bytes = nativeFaceArchiveZip(kTestFaceConfig);
        mockBridgeChannel((call) async {
          expect(call.method, 'addNativeFace');
          expect(call.arguments['archive'], orderedEquals(bytes));
          return {
            'status': 'QUEUED',
            'faceId': kTestFace2,
            'requestId': kTestFace2,
          };
        });
        final result = controller.import(bytes);
        await flushMicrotasks();
        events.add({'type': 'connection', 'data': nativeFaceReport(now + 1)});
        await flushMicrotasks();
        expect(controller.result, NativeFaceResult.waiting);
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(now + 2, selected: kTestFace2),
        });
        await flushMicrotasks();
        expect(controller.result, NativeFaceResult.waiting);
        for (final proof in [
          {
            'requestId': kTestFace2,
            'epoch': kTestEpoch,
            'status': 'APP_ACK_RECEIVED',
          },
          {
            'requestId': kTestFace1,
            'epoch': kTestEpoch,
            'status': 'NATIVE_FACE_APPLIED',
          },
          {
            'requestId': kTestFace2,
            'epoch': kTestFace1,
            'status': 'NATIVE_FACE_APPLIED',
          },
        ]) {
          events.add({'type': 'operation', 'data': proof});
        }
        await flushMicrotasks();
        expect(controller.result, NativeFaceResult.waiting);
        events.add({
          'type': 'operation',
          'data': {
            'requestId': kTestFace2,
            'epoch': kTestEpoch,
            'status': 'NATIVE_FACE_APPLIED',
          },
        });
        expect(await result, isTrue);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    testWidgets(
      'Timeout releases the writer and an unknown result never becomes success',
      tags: ['widget'],
      (tester) async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(DateTime.now().millisecondsSinceEpoch),
        });
        await tester.pump();
        mockBridgeChannel(
          (_) async => {'status': 'QUEUED', 'faceId': kTestFace2},
        );
        final result = controller.select(kTestFace2);
        await tester.pump();
        await tester.pump(const Duration(seconds: 271));
        expect(await result, isFalse);
        expect(controller.result, NativeFaceResult.unknown);
        expect(controller.busy, isFalse);
        controller.dispose();
        bridge.dispose();
        unawaited(events.close());
        await tester.pump();
      },
    );

    test(
      'Large imports use bounded contiguous chunks and cancel rejected transfers',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(DateTime.now().millisecondsSinceEpoch),
        });
        await flushMicrotasks();
        final source = Uint8List.fromList(
          List.generate(200000, (i) => i % 251),
        );
        final received = BytesBuilder();
        var fail = false, cancelled = 0, finishes = 0;
        mockBridgeChannel((call) async {
          final args = call.arguments;
          switch (call.method) {
            case 'beginNativeFaceImport':
              expect(args['pairId'], kTestPair);
              expect(args['epoch'], kTestEpoch);
              expect(args['total'], source.length);
              return {'status': 'UPLOADING', 'uploadId': kTestFace2};
            case 'appendNativeFaceImport':
              expect(args['offset'], received.length);
              final chunk = args['chunk'] as Uint8List;
              expect(chunk.length, lessThanOrEqualTo(65536));
              if (fail) return {'status': 'REJECTED'};
              received.add(chunk);
              return {'status': 'UPLOADING', 'offset': received.length};
            case 'finishNativeFaceImport':
              finishes++;
              expect(received.toBytes(), orderedEquals(source));
              return {
                'status': 'QUEUED',
                'faceId': kTestFace2,
                'requestId': kTestFace2,
              };
            case 'cancelNativeFaceImport':
              cancelled++;
              return {'status': 'CANCELLED'};
          }
          throw StateError('Unexpected method ${call.method}');
        });
        expect((await bridge.addNativeFace(source)).status, 'QUEUED');
        expect(finishes, 1);
        expect(cancelled, 0);
        received.clear();
        fail = true;
        expect((await bridge.addNativeFace(source)).status, 'REJECTED');
        expect(finishes, 1);
        expect(cancelled, 1);
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'Exports verify the complete hash and reject package changes between chunks',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(DateTime.now().millisecondsSinceEpoch),
        });
        await flushMicrotasks();
        final bytes = Uint8List.fromList(List.generate(150000, (i) => i % 239));
        final hash = sha256.convert(bytes).toString();
        var corrupt = false, change = false;
        mockBridgeChannel((call) async {
          expect(call.method, 'exportNativeFace');
          final offset = call.arguments['offset'] as int;
          if (offset > 0) expect(call.arguments['sha256'], hash);
          final end = (offset + 65536).clamp(0, bytes.length);
          final chunk = Uint8List.fromList(bytes.sublist(offset, end));
          if (corrupt && offset == 0) chunk[0] ^= 1;
          return {
            'status': 'EXPORTED',
            'offset': offset,
            'total': bytes.length,
            'archive': chunk,
            'sha256': change && offset > 0 ? '0' * 64 : hash,
          };
        });
        expect(
          await bridge.exportNativeFace(kTestFace1, kTestPair, kTestEpoch),
          orderedEquals(bytes),
        );
        corrupt = true;
        expect(
          await bridge.exportNativeFace(kTestFace1, kTestPair, kTestEpoch),
          isNull,
        );
        corrupt = false;
        change = true;
        expect(
          await bridge.exportNativeFace(kTestFace1, kTestPair, kTestEpoch),
          isNull,
        );
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'A correlated terminal failure ends waiting even when it arrives before the queue receipt',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(DateTime.now().millisecondsSinceEpoch),
        });
        await flushMicrotasks();
        final receipt = Completer<Map<String, dynamic>>();
        mockBridgeChannel((_) => receipt.future);
        final result = controller.select(kTestFace2);
        await flushMicrotasks();
        events.add({
          'type': 'operation',
          'data': {
            'requestId': kTestFace1,
            'epoch': kTestEpoch,
            'status': 'FAILED',
          },
        });
        events.add({
          'type': 'operation',
          'data': {
            'requestId': kTestFace2,
            'epoch': kTestEpoch,
            'status': 'UNKNOWN',
          },
        });
        await flushMicrotasks();
        expect(controller.busy, isTrue);
        receipt.complete({
          'status': 'QUEUED',
          'faceId': kTestFace2,
          'requestId': kTestFace2,
        });
        expect(await result, isFalse);
        expect(controller.result, NativeFaceResult.unknown);
        expect(controller.busy, isFalse);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'Refreshing a stale baseline cannot report a heavy mutation as applied if the Watch changed it',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        final now = DateTime.now().millisecondsSinceEpoch;
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(now - 250000),
        });
        await flushMicrotasks();
        var writes = 0;
        mockBridgeChannel((call) async {
          if (call.method == 'refreshFaceCollection') {
            events.add({
              'type': 'connection',
              'data': nativeFaceReport(now, selected: kTestFace2),
            });
            return {'status': 'QUEUED', 'requestId': kTestFace1};
          }
          writes++;
          return {'status': 'QUEUED', 'faceId': kTestFace2};
        });
        expect(await controller.duplicate(kTestFace1), false);
        expect(writes, 0);
        expect(controller.result, NativeFaceResult.conflict);
        expect(controller.lastOperationWasRefresh, false);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'Fast face select skips 4-minute full refresh and coalesces rapid taps cleanly',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        final now = DateTime.now().millisecondsSinceEpoch;
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            now - 300000,
            order: [kTestFace1, kTestFace2, kTestFace3],
            selected: kTestFace1,
          ),
        });
        await flushMicrotasks();
        final selectedCalls = <String>[];
        var refreshCalls = 0;
        mockBridgeChannel((call) async {
          if (call.method == 'refreshFaceCollection') {
            refreshCalls++;
            return {'status': 'QUEUED', 'requestId': kTestFace1};
          }
          if (call.method == 'setActiveFace') {
            final id = (call.arguments as Map)['faceId'] as String;
            selectedCalls.add(id);
            return {'status': 'QUEUED', 'requestId': id};
          }
          fail('Unexpected call: ${call.method}');
        });
        final firstSwitch = controller.select(kTestFace2);
        await flushMicrotasks();
        expect(refreshCalls, 0);
        expect(selectedCalls, [kTestFace2]);
        expect(controller.activeSelectedId, kTestFace2);
        // Rapid tap to third face while second is still in flight coalesces cleanly.
        final secondSwitch = controller.select(kTestFace3);
        expect(controller.activeSelectedId, kTestFace3);
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            now,
            order: [kTestFace1, kTestFace2, kTestFace3],
            selected: kTestFace2,
          ),
        });
        await flushMicrotasks();
        expect(await firstSwitch, isTrue);
        await flushMicrotasks();
        expect(selectedCalls, [kTestFace2, kTestFace3]);
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            now + 1,
            order: [kTestFace1, kTestFace2, kTestFace3],
            selected: kTestFace3,
          ),
        });
        expect(await secondSwitch, isTrue);
        expect(controller.collection.selected, kTestFace3);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'A refresh correlates its own terminal failure and releases the shared writer',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(DateTime.now().millisecondsSinceEpoch),
        });
        await flushMicrotasks();
        mockBridgeChannel(
          (_) async => {'status': 'QUEUED', 'requestId': kTestFace1},
        );
        final pending = controller.refresh();
        await flushMicrotasks();
        events.add({
          'type': 'operation',
          'data': {
            'epoch': kTestEpoch,
            'requestId': kTestFace1,
            'status': 'FAILED',
          },
        });
        expect(await pending, false);
        expect(controller.busy, false);
        expect(controller.lastOperationWasRefresh, true);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'A delayed complete refresh replaces the stale timeout status only in the same pair and epoch',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        final stamp = DateTime.now().millisecondsSinceEpoch;
        events.add({'type': 'connection', 'data': nativeFaceReport(stamp)});
        await flushMicrotasks();
        mockBridgeChannel(
          (_) async => {'status': 'QUEUED', 'requestId': kTestFace1},
        );
        final pending = controller.refresh();
        await flushMicrotasks();
        events.add({
          'type': 'operation',
          'data': {
            'epoch': kTestEpoch,
            'requestId': kTestFace1,
            'status': 'UNKNOWN',
          },
        });
        expect(await pending, false);
        events.add({
          'type': 'connection',
          'data': {
            ...nativeFaceReport(stamp + 1),
            'faceCollectionComplete': false,
          },
        });
        await flushMicrotasks();
        expect(controller.result, NativeFaceResult.unknown);
        events.add({'type': 'connection', 'data': nativeFaceReport(stamp + 2)});
        await flushMicrotasks();
        expect(controller.result, NativeFaceResult.applied);
        expect(controller.busy, false);
        expect(controller.lastOperationWasRefresh, true);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'Selecting a face on a 4-day-old baseline auto-refreshes first and switches even if Watch selection drifted',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        final now = DateTime.now().millisecondsSinceEpoch;
        const fourDaysMs = 4 * 24 * 60 * 60 * 1000;
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            now - fourDaysMs,
            order: [kTestFace1, kTestFace2, kTestFace3],
            selected: kTestFace1,
          ),
        });
        await flushMicrotasks();
        expect(controller.isStructuralBaselineStale, isTrue);
        expect(controller.isMutationBaselineStale, isTrue);

        final methods = <String>[];
        mockBridgeChannel((call) async {
          methods.add(call.method);
          if (call.method == 'refreshFaceCollection') {
            // Watch selection drifted to third since yesterday, but second is still present.
            events.add({
              'type': 'connection',
              'data': nativeFaceReport(
                now,
                order: [kTestFace1, kTestFace2, kTestFace3],
                selected: kTestFace3,
              ),
            });
            return {'status': 'QUEUED', 'requestId': kTestFace1};
          }
          if (call.method == 'setActiveFace') {
            expect((call.arguments as Map)['faceId'], kTestFace2);
            events.add({
              'type': 'connection',
              'data': nativeFaceReport(
                now + 1,
                order: [kTestFace1, kTestFace2, kTestFace3],
                selected: kTestFace2,
              ),
            });
            return {'status': 'QUEUED', 'requestId': kTestFace2};
          }
          fail('Unexpected call: ${call.method}');
        });

        final switchFuture = controller.select(kTestFace2);
        expect(controller.activeSelectedId, kTestFace2);
        expect(controller.isSelecting, isTrue);
        expect(await switchFuture, isTrue);
        expect(methods, ['refreshFaceCollection', 'setActiveFace']);
        expect(controller.result, NativeFaceResult.applied);
        expect(controller.collection.selected, kTestFace2);
        expect(controller.busy, isFalse);
        expect(controller.isSelecting, isFalse);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'Selecting a face on a 4-day-old baseline returns applied immediately if refreshed Watch already selected it',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        final now = DateTime.now().millisecondsSinceEpoch;
        const fourDaysMs = 4 * 24 * 60 * 60 * 1000;
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            now - fourDaysMs,
            order: [kTestFace1, kTestFace2],
            selected: kTestFace1,
          ),
        });
        await flushMicrotasks();

        final methods = <String>[];
        mockBridgeChannel((call) async {
          methods.add(call.method);
          if (call.method == 'refreshFaceCollection') {
            events.add({
              'type': 'connection',
              'data': nativeFaceReport(
                now,
                order: [kTestFace1, kTestFace2],
                selected: kTestFace2,
              ),
            });
            return {'status': 'QUEUED', 'requestId': kTestFace1};
          }
          fail('Unexpected call: ${call.method}');
        });

        expect(await controller.select(kTestFace2), isTrue);
        expect(methods, ['refreshFaceCollection']);
        expect(controller.result, NativeFaceResult.applied);
        expect(controller.lastOperationWasRefresh, isFalse);
        expect(controller.collection.selected, kTestFace2);
        expect(controller.busy, isFalse);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'Selecting a face on a 4-day-old baseline returns conflict if the target was removed on Watch',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        final now = DateTime.now().millisecondsSinceEpoch;
        const fourDaysMs = 4 * 24 * 60 * 60 * 1000;
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            now - fourDaysMs,
            order: [kTestFace1, kTestFace2],
            selected: kTestFace1,
          ),
        });
        await flushMicrotasks();

        final methods = <String>[];
        mockBridgeChannel((call) async {
          methods.add(call.method);
          if (call.method == 'refreshFaceCollection') {
            events.add({
              'type': 'connection',
              'data': nativeFaceReport(
                now,
                order: [kTestFace1],
                selected: kTestFace1,
              ),
            });
            return {'status': 'QUEUED', 'requestId': kTestFace1};
          }
          fail('Unexpected call: ${call.method}');
        });

        expect(await controller.select(kTestFace2), isFalse);
        expect(methods, ['refreshFaceCollection']);
        expect(controller.result, NativeFaceResult.conflict);
        expect(controller.lastOperationWasRefresh, isFalse);
        expect(controller.busy, isFalse);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'Rapid tap during stale-baseline select pre-refresh coalesces directly to the latest tapped face',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        final now = DateTime.now().millisecondsSinceEpoch;
        const fourDaysMs = 4 * 24 * 60 * 60 * 1000;
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            now - fourDaysMs,
            order: [kTestFace1, kTestFace2, kTestFace3],
            selected: kTestFace1,
          ),
        });
        await flushMicrotasks();

        final refreshReceipt = Completer<Map<String, dynamic>>();
        final selectedCalls = <String>[];
        mockBridgeChannel((call) async {
          if (call.method == 'refreshFaceCollection') {
            return refreshReceipt.future;
          }
          if (call.method == 'setActiveFace') {
            final id = (call.arguments as Map)['faceId'] as String;
            selectedCalls.add(id);
            return {'status': 'QUEUED', 'requestId': id};
          }
          fail('Unexpected call: ${call.method}');
        });

        final firstSwitch = controller.select(kTestFace2);
        await flushMicrotasks();
        expect(controller.busy, isTrue);
        expect(controller.isSelecting, isTrue);
        expect(controller.activeSelectedId, kTestFace2);

        // User taps third while pre-refresh is still in flight.
        final secondSwitch = controller.select(kTestFace3);
        expect(controller.activeSelectedId, kTestFace3);

        refreshReceipt.complete({'status': 'QUEUED', 'requestId': kTestFace1});
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            now,
            order: [kTestFace1, kTestFace2, kTestFace3],
            selected: kTestFace1,
          ),
        });
        await flushMicrotasks(2);

        expect(await firstSwitch, isTrue);
        expect(selectedCalls, [kTestFace3]);
        expect(controller.activeSelectedId, kTestFace3);
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            now + 1,
            order: [kTestFace1, kTestFace2, kTestFace3],
            selected: kTestFace3,
          ),
        });
        expect(await secondSwitch, isTrue);
        expect(controller.collection.selected, kTestFace3);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'Face select on a fresh (<23h) baseline sends setActiveFace directly with zero refreshes',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        final now = DateTime.now().millisecondsSinceEpoch;
        const twelveHoursMs = 12 * 60 * 60 * 1000;
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            now - twelveHoursMs,
            order: [kTestFace1, kTestFace2],
            selected: kTestFace1,
          ),
        });
        await flushMicrotasks();
        expect(controller.isStructuralBaselineStale, isFalse);
        expect(controller.isMutationBaselineStale, isTrue);

        final methods = <String>[];
        mockBridgeChannel((call) async {
          methods.add(call.method);
          if (call.method == 'setActiveFace') {
            events.add({
              'type': 'connection',
              'data': nativeFaceReport(
                now,
                order: [kTestFace1, kTestFace2],
                selected: kTestFace2,
              ),
            });
            return {'status': 'QUEUED', 'requestId': kTestFace2};
          }
          fail('Unexpected call: ${call.method}');
        });

        expect(await controller.select(kTestFace2), isTrue);
        expect(methods, ['setActiveFace']);
        expect(controller.collection.selected, kTestFace2);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'Remove and reorder on a >24h baseline auto-refresh first and still guard against changed order',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        final now = DateTime.now().millisecondsSinceEpoch;
        const fourDaysMs = 4 * 24 * 60 * 60 * 1000;

        // 1. Reorder succeeds after auto-refresh when Watch order is unchanged.
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            now - fourDaysMs,
            order: [kTestFace1, kTestFace2],
            selected: kTestFace1,
          ),
        });
        await flushMicrotasks();
        final methods = <String>[];
        mockBridgeChannel((call) async {
          methods.add(call.method);
          if (call.method == 'refreshFaceCollection') {
            events.add({
              'type': 'connection',
              'data': nativeFaceReport(
                now,
                order: [kTestFace1, kTestFace2],
                selected: kTestFace1,
              ),
            });
            return {'status': 'QUEUED', 'requestId': kTestFace1};
          }
          if (call.method == 'reorderNativeFaces') {
            events.add({
              'type': 'connection',
              'data': nativeFaceReport(
                now + 1,
                order: [kTestFace2, kTestFace1],
                selected: kTestFace1,
              ),
            });
            return {'status': 'QUEUED', 'requestId': kTestFace2};
          }
          if (call.method == 'removeNativeFace') {
            events.add({
              'type': 'connection',
              'data': nativeFaceReport(
                now + 3,
                order: [kTestFace1],
                selected: kTestFace1,
              ),
            });
            return {'status': 'QUEUED', 'requestId': kTestFace2};
          }
          fail('Unexpected call: ${call.method}');
        });

        expect(await controller.reorder([kTestFace2, kTestFace1]), isTrue);
        expect(methods, ['refreshFaceCollection', 'reorderNativeFaces']);

        // 2. Remove succeeds after auto-refresh when Watch order is unchanged (even if selection changed).
        methods.clear();
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            now - fourDaysMs,
            order: [kTestFace2, kTestFace1],
            selected: kTestFace2,
          ),
        });
        await flushMicrotasks();
        mockBridgeChannel((call) async {
          methods.add(call.method);
          if (call.method == 'refreshFaceCollection') {
            events.add({
              'type': 'connection',
              'data': nativeFaceReport(
                now + 2,
                order: [kTestFace2, kTestFace1],
                selected: kTestFace1,
              ),
            });
            return {'status': 'QUEUED', 'requestId': kTestFace1};
          }
          if (call.method == 'removeNativeFace') {
            expect((call.arguments as Map)['faceId'], kTestFace2);
            events.add({
              'type': 'connection',
              'data': nativeFaceReport(
                now + 3,
                order: [kTestFace1],
                selected: kTestFace1,
              ),
            });
            return {'status': 'QUEUED', 'requestId': kTestFace2};
          }
          fail('Unexpected call: ${call.method}');
        });

        expect(await controller.remove(kTestFace2), isTrue);
        expect(methods, ['refreshFaceCollection', 'removeNativeFace']);

        // 3. Remove returns conflict without mutating if Watch order changed since stale snapshot.
        methods.clear();
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            now - fourDaysMs,
            order: [kTestFace1, kTestFace2],
            selected: kTestFace1,
          ),
        });
        await flushMicrotasks();
        mockBridgeChannel((call) async {
          methods.add(call.method);
          if (call.method == 'refreshFaceCollection') {
            events.add({
              'type': 'connection',
              'data': nativeFaceReport(
                now + 4,
                order: [kTestFace1, kTestFace2, kTestFace3],
                selected: kTestFace1,
              ),
            });
            return {'status': 'QUEUED', 'requestId': kTestFace1};
          }
          fail(
            'Mutation must not run after conflicting order refresh: ${call.method}',
          );
        });

        expect(await controller.remove(kTestFace2), isFalse);
        expect(methods, ['refreshFaceCollection']);
        expect(controller.result, NativeFaceResult.conflict);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'Failed stale pre-refresh continuation does not clobber a new select started from listener',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final now = DateTime.now().millisecondsSinceEpoch;
        const fourDaysMs = 4 * 24 * 60 * 60 * 1000;
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            now - fourDaysMs,
            order: [kTestFace1, kTestFace2, kTestFace3],
            selected: kTestFace1,
          ),
        });
        await flushMicrotasks();
        final controller = NativeFaceController(bridge);

        var refreshCount = 0;
        final secondRefreshReceipt = Completer<Map<String, dynamic>>();
        mockBridgeChannel((call) async {
          if (call.method == 'refreshFaceCollection') {
            refreshCount++;
            if (refreshCount == 1) {
              return {'status': 'REJECTED'};
            }
            return secondRefreshReceipt.future;
          }
          if (call.method == 'setActiveFace') {
            final target = (call.arguments as Map)['faceId'] as String;
            events.add({
              'type': 'connection',
              'data': nativeFaceReport(
                now + 20,
                order: [kTestFace1, kTestFace2, kTestFace3],
                selected: target,
              ),
            });
            return {'status': 'QUEUED', 'requestId': kTestFace3};
          }
          fail('Unexpected method: ${call.method}');
        });

        Future<bool>? retryFuture;
        controller.addListener(() {
          if (retryFuture == null &&
              controller.result == NativeFaceResult.rejected &&
              !controller.busy) {
            retryFuture = controller.select(kTestFace3);
          }
        });

        final firstAttempt = await controller.select(kTestFace2);
        expect(firstAttempt, isFalse);
        expect(retryFuture, isNotNull);
        // Let any stale continuation microtasks drain; the live retry must stay intact.
        await flushMicrotasks();
        expect(controller.busy, isTrue);
        expect(controller.isSelecting, isTrue);
        expect(controller.activeSelectedId, kTestFace3);

        secondRefreshReceipt.complete({
          'status': 'QUEUED',
          'requestId': kTestFace1,
        });
        await flushMicrotasks();
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            now + 10,
            order: [kTestFace1, kTestFace2, kTestFace3],
            selected: kTestFace1,
          ),
        });

        expect(await retryFuture!, isTrue);
        expect(controller.collection.selected, kTestFace3);
        expect(controller.result, NativeFaceResult.applied);
        expect(controller.isSelecting, isFalse);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'Disposing controller mid-stale-pre-refresh completes select and queued select cleanly',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final now = DateTime.now().millisecondsSinceEpoch;
        const fourDaysMs = 4 * 24 * 60 * 60 * 1000;
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            now - fourDaysMs,
            order: [kTestFace1, kTestFace2, kTestFace3],
            selected: kTestFace1,
          ),
        });
        await flushMicrotasks();
        final controller = NativeFaceController(bridge);

        final pendingRefresh = Completer<Map<String, dynamic>>();
        mockBridgeChannel((call) {
          if (call.method == 'refreshFaceCollection') {
            return pendingRefresh.future;
          }
          fail('Unexpected method after dispose: ${call.method}');
        });

        final firstSelect = controller.select(kTestFace2);
        final queuedSelect = controller.select(kTestFace3);
        await flushMicrotasks();
        expect(controller.busy, isTrue);
        expect(controller.isSelecting, isTrue);

        controller.dispose();
        expect(await firstSelect, isFalse);
        expect(await queuedSelect, isFalse);
        pendingRefresh.complete({'status': 'QUEUED', 'requestId': kTestFace1});
        await flushMicrotasks();

        bridge.dispose();
        await events.close();
      },
    );

    test(
      'Stale pre-refresh success followed by Phase 2 setActiveFace rejection clears selecting state',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final now = DateTime.now().millisecondsSinceEpoch;
        const fourDaysMs = 4 * 24 * 60 * 60 * 1000;
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            now - fourDaysMs,
            order: [kTestFace1, kTestFace2],
            selected: kTestFace1,
          ),
        });
        await flushMicrotasks();
        final controller = NativeFaceController(bridge);

        final methods = <String>[];
        mockBridgeChannel((call) async {
          methods.add(call.method);
          if (call.method == 'refreshFaceCollection') {
            events.add({
              'type': 'connection',
              'data': nativeFaceReport(
                now,
                order: [kTestFace1, kTestFace2],
                selected: kTestFace1,
              ),
            });
            return {'status': 'QUEUED', 'requestId': kTestFace1};
          }
          if (call.method == 'setActiveFace') {
            return {'status': 'REJECTED'};
          }
          fail('Unexpected method: ${call.method}');
        });

        expect(await controller.select(kTestFace2), isFalse);
        expect(methods, ['refreshFaceCollection', 'setActiveFace']);
        expect(controller.busy, isFalse);
        expect(controller.isSelecting, isFalse);
        expect(controller.activeSelectedId, kTestFace1);
        expect(controller.result, NativeFaceResult.rejected);
        controller.dispose();
        bridge.dispose();
        await events.close();
      },
    );

    testWidgets(
      'MyWatchTab pull-to-refresh refreshes a stale complete face collection',
      tags: ['widget'],
      (tester) async {
        SharedPreferences.setMockInitialValues({});
        final transport = FakeBridgeTransport(
          defaultResponse: const {'status': 'QUEUED', 'requestId': kTestFace1},
        );
        final bridge = WatchBridgeService(transport: transport);
        final storage = SettingsStorage(await SharedPreferences.getInstance());
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        final connection = WatchConnectionProvider(bridge: bridge);
        final now = DateTime.now().millisecondsSinceEpoch;
        const fourDaysMs = 4 * 24 * 60 * 60 * 1000;

        transport.publishConnection({
          ...nativeFaceReport(now - fourDaysMs),
          'bridgeAvailable': true,
          'hasPair': true,
          'pairId': kTestPair,
          'features': {'telemetry': true, 'nativeFaces': true},
        });
        await tester.pumpWidget(
          MultiProvider(
            providers: [
              ChangeNotifierProvider<WatchProvider>.value(value: provider),
              ChangeNotifierProvider<WatchConnectionProvider>.value(
                value: connection,
              ),
            ],
            child: const CupertinoApp(home: MyWatchTab()),
          ),
        );
        await tester.pump();
        await tester.pump();
        expect(provider.nativeFaces.collection.complete, isTrue);
        expect(provider.nativeFaces.isMutationBaselineStale, isTrue);
        expect(provider.device.isConnected, isTrue);
        expect(connection.state.features.telemetry, isTrue);

        final refreshControl = tester.widget<CupertinoSliverRefreshControl>(
          find.byType(CupertinoSliverRefreshControl, skipOffstage: false),
        );
        final refreshDone = refreshControl.onRefresh!();
        await tester.pump();
        expect(
          transport.invokedMethods.contains('refreshFaceCollection'),
          isTrue,
        );
        transport.publishConnection({
          ...nativeFaceReport(now),
          'bridgeAvailable': true,
          'hasPair': true,
          'pairId': kTestPair,
          'features': {'telemetry': true, 'nativeFaces': true},
        });
        await tester.pump();
        await refreshDone;

        await tester.pumpWidget(const SizedBox());
        await tester.pump();
        connection.dispose();
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    testWidgets(
      'NativeFaceCollectionPanel uses inline spinner during quick select and semantic colors for errors',
      tags: ['widget'],
      (tester) async {
        final receipt = Completer<Map<String, dynamic>>();
        final transport = FakeBridgeTransport(
          onInvoke: (method, _) => receipt.future,
        );
        final bridge = WatchBridgeService(transport: transport);
        final controller = NativeFaceController(bridge);
        final now = DateTime.now().millisecondsSinceEpoch;
        transport.publishConnection(nativeFaceReport(now));
        await tester.pump();

        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: NativeFaceCollectionPanel(controller: controller),
            ),
          ),
        );
        await tester.pump();

        final selectFuture = controller.select(kTestFace2);
        await tester.pump();
        // Exactly one inline CupertinoActivityIndicator(radius: 7) inside the active card footer.
        final indicators = tester
            .widgetList<CupertinoActivityIndicator>(
              find.byType(CupertinoActivityIndicator),
            )
            .toList();
        expect(indicators, hasLength(1));
        expect(indicators.single.radius, 7);

        // Rejected result highlights status text in systemRed.
        receipt.complete({'status': 'REJECTED'});
        await tester.pump();
        expect(await selectFuture, isFalse);
        await tester.pump();
        final rejectedText = tester.widget<Text>(
          find.textContaining('Changes were not sent'),
        );
        expect(rejectedText.style?.color, IosColors.systemRed);

        // Unknown result highlights status text in systemOrange.
        transport.onInvoke = (_, _) async => {'status': 'UNKNOWN'};
        final unknownFuture = controller.select(kTestFace2);
        await tester.pump();
        expect(await unknownFuture, isFalse);
        await tester.pump();
        final unknownText = tester.widget<Text>(
          find.textContaining('The result is not confirmed'),
        );
        expect(unknownText.style?.color, IosColors.systemOrange);

        await tester.pumpWidget(const SizedBox());
        await tester.pump();
        controller.dispose();
        bridge.dispose();
        await transport.close();
      },
    );
  });
}
