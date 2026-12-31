@Tags(['widget'])
library;

import 'package:flutter/cupertino.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/providers/watch_connection_provider.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/main_navigation_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/health_activity_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/health_sharing_screen.dart';
import 'package:apple_watch_companion/services/app_launch_navigation.dart';
import 'package:apple_watch_companion/services/native_gallery_collections.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/liquid_glass_tab_bar.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_watch_face_api.dart';

const _delegates = <LocalizationsDelegate<dynamic>>[
  Strings.delegate,
  ...AppLocalizations.localizationsDelegates,
];

const _navigationChannel = MethodChannel(AppLaunchNavigation.channelName);

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    Strings.resetToDefault();
    AppLaunchNavigation.resetForTest();
  });

  tearDown(() {
    AppLaunchNavigation.resetForTest();
    Strings.resetToDefault();
  });

  List<MethodCall> mockPendingTab(
    String? pendingTab, {
    Object? throwError,
  }) {
    final calls = <MethodCall>[];
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(_navigationChannel, (call) async {
      calls.add(call);
      if (throwError != null) throw throwError;
      return call.method == 'getPendingTab' ? pendingTab : null;
    });
    addTearDown(
      () => messenger.setMockMethodCallHandler(_navigationChannel, null),
    );
    return calls;
  }

  Future<void> sendOpenTab(String tab) async {
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    final data = const StandardMethodCodec().encodeMethodCall(
      MethodCall('openTab', {'tab': tab}),
    );
    await messenger.handlePlatformMessage(
      AppLaunchNavigation.channelName,
      data,
      (_) {},
    );
  }

  Future<
    ({
      FakeBridgeTransport transport,
      WatchBridgeService bridge,
      WatchProvider provider,
      WatchConnectionProvider connection,
    })
  >
  pumpNavigationShell(WidgetTester tester) async {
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
    addTearDown(() async {
      connection.dispose();
      provider.dispose();
      bridge.dispose();
      await transport.close();
    });

    await tester.pumpWidget(
      MultiProvider(
        providers: [
          ChangeNotifierProvider.value(value: provider),
          ChangeNotifierProvider.value(value: connection),
        ],
        child: CupertinoApp(
          locale: const Locale('en'),
          localizationsDelegates: _delegates,
          supportedLocales: Strings.supportedLocales,
          home: const MainNavigationScreen(),
        ),
      ),
    );
    return (
      transport: transport,
      bridge: bridge,
      provider: provider,
      connection: connection,
    );
  }

  group('AppLaunchNavigation service', () {
    setUp(() {
      debugDefaultTargetPlatformOverride = TargetPlatform.android;
    });

    tearDown(() {
      debugDefaultTargetPlatformOverride = null;
    });

    test(
      'delivering to an active listener does not leave a stale pending tab',
      () async {
        final calls = mockPendingTab('health');
        final requests = <String>[];
        final subscription = AppLaunchNavigation.requests.listen(requests.add);
        addTearDown(subscription.cancel);

        await AppLaunchNavigation.consumeInitialTab();
        await pumpEventQueue();

        expect(calls.map((c) => c.method), ['getPendingTab']);
        expect(requests, ['health']);
        expect(AppLaunchNavigation.takePendingTab(), isNull);
      },
    );

    test('buffers request when no listener is subscribed yet', () async {
      mockPendingTab('health');
      await AppLaunchNavigation.consumeInitialTab();
      expect(AppLaunchNavigation.takePendingTab(), 'health');
      expect(AppLaunchNavigation.takePendingTab(), isNull);
    });

    test('ignores unknown tabs and handles live openTab messages', () async {
      AppLaunchNavigation.ensureInitialized();
      final requests = <String>[];
      final subscription = AppLaunchNavigation.requests.listen(requests.add);
      addTearDown(subscription.cancel);

      await sendOpenTab('health');
      await sendOpenTab('discover');
      await sendOpenTab('../health');
      await pumpEventQueue();

      expect(requests, ['health']);
      expect(AppLaunchNavigation.takePendingTab(), isNull);
    });

    test('catches MissingPluginException and PlatformException', () async {
      await expectLater(AppLaunchNavigation.consumeInitialTab(), completes);
      mockPendingTab(null, throwError: PlatformException(code: 'ERR'));
      await expectLater(AppLaunchNavigation.consumeInitialTab(), completes);
    });

    test('does not call the channel on non-Android platforms', () async {
      debugDefaultTargetPlatformOverride = TargetPlatform.macOS;
      final calls = mockPendingTab('health');
      await AppLaunchNavigation.consumeInitialTab();
      expect(calls, isEmpty);
    });
  });

  group('MainNavigationScreen launch tab routing', () {
    testWidgets(
      'cold-start consumeInitialTab waits for features.known then opens Health',
      (tester) async {
        mockPendingTab('health');
        final env = await pumpNavigationShell(tester);
        await tester.pump();

        expect(find.byType(HealthActivityScreen), findsNothing);

        env.transport.publishConnection({
          'connected': true,
          'hasPair': true,
          'pairId': 'pair-health',
          'features': {'health': true, 'nativeFaces': true},
        });
        await tester.pumpAndSettle();

        expect(find.byType(HealthActivityScreen), findsOneWidget);
        await tester.pumpWidget(const SizedBox());
      },
      variant: TargetPlatformVariant.only(TargetPlatform.android),
    );

    testWidgets(
      'cold-start consumeInitialTab with immediate features.known opens Health',
      (tester) async {
        mockPendingTab('health');
        await tester.runAsync(NativeGalleryCollections.load);
        final transport = FakeBridgeTransport();
        final bridge = WatchBridgeService(transport: transport);
        transport.publishConnection({
          'connected': true,
          'hasPair': true,
          'pairId': 'pair-health',
          'features': {'health': true, 'nativeFaces': true},
        });
        await tester.runAsync(
          () => Future<void>.delayed(const Duration(milliseconds: 10)),
        );
        final storage = SettingsStorage(await SharedPreferences.getInstance());
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        final connection = WatchConnectionProvider(bridge: bridge);
        addTearDown(() async {
          connection.dispose();
          provider.dispose();
          bridge.dispose();
          await transport.close();
        });

        await tester.pumpWidget(
          MultiProvider(
            providers: [
              ChangeNotifierProvider.value(value: provider),
              ChangeNotifierProvider.value(value: connection),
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
        expect(find.byType(HealthActivityScreen), findsOneWidget);
        await tester.pumpWidget(const SizedBox());
      },
      variant: TargetPlatformVariant.only(TargetPlatform.android),
    );

    testWidgets(
      'pre-queued tab in initState is consumed via takePendingTab and opens Health',
      (tester) async {
        mockPendingTab(null);
        // Queue BEFORE MainNavigationScreen mounts.
        AppLaunchNavigation.requestTab('health');

        final env = await pumpNavigationShell(tester);
        expect(AppLaunchNavigation.takePendingTab(), isNull);
        expect(find.byType(HealthActivityScreen), findsNothing);

        env.transport.publishConnection({
          'connected': true,
          'hasPair': true,
          'pairId': 'pair-health',
          'features': {'health': true, 'nativeFaces': true},
        });
        await tester.pumpAndSettle();

        expect(find.byType(HealthActivityScreen), findsOneWidget);
        await tester.pumpWidget(const SizedBox());
      },
      variant: TargetPlatformVariant.only(TargetPlatform.android),
    );

    testWidgets(
      'warm-start openTab switches to Health and pops nested Health routes back to root',
      (tester) async {
        mockPendingTab(null);
        final env = await pumpNavigationShell(tester);
        await tester.pump();
        env.transport.publishConnection({
          'connected': true,
          'hasPair': true,
          'pairId': 'pair-health',
          'features': {'health': true, 'nativeFaces': true},
          'healthConnectAvailable': true,
        });
        await tester.pumpAndSettle();
        expect(find.byType(HealthActivityScreen), findsNothing);

        await sendOpenTab('health');
        await tester.pumpAndSettle();
        expect(find.byType(HealthActivityScreen), findsOneWidget);

        await tester.tap(find.byIcon(CupertinoIcons.gear).first);
        await tester.pumpAndSettle();
        expect(find.byType(HealthSharingScreen), findsOneWidget);

        await sendOpenTab('health');
        await tester.pumpAndSettle();
        expect(find.byType(HealthSharingScreen), findsNothing);
        expect(find.byType(HealthActivityScreen), findsOneWidget);
        await tester.pumpWidget(const SizedBox());
      },
      variant: TargetPlatformVariant.only(TargetPlatform.android),
    );

    testWidgets(
      'manual tab tap cancels pending launch request before capabilities resolve',
      (tester) async {
        mockPendingTab('health');
        final env = await pumpNavigationShell(tester);
        await tester.pump();

        // User manually taps Discover while features are still unknown.
        await tester.tap(
          find.descendant(
            of: find.byType(LiquidGlassTabBar),
            matching: find.text('Discover'),
          ),
        );
        await tester.pump();
        expect(find.text('WATCH COMPANION'), findsOneWidget);

        // Now capabilities arrive: user must stay on Discover, NOT be yanked to Health!
        env.transport.publishConnection({
          'connected': true,
          'hasPair': true,
          'pairId': 'pair-health',
          'features': {'health': true, 'nativeFaces': true},
        });
        await tester.pumpAndSettle();
        expect(find.text('WATCH COMPANION'), findsOneWidget);
        expect(find.byType(HealthActivityScreen), findsNothing);
        await tester.pumpWidget(const SizedBox());
      },
      variant: TargetPlatformVariant.only(TargetPlatform.android),
    );

    testWidgets(
      'ignores Health request when health capability is disabled and ignores unknown tabs',
      (tester) async {
        mockPendingTab('health');
        final env = await pumpNavigationShell(tester);
        await tester.pump();

        env.transport.publishConnection({
          'connected': true,
          'hasPair': true,
          'pairId': 'pair-no-health',
          'features': {'health': false, 'nativeFaces': true},
        });
        await tester.pumpAndSettle();
        expect(find.byType(HealthActivityScreen), findsNothing);

        await sendOpenTab('discover');
        await tester.pumpAndSettle();
        expect(find.text('WATCH COMPANION'), findsNothing);
        await tester.pumpWidget(const SizedBox());
      },
      variant: TargetPlatformVariant.only(TargetPlatform.android),
    );
  });
}
