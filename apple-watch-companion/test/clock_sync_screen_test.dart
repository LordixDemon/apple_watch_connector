import 'dart:async';

import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/clock_sync_screen.dart';
import 'package:apple_watch_companion/services/bridge_transport.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

class _ClockTransport implements BridgeTransport {
  static const pair = '00000000-0000-0000-0000-000000000001';
  static const epoch = '00000000-0000-0000-0000-000000000002';
  static const timer = '00000000-0000-0000-0000-000000000003';
  final controller = StreamController<dynamic>();
  final calls = <(String, Map<String, dynamic>?)>[];
  final enabled = <String, bool>{};
  var supported = true;
  var timerStatus = 'READY';

  @override
  Stream<dynamic> get events => controller.stream;

  @override
  Future<dynamic> invoke(String method, [Map<String, dynamic>? args]) async {
    calls.add((method, args));
    if (method == 'setClockSync') {
      enabled[args!['mode'] as String] = args['value'] == true;
      return {'status': 'SAVED'};
    }
    if (method == 'clockTimerAction') return {'status': 'QUEUED'};
    if (method != 'getClockSync') return {};
    return {
      'status': 'CLOCK_STATUS',
      'clockAppAvailable': supported,
      'pairId': pair,
      'epoch': epoch,
      'alarms': {
        'status': 'READY',
        'alarmsEnabled': enabled['alarms'] ?? false,
        'alarms': [
          {'label': 'Test alarm', 'hour': 23, 'minute': 17, 'enabled': false},
        ],
      },
      'timers': {
        'status': timerStatus,
        'timersEnabled': enabled['timers'] ?? false,
        'timers': [
          {
            'timerId': timer,
            'label': 'Test timer',
            'state': 'paused',
            'remainingMillis': 90000,
          },
        ],
      },
    };
  }
}

Future<_ClockTransport> _open(
  WidgetTester tester, {
  bool supported = true,
}) async {
  SharedPreferences.setMockInitialValues({});
  final transport = _ClockTransport()..supported = supported;
  final bridge = WatchBridgeService(transport: transport);
  final provider = WatchProvider(
    storage: SettingsStorage(await SharedPreferences.getInstance()),
    bridge: bridge,
  );
  addTearDown(() async {
    provider.dispose();
    bridge.dispose();
    await transport.controller.close();
  });
  tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
  await tester.pumpWidget(
    ChangeNotifierProvider.value(
      value: provider,
      child: const CupertinoApp(home: ClockSyncScreen()),
    ),
  );
  await tester.pumpAndSettle();
  return transport;
}

void main() {
  testWidgets('alarm sharing is opt-in and status reads are scoped to alarms', (
    tester,
  ) async {
    final transport = await _open(tester);
    expect(find.text('23:17'), findsOneWidget);
    expect(find.text('Test alarm'), findsOneWidget);
    expect(
      tester.widget<CupertinoSwitch>(find.byType(CupertinoSwitch)).value,
      isFalse,
    );
    await tester.tap(find.byType(CupertinoSwitch));
    await tester.pumpAndSettle();
    expect(transport.calls.lastWhere((call) => call.$1 == 'setClockSync').$2, {
      'mode': 'alarms',
      'value': true,
    });
    expect(transport.calls.lastWhere((call) => call.$1 == 'getClockSync').$2, {
      'mode': 'alarms',
    });
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets(
    'timer action uses the rendered pair, epoch and native timer ID',
    (tester) async {
      final transport = await _open(tester);
      await tester.tap(find.text('Timers'));
      await tester.pumpAndSettle();
      await tester.ensureVisible(find.text('Test timer'));
      await tester.pumpAndSettle();
      expect(find.text('1:30'), findsOneWidget);
      await tester.tap(find.text('Test timer'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Resume'));
      await tester.pumpAndSettle();
      final request = transport.calls
          .lastWhere((call) => call.$1 == 'clockTimerAction')
          .$2!;
      expect(request['action'], 'resume');
      expect(request['pairId'], _ClockTransport.pair);
      expect(request['epoch'], _ClockTransport.epoch);
      expect(request['timerId'], _ClockTransport.timer);
      transport.timerStatus = 'CONFIRMING';
      await tester.pump(const Duration(seconds: 3));
      await tester.pumpAndSettle();
      await tester.ensureVisible(find.text('New Watch Timer'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('New Watch Timer'));
      await tester.pumpAndSettle();
      expect(find.byType(CupertinoAlertDialog), findsNothing);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets('missing Android Clock disables the sharing switch', (
    tester,
  ) async {
    final transport = await _open(tester, supported: false);
    expect(find.text('Phone sharing requires AOSP Clock.'), findsOneWidget);
    await tester.tap(find.byType(CupertinoSwitch));
    await tester.pumpAndSettle();
    expect(transport.calls.where((call) => call.$1 == 'setClockSync'), isEmpty);
    await tester.pumpWidget(const SizedBox());
  });
}
