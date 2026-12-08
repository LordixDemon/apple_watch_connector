import 'dart:async';
import 'dart:collection';

/// Thrown when a queued preview decode is skipped because its widget scrolled
/// off-screen before a worker slot opened (matching Apple FaceQueue cancellation).
final class NativePreviewCancelledException implements Exception {
  const NativePreviewCancelledException();
  @override
  String toString() => 'NativePreviewCancelledException';
}

final class _QueuedPreviewTask {
  final bool Function()? shouldRun;
  final void Function() start;
  final void Function() cancel;
  const _QueuedPreviewTask({
    required this.shouldRun,
    required this.start,
    required this.cancel,
  });
}

/// Shared by indexed and component previews. Includes the platform codec step,
/// so only two full pixel buffers can be in flight across both formats.
/// Supports visibility-based cancellation and LIFO prioritization of fresh
/// on-screen cards during fast scrolling.
final class NativePreviewDecodeQueue {
  static final shared = NativePreviewDecodeQueue();
  int _active = 0;
  int peak = 0;
  final _pending = Queue<_QueuedPreviewTask>();
  int get active => _active;
  int get pending => _pending.length;

  Future<T> run<T>(
    Future<T> Function() task, {
    bool Function()? shouldRun,
    bool prioritize = false,
  }) {
    // Prune already-scrolled-away tasks before enforcing the queue cap.
    _pruneCancelled();
    if (_pending.length >= 256) {
      return Future.error(
        const FormatException('Native preview queue exceeded.'),
      );
    }
    final result = Completer<T>();
    void start() {
      if (shouldRun != null && !shouldRun()) {
        if (!result.isCompleted) {
          result.completeError(const NativePreviewCancelledException());
        }
        _pump();
        return;
      }
      _active++;
      Future.sync(
        task,
      ).then(result.complete, onError: result.completeError).whenComplete(() {
        _active--;
        _pump();
      });
    }

    if (_active < 2) {
      start();
    } else {
      final entry = _QueuedPreviewTask(
        shouldRun: shouldRun,
        start: start,
        cancel: () {
          if (!result.isCompleted) {
            result.completeError(const NativePreviewCancelledException());
          }
        },
      );
      if (prioritize) {
        _pending.addFirst(entry);
      } else {
        _pending.addLast(entry);
      }
      if (_pending.length > peak) peak = _pending.length;
    }
    return result.future;
  }

  void _pruneCancelled() {
    if (_pending.isEmpty) return;
    final survivors = <_QueuedPreviewTask>[];
    while (_pending.isNotEmpty) {
      final item = _pending.removeFirst();
      if (item.shouldRun != null && !item.shouldRun!()) {
        item.cancel();
      } else {
        survivors.add(item);
      }
    }
    for (final item in survivors) {
      _pending.addLast(item);
    }
  }

  void _pump() {
    while (_active < 2 && _pending.isNotEmpty) {
      final next = _pending.removeFirst();
      if (next.shouldRun != null && !next.shouldRun!()) {
        next.cancel();
        continue;
      }
      next.start();
    }
  }
}
