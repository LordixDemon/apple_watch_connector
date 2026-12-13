import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/models/native_face_collection.dart';
import 'package:apple_watch_companion/models/watch_face.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_editor_helpers.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_editor_screen.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_pigment_section.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_preview.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_preview_layers.dart';
import 'package:apple_watch_companion/services/native_complication_choices.dart';
import 'package:apple_watch_companion/services/native_complication_presentation.dart';
import 'package:apple_watch_companion/services/native_complication_visuals.dart';
import 'package:apple_watch_companion/services/native_component_previews.dart';
import 'package:apple_watch_companion/services/native_configured_previews.dart';
import 'package:apple_watch_companion/services/native_face_gallery.dart';
import 'package:apple_watch_companion/services/native_gallery_collections.dart';
import 'package:apple_watch_companion/services/native_intent_identity.dart';
import 'package:apple_watch_companion/services/native_intent_variants.dart';
import 'package:apple_watch_companion/services/native_pigment_favorites.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/services/watch_face_api_service.dart';
import 'native_face_management_test.dart' as facts;
import 'native_intent_variants_test.dart' as presets;

class _NoopCatalog extends WatchFaceApiService {
  @override
  Future<List<WatchFace>> loadCachedFaces() async => const [];

  @override
  Future<List<WatchFace>> fetchRemoteFaces({String endpoint = ''}) async =>
      const [];
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  testWidgets(
    'Pigment strip uses ExactAssetImage (never AssetImage) and resizes swatches by DPR',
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
    () {
      final identity = NativeIntentIdentity.parse(
        presets.fixture('week-walk'),
      )!;
      final firstParams = identity.appStringParameters;
      final secondParams = identity.appStringParameters;
      expect(firstParams, isNotNull);
      expect(secondParams, same(firstParams));

      final index = NativeIntentVariantIndex();
      final source = Object();
      final current = presets.value('week-walk');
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
          choices: presets.grid,
        ),
        isNotNull,
      );
    },
  );

  test(
    'NativeIntentVariantIndex isolates different parameter key sets sharing identical routing',
    () {
      // Single-key AppIntent archives (`{'period': 'week' | 'month'}`) with the
      // exact same routing metadata as `presets.fixture('week-walk')`.
      const singleKeyWeek =
          'YnBsaXN0MDDUAQIDBAUGLjFZJGFyY2hpdmVyWCRvYmplY3RzVCR0b3BYJHZlcnNpb25fEA9OU0tleWVkQXJjaGl2ZXKqBwgPEhMUHR4fIFUkbnVsbNIJCgsMWCRjbGFzc2VzWiRjbGFzc25hbWWjDA0OW0lOQXBwSW50ZW50WElOSW50ZW50WE5TT2JqZWN00gkKEBGiEQ5cTlNEaWN0aW9uYXJ5VnBlcmlvZFR3ZWVr0xUWFxgZG1YkY2xhc3NXTlMua2V5c1pOUy5vYmplY3RzgAKhGoADoRyABF5maXh0dXJlLmxhdW5jaF8QGkZpeHR1cmVDb25maWd1cmF0aW9uSW50ZW50WHByZXNlcnZl1xUhIiMkJSYnKCkqKywtXxATYXBwSW50ZW50SWRlbnRpZmllcl8QEWV4dGVuc2lvbkJ1bmRsZUlkVmZ1dHVyZVhsYXVuY2hJZFpsaW5rQWN0aW9uXxAUc2VyaWFsaXplZFBhcmFtZXRlcnOAAYAHgACACIAGgACABdEvMFRyb290gAkSAAGGoAAIABEAGwAkACkAMgBEAE8AVQBaAGMAbgByAH4AhwCQAJUAmAClAKwAsQC4AL8AxwDSANQA1gDYANoA3ADrAQgBEQEgATYBSgFRAVoBZQF8AX4BgAGCAYQBhgGIAYoBjQGSAZQAAAAAAAACAQAAAAAAAAAyAAAAAAAAAAAAAAAAAAABmQ==';
      const singleKeyMonth =
          'YnBsaXN0MDDUAQIDBAUGLjFZJGFyY2hpdmVyWCRvYmplY3RzVCR0b3BYJHZlcnNpb25fEA9OU0tleWVkQXJjaGl2ZXKqBwgPEhMUHR4fIFUkbnVsbNIJCgsMWCRjbGFzc2VzWiRjbGFzc25hbWWjDA0OW0lOQXBwSW50ZW50WElOSW50ZW50WE5TT2JqZWN00gkKEBGiEQ5cTlNEaWN0aW9uYXJ5VnBlcmlvZFVtb250aNMVFhcYGRtWJGNsYXNzV05TLmtleXNaTlMub2JqZWN0c4ACoRqAA6EcgAReZml4dHVyZS5sYXVuY2hfEBpGaXh0dXJlQ29uZmlndXJhdGlvbkludGVudFhwcmVzZXJ2ZdcVISIjJCUmJygpKissLV8QE2FwcEludGVudElkZW50aWZpZXJfEBFleHRlbnNpb25CdW5kbGVJZFZmdXR1cmVYbGF1bmNoSWRabGlua0FjdGlvbl8QFHNlcmlhbGl6ZWRQYXJhbWV0ZXJzgAGAB4AAgAiABoAAgAXRLzBUcm9vdIAJEgABhqAACAARABsAJAApADIARABPAFUAWgBjAG4AcgB+AIcAkACVAJgApQCsALIAuQDAAMgA0wDVANcA2QDbAN0A7AEJARIBIQE3AUsBUgFbAWYBfQF/AYEBgwGFAYcBiQGLAY4BkwGVAAAAAAAAAgEAAAAAAAAAMgAAAAAAAAAAAAAAAAAAAZo=';

      Map<String, dynamic> wrapIntent(String encoded) {
        final copy =
            jsonDecode(jsonEncode(presets.value('week-walk')))
                as Map<String, dynamic>;
        (copy['descriptor'] as Map)['intent'] = encoded;
        return copy;
      }

      final idSingle = NativeIntentIdentity.parse(singleKeyWeek)!;
      final idDouble = NativeIntentIdentity.parse(
        presets.fixture('week-walk'),
      )!;
      expect(idSingle.appStringParameters, {'period': 'week'});
      expect(idSingle.sameAppIntentRouting(idDouble), isTrue);

      final singleWeekVal = wrapIntent(singleKeyWeek);
      final singleMonthVal = wrapIntent(singleKeyMonth);
      final doubleWeekVal = presets.value('week-walk');

      // Case 1: Negative miss on 1-key intent must NOT suppress 2-key intent.
      final negIndex = NativeIntentVariantIndex();
      final source1 = Object();
      expect(
        negIndex.bind(
          source: source1,
          slot: 'top left',
          current: singleWeekVal,
          choices: presets.grid,
        ),
        isNull,
      );
      final boundDouble = negIndex.bind(
        source: source1,
        slot: 'top left',
        current: doubleWeekVal,
        choices: presets.grid,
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
        ...presets.grid(),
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
    () async {
      final profiles = await NativeFaceGallery.load();
      final profile = profiles.firstWhere(
        (p) => !p.requiresPhotos && p.slotFamilies.isNotEmpty,
      );
      final slot = profile.slotFamilies.keys.first;
      final family = profile.slotFamilies[slot]!.first;

      final current = <String, dynamic>{
        ...presets.value('week-walk'),
        'extension': 'fixture.provider',
      };
      final gridChoices = presets.grid();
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
        apiService: _NoopCatalog(),
        ownsApiService: true,
      );
      addTearDown(provider.dispose);
      addTearDown(NativeFaceGallery.load);

      final report = facts.report(
        DateTime.now().millisecondsSinceEpoch,
        json: faceConfigJson,
      );
      for (final row in report['faceCollectionFaces'] as List) {
        row['bundle'] = bundle;
      }
      report['faceComplicationCatalog'] = Uint8List.fromList(
        utf8.encode(
          jsonEncode({'WidgetComplications:fixture.provider': catalogEntries}),
        ),
      );
      report['faceComplicationCatalogComplete'] = true;
      events.add({'type': 'connection', 'data': report});
      await Future<void>.delayed(Duration.zero);

      final controller = provider.nativeFaces;
      final collectionBefore = controller.collection;
      final resolvers = NativeFaceEditorResolvers(collectionBefore.faces.first);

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
    () async {
      final profiles = await NativeFaceGallery.load();
      final sampleProfiles = profiles.take(12).toList();

      const emptyCollection = NativeFaceCollection();
      for (final profile in sampleProfiles) {
        for (final slot in profile.slotFamilies.keys) {
          final expected = NativeComplicationChoices.pickerItemsForTemplateSlot(
            profile,
            slot,
            emptyCollection,
          ).isNotEmpty;
          final actual = NativeComplicationChoices.hasAnyChoiceForTemplateSlot(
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
        facts.first,
        bundle,
        jsonEncode(faceConfig).length,
        configurationJson: jsonEncode(faceConfig),
      );
      final collection = NativeFaceCollection(
        connected: true,
        complete: true,
        ordered: [facts.first],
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
    () {
      const empty = NativeFaceCollection();
      expect(empty.displayOrder, isEmpty);
      expect(empty.displayOrder, same(empty.displayOrder));

      final f1 = NativeWatchFace(facts.first, 'b1', 2, configurationJson: '{}');
      final f2 = NativeWatchFace(
        facts.second,
        'b2',
        2,
        configurationJson: '{}',
      );
      final collection = NativeFaceCollection(
        ordered: [facts.second],
        faces: [f1, f2],
      );
      final firstRead = collection.displayOrder;
      final secondRead = collection.displayOrder;
      expect(firstRead, [facts.second, facts.first]);
      expect(secondRead, same(firstRead));
      expect(() => firstRead.add('x'), throwsUnsupportedError);
    },
  );

  test(
    'NativeFaceTemplate.withConfiguration fast-path preserves configuration and key',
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
        apiService: _NoopCatalog(),
        ownsApiService: true,
      );
      addTearDown(provider.dispose);

      final report = facts.report(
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
              pair: facts.pair,
              epoch: facts.epoch,
            ),
          ),
        ),
      );
      // Flush all microtasks: if _loadProfiles() had been invoked, awaiting
      // NativeFaceGallery.load() would call setState(() {}) and mark the
      // NativeFaceEditorScreen element dirty.
      await tester.idle();
      final editorElement = tester.element(find.byType(NativeFaceEditorScreen));
      expect(editorElement.dirty, isFalse);

      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'NativeFacePreviewCaption takes sync fast-path without mounting NativeUnifiedPreviewResolver when resolved',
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
}
