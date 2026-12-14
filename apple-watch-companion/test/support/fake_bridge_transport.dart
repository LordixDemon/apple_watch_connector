import 'dart:async';
import 'package:apple_watch_companion/services/bridge_transport.dart';

/// Configurable in-memory [BridgeTransport] for unit and widget tests.
class FakeBridgeTransport implements BridgeTransport {
  FakeBridgeTransport({
    this.onInvoke,
    this.defaultResponse = const {'status': 'QUEUED'},
  });

  Future<dynamic> Function(String method, Map<String, dynamic>? arguments)?
  onInvoke;
  dynamic defaultResponse;

  final StreamController<dynamic> controller =
      StreamController<dynamic>.broadcast();
  final List<({String method, Map<String, dynamic>? arguments})> calls = [];

  List<String> get invokedMethods => [for (final call in calls) call.method];

  List<Map<String, dynamic>> get watchSettingCalls => [
    for (final call in calls)
      if (call.method == 'setWatchSetting' && call.arguments != null)
        call.arguments!,
  ];

  @override
  Stream<dynamic> get events => controller.stream;

  @override
  Future<dynamic> invoke(
    String method, [
    Map<String, dynamic>? arguments,
  ]) async {
    calls.add((method: method, arguments: arguments));
    if (onInvoke != null) {
      return onInvoke!(method, arguments);
    }
    return defaultResponse;
  }

  void publishEvent(Map<String, dynamic> event) => controller.add(event);

  void publishConnection(Map<String, dynamic> data) =>
      controller.add({'type': 'connection', 'data': data});

  void publishOperation(Map<String, dynamic> data) =>
      controller.add({'type': 'operation', 'data': data});

  void publishHealth(Map<String, dynamic> data) =>
      controller.add({'type': 'health', 'data': data});

  void publishCallAction(Map<String, dynamic> data) =>
      controller.add({'type': 'callAction', 'data': data});

  Future<void> close() async {
    if (!controller.isClosed) {
      await controller.close();
    }
  }
}
