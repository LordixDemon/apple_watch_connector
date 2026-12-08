import 'dart:async';
import 'dart:isolate';
import 'dart:typed_data';
import 'native_component_preview_codec.dart';
import 'native_indexed_preview_codec.dart';

/// Persistent 2-worker isolate pool with zero-copy [TransferableTypedData] RGBA
/// transfers, matching Apple's MainThreadAvoidingSnapshotClient pattern without
/// spawning/destroying a Dart Isolate per watch face thumbnail.
final class NativePreviewWorkerPool {
  static final shared = NativePreviewWorkerPool._();
  NativePreviewWorkerPool._();

  static const _maxWorkers = 2;
  static const _idleTimeout = Duration(seconds: 8);

  final List<_PreviewWorker> _workers = [];
  int _nextWorker = 0;

  Future<({int width, int height, Uint8List rgba})> decodeComponent({
    required Uint8List data,
    required String digest,
    required List<double> colors,
  }) => _dispatch(
    (
      kind: _DecodeKind.component,
      a: TransferableTypedData.fromList([data]),
      b: null,
      digest: digest,
      colors: colors,
      premultiply: true,
    ),
  );

  Future<({int width, int height, Uint8List rgba})> decodeIndexed({
    required Uint8List frame,
    required Uint8List map,
    required String digest,
    bool premultiply = true,
  }) => _dispatch(
    (
      kind: _DecodeKind.indexed,
      a: TransferableTypedData.fromList([frame]),
      b: TransferableTypedData.fromList([map]),
      digest: digest,
      colors: null,
      premultiply: premultiply,
    ),
  );

  Future<({int width, int height, Uint8List rgba})> _dispatch(
    _WorkerPayload payload,
  ) async {
    final worker = _selectWorker();
    return worker.run(payload);
  }

  _PreviewWorker _selectWorker() {
    // Prefer an idle already-spawned worker.
    for (final w in _workers) {
      if (!w.disposed && w.inFlight == 0) return w;
    }
    if (_workers.length < _maxWorkers) {
      final w = _PreviewWorker(
        onIdleDisposed: (dead) => _workers.remove(dead),
      );
      _workers.add(w);
      return w;
    }
    _workers.removeWhere((w) => w.disposed);
    if (_workers.isEmpty) {
      final w = _PreviewWorker(
        onIdleDisposed: (dead) => _workers.remove(dead),
      );
      _workers.add(w);
      return w;
    }
    final chosen = _workers[_nextWorker++ % _workers.length];
    return chosen;
  }
}

enum _DecodeKind { component, indexed }

typedef _WorkerPayload = ({
  _DecodeKind kind,
  TransferableTypedData a,
  TransferableTypedData? b,
  String digest,
  List<double>? colors,
  bool premultiply,
});

final class _PreviewWorker {
  final void Function(_PreviewWorker) onIdleDisposed;
  _PreviewWorker({required this.onIdleDisposed});

  Future<SendPort>? _ready;
  Isolate? _isolate;
  ReceivePort? _receive;
  final Map<int, Completer<({int width, int height, Uint8List rgba})>>
  _pending = {};
  int _nextId = 1;
  Timer? _idleTimer;
  bool disposed = false;

  int get inFlight => _pending.length;

  Future<SendPort> _ensureStarted() {
    if (_ready != null) return _ready!;
    final completer = Completer<SendPort>();
    _ready = completer.future;
    // Run port setup and idle timer in Zone.root so widget tests running inside
    // FakeAsync never see background isolate lifecycle timers as pending UI timers.
    Zone.root.run(() async {
      try {
        final receive = ReceivePort();
        _receive = receive;
        final isolate = await Isolate.spawn(
          _workerMain,
          receive.sendPort,
          debugName: 'NativePreviewWorker',
        );
        _isolate = isolate;
        receive.listen((Object? message) {
          if (message is SendPort) {
            if (!completer.isCompleted) completer.complete(message);
            return;
          }
          if (message is List && message.length == 5) {
            final id = message[0] as int;
            final req = _pending.remove(id);
            if (req != null) {
              final error = message[1];
              if (error != null) {
                req.completeError(
                  error is String ? FormatException(error) : error,
                );
              } else {
                final width = message[2] as int;
                final height = message[3] as int;
                final transfer = message[4] as TransferableTypedData;
                req.complete((
                  width: width,
                  height: height,
                  rgba: transfer.materialize().asUint8List(),
                ));
              }
            }
            _scheduleIdleShutdown();
          }
        });
      } catch (error, stack) {
        _ready = null;
        if (!completer.isCompleted) completer.completeError(error, stack);
        _disposeNow();
      }
    });
    return _ready!;
  }

  Future<({int width, int height, Uint8List rgba})> run(
    _WorkerPayload payload,
  ) async {
    _idleTimer?.cancel();
    _idleTimer = null;
    final port = await _ensureStarted();
    if (disposed) {
      throw const FormatException('Preview worker disposed.');
    }
    final id = _nextId++;
    final completer = Completer<({int width, int height, Uint8List rgba})>();
    _pending[id] = completer;
    port.send([
      id,
      payload.kind.index,
      payload.a,
      payload.b,
      payload.digest,
      payload.colors,
      payload.premultiply,
    ]);
    return completer.future;
  }

  void _scheduleIdleShutdown() {
    if (_pending.isNotEmpty || disposed) return;
    _idleTimer?.cancel();
    _idleTimer = Zone.root.createTimer(
      NativePreviewWorkerPool._idleTimeout,
      () {
        if (_pending.isEmpty && !disposed) {
          _disposeNow();
        }
      },
    );
  }

  void _disposeNow() {
    if (disposed) return;
    disposed = true;
    _idleTimer?.cancel();
    _idleTimer = null;
    _receive?.close();
    _receive = null;
    _isolate?.kill(priority: Isolate.immediate);
    _isolate = null;
    for (final c in _pending.values) {
      if (!c.isCompleted) {
        c.completeError(const FormatException('Preview worker closed.'));
      }
    }
    _pending.clear();
    onIdleDisposed(this);
  }
}

void _workerMain(SendPort mainPort) {
  final inbox = ReceivePort();
  mainPort.send(inbox.sendPort);
  inbox.listen((Object? raw) {
    if (raw is! List || raw.length != 7) return;
    final id = raw[0] as int;
    final kindIndex = raw[1] as int;
    final a = raw[2] as TransferableTypedData;
    final b = raw[3] as TransferableTypedData?;
    final digest = raw[4] as String;
    final colors = raw[5] as List<double>?;
    final premultiply = raw[6] as bool;
    try {
      final ({int width, int height, Uint8List rgba}) result;
      if (kindIndex == _DecodeKind.component.index) {
        result = NativeComponentPreviewCodec.decode(
          a.materialize().asUint8List(),
          digest,
          colors!,
        );
      } else {
        result = NativeIndexedPreviewCodec.decode(
          a.materialize().asUint8List(),
          b!.materialize().asUint8List(),
          digest,
          premultiply: premultiply,
        );
      }
      mainPort.send([
        id,
        null,
        result.width,
        result.height,
        TransferableTypedData.fromList([result.rgba]),
      ]);
    } catch (error) {
      mainPort.send([id, error.toString(), 0, 0, null]);
    }
  });
}
