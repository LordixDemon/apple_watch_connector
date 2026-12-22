import 'dart:convert';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/screens/my_watch/desktop_faces_screen.dart';
import 'package:apple_watch_companion/services/native_complication_choices.dart';
import 'package:apple_watch_companion/controllers/native_face_controller.dart';
import 'package:apple_watch_companion/services/native_face_gallery.dart';
import 'package:apple_watch_companion/services/native_face_edit_metadata.dart';
import 'package:apple_watch_companion/services/companion_platform.dart';
import 'package:apple_watch_companion/services/rust/rust_bridge_transport.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_core_api.dart';
import '../support/test_app.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  test(
    'Windows faces are session scoped and only installed faces can be selected',
    () async {
      const pair = '11111111-1111-4111-8111-111111111111';
      const epoch = '22222222-2222-4222-8222-222222222222';
      const id = '33333333-3333-4333-8333-333333333333';
      final api = FakeCoreApi();
      api.state.addAll({
        'phase': 'OPERATIONAL',
        'pairId': pair,
        'watchReady': true,
        'faceEpoch': epoch,
        'capabilities': {
          'platform': 'windows',
          'operationalIds': true,
          'features': {'faceSelection': true},
        },
      });
      final transport = RustBridgeTransport(api, pollInterval: null);
      final bridge = WatchBridgeService(
        transport: transport,
        platform: CompanionPlatform.desktop,
      );
      addTearDown(bridge.dispose);
      await Future<void>.delayed(Duration.zero);
      expect(bridge.faceCollection.epoch, epoch);
      expect(await bridge.refreshFaceCollection(), 'QUEUED');
      expect(api.commands.last['pairId'], pair);
      final config = jsonEncode({'bundle id': 'test', 'complications': {}});
      const provider = 'org.example.dial.watchkitapp';
      const descriptor = {
        'containerBundleIdentifier': provider,
        'extensionBundleIdentifier': 'org.example.dial.widgets',
        'kind': 'Pulse',
        'intent': 'AQID',
      };
      final catalog = jsonEncode({
        'WidgetComplications:$provider': {
          'pulse': {
            'identifier': 'pulse',
            'families': [11],
            'name': 'Pulse',
            'descriptor': descriptor,
          },
        },
      });
      api.state['faceList'] = {
        'catalog': catalog,
        'catalogComplete': true,
        'pair': pair,
        'epoch': epoch,
        'time': DateTime.now().millisecondsSinceEpoch,
        'complete': true,
        'selectionKnown': true,
        'orderKnown': true,
        'active': id,
        'order': [id],
        'rows': [
          {
            'id': id,
            'bundle': 'test',
            'configurationBytes': utf8.encode(config).length,
            'configuration': config,
          },
        ],
      };
      transport.refresh();
      await Future<void>.delayed(Duration.zero);
      expect(bridge.faceCollection.complete, isTrue);
      expect(bridge.faceCollection.selected, id);
      expect(bridge.faceCollection.face(id)?.configurationJson, config);
      expect(bridge.faceCollection.complicationCatalogComplete, isTrue);
      final received = bridge.faceCollection.cachedComplicationCatalog;
      final compatible = NativeComplicationChoices.forSlot(
        null,
        received,
        requiredFamilies: [11],
      );
      expect(compatible.single.value['descriptor'], descriptor);
      expect(
        NativeComplicationChoices.forSlot(
          null,
          received,
          requiredFamilies: [10],
        ),
        isEmpty,
      );
      expect((await bridge.selectNativeFace(id)).status, 'QUEUED');
      expect(api.commands.last, {
        'method': 'setActiveFace',
        'faceId': id,
        'pairId': pair,
        'epoch': epoch,
      });
      await bridge.removeNativeFace(id);
      expect(api.commands.last['method'], 'setActiveFace');
      final gallery = await NativeFaceGallery.load();
      final template = gallery.firstWhere(
        (t) =>
            !t.requiresPhotos &&
            t.title('en').toLowerCase().contains('modular'),
      );
      final slots = template.slotFamilies.entries.where(
        (e) => e.value.contains(11),
      );
      expect(slots, isNotEmpty);
      final items = NativeComplicationChoices.pickerItemsForTemplateSlot(
        template,
        slots.first.key,
        bridge.faceCollection,
      );
      expect(
        items.any((i) => i.title == 'Pulse' && i.section == 'Dial'),
        isTrue,
      );
      final archive = template.package(
        configuration: NativeFaceEditMetadata.forGalleryAddition(
          jsonDecode(template.configurationJson),
        ),
      );
      expect(archive.length, lessThanOrEqualTo(128 * 1024));
      expect(archive.take(4), [80, 75, 3, 4]);
      expect((await bridge.addNativeFace(archive)).status, 'QUEUED');
      expect(api.commands.last, {
        'method': 'addNativeFace',
        'archive': base64Encode(archive),
        'pairId': pair,
        'epoch': epoch,
      });
      const added = '44444444-4444-4444-8444-444444444444';
      api.onCommand = (request) => request['method'] == 'addNativeFace'
          ? {'status': 'QUEUED', 'requestId': added, 'faceId': added}
          : null;
      final controller = NativeFaceController(bridge);
      addTearDown(controller.dispose);
      final result = controller.import(archive);
      await Future<void>.delayed(Duration.zero);
      final faces = api.state['faceList'] as Map;
      api.state['faceList'] = {
        ...faces,
        'order': [id, added],
        'active': added,
        'rows': [
          ...faces['rows'],
          {'id': added, 'bundle': 'test', 'configurationBytes': 100},
        ],
        'time': faces['time'] + 1,
      };
      api.state['operationStatuses'] = [
        {
          'seq': 1,
          'epoch': id,
          'requestId': added,
          'status': 'NATIVE_FACE_APPLIED',
        },
      ];
      transport.refresh();
      await Future<void>.delayed(Duration.zero);
      expect(controller.busy, isTrue);
      api.state['operationStatuses'] = [
        {
          'seq': 2,
          'epoch': epoch,
          'requestId': added,
          'status': 'NATIVE_FACE_APPLIED',
        },
      ];
      transport.refresh();
      expect(await result.timeout(const Duration(seconds: 3)), isTrue);
      expect(controller.collection.selected, added);
      api.state['faceEpoch'] = id;
      transport.refresh();
      await Future<void>.delayed(Duration.zero);
      expect(bridge.faceCollection.known, isFalse);
      expect(bridge.faceCollection.cachedComplicationCatalog, isEmpty);
    },
  );

  test(
    'TOCTOU pairId/epoch change across refresh rejects face commands and invalid faceId is rejected',
    () async {
      const pairA = '11111111-1111-4111-8111-111111111111';
      const pairB = '55555555-5555-4555-8555-555555555555';
      const epochA = '22222222-2222-4222-8222-222222222222';
      const epochB = '66666666-6666-4666-8666-666666666666';
      const faceId = '33333333-3333-4333-8333-333333333333';
      final archive = Uint8List.fromList([80, 75, 3, 4, 1, 2, 3]);

      Map<String, dynamic> baseState({
        String pair = pairA,
        String epoch = epochA,
      }) => {
        'apiVersion': 1,
        'epoch': 1,
        'phase': 'OPERATIONAL',
        'adapterState': 'POWERED_ON',
        'pairId': pair,
        'watchReady': true,
        'faceEpoch': epoch,
        'faceListSeq': 1,
        'capabilities': {
          'platform': 'windows',
          'operationalIds': true,
          'features': {'faceSelection': true},
        },
        'faceList': {
          'pair': pair,
          'epoch': epoch,
          'time': 1000,
          'complete': true,
          'selectionKnown': true,
          'orderKnown': true,
          'active': faceId,
          'order': [faceId],
          'rows': [
            {
              'id': faceId,
              'bundle': 'com.apple.test',
              'configurationBytes': 2,
              'configuration': '{}',
            },
          ],
        },
      };

      Future<void> expectRejectedForInvalidFaceId() async {
        final api = FakeCoreApi(initialState: baseState());
        final transport = RustBridgeTransport(api, pollInterval: null);
        addTearDown(transport.dispose);
        transport.refresh();
        for (final bad in [
          '',
          'not-a-uuid',
          '33333333-3333-4333-8333-33333333333A',
          123,
        ]) {
          expect(
            await transport.invoke('setActiveFace', {'faceId': bad}),
            {'status': 'REJECTED'},
          );
        }
        expect(api.commands, isEmpty);
      }

      await expectRejectedForInvalidFaceId();

      for (final (changeLabel, mutate) in [
        ('pairId', (Map<String, dynamic> s) => s['pairId'] = pairB),
        ('epoch', (Map<String, dynamic> s) => s['faceEpoch'] = epochB),
      ]) {
        for (final (method, args) in [
          ('setActiveFace', <String, dynamic>{'faceId': faceId}),
          ('addNativeFace', <String, dynamic>{'archive': archive}),
          ('refreshFaceCollection', <String, dynamic>{}),
        ]) {
          final api = FakeCoreApi(initialState: baseState());
          final transport = RustBridgeTransport(api, pollInterval: null);
          addTearDown(transport.dispose);
          transport.refresh();
          // Mutate backing state without an intermediate refresh() call.
          mutate(api.state);
          expect(
            await transport.invoke(method, args),
            {'status': 'UNAVAILABLE'},
            reason: '$method must reject TOCTOU $changeLabel change',
          );
          expect(
            api.commands,
            isEmpty,
            reason: '$method must not forward on TOCTOU $changeLabel change',
          );
        }
      }
    },
  );

  test(
    'malformed faceList and rows keep bridgeAvailable true without crashing refresh',
    () async {
      const pair = '11111111-1111-4111-8111-111111111111';
      const epoch = '22222222-2222-4222-8222-222222222222';
      const faceId = '33333333-3333-4333-8333-333333333333';
      final api = FakeCoreApi(
        initialState: {
          'apiVersion': 1,
          'epoch': 1,
          'phase': 'OPERATIONAL',
          'adapterState': 'POWERED_ON',
          'pairId': pair,
          'watchReady': true,
          'faceEpoch': epoch,
          'faceListSeq': 1,
          'capabilities': {
            'platform': 'windows',
            'operationalIds': true,
            'features': {'faceSelection': true},
          },
        },
      );
      final transport = RustBridgeTransport(api, pollInterval: null);
      addTearDown(transport.dispose);
      final connections = <Map<String, dynamic>>[];
      final sub = transport.events.listen((event) {
        if (event is Map && event['type'] == 'connection') {
          connections.add(Map<String, dynamic>.from(event['data'] as Map));
        }
      });
      addTearDown(sub.cancel);
      await Future<void>.delayed(Duration.zero);

      final malformedPayloads = <Object?>[
        'not-a-map',
        12345,
        {
          'pair': pair,
          'epoch': epoch,
          'rows': 'not-a-list',
          'order': 'not-a-list',
          'catalog': 999,
          'catalogComplete': 'yes',
        },
        {
          'pair': pair,
          'epoch': epoch,
          'rows': [
            'bad-row',
            42,
            {
              'id': faceId,
              'bundle': 'com.apple.test',
              'configurationBytes': 2,
              'configuration': 999,
            },
          ],
          'order': [faceId],
          'catalog': '{}',
          'catalogComplete': true,
        },
      ];
      for (var i = 0; i < malformedPayloads.length; i++) {
        api.state['faceList'] = malformedPayloads[i];
        api.state['faceListSeq'] = i + 2;
        api.state['batteryLevel'] = 50 + i;
        transport.refresh();
        await Future<void>.delayed(Duration.zero);
        expect(connections.last['bridgeAvailable'], isTrue);
      }
      final lastRows = connections.last['faceCollectionFaces'] as List?;
      expect(lastRows, hasLength(1));
      expect(lastRows!.single.containsKey('configuration'), isFalse);
    },
  );

  test(
    'faceListSeq caches identical rows/catalog, invalidates on increment, and bypasses when absent',
    () async {
      const pair = '11111111-1111-4111-8111-111111111111';
      const epoch = '22222222-2222-4222-8222-222222222222';
      const faceId = '33333333-3333-4333-8333-333333333333';
      Map<String, dynamic> faceList({String catalog = '{}'}) => {
        'pair': pair,
        'epoch': epoch,
        'time': 1000,
        'complete': true,
        'selectionKnown': true,
        'orderKnown': true,
        'active': faceId,
        'order': [faceId],
        'catalog': catalog,
        'catalogComplete': true,
        'rows': [
          {
            'id': faceId,
            'bundle': 'com.apple.test',
            'configurationBytes': 2,
            'configuration': '{}',
          },
        ],
      };

      final api = FakeCoreApi(
        initialState: {
          'apiVersion': 1,
          'epoch': 1,
          'phase': 'OPERATIONAL',
          'adapterState': 'POWERED_ON',
          'pairId': pair,
          'watchReady': true,
          'faceEpoch': epoch,
          'faceListSeq': 5,
          'batteryLevel': 80,
          'faceList': faceList(),
          'capabilities': {
            'platform': 'windows',
            'operationalIds': true,
            'features': {'faceSelection': true},
          },
        },
      );
      final transport = RustBridgeTransport(api, pollInterval: null);
      addTearDown(transport.dispose);
      final connections = <Map<String, dynamic>>[];
      final sub = transport.events.listen((event) {
        if (event is Map && event['type'] == 'connection') {
          connections.add(Map<String, dynamic>.from(event['data'] as Map));
        }
      });
      addTearDown(sub.cancel);
      await Future<void>.delayed(Duration.zero);
      final ev1 = connections.last;

      // Unrelated snapshot change with same faceListSeq reuses identical cached objects.
      api.state['batteryLevel'] = 81;
      transport.refresh();
      await Future<void>.delayed(Duration.zero);
      final ev2 = connections.last;
      expect(
        identical(ev1['faceCollectionFaces'], ev2['faceCollectionFaces']),
        isTrue,
      );
      expect(
        identical(
          ev1['faceComplicationCatalog'],
          ev2['faceComplicationCatalog'],
        ),
        isTrue,
      );
      expect(
        identical(ev1['faceCollectionOrder'], ev2['faceCollectionOrder']),
        isTrue,
      );

      // Incrementing faceListSeq rebuilds rows/catalog/order and reflects new content.
      api.state['faceListSeq'] = 6;
      api.state['faceList'] = faceList(catalog: '{"k":1}');
      transport.refresh();
      await Future<void>.delayed(Duration.zero);
      final ev3 = connections.last;
      expect(
        identical(ev2['faceCollectionFaces'], ev3['faceCollectionFaces']),
        isFalse,
      );
      expect(
        identical(
          ev2['faceComplicationCatalog'],
          ev3['faceComplicationCatalog'],
        ),
        isFalse,
      );
      expect(
        utf8.decode(ev3['faceComplicationCatalog'] as Uint8List),
        '{"k":1}',
      );

      // Removing faceListSeq bypasses caching on every refresh tick.
      api.state.remove('faceListSeq');
      api.state['batteryLevel'] = 82;
      transport.refresh();
      await Future<void>.delayed(Duration.zero);
      final ev4 = connections.last;

      api.state['batteryLevel'] = 83;
      transport.refresh();
      await Future<void>.delayed(Duration.zero);
      final ev5 = connections.last;
      expect(
        identical(ev4['faceCollectionFaces'], ev5['faceCollectionFaces']),
        isFalse,
      );
      expect(
        identical(
          ev4['faceComplicationCatalog'],
          ev5['faceComplicationCatalog'],
        ),
        isFalse,
      );
      expect(
        identical(ev4['faceCollectionOrder'], ev5['faceCollectionOrder']),
        isFalse,
      );
    },
  );

  testWidgets(
    'DesktopFacesScreen renders installed faces, current badge, localized copy, and retry on gallery load error',
    tags: ['widget'],
    (tester) async {
      const pair = '11111111-1111-4111-8111-111111111111';
      const epoch = '22222222-2222-4222-8222-222222222222';
      const activeId = '33333333-3333-4333-8333-333333333333';
      const otherId = '44444444-4444-4444-8444-444444444444';
      final observedAt = DateTime.now().millisecondsSinceEpoch;
      final modularConfig = utf8.encode(
        jsonEncode({'bundle id': 'com.apple.Clock.NTKZeusModular'}),
      );
      final chronoConfig = utf8.encode(
        jsonEncode({'bundle id': 'com.apple.Clock.NTKChronograph'}),
      );
      Map<String, dynamic> connection(int ts) => {
        'bridgeAvailable': true,
        'identityKnown': true,
        'connected': true,
        'hasPair': true,
        'pairId': pair,
        'faceCollectionPair': pair,
        'faceCollectionEpoch': epoch,
        'faceCollectionKnown': true,
        'faceCollectionObservedAt': ts,
        'faceCollectionComplete': true,
        'faceCollectionOrderKnown': true,
        'faceCollectionSelectionKnown': true,
        'activeFaceId': activeId,
        'faceCollectionOrder': [activeId, otherId],
        'faceCollectionFaces': [
          {
            'id': activeId,
            'bundle': 'com.apple.Clock.NTKZeusModular',
            'configurationBytes': modularConfig.length,
            'configuration': modularConfig,
          },
          {
            'id': otherId,
            'bundle': 'com.apple.Clock.NTKChronograph',
            'configurationBytes': chronoConfig.length,
            'configuration': chronoConfig,
          },
        ],
        'features': {'faceSelection': true},
      };

      late FakeBridgeTransport transport;
      transport = FakeBridgeTransport(
        onInvoke: (method, args) async {
          if (method == 'refreshFaceCollection') {
            Future<void>.microtask(
              () => transport.publishConnection(connection(observedAt + 1000)),
            );
            return {
              'status': 'QUEUED',
              'requestId': 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
            };
          }
          return {'status': 'QUEUED'};
        },
      );

      NativeFaceGallery.resetForTesting();
      rootBundle.clear();
      var assetLoads = 0;
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMessageHandler('flutter/assets', (message) async {
            final key = const StringCodec().decodeMessage(message);
            if (key != null && key.startsWith('assets/native_faces/')) {
              assetLoads++;
              return null;
            }
            return null;
          });
      addTearDown(() {
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
            .setMockMessageHandler('flutter/assets', null);
        rootBundle.clear();
        NativeFaceGallery.resetForTesting();
      });

      await pumpWithWatchProviders(
        tester,
        const DesktopFacesScreen(),
        transport: transport,
        initialConnection: connection(observedAt),
        locale: const Locale('en'),
      );
      final strings = Strings.current;
      expect(find.text(strings.myFaces), findsOneWidget);
      expect(find.text(strings.nativeFaceAdd), findsOneWidget);
      expect(find.text(strings.desktopFacesTapToSelect), findsOneWidget);
      expect(find.text(strings.currentFaceBadge), findsOneWidget);
      expect(find.byIcon(CupertinoIcons.check_mark), findsOneWidget);
      expect(find.text('1'), findsOneWidget);
      expect(find.text('2'), findsOneWidget);

      await tester.tap(find.text(strings.nativeFaceAdd));
      await tester.pumpAndSettle();
      expect(find.text(strings.desktopFacesAddMakesCurrent), findsOneWidget);
      expect(find.text(strings.desktopFacesTemplatesLoadError), findsOneWidget);
      expect(find.text(strings.nativeFaceRetry), findsOneWidget);
      final loadsBeforeRetry = assetLoads;
      expect(loadsBeforeRetry, greaterThan(0));

      await tester.tap(find.text(strings.nativeFaceRetry));
      await tester.pumpAndSettle();
      expect(assetLoads, greaterThan(loadsBeforeRetry));
      expect(find.text(strings.desktopFacesTemplatesLoadError), findsOneWidget);
    },
  );

  testWidgets(
    'DesktopFacesScreen renders mutation rejection copy when select() is rejected',
    tags: ['widget'],
    (tester) async {
      const pair = '11111111-1111-4111-8111-111111111111';
      const epoch = '22222222-2222-4222-8222-222222222222';
      const activeId = '33333333-3333-4333-8333-333333333333';
      const otherId = '44444444-4444-4444-8444-444444444444';
      final observedAt = DateTime.now().millisecondsSinceEpoch;
      final modularConfig = utf8.encode(
        jsonEncode({'bundle id': 'com.apple.Clock.NTKZeusModular'}),
      );
      final chronoConfig = utf8.encode(
        jsonEncode({'bundle id': 'com.apple.Clock.NTKChronograph'}),
      );
      Map<String, dynamic> connection(int ts) => {
        'bridgeAvailable': true,
        'identityKnown': true,
        'connected': true,
        'hasPair': true,
        'pairId': pair,
        'faceCollectionPair': pair,
        'faceCollectionEpoch': epoch,
        'faceCollectionKnown': true,
        'faceCollectionObservedAt': ts,
        'faceCollectionComplete': true,
        'faceCollectionOrderKnown': true,
        'faceCollectionSelectionKnown': true,
        'activeFaceId': activeId,
        'faceCollectionOrder': [activeId, otherId],
        'faceCollectionFaces': [
          {
            'id': activeId,
            'bundle': 'com.apple.Clock.NTKZeusModular',
            'configurationBytes': modularConfig.length,
            'configuration': modularConfig,
          },
          {
            'id': otherId,
            'bundle': 'com.apple.Clock.NTKChronograph',
            'configurationBytes': chronoConfig.length,
            'configuration': chronoConfig,
          },
        ],
        'features': {'faceSelection': true},
      };

      final invokedMethods = <String>[];
      late FakeBridgeTransport transport;
      transport = FakeBridgeTransport(
        onInvoke: (method, args) async {
          invokedMethods.add(method);
          if (method == 'refreshFaceCollection') {
            Future<void>.microtask(
              () => transport.publishConnection(connection(observedAt + 1000)),
            );
            return {
              'status': 'QUEUED',
              'requestId': 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
            };
          }
          if (method == 'setActiveFace') {
            return {'status': 'REJECTED'};
          }
          return {'status': 'QUEUED'};
        },
      );

      await pumpWithWatchProviders(
        tester,
        const DesktopFacesScreen(),
        transport: transport,
        initialConnection: connection(observedAt),
        locale: const Locale('en'),
      );
      final strings = Strings.current;
      expect(invokedMethods, contains('refreshFaceCollection'));

      await tester.tap(find.text('2'));
      await tester.pumpAndSettle();

      expect(invokedMethods, contains('setActiveFace'));
      expect(find.text(strings.nativeFaceRejected), findsOneWidget);
      expect(
        find.text(strings.requestNotSentCheckTheConnection),
        findsNothing,
      );
    },
  );
}
