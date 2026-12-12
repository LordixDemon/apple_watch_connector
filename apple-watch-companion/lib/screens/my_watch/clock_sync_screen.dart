import 'dart:async';

import 'package:flutter/cupertino.dart';
import 'package:flutter/foundation.dart';
import 'package:provider/provider.dart';

import '../../l10n/strings.dart';
import '../../models/native_watch_settings.dart';
import '../../models/watch_features.dart';
import '../../providers/watch_provider.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import '../../widgets/watch_settings_controls.dart';

enum _ClockTab { alarms, timers, cities }

typedef _ClockSettingsSlice = ({
  NativeWatchSettings settings,
  bool hasPair,
  WatchFeatures features,
});

class ClockSyncScreen extends StatefulWidget {
  const ClockSyncScreen({super.key});

  @override
  State<ClockSyncScreen> createState() => _ClockSyncScreenState();
}

class _ClockSyncScreenState extends State<ClockSyncScreen>
    with WatchSettingsScreenControllerMixin<ClockSyncScreen> {
  _ClockTab _tab = _ClockTab.alarms;
  Map<Object?, Object?> _data = const {};
  Timer? _statusTimer;
  bool _loading = false;
  bool _busy = false;
  bool _failed = false;

  bool get _isAndroid => defaultTargetPlatform == TargetPlatform.android;

  @override
  void initState() {
    super.initState();
    if (_isAndroid) {
      // The Bridge reads cached state here and grants a short viewing window only
      // for the selected tab. Watch read cadence is owned by the Bridge.
      _statusTimer = Timer.periodic(
        const Duration(seconds: 3),
        (_) => _refresh(),
      );
      WidgetsBinding.instance.addPostFrameCallback((_) => _refresh());
    }
  }

  @override
  void dispose() {
    _statusTimer?.cancel();
    super.dispose();
  }

  Future<void> _refresh() async {
    if (!_isAndroid ||
        !mounted ||
        _loading ||
        _busy ||
        AppLifecycleState.resumed != WidgetsBinding.instance.lifecycleState ||
        ModalRoute.isCurrentOf(context) == false) {
      return;
    }
    _loading = true;
    try {
      final data = await context.read<WatchProvider>().clockCommand(
        'getClockSync',
        {'mode': _tab.name},
      );
      if (mounted) setState(() => _data = data);
    } catch (_) {
      if (mounted) setState(() => _data = const {});
    } finally {
      _loading = false;
    }
  }

  Future<void> _run(String method, Map<String, Object?> arguments) async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _failed = false;
    });
    try {
      final result = await context.read<WatchProvider>().clockCommand(
        method,
        arguments,
      );
      _failed = !const {'QUEUED', 'SAVED'}.contains(result['status']);
    } catch (_) {
      _failed = true;
    } finally {
      if (mounted) {
        setState(() => _busy = false);
        await _refresh();
      }
    }
  }

  void _timerAction(
    String action, {
    String? id,
    double? seconds,
    String? label,
  }) {
    unawaited(
      _run('clockTimerAction', {
        'action': action,
        'pairId': _data['pairId'],
        'epoch': _data['epoch'],
        'timerId': id,
        'seconds': seconds,
        'label': label,
      }),
    );
  }

  Future<void> _createTimer() async {
    final input = await showCupertinoDialog<({double seconds, String label})>(
      context: context,
      builder: (_) => const _NewTimerDialog(),
    );
    if (mounted && input != null) {
      _timerAction('create', seconds: input.seconds, label: input.label);
    }
  }

  String? _status(AppLocalizations s, Map<Object?, Object?> section) {
    if (_failed) return s.clockRequestFailed;
    if (_data.isEmpty) return s.clockBridgeUnavailable;
    if (_data['clockAppAvailable'] == false) return s.clockAppUnavailable;
    if (_data['epoch'] is String && _data['clockRootAvailable'] == false) {
      return s.clockRootRequired;
    }
    return switch (section['status']) {
      'ALARM_CLOCK_UNSUPPORTED' => s.clockAlarmAppUnsupported,
      'WAITING_FOR_WATCH' => s.clockWatchUnavailable,
      'READING' || 'UPDATING' || 'SYNCING' => s.clockSyncing,
      'CONFIRMING' => s.clockConfirming,
      'RETRY_NEEDED' || 'SOURCE_UNAVAILABLE' => s.clockRequestFailed,
      'SHORT_PAUSED' => s.clockShortPaused,
      'NO_CITIES' => s.clockNoCities,
      'SYNCED' => s.clockSynced,
      'TRANSFERRED' => s.clockCitiesSent(
        section['worldClocksCount'] as int? ?? 0,
      ),
      _ => null,
    };
  }

  Iterable<Map<Object?, Object?>> _rows(Map<Object?, Object?> section) =>
      (section[_tab.name] as List? ?? const [])
          .whereType<Map<Object?, Object?>>();

  static String _formatTapticSpeed(Object value) {
    final speed = value is num ? value.toDouble() : 1.0;
    final rounded = (speed * 100).round() / 100;
    if ((rounded * 10 - (rounded * 10).round()).abs() < 1e-6) {
      return '${rounded.toStringAsFixed(1)}×';
    }
    return '${rounded.toStringAsFixed(2)}×';
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final slice = context.select<WatchProvider, _ClockSettingsSlice>(
      (p) => (
        settings: p.nativeSettings,
        hasPair: p.hasPair,
        features: p.features,
      ),
    );
    final provider = context.read<WatchProvider>();
    final watchSettingsSupported =
        slice.features.watchSettings || !slice.features.known;
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);

    final section = _data[_tab.name] as Map<Object?, Object?>? ?? const {};
    final enabled =
        section[switch (_tab) {
          _ClockTab.alarms => 'alarmsEnabled',
          _ClockTab.timers => 'timersEnabled',
          _ClockTab.cities => 'worldClocksEnabled',
        }] ==
        true;
    final available =
        _data['clockAppAvailable'] == true &&
        (_data['epoch'] == null || _data['clockRootAvailable'] != false);
    final supported = section['status'] != 'ALARM_CLOCK_UNSUPPORTED';
    final connected = _data['epoch'] is String;
    final pending =
        _busy ||
        const {
          'READING',
          'UPDATING',
          'CONFIRMING',
          'SYNCING',
        }.contains(section['status']);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.watchClockTitle,
        previousPageTitle: s.myWatch,
      ),
      child: SafeArea(
        bottom: false,
        child: ListView(
          padding: EdgeInsets.only(bottom: bottomClearance),
          children: [
            if (watchSettingsSupported) ...[
              WatchSettingStatusBanner(
                controller: watchSettingsController,
                hasPair: slice.hasPair,
                supported: watchSettingsSupported,
              ),
              ListenableBuilder(
                listenable: watchSettingsController,
                builder: (context, _) {
                  final speakTimeOn =
                      watchSettingsController.effectiveBool(
                        NativeWatchSetting.tapToSpeakTime,
                        slice.settings,
                      ) ==
                      true;
                  final showSpeakSub =
                      speakTimeOn ||
                      watchSettingsController.effectiveValue(
                            NativeWatchSetting.tapToSpeakTimeAvailability,
                            slice.settings,
                          ) !=
                          null ||
                      watchSettingsController.effectiveValue(
                            NativeWatchSetting.speakTimeCharacterVoice,
                            slice.settings,
                          ) !=
                          null;

                  final chimesOn =
                      watchSettingsController.effectiveBool(
                        NativeWatchSetting.chimesEnabled,
                        slice.settings,
                      ) ==
                      true;
                  final showChimesSub =
                      chimesOn ||
                      watchSettingsController.effectiveValue(
                            NativeWatchSetting.chimesSchedule,
                            slice.settings,
                          ) !=
                          null ||
                      watchSettingsController.effectiveValue(
                            NativeWatchSetting.chimesSound,
                            slice.settings,
                          ) !=
                          null;

                  final tapticOn =
                      watchSettingsController.effectiveBool(
                        NativeWatchSetting.tapticTimeEnabled,
                        slice.settings,
                      ) ==
                      true;
                  final showTapticSub =
                      tapticOn ||
                      watchSettingsController.effectiveValue(
                            NativeWatchSetting.tapticTimeStyle,
                            slice.settings,
                          ) !=
                          null ||
                      watchSettingsController.effectiveValue(
                            NativeWatchSetting.tapticTimeSpeed,
                            slice.settings,
                          ) !=
                          null;

                  return Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      IosListSection(
                        header: s.clockWatchSettingsSection,
                        margin: const EdgeInsets.fromLTRB(
                          CompanionSpacing.pageInset,
                          6,
                          CompanionSpacing.pageInset,
                          6,
                        ),
                        children: [
                          WatchSettingSwitchRow(
                            setting: NativeWatchSetting.time24Hour,
                            title: s.message24Hourtime,
                            controller: watchSettingsController,
                            settings: slice.settings,
                            provider: provider,
                          ),
                          WatchSettingSwitchRow(
                            setting: NativeWatchSetting.tapToSpeakTime,
                            title: s.clockSpeakTime,
                            controller: watchSettingsController,
                            settings: slice.settings,
                            provider: provider,
                          ),
                          WatchSettingSwitchRow(
                            setting: NativeWatchSetting.chimesEnabled,
                            title: s.clockChimes,
                            controller: watchSettingsController,
                            settings: slice.settings,
                            provider: provider,
                          ),
                          WatchSettingSwitchRow(
                            setting: NativeWatchSetting.tapticTimeEnabled,
                            title: s.clockTapticTime,
                            controller: watchSettingsController,
                            settings: slice.settings,
                            provider: provider,
                          ),
                        ],
                      ),
                      if (showSpeakSub) ...[
                        WatchSettingRadioSection<int>(
                          header: s.clockSpeakTime,
                          setting:
                              NativeWatchSetting.tapToSpeakTimeAvailability,
                          controller: watchSettingsController,
                          settings: slice.settings,
                          provider: provider,
                          options: [
                            WatchSettingOption(
                              value: 1,
                              title: s.clockSpeakTimeControlWithSilent,
                            ),
                            WatchSettingOption(
                              value: 2,
                              title: s.clockSpeakTimeAlways,
                            ),
                          ],
                        ),
                        IosListSection(
                          children: [
                            WatchSettingSwitchRow(
                              setting:
                                  NativeWatchSetting.speakTimeCharacterVoice,
                              title: s.clockSpeakTimeCharacterVoice,
                              controller: watchSettingsController,
                              settings: slice.settings,
                              provider: provider,
                            ),
                          ],
                        ),
                      ],
                      if (showChimesSub) ...[
                        IosListSection(
                          header: s.clockChimes,
                          children: [
                            WatchSettingPickerRow<int>(
                              setting: NativeWatchSetting.chimesSchedule,
                              title: s.clockChimesSchedule,
                              controller: watchSettingsController,
                              settings: slice.settings,
                              provider: provider,
                              options: [
                                WatchSettingOption(
                                  value: 1,
                                  title: s.clockChimesHourly,
                                ),
                                WatchSettingOption(
                                  value: 2,
                                  title: s.clockChimesEvery30Minutes,
                                ),
                                WatchSettingOption(
                                  value: 3,
                                  title: s.clockChimesEvery15Minutes,
                                ),
                              ],
                            ),
                          ],
                        ),
                        WatchSettingRadioSection<int>(
                          header: s.clockChimesSound,
                          setting: NativeWatchSetting.chimesSound,
                          controller: watchSettingsController,
                          settings: slice.settings,
                          provider: provider,
                          options: [
                            WatchSettingOption(
                              value: 1,
                              title: s.clockChimesBells,
                            ),
                            WatchSettingOption(
                              value: 2,
                              title: s.clockChimesBirds,
                            ),
                          ],
                        ),
                      ],
                      if (showTapticSub) ...[
                        WatchSettingRadioSection<int>(
                          header: s.clockTapticTimeStyle,
                          setting: NativeWatchSetting.tapticTimeStyle,
                          controller: watchSettingsController,
                          settings: slice.settings,
                          provider: provider,
                          options: [
                            WatchSettingOption(
                              value: 1,
                              title: s.clockTapticTimeDigits,
                            ),
                            WatchSettingOption(
                              value: 2,
                              title: s.clockTapticTimeTerse,
                            ),
                            WatchSettingOption(
                              value: 3,
                              title: s.clockTapticTimeMorse,
                            ),
                          ],
                        ),
                        IosListSection(
                          children: [
                            WatchSettingSliderRow.continuous(
                              key: const ValueKey('clock_taptic_speed_slider'),
                              setting: NativeWatchSetting.tapticTimeSpeed,
                              title: s.clockTapticTimeSpeed,
                              controller: watchSettingsController,
                              settings: slice.settings,
                              provider: provider,
                              min: 0.5,
                              max: 2.0,
                              defaultValue: 1.0,
                              divisions: 15,
                              leading: const Icon(
                                CupertinoIcons.tortoise_fill,
                                color: IosColors.secondaryLabel,
                                size: 18,
                              ),
                              trailing: const Icon(
                                CupertinoIcons.hare_fill,
                                color: IosColors.label,
                                size: 18,
                              ),
                              valueLabelBuilder: _formatTapticSpeed,
                            ),
                          ],
                        ),
                      ],
                    ],
                  );
                },
              ),
            ],
            if (_isAndroid) ...[
              Padding(
                padding: const EdgeInsets.fromLTRB(
                  CompanionSpacing.pageInset + 16,
                  14,
                  CompanionSpacing.pageInset + 16,
                  4,
                ),
                child: Text(
                  s.clockAndroidSyncSection,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 15,
                    fontWeight: FontWeight.w400,
                    letterSpacing: -0.24,
                  ),
                ),
              ),
              Padding(
                padding: const EdgeInsets.fromLTRB(
                  CompanionSpacing.pageInset,
                  4,
                  CompanionSpacing.pageInset,
                  8,
                ),
                child: CupertinoSlidingSegmentedControl<_ClockTab>(
                  groupValue: _tab,
                  children: {
                    _ClockTab.alarms: Text(s.clockAlarms),
                    _ClockTab.timers: Text(s.clockTimers),
                    _ClockTab.cities: Text(s.clockCities),
                  },
                  onValueChanged: (tab) {
                    if (tab == null || tab == _tab) return;
                    setState(() {
                      _tab = tab;
                      _failed = false;
                    });
                    unawaited(_refresh());
                  },
                ),
              ),
              IosListSection(
                margin: const EdgeInsets.fromLTRB(
                  CompanionSpacing.pageInset,
                  4,
                  CompanionSpacing.pageInset,
                  6,
                ),
                footer: _status(s, section),
                children: [
                  IosListTile(
                    title: _tab == _ClockTab.cities
                        ? s.clockSendCities
                        : s.clockShareWithAndroid,
                    showChevron: false,
                    trailing: CupertinoSwitch(
                      value: enabled,
                      onChanged:
                          _busy || (!enabled && (!available || !supported))
                          ? null
                          : (value) => _run('setClockSync', {
                              'mode': _tab.name,
                              'value': value,
                            }),
                    ),
                  ),
                  IosListTile(
                    title: _tab == _ClockTab.cities
                        ? s.clockSendNow
                        : s.refreshFromWatch,
                    showChevron: false,
                    onTap:
                        connected &&
                            !pending &&
                            (_tab != _ClockTab.cities || enabled && available)
                        ? () => _run('refreshClockSync', {'mode': _tab.name})
                        : null,
                  ),
                  if (_tab == _ClockTab.timers)
                    IosListTile(
                      title: s.clockNewTimer,
                      showChevron: false,
                      onTap: connected && !pending ? _createTimer : null,
                    ),
                ],
              ),
              if (_tab == _ClockTab.alarms && _rows(section).isNotEmpty)
                IosListSection(
                  margin: const EdgeInsets.fromLTRB(
                    CompanionSpacing.pageInset,
                    4,
                    CompanionSpacing.pageInset,
                    8,
                  ),
                  children: [
                    for (final alarm in _rows(section))
                      IosListTile(
                        title: _alarmTime(alarm),
                        subtitle: alarm['label'] as String?,
                        trailingText: alarm['enabled'] == true
                            ? s.clockOn
                            : s.clockOff,
                        showChevron: false,
                      ),
                  ],
                ),
              if (_tab == _ClockTab.timers && _rows(section).isNotEmpty)
                IosListSection(
                  margin: const EdgeInsets.fromLTRB(
                    CompanionSpacing.pageInset,
                    4,
                    CompanionSpacing.pageInset,
                    8,
                  ),
                  children: [
                    for (final timer in _rows(section))
                      IosListTile(
                        title: (timer['label'] as String?)?.isNotEmpty == true
                            ? timer['label'] as String
                            : s.clockTimers,
                        subtitle: _remaining(timer, section),
                        showChevron: false,
                        onTap: connected && !pending
                            ? () => _showTimerActions(timer)
                            : null,
                      ),
                  ],
                ),
            ],
          ],
        ),
      ),
    );
  }

  String _alarmTime(Map<Object?, Object?> alarm) {
    final hour = (alarm['hour'] as int? ?? 0).toString().padLeft(2, '0');
    final minute = (alarm['minute'] as int? ?? 0).toString().padLeft(2, '0');
    return '$hour:$minute';
  }

  String _remaining(
    Map<Object?, Object?> timer,
    Map<Object?, Object?> section,
  ) {
    final sample = (timer['remainingMillis'] as int?) ?? 0;
    final observed = section['timersObservedAt'] as int?;
    final age = timer['state'] == 'running' && observed != null
        ? (DateTime.now().millisecondsSinceEpoch - observed).clamp(0, sample)
        : 0;
    final seconds = ((sample - age) / 1000).ceil();
    return '${seconds ~/ 60}:${(seconds % 60).toString().padLeft(2, '0')}';
  }

  Future<void> _showTimerActions(Map<Object?, Object?> timer) async {
    final id = timer['timerId'];
    if (id is! String) return;
    final s = Strings.of(context);
    final action = await showCupertinoModalPopup<String>(
      context: context,
      builder: (context) => CupertinoActionSheet(
        actions: [
          if (timer['state'] == 'running')
            CupertinoActionSheetAction(
              onPressed: () => Navigator.pop(context, 'pause'),
              child: Text(s.clockPause),
            ),
          if (timer['state'] == 'paused')
            CupertinoActionSheetAction(
              onPressed: () => Navigator.pop(context, 'resume'),
              child: Text(s.clockResume),
            ),
          CupertinoActionSheetAction(
            isDestructiveAction: true,
            onPressed: () => Navigator.pop(context, 'stop'),
            child: Text(s.clockStop),
          ),
        ],
        cancelButton: CupertinoActionSheetAction(
          onPressed: () => Navigator.pop(context),
          child: Text(s.cancel),
        ),
      ),
    );
    if (mounted && action != null) _timerAction(action, id: id);
  }
}

class _NewTimerDialog extends StatefulWidget {
  const _NewTimerDialog();

  @override
  State<_NewTimerDialog> createState() => _NewTimerDialogState();
}

class _NewTimerDialogState extends State<_NewTimerDialog> {
  final _seconds = TextEditingController();
  final _label = TextEditingController();

  @override
  void dispose() {
    _seconds.dispose();
    _label.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final seconds = double.tryParse(_seconds.text);
    final valid =
        seconds != null &&
        seconds.isFinite &&
        seconds > 0 &&
        seconds <= 366 * 86400;
    return CupertinoAlertDialog(
      title: Text(s.clockNewTimer),
      content: Column(
        children: [
          CupertinoTextField(
            controller: _seconds,
            placeholder: s.seconds,
            keyboardType: TextInputType.number,
            onChanged: (_) => setState(() {}),
          ),
          CupertinoTextField(
            controller: _label,
            placeholder: s.clockTimerLabel,
            maxLength: 256,
          ),
        ],
      ),
      actions: [
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(context),
          child: Text(s.cancel),
        ),
        CupertinoDialogAction(
          onPressed: valid
              ? () => Navigator.pop(context, (
                  seconds: seconds,
                  label: _label.text.trim(),
                ))
              : null,
          child: Text(s.clockStart),
        ),
      ],
    );
  }
}
