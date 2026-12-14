import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'dart:ui';
import 'package:archive/archive.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:image/image.dart' as image;
import 'package:apple_watch_companion/services/native_face_gallery.dart';
import 'package:apple_watch_companion/services/native_face_photos.dart';
import 'package:apple_watch_companion/services/native_photo_crop.dart';
import 'package:apple_watch_companion/services/native_photos_plist.dart';
import 'package:apple_watch_companion/services/native_watch_face_archive.dart';
import 'package:apple_watch_companion/widgets/native_photo_crop_view.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('NativeFacePhotos packaging and editing', () {
    test(
      'Editing an existing album preserves settings and retained opaque resources while deleting old photos',
      tags: ['unit', 'assets'],
      () async {
        final profiles = await NativeFaceGallery.load();
        final template = profiles.singleWhere((p) => p.requiresPhotos);
        NativeFacePhoto photo(int shade) => NativeFacePhoto(
          image.encodeJpg(
            image.Image(width: 320, height: 400)
              ..clear(image.ColorRgb8(shade, 30, 70)),
          ),
          320,
          400,
        );
        final bytes = await NativeFacePhotos.package(template, [
          photo(10),
          photo(90),
        ]);
        final archive = ZipDecoder().decodeBytes(bytes);
        final manifest =
            NativePhotosPlist.decode(
                  Uint8List.fromList(
                    archive.findFile('Resources/Images.plist')!.content
                        as List<int>,
                  ),
                )
                as Map<String, dynamic>;
        final assets = manifest['imageList'] as List;
        assets[0]['opaqueMetadata'] = {
          'depthImage': 'retained-depth.bin',
          'data': [4, 5],
        };
        assets[1]['opaqueMetadata'] = {'depthImage': 'deleted-depth.bin'};
        manifest['unknown'] = 'preserved';
        archive.addFile(ArchiveFile('Resources/retained-depth.bin', 2, [8, 9]));
        archive.addFile(ArchiveFile('Resources/deleted-depth.bin', 2, [6, 7]));
        final plist = NativePhotosPlist.encode(manifest);
        archive.addFile(
          ArchiveFile('Resources/Images.plist', plist.length, plist),
        );
        final config = NativeWatchFaceArchive.configuration(bytes);
        config['metrics']['numberOfGizmoEdits'] = 4;
        config['metrics']['future'] = {'keep': true};
        config['complications'] = {
          'bottom': {'intent': 'opaque-intent'},
        };
        config['customData']['opaque'] = 'preserved';
        final json = jsonEncode(config), jsonBytes = utf8.encode(json);
        archive.addFile(ArchiveFile('face.json', jsonBytes.length, jsonBytes));
        final album = await NativeFacePhotos.openPackage(
          Uint8List.fromList(ZipEncoder().encode(archive)!),
        );
        final edited = await NativeFacePhotos.editPackage(album, [
          photo(200),
          album.photos[0],
        ], configurationJson: json);
        final opened = await NativeFacePhotos.openPackage(edited);
        final result = ZipDecoder().decodeBytes(edited);
        expect(NativeWatchFaceArchive.configuration(edited), config);
        expect(opened.manifest['unknown'], 'preserved');
        expect((opened.manifest['imageList'] as List)[1], assets[0]);
        expect(opened.photos[1].jpeg, album.photos[0].jpeg);
        expect(result.findFile('Resources/retained-depth.bin')!.content, [
          8,
          9,
        ]);
        expect(result.findFile('Resources/deleted-depth.bin'), isNull);
        final oldName = assets[1]['layouts'][1]['baseImageName'];
        expect(result.findFile('Resources/$oldName'), isNull);
        final reordered = await NativeFacePhotos.editPackage(album, [
          album.photos[1],
          album.photos[0],
        ], configurationJson: json);
        final read = await NativeFacePhotos.openPackage(reordered);
        expect((read.manifest['imageList'] as List).first, assets[1]);
        expect(read.photos.first.jpeg, album.photos[1].jpeg);
        expect(read.photos.last.jpeg, album.photos[0].jpeg);
        final layout = await NativeFacePhotos.openPackage(
          await NativeFacePhotos.editPackage(
            album,
            album.photos,
            configurationJson: json,
            alignment: 1,
            scale: 3,
            changeTimeLayout: true,
          ),
        );
        for (final asset in layout.manifest['imageList'] as List) {
          expect(asset['preferredTimeLayout'], {'alignment': 1, 'scale': 3});
        }
        const fixture = String.fromEnvironment('EDITED_PHOTOS_NATIVE_FIXTURE');
        if (fixture.isNotEmpty) await File(fixture).writeAsBytes(edited);
      },
    );

    test(
      'Identical image bytes still have distinct native asset identities',
      tags: ['unit', 'assets'],
      () async {
        final template = (await NativeFaceGallery.load()).singleWhere(
          (p) => p.requiresPhotos,
        );
        final jpeg = image.encodeJpg(image.Image(width: 320, height: 400));
        final photo = NativeFacePhoto(jpeg, 320, 400);
        final album = await NativeFacePhotos.openPackage(
          await NativeFacePhotos.package(template, [photo, photo]),
        );
        expect(album.photos.length, 2);
        expect(
          (album.manifest['imageList'] as List)
              .map((v) => v['localIdentifier'])
              .toSet()
              .length,
          2,
        );
        expect(album.files.keys.where((n) => n.endsWith('.jpg')).length, 2);
        for (final asset in album.manifest['imageList'] as List) {
          expect(
            album.files.containsKey(
              'Resources/${asset['localIdentifier']}.jpg',
            ),
            isTrue,
          );
        }
      },
    );

    test(
      'Crop remains within portrait and landscape images at every edge',
      tags: ['unit'],
      () {
        for (final size in [(400, 800), (1000, 400)]) {
          for (final x in [0.0, .5, 1.0]) {
            for (final y in [0.0, .5, 1.0]) {
              final c = NativeFacePhotos.cropForSize(
                size.$1,
                size.$2,
                .82,
                2,
                x,
                y,
              );
              expect(c.left, greaterThanOrEqualTo(0));
              expect(c.top, greaterThanOrEqualTo(0));
              expect(c.right, lessThanOrEqualTo(size.$1));
              expect(c.bottom, lessThanOrEqualTo(size.$2));
              expect(c.width / c.height, closeTo(.82, .0001));
            }
          }
        }
        expect(
          () => NativeFacePhotos.cropForSize(200, 300, double.nan, 1, .5, .5),
          throwsFormatException,
        );
        expect(
          () => NativeFacePhotos.cropForSize(200, 300, .82, 0, .5, .5),
          throwsFormatException,
        );
      },
    );

    test(
      'Platform crop and JPEG resources retain pixels and native manifest',
      tags: ['unit', 'assets'],
      () async {
        final original = image.Image(width: 600, height: 800);
        for (final p in original) {
          p.setRgb(p.x % 256, p.y % 256, (p.x + p.y) % 256);
        }
        final source = await NativeFacePhotos.decode(image.encodePng(original));
        try {
          final crop = NativeFacePhotos.crop(source, .82, 1.5, .2, .8);
          final photo = await NativeFacePhotos.render(source, crop);
          final decoded = image.decodeJpg(photo.jpeg)!;
          expect(decoded.width, photo.width);
          expect(decoded.height, photo.height);
          expect(
            decoded.getPixel(20, 20).r.toInt(),
            closeTo((crop.left + 20).round() % 256, 5),
          );
          final profiles = await NativeFaceGallery.load();
          final template = profiles.singleWhere((p) => p.requiresPhotos);
          final bytes = await NativeFacePhotos.package(
            template,
            [photo],
            alignment: 1,
            scale: 2,
          );
          final config = NativeWatchFaceArchive.configuration(bytes);
          expect(config['customization']['content'], 'manual');
          expect(config['metrics']['origin'], 6);
          expect(config['metrics']['editedState'], 1);
          expect(config['metrics']['dateCreated'], isA<double>());
          expect(
            config['metrics'].containsKey('numberOfCompanionEdits'),
            false,
          );
          expect(config['metrics'].containsKey('dateLastEdited'), false);
          expect(
            jsonDecode(template.configurationJson).containsKey('metrics'),
            false,
          );
          final archive = ZipDecoder().decodeBytes(bytes);
          final manifest = utf8.decode(
            archive.findFile('Resources/Images.plist')!.content as List<int>,
          );
          expect(manifest, contains('<integer>2</integer>'));
          expect(manifest, contains('<key>preferredTimeLayout</key>'));
          expect(manifest, contains('<key>originalCrop</key>'));
          expect(archive.files.where((f) => f.name.endsWith('.jpg')).length, 1);
          expect(
            () => NativeFacePhoto(Uint8List(4), 20, 20).validate(),
            throwsFormatException,
          );
          for (final length in [999, 4000001]) {
            final jpeg = Uint8List(length)
              ..[0] = 0xff
              ..[1] = 0xd8;
            expect(
              () => NativeFacePhoto(jpeg, 20, 20).validate(),
              throwsFormatException,
            );
          }
          expect(NativeFacePhotos.package(template, []), throwsFormatException);
          const fixture = String.fromEnvironment('PHOTOS_NATIVE_FIXTURE');
          if (fixture.isNotEmpty) {
            await File(fixture).writeAsBytes(bytes);
          }
        } finally {
          source.dispose();
        }
      },
    );
  });

  group('NativePhotoCrop and NativePhotoCropView', () {
    test(
      'Pinch keeps the focal source pixel fixed at any viewport size',
      tags: ['unit'],
      () {
        for (final viewport in [const Size(100, 125), const Size(250, 312.5)]) {
          const before = NativePhotoCrop(aspect: .8);
          final focal = Offset(viewport.width * .3, viewport.height * .7);
          final next = before.transform(
            width: 1200,
            height: 1600,
            viewport: viewport,
            previousFocalPoint: focal,
            focalPoint: focal,
            scale: 2,
          );
          final a = before.rect(1200, 1600), b = next.rect(1200, 1600);
          expect(next.zoom, 2);
          expect(b.left + .3 * b.width, closeTo(a.left + .3 * a.width, 1e-8));
          expect(b.top + .7 * b.height, closeTo(a.top + .7 * a.height, 1e-8));
        }
      },
    );

    test(
      'Pan follows the finger and stays bounded across aspect ratios',
      tags: ['unit'],
      () {
        for (final size in [(1200, 1600), (1600, 500)]) {
          const before = NativePhotoCrop(zoom: 2);
          const viewport = Size(200, 250);
          final a = before.rect(size.$1, size.$2);
          final next = before.transform(
            width: size.$1,
            height: size.$2,
            viewport: viewport,
            previousFocalPoint: const Offset(100, 100),
            focalPoint: const Offset(120, 125),
            scale: 1,
          );
          final b = next.rect(size.$1, size.$2);
          expect(b.left, closeTo(a.left - a.width * .1, 1e-8));
          expect(b.top, closeTo(a.top - a.height * .1, 1e-8));
          var edge = next;
          for (var i = 0; i < 20; i++) {
            edge = edge.transform(
              width: size.$1,
              height: size.$2,
              viewport: viewport,
              previousFocalPoint: const Offset(100, 100),
              focalPoint: const Offset(-100, -100),
              scale: 2,
            );
          }
          final last = edge.rect(size.$1, size.$2);
          expect(edge.zoom, 4);
          expect(last.right, lessThanOrEqualTo(size.$1));
          expect(last.bottom, lessThanOrEqualTo(size.$2));
          expect(last.left, greaterThanOrEqualTo(0));
          expect(last.top, greaterThanOrEqualTo(0));
        }
      },
    );

    test(
      'Zoom boundaries allow immediate reversal and reject invalid input',
      tags: ['unit'],
      () {
        const before = NativePhotoCrop(zoom: 4);
        NativePhotoCrop update(
          double scale, {
          Size viewport = const Size(250, 300),
        }) => before.transform(
          width: 1000,
          height: 1300,
          viewport: viewport,
          previousFocalPoint: const Offset(125, 150),
          focalPoint: const Offset(125, 150),
          scale: scale,
        );
        expect(update(2).zoom, 4);
        expect(update(.5).zoom, 2);
        expect(update(.01).zoom, 1);
        expect(update(double.nan), same(before));
        expect(update(0), same(before));
        expect(update(1, viewport: Size.zero), same(before));
      },
    );

    testWidgets(
      'Pinch and drag repaint only the crop and disabled crop is inert',
      tags: ['widget'],
      (tester) async {
        final recorder = PictureRecorder();
        Canvas(recorder).drawColor(const Color(0xff304050), BlendMode.src);
        final picture = recorder.endRecording();
        final source = await tester.runAsync(() => picture.toImage(400, 600));
        picture.dispose();
        final controller = ValueNotifier(const NativePhotoCrop());
        var parentBuilds = 0;
        Widget show(bool enabled) => CupertinoApp(
          home: Builder(
            builder: (_) {
              parentBuilds++;
              return Center(
                child: SizedBox(
                  width: 200,
                  child: NativePhotoCropView(
                    source: source!,
                    controller: controller,
                    enabled: enabled,
                  ),
                ),
              );
            },
          ),
        );
        await tester.pumpWidget(show(true));
        final initialBuilds = parentBuilds;
        final center = tester.getCenter(find.byType(NativePhotoCropView));
        final a = await tester.startGesture(
          center - const Offset(30, 0),
          pointer: 1,
        );
        final b = await tester.startGesture(
          center + const Offset(30, 0),
          pointer: 2,
        );
        await tester.pump();
        await a.moveTo(center - const Offset(40, 0));
        await b.moveTo(center + const Offset(40, 0));
        await tester.pump();
        // Continue after the scale recognizer has accepted both pointers.
        await a.moveTo(center - const Offset(70, 0));
        await b.moveTo(center + const Offset(70, 0));
        await tester.pump();
        expect(controller.value.zoom, greaterThan(1));
        expect(parentBuilds, initialBuilds);
        await a.up();
        await b.up();
        await tester.pump();
        final beforeDrag = controller.value.x;
        await tester.drag(
          find.byType(NativePhotoCropView),
          const Offset(25, 0),
        );
        await tester.pump();
        expect(controller.value.x, lessThan(beforeDrag));
        expect(parentBuilds, initialBuilds);
        await tester.pumpWidget(show(false));
        final disabled = controller.value;
        await tester.drag(
          find.byType(NativePhotoCropView),
          const Offset(-25, 0),
        );
        await tester.pump();
        expect(controller.value, same(disabled));
        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox());
        controller.dispose();
        source!.dispose();
      },
    );
  });

  group('NativePhotosPlist', () {
    // Generated with Python plistlib (FMT_BINARY), independent of the Dart codec.
    final binary = base64.decode(
      'YnBsaXN0MDDVAQIDBAUGBwgJClRkYXRhVGRhdGVXaW50ZWdlclR0ZXh0VnZhbHVlc0MAAf8zQcg64YAAAAAT//////////hqAEgAZQBsAGwAbwAgA6kAINg83xmjCwwNCQgjP/QAAAAAAAAIExgdJSoxNT5HXGBhYgAAAAAAAAEBAAAAAAAAAA4AAAAAAAAAAAAAAAAAAABr',
    );

    test(
      'Binary metadata survives XML roundtrip including UTF16, data and dates',
      tags: ['unit'],
      () {
        final value = NativePhotosPlist.decode(binary) as Map;
        expect(value['text'], 'Hello Ω 🌙');
        expect(value['integer'], -8);
        expect(value['data'], [0, 1, 255]);
        expect(value['date'], DateTime.utc(2026, 10, 7));
        expect(value['values'], [true, false, 1.25]);
        expect(
          NativePhotosPlist.decode(NativePhotosPlist.encode(value)),
          value,
        );
      },
    );

    test(
      'Malformed lists are rejected before any replacement is constructed',
      tags: ['unit'],
      () {
        for (final bytes in [
          Uint8List(0),
          binary.sublist(0, 39),
          Uint8List(NativePhotosPlist.maxBytes + 1),
          Uint8List.fromList(
            utf8.encode(
              '<plist><dict><key>a</key><integer>1</integer><key>a</key><integer>2</integer></dict></plist>',
            ),
          ),
        ]) {
          expect(() => NativePhotosPlist.decode(bytes), throwsFormatException);
        }
        final bad = Uint8List.fromList(binary)..[binary.length - 25] = 0;
        expect(() => NativePhotosPlist.decode(bad), throwsFormatException);
        final offset = Uint8List.fromList(binary)..[binary.length - 1] = 255;
        expect(() => NativePhotosPlist.decode(offset), throwsFormatException);
        expect(
          () => NativePhotosPlist.encode({
            'date': DateTime.utc(2026, 10, 7, 0, 0, 0, 1),
          }),
          throwsFormatException,
        );
      },
    );
  });
}
