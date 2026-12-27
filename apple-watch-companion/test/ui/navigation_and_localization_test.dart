import 'dart:convert';
import 'dart:io';
import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart' show SelectableText;
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/app/companion_app.dart';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/providers/watch_connection_provider.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/connection/watch_connection_screen.dart';
import 'package:apple_watch_companion/screens/connection/watch_diagnostics_screen.dart';
import 'package:apple_watch_companion/screens/discover/discover_tab.dart';
import 'package:apple_watch_companion/screens/discover/gesture_guide_screen.dart';
import 'package:apple_watch_companion/screens/main_navigation_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/health_activity_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/notifications_screen.dart';
import 'package:apple_watch_companion/services/native_gallery_collections.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/widgets/ios_nav_bar.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'package:apple_watch_companion/widgets/watch_features_panel.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_watch_face_api.dart';

const _delegates = <LocalizationsDelegate<dynamic>>[
  Strings.delegate,
  ...AppLocalizations.localizationsDelegates,
];

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    Strings.resetToDefault();
  });

  tearDown(Strings.resetToDefault);

  group('Localization catalogs and fallbacks', () {
    test(
      'Chinese catalog resolves and covers the English messages',
      tags: ['unit'],
      () {
        final zh = lookupAppLocalizations(const Locale('zh'));
        expect(zh.localeName, 'zh');
        expect(zh.myWatch, '我的手表');
        expect(zh.faceGallery, '表盘图库');
        expect(zh.watchSettings, '手表设置');
        expect(zh.nativeFaceComplications, '复杂功能');
        expect(zh.digitalCrown, '数码表冠');
      },
    );

    test(
      'Chinese placeholders and plurals keep the English structure',
      tags: ['unit'],
      () {
        final zh = lookupAppLocalizations(const Locale('zh'));
        expect(zh.opticalAnalyzedFrames(12), contains('12'));
        expect(zh.notificationPending(3), contains('3'));
        expect(
          zh.updateConfirm('26.6', '23S100'),
          allOf(contains('26.6'), contains('23S100')),
        );

        expect(zh.myFacesCount(0), '我的表盘 · 0');
        expect(zh.myFacesCount(5), '我的表盘 · 5');
        expect(zh.nativePhotoSelected(1), '已选择 1 张照片');
        expect(zh.nativePhotoSelected(4), '已选择 4 张照片');
      },
    );

    test(
      'Korean catalog resolves and keeps placeholder structure',
      tags: ['unit'],
      () {
        final ko = lookupAppLocalizations(const Locale('ko'));
        expect(ko.localeName, 'ko');
        expect(ko.myWatch, isNotEmpty);
        expect(ko.faceGallery, isNotEmpty);
        expect(ko.watchSettings, isNotEmpty);
        expect(ko.opticalAnalyzedFrames(12), contains('12'));
        expect(ko.notificationPending(3), contains('3'));
        expect(
          ko.updateConfirm('26.6', '23S100'),
          allOf(contains('26.6'), contains('23S100')),
        );
        expect(ko.updateStageProgress('45'), contains('45'));
      },
    );

    test(
      'All shipped locales resolve and unsupported locales fall back',
      tags: ['unit'],
      () {
        expect(AppLocalizations.supportedLocales, contains(const Locale('en')));
        expect(AppLocalizations.supportedLocales, contains(const Locale('ru')));
        expect(AppLocalizations.supportedLocales, contains(const Locale('zh')));
        expect(AppLocalizations.supportedLocales, contains(const Locale('ko')));
        expect(lookupAppLocalizations(const Locale('ru')).localeName, 'ru');
        expect(lookupAppLocalizations(const Locale('ko')).localeName, 'ko');
        final en = lookupAppLocalizations(const Locale('en'));
        expect(en.myWatch, 'My Watch');
      },
    );

    test(
      'All 4 ARB locale files share the exact same key set and resolve parity pack strings',
      tags: ['unit'],
      () {
        final locales = ['en', 'ru', 'ko', 'zh'];
        final keySets = <String, Set<String>>{};
        for (final code in locales) {
          final raw =
              jsonDecode(File('lib/l10n/app_$code.arb').readAsStringSync())
                  as Map<String, dynamic>;
          keySets[code] = raw.keys.where((k) => !k.startsWith('@')).toSet();
          final l10n = lookupAppLocalizations(Locale(code));
          expect(l10n.updateReadTerms, isNotEmpty);
          expect(l10n.updateTermsTitle, isNotEmpty);
          expect(l10n.updateTermsAgree, isNotEmpty);
          expect(l10n.pingWatchTitle, isNotEmpty);
          expect(l10n.restartWatchTitle, isNotEmpty);
          expect(l10n.sysdiagnoseSectionTitle, isNotEmpty);
          expect(l10n.sysdiagnoseArchivesCount(0), isNotEmpty);
          expect(l10n.sysdiagnoseArchivesCount(2), contains('2'));
          expect(l10n.clockNewAlarm, isNotEmpty);
          expect(l10n.clockAppUnavailableDirectOk, isNotEmpty);
          expect(l10n.clockRootRequiredDirectOk, isNotEmpty);
          expect(l10n.wifiSecurityLabel, isNotEmpty);
          expect(l10n.wifiHiddenNetwork, isNotEmpty);
          expect(l10n.healthConnectNewPermissionsHint, isNotEmpty);
          expect(l10n.appleAccountTitle, isNotEmpty);
          expect(l10n.appleAccountTwoFactorTitle, isNotEmpty);
          expect(
            l10n.appleAccountTwoFactorSmsMessage('••42'),
            contains('••42'),
          );
          expect(
            l10n.appleAccountPromptBanner('iCloud'),
            contains('iCloud'),
          );
          expect(l10n.walletAndApplePayTitle, isNotEmpty);
          expect(l10n.walletReadinessCheckButton, isNotEmpty);
          expect(
            l10n.walletUploadingPass('boarding.pkpass', 50),
            allOf(contains('boarding.pkpass'), contains('50')),
          );
          expect(
            l10n.walletPassRemoveDialogMessage('Example Air'),
            contains('Example Air'),
          );
          expect(
            l10n.walletReadinessRelayActive(3),
            contains('3'),
          );
          expect(l10n.appStoreReadinessSectionTitle, isNotEmpty);
        }
        final baseline = keySets['en']!;
        for (final code in locales.skip(1)) {
          expect(
            keySets[code],
            equals(baseline),
            reason: 'app_$code.arb key set must match app_en.arb',
          );
        }
      },
    );
  });

  group('MainNavigationScreen, DiscoverTab, and locale UI navigation', () {
    testWidgets(
      'Russian locale renders translated UI and tab navigation',
      tags: ['widget'],
      (tester) async {
        await tester.runAsync(NativeGalleryCollections.load);
        tester.binding.platformDispatcher.localeTestValue = const Locale(
          'ru',
          'UA',
        );
        tester.binding.platformDispatcher.localesTestValue = const [
          Locale('ru', 'UA'),
        ];
        addTearDown(tester.binding.platformDispatcher.clearLocaleTestValue);
        addTearDown(tester.binding.platformDispatcher.clearLocalesTestValue);

        final prefs = await SharedPreferences.getInstance();
        final storage = SettingsStorage(prefs);
        final bridge = WatchBridgeService(
          events: Stream.multi(
            (controller) => controller.add({
              'type': 'connection',
              'data': {
                'features': {'nativeFaces': true, 'watchSettings': true},
              },
            }),
          ),
        );

        await tester.pumpWidget(
          MultiProvider(
            providers: [
              ChangeNotifierProvider<WatchProvider>(
                create: (_) => WatchProvider(
                  storage: storage,
                  bridge: bridge,
                  apiService: NoNetworkWatchFaceApi(),
                ),
              ),
              ChangeNotifierProvider<WatchConnectionProvider>(
                create: (_) => WatchConnectionProvider(bridge: bridge),
              ),
            ],
            child: const AppleWatchCompanionApp(),
          ),
        );

        await tester.pump(const Duration(milliseconds: 200));

        expect(find.text("Мои часы"), findsWidgets);
        expect(find.text('Нет сопряжённых часов'), findsOneWidget);
        expect(
          Localizations.localeOf(tester.element(find.text('Мои часы').first)),
          const Locale('ru'),
        );
        await tester.tap(find.text('Все часы'));
        await tester.pumpAndSettle();
        expect(find.text('Bridge недоступен'), findsOneWidget);
        await tester.tap(find.byType(LiquidGlassBackButton));
        await tester.pumpAndSettle();

        await tester.tap(
          find.descendant(
            of: find.byType(LiquidGlassTabBar),
            matching: find.text("Циферблаты"),
          ),
        );
        await tester.pump(const Duration(milliseconds: 200));
        expect(find.text("Циферблаты"), findsWidgets);

        await tester.tap(find.text("Обзор"));
        await tester.pump(const Duration(milliseconds: 200));
        expect(find.text("WATCH COMPANION"), findsOneWidget);
        await tester.pumpWidget(const SizedBox());
        bridge.dispose();
      },
    );

    testWidgets(
      'English fallback on an unsupported locale and tab navigation',
      tags: ['widget'],
      (tester) async {
        await tester.runAsync(NativeGalleryCollections.load);
        tester.binding.platformDispatcher.localeTestValue = const Locale(
          'fr',
          'FR',
        );
        tester.binding.platformDispatcher.localesTestValue = const [
          Locale('fr', 'FR'),
        ];
        addTearDown(tester.binding.platformDispatcher.clearLocaleTestValue);
        addTearDown(tester.binding.platformDispatcher.clearLocalesTestValue);

        final prefs = await SharedPreferences.getInstance();
        final storage = SettingsStorage(prefs);
        final bridge = WatchBridgeService(
          events: Stream.multi(
            (controller) => controller.add({
              'type': 'connection',
              'data': {
                'features': {'nativeFaces': true, 'watchSettings': true},
              },
            }),
          ),
        );

        await tester.pumpWidget(
          MultiProvider(
            providers: [
              ChangeNotifierProvider<WatchProvider>(
                create: (_) => WatchProvider(
                  storage: storage,
                  bridge: bridge,
                  apiService: NoNetworkWatchFaceApi(),
                ),
              ),
              ChangeNotifierProvider<WatchConnectionProvider>(
                create: (_) => WatchConnectionProvider(bridge: bridge),
              ),
            ],
            child: const AppleWatchCompanionApp(),
          ),
        );

        await tester.pump(const Duration(milliseconds: 200));

        // Verify My Watch tab is present
        expect(find.text("My Watch"), findsWidgets);
        expect(find.text('Apple Watch Ultra 2'), findsNothing);
        expect(find.text('No paired watch'), findsOneWidget);
        expect(
          Localizations.localeOf(tester.element(find.text('My Watch').first)),
          const Locale('en'),
        );
        await tester.tap(find.text('All Watches'));
        await tester.pumpAndSettle();
        expect(find.text('Bridge is unavailable'), findsOneWidget);
        await tester.tap(find.byType(LiquidGlassBackButton));
        await tester.pumpAndSettle();

        // Switch to Face Gallery tab
        await tester.tap(
          find.descendant(
            of: find.byType(LiquidGlassTabBar),
            matching: find.text("Face Gallery"),
          ),
        );
        await tester.pump(const Duration(milliseconds: 200));

        // Verify Face Gallery tab content
        expect(find.text("Face Gallery"), findsWidgets);
        expect(find.bySemanticsLabel('Import Watch Face'), findsOneWidget);
        expect(find.text('ULTRA'), findsNothing);

        // Switch to Discover tab
        await tester.tap(find.text("Discover"));
        await tester.pump(const Duration(milliseconds: 200));

        expect(find.text("WATCH COMPANION"), findsOneWidget);
        await tester.pumpWidget(const SizedBox());
        bridge.dispose();
      },
    );

    testWidgets(
      '4-tab LiquidGlassTabBar shows Watch, Faces, Health, Discover and switches cleanly at compact width',
      tags: ['widget'],
      (tester) async {
        await tester.runAsync(NativeGalleryCollections.load);
        tester.view.physicalSize = const Size(320, 640);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(tester.view.reset);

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
                'productType': 'Watch7,5',
                'modelName': 'Apple Watch Ultra 2',
                'features': {
                  'nativeFaces': true,
                  'watchSettings': true,
                  'health': true,
                  'notificationRelay': true,
                  'telemetry': true,
                  'appleAccount': true,
                  'watchWallet': true,
                },
              },
            }),
          ),
        );

        await tester.pumpWidget(
          MultiProvider(
            providers: [
              ChangeNotifierProvider(
                create: (_) => WatchProvider(
                  storage: SettingsStorage(prefs),
                  bridge: bridge,
                  apiService: NoNetworkWatchFaceApi(),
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

        final bar = tester.widget<LiquidGlassTabBar>(
          find.byType(LiquidGlassTabBar),
        );
        expect(bar.items, hasLength(4));
        expect(find.text('Apple Watch Ultra 2'), findsWidgets);

        // Inline Settings Search filters live rows and clears cleanly.
        await tester.enterText(
          find.byType(CupertinoSearchTextField).first,
          'diagnostics',
        );
        await tester.pump();
        expect(find.text('Connection diagnostics'), findsOneWidget);

        // Ping Watch search works across 4-locale keywords.
        for (final query in ['ping', 'найти часы', '워치 찾기', '查找手表']) {
          await tester.enterText(
            find.byType(CupertinoSearchTextField).first,
            query,
          );
          await tester.pump();
          expect(find.text('Ping Apple Watch'), findsOneWidget, reason: query);
        }

        // Apple Account search works across 4-locale keywords.
        for (final query in [
          'apple account',
          'аккаунт apple',
          'apple 계정',
          'apple 账户',
        ]) {
          await tester.enterText(
            find.byType(CupertinoSearchTextField).first,
            query,
          );
          await tester.pump();
          expect(find.text('Apple Account'), findsOneWidget, reason: query);
        }

        // Wallet & Apple Pay search works across 4-locale keywords.
        for (final query in ['wallet', 'кошелёк', '지갑', '钱包']) {
          await tester.enterText(
            find.byType(CupertinoSearchTextField).first,
            query,
          );
          await tester.pump();
          expect(
            find.text('Wallet & Apple Pay'),
            findsOneWidget,
            reason: query,
          );
        }

        await tester.enterText(find.byType(CupertinoSearchTextField).first, '');
        await tester.pump();

        // Switch to Health tab -> HealthActivityScreen is mounted cleanly.
        await tester.tap(
          find.descendant(
            of: find.byType(LiquidGlassTabBar),
            matching: find.text('Health'),
          ),
        );
        await tester.pumpAndSettle();
        expect(find.byType(HealthActivityScreen), findsOneWidget);
        expect(tester.takeException(), isNull);

        await tester.pumpWidget(const SizedBox());
        bridge.dispose();
      },
    );

    testWidgets(
      'MainNavigationScreen preserves MyWatch navigation stack when nativeFaces toggles',
      tags: ['widget'],
      (tester) async {
        await tester.runAsync(NativeGalleryCollections.load);
        final transport = FakeBridgeTransport();
        final bridge = WatchBridgeService(transport: transport);
        final storage = SettingsStorage(await SharedPreferences.getInstance());
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        final connection = WatchConnectionProvider(bridge: bridge);

        await tester.pumpWidget(
          MultiProvider(
            providers: [
              ChangeNotifierProvider<WatchProvider>.value(value: provider),
              ChangeNotifierProvider<WatchConnectionProvider>.value(
                value: connection,
              ),
            ],
            child: const AppleWatchCompanionApp(),
          ),
        );
        await tester.pump(const Duration(milliseconds: 200));

        await tester.tap(find.text('All Watches'));
        await tester.pumpAndSettle();
        expect(find.byType(WatchConnectionScreen), findsOneWidget);

        // Flip nativeFaces false -> true -> false while pushed inside MyWatchTab.
        transport.publishConnection({
          'bridgeAvailable': true,
          'features': {'nativeFaces': true, 'watchSettings': true},
        });
        await tester.pump();
        expect(find.byType(WatchConnectionScreen), findsOneWidget);

        transport.publishConnection({
          'bridgeAvailable': true,
          'features': {'nativeFaces': false, 'watchSettings': true},
        });
        await tester.pump();
        expect(find.byType(WatchConnectionScreen), findsOneWidget);
        expect(tester.takeException(), isNull);

        await tester.pumpWidget(const SizedBox());
        await tester.pump();
        connection.dispose();
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    testWidgets(
      'MainNavigationScreen survives nativeFaces toggling true -> false -> true on Discover tab',
      tags: ['widget'],
      (tester) async {
        final transport = FakeBridgeTransport(
          onInvoke: (method, arguments) async => {'status': 'APPLIED'},
        );
        final bridge = WatchBridgeService(transport: transport);
        final storage = SettingsStorage(await SharedPreferences.getInstance());
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        final connection = WatchConnectionProvider(bridge: bridge);

        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'features': {'nativeFaces': true, 'watchSettings': true},
        });

        await tester.pumpWidget(
          MultiProvider(
            providers: [
              ChangeNotifierProvider<WatchProvider>.value(value: provider),
              ChangeNotifierProvider<WatchConnectionProvider>.value(
                value: connection,
              ),
            ],
            child: const AppleWatchCompanionApp(),
          ),
        );
        await tester.pump(const Duration(milliseconds: 200));

        // Navigate to Discover (index 2 when Face Gallery tab is shown).
        await tester.tap(find.text('Discover'));
        await tester.pumpAndSettle();
        expect(find.text('WATCH COMPANION'), findsOneWidget);

        // Hide Face Gallery while on index 2 -> controller must rebuild cleanly at index 1 without RangeError.
        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'features': {'nativeFaces': false, 'watchSettings': true},
        });
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(
          tester
              .widget<LiquidGlassTabBar>(find.byType(LiquidGlassTabBar))
              .items,
          hasLength(2),
        );
        expect(find.text('WATCH COMPANION'), findsOneWidget);

        // Show Face Gallery again -> Discover stays stable without throwing.
        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'features': {'nativeFaces': true, 'watchSettings': true},
        });
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(
          tester
              .widget<LiquidGlassTabBar>(find.byType(LiquidGlassTabBar))
              .items,
          hasLength(3),
        );

        await tester.pumpWidget(const SizedBox());
        await tester.pump();
        connection.dispose();
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    testWidgets(
      'MainNavigationScreen repeat-tap pops active tab back to root',
      tags: ['widget'],
      (tester) async {
        final prefs = await SharedPreferences.getInstance();
        final bridge = WatchBridgeService(
          events: Stream.multi(
            (c) => c.add({
              'type': 'connection',
              'data': {
                'features': {'watchSettings': true, 'telemetry': true},
              },
            }),
          ),
        );
        await tester.pumpWidget(
          MultiProvider(
            providers: [
              ChangeNotifierProvider(
                create: (_) => WatchProvider(
                  storage: SettingsStorage(prefs),
                  bridge: bridge,
                  apiService: NoNetworkWatchFaceApi(),
                ),
              ),
              ChangeNotifierProvider(
                create: (_) => WatchConnectionProvider(bridge: bridge),
              ),
            ],
            child: CupertinoApp(
              locale: const Locale('en'),
              localizationsDelegates: _delegates,
              supportedLocales: Strings.supportedLocales,
              home: const MainNavigationScreen(),
            ),
          ),
        );
        await tester.pumpAndSettle();
        await tester.tap(find.text('General'));
        await tester.pumpAndSettle();
        expect(find.text('About'), findsOneWidget);

        // Repeat-tap active My Watch tab pops nested General screen back to root.
        await tester.tap(find.text('My Watch').last);
        await tester.pumpAndSettle();
        expect(find.text('About'), findsNothing);
        expect(find.text('General'), findsOneWidget);

        await tester.pumpWidget(const SizedBox());
        bridge.dispose();
      },
    );

    testWidgets(
      'DiscoverTab wires live screens and WatchDiagnosticsScreen filters journal + shows features',
      tags: ['widget'],
      (tester) async {
        final transport = FakeBridgeTransport();
        final bridge = WatchBridgeService(transport: transport);
        final storage = SettingsStorage(await SharedPreferences.getInstance());
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        final connection = WatchConnectionProvider(bridge: bridge);

        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'features': {
            'nativeFaces': true,
            'watchSettings': true,
            'notificationRelay': true,
          },
          'bridgeJournal': 'ALPHA first line\nBETA error occurred',
        });

        await tester.pumpWidget(
          MultiProvider(
            providers: [
              ChangeNotifierProvider<WatchProvider>.value(value: provider),
              ChangeNotifierProvider<WatchConnectionProvider>.value(
                value: connection,
              ),
            ],
            child: const CupertinoApp(home: DiscoverTab()),
          ),
        );
        await tester.pump();
        await tester.pump();

        await tester.tap(find.text('Gestures & Controls'));
        await tester.pumpAndSettle();
        expect(find.byType(GestureGuideScreen), findsOneWidget);
        expect(find.text('Apple Watch Controls'), findsOneWidget);
        await tester.tap(find.byType(LiquidGlassBackButton));
        await tester.pumpAndSettle();

        await tester.tap(find.text('Notification Mirroring'));
        await tester.pumpAndSettle();
        expect(find.byType(NotificationsScreen), findsOneWidget);
        await tester.tap(find.byType(LiquidGlassBackButton));
        await tester.pumpAndSettle();

        await tester.tap(find.text('HAL Support & Diagnostics'));
        await tester.pumpAndSettle();
        expect(find.byType(WatchDiagnosticsScreen), findsOneWidget);
        expect(find.byType(WatchFeaturesPanel), findsOneWidget);

        await tester.scrollUntilVisible(
          find.byType(SelectableText),
          300,
          scrollable: find.byType(Scrollable).last,
        );
        expect(
          tester.widget<SelectableText>(find.byType(SelectableText)).data,
          contains('ALPHA first line'),
        );

        await tester.enterText(find.byType(CupertinoSearchTextField), 'beta');
        await tester.pump();
        final filteredText = tester
            .widget<SelectableText>(find.byType(SelectableText))
            .data!;
        expect(filteredText, isNot(contains('ALPHA first line')));
        expect(filteredText, contains('BETA error occurred'));

        await tester.pumpWidget(const SizedBox());
        await tester.pump();
        connection.dispose();
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );
  });
}
