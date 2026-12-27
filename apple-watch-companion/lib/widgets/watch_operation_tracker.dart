import 'dart:async';
import 'package:flutter/foundation.dart';
import '../providers/watch_provider.dart';

/// Standard receipt returned by queued Watch bridge commands.
typedef WatchOperationReceipt = ({String status, String? requestId});

/// Lifecycle phase of a queued Watch operation tracked via
/// `WatchProvider.operationStatusStream`.
enum WatchOperationPhase {
  idle,
  submitting,
  queued,
  confirmed,
  rejected,
  failed,
  unavailable,
}

/// Localized status messages mapped from [WatchOperationPhase].
///
/// Leaving [submitting] as `null` suppresses premature status banners while
/// awaiting the immediate bridge receipt.
class WatchOperationMessages {
  final String? submitting;
  final String queued;
  final String confirmed;
  final String rejected;
  final String failed;
  final String unavailable;

  const WatchOperationMessages({
    this.submitting,
    required this.queued,
    required this.confirmed,
    required this.rejected,
    required this.failed,
    required this.unavailable,
  });

  String? textFor(WatchOperationPhase phase) => switch (phase) {
    WatchOperationPhase.idle => null,
    WatchOperationPhase.submitting => submitting,
    WatchOperationPhase.queued => queued,
    WatchOperationPhase.confirmed => confirmed,
    WatchOperationPhase.rejected => rejected,
    WatchOperationPhase.failed => failed,
    WatchOperationPhase.unavailable => unavailable,
  };
}

/// Tracks a single queued Watch bridge operation from submission through
/// `operationStatusStream` completion or failure.
class WatchOperationTracker extends ChangeNotifier {
  static const int _maxEarlyBufferedEvents = 64;

  final bool completeOnAppAck;
  final bool handleUnknownAsFailure;
  final VoidCallback? onConfirmed;

  StreamSubscription<Map<String, dynamic>>? _sub;
  WatchOperationPhase _phase = WatchOperationPhase.idle;
  bool _silent = false;
  String? _pendingRequestId;
  final List<({String requestId, String status})> _earlyEvents = [];
  bool _disposed = false;

  WatchOperationTracker({
    required Stream<Map<String, dynamic>> stream,
    this.completeOnAppAck = false,
    this.handleUnknownAsFailure = true,
    this.onConfirmed,
  }) {
    _sub = stream.listen(_handleEvent);
  }

  WatchOperationPhase get phase => _phase;
  bool get silent => _silent;
  String? get pendingRequestId => _pendingRequestId;

  bool get isBusy =>
      _phase == WatchOperationPhase.submitting ||
      _phase == WatchOperationPhase.queued;

  bool get isError =>
      _phase == WatchOperationPhase.rejected ||
      _phase == WatchOperationPhase.failed ||
      _phase == WatchOperationPhase.unavailable;

  bool get isPending =>
      _phase == WatchOperationPhase.submitting ||
      _phase == WatchOperationPhase.queued;

  bool get showBanner => _phase != WatchOperationPhase.idle && !_silent;

  void beginSubmit({bool silent = false}) {
    if (_disposed) return;
    _earlyEvents.clear();
    _phase = WatchOperationPhase.submitting;
    _silent = silent;
    _pendingRequestId = null;
    notifyListeners();
  }

  void attachReceipt(WatchOperationReceipt receipt) {
    if (_disposed) return;
    final requestId = receipt.requestId;
    if ((receipt.status == 'QUEUED' || receipt.status == 'ACCEPTED') &&
        requestId != null &&
        requestId.isNotEmpty) {
      final bufferedStatuses = [
        for (final event in _earlyEvents)
          if (event.requestId == requestId) event.status,
      ];
      _earlyEvents.clear();
      _pendingRequestId = requestId;
      _phase = WatchOperationPhase.queued;
      var confirmed = false;
      for (final status in bufferedStatuses) {
        if (_pendingRequestId != requestId) break;
        final result = _applyStatusTransition(status);
        if (result.confirmed) {
          confirmed = true;
        }
      }
      notifyListeners();
      if (confirmed && !_disposed) {
        onConfirmed?.call();
      }
      return;
    }
    _earlyEvents.clear();
    _pendingRequestId = null;
    if (receipt.status == 'UNAVAILABLE') {
      _phase = WatchOperationPhase.unavailable;
    } else if (receipt.status == 'REJECTED') {
      _phase = WatchOperationPhase.rejected;
    } else {
      _phase = WatchOperationPhase.failed;
    }
    notifyListeners();
  }

  void reset({bool clearStatus = true}) {
    if (_disposed) return;
    _earlyEvents.clear();
    final hadPending = _pendingRequestId != null;
    final wasBusy = isBusy;
    final prevPhase = _phase;
    final prevSilent = _silent;
    _pendingRequestId = null;
    if (clearStatus || wasBusy) {
      _phase = WatchOperationPhase.idle;
      _silent = false;
    }
    if (hadPending || _phase != prevPhase || _silent != prevSilent) {
      notifyListeners();
    }
  }

  ({bool changed, bool confirmed}) _applyStatusTransition(String status) {
    switch (status) {
      case 'HAL_ACCEPTED':
      case 'IDS_QUEUED':
        if (_phase != WatchOperationPhase.queued) {
          _phase = WatchOperationPhase.queued;
          return (changed: true, confirmed: false);
        }
        return (changed: false, confirmed: false);
      case 'APP_ACK_RECEIVED':
        if (completeOnAppAck) {
          _pendingRequestId = null;
          _phase = WatchOperationPhase.confirmed;
          return (changed: true, confirmed: true);
        }
        if (_phase != WatchOperationPhase.queued) {
          _phase = WatchOperationPhase.queued;
          return (changed: true, confirmed: false);
        }
        return (changed: false, confirmed: false);
      case 'APP_RESPONSE_RECEIVED':
        _pendingRequestId = null;
        _phase = WatchOperationPhase.confirmed;
        return (changed: true, confirmed: true);
      case 'REJECTED':
        _pendingRequestId = null;
        _phase = WatchOperationPhase.rejected;
        return (changed: true, confirmed: false);
      case 'FAILED':
      case 'EXPIRED':
        _pendingRequestId = null;
        _phase = WatchOperationPhase.failed;
        return (changed: true, confirmed: false);
      case 'UNKNOWN':
        if (handleUnknownAsFailure) {
          _pendingRequestId = null;
          _phase = WatchOperationPhase.failed;
          return (changed: true, confirmed: false);
        }
        if (_phase != WatchOperationPhase.queued) {
          _phase = WatchOperationPhase.queued;
          return (changed: true, confirmed: false);
        }
        return (changed: false, confirmed: false);
      default:
        return (changed: false, confirmed: false);
    }
  }

  void _handleEvent(Map<String, dynamic> event) {
    if (_disposed) return;
    final reqId = event['requestId'];
    if (reqId is! String || reqId.isEmpty) return;
    final status = event['status'];
    if (status is! String || status.isEmpty) return;

    final pending = _pendingRequestId;
    if (pending == null) {
      if (_phase == WatchOperationPhase.submitting) {
        if (_earlyEvents.length >= _maxEarlyBufferedEvents) {
          _earlyEvents.removeAt(0);
        }
        _earlyEvents.add((requestId: reqId, status: status));
      }
      return;
    }
    if (reqId != pending) return;

    final result = _applyStatusTransition(status);
    if (result.changed) {
      notifyListeners();
    }
    if (result.confirmed && !_disposed) {
      onConfirmed?.call();
    }
  }

  @override
  void dispose() {
    if (_disposed) return;
    _disposed = true;
    _pendingRequestId = null;
    _earlyEvents.clear();
    unawaited(_sub?.cancel());
    _sub = null;
    super.dispose();
  }
}

/// Session-guarded controller for Watch App Preferences delta commands
/// (`AppStoreScreen`, `AppViewScreen`, `DisplayBrightnessScreen`,
/// `GeneralSettingsScreen`, `WatchAppDetailScreen`).
///
/// Captures the active `(pair, epoch)` session before sending, cancels cleanly
/// if the Watch disconnects or reconnects onto a different `pair`/`epoch`, and
/// refreshes `WatchProvider.getWatchAppPreferences(force: true)` on
/// `APP_ACK_RECEIVED` or `APP_RESPONSE_RECEIVED`.
class WatchAppPrefsCommandController extends ChangeNotifier {
  final WatchProvider provider;
  late final WatchOperationTracker _tracker;
  ({String pair, String epoch})? _submittedSession;
  int _submitGeneration = 0;
  bool _disposed = false;

  WatchAppPrefsCommandController({required this.provider}) {
    _tracker = WatchOperationTracker(
      stream: provider.operationStatusStream,
      completeOnAppAck: true,
      handleUnknownAsFailure: true,
      onConfirmed: _onConfirmed,
    );
    _tracker.addListener(_onTrackerChanged);
    provider.addListener(_onProviderChanged);
  }

  WatchOperationPhase get phase => _tracker.phase;
  String? get pendingRequestId => _tracker.pendingRequestId;
  bool get silent => _tracker.silent;
  bool get isBusy => _tracker.isBusy;
  bool get isError => _tracker.isError;
  bool get isPending => _tracker.isPending;
  bool get showBanner => _tracker.showBanner;

  bool _isActiveSession(({String pair, String epoch})? expected) {
    if (!provider.device.isConnected) return false;
    final snap = provider.watchAppPrefsSnapshot;
    if (snap == null || !snap.live) return false;
    if (expected == null) return true;
    final current = provider.activeWatchAppPrefsSession;
    if (current != expected) return false;
    return snap.pair == expected.pair && snap.epoch == expected.epoch;
  }

  void _onProviderChanged() {
    if (_disposed) return;
    if (isBusy && !_isActiveSession(_submittedSession)) {
      reset(clearStatus: true);
    }
  }

  void _onTrackerChanged() {
    if (_disposed) return;
    if (!_tracker.isBusy) {
      _submittedSession = null;
    }
    notifyListeners();
  }

  void _onConfirmed() {
    if (_disposed) return;
    unawaited(provider.getWatchAppPreferences(force: true));
  }

  /// Submits a Watch app preferences command if the current snapshot is live,
  /// editable (`snap.canEdit`), and bound to a valid `(pair, epoch)` session.
  Future<void> submit(Future<WatchOperationReceipt> Function() command) async {
    if (_disposed || isBusy) return;
    final snap = provider.watchAppPrefsSnapshot;
    final submitted = provider.activeWatchAppPrefsSession;
    if (snap == null ||
        !snap.live ||
        !snap.canEdit ||
        submitted == null ||
        !_isActiveSession(submitted)) {
      return;
    }
    final generation = ++_submitGeneration;
    _submittedSession = submitted;
    _tracker.beginSubmit();
    if (_disposed || _submitGeneration != generation) return;

    WatchOperationReceipt receipt;
    try {
      receipt = await command();
    } catch (_) {
      if (_disposed || _submitGeneration != generation) return;
      if (!_isActiveSession(submitted)) {
        reset(clearStatus: true);
        return;
      }
      _submittedSession = null;
      _tracker.attachReceipt((status: 'UNAVAILABLE', requestId: null));
      return;
    }

    if (_disposed || _submitGeneration != generation) return;
    if (!_isActiveSession(submitted)) {
      reset(clearStatus: true);
      return;
    }
    _tracker.attachReceipt(receipt);
    if (!_disposed && !_tracker.isBusy) {
      _submittedSession = null;
    }
  }

  /// Convenience wrapper for encoded Watch App Preferences JSON deltas.
  Future<void> submitDelta(String? payloadJson) async {
    if (payloadJson == null) return;
    await submit(() => provider.updateWatchAppPreferences(payloadJson));
  }

  void reset({bool clearStatus = true}) {
    if (_disposed) return;
    _submitGeneration++;
    _submittedSession = null;
    _tracker.reset(clearStatus: clearStatus);
  }

  @override
  void dispose() {
    if (_disposed) return;
    _disposed = true;
    _submitGeneration++;
    _submittedSession = null;
    provider.removeListener(_onProviderChanged);
    _tracker.removeListener(_onTrackerChanged);
    _tracker.dispose();
    super.dispose();
  }
}
