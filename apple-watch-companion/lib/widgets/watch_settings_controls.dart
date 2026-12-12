import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:flutter/scheduler.dart';
import 'package:provider/provider.dart';
import '../l10n/strings.dart';
import '../models/native_watch_settings.dart';
import '../providers/watch_provider.dart';
import '../theme/companion_spacing.dart';
import '../theme/ios_colors.dart';
import 'ios_list_section.dart';
import 'ios_list_tile.dart';
import 'liquid_glass/ios26_controls.dart';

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
  ) => _edits[setting]?.optimisticValue ?? settings.observationOf(setting)?.value;

  bool? effectiveBool(
    NativeWatchSetting setting,
    NativeWatchSettings settings,
  ) {
    final value = effectiveValue(setting, settings);
    return value is bool ? value : null;
  }

  int? effectiveInt(
    NativeWatchSetting setting,
    NativeWatchSettings settings,
  ) {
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

/// Concise inline status banner for Watch settings screens.
///
/// Displays unpaired notice when `!hasPair`, feature-unavailable notice when
/// `!supported`, red error notice on command failure, or a dismissible
/// offline-stored info cue when a change was persisted with `'STORED'`.
class WatchSettingStatusBanner extends StatelessWidget {
  final WatchSettingCommandController controller;
  final bool hasPair;
  final bool supported;
  final EdgeInsetsGeometry margin;

  const WatchSettingStatusBanner({
    super.key,
    required this.controller,
    required this.hasPair,
    this.supported = true,
    this.margin = const EdgeInsets.fromLTRB(
      CompanionSpacing.pageInset,
      8,
      CompanionSpacing.pageInset,
      4,
    ),
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return ListenableBuilder(
      listenable: controller,
      builder: (context, _) {
        final String? message;
        final Color tint;
        final IconData icon;
        final VoidCallback? onDismiss;

        if (!hasPair) {
          message = s.watchSettingUnpairedNotice;
          tint = IosColors.systemOrange;
          icon = CupertinoIcons.info_circle_fill;
          onDismiss = null;
        } else if (!supported) {
          message = s.featureNotSupported;
          tint = IosColors.systemGray;
          icon = CupertinoIcons.info_circle_fill;
          onDismiss = null;
        } else if (controller.errorStatus != null) {
          message = controller.errorStatus == 'REJECTED'
              ? s.watchSettingCommandRejected
              : s.watchSettingCommandFailed;
          tint = IosColors.systemRed;
          icon = CupertinoIcons.exclamationmark_circle_fill;
          onDismiss = controller.clearError;
        } else if (controller.hasStoredOffline) {
          message = s.watchSettingStoredOfflineNotice;
          tint = IosColors.systemBlue;
          icon = CupertinoIcons.arrow_2_circlepath_circle_fill;
          onDismiss = controller.dismissStoredNotice;
        } else {
          return const SizedBox.shrink();
        }

        return Padding(
          padding: margin,
          child: Container(
            padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
            decoration: BoxDecoration(
              color: tint.withValues(alpha: 0.14),
              borderRadius: BorderRadius.circular(18),
              border: Border.all(
                color: tint.withValues(alpha: 0.32),
                width: 0.75,
              ),
            ),
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.center,
              children: [
                Icon(icon, color: tint, size: 18),
                const SizedBox(width: 10),
                Expanded(
                  child: Text(
                    message,
                    style: const TextStyle(
                      color: IosColors.label,
                      fontSize: 13,
                      height: 1.32,
                      letterSpacing: -0.08,
                    ),
                  ),
                ),
                if (onDismiss != null) ...[
                  const SizedBox(width: 6),
                  CupertinoButton(
                    padding: EdgeInsets.zero,
                    minimumSize: const Size.square(28),
                    onPressed: onDismiss,
                    child: Semantics(
                      label: s.watchSettingDismiss,
                      button: true,
                      child: const Icon(
                        CupertinoIcons.xmark_circle_fill,
                        color: IosColors.secondaryLabel,
                        size: 18,
                      ),
                    ),
                  ),
                ],
              ],
            ),
          ),
        );
      },
    );
  }
}

/// Selectable option model for [WatchSettingRadioSection] and
/// [WatchSettingPickerRow].
@immutable
class WatchSettingOption<T extends Object> {
  final T value;
  final String title;
  final String? subtitle;

  const WatchSettingOption({
    required this.value,
    required this.title,
    this.subtitle,
  });
}

/// Boolean or two-state integer Watch setting row backed by [IosListTile] and
/// [Ios26Switch].
///
/// Defaults to `BOOLEAN` (`trueValue: true`, `falseValue: false`), and also
/// supports two-state `INTEGER` settings (such as `0`/`1` watchOS gesture
/// toggles) by passing `trueValue: 1, falseValue: 0`.
class WatchSettingSwitchRow extends StatelessWidget {
  final NativeWatchSetting setting;
  final String title;
  final String? subtitle;
  final IconData? icon;
  final Color? iconBackgroundColor;
  final WatchSettingCommandController controller;
  final NativeWatchSettings settings;
  final WatchProvider provider;
  final bool enabled;
  final bool fallbackValue;
  final bool showUnknownSubtitle;
  final Object trueValue;
  final Object falseValue;

  const WatchSettingSwitchRow({
    super.key,
    required this.setting,
    required this.title,
    this.subtitle,
    this.icon,
    this.iconBackgroundColor,
    required this.controller,
    required this.settings,
    required this.provider,
    this.enabled = true,
    this.fallbackValue = false,
    this.showUnknownSubtitle = false,
    this.trueValue = true,
    this.falseValue = false,
  });

  @override
  Widget build(BuildContext context) {
    assert(
      setting.isValidValue(trueValue) &&
          setting.isValidValue(falseValue) &&
          !_settingValuesEqual(trueValue, falseValue),
      'WatchSettingSwitchRow trueValue/falseValue must be distinct valid values for ${setting.wireName}',
    );
    final s = Strings.of(context);
    return ListenableBuilder(
      listenable: controller,
      builder: (context, _) {
        final rawEffective = controller.effectiveValue(setting, settings);
        final bool? effective = rawEffective == null
            ? null
            : _settingValuesEqual(rawEffective, trueValue)
            ? true
            : _settingValuesEqual(rawEffective, falseValue)
            ? false
            : null;
        final inFlight = controller.isInFlight(setting);
        final interactive = enabled && canEditWatchSettings(provider);
        final resolvedSubtitle = showUnknownSubtitle && effective == null
            ? (subtitle != null ? '$subtitle · ${s.notReceived}' : s.notReceived)
            : subtitle;
        return Semantics(
          value: effective == null ? s.notReceived : null,
          child: IosListTile(
            title: title,
            subtitle: resolvedSubtitle,
            icon: icon,
            iconBackgroundColor: iconBackgroundColor,
            enabled: interactive,
            showChevron: false,
            trailing: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                if (inFlight) ...[
                  const CupertinoActivityIndicator(
                    radius: 7,
                    color: IosColors.systemOrange,
                  ),
                  const SizedBox(width: 8),
                ],
                Opacity(
                  opacity: effective == null && interactive ? 0.78 : 1.0,
                  child: Ios26Switch(
                    value: effective ?? fallbackValue,
                    onChanged: interactive
                        ? (next) => unawaited(
                            controller.setValue(
                              provider,
                              setting,
                              next ? trueValue : falseValue,
                            ),
                          )
                        : null,
                  ),
                ),
              ],
            ),
          ),
        );
      },
    );
  }
}

/// Continuous or discrete Watch setting slider row backed by [Ios26Slider].
///
/// Updates local drag preview during `onChanged` without emitting any Bridge
/// commands, and commits exactly once on `onChangeEnd`.
class WatchSettingSliderRow extends StatefulWidget {
  final NativeWatchSetting setting;
  final WatchSettingCommandController controller;
  final NativeWatchSettings settings;
  final WatchProvider provider;
  final bool enabled;
  final String? title;
  final Widget? leading;
  final Widget? trailing;
  final String Function(Object value)? valueLabelBuilder;
  final Widget Function(BuildContext context, Object value)? previewBuilder;

  final double _min;
  final double _max;
  final double _defaultSliderValue;
  final int? _divisions;
  final List<Object>? _discreteValues;

  const WatchSettingSliderRow.continuous({
    super.key,
    required this.setting,
    required this.controller,
    required this.settings,
    required this.provider,
    required double min,
    required double max,
    required double defaultValue,
    int? divisions,
    this.enabled = true,
    this.title,
    this.leading,
    this.trailing,
    this.valueLabelBuilder,
    this.previewBuilder,
  }) : _min = min,
       _max = max,
       _defaultSliderValue = defaultValue,
       _divisions = divisions,
       _discreteValues = null;

  WatchSettingSliderRow.discrete({
    super.key,
    required this.setting,
    required this.controller,
    required this.settings,
    required this.provider,
    required List<Object> discreteValues,
    int defaultIndex = 0,
    this.enabled = true,
    this.title,
    this.leading,
    this.trailing,
    this.valueLabelBuilder,
    this.previewBuilder,
  }) : assert(discreteValues.length >= 2),
       _min = 0,
       _max = (discreteValues.length - 1).toDouble(),
       _defaultSliderValue = defaultIndex
           .clamp(0, discreteValues.length - 1)
           .toDouble(),
       _divisions = discreteValues.length - 1,
       _discreteValues = List<Object>.unmodifiable(discreteValues);

  @override
  State<WatchSettingSliderRow> createState() => _WatchSettingSliderRowState();
}

class _WatchSettingSliderRowState extends State<WatchSettingSliderRow> {
  double? _dragSliderValue;

  bool get _isInteractive =>
      widget.enabled && canEditWatchSettings(widget.provider);

  @override
  void initState() {
    super.initState();
    widget.provider.addListener(_handleProviderChanged);
  }

  @override
  void didUpdateWidget(covariant WatchSettingSliderRow oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!identical(oldWidget.provider, widget.provider)) {
      oldWidget.provider.removeListener(_handleProviderChanged);
      widget.provider.addListener(_handleProviderChanged);
    }
    if ((!_isInteractive || oldWidget.setting != widget.setting) &&
        _dragSliderValue != null) {
      _dragSliderValue = null;
    }
  }

  void _handleProviderChanged() {
    if (!_isInteractive && _dragSliderValue != null && mounted) {
      setState(() => _dragSliderValue = null);
    }
  }

  @override
  void dispose() {
    widget.provider.removeListener(_handleProviderChanged);
    super.dispose();
  }

  double _sliderValueFromEffective(Object? effective) {
    final discrete = widget._discreteValues;
    if (discrete != null) {
      if (effective != null) {
        final idx = discrete.indexWhere((e) => _settingValuesEqual(e, effective));
        if (idx >= 0) return idx.toDouble();
      }
      return widget._defaultSliderValue;
    }
    if (effective is num) {
      return effective.toDouble().clamp(widget._min, widget._max);
    }
    return widget._defaultSliderValue.clamp(widget._min, widget._max);
  }

  Object _wireValueForSlider(double sliderValue) {
    final discrete = widget._discreteValues;
    if (discrete != null) {
      final idx = sliderValue.round().clamp(0, discrete.length - 1);
      return discrete[idx];
    }
    return sliderValue.clamp(widget._min, widget._max);
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return ListenableBuilder(
      listenable: widget.controller,
      builder: (context, _) {
        final interactive = _isInteractive;
        if (!interactive && _dragSliderValue != null) {
          _dragSliderValue = null;
        }
        final effective = widget.controller.effectiveValue(
          widget.setting,
          widget.settings,
        );
        final inFlight = widget.controller.isInFlight(widget.setting);
        final currentSlider =
            _dragSliderValue ?? _sliderValueFromEffective(effective);
        final displayValue = _wireValueForSlider(currentSlider);
        final hasHeader =
            widget.title != null ||
            widget.valueLabelBuilder != null ||
            inFlight;
        final badgeText = _dragSliderValue != null || effective != null
            ? widget.valueLabelBuilder?.call(displayValue)
            : s.notReceived;

        return Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            if (hasHeader)
              Padding(
                padding: const EdgeInsets.fromLTRB(16, 12, 16, 0),
                child: Row(
                  children: [
                    if (widget.title != null)
                      Expanded(
                        child: Text(
                          widget.title!,
                          style: TextStyle(
                            color: interactive
                                ? IosColors.label
                                : IosColors.systemGray2,
                            fontSize: 17,
                            fontWeight: FontWeight.w400,
                            letterSpacing: -0.41,
                          ),
                        ),
                      )
                    else
                      const Spacer(),
                    if (inFlight) ...[
                      const CupertinoActivityIndicator(
                        radius: 7,
                        color: IosColors.systemOrange,
                      ),
                      const SizedBox(width: 8),
                    ],
                    if (badgeText != null)
                      Text(
                        badgeText,
                        style: const TextStyle(
                          color: IosColors.secondaryLabel,
                          fontSize: 15,
                          letterSpacing: -0.24,
                        ),
                      ),
                  ],
                ),
              ),
            Ios26Slider(
              value: currentSlider,
              min: widget._min,
              max: widget._max,
              divisions: widget._divisions,
              leading: widget.leading,
              trailing: widget.trailing,
              onChanged: interactive
                  ? (next) {
                      setState(() => _dragSliderValue = next);
                    }
                  : null,
              onChangeEnd: interactive
                  ? (endValue) {
                      setState(() => _dragSliderValue = null);
                      final target = _wireValueForSlider(endValue);
                      unawaited(
                        widget.controller.setValue(
                          widget.provider,
                          widget.setting,
                          target,
                        ),
                      );
                    }
                  : null,
              onChangeCancel: () {
                if (_dragSliderValue != null) {
                  setState(() => _dragSliderValue = null);
                }
              },
            ),
            if (widget.previewBuilder != null)
              Padding(
                padding: const EdgeInsets.fromLTRB(16, 0, 16, 14),
                child: widget.previewBuilder!(context, displayValue),
              ),
          ],
        );
      },
    );
  }
}

/// Grouped iOS radio section with orange trailing checkmarks.
class WatchSettingRadioSection<T extends Object> extends StatelessWidget {
  final NativeWatchSetting setting;
  final List<WatchSettingOption<T>> options;
  final WatchSettingCommandController controller;
  final NativeWatchSettings settings;
  final WatchProvider provider;
  final String? header;
  final String? footer;
  final bool enabled;
  final EdgeInsetsGeometry margin;

  const WatchSettingRadioSection({
    super.key,
    required this.setting,
    required this.options,
    required this.controller,
    required this.settings,
    required this.provider,
    this.header,
    this.footer,
    this.enabled = true,
    this.margin = CompanionSpacing.sectionMargin,
  });

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: controller,
      builder: (context, _) {
        final effective = controller.effectiveValue(setting, settings);
        final interactive = enabled && canEditWatchSettings(provider);
        return IosListSection(
          header: header,
          footer: footer,
          margin: margin,
          children: [
            for (final option in options)
              Semantics(
                selected: _settingValuesEqual(effective, option.value),
                inMutuallyExclusiveGroup: true,
                container: true,
                child: IosListTile(
                  title: option.title,
                  subtitle: option.subtitle,
                  enabled: interactive,
                  showChevron: false,
                  trailing: _settingValuesEqual(effective, option.value)
                      ? const Icon(
                          CupertinoIcons.check_mark,
                          color: IosColors.systemOrange,
                          size: 19,
                        )
                      : const SizedBox(width: 19),
                  onTap: interactive
                      ? () {
                          unawaited(
                            controller.setValue(provider, setting, option.value),
                          );
                        }
                      : null,
                ),
              ),
          ],
        );
      },
    );
  }
}

/// Tappable setting row displaying the localized active option + chevron and
/// opening an iOS-style bottom sheet picker with orange checkmarks.
class WatchSettingPickerRow<T extends Object> extends StatelessWidget {
  final NativeWatchSetting setting;
  final String title;
  final String? subtitle;
  final String? sheetFooter;
  final IconData? icon;
  final Color? iconBackgroundColor;
  final List<WatchSettingOption<T>> options;
  final WatchSettingCommandController controller;
  final NativeWatchSettings settings;
  final WatchProvider provider;
  final bool enabled;

  const WatchSettingPickerRow({
    super.key,
    required this.setting,
    required this.title,
    this.subtitle,
    this.sheetFooter,
    this.icon,
    this.iconBackgroundColor,
    required this.options,
    required this.controller,
    required this.settings,
    required this.provider,
    this.enabled = true,
  });

  Future<void> _openPicker(BuildContext context, Object? currentValue) async {
    final s = Strings.of(context);
    final selected = await showCupertinoModalPopup<T>(
      context: context,
      builder: (sheetContext) {
        final maxHeight = MediaQuery.sizeOf(sheetContext).height * 0.72;
        return Container(
          constraints: BoxConstraints(maxHeight: maxHeight),
          decoration: const BoxDecoration(
            color: IosColors.modalSheetBackground,
            borderRadius: BorderRadius.vertical(top: Radius.circular(26)),
          ),
          child: SafeArea(
            top: false,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                const SizedBox(height: 8),
                Container(
                  width: 36,
                  height: 4,
                  decoration: BoxDecoration(
                    color: IosColors.systemGray3,
                    borderRadius: BorderRadius.circular(2),
                  ),
                ),
                Padding(
                  padding: const EdgeInsets.fromLTRB(20, 10, 12, 6),
                  child: Row(
                    children: [
                      Expanded(
                        child: Text(
                          title,
                          style: const TextStyle(
                            color: IosColors.label,
                            fontSize: 17,
                            fontWeight: FontWeight.w600,
                            letterSpacing: -0.41,
                          ),
                        ),
                      ),
                      CupertinoButton(
                        padding: const EdgeInsets.symmetric(
                          horizontal: 10,
                          vertical: 4,
                        ),
                        minimumSize: const Size.square(36),
                        onPressed: () => Navigator.of(sheetContext).pop(),
                        child: Text(
                          s.cancel,
                          style: const TextStyle(
                            color: IosColors.systemOrange,
                            fontSize: 16,
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
                Flexible(
                  child: SingleChildScrollView(
                    padding: const EdgeInsets.only(bottom: 16),
                    child: IosListSection(
                      backgroundColor: IosColors.tertiarySystemBackground,
                      footer: sheetFooter,
                      children: [
                        for (final option in options)
                          Semantics(
                            selected: _settingValuesEqual(
                              currentValue,
                              option.value,
                            ),
                            inMutuallyExclusiveGroup: true,
                            container: true,
                            child: IosListTile(
                              title: option.title,
                              subtitle: option.subtitle,
                              showChevron: false,
                              trailing:
                                  _settingValuesEqual(
                                    currentValue,
                                    option.value,
                                  )
                                  ? const Icon(
                                      CupertinoIcons.check_mark,
                                      color: IosColors.systemOrange,
                                      size: 19,
                                    )
                                  : const SizedBox(width: 19),
                              onTap: () =>
                                  Navigator.of(sheetContext).pop(option.value),
                            ),
                          ),
                      ],
                    ),
                  ),
                ),
              ],
            ),
          ),
        );
      },
    );
    if (!context.mounted) return;
    if (selected != null && canEditWatchSettings(provider)) {
      unawaited(controller.setValue(provider, setting, selected));
    }
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return ListenableBuilder(
      listenable: controller,
      builder: (context, _) {
        final effective = controller.effectiveValue(setting, settings);
        final interactive = enabled && canEditWatchSettings(provider);
        WatchSettingOption<T>? matched;
        for (final option in options) {
          if (_settingValuesEqual(effective, option.value)) {
            matched = option;
            break;
          }
        }
        return IosListTile(
          title: title,
          subtitle: subtitle,
          icon: icon,
          iconBackgroundColor: iconBackgroundColor,
          trailingText: matched?.title ?? s.notReceived,
          enabled: interactive,
          showChevron: true,
          onTap: interactive ? () => _openPicker(context, effective) : null,
        );
      },
    );
  }
}
