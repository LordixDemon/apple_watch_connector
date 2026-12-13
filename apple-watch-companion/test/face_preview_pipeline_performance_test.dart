import 'dart:async';
import 'dart:convert';
import 'package:crypto/crypto.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart' show Slider;
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_preview.dart';
import 'package:apple_watch_companion/screens/face_gallery/widgets/native_face_pigment_widgets.dart';
import 'package:apple_watch_companion/services/native_component_preview_codec.dart';
import 'package:apple_watch_companion/services/native_component_preview_image.dart';
import 'package:apple_watch_companion/services/native_component_previews.dart';
import 'package:apple_watch_companion/services/native_configured_previews.dart';
import 'package:apple_watch_companion/services/native_face_gallery.dart';
import 'package:apple_watch_companion/services/native_gallery_collections.dart';
import 'package:apple_watch_companion/services/native_indexed_preview_codec.dart';
import 'package:apple_watch_companion/services/native_indexed_preview_image.dart';
import 'package:apple_watch_companion/services/native_preview_catalog.dart';
import 'package:apple_watch_companion/services/native_preview_decode_queue.dart';
import 'package:apple_watch_companion/services/native_preview_worker_pool.dart';
import 'native_preview_assets.dart';

Uint8List _jsonBytes(Object value) =>
    Uint8List.fromList(utf8.encode(jsonEncode(value)));

String _makeKey(String prefix, String suffixChar) => prefix + suffixChar * 62;

String _makeImage(String key) =>
    'assets/native_faces/configured_previews/$key.nfp';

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

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  test(
    'Worker caches verified NFCP plane across shades, preserves exactness, and downsamples cleanly',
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
      final data = Uint8List.sublistView(await rootBundle.load(firstReq.asset));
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
    () async {
      final allAssets = await allNativePreviewAssets();
      final byMap = <String, List<String>>{};
      for (final asset in allAssets.values.toSet().where(
        (v) => v.endsWith('.nfp'),
      )) {
        final frame = Uint8List.sublistView(await rootBundle.load(asset));
        final mapDigest = NativeIndexedPreviewCodec.mapDigest(frame);
        final list = byMap.putIfAbsent(mapDigest, () => []);
        list.add(asset);
        if (list.length >= 2) break;
      }
      final sharedEntry = byMap.entries.firstWhere((e) => e.value.length >= 2);
      final mapDigest = sharedEntry.key;
      final frameAsset1 = sharedEntry.value[0];
      final frameAsset2 = sharedEntry.value[1];

      final mapBytes = Uint8List.sublistView(
        await rootBundle.load(
          'assets/native_faces/configured_previews/$mapDigest.nfpm',
        ),
      );
      final frame1 = Uint8List.sublistView(await rootBundle.load(frameAsset1));
      final frame2 = Uint8List.sublistView(await rootBundle.load(frameAsset2));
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
        NativeComponentPreviews.isResolved('type:activity analog rich', config),
        isFalse,
      );
      expect(NativeFaceGallery.isLoaded, isFalse);
      expect(NativeFaceGallery.profile('type:activity analog rich'), isNull);

      final profiles = await NativeFaceGallery.load();
      expect(profiles, isNotEmpty);
      expect(NativeFaceGallery.isLoaded, isTrue);
      expect(NativeComponentPreviews.isLoaded, isTrue);
      expect(NativeFaceGallery.profile('type:activity analog rich'), isNotNull);

      await NativeComponentPreviews.resolveAsync(
        'type:activity analog rich',
        config,
      );
      expect(
        NativeComponentPreviews.isResolved('type:activity analog rich', config),
        isTrue,
      );
    },
  );

  test(
    'NativeComponentPreviewImage and NativeIndexedPreviewImage retry when a listener re-attaches during cancellation',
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
      final allAssets = await allNativePreviewAssets();
      final indexedAsset = allAssets.values.firstWhere(
        (v) => v.endsWith('.nfp'),
      );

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
}
