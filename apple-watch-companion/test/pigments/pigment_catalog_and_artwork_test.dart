import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:ui' as ui;
import 'package:crypto/crypto.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_pigment_section.dart';
import 'package:apple_watch_companion/services/native_face_gallery.dart';
import 'package:apple_watch_companion/services/native_face_pigment.dart';
import 'package:apple_watch_companion/services/native_pigment_check_artwork.dart';
import 'package:apple_watch_companion/services/native_pigment_favorites.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('NativeFacePigment catalog and shade serialization', () {
    test(
      'Captured iPhone complex swatches are scoped and retain exact native PNG bytes',
      tags: ['unit', 'assets'],
      () async {
        const hash =
            '09c339e7f7d1dbf583f1a63b860ff75f3709697be6e609b009dcd4a7b99d8b73';
        final profiles = await NativeFaceGallery.load();
        const captures = {
          'type:x-large rich': 'multicolor',
          'type:whistler-digital': 'multicolor',
          'bundle:com.apple.NTKCloudrakerFaceBundle': 'special.multicolor',
          'type:activity analog rich': 'special.multicolor',
          'bundle:com.apple.NTKKapacitorFaceBundle': 'dolomite.dynamic',
          'bundle:com.apple.NTKShibaFaceBundle': 'color 3000',
        };
        String? asset;
        for (final entry in captures.entries) {
          final section = profiles
              .singleWhere((p) => p.family == entry.key)
              .pigmentSection('color')!;
          final pigment = section.options[entry.value]!;
          expect(
            pigment.image,
            'assets/native_faces/pigment_swatches/$hash.png',
          );
          expect(pigment.color, isNull);
          expect(pigment.supportsShade, isFalse);
          expect(pigment.shadeImageMask, isFalse);
          asset = pigment.image;
        }
        final png = await rootBundle.load(asset!);
        expect(png.getUint32(16), 127);
        expect(png.getUint32(20), 127);
        expect(
          sha256
              .convert(
                png.buffer.asUint8List(png.offsetInBytes, png.lengthInBytes),
              )
              .toString(),
          hash,
        );
        // Device-specific Ultra captures are still unavailable; do not reuse artwork
        // merely because their previous Watch thumbnail was a shared pigment record.
        for (final family in [
          'bundle:com.apple.NTKLeghornFaceBundle',
          'bundle:com.apple.NTKFoghornFaceBundle',
        ]) {
          final pigment = profiles
              .singleWhere((p) => p.family == family)
              .pigmentSection('color')!
              .options['special.multicolor']!;
          expect(
            pigment.image,
            endsWith(
              '6655e6efb928453fc319df17d586316723c85a8db984ea0ab0c7564e227c3080.png',
            ),
          );
        }
      },
    );

    test(
      'Native shade serialization is canonical, scoped and preserves opaque data',
      tags: ['unit', 'assets'],
      () async {
        final profiles = await NativeFaceGallery.load();
        final profile = profiles.singleWhere(
          (p) => p.family == 'type:california',
        );
        final section = profile.pigmentSection('color')!;
        final pigment = section.options['standard.orange']!;
        expect(pigment.supportsShade, true);
        expect(pigment.color!.colorSpace, ui.ColorSpace.extendedSRGB);
        for (var percent = 0; percent <= 100; percent++) {
          final token = pigment.tokenAt(percent);
          expect(pigment.percentFor(token), percent);
          expect(section.optionFor(token), 'standard.orange');
          expect(profile.valueTitle('color', token, 'en'), 'ORANGE');
        }
        expect(pigment.tokenAt(50), 'standard.orange');
        expect(pigment.tokenAt(0), 'standard.orange:0.00');
        expect(pigment.tokenAt(100), 'standard.orange:1.00');
        for (final value in [
          'standard.orange:0.50',
          'standard.orange:.2',
          'standard.orange:0.123',
          'standard.orange:NaN',
          'standard.orange:1e308',
          'standard.orange:2.00',
          'invented:0.25',
          'Pistachio:0.25',
        ]) {
          expect(section.accepts(value), false);
        }
        final config =
            jsonDecode(profile.configurationJson) as Map<String, dynamic>;
        config['customization']['unknown'] = {
          'keep': [1, 'opaque'],
        };
        config['complications'] = {
          'center': {
            'descriptor': 'keep',
            'intent': {'opaque': 'data'},
          },
        };
        final before = jsonDecode(jsonEncode(config)) as Map<String, dynamic>;
        profile.selectPigment(config, 'color', pigment.tokenAt(25));
        expect(config['customization']['color'], 'standard.orange:0.25');
        (before['customization'] as Map)['color'] = 'standard.orange:0.25';
        expect(config, before);
        expect(
          () => profile.selectOption(config, 'color', 'standard.orange:0.25'),
          throwsFormatException,
        );
        expect(
          () => profile.selectPigment(config, 'style', 'standard.orange:0.25'),
          throwsFormatException,
        );
        expect(
          () => profile.selectPigment(config, 'color', 'invented:0.25'),
          throwsFormatException,
        );
        expect(profile.package(configuration: config), isNotEmpty);
      },
    );

    test(
      'Native metadata retains swatches and only enables proven gradients',
      tags: ['unit', 'assets'],
      () async {
        final profiles = await NativeFaceGallery.load();
        final sections = profiles.expand((p) => p.pigmentSections).toList();
        expect(sections, hasLength(42));
        expect(
          sections
              .expand((s) => s.options.values)
              .where((p) => p.supportsShade),
          hasLength(513),
        );
        final legacy = profiles.singleWhere(
          (p) => p.family == 'type:simple rich',
        );
        expect(
          legacy
              .pigmentSection('color')!
              .options
              .values
              .any((p) => p.supportsShade),
          true,
        );
        final california = profiles.singleWhere(
          (p) => p.family == 'type:california',
        );
        final pigment = california
            .pigmentSection('color')!
            .options['standard.orange']!;
        final quarter = pigment.colorAt(25);
        expect(quarter.r, closeTo(.982352941, 1e-5));
        expect(quarter.g, closeTo(.598039215, 1e-5));
        expect(quarter.b, closeTo(.509803922, 1e-5));
        for (final section in sections) {
          expect(
            section.options.values.every(
              (p) => p.color != null || p.image != null,
            ),
            true,
          );
          for (final pigment in section.options.values.where(
            (p) => p.supportsShade,
          )) {
            expect(
              pigment.percentFor(pigment.tokenAt(pigment.defaultPercent!)),
              pigment.defaultPercent,
            );
          }
        }
        for (final family in [
          'type:blackcomb',
          'type:whistler-subdials',
          'bundle:com.apple.NTKEsterbrookFaceBundle',
          'bundle:com.apple.NTKUnity2025FaceBundle',
        ]) {
          final section = profiles
              .singleWhere((p) => p.family == family)
              .pigmentSection('color');
          expect(section, isNotNull, reason: family);
          expect(section!.options, isNotEmpty, reason: family);
          expect(
            section.choices.values.first.title('ru-RU'),
            isNotEmpty,
            reason: family,
          );
        }
      },
    );

    test(
      'Activity Analog uses its controller palette and preserves native shade edits',
      tags: ['unit', 'assets'],
      () async {
        final profiles = await NativeFaceGallery.load();
        final profile = profiles.singleWhere(
          (p) => p.family == 'type:activity analog rich',
        );
        final section = profile.pigmentSection('color')!;
        final red = section.options['standard.red']!;
        final orange = section.options['standard.orange']!;
        expect(red.color!.r, closeTo(1, 1e-5));
        expect(red.color!.g, closeTo(.160784319, 1e-5));
        expect(red.color!.b, closeTo(.258823544, 1e-5));
        expect(orange.color!.g, closeTo(.396078438, 1e-5));
        expect(red.image, isNot(orange.image));
        expect(red.supportsShade, true);
        expect(red.shadeImageMask, true);
        expect(orange.colorAt(25).g, closeTo(.598039219, 1e-5));
        final multi = section.options['special.multicolor']!;
        expect(multi.color, isNull);
        expect(multi.image, isNotNull);
        expect(multi.supportsShade, false);
        expect(multi.shadeImageMask, false);

        final configuration =
            jsonDecode(profile.configurationJson) as Map<String, dynamic>;
        final original =
            jsonDecode(jsonEncode(configuration)) as Map<String, dynamic>;
        profile.selectPigment(configuration, 'color', orange.tokenAt(25));
        (original['customization'] as Map)['color'] = 'standard.orange:0.25';
        expect(configuration, original);
        expect(profile.package(configuration: configuration), isNotEmpty);
      },
    );

    test(
      'Corrupt pigment metadata cannot invent tokens, files or shader values',
      tags: ['unit'],
      () {
        final valid = {
          'rgba': [.2, .4, 1.1, 1],
          'base': 'native.orange',
          'percent': 50,
          'stops': [
            [.5, .7, 1.2, 1],
            [.2, .4, 1.1, 1],
            [.1, .2, .7, 1],
          ],
        };
        final pigment = NativeFacePigment.fromJson(valid);
        expect(pigment.color!.b, 1.1);
        expect(pigment.colorAt(25).b, closeTo(1.15, 1e-10));
        for (final invalid in [
          {
            ...valid,
            'rgba': [double.nan, 0, 0, 1],
          },
          {
            ...valid,
            'rgba': [0, 0, 0, 2],
          },
          {
            ...valid,
            'rgba': [0, 0, 3, 1],
          },
          {...valid, 'image': '../secret.png'},
          {...valid, 'base': 'native.orange:0.20'},
          {...valid, 'percent': 101},
          {...valid, 'shadeImageMask': true},
          {...valid, 'shadeImageMask': 'yes'},
          {
            ...valid,
            'stops': [
              [0, 0, 0, 1],
            ],
          },
        ]) {
          expect(
            () => NativeFacePigment.fromJson(invalid),
            throwsFormatException,
          );
        }
        for (final values in [
          [
            ['invented', 0],
          ],
          [
            ['native.orange', 1],
          ],
          [
            ['native.orange', 0],
            ['native.orange', 0],
          ],
          [
            ['native.orange:0.50', 0],
          ],
        ]) {
          expect(
            () => NativeFacePigmentSection.fromJson(
              {'field': 'color', 'mode': 10, 'values': values},
              {
                'color': ['native.orange', 'native.orange:0.50'],
              },
              [pigment],
            ),
            throwsFormatException,
          );
        }
      },
    );
  });

  group('NativePigmentCheckArtwork', () {
    test(
      'Native glyph metadata rejects altered geometry, appearance and paths',
      tags: ['unit'],
      () {
        final valid = {
          'version': 1,
          'appearance': 'dark',
          'primaryTransform': 'clampSRGB',
          'width': 112 / 3,
          'height': 112 / 3,
          'paletteImage': '${'a' * 64}.png',
          'templateImage': '${'b' * 64}.png',
        };
        expect(NativePigmentCheckArtwork.fromJson(valid).width, 112 / 3);
        for (final invalid in [
          {...valid, 'version': 1.0},
          {...valid, 'appearance': 'light'},
          {...valid, 'primaryTransform': 'unproven'},
          {...valid, 'width': double.nan},
          {...valid, 'height': 97},
          {...valid, 'height': 12},
          {...valid, 'paletteImage': '../check.png'},
          {...valid, 'extra': true},
        ]) {
          expect(
            () => NativePigmentCheckArtwork.fromJson(invalid),
            throwsFormatException,
          );
        }
      },
    );

    for (final primary in [
      null,
      const Color(0xFFFF0000),
      const Color(0xFF0000FF),
    ]) {
      testWidgets(
        'Native check retains geometry and fixed black role for $primary',
        tags: ['widget', 'assets'],
        (tester) async {
          final profiles = await tester.runAsync(NativeFaceGallery.load);
          final art = profiles!
              .singleWhere((p) => p.family == 'type:california')
              .pigmentSection('color')!
              .checkArtwork!;
          final boundary = GlobalKey();
          await tester.pumpWidget(
            CupertinoApp(
              home: Center(
                child: RepaintBoundary(
                  key: boundary,
                  child: NativeFacePigmentCheck(artwork: art, primary: primary),
                ),
              ),
            ),
          );
          await tester.pumpAndSettle();
          await tester.runAsync(
            () => precacheImage(
              ExactAssetImage(
                primary == null ? art.templateImage : art.paletteImage,
              ),
              boundary.currentContext!,
            ),
          );
          await tester.pump();
          final widget = tester.widget<Image>(find.byType(Image));
          expect(
            (widget.image as ExactAssetImage).assetName,
            primary == null ? art.templateImage : art.paletteImage,
          );
          expect(
            widget.colorBlendMode,
            primary == null ? null : BlendMode.modulate,
          );
          expect(
            tester.getSize(find.byType(NativeFacePigmentCheck)),
            Size(art.width, art.height),
          );
          final image = (await tester.runAsync(
            () =>
                (boundary.currentContext!.findRenderObject()!
                        as RenderRepaintBoundary)
                    .toImage(pixelRatio: 3),
          ))!;
          final bytes = await tester.runAsync(
            () => image.toByteData(format: ui.ImageByteFormat.rawStraightRgba),
          );
          expect([image.width, image.height], [112, 112]);
          final pixels = bytes!.buffer.asUint8List(
            bytes.offsetInBytes,
            bytes.lengthInBytes,
          );
          var opaqueBlack = 0, opaquePrimary = 0, transparent = 0;
          for (var i = 0; i < pixels.length; i += 4) {
            if (pixels[i + 3] == 0) transparent++;
            if (pixels[i + 3] == 255 &&
                pixels[i] == 0 &&
                pixels[i + 1] == 0 &&
                pixels[i + 2] == 0) {
              opaqueBlack++;
            }
            if (primary != null &&
                pixels[i + 3] == 255 &&
                pixels[i] == (primary.r * 255).round() &&
                pixels[i + 1] == (primary.g * 255).round() &&
                pixels[i + 2] == (primary.b * 255).round()) {
              opaquePrimary++;
            }
          }
          expect(transparent, greaterThan(100));
          expect(opaqueBlack, greaterThan(100));
          if (primary != null) expect(opaquePrimary, greaterThan(100));
          if (primary != null) {
            final fixture = Directory('test/fixtures/native_pigment_check');
            final native = await tester.runAsync(() async {
              final capture = jsonDecode(
                await File('${fixture.path}/capture.json').readAsString(),
              );
              final row = (capture['rows'] as List).singleWhere(
                (r) =>
                    r['primary'] != null &&
                    r['primary'][0] == primary.r &&
                    r['primary'][1] == primary.g &&
                    r['primary'][2] == primary.b,
              );
              final codec = await ui.instantiateImageCodec(
                await File('${fixture.path}/${row['image']}').readAsBytes(),
              );
              final frame = await codec.getNextFrame();
              final result = await frame.image.toByteData(
                format: ui.ImageByteFormat.rawStraightRgba,
              );
              frame.image.dispose();
              codec.dispose();
              return result!;
            });
            final reference = native!.buffer.asUint8List(
              native.offsetInBytes,
              native.lengthInBytes,
            );
            expect(reference.length, pixels.length);
            var maximumRgbDelta = 0, maximumAlphaDelta = 0;
            for (var i = 0; i < pixels.length; i++) {
              final delta = (reference[i] - pixels[i]).abs();
              if (i % 4 == 3) {
                if (delta > maximumAlphaDelta) maximumAlphaDelta = delta;
              } else if (delta > maximumRgbDelta) {
                maximumRgbDelta = delta;
              }
            }
            expect(maximumRgbDelta, lessThanOrEqualTo(1));
            expect(maximumAlphaDelta, 0);
          }
          image.dispose();
          expect(tester.takeException(), isNull);
        },
      );
    }

    testWidgets(
      'All production pigment sections share original check artwork',
      tags: ['widget', 'assets'],
      (tester) async {
        final profiles = await tester.runAsync(NativeFaceGallery.load);
        final data = jsonDecode(
          (await tester.runAsync(
            () =>
                rootBundle.loadString('assets/native_faces/pigments_26_2.json'),
          ))!,
        );
        final sections = profiles!.expand((p) => p.pigmentSections).toList();
        expect(sections, isNotEmpty);
        final art = sections.first.checkArtwork;
        expect(art, isNotNull);
        expect(sections.every((s) => identical(s.checkArtwork, art)), isTrue);
        expect(art!.width, data['checkArtwork']['width']);
      },
    );

    test(
      'Only the check clamps extended coordinates; the face color stays intact',
      tags: ['unit'],
      () {
        final art = NativePigmentCheckArtwork.fromJson({
          'version': 1,
          'appearance': 'dark',
          'primaryTransform': 'clampSRGB',
          'width': 112 / 3,
          'height': 112 / 3,
          'paletteImage': '${'a' * 64}.png',
          'templateImage': '${'b' * 64}.png',
        });
        const original = Color.from(
          alpha: 1,
          red: 1.085,
          green: .249,
          blue: -.178,
          colorSpace: ui.ColorSpace.extendedSRGB,
        );
        final check = art.primaryColor(original)!;
        expect([check.r, check.g, check.b], [1, .249, 0]);
        expect([original.r, original.g, original.b], [1.085, .249, -.178]);
        expect(check.colorSpace, ui.ColorSpace.sRGB);
        expect(art.primaryColor(null), isNull);
      },
    );
  });

  group('NativePigmentFavorites', () {
    late NativeFacePigmentSection california, contour;
    setUpAll(() async {
      await NativeFaceGallery.load();
      california = NativeFaceGallery.profile(
        'type:california',
      )!.pigmentSection('color')!;
      contour = NativeFaceGallery.profile(
        'bundle:com.apple.NTKProteusFaceBundle',
      )!.pigmentSection('color')!;
    });

    test(
      'native identity is global; automatic colors, locked colors and selected shades survive',
      tags: ['unit', 'assets'],
      () async {
        String? saved;
        final store = NativePigmentFavorites(
          persist: (value) async => saved = value,
        );
        final chosen = california.choices.entries.firstWhere(
          (e) => e.value.addable && !e.value.automatic,
        );
        final shared = contour.choices.entries.where(
          (e) => e.value.name == chosen.value.name,
        );
        expect(shared, isNotEmpty);
        expect(store.isVisible(chosen.value), isFalse);
        await store.update({chosen.value.name: true, 'standard.orange': false});
        expect(store.isVisible(shared.first.value), isTrue);
        expect(store.visibleOptions(california), contains('standard.orange'));
        final reloaded = NativePigmentFavorites(
          saved: saved,
          persist: (_) async {},
        );
        expect(reloaded.isVisible(chosen.value), isTrue);
        final automatic = california.choices.entries.firstWhere(
          (e) => e.value.addable && e.value.automatic,
        );
        await reloaded.update({automatic.value.name: false});
        expect(
          reloaded.visibleOptions(california),
          isNot(contains(automatic.key)),
        );
        expect(
          reloaded.visibleOptions(california, selected: automatic.key),
          contains(automatic.key),
        );
        expect(
          reloaded.visibleOptions(california, selected: 'standard.orange:0.25'),
          contains('standard.orange'),
        );
        store.dispose();
        reloaded.dispose();
      },
    );

    test(
      'writes are serialized, failures do not publish and retries keep unrelated colors',
      tags: ['unit', 'assets'],
      () async {
        final gate = Completer<void>();
        final writes = <String>[];
        var fail = false, notifications = 0;
        final store = NativePigmentFavorites(
          persist: (value) async {
            writes.add(value);
            if (writes.length == 1) await gate.future;
            if (fail) throw StateError('storage unavailable');
          },
        )..addListener(() => notifications++);
        final a = california.choices.values.firstWhere(
          (c) => c.addable && !c.automatic,
        );
        final b = california.choices.values.lastWhere(
          (c) => c.addable && !c.automatic,
        );
        final first = store.update({a.name: true});
        final second = store.update({b.name: true});
        await Future<void>.delayed(Duration.zero);
        expect(writes, hasLength(1));
        expect(store.isVisible(a), isFalse);
        gate.complete();
        await first;
        await second;
        expect(notifications, 2);
        expect(jsonDecode(writes.last)['overrides'], {
          a.name: true,
          b.name: true,
        });
        fail = true;
        await expectLater(store.update({a.name: false}), throwsStateError);
        expect(store.isVisible(a), isTrue);
        expect(notifications, 2);
        fail = false;
        await store.update({a.name: false});
        expect(store.isVisible(a), isFalse);
        expect(store.isVisible(b), isTrue);
        store.dispose();
      },
    );

    test(
      'queued stale target and disposed owner cannot publish a color transaction',
      tags: ['unit', 'assets'],
      () async {
        final gate = Completer<void>();
        var writes = 0, current = true;
        final store = NativePigmentFavorites(
          persist: (_) async {
            writes++;
            await gate.future;
          },
        );
        final first = store.update({'seasons.test.a': true});
        final stale = store.update({
          'seasons.test.b': true,
        }, canCommit: () => current);
        await Future<void>.delayed(Duration.zero);
        current = false;
        gate.complete();
        await first;
        expect(await stale, isFalse);
        expect(writes, 1);
        store.dispose();
        expect(await store.update({'seasons.test.c': true}), isFalse);
        expect(writes, 1);
      },
    );

    test(
      'corrupt, oversized and shade-key preferences cannot become manual favorites',
      tags: ['unit', 'assets'],
      () async {
        for (final saved in [
          '{',
          jsonEncode({
            'version': 1,
            'overrides': {'standard.orange:0.50': true},
          }),
          jsonEncode({
            'version': 1,
            'overrides': {'seasons.test': 'yes'},
          }),
          'x' * (1024 * 1024 + 1),
        ]) {
          final store = NativePigmentFavorites(
            saved: saved,
            persist: (_) async {},
          );
          expect(store.visibleOptions(california), isNotEmpty);
          await expectLater(
            store.update({'standard.orange:0.20': true}),
            throwsFormatException,
          );
          store.dispose();
        }
      },
    );

    test(
      'native empty palette fallback and collection locale metadata are validated',
      tags: ['unit', 'assets'],
      () async {
        final section = NativeFaceGallery.profile(
          'bundle:com.apple.NTKVivaldiFaceBundle',
        )!.pigmentSection('color')!;
        expect(section.choices.values.every((c) => c.addable), isTrue);
        final store = NativePigmentFavorites(persist: (_) async {});
        await store.update({
          for (final c in section.choices.values) c.name: false,
        });
        expect(store.visibleOptions(section), isEmpty);
        expect(section.accepts(section.defaultToken!), isTrue);
        expect(
          () => NativePigmentChoice.fromJson({
            'name': 'bad:0.50',
            'collection': 'test',
            'titles': {'en': 'Test'},
            'addable': true,
            'automatic': false,
          }),
          throwsFormatException,
        );
        expect(california.choices.values.first.title('xx'), isNotEmpty);
        store.dispose();
      },
    );
  });
}
