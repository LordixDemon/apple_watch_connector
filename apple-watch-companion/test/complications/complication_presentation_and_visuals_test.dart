import 'dart:convert';
import 'dart:typed_data';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:apple_watch_companion/models/native_face_collection.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_complication_picker.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_preview.dart';
import 'package:apple_watch_companion/services/native_complication_choices.dart';
import 'package:apple_watch_companion/services/native_complication_presentation.dart';
import 'package:apple_watch_companion/services/native_complication_visuals.dart';
import 'package:apple_watch_companion/services/native_face_gallery.dart';
import 'package:apple_watch_companion/widgets/ios_list_tile.dart';

// Valid 1x1 transparent PNG for testing Photos memory preview.
final _tinyPng = Uint8List.fromList(const [
  0x89,
  0x50,
  0x4E,
  0x47,
  0x0D,
  0x0A,
  0x1A,
  0x0A,
  0x00,
  0x00,
  0x00,
  0x0D,
  0x49,
  0x48,
  0x44,
  0x52,
  0x00,
  0x00,
  0x00,
  0x01,
  0x00,
  0x00,
  0x00,
  0x01,
  0x08,
  0x06,
  0x00,
  0x00,
  0x00,
  0x1F,
  0x15,
  0xC4,
  0x89,
  0x00,
  0x00,
  0x00,
  0x0A,
  0x49,
  0x44,
  0x41,
  0x54,
  0x78,
  0x9C,
  0x63,
  0x00,
  0x01,
  0x00,
  0x00,
  0x05,
  0x00,
  0x01,
  0x0D,
  0x0A,
  0x2D,
  0xB4,
  0x00,
  0x00,
  0x00,
  0x00,
  0x49,
  0x45,
  0x4E,
  0x44,
  0xAE,
  0x42,
  0x60,
  0x82,
]);

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('NativeComplicationPresentation', () {
    test(
      'Static bundle names require exact app and bundle and never name an opaque preset',
      tags: ['unit', 'assets'],
      () async {
        await NativeComplicationPresentation.load();
        final names = NativeComplicationPresentation({});
        const value = {
          'bundle app identifier': 'com.apple.NanoCompass.watchkitapp',
          'bundle identifier': 'com.apple.NanoCompass.complications.level',
        };
        expect(names.title(value), 'Level');
        expect(
          names.title({...value, 'bundle app identifier': 'other.app'}),
          value['bundle identifier'],
        );
        expect(
          names.title({...value, 'bundle identifier': 'unknown.bundle'}),
          'unknown.bundle',
        );
        expect(
          names.title({
            ...value,
            'bundle app complication descriptor': {
              'identifier': 'opaque-preset',
            },
          }),
          'opaque-preset',
        );
        expect(
          names.title({
            ...value,
            'bundle app complication descriptor': {
              'displayName': 'Received name',
            },
          }),
          'Received name',
        );
        expect(
          names.catalogNotice(true, [
            {
              'complications': {'center': value},
            },
          ]),
          isNull,
        );
      },
    );

    Map<String, dynamic> descriptor(Object? intent) => {
      'containerBundleIdentifier': 'received.app',
      'extensionBundleIdentifier': 'received.extension',
      'kind': 'received.kind',
      'intent': ?intent,
    };
    Map<String, dynamic> catalog(List<Map<String, dynamic>> rows) => {
      'WidgetComplications:received.app': {
        for (var i = 0; i < rows.length; i++) '$i': rows[i],
      },
    };

    test(
      'Decoded inventory cannot hide missing current widget variants',
      tags: ['unit'],
      () {
        final config = <String, dynamic>{
          'complications': {
            'bottom': {'type': 56, 'descriptor': descriptor('current-archive')},
          },
        };
        final absent = NativeComplicationPresentation({});
        expect(
          absent.catalogNotice(true, [config]),
          contains('available variants'),
        );
        final present = NativeComplicationPresentation(
          catalog([
            {
              'descriptor': descriptor('different-preset'),
              'name': 'Received preset',
            },
          ]),
        );
        // Archive equality is not the definition of provider inventory coverage.
        expect(present.catalogNotice(true, [config]), isNull);
        expect(
          present.catalogNotice(false, [config]),
          contains('Some descriptors'),
        );
        expect(present.catalogNotice(true, [null, {}]), isNull);
        final different =
            jsonDecode(jsonEncode(config)) as Map<String, dynamic>;
        different['complications']['bottom']['descriptor']['extensionBundleIdentifier'] =
            'different.extension';
        expect(
          present.catalogNotice(true, [different]),
          contains('available variants'),
        );
        expect(
          config['complications']['bottom']['descriptor']['extensionBundleIdentifier'],
          'received.extension',
        );
      },
    );

    test(
      'Exact opaque descriptors match structurally without conflating presets',
      tags: ['unit'],
      () {
        final first = descriptor({
          'values': [1, 2],
          'id': 'first',
        });
        final second = descriptor({
          'id': 'second',
          'values': [1, 2],
        });
        final data = catalog([
          {'descriptor': first, 'name': 'First preset'},
          {'descriptor': second, 'name': 'Second preset'},
        ]);
        final before = jsonEncode(data);
        final names = NativeComplicationPresentation(data);
        expect(
          names.title({
            'descriptor': descriptor({
              'id': 'first',
              'values': [1, 2],
            }),
          }),
          'First preset',
        );
        expect(names.title({'descriptor': second}), 'Second preset');
        expect(
          names.title({'descriptor': descriptor('unknown')}),
          'received.kind',
        );
        expect(jsonEncode(data), before);
      },
    );

    test(
      'Observed slot hint is scoped to the actual face and slot',
      tags: ['unit'],
      () {
        final names = NativeComplicationPresentation(
          catalog([
            {
              'descriptor': descriptor('one'),
              'name': 'One',
              'observedSlots': ['face:top'],
            },
            {
              'descriptor': descriptor('two'),
              'name': 'Two',
              'observedSlots': ['face:bottom'],
            },
          ]),
        );
        final value = {'descriptor': descriptor('unresolved')};
        expect(names.title(value, faceId: 'face', slot: 'top'), 'One');
        expect(
          names.title(value, faceId: 'other', slot: 'top'),
          'received.kind',
        );
      },
    );

    test(
      'Legacy lookup is extension scoped and preserves user info',
      tags: ['unit'],
      () {
        final legacy = {
          'identifier': 'id',
          'userInfo': {
            'settings': [1, null],
          },
        };
        final data = <String, dynamic>{
          'BundleComplications:extension': {
            'id': {'bundleDescriptor': legacy, 'name': 'Native preset'},
          },
          'BundleComplications:other': {
            'id': {'bundleDescriptor': legacy, 'name': 'Wrong provider'},
          },
        };
        final names = NativeComplicationPresentation(data);
        expect(
          names.title({
            'bundle identifier': 'extension',
            'bundle app complication descriptor': jsonDecode(
              jsonEncode(legacy),
            ),
          }),
          'Native preset',
        );
        expect(
          names.title({
            'bundle identifier': 'unknown',
            'bundle app complication descriptor': legacy,
          }),
          'id',
        );
      },
    );

    test(
      'Firmware label hints are exact identities and subordinate to Watch names',
      tags: ['unit', 'assets'],
      () async {
        await NativeComplicationPresentation.load();
        final uv = {
          'containerBundleIdentifier': 'com.apple.weather.watchapp',
          'extensionBundleIdentifier': 'com.apple.weather.watchapp.widgets',
          'kind': 'com.apple.weather.widget.uv',
          'intent': 'private-original-data',
        };
        final names = NativeComplicationPresentation({});
        final value = {'descriptor': uv};
        final before = jsonEncode(value);
        expect(names.title(value), 'UV Index');
        expect(
          names.title({
            'descriptor': {
              ...uv,
              'extensionBundleIdentifier': 'different.extension',
            },
          }),
          'com.apple.weather.widget.uv',
        );
        expect(
          NativeComplicationPresentation(
            catalog([
              {'descriptor': uv, 'name': 'Received location'},
            ]),
          ).title(value),
          'Received location',
        );
        expect(jsonEncode(value), before);
        expect(
          names.title({
            'descriptor': {
              'containerBundleIdentifier': 'com.apple.findmy.finddevices',
              'extensionBundleIdentifier':
                  'com.apple.findmy.finddevices.FindDevicesWidgetExtension',
              'kind': 'com.apple.findmy.finddevices.widget',
            },
          }),
          'Find Devices',
        );
        expect(
          names.title({
            'bundle app identifier': 'com.apple.NanoSleep.watchkitapp',
            'bundle identifier': 'com.apple.NanoSleepComplication',
          }),
          'Sleep',
        );
      },
    );

    test('Opaque JSON is never shown as a fallback title', tags: ['unit'], () {
      final names = NativeComplicationPresentation({});
      expect(names.title(null), 'None');
      expect(
        names.title({
          'future': {'secret': 'opaque-intent'},
        }),
        'Unknown complication',
      );
      expect(names.title({'descriptor': {}}), 'Unknown complication');
    });
  });

  group('NativeComplicationVisuals and picker UI', () {
    test(
      'Loads watchOS 26.2 slot frames, built-in Compass/Weather artwork, and all 56 face descriptions',
      tags: ['unit', 'assets'],
      () async {
        final templates = await NativeFaceGallery.load();
        expect(NativeComplicationVisuals.isLoaded, isTrue);
        expect(templates.length, 56);

        // Every single watch face has official localized descriptions in en/ru/zh/ko
        for (final tmpl in templates) {
          for (final locale in const ['en', 'ru', 'zh', 'ko']) {
            final desc = tmpl.description(locale);
            expect(
              desc,
              isNotNull,
              reason: 'Missing $locale desc for ${tmpl.family}',
            );
            expect(desc!.length, greaterThan(10));
          }
        }

        // Waypoint slot frames include exact transformed center rect & position=left variant
        final wpDefault = NativeComplicationVisuals.slotFrames(
          'bundle:com.apple.NTKLeghornFaceBundle',
          {'position': 'right'},
        );
        expect(
          wpDefault.keys,
          containsAll(['center', 'top left', 'top right', 'bottom left']),
        );
        expect(wpDefault['center']!.nx * 422, closeTo(219.55, 1.0));
        expect(wpDefault['center']!.ny * 514, closeTo(329.42, 1.0));

        final wpLeft = NativeComplicationVisuals.slotFrames(
          'bundle:com.apple.NTKLeghornFaceBundle',
          {'position': 'left'},
        );
        expect(wpLeft['center']!.nx, lessThan(wpDefault['center']!.nx));

        // Compass Level wire matches and resolves distinct corner + XL artwork
        const levelWire = {
          'bundle app identifier': 'com.apple.NanoCompass.watchkitapp',
          'bundle identifier': 'com.apple.NanoCompass.complications.level',
        };
        final level = NativeComplicationVisuals.matchConfiguration(levelWire);
        expect(level, isNotNull);
        expect(level!.id, 'compass.level');
        expect(level.title('ru'), 'Уровень');
        expect(level.sectionTitle('ru'), 'Компас');
        final xlAsset = level.artworkAssetForSlot('center', const [12]);
        final tlAsset = level.artworkAssetForSlot('top left', const [8]);
        final trAsset = level.artworkAssetForSlot('top right', const [8]);
        expect(xlAsset, isNotNull);
        expect(tlAsset, isNotNull);
        expect(trAsset, isNotNull);
        expect(tlAsset, isNot(trAsset));

        // WidgetKit descriptors match specific complication profiles
        final uvMatch = NativeComplicationVisuals.matchConfiguration({
          'type': 56,
          'descriptor': {
            'containerBundleIdentifier': 'com.apple.weather.watchapp',
            'extensionBundleIdentifier': 'com.apple.weather.watchapp.widgets',
            'kind': 'com.apple.weather.widget.uv',
          },
        });
        expect(uvMatch?.id, 'weather.uv');
      },
    );

    test(
      'Grouped picker items expose built-in Compass, Battery, Weather, Date from scratch and deduplicate Watch items',
      tags: ['unit', 'assets'],
      () async {
        final templates = await NativeFaceGallery.load();
        final waypoint = templates.singleWhere(
          (t) => t.family == 'bundle:com.apple.NTKLeghornFaceBundle',
        );

        // Even with an empty Watch collection, Waypoint center offers Compass Level & friends!
        final centerItems =
            NativeComplicationChoices.pickerItemsForTemplateSlot(
              waypoint,
              'center',
              const NativeFaceCollection(),
              locale: 'ru',
            );
        expect(
          centerItems.any((i) => i.title == 'Уровень' && i.section == 'Компас'),
          isTrue,
        );
        expect(
          centerItems.any((i) => i.title == 'Компас' && i.section == 'Компас'),
          isTrue,
        );
        expect(centerItems.any((i) => i.title == 'Аккумулятор'), isTrue);
        expect(centerItems.every((i) => i.section.isNotEmpty), isTrue);

        // When Watch reports a WidgetKit UV complication, built-in UV is deduplicated
        final watchUv = {
          'type': 56,
          'app': 'com.apple.weather.watchapp',
          'extension': 'com.apple.weather.watchapp',
          'descriptor': {
            'containerBundleIdentifier': 'com.apple.weather.watchapp',
            'extensionBundleIdentifier': 'com.apple.weather.watchapp.widgets',
            'kind': 'com.apple.weather.widget.uv',
            'intent': 'watch-uv-opaque',
          },
        };
        final collection = NativeFaceCollection(
          complicationCatalogJson: jsonEncode({
            'WidgetComplications:com.apple.weather.watchapp': {
              'uv': {
                'name': 'Watch UV',
                'families': [8],
                'descriptor': watchUv['descriptor'],
              },
            },
          }),
        );
        final cornerItems =
            NativeComplicationChoices.pickerItemsForTemplateSlot(
              waypoint,
              'top right',
              collection,
              locale: 'en',
            );
        final uvEntries = cornerItems
            .where(
              (i) =>
                  NativeComplicationVisuals.matchConfiguration(i.value)?.id ==
                  'weather.uv',
            )
            .toList();
        expect(uvEntries, hasLength(1));
        expect(uvEntries.single.title, 'Watch UV');
        expect(uvEntries.single.section, 'Weather');
        expect(uvEntries.single.artworkAsset, isNotNull);
      },
    );

    testWidgets(
      'NativeFacePreview composites Waypoint Compass Level, Monogram text, and Photos preview',
      tags: ['widget', 'assets'],
      (tester) async {
        final templates = (await tester.runAsync(NativeFaceGallery.load))!;
        final waypoint = templates.singleWhere(
          (t) => t.family == 'bundle:com.apple.NTKLeghornFaceBundle',
        );
        final colorFace = templates.singleWhere(
          (t) => t.family == 'type:color rich',
        );
        final photosFace = templates.singleWhere((t) => t.requiresPhotos);

        // 1. Waypoint with Compass Level in center + Battery in top left + hidden bottom right
        final wpCfg =
            jsonDecode(waypoint.configurationJson) as Map<String, dynamic>;
        wpCfg['complications'] = {
          'center': {
            'bundle app identifier': 'com.apple.NanoCompass.watchkitapp',
            'bundle identifier': 'com.apple.NanoCompass.complications.level',
          },
          'top left': {'app': 'battery'},
          'bottom right': {
            'app': 'stopwatch',
          }, // Unavailable when position == right!
        };
        await tester.pumpWidget(
          CupertinoApp(
            home: Center(
              child: NativeFacePreview(
                template: waypoint,
                width: 140,
                configuration: wpCfg,
              ),
            ),
          ),
        );
        await tester.pump();
        // Base face + 2 visible complication Positioned overlays (bottom right suppressed!)
        expect(
          find.descendant(
            of: find.byType(NativeFacePreview),
            matching: find.byType(Positioned),
          ),
          findsNWidgets(2),
        );

        // 2. Color face with active Monogram renders live monogram text
        final colorCfg =
            jsonDecode(colorFace.configurationJson) as Map<String, dynamic>;
        colorCfg['complications'] = {
          'monogram': {'app': 'monogram'},
        };
        await tester.pumpWidget(
          CupertinoApp(
            home: Center(
              child: NativeFacePreview(
                template: colorFace,
                width: 140,
                configuration: colorCfg,
                monogramText: 'MK',
              ),
            ),
          ),
        );
        await tester.pump();
        expect(find.text('MK'), findsOneWidget);

        // 3. Photos face renders genuine default preview (not CupertinoIcons.photo) and live photo with 10:09
        await tester.pumpWidget(
          CupertinoApp(
            home: Center(
              child: NativeFacePreview(
                template: photosFace,
                width: 140,
                photoBytes: _tinyPng,
              ),
            ),
          ),
        );
        await tester.pump();
        expect(find.byIcon(CupertinoIcons.photo), findsNothing);
        expect(find.text('10:09'), findsOneWidget);
      },
    );

    testWidgets(
      'NativeComplicationPicker groups by App section, filters via search, and returns chosen JSON',
      tags: ['widget', 'assets'],
      (tester) async {
        final templates = (await tester.runAsync(NativeFaceGallery.load))!;
        final waypoint = templates.singleWhere(
          (t) => t.family == 'bundle:com.apple.NTKLeghornFaceBundle',
        );
        final items = NativeComplicationChoices.pickerItemsForTemplateSlot(
          waypoint,
          'center',
          const NativeFaceCollection(),
          locale: 'en',
        );
        const current = {
          'bundle app identifier': 'com.apple.NanoCompass.watchkitapp',
          'bundle identifier': 'com.apple.NanoCompass.complications.level',
        };
        String? picked;
        await tester.pumpWidget(
          CupertinoApp(
            home: Builder(
              builder: (context) => CupertinoButton(
                onPressed: () async {
                  picked = await pushNativeComplicationPicker(
                    context,
                    title: 'Center',
                    items: items,
                    currentValue: current,
                    presentation: NativeComplicationPresentation(const {}),
                  );
                },
                child: const Text('Open'),
              ),
            ),
          ),
        );
        await tester.tap(find.text('Open'));
        await tester.pumpAndSettle();

        // Search filters to Compass Level and displays section header + checkmark
        await tester.enterText(find.byType(CupertinoSearchTextField), 'Level');
        await tester.pump();
        expect(find.text('Compass'), findsOneWidget);
        expect(find.widgetWithText(IosListTile, 'Level'), findsOneWidget);
        expect(find.byIcon(CupertinoIcons.check_mark), findsOneWidget);

        // Tap Level -> pops with verified Compass Level JSON
        await tester.tap(find.widgetWithText(IosListTile, 'Level'));
        await tester.pumpAndSettle();
        expect(picked, isNotNull);
        expect(jsonDecode(picked!), current);
      },
    );
  });
}
