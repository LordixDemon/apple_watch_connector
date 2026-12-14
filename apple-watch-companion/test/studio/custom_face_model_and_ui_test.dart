import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';
import 'package:archive/archive.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/controllers/native_face_controller.dart';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/custom_face_design.dart';
import 'package:apple_watch_companion/models/native_face_collection.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/face_gallery/studio/custom_face_stage_preview.dart';
import 'package:apple_watch_companion/screens/face_gallery/studio/custom_face_studio_screen.dart';
import 'package:apple_watch_companion/screens/face_gallery/studio/studio_color_picker_sheet.dart';
import 'package:apple_watch_companion/screens/face_gallery/studio/studio_pigment_picker_sheet.dart';
import 'package:apple_watch_companion/services/custom_face_packager.dart';
import 'package:apple_watch_companion/services/custom_face_studio_storage.dart';
import 'package:apple_watch_companion/services/native_complication_visuals.dart';
import 'package:apple_watch_companion/services/native_face_gallery.dart';
import 'package:apple_watch_companion/services/native_photos_plist.dart';
import 'package:apple_watch_companion/services/native_watch_face_archive.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/services/watch_face_files.dart';
import '../support/fake_watch_face_api.dart';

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
    final faceJsonBytes =
        ZipDecoder().decodeBytes(archive).findFile('face.json')!.content
            as List<int>;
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

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('CustomFaceDesign Pro model, history & presets', () {
    test(
      'all 12 pro presets serialize and deserialize losslessly',
      tags: ['unit'],
      () {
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
      },
    );

    test(
      'Surprise Me randomizer generates valid deterministic designs',
      tags: ['unit'],
      () {
        final a = CustomFacePresets.randomize(id: 'rand-1', seed: 42);
        final b = CustomFacePresets.randomize(id: 'rand-1', seed: 42);
        expect(a.backgroundKind, b.backgroundKind);
        expect(a.bezelKind, b.bezelKind);
        expect(a.timeColorToken, b.timeColorToken);
        expect(a.emblemLayers, isNotEmpty);
        expect(a.hasForegroundDepthLayer, isTrue);
      },
    );

    test(
      'CustomFaceHistory supports 40-step Undo/Redo and slide switching',
      tags: ['unit'],
      () {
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
      },
    );

    test(
      'CustomFaceHistory continuous transactions collapse slider/drag ticks into 1 Undo step',
      tags: ['unit'],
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
      tags: ['unit'],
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
        expect(d.orderedSlides.map((s) => s.backgroundKind).toList(), [
          CustomBackgroundKind.topographic,
          CustomBackgroundKind.meteorite,
          CustomBackgroundKind.aurora,
        ]);

        // Switch to slide 0, then slide 1, then serialize/deserialize
        d = d.switchActiveSlide(0);
        expect(d.activeSlideIndex, 0);
        expect(d.backgroundKind, CustomBackgroundKind.topographic);
        d = d.switchActiveSlide(1);
        expect(d.activeSlideIndex, 1);
        expect(d.backgroundKind, CustomBackgroundKind.meteorite);

        final roundTrip = CustomFaceDesign.fromJson(d.toJson());
        expect(roundTrip.activeSlideIndex, 1);
        expect(roundTrip.orderedSlides.map((s) => s.backgroundKind).toList(), [
          CustomBackgroundKind.topographic,
          CustomBackgroundKind.meteorite,
          CustomBackgroundKind.aurora,
        ]);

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
      tags: ['unit'],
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
      tags: ['unit', 'assets'],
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
        expect(duotone.any((o) => o.secondarySwatchColor != null), isTrue);

        final tritone = WatchOsStudioCatalog.styleColors('tritone', 'en');
        expect(tritone.length, 6);
        expect(tritone.every((o) => o.tertiarySwatchColor != null), isTrue);
        expect(WatchOsStudioCatalog.styleColors('natural', 'en'), isEmpty);
        expect(WatchOsStudioCatalog.styleColors('original', 'en'), isEmpty);
      },
    );

    test(
      'storage saves, loads, and deletes custom designs',
      tags: ['unit'],
      () async {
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
      tags: ['widget', 'assets'],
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
          apiService: NoNetworkWatchFaceApi(),
          ownsApiService: true,
        );
        addTearDown(provider.dispose);
        final files = _RecordingFiles();

        await tester.pumpWidget(wrapStudio(provider: provider, files: files));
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
      tags: ['widget', 'assets'],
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
          apiService: NoNetworkWatchFaceApi(),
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
      tags: ['widget', 'assets'],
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
          apiService: NoNetworkWatchFaceApi(),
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
                data: MediaQuery.of(
                  context,
                ).copyWith(textScaler: const TextScaler.linear(2.0)),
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
