import 'package:apple_watch_companion/services/rust/rust_core_api.dart';

/// Configurable in-memory [CoreApi] for desktop/Rust FFI bridge tests.
class FakeCoreApi implements CoreApi {
  FakeCoreApi({Map<String, dynamic>? initialState, this.onCommand})
    : state = initialState != null
          ? Map<String, dynamic>.from(initialState)
          : <String, dynamic>{
              'apiVersion': 1,
              'epoch': 0,
              'phase': 'IDLE',
              'adapterState': 'UNKNOWN',
              'watchReady': false,
              'devices': <Map<String, dynamic>>[],
              'capabilities': {
                'discovery': true,
                'pairing': false,
                'operationalIds': false,
              },
            };

  final Map<String, dynamic> state;
  final List<Map<String, dynamic>> calls = [];
  String? throwOn;
  Map<String, dynamic>? Function(Map<String, dynamic> request)? onCommand;

  List<Map<String, dynamic>> get commands =>
      calls.where((c) => c['method'] != 'snapshot').toList();

  @override
  Map<String, dynamic> command(Map<String, dynamic> request) {
    calls.add(Map<String, dynamic>.from(request));
    if (request['method'] == throwOn) {
      throw StateError('Native call failed');
    }
    if (onCommand != null) {
      final handled = onCommand!(request);
      if (handled != null) {
        return handled;
      }
    }
    if (request['method'] == 'selectAdapter') {
      state['selectedAdapterId'] = request['id'];
      state['adapterSelectionStatus'] = 'READY';
      return {'status': 'APPLIED'};
    }
    return request['method'] == 'snapshot'
        ? Map<String, dynamic>.from(state)
        : {'status': 'QUEUED'};
  }
}
