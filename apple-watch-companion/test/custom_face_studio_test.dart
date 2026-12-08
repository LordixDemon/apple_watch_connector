import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'dart:ui' as ui;
import 'package:archive/archive.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/controllers/native_face_controller.dart';
import 'package:apple_watch_companion/l10n/generated/app_localizations.dart';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/custom_face_design.dart';
import 'package:apple_watch_companion/models/native_face_collection.dart';
import 'package:apple_watch_companion/models/watch_face.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/face_gallery/studio/custom_face_stage_preview.dart';
import 'package:apple_watch_companion/screens/face_gallery/studio/custom_face_studio_screen.dart';
import 'package:apple_watch_companion/screens/face_gallery/studio/studio_color_picker_sheet.dart';
import 'package:apple_watch_companion/screens/face_gallery/studio/studio_pigment_picker_sheet.dart';
import 'package:apple_watch_companion/services/custom_face_packager.dart';
import 'package:apple_watch_companion/services/custom_face_palette_extractor.dart';
import 'package:apple_watch_companion/services/custom_face_renderer.dart';
import 'package:apple_watch_companion/services/custom_face_studio_storage.dart';
import 'package:apple_watch_companion/services/native_complication_visuals.dart';
import 'package:apple_watch_companion/services/native_face_gallery.dart';
import 'package:apple_watch_companion/services/native_photos_plist.dart';
import 'package:apple_watch_companion/services/native_watch_face_archive.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/services/watch_face_api_service.dart';
import 'package:apple_watch_companion/services/watch_face_files.dart';

class _RecordingFiles extends WatchFaceFiles {
  Uint8List? savedBytes;
  String? savedName;

  @override
  Future<bool> save(Uint8List bytes, String name) async {
    savedBytes = bytes;
    savedName = name;
    return true;
  }
}

class _FakeStudioBridge extends WatchBridgeService {
  final _collection = StreamController<NativeFaceCollection>.broadcast();
  final _operations = StreamController<Map<String, dynamic>>.broadcast();
  NativeFaceCollection _current;
  Uint8List? importedArchive;

  _FakeStudioBridge(this._current) : super(events: const Stream.empty());

  @override
  NativeFaceCollection get faceCollection => _current;
  @override
  Stream<NativeFaceCollection> get faceCollectionStream => _collection.stream;
  @override
  Stream<Map<String, dynamic>> get operationStatusStream => _operations.stream;

  @override
  Future<FaceReceipt> addNativeFace(Uint8List archive) async {
    importedArchive = Uint8List.fromList(archive);
    final config = NativeWatchFaceArchive.configuration(archive);
    final faceJsonBytes = ZipDecoder()
        .decodeBytes(archive)
        .findFile('face.json')!
        .content as List<int>;
    const id = '11111111-2222-3333-4444-555555555555';
    final face = NativeWatchFace(
      id,
      (config['bundle id'] ?? config['face type']).toString(),
      faceJsonBytes.length,
      configurationJson: utf8.decode(faceJsonBytes),
      archiveAvailable: true,
    );
    _current = NativeFaceCollection(
      connected: true,
      complete: true,
      orderKnown: true,
      selectionKnown: true,
      pair: _current.pair,
      epoch: _current.epoch,
      selected: id,
      ordered: [..._current.ordered, id],
      faces: [..._current.faces, face],
      observedAt: DateTime.now().millisecondsSinceEpoch,
    );
    nativeFaceRequestId = 'req-studio-1';
    scheduleMicrotask(() {
      _collection.add(_current);
      _operations.add({
        'epoch': _current.epoch,
        'requestId': 'req-studio-1',
        'status': 'NATIVE_FACE_APPLIED',
      });
    });
    return (status: 'QUEUED', faceId: id);
  }

  @override
  void dispose() {
    _collection.close();
    _operations.close();
    super.dispose();
  }
}

class _EmptyCatalog extends WatchFaceApiService {
  @override
  Future<List<WatchFace>> loadCachedFaces() async => [];
  @override
  Future<List<WatchFace>> fetchRemoteFaces({String endpoint = ''}) async => [];
}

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

  group('CustomFaceDesign Pro model, history & presets', () {
    test('all 12 pro presets serialize and deserialize losslessly', () {
      final presets = CustomFacePresets.all(locale: 'en');
      expect(presets.length, 12);
      for (final p in presets) {
        final decoded = CustomFaceDesign.fromJson(p.toJson());
        expect(decoded.id, p.id);
        expect(decoded.name, p.name);
        expect(decoded.engine, p.engine);
        expect(decoded.backgroundKind, p.backgroundKind);
        expect(decoded.bezelKind, p.bezelKind);
        expect(decoded.complicationPodStyle, p.complicationPodStyle);
        expect(decoded.hasForegroundDepthLayer, p.hasForegroundDepthLayer);
        expect(decoded.emblemLayers.length, p.emblemLayers.length);
        expect(decoded.textLayers.length, p.textLayers.length);
      }
      expect(presets.first.hasForegroundDepthLayer, isTrue);
      expect(
        presets.any((p) => p.engine == CustomFaceEngine.kaleidoscopeStudio),
        isTrue,
      );
      expect(
        presets.any(
          (p) => p.textLayers.any((t) => t.arcMode != CustomTextArcMode.none),
        ),
        isTrue,
      );
      expect(
        presets.any(
          (p) => p.complicationPodStyle != CustomComplicationPodStyle.none,
        ),
        isTrue,
      );
    });

    test('Surprise Me randomizer generates valid deterministic designs', () {
      final a = CustomFacePresets.randomize(id: 'rand-1', seed: 42);
      final b = CustomFacePresets.randomize(id: 'rand-1', seed: 42);
      expect(a.backgroundKind, b.backgroundKind);
      expect(a.bezelKind, b.bezelKind);
      expect(a.timeColorToken, b.timeColorToken);
      expect(a.emblemLayers, isNotEmpty);
      expect(a.hasForegroundDepthLayer, isTrue);
    });

    test('CustomFaceHistory supports 40-step Undo/Redo and slide switching', () {
      final base = CustomFacePresets.all().first;
      final hist = CustomFaceHistory(base);
      expect(hist.canUndo, isFalse);
      expect(hist.canRedo, isFalse);

      for (var i = 1; i <= 45; i++) {
        hist.record(base.copyWith(name: 'Step $i'));
      }
      expect(hist.current.name, 'Step 45');
      expect(hist.canUndo, isTrue);

      var undoCount = 0;
      while (hist.undo() != null) {
        undoCount++;
      }
      expect(undoCount, CustomFaceHistory.maxDepth);
      expect(hist.canRedo, isTrue);
      expect(hist.redo()!.name, 'Step 6');

      // Multi-slide switching preserves canonical order and swaps active cleanly
      final withSlide = base.copyWith(
        extraSlides: [
          base.toPrimarySlide(slideId: 's2').copyWithBackgroundForTest(),
        ],
      );
      expect(withSlide.totalSlideCount, 2);
      final swapped = withSlide.switchActiveSlide(1);
      expect(swapped.activeSlideIndex, 1);
      expect(swapped.backgroundKind, CustomBackgroundKind.aurora);
      expect(swapped.orderedSlides.length, 2);
      expect(swapped.orderedSlides[0].backgroundKind, base.backgroundKind);
      expect(
        swapped.orderedSlides[1].backgroundKind,
        CustomBackgroundKind.aurora,
      );
    });

    test(
      'CustomFaceHistory continuous transactions collapse slider/drag ticks into 1 Undo step',
      () {
        final base = CustomFacePresets.all().first;
        final hist = CustomFaceHistory(base);

        // No-op transaction should NOT pollute undo stack.
        hist.beginTransaction();
        hist.endTransaction();
        expect(hist.canUndo, isFalse);

        // 25 continuous slider/drag ticks collapse into a single Undo step.
        hist.beginTransaction();
        for (var i = 1; i <= 25; i++) {
          hist.updateTransaction(base.copyWith(brightness: i * 0.01));
        }
        hist.endTransaction();

        expect(hist.current.brightness, closeTo(0.25, 0.0001));
        expect(hist.canUndo, isTrue);

        final undone = hist.undo();
        expect(undone, isNotNull);
        expect(undone!.brightness, base.brightness);
        expect(hist.canUndo, isFalse);

        final redone = hist.redo();
        expect(redone, isNotNull);
        expect(redone!.brightness, closeTo(0.25, 0.0001));
      },
    );

    test(
      'Multi-slide canonical order stays invariant across switching, deletion, JSON and packaging',
      () async {
        final base = CustomFacePresets.all().first.copyWith(
          backgroundKind: CustomBackgroundKind.topographic,
          aotBrightness: 0.11,
        );
        // Add slide 2 (meteorite) and slide 3 (aurora)
        var d = base
            .addNewSlide(slideId: 's2')
            .copyWith(
              backgroundKind: CustomBackgroundKind.meteorite,
              aotBrightness: 0.22,
            );
        expect(d.activeSlideIndex, 1);
        d = d
            .addNewSlide(slideId: 's3')
            .copyWith(
              backgroundKind: CustomBackgroundKind.aurora,
              aotBrightness: 0.33,
            );
        expect(d.activeSlideIndex, 2);
        expect(d.totalSlideCount, 3);
        expect(
          d.orderedSlides.map((s) => s.backgroundKind).toList(),
          [
            CustomBackgroundKind.topographic,
            CustomBackgroundKind.meteorite,
            CustomBackgroundKind.aurora,
          ],
        );

        // Switch to slide 0, then slide 1, then serialize/deserialize
        d = d.switchActiveSlide(0);
        expect(d.activeSlideIndex, 0);
        expect(d.backgroundKind, CustomBackgroundKind.topographic);
        d = d.switchActiveSlide(1);
        expect(d.activeSlideIndex, 1);
        expect(d.backgroundKind, CustomBackgroundKind.meteorite);

        final roundTrip = CustomFaceDesign.fromJson(d.toJson());
        expect(roundTrip.activeSlideIndex, 1);
        expect(
          roundTrip.orderedSlides.map((s) => s.backgroundKind).toList(),
          [
            CustomBackgroundKind.topographic,
            CustomBackgroundKind.meteorite,
            CustomBackgroundKind.aurora,
          ],
        );

        // Package while slide 1 is active -> Images.plist MUST stay in canonical [0.11, 0.22, 0.33] order!
        final zip = await CustomFacePackager.package(
          roundTrip,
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
        final assets = manifest['imageList'] as List;
        expect(assets.length, 3);
        expect((assets[0]['layouts'] as List)[1]['imageAOTBrightness'], 0.11);
        expect((assets[1]['layouts'] as List)[1]['imageAOTBrightness'], 0.22);
        expect((assets[2]['layouts'] as List)[1]['imageAOTBrightness'], 0.33);

        // Delete active middle slide (index 1) -> remaining slides are [topographic, aurora]
        final afterDelete = roundTrip.deleteActiveSlide();
        expect(afterDelete.totalSlideCount, 2);
        expect(afterDelete.activeSlideIndex, 1);
        expect(afterDelete.backgroundKind, CustomBackgroundKind.aurora);
        expect(
          afterDelete.orderedSlides.map((s) => s.backgroundKind).toList(),
          [CustomBackgroundKind.topographic, CustomBackgroundKind.aurora],
        );
      },
    );

    test(
      'CustomFaceDesign.fromJson sanitizes NaN, Infinity, and malformed values cleanly',
      () {
        final broken = CustomFaceDesign.fromJson({
          'id': 'nan-test',
          'brightness': double.nan,
          'contrast': double.infinity,
          'saturation': double.negativeInfinity,
          'photoZoom': double.nan,
          'aotBrightness': double.infinity,
          'timeAlignment': 99,
          'timeScale': -5,
          'activeSlideIndex': 42,
          'textLayers': [
            {
              'id': 't1',
              'text': 'OK',
              'x': double.nan,
              'y': double.infinity,
              'fontSize': double.nan,
              'strokeWidth': double.infinity,
            },
          ],
          'depthBrushStrokes': [
            {
              'r': double.nan,
              'pts': [
                [double.nan, 0.5],
                [0.4, 0.6],
              ],
            },
          ],
        });
        expect(broken.brightness.isFinite, isTrue);
        expect(broken.contrast.isFinite, isTrue);
        expect(broken.saturation.isFinite, isTrue);
        expect(broken.photoZoom.isFinite, isTrue);
        expect(broken.aotBrightness.isFinite, isTrue);
        expect(broken.timeAlignment, inInclusiveRange(0, 1));
        expect(broken.timeScale, inInclusiveRange(0, 3));
        expect(broken.normalizedActiveSlideIndex, 0);
        expect(broken.textLayers.first.x.isFinite, isTrue);
        expect(broken.textLayers.first.fontSize.isFinite, isTrue);
        expect(broken.depthBrushStrokes.first.points.length, 1);
      },
    );

    test(
      'watchOS 26.2 pigment catalog provides exact colors for time/style pickers and excludes glass from style fallback',
      () async {
        await NativeFaceGallery.load();
        final timeColors = WatchOsStudioCatalog.timeColors('en');
        expect(timeColors.length, greaterThanOrEqualTo(180));
        final nonWhiteCount = timeColors
            .where(
              (o) =>
                  o.swatchColor != null &&
                  o.swatchColor!.toARGB32() != 0xFFFFFFFF,
            )
            .length;
        expect(nonWhiteCount, greaterThan(170));
        expect(
          NativeFaceGallery.pigmentColor('seasons.fall2015.orange'),
          isNotNull,
        );

        final duotone = WatchOsStudioCatalog.styleColors('duotone', 'en');
        expect(duotone, isNotEmpty);
        expect(
          duotone.any((o) => o.secondarySwatchColor != null),
          isTrue,
        );

        final tritone = WatchOsStudioCatalog.styleColors('tritone', 'en');
        expect(tritone.length, 6);
        expect(tritone.every((o) => o.tertiarySwatchColor != null), isTrue);
        expect(
          WatchOsStudioCatalog.styleColors('natural', 'en'),
          isEmpty,
        );
        expect(
          WatchOsStudioCatalog.styleColors('original', 'en'),
          isEmpty,
        );
      },
    );

    test('storage saves, loads, and deletes custom designs', () async {
      SharedPreferences.setMockInitialValues({});
      final design = CustomFacePresets.all().first.copyWith(
        id: 'draft-1',
        name: 'My Alpine',
      );
      final saved = await CustomFaceStudioStorage.save(design);
      expect(saved.length, 1);
      expect(saved.first.name, 'My Alpine');

      final loaded = await CustomFaceStudioStorage.loadAll();
      expect(loaded.length, 1);
      expect(loaded.first.id, 'draft-1');

      final afterDelete = await CustomFaceStudioStorage.delete('draft-1');
      expect(afterDelete, isEmpty);
    });
  });

  group('CustomFaceRenderer, Palette Extractor, Packager & Remix Importer', () {
    test('Auto-Theme palette extractor extracts dominant dark + vibrant orange from photo', () async {
      final photo = await _makeTestPhotoImage();
      addTearDown(photo.dispose);
      final theme = await CustomFacePaletteExtractor.extract(photo);
      expect(Color(theme.primaryColorValue).computeLuminance(), lessThan(0.25));
      expect(theme.watchTimeColorToken, isNotEmpty);
      expect(theme.accentColorValue, isNot(0));
    });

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
          File('$sampleDir/pro_photo_brush_sticker.watchface')
              .writeAsBytesSync(zip);
        }
      },
    );

    test(
      'packages Multi-Slide (3 slides) + Duotone style-color + Numerals style 2 + Curved Text + Pods and round-trips via Remix',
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
          File('$sampleDir/pro_multislide_duotone_numerals.watchface')
              .writeAsBytesSync(zip);
        }
      },
    );

    test(
      'packages Live Motion videoInfo (.mov) matching verified watchOS 26.2 Swift Codable schema',
      () async {
        final realMovFile = File('/tmp/wf_studio/video_test_mp4/Resources/motion.mov');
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
          File('$sampleDir/pro_live_motion_video.watchface')
              .writeAsBytesSync(zip);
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
              reason: '${file.name} must exceed watchOS 1000-byte sanitizer floor',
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
        const CustomFaceStagePainter(design: richDesign).paint(
          zeroCanvas,
          Size.zero,
        );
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
              CustomDepthBrushStroke(
                points: [Offset(0.5, 0.5)],
                radius: 0.1,
              ),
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

  group('CustomFaceStudioScreen Pro UI', () {
    Widget wrapStudio({
      required WatchProvider provider,
      WatchFaceFiles? files,
    }) {
      return ChangeNotifierProvider<WatchProvider>.value(
        value: provider,
        child: CupertinoApp(
          locale: const Locale('en'),
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          home: Builder(
            builder: (context) {
              Strings.of(context);
              return CustomFaceStudioScreen(files: files);
            },
          ),
        ),
      );
    }

    testWidgets(
      'renders cleanly at 320dp across all 5 tabs, adds slide, runs Surprise Me & Undo, switches engine, saves, exports & installs',
      (tester) async {
        SharedPreferences.setMockInitialValues({});
        await tester.runAsync(NativeFaceGallery.load);

        tester.view.physicalSize = const Size(320, 640);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final bridge = _FakeStudioBridge(
          NativeFaceCollection(
            connected: true,
            complete: true,
            orderKnown: true,
            selectionKnown: true,
            pair: 'pair-1',
            epoch: 'epoch-1',
            observedAt: DateTime.now().millisecondsSinceEpoch,
          ),
        );
        addTearDown(bridge.dispose);
        final provider = WatchProvider(
          storage: SettingsStorage(await SharedPreferences.getInstance()),
          bridge: bridge,
          apiService: _EmptyCatalog(),
          ownsApiService: true,
        );
        addTearDown(provider.dispose);
        final files = _RecordingFiles();

        await tester.pumpWidget(
          wrapStudio(provider: provider, files: files),
        );
        await tester.pumpAndSettle();

        expect(find.text('3D Depth Active'), findsOneWidget);
        expect(find.text('Add to Apple Watch'), findsOneWidget);
        expect(find.text('Surprise Me'), findsOneWidget);
        expect(find.text('Remix .watchface'), findsOneWidget);

        // Add a second slide to the multi-slide album -> active slide is 2/2, switch back to 1 -> 1/2, then undo to 1/1
        await tester.tap(find.text('+ Add Slide'));
        await tester.pumpAndSettle();
        expect(find.text('2/2'), findsOneWidget);
        expect(find.text('1'), findsOneWidget);
        await tester.tap(find.text('1'));
        await tester.pumpAndSettle();
        expect(find.text('1/2'), findsOneWidget);
        expect(find.text('2'), findsOneWidget);
        await tester.tap(find.byIcon(CupertinoIcons.arrow_uturn_left));
        await tester.pumpAndSettle();
        await tester.tap(find.byIcon(CupertinoIcons.arrow_uturn_left));
        await tester.pumpAndSettle();
        expect(find.text('1/1'), findsOneWidget);

        // Tap Surprise Me & Undo
        await tester.tap(find.text('Surprise Me'));
        await tester.pumpAndSettle();
        await tester.tap(find.byIcon(CupertinoIcons.arrow_uturn_left));
        await tester.pumpAndSettle();

        // Switch across all 5 tabs with zero overflow at 320dp
        final tabBarList = find.byKey(const ValueKey('studio-tab-bar'));
        for (final label in ['Backdrop', 'Dial & 3D', 'Clock', 'Widgets']) {
          await tester.dragUntilVisible(
            find.text(label),
            tabBarList,
            const Offset(-80, 0),
          );
          await tester.pumpAndSettle();
          await tester.tap(find.text(label));
          await tester.pumpAndSettle();
        }

        // Switch to Live Kaleidoscope engine
        await tester.tap(find.text('Live Kaleidoscope'));
        await tester.pumpAndSettle();
        await tester.dragUntilVisible(
          find.text('Motion'),
          tabBarList,
          const Offset(80, 0),
        );
        expect(find.text('Motion'), findsOneWidget);
        expect(find.text('3D Depth Active'), findsNothing);

        // Switch back to 3D Depth Face and save draft
        await tester.tap(find.text('3D Depth Face'));
        await tester.pumpAndSettle();
        await tester.tap(find.byIcon(CupertinoIcons.bookmark));
        await tester.pumpAndSettle();
        expect(find.text('Saved to My Custom Designs'), findsOneWidget);

        // Export .watchface
        await tester.runAsync(() async {
          await tester.tap(find.byIcon(CupertinoIcons.share));
          await Future<void>.delayed(const Duration(milliseconds: 200));
        });
        await tester.pumpAndSettle();
        expect(files.savedName, endsWith('.watchface'));
        expect(files.savedBytes, isNotNull);
        expect(
          NativeWatchFaceArchive.configuration(files.savedBytes!)['bundle id'],
          'com.apple.NTKParmesanFaceBundle',
        );

        // Install directly to Apple Watch
        await tester.runAsync(() async {
          await tester.tap(find.text('Add to Apple Watch'));
          await Future<void>.delayed(const Duration(milliseconds: 250));
        });
        await tester.pumpAndSettle();
        expect(bridge.importedArchive, isNotNull);
        expect(provider.nativeFaces.result, NativeFaceResult.applied);
        expect(
          NativeWatchFaceArchive.configuration(
            bridge.importedArchive!,
          )['bundle id'],
          'com.apple.NTKParmesanFaceBundle',
        );
      },
    );

    testWidgets(
      'dragging a layer on stage and editing text sync cleanly with Undo/Redo without losing TextField state',
      (tester) async {
        SharedPreferences.setMockInitialValues({});
        await tester.runAsync(NativeFaceGallery.load);

        final bridge = _FakeStudioBridge(
          NativeFaceCollection(
            connected: false,
            complete: false,
            orderKnown: false,
            selectionKnown: false,
            observedAt: DateTime.now().millisecondsSinceEpoch,
          ),
        );
        addTearDown(bridge.dispose);
        final provider = WatchProvider(
          storage: SettingsStorage(await SharedPreferences.getInstance()),
          bridge: bridge,
          apiService: _EmptyCatalog(),
          ownsApiService: true,
        );
        addTearDown(provider.dispose);

        await tester.pumpWidget(wrapStudio(provider: provider));
        await tester.pumpAndSettle();

        // Open Dial & 3D tab and add a text layer
        final tabBarList = find.byKey(const ValueKey('studio-tab-bar'));
        await tester.dragUntilVisible(
          find.text('Dial & 3D'),
          tabBarList,
          const Offset(-80, 0),
        );
        await tester.pumpAndSettle();
        await tester.tap(find.text('Dial & 3D'));
        await tester.pumpAndSettle();

        await tester.scrollUntilVisible(
          find.text('+ Add Text'),
          120,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        await tester.tap(find.text('+ Add Text'));
        await tester.pumpAndSettle();

        final textField = find.byType(CupertinoTextField);
        await tester.scrollUntilVisible(
          textField,
          120,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        expect(textField, findsOneWidget);
        expect(
          tester.widget<CupertinoTextField>(textField).controller!.text,
          'CUSTOM',
        );

        // Edit text -> verify Undo restores controller text while keeping layer selected
        await tester.enterText(textField, 'ALPINE');
        await tester.pumpAndSettle();
        expect(
          tester.widget<CupertinoTextField>(textField).controller!.text,
          'ALPINE',
        );

        await tester.scrollUntilVisible(
          find.byIcon(CupertinoIcons.arrow_uturn_left),
          -200,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        await tester.tap(find.byIcon(CupertinoIcons.arrow_uturn_left));
        await tester.pumpAndSettle();
        await tester.scrollUntilVisible(
          textField,
          200,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        expect(
          tester.widget<CupertinoTextField>(textField).controller!.text,
          'CUSTOM',
        );

        // Scroll back up to Watch stage and drag selected text layer -> verify position moves and Undo reverts cleanly
        await tester.scrollUntilVisible(
          find.byIcon(CupertinoIcons.arrow_uturn_left),
          -200,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        final stage = find.byType(CustomFaceStagePreview);
        final beforePos = tester
            .widget<CustomFaceStagePreview>(stage)
            .design
            .textLayers
            .last
            .x;
        await tester.drag(stage, const Offset(30, -15));
        await tester.pumpAndSettle();
        final afterPos = tester
            .widget<CustomFaceStagePreview>(stage)
            .design
            .textLayers
            .last
            .x;
        expect(afterPos, greaterThan(beforePos + 0.05));

        await tester.tap(find.byIcon(CupertinoIcons.arrow_uturn_left));
        await tester.pumpAndSettle();
        final revertedPos = tester
            .widget<CustomFaceStagePreview>(stage)
            .design
            .textLayers
            .last
            .x;
        expect(revertedPos, closeTo(beforePos, 0.001));

        // Verify continuous slider drag on Backdrop tab collapses into 1 Undo step
        final initialBrightness = tester
            .widget<CustomFaceStagePreview>(stage)
            .design
            .brightness;
        await tester.tap(find.text('Backdrop'));
        await tester.pumpAndSettle();
        final sliderFinder = find.byType(CupertinoSlider).first;
        await tester.scrollUntilVisible(
          sliderFinder,
          150,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        await tester.drag(sliderFinder, const Offset(80, 0));
        await tester.pumpAndSettle();
        await tester.scrollUntilVisible(
          find.byIcon(CupertinoIcons.arrow_uturn_left),
          -200,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        final changedBrightness = tester
            .widget<CustomFaceStagePreview>(stage)
            .design
            .brightness;
        expect(changedBrightness, isNot(closeTo(initialBrightness, 0.001)));
        await tester.tap(find.byIcon(CupertinoIcons.arrow_uturn_left));
        await tester.pumpAndSettle();
        expect(
          tester.widget<CustomFaceStagePreview>(stage).design.brightness,
          closeTo(initialBrightness, 0.001),
        );
      },
    );

    testWidgets(
      'renders cleanly at 320dp + textScale 2.0x across all 5 tabs, Color Picker (HEX/drag), Pigment Picker (keyboard), and Kaleidoscope complication sprites',
      (tester) async {
        SharedPreferences.setMockInitialValues({});
        await tester.runAsync(() async {
          await NativeFaceGallery.load();
          await NativeComplicationVisuals.load();
        });

        tester.view.physicalSize = const Size(320, 640);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(() {
          tester.view.resetPhysicalSize();
          tester.view.resetDevicePixelRatio();
        });

        final bridge = _FakeStudioBridge(
          NativeFaceCollection(
            connected: false,
            complete: false,
            orderKnown: false,
            selectionKnown: false,
            observedAt: DateTime.now().millisecondsSinceEpoch,
          ),
        );
        addTearDown(bridge.dispose);
        final provider = WatchProvider(
          storage: SettingsStorage(await SharedPreferences.getInstance()),
          bridge: bridge,
          apiService: _EmptyCatalog(),
          ownsApiService: true,
        );
        addTearDown(provider.dispose);

        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: CupertinoApp(
              locale: const Locale('en'),
              localizationsDelegates: AppLocalizations.localizationsDelegates,
              supportedLocales: AppLocalizations.supportedLocales,
              builder: (context, child) => MediaQuery(
                data: MediaQuery.of(context).copyWith(
                  textScaler: const TextScaler.linear(2.0),
                ),
                child: child!,
              ),
              home: Builder(
                builder: (context) {
                  Strings.of(context);
                  return const CustomFaceStudioScreen();
                },
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        final tabBarList = find.byKey(const ValueKey('studio-tab-bar'));
        await tester.scrollUntilVisible(
          tabBarList,
          120,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        for (final label in ['Backdrop', 'Dial & 3D', 'Clock', 'Widgets']) {
          await tester.dragUntilVisible(
            find.text(label),
            tabBarList,
            const Offset(-80, 0),
          );
          await tester.pumpAndSettle();
          await tester.tap(find.text(label));
          await tester.pumpAndSettle();
        }

        // Scroll back to top and switch to Live Kaleidoscope -> verify complication sprites mount on stage
        await tester.drag(find.byType(Scrollable).first, const Offset(0, 400));
        await tester.pumpAndSettle();
        await tester.tap(find.text('Live Kaleidoscope'));
        await tester.pumpAndSettle();
        final stage = find.byType(CustomFaceStagePreview);
        expect(
          find.descendant(of: stage, matching: find.byType(Image)),
          findsWidgets,
        );

        // Verify StudioColorPickerSheet at 320dp + 2.0x textScale with lowercase HEX without '#'
        int? pickedColor;
        await tester.pumpWidget(
          CupertinoApp(
            locale: const Locale('en'),
            localizationsDelegates: AppLocalizations.localizationsDelegates,
            supportedLocales: AppLocalizations.supportedLocales,
            builder: (context, child) => MediaQuery(
              data: const MediaQueryData(
                size: Size(320, 640),
                textScaler: TextScaler.linear(2.0),
              ),
              child: child!,
            ),
            home: Builder(
              builder: (context) {
                Strings.of(context);
                return CupertinoPageScaffold(
                  child: Center(
                    child: CupertinoButton(
                      onPressed: () async {
                        pickedColor = await showStudioColorPickerSheet(
                          context,
                          title: 'Color',
                          initialColorValue: 0xFFFF6B1A,
                        );
                      },
                      child: const Text('OpenColor'),
                    ),
                  ),
                );
              },
            ),
          ),
        );
        await tester.pumpAndSettle();
        await tester.tap(find.text('OpenColor'));
        await tester.pumpAndSettle();

        final hexField = find.byType(CupertinoTextField);
        await tester.enterText(hexField, '00ff88');
        await tester.pumpAndSettle();
        await tester.tap(find.text('Done'));
        await tester.pumpAndSettle();
        expect(pickedColor, 0xFF00FF88);

        // Verify WatchOsOptionPickerSheet with keyboard viewInsets at 320dp + 2.0x textScale
        String? pickedToken;
        final options = WatchOsStudioCatalog.timeColors('en');
        await tester.pumpWidget(
          CupertinoApp(
            locale: const Locale('en'),
            localizationsDelegates: AppLocalizations.localizationsDelegates,
            supportedLocales: AppLocalizations.supportedLocales,
            builder: (context, child) => MediaQuery(
              data: const MediaQueryData(
                size: Size(320, 640),
                viewInsets: EdgeInsets.only(bottom: 240),
                textScaler: TextScaler.linear(2.0),
              ),
              child: child!,
            ),
            home: Builder(
              builder: (context) {
                Strings.of(context);
                return CupertinoPageScaffold(
                  child: Center(
                    child: CupertinoButton(
                      onPressed: () async {
                        pickedToken = await showWatchOsOptionPickerSheet(
                          context,
                          title: 'Watch Colors',
                          options: options,
                          selectedToken: options.first.token,
                        );
                      },
                      child: const Text('OpenPigment'),
                    ),
                  ),
                );
              },
            ),
          ),
        );
        await tester.pumpAndSettle();
        await tester.tap(find.text('OpenPigment'));
        await tester.pumpAndSettle();
        await tester.enterText(find.byType(CupertinoSearchTextField), 'orange');
        await tester.pumpAndSettle();
        await tester.tap(find.textContaining('ORANGE').first);
        await tester.pumpAndSettle();
        expect(pickedToken, isNotNull);
        expect(pickedToken!.toLowerCase(), contains('orange'));
      },
    );
  });
}

extension on CustomFaceSlide {
  CustomFaceSlide copyWithBackgroundForTest() => CustomFaceSlide(
    id: id,
    backgroundKind: CustomBackgroundKind.aurora,
    primaryColorValue: primaryColorValue,
    secondaryColorValue: secondaryColorValue,
    accentColorValue: accentColorValue,
    timeAlignment: timeAlignment,
    timeScale: timeScale,
  );
}
