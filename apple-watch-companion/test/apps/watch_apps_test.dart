import 'dart:async';
import 'dart:convert';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/watch_app_catalog.dart';
import 'package:apple_watch_companion/models/watch_connection_state.dart';
import 'package:apple_watch_companion/models/watch_features.dart';
import 'package:apple_watch_companion/screens/my_watch/installed_apps_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/my_watch_sections.dart';
import 'package:apple_watch_companion/services/companion_platform.dart';
import 'package:apple_watch_companion/services/rust/rust_bridge_transport.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_core_api.dart';
import '../support/test_app.dart';

const _pair = '11111111-1111-4111-8111-111111111111';
const _pairB = '55555555-5555-4555-8555-555555555555';
const _epoch = '22222222-2222-4222-8222-222222222222';
const _epochB = '66666666-6666-4666-8666-666666666666';
const _reqId = '33333333-3333-4333-8333-333333333333';
const _reqId2 = '44444444-4444-4444-8444-444444444444';

Map<String, dynamic> _sampleCatalogJson({
  String pair = _pair,
  String epoch = _epoch,
  int revision = 3,
  int observedAt = 1750000000000,
  bool reunionComplete = true,
  bool appInfoComplete = true,
  bool removabilityObserved = true,
  bool availableSystemAppsObserved = true,
  bool canUninstallUser = true,
  bool canReinstallCalc = true,
  int userRemovability = 1,
  bool userPlaceholder = false,
}) => {
  'version': 1,
  'pair': pair,
  'epoch': epoch,
  'revision': revision,
  'observedAt': observedAt,
  'reunionComplete': reunionComplete,
  'appInfoComplete': appInfoComplete,
  'removabilityObserved': removabilityObserved,
  'availableSystemAppsObserved': availableSystemAppsObserved,
  'installed': [
    {
      'bundleId': 'com.example.runner',
      'name': 'Trail Runner',
      'localizedNames': {
        '': 'Trail Runner',
        'ru': 'Бегун',
        'zh-Hans': '越野跑',
        'ko': '트레일 러너',
      },
      'shortVersion': '2.4',
      'bundleVersion': '240',
      'appType': 2,
      'appMode': 3,
      'companionBundleId': 'com.example.runner.phone',
      'removability': userRemovability,
      'canUninstall': canUninstallUser,
      'placeholder': userPlaceholder,
      'beta': false,
      'profileValidated': true,
    },
    {
      'bundleId': 'com.apple.NanoPhone',
      'name': 'Phone',
      'localizedNames': {'ru': 'Телефон'},
      'shortVersion': '1.0',
      'appType': 1,
      'appMode': 3,
      'removability': 3,
      'canUninstall': false,
      'placeholder': false,
      'beta': false,
      'profileValidated': false,
    },
  ],
  'availableSystem': [
    {
      'bundleId': 'com.apple.NanoCalculator',
      'name': 'Calculator',
      'localizedNames': {'ru': 'Калькулятор', 'zh-Hans': '计算器', 'ko': '계산기'},
      'shortVersion': '1.0',
      'appType': 1,
      'appMode': 3,
      'canReinstall': canReinstallCalc,
    },
  ],
};

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('WatchAppCatalog model & WatchFeatures', () {
    test('parses Android JSON string and Desktop map, enforces fail-closed invariants and locales', () {
      final rawMap = _sampleCatalogJson();
      final fromAndroid = WatchAppCatalog.fromBridgeResponse({
        'status': 'OK',
        'watchAppsJson': jsonEncode(rawMap),
        'watchAppsLive': true,
      });
      final fromDesktop = WatchAppCatalog.fromBridgeResponse({
        'status': 'OK',
        'watchApps': rawMap,
        'watchAppsLive': true,
      });
      expect(fromAndroid, isNotNull);
      expect(fromAndroid, equals(fromDesktop));
      expect(fromAndroid!.live, isTrue);
      expect(fromAndroid.complete, isTrue);
      expect(fromAndroid.canUninstallApp('com.example.runner'), isTrue);
      expect(fromAndroid.canUninstallApp('com.apple.NanoPhone'), isFalse);
      expect(
        fromAndroid.canReinstallSystemApp('com.apple.NanoCalculator'),
        isTrue,
      );

      final runner = fromAndroid.findInstalled('com.example.runner')!;
      expect(runner.resolvedName(const Locale('en')), 'Trail Runner');
      expect(runner.resolvedName(const Locale('ru')), 'Бегун');
      expect(runner.resolvedName(const Locale('zh')), '越野跑');
      expect(runner.resolvedName(const Locale('ko')), '트레일 러너');

      // Offline response forces all action flags to false.
      final offline = WatchAppCatalog.fromBridgeResponse({
        'status': 'OK',
        'watchApps': rawMap,
        'watchAppsLive': false,
      });
      expect(offline, isNotNull);
      expect(offline!.live, isFalse);
      expect(offline.canUninstallApp('com.example.runner'), isFalse);
      expect(
        offline.canReinstallSystemApp('com.apple.NanoCalculator'),
        isFalse,
      );

      // Fail-closed invariant violations return null.
      expect(
        WatchAppCatalog.fromJsonMap(
          _sampleCatalogJson(
            removabilityObserved: false,
            canUninstallUser: true,
          ),
          live: true,
        ),
        isNull,
      );
      expect(
        WatchAppCatalog.fromJsonMap(
          _sampleCatalogJson(userRemovability: 2, canUninstallUser: true),
          live: true,
        ),
        isNull,
      );
      expect(
        WatchAppCatalog.fromJsonMap(
          _sampleCatalogJson(userPlaceholder: true, canUninstallUser: true),
          live: true,
        ),
        isNull,
      );
      expect(
        WatchAppCatalog.fromJsonMap(
          _sampleCatalogJson(
            availableSystemAppsObserved: false,
            canReinstallCalc: true,
          ),
          live: true,
        ),
        isNull,
      );
      expect(
        WatchAppCatalog.fromJsonMap(
          _sampleCatalogJson(
            reunionComplete: false,
            availableSystemAppsObserved: true,
            canReinstallCalc: true,
          ),
          live: true,
        ),
        isNull,
      );

      // reunionComplete: false with canReinstall: false parses cleanly and keeps complete == false.
      final incompleteReunion = WatchAppCatalog.fromJsonMap(
        _sampleCatalogJson(
          reunionComplete: false,
          canUninstallUser: false,
          canReinstallCalc: false,
        ),
        live: true,
      );
      expect(incompleteReunion, isNotNull);
      expect(incompleteReunion!.complete, isFalse);
      expect(
        incompleteReunion.canReinstallSystemApp('com.apple.NanoCalculator'),
        isFalse,
      );

      // Older watchOS without T=31/T=35 still reports complete == true when reunion & appInfo finish.
      final olderWatchOs = WatchAppCatalog.fromJsonMap(
        _sampleCatalogJson(
          reunionComplete: true,
          appInfoComplete: true,
          removabilityObserved: false,
          availableSystemAppsObserved: false,
          canUninstallUser: false,
          canReinstallCalc: false,
        ),
        live: true,
      );
      expect(olderWatchOs, isNotNull);
      expect(olderWatchOs!.complete, isTrue);

      // WatchAppActionError enforces strict action allowlist and rejects control characters.
      expect(
        WatchAppActionError.parse({
          'bundleId': 'com.example.runner',
          'action': 'uninstall',
          'code': 17,
          'domain': 'ACXErrorDomain',
        })?.action,
        'uninstall',
      );
      expect(
        WatchAppActionError.parse({
          'action': 'install',
          'code': 5,
        })?.action,
        'install',
      );
      for (final badAction in [
        'delete',
        'refresh',
        'UNINSTALL',
        '',
        ' install ',
        'install\n',
      ]) {
        expect(
          WatchAppActionError.parse({'action': badAction, 'code': 1}),
          isNull,
          reason: 'invalid action "$badAction" must be rejected',
        );
      }
      for (final badDomain in ['ACX\nDomain', 'ACX\x00Domain', 'ACX\x7fDomain']) {
        expect(
          WatchAppActionError.parse({
            'action': 'uninstall',
            'code': 1,
            'domain': badDomain,
          }),
          isNull,
          reason: 'control char in domain must be rejected',
        );
      }

      // Locale('zh') prefers 'zh' before 'zh-hant' when no script/country is specified.
      const zhPriorityApp = WatchAppInfo(
        bundleId: 'com.apple.NanoClock',
        name: 'Clock',
        localizedNames: {'zh': '时钟', 'zh-Hant': '時鐘'},
      );
      expect(zhPriorityApp.resolvedName(const Locale('zh')), '时钟');
      expect(zhPriorityApp.resolvedName(const Locale('zh', 'TW')), '時鐘');
      const zhHansApp = WatchAppInfo(
        bundleId: 'com.apple.NanoClock',
        name: 'Clock',
        localizedNames: {'zh-Hans': '简体时钟', 'zh': '时钟', 'zh-Hant': '時鐘'},
      );
      expect(zhHansApp.resolvedName(const Locale('zh')), '简体时钟');
      expect(zhHansApp.resolvedName(const Locale('zh', 'TW')), '時鐘');
    });

    test('WatchFeatures maps all 4 Watch Apps commands to appManagement and WatchConnectionState detects metadata changes', () {
      for (final method in [
        'getWatchApps',
        'refreshWatchApps',
        'uninstallWatchApp',
        'installSystemWatchApp',
      ]) {
        expect(WatchFeatures.featureForCommand(method), 'appManagement');
      }

      final stateA = WatchConnectionState.fromBridge({
        'connected': true,
        'features': {'appManagement': true},
        'watchAppsObservedAt': 1000,
        'watchAppsRevision': 1,
        'watchAppsCount': 5,
        'watchAppsAvailableSystemCount': 1,
        'watchAppsRemovabilityObserved': true,
        'watchAppsComplete': true,
        'watchAppsPair': _pair,
        'watchAppsEpoch': _epoch,
      });
      final stateB = WatchConnectionState.fromBridge({
        'connected': true,
        'features': {'appManagement': true},
        'watchAppsObservedAt': 2000,
        'watchAppsRevision': 2,
        'watchAppsCount': 4,
        'watchAppsAvailableSystemCount': 1,
        'watchAppsRemovabilityObserved': true,
        'watchAppsComplete': true,
        'watchAppsPair': _pair,
        'watchAppsEpoch': _epoch,
      });
      expect(stateA.sameUiState(stateB), isFalse);
      expect(stateA.watchApps.installedCount, 5);
      expect(stateB.watchApps.installedCount, 4);
    });
  });

  group('RustBridgeTransport Watch Apps caching & gating', () {
    test('caches getWatchApps by (pair, epoch, seq, live), supports offline read, and rejects TOCTOU/invalid bundleId', () async {
      var getAppsCalls = 0;
      final api = FakeCoreApi(
        initialState: {
          'apiVersion': 1,
          'epoch': 1,
          'phase': 'OPERATIONAL',
          'adapterState': 'POWERED_ON',
          'pairId': _pair,
          'watchReady': true,
          'faceEpoch': _epoch,
          'watchAppsSeq': 1,
          'watchAppsObservedAt': 1750000000000,
          'watchAppsRevision': 3,
          'watchAppsCount': 2,
          'watchAppsAvailableSystemCount': 1,
          'watchAppsRemovabilityObserved': true,
          'watchAppsComplete': true,
          'watchAppsPair': _pair,
          'watchAppsEpoch': _epoch,
          'capabilities': {
            'platform': 'linux',
            'operationalIds': true,
            'features': {'appManagement': true},
          },
        },
      );
      api.onCommand = (request) {
        final method = request['method'];
        if (method == 'getWatchApps') {
          getAppsCalls++;
          final isLive = api.state['watchReady'] == true;
          return {
            'status': 'OK',
            'watchApps': _sampleCatalogJson(
              canUninstallUser: isLive,
              canReinstallCalc: isLive,
            ),
            'watchAppsLive': isLive,
            'watchAppsSeq': api.state['watchAppsSeq'],
            'watchAppsRevision': 3,
            'watchAppsObservedAt': 1750000000000,
          };
        }
        if (method == 'refreshWatchApps' ||
            method == 'uninstallWatchApp' ||
            method == 'installSystemWatchApp') {
          return {'status': 'QUEUED', 'requestId': _reqId};
        }
        return null;
      };

      final transport = RustBridgeTransport(api, pollInterval: null);
      final bridge = WatchBridgeService(
        transport: transport,
        platform: CompanionPlatform.desktop,
      );
      addTearDown(bridge.dispose);
      await Future<void>.delayed(Duration.zero);

      expect(bridge.connectionState.features.appManagement, isTrue);
      expect(bridge.connectionState.watchApps.installedCount, 2);

      // Two calls with unchanged seq hit cache (only 1 core call).
      final first = await bridge.getWatchApps();
      final second = await bridge.getWatchApps();
      expect(first, isNotNull);
      expect(second, equals(first));
      expect(getAppsCalls, 1);

      // Incrementing watchAppsSeq invalidates cache.
      api.state['watchAppsSeq'] = 2;
      transport.refresh();
      await Future<void>.delayed(Duration.zero);
      await bridge.getWatchApps();
      expect(getAppsCalls, 2);

      // Valid mutations forward pairId, epoch, bundleId.
      final uninstall = await bridge.uninstallWatchApp('com.example.runner');
      expect(uninstall.status, 'QUEUED');
      expect(uninstall.requestId, _reqId);
      expect(api.commands.last, {
        'method': 'uninstallWatchApp',
        'pairId': _pair,
        'epoch': _epoch,
        'bundleId': 'com.example.runner',
      });

      final install = await bridge.installSystemWatchApp(
        'com.apple.NanoCalculator',
      );
      expect(install.status, 'QUEUED');
      expect(api.commands.last, {
        'method': 'installSystemWatchApp',
        'pairId': _pair,
        'epoch': _epoch,
        'bundleId': 'com.apple.NanoCalculator',
      });

      // Invalid bundleId rejected before hitting core.
      final callsBeforeBad = api.commands.length;
      expect(
        (await bridge.uninstallWatchApp('../evil')).status,
        'REJECTED',
      );
      expect(api.commands.length, callsBeforeBad);

      // TOCTOU epoch change across refresh rejects uninstall.
      api.state['watchAppsEpoch'] = _epochB;
      api.state['faceEpoch'] = _epochB;
      expect(
        await transport.invoke('uninstallWatchApp', {
          'pairId': _pair,
          'epoch': _epoch,
          'bundleId': 'com.example.runner',
        }),
        {'status': 'UNAVAILABLE'},
      );

      // Offline read with hasPair still succeeds with watchAppsLive: false, while mutations reject.
      api.state['watchReady'] = false;
      api.state['phase'] = 'IDLE';
      api.state['watchAppsSeq'] = 3;
      transport.refresh();
      await Future<void>.delayed(Duration.zero);
      final offlineCatalog = await bridge.getWatchApps();
      expect(offlineCatalog, isNotNull);
      expect(offlineCatalog!.live, isFalse);
      expect(offlineCatalog.canUninstallApp('com.example.runner'), isFalse);
      expect(
        (await bridge.uninstallWatchApp('com.example.runner')).status,
        'UNAVAILABLE',
      );

      // unpairWatch invalidates cache.
      api.state['pairId'] = _pairB;
      await transport.invoke('unpairWatch', {'pairId': _pair});
      expect(api.commands.last['method'], 'unpairWatch');
    });
  });

  group('InstalledAppsScreen & MyWatchSettingsGroups UI', () {
    testWidgets(
      'renders User, Built-in, and Available System apps, gates uninstall on removability & confirmation, and handles install',
      tags: ['widget'],
      (tester) async {
        final invocations = <(String, Map<String, dynamic>?)>[];
        late FakeBridgeTransport transport;
        transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            invocations.add((method, args));
            if (method == 'getWatchApps') {
              return {
                'status': 'OK',
                'watchAppsJson': jsonEncode(_sampleCatalogJson()),
                'watchAppsLive': true,
              };
            }
            if (method == 'uninstallWatchApp' ||
                method == 'installSystemWatchApp' ||
                method == 'refreshWatchApps') {
              return {'status': 'QUEUED', 'requestId': _reqId};
            }
            return {'status': 'QUEUED'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const InstalledAppsScreen(),
          transport: transport,
          initialConnection: {
            'bridgeAvailable': true,
            'identityKnown': true,
            'connected': true,
            'hasPair': true,
            'pairId': _pair,
            'watchAppsObservedAt': 1750000000000,
            'watchAppsRevision': 3,
            'watchAppsCount': 2,
            'watchAppsAvailableSystemCount': 1,
            'watchAppsRemovabilityObserved': true,
            'watchAppsComplete': true,
            'watchAppsPair': _pair,
            'watchAppsEpoch': _epoch,
            'features': {'appManagement': true},
          },
          locale: const Locale('en'),
        );

        final s = Strings.current;
        expect(find.text('Trail Runner'), findsOneWidget);
        expect(find.text('Phone'), findsOneWidget);
        expect(find.text('Calculator'), findsOneWidget);
        expect(find.text(s.watchAppsInstallButton), findsOneWidget);

        // Tap Install on available system app.
        await tester.tap(find.text(s.watchAppsInstallButton));
        await tester.pump();
        expect(
          invocations.any(
            (e) =>
                e.$1 == 'installSystemWatchApp' &&
                e.$2?['bundleId'] == 'com.apple.NanoCalculator',
          ),
          isTrue,
        );
        transport.publishOperation({
          'requestId': _reqId,
          'status': 'APP_RESPONSE_RECEIVED',
        });
        await tester.pumpAndSettle();

        // Open non-removable built-in app detail: no Uninstall button shown!
        await tester.tap(find.text('Phone'));
        await tester.pumpAndSettle();
        expect(find.text('com.apple.NanoPhone'), findsOneWidget);
        expect(find.text(s.watchAppsUninstallButton), findsNothing);
        expect(find.text(s.watchAppsCannotBeRemoved), findsOneWidget);
        await tester.tap(find.byIcon(CupertinoIcons.chevron_back));
        await tester.pumpAndSettle();

        // Open removable user app detail: Uninstall button shown and requires dialog confirmation.
        await tester.tap(find.text('Trail Runner'));
        await tester.pumpAndSettle();
        expect(find.text('com.example.runner'), findsOneWidget);
        expect(find.text(s.watchAppsUninstallButton), findsOneWidget);

        await tester.tap(find.text(s.watchAppsUninstallButton));
        await tester.pumpAndSettle();
        expect(find.byType(CupertinoAlertDialog), findsOneWidget);
        await tester.tap(find.text(s.watchAppsUninstallConfirmAction));
        await tester.pump();

        expect(
          invocations.any(
            (e) =>
                e.$1 == 'uninstallWatchApp' &&
                e.$2?['bundleId'] == 'com.example.runner',
          ),
          isTrue,
        );
      },
    );

    testWidgets(
      'offline cached catalog renders read-only banner without Install or Uninstall buttons',
      tags: ['widget'],
      (tester) async {
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchApps') {
              return {
                'status': 'OK',
                'watchAppsJson': jsonEncode(_sampleCatalogJson()),
                'watchAppsLive': false,
              };
            }
            return {'status': 'UNAVAILABLE'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const InstalledAppsScreen(),
          transport: transport,
          initialConnection: {
            'bridgeAvailable': true,
            'identityKnown': true,
            'connected': false,
            'hasPair': true,
            'pairId': _pair,
            'features': {'appManagement': true},
          },
          locale: const Locale('en'),
        );

        final s = Strings.current;
        expect(find.text(s.watchAppsOfflineBanner), findsOneWidget);
        expect(find.text('Trail Runner'), findsOneWidget);
        expect(find.text('Calculator'), findsOneWidget);
        expect(find.text(s.watchAppsInstallButton), findsNothing);

        await tester.tap(find.text('Trail Runner'));
        await tester.pumpAndSettle();
        expect(find.text(s.watchAppsUninstallButton), findsNothing);
        expect(find.text(s.watchAppsOfflineCannotModify), findsOneWidget);
      },
    );

    testWidgets(
      'MyWatchSettingsGroups and MyWatchSettingsSearchResults render Installed Apps when appManagement is enabled',
      tags: ['widget'],
      (tester) async {
        Widget? pushed;
        final connection = WatchConnectionState.fromBridge({
          'connected': true,
          'features': {'appManagement': true},
          'watchAppsObservedAt': 1750000000000,
          'watchAppsRevision': 2,
          'watchAppsCount': 14,
          'watchAppsAvailableSystemCount': 1,
          'watchAppsRemovabilityObserved': true,
          'watchAppsComplete': true,
          'watchAppsPair': _pair,
          'watchAppsEpoch': _epoch,
        });

        await tester.pumpWidget(
          CupertinoApp(
            localizationsDelegates: const [
              Strings.delegate,
              ...AppLocalizations.localizationsDelegates,
            ],
            supportedLocales: Strings.supportedLocales,
            locale: const Locale('en'),
            home: CupertinoPageScaffold(
              child: ListView(
                children: [
                  MyWatchSettingsGroups(
                    connection: connection,
                    updateBadge: false,
                    onPushScreen: (w) => pushed = w,
                  ),
                  MyWatchSettingsSearchResults(
                    connection: connection,
                    query: 'uninstall',
                    onOpenConnection: () {},
                    onOpenFaceLibrary: () {},
                    onPushScreen: (w) => pushed = w,
                  ),
                ],
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        final s = Strings.current;
        expect(find.text(s.installedAppsTitle), findsNWidgets(2));
        expect(find.text('14'), findsOneWidget);
        await tester.tap(find.text(s.installedAppsTitle).first);
        await tester.pump();
        expect(pushed, isA<InstalledAppsScreen>());
      },
    );

    testWidgets(
      'WatchProvider downgrades catalog to offline on disconnect, refreshes on revision bump, and clears on unpair/clearLocalPairing',
      tags: ['unit'],
      (tester) async {
        var revision = 3;
        var getCalls = 0;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchApps') {
              getCalls++;
              return {
                'status': 'OK',
                'watchAppsJson': jsonEncode(_sampleCatalogJson(revision: revision)),
                'watchAppsLive': true,
              };
            }
            if (method == 'unpairWatch') {
              return {'status': 'APPLIED'};
            }
            return {'status': 'QUEUED'};
          },
        );
        final harness = await pumpWithWatchProviders(
          tester,
          const SizedBox(),
          transport: transport,
          initialConnection: {
            'bridgeAvailable': true,
            'identityKnown': true,
            'connected': true,
            'hasPair': true,
            'pairId': _pair,
            'watchAppsObservedAt': 1750000000000,
            'watchAppsRevision': 3,
            'watchAppsCount': 2,
            'watchAppsAvailableSystemCount': 1,
            'watchAppsRemovabilityObserved': true,
            'watchAppsComplete': true,
            'watchAppsPair': _pair,
            'watchAppsEpoch': _epoch,
            'features': {'appManagement': true},
          },
        );

        final loaded = await harness.provider.getWatchApps();
        expect(loaded, isNotNull);
        expect(loaded!.live, isTrue);
        expect(loaded.canUninstallApp('com.example.runner'), isTrue);
        expect(getCalls, 1);

        // Revision bump triggers automatic background refresh.
        revision = 4;
        transport.publishConnection({
          'bridgeAvailable': true,
          'identityKnown': true,
          'connected': true,
          'hasPair': true,
          'pairId': _pair,
          'watchAppsObservedAt': 1750000005000,
          'watchAppsRevision': 4,
          'watchAppsCount': 2,
          'watchAppsAvailableSystemCount': 1,
          'watchAppsRemovabilityObserved': true,
          'watchAppsComplete': true,
          'watchAppsPair': _pair,
          'watchAppsEpoch': _epoch,
          'features': {'appManagement': true},
        });
        await tester.pumpAndSettle();
        expect(getCalls, 2);
        expect(harness.provider.watchAppCatalog?.revision, 4);

        // Disconnect downgrades live catalog to read-only immediately.
        transport.publishConnection({
          'bridgeAvailable': true,
          'identityKnown': true,
          'connected': false,
          'hasPair': true,
          'pairId': _pair,
          'features': {'appManagement': true},
        });
        await tester.pumpAndSettle();
        expect(harness.provider.watchAppCatalog?.live, isFalse);
        expect(
          harness.provider.watchAppCatalog?.canUninstallApp('com.example.runner'),
          isFalse,
        );

        // clearLocalPairing clears cached catalog.
        await harness.provider.clearLocalPairing();
        expect(harness.provider.watchAppCatalog, isNull);

        // Re-populate then unpairWatch clears cached catalog.
        await harness.provider.getWatchApps(force: true);
        expect(harness.provider.watchAppCatalog, isNotNull);
        await harness.provider.unpairWatch();
        expect(harness.provider.watchAppCatalog, isNull);
      },
    );

    testWidgets(
      'WatchProvider does not spin-loop when getWatchApps returns null or stale snapshot, and recovers on metadata advance or reconnect',
      tags: ['unit'],
      (tester) async {
        var getCalls = 0;
        Map<String, dynamic> Function() responseBuilder = () => {
          'status': 'OK',
          'watchApps': null,
          'watchAppsLive': false,
        };
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchApps') {
              getCalls++;
              return responseBuilder();
            }
            return {'status': 'QUEUED'};
          },
        );
        Map<String, dynamic> connectedPayload({
          required int rev,
          int battery = 80,
          bool connected = true,
          bool observed = true,
        }) => {
          'bridgeAvailable': true,
          'identityKnown': true,
          'connected': connected,
          'hasPair': true,
          'pairId': _pair,
          'batteryLevel': battery,
          'aboutObservedAt': 1750000000000 + battery,
          if (connected && observed) ...{
            'watchAppsObservedAt': 1750000000000 + rev * 1000,
            'watchAppsRevision': rev,
            'watchAppsCount': 2,
            'watchAppsAvailableSystemCount': 1,
            'watchAppsRemovabilityObserved': true,
            'watchAppsComplete': true,
            'watchAppsPair': _pair,
            'watchAppsEpoch': _epoch,
          },
          'features': {'appManagement': true},
        };

        final harness = await pumpWithWatchProviders(
          tester,
          const SizedBox(),
          transport: transport,
          initialConnection: connectedPayload(rev: 3),
        );

        // 1. Bridge returns null -> records failure for (3, _epoch, true), zero spin loop.
        expect(await harness.provider.getWatchApps(force: true), isNull);
        await tester.pumpAndSettle();
        expect(getCalls, 1);

        // Unrelated connection update at same revision must NOT re-trigger fetch.
        transport.publishConnection(connectedPayload(rev: 3, battery: 79));
        await tester.pumpAndSettle();
        expect(getCalls, 1);

        // 2. Metadata advances to rev 4, but bridge returns STALE rev 3 -> fetches once and stops.
        responseBuilder = () => {
          'status': 'OK',
          'watchAppsJson': jsonEncode(_sampleCatalogJson(revision: 3)),
          'watchAppsLive': true,
        };
        transport.publishConnection(connectedPayload(rev: 4));
        await tester.pumpAndSettle();
        expect(getCalls, 2);
        expect(harness.provider.watchAppCatalog?.revision, 3);

        // Another unrelated update at rev 4 must NOT spin-loop!
        transport.publishConnection(connectedPayload(rev: 4, battery: 78));
        await tester.pumpAndSettle();
        expect(getCalls, 2);

        // 3. Reconnect clears failure and succeeds once bridge returns matching rev 4.
        responseBuilder = () => {
          'status': 'OK',
          'watchAppsJson': jsonEncode(_sampleCatalogJson(revision: 4)),
          'watchAppsLive': true,
        };
        transport.publishConnection(
          connectedPayload(rev: 4, connected: false, observed: false),
        );
        await tester.pumpAndSettle();
        transport.publishConnection(connectedPayload(rev: 4));
        await tester.pumpAndSettle();
        expect(getCalls, 3);
        expect(harness.provider.watchAppCatalog?.revision, 4);
        expect(harness.provider.watchAppCatalog?.live, isTrue);

        // 4. Metadata advances in flight (4 -> 5): first fetch returns target rev 4,
        //    finally schedules exactly one follow-up fetch that returns rev 5.
        final firstCompleter = Completer<Map<String, dynamic>>();
        var inFlightCall = 0;
        final transport2 = FakeBridgeTransport(
          onInvoke: (method, args) {
            if (method == 'getWatchApps') {
              inFlightCall++;
              if (inFlightCall == 1) return firstCompleter.future;
              return Future.value({
                'status': 'OK',
                'watchAppsJson': jsonEncode(_sampleCatalogJson(revision: 5)),
                'watchAppsLive': true,
              });
            }
            return Future.value({'status': 'QUEUED'});
          },
        );
        final harness2 = await pumpWithWatchProviders(
          tester,
          const SizedBox(),
          transport: transport2,
          initialConnection: connectedPayload(rev: 4),
        );
        final pending = harness2.provider.getWatchApps(force: true);
        transport2.publishConnection(connectedPayload(rev: 5));
        await tester.pump();
        firstCompleter.complete({
          'status': 'OK',
          'watchAppsJson': jsonEncode(_sampleCatalogJson(revision: 4)),
          'watchAppsLive': true,
        });
        await pending;
        await tester.pumpAndSettle();
        expect(inFlightCall, 2);
        expect(harness2.provider.watchAppCatalog?.revision, 5);
      },
    );

    testWidgets(
      'InstalledAppsScreen opened disconnected with empty cache auto-loads once connected and metadata observed without hydrating stall',
      tags: ['widget'],
      (tester) async {
        var hasLiveCatalog = false;
        var getCalls = 0;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchApps') {
              getCalls++;
              if (!hasLiveCatalog) {
                return {'status': 'OK', 'watchApps': null, 'watchAppsLive': false};
              }
              return {
                'status': 'OK',
                'watchAppsJson': jsonEncode(_sampleCatalogJson(revision: 1)),
                'watchAppsLive': true,
              };
            }
            return {'status': 'QUEUED', 'requestId': _reqId};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const InstalledAppsScreen(),
          transport: transport,
          initialConnection: {
            'bridgeAvailable': true,
            'identityKnown': true,
            'connected': false,
            'hasPair': true,
            'pairId': _pair,
            'features': {'appManagement': true},
          },
          locale: const Locale('en'),
        );

        final s = Strings.current;
        expect(find.text(s.watchAppsConnectToLoad), findsOneWidget);
        expect(getCalls, 1);

        // Watch connects before catalog metadata arrives -> hydrating banner shown.
        transport.publishConnection({
          'bridgeAvailable': true,
          'identityKnown': true,
          'connected': true,
          'hasPair': true,
          'pairId': _pair,
          'features': {'appManagement': true},
        });
        await tester.pump();
        await tester.pump();
        expect(find.text(s.watchAppsHydratingBanner), findsOneWidget);

        // Metadata arrives with observed == true -> reactive fetch loads catalog automatically.
        hasLiveCatalog = true;
        transport.publishConnection({
          'bridgeAvailable': true,
          'identityKnown': true,
          'connected': true,
          'hasPair': true,
          'pairId': _pair,
          'watchAppsObservedAt': 1750000000000,
          'watchAppsRevision': 1,
          'watchAppsCount': 2,
          'watchAppsAvailableSystemCount': 1,
          'watchAppsRemovabilityObserved': true,
          'watchAppsComplete': true,
          'watchAppsPair': _pair,
          'watchAppsEpoch': _epoch,
          'features': {'appManagement': true},
        });
        await tester.pumpAndSettle();

        expect(getCalls, 2);
        expect(find.text('Trail Runner'), findsOneWidget);
        expect(find.text(s.watchAppsHydratingBanner), findsNothing);
      },
    );

    testWidgets(
      'InstalledAppsScreen _initialLoad re-reads live connection state after getWatchApps completes',
      tags: ['widget'],
      (tester) async {
        final firstGet = Completer<Map<String, dynamic>>();
        var getCalls = 0;
        var refreshCalls = 0;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) {
            if (method == 'getWatchApps') {
              getCalls++;
              if (getCalls == 1) return firstGet.future;
              return Future.value({
                'status': 'OK',
                'watchApps': null,
                'watchAppsLive': false,
              });
            }
            if (method == 'refreshWatchApps') {
              refreshCalls++;
              return Future.value({'status': 'QUEUED', 'requestId': _reqId});
            }
            return Future.value({'status': 'QUEUED'});
          },
        );

        await pumpWithWatchProviders(
          tester,
          const InstalledAppsScreen(),
          transport: transport,
          initialConnection: {
            'bridgeAvailable': true,
            'identityKnown': true,
            'connected': false,
            'hasPair': true,
            'pairId': _pair,
            'features': {'appManagement': true},
          },
          locale: const Locale('en'),
          settle: false,
        );
        await tester.pump();
        expect(getCalls, 1);
        expect(refreshCalls, 0);

        // Watch connects while initial getWatchApps() is still awaiting.
        transport.publishConnection({
          'bridgeAvailable': true,
          'identityKnown': true,
          'connected': true,
          'hasPair': true,
          'pairId': _pair,
          'faceCollectionEpoch': _epoch,
          'features': {'appManagement': true},
        });
        await tester.pump();
        await tester.pump();

        // Completing initial getWatchApps with null must observe live connected==true and trigger silent refresh.
        firstGet.complete({
          'status': 'OK',
          'watchApps': null,
          'watchAppsLive': false,
        });
        await tester.pump();
        await tester.pump();
        expect(refreshCalls, 1);
      },
    );

    testWidgets(
      'InstalledAppsScreen separates refresh/install request IDs, suppresses silent refresh banner, and resets pending state on disconnect (list + detail)',
      tags: ['widget'],
      (tester) async {
        final refreshCalls = <Map<String, dynamic>?>[];
        final installCalls = <Map<String, dynamic>?>[];
        final uninstallCalls = <Map<String, dynamic>?>[];
        var catalogReady = false;
        late FakeBridgeTransport transport;
        transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchApps') {
              if (!catalogReady) {
                return {'status': 'OK', 'watchApps': null, 'watchAppsLive': false};
              }
              return {
                'status': 'OK',
                'watchAppsJson': jsonEncode(_sampleCatalogJson(revision: 3)),
                'watchAppsLive': true,
              };
            }
            if (method == 'refreshWatchApps') {
              refreshCalls.add(args);
              return {'status': 'QUEUED', 'requestId': _reqId};
            }
            if (method == 'installSystemWatchApp') {
              installCalls.add(args);
              return {'status': 'QUEUED', 'requestId': _reqId2};
            }
            if (method == 'uninstallWatchApp') {
              uninstallCalls.add(args);
              return {'status': 'QUEUED', 'requestId': _reqId2};
            }
            return {'status': 'QUEUED'};
          },
        );

        Map<String, dynamic> liveConn({bool observed = true}) => {
          'bridgeAvailable': true,
          'identityKnown': true,
          'connected': true,
          'hasPair': true,
          'pairId': _pair,
          'faceCollectionEpoch': _epoch,
          if (observed) ...{
            'watchAppsObservedAt': 1750000000000,
            'watchAppsRevision': 3,
            'watchAppsCount': 2,
            'watchAppsAvailableSystemCount': 1,
            'watchAppsRemovabilityObserved': true,
            'watchAppsComplete': true,
            'watchAppsPair': _pair,
            'watchAppsEpoch': _epoch,
          },
          'features': {'appManagement': true},
        };

        // Start connected with observed == false -> _initialLoad triggers silent refresh.
        await pumpWithWatchProviders(
          tester,
          const InstalledAppsScreen(),
          transport: transport,
          initialConnection: liveConn(observed: false),
          locale: const Locale('en'),
          settle: false,
        );
        await tester.pump();
        await tester.pump();
        final s = Strings.current;
        expect(refreshCalls.length, 1);

        // Operation updates for silent refresh must NOT show user-facing status banners.
        transport.publishOperation({'requestId': _reqId, 'status': 'HAL_ACCEPTED'});
        await tester.pump();
        await tester.pump();
        expect(find.text(s.watchAppsStatusQueued), findsNothing);

        // Now deliver live catalog while silent refresh is still finishing, and complete silent refresh.
        catalogReady = true;
        transport.publishConnection(liveConn(observed: true));
        transport.publishOperation({
          'requestId': _reqId,
          'status': 'APP_RESPONSE_RECEIVED',
        });
        await tester.pumpAndSettle();
        expect(find.text(s.watchAppsStatusConfirmed), findsNothing);
        expect(find.text('Calculator'), findsOneWidget);

        // Start manual refresh (_reqId) AND install Calculator (_reqId2) concurrently -> no ID collision.
        await tester.tap(find.byIcon(CupertinoIcons.refresh));
        await tester.pump();
        await tester.pump();
        expect(refreshCalls.length, 2);
        await tester.tap(find.text(s.watchAppsInstallButton));
        await tester.pump();
        await tester.pump();
        expect(installCalls.length, 1);
        expect(find.text(s.watchAppsInstallButton), findsNothing);

        // Completing refresh (_reqId) must NOT clear in-flight install (_reqId2)!
        transport.publishOperation({
          'requestId': _reqId,
          'status': 'APP_RESPONSE_RECEIVED',
        });
        await tester.pump();
        await tester.pump();
        expect(find.text(s.watchAppsInstallButton), findsNothing);

        // Disconnect while install (_reqId2) is still pending resets stuck state cleanly.
        transport.publishConnection({
          'bridgeAvailable': true,
          'identityKnown': true,
          'connected': false,
          'hasPair': true,
          'pairId': _pair,
          'features': {'appManagement': true},
        });
        await tester.pump();
        await tester.pump();
        expect(find.text(s.watchAppsOfflineBanner), findsOneWidget);
        expect(find.text(s.watchAppsStatusQueued), findsNothing);

        // Reconnect: Install button is immediately available again (not stuck in _installingBundleId).
        transport.publishConnection(liveConn(observed: true));
        await tester.pumpAndSettle();
        expect(find.text(s.watchAppsInstallButton), findsOneWidget);

        // Open detail screen, start uninstall (_reqId2), then disconnect -> resets _submitting.
        await tester.tap(find.text('Trail Runner'));
        await tester.pumpAndSettle();
        await tester.tap(find.text(s.watchAppsUninstallButton));
        await tester.pumpAndSettle();
        await tester.tap(find.text(s.watchAppsUninstallConfirmAction));
        await tester.pump();
        await tester.pump();
        expect(uninstallCalls.length, 1);
        expect(find.text(s.watchAppsStatusQueued), findsOneWidget);

        // Disconnect clears pending uninstall state on detail screen.
        transport.publishConnection({
          'bridgeAvailable': true,
          'identityKnown': true,
          'connected': false,
          'hasPair': true,
          'pairId': _pair,
          'features': {'appManagement': true},
        });
        await tester.pump();
        await tester.pump();
        expect(find.text(s.watchAppsOfflineCannotModify), findsOneWidget);
        expect(find.text(s.watchAppsStatusQueued), findsNothing);

        // Reconnect: Uninstall button is re-enabled and tapping it opens confirm dialog again.
        transport.publishConnection(liveConn(observed: true));
        await tester.pumpAndSettle();
        await tester.tap(find.text(s.watchAppsUninstallButton));
        await tester.pumpAndSettle();
        expect(find.byType(CupertinoAlertDialog), findsOneWidget);
        await tester.tap(find.text(s.cancel));
        await tester.pumpAndSettle();
      },
    );

    testWidgets(
      'Russian localization uses cross-platform watchAppsModeDependent wording',
      tags: ['widget'],
      (tester) async {
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchApps') {
              return {
                'status': 'OK',
                'watchAppsJson': jsonEncode({
                  ..._sampleCatalogJson(),
                  'installed': [
                    {
                      'bundleId': 'com.example.dep',
                      'name': 'Dependent App',
                      'appType': 2,
                      'appMode': 1,
                      'removability': 1,
                      'canUninstall': true,
                      'placeholder': false,
                      'beta': false,
                      'profileValidated': false,
                    },
                  ],
                }),
                'watchAppsLive': true,
              };
            }
            return {'status': 'QUEUED'};
          },
        );
        await pumpWithWatchProviders(
          tester,
          const InstalledAppsScreen(),
          transport: transport,
          initialConnection: {
            'bridgeAvailable': true,
            'identityKnown': true,
            'connected': true,
            'hasPair': true,
            'pairId': _pair,
            'watchAppsObservedAt': 1750000000000,
            'watchAppsRevision': 3,
            'watchAppsCount': 1,
            'watchAppsAvailableSystemCount': 1,
            'watchAppsRemovabilityObserved': true,
            'watchAppsComplete': true,
            'watchAppsPair': _pair,
            'watchAppsEpoch': _epoch,
            'features': {'appManagement': true},
          },
          locale: const Locale('ru'),
        );
        await tester.tap(find.text('Dependent App'));
        await tester.pumpAndSettle();
        expect(find.text('Зависит от компаньона'), findsOneWidget);
        expect(find.text('Требует iPhone'), findsNothing);
      },
    );

    testWidgets(
      'WatchProvider does not poison in-flight arrived metadata on offline cache or null response, triggers exactly 1 follow-up, and terminates without spin-looping',
      tags: ['unit'],
      (tester) async {
        Map<String, dynamic> connPayload({
          required bool observed,
          int rev = 4,
          int battery = 80,
          bool connected = true,
        }) => {
          'bridgeAvailable': true,
          'identityKnown': true,
          'connected': connected,
          'hasPair': true,
          'pairId': _pair,
          'batteryLevel': battery,
          'aboutObservedAt': 1750000000000 + battery,
          if (connected && observed) ...{
            'watchAppsObservedAt': 1750000000000 + rev * 1000,
            'watchAppsRevision': rev,
            'watchAppsCount': 2,
            'watchAppsAvailableSystemCount': 1,
            'watchAppsRemovabilityObserved': true,
            'watchAppsComplete': true,
            'watchAppsPair': _pair,
            'watchAppsEpoch': _epoch,
          },
          'features': {'appManagement': true},
        };

        // (a) Connected + observed == false -> offline cache (live: false, rev: 3)
        //     while meta (rev: 4, epoch: _epoch) arrives in flight -> does NOT poison
        //     (4, _epoch) and triggers exactly 1 follow-up fetch loading live (4, _epoch).
        final firstOfflineCompleter = Completer<Map<String, dynamic>>();
        var callsA = 0;
        final transportA = FakeBridgeTransport(
          onInvoke: (method, args) {
            if (method == 'getWatchApps') {
              callsA++;
              if (callsA == 1) return firstOfflineCompleter.future;
              return Future.value({
                'status': 'OK',
                'watchAppsJson': jsonEncode(_sampleCatalogJson(revision: 4)),
                'watchAppsLive': true,
              });
            }
            return Future.value({'status': 'QUEUED'});
          },
        );
        final harnessA = await pumpWithWatchProviders(
          tester,
          const SizedBox(),
          transport: transportA,
          initialConnection: connPayload(observed: false),
        );
        final pendingA = harnessA.provider.getWatchApps();
        transportA.publishConnection(connPayload(observed: true, rev: 4));
        await tester.pump();
        firstOfflineCompleter.complete({
          'status': 'OK',
          'watchAppsJson': jsonEncode(_sampleCatalogJson(revision: 3)),
          'watchAppsLive': false,
        });
        await pendingA;
        await tester.pumpAndSettle();
        expect(callsA, 2);
        expect(harnessA.provider.watchAppCatalog?.live, isTrue);
        expect(harnessA.provider.watchAppCatalog?.revision, 4);
        expect(harnessA.provider.watchAppCatalog?.epoch, _epoch);

        // (b) Connected + observed == false -> null response while meta (rev: 1, epoch: _epoch)
        //     arrives in flight -> automatically triggers exactly 1 follow-up loading live (1, _epoch).
        final firstNullCompleter = Completer<Map<String, dynamic>>();
        var callsB = 0;
        final transportB = FakeBridgeTransport(
          onInvoke: (method, args) {
            if (method == 'getWatchApps') {
              callsB++;
              if (callsB == 1) return firstNullCompleter.future;
              return Future.value({
                'status': 'OK',
                'watchAppsJson': jsonEncode(_sampleCatalogJson(revision: 1)),
                'watchAppsLive': true,
              });
            }
            return Future.value({'status': 'QUEUED'});
          },
        );
        final harnessB = await pumpWithWatchProviders(
          tester,
          const SizedBox(),
          transport: transportB,
          initialConnection: connPayload(observed: false),
        );
        final pendingB = harnessB.provider.getWatchApps();
        transportB.publishConnection(connPayload(observed: true, rev: 1));
        await tester.pump();
        firstNullCompleter.complete({
          'status': 'OK',
          'watchApps': null,
          'watchAppsLive': false,
        });
        await pendingB;
        await tester.pumpAndSettle();
        expect(callsB, 2);
        expect(harnessB.provider.watchAppCatalog?.live, isTrue);
        expect(harnessB.provider.watchAppCatalog?.revision, 1);
        expect(harnessB.provider.watchAppCatalog?.epoch, _epoch);

        // (c) Termination proof: if the follow-up fetch for (4, _epoch) ALSO returns
        //     offline, stale, or null without further metadata change, it records failure
        //     on (4, _epoch, true) and stops immediately with zero spin loop.
        final badFollowUpResponses = <String, Map<String, dynamic>>{
          'offline': {
            'status': 'OK',
            'watchAppsJson': jsonEncode(_sampleCatalogJson(revision: 3)),
            'watchAppsLive': false,
          },
          'stale': {
            'status': 'OK',
            'watchAppsJson': jsonEncode(_sampleCatalogJson(revision: 3)),
            'watchAppsLive': true,
          },
          'null': {
            'status': 'OK',
            'watchApps': null,
            'watchAppsLive': false,
          },
        };
        for (final entry in badFollowUpResponses.entries) {
          final completer = Completer<Map<String, dynamic>>();
          var callsC = 0;
          var nextResponse = entry.value;
          final transportC = FakeBridgeTransport(
            onInvoke: (method, args) {
              if (method == 'getWatchApps') {
                callsC++;
                if (callsC == 1) return completer.future;
                return Future.value(nextResponse);
              }
              return Future.value({'status': 'QUEUED'});
            },
          );
          final harnessC = await pumpWithWatchProviders(
            tester,
            const SizedBox(),
            transport: transportC,
            initialConnection: connPayload(observed: false),
          );
          final pendingC = harnessC.provider.getWatchApps();
          transportC.publishConnection(connPayload(observed: true, rev: 4));
          await tester.pump();
          completer.complete({
            'status': 'OK',
            'watchAppsJson': jsonEncode(_sampleCatalogJson(revision: 3)),
            'watchAppsLive': false,
          });
          await pendingC;
          await tester.pumpAndSettle();
          expect(
            callsC,
            2,
            reason: 'follow-up (${entry.key}) must terminate after 1 retry',
          );

          // Unrelated connection update at same (4, _epoch) must NOT re-trigger.
          transportC.publishConnection(
            connPayload(observed: true, rev: 4, battery: 75),
          );
          await tester.pumpAndSettle();
          expect(
            callsC,
            2,
            reason:
                'failure recorded on (4, _epoch, true) for ${entry.key} prevents spin loop',
          );

          // Subsequent metadata advance to rev 5 clears failure and recovers cleanly.
          nextResponse = {
            'status': 'OK',
            'watchAppsJson': jsonEncode(_sampleCatalogJson(revision: 5)),
            'watchAppsLive': true,
          };
          transportC.publishConnection(connPayload(observed: true, rev: 5));
          await tester.pumpAndSettle();
          expect(callsC, 3);
          expect(harnessC.provider.watchAppCatalog?.live, isTrue);
          expect(harnessC.provider.watchAppCatalog?.revision, 5);
        }
      },
    );

    testWidgets(
      'InstalledAppsScreen _initialLoad joins in-flight follow-up fetch instead of duplicating IPC when connecting mid-load',
      tags: ['widget'],
      (tester) async {
        final firstGet = Completer<Map<String, dynamic>>();
        final followUpGet = Completer<Map<String, dynamic>>();
        var getCalls = 0;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) {
            if (method == 'getWatchApps') {
              getCalls++;
              if (getCalls == 1) return firstGet.future;
              if (getCalls == 2) return followUpGet.future;
              return Future.value({
                'status': 'OK',
                'watchAppsJson': jsonEncode(_sampleCatalogJson(revision: 1)),
                'watchAppsLive': true,
              });
            }
            return Future.value({'status': 'QUEUED'});
          },
        );

        await pumpWithWatchProviders(
          tester,
          const InstalledAppsScreen(),
          transport: transport,
          initialConnection: {
            'bridgeAvailable': true,
            'identityKnown': true,
            'connected': false,
            'hasPair': true,
            'pairId': _pair,
            'features': {'appManagement': true},
          },
          locale: const Locale('en'),
          settle: false,
        );
        await tester.pump();
        expect(getCalls, 1);

        // Watch connects AND metadata arrives while initial getWatchApps() is still in flight.
        transport.publishConnection({
          'bridgeAvailable': true,
          'identityKnown': true,
          'connected': true,
          'hasPair': true,
          'pairId': _pair,
          'watchAppsObservedAt': 1750000000000,
          'watchAppsRevision': 1,
          'watchAppsCount': 2,
          'watchAppsAvailableSystemCount': 1,
          'watchAppsRemovabilityObserved': true,
          'watchAppsComplete': true,
          'watchAppsPair': _pair,
          'watchAppsEpoch': _epoch,
          'features': {'appManagement': true},
        });
        await tester.pump();

        // Completing initial fetch with null triggers follow-up in finally; _initialLoad joins it.
        firstGet.complete({
          'status': 'OK',
          'watchApps': null,
          'watchAppsLive': false,
        });
        await tester.pump();
        await tester.pump();
        expect(getCalls, 2);

        followUpGet.complete({
          'status': 'OK',
          'watchAppsJson': jsonEncode(_sampleCatalogJson(revision: 1)),
          'watchAppsLive': true,
        });
        await tester.pumpAndSettle();
        expect(getCalls, 2);
        expect(find.text('Trail Runner'), findsOneWidget);
      },
    );

    testWidgets(
      'InstalledAppsScreen on legacy watchOS (complete && !removabilityObserved) does not keep hydrating banner stuck and shows detail checking note',
      tags: ['widget'],
      (tester) async {
        final transportPopulated = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchApps') {
              return {
                'status': 'OK',
                'watchAppsJson': jsonEncode(
                  _sampleCatalogJson(
                    reunionComplete: true,
                    appInfoComplete: true,
                    removabilityObserved: false,
                    availableSystemAppsObserved: false,
                    canUninstallUser: false,
                    canReinstallCalc: false,
                  ),
                ),
                'watchAppsLive': true,
              };
            }
            return {'status': 'QUEUED'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const InstalledAppsScreen(),
          transport: transportPopulated,
          initialConnection: {
            'bridgeAvailable': true,
            'identityKnown': true,
            'connected': true,
            'hasPair': true,
            'pairId': _pair,
            'watchAppsObservedAt': 1750000000000,
            'watchAppsRevision': 3,
            'watchAppsCount': 2,
            'watchAppsAvailableSystemCount': 0,
            'watchAppsRemovabilityObserved': false,
            'watchAppsComplete': true,
            'watchAppsPair': _pair,
            'watchAppsEpoch': _epoch,
            'features': {'appManagement': true},
          },
          locale: const Locale('en'),
        );

        final s = Strings.current;
        expect(find.text('Trail Runner'), findsOneWidget);
        expect(find.text(s.watchAppsHydratingBanner), findsNothing);

        // Detail screen still displays watchAppsRemovabilityChecking and hides Uninstall.
        await tester.tap(find.text('Trail Runner'));
        await tester.pumpAndSettle();
        expect(find.text(s.watchAppsUninstallButton), findsNothing);
        expect(find.text(s.watchAppsRemovabilityChecking), findsOneWidget);
      },
    );

    testWidgets(
      'InstalledAppsScreen on empty legacy watchOS (complete && !removabilityObserved) shows empty state without hydrating stall',
      tags: ['widget'],
      (tester) async {
        final transportEmpty = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchApps') {
              return {
                'status': 'OK',
                'watchAppsJson': jsonEncode({
                  ..._sampleCatalogJson(
                    reunionComplete: true,
                    appInfoComplete: true,
                    removabilityObserved: false,
                    availableSystemAppsObserved: false,
                    canUninstallUser: false,
                    canReinstallCalc: false,
                  ),
                  'installed': <Map<String, dynamic>>[],
                  'availableSystem': <Map<String, dynamic>>[],
                }),
                'watchAppsLive': true,
              };
            }
            return {'status': 'QUEUED'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const InstalledAppsScreen(),
          transport: transportEmpty,
          initialConnection: {
            'bridgeAvailable': true,
            'identityKnown': true,
            'connected': true,
            'hasPair': true,
            'pairId': _pair,
            'watchAppsObservedAt': 1750000000000,
            'watchAppsRevision': 3,
            'watchAppsCount': 0,
            'watchAppsAvailableSystemCount': 0,
            'watchAppsRemovabilityObserved': false,
            'watchAppsComplete': true,
            'watchAppsPair': _pair,
            'watchAppsEpoch': _epoch,
            'features': {'appManagement': true},
          },
          locale: const Locale('en'),
        );

        final s = Strings.current;
        expect(find.text(s.watchAppsHydratingBanner), findsNothing);
        expect(find.text(s.watchAppsEmptyList), findsOneWidget);
      },
    );
  });
}
