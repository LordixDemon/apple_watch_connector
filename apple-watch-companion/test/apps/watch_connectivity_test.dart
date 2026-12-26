import 'dart:convert';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/watch_connection_state.dart';
import 'package:apple_watch_companion/models/watch_connectivity.dart';
import 'package:apple_watch_companion/models/watch_features.dart';
import 'package:apple_watch_companion/providers/watch_connection_provider.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/installed_apps_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/watch_connectivity_screen.dart';
import 'package:apple_watch_companion/services/companion_platform.dart';
import 'package:apple_watch_companion/services/rust/rust_bridge_transport.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/theme/ios_theme.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_core_api.dart';
import '../support/fake_watch_face_api.dart';

const _pair = '11111111-1111-4111-8111-111111111111';
const _pairB = '55555555-5555-4555-8555-555555555555';
const _epoch = '22222222-2222-4222-8222-222222222222';
const _bindingId = '33333333-3333-4333-8333-333333333333';
const _transferId = '44444444-4444-4444-8444-444444444444';
const _certSha =
    'abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789';
const _token1 =
    '11223344556677889900aabbccddeeff11223344556677889900aabbccddeeff';
const _token2 =
    'ffeeddccbbaa00998877665544332211ffeeddccbbaa00998877665544332211';

Map<String, dynamic> _sampleWcJson({
  String pair = _pair,
  String? epoch = _epoch,
  int revision = 3,
  int observedAt = 1766720000000,
  bool daemonReady = true,
  bool firstUnlocked = true,
  List<String> reachableApps = const ['com.example.DemoWatch'],
  List<String> discoveredApps = const ['com.other.WatchApp'],
  List<Map<String, dynamic>>? activeTransfers,
  List<Map<String, dynamic>>? bindings,
  List<Map<String, dynamic>>? pendingCallers,
  String? endpoint,
}) => {
  'version': 1,
  'pair': pair,
  'epoch': ?epoch,
  'revision': revision,
  'observedAt': observedAt,
  'daemonReady': daemonReady,
  'firstUnlocked': firstUnlocked,
  'reachableApps': reachableApps,
  'discoveredApps': discoveredApps,
  'activeTransfers':
      activeTransfers ??
      [
        {
          'transferId': _transferId,
          'communicationId': 'com.example.DemoWatch',
          'direction': 'outgoing',
          'kind': 'file',
          'bytesTransferred': 4000,
          'totalBytes': 16000,
        },
      ],
  'bindings':
      bindings ??
      [
        {
          'bindingId': _bindingId,
          'watchAppBundleId': 'com.example.DemoWatch',
          'displayName': 'Demo Plugin',
          'pluginName': 'Demo Plugin',
          'createdAtMs': 1766720000000,
          'connectedClients': 1,
        },
      ],
  'pendingCallers': pendingCallers ?? const [],
  'endpoint': ?endpoint,
};

Map<String, dynamic> _connectionMap({
  String pair = _pair,
  String? epoch = _epoch,
  bool connected = true,
  bool hasPair = true,
  bool watchConnectivity = true,
  int bindingCount = 1,
  int pendingCount = 0,
  int revision = 3,
  String? endpoint,
}) => {
  'bridgeAvailable': true,
  'identityKnown': true,
  'hasPair': hasPair,
  'pairId': pair,
  'operationalEligible': hasPair,
  'activationConfirmed': hasPair,
  'connected': connected,
  'features': {
    'appManagement': true,
    'appInstaller': true,
    'watchConnectivity': watchConnectivity,
  },
  if (hasPair) ...{
    'watchConnectivityPair': pair,
    'watchConnectivityBindingCount': bindingCount,
    'watchConnectivityPendingApprovalCount': pendingCount,
    'watchConnectivityEndpoint': ?endpoint,
  },
  if (connected && epoch != null) ...{
    'watchConnectivityEpoch': epoch,
    'watchConnectivityRevision': revision,
    'watchConnectivityObservedAt': 1766720000000,
    'watchConnectivityDaemonReady': true,
    'watchConnectivityReachableCount': 1,
  },
};

Future<
  ({
    FakeBridgeTransport transport,
    WatchBridgeService bridge,
    WatchProvider provider,
    WatchConnectionProvider connection,
  })
>
_pumpWcScreen(
  WidgetTester tester, {
  required CompanionPlatform platform,
  required Widget home,
  required FakeBridgeTransport transport,
  required Map<String, dynamic> initialConnection,
  bool settle = true,
  Locale? locale,
}) async {
  SharedPreferences.setMockInitialValues(const {});
  final prefs = await SharedPreferences.getInstance();
  final bridge = WatchBridgeService(transport: transport, platform: platform);
  final provider = WatchProvider(
    storage: SettingsStorage(prefs),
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

  transport.publishConnection(initialConnection);

  await tester.pumpWidget(
    MultiProvider(
      providers: [
        ChangeNotifierProvider<WatchProvider>.value(value: provider),
        ChangeNotifierProvider<WatchConnectionProvider>.value(
          value: connection,
        ),
      ],
      child: CupertinoApp(
        theme: IosTheme.cupertinoDarkTheme,
        locale: locale,
        localizationsDelegates: const [
          Strings.delegate,
          ...AppLocalizations.localizationsDelegates,
        ],
        supportedLocales: Strings.supportedLocales,
        home: home,
      ),
    ),
  );
  if (settle) {
    await tester.pumpAndSettle();
  } else {
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 50));
  }
  return (
    transport: transport,
    bridge: bridge,
    provider: provider,
    connection: connection,
  );
}

void main() {
  group('WatchConnectivity models & WatchFeatures', () {
    test('parses frozen combined JSON schema from both Android and Desktop', () {
      final map = _sampleWcJson(
        endpoint: '/run/user/1000/watch-companion/wc.sock',
        pendingCallers: [
          {
            'androidPackage': 'com.example.androidplugin',
            'certSha256': _certSha,
            'requestedWatchAppBundleId': 'com.example.DemoWatch',
            'firstSeenAtMs': 1766720000000,
            'lastSeenAtMs': 1766720005000,
          },
        ],
      );
      final fromDesktop = WatchConnectivityState.fromBridgeResponse({
        'status': 'OK',
        'watchConnectivity': map,
        'watchConnectivityLive': true,
      });
      final fromAndroid = WatchConnectivityState.fromBridgeResponse({
        'status': 'OK',
        'watchConnectivityJson': jsonEncode(map),
        'watchConnectivityLive': true,
      });
      expect(fromDesktop, isNotNull);
      expect(fromAndroid, equals(fromDesktop));
      expect(fromDesktop!.hashCode, equals(fromAndroid!.hashCode));
      expect(fromDesktop.daemonReady, isTrue);
      expect(fromDesktop.firstUnlocked, isTrue);
      expect(fromDesktop.reachableApps, ['com.example.DemoWatch']);
      expect(fromDesktop.discoveredApps, ['com.other.WatchApp']);
      expect(fromDesktop.activeTransfers.single.progress, closeTo(0.25, 0.001));
      expect(fromDesktop.bindings.single.connectedClients, 1);
      expect(
        fromDesktop.pendingCallers.single.androidPackage,
        'com.example.androidplugin',
      );
      expect(fromDesktop.endpoint, '/run/user/1000/watch-companion/wc.sock');

      // Offline read-only strips live reachability/transfers while keeping bindings & pending callers.
      final offline = fromDesktop.asOfflineReadOnly();
      expect(offline.live, isFalse);
      expect(offline.daemonReady, isFalse);
      expect(offline.reachableApps, isEmpty);
      expect(offline.activeTransfers, isEmpty);
      expect(offline.bindings, hasLength(1));
      expect(offline.pendingCallers, hasLength(1));
    });

    test('fail-closed validation rejects com.apple.*, plaintext tokens, and >64 KiB', () {
      expect(WatchConnectivityState.isValidBundleId('com.example.MyApp'), isTrue);
      expect(WatchConnectivityState.isValidBundleId('com.apple'), isFalse);
      expect(WatchConnectivityState.isValidBundleId('com.apple.NanoClock'), isFalse);
      expect(WatchConnectivityState.isValidBundleId('COM.APPLE.Watch'), isFalse);
      expect(WatchConnectivityState.isValidBundleId('singlelabel'), isFalse);

      // Binding containing plaintext clientToken is rejected.
      final withToken = _sampleWcJson(
        bindings: [
          {
            'bindingId': _bindingId,
            'watchAppBundleId': 'com.example.DemoWatch',
            'displayName': 'Leaked',
            'clientToken': _token1,
          },
        ],
      );
      expect(
        WatchConnectivityState.fromJsonMap(withToken, live: true),
        isNull,
      );

      // Oversized JSON (> 64 KiB) is rejected.
      final oversized = '{"version":1,"pad":"${'a' * (65 * 1024)}"}';
      expect(WatchConnectivityState.fromJsonString(oversized, live: true), isNull);
    });

    test('WatchConnectivityMetadata supports offline visibility and sameUiState', () {
      final offline = WatchConnectionState.fromBridge(
        _connectionMap(
          connected: false,
          hasPair: true,
          bindingCount: 2,
          pendingCount: 1,
          endpoint: '/run/user/1000/watch-companion/wc.sock',
        ),
      );
      expect(offline.watchConnectivity.pair, _pair);
      expect(offline.watchConnectivity.bindingCount, 2);
      expect(offline.watchConnectivity.pendingApprovalCount, 1);
      expect(
        offline.watchConnectivity.endpoint,
        '/run/user/1000/watch-companion/wc.sock',
      );
      expect(offline.watchConnectivity.daemonReady, isFalse);
      expect(offline.watchConnectivity.epoch, isNull);

      final updated = WatchConnectionState.fromBridge(
        _connectionMap(
          connected: false,
          hasPair: true,
          bindingCount: 3,
          pendingCount: 1,
          endpoint: '/run/user/1000/watch-companion/wc.sock',
        ),
      );
      expect(offline.sameUiState(updated), isFalse);
    });

    test('WatchFeatures maps all 4 M5 commands to watchConnectivity', () {
      final enabled = WatchFeatures.fromMap({'watchConnectivity': true});
      final disabled = WatchFeatures.fromMap({'watchConnectivity': false});
      expect(enabled.watchConnectivity, isTrue);
      expect(disabled.watchConnectivity, isFalse);
      for (final m in [
        'getWatchConnectivityState',
        'approveWatchConnectivityPlugin',
        'revokeWatchConnectivityPlugin',
        'rotateWatchConnectivityToken',
      ]) {
        expect(WatchFeatures.featureForCommand(m), 'watchConnectivity');
        expect(enabled.supportsCommand(m), isTrue);
        expect(disabled.supportsCommand(m), isFalse);
      }
    });
  });

  group('RustBridgeTransport WatchConnectivity integration', () {
    test('projects offline/online metadata, caches state, and rejects com.apple.*', () async {
      var wcFetches = 0;
      final api = FakeCoreApi(
        initialState: {
          'apiVersion': 1,
          'epoch': 1,
          'phase': 'IDLE',
          'adapterState': 'POWERED_ON',
          'pairId': _pair,
          'operationalEligible': true,
          'activationConfirmed': true,
          'watchReady': false,
          'watchConnectivitySeq': 1,
          'watchConnectivityPair': _pair,
          'watchConnectivityBindingCount': 1,
          'watchConnectivityPendingApprovalCount': 0,
          'watchConnectivityEndpoint': '/run/user/1000/watch-companion/wc.sock',
          'devices': <Map<String, dynamic>>[],
          'capabilities': {
            'platform': 'linux',
            'discovery': true,
            'pairing': true,
            'operationalIds': true,
            'features': {'watchConnectivity': true},
          },
        },
        onCommand: (req) {
          switch (req['method']) {
            case 'getWatchConnectivityState':
              wcFetches++;
              return {
                'status': 'OK',
                'watchConnectivity': _sampleWcJson(
                  epoch: null,
                  daemonReady: false,
                  firstUnlocked: false,
                  reachableApps: const [],
                  activeTransfers: const [],
                  endpoint: '/run/user/1000/watch-companion/wc.sock',
                ),
                'watchConnectivityLive': false,
                'watchConnectivitySeq': 1,
              };
            case 'approveWatchConnectivityPlugin':
              return {
                'status': 'APPROVED',
                'bindingId': _bindingId,
                'watchAppBundleId': req['watchAppBundleId'],
                'clientToken': _token1,
                'endpoint': '/run/user/1000/watch-companion/wc.sock',
              };
            default:
              return null;
          }
        },
      );
      final transport = RustBridgeTransport(api, pollInterval: null);
      addTearDown(transport.dispose);

      // Works offline when paired and caches repeated reads at same seq.
      final first = await transport.invoke('getWatchConnectivityState');
      final second = await transport.invoke('getWatchConnectivityState');
      expect(first['status'], 'OK');
      expect(second['status'], 'OK');
      expect(wcFetches, 1);

      // Rejects com.apple.* before hitting native CoreApi.
      final rejected = await transport.invoke('approveWatchConnectivityPlugin', {
        'pairId': _pair,
        'pluginName': 'Spoof',
        'watchAppBundleId': 'com.apple.NanoClock',
      });
      expect(rejected['status'], 'REJECTED');
      expect(
        api.commands.where((c) => c['method'] == 'approveWatchConnectivityPlugin'),
        isEmpty,
      );

      // Valid approval clears cache so next fetch hits CoreApi.
      final approved = await transport.invoke('approveWatchConnectivityPlugin', {
        'pairId': _pair,
        'pluginName': 'Demo Plugin',
        'watchAppBundleId': 'com.example.DemoWatch',
      });
      expect(approved['status'], 'APPROVED');
      expect(approved['clientToken'], _token1);

      await transport.invoke('getWatchConnectivityState');
      expect(wcFetches, 2);
    });
  });

  group('WatchConnectivityScreen & InstalledAppsScreen UI', () {
    testWidgets(
      'Desktop mode: validates com.apple.*, shows one-time token dialog, rotates & revokes',
      tags: ['widget'],
      (tester) async {
        final bindings = <Map<String, dynamic>>[];
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            switch (method) {
              case 'getWatchConnectivityState':
                return {
                  'status': 'OK',
                  'watchConnectivityLive': true,
                  'watchConnectivity': _sampleWcJson(
                    bindings: List<Map<String, dynamic>>.from(bindings),
                    endpoint: '/run/user/1000/watch-companion/wc.sock',
                  ),
                };
              case 'approveWatchConnectivityPlugin':
                bindings.add({
                  'bindingId': _bindingId,
                  'watchAppBundleId': args?['watchAppBundleId'],
                  'displayName': args?['pluginName'],
                  'pluginName': args?['pluginName'],
                  'createdAtMs': 1766720000000,
                  'connectedClients': 0,
                });
                return {
                  'status': 'APPROVED',
                  'bindingId': _bindingId,
                  'watchAppBundleId': args?['watchAppBundleId'],
                  'clientToken': _token1,
                  'endpoint': '/run/user/1000/watch-companion/wc.sock',
                };
              case 'rotateWatchConnectivityToken':
                return {
                  'status': 'ROTATED',
                  'bindingId': args?['bindingId'],
                  'clientToken': _token2,
                };
              case 'revokeWatchConnectivityPlugin':
                bindings.removeWhere((b) => b['bindingId'] == args?['bindingId']);
                return {'status': 'REVOKED', 'bindingId': args?['bindingId']};
              default:
                return {'status': 'OK'};
            }
          },
        );

        final h = await _pumpWcScreen(
          tester,
          platform: CompanionPlatform.desktop,
          home: const WatchConnectivityScreen(),
          transport: transport,
          initialConnection: _connectionMap(
            bindingCount: 0,
            endpoint: '/run/user/1000/watch-companion/wc.sock',
          ),
        );

        expect(find.text('Plugin Connectivity'), findsOneWidget);
        expect(find.byKey(const ValueKey('wc_endpoint_tile')), findsOneWidget);

        // Open Authorize Plugin dialog and test inline com.apple.* rejection.
        final authorizeBtn = find.byKey(
          const ValueKey('wc_authorize_plugin_button'),
        );
        await tester.scrollUntilVisible(authorizeBtn, 200);
        await tester.ensureVisible(authorizeBtn);
        await tester.pumpAndSettle();
        await tester.tap(authorizeBtn);
        await tester.pumpAndSettle();

        await tester.enterText(
          find.byKey(const ValueKey('wc_field_plugin_name')),
          'Demo Desktop Plugin',
        );
        await tester.enterText(
          find.byKey(const ValueKey('wc_field_watch_bundle')),
          'com.apple.NanoClock',
        );
        await tester.tap(find.byKey(const ValueKey('wc_dialog_submit_approve')));
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('wc_validation_error')), findsOneWidget);

        // Enter valid reverse-DNS bundle ID -> shows one-time token dialog.
        await tester.enterText(
          find.byKey(const ValueKey('wc_field_watch_bundle')),
          'com.example.DemoWatch',
        );
        await tester.tap(find.byKey(const ValueKey('wc_dialog_submit_approve')));
        await tester.pumpAndSettle();

        expect(find.byKey(const ValueKey('wc_one_time_token_text')), findsOneWidget);
        expect(find.text(_token1), findsOneWidget);
        await tester.tap(find.byKey(const ValueKey('wc_token_dialog_done')));
        await tester.pumpAndSettle();

        // Provider state NEVER stores clientToken.
        expect(h.provider.watchConnectivityState?.bindings, hasLength(1));

        // Rotate token shows new one-time token.
        await tester.tap(find.byKey(const ValueKey('wc_rotate_$_bindingId')));
        await tester.pumpAndSettle();
        expect(find.text(_token2), findsOneWidget);
        await tester.tap(find.byKey(const ValueKey('wc_token_dialog_done')));
        await tester.pumpAndSettle();

        // Revoke requires CupertinoAlertDialog confirmation.
        await tester.tap(find.byKey(const ValueKey('wc_revoke_$_bindingId')));
        await tester.pumpAndSettle();
        expect(find.byType(CupertinoAlertDialog), findsOneWidget);
        await tester.tap(find.byKey(const ValueKey('wc_confirm_revoke_button')));
        await tester.pumpAndSettle();

        expect(h.provider.watchConnectivityState?.bindings, isEmpty);
      },
    );

    testWidgets(
      'Android mode: shows pending callers with 1-tap prefill approval and hides Desktop rotate',
      tags: ['widget'],
      (tester) async {
        Map<String, dynamic>? lastApproveArgs;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchConnectivityState') {
              return {
                'status': 'OK',
                'watchConnectivityLive': true,
                'watchConnectivityJson': jsonEncode(
                  _sampleWcJson(
                    bindings: [
                      {
                        'bindingId': _bindingId,
                        'watchAppBundleId': 'com.example.DemoWatch',
                        'displayName': 'Android Plugin',
                        'androidPackage': 'com.example.approved',
                        'certSha256': _certSha,
                        'createdAtMs': 1766720000000,
                        'connectedClients': 1,
                      },
                    ],
                    pendingCallers: [
                      {
                        'androidPackage': 'com.example.newplugin',
                        'certSha256': _certSha,
                        'requestedWatchAppBundleId': 'com.example.NewWatch',
                        'firstSeenAtMs': 1766720000000,
                        'lastSeenAtMs': 1766720005000,
                      },
                    ],
                  ),
                ),
              };
            }
            if (method == 'approveWatchConnectivityPlugin') {
              lastApproveArgs = args;
              return {
                'status': 'APPROVED',
                'bindingId': '77777777-7777-4777-8777-777777777777',
                'watchAppBundleId': args?['watchAppBundleId'],
              };
            }
            return {'status': 'OK'};
          },
        );

        await _pumpWcScreen(
          tester,
          platform: CompanionPlatform.android,
          home: const WatchConnectivityScreen(),
          transport: transport,
          initialConnection: _connectionMap(bindingCount: 1, pendingCount: 1),
        );

        // Rotate Token button is Desktop-only and hidden on Android.
        expect(find.byKey(const ValueKey('wc_rotate_$_bindingId')), findsNothing);

        // Pending Android caller is visible; tapping Approve prefills package, cert, and Watch bundle ID.
        final approvePendingBtn = find.byKey(
          const ValueKey('wc_approve_pending_com.example.newplugin'),
        );
        await tester.scrollUntilVisible(approvePendingBtn, 200);
        await tester.ensureVisible(approvePendingBtn);
        await tester.pumpAndSettle();
        await tester.tap(approvePendingBtn);
        await tester.pumpAndSettle();

        await tester.tap(find.byKey(const ValueKey('wc_dialog_submit_approve')));
        await tester.pumpAndSettle();

        expect(lastApproveArgs?['androidPackage'], 'com.example.newplugin');
        expect(lastApproveArgs?['certSha256'], _certSha);
        expect(lastApproveArgs?['watchAppBundleId'], 'com.example.NewWatch');
      },
    );

    testWidgets(
      'InstalledAppsScreen shows Plugin Connectivity entry and clears cache on pair change',
      tags: ['widget'],
      (tester) async {
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchConnectivityState') {
              return {
                'status': 'OK',
                'watchConnectivityLive': true,
                'watchConnectivity': _sampleWcJson(),
              };
            }
            return {'status': 'OK'};
          },
        );
        final h = await _pumpWcScreen(
          tester,
          platform: CompanionPlatform.desktop,
          home: const InstalledAppsScreen(),
          transport: transport,
          initialConnection: _connectionMap(bindingCount: 2),
          settle: false,
        );

        expect(
          find.byKey(const ValueKey('installed_apps_open_watch_connectivity')),
          findsOneWidget,
        );

        await h.provider.getWatchConnectivityState(force: true);
        expect(h.provider.watchConnectivityState?.pair, _pair);

        // Pair switch resets cached WatchConnectivityState cleanly.
        transport.publishConnection(_connectionMap(pair: _pairB, bindingCount: 0));
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));
        expect(h.provider.watchConnectivityState, isNull);
      },
    );

    test('unpairWatch clears WatchConnectivity cache synchronously before storage awaits', () async {
      SharedPreferences.setMockInitialValues(const {});
      final prefs = await SharedPreferences.getInstance();
      final transport = FakeBridgeTransport(
        onInvoke: (method, args) async {
          if (method == 'getWatchConnectivityState') {
            return {
              'status': 'OK',
              'watchConnectivityLive': true,
              'watchConnectivity': _sampleWcJson(),
            };
          }
          if (method == 'unpairWatch') {
            return {'status': 'APPLIED'};
          }
          return {'status': 'OK'};
        },
      );
      final bridge = WatchBridgeService(
        transport: transport,
        platform: CompanionPlatform.desktop,
      );
      late WatchProvider provider;
      bool? wcClearedBeforeFaceCacheClear;
      final spyStorage = _SpySettingsStorage(
        prefs,
        onClearCachedFaceCollection: () {
          wcClearedBeforeFaceCacheClear =
              provider.watchConnectivityState == null;
        },
      );
      provider = WatchProvider(
        storage: spyStorage,
        bridge: bridge,
        apiService: NoNetworkWatchFaceApi(),
      );
      addTearDown(() async {
        provider.dispose();
        bridge.dispose();
        await transport.close();
      });

      transport.publishConnection(_connectionMap(bindingCount: 1));
      await Future<void>.delayed(const Duration(milliseconds: 20));
      await provider.getWatchConnectivityState(force: true);
      expect(provider.watchConnectivityState, isNotNull);

      await provider.unpairWatch();
      expect(wcClearedBeforeFaceCacheClear, isTrue);
      expect(provider.watchConnectivityState, isNull);
    });

    testWidgets(
      'Android approve modal validates displayName <= 120 and rejects com.apple.* Android packages inline',
      tags: ['widget'],
      (tester) async {
        var approveCalls = 0;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchConnectivityState') {
              return {
                'status': 'OK',
                'watchConnectivityLive': true,
                'watchConnectivityJson': jsonEncode(_sampleWcJson(bindings: [])),
              };
            }
            if (method == 'approveWatchConnectivityPlugin') {
              approveCalls++;
              return {
                'status': 'APPROVED',
                'bindingId': _bindingId,
                'watchAppBundleId': args?['watchAppBundleId'],
              };
            }
            return {'status': 'OK'};
          },
        );

        await _pumpWcScreen(
          tester,
          platform: CompanionPlatform.android,
          home: const WatchConnectivityScreen(),
          transport: transport,
          initialConnection: _connectionMap(bindingCount: 0),
        );

        final authorizeBtn = find.byKey(
          const ValueKey('wc_authorize_plugin_button'),
        );
        await tester.scrollUntilVisible(authorizeBtn, 200);
        await tester.ensureVisible(authorizeBtn);
        await tester.pumpAndSettle();
        await tester.tap(authorizeBtn);
        await tester.pumpAndSettle();

        // 1. Rejects com.apple.* Android package inline.
        await tester.enterText(
          find.byKey(const ValueKey('wc_field_android_package')),
          'com.apple.spoof',
        );
        await tester.enterText(
          find.byKey(const ValueKey('wc_field_cert_sha256')),
          _certSha,
        );
        await tester.enterText(
          find.byKey(const ValueKey('wc_field_watch_bundle')),
          'com.example.DemoWatch',
        );
        await tester.tap(find.byKey(const ValueKey('wc_dialog_submit_approve')));
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('wc_validation_error')), findsOneWidget);
        expect(approveCalls, 0);

        // Also rejects bare "com.apple".
        await tester.enterText(
          find.byKey(const ValueKey('wc_field_android_package')),
          'com.apple',
        );
        await tester.tap(find.byKey(const ValueKey('wc_dialog_submit_approve')));
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('wc_validation_error')), findsOneWidget);
        expect(approveCalls, 0);

        // 2. Valid Android package + displayName > 120 chars rejected inline.
        await tester.enterText(
          find.byKey(const ValueKey('wc_field_android_package')),
          'com.example.validplugin',
        );
        await tester.enterText(
          find.byKey(const ValueKey('wc_field_display_name')),
          'A' * 121,
        );
        await tester.tap(find.byKey(const ValueKey('wc_dialog_submit_approve')));
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('wc_validation_error')), findsOneWidget);
        expect(approveCalls, 0);

        // 3. displayName == 120 chars passes and submits!
        await tester.enterText(
          find.byKey(const ValueKey('wc_field_display_name')),
          'A' * 120,
        );
        await tester.tap(find.byKey(const ValueKey('wc_dialog_submit_approve')));
        await tester.pumpAndSettle();
        expect(approveCalls, 1);

        // Model helper itself also rejects com.apple / com.apple.* Android packages.
        expect(WatchConnectivityState.isValidAndroidPackage('com.apple'), isFalse);
        expect(
          WatchConnectivityState.isValidAndroidPackage('com.apple.Bridge'),
          isFalse,
        );
        expect(
          WatchConnectivityState.isValidAndroidPackage('com.example.valid'),
          isTrue,
        );
      },
    );

    testWidgets(
      'Active transfers render localized transfer kind labels with zero raw English file/userInfo',
      tags: ['widget'],
      (tester) async {
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchConnectivityState') {
              return {
                'status': 'OK',
                'watchConnectivityLive': true,
                'watchConnectivity': _sampleWcJson(
                  activeTransfers: [
                    {
                      'transferId': _transferId,
                      'communicationId': 'com.example.FileApp',
                      'direction': 'outgoing',
                      'kind': 'file',
                      'bytesTransferred': 2048,
                      'totalBytes': 4096,
                    },
                    {
                      'transferId': '66666666-6666-4666-8666-666666666666',
                      'communicationId': 'com.example.InfoApp',
                      'direction': 'incoming',
                      'kind': 'userInfo',
                      'bytesTransferred': 512,
                      'totalBytes': 1024,
                    },
                  ],
                ),
              };
            }
            return {'status': 'OK'};
          },
        );

        await _pumpWcScreen(
          tester,
          platform: CompanionPlatform.desktop,
          home: const WatchConnectivityScreen(),
          transport: transport,
          initialConnection: _connectionMap(bindingCount: 1),
          locale: const Locale('ru'),
        );

        // Localized Russian transfer kinds rendered, zero raw English "file" or "userInfo".
        expect(find.textContaining('Исходящая • Файл •'), findsOneWidget);
        expect(
          find.textContaining('Входящая • Пользовательские данные •'),
          findsOneWidget,
        );
        expect(find.textContaining('• file •'), findsNothing);
        expect(find.textContaining('• userInfo •'), findsNothing);
      },
    );
  });
}

final class _SpySettingsStorage extends SettingsStorage {
  final VoidCallback onClearCachedFaceCollection;

  _SpySettingsStorage(
    super.prefs, {
    required this.onClearCachedFaceCollection,
  });

  @override
  Future<void> clearCachedFaceCollection() {
    onClearCachedFaceCollection();
    return super.clearCachedFaceCollection();
  }
}
