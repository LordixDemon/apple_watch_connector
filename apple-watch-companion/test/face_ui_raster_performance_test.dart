import 'dart:async';
import 'dart:convert';
import 'package:apple_watch_companion/main.dart';
import 'package:apple_watch_companion/models/custom_face_design.dart';
import 'package:apple_watch_companion/providers/watch_connection_provider.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_complication_picker.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_option_section.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_pigment_header.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_pigment_section.dart';
import 'package:apple_watch_companion/services/native_complication_choices.dart';
import 'package:apple_watch_companion/services/native_complication_presentation.dart';
import 'package:apple_watch_companion/services/native_face_edit_section.dart';
import 'package:apple_watch_companion/services/native_face_gallery.dart';
import 'package:apple_watch_companion/services/native_gallery_collections.dart';
import 'package:apple_watch_companion/services/native_pigment_favorites.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/services/watch_face_api_service.dart';
import 'package:apple_watch_companion/widgets/face_rendering/activity_rings_painter.dart';
import 'package:apple_watch_companion/widgets/face_rendering/chronograph_painter.dart';
import 'package:apple_watch_companion/widgets/face_rendering/hands_painter.dart';
import 'package:apple_watch_companion/widgets/face_rendering/solar_dial_painter.dart';
import 'package:apple_watch_companion/widgets/ios_list_tile.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/liquid_glass_surface.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

class _EmptyFacesClient extends http.BaseClient {
  @override
  Future<http.StreamedResponse> send(http.BaseRequest request) async =>
      http.StreamedResponse(Stream.value(utf8.encode('{"faces": []}')), 200);
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('Transition-aware BackdropFilter bypass', () {
    testWidgets(
      'LiquidGlassContainer(enableBackdropBlur: false) and LiquidGlassActionPill omit BackdropFilter',
      (tester) async {
        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: Column(
                children: [
                  LiquidGlassContainer(
                    borderRadius: BorderRadius.circular(18),
                    enableBackdropBlur: false,
                    child: const Text('No Blur'),
                  ),
                  LiquidGlassActionPill(
                    enableBackdropBlur: false,
                    actions: const [Icon(CupertinoIcons.add)],
                  ),
                ],
              ),
            ),
          ),
        );

        expect(find.byType(BackdropFilter), findsNothing);
        expect(find.text('No Blur'), findsOneWidget);

        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: LiquidGlassContainer(
                borderRadius: BorderRadius.circular(18),
                enableBackdropBlur: true,
                child: const Text('With Blur'),
              ),
            ),
          ),
        );
        expect(find.byType(BackdropFilter), findsOneWidget);
      },
    );

    testWidgets(
      'bypassBlurDuringRouteTransition suppresses BackdropFilter during push/pop and restores on settle',
      (tester) async {
        final navKey = GlobalKey<NavigatorState>();
        await tester.pumpWidget(
          CupertinoApp(
            navigatorKey: navKey,
            home: CupertinoPageScaffold(
              child: Center(
                child: LiquidGlassContainer(
                  key: const ValueKey('root-glass'),
                  borderRadius: BorderRadius.circular(20),
                  child: const Text('Root'),
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        // Root settled route renders BackdropFilter.
        expect(
          find.descendant(
            of: find.byKey(const ValueKey('root-glass')),
            matching: find.byType(BackdropFilter),
          ),
          findsOneWidget,
        );

        // Push a new route with a LiquidGlassContainer.
        navKey.currentState!.push<void>(
          CupertinoPageRoute<void>(
            builder: (_) => CupertinoPageScaffold(
              child: Center(
                child: LiquidGlassContainer(
                  key: const ValueKey('pushed-glass'),
                  borderRadius: BorderRadius.circular(20),
                  child: const Text('Pushed'),
                ),
              ),
            ),
          ),
        );
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 100));

        // Mid-transition: BOTH routes suppress BackdropFilter.
        expect(find.byType(BackdropFilter), findsNothing);

        // After transition settles: BackdropFilter is restored on the active route.
        await tester.pumpAndSettle();
        expect(
          find.descendant(
            of: find.byKey(const ValueKey('pushed-glass')),
            matching: find.byType(BackdropFilter),
          ),
          findsOneWidget,
        );

        // Pop back: suppressed mid-reverse, restored on settle.
        navKey.currentState!.pop();
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 100));
        expect(find.byType(BackdropFilter), findsNothing);

        await tester.pumpAndSettle();
        expect(
          find.descendant(
            of: find.byKey(const ValueKey('root-glass')),
            matching: find.byType(BackdropFilter),
          ),
          findsOneWidget,
        );
      },
    );

    testWidgets(
      'LiquidGlassTabBar pauses BackdropFilter while nested tab route animates and restores on settle',
      (tester) async {
        await tester.runAsync(NativeGalleryCollections.load);
        tester.view.physicalSize = const Size(393, 852);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(tester.view.reset);

        SharedPreferences.setMockInitialValues({});
        final prefs = await SharedPreferences.getInstance();
        final bridge = WatchBridgeService(
          events: Stream.multi(
            (controller) => controller.add({
              'type': 'connection',
              'data': {
                'bridgeAvailable': true,
                'identityKnown': true,
                'hasPair': true,
                'connected': true,
                'operationalEligible': true,
                'features': {'nativeFaces': true, 'health': true},
              },
            }),
          ),
        );
        final api = WatchFaceApiService(client: _EmptyFacesClient());

        await tester.pumpWidget(
          MultiProvider(
            providers: [
              ChangeNotifierProvider(
                create: (_) => WatchProvider(
                  storage: SettingsStorage(prefs),
                  bridge: bridge,
                  apiService: api,
                ),
              ),
              ChangeNotifierProvider(
                create: (_) => WatchConnectionProvider(bridge: bridge),
              ),
            ],
            child: const AppleWatchCompanionApp(),
          ),
        );
        await tester.pumpAndSettle();

        final tabBarBlur = find.descendant(
          of: find.byType(LiquidGlassTabBar),
          matching: find.byType(BackdropFilter),
        );
        expect(tabBarBlur, findsOneWidget);

        final tabBarWidget = tester.widget<LiquidGlassTabBar>(
          find.byType(LiquidGlassTabBar),
        );
        expect(tabBarWidget.suppressBlur, isNotNull);
        expect(tabBarWidget.suppressBlur!.value, isFalse);

        // Push a nested route inside the active tab's CupertinoTabView.
        final nestedNavFinder = find.descendant(
          of: find.byType(CupertinoTabView),
          matching: find.byType(Navigator),
        );
        expect(nestedNavFinder, findsOneWidget);
        final nestedNavigator = tester.state<NavigatorState>(nestedNavFinder);
        nestedNavigator.push<void>(
          CupertinoPageRoute<void>(
            builder: (_) =>
                const CupertinoPageScaffold(child: Center(child: Text('Sub'))),
          ),
        );
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 100));

        // Tab bar blur pauses automatically during nested push animation.
        expect(tabBarBlur, findsNothing);

        // Restores immediately once transition completes.
        await tester.pumpAndSettle();
        expect(tabBarBlur, findsOneWidget);

        // Pop nested route -> pauses during pop, restores on settle.
        nestedNavigator.pop();
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 100));
        expect(tabBarBlur, findsNothing);

        await tester.pumpAndSettle();
        expect(tabBarBlur, findsOneWidget);

        await tester.pumpWidget(const SizedBox());
        bridge.dispose();
      },
    );

    testWidgets(
      'Zero-duration ModalRoute and disposed capability-gated tab do not leak LiquidGlassTabBar blur suppression',
      (tester) async {
        await tester.runAsync(NativeGalleryCollections.load);
        tester.view.physicalSize = const Size(393, 852);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(tester.view.reset);

        SharedPreferences.setMockInitialValues({});
        final prefs = await SharedPreferences.getInstance();
        final events = StreamController<dynamic>.broadcast();
        addTearDown(events.close);
        final bridge = WatchBridgeService(events: events.stream);
        addTearDown(bridge.dispose);
        final api = WatchFaceApiService(client: _EmptyFacesClient());

        Map<String, dynamic> connectionEvent({required bool health}) => {
          'type': 'connection',
          'data': {
            'bridgeAvailable': true,
            'identityKnown': true,
            'hasPair': true,
            'connected': true,
            'operationalEligible': true,
            'features': {'nativeFaces': true, 'health': health},
          },
        };

        await tester.pumpWidget(
          MultiProvider(
            providers: [
              ChangeNotifierProvider(
                create: (_) => WatchProvider(
                  storage: SettingsStorage(prefs),
                  bridge: bridge,
                  apiService: api,
                ),
              ),
              ChangeNotifierProvider(
                create: (_) => WatchConnectionProvider(bridge: bridge),
              ),
            ],
            child: const AppleWatchCompanionApp(),
          ),
        );
        events.add(connectionEvent(health: true));
        await tester.pumpAndSettle();

        final tabBarBlur = find.descendant(
          of: find.byType(LiquidGlassTabBar),
          matching: find.byType(BackdropFilter),
        );
        final tabBarWidget = tester.widget<LiquidGlassTabBar>(
          find.byType(LiquidGlassTabBar),
        );
        expect(tabBarBlur, findsOneWidget);
        expect(tabBarWidget.suppressBlur!.value, isFalse);

        // 1. Push a zero-duration ModalRoute inside the active tab's Navigator.
        final myWatchNav = tester.state<NavigatorState>(
          find.descendant(
            of: find.byType(CupertinoTabView),
            matching: find.byType(Navigator),
          ),
        );
        myWatchNav.push<void>(
          PageRouteBuilder<void>(
            transitionDuration: Duration.zero,
            reverseTransitionDuration: Duration.zero,
            pageBuilder: (_, _, _) => const CupertinoPageScaffold(
              child: Center(child: Text('ZeroDuration')),
            ),
          ),
        );
        await tester.pump();
        await tester.pump();
        expect(find.text('ZeroDuration'), findsOneWidget);
        expect(tabBarWidget.suppressBlur!.value, isFalse);
        expect(tabBarBlur, findsOneWidget);

        myWatchNav.pop();
        await tester.pump();
        await tester.pump();
        expect(tabBarWidget.suppressBlur!.value, isFalse);
        expect(tabBarBlur, findsOneWidget);

        // 2. Switch to the capability-gated Health tab, start an animating push,
        //    then remove the Health tab mid-transition.
        final healthItem = tabBarWidget.items.firstWhere(
          (i) => i.keyId == 'health',
        );
        await tester.tap(find.text(healthItem.label));
        await tester.pumpAndSettle();

        final allNavs = tester
            .stateList<NavigatorState>(
              find.descendant(
                of: find.byType(CupertinoTabView, skipOffstage: false),
                matching: find.byType(Navigator, skipOffstage: false),
              ),
            )
            .toList();
        expect(allNavs.length, 2);
        final healthNav = tester.state<NavigatorState>(
          find.descendant(
            of: find.byType(CupertinoTabView),
            matching: find.byType(Navigator),
          ),
        );
        expect(healthNav, isNot(same(myWatchNav)));
        healthNav.push<void>(
          CupertinoPageRoute<void>(
            builder: (_) => const CupertinoPageScaffold(
              child: Center(child: Text('HealthSub')),
            ),
          ),
        );
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 80));
        expect(tabBarWidget.suppressBlur!.value, isTrue);
        expect(tabBarBlur, findsNothing);

        // Remove the Health tab mid-transition via capability update.
        events.add(connectionEvent(health: false));
        await tester.pump();
        await tester.pump();
        expect(tabBarWidget.suppressBlur!.value, isFalse);
        expect(tabBarBlur, findsOneWidget);

        await tester.pumpWidget(const SizedBox());
      },
    );
  });

  group('Frame-1 horizontal scroll offset, O(1) pigment lookup, & height LRU', () {
    testWidgets(
      'NativeFacePigmentSectionView starts centered on Frame 1 with cacheExtent 120',
      (tester) async {
        tester.view.physicalSize = const Size(393, 900);
        tester.view.devicePixelRatio = 1.0;
        tester.view.display.size = const Size(1080, 2000);
        addTearDown(tester.view.resetPhysicalSize);
        addTearDown(tester.view.resetDevicePixelRatio);
        addTearDown(tester.view.display.resetSize);

        final profiles = await tester.runAsync(NativeFaceGallery.load);
        final section = profiles!
            .firstWhere((p) => p.family == 'type:activity analog rich')
            .pigmentSection('color')!;
        final favorites = NativePigmentFavorites(persist: (_) async {});
        addTearDown(favorites.dispose);
        final visible = favorites.visibleOptions(section);
        final target = visible[8];

        // Single pumpWidget (Frame 1 only — NO second pump / pumpAndSettle!).
        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: NativeFacePigmentSectionView(
                section: section,
                title: 'Color',
                selected: target,
                label: (s) => s,
                favorites: favorites,
                onSelected: (_) {},
              ),
            ),
          ),
        );

        final listWidget = tester.widget<ListView>(find.byType(ListView));
        expect(listWidget.cacheExtent, 120);
        expect(listWidget.controller!.initialScrollOffset, greaterThan(0));

        final listRect = tester.getRect(find.byType(ListView));
        final active = find.descendant(
          of: find.byType(ListView),
          matching: find.byWidgetPredicate(
            (w) =>
                w is NativeFacePigmentSwatch &&
                w.pigment == section.options[target],
          ),
        );
        expect(active, findsOneWidget);
        expect(
          tester.getRect(active).center.dx,
          closeTo(listRect.center.dx, 1e-8),
        );

        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'NativeFaceOptionSection starts centered on Frame 1 and reuses cached row height with 0 TextPainters',
      (tester) async {
        NativeFaceOptionSection.clearHeightCacheForTest();
        final values = List.generate(20, (i) => 'style-$i');
        final section = NativeFaceEditSection.fromJson(
          {'field': 'style', 'mode': 15, 'collectionType': 0, 'values': values},
          {'style': values},
        );

        Widget buildRow(String selected) => CupertinoApp(
          home: CupertinoPageScaffold(
            child: Center(
              child: SizedBox(
                width: 240,
                child: NativeFaceOptionSection(
                  section: section,
                  title: 'Style',
                  selected: selected,
                  label: (v) => v,
                  onSelected: (_) {},
                ),
              ),
            ),
          ),
        );

        // Single pumpWidget (Frame 1 only — NO post-frame jump needed).
        await tester.pumpWidget(buildRow(values[10]));
        final list = tester.widget<ListView>(find.byType(ListView));
        final position = list.controller!.position;
        final extent = list.itemExtent!;
        expect(
          position.pixels,
          closeTo(10.5 * extent - position.viewportDimension / 2, 1e-6),
        );
        final firstPassLayouts =
            NativeFaceOptionSection.debugTextPainterLayoutCount;
        expect(firstPassLayouts, greaterThan(0));

        // Unmount and remount a fresh NativeFaceOptionSection -> static LRU hits with 0 TextPainters.
        await tester.pumpWidget(const SizedBox());
        await tester.pumpWidget(buildRow(values[12]));
        expect(
          NativeFaceOptionSection.debugTextPainterLayoutCount,
          firstPassLayouts,
        );
      },
    );

    test(
      'NativeFacePigmentSection.optionFor matches base and shaded tokens in O(1) with exact parity',
      () async {
        final profiles = await NativeFaceGallery.load();
        final sections = profiles
            .map((p) => p.pigmentSection('color'))
            .whereType<dynamic>()
            .toList();
        expect(sections, isNotEmpty);

        var shadedChecked = 0;
        for (final profile in profiles) {
          final section = profile.pigmentSection('color');
          if (section == null) continue;
          for (final entry in section.options.entries) {
            expect(section.optionFor(entry.key), entry.key);
            final pigment = entry.value;
            if (pigment.supportsShade) {
              shadedChecked++;
              final base = pigment.base!;
              expect(section.optionFor(base), entry.key);
              expect(section.optionFor(pigment.tokenAt(0)), entry.key);
              expect(section.optionFor(pigment.tokenAt(25)), entry.key);
              expect(section.optionFor(pigment.tokenAt(50)), entry.key);
              expect(section.optionFor(pigment.tokenAt(100)), entry.key);
              // Non-canonical and out-of-range tokens must still return null.
              expect(section.optionFor('$base:0.50'), isNull);
              expect(section.optionFor('$base:0.250'), isNull);
              expect(section.optionFor('$base:1.50'), isNull);
              expect(section.optionFor('$base:bad'), isNull);
            }
          }
          expect(section.optionFor('nonexistent.color'), isNull);
          expect(section.optionFor('nonexistent.color:0.25'), isNull);
        }
        expect(shadedChecked, greaterThan(20));
      },
    );
  });

  group('TextPainter elimination in IosListTile & NativeFacePigmentHeader', () {
    testWidgets(
      'IosListTile fast-path skips TextPainter for short ASCII/Cyrillic rows, measures CJK/emoji, and memoizes on tap',
      (tester) async {
        IosListTile.debugTextPainterLayoutCount = 0;
        await tester.pumpWidget(
          CupertinoApp(
            home: Center(
              child: SizedBox(
                width: 360,
                child: IosListTile(
                  title: 'Цвет',
                  trailingText: 'Красный',
                  onTap: () {},
                ),
              ),
            ),
          ),
        );
        expect(IosListTile.debugTextPainterLayoutCount, 0);

        // Wide CJK / emoji bypasses fast-path and measures via TextPainter once,
        // then memoizes across press/highlight rebuilds.
        await tester.pumpWidget(
          CupertinoApp(
            home: Center(
              child: SizedBox(
                width: 360,
                child: IosListTile(
                  title: '表盘颜色 🎨',
                  trailingText: '日落橙色',
                  onTap: () {},
                ),
              ),
            ),
          ),
        );
        final afterFirstMeasure = IosListTile.debugTextPainterLayoutCount;
        expect(afterFirstMeasure, 2);

        // Trigger press highlight timer (setState(() => _pressed = true)).
        final gesture = await tester.startGesture(
          tester.getCenter(find.byType(IosListTile)),
        );
        await tester.pump(const Duration(milliseconds: 60));
        await gesture.up();
        await tester.pumpAndSettle();
        expect(IosListTile.debugTextPainterLayoutCount, afterFirstMeasure);

        // Short ASCII/Cyrillic rows still take the 0-TextPainter fast-path,
        // while tight wide uppercase Latin and Cyrillic rows fall through to
        // exact memoized TextPainter instead of overflowing.
        IosListTile.debugTextPainterLayoutCount = 0;
        await tester.pumpWidget(
          CupertinoApp(
            home: Center(
              child: SizedBox(
                width: 340,
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    IosListTile(
                      title: 'Time',
                      trailingText: '10:09',
                      onTap: () {},
                    ),
                    IosListTile(
                      title: 'Дата',
                      trailingText: 'Ср 13',
                      onTap: () {},
                    ),
                  ],
                ),
              ),
            ),
          ),
        );
        expect(IosListTile.debugTextPainterLayoutCount, 0);

        // 18 wide glyphs at width 300 (maxWidth ~248): old 0.68 factor falsely
        // accepted fast-path (208 < 220); tightened 0.90 factor falls through.
        await tester.pumpWidget(
          CupertinoApp(
            home: Center(
              child: SizedBox(
                width: 300,
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    IosListTile(
                      title: 'WWWWWWWW',
                      trailingText: 'MMMMMMMMMM',
                      onTap: () {},
                    ),
                    IosListTile(
                      title: 'ЖЖЖЖЖЖЖЖ',
                      trailingText: 'ШШШШШШШШШШ',
                      onTap: () {},
                    ),
                  ],
                ),
              ),
            ),
          ),
        );
        expect(IosListTile.debugTextPainterLayoutCount, 4);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets('NativeFacePigmentHeader caches title width across rebuilds', (
      tester,
    ) async {
      NativeFacePigmentHeader.clearWidthCacheForTest();
      final profiles = await tester.runAsync(NativeFaceGallery.load);
      final row = profiles!
          .firstWhere((p) => p.family == 'type:activity analog rich')
          .pigmentSection('color')!
          .layout
          .row!;

      Widget buildHeader(String subtitle) => CupertinoApp(
        home: CupertinoPageScaffold(
          child: Center(
            child: SizedBox(
              width: 360,
              child: NativeFacePigmentHeader(
                layout: row,
                title: 'Color',
                subtitle: subtitle,
                expanded: true,
              ),
            ),
          ),
        ),
      );

      await tester.pumpWidget(buildHeader('Orange'));
      expect(NativeFacePigmentHeader.debugTextPainterLayoutCount, 1);

      // Subtitle changes -> title width is served from static LRU cache (0 TextPainters).
      await tester.pumpWidget(buildHeader('Midnight Blue'));
      expect(NativeFacePigmentHeader.debugTextPainterLayoutCount, 1);
    });
  });

  group('Lazy NativeComplicationPicker, cached presets, & painter shouldRepaint', () {
    testWidgets(
      'NativeComplicationPicker renders lazily with ListView.builder and preserves selection while filtering',
      (tester) async {
        final items = List.generate(
          200,
          (i) => NativeComplicationPickerItem(
            title: 'Complication $i',
            section: 'App ${(i ~/ 10).toString().padLeft(2, '0')}',
            value: {'app': 'app-$i'},
          ),
        );
        final selectedValue = items[175].value;

        await tester.pumpWidget(
          CupertinoApp(
            home: NativeComplicationPicker(
              title: 'Top Left',
              items: items,
              currentValue: selectedValue,
              presentation: NativeComplicationPresentation(const {}),
            ),
          ),
        );
        await tester.pumpAndSettle();

        // Uses ListView.builder and builds only a small viewport slice (not all 200 items).
        expect(find.byType(ListView), findsOneWidget);
        expect(find.byType(IosListTile).evaluate().length, lessThan(40));
        expect(find.text('Complication 175'), findsNothing);

        // Filtering finds item 175 with its section header and orange checkmark.
        await tester.enterText(
          find.byType(CupertinoSearchTextField),
          'Complication 175',
        );
        await tester.pump();
        expect(find.text('App 17'), findsOneWidget);
        expect(
          find.widgetWithText(IosListTile, 'Complication 175'),
          findsOneWidget,
        );
        expect(find.byIcon(CupertinoIcons.check_mark), findsOneWidget);
      },
    );

    test('CustomFacePresets.all caches immutable lists per locale', () {
      final en1 = CustomFacePresets.all(locale: 'en');
      final en2 = CustomFacePresets.all(locale: 'en_US');
      final ru1 = CustomFacePresets.all(locale: 'ru');
      final ru2 = CustomFacePresets.all(locale: 'ru_RU');
      expect(identical(en1, en2), isTrue);
      expect(identical(ru1, ru2), isTrue);
      expect(identical(en1, ru1), isFalse);
      expect(en1.first.name, isNot(ru1.first.name));
    });

    test(
      'Face rendering painters return shouldRepaint == false for identical inputs and true when state changes',
      () {
        final t0 = DateTime(2026, 12, 13, 10, 9, 30, 100);
        final tSameSecDiffMs = DateTime(2026, 12, 13, 10, 9, 30, 550);
        final tNextSec = DateTime(2026, 12, 13, 10, 9, 31, 100);
        final tNextMin = DateTime(2026, 12, 13, 10, 10, 30, 100);

        // SolarDialPainter
        final solarA = SolarDialPainter(
          primaryColor: const Color(0xFFFF9F0A),
          time: t0,
        );
        expect(
          solarA.shouldRepaint(
            SolarDialPainter(primaryColor: const Color(0xFFFF9F0A), time: t0),
          ),
          isFalse,
        );
        expect(
          solarA.shouldRepaint(
            SolarDialPainter(
              primaryColor: const Color(0xFFFF9F0A),
              time: tSameSecDiffMs,
            ),
          ),
          isFalse,
        );
        expect(
          solarA.shouldRepaint(
            SolarDialPainter(
              primaryColor: const Color(0xFFFF9F0A),
              time: tNextSec,
            ),
          ),
          isTrue,
        );
        expect(
          solarA.shouldRepaint(
            SolarDialPainter(primaryColor: const Color(0xFF0A84FF), time: t0),
          ),
          isTrue,
        );

        // ActivityRingsPainter
        final ringsA = ActivityRingsPainter(
          moveProgress: 0.8,
          exerciseProgress: 0.6,
          standProgress: 0.9,
          showCenterTime: true,
          time: t0,
          primaryColor: const Color(0xFFFF9F0A),
        );
        expect(
          ringsA.shouldRepaint(
            ActivityRingsPainter(
              moveProgress: 0.8,
              exerciseProgress: 0.6,
              standProgress: 0.9,
              showCenterTime: true,
              time: t0,
              primaryColor: const Color(0xFFFF9F0A),
            ),
          ),
          isFalse,
        );
        // Same minute, different second -> no repaint needed.
        expect(
          ringsA.shouldRepaint(
            ActivityRingsPainter(
              moveProgress: 0.8,
              exerciseProgress: 0.6,
              standProgress: 0.9,
              showCenterTime: true,
              time: tNextSec,
              primaryColor: const Color(0xFFFF9F0A),
            ),
          ),
          isFalse,
        );
        // Minute changes while showCenterTime is true -> repaints.
        expect(
          ringsA.shouldRepaint(
            ActivityRingsPainter(
              moveProgress: 0.8,
              exerciseProgress: 0.6,
              standProgress: 0.9,
              showCenterTime: true,
              time: tNextMin,
              primaryColor: const Color(0xFFFF9F0A),
            ),
          ),
          isTrue,
        );
        // Progress changes -> repaints.
        expect(
          ringsA.shouldRepaint(
            ActivityRingsPainter(
              moveProgress: 0.85,
              exerciseProgress: 0.6,
              standProgress: 0.9,
              showCenterTime: true,
              time: t0,
              primaryColor: const Color(0xFFFF9F0A),
            ),
          ),
          isTrue,
        );
        // Analog rings (showCenterTime == false) ignore time changes completely.
        final ringsAnalog = ActivityRingsPainter(
          moveProgress: 0.8,
          exerciseProgress: 0.6,
          standProgress: 0.9,
          showCenterTime: false,
          time: t0,
          primaryColor: const Color(0xFFFF9F0A),
        );
        expect(
          ringsAnalog.shouldRepaint(
            ActivityRingsPainter(
              moveProgress: 0.8,
              exerciseProgress: 0.6,
              standProgress: 0.9,
              showCenterTime: false,
              time: tNextMin,
              primaryColor: const Color(0xFFFF9F0A),
            ),
          ),
          isFalse,
        );

        // ChronographPainter
        final chronoA = ChronographPainter(
          primaryColor: const Color(0xFFFF9F0A),
          time: t0,
        );
        expect(
          chronoA.shouldRepaint(
            ChronographPainter(primaryColor: const Color(0xFFFF9F0A), time: t0),
          ),
          isFalse,
        );
        expect(
          chronoA.shouldRepaint(
            ChronographPainter(
              primaryColor: const Color(0xFFFF9F0A),
              time: tSameSecDiffMs,
            ),
          ),
          isFalse,
        );
        expect(
          chronoA.shouldRepaint(
            ChronographPainter(
              primaryColor: const Color(0xFFFF9F0A),
              time: tNextSec,
            ),
          ),
          isTrue,
        );
        expect(
          chronoA.shouldRepaint(
            ChronographPainter(primaryColor: const Color(0xFF30D158), time: t0),
          ),
          isTrue,
        );

        // HandsPainter
        final handsA = HandsPainter(
          time: t0,
          accentColor: const Color(0xFFFF9F0A),
          isNightMode: false,
        );
        expect(
          handsA.shouldRepaint(
            HandsPainter(
              time: t0,
              accentColor: const Color(0xFFFF9F0A),
              isNightMode: false,
            ),
          ),
          isFalse,
        );
        expect(
          handsA.shouldRepaint(
            HandsPainter(
              time: tSameSecDiffMs,
              accentColor: const Color(0xFFFF9F0A),
              isNightMode: false,
            ),
          ),
          isTrue,
        );
        expect(
          handsA.shouldRepaint(
            HandsPainter(
              time: t0,
              accentColor: const Color(0xFFFF3B30),
              isNightMode: false,
            ),
          ),
          isTrue,
        );
        expect(
          handsA.shouldRepaint(
            HandsPainter(
              time: t0,
              accentColor: const Color(0xFFFF9F0A),
              isNightMode: true,
            ),
          ),
          isTrue,
        );
      },
    );
  });
}
