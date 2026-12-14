import 'dart:async';
import 'dart:convert';
import 'package:crypto/crypto.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart' show Slider;
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/models/native_face_collection.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_editor_helpers.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_editor_screen.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_pigment_section.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_preview.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_preview_layers.dart';
import 'package:apple_watch_companion/services/native_complication_choices.dart';
import 'package:apple_watch_companion/services/native_complication_presentation.dart';
import 'package:apple_watch_companion/services/native_complication_visuals.dart';
import 'package:apple_watch_companion/services/native_component_preview_codec.dart';
import 'package:apple_watch_companion/services/native_component_preview_image.dart';
import 'package:apple_watch_companion/services/native_component_previews.dart';
import 'package:apple_watch_companion/services/native_configured_previews.dart';
import 'package:apple_watch_companion/services/native_face_gallery.dart';
import 'package:apple_watch_companion/services/native_gallery_collections.dart';
import 'package:apple_watch_companion/services/native_indexed_preview_codec.dart';
import 'package:apple_watch_companion/services/native_indexed_preview_image.dart';
import 'package:apple_watch_companion/services/native_intent_identity.dart';
import 'package:apple_watch_companion/services/native_intent_variants.dart';
import 'package:apple_watch_companion/services/native_pigment_favorites.dart';
import 'package:apple_watch_companion/services/native_preview_catalog.dart';
import 'package:apple_watch_companion/services/native_preview_decode_queue.dart';
import 'package:apple_watch_companion/services/native_preview_worker_pool.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import '../support/bridge_fixtures.dart';
import '../support/fake_watch_face_api.dart';
import '../support/native_preview_assets.dart';

Uint8List _jsonBytes(Object value) =>
    Uint8List.fromList(utf8.encode(jsonEncode(value)));

String _prefixKey(String prefix) => prefix + 'a' * 62;

String _prefixImage(String prefix) =>
    'assets/native_faces/configured_previews/${_prefixKey(prefix)}.nfp';

String _makeKey(String prefix, String suffixChar) => prefix + suffixChar * 62;

String _makeImage(String key) =>
    'assets/native_faces/configured_previews/$key.nfp';

class _CatalogFixture {
  final files = <String, Uint8List>{};
  final shards = <String, NativePreviewShard>{};

  _CatalogFixture(List<String> prefixes) {
    final references = <String, Object>{};
    for (final prefix in prefixes) {
      final data = _jsonBytes({
        'version': 1,
        'prefix': prefix,
        'entries': {_prefixKey(prefix): _prefixImage(prefix)},
      });
      final asset =
          'assets/native_faces/configured_preview_indexes/${sha256.convert(data)}.json';
      files[asset] = data;
      references[prefix] = {'asset': asset, 'count': 1, 'bytes': data.length};
      shards[prefix] = NativePreviewShard(prefix, asset, 1, data.length);
    }
    files[nativePreviewManifestAsset] = _jsonBytes({
      'version': 3,
      'locale': 'en_US',
      'blankComplications': true,
      'shards': references,
    });
  }
}

class _DirectNativeBundle extends CachingAssetBundle {
  final requested = <String>[];

  @override
  Future<ByteData> load(String key) {
    requested.add(key);
    if (key.startsWith('AssetManifest.')) {
      throw StateError('Fixed native images must not load the asset manifest');
    }
    return rootBundle.load(key);
  }
}

void _expectValidPremultipliedAlpha(Uint8List rgba) {
  for (var i = 0; i < rgba.length; i += 4) {
    final a = rgba[i + 3];
    expect(rgba[i], lessThanOrEqualTo(a), reason: 'R > A at pixel ${i ~/ 4}');
    expect(
      rgba[i + 1],
      lessThanOrEqualTo(a),
      reason: 'G > A at pixel ${i ~/ 4}',
    );
    expect(
      rgba[i + 2],
      lessThanOrEqualTo(a),
      reason: 'B > A at pixel ${i ~/ 4}',
    );
  }
}

Future<({String mapDigest, String frameAsset1, String frameAsset2})>
_findTwoFramesSharingMap() async {
  final byMap = <String, List<String>>{};
  final seen = <String>{};

  Future<({String mapDigest, String frameAsset1, String frameAsset2})?> scan(
    Iterable<String> assets,
  ) async {
    for (final asset in assets) {
      if (!asset.endsWith('.nfp') || !seen.add(asset)) continue;
      final frame = Uint8List.sublistView(await rootBundle.load(asset));
      final mapDigest = NativeIndexedPreviewCodec.mapDigest(frame);
      final list = byMap.putIfAbsent(mapDigest, () => []);
      list.add(asset);
      if (list.length >= 2) {
        return (
          mapDigest: mapDigest,
          frameAsset1: list[0],
          frameAsset2: list[1],
        );
      }
    }
    return null;
  }

  final fromShard00 = await scan(await sampleIndexedPreviewAssets(64));
  if (fromShard00 != null) return fromShard00;

  final index = await nativePreviewIndex();
  for (final entry in index.shards.entries) {
    if (entry.key == '00') continue;
    final shardEntries = decodeNativePreviewShard(
      NativePreviewShardRequest(
        entry.value,
        Uint8List.sublistView(await rootBundle.load(entry.value.asset)),
      ),
    );
    final match = await scan(shardEntries.values);
    if (match != null) return match;
  }
  throw StateError('No two .nfp frames share an .nfpm map');
}

Future<void> _drainPreviewQueue(WidgetTester tester) async {
  while (NativePreviewDecodeQueue.shared.active > 0 ||
      NativePreviewDecodeQueue.shared.pending > 0) {
    await tester.runAsync(
      () => Future<void>.delayed(const Duration(milliseconds: 10)),
    );
    await tester.pump();
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('NativePreviewCatalog', () {
    test(
      'Root loading reads no shards; isolate checks exact identity and membership',
      tags: ['unit'],
      () async {
        final fixture = _CatalogFixture(['00', '01']);
        final reads = <String>[];
        final catalog = NativePreviewCatalog(
          loadAsset: (asset) async {
            reads.add(asset);
            return fixture.files[asset]!;
          },
        );
        await catalog.load();
        expect(reads, [nativePreviewManifestAsset]);
        expect(catalog.peek(_prefixKey('00')), isNull);
        expect(await catalog.resolve(_prefixKey('00')), _prefixImage('00'));
        expect(reads.length, 2);
        expect(catalog.cachedShardCount, 1);
        expect(
          await compute(
            decodeNativePreviewShard,
            NativePreviewShardRequest(
              fixture.shards['00']!,
              fixture.files[fixture.shards['00']!.asset]!,
            ),
          ),
          {_prefixKey('00'): _prefixImage('00')},
        );
      },
    );

    test(
      'Coalesces concurrent prefix reads and caps active jobs at two',
      tags: ['unit'],
      () async {
        final fixture = _CatalogFixture(['00', '01', '02']);
        final gates = <String, Completer<Uint8List>>{};
        final catalog = NativePreviewCatalog(
          loadAsset: (asset) async {
            if (asset == nativePreviewManifestAsset) {
              return fixture.files[asset]!;
            }
            return (gates[asset] = Completer<Uint8List>()).future;
          },
        );
        await catalog.load();
        final first = List.generate(
          20,
          (_) => catalog.resolve(_prefixKey('00')),
        );
        final second = catalog.resolve(_prefixKey('01'));
        final third = catalog.resolve(_prefixKey('02'));
        await Future<void>.delayed(Duration.zero);
        expect(gates.length, 2);
        expect(catalog.activeLoads, 2);
        expect(catalog.pendingLoads, 1);
        final zero = fixture.shards['00']!.asset;
        gates[zero]!.complete(fixture.files[zero]);
        expect(await Future.wait(first), List.filled(20, _prefixImage('00')));
        await Future<void>.delayed(Duration.zero);
        expect(gates.length, 3);
        for (final prefix in ['01', '02']) {
          final asset = fixture.shards[prefix]!.asset;
          gates[asset]!.complete(fixture.files[asset]);
        }
        expect(await second, _prefixImage('01'));
        expect(await third, _prefixImage('02'));
        expect(catalog.activeLoads, 0);
        expect(catalog.pendingLoads, 0);
      },
    );

    test(
      'Evicts encoded metadata, keeps bounded resolved paths and known misses',
      tags: ['unit'],
      () async {
        final fixture = _CatalogFixture(['00', '01', '02']);
        var reads = 0;
        final catalog = NativePreviewCatalog(
          maxCachedShards: 1,
          maxCachedBytes: 2048,
          maxMemoEntries: 2,
          loadAsset: (asset) async {
            reads++;
            return fixture.files[asset]!;
          },
        );
        final retained = await catalog.resolve(_prefixKey('00'));
        await catalog.resolve(_prefixKey('01'));
        expect(catalog.cachedShardCount, 1);
        expect(catalog.cachedEncodedBytes, lessThanOrEqualTo(2048));
        expect(catalog.peek(_prefixKey('00')), retained);
        final before = reads;
        expect(await catalog.resolve(_prefixKey('00')), retained);
        expect(reads, before);
        final absent = '01${'b' * 62}';
        expect(await catalog.resolve(absent), isNull);
        expect(catalog.isResolved(absent), isTrue);
        await catalog.resolve(_prefixKey('02'));
        expect(catalog.memoEntryCount, lessThanOrEqualTo(2));
        expect(retained, _prefixImage('00'));
        expect(await catalog.resolve(_prefixKey('ff')), isNull);
        expect(catalog.peek('invalid'), isNull);
        expect(catalog.isResolved('invalid'), isTrue);
      },
    );

    test(
      'Corrupt shard fails closed and a subsequent valid read can retry',
      tags: ['unit'],
      () async {
        final fixture = _CatalogFixture(['00']);
        var corrupt = true;
        final catalog = NativePreviewCatalog(
          loadAsset: (asset) async {
            final data = fixture.files[asset]!;
            return asset != nativePreviewManifestAsset && corrupt
                ? (Uint8List.fromList(data)..[0] ^= 1)
                : data;
          },
        );
        await expectLater(
          catalog.resolve(_prefixKey('00')),
          throwsFormatException,
        );
        expect(catalog.isResolved(_prefixKey('00')), isFalse);
        expect(catalog.activeLoads, 0);
        corrupt = false;
        expect(await catalog.resolve(_prefixKey('00')), _prefixImage('00'));
      },
    );

    test(
      'Refuses wrong prefix, count, version, managed path and byte size',
      tags: ['unit'],
      () {
        final fixture = _CatalogFixture(['00']);
        final reference = fixture.shards['00']!;
        final original = fixture.files[reference.asset]!;
        for (final value in [
          {
            'version': 2,
            'prefix': '00',
            'entries': {_prefixKey('00'): _prefixImage('00')},
          },
          {
            'version': 1,
            'prefix': '01',
            'entries': {_prefixKey('00'): _prefixImage('00')},
          },
          {
            'version': 1,
            'prefix': '00',
            'entries': {_prefixKey('01'): _prefixImage('01')},
          },
          {
            'version': 1,
            'prefix': '00',
            'entries': {_prefixKey('00'): '../outside.nfp'},
          },
          {'version': 1, 'prefix': '00', 'entries': {}},
        ]) {
          final data = _jsonBytes(value);
          final ref = NativePreviewShard(
            '00',
            'assets/native_faces/configured_preview_indexes/${sha256.convert(data)}.json',
            1,
            data.length,
          );
          expect(
            () =>
                decodeNativePreviewShard(NativePreviewShardRequest(ref, data)),
            throwsFormatException,
          );
        }
        expect(
          () => decodeNativePreviewShard(
            NativePreviewShardRequest(
              NativePreviewShard('00', reference.asset, 1, original.length + 1),
              original,
            ),
          ),
          throwsFormatException,
        );
        final root =
            jsonDecode(utf8.decode(fixture.files[nativePreviewManifestAsset]!))
                as Map;
        (root['shards'] as Map)['00']['asset'] = '../outside.json';
        expect(
          () => NativePreviewIndex.decode(_jsonBytes(root)),
          throwsFormatException,
        );
        root['version'] = 4;
        expect(
          () => NativePreviewIndex.decode(_jsonBytes(root)),
          throwsFormatException,
        );
        expect(
          () => NativePreviewIndex.decode(Uint8List(2 * 1024 * 1024 + 1)),
          throwsFormatException,
        );
      },
    );

    testWidgets(
      'Rapid changes and disposal cannot show an older selected style',
      tags: ['widget'],
      (tester) async {
        final fixture = _CatalogFixture(['00', '01', '02']);
        final gates = <String, Completer<Uint8List>>{};
        final catalog = NativePreviewCatalog(
          loadAsset: (asset) async {
            if (asset == nativePreviewManifestAsset) {
              return fixture.files[asset]!;
            }
            return (gates[asset] = Completer<Uint8List>()).future;
          },
        );
        await catalog.load();
        Future<void> show(String prefix) => tester.pumpWidget(
          CupertinoApp(
            home: NativePreviewAssetResolver(
              configurationKey: _prefixKey(prefix),
              catalog: catalog,
              builder: (_, asset) => Text(asset ?? 'Unresolved'),
            ),
          ),
        );
        await show('00');
        await show('01');
        final one = fixture.shards['01']!.asset;
        gates[one]!.complete(fixture.files[one]);
        await catalog.resolve(_prefixKey('01'));
        await tester.pump();
        expect(find.text(_prefixImage('01')), findsOneWidget);
        final zero = fixture.shards['00']!.asset;
        gates[zero]!.complete(fixture.files[zero]);
        await catalog.resolve(_prefixKey('00'));
        await tester.pump();
        expect(find.text(_prefixImage('01')), findsOneWidget);
        expect(find.text(_prefixImage('00')), findsNothing);
        await show('02');
        expect(find.text(_prefixImage('01')), findsNothing);
        await tester.pumpWidget(const SizedBox());
        final two = fixture.shards['02']!.asset;
        gates[two]!.complete(fixture.files[two]);
        await catalog.resolve(_prefixKey('02'));
        await tester.pump();
        expect(tester.takeException(), isNull);
      },
    );
  });

  group('NativeConfiguredPreviews', () {
    test(
      'Absent native customization resolves the empty style, malformed does not',
      tags: ['unit'],
      () {
        final configuration = <String, dynamic>{'face type': 'solar'};
        expect(
          NativeConfiguredPreviews.keyFor('type:solar', configuration),
          NativeConfiguredPreviews.configurationKey('type:solar', {}),
        );
        expect(configuration.containsKey('customization'), isFalse);
        expect(NativeConfiguredPreviews.keyFor('type:solar', null), isNull);
        for (final value in [null, [], 'unknown']) {
          expect(
            NativeConfiguredPreviews.keyFor('type:solar', {
              ...configuration,
              'customization': value,
            }),
            isNull,
          );
        }
      },
    );

    test(
      'Preview catalog decoder runs as a pure isolate worker',
      tags: ['unit'],
      () async {
        final entries = {
          'a' * 64: 'assets/native_faces/configured_previews/${'b' * 64}.webp',
        };
        final bytes = Uint8List.fromList(
          utf8.encode(
            jsonEncode({
              'version': 1,
              'locale': 'en_US',
              'blankComplications': true,
              'entries': entries,
            }),
          ),
        );
        final before = Uint8List.fromList(bytes);
        expect(
          await compute(NativeConfiguredPreviews.decodeManifest, bytes),
          entries,
        );
        expect(bytes, before);
      },
    );

    test(
      'Worker refuses malformed, oversized and incompatible catalog data',
      tags: ['unit'],
      () {
        expect(
          () => NativeConfiguredPreviews.decodeManifest(
            Uint8List(2 * 1024 * 1024 + 1),
          ),
          throwsFormatException,
        );
        expect(
          () => NativeConfiguredPreviews.decodeManifest(
            Uint8List.fromList([255]),
          ),
          throwsFormatException,
        );
        for (final value in [
          [],
          {'version': 1, 'locale': 'ru_UA', 'entries': {}},
          {
            'version': 1,
            'locale': 'en_US',
            'blankComplications': false,
            'entries': {},
          },
          {
            'version': 1,
            'locale': 'en_US',
            'blankComplications': true,
            'entries': {'a' * 64: '../outside.webp'},
          },
        ]) {
          expect(
            () => NativeConfiguredPreviews.decodeManifest(
              Uint8List.fromList(utf8.encode(jsonEncode(value))),
            ),
            throwsFormatException,
          );
        }
      },
    );

    test(
      'Version two routes only managed indexed frames, preserving version one',
      tags: ['unit'],
      () {
        Uint8List bytes(int version, String asset) => Uint8List.fromList(
          utf8.encode(
            jsonEncode({
              'version': version,
              'locale': 'en_US',
              'blankComplications': true,
              'entries': {'a' * 64: asset},
            }),
          ),
        );
        final indexed =
            'assets/native_faces/configured_previews/${'b' * 64}.nfp';
        expect(NativeConfiguredPreviews.decodeManifest(bytes(2, indexed)), {
          'a' * 64: indexed,
        });
        expect(
          () => NativeConfiguredPreviews.decodeManifest(bytes(1, indexed)),
          throwsFormatException,
        );
        for (final asset in [
          indexed.replaceAll('.nfp', '.nfpm'),
          '../outside.nfp',
        ]) {
          expect(
            () => NativeConfiguredPreviews.decodeManifest(bytes(2, asset)),
            throwsFormatException,
          );
        }
      },
    );

    test(
      'Canonical key ignores JSON order and preserves every native style field',
      tags: ['unit'],
      () {
        final a = NativeConfiguredPreviews.configurationKey('bundle:example', {
          'style': 'analog',
          'color': 'orange',
        });
        final b = NativeConfiguredPreviews.configurationKey('bundle:example', {
          'color': 'orange',
          'style': 'analog',
        });
        expect(a, b);
        expect(
          NativeConfiguredPreviews.configurationKey('bundle:other', {
            'color': 'orange',
            'style': 'analog',
          }),
          isNot(a),
        );
        expect(
          NativeConfiguredPreviews.configurationKey('bundle:example', {
            'color': 'green',
            'style': 'analog',
          }),
          isNot(a),
        );
        expect(
          NativeConfiguredPreviews.configurationKey('bundle:example', {
            'color': 'orange',
            'style': 'analog',
            'future-field': 'opaque',
          }),
          isNot(a),
        );
      },
    );

    test(
      'Catalog refuses traversal, mismatched filenames and excessive entries',
      tags: ['unit'],
      () {
        final key = 'a' * 64;
        expect(
          () =>
              NativeConfiguredPreviews.decodeEntries({key: '../../image.webp'}),
          throwsFormatException,
        );
        expect(
          () => NativeConfiguredPreviews.decodeEntries({
            key: 'assets/native_faces/configured_previews/not-a-hash.webp',
          }),
          throwsFormatException,
        );
        expect(
          () => NativeConfiguredPreviews.decodeEntries({
            'not-a-key': 'image.webp',
          }),
          throwsFormatException,
        );
      },
    );

    testWidgets(
      'Default native sample loads directly without a global asset manifest',
      tags: ['widget', 'assets'],
      (tester) async {
        final templates = await tester.runAsync(NativeFaceGallery.load);
        final template = templates!.firstWhere((t) => !t.requiresPhotos);
        final bundle = _DirectNativeBundle();
        await tester.pumpWidget(
          DefaultAssetBundle(
            bundle: bundle,
            child: CupertinoApp(home: NativeFacePreview(template: template)),
          ),
        );
        final image = tester.widget<Image>(find.byType(Image));
        await tester.runAsync(
          () => precacheImage(image.image, tester.element(find.byType(Image))),
        );
        expect(bundle.requested, contains(template.previewAsset));
        expect(
          bundle.requested.where((k) => k.startsWith('AssetManifest.')),
          isEmpty,
        );
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'A component shade preserves SUBDIALS, updates its image and keeps the draft',
      tags: ['widget', 'assets'],
      (tester) async {
        final profiles = await tester.runAsync(NativeFaceGallery.load);
        final template = profiles!.singleWhere(
          (p) => p.title('en') == 'Activity Analog',
        );
        final configuration =
            jsonDecode(template.configurationJson) as Map<String, dynamic>;
        final customization = configuration['customization'] as Map;
        customization['detail'] = 'detailed';
        customization['color'] = 'standard.plum';
        Future<void> show() async {
          await tester.runAsync(
            () => NativeConfiguredPreviews.resolve(
              template.family,
              configuration,
            ),
          );
          await tester.pumpWidget(
            CupertinoApp(
              home: Column(
                children: [
                  NativeFacePreview(
                    template: template,
                    configuration: configuration,
                    width: 112,
                  ),
                  NativeFacePreviewCaption(
                    template: template,
                    configuration: configuration,
                  ),
                ],
              ),
            ),
          );
        }

        await show();
        expect(find.byType(Image), findsOneWidget);
        expect(find.text('Style preview'), findsOneWidget);
        final initial = tester.widget<Image>(find.byType(Image)).image;
        customization['color'] = 'standard.plum:0.25';
        final requested = jsonEncode(configuration);
        await show();
        expect(find.byType(Image), findsOneWidget);
        final component = tester.widget<Image>(find.byType(Image)).image;
        expect(component, isA<NativeComponentPreviewImage>());
        expect(component, isNot(initial));
        expect(find.text('Style preview'), findsOneWidget);
        expect(jsonEncode(configuration), requested);
        expect(customization['detail'], 'detailed');
        expect(
          NativeFacePreview.caption(template, configuration),
          'Style preview',
        );

        // Returning to a catalogued shade restores its exact SUBDIALS image.
        customization['color'] = 'standard.plum';
        await show();
        expect(tester.widget<Image>(find.byType(Image)).image, initial);
        expect(find.text('Style preview'), findsOneWidget);
        await tester.pumpWidget(const SizedBox());
        await _drainPreviewQueue(tester);
      },
    );

    testWidgets(
      'Explicit unknown settings cannot load the default sample asset',
      tags: ['widget', 'assets'],
      (tester) async {
        final templates = await tester.runAsync(NativeFaceGallery.load);
        final template = templates!.firstWhere((t) => !t.requiresPhotos);
        final bundle = _DirectNativeBundle();
        const configuration = <String, dynamic>{
          'customization': {'unknown': 'style'},
        };
        await tester.runAsync(
          () =>
              NativeConfiguredPreviews.resolve(template.family, configuration),
        );
        await tester.pumpWidget(
          DefaultAssetBundle(
            bundle: bundle,
            child: CupertinoApp(
              home: NativeFacePreview(
                template: template,
                configuration: configuration,
              ),
            ),
          ),
        );
        expect(find.byType(Image), findsNothing);
        expect(find.byIcon(CupertinoIcons.clock), findsOneWidget);
        expect(bundle.requested, isEmpty);
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'Choosing a style changes the native image with bounded decoding and no animation',
      tags: ['widget', 'assets'],
      (tester) async {
        final profiles = await tester.runAsync(NativeFaceGallery.load);
        final template = profiles!.singleWhere(
          (p) => p.title('en') == 'Waypoint',
        );
        final configuration =
            jsonDecode(template.configurationJson) as Map<String, dynamic>;
        Future<void> show() async {
          await tester.runAsync(
            () => NativeConfiguredPreviews.resolve(
              template.family,
              configuration,
            ),
          );
          await tester.pumpWidget(
            CupertinoApp(
              home: NativeFacePreview(
                template: template,
                configuration: configuration,
                width: 112,
              ),
            ),
          );
        }

        await show();
        String asset(ImageProvider provider) =>
            provider is NativeIndexedPreviewImage
            ? provider.asset
            : ((provider as ResizeImage).imageProvider as ExactAssetImage)
                  .assetName;
        final initial = tester.widget<Image>(find.byType(Image)).image;
        (configuration['customization'] as Map)['style'] = 'analog';
        await show();
        final next = tester.widget<Image>(find.byType(Image)).image;
        expect(asset(next), isNot(asset(initial)));
        final resizedWidth = next is NativeIndexedPreviewImage
            ? next.cacheWidth
            : (next as ResizeImage).width;
        expect(resizedWidth, lessThanOrEqualTo(336));
        expect(tester.binding.hasScheduledFrame, isFalse);
        await tester.pumpWidget(const SizedBox());
        await _drainPreviewQueue(tester);
      },
    );
  });

  group('Preview pipeline worker pool and scheduling', () {
    test(
      'Worker caches verified NFCP plane across shades, preserves exactness, and downsamples cleanly',
      tags: ['unit', 'assets'],
      () async {
        final entries = NativeComponentPreviews.decodeManifest(
          await rootBundle.loadString(
            'assets/native_faces/component_previews/catalog.json',
          ),
        );
        NativeComponentPreviewRequest req(int percent) =>
            NativeComponentPreviews.resolve('type:activity analog rich', {
              'customization': <String, dynamic>{
                'detail': 'detailed',
                'color': 'standard.plum:${(percent / 100).toStringAsFixed(2)}',
              },
            }, entries: entries)!;

        final firstReq = req(25);
        final secondReq = req(75);
        final thirdReq = req(40);
        expect(secondReq.asset, firstReq.asset);
        final data = Uint8List.sublistView(
          await rootBundle.load(firstReq.asset),
        );
        final digest = firstReq.asset.split('/').last.split('.').first;

        final pool = NativePreviewWorkerPool.shared;
        pool.resetStatsForTesting();

        // First decode: cache miss -> full verify + inflate + cache.
        final full1 = await pool.decodeComponent(
          data: data,
          digest: digest,
          colors: firstReq.colors,
        );
        expect(full1.width, 422);
        expect(full1.height, 514);
        final ref1 = NativeComponentPreviewCodec.decode(
          data,
          digest,
          firstReq.colors,
        );
        expect(sha256.convert(full1.rgba), sha256.convert(ref1.rgba));

        // Second decode with different shade on same program: must hit worker LRU
        // and produce bit-identical output to fresh codec decode.
        final hitsBefore = pool.componentPlaneCacheHits;
        final full2 = await pool.decodeComponent(
          data: data,
          digest: digest,
          colors: secondReq.colors,
        );
        expect(pool.componentPlaneCacheHits, hitsBefore + 1);
        final ref2 = NativeComponentPreviewCodec.decode(
          data,
          digest,
          secondReq.colors,
        );
        expect(sha256.convert(full2.rgba), sha256.convert(ref2.rgba));
        expect(sha256.convert(full2.rgba), isNot(sha256.convert(full1.rgba)));

        // Direct worker downsampling: bilinear (>= width/2) and box-area (< width/2).
        for (final targetWidth in [256, 128, 108]) {
          final scaled = await pool.decodeComponent(
            data: data,
            digest: digest,
            colors: thirdReq.colors,
            targetWidth: targetWidth,
          );
          final expectedHeight = (514 * targetWidth) ~/ 422;
          expect(scaled.width, targetWidth);
          expect(scaled.height, expectedHeight);
          expect(scaled.rgba.length, targetWidth * expectedHeight * 4);
          _expectValidPremultipliedAlpha(scaled.rgba);
        }
        expect(pool.componentPlaneCacheHits, hitsBefore + 4);

        // Security invariants still enforced on cache hits:
        // 1. Invalid colors are rejected on cached plane.
        await expectLater(
          pool.decodeComponent(
            data: data,
            digest: digest,
            colors: const [double.nan, 0.0, 0.0],
          ),
          throwsFormatException,
        );
        // 2. Different/tampered buffer with same digest is rejected unless trusted.
        final tampered = Uint8List.fromList(data)..[24] ^= 0xFF;
        await expectLater(
          pool.decodeComponent(
            data: tampered,
            digest: digest,
            colors: firstReq.colors,
          ),
          throwsFormatException,
        );
      },
    );

    test(
      'Worker caches verified NFPM index map across frames, preserves exactness, and downsamples cleanly',
      tags: ['unit', 'assets'],
      () async {
        final pair = await _findTwoFramesSharingMap();
        final mapDigest = pair.mapDigest;
        final frameAsset1 = pair.frameAsset1;
        final frameAsset2 = pair.frameAsset2;

        final mapBytes = Uint8List.sublistView(
          await rootBundle.load(
            'assets/native_faces/configured_previews/$mapDigest.nfpm',
          ),
        );
        final frame1 = Uint8List.sublistView(
          await rootBundle.load(frameAsset1),
        );
        final frame2 = Uint8List.sublistView(
          await rootBundle.load(frameAsset2),
        );
        final digest1 = frameAsset1.split('/').last.split('.').first;
        final digest2 = frameAsset2.split('/').last.split('.').first;

        final pool = NativePreviewWorkerPool.shared;
        pool.resetStatsForTesting();

        final decoded1 = await pool.decodeIndexed(
          frame: frame1,
          map: mapBytes,
          digest: digest1,
          mapDigest: mapDigest,
          premultiply: true,
        );
        final ref1 = NativeIndexedPreviewCodec.decode(
          frame1,
          mapBytes,
          digest1,
          premultiply: true,
        );
        expect(decoded1.width, 422);
        expect(decoded1.height, 514);
        expect(sha256.convert(decoded1.rgba), sha256.convert(ref1.rgba));

        // Second frame sharing the same NFPM map must hit the cached map plane.
        final hitsBefore = pool.indexedMapCacheHits;
        final decoded2 = await pool.decodeIndexed(
          frame: frame2,
          map: mapBytes,
          digest: digest2,
          mapDigest: mapDigest,
          premultiply: true,
        );
        expect(pool.indexedMapCacheHits, hitsBefore + 1);
        final ref2 = NativeIndexedPreviewCodec.decode(
          frame2,
          mapBytes,
          digest2,
          premultiply: true,
        );
        expect(sha256.convert(decoded2.rgba), sha256.convert(ref2.rgba));

        // Downsampled indexed decodes (bilinear 256 + box-area 128 & 54).
        for (final targetWidth in [256, 128, 54]) {
          final scaled = await pool.decodeIndexed(
            frame: frame2,
            map: mapBytes,
            digest: digest2,
            mapDigest: mapDigest,
            premultiply: true,
            targetWidth: targetWidth,
          );
          final expectedHeight = (514 * targetWidth) ~/ 422;
          expect(scaled.width, targetWidth);
          expect(scaled.height, expectedHeight);
          expect(scaled.rgba.length, targetWidth * expectedHeight * 4);
          _expectValidPremultipliedAlpha(scaled.rgba);
        }
        expect(pool.indexedMapCacheHits, hitsBefore + 4);

        // Non-premultiplied decode with targetWidth still verifies pixel SHA-256.
        final straightScaled = NativeIndexedPreviewCodec.decode(
          frame1,
          mapBytes,
          digest1,
          premultiply: false,
          targetWidth: 256,
        );
        expect(straightScaled.width, 256);
        expect(straightScaled.height, (514 * 256) ~/ 422);
      },
    );

    test(
      'Persistent shard worker reuses a single warm isolate across multiple shard decodes',
      tags: ['unit', 'assets'],
      () async {
        final pool = NativePreviewWorkerPool.shared;
        pool.resetStatsForTesting();

        final manifestBytes = Uint8List.sublistView(
          await rootBundle.load(nativePreviewManifestAsset),
        );
        final index = await pool.decodeConfiguredIndex(manifestBytes);
        expect(index.shards, isNotEmpty);

        final sampleShards = index.shards.values.take(6).toList();
        for (final ref in sampleShards) {
          final shardBytes = Uint8List.sublistView(
            await rootBundle.load(ref.asset),
          );
          final decoded = await pool.decodeConfiguredShard(
            NativePreviewShardRequest(ref, shardBytes),
          );
          expect(decoded.length, ref.count);
        }

        final compManifest = Uint8List.sublistView(
          await rootBundle.load(nativeComponentShardedManifestAsset),
        );
        final compIndex = await pool.decodeComponentShardIndex(compManifest);
        for (final ref in compIndex.shards.values.take(3)) {
          final shardBytes = Uint8List.sublistView(
            await rootBundle.load(ref.asset),
          );
          final decoded = await pool.decodeComponentShard(
            bytes: shardBytes,
            expectedPrefix: ref.prefix,
            expectedSha256: ref.sha256,
            expectedCount: ref.count,
            expectedBytes: ref.bytes,
          );
          expect(decoded.length, ref.count);
        }

        expect(pool.shardDecodeCount, greaterThanOrEqualTo(11));
        expect(pool.shardWorkerSpawnCount, lessThanOrEqualTo(1));
      },
    );

    test(
      'NativePreviewCatalog.peek populates memo on shard hit and survives shard eviction',
      tags: ['unit'],
      () async {
        final k00a = _makeKey('00', 'a');
        final k00b = _makeKey('00', 'b');
        final k01a = _makeKey('01', 'a');
        final shard00 = _jsonBytes({
          'version': 1,
          'prefix': '00',
          'entries': {k00a: _makeImage(k00a), k00b: _makeImage(k00b)},
        });
        final shard01 = _jsonBytes({
          'version': 1,
          'prefix': '01',
          'entries': {k01a: _makeImage(k01a)},
        });
        final asset00 =
            'assets/native_faces/configured_preview_indexes/${sha256.convert(shard00)}.json';
        final asset01 =
            'assets/native_faces/configured_preview_indexes/${sha256.convert(shard01)}.json';
        final manifest = _jsonBytes({
          'version': 3,
          'locale': 'en_US',
          'blankComplications': true,
          'shards': {
            '00': {'asset': asset00, 'count': 2, 'bytes': shard00.length},
            '01': {'asset': asset01, 'count': 1, 'bytes': shard01.length},
          },
        });
        final files = {
          nativePreviewManifestAsset: manifest,
          asset00: shard00,
          asset01: shard01,
        };
        var reads = 0;
        final catalog = NativePreviewCatalog(
          maxCachedShards: 1,
          maxCachedBytes: 4096,
          maxMemoEntries: 8,
          loadAsset: (asset) async {
            reads++;
            return files[asset]!;
          },
        );

        // Load shard 00 via k00a, then peek k00b while shard 00 is cached.
        expect(await catalog.resolve(k00a), _makeImage(k00a));
        expect(catalog.cachedShardCount, 1);
        expect(catalog.peek(k00b), _makeImage(k00b));

        // Loading shard 01 evicts shard 00 (maxCachedShards: 1).
        expect(await catalog.resolve(k01a), _makeImage(k01a));
        expect(catalog.cachedShardCount, 1);
        final readsAfterEviction = reads;

        // k00b must still be resolved synchronously from memo with zero shard reload!
        expect(catalog.isResolved(k00b), isTrue);
        expect(catalog.peek(k00b), _makeImage(k00b));
        expect(await catalog.resolve(k00b), _makeImage(k00b));
        expect(reads, readsAfterEviction);
      },
    );

    test(
      'NativePreviewCatalog skips cancelled offscreen shards, applies LIFO priority, and preserves shared flights',
      tags: ['unit'],
      () async {
        final prefixes = ['00', '01', '02', '03', '04', '05'];
        final files = <String, Uint8List>{};
        final refs = <String, Object>{};
        final assetsByPrefix = <String, String>{};
        for (final p in prefixes) {
          final k = _makeKey(p, 'a');
          final data = _jsonBytes({
            'version': 1,
            'prefix': p,
            'entries': {k: _makeImage(k)},
          });
          final asset =
              'assets/native_faces/configured_preview_indexes/${sha256.convert(data)}.json';
          files[asset] = data;
          assetsByPrefix[p] = asset;
          refs[p] = {'asset': asset, 'count': 1, 'bytes': data.length};
        }
        files[nativePreviewManifestAsset] = _jsonBytes({
          'version': 3,
          'locale': 'en_US',
          'blankComplications': true,
          'shards': refs,
        });

        final gates = <String, Completer<Uint8List>>{};
        final startedPrefixes = <String>[];
        final catalog = NativePreviewCatalog(
          loadAsset: (asset) async {
            if (asset == nativePreviewManifestAsset) return files[asset]!;
            final prefix = assetsByPrefix.entries
                .singleWhere((e) => e.value == asset)
                .key;
            startedPrefixes.add(prefix);
            return (gates[prefix] = Completer<Uint8List>()).future;
          },
        );
        await catalog.load();

        // Occupy both active shard slots with 00 and 01.
        final f00 = catalog.resolve(_makeKey('00', 'a'));
        final f01 = catalog.resolve(_makeKey('01', 'a'));
        await Future<void>.delayed(Duration.zero);
        expect(startedPrefixes, ['00', '01']);

        // Queue 02, 03 (will cancel), 04 (newest -> LIFO front), and shared 05.
        var alive03 = true;
        var alive05Waiter1 = true;
        final f02 = catalog.resolve(_makeKey('02', 'a'), prioritize: true);
        final f03 = catalog.resolve(
          _makeKey('03', 'a'),
          shouldRun: () => alive03,
          prioritize: true,
        );
        final f04 = catalog.resolve(_makeKey('04', 'a'), prioritize: true);
        final f05a = catalog.resolve(
          _makeKey('05', 'a'),
          shouldRun: () => alive05Waiter1,
          prioritize: false,
        );
        final f05b = catalog.resolve(
          _makeKey('05', 'a'),
          shouldRun: () => true,
          prioritize: false,
        );

        // Attach error handlers before cancelling.
        final f03Expect = expectLater(
          f03,
          throwsA(isA<NativePreviewCancelledException>()),
        );
        final f05aExpect = expectLater(
          f05a,
          throwsA(isA<NativePreviewCancelledException>()),
        );

        // Simulate 03 and waiter 1 of 05 scrolling offscreen before starting.
        alive03 = false;
        alive05Waiter1 = false;

        // Release 00 and 01: 04 must start before 02 (LIFO), 03 must be skipped!
        gates['00']!.complete(files[assetsByPrefix['00']!]);
        gates['01']!.complete(files[assetsByPrefix['01']!]);
        expect(await f00, _makeImage(_makeKey('00', 'a')));
        expect(await f01, _makeImage(_makeKey('01', 'a')));
        await Future<void>.delayed(Duration.zero);

        expect(startedPrefixes, ['00', '01', '04', '02']);
        expect(startedPrefixes, isNot(contains('03')));
        await f03Expect;

        gates['04']!.complete(files[assetsByPrefix['04']!]);
        gates['02']!.complete(files[assetsByPrefix['02']!]);
        expect(await f04, _makeImage(_makeKey('04', 'a')));
        expect(await f02, _makeImage(_makeKey('02', 'a')));
        await Future<void>.delayed(Duration.zero);

        // Shared flight 05 still started because waiter 2 remained alive.
        expect(startedPrefixes, contains('05'));
        gates['05']!.complete(files[assetsByPrefix['05']!]);
        expect(await f05b, _makeImage(_makeKey('05', 'a')));
        await f05aExpect;
      },
    );

    test(
      'bucketedCacheWidth shares identical 256 tier across Bento, AllFaces, MyWatch, and Editor',
      tags: ['unit'],
      () {
        // 3x DPR flagship phones (iPhone / Pixel / Galaxy):
        expect(NativeFacePreview.bucketedCacheWidth(36, 3.0), 128);
        expect(NativeFacePreview.bucketedCacheWidth(62, 2.0), 128);
        expect(NativeFacePreview.bucketedCacheWidth(68, 2.0), 128);

        // All primary cards + headers share ONE 256px GPU texture cache key!
        for (final width in [80.0, 88.0, 99.0, 105.0, 116.0, 120.0]) {
          expect(
            NativeFacePreview.bucketedCacheWidth(width, 3.0),
            256,
            reason: '3x width $width should share 256 tier',
          );
          expect(
            NativeFacePreview.bucketedCacheWidth(width, 2.0),
            256,
            reason: '2x width $width should share 256 tier',
          );
        }

        // Large zoomed previews decode at native 422px width.
        expect(NativeFacePreview.bucketedCacheWidth(160, 3.0), 422);
      },
    );

    testWidgets(
      'NativePigmentShadeSlider fires leading edge immediately, throttles drag bursts to 33ms, and cleans up timers',
      tags: ['widget', 'assets'],
      (tester) async {
        final profiles = await tester.runAsync(NativeFaceGallery.load);
        final pigment = profiles!
            .singleWhere((p) => p.family == 'type:california')
            .pigmentSection('color')!
            .options['standard.orange']!;

        final previews = <String>[];
        final committed = <String>[];
        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: Center(
                child: NativePigmentShadeSlider(
                  pigment: pigment,
                  selected: 'standard.orange',
                  diameter: 42,
                  onPreviewSelected: previews.add,
                  onSelected: committed.add,
                ),
              ),
            ),
          ),
        );

        final slider = tester.widget<Slider>(find.byType(Slider));
        // Rapid continuous drag ticks within a single frame.
        slider.onChanged!(10);
        slider.onChanged!(20);
        slider.onChanged!(30);
        slider.onChanged!(40);

        // Leading edge dispatched synchronously; intermediate ticks coalesced.
        expect(previews, ['standard.orange:0.10']);
        expect(committed, isEmpty);

        // After 33ms window elapses, trailing tick flushes once.
        await tester.pump(const Duration(milliseconds: 35));
        expect(previews, ['standard.orange:0.10', 'standard.orange:0.40']);

        // Another rapid burst followed immediately by onChangeEnd cancels throttle.
        tester.widget<Slider>(find.byType(Slider)).onChanged!(55);
        tester.widget<Slider>(find.byType(Slider)).onChanged!(60);
        tester.widget<Slider>(find.byType(Slider)).onChangeEnd!(60);
        await tester.pump();
        expect(committed, ['standard.orange:0.60']);

        // External widget.selected update on the same pigment cancels any queued
        // drag preview token so it cannot overwrite the external selection.
        final previewsBeforeExternal = previews.length;
        tester.widget<Slider>(find.byType(Slider)).onChanged!(15);
        tester.widget<Slider>(find.byType(Slider)).onChanged!(25);
        expect(previews.length, previewsBeforeExternal + 1);
        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: Center(
                child: NativePigmentShadeSlider(
                  pigment: pigment,
                  selected: 'standard.orange:0.80',
                  diameter: 42,
                  onPreviewSelected: previews.add,
                  onSelected: committed.add,
                ),
              ),
            ),
          ),
        );
        await tester.pump(const Duration(milliseconds: 50));
        expect(previews.length, previewsBeforeExternal + 1);
        expect(previews.last, isNot('standard.orange:0.25'));

        // Cleanly unmounts with zero pending timers.
        await tester.pumpWidget(const SizedBox());
        expect(tester.takeException(), isNull);
      },
    );

    test(
      'NativeComponentPreviews.isResolved returns false before load and NativeFaceGallery awaits secondary catalogs',
      tags: ['unit', 'assets'],
      () async {
        addTearDown(NativeFaceGallery.load);
        NativeFaceGallery.resetForTesting();
        NativeComponentPreviews.resetForTesting();

        const config = {
          'customization': <String, dynamic>{
            'detail': 'detailed',
            'color': 'standard.plum:0.25',
          },
        };
        expect(NativeComponentPreviews.isLoaded, isFalse);
        expect(
          NativeComponentPreviews.isResolved(
            'type:activity analog rich',
            config,
          ),
          isFalse,
        );
        expect(NativeFaceGallery.isLoaded, isFalse);
        expect(NativeFaceGallery.profile('type:activity analog rich'), isNull);

        final profiles = await NativeFaceGallery.load();
        expect(profiles, isNotEmpty);
        expect(NativeFaceGallery.isLoaded, isTrue);
        expect(NativeComponentPreviews.isLoaded, isTrue);
        expect(
          NativeFaceGallery.profile('type:activity analog rich'),
          isNotNull,
        );

        await NativeComponentPreviews.resolveAsync(
          'type:activity analog rich',
          config,
        );
        expect(
          NativeComponentPreviews.isResolved(
            'type:activity analog rich',
            config,
          ),
          isTrue,
        );
      },
    );

    test(
      'NativeComponentPreviewImage and NativeIndexedPreviewImage retry when a listener re-attaches during cancellation',
      tags: ['unit', 'assets'],
      () async {
        final entries = NativeComponentPreviews.decodeManifest(
          await rootBundle.loadString(
            'assets/native_faces/component_previews/catalog.json',
          ),
        );
        final compReq = NativeComponentPreviews.resolve(
          'type:activity analog rich',
          {
            'customization': <String, dynamic>{
              'detail': 'detailed',
              'color': 'standard.plum:0.35',
            },
          },
          entries: entries,
        )!;
        final indexedAsset = await sampleIndexedPreviewAsset();

        Future<void> verifyReattachRecovery(
          ImageStreamCompleter Function() startLoad,
        ) async {
          // Fill both active decode slots so the next preview waits in queue.
          final blocker1 = Completer<void>();
          final blocker2 = Completer<void>();
          final f1 = NativePreviewDecodeQueue.shared.run(() => blocker1.future);
          final f2 = NativePreviewDecodeQueue.shared.run(() => blocker2.future);

          final completer = startLoad();
          final keepAlive = completer.keepAlive();

          // Listener 1 attaches then detaches so isStillNeeded drops to false.
          final listener1 = ImageStreamListener((_, _) {});
          completer.addListener(listener1);
          completer.removeListener(listener1);

          // Enqueueing a probe invokes _pruneCancelled(), scheduling
          // NativePreviewCancelledException on our completer's queued decode.
          final probe = NativePreviewDecodeQueue.shared.run(() async {});

          // Synchronously before the cancellation microtask executes, Listener 2
          // re-attaches to the same completer and must NOT be stranded.
          final delivered = Completer<ImageInfo>();
          final listener2 = ImageStreamListener(
            (info, _) {
              if (!delivered.isCompleted) delivered.complete(info);
            },
            onError: (error, stack) {
              if (!delivered.isCompleted) delivered.completeError(error, stack);
            },
          );
          completer.addListener(listener2);

          blocker1.complete();
          blocker2.complete();
          await Future.wait([f1, f2, probe]);

          final info = await delivered.future.timeout(
            const Duration(seconds: 10),
          );
          expect(info.image.width, greaterThan(0));
          info.dispose();
          completer.removeListener(listener2);
          keepAlive.dispose();
        }

        final compProvider = NativeComponentPreviewImage(
          compReq,
          cacheWidth: 128,
        );
        await verifyReattachRecovery(
          () => compProvider.loadImage(
            compProvider,
            PaintingBinding.instance.instantiateImageCodecWithSize,
          ),
        );

        final idxProvider = NativeIndexedPreviewImage(
          indexedAsset,
          cacheWidth: 128,
        );
        await verifyReattachRecovery(
          () => idxProvider.loadImage(
            idxProvider,
            PaintingBinding.instance.instantiateImageCodecWithSize,
          ),
        );
      },
    );

    test(
      'NativeGalleryCollections.load precomputes all 230 variant configurationKeys off the UI thread',
      tags: ['unit', 'assets'],
      () async {
        final profiles = await NativeFaceGallery.load();
        for (final profile in profiles) {
          expect(
            profile.defaultConfigurationKey,
            NativeConfiguredPreviews.keyFor(
              profile.family,
              profile.defaultConfiguration,
            ),
          );
          expect(
            () => profile.defaultConfiguration['injected'] = true,
            throwsUnsupportedError,
          );
        }

        final sections = await NativeGalleryCollections.load();
        final nonPhotos = sections
            .expand((s) => s.variants)
            .where((v) => !v.template.requiresPhotos)
            .toList();
        expect(nonPhotos, hasLength(230));
        for (final variant in nonPhotos) {
          expect(variant.configurationKey, isNotNull);
          expect(
            variant.configurationKey,
            NativeConfiguredPreviews.keyFor(
              variant.template.family,
              variant.configuration,
            ),
          );
        }
      },
    );
  });

  group('Face customization performance and caching', () {
    testWidgets(
      'Pigment strip uses ExactAssetImage (never AssetImage) and resizes swatches by DPR',
      tags: ['widget', 'assets'],
      (tester) async {
        tester.view.physicalSize = const Size(393, 900);
        tester.view.devicePixelRatio = 2.0;
        tester.view.display.size = const Size(1080, 2000);
        addTearDown(tester.view.resetPhysicalSize);
        addTearDown(tester.view.resetDevicePixelRatio);
        addTearDown(tester.view.display.resetSize);

        final profiles = await tester.runAsync(NativeFaceGallery.load);
        final section = profiles!
            .firstWhere((p) => p.family == 'type:activity analog rich')
            .pigmentSection('color')!;
        final strip = section.layout.strip!;
        final favorites = NativePigmentFavorites(persist: (_) async {});
        final visible = favorites.visibleOptions(section);

        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: NativeFacePigmentSectionView(
                section: section,
                title: 'Color',
                selected: visible.first,
                label: (s) => s,
                favorites: favorites,
                onSelected: (_) {},
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        // Verify zero AssetImage usages (which would load 6.10 MB AssetManifest.bin).
        for (final img in tester.widgetList<Image>(find.byType(Image))) {
          expect(img.image, isNot(isA<AssetImage>()));
        }

        // Verify swatches use ResizeImage wrapping ExactAssetImage sized to diameter * dpr.
        final swatchImages = tester.widgetList<Image>(
          find.descendant(
            of: find.byType(NativeFacePigmentSwatch),
            matching: find.byType(Image),
          ),
        );
        expect(swatchImages, isNotEmpty);
        final expectedCacheWidth = ((127 / 3) * 2.0).ceil().clamp(48, 128);
        for (final img in swatchImages) {
          expect(img.image, isA<ResizeImage>());
          final resized = img.image as ResizeImage;
          expect(resized.imageProvider, isA<ExactAssetImage>());
          expect(resized.width, expectedCacheWidth);
        }

        // Scroll to reveal both divider and plus button and confirm ExactAssetImage.
        final position = tester
            .state<ScrollableState>(find.byType(Scrollable).first)
            .position;
        position.jumpTo(position.maxScrollExtent);
        await tester.pumpAndSettle();

        final plusImages = tester
            .widgetList<Image>(find.byType(Image))
            .where(
              (img) =>
                  img.image is ExactAssetImage &&
                  (img.image as ExactAssetImage).assetName == strip.plusImage,
            )
            .toList();
        expect(plusImages, hasLength(1));

        // Also check divider image when scrolled near the editable/fixed boundary.
        final editableCount = visible.where(section.editable.contains).length;
        if (editableCount > 0 && editableCount < visible.length) {
          final diameter = 127 / 3;
          final itemExtent =
              strip.cellWidth(diameter, true) + strip.cellSpacing(true);
          position.jumpTo(
            (editableCount * itemExtent - 100).clamp(
              position.minScrollExtent,
              position.maxScrollExtent,
            ),
          );
          await tester.pumpAndSettle();
          final dividerImages = tester
              .widgetList<Image>(find.byType(Image))
              .where(
                (img) =>
                    img.image is ExactAssetImage &&
                    (img.image as ExactAssetImage).assetName ==
                        strip.dividerImage,
              )
              .toList();
          expect(dividerImages, hasLength(1));
        }

        for (final img in tester.widgetList<Image>(find.byType(Image))) {
          expect(img.image, isNot(isA<AssetImage>()));
        }

        await tester.pumpWidget(const SizedBox());
        favorites.dispose();
      },
    );

    test(
      'NativeComplicationPresentation.forCatalog caches by cachedComplicationCatalog identity and looks up builtins in O(1)',
      tags: ['unit', 'assets'],
      () async {
        await NativeFaceGallery.load();
        expect(
          NativeComplicationPresentation.forCatalog(null),
          same(NativeComplicationPresentation.forCatalog(const {})),
        );

        final catalogJson = jsonEncode({
          'WidgetComplications:test.app': {
            '0': {
              'descriptor': {
                'containerBundleIdentifier': 'test.app',
                'extensionBundleIdentifier': 'test.ext',
                'kind': 'TestKind',
              },
              'name': 'Test Widget',
            },
          },
        });
        final collection = NativeFaceCollection(
          complicationCatalogJson: catalogJson,
          complicationCatalogComplete: true,
        );
        final first = NativeComplicationPresentation.forCatalog(
          collection.cachedComplicationCatalog,
        );
        final second = NativeComplicationPresentation.forCatalog(
          collection.cachedComplicationCatalog,
        );
        expect(first, same(second));

        // O(1) builtin wire lookup matches every builtin with a wire definition.
        final withWire = NativeComplicationVisuals.builtinComplications
            .where((b) => b.wire != null)
            .toList();
        expect(withWire, isNotEmpty);
        for (final builtin in withWire) {
          final key = NativeComplicationVisuals.canonicalJson(builtin.wire);
          expect(
            NativeComplicationVisuals.builtinForCanonicalWire(key),
            isNotNull,
          );
        }
      },
    );

    test(
      'NativeIntentVariantIndex.bind caches negative misses and NativeIntentIdentity caches appStringParameters',
      tags: ['unit'],
      () {
        final identity = NativeIntentIdentity.parse(
          intentFixture('week-walk'),
        )!;
        final firstParams = identity.appStringParameters;
        final secondParams = identity.appStringParameters;
        expect(firstParams, isNotNull);
        expect(secondParams, same(firstParams));

        final index = NativeIntentVariantIndex();
        final source = Object();
        final current = intentComplicationValue('week-walk');
        var calls = 0;

        // Fewer than 2 matching variants -> negative miss must be cached.
        List<NativeComplicationChoice> singleVariant() {
          calls++;
          return [(title: 'Weekly Walking Distance', value: current)];
        }

        expect(
          index.bind(
            source: source,
            slot: 'top left',
            current: current,
            choices: singleVariant,
          ),
          isNull,
        );
        expect(calls, 1);

        expect(
          index.bind(
            source: source,
            slot: 'top left',
            current: current,
            choices: singleVariant,
          ),
          isNull,
        );
        expect(calls, 1);

        // > 512 candidates -> negative miss must also be cached.
        var hugeCalls = 0;
        List<NativeComplicationChoice> hugeChoices() {
          hugeCalls++;
          return List.generate(513, (i) => (title: 'Item $i', value: current));
        }

        expect(
          index.bind(
            source: source,
            slot: 'top right',
            current: current,
            choices: hugeChoices,
          ),
          isNull,
        );
        expect(hugeCalls, 1);
        expect(
          index.bind(
            source: source,
            slot: 'top right',
            current: current,
            choices: hugeChoices,
          ),
          isNull,
        );
        expect(hugeCalls, 1);

        // New collection source invalidates negative miss cache.
        expect(
          index.bind(
            source: Object(),
            slot: 'top left',
            current: current,
            choices: intentChoiceGrid,
          ),
          isNotNull,
        );
      },
    );

    test(
      'NativeIntentVariantIndex isolates different parameter key sets sharing identical routing',
      tags: ['unit'],
      () {
        // Single-key AppIntent archives (`{'period': 'week' | 'month'}`) with the
        // exact same routing metadata as `intentFixture('week-walk')`.
        const singleKeyWeek =
            'YnBsaXN0MDDUAQIDBAUGLjFZJGFyY2hpdmVyWCRvYmplY3RzVCR0b3BYJHZlcnNpb25fEA9OU0tleWVkQXJjaGl2ZXKqBwgPEhMUHR4fIFUkbnVsbNIJCgsMWCRjbGFzc2VzWiRjbGFzc25hbWWjDA0OW0lOQXBwSW50ZW50WElOSW50ZW50WE5TT2JqZWN00gkKEBGiEQ5cTlNEaWN0aW9uYXJ5VnBlcmlvZFR3ZWVr0xUWFxgZG1YkY2xhc3NXTlMua2V5c1pOUy5vYmplY3RzgAKhGoADoRyABF5maXh0dXJlLmxhdW5jaF8QGkZpeHR1cmVDb25maWd1cmF0aW9uSW50ZW50WHByZXNlcnZl1xUhIiMkJSYnKCkqKywtXxATYXBwSW50ZW50SWRlbnRpZmllcl8QEWV4dGVuc2lvbkJ1bmRsZUlkVmZ1dHVyZVhsYXVuY2hJZFpsaW5rQWN0aW9uXxAUc2VyaWFsaXplZFBhcmFtZXRlcnOAAYAHgACACIAGgACABdEvMFRyb290gAkSAAGGoAAIABEAGwAkACkAMgBEAE8AVQBaAGMAbgByAH4AhwCQAJUAmAClAKwAsQC4AL8AxwDSANQA1gDYANoA3ADrAQgBEQEgATYBSgFRAVoBZQF8AX4BgAGCAYQBhgGIAYoBjQGSAZQAAAAAAAACAQAAAAAAAAAyAAAAAAAAAAAAAAAAAAABmQ==';
        const singleKeyMonth =
            'YnBsaXN0MDDUAQIDBAUGLjFZJGFyY2hpdmVyWCRvYmplY3RzVCR0b3BYJHZlcnNpb25fEA9OU0tleWVkQXJjaGl2ZXKqBwgPEhMUHR4fIFUkbnVsbNIJCgsMWCRjbGFzc2VzWiRjbGFzc25hbWWjDA0OW0lOQXBwSW50ZW50WElOSW50ZW50WE5TT2JqZWN00gkKEBGiEQ5cTlNEaWN0aW9uYXJ5VnBlcmlvZFVtb250aNMVFhcYGRtWJGNsYXNzV05TLmtleXNaTlMub2JqZWN0c4ACoRqAA6EcgAReZml4dHVyZS5sYXVuY2hfEBpGaXh0dXJlQ29uZmlndXJhdGlvbkludGVudFhwcmVzZXJ2ZdcVISIjJCUmJygpKissLV8QE2FwcEludGVudElkZW50aWZpZXJfEBFleHRlbnNpb25CdW5kbGVJZFZmdXR1cmVYbGF1bmNoSWRabGlua0FjdGlvbl8QFHNlcmlhbGl6ZWRQYXJhbWV0ZXJzgAGAB4AAgAiABoAAgAXRLzBUcm9vdIAJEgABhqAACAARABsAJAApADIARABPAFUAWgBjAG4AcgB+AIcAkACVAJgApQCsALIAuQDAAMgA0wDVANcA2QDbAN0A7AEJARIBIQE3AUsBUgFbAWYBfQF/AYEBgwGFAYcBiQGLAY4BkwGVAAAAAAAAAgEAAAAAAAAAMgAAAAAAAAAAAAAAAAAAAZo=';

        Map<String, dynamic> wrapIntent(String encoded) {
          final copy =
              jsonDecode(jsonEncode(intentComplicationValue('week-walk')))
                  as Map<String, dynamic>;
          (copy['descriptor'] as Map)['intent'] = encoded;
          return copy;
        }

        final idSingle = NativeIntentIdentity.parse(singleKeyWeek)!;
        final idDouble = NativeIntentIdentity.parse(
          intentFixture('week-walk'),
        )!;
        expect(idSingle.appStringParameters, {'period': 'week'});
        expect(idSingle.sameAppIntentRouting(idDouble), isTrue);

        final singleWeekVal = wrapIntent(singleKeyWeek);
        final singleMonthVal = wrapIntent(singleKeyMonth);
        final doubleWeekVal = intentComplicationValue('week-walk');

        // Case 1: Negative miss on 1-key intent must NOT suppress 2-key intent.
        final negIndex = NativeIntentVariantIndex();
        final source1 = Object();
        expect(
          negIndex.bind(
            source: source1,
            slot: 'top left',
            current: singleWeekVal,
            choices: intentChoiceGrid,
          ),
          isNull,
        );
        final boundDouble = negIndex.bind(
          source: source1,
          slot: 'top left',
          current: doubleWeekVal,
          choices: intentChoiceGrid,
        );
        expect(boundDouble, isNotNull);
        expect(boundDouble!.fields, ['category', 'period']);

        // Case 2: Positive binding on 1-key intent must NOT crash or misbind
        // when 2-key intent is queried next on the same slot/source.
        final posIndex = NativeIntentVariantIndex();
        final source2 = Object();
        List<NativeComplicationChoice> mixedChoices() => [
          (title: 'Weekly Distance', value: singleWeekVal),
          (title: 'Monthly Distance', value: singleMonthVal),
          ...intentChoiceGrid(),
        ];
        final boundSingle = posIndex.bind(
          source: source2,
          slot: 'top left',
          current: singleWeekVal,
          choices: mixedChoices,
        );
        expect(boundSingle, isNotNull);
        expect(boundSingle!.fields, ['period']);

        final boundDoubleAfterSingle = posIndex.bind(
          source: source2,
          slot: 'top left',
          current: doubleWeekVal,
          choices: mixedChoices,
        );
        expect(boundDoubleAfterSingle, isNotNull);
        expect(boundDoubleAfterSingle!.fields, ['category', 'period']);
        expect(
          boundDoubleAfterSingle.options(
            'category',
            boundDoubleAfterSingle.initial,
          ),
          hasLength(2),
        );
      },
    );

    test(
      'NativeFaceEditorResolvers.variantsFor invalidates negative cache after NativeFaceGallery.load()',
      tags: ['unit', 'assets'],
      () async {
        final profiles = await NativeFaceGallery.load();
        final profile = profiles.firstWhere(
          (p) => !p.requiresPhotos && p.slotFamilies.isNotEmpty,
        );
        final slot = profile.slotFamilies.keys.first;
        final family = profile.slotFamilies[slot]!.first;

        final current = <String, dynamic>{
          ...intentComplicationValue('week-walk'),
          'extension': 'fixture.provider',
        };
        final gridChoices = intentChoiceGrid();
        final catalogEntries = <String, dynamic>{};
        for (var i = 0; i < gridChoices.length; i++) {
          final choice = gridChoices[i];
          final isIncumbent =
              choice.value['descriptor']['intent'] ==
              current['descriptor']['intent'];
          // Incumbent advertises an extra family [family, 999] while siblings only
          // advertise [family]: before NativeFaceGallery loads, requiredFamilies is
          // null so every() excludes siblings; after load, any() matches all 4.
          catalogEntries['$i'] = {
            'name': choice.title,
            'descriptor': choice.value['descriptor'],
            'families': isIncumbent ? [family, 999] : [family],
          };
        }
        final faceConfig =
            jsonDecode(profile.configurationJson) as Map<String, dynamic>;
        faceConfig['complications'] = {slot: current};
        final bundle = profile.family.startsWith('bundle:')
            ? profile.family.substring('bundle:'.length)
            : '';
        final faceConfigJson = jsonEncode(faceConfig);

        SharedPreferences.setMockInitialValues({});
        final events = StreamController<dynamic>();
        addTearDown(events.close);
        final bridge = WatchBridgeService(events: events.stream);
        final provider = WatchProvider(
          storage: SettingsStorage(await SharedPreferences.getInstance()),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
          ownsApiService: true,
        );
        addTearDown(provider.dispose);
        addTearDown(NativeFaceGallery.load);

        final report = nativeFaceReport(
          DateTime.now().millisecondsSinceEpoch,
          json: faceConfigJson,
        );
        for (final row in report['faceCollectionFaces'] as List) {
          row['bundle'] = bundle;
        }
        report['faceComplicationCatalog'] = Uint8List.fromList(
          utf8.encode(
            jsonEncode({
              'WidgetComplications:fixture.provider': catalogEntries,
            }),
          ),
        );
        report['faceComplicationCatalogComplete'] = true;
        events.add({'type': 'connection', 'data': report});
        await Future<void>.delayed(Duration.zero);

        final controller = provider.nativeFaces;
        final collectionBefore = controller.collection;
        final resolvers = NativeFaceEditorResolvers(
          collectionBefore.faces.first,
        );

        NativeFaceGallery.resetForTesting();
        expect(NativeFaceGallery.isLoaded, isFalse);

        // Cold-start lookup before NativeFaceGallery finishes loading caches a miss.
        expect(resolvers.variantsFor(slot, current, controller), isNull);

        // Once NativeFaceGallery finishes loading, the SAME collection reference
        // must invalidate the stale negative cache and resolve all variants.
        await NativeFaceGallery.load();
        expect(NativeFaceGallery.isLoaded, isTrue);
        expect(controller.collection, same(collectionBefore));
        final resolved = resolvers.variantsFor(slot, current, controller);
        expect(resolved, isNotNull);
        expect(resolved!.fields, ['category', 'period']);
      },
    );

    test(
      'hasAnyChoiceForFaceSlot and hasAnyChoiceForTemplateSlot match pickerItemsFor*Slot.isNotEmpty',
      tags: ['unit', 'assets'],
      () async {
        final profiles = await NativeFaceGallery.load();
        final sampleProfiles = profiles.take(12).toList();

        const emptyCollection = NativeFaceCollection();
        for (final profile in sampleProfiles) {
          for (final slot in profile.slotFamilies.keys) {
            final expected =
                NativeComplicationChoices.pickerItemsForTemplateSlot(
                  profile,
                  slot,
                  emptyCollection,
                ).isNotEmpty;
            final actual =
                NativeComplicationChoices.hasAnyChoiceForTemplateSlot(
                  profile,
                  slot,
                  emptyCollection,
                );
            expect(
              actual,
              expected,
              reason: 'Mismatch for template ${profile.family} slot "$slot"',
            );
          }
        }

        // Verify face slot parity with an observed collection & custom widget catalog.
        final template = profiles.firstWhere(
          (p) => p.slotFamilies.isNotEmpty && !p.requiresPhotos,
        );
        final faceConfig =
            jsonDecode(template.configurationJson) as Map<String, dynamic>;
        final slot = template.slotFamilies.keys.first;
        faceConfig['complications'] = {
          slot: {'app': 'custom-observed-provider'},
        };
        final bundle = template.family.startsWith('bundle:')
            ? template.family.substring('bundle:'.length)
            : '';
        final face = NativeWatchFace(
          kTestFace1,
          bundle,
          jsonEncode(faceConfig).length,
          configurationJson: jsonEncode(faceConfig),
        );
        final collection = NativeFaceCollection(
          connected: true,
          complete: true,
          ordered: const [kTestFace1],
          faces: [face],
        );
        for (final s in template.slotFamilies.keys) {
          final expected = NativeComplicationChoices.pickerItemsForFaceSlot(
            face,
            s,
            collection,
          ).isNotEmpty;
          final actual = NativeComplicationChoices.hasAnyChoiceForFaceSlot(
            face,
            s,
            collection,
          );
          expect(
            actual,
            expected,
            reason: 'Mismatch for face ${template.family} slot "$s"',
          );
        }

        // Also test an internal-only slot with no builtins and no observed items.
        final internalProfile = profiles.firstWhere(
          (p) => p.slotFamilies.values.any(
            (f) => f.isNotEmpty && f.every((v) => v == 100 || v == 101),
          ),
        );
        final internalSlot = internalProfile.slotFamilies.entries
            .firstWhere(
              (e) =>
                  e.value.isNotEmpty &&
                  e.value.every((v) => v == 100 || v == 101),
            )
            .key;
        expect(
          NativeComplicationChoices.hasAnyChoiceForTemplateSlot(
            internalProfile,
            internalSlot,
            emptyCollection,
          ),
          NativeComplicationChoices.pickerItemsForTemplateSlot(
            internalProfile,
            internalSlot,
            emptyCollection,
          ).isNotEmpty,
        );
      },
    );

    test(
      'NativeFaceCollection.displayOrder memoizes and preserves exact order',
      tags: ['unit'],
      () {
        const empty = NativeFaceCollection();
        expect(empty.displayOrder, isEmpty);
        expect(empty.displayOrder, same(empty.displayOrder));

        final f1 = NativeWatchFace(
          kTestFace1,
          'b1',
          2,
          configurationJson: '{}',
        );
        final f2 = NativeWatchFace(
          kTestFace2,
          'b2',
          2,
          configurationJson: '{}',
        );
        final collection = NativeFaceCollection(
          ordered: const [kTestFace2],
          faces: [f1, f2],
        );
        final firstRead = collection.displayOrder;
        final secondRead = collection.displayOrder;
        expect(firstRead, [kTestFace2, kTestFace1]);
        expect(secondRead, same(firstRead));
        expect(() => firstRead.add('x'), throwsUnsupportedError);
      },
    );

    test(
      'NativeFaceTemplate.withConfiguration fast-path preserves configuration and key',
      tags: ['unit', 'assets'],
      () async {
        final sections = await NativeGalleryCollections.load();
        final variant = sections
            .expand((s) => s.variants)
            .firstWhere((v) => !v.template.requiresPhotos);
        final fast = variant.template.withConfiguration(
          variant.configurationJson,
          configuration: variant.configuration,
          configurationKey: variant.configurationKey,
          frozen: true,
        );
        expect(fast.configurationJson, variant.configurationJson);
        expect(fast.defaultConfiguration, same(variant.configuration));
        expect(fast.defaultConfigurationKey, variant.configurationKey);
      },
    );

    testWidgets(
      'NativeFaceGallery.isLoaded skips redundant _loadProfiles rebuild in NativeFaceEditorScreen',
      tags: ['widget', 'assets'],
      (tester) async {
        final profiles = await tester.runAsync(NativeFaceGallery.load);
        expect(NativeFaceGallery.isLoaded, isTrue);

        final profile = profiles!.singleWhere(
          (p) => p.family == 'type:color rich',
        );
        SharedPreferences.setMockInitialValues({});
        final events = StreamController<dynamic>();
        addTearDown(events.close);
        final bridge = WatchBridgeService(events: events.stream);
        final provider = WatchProvider(
          storage: SettingsStorage(await SharedPreferences.getInstance()),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
          ownsApiService: true,
        );
        addTearDown(provider.dispose);

        final report = nativeFaceReport(
          DateTime.now().millisecondsSinceEpoch,
          json: profile.configurationJson,
        );
        for (final row in report['faceCollectionFaces'] as List) {
          row['bundle'] = '';
        }
        events.add({'type': 'connection', 'data': report});
        await tester.pump();

        await tester.pumpWidget(
          ChangeNotifierProvider.value(
            value: provider,
            child: CupertinoApp(
              home: NativeFaceEditorScreen(
                face: provider.nativeFaces.collection.faces.first,
                pair: kTestPair,
                epoch: kTestEpoch,
              ),
            ),
          ),
        );
        // Flush all microtasks: if _loadProfiles() had been invoked, awaiting
        // NativeFaceGallery.load() would call setState(() {}) and mark the
        // NativeFaceEditorScreen element dirty.
        await tester.idle();
        final editorElement = tester.element(
          find.byType(NativeFaceEditorScreen),
        );
        expect(editorElement.dirty, isFalse);

        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'NativeFacePreviewCaption takes sync fast-path without mounting NativeUnifiedPreviewResolver when resolved',
      tags: ['widget', 'assets'],
      (tester) async {
        final profiles = await tester.runAsync(NativeFaceGallery.load);
        final template = profiles!.firstWhere(
          (p) => !p.requiresPhotos && p.defaultConfigurationKey != null,
        );
        final key = template.defaultConfigurationKey!;
        await tester.runAsync(() async {
          await NativeComponentPreviews.resolveAsync(
            template.family,
            template.defaultConfiguration,
            configurationKey: key,
          );
          await NativeConfiguredPreviews.catalog.resolve(key);
        });

        await tester.pumpWidget(
          CupertinoApp(
            home: NativeFacePreviewCaption(
              template: template,
              configuration: template.defaultConfiguration,
              configurationKey: key,
            ),
          ),
        );
        expect(find.byType(NativeUnifiedPreviewResolver), findsNothing);
        expect(find.byType(Text), findsOneWidget);
      },
    );
  });
}
