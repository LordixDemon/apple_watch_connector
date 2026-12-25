import 'dart:async';
import 'dart:convert';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/watch_app_preferences.dart';
import 'package:apple_watch_companion/models/watch_connection_state.dart';
import 'package:apple_watch_companion/models/watch_features.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/app_store_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/app_view_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/display_brightness_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/general_settings_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/installed_apps_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/my_watch_sections.dart';
import 'package:apple_watch_companion/services/rust/rust_bridge_transport.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/theme/ios_theme.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../support/bridge_fixtures.dart';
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

Map<String, dynamic> _samplePrefsJson({
  String pair = _pair,
  String epoch = _epoch,
  int revision = 4,
  int observedAt = 1766700000000,
  bool canEdit = true,
  bool activeDsidPresent = true,
  bool autoDownloadsEnabled = false,
  bool autoUpdatesEnabled = true,
  List<Map<String, dynamic>>? iconNodes,
  List<String>? favoriteIds,
  int maxFavorites = 10,
  List<Map<String, dynamic>>? returnToAppApps,
  List<Map<String, dynamic>>? backlightApps,
  List<Map<String, dynamic>>? liveActivitiesApps,
  int depthBehavior = 1,
  String? depthBundleId = 'com.apple.Depth',
  int depthThreshold = 0,
  bool stingEnabled = true,
  Map<String, bool>? stingActions,
}) => {
  'version': 1,
  'pair': pair,
  'epoch': epoch,
  'revision': revision,
  'observedAt': observedAt,
  'canEdit': canEdit,
  'appStore': {
    'observed': true,
    'activeDsidPresent': activeDsidPresent,
    'autoDownloadsEnabled': autoDownloadsEnabled,
    'autoUpdatesEnabled': autoUpdatesEnabled,
  },
  'iconPositions': {
    'observed': true,
    'verticalOnly': true,
    'lastReason': 2,
    'nodes':
        iconNodes ??
        [
          {'bundleId': 'com.apple.NanoClock', 'q': 0, 'r': 0},
          {'bundleId': 'com.apple.NanoMusic', 'q': 1, 'r': -1},
          {'bundleId': 'com.apple.ActivityMonitorApp', 'q': -1, 'r': 1},
        ],
  },
  'favorites': {
    'observed': true,
    'maxFavorites': maxFavorites,
    'bundleIds':
        favoriteIds ?? ['com.apple.ActivityMonitorApp', 'com.apple.NanoMusic'],
  },
  'liveActivities': {
    'observed': true,
    'globalAllow': true,
    'globalAutoLaunch': true,
    'apps':
        liveActivitiesApps ??
        [
          {
            'bundleId': 'com.apple.NanoMusic',
            'allow': true,
            'autoLaunchBehavior': 1,
          },
        ],
  },
  'backlightPrivacy': {
    'observed': true,
    'globalPrivateForApp': false,
    'globalPrivateForNotification': false,
    'globalPrivateForLiveActivities': false,
    'apps':
        backlightApps ??
        [
          {
            'bundleId': 'com.apple.NanoMusic',
            'privateForApp': true,
            'privateForNotification': false,
            'privateForLiveActivities': true,
          },
        ],
  },
  'returnToApp': {
    'observed': true,
    'apps':
        returnToAppApps ??
        [
          {
            'bundleId': 'com.apple.NanoMusic',
            'customTimeoutSeconds': 3600,
            'sessionCapable': true,
            'alwaysReturnInSession': true,
          },
          {
            'bundleId': 'com.apple.NanoClock',
            'sessionCapable': false,
            'alwaysReturnInSession': false,
          },
        ],
  },
  'depthAutoLaunch': {
    'observed': true,
    'behavior': depthBehavior,
    'bundleId': ?depthBundleId,
    'threshold': depthThreshold,
  },
  'stingQuickSwitch': {
    'observed': true,
    'enabled': stingEnabled,
    'actionAvailability':
        stingActions ?? {'StartWorkout': true, 'LaunchFlashlight': false},
  },
};

Map<String, dynamic> _sampleCatalogJson({
  String pair = _pair,
  String epoch = _epoch,
}) => {
  'version': 1,
  'pair': pair,
  'epoch': epoch,
  'revision': 2,
  'observedAt': 1766700000000,
  'reunionComplete': true,
  'appInfoComplete': true,
  'removabilityObserved': true,
  'availableSystemAppsObserved': true,
  'installed': [
    {
      'bundleId': 'com.apple.NanoClock',
      'name': 'Clock',
      'localizedNames': {'en': 'Clock', 'ru': 'Часы'},
      'appType': 1,
      'appMode': 3,
      'removability': 3,
      'canUninstall': false,
      'placeholder': false,
      'beta': false,
      'profileValidated': false,
    },
    {
      'bundleId': 'com.apple.NanoMusic',
      'name': 'Music',
      'localizedNames': {'en': 'Music', 'ru': 'Музыка'},
      'appType': 1,
      'appMode': 3,
      'removability': 1,
      'canUninstall': true,
      'placeholder': false,
      'beta': false,
      'profileValidated': false,
    },
    {
      'bundleId': 'com.apple.ActivityMonitorApp',
      'name': 'Activity',
      'appType': 1,
      'appMode': 3,
      'removability': 3,
      'canUninstall': false,
      'placeholder': false,
      'beta': false,
      'profileValidated': false,
    },
  ],
  'availableSystem': [],
};

Map<String, dynamic> _connectedPayload({
  String pair = _pair,
  String epoch = _epoch,
  bool connected = true,
  bool appLayout = true,
  bool appManagement = true,
  bool watchSettings = true,
  bool notifications = true,
  int? revision = 4,
  int? observedAt = 1766700000000,
  int? seq,
  Map<String, dynamic> watchSettingsMap = const {},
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
    'appLayout': appLayout,
    'appManagement': appManagement,
    'watchSettings': watchSettings,
    'notificationRelay': notifications,
    'telemetry': true,
    'softwareUpdates': true,
  },
  'watchSettings': watchSettingsMap,
  if (connected && revision != null && observedAt != null) ...{
    'watchAppPrefsObservedAt': observedAt,
    'watchAppPrefsRevision': revision,
    'watchAppPrefsIconCount': 3,
    'watchAppPrefsFavoritesCount': 2,
    'watchAppPrefsAppStoreReady': true,
    'watchAppPrefsPair': pair,
    'watchAppPrefsEpoch': epoch,
  },
  'watchAppPrefsSeq': ?seq,
};

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    Strings.resetToDefault();
  });

  tearDown(Strings.resetToDefault);

  group('WatchAppPreferencesSnapshot model & WatchFeatures', () {
    test(
      'parses Android JSON and Desktop map identically, enforces fail-closed invariants and offline downgrade',
      tags: ['unit'],
      () {
        final rawMap = _samplePrefsJson();
        final fromAndroid = WatchAppPreferencesSnapshot.fromBridgeResponse({
          'status': 'OK',
          'watchAppPrefsJson': jsonEncode(rawMap),
          'watchAppPrefsLive': true,
        });
        final fromDesktop = WatchAppPreferencesSnapshot.fromBridgeResponse({
          'status': 'OK',
          'watchAppPrefs': rawMap,
          'watchAppPrefsLive': true,
        });
        expect(fromAndroid, isNotNull);
        expect(fromAndroid, equals(fromDesktop));
        expect(fromAndroid.hashCode, equals(fromDesktop.hashCode));
        expect(fromAndroid!.live, isTrue);
        expect(fromAndroid.canEdit, isTrue);
        expect(fromAndroid.appStore.activeDsidPresent, isTrue);
        expect(fromAndroid.iconPositions.nodes.length, 3);
        expect(fromAndroid.favorites.bundleIds.length, 2);

        // Offline response forces live=false and canEdit=false.
        final offline = WatchAppPreferencesSnapshot.fromBridgeResponse({
          'status': 'OK',
          'watchAppPrefs': rawMap,
          'watchAppPrefsLive': false,
        });
        expect(offline, isNotNull);
        expect(offline!.live, isFalse);
        expect(offline.canEdit, isFalse);

        // asOfflineReadOnly also strips live & canEdit.
        final downgraded = fromAndroid.asOfflineReadOnly();
        expect(downgraded.live, isFalse);
        expect(downgraded.canEdit, isFalse);

        // Fail-closed rejections.
        final badCases = <Map<String, dynamic>>[
          {..._samplePrefsJson(), 'version': 2},
          {..._samplePrefsJson(), 'pair': 'not-a-uuid'},
          {
            ..._samplePrefsJson(),
            'appStore': {
              'observed': true,
              'activeDsidPresent': true,
              'activeDsid': 12345,
              'autoDownloadsEnabled': false,
              'autoUpdatesEnabled': true,
            },
          },
          _samplePrefsJson(
            iconNodes: [
              {'bundleId': 'com.apple.NanoClock', 'q': 1001, 'r': 0},
            ],
          ),
          _samplePrefsJson(
            iconNodes: [
              {'bundleId': 'com.apple.NanoClock', 'q': 0, 'r': 0},
              {'bundleId': 'com.apple.NanoClock', 'q': 1, 'r': 0},
            ],
          ),
          _samplePrefsJson(maxFavorites: 33),
          _samplePrefsJson(
            liveActivitiesApps: [
              {
                'bundleId': 'com.apple.NanoMusic',
                'allow': true,
                'autoLaunchBehavior': 3,
              },
            ],
          ),
          _samplePrefsJson(
            returnToAppApps: [
              {
                'bundleId': 'com.apple.NanoMusic',
                'customTimeoutSeconds': -2,
                'sessionCapable': true,
                'alwaysReturnInSession': false,
              },
            ],
          ),
          _samplePrefsJson(depthThreshold: 2),
          _samplePrefsJson(stingActions: {'bad key': true}),
          _samplePrefsJson(
            favoriteIds: ['com.apple..traversal'],
          ),
          _samplePrefsJson(
            liveActivitiesApps: [
              {
                'bundleId': 'com.apple.Carousel.AllApps',
                'allow': true,
                'autoLaunchBehavior': 1,
              },
            ],
          ),
          _samplePrefsJson(
            backlightApps: [
              {
                'bundleId': 'com.apple.Carousel.AllApps',
                'privateForApp': true,
                'privateForNotification': false,
                'privateForLiveActivities': false,
              },
            ],
          ),
          _samplePrefsJson(
            returnToAppApps: [
              {
                'bundleId': 'com.apple.Carousel.AllApps',
                'customTimeoutSeconds': 120,
                'sessionCapable': false,
                'alwaysReturnInSession': false,
              },
            ],
          ),
        ];
        for (final bad in badCases) {
          expect(
            WatchAppPreferencesSnapshot.fromJsonMap(bad, live: true),
            isNull,
            reason: 'Expected fail-closed rejection for $bad',
          );
        }

        // Control char rejection in JSON string.
        expect(
          WatchAppPreferencesSnapshot.fromJsonString(
            '${jsonEncode(rawMap)}\u0085',
            live: true,
          ),
          isNull,
        );

        // Delta encoders & validation.
        expect(
          jsonDecode(
            WatchAppPreferencesSnapshot.encodeAppStoreDelta(
              autoDownloadsEnabled: true,
            )!,
          ),
          {'kind': 'appStore', 'autoDownloadsEnabled': true},
        );
        expect(
          jsonDecode(
            WatchAppPreferencesSnapshot.encodeIconMoveDelta(
              moveBundleId: 'com.apple.NanoMusic',
              toIndex: 0,
            )!,
          ),
          {
            'kind': 'iconPositions',
            'moveBundleId': 'com.apple.NanoMusic',
            'toIndex': 0,
          },
        );
        expect(
          WatchAppPreferencesSnapshot.encodeDepthAutoLaunchDelta(
            behavior: 1,
            threshold: 0,
          ),
          isNull,
        );
        // Track A delta contract parity: reject GLOBAL_ALL_APPS, non-allowlisted timeout 60, and empty stingQuickSwitch.
        expect(
          WatchAppPreferencesSnapshot.encodeLiveActivitiesAppDelta(
            bundleId: 'com.apple.Carousel.AllApps',
            allow: true,
          ),
          isNull,
        );
        expect(
          WatchAppPreferencesSnapshot.encodeBacklightPrivacyAppDelta(
            bundleId: 'com.apple.Carousel.AllApps',
            privateForApp: true,
          ),
          isNull,
        );
        expect(
          WatchAppPreferencesSnapshot.encodeReturnToAppDelta(
            bundleId: 'com.apple.Carousel.AllApps',
            includeCustomTimeout: true,
            customTimeoutSeconds: 120,
          ),
          isNull,
        );
        expect(
          WatchAppPreferencesSnapshot.encodeReturnToAppDelta(
            bundleId: 'com.apple.NanoMusic',
            includeCustomTimeout: true,
            customTimeoutSeconds: 60,
          ),
          isNull,
        );
        for (final validTimeout in const [null, -1, 120, 3600]) {
          expect(
            WatchAppPreferencesSnapshot.encodeReturnToAppDelta(
              bundleId: 'com.apple.NanoMusic',
              includeCustomTimeout: true,
              customTimeoutSeconds: validTimeout,
            ),
            isNotNull,
          );
        }
        expect(
          WatchAppPreferencesSnapshot.encodeStingQuickSwitchDelta(
            actionAvailability: const {},
          ),
          isNull,
        );
        expect(
          WatchAppPreferencesSnapshot.encodeStingQuickSwitchDelta(
            enabled: false,
            actionAvailability: const {},
          ),
          isNotNull,
        );
        expect(
          jsonDecode(
            WatchAppPreferencesSnapshot.encodeDepthAutoLaunchDelta(
              behavior: 1,
              bundleId: 'com.apple.Depth',
              threshold: 1,
            )!,
          ),
          {
            'kind': 'depthAutoLaunch',
            'behavior': 1,
            'bundleId': 'com.apple.Depth',
            'threshold': 1,
          },
        );

        // WatchFeatures & WatchConnectionState.sameUiState.
        final features = WatchFeatures.fromMap({'appLayout': true});
        expect(features.appLayout, isTrue);
        expect(
          WatchFeatures.featureForCommand('getWatchAppPreferences'),
          'appLayout',
        );
        expect(
          WatchFeatures.featureForCommand('updateWatchAppPreferences'),
          'appLayout',
        );
        expect(features.supportsCommand('getWatchAppPreferences'), isTrue);
        expect(features.supportsCommand('updateWatchAppPreferences'), isTrue);

        final connA = WatchConnectionState.fromBridge(
          _connectedPayload(revision: 4),
        );
        final connB = WatchConnectionState.fromBridge(
          _connectedPayload(revision: 5),
        );
        expect(connA.watchAppPrefs.observed, isTrue);
        expect(connA.watchAppPrefs.iconCount, 3);
        expect(connA.watchAppPrefs.favoritesCount, 2);
        expect(connA.watchAppPrefs.appStoreReady, isTrue);
        expect(connA.sameUiState(connB), isFalse);
      },
    );
  });

  group('RustBridgeTransport & WatchProvider WatchAppPreferences lifecycle', () {
    test(
      'RustBridgeTransport projects metadata, caches getWatchAppPreferences by seq, and guards updateWatchAppPreferences',
      tags: ['unit'],
      () async {
        var seq = 1;
        var getCalls = 0;
        final recorded = <Map<String, dynamic>>[];
        final api = FakeCoreApi(
          onCommand: (request) {
            recorded.add(request);
          switch (request['method']) {
            case 'snapshot':
              return {
                'apiVersion': 1,
                'coreVersion': '0.1.0',
                'epoch': 1,
                'phase': 'OPERATIONAL',
                'adapterState': 'POWERED_ON',
                'pairId': _pair,
                'watchReady': true,
                'operationalEligible': true,
                'activationConfirmed': true,
                'faceEpoch': _epoch,
                'watchAppPrefsSeq': seq,
                'watchAppPrefsObservedAt': 1766700000000,
                'watchAppPrefsRevision': 4,
                'watchAppPrefsIconCount': 3,
                'watchAppPrefsFavoritesCount': 2,
                'watchAppPrefsAppStoreReady': true,
                'watchAppPrefsPair': _pair,
                'watchAppPrefsEpoch': _epoch,
                'capabilities': {
                  'platform': 'linux',
                  'operationalIds': true,
                  'features': {'appLayout': true},
                },
              };
            case 'getWatchAppPreferences':
              getCalls++;
              return {
                'status': 'OK',
                'watchAppPrefs': _samplePrefsJson(),
                'watchAppPrefsLive': true,
                'watchAppPrefsSeq': seq,
                'watchAppPrefsRevision': 4,
                'watchAppPrefsObservedAt': 1766700000000,
              };
            case 'updateWatchAppPreferences':
              return {'status': 'QUEUED', 'requestId': _reqId};
            default:
              return {'status': 'OK'};
          }
        });
        final transport = RustBridgeTransport(api, pollInterval: null);
        final sub = transport.events.listen((_) {});
        addTearDown(() async {
          await sub.cancel();
          transport.dispose();
        });

        final r1 = await transport.invoke('getWatchAppPreferences');
        final r2 = await transport.invoke('getWatchAppPreferences');
        expect(r1['status'], 'OK');
        expect(r2['status'], 'OK');
        expect(getCalls, 1, reason: 'unchanged seq should hit transport cache');

        seq = 2;
        transport.refresh();
        await transport.invoke('getWatchAppPreferences');
        expect(getCalls, 2, reason: 'bumped seq invalidates transport cache');

        // Oversized payload rejected before hitting CoreApi.
        final tooBig = jsonEncode({
          'kind': 'favoriteApplications',
          'bundleIds': ['a' * 13000],
        });
        final rej = await transport.invoke('updateWatchAppPreferences', {
          'pairId': _pair,
          'epoch': _epoch,
          'payloadJson': tooBig,
        });
        expect(rej['status'], 'REJECTED');

        // Valid update forwards cleanly.
        final delta = WatchAppPreferencesSnapshot.encodeAppStoreDelta(
          autoDownloadsEnabled: true,
        )!;
        final ok = await transport.invoke('updateWatchAppPreferences', {
          'pairId': _pair,
          'epoch': _epoch,
          'payloadJson': delta,
        });
        expect(ok['status'], 'QUEUED');
        expect(ok['requestId'], _reqId);
      },
    );

    test(
      'WatchProvider enforces failure latch, direct-pair-swap defense, offline downgrade, and unpair cleanup',
      tags: ['unit'],
      () async {
        final prefs = await SharedPreferences.getInstance();
        var getCalls = 0;
        Completer<Map<String, dynamic>>? pendingFetch;
        var returnNull = true;

        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchAppPreferences') {
              getCalls++;
              if (pendingFetch != null) {
                final c = pendingFetch!;
                pendingFetch = null;
                return c.future;
              }
              if (returnNull) {
                return {
                  'status': 'OK',
                  'watchAppPrefs': null,
                  'watchAppPrefsLive': false,
                };
              }
              return {
                'status': 'OK',
                'watchAppPrefs': _samplePrefsJson(pair: _pairB, epoch: _epochB),
                'watchAppPrefsLive': true,
              };
            }
            if (method == 'unpairWatch') return {'status': 'APPLIED'};
            return {'status': 'QUEUED', 'requestId': _reqId};
          },
        );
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

        transport.publishConnection(_connectedPayload(pair: _pair, revision: 4));
        await flushMicrotasks(2);

        // Failed fetch latches for revision=4 (no spin loop on duplicate broadcasts).
        await provider.getWatchAppPreferences();
        expect(getCalls, 1);
        transport.publishConnection(_connectedPayload(pair: _pair, revision: 4));
        await flushMicrotasks(3);
        expect(getCalls, 1);

        // Direct pair swap during in-flight fetch discards stale pairA response and refetches pairB.
        returnNull = false;
        final pairACompleter = Completer<Map<String, dynamic>>();
        pendingFetch = pairACompleter;
        final inflight = provider.getWatchAppPreferences(force: true);
        await flushMicrotasks(1);
        expect(getCalls, 2);

        transport.publishConnection(
          _connectedPayload(pair: _pairB, epoch: _epochB, revision: 4),
        );
        await flushMicrotasks(1);
        pairACompleter.complete({
          'status': 'OK',
          'watchAppPrefs': _samplePrefsJson(pair: _pair, epoch: _epoch),
          'watchAppPrefsLive': true,
        });
        await inflight;
        await flushMicrotasks(4);

        expect(provider.watchAppPrefsSnapshot, isNotNull);
        expect(provider.watchAppPrefsSnapshot!.pair, _pairB);
        expect(provider.watchAppPrefsSnapshot!.live, isTrue);
        expect(provider.watchAppPrefsSnapshot!.canEdit, isTrue);

        // Disconnect downgrades immediately to offline read-only.
        transport.publishConnection(
          _connectedPayload(pair: _pairB, epoch: _epochB, connected: false),
        );
        await flushMicrotasks(2);
        expect(provider.watchAppPrefsSnapshot, isNotNull);
        expect(provider.watchAppPrefsSnapshot!.live, isFalse);
        expect(provider.watchAppPrefsSnapshot!.canEdit, isFalse);

        // Unpair clears snapshot cleanly and bumps generation before await so an
        // in-flight getWatchAppPreferences fetch cannot repopulate state after unpair.
        transport.publishConnection(
          _connectedPayload(pair: _pairB, epoch: _epochB, revision: 5),
        );
        await flushMicrotasks(2);
        final staleUnpairFetch = Completer<Map<String, dynamic>>();
        pendingFetch = staleUnpairFetch;
        final inFlightBeforeUnpair = provider.getWatchAppPreferences(
          force: true,
        );
        await flushMicrotasks(1);
        final getCallsBeforeUnpair = getCalls;

        await provider.unpairWatch();
        expect(provider.watchAppPrefsSnapshot, isNull);

        staleUnpairFetch.complete({
          'status': 'OK',
          'watchAppPrefs': _samplePrefsJson(pair: _pairB, epoch: _epochB),
          'watchAppPrefsLive': true,
        });
        await inFlightBeforeUnpair;
        await flushMicrotasks(4);
        expect(provider.watchAppPrefsSnapshot, isNull);
        expect(
          getCalls,
          getCallsBeforeUnpair,
          reason: 'stale in-flight fetch must not trigger follow-up after unpair',
        );
      },
    );
  });

  group('Phase M3 UI Screens & Localization', () {
    Future<void> tapSwitchPending(WidgetTester tester, String label) async {
      final finder = find.text(label);
      await scrollIntoView(tester, finder);
      final row = find.ancestor(of: finder, matching: find.byType(Row)).first;
      final sw = find.descendant(
        of: row,
        matching: find.byType(CupertinoSwitch),
      );
      await scrollIntoView(tester, sw);
      await tester.tap(sw);
      await tester.pump(const Duration(milliseconds: 50));
    }

    testWidgets(
      'AppStoreScreen toggles AutoDownloads/AutoUpdates, enforces activeDsidPresent gate, and resets on disconnect',
      tags: ['widget'],
      (tester) async {
        var activeDsidPresent = true;
        final submittedDeltas = <Map<String, dynamic>>[];
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchAppPreferences') {
              return {
                'status': 'OK',
                'watchAppPrefs': _samplePrefsJson(
                  activeDsidPresent: activeDsidPresent,
                ),
                'watchAppPrefsLive': true,
              };
            }
            if (method == 'updateWatchAppPreferences') {
              submittedDeltas.add(
                jsonDecode(args!['payloadJson'] as String)
                    as Map<String, dynamic>,
              );
              return {'status': 'QUEUED', 'requestId': _reqId};
            }
            return {'status': 'OK'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const AppStoreScreen(),
          transport: transport,
          initialConnection: _connectedPayload(),
        );

        expect(find.text('App Store'), findsOneWidget);
        await tapSwitchPending(tester, 'Automatic Downloads');
        expect(submittedDeltas.last, {
          'kind': 'appStore',
          'autoDownloadsEnabled': true,
        });
        expect(
          find.text('Saving preference to Apple Watch…'),
          findsOneWidget,
        );

        // APP_ACK_RECEIVED confirms write.
        transport.publishOperation({
          'requestId': _reqId,
          'status': 'APP_ACK_RECEIVED',
        });
        await tester.pumpAndSettle();
        expect(find.text('Saved on Apple Watch.'), findsOneWidget);

        // When activeDsidPresent becomes false, notice is shown and switches are disabled.
        activeDsidPresent = false;
        transport.publishConnection(_connectedPayload(revision: 5));
        await tester.pumpAndSettle();
        expect(
          find.text(
            'Sign in to the App Store on Apple Watch to configure automatic downloads and updates.',
          ),
          findsOneWidget,
        );
        final countBefore = submittedDeltas.length;
        await tapSwitchPending(tester, 'Automatic Updates');
        expect(submittedDeltas.length, countBefore);
      },
    );

    testWidgets(
      'AppViewScreen drives APP_SWITCHER_MODE, Favorites reorder/remove, and Home Screen IconPositions single-move deltas',
      tags: ['widget'],
      (tester) async {
        final submittedDeltas = <Map<String, dynamic>>[];
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchAppPreferences') {
              return {
                'status': 'OK',
                'watchAppPrefs': _samplePrefsJson(),
                'watchAppPrefsLive': true,
              };
            }
            if (method == 'getWatchApps') {
              return {
                'status': 'OK',
                'watchApps': _sampleCatalogJson(),
                'watchAppsLive': true,
              };
            }
            if (method == 'updateWatchAppPreferences') {
              submittedDeltas.add(
                jsonDecode(args!['payloadJson'] as String)
                    as Map<String, dynamic>,
              );
              return {'status': 'QUEUED', 'requestId': _reqId};
            }
            return {'status': 'QUEUED'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const AppViewScreen(),
          transport: transport,
          initialConnection: _connectedPayload(
            watchSettingsMap: {
              'APP_VIEW_MODE': watchSettingObs(1, 'INTEGER'),
              'APP_SWITCHER_MODE': watchSettingObs(1, 'INTEGER'),
            },
          ),
        );

        // Switch App Switcher to Favorites (0).
        await scrollIntoView(tester, find.text('Favorites'));
        await tester.tap(find.text('Favorites'));
        await tester.pumpAndSettle();
        expect(transport.watchSettingCalls.last, {
          'setting': 'APP_SWITCHER_MODE',
          'value': 0,
        });

        // Localized app names resolved from WatchAppCatalog & move icon up emits {moveBundleId, toIndex}.
        final moveUpMusic = find.byKey(
          const ValueKey('icon_move_up_com.apple.NanoMusic'),
        );
        await scrollIntoView(tester, moveUpMusic);
        expect(find.text('Music'), findsWidgets);
        await tester.tap(moveUpMusic);
        await tester.pump(const Duration(milliseconds: 50));
        expect(submittedDeltas.last, {
          'kind': 'iconPositions',
          'moveBundleId': 'com.apple.NanoMusic',
          'toIndex': 0,
        });

        transport.publishOperation({
          'requestId': _reqId,
          'status': 'APP_ACK_RECEIVED',
        });
        await tester.pumpAndSettle();

        // Remove favorite emits favoriteApplications delta.
        final removeFav = find.byKey(
          const ValueKey('favorite_remove_com.apple.NanoMusic'),
        );
        await scrollIntoView(tester, removeFav);
        await tester.tap(removeFav);
        await tester.pump(const Duration(milliseconds: 50));
        expect(submittedDeltas.last, {
          'kind': 'favoriteApplications',
          'bundleIds': ['com.apple.ActivityMonitorApp'],
        });
      },
    );

    testWidgets(
      'InstalledAppsScreen detail, DisplayBrightnessScreen, and GeneralSettingsScreen drive per-app & global M3 preferences',
      tags: ['widget'],
      (tester) async {
        final submittedDeltas = <Map<String, dynamic>>[];
        var reqCounter = 0;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchAppPreferences') {
              return {
                'status': 'OK',
                'watchAppPrefs': _samplePrefsJson(),
                'watchAppPrefsLive': true,
              };
            }
            if (method == 'getWatchApps') {
              return {
                'status': 'OK',
                'watchApps': _sampleCatalogJson(),
                'watchAppsLive': true,
              };
            }
            if (method == 'updateWatchAppPreferences') {
              submittedDeltas.add(
                jsonDecode(args!['payloadJson'] as String)
                    as Map<String, dynamic>,
              );
              reqCounter++;
              return {
                'status': 'QUEUED',
                'requestId': reqCounter == 1 ? _reqId : _reqId2,
              };
            }
            return {'status': 'QUEUED'};
          },
        );

        // 1) InstalledAppsScreen -> Music detail -> Return to App in Session + Reset Always On Privacy.
        await pumpWithWatchProviders(
          tester,
          const InstalledAppsScreen(),
          transport: transport,
          initialConnection: {
            ..._connectedPayload(),
            'watchAppsObservedAt': 1766700000000,
            'watchAppsRevision': 2,
            'watchAppsCount': 3,
            'watchAppsAvailableSystemCount': 0,
            'watchAppsRemovabilityObserved': true,
            'watchAppsComplete': true,
            'watchAppsPair': _pair,
            'watchAppsEpoch': _epoch,
          },
        );
        await tester.tap(find.text('Music'));
        await tester.pumpAndSettle();

        expect(find.text('App Preferences'), findsOneWidget);
        expect(find.text('Return to App in Session'), findsOneWidget);
        expect(find.text('Notification Settings'), findsOneWidget);

        await tapSwitchPending(tester, 'Return to App in Session');
        expect(submittedDeltas.last, {
          'kind': 'returnToApp',
          'bundleId': 'com.apple.NanoMusic',
          'alwaysReturnInSession': false,
        });
        transport.publishOperation({
          'requestId': _reqId,
          'status': 'APP_ACK_RECEIVED',
        });
        await tester.pumpAndSettle();

        final resetPrivacy = find.byKey(
          const ValueKey('app_detail_privacy_reset'),
        );
        await scrollIntoView(tester, resetPrivacy);
        await tester.tap(resetPrivacy);
        await tester.pump(const Duration(milliseconds: 50));
        expect(submittedDeltas.last, {
          'kind': 'backlightPrivacyApp',
          'bundleId': 'com.apple.NanoMusic',
          'resetToDefault': true,
        });
        transport.publishOperation({
          'requestId': _reqId2,
          'status': 'APP_ACK_RECEIVED',
        });
        await tester.pumpAndSettle();

        // 2) DisplayBrightnessScreen global Always On Privacy & Live Activities.
        await tester.pumpWidget(const SizedBox());
        submittedDeltas.clear();
        reqCounter = 0;
        await pumpWithWatchProviders(
          tester,
          const DisplayBrightnessScreen(),
          transport: transport,
          initialConnection: _connectedPayload(),
        );
        await tapSwitchPending(tester, 'Hide App Data');
        expect(submittedDeltas.last, {
          'kind': 'backlightPrivacyGlobal',
          'privateForApp': true,
          'privateForNotification': false,
          'privateForLiveActivities': false,
        });
        transport.publishOperation({
          'requestId': _reqId,
          'status': 'APP_ACK_RECEIVED',
        });
        await tester.pumpAndSettle();

        // 3) GeneralSettingsScreen Depth Auto-Launch & Sting Quick Switch.
        await tester.pumpWidget(const SizedBox());
        submittedDeltas.clear();
        reqCounter = 0;
        await pumpWithWatchProviders(
          tester,
          const GeneralSettingsScreen(),
          transport: transport,
          initialConnection: _connectedPayload(),
        );
        await tapSwitchPending(tester, 'Quick Switch');
        expect(submittedDeltas.last, {
          'kind': 'stingQuickSwitch',
          'enabled': false,
        });
        transport.publishOperation({
          'requestId': _reqId,
          'status': 'APP_ACK_RECEIVED',
        });
        await tester.pumpAndSettle();
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'MyWatchSettingsGroups & Search expose App Store, all 4 locales resolve, and 320px compact layout renders cleanly',
      tags: ['widget'],
      (tester) async {
        final connection = WatchConnectionState.fromBridge(_connectedPayload());
        final pushed = <Type>[];
        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: ListView(
                children: [
                  MyWatchSettingsGroups(
                    connection: connection,
                    updateBadge: false,
                    onPushScreen: (w) => pushed.add(w.runtimeType),
                  ),
                ],
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();
        await scrollIntoView(tester, find.text('App Store'));
        expect(find.text('App Store'), findsOneWidget);
        await tester.tap(find.text('App Store'));
        expect(pushed, [AppStoreScreen]);

        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: MyWatchSettingsSearchResults(
                connection: connection,
                query: 'app store',
                onOpenConnection: () {},
                onOpenFaceLibrary: () {},
                onPushScreen: (_) {},
              ),
            ),
          ),
        );
        expect(find.text('App Store'), findsOneWidget);

        // Verify all 4 locales resolve M3 strings cleanly.
        for (final code in const ['en', 'ru', 'zh', 'ko']) {
          final l10n = lookupAppLocalizations(Locale(code));
          expect(l10n.appLayoutFeature, isNotEmpty);
          expect(l10n.appStoreTitle, isNotEmpty);
          expect(l10n.appSwitcherHeader, isNotEmpty);
          expect(l10n.appLayoutFavoritesFooter(10), contains('10'));
          expect(l10n.generalDepthAutoLaunchHeader, isNotEmpty);
          expect(l10n.generalQuickSwitchHeader, isNotEmpty);
        }

        // Compact 320px dark & light theme smoke check.
        tester.view.physicalSize = const Size(320, 640);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(tester.view.reset);
        final transport = FakeBridgeTransport(
          onInvoke: (method, _) async {
            if (method == 'getWatchAppPreferences') {
              return {
                'status': 'OK',
                'watchAppPrefs': _samplePrefsJson(),
                'watchAppPrefsLive': true,
              };
            }
            return {'status': 'OK'};
          },
        );
        for (final theme in [
          IosTheme.cupertinoDarkTheme,
          const CupertinoThemeData(brightness: Brightness.light),
        ]) {
          for (final screen in const [AppStoreScreen(), AppViewScreen()]) {
            await pumpWithWatchProviders(
              tester,
              screen,
              transport: transport,
              initialConnection: _connectedPayload(),
              theme: theme,
            );
            expect(tester.takeException(), isNull);
          }
        }
      },
    );

    testWidgets(
      'DisplayBrightnessScreen, GeneralSettingsScreen, and _WatchAppDetailScreen fail closed when appPrefs is null and GeneralSettingsScreen preloads Watch apps',
      tags: ['widget'],
      (tester) async {
        final submittedDeltas = <Map<String, dynamic>>[];
        var getWatchAppsCalls = 0;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchAppPreferences') {
              return {
                'status': 'OK',
                'watchAppPrefs': null,
                'watchAppPrefsLive': false,
              };
            }
            if (method == 'getWatchApps') {
              getWatchAppsCalls++;
              return {
                'status': 'OK',
                'watchApps': _sampleCatalogJson(),
                'watchAppsLive': true,
              };
            }
            if (method == 'updateWatchAppPreferences') {
              submittedDeltas.add(
                jsonDecode(args!['payloadJson'] as String)
                    as Map<String, dynamic>,
              );
              return {'status': 'QUEUED', 'requestId': _reqId};
            }
            return {'status': 'OK'};
          },
        );

        // 1) DisplayBrightnessScreen keeps global Always On Privacy & Live Activities switches disabled when appPrefs == null.
        await pumpWithWatchProviders(
          tester,
          const DisplayBrightnessScreen(),
          transport: transport,
          initialConnection: _connectedPayload(revision: null, observedAt: null),
        );
        for (final tileKey in const [
          'display_global_privacy_app',
          'display_global_la_allow',
        ]) {
          final tile = find.byKey(ValueKey(tileKey));
          await scrollIntoView(tester, tile);
          final sw = tester.widget<CupertinoSwitch>(
            find.descendant(of: tile, matching: find.byType(CupertinoSwitch)),
          );
          expect(sw.onChanged, isNull, reason: '$tileKey must be fail-closed');
        }
        await tapSwitchPending(tester, 'Hide App Data');
        expect(submittedDeltas, isEmpty);

        // 2) GeneralSettingsScreen keeps Depth & Quick Switch controls disabled when appPrefs == null AND preloads getWatchApps().
        await tester.pumpWidget(const SizedBox());
        getWatchAppsCalls = 0;
        await pumpWithWatchProviders(
          tester,
          const GeneralSettingsScreen(),
          transport: transport,
          initialConnection: _connectedPayload(revision: null, observedAt: null),
        );
        expect(getWatchAppsCalls, greaterThanOrEqualTo(1));
        final stingTile = find.byKey(const ValueKey('general_sting_enabled'));
        await scrollIntoView(tester, stingTile);
        final stingSwitch = tester.widget<CupertinoSwitch>(
          find.descendant(
            of: stingTile,
            matching: find.byType(CupertinoSwitch),
          ),
        );
        expect(stingSwitch.onChanged, isNull);
        final depthTile = find.byKey(const ValueKey('general_depth_behavior'));
        await scrollIntoView(tester, depthTile);
        await tester.tap(depthTile);
        await tester.pumpAndSettle();
        expect(submittedDeltas, isEmpty);

        // 3) _WatchAppDetailScreen keeps per-app pref controls disabled when appPrefs == null.
        await tester.pumpWidget(const SizedBox());
        await pumpWithWatchProviders(
          tester,
          const InstalledAppsScreen(),
          transport: transport,
          initialConnection: {
            ..._connectedPayload(revision: null, observedAt: null),
            'watchAppsObservedAt': 1766700000000,
            'watchAppsRevision': 2,
            'watchAppsCount': 3,
            'watchAppsAvailableSystemCount': 0,
            'watchAppsRemovabilityObserved': true,
            'watchAppsComplete': true,
            'watchAppsPair': _pair,
            'watchAppsEpoch': _epoch,
          },
        );
        await tester.tap(find.text('Music'));
        await tester.pumpAndSettle();
        for (final tileKey in const [
          'app_detail_privacy_app',
          'app_detail_la_allow',
        ]) {
          final tile = find.byKey(ValueKey(tileKey));
          await scrollIntoView(tester, tile);
          final sw = tester.widget<CupertinoSwitch>(
            find.descendant(of: tile, matching: find.byType(CupertinoSwitch)),
          );
          expect(sw.onChanged, isNull, reason: '$tileKey must be fail-closed');
        }
        expect(submittedDeltas, isEmpty);
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'Session epoch swap while connected clears pending preference/layout spinners across all M3 screens',
      tags: ['widget'],
      (tester) async {
        var activeEpoch = _epoch;
        var activeRevision = 4;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchAppPreferences') {
              return {
                'status': 'OK',
                'watchAppPrefs': _samplePrefsJson(
                  pair: _pair,
                  epoch: activeEpoch,
                  revision: activeRevision,
                ),
                'watchAppPrefsLive': true,
              };
            }
            if (method == 'getWatchApps') {
              return {
                'status': 'OK',
                'watchApps': _sampleCatalogJson(
                  pair: _pair,
                  epoch: activeEpoch,
                ),
                'watchAppsLive': true,
              };
            }
            if (method == 'updateWatchAppPreferences') {
              return {'status': 'QUEUED', 'requestId': _reqId};
            }
            return {'status': 'OK'};
          },
        );

        Future<void> verifyEpochSwapClearsPending(
          Widget screen,
          Future<void> Function() triggerWrite,
        ) async {
          activeEpoch = _epoch;
          activeRevision = 4;
          await pumpWithWatchProviders(
            tester,
            screen,
            transport: transport,
            initialConnection: {
              ..._connectedPayload(pair: _pair, epoch: _epoch, revision: 4),
              'watchAppsObservedAt': 1766700000000,
              'watchAppsRevision': 2,
              'watchAppsCount': 3,
              'watchAppsAvailableSystemCount': 0,
              'watchAppsRemovabilityObserved': true,
              'watchAppsComplete': true,
              'watchAppsPair': _pair,
              'watchAppsEpoch': _epoch,
            },
          );
          await triggerWrite();
          final savingFinder = find.text('Saving preference to Apple Watch…');
          for (var i = 0; i < 6 && savingFinder.evaluate().isEmpty; i++) {
            await tester.drag(find.byType(ListView).first, const Offset(0, 300));
            await tester.pump(const Duration(milliseconds: 50));
          }
          expect(savingFinder, findsOneWidget);

          // Swap to new transport epoch while still connected == true.
          activeEpoch = _epochB;
          activeRevision = 5;
          transport.publishConnection({
            ..._connectedPayload(pair: _pair, epoch: _epochB, revision: 5),
            'watchAppsObservedAt': 1766700000000,
            'watchAppsRevision': 2,
            'watchAppsCount': 3,
            'watchAppsAvailableSystemCount': 0,
            'watchAppsRemovabilityObserved': true,
            'watchAppsComplete': true,
            'watchAppsPair': _pair,
            'watchAppsEpoch': _epochB,
          });
          await tester.pumpAndSettle();

          expect(savingFinder, findsNothing);
          expect(find.byType(CupertinoActivityIndicator), findsNothing);
          // Stale ACK from the previous epoch must be ignored.
          transport.publishOperation({
            'requestId': _reqId,
            'status': 'APP_ACK_RECEIVED',
          });
          await tester.pumpAndSettle();
          expect(find.text('Saved on Apple Watch.'), findsNothing);
          await tester.pumpWidget(const SizedBox());
        }

        // 1) AppViewScreen
        await verifyEpochSwapClearsPending(const AppViewScreen(), () async {
          final moveUpMusic = find.byKey(
            const ValueKey('icon_move_up_com.apple.NanoMusic'),
          );
          await scrollIntoView(tester, moveUpMusic);
          await tester.tap(moveUpMusic);
          await tester.pump(const Duration(milliseconds: 50));
        });

        // 2) _WatchAppDetailScreen (via InstalledAppsScreen)
        await verifyEpochSwapClearsPending(
          const InstalledAppsScreen(),
          () async {
            await tester.tap(find.text('Music'));
            await tester.pumpAndSettle();
            await tapSwitchPending(tester, 'Return to App in Session');
          },
        );

        // 3) DisplayBrightnessScreen
        await verifyEpochSwapClearsPending(
          const DisplayBrightnessScreen(),
          () async {
            await tapSwitchPending(tester, 'Hide App Data');
          },
        );

        // 4) GeneralSettingsScreen
        await verifyEpochSwapClearsPending(
          const GeneralSettingsScreen(),
          () async {
            await tapSwitchPending(tester, 'Quick Switch');
          },
        );

        // 5) AppStoreScreen
        await verifyEpochSwapClearsPending(const AppStoreScreen(), () async {
          await tapSwitchPending(tester, 'Automatic Downloads');
        });
      },
    );

    testWidgets(
      'AppViewScreen _pickFavoriteToAdd re-reads latest Watch favorites after modal closes',
      tags: ['widget'],
      (tester) async {
        var currentFavorites = ['com.apple.ActivityMonitorApp'];
        var currentRevision = 4;
        final submittedDeltas = <Map<String, dynamic>>[];
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchAppPreferences') {
              return {
                'status': 'OK',
                'watchAppPrefs': _samplePrefsJson(
                  revision: currentRevision,
                  favoriteIds: currentFavorites,
                ),
                'watchAppPrefsLive': true,
              };
            }
            if (method == 'getWatchApps') {
              return {
                'status': 'OK',
                'watchApps': _sampleCatalogJson(),
                'watchAppsLive': true,
              };
            }
            if (method == 'updateWatchAppPreferences') {
              submittedDeltas.add(
                jsonDecode(args!['payloadJson'] as String)
                    as Map<String, dynamic>,
              );
              return {'status': 'QUEUED', 'requestId': _reqId};
            }
            return {'status': 'OK'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const AppViewScreen(),
          transport: transport,
          initialConnection: _connectedPayload(revision: 4),
        );

        final addRow = find.byKey(const ValueKey('favorite_add_row'));
        await scrollIntoView(tester, addRow);
        await tester.tap(addRow);
        await tester.pumpAndSettle();

        // While action sheet is open, Watch updates favorites to add NanoClock.
        currentFavorites = [
          'com.apple.ActivityMonitorApp',
          'com.apple.NanoClock',
        ];
        currentRevision = 5;
        transport.publishConnection(_connectedPayload(revision: 5));
        await tester.pumpAndSettle();

        // User chooses Music in the action sheet -> must append to latest list, NOT overwrite NanoClock.
        await tester.tap(
          find.descendant(
            of: find.byType(CupertinoActionSheet),
            matching: find.text('Music'),
          ),
        );
        await tester.pump(const Duration(milliseconds: 50));
        await tester.pump(const Duration(milliseconds: 350));

        expect(submittedDeltas.last, {
          'kind': 'favoriteApplications',
          'bundleIds': [
            'com.apple.ActivityMonitorApp',
            'com.apple.NanoClock',
            'com.apple.NanoMusic',
          ],
        });
        transport.publishOperation({
          'requestId': _reqId,
          'status': 'APP_ACK_RECEIVED',
        });
        await tester.pumpAndSettle();
      },
    );
  });
}
