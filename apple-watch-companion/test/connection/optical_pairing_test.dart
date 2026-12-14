import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:apple_watch_companion/screens/connection/optical_pairing_lab_screen.dart';
import 'package:apple_watch_companion/services/optical/optical_frame.dart';
import 'package:apple_watch_companion/services/optical/optical_reader.dart';
import '../support/channel_mocks.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('OpticalFrame YUV packing and validation', () {
    test(
      'planar padded YUV becomes interleaved UV without luma or padding',
      tags: ['unit'],
      () {
        final u = Uint8List.fromList([10, 11, 99, 12, 13]);
        final v = Uint8List.fromList([20, 21, 88, 22, 23]);
        final frame = OpticalFrame.fromYuv420(
          4,
          4,
          OpticalPlane(u, 3, 1),
          OpticalPlane(v, 3, 1),
        );
        expect(frame.width, 2);
        expect(frame.height, 2);
        expect(frame.uv, [10, 20, 11, 21, 12, 22, 13, 23]);
        u[0] = 0;
        expect(frame.uv[0], 10);
      },
    );

    test(
      'aliased Android NV21 planes respect pixel strides and UV order',
      tags: ['unit'],
      () {
        final shared = Uint8List.fromList([
          20,
          10,
          21,
          11,
          99,
          99,
          22,
          12,
          23,
          13,
        ]);
        final frame = OpticalFrame.fromYuv420(
          4,
          4,
          OpticalPlane(Uint8List.sublistView(shared, 1), 6, 2),
          OpticalPlane(shared, 6, 2),
        );
        expect(frame.uv, [10, 20, 11, 21, 12, 22, 13, 23]);
      },
    );

    test(
      'truncated and overlapping rows and unbounded dimensions fail closed',
      tags: ['unit'],
      () {
        final bytes = Uint8List(4), valid = OpticalPlane(Uint8List(4), 2, 1);
        for (final invalid in [
          OpticalPlane(bytes, 1, 1),
          OpticalPlane(bytes, 2, 2),
          OpticalPlane(bytes, 2, 0),
          OpticalPlane(bytes, 100, 1),
        ]) {
          expect(
            () => OpticalFrame.fromYuv420(4, 4, invalid, valid),
            throwsFormatException,
          );
        }
        for (final dimensions in [(0, 4), (3, 4), (4, 3), (4096, 2160)]) {
          expect(
            () => OpticalFrame.fromYuv420(
              dimensions.$1,
              dimensions.$2,
              valid,
              valid,
            ),
            throwsFormatException,
          );
        }
      },
    );
  });

  group('OpticalReader IPC decoding', () {
    final frame = OpticalFrame.fromYuv420(
      32,
      32,
      OpticalPlane(Uint8List(256), 16, 1),
      OpticalPlane(Uint8List(256), 16, 1),
    );

    test(
      'starts one decoder, sends packed UV and treats empty frame as no recognition',
      tags: ['unit'],
      () async {
        final calls = <MethodCall>[];
        mockBridgeChannel((call) async {
          calls.add(call);
          if (call.method == 'processOpticalFrame') {
            return {
              'frames': calls
                  .where((c) => c.method == 'processOpticalFrame')
                  .length,
              'recognized': false,
            };
          }
          return null;
        });

        final reader = OpticalReader();
        expect(await reader.add(frame), isNull);
        expect(await reader.add(frame), isNull);
        expect(calls.map((c) => c.method), [
          'startOpticalDecoder',
          'processOpticalFrame',
          'processOpticalFrame',
        ]);
        expect(calls.first.arguments, {'width': 16, 'height': 16});
        expect((calls[1].arguments['uv'] as Uint8List).length, 512);
        expect(reader.frames, 2);
        await reader.close();
        await reader.close();
        expect(calls.where((c) => c.method == 'stopOpticalDecoder').length, 1);
      },
    );

    test(
      'recognition returns only a handle and public name without starting a pair',
      tags: ['unit'],
      () async {
        final calls = <MethodCall>[];
        mockBridgeChannel((call) async {
          calls.add(call);
          if (call.method == 'processOpticalFrame') {
            return {
              'frames': 1,
              'recognized': true,
              'token': 'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee',
              'advertisedName': '12345EOT',
            };
          }
          return null;
        });

        final reader = OpticalReader();
        final result = await reader.add(frame);
        expect(result?.advertisedName, '12345EOT');
        expect(result?.token, 'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee');
        expect(calls.any((c) => c.method == 'beginPairing'), isFalse);
        await reader.close();
      },
    );

    test(
      'rejects malformed recognition instead of manufacturing a candidate',
      tags: ['unit'],
      () async {
        mockBridgeChannel((call) async {
          if (call.method == 'processOpticalFrame') {
            return {
              'frames': 1,
              'recognized': true,
              'token': 'invalid',
              'advertisedName': '12345EOT',
            };
          }
          return null;
        });

        final reader = OpticalReader();
        await expectLater(reader.add(frame), throwsFormatException);
        await reader.close();
      },
    );

    test(
      'OpticalReader throws FormatException on invalid frames or non-UUID tokens',
      tags: ['unit'],
      () async {
        Map<String, dynamic> response = {'frames': 'bad', 'recognized': false};
        mockBridgeChannel((call) async {
          if (call.method == 'processOpticalFrame') return response;
          return null;
        });

        final plane = OpticalPlane(Uint8List(4), 2, 1);
        final tinyFrame = OpticalFrame.fromYuv420(4, 4, plane, plane);
        final reader = OpticalReader();

        await expectLater(
          reader.add(tinyFrame),
          throwsA(isA<FormatException>()),
        );

        response = {
          'frames': 1,
          'recognized': true,
          'token': 'not-a-valid-uuid-token-1234',
          'advertisedName': '12345ABC',
        };
        await expectLater(
          reader.add(tinyFrame),
          throwsA(isA<FormatException>()),
        );
        await reader.close();
      },
    );
  });

  group('Optical pairing overlay UI', () {
    testWidgets(
      'OpticalViewfinderOverlayPainter paints cleanly across portrait, landscape, and tiny viewports',
      tags: ['widget'],
      (tester) async {
        for (final size in const [
          Size(360, 640),
          Size(280, 480),
          Size(780, 360),
          Size(200, 200),
        ]) {
          await tester.pumpWidget(
            CupertinoApp(
              home: Center(
                child: SizedBox.fromSize(
                  size: size,
                  child: CustomPaint(
                    painter: OpticalViewfinderOverlayPainter(
                      scanning: true,
                      hasError: false,
                      topReserve: 72,
                      bottomReserve: 216,
                    ),
                  ),
                ),
              ),
            ),
          );
          expect(tester.takeException(), isNull);
        }
      },
    );
  });
}
