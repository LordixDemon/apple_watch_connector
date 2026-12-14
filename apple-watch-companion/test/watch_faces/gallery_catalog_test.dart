import 'dart:convert';
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:apple_watch_companion/controllers/native_face_controller.dart';
import 'package:apple_watch_companion/models/native_face_collection.dart';
import 'package:apple_watch_companion/models/watch_face.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_grid_screen.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_presentation.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_templates_screen.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_value_picker.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_gallery_card.dart';
import 'package:apple_watch_companion/services/native_face_controls.dart';
import 'package:apple_watch_companion/services/native_face_edit_section.dart';
import 'package:apple_watch_companion/services/native_face_gallery.dart';
import 'package:apple_watch_companion/services/native_gallery_collections.dart';
import 'package:apple_watch_companion/services/native_watch_face_archive.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/services/watch_face_cache.dart';
import 'package:apple_watch_companion/services/watch_face_catalog.dart';
import 'package:apple_watch_companion/services/watch_face_codec.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('NativeFaceGallery templates and options', () {
    test(
      'Native editor preserves collection order and exact option identities',
      tags: ['unit', 'assets'],
      () async {
        final profiles = await NativeFaceGallery.load();
        final california = profiles.singleWhere(
          (profile) => profile.title('en') == 'California',
        );
        expect(california.editableFields.take(3), [
          'typeface',
          'style',
          'color',
        ]);
        expect(california.editSection('typeface')!.mode, 13);
        expect(california.editSection('typeface')!.vertical, false);
        final lunar = profiles.singleWhere(
          (profile) => profile.title('en') == 'Lunar',
        );
        expect(lunar.editSection('content')!.vertical, true);
        expect(
          profiles.expand((profile) => profile.editSections),
          hasLength(73),
        );
        for (final profile in profiles) {
          for (final section in profile.editSections) {
            expect(profile.options[section.field], containsAll(section.values));
            expect(section.values.toSet(), hasLength(section.values.length));
          }
        }
        for (final invalid in [
          {
            'field': 'style',
            'mode': 15,
            'collectionType': 0,
            'values': ['invented'],
          },
          {
            'field': 'style',
            'mode': 15,
            'collectionType': 0,
            'values': ['style 1', 'style 1'],
          },
          {
            'field': 'style',
            'mode': 15,
            'collectionType': 1,
            'values': ['style 1'],
          },
          {
            'field': 'style',
            'mode': -1,
            'collectionType': 0,
            'values': ['style 1'],
          },
        ]) {
          expect(
            () => NativeFaceEditSection.fromJson(invalid, california.options),
            throwsFormatException,
          );
        }
      },
    );

    test(
      'Firmware option tokens are unique and Contour keeps native background values',
      tags: ['unit', 'assets'],
      () async {
        final templates = await NativeFaceGallery.load();
        for (final template in templates) {
          for (final entry in template.options.entries) {
            expect(entry.value.toSet().length, entry.value.length);
          }
        }
        final contour = templates.singleWhere(
          (t) => t.title('en') == 'Contour',
        );
        final configuration =
            jsonDecode(contour.configurationJson) as Map<String, dynamic>;
        expect(configuration['customization']['content'], 'on');
        expect(contour.options['content'], ['on', 'off']);
        expect(contour.valueTitle('content', 'on', 'en'), 'ON');
        expect(contour.valueTitle('content', 'off', 'en'), 'OFF');
        expect(contour.fieldTitle('content', 'en'), 'DIAL COLOR');
        contour.selectOption(configuration, 'content', 'off');
        expect(
          NativeWatchFaceArchive.configuration(
            contour.package(configuration: configuration),
          ),
          configuration,
        );
      },
    );

    test(
      'Native drafts package selected options without mutating templates or changing family',
      tags: ['unit', 'assets'],
      () async {
        final profile = (await NativeFaceGallery.load()).singleWhere(
          (p) => p.title('en') == 'Flux',
        );
        final draft =
            jsonDecode(profile.configurationJson) as Map<String, dynamic>;
        final defaults = jsonDecode(profile.configurationJson) as Map;
        final styles = profile.options['style']!;
        final next = styles.firstWhere(
          (value) => value != draft['customization']['style'],
        );
        profile.selectOption(draft, 'style', next);
        draft['complications'] = {
          'top': {
            'type': 56,
            'descriptor': {'intent': 'opaque-received-value'},
          },
        };
        expect(
          NativeWatchFaceArchive.configuration(
            profile.package(configuration: draft),
          ),
          draft,
        );
        expect(jsonDecode(profile.configurationJson), defaults);
        expect(
          () => profile.package(
            configuration: {...draft, 'bundle id': 'different-native-family'},
          ),
          throwsFormatException,
        );
        expect(
          () => profile.package(
            configuration: {...draft, 'resource directory': 'missing'},
          ),
          throwsFormatException,
        );
        expect(
          () => profile.package(configuration: {...draft, 'customData': {}}),
          throwsFormatException,
        );
      },
    );

    test(
      'Profile rejects external data and keeps localized value fallback modular',
      tags: ['unit'],
      () {
        final row = <String, dynamic>{
          'family': 'type:test',
          'configuration': {'face type': 'test'},
          'titles': {'en': 'Test', 'de': 'Probe'},
          'fieldTitles': {
            'en': {'color': 'Color'},
          },
          'slotFamilies': <String, dynamic>{},
          'options': {
            'color': [
              {
                'value': 'red',
                'labels': {'en': 'Red', 'de': 'Rot'},
              },
            ],
          },
        };
        final template = NativeFaceTemplate.fromJson(row);
        expect(template.valueTitle('color', 'red', 'de_DE'), 'Rot');
        expect(template.valueTitle('color', 'red', 'fr'), 'Red');
        expect(template.title('de_DE'), 'Probe');
        expect(
          () => template.options['color']!.clear(),
          throwsUnsupportedError,
        );
        expect(
          () => NativeFaceTemplate.fromJson({
            ...row,
            'options': {
              'color': [
                {'value': 'red', 'label': 'Red'},
                {'value': 'red', 'label': 'Different option'},
              ],
            },
          }),
          throwsFormatException,
        );
        for (final key in [
          'complications',
          'resource directory',
          'customData',
        ]) {
          expect(
            () => NativeFaceTemplate.fromJson({
              ...row,
              'configuration': {'face type': 'test', key: 'external'},
            }),
            throwsFormatException,
          );
        }
      },
    );

    testWidgets(
      'Large native palettes are searchable and only build visible rows',
      tags: ['widget'],
      (tester) async {
        final values = List.generate(200, (i) => 'native-color-$i');
        await tester.pumpWidget(
          CupertinoApp(
            home: NativeFaceValuePicker(
              title: 'Color',
              selected: values.first,
              values: values,
              label: (v) => v,
            ),
          ),
        );
        expect(find.text(values.first), findsOneWidget);
        expect(find.text(values.last), findsNothing);
        expect(find.byType(ListView), findsOneWidget);
        await tester.enterText(
          find.byType(CupertinoSearchTextField),
          values.last,
        );
        await tester.pump();
        expect(
          find
              .text(values.last, findRichText: false)
              .evaluate()
              .where((e) => e.widget is Text),
          hasLength(1),
        );
        expect(find.text(values.first), findsNothing);
        expect(tester.takeException(), isNull);
      },
    );
  });

  group('NativeGalleryCollections validation and rows', () {
    test(
      'Unknown family, simulator recipe fields, excessive nesting and crossed prototypes cannot open a preset',
      tags: ['unit', 'assets'],
      () async {
        final profiles = await NativeFaceGallery.load();
        final raw = await rootBundle.loadString(
          'assets/native_faces/gallery_collections_26_2.json',
        );
        Map<String, dynamic> broken() =>
            jsonDecode(raw) as Map<String, dynamic>;
        final data = broken();
        data['sections'][0]['variants'][0]['intent'] = 'simulator identity';
        expect(
          () => NativeGalleryCollections.decode(jsonEncode(data)),
          throwsFormatException,
        );
        final unknown = broken();
        unknown['sections'][0]['variants'][0]['family'] = 'bundle:missing';
        expect(
          () => NativeGalleryCollections.decode(jsonEncode(unknown)),
          throwsFormatException,
        );
        final empty = broken();
        empty['sections'][0]['variants'] = [];
        expect(
          () => NativeGalleryCollections.decode(jsonEncode(empty)),
          throwsFormatException,
        );
        final deep = broken();
        Object nested = 'native';
        for (var i = 0; i < 10; i++) {
          nested = {'nested': nested};
        }
        deep['sections'][0]['variants'][0]['customization'] = nested;
        expect(
          () => NativeGalleryCollections.decode(jsonEncode(deep)),
          throwsFormatException,
        );
        expect(
          () =>
              profiles.first.withConfiguration(profiles.last.configurationJson),
          throwsFormatException,
        );
      },
    );

    testWidgets(
      'Native rows scroll horizontally, select the exact preset and fit narrow scaled text',
      tags: ['widget', 'assets'],
      (tester) async {
        tester.view.devicePixelRatio = 1;
        tester.view.physicalSize = const Size(280, 640);
        addTearDown(tester.view.reset);
        final rows = await tester.runAsync(NativeGalleryCollections.load);
        final section = rows!.singleWhere((s) => s.title('en') == 'California');
        NativeGalleryVariant? selected;
        await tester.pumpWidget(
          CupertinoApp(
            home: MediaQuery(
              data: const MediaQueryData(
                size: Size(280, 640),
                textScaler: TextScaler.linear(2.4),
              ),
              child: CupertinoPageScaffold(
                child: NativeGallerySectionRow(
                  section: section,
                  onSelect: (v) => selected = v,
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        final list = tester.widget<ListView>(find.byType(ListView));
        expect(list.scrollDirection, Axis.horizontal);
        await tester.tap(find.byType(CupertinoButton).first);
        expect(selected, same(section.variants.first));
        await tester.drag(find.byType(ListView), const Offset(-1200, 0));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
      },
    );
  });

  group('NativeFaceGridScreen', () {
    for (final (size, scale) in [
      (const Size(280, 640), 2.4),
      (const Size(411, 905), 1.0),
      (const Size(900, 700), 1.0),
    ]) {
      testWidgets(
        'All Faces lazy traversal and exact preset $size / $scale',
        tags: ['widget', 'assets'],
        (tester) async {
          final semantics = tester.ensureSemantics();
          tester.view.devicePixelRatio = 1;
          tester.view.physicalSize = size;
          addTearDown(tester.view.reset);
          final sections = await tester.runAsync(NativeGalleryCollections.load);
          final bridge = WatchBridgeService(events: const Stream.empty());
          final controller = NativeFaceController(bridge);
          addTearDown(controller.dispose);
          addTearDown(bridge.dispose);
          NativeGalleryVariant? selected;
          await tester.pumpWidget(
            CupertinoApp(
              home: MediaQuery(
                data: MediaQueryData(
                  size: size,
                  textScaler: TextScaler.linear(scale),
                ),
                child: NativeFaceGridScreen(
                  sections: sections!.reversed.toList(),
                  controller: controller,
                  onSelect: (variant) => selected = variant,
                ),
              ),
            ),
          );
          await tester.pumpAndSettle();
          expect(tester.takeException(), isNull);
          expect(find.text('All Watch Faces'), findsOneWidget);
          final cards = tester
              .widgetList<NativeGalleryCard>(find.byType(NativeGalleryCard))
              .toList();
          expect(
            cards.length,
            lessThan(231),
          ); // GridView builds only nearby rows.
          expect(cards.first.variant.template.title('en'), 'Activity Analog');
          final exact = cards.first.variant;
          await tester.tap(
            find.descendant(
              of: find.byKey(const ValueKey('native-all-face-0')),
              matching: find.byType(CupertinoButton),
            ),
          );
          expect(selected, same(exact));
          expect(controller.result, NativeFaceResult.idle);

          final scrollable = tester.state<ScrollableState>(
            find.byType(Scrollable),
          );
          // Lazy grids revise their estimate as rows are visited. Settle at the
          // actual tail before asserting the final preset rather than a first extent.
          for (var i = 0; i < 8; i++) {
            scrollable.position.jumpTo(scrollable.position.maxScrollExtent);
            await tester.pumpAndSettle();
            if ((scrollable.position.pixels -
                        scrollable.position.maxScrollExtent)
                    .abs() <
                1) {
              break;
            }
          }
          expect(
            find.byKey(const ValueKey('native-all-face-230')),
            findsOneWidget,
          );
          expect(tester.takeException(), isNull);
          expect(controller.result, NativeFaceResult.idle);
          semantics.dispose();
        },
      );
    }

    testWidgets(
      'Equal names retain native preset order; unavailable Photos is disabled',
      tags: ['widget', 'assets'],
      (tester) async {
        final sections = await tester.runAsync(NativeGalleryCollections.load);
        final california = sections!.singleWhere(
          (s) => s.title('en') == 'California',
        );
        final photos = sections.singleWhere(
          (s) => s.variants.any((v) => v.template.requiresPhotos),
        );
        final bridge = WatchBridgeService(events: const Stream.empty());
        final controller = NativeFaceController(bridge);
        addTearDown(controller.dispose);
        addTearDown(bridge.dispose);
        await tester.pumpWidget(
          CupertinoApp(
            home: NativeFaceGridScreen(
              sections: [photos, california],
              controller: controller,
              onSelect: (_) => fail('No preset was tapped'),
            ),
          ),
        );
        await tester.pumpAndSettle();
        final cards = tester
            .widgetList<NativeGalleryCard>(find.byType(NativeGalleryCard))
            .toList();
        expect(cards.take(6).map((c) => c.variant), california.variants);
        await tester.scrollUntilVisible(
          find.byKey(const ValueKey('native-all-face-6')),
          200,
        );
        await tester.pumpAndSettle();
        final photoCard = tester.widget<NativeGalleryCard>(
          find.byKey(const ValueKey('native-all-face-6')),
        );
        expect(photoCard.variant, same(photos.variants.first));
        expect(photoCard.onPressed, isNull);
      },
    );
  });

  group('NativeFaceControls', () {
    test(
      'Photos summary uses received palette labels without displaying native dictionaries',
      tags: ['unit', 'assets'],
      () async {
        await NativeFaceGallery.load();
        final profile = NativeFaceGallery.profile(
          'bundle:com.apple.NTKParmesanFaceBundle',
        )!;
        final config =
            jsonDecode(profile.configurationJson) as Map<String, dynamic>;
        config['customization']['color']['slots']['future-slot'] = {
          'opaque': 31,
        };
        final before = jsonEncode(config);
        final face = NativeWatchFace(
          'test',
          'com.apple.NTKParmesanFaceBundle',
          before.length,
          configurationJson: before,
        );
        final summary = nativeFaceSummary(face);
        for (final control in profile.controls) {
          final token = control.value(config);
          final group = control.group(config);
          if (token != null &&
              group != null &&
              group.labels.containsKey(token)) {
            expect(summary, contains(group.title(token, 'en')));
          }
        }
        expect(summary, isNot(contains('{')));
        expect(summary, isNot(contains('future-slot')));
        expect(jsonEncode(face.configuration), before);
      },
    );

    test(
      'Photos follows native style palettes and remembers each independently',
      tags: ['unit', 'assets'],
      () async {
        await NativeFaceGallery.load();
        final profile = NativeFaceGallery.profile(
          'bundle:com.apple.NTKParmesanFaceBundle',
        )!;
        final config =
            jsonDecode(profile.configurationJson) as Map<String, dynamic>;
        config['opaque'] = {'future-field': 31};
        config['customization']['color']['slots']['unknown-slot'] =
            'opaque-color';
        final photo = profile.controls.singleWhere(
          (v) => v.path.last == 'style-color',
        );
        final time = profile.controls.singleWhere(
          (v) => v.path.last == 'time-color',
        );
        expect(photo.group(config)!.labels.length, 1);
        expect(time.group(config)!.labels.length, 186);
        expect(time.select(config, 'standard.blue'), isTrue);

        profile.selectOption(config, 'style', 'duotone');
        expect(photo.group(config)!.labels.length, 114);
        expect(photo.value(config), 'standard.red');
        expect(photo.select(config, 'standard.orange'), isTrue);
        expect(config['customData']['3'], 'standard.orange');
        profile.selectOption(config, 'style', 'monotone');
        expect(photo.group(config)!.labels.length, 184);
        expect(photo.value(config), 'standard.red');
        expect(photo.select(config, 'standard.blue'), isTrue);
        expect(config['customData']['2'], 'standard.blue');
        profile.selectOption(config, 'style', 'duotone');
        expect(photo.value(config), 'standard.orange');
        profile.selectOption(config, 'style', 'bw');
        expect(photo.value(config), 'plain.plain');
        profile.selectOption(config, 'style', 'tritone');
        expect(photo.group(config)!.labels.length, 6);
        final before = jsonEncode(config);
        expect(photo.select(config, 'standard.blue'), isFalse);
        expect(jsonEncode(config), before);
        expect(photo.select(config, 'tritone.tritone-02'), isTrue);
        expect(config['customData']['4'], 'tritone.tritone-02');
        expect(time.value(config), 'standard.blue');
        expect(
          config['customization']['color']['slots']['unknown-slot'],
          'opaque-color',
        );
        expect(config['opaque'], {'future-field': 31});
      },
    );

    test(
      'Unknown observed styles and palettes are preserved without guessed replacements',
      tags: ['unit', 'assets'],
      () async {
        await NativeFaceGallery.load();
        final profile = NativeFaceGallery.profile(
          'bundle:com.apple.NTKParmesanFaceBundle',
        )!;
        final config =
            jsonDecode(profile.configurationJson) as Map<String, dynamic>;
        config['customization']['style'] = 'future-style';
        config['customization']['color']['slots']['style-color'] =
            'future-color';
        final photo = profile.controls.first;
        final before = jsonEncode(config);
        expect(photo.group(config), isNull);
        expect(photo.select(config, 'standard.red'), isFalse);
        profile.selectOption(config, 'typeface', 'classic');
        expect(photo.value(config), 'future-color');
        expect(jsonEncode(config).replaceFirst('classic', 'modern'), before);
      },
    );

    test(
      'Nested profiles restrict edits and use modular locale fallback',
      tags: ['unit'],
      () {
        final raw = {
          'path': ['customization', 'color', 'slots', 'time-color'],
          'titles': {'en': 'Time Color', 'de': 'Zeitfarbe'},
          'groups': {
            '*': {
              'values': [
                {
                  'value': 'red',
                  'labels': {'en': 'Red', 'de': 'Rot'},
                },
              ],
            },
          },
        };
        final control = NativeFaceControl.fromJson(raw);
        final config = <String, dynamic>{};
        expect(control.title('de_DE'), 'Zeitfarbe');
        expect(control.group(config)!.title('red', 'fr'), 'Red');
        expect(control.select(config, 'red'), isTrue);
        expect(control.value(config), 'red');
        expect(
          () => NativeFaceControl.fromJson({
            ...raw,
            'path': ['version', 'value'],
          }),
          throwsFormatException,
        );
        expect(
          () => control.group(config)!.labels.clear(),
          throwsUnsupportedError,
        );
        expect(() => control.path.clear(), throwsUnsupportedError);
      },
    );

    test(
      'Stripes exposes 9 dynamic slotted stripe color controls gated by detail count',
      tags: ['unit', 'assets'],
      () async {
        await NativeFaceGallery.load();
        final stripes = NativeFaceGallery.profile(
          'bundle:com.apple.NTKMargaritaFaceBundle',
        )!;
        expect(stripes.controls, hasLength(9));
        final config =
            jsonDecode(stripes.configurationJson) as Map<String, dynamic>;
        // Default detail is 9 -> all 9 stripe controls active
        expect(
          stripes.controls.where((c) => c.group(config) != null),
          hasLength(9),
        );
        expect(stripes.controls.first.title('en'), 'Stripe 1');
        expect(stripes.controls.first.title('ru-RU'), 'Полоса 1');
        // Switching detail to 3 activates only Stripes 1..3
        stripes.selectOption(config, 'detail', '3');
        final active = stripes.controls
            .where((c) => c.group(config) != null)
            .toList();
        expect(active, hasLength(3));
        expect(active[0].select(config, 'orange'), isTrue);
        expect(config['customization']['color']['slots']['0'], 'orange');
        expect(stripes.controls[4].select(config, 'orange'), isFalse);
        expect(stripes.package(configuration: config), isNotEmpty);
      },
    );
  });

  group('WatchFaceCodec', () {
    test(
      'WatchFaceCodec encodes and decodes Apple .watchface format correctly',
      tags: ['unit'],
      () {
        final originalFace = WatchFaceCatalog.wayfinderOrange.copyWith(
          title: 'Тестовый Wayfinder',
          primaryColor: const Color(0xFFFF9500),
          bezelStyle: BezelStyle.incline,
        );

        // Encode to Apple .watchface ZIP package
        final archiveBytes = WatchFaceCodec.encode(originalFace);
        expect(archiveBytes, isNotNull);
        expect(archiveBytes.isNotEmpty, isTrue);

        // Decode back
        final decodedResult = WatchFaceCodec.decode(archiveBytes);
        final decodedFace = decodedResult.face;

        expect(decodedFace.title, equals('Тестовый Wayfinder'));
        expect(decodedFace.family, equals(WatchFaceFamily.wayfinder));
        expect(decodedFace.bezelStyle, equals(BezelStyle.incline));
        expect(
          decodedFace.primaryColor.toARGB32(),
          equals(originalFace.primaryColor.toARGB32()),
        );
        expect(
          decodedFace.effectiveNtkFaceStyle,
          equals('NTKFaceStyleWayfinder'),
        );
      },
    );

    test(
      'WatchFaceCache.sanitizeFileStem neutralizes path traversal',
      tags: ['unit'],
      () {
        expect(
          WatchFaceCache.sanitizeFileStem('../../etc/passwd'),
          '____etc_passwd',
        );
        expect(WatchFaceCache.sanitizeFileStem('..'), 'face');
        expect(WatchFaceCache.sanitizeFileStem('.hidden'), 'hidden');
        expect(WatchFaceCache.sanitizeFileStem('local_123'), 'local_123');
      },
    );
  });
}
