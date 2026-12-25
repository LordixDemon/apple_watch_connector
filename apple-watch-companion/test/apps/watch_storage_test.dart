import 'dart:async';
import 'dart:convert';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/watch_connection_state.dart';
import 'package:apple_watch_companion/models/watch_features.dart';
import 'package:apple_watch_companion/models/watch_storage.dart';
import 'package:apple_watch_companion/screens/my_watch/general_settings_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/my_watch_sections.dart';
import 'package:apple_watch_companion/screens/my_watch/storage_screen.dart';
import 'package:apple_watch_companion/services/rust/rust_bridge_transport.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_core_api.dart';
import '../support/fake_watch_face_api.dart';
import '../support/test_app.dart';

const _pair = '11111111-1111-4111-8111-111111111111';
const _pairB = '55555555-5555-4555-8555-555555555555';
const _epoch = '22222222-2222-4222-8222-222222222222';
const _epochB = '66666666-6666-4666-8666-666666666666';
const _reqId = '33333333-3333-4333-8333-333333333333';
const _reqId2 = '44444444-4444-4444-8444-444444444444';

Map<String, dynamic> _sampleStorageJson({
  String pair = _pair,
  String epoch = _epoch,
  int revision = 2,
  int observedAt = 1766690000000,
  int capacityBytes = 34359738368,
  int usedBytes = 12884901888,
  int availableBytes = 21474836480,
  List<Map<String, dynamic>>? categories,
  List<Map<String, dynamic>>? apps,
  bool musicSupportsPurge = true,
  bool musicCanPurge = true,
  bool photosSupportsPurge = false,
  bool photosCanPurge = false,
  Map<String, dynamic>? lastPurgeError,
}) => {
  'version': 1,
  'pair': pair,
  'epoch': epoch,
  'revision': revision,
  'observedAt': observedAt,
  'capacityBytes': capacityBytes,
  'usedBytes': usedBytes,
  'availableBytes': availableBytes,
  'usageTimeSeconds': 14400,
  'standbyTimeSeconds': 43200,
  'trusted': true,
  'partiallyCharged': false,
  'categories':
      categories ??
      [
        {
          'id': 'CAT_APPS',
          'name': 'Apps',
          'fixedBytes': 3000000000,
          'docsAndDataBytes': 1000000000,
          'purgeableBytes': 200000000,
        },
        {
          'id': 'CAT_MEDIA',
          'name': 'Media',
          'fixedBytes': 500000000,
          'docsAndDataBytes': 2000000000,
          'purgeableBytes': 500000000,
        },
        {
          'id': 'CAT_SYSTEM',
          'name': 'watchOS',
          'fixedBytes': 5684901888,
          'docsAndDataBytes': 0,
          'purgeableBytes': 0,
        },
      ],
  'apps':
      apps ??
      [
        {
          'bundleId': 'com.apple.NanoPhotos',
          'name': 'Photos',
          'bundleVersion': '1.2',
          'vendor': 'Apple Inc.',
          'fixedBytes': 2000000,
          'docsAndDataBytes': 50000000,
          'purgeableBytes': 10000000,
          'supportsManualPurge': photosSupportsPurge,
          'canPurge': photosCanPurge,
        },
        {
          'bundleId': 'com.apple.NanoMusic',
          'name': 'Music',
          'bundleVersion': '2.0',
          'vendor': 'Apple Inc.',
          'fixedBytes': 5242880,
          'docsAndDataBytes': 104857600,
          'purgeableBytes': 52428800,
          'supportsManualPurge': musicSupportsPurge,
          'canPurge': musicCanPurge,
        },
      ],
  'lastPurgeError': ?lastPurgeError,
};

Map<String, dynamic> _connectedPayload({
  String pair = _pair,
  String epoch = _epoch,
  bool connected = true,
  bool appStorage = true,
  bool telemetry = true,
  bool appManagement = true,
  int? revision,
  int? observedAt,
  int? seq,
}) => {
  'bridgeAvailable': true,
  'identityKnown': true,
  'hasPair': true,
  'pairId': pair,
  'connected': connected,
  'operationalEligible': true,
  'activationConfirmed': true,
  'productType': 'Watch7,5',
  'faceCollectionEpoch': epoch,
  'features': {
    'appStorage': appStorage,
    'telemetry': telemetry,
    'appManagement': appManagement,
  },
  if (connected && revision != null && observedAt != null) ...{
    'watchStorageObservedAt': observedAt,
    'watchStorageRevision': revision,
    'watchStorageCapacityBytes': 34359738368,
    'watchStorageUsedBytes': 12884901888,
    'watchStorageAvailableBytes': 21474836480,
    'watchStorageAppCount': 2,
    'watchStoragePair': pair,
    'watchStorageEpoch': epoch,
  },
  'watchStorageSeq': ?seq,
};

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    Strings.resetToDefault();
  });

  tearDown(Strings.resetToDefault);

  group('WatchStorageSnapshot model & WatchFeatures', () {
    test(
      'parses Android JSON and Desktop map, enforces fail-closed invariants and offline downgrade',
      () {
        final rawMap = _sampleStorageJson();
        final fromAndroid = WatchStorageSnapshot.fromBridgeResponse({
          'status': 'OK',
          'watchStorageJson': jsonEncode(rawMap),
          'watchStorageLive': true,
        });
        final fromDesktop = WatchStorageSnapshot.fromBridgeResponse({
          'status': 'OK',
          'watchStorage': rawMap,
          'watchStorageLive': true,
        });
        expect(fromAndroid, isNotNull);
        expect(fromAndroid, equals(fromDesktop));
        expect(fromAndroid!.live, isTrue);
        expect(fromAndroid.canPurgeBundle('com.apple.NanoMusic'), isTrue);
        expect(fromAndroid.canPurgeBundle('com.apple.NanoPhotos'), isFalse);
        expect(fromAndroid.usageTimeSeconds, 14400);
        expect(fromAndroid.standbyTimeSeconds, 43200);

        // Offline response forces canPurge to false while keeping supportsManualPurge.
        final offline = WatchStorageSnapshot.fromBridgeResponse({
          'status': 'OK',
          'watchStorage': rawMap,
          'watchStorageLive': false,
        });
        expect(offline, isNotNull);
        expect(offline!.live, isFalse);
        expect(offline.canPurgeBundle('com.apple.NanoMusic'), isFalse);
        expect(
          offline.findApp('com.apple.NanoMusic')!.supportsManualPurge,
          isTrue,
        );

        // asOfflineReadOnly also strips live & canPurge.
        final downgraded = fromAndroid.asOfflineReadOnly();
        expect(downgraded.live, isFalse);
        expect(downgraded.canPurgeBundle('com.apple.NanoMusic'), isFalse);

        // Fail-closed invariant violations return null.
        expect(
          WatchStorageSnapshot.fromJsonMap(
            _sampleStorageJson(musicSupportsPurge: false, musicCanPurge: true),
            live: true,
          ),
          isNull,
        );
        final floatUsage = _sampleStorageJson()..['usageTimeSeconds'] = 12.5;
        expect(
          WatchStorageSnapshot.fromJsonMap(floatUsage, live: true),
          isNull,
        );
        final dupCat = _sampleStorageJson()
          ..['categories'] = [
            {
              'id': 'CAT_APPS',
              'name': 'Apps',
              'fixedBytes': 1,
              'docsAndDataBytes': 0,
              'purgeableBytes': 0,
            },
            {
              'id': 'CAT_APPS',
              'name': 'Apps 2',
              'fixedBytes': 1,
              'docsAndDataBytes': 0,
              'purgeableBytes': 0,
            },
          ];
        expect(WatchStorageSnapshot.fromJsonMap(dupCat, live: true), isNull);

        final longCatId = _sampleStorageJson();
        (longCatId['categories'] as List)[0]['id'] = 'A' * 129;
        expect(WatchStorageSnapshot.fromJsonMap(longCatId, live: true), isNull);

        final ctrlName = _sampleStorageJson();
        (ctrlName['apps'] as List)[0]['name'] = 'Bad\u0085Name';
        expect(WatchStorageSnapshot.fromJsonMap(ctrlName, live: true), isNull);

        final badErr = _sampleStorageJson(
          lastPurgeError: {
            'bundleId': 'com.apple..evil',
            'code': 2,
            'domain': 'NSSErrorDomain',
          },
        );
        expect(WatchStorageSnapshot.fromJsonMap(badErr, live: true), isNull);

        // WatchFeatures mapping & sameUiState.
        final features = WatchFeatures.fromMap({'appStorage': true});
        expect(features.appStorage, isTrue);
        expect(WatchFeatures.featureForCommand('getWatchStorage'), 'appStorage');
        expect(
          WatchFeatures.featureForCommand('refreshWatchStorage'),
          'appStorage',
        );
        expect(
          WatchFeatures.featureForCommand('purgeWatchStorageCache'),
          'appStorage',
        );
        final s1 = WatchConnectionState.fromBridge(
          _connectedPayload(revision: 1, observedAt: 1000),
        );
        final s2 = WatchConnectionState.fromBridge(
          _connectedPayload(revision: 2, observedAt: 2000),
        );
        expect(s1.sameUiState(s2), isFalse);
      },
    );
  });

  group('RustBridgeTransport watch storage caching & TOCTOU', () {
    test(
      'caches getWatchStorage by seq, invalidates on seq/disconnect/unpair, and guards mutations',
      () async {
        var getCalls = 0;
        final api = FakeCoreApi(
          initialState: {
            'apiVersion': 1,
            'epoch': 1,
            'phase': 'OPERATIONAL',
            'adapterState': 'POWERED_ON',
            'watchReady': true,
            'operationalEligible': true,
            'activationConfirmed': true,
            'pairId': _pair,
            'faceEpoch': _epoch,
            'watchStorageSeq': 1,
            'watchStorageObservedAt': 1766690000000,
            'watchStorageRevision': 2,
            'watchStorageCapacityBytes': 34359738368,
            'watchStorageUsedBytes': 12884901888,
            'watchStorageAvailableBytes': 21474836480,
            'watchStorageAppCount': 2,
            'watchStoragePair': _pair,
            'watchStorageEpoch': _epoch,
            'devices': const [],
            'capabilities': {
              'platform': 'linux',
              'operationalIds': true,
              'features': {'appStorage': true},
            },
          },
        );
        api.onCommand = (req) {
          if (req['method'] == 'getWatchStorage') {
            getCalls++;
            final live = api.state['watchReady'] == true;
            return {
              'status': 'OK',
              'watchStorage': _sampleStorageJson(),
              'watchStorageLive': live,
              'watchStorageSeq': api.state['watchStorageSeq'],
            };
          }
          if (req['method'] == 'purgeWatchStorageCache' ||
              req['method'] == 'refreshWatchStorage') {
            return {'status': 'QUEUED', 'requestId': _reqId};
          }
          return null;
        };

        final transport = RustBridgeTransport(api, pollInterval: null);
        addTearDown(transport.dispose);
        transport.refresh();

        // Repeated getWatchStorage at same seq hits cache.
        final r1 = await transport.invoke('getWatchStorage');
        final r2 = await transport.invoke('getWatchStorage');
        expect(r1['status'], 'OK');
        expect(r2['status'], 'OK');
        expect(getCalls, 1);

        // Bumping watchStorageSeq invalidates cache.
        api.state['watchStorageSeq'] = 2;
        await transport.invoke('getWatchStorage');
        expect(getCalls, 2);

        // Invalid bundleId rejected before hitting core.
        final badBundle = await transport.invoke('purgeWatchStorageCache', {
          'pairId': _pair,
          'epoch': _epoch,
          'bundleId': '../evil',
        });
        expect(badBundle['status'], 'REJECTED');

        // Valid purge forwards with pairId/epoch/bundleId.
        final goodPurge = await transport.invoke('purgeWatchStorageCache', {
          'pairId': _pair,
          'epoch': _epoch,
          'bundleId': 'com.apple.NanoMusic',
        });
        expect(goodPurge['status'], 'QUEUED');

        // TOCTOU epoch change between pre-refresh and post-refresh rejects purge.
        api.state['faceEpoch'] = _epochB;
        api.state['watchStorageEpoch'] = _epochB;
        final toctou = await transport.invoke('purgeWatchStorageCache', {
          'pairId': _pair,
          'epoch': _epoch,
          'bundleId': 'com.apple.NanoMusic',
        });
        expect(toctou['status'], 'UNAVAILABLE');

        // Offline getWatchStorage succeeds when hasPair is true.
        api.state['watchReady'] = false;
        api.state['phase'] = 'IDLE';
        final offlineResp = await transport.invoke('getWatchStorage');
        expect(offlineResp['status'], 'OK');
        expect(offlineResp['watchStorageLive'], isFalse);
      },
    );
  });

  group('WatchProvider storage lifecycle & non-looping failure latch', () {
    test(
      'target-scoped failure latch does not spin or poison newly arrived revisions, and disconnect downgrades to read-only',
      () async {
        var getCalls = 0;
        var shouldFail = true;
        var currentRev = 2;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchStorage') {
              getCalls++;
              if (shouldFail) return {'status': 'UNAVAILABLE'};
              return {
                'status': 'OK',
                'watchStorage': _sampleStorageJson(revision: currentRev),
                'watchStorageLive': true,
              };
            }
            if (method == 'unpairWatch') return {'status': 'APPLIED'};
            return {'status': 'QUEUED', 'requestId': _reqId};
          },
        );
        final prefs = await SharedPreferences.getInstance();
        final bridge = WatchBridgeService(transport: transport);
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        addTearDown(() async {
          provider.dispose();
          bridge.dispose();
          await transport.close();
        });

        transport.publishConnection(
          _connectedPayload(revision: 2, observedAt: 1000),
        );
        await Future<void>.delayed(Duration.zero);

        // Initial fetch fails once and latches for revision 2 (no spin loop on repeated broadcasts).
        await provider.getWatchStorage();
        expect(getCalls, 1);
        transport.publishConnection(
          _connectedPayload(revision: 2, observedAt: 1000),
        );
        await Future<void>.delayed(Duration.zero);
        expect(getCalls, 1);

        // New revision 3 clears the target-scoped failure latch and fetches cleanly!
        shouldFail = false;
        currentRev = 3;
        transport.publishConnection(
          _connectedPayload(revision: 3, observedAt: 2000),
        );
        await Future<void>.delayed(const Duration(milliseconds: 20));
        expect(getCalls, 2);
        expect(provider.watchStorageSnapshot?.revision, 3);
        expect(provider.watchStorageSnapshot?.live, isTrue);
        expect(
          provider.watchStorageSnapshot?.canPurgeBundle('com.apple.NanoMusic'),
          isTrue,
        );

        // Disconnect immediately downgrades cached snapshot to offline read-only.
        transport.publishConnection(_connectedPayload(connected: false));
        await Future<void>.delayed(Duration.zero);
        expect(provider.watchStorageSnapshot, isNotNull);
        expect(provider.watchStorageSnapshot!.live, isFalse);
        expect(
          provider.watchStorageSnapshot!.canPurgeBundle('com.apple.NanoMusic'),
          isFalse,
        );

        // clearLocalPairing wipes storage cache completely.
        await provider.clearLocalPairing();
        expect(provider.watchStorageSnapshot, isNull);
      },
    );

    test(
      'rejects mismatched pair snapshots on direct mid-flight pair swap without overwriting new pair state',
      () async {
        final firstFetch = Completer<Map<String, dynamic>>();
        var getCalls = 0;
        var returnStalePair = false;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchStorage') {
              getCalls++;
              if (getCalls == 1) {
                return firstFetch.future;
              }
              if (returnStalePair) {
                return {
                  'status': 'OK',
                  'watchStorage': _sampleStorageJson(
                    pair: _pair,
                    epoch: _epoch,
                    revision: 5,
                  ),
                  'watchStorageLive': true,
                };
              }
              return {
                'status': 'OK',
                'watchStorage': _sampleStorageJson(
                  pair: _pairB,
                  epoch: _epochB,
                  revision: 1,
                ),
                'watchStorageLive': true,
              };
            }
            return {'status': 'QUEUED', 'requestId': _reqId};
          },
        );
        final prefs = await SharedPreferences.getInstance();
        final bridge = WatchBridgeService(transport: transport);
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        addTearDown(() async {
          provider.dispose();
          bridge.dispose();
          await transport.close();
        });

        transport.publishConnection(
          _connectedPayload(pair: _pair, epoch: _epoch, revision: 2, observedAt: 1000),
        );
        await Future<void>.delayed(Duration.zero);

        // Start initial fetch for _pair before any snapshot is loaded (_loadedWatchStoragePair == null).
        final pending = provider.getWatchStorage();
        expect(getCalls, 1);

        // Directly swap to _pairB while first fetch is still in flight.
        transport.publishConnection(
          _connectedPayload(
            pair: _pairB,
            epoch: _epochB,
            revision: 1,
            observedAt: 2000,
          ),
        );
        await Future<void>.delayed(Duration.zero);

        // Resolve first fetch with stale _pair snapshot -> ignored (returns null),
        // then automatically fetches _pairB's snapshot cleanly.
        firstFetch.complete({
          'status': 'OK',
          'watchStorage': _sampleStorageJson(pair: _pair, epoch: _epoch, revision: 2),
          'watchStorageLive': true,
        });
        expect(await pending, isNull);
        await Future<void>.delayed(const Duration(milliseconds: 20));
        expect(getCalls, 2);
        expect(provider.watchStorageSnapshot?.pair, _pairB);
        expect(provider.watchStorageSnapshot?.revision, 1);

        // If bridge later returns a mismatched pair for a newer revision on _pairB,
        // existing _pairB snapshot is preserved and failure latches without spinning.
        returnStalePair = true;
        transport.publishConnection(
          _connectedPayload(
            pair: _pairB,
            epoch: _epochB,
            revision: 5,
            observedAt: 5000,
          ),
        );
        await Future<void>.delayed(const Duration(milliseconds: 20));
        expect(getCalls, 3);
        expect(provider.watchStorageSnapshot?.pair, _pairB);
        expect(provider.watchStorageSnapshot?.revision, 1);
        transport.publishConnection(
          _connectedPayload(
            pair: _pairB,
            epoch: _epochB,
            revision: 5,
            observedAt: 5000,
          ),
        );
        await Future<void>.delayed(Duration.zero);
        expect(getCalls, 3);
      },
    );
  });

  group('StorageScreen UI & entry-point guards', () {
    testWidgets(
      'renders segmented bar, sorted apps with localized catalog names, and fail-closed purge flow',
      tags: ['widget'],
      (tester) async {
        final purgeCalls = <Map<String, dynamic>>[];
        final refreshCalls = <Map<String, dynamic>>[];
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchStorage') {
              return {
                'status': 'OK',
                'watchStorage': _sampleStorageJson(),
                'watchStorageLive': true,
              };
            }
            if (method == 'getWatchApps') {
              return {
                'status': 'OK',
                'watchAppsLive': true,
                'watchApps': {
                  'version': 1,
                  'pair': _pair,
                  'epoch': _epoch,
                  'revision': 1,
                  'observedAt': 1766690000000,
                  'reunionComplete': true,
                  'appInfoComplete': true,
                  'removabilityObserved': true,
                  'availableSystemAppsObserved': true,
                  'installed': [
                    {
                      'bundleId': 'com.apple.NanoMusic',
                      'name': 'Music',
                      'localizedNames': {'en': 'Apple Music'},
                      'appType': 1,
                      'appMode': 3,
                      'removability': 3,
                      'canUninstall': false,
                      'placeholder': false,
                      'beta': false,
                      'profileValidated': false,
                    },
                  ],
                  'availableSystem': const [],
                },
              };
            }
            if (method == 'refreshWatchStorage') {
              refreshCalls.add(Map<String, dynamic>.from(args ?? const {}));
              return {'status': 'QUEUED', 'requestId': _reqId};
            }
            if (method == 'purgeWatchStorageCache') {
              purgeCalls.add(Map<String, dynamic>.from(args ?? const {}));
              return {'status': 'QUEUED', 'requestId': _reqId2};
            }
            return {'status': 'QUEUED'};
          },
        );

        final harness = await pumpWithWatchProviders(
          tester,
          const StorageScreen(),
          transport: transport,
          initialConnection: _connectedPayload(
            revision: 2,
            observedAt: 1766690000000,
          ),
        );
        // Load watch app catalog too so localized cross-reference is active.
        await harness.provider.getWatchApps();
        await tester.pumpAndSettle();

        // Segmented bar card and used/capacity text rendered.
        expect(find.byKey(const ValueKey('watch-storage-bar-card')), findsOneWidget);
        expect(find.textContaining('12.9 GB'), findsOneWidget);
        expect(find.textContaining('34.4 GB'), findsOneWidget);

        // Localized app name from WatchAppCatalog ('Apple Music') shown and sorted above Photos.
        expect(find.text('Apple Music'), findsOneWidget);
        expect(find.text('Photos'), findsWidgets);
        final musicY = tester.getTopLeft(find.text('Apple Music')).dy;
        final photosY = tester.getTopLeft(find.text('Photos').last).dy;
        expect(musicY, lessThan(photosY));

        // Open Music detail screen -> shows breakdown & Purge Cache button.
        await tester.tap(find.text('Apple Music'));
        await tester.pumpAndSettle();
        expect(find.text('App Size'), findsOneWidget);
        expect(find.text('Documents & Data'), findsOneWidget);
        expect(find.text('Purgeable Cache'), findsOneWidget);
        expect(
          find.byKey(const ValueKey('watch-storage-purge-button')),
          findsOneWidget,
        );

        // Tap Purge Cache -> confirmation dialog -> confirm -> dispatches purgeWatchStorageCache.
        await tester.tap(
          find.byKey(const ValueKey('watch-storage-purge-button')),
        );
        await tester.pumpAndSettle();
        expect(find.byType(CupertinoAlertDialog), findsOneWidget);
        await tester.tap(find.text('Purge Cache').last);
        // Do not pumpAndSettle while the in-flight CupertinoActivityIndicator spins.
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 300));

        expect(purgeCalls, hasLength(1));
        expect(purgeCalls.single['bundleId'], 'com.apple.NanoMusic');
        expect(find.text('Request sent to Apple Watch…'), findsOneWidget);

        // Confirm operation status clears spinner cleanly.
        transport.publishOperation({
          'requestId': _reqId2,
          'status': 'APP_RESPONSE_RECEIVED',
        });
        await tester.pumpAndSettle();
        expect(
          find.text('Cache purge confirmed by Apple Watch.'),
          findsOneWidget,
        );

        // Navigate back and open Photos (supportsManualPurge == false) -> NO Purge button!
        Navigator.of(tester.element(find.text('App Size'))).pop();
        await tester.pumpAndSettle();
        await tester.tap(find.text('Photos').last);
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('watch-storage-purge-button')),
          findsNothing,
        );
        expect(
          find.text(
            'This app does not support manual cache purging on watchOS.',
          ),
          findsOneWidget,
        );
        // On-demand only: no redundant refreshWatchStorage when snapshot was already observed.
        expect(refreshCalls, isEmpty);
      },
    );

    testWidgets(
      'MyWatchSettingsGroups, search results, and GeneralSettingsScreen expose Storage when only appStorage is enabled',
      tags: ['widget'],
      (tester) async {
        final connState = WatchConnectionState.fromBridge(
          _connectedPayload(
            appStorage: true,
            telemetry: false,
            appManagement: false,
          ),
        );
        await pumpWithWatchProviders(
          tester,
          CupertinoPageScaffold(
            child: ListView(
              children: [
                MyWatchSettingsGroups(
                  connection: connState,
                  updateBadge: false,
                  onPushScreen: (_) {},
                ),
                MyWatchSettingsSearchResults(
                  connection: connState,
                  query: 'storage',
                  onOpenConnection: () {},
                  onOpenFaceLibrary: () {},
                  onPushScreen: (_) {},
                ),
              ],
            ),
          ),
          initialConnection: _connectedPayload(
            appStorage: true,
            telemetry: false,
            appManagement: false,
          ),
        );
        expect(find.text('Storage'), findsNWidgets(2));

        await pumpWithWatchProviders(
          tester,
          const GeneralSettingsScreen(),
          initialConnection: _connectedPayload(
            appStorage: true,
            telemetry: false,
            appManagement: false,
          ),
        );
        expect(find.text('Storage'), findsOneWidget);
      },
    );

    testWidgets(
      'displays offline read-only banner and lastPurgeError banner while hiding Purge Cache button',
      tags: ['widget'],
      (tester) async {
        final offlineTransport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchStorage') {
              return {
                'status': 'OK',
                'watchStorage': _sampleStorageJson(
                  lastPurgeError: {
                    'bundleId': 'com.apple.NanoMusic',
                    'code': 2,
                    'domain': 'NSSErrorDomain',
                  },
                ),
                'watchStorageLive': false,
              };
            }
            return {'status': 'UNAVAILABLE'};
          },
        );
        await pumpWithWatchProviders(
          tester,
          const StorageScreen(),
          transport: offlineTransport,
          initialConnection: _connectedPayload(connected: false),
        );
        expect(
          find.textContaining('Showing last saved storage usage'),
          findsOneWidget,
        );
        expect(
          find.textContaining('Could not purge cache for Music (error 2).'),
          findsOneWidget,
        );
        await tester.tap(find.text('Music'));
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('watch-storage-purge-button')),
          findsNothing,
        );
        expect(
          find.text('Connect Apple Watch to purge cached data.'),
          findsOneWidget,
        );
      },
    );

    testWidgets(
      'connected screen with no snapshot triggers silent on-demand refreshWatchStorage and suppresses toast',
      tags: ['widget'],
      (tester) async {
        var silentRefreshCount = 0;
        final freshTransport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchStorage') {
              return {
                'status': 'OK',
                'watchStorage': null,
                'watchStorageLive': false,
              };
            }
            if (method == 'refreshWatchStorage') {
              silentRefreshCount++;
              return {'status': 'QUEUED', 'requestId': _reqId};
            }
            return {'status': 'QUEUED'};
          },
        );
        await pumpWithWatchProviders(
          tester,
          const StorageScreen(),
          transport: freshTransport,
          initialConnection: _connectedPayload(connected: true),
          settle: false,
        );
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));
        expect(silentRefreshCount, 1);
        expect(find.text('Request sent to Apple Watch…'), findsNothing);
        expect(
          find.text('Calculating Apple Watch storage…'),
          findsOneWidget,
        );
      },
    );

    testWidgets(
      'reconnecting while viewing offline cached snapshot triggers silent refresh and updates to live without stuck spinner',
      tags: ['widget'],
      (tester) async {
        var liveReady = false;
        var refreshCalls = 0;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchStorage') {
              return {
                'status': 'OK',
                'watchStorage': _sampleStorageJson(revision: liveReady ? 3 : 1),
                'watchStorageLive': liveReady,
              };
            }
            if (method == 'refreshWatchStorage') {
              refreshCalls++;
              return {'status': 'QUEUED', 'requestId': _reqId};
            }
            return {'status': 'QUEUED'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const StorageScreen(),
          transport: transport,
          initialConnection: _connectedPayload(connected: false),
        );
        expect(refreshCalls, 0);
        expect(
          find.textContaining('Showing last saved storage usage'),
          findsOneWidget,
        );
        expect(find.text('Calculating Apple Watch storage…'), findsNothing);

        // Watch connects with no observed storage metadata yet -> schedules silent refresh.
        transport.publishConnection(_connectedPayload(connected: true));
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));
        expect(refreshCalls, 1);
        expect(find.text('Request sent to Apple Watch…'), findsNothing);
        expect(
          find.text('Calculating Apple Watch storage…'),
          findsOneWidget,
        );
        expect(
          find.textContaining('Showing last saved storage usage'),
          findsNothing,
        );

        // Watch responds with live snapshot -> calculating spinner clears and live actions unlock.
        liveReady = true;
        transport.publishConnection(
          _connectedPayload(
            connected: true,
            revision: 3,
            observedAt: 1766690003000,
          ),
        );
        transport.publishOperation({
          'requestId': _reqId,
          'status': 'APP_RESPONSE_RECEIVED',
        });
        await tester.pumpAndSettle();
        expect(find.text('Calculating Apple Watch storage…'), findsNothing);
        expect(
          find.textContaining('Showing last saved storage usage'),
          findsNothing,
        );

        await tester.tap(find.text('Music'));
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('watch-storage-purge-button')),
          findsOneWidget,
        );
      },
    );

    testWidgets(
      'failed refresh (FAILED, EXPIRED, UNAVAILABLE) clears calculating spinner and keeps offline banner visible on stale cached snapshot',
      tags: ['widget'],
      (tester) async {
        var refreshAttempt = 0;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchStorage') {
              return {
                'status': 'OK',
                'watchStorage': _sampleStorageJson(revision: 1),
                'watchStorageLive': false,
              };
            }
            if (method == 'refreshWatchStorage') {
              refreshAttempt++;
              if (refreshAttempt == 1) {
                return {'status': 'QUEUED', 'requestId': _reqId};
              }
              if (refreshAttempt == 2) {
                return {'status': 'QUEUED', 'requestId': _reqId2};
              }
              return {'status': 'UNAVAILABLE'};
            }
            return {'status': 'QUEUED'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const StorageScreen(),
          transport: transport,
          initialConnection: _connectedPayload(connected: true),
          settle: false,
        );
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));
        expect(refreshAttempt, 1);
        expect(
          find.text('Calculating Apple Watch storage…'),
          findsOneWidget,
        );

        // 1. Silent refresh finishes with FAILED -> spinner clears & offline banner appears.
        transport.publishOperation({
          'requestId': _reqId,
          'status': 'FAILED',
        });
        await tester.pumpAndSettle();
        expect(find.text('Calculating Apple Watch storage…'), findsNothing);
        expect(
          find.textContaining('Showing last saved storage usage'),
          findsOneWidget,
        );
        expect(find.byIcon(CupertinoIcons.refresh), findsOneWidget);

        // 2. Manual refresh finishes with EXPIRED -> spinner clears & offline banner stays visible.
        await tester.tap(find.byIcon(CupertinoIcons.refresh));
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));
        expect(refreshAttempt, 2);
        expect(
          find.text('Calculating Apple Watch storage…'),
          findsOneWidget,
        );
        transport.publishOperation({
          'requestId': _reqId2,
          'status': 'EXPIRED',
        });
        await tester.pumpAndSettle();
        expect(find.text('Calculating Apple Watch storage…'), findsNothing);
        expect(
          find.textContaining('Showing last saved storage usage'),
          findsOneWidget,
        );
        expect(
          find.text('Apple Watch could not complete the storage request.'),
          findsOneWidget,
        );

        // 3. Manual refresh returns UNAVAILABLE -> spinner clears & offline banner stays visible.
        await tester.tap(find.byIcon(CupertinoIcons.refresh));
        await tester.pumpAndSettle();
        expect(refreshAttempt, 3);
        expect(find.text('Calculating Apple Watch storage…'), findsNothing);
        expect(
          find.textContaining('Showing last saved storage usage'),
          findsOneWidget,
        );
        expect(
          find.text(
            'Apple Watch is unavailable. Check the connection and try again.',
          ),
          findsOneWidget,
        );
      },
    );

    testWidgets(
      'segmented storage bar handles capacityBytes == 0, categories sum > capacityBytes, and 2^53-scale byte counts without int64 overflow',
      tags: ['widget'],
      (tester) async {
        const halfMax = 4500000000000000;
        var currentSnapshot = _sampleStorageJson(
          revision: 2,
          capacityBytes: 0,
          usedBytes: halfMax * 2,
          availableBytes: 0,
          categories: const [
            {
              'id': 'CAT_APPS',
              'name': 'Apps',
              'fixedBytes': halfMax,
              'docsAndDataBytes': 0,
              'purgeableBytes': 0,
            },
            {
              'id': 'CAT_MEDIA',
              'name': 'Media',
              'fixedBytes': halfMax,
              'docsAndDataBytes': 0,
              'purgeableBytes': 0,
            },
          ],
        );

        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchStorage') {
              return {
                'status': 'OK',
                'watchStorage': currentSnapshot,
                'watchStorageLive': true,
              };
            }
            return {'status': 'QUEUED'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const StorageScreen(),
          transport: transport,
          initialConnection: _connectedPayload(
            revision: 2,
            observedAt: 1766690000000,
          ),
        );
        expect(tester.takeException(), isNull);

        List<int> barFlexes() {
          final barClip = find.descendant(
            of: find.byKey(const ValueKey('watch-storage-bar-card')),
            matching: find.byType(ClipRRect),
          );
          final expandedWidgets = tester
              .widgetList<Expanded>(
                find.descendant(of: barClip, matching: find.byType(Expanded)),
              )
              .toList(growable: false);
          return expandedWidgets.map((e) => e.flex).toList(growable: false);
        }

        // Case 1: capacityBytes == 0 with two 4.5e15-byte categories (sum > capacityBytes).
        expect(barFlexes(), [5000, 5000]);

        // Case 2: non-zero capacityBytes smaller than categories sum, plus 2^53-scale values.
        currentSnapshot = _sampleStorageJson(
          revision: 3,
          capacityBytes: 3000000000000000,
          usedBytes: halfMax * 2,
          availableBytes: 0,
          categories: const [
            {
              'id': 'CAT_APPS',
              'name': 'Apps',
              'fixedBytes': halfMax,
              'docsAndDataBytes': 0,
              'purgeableBytes': 0,
            },
            {
              'id': 'CAT_MEDIA',
              'name': 'Media',
              'fixedBytes': halfMax,
              'docsAndDataBytes': 0,
              'purgeableBytes': 0,
            },
          ],
        );
        transport.publishConnection(
          _connectedPayload(revision: 3, observedAt: 1766690001000),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(barFlexes(), [5000, 5000]);

        // Case 3: 2^53-scale freeBytes alongside 2^53-scale category segment.
        currentSnapshot = _sampleStorageJson(
          revision: 4,
          capacityBytes: halfMax * 2,
          usedBytes: halfMax,
          availableBytes: halfMax,
          categories: const [
            {
              'id': 'CAT_APPS',
              'name': 'Apps',
              'fixedBytes': halfMax,
              'docsAndDataBytes': 0,
              'purgeableBytes': 0,
            },
          ],
        );
        transport.publishConnection(
          _connectedPayload(revision: 4, observedAt: 1766690002000),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(barFlexes(), [5000, 5000]);
      },
    );

    testWidgets(
      'app storage detail surfaces exact purgeError code on failed purge and hides Purge Cache fail-closed when app disappears from live snapshot',
      tags: ['widget'],
      (tester) async {
        var currentSnapshot = _sampleStorageJson(revision: 2);
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchStorage') {
              return {
                'status': 'OK',
                'watchStorage': currentSnapshot,
                'watchStorageLive': true,
              };
            }
            if (method == 'purgeWatchStorageCache') {
              return {'status': 'QUEUED', 'requestId': _reqId2};
            }
            return {'status': 'QUEUED'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const StorageScreen(),
          transport: transport,
          initialConnection: _connectedPayload(
            revision: 2,
            observedAt: 1766690000000,
          ),
        );

        // Open Music detail screen -> Purge Cache button visible.
        await tester.tap(find.text('Music'));
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('watch-storage-purge-button')),
          findsOneWidget,
        );

        // Trigger purge -> confirm -> Watch reports FAILED and updated snapshot carries exact error code 42.
        await tester.tap(
          find.byKey(const ValueKey('watch-storage-purge-button')),
        );
        await tester.pumpAndSettle();
        await tester.tap(find.text('Purge Cache').last);
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));

        currentSnapshot = _sampleStorageJson(
          revision: 3,
          lastPurgeError: const {
            'bundleId': 'com.apple.NanoMusic',
            'code': 42,
            'domain': 'NSSErrorDomain',
          },
        );
        transport.publishOperation({
          'requestId': _reqId2,
          'status': 'FAILED',
        });
        await tester.pumpAndSettle();

        // Exact Watch purgeError code banner is preferred over generic status failure text.
        expect(
          find.text('Could not purge cache for Music (error 42).'),
          findsOneWidget,
        );
        expect(
          find.text('Apple Watch could not complete the storage request.'),
          findsNothing,
        );

        // Fresh live snapshot arrives WITHOUT com.apple.NanoMusic -> Purge Cache hidden fail-closed
        // (never falling back to stale widget.initialApp.canPurge).
        currentSnapshot = _sampleStorageJson(
          revision: 4,
          apps: const [
            {
              'bundleId': 'com.apple.NanoPhotos',
              'name': 'Photos',
              'bundleVersion': '1.2',
              'vendor': 'Apple Inc.',
              'fixedBytes': 2000000,
              'docsAndDataBytes': 50000000,
              'purgeableBytes': 10000000,
              'supportsManualPurge': false,
              'canPurge': false,
            },
          ],
        );
        transport.publishConnection(
          _connectedPayload(revision: 4, observedAt: 1766690005000),
        );
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('watch-storage-purge-button')),
          findsNothing,
        );
      },
    );
  });
}
