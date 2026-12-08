import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/controllers/native_face_controller.dart';
import 'package:apple_watch_companion/models/native_face_collection.dart';
import 'package:apple_watch_companion/models/watch_face.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/services/bridge_transport.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/services/watch_face_api_service.dart';
import 'package:apple_watch_companion/widgets/native_face_collection_panel.dart';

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

Map<String, dynamic> _bridgeReport({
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

class _FakeTransport implements BridgeTransport {
  final controller = StreamController<dynamic>.broadcast();
  @override
  Stream<dynamic> get events => controller.stream;
  @override
  Future<dynamic> invoke(String method, [Map<String, dynamic>? arguments]) async {
    if (method == 'unpairWatch') return {'status': 'UNPAIRED'};
    return {'status': 'QUEUED'};
  }
}

class _StubCatalog extends WatchFaceApiService {
  @override
  Future<List<WatchFace>> loadCachedFaces() async => const [];
  @override
  Future<List<WatchFace>> fetchRemoteFaces({String endpoint = ''}) async =>
      const [];
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  test(
    'NativeFaceCollection cache JSON round-trip preserves faces while keeping connected=false',
    () {
      final live = NativeFaceCollection.fromBridge(_bridgeReport());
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
    () async {
      SharedPreferences.setMockInitialValues({});
      final storage = await SettingsStorage.init();
      final transport1 = _FakeTransport();
      final bridge1 = WatchBridgeService(transport: transport1);
      final provider1 = WatchProvider(
        storage: storage,
        bridge: bridge1,
        apiService: _StubCatalog(),
        ownsApiService: true,
      );

      expect(provider1.cachedFaceCollection, isNull);
      transport1.controller.add({
        'type': 'connection',
        'data': _bridgeReport(pair: _pairA, observedAt: 5000),
      });
      await Future<void>.delayed(const Duration(milliseconds: 20));
      expect(provider1.cachedFaceCollection, isNotNull);
      expect(provider1.cachedFaceCollection!.ordered, [_face1, _face2]);
      expect(storage.loadCachedFaceCollection(), isNotNull);
      provider1.dispose();
      bridge1.dispose();
      await transport1.controller.close();

      // Simulate cold restart with Watch still disconnected.
      final transport2 = _FakeTransport();
      final bridge2 = WatchBridgeService(transport: transport2);
      final provider2 = WatchProvider(
        storage: storage,
        bridge: bridge2,
        apiService: _StubCatalog(),
        ownsApiService: true,
      );
      expect(provider2.faceCollection.known, isFalse);
      expect(provider2.cachedFaceCollection, isNotNull);
      expect(provider2.cachedFaceCollection!.pair, _pairA);
      expect(provider2.cachedFaceCollection!.ordered, [_face1, _face2]);
      expect(provider2.nativeFaces.canMutate, isFalse);

      // Switching to a different paired watch clears stale faces from pair A.
      transport2.controller.add({
        'type': 'connection',
        'data': {
          'connected': true,
          'hasPair': true,
          'pairId': _pairB,
          'faceCollectionKnown': false,
          'faceCollectionPair': _pairB,
          'faceCollectionEpoch': _epoch,
        },
      });
      await Future<void>.delayed(const Duration(milliseconds: 20));
      expect(provider2.cachedFaceCollection, isNull);
      expect(storage.loadCachedFaceCollection(), isNull);

      // Save pair B faces, then clearLocalPairing wipes cache.
      transport2.controller.add({
        'type': 'connection',
        'data': _bridgeReport(pair: _pairB, observedAt: 9000),
      });
      await Future<void>.delayed(const Duration(milliseconds: 20));
      expect(provider2.cachedFaceCollection?.pair, _pairB);
      await provider2.clearLocalPairing();
      expect(provider2.cachedFaceCollection, isNull);
      expect(storage.loadCachedFaceCollection(), isNull);

      provider2.dispose();
      bridge2.dispose();
      await transport2.controller.close();
    },
  );

  testWidgets(
    'NativeFaceCollectionPanel renders cached faces instantly offline and blocks mutations until live',
    (tester) async {
      final liveSample = NativeFaceCollection.fromBridge(_bridgeReport());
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
      events.add({'type': 'connection', 'data': _bridgeReport()});
      await tester.pump();
      await tester.pump();
      await tester.tap(find.text('Waypoint'));
      await tester.pump();
      expect(opened?.id, _face1);
      await tester.pumpWidget(const CupertinoApp(home: SizedBox()));
    },
  );
}
