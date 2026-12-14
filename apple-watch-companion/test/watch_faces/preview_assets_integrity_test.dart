@Tags(['assets', 'slow'])
library;

import 'dart:convert';
import 'dart:io';
import 'dart:isolate';
import 'package:crypto/crypto.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_preview.dart';
import 'package:apple_watch_companion/services/native_component_preview_codec.dart';
import 'package:apple_watch_companion/services/native_component_previews.dart';
import 'package:apple_watch_companion/services/native_configured_previews.dart';
import 'package:apple_watch_companion/services/native_face_gallery.dart';
import 'package:apple_watch_companion/services/native_gallery_collections.dart';
import 'package:apple_watch_companion/services/native_indexed_preview_codec.dart';
import 'package:apple_watch_companion/services/native_watch_face_archive.dart';
import '../support/native_preview_assets.dart';

int _hexBucketIndex(String assetPath) {
  final basename = assetPath.split('/').last;
  if (basename.isEmpty) return 3;
  final first = basename.codeUnitAt(0);
  // '0'-'3' -> 0, '4'-'7' -> 1, '8'-'9'/'a'-'b' -> 2, 'c'-'f' -> 3
  if (first >= 0x30 && first <= 0x33) return 0;
  if (first >= 0x34 && first <= 0x37) return 1;
  if ((first >= 0x38 && first <= 0x39) ||
      first == 0x61 ||
      first == 0x62 ||
      first == 0x41 ||
      first == 0x42) {
    return 2;
  }
  return 3;
}

int _verifyIndexedFrameBucket(List<String> assets) {
  final maps = <String, Uint8List>{};
  var checked = 0;
  for (final asset in assets) {
    final frame = File(asset).readAsBytesSync();
    final mapHash = NativeIndexedPreviewCodec.mapDigest(frame);
    final map = maps[mapHash] ??= File(
      'assets/native_faces/configured_previews/$mapHash.nfpm',
    ).readAsBytesSync();
    final hash = asset.split('/').last.split('.').first;
    final decoded = NativeIndexedPreviewCodec.decode(frame, map, hash);
    if (decoded.width != 422 || decoded.height != 514) {
      throw StateError(
        'Unexpected dimensions ${decoded.width}x${decoded.height} for $asset',
      );
    }
    checked++;
  }
  return checked;
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('Indexed .nfp preview frames SHA-256 verification', () {
    test(
      'Every promoted frame decodes to its build-verified native pixel hash',
      () async {
        final frames = (await allNativePreviewAssets()).values
            .toSet()
            .where((v) => v.endsWith('.nfp'))
            .toList(growable: false);
        expect(frames, isNotEmpty);

        // Partition unique frames across 4 hex-prefix buckets (0-3, 4-7, 8-b, c-f)
        // and verify 100% of frames and exact SHA-256 pixel digests in parallel.
        final buckets = List.generate(4, (_) => <String>[]);
        for (final asset in frames) {
          buckets[_hexBucketIndex(asset)].add(asset);
        }

        final verifiedCounts = await Future.wait([
          for (final bucket in buckets)
            Isolate.run(() => _verifyIndexedFrameBucket(bucket)),
        ]);
        final totalVerified = verifiedCounts.fold<int>(0, (a, b) => a + b);
        expect(totalVerified, frames.length);
      },
      timeout: const Timeout(Duration(minutes: 4)),
    );
  });

  group('Configured .webp and 34-family preview matrix', () {
    test(
      'Every Waypoint native style combination has its own matching verified asset',
      () async {
        final profiles = await NativeFaceGallery.load();
        final template = profiles.singleWhere(
          (p) => p.title('en') == 'Waypoint',
        );
        final configuration =
            jsonDecode(template.configurationJson) as Map<String, dynamic>;
        (configuration['customization'] as Map)['color'] = 'leghorn.hero-3';
        expect(
          NativeConfiguredPreviews.configurationKey(
            template.family,
            configuration['customization'] as Map<String, dynamic>,
          ),
          'df690d33b919565fd363ecdb2e33208bc06eb75e0c2bbb9598ec9a1c7126202c',
        );
        expect(
          NativeFacePreview.option(
            template,
            configuration,
            'color',
            'future-token',
          ),
          isNull,
        );
        final fields = template.options.keys.toList();
        final allAssets = await allNativePreviewAssets();
        var count = 0;
        void visit(int index) {
          if (index == fields.length) {
            expect(
              allAssets[NativeConfiguredPreviews.configurationKey(
                template.family,
                configuration['customization'] as Map<String, dynamic>,
              )],
              isNotNull,
            );
            count++;
            return;
          }
          for (final value in template.options[fields[index]]!) {
            (configuration['customization'] as Map)[fields[index]] = value;
            visit(index + 1);
          }
        }

        visit(0);
        expect(count, 3420);
        (configuration['customization'] as Map)['color'] =
            'unknown-future-token';
        expect(
          NativeConfiguredPreviews.asset(template.family, configuration),
          isNull,
        );
        // Indexed frames and maps are all decoded/hash-checked above.
        // Check the remaining native fallback images here without duplicate I/O.
        for (final asset in allAssets.values.toSet().where(
          (asset) => asset.endsWith('.webp'),
        )) {
          expect((await rootBundle.load(asset)).lengthInBytes, greaterThan(12));
        }
      },
    );

    for (final entry in const {
      'Infograph': 185,
      'GMT': 195,
      'Count Up': 195,
      'Chronograph Pro': 975,
      'California': 7562,
      'Contour': 744,
      'Solar Graph': 1,
      'Pride Threads': 2,
      'Pride Woven': 2,
      'Solar Dial': 2,
      'Motion': 3,
      'Unity': 3,
      'Breathe': 4,
      'Timelapse': 6,
      'Unity Lights': 8,
      'Unity Bloom': 10,
      'Playtime': 18,
      'Nike Globe': 19,
      'Unity Mosaic': 20,
      'Kaleidoscope': 132,
      'Nike Bounce': 134,
      'Nike Digital': 171,
      'Palette': 197,
      'Nike Analog': 232,
      'Nike Compact': 330,
      'Activity Digital': 368,
      'Activity Analog': 370,
      'Stripes': 384,
      'Color': 552,
      'Flow': 696,
      'Simple': 736,
      'Nike Hybrid': 954,
      'Flux': 1080,
      'Exactograph': 1170,
    }.entries) {
      test(
        'Every ${entry.key} configuration has an exact native preview',
        () async {
          final templates = await NativeFaceGallery.load();
          final template = templates.singleWhere(
            (t) => t.title('en') == entry.key,
          );
          final configuration =
              jsonDecode(template.configurationJson) as Map<String, dynamic>;
          final fields = template.options.keys.toList();
          final allAssets = await allNativePreviewAssets();
          var checked = 0;
          void visit(int index) {
            if (index == fields.length) {
              expect(
                allAssets[NativeConfiguredPreviews.keyFor(
                  template.family,
                  configuration,
                )],
                isNotNull,
                reason: jsonEncode(configuration['customization']),
              );
              checked++;
              return;
            }
            for (final value in template.options[fields[index]]!) {
              (configuration['customization'] as Map)[fields[index]] = value;
              visit(index + 1);
            }
          }

          visit(0);
          expect(checked, entry.value);
          await NativeConfiguredPreviews.resolve(
            template.family,
            configuration,
          );
          expect(
            NativeFacePreview.caption(template, configuration),
            isNot(contains('Default')),
          );
          (configuration.putIfAbsent('customization', () => <String, dynamic>{})
                  as Map)['color'] =
              'future-unknown-color';
          expect(
            NativeConfiguredPreviews.asset(template.family, configuration),
            isNull,
          );
        },
      );
    }
  });

  group('Component .nfc reference decodes and shade coverage', () {
    test(
      'Dart worker matches every independently validated native reconstruction',
      () async {
        final definitions = NativeComponentPreviews.decodeManifest(
          await rootBundle.loadString(
            'assets/native_faces/component_previews/catalog.json',
          ),
        );
        final reports =
            jsonDecode(
                  File(
                    'test/fixtures/native_faces/face_components.json',
                  ).readAsStringSync(),
                )
                as List;
        for (final report in reports) {
          for (final reference in report['references']) {
            final percent = reference['percent'] as int;
            final configuration = <String, dynamic>{
              'customization': <String, dynamic>{
                'detail': report['detail'],
                'color': percent == 50
                    ? report['base']
                    : '${report['base']}:${(percent / 100).toStringAsFixed(2)}',
              },
            };
            final original = jsonEncode(configuration);
            final request = NativeComponentPreviews.resolve(
              'type:activity analog rich',
              configuration,
              entries: definitions,
            )!;
            final bytes = Uint8List.sublistView(
              await rootBundle.load(request.asset),
            );
            final digest = request.asset.split('/').last.split('.').first;
            final pixels = NativeComponentPreviewCodec.decode(
              bytes,
              digest,
              request.colors,
            );
            expect(
              sha256.convert(pixels.rgba).toString(),
              reference['reconstructedRgbaSha256'],
              reason: '${report['base']} ${report['detail']} $percent',
            );
            expect(jsonEncode(configuration), original);
          }
        }
      },
    );

    test(
      'Every native Activity Analog slider color supports both styles at all canonical positions',
      () async {
        final templates = await NativeFaceGallery.load();
        final template = templates.singleWhere(
          (t) => t.family == 'type:activity analog rich',
        );
        final section = template.pigmentSection('color')!;
        final definitionText = await rootBundle.loadString(
          'assets/native_faces/component_previews/catalog.json',
        );
        final entries = NativeComponentPreviews.decodeManifest(definitionText);
        final colors = section.options.values
            .where((p) => p.supportsShade)
            .toList();
        expect(colors.length, 19);
        final assets = <String>{};
        var checked = 0;
        for (final color in colors) {
          for (final detail in template.options['detail']!) {
            for (var percent = 0; percent <= 100; percent++) {
              final configuration = <String, dynamic>{
                'customization': <String, dynamic>{
                  'color': color.tokenAt(percent),
                  'detail': detail,
                },
              };
              final before = jsonEncode(configuration);
              final request = NativeComponentPreviews.resolve(
                template.family,
                configuration,
                entries: entries,
              );
              expect(
                request,
                isNotNull,
                reason: '$detail ${color.tokenAt(percent)}',
              );
              expect(jsonEncode(configuration), before);
              assets.add(request!.asset);
              checked++;
            }
          }
        }
        expect(checked, 3838);
        expect(assets.length, 2);
      },
    );

    test(
      'Published sharded NFCP v2 catalog resolves and decodes real watchOS 26.2 families',
      () async {
        final profiles = await NativeFaceGallery.load();
        await NativeComponentPreviews.load();
        var decodedCount = 0;
        for (final family in [
          'bundle:com.apple.NTKSeltzerFaceBundle',
          'bundle:com.apple.NTKCollieFaceBundle',
          'type:whistler-subdials',
          'bundle:com.apple.NTKFoghornFaceBundle',
          'type:utility rich',
        ]) {
          final profile = profiles.singleWhere((p) => p.family == family);
          final config =
              jsonDecode(profile.configurationJson) as Map<String, dynamic>;
          final req = await NativeComponentPreviews.resolveAsync(
            family,
            config,
          );
          if (req == null) continue;
          final bytes = Uint8List.sublistView(await rootBundle.load(req.asset));
          final digest = req.asset.split('/').last.split('.').first;
          final pixels = NativeComponentPreviewCodec.decode(
            bytes,
            digest,
            req.colors,
          );
          expect(pixels.width, 422);
          expect(pixels.height, 514);
          expect(pixels.rgba.length, 422 * 514 * 4);
          decodedCount++;
        }
        expect(decodedCount, greaterThanOrEqualTo(3));
        // Verify continuous shade slider resolves cleanly on Lunar
        final lunar = profiles.singleWhere(
          (p) => p.family == 'bundle:com.apple.NTKSeltzerFaceBundle',
        );
        final lunarCfg =
            jsonDecode(lunar.configurationJson) as Map<String, dynamic>;
        final shadePigment = lunar
            .pigmentSection('color')!
            .options['standard.orange']!;
        lunarCfg['customization']['color'] = shadePigment.tokenAt(25);
        final shadeReq = await NativeComponentPreviews.resolveAsync(
          lunar.family,
          lunarCfg,
        );
        expect(shadeReq, isNotNull);
        final shadeBytes = Uint8List.sublistView(
          await rootBundle.load(shadeReq!.asset),
        );
        final shadePixels = NativeComponentPreviewCodec.decode(
          shadeBytes,
          shadeReq.asset.split('/').last.split('.').first,
          shadeReq.colors,
        );
        expect(shadePixels.rgba.length, 422 * 514 * 4);
        // Verify fixed-only color strictly rejects shade fractions
        lunarCfg['customization']['color'] = 'standard.red:0.25';
        expect(
          await NativeComponentPreviews.resolveAsync(lunar.family, lunarCfg),
          isNull,
        );
      },
    );
  });

  group('Factory presets and firmware templates integrity', () {
    test(
      'All 230 factory appearance presets retain family metadata and leave default profiles immutable',
      () async {
        final profiles = await NativeFaceGallery.load();
        final before = {
          for (final p in profiles) p.family: p.configurationJson,
        };
        final raw = await rootBundle.loadString(
          'assets/native_faces/gallery_collections_26_2.json',
        );
        final rows = NativeGalleryCollections.decode(raw);
        expect(rows, hasLength(56));
        expect(rows.expand((s) => s.variants), hasLength(230));
        final loadedSections = await NativeGalleryCollections.load();
        final photosSection = loadedSections.singleWhere(
          (s) => s.variants.any((v) => v.template.requiresPhotos),
        );
        expect(photosSection.title('en'), 'Photos');
        expect(photosSection.title('ru-RU'), 'Фото');
        final california = rows.singleWhere(
          (s) => s.title('en') == 'California',
        );
        expect(california.variants, hasLength(6));
        final preset = california.variants.first;
        expect(preset.configuration, same(preset.configuration));
        expect(
          () => preset.configuration['customization'] = {},
          throwsUnsupportedError,
        );
        expect(
          () => (preset.configuration['customization'] as Map)['color'] =
              'changed',
          throwsUnsupportedError,
        );
        final native = jsonDecode(raw) as Map;
        for (var i = 0; i < rows.length; i++) {
          for (var j = 0; j < rows[i].variants.length; j++) {
            final variant = rows[i].variants[j];
            final candidate = variant.template.withConfiguration(
              variant.configurationJson,
            );
            expect(candidate.configurationJson, variant.configurationJson);
            expect(
              variant.configuration['customization'],
              native['sections'][i]['variants'][j]['customization'],
            );
            expect(candidate.options, same(variant.template.options));
            expect(candidate.package(), isNotEmpty);
            final configured = await NativeConfiguredPreviews.resolve(
              variant.template.family,
              variant.configuration,
            );
            final component = configured == null
                ? await NativeComponentPreviews.resolveAsync(
                    variant.template.family,
                    variant.configuration,
                  )
                : null;
            expect(
              configured != null || component != null,
              isTrue,
              reason:
                  'Every gallery card needs an exact native appearance image (${variant.template.family})',
            );
            expect(
              variant.template.configurationJson,
              before[variant.template.family],
            );
            expect(
              variant.configuration.containsKey('resource directory'),
              false,
            );
          }
        }
        for (final p in profiles) {
          expect(p.configurationJson, before[p.family]);
        }
      },
    );

    test(
      'Every firmware template produces a resource-free native package',
      () async {
        final first = NativeFaceGallery.load();
        expect(identical(first, NativeFaceGallery.load()), isTrue);
        final templates = await first;
        expect(templates.length, 56);
        expect(templates.map((v) => v.family).toSet().length, templates.length);
        expect(
          templates.map((v) => v.previewAsset).toSet().length,
          templates.length,
        );
        for (final template in templates) {
          if (template.requiresPhotos) {
            expect(template.package, throwsFormatException);
            continue;
          }
          final preview = await rootBundle.load(template.previewAsset);
          expect(preview.buffer.asUint8List(preview.offsetInBytes, 8), [
            137,
            80,
            78,
            71,
            13,
            10,
            26,
            10,
          ]);
          final config = NativeWatchFaceArchive.configuration(
            template.package(),
          );
          expect(
            NativeWatchFaceArchive.familyIdentity(config),
            template.family,
          );
          expect(config, jsonDecode(template.configurationJson));
          for (final key in ['complications', 'resource directory']) {
            expect(config.containsKey(key), isFalse);
          }
          if (template.family == 'bundle:com.apple.NTKAkitaFaceBundle') {
            final customData = config['customData'] as Map;
            expect(customData.keys, ['morphConfig']);
            expect(customData['morphConfig'], isA<String>());
          } else {
            expect(config.containsKey('customData'), isFalse);
          }
          final defaults = config['customization'] as Map? ?? const {};
          for (final field in template.options.keys) {
            expect(template.options[field], contains(defaults[field]));
          }
        }
        final waypoint = NativeFaceGallery.profile(
          'bundle:com.apple.NTKLeghornFaceBundle',
        )!;
        expect(waypoint.title('de'), 'Waypoint');
        expect(waypoint.options['style'], containsAll(['analog', 'digital']));
        expect(waypoint.slotFamilies['top left'], [8]);
        final wayfinder = NativeFaceGallery.profile(
          'bundle:com.apple.NTKGalleonFaceBundle',
        )!;
        expect(wayfinder.title('en'), 'Wayfinder');
        expect(wayfinder.slotFamilies.keys, contains('slot 1'));
        expect(
          NativeFaceGallery.profile(
            'bundle:com.apple.NTKFoghornFaceBundle',
          )!.title('en'),
          'Modular Ultra',
        );
        expect(templates.any((v) => v.family.startsWith('type:')), isTrue);
        // Verify newly unlocked watchOS 26.2 resource-free families & localization
        const expectedNew = {
          'type:blackcomb': ('Meridian', 'Меридиан'),
          'type:whistler-subdials': ('Modular Compact', 'Модули (компактный)'),
          'bundle:com.apple.NTKAkitaFaceBundle': ('Artist', 'Творчество'),
          'bundle:com.apple.NTKEsterbrookFaceBundle': ('Snoopy', 'Снупи'),
          'bundle:com.apple.watchface.Pride2025': (
            'Pride Harmony',
            'Прайд\u00a0— гармония',
          ),
          'bundle:com.apple.NTKUnity2025FaceBundle': (
            'Unity Rhythm',
            'Ритм единства',
          ),
        };
        for (final entry in expectedNew.entries) {
          final profile = NativeFaceGallery.profile(entry.key)!;
          expect(profile.title('en'), entry.value.$1);
          expect(profile.title('ru-RU'), entry.value.$2);
          expect(profile.title('zh-Hans'), isNotEmpty);
          expect(profile.title('ko_KR'), isNotEmpty);
        }
        final artist = NativeFaceGallery.profile(
          'bundle:com.apple.NTKAkitaFaceBundle',
        )!;
        final artistConfig =
            jsonDecode(artist.configurationJson) as Map<String, dynamic>;
        expect(
          () => artist.package(
            configuration: {
              ...artistConfig,
              'customData': {'morphConfig': 'ok', 'injected': 'bad'},
            },
          ),
          throwsFormatException,
        );
        expect(
          () => artist.package(
            configuration: {
              ...artistConfig,
              'customData': {'morphConfig': 123},
            },
          ),
          throwsFormatException,
        );
      },
    );
  });
}
