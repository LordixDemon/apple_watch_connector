import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_complication_settings_screen.dart';
import 'package:apple_watch_companion/services/native_binary_plist.dart';
import 'package:apple_watch_companion/services/native_complication_choices.dart';
import 'package:apple_watch_companion/services/native_complication_presentation.dart';
import 'package:apple_watch_companion/services/native_intent_identity.dart';
import 'package:apple_watch_companion/services/native_intent_parameters.dart';
import 'package:apple_watch_companion/services/native_intent_variants.dart';
import 'package:apple_watch_companion/widgets/ios_list_tile.dart';
import '../support/bridge_fixtures.dart';

String _parameterFixture(String name) => base64Encode(
  File('test/fixtures/native-parameters-46-$name.bplist').readAsBytesSync(),
);

Map<String, dynamic> _parameterValue(String intent) => {
  'type': 56,
  'unknownWrapper': {'keep': 'original'},
  'descriptor': {
    'containerBundleIdentifier': 'research.app',
    'extensionBundleIdentifier': 'research.widget',
    'kind': 'ResearchIntervalWidget',
    'intent': intent,
    'unknownDescriptor': true,
  },
};

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('NativeIntentIdentity', () {
    Uint8List identityFixture(String name) =>
        File('test/fixtures/native-intent-43-$name.bplist').readAsBytesSync();
    NativeIntentIdentity intent(String name) =>
        NativeIntentIdentity.parse(base64Encode(identityFixture(name)))!;

    test(
      'Re-archived settings retain identity across UUID, UID allocation and schema metadata changes',
      tags: ['unit'],
      () {
        expect(intent('original').same(intent('rearchived')), true);
        expect(intent('rearchived').same(intent('original')), true);
        for (final changed in ['duration', 'schema', 'future', 'identifier']) {
          expect(
            intent('original').same(intent(changed)),
            false,
            reason: changed,
          );
        }
      },
    );

    test(
      'Malformed and oversized input cannot supply a presentation identity',
      tags: ['unit'],
      () {
        expect(NativeIntentIdentity.parse('not base64'), isNull);
        expect(NativeIntentIdentity.parse(base64Encode(Uint8List(10))), isNull);
        expect(NativeIntentIdentity.parse('A' * 131073), isNull);
        expect(NativeIntentIdentity.parse(null), isNull);
      },
    );

    test(
      '128-bit integer encoding is explicit and lossless; ordinary readers remain strict',
      tags: ['unit'],
      () {
        final data =
            NativeBinaryPlist.decode(
                  identityFixture('original'),
                  allowUids: true,
                )
                as Map;
        final objects = data[r'$objects'] as List;
        final root =
            objects[(data[r'$top']['root'] as NativePlistUid).value] as Map;
        final backing =
            objects[(root['backingStore'] as NativePlistUid).value] as Map;
        final nested = backing['codableDescriptionBytes'] as Uint8List;
        expect(
          () => NativeBinaryPlist.decode(nested, allowUids: true),
          throwsFormatException,
        );
        final wide =
            NativeBinaryPlist.decode(
                  nested,
                  allowUids: true,
                  allowWideIntegers: true,
                )
                as Map;
        final table = wide[r'$objects'] as List;
        final schema =
            table[(wide[r'$top']['root'] as NativePlistUid).value] as Map;
        expect(
          table[(schema['versioningHash'] as NativePlistUid).value],
          (BigInt.one << 63) + BigInt.from(17),
        );
      },
    );

    test(
      'Presentation uses matched parameters and isolates unknown fields and provider identities',
      tags: ['unit'],
      () {
        Map<String, dynamic> descriptor(String name) => {
          'kind': 'research.timer',
          'containerBundleIdentifier': 'research.app',
          'extensionBundleIdentifier': 'research.extension',
          'intent': base64Encode(identityFixture(name)),
        };
        final catalog = <String, dynamic>{
          'WidgetComplications:research.app': {
            '15': {'descriptor': descriptor('rearchived'), 'name': '15 min'},
            '1': {'descriptor': descriptor('duration'), 'name': '1 min'},
          },
        };
        final names = NativeComplicationPresentation(catalog);
        final value = {'descriptor': descriptor('original')};
        final before = jsonEncode(value);
        expect(names.title(value), '15 min');
        expect(names.title({'descriptor': descriptor('duration')}), '1 min');
        expect(
          names.title({'descriptor': descriptor('schema')}),
          'research.timer',
        );
        expect(
          names.title({
            'descriptor': {...descriptor('original'), 'future': 'unknown'},
          }),
          'research.timer',
        );
        expect(
          names.title({
            'descriptor': {
              ...descriptor('original'),
              'extensionBundleIdentifier': 'different',
            },
          }),
          'research.timer',
        );
        expect(jsonEncode(value), before);
      },
    );
  });

  group('NativeIntentParameters', () {
    for (final scale in [1.0, 2.0]) {
      testWidgets(
        'Parameter settings fit 320dp at text scale $scale',
        tags: ['widget'],
        (tester) async {
          tester.view.physicalSize = const Size(320, 640);
          tester.view.devicePixelRatio = 1;
          addTearDown(tester.view.resetPhysicalSize);
          addTearDown(tester.view.resetDevicePixelRatio);
          final source = _parameterFixture('bounded');
          await tester.pumpWidget(
            CupertinoApp(
              builder: (context, child) => MediaQuery(
                data: MediaQuery.of(
                  context,
                ).copyWith(textScaler: TextScaler.linear(scale)),
                child: child!,
              ),
              home: NativeComplicationSettingsScreen(
                title: 'Settings for Bottom Left',
                value: _parameterValue(source),
                parameters: NativeIntentParameters.parse(source)!,
              ),
            ),
          );
          await tester.enterText(find.byType(CupertinoTextField), 'Infinity');
          await tester.pumpAndSettle();
          expect(
            find.text('Enter a finite duration within its supported range.'),
            findsOneWidget,
          );
          expect(tester.takeException(), isNull);
        },
      );
    }

    test(
      'Schema supplies field, name and title; only duration bytes change',
      tags: ['unit'],
      () {
        for (final name in ['scalar', 'alternate-field']) {
          final source = _parameterFixture(name);
          final parameters = NativeIntentParameters.parse(source)!;
          expect(parameters.durations.single.name, 'researchInterval');
          expect(parameters.durations.single.title, 'Research interval');
          expect(parameters.durations.single.seconds, 900);
          expect(parameters.update({'researchInterval': 900}), source);
          final alternateEncoding = source
              .replaceAll('+', '-')
              .replaceAll('/', '_');
          expect(
            NativeIntentParameters.parse(
              alternateEncoding,
            )!.update({'researchInterval': 900}),
            alternateEncoding,
          );
          final edited = parameters.update({'researchInterval': 1234.5});
          expect(
            NativeIntentParameters.parse(edited)!.durations.single.seconds,
            1234.5,
          );
          final a = base64Decode(source), b = base64Decode(edited);
          expect(a.length, b.length);
          final changed = [
            for (var i = 0; i < a.length; i++)
              if (a[i] != b[i]) i,
          ];
          expect(changed, isNotEmpty);
          expect(changed.length, lessThanOrEqualTo(8));
          expect(changed.last - changed.first, lessThan(8));
          // Offset inspection is optional, and points into the original buffer.
          final document = NativeBinaryPlist.inspect(
            a,
            allowUids: true,
            allowWideIntegers: true,
          );
          for (final entry in document.dataOffsets.entries) {
            expect(
              a.sublist(entry.value, entry.value + entry.key.length),
              entry.key,
            );
          }
        }
      },
    );

    test(
      'Ambiguous, aliased, corrupt and out-of-range parameters are refused',
      tags: ['unit'],
      () {
        for (final name in ['duplicate', 'nan', 'alias']) {
          expect(NativeIntentParameters.parse(_parameterFixture(name)), isNull);
        }
        expect(NativeIntentParameters.parse('not base64'), isNull);
        expect(NativeIntentParameters.parse('A' * 131073), isNull);
        final parameters = NativeIntentParameters.parse(
          _parameterFixture('bounded'),
        )!;
        expect(parameters.durations.single.maximum, 1200);
        expect(
          () => parameters.update({'researchInterval': 1201}),
          throwsFormatException,
        );
        expect(
          () => parameters.update({'researchInterval': -1}),
          throwsFormatException,
        );
        expect(
          () => parameters.update({'researchInterval': double.infinity}),
          throwsFormatException,
        );
        expect(
          () => parameters.update({'unrecognized': 10}),
          throwsFormatException,
        );
        expect(
          NativeIntentParameters.parse(
            parameters.update({'researchInterval': 0}),
          )!.durations.single.seconds,
          0,
        );
      },
    );

    test(
      'Custom duration titles override stale observed-preset display hints',
      tags: ['unit'],
      () {
        final source = _parameterFixture('scalar');
        final original = _parameterValue(source);
        final edited = _parameterValue(
          NativeIntentParameters.parse(
            source,
          )!.update({'researchInterval': 70}),
        );
        final names = NativeComplicationPresentation({
          'WidgetComplications:research.app': {
            'preset': {
              'name': '15 min',
              'descriptor': original['descriptor'],
              'observedSlots': ['face:bottom'],
            },
          },
        });
        expect(names.title(original, faceId: 'face', slot: 'bottom'), '15 min');
        expect(
          names.title(edited, faceId: 'face', slot: 'bottom'),
          'Research interval: 70 s',
        );
        expect((original['descriptor'] as Map)['intent'], source);
        final index = NativeIntentParameterIndex();
        expect(index.read(source), same(index.read(source)));
      },
    );

    testWidgets(
      'Settings saves a local copy, validates input and never sends a command',
      tags: ['widget'],
      (tester) async {
        final original = _parameterValue(_parameterFixture('bounded'));
        final originalJson = jsonEncode(original);
        Map<String, dynamic>? returned;
        await tester.pumpWidget(
          CupertinoApp(
            home: Builder(
              builder: (context) => CupertinoButton(
                child: const Text('Open'),
                onPressed: () async {
                  returned = await Navigator.of(context)
                      .push<Map<String, dynamic>>(
                        CupertinoPageRoute(
                          builder: (_) => NativeComplicationSettingsScreen(
                            title: 'Complication settings',
                            value: original,
                            parameters: NativeIntentParameters.parse(
                              original['descriptor']['intent'],
                            )!,
                          ),
                        ),
                      );
                },
              ),
            ),
          ),
        );
        await tester.tap(find.text('Open'));
        await tester.pumpAndSettle();
        expect(find.text('Research interval (seconds)'), findsOneWidget);
        await tester.enterText(find.byType(CupertinoTextField), 'NaN');
        await tester.pump();
        expect(
          tester
              .widget<CupertinoButton>(
                find.widgetWithText(CupertinoButton, 'SAVE'),
              )
              .onPressed,
          isNull,
        );
        await tester.enterText(find.byType(CupertinoTextField), '1201');
        await tester.pump();
        expect(
          tester
              .widget<CupertinoButton>(
                find.widgetWithText(CupertinoButton, 'SAVE'),
              )
              .onPressed,
          isNull,
        );
        await tester.enterText(find.byType(CupertinoTextField), '70');
        await tester.pump();
        await tester.tap(find.text('SAVE'));
        await tester.pumpAndSettle();
        expect(returned, isNotNull);
        expect(jsonEncode(original), originalJson);
        expect(returned!['unknownWrapper'], original['unknownWrapper']);
        expect(returned!['descriptor']['unknownDescriptor'], true);
        expect(
          NativeIntentParameters.parse(
            returned!['descriptor']['intent'],
          )!.durations.single.seconds,
          70,
        );
        expect(tester.takeException(), isNull);
      },
    );
  });

  group('NativeIntentVariants', () {
    for (final scale in [1.0, 2.0]) {
      testWidgets(
        'Native preset settings select both axes at 320dp / $scale',
        tags: ['widget'],
        (tester) async {
          tester.view.physicalSize = const Size(320, 640);
          tester.view.devicePixelRatio = 1;
          addTearDown(tester.view.resetPhysicalSize);
          addTearDown(tester.view.resetDevicePixelRatio);
          final original = intentComplicationValue('reordered-incumbent');
          final model = NativeIntentVariantIndex().bind(
            source: Object(),
            slot: 'slot',
            current: original,
            choices: intentChoiceGrid,
          )!;
          Map<String, dynamic>? returned;
          await tester.pumpWidget(
            CupertinoApp(
              builder: (context, child) => MediaQuery(
                data: MediaQuery.of(
                  context,
                ).copyWith(textScaler: TextScaler.linear(scale)),
                child: child!,
              ),
              home: Builder(
                builder: (context) => CupertinoButton(
                  child: const Text('Open'),
                  onPressed: () async {
                    returned = await Navigator.of(context)
                        .push<Map<String, dynamic>>(
                          CupertinoPageRoute(
                            builder: (_) => NativeComplicationSettingsScreen(
                              title: 'Complication settings',
                              value: original,
                              variants: model,
                            ),
                          ),
                        );
                  },
                ),
              ),
            ),
          );
          await tester.tap(find.text('Open'));
          await tester.pumpAndSettle();
          await tester.tap(find.text('Period'));
          await tester.pumpAndSettle();
          await tester.tap(find.text('Monthly'));
          await tester.pumpAndSettle();
          await tester.tap(find.text('Category'));
          await tester.pumpAndSettle();
          await tester.tap(find.text('Running'));
          await tester.pumpAndSettle();
          expect(find.text('Monthly'), findsOneWidget);
          expect(find.text('Running'), findsOneWidget);
          await tester.tap(find.text('SAVE'));
          await tester.pumpAndSettle();
          expect(
            returned,
            model.update({'period': 'month', 'category': 'run'}),
          );
          expect(original, intentComplicationValue('reordered-incumbent'));
          expect(tester.takeException(), isNull);
        },
      );
    }

    testWidgets(
      'Sparse native inventory disables an unavailable dependent field',
      tags: ['widget'],
      (tester) async {
        final candidates = intentChoiceGrid()..removeLast();
        final original = intentComplicationValue('week-walk');
        final model = NativeIntentVariantIndex().bind(
          source: Object(),
          slot: 'slot',
          current: original,
          choices: () => candidates,
        )!;
        await tester.pumpWidget(
          CupertinoApp(
            home: NativeComplicationSettingsScreen(
              title: 'Settings',
              value: original,
              variants: model,
            ),
          ),
        );
        await tester.tap(find.text('Period'));
        await tester.pumpAndSettle();
        await tester.tap(find.text('Monthly'));
        await tester.pumpAndSettle();
        expect(
          tester
              .widget<IosListTile>(find.widgetWithText(IosListTile, 'Category'))
              .onTap,
          isNull,
        );
        expect(find.text('Monthly Walking Distance'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );

    test(
      'AppIntent parameters compare independent UID/order with strict routing',
      tags: ['unit'],
      () {
        final a = NativeIntentIdentity.parse(intentFixture('week-walk'))!;
        final b = NativeIntentIdentity.parse(
          intentFixture('reordered-incumbent'),
        )!;
        expect(a.same(b), isTrue);
        expect(a.appStringParameters, {'period': 'week', 'category': 'walk'});
        expect(
          a.sameAppIntentRouting(
            NativeIntentIdentity.parse(intentFixture('month-run'))!,
          ),
          isTrue,
        );
        for (final other in ['different-routing', 'unknown-metadata']) {
          expect(
            a.sameAppIntentRouting(
              NativeIntentIdentity.parse(intentFixture(other))!,
            ),
            isFalse,
          );
        }
        for (final invalid in ['non-string', 'duplicate-key']) {
          expect(
            NativeIntentIdentity.parse(
              intentFixture(invalid),
            )!.appStringParameters,
            isNull,
          );
        }
      },
    );

    test(
      'Independent fields select only complete native presets and preserve opaque wrapper',
      tags: ['unit'],
      () {
        final source = Object();
        final current = intentComplicationValue('reordered-incumbent');
        final model = NativeIntentVariantIndex().bind(
          source: source,
          slot: 'test-slot',
          current: current,
          choices: intentChoiceGrid,
        )!;
        expect(model.fields, ['category', 'period']);
        expect(model.options('period', model.initial), [
          (value: 'week', label: 'Weekly'),
          (value: 'month', label: 'Monthly'),
        ]);
        expect(model.options('category', model.initial), [
          (value: 'walk', label: 'Walking'),
          (value: 'run', label: 'Running'),
        ]);
        final unchanged = model.update(model.initial);
        expect(unchanged, current);
        expect(
          unchanged['descriptor']['intent'],
          intentFixture('reordered-incumbent'),
        );
        final next = {...model.initial, 'period': 'month', 'category': 'run'};
        final edited = model.update(next);
        expect(edited['descriptor']['intent'], intentFixture('month-run'));
        final outside = jsonDecode(jsonEncode(edited)) as Map<String, dynamic>;
        outside['descriptor']['intent'] = current['descriptor']['intent'];
        expect(outside, current);
        expect(current, intentComplicationValue('reordered-incumbent'));
        expect(
          () => model.update({...next, 'category': 'invented'}),
          throwsFormatException,
        );
        expect(
          () => model.update({...next, 'future': 'ignored'}),
          throwsFormatException,
        );
      },
    );

    test(
      'Sparse inventory restricts dependent choices without inventing combinations',
      tags: ['unit'],
      () {
        final candidates = intentChoiceGrid()
          ..removeWhere(
            (c) =>
                c.value['descriptor']['intent'] == intentFixture('month-run'),
          );
        final model = NativeIntentVariantIndex().bind(
          source: Object(),
          slot: 'test-slot',
          current: intentComplicationValue('week-walk'),
          choices: () => candidates,
        )!;
        final monthly = {...model.initial, 'period': 'month'};
        expect(model.options('category', monthly), [
          (value: 'walk', label: 'Monthly Walking Distance'),
        ]);
        expect(model.accepts({...monthly, 'category': 'run'}), isFalse);
        expect(
          NativeIntentVariantIndex().bind(
            source: Object(),
            slot: 'slot',
            current: intentComplicationValue('week-walk'),
            choices: () => [intentChoiceGrid().first, intentChoiceGrid().last],
          ),
          isNull,
        );
      },
    );

    test(
      'Provider, routing, unknown fields and replacement inventories stay isolated',
      tags: ['unit'],
      () {
        final index = NativeIntentVariantIndex();
        var reads = 0;
        final source = Object();
        final current = intentComplicationValue('week-walk');
        List<NativeComplicationChoice> choices() {
          reads++;
          return intentChoiceGrid();
        }

        expect(
          index.bind(
            source: source,
            slot: 's',
            current: current,
            choices: choices,
          ),
          isNotNull,
        );
        expect(
          index.bind(
            source: source,
            slot: 's',
            current: current,
            choices: choices,
          ),
          isNotNull,
        );
        expect(reads, 1);
        expect(
          index.bind(
            source: source,
            slot: 's',
            current: intentComplicationValue('week-walk', provider: 'other'),
            choices: choices,
          ),
          isNull,
        );
        expect(
          index.bind(
            source: Object(),
            slot: 's',
            current: current,
            choices: () => [],
          ),
          isNull,
        );
        expect(
          index.bind(
            source: source,
            slot: 's',
            current: intentComplicationValue('different-routing'),
            choices: intentChoiceGrid,
          ),
          isNull,
        );
        expect(
          index.bind(
            source: source,
            slot: 's',
            current: intentComplicationValue('unknown-metadata'),
            choices: intentChoiceGrid,
          ),
          isNull,
        );
      },
    );
  });
}
