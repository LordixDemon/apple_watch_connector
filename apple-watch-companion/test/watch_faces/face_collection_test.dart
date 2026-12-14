import 'dart:async';
import 'dart:convert';
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:intl/date_symbol_data_local.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/controllers/native_face_controller.dart';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/native_face_collection.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/face_gallery/native_face_library_screen.dart';
import 'package:apple_watch_companion/services/native_face_observation_cache.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/widgets/apple_watch_case_frame.dart';
import 'package:apple_watch_companion/widgets/native_face_collection_panel.dart';
import 'package:apple_watch_companion/widgets/watch_face_border_frame.dart';
import '../support/bridge_fixtures.dart';
import '../support/channel_mocks.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_watch_face_api.dart';

const _pairA = '5e111a6b-a56a-5b3a-b795-1c9799c1d92a';
const _pairB = '9e111a6b-a56a-5b3a-b795-1c9799c1d92b';
const _epoch = '12345678-1234-1234-1234-123456789012';
const _face1 = '3122508d-c08f-536e-bc37-d7f82cb8675d';
const _face2 = '12345678-5555-5555-5555-123456789012';

final _cfg1Json = jsonEncode({
  'bundle id': 'com.apple.NTKLeghornFaceBundle',
  'customization': {'color': 'standard.orange', 'style': 'digital'},
});
final _cfg2Json = jsonEncode({
  'bundle id': 'com.apple.NTKBreathFaceBundle',
  'customization': {'style': 'classic'},
});

Map<String, dynamic> _collectionReport([int time = 1000]) => {
  'connected': true,
  'faceCollectionKnown': true,
  'faceCollectionPair': _pairA,
  'faceCollectionEpoch': _epoch,
  'faceCollectionObservedAt': time,
  'faceCollectionComplete': true,
  'faceCollectionOrderKnown': true,
  'faceCollectionSelectionKnown': true,
  'activeFaceId': _face1,
  'faceCollectionOrder': [_face1],
  'faceCollectionFaces': [
    {
      'id': _face1,
      'bundle': 'com.apple.NTKLeghornFaceBundle',
      'configurationBytes': 6665,
      'archiveAvailable': true,
    },
  ],
};

Map<String, dynamic> _cacheBridgeReport({
  String pair = _pairA,
  int observedAt = 10000,
  String selected = _face1,
}) {
  final c1 = Uint8List.fromList(utf8.encode(_cfg1Json));
  final c2 = Uint8List.fromList(utf8.encode(_cfg2Json));
  return {
    'connected': true,
    'hasPair': true,
    'pairId': pair,
    'faceCollectionKnown': true,
    'faceCollectionPair': pair,
    'faceCollectionEpoch': _epoch,
    'faceCollectionObservedAt': observedAt,
    'faceCollectionComplete': true,
    'faceCollectionOrderKnown': true,
    'faceCollectionSelectionKnown': true,
    'activeFaceId': selected,
    'faceCollectionOrder': [_face1, _face2],
    'faceCollectionFaces': [
      {
        'id': _face1,
        'bundle': 'com.apple.NTKLeghornFaceBundle',
        'configurationBytes': c1.length,
        'configuration': c1,
        'archiveAvailable': true,
      },
      {
        'id': _face2,
        'bundle': 'com.apple.NTKBreathFaceBundle',
        'configurationBytes': c2.length,
        'configuration': c2,
        'archiveAvailable': false,
      },
    ],
    'faceComplicationCatalog': Uint8List.fromList(
      utf8.encode('{"native":{"slot":"ok"}}'),
    ),
    'faceComplicationCatalogComplete': true,
  };
}

final _libraryIds = List.generate(
  8,
  (i) => '00000000-0000-4000-8000-${(i + 1).toString().padLeft(12, '0')}',
);

Map<String, dynamic> _libraryReport(
  int stamp, {
  List<String>? order,
  String epoch = _epoch,
}) {
  final ids = order ?? _libraryIds.take(3).toList();
  return {
    'connected': true,
    'faceCollectionKnown': true,
    'faceCollectionPair': _pairA,
    'faceCollectionEpoch': epoch,
    'faceCollectionObservedAt': stamp,
    'faceCollectionComplete': true,
    'faceCollectionOrderKnown': true,
    'faceCollectionSelectionKnown': true,
    'activeFaceId': _libraryIds.first,
    'faceCollectionOrder': ids,
    'faceCollectionFaces': [
      for (final id in ids)
        {
          'id': id,
          'bundle': 'com.apple.NTKLeghornFaceBundle',
          'configurationBytes': 6665,
          'archiveAvailable': true,
        },
    ],
  };
}

void main() {
  setUpAll(initializeDateFormatting);
  TestWidgetsFlutterBinding.ensureInitialized();

  group('NativeFaceCollection and panel interactions', () {
    test(
      'Native UUIDs, selected face, order and observation time are immutable facts',
      tags: ['unit'],
      () {
        final value = NativeFaceCollection.fromBridge(_collectionReport());
        expect(value.complete, isTrue);
        expect(value.selected, _face1);
        expect(value.observedAt, 1000);
        expect(value.faces.single.configurationBytes, 6665);
        expect(value.displayOrder, [_face1]);
        expect(() => value.faces.clear(), throwsUnsupportedError);
        expect(() => value.ordered.clear(), throwsUnsupportedError);
        expect(
          NativeFaceCollection.fromBridge({
            ..._collectionReport(),
            'connected': false,
          }).known,
          isFalse,
        );
        expect(NativeFaceCollection.fromBridge({}).known, isFalse);
      },
    );

    test(
      'Unknown, incomplete and empty complete inventories remain distinct',
      tags: ['unit'],
      () {
        final unknown = NativeFaceCollection.fromBridge({
          'connected': true,
          'faceCollectionKnown': false,
          'faceCollectionPair': _pairA,
          'faceCollectionEpoch': _epoch,
        });
        expect(unknown.known, isFalse);
        expect(unknown.pair, _pairA);
        expect(unknown.epoch, _epoch);
        final partial = NativeFaceCollection.fromBridge({
          ..._collectionReport(),
          'faceCollectionComplete': false,
        });
        expect(partial.known, isTrue);
        expect(partial.complete, isFalse);
        final empty = NativeFaceCollection.fromBridge({
          ..._collectionReport(),
          'faceCollectionFaces': [],
          'faceCollectionOrder': [],
          'faceCollectionSelectionKnown': false,
          'activeFaceId': '',
        });
        expect(empty.known, isTrue);
        expect(empty.complete, isTrue);
        expect(empty.faces, isEmpty);
      },
    );

    test(
      'Malformed and contradictory complete inventories never show installed faces',
      tags: ['unit'],
      () {
        for (final patch in <Map<String, dynamic>>[
          {'faceCollectionPair': '1-1-1-1-1'},
          {'faceCollectionObservedAt': 0},
          {'faceCollectionFaces': []},
          {
            'faceCollectionOrder': [_face1, _face1],
          },
          {'activeFaceId': 'local_catalog_face'},
          {'faceCollectionSelectionKnown': false},
          {'faceCollectionOrderKnown': false},
          {
            'faceCollectionFaces': [
              {'id': _face1, 'bundle': '', 'configurationBytes': 0},
            ],
          },
          {
            'faceCollectionFaces': List.filled(
              257,
              _collectionReport()['faceCollectionFaces'][0],
            ),
          },
        ]) {
          expect(
            NativeFaceCollection.fromBridge({
              ..._collectionReport(),
              ...patch,
            }).known,
            isFalse,
            reason: '$patch',
          );
        }
      },
    );

    test(
      'QUEUED refresh does not manufacture a newer observation or active face',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final calls = <MethodCall>[];
        mockBridgeChannel((call) async {
          calls.add(call);
          return {'status': 'QUEUED'};
        });
        events.add({'type': 'connection', 'data': _collectionReport()});
        await flushMicrotasks();
        expect(await bridge.refreshFaceCollection(), 'QUEUED');
        expect(calls.single.method, 'refreshFaceCollection');
        expect(bridge.faceCollection.observedAt, 1000);
        expect(bridge.currentDevice.activeFaceId, _face1);
        events.add({
          'type': 'connection',
          'data': {'connected': false},
        });
        await flushMicrotasks();
        expect(bridge.faceCollection.known, isFalse);
        expect(bridge.currentDevice.activeFaceId, '');
        bridge.dispose();
        await events.close();
      },
    );

    test(
      'Native face receipts retain target UUID without changing observed collection',
      tags: ['unit'],
      () async {
        final bridge = WatchBridgeService(events: const Stream.empty());
        mockBridgeChannel((call) async {
          expect(call.method, 'duplicateNativeFace');
          expect(call.arguments, {'sourceFaceId': _face1});
          return {'status': 'QUEUED', 'faceId': _face2};
        });
        expect(await bridge.duplicateNativeFace(_face1), (
          status: 'QUEUED',
          faceId: _face2,
        ));
        expect(bridge.faceCollection.known, isFalse);
        mockBridgeChannel(
          (_) async => {'status': 'QUEUED', 'faceId': 'wayfinder'},
        );
        expect((await bridge.selectNativeFace(_face1)).faceId, isNull);
        bridge.dispose();
      },
    );

    Map<String, dynamic> twoFaces(int time, String selected) => {
      ..._collectionReport(time),
      'activeFaceId': selected,
      'faceCollectionOrder': [_face1, _face2],
      'faceCollectionFaces': [
        ...(_collectionReport(time)['faceCollectionFaces'] as List),
        {
          'id': _face2,
          'bundle': 'com.apple.NTKLeghornFaceBundle',
          'configurationBytes': 6665,
        },
      ],
    };

    Future<
      ({
        StreamController<dynamic> events,
        WatchBridgeService bridge,
        NativeFaceController controller,
        List<MethodCall> calls,
      })
    >
    mountPanel(
      WidgetTester tester,
      Map<String, dynamic> data, {
      Future<dynamic> Function(MethodCall)? reply,
      bool library = false,
    }) async {
      final events = StreamController<dynamic>();
      final bridge = WatchBridgeService(events: events.stream);
      final controller = NativeFaceController(bridge);
      final calls = <MethodCall>[];
      mockBridgeChannel((call) async {
        calls.add(call);
        if (reply != null) return await reply(call);
        return {'status': 'QUEUED', 'requestId': _face2, 'faceId': _face2};
      });
      events.add({'type': 'connection', 'data': data});
      await tester.pump();
      await tester.pumpWidget(
        CupertinoApp(
          home: CupertinoPageScaffold(
            child: library
                ? NativeFaceLibraryScreen(
                    controller: controller,
                    faceTitle: (face) => face.id,
                    openFace: (_) {},
                  )
                : NativeFaceCollectionPanel(controller: controller),
          ),
        ),
      );
      addTearDown(() async {
        controller.dispose();
        bridge.dispose();
        await events.close();
      });
      return (
        events: events,
        bridge: bridge,
        controller: controller,
        calls: calls,
      );
    }

    testWidgets(
      'Copy shares the main panel writer and requires correlated native resource proof',
      tags: ['widget'],
      (tester) async {
        final stamp = DateTime.now().millisecondsSinceEpoch;
        final h = await mountPanel(tester, _collectionReport(stamp));
        unawaited(h.controller.duplicate(_face1));
        await tester.pump();
        expect(h.controller.busy, isTrue);
        expect(h.calls.single.method, 'duplicateNativeFace');
        expect(h.controller.collection.selected, _face1);
        // A gallery/editor operation cannot get past the main panel's writer.
        expect(await h.controller.select(_face1), false);
        expect(h.calls, hasLength(1));
        h.events.add({
          'type': 'connection',
          'data': twoFaces(stamp + 1, _face2),
        });
        await tester.pump();
        expect(h.controller.busy, isTrue);
        expect(find.textContaining('Changes confirmed'), findsNothing);
        for (final status in ['APP_ACK_RECEIVED', 'APP_RESPONSE_RECEIVED']) {
          h.events.add({
            'type': 'operation',
            'data': {'requestId': _face2, 'epoch': _epoch, 'status': status},
          });
        }
        await tester.pump();
        expect(h.controller.busy, isTrue);
        h.events.add({
          'type': 'operation',
          'data': {
            'requestId': _face2,
            'epoch': _epoch,
            'status': 'NATIVE_FACE_APPLIED',
          },
        });
        await tester.pump();
        expect(h.controller.result, NativeFaceResult.applied);
        expect(find.byType(CupertinoActivityIndicator), findsNothing);
        await tester.pumpWidget(const CupertinoApp(home: SizedBox()));
      },
    );

    testWidgets(
      'Edit sheet refresh reacts immediately to HAL failure and accepts a later complete observation',
      tags: ['widget'],
      (tester) async {
        final stamp = DateTime.now().millisecondsSinceEpoch;
        final h = await mountPanel(
          tester,
          _collectionReport(stamp),
          library: true,
        );
        await tester.tap(find.text('Refresh from Watch'));
        await tester.pump();
        expect(h.controller.busy, isTrue);
        expect(
          find.textContaining('Waiting for the watch face collection'),
          findsOneWidget,
        );
        h.events.add({'type': 'connection', 'data': _collectionReport(stamp)});
        h.events.add({
          'type': 'operation',
          'data': {'requestId': _face1, 'epoch': _epoch, 'status': 'UNKNOWN'},
        });
        await tester.pump();
        expect(h.controller.busy, isTrue);
        h.events.add({
          'type': 'operation',
          'data': {'requestId': _face2, 'epoch': _epoch, 'status': 'UNKNOWN'},
        });
        await tester.pump();
        expect(h.controller.busy, isFalse);
        expect(find.byType(CupertinoActivityIndicator), findsNothing);
        expect(
          find.textContaining('New collection not received yet'),
          findsOneWidget,
        );
        h.events.add({
          'type': 'connection',
          'data': {
            ..._collectionReport(stamp + 1),
            'faceCollectionComplete': false,
          },
        });
        await tester.pump();
        expect(h.controller.result, NativeFaceResult.unknown);
        h.events.add({
          'type': 'connection',
          'data': _collectionReport(stamp + 2),
        });
        await tester.pump();
        expect(h.controller.result, NativeFaceResult.applied);
        // Replacing the partial-inventory sliver is laid out on the next frame.
        await tester.pump();
        expect(
          find.textContaining('Collection received from the watch.'),
          findsOneWidget,
        );
        expect(h.calls, hasLength(1));
        await tester.pumpWidget(const CupertinoApp(home: SizedBox()));
      },
    );

    testWidgets(
      'A selection observed before its queue receipt does not confirm early',
      tags: ['widget'],
      (tester) async {
        final stamp = DateTime.now().millisecondsSinceEpoch;
        final receipt = Completer<dynamic>();
        final h = await mountPanel(
          tester,
          twoFaces(stamp, _face1),
          reply: (_) => receipt.future,
        );
        unawaited(h.controller.select(_face2));
        await tester.pump();
        h.events.add({
          'type': 'connection',
          'data': twoFaces(stamp + 1, _face2),
        });
        await tester.pump();
        expect(h.controller.busy, isTrue);
        receipt.complete({
          'status': 'QUEUED',
          'faceId': _face2,
          'requestId': _face2,
        });
        await tester.pump();
        expect(h.controller.result, NativeFaceResult.applied);
        expect(find.byType(CupertinoActivityIndicator), findsNothing);
        await tester.pumpWidget(const CupertinoApp(home: SizedBox()));
      },
    );

    testWidgets(
      'First refresh of an unknown inventory requires a complete native observation',
      tags: ['widget'],
      (tester) async {
        final h = await mountPanel(tester, {
          'connected': true,
          'faceCollectionPair': _pairA,
          'faceCollectionEpoch': _epoch,
        }, library: true);
        await tester.tap(find.text('Refresh from Watch'));
        await tester.pump();
        h.events.add({
          'type': 'connection',
          'data': {..._collectionReport(), 'faceCollectionComplete': false},
        });
        await tester.pump();
        expect(h.controller.busy, isTrue);
        h.events.add({'type': 'connection', 'data': _collectionReport()});
        await tester.pump();
        expect(
          find.textContaining('Collection received from the watch.'),
          findsOneWidget,
        );
        await tester.pumpWidget(const CupertinoApp(home: SizedBox()));
      },
    );

    testWidgets(
      'Shared refresh deadline releases the edit sheet without retry and reconnect cannot confirm it',
      tags: ['widget'],
      (tester) async {
        final stamp = DateTime.now().millisecondsSinceEpoch;
        final h = await mountPanel(
          tester,
          _collectionReport(stamp),
          library: true,
        );
        await tester.tap(find.text('Refresh from Watch'));
        await tester.pump();
        await tester.pump(const Duration(seconds: 181));
        expect(h.controller.busy, isFalse);
        expect(
          find.textContaining('New collection not received yet'),
          findsOneWidget,
        );
        expect(h.calls, hasLength(1));
        h.events.add({
          'type': 'connection',
          'data': {
            ..._collectionReport(stamp + 1),
            'faceCollectionEpoch': _face2,
          },
        });
        await tester.pump();
        expect(h.controller.result, NativeFaceResult.unknown);
        await tester.tap(find.text('Refresh from Watch'));
        await tester.pump();
        h.events.add({
          'type': 'connection',
          'data': {'connected': false},
        });
        await tester.pump();
        expect(h.controller.result, NativeFaceResult.connectionChanged);
        expect(find.textContaining('Connection changed'), findsOneWidget);
        await tester.pumpWidget(const CupertinoApp(home: SizedBox()));
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'Rejected refresh cannot leave a spinner or report cached collection success',
      tags: ['widget'],
      (tester) async {
        final h = await mountPanel(
          tester,
          _collectionReport(),
          reply: (_) async => {'status': 'REJECTED'},
          library: true,
        );
        await tester.tap(find.text('Refresh from Watch'));
        await tester.pump();
        expect(h.controller.busy, isFalse);
        expect(find.textContaining('Request not sent'), findsOneWidget);
        expect(
          find.textContaining('Collection received from the watch.'),
          findsNothing,
        );
        await tester.pumpWidget(const CupertinoApp(home: SizedBox()));
      },
    );
  });

  group('NativeFaceCollection offline cache', () {
    FakeBridgeTransport makeTransport() => FakeBridgeTransport(
      onInvoke: (method, _) async {
        if (method == 'unpairWatch') return {'status': 'UNPAIRED'};
        return {'status': 'QUEUED'};
      },
    );

    test(
      'NativeFaceCollection cache JSON round-trip preserves faces while keeping connected=false',
      tags: ['unit'],
      () {
        final live = NativeFaceCollection.fromBridge(_cacheBridgeReport());
        expect(live.complete, isTrue);
        expect(live.connected, isTrue);

        final encoded = live.toCacheJson();
        expect(encoded, isNotNull);

        final restored = NativeFaceCollection.fromCacheJson(encoded);
        expect(restored, isNotNull);
        expect(restored!.connected, isFalse);
        expect(restored.epoch, isNull);
        expect(restored.pair, _pairA);
        expect(restored.selected, _face1);
        expect(restored.ordered, [_face1, _face2]);
        expect(restored.faces, hasLength(2));
        expect(restored.faces.first.configurationJson, _cfg1Json);
        expect(
          restored.faces.first.cachedConfiguration,
          same(restored.faces.first.cachedConfiguration),
        );
        expect(restored.faces.first.cachedConfigurationKey, isNotNull);
        expect(
          restored.cachedComplicationCatalog,
          same(restored.cachedComplicationCatalog),
        );
        expect(restored.cachedComplicationCatalog['native'], isNotNull);

        // Corrupt/incomplete payloads are rejected cleanly.
        expect(NativeFaceCollection.fromCacheJson(''), isNull);
        expect(NativeFaceCollection.fromCacheJson('{bad'), isNull);
        expect(
          NativeFaceCollection.fromCacheJson('{"version":2,"pair":"$_pairA"}'),
          isNull,
        );
      },
    );

    test(
      'WatchProvider persists My Faces cache across restarts and clears on pair change or unpair',
      tags: ['unit'],
      () async {
        SharedPreferences.setMockInitialValues({});
        final storage = await SettingsStorage.init();
        final transport1 = makeTransport();
        final bridge1 = WatchBridgeService(transport: transport1);
        final provider1 = WatchProvider(
          storage: storage,
          bridge: bridge1,
          apiService: NoNetworkWatchFaceApi(),
          ownsApiService: true,
        );

        expect(provider1.cachedFaceCollection, isNull);
        transport1.publishConnection(
          _cacheBridgeReport(pair: _pairA, observedAt: 5000),
        );
        await Future<void>.delayed(const Duration(milliseconds: 20));
        expect(provider1.cachedFaceCollection, isNotNull);
        expect(provider1.cachedFaceCollection!.ordered, [_face1, _face2]);
        expect(storage.loadCachedFaceCollection(), isNotNull);
        provider1.dispose();
        bridge1.dispose();
        await transport1.close();

        // Simulate cold restart with Watch still disconnected.
        final transport2 = makeTransport();
        final bridge2 = WatchBridgeService(transport: transport2);
        final provider2 = WatchProvider(
          storage: storage,
          bridge: bridge2,
          apiService: NoNetworkWatchFaceApi(),
          ownsApiService: true,
        );
        expect(provider2.faceCollection.known, isFalse);
        expect(provider2.cachedFaceCollection, isNotNull);
        expect(provider2.cachedFaceCollection!.pair, _pairA);
        expect(provider2.cachedFaceCollection!.ordered, [_face1, _face2]);
        expect(provider2.nativeFaces.canMutate, isFalse);

        // Switching to a different paired watch clears stale faces from pair A.
        transport2.publishConnection({
          'connected': true,
          'hasPair': true,
          'pairId': _pairB,
          'faceCollectionKnown': false,
          'faceCollectionPair': _pairB,
          'faceCollectionEpoch': _epoch,
        });
        await Future<void>.delayed(const Duration(milliseconds: 20));
        expect(provider2.cachedFaceCollection, isNull);
        expect(storage.loadCachedFaceCollection(), isNull);

        // Save pair B faces, then clearLocalPairing wipes cache.
        transport2.publishConnection(
          _cacheBridgeReport(pair: _pairB, observedAt: 9000),
        );
        await Future<void>.delayed(const Duration(milliseconds: 20));
        expect(provider2.cachedFaceCollection?.pair, _pairB);
        await provider2.clearLocalPairing();
        expect(provider2.cachedFaceCollection, isNull);
        expect(storage.loadCachedFaceCollection(), isNull);

        provider2.dispose();
        bridge2.dispose();
        await transport2.close();
      },
    );

    testWidgets(
      'NativeFaceCollectionPanel renders cached faces instantly offline and blocks mutations until live',
      tags: ['widget'],
      (tester) async {
        final liveSample = NativeFaceCollection.fromBridge(
          _cacheBridgeReport(),
        );
        final cached = NativeFaceCollection.fromCacheJson(
          liveSample.toCacheJson(),
        )!;
        final events = StreamController<dynamic>.broadcast();
        final bridge = WatchBridgeService(events: events.stream);
        final controller = NativeFaceController(bridge);
        addTearDown(() async {
          controller.dispose();
          bridge.dispose();
          await events.close();
        });
        NativeWatchFace? opened;

        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: NativeFaceCollectionPanel(
                controller: controller,
                cachedCollection: cached,
                faceTitle: (f) => f.id == _face1 ? 'Waypoint' : 'Breathe',
                openFace: (f) => opened = f,
              ),
            ),
          ),
        );
        await tester.pump();

        // Cached faces appear immediately instead of "not received yet".
        expect(
          find.byKey(const ValueKey('native-my-faces-carousel')),
          findsOneWidget,
        );
        expect(find.text('Waypoint'), findsOneWidget);
        expect(find.text('Breathe'), findsOneWidget);
        expect(find.textContaining('not received'), findsNothing);

        // Tapping a cached face before live connection does not open editor.
        await tester.tap(find.text('Waypoint'));
        await tester.pump();
        expect(opened, isNull);

        // Once live collection arrives, tapping opens editor normally.
        events.add({'type': 'connection', 'data': _cacheBridgeReport()});
        await tester.pump();
        await tester.pump();
        await tester.tap(find.text('Waypoint'));
        await tester.pump();
        expect(opened?.id, _face1);
        await tester.pumpWidget(const CupertinoApp(home: SizedBox()));
      },
    );
  });

  group('NativeFaceObservationCache', () {
    test(
      'Only exact face facts are cached; telemetry does not parse them again',
      tags: ['unit'],
      () {
        final cache = NativeFaceObservationCache();
        final data = nativeFaceReport(1000);
        final first = cache.decode(data);
        for (var i = 0; i < 100; i++) {
          expect(
            identical(cache.decode({...data, 'batteryLevel': i}), first),
            isTrue,
          );
        }
        final changed = nativeFaceReport(1000, selected: kTestFace2);
        expect(identical(cache.decode(changed), first), isFalse);
        final next = cache.decode(changed);
        final bytes =
            ((changed['faceCollectionFaces'] as List).first
                    as Map)['configuration']
                as Uint8List;
        final index = utf8.decode(bytes).indexOf('opaque-token');
        bytes[index] = 'O'.codeUnitAt(0);
        final updated = cache.decode(changed);
        expect(identical(updated, next), isFalse);
        expect(updated.faces.first.configurationJson, contains('Opaque-token'));
        expect(next.faces.first.configurationJson, contains('opaque-token'));
      },
    );

    test(
      'Catalog bytes, availability, epoch and reconnection invalidate cached facts',
      tags: ['unit'],
      () {
        final cache = NativeFaceObservationCache();
        final data = nativeFaceReport(1000);
        data['faceComplicationCatalog'] = Uint8List.fromList(
          utf8.encode('{"native":{}}'),
        );
        data['faceComplicationCatalogComplete'] = true;
        final first = cache.decode(data);
        data['faceComplicationCatalog'] = Uint8List.fromList(
          utf8.encode('{"native":{"row":{}}}'),
        );
        final catalog = cache.decode(data);
        expect(identical(catalog, first), isFalse);
        ((data['faceCollectionFaces'] as List).first
                as Map)['archiveAvailable'] =
            false;
        final availability = cache.decode(data);
        expect(identical(availability, catalog), isFalse);
        expect(availability.faces.first.archiveAvailable, isFalse);
        data['faceCollectionEpoch'] = kTestFace2;
        final epoch = cache.decode(data);
        expect(epoch.epoch, kTestFace2);
        expect(identical(epoch, availability), isFalse);
        expect(cache.decode({'connected': false}).known, isFalse);
        expect(identical(cache.decode(data), epoch), isFalse);
        data['faceCollectionFaces'] = 'malformed';
        expect(cache.decode(data).known, isFalse);
      },
    );

    test(
      'Battery publications preserve device events but suppress duplicate face events',
      tags: ['unit'],
      () async {
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        var faces = 0, devices = 0;
        final fs = bridge.faceCollectionStream.listen((_) => faces++);
        final ds = bridge.deviceStream.listen((_) => devices++);
        for (var i = 0; i < 20; i++) {
          events.add({
            'type': 'connection',
            'data': {...nativeFaceReport(1000), 'batteryLevel': i},
          });
        }
        await flushMicrotasks();
        expect(devices, 20);
        expect(faces, 1);
        events.add({'type': 'connection', 'data': nativeFaceReport(1001)});
        await flushMicrotasks();
        expect(faces, 2);
        await fs.cancel();
        await ds.cancel();
        bridge.dispose();
        await events.close();
      },
    );
  });

  group('NativeFaceLibraryScreen', () {
    late StreamController<dynamic> events;
    late WatchBridgeService bridge;
    late NativeFaceController controller;
    late List<MethodCall> calls;
    late int stamp;

    void initialize() {
      events = StreamController<dynamic>();
      bridge = WatchBridgeService(events: events.stream);
      controller = NativeFaceController(bridge);
      calls = [];
      stamp = DateTime.now().millisecondsSinceEpoch;
      mockBridgeChannel((call) async {
        calls.add(call);
        return {'status': 'QUEUED', 'requestId': _face2};
      });
    }

    tearDown(() async {
      controller.dispose();
      bridge.dispose();
      await events.close();
    });

    String title(String id) => 'Face ${_libraryIds.indexOf(id) + 1}';

    Future<void> mount(WidgetTester tester) async {
      initialize();
      events.add({'type': 'connection', 'data': _libraryReport(stamp)});
      await tester.pump();
      await tester.pumpWidget(
        CupertinoApp(
          home: NativeFaceLibraryScreen(
            controller: controller,
            faceTitle: (face) => title(face.id),
            openFace: (_) {},
          ),
        ),
      );
    }

    testWidgets(
      'Edit drag stays pending until a fresh native order; one writer owns it',
      tags: ['widget'],
      (tester) async {
        await mount(tester);
        final list = tester.widget<SliverReorderableList>(
          find.byType(SliverReorderableList),
        );
        list.onReorderStart!(0);
        list.onReorderItem!(0, 2);
        await tester.pump();
        expect(calls.single.method, 'reorderNativeFaces');
        expect(calls.single.arguments['faceIds'], [
          _libraryIds[1],
          _libraryIds[2],
          _libraryIds[0],
        ]);
        expect(controller.collection.ordered, _libraryIds.take(3).toList());
        expect(controller.busy, isTrue);
        expect(find.textContaining('Changes confirmed'), findsNothing);
        expect(await controller.select(_libraryIds[1]), isFalse);
        expect(calls, hasLength(1));
        events.add({
          'type': 'operation',
          'data': {
            'requestId': _face2,
            'epoch': _epoch,
            'status': 'APP_ACK_RECEIVED',
          },
        });
        await tester.pump();
        expect(controller.busy, isTrue);
        events.add({
          'type': 'connection',
          'data': _libraryReport(
            stamp + 1,
            order: [_libraryIds[1], _libraryIds[2], _libraryIds[0]],
          ),
        });
        await tester.pump();
        expect(controller.result, NativeFaceResult.applied);
        expect(controller.collection.ordered, [
          _libraryIds[1],
          _libraryIds[2],
          _libraryIds[0],
        ]);
        expect(find.byType(CupertinoActivityIndicator), findsNothing);
        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'Changed order or reconnect during drag cannot move another face',
      tags: ['widget'],
      (tester) async {
        await mount(tester);
        var list = tester.widget<SliverReorderableList>(
          find.byType(SliverReorderableList),
        );
        list.onReorderStart!(0);
        events.add({
          'type': 'connection',
          'data': _libraryReport(
            stamp + 1,
            order: [_libraryIds[1], _libraryIds[0], _libraryIds[2]],
          ),
        });
        await tester.pump();
        list.onReorderItem!(0, 2);
        await tester.pump();
        expect(calls, isEmpty);
        list = tester.widget<SliverReorderableList>(
          find.byType(SliverReorderableList),
        );
        list.onReorderStart!(0);
        events.add({
          'type': 'connection',
          'data': _libraryReport(stamp + 2, epoch: _face2),
        });
        await tester.pump();
        list.onReorderItem!(0, 2);
        await tester.pump();
        expect(calls, isEmpty);
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'Deletion rechecks the pair after confirmation; last face is protected',
      tags: ['widget'],
      (tester) async {
        await mount(tester);
        await tester.tap(
          find
              .widgetWithIcon(CupertinoButton, CupertinoIcons.minus_circle_fill)
              .first,
        );
        await tester.pumpAndSettle();
        expect(find.byType(CupertinoAlertDialog), findsOneWidget);
        events.add({
          'type': 'connection',
          'data': _libraryReport(stamp + 1, epoch: _face2),
        });
        await tester.pump();
        await tester.tap(
          find.widgetWithText(CupertinoDialogAction, 'Delete Watch Face'),
        );
        await tester.pumpAndSettle();
        expect(calls, isEmpty);
        events.add({
          'type': 'connection',
          'data': _libraryReport(
            stamp + 2,
            order: [_libraryIds.first],
            epoch: _face2,
          ),
        });
        await tester.pump();
        await tester.pump();
        final button = tester.widget<CupertinoButton>(
          find.widgetWithIcon(
            CupertinoButton,
            CupertinoIcons.minus_circle_fill,
          ),
        );
        expect(button.onPressed, isNull);
        expect(controller.collection.ordered, [_libraryIds.first]);
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'Native drag handle is operable and rejected reorders restore native order',
      tags: ['widget'],
      (tester) async {
        await mount(tester);
        mockBridgeChannel((call) async {
          calls.add(call);
          return {'status': 'REJECTED'};
        });
        final handles = find.byType(ReorderableDragStartListener);
        final gesture = await tester.startGesture(
          tester.getCenter(handles.first),
        );
        await gesture.moveTo(
          tester.getCenter(handles.last) + const Offset(0, 30),
        );
        await tester.pump(const Duration(milliseconds: 500));
        await gesture.up();
        await tester.pumpAndSettle();
        expect(calls.single.method, 'reorderNativeFaces');
        expect(controller.result, NativeFaceResult.rejected);
        expect(controller.collection.ordered, _libraryIds.take(3).toList());
        final rows = [
          for (final id in _libraryIds.take(3))
            tester.getTopLeft(find.byKey(ValueKey(id))).dy,
        ];
        expect(rows[0], lessThan(rows[1]));
        expect(rows[1], lessThan(rows[2]));
        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'Accessible reorder actions share the guarded native writer',
      tags: ['widget'],
      (tester) async {
        await mount(tester);
        final handle = tester.widget<Semantics>(
          find.byWidgetPredicate(
            (widget) =>
                widget is Semantics &&
                widget.properties.label == 'Reorder Face 2',
          ),
        );
        final actions = handle.properties.customSemanticsActions!;
        expect(actions.keys.map((action) => action.label), [
          'Move Earlier',
          'Move Later',
        ]);
        actions.entries.first.value();
        await tester.pump();
        expect(calls.single.method, 'reorderNativeFaces');
        expect(calls.single.arguments['faceIds'], [
          _libraryIds[1],
          _libraryIds[0],
          _libraryIds[2],
        ]);
        final busyHandle = tester.widget<Semantics>(
          find.byWidgetPredicate(
            (widget) =>
                widget is Semantics &&
                widget.properties.label == 'Reorder Face 2',
          ),
        );
        expect(busyHandle.properties.customSemanticsActions, isEmpty);
        events.add({
          'type': 'connection',
          'data': _libraryReport(
            stamp + 1,
            order: [_libraryIds[1], _libraryIds[0], _libraryIds[2]],
          ),
        });
        await tester.pump();
        expect(controller.result, NativeFaceResult.applied);
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'Edit library stays scrollable on a narrow display with large text',
      tags: ['widget'],
      (tester) async {
        tester.view.devicePixelRatio = 1;
        tester.view.physicalSize = const Size(280, 640);
        addTearDown(tester.view.reset);
        initialize();
        events.add({
          'type': 'connection',
          'data': _libraryReport(stamp, order: _libraryIds),
        });
        await tester.pump();
        await tester.pumpWidget(
          CupertinoApp(
            home: MediaQuery(
              data: const MediaQueryData(
                size: Size(280, 640),
                textScaler: TextScaler.linear(2.4),
              ),
              child: NativeFaceLibraryScreen(
                controller: controller,
                faceTitle: (face) => '${title(face.id)} long native title',
                openFace: (_) {},
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        await tester.scrollUntilVisible(
          find.text('Refresh from Watch'),
          250,
          scrollable: find.byType(Scrollable),
        );
        expect(find.text('Refresh from Watch'), findsOneWidget);
        expect(tester.takeException(), isNull);
        expect(calls, isEmpty);
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'My Faces scrolls horizontally with scaled titles and opens detail without selection',
      tags: ['widget'],
      (tester) async {
        tester.view.devicePixelRatio = 1;
        initialize();
        tester.view.physicalSize = const Size(280, 640);
        addTearDown(tester.view.reset);
        events.add({
          'type': 'connection',
          'data': _libraryReport(stamp, order: _libraryIds),
        });
        await tester.pump();
        String? opened;
        await tester.pumpWidget(
          CupertinoApp(
            home: MediaQuery(
              data: const MediaQueryData(
                size: Size(280, 640),
                textScaler: TextScaler.linear(2.4),
              ),
              child: CupertinoPageScaffold(
                child: NativeFaceCollectionPanel(
                  controller: controller,
                  faceTitle: (face) => '${title(face.id)} long native title',
                  openFace: (face) => opened = face.id,
                  manage: () {},
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        expect(find.text('Create Copy'), findsNothing);
        expect(find.text('Refresh from Watch'), findsNothing);
        await tester.tap(find.text('Face 1 long native title'));
        expect(opened, _libraryIds.first);
        expect(calls, isEmpty);
        final list = find.byKey(const ValueKey('native-my-faces-carousel'));
        for (var i = 0; i < 7; i++) {
          await tester.drag(list, const Offset(-180, 0));
          await tester.pumpAndSettle();
        }
        await tester.tap(find.text('Face 8 long native title'));
        expect(opened, _libraryIds.last);
        expect(calls, isEmpty);
        expect(controller.collection.selected, _libraryIds.first);
        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox());
      },
    );
  });

  testWidgets(
    'NativeFaceCollectionPanel fits Ultra selected ring cleanly on narrow 320dp at 2.0x text scale',
    tags: ['widget'],
    (tester) async {
      addTearDown(Strings.resetToDefault);
      const pair = '11111111-1111-4111-8111-111111111111';
      const epoch = '22222222-2222-4222-8222-222222222222';
      const faceId = '33333333-3333-4333-8333-333333333333';
      final localBridge = WatchBridgeService(
        events: Stream.multi(
          (c) => c.add({
            'type': 'connection',
            'data': {
              'connected': true,
              'faceCollectionKnown': true,
              'faceCollectionComplete': true,
              'faceCollectionOrderKnown': true,
              'faceCollectionSelectionKnown': true,
              'faceCollectionPair': pair,
              'faceCollectionEpoch': epoch,
              'faceCollectionObservedAt': 1000,
              'activeFaceId': faceId,
              'faceCollectionOrder': [faceId],
              'faceCollectionFaces': [
                {
                  'id': faceId,
                  'bundle': 'com.apple.NTKModularUltraFaceBundle',
                  'configurationBytes': 6665,
                  'archiveAvailable': true,
                },
              ],
            },
          }),
        ),
      );
      final localController = NativeFaceController(localBridge);
      await tester.pumpWidget(
        CupertinoApp(
          locale: const Locale('ru'),
          localizationsDelegates: const [
            Strings.delegate,
            ...AppLocalizations.localizationsDelegates,
          ],
          supportedLocales: Strings.supportedLocales,
          home: MediaQuery(
            data: const MediaQueryData(
              size: Size(320, 640),
              textScaler: TextScaler.linear(2.0),
            ),
            child: CupertinoPageScaffold(
              child: SafeArea(
                child: ListView(
                  children: [
                    NativeFaceCollectionPanel(
                      controller: localController,
                      productType: 'Watch7,5',
                      faceTitle: (_) => 'Модульный Ultra со сложным названием',
                      manage: () {},
                    ),
                  ],
                ),
              ),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      expect(find.byType(WatchFaceBorderFrame), findsOneWidget);
      expect(find.byType(AppleWatchCaseFrame), findsNothing);
      localController.dispose();
      localBridge.dispose();
    },
  );
}
