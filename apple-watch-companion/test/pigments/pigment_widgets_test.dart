import 'dart:async';
import 'dart:convert';
import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart' show Slider;
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/controllers/native_face_controller.dart';
import 'package:apple_watch_companion/controllers/native_pigment_sync_controller.dart';
import 'package:apple_watch_companion/models/native_pigment_preferences.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_creation_screen.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_editor_screen.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_pigment_header.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_pigment_section.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_preview.dart';
import 'package:apple_watch_companion/services/native_face_gallery.dart';
import 'package:apple_watch_companion/services/native_pigment_favorites.dart';
import 'package:apple_watch_companion/services/native_pigment_layout.dart';
import 'package:apple_watch_companion/services/native_watch_face_archive.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import '../support/bridge_fixtures.dart';
import '../support/channel_mocks.dart';
import '../support/fake_watch_face_api.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('NativeFacePigmentPicker', () {
    testWidgets(
      'Native color modal covers the tab navigator and Cancel returns without writing',
      tags: ['widget', 'assets'],
      (tester) async {
        final profiles = await tester.runAsync(NativeFaceGallery.load);
        final section = profiles!
            .firstWhere((p) => p.family == 'type:california')
            .pigmentSection('color')!;
        var writes = 0;
        final favorites = NativePigmentFavorites(
          persist: (_) async {
            writes++;
          },
        );
        final semantics = tester.ensureSemantics();
        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoTabScaffold(
              tabBar: CupertinoTabBar(
                items: const [
                  BottomNavigationBarItem(
                    icon: Icon(CupertinoIcons.clock),
                    label: 'My Watch',
                  ),
                  BottomNavigationBarItem(
                    icon: Icon(CupertinoIcons.square_grid_2x2),
                    label: 'Face Gallery',
                  ),
                ],
              ),
              tabBuilder: (_, _) => CupertinoTabView(
                builder: (_) => CupertinoPageScaffold(
                  child: NativeFacePigmentSectionView(
                    section: section,
                    title: 'COLOR',
                    selected: 'standard.orange',
                    label: (s) => s,
                    favorites: favorites,
                    canCommit: () => true,
                    onSelected: (_) {},
                  ),
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();
        final position = tester
            .state<ScrollableState>(find.byType(Scrollable).first)
            .position;
        position.jumpTo(position.maxScrollExtent);
        await tester.pumpAndSettle();
        await tester.tap(find.bySemanticsLabel('Add Colors'));
        await tester.pumpAndSettle();
        expect(find.byType(NativeFacePigmentPicker), findsOneWidget);
        expect(find.byType(CupertinoTabBar), findsNothing);
        await tester.tap(find.text('Cancel'));
        await tester.pumpAndSettle();
        expect(find.byType(NativeFacePigmentPicker), findsNothing);
        expect(find.byType(CupertinoTabBar), findsOneWidget);
        expect(writes, 0);
        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox());
        semantics.dispose();
        favorites.dispose();
      },
    );

    testWidgets(
      'Production Done submits a pair-scoped delta; readback removes the waiting message',
      tags: ['widget', 'assets'],
      (tester) async {
        final profiles = await tester.runAsync(NativeFaceGallery.load);
        final section = profiles!
            .firstWhere((p) => p.family == 'type:california')
            .pigmentSection('color')!;
        const pair = '10000000-0000-0000-0000-000000000001';
        const epoch = '20000000-0000-0000-0000-000000000001';
        var now = 1791253000000;
        NativePigmentPreferences observed(List<String> names, double source) =>
            NativePigmentPreferences.fromBridge({
              'connected': true,
              'bridgeAvailable': true,
              'faceCollectionPair': pair,
              'faceCollectionEpoch': epoch,
              'pigmentPreferencePair': pair,
              'pigmentPreferenceEpoch': epoch,
              'pigmentPreferenceNames': names,
              'pigmentPreferenceSourceTimestamp': source,
              'pigmentPreferenceObservedAt': now,
              'observedAt': now,
            });
        final changes = <Map<String, bool>>[];
        final sync = NativePigmentSyncController(
          persist: (_) async {},
          now: () => now,
          send: (delta, {required baseline}) async {
            expect(baseline.pair, pair);
            changes.add(delta);
            return (
              status: 'QUEUED',
              requestId: '30000000-0000-0000-0000-000000000001',
            );
          },
        );
        sync.observe(
          pair,
          observed(['standard.orange', 'zeus.unknown'], 812945799.0),
        );
        final favorites = NativePigmentFavorites.synchronized(sync);
        final semantics = tester.ensureSemantics();
        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: NativeFacePigmentSectionView(
                section: section,
                title: 'COLOR',
                selected: 'standard.orange',
                label: (token) => token,
                favorites: favorites,
                canCommit: () => true,
                onSelected: (_) {},
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();
        final scroll = tester.state<ScrollableState>(
          find.byType(Scrollable).first,
        );
        scroll.position.jumpTo(scroll.position.maxScrollExtent);
        await tester.pumpAndSettle();
        await tester.tap(find.bySemanticsLabel('Add Colors'));
        await tester.pumpAndSettle();
        final token = section.choices.entries
            .firstWhere(
              (e) => e.value.addable && e.value.name != 'standard.orange',
            )
            .key;
        await tester.scrollUntilVisible(
          find.bySemanticsLabel(token),
          100,
          scrollable: find
              .byWidgetPredicate(
                (w) => w is Scrollable && w.axisDirection == AxisDirection.down,
              )
              .last,
        );
        await tester.tap(find.bySemanticsLabel(token));
        await tester.pumpAndSettle();
        await tester.tap(find.text('Done'));
        await tester.pumpAndSettle();
        expect(changes, [
          {section.choices[token]!.name: true},
        ]);
        expect(
          find.text('Sending colors to your Apple Watch.'),
          findsOneWidget,
        );
        sync.operation({
          'epoch': epoch,
          'requestId': '30000000-0000-0000-0000-000000000001',
          'status': 'APP_ACK_RECEIVED',
        });
        await tester.pumpAndSettle();
        expect(find.text('Sending colors to your Apple Watch.'), findsNothing);
        expect(find.text('Colors sent to your Apple Watch.'), findsOneWidget);
        now++;
        sync.observe(
          pair,
          observed(['standard.orange', 'zeus.unknown'], 812945800.0),
        );
        await tester.pumpAndSettle();
        expect(
          find.text('Your Apple Watch reported different colors.'),
          findsOneWidget,
        );
        await tester.tap(find.text('Retry Color Sync'));
        await tester.pumpAndSettle();
        expect(changes, hasLength(2));
        now++;
        sync.observe(
          pair,
          observed([
            'standard.orange',
            'zeus.unknown',
            section.choices[token]!.name,
          ], 812945801.0),
        );
        await tester.pumpAndSettle();
        expect(find.text('Sending colors to your Apple Watch.'), findsNothing);
        expect(changes, hasLength(2));
        await tester.pumpWidget(const SizedBox());
        favorites.dispose();
        sync.dispose();
        semantics.dispose();
      },
    );

    testWidgets(
      'A color modal opened for one pair cannot save into another',
      tags: ['widget', 'assets'],
      (tester) async {
        final profiles = await tester.runAsync(NativeFaceGallery.load);
        final section = profiles!
            .firstWhere((p) => p.family == 'type:california')
            .pigmentSection('color')!;
        var writes = 0;
        final sync = NativePigmentSyncController(
          persist: (_) async {
            writes++;
          },
          send: (_, {required baseline}) async => (
            status: 'QUEUED',
            requestId: '30000000-0000-0000-0000-000000000001',
          ),
        );
        sync.observe(
          '10000000-0000-0000-0000-000000000001',
          const NativePigmentPreferences.unknown(),
        );
        final favorites = NativePigmentFavorites.synchronized(sync);
        final semantics = tester.ensureSemantics();
        await tester.pumpWidget(
          CupertinoApp(
            home: NativeFacePigmentPicker(
              section: section,
              favorites: favorites,
              label: (token) => token,
              canCommit: () => true,
            ),
          ),
        );
        await tester.pumpAndSettle();
        final token = section.choices.entries
            .firstWhere((e) => e.value.addable && e.value.automatic)
            .key;
        await tester.tap(find.bySemanticsLabel(token));
        await tester.pumpAndSettle();
        sync.observe(
          '10000000-0000-0000-0000-000000000002',
          const NativePigmentPreferences.unknown(),
        );
        await tester.tap(find.text('Done'));
        await tester.pumpAndSettle();
        expect(writes, 0);
        expect(find.byType(NativeFacePigmentPicker), findsOneWidget);
        await tester.pumpWidget(const SizedBox());
        favorites.dispose();
        sync.dispose();
        semantics.dispose();
      },
    );

    testWidgets(
      'Add Colors stages multiple checks; cancel and no-op Done never edit; commit chooses native last color',
      tags: ['widget', 'assets'],
      (tester) async {
        final profiles = await tester.runAsync(NativeFaceGallery.load);
        final section = profiles!
            .firstWhere((p) => p.family == 'type:california')
            .pigmentSection('color')!;
        final calls = <String>[], writes = <String>[];
        final favorites = NativePigmentFavorites(
          persist: (value) async => writes.add(value),
        );
        final selected = ValueNotifier('standard.orange:0.25');
        var active = true;
        final semantics = tester.ensureSemantics();
        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: Center(
                child: SizedBox(
                  width: 280,
                  child: MediaQuery(
                    data: const MediaQueryData(
                      textScaler: TextScaler.linear(2.4),
                    ),
                    child: ValueListenableBuilder(
                      valueListenable: selected,
                      builder: (_, token, _) => NativeFacePigmentSectionView(
                        section: section,
                        title: 'COLOR',
                        selected: token,
                        label: (token) => token,
                        favorites: favorites,
                        canCommit: () => active,
                        onSelected: (token) {
                          calls.add(token);
                          selected.value = token;
                        },
                      ),
                    ),
                  ),
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();
        Future<void> open() async {
          final state = tester.state<ScrollableState>(
            find.byType(Scrollable).first,
          );
          state.position.jumpTo(state.position.maxScrollExtent);
          await tester.pumpAndSettle();
          await tester.tap(find.bySemanticsLabel('Add Colors'));
          await tester.pumpAndSettle();
        }

        final added = section.choices.entries.firstWhere(
          (e) => e.value.addable && !e.value.automatic,
        );
        final removed = section.choices.entries.firstWhere(
          (e) => e.value.addable && e.value.automatic,
        );
        Future<void> toggle(String token) async {
          await tester.scrollUntilVisible(
            find.bySemanticsLabel(token),
            100,
            scrollable: find
                .byWidgetPredicate(
                  (w) =>
                      w is Scrollable && w.axisDirection == AxisDirection.down,
                )
                .last,
          );
          await tester.tap(find.bySemanticsLabel(token));
          await tester.pumpAndSettle();
        }

        await open();
        await toggle(added.key);
        expect(writes, isEmpty);
        expect(calls, isEmpty);
        await tester.tap(find.text('Cancel'));
        await tester.pumpAndSettle();
        expect(favorites.isVisible(added.value), isFalse);
        await open();
        await tester.tap(find.text('Done'));
        await tester.pumpAndSettle();
        expect(writes, isEmpty);
        expect(calls, isEmpty);
        await open();
        await toggle(removed.key);
        await toggle(removed.key);
        await tester.tap(find.text('Done'));
        await tester.pumpAndSettle();
        expect(writes, isEmpty);
        await open();
        await toggle(removed.key);
        await toggle(added.key);
        await tester.tap(find.text('Done'));
        await tester.pumpAndSettle();
        expect(writes, hasLength(1));
        expect(favorites.isVisible(added.value), isTrue);
        expect(favorites.isVisible(removed.value), isFalse);
        expect(calls, [favorites.visibleOptions(section).last]);
        await open();
        await toggle(added.key);
        active = false;
        await tester.tap(find.text('Done'));
        await tester.pumpAndSettle();
        expect(writes, hasLength(1));
        expect(find.byType(NativeFacePigmentPicker), findsOneWidget);
        await tester.tap(find.text('Cancel'));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox());
        favorites.dispose();
        selected.dispose();
        semantics.dispose();
      },
    );

    testWidgets(
      'failed Done keeps checked choices for retry; cancellation writes nothing',
      tags: ['widget', 'assets'],
      (tester) async {
        final profiles = await tester.runAsync(NativeFaceGallery.load);
        final section = profiles!
            .firstWhere((p) => p.family == 'type:california')
            .pigmentSection('color')!;
        var fail = true, writes = 0;
        final store = NativePigmentFavorites(
          persist: (_) async {
            writes++;
            if (fail) throw StateError('offline storage');
          },
        );
        final token = section.choices.entries
            .firstWhere((e) => e.value.addable && e.value.automatic)
            .key;
        final semantics = tester.ensureSemantics();
        await tester.pumpWidget(
          CupertinoApp(
            home: NativeFacePigmentPicker(
              section: section,
              favorites: store,
              label: (token) => token,
              canCommit: () => true,
            ),
          ),
        );
        await tester.pumpAndSettle();
        expect(
          find.byType(NativeFacePigmentSwatch).evaluate().length,
          lessThan(70),
        );
        await tester.tap(find.bySemanticsLabel(token));
        await tester.pumpAndSettle();
        await tester.tap(find.text('Done'));
        await tester.pumpAndSettle();
        expect(find.text('Could not save colors. Try again.'), findsOneWidget);
        expect(store.isVisible(section.choices[token]!), isTrue);
        fail = false;
        await tester.tap(find.text('Done'));
        await tester.pumpAndSettle();
        expect(writes, 2);
        expect(store.isVisible(section.choices[token]!), isFalse);
        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox());
        store.dispose();
        semantics.dispose();
      },
    );
  });

  group('NativeFacePigmentHeader and strip geometry', () {
    testWidgets(
      'Native header caps accessibility text without overflowing narrow screens',
      tags: ['widget', 'assets'],
      (tester) async {
        final profiles = await tester.runAsync(NativeFaceGallery.load);
        final row = profiles!
            .firstWhere((p) => p.family == 'type:activity analog rich')
            .pigmentSection('color')!
            .layout
            .row!;
        await tester.pumpWidget(
          CupertinoApp(
            theme: const CupertinoThemeData(brightness: Brightness.dark),
            builder: (context, child) => MediaQuery(
              data: MediaQuery.of(
                context,
              ).copyWith(textScaler: const TextScaler.linear(3)),
              child: child!,
            ),
            home: CupertinoPageScaffold(
              child: Center(
                child: SizedBox(
                  width: 200,
                  child: NativeFacePigmentHeader(
                    layout: row,
                    title: 'Color',
                    subtitle: 'A long localized selected color name',
                    expanded: false,
                  ),
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();
        final title = tester.widget<Text>(find.text('Color'));
        expect(title.textScaler!.scale(17), 33);
        final subtitle = tester.widget<Text>(
          find.text('A long localized selected color name'),
        );
        expect(title.style!.color!.toARGB32(), 0xffffffff);
        expect(subtitle.style!.color!.toARGB32(), 0x99ebebf5);
        expect(subtitle.overflow, TextOverflow.ellipsis);
        expect(subtitle.maxLines, 1);
        expect(tester.takeException(), isNull);
      },
    );

    test(
      'Native slider classification survives a view denying shade editing',
      tags: ['unit', 'assets'],
      () async {
        final profiles = await NativeFaceGallery.load();
        for (final family in [
          'bundle:com.apple.NTKCrosswindFaceBundle',
          'bundle:com.apple.NTKGladiusFaceBundle',
        ]) {
          final section = profiles
              .firstWhere((p) => p.family == family)
              .pigmentSection('color')!;
          expect(section.editable, contains('standard.red'));
          expect(section.options['standard.red']!.supportsShade, isFalse);
        }
      },
    );

    for (final pixels in [750.0, 1080.0]) {
      testWidgets(
        'Original row/header and centered initial selection at $pixels',
        tags: ['widget', 'assets'],
        (tester) async {
          tester.view.physicalSize = const Size(393, 900);
          tester.view.devicePixelRatio = 1;
          tester.view.display.size = Size(pixels, 2000);
          addTearDown(tester.view.resetPhysicalSize);
          addTearDown(tester.view.resetDevicePixelRatio);
          addTearDown(tester.view.display.resetSize);
          final profiles = await tester.runAsync(NativeFaceGallery.load);
          final section = profiles!
              .firstWhere((p) => p.family == 'type:activity analog rich')
              .pigmentSection('color')!;
          final favorites = NativePigmentFavorites(
            persist: (_) async => fail('Layout must not write'),
          );
          final visible = favorites.visibleOptions(section);
          expect(visible.length, greaterThan(12));
          final selected = ValueNotifier(visible[8]);
          await tester.pumpWidget(
            CupertinoApp(
              home: CupertinoPageScaffold(
                child: ValueListenableBuilder(
                  valueListenable: selected,
                  builder: (_, token, _) => NativeFacePigmentSectionView(
                    section: section,
                    title: 'Color',
                    selected: token,
                    label: (s) => s == token ? 'Multicolor' : s,
                    favorites: favorites,
                    onSelected: (_) {},
                  ),
                ),
              ),
            ),
          );
          await tester.pumpAndSettle();
          final list = tester.getRect(find.byType(ListView));
          final diameter = pixels > 750 ? 127 / 3 : 36.0;
          expect(list.height, closeTo(diameter + 46, 1e-8));
          final active = find.descendant(
            of: find.byType(ListView),
            matching: find.byWidgetPredicate(
              (w) =>
                  w is NativeFacePigmentSwatch &&
                  w.pigment == section.options[selected.value],
            ),
          );
          expect(
            tester.getRect(active).center.dx,
            closeTo(list.center.dx, 1e-8),
          );
          expect(tester.getRect(active).top - list.top, closeTo(23, 1e-8));
          final header = tester.getRect(find.byType(NativeFacePigmentHeader));
          final title = tester.getRect(find.text('Color'));
          final subtitle = tester.getRect(find.text('Multicolor'));
          expect(title.left, pixels > 750 ? 36 : 32);
          expect(subtitle.right, pixels > 750 ? 357 : 361);
          expect(title.top, closeTo(subtitle.top, 1e-8));
          expect(title.top - header.top, closeTo(6, 1e-8));
          expect(subtitle.bottom, lessThanOrEqualTo(list.top));
          expect(find.text('MULTICOLOR'), findsNothing);
          // The native collection considers a partly visible item visible.
          final position = tester
              .state<ScrollableState>(find.byType(Scrollable).first)
              .position;
          final partly = visible[9];
          final inset =
              section.layout.row!.horizontalInset(pixels > 750) -
              section.layout.strip!.outlinePadding(pixels > 750) / 2;
          position.jumpTo(inset + 9 * (diameter + 20) + diameter / 2);
          await tester.pumpAndSettle();
          final offset = position.pixels;
          selected.value = partly;
          await tester.pumpAndSettle();
          expect(position.pixels, offset);
          expect(tester.takeException(), isNull);
          await tester.pumpWidget(const SizedBox());
          selected.dispose();
          favorites.dispose();
        },
      );
    }

    testWidgets(
      'Native strip pitch, rectangular actions and selected fixed color reveal',
      tags: ['widget', 'assets'],
      (tester) async {
        tester.view.physicalSize = const Size(393, 900);
        tester.view.devicePixelRatio = 1;
        tester.view.display.size = const Size(1080, 2000);
        addTearDown(tester.view.resetPhysicalSize);
        addTearDown(tester.view.resetDevicePixelRatio);
        addTearDown(tester.view.display.resetSize);
        final profiles = await tester.runAsync(NativeFaceGallery.load);
        final section = profiles!
            .firstWhere((p) => p.family == 'type:activity analog rich')
            .pigmentSection('color')!;
        final strip = section.layout.strip!;
        expect(
          strip.cellWidth(127 / 3, true),
          closeTo(55.66666666666667, 1e-9),
        );
        expect(strip.cellSpacing(true), closeTo(6.666666666666668, 1e-9));
        expect(strip.cellWidth(36, false), 49);
        expect(strip.cellSpacing(false), 7);
        expect(strip.dividerCellWidth(true), closeTo(16.333333333333332, 1e-9));
        var writes = 0;
        final favorites = NativePigmentFavorites(
          persist: (_) async {
            writes++;
          },
        );
        final visible = favorites.visibleOptions(section);
        final fixed = visible
            .where((t) => !section.editable.contains(t))
            .toList();
        expect(fixed, isNotEmpty);
        expect(visible, [
          ...visible.where(section.editable.contains),
          ...fixed,
        ]);
        final selected = ValueNotifier(visible.first);
        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: ValueListenableBuilder(
                valueListenable: selected,
                builder: (_, token, _) => NativeFacePigmentSectionView(
                  section: section,
                  title: 'COLOR',
                  selected: token,
                  label: (s) => s,
                  favorites: favorites,
                  onSelected: (_) {},
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();
        final swatches = find.descendant(
          of: find.byType(ListView),
          matching: find.byType(NativeFacePigmentSwatch),
        );
        expect(
          tester.getTopLeft(swatches.at(1)).dx -
              tester.getTopLeft(swatches.first).dx,
          closeTo(127 / 3 + 20, 1e-8),
        );
        selected.value = fixed.last;
        await tester.pumpAndSettle();
        final active = find.byWidgetPredicate(
          (w) =>
              w is NativeFacePigmentSwatch &&
              w.pigment == section.options[fixed.last],
        );
        expect(active, findsOneWidget);
        final list = tester.getRect(find.byType(ListView));
        final selectedRect = tester.getRect(active);
        expect(selectedRect.left, greaterThanOrEqualTo(list.left));
        expect(selectedRect.right, lessThanOrEqualTo(list.right));
        final position = tester
            .state<ScrollableState>(find.byType(Scrollable).first)
            .position;
        position.jumpTo(position.maxScrollExtent);
        await tester.pumpAndSettle();
        final plus = find.byWidgetPredicate(
          (w) =>
              w is Image &&
              w.image is ExactAssetImage &&
              (w.image as ExactAssetImage).assetName == strip.plusImage,
        );
        expect(plus, findsOneWidget);
        expect(tester.getSize(plus), Size(strip.plusWidth, strip.plusHeight));
        expect(tester.widget<Image>(plus).color, isNull);
        expect(find.byIcon(CupertinoIcons.add_circled), findsNothing);
        expect(writes, 0);
        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox());
        selected.dispose();
        favorites.dispose();
      },
    );
  });

  group('NativePigmentLayout', () {
    test(
      'Color row metadata is strict and older versions stay compatible',
      tags: ['unit', 'assets'],
      () async {
        final profiles = await NativeFaceGallery.load();
        final row = profiles
            .firstWhere((p) => p.family == 'type:activity analog rich')
            .pigmentSection('color')!
            .layout
            .row!;
        expect(row.height(36), 82);
        expect(row.height(127 / 3), closeTo(265 / 3, 1e-8));
        expect(row.horizontalInset(false), 16);
        expect(row.horizontalInset(true), 20);
        final valid = {
          'swatchVerticalInset': 23,
          'compactHorizontalInset': 16,
          'expandedHorizontalInset': 20,
          'headerTopInset': 6,
          'headerLabelGap': 16,
          'headerFontSize': 17,
          'headerMaxFontSize': 33,
          'headerLineHeight': 20.287109375,
        };
        for (final bad in [
          {'headerFontSize': true},
          {'headerLineHeight': double.nan},
          {'swatchVerticalInset': -1},
          {'expandedHorizontalInset': 15},
          {'headerMaxFontSize': 16},
          {'headerLineHeight': 16},
          {'unknown': 1},
        ]) {
          expect(
            () => NativePigmentRowLayout.fromJson({...valid, ...bad}),
            throwsFormatException,
          );
        }
        expect(NativePigmentLayout.fromJson(null).row, isNull);
        expect(
          NativePigmentLayout.fromJson({
            'version': 1,
            'compactDiameter': 36,
            'expandedDiameter': 127 / 3,
            'expandedAbovePhysicalPixels': 750,
          }).row,
          isNull,
        );
      },
    );

    test(
      'Picker metadata is strict and independent of small-circle sizes',
      tags: ['unit', 'assets'],
      () async {
        final profiles = await NativeFaceGallery.load();
        final layout = profiles
            .firstWhere((p) => p.family == 'type:activity analog rich')
            .pigmentSection('color')!
            .layout;
        expect(layout.picker.diameter, 42);
        expect(layout.pickerHorizontalInset(750), 16);
        expect(layout.pickerHorizontalInset(751), 20);
        expect(layout.picker.headerFontSize, 17);
        expect(layout.picker.headerMaxFontSize, 33);
        for (final bad in [
          {'diameter': true},
          {'headerGap': double.nan},
          {'topInset': -1},
          {'headerMaxFontSize': 16},
          {'expandedHorizontalInset': 15},
          {'unknown': 12},
        ]) {
          expect(
            () => NativePigmentPickerLayout.fromJson({
              'diameter': 42,
              'compactHorizontalInset': 16,
              'expandedHorizontalInset': 20,
              'topInset': 15,
              'headerGap': 12,
              'sectionSpacing': 25,
              'itemSpacing': 12,
              'headerFontSize': 17,
              'headerMaxFontSize': 33,
              ...bad,
            }),
            throwsFormatException,
          );
        }
      },
    );

    for (final pixels in [750.0, 1080.0]) {
      for (final scale in [1.0, 3.0]) {
        testWidgets(
          'Native Add Colors spacing, trailing inset and text cap at $pixels / $scale',
          tags: ['widget', 'assets'],
          (tester) async {
            tester.view.physicalSize = const Size(393, 900);
            tester.view.devicePixelRatio = 1;
            tester.view.display.size = Size(pixels, 2000);
            addTearDown(tester.view.resetPhysicalSize);
            addTearDown(tester.view.resetDevicePixelRatio);
            addTearDown(tester.view.display.resetSize);
            final profiles = await tester.runAsync(NativeFaceGallery.load);
            final section = profiles!
                .firstWhere((p) => p.family == 'type:activity analog rich')
                .pigmentSection('color')!;
            var writes = 0;
            final favorites = NativePigmentFavorites(
              persist: (_) async {
                writes++;
              },
            );
            await tester.pumpWidget(
              CupertinoApp(
                builder: (context, child) => MediaQuery(
                  data: MediaQuery.of(
                    context,
                  ).copyWith(textScaler: TextScaler.linear(scale)),
                  child: child!,
                ),
                home: NativeFacePigmentPicker(
                  section: section,
                  favorites: favorites,
                  label: (s) => s,
                  canCommit: () => true,
                ),
              ),
            );
            await tester.pumpAndSettle();
            final swatches = find.byType(NativeFacePigmentSwatch);
            final inset = pixels > 750 ? 20.0 : 16.0;
            expect(tester.getSize(swatches.first), const Size(42, 42));
            expect(tester.getTopLeft(swatches.first).dx, inset);
            expect(
              tester.getTopLeft(swatches.at(1)).dx -
                  tester.getTopLeft(swatches.first).dx,
              54,
            );
            final title = tester.widget<Text>(find.text('Fall 2025'));
            expect(title.style!.fontSize, 17);
            expect(title.textScaler!.scale(17), scale == 1 ? 17 : 33);
            final horizontal = find
                .byWidgetPredicate(
                  (w) =>
                      w is Scrollable && w.axisDirection == AxisDirection.right,
                )
                .first;
            final position = tester.state<ScrollableState>(horizontal).position;
            position.jumpTo(position.maxScrollExtent);
            await tester.pumpAndSettle();
            final firstRow = find.descendant(
              of: find.byType(ListView).first,
              matching: find.byType(NativeFacePigmentSwatch),
            );
            expect(tester.getBottomRight(firstRow.last).dx, 393 - inset);
            expect(writes, 0);
            expect(tester.takeException(), isNull);
            await tester.pumpWidget(const SizedBox());
            favorites.dispose();
          },
        );
      }
    }

    test(
      'Native screen classification keeps the equality boundary compact',
      tags: ['unit'],
      () {
        final layout = NativePigmentLayout.fromJson({
          'version': 1,
          'compactDiameter': 36,
          'expandedDiameter': 127 / 3,
          'expandedAbovePhysicalPixels': 750,
        });
        expect(layout.diameter(749), 36);
        expect(layout.diameter(750), 36);
        expect(layout.diameter(751), 127 / 3);
        expect(NativePigmentLayout.fromJson(null).diameter(1080), 42);
      },
    );

    test(
      'Malformed geometry cannot introduce unsupported sizes',
      tags: ['unit'],
      () {
        final valid = {
          'sectionHorizontalInset': 16,
          'version': 1,
          'compactDiameter': 36,
          'expandedDiameter': 127 / 3,
          'expandedAbovePhysicalPixels': 750,
        };
        for (final invalid in [
          {...valid, 'version': 1.0},
          {...valid, 'compactDiameter': double.nan},
          {...valid, 'expandedDiameter': 35},
          {...valid, 'expandedDiameter': 97},
          {...valid, 'expandedAbovePhysicalPixels': 0},
          {...valid, 'guessed': 42},
        ]) {
          expect(
            () => NativePigmentLayout.fromJson(invalid),
            throwsFormatException,
          );
        }
      },
    );

    for (final pixels in [750.0, 1080.0]) {
      testWidgets(
        'Both shade samples use native geometry on a $pixels-pixel display',
        tags: ['widget', 'assets'],
        (tester) async {
          tester.view.display.size = Size(pixels, 2000);
          addTearDown(tester.view.display.resetSize);
          final profiles = await tester.runAsync(NativeFaceGallery.load);
          final section = profiles!
              .singleWhere((p) => p.family == 'type:activity analog rich')
              .pigmentSection('color')!;
          await tester.pumpWidget(
            CupertinoApp(
              home: CupertinoPageScaffold(
                child: Center(
                  child: SizedBox(
                    width: 220,
                    child: NativeFacePigmentSectionView(
                      section: section,
                      title: 'COLOR',
                      selected: 'standard.red:0.25',
                      label: (s) => s,
                      onSelected: (_) {},
                    ),
                  ),
                ),
              ),
            ),
          );
          await tester.pumpAndSettle();
          final diameter = pixels > 750 ? 127 / 3 : 36.0;
          final swatches = tester.widgetList<NativeFacePigmentSwatch>(
            find.byType(NativeFacePigmentSwatch),
          );
          expect(swatches, isNotEmpty);
          expect(swatches.every((w) => w.diameter == diameter), isTrue);
          expect(swatches.where((w) => w.percent == 25), hasLength(2));
          expect(tester.takeException(), isNull);
        },
      );
    }
  });

  group('NativeFacePigmentSectionView', () {
    testWidgets(
      'Native colors are lazy, selected shades visible, drag commits once and disabled controls reject changes',
      tags: ['widget', 'assets'],
      (tester) async {
        final profiles = await tester.runAsync(NativeFaceGallery.load);
        final profile = profiles!.singleWhere(
          (p) => p.family == 'type:california',
        );
        final section = profile.pigmentSection('color')!;
        final selected = ValueNotifier('standard.orange:0.25');
        final enabled = ValueNotifier(true);
        final calls = <String>[];
        final previews = <String>[];
        final semantics = tester.ensureSemantics();
        await tester.pumpWidget(
          CupertinoApp(
            home: ValueListenableBuilder(
              valueListenable: selected,
              builder: (_, token, _) => ValueListenableBuilder(
                valueListenable: enabled,
                builder: (_, active, _) => CupertinoPageScaffold(
                  child: Center(
                    child: SizedBox(
                      width: 220,
                      child: MediaQuery(
                        data: const MediaQueryData(
                          textScaler: TextScaler.linear(2.4),
                        ),
                        child: NativeFacePigmentSectionView(
                          section: section,
                          title: 'COLOR',
                          selected: token,
                          label: (token) =>
                              profile.valueTitle('color', token, 'en') ?? token,
                          onSelected: active
                              ? (value) {
                                  calls.add(value);
                                  selected.value = value;
                                }
                              : null,
                          onPreviewSelected: previews.add,
                        ),
                      ),
                    ),
                  ),
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();
        expect(find.bySemanticsLabel('COLOR: ORANGE'), findsOneWidget);
        expect(
          find.byType(NativeFacePigmentSwatch).evaluate().length,
          lessThan(15),
        );
        expect(tester.widget<Slider>(find.byType(Slider)).value, 25);
        final selectedSwatch = tester
            .widgetList<NativeFacePigmentSwatch>(
              find.descendant(
                of: find.byType(ListView),
                matching: find.byType(NativeFacePigmentSwatch),
              ),
            )
            .singleWhere((swatch) => swatch.percent != null);
        expect(selectedSwatch.percent, 25);
        final selectedImage = tester.widget<Image>(
          find.descendant(
            of: find.byWidget(selectedSwatch),
            matching: find.byType(Image),
          ),
        );
        expect(selectedImage.color, selectedSwatch.pigment.colorAt(25));
        expect(selectedImage.colorBlendMode, BlendMode.srcIn);
        final slider = tester.widget<Slider>(find.byType(Slider));
        slider.onChanged!(70);
        await tester.pump();
        expect(calls, isEmpty);
        expect(previews, ['standard.orange:0.70']);
        expect(tester.widget<Slider>(find.byType(Slider)).value, 70);
        expect(
          tester
              .widgetList<NativeFacePigmentSwatch>(
                find.byType(NativeFacePigmentSwatch),
              )
              .where((swatch) => swatch.percent == 70),
          hasLength(1),
        );
        tester.widget<Slider>(find.byType(Slider)).onChangeEnd!(70);
        await tester.pumpAndSettle();
        expect(calls, ['standard.orange:0.70']);
        expect(tester.widget<Slider>(find.byType(Slider)).value, 70);
        expect(
          tester
              .widgetList<NativeFacePigmentSwatch>(
                find.byType(NativeFacePigmentSwatch),
              )
              .where((swatch) => swatch.percent == 70),
          hasLength(2),
        );
        tester.widget<Slider>(find.byType(Slider)).onChanged!(90);
        enabled.value = false;
        await tester.pumpAndSettle();
        expect(tester.widget<Slider>(find.byType(Slider)).value, 70);
        expect(tester.widget<Slider>(find.byType(Slider)).onChanged, isNull);
        expect(tester.widget<Slider>(find.byType(Slider)).onChangeEnd, isNull);
        expect(calls, ['standard.orange:0.70']);
        expect(tester.takeException(), isNull);
        selected.value = 'standard.orange';
        await tester.pumpAndSettle();
        final defaultSwatch = tester
            .widgetList<NativeFacePigmentSwatch>(
              find.descendant(
                of: find.byType(ListView),
                matching: find.byType(NativeFacePigmentSwatch),
              ),
            )
            .singleWhere((swatch) => swatch.percent != null);
        expect(defaultSwatch.percent, 50);
        expect(
          tester
              .widget<Image>(
                find.descendant(
                  of: find.byWidget(defaultSwatch),
                  matching: find.byType(Image),
                ),
              )
              .color,
          isNull,
        );
        expect(calls, ['standard.orange:0.70']);
        await tester.pumpWidget(const SizedBox());
        selected.dispose();
        enabled.dispose();
        semantics.dispose();
      },
    );
  });

  group('NativeFaceEditorScreen and CreationScreen pigment integration', () {
    for (final creation in [false, true]) {
      testWidgets(
        '${creation ? "Creation waits for Add" : "Installed editor automatically saves and serializes"} exact native shades',
        tags: ['widget', 'assets'],
        (tester) async {
          await tester.binding.setSurfaceSize(const Size(800, 1800));
          addTearDown(() => tester.binding.setSurfaceSize(null));
          final profiles = await tester.runAsync(NativeFaceGallery.load);
          final profile = profiles!.singleWhere(
            (p) => p.family == 'type:california',
          );
          SharedPreferences.setMockInitialValues({});
          final events = StreamController<dynamic>();
          final bridge = WatchBridgeService(events: events.stream);
          final provider = WatchProvider(
            storage: SettingsStorage(await SharedPreferences.getInstance()),
            bridge: bridge,
            apiService: NoNetworkWatchFaceApi(),
            ownsApiService: true,
          );
          final calls = <MethodCall>[];
          mockBridgeChannel((call) async {
            calls.add(call);
            return {
              'status': 'QUEUED',
              'requestId': kTestFace2,
              'faceId': kTestFace1,
            };
          });
          final config =
              jsonDecode(profile.configurationJson) as Map<String, dynamic>;
          config['complications'] = {
            'center': {
              'descriptor': 'opaque',
              'intent': {'keep': 'native'},
            },
          };
          final json = jsonEncode(config);
          final report = {
            ...nativeFaceReport(
              DateTime.now().millisecondsSinceEpoch,
              order: [kTestFace1],
              json: json,
            ),
            'faceCollectionFaces': [
              {
                'id': kTestFace1,
                'bundle': '',
                'configurationBytes': utf8.encode(json).length,
                'configuration': Uint8List.fromList(utf8.encode(json)),
                'archiveAvailable': true,
              },
            ],
          };
          events.add({'type': 'connection', 'data': report});
          await tester.pump();
          if (!creation) {
            final previous = provider.nativeFaces.select(kTestFace1);
            await tester.pump();
            events.add({
              'type': 'connection',
              'data': {
                ...report,
                'faceCollectionObservedAt':
                    (report['faceCollectionObservedAt'] as int) + 1,
              },
            });
            await tester.pump();
            expect(await previous, isTrue);
            expect(provider.nativeFaces.result, NativeFaceResult.applied);
            calls.clear();
          }
          final semantics = tester.ensureSemantics();
          try {
            await tester.pumpWidget(
              ChangeNotifierProvider.value(
                value: provider,
                child: CupertinoApp(
                  home: creation
                      ? NativeFaceCreationScreen(
                          template: profile,
                          pair: kTestPair,
                          epoch: kTestEpoch,
                        )
                      : NativeFaceEditorScreen(
                          face: provider.nativeFaces.collection.faces.first,
                          pair: kTestPair,
                          epoch: kTestEpoch,
                        ),
                ),
              ),
            );
            await tester.pumpAndSettle();
            await tester.scrollUntilVisible(
              find.byType(NativeFacePigmentSectionView),
              140,
              scrollable: find
                  .byWidgetPredicate(
                    (w) =>
                        w is Scrollable &&
                        w.axisDirection == AxisDirection.down,
                  )
                  .first,
            );
            final options = profile
                .pigmentSection('color')!
                .options
                .keys
                .toList();
            final scroll = tester.state<ScrollableState>(
              find.descendant(
                of: find.byType(NativeFacePigmentSectionView),
                matching: find.byType(Scrollable),
              ),
            );
            scroll.position.jumpTo(
              (options.indexOf('standard.orange') * 64.0).clamp(
                0,
                scroll.position.maxScrollExtent,
              ),
            );
            await tester.pumpAndSettle();
            await tester.tap(find.bySemanticsLabel('COLOR: ORANGE'));
            if (creation) {
              await tester.pumpAndSettle();
            } else {
              await tester.pump(const Duration(milliseconds: 300));
              await tester.pump();
            }
            await tester.ensureVisible(find.byType(Slider));
            final slider = tester.widget<Slider>(find.byType(Slider));
            final beforeDragCalls = calls.length;
            final desiredBeforeDrag = provider.nativeFaceAutosave
                .edit(kTestPair, kTestFace1)
                ?.desired;
            final initialPreview = tester
                .widget<NativeFacePreview>(find.byType(NativeFacePreview).first)
                .configuration!;
            slider.onChanged!(25);
            await tester.pump();
            final draggingPreview = tester
                .widget<NativeFacePreview>(find.byType(NativeFacePreview).first)
                .configuration!;
            expect(
              draggingPreview['customization']['color'],
              'standard.orange:0.25',
            );
            expect(initialPreview['customization']['color'], 'standard.orange');
            expect(
              identical(
                draggingPreview['complications'],
                initialPreview['complications'],
              ),
              isTrue,
            );
            expect(calls, hasLength(beforeDragCalls));
            expect(
              provider.nativeFaceAutosave.edit(kTestPair, kTestFace1)?.desired,
              desiredBeforeDrag,
            );
            tester.widget<Slider>(find.byType(Slider)).onChangeEnd!(25);
            if (creation) {
              await tester.pumpAndSettle();
            } else {
              await tester.pump(const Duration(milliseconds: 300));
              await tester.pump();
              expect(provider.nativeFaces.busy, true);
              expect(
                jsonDecode(
                  provider.nativeFaceAutosave
                      .edit(kTestPair, kTestFace1)!
                      .desired,
                )['customization']['color'],
                'standard.orange:0.25',
              );
            }
            expect(calls, creation ? isEmpty : hasLength(1));
            expect(
              provider.nativeFaces.collection.faces.first.configuration,
              config,
            );
            if (creation) {
              final submit = find.text('Add to Watch');
              await tester.scrollUntilVisible(
                submit,
                220,
                scrollable: find
                    .byWidgetPredicate(
                      (w) =>
                          w is Scrollable &&
                          w.axisDirection == AxisDirection.down,
                    )
                    .first,
              );
              await tester.tap(submit);
              await tester.pump();
            } else {
              expect(
                find.text('Changes confirmed by the watch.'),
                findsNothing,
              );
              expect(find.text('Apply to Watch'), findsNothing);
              final initial = calls.single.arguments as Map;
              final sent = initial['configuration'] as Uint8List;
              expect(
                jsonDecode(utf8.decode(sent))['customization']['color'],
                'standard.orange',
              );
              events.add({
                'type': 'operation',
                'data': {
                  'requestId': kTestFace2,
                  'epoch': kTestEpoch,
                  'status': 'APP_ACK_RECEIVED',
                },
              });
              await tester.pump();
              expect(calls, hasLength(1));
              events.add({
                'type': 'connection',
                'data': {
                  ...report,
                  'faceCollectionObservedAt':
                      (report['faceCollectionObservedAt'] as int) + 2,
                  'faceCollectionFaces': [
                    {
                      'id': kTestFace1,
                      'bundle': '',
                      'configurationBytes': sent.length,
                      'configuration': sent,
                      'archiveAvailable': true,
                    },
                  ],
                },
              });
              events.add({
                'type': 'operation',
                'data': {
                  'requestId': kTestFace2,
                  'epoch': kTestEpoch,
                  'status': 'NATIVE_FACE_APPLIED',
                },
              });
              for (var i = 0; i < 6; i++) {
                await tester.pump();
              }
            }
            expect(calls, hasLength(creation ? 1 : 2));
            expect(
              calls.last.method,
              creation ? 'addNativeFace' : 'updateNativeFace',
            );
            final args = calls.last.arguments as Map;
            final submitted = creation
                ? NativeWatchFaceArchive.configuration(
                    args['archive'] as Uint8List,
                  )
                : jsonDecode(utf8.decode(args['configuration'] as Uint8List))
                      as Map<String, dynamic>;
            expect(submitted['customization']['color'], 'standard.orange:0.25');
            final metrics = submitted['metrics'] as Map;
            expect(metrics['numberOfCompanionEdits'], 1);
            expect(metrics['editedState'], 2);
            expect(metrics['dateLastEdited'], isA<double>());
            if (creation) {
              expect(metrics['origin'], 6);
              expect(metrics['dateCreated'], metrics['dateLastEdited']);
              expect(config.containsKey('metrics'), false);
            } else {
              final initial =
                  jsonDecode(
                        utf8.decode(
                          calls.first.arguments['configuration'] as Uint8List,
                        ),
                      )
                      as Map<String, dynamic>;
              expect(metrics, initial['metrics']);
            }
            if (!creation) {
              expect(submitted['complications'], config['complications']);
            }
            expect(provider.nativeFaces.busy, true);
          } finally {
            await tester.pumpWidget(const SizedBox());
            semantics.dispose();
            provider.dispose();
            bridge.dispose();
            unawaited(events.close());
          }
        },
      );
    }
  });
}
