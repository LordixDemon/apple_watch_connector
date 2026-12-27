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

  /// Formats a 7-bit Watch weekday repeat mask (bits 0..6 = Mon..Sun) into a
  /// concise localized summary (`Never` / `Every day` / `Weekdays` / `Weekends`
  /// / comma-separated short weekdays).
  static String formatAlarmRepeat(AppLocalizations s, int days) {
    final mask = days & 0x7F;
    if (mask == 0) return s.clockRepeatNever;
    if (mask == 0x7F) return s.clockRepeatEveryDay;
    if (mask == 0x1F) return s.clockRepeatWeekdays;
    if (mask == 0x60) return s.clockRepeatWeekends;
    final labels = [
      s.weekdayMonShort,
      s.weekdayTueShort,
      s.weekdayWedShort,
      s.weekdayThuShort,
      s.weekdayFriShort,
      s.weekdaySatShort,
      s.weekdaySunShort,
    ];
    final selected = <String>[];
    for (var i = 0; i < 7; i++) {
      if ((mask & (1 << i)) != 0) {
        selected.add(labels[i]);
      }
    }
    return selected.join(', ');
  }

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

  Future<void> _alarmAction({
    required String action,
    String? alarmId,
    int? hour,
    int? minute,
    int? days,
    bool? enabled,
    String? label,
  }) async {
    final pairId = _data['pairId'];
    final epoch = _data['epoch'];
    if (_busy || pairId is! String || epoch is! String) return;
    setState(() {
      _busy = true;
      _failed = false;
    });
    try {
      final status = await context.read<WatchProvider>().clockAlarmAction(
        pairId: pairId,
        epoch: epoch,
        action: action,
        alarmId: alarmId,
        hour: hour,
        minute: minute,
        days: days,
        enabled: enabled,
        label: label,
      );
      _failed = !const {'QUEUED', 'SAVED'}.contains(status);
    } catch (_) {
      _failed = true;
    } finally {
      if (mounted) {
        setState(() => _busy = false);
        await _refresh();
      }
    }
  }

  Future<void> _createAlarm() async {
    final input = await showCupertinoDialog<_AlarmEditorResult>(
      context: context,
      builder: (_) => const _AlarmEditorDialog(),
    );
    if (mounted && input != null) {
      unawaited(
        _alarmAction(
          action: 'create',
          hour: input.hour,
          minute: input.minute,
          days: input.days,
          enabled: true,
          label: input.label,
        ),
      );
    }
  }

  Future<void> _editAlarm(Map<Object?, Object?> alarm, String id) async {
    final hour = (alarm['hour'] as int? ?? 7).clamp(0, 23);
    final minute = (alarm['minute'] as int? ?? 0).clamp(0, 59);
    final days = (alarm['days'] as int? ?? 0) & 0x7F;
    final enabled = alarm['enabled'] == true;
    final label = (alarm['label'] as String?) ?? '';
    final input = await showCupertinoDialog<_AlarmEditorResult>(
      context: context,
      builder: (_) => _AlarmEditorDialog(
        isEditing: true,
        initialHour: hour,
        initialMinute: minute,
        initialDays: days,
        initialLabel: label,
      ),
    );
    if (mounted && input != null) {
      unawaited(
        _alarmAction(
          action: 'update',
          alarmId: id,
          hour: input.hour,
          minute: input.minute,
          days: input.days,
          enabled: enabled,
          label: input.label,
        ),
      );
    }
  }

  Future<void> _showAlarmActions(Map<Object?, Object?> alarm, String id) async {
    final s = Strings.of(context);
    final action = await showCupertinoModalPopup<String>(
      context: context,
      builder: (ctx) => CupertinoActionSheet(
        actions: [
          CupertinoActionSheetAction(
            onPressed: () => Navigator.pop(ctx, 'edit'),
            child: Text(s.clockAlarmEditAction),
          ),
          CupertinoActionSheetAction(
            isDestructiveAction: true,
            onPressed: () => Navigator.pop(ctx, 'delete'),
            child: Text(s.clockAlarmDeleteAction),
          ),
        ],
        cancelButton: CupertinoActionSheetAction(
          onPressed: () => Navigator.pop(ctx),
          child: Text(s.cancel),
        ),
      ),
    );
    if (!mounted || action == null) return;
    if (action == 'edit') {
      await _editAlarm(alarm, id);
    } else if (action == 'delete') {
      unawaited(_alarmAction(action: 'delete', alarmId: id));
    }
  }

  String? _status(AppLocalizations s, Map<Object?, Object?> section) {
    if (_failed) return s.clockRequestFailed;
    if (_data.isEmpty) return s.clockBridgeUnavailable;
    final directSupported =
        _tab == _ClockTab.alarms || _tab == _ClockTab.timers;
    if (_data['clockAppAvailable'] == false) {
      return directSupported
          ? s.clockAppUnavailableDirectOk
          : s.clockAppUnavailable;
    }
    if (_data['epoch'] is String && _data['clockRootAvailable'] == false) {
      return directSupported
          ? s.clockRootRequiredDirectOk
          : s.clockRootRequired;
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
                      key: const ValueKey('clock_share_switch'),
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
                  if (_tab == _ClockTab.alarms)
                    IosListTile(
                      key: const ValueKey('clock_new_alarm_tile'),
                      title: s.clockNewAlarm,
                      showChevron: false,
                      enabled: connected && !pending,
                      onTap: connected && !pending ? _createAlarm : null,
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
                      _buildAlarmRow(
                        s,
                        alarm,
                        connected: connected,
                        pending: pending,
                      ),
                  ],
                ),
              if (_tab == _ClockTab.alarms && enabled)
                IosListSectionFooter(
                  key: const ValueKey('clock_alarm_snooze_note'),
                  text: s.clockAlarmSnoozeNote,
                  bottomSpacing: 8,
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

  String? _alarmId(Map<Object?, Object?> alarm) {
    final raw = alarm['id'] ?? alarm['alarmId'];
    return raw is String && raw.isNotEmpty ? raw : null;
  }

  String _alarmSubtitle(AppLocalizations s, Map<Object?, Object?> alarm) {
    final label = (alarm['label'] as String?)?.trim() ?? '';
    final days = (alarm['days'] is int ? alarm['days'] as int : 0) & 0x7F;
    if (label.isNotEmpty && days != 0) {
      return '$label · ${ClockSyncScreen.formatAlarmRepeat(s, days)}';
    }
    if (label.isNotEmpty) return label;
    return ClockSyncScreen.formatAlarmRepeat(s, days);
  }

  Widget _buildAlarmRow(
    AppLocalizations s,
    Map<Object?, Object?> alarm, {
    required bool connected,
    required bool pending,
  }) {
    final id = _alarmId(alarm);
    final isEnabled = alarm['enabled'] == true;
    final interactive = connected && !pending && id != null;
    return IosListTile(
      key: id != null ? ValueKey('clock_alarm_row_$id') : null,
      title: _alarmTime(alarm),
      subtitle: _alarmSubtitle(s, alarm),
      trailing: CupertinoSwitch(
        key: id != null ? ValueKey('clock_alarm_switch_$id') : null,
        value: isEnabled,
        activeTrackColor: IosColors.systemGreen,
        onChanged: interactive
            ? (v) => _alarmAction(action: v ? 'enable' : 'disable', alarmId: id)
            : null,
      ),
      showChevron: false,
      onTap: interactive ? () => _showAlarmActions(alarm, id) : null,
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

typedef _AlarmEditorResult = ({int hour, int minute, int days, String label});

class _AlarmEditorDialog extends StatefulWidget {
  final bool isEditing;
  final int initialHour;
  final int initialMinute;
  final int initialDays;
  final String initialLabel;

  const _AlarmEditorDialog({
    this.isEditing = false,
    this.initialHour = 7,
    this.initialMinute = 0,
    this.initialDays = 0,
    this.initialLabel = '',
  });

  @override
  State<_AlarmEditorDialog> createState() => _AlarmEditorDialogState();
}

class _AlarmEditorDialogState extends State<_AlarmEditorDialog> {
  late int _hour;
  late int _minute;
  late int _days;
  late final TextEditingController _label;
  late final FixedExtentScrollController _hourController;
  late final FixedExtentScrollController _minuteController;

  @override
  void initState() {
    super.initState();
    _hour = widget.initialHour.clamp(0, 23);
    _minute = widget.initialMinute.clamp(0, 59);
    _days = widget.initialDays & 0x7F;
    _label = TextEditingController(text: widget.initialLabel);
    _hourController = FixedExtentScrollController(initialItem: _hour);
    _minuteController = FixedExtentScrollController(initialItem: _minute);
  }

  @override
  void dispose() {
    _label.dispose();
    _hourController.dispose();
    _minuteController.dispose();
    super.dispose();
  }

  void _toggleDay(int index) {
    setState(() {
      _days ^= (1 << index);
    });
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final weekdayLabels = [
      s.weekdayMonShort,
      s.weekdayTueShort,
      s.weekdayWedShort,
      s.weekdayThuShort,
      s.weekdayFriShort,
      s.weekdaySatShort,
      s.weekdaySunShort,
    ];
    return CupertinoAlertDialog(
      title: Text(widget.isEditing ? s.clockEditAlarm : s.clockNewAlarm),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          const SizedBox(height: 8),
          SizedBox(
            height: 112,
            child: Row(
              children: [
                Expanded(
                  child: CupertinoPicker(
                    key: const ValueKey('alarm_hour_picker'),
                    scrollController: _hourController,
                    itemExtent: 32,
                    looping: true,
                    onSelectedItemChanged: (value) =>
                        setState(() => _hour = value),
                    children: [
                      for (var h = 0; h < 24; h++)
                        Center(
                          child: Text(
                            h.toString().padLeft(2, '0'),
                            style: const TextStyle(
                              fontSize: 20,
                              fontFeatures: [FontFeature.tabularFigures()],
                            ),
                          ),
                        ),
                    ],
                  ),
                ),
                const Text(
                  ':',
                  style: TextStyle(fontSize: 20, fontWeight: FontWeight.w600),
                ),
                Expanded(
                  child: CupertinoPicker(
                    key: const ValueKey('alarm_minute_picker'),
                    scrollController: _minuteController,
                    itemExtent: 32,
                    looping: true,
                    onSelectedItemChanged: (value) =>
                        setState(() => _minute = value),
                    children: [
                      for (var m = 0; m < 60; m++)
                        Center(
                          child: Text(
                            m.toString().padLeft(2, '0'),
                            style: const TextStyle(
                              fontSize: 20,
                              fontFeatures: [FontFeature.tabularFigures()],
                            ),
                          ),
                        ),
                    ],
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(height: 8),
          Wrap(
            spacing: 4,
            runSpacing: 4,
            alignment: WrapAlignment.center,
            children: [
              for (var i = 0; i < 7; i++)
                Builder(
                  builder: (context) {
                    final selected = (_days & (1 << i)) != 0;
                    return GestureDetector(
                      key: ValueKey('alarm_day_$i'),
                      onTap: () => _toggleDay(i),
                      child: Container(
                        padding: const EdgeInsets.symmetric(
                          horizontal: 7,
                          vertical: 5,
                        ),
                        decoration: BoxDecoration(
                          color: selected
                              ? IosColors.systemOrange
                              : IosColors.tertiarySystemBackground,
                          borderRadius: BorderRadius.circular(12),
                        ),
                        child: Text(
                          weekdayLabels[i],
                          style: TextStyle(
                            color: selected
                                ? CupertinoColors.white
                                : IosColors.secondaryLabel,
                            fontSize: 11,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                      ),
                    );
                  },
                ),
            ],
          ),
          const SizedBox(height: 6),
          Text(
            ClockSyncScreen.formatAlarmRepeat(s, _days),
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 12,
            ),
          ),
          const SizedBox(height: 8),
          CupertinoTextField(
            key: const ValueKey('alarm_label_field'),
            controller: _label,
            placeholder: s.clockTimerLabel,
            maxLength: 256,
            autocorrect: false,
          ),
        ],
      ),
      actions: [
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(context),
          child: Text(s.cancel),
        ),
        CupertinoDialogAction(
          isDefaultAction: true,
          onPressed: () => Navigator.pop<_AlarmEditorResult>(context, (
            hour: _hour,
            minute: _minute,
            days: _days,
            label: _label.text.trim(),
          )),
          child: Text(s.clockAlarmSaveAction),
        ),
      ],
    );
  }
}
