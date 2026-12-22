import 'dart:convert';
import 'package:apple_watch_companion/services/native_complication_choices.dart';
import 'package:apple_watch_companion/controllers/native_face_controller.dart';
import 'package:apple_watch_companion/services/native_face_gallery.dart';
import 'package:apple_watch_companion/services/native_face_edit_metadata.dart';
import 'package:apple_watch_companion/services/companion_platform.dart';
import 'package:apple_watch_companion/services/rust/rust_bridge_transport.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:flutter_test/flutter_test.dart';
import '../support/fake_core_api.dart';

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
}
