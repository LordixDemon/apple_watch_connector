import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'package:archive/archive.dart';
import 'package:crypto/crypto.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:apple_watch_companion/controllers/native_face_controller.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_import_screen.dart';
import 'package:apple_watch_companion/services/native_binary_plist.dart';
import 'package:apple_watch_companion/services/native_face_snapshot.dart';
import 'package:apple_watch_companion/services/native_photos_plist.dart';
import 'package:apple_watch_companion/services/native_watch_face_archive.dart';
import 'package:apple_watch_companion/services/native_watch_face_import.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import '../support/bridge_fixtures.dart';
import '../support/channel_mocks.dart';

const _greenfieldFixture = 'test/fixtures/clockface-402-greenfield.watchface';

Uint8List _packageWith(Map<String, Uint8List> files) {
  final archive = Archive();
  for (final entry in files.entries) {
    archive.addFile(ArchiveFile(entry.key, entry.value.length, entry.value));
  }
  return Uint8List.fromList(ZipEncoder().encode(archive)!);
}

Uint8List _pngHeader(int width, int height) {
  final bytes = Uint8List(33)..setAll(0, [137, 80, 78, 71, 13, 10, 26, 10]);
  final header = ByteData.sublistView(bytes);
  header.setUint32(8, 13);
  header.setUint32(12, 0x49484452);
  header.setUint32(16, width);
  header.setUint32(20, height);
  return bytes;
}

Future<void> _waitForImport(
  WidgetTester tester,
  NativeFaceController controller,
) async {
  await tester.runAsync(() async {
    for (var i = 0; i < 100 && !controller.busy; i++) {
      await Future<void>.delayed(const Duration(milliseconds: 10));
    }
  });
  await tester.pump();
  expect(controller.busy, true);
}

const _analogKey =
    'face44(special.multicolor)(right)(analog)(all)(auto)-(-1)(-1)(-1)(-1)(-1)-(9)-mc';
const _digitalKey =
    'face44(special.multicolor)(right)(digital)(all)(auto)-(-1)(-1)(-1)(-1)(-1)-(9)-mc';

Uint8List _snapshotFixture(String style) =>
    File('test/fixtures/native-snapshot-38-$style.bplist').readAsBytesSync();

List<int> _objectOffsets(Uint8List bytes) {
  final data = ByteData.sublistView(bytes), trailer = bytes.length - 32;
  final count = data.getUint64(trailer + 8),
      table = data.getUint64(trailer + 24);
  final size = bytes[trailer + 6];
  return List.generate(count, (i) {
    var value = 0;
    for (var j = 0; j < size; j++) {
      value = value * 256 + bytes[table + i * size + j];
    }
    return value;
  });
}

Uint8List _changeReference(Uint8List original, int from, int to) {
  final bytes = Uint8List.fromList(original);
  var changes = 0;
  for (final offset in _objectOffsets(bytes)) {
    if (bytes[offset] == 0x80 && bytes[offset + 1] == from) {
      bytes[offset + 1] = to;
      changes++;
    }
  }
  expect(changes, greaterThan(0));
  return bytes;
}

Uint8List _changeString(Uint8List original, String from, String to) {
  expect(from.length, to.length);
  final bytes = Uint8List.fromList(original);
  var changes = 0;
  for (final offset in _objectOffsets(bytes)) {
    if (from.length < 15 &&
        bytes[offset] == 0x50 + from.length &&
        String.fromCharCodes(
              bytes.sublist(offset + 1, offset + 1 + from.length),
            ) ==
            from) {
      bytes.setAll(offset + 1, to.codeUnits);
      changes++;
    }
  }
  expect(changes, 1);
  return bytes;
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final configuration = Uint8List.fromList(utf8.encode(kTestFaceConfig));

  group('NativeWatchFaceImport and NativeFaceImportScreen', () {
    test(
      'Genuine Apple sharing preview and original archive survive immutable review',
      tags: ['unit'],
      () async {
        final bytes = await File(_greenfieldFixture).readAsBytes();
        final original = Uint8List.fromList(bytes);
        final review = await NativeWatchFaceImport.inspect(bytes);
        expect(review.preview!.length, 63213);
        expect(review.family, 'bundle:com.apple.NTKLeghornFaceBundle');
        expect(review.configuration['customization']['style'], 'analog');
        expect(review.archive, orderedEquals(original));
        final copy = review.archive;
        copy[0] ^= 1;
        final preview = review.preview!;
        preview[0] ^= 1;
        bytes[0] ^= 1;
        final config = review.configuration;
        config['customization']['style'] = 'digital';
        expect(review.archive, orderedEquals(original));
        expect(review.preview!.first, 137);
        expect(review.configuration['customization']['style'], 'analog');
        expect(
          NativeWatchFaceArchive.configuration(review.archive),
          review.configuration,
        );
      },
    );

    test(
      'Explicit import preparation adds native metrics while retaining the original file and opaque resources',
      tags: ['unit'],
      () async {
        final bytes = _packageWith({
          'face.json': configuration,
          'Resources/photo.jpg': Uint8List.fromList([1, 2, 3]),
          'Resources/opaque.bin': Uint8List.fromList([4, 5, 6]),
          'snapshot.png': _pngHeader(100, 120),
        });
        final review = await NativeWatchFaceImport.inspect(bytes);
        final prepared = await review.prepareForAddition();
        final config = NativeWatchFaceArchive.configuration(prepared);
        expect(config['metrics']['origin'], 12);
        expect(config['metrics']['editedState'], 1);
        expect(config['metrics']['dateCreated'], isA<double>());
        expect(config['metrics'].containsKey('numberOfCompanionEdits'), false);
        final archive = ZipDecoder().decodeBytes(prepared);
        final original = ZipDecoder().decodeBytes(bytes);
        expect(
          archive.files.map((f) => f.name),
          original.files.map((f) => f.name),
        );
        for (final file in original.files.where((f) => f.name != 'face.json')) {
          expect(archive.findFile(file.name)!.content, file.content);
        }
        expect({...config}..remove('metrics'), jsonDecode(kTestFaceConfig));
        expect(review.archive, bytes);
        expect(review.configuration, jsonDecode(kTestFaceConfig));
        final genuine = await File(_greenfieldFixture).readAsBytes();
        final shared = await NativeWatchFaceImport.inspect(genuine);
        final imported = NativeWatchFaceArchive.configuration(
          await shared.prepareForAddition(),
        );
        expect(shared.configuration.containsKey('metrics'), false);
        expect(imported['metrics']['origin'], 12);
        expect(
          imported['customization'],
          shared.configuration['customization'],
        );
        expect(shared.archive, genuine);
      },
    );

    test(
      'Only bounded root PNG presentation is used; resources remain opaque',
      tags: ['unit'],
      () async {
        final fallback = _pngHeader(422, 514);
        for (final invalid in [
          Uint8List(32),
          _pngHeader(0, 514),
          _pngHeader(2049, 514),
          Uint8List(NativeWatchFaceImport.maxPreviewBytes + 1),
        ]) {
          final review = await NativeWatchFaceImport.inspect(
            _packageWith({
              'face.json': configuration,
              'no_borders_snapshot.png': invalid,
              'snapshot.png': fallback,
              'Resources/no_borders_snapshot.png': _pngHeader(1, 1),
            }),
          );
          expect(review.preview, orderedEquals(fallback));
        }
        final nestedOnly = await NativeWatchFaceImport.inspect(
          _packageWith({
            'face.json': configuration,
            'Resources/snapshot.png': fallback,
          }),
        );
        expect(nestedOnly.preview, isNull);
        expect(nestedOnly.archive, isNotEmpty);
        await expectLater(
          NativeWatchFaceImport.inspect(
            _packageWith({'face.json': configuration, '../escape': fallback}),
          ),
          throwsFormatException,
        );
        await expectLater(
          NativeWatchFaceImport.inspect(
            _packageWith({
              'face.json': Uint8List.fromList(
                utf8.encode('{"bundle_id":"local"}'),
              ),
            }),
          ),
          throwsFormatException,
        );
      },
    );

    testWidgets(
      'Compact large-text review sends nothing until ADD and requires native proof',
      tags: ['widget'],
      (tester) async {
        tester.view.physicalSize = const Size(320, 640);
        tester.view.devicePixelRatio = 1;
        addTearDown(tester.view.resetPhysicalSize);
        addTearDown(tester.view.resetDevicePixelRatio);
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        final now = DateTime.now().millisecondsSinceEpoch;
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(now, order: [kTestFace1]),
        });
        await tester.pump();
        final bytes = _packageWith({
          'face.json': configuration,
          'Resources/photo.jpg': Uint8List.fromList([1, 2, 3]),
        });
        final review = await tester.runAsync(
          () => NativeWatchFaceImport.inspect(bytes),
        );
        var additions = 0;
        mockBridgeChannel((call) async {
          expect(call.method, 'addNativeFace');
          final prepared = call.arguments['archive'] as Uint8List;
          final config = NativeWatchFaceArchive.configuration(prepared);
          expect(config['metrics']['origin'], 12);
          expect(config['metrics']['editedState'], 1);
          expect(config['metrics']['dateCreated'], isA<double>());
          expect(
            ZipDecoder()
                .decodeBytes(prepared)
                .findFile('Resources/photo.jpg')!
                .content,
            [1, 2, 3],
          );
          expect(review!.archive, bytes);
          additions++;
          return {
            'status': 'QUEUED',
            'faceId': kTestFace2,
            'requestId': kTestFace2,
          };
        });
        await tester.pumpWidget(
          CupertinoApp(
            builder: (_, child) => MediaQuery(
              data: const MediaQueryData(
                size: Size(320, 640),
                textScaler: TextScaler.linear(2),
              ),
              child: child!,
            ),
            home: NativeFaceImportScreen(
              package: review!,
              controller: controller,
              pair: kTestPair,
              epoch: kTestEpoch,
            ),
          ),
        );
        await tester.pumpAndSettle();
        expect(additions, 0);
        expect(tester.takeException(), isNull);
        await tester.scrollUntilVisible(find.text('Add to Watch'), 180);
        await tester.tap(find.text('Add to Watch'));
        await _waitForImport(tester, controller);
        expect(additions, 1);
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(now + 1, selected: kTestFace2),
        });
        events.add({
          'type': 'operation',
          'data': {
            'requestId': kTestFace2,
            'epoch': kTestEpoch,
            'status': 'APP_ACK_RECEIVED',
          },
        });
        await tester.pump();
        expect(find.text('Done'), findsNothing);
        events.add({
          'type': 'operation',
          'data': {
            'requestId': kTestFace2,
            'epoch': kTestEpoch,
            'status': 'NATIVE_FACE_APPLIED',
          },
        });
        await tester.pump();
        expect(find.text('Done'), findsOneWidget);
        expect(additions, 1);
        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox());
        controller.dispose();
        bridge.dispose();
        unawaited(events.close());
      },
    );

    testWidgets(
      'A changed epoch during archive preparation never redirects an import',
      tags: ['widget'],
      (tester) async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        final now = DateTime.now().millisecondsSinceEpoch;
        events.add({'type': 'connection', 'data': nativeFaceReport(now)});
        await tester.pump();
        final review = await tester.runAsync(
          () => NativeWatchFaceImport.inspect(
            _packageWith({'face.json': configuration}),
          ),
        );
        final calls = <MethodCall>[];
        mockBridgeChannel((call) async {
          calls.add(call);
          return {'status': 'QUEUED', 'requestId': kTestFace2};
        });
        await tester.pumpWidget(
          CupertinoApp(
            home: NativeFaceImportScreen(
              package: review!,
              controller: controller,
              pair: kTestPair,
              epoch: kTestEpoch,
            ),
          ),
        );
        await tester.pumpAndSettle();
        await tester.tap(find.text('Add to Watch'));
        events.add({
          'type': 'connection',
          'data': {
            ...nativeFaceReport(now + 1),
            'faceCollectionEpoch': kTestFace1,
          },
        });
        await tester.pump();
        for (
          var i = 0;
          i < 100 &&
              find.byType(CupertinoActivityIndicator).evaluate().isNotEmpty;
          i++
        ) {
          await tester.runAsync(
            () => Future<void>.delayed(const Duration(milliseconds: 10)),
          );
          await tester.pump();
        }
        expect(find.byType(CupertinoActivityIndicator), findsNothing);
        expect(calls, isEmpty);
        expect(controller.busy, false);
        expect(
          tester
              .widget<CupertinoButton>(
                find.ancestor(
                  of: find.text('Add to Watch'),
                  matching: find.byType(CupertinoButton),
                ),
              )
              .onPressed,
          isNull,
        );
        await tester.pumpWidget(const SizedBox());
        controller.dispose();
        bridge.dispose();
        unawaited(events.close());
      },
    );

    testWidgets(
      'Unknown ADD stays locked after refresh; reconnection never redirects the file',
      tags: ['widget'],
      (tester) async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        final now = DateTime.now().millisecondsSinceEpoch;
        events.add({'type': 'connection', 'data': nativeFaceReport(now)});
        await tester.pump();
        final review = await tester.runAsync(
          () => NativeWatchFaceImport.inspect(
            _packageWith({'face.json': configuration}),
          ),
        );
        var additions = 0;
        mockBridgeChannel((call) async {
          if (call.method == 'addNativeFace') additions++;
          return {
            'status': 'QUEUED',
            'faceId': kTestFace2,
            'requestId': kTestFace2,
          };
        });
        await tester.pumpWidget(
          CupertinoApp(
            home: NativeFaceImportScreen(
              package: review!,
              controller: controller,
              pair: kTestPair,
              epoch: kTestEpoch,
            ),
          ),
        );
        await tester.pumpAndSettle();
        await tester.tap(find.text('Add to Watch'));
        await _waitForImport(tester, controller);
        events.add({
          'type': 'operation',
          'data': {
            'requestId': kTestFace2,
            'epoch': kTestEpoch,
            'status': 'UNKNOWN',
          },
        });
        await tester.pump();
        expect(additions, 1);
        CupertinoButton addButton() => tester.widget<CupertinoButton>(
          find.ancestor(
            of: find.text('Add to Watch'),
            matching: find.byType(CupertinoButton),
          ),
        );
        expect(addButton().onPressed, isNull);
        final refreshed = controller.refresh();
        await tester.pump();
        events.add({'type': 'connection', 'data': nativeFaceReport(now + 1)});
        await tester.pump();
        expect(await refreshed, isTrue);
        expect(addButton().onPressed, isNull);
        events.add({
          'type': 'connection',
          'data': {
            ...nativeFaceReport(now + 2),
            'faceCollectionEpoch': kTestFace1,
          },
        });
        await tester.pump();
        expect(addButton().onPressed, isNull);
        expect(additions, 1);
        await tester.pumpWidget(const SizedBox());
        controller.dispose();
        bridge.dispose();
        unawaited(events.close());
      },
    );

    testWidgets(
      'A failed preflight read is recoverable without submitting ADD',
      tags: ['widget'],
      (tester) async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        events.add({
          'type': 'connection',
          'data': nativeFaceReport(
            DateTime.now().millisecondsSinceEpoch - 250000,
          ),
        });
        await tester.pump();
        final review = await tester.runAsync(
          () => NativeWatchFaceImport.inspect(
            _packageWith({'face.json': configuration}),
          ),
        );
        var reads = 0;
        mockBridgeChannel((call) async {
          expect(call.method, 'refreshFaceCollection');
          reads++;
          return {'status': 'QUEUED', 'requestId': kTestFace2};
        });
        await tester.pumpWidget(
          CupertinoApp(
            home: NativeFaceImportScreen(
              package: review!,
              controller: controller,
              pair: kTestPair,
              epoch: kTestEpoch,
            ),
          ),
        );
        await tester.pumpAndSettle();
        await tester.tap(find.text('Add to Watch'));
        await _waitForImport(tester, controller);
        events.add({
          'type': 'operation',
          'data': {
            'requestId': kTestFace2,
            'epoch': kTestEpoch,
            'status': 'UNKNOWN',
          },
        });
        await tester.pump();
        final button = tester.widget<CupertinoButton>(
          find.ancestor(
            of: find.text('Add to Watch'),
            matching: find.byType(CupertinoButton),
          ),
        );
        expect(button.onPressed, isNotNull);
        expect(reads, 1);
        events.add({
          'type': 'connection',
          'data': {
            ...nativeFaceReport(DateTime.now().millisecondsSinceEpoch),
            'faceCollectionEpoch': kTestFace1,
          },
        });
        await tester.pump();
        expect(
          tester
              .widget<CupertinoButton>(
                find.ancestor(
                  of: find.text('Add to Watch'),
                  matching: find.byType(CupertinoButton),
                ),
              )
              .onPressed,
          isNull,
        );
        await tester.pumpWidget(const SizedBox());
        controller.dispose();
        bridge.dispose();
        unawaited(events.close());
      },
    );

    testWidgets(
      'Native preview decodes with a bounded cache; corrupt PNG uses fallback',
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
        final genuine = await tester.runAsync(
          () async => NativeWatchFaceImport.inspect(
            await File(_greenfieldFixture).readAsBytes(),
          ),
        );
        await tester.pumpWidget(
          CupertinoApp(
            home: NativeFaceImportScreen(
              package: genuine!,
              controller: controller,
              pair: kTestPair,
              epoch: kTestEpoch,
            ),
          ),
        );
        await tester.runAsync(
          () => Future<void>.delayed(const Duration(milliseconds: 60)),
        );
        await tester.pumpAndSettle();
        expect(find.byType(RawImage), findsOneWidget);
        final image = tester.widget<RawImage>(find.byType(RawImage)).image!;
        expect(image.width, lessThanOrEqualTo(720));
        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox());
        final corrupt = await tester.runAsync(
          () => NativeWatchFaceImport.inspect(
            _packageWith({
              'face.json': configuration,
              'snapshot.png': _pngHeader(422, 514),
            }),
          ),
        );
        await tester.pumpWidget(
          CupertinoApp(
            home: NativeFaceImportScreen(
              package: corrupt!,
              controller: controller,
              pair: kTestPair,
              epoch: kTestEpoch,
            ),
          ),
        );
        await tester.runAsync(
          () => Future<void>.delayed(const Duration(milliseconds: 60)),
        );
        await tester.pumpAndSettle();
        expect(
          find.text('This file has no usable shared preview.'),
          findsOneWidget,
        );
        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox());
        controller.dispose();
        bridge.dispose();
        unawaited(events.close());
      },
    );
  });

  group('NativeFaceSnapshot', () {
    test(
      'Worker parsing retains its captured bytes and validates the expected key',
      tags: ['unit'],
      () async {
        final bytes = _snapshotFixture('analog');
        final parsing = NativeFaceSnapshot.inspect(
          bytes,
          expectedSnapshotKey: _analogKey,
        );
        bytes.fillRange(0, bytes.length, 0);
        expect(
          sha256.convert((await parsing).png).toString(),
          'ef92afa0dccf47afc5e1bc7da6ba0034eecedb7ba93c866f50be39e3ee97696e',
        );
        await expectLater(
          NativeFaceSnapshot.inspect(
            _snapshotFixture('analog'),
            expectedSnapshotKey: _digitalKey,
          ),
          throwsFormatException,
        );
      },
    );

    test(
      'Actual native analog/digital records decode the exact NanoTimeKit PNG',
      tags: ['unit'],
      () {
        final analog = NativeFaceSnapshot.decode(
          _snapshotFixture('analog'),
          expectedSnapshotKey: _analogKey,
        );
        final digital = NativeFaceSnapshot.decode(
          _snapshotFixture('digital'),
          expectedSnapshotKey: _digitalKey,
        );
        expect(
          sha256.convert(analog.png).toString(),
          'ef92afa0dccf47afc5e1bc7da6ba0034eecedb7ba93c866f50be39e3ee97696e',
        );
        expect(
          sha256.convert(digital.png).toString(),
          'dbc5da5e696142c5248de52b6a14a9c01b5832770d4e5df18c45ffb5bb36f944',
        );
        expect(analog.png.length, 66494);
        expect(digital.png.length, 61059);
        expect((analog.width, analog.height, analog.scale), (422, 514, 2.0));
        expect(analog.blankComplications, false);
        expect(analog.rawSnapshotKey, _analogKey);
        expect(digital.rawSnapshotKey, _digitalKey);
        expect(
          () => NativeFaceSnapshot.decode(
            _snapshotFixture('analog'),
            expectedSnapshotKey: _digitalKey,
          ),
          throwsFormatException,
        );
      },
    );

    test(
      'Snapshot bytes are immutable and ordinary Photos still reject keyed-archive UIDs',
      tags: ['unit'],
      () {
        final bytes = _snapshotFixture('analog');
        final snapshot = NativeFaceSnapshot.decode(
          bytes,
          expectedSnapshotKey: _analogKey,
        );
        final hash = sha256.convert(snapshot.png).toString();
        bytes.fillRange(0, bytes.length, 0);
        snapshot.png.fillRange(0, snapshot.png.length, 0);
        expect(sha256.convert(snapshot.png).toString(), hash);
        expect(
          () => NativePhotosPlist.decode(_snapshotFixture('analog')),
          throwsFormatException,
        );
        expect(
          () => NativeBinaryPlist.decode(_snapshotFixture('analog')),
          throwsFormatException,
        );
        expect(
          NativeBinaryPlist.decode(_snapshotFixture('analog'), allowUids: true),
          isA<Map>(),
        );
      },
    );

    test(
      'Invalid class, image UID, cyclic UID and missing image never become a preview',
      tags: ['unit'],
      () {
        final bytes = _snapshotFixture('analog');
        for (final invalid in [
          _changeString(bytes, 'UIImage', 'Unknown'),
          _changeReference(bytes, 3, 255),
          _changeReference(bytes, 2, 1),
          _changeReference(bytes, 2, 0),
        ]) {
          expect(
            () => NativeFaceSnapshot.decode(
              invalid,
              expectedSnapshotKey: _analogKey,
            ),
            throwsFormatException,
          );
        }
      },
    );

    test(
      'Archive header/size, PNG dimensions and advertised pixel size are bounded',
      tags: ['unit'],
      () {
        final bytes = _snapshotFixture('analog');
        final dimensionMismatch = _changeString(
          bytes,
          '{422, 514}',
          '{421, 514}',
        );
        expect(
          () => NativeFaceSnapshot.decode(
            dimensionMismatch,
            expectedSnapshotKey: _analogKey,
          ),
          throwsFormatException,
        );
        final data = NativeBinaryPlist.decode(bytes, allowUids: true) as Map;
        final objects = data['\$objects'] as List;
        final png = objects.whereType<Uint8List>().singleWhere(
          (v) => v.length == 66494,
        );
        var offset = -1;
        for (var i = 0; i < bytes.length - png.length; i++) {
          if (bytes[i] == 137 &&
              bytes[i + 1] == 80 &&
              bytes[i + 2] == 78 &&
              bytes[i + 3] == 71) {
            offset = i;
            break;
          }
        }
        expect(offset, greaterThan(0));
        final oversized = Uint8List.fromList(bytes);
        ByteData.sublistView(oversized).setUint32(offset + 16, 2049);
        for (final invalid in [
          Uint8List(40),
          bytes.sublist(0, bytes.length - 32),
          Uint8List(NativeFaceSnapshot.maxArchiveBytes + 1),
          oversized,
        ]) {
          expect(
            () => NativeFaceSnapshot.decode(
              invalid,
              expectedSnapshotKey: _analogKey,
            ),
            throwsFormatException,
          );
        }
        expect(
          () => NativeFaceSnapshot.decode(bytes, expectedSnapshotKey: ''),
          throwsFormatException,
        );
      },
    );

    test(
      'Snapshot decoding uses embedded data without opening the archived cached-file URL',
      tags: ['unit'],
      () {
        final bytes = _snapshotFixture('analog');
        final original = NativeFaceSnapshot.decode(
          bytes,
          expectedSnapshotKey: _analogKey,
        );
        // Keep binary offsets intact while redirecting the existing file URL to an
        // inaccessible root. Decoding must succeed solely from UIImageData.
        var changed = false;
        for (var i = 0; i < bytes.length - 5; i++) {
          if (String.fromCharCodes(bytes.sublist(i, i + 5)) == '/tmp/') {
            bytes.setAll(i, '/etc/'.codeUnits);
            changed = true;
            break;
          }
        }
        expect(changed, true);
        expect(
          NativeFaceSnapshot.decode(bytes, expectedSnapshotKey: _analogKey).png,
          orderedEquals(original.png),
        );
      },
    );

    testWidgets(
      'Extracted actual native PNG decodes in Flutter at the bounded preview size',
      tags: ['widget'],
      (tester) async {
        final snapshot = NativeFaceSnapshot.decode(
          _snapshotFixture('digital'),
          expectedSnapshotKey: _digitalKey,
        );
        await tester.pumpWidget(
          CupertinoApp(
            home: Center(
              child: Image.memory(snapshot.png, cacheWidth: 240, width: 120),
            ),
          ),
        );
        await tester.runAsync(
          () => Future<void>.delayed(const Duration(milliseconds: 60)),
        );
        await tester.pumpAndSettle();
        final image = tester.widget<RawImage>(find.byType(RawImage)).image!;
        expect(image.width, 240);
        expect(image.height, (240 * 514 / 422).round());
        expect(tester.takeException(), isNull);
      },
    );
  });
}
