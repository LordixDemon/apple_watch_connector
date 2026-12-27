import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:flutter/scheduler.dart';
import 'package:provider/provider.dart';
import '../models/native_watch_settings.dart';
import '../providers/watch_provider.dart';

/// Receipt returned by [WatchSettingCommandController.setValue].
@immutable
final class BridgeCommandResult {
  final String status;

  const BridgeCommandResult(this.status);

  bool get isQueued => status == 'QUEUED';
  bool get isStored => status == 'STORED';
  bool get isAccepted => isQueued || isStored;
  bool get isError => !isAccepted;

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is BridgeCommandResult && status == other.status;

  @override
  int get hashCode => status.hashCode;

  @override
  String toString() => 'BridgeCommandResult($status)';
}

/// Returns true when the paired watch and active backend allow editing native
/// Watch settings (online `QUEUED` or offline-persisted `STORED`).
bool canEditWatchSettings(WatchProvider provider) =>
    provider.hasPair &&
    (provider.features.watchSettings || !provider.features.known);

bool _settingValuesEqual(Object? a, Object? b) {
  if (a == b) return true;
  if (a is num && b is num) {
    return (a.toDouble() - b.toDouble()).abs() < 1e-4;
  }
  return false;
}

int? _maxPositiveMs(Iterable<int?> candidates) {
  int? maxMs;
  for (final ms in candidates) {
    if (ms != null && ms > 0 && (maxMs == null || ms > maxMs)) {
      maxMs = ms;
    }
  }
  return maxMs;
}

final class _SettingEditEntry {
  final Object optimisticValue;
  final int generation;
  final int? baselineMaxMs;
  final NativeWatchSettingOrigin? baselineOrigin;
  final double? baselineSourceTimestamp;
  final Object? baselineValue;
  bool inFlight;
  Timer? expiryTimer;

  _SettingEditEntry({
    required this.optimisticValue,
    required this.generation,
    required this.baselineMaxMs,
    required this.baselineOrigin,
    required this.baselineSourceTimestamp,
    required this.baselineValue,
    required this.inFlight,
  });
}

/// Coordinates optimistic Watch setting writes, per-setting pending flags,
/// offline `STORED` info cues, and error rollbacks without flickering during
/// rapid consecutive edits.
class WatchSettingCommandController extends ChangeNotifier {
  final Duration pendingTimeout;
  final Map<NativeWatchSetting, _SettingEditEntry> _edits = {};
  int _nextGeneration = 0;
  bool _storedOffline = false;
  String? _errorStatus;
  String? _lastStatus;
  bool _disposed = false;
  bool _postFrameNotifyScheduled = false;

  WatchSettingCommandController({
    this.pendingTimeout = const Duration(seconds: 30),
  });

  bool get hasStoredOffline => _storedOffline;
  String? get errorStatus => _errorStatus;
  String? get lastStatus => _lastStatus;

  /// Returns the optimistic value while a write is pending, or the latest
  /// observed value from [settings].
  Object? effectiveValue(
    NativeWatchSetting setting,
    NativeWatchSettings settings,
  ) =>
      _edits[setting]?.optimisticValue ??
      settings.observationOf(setting)?.value;

  bool? effectiveBool(
    NativeWatchSetting setting,
    NativeWatchSettings settings,
  ) {
    final value = effectiveValue(setting, settings);
    return value is bool ? value : null;
  }

  int? effectiveInt(NativeWatchSetting setting, NativeWatchSettings settings) {
    final value = effectiveValue(setting, settings);
    return value is int ? value : null;
  }

  double? effectiveDouble(
    NativeWatchSetting setting,
    NativeWatchSettings settings,
  ) {
    final value = effectiveValue(setting, settings);
    return value is num ? value.toDouble() : null;
  }

  String? effectiveString(
    NativeWatchSetting setting,
    NativeWatchSettings settings,
  ) {
    final value = effectiveValue(setting, settings);
    return value is String ? value : null;
  }

  bool isPending(NativeWatchSetting setting) => _edits.containsKey(setting);

  bool isInFlight(NativeWatchSetting setting) =>
      _edits[setting]?.inFlight == true;

  void dismissStoredNotice() {
    if (_disposed || !_storedOffline) return;
    _storedOffline = false;
    _safeNotify();
  }

  void clearError() {
    if (_disposed || _errorStatus == null) return;
    _errorStatus = null;
    _safeNotify();
  }

  void dismissStatus() {
    if (_disposed || (!_storedOffline && _errorStatus == null)) return;
    _storedOffline = false;
    _errorStatus = null;
    _safeNotify();
  }

  bool _isConfirmedByObservation(
    _SettingEditEntry entry,
    NativeSettingObservation? obs,
  ) {
    if (obs == null) return false;

    // Never confirm an active edit from a phone-origin observation whose value
    // differs from the active optimistic target (e.g. a superseded edit's snapshot).
    if (obs.origin == NativeWatchSettingOrigin.phone) {
      if (!obs.hasValue ||
          !_settingValuesEqual(obs.value, entry.optimisticValue)) {
        return false;
      }
      if (entry.baselineMaxMs == null) {
        return true;
      }
      final phoneMs =
          (obs.phoneWriteMs != null && obs.phoneWriteMs! > 0
              ? obs.phoneWriteMs
              : null) ??
          _maxPositiveMs([
            obs.observedAt.millisecondsSinceEpoch,
            obs.observedAtMs,
          ]);
      if (phoneMs == null) return false;
      if (phoneMs > entry.baselineMaxMs!) return true;
      return phoneMs == entry.baselineMaxMs! &&
          (entry.baselineOrigin != NativeWatchSettingOrigin.phone ||
              !_settingValuesEqual(entry.baselineValue, entry.optimisticValue));
    }

    if (obs.origin == NativeWatchSettingOrigin.watch) {
      final watchMs =
          (obs.observedAtMs != null && obs.observedAtMs! > 0
              ? obs.observedAtMs
              : null) ??
          (obs.phoneWriteMs == null && obs.observedAt.millisecondsSinceEpoch > 0
              ? obs.observedAt.millisecondsSinceEpoch
              : null);
      if (entry.baselineMaxMs != null) {
        if (watchMs != null) {
          return watchMs > entry.baselineMaxMs!;
        }
        return obs.sourceTimestamp != null &&
            (entry.baselineSourceTimestamp == null ||
                obs.sourceTimestamp! > entry.baselineSourceTimestamp!);
      }
      if (entry.baselineOrigin != NativeWatchSettingOrigin.watch) {
        return true;
      }
      if (watchMs != null) {
        return true;
      }
      if (obs.sourceTimestamp != null &&
          (entry.baselineSourceTimestamp == null ||
              obs.sourceTimestamp! > entry.baselineSourceTimestamp!)) {
        return true;
      }
      return obs.hasValue &&
          _settingValuesEqual(obs.value, entry.optimisticValue);
    }

    // Legacy observations without explicit origin (flat `watchSetting_*` keys).
    final obsTs = _maxPositiveMs([
      obs.observedAtMs,
      obs.phoneWriteMs,
      obs.observedAt.millisecondsSinceEpoch,
    ]);
    if (entry.baselineMaxMs == null) {
      return obs.hasValue &&
          _settingValuesEqual(obs.value, entry.optimisticValue);
    }
    if (obsTs != null && obsTs > entry.baselineMaxMs!) {
      return true;
    }
    return obsTs != null &&
        obsTs == entry.baselineMaxMs! &&
        obs.hasValue &&
        _settingValuesEqual(obs.value, entry.optimisticValue) &&
        !_settingValuesEqual(entry.baselineValue, entry.optimisticValue);
  }

  /// Clears optimistic/pending overrides once a newer or confirmed observation
  /// arrives from [WatchProvider], without flickering while writes are in
  /// flight or during unrelated rebuilds.
  void syncFromSettings(NativeWatchSettings settings) {
    if (_disposed || _edits.isEmpty) return;
    final confirmed = <NativeWatchSetting>[];
    for (final mapEntry in _edits.entries) {
      final entry = mapEntry.value;
      if (entry.inFlight) continue;
      final obs = settings.observationOf(mapEntry.key);
      if (_isConfirmedByObservation(entry, obs)) {
        confirmed.add(mapEntry.key);
      }
    }
    if (confirmed.isEmpty) return;
    for (final setting in confirmed) {
      _edits.remove(setting)?.expiryTimer?.cancel();
    }
    _safeNotify();
  }

  /// Sends a typed setting command with optimistic UI state and automatic
  /// rollback on error (`REJECTED` / `UNAVAILABLE` / failure).
  ///
  /// Both `'QUEUED'` (online) and `'STORED'` (offline persisted on phone) are
  /// treated as non-error receipts.
  Future<BridgeCommandResult> setValue(
    WatchProvider provider,
    NativeWatchSetting setting,
    Object value,
  ) async {
    if (_disposed) return const BridgeCommandResult('UNAVAILABLE');
    final normalized = setting.normalizeValue(value);
    if (normalized == null) {
      _errorStatus = 'REJECTED';
      _lastStatus = 'REJECTED';
      _safeNotify();
      return const BridgeCommandResult('REJECTED');
    }

    final baseline = provider.nativeSettings.observationOf(setting);
    final baselineMaxMs = _maxPositiveMs([
      baseline?.observedAt.millisecondsSinceEpoch,
      baseline?.observedAtMs,
      baseline?.phoneWriteMs,
    ]);
    final generation = ++_nextGeneration;
    _edits[setting]?.expiryTimer?.cancel();
    final entry = _SettingEditEntry(
      optimisticValue: normalized,
      generation: generation,
      baselineMaxMs: baselineMaxMs,
      baselineOrigin: baseline?.origin,
      baselineSourceTimestamp: baseline?.sourceTimestamp,
      baselineValue: baseline?.value,
      inFlight: true,
    );
    _edits[setting] = entry;
    _errorStatus = null;
    _safeNotify();

    String status;
    try {
      status = await provider.setWatchSetting(setting, normalized);
    } catch (_) {
      status = 'UNAVAILABLE';
    }

    if (_disposed) return BridgeCommandResult(status);
    final current = _edits[setting];
    if (current == null || current.generation != generation) {
      // A newer edit superseded this request; keep newer state intact.
      return BridgeCommandResult(status);
    }

    _lastStatus = status;
    if (status == 'QUEUED' || status == 'STORED') {
      current.inFlight = false;
      _errorStatus = null;
      _storedOffline = status == 'STORED';
      final latestObs = provider.nativeSettings.observationOf(setting);
      if (_isConfirmedByObservation(current, latestObs)) {
        _edits.remove(setting)?.expiryTimer?.cancel();
      } else {
        current.expiryTimer = Timer(pendingTimeout, () {
          if (_disposed) return;
          final active = _edits[setting];
          if (active != null && active.generation == generation) {
            _edits.remove(setting);
            _safeNotify();
          }
        });
      }
    } else {
      // Revert optimistic override cleanly on error receipt.
      _edits.remove(setting)?.expiryTimer?.cancel();
      _errorStatus = status;
    }

    _safeNotify();
    return BridgeCommandResult(status);
  }

  void _safeNotify() {
    if (_disposed) return;
    final phase = SchedulerBinding.instance.schedulerPhase;
    if (phase == SchedulerPhase.persistentCallbacks ||
        phase == SchedulerPhase.midFrameMicrotasks) {
      if (_postFrameNotifyScheduled) return;
      _postFrameNotifyScheduled = true;
      SchedulerBinding.instance.addPostFrameCallback((_) {
        _postFrameNotifyScheduled = false;
        if (!_disposed) notifyListeners();
      });
      return;
    }
    notifyListeners();
  }

  @override
  void dispose() {
    if (_disposed) return;
    _disposed = true;
    for (final entry in _edits.values) {
      entry.expiryTimer?.cancel();
    }
    _edits.clear();
    super.dispose();
  }
}

/// Mixin that binds a screen-owned [WatchSettingCommandController] to
/// [WatchProvider] observations and disposes both cleanly.
mixin WatchSettingsScreenControllerMixin<T extends StatefulWidget> on State<T> {
  final WatchSettingCommandController watchSettingsController =
      WatchSettingCommandController();
  WatchProvider? _observedWatchProvider;

  void _handleWatchProviderUpdate() {
    final provider = _observedWatchProvider;
    if (provider != null) {
      watchSettingsController.syncFromSettings(provider.nativeSettings);
    }
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final provider = context.read<WatchProvider>();
    if (!identical(provider, _observedWatchProvider)) {
      _observedWatchProvider?.removeListener(_handleWatchProviderUpdate);
      _observedWatchProvider = provider;
      provider.addListener(_handleWatchProviderUpdate);
      watchSettingsController.syncFromSettings(provider.nativeSettings);
    }
  }

  @override
  void dispose() {
    _observedWatchProvider?.removeListener(_handleWatchProviderUpdate);
    _observedWatchProvider = null;
    watchSettingsController.dispose();
    super.dispose();
  }
}
