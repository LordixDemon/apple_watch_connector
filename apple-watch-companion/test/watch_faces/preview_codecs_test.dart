import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'package:crypto/crypto.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_preview.dart';
import 'package:apple_watch_companion/services/native_component_preview_codec.dart';
import 'package:apple_watch_companion/services/native_component_preview_image.dart';
import 'package:apple_watch_companion/services/native_component_previews.dart';
import 'package:apple_watch_companion/services/native_configured_previews.dart';
import 'package:apple_watch_companion/services/native_face_gallery.dart';
import 'package:apple_watch_companion/services/native_indexed_preview_codec.dart';
import 'package:apple_watch_companion/services/native_indexed_preview_image.dart';
import 'package:apple_watch_companion/services/native_preview_decode_queue.dart';
import '../support/bridge_fixtures.dart';
import '../support/native_preview_assets.dart';

Uint8List _indexedHeader(
  String magic, {
  int width = 2,
  int height = 2,
  int classes = 3,
}) {
  final bytes = Uint8List(16)..setRange(0, 4, ascii.encode(magic));
  bytes[4] = 1;
  bytes[5] = 2;
  ByteData.sublistView(bytes)
    ..setUint16(8, width, Endian.little)
    ..setUint16(10, height, Endian.little)
    ..setUint32(12, classes, Endian.little);
  return bytes;
}

({Uint8List frame, Uint8List map, Uint8List pixels, String digest})
_indexedFixture({
  List<int> indices = const [0, 1, 2, 0],
  List<int> palette = const [10, 20, 30, 255, 200, 50, 80, 128, 99, 98, 97, 0],
}) {
  final rawIndices = Uint8List(indices.length * 2);
  final view = ByteData.sublistView(rawIndices);
  for (var i = 0; i < indices.length; i++) {
    view.setUint16(i * 2, indices[i], Endian.little);
  }
  final map = Uint8List.fromList([
    ..._indexedHeader('NFPM'),
    ...zlib.encode(rawIndices),
  ]);
  // Explicit 2x2 reference, including straight alpha and transparent RGB.
  final pixels = Uint8List.fromList([
    10,
    20,
    30,
    255,
    200,
    50,
    80,
    128,
    99,
    98,
    97,
    0,
    10,
    20,
    30,
    255,
  ]);
  final frame = Uint8List.fromList([
    ..._indexedHeader('NFPT'),
    ...sha256.convert(map).bytes,
    ...sha256.convert(pixels).bytes,
    ...zlib.encode(palette),
  ]);
  return (
    frame: frame,
    map: map,
    pixels: pixels,
    digest: sha256.convert(frame).toString(),
  );
}

Uint8List _componentFixture({
  List<int> plane = const [0, 0],
  List<int> table = const [10, 20, 30, 128, 100, 80, 60],
}) {
  final p = zlib.encode(plane), t = zlib.encode(table);
  final header = Uint8List(24)..setRange(0, 4, ascii.encode('NFCP'));
  header[4] = 1;
  header[5] = 1;
  ByteData.sublistView(header)
    ..setUint16(8, 1, Endian.little)
    ..setUint16(10, 1, Endian.little)
    ..setUint32(12, 1, Endian.little)
    ..setUint32(16, p.length, Endian.little)
    ..setUint32(20, t.length, Endian.little);
  return Uint8List.fromList([...header, ...p, ...t]);
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('NativeIndexedPreviewCodec', () {
    test(
      'Factored pixels retain straight alpha and unknown transparent RGB',
      tags: ['unit'],
      () {
        final fixture = _indexedFixture();
        final decoded = NativeIndexedPreviewCodec.decode(
          fixture.frame,
          fixture.map,
          fixture.digest,
        );
        expect(decoded.width, 2);
        expect(decoded.height, 2);
        expect(decoded.rgba, fixture.pixels);
        expect(
          NativeIndexedPreviewCodec.mapDigest(fixture.frame),
          sha256.convert(fixture.map).toString(),
        );
        final displayed = NativeIndexedPreviewCodec.decode(
          fixture.frame,
          fixture.map,
          fixture.digest,
          premultiply: true,
        );
        expect(displayed.rgba, [
          10,
          20,
          30,
          255,
          100,
          25,
          40,
          128,
          0,
          0,
          0,
          0,
          10,
          20,
          30,
          255,
        ]);
        expect(
          NativeIndexedPreviewCodec.decode(
            fixture.frame,
            fixture.map,
            fixture.digest,
          ).rgba,
          fixture.pixels,
        ); // Shared source inputs were not modified.
      },
    );

    test(
      'Codec rejects corrupt identity, headers and pixel references',
      tags: ['unit'],
      () {
        final f = _indexedFixture();
        expect(
          () => NativeIndexedPreviewCodec.decode(f.frame, f.map, '0' * 64),
          throwsFormatException,
        );
        for (final offset in [0, 4, 5, 6, 8, 12, 16, 48]) {
          final bad = Uint8List.fromList(f.frame)..[offset] ^= 127;
          expect(
            () => NativeIndexedPreviewCodec.decode(
              bad,
              f.map,
              sha256.convert(bad).toString(),
            ),
            throwsFormatException,
            reason: 'header/hash offset $offset',
          );
        }
        final invalidIndex = _indexedFixture(indices: [0, 1, 3, 0]);
        expect(
          () => NativeIndexedPreviewCodec.decode(
            invalidIndex.frame,
            invalidIndex.map,
            invalidIndex.digest,
          ),
          throwsFormatException,
        );
        final wrongPixels = _indexedFixture(
          palette: [11, 20, 30, 255, 200, 50, 80, 128, 99, 98, 97, 0],
        );
        expect(
          () => NativeIndexedPreviewCodec.decode(
            wrongPixels.frame,
            wrongPixels.map,
            wrongPixels.digest,
          ),
          throwsFormatException,
        );
      },
    );

    test(
      'Compressed input cannot exceed declared buffers or allocation bounds',
      tags: ['unit'],
      () {
        for (final f in [
          _indexedFixture(indices: [0, 1, 2]),
          _indexedFixture(indices: List.filled(4096, 0)),
          _indexedFixture(palette: [1, 2, 3]),
          _indexedFixture(palette: List.filled(4096, 0)),
        ]) {
          expect(
            () => NativeIndexedPreviewCodec.decode(f.frame, f.map, f.digest),
            throwsFormatException,
          );
        }
        expect(
          () => NativeIndexedPreviewCodec.mapDigest(Uint8List(80)),
          throwsFormatException,
        );
        expect(
          () => NativeIndexedPreviewCodec.mapDigest(
            Uint8List(NativeIndexedPreviewCodec.maxEncodedBytes + 1),
          ),
          throwsFormatException,
        );
        final f = _indexedFixture();
        for (final size in [(0, 2), (1025, 2), (1024, 1024)]) {
          final bad = Uint8List.fromList(f.frame);
          ByteData.sublistView(bad)
            ..setUint16(8, size.$1, Endian.little)
            ..setUint16(10, size.$2, Endian.little);
          expect(
            () => NativeIndexedPreviewCodec.mapDigest(bad),
            throwsFormatException,
          );
        }
      },
    );
  });

  group('NativeIndexedPreviewImage', () {
    test(
      'Provider creates the requested thumbnail and caches by immutable size',
      tags: ['unit', 'assets'],
      () async {
        final asset = await sampleIndexedPreviewAsset();
        final provider = NativeIndexedPreviewImage(asset, cacheWidth: 54);
        expect(provider, NativeIndexedPreviewImage(asset, cacheWidth: 54));
        expect(
          provider,
          isNot(NativeIndexedPreviewImage(asset, cacheWidth: 108)),
        );
        final stream = provider.resolve(ImageConfiguration.empty);
        final ready = Completer<ImageInfo>();
        final listener = ImageStreamListener((info, synchronous) {
          if (!ready.isCompleted) ready.complete(info.clone());
        }, onError: ready.completeError);
        stream.addListener(listener);
        try {
          final image = await ready.future.timeout(const Duration(seconds: 15));
          try {
            expect(image.image.width, 54);
            expect(image.image.height, (54 * 514 / 422).floor());
            expect(image.scale, 1);
          } finally {
            image.dispose();
          }
        } finally {
          stream.removeListener(listener);
          await provider.evict();
        }
      },
    );

    test(
      'Invalid keys fail asynchronously without poisoning the image cache',
      tags: ['unit'],
      () async {
        for (final provider in [
          const NativeIndexedPreviewImage('../outside.nfp', cacheWidth: 54),
          NativeIndexedPreviewImage(
            'assets/native_faces/configured_previews/${'a' * 64}.nfp',
            cacheWidth: 0,
          ),
        ]) {
          final ready = Completer<void>();
          final stream = provider.resolve(ImageConfiguration.empty);
          final listener = ImageStreamListener((_, _) {
            ready.completeError(
              StateError('Invalid preview produced an image'),
            );
          }, onError: (error, stack) => ready.completeError(error, stack));
          stream.addListener(listener);
          try {
            await expectLater(ready.future, throwsFormatException);
            await flushMicrotasks();
            expect(
              PaintingBinding.instance.imageCache.containsKey(provider),
              isFalse,
            );
          } finally {
            stream.removeListener(listener);
          }
        }
      },
    );
  });

  group('NativeComponentPreviewCodec and sharded metadata', () {
    test(
      'Native role basis preserves premultiplied alpha and all fixed channels',
      tags: ['unit'],
      () {
        final data = _componentFixture();
        final before = Uint8List.fromList(_componentFixture());
        final decoded = NativeComponentPreviewCodec.decode(
          data,
          sha256.convert(data).toString(),
          [.5, .25, 1],
        );
        expect(decoded.rgba, [60, 40, 90, 128]);
        expect(data, before);
      },
    );

    test(
      'Rejects identity, palette, expanded size, index and alpha violations',
      tags: ['unit'],
      () {
        void fails(
          Uint8List data, {
          List<double> colors = const [1, 1, 1],
          String? digest,
        }) {
          expect(
            () => NativeComponentPreviewCodec.decode(
              data,
              digest ?? sha256.convert(data).toString(),
              colors,
            ),
            throwsFormatException,
          );
        }

        fails(_componentFixture(), digest: '0' * 64);
        fails(_componentFixture(), colors: [double.nan, 0, 0]);
        fails(_componentFixture(), colors: [-.1, 0, 0]);
        fails(_componentFixture(), colors: [1, 0]);
        fails(_componentFixture(plane: [1, 0]));
        fails(_componentFixture(table: [100, 20, 30, 128, 100, 80, 60]));
        fails(_componentFixture(plane: List.filled(65536, 0)));
        final header = _componentFixture();
        ByteData.sublistView(header).setUint16(8, 1025, Endian.little);
        fails(header);
      },
    );

    test(
      'Half-byte conversion retains the adjacent lower double',
      tags: ['unit'],
      () {
        final data = _componentFixture(table: [0, 0, 0, 255, 1, 1, 1]);
        final decoded = NativeComponentPreviewCodec.decode(
          data,
          sha256.convert(data).toString(),
          [.49999999999999994, .5, .5000000000000001],
        );
        expect(decoded.rgba, [0, 1, 1, 255]);
      },
    );

    test(
      'Only complete proven native style identities accept canonical fractions',
      tags: ['unit', 'assets'],
      () async {
        final definitions = NativeComponentPreviews.decodeManifest(
          await rootBundle.loadString(
            'assets/native_faces/component_previews/catalog.json',
          ),
        );
        NativeComponentPreviewRequest? resolve(
          Map<String, dynamic> custom, {
          String family = 'type:activity analog rich',
        }) => NativeComponentPreviews.resolve(family, {
          'customization': custom,
        }, entries: definitions);
        final detailed = resolve({
          'detail': 'detailed',
          'color': 'standard.plum:0.37',
        })!;
        final rings = resolve({
          'detail': 'simple',
          'color': 'standard.plum:0.37',
        })!;
        expect(detailed.asset, isNot(rings.asset));
        expect(
          detailed.colors,
          isNot(
            resolve({
              'detail': 'detailed',
              'color': 'standard.plum:0.64',
            })!.colors,
          ),
        );
        expect(() => detailed.colors.add(1), throwsUnsupportedError);
        for (final token in [
          'standard.plum:0.5',
          'standard.plum:0.50',
          'standard.plum:1.01',
          'standard.plum:NaN',
          'future-color',
        ]) {
          expect(resolve({'detail': 'detailed', 'color': token}), isNull);
        }
        expect(
          resolve({'detail': 'future', 'color': 'standard.plum:0.37'}),
          isNull,
        );
        expect(
          resolve({
            'detail': 'detailed',
            'color': 'standard.plum:0.37',
            'unknown': 1,
          }),
          isNull,
        );
        expect(
          resolve({
            'detail': 'detailed',
            'color': 'standard.plum:0.37',
          }, family: 'type:unknown'),
          isNull,
        );
      },
    );

    test(
      'Pure-white native scheme is isolated to its captured endpoint',
      tags: ['unit', 'assets'],
      () async {
        final entries = NativeComponentPreviews.decodeManifest(
          await rootBundle.loadString(
            'assets/native_faces/component_previews/catalog.json',
          ),
        );
        for (final definition in entries.values.where(
          (d) => d.base == 'standard.gray',
        )) {
          expect(definition.percentColors.keys, [0]);
          final branch = definition.percentColors[0]!;
          expect(branch.any((c) => c != 0 && c != 1 && c != .15), isTrue);
        }
        final source =
            jsonDecode(
                  await rootBundle.loadString(
                    'assets/native_faces/component_previews/catalog.json',
                  ),
                )
                as Map;
        final row = Map<String, dynamic>.from(
          (source['entries'] as Map).values.first,
        );
        for (final invalid in [
          {'00': []},
          {'101': []},
          {
            '0': [
              [1, 1, 1, 0],
            ],
          },
        ]) {
          expect(
            () => NativeComponentPreviewDefinition.fromJson({
              ...row,
              'percentColors': invalid,
            }),
            throwsFormatException,
          );
        }
      },
    );

    test(
      'Indexed and component decode queue never exceeds two simultaneous tasks',
      tags: ['unit'],
      () async {
        final queue = NativePreviewDecodeQueue();
        final first = Completer<int>(),
            second = Completer<int>(),
            third = Completer<int>();
        final a = queue.run(() => first.future),
            b = queue.run(() => second.future),
            c = queue.run(() => third.future);
        expect(queue.active, 2);
        expect(queue.pending, 1);
        first.complete(1);
        expect(await a, 1);
        await flushMicrotasks();
        expect(queue.active, 2);
        expect(queue.pending, 0);
        second.complete(2);
        third.complete(3);
        expect(await b, 2);
        expect(await c, 3);
        await flushMicrotasks();
        expect(queue.active, 0);
      },
    );

    test(
      'Sharded v2 NFCP records validate integrity, isolate fixed colors, and decode continuous shades',
      tags: ['unit'],
      () {
        final nfcDigest = 'a' * 64;
        final nfcLeaf = '$nfcDigest.nfc';
        final fixedKey = 'ab${'1' * 62}';
        final shadeKey = 'ab${'2' * 62}';
        final shardMap = {
          'version': 2,
          'prefix': 'ab',
          'assets': [nfcLeaf],
          'entries': {
            fixedKey: {
              'f': 'color',
              'b': 'fixed.blue',
              'a': 0,
              'r': 1,
              'c': [0.1, 0.4, 0.9],
            },
            shadeKey: {
              'f': 'color',
              'b': 'standard.orange',
              'a': 0,
              'r': 1,
              's': [
                [
                  [1.0, 0.8, 0.6],
                  [1.0, 0.5, 0.2],
                  [0.6, 0.2, 0.0],
                ],
              ],
              'p': {
                '0': [1.0, 1.0, 1.0],
              },
            },
          },
        };
        final raw = Uint8List.fromList(utf8.encode(jsonEncode(shardMap)));
        final digest = sha256.convert(raw).toString();
        final decoded = NativeComponentPreviews.decodeShard(
          raw,
          expectedPrefix: 'ab',
          expectedSha256: digest,
          expectedCount: 2,
          expectedBytes: raw.length,
        );
        expect(decoded, hasLength(2));
        final fixedDef = decoded[fixedKey]!;
        expect(fixedDef.fixedColors, [0.1, 0.4, 0.9]);
        expect(fixedDef.palettes, isEmpty);
        final shadeDef = decoded[shadeKey]!;
        expect(shadeDef.fixedColors, isNull);
        expect(shadeDef.palettes, hasLength(1));
        expect(shadeDef.percentColors[0], [1.0, 1.0, 1.0]);
        // Fixed record rejects shade fractions; shade record rejects noncanonical :0.50
        expect(
          NativeComponentPreviews.resolve('type:test', {
            'customization': {'color': 'fixed.blue:0.25'},
          }, entries: decoded),
          isNull,
        );
        // Integrity failures are rejected
        expect(
          () => NativeComponentPreviews.decodeShard(
            raw,
            expectedPrefix: 'ab',
            expectedSha256: '0' * 64,
            expectedCount: 2,
            expectedBytes: raw.length,
          ),
          throwsFormatException,
        );
        expect(
          () => NativeComponentPreviews.decodeShard(
            raw,
            expectedPrefix: 'cd',
            expectedSha256: digest,
            expectedCount: 2,
            expectedBytes: raw.length,
          ),
          throwsFormatException,
        );
        expect(
          () => NativeComponentPreviewDefinition.fromShardJson(
            {
              'f': 'color',
              'b': 'bad',
              'a': 0,
              'r': 1,
              'c': [0.1, 0.2, 0.3],
              's': [
                [
                  [0.0, 0.0, 0.0],
                  [0.5, 0.5, 0.5],
                  [1.0, 1.0, 1.0],
                ],
              ],
            },
            [nfcLeaf],
          ),
          throwsFormatException,
        );
      },
    );
  });

  group('NativeComponentPreviewImage and routing', () {
    test(
      'Component worker decodes a scaled native image and caches by palette and size',
      tags: ['unit', 'assets'],
      () async {
        final entries = NativeComponentPreviews.decodeManifest(
          await rootBundle.loadString(
            'assets/native_faces/component_previews/catalog.json',
          ),
        );
        NativeComponentPreviewRequest request(int percent) =>
            NativeComponentPreviews.resolve('type:activity analog rich', {
              'customization': <String, dynamic>{
                'detail': 'detailed',
                'color': 'standard.plum:${(percent / 100).toStringAsFixed(2)}',
              },
            }, entries: entries)!;
        final provider = NativeComponentPreviewImage(
          request(37),
          cacheWidth: 108,
        );
        expect(
          provider,
          NativeComponentPreviewImage(request(37), cacheWidth: 108),
        );
        expect(
          provider,
          isNot(NativeComponentPreviewImage(request(64), cacheWidth: 108)),
        );
        expect(
          provider,
          isNot(NativeComponentPreviewImage(request(37), cacheWidth: 216)),
        );
        final ready = Completer<ImageInfo>();
        final stream = provider.resolve(ImageConfiguration.empty);
        final listener = ImageStreamListener((info, _) {
          if (!ready.isCompleted) ready.complete(info.clone());
        }, onError: ready.completeError);
        stream.addListener(listener);
        try {
          final image = await ready.future.timeout(const Duration(seconds: 15));
          try {
            expect(image.image.width, 108);
            expect(image.image.height, (108 * 514 / 422).floor());
          } finally {
            image.dispose();
          }
        } finally {
          stream.removeListener(listener);
          await provider.evict();
        }
      },
    );

    testWidgets(
      'Component image and caption never resolve the static snapshot catalog',
      tags: ['widget', 'assets'],
      (tester) async {
        final templates = await tester.runAsync(NativeFaceGallery.load);
        final template = templates!.singleWhere(
          (t) => t.family == 'type:activity analog rich',
        );
        final config = <String, dynamic>{
          'customization': <String, dynamic>{
            'detail': 'detailed',
            'color': 'standard.red:0.41',
          },
        };
        final key = NativeConfiguredPreviews.keyFor(template.family, config)!;
        expect(NativeConfiguredPreviews.catalog.isResolved(key), isFalse);
        final before = NativeConfiguredPreviews.catalog.memoEntryCount;
        await tester.pumpWidget(
          CupertinoApp(
            home: Column(
              children: [
                NativeFacePreview(template: template, configuration: config),
                NativeFacePreviewCaption(
                  template: template,
                  configuration: config,
                ),
              ],
            ),
          ),
        );
        expect(find.byType(NativePreviewAssetResolver), findsNothing);
        expect(
          tester.widget<Image>(find.byType(Image)).image,
          isA<NativeComponentPreviewImage>(),
        );
        expect(find.text('Style preview'), findsOneWidget);
        expect(NativeConfiguredPreviews.catalog.memoEntryCount, before);
        expect(NativeConfiguredPreviews.catalog.isResolved(key), isFalse);
        await tester.pumpWidget(const SizedBox());
      },
    );
  });
}
