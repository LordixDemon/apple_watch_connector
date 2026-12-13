import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';
import 'package:archive/archive.dart';
import 'package:crypto/crypto.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/controllers/native_face_controller.dart';
import 'package:apple_watch_companion/models/native_face_collection.dart';
import 'package:apple_watch_companion/models/watch_face.dart';
import 'package:apple_watch_companion/providers/watch_connection_provider.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/my_watch_tab.dart';
import 'package:apple_watch_companion/services/bridge_transport.dart';
import 'package:apple_watch_companion/services/native_watch_face_archive.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/services/watch_face_api_service.dart';
import 'package:apple_watch_companion/theme/ios_colors.dart';
import 'package:apple_watch_companion/widgets/native_face_collection_panel.dart';

const pair = '11111111-2222-3333-4444-555555555555';
const epoch = 'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee';
const first = '11111111-1111-1111-1111-111111111111';
const second = '22222222-2222-2222-2222-222222222222';
const config =
    '{"bundle id":"com.apple.NativeFace","customization":{"color":"opaque-token"},"complications":{"bottom":{"descriptor":{"intent":"opaque"}}}}';
Map<String, dynamic> report(
  int time, {
  List<String> order = const [first, second],
  String selected = first,
  String json = config,
}) => {
  'connected': true,
  'faceCollectionKnown': true,
  'faceCollectionPair': pair,
  'faceCollectionEpoch': epoch,
  'faceCollectionObservedAt': time,
  'faceCollectionComplete': true,
  'faceCollectionOrderKnown': true,
  'faceCollectionSelectionKnown': true,
  'activeFaceId': selected,
  'faceCollectionOrder': order,
  'faceCollectionFaces': [
    for (final id in order)
      {
        'id': id,
        'bundle': 'com.apple.NativeFace',
        'configurationBytes': utf8.encode(json).length,
        'configuration': Uint8List.fromList(utf8.encode(json)),
        'archiveAvailable': true,
      },
  ],
};
Uint8List zip(String json, {String resource = 'Resources/photo.jpg'}) {
  final content = utf8.encode(json);
  final value = Archive()
    ..addFile(ArchiveFile('face.json', content.length, content))
    ..addFile(ArchiveFile(resource, 4, [0, 1, 2, 3]));
  return Uint8List.fromList(ZipEncoder().encode(value)!);
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('dev.applewatchandroid.companion/bridge');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  test(
    'Only correlated native readback proof can confirm Watch-normalized intent bytes',
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final stamp = DateTime.now().millisecondsSinceEpoch;
      events.add({
        'type': 'connection',
        'data': report(stamp, order: [first]),
      });
      await Future<void>.delayed(Duration.zero);
      final controller = NativeFaceController(bridge);
      messenger.setMockMethodCallHandler(
        channel,
        (_) async => {
          'status': 'QUEUED',
          'faceId': second,
          'requestId': second,
        },
      );
      final result = controller.duplicate(first);
      await Future<void>.delayed(Duration.zero);
      for (final status in ['APP_ACK_RECEIVED', 'APP_RESPONSE_RECEIVED']) {
        events.add({
          'type': 'operation',
          'data': {'requestId': second, 'epoch': epoch, 'status': status},
        });
      }
      events.add({
        'type': 'connection',
        'data': report(
          stamp + 1,
          order: [first, second],
          selected: second,
          json: config.replaceFirst(
            '"intent":"opaque"',
            '"intent":"rearchived"',
          ),
        ),
      });
      await Future<void>.delayed(Duration.zero);
      expect(controller.busy, isTrue);
      events.add({
        'type': 'operation',
        'data': {
          'requestId': first,
          'epoch': epoch,
          'status': 'NATIVE_FACE_APPLIED',
        },
      });
      await Future<void>.delayed(Duration.zero);
      expect(controller.busy, isTrue);
      events.add({
        'type': 'operation',
        'data': {
          'requestId': second,
          'epoch': epoch,
          'status': 'NATIVE_FACE_APPLIED',
        },
      });
      expect(await result, isTrue);
      controller.dispose();
      bridge.dispose();
      await events.close();
    },
  );
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));
  test(
    'In-place resources stage the existing UUID and original hash and require native resource proof',
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final now = DateTime.now().millisecondsSinceEpoch;
      events.add({'type': 'connection', 'data': report(now)});
      await Future<void>.delayed(Duration.zero);
      final controller = NativeFaceController(bridge);
      final archive = zip(config), hash = sha256.convert(archive).toString();
      final uploaded = BytesBuilder();
      final methods = <String>[];
      messenger.setMockMethodCallHandler(channel, (call) async {
        methods.add(call.method);
        final args = call.arguments as Map;
        switch (call.method) {
          case 'beginNativeFaceImport':
            expect(args['faceId'], first);
            expect(args['baselineHash'], hash);
            return {'status': 'UPLOADING', 'uploadId': second, 'offset': 0};
          case 'appendNativeFaceImport':
            expect(args['offset'], uploaded.length);
            uploaded.add(args['chunk'] as Uint8List);
            return {'status': 'UPLOADING', 'offset': uploaded.length};
          case 'finishNativeFaceImport':
            return {'status': 'QUEUED', 'faceId': first, 'requestId': second};
          default:
            fail('Unexpected mutation: ${call.method}');
        }
      });
      final result = controller.replaceResources(
        first,
        archive,
        originalJson: config,
        originalArchiveHash: hash,
        pair: pair,
        epoch: epoch,
      );
      await Future<void>.delayed(Duration.zero);
      expect(methods, [
        'beginNativeFaceImport',
        'appendNativeFaceImport',
        'finishNativeFaceImport',
      ]);
      expect(uploaded.takeBytes(), archive);
      events.add({'type': 'connection', 'data': report(now + 1)});
      events.add({
        'type': 'operation',
        'data': {
          'requestId': second,
          'epoch': epoch,
          'status': 'APP_ACK_RECEIVED',
        },
      });
      await Future<void>.delayed(Duration.zero);
      expect(controller.busy, isTrue);
      events.add({
        'type': 'operation',
        'data': {
          'requestId': second,
          'epoch': first,
          'status': 'NATIVE_FACE_APPLIED',
        },
      });
      await Future<void>.delayed(Duration.zero);
      expect(controller.busy, isTrue);
      events.add({
        'type': 'operation',
        'data': {
          'requestId': second,
          'epoch': epoch,
          'status': 'NATIVE_FACE_APPLIED',
        },
      });
      expect(await result, isTrue);
      expect(controller.collection.selected, first);
      expect(controller.collection.ordered, [first, second]);
      final calls = methods.length;
      expect(
        await controller.replaceResources(
          first,
          archive,
          originalJson: 'stale',
          originalArchiveHash: hash,
          pair: pair,
          epoch: epoch,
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
    () {
      final bytes = zip(config);
      final decoded = NativeWatchFaceArchive.configuration(bytes);
      expect(decoded['customization']['color'], 'opaque-token');
      expect(
        decoded['complications']['bottom']['descriptor']['intent'],
        'opaque',
      );
      expect(
        () => NativeWatchFaceArchive.configuration(zip('{"bundle_id":"fake"}')),
        throwsFormatException,
      );
      expect(
        () => NativeWatchFaceArchive.configuration(
          zip(config, resource: '../escape'),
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
    () {
      final raw = report(1000);
      final row = (raw['faceCollectionFaces'] as List).first as Map;
      row['configuration'] = Uint8List.fromList(
        utf8.encode(
          config.replaceAll('com.apple.NativeFace', 'another.bundle'),
        ),
      );
      expect(NativeFaceCollection.fromBridge(raw).known, isFalse);
      final good = NativeFaceCollection.fromBridge(report(1000));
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
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final controller = NativeFaceController(bridge);
      final now = DateTime.now().millisecondsSinceEpoch;
      events.add({'type': 'connection', 'data': report(now)});
      await Future<void>.delayed(Duration.zero);
      var calls = 0;
      messenger.setMockMethodCallHandler(channel, (call) async {
        calls++;
        expect(call.method, 'removeNativeFace');
        expect(call.arguments['faceId'], first);
        return {'status': 'QUEUED', 'faceId': first};
      });
      final result = controller.remove(first);
      await Future<void>.delayed(Duration.zero);
      expect(controller.busy, isTrue);
      expect(await controller.select(second), isFalse);
      events.add({
        'type': 'connection',
        'data': report(now + 1, selected: second),
      });
      await Future<void>.delayed(Duration.zero);
      expect(controller.result, NativeFaceResult.waiting);
      events.add({
        'type': 'connection',
        'data': report(now + 2, selected: second, order: [second]),
      });
      expect(await result, isTrue);
      expect(calls, 1);
      expect(await controller.remove(second), isFalse);
      controller.dispose();
      bridge.dispose();
      await events.close();
    },
  );
  test(
    'Reorder queue does not change order, and observation arriving before receipt can confirm later',
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final controller = NativeFaceController(bridge);
      final now = DateTime.now().millisecondsSinceEpoch;
      events.add({'type': 'connection', 'data': report(now)});
      await Future<void>.delayed(Duration.zero);
      final receipt = Completer<Map<String, dynamic>>();
      messenger.setMockMethodCallHandler(channel, (call) {
        expect(call.method, 'reorderNativeFaces');
        return receipt.future;
      });
      final result = controller.reorder([second, first]);
      await Future<void>.delayed(Duration.zero);
      expect(controller.collection.ordered, [first, second]);
      events.add({
        'type': 'connection',
        'data': report(now + 1, order: [second, first]),
      });
      await Future<void>.delayed(Duration.zero);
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
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final controller = NativeFaceController(bridge);
      final now = DateTime.now().millisecondsSinceEpoch;
      events.add({'type': 'connection', 'data': report(now)});
      await Future<void>.delayed(Duration.zero);
      final changed = config.replaceAll('opaque-token', 'new-token');
      var calls = 0;
      messenger.setMockMethodCallHandler(channel, (call) async {
        calls++;
        expect(call.method, 'updateNativeFace');
        final value = jsonDecode(
          utf8.decode(call.arguments['configuration'] as Uint8List),
        );
        expect(
          value['complications']['bottom']['descriptor']['intent'],
          'opaque',
        );
        return {'status': 'QUEUED', 'faceId': first, 'requestId': first};
      });
      expect(
        await controller.update(
          first,
          changed,
          originalJson: config,
          pair: second,
          epoch: epoch,
        ),
        isFalse,
      );
      expect(calls, 0);
      final result = controller.update(
        first,
        changed,
        originalJson: config,
        pair: pair,
        epoch: epoch,
      );
      await Future<void>.delayed(Duration.zero);
      events.add({'type': 'connection', 'data': report(now + 1)});
      await Future<void>.delayed(Duration.zero);
      expect(controller.result, NativeFaceResult.waiting);
      events.add({
        'type': 'connection',
        'data': report(now + 2, json: changed),
      });
      await Future<void>.delayed(Duration.zero);
      expect(controller.result, NativeFaceResult.waiting);
      events.add({
        'type': 'operation',
        'data': {
          'requestId': first,
          'epoch': epoch,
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
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final controller = NativeFaceController(bridge);
      final now = DateTime.now().millisecondsSinceEpoch;
      events.add({'type': 'connection', 'data': report(now)});
      await Future<void>.delayed(Duration.zero);
      final receipt = Completer<Map<String, dynamic>>();
      messenger.setMockMethodCallHandler(channel, (_) => receipt.future);
      final result = controller.select(second);
      await Future<void>.delayed(Duration.zero);
      events.add({
        'type': 'connection',
        'data': {
          ...report(now + 1, selected: second),
          'faceCollectionEpoch': first,
        },
      });
      await Future<void>.delayed(Duration.zero);
      expect(controller.result, NativeFaceResult.connectionChanged);
      receipt.complete({'status': 'QUEUED', 'faceId': second});
      expect(await result, isFalse);
      controller.dispose();
      bridge.dispose();
      await events.close();
    },
  );
  test(
    'Import requires correlated resource proof even when projected configuration and selection match',
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final controller = NativeFaceController(bridge);
      final now = DateTime.now().millisecondsSinceEpoch;
      events.add({
        'type': 'connection',
        'data': report(now, order: [first]),
      });
      await Future<void>.delayed(Duration.zero);
      final bytes = zip(config);
      messenger.setMockMethodCallHandler(channel, (call) async {
        expect(call.method, 'addNativeFace');
        expect(call.arguments['archive'], orderedEquals(bytes));
        return {'status': 'QUEUED', 'faceId': second, 'requestId': second};
      });
      final result = controller.import(bytes);
      await Future<void>.delayed(Duration.zero);
      events.add({'type': 'connection', 'data': report(now + 1)});
      await Future<void>.delayed(Duration.zero);
      expect(controller.result, NativeFaceResult.waiting);
      events.add({
        'type': 'connection',
        'data': report(now + 2, selected: second),
      });
      await Future<void>.delayed(Duration.zero);
      expect(controller.result, NativeFaceResult.waiting);
      for (final proof in [
        {'requestId': second, 'epoch': epoch, 'status': 'APP_ACK_RECEIVED'},
        {'requestId': first, 'epoch': epoch, 'status': 'NATIVE_FACE_APPLIED'},
        {'requestId': second, 'epoch': first, 'status': 'NATIVE_FACE_APPLIED'},
      ]) {
        events.add({'type': 'operation', 'data': proof});
      }
      await Future<void>.delayed(Duration.zero);
      expect(controller.result, NativeFaceResult.waiting);
      events.add({
        'type': 'operation',
        'data': {
          'requestId': second,
          'epoch': epoch,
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
    (tester) async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final controller = NativeFaceController(bridge);
      events.add({
        'type': 'connection',
        'data': report(DateTime.now().millisecondsSinceEpoch),
      });
      await tester.pump();
      messenger.setMockMethodCallHandler(
        channel,
        (_) async => {'status': 'QUEUED', 'faceId': second},
      );
      final result = controller.select(second);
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
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      events.add({
        'type': 'connection',
        'data': report(DateTime.now().millisecondsSinceEpoch),
      });
      await Future<void>.delayed(Duration.zero);
      final source = Uint8List.fromList(List.generate(200000, (i) => i % 251));
      final received = BytesBuilder();
      var fail = false, cancelled = 0, finishes = 0;
      messenger.setMockMethodCallHandler(channel, (call) async {
        final args = call.arguments;
        switch (call.method) {
          case 'beginNativeFaceImport':
            expect(args['pairId'], pair);
            expect(args['epoch'], epoch);
            expect(args['total'], source.length);
            return {'status': 'UPLOADING', 'uploadId': second};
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
            return {'status': 'QUEUED', 'faceId': second, 'requestId': second};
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
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      events.add({
        'type': 'connection',
        'data': report(DateTime.now().millisecondsSinceEpoch),
      });
      await Future<void>.delayed(Duration.zero);
      final bytes = Uint8List.fromList(List.generate(150000, (i) => i % 239));
      final hash = sha256.convert(bytes).toString();
      var corrupt = false, change = false;
      messenger.setMockMethodCallHandler(channel, (call) async {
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
        await bridge.exportNativeFace(first, pair, epoch),
        orderedEquals(bytes),
      );
      corrupt = true;
      expect(await bridge.exportNativeFace(first, pair, epoch), isNull);
      corrupt = false;
      change = true;
      expect(await bridge.exportNativeFace(first, pair, epoch), isNull);
      bridge.dispose();
      await events.close();
    },
  );

  test(
    'A correlated terminal failure ends waiting even when it arrives before the queue receipt',
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final controller = NativeFaceController(bridge);
      events.add({
        'type': 'connection',
        'data': report(DateTime.now().millisecondsSinceEpoch),
      });
      await Future<void>.delayed(Duration.zero);
      final receipt = Completer<Map<String, dynamic>>();
      messenger.setMockMethodCallHandler(channel, (_) => receipt.future);
      final result = controller.select(second);
      await Future<void>.delayed(Duration.zero);
      events.add({
        'type': 'operation',
        'data': {'requestId': first, 'epoch': epoch, 'status': 'FAILED'},
      });
      events.add({
        'type': 'operation',
        'data': {'requestId': second, 'epoch': epoch, 'status': 'UNKNOWN'},
      });
      await Future<void>.delayed(Duration.zero);
      expect(controller.busy, isTrue);
      receipt.complete({
        'status': 'QUEUED',
        'faceId': second,
        'requestId': second,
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
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final controller = NativeFaceController(bridge);
      final now = DateTime.now().millisecondsSinceEpoch;
      events.add({'type': 'connection', 'data': report(now - 250000)});
      await Future<void>.delayed(Duration.zero);
      var writes = 0;
      messenger.setMockMethodCallHandler(channel, (call) async {
        if (call.method == 'refreshFaceCollection') {
          events.add({
            'type': 'connection',
            'data': report(now, selected: second),
          });
          return {'status': 'QUEUED', 'requestId': first};
        }
        writes++;
        return {'status': 'QUEUED', 'faceId': second};
      });
      expect(await controller.duplicate(first), false);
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
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final controller = NativeFaceController(bridge);
      final now = DateTime.now().millisecondsSinceEpoch;
      const third = '33333333-3333-3333-3333-333333333333';
      events.add({
        'type': 'connection',
        'data': report(
          now - 300000,
          order: [first, second, third],
          selected: first,
        ),
      });
      await Future<void>.delayed(Duration.zero);
      final selectedCalls = <String>[];
      var refreshCalls = 0;
      messenger.setMockMethodCallHandler(channel, (call) async {
        if (call.method == 'refreshFaceCollection') {
          refreshCalls++;
          return {'status': 'QUEUED', 'requestId': first};
        }
        if (call.method == 'setActiveFace') {
          final id = (call.arguments as Map)['faceId'] as String;
          selectedCalls.add(id);
          return {'status': 'QUEUED', 'requestId': id};
        }
        fail('Unexpected call: ${call.method}');
      });
      final firstSwitch = controller.select(second);
      await Future<void>.delayed(Duration.zero);
      expect(refreshCalls, 0);
      expect(selectedCalls, [second]);
      expect(controller.activeSelectedId, second);
      // Rapid tap to third face while second is still in flight coalesces cleanly.
      final secondSwitch = controller.select(third);
      expect(controller.activeSelectedId, third);
      events.add({
        'type': 'connection',
        'data': report(now, order: [first, second, third], selected: second),
      });
      await Future<void>.delayed(Duration.zero);
      expect(await firstSwitch, isTrue);
      await Future<void>.delayed(Duration.zero);
      expect(selectedCalls, [second, third]);
      events.add({
        'type': 'connection',
        'data': report(now + 1, order: [first, second, third], selected: third),
      });
      expect(await secondSwitch, isTrue);
      expect(controller.collection.selected, third);
      controller.dispose();
      bridge.dispose();
      await events.close();
    },
  );
  test(
    'A refresh correlates its own terminal failure and releases the shared writer',
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final controller = NativeFaceController(bridge);
      events.add({
        'type': 'connection',
        'data': report(DateTime.now().millisecondsSinceEpoch),
      });
      await Future<void>.delayed(Duration.zero);
      messenger.setMockMethodCallHandler(
        channel,
        (_) async => {'status': 'QUEUED', 'requestId': first},
      );
      final pending = controller.refresh();
      await Future<void>.delayed(Duration.zero);
      events.add({
        'type': 'operation',
        'data': {'epoch': epoch, 'requestId': first, 'status': 'FAILED'},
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
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final controller = NativeFaceController(bridge);
      final stamp = DateTime.now().millisecondsSinceEpoch;
      events.add({'type': 'connection', 'data': report(stamp)});
      await Future<void>.delayed(Duration.zero);
      messenger.setMockMethodCallHandler(
        channel,
        (_) async => {'status': 'QUEUED', 'requestId': first},
      );
      final pending = controller.refresh();
      await Future<void>.delayed(Duration.zero);
      events.add({
        'type': 'operation',
        'data': {'epoch': epoch, 'requestId': first, 'status': 'UNKNOWN'},
      });
      expect(await pending, false);
      events.add({
        'type': 'connection',
        'data': {...report(stamp + 1), 'faceCollectionComplete': false},
      });
      await Future<void>.delayed(Duration.zero);
      expect(controller.result, NativeFaceResult.unknown);
      events.add({'type': 'connection', 'data': report(stamp + 2)});
      await Future<void>.delayed(Duration.zero);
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
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final controller = NativeFaceController(bridge);
      final now = DateTime.now().millisecondsSinceEpoch;
      const fourDaysMs = 4 * 24 * 60 * 60 * 1000;
      const third = '33333333-3333-3333-3333-333333333333';
      events.add({
        'type': 'connection',
        'data': report(
          now - fourDaysMs,
          order: [first, second, third],
          selected: first,
        ),
      });
      await Future<void>.delayed(Duration.zero);
      expect(controller.isStructuralBaselineStale, isTrue);
      expect(controller.isMutationBaselineStale, isTrue);

      final methods = <String>[];
      messenger.setMockMethodCallHandler(channel, (call) async {
        methods.add(call.method);
        if (call.method == 'refreshFaceCollection') {
          // Watch selection drifted to third since yesterday, but second is still present.
          events.add({
            'type': 'connection',
            'data': report(
              now,
              order: [first, second, third],
              selected: third,
            ),
          });
          return {'status': 'QUEUED', 'requestId': first};
        }
        if (call.method == 'setActiveFace') {
          expect((call.arguments as Map)['faceId'], second);
          events.add({
            'type': 'connection',
            'data': report(
              now + 1,
              order: [first, second, third],
              selected: second,
            ),
          });
          return {'status': 'QUEUED', 'requestId': second};
        }
        fail('Unexpected call: ${call.method}');
      });

      final switchFuture = controller.select(second);
      expect(controller.activeSelectedId, second);
      expect(controller.isSelecting, isTrue);
      expect(await switchFuture, isTrue);
      expect(methods, ['refreshFaceCollection', 'setActiveFace']);
      expect(controller.result, NativeFaceResult.applied);
      expect(controller.collection.selected, second);
      expect(controller.busy, isFalse);
      expect(controller.isSelecting, isFalse);
      controller.dispose();
      bridge.dispose();
      await events.close();
    },
  );

  test(
    'Selecting a face on a 4-day-old baseline returns applied immediately if refreshed Watch already selected it',
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final controller = NativeFaceController(bridge);
      final now = DateTime.now().millisecondsSinceEpoch;
      const fourDaysMs = 4 * 24 * 60 * 60 * 1000;
      events.add({
        'type': 'connection',
        'data': report(now - fourDaysMs, order: [first, second], selected: first),
      });
      await Future<void>.delayed(Duration.zero);

      final methods = <String>[];
      messenger.setMockMethodCallHandler(channel, (call) async {
        methods.add(call.method);
        if (call.method == 'refreshFaceCollection') {
          events.add({
            'type': 'connection',
            'data': report(now, order: [first, second], selected: second),
          });
          return {'status': 'QUEUED', 'requestId': first};
        }
        fail('Unexpected call: ${call.method}');
      });

      expect(await controller.select(second), isTrue);
      expect(methods, ['refreshFaceCollection']);
      expect(controller.result, NativeFaceResult.applied);
      expect(controller.lastOperationWasRefresh, isFalse);
      expect(controller.collection.selected, second);
      expect(controller.busy, isFalse);
      controller.dispose();
      bridge.dispose();
      await events.close();
    },
  );

  test(
    'Selecting a face on a 4-day-old baseline returns conflict if the target was removed on Watch',
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final controller = NativeFaceController(bridge);
      final now = DateTime.now().millisecondsSinceEpoch;
      const fourDaysMs = 4 * 24 * 60 * 60 * 1000;
      events.add({
        'type': 'connection',
        'data': report(now - fourDaysMs, order: [first, second], selected: first),
      });
      await Future<void>.delayed(Duration.zero);

      final methods = <String>[];
      messenger.setMockMethodCallHandler(channel, (call) async {
        methods.add(call.method);
        if (call.method == 'refreshFaceCollection') {
          events.add({
            'type': 'connection',
            'data': report(now, order: [first], selected: first),
          });
          return {'status': 'QUEUED', 'requestId': first};
        }
        fail('Unexpected call: ${call.method}');
      });

      expect(await controller.select(second), isFalse);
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
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final controller = NativeFaceController(bridge);
      final now = DateTime.now().millisecondsSinceEpoch;
      const fourDaysMs = 4 * 24 * 60 * 60 * 1000;
      const third = '33333333-3333-3333-3333-333333333333';
      events.add({
        'type': 'connection',
        'data': report(
          now - fourDaysMs,
          order: [first, second, third],
          selected: first,
        ),
      });
      await Future<void>.delayed(Duration.zero);

      final refreshReceipt = Completer<Map<String, dynamic>>();
      final selectedCalls = <String>[];
      messenger.setMockMethodCallHandler(channel, (call) async {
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

      final firstSwitch = controller.select(second);
      await Future<void>.delayed(Duration.zero);
      expect(controller.busy, isTrue);
      expect(controller.isSelecting, isTrue);
      expect(controller.activeSelectedId, second);

      // User taps third while pre-refresh is still in flight.
      final secondSwitch = controller.select(third);
      expect(controller.activeSelectedId, third);

      refreshReceipt.complete({'status': 'QUEUED', 'requestId': first});
      events.add({
        'type': 'connection',
        'data': report(now, order: [first, second, third], selected: first),
      });
      await Future<void>.delayed(Duration.zero);
      await Future<void>.delayed(Duration.zero);

      expect(await firstSwitch, isTrue);
      expect(selectedCalls, [third]);
      expect(controller.activeSelectedId, third);
      events.add({
        'type': 'connection',
        'data': report(now + 1, order: [first, second, third], selected: third),
      });
      expect(await secondSwitch, isTrue);
      expect(controller.collection.selected, third);
      controller.dispose();
      bridge.dispose();
      await events.close();
    },
  );

  test(
    'Face select on a fresh (<23h) baseline sends setActiveFace directly with zero refreshes',
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final controller = NativeFaceController(bridge);
      final now = DateTime.now().millisecondsSinceEpoch;
      const twelveHoursMs = 12 * 60 * 60 * 1000;
      events.add({
        'type': 'connection',
        'data': report(now - twelveHoursMs, order: [first, second], selected: first),
      });
      await Future<void>.delayed(Duration.zero);
      expect(controller.isStructuralBaselineStale, isFalse);
      expect(controller.isMutationBaselineStale, isTrue);

      final methods = <String>[];
      messenger.setMockMethodCallHandler(channel, (call) async {
        methods.add(call.method);
        if (call.method == 'setActiveFace') {
          events.add({
            'type': 'connection',
            'data': report(now, order: [first, second], selected: second),
          });
          return {'status': 'QUEUED', 'requestId': second};
        }
        fail('Unexpected call: ${call.method}');
      });

      expect(await controller.select(second), isTrue);
      expect(methods, ['setActiveFace']);
      expect(controller.collection.selected, second);
      controller.dispose();
      bridge.dispose();
      await events.close();
    },
  );

  test(
    'Remove and reorder on a >24h baseline auto-refresh first and still guard against changed order',
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final controller = NativeFaceController(bridge);
      final now = DateTime.now().millisecondsSinceEpoch;
      const fourDaysMs = 4 * 24 * 60 * 60 * 1000;
      const third = '33333333-3333-3333-3333-333333333333';

      // 1. Reorder succeeds after auto-refresh when Watch order is unchanged.
      events.add({
        'type': 'connection',
        'data': report(now - fourDaysMs, order: [first, second], selected: first),
      });
      await Future<void>.delayed(Duration.zero);
      final methods = <String>[];
      messenger.setMockMethodCallHandler(channel, (call) async {
        methods.add(call.method);
        if (call.method == 'refreshFaceCollection') {
          events.add({
            'type': 'connection',
            'data': report(now, order: [first, second], selected: first),
          });
          return {'status': 'QUEUED', 'requestId': first};
        }
        if (call.method == 'reorderNativeFaces') {
          events.add({
            'type': 'connection',
            'data': report(now + 1, order: [second, first], selected: first),
          });
          return {'status': 'QUEUED', 'requestId': second};
        }
        if (call.method == 'removeNativeFace') {
          events.add({
            'type': 'connection',
            'data': report(now + 3, order: [first], selected: first),
          });
          return {'status': 'QUEUED', 'requestId': second};
        }
        fail('Unexpected call: ${call.method}');
      });

      expect(await controller.reorder([second, first]), isTrue);
      expect(methods, ['refreshFaceCollection', 'reorderNativeFaces']);

      // 2. Remove succeeds after auto-refresh when Watch order is unchanged (even if selection changed).
      methods.clear();
      events.add({
        'type': 'connection',
        'data': report(now - fourDaysMs, order: [second, first], selected: second),
      });
      await Future<void>.delayed(Duration.zero);
      messenger.setMockMethodCallHandler(channel, (call) async {
        methods.add(call.method);
        if (call.method == 'refreshFaceCollection') {
          events.add({
            'type': 'connection',
            'data': report(now + 2, order: [second, first], selected: first),
          });
          return {'status': 'QUEUED', 'requestId': first};
        }
        if (call.method == 'removeNativeFace') {
          expect((call.arguments as Map)['faceId'], second);
          events.add({
            'type': 'connection',
            'data': report(now + 3, order: [first], selected: first),
          });
          return {'status': 'QUEUED', 'requestId': second};
        }
        fail('Unexpected call: ${call.method}');
      });

      expect(await controller.remove(second), isTrue);
      expect(methods, ['refreshFaceCollection', 'removeNativeFace']);

      // 3. Remove returns conflict without mutating if Watch order changed since stale snapshot.
      methods.clear();
      events.add({
        'type': 'connection',
        'data': report(now - fourDaysMs, order: [first, second], selected: first),
      });
      await Future<void>.delayed(Duration.zero);
      messenger.setMockMethodCallHandler(channel, (call) async {
        methods.add(call.method);
        if (call.method == 'refreshFaceCollection') {
          events.add({
            'type': 'connection',
            'data': report(now + 4, order: [first, second, third], selected: first),
          });
          return {'status': 'QUEUED', 'requestId': first};
        }
        fail('Mutation must not run after conflicting order refresh: ${call.method}');
      });

      expect(await controller.remove(second), isFalse);
      expect(methods, ['refreshFaceCollection']);
      expect(controller.result, NativeFaceResult.conflict);
      controller.dispose();
      bridge.dispose();
      await events.close();
    },
  );

  test(
    'Failed stale pre-refresh continuation does not clobber a new select started from listener',
    () async {
      const third = '33333333-3333-3333-3333-333333333333';
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final now = DateTime.now().millisecondsSinceEpoch;
      const fourDaysMs = 4 * 24 * 60 * 60 * 1000;
      events.add({
        'type': 'connection',
        'data': report(
          now - fourDaysMs,
          order: [first, second, third],
          selected: first,
        ),
      });
      await Future<void>.delayed(Duration.zero);
      final controller = NativeFaceController(bridge);

      var refreshCount = 0;
      final secondRefreshReceipt = Completer<Map<String, dynamic>>();
      messenger.setMockMethodCallHandler(channel, (call) async {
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
            'data': report(
              now + 20,
              order: [first, second, third],
              selected: target,
            ),
          });
          return {'status': 'QUEUED', 'requestId': third};
        }
        fail('Unexpected method: ${call.method}');
      });

      Future<bool>? retryFuture;
      controller.addListener(() {
        if (retryFuture == null &&
            controller.result == NativeFaceResult.rejected &&
            !controller.busy) {
          retryFuture = controller.select(third);
        }
      });

      final firstAttempt = await controller.select(second);
      expect(firstAttempt, isFalse);
      expect(retryFuture, isNotNull);
      // Let any stale continuation microtasks drain; the live retry must stay intact.
      await Future<void>.delayed(Duration.zero);
      expect(controller.busy, isTrue);
      expect(controller.isSelecting, isTrue);
      expect(controller.activeSelectedId, third);

      secondRefreshReceipt.complete({'status': 'QUEUED', 'requestId': first});
      await Future<void>.delayed(Duration.zero);
      events.add({
        'type': 'connection',
        'data': report(
          now + 10,
          order: [first, second, third],
          selected: first,
        ),
      });

      expect(await retryFuture!, isTrue);
      expect(controller.collection.selected, third);
      expect(controller.result, NativeFaceResult.applied);
      expect(controller.isSelecting, isFalse);
      controller.dispose();
      bridge.dispose();
      await events.close();
    },
  );

  test(
    'Disposing controller mid-stale-pre-refresh completes select and queued select cleanly',
    () async {
      const third = '33333333-3333-3333-3333-333333333333';
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final now = DateTime.now().millisecondsSinceEpoch;
      const fourDaysMs = 4 * 24 * 60 * 60 * 1000;
      events.add({
        'type': 'connection',
        'data': report(
          now - fourDaysMs,
          order: [first, second, third],
          selected: first,
        ),
      });
      await Future<void>.delayed(Duration.zero);
      final controller = NativeFaceController(bridge);

      final pendingRefresh = Completer<Map<String, dynamic>>();
      messenger.setMockMethodCallHandler(channel, (call) {
        if (call.method == 'refreshFaceCollection') {
          return pendingRefresh.future;
        }
        fail('Unexpected method after dispose: ${call.method}');
      });

      final firstSelect = controller.select(second);
      final queuedSelect = controller.select(third);
      await Future<void>.delayed(Duration.zero);
      expect(controller.busy, isTrue);
      expect(controller.isSelecting, isTrue);

      controller.dispose();
      expect(await firstSelect, isFalse);
      expect(await queuedSelect, isFalse);
      pendingRefresh.complete({'status': 'QUEUED', 'requestId': first});
      await Future<void>.delayed(Duration.zero);

      bridge.dispose();
      await events.close();
    },
  );

  test(
    'Stale pre-refresh success followed by Phase 2 setActiveFace rejection clears selecting state',
    () async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final now = DateTime.now().millisecondsSinceEpoch;
      const fourDaysMs = 4 * 24 * 60 * 60 * 1000;
      events.add({
        'type': 'connection',
        'data': report(now - fourDaysMs, order: [first, second], selected: first),
      });
      await Future<void>.delayed(Duration.zero);
      final controller = NativeFaceController(bridge);

      final methods = <String>[];
      messenger.setMockMethodCallHandler(channel, (call) async {
        methods.add(call.method);
        if (call.method == 'refreshFaceCollection') {
          events.add({
            'type': 'connection',
            'data': report(now, order: [first, second], selected: first),
          });
          return {'status': 'QUEUED', 'requestId': first};
        }
        if (call.method == 'setActiveFace') {
          return {'status': 'REJECTED'};
        }
        fail('Unexpected method: ${call.method}');
      });

      expect(await controller.select(second), isFalse);
      expect(methods, ['refreshFaceCollection', 'setActiveFace']);
      expect(controller.busy, isFalse);
      expect(controller.isSelecting, isFalse);
      expect(controller.activeSelectedId, first);
      expect(controller.result, NativeFaceResult.rejected);
      controller.dispose();
      bridge.dispose();
      await events.close();
    },
  );

  testWidgets(
    'MyWatchTab pull-to-refresh refreshes a stale complete face collection',
    (tester) async {
      SharedPreferences.setMockInitialValues({});
      final transport = _TestBridgeTransport();
      final bridge = WatchBridgeService(transport: transport);
      final storage = SettingsStorage(await SharedPreferences.getInstance());
      final provider = WatchProvider(
        storage: storage,
        bridge: bridge,
        apiService: _NoNetworkWatchFaces(),
      );
      final connection = WatchConnectionProvider(bridge: bridge);
      final now = DateTime.now().millisecondsSinceEpoch;
      const fourDaysMs = 4 * 24 * 60 * 60 * 1000;

      transport.publish({
        ...report(now - fourDaysMs),
        'bridgeAvailable': true,
        'hasPair': true,
        'pairId': pair,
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
        transport.calls.any((call) => call.$1 == 'refreshFaceCollection'),
        isTrue,
      );
      transport.publish({
        ...report(now),
        'bridgeAvailable': true,
        'hasPair': true,
        'pairId': pair,
        'features': {'telemetry': true, 'nativeFaces': true},
      });
      await tester.pump();
      await refreshDone;

      await tester.pumpWidget(const SizedBox());
      await tester.pump();
      connection.dispose();
      provider.dispose();
      bridge.dispose();
      await transport.controller.close();
    },
  );

  testWidgets(
    'NativeFaceCollectionPanel uses inline spinner during quick select and semantic colors for errors',
    (tester) async {
      final receipt = Completer<Map<String, dynamic>>();
      final transport = _TestBridgeTransport(
        onInvoke: (method, _) => receipt.future,
      );
      final bridge = WatchBridgeService(transport: transport);
      final controller = NativeFaceController(bridge);
      final now = DateTime.now().millisecondsSinceEpoch;
      transport.publish(report(now));
      await tester.pump();

      await tester.pumpWidget(
        CupertinoApp(
          home: CupertinoPageScaffold(
            child: NativeFaceCollectionPanel(controller: controller),
          ),
        ),
      );
      await tester.pump();

      final selectFuture = controller.select(second);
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
      final unknownFuture = controller.select(second);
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
      await transport.controller.close();
    },
  );
}

class _TestBridgeTransport implements BridgeTransport {
  _TestBridgeTransport({this.onInvoke});

  Future<dynamic> Function(String method, Map<String, dynamic>? arguments)?
  onInvoke;
  final controller = StreamController<dynamic>.broadcast();
  final calls = <(String, Map<String, dynamic>?)>[];

  @override
  Stream<dynamic> get events => controller.stream;

  @override
  Future<dynamic> invoke(
    String method, [
    Map<String, dynamic>? arguments,
  ]) async {
    calls.add((method, arguments));
    if (onInvoke != null) {
      return onInvoke!(method, arguments);
    }
    return {'status': 'QUEUED', 'requestId': first};
  }

  void publish(Map<String, dynamic> data) =>
      controller.add({'type': 'connection', 'data': data});
}

class _NoNetworkWatchFaces extends WatchFaceApiService {
  @override
  Future<List<WatchFace>> loadCachedFaces() async => [];

  @override
  Future<List<WatchFace>> fetchRemoteFaces({String endpoint = ''}) async => [];
}
