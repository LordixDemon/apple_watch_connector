@Tags(['unit'])
library;

import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'dart:ui' as ui;
import 'package:archive/archive.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:apple_watch_companion/models/custom_face_design.dart';
import 'package:apple_watch_companion/services/custom_face_packager.dart';
import 'package:apple_watch_companion/services/custom_face_palette_extractor.dart';
import 'package:apple_watch_companion/services/custom_face_renderer.dart';
import 'package:apple_watch_companion/services/native_face_gallery.dart';
import 'package:apple_watch_companion/services/native_photos_plist.dart';
import 'package:apple_watch_companion/services/native_watch_face_archive.dart';

Future<ui.Image> _makeTestPhotoImage() async {
  final recorder = ui.PictureRecorder();
  final canvas = Canvas(recorder, const Rect.fromLTWH(0, 0, 240, 290));
  canvas.drawRect(
    const Rect.fromLTWH(0, 0, 240, 290),
    Paint()
      ..shader = const LinearGradient(
        begin: Alignment.topLeft,
        end: Alignment.bottomRight,
        colors: [Color(0xFF0A1628), Color(0xFF1D4E89)],
      ).createShader(const Rect.fromLTWH(0, 0, 240, 290)),
  );
  // Bright vibrant subject in the center for 3D Depth Brush cutout & palette extraction
  canvas.drawCircle(
    const Offset(120, 165),
    68,
    Paint()..color = const Color(0xFFFF6B1A),
  );
  canvas.drawCircle(
    const Offset(120, 145),
    32,
    Paint()..color = const Color(0xFFFFD166),
  );
  final pic = recorder.endRecording();
  final img = await pic.toImage(240, 290);
  pic.dispose();
  return img;
}

Future<ui.Image> _makeTransparentStickerImage() async {
  final recorder = ui.PictureRecorder();
  final canvas = Canvas(recorder, const Rect.fromLTWH(0, 0, 128, 128));
  canvas.drawCircle(
    const Offset(64, 64),
    48,
    Paint()..color = const Color(0xFF00F0FF),
  );
  canvas.drawCircle(
    const Offset(64, 64),
    24,
    Paint()..color = const Color(0xFFFF2E97),
  );
  final pic = recorder.endRecording();
  final img = await pic.toImage(128, 128);
  pic.dispose();
  return img;
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('CustomFaceRenderer, Palette Extractor, Packager & Remix Importer', () {
    test(
      'Auto-Theme palette extractor extracts dominant dark + vibrant orange from photo',
      () async {
        final photo = await _makeTestPhotoImage();
        addTearDown(photo.dispose);
        final theme = await CustomFacePaletteExtractor.extract(photo);
        expect(
          Color(theme.primaryColorValue).computeLuminance(),
          lessThan(0.25),
        );
        expect(theme.watchTimeColorToken, isNotEmpty);
        expect(theme.accentColorValue, isNot(0));
      },
    );

    test(
      'packages Parmesan 3D Depth face with valid mask.style=1 RGBA PNG and watchOS 26.2 manifest',
      () async {
        final alpine = CustomFacePresets.all().first;
        final zip = await CustomFacePackager.package(
          alpine,
          now: DateTime.utc(2026, 12, 3, 10, 9, 30),
        );
        final config = NativeWatchFaceArchive.configuration(zip);
        expect(config['bundle id'], 'com.apple.NTKParmesanFaceBundle');
        expect(config['resource directory'], isTrue);
        expect(config['customization']['content'], 'manual');
        expect(config['customization']['typeface'], 'modern');
        expect(config['customization']['position'], 'dynamic');
        expect(
          config['customization']['color']['slots']['time-color'],
          'seasons.spring2015.white',
        );
        expect(config['complications']['top'], isNotNull);
        expect(config['complications']['bottom'], isNotNull);

        final archive = ZipDecoder().decodeBytes(zip);
        final plistFile = archive.findFile('Resources/Images.plist');
        expect(plistFile, isNotNull);
        final manifest =
            NativePhotosPlist.decode(
                  Uint8List.fromList(plistFile!.content as List<int>),
                )
                as Map<String, dynamic>;
        expect(manifest['version'], 2);
        final assets = manifest['imageList'] as List;
        expect(assets.length, 1);
        final asset = assets.first as Map<String, dynamic>;
        expect(asset['presentationSize'], [552, 672]);
        expect(asset['preferredTimeLayout'], {'alignment': 1, 'scale': 3});

        final layouts = asset['layouts'] as List;
        expect(layouts.length, 16);
        final firstLayoutVal = layouts[1] as Map<String, dynamic>;
        final baseName = firstLayoutVal['baseImageName'] as String;
        final mask = firstLayoutVal['mask'] as Map<String, dynamic>;
        expect(mask['style'], 1);
        final maskName = mask['imageName'] as String;

        final baseFile = archive.findFile('Resources/$baseName');
        final maskFile = archive.findFile('Resources/$maskName');
        expect(baseFile, isNotNull);
        expect(maskFile, isNotNull);
        final baseBytes = Uint8List.fromList(baseFile!.content as List<int>);
        final maskBytes = Uint8List.fromList(maskFile!.content as List<int>);
        expect(baseBytes.length, greaterThanOrEqualTo(1000));
        expect(baseBytes.length, lessThanOrEqualTo(4000000));
        expect(baseBytes[0], 0xFF);
        expect(baseBytes[1], 0xD8);
        expect(maskBytes.length, greaterThanOrEqualTo(1000));
        expect(maskBytes.length, lessThanOrEqualTo(4000000));
        expect(maskBytes.sublist(0, 4), [0x89, 0x50, 0x4E, 0x47]);

        final sampleDir = Platform.environment['EXPORT_STUDIO_SAMPLES_DIR'];
        if (sampleDir != null && sampleDir.isNotEmpty) {
          Directory(sampleDir).createSync(recursive: true);
          File('$sampleDir/ultra_alpine_3d.watchface').writeAsBytesSync(zip);
        }
      },
    );

    test(
      'packages Interactive 3D Photo Depth Brush cutout + transparent PNG sticker into mask.style=1',
      () async {
        final photo = await _makeTestPhotoImage();
        final sticker = await _makeTransparentStickerImage();
        addTearDown(() {
          photo.dispose();
          sticker.dispose();
        });

        const design = CustomFaceDesign(
          id: 'pro-brush-sticker',
          name: '3D Brush & Sticker',
          engine: CustomFaceEngine.photosStudio,
          backgroundKind: CustomBackgroundKind.photo,
          bezelKind: CustomBezelKind.none,
          blurAmount: 2.0,
          filmGrain: 0.12,
          saturation: 1.15,
          aotBrightness: 0.35,
          depthBrushStrokes: [
            CustomDepthBrushStroke(
              points: [
                Offset(0.42, 0.50),
                Offset(0.50, 0.56),
                Offset(0.58, 0.52),
              ],
              radius: 0.11,
            ),
            CustomDepthBrushStroke(
              points: [Offset(0.50, 0.54)],
              radius: 0.03,
              erase: true,
            ),
          ],
          stickerLayers: [
            CustomStickerLayer(
              id: 'stk-logo',
              imagePath: 'mem://sticker.png',
              label: 'Badge',
              x: 0.5,
              y: 0.80,
              size: 0.32,
              inFrontOfClock: true,
            ),
          ],
          timeAlignment: 0,
          timeScale: 2,
          timeColorToken: 'seasons.spring2015.white',
        );

        expect(design.hasForegroundDepthLayer, isTrue);
        final zip = await CustomFacePackager.package(
          design,
          userPhoto: photo,
          stickerImages: {'mem://sticker.png': sticker},
          now: DateTime.utc(2026, 12, 3, 10, 9, 30),
        );
        final archive = ZipDecoder().decodeBytes(zip);
        final manifest =
            NativePhotosPlist.decode(
                  Uint8List.fromList(
                    archive.findFile('Resources/Images.plist')!.content
                        as List<int>,
                  ),
                )
                as Map<String, dynamic>;
        final asset = (manifest['imageList'] as List).first as Map;
        final layoutVal = (asset['layouts'] as List)[1] as Map;
        expect(layoutVal['mask']['style'], 1);
        expect(layoutVal['imageAOTBrightness'], closeTo(0.35, 0.001));

        final sampleDir = Platform.environment['EXPORT_STUDIO_SAMPLES_DIR'];
        if (sampleDir != null && sampleDir.isNotEmpty) {
          Directory(sampleDir).createSync(recursive: true);
          File(
            '$sampleDir/pro_photo_brush_sticker.watchface',
          ).writeAsBytesSync(zip);
        }
      },
    );

    test(
      'packages Multi-Slide (3 slides) + Duotone style-color + Numerals style 2 + Curved Text + Pods and round-trips via Remix',
      tags: ['assets'],
      () async {
        await NativeFaceGallery.load();
        final base = CustomFacePresets.all().firstWhere(
          (p) => p.id == 'preset-swiss-gold',
        );
        final multi = base.copyWith(
          id: 'pro-multi-3',
          name: 'Tri-Slide Luxury',
          photoStyle: 'duotone',
          styleColorToken: 'standard.red',
          numerals: 'style 2',
          aotBrightness: 0.42,
          complicationPodStyle: CustomComplicationPodStyle.metallicRing,
          extraSlides: [
            CustomFaceSlide(
              id: 's2',
              backgroundKind: CustomBackgroundKind.meteorite,
              bezelKind: CustomBezelKind.californiaDial,
              aotBrightness: 0.25,
              timeAlignment: 1,
              timeScale: 2,
            ),
            CustomFaceSlide(
              id: 's3',
              backgroundKind: CustomBackgroundKind.aurora,
              primaryColorValue: 0xFF041016,
              secondaryColorValue: 0xFF00F5A0,
              tertiaryColorValue: 0xFF00D9F5,
              bezelKind: CustomBezelKind.worldCities,
              aotBrightness: 0.60,
              timeAlignment: 0,
              timeScale: 3,
            ),
          ],
        );

        final zip = await CustomFacePackager.package(
          multi,
          now: DateTime.utc(2026, 12, 3, 10, 9, 30),
        );
        final config = NativeWatchFaceArchive.configuration(zip);
        expect(config['customization']['style'], 'duotone');
        expect(config['customization']['numerals'], 'style 2');
        expect(
          config['customization']['color']['slots']['style-color'],
          'standard.red',
        );
        expect(config['customData']['3'], 'standard.red');

        final archive = ZipDecoder().decodeBytes(zip);
        final manifest =
            NativePhotosPlist.decode(
                  Uint8List.fromList(
                    archive.findFile('Resources/Images.plist')!.content
                        as List<int>,
                  ),
                )
                as Map<String, dynamic>;
        final assets = manifest['imageList'] as List;
        expect(assets.length, 3);
        expect((assets[0]['layouts'] as List)[1]['imageAOTBrightness'], 0.42);
        expect((assets[1]['layouts'] as List)[1]['imageAOTBrightness'], 0.25);
        expect((assets[2]['layouts'] as List)[1]['imageAOTBrightness'], 0.60);
        expect(assets[1]['preferredTimeLayout'], {'alignment': 1, 'scale': 2});
        expect(assets[2]['preferredTimeLayout'], {'alignment': 0, 'scale': 3});

        // Verify .watchface Remix importer round-trips all 3 slides & watchOS settings!
        var savedCount = 0;
        final remixed = await CustomFacePackager.importForRemix(
          zip,
          persistPhoto: (_) async => 'mem://photo-${++savedCount}.jpg',
          persistVideo: (_) async => 'mem://vid.mov',
        );
        expect(remixed.engine, CustomFaceEngine.photosStudio);
        expect(remixed.totalSlideCount, 3);
        expect(remixed.photoStyle, 'duotone');
        expect(remixed.styleColorToken, 'standard.red');
        expect(remixed.numerals, 'style 2');
        expect(remixed.aotBrightness, closeTo(0.42, 0.001));
        expect(remixed.extraSlides[0].timeScale, 2);
        expect(remixed.extraSlides[1].timeScale, 3);

        final sampleDir = Platform.environment['EXPORT_STUDIO_SAMPLES_DIR'];
        if (sampleDir != null && sampleDir.isNotEmpty) {
          Directory(sampleDir).createSync(recursive: true);
          File(
            '$sampleDir/pro_multislide_duotone_numerals.watchface',
          ).writeAsBytesSync(zip);
        }
      },
    );

    test(
      'packages Live Motion videoInfo (.mov) matching verified watchOS 26.2 Swift Codable schema',
      () async {
        final realMovFile = File(
          '/tmp/wf_studio/video_test_mp4/Resources/motion.mov',
        );
        final videoBytes = realMovFile.existsSync()
            ? realMovFile.readAsBytesSync()
            : Uint8List.fromList(List<int>.filled(4096, 0x42));

        final base = CustomFacePresets.all().firstWhere(
          (p) => p.id == 'preset-aurora-3d',
        );
        final withMotion = base.copyWith(
          motionClip: const CustomMotionClip(
            videoPath: 'mem://motion.mov',
            durationSec: 1.5,
            stillDisplayTimeSec: 0.75,
            width: 416,
            height: 512,
          ),
        );

        final zip = await CustomFacePackager.package(
          withMotion,
          primaryMotionVideoBytes: videoBytes,
          now: DateTime.utc(2026, 12, 3, 10, 9, 30),
        );
        final archive = ZipDecoder().decodeBytes(zip);
        final manifest =
            NativePhotosPlist.decode(
                  Uint8List.fromList(
                    archive.findFile('Resources/Images.plist')!.content
                        as List<int>,
                  ),
                )
                as Map<String, dynamic>;
        final asset = (manifest['imageList'] as List).first as Map;
        final videoInfo = asset['videoInfo'] as Map;
        expect(videoInfo['videoURL'], endsWith('.mov'));
        expect(videoInfo['duration'], 1.5);
        expect(videoInfo['stillDisplayTime'], 0.75);
        expect(videoInfo['cleanAperture'], [
          [0, 0],
          [416, 512],
        ]);
        expect(
          archive.findFile('Resources/${videoInfo['videoURL']}'),
          isNotNull,
        );

        // Verify procedural animation frame rasterizer produces exact RGBA dimensions
        final frameRgba = await CustomFaceRenderer.renderMotionFrameRgba(
          base,
          0.25,
          width: 64,
          height: 80,
        );
        expect(frameRgba.length, 64 * 80 * 4);

        final sampleDir = Platform.environment['EXPORT_STUDIO_SAMPLES_DIR'];
        if (sampleDir != null && sampleDir.isNotEmpty) {
          Directory(sampleDir).createSync(recursive: true);
          File(
            '$sampleDir/pro_live_motion_video.watchface',
          ).writeAsBytesSync(zip);
        }
      },
    );

    test(
      'pads flat OLED black JPEG and sparse foreground PNG above watchOS 1000-byte sanitizer floor',
      () async {
        const sparse = CustomFaceDesign(
          id: 'sparse-oled',
          name: 'Sparse OLED',
          engine: CustomFaceEngine.photosStudio,
          backgroundKind: CustomBackgroundKind.solid,
          primaryColorValue: 0xFF000000,
          vignette: 0.0,
          timeScrim: 0.0,
          bezelKind: CustomBezelKind.none,
          textLayers: [
            CustomTextLayer(
              id: 't1',
              text: '.',
              fontSize: 8,
              inFrontOfClock: true,
            ),
          ],
          timeAlignment: 0,
          timeScale: 1,
        );
        final zip = await CustomFacePackager.package(
          sparse,
          now: DateTime.utc(2026, 12, 3, 10, 9, 30),
        );
        final archive = ZipDecoder().decodeBytes(zip);
        for (final file in archive.files) {
          if (file.name.endsWith('.jpg') || file.name.endsWith('.png')) {
            expect(
              file.size,
              greaterThanOrEqualTo(1000),
              reason:
                  '${file.name} must exceed watchOS 1000-byte sanitizer floor',
            );
          }
        }
        final sampleDir = Platform.environment['EXPORT_STUDIO_SAMPLES_DIR'];
        if (sampleDir != null && sampleDir.isNotEmpty) {
          Directory(sampleDir).createSync(recursive: true);
          File('$sampleDir/sparse_oled_3d.watchface').writeAsBytesSync(zip);
        }
      },
    );

    test(
      'packages Live 60 FPS Kaleidoscope custom face and round-trips via Remix',
      () async {
        final kaleido = CustomFacePresets.all().firstWhere(
          (p) => p.engine == CustomFaceEngine.kaleidoscopeStudio,
        );
        final zip = await CustomFacePackager.package(
          kaleido,
          now: DateTime.utc(2026, 12, 3, 10, 9, 30),
        );
        final config = NativeWatchFaceArchive.configuration(zip);
        expect(config['face type'], 'kaleidoscope');
        expect(config['resource directory'], isTrue);
        expect(config['customization']['content'], 'asset custom');
        expect(config['customization']['style'], 'radial');
        expect(config['complications']['top left'], isNotNull);
        expect(config['complications']['bottom center'], isNotNull);

        final remixed = await CustomFacePackager.importForRemix(
          zip,
          persistPhoto: (_) async => 'mem://kaleido.jpg',
        );
        expect(remixed.engine, CustomFaceEngine.kaleidoscopeStudio);
        expect(remixed.kaleidoscopeStyle, 'radial');
        expect(remixed.photoPath, 'mem://kaleido.jpg');

        final sampleDir = Platform.environment['EXPORT_STUDIO_SAMPLES_DIR'];
        if (sampleDir != null && sampleDir.isNotEmpty) {
          Directory(sampleDir).createSync(recursive: true);
          File('$sampleDir/live_kaleidoscope.watchface').writeAsBytesSync(zip);
        }
      },
    );

    test(
      'all 12 pro presets render and package without error within watchOS limits',
      tags: ['slow'],
      () async {
        final sampleDir = Platform.environment['EXPORT_STUDIO_SAMPLES_DIR'];
        for (final preset in CustomFacePresets.all(locale: 'en')) {
          final zip = await CustomFacePackager.package(
            preset,
            now: DateTime.utc(2026, 12, 3, 10, 9, 30),
          );
          final config = NativeWatchFaceArchive.configuration(zip);
          expect(config['resource directory'], isTrue);
          if (sampleDir != null && sampleDir.isNotEmpty) {
            Directory(sampleDir).createSync(recursive: true);
            File('$sampleDir/${preset.id}.watchface').writeAsBytesSync(zip);
          }
        }
      },
    );

    test(
      'renderer handles missing foreground stickers, curved emoji/stroke/gradient text, zero canvas, Liquid Glass 3rd stop, and all 6 watchOS photoStyle filters',
      () async {
        // 1. Missing foreground sticker image -> hasPaintableForeground == false, no empty mask PNG emitted!
        const missingStickerDesign = CustomFaceDesign(
          id: 'missing-stk',
          name: 'Missing Sticker',
          engine: CustomFaceEngine.photosStudio,
          bezelKind: CustomBezelKind.none,
          stickerLayers: [
            CustomStickerLayer(
              id: 'stk-missing',
              imagePath: '/nonexistent/missing.png',
              inFrontOfClock: true,
            ),
          ],
        );
        expect(
          CustomFaceRenderer.hasPaintableForeground(missingStickerDesign),
          isFalse,
        );
        final renderedMissing = await CustomFaceRenderer.renderForWatch(
          missingStickerDesign,
        );
        expect(renderedMissing.foregroundMaskPng, isNull);

        // 2. Curved emoji text + stroke + gradient + rotation + straight gradient text + Liquid Glass 3rd stop + glow emblems
        const richDesign = CustomFaceDesign(
          id: 'rich-render',
          name: 'Rich Render',
          engine: CustomFaceEngine.photosStudio,
          backgroundKind: CustomBackgroundKind.liquidGlass,
          primaryColorValue: 0xFF0A1228,
          secondaryColorValue: 0xFF1F6FEB,
          tertiaryColorValue: 0xFFFF2E97,
          accentColorValue: 0xFF00F0FF,
          emblemLayers: [
            CustomEmblemLayer(
              id: 'e1',
              shape: CustomEmblemShape.steeringWheel,
              glow: true,
              inFrontOfClock: true,
            ),
            CustomEmblemLayer(
              id: 'e2',
              shape: CustomEmblemShape.infinity,
              glow: true,
            ),
            CustomEmblemLayer(
              id: 'e3',
              shape: CustomEmblemShape.musicNote,
              glow: true,
            ),
          ],
          textLayers: [
            CustomTextLayer(
              id: 't-top',
              text: '🏔️ SWISS',
              arcMode: CustomTextArcMode.topArc,
              rotationDeg: 25,
              strokeWidth: 1.8,
              gradientEndColorValue: 0xFFFF6B1A,
              inFrontOfClock: true,
            ),
            CustomTextLayer(
              id: 't-bot',
              text: 'CHRONO 26.2',
              arcMode: CustomTextArcMode.bottomArc,
              rotationDeg: -15,
              strokeWidth: 1.2,
              gradientEndColorValue: 0xFF00F0FF,
            ),
            CustomTextLayer(
              id: 't-straight',
              text: 'GRADIENT',
              gradientEndColorValue: 0xFFFFDC3C,
              strokeWidth: 1.5,
            ),
          ],
        );
        final renderedRich = await CustomFaceRenderer.renderForWatch(
          richDesign,
        );
        expect(renderedRich.baseJpeg.length, greaterThanOrEqualTo(1000));
        expect(renderedRich.foregroundMaskPng, isNotNull);
        final anchor0 = CustomFaceRenderer.curvedTextAnchor(
          const Size(200, 240),
          richDesign.textLayers.first.copyWith(rotationDeg: 0),
        );
        final anchorRot = CustomFaceRenderer.curvedTextAnchor(
          const Size(200, 240),
          richDesign.textLayers.first,
        );
        expect((anchorRot - anchor0).distance, greaterThan(10.0));

        // 3. Zero-size canvas & all 6 watchOS photoStyle preview filters paint without throwing
        final photo = await _makeTestPhotoImage();
        addTearDown(photo.dispose);
        final zeroRec = ui.PictureRecorder();
        final zeroCanvas = Canvas(zeroRec);
        const CustomFaceStagePainter(
          design: richDesign,
        ).paint(zeroCanvas, Size.zero);
        zeroRec.endRecording().dispose();

        for (final style in const [
          'bw',
          'monotone',
          'duotone',
          'tritone',
          'colorBackdrop',
          'colorBackdropMono',
        ]) {
          final styled = richDesign.copyWith(
            backgroundKind: CustomBackgroundKind.photo,
            photoStyle: style,
            styleColorToken: style == 'tritone'
                ? 'tritone.tritone-02'
                : 'seasons.fall2015.orange',
            saturation: 0.0,
            depthBrushStrokes: const [
              CustomDepthBrushStroke(points: [Offset(0.5, 0.5)], radius: 0.1),
            ],
          );
          expect(
            CustomFaceRenderer.watchOsPhotoStyleFilter(styled),
            isNotNull,
            reason: 'Filter should exist for photoStyle=$style',
          );
          final rec = ui.PictureRecorder();
          final canvas = Canvas(rec, const Rect.fromLTWH(0, 0, 120, 146));
          CustomFaceStagePainter(
            design: styled,
            userPhoto: photo,
            selectedLayerId: 't-top',
            showDepthBrushOverlay: true,
          ).paint(canvas, const Size(120, 146));
          final pic = rec.endRecording();
          final imgOut = await pic.toImage(120, 146);
          imgOut.dispose();
          pic.dispose();
        }
      },
    );

    test(
      'Remix importer preserves mask.style=1 foreground PNG, picks preferredTimeLayout, accepts kaleidoscope rich, and rejects corrupt archives cleanly',
      tags: ['assets'],
      () async {
        await NativeFaceGallery.load();
        // 1. Round-trip 3D foreground mask.style=1 PNG into a fullCanvas foreground sticker
        final alpine = CustomFacePresets.all().first;
        final zip = await CustomFacePackager.package(
          alpine,
          now: DateTime.utc(2026, 12, 3, 10, 9, 30),
        );
        var stickerSaves = 0;
        final remixed = await CustomFacePackager.importForRemix(
          zip,
          persistPhoto: (_) async => 'mem://base.jpg',
          persistSticker: (_) async => 'mem://mask-${++stickerSaves}.png',
        );
        expect(stickerSaves, 1);
        expect(remixed.stickerLayers.length, 1);
        expect(remixed.stickerLayers.first.fullCanvas, isTrue);
        expect(remixed.stickerLayers.first.inFrontOfClock, isTrue);
        expect(remixed.hasForegroundDepthLayer, isTrue);

        // 2. Corrupt ZIP / corrupt plist / invalid time-color
        await expectLater(
          () => CustomFacePackager.importForRemix(
            Uint8List.fromList([1, 2, 3, 4, 5]),
          ),
          throwsFormatException,
        );
        expect(
          CustomFacePackager.resolveTimeColor('bogus.nonexistent.color'),
          'seasons.spring2015.white',
        );

        // 3. Accepts 'kaleidoscope rich' face type in Remix
        final kaleido = CustomFacePresets.all().firstWhere(
          (p) => p.engine == CustomFaceEngine.kaleidoscopeStudio,
        );
        final kZip = await CustomFacePackager.package(
          kaleido,
          now: DateTime.utc(2026, 12, 3, 10, 9, 30),
        );
        final kArch = ZipDecoder().decodeBytes(kZip);
        final rewritten = Archive();
        for (final f in kArch) {
          if (f.name == 'face.json') {
            final cfg =
                jsonDecode(utf8.decode(f.content as List<int>))
                    as Map<String, dynamic>;
            cfg['face type'] = 'kaleidoscope rich';
            final bytes = utf8.encode(jsonEncode(cfg));
            rewritten.addFile(ArchiveFile('face.json', bytes.length, bytes));
          } else {
            rewritten.addFile(f);
          }
        }
        final richZip = Uint8List.fromList(ZipEncoder().encode(rewritten)!);
        final remixedRich = await CustomFacePackager.importForRemix(
          richZip,
          persistPhoto: (_) async => 'mem://kaleido-rich.jpg',
        );
        expect(remixedRich.engine, CustomFaceEngine.kaleidoscopeStudio);
        expect(remixedRich.photoPath, 'mem://kaleido-rich.jpg');

        // 4. Rejects oversized motion video (> 3.9 MiB) cleanly
        final rendered = await CustomFaceRenderer.renderForWatch(alpine);
        await expectLater(
          () => CustomFacePackager.packageRendered(
            alpine,
            RenderedCustomFaceAssets(
              baseJpeg: rendered.baseJpeg,
              width: rendered.width,
              height: rendered.height,
              motionClip: const CustomMotionClip(
                videoPath: 'mem://huge.mov',
                durationSec: 1.5,
                stillDisplayTimeSec: 0.75,
              ),
              motionVideoBytes: Uint8List(4 * 1024 * 1024),
            ),
          ),
          throwsFormatException,
        );
      },
    );
  });
}
